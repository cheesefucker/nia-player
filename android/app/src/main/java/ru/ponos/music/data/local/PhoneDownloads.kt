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
    val trackTitle: String? = null,
    val trackNo: Int? = null,
    val albumArtist: String? = null,
    val group: String? = null,
    val username: String? = null,
    val directory: String? = null,
    val files: List<SlskFile>? = null,
    val note: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val active: Boolean
        get() = status == "queued" || status == "downloading" || status == "importing"
}

@Serializable
private class PhoneJobs(val jobs: List<PhoneJob>)

private class HttpStatusException(val code: Int) : Exception("HTTP $code")

object PhoneDownloads {
    private const val TAG = "PhoneDownloads"
    private const val YOUTUBE_ALBUM_FALLBACK = "YouTube"
    private const val CHUNK_SIZE = 10L * 1024 * 1024
    private const val UNKNOWN_ARTIST = "Неизвестный"
    private const val UNKNOWN_ALBUM = "Без альбома"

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

    val hasActiveSoulseek: Boolean
        get() = state.value.any { it.active && it.kind == "soulseek" }

    fun addYoutube(videoId: String, title: String, artist: String, album: String?, thumbnail: String?, duration: Double?) {
        add(PhoneJob(id = 0, kind = "youtube", title = "$artist — $title", trackTitle = title, videoId = videoId, artist = artist, album = album, thumbnail = thumbnail, duration = duration))
    }

    fun addYoutubeAlbum(group: String, album: String, albumArtist: String, cover: String?, tracks: List<ru.ponos.music.data.api.Track>) {
        scope.launch {
            mutex.withLock {
                val existing = state.value.filter { it.group == group }
                val keep = existing.filter { it.status != "error" }.mapNotNull { it.videoId }.toSet()
                val retry = existing.filter { it.status == "error" }.map { it.id }.toSet()
                val batch = ArrayList<PhoneJob>()
                tracks.forEachIndexed { index, track ->
                    val video = track.video_id
                    if (video != null && video !in keep) {
                        val artist = track.artist.ifBlank { albumArtist }
                        batch.add(
                            PhoneJob(
                                id = nextId++,
                                kind = "youtube",
                                title = "$artist — ${track.title}",
                                trackTitle = track.title,
                                trackNo = track.track_no ?: (index + 1),
                                videoId = video,
                                artist = artist,
                                albumArtist = albumArtist,
                                album = album,
                                thumbnail = cover ?: track.thumbnail,
                                duration = track.duration,
                                group = group,
                            ),
                        )
                    }
                }
                update { list -> batch + list.filter { it.id !in retry } }
            }
            pump()
        }
    }

