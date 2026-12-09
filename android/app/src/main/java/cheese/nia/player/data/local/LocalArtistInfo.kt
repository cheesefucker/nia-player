package cheese.nia.player.data.local

import android.util.Log
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import cheese.nia.player.App
import cheese.nia.player.data.api.Api
import cheese.nia.player.data.api.ArtistExternal
import cheese.nia.player.data.api.ExternalBio
import cheese.nia.player.data.api.ExternalLink
import cheese.nia.player.data.api.ExternalRelease
import cheese.nia.player.data.db.LibraryBuilder
import java.io.File
import java.net.URLEncoder
import cheese.nia.player.i18n.trf

object LocalArtistInfo {
    private const val TAG = "LocalArtistInfo"
    private const val USER_AGENT = "nia-player/0.1 ( self-hosted personal music library )"
    private const val MB = "https://musicbrainz.org/ws/2"
    private const val REFRESH_AFTER_MS = 3L * 24 * 3600 * 1000
    private const val BROWSE_LIMIT = 100
    private const val MAX_RELEASE_GROUPS = 300
    private const val MB_INTERVAL_MS = 1100L
    private const val MB_ATTEMPTS = 5

    private val bioLangs = listOf("ru", "en")
    private val wikidataRe = Regex("wikidata\\.org/wiki/(Q\\d+)")
    private val wikipediaRe = Regex("https?://(\\w+)\\.wikipedia\\.org/wiki/(.+)$")
    private val yearRe = Regex("^(\\d{4})")
    private val linkLabels = mapOf(
        "official homepage" to "Сайт",
        "wikipedia" to "Википедия",
        "youtube" to "YouTube",
        "bandcamp" to "Bandcamp",
        "soundcloud" to "SoundCloud",
        "last.fm" to "Last.fm",
        "discogs" to "Discogs",
        "genius" to "Genius",
    )
    private val hostLabels = mapOf(
        "open.spotify.com" to "Spotify",
        "music.apple.com" to "Apple Music",
        "music.yandex.ru" to "Яндекс Музыка",
        "music.yandex.com" to "Яндекс Музыка",
        "instagram.com" to "Instagram",
        "vk.com" to "VK",
        "t.me" to "Telegram",
        "twitter.com" to "X",
        "x.com" to "X",
        "tiktok.com" to "TikTok",
        "youtube.com" to "YouTube",
        "music.youtube.com" to "YouTube Music",
        "soundcloud.com" to "SoundCloud",
        "genius.com" to "Genius",
        "discogs.com" to "Discogs",
        "last.fm" to "Last.fm",
    )

    private val lock = Any()
    private var lastMbCall = 0L

    fun get(name: String, ownedTitles: Collection<String>, force: Boolean): ArtistExternal? {
        val key = LibraryBuilder.artistMergeKey(name)
        val file = File(File(App.context.filesDir, "artist_info"), key.hashCode().toUInt().toString(16) + ".json")
        var info: ArtistExternal? = null
        if (file.exists() && !force) {
            info = runCatching { Api.json.decodeFromString(ArtistExternal.serializer(), file.readText()) }.getOrNull()
            val age = System.currentTimeMillis() - file.lastModified()
            if (info != null && age > REFRESH_AFTER_MS) {
                info = fetchSafely(name) ?: info
                save(file, info)
            }
        }
        if (info == null) {
            info = fetchSafely(name) ?: return null
            save(file, info)
        }
        val owned = ownedTitles.map { releaseKey(it) }.toSet()
        return info.copy(releases = info.releases.map { it.copy(owned = releaseKey(it.title) in owned) })
    }

