package ru.ponos.music.data.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import ru.ponos.music.data.ServerStatus
import ru.ponos.music.data.api.Api
import ru.ponos.music.player.PlayItem
import java.text.Normalizer

object ArtistTop {
    private val cache = mutableMapOf<String, List<String>>()
    private val translit = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "e", 'ж' to "zh", 'з' to "z",
        'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r",
        'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "c", 'ч' to "ch", 'ш' to "sh", 'щ' to "sch",
        'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya",
    )
    private val brackets = Regex("[(\\[{][^)\\]}]*[)\\]}]")
    private val featuring = Regex("\\s(feat|ft)\\.?\\s.*$")

    suspend fun titles(name: String): List<String> {
        val key = latinKey(name)
        if (key.isEmpty()) {
            return emptyList()
        }
        synchronized(cache) {
            cache[key]?.let { return it }
        }
        val loaded = withContext(Dispatchers.IO) {
            try {
                if (ServerStatus.isOnline && Api.isConfigured()) fromServer(name) else fromYoutube(name)
            } catch (e: Exception) {
                android.util.Log.w("ArtistTop", "top for $name failed", e)
                null
            }
        } ?: return emptyList()
        synchronized(cache) {
            cache[key] = loaded
        }
        return loaded
    }

    fun byPopularity(tracks: List<PlayItem>, titles: List<String>): List<PlayItem> {
        val ranks = HashMap<String, Int>()
        titles.forEachIndexed { index, title ->
            val key = titleKey(title)
            if (key.isNotEmpty() && key !in ranks) {
                ranks[key] = index
            }
        }
        val seen = HashSet<String>()
        return tracks
            .mapIndexed { order, track -> Triple(track, order, titleKey(track.title)) }
            .filter { (_, _, key) -> key !in ranks || seen.add(key) }
            .sortedWith(compareBy<Triple<PlayItem, Int, String>> { ranks[it.third] ?: Int.MAX_VALUE }.thenBy { it.second })
            .map { it.first }
    }

    private fun latinKey(text: String): String {
        val folded = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFKC)
        val builder = StringBuilder()
        for (ch in folded) {
            val mapped = translit[ch]
            if (mapped != null) {
                builder.append(mapped)
            } else if (ch.isLetterOrDigit()) {
                builder.append(ch)
            }
        }
        return builder.toString()
    }

    private fun titleKey(title: String): String {
        val base = featuring.replace(brackets.replace(title.lowercase(), " "), "")
        return latinKey(base).ifEmpty { latinKey(title) }
    }

    private fun fromServer(name: String): List<String> {
        val url = "${Api.baseUrl.trimEnd('/')}/api/artist-top".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("name", name)
            .build()
        val body = Api.client.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("server ${response.code}")
            }
            response.body?.string().orEmpty()
        }
        val data = Api.json.parseToJsonElement(body) as? JsonObject ?: return emptyList()
        val titles = data["titles"] as? JsonArray ?: return emptyList()
        return titles.mapNotNull { it.jsonPrimitive.contentOrNull }
    }

    private suspend fun fromYoutube(name: String): List<String> {
        val key = latinKey(name)
        return LocalYoutube.search(name).songs
            .filter { song -> song.artist.split(",", "&").any { latinKey(it) == key } }
            .map { it.title }
    }
}
