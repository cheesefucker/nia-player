package cheese.nia.player.data.share

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cheese.nia.player.App
import cheese.nia.player.data.db.LocalDb
import cheese.nia.player.i18n.tr
import java.io.File
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ShareFileProvider : FileProvider()

/** Sends library tracks and whole albums (as a zip) to other apps through the system share sheet. */
object LibraryShare {
    private const val TAG = "LibraryShare"
    private const val STALE_MS = 6 * 60 * 60 * 1000L
    private const val MAX_FOLDER_IMAGE = 15L * 1024 * 1024
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val packing = MutableStateFlow<Long?>(null)

    /** Id of the album being packed into a zip, null when idle. */
    val packingAlbum: StateFlow<Long?> = packing

    fun canShareTrack(path: String?, clipStart: Double?): Boolean {
        return path != null && clipStart == null
    }

    fun shareTrack(context: Context, path: String, title: String) {
        scope.launch {
            val uri = withContext(Dispatchers.IO) {
                runCatching { exposed(context, File(path)) }.onFailure { Log.w(TAG, "cannot expose $path", it) }.getOrNull()
            }
            if (uri == null) {
                notify(context, tr("Файл трека не найден"))
                return@launch
            }
            send(context, listOf(uri), mimeOf(File(path).extension), title)
        }
    }

    fun shareAlbum(context: Context, albumId: Long) {
        if (packing.value != null) {
            return
        }
        packing.value = albumId
        scope.launch {
            try {
                val zip = withContext(Dispatchers.IO) { packAlbum(context, albumId) }
                if (zip == null) {
                    notify(context, tr("У альбома нет файлов на телефоне"))
                    return@launch
                }
                val uri = withContext(Dispatchers.IO) { exposed(context, zip) }
                send(context, listOf(uri), "application/zip", zip.nameWithoutExtension)
            } catch (e: Exception) {
                Log.w(TAG, "album $albumId share failed", e)
                notify(context, tr("Не удалось упаковать альбом"))
            } finally {
                packing.value = null
            }
        }
    }

