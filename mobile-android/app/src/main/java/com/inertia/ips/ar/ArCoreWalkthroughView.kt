package com.inertia.ips.ar

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.opengl.GLSurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import com.inertia.ips.data.NavNode
import com.inertia.ips.data.PoseEstimate
import com.inertia.ips.data.SpatialAnchor
import com.inertia.ips.data.WallPolygon
import com.inertia.ips.diagnostics.AppLogger
import com.inertia.ips.ui.theme.FluentTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Composable
fun ArCoreWalkthroughView(
    lifecycleOwner: LifecycleOwner,
    pose: PoseEstimate,
    floorWaypoints: List<NavNode>,
    destinationNode: NavNode?,
    floorWalls: List<WallPolygon>,
    floorAnchors: List<SpatialAnchor>,
    floorCeilingHeightM: Float,
    onQrCodeDetected: (String) -> Unit,
    onVisualOdometryDelta: (Double, Double, Double) -> Unit = { _, _, _ -> },
    onVioTrackingChanged: (Boolean) -> Unit = {},
    fallbackContent: @Composable (reason: String) -> Unit,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val coroutineScope = rememberCoroutineScope()
    val sessionMutex = remember { Mutex() }

    var installPromptAttempted by remember { mutableStateOf(false) }
    var arErrorReason by remember { mutableStateOf<String?>(null) }
    var arSession by remember { mutableStateOf<Session?>(null) }
    var hudState by remember { mutableStateOf(ArTrackingHudState()) }
    var alignToken by remember { mutableIntStateOf(0) }
    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }

    val renderer = remember {
        ArCoreWalkthroughRenderer(
            context = context.applicationContext,
            onTrackingUpdated = {
                hudState = it
                onVioTrackingChanged(it.tracking && it.worldAligned)
            },
            onQrDetected = onQrCodeDetected,
            onRuntimeFallbackRequested = { reason ->
                coroutineScope.launch {
                    AppLogger.e("ARCore", "Runtime ARCore fallback requested: $reason")
                    onVioTrackingChanged(false)
                    arErrorReason = reason
                }
            },
            onVisualOdometryDelta = onVisualOdometryDelta,
        )
    }

    LaunchedEffect(
        pose,
        floorWaypoints,
        destinationNode,
        floorWalls,
        floorAnchors,
        floorCeilingHeightM,
        alignToken,
    ) {
        renderer.updateSceneSnapshot(
            ArSceneSnapshot(
                pose = pose,
                floorWaypoints = floorWaypoints,
                destinationNode = destinationNode,
                floorWalls = floorWalls,
                floorAnchors = floorAnchors,
                floorCeilingHeightM = floorCeilingHeightM,
                alignToken = alignToken,
            )
        )
    }

    suspend fun checkAvailabilityWithTransientRetry(): ArCoreApk.Availability {
        var availability = ArCoreApk.getInstance().checkAvailability(context)
        var attempts = 0
        while (availability.isTransient && attempts < 15) {
            AppLogger.d("ARCore", "ARCore availability transient ($availability), waiting 200ms (#${attempts + 1})")
            delay(200L)
            availability = ArCoreApk.getInstance().checkAvailability(context)
            attempts++
        }
        AppLogger.i("ARCore", "ARCore availability resolved: $availability (supported=${!availability.isUnsupported})")
        return availability
    }

    fun closeSessionSafely() {
        runCatching { glViewRef?.onPause() }
        renderer.withSessionLock { current ->
            renderer.setSession(null)
            runCatching { current?.pause() }
            runCatching { current?.close() }
        }
        arSession = null
    }

    fun describeArFailure(err: Throwable): String = when (err) {
        is UnavailableDeviceNotCompatibleException ->
            "Perangkat tidak mendukung ARCore 3D — menggunakan CameraX fallback."
        is UnavailableUserDeclinedInstallationException ->
            "Instalasi Google Play Services for AR dibatalkan — menggunakan CameraX fallback."
        is UnavailableArcoreNotInstalledException ->
            "Google Play Services for AR belum terpasang — menggunakan CameraX fallback."
        is UnavailableApkTooOldException ->
            "Google Play Services for AR perlu diperbarui — menggunakan CameraX fallback."
        is UnavailableSdkTooOldException ->
            "ARCore SDK perlu diperbarui — menggunakan CameraX fallback."
        is CameraNotAvailableException ->
            "Kamera sedang digunakan aplikasi lain — menggunakan CameraX fallback."
        is SecurityException ->
            "Izin kamera ditolak oleh sistem — aktifkan izin Camera di Settings."
        else ->
            "ARCore 3D tidak dapat dijalankan (${err.javaClass.simpleName}) — menggunakan CameraX fallback."
    }

    suspend fun ensureSessionStarted() = sessionMutex.withLock {
        if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            AppLogger.d("ARCore", "Skipping ARCore startup because lifecycle is not started (${lifecycleOwner.lifecycle.currentState})")
            return@withLock
        }

        val existing = arSession
        if (existing != null) {
            try {
                renderer.withSessionLock { it?.resume() }
                glViewRef?.onResume()
                AppLogger.i("ARCore", "ARCore session resumed")
            } catch (err: Throwable) {
                val msg = describeArFailure(err)
                AppLogger.e("ARCore", "Failed resuming existing ARCore session", err)
                closeSessionSafely()
                arErrorReason = msg
            }
            return@withLock
        }

        val availability = checkAvailabilityWithTransientRetry()
        if (availability.isUnsupported) {
            val reason = "Perangkat tidak mendukung ARCore 3D — menggunakan CameraX fallback."
            AppLogger.w("ARCore", reason)
            arErrorReason = reason
            return@withLock
        }

        if (activity != null) {
            try {
                val status = ArCoreApk.getInstance().requestInstall(activity, !installPromptAttempted)
                AppLogger.i("ARCore", "ARCore requestInstall status=$status (promptAttempted=$installPromptAttempted)")
                if (status == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installPromptAttempted = true
                    return@withLock
                }
            } catch (err: Throwable) {
                val msg = describeArFailure(err)
                AppLogger.e("ARCore", "ARCore requestInstall failed", err)
                arErrorReason = msg
                return@withLock
            }
        }

        if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            AppLogger.d("ARCore", "Lifecycle paused during availability/install check; deferring ARCore Session creation")
            return@withLock
        }

        try {
            val created = Session(context).apply {
                val cfg = Config(this).apply {
                    planeFindingMode = Config.PlaneFindingMode.HORIZONTAL
                    updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                    focusMode = Config.FocusMode.AUTO
                }
                configure(cfg)
                resume()
            }
            arSession = created
            renderer.setSession(created)
            arErrorReason = null
            glViewRef?.onResume()
            AppLogger.i("ARCore", "ARCore 3D session created, configured (HORIZONTAL plane + LATEST_CAMERA_IMAGE) and started")
        } catch (err: Throwable) {
            val msg = describeArFailure(err)
            AppLogger.e("ARCore", "Failed creating/starting ARCore Session", err)
            arErrorReason = msg
        }
    }

    LaunchedEffect(lifecycleOwner) {
        renderer.registerDisplayListener()
        ensureSessionStarted()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    if (arErrorReason == null) {
                        coroutineScope.launch { ensureSessionStarted() }
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    AppLogger.d("ARCore", "Lifecycle ON_PAUSE -> pausing GL & ARCore session")
                    runCatching { glViewRef?.onPause() }
                    renderer.withSessionLock { current ->
                        runCatching { current?.pause() }
                            .onFailure { AppLogger.w("ARCore", "Error pausing ARCore session", it) }
                    }
                }
                Lifecycle.Event.ON_DESTROY -> {
                    AppLogger.d("ARCore", "Lifecycle ON_DESTROY -> closing ARCore session")
                    closeSessionSafely()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            AppLogger.d("ARCore", "Disposing ArCoreWalkthroughView")
            onVioTrackingChanged(false)
            lifecycleOwner.lifecycle.removeObserver(observer)
            renderer.unregisterDisplayListener()
            closeSessionSafely()
            renderer.releaseScanner()
        }
    }

    arErrorReason?.let { err ->
        fallbackContent(err)
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    preserveEGLContextOnPause = true
                    setEGLContextClientVersion(2)
                    setEGLConfigChooser(8, 8, 8, 8, 16, 0)
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                    glViewRef = this
                }
            },
            update = { view ->
                renderer.onViewportRotationMaybeChanged()
                glViewRef = view
            },
        )

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 114.dp, start = 16.dp, end = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(FluentTokens.CharcoalAcrylic)
                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    val statusText = when {
                        !hudState.tracking -> "ARCore 3D: Initializing VIO..."
                        hudState.planeLocked -> "ARCore 3D • Floor Plane Locked (${hudState.detectedPlaneCount})"
                        else -> "ARCore 3D • Scan Floor / Walk Slowly"
                    }
                    Text(
                        text = statusText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (hudState.planeLocked) FluentTokens.GreenStatus else Color.White,
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(FluentTokens.BrandPurpleVibrant)
                        .clickable {
                            alignToken++
                            AppLogger.i("ARCore", "User requested manual AR re-align (#$alignToken)")
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "Re-align AR",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
            }

            hudState.failureHint?.takeIf { it.isNotBlank() }?.let { hint ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(FluentTokens.CharcoalAcrylic)
                        .border(1.dp, Color(0xFFF59E0B).copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = hint,
                        fontSize = 10.sp,
                        color = Color(0xFFFDE68A),
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
