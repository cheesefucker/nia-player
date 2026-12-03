package ru.ponos.music.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import ru.ponos.music.ui.components.SourceBadges
import ru.ponos.music.ui.components.EmptyView
import ru.ponos.music.ui.components.ErrorView
import ru.ponos.music.ui.components.LoadingView

class ArtistItem(
    val name: String,
    val albumCount: Int,
    val cover: String?,
    val localId: Long?,
    val remoteId: Long?,
    val hasLocal: Boolean,
    val hasRemote: Boolean,
)

@Composable
fun ArtistsScreen() {
    var generation by remember { mutableStateOf(0) }
    val libraryTick by App.libraryTick
    val scanActive by App.scanState
    var artists by remember { mutableStateOf<List<ArtistItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(generation, libraryTick) {
        artists = null
        error = null
        try {
            artists = withContext(Dispatchers.IO) {
                val localArtists = App.db.localArtists().map { ArtistItem(
                    name = it.name,
                    albumCount = it.albumCount,
                    cover = it.coverPath,
                    localId = it.id,
                    remoteId = null,
                    hasLocal = true,
                    hasRemote = false,
                ) }
                val localArtistKeys = localArtists.map { LibraryBuilder.artistMergeKey(it.name) }.toSet()
                val remoteArtists = try {
                    Api.artists()
                        .filter { LibraryBuilder.artistMergeKey(it.name) !in localArtistKeys }
                        .map { ArtistItem(
                            name = it.name,
                            albumCount = it.album_count,
                            cover = null,
                            localId = null,
                            remoteId = it.id,
                            hasLocal = false,
                            hasRemote = true,
                        ) }
                } catch (e: Exception) {
                    emptyList()
                }
                (localArtists + remoteArtists).sortedBy { it.name.lowercase() }
            }
        } catch (e: Exception) {
            error = e.message ?: "ошибка"
        }
    }

    when (val list = artists) {
        null -> {
            if (error == null) {
                if (scanActive != null) EmptyView("Сканируем локальную музыку…")
                else LoadingView(Modifier.fillMaxSize())
            } else {
                ErrorView(error ?: "ошибка") { generation++ }
            }
        }
        else -> {
            if (list.isEmpty()) {
                EmptyView("Артисты не найдены")
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    item {
                        Text(
                            text = "${list.size} ${plural(list.size, "артист", "артиста", "артистов")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                        )
                    }
                    items(list) { artist ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (artist.hasLocal && artist.localId != null) {
                                        App.navigate(
                                            NavTarget.Artist(
                                                id = artist.localId,
                                                name = artist.name,
                                                cover = artist.cover,
                                                local = true,
                                            )
                                        )
                                    } else if (artist.remoteId != null) {
                                        App.navigate(
                                            NavTarget.Artist(
                                                id = artist.remoteId,
                                                name = artist.name,
                                                cover = artist.cover,
                                                local = false,
                                            )
                                        )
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
                            if (artist.albumCount > 0) {
                                Text(
                                    text = "${artist.albumCount} ${plural(artist.albumCount, "альбом", "альбома", "альбомов")}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
}
