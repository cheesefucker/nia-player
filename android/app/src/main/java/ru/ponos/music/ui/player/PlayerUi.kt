package ru.ponos.music.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.api.Api
import ru.ponos.music.player.PlayItem
import ru.ponos.music.player.PlayerController
import ru.ponos.music.player.RepeatMode
import ru.ponos.music.player.Source
import ru.ponos.music.ui.components.PIcon
import ru.ponos.music.ui.components.formatDuration
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.Danger
import ru.ponos.music.ui.theme.Elevated
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.OnAccent
import ru.ponos.music.ui.theme.Surface1
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary
import java.util.Locale
import ru.ponos.music.i18n.tr
import ru.ponos.music.i18n.trf
import ru.ponos.music.i18n.trm

private const val IDLE_PROGRESS_MS = 1000L

class Progress(val positionMs: Long, val durationMs: Long) {
    val fraction: Float
        get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

@Composable
fun rememberProgress(intervalMs: Long = 200L): State<Progress> {
    return produceState(Progress(PlayerController.positionMs(), PlayerController.durationMs())) {
        while (true) {
            val next = Progress(PlayerController.positionMs(), PlayerController.durationMs())
            if (next.positionMs != value.positionMs || next.durationMs != value.durationMs) {
                value = next
            }
            delay(if (PlayerController.state.value.isPlaying) intervalMs else IDLE_PROGRESS_MS)
        }
    }
}

@Composable
fun CoverTheme(url: String?, priority: Int) {
    DisposableEffect(url, priority) {
        val handle = App.requestTheme(url, priority)
        onDispose {
            App.releaseTheme(handle)
        }
    }
}

fun formatTime(ms: Long): String {
    return formatDuration(ms / 1000.0).let { if (it == "—") "0:00" else it }
}

@Composable
fun SeekBar(modifier: Modifier = Modifier) {
    val progress = rememberProgress(100L)
    var width by remember { mutableFloatStateOf(1f) }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val duration by remember { derivedStateOf { progress.value.durationMs } }
    val positionText by remember {
        derivedStateOf {
            val ms = if (dragging) (dragFraction * progress.value.durationMs).toLong() else progress.value.positionMs
            formatTime(ms)
        }
    }
    val durationText by remember { derivedStateOf { formatTime(progress.value.durationMs) } }
    val track = Surface1
    val fill = Accent
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TimeLabel(positionText)
        Box(
            Modifier
                .weight(1f)
                .height(28.dp)
                .padding(horizontal = 10.dp)
                .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(duration) {
                    detectTapGestures { offset ->
                        if (duration > 0) {
                            PlayerController.seekTo(((offset.x / width).coerceIn(0f, 1f) * duration).toLong())
                        }
                    }
                }
                .pointerInput(duration) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            dragging = true
                            dragFraction = (offset.x / width).coerceIn(0f, 1f)
                        },
                        onDragEnd = {
                            dragging = false
                            if (duration > 0) {
                                PlayerController.seekTo((dragFraction * duration).toLong())
                            }
                        },
                        onDragCancel = { dragging = false },
                        onHorizontalDrag = { change, amount ->
                            change.consume()
                            dragFraction = (dragFraction + amount / width).coerceIn(0f, 1f)
                        },
                    )
                }
                .graphicsLayer()
                .drawBehind {
                    val fraction = if (dragging) dragFraction else progress.value.fraction
                    val barHeight = 4.dp.toPx()
                    val top = (size.height - barHeight) / 2f
                    val radius = CornerRadius(barHeight / 2f)
                    drawRoundRect(track, Offset(0f, top), Size(size.width, barHeight), radius)
                    drawRoundRect(fill, Offset(0f, top), Size(size.width * fraction, barHeight), radius)
                    if (dragging) {
                        drawCircle(fill, 7.dp.toPx(), Offset(size.width * fraction, size.height / 2f))
                    }
                },
        )
        TimeLabel(durationText)
    }
}

@Composable
private fun TimeLabel(text: String) {
    Text(
        text = text,
        color = TextFaint,
        fontSize = 13.sp,
        fontFamily = MonoFont,
        textAlign = TextAlign.Center,
        modifier = Modifier.widthIn(min = 40.dp),
    )
}

