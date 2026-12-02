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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.SourceMode
import ru.ponos.music.data.api.Album
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.ui.components.CoverImage
import ru.ponos.music.ui.components.EmptyView
import ru.ponos.music.ui.components.ErrorView
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.components.formatDuration

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlbumsScreen() {
    var generation by remember { mutableStateOf(0) }
    var albums by remember { mutableStateOf<List<AlbumItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(generation, App.sourceMode) {
        albums = null
        error = null
        try {
            albums = withContext(Dispatchers.IO) {
                if (App.sourceMode == SourceMode.LOCAL) {
                    App.db.localAlbums().map { AlbumItem(it.title, it.artist, it.coverPath, it.year, it.trackCount, it.duration, it.id, true) }
                } else {
                    Api.albums(limit = 5000).map { AlbumItem(it.title, it.artist, App.remoteAlbumCover(it.id), it.year, it.track_count, it.duration, it.id, false) }
                }
            }
        } catch (e: Exception) {
            error = e.message ?: "ошибка"
        }
    }

    when (val list = albums) {
        null -> {
            LazyColumn(Modifier.fillMaxSize()) {
                if (error == null) {
                    item { LoadingView(Modifier.fillMaxWidth().padding(vertical = 48.dp)) }
                } else {
                    item { ErrorView(error ?: "ошибка") { generation++ } }
                }
            }
        }
        else -> {
            if (list.isEmpty()) {
                EmptyView(if (App.sourceMode == SourceMode.LOCAL) "Альбомов пока нет" else "Альбомы не найдены")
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
                                App.navigate(
                                    NavTarget.Album(
                                        id = album.id,
                                        title = album.title,
                                        artist = album.artist,
                                        cover = album.cover,
                                        year = album.year,
                                        trackCount = album.trackCount,
                                        duration = album.duration,
                                        local = album.local,
                                    )
                                )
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
    val id: Long,
    val local: Boolean,
)

@Composable
fun AlbumCard(album: AlbumItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier = modifier.clickable(onClick = onClick).padding(6.dp)) {
        CoverImage(uri = album.cover, modifier = Modifier.fillMaxWidth().height(120.dp), radius = 12)
        Spacer(Modifier.height(6.dp))
        Text(album.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
