package cheese.nia.player.data.share

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import cheese.nia.player.data.db.LocalDb
import java.io.File
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.ZipFile

/** A file another app handed over, waiting to be copied in while the read grant is still valid. */
class IncomingFile(val uri: Uri, val name: String, val size: Long?, val kind: Kind) {
    enum class Kind { AUDIO, ZIP, TORRENT, EXTRA }
}

/** Classifies shared or opened files and unpacks them into a staging folder for the library import. */
object SharedImport {
    private const val BUFFER = 1 shl 16
    private val ZIP_TYPES = setOf("application/zip", "application/x-zip-compressed", "application/x-zip", "multipart/x-zip")
    private val EXTRA_EXTENSIONS = setOf("cue", "jpg", "jpeg", "png", "webp")
    private val UNSAFE = Regex("[\\\\/:*?\"<>|\\x00-\\x1f]")

    fun describe(context: Context, uri: Uri): IncomingFile? {
        var name: String? = null
        var size: Long? = null
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    name = cursor.getString(0)?.takeIf { it.isNotBlank() }
                    size = if (cursor.isNull(1)) null else cursor.getLong(1).takeIf { it > 0 }
                }
            }
        }
        val fileName = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()?.lowercase(Locale.ROOT).orEmpty()
        val extension = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val kind = when {
            mime == "application/x-bittorrent" || extension == "torrent" -> IncomingFile.Kind.TORRENT
            mime in ZIP_TYPES || extension == "zip" -> IncomingFile.Kind.ZIP
            extension in LocalDb.AUDIO_EXTENSIONS -> IncomingFile.Kind.AUDIO
            extension in EXTRA_EXTENSIONS -> IncomingFile.Kind.EXTRA
            mime.startsWith("audio/") -> IncomingFile.Kind.AUDIO
            else -> return null
        }
        val named = if (kind == IncomingFile.Kind.AUDIO && extension !in LocalDb.AUDIO_EXTENSIONS) {
            fileName + "." + (android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "mp3")
        } else {
            fileName
        }
        return IncomingFile(uri, named, size, kind)
    }

    /** Copies the files into [folder]; each zip is unpacked into its own subfolder named after the archive. */
    fun stage(context: Context, files: List<IncomingFile>, folder: File, onProgress: (Long, Long?, String) -> Unit) {
        folder.mkdirs()
        val total = files.sumOf { it.size ?: 0L }.takeIf { files.all { file -> file.size != null } }
        var done = 0L
        for (file in files) {
            val stream = context.contentResolver.openInputStream(file.uri) ?: throw IllegalStateException(file.name)
            val target = if (file.kind == IncomingFile.Kind.ZIP) {
                File(folder, ".${System.nanoTime()}.zip")
            } else {
                unique(File(folder, safe(file.name)))
            }
            stream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) {
                            break
                        }
                        output.write(buffer, 0, read)
                        done += read
                        onProgress(done, total, file.name)
                    }
                }
            }
            if (file.kind == IncomingFile.Kind.ZIP) {
                try {
                    unzip(target, unique(File(folder, safe(file.name.substringBeforeLast('.')))))
                } finally {
                    target.delete()
                }
            }
        }
    }

    fun hasAudio(folder: File): Boolean {
        return folder.walkTopDown().any { it.isFile && !it.name.startsWith(".") && it.extension.lowercase(Locale.ROOT) in LocalDb.AUDIO_EXTENSIONS }
    }

    private fun unzip(archive: File, target: File) {
        try {
            extract(archive, target, Charsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            target.deleteRecursively()
            extract(archive, target, Charset.forName("CP866"))
        } catch (e: java.util.zip.ZipException) {
            target.deleteRecursively()
            extract(archive, target, Charset.forName("CP866"))
        }
    }

    private fun extract(archive: File, target: File, charset: Charset) {
        target.mkdirs()
        val root = target.canonicalPath + File.separator
        ZipFile(archive, charset).use { zip ->
            for (entry in zip.entries()) {
                val path = entry.name.replace('\\', '/')
                val extension = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val wanted = !entry.isDirectory && !path.startsWith("__MACOSX/") && (extension in LocalDb.AUDIO_EXTENSIONS || extension in EXTRA_EXTENSIONS)
                if (wanted) {
                    val out = File(target, path.split('/').filter { it.isNotBlank() && it != "." && it != ".." }.joinToString(File.separator) { safe(it) })
                    if (out.canonicalPath.startsWith(root)) {
                        out.parentFile?.mkdirs()
                        zip.getInputStream(entry).use { input ->
                            out.outputStream().use { output -> input.copyTo(output, BUFFER) }
                        }
                        if (entry.time > 0) {
                            out.setLastModified(entry.time)
                        }
                    }
                }
            }
        }
    }

    private fun unique(file: File): File {
        if (!file.exists()) {
            return file
        }
        val parent = file.parentFile
        var index = 2
        while (true) {
            val name = if (file.extension.isEmpty()) "${file.name} ($index)" else "${file.nameWithoutExtension} ($index).${file.extension}"
            val candidate = File(parent, name)
            if (!candidate.exists()) {
                return candidate
            }
            index++
        }
    }

    private fun safe(name: String): String {
        return name.replace(UNSAFE, "_").trim().trimStart('.').take(150).ifBlank { "file" }
    }
}
