package ru.ponos.music.data.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.File
import java.util.concurrent.TimeUnit

class ApiException(val code: Int, message: String) : Exception(message)

object Api {
    val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    var baseUrl: String = ""

    fun isConfigured(): Boolean = baseUrl.isNotBlank()

    private fun url(path: String): HttpUrl {
        val base = baseUrl.trimEnd('/')
        return "$base$path".toHttpUrlOrNull() ?: throw ApiException(0, "Некорректный адрес: $base$path")
    }

    private inline fun <reified T> getJson(path: String): T {
        val request = Request.Builder().url(url(path)).get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiException(response.code, "HTTP ${response.code} $path")
            }
            return json.decodeFromString(response.body!!.string())
        }
    }

    private inline fun <reified T> postJson(path: String): T {
        val body = "".toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url(url(path)).post(body).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiException(response.code, "HTTP ${response.code} $path")
            }
            return json.decodeFromString(response.body!!.string())
        }
    }

    private inline fun <reified T> postJsonBody(path: String, body: String): T {
        val request = Request.Builder()
            .url(url(path))
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiException(response.code, "HTTP ${response.code} $path")
            }
            return json.decodeFromString(response.body!!.string())
        }
    }

    fun stats(): Stats = getJson("/api/stats")

    fun albums(limit: Int = 5000, offset: Int = 0): List<Album> =
        getJson("/api/albums?limit=$limit&offset=$offset")

    fun albumDetail(id: Long): AlbumDetail = getJson("/api/albums/$id")

    fun randomTracks(limit: Int = 50): List<Track> = getJson("/api/tracks/random?limit=$limit")

    fun artists(): List<Artist> = getJson("/api/artists")

    fun artistDetail(id: Long): ArtistDetail = getJson("/api/artists/$id")

    fun artistTracks(id: Long): List<Track> = getJson("/api/artists/$id/tracks")

    fun search(q: String): SearchResponse =
        getJson("/api/search?q=" + q.replace(" ", "+"))

    fun radio(trackId: Long): RadioResponse {
        val form = FormBody.Builder().add("track_id", trackId.toString()).build()
        val request = Request.Builder().url(url("/api/radio")).post(form).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiException(response.code, "HTTP ${response.code} /api/radio")
            }
            return json.decodeFromString(response.body!!.string())
        }
    }

    fun ytmSearch(q: String): YtmSearchResponse =
        getJson("/api/ytm/search?q=" + q.replace(" ", "+"))

    fun ytmArtist(browseId: String): YtmArtistPage = getJson("/api/ytm/artist/$browseId")

    fun ytmAlbum(browseId: String): YtmAlbumPage = getJson("/api/ytm/album/$browseId")

    fun downloads(): List<DownloadItem> = getJson("/api/downloads")

    fun deleteDownload(id: Long): Map<String, Any?> {
        val request = Request.Builder().url(url("/api/downloads/$id")).delete().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiException(response.code, "HTTP ${response.code} /api/downloads/$id")
            }
            val element = json.parseToJsonElement(response.body!!.string())
            return (element as? kotlinx.serialization.json.JsonObject)?.toMap() ?: emptyMap()
        }
    }

    fun sourcesStatus(): Map<String, Any?> {
        val request = Request.Builder().url(url("/api/sources/status")).get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiException(response.code, "HTTP ${response.code} /api/sources/status")
            }
            @Suppress("UNCHECKED_CAST")
            return json.parseToJsonElement(response.body!!.string()).let {
                (it as? kotlinx.serialization.json.JsonObject)?.toMap() ?: emptyMap()
            }
        }
    }

    fun youtubeDownload(videoId: String, title: String, artist: String, album: String, thumbnail: String?): DownloadItem {
        val body = buildString {
            append("{\"video_id\":\"")
            append(json.encodeToString(kotlinx.serialization.json.JsonPrimitive(videoId)))
            append("\",\"title\":\"")
            append(json.encodeToString(kotlinx.serialization.json.JsonPrimitive(title)))
            append("\",\"artist\":\"")
            append(json.encodeToString(kotlinx.serialization.json.JsonPrimitive(artist)))
            append("\",\"album\":\"")
            append(json.encodeToString(kotlinx.serialization.json.JsonPrimitive(album)))
            append("\"")
            if (thumbnail != null) {
                append(",\"thumbnail\":\"")
                append(json.encodeToString(kotlinx.serialization.json.JsonPrimitive(thumbnail)))
                append("\"")
            }
            append("}")
        }
        return postJsonBody("/api/youtube/download", body)
    }

    fun ytmAlbumDownload(browseId: String): DownloadItem = postJsonBody("/api/ytm/album/$browseId/download", "")

    fun soulseekConnect(username: String, password: String): SoulseekStatus {
        val body = buildString {
            append("{\"username\":\"")
            append(json.encodeToString(kotlinx.serialization.json.JsonPrimitive(username)))
            append("\",\"password\":\"")
            append(json.encodeToString(kotlinx.serialization.json.JsonPrimitive(password)))
            append("\"}")
        }
        return postJsonBody("/api/soulseek/connect", body)
    }

    fun soulseekDisconnect(): SoulseekStatus = postJsonBody("/api/soulseek/disconnect", "")

    fun soulseekSearch(query: String): Map<String, Any?> {
        val body = buildString {
            append("{\"query\":\"")
            append(json.encodeToString(kotlinx.serialization.json.JsonPrimitive(query)))
            append("\"}")
        }
        val element = json.parseToJsonElement(postJsonRaw("/api/soulseek/search", body))
        return (element as? kotlinx.serialization.json.JsonObject)?.toMap() ?: emptyMap()
    }

    fun soulseekResults(searchId: String): SoulseekSearchResponse = getJson("/api/soulseek/search/$searchId")

    fun soulseekDownload(username: String, directory: String, title: String?): DownloadItem {
        val body = buildString {
            append("{\"username\":\"")
            append(json.encodeToString(kotlinx.serialization.json.JsonPrimitive(username)))
            append("\",\"directory\":\"")
            append(json.encodeToString(kotlinx.serialization.json.JsonPrimitive(directory)))
            append("\"")
            if (title != null) {
                append(",\"title\":\"")
                append(json.encodeToString(kotlinx.serialization.json.JsonPrimitive(title)))
                append("\"")
            }
            append("}")
        }
        return postJsonBody("/api/soulseek/download", body)
    }

    fun musicbrainzStatus(): MbStatus = getJson("/api/musicbrainz/status")

    fun musicbrainzSync(force: Boolean = false): Map<String, Any?> {
        val element = json.parseToJsonElement(postJsonRaw("/api/musicbrainz/sync?force=$force", ""))
        return (element as? kotlinx.serialization.json.JsonObject)?.toMap() ?: emptyMap()
    }

    private fun postJsonRaw(path: String, body: String): String {
        val request = Request.Builder()
            .url(url(path))
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiException(response.code, "HTTP ${response.code} $path")
            }
            return response.body!!.string()
        }
    }

    fun syncManifest(): SyncManifest = getJson("/api/sync/manifest")

    fun scanStatus(): ScanStatus = getJson("/api/sync/status")

    fun startScan(full: Boolean): Map<String, Any?> {
        val body = "".toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url(url("/api/sync/scan?full=$full")).post(body).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw ApiException(response.code, "HTTP ${response.code} /api/sync/scan")
            val element = json.parseToJsonElement(response.body!!.string())
            return (element as? kotlinx.serialization.json.JsonObject)?.toMap() ?: emptyMap()
        }
    }

    fun streamUrl(trackId: Long, quality: String): String =
        url("/api/tracks/$trackId/stream?quality=$quality").toString()

    fun localStreamUrl(trackId: Long): String =
        url("/api/tracks/$trackId/stream?quality=original").toString()

    fun youtubeStreamUrl(videoId: String): String =
        url("/api/youtube/$videoId/stream").toString()

    fun ytmImageUrl(rawUrl: String): String =
        url("/api/ytm/image?url=" + rawUrl.replace(" ", "+")).toString()

    fun syncTrackFileUrl(trackId: Long): String = url("/api/sync/track/$trackId/file").toString()

    fun syncAlbumCoverUrl(albumId: Long): String = url("/api/sync/album/$albumId/cover").toString()

    fun albumCoverUrl(albumId: Long): String = url("/api/albums/$albumId/cover").toString()

    fun coverRequest(path: String): Request = Request.Builder().url(url(path)).get().build()

    fun downloadFile(urlString: String, target: File, onProgress: ((Double) -> Unit)? = null) {
        val request = Request.Builder().url(urlString).get().build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiException(response.code, "HTTP ${response.code} download")
            }
            val body = response.body ?: return
            val total = body.contentLength()
            target.parentFile?.mkdirs()
            val buffer = ByteArray(64 * 1024)
            target.outputStream().use { out ->
                var written = 0L
                while (true) {
                    val read = body.source().read(buffer)
                    if (read == -1) break
                    out.write(buffer, 0, read)
                    written += read
                    if (total > 0) onProgress?.invoke(written.toDouble() / total)
                }
            }
        }
    }

    fun uploadTrack(
        file: File,
        title: String,
        artist: String,
        album: String,
        year: Int?,
        trackNo: Int?,
        cover: File?,
    ): SyncTrackUploadResult {
        val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
        builder.addFormDataPart(
            "file", file.name,
            file.asRequestBody("application/octet-stream".toMediaType())
        )
        builder.addFormDataPart("title", title)
        builder.addFormDataPart("artist", artist)
        builder.addFormDataPart("album", album)
        if (year != null) builder.addFormDataPart("year", year.toString())
        if (trackNo != null) builder.addFormDataPart("track_no", trackNo.toString())
        if (cover != null && cover.exists()) {
            builder.addFormDataPart(
                "cover", cover.name,
                cover.asRequestBody("application/octet-stream".toMediaType())
            )
        }
        val request = Request.Builder()
            .url(url("/api/sync/upload/track"))
            .post(builder.build())
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiException(response.code, "HTTP ${response.code} upload")
            }
            return json.decodeFromString(response.body!!.string())
        }
    }

    fun deleteRemoteTrack(trackId: Long): Map<String, Any?> =
        postJson("/api/sync/delete/track/$trackId")

    fun health(): Boolean {
        return try {
            stats()
            true
        } catch (e: Exception) {
            false
        }
    }

    fun toMap(element: kotlinx.serialization.json.JsonElement?): Map<String, Any?> =
        (element as? kotlinx.serialization.json.JsonObject)?.toMap() ?: emptyMap()

    private fun kotlinx.serialization.json.JsonObject.toMap(): Map<String, Any?> {
        val result = LinkedHashMap<String, Any?>()
        for ((k, v) in this) {
            result[k] = when (v) {
                is kotlinx.serialization.json.JsonPrimitive -> v.toAny()
                is kotlinx.serialization.json.JsonObject -> v.toMap()
                is kotlinx.serialization.json.JsonArray -> v.map { it.toAny() }
            }
        }
        return result
    }

    private fun kotlinx.serialization.json.JsonElement.toAny(): Any? = when (this) {
        is kotlinx.serialization.json.JsonPrimitive -> {
            if (isString) {
                content
            } else {
                booleanOrNull ?: longOrNull ?: doubleOrNull ?: content
            }
        }
        is kotlinx.serialization.json.JsonObject -> toMap()
        is kotlinx.serialization.json.JsonArray -> map { it.toAny() }
    }
}
