package cheese.nia.player.data.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.MediaFormat
import cheese.nia.player.data.api.Api
import cheese.nia.player.data.api.Track
import cheese.nia.player.data.api.YtmAlbumCard
import cheese.nia.player.data.api.YtmAlbumPage
import cheese.nia.player.data.api.YtmArtistCard
import cheese.nia.player.data.api.YtmArtistPage
import cheese.nia.player.data.api.YtmSearchResponse
import java.util.concurrent.ConcurrentHashMap
import cheese.nia.player.i18n.tr

class ResolvedAudio(val url: String, val extension: String, val bitrate: Int, val title: String, val artist: String, val duration: Double, val thumbnail: String?)

object LocalYoutube {
    const val PREFIX = "np:"

    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
    private const val STREAM_TTL_MS = 3L * 3600 * 1000
    private const val SEARCH_LIMIT = 20
    private const val RADIO_LIMIT = 50

    private val ALBUM_PREFIX = Regex("""^(Album|EP|Single|Альбом|Сингл|Мини-альбом)\s*[–—-]\s*(.+)$""", RegexOption.IGNORE_CASE)

    private val service = ServiceList.YouTube
    private val streams = ConcurrentHashMap<String, Pair<Long, ResolvedAudio>>()

    @Volatile
    private var initialized = false

    private fun ensure() {
        if (initialized) {
            return
        }
        synchronized(this) {
            if (!initialized) {
                NewPipe.init(OkDownloader, Localization("ru", "RU"), ContentCountry("RU"))
                initialized = true
            }
        }
    }

    suspend fun search(query: String): YtmSearchResponse = withContext(Dispatchers.IO) {
        ensure()
        coroutineScope {
            val songs = async { runCatching { searchItems(query, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS) }.getOrDefault(emptyList()) }
            val albums = async { runCatching { searchItems(query, YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS) }.getOrDefault(emptyList()) }
            val artists = async { runCatching { searchItems(query, YoutubeSearchQueryHandlerFactory.MUSIC_ARTISTS) }.getOrDefault(emptyList()) }
            YtmSearchResponse(
                artists = artists.await().filterIsInstance<ChannelInfoItem>().take(10).map { artistCard(it) },
                albums = albums.await().filterIsInstance<PlaylistInfoItem>().take(SEARCH_LIMIT).map { albumCard(it) },
                songs = songs.await().filterIsInstance<StreamInfoItem>().take(SEARCH_LIMIT).map { track(it, null, null) },
            )
        }
    }

    suspend fun album(id: String): YtmAlbumPage = withContext(Dispatchers.IO) {
        ensure()
        val url = id.removePrefix(PREFIX)
        val info = PlaylistInfo.getInfo(service, url)
        val items = ArrayList<StreamInfoItem>(info.relatedItems)
        var next = info.nextPage
        var pages = 0
        while (next != null && pages < 5) {
            val more = PlaylistInfo.getMoreItems(service, url, next)
            items.addAll(more.items)
            next = more.nextPage
            pages += 1
        }
        val cover = best(info.thumbnails)
        val (type, title) = splitAlbumName(info.name)
        val tracks = items.map { track(it, title, cover, id) }
        YtmAlbumPage(
            browse_id = id,
            title = title,
            type = type,
            year = null,
            artist = info.uploaderName.orEmpty().removeSuffix(" - Topic"),
            artist_browse_id = info.uploaderUrl?.let { PREFIX + it },
            thumbnail = cover,
            duration = tracks.sumOf { it.duration ?: 0.0 },
            tracks = tracks,
            local_count = 0,
        )
    }

