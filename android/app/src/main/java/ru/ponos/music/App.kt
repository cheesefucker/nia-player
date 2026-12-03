package ru.ponos.music

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.Album
import ru.ponos.music.data.api.Track
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.data.scan.LocalScanner
import ru.ponos.music.data.scan.ScanProgress
import ru.ponos.music.player.PlayItem
import ru.ponos.music.player.PlayerController
import ru.ponos.music.player.Source

sealed class NavTarget {
    object Home : NavTarget()
    object Albums : NavTarget()
    object Artists : NavTarget()
    object Search : NavTarget()
    object More : NavTarget()
    object Downloads : NavTarget()
    object Settings : NavTarget()
    object Sync : NavTarget()
    object NowPlaying : NavTarget()
    data class Album(
        val id: Long,
        val title: String,
        val artist: String,
        val cover: String?,
        val year: Int? = null,
        val trackCount: Int = 0,
        val duration: Double = 0.0,
        val local: Boolean = false,
    ) : NavTarget()
    data class Artist(val id: Long, val name: String, val cover: String? = null, val local: Boolean = false) : NavTarget()
    data class YtmAlbum(val browseId: String, val title: String, val thumbnail: String? = null) : NavTarget()
    data class YtmArtist(val browseId: String, val name: String, val thumbnail: String? = null) : NavTarget()
}

data class ScannedAlbum(val artist: String, val title: String)

class ScanState(
    val total: Int,
    val done: Int,
    val fileName: String,
)

object App {
    lateinit var context: Context
    lateinit var db: LocalDb
    val stack = mutableStateOf<List<NavTarget>>(listOf(NavTarget.Home))
    val libraryTick = mutableStateOf(0)
    val scanState = mutableStateOf<ScanState?>(null)
    val scanAlbums = mutableStateOf<List<ScannedAlbum>>(emptyList())

    fun beginScan() {
        scanState.value = ScanState(0, 0, "")
        scanAlbums.value = emptyList()
    }

    fun onScanProgress(progress: ScanProgress) {
        scanState.value = ScanState(progress.total, progress.done, progress.name)
        if (progress.artist.isNotBlank() && progress.album.isNotBlank()) {
            val album = ScannedAlbum(progress.artist, progress.album)
            val current = scanAlbums.value
            if (!current.contains(album)) {
                scanAlbums.value = current + album
            }
        }
    }

    fun onImportProgress(total: Int, done: Int, title: String) {
        val current = scanState.value
        if (current == null) return
        scanState.value = ScanState(total, done, title)
    }

    fun finishScan() {
        scanState.value = null
        scanAlbums.value = emptyList()
    }

    val current: NavTarget
        get() = stack.value.last()

    fun init(context: Context) {
        AppSettings.init(context)
        Api.baseUrl = AppSettings.serverUrl
        db = LocalDb(context.applicationContext)
        PlayerController.init(context)
    }

    fun navigate(target: NavTarget) {
        stack.value = stack.value + target
    }

    fun pop(): Boolean {
        val items = stack.value
        if (items.size <= 1) return false
        stack.value = items.dropLast(1)
        return true
    }

    fun goToRoot(root: NavTarget) {
        stack.value = listOf(root)
    }

    fun remoteAlbumCover(albumId: Long): String = Api.albumCoverUrl(albumId)

    fun remoteAlbumNav(album: Album): NavTarget.Album =
        NavTarget.Album(
            id = album.id,
            title = album.title,
            artist = album.artist,
            cover = remoteAlbumCover(album.id),
            year = album.year,
            trackCount = album.track_count,
            duration = album.duration,
        )

    fun remoteArtistNav(artistId: Long, name: String, cover: String? = null): NavTarget.Artist =
        NavTarget.Artist(id = artistId, name = name, cover = cover)

    fun toPlayItem(track: LocalDb.LocalTrack): PlayItem =
        PlayItem(
            key = track.id,
            title = track.title,
            artist = track.artist,
            album = track.album,
            duration = track.duration,
            cover = track.coverPath,
            source = Source.LOCAL,
            url = track.uri(),
            trackNo = track.trackNo,
        )

    fun toLocalPlayItems(tracks: List<LocalDb.LocalTrack>): List<PlayItem> = tracks.map { toPlayItem(it) }

    fun toPlayItem(track: Track, localPath: String? = null): PlayItem {
        val url = when {
            localPath != null && java.io.File(localPath).exists() -> "file://$localPath"
            track.video_id != null -> Api.youtubeStreamUrl(track.video_id)
            else -> Api.streamUrl(track.id, AppSettings.streamQuality)
        }
        val source = when {
            track.video_id != null -> Source.YOUTUBE
            localPath != null && java.io.File(localPath).exists() -> Source.LOCAL
            else -> Source.REMOTE
        }
        return PlayItem(
            key = track.id,
            title = track.title,
            artist = track.artist,
            album = track.album,
            duration = track.duration,
            cover = track.thumbnail ?: (if (track.has_cover == 1 && track.album_id > 0) remoteAlbumCover(track.album_id) else null),
            source = source,
            url = url,
            trackNo = track.track_no,
        )
    }

    fun toPlayItems(tracks: List<Track>): List<PlayItem> {
        val localPaths = mutableMapOf<Long, String?>()
        try {
            for (record in db.pcTracks()) {
                localPaths[record.id] = record.localPath
            }
        } catch (e: Exception) {
        }
        return tracks.map { toPlayItem(it, localPaths[it.id]) }
    }

    fun playTrack(track: Track, queue: List<Track>) {
        val items = toPlayItems(queue)
        val index = queue.indexOfFirst { it.id == track.id }
        PlayerController.playQueue(items, if (index >= 0) index else 0)
    }

    fun playLocalTrack(track: LocalDb.LocalTrack, queue: List<LocalDb.LocalTrack>) {
        val items = toLocalPlayItems(queue)
        val index = queue.indexOfFirst { it.id == track.id }
        PlayerController.playQueue(items, if (index >= 0) index else 0)
    }
}
