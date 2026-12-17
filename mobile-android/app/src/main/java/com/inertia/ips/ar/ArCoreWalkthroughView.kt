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
import com.inertia.ips.data.NavNode
import com.inertia.ips.data.PoseEstimate
import com.inertia.ips.data.SpatialAnchor
import com.inertia.ips.data.WallPolygon
import com.inertia.ips.ui.theme.FluentTokens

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
    fallbackContent: @Composable (reason: String) -> Unit,
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    var installPromptAttempted by remember { mutableStateOf(false) }
    var arErrorReason by remember { mutableStateOf<String?>(null) }
    var arSession by remember { mutableStateOf<Session?>(null) }
    var hudState by remember { mutableStateOf(ArTrackingHudState()) }
    var alignToken by remember { mutableIntStateOf(0) }

    val renderer = remember {
        ArCoreWalkthroughRenderer(
            context = context.applicationContext,
            onTrackingUpdated = { hudState = it },
            onQrDetected = onQrCodeDetected,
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

    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }

    DisposableEffect(lifecycleOwner) {
        fun tryStartSession() {
            if (arSession != null) {
                runCatching { arSession?.resume() }.onFailure { err ->
                    arErrorReason = err.message ?: "Gagal melanjutkan sesi ARCore"
                }
                glViewRef?.onResume()
                return
            }

            val availability = ArCoreApk.getInstance().checkAvailability(context)
            if (availability.isUnsupported) {
                arErrorReason = "Perangkat tidak mendukung ARCore 3D — menggunakan CameraX fallback."
                return
            }

            if (activity != null) {
                val installResult = runCatching {
                    ArCoreApk.getInstance().requestInstall(activity, !installPromptAttempted)
                }
                installResult.onFailure { err ->
                    arErrorReason = err.message ?: "Google Play Services for AR diperlukan untuk ARCore 3D."
                    return
                }
                if (installResult.getOrNull() == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installPromptAttempted = true
                    return
                }
            }

            runCatching {
                Session(context).apply {
                    val cfg = Config(this).apply {
                        planeFindingMode = Config.PlaneFindingMode.HORIZONTAL
                        updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                        focusMode = Config.FocusMode.AUTO
                    }
                    configure(cfg)
                    resume()
                }
            }.onSuccess { created ->
                arSession = created
                renderer.setSession(created)
                arErrorReason = null
                glViewRef?.onResume()
            }.onFailure { err ->
                arErrorReason = err.message ?: "ARCore 3D tidak tersedia — menggunakan CameraX fallback."
            }
        }

        tryStartSession()

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    if (arErrorReason == null) tryStartSession()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    runCatching { glViewRef?.onPause() }
                    runCatching { arSession?.pause() }
                }
                Lifecycle.Event.ON_DESTROY -> {
                    runCatching { arSession?.close() }
                    arSession = null
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { glViewRef?.onPause() }
            renderer.setSession(null)
            runCatching { arSession?.pause() }
            runCatching { arSession?.close() }
            arSession = null
            renderer.releaseScanner()
        }
    }

    if (arErrorReason != null) {
        fallbackContent(arErrorReason!!)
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

        // Compact ARCore 3D World Tracking Status + Re-align pill bar
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 114.dp, start = 16.dp, end = 16.dp),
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
                    .clickable { alignToken++ }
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
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
