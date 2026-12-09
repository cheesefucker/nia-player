package cheese.nia.player.data.local

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import cheese.nia.player.data.AppSettings
import cheese.nia.player.data.api.SoulseekCandidate
import cheese.nia.player.data.api.SoulseekSearchResponse
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.zip.InflaterInputStream
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trf

@Serializable
data class SlskFile(
    val filename: String,
    val size: Long,
    val bitrate: Int? = null,
    val duration: Int? = null,
    val sampleRate: Int? = null,
    val bitDepth: Int? = null,
) {
    val extension: String
        get() = filename.substringAfterLast('.', "").lowercase()

    val baseName: String
        get() = filename.substringAfterLast('\\').substringAfterLast('/')
}

data class SlskStatus(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val username: String? = null,
    val error: String? = null,
)

object LocalSoulseek {
    val AUDIO_EXTENSIONS = setOf("flac", "mp3", "ogg", "opus", "m4a", "aac", "wav", "wv", "ape", "alac", "aiff")
    val EXTRA_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")
    const val MAX_EXTRA_SIZE = 30L * 1024 * 1024

    private const val TAG = "LocalSoulseek"
    private const val HOST = "server.slsknet.org"
    private const val PORT = 2242
    private const val CLIENT_VERSION = 160
    private const val CLIENT_MINOR = 1
    private const val MAX_FRAME = 64 * 1024 * 1024
    private const val SEARCH_WINDOW_MS = 25_000L
    private const val IDLE_DISCONNECT_MS = 15 * 60_000L
    private const val QUEUE_TIMEOUT_MS = 30 * 60_000L
    private const val STALL_TIMEOUT_MS = 2 * 60_000L
    private const val PING_INTERVAL_MS = 5 * 60_000L
    private const val MAX_RESPONSES = 400
    private const val MAX_CONNECTIONS = 192
    private const val THREAD_STACK = 256L * 1024
    private const val PEER_IDLE_MS = 20_000

    private val LOSSLESS = setOf("flac", "wav", "wv", "ape", "alac", "aiff")

    private val statusState = MutableStateFlow(SlskStatus())
    val status: StateFlow<SlskStatus> = statusState

    private val dispatcher = Executors.newCachedThreadPool { task -> Thread(null, task, "slsk", THREAD_STACK).apply { isDaemon = true } }.asCoroutineDispatcher()
    private val connections = java.util.concurrent.Semaphore(MAX_CONNECTIONS)
    private val scope = CoroutineScope(dispatcher + SupervisorJob())
    private val loginMutex = Mutex()
    private val random = SecureRandom()

    private val searches = ConcurrentHashMap<Int, SearchState>()
    private val directories = ConcurrentHashMap<String, List<SlskFile>>()
    private val addresses = ConcurrentHashMap<String, CompletableDeferred<InetSocketAddress?>>()
    private val indirect = ConcurrentHashMap<Int, CompletableDeferred<Conn>>()
    private val peers = ConcurrentHashMap<String, Conn>()
    private val folders = ConcurrentHashMap<Int, CompletableDeferred<List<SlskFile>>>()
    private val wanted = ConcurrentHashMap<String, Pending>()
    private val transfers = ConcurrentHashMap<Int, Pending>()

    @Volatile
    private var server: Conn? = null

    @Volatile
    private var listener: ServerSocket? = null

    @Volatile
    private var myName = ""

    @Volatile
    private var lastUse = 0L

    @Volatile
    private var login: CompletableDeferred<Unit>? = null

    private var keeper: Job? = null

    suspend fun connect() {
        loginMutex.withLock {
            touch()
            if (server != null && statusState.value.connected) {
                return
            }
            val (user, password) = AppSettings.soulseekCredentials()
            statusState.value = SlskStatus(connecting = true, username = user)
            try {
                withContext(dispatcher) { openServer(user, password) }
                statusState.value = SlskStatus(connected = true, username = user)
            } catch (e: Exception) {
                closeAll(tr("нет соединения с Soulseek"))
                val message = e.message ?: tr("не удалось войти в Soulseek")
                statusState.value = SlskStatus(username = user, error = message)
                throw IllegalStateException(message, e)
            }
        }
    }

