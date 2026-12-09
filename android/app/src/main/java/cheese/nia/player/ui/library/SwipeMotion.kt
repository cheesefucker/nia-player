package cheese.nia.player.ui.library

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars

private const val MAX_ANGLE = 45f
private const val TOP_FACTOR = 0.6f
private const val BOTTOM_FACTOR = 1f
private const val CAMERA_DISTANCE = 10f
val MINI_PLAYER_SPACE = androidx.compose.ui.unit.Dp(80f)

val LocalPageOffset = compositionLocalOf<() -> Float> { { 0f } }

private class PlacedY {
    var y = 0f
}

fun Modifier.swipeMotion(): Modifier = composed {
    val offset = LocalPageOffset.current
    val placed = remember { PlacedY() }
    val density = LocalDensity.current.density
    val screenHeight = LocalConfiguration.current.screenHeightDp * density
    this
        .onPlaced { placed.y = it.positionInRoot().y }
        .graphicsLayer {
            val raw = offset().coerceIn(-1f, 1f)
            val depth = (placed.y / screenHeight).coerceIn(0f, 1f)
            rotationY = raw * MAX_ANGLE * (TOP_FACTOR + (BOTTOM_FACTOR - TOP_FACTOR) * depth)
            cameraDistance = CAMERA_DISTANCE * density
        }
}

@androidx.compose.runtime.Composable
fun screenPadding(bottom: androidx.compose.ui.unit.Dp = androidx.compose.ui.unit.Dp(24f)): androidx.compose.foundation.layout.PaddingValues {
    val top = androidx.compose.foundation.layout.WindowInsets.statusBars
        .asPaddingValues()
        .calculateTopPadding()
    val hasTrack = cheese.nia.player.player.PlayerController.state.collectAsState().value.items.isNotEmpty()
    return androidx.compose.foundation.layout.PaddingValues(top = top, bottom = bottom + if (hasTrack) MINI_PLAYER_SPACE else androidx.compose.ui.unit.Dp(0f))
}
