package ru.ponos.music.data.local

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import ru.ponos.music.App
import ru.ponos.music.data.ServerStatus
import ru.ponos.music.data.api.Api
import java.io.File
import java.security.MessageDigest
import java.text.Normalizer

object ArtistPhotos {
    private const val SEARCH_URL = "https://api.deezer.com/search/artist"
    private const val EMPTY_PICTURE = "/artist//"
    private const val EMPTY_HASH = "d41d8cd98f00b204e9800998ecf8427e"
    private const val MISSING_TTL_MS = 14L * 24 * 3600 * 1000
    private const val REQUEST_GAP_MS = 300L
    private const val MIN_IMAGE_BYTES = 1024
    private const val RETRY_MS = 10L * 60 * 1000
    private const val NONE = ""

    private val known = mutableStateMapOf<String, String>()
    private val pending = mutableSetOf<String>()
    private val failedAt = mutableMapOf<String, Long>()
    private val queue = Channel<String>(Channel.UNLIMITED)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var started = false

    fun photo(name: String): String? {
        val key = nameKey(name)
        if (key.isEmpty()) {
            return null
        }
        val cached = known[key]
        if (cached != null) {
            return cached.ifEmpty { null }
        }
        request(name, key)
        return null
    }

    fun nameKey(name: String): String {
        val folded = Normalizer.normalize(name.lowercase(), Normalizer.Form.NFKD)
        return folded.filter { it.isLetterOrDigit() }
    }

    private fun request(name: String, key: String) {
        synchronized(pending) {
            val failed = failedAt[key]
            if (failed != null && System.currentTimeMillis() - failed < RETRY_MS) {
                return
            }
            if (!pending.add(key)) {
                return
            }
            if (!started) {
                started = true
                scope.launch { work() }
            }
        }
        queue.trySend(name)
    }

    private suspend fun work() {
        for (name in queue) {
            val key = nameKey(name)
            val fromDisk = diskState(key)
            if (fromDisk != null) {
                known[key] = fromDisk
                synchronized(pending) { pending.remove(key) }
                continue
            }
            val result = try {
                fetch(name, key)
            } catch (e: Exception) {
                android.util.Log.w("ArtistPhotos", "photo $name failed", e)
                null
            }
            synchronized(pending) {
                if (result == null) {
                    failedAt[key] = System.currentTimeMillis()
                }
                pending.remove(key)
            }
            if (result != null) {
                known[key] = result
            }
            delay(REQUEST_GAP_MS)
        }
    }

    private fun directory(): File {
        val dir = File(App.context.filesDir, "artist_photos")
        dir.mkdirs()
        return dir
    }

    private fun base(key: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun diskState(key: String): String? {
        val name = base(key)
        val photo = File(directory(), "$name.jpg")
        if (photo.exists()) {
            return photo.absolutePath
        }
        val missing = File(directory(), "$name.none")
        if (missing.exists() && System.currentTimeMillis() - missing.lastModified() < MISSING_TTL_MS) {
            return NONE
        }
        return null
    }

    private fun fetch(name: String, key: String): String? {
        val bytes = if (ServerStatus.isOnline && Api.isConfigured()) fromServer(name) else fromDeezer(name)
        val file = base(key)
        if (bytes == null) {
            File(directory(), "$file.none").writeText("")
            return NONE
        }
        val target = File(directory(), "$file.jpg")
        val temp = File(directory(), "$file.tmp")
        temp.writeBytes(bytes)
        temp.renameTo(target)
        File(directory(), "$file.none").delete()
        return target.absolutePath
    }

    private fun fromServer(name: String): ByteArray? {
        val url = "${Api.baseUrl.trimEnd('/')}/api/artist-photo".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("name", name)
            ?.build() ?: return null
        Api.client.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
            if (response.code == 404) {
                return null
            }
            if (!response.isSuccessful) {
                throw IllegalStateException("server ${response.code}")
            }
            return response.body?.bytes()?.takeIf { it.size >= MIN_IMAGE_BYTES }
        }
    }

    private fun fromDeezer(name: String): ByteArray? {
        val url = SEARCH_URL.toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("q", name)
            .addQueryParameter("limit", "10")
            .build()
        val body = Api.client.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("deezer ${response.code}")
            }
            response.body?.string().orEmpty()
        }
        val data = Api.json.parseToJsonElement(body) as? JsonObject ?: return null
        val candidates = data["data"] as? JsonArray ?: return null
        val key = nameKey(name)
        var bestFans = -1L
        var bestPicture: String? = null
        for (element in candidates) {
            val candidate = element as? JsonObject ?: continue
            val candidateName = candidate["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val picture = candidate["picture_xl"]?.jsonPrimitive?.contentOrNull
                ?: candidate["picture_big"]?.jsonPrimitive?.contentOrNull
                ?: ""
            val fans = candidate["nb_fan"]?.jsonPrimitive?.longOrNull ?: 0L
            if (nameKey(candidateName) == key && picture.isNotEmpty() && !picture.contains(EMPTY_PICTURE) && !picture.contains(EMPTY_HASH) && fans > bestFans) {
                bestFans = fans
                bestPicture = picture
            }
        }
        val picture = bestPicture ?: return null
        Api.client.newCall(Request.Builder().url(picture).get().build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("deezer image ${response.code}")
            }
            if (response.request.url.toString().contains(EMPTY_HASH)) {
                return null
            }
            return response.body?.bytes()?.takeIf { it.size >= MIN_IMAGE_BYTES }
        }
    }
}
