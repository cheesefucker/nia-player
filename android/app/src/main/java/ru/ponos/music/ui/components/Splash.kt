package ru.ponos.music.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import ru.ponos.music.R
import ru.ponos.music.ui.theme.DisplayFont

private const val SPLASH_HOLD_MS = 450L
private const val SPLASH_FADE_MS = 300
private const val SPLASH_ZOOM = 0.06f
private val SPLASH_BACKGROUND = Color(0xFF1E1E2E)
private val SPLASH_TITLE = Color(0xFFCDD6F4)

@Composable
fun SplashOverlay() {
    var visible by rememberSaveable { mutableStateOf(true) }
    if (!visible) {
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
        Image(
            painter = painterResource(R.drawable.splash_art),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alignment = Alignment.BottomCenter,
            modifier = Modifier.fillMaxSize(),
        )
        Text(
            text = "ponos",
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
