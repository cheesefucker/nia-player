package cheese.nia.player.data.local

import android.content.Context
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import org.libtorrent4j.SessionManager
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import cheese.nia.player.i18n.tr

object TorrentEngine {
    private const val MAGNET_TIMEOUT_S = 120
    private const val POLL_MS = 1000L

    private val handles = ConcurrentHashMap<Long, TorrentHandle>()
    private var session: SessionManager? = null

    @Synchronized
    private fun session(): SessionManager {
        val existing = session
        if (existing != null && existing.isRunning) {
            return existing
        }
        val created = SessionManager(false)
        created.start()
        session = created
        return created
    }

    @Synchronized
    private fun stopIfIdle() {
        if (handles.isEmpty()) {
            session?.stop()
            session = null
        }
    }

    suspend fun run(context: Context, job: PhoneJob, onProgress: (Double, Long?, Double?) -> Unit): File? = withContext(Dispatchers.IO) {
        val root = File(context.getExternalFilesDir(null) ?: context.filesDir, "torrents/${job.id}").also { it.mkdirs() }
        val manager = session()
        try {
            val info = loadInfo(manager, job, root)
            manager.download(info, root)
            var handle: TorrentHandle? = null
            while (true) {
                ensureActive()
                handle = handle ?: manager.find(info.infoHash())
                val current = handle
                if (current != null && current.isValid) {
                    handles[job.id] = current
                    val status = current.status()
                    onProgress(status.progress().toDouble(), info.totalSize(), status.downloadRate().toDouble())
                    if (status.isFinished || status.isSeeding) {
                        manager.remove(current)
                        handles.remove(job.id)
                        return@withContext File(root, info.name())
                    }
                }
                delay(POLL_MS)
            }
            @Suppress("UNREACHABLE_CODE")
            null
        } finally {
            handles.remove(job.id)?.let { runCatching { manager.remove(it) } }
            stopIfIdle()
        }
    }

    fun cancel(jobId: Long) {
        val handle = handles.remove(jobId) ?: return
        runCatching { session?.remove(handle) }
    }

    private fun loadInfo(manager: SessionManager, job: PhoneJob, root: File): TorrentInfo {
        val file = job.torrentFile
        if (file != null) {
            return TorrentInfo.bdecode(File(file).readBytes())
        }
        val magnet = job.magnet ?: throw IllegalStateException(tr("нет magnet-ссылки"))
        val data = manager.fetchMagnet(magnet, MAGNET_TIMEOUT_S, root)
            ?: throw IllegalStateException(tr("не удалось получить метаданные торрента"))
        return TorrentInfo.bdecode(data)
    }
}
