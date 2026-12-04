package ru.ponos.music.ui.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.ponos.music.ui.components.PIcon
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.Border
import ru.ponos.music.ui.theme.DisplayFont
import ru.ponos.music.ui.theme.Elevated
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.OnAccent
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary

/** A section letter and the index of the first list item that starts with it. */
class LetterIndex(val letter: String, val item: Int)

private const val HIDE_DELAY_MS = 1500L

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
fun BoxScope.FastScroll(state: LazyListState, letters: List<LetterIndex>, top: androidx.compose.ui.unit.Dp, bottom: androidx.compose.ui.unit.Dp) {
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    var current by remember { mutableStateOf<String?>(null) }
    var shown by remember { mutableStateOf(false) }
    var height by remember { mutableStateOf(1) }
    val scrolling = state.isScrollInProgress
    LaunchedEffect(scrolling, dragging) {
        if (scrolling || dragging) {
            shown = true
        } else {
            delay(HIDE_DELAY_MS)
            shown = false
        }
    }
    val alpha by animateFloatAsState(if (shown && letters.size > 1) 1f else 0f, tween(if (shown) 150 else 400), label = "fastScroll")

    fun jump(y: Float) {
        if (letters.isEmpty()) {
            return
        }
        val index = (y / height * letters.size).toInt().coerceIn(0, letters.size - 1)
        val target = letters[index]
        if (current != target.letter) {
            current = target.letter
            scope.launch { state.scrollToItem(target.item) }
        }
    }

    if (alpha > 0f) {
        Column(
            Modifier
                .align(Alignment.TopEnd)
                .padding(top = top, bottom = bottom, end = 2.dp)
                .fillMaxHeight()
                .width(28.dp)
                .graphicsLayer { this.alpha = alpha }
                .onSizeChanged { height = it.height.coerceAtLeast(1) }
                .clip(RoundedCornerShape(14.dp))
                .background(Elevated.copy(alpha = 0.72f))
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
                    }
                }
                .padding(vertical = 6.dp),
            verticalArrangement = Arrangement.SpaceEvenly,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            for (entry in letters) {
                Text(
                    entry.letter,
                    color = if (entry.letter == current) Accent else TextFaint,
                    fontSize = if (letters.size > 30) 9.sp else 11.sp,
                    lineHeight = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = MonoFont,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
    val bubble = current
    if (dragging && bubble != null) {
        Box(
            Modifier
                .align(Alignment.Center)
                .size(88.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Elevated)
                .border(1.dp, Border, RoundedCornerShape(24.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(bubble, color = TextPrimary, fontSize = 44.sp, fontWeight = FontWeight.ExtraBold, fontFamily = DisplayFont)
        }
    }
}

@Composable
fun BoxScope.ScrollToTopButton(state: LazyListState, bottom: androidx.compose.ui.unit.Dp) {
    val scope = rememberCoroutineScope()
    val visible by remember(state) { derivedStateOf { state.firstVisibleItemIndex > 3 } }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(200)) + scaleIn(tween(200), initialScale = 0.7f),
        exit = fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.7f),
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(end = 40.dp, bottom = bottom),
    ) {
        Box(
            Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(Accent)
                .clickable {
                    scope.launch {
                        if (state.firstVisibleItemIndex > 12) {
                            state.scrollToItem(6)
                        }
                        state.animateScrollToItem(0)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            PIcon("up", 24.dp, OnAccent)
        }
    }
}
