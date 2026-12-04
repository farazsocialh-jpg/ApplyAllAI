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

// Spec design system: Matte Ink #141416 + Signal Lime #A3E635.
val MatteInk = Color(0xFF141416)
val SignalLime = Color(0xFFA3E635)
val SwissPaper = Color(0xFFF5F5F7)
val CrispChalk = Color(0xFFF5F5F7)
val SwissSurface = Color(0xFFFFFFFF)
val SwissOutline = Color(0xFFD9D9D2)
val SwissMuted = Color(0xFF6E6E73)
val OledBlack = Color(0xFF000000)
val OledSurface = Color(0xFF111113)
val OledOutline = Color(0xFF2C2C30)
val OledMuted = Color(0xFF9A9AA0)
val LimeWash = Color(0xFFEAF8C8)
val LimeInk = Color(0xFF1B2B05)
val WarningAmber = Color(0xFFB45309)
val DangerRed = Color(0xFFB91C1C)
val MossGreen = Color(0xFF4D7C0F)

data class RadarExtraColors(
    val muted: Color,
    val limeWash: Color,
    val warning: Color,
    val danger: Color,
    val success: Color,
)

val LocalRadarColors = staticCompositionLocalOf {
    RadarExtraColors(SwissMuted, LimeWash, WarningAmber, DangerRed, MossGreen)
}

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
    background = SwissPaper,
    onBackground = MatteInk,
    surface = SwissSurface,
    onSurface = MatteInk,
    surfaceVariant = Color(0xFFEFEFEA),
    onSurfaceVariant = SwissMuted,
    outline = SwissOutline,
    outlineVariant = Color(0xFFE8E8E2),
    error = DangerRed,
    onError = Color.White,
)

private val DarkScheme = darkColorScheme(
    primary = CrispChalk,
    onPrimary = LimeInk,
    primaryContainer = LimeInk,
    onPrimaryContainer = SignalLime,
    secondary = Color(0xFFE8E8E4),
    onSecondary = MatteInk,
    secondaryContainer = Color(0xFF26340C),
    onSecondaryContainer = SignalLime,
    tertiary = SignalLime,
    onTertiary = LimeInk,
    background = OledBlack,
    onBackground = Color(0xFFF2F2EF),
    surface = OledSurface,
    onSurface = Color(0xFFF2F2EF),
    surfaceVariant = Color(0xFF1F1F22),
    onSurfaceVariant = OledMuted,
    outline = OledOutline,
    outlineVariant = Color(0xFF242428),
    error = Color(0xFFF87171),
    onError = MatteInk,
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
        RadarExtraColors(OledMuted, Color(0xFF26340C), Color(0xFFFBBF24), Color(0xFFF87171), SignalLime)
    } else {
        RadarExtraColors(SwissMuted, LimeWash, WarningAmber, DangerRed, MossGreen)
    }
    CompositionLocalProvider(LocalRadarColors provides extras) {
        MaterialTheme(
            colorScheme = if (darkTheme) DarkScheme else LightScheme,
            typography = radarTypography(fontScale),
            content = content,
        )
    }
}
