package ru.ponos.music.data

import ru.ponos.music.data.api.Track
import ru.ponos.music.data.api.YtmAlbumPage
import ru.ponos.music.data.api.YtmArtistPage
import ru.ponos.music.data.api.YtmSearchResponse
import ru.ponos.music.data.local.LocalYoutube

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
