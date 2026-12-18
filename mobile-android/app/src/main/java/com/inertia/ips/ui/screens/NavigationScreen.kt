package com.inertia.ips.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Straight
import androidx.compose.material.icons.rounded.TurnLeft
import androidx.compose.material.icons.rounded.TurnRight
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.rememberCameraPositionState
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.inertia.ips.BuildConfig
import com.inertia.ips.ar.ArCoreWalkthroughView
import com.inertia.ips.data.BuildingBundle
import com.inertia.ips.data.NavNode
import com.inertia.ips.data.PoseEstimate
import com.inertia.ips.data.RouteInstruction
import com.inertia.ips.diagnostics.AppLogger
import com.inertia.ips.diagnostics.LogLevel
import com.inertia.ips.ui.theme.FluentTokens
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

@Composable
fun NavigationScreen(
    pose: PoseEstimate,
    route: RouteInstruction,
    bundle: BuildingBundle?,
    destinations: List<NavNode>,
    selectedGoalNodeId: String?,
    onSelectDestination: (String) -> Unit,
    initialViewMode: String = "AR",
    onQrAnchorScanned: (String) -> Unit,
    onVisualOdometryDelta: (Double, Double, Double) -> Unit = { _, _, _ -> },
    onVioTrackingChanged: (Boolean) -> Unit = {},
    onExitToCalibrate: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var viewMode by remember(initialViewMode) { mutableStateOf(initialViewMode) }
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    val relativeBearingDeg = remember(pose.xM, pose.yM, pose.headingDeg, route.waypoints) {
        val next = route.waypoints.getOrNull(1) ?: route.waypoints.firstOrNull()
        if (next == null) {
            0f
        } else {
            val targetDeg = ((atan2(next.xM - pose.xM, -(next.yM - pose.yM)) * 180.0 / PI) + 360.0) % 360.0
            var delta = (targetDeg - pose.headingDeg + 540.0) % 360.0 - 180.0
            delta.coerceIn(-65.0, 65.0).toFloat()
        }
    }

    val maneuverIcon = when {
        relativeBearingDeg > 22f -> Icons.Rounded.TurnRight
        relativeBearingDeg < -22f -> Icons.Rounded.TurnLeft
        else -> Icons.Rounded.Straight
    }

    val activeFloorObj = remember(bundle, pose.floorCode) {
        bundle?.floors?.firstOrNull { it.levelCode == pose.floorCode }
            ?: bundle?.floors?.firstOrNull()
    }
    val activeFloorId = activeFloorObj?.id
    val floorWalls = remember(bundle, activeFloorId) {
        bundle?.walls?.filter { activeFloorId == null || it.floorId == activeFloorId }.orEmpty()
    }
    val floorWaypoints = remember(route.waypoints, activeFloorId) {
        route.waypoints.filter { activeFloorId == null || it.floorId == activeFloorId }
    }
    val floorAnchors = remember(bundle, activeFloorId) {
        bundle?.anchors?.filter { activeFloorId == null || it.floorId == activeFloorId }.orEmpty()
    }
    val destinationNode = remember(bundle, selectedGoalNodeId, floorWaypoints) {
        bundle?.nodes?.firstOrNull { it.id == selectedGoalNodeId } ?: floorWaypoints.lastOrNull()
    }
    val floorCeilingHeightM = (activeFloorObj?.heightM?.toFloat() ?: 3.0f).coerceIn(2.2f, 3.6f)

    Box(modifier = Modifier.fillMaxSize().background(Color(0xFF1D1B20))) {
        if (viewMode == "AR") {
            if (hasCameraPermission) {
                ArCoreWalkthroughView(
                    lifecycleOwner = lifecycleOwner,
                    pose = pose,
                    floorWaypoints = floorWaypoints,
                    destinationNode = destinationNode,
                    floorWalls = floorWalls,
                    floorAnchors = floorAnchors,
                    floorCeilingHeightM = floorCeilingHeightM,
                    onQrCodeDetected = onQrAnchorScanned,
                    onVisualOdometryDelta = onVisualOdometryDelta,
                    onVioTrackingChanged = onVioTrackingChanged,
                    fallbackContent = { fallbackReason ->
                        Box(modifier = Modifier.fillMaxSize()) {
                            CameraXQrPreview(
                                lifecycleOwner = lifecycleOwner,
                                onQrCodeDetected = onQrAnchorScanned,
                            )

                            // Fallback 2D Bearing-aligned Corridor Overlay when ARCore is unsupported
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val w = size.width
                                val h = size.height
                                rotate(degrees = relativeBearingDeg * 0.45f, pivot = Offset(w * 0.5f, h * 0.86f)) {
                                    val carpet = Path().apply {
                                        moveTo(w * 0.43f, h * 0.48f)
                                        lineTo(w * 0.59f, h * 0.48f)
                                        lineTo(w * 0.80f, h * 0.86f)
                                        lineTo(w * 0.24f, h * 0.86f)
                                        close()
                                    }
                                    drawPath(
                                        path = carpet,
                                        brush = Brush.verticalGradient(
                                            listOf(
                                                Color(0x886B2D9E),
                                                Color(0xAA7719AA),
                                                Color(0xBB8434B5),
                                            )
                                        ),
                                    )
                                    drawPath(
                                        path = carpet,
                                        color = Color(0xCCA66EE0),
                                        style = Stroke(width = 4f),
                                    )

                                    listOf(0.56f, 0.65f, 0.74f).forEachIndexed { idx, cy ->
                                        val half = 22f + idx * 11f
                                        val chevron = Path().apply {
                                            moveTo(w * 0.5f - half, h * cy + 16f)
                                            lineTo(w * 0.5f, h * cy - 10f)
                                            lineTo(w * 0.5f + half, h * cy + 16f)
                                        }
                                        drawPath(
                                            path = chevron,
                                            color = Color.White.copy(alpha = 0.92f),
                                            style = Stroke(width = 7f, cap = StrokeCap.Round),
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 114.dp, start = 16.dp, end = 16.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(FluentTokens.CharcoalAcrylic)
                                    .border(1.dp, Color(0xFFF59E0B).copy(alpha = 0.55f), RoundedCornerShape(12.dp))
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Info,
                                    contentDescription = "Fallback AR Info",
                                    tint = Color(0xFFFBBF24),
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = fallbackReason,
                                    fontSize = 11.sp,
                                    color = Color(0xFFFDE68A),
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    },
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xFF2B2830), Color(0xFF47444E), Color(0xFF2B2830))
                            )
                        )
                        .clickable { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Tap to Enable ARCore 3D & QR Camera Feed",
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        } else {
            val hasGoogleMapsKey = BuildConfig.MAPS_API_KEY.isNotBlank()
            val originLat = bundle?.building?.originLat ?: 0.0
            val originLng = bundle?.building?.originLng ?: 0.0

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFFF5F3EE))
            ) {
                if (hasGoogleMapsKey && bundle != null) {
                    val cameraState = rememberCameraPositionState {
                        position = CameraPosition.fromLatLngZoom(LatLng(originLat, originLng), 19.5f)
                    }
                    GoogleMap(
                        modifier = Modifier.fillMaxSize(),
                        cameraPositionState = cameraState,
                        properties = MapProperties(isBuildingEnabled = true, isIndoorEnabled = true),
                        uiSettings = MapUiSettings(zoomControlsEnabled = false, compassEnabled = false),
                    )
                }

                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(if (hasGoogleMapsKey) Color(0x66F5F3EE) else Color(0xFFF5F3EE))
                ) {

                    var minX = Double.POSITIVE_INFINITY
                    var maxX = Double.NEGATIVE_INFINITY
                    var minY = Double.POSITIVE_INFINITY
                    var maxY = Double.NEGATIVE_INFINITY

                    fun expand(x: Double, y: Double) {
                        if (x.isFinite() && y.isFinite()) {
                            minX = min(minX, x)
                            maxX = max(maxX, x)
                            minY = min(minY, y)
                            maxY = max(maxY, y)
                        }
                    }

                    if (activeFloorObj != null) {
                        val rad = activeFloorObj.helmertRotationDeg * PI / 180.0
                        val c = cos(rad)
                        val s = sin(rad)
                        val sc = if (activeFloorObj.helmertScale > 0.0) activeFloorObj.helmertScale else 0.1
                        val cw = activeFloorObj.cadWidthPx.coerceAtLeast(100).toDouble()
                        val ch = activeFloorObj.cadHeightPx.coerceAtLeast(100).toDouble()
                        listOf(0.0 to 0.0, cw to 0.0, cw to ch, 0.0 to ch).forEach { (px, py) ->
                            expand(
                                sc * (px * c - py * s) + activeFloorObj.helmertTx,
                                sc * (px * s + py * c) + activeFloorObj.helmertTy,
                            )
                        }
                    }
                    floorWalls.forEach { w -> w.points.forEach { expand(it.x, it.y) } }
                    floorWaypoints.forEach { expand(it.xM, it.yM) }

                    if (!minX.isFinite() || maxX <= minX || !minY.isFinite() || maxY <= minY) {
                        minX = 0.0; maxX = 76.0; minY = 0.0; maxY = 44.0
                    }

                    val spanX = max(4.0, (maxX - minX) + 4.0)
                    val spanY = max(4.0, (maxY - minY) + 4.0)
                    val usableW = size.width * 0.92f
                    val usableH = size.height * 0.68f
                    val uniformScale = min(usableW / spanX.toFloat(), usableH / spanY.toFloat())
                    val drawW = spanX.toFloat() * uniformScale
                    val drawH = spanY.toFloat() * uniformScale
                    val originScreenX = (size.width - drawW) * 0.5f - (minX.toFloat() - 2f) * uniformScale
                    val originScreenY = size.height * 0.14f + (usableH - drawH) * 0.5f - (minY.toFloat() - 2f) * uniformScale

                    fun toScreen(xM: Double, yM: Double): Offset = Offset(
                        originScreenX + xM.toFloat() * uniformScale,
                        originScreenY + yM.toFloat() * uniformScale,
                    )

                    floorWalls.forEach { wall ->
                        if (wall.points.size >= 3) {
                            val path = Path().apply {
                                val p0 = toScreen(wall.points[0].x, wall.points[0].y)
                                moveTo(p0.x, p0.y)
                                wall.points.drop(1).forEach { pt ->
                                    val p = toScreen(pt.x, pt.y)
                                    lineTo(p.x, p.y)
                                }
                                close()
                            }
                            drawPath(path, Color(0x33E5484D))
                            drawPath(path, Color(0xFFD94B5A), style = Stroke(width = 2.5f))
                        } else if (wall.points.size == 2) {
                            drawLine(
                                color = Color(0xFFD94B5A),
                                start = toScreen(wall.points[0].x, wall.points[0].y),
                                end = toScreen(wall.points[1].x, wall.points[1].y),
                                strokeWidth = 4f,
                                cap = StrokeCap.Round,
                            )
                        }
                    }

                    if (floorWaypoints.size >= 2) {
                        for (i in 0 until floorWaypoints.lastIndex) {
                            val a = floorWaypoints[i]
                            val b = floorWaypoints[i + 1]
                            drawLine(
                                color = FluentTokens.BrandPurple,
                                start = toScreen(a.xM, a.yM),
                                end = toScreen(b.xM, b.yM),
                                strokeWidth = 6f,
                            )
                        }
                    } else if (floorWaypoints.size == 1) {
                        val pt = floorWaypoints.first()
                        val center = toScreen(pt.xM, pt.yM)
                        drawCircle(
                            color = FluentTokens.BrandPurple,
                            radius = 12f,
                            center = center,
                            style = Stroke(width = 4f),
                        )
                    }

                    pose.particles.forEach { pt ->
                        drawCircle(
                            color = FluentTokens.BrandPurpleVibrant.copy(alpha = 0.45f),
                            radius = 4f,
                            center = toScreen(pt.x, pt.y),
                        )
                    }
                    drawCircle(
                        color = FluentTokens.BrandPurple,
                        radius = 14f,
                        center = toScreen(pose.xM, pose.yM),
                    )
                }

                if (!hasGoogleMapsKey) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(top = 116.dp, start = 16.dp, end = 16.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(FluentTokens.CharcoalAcrylic)
                            .border(1.dp, Color(0xFFF59E0B).copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Info,
                            contentDescription = "Google Maps Key Missing",
                            tint = Color(0xFFFBBF24),
                            modifier = Modifier.size(18.dp),
                        )
                        Column {
                            Text(
                                text = "Google Maps API key (GMAPS_API_KEY) belum diset",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFFDE68A),
                            )
                            Text(
                                text = "Basemap Google Maps dinonaktifkan — menampilkan denah vektor CAD lokal.",
                                fontSize = 11.sp,
                                color = FluentTokens.TextSecondaryDark,
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 22.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(FluentTokens.CharcoalAcrylic)
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(22.dp))
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(RoundedCornerShape(15.dp))
                    .background(FluentTokens.LavenderSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = maneuverIcon,
                    contentDescription = route.primaryManeuver,
                    tint = FluentTokens.BrandPurple,
                    modifier = Modifier.size(32.dp),
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column {
                Text(
                    text = route.primaryDistanceLabel,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = FluentTokens.TextPrimaryDark,
                )
                Text(
                    text = route.primaryManeuver,
                    fontSize = 14.sp,
                    color = FluentTokens.TextSecondaryDark,
                )
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 14.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(FluentTokens.CharcoalAcrylic)
                .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(18.dp))
                .padding(5.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            listOf("2D Map" to "2D", "AR View" to "AR").forEach { (label, code) ->
                val active = viewMode == code
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(13.dp))
                        .background(if (active) FluentTokens.BrandPurpleVibrant else Color.Transparent)
                        .clickable {
                            viewMode = code
                            AppLogger.i("ARCore", "Navigation view mode switched to $code")
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(FluentTokens.CharcoalAcrylic)
                .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(24.dp))
                .padding(16.dp),
        ) {
            if (destinations.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                ) {
                    items(destinations, key = { it.id }) { dest ->
                        val isGoal = dest.id == selectedGoalNodeId
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isGoal) FluentTokens.BrandPurpleVibrant else FluentTokens.RecessedTile)
                                .clickable { onSelectDestination(dest.id) }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = dest.label,
                                fontSize = 11.sp,
                                fontWeight = if (isGoal) FontWeight.Bold else FontWeight.Medium,
                                color = Color.White,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = route.destinationName,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        text = "Floor ${pose.floorCode} (${"%+.1f".format(pose.zM)}m) • ±${"%.2f".format(pose.accuracyM)}m • ${pose.particleConfidence.toInt()}% PF",
                        fontSize = 11.sp,
                        color = FluentTokens.TextSecondaryDark,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(FluentTokens.RecessedTile)
                        .clickable { onExitToCalibrate() }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "Exit",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetricRecessedTile("Arrival", route.etaClock, Modifier.weight(1f))
                MetricRecessedTile("Time", route.etaMinutes, Modifier.weight(1f))
                MetricRecessedTile("Distance", route.remainingDistanceLabel, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun MetricRecessedTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(FluentTokens.RecessedTile)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text = label, fontSize = 11.sp, color = FluentTokens.TextSecondaryDark)
        Spacer(modifier = Modifier.height(2.dp))
        Text(text = value, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
    }
}

@Composable
@Suppress("UnsafeOptInUsageError")
private fun CameraXQrPreview(
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    onQrCodeDetected: (String) -> Unit,
) {
    val executor = remember { Executors.newSingleThreadExecutor() }
    val scanner = remember { BarcodeScanning.getClient() }
    var lastScanned by remember { mutableStateOf("") }
    var lastScanTimeMs by remember { mutableLongStateOf(0L) }
    var boundProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    DisposableEffect(lifecycleOwner) {
        onDispose {
            runCatching { boundProvider?.unbindAll() }
            runCatching { scanner.close() }
            runCatching { executor.shutdown() }
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            val previewView = PreviewView(ctx)
            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
            cameraProviderFuture.addListener({
                val cameraProvider = runCatching { cameraProviderFuture.get() }
                    .onFailure { AppLogger.e("ARCore", "CameraX fallback ProcessCameraProvider.get() failed", it) }
                    .getOrNull() ?: return@addListener
                boundProvider = cameraProvider
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val analyzer = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also { analysis ->
                        analysis.setAnalyzer(executor) { imageProxy ->
                            val mediaImage = imageProxy.image
                            if (mediaImage != null) {
                                val input = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                                scanner.process(input)
                                    .addOnSuccessListener { barcodes ->
                                        val code = barcodes.firstOrNull()?.rawValue
                                        val now = System.currentTimeMillis()
                                        if (!code.isNullOrBlank() && (code != lastScanned || (now - lastScanTimeMs) > 5000L)) {
                                            lastScanned = code
                                            lastScanTimeMs = now
                                            AppLogger.i("QR", "Detected QR anchor from CameraX fallback: $code")
                                            onQrCodeDetected(code)
                                        }
                                    }
                                    .addOnFailureListener { err ->
                                        AppLogger.logThrottled(
                                            "camx_qr_err",
                                            5000L,
                                            LogLevel.WARN,
                                            "QR",
                                            "CameraX fallback QR scan error",
                                            err,
                                        )
                                    }
                                    .addOnCompleteListener { imageProxy.close() }
                            } else {
                                imageProxy.close()
                            }
                        }
                    }

                runCatching {
                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analyzer,
                    )
                    AppLogger.i("ARCore", "CameraX fallback preview & QR analyzer bound cleanly")
                }.onFailure {
                    AppLogger.e("ARCore", "CameraX fallback bindToLifecycle failed", it)
                }
            }, ContextCompat.getMainExecutor(ctx))
            previewView
        },
    )
}
