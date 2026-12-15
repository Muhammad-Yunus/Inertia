package com.inertia.ips.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object FluentTokens {
    val BrandPurple = Color(0xFF6B2D9E)
    val BrandPurpleVibrant = Color(0xFF7719AA)
    val LavenderSoft = Color(0xFFECE9FA)
    val LavenderStrong = Color(0xFFD9D2F3)
    val WarmOffWhite = Color(0xFFF3F1FC)
    val CardWhite = Color(0xFFFFFFFF)
    val CharcoalAcrylic = Color(0xEB2B282E)
    val CharcoalSolid = Color(0xFF2B282E)
    val RecessedTile = Color(0xFF39363D)
    val HairlineBorder = Color(0xFFE6E1F6)
    val TextPrimaryDark = Color(0xFFFFFFFF)
    val TextSecondaryDark = Color(0xFFC5C2CC)
    val TextPrimaryLight = Color(0xFF242424)
    val TextSecondaryLight = Color(0xFF616161)
    val GreenStatus = Color(0xFF4ADE80)
    val GreenBadgeBg = Color(0xFF1F4B2C)
}

private val InertiaLightColors = lightColorScheme(
    primary = FluentTokens.BrandPurple,
    onPrimary = Color.White,
    secondary = FluentTokens.LavenderSoft,
    onSecondary = FluentTokens.BrandPurple,
    background = FluentTokens.WarmOffWhite,
    surface = FluentTokens.CardWhite,
    onBackground = FluentTokens.TextPrimaryLight,
    onSurface = FluentTokens.TextPrimaryLight,
)

@Composable
fun InertiaFluentTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = InertiaLightColors,
        content = content,
    )
}
