package ru.ponos.music.data

import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Request
import ru.ponos.music.data.api.Api
import java.util.concurrent.TimeUnit

object ServerStatus {
    private const val CHECK_INTERVAL_MS = 30_000L

    val online = mutableStateOf(false)

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val probe = Api.client.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()
    private var started = false
    @Volatile
    private var checked = false

    fun current(): Boolean {
        if (!checked) {
            return check()
        }
        return online.value
    }

    val isOnline: Boolean
        get() = online.value

    fun start() {
        if (started) {
            return
        }
        started = true
        scope.launch {
            while (true) {
                check()
                delay(CHECK_INTERVAL_MS)
            }
        }
    }

    fun check(): Boolean {
        val base = Api.baseUrl.trimEnd('/')
        val ok = if (base.isBlank()) {
            false
        } else {
            try {
                probe.newCall(Request.Builder().url("$base/api/stats").get().build()).execute().use { it.isSuccessful }
            } catch (e: Exception) {
                false
            }
        }
        online.value = ok
        checked = true
        if (ok) {
            ru.ponos.music.data.sync.AutoUpload.trigger()
        }
        return ok
    }

    fun recheck() {
        scope.launch { check() }
    }
}
