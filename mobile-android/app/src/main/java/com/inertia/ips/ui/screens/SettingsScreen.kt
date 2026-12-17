package com.inertia.ips.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.ar.core.ArCoreApk
import com.inertia.ips.BuildConfig
import com.inertia.ips.diagnostics.AppLogger
import com.inertia.ips.diagnostics.LogEntry
import com.inertia.ips.diagnostics.LogLevel
import com.inertia.ips.network.BackendUrlValidator
import com.inertia.ips.network.BackendVerificationReport
import com.inertia.ips.network.UrlSyntaxResult
import com.inertia.ips.ui.theme.FluentTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(
    currentBaseUrl: String,
    currentWsUrl: String,
    hasCustomBaseUrl: Boolean,
    deviceCode: String,
    isSignedIn: Boolean,
    onVerifyBackendUrl: suspend (String) -> BackendVerificationReport,
    onSaveVerifiedBackendUrl: (normalizedBaseUrl: String, wsUrl: String) -> Unit,
    onResetToDefault: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val logEntries by AppLogger.entries.collectAsState()

    var urlInput by remember(currentBaseUrl) { mutableStateOf(currentBaseUrl) }
    var isVerifying by remember { mutableStateOf(false) }
    var lastReport by remember { mutableStateOf<BackendVerificationReport?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var arCoreSummary by remember { mutableStateOf("Memeriksa dukungan ARCore...") }
    var selectedLogFilter by remember { mutableStateOf("ALL") }
    var diagnosticsNotice by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        var availability = runCatching { ArCoreApk.getInstance().checkAvailability(context) }
            .getOrNull()
        var tries = 0
        while (availability != null && availability.isTransient && tries < 10) {
            delay(200L)
            availability = runCatching { ArCoreApk.getInstance().checkAvailability(context) }.getOrNull()
            tries++
        }
        arCoreSummary = when {
            availability == null -> "Gagal memeriksa ARCoreApk"
            availability.isUnsupported -> "Unsupported ($availability) — CameraX fallback"
            availability == ArCoreApk.Availability.SUPPORTED_INSTALLED -> "Supported & Installed ($availability)"
            else -> "$availability"
        }
    }

    val liveSyntax = remember(urlInput) {
        BackendUrlValidator.validateAndNormalizeSyntax(urlInput)
    }

    val filteredLogs = remember(logEntries, selectedLogFilter) {
        val base = when (selectedLogFilter) {
            "ERR" -> logEntries.filter { it.level == LogLevel.WARN || it.level == LogLevel.ERROR }
            "ARCORE" -> logEntries.filter { it.category == "ARCore" || it.category == "OpenGL" || it.category == "QR" }
            else -> logEntries
        }
        base.asReversed()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FluentTokens.WarmOffWhite)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                            .border(1.dp, FluentTokens.HairlineBorder, CircleShape)
                            .clickable(enabled = !isVerifying) { onBack() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = FluentTokens.TextPrimaryLight,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Column {
                        Text(
                            text = "Backend Settings",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = FluentTokens.TextPrimaryLight,
                        )
                        Text(
                            text = "Server Endpoint & Strict Contract Check",
                            fontSize = 11.sp,
                            color = FluentTokens.TextSecondaryLight,
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (hasCustomBaseUrl) Color(0xFFDCF3E2) else FluentTokens.LavenderSoft)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (hasCustomBaseUrl) "Custom URL" else "Default",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (hasCustomBaseUrl) Color(0xFF1A7F3C) else FluentTokens.BrandPurple,
                    )
                }
            }

            // Active Endpoint Summary Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(FluentTokens.CharcoalSolid)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Dns,
                        contentDescription = null,
                        tint = FluentTokens.LavenderStrong,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Active Backend Configuration",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }

                SummaryLine("REST Base URL", currentBaseUrl)
                SummaryLine("WebSocket Telemetry", currentWsUrl)
                SummaryLine("Terminal Code", deviceCode)
                SummaryLine(
                    "Google Maps API Key",
                    if (BuildConfig.MAPS_API_KEY.isNotBlank()) "Configured in BuildConfig" else "Belum diset (fallback denah CAD lokal)",
                )
                SummaryLine("ARCore 3D Availability", arCoreSummary)
            }

            // Input & Strict Verification Form Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color.White)
                    .border(1.dp, FluentTokens.HairlineBorder, RoundedCornerShape(22.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Backend Base URL",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = FluentTokens.TextPrimaryLight,
                )
                Text(
                    text = "Masukkan URL root server Go Inertia IPS Anda (contoh: https://ips.example.com atau http://192.168.1.50:18080). Aplikasi akan memverifikasi endpoint /api/v1/health dan /api/v1/auth/bootstrap-status secara ketat sebelum menyimpan.",
                    fontSize = 12.sp,
                    color = FluentTokens.TextSecondaryLight,
                    lineHeight = 16.sp,
                )

                OutlinedTextField(
                    value = urlInput,
                    onValueChange = {
                        urlInput = it
                        lastReport = null
                        statusNotice = null
                    },
                    label = { Text("Backend Base URL (http:// or https://)") },
                    placeholder = { Text("https://ips-backend.example.com") },
                    singleLine = true,
                    enabled = !isVerifying,
                    isError = urlInput.isNotBlank() && liveSyntax is UrlSyntaxResult.Invalid,
                    modifier = Modifier.fillMaxWidth(),
                )

                when (liveSyntax) {
                    is UrlSyntaxResult.Valid -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(FluentTokens.WarmOffWhite)
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Normalized Target Preview:",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = FluentTokens.BrandPurple,
                            )
                            Text(
                                text = "HTTP: ${liveSyntax.normalizedBaseUrl}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = FluentTokens.TextPrimaryLight,
                            )
                            Text(
                                text = "WS  : ${liveSyntax.wsUrl}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = FluentTokens.TextSecondaryLight,
                            )
                        }
                    }

                    is UrlSyntaxResult.Invalid -> {
                        if (urlInput.isNotBlank()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFFFEF3F2))
                                    .border(1.dp, Color(0xFFFECDCA), RoundedCornerShape(12.dp))
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = Color(0xFFB42318),
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = liveSyntax.reason,
                                    fontSize = 11.sp,
                                    color = Color(0xFFB42318),
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }

                lastReport?.let { report ->
                    if (report.ok) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFFECFDF3))
                                .border(1.dp, Color(0xFFABEFC6), RoundedCornerShape(14.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = Color(0xFF067647),
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "Backend Valid & Tersimpan (${report.latencyMs} ms)",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF067647),
                                )
                            }
                            Text(
                                text = "Service: ${report.serviceName} • DB: ${report.dbDialect} • Maps API: ${if (report.gmapsConfigured) "Aktif" else "Belum diset"}",
                                fontSize = 11.sp,
                                color = Color(0xFF065F46),
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFFFEF3F2))
                                .border(1.dp, Color(0xFFFECDCA), RoundedCornerShape(14.dp))
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = Color(0xFFB42318),
                                modifier = Modifier.size(18.dp),
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Verifikasi Backend Ditolak",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFB42318),
                                )
                                Text(
                                    text = report.errorMessage,
                                    fontSize = 11.sp,
                                    color = Color(0xFF912018),
                                )
                            }
                        }
                    }
                }

                statusNotice?.takeIf { it.isNotBlank() }?.let { msg ->
                    Text(
                        text = msg,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = FluentTokens.BrandPurple,
                    )
                }

                Button(
                    onClick = {
                        scope.launch {
                            isVerifying = true
                            statusNotice = null
                            val report = onVerifyBackendUrl(urlInput)
                            lastReport = report
                            if (report.ok) {
                                urlInput = report.normalizedBaseUrl
                                onSaveVerifiedBackendUrl(report.normalizedBaseUrl, report.wsUrl)
                                statusNotice = if (isSignedIn) {
                                    "Base URL diperbarui. Jika URL berubah, silakan login ulang ke server baru."
                                } else {
                                    "Base URL terverifikasi dan aktif digunakan untuk Sign In."
                                }
                            }
                            isVerifying = false
                        }
                    },
                    enabled = !isVerifying && liveSyntax is UrlSyntaxResult.Valid,
                    colors = ButtonDefaults.buttonColors(containerColor = FluentTokens.BrandPurple),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    if (isVerifying) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text("Memverifikasi Handshake Backend...", fontWeight = FontWeight.SemiBold)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text("Verify & Save Backend URL", fontWeight = FontWeight.SemiBold)
                    }
                }

                if (hasCustomBaseUrl) {
                    OutlinedButton(
                        onClick = {
                            onResetToDefault()
                            urlInput = BuildConfig.API_BASE_URL.trimEnd('/')
                            lastReport = null
                            statusNotice = "Dikembalikan ke URL default build (${BuildConfig.API_BASE_URL})."
                        },
                        enabled = !isVerifying,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RestartAlt,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text("Reset ke Build Default (${BuildConfig.API_BASE_URL})", fontSize = 12.sp)
                    }
                }
            }

            // Strict Validation Criteria Info
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.White)
                    .border(1.dp, FluentTokens.HairlineBorder, RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Kriteria Validasi Ketat",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = FluentTokens.TextPrimaryLight,
                )
                ValidationBullet("Skema wajib http:// atau https:// tanpa kredensial tertanam, query, maupun fragment.")
                ValidationBullet("Menolak host tidak valid, 0.0.0.0, dan alamat link-local metadata (169.254.x.x).")
                ValidationBullet("Menolak redirect HTTP/HTTPS tersembunyi (301/302) agar endpoint tidak disamarkan.")
                ValidationBullet("Wajib merespons JSON HTTP 200 dengan service='inertia-ips-go' & status='ok' pada /api/v1/health serta boolean 'requiresBootstrap' pada /api/v1/auth/bootstrap-status.")
            }

            // Runtime Diagnostics & Crash Log Viewer Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color.White)
                    .border(1.dp, FluentTokens.HairlineBorder, RoundedCornerShape(22.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BugReport,
                            contentDescription = null,
                            tint = FluentTokens.BrandPurple,
                            modifier = Modifier.size(18.dp),
                        )
                        Column {
                            Text(
                                text = "Runtime Diagnostics & Logs",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = FluentTokens.TextPrimaryLight,
                            )
                            Text(
                                text = "${logEntries.size} events captured (Logcat + In-App Buffer)",
                                fontSize = 11.sp,
                                color = FluentTokens.TextSecondaryLight,
                            )
                        }
                    }

                    val errCount = logEntries.count { it.level == LogLevel.ERROR }
                    if (errCount > 0) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFFFEF3F2))
                                .border(1.dp, Color(0xFFFECDCA), RoundedCornerShape(8.dp))
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = "$errCount ERR",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFB42318),
                            )
                        }
                    }
                }

                // Filter Strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(
                        "ALL" to "All (${logEntries.size})",
                        "ERR" to "Warn/Err (${logEntries.count { it.level == LogLevel.WARN || it.level == LogLevel.ERROR }})",
                        "ARCORE" to "ARCore/GL (${logEntries.count { it.category == "ARCore" || it.category == "OpenGL" || it.category == "QR" }})",
                    ).forEach { (key, label) ->
                        val active = selectedLogFilter == key
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) FluentTokens.BrandPurple else FluentTokens.WarmOffWhite)
                                .border(
                                    1.dp,
                                    if (active) FluentTokens.BrandPurple else FluentTokens.HairlineBorder,
                                    RoundedCornerShape(10.dp),
                                )
                                .clickable { selectedLogFilter = key }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = label,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) Color.White else FluentTokens.TextPrimaryLight,
                            )
                        }
                    }
                }

                // Copy / Share / Clear Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            val report = AppLogger.exportDiagnosticsText(
                                activeBackendUrl = currentBaseUrl,
                                activeWsUrl = currentWsUrl,
                                gmapsKeyConfigured = BuildConfig.MAPS_API_KEY.isNotBlank(),
                                arCoreSummary = arCoreSummary,
                            )
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Inertia IPS Diagnostics", report))
                            diagnosticsNotice = "Laporan diagnostik (${logEntries.size} log) disalin ke clipboard."
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).height(40.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.size(4.dp))
                        Text("Copy", fontSize = 11.sp)
                    }

                    OutlinedButton(
                        onClick = {
                            val report = AppLogger.exportDiagnosticsText(
                                activeBackendUrl = currentBaseUrl,
                                activeWsUrl = currentWsUrl,
                                gmapsKeyConfigured = BuildConfig.MAPS_API_KEY.isNotBlank(),
                                arCoreSummary = arCoreSummary,
                            )
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "Inertia IPS Mobile Diagnostics Log")
                                putExtra(Intent.EXTRA_TEXT, report)
                            }
                            runCatching {
                                context.startActivity(Intent.createChooser(sendIntent, "Share Diagnostics Log"))
                            }.onFailure {
                                diagnosticsNotice = "Tidak ada aplikasi share yang tersedia."
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).height(40.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.size(4.dp))
                        Text("Share", fontSize = 11.sp)
                    }

                    OutlinedButton(
                        onClick = {
                            AppLogger.clear()
                            diagnosticsNotice = "Buffer log dibersihkan."
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f).height(40.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.size(4.dp))
                        Text("Clear", fontSize = 11.sp)
                    }
                }

                diagnosticsNotice?.takeIf { it.isNotBlank() }?.let { msg ->
                    Text(
                        text = msg,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = FluentTokens.BrandPurple,
                    )
                }

                // Bounded Log List
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(250.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(FluentTokens.CharcoalSolid)
                        .padding(8.dp),
                ) {
                    if (filteredLogs.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Belum ada entri log pada filter ini.",
                                fontSize = 11.sp,
                                color = FluentTokens.TextSecondaryDark,
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(filteredLogs, key = { it.id }) { entry ->
                                DiagnosticLogRow(entry)
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DiagnosticLogRow(entry: LogEntry) {
    val badgeColor = when (entry.level) {
        LogLevel.ERROR -> Color(0xFFEF4444)
        LogLevel.WARN -> Color(0xFFF59E0B)
        LogLevel.INFO -> Color(0xFF38BDF8)
        LogLevel.DEBUG -> Color(0xFFA1A1AA)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(badgeColor.copy(alpha = 0.22f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = entry.level.name,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor,
                    )
                }
                Text(
                    text = "${entry.category}/${entry.threadName}",
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    color = FluentTokens.LavenderStrong,
                )
            }
            Text(
                text = entry.timeLabel,
                fontSize = 9.sp,
                fontFamily = FontFamily.Monospace,
                color = FluentTokens.TextSecondaryDark,
            )
        }
        Text(
            text = entry.message,
            fontSize = 11.sp,
            color = Color.White,
            lineHeight = 14.sp,
        )
        if (!entry.throwableSummary.isNullOrBlank()) {
            Text(
                text = entry.throwableSummary,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                color = Color(0xFFFCA5A5),
                lineHeight = 13.sp,
            )
        }
    }
}

@Composable
private fun SummaryLine(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(
            text = label,
            fontSize = 10.sp,
            color = FluentTokens.TextSecondaryDark,
        )
        Text(
            text = value,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            color = Color.White,
        )
    }
}

@Composable
private fun ValidationBullet(text: String) {
    Text(
        text = "• $text",
        fontSize = 11.sp,
        color = FluentTokens.TextSecondaryLight,
        lineHeight = 15.sp,
    )
}