    private fun send(context: Context, uris: List<Uri>, mime: String, title: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uris.first())
            putExtra(Intent.EXTRA_TITLE, title)
            clipData = ClipData.newRawUri(title, uris.first())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, tr("Поделиться")).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(chooser)
    }

    private fun notify(context: Context, text: String) {
        android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
    }

    private fun authority(context: Context): String {
        return context.packageName + ".share"
    }

    private fun shareDir(context: Context): File {
        return File(context.cacheDir, "share").also { it.mkdirs() }
    }

    private fun exposed(context: Context, file: File): Uri {
        try {
            return FileProvider.getUriForFile(context, authority(context), file)
        } catch (e: IllegalArgumentException) {
            val copy = File(File(shareDir(context), System.currentTimeMillis().toString()).also { it.mkdirs() }, file.name)
            file.copyTo(copy, overwrite = true)
            return FileProvider.getUriForFile(context, authority(context), copy)
        }
    }

    private fun pruneShareDir(context: Context) {
        val now = System.currentTimeMillis()
        for (child in shareDir(context).listFiles().orEmpty()) {
            if (now - child.lastModified() > STALE_MS) {
                child.deleteRecursively()
            }
        }
    }

    private fun packAlbum(context: Context, albumId: Long): File? {
        pruneShareDir(context)
        val tracks = App.db.localTracksByAlbum(albumId).filter { File(it.path).isFile }
        if (tracks.isEmpty()) {
            return null
        }
        val first = tracks.first()
        val albumArtist = App.db.albumArtists(albumId).joinToString(", ") { it.second }.ifBlank { first.artist }
        val folderName = safeName(buildString {
            append(albumArtist).append(" - ").append(first.album)
            val year = tracks.firstNotNullOfOrNull { it.year }
            if (year != null) {
                append(" (").append(year).append(')')
            }
        })
        val files = tracks.map { File(it.path) }.distinct()
        val base = commonDir(files)
        val entries = LinkedHashMap<String, File>()
        for (file in files) {
            entries[uniqueEntry(entries, relative(base, file))] = file
        }
        val dirs = files.mapNotNull { it.parentFile }.distinct()
        var hasCue = false
        for (dir in dirs) {
            for (extra in dir.listFiles().orEmpty()) {
                val extension = extra.extension.lowercase(Locale.ROOT)
                val wanted = extra.isFile && (extension == "cue" || (extension in IMAGE_EXTENSIONS && extra.length() <= MAX_FOLDER_IMAGE))
                if (wanted && extra !in entries.values) {
                    entries[uniqueEntry(entries, relative(base, extra))] = extra
                    hasCue = hasCue || extension == "cue"
                }
            }
        }
        val generatedCues = if (hasCue) emptyMap() else cueSheets(tracks, albumArtist, base)
        val hasImage = entries.keys.any { it.substringAfterLast('.').lowercase(Locale.ROOT) in IMAGE_EXTENSIONS }
        val cover = App.db.albumCover(albumId)?.removePrefix("file://")?.let { File(it) }?.takeIf { it.isFile }
        if (!hasImage && cover != null) {
            entries[uniqueEntry(entries, "cover." + imageExtension(cover))] = cover
        }
        val target = File(File(shareDir(context), System.currentTimeMillis().toString()).also { it.mkdirs() }, "$folderName.zip")
        ZipOutputStream(target.outputStream().buffered(1 shl 16)).use { zip ->
            zip.setLevel(Deflater.NO_COMPRESSION)
            for ((name, file) in entries) {
                zip.putNextEntry(ZipEntry("$folderName/$name").apply { time = file.lastModified() })
                file.inputStream().use { it.copyTo(zip, 1 shl 16) }
                zip.closeEntry()
            }
            for ((name, text) in generatedCues) {
                zip.putNextEntry(ZipEntry("$folderName/${uniqueEntry(entries, name)}"))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        return target
    }

    /** Library copies of CUE albums keep only the image file, so the sheet is rebuilt from the track clips. */
    private fun cueSheets(tracks: List<LocalDb.LocalTrack>, albumArtist: String, base: File?): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        val clipped = tracks.filter { it.clipStart != null }.groupBy { it.path }
        for ((path, clips) in clipped) {
            val file = File(path)
            val text = buildString {
                append("PERFORMER ").append(quoted(albumArtist)).append('\n')
                append("TITLE ").append(quoted(clips.first().album)).append('\n')
                append("FILE ").append(quoted(file.name)).append(" WAVE\n")
                clips.sortedBy { it.clipStart ?: 0.0 }.forEachIndexed { index, track ->
                    append("  TRACK ").append("%02d".format(index + 1)).append(" AUDIO\n")
                    append("    TITLE ").append(quoted(track.title)).append('\n')
                    append("    PERFORMER ").append(quoted(track.artist)).append('\n')
                    append("    INDEX 01 ").append(cueTime(track.clipStart ?: 0.0)).append('\n')
                }
            }
            val name = relative(base, file).substringBeforeLast('.') + ".cue"
            result[name] = text
        }
        return result
    }

    private fun cueTime(seconds: Double): String {
        val frames = Math.round(seconds * 75)
        return "%02d:%02d:%02d".format(frames / 75 / 60, frames / 75 % 60, frames % 75)
    }

    private fun quoted(text: String): String {
        return "\"" + text.replace('"', '\'') + "\""
    }

    private fun commonDir(files: List<File>): File? {
        var common: File? = files.first().parentFile
        for (file in files) {
            while (common != null && !file.absolutePath.startsWith(common.absolutePath + File.separator)) {
                common = common.parentFile
            }
        }
        return common
    }

    private fun relative(base: File?, file: File): String {
        if (base == null) {
            return file.name
        }
        return file.absolutePath.removePrefix(base.absolutePath).trimStart(File.separatorChar)
    }

    private fun uniqueEntry(entries: Map<String, File>, name: String): String {
        if (name !in entries) {
            return name
        }
        val stem = name.substringBeforeLast('.')
        val extension = name.substringAfterLast('.', "")
        var index = 2
        while (true) {
            val candidate = if (extension.isEmpty()) "$stem ($index)" else "$stem ($index).$extension"
            if (candidate !in entries) {
                return candidate
            }
            index++
        }
    }

    private fun imageExtension(file: File): String {
        val header = ByteArray(4)
        val read = runCatching { file.inputStream().use { it.read(header) } }.getOrDefault(0)
        if (read >= 4 && header[0] == 0x89.toByte() && header[1] == 'P'.code.toByte()) {
            return "png"
        }
        if (read >= 4 && header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte()) {
            return "webp"
        }
        return "jpg"
    }

    private fun safeName(name: String): String {
        return name.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), "_").trim().trimEnd('.').take(120).ifBlank { "album" }
    }

    private fun mimeOf(extension: String): String {
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension.lowercase(Locale.ROOT)) ?: "audio/*"
    }
}
