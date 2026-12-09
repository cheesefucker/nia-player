package cheese.nia.player.data.peers

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import cheese.nia.player.App
import cheese.nia.player.data.AppSettings
import cheese.nia.player.data.ServerDiscovery
import cheese.nia.player.data.api.Api
import cheese.nia.player.data.api.Track
import cheese.nia.player.data.db.LibraryBuilder
import cheese.nia.player.data.db.LocalDb
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Синхронизация библиотек между устройствами сети: с пиров, для которых она включена,
 * скачиваются треки, которых нет на телефоне. Удаления не распространяются, а трек,
 * однажды скачанный и потом удалённый на телефоне, повторно не скачивается.
 */
object PeerSync {
    private const val DURATION_TOLERANCE = 3.0

    data class State(
        val running: Boolean = false,
        val done: Int = 0,
        val total: Int = 0,
        val current: String = "",
        val downloaded: Int = 0,
        val errors: Int = 0,
        val lastError: String? = null,
        val lastSync: Long = 0L,
        val mode: String = "pull",
        val cancelled: Boolean = false,
    )

    /** Что скачает синхронизация: число треков и их общий размер. */
    data class Preview(val tracks: Int, val bytes: Long)

    /** id пира → состояние последней синхронизации. */
    val states = mutableStateMapOf<String, State>()

    /** "url:albumId" альбомов, которые сейчас в очереди или скачиваются вручную. */
    val albumJobs = mutableStateMapOf<String, Boolean>()

    /** Увеличивается, когда на телефоне появились новые треки с пиров. */
    val changed = mutableIntStateOf(0)

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val lock = Mutex()
    private val stopping = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun isEnabled(peerId: String): Boolean = peerId.isNotEmpty() && peerId in AppSettings.syncPeers

    fun canDownload(peerId: String): Boolean = Pairing.device(peerId)?.receives("download") == true

    fun forget(peerId: String) {
        if (peerId in AppSettings.syncPeers) {
            AppSettings.syncPeers = AppSettings.syncPeers - peerId
        }
        states.remove(peerId)
    }

    fun setEnabled(peer: ServerDiscovery.FoundPeer, enabled: Boolean) {
        if (peer.id.isEmpty()) {
            return
        }
        val current = AppSettings.syncPeers.toMutableSet()
        if (enabled) {
            current.add(peer.id)
        } else {
            current.remove(peer.id)
        }
        AppSettings.syncPeers = current
        if (enabled) {
            sync(peer)
        }
    }

    /** Запускает синхронизацию со всеми найденными пирами, для которых она включена. */
    fun schedule(peers: List<ServerDiscovery.FoundPeer>) {
        for (peer in peers) {
            if (isEnabled(peer.id) && canDownload(peer.id) && states[peer.id]?.running != true) {
                sync(peer)
            }
        }
    }