    fun disconnect() {
        scope.launch { closeAll(tr("Soulseek отключён")) }
        statusState.value = SlskStatus(username = AppSettings.soulseekCredentials().first)
    }

    suspend fun search(query: String): Int = withContext(dispatcher) {
        connect()
        val token = nextToken()
        searches[token] = SearchState(query.trim())
        sendServer(26) {
            u32(token)
            str(query.trim())
        }
        token
    }

    fun results(token: Int): SoulseekSearchResponse {
        touch()
        val state = searches[token] ?: throw IllegalStateException(tr("поиск устарел"))
        val candidates = ArrayList<SoulseekCandidate>()
        for (response in state.responses) {
            val byDir = response.files.groupBy { it.filename.substringBeforeLast('\\', "") }
            for ((directory, files) in byDir) {
                val audio = files.filter { it.extension in AUDIO_EXTENSIONS }
                if (audio.isEmpty()) {
                    continue
                }
                directories["${response.username}|$directory"] = files
                val format = audio.groupingBy { it.extension }.eachCount().maxByOrNull { it.value }?.key.orEmpty()
                val bitrates = audio.mapNotNull { it.bitrate }.filter { it > 0 }
                val sample = audio.firstOrNull { it.sampleRate != null }
                val parts = directory.split('\\').filter { it.isNotEmpty() }
                val candidate = SoulseekCandidate(
                    username = response.username,
                    directory = directory,
                    name = parts.lastOrNull() ?: directory,
                    parent = if (parts.size > 1) parts[parts.size - 2] else "",
                    track_count = audio.size,
                    size = audio.sumOf { it.size },
                    duration = audio.sumOf { (it.duration ?: 0).toDouble() },
                    format = format,
                    bitrate = if (bitrates.isEmpty()) null else bitrates.average().toInt(),
                    bit_depth = sample?.bitDepth,
                    sample_rate = sample?.sampleRate,
                    free_slot = response.freeSlot,
                    upload_speed = response.speed.toDouble(),
                    queue_length = response.queue,
                    tracks = audio.sortedBy { it.filename }.map { it.baseName }.take(40),
                )
                candidates.add(candidate.copy(score = score(candidate)))
            }
        }
        candidates.sortByDescending { it.score }
        return SoulseekSearchResponse(
            id = token.toString(),
            complete = System.currentTimeMillis() - state.started > SEARCH_WINDOW_MS,
            response_count = state.responses.size,
            results = candidates.take(80),
        )
    }

    fun cachedFiles(username: String, directory: String): List<SlskFile> {
        return directories["$username|$directory"].orEmpty()
    }

    suspend fun folderFiles(username: String, directory: String): List<SlskFile>? = withContext(dispatcher) {
        connect()
        val token = nextToken()
        val deferred = CompletableDeferred<List<SlskFile>>()
        folders[token] = deferred
        try {
            val conn = peer(username)
            conn.send(packet {
                u32(36)
                u32(token)
                str(directory)
            })
            withTimeoutOrNull(25_000) { deferred.await() }?.filter { it.filename.substringBeforeLast('\\', "") == directory }?.ifEmpty { null }
        } catch (e: Exception) {
            Log.i(TAG, "folder listing from $username failed: ${e.message}")
            null
        } finally {
            folders.remove(token)
        }
    }

