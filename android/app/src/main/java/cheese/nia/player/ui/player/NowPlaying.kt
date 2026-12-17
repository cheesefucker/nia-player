package cheese.nia.player.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.combinedClickable
import cheese.nia.player.ui.components.detectAxisDrag
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Velocity
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import cheese.nia.player.ui.theme.AccentSoft
import cheese.nia.player.ui.theme.OnAccent
import androidx.compose.animation.core.animate
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.delay
import cheese.nia.player.ui.theme.Danger
import androidx.compose.animation.core.snap
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import cheese.nia.player.App
import cheese.nia.player.player.PlayItem
import cheese.nia.player.player.PlayerController
import cheese.nia.player.ui.components.CoverImage
import cheese.nia.player.ui.components.PIcon
import cheese.nia.player.ui.components.formatDuration
import cheese.nia.player.ui.cover.rememberCoverLines
import cheese.nia.player.ui.nowplaying.AlbumWall
import cheese.nia.player.ui.nowplaying.CoverBackdrop
import cheese.nia.player.ui.nowplaying.SpectrumBars
import cheese.nia.player.ui.nowplaying.BandLine
import cheese.nia.player.ui.nowplaying.rememberBandLevels
import cheese.nia.player.ui.theme.Accent
import cheese.nia.player.ui.theme.Base
import cheese.nia.player.ui.theme.Border
import cheese.nia.player.ui.theme.Elevated
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.Surface
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trf
import kotlin.math.abs

private const val MOBILE_SPECTRUM_COUNT = 12
private const val MOBILE_SPECTRUM_MAX_HEIGHT = 0.5f
private const val TOP_BUTTON_ALPHA = 0.3f
private const val COVER_SCREEN_SHARE = 0.4f
private const val SWIPE_SKIP_SHARE = 0.25f
private const val SWIPE_OUT_MS = 160
private const val SWIPE_IN_MS = 240
private const val MINI_OPEN_THRESHOLD_DP = 24
private const val MINI_DISMISS_SHARE = 0.35f
private const val MINI_AXIS_RATIO = 1f
private const val MINI_DISMISS_OUT_MS = 180
private const val MINI_DISMISS_TILT = 4f
private const val MINI_RING_DP = 2.5f
private const val MINI_WAVE_POINTS = 14
private const val MINI_WAVE_HEIGHT = 0.75f
private const val QUEUE_GRIP_ZONE_DP = 44
private const val QUEUE_AUTO_SCROLL_ZONE_DP = 72
private const val QUEUE_AUTO_SCROLL_STEP_DP = 10
private const val QUEUE_SHIFT_MS = 160
private const val QUEUE_SETTLE_MS = 140
private const val QUEUE_SCRIM_ALPHA = 0.45f
private const val QUEUE_DECOR_HEIGHT_DP = 260
private const val QUEUE_DECOR_ALPHA = 0.2f
private const val QUEUE_CLOSE_SHARE = 0.18f
private const val QUEUE_CLOSE_VELOCITY = 1500f
private const val QUEUE_PULL_BACK_MS = 220
private const val QUEUE_REMOVE_THRESHOLD_DP = 96
private const val QUEUE_REMOVE_OUT_MS = 160
private const val QUEUE_REMOVE_BACK_MS = 200
private const val QUEUE_REMOVE_SETTLE_MS = 400L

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
                                detectAxisDrag(
                                    horizontal = true,
                                    onEnd = {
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
                                    onCancel = {
                                        scope.launch { swipe.animateTo(0f, tween(SWIPE_IN_MS)) }
                                    },
                                    onDrag = { amount ->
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
                        color = cheese.nia.player.ui.theme.Danger,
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
                    cheese.nia.player.ui.library.TrackMenu(item, onDismiss = { menu = false }, queueIndex = queueIndex)
                }
            }
        }
    }
}

