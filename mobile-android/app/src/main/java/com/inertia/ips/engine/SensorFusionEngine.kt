package com.inertia.ips.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.wifi.WifiManager
import android.os.Looper
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.inertia.ips.data.BuildingBundle
import com.inertia.ips.data.PoseEstimate
import com.inertia.ips.data.SpatialAnchor
import com.inertia.ips.diagnostics.AppLogger
import com.inertia.ips.diagnostics.LogLevel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sqrt

class SensorFusionEngine(context: Context) : SensorEventListener {

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val fusedLocationClient: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(appContext)
    private val particleFilter = ParticleFilter(250)

    private val _pose = MutableStateFlow(PoseEstimate())
    val pose: StateFlow<PoseEstimate> = _pose.asStateFlow()

    private val _isCalibrating10m = MutableStateFlow(false)
    val isCalibrating10m: StateFlow<Boolean> = _isCalibrating10m.asStateFlow()

    private val _calibrationSteps = MutableStateFlow(0)
    val calibrationSteps: StateFlow<Int> = _calibrationSteps.asStateFlow()

    private var activeBundle: BuildingBundle? = null
    private var hasHardwareStepDetector = false
    private var accelMin = 0.0
    private var accelMax = 0.0
    private var accelBaselineInit = false
    private var lastPeakStepTimeNs = 0L
    private var prevAccelAboveThreshold = false
    private var weinbergK = 0.48
    private var rawGyroYawDeg = 0.0
    private var yawOffsetDeg = 0.0
    private var lastYawDeg = 0.0
    private var currentFloorCode = "GF"
    private var baroHpa = 1013.25
    private var lastAccRms = 0.0
    private var gnssAccuracyM = 99.0
    private var latestWifiRssi: Map<String, Int> = emptyMap()
    private var wifiReceiverRegistered = false
    private var locationActive = false

