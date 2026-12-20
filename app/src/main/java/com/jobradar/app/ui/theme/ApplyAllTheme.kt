package com.jobradar.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Immutable
data class ApplyAllPalette(
    val isDark: Boolean,
    val background: Color,
    val surfaceCard: Color,
    val surfaceInput: Color,
    val surfaceTrack: Color,
    val border: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val accentPill: Color,
    val onAccentPill: Color,
    val navActive: Color,
    val chipUnselectedBg: Color,
    val chipUnselectedBorder: Color,
    val chipUnselectedText: Color,
    val chipSelectedBg: Color,
    val chipSelectedBorder: Color,
    val chipSelectedText: Color,
    val matchBadgeBg: Color,
    val matchBadgeBorder: Color,
    val matchBadgeText: Color,
)

/** Extra semantic colors that Material 3 has no slot for. */
data class RadarExtraColors(
    val muted: Color,
    val warning: Color,
    val danger: Color,
    val success: Color,
    val warningBg: Color,
)

private fun extrasFor(palette: ApplyAllPalette): RadarExtraColors = if (palette.isDark) {
    RadarExtraColors(
        muted = palette.secondaryText,
        warning = Color(0xFFD29922),
        danger = Color(0xFFF85149),
        success = Color(0xFF3FB950),
        warningBg = Color(0xFF2E2510),
    )
} else {
    RadarExtraColors(
        muted = palette.secondaryText,
        warning = Color(0xFF9A6700),
        danger = Color(0xFFCF222E),
        success = Color(0xFF1A7F37),
        warningBg = Color(0xFFFFF8C5),
    )
}

val MonoTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Medium,
    fontFeatureSettings = "tnum",
)

private fun radarTypography(scale: Float): Typography {
    fun size(value: Int) = (value * scale).sp
    return Typography(
        displayLarge = TextStyle(
            fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
            fontSize = size(46), lineHeight = size(50), letterSpacing = (-1.6).sp,
        ),
        displayMedium = TextStyle(
            fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
            fontSize = size(36), lineHeight = size(40), letterSpacing = (-1.2).sp,
        ),
        headlineLarge = TextStyle(
            fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold,
            fontSize = size(28), lineHeight = size(32), letterSpacing = (-0.8).sp,
        ),
        headlineSmall = TextStyle(
            fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
            fontSize = size(20), lineHeight = size(26), letterSpacing = (-0.3).sp,
        ),
        titleLarge = TextStyle(
            fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
            fontSize = size(18), lineHeight = size(24), letterSpacing = (-0.2).sp,
        ),
        titleMedium = TextStyle(
            fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
            fontSize = size(15), lineHeight = size(21),
        ),
        bodyLarge = TextStyle(
            fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
            fontSize = size(17), lineHeight = size(25),
        ),
        bodyMedium = TextStyle(
            fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
            fontSize = size(15), lineHeight = size(22),
        ),
        bodySmall = TextStyle(
            fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal,
            fontSize = size(13), lineHeight = size(19),
        ),
        labelLarge = TextStyle(
            fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold,
            fontSize = size(14), lineHeight = size(18), letterSpacing = 0.2.sp,
        ),
        labelSmall = TextStyle(
            fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium,
            fontSize = size(11), lineHeight = size(15), letterSpacing = 0.4.sp,
        ),
    )
}

// GitHub Dimmed + Sky Blue (Dark Mode — Neutral Slate + Sky Border Chips)
val ApplyAllDarkPalette = ApplyAllPalette(
    isDark = true,
    background = Color(0xFF0D1117),
    surfaceCard = Color(0xFF1C2128),
    surfaceInput = Color(0xFF161B22),
    surfaceTrack = Color(0xFF1C2128),
    border = Color(0xFF3B434E),
    primaryText = Color(0xFFFFFFFF),
    secondaryText = Color(0xFFD1D9E0),
    accentPill = Color(0xFF58A6FF),
    onAccentPill = Color(0xFF0D1117),
    navActive = Color(0xFF58A6FF),
    chipUnselectedBg = Color(0xFF161B22),
    chipUnselectedBorder = Color(0xFF3B434E),
    chipUnselectedText = Color(0xFFD1D9E0),
    chipSelectedBg = Color(0xFF262C36),
    chipSelectedBorder = Color(0xFF58A6FF),
    chipSelectedText = Color(0xFFFFFFFF),
    matchBadgeBg = Color(0xFF238636),
    matchBadgeBorder = Color(0xFF238636),
    matchBadgeText = Color(0xFFFFFFFF),
)

// GitHub Light + Blue (Light Mode — Soft Mint Tint Match Badges)
val ApplyAllLightPalette = ApplyAllPalette(
    isDark = false,
    background = Color(0xFFF6F8FA),
    surfaceCard = Color(0xFFFFFFFF),
    surfaceInput = Color(0xFFFFFFFF),
    surfaceTrack = Color(0xFFEAECEF),
    border = Color(0xFFD0D7DE),
    primaryText = Color(0xFF1F2328),
    secondaryText = Color(0xFF57606A),
    accentPill = Color(0xFF0969DA),
    onAccentPill = Color(0xFFFFFFFF),
    navActive = Color(0xFF0969DA),
    chipUnselectedBg = Color(0xFFFFFFFF),
    chipUnselectedBorder = Color(0xFFD0D7DE),
    chipUnselectedText = Color(0xFF1F2328),
    chipSelectedBg = Color(0xFFEDF2F7),
    chipSelectedBorder = Color(0xFF0969DA),
    chipSelectedText = Color(0xFF1F2328),
    matchBadgeBg = Color(0xFFDAFBE1),
    matchBadgeBorder = Color(0xFFACEEBB),
    matchBadgeText = Color(0xFF116329),
)

val LocalApplyAllPalette = staticCompositionLocalOf { ApplyAllDarkPalette }

object ApplyAllTheme {
    val palette: ApplyAllPalette
        @Composable get() = LocalApplyAllPalette.current

    val extras: RadarExtraColors
        @Composable get() = extrasFor(LocalApplyAllPalette.current)
}

private val MaterialDarkScheme = darkColorScheme(
    primary = ApplyAllDarkPalette.accentPill,
    onPrimary = ApplyAllDarkPalette.onAccentPill,
    background = ApplyAllDarkPalette.background,
    onBackground = ApplyAllDarkPalette.primaryText,
    surface = ApplyAllDarkPalette.surfaceCard,
    onSurface = ApplyAllDarkPalette.primaryText,
    surfaceVariant = ApplyAllDarkPalette.surfaceInput,
    onSurfaceVariant = ApplyAllDarkPalette.secondaryText,
    outline = ApplyAllDarkPalette.border,
)

private val MaterialLightScheme = lightColorScheme(
    primary = ApplyAllLightPalette.accentPill,
    onPrimary = ApplyAllLightPalette.onAccentPill,
    background = ApplyAllLightPalette.background,
    onBackground = ApplyAllLightPalette.primaryText,
    surface = ApplyAllLightPalette.surfaceCard,
    onSurface = ApplyAllLightPalette.primaryText,
    surfaceVariant = ApplyAllLightPalette.surfaceInput,
    onSurfaceVariant = ApplyAllLightPalette.secondaryText,
    outline = ApplyAllLightPalette.border,
)

@Composable
fun ApplyAllAppTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) ApplyAllDarkPalette else ApplyAllLightPalette
    val colorScheme = if (darkTheme) MaterialDarkScheme else MaterialLightScheme

    CompositionLocalProvider(LocalApplyAllPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = radarTypography(fontScale),
            content = content,
        )
    }
}