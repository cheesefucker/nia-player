package ru.ponos.music.ui.cover

import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import ru.ponos.music.data.api.Api

object CoverLinesStore {

    private val lock = Any()
    private val cache = HashMap<String, CoverLines?>()
    private val pending = HashMap<String, CompletableDeferred<CoverLines?>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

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
            val lines = withContext(Dispatchers.IO) {
                fetchAndVectorize(Api.client, url)
            }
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
        val request = Request.Builder().url(url).get().build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return null
                }
                val body = response.body ?: return null
                val bytes = body.bytes()
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bitmap == null) {
                    return null
                }
                val lines = vectorizeImage(bitmap)
                bitmap.recycle()
                lines
            }
        } catch (e: Exception) {
            null
        }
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