@Composable
fun RoundIconButton(
    icon: String,
    onClick: () -> Unit,
    size: Dp = 44.dp,
    iconSize: Dp = 22.dp,
    tint: Color = TextPrimary,
    background: Color = Color.Transparent,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(background)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        PIcon(icon, iconSize, tint)
    }
}

@Composable
fun Controls(large: Boolean, modifier: Modifier = Modifier) {
    val state by PlayerController.state.collectAsState()
    val side = if (large) 22.dp else 18.dp
    val skip = if (large) 30.dp else 22.dp
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(if (large) 18.dp else 10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundIconButton(
            icon = "shuffle",
            onClick = { PlayerController.toggleShuffle() },
            size = 48.dp,
            iconSize = side,
            tint = if (state.shuffle) Accent else TextFaint,
        )
        RoundIconButton("prev", { PlayerController.previous() }, size = 52.dp, iconSize = skip)
        Box(
            Modifier
                .size(if (large) 72.dp else 42.dp)
                .clip(CircleShape)
                .background(Accent)
                .clickable { PlayerController.toggle() },
            contentAlignment = Alignment.Center,
        ) {
            PIcon(if (state.isPlaying) "pause" else "play", if (large) 32.dp else 22.dp, OnAccent)
        }
        RoundIconButton("next", { PlayerController.next() }, size = 52.dp, iconSize = skip)
        Box(contentAlignment = Alignment.TopEnd) {
            RoundIconButton(
                icon = "repeat",
                onClick = { PlayerController.cycleRepeat() },
                size = 48.dp,
                iconSize = side,
                tint = if (state.repeat != RepeatMode.OFF) Accent else TextFaint,
            )
            if (state.repeat == RepeatMode.ONE) {
                Box(
                    Modifier
                        .padding(top = 6.dp, end = 6.dp)
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(Accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("1", color = OnAccent, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont)
                }
            }
        }
    }
}

class AlbumInfo(val trackCount: Int, val position: Int, val year: Int?)

@Composable
fun rememberAlbumInfo(item: PlayItem): AlbumInfo? {
    val state = produceState<AlbumInfo?>(null, item.key) {
        value = withContext(Dispatchers.IO) {
            try {
                val remoteAlbum = item.albumId
                val localAlbum = item.localAlbumId
                if (item.source != Source.YOUTUBE && item.source != Source.PEER && remoteAlbum != null && item.localId == null) {
                    val album = Api.albumDetail(remoteAlbum)
                    val position = album.tracks.indexOfFirst { it.id == item.remoteId } + 1
                    AlbumInfo(album.track_count, position, album.year)
                } else if (localAlbum != null) {
                    val tracks = App.db.localTracksByAlbum(localAlbum)
                    val position = tracks.indexOfFirst { it.id == item.localId } + 1
                    AlbumInfo(tracks.size, position, tracks.firstOrNull()?.year)
                } else {
                    null
                }
            } catch (e: Exception) {
                null
            }
        }
    }
    return state.value
}

@Composable
fun TrackMeta(item: PlayItem, onNavigate: () -> Unit, modifier: Modifier = Modifier) {
    val info = rememberAlbumInfo(item)
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Row(Modifier.weight(1f).height(IntrinsicSize.Min)) {
            Box(Modifier.width(2.dp).fillMaxHeight().background(Accent))
            Column(Modifier.padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (info != null && info.position > 0) {
                        Text(
                            text = String.format(Locale.US, "%02d/%02d", info.position, info.trackCount),
                            color = OnAccent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = MonoFont,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Accent)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        text = item.qualityParts().joinToString(" · ").uppercase(Locale.ROOT),
                        color = TextFaint,
                        fontSize = 12.sp,
                        letterSpacing = 0.5.sp,
                        fontFamily = MonoFont,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = item.title.uppercase(),
                    color = TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = MonoFont,
                    lineHeight = 22.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Credits(item, info?.year ?: item.year, onNavigate)
            }
        }
        TrackActions(item)
    }
}

@Composable
private fun Credits(item: PlayItem, year: Int?, onNavigate: () -> Unit) {
    val muted = TextFaint
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = item.artist.uppercase(),
            color = TextPrimary,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
            fontFamily = MonoFont,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f, fill = false)
                .clickable(enabled = artistTarget(item) != null) {
                    val target = artistTarget(item)
                    if (target != null) {
                        onNavigate()
                        App.navigate(target)
                    }
                },
        )
        val album = item.album
        if (!album.isNullOrBlank()) {
            Slash()
            Text(
                text = album.uppercase(),
                color = muted,
                fontSize = 13.sp,
                fontFamily = MonoFont,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .clickable(enabled = albumTarget(item) != null) {
                        val target = albumTarget(item)
                        if (target != null) {
                            onNavigate()
                            App.navigate(target)
                        }
                    },
            )
        }
        if (year != null && year > 0) {
            Slash()
            Text(year.toString(), color = muted, fontSize = 13.sp, fontFamily = MonoFont, maxLines = 1)
        }
    }
}

