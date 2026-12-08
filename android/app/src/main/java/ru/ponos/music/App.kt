package ru.ponos.music

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.mutableStateOf
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.ServerDiscovery
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.Album
import ru.ponos.music.data.api.Artist
import ru.ponos.music.data.api.Track
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.data.peers.PeerCatalog
import ru.ponos.music.data.peers.PeerServer
import ru.ponos.music.data.scan.LocalScanner
import ru.ponos.music.data.scan.ScanProgress
import ru.ponos.music.player.PlayItem
import ru.ponos.music.player.PlayerController
import ru.ponos.music.player.Source
import ru.ponos.music.ui.theme.AppTheme
import ru.ponos.music.ui.theme.NeutralPalette
import ru.ponos.music.ui.theme.parseImagePalette
import ru.ponos.music.ui.theme.seedFromPixels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

sealed class NavTarget {
    object Home : NavTarget()
    object Albums : NavTarget()
    object Artists : NavTarget()
    object Search : NavTarget()
    object More : NavTarget()
    object Downloads : NavTarget()
    object Settings : NavTarget()
    object Sync : NavTarget()
    object Devices : NavTarget()
    data class PeerLibrary(val peerId: String, val peerName: String, val peerUrl: String) : NavTarget()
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
    data class PeerAlbum(
        val id: Long,
        val title: String,
        val artist: String,
        val cover: String?,
        val year: Int? = null,
        val trackCount: Int = 0,
        val duration: Double = 0.0,
        val peerUrl: String,
        val peerName: String,
    ) : NavTarget()
    data class Artist(val id: Long, val name: String, val cover: String? = null, val local: Boolean = false) : NavTarget()
    data class YtmAlbum(val browseId: String, val title: String, val thumbnail: String? = null) : NavTarget()
    data class YtmArtist(val browseId: String, val name: String, val thumbnail: String? = null) : NavTarget()
}

enum class SearchSource { LIBRARY, YOUTUBE, SOULSEEK }

data class ScannedAlbum(val artist: String, val title: String)

class ScanState(
    val total: Int,
    val done: Int,
    val fileName: String,
)

class RemoteAlbums(val items: List<Album>, val loadedAt: Long)

class RemoteArtists(val items: List<Artist>, val loadedAt: Long)

object App {
    const val NEUTRAL_THEME = "neutral:"
    const val COVER_SEPARATOR = "\n"
    const val THEME_PRIORITY_PLAYING = 0
    const val THEME_PRIORITY_PAGE = 1
    const val THEME_PRIORITY_NOW_PLAYING = 2

    private const val MAX_DETAILS = 6
    private const val remoteCacheTtlMs = 10 * 60 * 1000L

    lateinit var context: Context
    lateinit var db: LocalDb
    lateinit var peerServer: PeerServer
    val stack = mutableStateOf<List<NavTarget>>(listOf(NavTarget.Albums))
    val nowPlayingOpen = mutableStateOf(false)
    val queueOpen = mutableStateOf(false)
    val searchOpen = mutableStateOf(false)
    val searchQuery = mutableStateOf("")
    val searchSource = mutableStateOf(SearchSource.LIBRARY)
    private val searchMarks = HashMap<Int, Boolean>()

    fun openSearch(query: String? = null, source: SearchSource? = null) {
        if (query != null) {
            searchQuery.value = query
        }
        if (source != null) {
            searchSource.value = source
        }
        nowPlayingOpen.value = false
        queueOpen.value = false
        searchOpen.value = true
    }
    val libraryTick = mutableStateOf(0)
    val scanState = mutableStateOf<ScanState?>(null)
    val scanAlbums = mutableStateOf<List<ScannedAlbum>>(emptyList())
    val remoteAlbumsCache = mutableStateOf<RemoteAlbums?>(null)
    val remoteArtistsCache = mutableStateOf<RemoteArtists?>(null)
    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val albumsRefreshing = AtomicBoolean(false)
    private val artistsRefreshing = AtomicBoolean(false)

    private class ThemeRequest(val url: String, val priority: Int, val order: Int)

    private val themeRequests = mutableMapOf<Int, ThemeRequest>()
    private var themeOrder = 0
    private val themePixelCache = mutableMapOf<String, IntArray?>()
    private val themeResolveScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var themeResolveJob: kotlinx.coroutines.Job? = null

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

    fun refreshRemoteAlbums() {
        val current = remoteAlbumsCache.value
        if (current != null && System.currentTimeMillis() - current.loadedAt < remoteCacheTtlMs) return
        if (!albumsRefreshing.compareAndSet(false, true)) return
        ioScope.launch {
            try {
                val items = Api.albums(limit = 5000)
                remoteAlbumsCache.value = RemoteAlbums(items, System.currentTimeMillis())
            } catch (e: Exception) {
                val stale = remoteAlbumsCache.value
                remoteAlbumsCache.value = if (stale == null) {
                    RemoteAlbums(emptyList(), System.currentTimeMillis())
                } else {
                    RemoteAlbums(stale.items, System.currentTimeMillis())
                }
            } finally {
                albumsRefreshing.set(false)
            }
        }
    }

