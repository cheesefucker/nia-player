package cheese.nia.player.ui.search

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import cheese.nia.player.App
import cheese.nia.player.SearchSource
import cheese.nia.player.ui.components.PIcon
import cheese.nia.player.ui.library.AlbumEntry
import cheese.nia.player.ui.library.LibraryData
import cheese.nia.player.ui.screens.LibrarySearch
import cheese.nia.player.ui.screens.TabButton
import cheese.nia.player.ui.screens.YtmSearch
import cheese.nia.player.ui.theme.Accent
import cheese.nia.player.ui.theme.Base
import cheese.nia.player.ui.theme.Elevated
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.OnAccent
import cheese.nia.player.ui.theme.Overlay1
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary
import kotlin.math.min
import cheese.nia.player.i18n.tr

private const val PULL_RESISTANCE = 0.5f
private const val PULL_THRESHOLD_DP = 72f
private const val PULL_MAX_DP = 140f

private class PullState(private val scope: CoroutineScope, private val threshold: Float, private val max: Float, private val onTrigger: () -> Unit, private val onCross: () -> Unit) {
    val offset = Animatable(0f)
    private var armed = false

    fun pull(delta: Float): Float {
        val before = offset.value
        val next = (before + delta).coerceIn(0f, max)
        scope.launch { offset.snapTo(next) }
        val crossed = next >= threshold
        if (crossed != armed) {
            armed = crossed
            if (crossed) {
                onCross()
            }
        }
        return next - before
    }

    fun release() {
        if (offset.value >= threshold) {
            onTrigger()
        }
        armed = false
        scope.launch { offset.animateTo(0f, tween(220)) }
    }

    val active: Boolean
        get() = offset.value > 0f
}

@Composable
fun PullToSearch(enabled: Boolean, content: @Composable BoxScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val threshold = with(density) { PULL_THRESHOLD_DP.dp.toPx() }
    val max = with(density) { PULL_MAX_DP.dp.toPx() }
    val state = remember(threshold, max) {
        PullState(scope, threshold, max, { App.openSearch() }, { haptics.performHapticFeedback(HapticFeedbackType.LongPress) })
    }
    val connection = remember(state, enabled) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!enabled || source != NestedScrollSource.UserInput || available.y >= 0f || !state.active) {
                    return Offset.Zero
                }
                return Offset(0f, state.pull(available.y))
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!enabled || source != NestedScrollSource.UserInput || available.y <= 0f) {
                    return Offset.Zero
                }
                state.pull(available.y * PULL_RESISTANCE)
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!state.active) {
                    return Velocity.Zero
                }
                state.release()
                return available
            }
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .nestedScroll(connection)
            .pointerInput(enabled) {
                if (!enabled) {
                    return@pointerInput
                }
                detectVerticalDragGestures(
                    onDragEnd = { state.release() },
                    onDragCancel = { state.release() },
                    onVerticalDrag = { change, amount ->
                        if (amount > 0f || state.active) {
                            change.consume()
                            state.pull(amount * PULL_RESISTANCE)
                        }
                    },
                )
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { translationY = state.offset.value },
            content = content,
        )
        PullIndicator(state, threshold)
    }
}

@Composable
private fun BoxScope.PullIndicator(state: PullState, threshold: Float) {
    val progress = min(1f, state.offset.value / threshold)
    if (progress <= 0f) {
        return
    }
    val ready = progress >= 1f
    Row(
        Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
            .graphicsLayer {
                translationY = state.offset.value * 0.5f - 24.dp.toPx() * (1f - progress)
                alpha = progress
                scaleX = 0.85f + 0.15f * progress
                scaleY = 0.85f + 0.15f * progress
            }
            .shadow(16.dp, RoundedCornerShape(999.dp))
            .clip(RoundedCornerShape(999.dp))
            .background(if (ready) Accent else Elevated)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PIcon("search", 18.dp, if (ready) OnAccent else TextPrimary)
        Text(
            text = if (ready) tr("Отпусти для поиска") else tr("Поиск"),
            color = if (ready) OnAccent else TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = MonoFont,
        )
    }
}

@Composable
fun SearchOverlay(onClose: () -> Unit) {
    val query by App.searchQuery
    val source by App.searchSource
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val libraryTick by App.libraryTick
    val albums by produceState<List<AlbumEntry>>(emptyList(), libraryTick) {
        value = LibraryData.albums()
    }
    LaunchedEffect(Unit) {
        focus.requestFocus()
        keyboard?.show()
    }
    val trimmed = query.trim()
    Column(
        Modifier
            .fillMaxSize()
            .background(Base)
            .statusBarsPadding()
            .imePadding(),
    ) {
        val shape = RoundedCornerShape(20.dp)
        Column(
            Modifier
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 6.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(Elevated)
                .border(1.5.dp, Accent, shape)
                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .offset(x = (-8).dp)
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable {
                            keyboard?.hide()
                            onClose()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    PIcon("back", 22.dp, Accent)
                }
                Spacer(Modifier.width(4.dp))
                Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
                    if (query.isEmpty()) {
                        Text(tr("артист, альбом или трек"), color = Overlay1, fontSize = 17.sp, fontFamily = MonoFont)
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { App.searchQuery.value = it },
                        singleLine = true,
                        textStyle = TextStyle(color = TextPrimary, fontSize = 17.sp, fontFamily = MonoFont),
                        cursorBrush = SolidColor(Accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focus),
                    )
                }
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable {
                            if (query.isNotEmpty()) {
                                App.searchQuery.value = ""
                                focus.requestFocus()
                            } else {
                                onClose()
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    PIcon("close", 20.dp, TextFaint)
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(TextPrimary.copy(alpha = 0.07f))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TabButton(tr("Библиотека"), source == SearchSource.LIBRARY, Modifier.weight(1f)) { App.searchSource.value = SearchSource.LIBRARY }
                TabButton("YouTube", source == SearchSource.YOUTUBE, Modifier.weight(1f)) { App.searchSource.value = SearchSource.YOUTUBE }
                TabButton("Soulseek", source == SearchSource.SOULSEEK, Modifier.weight(1f)) { App.searchSource.value = SearchSource.SOULSEEK }
            }
        }
        val sources = SearchSource.entries
        val pager = rememberPagerState(initialPage = sources.indexOf(source), pageCount = { sources.size })
        LaunchedEffect(source) {
            val target = sources.indexOf(source)
            if (pager.currentPage != target) {
                pager.animateScrollToPage(target)
            }
        }
        LaunchedEffect(pager.settledPage) {
            App.searchSource.value = sources[pager.settledPage]
        }
        HorizontalPager(
            state = pager,
            key = { sources[it].name },
            modifier = Modifier.weight(1f),
        ) { page ->
            Box(Modifier.fillMaxSize()) {
                val pageSource = sources[page]
                if (trimmed.isEmpty()) {
                    Text(
                        tr("Тяни любую страницу вниз, чтобы открыть поиск."),
                        color = TextFaint,
                        fontSize = 13.sp,
                        fontFamily = MonoFont,
                        modifier = Modifier.padding(20.dp),
                    )
                } else if (pageSource == SearchSource.YOUTUBE) {
                    YtmSearch(trimmed)
                } else if (pageSource == SearchSource.SOULSEEK) {
                    SoulseekSearch(trimmed, active = pager.settledPage == page)
                } else {
                    LibrarySearch(trimmed, albums) { App.searchSource.value = SearchSource.YOUTUBE }
                }
            }
        }
    }
}
