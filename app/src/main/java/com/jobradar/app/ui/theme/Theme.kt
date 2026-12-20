package com.jobradar.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Extra semantic colors that Material 3 has no slot for. They are derived from
 * the finalized GitHub palettes, so no screen needs its own hex values.
 */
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

val LocalRadarColors = staticCompositionLocalOf { extrasFor(ApplyAllLightPalette) }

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

@Composable
fun JobRadarTheme(
    darkTheme: Boolean,
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) ApplyAllDarkPalette else ApplyAllLightPalette
    val scheme = if (darkTheme) {
        darkColorScheme(
            primary = palette.accentPill,
            onPrimary = palette.onAccentPill,
            primaryContainer = palette.chipSelectedBg,
            onPrimaryContainer = palette.chipSelectedText,
            secondary = palette.accentPill,
            onSecondary = palette.onAccentPill,
            secondaryContainer = palette.chipSelectedBg,
            onSecondaryContainer = palette.chipSelectedText,
            background = palette.background,
            onBackground = palette.primaryText,
            surface = palette.surfaceCard,
            onSurface = palette.primaryText,
            surfaceVariant = palette.surfaceInput,
            onSurfaceVariant = palette.secondaryText,
            outline = palette.border,
            outlineVariant = palette.border,
            error = extrasFor(palette).danger,
            onError = palette.onAccentPill,
        )
    } else {
        lightColorScheme(
            primary = palette.accentPill,
            onPrimary = palette.onAccentPill,
            primaryContainer = palette.chipSelectedBg,
            onPrimaryContainer = palette.chipSelectedText,
            secondary = palette.accentPill,
            onSecondary = palette.onAccentPill,
            secondaryContainer = palette.chipSelectedBg,
            onSecondaryContainer = palette.chipSelectedText,
            background = palette.background,
            onBackground = palette.primaryText,
            surface = palette.surfaceCard,
            onSurface = palette.primaryText,
            surfaceVariant = palette.surfaceInput,
            onSurfaceVariant = palette.secondaryText,
            outline = palette.border,
            outlineVariant = palette.border,
            error = extrasFor(palette).danger,
            onError = palette.onAccentPill,
        )
    }
    CompositionLocalProvider(
        LocalRadarColors provides extrasFor(palette),
        LocalApplyAllPalette provides palette,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = radarTypography(fontScale),
            content = content,
        )
    }
}
