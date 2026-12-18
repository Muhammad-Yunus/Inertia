package com.inertia.ips.ar

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.display.DisplayManager
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Surface
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.inertia.ips.data.NavNode
import com.inertia.ips.data.PoseEstimate
import com.inertia.ips.data.SpatialAnchor
import com.inertia.ips.data.WallPolygon
import com.inertia.ips.diagnostics.AppLogger
import com.inertia.ips.diagnostics.LogLevel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

data class ArSceneSnapshot(
    val pose: PoseEstimate,
    val floorWaypoints: List<NavNode>,
    val destinationNode: NavNode?,
    val floorWalls: List<WallPolygon>,
    val floorAnchors: List<SpatialAnchor>,
    val floorCeilingHeightM: Float,
    val alignToken: Int,
)

data class ArTrackingHudState(
    val tracking: Boolean = false,
    val planeLocked: Boolean = false,
    val detectedPlaneCount: Int = 0,
    val worldAligned: Boolean = false,
    val failureHint: String? = null,
)

class ArCoreWalkthroughRenderer(
    private val context: Context,
    private val onTrackingUpdated: (ArTrackingHudState) -> Unit,
    private val onQrDetected: (String) -> Unit,
    private val onRuntimeFallbackRequested: (String) -> Unit,
    private val onVisualOdometryDelta: (Double, Double, Double) -> Unit = { _, _, _ -> },
) : GLSurfaceView.Renderer {

    private val sessionLock = ReentrantLock()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var session: Session? = null

    @Volatile
    private var latestSnapshot: ArSceneSnapshot? = null

    @Volatile
    private var released = false

    private val coordMapper = IpsArCoordMapper()
    private val barcodeScanner = BarcodeScanning.getClient()
    private val qrScanInFlight = AtomicBoolean(false)
    private var lastQrScanAttemptMs = 0L
    private var lastDetectedQrCode = ""
    private var lastDetectedQrTimeMs = 0L

    private var viewportWidth = 1
    private var viewportHeight = 1
    private var displayRotation = Surface.ROTATION_0

    @Volatile
    private var viewportChanged = false

    private var cameraTextureId = -1
    private var bgProgram = 0
    private var bgPosLoc = 0
    private var bgTexLoc = 0
    private var bgSamplerLoc = 0

    private var objProgram = 0
    private var objMvpLoc = 0
    private var objPosLoc = 0
    private var objColorLoc = 0
    private var glReady = false

    private val quadCoords = floatBufferOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val quadTexCoordsTransformed = ByteBuffer.allocateDirect(4 * 2 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
    private var texCoordsInitialized = false

    // Reusable native buffer and scratch lists (zero per-frame direct buffer allocations)
    private var scratchFloatCap = 8192
    private var scratchFloatBuf: FloatBuffer = ByteBuffer.allocateDirect(scratchFloatCap * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
    private val wallTriVerts = ArrayList<Float>(1024)
    private val wallLineVerts = ArrayList<Float>(512)
    private val ribbonVerts = ArrayList<Float>(512)
    private val chevronVerts = ArrayList<Float>(512)
    private val beaconVerts = ArrayList<Float>(512)
    private val beaconLines = ArrayList<Float>(128)

    private val viewMatrix = FloatArray(16)
    private val projMatrix = FloatArray(16)
    private val vpMatrix = FloatArray(16)

    private var smoothedFloorY = -1.45f
    private var floorPlaneLocked = false
    private var lastHudPushMs = 0L
    private val startTimeNs = System.nanoTime()
    private var consecutiveFrameErrors = 0
    private var lastLoggedTracking: Boolean? = null
    private var lastLoggedFailure: TrackingFailureReason? = null
    private var lastLoggedPlaneLock = false

    private var hasVioRef = false
    private var lastVioCamX = 0f
    private var lastVioCamY = 0f
    private var lastVioCamZ = 0f

    private val backSensorOrientationDeg: Int by lazy { resolveBackCameraSensorOrientation() }

    private val displayManager: DisplayManager? by lazy {
        context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) {
                viewportChanged = true
            }
        }
    }

    fun registerDisplayListener() {
        runCatching { displayManager?.registerDisplayListener(displayListener, null) }
            .onFailure { AppLogger.w("ARCore", "Failed registering DisplayListener", it) }
    }

    fun unregisterDisplayListener() {
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
    }

    fun setSession(arSession: Session?) {
        sessionLock.lock()
        try {
            session = arSession
            viewportChanged = true
            texCoordsInitialized = false
            consecutiveFrameErrors = 0
            if (arSession == null) {
                coordMapper.reset()
                floorPlaneLocked = false
                hasVioRef = false
                lastLoggedTracking = null
                lastLoggedFailure = null
                lastLoggedPlaneLock = false
            } else {
                AppLogger.i("ARCore", "ARCore Session bound to OpenGL renderer")
            }
        } finally {
            sessionLock.unlock()
        }
    }

    fun withSessionLock(block: (Session?) -> Unit) {
        sessionLock.lock()
        try {
            block(session)
        } finally {
            sessionLock.unlock()
        }
    }

    fun updateSceneSnapshot(snapshot: ArSceneSnapshot) {
        latestSnapshot = snapshot
    }

    fun onViewportRotationMaybeChanged() {
        viewportChanged = true
    }

    fun releaseScanner() {
        released = true
        runCatching { barcodeScanner.close() }
            .onFailure { AppLogger.w("QR", "Error closing AR ML Kit barcode scanner", it) }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.08f, 0.08f, 0.1f, 1f)
        glReady = false
        texCoordsInitialized = false
        viewportChanged = true

        val texIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        cameraTextureId = texIds[0]
        if (cameraTextureId <= 0) {
            AppLogger.e("OpenGL", "glGenTextures returned invalid camera texture ID: $cameraTextureId")
            onRuntimeFallbackRequested("OpenGL texture kamera gagal diinisialisasi.")
            return
        }

        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)

        bgProgram = createProgram("bg", BG_VERTEX_SHADER, BG_FRAGMENT_SHADER)
        objProgram = createProgram("obj", OBJ_VERTEX_SHADER, OBJ_FRAGMENT_SHADER)
        if (bgProgram == 0 || objProgram == 0) {
            AppLogger.e("OpenGL", "Shader compilation/linking failed (bgProgram=$bgProgram, objProgram=$objProgram)")
            onRuntimeFallbackRequested("Shader OpenGL ES ARCore gagal dikompilasi di GPU perangkat ini.")
            return
        }

        bgPosLoc = GLES20.glGetAttribLocation(bgProgram, "a_Position")
        bgTexLoc = GLES20.glGetAttribLocation(bgProgram, "a_TexCoord")
        bgSamplerLoc = GLES20.glGetUniformLocation(bgProgram, "sTexture")

        objMvpLoc = GLES20.glGetUniformLocation(objProgram, "u_MvpMatrix")
        objPosLoc = GLES20.glGetAttribLocation(objProgram, "a_Position")
        objColorLoc = GLES20.glGetAttribLocation(objProgram, "a_Color")

        glReady = true
        checkGlError("onSurfaceCreated")
        AppLogger.i("OpenGL", "ARCore GL surface & shaders initialized (texId=$cameraTextureId)")
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        viewportChanged = true
        texCoordsInitialized = false
        AppLogger.d("OpenGL", "ARCore viewport changed: ${viewportWidth}x${viewportHeight}")
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        if (!glReady || cameraTextureId <= 0) return

        // Non-blocking lock prevents native libarcore_sdk_c race when MainThread pauses/closes Session
        if (!sessionLock.tryLock()) return
        try {
            val activeSession = session ?: return

            if (viewportChanged) {
                viewportChanged = false
                displayRotation = readDisplayRotation()
                activeSession.setCameraTextureName(cameraTextureId)
                activeSession.setDisplayGeometry(displayRotation, viewportWidth, viewportHeight)
            }

            val frame: Frame = try {
                activeSession.update()
            } catch (camErr: CameraNotAvailableException) {
                consecutiveFrameErrors++
                AppLogger.logThrottled(
                    "ar_cam_unavail",
                    1500L,
                    LogLevel.ERROR,
                    "ARCore",
                    "CameraNotAvailableException during frame.update() (#$consecutiveFrameErrors)",
                    camErr,
                )
                if (consecutiveFrameErrors >= 12) {
                    onRuntimeFallbackRequested("Kamera direbut proses lain (CameraNotAvailable) — beralih ke fallback.")
                }
                return
            } catch (err: Throwable) {
                consecutiveFrameErrors++
                AppLogger.logThrottled(
                    "ar_frame_err",
                    2000L,
                    LogLevel.WARN,
                    "ARCore",
                    "Frame update error (#$consecutiveFrameErrors): ${err.javaClass.simpleName}: ${err.message}",
                    err,
                )
                if (consecutiveFrameErrors >= 20) {
                    onRuntimeFallbackRequested("ARCore frame update gagal berulang (${err.javaClass.simpleName}).")
                }
                return
            }

            consecutiveFrameErrors = 0
            drawCameraBackground(frame)

            val camera = frame.camera
            val tracking = camera.trackingState == TrackingState.TRACKING
            val failureReason = if (!tracking) camera.trackingFailureReason else TrackingFailureReason.NONE
            val planes = activeSession.getAllTrackables(Plane::class.java)
                .filter { it.type == Plane.Type.HORIZONTAL_UPWARD_FACING && it.trackingState == TrackingState.TRACKING }

            if (lastLoggedTracking != tracking || (!tracking && lastLoggedFailure != failureReason)) {
                lastLoggedTracking = tracking
                lastLoggedFailure = failureReason
                if (tracking) {
                    AppLogger.i("ARCore", "VIO tracking acquired (horizontalPlanes=${planes.size})")
                } else {
                    AppLogger.w("ARCore", "ARCore tracking paused: reason=$failureReason")
                }
            }

            if (tracking) {
                val camPose = camera.pose
                val floorPlane = planes
                    .filter { it.centerPose.ty() < camPose.ty() - 0.55f }
                    .minByOrNull { kotlin.math.abs((camPose.ty() - 1.45f) - it.centerPose.ty()) }
                if (floorPlane != null) {
                    val targetY = floorPlane.centerPose.ty()
                    if (targetY.isFinite()) {
                        smoothedFloorY = if (floorPlaneLocked) smoothedFloorY * 0.85f + targetY * 0.15f else targetY
                        if (!floorPlaneLocked) {
                            AppLogger.i("ARCore", "Floor plane locked at y=${"%.2f".format(smoothedFloorY)}m")
                        }
                        floorPlaneLocked = true
                    }
                } else if (!floorPlaneLocked) {
                    smoothedFloorY = camPose.ty() - 1.45f
                }

                if (lastLoggedPlaneLock != floorPlaneLocked) {
                    lastLoggedPlaneLock = floorPlaneLocked
                }

                latestSnapshot?.let { snap ->
                    val recalibrated = coordMapper.ensureAligned(
                        cameraPose = camPose,
                        ipsX = snap.pose.xM,
                        ipsY = snap.pose.yM,
                        ipsHeadingDeg = snap.pose.headingDeg,
                        floorCode = snap.pose.floorCode,
                        mode = snap.pose.mode,
                        alignToken = snap.alignToken,
                    )
                    if (recalibrated) {
                        lastVioCamX = camPose.tx()
                        lastVioCamY = camPose.ty()
                        lastVioCamZ = camPose.tz()
                        hasVioRef = true
                    }

                    if (coordMapper.isCalibrated) {
                        if (!hasVioRef) {
                            lastVioCamX = camPose.tx()
                            lastVioCamY = camPose.ty()
                            lastVioCamZ = camPose.tz()
                            hasVioRef = true
                        } else {
                            val dxAr = camPose.tx() - lastVioCamX
                            val dyAr = camPose.ty() - lastVioCamY
                            val dzAr = camPose.tz() - lastVioCamZ
                            val horizMove = hypot(dxAr.toDouble(), dzAr.toDouble())
                            if (horizMove >= 1.8) {
                                // Guard against ARCore relocalization jump polluting the particle filter
                                lastVioCamX = camPose.tx()
                                lastVioCamY = camPose.ty()
                                lastVioCamZ = camPose.tz()
                            } else if (horizMove >= 0.16) {
                                val (dxIps, dyIps) = coordMapper.arDeltaToIpsDelta(dxAr, dzAr)
                                lastVioCamX = camPose.tx()
                                lastVioCamY = camPose.ty()
                                lastVioCamZ = camPose.tz()
                                if (dxIps.isFinite() && dyIps.isFinite() && dyAr.isFinite()) {
                                    mainHandler.post { onVisualOdometryDelta(dxIps, dyIps, dyAr.toDouble()) }
                                }
                            }
                        }
                        camera.getViewMatrix(viewMatrix, 0)
                        camera.getProjectionMatrix(projMatrix, 0, 0.1f, 120.0f)
                        Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)
                        drawArScene3D(snap, smoothedFloorY)
                    }
                }
            } else {
                hasVioRef = false
            }

            maybeScanQrFromArFrame(frame)

            val nowMs = System.currentTimeMillis()
            if (nowMs - lastHudPushMs > 280L) {
                lastHudPushMs = nowMs
                val nextHud = ArTrackingHudState(
                    tracking = tracking,
                    planeLocked = floorPlaneLocked,
                    detectedPlaneCount = planes.size,
                    worldAligned = coordMapper.isCalibrated,
                    failureHint = failureHintText(failureReason),
                )
                mainHandler.post { onTrackingUpdated(nextHud) }
            }
        } finally {
            sessionLock.unlock()
        }
    }

    private fun failureHintText(reason: TrackingFailureReason): String? = when (reason) {
        TrackingFailureReason.INSUFFICIENT_LIGHT -> "Cahaya redup — arahkan ke area lebih terang"
        TrackingFailureReason.EXCESSIVE_MOTION -> "Gerakan terlalu cepat — pelankan kamera"
        TrackingFailureReason.INSUFFICIENT_FEATURES -> "Area polos — arahkan ke tekstur lantai/koridor"
        TrackingFailureReason.CAMERA_UNAVAILABLE -> "Kamera tidak tersedia"
        TrackingFailureReason.BAD_STATE -> "Reset tracking ARCore..."
        else -> null
    }

    private fun drawCameraBackground(frame: Frame) {
        if (!texCoordsInitialized || frame.hasDisplayGeometryChanged()) {
            quadCoords.position(0)
            quadTexCoordsTransformed.position(0)
            frame.transformCoordinates2d(
                Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
                quadCoords,
                Coordinates2d.TEXTURE_NORMALIZED,
                quadTexCoordsTransformed,
            )
            texCoordsInitialized = true
        }

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glUseProgram(bgProgram)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
        GLES20.glUniform1i(bgSamplerLoc, 0)

        quadCoords.position(0)
        GLES20.glVertexAttribPointer(bgPosLoc, 2, GLES20.GL_FLOAT, false, 0, quadCoords)
        GLES20.glEnableVertexAttribArray(bgPosLoc)

        quadTexCoordsTransformed.position(0)
        GLES20.glVertexAttribPointer(bgTexLoc, 2, GLES20.GL_FLOAT, false, 0, quadTexCoordsTransformed)
        GLES20.glEnableVertexAttribArray(bgTexLoc)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(bgPosLoc)
        GLES20.glDisableVertexAttribArray(bgTexLoc)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }

    private fun drawArScene3D(snap: ArSceneSnapshot, floorY: Float) {
        GLES20.glUseProgram(objProgram)
        GLES20.glUniformMatrix4fv(objMvpLoc, 1, false, vpMatrix, 0)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        val animSec = ((System.nanoTime() - startTimeNs) / 1_000_000_000.0).toFloat()

        // 1. Extruded 3D Walls with Depth Occlusion + Architectural Wireframe
        wallTriVerts.clear()
        wallLineVerts.clear()
        val wallTopY = floorY + snap.floorCeilingHeightM.coerceIn(2.0f, 2.8f)

        snap.floorWalls.forEach { wall ->
            val pts = wall.points
            if (pts.size < 2) return@forEach
            val baseA = if (wall.strictAvoidance) 0.14f else 0.08f
            val r = 0.85f
            val g = 0.28f
            val b = 0.36f
            val edgeCount = if (pts.size >= 3) pts.size else 1
            for (i in 0 until edgeCount) {
                val p1 = pts[i]
                val p2 = pts[(i + 1) % pts.size]
                if (!p1.x.isFinite() || !p1.y.isFinite() || !p2.x.isFinite() || !p2.y.isFinite()) continue
                val b1 = coordMapper.toArWorld(p1.x, p1.y, floorY)
                val b2 = coordMapper.toArWorld(p2.x, p2.y, floorY)
                val t1 = floatArrayOf(b1[0], wallTopY, b1[2])
                val t2 = floatArrayOf(b2[0], wallTopY, b2[2])

                appendColoredTri(wallTriVerts, b1, b2, t2, r, g, b, baseA)
                appendColoredTri(wallTriVerts, b1, t2, t1, r, g, b, baseA)

                appendColoredLine(wallLineVerts, b1, b2, 0.92f, 0.35f, 0.44f, 0.55f)
                appendColoredLine(wallLineVerts, t1, t2, 0.92f, 0.35f, 0.44f, 0.45f)
                appendColoredLine(wallLineVerts, b1, t1, 0.92f, 0.35f, 0.44f, 0.38f)
            }
        }
        drawColoredPrimitives(wallTriVerts, GLES20.GL_TRIANGLES)
        GLES20.glLineWidth(2.5f)
        drawColoredPrimitives(wallLineVerts, GLES20.GL_LINES)

        // 2. 3D Floor Corridor Path Ribbon + Animated 3D Chevrons
        ribbonVerts.clear()
        chevronVerts.clear()
        val pathY = floorY + 0.035f
        val chevronY = floorY + 0.085f
        val halfWidth = 0.34

        val wps = snap.floorWaypoints
        if (wps.size >= 2) {
            for (i in 0 until wps.lastIndex) {
                val a = wps[i]
                val b = wps[i + 1]
                if (!a.xM.isFinite() || !a.yM.isFinite() || !b.xM.isFinite() || !b.yM.isFinite()) continue
                val dx = b.xM - a.xM
                val dy = b.yM - a.yM
                val segLen = hypot(dx, dy)
                if (!segLen.isFinite() || segLen < 0.05) continue

                val nx = -dy / segLen
                val ny = dx / segLen

                val aLeft = coordMapper.toArWorld(a.xM + nx * halfWidth, a.yM + ny * halfWidth, pathY)
                val aRight = coordMapper.toArWorld(a.xM - nx * halfWidth, a.yM - ny * halfWidth, pathY)
                val bLeft = coordMapper.toArWorld(b.xM + nx * halfWidth, b.yM + ny * halfWidth, pathY)
                val bRight = coordMapper.toArWorld(b.xM - nx * halfWidth, b.yM - ny * halfWidth, pathY)

                appendColoredTri(ribbonVerts, aLeft, aRight, bRight, 0.47f, 0.14f, 0.68f, 0.68f)
                appendColoredTri(ribbonVerts, aLeft, bRight, bLeft, 0.56f, 0.24f, 0.80f, 0.68f)

                val ux = dx / segLen
                val uy = dy / segLen
                val spacing = 1.65
                val phaseOffset = (animSec * 1.15f) % 1.0f
                var d = phaseOffset * spacing
                while (d < segLen - 0.25) {
                    val pulse = 0.65f + 0.35f * sin(animSec * 4.2f - d.toFloat() * 1.5f)
                    val tipX = a.xM + ux * (d + 0.24)
                    val tipY = a.yM + uy * (d + 0.24)
                    val tailCenterX = a.xM + ux * (d - 0.18)
                    val tailCenterY = a.yM + uy * (d - 0.18)

                    val tip = coordMapper.toArWorld(tipX, tipY, chevronY)
                    val leftWing = coordMapper.toArWorld(tailCenterX + nx * 0.28, tailCenterY + ny * 0.28, chevronY)
                    val rightWing = coordMapper.toArWorld(tailCenterX - nx * 0.28, tailCenterY - ny * 0.28, chevronY)
                    val notch = coordMapper.toArWorld(a.xM + ux * (d - 0.02), a.yM + uy * (d - 0.02), chevronY)

                    appendColoredTri(chevronVerts, leftWing, notch, tip, 1f, 1f, 1f, 0.92f * pulse)
                    appendColoredTri(chevronVerts, notch, rightWing, tip, 0.94f, 0.88f, 1f, 0.92f * pulse)
                    d += spacing
                }
            }
        }
        drawColoredPrimitives(ribbonVerts, GLES20.GL_TRIANGLES)
        drawColoredPrimitives(chevronVerts, GLES20.GL_TRIANGLES)

        // 3. 3D Destination / Vertical Shaft Beacon + Spatial QR/Wi-Fi Anchor Pillars
        beaconVerts.clear()
        beaconLines.clear()

        snap.floorAnchors.forEach { anchor ->
            if (!anchor.xM.isFinite() || !anchor.yM.isFinite()) return@forEach
            val isQr = anchor.anchorType == "qr"
            val r = if (isQr) 0.92f else 0.18f
            val g = if (isQr) 0.72f else 0.78f
            val b = if (isQr) 0.08f else 0.45f
            val basePt = coordMapper.toArWorld(anchor.xM, anchor.yM, floorY + 0.04f)
            val topPt = coordMapper.toArWorld(anchor.xM, anchor.yM, floorY + 1.15f)
            appendColoredLine(beaconLines, basePt, topPt, r, g, b, 0.75f)
            appendOctahedronBeacon(beaconVerts, topPt[0], topPt[1], topPt[2], 0.14f, animSec * 1.4f, r, g, b, 0.85f)
        }

        val highlightNode = snap.destinationNode ?: wps.lastOrNull()
        if (highlightNode != null && highlightNode.xM.isFinite() && highlightNode.yM.isFinite()) {
            val isVertical = highlightNode.nodeType == "stairs" || highlightNode.nodeType == "elevator"
            val r = if (isVertical) 0.96f else 0.14f
            val g = if (isVertical) 0.62f else 0.84f
            val b = if (isVertical) 0.08f else 0.48f
            val bob = 0.09f * sin(animSec * 3.0f)
            val basePt = coordMapper.toArWorld(highlightNode.xM, highlightNode.yM, floorY + 0.04f)
            val topPt = coordMapper.toArWorld(highlightNode.xM, highlightNode.yM, floorY + 1.45f + bob)
            appendColoredLine(beaconLines, basePt, topPt, r, g, b, 0.95f)
            appendOctahedronBeacon(beaconVerts, topPt[0], topPt[1], topPt[2], 0.28f, animSec * 2.1f, r, g, b, 0.94f)
        }

        GLES20.glLineWidth(3.5f)
        drawColoredPrimitives(beaconLines, GLES20.GL_LINES)
        drawColoredPrimitives(beaconVerts, GLES20.GL_TRIANGLES)

        GLES20.glDisable(GLES20.GL_BLEND)
    }

    private fun maybeScanQrFromArFrame(frame: Frame) {
        if (released) return
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastQrScanAttemptMs < 280L) return
        if (!qrScanInFlight.compareAndSet(false, true)) return
        lastQrScanAttemptMs = nowMs

        val cameraImage = try {
            frame.acquireCameraImage()
        } catch (_: NotYetAvailableException) {
            qrScanInFlight.set(false)
            return
        } catch (err: Throwable) {
            AppLogger.logThrottled(
                "ar_qr_acquire_err",
                5000L,
                LogLevel.WARN,
                "QR",
                "Failed acquiring ARCore camera image for QR scan",
                err,
            )
            qrScanInFlight.set(false)
            return
        }

        val displayDeg = when (displayRotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val imageRotation = (backSensorOrientationDeg - displayDeg + 360) % 360

        try {
            val input = InputImage.fromMediaImage(cameraImage, imageRotation)
            barcodeScanner.process(input)
                .addOnSuccessListener { barcodes ->
                    val code = barcodes.firstOrNull()?.rawValue
                    val ts = System.currentTimeMillis()
                    if (!code.isNullOrBlank() && (code != lastDetectedQrCode || ts - lastDetectedQrTimeMs > 4000L)) {
                        lastDetectedQrCode = code
                        lastDetectedQrTimeMs = ts
                        AppLogger.i("QR", "Detected QR anchor from ARCore frame: $code")
                        onQrDetected(code)
                    }
                }
                .addOnFailureListener { err ->
                    AppLogger.logThrottled(
                        "ar_qr_mlkit_err",
                        5000L,
                        LogLevel.WARN,
                        "QR",
                        "ML Kit QR scan failed on ARCore frame",
                        err,
                    )
                }
                .addOnCompleteListener {
                    runCatching { cameraImage.close() }
                    qrScanInFlight.set(false)
                }
        } catch (err: Throwable) {
            AppLogger.logThrottled("ar_qr_input_err", 5000L, LogLevel.WARN, "QR", "Error creating InputImage from AR frame", err)
            runCatching { cameraImage.close() }
            qrScanInFlight.set(false)
        }
    }

    private fun resolveBackCameraSensorOrientation(): Int {
        return runCatching {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return@runCatching 90
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    return@runCatching chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
                }
            }
            90
        }.getOrDefault(90)
    }

    private fun readDisplayRotation(): Int {
        return runCatching {
            displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        }.getOrDefault(Surface.ROTATION_0)
    }

    private fun ensureScratchCapacity(neededFloats: Int): FloatBuffer {
        if (neededFloats > scratchFloatCap) {
            var nextCap = scratchFloatCap
            while (nextCap < neededFloats) nextCap *= 2
            scratchFloatCap = nextCap
            scratchFloatBuf = ByteBuffer.allocateDirect(nextCap * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
            AppLogger.d("OpenGL", "Expanded ARCore reusable vertex buffer capacity to $nextCap floats")
        }
        scratchFloatBuf.clear()
        return scratchFloatBuf
    }

    private fun appendColoredTri(
        out: MutableList<Float>,
        a: FloatArray,
        b: FloatArray,
        c: FloatArray,
        r: Float,
        g: Float,
        bl: Float,
        alpha: Float,
    ) {
        appendVert(out, a[0], a[1], a[2], r, g, bl, alpha)
        appendVert(out, b[0], b[1], b[2], r, g, bl, alpha)
        appendVert(out, c[0], c[1], c[2], r, g, bl, alpha)
    }

    private fun appendColoredLine(
        out: MutableList<Float>,
        a: FloatArray,
        b: FloatArray,
        r: Float,
        g: Float,
        bl: Float,
        alpha: Float,
    ) {
        appendVert(out, a[0], a[1], a[2], r, g, bl, alpha)
        appendVert(out, b[0], b[1], b[2], r, g, bl, alpha)
    }

    private fun appendOctahedronBeacon(
        out: MutableList<Float>,
        cx: Float,
        cy: Float,
        cz: Float,
        radius: Float,
        angleRad: Float,
        r: Float,
        g: Float,
        b: Float,
        alpha: Float,
    ) {
        val top = floatArrayOf(cx, cy + radius * 1.4f, cz)
        val bot = floatArrayOf(cx, cy - radius * 1.4f, cz)
        val ring = Array(4) { idx ->
            val a = angleRad + idx * (PI.toFloat() * 0.5f)
            floatArrayOf(cx + cos(a) * radius, cy, cz + sin(a) * radius)
        }
        for (i in 0 until 4) {
            val n = (i + 1) % 4
            val shade = if (i % 2 == 0) 1.0f else 0.82f
            appendColoredTri(out, ring[i], ring[n], top, r * shade, g * shade, b * shade, alpha)
            appendColoredTri(out, ring[n], ring[i], bot, r * 0.72f, g * 0.72f, b * 0.72f, alpha)
        }
    }

    private fun appendVert(
        out: MutableList<Float>,
        x: Float,
        y: Float,
        z: Float,
        r: Float,
        g: Float,
        b: Float,
        a: Float,
    ) {
        out.add(x)
        out.add(y)
        out.add(z)
        out.add(r)
        out.add(g)
        out.add(b)
        out.add(a)
    }

    private fun drawColoredPrimitives(data: List<Float>, mode: Int) {
        if (data.isEmpty()) return
        val vertexCount = data.size / 7
        if (vertexCount <= 0) return

        val buf = ensureScratchCapacity(data.size)
        for (i in data.indices) buf.put(data[i])

        val strideBytes = 7 * 4
        buf.position(0)
        GLES20.glVertexAttribPointer(objPosLoc, 3, GLES20.GL_FLOAT, false, strideBytes, buf)
        GLES20.glEnableVertexAttribArray(objPosLoc)

        buf.position(3)
        GLES20.glVertexAttribPointer(objColorLoc, 4, GLES20.GL_FLOAT, false, strideBytes, buf)
        GLES20.glEnableVertexAttribArray(objColorLoc)

        GLES20.glDrawArrays(mode, 0, vertexCount)

        GLES20.glDisableVertexAttribArray(objPosLoc)
        GLES20.glDisableVertexAttribArray(objColorLoc)
    }

    private fun floatBufferOf(vararg values: Float): FloatBuffer {
        return ByteBuffer.allocateDirect(values.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(values)
                position(0)
            }
    }

    private fun createProgram(label: String, vsSource: String, fsSource: String): Int {
        val vs = compileShader(label, GLES20.GL_VERTEX_SHADER, vsSource)
        if (vs == 0) return 0
        val fs = compileShader(label, GLES20.GL_FRAGMENT_SHADER, fsSource)
        if (fs == 0) {
            GLES20.glDeleteShader(vs)
            return 0
        }
        val prog = GLES20.glCreateProgram()
        if (prog == 0) {
            AppLogger.e("OpenGL", "glCreateProgram failed for $label")
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            return 0
        }
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val info = GLES20.glGetProgramInfoLog(prog)
            AppLogger.e("OpenGL", "Program '$label' link failed: $info")
            GLES20.glDeleteProgram(prog)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            return 0
        }
        return prog
    }

    private fun compileShader(label: String, type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        if (shader == 0) {
            AppLogger.e("OpenGL", "glCreateShader failed for $label (type=$type)")
            return 0
        }
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val info = GLES20.glGetShaderInfoLog(shader)
            AppLogger.e("OpenGL", "Shader '$label' compile failed (type=$type): $info")
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun checkGlError(op: String) {
        var err = GLES20.glGetError()
        while (err != GLES20.GL_NO_ERROR) {
            AppLogger.e("OpenGL", "GL error after $op: 0x${err.toString(16)}")
            err = GLES20.glGetError()
        }
    }

    companion object {
        private const val BG_VERTEX_SHADER = """
            attribute vec2 a_Position;
            attribute vec2 a_TexCoord;
            varying vec2 v_TexCoord;
            void main() {
                gl_Position = vec4(a_Position, 0.0, 1.0);
                v_TexCoord = a_TexCoord;
            }
        """

        private const val BG_FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES sTexture;
            varying vec2 v_TexCoord;
            void main() {
                gl_FragColor = texture2D(sTexture, v_TexCoord);
            }
        """

        private const val OBJ_VERTEX_SHADER = """
            uniform mat4 u_MvpMatrix;
            attribute vec3 a_Position;
            attribute vec4 a_Color;
            varying vec4 v_Color;
            void main() {
                v_Color = a_Color;
                gl_Position = u_MvpMatrix * vec4(a_Position, 1.0);
            }
        """

        private const val OBJ_FRAGMENT_SHADER = """
            precision mediump float;
            varying vec4 v_Color;
            void main() {
                gl_FragColor = v_Color;
            }
        """
    }
}