    private fun save(file: File, info: ArtistExternal) {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(Api.json.encodeToString(ArtistExternal.serializer(), info))
        }
    }

    private fun releaseKey(title: String): String {
        return LibraryBuilder.normalize(title.replace(Regex("[(\\[].*?[)\\]]"), " ")).replace(Regex("[^\\p{L}\\p{N}]"), "")
    }

    private fun fetchSafely(name: String): ArtistExternal? {
        return try {
            fetch(name)
        } catch (e: Exception) {
            Log.w(TAG, "artist info failed: $name", e)
            null
        }
    }

    private fun fetch(name: String): ArtistExternal? {
        val mbid = findArtist(name) ?: return null
        val artist = mbJson("artist/$mbid?inc=url-rels+genres").jsonObject
        val relations = artist["relations"]?.jsonArray ?: JsonArray(emptyList())
        val genres = (artist["genres"]?.jsonArray ?: JsonArray(emptyList()))
            .map { it.jsonObject }
            .sortedByDescending { it["count"]?.jsonPrimitive?.intOrNull ?: 0 }
            .mapNotNull { it["name"]?.jsonPrimitive?.contentOrNull }
            .take(6)
        val life = artist["life-span"] as? JsonObject
        val ended = (life?.get("ended") as? JsonPrimitive)?.contentOrNull == "true"
        return ArtistExternal(
            available = true,
            type = string(artist["type"]),
            country = string((artist["area"] as? JsonObject)?.get("name")),
            begin_area = string((artist["begin-area"] as? JsonObject)?.get("name")),
            begin = year(string(life?.get("begin"))),
            end = if (ended) year(string(life?.get("end"))) else null,
            genres = genres,
            links = links(relations),
            bio = bio(relations),
            releases = releaseGroups(mbid),
            fetched_at = System.currentTimeMillis() / 1000.0,
        )
    }

    private fun findArtist(name: String): String? {
        val query = URLEncoder.encode("artist:\"${name.replace("\"", "")}\"", "UTF-8")
        val result = mbJson("artist?query=$query&limit=5").jsonObject
        val target = LibraryBuilder.artistMergeKey(name)
        val candidates = result["artists"]?.jsonArray?.map { it.jsonObject } ?: return null
        val exact = candidates.firstOrNull { candidate ->
            val names = listOfNotNull(string(candidate["name"]), string(candidate["sort-name"])) +
                ((candidate["aliases"] as? JsonArray)?.mapNotNull { string((it as? JsonObject)?.get("name")) } ?: emptyList())
            names.any { LibraryBuilder.artistMergeKey(it) == target }
        }
        val best = exact ?: candidates.firstOrNull { ((it["score"] as? JsonPrimitive)?.intOrNull ?: 0) >= 95 }
        return string(best?.get("id"))
    }

    private fun releaseGroups(mbid: String): List<ExternalRelease> {
        val groups = ArrayList<ExternalRelease>()
        var offset = 0
        while (offset < MAX_RELEASE_GROUPS) {
            val data = mbJson("release-group?artist=$mbid&limit=$BROWSE_LIMIT&offset=$offset").jsonObject
            val page = data["release-groups"]?.jsonArray ?: break
            for (item in page) {
                val group = item.jsonObject
                groups.add(
                    ExternalRelease(
                        id = string(group["id"]) ?: continue,
                        title = string(group["title"]).orEmpty(),
                        type = string(group["primary-type"]),
                        secondary = (group["secondary-types"] as? JsonArray)?.mapNotNull { string(it) } ?: emptyList(),
                        year = year(string(group["first-release-date"])),
                    ),
                )
            }
            offset += page.size
            val total = (data["release-group-count"] as? JsonPrimitive)?.intOrNull ?: 0
            if (page.isEmpty() || offset >= total) {
                break
            }
        }
        return groups
    }

    private fun links(relations: JsonArray): List<ExternalLink> {
        val result = ArrayList<ExternalLink>()
        val seen = HashSet<String>()
        for (item in relations) {
            val relation = item as? JsonObject ?: continue
            val url = string((relation["url"] as? JsonObject)?.get("resource")) ?: continue
            if (string(relation["ended"]) == "true") {
                continue
            }
            val host = Regex("https?://(?:www\\.)?([^/]+)").find(url)?.groupValues?.get(1)?.lowercase().orEmpty()
            val label = hostLabels[host] ?: linkLabels[string(relation["type"]).orEmpty()] ?: continue
            if (seen.add(label)) {
                result.add(ExternalLink(label, url))
            }
        }
        return result
    }

    private fun bio(relations: JsonArray): ExternalBio? {
        val direct = HashMap<String, String>()
        var wikidata: String? = null
        for (item in relations) {
            val url = string(((item as? JsonObject)?.get("url") as? JsonObject)?.get("resource")) ?: continue
            val wiki = wikipediaRe.find(url)
            if (wiki != null) {
                direct[wiki.groupValues[1]] = wiki.groupValues[2]
            }
            val data = wikidataRe.find(url)
            if (data != null) {
                wikidata = data.groupValues[1]
            }
        }
        var found: Pair<String, String>? = null
        val entity = wikidata
        if (entity != null) {
            found = runCatching {
                val json = getJson("https://www.wikidata.org/wiki/Special:EntityData/$entity.json").jsonObject
                val sitelinks = json["entities"]?.jsonObject?.get(entity)?.jsonObject?.get("sitelinks") as? JsonObject
                bioLangs.firstNotNullOfOrNull { lang ->
                    string((sitelinks?.get("${lang}wiki") as? JsonObject)?.get("title"))?.let { lang to it }
                }
            }.getOrNull()
        }
        if (found == null) {
            found = bioLangs.firstNotNullOfOrNull { lang -> direct[lang]?.let { lang to java.net.URLDecoder.decode(it, "UTF-8") } }
        }
        val (lang, title) = found ?: return null
        return runCatching {
            val encoded = URLEncoder.encode(title.replace(' ', '_'), "UTF-8").replace("+", "%20")
            val summary = getJson("https://$lang.wikipedia.org/api/rest_v1/page/summary/$encoded").jsonObject
            val text = string(summary["extract"])?.trim()
            if (text.isNullOrEmpty()) {
                null
            } else {
                val page = string(((summary["content_urls"] as? JsonObject)?.get("desktop") as? JsonObject)?.get("page"))
                ExternalBio(text, page, lang)
            }
        }.getOrNull()
    }

    private fun string(element: JsonElement?): String? {
        return (element as? JsonPrimitive)?.contentOrNull
    }

    private fun year(date: String?): Int? {
        return yearRe.find(date.orEmpty())?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun mbJson(path: String): JsonElement {
        val separator = if (path.contains('?')) "&" else "?"
        val url = "$MB/$path${separator}fmt=json"
        var attempt = 0
        while (true) {
            synchronized(lock) {
                val wait = lastMbCall + MB_INTERVAL_MS - System.currentTimeMillis()
                if (wait > 0) {
                    Thread.sleep(wait)
                }
                lastMbCall = System.currentTimeMillis()
            }
            try {
                return getJson(url)
            } catch (e: RateLimited) {
                attempt += 1
                if (attempt >= MB_ATTEMPTS) {
                    throw e
                }
                Thread.sleep(3000L * attempt)
            }
        }
    }

    private class RateLimited(url: String) : IllegalStateException(trf("MusicBrainz перегружен (503): {}", url))

    private fun getJson(url: String): JsonElement {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()
        Api.client.newCall(request).execute().use { response ->
            if (response.code == 503) {
                throw RateLimited(url)
            }
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code} $url")
            }
            return Api.json.parseToJsonElement(response.body!!.string())
        }
    }
}
