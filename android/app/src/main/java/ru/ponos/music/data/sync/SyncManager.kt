package ru.ponos.music.data.sync

import android.content.Context
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.Track
import ru.ponos.music.data.db.LibraryBuilder
import ru.ponos.music.data.db.LocalDb
import java.io.File
import ru.ponos.music.i18n.trf

class PushResult(
    val pushed: Int,
    val matched: Int,
    val errors: List<String>,
    val failedIds: List<Long>,
)

class AlbumPullResult(
    val downloaded: Int,
    val total: Int,
    val errors: List<String>,
)

data class SyncProgress(
    val phase: String,
    val current: Int,
    val total: Int,
    val message: String = "",
    val part: Double = 0.0,
) {
    fun fraction(): Double = if (total > 0) (current + part.coerceIn(0.0, 1.0)) / total else 0.0
}

object SyncManager {

    /** Formats the server accepts in /api/sync/upload/track. */
    val UPLOADABLE = setOf("mp3", "flac", "ogg", "opus", "m4a", "aac", "wav", "wv", "ape", "aiff")

    private const val DURATION_TOLERANCE = 3.0

    fun pullAlbum(context: Context, db: LocalDb, albumId: Long, onProgress: (SyncProgress) -> Unit): AlbumPullResult {
        val detail = Api.albumDetail(albumId)
        val tracks = detail.tracks.filter { it.source == null && it.video_id == null }
        val have = db.downloadedPcTracks(tracks.map { it.id })
        val folder = File(context.filesDir, "library/pc/${LocalDb.safe(detail.artist)}/${LocalDb.safe(detail.title)} [${detail.id}]")
        val errors = ArrayList<String>()
        var downloaded = 0
        for ((index, track) in tracks.withIndex()) {
            onProgress(SyncProgress("album", index, tracks.size, track.title))
            if (track.id in have) {
                continue
            }
            val target = File(folder, fileName(track))
            val partial = File(folder, target.name + ".part")
            try {
                Api.downloadFile(Api.syncTrackFileUrl(track.id), partial) { fraction ->
                    onProgress(SyncProgress("album", index, tracks.size, track.title, fraction))
                }
                if (!partial.renameTo(target)) {
                    partial.copyTo(target, overwrite = true)
                    partial.delete()
                }
                db.addPulledTrack(
                    remoteId = track.id,
                    mtime = track.mtime ?: 0.0,
                    title = track.title,
                    artist = track.artist,
                    album = track.album ?: detail.title,
                    albumArtist = track.album_artist ?: detail.artist,
                    duration = track.duration ?: 0.0,
                    format = if (isCue(track)) "flac" else track.format,
                    bitrate = track.bitrate,
                    sampleRate = track.sample_rate,
                    bitDepth = track.bit_depth,
                    localPath = target.absolutePath,
                    size = target.length(),
                    year = detail.year,
                    trackNo = track.track_no,
                    discNo = track.disc_no,
                )
                db.upsertPcTrack(
                    LocalDb.PcTrackRecord(track.id, track.mtime ?: 0.0, track.title, track.artist, track.album ?: detail.title, track.rel_path, target.absolutePath, true)
                )
                downloaded++
            } catch (e: Exception) {
                partial.delete()
                errors.add("${track.title}: ${e.message}")
            }
        }
        onProgress(SyncProgress("album", tracks.size, tracks.size))
        if (detail.has_cover == 1) {
            val cover = File(folder, "cover.jpg")
            try {
                if (!cover.exists()) {
                    Api.downloadFile(Api.syncAlbumCoverUrl(detail.id), cover)
                }
                db.upsertPcAlbum(LocalDb.PcAlbumRecord(detail.id, detail.title, detail.artist, detail.year, detail.cover_v, cover.absolutePath, true))
            } catch (e: Exception) {
                errors.add(trf("обложка: {}", e.message))
            }
        }
        if (downloaded > 0) {
            db.rebuildLibrary()
        }
        AppSettings.lastPull = System.currentTimeMillis()
        return AlbumPullResult(downloaded, tracks.size, errors)
    }

    /** Deletes the files of a local album that came from the PC; tracks recorded on the phone stay. */
    fun removePulledAlbum(db: LocalDb, localAlbumId: Long): Int {
        val pulled = db.pulledTracksOfAlbum(localAlbumId)
        removePulled(db, pulled)
        return pulled.size
    }

