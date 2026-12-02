package ru.ponos.music.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.SourceMode
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.player.PlayerController
import ru.ponos.music.ui.components.CoverImage
import ru.ponos.music.ui.components.EmptyView
import ru.ponos.music.ui.components.ErrorView
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.components.SectionHeader
import ru.ponos.music.ui.components.TrackRow
import ru.ponos.music.ui.components.formatBytes
import ru.ponos.music.ui.components.formatDuration

sealed class HomeData {
    class LocalHome(
        val tracks: Int,
        val size: Long,
        val duration: Double,
        val albumCount: Int,
        val recent: List<LocalDb.LocalTrack>,
        val albumPreview: List<LocalDb.LocalAlbum>,
    ) : HomeData()

    class RemoteHome(
        val stats: ru.ponos.music.data.api.Stats,
        val newAlbums: List<ru.ponos.music.data.api.Album>,
        val random: List<ru.ponos.music.data.api.Track>,
    ) : HomeData()
}

@Composable
fun HomeScreen() {
    var generation by remember { mutableStateOf(0) }
    var data by remember { mutableStateOf<HomeData?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(generation, App.sourceMode) {
        data = null
        error = null
        try {
            data = withContext(Dispatchers.IO) {
                if (App.sourceMode == SourceMode.LOCAL) {
                    val stats = App.db.localStats()
                    val albums = App.db.localAlbums()
                    val recent = App.db.localTracksRecent(10)
                    HomeData.LocalHome(
                        tracks = stats.tracks,
                        size = stats.size,
                        duration = stats.duration,
                        albumCount = albums.size,
                        recent = recent,
                        albumPreview = albums.take(6),
                    )
                } else {
                    val stats = Api.stats()
                    val newAlbums = Api.albums(limit = 6)
                    val random = Api.randomTracks(limit = 50)
                    HomeData.RemoteHome(stats, newAlbums, random)
                }
            }
        } catch (e: Exception) {
            error = e.message ?: "ошибка"
        }
    }

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "ПонOS",
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (App.sourceMode == SourceMode.LOCAL) "библиотека телефона" else "библиотека ПК",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        when (val d = data) {
            null -> {
                if (error == null) {
                    item { LoadingView(Modifier.fillMaxWidth().padding(vertical = 48.dp)) }
                } else {
                    item { ErrorView(error ?: "ошибка") { generation++ } }
                }
            }

            is HomeData.LocalHome -> {
                item {
                    StatsCard(
                        labels = arrayOf("треков", "альбомов", "размер", "длительность"),
                        values = arrayOf(
                            d.tracks.toString(),
                            d.albumCount.toString(),
                            formatBytes(d.size),
                            formatDuration(d.duration),
                        ),
                    )
                }
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Button(onClick = {
                            val all = App.db.localTracksAll()
                            if (all.isNotEmpty()) {
                                PlayerController.playQueue(App.toLocalPlayItems(all), Random.nextInt(all.size))
                            }
                        }, modifier = Modifier.weight(1f)) {
                            Text("Воспроизвести всё")
                        }
                        OutlinedButton(onClick = {
                            val all = App.db.localTracksAll()
                            if (all.isNotEmpty()) {
                                val shuffled = all.shuffled()
                                PlayerController.playQueue(App.toLocalPlayItems(shuffled), 0)
                            }
                        }, modifier = Modifier.weight(1f)) {
                            Text("Случайный порядок")
                        }
                    }
                }
                if (d.recent.isNotEmpty()) {
                    item { SectionHeader("Недавно добавленные") }
                    items(d.recent) { track ->
                        TrackRow(
                            title = track.title,
                            subtitle = "${track.artist} · ${track.album}",
                            duration = track.duration,
                            cover = track.coverPath,
                            onClick = {
                                val queue = App.db.localTracksRecent(100)
                                App.playLocalTrack(track, queue)
                            },
                        )
                    }
                }
                if (d.albumPreview.isNotEmpty()) {
                    item { SectionHeader("Альбомы") }
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            d.albumPreview.forEach { album ->
                                AlbumCardSmall(
                                    title = album.title,
                                    artist = album.artist,
                                    cover = album.coverPath,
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
                                )
                            }
                        }
                    }
                }
                if (d.recent.isEmpty() && d.albumPreview.isEmpty()) {
                    item { EmptyView("Библиотека пуста. Добавьте треки в Настройках.") }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }

            is HomeData.RemoteHome -> {
                item {
                    StatsCard(
                        labels = arrayOf("артистов", "альбомов", "треков", "размер"),
                        values = arrayOf(
                            d.stats.artists.toString(),
                            d.stats.albums.toString(),
                            d.stats.tracks.toString(),
                            formatBytes(d.stats.size),
                        ),
                    )
                }
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Button(onClick = {
                            if (d.random.isNotEmpty()) {
                                PlayerController.playQueue(App.toPlayItems(d.random), Random.nextInt(d.random.size))
                            }
                        }, modifier = Modifier.weight(1f)) {
                            Text("Слушать случайное")
                        }
                        OutlinedButton(onClick = { App.navigate(NavTarget.Albums) }, modifier = Modifier.weight(1f)) {
                            Text("К альбомам")
                        }
                    }
                }
                if (d.newAlbums.isNotEmpty()) {
                    item { SectionHeader("Новые альбомы") }
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            d.newAlbums.forEach { album ->
                                AlbumCardSmall(
                                    title = album.title,
                                    artist = album.artist,
                                    cover = App.remoteAlbumCover(album.id),
                                    onClick = { App.navigate(App.remoteAlbumNav(album)) },
                                )
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}

@Composable
private fun StatsCard(labels: Array<String>, values: Array<String>) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        labels.forEachIndexed { index, label ->
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(values[index], style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun AlbumCardSmall(title: String, artist: String, cover: String?, onClick: () -> Unit) {
    Column(modifier = Modifier.width(140.dp).clickable(onClick = onClick)) {
        CoverImage(uri = cover, modifier = Modifier.fillMaxWidth().height(140.dp), radius = 12)
        Spacer(Modifier.height(6.dp))
        Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(artist, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