    /** Считает, сколько треков скачает полная синхронизация с пиром. */
    suspend fun preview(peer: ServerDiscovery.FoundPeer): Preview = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val wanted = wanted(peer, PeerCatalog.fetchManifest(peer.url), null)
        Preview(wanted.size, wanted.sumOf { it.size ?: 0L })
    }

    /** Останавливает текущую операцию с пиром; полная синхронизация при этом выключается, чтобы не началась снова. */
    fun cancel(peer: ServerDiscovery.FoundPeer) {
        val key = stateKey(peer)
        val state = states[key] ?: return
        if (!state.running) {
            return
        }
        stopping.add(key)
        if (state.mode == "pull" && peer.id in AppSettings.syncPeers) {
            AppSettings.syncPeers = AppSettings.syncPeers - peer.id
        }
    }

    private fun stopped(peer: ServerDiscovery.FoundPeer, total: Int): Boolean {
        if (!stopping.remove(stateKey(peer))) {
            return false
        }
        update(peer) { it.copy(running = false, current = "", total = total, cancelled = true, lastError = null, lastSync = System.currentTimeMillis()) }
        return true
    }

    private fun wanted(peer: ServerDiscovery.FoundPeer, manifest: cheese.nia.player.data.api.SyncManifest, albumId: Long?): List<Track> {
        val index = App.db.trackPresence()
        val pulled = if (albumId == null) AppSettings.peerPulled(peer.id) else emptySet()
        return manifest.tracks.filter { track ->
            track.duplicate_of == null &&
                track.clip != true &&
                (albumId == null || track.album_id == albumId) &&
                !isPresent(index, track) &&
                pulledKey(track) !in pulled
        }
    }

    fun sync(peer: ServerDiscovery.FoundPeer) {
        val key = stateKey(peer)
        if (states[key]?.running == true) {
            return
        }
        states[key] = (states[key] ?: State()).copy(running = true, done = 0, total = 0, current = "")
        scope.launch {
            lock.withLock { run(peer, null) }
        }
    }

    fun albumKey(peerUrl: String, albumId: Long): String = "${peerUrl.trimEnd('/')}:$albumId"

    /** Скачивает на телефон недостающие треки одного альбома пира. */
    fun pullAlbum(peer: ServerDiscovery.FoundPeer, albumId: Long) {
        val key = albumKey(peer.url, albumId)
        if (albumJobs[key] == true) {
            return
        }
        albumJobs[key] = true
        scope.launch {
            try {
                lock.withLock { run(peer, albumId) }
            } finally {
                albumJobs.remove(key)
            }
        }
    }

    private fun stateKey(peer: ServerDiscovery.FoundPeer): String = peer.id.ifEmpty { peer.url }

    private fun update(peer: ServerDiscovery.FoundPeer, change: (State) -> State) {
        val key = stateKey(peer)
        states[key] = change(states[key] ?: State())
    }

    private fun groupKey(artist: String, album: String, title: String): String =
        LibraryBuilder.normalize(artist.trim()) + "|" + LibraryBuilder.normalize(album.trim()) + "|" + LibraryBuilder.normalize(title.trim())

    private fun pulledKey(track: Track): String =
        groupKey(track.artist, track.album.orEmpty(), track.title) + "|" + (track.duration ?: 0.0).roundToLong()

    private fun isPresent(index: Map<String, List<Double>>, track: Track): Boolean {
        val known = index[groupKey(track.artist, track.album.orEmpty(), track.title)] ?: return false
        val duration = track.duration ?: 0.0
        return known.any { it <= 0.0 || duration <= 0.0 || abs(it - duration) <= DURATION_TOLERANCE }
    }

    private fun isSegment(track: Track): Boolean = track.cue == true || track.cue_start != null || track.start != null

    private fun fileName(track: Track): String {
        val extension = if (isSegment(track)) "flac" else (track.format?.lowercase()?.takeIf { it.isNotBlank() } ?: "mp3")
        val disc = track.disc_no?.takeIf { it > 1 }?.let { "$it-" }.orEmpty()
        val number = track.track_no?.let { "%02d - ".format(it) }.orEmpty()
        return LocalDb.safe("$disc$number${track.title}").take(120) + ".$extension"
    }

    private fun uniqueFile(folder: File, name: String): File {
        val first = File(folder, name)
        if (!first.exists()) {
            return first
        }
        val stem = first.nameWithoutExtension
        val extension = first.extension
        var counter = 2
        while (true) {
            val candidate = File(folder, "$stem ($counter).$extension")
            if (!candidate.exists()) {
                return candidate
            }
            counter++
        }
    }

    private fun run(peer: ServerDiscovery.FoundPeer, albumId: Long?) {
        if (!canDownload(peer.id)) {
            update(peer) { it.copy(running = false, lastError = "the device did not allow downloading") }
            return
        }
        val manifest = try {
            PeerCatalog.fetchManifest(peer.url)
        } catch (e: Exception) {
            update(peer) { it.copy(running = false, lastError = e.message) }
            return
        }
        val years = manifest.albums.associate { it.id to it.year }
        val wanted = wanted(peer, manifest, albumId)
        stopping.remove(stateKey(peer))
        update(peer) { it.copy(running = wanted.isNotEmpty(), done = 0, total = wanted.size, downloaded = 0, errors = 0, lastError = null, mode = "pull", cancelled = false) }
        if (wanted.isEmpty()) {
            update(peer) { it.copy(running = false, lastSync = System.currentTimeMillis()) }
            return
        }
        val root = File(App.context.filesDir, "library/peers")
        val covered = HashSet<File>()
        var downloaded = 0
        for ((position, track) in wanted.withIndex()) {
            if (stopped(peer, wanted.size)) {
                break
            }
            update(peer) { it.copy(done = position, current = track.title) }
            val artist = track.album_artist?.takeIf { it.isNotBlank() } ?: track.artist
            val folder = File(root, "${LocalDb.safe(artist)}/${LocalDb.safe(track.album.orEmpty().ifBlank { "Unknown" })}")
            val target = uniqueFile(folder, fileName(track))
            val partial = File(folder, target.name + ".part")
            try {
                Api.downloadFile(Pairing.sign("${peer.url.trimEnd('/')}/api/sync/track/${track.id}/file?download=1"), partial)
                if (!partial.renameTo(target)) {
                    partial.copyTo(target, overwrite = true)
                    partial.delete()
                }
                App.db.addPeerTrack(
                    LocalDb.PeerTrackRecord(
                        title = track.title,
                        artist = track.artist,
                        album = track.album.orEmpty(),
                        albumArtist = track.album_artist,
                        year = years[track.album_id],
                        trackNo = track.track_no,
                        discNo = track.disc_no,
                        duration = track.duration ?: 0.0,
                        format = if (isSegment(track)) "flac" else track.format,
                        bitrate = track.bitrate,
                        sampleRate = track.sample_rate,
                        bitDepth = track.bit_depth,
                        path = target.absolutePath,
                        size = target.length(),
                    ),
                )
                AppSettings.addPeerPulled(peer.id, pulledKey(track))
                downloaded++
                if (track.has_cover == 1 && covered.add(folder)) {
                    val cover = File(folder, "cover.jpg")
                    if (!cover.exists()) {
                        runCatching { Api.downloadFile(PeerCatalog.coverUrl(peer.url, track.album_id), cover) }.onFailure { cover.delete() }
                    }
                }
            } catch (e: Exception) {
                partial.delete()
                update(peer) { it.copy(errors = it.errors + 1, lastError = "${track.title}: ${e.message}") }
            }
            update(peer) { it.copy(downloaded = downloaded) }
        }
        if (downloaded > 0) {
            App.db.rebuildLibrary()
            changed.intValue++
            App.libraryTick.value++
        }
        if (states[stateKey(peer)]?.cancelled == true) {
            return
        }
        update(peer) { it.copy(running = false, done = wanted.size, current = "", lastSync = System.currentTimeMillis()) }
    }

    private val uploadClient = okhttp3.OkHttpClient.Builder()
        .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(10, java.util.concurrent.TimeUnit.MINUTES)
        .writeTimeout(10, java.util.concurrent.TimeUnit.MINUTES)
        .retryOnConnectionFailure(false)
        .build()

    /** Отправляет альбом телефона на спаренное устройство, если оно разрешило добавлять треки. */
    fun pushAlbum(peer: ServerDiscovery.FoundPeer, albumId: Long) {
        val key = stateKey(peer)
        if (states[key]?.running == true) {
            return
        }
        states[key] = (states[key] ?: State()).copy(running = true, done = 0, total = 0, current = "", mode = "push")
        scope.launch {
            lock.withLock { push(peer, albumId) }
        }
    }

    /** Удаляет альбом пира на самом устройстве, если оно разрешило удаление. */
    fun deleteRemoteAlbum(peer: ServerDiscovery.FoundPeer, albumId: Long) {
        val key = stateKey(peer)
        if (states[key]?.running == true) {
            return
        }
        states[key] = (states[key] ?: State()).copy(running = true, done = 0, total = 0, current = "", mode = "delete")
        scope.launch {
            lock.withLock { deleteRemote(peer, albumId) }
        }
    }

    private fun push(peer: ServerDiscovery.FoundPeer, albumId: Long) {
        val tracks = App.db.localTracksByAlbum(albumId).filter { it.clipStart == null && File(it.path).isFile }
        stopping.remove(stateKey(peer))
        update(peer) { it.copy(running = tracks.isNotEmpty(), done = 0, total = tracks.size, downloaded = 0, errors = 0, lastError = null, mode = "push", cancelled = false) }
        val base = peer.url.trimEnd('/')
        var sent = 0
        var coverSent = false
        for ((position, track) in tracks.withIndex()) {
            if (stopped(peer, tracks.size)) {
                scope.launch { PeerCatalog.refresh(force = true) }
                return
            }
            update(peer) { it.copy(done = position, current = track.title) }
            val artist = App.db.albumArtists(albumId).firstOrNull()?.second ?: track.artist
            val directory = "${LocalDb.safe(artist)}/${LocalDb.safe(track.album.ifBlank { "Unknown Album" })}"
            val file = File(track.path)
            val url = "$base/api/peer/upload".toHttpUrl().newBuilder()
                .addQueryParameter("filename", file.name)
                .addQueryParameter("title", track.title)
                .addQueryParameter("artist", track.artist)
                .addQueryParameter("album", track.album)
                .addQueryParameter("album_artist", artist)
                .addQueryParameter("directory", directory)
                .apply {
                    track.year?.let { addQueryParameter("year", it.toString()) }
                    track.trackNo?.let { addQueryParameter("track_no", it.toString()) }
                    track.discNo?.let { addQueryParameter("disc_no", it.toString()) }
                    addQueryParameter("duration", track.duration.toString())
                }
                .build()
            try {
                val request = okhttp3.Request.Builder()
                    .url(url)
                    .header(Pairing.AUTH_HEADER, Pairing.tokenFor(peer.id).orEmpty())
                    .post(file.asRequestBodyCompat())
                    .build()
                uploadClient.newCall(request).execute().use { response ->
                    check(response.isSuccessful) { "HTTP ${response.code}" }
                }
                sent++
                val cover = track.coverPath?.let { File(it) }
                if (!coverSent && cover != null && cover.isFile) {
                    coverSent = true
                    runCatching {
                        val coverUrl = "$base/api/peer/upload-cover".toHttpUrl().newBuilder()
                            .addQueryParameter("directory", directory)
                            .addQueryParameter("filename", cover.name)
                            .build()
                        val coverRequest = okhttp3.Request.Builder()
                            .url(coverUrl)
                            .header(Pairing.AUTH_HEADER, Pairing.tokenFor(peer.id).orEmpty())
                            .post(cover.asRequestBodyCompat())
                            .build()
                        uploadClient.newCall(coverRequest).execute().close()
                    }
                }
            } catch (e: Exception) {
                update(peer) { it.copy(errors = it.errors + 1, lastError = "${track.title}: ${e.message}") }
            }
            update(peer) { it.copy(downloaded = sent) }
        }
        update(peer) { it.copy(running = false, done = tracks.size, current = "", lastSync = System.currentTimeMillis()) }
        scope.launch { PeerCatalog.refresh(force = true) }
    }

    private fun deleteRemote(peer: ServerDiscovery.FoundPeer, albumId: Long) {
        val manifest = try {
            PeerCatalog.fetchManifest(peer.url)
        } catch (e: Exception) {
            update(peer) { it.copy(running = false, lastError = e.message) }
            return
        }
        val tracks = manifest.tracks.filter { it.album_id == albumId }
        stopping.remove(stateKey(peer))
        update(peer) { it.copy(running = tracks.isNotEmpty(), done = 0, total = tracks.size, downloaded = 0, errors = 0, lastError = null, mode = "delete", cancelled = false) }
        var deleted = 0
        for ((position, track) in tracks.withIndex()) {
            if (stopped(peer, tracks.size)) {
                scope.launch { PeerCatalog.refresh(force = true) }
                return
            }
            update(peer) { it.copy(done = position, current = track.title) }
            try {
                val request = okhttp3.Request.Builder()
                    .url("${peer.url.trimEnd('/')}/api/sync/delete/track/${track.id}")
                    .header(Pairing.AUTH_HEADER, Pairing.tokenFor(peer.id).orEmpty())
                    .post(ByteArray(0).toRequestBody(null))
                    .build()
                uploadClient.newCall(request).execute().use { response ->
                    check(response.isSuccessful || response.code == 404) { "HTTP ${response.code}" }
                }
                deleted++
            } catch (e: Exception) {
                update(peer) { it.copy(errors = it.errors + 1, lastError = "${track.title}: ${e.message}") }
            }
            update(peer) { it.copy(downloaded = deleted) }
        }
        update(peer) { it.copy(running = false, done = tracks.size, current = "", lastSync = System.currentTimeMillis()) }
        scope.launch { PeerCatalog.refresh(force = true) }
    }

    private fun File.asRequestBodyCompat(): okhttp3.RequestBody = asRequestBody("application/octet-stream".toMediaType())
}
