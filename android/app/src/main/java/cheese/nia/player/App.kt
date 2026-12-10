package cheese.nia.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.mutableStateOf
import cheese.nia.player.data.AppSettings
import cheese.nia.player.data.ServerDiscovery
import cheese.nia.player.data.api.Api
import cheese.nia.player.data.api.Track
import cheese.nia.player.data.db.LocalDb
import cheese.nia.player.data.peers.PeerCatalog
import cheese.nia.player.data.peers.PeerServer
import cheese.nia.player.data.scan.ScanProgress
import cheese.nia.player.player.PlayItem
import cheese.nia.player.player.PlayerController
import cheese.nia.player.player.Source
import cheese.nia.player.ui.theme.AppTheme
import cheese.nia.player.ui.theme.NeutralPalette
import cheese.nia.player.ui.theme.seedFromPixels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

sealed class NavTarget {
    object Home : NavTarget()
    object Albums : NavTarget()
    object Artists : NavTarget()
    object Search : NavTarget()
    object More : NavTarget()
    object Downloads : NavTarget()
    object Settings : NavTarget()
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
    data class Artist(val id: Long, val name: String, val cover: String? = null) : NavTarget()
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

object App {
    const val NEUTRAL_THEME = "neutral:"
    const val COVER_SEPARATOR = "\n"
    const val THEME_PRIORITY_PLAYING = 0
    const val THEME_PRIORITY_PAGE = 1
    const val THEME_PRIORITY_NOW_PLAYING = 2

    private const val MAX_DETAILS = 6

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
    val splashVisible = mutableStateOf(true)
    val scanState = mutableStateOf<ScanState?>(null)
    val scanAlbums = mutableStateOf<List<ScannedAlbum>>(emptyList())
    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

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
        cheese.nia.player.data.peers.Pairing.init(context)
        db = LocalDb(context.applicationContext)
        cheese.nia.player.ui.library.History.init(context)
        cheese.nia.player.data.local.PhoneDownloads.init(context)
        PlayerController.init(context)
        PlayerController.onPlay { cheese.nia.player.ui.library.History.record(it) }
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
            is NavTarget.Album -> "album:${target.id}"
            is NavTarget.PeerAlbum -> "peeralbum:${target.peerUrl}:${target.id}"
            is NavTarget.PeerLibrary -> "peerlibrary:${target.peerUrl}"
            is NavTarget.Artist -> "artist:${target.id}"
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

    fun trackThemeUrl(item: PlayItem?): String? {
        if (item == null) return null
        return when (item.source) {
            Source.LOCAL -> item.cover
            Source.YOUTUBE -> item.cover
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
                val response = Api.client.newCall(okhttp3.Request.Builder().url(part).get().build()).execute()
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

    fun toPlayItem(track: LocalDb.LocalTrack): PlayItem = PlayItem.fromLocal(track)

    fun toLocalPlayItems(tracks: List<LocalDb.LocalTrack>): List<PlayItem> = tracks.map { PlayItem.fromLocal(it) }

    fun toPlayItems(tracks: List<Track>): List<PlayItem> = tracks.map { PlayItem.fromRemote(it) }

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
