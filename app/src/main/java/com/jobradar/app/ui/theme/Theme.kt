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

val MatteInk = Color(0xFF141416)
val SignalLime = Color(0xFFA3E635)
val AlabasterCanvas = Color(0xFFF5F5F7)
val PureWhite = Color(0xFFFFFFFF)
val SoftStone = Color(0xFFEBEBEF)
val LightBorder = Color(0xFFE2E2E7)
val MutedSlate = Color(0xFF6B6B73)
val DeepMoss = Color(0xFF3F6212)
val LimeWash = Color(0xFFECFCCB)
val LimeInk = Color(0xFF141416)
val WarningAmber = Color(0xFFB45309)
val WarningBgLight = Color(0xFFFEF3C7)
val DangerRed = Color(0xFFB91C1C)
val CrispChalk = Color(0xFFF5F5F7)
val OledBlack = Color(0xFF000000)
val MatteCarbon = Color(0xFF111113)
val Graphite = Color(0xFF1C1C20)
val DarkBorder = Color(0xFF26262B)
val CoolAsh = Color(0xFF8E8E98)
val WarningAmberDark = Color(0xFFFBBF24)
val WarningBgDark = Color(0xFF29200B)
val MossGreen = DeepMoss

data class RadarExtraColors(
    val muted: Color,
    val limeWash: Color,
    val warning: Color,
    val danger: Color,
    val success: Color,
    val warningBg: Color,
)

val LocalRadarColors = staticCompositionLocalOf {
    RadarExtraColors(MutedSlate, LimeWash, WarningAmber, DangerRed, DeepMoss, WarningBgLight)
}

val MonoTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Medium,
    fontFeatureSettings = "tnum",
)

private val LightScheme = lightColorScheme(
    primary = MatteInk,
    onPrimary = Color.White,
    primaryContainer = SignalLime,
    onPrimaryContainer = LimeInk,
    secondary = MatteInk,
    onSecondary = Color.White,
    secondaryContainer = LimeWash,
    onSecondaryContainer = LimeInk,
    tertiary = SignalLime,
    onTertiary = LimeInk,
    background = AlabasterCanvas,
    onBackground = MatteInk,
    surface = PureWhite,
    onSurface = MatteInk,
    surfaceVariant = SoftStone,
    onSurfaceVariant = MutedSlate,
    outline = LightBorder,
    outlineVariant = LightBorder,
    error = DangerRed,
    onError = Color.White,
)

private val DarkScheme = darkColorScheme(
    primary = CrispChalk,
    onPrimary = OledBlack,
    primaryContainer = LimeInk,
    onPrimaryContainer = SignalLime,
    secondary = CrispChalk,
    onSecondary = OledBlack,
    secondaryContainer = Color(0xFF26340C),
    onSecondaryContainer = SignalLime,
    tertiary = SignalLime,
    onTertiary = LimeInk,
    background = OledBlack,
    onBackground = CrispChalk,
    surface = MatteCarbon,
    onSurface = CrispChalk,
    surfaceVariant = Graphite,
    onSurfaceVariant = CoolAsh,
    outline = DarkBorder,
    outlineVariant = DarkBorder,
    error = Color(0xFFF87171),
    onError = OledBlack,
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
    val extras = if (darkTheme) {
        RadarExtraColors(CoolAsh, Color(0xFF26340C), WarningAmberDark, Color(0xFFF87171), SignalLime, WarningBgDark)
    } else {
        RadarExtraColors(MutedSlate, LimeWash, WarningAmber, DangerRed, DeepMoss, WarningBgLight)
    }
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
            error = Color(0xFFF87171),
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
            error = DangerRed,
            onError = Color.White,
        )
    }
    CompositionLocalProvider(
        LocalRadarColors provides extras,
        LocalApplyAllPalette provides palette,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = radarTypography(fontScale),
            content = content,
        )
    }
}