@Composable
private fun Slash() {
    Text("/", color = Accent.copy(alpha = 0.7f), fontSize = 13.sp, fontFamily = MonoFont)
}

private fun albumTarget(item: PlayItem): NavTarget? {
    val local = item.localAlbumId
    if (local != null) {
        return NavTarget.Album(id = local, title = item.album.orEmpty(), artist = item.artist, cover = item.cover, local = true)
    }
    val peerUrl = item.peerUrl
    if (item.isPeer && peerUrl != null) {
        val remote = item.albumId
        if (remote != null) {
            return NavTarget.PeerAlbum(
                id = remote,
                title = item.album.orEmpty(),
                artist = item.artist,
                cover = item.cover,
                peerUrl = peerUrl,
                peerName = item.peerName.orEmpty(),
            )
        }
        return null
    }
    val remote = item.albumId
    if (remote != null && item.source != Source.YOUTUBE) {
        return NavTarget.Album(id = remote, title = item.album.orEmpty(), artist = item.artist, cover = item.cover)
    }
    return null
}

private fun artistTarget(item: PlayItem): NavTarget? {
    val local = item.localArtistId
    if (local != null) {
        return NavTarget.Artist(id = local, name = item.artist, local = true)
    }
    if (item.isPeer) {
        return null
    }
    val remote = item.artistId
    if (remote != null && item.source != Source.YOUTUBE) {
        return NavTarget.Artist(id = remote, name = item.artist)
    }
    return null
}

@Composable
fun TrackActions(item: PlayItem, subtle: Boolean = false) {
    val state by PlayerController.state.collectAsState()
    var saved by remember(item.key) { mutableStateOf(false) }
    var saveError by remember(item.key) { mutableStateOf<String?>(null) }
    val background = if (subtle) Color.Transparent else TextPrimary.copy(alpha = 0.08f)
    val idle = if (subtle) TextPrimary.copy(alpha = 0.3f) else TextPrimary
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!item.isPeer) {
            RoundIconButton(
                icon = "radio",
                onClick = { PlayerController.startRadio(item) },
                background = background,
                enabled = !state.radioLoading,
                tint = if (state.radioLoading) TextFaint else idle,
            )
        }
        if (item.isYoutube) {
            RoundIconButton(
                icon = if (saved) "check" else "download",
                onClick = {
                    PlayerController.saveToLibrary(item) { error ->
                        saveError = error
                        saved = error == null
                    }
                },
                background = background,
                enabled = !saved,
                tint = if (saved) Accent else if (saveError != null) Danger else idle,
            )
        }
    }
}

@Composable
fun YtBadge() {
    Text(
        text = "YT",
        color = Color(0xFFFF5A5A),
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = MonoFont,
        modifier = Modifier
            .padding(end = 6.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(Color(0x33FF5A5A))
            .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

@Composable
fun RadioToast(modifier: Modifier = Modifier) {
    val state by PlayerController.state.collectAsState()
    val text = when {
        state.radioLoading -> tr("Собираю радио…")
        state.radioError != null -> trf("Радио: {}", trm(state.radioError))
        else -> null
    }
    if (text == null) {
        return
    }
    Text(
        text = text,
        color = if (state.radioError != null) Danger else TextPrimary,
        fontSize = 14.sp,
        fontFamily = MonoFont,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Elevated)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}
