package ru.ponos.music.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import ru.ponos.music.App
import ru.ponos.music.player.PlayItem
import ru.ponos.music.player.PlayerController
import ru.ponos.music.ui.components.CoverImage
import ru.ponos.music.ui.components.formatDuration
import ru.ponos.music.ui.cover.rememberCoverLines
import ru.ponos.music.ui.nowplaying.AlbumWall
import ru.ponos.music.ui.nowplaying.CoverBackdrop
import ru.ponos.music.ui.nowplaying.SpectrumBars
import ru.ponos.music.ui.nowplaying.BandLine
import ru.ponos.music.ui.nowplaying.rememberBandLevels
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.Base
import ru.ponos.music.ui.theme.Border
import ru.ponos.music.ui.theme.Elevated
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.Surface
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary
import ru.ponos.music.i18n.trf

private const val MOBILE_SPECTRUM_COUNT = 12
private const val MOBILE_SPECTRUM_MAX_HEIGHT = 0.5f
private const val TOP_BUTTON_ALPHA = 0.3f
private const val COVER_SCREEN_SHARE = 0.4f
private const val SWIPE_SKIP_SHARE = 0.25f
private const val SWIPE_OUT_MS = 160
private const val SWIPE_IN_MS = 240

@Composable
fun NowPlayingScreen(onClose: () -> Unit, onOpenQueue: () -> Unit) {
    val state by PlayerController.state.collectAsState()
    val item = state.current ?: return
    CoverTheme(item.cover, App.THEME_PRIORITY_NOW_PLAYING)
    val lines = rememberCoverLines(item.cover)
    val base = Base
    val accent = Accent
    val drag = remember { Animatable(0f) }
    val swipe = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .graphicsLayer { translationY = drag.value.coerceAtLeast(0f) }
            .background(base)
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        scope.launch {
                            if (drag.value > size.height * 0.18f) {
                                onClose()
                            } else {
                                drag.animateTo(0f, tween(220))
                            }
                        }
                    },
                    onDragCancel = {
                        scope.launch { drag.animateTo(0f, tween(220)) }
                    },
                    onVerticalDrag = { change, amount ->
                        change.consume()
                        scope.launch { drag.snapTo((drag.value + amount).coerceAtLeast(0f)) }
                    },
                )
            },
    ) {
        val screenHeight = maxHeight
        AlbumWall(item.album.orEmpty(), accent)
        SpectrumBars(
            colors = lines?.colors ?: emptyList(),
            base = base,
            accent = accent,
            active = state.isPlaying,
            count = MOBILE_SPECTRUM_COUNT,
            maxHeight = MOBILE_SPECTRUM_MAX_HEIGHT,
        )
        CoverBackdrop(lines, base, state.isPlaying)
        val tints = lines?.colors ?: emptyList()
        val levels = rememberBandLevels(state.isPlaying)
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 24.dp, top = 32.dp, bottom = 24.dp),
            ) {
                BandLine(
                    text = item.artist,
                    alignEnd = false,
                    accent = accent,
                    tints = tints,
                    levels = levels,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val scale by animateFloatAsState(if (state.isPlaying) 1f else 0.94f, tween(500), label = "cover")
                    val side = min(maxWidth, screenHeight * COVER_SCREEN_SHARE)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(side)
                            .pointerInput(Unit) {
                                val width = size.width.toFloat()
                                detectHorizontalDragGestures(
                                    onDragEnd = {
                                        scope.launch {
                                            val forward = swipe.value < 0f
                                            val far = kotlin.math.abs(swipe.value) > width * SWIPE_SKIP_SHARE
                                            if (!far || !PlayerController.canSkip(forward)) {
                                                swipe.animateTo(0f, tween(SWIPE_IN_MS))
                                                return@launch
                                            }
                                            swipe.animateTo(if (forward) -width else width, tween(SWIPE_OUT_MS))
                                            if (forward) {
                                                PlayerController.next()
                                            } else {
                                                PlayerController.previousTrack()
                                            }
                                            swipe.snapTo(if (forward) width * 0.6f else -width * 0.6f)
                                            swipe.animateTo(0f, tween(SWIPE_IN_MS))
                                        }
                                    },
                                    onDragCancel = {
                                        scope.launch { swipe.animateTo(0f, tween(SWIPE_IN_MS)) }
                                    },
                                    onHorizontalDrag = { change, amount ->
                                        change.consume()
                                        scope.launch { swipe.snapTo(swipe.value + amount) }
                                    },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        CoverImage(
                            uri = item.cover,
                            radius = 14,
                            modifier = Modifier
                                .size(side)
                                .graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                    translationX = swipe.value
                                    alpha = 1f - (kotlin.math.abs(swipe.value) / size.width).coerceIn(0f, 1f) * 0.7f
                                }
                                .shadow(40.dp, RoundedCornerShape(14.dp)),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                BandLine(
                    text = item.title,
                    alignEnd = true,
                    accent = accent,
                    tints = tints,
                    levels = levels,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                SeekBar()
                Spacer(Modifier.height(16.dp))
                Controls(large = true)
                val error = state.error
                if (error != null) {
                    Text(
                        text = error,
                        color = ru.ponos.music.ui.theme.Danger,
                        fontSize = 12.sp,
                        fontFamily = MonoFont,
                        maxLines = 2,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            RoundIconButton("down", onClose, iconSize = 26.dp, tint = TextPrimary.copy(alpha = TOP_BUTTON_ALPHA))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                TrackActions(item, subtle = true)
                RoundIconButton("queue", onOpenQueue, tint = TextPrimary.copy(alpha = TOP_BUTTON_ALPHA))
                var menu by remember { androidx.compose.runtime.mutableStateOf(false) }
                RoundIconButton("more", { menu = true }, tint = TextPrimary.copy(alpha = TOP_BUTTON_ALPHA))
                if (menu) {
                    val queueIndex = PlayerController.state.collectAsState().value.index
                    ru.ponos.music.ui.library.TrackMenu(item, onDismiss = { menu = false }, queueIndex = queueIndex)
                }
            }
        }
    }
}

@Composable
fun MiniPlayer(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val state by PlayerController.state.collectAsState()
    val item = state.current ?: return
    CoverTheme(item.cover, App.THEME_PRIORITY_PLAYING)
    val progress = rememberProgress(500L)
    val accent = Accent
    Box(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .shadow(18.dp, RoundedCornerShape(12.dp))
            .clip(RoundedCornerShape(12.dp))
            .background(Surface)
            .clickable(onClick = onOpen)
            .pointerInput(Unit) {
                detectVerticalDragGestures { change, amount ->
                    if (amount < -12f) {
                        change.consume()
                        onOpen()
                    }
                }
            },
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(start = 8.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverImage(uri = item.cover, modifier = Modifier.size(46.dp), radius = 6)
            Column(
                Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            ) {
                Text(
                    text = item.title,
                    color = if (state.error != null) ru.ponos.music.ui.theme.Danger else TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = MonoFont,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (item.isYoutube) {
                        YtBadge()
                    }
                    Text(
                        text = item.artist,
                        color = TextFaint,
                        fontSize = 14.sp,
                        fontFamily = MonoFont,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            RoundIconButton(if (state.isPlaying) "pause" else "play", { PlayerController.toggle() }, iconSize = 26.dp)
            RoundIconButton("next", { PlayerController.next() }, iconSize = 24.dp)
            RoundIconButton("close", { PlayerController.clear() }, size = 40.dp, iconSize = 18.dp, tint = TextFaint)
        }
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .height(2.dp)
                .graphicsLayer()
                .drawBehind {
                    drawRect(accent, size = androidx.compose.ui.geometry.Size(size.width * progress.value.fraction, size.height))
                },
        )
    }
}

@Composable
fun QueuePanel(onClose: () -> Unit) {
    val state by PlayerController.state.collectAsState()
    val list = rememberLazyListState()
    LaunchedEffect(Unit) {
        if (state.index > 0) {
            list.scrollToItem((state.index - 1).coerceAtLeast(0))
        }
    }
    Column(
        Modifier
            .fillMaxSize()
            .background(Elevated)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = trf("Очередь · {}", state.items.size),
                color = TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = MonoFont,
                modifier = Modifier.weight(1f),
            )
            RoundIconButton("close", onClose)
        }
        val current = state.current
        if (current != null) {
            TrackMeta(current, onNavigate = onClose, modifier = Modifier.padding(start = 20.dp, end = 16.dp, bottom = 16.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Border),
            )
        }
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 12.dp),
        ) {
            itemsIndexed(state.items, key = { index, entry -> "$index:${entry.key}" }) { index, entry ->
                QueueRow(entry, index, state.index)
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun QueueRow(item: PlayItem, index: Int, currentIndex: Int) {
    val active = index == currentIndex
    var menu by remember { androidx.compose.runtime.mutableStateOf(false) }
    if (menu) {
        ru.ponos.music.ui.library.TrackMenu(item, onDismiss = { menu = false }, queueIndex = index)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = if (index < currentIndex) 0.45f else 1f }
            .clip(RoundedCornerShape(8.dp))
            .combinedClickable(onClick = { PlayerController.playAt(index) }, onLongClick = { menu = true })
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(uri = item.cover, modifier = Modifier.size(40.dp), radius = 4)
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
        ) {
            Text(
                text = item.title,
                color = if (active) Accent else TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = MonoFont,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.isYoutube) {
                    YtBadge()
                }
                Text(
                    text = item.artist,
                    color = TextFaint,
                    fontSize = 13.sp,
                    fontFamily = MonoFont,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Text(
            text = formatDuration(item.duration).let { if (it == "—") "" else it },
            color = TextFaint,
            fontSize = 13.sp,
            fontFamily = MonoFont,
        )
        if (active) {
            Box(Modifier.width(36.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Accent),
                )
            }
        } else {
            RoundIconButton("close", { PlayerController.removeAt(index) }, size = 36.dp, iconSize = 16.dp, tint = TextFaint)
        }
    }
}
