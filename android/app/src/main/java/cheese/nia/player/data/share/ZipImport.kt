package cheese.nia.player.data.share

import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import cheese.nia.player.App
import cheese.nia.player.data.db.LibraryBuilder
import cheese.nia.player.data.db.LocalDb
import cheese.nia.player.data.scan.CoverExtractor
import cheese.nia.player.data.scan.LocalScanner
import cheese.nia.player.i18n.tr
import java.io.File

enum class ZipPhase { READING, READY, IMPORTING, ERROR }

data class ZipImportState(
    val id: Long,
    val fileName: String,
    val folder: File,
    val phase: ZipPhase = ZipPhase.READING,
    val tracks: List<LocalDb.ImportedAudio> = emptyList(),
    val album: String = "",
    val albumArtist: String = "",
    val trackCount: Int = 0,
    val cover: File? = null,
    val duplicate: Boolean = false,
    val progress: Double = 0.0,
    val error: String? = null,
)

/** Preview and import of a single zip archive opened from another app: unpack, show, then import on confirm. */
object ZipImport {
    private const val TAG = "ZipImport"
    private val state = mutableStateOf<ZipImportState?>(null)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var nextId = 1L

    val pending: androidx.compose.runtime.State<ZipImportState?> = state

    fun start(context: Context, file: IncomingFile) {
        val app = context.applicationContext
        val id = nextId++
        val folder = File(File(app.filesDir, "zip-imports"), id.toString())
        state.value = ZipImportState(id = id, fileName = file.name, folder = folder)
        scope.launch {
            try {
                SharedImport.stage(app, listOf(file), folder) { _, _, _ -> }
                val content = extracted(folder)
                val items = LocalScanner.scanFolder(app, content, file.name.substringBeforeLast('.'))
                if (items.isEmpty()) {
                    throw IllegalStateException(tr("в присланном нет аудиофайлов"))
                }
                val (artist, album) = items.groupingBy { ((it.albumArtist ?: it.artist) to it.album) }.eachCount().maxByOrNull { it.value }?.key
                    ?: ((items.first().albumArtist ?: items.first().artist) to items.first().album)
                val albumTracks = items
                    .filter { ((it.albumArtist ?: it.artist) == artist && it.album == album) }
                    .sortedWith(compareBy<LocalDb.ImportedAudio> { it.discNo ?: 1 }.thenBy { it.trackNo ?: Int.MAX_VALUE }.thenBy { it.title })
                state.value = state.value?.copy(
                    phase = ZipPhase.READY,
                    tracks = albumTracks,
                    album = album,
                    albumArtist = artist,
                    trackCount = albumTracks.size,
                    cover = findCover(folder),
                    duplicate = albumInLibrary(album, artist),
                )
            } catch (e: Exception) {
                Log.w(TAG, "preview failed for ${file.name}", e)
                state.value = state.value?.copy(phase = ZipPhase.ERROR, error = e.message ?: tr("Ошибка"))
            }
        }
    }

    fun confirm() {
        val current = state.value ?: return
        if (current.phase != ZipPhase.READY) {
            return
        }
        state.value = current.copy(phase = ZipPhase.IMPORTING, progress = 0.0)
        scope.launch {
            try {
                val content = extracted(current.folder)
                val items = LocalScanner.scanFolder(App.context, content, current.fileName.substringBeforeLast('.'))
                if (items.isEmpty()) {
                    throw IllegalStateException(tr("в присланном нет аудиофайлов"))
                }
                val copied = items.map { it.copy(source = null, albumDir = null) }
                val result = App.db.importTracks(copied) { progress ->
                    state.value = state.value?.copy(progress = if (progress.total > 0) progress.current.toDouble() / progress.total else 0.0)
                }
                if (result.added + result.updated == 0 && result.errors.isNotEmpty()) {
                    throw IllegalStateException(result.errors.first())
                }
                for (item in copied.distinctBy { ((it.albumArtist ?: it.artist) to it.album) }) {
                    val source = item.sourceFile
                    if (source != null) {
                        CoverExtractor.importCover(App.context, source, item.albumArtist ?: item.artist, item.album, null)
                    }
                }
                App.db.rebuildLibrary()
                App.libraryTick.value++
                state.value = null
                current.folder.deleteRecursively()
            } catch (e: Exception) {
                Log.w(TAG, "import failed for ${current.fileName}", e)
                state.value = state.value?.copy(phase = ZipPhase.ERROR, error = e.message ?: tr("Ошибка"))
            }
        }
    }

    fun cancel() {
        val current = state.value ?: return
        if (current.phase == ZipPhase.IMPORTING) {
            return
        }
        current.folder.deleteRecursively()
        state.value = null
    }

    fun prune(context: Context) {
        val dir = File(context.applicationContext.filesDir, "zip-imports")
        for (child in dir.listFiles().orEmpty()) {
            child.deleteRecursively()
        }
    }

    private fun extracted(folder: File): File {
        return folder.listFiles()?.firstOrNull { it.isDirectory } ?: folder
    }

    private fun findCover(folder: File): File? {
        val images = folder.walkTopDown().filter { it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") }.toList()
        return images.firstOrNull { it.nameWithoutExtension.contains("cover", ignoreCase = true) }
            ?: images.firstOrNull { it.nameWithoutExtension.contains("folder", ignoreCase = true) }
            ?: images.maxByOrNull { it.length() }
    }

    private fun albumInLibrary(album: String, albumArtist: String): Boolean {
        val albumKey = LibraryBuilder.albumBaseKey(album)
        if (albumKey.isEmpty()) {
            return false
        }
        val artistKey = LibraryBuilder.compact(albumArtist)
        App.db.rawQuery("SELECT album, album_artist, artist FROM tracks WHERE is_local = 1").use { cursor ->
            while (cursor.moveToNext()) {
                if (LibraryBuilder.albumBaseKey(cursor.getString(0)) != albumKey) {
                    continue
                }
                val storedArtist = LibraryBuilder.compact(cursor.getString(2))
                val storedAlbumArtist = LibraryBuilder.compact(cursor.getString(1) ?: "")
                if (artistKey.isEmpty() || storedArtist == artistKey || storedAlbumArtist == artistKey) {
                    return true
                }
            }
        }
        return false
    }
}