    suspend fun download(username: String, filename: String, target: File, onProgress: (Long, Int?) -> Unit) = withContext(dispatcher) {
        connect()
        val key = "$username|$filename"
        val pending = Pending(username, filename, target)
        wanted[key] = pending
        try {
            target.parentFile?.mkdirs()
            var conn: Conn? = null
            var lastPlaceRequest = 0L
            while (!pending.done.isCompleted) {
                touch()
                val now = System.currentTimeMillis()
                if (!pending.started && (conn == null || conn.closed || pending.requeue)) {
                    pending.requeue = false
                    conn = peer(username)
                    conn.send(packet {
                        u32(43)
                        str(filename)
                    })
                    lastPlaceRequest = now
                }
                if (!pending.started && now - lastPlaceRequest > 60_000) {
                    lastPlaceRequest = now
                    runCatching {
                        conn?.send(packet {
                            u32(51)
                            str(filename)
                        })
                    }
                }
                onProgress(pending.received, pending.place)
                val limit = if (pending.started) STALL_TIMEOUT_MS else QUEUE_TIMEOUT_MS
                if (now - pending.activity > limit) {
                    throw IllegalStateException(if (pending.started) tr("загрузка зависла") else trf("{} так и не начал отдачу", username))
                }
                withTimeoutOrNull(1000) { pending.done.await() }
            }
            pending.done.await()
            onProgress(pending.received, null)
        } finally {
            wanted.remove(key, pending)
        }
    }

    private fun score(candidate: SoulseekCandidate): Double {
        var score = 0.0
        if (candidate.format in LOSSLESS) {
            score += 1000
        } else if (candidate.format == "mp3" && (candidate.bitrate ?: 0) >= 300) {
            score += 600
        } else if (candidate.format == "mp3") {
            score += 300
        }
        if (candidate.free_slot) {
            score += 400
        }
        score -= candidate.queue_length.coerceAtMost(50) * 5
        score += (candidate.upload_speed / 1024 / 1024).coerceAtMost(10.0) * 30
        score += candidate.track_count.coerceAtMost(30) * 3
        return score
    }

    private fun touch() {
        lastUse = System.currentTimeMillis()
    }

    private fun nextToken(): Int {
        return random.nextInt(Int.MAX_VALUE - 1) + 1
    }

    private suspend fun openServer(user: String, password: String) {
        val port = startListener()
        val socket = Socket()
        socket.connect(InetSocketAddress(HOST, PORT), 15_000)
        socket.keepAlive = true
        val conn = Conn(socket)
        val done = CompletableDeferred<Unit>()
        login = done
        server = conn
        myName = user
        scope.launch { serverLoop(conn) }
        conn.send(packet {
            u32(1)
            str(user)
            str(password)
            u32(CLIENT_VERSION)
            str(md5(user + password))
            u32(CLIENT_MINOR)
        })
        withTimeout(20_000) { done.await() }
        sendServer(2) { u32(port) }
        sendServer(35) {
            u32(0)
            u32(0)
        }
        sendServer(71) { bool(true) }
        sendServer(28) { u32(2) }
        keeper?.cancel()
        keeper = scope.launch { keepAlive(conn) }
        Log.i(TAG, "logged in as $user, listening on $port")
    }

    private suspend fun keepAlive(conn: Conn) {
        var lastPing = System.currentTimeMillis()
        while (isActiveConn(conn)) {
            delay(30_000)
            val now = System.currentTimeMillis()
            val busy = wanted.isNotEmpty() || PhoneDownloads.hasActiveSoulseek
            if (!busy && now - lastUse > IDLE_DISCONNECT_MS) {
                Log.i(TAG, "idle, disconnecting")
                disconnect()
                return
            }
            if (now - lastPing > PING_INTERVAL_MS) {
                lastPing = now
                runCatching { sendServer(32) { } }
            }
        }
    }

    private fun isActiveConn(conn: Conn): Boolean {
        return server === conn && !conn.closed && scope.isActive
    }