    private val wifiScanReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            readLatestWifiScanResults()
        }
    }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            if (loc.hasAccuracy()) {
                updateGnssAccuracy(loc.accuracy.toDouble())
            }
        }
    }

    fun setBuildingBundle(bundle: BuildingBundle) {
        activeBundle = bundle
        val preferredFloor = bundle.floors.firstOrNull { it.levelCode == currentFloorCode }
            ?: bundle.floors.firstOrNull()
        val startNode = bundle.nodes.firstOrNull {
            it.floorId == preferredFloor?.id && it.nodeType == "entrance"
        } ?: bundle.nodes.firstOrNull { it.floorId == preferredFloor?.id }
            ?: bundle.nodes.firstOrNull()

        if (preferredFloor != null && startNode != null) {
            currentFloorCode = preferredFloor.levelCode
            baroHpa = preferredFloor.baselinePressureHpa
            particleFilter.resetAroundPose(startNode.xM, startNode.yM, lastYawDeg, spreadM = 0.35)
            _pose.value = _pose.value.copy(
                floorCode = currentFloorCode,
                xM = startNode.xM,
                yM = startNode.yM,
                baroHpa = baroHpa,
                wifiApCount = latestWifiRssi.size,
                wifiRssi = latestWifiRssi,
            )
        }
    }

    fun start50HzSensors() {
        val linearAccel = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        val rawAccel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val accel = linearAccel ?: rawAccel
        val stepDetector = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        val rotVector = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        val pressure = sensorManager.getDefaultSensor(Sensor.TYPE_PRESSURE)

        hasHardwareStepDetector = stepDetector != null
        accel?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        stepDetector?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        rotVector?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        pressure?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }

        AppLogger.i(
            "Sensors",
            "50Hz IMU sensors registered: accel=${accel != null}, stepDetector=$hasHardwareStepDetector, rotVector=${rotVector != null}, baro=${pressure != null}",
        )

        startRadioAndLocationUpdates()
    }

    @SuppressLint("MissingPermission")
    fun startRadioAndLocationUpdates() {
        val hasFineLocation = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

        val wm = wifiManager
        if (wm != null && !wifiReceiverRegistered) {
            runCatching {
                appContext.registerReceiver(
                    wifiScanReceiver,
                    IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
                )
                wifiReceiverRegistered = true
                if (hasFineLocation) {
                    @Suppress("DEPRECATION")
                    wm.startScan()
                    readLatestWifiScanResults()
                }
            }.onFailure { AppLogger.w("Sensors", "Wi-Fi scan setup failed", it) }
        }

        if (hasFineLocation && !locationActive) {
            runCatching {
                val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2000L)
                    .setMinUpdateIntervalMillis(1000L)
                    .build()
                fusedLocationClient.requestLocationUpdates(req, locationCallback, Looper.getMainLooper())
                locationActive = true
                AppLogger.d("Sensors", "FusedLocation updates started")
            }.onFailure { AppLogger.w("Sensors", "FusedLocation updates failed to start", it) }
        }
    }

    fun stopSensors() {
        sensorManager.unregisterListener(this)
        if (wifiReceiverRegistered) {
            runCatching { appContext.unregisterReceiver(wifiScanReceiver) }
            wifiReceiverRegistered = false
        }
        if (locationActive) {
            runCatching { fusedLocationClient.removeLocationUpdates(locationCallback) }
            locationActive = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun readLatestWifiScanResults() {
        val wm = wifiManager ?: return
        val hasFine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) return

        val knownBssids = activeBundle?.anchors
            ?.filter { it.anchorType == "wifi" && it.bssid.isNotBlank() }
            ?.map { it.bssid.uppercase() }
            ?.toSet()
            ?: emptySet()

        val observed = wm.scanResults
            .asSequence()
            .filter { !it.BSSID.isNullOrBlank() }
            .sortedByDescending { it.level }
            .filter { knownBssids.isEmpty() || knownBssids.contains(it.BSSID.uppercase()) }
            .take(6)
            .associate { it.BSSID.uppercase() to it.level }

        if (observed.isNotEmpty()) {
            updateWifiObservations(observed)
        }
    }

    fun updateWifiObservations(rssiMap: Map<String, Int>) {
        latestWifiRssi = rssiMap
        _pose.value = _pose.value.copy(
            wifiApCount = rssiMap.size,
            wifiRssi = rssiMap,
        )
    }

    fun updateGnssAccuracy(accuracyM: Double) {
        gnssAccuracyM = accuracyM
        val state = if (accuracyM < 6.0) "Outdoor GNSS" else "Indoor Standby"
        _pose.value = _pose.value.copy(gnssState = state)
    }

    fun applyQrAnchorRelock(anchor: SpatialAnchor, floorCode: String) {
        currentFloorCode = floorCode
        yawOffsetDeg = ((anchor.headingDeg - rawGyroYawDeg) % 360.0 + 360.0) % 360.0
        lastYawDeg = ((anchor.headingDeg % 360.0) + 360.0) % 360.0
        particleFilter.resetAroundPose(anchor.xM, anchor.yM, lastYawDeg, spreadM = 0.22)
        _pose.value = _pose.value.copy(
            floorCode = floorCode,
            xM = anchor.xM,
            yM = anchor.yM,
            headingDeg = anchor.headingDeg,
            accuracyM = 0.25,
            particleConfidence = 99.4,
            mode = "QR+PF",
            wifiApCount = latestWifiRssi.size,
            wifiRssi = latestWifiRssi,
        )
    }

    fun start10mWalkCalibration() {
        _calibrationSteps.value = 0
        _isCalibrating10m.value = true
    }

    fun finish10mWalkCalibration(): Result<Double> {
        val steps = _calibrationSteps.value
        _isCalibrating10m.value = false
        if (steps < 5) {
            return Result.failure(
                IllegalStateException("Walk 10 meters first (detected $steps steps; need at least 5 real steps).")
            )
        }
        val calibratedStep = (10.0 / steps).coerceIn(0.42, 0.95)
        val deltaAcc = (accelMax - accelMin).coerceIn(1.2, 6.0)
        weinbergK = (calibratedStep / deltaAcc.pow(0.25)).coerceIn(0.36, 0.58)
        _pose.value = _pose.value.copy(
            weinbergK = weinbergK,
            stepLengthM = calibratedStep,
            accuracyM = 0.62,
            particleConfidence = 98.1,
        )
        AppLogger.i("Sensors", "10m calibration completed: steps=$steps, K=${"%.3f".format(weinbergK)}, stepLen=${"%.2f".format(calibratedStep)}m")
        return Result.success(weinbergK)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_ACCELEROMETER -> {
                val rawMag = sqrt(
                    event.values[0] * event.values[0] +
                        event.values[1] * event.values[1] +
                        event.values[2] * event.values[2].toDouble()
                )
                val dynMag = if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
                    abs(rawMag - SensorManager.GRAVITY_EARTH)
                } else {
                    rawMag
                }
                if (!accelBaselineInit) {
                    accelMin = dynMag
                    accelMax = dynMag
                    accelBaselineInit = true
                } else {
                    if (dynMag < accelMin) accelMin = dynMag
                    if (dynMag > accelMax) accelMax = dynMag
                }
                lastAccRms = (lastAccRms * 0.85 + dynMag * 0.15).coerceIn(0.0, 6.0)

                // Fallback peak step detection when device lacks hardware TYPE_STEP_DETECTOR
                if (!hasHardwareStepDetector) {
                    val above = dynMag > 1.85
                    val nowNs = event.timestamp
                    if (above && !prevAccelAboveThreshold && (nowNs - lastPeakStepTimeNs) > 280_000_000L) {
                        lastPeakStepTimeNs = nowNs
                        onStepDetected()
                    }
                    prevAccelAboveThreshold = above
                }
            }

            Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                val rotMatrix = FloatArray(9)
                val orientation = FloatArray(3)
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                SensorManager.getOrientation(rotMatrix, orientation)
                rawGyroYawDeg = ((orientation[0] * 180.0 / PI) + 360.0) % 360.0
                lastYawDeg = (rawGyroYawDeg + yawOffsetDeg) % 360.0
                _pose.value = _pose.value.copy(headingDeg = lastYawDeg, imuAccelRms = lastAccRms)
            }

            Sensor.TYPE_PRESSURE -> {
                baroHpa = event.values[0].toDouble()
                val bundle = activeBundle
                if (bundle != null && bundle.floors.isNotEmpty()) {
                    val closestFloor = bundle.floors.minByOrNull { abs(it.baselinePressureHpa - baroHpa) }
                    if (closestFloor != null && closestFloor.levelCode != currentFloorCode) {
                        val prevPose = _pose.value
                        val prevFloorId = bundle.floors.firstOrNull { it.levelCode == currentFloorCode }?.id
                        currentFloorCode = closestFloor.levelCode

                        // Preserve vertical shaft continuity (stairs / elevator) on floor change
                        val prevConnector = bundle.nodes
                            .filter { it.floorId == prevFloorId && (it.nodeType == "stairs" || it.nodeType == "elevator") }
                            .minByOrNull { hypot(it.xM - prevPose.xM, it.yM - prevPose.yM) }

                        val targetConnectors = bundle.nodes.filter {
                            it.floorId == closestFloor.id && (it.nodeType == "stairs" || it.nodeType == "elevator")
                        }
                        val matchedTarget = if (prevConnector != null && prevConnector.connectorGroup.isNotBlank()) {
                            targetConnectors.firstOrNull { it.connectorGroup == prevConnector.connectorGroup }
                        } else {
                            null
                        } ?: targetConnectors.minByOrNull { hypot(it.xM - prevPose.xM, it.yM - prevPose.yM) }

                        AppLogger.i("Sensors", "Barometric floor switch -> ${closestFloor.levelCode} (${"%.1f".format(baroHpa)} hPa)")
                        if (matchedTarget != null && hypot(matchedTarget.xM - prevPose.xM, matchedTarget.yM - prevPose.yM) <= 8.0) {
                            particleFilter.resetAroundPose(matchedTarget.xM, matchedTarget.yM, lastYawDeg, spreadM = 0.65)
                            _pose.value = prevPose.copy(
                                baroHpa = baroHpa,
                                floorCode = currentFloorCode,
                                xM = matchedTarget.xM,
                                yM = matchedTarget.yM,
                            )
                            return
                        }
                    }
                }
                _pose.value = _pose.value.copy(baroHpa = baroHpa, floorCode = currentFloorCode)
            }

            Sensor.TYPE_STEP_DETECTOR -> onStepDetected()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun onStepDetected() {
        if (_isCalibrating10m.value) {
            _calibrationSteps.value = _calibrationSteps.value + 1
        }
        val deltaAcc = (accelMax - accelMin).coerceIn(1.2, 5.5)
        val stepLen = (weinbergK * deltaAcc.pow(0.25)).coerceIn(0.45, 0.90)
        accelBaselineInit = false

        val bundle = activeBundle
        val floorObj = bundle?.floors?.firstOrNull { it.levelCode == currentFloorCode }
        val floorWalls = bundle?.walls?.filter { it.floorId == floorObj?.id }.orEmpty()
        val floorAnchors = bundle?.anchors?.filter { it.floorId == floorObj?.id }.orEmpty()

        val (meanPoint, confidence, sampleParticles) = particleFilter.predictAndCull(
            stepLengthM = stepLen,
            headingDeg = lastYawDeg,
            walls = floorWalls,
            wifiRssiObservations = latestWifiRssi,
            anchors = floorAnchors,
        )

        _pose.value = _pose.value.copy(
            floorCode = currentFloorCode,
            xM = meanPoint.x,
            yM = meanPoint.y,
            headingDeg = lastYawDeg,
            stepLengthM = stepLen,
            weinbergK = weinbergK,
            particleConfidence = confidence,
            accuracyM = if (gnssAccuracyM < 6.0) gnssAccuracyM else (100.0 - confidence) * 0.14 + 0.35,
            imuAccelRms = lastAccRms,
            baroHpa = baroHpa,
            mode = if (gnssAccuracyM < 6.0) "GNSS Handover" else "PDR+PF",
            particles = sampleParticles,
            wifiApCount = latestWifiRssi.size,
            wifiRssi = latestWifiRssi,
        )
    }
}