    suspend fun artist(id: String): YtmArtistPage = withContext(Dispatchers.IO) {
        ensure()
        val url = id.removePrefix(PREFIX)
        val channel = LocalYtMusic.channelId(url)
        if (channel != null) {
            val page = runCatching { LocalYtMusic.artist(channel, id) }.getOrNull()
            if (page != null && (page.songs.isNotEmpty() || page.albums.isNotEmpty() || page.singles.isNotEmpty())) {
                return@withContext page
            }
        }
        val info = ChannelInfo.getInfo(service, url)
        val name = info.name.removeSuffix(" - Topic")
        val albums = ArrayList<YtmAlbumCard>()
        for (tab in info.tabs) {
            val filters = tab.contentFilters
            if (ChannelTabs.ALBUMS in filters || ChannelTabs.PLAYLISTS in filters) {
                val tabInfo = runCatching { ChannelTabInfo.getInfo(service, tab) }.getOrNull() ?: continue
                albums.addAll(tabInfo.relatedItems.filterIsInstance<PlaylistInfoItem>().map { albumCard(it) })
                if (ChannelTabs.ALBUMS in filters && albums.isNotEmpty()) {
                    break
                }
            }
        }
        if (albums.isEmpty()) {
            val found = runCatching { searchItems(name, YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS) }
                .getOrDefault(emptyList())
                .filterIsInstance<PlaylistInfoItem>()
                .filter { it.uploaderName.orEmpty().contains(name, ignoreCase = true) }
                .map { albumCard(it) }
            albums.addAll(found)
        }
        val releases = albums.distinctBy { it.browse_id }
        val songs = runCatching { searchItems(name, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS) }
            .getOrDefault(emptyList())
            .filterIsInstance<StreamInfoItem>()
            .filter { it.uploaderName.orEmpty().contains(name, ignoreCase = true) }
            .distinctBy { it.name.lowercase() }
            .take(10)
            .map { track(it, null, null) }
        YtmArtistPage(
            browse_id = id,
            name = name,
            description = info.description?.takeIf { it.isNotBlank() },
            thumbnail = info.banners.maxByOrNull { it.width }?.url ?: best(info.avatars),
            monthly_listeners = info.subscriberCount.takeIf { it > 0 }?.let { formatCount(it) },
            albums = releases.filter { it.type != "Single" && it.type != "EP" },
            singles = releases.filter { it.type == "Single" || it.type == "EP" },
            songs = songs,
            related = emptyList(),
        )
    }

    suspend fun radio(videoId: String?, title: String?, artist: String?): List<Track> = withContext(Dispatchers.IO) {
        ensure()
        val seed = videoId ?: findVideo("${artist.orEmpty()} ${title.orEmpty()}".trim()) ?: throw IllegalStateException(tr("трек не найден на YouTube"))
        val result = ArrayList<StreamInfoItem>()
        for (list in listOf("RDAMVM$seed", "RD$seed")) {
            val url = "https://www.youtube.com/watch?v=$seed&list=$list"
            val info = runCatching { PlaylistInfo.getInfo(service, url) }.getOrNull() ?: continue
            result.addAll(info.relatedItems)
            var next = info.nextPage
            while (next != null && result.size < RADIO_LIMIT) {
                val more = runCatching { PlaylistInfo.getMoreItems(service, url, next) }.getOrNull() ?: break
                result.addAll(more.items)
                next = more.nextPage
            }
            if (result.isNotEmpty()) {
                break
            }
        }
        result.distinctBy { videoIdOf(it.url) }.take(RADIO_LIMIT).map { track(it, null, null) }
    }

    fun resolve(videoId: String): ResolvedAudio {
        ensure()
        val cached = streams[videoId]
        if (cached != null && System.currentTimeMillis() - cached.first < STREAM_TTL_MS) {
            return cached.second
        }
        val info = StreamInfo.getInfo(service, "https://www.youtube.com/watch?v=$videoId")
        val audio = pickAudio(info.audioStreams) ?: throw IllegalStateException(tr("нет аудиопотока"))
        val resolved = ResolvedAudio(
            url = audio.content,
            extension = if (audio.format == MediaFormat.M4A) "m4a" else "opus",
            bitrate = audio.averageBitrate,
            title = info.name,
            artist = info.uploaderName.orEmpty().removeSuffix(" - Topic"),
            duration = info.duration.toDouble(),
            thumbnail = best(info.thumbnails),
        )
        streams[videoId] = System.currentTimeMillis() to resolved
        return resolved
    }

    fun invalidate(videoId: String) {
        streams.remove(videoId)
    }

    private fun pickAudio(list: List<AudioStream>): AudioStream? {
        val usable = list.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        val original = usable.filter { it.audioTrackType == null || it.audioTrackType?.name == "ORIGINAL" }.ifEmpty { usable }
        return original
            .sortedWith(compareByDescending<AudioStream> { if (it.format == MediaFormat.WEBMA_OPUS) 1 else 0 }.thenByDescending { it.averageBitrate })
            .firstOrNull()
    }

