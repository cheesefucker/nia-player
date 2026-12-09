package cheese.nia.player.data.api

import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

class ApiException(val code: Int, message: String) : Exception(message)

/** Общий HTTP-клиент и JSON-парсер приложения. */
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

    fun mbCoverUrl(releaseGroupId: String): String = "https://coverartarchive.org/release-group/$releaseGroupId/front-250"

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
}
