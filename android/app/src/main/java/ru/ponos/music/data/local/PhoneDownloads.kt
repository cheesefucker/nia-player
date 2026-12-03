package ru.ponos.music.data.local

import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import okhttp3.Request
import ru.ponos.music.App
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.data.scan.CoverExtractor
import ru.ponos.music.data.scan.LocalScanner
import java.io.File

@Serializable
data class PhoneJob(
    val id: Long,
    val kind: String,
    val title: String,
    val status: String = "queued",
    val progress: Double = 0.0,
    val size: Long? = null,
    val speed: Double? = null,
    val error: String? = null,
    val videoId: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val thumbnail: String? = null,
    val duration: Double? = null,
    val magnet: String? = null,
    val torrentFile: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val active: Boolean
        get() = status == "queued" || status == "downloading" || status == "importing"
}

@Serializable
private class PhoneJobs(val jobs: List<PhoneJob>)

object PhoneDownloads {
    private const val TAG = "PhoneDownloads"
    private const val YOUTUBE_ALBUM_FALLBACK = "YouTube"

    private val state = MutableStateFlow<List<PhoneJob>>(emptyList())
    val jobs: StateFlow<List<PhoneJob>> = state

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mutex = Mutex()
    private val running = HashMap<Long, Job>()
    private lateinit var context: Context
    private var nextId = 1L

    fun init(context: Context) {
        if (::context.isInitialized) {
            return
        }
        this.context = context.applicationContext
        val stored = runCatching {
            Api.json.decodeFromString(PhoneJobs.serializer(), storeFile().readText()).jobs
        }.getOrDefault(emptyList())
        nextId = (stored.maxOfOrNull { it.id } ?: 0L) + 1
        state.value = stored.map { if (it.active) it.copy(status = "queued", speed = null) else it }
        pump()
    }

    val hasActive: Boolean
        get() = state.value.any { it.active }

    fun addYoutube(videoId: String, title: String, artist: String, album: String?, thumbnail: String?, duration: Double?) {
        add(PhoneJob(id = 0, kind = "youtube", title = "$artist — $title", videoId = videoId, artist = artist, album = album, thumbnail = thumbnail, duration = duration))
    }

    fun addMagnet(magnet: String) {
        val name = Regex("[?&]dn=([^&]+)").find(magnet)?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") } ?: "Торрент"
        add(PhoneJob(id = 0, kind = "torrent", title = name, magnet = magnet))
    }

    fun addTorrent(name: String, bytes: ByteArray) {
        val dir = File(context.filesDir, "torrent-files").also { it.mkdirs() }
        val file = File(dir, "${System.currentTimeMillis()}.torrent")
        file.writeBytes(bytes)
        add(PhoneJob(id = 0, kind = "torrent", title = name.removeSuffix(".torrent"), torrentFile = file.path))
    }

    fun remove(id: Long) {
        scope.launch {
            mutex.withLock {
                running.remove(id)?.cancel()
                val job = state.value.firstOrNull { it.id == id }
                if (job != null && job.kind == "torrent" && job.active) {
                    TorrentEngine.cancel(job.id)
                }
                update { list -> list.filter { it.id != id } }
            }
        }
    }

    private fun add(job: PhoneJob) {
        scope.launch {
            mutex.withLock {
                val created = job.copy(id = nextId++)
                update { list -> listOf(created) + list }
            }
            pump()
        }
    }

    private fun pump() {
        scope.launch {
            mutex.withLock {
                val queued = state.value.filter { it.status == "queued" && it.id !in running }
                for (job in queued) {
                    val youtubeBusy = running.keys.any { key -> state.value.firstOrNull { it.id == key }?.kind == "youtube" }
                    if (job.kind == "youtube" && youtubeBusy) {
                        continue
                    }
                    running[job.id] = scope.launch { execute(job) }
                }
            }
            if (hasActive) {
                startService()
            }
        }
    }

    private suspend fun execute(job: PhoneJob) {
        try {
            patch(job.id) { it.copy(status = "downloading", error = null) }
            if (job.kind == "youtube") {
                downloadYoutube(job)
            } else {
                TorrentEngine.run(context, job) { progress, size, speed ->
                    patch(job.id) { it.copy(progress = progress, size = size, speed = speed) }
                }?.let { folder ->
                    patch(job.id) { it.copy(status = "importing", progress = 1.0, speed = null) }
                    importFolder(folder)
                    folder.deleteRecursively()
                }
            }
            patch(job.id) { it.copy(status = "done", progress = 1.0, speed = null) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "job ${job.id} failed", e)
            patch(job.id) { it.copy(status = "error", error = e.message ?: "ошибка", speed = null) }
        } finally {
            mutex.withLock {
                running.remove(job.id)
            }
            pump()
        }
    }

