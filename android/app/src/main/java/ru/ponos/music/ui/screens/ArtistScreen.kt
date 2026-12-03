package ru.ponos.music.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.api.Album
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.ArtistDetail
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.ui.components.EmptyView
import ru.ponos.music.ui.components.ErrorView
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.components.SectionHeader

@Composable
fun ArtistScreen(target: NavTarget.Artist) {
    if (target.local) {
        LocalArtistContent(target)
    } else {
        RemoteArtistContent(target)
    }
}

@Composable
private fun LocalArtistContent(target: NavTarget.Artist) {
    val albums = remember(target.id) { App.db.localAlbumsByArtist(target.id, withFeatures = true) }
    val tracks = remember(target.id) { App.db.localTracksByArtist(target.id, withFeatures = true) }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
                Text(target.name, style = MaterialTheme.typography.headlineMedium)
                Text(
                    text = "${albums.size} ${plural(albums.size, "альбом", "альбома", "альбомов")} · ${tracks.size} ${plural(tracks.size, "трек", "трека", "треков")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (albums.isNotEmpty()) {
            item { SectionHeader("Альбомы") }
            items(albums) { album ->
                AlbumCard(
                    album = AlbumItem(
                        title = album.title,
                        artist = album.artist,
                        cover = album.coverPath,
                        year = album.year,
                        trackCount = album.trackCount,
                        duration = album.duration,
                        localId = album.id,
                        remoteId = null,
                        hasLocal = true,
                        hasRemote = false,
                    ),
                    onClick = {
                        App.navigate(
                            NavTarget.Album(
                                id = album.id,
                                title = album.title,
                                artist = album.artist,
                                cover = album.coverPath,
                                year = album.year,
                                trackCount = album.trackCount,
                                duration = album.duration,
                                local = true,
                            )
                        )
                    },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
        if (tracks.isNotEmpty()) {
            item { SectionHeader("Все треки") }
            items(tracks) { track ->
                ru.ponos.music.ui.components.TrackRow(
                    title = track.title,
                    subtitle = track.album,
                    duration = track.duration,
                    cover = track.coverPath,
                    source = track.isLocal,
                    onClick = { App.playLocalTrack(track, tracks) },
                )
            }
        }
        if (albums.isEmpty() && tracks.isEmpty()) {
            item { EmptyView("Нет данных об артисте") }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun RemoteArtistContent(target: NavTarget.Artist) {
    var generation by remember { mutableStateOf(0) }
    var detail by remember { mutableStateOf<ArtistDetail?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(generation, target.id) {
        detail = null
        error = null
        try {
            detail = withContext(Dispatchers.IO) { Api.artistDetail(target.id) }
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
            LazyColumn(Modifier.fillMaxSize()) {
                item {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
                        Text(d.name, style = MaterialTheme.typography.headlineMedium)
                        Text(
                            text = "${d.albums.size} ${plural(d.albums.size, "альбом", "альбома", "альбомов")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (d.albums.isNotEmpty()) {
                    item { SectionHeader("Альбомы") }
                    items(d.albums) { album ->
                        AlbumCard(
                            album = AlbumItem(
                                title = album.title,
                                artist = album.artist,
                                cover = App.remoteAlbumCover(album.id),
                                year = album.year,
                                trackCount = album.track_count,
                                duration = album.duration,
                                localId = null,
                                remoteId = album.id,
                                hasLocal = false,
                                hasRemote = true,
                            ),
                            onClick = { App.navigate(App.remoteAlbumNav(album)) },
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                }
                if (d.appears_on.isNotEmpty()) {
                    item { SectionHeader("Совместные работы") }
                    items(d.appears_on) { album ->
                        AlbumCard(
                            album = AlbumItem(
                                title = album.title,
                                artist = album.artist,
                                cover = App.remoteAlbumCover(album.id),
                                year = album.year,
                                trackCount = album.track_count,
                                duration = album.duration,
                                localId = null,
                                remoteId = album.id,
                                hasLocal = false,
                                hasRemote = true,
                            ),
                            onClick = { App.navigate(App.remoteAlbumNav(album)) },
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}
