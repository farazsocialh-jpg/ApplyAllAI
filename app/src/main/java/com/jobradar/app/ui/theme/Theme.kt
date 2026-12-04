package com.jobradar.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// ---- Locked design tokens (spec 0.x) ----
val MatteInk = Color(0xFF121212)
val SignalLime = Color(0xFFB8E14F)
val CrispChalk = Color(0xFFF5F5F0)
val WarmBone = Color(0xFFF2EDE3)
val MossGreen = Color(0xFF3F5F3F)
val DangerRed = Color(0xFFB00020)
val WarningAmber = Color(0xFFB26A00)
val SuccessGreen = Color(0xFF2E7D32)

val LightColors = lightColorScheme(
    primary = MatteInk,
    onPrimary = CrispChalk,
    secondary = SignalLime,
    onSecondary = MatteInk,
    tertiary = MossGreen,
    background = WarmBone,
    onBackground = MatteInk,
    surface = CrispChalk,
    onSurface = MatteInk,
    error = DangerRed,
)

val DarkColors = darkColorScheme(
    primary = CrispChalk,
    onPrimary = MatteInk,
    secondary = SignalLime,
    onSecondary = MatteInk,
    tertiary = MossGreen,
    background = MatteInk,
    onBackground = CrispChalk,
    surface = Color(0xFF1E1E1E),
    onSurface = CrispChalk,
    error = DangerRed,
)

@Composable
fun JobRadarTheme(
    darkTheme: Boolean,
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkColors else LightColors
    MaterialTheme(
        colorScheme = colors,
        typography = MaterialTheme.typography,
        content = content,
    )
}

val MonoTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Medium,
    fontSize = 12.sp,
)

object LocalRadarColors {
    val current: RadarExtraColors
        @Composable get() = RadarExtraColors(
            muted = MaterialTheme.colorScheme.onSurfaceVariant,
            warning = WarningAmber,
            danger = DangerRed,
            success = SuccessGreen,
            warningBg = WarningAmber.copy(alpha = 0.12f),
        )
}

data class RadarExtraColors(
    val muted: Color,
    val warning: Color,
    val danger: Color,
    val success: Color,
    val warningBg: Color,
)
