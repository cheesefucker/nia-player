package cheese.nia.player.data.local

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import cheese.nia.player.data.api.Api
import cheese.nia.player.data.api.RadioMood
import cheese.nia.player.data.api.RadioPage
import cheese.nia.player.data.api.Track
import cheese.nia.player.data.api.YtmAlbumCard
import cheese.nia.player.data.api.YtmArtistCard
import cheese.nia.player.data.api.YtmArtistPage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object LocalYtMusic {
    private const val API_URL = "https://music.youtube.com/youtubei/v1/"
    private const val SONGS_PARAMS = "EgWKAQIIAWoMEA4QChADEAQQCRAF"
    private const val ORIGIN = "https://music.youtube.com"
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"
    private const val SEPARATOR = " • "
    private const val SONGS_LIMIT = 50
    private const val CONTINUATION_PAGES = 5
    const val MOOD_ALL = "All"

    private val CHANNEL_ID = Regex("""UC[\w-]{22}""")
    private val YEAR = Regex("""^\d{4}$""")
    private val DURATION = Regex("""^\d+(:\d{2})+$""")
    private val KINDS = setOf("Album", "Single", "EP")
    private val BRACKETS = Regex("""\s*[(\[][^)\]]*[)\]]""")
    private val NOISE_BRACKETS = Regex("""\s*[(\[][^)\]]*(remaster|digital master|anniversary|deluxe|bonus|explicit|version|mono|stereo)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val SUFFIX = Regex("""\s+-\s+.*(remaster|version|edit|mix|live|mono|stereo).*$""", RegexOption.IGNORE_CASE)
    private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")

    fun channelId(url: String): String? {
        return CHANNEL_ID.find(url)?.value
    }

    fun artist(channelId: String, pageId: String): YtmArtistPage {
        val data = browse(buildJsonObject { put("browseId", channelId) })
        val header = (data["header"] as? JsonObject)?.values?.firstOrNull() as? JsonObject ?: JsonObject(emptyMap())
        val name = textOf(header["title"])
        val sections = (first(data["contents"], "sectionListRenderer") as? JsonObject)?.get("contents") as? JsonArray ?: JsonArray(emptyList())
        var songs: List<Track> = emptyList()
        var albums: List<YtmAlbumCard> = emptyList()
        var singles: List<YtmAlbumCard> = emptyList()
        var related: List<YtmArtistCard> = emptyList()
        for (section in sections) {
            val shelf = section as? JsonObject ?: JsonObject(emptyMap())
            val songsShelf = shelf["musicShelfRenderer"] as? JsonObject
            if (songsShelf != null) {
                songs = artistSongs(songsShelf, name)
            }
            val carousel = shelf["musicCarouselShelfRenderer"] as? JsonObject
            if (carousel != null) {
                val headerRenderer = obj(carousel["header"], "musicCarouselShelfBasicHeaderRenderer")
                val title = textOf(headerRenderer?.get("title")).lowercase()
                when {
                    title == "albums" -> albums = releases(carousel, headerRenderer, name, "Album")
                    title.startsWith("singles") -> singles = releases(carousel, headerRenderer, name, "Single")
                    title.startsWith("fans might also like") -> related = twoRowItems(carousel).mapNotNull { relatedArtist(it) }
                }
            }
        }
        val listeners = textOf(header["monthlyListenerCount"]).split(" ").firstOrNull()?.takeIf { it.isNotBlank() }
        return YtmArtistPage(
            browse_id = pageId,
            name = name,
            description = textOf(header["description"]).takeIf { it.isNotBlank() },
            thumbnail = lastThumbnail(header["thumbnail"]),
            monthly_listeners = listeners,
            albums = albums,
            singles = singles,
            songs = songs,
            related = related,
        )
    }

    fun radio(videoId: String, limit: Int, mood: RadioMood?): RadioPage {
        val tune = mood?.takeIf { it.id != MOOD_ALL }
        var data = request("next", buildJsonObject {
            put("enablePersistentPlaylistPanel", true)
            put("isAudioOnly", true)
            put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
            if (tune != null) {
                put("playlistId", tune.playlistId)
                tune.params?.let { put("params", it) }
            } else {
                put("videoId", videoId)
                put("playlistId", "RDAMVM$videoId")
                put("params", "wAEB")
            }
        })
        val moods = moods(data)
        val result = LinkedHashMap<String, Track>()
        var pages = 0
        while (true) {
            for (element in collect(data, "playlistPanelVideoRenderer")) {
                val track = (element as? JsonObject)?.let { panelTrack(it) } ?: continue
                result.putIfAbsent(track.video_id.orEmpty(), track)
            }
            if (result.size >= limit || pages >= CONTINUATION_PAGES) {
                break
            }
            val token = (first(data, "nextRadioContinuationData") as? JsonObject)?.get("continuation")?.let { str(it) } ?: break
            data = request("next", buildJsonObject {
                put("enablePersistentPlaylistPanel", true)
                put("isAudioOnly", true)
                put("continuation", token)
            })
            pages += 1
        }
        return RadioPage(result.values.take(limit), moods)
    }

    fun cleanTitle(title: String): String {
        return NON_WORD.replace(SUFFIX.replace(BRACKETS.replace(title, ""), "").lowercase(), " ").trim()
    }

    fun findSong(title: String, artist: String): String? {
        val data = request("search", buildJsonObject {
            put("query", "$artist ${displayTitle(title)}".trim())
            put("params", SONGS_PARAMS)
        })
        val songs = collect(data, "musicResponsiveListItemRenderer").mapNotNull { (it as? JsonObject)?.let { item -> song(item, "") } }.take(5)
        val titleKey = cleanTitle(title)
        val artistKey = cleanTitle(artist)
        val exact = songs.firstOrNull { cleanTitle(it.title) == titleKey && (artistKey.isEmpty() || sharesArtist(it.artist, artistKey)) }
            ?: songs.firstOrNull { cleanTitle(it.title) == titleKey }
        return (exact ?: songs.firstOrNull())?.video_id
    }

    fun upscale(url: String): String {
        if (!url.contains("googleusercontent.com") && !url.contains("ggpht.com")) {
            return url
        }
        return url.replace(Regex("""=(w\d+-h\d+|s\d+)[^/]*$"""), "=w1200-h1200-l90-rj")
    }

    private fun artistSongs(shelf: JsonObject, artist: String): List<Track> {
        val browseId = browseEndpoint(first(shelf["title"], "navigationEndpoint"))?.get("browseId")?.let { str(it) }
            ?: browseEndpoint(shelf["bottomEndpoint"])?.get("browseId")?.let { str(it) }
        val items = if (browseId != null) {
            runCatching { playlistItems(browseId, SONGS_LIMIT) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val source = items.ifEmpty { collect(shelf, "musicResponsiveListItemRenderer").mapNotNull { it as? JsonObject } }
        return source.mapNotNull { song(it, artist) }.distinctBy { it.video_id }
    }

    private fun releases(carousel: JsonObject, header: JsonObject?, artist: String, kind: String): List<YtmAlbumCard> {
        val endpoint = browseEndpoint(first(header?.get("title"), "navigationEndpoint"))
            ?: browseEndpoint(obj(obj(header?.get("moreContentButton"), "buttonRenderer"), "navigationEndpoint"))
        val browseId = endpoint?.get("browseId")?.let { str(it) }
        val params = endpoint?.get("params")?.let { str(it) }
        var items = twoRowItems(carousel)
        if (browseId != null && params != null) {
            val full = runCatching {
                val data = browse(buildJsonObject {
                    put("browseId", browseId)
                    put("params", params)
                })
                collect(data, "musicTwoRowItemRenderer").mapNotNull { it as? JsonObject }
            }.getOrDefault(emptyList())
            if (full.isNotEmpty()) {
                items = full
            }
        }
        return items.mapNotNull { albumCard(it, artist, kind) }.distinctBy { it.browse_id }
    }

    private fun twoRowItems(carousel: JsonObject): List<JsonObject> {
        val contents = carousel["contents"] as? JsonArray ?: return emptyList()
        return contents.mapNotNull { (it as? JsonObject)?.get("musicTwoRowItemRenderer") as? JsonObject }
    }

    private fun albumCard(item: JsonObject, artist: String, kind: String): YtmAlbumCard? {
        val playlistId = (first(item["thumbnailOverlay"], "watchPlaylistEndpoint") as? JsonObject)?.get("playlistId")?.let { str(it) }
            ?: return null
        val segments = segments(runs(item["subtitle"]))
        val type = segments.firstOrNull()?.takeIf { it in KINDS } ?: kind
        val year = segments.firstOrNull { YEAR.matches(it) }
        return YtmAlbumCard(
            browse_id = LocalYoutube.PREFIX + "https://www.youtube.com/playlist?list=$playlistId",
            title = textOf(item["title"]),
            artist = artist,
            year = year,
            type = type,
            thumbnail = lastThumbnail(item["thumbnailRenderer"])?.let { upscale(it) },
        )
    }

    private fun relatedArtist(item: JsonObject): YtmArtistCard? {
        val id = browseEndpoint(item["navigationEndpoint"])?.get("browseId")?.let { str(it) } ?: return null
        if (!id.startsWith("UC")) {
            return null
        }
        return YtmArtistCard(
            browse_id = LocalYoutube.PREFIX + "https://www.youtube.com/channel/$id",
            name = textOf(item["title"]),
            thumbnail = lastThumbnail(item["thumbnailRenderer"])?.let { upscale(it) },
        )
    }

    private fun song(item: JsonObject, fallbackArtist: String): Track? {
        val columns = (item["flexColumns"] as? JsonArray).orEmpty().map { obj(obj(it, "musicResponsiveListItemFlexColumnRenderer"), "text") }
        val titleRuns = runs(columns.firstOrNull())
        val videoId = obj(item["playlistItemData"], null)?.get("videoId")?.let { str(it) }
            ?: titleRuns.firstNotNullOfOrNull { run -> obj(obj(run, "navigationEndpoint"), "watchEndpoint")?.get("videoId")?.let { str(it) } }
            ?: return null
        val artists = ArrayList<String>()
        var artistId: String? = null
        var album: String? = null
        for (column in columns.drop(1)) {
            for (run in runs(column)) {
                val text = obj(run, null)?.get("text")?.let { str(it) }.orEmpty()
                val id = browseEndpoint(obj(run, "navigationEndpoint"))?.get("browseId")?.let { str(it) }.orEmpty()
                if (id.startsWith("UC")) {
                    artists.add(text)
                    if (artistId == null) {
                        artistId = id
                    }
                } else if (id.startsWith("MPRE")) {
                    album = text
                }
            }
        }
        val fixed = (item["fixedColumns"] as? JsonArray).orEmpty()
            .joinToString("") { textOf(obj(obj(it, "musicResponsiveListItemFixedColumnRenderer"), "text")) }
            .trim()
        return Track(
            id = 0,
            title = titleRuns.joinToString("") { obj(it, null)?.get("text")?.let { text -> str(text) }.orEmpty() },
            artist = artists.joinToString(", ").ifBlank { fallbackArtist },
            duration = durationSeconds(fixed),
            album = album,
            source = "youtube",
            video_id = videoId,
            thumbnail = lastThumbnail(item["thumbnail"])?.let { upscale(it) } ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
            ytm_artist_id = artistId?.let { LocalYoutube.PREFIX + "https://www.youtube.com/channel/$it" },
        )
    }

    private fun panelTrack(item: JsonObject): Track? {
        val videoId = item["videoId"]?.let { str(it) } ?: return null
        val artists = ArrayList<String>()
        var artistId: String? = null
        var album: String? = null
        for (run in runs(item["longBylineText"])) {
            val text = obj(run, null)?.get("text")?.let { str(it) }.orEmpty()
            val id = browseEndpoint(obj(run, "navigationEndpoint"))?.get("browseId")?.let { str(it) }.orEmpty()
            if (id.startsWith("UC")) {
                artists.add(text)
                if (artistId == null) {
                    artistId = id
                }
            } else if (id.startsWith("MPRE")) {
                album = text
            }
        }
        val byline = segments(runs(item["longBylineText"]))
        return Track(
            id = 0,
            title = textOf(item["title"]),
            artist = artists.joinToString(", ").ifBlank { byline.firstOrNull().orEmpty() },
            duration = durationSeconds(textOf(item["lengthText"])),
            album = album,
            source = "youtube",
            video_id = videoId,
            thumbnail = lastThumbnail(item["thumbnail"])?.let { upscale(it) } ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
            ytm_artist_id = artistId?.let { LocalYoutube.PREFIX + "https://www.youtube.com/channel/$it" },
        )
    }

    private fun displayTitle(title: String): String {
        return SUFFIX.replace(NOISE_BRACKETS.replace(title, ""), "").trim()
    }

    private fun moods(data: JsonObject): List<RadioMood> {
        val result = ArrayList<RadioMood>()
        for (element in collect(data, "chipCloudChipRenderer")) {
            val chip = element as? JsonObject ?: continue
            val command = obj(obj(chip["navigationEndpoint"], "queueUpdateCommand"), "fetchContentsCommand") ?: continue
            val watch = obj(command, "watchEndpoint") ?: continue
            val playlistId = watch["playlistId"]?.let { str(it) } ?: continue
            val label = textOf(chip["text"])
            if (label.isBlank()) {
                continue
            }
            val id = chip["uniqueId"]?.let { str(it) } ?: label
            result.add(RadioMood(id, label, playlistId, watch["params"]?.let { str(it) }))
        }
        return result.distinctBy { it.id }
    }

    private fun sharesArtist(candidate: String, artistKey: String): Boolean {
        val key = cleanTitle(candidate)
        return key.isNotEmpty() && (key.contains(artistKey) || artistKey.contains(key))
    }

    private fun playlistItems(browseId: String, limit: Int): List<JsonObject> {
        val playlistId = if (browseId.startsWith("VL")) browseId else "VL$browseId"
        var data = browse(buildJsonObject { put("browseId", playlistId) })
        val result = ArrayList<JsonObject>()
        var pages = 0
        while (true) {
            result.addAll(collect(data, "musicResponsiveListItemRenderer").mapNotNull { it as? JsonObject })
            if (result.size >= limit || pages >= CONTINUATION_PAGES) {
                break
            }
            val token = (first(data, "continuationCommand") as? JsonObject)?.get("token")?.let { str(it) } ?: break
            data = browse(buildJsonObject { put("continuation", token) })
            pages += 1
        }
        return result.take(limit)
    }

    private fun browse(body: JsonObject): JsonObject {
        return request("browse", body)
    }

    private fun request(endpoint: String, body: JsonObject): JsonObject {
        val payload = buildJsonObject {
            for ((key, element) in body) {
                put(key, element)
            }
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", "1.${clientDate()}.01.00")
                    put("hl", "en")
                }
                putJsonObject("user") {}
            }
        }
        val request = okhttp3.Request.Builder()
            .url("$API_URL$endpoint?alt=json")
            .header("User-Agent", USER_AGENT)
            .header("Origin", ORIGIN)
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        Api.client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("YouTube Music HTTP ${response.code}")
            }
            return Api.json.parseToJsonElement(text).jsonObject
        }
    }

    private fun clientDate(): String {
        val format = SimpleDateFormat("yyyyMMdd", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date())
    }

    private fun durationSeconds(text: String): Double? {
        if (!DURATION.matches(text)) {
            return null
        }
        return text.split(":").fold(0L) { total, part -> total * 60 + (part.toLongOrNull() ?: 0L) }.toDouble()
    }

    private fun segments(runs: List<JsonElement>): List<String> {
        val texts = runs.map { obj(it, null)?.get("text")?.let { text -> str(text) }.orEmpty() }
        return texts.joinToString("").split(SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun lastThumbnail(element: JsonElement?): String? {
        val list = first(element, "thumbnails") as? JsonArray ?: return null
        return obj(list.lastOrNull(), null)?.get("url")?.let { str(it) }
    }

    private fun browseEndpoint(element: JsonElement?): JsonObject? {
        return obj(element, "browseEndpoint")
    }

    private fun obj(element: JsonElement?, key: String?): JsonObject? {
        val target = element as? JsonObject ?: return null
        if (key == null) {
            return target
        }
        return target[key] as? JsonObject
    }

    private fun str(element: JsonElement): String? {
        return (element as? JsonPrimitive)?.takeIf { it.isString }?.content
    }

    private fun runs(element: JsonElement?): List<JsonElement> {
        return (obj(element, null)?.get("runs") as? JsonArray).orEmpty()
    }

    private fun textOf(element: JsonElement?): String {
        return runs(element).joinToString("") { obj(it, null)?.get("text")?.let { text -> str(text) }.orEmpty() }
    }

    private fun first(element: JsonElement?, key: String): JsonElement? {
        return collect(element, key).firstOrNull()
    }

    private fun collect(element: JsonElement?, key: String): List<JsonElement> {
        val out = ArrayList<JsonElement>()
        findAll(element, key, out)
        return out
    }

    private fun findAll(element: JsonElement?, key: String, out: MutableList<JsonElement>) {
        when (element) {
            is JsonObject -> {
                for ((name, child) in element) {
                    if (name == key) {
                        out.add(child)
                    }
                    findAll(child, key, out)
                }
            }
            is JsonArray -> {
                for (child in element) {
                    findAll(child, key, out)
                }
            }
            else -> {}
        }
    }
}
