package cheese.nia.player.data.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import cheese.nia.player.App
import cheese.nia.player.data.db.LocalDb
import cheese.nia.player.data.scan.LocalScanner
import java.io.File

/** Удаляет альбом с телефона вместе с файлами. */
object AlbumRemoval {
    class PhoneResult(val removed: Int, val failed: Int)

    fun phoneTrackCount(localAlbumId: Long): Int = App.db.tracksOfAlbum(localAlbumId).size

    suspend fun removeFromPhone(localAlbumId: Long): PhoneResult = withContext(Dispatchers.IO) {
        val tracks = App.db.tracksOfAlbum(localAlbumId)
        val removedIds = ArrayList<Long>()
        val folders = HashSet<File>()
        var failed = 0
        for ((path, group) in tracks.groupBy { it.second }) {
            val file = path?.let { File(it) }
            if (file == null || !file.exists() || file.delete()) {
                removedIds.addAll(group.map { it.first })
                file?.parentFile?.let { folders.add(it) }
            } else {
                failed += group.size
            }
        }
        App.db.deleteTracksByIds(removedIds)
        for (folder in folders) {
            pruneFolder(folder)
        }
        App.db.rebuildLibrary()
        App.libraryTick.value++
        PhoneResult(removedIds.size, failed)
    }

    private fun pruneFolder(folder: File) {
        val protected = listOf(LocalScanner.defaultMusicDir, App.context.filesDir, File(App.context.filesDir, "library"), File(App.context.filesDir, "library/peers"))
        if (protected.any { it.absolutePath == folder.absolutePath }) {
            return
        }
        val children = folder.listFiles() ?: return
        val keeps = children.any { it.isDirectory || it.extension.lowercase() in LocalDb.AUDIO_EXTENSIONS }
        if (!keeps) {
            folder.deleteRecursively()
        }
    }
}
