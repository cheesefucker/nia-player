package ru.ponos.music.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

object AppTheme {
    private const val TRANSITION_MS = 700L

    private val _palette = androidx.compose.runtime.mutableStateOf(NeutralPalette)
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main + kotlinx.coroutines.SupervisorJob())
    private var target: Palette = NeutralPalette
    private var transition: kotlinx.coroutines.Job? = null

    val palette: androidx.compose.runtime.State<Palette> get() = _palette

    var current: Palette
        get() = _palette.value
        set(value) {
            animateTo(value)
        }

    private fun animateTo(next: Palette) {
        if (next == target) {
            return
        }
        target = next
        transition?.cancel()
        transition = scope.launch {
            val from = _palette.value
            val start = android.os.SystemClock.uptimeMillis()
            while (true) {
                val t = ((android.os.SystemClock.uptimeMillis() - start).toFloat() / TRANSITION_MS).coerceIn(0f, 1f)
                val eased = 1f - (1f - t) * (1f - t)
                _palette.value = lerpPalette(from, next, eased)
                if (t >= 1f) {
                    break
                }
                kotlinx.coroutines.delay(16L)
            }
        }
    }

    fun comp(c: Int): Color = Color(c)

    fun colorMixture(a: Color, b: Color, fraction: Float): Color {
        val f = fraction.coerceIn(0f, 1f)
        return Color(
            a.red * (1f - f) + b.red * f,
            a.green * (1f - f) + b.green * f,
            a.blue * (1f - f) + b.blue * f,
            a.alpha,
        )
    }
}

private val AccentComp: Color
    get() = AppTheme.comp(AppTheme.current.accent)
private val MantleComp: Color
    get() = AppTheme.comp(AppTheme.current.mantle)

val Base: Color
    get() = AppTheme.comp(AppTheme.current.base)
val Crust: Color
    get() = AppTheme.comp(AppTheme.current.crust)
val Mantle: Color
    get() = MantleComp
val Surface: Color
    get() = AppTheme.comp(AppTheme.current.surface0)
val Surface1: Color
    get() = AppTheme.comp(AppTheme.current.surface1)
val Surface2: Color
    get() = AppTheme.comp(AppTheme.current.surface2)
val Elevated: Color
    get() = AppTheme.colorMixture(Surface, Base, 0.45f)
val Border: Color
    get() = Surface
val Overlay0: Color
    get() = AppTheme.comp(AppTheme.current.overlay0)
val Overlay1: Color
    get() = AppTheme.comp(AppTheme.current.overlay1)
val Overlay2: Color
    get() = AppTheme.comp(AppTheme.current.overlay2)
val TextPrimary: Color
    get() = AppTheme.comp(AppTheme.current.text)
val TextSecondary: Color
    get() = AppTheme.comp(AppTheme.current.subtext1)
val TextFaint: Color
    get() = AppTheme.comp(AppTheme.current.subtext0)
val Accent: Color
    get() = AccentComp
val OnAccent: Color
    get() = AppTheme.comp(AppTheme.current.onAccent)
val Danger: Color
    get() = if (AppTheme.current.hue < 0.001f) Color(0xFFF38BA8) else AppTheme.colorMixture(Accent, Base, 0.2f)
val AccentSoft: Color
    get() = Color(AccentComp.red, AccentComp.green, AccentComp.blue, 0.16f)
val AccentLine: Color
    get() = Color(AccentComp.red, AccentComp.green, AccentComp.blue, 0.45f)
val Glass: Color
    get() = Color(
        MantleComp.red * 0.9f,
        MantleComp.green * 0.9f,
        MantleComp.blue * 0.9f,
        0.9f,
    )

val Radius: Dp = 12.dp
val PlayerPillHeight: Dp = 64.dp
val MobileNavHeight: Dp = 60.dp
val RadiusSmall: Dp = 8.dp
val RadiusLarge: Dp = 18.dp
val RadiusFull: Dp = 999.dp

val CoverShape: RoundedCornerShape
    get() = RoundedCornerShape(Radius)
val CardShape: RoundedCornerShape
    get() = RoundedCornerShape(Radius)

val PonosColorScheme: ColorScheme
    @Composable get() {
        val palette = AppTheme.palette.value
        return darkColorScheme(
            primary = AppTheme.comp(palette.accent),
            onPrimary = AppTheme.comp(palette.onAccent),
            primaryContainer = AppTheme.colorMixture(AppTheme.comp(palette.accent), AppTheme.comp(palette.surface1), 0.35f),
            onPrimaryContainer = AppTheme.comp(palette.text),
            secondary = AppTheme.comp(palette.subtext1),
            onSecondary = Crust,
            tertiary = AppTheme.comp(palette.surface2),
            onTertiary = Crust,
            background = AppTheme.comp(palette.base),
            onBackground = AppTheme.comp(palette.text),
            surface = AppTheme.comp(palette.surface0),
            onSurface = AppTheme.comp(palette.text),
            surfaceVariant = AppTheme.comp(palette.surface1),
            onSurfaceVariant = AppTheme.comp(palette.subtext1),
            outline = AppTheme.comp(palette.overlay1),
            error = Danger,
            onError = Crust,
        )
    }

@Composable
fun PonosTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PonosColorScheme,
        typography = PonosTypography,
        content = content,
    )
}

val PonosTypography = Typography(
    displaySmall = TextStyle(fontFamily = DisplayFont, fontSize = 32.sp, fontWeight = FontWeight.Black),
    headlineMedium = TextStyle(fontFamily = DisplayFont, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold),
    titleLarge = TextStyle(fontFamily = DisplayFont, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold),
    titleMedium = TextStyle(fontFamily = MonoFont, fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontFamily = MonoFont, fontSize = 15.sp),
    bodyMedium = TextStyle(fontFamily = MonoFont, fontSize = 16.sp),
    bodySmall = TextStyle(fontFamily = MonoFont, fontSize = 13.sp),
    labelLarge = TextStyle(fontFamily = MonoFont, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontFamily = MonoFont, fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontFamily = MonoFont, fontSize = 12.sp, letterSpacing = 0.5.sp),
)
