package cheese.nia.player.data

import cheese.nia.player.data.api.Track
import cheese.nia.player.data.api.YtmAlbumPage
import cheese.nia.player.data.api.YtmArtistPage
import cheese.nia.player.data.api.YtmSearchResponse
import cheese.nia.player.data.local.LocalYoutube

object Sources {

    suspend fun ytmSearch(query: String): YtmSearchResponse {
        return LocalYoutube.search(query)
    }

    suspend fun ytmAlbum(id: String): YtmAlbumPage {
        return LocalYoutube.album(id)
    }

    suspend fun ytmArtist(id: String): YtmArtistPage {
        return LocalYoutube.artist(id)
    }

    suspend fun radio(trackId: Long?, videoId: String?, title: String?, artist: String?): List<Track> {
        return LocalYoutube.radio(videoId, title, artist)
    }

    fun youtubeStream(videoId: String): String {
        return LocalYoutube.resolve(videoId).url
    }
}