    fun addSoulseek(username: String, directory: String, name: String, files: List<SlskFile>) {
        add(PhoneJob(id = 0, kind = "soulseek", title = name, username = username, directory = directory, files = files))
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
            } else if (job.kind == "soulseek") {
                downloadSoulseek(job)
            } else {
                TorrentEngine.run(context, job) { progress, size, speed ->
                    patch(job.id) { it.copy(progress = progress, size = size, speed = speed) }
                }?.let { folder ->
                    patch(job.id) { it.copy(status = "importing", progress = 1.0, speed = null) }
                    importFolder(folder)
                    folder.deleteRecursively()
                }
            }
            patch(job.id) { it.copy(status = "done", progress = 1.0, speed = null, note = null) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "job ${job.id} failed", e)
            patch(job.id) { it.copy(status = "error", error = e.message ?: "ошибка", speed = null, note = null) }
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
        val raw = File(context.cacheDir, "yt-$video.raw")
        try {
            fetchRanged(audio.url, raw) { written, total, speed ->
                patch(job.id) { it.copy(progress = if (total > 0) written.toDouble() / total else 0.0, size = total.takeIf { size -> size > 0 }, speed = speed) }
            }
        } catch (e: HttpStatusException) {
            LocalYoutube.invalidate(video)
            raw.delete()
            throw IllegalStateException("YouTube ответил ${e.code}")
        }
        patch(job.id) { it.copy(status = "importing", progress = 1.0, speed = null) }
        val audioFile = finalizeYoutube(raw, video, audio.extension)
        try {
            val artist = job.artist?.ifBlank { null } ?: audio.artist
            val albumArtist = job.albumArtist?.ifBlank { null } ?: artist
            val album = job.album?.ifBlank { null } ?: YOUTUBE_ALBUM_FALLBACK
            val title = job.trackTitle ?: job.title.substringAfter(" — ", job.title)
            val thumbnail = job.thumbnail ?: audio.thumbnail
            val cover = thumbnail?.let { url -> runCatching { download(url) }.getOrNull() }
            if (cover != null) {
                CoverExtractor.importCover(context, audioFile, albumArtist, album, cover)
            }
            val item = LocalDb.ImportedAudio(
                sourceFile = audioFile,
                title = title,
                artist = artist,
                album = album,
                albumArtist = albumArtist,
                year = null,
                trackNo = job.trackNo,
                discNo = null,
                duration = job.duration ?: audio.duration,
                bitrate = audio.bitrate.takeIf { it > 0 },
                sampleRate = 48000,
                bitDepth = null,
                size = audioFile.length(),
                mtime = audioFile.lastModified(),
            )
            val result = App.db.importTracks(listOf(item)) { }
            if (result.errors.isNotEmpty()) {
                throw IllegalStateException(result.errors.first())
            }
        } finally {
            audioFile.delete()
        }
        rebuild()
    }

    private fun fetchRanged(url: String, target: File, onProgress: (Long, Long, Double) -> Unit) {
        var total = -1L
        var written = 0L
        val started = System.currentTimeMillis()
        var lastReport = 0L
        target.outputStream().use { output ->
            while (total < 0 || written < total) {
                val end = written + CHUNK_SIZE - 1
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0")
                    .header("Range", "bytes=$written-$end")
                    .build()
                val before = written
                Api.client.newCall(request).execute().use { response ->
                    if (response.code != 200 && response.code != 206) {
                        throw HttpStatusException(response.code)
                    }
                    val body = response.body ?: throw IllegalStateException("пустой ответ")
                    if (response.code == 206) {
                        val range = response.header("Content-Range").orEmpty()
                        val whole = range.substringAfterLast('/', "").toLongOrNull()
                        if (whole != null) {
                            total = whole
                        }
                    }
                    val source = body.byteStream()
                    val buffer = ByteArray(64 * 1024)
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
                            onProgress(written, total, written * 1000.0 / (now - started).coerceAtLeast(1))
                        }
                    }
                    if (response.code == 200 || total < 0) {
                        total = written
                    }
                }
                if (written == before) {
                    throw IllegalStateException("YouTube оборвал загрузку")
                }
            }
        }
    }

    private fun finalizeYoutube(raw: File, video: String, extension: String): File {
        if (extension == "m4a") {
            val target = File(context.cacheDir, "yt-$video.m4a")
            raw.renameTo(target)
            return target
        }
        val ogg = File(context.cacheDir, "yt-$video.opus")
        if (remuxToOgg(raw, ogg)) {
            raw.delete()
            return ogg
        }
        val matroska = File(context.cacheDir, "yt-$video.mka")
        raw.renameTo(matroska)
        return matroska
    }

    private fun remuxToOgg(source: File, target: File): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
            return false
        }
        val extractor = android.media.MediaExtractor()
        var muxer: android.media.MediaMuxer? = null
        try {
            extractor.setDataSource(source.path)
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME) == android.media.MediaFormat.MIMETYPE_AUDIO_OPUS
            } ?: return false
            extractor.selectTrack(index)
            val output = android.media.MediaMuxer(target.path, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
            muxer = output
            val track = output.addTrack(extractor.getTrackFormat(index))
            output.start()
            val buffer = java.nio.ByteBuffer.allocate(1 shl 20)
            val info = android.media.MediaCodec.BufferInfo()
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) {
                    break
                }
                val flags = if (extractor.sampleFlags and android.media.MediaExtractor.SAMPLE_FLAG_SYNC != 0) android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0, size, extractor.sampleTime, flags)
                output.writeSampleData(track, buffer, info)
                extractor.advance()
            }
            output.stop()
            return target.length() > 0
        } catch (e: Exception) {
            Log.w(TAG, "remux to ogg failed", e)
            target.delete()
            return false
        } finally {
            runCatching { muxer?.release() }
            extractor.release()
        }
    }

    private suspend fun downloadSoulseek(job: PhoneJob) {
        val user = job.username ?: throw IllegalStateException("нет пира")
        val directory = job.directory ?: throw IllegalStateException("нет папки")
        patch(job.id) { it.copy(note = "подключаюсь к Soulseek…") }
        LocalSoulseek.connect()
        patch(job.id) { it.copy(note = "открываю папку у $user…") }
        val listing = LocalSoulseek.folderFiles(user, directory) ?: job.files.orEmpty()
        val wanted = listing
            .filter { it.extension in LocalSoulseek.AUDIO_EXTENSIONS || (it.extension in LocalSoulseek.EXTRA_EXTENSIONS && it.size <= LocalSoulseek.MAX_EXTRA_SIZE) }
            .distinctBy { it.baseName.lowercase() }
            .sortedBy { it.filename.lowercase() }
        val audioCount = wanted.count { it.extension in LocalSoulseek.AUDIO_EXTENSIONS }
        if (audioCount == 0) {
            throw IllegalStateException("в папке нет аудиофайлов")
        }
        val folder = File(File(context.filesDir, "soulseek"), job.id.toString())
        folder.mkdirs()
        val total = wanted.sumOf { it.size }
        var finished = 0L
        var audioFailed = 0
        var lastError: String? = null
        var lastBytes = 0L
        var lastTime = System.currentTimeMillis()
        var speed = 0.0
        patch(job.id) { it.copy(size = total, note = "жду очередь у $user…") }
        for ((position, file) in wanted.withIndex()) {
            val target = File(folder, file.baseName)
            if (target.exists() && target.length() == file.size) {
                finished += file.size
                continue
            }
            try {
                LocalSoulseek.download(user, file.filename, target) { received, place ->
                    val now = System.currentTimeMillis()
                    val done = finished + received
                    if (now - lastTime >= 1000) {
                        speed = (done - lastBytes).coerceAtLeast(0) * 1000.0 / (now - lastTime)
                        lastBytes = done
                        lastTime = now
                    }
                    val note = when {
                        place != null && received == 0L -> "в очереди у $user: место $place"
                        received == 0L -> "жду отдачу у $user · файл ${position + 1} из ${wanted.size}"
                        else -> "файл ${position + 1} из ${wanted.size}"
                    }
                    patch(job.id) { it.copy(progress = if (total > 0) done.toDouble() / total else 0.0, speed = speed, note = note) }
                }
                finished += file.size
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "soulseek file ${file.filename} failed: ${e.message}")
                lastError = e.message
                if (file.extension in LocalSoulseek.AUDIO_EXTENSIONS) {
                    audioFailed += 1
                    if (audioFailed == audioCount) {
                        throw IllegalStateException(lastError ?: "ничего не скачалось")
                    }
                }
            }
        }
        patch(job.id) { it.copy(status = "importing", progress = 1.0, speed = null, note = null) }
        val (fallbackArtist, fallbackAlbum) = guessArtistAlbum(directory)
        importFolder(folder, fallbackArtist, fallbackAlbum)
        folder.deleteRecursively()
        if (audioFailed > 0) {
            patch(job.id) { it.copy(error = "не скачалось $audioFailed из $audioCount: ${lastError.orEmpty()}") }
        }
    }

    private fun guessArtistAlbum(directory: String): Pair<String?, String?> {
        val parts = directory.split('\\').filter { it.isNotBlank() }
        val name = parts.lastOrNull() ?: return null to null
        val parent = if (parts.size > 1) parts[parts.size - 2] else null
        val cleaned = name.replace(Regex("""\s*[\[(][^\])]*(flac|mp3|kbps|bit|khz|web|cd|vinyl)[^\])]*[\])]""", RegexOption.IGNORE_CASE), "").trim()
        val pieces = cleaned.split(" - ").map { it.trim() }.filter { it.isNotEmpty() }
        if (pieces.size >= 2) {
            val first = pieces.first()
            if (first.matches(Regex("""\d{4}"""))) {
                return parent to pieces.drop(1).joinToString(" - ")
            }
            val album = pieces.drop(1).joinToString(" - ").replace(Regex("""^\d{4}\s*-\s*"""), "")
            return first to album
        }
        val album = cleaned.replace(Regex("""^[\[(]?\d{4}[\])]?\s*[-.]?\s*"""), "").ifBlank { cleaned }
        return parent to album
    }

    private fun importFolder(folder: File, fallbackArtist: String? = null, fallbackAlbum: String? = null) {
        val scan = LocalScanner.scanDir(folder, context, emptySet())
        if (scan.items.isEmpty()) {
            throw IllegalStateException("в раздаче нет аудиофайлов")
        }
        val items = scan.items.map { item -> withFallback(item, fallbackArtist, fallbackAlbum) }
        val result = App.db.importTracks(items) { }
        if (result.added + result.updated == 0 && result.errors.isNotEmpty()) {
            throw IllegalStateException(result.errors.first())
        }
        rebuild()
    }

    private fun withFallback(item: LocalDb.ImportedAudio, fallbackArtist: String?, fallbackAlbum: String?): LocalDb.ImportedAudio {
        val file = item.sourceFile ?: return item
        val artist = if (item.artist == UNKNOWN_ARTIST && fallbackArtist != null) fallbackArtist else item.artist
        val album = if (item.album == UNKNOWN_ALBUM && fallbackAlbum != null) fallbackAlbum else item.album
        var title = item.title
        var trackNo = item.trackNo
        if (title == file.nameWithoutExtension) {
            val match = Regex("""^(?:\d-)?(\d{1,4})[\s._-]+(?:-\s*)?(.+)$""").find(title)
            if (match != null) {
                val digits = match.groupValues[1]
                trackNo = trackNo ?: digits.toIntOrNull()?.let { if (digits.length > 2) it % 100 else it }
                title = match.groupValues[2].trim()
            }
            val prefix = "$artist - "
            if (title.startsWith(prefix, ignoreCase = true)) {
                title = title.substring(prefix.length).trim()
            }
        }
        if (artist == item.artist && album == item.album && title == item.title && trackNo == item.trackNo) {
            return item
        }
        if (album != item.album || artist != item.artist) {
            CoverExtractor.importCover(context, file, item.albumArtist ?: artist, album, null)
        }
        return item.copy(artist = artist, album = album, title = title, trackNo = trackNo)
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