    private fun findVideo(query: String): String? {
        if (query.isBlank()) {
            return null
        }
        val first = searchItems(query, YoutubeSearchQueryHandlerFactory.MUSIC_SONGS).filterIsInstance<StreamInfoItem>().firstOrNull()
        return first?.let { videoIdOf(it.url) }
    }

    private fun searchItems(query: String, filter: String): List<InfoItem> {
        val handler = service.searchQHFactory.fromQuery(query, listOf(filter), "")
        return SearchInfo.getInfo(service, handler).relatedItems
    }

    private fun videoIdOf(url: String): String {
        return runCatching { service.streamLHFactory.getId(url) }.getOrDefault(url)
    }

    private fun track(item: StreamInfoItem, album: String?, cover: String?, albumId: String? = null): Track {
        val id = videoIdOf(item.url)
        return Track(
            id = 0,
            title = item.name,
            artist = item.uploaderName.orEmpty().removeSuffix(" - Topic"),
            duration = item.duration.takeIf { it > 0 }?.toDouble(),
            album = album,
            source = "youtube",
            video_id = id,
            thumbnail = best(item.thumbnails) ?: cover ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg",
            ytm_album_id = albumId,
            ytm_artist_id = item.uploaderUrl?.takeIf { it.isNotBlank() }?.let { PREFIX + it },
        )
    }

    private fun splitAlbumName(name: String): Pair<String?, String> {
        val match = ALBUM_PREFIX.find(name) ?: return null to name
        val type = when (match.groupValues[1].lowercase()) {
            "album", "альбом" -> "Album"
            "single", "сингл" -> "Single"
            else -> "EP"
        }
        return type to match.groupValues[2].trim()
    }

    private fun albumCard(item: PlaylistInfoItem): YtmAlbumCard {
        val (type, title) = splitAlbumName(item.name)
        return YtmAlbumCard(
            browse_id = PREFIX + item.url,
            title = title,
            artist = item.uploaderName.orEmpty().removeSuffix(" - Topic"),
            year = null,
            type = type,
            thumbnail = best(item.thumbnails),
        )
    }

    private fun artistCard(item: ChannelInfoItem): YtmArtistCard {
        return YtmArtistCard(
            browse_id = PREFIX + item.url,
            name = item.name.removeSuffix(" - Topic"),
            thumbnail = best(item.thumbnails),
        )
    }

    private fun best(images: List<Image>?): String? {
        if (images.isNullOrEmpty()) {
            return null
        }
        val sized = images.filter { it.width in 1..1200 }
        val pick = sized.maxByOrNull { it.width } ?: images.last()
        return LocalYtMusic.upscale(pick.url)
    }

    private fun formatCount(value: Long): String {
        return when {
            value >= 1_000_000 -> String.format(java.util.Locale.US, tr("%.1f млн"), value / 1_000_000.0)
            value >= 1_000 -> String.format(java.util.Locale.US, tr("%.0f тыс."), value / 1_000.0)
            else -> value.toString()
        }
    }

    private object OkDownloader : Downloader() {
        override fun execute(request: Request): Response {
            val builder = okhttp3.Request.Builder().url(request.url()).header("User-Agent", USER_AGENT)
            for ((name, values) in request.headers()) {
                builder.removeHeader(name)
                for (value in values) {
                    builder.addHeader(name, value)
                }
            }
            val data = request.dataToSend()
            val body = data?.toRequestBody(request.headers()["Content-Type"]?.firstOrNull()?.toMediaTypeOrNull())
            builder.method(request.httpMethod(), body ?: if (request.httpMethod() == "POST") ByteArray(0).toRequestBody(null) else null)
            Api.client.newCall(builder.build()).execute().use { response ->
                if (response.code == 429) {
                    throw ReCaptchaException(tr("YouTube просит капчу"), request.url())
                }
                val text = response.body?.string().orEmpty()
                return Response(response.code, response.message, response.headers.toMultimap(), text, response.request.url.toString())
            }
        }
    }
}
