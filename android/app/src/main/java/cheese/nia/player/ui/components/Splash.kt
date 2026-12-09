package cheese.nia.player.ui.components

import android.app.Activity
import android.graphics.drawable.ColorDrawable

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.random.Random
import cheese.nia.player.R
import cheese.nia.player.ui.theme.DisplayFont

private const val SPLASH_HOLD_MS = 450L
private const val SPLASH_FADE_MS = 300
private const val SPLASH_ZOOM = 0.06f
private val SPLASH_BACKGROUND = Color(0xFF1E1E2E)
private val SPLASH_TITLE = Color(0xFFCDD6F4)
private val WINDOW_BACKGROUND = 0xFF0F1015.toInt()
private val SPLASH_LINE_TINTS = listOf(Color(0xFFCDD6F4), Color(0xFFB4BEFE), Color(0xFFCBA6F7), Color(0xFF89B4FA))
private const val SPLASH_LINES_MIN = 14
private const val SPLASH_LINES_MAX = 22
private const val SPLASH_LINE_ALPHA_MIN = 0.035f
private const val SPLASH_LINE_ALPHA_MAX = 0.09f
private const val SPLASH_LINE_WIDTH_MIN_DP = 0.8f
private const val SPLASH_LINE_WIDTH_MAX_DP = 2.2f

private class SplashLine(val points: List<Float>, val width: Float, val alpha: Float, val tint: Color)

private fun splashLines(seed: Long): List<SplashLine> {
    val random = Random(seed)
    val tilt = random.nextFloat() * 0.6f - 0.3f
    return List(random.nextInt(SPLASH_LINES_MIN, SPLASH_LINES_MAX + 1)) {
        val y = random.nextFloat() * 1.3f - 0.15f
        val sway = 0.08f + random.nextFloat() * 0.22f
        val points = listOf(
            -0.1f, y,
            0.25f + random.nextFloat() * 0.15f, y + tilt * 0.3f + (random.nextFloat() - 0.5f) * sway * 2f,
            0.6f + random.nextFloat() * 0.15f, y + tilt * 0.7f + (random.nextFloat() - 0.5f) * sway * 2f,
            1.1f, y + tilt + (random.nextFloat() - 0.5f) * sway,
        )
        SplashLine(
            points = points,
            width = SPLASH_LINE_WIDTH_MIN_DP + random.nextFloat() * (SPLASH_LINE_WIDTH_MAX_DP - SPLASH_LINE_WIDTH_MIN_DP),
            alpha = SPLASH_LINE_ALPHA_MIN + random.nextFloat() * (SPLASH_LINE_ALPHA_MAX - SPLASH_LINE_ALPHA_MIN),
            tint = SPLASH_LINE_TINTS[random.nextInt(SPLASH_LINE_TINTS.size)],
        )
    }
}

@Composable
private fun SplashPattern(modifier: Modifier = Modifier) {
    val seed = rememberSaveable { Random.nextLong() }
    val lines = remember(seed) { splashLines(seed) }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        lines.forEach { line ->
            val p = line.points
            val path = Path().apply {
                moveTo(p[0] * w, p[1] * h)
                cubicTo(p[2] * w, p[3] * h, p[4] * w, p[5] * h, p[6] * w, p[7] * h)
            }
            drawPath(path, line.tint.copy(alpha = line.alpha), style = Stroke(width = line.width * density, cap = StrokeCap.Round))
        }
    }
}

@Composable
fun SplashOverlay() {
    var visible by rememberSaveable { mutableStateOf(true) }
    val window = (LocalContext.current as? Activity)?.window
    if (!visible) {
        LaunchedEffect(window) {
            window?.setBackgroundDrawable(ColorDrawable(WINDOW_BACKGROUND))
        }
        return
    }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(SPLASH_HOLD_MS)
        progress.animateTo(1f, tween(SPLASH_FADE_MS))
        visible = false
    }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = 1f - progress.value
                val scale = 1f + SPLASH_ZOOM * progress.value
                scaleX = scale
                scaleY = scale
            }
            .background(SPLASH_BACKGROUND)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                }
            },
    ) {
        SplashPattern(Modifier.fillMaxSize())
        Image(
            painter = painterResource(R.drawable.splash_art),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alignment = Alignment.BottomCenter,
            modifier = Modifier.fillMaxSize(),
        )
        Text(
            text = "nia",
            color = SPLASH_TITLE,
            fontSize = 64.sp,
            fontWeight = FontWeight.Black,
            fontFamily = DisplayFont,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 72.dp),
        )
    }
}
