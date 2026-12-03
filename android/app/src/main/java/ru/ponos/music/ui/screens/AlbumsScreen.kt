package ru.ponos.music.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.db.LibraryBuilder
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.ui.components.CoverImage
import ru.ponos.music.ui.components.SourceBadges
import ru.ponos.music.ui.components.EmptyView
import ru.ponos.music.ui.components.ErrorView
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.components.formatDuration

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlbumsScreen() {
    var generation by remember { mutableStateOf(0) }
    val libraryTick by App.libraryTick
    val scanActive by App.scanState
    var albums by remember { mutableStateOf<List<AlbumItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(generation, libraryTick) {
        albums = null
        error = null
        try {
            albums = withContext(Dispatchers.IO) {
                val localAlbums = App.db.localAlbums()
                val remoteAll = try {
                    Api.albums(limit = 5000)
                } catch (e: Exception) {
                    emptyList()
                }
                val remoteCoverByKey = HashMap<String, String>()
                for (remote in remoteAll) {
                    remoteCoverByKey[LibraryBuilder.albumMergeKey(remote.artist, remote.title)] = App.remoteAlbumCover(remote.id)
                }
                val localItems = localAlbums.map { AlbumItem(
                    title = it.title,
                    artist = it.artist,
                    cover = it.coverPath ?: remoteCoverByKey[LibraryBuilder.albumMergeKey(it.artist, it.title)],
                    year = it.year,
                    trackCount = it.trackCount,
                    duration = it.duration,
                    localId = it.id,
                    remoteId = null,
                    hasLocal = it.hasLocal,
                    hasRemote = it.hasRemote,
                ) }
                val localMergeKeys = localItems.map { LibraryBuilder.albumMergeKey(it.artist, it.title) }.toSet()
                val remoteAlbums = remoteAll
                    .filter { LibraryBuilder.albumMergeKey(it.artist, it.title) !in localMergeKeys }
                    .map { AlbumItem(
                        title = it.title,
                        artist = it.artist,
                        cover = App.remoteAlbumCover(it.id),
                        year = it.year,
                        trackCount = it.track_count,
                        duration = it.duration,
                        localId = null,
                        remoteId = it.id,
                        hasLocal = false,
                        hasRemote = true,
                    ) }
                (localItems + remoteAlbums).sortedBy { it.title.lowercase() }
            }
        } catch (e: Exception) {
            error = e.message ?: "ошибка"
        }
    }

    when (val list = albums) {
        null -> {
            if (error == null && scanActive != null) {
                EmptyView("Сканируем локальную музыку…")
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    if (error == null) {
                        item { LoadingView(Modifier.fillMaxWidth().padding(vertical = 48.dp)) }
                    } else {
                        item { ErrorView(error ?: "ошибка") { generation++ } }
                    }
                }
            }
        }
        else -> {
            if (list.isEmpty()) {
                EmptyView("Альбомы не найдены")
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    item {
                        Text(
                            text = "${list.size} ${plural(list.size, "альбом", "альбома", "альбомов")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                    items(list) { album ->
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
                                        NavTarget.Album(
                                            id = album.remoteId,
                                            title = album.title,
                                            artist = album.artist,
                                            cover = album.cover,
                                            year = album.year,
                                            trackCount = album.trackCount,
                                            duration = album.duration,
                                            local = false,
                                        )
                                    )
                                }
                            },
                        )
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
}

class AlbumItem(
    val title: String,
    val artist: String,
    val cover: String?,
    val year: Int?,
    val trackCount: Int,
    val duration: Double,
    val localId: Long?,
    val remoteId: Long?,
    val hasLocal: Boolean,
    val hasRemote: Boolean,
)

@Composable
fun AlbumCard(album: AlbumItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier.clickable(onClick = onClick).padding(6.dp)) {
        CoverImage(uri = album.cover, modifier = Modifier.fillMaxWidth().height(120.dp), radius = 12)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                album.title,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            SourceBadges(hasLocal = album.hasLocal, hasRemote = album.hasRemote, modifier = Modifier.padding(start = 6.dp))
        }
        Text(album.artist, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            text = listOfNotNull(
                album.year?.toString(),
                if (album.trackCount > 0) album.trackCount.toString() else null,
                if (album.duration > 0) formatDuration(album.duration) else null,
            ).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.tertiary,
        )
    }
}

fun plural(count: Int, one: String, few: String, many: String): String {
    val mod10 = count % 10
    val mod100 = count % 100
    return when {
        mod10 == 1 && mod100 != 11 -> one
        mod10 in 2..4 && (mod100 !in 12..14) -> few
        else -> many
    }
}
