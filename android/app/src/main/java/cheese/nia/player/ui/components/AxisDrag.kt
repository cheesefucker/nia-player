package cheese.nia.player.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import kotlin.math.abs

private const val AXIS_RATIO = 2f

/**
 * Drag along one axis that starts only when the finger clearly moves along it
 * (by default at least twice as far as across) and nothing else, such as a scrolling list, took the gesture first.
 * Pass ratio = 1 to split gestures between two detectors by whichever axis dominates.
 */
suspend fun PointerInputScope.detectAxisDrag(
    horizontal: Boolean,
    onDrag: (Float) -> Unit,
    onEnd: () -> Unit,
    onCancel: () -> Unit = onEnd,
    ratio: Float = AXIS_RATIO,
    onStart: () -> Unit = {},
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val slop = viewConfiguration.touchSlop
        var total = Offset.Zero
        var claimed = false
        while (!claimed) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            if (!change.pressed || change.isConsumed) {
                return@awaitEachGesture
            }
            total += change.positionChange()
            if (total.getDistance() < slop) {
                continue
            }
            val along = if (horizontal) abs(total.x) else abs(total.y)
            val across = if (horizontal) abs(total.y) else abs(total.x)
            if (along < across * ratio) {
                return@awaitEachGesture
            }
            claimed = true
            change.consume()
        }
        onStart()
        val completed = if (horizontal) {
            horizontalDrag(down.id) { change ->
                onDrag(change.positionChange().x)
                change.consume()
            }
        } else {
            verticalDrag(down.id) { change ->
                onDrag(change.positionChange().y)
                change.consume()
            }
        }
        if (completed) {
            onEnd()
        } else {
            onCancel()
        }
    }
}
