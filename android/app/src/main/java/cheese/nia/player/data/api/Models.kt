package cheese.nia.player.data.api

import kotlinx.serialization.Serializable

@Serializable
data class Stats(
    val artists: Int = 0,
    val albums: Int = 0,
    val tracks: Int = 0,
    val duplicates: Int = 0,
    val duration: Double = 0.0,
    val size: Long = 0L,
)

@Serializable
data class Album(
    val id: Long,
    val title: String,
    val year: Int? = null,
    val has_cover: Int = 0,
    val cover_v: String? = null,
    val added_at: Double = 0.0,
    val artist_id: Long? = null,
    val artist: String = "",
    val edition_count: Int = 1,
    val group_key: String? = null,
    val mb_release_group_id: String? = null,
    val track_count: Int = 0,
    val duration: Double = 0.0,
    val is_primary: Int = 0,
)

@Serializable
data class Track(
    val id: Long,
    val title: String,
    val artist: String = "",
    val track_no: Int? = null,
    val disc_no: Int? = null,
    val duration: Double? = null,
    val format: String? = null,
    val bitrate: Int? = null,
    val sample_rate: Int? = null,
    val bit_depth: Int? = null,
    val duplicate_of: Long? = null,
    val album_id: Long = 0,
    val album: String? = null,
    val has_cover: Int = 0,
    val cover_v: String? = null,
    val album_artist_id: Long? = null,
    val album_artist: String? = null,
    val source: String? = null,
    val video_id: String? = null,
    val thumbnail: String? = null,
    val ytm_album_id: String? = null,
    val ytm_artist_id: String? = null,
    val available: Boolean = true,
    val start: Double? = null,
    val end: Double? = null,
    val cue: Boolean? = null,
    val cue_start: Double? = null,
    val cue_end: Double? = null,
    val clip: Boolean? = null,
    val rel_path: String? = null,
    val mtime: Double? = null,
    val size: Long? = null,
)

@Serializable
data class AlbumDetail(
    val id: Long,
    val title: String,
    val year: Int? = null,
    val has_cover: Int = 0,
    val cover_v: String? = null,
    val added_at: Double = 0.0,
    val artist_id: Long? = null,
    val artist: String = "",
    val edition_count: Int = 1,
    val group_key: String? = null,
    val track_count: Int = 0,
    val duration: Double = 0.0,
    val artists: List<AlbumArtist> = emptyList(),
    val tracks: List<Track> = emptyList(),
    val editions: List<Edition> = emptyList(),
)

@Serializable
data class AlbumArtist(val id: Long, val name: String)

@Serializable
data class Edition(
    val id: Long,
    val title: String,
    val year: Int? = null,
    val is_primary: Int = 0,
    val quality: String? = null,
    val track_count: Int = 0,
    val formats: String? = null,
    val bit_depth: Int? = null,
    val sample_rate: Int? = null,
)

@Serializable
data class Artist(
    val id: Long,
    val name: String,
    val album_count: Int = 0,
    val cover_album_id: Long? = null,
    val cover_v: String? = null,
)

@Serializable
data class ArtistDetail(
    val id: Long,
    val name: String,
    val mbid: String? = null,
    val albums: List<Album> = emptyList(),
    val appears_on: List<Album> = emptyList(),
)

@Serializable
data class SearchResponse(
    val artists: List<Artist> = emptyList(),
    val albums: List<Album> = emptyList(),
    val tracks: List<Track> = emptyList(),
)

@Serializable
data class RadioResponse(
    val video_id: String,
    val tracks: List<Track>,
)

data class RadioMood(
    val id: String,
    val label: String,
    val playlistId: String,
    val params: String?,
)

class RadioPage(val tracks: List<Track>, val moods: List<RadioMood>)

class RadioResult(val videoId: String, val tracks: List<Track>, val moods: List<RadioMood>, val mood: String)

@Serializable
data class YtmArtistCard(
    val browse_id: String,
    val name: String,
    val thumbnail: String? = null,
)

@Serializable
data class YtmAlbumCard(
    val browse_id: String,
    val title: String,
    val artist: String = "",
    val year: String? = null,
    val type: String? = null,
    val thumbnail: String? = null,
)

