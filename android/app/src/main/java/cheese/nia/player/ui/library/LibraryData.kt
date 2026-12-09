package cheese.nia.player.ui.library

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import cheese.nia.player.App
import cheese.nia.player.data.db.LibraryBuilder
import cheese.nia.player.data.peers.PeerCatalog
import cheese.nia.player.player.PlayItem

object History {
    private const val PREFS = "nia_history"
    private const val KEY = "albums"
    private const val LIMIT = 100

    private lateinit var context: Context

    fun init(context: Context) {
        this.context = context.applicationContext
    }

    fun read(): List<String> {
        if (!::context.isInitialized) {
            return emptyList()
        }
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()
        return raw.split(',').filter { it.isNotBlank() }
    }

    fun record(item: PlayItem) {
        val key = albumKey(item) ?: return
        val history = read()
        if (history.firstOrNull() == key) {
            return
        }
        val next = (listOf(key) + history.filter { it != key }).take(LIMIT)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, next.joinToString(",")).apply()
    }

    private fun albumKey(item: PlayItem): String? {
        val local = item.localAlbumId
        if (local != null) {
            return "l$local"
        }
        return null
    }
}

class LibraryStats(val artists: Int, val albums: Int, val tracks: Int, val duration: Double, val size: Long)

object LibraryData {

    suspend fun albums(): List<AlbumEntry> {
        return withContext(Dispatchers.IO) {
            val local = App.db.localAlbums()
            val localEntries = local.map { AlbumEntry.fromLocal(it) }
            val localKeys = local.map { LibraryBuilder.albumMergeKey(it.artist, it.title) }.toSet()
            val peerEntries = PeerCatalog.peerAlbums()
                .filter { LibraryBuilder.albumMergeKey(it.artist, it.title) !in localKeys }
                .map { AlbumEntry.fromPeer(it) }
            (localEntries + peerEntries).sortedByDescending { it.addedAt }
        }
    }

    suspend fun stats(albums: List<AlbumEntry>): LibraryStats {
        return withContext(Dispatchers.IO) {
            val local = App.db.localStats()
            val artists = albums.map { it.artist.lowercase() }.toSet().size
            LibraryStats(
                artists = artists,
                albums = albums.size,
                tracks = albums.sumOf { it.trackCount },
                duration = albums.sumOf { it.duration },
                size = local.size,
            )
        }
    }
}
