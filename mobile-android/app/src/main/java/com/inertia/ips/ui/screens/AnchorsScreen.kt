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
import androidx.compose.material.icons.rounded.Anchor
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wifi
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
import com.inertia.ips.data.BuildingBundle
import com.inertia.ips.data.PoseEstimate
import com.inertia.ips.data.SpatialAnchor
import com.inertia.ips.ui.theme.FluentTokens

@Composable
fun AnchorsScreen(
    bundle: BuildingBundle?,
    pose: PoseEstimate,
    wsConnected: Boolean,
    onRelockAnchor: (SpatialAnchor) -> Unit,
    onOpenMap2D: () -> Unit,
    onOpenArNav: () -> Unit,
    onOpenCalibrate: () -> Unit,
) {
    val floorsById = bundle?.floors?.associateBy { it.id }.orEmpty()
    val anchors = bundle?.anchors.orEmpty()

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
                Column {
                    Text(
                        text = "Spatial Anchors & Wi-Fi",
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        color = FluentTokens.TextPrimaryLight,
                    )
                    Text(
                        text = "${anchors.size} synced markers • Floor ${pose.floorCode}",
                        fontSize = 11.sp,
                        color = FluentTokens.BrandPurple,
                        fontWeight = FontWeight.Medium,
                    )
                }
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
            }

            if (anchors.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.White)
                        .border(1.dp, FluentTokens.HairlineBorder, RoundedCornerShape(20.dp))
                        .padding(20.dp),
                ) {
                    Text(
                        text = "No spatial anchors synced yet.",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = FluentTokens.TextPrimaryLight,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Connect to the Inertia IPS backend to download QR fiducials and Wi-Fi BSSID fingerprints.",
                        fontSize = 12.sp,
                        color = FluentTokens.TextSecondaryLight,
                    )
                }
            } else {
                anchors.forEach { anchor ->
                    val floorCode = floorsById[anchor.floorId]?.levelCode ?: pose.floorCode
                    val observedRssi = pose.wifiRssi[anchor.bssid]
                    val isQr = anchor.anchorType == "qr"

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(FluentTokens.CharcoalSolid)
                            .clickable(enabled = isQr) { onRelockAnchor(anchor) }
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(FluentTokens.RecessedTile),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (isQr) Icons.Rounded.QrCode2 else Icons.Rounded.Wifi,
                                    contentDescription = anchor.anchorType,
                                    tint = FluentTokens.LavenderStrong,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Column {
                                Text(
                                    text = "${anchor.code} • $floorCode",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                )
                                Text(
                                    text = anchor.label,
                                    fontSize = 11.sp,
                                    color = FluentTokens.TextSecondaryDark,
                                )
                                Text(
                                    text = if (isQr) {
                                        "(${"%.1f".format(anchor.xM)}m, ${"%.1f".format(anchor.yM)}m) • Yaw ${anchor.headingDeg.toInt()}°"
                                    } else {
                                        "${anchor.bssid} • Tx ${anchor.txPowerDbm.toInt()} dBm" +
                                            if (observedRssi != null) " • Live $observedRssi dBm" else ""
                                    },
                                    fontSize = 10.sp,
                                    color = FluentTokens.LavenderStrong,
                                )
                            }
                        }

                        if (isQr) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(FluentTokens.BrandPurpleVibrant)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = "Relock",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(84.dp))
        }

        // Bottom Floating Dark Capsule Navigation Bar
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
            AnchorCapsuleTab(Icons.Rounded.Map, "Map", false, onOpenMap2D)
            AnchorCapsuleTab(Icons.Rounded.Navigation, "AR Nav", false, onOpenArNav)
            AnchorCapsuleTab(Icons.Rounded.Anchor, "Anchors", true, {})
            AnchorCapsuleTab(Icons.Rounded.Tune, "Calibrate", false, onOpenCalibrate)
        }
    }
}

@Composable
private fun AnchorCapsuleTab(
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
