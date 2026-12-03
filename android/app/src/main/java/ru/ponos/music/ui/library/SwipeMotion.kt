package ru.ponos.music.ui.library

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.abs

private const val BASE_LAG = 0.06f
private const val DEPTH_LAG = 0.3f
private const val FADE = 0.35f

val LocalPageOffset = compositionLocalOf<() -> Float> { { 0f } }

private class PlacedY {
    var y = 0f
}

fun Modifier.swipeMotion(): Modifier = composed {
    val offset = LocalPageOffset.current
    val placed = remember { PlacedY() }
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val screenHeight = configuration.screenHeightDp * density.density
    this
        .onPlaced { placed.y = it.positionInRoot().y }
        .graphicsLayer {
            val raw = offset()
            if (raw == 0f) {
                translationX = 0f
                alpha = 1f
                return@graphicsLayer
            }
            val depth = (placed.y / screenHeight).coerceIn(0f, 1f)
            val lag = BASE_LAG + DEPTH_LAG * depth
            translationX = raw * size.width * lag
            alpha = 1f - FADE * depth * abs(raw).coerceAtMost(1f)
        }
}
