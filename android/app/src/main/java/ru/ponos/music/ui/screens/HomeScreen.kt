package ru.ponos.music.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.ScannedAlbum
import ru.ponos.music.data.api.Album
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.Stats
import ru.ponos.music.data.db.LibraryBuilder
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.player.PlayerController
import ru.ponos.music.ui.components.CoverImage
import ru.ponos.music.ui.components.EmptyView
import ru.ponos.music.ui.components.ErrorView
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.components.SectionHeader
import ru.ponos.music.ui.components.SourceBadges
import ru.ponos.music.ui.components.TrackRow
import ru.ponos.music.ui.components.formatBytes
import ru.ponos.music.ui.components.formatDuration

class HomeAlbum(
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

data class HomeData(
    val stats: LocalDb.LocalStats,
    val albumCount: Int,
    val recent: List<LocalDb.LocalTrack>,
    val albums: List<HomeAlbum>,
    val remoteStats: Stats?,
    val remoteTracks: List<ru.ponos.music.data.api.Track>,
)

@Composable
fun HomeScreen() {
    var generation by remember { mutableStateOf(0) }
    val libraryTick by App.libraryTick
    var data by remember { mutableStateOf<HomeData?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(generation, libraryTick) {
        data = null
        error = null
        try {
            data = withContext(Dispatchers.IO) {
                val stats = App.db.localStats()
                val localAlbums = App.db.localAlbums()
                val recent = App.db.localTracksRecent(10)
                val localMergeKeys = localAlbums.map { LibraryBuilder.albumMergeKey(it.artist, it.title) }.toSet()
                val remoteAlbums = try {
                    Api.albums(limit = 50)
                        .filter { LibraryBuilder.albumMergeKey(it.artist, it.title) !in localMergeKeys }
                        .take(6)
                } catch (e: Exception) {
                    emptyList()
                }
                val remoteStats = try {
                    Api.stats()
                } catch (e: Exception) {
                    null
                }
                val remoteTracks = try {
                    Api.randomTracks(limit = 50)
                } catch (e: Exception) {
                    emptyList()
                }
                HomeData(
                    stats = stats,
                    albumCount = localAlbums.size + (remoteStats?.albums ?: 0),
                    recent = recent,
                    albums = localAlbums.take(6).map {
                        HomeAlbum(
                            title = it.title,
                            artist = it.artist,
                            cover = it.coverPath,
                            year = it.year,
                            trackCount = it.trackCount,
                            duration = it.duration,
                            localId = it.id,
                            remoteId = null,
                            hasLocal = it.hasLocal,
                            hasRemote = it.hasRemote,
                        )
                    } + remoteAlbums.map {
                        HomeAlbum(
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
                        )
                    },
                    remoteStats = remoteStats,
                    remoteTracks = remoteTracks,
                )
            }
        } catch (e: Exception) {
            error = e.message ?: "ошибка"
        }
    }

    val scan by App.scanState
    val scanAlbums by App.scanAlbums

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
                    text = "единая библиотека",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        scan?.let { currentScan ->
            item {
                ScanProgressPanel(currentScan, scanAlbums)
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

            else -> {
                item {
                    StatsCard(
                        labels = arrayOf("треков", "альбомов", "размер", "длительность"),
                        values = arrayOf(
                            d.stats.tracks.toString(),
                            d.albumCount.toString(),
                            formatBytes(d.stats.size),
                            formatDuration(d.stats.duration),
                        ),
                    )
                }
                if (d.remoteStats != null) {
                    item {
                        Text(
                            text = "Сервер: ${d.remoteStats.tracks} треков · ${d.remoteStats.albums} альбомов",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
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
                            source = track.isLocal,
                            onClick = {
                                val queue = App.db.localTracksRecent(100)
                                App.playLocalTrack(track, queue)
                            },
                        )
                    }
                }
                if (d.remoteTracks.isNotEmpty()) {
                    item { SectionHeader("С сервера") }
                    items(d.remoteTracks) { track ->
                        RemoteTrackRow(track = track, queue = d.remoteTracks, source = false)
                    }
                }
                if (d.albums.isNotEmpty()) {
                    item { SectionHeader("Альбомы") }
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            d.albums.forEach { album ->
                                AlbumCardSmall(
                                    title = album.title,
                                    artist = album.artist,
                                    cover = album.cover,
                                    hasLocal = album.hasLocal,
                                    hasRemote = album.hasRemote,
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
                                )
                            }
                        }
                    }
                }
                if (d.recent.isEmpty() && d.albums.isEmpty() && d.remoteTracks.isEmpty()) {
                    item { EmptyView("Библиотека пуста. Импортируйте музыку в Настройках.") }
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
internal fun AlbumCardSmall(
    title: String,
    artist: String,
    cover: String?,
    hasLocal: Boolean,
    hasRemote: Boolean,
    onClick: () -> Unit,
) {
    Column(modifier = Modifier.width(140.dp).clickable(onClick = onClick)) {
        CoverImage(uri = cover, modifier = Modifier.fillMaxWidth().height(140.dp), radius = 12)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            SourceBadges(hasLocal = hasLocal, hasRemote = hasRemote, modifier = Modifier.padding(start = 4.dp))
        }
        Text(artist, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ScanProgressPanel(scan: ru.ponos.music.ScanState, scanAlbums: List<ScannedAlbum>) {
    val recent = scanAlbums.takeLast(6)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (scan.total == 0) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(10.dp))
            }
            Text(
                text = "Импорт локальной музыки",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = if (scan.total > 0) "${scan.done} / ${scan.total}" else "поиск файлов…",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { if (scan.total > 0) scan.done.toFloat() / scan.total else 0f },
            modifier = Modifier.fillMaxWidth(),
        )
        if (scan.fileName.isNotBlank()) {
            Text(
                text = scan.fileName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (recent.isNotEmpty()) {
            Text(
                text = "Обнаруженные альбомы",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
            )
            recent.forEach { album ->
                ScannedAlbumSlot(album)
            }
        }
    }
}

@Composable
private fun ScannedAlbumSlot(album: ScannedAlbum) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverImage(
            uri = null,
            modifier = Modifier.size(44.dp),
            radius = 8,
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = album.title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = album.artist,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = "скоро",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
