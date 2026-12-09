package cheese.nia.player.ui.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import cheese.nia.player.ui.components.PIcon
import cheese.nia.player.ui.theme.Accent
import cheese.nia.player.ui.theme.Border
import cheese.nia.player.ui.theme.DisplayFont
import cheese.nia.player.ui.theme.Elevated
import cheese.nia.player.ui.theme.OnAccent
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary

/** A section letter and the index of the first list item that starts with it. */
class LetterIndex(val letter: String, val item: Int)

private const val HIDE_DELAY_MS = 1500L
private const val TOP_HIDE_ITEMS = 3
private const val SCROLL_ITEM_WEIGHT = 10_000
private const val SCROLL_DIRECTION_SLOP = 6
private val THUMB_WIDTH = 4.dp
private val THUMB_ACTIVE_WIDTH = 6.dp
private val THUMB_HEIGHT = 44.dp
private val TRACK_TOUCH_WIDTH = 28.dp
private val BUBBLE_SIZE = 60.dp
private val BUBBLE_SHAPE = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp, bottomStart = 30.dp, bottomEnd = 6.dp)

fun letterOf(text: String): String {
    val first = text.trim().firstOrNull { it.isLetterOrDigit() } ?: return "#"
    return if (first.isLetter()) first.uppercaseChar().toString() else "#"
}

/**
 * Letters for a list of [names] laid out [columns] per row, starting at list item [firstItem].
 * The names must already be sorted.
 */
fun letterIndex(names: List<String>, columns: Int, firstItem: Int): List<LetterIndex> {
    val result = ArrayList<LetterIndex>()
    val seen = HashSet<String>()
    for ((position, name) in names.withIndex()) {
        val letter = letterOf(name)
        if (seen.add(letter)) {
            result.add(LetterIndex(letter, firstItem + position / columns))
        }
    }
    return result
}

@Composable
fun BoxScope.FastScroll(state: LazyListState, letters: List<LetterIndex>, top: Dp, bottom: Dp) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var dragging by remember { mutableStateOf(false) }
    var current by remember { mutableStateOf<String?>(null) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var shown by remember { mutableStateOf(false) }
    var trackHeight by remember { mutableIntStateOf(1) }
    var lastItem by remember { mutableIntStateOf(-1) }
    val scrolling = state.isScrollInProgress
    LaunchedEffect(scrolling, dragging) {
        if (scrolling || dragging) {
            shown = true
        } else {
            delay(HIDE_DELAY_MS)
            shown = false
        }
    }
    val enabled = letters.size > 1
    val alpha by animateFloatAsState(if (shown && enabled) 1f else 0f, tween(if (shown) 150 else 400), label = "fastScroll")
    val progress by remember(state) {
        derivedStateOf {
            val info = state.layoutInfo
            val total = info.totalItemsCount
            val visible = info.visibleItemsInfo.size
            if (total <= visible) {
                0f
            } else {
                (state.firstVisibleItemIndex.toFloat() / (total - visible)).coerceIn(0f, 1f)
            }
        }
    }
    val thumbWidth by animateDpAsState(if (dragging) THUMB_ACTIVE_WIDTH else THUMB_WIDTH, tween(150), label = "thumbWidth")
    val thumbPx = with(density) { THUMB_HEIGHT.toPx() }
    val fraction = if (dragging) dragFraction else progress
    val thumbY = fraction * (trackHeight - thumbPx).coerceAtLeast(0f)

    fun jump(y: Float) {
        val total = state.layoutInfo.totalItemsCount
        if (letters.isEmpty() || total == 0) {
            return
        }
        dragFraction = ((y - thumbPx / 2f) / (trackHeight - thumbPx).coerceAtLeast(1f)).coerceIn(0f, 1f)
        val item = (dragFraction * (total - 1)).roundToInt()
        current = (letters.lastOrNull { it.item <= item } ?: letters.first()).letter
        if (item != lastItem) {
            lastItem = item
            scope.launch { state.scrollToItem(item) }
        }
    }

    if (alpha > 0f) {
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(top = top, bottom = bottom)
                .fillMaxHeight()
                .width(TRACK_TOUCH_WIDTH)
                .graphicsLayer { this.alpha = alpha }
                .onSizeChanged { trackHeight = it.height.coerceAtLeast(1) }
                .pointerInput(letters) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        dragging = true
                        jump(down.position.y)
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                break
                            }
                            change.consume()
                            jump(change.position.y)
                        }
                        dragging = false
                        current = null
                        lastItem = -1
                    }
                },
        ) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 5.dp)
                    .fillMaxHeight()
                    .width(2.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(TextFaint.copy(alpha = 0.15f)),
            )
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset { IntOffset(0, thumbY.roundToInt()) }
                    .padding(end = 4.dp)
                    .size(width = thumbWidth, height = THUMB_HEIGHT)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (dragging) Accent else TextFaint.copy(alpha = 0.7f)),
            )
        }
    }
    val bubble = current
    if (dragging && bubble != null) {
        val bubblePx = with(density) { BUBBLE_SIZE.toPx() }
        val topPx = with(density) { top.toPx() }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, (topPx + thumbY + thumbPx / 2f - bubblePx / 2f).roundToInt()) }
                .padding(end = TRACK_TOUCH_WIDTH + 8.dp)
                .size(BUBBLE_SIZE)
                .shadow(10.dp, BUBBLE_SHAPE)
                .clip(BUBBLE_SHAPE)
                .background(Accent),
            contentAlignment = Alignment.Center,
        ) {
            Text(bubble, color = OnAccent, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, fontFamily = DisplayFont)
        }
    }
}

@Composable
fun BoxScope.ScrollToTopButton(state: LazyListState, bottom: Dp) {
    val scope = rememberCoroutineScope()
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        var previous = state.firstVisibleItemIndex * SCROLL_ITEM_WEIGHT + state.firstVisibleItemScrollOffset
        snapshotFlow { state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset }.collect { (index, offset) ->
            val position = index * SCROLL_ITEM_WEIGHT + offset
            val delta = position - previous
            previous = position
            if (index <= TOP_HIDE_ITEMS) {
                visible = false
            } else if (delta < -SCROLL_DIRECTION_SLOP) {
                visible = true
            } else if (delta > SCROLL_DIRECTION_SLOP) {
                visible = false
            }
        }
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200)) + scaleIn(tween(200), initialScale = 0.7f),
        exit = fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.7f),
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(end = 16.dp, bottom = bottom),
    ) {
        Box(
            Modifier
                .size(40.dp)
                .shadow(10.dp, CircleShape)
                .clip(CircleShape)
                .background(Elevated.copy(alpha = 0.92f))
                .border(1.dp, Border, CircleShape)
                .clickable {
                    visible = false
                    scope.launch {
                        if (state.firstVisibleItemIndex > 12) {
                            state.scrollToItem(6)
                        }
                        state.animateScrollToItem(0)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            PIcon("up", 20.dp, TextPrimary)
        }
    }
}
