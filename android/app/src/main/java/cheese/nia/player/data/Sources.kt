package cheese.nia.player.data

import cheese.nia.player.data.api.RadioMood
import cheese.nia.player.data.api.RadioResult
import cheese.nia.player.data.api.YtmAlbumPage
import cheese.nia.player.data.api.YtmArtistPage
import cheese.nia.player.data.api.YtmSearchResponse
import cheese.nia.player.data.local.LocalYoutube
import cheese.nia.player.data.local.Radio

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

    suspend fun radio(videoId: String?, title: String?, artist: String?, mood: RadioMood?, moods: List<RadioMood>): RadioResult {
        return Radio.build(videoId, title, artist, mood, moods)
    }

    fun youtubeStream(videoId: String): String {
        return LocalYoutube.resolve(videoId).url
    }
}