@Composable
fun MiniPlayer(onOpen: () -> Unit, onOpenQueue: () -> Unit, modifier: Modifier = Modifier) {
    val state by PlayerController.state.collectAsState()
    val item = state.current ?: return
    CoverTheme(item.cover, App.THEME_PRIORITY_PLAYING)
    val progress = rememberProgress(500L)
    val accent = Accent
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val openThreshold = with(density) { MINI_OPEN_THRESHOLD_DP.dp.toPx() }
    var dismissX by remember { mutableFloatStateOf(0f) }
    var lift by remember { mutableFloatStateOf(0f) }
    var opened by remember { mutableStateOf(false) }
    var width by remember { mutableIntStateOf(0) }
    var settle by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp)
            .onSizeChanged { width = it.width }
            .graphicsLayer {
                val share = if (width > 0) (abs(dismissX) / width).coerceIn(0f, 1f) else 0f
                translationX = dismissX
                alpha = 1f - share
                rotationZ = if (width > 0) dismissX / width * MINI_DISMISS_TILT else 0f
            }
            .shadow(20.dp, shape)
            .clip(shape)
            .background(Surface)
            .border(1.dp, AccentSoft, shape)
            .clickable(onClick = onOpen)
            .pointerInput(Unit) {
                detectAxisDrag(
                    horizontal = false,
                    ratio = MINI_AXIS_RATIO,
                    onDrag = { amount ->
                        lift += amount
                        if (!opened && lift < -openThreshold) {
                            opened = true
                            onOpen()
                        }
                    },
                    onEnd = {
                        lift = 0f
                        opened = false
                    },
                )
            }
            .pointerInput(Unit) {
                detectAxisDrag(
                    horizontal = true,
                    ratio = MINI_AXIS_RATIO,
                    onStart = { settle?.cancel() },
                    onDrag = { amount -> dismissX += amount },
                    onEnd = {
                        val start = dismissX
                        val limit = width * MINI_DISMISS_SHARE
                        if (width > 0 && abs(start) >= limit) {
                            val end = if (start > 0f) width.toFloat() else -width.toFloat()
                            settle = scope.launch {
                                animate(start, end, animationSpec = tween(MINI_DISMISS_OUT_MS)) { v, _ -> dismissX = v }
                                PlayerController.clear()
                                dismissX = 0f
                            }
                        } else {
                            settle = scope.launch {
                                animate(start, 0f, animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)) { v, _ -> dismissX = v }
                            }
                        }
                    },
                )
            },
    ) {
        cheese.nia.player.ui.nowplaying.CoverArtDecor(
            lines = rememberCoverLines(item.cover),
            modifier = Modifier.matchParentSize(),
        )
        cheese.nia.player.ui.nowplaying.SpectrumWave(
            accent = accent,
            active = state.isPlaying,
            visible = !App.nowPlayingOpen.value,
            count = MINI_WAVE_POINTS,
            maxHeight = MINI_WAVE_HEIGHT,
            modifier = Modifier.matchParentSize(),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .height(72.dp)
                .padding(start = 10.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverImage(
                uri = item.cover,
                modifier = Modifier
                    .size(52.dp)
                    .shadow(8.dp, RoundedCornerShape(10.dp)),
                radius = 10,
            )
            Column(
                Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            ) {
                Text(
                    text = item.title,
                    color = if (state.error != null) cheese.nia.player.ui.theme.Danger else TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = MonoFont,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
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
            RoundIconButton("queue", onOpenQueue, size = 40.dp, iconSize = 20.dp, tint = TextFaint)
            Spacer(Modifier.width(6.dp))
            Box(
                Modifier
                    .size(46.dp)
                    .drawBehind {
                        val stroke = MINI_RING_DP.dp.toPx()
                        val inset = stroke / 2f
                        val arcSize = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
                        val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
                        drawArc(accent.copy(alpha = 0.2f), 0f, 360f, false, topLeft, arcSize, style = Stroke(stroke))
                        drawArc(accent, -90f, 360f * progress.value.fraction, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                    },
                contentAlignment = Alignment.Center,
            ) {
                RoundIconButton(
                    if (state.isPlaying) "pause" else "play",
                    { PlayerController.toggle() },
                    size = 36.dp,
                    iconSize = 18.dp,
                    tint = OnAccent,
                    background = accent,
                )
            }
        }
    }
}

private class QueueDragState(private val list: LazyListState, private val scope: CoroutineScope) {
    var from by mutableStateOf<Int?>(null)
        private set
    var target by mutableStateOf<Int?>(null)
        private set
    var active by mutableStateOf(false)
        private set
    var baseItems by mutableStateOf<List<PlayItem>?>(null)
        private set
    var delta by mutableFloatStateOf(0f)
        private set
    var draggedSize by mutableIntStateOf(0)
        private set
    private var initialOffset = 0
    private var anchorIndex = 0
    private var anchorOffset = 0
    private var scrollZone = 0f
    private var scrollStep = 0f
    private var autoScroll: Job? = null
    private var settle: Job? = null

    fun configure(zonePx: Float, stepPx: Float) {
        scrollZone = zonePx
        scrollStep = stepPx
    }

    fun itemAt(y: Float): LazyListItemInfo? {
        val layout = list.layoutInfo
        val offset = y + layout.viewportStartOffset
        return layout.visibleItemsInfo.firstOrNull { offset >= it.offset && offset < it.offset + it.size }
    }

    fun start(info: LazyListItemInfo, items: List<PlayItem>): Boolean {
        if (info.index !in items.indices || from != null) {
            return false
        }
        from = info.index
        target = info.index
        baseItems = items
        initialOffset = info.offset
        draggedSize = info.size
        delta = 0f
        active = true
        autoScroll?.cancel()
        autoScroll = scope.launch { autoScrollLoop() }
        return true
    }

    fun drag(dy: Float) {
        if (!active) {
            return
        }
        val layout = list.layoutInfo
        val minDelta = (layout.viewportStartOffset - initialOffset).toFloat()
        val maxDelta = (layout.viewportEndOffset - draggedSize - initialOffset).toFloat()
        delta = (delta + dy).coerceIn(minDelta, maxOf(minDelta, maxDelta))
        updateTarget()
    }

    fun finish() {
        val source = from ?: return
        active = false
        autoScroll?.cancel()
        autoScroll = null
        val destination = target ?: source
        val slot = slotOffset(source, destination)
        settle = scope.launch {
            if (slot != null) {
                val anim = Animatable(delta)
                anim.animateTo(slot - initialOffset.toFloat(), tween(QUEUE_SETTLE_MS)) {
                    delta = value
                }
            }
            if (destination == source) {
                reset()
            } else {
                anchorIndex = list.firstVisibleItemIndex
                anchorOffset = list.firstVisibleItemScrollOffset
                PlayerController.moveItem(source, destination)
            }
        }
    }

    fun reset() {
        autoScroll?.cancel()
        autoScroll = null
        settle?.cancel()
        settle = null
        active = false
        from = null
        target = null
        baseItems = null
        delta = 0f
    }

    fun commit() {
        list.requestScrollToItem(anchorIndex, anchorOffset)
        reset()
    }

    fun overlayY(): Float {
        return initialOffset + delta - list.layoutInfo.viewportStartOffset
    }

    fun shift(index: Int): Float {
        val source = from ?: return 0f
        val destination = target ?: return 0f
        if (destination > source && index in (source + 1)..destination) {
            return -draggedSize.toFloat()
        }
        if (destination < source && index in destination until source) {
            return draggedSize.toFloat()
        }
        return 0f
    }

    private fun slotOffset(source: Int, destination: Int): Float? {
        val visible = list.layoutInfo.visibleItemsInfo
        val anchor = visible.firstOrNull { it.index == destination } ?: return null
        if (destination > source) {
            return (anchor.offset + anchor.size - draggedSize).toFloat()
        }
        return anchor.offset.toFloat()
    }

    private fun updateTarget() {
        val source = from ?: return
        val items = baseItems ?: return
        val visible = list.layoutInfo.visibleItemsInfo
        if (visible.isEmpty()) {
            return
        }
        val middle = initialOffset + delta + draggedSize / 2f
        val firstVisible = visible.first().index
        var before = if (source < firstVisible) firstVisible - 1 else firstVisible
        for (info in visible) {
            if (info.index != source && info.offset + info.size / 2f < middle) {
                before++
            }
        }
        target = before.coerceIn(0, items.size - 1)
    }

    private fun autoScrollStep(): Float {
        val layout = list.layoutInfo
        val top = initialOffset + delta
        val bottom = top + draggedSize
        val start = layout.viewportStartOffset + scrollZone
        val end = layout.viewportEndOffset - scrollZone
        if (top < start) {
            return -scrollStep * ((start - top) / scrollZone).coerceAtMost(1f)
        }
        if (bottom > end) {
            return scrollStep * ((bottom - end) / scrollZone).coerceAtMost(1f)
        }
        return 0f
    }

    private suspend fun autoScrollLoop() {
        while (active) {
            val step = autoScrollStep()
            if (step != 0f) {
                list.scrollBy(step)
                updateTarget()
            }
            withFrameNanos { }
        }
    }
}

@Composable
fun QueuePanel(onClose: () -> Unit) {
    val state by PlayerController.state.collectAsState()
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val drag = remember { QueueDragState(list, scope) }
    val density = LocalDensity.current
    LaunchedEffect(density) {
        drag.configure(
            with(density) { QUEUE_AUTO_SCROLL_ZONE_DP.dp.toPx() },
            with(density) { QUEUE_AUTO_SCROLL_STEP_DP.dp.toPx() },
        )
    }
    LaunchedEffect(Unit) {
        if (state.index > 0) {
            list.scrollToItem((state.index - 1).coerceAtLeast(0))
        }
    }
    if (drag.baseItems != null && drag.baseItems !== state.items) {
        SideEffect {
            drag.commit()
        }
    }
    DisposableEffect(Unit) {
        onDispose { drag.reset() }
    }
    val dragEnabled = !state.shuffle
    var pull by remember { mutableFloatStateOf(0f) }
    var panelHeight by remember { mutableIntStateOf(0) }
    val settlePull: suspend (Float) -> Unit = { velocity ->
        if (pull > panelHeight * QUEUE_CLOSE_SHARE || (pull > 0f && velocity > QUEUE_CLOSE_VELOCITY)) {
            onClose()
        } else {
            animate(pull, 0f, animationSpec = tween(QUEUE_PULL_BACK_MS)) { v, _ -> pull = v }
        }
    }
    val pullConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (pull > 0f && available.y < 0f && source == NestedScrollSource.UserInput) {
                    val next = (pull + available.y).coerceAtLeast(0f)
                    val consumed = next - pull
                    pull = next
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0f && source == NestedScrollSource.UserInput) {
                    pull += available.y
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pull > 0f) {
                    settlePull(available.y)
                    return available
                }
                return Velocity.Zero
            }
        }
    }
    var removing by remember { mutableStateOf(false) }
    var removingJob by remember { mutableStateOf<Job?>(null) }
    val items = state.items
    val dragFrom = if (drag.baseItems === items) drag.from else null
    val keys = remember(items) {
        val seen = HashMap<String, Int>()
        items.map { entry ->
            val ordinal = seen.getOrDefault(entry.key, 0)
            seen[entry.key] = ordinal + 1
            "${entry.key}#$ordinal"
        }
    }
    val sheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    val accentSoft = AccentSoft
    Box(Modifier.fillMaxSize()) {
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = if (panelHeight > 0) 1f - (pull / panelHeight).coerceIn(0f, 1f) else 1f
            }
            .background(Color.Black.copy(alpha = QUEUE_SCRIM_ALPHA))
            .pointerInput(Unit) { detectTapGestures { onClose() } },
    )
    Box(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(top = 12.dp)
            .onSizeChanged { panelHeight = it.height }
            .graphicsLayer { translationY = pull }
            .shadow(24.dp, sheetShape)
            .clip(sheetShape)
            .background(Elevated)
            .nestedScroll(pullConnection),
    ) {
    cheese.nia.player.ui.nowplaying.CoverArtDecor(
        lines = rememberCoverLines(state.current?.cover),
        opacity = QUEUE_DECOR_ALPHA,
        fadeBottom = true,
        modifier = Modifier
            .fillMaxWidth()
            .height(QUEUE_DECOR_HEIGHT_DP.dp),
    )
    Column(
        Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
    ) {
        Column(
            Modifier.pointerInput(Unit) {
                var velocity: VelocityTracker? = null
                detectVerticalDragGestures(
                    onDragStart = { velocity = VelocityTracker() },
                    onDragEnd = {
                        val speed = velocity?.calculateVelocity()?.y ?: 0f
                        scope.launch { settlePull(speed) }
                    },
                    onDragCancel = {
                        scope.launch { settlePull(0f) }
                    },
                    onVerticalDrag = { change, amount ->
                        change.consume()
                        velocity?.addPosition(change.uptimeMillis, change.position)
                        pull = (pull + amount).coerceAtLeast(0f)
                    },
                )
            },
        ) {
        Box(
            Modifier
                .padding(top = 10.dp)
                .align(Alignment.CenterHorizontally)
                .size(width = 36.dp, height = 4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(TextFaint.copy(alpha = 0.5f)),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = tr("Очередь"),
                color = TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = MonoFont,
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = state.items.size.toString(),
                color = Accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = MonoFont,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(accentSoft)
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            )
            Spacer(Modifier.weight(1f))
            RoundIconButton("close", onClose)
        }
        if (state.radioVideo != null && state.radioMoods.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (mood in state.radioMoods) {
                    cheese.nia.player.ui.library.Chip(radioMoodLabel(mood.id, mood.label), state.radioMood == mood.id) {
                        PlayerController.retuneRadio(mood)
                    }
                }
            }
        }
        val current = state.current
        if (current != null) {
            val cardShape = RoundedCornerShape(18.dp)
            Box(
                Modifier
                    .padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(Surface)
                    .border(1.dp, accentSoft, cardShape),
            ) {
                cheese.nia.player.ui.nowplaying.CoverArtDecor(
                    lines = rememberCoverLines(current.cover),
                    modifier = Modifier.matchParentSize(),
                )
                cheese.nia.player.ui.nowplaying.SpectrumWave(
                    accent = Accent,
                    active = state.isPlaying,
                    visible = true,
                    count = MINI_WAVE_POINTS,
                    maxHeight = MINI_WAVE_HEIGHT,
                    modifier = Modifier.matchParentSize(),
                )
                TrackMeta(current, onNavigate = onClose, modifier = Modifier.padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp))
            }
        }
        }
        Box(
            Modifier
                .fillMaxSize()
                .clipToBounds(),
        ) {
            LazyColumn(
                state = list,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(dragEnabled) {
                        if (!dragEnabled) {
                            return@pointerInput
                        }
                        val gripZone = QUEUE_GRIP_ZONE_DP.dp.toPx()
                        val slop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            if (down.position.x < size.width - gripZone) {
                                return@awaitEachGesture
                            }
                            val hit = drag.itemAt(down.position.y) ?: return@awaitEachGesture
                            down.consume()
                            var started = false
                            var finished = false
                            var lastY = down.position.y
                            try {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    change.consume()
                                    if (!change.pressed) {
                                        break
                                    }
                                    if (!started && abs(change.position.y - down.position.y) >= slop) {
                                        started = drag.start(hit, PlayerController.state.value.items)
                                    }
                                    if (started) {
                                        drag.drag(change.position.y - lastY)
                                        lastY = change.position.y
                                    }
                                }
                                if (started) {
                                    finished = true
                                    drag.finish()
                                }
                            } finally {
                                if (started && !finished) {
                                    drag.reset()
                                }
                            }
                        }
                    },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 12.dp),
            ) {
                items(items.size, key = { keys[it] }) { index ->
                    val shifting = dragFrom != null
                    val shift by animateFloatAsState(
                        targetValue = if (shifting) drag.shift(index) else 0f,
                        animationSpec = if (shifting) tween(QUEUE_SHIFT_MS) else snap(),
                        label = "queueShift",
                    )
                    QueueRow(
                        item = items[index],
                        index = index,
                        currentIndex = state.index,
                        dragEnabled = dragEnabled,
                        hidden = dragFrom == index,
                        lifted = false,
                        translation = { if (shifting) shift else 0f },
                        onRemove = {
                            removing = true
                            PlayerController.removeAt(index)
                            removingJob?.cancel()
                            removingJob = scope.launch {
                                delay(QUEUE_REMOVE_SETTLE_MS)
                                removing = false
                            }
                        },
                        modifier = if (removing) Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null) else Modifier,
                    )
                }
            }
            if (dragFrom != null && dragFrom in items.indices) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .offset { IntOffset(0, drag.overlayY().roundToInt()) }
                        .shadow(12.dp, RoundedCornerShape(8.dp)),
                ) {
                    QueueRow(
                        item = items[dragFrom],
                        index = dragFrom,
                        currentIndex = state.index,
                        dragEnabled = dragEnabled,
                        hidden = false,
                        lifted = true,
                        translation = { 0f },
                        onRemove = {},
                    )
                }
            }
        }
    }
    }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun QueueRow(
    item: PlayItem,
    index: Int,
    currentIndex: Int,
    dragEnabled: Boolean,
    hidden: Boolean,
    lifted: Boolean,
    translation: () -> Float,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val active = index == currentIndex
    val removable = !active && !lifted
    var menu by remember { mutableStateOf(false) }
    if (menu) {
        cheese.nia.player.ui.library.TrackMenu(item, onDismiss = { menu = false }, queueIndex = index)
    }
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { QUEUE_REMOVE_THRESHOLD_DP.dp.toPx() }
    var swipeX by remember { mutableFloatStateOf(0f) }
    var rowWidth by remember { mutableIntStateOf(0) }
    val currentOnRemove by rememberUpdatedState(onRemove)
    Box(
        modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = if (hidden) 0f else if (index < currentIndex && !lifted) 0.45f else 1f
                translationY = translation()
            }
            .onSizeChanged { rowWidth = it.width }
            .pointerInput(removable) {
                if (!removable) {
                    return@pointerInput
                }
                detectAxisDrag(
                    horizontal = true,
                    onDrag = { swipeX += it },
                    onEnd = {
                        val start = swipeX
                        if (abs(start) >= threshold) {
                            val end = if (start > 0f) rowWidth.toFloat() else -rowWidth.toFloat()
                            scope.launch {
                                animate(start, end, animationSpec = tween(QUEUE_REMOVE_OUT_MS)) { v, _ -> swipeX = v }
                                currentOnRemove()
                                delay(QUEUE_REMOVE_SETTLE_MS)
                                swipeX = 0f
                            }
                        } else {
                            scope.launch {
                                animate(start, 0f, animationSpec = tween(QUEUE_REMOVE_BACK_MS)) { v, _ -> swipeX = v }
                            }
                        }
                    },
                )
            },
    ) {
        if (swipeX != 0f) {
            val armed = abs(swipeX) >= threshold
            Box(
                Modifier
                    .matchParentSize()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (armed) Danger else Danger.copy(alpha = 0.25f))
                    .padding(horizontal = 20.dp),
                contentAlignment = if (swipeX > 0f) Alignment.CenterStart else Alignment.CenterEnd,
            ) {
                PIcon("trash", 20.dp, if (armed) Base else Danger)
            }
        }
        QueueRowContent(item, active, dragEnabled, lifted, swipeX, onClick = { PlayerController.playAt(index) }, onLongClick = { menu = true })
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun QueueRowContent(
    item: PlayItem,
    active: Boolean,
    dragEnabled: Boolean,
    lifted: Boolean,
    swipeX: Float,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { translationX = swipeX }
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    lifted || swipeX != 0f -> Surface
                    active -> AccentSoft
                    else -> Color.Transparent
                },
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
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
        if (active) {
            Box(
                Modifier
                    .padding(end = 10.dp)
                    .size(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Accent),
            )
        }
        Text(
            text = formatDuration(item.duration).let { if (it == "—") "" else it },
            color = TextFaint,
            fontSize = 13.sp,
            fontFamily = MonoFont,
        )
        Box(
            Modifier
                .padding(start = 8.dp)
                .width(28.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (dragEnabled) {
                PIcon("grip", 18.dp, if (lifted) TextPrimary else TextFaint)
            }
        }
    }
}