    private fun startListener(): Int {
        val existing = listener
        if (existing != null && !existing.isClosed) {
            return existing.localPort
        }
        var socket: ServerSocket? = null
        for (attempt in 0 until 10) {
            socket = runCatching { ServerSocket(2234 + random.nextInt(2000)) }.getOrNull()
            if (socket != null) {
                break
            }
        }
        val bound = socket ?: ServerSocket(0)
        listener = bound
        scope.launch {
            while (!bound.isClosed) {
                val client = runCatching { bound.accept() }.getOrNull() ?: break
                if (connections.tryAcquire()) {
                    scope.launch {
                        try {
                            incoming(client)
                        } finally {
                            connections.release()
                        }
                    }
                } else {
                    runCatching { client.close() }
                }
            }
        }
        return bound.localPort
    }

    private fun incoming(socket: Socket) {
        val conn = Conn(socket)
        try {
            socket.soTimeout = 30_000
            val reader = Reader(conn.readFrame())
            when (reader.u8()) {
                0 -> {
                    val token = reader.u32()
                    val waiting = indirect.remove(token)
                    if (waiting != null) {
                        waiting.complete(conn)
                    } else {
                        conn.close()
                    }
                }
                1 -> {
                    val name = reader.str()
                    val type = reader.str()
                    serve(conn, name, type)
                }
                else -> conn.close()
            }
        } catch (e: Exception) {
            conn.close()
        }
    }

    private fun serverLoop(conn: Conn) {
        try {
            while (true) {
                handleServer(Reader(conn.readFrame()))
            }
        } catch (e: Exception) {
            if (server === conn) {
                Log.i(TAG, "server connection closed: ${e.message}")
                login?.completeExceptionally(IOException(tr("сервер Soulseek закрыл соединение")))
                closeAll(tr("соединение с Soulseek потеряно"))
                statusState.value = statusState.value.copy(connected = false, connecting = false, error = tr("соединение с Soulseek потеряно"))
            }
        }
    }

    private fun handleServer(reader: Reader) {
        when (reader.u32()) {
            1 -> {
                if (reader.bool()) {
                    login?.complete(Unit)
                } else {
                    val reason = runCatching { reader.str() }.getOrDefault("")
                    login?.completeExceptionally(IllegalStateException(loginError(reason)))
                }
            }
            3 -> {
                val name = reader.str()
                val ip = reader.ip()
                val port = reader.u32()
                val address = if (port == 0 || ip == "0.0.0.0") null else InetSocketAddress(ip, port)
                addresses.remove(name)?.complete(address)
            }
            18 -> {
                val name = reader.str()
                val type = reader.str()
                val ip = reader.ip()
                val port = reader.u32()
                val token = reader.u32()
                if (connections.tryAcquire()) {
                    scope.launch {
                        try {
                            pierce(name, type, ip, port, token)
                        } finally {
                            connections.release()
                        }
                    }
                }
            }
            41 -> {
                closeAll(tr("ник вошёл с другого устройства"))
                statusState.value = SlskStatus(username = myName, error = tr("Этот ник вошёл в Soulseek с другого устройства"))
            }
            else -> Unit
        }
    }

    private fun loginError(reason: String): String {
        return when (reason) {
            "INVALIDPASS" -> tr("неверный пароль для этого ника")
            "INVALIDUSERNAME" -> tr("недопустимый ник")
            "SVRFULL" -> tr("сервер Soulseek переполнен")
            "SVRPRIVATE" -> tr("сервер Soulseek принимает только привилегированных")
            else -> trf("Soulseek отказал во входе: {}", reason)
        }
    }

    private fun pierce(name: String, type: String, ip: String, port: Int, token: Int) {
        try {
            val socket = Socket()
            socket.connect(InetSocketAddress(ip, port), 10_000)
            val conn = Conn(socket)
            conn.send(ByteArrayOutputStream().also { out ->
                out.write(0)
                out.write(Packet().u32(token).bytes())
            }.toByteArray())
            serve(conn, name, type)
        } catch (e: Exception) {
            runCatching {
                sendServer(1001) {
                    u32(token)
                    str(name)
                }
            }
        }
    }

    private fun serve(conn: Conn, name: String, type: String) {
        when (type) {
            "P" -> peerLoop(conn, name, PEER_IDLE_MS)
            "F" -> fileLoop(conn)
            else -> conn.close()
        }
    }

