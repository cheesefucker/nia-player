package ru.ponos.music.data.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.db.LibraryBuilder
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.data.scan.LocalScanner
import java.io.File

/** Deletes an album from the phone or from the PC. */
object AlbumRemoval {
    class PhoneResult(val removed: Int, val failed: Int)

    fun localAlbumFor(artist: String, title: String): Long? {
        val key = LibraryBuilder.albumMergeKey(artist, title)
        return App.db.localAlbums().firstOrNull { LibraryBuilder.albumMergeKey(it.artist, it.title) == key }?.id
    }

    fun remoteAlbumFor(artist: String, title: String): Long? {
        val key = LibraryBuilder.albumMergeKey(artist, title)
        val cached = App.remoteAlbumsCache.value?.items ?: return null
        return cached.firstOrNull { LibraryBuilder.albumMergeKey(it.artist, it.title) == key }?.id
    }

    fun phoneTrackCount(localAlbumId: Long?, remoteTrackIds: Collection<Long>): Int {
        val ids = HashSet<Long>()
        if (localAlbumId != null) {
            App.db.ownTracksOfAlbum(localAlbumId).forEach { ids.add(it.first) }
            App.db.pulledTracksOfAlbum(localAlbumId).forEach { ids.add(it.first) }
        }
        App.db.pulledTracksByRemote(remoteTrackIds).forEach { ids.add(it.first) }
        return ids.size
    }

    suspend fun removeFromPhone(localAlbumId: Long?, remoteTrackIds: Collection<Long>): PhoneResult = withContext(Dispatchers.IO) {
        val pulled = LinkedHashMap<Long, Long?>()
        if (localAlbumId != null) {
            App.db.pulledTracksOfAlbum(localAlbumId).forEach { pulled[it.first] = it.second }
        }
        App.db.pulledTracksByRemote(remoteTrackIds).forEach { pulled[it.first] = it.second }
        val own = if (localAlbumId != null) App.db.ownTracksOfAlbum(localAlbumId) else emptyList()
        val removedIds = ArrayList<Long>()
        val folders = HashSet<File>()
        var failed = 0
        for ((path, tracks) in own.groupBy { it.second }) {
            val file = path?.let { File(it) }
            if (file == null || !file.exists() || file.delete()) {
                removedIds.addAll(tracks.map { it.first })
                file?.parentFile?.let { folders.add(it) }
            } else {
                failed += tracks.size
            }
        }
        App.db.deleteTracksByIds(removedIds)
        for (folder in folders) {
            pruneFolder(folder)
        }
        SyncManager.removePulled(App.db, pulled.map { it.key to it.value })
        if (pulled.isEmpty()) {
            App.db.rebuildLibrary()
        }
        AlbumDownloads.changed.intValue++
        App.libraryTick.value++
        PhoneResult(removedIds.size + pulled.size, failed)
    }

    suspend fun removeFromPc(remoteAlbumId: Long) = withContext(Dispatchers.IO) {
        Api.deleteAlbum(remoteAlbumId)
        App.remoteAlbumsCache.value = null
        App.remoteArtistsCache.value = null
        App.refreshRemoteAlbums()
        App.refreshRemoteArtists()
        App.libraryTick.value++
    }

    private fun pruneFolder(folder: File) {
        val protected = listOf(LocalScanner.defaultMusicDir, App.context.filesDir, File(App.context.filesDir, "library"))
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
