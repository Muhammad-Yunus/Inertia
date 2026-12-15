package com.inertia.ips.engine

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.inertia.ips.data.BuildingBundle
import com.inertia.ips.data.PoseEstimate
import com.inertia.ips.data.SpatialAnchor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

class SensorFusionEngine(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val particleFilter = ParticleFilter(250)

    private val _pose = MutableStateFlow(PoseEstimate())
    val pose: StateFlow<PoseEstimate> = _pose.asStateFlow()

    private var activeBundle: BuildingBundle? = null
    private var accelMin = 9.81
    private var accelMax = 9.81
    private var weinbergK = 0.48
    private var lastYawDeg = 142.4
    private var currentFloorCode = "2F"
    private var baroHpa = 1012.4
    private var lastAccRms = 1.45
    private var gnssAccuracyM = 18.0
    private var latestWifiRssi: Map<String, Int> = emptyMap()

    fun setBuildingBundle(bundle: BuildingBundle) {
        activeBundle = bundle
        val preferredFloor = bundle.floors.firstOrNull { it.levelCode == currentFloorCode }
            ?: bundle.floors.firstOrNull()
        val startNode = bundle.nodes.firstOrNull { it.code == "N-210" }
            ?: bundle.nodes.firstOrNull { it.floorId == preferredFloor?.id }
            ?: bundle.nodes.firstOrNull()

        if (preferredFloor != null && startNode != null) {
            currentFloorCode = preferredFloor.levelCode
            baroHpa = preferredFloor.baselinePressureHpa
            particleFilter.resetAroundPose(startNode.xM, startNode.yM, lastYawDeg, spreadM = 0.35)
            val floorWifi = resolveFloorWifiRssi(startNode.xM, startNode.yM, preferredFloor.id, bundle)
            _pose.value = _pose.value.copy(
                floorCode = currentFloorCode,
                xM = startNode.xM,
                yM = startNode.yM,
                baroHpa = baroHpa,
                wifiApCount = floorWifi.size,
                wifiRssi = floorWifi,
            )
        }
    }

    fun start50HzSensors() {
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val stepDetector = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        val rotVector = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        val pressure = sensorManager.getDefaultSensor(Sensor.TYPE_PRESSURE)

        accel?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        stepDetector?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        rotVector?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        pressure?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    fun stopSensors() {
        sensorManager.unregisterListener(this)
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
        val state = if (accuracyM < 6.0) "Outdoor GNSS" else "Standby"
        _pose.value = _pose.value.copy(gnssState = state)
    }

    fun applyQrAnchorRelock(anchor: SpatialAnchor, floorCode: String) {
        currentFloorCode = floorCode
        lastYawDeg = anchor.headingDeg
        particleFilter.resetAroundPose(anchor.xM, anchor.yM, anchor.headingDeg, spreadM = 0.22)
        val bundle = activeBundle
        val floorWifi = if (bundle != null) resolveFloorWifiRssi(anchor.xM, anchor.yM, anchor.floorId, bundle) else latestWifiRssi
        _pose.value = _pose.value.copy(
            floorCode = floorCode,
            xM = anchor.xM,
            yM = anchor.yM,
            headingDeg = anchor.headingDeg,
            accuracyM = 0.25,
            particleConfidence = 99.4,
            mode = "QR+PF",
            wifiApCount = floorWifi.size,
            wifiRssi = floorWifi,
        )
    }

    fun apply10mWalkCalibration(measuredSteps: Int) {
        val safeSteps = measuredSteps.coerceIn(8, 28)
        val calibratedStep = 10.0 / safeSteps
        val deltaAcc = (accelMax - accelMin).coerceIn(1.2, 6.0)
        weinbergK = (calibratedStep / deltaAcc.pow(0.25)).coerceIn(0.36, 0.58)
        _pose.value = _pose.value.copy(
            weinbergK = weinbergK,
            stepLengthM = calibratedStep,
            accuracyM = 0.62,
            particleConfidence = 98.1,
        )
    }

    fun simulateStep() {
        onStepDetected()
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_ACCELEROMETER -> {
                val mag = sqrt(
                    event.values[0] * event.values[0] +
                        event.values[1] * event.values[1] +
                        event.values[2] * event.values[2].toDouble()
                )
                if (mag < accelMin) accelMin = mag
                if (mag > accelMax) accelMax = mag
                lastAccRms = (lastAccRms * 0.85 + mag * 0.15).coerceIn(0.4, 4.5)
            }

            Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                val rotMatrix = FloatArray(9)
                val orientation = FloatArray(3)
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                SensorManager.getOrientation(rotMatrix, orientation)
                lastYawDeg = ((orientation[0] * 180.0 / PI) + 360.0) % 360.0
                _pose.value = _pose.value.copy(headingDeg = lastYawDeg, imuAccelRms = lastAccRms)
            }

            Sensor.TYPE_PRESSURE -> {
                baroHpa = event.values[0].toDouble()
                val bundle = activeBundle
                if (bundle != null && bundle.floors.isNotEmpty()) {
                    val closestFloor = bundle.floors.minByOrNull { abs(it.baselinePressureHpa - baroHpa) }
                    if (closestFloor != null && closestFloor.levelCode != currentFloorCode) {
                        currentFloorCode = closestFloor.levelCode
                    }
                }
                _pose.value = _pose.value.copy(baroHpa = baroHpa, floorCode = currentFloorCode)
            }

            Sensor.TYPE_STEP_DETECTOR -> onStepDetected()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun onStepDetected() {
        val deltaAcc = (accelMax - accelMin).coerceIn(1.5, 5.5)
        val stepLen = (weinbergK * deltaAcc.pow(0.25)).coerceIn(0.48, 0.88)
        accelMin = 9.81
        accelMax = 9.81

        val bundle = activeBundle
        val floorObj = bundle?.floors?.firstOrNull { it.levelCode == currentFloorCode }
        val floorWalls = bundle?.walls?.filter { it.floorId == floorObj?.id }.orEmpty()
        val floorAnchors = bundle?.anchors?.filter { it.floorId == floorObj?.id }.orEmpty()
        val observedWifi = if (latestWifiRssi.isNotEmpty()) {
            latestWifiRssi
        } else if (bundle != null && floorObj != null) {
            resolveFloorWifiRssi(_pose.value.xM, _pose.value.yM, floorObj.id, bundle)
        } else {
            emptyMap()
        }

        val (meanPoint, confidence, sampleParticles) = particleFilter.predictAndCull(
            stepLengthM = stepLen,
            headingDeg = lastYawDeg,
            walls = floorWalls,
            wifiRssiObservations = observedWifi,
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
            wifiApCount = observedWifi.size,
            wifiRssi = observedWifi,
        )
    }

    private fun resolveFloorWifiRssi(
        xM: Double,
        yM: Double,
        floorId: String,
        bundle: BuildingBundle,
    ): Map<String, Int> {
        if (latestWifiRssi.isNotEmpty()) return latestWifiRssi
        return bundle.anchors
            .filter { it.floorId == floorId && it.anchorType == "wifi" && it.bssid.isNotBlank() }
            .associate { ap ->
                val dist = hypot(xM - ap.xM, yM - ap.yM).coerceAtLeast(1.0)
                val rssi = (ap.txPowerDbm - 22.0 * log10(dist)).roundToInt().coerceIn(-95, -30)
                ap.bssid to rssi
            }
    }
}