    private suspend fun downloadYoutube(job: PhoneJob) {
        val video = job.videoId ?: throw IllegalStateException("нет id видео")
        val audio = LocalYoutube.resolve(video)
        val temp = File(context.cacheDir, "yt-$video.${audio.extension}")
        val request = Request.Builder().url(audio.url).header("User-Agent", "Mozilla/5.0").build()
        Api.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                LocalYoutube.invalidate(video)
                throw IllegalStateException("YouTube ответил ${response.code}")
            }
            val body = response.body ?: throw IllegalStateException("пустой ответ")
            val total = body.contentLength()
            val started = System.currentTimeMillis()
            var written = 0L
            var lastReport = 0L
            temp.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                val source = body.byteStream()
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) {
                        break
                    }
                    output.write(buffer, 0, read)
                    written += read
                    val now = System.currentTimeMillis()
                    if (now - lastReport > 500) {
                        lastReport = now
                        val speed = written * 1000.0 / (now - started).coerceAtLeast(1)
                        patch(job.id) { it.copy(progress = if (total > 0) written.toDouble() / total else 0.0, size = total.takeIf { size -> size > 0 }, speed = speed) }
                    }
                }
            }
        }
        patch(job.id) { it.copy(status = "importing", progress = 1.0, speed = null) }
        val artist = job.artist?.ifBlank { null } ?: audio.artist
        val album = job.album?.ifBlank { null } ?: YOUTUBE_ALBUM_FALLBACK
        val title = job.title.substringAfter(" — ", job.title)
        val thumbnail = job.thumbnail ?: audio.thumbnail
        val cover = thumbnail?.let { url -> runCatching { download(url) }.getOrNull() }
        if (cover != null) {
            CoverExtractor.importCover(context, temp, artist, album, cover)
        }
        val item = LocalDb.ImportedAudio(
            sourceFile = temp,
            title = title,
            artist = artist,
            album = album,
            albumArtist = artist,
            year = null,
            trackNo = null,
            discNo = null,
            duration = job.duration ?: audio.duration,
            bitrate = audio.bitrate.takeIf { it > 0 },
            sampleRate = 48000,
            bitDepth = null,
            size = temp.length(),
            mtime = temp.lastModified(),
        )
        val result = App.db.importTracks(listOf(item)) { }
        temp.delete()
        if (result.errors.isNotEmpty()) {
            throw IllegalStateException(result.errors.first())
        }
        rebuild()
    }

    private fun importFolder(folder: File) {
        val scan = LocalScanner.scanDir(folder, context, emptySet())
        if (scan.items.isEmpty()) {
            throw IllegalStateException("в раздаче нет аудиофайлов")
        }
        val result = App.db.importTracks(scan.items) { }
        if (result.added + result.updated == 0 && result.errors.isNotEmpty()) {
            throw IllegalStateException(result.errors.first())
        }
        rebuild()
    }

    private fun rebuild() {
        App.db.rebuildLibrary()
        App.libraryTick.value++
    }

    private fun download(url: String): ByteArray? {
        val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()
        return Api.client.newCall(request).execute().use { if (it.isSuccessful) it.body?.bytes() else null }
    }

    private fun patch(id: Long, transform: (PhoneJob) -> PhoneJob) {
        update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    @Synchronized
    private fun update(transform: (List<PhoneJob>) -> List<PhoneJob>) {
        state.value = transform(state.value)
        runCatching {
            storeFile().writeText(Api.json.encodeToString(PhoneJobs.serializer(), PhoneJobs(state.value.take(200))))
        }
    }

    private fun storeFile(): File {
        return File(context.filesDir, "phone_downloads.json")
    }

    private fun startService() {
        try {
            androidx.core.content.ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
        } catch (e: Exception) {
            Log.w(TAG, "cannot start download service", e)
        }
    }

    suspend fun awaitIdle() {
        while (scope.isActive && hasActive) {
            delay(1000)
        }
    }
}
