package ru.ponos.music.ui.library

import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import ru.ponos.music.i18n.tr
import ru.ponos.music.player.PlayItem
import ru.ponos.music.player.PlayerController
import ru.ponos.music.ui.components.PIcon
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.Base
import ru.ponos.music.ui.theme.MonoFont
import kotlin.math.abs

private val SWIPE_THRESHOLD = 100.dp
private const val SWIPE_LIMIT_FACTOR = 1.5f
private const val SWIPE_RESISTANCE = 0.35f
private const val LABEL_FADE_START = 0.45f
private const val SWIPE_DIRECTION_RATIO = 2f

/** Horizontal swipe on a track row: right plays it next, left adds it to the queue. */
class QueueSwipe(
    val item: PlayItem,
    val threshold: Float,
    private val scope: CoroutineScope,
    private val haptic: HapticFeedback,
    private val context: android.content.Context,
) {
    val offset = Animatable(0f)
    private var armed = false

    val toQueue: Boolean
        get() = offset.value < 0f

    val isArmed: Boolean
        get() = abs(offset.value) >= threshold

    fun drag(amount: Float) {
        val current = offset.value
        val beyond = abs(current) >= threshold && (current > 0f) == (amount > 0f)
        val limit = threshold * SWIPE_LIMIT_FACTOR
        val next = (current + if (beyond) amount * SWIPE_RESISTANCE else amount).coerceIn(-limit, limit)
        scope.launch { offset.snapTo(next) }
        val nowArmed = abs(next) >= threshold
        if (nowArmed != armed) {
            armed = nowArmed
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    fun release() {
        val value = offset.value
        if (abs(value) >= threshold) {
            if (value < 0f) {
                PlayerController.addToQueue(listOf(item))
                Toast.makeText(context, tr("В очередь"), Toast.LENGTH_SHORT).show()
            } else {
                PlayerController.playNext(listOf(item))
                Toast.makeText(context, tr("Играть следующим"), Toast.LENGTH_SHORT).show()
            }
        }
        armed = false
        scope.launch { offset.animateTo(0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)) }
    }
}

@Composable
fun rememberQueueSwipe(item: PlayItem): QueueSwipe {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    val threshold = with(LocalDensity.current) { SWIPE_THRESHOLD.toPx() }
    return remember(item.key, threshold) { QueueSwipe(item, threshold, scope, haptic, context) }
}

fun Modifier.queueSwipe(swipe: QueueSwipe): Modifier =
    pointerInput(swipe) {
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
                if (abs(total.x) < abs(total.y) * SWIPE_DIRECTION_RATIO) {
                    return@awaitEachGesture
                }
                claimed = true
                change.consume()
            }
            horizontalDrag(down.id) { change ->
                swipe.drag(change.positionChange().x)
                change.consume()
            }
            swipe.release()
        }
    }

@Composable
fun QueueSwipeHint(swipe: QueueSwipe, modifier: Modifier = Modifier) {
    val value = swipe.offset.value
    if (value == 0f) {
        return
    }
    val width = with(LocalDensity.current) { abs(value).toDp() }
    val armed = swipe.isArmed
    val toQueue = swipe.toQueue
    Box(modifier) {
        Box(
            Modifier
                .align(if (toQueue) Alignment.CenterEnd else Alignment.CenterStart)
                .width(width)
                .fillMaxHeight()
                .clipToBounds()
                .background(if (armed) Accent else Accent.copy(alpha = 0.25f)),
        ) {
            val reveal = ((abs(value) / swipe.threshold - LABEL_FADE_START) / (1f - LABEL_FADE_START)).coerceIn(0f, 1f)
            val tint = if (armed) Base else Accent
            Row(
                Modifier
                    .align(if (toQueue) Alignment.CenterEnd else Alignment.CenterStart)
                    .wrapContentWidth(if (toQueue) Alignment.End else Alignment.Start, unbounded = true)
                    .graphicsLayer { alpha = reveal }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (toQueue) {
                    Text("queue", color = tint, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont, maxLines = 1, softWrap = false)
                    Spacer(Modifier.width(6.dp))
                    PIcon("plus", 20.dp, tint)
                } else {
                    PIcon("next", 20.dp, tint)
                    Spacer(Modifier.width(6.dp))
                    Text("next", color = tint, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}
