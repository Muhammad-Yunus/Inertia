package com.inertia.ips

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.inertia.ips.data.BuildingBundle
import com.inertia.ips.data.BundleDatabase
import com.inertia.ips.data.RouteInstruction
import com.inertia.ips.diagnostics.AppLogger
import com.inertia.ips.engine.AStarRouter
import com.inertia.ips.engine.SensorFusionEngine
import com.inertia.ips.network.ApiClient
import com.inertia.ips.network.AuthUser
import com.inertia.ips.ui.screens.AnchorsScreen
import com.inertia.ips.ui.screens.CalibrationScreen
import com.inertia.ips.ui.screens.LoginScreen
import com.inertia.ips.ui.screens.NavigationScreen
import com.inertia.ips.ui.screens.SettingsScreen
import com.inertia.ips.ui.theme.InertiaFluentTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var bundleDb: BundleDatabase
    private lateinit var apiClient: ApiClient
    private lateinit var sensorFusion: SensorFusionEngine
    private val router = AStarRouter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppLogger.init(applicationContext)
        bundleDb = BundleDatabase(applicationContext)
        apiClient = ApiClient(applicationContext, bundleDb)
        sensorFusion = SensorFusionEngine(applicationContext)

        setContent {
            InertiaFluentTheme {
                val scope = rememberCoroutineScope()
                var currentUser by remember { mutableStateOf<AuthUser?>(apiClient.getSavedUser()) }
                var activeScreen by remember { mutableStateOf("calibrate") }
                var showSettings by remember { mutableStateOf(false) }
                var activeBackendUrl by remember { mutableStateOf(apiClient.getEffectiveBaseUrl()) }
                var activeWsUrl by remember { mutableStateOf(apiClient.getEffectiveWsUrl()) }
                var hasCustomBackendUrl by remember { mutableStateOf(!apiClient.getCustomBaseUrl().isNullOrBlank()) }
                var navMode by remember { mutableStateOf("AR") }
                var loginBusy by remember { mutableStateOf(false) }
                var loginError by remember { mutableStateOf<String?>(null) }
                var wsConnected by remember { mutableStateOf(false) }
                var bundle by remember { mutableStateOf<BuildingBundle?>(bundleDb.loadBundle(apiClient.getActiveBuildingId())) }
                var selectedGoalNodeId by remember { mutableStateOf<String?>(null) }
                var statusBanner by remember { mutableStateOf("") }
                val deviceCode = remember { apiClient.getOrCreateDeviceCode() }

                val pose by sensorFusion.pose.collectAsState()
                val isCalibrating10m by sensorFusion.isCalibrating10m.collectAsState()
                val calibrationSteps by sensorFusion.calibrationSteps.collectAsState()

                val runtimePermissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) { grants ->
                    AppLogger.i("Lifecycle", "Runtime permissions result: $grants")
                    sensorFusion.startRadioAndLocationUpdates()
                }

                val destinations = remember(bundle) {
                    bundle?.nodes
                        ?.filter { it.nodeType == "room" || it.nodeType == "entrance" }
                        ?.ifEmpty { bundle?.nodes.orEmpty() }
                        .orEmpty()
                }

                val effectiveGoalId = selectedGoalNodeId ?: destinations.firstOrNull()?.id

                val routeInstruction: RouteInstruction = remember(bundle, pose.floorCode, pose.xM, pose.yM, effectiveGoalId) {
                    val b = bundle
                    val goalNode = b?.nodes?.firstOrNull { it.id == effectiveGoalId } ?: b?.nodes?.lastOrNull()
                    if (b == null || b.nodes.isEmpty() || goalNode == null) {
                        RouteInstruction("--", "Sync building bundle", "No active route", "--:--", "--", "--", emptyList())
                    } else {
                        val start = router.findNearestNode(b, pose.floorCode, pose.xM, pose.yM) ?: b.nodes.first()
                        router.findShortestPath(b, start.id, goalNode.id)
                    }
                }

                LaunchedEffect(currentUser) {
                    if (currentUser != null) {
                        val perms = mutableListOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.CAMERA,
                        )
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            perms.add(Manifest.permission.ACTIVITY_RECOGNITION)
                        }
                        runtimePermissionLauncher.launch(perms.toTypedArray())

                        sensorFusion.start50HzSensors()
                        apiClient.connectTelemetryStream { connected ->
                            wsConnected = connected
                            AppLogger.i("Network", "WebSocket telemetry connected=$connected")
                        }
                        val activeBldgId = apiClient.resolveActiveBuildingId()
                        val synced = apiClient.syncBuildingBundle(activeBldgId)
                        if (synced != null) {
                            bundle = synced
                            sensorFusion.setBuildingBundle(synced)
                            statusBanner = "Bundle v${synced.bundleVersion} synced (${synced.nodes.size} nodes)"
                            AppLogger.i("Lifecycle", "Active bundle ready: ${synced.building.code} v${synced.bundleVersion} (${synced.floors.size} floors, ${synced.nodes.size} nodes)")
                        } else {
                            AppLogger.w("Network", "No synced or cached bundle available for buildingId=$activeBldgId")
                        }
                    } else {
                        sensorFusion.stopSensors()
                        wsConnected = false
                    }
                }

                LaunchedEffect(currentUser) {
                    if (currentUser == null) return@LaunchedEffect
                    while (true) {
                        apiClient.sendTelemetryTick(sensorFusion.pose.value)
                        delay(500L)
                    }
                }

                if (showSettings) {
                    SettingsScreen(
                        currentBaseUrl = activeBackendUrl,
                        currentWsUrl = activeWsUrl,
                        hasCustomBaseUrl = hasCustomBackendUrl,
                        deviceCode = deviceCode,
                        isSignedIn = currentUser != null,
                        onVerifyBackendUrl = { rawUrl -> apiClient.verifyBackendUrl(rawUrl) },
                        onSaveVerifiedBackendUrl = { normalizedBase, wsUrl ->
                            val sessionCleared = apiClient.applyVerifiedBackendUrl(normalizedBase, wsUrl)
                            activeBackendUrl = apiClient.getEffectiveBaseUrl()
                            activeWsUrl = apiClient.getEffectiveWsUrl()
                            hasCustomBackendUrl = !apiClient.getCustomBaseUrl().isNullOrBlank()
                            if (sessionCleared && currentUser != null) {
                                apiClient.disconnectTelemetryStream()
                                sensorFusion.stopSensors()
                                wsConnected = false
                                currentUser = null
                                bundle = null
                                selectedGoalNodeId = null
                                activeScreen = "calibrate"
                                loginError = null
                            }
                        },
                        onResetToDefault = {
                            val sessionCleared = apiClient.resetBackendUrlToDefault()
                            activeBackendUrl = apiClient.getEffectiveBaseUrl()
                            activeWsUrl = apiClient.getEffectiveWsUrl()
                            hasCustomBackendUrl = false
                            if (sessionCleared && currentUser != null) {
                                apiClient.disconnectTelemetryStream()
                                sensorFusion.stopSensors()
                                wsConnected = false
                                currentUser = null
                                bundle = null
                                selectedGoalNodeId = null
                                activeScreen = "calibrate"
                                loginError = null
                            }
                        },
                        onBack = { showSettings = false },
                    )
                } else if (currentUser == null) {
                    LoginScreen(
                        isLoading = loginBusy,
                        errorMessage = loginError,
                        activeBackendUrl = activeBackendUrl,
                        hasCustomBackendUrl = hasCustomBackendUrl,
                        onOpenSettings = { showSettings = true },
                        onLogin = { email, pass ->
                            scope.launch {
                                loginBusy = true
                                loginError = null
                                runCatching { apiClient.login(email, pass) }
                                    .onSuccess { currentUser = it }
                                    .onFailure { loginError = it.message ?: "Login error" }
                                loginBusy = false
                            }
                        },
                        onRegister = { fullName, email, pass ->
                            scope.launch {
                                loginBusy = true
                                loginError = null
                                runCatching { apiClient.register(fullName, email, pass) }
                                    .onSuccess { currentUser = it }
                                    .onFailure { loginError = it.message ?: "Registration error" }
                                loginBusy = false
                            }
                        },
                    )
                } else {
                    when (activeScreen) {
                        "nav" -> NavigationScreen(
                            pose = pose,
                            route = routeInstruction,
                            bundle = bundle,
                            destinations = destinations,
                            selectedGoalNodeId = effectiveGoalId,
                            onSelectDestination = { selectedGoalNodeId = it },
                            initialViewMode = navMode,
                            onQrAnchorScanned = { scannedCode ->
                                val anchor = bundle?.anchors?.firstOrNull {
                                    it.code.equals(scannedCode, ignoreCase = true)
                                }
                                if (anchor != null) {
                                    val flCode = bundle?.floors?.firstOrNull { it.id == anchor.floorId }?.levelCode ?: pose.floorCode
                                    sensorFusion.applyQrAnchorRelock(anchor, flCode)
                                    scope.launch {
                                        apiClient.sendTelemetryTick(sensorFusion.pose.value, anchor.code)
                                    }
                                    statusBanner = "QR Relock: ${anchor.code}"
                                    AppLogger.i("QR", "Relocked pose via QR anchor ${anchor.code} on floor $flCode")
                                } else {
                                    AppLogger.w("QR", "Scanned unknown QR code '$scannedCode' (not in building anchors)")
                                }
                            },
                            onVisualOdometryDelta = { dxM, dyM, dzM ->
                                sensorFusion.applyVisualOdometryDelta(dxM, dyM, dzM)
                            },
                            onVioTrackingChanged = { active ->
                                sensorFusion.setArVioTrackingActive(active)
                            },
                            onExitToCalibrate = { activeScreen = "calibrate" },
                        )

                        "anchors" -> AnchorsScreen(
                            bundle = bundle,
                            pose = pose,
                            wsConnected = wsConnected,
                            onRelockAnchor = { anchor ->
                                val flCode = bundle?.floors?.firstOrNull { it.id == anchor.floorId }?.levelCode ?: pose.floorCode
                                sensorFusion.applyQrAnchorRelock(anchor, flCode)
                                scope.launch {
                                    apiClient.sendTelemetryTick(sensorFusion.pose.value, anchor.code)
                                }
                                statusBanner = "QR Anchor ${anchor.code} relock transmitted"
                            },
                            onOpenMap2D = {
                                navMode = "2D"
                                activeScreen = "nav"
                            },
                            onOpenArNav = {
                                navMode = "AR"
                                activeScreen = "nav"
                            },
                            onOpenCalibrate = { activeScreen = "calibrate" },
                        )

                        else -> CalibrationScreen(
                            pose = pose,
                            userName = currentUser?.fullName ?: "Operator",
                            deviceCode = deviceCode,
                            wsConnected = wsConnected,
                            statusMessage = statusBanner,
                            isCalibrating10m = isCalibrating10m,
                            calibrationSteps = calibrationSteps,
                            onToggle10mCalibration = {
                                if (!isCalibrating10m) {
                                    sensorFusion.start10mWalkCalibration()
                                    statusBanner = "Walk 10m steadily, then tap Finish 10m Walk"
                                } else {
                                    sensorFusion.finish10mWalkCalibration()
                                        .onSuccess { k ->
                                            statusBanner = "10m calibration converged (K=${"%.2f".format(k)})"
                                        }
                                        .onFailure { err ->
                                            statusBanner = err.message ?: "Calibration incomplete"
                                        }
                                }
                            },
                            onTriggerQrReset = {
                                navMode = "AR"
                                activeScreen = "nav"
                            },
                            onOpenMap2D = {
                                navMode = "2D"
                                activeScreen = "nav"
                            },
                            onOpenArNav = {
                                navMode = "AR"
                                activeScreen = "nav"
                            },
                            onOpenAnchors = { activeScreen = "anchors" },
                            onOpenSettings = { showSettings = true },
                            onSignOut = {
                                scope.launch {
                                    apiClient.logout()
                                    currentUser = null
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        apiClient.disconnectTelemetryStream()
        sensorFusion.stopSensors()
    }
}
