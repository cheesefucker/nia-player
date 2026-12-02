package ru.ponos.music.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp

val Base = Color(0xFF11111B)
val Surface = Color(0xFF181825)
val SurfaceOverlay = Color(0xFF1E1E2E)
val TextPrimary = Color(0xFFCDD6F4)
val TextSecondary = Color(0xFFA6ADC8)
val Mauve = Color(0xFFCBA6F7)
val Blue = Color(0xFF89B4FA)
val Green = Color(0xFFA6E3A1)
val Peach = Color(0xFFFAB387)
val Red = Color(0xFFF38BA8)
val Yellow = Color(0xFFF9E2AF)
val Teal = Color(0xFF94E2D5)

private val DarkColors = darkColorScheme(
    primary = Mauve,
    onPrimary = Color(0xFF1E1E2E),
    primaryContainer = Color(0xFF3B3352),
    onPrimaryContainer = Color(0xFFEAEAF3),
    secondary = Blue,
    onSecondary = Color(0xFF1E1E2E),
    tertiary = Green,
    onTertiary = Color(0xFF1E1E2E),
    background = Base,
    onBackground = TextPrimary,
    surface = Surface,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceOverlay,
    onSurfaceVariant = TextSecondary,
    outline = Color(0xFF45475A),
    error = Red,
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF8839EF),
    background = Color(0xFFFFFDF7),
    surface = Color(0xFFFFFDF7),
)

@Composable
fun PonosTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        typography = PonosTypography,
        content = content,
    )
}

val PonosTypography = androidx.compose.material3.Typography(
    displaySmall = TextStyle(fontFamily = null, fontSize = 32.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Black),
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp),
    bodyMedium = TextStyle(fontSize = 14.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 12.sp, letterSpacing = 0.5.sp),
)
