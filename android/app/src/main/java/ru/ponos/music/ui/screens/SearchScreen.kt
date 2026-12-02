package ru.ponos.music.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.SourceMode
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.SearchResponse
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.ui.components.EmptyView
import ru.ponos.music.ui.components.ErrorView
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.components.SectionHeader
import ru.ponos.music.ui.components.TrackRow

data class LocalSearchResult(
    val tracks: List<LocalDb.LocalTrack>,
    val albums: List<LocalDb.LocalAlbum>,
    val artists: List<LocalDb.LocalArtist>,
)

@Composable
fun SearchScreen() {
    var query by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var remote by remember { mutableStateOf<SearchResponse?>(null) }
    var local by remember { mutableStateOf<LocalSearchResult?>(null) }

    fun submit(text: String) {
        if (text.isBlank()) {
            remote = null
            local = null
            submitted = ""
            return
        }
        submitted = text
        loading = true
        error = null
        remote = null
        local = null
    }

    LaunchedEffect(submitted) {
        if (submitted.isBlank()) return@LaunchedEffect
        try {
            val result = withContext(Dispatchers.IO) {
                if (App.sourceMode == SourceMode.LOCAL) {
                    val tracks = App.db.localTracks(submitted)
                    val albums = App.db.localAlbumsLike(submitted)
                    val artists = App.db.localArtistsLike(submitted)
                    LocalSearchResult(tracks, albums, artists)
                } else {
                    Api.search(submitted)
                }
            }
            if (App.sourceMode == SourceMode.LOCAL) {
                local = result as? LocalSearchResult
            } else {
                remote = result as? SearchResponse
            }
        } catch (e: Exception) {
            error = e.message ?: "ошибка"
        } finally {
            loading = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            placeholder = { Text("Поиск по библиотеке…") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit(query) }),
        )

        when {
            loading -> LoadingView(Modifier.fillMaxSize())
            error != null -> ErrorView(error ?: "ошибка") { submit(submitted) }
            submitted.isBlank() -> EmptyView("Введите запрос")
            App.sourceMode == SourceMode.LOCAL -> LocalSearchResults(local)
            else -> RemoteSearchResults(remote)
        }
    }
}

@Composable
private fun LocalSearchResults(result: LocalSearchResult?) {
    val r = result ?: return
    if (r.tracks.isEmpty() && r.albums.isEmpty() && r.artists.isEmpty()) {
        EmptyView("Ничего не найдено")
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        if (r.artists.isNotEmpty()) {
            item { SectionHeader("Артисты") }
            items(r.artists) { artist ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            App.navigate(NavTarget.Artist(artist.id, artist.name, artist.coverPath, local = true))
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(artist.name, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        if (r.albums.isNotEmpty()) {
            item { SectionHeader("Альбомы") }
            items(r.albums) { album ->
                AlbumCard(
                    album = AlbumItem(
                        title = album.title,
                        artist = album.artist,
                        cover = album.coverPath,
                        year = album.year,
                        trackCount = album.trackCount,
                        duration = album.duration,
                        id = album.id,
                        local = true,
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
        if (r.tracks.isNotEmpty()) {
            item { SectionHeader("Треки") }
            items(r.tracks) { track ->
                TrackRow(
                    title = track.title,
                    subtitle = "${track.artist} · ${track.album}",
                    duration = track.duration,
                    cover = track.coverPath,
                    onClick = { App.playLocalTrack(track, r.tracks) },
                )
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun RemoteSearchResults(result: SearchResponse?) {
    val r = result ?: return
    if (r.artists.isEmpty() && r.albums.isEmpty() && r.tracks.isEmpty()) {
        EmptyView("Ничего не найдено")
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        if (r.artists.isNotEmpty()) {
            item { SectionHeader("Артисты") }
            items(r.artists) { artist ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable { App.navigate(App.remoteArtistNav(artist.id, artist.name)) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(artist.name, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        if (r.albums.isNotEmpty()) {
            item { SectionHeader("Альбомы") }
            items(r.albums) { album ->
                AlbumCard(
                    album = AlbumItem(
                        title = album.title,
                        artist = album.artist,
                        cover = App.remoteAlbumCover(album.id),
                        year = album.year,
                        trackCount = album.track_count,
                        duration = album.duration,
                        id = album.id,
                        local = false,
                    ),
                    onClick = { App.navigate(App.remoteAlbumNav(album)) },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
        if (r.tracks.isNotEmpty()) {
            item { SectionHeader("Треки") }
            items(r.tracks) { track ->
                RemoteTrackRow(track = track, queue = r.tracks)
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}
