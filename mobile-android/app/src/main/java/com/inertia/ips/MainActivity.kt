package com.inertia.ips

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import com.inertia.ips.engine.AStarRouter
import com.inertia.ips.engine.SensorFusionEngine
import com.inertia.ips.network.ApiClient
import com.inertia.ips.network.AuthUser
import com.inertia.ips.ui.screens.AnchorsScreen
import com.inertia.ips.ui.screens.CalibrationScreen
import com.inertia.ips.ui.screens.LoginScreen
import com.inertia.ips.ui.screens.NavigationScreen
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

        bundleDb = BundleDatabase(applicationContext)
        apiClient = ApiClient(applicationContext, bundleDb)
        sensorFusion = SensorFusionEngine(applicationContext)

        setContent {
            InertiaFluentTheme {
                val scope = rememberCoroutineScope()
                var currentUser by remember { mutableStateOf<AuthUser?>(apiClient.getSavedUser()) }
                var activeScreen by remember { mutableStateOf("calibrate") }
                var navMode by remember { mutableStateOf("AR") }
                var loginBusy by remember { mutableStateOf(false) }
                var loginError by remember { mutableStateOf<String?>(null) }
                var wsConnected by remember { mutableStateOf(false) }
                var bundle by remember { mutableStateOf<BuildingBundle?>(bundleDb.loadBundle("bldg-hq-block-b")) }
                var statusBanner by remember { mutableStateOf("") }

                val pose by sensorFusion.pose.collectAsState()

                val routeInstruction: RouteInstruction = remember(bundle, pose.floorCode, pose.xM, pose.yM) {
                    val b = bundle
                    if (b == null || b.nodes.isEmpty()) {
                        RouteInstruction("--", "Sync building bundle", "No active route", "--:--", "--", "--", emptyList())
                    } else {
                        val start = router.findNearestNode(b, pose.floorCode, pose.xM, pose.yM)
                            ?: b.nodes.firstOrNull { it.code == "N-210" }
                            ?: b.nodes.first()
                        val goal = b.nodes.firstOrNull { it.label.contains("Server Room", ignoreCase = true) } ?: b.nodes.last()
                        router.findShortestPath(b, start.id, goal.id)
                    }
                }

                LaunchedEffect(currentUser) {
                    if (currentUser != null) {
                        sensorFusion.start50HzSensors()
                        apiClient.connectTelemetryStream { connected -> wsConnected = connected }
                        val synced = apiClient.syncBuildingBundle("bldg-hq-block-b")
                        if (synced != null) {
                            bundle = synced
                            sensorFusion.setBuildingBundle(synced)
                            statusBanner = "Bundle v${synced.bundleVersion} synced (${synced.nodes.size} nodes)"
                        }
                    } else {
                        sensorFusion.stopSensors()
                        wsConnected = false
                    }
                }

                // Stream 500ms telemetry tick to Golang WebSocket hub
                LaunchedEffect(currentUser) {
                    if (currentUser == null) return@LaunchedEffect
                    while (true) {
                        apiClient.sendTelemetryTick("DEV-04", sensorFusion.pose.value)
                        delay(500L)
                    }
                }

                if (currentUser == null) {
                    LoginScreen(
                        isLoading = loginBusy,
                        errorMessage = loginError,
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
                            initialViewMode = navMode,
                            onQrAnchorScanned = { scannedCode ->
                                val anchor = bundle?.anchors?.firstOrNull {
                                    it.code.equals(scannedCode, ignoreCase = true)
                                }
                                if (anchor != null) {
                                    val flCode = bundle?.floors?.firstOrNull { it.id == anchor.floorId }?.levelCode ?: pose.floorCode
                                    sensorFusion.applyQrAnchorRelock(anchor, flCode)
                                    apiClient.sendTelemetryTick("DEV-04", sensorFusion.pose.value, anchor.code)
                                    statusBanner = "QR Relock: ${anchor.code}"
                                }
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
                                    apiClient.sendTelemetryTick("DEV-04", sensorFusion.pose.value, anchor.code)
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
                            userName = currentUser?.fullName ?: "M. Yunus",
                            wsConnected = wsConnected,
                            statusMessage = statusBanner,
                            onRun10mCalibration = {
                                sensorFusion.apply10mWalkCalibration(15)
                                statusBanner = "10m calibration converged (K=${"%.2f".format(sensorFusion.pose.value.weinbergK)})"
                            },
                            onTriggerQrReset = {
                                val anchor = bundle?.anchors?.firstOrNull { it.anchorType == "qr" }
                                if (anchor != null) {
                                    val flCode = bundle?.floors?.firstOrNull { it.id == anchor.floorId }?.levelCode ?: pose.floorCode
                                    sensorFusion.applyQrAnchorRelock(anchor, flCode)
                                    scope.launch {
                                        apiClient.sendTelemetryTick("DEV-04", sensorFusion.pose.value, anchor.code)
                                    }
                                    statusBanner = "QR Anchor ${anchor.code} relock transmitted"
                                } else {
                                    statusBanner = "No QR anchor synced in offline bundle"
                                }
                            },
                            onSimulateStep = {
                                sensorFusion.simulateStep()
                                statusBanner = "Step predicted via 250-particle filter"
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
        sensorFusion.stopSensors()
    }
}
