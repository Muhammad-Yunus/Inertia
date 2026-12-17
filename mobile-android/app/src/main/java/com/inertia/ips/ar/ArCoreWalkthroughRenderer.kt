package com.inertia.ips.ar

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.Surface
import android.view.WindowManager
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.inertia.ips.data.NavNode
import com.inertia.ips.data.PoseEstimate
import com.inertia.ips.data.SpatialAnchor
import com.inertia.ips.data.WallPolygon
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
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
)

class ArCoreWalkthroughRenderer(
    private val context: Context,
    private val onTrackingUpdated: (ArTrackingHudState) -> Unit,
    private val onQrDetected: (String) -> Unit,
) : GLSurfaceView.Renderer {

    @Volatile
    private var session: Session? = null

    @Volatile
    private var latestSnapshot: ArSceneSnapshot? = null

    private val coordMapper = IpsArCoordMapper()
    private val barcodeScanner = BarcodeScanning.getClient()
    private val qrScanInFlight = AtomicBoolean(false)
    private var lastQrScanAttemptMs = 0L
    private var lastDetectedQrCode = ""
    private var lastDetectedQrTimeMs = 0L

    private var viewportWidth = 1
    private var viewportHeight = 1
    private var displayRotation = Surface.ROTATION_0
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

    private val quadCoords = floatBufferOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    private val quadTexCoordsTransformed = ByteBuffer.allocateDirect(4 * 2 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
    private var texCoordsInitialized = false

    private val viewMatrix = FloatArray(16)
    private val projMatrix = FloatArray(16)
    private val vpMatrix = FloatArray(16)

    private var smoothedFloorY = -1.45f
    private var floorPlaneLocked = false
    private var lastHudPushMs = 0L
    private val startTimeNs = System.nanoTime()

    private val backSensorOrientationDeg: Int by lazy { resolveBackCameraSensorOrientation() }

    fun setSession(arSession: Session?) {
        session = arSession
        viewportChanged = true
        if (arSession == null) {
            coordMapper.reset()
        }
    }

    fun updateSceneSnapshot(snapshot: ArSceneSnapshot) {
        latestSnapshot = snapshot
    }

    fun onViewportRotationMaybeChanged() {
        viewportChanged = true
    }

    fun releaseScanner() {
        runCatching { barcodeScanner.close() }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.08f, 0.08f, 0.1f, 1f)
        texCoordsInitialized = false

        val texIds = IntArray(1)
        GLES20.glGenTextures(1, texIds, 0)
        cameraTextureId = texIds[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)

        bgProgram = createProgram(BG_VERTEX_SHADER, BG_FRAGMENT_SHADER)
        bgPosLoc = GLES20.glGetAttribLocation(bgProgram, "a_Position")
        bgTexLoc = GLES20.glGetAttribLocation(bgProgram, "a_TexCoord")
        bgSamplerLoc = GLES20.glGetUniformLocation(bgProgram, "sTexture")

        objProgram = createProgram(OBJ_VERTEX_SHADER, OBJ_FRAGMENT_SHADER)
        objMvpLoc = GLES20.glGetUniformLocation(objProgram, "u_MvpMatrix")
        objPosLoc = GLES20.glGetAttribLocation(objProgram, "a_Position")
        objColorLoc = GLES20.glGetAttribLocation(objProgram, "a_Color")
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        viewportChanged = true
        texCoordsInitialized = false
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        val activeSession = session ?: return
        if (cameraTextureId <= 0) return

        if (viewportChanged) {
            viewportChanged = false
            displayRotation = readDisplayRotation()
            activeSession.setDisplayGeometry(displayRotation, viewportWidth, viewportHeight)
            activeSession.setCameraTextureName(cameraTextureId)
        }

        val frame: Frame = try {
            activeSession.update()
        } catch (_: Throwable) {
            return
        }

        drawCameraBackground(frame)

        val camera = frame.camera
        val tracking = camera.trackingState == TrackingState.TRACKING
        val planes = activeSession.getAllTrackables(Plane::class.java)
            .filter { it.type == Plane.Type.HORIZONTAL_UPWARD_FACING && it.trackingState == TrackingState.TRACKING }

        if (tracking) {
            val camPose = camera.pose
            val floorPlane = planes
                .filter { it.centerPose.ty() < camPose.ty() - 0.55f }
                .minByOrNull { kotlin.math.abs((camPose.ty() - 1.45f) - it.centerPose.ty()) }
            if (floorPlane != null) {
                val targetY = floorPlane.centerPose.ty()
                smoothedFloorY = if (floorPlaneLocked) smoothedFloorY * 0.85f + targetY * 0.15f else targetY
                floorPlaneLocked = true
            } else if (!floorPlaneLocked) {
                smoothedFloorY = camPose.ty() - 1.45f
            }

            latestSnapshot?.let { snap ->
                coordMapper.ensureAligned(
                    cameraPose = camPose,
                    ipsX = snap.pose.xM,
                    ipsY = snap.pose.yM,
                    ipsHeadingDeg = snap.pose.headingDeg,
                    floorCode = snap.pose.floorCode,
                    mode = snap.pose.mode,
                    alignToken = snap.alignToken,
                )

                if (coordMapper.isCalibrated) {
                    camera.getViewMatrix(viewMatrix, 0)
                    camera.getProjectionMatrix(projMatrix, 0, 0.1f, 120.0f)
                    Matrix.multiplyMM(vpMatrix, 0, projMatrix, 0, viewMatrix, 0)
                    drawArScene3D(snap, smoothedFloorY)
                }
            }
        }

        maybeScanQrFromArFrame(frame)

        val nowMs = System.currentTimeMillis()
        if (nowMs - lastHudPushMs > 300L) {
            lastHudPushMs = nowMs
            onTrackingUpdated(
                ArTrackingHudState(
                    tracking = tracking,
                    planeLocked = floorPlaneLocked,
                    detectedPlaneCount = planes.size,
                    worldAligned = coordMapper.isCalibrated,
                )
            )
        }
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

        // 1) Extruded 3D Walls with Depth Occlusion + Architectural Wireframe
        val wallTriVerts = ArrayList<Float>(1024)
        val wallLineVerts = ArrayList<Float>(512)
        val wallTopY = floorY + snap.floorCeilingHeightM.coerceIn(2.0f, 2.8f)

        snap.floorWalls.forEach { wall ->
            val pts = wall.points
            if (pts.size < 3) return@forEach
            val baseA = if (wall.strictAvoidance) 0.14f else 0.08f
            val r = 0.85f
            val g = 0.28f
            val b = 0.36f
            for (i in pts.indices) {
                val p1 = pts[i]
                val p2 = pts[(i + 1) % pts.size]
                val b1 = coordMapper.toArWorld(p1.x, p1.y, floorY)
                val b2 = coordMapper.toArWorld(p2.x, p2.y, floorY)
                val t1 = floatArrayOf(b1[0], wallTopY, b1[2])
                val t2 = floatArrayOf(b2[0], wallTopY, b2[2])

                // Quad = 2 triangles
                appendColoredTri(wallTriVerts, b1, b2, t2, r, g, b, baseA)
                appendColoredTri(wallTriVerts, b1, t2, t1, r, g, b, baseA)

                // Top & bottom architectural outlines
                appendColoredLine(wallLineVerts, b1, b2, 0.92f, 0.35f, 0.44f, 0.55f)
                appendColoredLine(wallLineVerts, t1, t2, 0.92f, 0.35f, 0.44f, 0.45f)
                appendColoredLine(wallLineVerts, b1, t1, 0.92f, 0.35f, 0.44f, 0.38f)
            }
        }
        drawColoredPrimitives(wallTriVerts, GLES20.GL_TRIANGLES)
        GLES20.glLineWidth(2.5f)
        drawColoredPrimitives(wallLineVerts, GLES20.GL_LINES)

        // 2) 3D Floor Corridor Path Ribbon + Animated 3D Chevrons
        val ribbonVerts = ArrayList<Float>(512)
        val chevronVerts = ArrayList<Float>(512)
        val pathY = floorY + 0.035f
        val chevronY = floorY + 0.085f
        val halfWidth = 0.34

        val wps = snap.floorWaypoints
        if (wps.size >= 2) {
            for (i in 0 until wps.lastIndex) {
                val a = wps[i]
                val b = wps[i + 1]
                val dx = b.xM - a.xM
                val dy = b.yM - a.yM
                val segLen = hypot(dx, dy)
                if (segLen < 0.05) continue

                val nx = -dy / segLen
                val ny = dx / segLen

                val aLeft = coordMapper.toArWorld(a.xM + nx * halfWidth, a.yM + ny * halfWidth, pathY)
                val aRight = coordMapper.toArWorld(a.xM - nx * halfWidth, a.yM - ny * halfWidth, pathY)
                val bLeft = coordMapper.toArWorld(b.xM + nx * halfWidth, b.yM + ny * halfWidth, pathY)
                val bRight = coordMapper.toArWorld(b.xM - nx * halfWidth, b.yM - ny * halfWidth, pathY)

                appendColoredTri(ribbonVerts, aLeft, aRight, bRight, 0.47f, 0.14f, 0.68f, 0.68f)
                appendColoredTri(ribbonVerts, aLeft, bRight, bLeft, 0.56f, 0.24f, 0.80f, 0.68f)

                // Animated 3D floor chevrons gliding forward along corridor direction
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

        // 3) 3D Destination / Vertical Shaft Beacon + Spatial QR/Wi-Fi Anchor Pillars
        val beaconVerts = ArrayList<Float>(512)
        val beaconLines = ArrayList<Float>(128)

        snap.floorAnchors.forEach { anchor ->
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
        if (highlightNode != null) {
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
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastQrScanAttemptMs < 280L) return
        if (!qrScanInFlight.compareAndSet(false, true)) return
        lastQrScanAttemptMs = nowMs

        val cameraImage = try {
            frame.acquireCameraImage()
        } catch (_: NotYetAvailableException) {
            qrScanInFlight.set(false)
            return
        } catch (_: Throwable) {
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
                        onQrDetected(code)
                    }
                }
                .addOnCompleteListener {
                    runCatching { cameraImage.close() }
                    qrScanInFlight.set(false)
                }
        } catch (_: Throwable) {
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

    @Suppress("DEPRECATION")
    private fun readDisplayRotation(): Int {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return Surface.ROTATION_0
        return wm.defaultDisplay?.rotation ?: Surface.ROTATION_0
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
        val buf = ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        for (v in data) buf.put(v)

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

    private fun createProgram(vsSource: String, fsSource: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSource)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSource)
        return GLES20.glCreateProgram().also { prog ->
            GLES20.glAttachShader(prog, vs)
            GLES20.glAttachShader(prog, fs)
            GLES20.glLinkProgram(prog)
        }
    }

    private fun compileShader(type: Int, src: String): Int {
        return GLES20.glCreateShader(type).also { shader ->
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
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
