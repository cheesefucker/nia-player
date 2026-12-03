package ru.ponos.music.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.api.AlbumDetail
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.Track
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.player.PlayerController
import ru.ponos.music.ui.components.CoverImage
import ru.ponos.music.ui.components.EmptyView
import ru.ponos.music.ui.components.ErrorView
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.components.TrackRow
import ru.ponos.music.ui.components.formatDuration
import ru.ponos.music.ui.components.formatDurationShort

@Composable
fun AlbumScreen(target: NavTarget.Album) {
    if (target.local) {
        LocalAlbumContent(target)
    } else {
        RemoteAlbumContent(target)
    }
}

@Composable
private fun LocalAlbumContent(target: NavTarget.Album) {
    val tracks = remember(target.id) { App.db.localTracksByAlbum(target.id) }
    LazyColumn(Modifier.fillMaxSize()) {
        item { AlbumHeader(target.title, target.artist, target.cover, target.year, tracks.size, target.duration) }
        if (tracks.isEmpty()) {
            item { EmptyView("В альбоме нет треков") }
        } else {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(onClick = {
                        App.playLocalTrack(tracks[0], tracks)
                    }, modifier = Modifier.weight(1f)) {
                        Text("Воспроизвести")
                    }
                    Button(onClick = {
                        val shuffled = tracks.shuffled()
                        App.playLocalTrack(shuffled[0], shuffled)
                    }, modifier = Modifier.weight(1f)) {
                        Text("Случайно")
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            items(tracks) { track ->
                TrackRow(
                    title = "${track.trackNo?.let { "%02d ".format(it) } ?: ""}${track.title}",
                    subtitle = track.format?.uppercase(),
                    duration = track.duration,
                    source = track.isLocal,
                    onClick = { App.playLocalTrack(track, tracks) },
                )
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun RemoteAlbumContent(target: NavTarget.Album) {
    var generation by remember { mutableStateOf(0) }
    var detail by remember { mutableStateOf<AlbumDetail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(generation, target.id) {
        detail = null
        error = null
        try {
            detail = withContext(Dispatchers.IO) { Api.albumDetail(target.id) }
        } catch (e: Exception) {
            error = e.message ?: "ошибка"
        }
    }

    when (val d = detail) {
        null -> {
            if (error == null) LoadingView(Modifier.fillMaxSize())
            else ErrorView(error ?: "ошибка") { generation++ }
        }
        else -> {
            val tracks = d.tracks
            LazyColumn(Modifier.fillMaxSize()) {
                item { AlbumHeader(d.title, d.artist, target.cover, d.year, tracks.size, d.duration) }
                if (d.artists.isNotEmpty() && d.artists.size > 1) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Исполнители: ", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(d.artists.joinToString(", ") { it.name }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                if (tracks.isNotEmpty()) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Button(onClick = {
                                App.playTrack(tracks[0], tracks)
                            }, modifier = Modifier.weight(1f)) {
                                Text("Воспроизвести")
                            }
                            Button(onClick = {
                                val shuffled = tracks.shuffled()
                                App.playTrack(shuffled[0], shuffled)
                            }, modifier = Modifier.weight(1f)) {
                                Text("Случайно")
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    items(tracks) { track ->
                        RemoteTrackRow(track = track, queue = tracks, isCurrentQueue = true, source = false)
                    }
                } else {
                    item { EmptyView("Треки не найдены") }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
fun RemoteTrackRow(
    track: Track,
    queue: List<Track>,
    isCurrentQueue: Boolean = false,
    source: Boolean? = null,
    modifier: Modifier = Modifier,
) {
    val state by PlayerController.state.collectAsState()
    val isCurrent = isCurrentQueue && state.current?.matchesRemote(track.id) == true
    TrackRow(
        title = track.title,
        subtitle = track.artist.ifBlank { track.album.orEmpty() },
        duration = track.duration,
        cover = track.thumbnail,
        source = source,
        isCurrent = isCurrent,
        trailing = {
            if (track.video_id != null) {
                Text("YT", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
        },
        onClick = { App.playTrack(track, queue) },
        modifier = modifier,
    )
}

@Composable
fun AlbumHeader(title: String, artist: String, cover: String?, year: Int?, trackCount: Int, duration: Double) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
        CoverImage(uri = cover, modifier = Modifier.size(160.dp).align(Alignment.CenterHorizontally), radius = 14)
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(artist, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = listOfNotNull(
                year?.toString(),
                if (trackCount > 0) "$trackCount тр." else null,
                if (duration > 0) formatDuration(duration) else null,
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.tertiary,
        )
    }
}
