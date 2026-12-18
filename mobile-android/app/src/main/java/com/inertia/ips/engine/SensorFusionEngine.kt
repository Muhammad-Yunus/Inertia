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
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.inertia.ips.data.BuildingBundle
import com.inertia.ips.data.Point2D
import com.inertia.ips.data.PoseEstimate
import com.inertia.ips.data.SpatialAnchor
import com.inertia.ips.diagnostics.AppLogger
import com.inertia.ips.diagnostics.LogLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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

    private val stateLock = Any()
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wifiPollingJob: Job? = null

    private val particleFilter = ParticleFilter(250)
    private val baroTracker = BarometricAltitudeTracker()

    private val _pose = MutableStateFlow(PoseEstimate())
    val pose: StateFlow<PoseEstimate> = _pose.asStateFlow()

    private val _isCalibrating10m = MutableStateFlow(false)
    val isCalibrating10m: StateFlow<Boolean> = _isCalibrating10m.asStateFlow()

    private val _calibrationSteps = MutableStateFlow(0)
    val calibrationSteps: StateFlow<Int> = _calibrationSteps.asStateFlow()

    private var activeBundle: BuildingBundle? = null
    private var activeBounds: BuildingWorldBounds? = null

    private var hasHardwareStepDetector = false
    private var hasLinearAccel = false
    private val gravityEstimate = FloatArray(3)
    private var gravityInit = false
    private var accelMin = 0.0
    private var accelMax = 0.0
    private var accelBaselineInit = false
    private var lastAccelExtremumResetNs = 0L
    private var lastPeakStepTimeNs = 0L
    private var prevAccelAboveThreshold = false
    private var weinbergK = 0.48
    private var calibrationDeltaAccSum = 0.0
    private var calibrationDeltaAccSamples = 0

    private var rawSensorYawDeg = 0.0
    private var hasGameRotVector = false
    private var hasRotVector = false
    private var lastAccelRaw: FloatArray? = null
    private var lastMagRaw: FloatArray? = null
    private var lastAccelMagYawDeg: Double? = null
    private var lastMagHeadingDeg: Double? = null
    private var magFieldNormUt = 45.0
    private var yawOffsetDeg = 0.0
    private var yawOffsetInitialized = false
    private var qrYawLocked = false
    private var lastYawDeg = 0.0
    private var lastPitchDeg = 0.0

    private var currentFloorCode = "GF"
    private var currentZM = 0.0
    private var verticalVelocityMps = 0.0
    private var floorSource = "Init"
    private var baroHpa = 1013.25
    private var hasRealBaroSample = false
    private var lastAccRms = 0.0
    private var sensorsStartedMs = 0L
    private var arVioActive = false
    private var lastVioHeartbeatMs = 0L
    private var lastVioUpdateMs = 0L
    private var lastRelockOrTransitionMs = 0L

    private var gnssAccuracyM = 99.0
    private var lastGnssPoint: Point2D? = null
    private var lastGnssTimeMs = 0L

    private var latestWifiRssi: Map<String, Int> = emptyMap()
    private var wifiCandidateFloor: String? = null
    private var wifiCandidateHits = 0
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
            val accuracy = if (loc.hasAccuracy()) loc.accuracy.toDouble() else 25.0
            val bearing = if (loc.hasBearing() && loc.hasSpeed() && loc.speed > 0.8f) {
                loc.bearing.toDouble()
            } else {
                null
            }
            processGnssFix(loc.latitude, loc.longitude, accuracy, bearing)
        }
    }

    fun setBuildingBundle(bundle: BuildingBundle) {
        synchronized(stateLock) {
            activeBundle = bundle
            activeBounds = GeodeticMath.computeBuildingBounds(bundle)
            val preferredFloor = bundle.floors.firstOrNull { it.levelCode == currentFloorCode }
                ?: bundle.floors.firstOrNull()
            val startNode = bundle.nodes.firstOrNull {
                it.floorId == preferredFloor?.id && it.nodeType == "entrance"
            } ?: bundle.nodes.firstOrNull { it.floorId == preferredFloor?.id }
                ?: bundle.nodes.firstOrNull()

            if (preferredFloor != null && startNode != null) {
                currentFloorCode = preferredFloor.levelCode
                currentZM = preferredFloor.elevationM
                verticalVelocityMps = 0.0
                floorSource = "Bundle"
                if (!hasRealBaroSample) {
                    baroHpa = preferredFloor.baselinePressureHpa
                }
                baroTracker.anchorKnownFloor(preferredFloor, if (hasRealBaroSample) baroHpa else null)
                val preferredWalls = bundle.walls.filter { it.floorId == preferredFloor.id }
                particleFilter.resetAroundPose(
                    xM = startNode.xM,
                    yM = startNode.yM,
                    headingDeg = lastYawDeg,
                    spreadM = 0.35,
                    walls = preferredWalls,
                )
                _pose.value = _pose.value.copy(
                    floorCode = currentFloorCode,
                    xM = startNode.xM,
                    yM = startNode.yM,
                    zM = currentZM,
                    verticalVelocityMps = 0.0,
                    floorSource = floorSource,
                    baroHpa = baroHpa,
                    wifiApCount = latestWifiRssi.size,
                    wifiRssi = latestWifiRssi,
                )
            }
        }
    }

    fun start50HzSensors() {
        val linearAccel = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        val rawAccel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val stepDetector = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        val gameRotVector = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        val rotVector = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val magneticField = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        val pressure = sensorManager.getDefaultSensor(Sensor.TYPE_PRESSURE)

        hasHardwareStepDetector = stepDetector != null
        hasLinearAccel = linearAccel != null
        hasGameRotVector = false
        hasRotVector = false
        sensorsStartedMs = SystemClock.elapsedRealtime()
        val imuPeriodUs = 20_000 // Explicit 50 Hz IMU target

        linearAccel?.let { sensorManager.registerListener(this, it, imuPeriodUs) }
        // Register raw accelerometer either as step/accel fallback OR for Accel+Mag tilt-compensated heading fallback
        if (rawAccel != null && (linearAccel == null || (gameRotVector == null && rotVector == null))) {
            sensorManager.registerListener(this, rawAccel, imuPeriodUs)
        }
        stepDetector?.let { sensorManager.registerListener(this, it, imuPeriodUs) }
        gameRotVector?.let { sensorManager.registerListener(this, it, imuPeriodUs) }
        rotVector?.let { sensorManager.registerListener(this, it, imuPeriodUs) }
        magneticField?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        pressure?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }

        AppLogger.i(
            "Sensors",
            "50Hz 3D fusion registered: linearAccel=${linearAccel != null}, rawAccel=${rawAccel != null}, stepDet=$hasHardwareStepDetector, gameRot=${gameRotVector != null}, rotVec=${rotVector != null}, mag=${magneticField != null}, baro=${pressure != null}",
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

        if (wm != null && hasFineLocation && wifiPollingJob?.isActive != true) {
            wifiPollingJob = engineScope.launch {
                var tick = 0
                while (isActive) {
                    delay(6_000L)
                    tick++
                    if (tick % 5 == 0) {
                        runCatching {
                            @Suppress("DEPRECATION")
                            wm.startScan()
                        }
                    }
                    readLatestWifiScanResults()
                }
            }
        }

        if (hasFineLocation && !locationActive) {
            runCatching {
                val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1500L)
                    .setMinUpdateIntervalMillis(800L)
                    .build()
                fusedLocationClient.requestLocationUpdates(req, locationCallback, Looper.getMainLooper())
                locationActive = true
                AppLogger.d("Sensors", "FusedLocation WGS-84 handover active")
            }.onFailure { AppLogger.w("Sensors", "FusedLocation updates failed to start", it) }
        }
    }

    fun stopSensors() {
        wifiPollingJob?.cancel()
        wifiPollingJob = null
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
            .take(8)
            .associate { it.BSSID.uppercase() to it.level }

        if (observed.isNotEmpty()) {
            updateWifiObservations(observed)
        }
    }

    fun updateWifiObservations(rssiMap: Map<String, Int>) {
        val normalized = rssiMap.entries.associate { (k, v) -> k.uppercase() to v }
        synchronized(stateLock) {
            latestWifiRssi = normalized
            val bundle = activeBundle
            val nowMs = SystemClock.elapsedRealtime()

            // Multi-floor Wi-Fi voting fallback for phones lacking a hardware barometer
            if (bundle != null && bundle.floors.size > 1 && !hasRealBaroSample &&
                sensorsStartedMs > 0L && (nowMs - sensorsStartedMs) >= 4_000L
            ) {
                val wifiScores = WifiFloorScorer.scoreFloors(normalized, bundle.anchors, bundle.floors)
                val curScore = wifiScores[currentFloorCode] ?: 0.0
                val bestEntry = wifiScores.maxByOrNull { it.value }
                if (bestEntry != null && bestEntry.key != currentFloorCode && (bestEntry.value - curScore) >= 0.28) {
                    if (wifiCandidateFloor == bestEntry.key) {
                        wifiCandidateHits++
                    } else {
                        wifiCandidateFloor = bestEntry.key
                        wifiCandidateHits = 1
                    }
                    if (wifiCandidateHits >= 2) {
                        val prevFloorObj = bundle.floors.firstOrNull { it.levelCode == currentFloorCode }
                        val targetFloorObj = bundle.floors.firstOrNull { it.levelCode == bestEntry.key }
                        if (targetFloorObj != null) {
                            val prevCode = currentFloorCode
                            currentFloorCode = targetFloorObj.levelCode
                            currentZM = targetFloorObj.elevationM
                            floorSource = "WiFi-MultiFloor"
                            lastRelockOrTransitionMs = nowMs
                            wifiCandidateFloor = null
                            wifiCandidateHits = 0
                            val prevNodes = bundle.nodes.filter { it.floorId == prevFloorObj?.id }
                            val newNodes = bundle.nodes.filter { it.floorId == targetFloorObj.id }
                            val newWalls = bundle.walls.filter { it.floorId == targetFloorObj.id }
                            val (newMean, detail) = particleFilter.transitionToFloor(
                                headingDeg = lastYawDeg,
                                verticalVelocityMps = 0.25,
                                prevFloorNodes = prevNodes,
                                targetFloorNodes = newNodes,
                                targetFloorWalls = newWalls,
                            )
                            floorSource = "WiFi-MultiFloor ($detail)"
                            AppLogger.i(
                                "Sensors",
                                "No-barometer Wi-Fi floor transition $prevCode->$currentFloorCode ($floorSource)",
                            )
                            _pose.value = _pose.value.copy(
                                floorCode = currentFloorCode,
                                xM = newMean.x,
                                yM = newMean.y,
                                zM = currentZM,
                                floorSource = floorSource,
                            )
                        }
                    }
                } else {
                    wifiCandidateFloor = null
                    wifiCandidateHits = 0
                }
            }

            val floorObj = bundle?.floors?.firstOrNull { it.levelCode == currentFloorCode }
            val floorWalls = bundle?.walls?.filter { it.floorId == floorObj?.id }.orEmpty()
            val floorAnchors = bundle?.anchors?.filter { it.floorId == floorObj?.id }.orEmpty()
            val activeGnss = freshGnssPointOrNull()

            if (bundle != null && (floorAnchors.isNotEmpty() || activeGnss != null)) {
                val summary = particleFilter.assimilateMeasurements(
                    headingDeg = lastYawDeg,
                    walls = floorWalls,
                    wifiRssiObservations = normalized,
                    anchors = floorAnchors,
                    gnssPoint = activeGnss,
                    gnssAccuracyM = gnssAccuracyM,
                )
                _pose.value = _pose.value.copy(
                    floorCode = currentFloorCode,
                    xM = summary.meanPoint.x,
                    yM = summary.meanPoint.y,
                    zM = currentZM,
                    floorSource = floorSource,
                    particleConfidence = summary.confidence,
                    particles = summary.sampleParticles,
                    wifiApCount = normalized.size,
                    wifiRssi = normalized,
                )
            } else {
                _pose.value = _pose.value.copy(
                    wifiApCount = normalized.size,
                    wifiRssi = normalized,
                )
            }
        }
    }

    fun setArVioTrackingActive(active: Boolean) {
        synchronized(stateLock) {
            arVioActive = active
            if (active) {
                lastVioHeartbeatMs = SystemClock.elapsedRealtime()
            }
        }
    }

    /**
     * Ingests metric 6-DoF Visual-Inertial Odometry deltas from ARCore when tracking is active,
     * keeping displacements strictly bounded by CAD walls & Multi-Wall Wi-Fi RSSI.
     */
    fun applyVisualOdometryDelta(dxM: Double, dyM: Double, dzM: Double) {
        if (!dxM.isFinite() || !dyM.isFinite() || !dzM.isFinite()) return
        synchronized(stateLock) {
            val nowMs = SystemClock.elapsedRealtime()
            if (lastRelockOrTransitionMs > 0L && (nowMs - lastRelockOrTransitionMs) < 180L) {
                // Ignore stale VIO deltas posted right before a QR relock or floor switch
                return
            }
            arVioActive = true
            lastVioHeartbeatMs = nowMs
            lastVioUpdateMs = nowMs
            val bundle = activeBundle
            val floorObj = bundle?.floors?.firstOrNull { it.levelCode == currentFloorCode }
            val floorWalls = bundle?.walls?.filter { it.floorId == floorObj?.id }.orEmpty()
            val floorAnchors = bundle?.anchors?.filter { it.floorId == floorObj?.id }.orEmpty()
            val floorNodes = bundle?.nodes?.filter { it.floorId == floorObj?.id }.orEmpty()
            val activeGnss = freshGnssPointOrNull()

            val summary = particleFilter.predictVectorAndCull(
                dxM = dxM,
                dyM = dyM,
                headingDeg = lastYawDeg,
                walls = floorWalls,
                wifiRssiObservations = latestWifiRssi,
                anchors = floorAnchors,
                gnssPoint = activeGnss,
                gnssAccuracyM = gnssAccuracyM,
                fallbackNodes = floorNodes,
            )

            if (!hasRealBaroSample && abs(dzM) < 0.8) {
                val floorElev = floorObj?.elevationM ?: currentZM
                currentZM = (currentZM + dzM * 0.5).coerceIn(floorElev - 1.5, floorElev + 3.8)
            }

            val pfAccuracy = ((100.0 - summary.confidence) * 0.11 + 0.28).coerceIn(0.28, 5.0)
            _pose.value = _pose.value.copy(
                floorCode = currentFloorCode,
                xM = summary.meanPoint.x,
                yM = summary.meanPoint.y,
                zM = currentZM,
                verticalVelocityMps = verticalVelocityMps,
                headingDeg = lastYawDeg,
                pitchDeg = lastPitchDeg,
                particleConfidence = summary.confidence,
                accuracyM = if (activeGnss != null && gnssAccuracyM < pfAccuracy) gnssAccuracyM else pfAccuracy,
                imuAccelRms = lastAccRms,
                baroHpa = baroHpa,
                mode = if (latestWifiRssi.isNotEmpty()) "AR-VIO+WiFi+PF" else "AR-VIO+PF",
                floorSource = floorSource,
                particles = summary.sampleParticles,
                wifiApCount = latestWifiRssi.size,
                wifiRssi = latestWifiRssi,
            )
        }
    }

    fun updateGnssAccuracy(accuracyM: Double) {
        synchronized(stateLock) {
            gnssAccuracyM = accuracyM
            val state = if (accuracyM < 6.0) "Outdoor GNSS" else "Indoor Standby"
            _pose.value = _pose.value.copy(gnssState = state)
        }
    }

    private fun processGnssFix(lat: Double, lng: Double, accuracyM: Double, gnssBearingDeg: Double?) {
        synchronized(stateLock) {
            gnssAccuracyM = accuracyM
            val state = when {
                accuracyM < 6.0 -> "Outdoor GNSS"
                accuracyM < 12.0 -> "Perimeter GNSS"
                else -> "Indoor Standby"
            }

            val bundle = activeBundle
            val bounds = activeBounds
            if (bundle == null || bounds == null) {
                _pose.value = _pose.value.copy(gnssState = state)
                return
            }

            val projected = GeodeticMath.wgs84ToBuildingXY(lat, lng, bundle.building, bounds)
            val insideOrPerimeter = projected != null &&
                projected.x in (bounds.minX - 18.0)..(bounds.maxX + 18.0) &&
                projected.y in (bounds.minY - 18.0)..(bounds.maxY + 18.0)

            if (projected != null && insideOrPerimeter && accuracyM <= 12.0) {
                lastGnssPoint = projected
                lastGnssTimeMs = SystemClock.elapsedRealtime()

                // Align initial heading with GNSS motion bearing outdoors if neither QR nor magnetometer locked yet
                if (gnssBearingDeg != null && !qrYawLocked && !yawOffsetInitialized &&
                    (hasGameRotVector || hasRotVector || lastAccelMagYawDeg != null)
                ) {
                    val mapBearing = ((gnssBearingDeg - bundle.building.rotationDeg) % 360.0 + 360.0) % 360.0
                    yawOffsetDeg = ((mapBearing - rawSensorYawDeg) % 360.0 + 360.0) % 360.0
                    yawOffsetInitialized = true
                }

                val floorObj = bundle.floors.firstOrNull { it.levelCode == currentFloorCode }
                val floorWalls = bundle.walls.filter { it.floorId == floorObj?.id }
                val floorAnchors = bundle.anchors.filter { it.floorId == floorObj?.id }

                val summary = particleFilter.assimilateMeasurements(
                    headingDeg = lastYawDeg,
                    walls = floorWalls,
                    wifiRssiObservations = latestWifiRssi,
                    anchors = floorAnchors,
                    gnssPoint = projected,
                    gnssAccuracyM = accuracyM,
                )

                val useGnssMode = accuracyM < 6.0
                _pose.value = _pose.value.copy(
                    xM = summary.meanPoint.x,
                    yM = summary.meanPoint.y,
                    accuracyM = if (useGnssMode) accuracyM else _pose.value.accuracyM,
                    particleConfidence = summary.confidence,
                    particles = summary.sampleParticles,
                    gnssState = state,
                    mode = if (useGnssMode) "GNSS Handover" else _pose.value.mode,
                )
            } else {
                _pose.value = _pose.value.copy(gnssState = state)
            }
        }
    }

    fun applyQrAnchorRelock(anchor: SpatialAnchor, floorCode: String) {
        synchronized(stateLock) {
            currentFloorCode = floorCode
            lastRelockOrTransitionMs = SystemClock.elapsedRealtime()
            yawOffsetDeg = ((anchor.headingDeg - rawSensorYawDeg) % 360.0 + 360.0) % 360.0
            yawOffsetInitialized = true
            qrYawLocked = true
            lastYawDeg = ((anchor.headingDeg % 360.0) + 360.0) % 360.0

            val bundle = activeBundle
            val targetFloor = bundle?.floors?.firstOrNull { it.levelCode == floorCode }
            val floorWalls = bundle?.walls?.filter { it.floorId == targetFloor?.id }.orEmpty()
            if (targetFloor != null) {
                currentZM = targetFloor.elevationM
                verticalVelocityMps = 0.0
                floorSource = "QR Relock"
                baroTracker.anchorKnownFloor(
                    floor = targetFloor,
                    measuredBaroHpa = if (hasRealBaroSample) baroHpa else null,
                )
            }

            particleFilter.resetAroundPose(
                xM = anchor.xM,
                yM = anchor.yM,
                headingDeg = lastYawDeg,
                spreadM = 0.22,
                walls = floorWalls,
            )
            _pose.value = _pose.value.copy(
                floorCode = floorCode,
                xM = anchor.xM,
                yM = anchor.yM,
                zM = currentZM,
                verticalVelocityMps = 0.0,
                headingDeg = lastYawDeg,
                accuracyM = 0.25,
                particleConfidence = 99.4,
                mode = "QR+PF",
                floorSource = "QR Relock",
                wifiApCount = latestWifiRssi.size,
                wifiRssi = latestWifiRssi,
            )
            AppLogger.i(
                "Sensors",
                "QR relock applied: floor=$floorCode z=${"%.2f".format(currentZM)}m pos=(${"%.2f".format(anchor.xM)},${"%.2f".format(anchor.yM)}) hdg=${"%.1f".format(lastYawDeg)}° baroOffsetAnchored=${baroTracker.isAnchored}",
            )
        }
    }

    fun start10mWalkCalibration() {
        synchronized(stateLock) {
            calibrationDeltaAccSum = 0.0
            calibrationDeltaAccSamples = 0
        }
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
        val deltaAcc = synchronized(stateLock) {
            if (calibrationDeltaAccSamples > 0) {
                (calibrationDeltaAccSum / calibrationDeltaAccSamples).coerceIn(1.2, 6.0)
            } else {
                (accelMax - accelMin).coerceIn(1.2, 6.0)
            }
        }
        weinbergK = (calibratedStep / deltaAcc.pow(0.25)).coerceIn(0.36, 0.58)
        _pose.value = _pose.value.copy(
            weinbergK = weinbergK,
            stepLengthM = calibratedStep,
            accuracyM = 0.62,
            particleConfidence = 98.1,
        )
        AppLogger.i(
            "Sensors",
            "10m calibration completed: steps=$steps, K=${"%.3f".format(weinbergK)}, stepLen=${"%.2f".format(calibratedStep)}m, meanDeltaAcc=${"%.2f".format(deltaAcc)}",
        )
        return Result.success(weinbergK)
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                val dynMag = sqrt(
                    event.values[0] * event.values[0] +
                        event.values[1] * event.values[1] +
                        event.values[2] * event.values[2].toDouble()
                )
                handleDynamicAcceleration(dynMag, event.timestamp)
            }

            Sensor.TYPE_ACCELEROMETER -> {
                synchronized(stateLock) {
                    lastAccelRaw = event.values.clone()
                }
                if (!hasLinearAccel) {
                    // Fallback when device lacks virtual TYPE_LINEAR_ACCELERATION: 3-axis LPF gravity removal
                    if (!gravityInit) {
                        gravityEstimate[0] = event.values[0]
                        gravityEstimate[1] = event.values[1]
                        gravityEstimate[2] = event.values[2]
                        gravityInit = true
                    } else {
                        val alpha = 0.8f
                        gravityEstimate[0] = alpha * gravityEstimate[0] + (1f - alpha) * event.values[0]
                        gravityEstimate[1] = alpha * gravityEstimate[1] + (1f - alpha) * event.values[1]
                        gravityEstimate[2] = alpha * gravityEstimate[2] + (1f - alpha) * event.values[2]
                    }
                    val lx = (event.values[0] - gravityEstimate[0]).toDouble()
                    val ly = (event.values[1] - gravityEstimate[1]).toDouble()
                    val lz = (event.values[2] - gravityEstimate[2]).toDouble()
                    handleDynamicAcceleration(sqrt(lx * lx + ly * ly + lz * lz), event.timestamp)
                }
            }

            Sensor.TYPE_MAGNETIC_FIELD -> {
                val bx = event.values[0].toDouble()
                val by = event.values[1].toDouble()
                val bz = event.values[2].toDouble()
                var accelSnapshot: FloatArray? = null
                var magSnapshot: FloatArray? = null
                synchronized(stateLock) {
                    magFieldNormUt = sqrt(bx * bx + by * by + bz * bz)
                    lastMagRaw = event.values.clone()
                    if (!hasGameRotVector && !hasRotVector) {
                        accelSnapshot = lastAccelRaw
                        magSnapshot = lastMagRaw
                    }
                }
                if (accelSnapshot != null && magSnapshot != null) {
                    val rotMatrix = FloatArray(9)
                    if (SensorManager.getRotationMatrix(rotMatrix, null, accelSnapshot, magSnapshot)) {
                        val bldgRot = activeBundle?.building?.rotationDeg ?: 0.0
                        val (magHeading, pitch) = OrientationMath.extractTiltInvariantHeadingDeg(rotMatrix, bldgRot)
                        synchronized(stateLock) {
                            lastMagHeadingDeg = magHeading
                            if (!hasGameRotVector && !hasRotVector) {
                                val smoothedRaw = OrientationMath.blendAngleDeg(
                                    lastAccelMagYawDeg ?: magHeading,
                                    magHeading,
                                    0.28,
                                )
                                lastAccelMagYawDeg = smoothedRaw
                                rawSensorYawDeg = smoothedRaw
                                lastYawDeg = if (yawOffsetInitialized) {
                                    (rawSensorYawDeg + yawOffsetDeg) % 360.0
                                } else {
                                    rawSensorYawDeg
                                }
                                lastPitchDeg = pitch
                                _pose.value = _pose.value.copy(
                                    headingDeg = lastYawDeg,
                                    pitchDeg = lastPitchDeg,
                                    imuAccelRms = lastAccRms,
                                )
                            }
                        }
                    }
                }
            }

            Sensor.TYPE_ROTATION_VECTOR -> {
                val rotMatrix = FloatArray(9)
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                val bldgRot = activeBundle?.building?.rotationDeg ?: 0.0
                val (magHeading, pitch) = OrientationMath.extractTiltInvariantHeadingDeg(rotMatrix, bldgRot)
                synchronized(stateLock) {
                    hasRotVector = true
                    lastMagHeadingDeg = magHeading
                    if (!hasGameRotVector) {
                        rawSensorYawDeg = magHeading
                        lastYawDeg = if (yawOffsetInitialized) {
                            (rawSensorYawDeg + yawOffsetDeg) % 360.0
                        } else {
                            magHeading
                        }
                        lastPitchDeg = pitch
                        _pose.value = _pose.value.copy(headingDeg = lastYawDeg, pitchDeg = lastPitchDeg, imuAccelRms = lastAccRms)
                    } else if (!qrYawLocked && magFieldNormUt in 22.0..68.0) {
                        if (!yawOffsetInitialized) {
                            yawOffsetDeg = ((magHeading - rawSensorYawDeg) % 360.0 + 360.0) % 360.0
                            yawOffsetInitialized = true
                        } else {
                            // Gentle complementary drift correction against true Earth magnetic heading
                            val targetOffset = ((magHeading - rawSensorYawDeg) % 360.0 + 360.0) % 360.0
                            yawOffsetDeg = OrientationMath.blendAngleDeg(yawOffsetDeg, targetOffset, 0.015)
                        }
                    }
                }
            }

            Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                val rotMatrix = FloatArray(9)
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                val bldgRot = activeBundle?.building?.rotationDeg ?: 0.0
                val (gameHeading, pitch) = OrientationMath.extractTiltInvariantHeadingDeg(rotMatrix, bldgRot)
                synchronized(stateLock) {
                    hasGameRotVector = true
                    rawSensorYawDeg = gameHeading
                    if (!yawOffsetInitialized && !qrYawLocked && lastMagHeadingDeg != null && magFieldNormUt in 22.0..68.0) {
                        yawOffsetDeg = ((lastMagHeadingDeg!! - rawSensorYawDeg) % 360.0 + 360.0) % 360.0
                        yawOffsetInitialized = true
                    }
                    lastYawDeg = (rawSensorYawDeg + yawOffsetDeg) % 360.0
                    lastPitchDeg = pitch
                    _pose.value = _pose.value.copy(
                        headingDeg = lastYawDeg,
                        pitchDeg = lastPitchDeg,
                        imuAccelRms = lastAccRms,
                    )
                }
            }

            Sensor.TYPE_PRESSURE -> {
                val rawPressure = event.values[0].toDouble()
                val nowMs = SystemClock.elapsedRealtime()
                synchronized(stateLock) {
                    hasRealBaroSample = true
                    baroHpa = rawPressure
                    val bundle = activeBundle
                    if (bundle != null && bundle.floors.isNotEmpty()) {
                        val wifiScores = WifiFloorScorer.scoreFloors(latestWifiRssi, bundle.anchors, bundle.floors)
                        val baroRes = baroTracker.onPressureSample(rawPressure, nowMs, bundle.floors, wifiScores)
                        baroHpa = baroRes.smoothedBaroHpa
                        currentZM = baroRes.estimatedZM
                        verticalVelocityMps = baroRes.verticalVelocityMps
                        floorSource = baroRes.source

                        if (baroRes.floorChanged) {
                            val prevFloorObj = bundle.floors.firstOrNull { it.levelCode == baroRes.previousFloorCode }
                            val newFloorObj = bundle.floors.firstOrNull { it.levelCode == baroRes.floorCode }
                            currentFloorCode = baroRes.floorCode
                            lastRelockOrTransitionMs = nowMs

                            val prevNodes = bundle.nodes.filter { it.floorId == prevFloorObj?.id }
                            val newNodes = bundle.nodes.filter { it.floorId == newFloorObj?.id }
                            val newWalls = bundle.walls.filter { it.floorId == newFloorObj?.id }

                            val (newMean, transitionDetail) = particleFilter.transitionToFloor(
                                headingDeg = lastYawDeg,
                                verticalVelocityMps = baroRes.verticalVelocityMps,
                                prevFloorNodes = prevNodes,
                                targetFloorNodes = newNodes,
                                targetFloorWalls = newWalls,
                            )
                            floorSource = "${baroRes.source} ($transitionDetail)"
                            AppLogger.i(
                                "Sensors",
                                "3D floor switch ${baroRes.previousFloorCode}->${baroRes.floorCode} z=${"%.2f".format(currentZM)}m vz=${"%.2f".format(verticalVelocityMps)}m/s ($floorSource)",
                            )
                            _pose.value = _pose.value.copy(
                                baroHpa = baroHpa,
                                floorCode = currentFloorCode,
                                xM = newMean.x,
                                yM = newMean.y,
                                zM = currentZM,
                                verticalVelocityMps = verticalVelocityMps,
                                floorSource = floorSource,
                            )
                            return
                        }
                    }
                    _pose.value = _pose.value.copy(
                        baroHpa = baroHpa,
                        floorCode = currentFloorCode,
                        zM = currentZM,
                        verticalVelocityMps = verticalVelocityMps,
                        floorSource = floorSource,
                    )
                }
            }

            Sensor.TYPE_STEP_DETECTOR -> onStepDetected()
        }
    }

    private fun handleDynamicAcceleration(dynMag: Double, timestampNs: Long) {
        var triggerStep = false
        synchronized(stateLock) {
            if (!accelBaselineInit || (timestampNs - lastAccelExtremumResetNs) > 2_200_000_000L) {
                accelMin = dynMag
                accelMax = dynMag
                accelBaselineInit = true
                lastAccelExtremumResetNs = timestampNs
            } else {
                if (dynMag < accelMin) accelMin = dynMag
                if (dynMag > accelMax) accelMax = dynMag
            }
            lastAccRms = (lastAccRms * 0.85 + dynMag * 0.15).coerceIn(0.0, 6.0)

            // Fallback ZUPT + Peak-to-Valley step detection when device lacks hardware TYPE_STEP_DETECTOR
            if (!hasHardwareStepDetector) {
                val peakToValley = accelMax - accelMin
                val rawAbove = dynMag > 1.45
                val qualifiedPeak = rawAbove && peakToValley >= 1.65 && lastAccRms > 0.25
                if (qualifiedPeak && !prevAccelAboveThreshold && (timestampNs - lastPeakStepTimeNs) > 280_000_000L) {
                    lastPeakStepTimeNs = timestampNs
                    triggerStep = true
                }
                prevAccelAboveThreshold = rawAbove
            }
        }
        if (triggerStep) {
            onStepDetected()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        if (sensor?.type == Sensor.TYPE_MAGNETIC_FIELD && accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) {
            AppLogger.logThrottled("mag_unreliable", 8000L, LogLevel.DEBUG, "Sensors", "Magnetometer unreliable; relying on GameRotationVector")
        }
    }

    private fun freshGnssPointOrNull(): Point2D? {
        val pt = lastGnssPoint ?: return null
        val ageMs = SystemClock.elapsedRealtime() - lastGnssTimeMs
        return if (ageMs in 0..5000L && gnssAccuracyM <= 12.0) pt else null
    }

    private fun onStepDetected() {
        synchronized(stateLock) {
            val deltaAcc = (accelMax - accelMin).coerceIn(1.2, 5.5)
            accelBaselineInit = false
            if (_isCalibrating10m.value) {
                _calibrationSteps.value = _calibrationSteps.value + 1
                calibrationDeltaAccSum += deltaAcc
                calibrationDeltaAccSamples++
            }
            val nowMs = SystemClock.elapsedRealtime()
            val vioDrivingMotion = (arVioActive && (nowMs - lastVioHeartbeatMs) < 1200L) ||
                (lastVioUpdateMs > 0L && (nowMs - lastVioUpdateMs) < 850L)
            if (vioDrivingMotion) {
                // ARCore 6-DoF VIO is actively driving metric XY displacement; prevent double step displacement
                return
            }
            val stepLen = (weinbergK * deltaAcc.pow(0.25)).coerceIn(0.45, 0.90)

            val bundle = activeBundle
            val floorObj = bundle?.floors?.firstOrNull { it.levelCode == currentFloorCode }
            val floorWalls = bundle?.walls?.filter { it.floorId == floorObj?.id }.orEmpty()
            val floorAnchors = bundle?.anchors?.filter { it.floorId == floorObj?.id }.orEmpty()
            val floorNodes = bundle?.nodes?.filter { it.floorId == floorObj?.id }.orEmpty()
            val activeGnss = freshGnssPointOrNull()

            val summary = particleFilter.predictAndCull(
                stepLengthM = stepLen,
                headingDeg = lastYawDeg,
                verticalVelocityMps = verticalVelocityMps,
                walls = floorWalls,
                wifiRssiObservations = latestWifiRssi,
                anchors = floorAnchors,
                gnssPoint = activeGnss,
                gnssAccuracyM = gnssAccuracyM,
                fallbackNodes = floorNodes,
            )

            val pfAccuracy = ((100.0 - summary.confidence) * 0.14 + 0.35).coerceIn(0.35, 6.5)
            val blendedMode = when {
                activeGnss != null && gnssAccuracyM < 6.0 -> "GNSS+PDR+PF"
                abs(verticalVelocityMps) >= 0.18 -> "3D-Stair+PF"
                latestWifiRssi.isNotEmpty() -> "PDR+WiFi+PF"
                else -> "PDR+PF"
            }

            _pose.value = _pose.value.copy(
                floorCode = currentFloorCode,
                xM = summary.meanPoint.x,
                yM = summary.meanPoint.y,
                zM = currentZM,
                verticalVelocityMps = verticalVelocityMps,
                headingDeg = lastYawDeg,
                pitchDeg = lastPitchDeg,
                stepLengthM = stepLen,
                weinbergK = weinbergK,
                particleConfidence = summary.confidence,
                accuracyM = if (activeGnss != null && gnssAccuracyM < pfAccuracy) gnssAccuracyM else pfAccuracy,
                imuAccelRms = lastAccRms,
                baroHpa = baroHpa,
                mode = blendedMode,
                floorSource = floorSource,
                particles = summary.sampleParticles,
                wifiApCount = latestWifiRssi.size,
                wifiRssi = latestWifiRssi,
            )
        }
    }
}
