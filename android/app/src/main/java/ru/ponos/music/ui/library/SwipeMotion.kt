package ru.ponos.music.ui.library

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.flow.collectLatest

private const val MAX_ANGLE = 28f
private const val TOP_STIFFNESS = 320f
private const val BOTTOM_STIFFNESS = 110f
private const val DAMPING = 0.38f
private const val CAMERA_DISTANCE = 14f

val LocalPageOffset = compositionLocalOf<() -> Float> { { 0f } }

private class PlacedY {
    var y = 0f
}

fun Modifier.swipeMotion(): Modifier = composed {
    val offset = LocalPageOffset.current
    val placed = remember { PlacedY() }
    val angle = remember { Animatable(0f) }
    val density = LocalDensity.current.density
    val screenHeight = LocalConfiguration.current.screenHeightDp * density
    LaunchedEffect(offset) {
        snapshotFlow { offset() }.collectLatest { raw ->
            val depth = (placed.y / screenHeight).coerceIn(0f, 1f)
            val target = raw.coerceIn(-1f, 1f) * MAX_ANGLE
            val stiffness = TOP_STIFFNESS + (BOTTOM_STIFFNESS - TOP_STIFFNESS) * depth
            angle.animateTo(target, spring(dampingRatio = DAMPING, stiffness = stiffness))
        }
    }
    this
        .onPlaced { placed.y = it.positionInRoot().y }
        .graphicsLayer {
            rotationY = angle.value
            cameraDistance = CAMERA_DISTANCE * density
        }
}
