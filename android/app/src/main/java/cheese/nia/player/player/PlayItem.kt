package cheese.nia.player.player

import kotlinx.serialization.Serializable
import cheese.nia.player.data.api.Track
import cheese.nia.player.data.db.LocalDb
import java.util.Locale

@Serializable
enum class Source { LOCAL, PEER, YOUTUBE }

@Serializable
enum class RepeatMode { OFF, ALL, ONE }

@Serializable
data class PlayItem(
    val key: String,
    val title: String,
    val artist: String = "",
    val album: String? = null,
    val duration: Double? = null,
    val cover: String? = null,
    val source: Source,
    val path: String? = null,
    val remoteId: Long? = null,
    val localId: Long? = null,
    val videoId: String? = null,
    val thumbnail: String? = null,
    val albumId: Long? = null,
    val artistId: Long? = null,
    val localAlbumId: Long? = null,
    val localArtistId: Long? = null,
    val trackNo: Int? = null,
    val discNo: Int? = null,
    val year: Int? = null,
    val format: String? = null,
    val bitrate: Int? = null,
    val sampleRate: Int? = null,
    val bitDepth: Int? = null,
    val clipStart: Double? = null,
    val clipEnd: Double? = null,
    val peerUrl: String? = null,
    val peerName: String? = null,
    val ytmAlbumId: String? = null,
    val ytmArtistId: String? = null,
) {
    val isYoutube: Boolean
        get() = source == Source.YOUTUBE

    val isPeer: Boolean
        get() = source == Source.PEER

    fun streamUri(): String {
        val file = path
        if (source == Source.LOCAL && file != null) {
            return "file://$file"
        }
        val video = videoId
        if (source == Source.YOUTUBE && video != null) {
            return "yt://$video"
        }
        val peer = peerUrl
        if (source == Source.PEER && peer != null && remoteId != null) {
            return cheese.nia.player.data.peers.Pairing.sign("${peer.trimEnd('/')}/api/sync/track/$remoteId/file")
        }
        throw IllegalStateException("no stream for $key")
    }

    fun qualityParts(): List<String> {
        if (isYoutube) {
            return listOf("YouTube")
        }
        val parts = ArrayList<String>()
        val name = format
        if (!name.isNullOrBlank()) {
            parts.add(name.uppercase(Locale.ROOT))
        }
        val depth = bitDepth
        if (depth != null && depth > 16) {
            parts.add("$depth bit")
        }
        val rate = sampleRate
        if (rate != null && rate > 0) {
            parts.add(String.format(Locale.US, "%.1f", rate / 1000.0).removeSuffix(".0") + " kHz")
        }
        val kbps = bitrate
        if (kbps != null && kbps > 0) {
            parts.add("$kbps kbps")
        }
        return parts
    }

    fun matchesRemote(trackId: Long): Boolean {
        return remoteId == trackId && source != Source.YOUTUBE
    }

    fun matchesLocal(trackId: Long): Boolean {
        return localId == trackId
    }

    companion object {
        fun fromLocal(track: LocalDb.LocalTrack): PlayItem {
            return PlayItem(
                key = "l:${track.id}",
                title = track.title,
                artist = track.artist,
                album = track.album,
                duration = track.duration,
                cover = track.coverPath,
                source = Source.LOCAL,
                path = track.path,
                remoteId = track.remoteId,
                localId = track.id,
                localAlbumId = track.albumId,
                localArtistId = track.artistId,
                trackNo = track.trackNo,
                discNo = track.discNo,
                year = track.year,
                format = track.format,
                bitrate = track.bitrate,
                sampleRate = track.sampleRate,
                bitDepth = track.bitDepth,
                clipStart = track.clipStart,
                clipEnd = track.clipEnd,
            )
        }

        fun fromRemote(track: Track): PlayItem {
            return PlayItem(
                key = "yt:${track.video_id}",
                title = track.title,
                artist = track.artist,
                album = track.album,
                duration = track.duration,
                cover = track.thumbnail,
                source = Source.YOUTUBE,
                videoId = track.video_id,
                thumbnail = track.thumbnail,
                ytmAlbumId = track.ytm_album_id,
                ytmArtistId = track.ytm_artist_id,
            )
        }

        fun fromPeer(track: Track, peerUrl: String, peerName: String, cover: String?): PlayItem {
            return PlayItem(
                key = "p:${peerUrl}:${track.id}",
                title = track.title,
                artist = track.artist,
                album = track.album,
                duration = track.duration,
                cover = cover,
                source = Source.PEER,
                remoteId = track.id,
                albumId = track.album_id.takeIf { it > 0 },
                trackNo = track.track_no,
                discNo = track.disc_no,
                format = track.format,
                bitrate = track.bitrate,
                sampleRate = track.sample_rate,
                bitDepth = track.bit_depth,
                peerUrl = peerUrl,
                peerName = peerName,
            )
        }
    }
}
