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
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Anchor
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inertia.ips.data.PoseEstimate
import com.inertia.ips.ui.theme.FluentTokens

@Composable
fun CalibrationScreen(
    pose: PoseEstimate,
    userName: String,
    deviceCode: String,
    wsConnected: Boolean,
    statusMessage: String,
    isCalibrating10m: Boolean,
    calibrationSteps: Int,
    onToggle10mCalibration: () -> Unit,
    onTriggerQrReset: () -> Unit,
    onOpenMap2D: () -> Unit,
    onOpenArNav: () -> Unit,
    onOpenAnchors: () -> Unit,
    onOpenSettings: () -> Unit,
    onSignOut: () -> Unit,
) {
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Sensor Fusion & Engine",
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        color = FluentTokens.TextPrimaryLight,
                    )
                    Text(
                        text = statusMessage.ifBlank { "$userName • $deviceCode • 250 Particles" },
                        fontSize = 11.sp,
                        color = FluentTokens.BrandPurple,
                        fontWeight = FontWeight.Medium,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (wsConnected) Color(0xFFDCF3E2) else FluentTokens.LavenderSoft)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (wsConnected) "WS 500ms" else "Offline",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (wsConnected) Color(0xFF1A7F3C) else FluentTokens.BrandPurple,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                            .border(1.dp, FluentTokens.HairlineBorder, CircleShape)
                            .clickable { onOpenSettings() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "Backend Settings",
                            tint = FluentTokens.BrandPurple,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                            .border(1.dp, FluentTokens.HairlineBorder, CircleShape)
                            .clickable { onSignOut() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Logout,
                            contentDescription = "Sign Out",
                            tint = FluentTokens.TextSecondaryLight,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(FluentTokens.CharcoalSolid)
                    .padding(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(FluentTokens.GreenBadgeBg)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "● 50 Hz IMU Active",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = FluentTokens.GreenStatus,
                        )
                    }
                    Text(
                        text = "PF Conf: ${"%.1f".format(pose.particleConfidence)}%",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = FluentTokens.TextSecondaryDark,
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("Weinberg K", fontSize = 12.sp, color = FluentTokens.TextSecondaryDark)
                        Text(
                            text = "%.2f".format(pose.weinbergK),
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("Gyro Yaw", fontSize = 12.sp, color = FluentTokens.TextSecondaryDark)
                        Text(
                            text = "${"%.1f".format(pose.headingDeg)}°",
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
                        .padding(vertical = 10.dp, horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    StatusCol("Baro", "${"%.1f".format(pose.baroHpa)} hPa")
                    StatusCol("Floor", pose.floorCode)
                    StatusCol("Wi-Fi", "${pose.wifiApCount} APs")
                    StatusCol("GNSS", pose.gnssState)
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (isCalibrating10m) FluentTokens.BrandPurpleVibrant else FluentTokens.WarmOffWhite)
                            .clickable { onToggle10mCalibration() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (isCalibrating10m) {
                                "Finish 10m Walk ($calibrationSteps steps)"
                            } else {
                                "Start 10m Walk Calibration"
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isCalibrating10m) Color.White else FluentTokens.TextPrimaryLight,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(FluentTokens.RecessedTile)
                            .clickable { onTriggerQrReset() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = "Scan QR Anchor",
                            tint = Color.White,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .height(176.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(FluentTokens.CharcoalSolid)
                        .clickable { onOpenAnchors() }
                        .padding(16.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QrCodeScanner,
                        contentDescription = null,
                        tint = FluentTokens.LavenderStrong,
                        modifier = Modifier.size(30.dp),
                    )
                    Column {
                        Text(
                            text = "QR Anchor\nDirectory",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            lineHeight = 20.sp,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Inspect & snap zero-drift markers",
                            fontSize = 11.sp,
                            color = FluentTokens.TextSecondaryDark,
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(83.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(FluentTokens.CharcoalSolid)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.AutoMirrored.Rounded.DirectionsWalk, null, tint = FluentTokens.LavenderStrong, modifier = Modifier.size(16.dp))
                            Text("Step Length", fontSize = 12.sp, color = FluentTokens.TextSecondaryDark)
                        }
                        Text("${"%.2f".format(pose.stepLengthM)} m", fontSize = 19.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(83.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(FluentTokens.CharcoalSolid)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Rounded.Explore, null, tint = FluentTokens.LavenderStrong, modifier = Modifier.size(16.dp))
                            Text("Floor Baro", fontSize = 12.sp, color = FluentTokens.TextSecondaryDark)
                        }
                        Text("${pose.floorCode} ${"%+.1f".format(pose.zM)}m • ±${"%.1f".format(pose.accuracyM)}m", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }

            Spacer(modifier = Modifier.height(84.dp))
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .clip(CircleShape)
                .background(FluentTokens.CharcoalSolid)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CapsuleNavItem(Icons.Rounded.Map, "Map", false, onClick = onOpenMap2D)
            CapsuleNavItem(Icons.Rounded.Navigation, "AR Nav", false, onClick = onOpenArNav)
            CapsuleNavItem(Icons.Rounded.Anchor, "Anchors", false, onClick = onOpenAnchors)
            CapsuleNavItem(Icons.Rounded.Tune, "Calibrate", true, onClick = {})
        }
    }
}

@Composable
private fun StatusCol(label: String, value: String) {
    Column {
        Text(label, fontSize = 10.sp, color = FluentTokens.TextSecondaryDark)
        Text(value, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
    }
}

@Composable
private fun CapsuleNavItem(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (active) FluentTokens.BrandPurpleVibrant else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (active) Color.White else FluentTokens.TextSecondaryDark,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            color = if (active) Color.White else FluentTokens.TextSecondaryDark,
        )
    }
}
