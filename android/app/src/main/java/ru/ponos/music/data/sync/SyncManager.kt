package ru.ponos.music.data.sync

import android.content.Context
import ru.ponos.music.App
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.db.LocalDb
import java.io.File
import ru.ponos.music.i18n.trf

class PullResult(
    val tracksDownloaded: Int,
    val tracksUpdated: Int,
    val coversDownloaded: Int,
    val totalTracks: Int,
    val errors: List<String>,
)

class PushResult(
    val pushed: Int,
    val skipped: Int,
    val errors: List<String>,
)

data class SyncProgress(
    val phase: String,
    val current: Int,
    val total: Int,
    val message: String = "",
) {
    fun fraction(): Double = if (total > 0) current.toDouble() / total else 0.0
}

object SyncManager {

    fun pull(context: Context, db: LocalDb, onProgress: (SyncProgress) -> Unit): PullResult {
        val manifest = Api.syncManifest()
        val existingTracks = db.pcTracks().associateBy { it.id }
        val existingAlbums = db.pcAlbums().associateBy { it.id }
        val coversDir = File(context.filesDir, "covers").also { it.mkdirs() }

        val newTrackRecords = ArrayList<LocalDb.PcTrackRecord>()
        var downloaded = 0
        var updated = 0
        var errors = ArrayList<String>()
        val manifestTracks = manifest.tracks

        for ((index, track) in manifestTracks.withIndex()) {
            onProgress(SyncProgress("tracks", index + 1, manifestTracks.size, track.title))
            val rel = track.rel_path ?: "${track.artist}/${track.album}/${track.title}"
            val target = File(context.filesDir, "library/$rel")
            val previous = existingTracks[track.id]
            val needDownload = previous == null ||
                previous.downloaded == false ||
                previous.mtime != track.mtime ||
                (previous.localPath != null && !File(previous.localPath).exists())
            if (needDownload) {
                try {
                    Api.downloadFile(Api.syncTrackFileUrl(track.id), target)
                    newTrackRecords.add(
                        LocalDb.PcTrackRecord(track.id, track.mtime ?: 0.0, track.title, track.artist, track.album ?: "", track.rel_path, target.absolutePath, true)
                    )
                    if (previous == null) downloaded++ else updated++
                    db.addPulledTrack(
                        remoteId = track.id,
                        mtime = track.mtime ?: 0.0,
                        title = track.title,
                        artist = track.artist,
                        album = track.album ?: "",
                        albumArtist = track.album_artist,
                        duration = track.duration ?: 0.0,
                        format = track.format,
                        bitrate = track.bitrate,
                        sampleRate = track.sample_rate,
                        bitDepth = track.bit_depth,
                        localPath = target.absolutePath,
                        size = target.length(),
                    )
                } catch (e: Exception) {
                    errors.add("${track.title}: ${e.message}")
                    newTrackRecords.add(
                        previous?.copy(localPath = previous.localPath, downloaded = previous.downloaded)
                            ?: LocalDb.PcTrackRecord(track.id, track.mtime ?: 0.0, track.title, track.artist, track.album ?: "", track.rel_path, null, false)
                    )
                }
            } else {
                newTrackRecords.add(previous!!)
            }
        }
        db.setPcTracks(newTrackRecords)

        val coverRecords = ArrayList<LocalDb.PcAlbumRecord>()
        var covers = 0
        for (album in manifest.albums) {
            val prev = existingAlbums[album.id]
            val needCover = prev == null ||
                prev.downloaded == false ||
                prev.coverV != album.cover_v ||
                (prev.coverPath != null && !File(prev.coverPath).exists())
            if (needCover && album.has_cover == 1) {
                val target = File(coversDir, "album_${album.id}_${album.cover_v}.jpg")
                try {
                    Api.downloadFile(Api.syncAlbumCoverUrl(album.id), target)
                    coverRecords.add(LocalDb.PcAlbumRecord(album.id, album.title, album.artist, album.year, album.cover_v, target.absolutePath, true))
                    covers++
                } catch (e: Exception) {
                    errors.add("cover ${album.title}: ${e.message}")
                    coverRecords.add(prev ?: LocalDb.PcAlbumRecord(album.id, album.title, album.artist, album.year, album.cover_v, null, false))
                }
            } else {
                coverRecords.add(prev ?: LocalDb.PcAlbumRecord(album.id, album.title, album.artist, album.year, album.cover_v, null, false))
            }
        }
        db.setPcAlbums(coverRecords)
        if (downloaded + updated > 0) {
            db.rebuildLibrary()
            App.libraryTick.value += 1
        }
        AppSettings.lastPull = System.currentTimeMillis()
        return PullResult(downloaded, updated, covers, manifestTracks.size, errors)
    }

    fun push(context: Context, db: LocalDb, onProgress: (SyncProgress) -> Unit): PushResult {
        val toPush = db.localTracksToPush()
        var pushed = 0
        var errors = ArrayList<String>()
        for ((index, track) in toPush.withIndex()) {
            onProgress(SyncProgress("push", index + 1, toPush.size, track.title))
            val file = File(track.path)
            if (!file.exists()) {
                errors.add(trf("{}: файл не найден", track.title))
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
                    cover = track.coverPath?.let { File(it) }.takeIf { it != null && it.exists() },
                )
                db.markPushed(track.id, result.id)
                pushed++
            } catch (e: Exception) {
                errors.add("${track.title}: ${e.message}")
            }
        }
        AppSettings.lastPush = System.currentTimeMillis()
        return PushResult(pushed, 0, errors)
    }
}