    /** Deletes the phone copies of the given PC tracks. */
    fun removePulledTracks(db: LocalDb, remoteIds: Collection<Long>): Int {
        val ids = remoteIds.toSet()
        val pulled = db.pulledTracksByRemote(ids)
        removePulled(db, pulled)
        return pulled.size
    }

    private fun removePulled(db: LocalDb, pulled: List<Pair<Long, Long?>>) {
        if (pulled.isEmpty()) {
            return
        }
        val folders = HashSet<File>()
        for ((localId, _) in pulled) {
            db.trackPath(localId)?.let { File(it).parentFile }?.let { folders.add(it) }
            db.deleteTrack(localId)
        }
        db.deletePcTracks(pulled.mapNotNull { it.second })
        for (folder in folders) {
            val rest = folder.listFiles()?.filter { it.name != "cover.jpg" && !it.name.endsWith(".part") }.orEmpty()
            if (rest.isEmpty()) {
                folder.deleteRecursively()
            }
        }
        db.rebuildLibrary()
    }

    /**
     * Sends tracks recorded on the phone to the PC. Tracks that the PC already has
     * (same album, title and length) are only marked as sent.
     */
    fun push(db: LocalDb, skip: Set<Long>, onProgress: (SyncProgress) -> Unit): PushResult {
        val candidates = db.localTracksToPush().filter { it.id !in skip && File(it.path).extension.lowercase() in UPLOADABLE }
        if (candidates.isEmpty()) {
            return PushResult(0, 0, emptyList(), emptyList())
        }
        val remote = remoteIndex(Api.syncManifest().tracks)
        var pushed = 0
        var matched = 0
        val errors = ArrayList<String>()
        val failed = ArrayList<Long>()
        for ((index, track) in candidates.withIndex()) {
            onProgress(SyncProgress("push", index + 1, candidates.size, track.title))
            val file = File(track.path)
            if (!file.exists()) {
                errors.add(trf("{}: файл не найден", track.title))
                failed.add(track.id)
                continue
            }
            val existing = findRemote(remote, track.album, track.title, track.duration)
            if (existing != null) {
                db.markPushed(track.id, existing)
                matched++
                continue
            }
            try {
                val result = Api.uploadTrack(
                    file = file,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    year = track.year,
                    trackNo = track.trackNo,
                    discNo = track.discNo,
                    cover = track.coverPath?.let { File(it) }?.takeIf { it.exists() },
                )
                db.markPushed(track.id, result.id)
                remote.getOrPut(trackKey(track.album, track.title)) { ArrayList() }.add(result.id to track.duration)
                pushed++
            } catch (e: Exception) {
                errors.add("${track.title}: ${e.message}")
                failed.add(track.id)
            }
        }
        AppSettings.lastPush = System.currentTimeMillis()
        return PushResult(pushed, matched, errors, failed)
    }

    private fun remoteIndex(tracks: List<Track>): HashMap<String, MutableList<Pair<Long, Double?>>> {
        val index = HashMap<String, MutableList<Pair<Long, Double?>>>()
        for (track in tracks) {
            index.getOrPut(trackKey(track.album.orEmpty(), track.title)) { ArrayList() }.add(track.id to track.duration)
        }
        return index
    }

    private fun findRemote(index: Map<String, List<Pair<Long, Double?>>>, album: String, title: String, duration: Double): Long? {
        val options = index[trackKey(album, title)] ?: return null
        return options.firstOrNull { (_, length) ->
            length == null || duration <= 0.0 || kotlin.math.abs(length - duration) <= DURATION_TOLERANCE
        }?.first
    }

    private fun trackKey(album: String, title: String): String =
        LibraryBuilder.compact(album) + "\u001F" + LibraryBuilder.compact(title)

    private fun isCue(track: Track): Boolean = track.cue == true || track.cue_start != null || track.start != null

    private fun fileName(track: Track): String {
        val extension = if (isCue(track)) "flac" else (track.format?.lowercase()?.takeIf { it.isNotBlank() } ?: "mp3")
        val number = track.track_no?.let { "%02d - ".format(it) }.orEmpty()
        val disc = track.disc_no?.takeIf { it > 1 }?.let { "$it-" }.orEmpty()
        return LocalDb.safe("$disc$number${track.title}").take(120) + " [${track.id}].$extension"
    }
}
