package ru.ponos.music.data.sync

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.ponos.music.App
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.ServerStatus
import ru.ponos.music.i18n.tr
import ru.ponos.music.i18n.trf
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** PC → phone: albums are downloaded one by one on request. */
object AlbumDownloads {
    class State(val progress: SyncProgress?, val queued: Boolean, val error: String? = null)

    /** Remote album id → state, while queued or downloading, and after a failure. */
    val states = mutableStateMapOf<Long, State>()

    /** Bumped when an album appears on or disappears from the phone. */
    val changed = mutableIntStateOf(0)

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val lock = Mutex()

    fun isBusy(albumId: Long): Boolean = states[albumId]?.let { it.error == null } == true

    fun download(albumId: Long) {
        if (isBusy(albumId)) {
            return
        }
        states[albumId] = State(null, true)
        scope.launch {
            lock.withLock {
                try {
                    val result = SyncManager.pullAlbum(App.context, App.db, albumId) { progress ->
                        states[albumId] = State(progress, false)
                    }
                    if (result.errors.isEmpty()) {
                        states.remove(albumId)
                    } else {
                        states[albumId] = State(null, false, trf("Не скачано: {}", result.errors.size))
                    }
                } catch (e: Exception) {
                    states[albumId] = State(null, false, trf("Ошибка: {}", e.message))
                } finally {
                    changed.intValue++
                    App.libraryTick.value++
                }
            }
        }
    }

    fun removeLocalAlbum(localAlbumId: Long, done: () -> Unit) {
        scope.launch {
            lock.withLock {
                SyncManager.removePulledAlbum(App.db, localAlbumId)
            }
            changed.intValue++
            App.libraryTick.value++
            kotlinx.coroutines.withContext(Dispatchers.Main) { done() }
        }
    }

    fun removeRemoteAlbum(remoteTrackIds: Collection<Long>) {
        scope.launch {
            lock.withLock {
                SyncManager.removePulledTracks(App.db, remoteTrackIds)
            }
            changed.intValue++
            App.libraryTick.value++
        }
    }
}

/** Phone → PC: tracks recorded on the phone go to the PC on their own whenever the server is reachable. */
object AutoUpload {
    private const val RETRY_AFTER_MS = 30 * 60 * 1000L

    val progress = mutableStateOf<SyncProgress?>(null)
    val message = mutableStateOf<String?>(null)
    val pending = mutableIntStateOf(0)

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val running = AtomicBoolean(false)
    private val failedAt = ConcurrentHashMap<Long, Long>()

    val isRunning: Boolean
        get() = progress.value != null

    /** Called after every successful server check; [force] ignores the Wi‑Fi rule and earlier failures. */
    fun trigger(force: Boolean = false) {
        if (!force && (!AppSettings.autoUpload || (AppSettings.uploadWifiOnly && metered()))) {
            refreshPending()
            return
        }
        if (!running.compareAndSet(false, true)) {
            return
        }
        scope.launch {
            try {
                refreshPending()
                if (pending.intValue == 0) {
                    return@launch
                }
                if (!ServerStatus.current()) {
                    return@launch
                }
                val now = System.currentTimeMillis()
                val skip = if (force) emptySet() else failedAt.filterValues { now - it < RETRY_AFTER_MS }.keys
                if (force) {
                    failedAt.clear()
                }
                if (!force && pending.intValue <= skip.size) {
                    return@launch
                }
                progress.value = SyncProgress("push", 0, pending.intValue)
                val result = SyncManager.push(App.db, skip) { progress.value = it }
                for (id in result.failedIds) {
                    failedAt[id] = System.currentTimeMillis()
                }
                if (result.pushed + result.matched > 0) {
                    App.remoteAlbumsCache.value = null
                    App.refreshRemoteAlbums()
                    App.libraryTick.value++
                }
                message.value = buildString {
                    if (result.pushed > 0 || result.errors.isEmpty()) {
                        append(trf(tr("На ПК отправлено: {}"), result.pushed))
                    }
                    if (result.errors.isNotEmpty()) {
                        if (isNotEmpty()) append("\n")
                        append(trf(tr("Ошибок: {}"), result.errors.size)).append("\n").append(result.errors.take(3).joinToString("\n"))
                    }
                }
            } catch (e: Exception) {
                message.value = trf("Ошибка: {}", e.message)
            } finally {
                progress.value = null
                refreshPending()
                running.set(false)
            }
        }
    }

    fun refreshPending() {
        pending.intValue = try {
            App.db.pendingUploadCount(SyncManager.UPLOADABLE)
        } catch (e: Exception) {
            0
        }
    }

    private fun metered(): Boolean {
        val manager = App.context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        return manager.isActiveNetworkMetered
    }
}