    private suspend fun peer(name: String): Conn {
        val existing = peers[name]
        if (existing != null && !existing.closed) {
            return existing
        }
        val address = peerAddress(name)
        val direct = withContext(dispatcher) {
            runCatching {
                val socket = Socket()
                socket.connect(address, 8_000)
                val conn = Conn(socket)
                conn.send(ByteArrayOutputStream().also { out ->
                    out.write(1)
                    out.write(Packet().str(myName).str("P").u32(nextToken()).bytes())
                }.toByteArray())
                conn
            }.getOrNull()
        }
        val conn = direct ?: indirectConnect(name)
        peers[name] = conn
        scope.launch { peerLoop(conn, name, PEER_IDLE_MS * 3) }
        return conn
    }

    private suspend fun peerAddress(name: String): InetSocketAddress {
        val deferred = addresses.getOrPut(name) { CompletableDeferred() }
        sendServer(3) { str(name) }
        val address = withTimeoutOrNull(15_000) { deferred.await() }
        addresses.remove(name, deferred)
        return address ?: throw IllegalStateException(trf("{} сейчас не в сети", name))
    }

    private suspend fun indirectConnect(name: String): Conn {
        val token = nextToken()
        val deferred = CompletableDeferred<Conn>()
        indirect[token] = deferred
        sendServer(18) {
            u32(token)
            str(name)
            str("P")
        }
        val conn = withTimeoutOrNull(20_000) { deferred.await() }
        indirect.remove(token)
        return conn ?: throw IllegalStateException(trf("не удалось подключиться к {}", name))
    }

    private fun peerLoop(conn: Conn, name: String, idleTimeout: Int) {
        try {
            conn.socket.soTimeout = idleTimeout
            while (true) {
                handlePeer(conn, name, Reader(conn.readFrame()))
            }
        } catch (e: SocketTimeoutException) {
            Unit
        } catch (e: java.io.EOFException) {
            Unit
        } catch (e: Exception) {
            Log.d(TAG, "peer $name closed: ${e.message}")
        } finally {
            conn.close()
            peers.remove(name, conn)
        }
    }

    private fun handlePeer(conn: Conn, name: String, reader: Reader) {
        when (reader.u32()) {
            9 -> runCatching { searchResponse(Reader(reader.inflateRest())) }
                .onFailure { Log.d(TAG, "bad search response from $name: ${it.message}") }
            37 -> runCatching { folderResponse(Reader(reader.inflateRest())) }
                .onFailure { Log.d(TAG, "bad folder response from $name: ${it.message}") }
            40 -> transferRequest(conn, name, reader)
            44 -> {
                val filename = reader.str()
                val place = reader.u32()
                wanted["$name|$filename"]?.place = place
            }
            46 -> {
                val filename = reader.str()
                wanted["$name|$filename"]?.fail(trf("{} не смог отдать файл", name))
            }
            50 -> {
                val filename = reader.str()
                val reason = runCatching { reader.str() }.getOrDefault("")
                wanted["$name|$filename"]?.fail(trf("{} отказал: {}", name, reason.ifBlank { tr("без причины") }))
            }
            15 -> conn.send(packet {
                u32(16)
                str("")
                bool(false)
                u32(0)
                u32(0)
                bool(false)
            })
            else -> Unit
        }
    }

    private fun searchResponse(reader: Reader) {
        val name = reader.str()
        val token = reader.u32()
        val state = searches[token] ?: return
        if (state.responses.size >= MAX_RESPONSES) {
            return
        }
        val files = readFiles(reader, null)
        val freeSlot = reader.bool()
        val speed = reader.u32()
        val queue = reader.u32()
        state.responses.add(SearchResponse(name, freeSlot, speed, queue, files))
    }

    private fun folderResponse(reader: Reader) {
        val token = reader.u32()
        reader.str()
        val count = reader.u32()
        val files = ArrayList<SlskFile>()
        for (index in 0 until count) {
            val directory = reader.str()
            files.addAll(readFiles(reader, directory))
        }
        folders[token]?.complete(files)
    }

