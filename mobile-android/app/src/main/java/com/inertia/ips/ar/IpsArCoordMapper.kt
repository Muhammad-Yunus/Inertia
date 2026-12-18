package com.inertia.ips.ar

import com.google.ar.core.Pose
import com.inertia.ips.diagnostics.AppLogger
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Rigid 2D Euclidean mapping between building floor coordinates (meters, +X East / +Y South,
 * compass bearing 0 deg = North / -Y) and ARCore 3D right-handed world space (+X right, +Y up, -Z forward).
 */
class IpsArCoordMapper {

    private var calibrated = false
    private var lastFloorCode = ""
    private var lastAlignToken = -1
    private var lastCalibrationIpsX = 0.0
    private var lastCalibrationIpsY = 0.0
    private var lastMode = ""

    private var originIpsX = 0.0
    private var originIpsY = 0.0
    private var ipsSin = 0.0
    private var ipsCos = 1.0

    private var originArX = 0f
    private var originArZ = 0f
    private var fwdArX = 0f
    private var fwdArZ = -1f
    private var rightArX = 1f
    private var rightArZ = 0f

    val isCalibrated: Boolean
        get() = calibrated

    fun reset() {
        if (calibrated) {
            AppLogger.d("ARCore", "World coordinate mapper reset")
        }
        calibrated = false
    }

    /**
     * Ensures world alignment is initialized and automatically recalibrates on floor switch,
     * QR anchor relock jump, or explicit user realignment.
     * @return true if calibration or recalibration occurred on this frame.
     */
    fun ensureAligned(
        cameraPose: Pose,
        ipsX: Double,
        ipsY: Double,
        ipsHeadingDeg: Double,
        floorCode: String,
        mode: String,
        alignToken: Int,
    ): Boolean {
        if (!ipsX.isFinite() || !ipsY.isFinite() || !ipsHeadingDeg.isFinite()) {
            AppLogger.logThrottled(
                "ar_invalid_ips_pose",
                5000L,
                com.inertia.ips.diagnostics.LogLevel.WARN,
                "ARCore",
                "Skipped AR calibration due to non-finite IPS pose ($ipsX, $ipsY, $ipsHeadingDeg)",
            )
            return false
        }

        val qrJustRelocked = mode == "QR+PF" && lastMode != "QR+PF"
        val floorChanged = calibrated && floorCode != lastFloorCode
        val tokenChanged = calibrated && alignToken != lastAlignToken
        val largePoseJump = calibrated && hypot(ipsX - lastCalibrationIpsX, ipsY - lastCalibrationIpsY) > 4.5 && mode == "QR+PF"
        var recalibratedNow = false

        if (!calibrated || qrJustRelocked || floorChanged || tokenChanged || largePoseJump) {
            val zAxis = cameraPose.zAxis
            val rawFwdX = -zAxis[0]
            val rawFwdZ = -zAxis[2]
            val horizLen = hypot(rawFwdX.toDouble(), rawFwdZ.toDouble()).toFloat()
            if (!horizLen.isFinite() || horizLen < 0.05f) {
                AppLogger.logThrottled(
                    "ar_vertical_pitch_hold",
                    3000L,
                    com.inertia.ips.diagnostics.LogLevel.DEBUG,
                    "ARCore",
                    "Waiting for horizontal camera azimuth before calibrating AR world (horizLen=$horizLen)",
                )
                return false
            }

            fwdArX = rawFwdX / horizLen
            fwdArZ = rawFwdZ / horizLen
            // Right vector in XZ plane = Forward x Up(0, 1, 0) = (-fwdZ, fwdX)
            rightArX = -fwdArZ
            rightArZ = fwdArX

            originArX = cameraPose.tx()
            originArZ = cameraPose.tz()

            originIpsX = ipsX
            originIpsY = ipsY
            val rad = ipsHeadingDeg * PI / 180.0
            ipsSin = sin(rad)
            ipsCos = cos(rad)

            val reason = when {
                !calibrated -> "initial"
                tokenChanged -> "manual-realign"
                floorChanged -> "floor-switch($lastFloorCode->$floorCode)"
                qrJustRelocked || largePoseJump -> "qr-relock"
                else -> "update"
            }

            calibrated = true
            recalibratedNow = true
            lastFloorCode = floorCode
            lastAlignToken = alignToken
            lastCalibrationIpsX = ipsX
            lastCalibrationIpsY = ipsY

            AppLogger.i(
                "ARCore",
                "World calibrated [$reason]: floor=$floorCode ips=(${"%.2f".format(ipsX)},${"%.2f".format(ipsY)},${"%.1f".format(ipsHeadingDeg)}°) arOrigin=(${"%.2f".format(originArX)},${"%.2f".format(originArZ)})",
            )
        }
        lastMode = mode
        return recalibratedNow
    }

    /**
     * Exact orthogonal inverse: transforms a horizontal ARCore VIO displacement (dxAr, dzAr)
     * into a metric building floor displacement (dxIps, dyIps) in (+X East, +Y South) coordinates.
     */
    fun arDeltaToIpsDelta(dxAr: Float, dzAr: Float): Pair<Double, Double> {
        if (!calibrated || !dxAr.isFinite() || !dzAr.isFinite()) return 0.0 to 0.0
        val rightDist = (dxAr * rightArX + dzAr * rightArZ).toDouble()
        val forwardDist = (dxAr * fwdArX + dzAr * fwdArZ).toDouble()
        val dxIps = forwardDist * ipsSin + rightDist * ipsCos
        val dyIps = -forwardDist * ipsCos + rightDist * ipsSin
        return if (dxIps.isFinite() && dyIps.isFinite()) dxIps to dyIps else 0.0 to 0.0
    }

    /**
     * Maps an IPS floor coordinate (xM, yM) at world elevation yAr to ARCore (x, y, z).
     */
    fun toArWorld(xM: Double, yM: Double, yAr: Float): FloatArray {
        val safeX = if (xM.isFinite()) xM else originIpsX
        val safeY = if (yM.isFinite()) yM else originIpsY
        val safeYAr = if (yAr.isFinite()) yAr else -1.45f

        val dx = safeX - originIpsX
        val dy = safeY - originIpsY

        // IPS forward unit vector = (sin(h), -cos(h)), right unit vector = (cos(h), sin(h))
        val forwardDist = (dx * ipsSin - dy * ipsCos).toFloat()
        val rightDist = (dx * ipsCos + dy * ipsSin).toFloat()

        return floatArrayOf(
            originArX + rightDist * rightArX + forwardDist * fwdArX,
            safeYAr,
            originArZ + rightDist * rightArZ + forwardDist * fwdArZ,
        )
    }
}
