package cheese.nia.player.data.scan

import android.content.Context
import cheese.nia.player.data.db.LibraryBuilder
import java.io.File

object CoverExtractor {

    private val FOLDER_COVER_NAMES = listOf("cover", "folder", "front", "обложка", "album", "albumart")
    private val SCANS_DIR_RE = Regex(
        "^(scans?|covers?|artwork|art|images?|сканы|скан|обложк[аи]|буклет)$",
        RegexOption.IGNORE_CASE,
    )
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

    private fun coversRoot(context: Context): File = File(context.filesDir, "covers").also { it.mkdirs() }

    private fun cacheFile(context: Context, albumKey: String): File = File(coversRoot(context), albumKey + ".img")

    fun coverForAlbum(context: Context, albumKey: String): String? {
        val file = cacheFile(context, albumKey)
        return if (file.exists() && file.length() > 0) file.absolutePath else null
    }

    fun importCover(context: Context, source: File, credit: String, album: String, embedded: ByteArray?) {
        val key = LibraryBuilder.albumKey(credit, album)
        val target = cacheFile(context, key)
        if (target.exists() && target.length() > 0) return
        val data = (embedded ?: findFolderImage(source.parentFile))
        if (data == null) return
        try {
            target.outputStream().use { it.write(data) }
        } catch (e: Exception) {
        }
    }

    fun resolve(context: Context, albumKey: String, legacyKeys: List<String>, sample: File?, albumDir: File?): String? {
        val target = cacheFile(context, albumKey)
        if (target.exists() && target.length() > 0) {
            return target.absolutePath
        }
        val data = sample?.let { embedded(context, it) }
            ?: findFolderImage(albumDir)
            ?: sample?.parentFile?.takeIf { it != albumDir }?.let { findFolderImage(it) }
        if (data != null) {
            return runCatching {
                target.outputStream().use { it.write(data) }
                target.absolutePath
            }.getOrNull()
        }
        for (legacy in legacyKeys) {
            val file = cacheFile(context, legacy)
            if (file.exists() && file.length() > 0 && legacy != albumKey) {
                return runCatching {
                    file.copyTo(target, overwrite = true)
                    target.absolutePath
                }.getOrNull()
            }
        }
        return null
    }

    fun pruneCache(context: Context, keep: Set<String>) {
        val files = coversRoot(context).listFiles() ?: return
        for (file in files) {
            if (file.name.endsWith(".img") && file.name.removeSuffix(".img") !in keep) {
                file.delete()
            }
        }
    }

    private fun embedded(context: Context, file: File): ByteArray? {
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, android.net.Uri.fromFile(file))
            retriever.embeddedPicture
        } catch (e: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun findFolderImage(dir: File?): ByteArray? {
        if (dir == null || !dir.isDirectory) return null
        val images = imagesIn(dir)
        val pick = pickImage(images, allowAny = true)
        if (pick != null) return readImage(pick)
        val scanDirs = dir.listFiles()
            ?.filter { it.isDirectory && SCANS_DIR_RE.matches(it.name) }
            .orEmpty()
        for (scanDir in scanDirs) {
            val found = pickImage(imagesIn(scanDir), allowAny = false)
            if (found != null) return readImage(found)
        }
        val parent = dir.parentFile
        if (parent != null && parent.isDirectory) {
            val found = pickImage(imagesIn(parent), allowAny = false)
            if (found != null) return readImage(found)
        }
        return null
    }

    private fun imagesIn(dir: File): List<File> {
        val children = dir.listFiles()?.toList() ?: emptyList()
        return children.filter { it.isFile && it.extension.lowercase() in IMAGE_EXTENSIONS }
    }

    private fun pickImage(images: List<File>, allowAny: Boolean): File? {
        for (name in FOLDER_COVER_NAMES) {
            val match = images.firstOrNull { it.nameWithoutExtension.equals(name, ignoreCase = true) }
            if (match != null) return match
        }
        for (name in FOLDER_COVER_NAMES) {
            val match = images.firstOrNull { it.nameWithoutExtension.contains(name, ignoreCase = true) }
            if (match != null) return match
        }
        if (allowAny && images.isNotEmpty()) {
            return images.maxByOrNull { it.length() }
        }
        return null
    }

    private fun readImage(file: File): ByteArray? =
        try {
            file.readBytes()
        } catch (e: Exception) {
            null
        }
}
