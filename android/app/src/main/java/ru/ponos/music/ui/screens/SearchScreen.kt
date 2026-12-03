package ru.ponos.music.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.api.Album
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.SearchResponse
import ru.ponos.music.data.db.LibraryBuilder
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.ui.components.EmptyView
import ru.ponos.music.ui.components.ErrorView
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.components.SectionHeader
import ru.ponos.music.ui.components.SourceBadges
import ru.ponos.music.ui.components.TrackRow

data class SearchResults(
    val localTracks: List<LocalDb.LocalTrack>,
    val localAlbums: List<LocalDb.LocalAlbum>,
    val localArtists: List<LocalDb.LocalArtist>,
    val remote: SearchResponse?,
)

@Composable
fun SearchScreen() {
    val libraryTick by App.libraryTick
    var query by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<SearchResults?>(null) }

    fun submit(text: String) {
        if (text.isBlank()) {
            results = null
            submitted = ""
            return
        }
        submitted = text
        loading = true
        error = null
        results = null
    }

    LaunchedEffect(submitted, libraryTick) {
        if (submitted.isBlank()) return@LaunchedEffect
        try {
            results = withContext(Dispatchers.IO) {
                val localTracks = App.db.localTracks(submitted)
                val localAlbums = App.db.localAlbumsLike(submitted)
                val localArtists = App.db.localArtistsLike(submitted)
                val remote = try {
                    Api.search(submitted)
                } catch (e: Exception) {
                    null
                }
                SearchResults(localTracks, localAlbums, localArtists, remote)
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
            results != null -> SearchResultsView(results)
        }
    }
}

private data class SearchArtist(
    val name: String,
    val cover: String?,
    val localId: Long?,
    val remoteId: Long?,
    val hasLocal: Boolean,
    val hasRemote: Boolean,
)

@Composable
private fun SearchResultsView(result: SearchResults?) {
    val r = result ?: return
    val remote = r.remote
    val localArtistKeys = r.localArtists.map { LibraryBuilder.artistMergeKey(it.name) }.toSet()
    val artists = r.localArtists.map { SearchArtist(it.name, it.coverPath, it.id, null, true, false) } +
        (remote?.artists
            ?.filter { LibraryBuilder.artistMergeKey(it.name) !in localArtistKeys }
            ?.map { SearchArtist(it.name, null, null, it.id, false, true) }
            ?: emptyList())
    val remoteCoverByKey = remote?.albums?.associateBy { LibraryBuilder.albumMergeKey(it.artist, it.title) } ?: emptyMap()
    val localMergeKeys = r.localAlbums.map { LibraryBuilder.albumMergeKey(it.artist, it.title) }.toSet()
    val albums = r.localAlbums.map {
        val cover = it.coverPath ?: remoteCoverByKey[LibraryBuilder.albumMergeKey(it.artist, it.title)]?.let { matched -> App.remoteAlbumCover(matched.id) }
        AlbumItem(it.title, it.artist, cover, it.year, it.trackCount, it.duration, it.id, null, it.hasLocal, it.hasRemote)
    } + (remote?.albums
        ?.filter { LibraryBuilder.albumMergeKey(it.artist, it.title) !in localMergeKeys }
        ?.map { AlbumItem(it.title, it.artist, App.remoteAlbumCover(it.id), it.year, it.track_count, it.duration, null, it.id, false, true) }
        ?: emptyList())
    val pulledRemoteIds = r.localTracks.mapNotNull { it.remoteId }.toSet()
    val remoteTracks = remote?.tracks?.filter { it.id !in pulledRemoteIds } ?: emptyList()
    if (artists.isEmpty() && albums.isEmpty() && r.localTracks.isEmpty() && remoteTracks.isEmpty()) {
        EmptyView("Ничего не найдено")
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        if (artists.isNotEmpty()) {
            item { SectionHeader("Артисты") }
            items(artists) { artist ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (artist.hasLocal && artist.localId != null) {
                                App.navigate(NavTarget.Artist(artist.localId, artist.name, artist.cover, local = true))
                            } else if (artist.remoteId != null) {
                                App.navigate(App.remoteArtistNav(artist.remoteId, artist.name))
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            artist.name,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        SourceBadges(hasLocal = artist.hasLocal, hasRemote = artist.hasRemote, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
        if (albums.isNotEmpty()) {
            item { SectionHeader("Альбомы") }
            items(albums) { album ->
                AlbumCard(
                    album = album,
                    onClick = {
                        if (album.hasLocal && album.localId != null) {
                            App.navigate(
                                NavTarget.Album(
                                    id = album.localId,
                                    title = album.title,
                                    artist = album.artist,
                                    cover = album.cover,
                                    year = album.year,
                                    trackCount = album.trackCount,
                                    duration = album.duration,
                                    local = true,
                                )
                            )
                        } else if (album.remoteId != null) {
                            App.navigate(
                                App.remoteAlbumNav(
                                    Album(
                                        id = album.remoteId,
                                        title = album.title,
                                        artist = album.artist,
                                        year = album.year,
                                        track_count = album.trackCount,
                                        duration = album.duration,
                                    )
                                )
                            )
                        }
                    },
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
        if (r.localTracks.isNotEmpty()) {
            item { SectionHeader("Треки") }
            items(r.localTracks) { track ->
                TrackRow(
                    title = track.title,
                    subtitle = "${track.artist} · ${track.album}",
                    duration = track.duration,
                    cover = track.coverPath,
                    source = track.isLocal,
                    onClick = { App.playLocalTrack(track, r.localTracks) },
                )
            }
        }
        if (remoteTracks.isNotEmpty()) {
            item { SectionHeader("Треки с ПК") }
            items(remoteTracks) { track ->
                RemoteTrackRow(track = track, queue = remoteTracks, source = false)
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}