    private fun readFiles(reader: Reader, directory: String?): List<SlskFile> {
        val count = reader.u32()
        val files = ArrayList<SlskFile>(count.coerceIn(0, 5000))
        for (index in 0 until count) {
            reader.u8()
            val rawName = reader.str()
            val size = reader.u64()
            reader.str()
            val attributes = reader.u32()
            var bitrate: Int? = null
            var duration: Int? = null
            var sampleRate: Int? = null
            var bitDepth: Int? = null
            for (attribute in 0 until attributes) {
                val place = reader.u32()
                val number = reader.u32()
                when (place) {
                    0 -> bitrate = number
                    1 -> duration = number
                    4 -> sampleRate = number
                    5 -> bitDepth = number
                }
            }
            val filename = if (directory == null || rawName.contains('\\')) rawName else "$directory\\$rawName"
            files.add(SlskFile(filename, size, bitrate, duration, sampleRate, bitDepth))
        }
        return files
    }

    private fun transferRequest(conn: Conn, name: String, reader: Reader) {
        val direction = reader.u32()
        val token = reader.u32()
        val filename = reader.str()
        if (direction != 1) {
            conn.send(packet {
                u32(41)
                u32(token)
                bool(false)
                str("Cancelled")
            })
            return
        }
        val size = reader.u64()
        val pending = wanted["$name|$filename"]
        if (pending == null || pending.done.isCompleted) {
            conn.send(packet {
                u32(41)
                u32(token)
                bool(false)
                str("Cancelled")
            })
            return
        }
        pending.size = size
        pending.activity = System.currentTimeMillis()
        transfers[token] = pending
        conn.send(packet {
            u32(41)
            u32(token)
            bool(true)
        })
    }

