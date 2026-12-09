package cheese.nia.player.ui.cover

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import cheese.nia.player.data.api.Api
import java.io.File

object CoverLinesStore {

    private val lock = Any()
    private val cache = HashMap<String, CoverLines?>()
    private val pending = HashMap<String, CompletableDeferred<CoverLines?>>()
    private const val DECODE_TARGET = 640

    @OptIn(ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(2))

    fun get(url: String): CoverLines? {
        synchronized(lock) {
            return cache[url]
        }
    }

    fun request(url: String) {
        var job: CompletableDeferred<CoverLines?>
        synchronized(lock) {
            val existing = pending[url]
            if (existing != null && !existing.isCompleted) {
                return
            }
            if (cache.containsKey(url)) {
                return
            }
            job = CompletableDeferred()
            pending[url] = job
        }
        scope.launch {
            val lines = fetchAndVectorize(Api.client, url)
            synchronized(lock) {
                cache[url] = lines
                pending.remove(url)
            }
            job.complete(lines)
        }
    }

    fun await(url: String): CompletableDeferred<CoverLines?>? {
        synchronized(lock) {
            return pending[url]
        }
    }

    private fun fetchAndVectorize(client: OkHttpClient, url: String): CoverLines? {
        return try {
            val bytes = if (url.startsWith("http://") || url.startsWith("https://")) {
                val request = Request.Builder().url(url).get().build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return null
                    }
                    response.body?.bytes() ?: return null
                }
            } else {
                val file = File(url.removePrefix("file://"))
                if (!file.exists()) {
                    return null
                }
                file.readBytes()
            }
            val bitmap = decodeScaled(bytes) ?: return null
            val lines = vectorizeImage(bitmap)
            bitmap.recycle()
            lines
        } catch (e: Exception) {
            android.util.Log.w("CoverLines", "vectorize failed: $url", e)
            null
        }
    }

    private fun decodeScaled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= DECODE_TARGET && bounds.outHeight / (sample * 2) >= DECODE_TARGET) {
            sample *= 2
        }
        val options = BitmapFactory.Options()
        options.inSampleSize = sample
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        return squareCrop(decoded)
    }

    private fun squareCrop(bitmap: Bitmap): Bitmap {
        if (bitmap.width == bitmap.height) {
            return bitmap
        }
        val side = minOf(bitmap.width, bitmap.height)
        val cropped = Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side)
        if (cropped !== bitmap) {
            bitmap.recycle()
        }
        return cropped
    }
}

suspend fun coverLines(url: String): CoverLines? {
    CoverLinesStore.request(url)
    val job = CoverLinesStore.await(url)
    if (job != null) {
        return job.await()
    }
    return CoverLinesStore.get(url)
}

@Composable
fun rememberCoverLines(url: String?): CoverLines? {
    val state = remember(url) { mutableStateOf<CoverLines?>(null) }
    LaunchedEffect(url) {
        if (url == null) {
            state.value = null
            return@LaunchedEffect
        }
        state.value = coverLines(url)
    }
    return state.value
}