@Serializable
data class YtmSearchResponse(
    val artists: List<YtmArtistCard> = emptyList(),
    val albums: List<YtmAlbumCard> = emptyList(),
    val songs: List<Track> = emptyList(),
)

@Serializable
data class YtmArtistPage(
    val browse_id: String,
    val name: String,
    val description: String? = null,
    val thumbnail: String? = null,
    val monthly_listeners: String? = null,
    val albums: List<YtmAlbumCard> = emptyList(),
    val singles: List<YtmAlbumCard> = emptyList(),
    val songs: List<Track> = emptyList(),
    val related: List<YtmArtistCard> = emptyList(),
)

@Serializable
data class YtmAlbumPage(
    val browse_id: String,
    val title: String,
    val type: String? = null,
    val year: String? = null,
    val artist: String = "",
    val artist_browse_id: String? = null,
    val thumbnail: String? = null,
    val duration: Double? = null,
    val tracks: List<Track> = emptyList(),
    val local_count: Int = 0,
)

@Serializable
data class SyncManifest(
    val stats: Stats = Stats(),
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val peer_id: String? = null,
    val permissions: List<String>? = null,
)

@Serializable
data class ScanStatus(
    val running: Boolean = false,
    val started_at: Double? = null,
    val finished_at: Double? = null,
    val processed: Int = 0,
    val total: Int = 0,
    val added: Int = 0,
    val updated: Int = 0,
    val removed: Int = 0,
    val errors: List<String> = emptyList(),
)

@Serializable
data class DownloadItem(
    val id: Long,
    val source: String = "",
    val ref: String = "",
    val title: String = "",
    val status: String = "queued",
    val progress: Double = 0.0,
    val size: Long? = null,
    val speed: Double? = null,
    val eta: Double? = null,
    val error: String? = null,
    val created_at: Double = 0.0,
    val finished_at: Double? = null,
    val library_dir: String? = null,
    val meta: kotlinx.serialization.json.JsonObject? = null,
)

@Serializable
data class SyncTrackUploadResult(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val duplicate_of: Long? = null,
)

@Serializable
data class MbStatus(
    val running: Boolean = false,
    val processed: Int = 0,
    val total: Int = 0,
    val matched: Int = 0,
    val started_at: Double? = null,
    val finished_at: Double? = null,
    val errors: List<String> = emptyList(),
    val albums: Int = 0,
    val checked: Int = 0,
)

@Serializable
data class SoulseekStatus(
    val ok: Boolean = false,
    val connected: Boolean = false,
    val logged_in: Boolean = false,
    val connecting: Boolean = false,
    val state: String? = null,
    val username: String? = null,
    val error: String? = null,
)

@Serializable
data class SoulseekSearchResponse(
    val id: String,
    val complete: Boolean = false,
    val response_count: Int = 0,
    val results: List<SoulseekCandidate> = emptyList(),
)

@Serializable
data class SoulseekCandidate(
    val username: String,
    val directory: String,
    val name: String = "",
    val parent: String = "",
    val track_count: Int = 0,
    val size: Long = 0L,
    val duration: Double = 0.0,
    val format: String = "",
    val bitrate: Int? = null,
    val bit_depth: Int? = null,
    val sample_rate: Int? = null,
    val free_slot: Boolean = false,
    val upload_speed: Double = 0.0,
    val queue_length: Int = 0,
    val tracks: List<String> = emptyList(),
    val score: Double = 0.0,
    val in_library: Boolean = false,
)

@Serializable
data class ExternalLink(val label: String, val url: String)

@Serializable
data class ExternalBio(val text: String, val url: String? = null, val lang: String = "")

@Serializable
data class ExternalRelease(
    val id: String,
    val title: String,
    val type: String? = null,
    val secondary: List<String> = emptyList(),
    val year: Int? = null,
    val owned: Boolean = false,
)

@Serializable
data class ArtistExternal(
    val available: Boolean = false,
    val type: String? = null,
    val country: String? = null,
    val begin_area: String? = null,
    val begin: Int? = null,
    val end: Int? = null,
    val genres: List<String> = emptyList(),
    val links: List<ExternalLink> = emptyList(),
    val bio: ExternalBio? = null,
    val releases: List<ExternalRelease> = emptyList(),
    val fetched_at: Double? = null,
)