    private fun fileLoop(conn: Conn) {
        var pending: Pending? = null
        try {
            conn.socket.soTimeout = 60_000
            val token = conn.readU32()
            pending = transfers.remove(token)
            if (pending == null) {
                conn.close()
                return
            }
            val target = pending.target
            val offset = if (target.exists() && target.length() < pending.size) target.length() else 0L
            conn.sendRaw(Packet().u64(offset).bytes())
            pending.started = true
            pending.received = offset
            pending.activity = System.currentTimeMillis()
            FileOutputStream(target, offset > 0).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (pending.received < pending.size) {
                    val wantBytes = minOf(buffer.size.toLong(), pending.size - pending.received).toInt()
                    val read = conn.input.read(buffer, 0, wantBytes)
                    if (read < 0) {
                        break
                    }
                    output.write(buffer, 0, read)
                    pending.received += read
                    pending.activity = System.currentTimeMillis()
                }
            }
            if (pending.received >= pending.size) {
                pending.done.complete(Unit)
            } else {
                pending.started = false
                pending.retry()
            }
        } catch (e: Exception) {
            Log.i(TAG, "file transfer failed: ${e.message}")
            pending?.started = false
            pending?.retry()
        } finally {
            conn.close()
        }
    }

    private fun sendServer(code: Int, build: Packet.() -> Unit) {
        val conn = server ?: throw IllegalStateException(tr("Soulseek не подключён"))
        conn.send(packet {
            u32(code)
            build()
        })
    }

    private fun closeAll(reason: String) {
        val conn = server
        server = null
        conn?.close()
        keeper?.cancel()
        keeper = null
        runCatching { listener?.close() }
        listener = null
        for (peer in peers.values) {
            peer.close()
        }
        peers.clear()
        for (pending in wanted.values) {
            pending.fail(reason)
        }
        for (waiting in indirect.values) {
            waiting.cancel()
        }
        indirect.clear()
    }

    private fun md5(text: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun packet(build: Packet.() -> Unit): ByteArray {
        return Packet().apply(build).bytes()
    }

    private class SearchState(val query: String) {
        val started = System.currentTimeMillis()
        val responses = CopyOnWriteArrayList<SearchResponse>()
    }

    private class SearchResponse(val username: String, val freeSlot: Boolean, val speed: Int, val queue: Int, val files: List<SlskFile>)

    private class Pending(val username: String, val filename: String, val target: File) {
        val done = CompletableDeferred<Unit>()

        @Volatile
        var size = -1L

        @Volatile
        var received = 0L

        @Volatile
        var place: Int? = null

        @Volatile
        var started = false

        @Volatile
        var activity = System.currentTimeMillis()

        fun fail(reason: String) {
            done.completeExceptionally(IllegalStateException(reason))
        }

        @Volatile
        var requeue = false

        private var failures = 0

        fun retry() {
            failures += 1
            if (failures >= 3) {
                fail(trf("{} обрывает отдачу", username))
                return
            }
            activity = System.currentTimeMillis()
            requeue = true
        }
    }

    private class Packet {
        private val out = ByteArrayOutputStream()

        fun u8(number: Int): Packet {
            out.write(number and 0xff)
            return this
        }

        fun u32(number: Int): Packet {
            out.write(number and 0xff)
            out.write((number shr 8) and 0xff)
            out.write((number shr 16) and 0xff)
            out.write((number shr 24) and 0xff)
            return this
        }

        fun u64(number: Long): Packet {
            u32((number and 0xffffffffL).toInt())
            u32((number ushr 32).toInt())
            return this
        }

        fun bool(flag: Boolean): Packet {
            return u8(if (flag) 1 else 0)
        }

        fun str(text: String): Packet {
            val bytes = text.toByteArray(Charsets.UTF_8)
            u32(bytes.size)
            out.write(bytes)
            return this
        }

        fun bytes(): ByteArray {
            return out.toByteArray()
        }
    }

    private class Reader(data: ByteArray) {
        private val buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)

        fun u8(): Int {
            return buffer.get().toInt() and 0xff
        }

        fun bool(): Boolean {
            return u8() != 0
        }

        fun u32(): Int {
            return buffer.getInt()
        }

        fun u64(): Long {
            return buffer.getLong()
        }

        fun str(): String {
            val length = buffer.getInt()
            if (length < 0 || length > buffer.remaining()) {
                throw IOException("bad string length $length")
            }
            val bytes = ByteArray(length)
            buffer.get(bytes)
            return String(bytes, Charsets.UTF_8)
        }

        fun ip(): String {
            val bytes = ByteArray(4)
            buffer.get(bytes)
            return "${bytes[3].toInt() and 0xff}.${bytes[2].toInt() and 0xff}.${bytes[1].toInt() and 0xff}.${bytes[0].toInt() and 0xff}"
        }

        fun inflateRest(): ByteArray {
            val rest = ByteArray(buffer.remaining())
            buffer.get(rest)
            return InflaterInputStream(ByteArrayInputStream(rest)).use { it.readBytes() }
        }
    }

    private class Conn(val socket: Socket) {
        val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))
        private val output = BufferedOutputStream(socket.getOutputStream())

        @Volatile
        var closed = false
            private set

        fun readU32(): Int {
            val bytes = ByteArray(4)
            input.readFully(bytes)
            return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt()
        }

        fun readFrame(): ByteArray {
            val length = readU32()
            if (length < 0 || length > MAX_FRAME) {
                throw IOException("bad frame length $length")
            }
            val frame = ByteArray(length)
            input.readFully(frame)
            return frame
        }

        @Synchronized
        fun send(body: ByteArray) {
            try {
                output.write(Packet().u32(body.size).bytes())
                output.write(body)
                output.flush()
            } catch (e: IOException) {
                close()
                throw e
            }
        }

        @Synchronized
        fun sendRaw(bytes: ByteArray) {
            output.write(bytes)
            output.flush()
        }

        fun close() {
            closed = true
            runCatching { socket.close() }
        }
    }
}
