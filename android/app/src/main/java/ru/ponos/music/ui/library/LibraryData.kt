package ru.ponos.music.ui.library

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.db.LibraryBuilder
import ru.ponos.music.data.peers.PeerCatalog
import ru.ponos.music.player.PlayItem

object History {
    private const val PREFS = "ponos_history"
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
        if (item.isPeer || item.isYoutube) {
            return null
        }
        val remote = item.albumId
        if (remote != null) {
            return "r$remote"
        }
        return null
    }
}

class LibraryStats(val artists: Int, val albums: Int, val tracks: Int, val duration: Double, val size: Long)

object LibraryData {

    suspend fun albums(): List<AlbumEntry> {
        return withContext(Dispatchers.IO) {
            val local = App.db.localAlbums()
            val remote = App.remoteAlbumsCache.value?.items ?: emptyList()
            val remoteCovers = HashMap<String, String?>()
            for (album in remote) {
                remoteCovers[LibraryBuilder.albumMergeKey(album.artist, album.title)] =
                    if (album.has_cover == 1) Api.albumCoverUrl(album.id) else null
            }
            val localEntries = local.map {
                val key = LibraryBuilder.albumMergeKey(it.artist, it.title)
                val entry = AlbumEntry.fromLocal(it, remoteCovers[key])
                if (remoteCovers.containsKey(key)) entry.copy(onPc = true) else entry
            }
            val localKeys = local.map { LibraryBuilder.albumMergeKey(it.artist, it.title) }.toSet()
            val remoteEntries = remote
                .filter { LibraryBuilder.albumMergeKey(it.artist, it.title) !in localKeys }
                .map { AlbumEntry.fromRemote(it) }
            val coveredKeys = localKeys + remote.map { LibraryBuilder.albumMergeKey(it.artist, it.title) }.toSet()
            val peerEntries = PeerCatalog.peerAlbums()
                .filter { LibraryBuilder.albumMergeKey(it.artist, it.title) !in coveredKeys }
                .map { AlbumEntry.fromPeer(it) }
            (localEntries + remoteEntries + peerEntries).sortedByDescending { it.addedAt }
        }
    }

    suspend fun stats(albums: List<AlbumEntry>): LibraryStats {
        return withContext(Dispatchers.IO) {
            val remote = try {
                if (Api.isConfigured()) Api.stats() else null
            } catch (e: Exception) {
                null
            }
            val local = App.db.localStats()
            val artists = albums.map { it.artist.lowercase() }.toSet().size
            LibraryStats(
                artists = maxOf(artists, remote?.artists ?: 0),
                albums = albums.size,
                tracks = albums.sumOf { it.trackCount },
                duration = albums.sumOf { it.duration },
                size = maxOf(local.size, remote?.size ?: 0L),
            )
        }
    }
}