    fun refreshRemoteArtists() {
        val current = remoteArtistsCache.value
        if (current != null && System.currentTimeMillis() - current.loadedAt < remoteCacheTtlMs) return
        if (!artistsRefreshing.compareAndSet(false, true)) return
        ioScope.launch {
            try {
                val items = Api.artists()
                remoteArtistsCache.value = RemoteArtists(items, System.currentTimeMillis())
            } catch (e: Exception) {
                val stale = remoteArtistsCache.value
                remoteArtistsCache.value = if (stale == null) {
                    RemoteArtists(emptyList(), System.currentTimeMillis())
                } else {
                    RemoteArtists(stale.items, System.currentTimeMillis())
                }
            } finally {
                artistsRefreshing.set(false)
            }
        }
    }

    val current: NavTarget
        get() = stack.value.last()

    private var initialized = false

    fun init(context: Context) {
        if (initialized) {
            return
        }
        initialized = true
        this.context = context.applicationContext
        AppSettings.init(context)
        ru.ponos.music.data.peers.Pairing.init(context)
        Api.baseUrl = AppSettings.serverUrl
        ru.ponos.music.data.ServerStatus.start()
        db = LocalDb(context.applicationContext)
        ru.ponos.music.ui.library.History.init(context)
        ru.ponos.music.data.local.PhoneDownloads.init(context)
        PlayerController.init(context)
        PlayerController.onPlay { ru.ponos.music.ui.library.History.record(it) }
        peerServer = PeerServer(context.applicationContext)
        startPeerSharing()
        startPeerCatalogLoop()
    }

    /** Периодически обновляет каталог пиров (UDP-поиск + кэш манифестов). */
    private fun startPeerCatalogLoop() {
        ioScope.launch {
            while (isActive) {
                PeerCatalog.refresh()
                delay(60_000)
            }
        }
    }

    /** Запускает локальный P2P-сервер и UDP-резпондер, если раздача включена. */
    fun startPeerSharing() {
        if (!AppSettings.shareLibrary) {
            return
        }
        if (peerServer.start()) {
            ServerDiscovery.acquireMulticast(context)
            ServerDiscovery.startResponder(peerServer.port)
        }
    }

    fun stopPeerSharing() {
        ServerDiscovery.stopResponder()
        ServerDiscovery.releaseMulticast()
        peerServer.stop()
    }

    fun navigate(target: NavTarget) {
        val fromSearch = searchOpen.value
        nowPlayingOpen.value = false
        queueOpen.value = false
        searchOpen.value = false
        val items = stack.value
        val key = screenKey(target)
        val existing = items.indexOfFirst { screenKey(it) == key }
        if (existing >= 0) {
            stack.value = items.subList(0, existing) + target
            if (fromSearch) {
                searchMarks[existing] = true
            }
            return
        }
        var next = items + target
        val chainStart = next.indexOfLast { !isDetail(it) } + 1
        val overflow = next.size - chainStart - MAX_DETAILS
        if (isDetail(target) && overflow > 0) {
            val kept = next.indices.filter { it < chainStart || it >= chainStart + overflow }
            val marks = kept.map { searchMarks[it] == true }
            next = next.filterIndexed { index, _ -> index !in chainStart until chainStart + overflow }
            searchMarks.clear()
            marks.forEachIndexed { index, mark -> searchMarks[index] = mark }
        }
        searchMarks[next.size - 1] = fromSearch
        stack.value = next
    }

    fun isDetail(target: NavTarget): Boolean =
        target is NavTarget.Album || target is NavTarget.PeerAlbum || target is NavTarget.YtmAlbum || target is NavTarget.Artist || target is NavTarget.YtmArtist

    fun screenKey(target: NavTarget): String =
        when (target) {
            is NavTarget.Album -> "album:${target.local}:${target.id}"
            is NavTarget.PeerAlbum -> "peeralbum:${target.peerUrl}:${target.id}"
            is NavTarget.PeerLibrary -> "peerlibrary:${target.peerUrl}"
            is NavTarget.Artist -> "artist:${target.local}:${target.id}"
            is NavTarget.YtmAlbum -> "ytalbum:${target.browseId}"
            is NavTarget.YtmArtist -> "ytartist:${target.browseId}"
            else -> target.toString()
        }

    fun pop(): Boolean {
        val items = stack.value
        if (items.size <= 1) return false
        val top = items.size - 1
        val reopenSearch = searchMarks.remove(top) == true
        stack.value = items.dropLast(1)
        if (reopenSearch) {
            searchOpen.value = true
        }
        return true
    }

