package ru.ponos.music.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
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
import ru.ponos.music.data.api.Api
import ru.ponos.music.ui.components.CoverImage
import ru.ponos.music.ui.components.EmptyView
import ru.ponos.music.ui.components.ErrorView
import ru.ponos.music.ui.components.LoadingView

class ArtistItem(
    val id: Long,
    val name: String,
    val albumCount: Int,
    val cover: String?,
    val local: Boolean,
)

@Composable
fun ArtistsScreen() {
    var generation by remember { mutableStateOf(0) }
    var artists by remember { mutableStateOf<List<ArtistItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(generation, App.sourceMode) {
        artists = null
        error = null
        try {
            artists = withContext(Dispatchers.IO) {
                if (App.sourceMode == SourceMode.LOCAL) {
                    App.db.localArtists().map { ArtistItem(it.id, it.name, it.albumCount, it.coverPath, true) }
                } else {
                    Api.artists().map { ArtistItem(it.id, it.name, it.album_count, null, false) }
                }
            }
        } catch (e: Exception) {
            error = e.message ?: "ошибка"
        }
    }

    when (val list = artists) {
        null -> {
            if (error == null) LoadingView(Modifier.fillMaxSize())
            else ErrorView(error ?: "ошибка") { generation++ }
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
                                    App.navigate(
                                        NavTarget.Artist(
                                            id = artist.id,
                                            name = artist.name,
                                            cover = artist.cover,
                                            local = artist.local,
                                        )
                                    )
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Text(artist.name, style = MaterialTheme.typography.titleMedium)
                            if (artist.local && artist.albumCount > 0) {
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
