package cheese.nia.player.data.scan

import android.content.Context
import android.util.Log
import cheese.nia.player.App
import java.io.File

class LibraryScanResult(val groups: Int, val read: Int, val removed: Int, val adoptedCopies: Int)

object LibraryScan {
    private const val TAG = "LibraryScan"
    private const val SCANNER_VERSION = 2
    private const val PREFS = "nia_music"
    private const val KEY_VERSION = "scanner_version"
    private val lock = Any()

    fun run(context: Context, root: File = LocalScanner.defaultMusicDir, full: Boolean = false, progress: (ScanProgress) -> Unit = { }): LibraryScanResult {
        synchronized(lock) {
            if (!root.isDirectory) {
                return LibraryScanResult(0, 0, 0, 0)
            }
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val outdated = prefs.getInt(KEY_VERSION, 0) < SCANNER_VERSION
            val fullScan = full || outdated
            val rootPrefix = root.absolutePath + "/"
            val groups = LocalScanner.collect(root)
            val known = App.db.scannedSources(rootPrefix)
            val sourcesByFile = HashMap<String, MutableList<String>>()
            for (source in known.keys) {
                sourcesByFile.getOrPut(source.substringBefore('#')) { ArrayList() }.add(source)
            }
            val seen = HashSet<String>()
            val signatures = HashSet<String>()
            var read = 0
            for ((index, group) in groups.values.withIndex()) {
                for (file in group.audio) {
                    signatures.add("${file.length()}:${file.lastModified()}")
                }
                val mtime = group.mtime
                val knownSources = group.audio.flatMap { sourcesByFile[it.absolutePath].orEmpty() }
                val unchanged = !fullScan &&
                    group.audio.all { sourcesByFile.containsKey(it.absolutePath) } &&
                    knownSources.all { known[it]?.mtime == mtime }
                if (unchanged) {
                    seen.addAll(knownSources)
                    continue
                }
                try {
                    val items = LocalScanner.readGroup(context, group) { name ->
                        progress(ScanProgress(groups.size, index + 1, name))
                    }
                    App.db.upsertScanned(items, known)
                    for (item in items) {
                        seen.add(item.source ?: item.sourceFile?.absolutePath.orEmpty())
                    }
                    read += items.size
                } catch (e: Exception) {
                    Log.w(TAG, "failed to read ${group.albumDir}", e)
                    seen.addAll(knownSources)
                }
            }
            val missing = known.filterKeys { it !in seen }.values.map { it.id }
            App.db.deleteTracksByIds(missing)
            val purged = App.db.purgeCopies(signatures)
            if (outdated) {
                prefs.edit().putInt(KEY_VERSION, SCANNER_VERSION).apply()
            }
            if (read > 0 || missing.isNotEmpty() || purged > 0 || fullScan) {
                App.db.rebuildLibrary()
                App.libraryTick.value++
            }
            Log.i(TAG, "groups=${groups.size} read=$read removed=${missing.size} purgedCopies=$purged")
            return LibraryScanResult(groups.size, read, missing.size, purged)
        }
    }
}