    fun goToRoot(root: NavTarget) {
        searchOpen.value = false
        searchMarks.clear()
        stack.value = listOf(root)
    }

    fun remoteAlbumCover(albumId: Long): String = Api.albumCoverUrl(albumId)

    fun trackThemeUrl(item: PlayItem?): String? {
        if (item == null) return null
        return when (item.source) {
            Source.LOCAL -> item.cover
            Source.YOUTUBE -> item.cover
            Source.REMOTE -> item.cover
            Source.PEER -> item.cover
        }
    }

    fun requestTheme(url: String?, priority: Int): Int? {
        if (url == null || url.isBlank()) {
            return null
        }
        themeOrder += 1
        val id = themeOrder
        themeRequests[id] = ThemeRequest(url, priority, id)
        resolveTheme()
        return id
    }

    fun releaseTheme(handle: Int?) {
        if (handle == null) return
        themeRequests.remove(handle)
        resolveTheme()
    }

    private fun activeThemeUrl(): String? {
        var best: ThemeRequest? = null
        for (request in themeRequests.values) {
            if (best == null || request.priority > best.priority || (request.priority == best.priority && request.order > best.order)) {
                best = request
            }
        }
        return best?.url
    }

    private fun resolveTheme() {
        val url = activeThemeUrl()
        themeResolveJob?.cancel()
        if (url == null) {
            AppTheme.current = NeutralPalette
            themeResolveJob = null
            return
        }
        val job = themeResolveScope.launch {
            if (url == NEUTRAL_THEME) {
                AppTheme.current = NeutralPalette
                return@launch
            }
            val loaded = mutableListOf<IntArray>()
            for (part in url.split(COVER_SEPARATOR)) {
                if (part.isBlank()) continue
                val pixels = themePixels(part)
                if (pixels != null) {
                    loaded.add(pixels)
                }
            }
            if (!isActive) {
                return@launch
            }
            if (loaded.isEmpty()) {
                AppTheme.current = NeutralPalette
                return@launch
            }
            val merged = IntArray(loaded.sumOf { it.size })
            var offset = 0
            for (pixels in loaded) {
                System.arraycopy(pixels, 0, merged, offset, pixels.size)
                offset += pixels.size
            }
            AppTheme.current = seedFromPixels(merged)
        }
        themeResolveJob = job
    }

    private fun themePixels(part: String): IntArray? {
        themePixelCache[part]?.let { return it }
        var pixels: IntArray? = null
        val bitmap = try {
            if (part.startsWith("http://") || part.startsWith("https://")) {
                val response = Api.client.newCall(Api.coverRequest(part)).execute()
                try {
                    if (!response.isSuccessful) {
                        null
                    } else {
                        val bytes = response.body?.bytes()
                        if (bytes == null) null else BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    }
                } finally {
                    response.close()
                }
            } else {
                val path = if (part.startsWith("file://")) Uri.decode(part.substring("file://".length)) else part
                val file = File(path)
                if (file.exists()) BitmapFactory.decodeFile(path) else null
            }
        } catch (e: Exception) {
            null
        }
        if (bitmap != null) {
            val size = 32
            val scaled = if (bitmap.width == size && bitmap.height == size) bitmap else Bitmap.createScaledBitmap(bitmap, size, size, true)
            val values = IntArray(size * size)
            scaled.getPixels(values, 0, size, 0, 0, size, size)
            if (scaled !== bitmap) {
                scaled.recycle()
            }
            pixels = values
            bitmap.recycle()
        }
        themePixelCache[part] = pixels
        return pixels
    }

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

    fun toPlayItem(track: LocalDb.LocalTrack): PlayItem = PlayItem.fromLocal(track)

    fun toLocalPlayItems(tracks: List<LocalDb.LocalTrack>): List<PlayItem> = tracks.map { PlayItem.fromLocal(it) }

    fun localPaths(): Map<Long, String?> {
        val paths = mutableMapOf<Long, String?>()
        try {
            for (record in db.pcTracks()) {
                paths[record.id] = record.localPath
            }
        } catch (e: Exception) {
            android.util.Log.w("App", "pc tracks unavailable", e)
        }
        return paths
    }

    fun toPlayItems(tracks: List<Track>): List<PlayItem> {
        val paths = localPaths()
        return tracks.map { PlayItem.fromRemote(it, paths[it.id]) }
    }

    fun playTrack(track: Track, queue: List<Track>) {
        val items = toPlayItems(queue)
        val index = queue.indexOfFirst { it.id == track.id && it.video_id == track.video_id }
        PlayerController.playQueue(items, if (index >= 0) index else 0)
    }

    fun playLocalTrack(track: LocalDb.LocalTrack, queue: List<LocalDb.LocalTrack>) {
        val items = toLocalPlayItems(queue)
        val index = queue.indexOfFirst { it.id == track.id }
        PlayerController.playQueue(items, if (index >= 0) index else 0)
    }
}
