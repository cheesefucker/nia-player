package ru.ponos.music.data

import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.Track
import ru.ponos.music.data.api.YtmAlbumPage
import ru.ponos.music.data.api.YtmArtistPage
import ru.ponos.music.data.api.YtmSearchResponse
import ru.ponos.music.data.local.LocalYoutube

object Sources {

    suspend fun ytmSearch(query: String): YtmSearchResponse {
        if (ServerStatus.current()) {
            val remote = runCatching { Api.ytmSearch(query) }.getOrNull()
            if (remote != null) {
                return remote
            }
        }
        return LocalYoutube.search(query)
    }

    suspend fun ytmAlbum(id: String): YtmAlbumPage {
        if (id.startsWith(LocalYoutube.PREFIX)) {
            return LocalYoutube.album(id)
        }
        if (!ServerStatus.current()) {
            throw IllegalStateException("Сервер недоступен — открой альбом через поиск без ПК")
        }
        return Api.ytmAlbum(id)
    }

    suspend fun ytmArtist(id: String): YtmArtistPage {
        if (id.startsWith(LocalYoutube.PREFIX)) {
            return LocalYoutube.artist(id)
        }
        if (!ServerStatus.current()) {
            throw IllegalStateException("Сервер недоступен — открой артиста через поиск без ПК")
        }
        return Api.ytmArtist(id)
    }

    suspend fun radio(trackId: Long?, videoId: String?, title: String?, artist: String?): List<Track> {
        if (ServerStatus.current()) {
            val remote = runCatching { Api.radio(trackId, videoId, title, artist).tracks }.getOrNull()
            if (!remote.isNullOrEmpty()) {
                return remote
            }
        }
        return LocalYoutube.radio(videoId, title, artist)
    }

    val downloadToPhone: Boolean
        get() = AppSettings.downloadTarget == "phone" || !ServerStatus.isOnline

    fun youtubeStream(videoId: String): String {
        if (ServerStatus.current()) {
            return Api.youtubeStreamUrl(videoId)
        }
        return LocalYoutube.resolve(videoId).url
    }
}
