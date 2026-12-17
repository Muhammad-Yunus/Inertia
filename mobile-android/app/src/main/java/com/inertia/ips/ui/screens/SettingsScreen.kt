package com.inertia.ips.ui.screens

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inertia.ips.BuildConfig
import com.inertia.ips.network.BackendUrlValidator
import com.inertia.ips.network.BackendVerificationReport
import com.inertia.ips.network.UrlSyntaxResult
import com.inertia.ips.ui.theme.FluentTokens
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
    val scope = rememberCoroutineScope()
    var urlInput by remember(currentBaseUrl) { mutableStateOf(currentBaseUrl) }
    var isVerifying by remember { mutableStateOf(false) }
    var lastReport by remember { mutableStateOf<BackendVerificationReport?>(null) }
    var statusNotice by remember { mutableStateOf<String?>(null) }

    val liveSyntax = remember(urlInput) {
        BackendUrlValidator.validateAndNormalizeSyntax(urlInput)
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

                if (!statusNotice.isNullOrBlank()) {
                    Text(
                        text = statusNotice!!,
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

            Spacer(modifier = Modifier.height(24.dp))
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
