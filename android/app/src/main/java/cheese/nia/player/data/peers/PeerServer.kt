package cheese.nia.player.data.peers

import android.content.Context
import cheese.nia.player.data.AppSettings
import cheese.nia.player.data.db.LocalDb
import cheese.nia.player.data.scan.LocalScanner
import cheese.nia.player.App
import java.io.BufferedInputStream
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * Лёгкий HTTP-сервер для раздачи библиотеки другим пирам по локальной сети.
 *
 * Контракт совместим с десктоп-нодой (nia-server/src/sync.rs и pairing.rs): спаривание
 * (/api/pair/...), манифест, файлы с Range, обложки, приём и удаление треков. Всё, кроме
 * спаривания, доступно только спаренным устройствам и только в пределах выданных им прав.
 *
 * Работает на ServerSocket без внешних зависимостей.
 */
class PeerServer(private val context: Context) {

    private val running = AtomicBoolean(false)
    private val executor = Executors.newCachedThreadPool()
    private val db = LocalDb(context)
    private var serverSocketRef: ServerSocket? = null

    @Volatile
    var port: Int = 0
        private set

    val isRunning: Boolean
        get() = running.get()

    /**
     * Запускает сервер на свободном порту (начиная с 8765, до 20 попыток).
     * Возвращает true, если сервер запущен.
     */
    fun start(): Boolean {
        if (running.get()) {
            return true
        }

        val preferred = AppSettings.peerServerPort
        var socket: ServerSocket? = null
        var actualPort = 0

        for (offset in 0 until 20) {
            val candidate = preferred + offset
            try {
                val bound = ServerSocket()
                bound.reuseAddress = true
                bound.bind(InetSocketAddress("0.0.0.0", candidate))
                socket = bound
                actualPort = bound.localPort
                break
            } catch (_: Exception) {
                socket?.close()
                socket = null
            }
        }

        if (socket == null) {
            return false
        }

        serverSocketRef = socket
        port = actualPort
        AppSettings.peerServerPort = actualPort
        running.set(true)

        executor.execute { acceptLoop(socket) }
        return true
    }

    fun stop() {
        running.set(false)
        try {
            serverSocketRef?.close()
        } catch (_: Exception) {
        }
        serverSocketRef = null
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get()) {
            try {
                val client = socket.accept()
                executor.execute { handleClient(client) }
            } catch (_: Exception) {
                break
            }
        }
    }

    private class HttpRequest(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val input: BufferedInputStream,
        val remote: InetAddress,
    ) {
        val contentLength: Long get() = headers["content-length"]?.toLongOrNull() ?: 0L

        fun readBody(limit: Long): ByteArray {
            val length = contentLength
            require(length in 0..limit) { "body too large" }
            val body = ByteArray(length.toInt())
            var offset = 0
            while (offset < body.size) {
                val read = input.read(body, offset, body.size - offset)
                if (read <= 0) {
                    break
                }
                offset += read
            }
            return body
        }
    }

    private fun parseQuery(raw: String): Map<String, String> {
        if (raw.isEmpty()) {
            return emptyMap()
        }
        val result = HashMap<String, String>()
        for (pair in raw.split('&')) {
            val key = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
            val text = if (pair.contains('=')) URLDecoder.decode(pair.substringAfter('='), "UTF-8") else ""
            result[key] = text
        }
        return result
    }

    private fun handleClient(client: Socket) {
        try {
            client.use { sock ->
                val input = BufferedInputStream(sock.inputStream, 65536)
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) {
                    return
                }
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) {
                        break
                    }
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                    }
                }
                val request = HttpRequest(
                    method = parts[0],
                    path = parts[1].substringBefore("?"),
                    query = parseQuery(parts[1].substringAfter("?", "")),
                    headers = headers,
                    input = input,
                    remote = sock.inetAddress,
                )
                route(sock, request)
            }
        } catch (_: Exception) {
        }
    }

    private fun requiredPermission(request: HttpRequest): String? {
        val path = request.path
        val get = request.method == "GET" || request.method == "HEAD"
        val post = request.method == "POST"
        return when {
            get && path == "/api/sync/manifest" -> "listen"
            get && path.startsWith("/api/sync/album/") && path.endsWith("/cover") -> "listen"
            get && path.startsWith("/api/sync/track/") && path.endsWith("/file") -> if (request.query["download"] == "1") "download" else "listen"
            post && path == "/api/pair/remove" -> ""
            (get || post) && path == "/api/pair/permissions" -> ""
            post && path.startsWith("/api/peer/upload") -> "upload"
            post && path.startsWith("/api/sync/delete/track/") -> "delete"
            else -> null
        }
    }

    private fun route(sock: Socket, request: HttpRequest) {
        val out = sock.getOutputStream()
        val path = request.path
        when {
            path == "/api/health" -> return handleHealth(sock)
            path == "/api/pair/info" && request.method == "GET" -> {
                val body = JSONObject().put("id", AppSettings.deviceId).put("name", Pairing.ownName()).put("protocol", 1)
                return sendJson(out, 200, body.toString())
            }
            path == "/api/pair/request" && request.method == "POST" -> {
                val result = runCatching {
                    val host = request.remote.hostAddress?.substringBefore('%').orEmpty()
                    Pairing.handleRequest(JSONObject(String(request.readBody(64 * 1024), Charsets.UTF_8)), if (host.contains(':')) "[$host]" else host)
                }
                return result.fold(
                    { sendJson(out, 200, it.toString()) },
                    { sendJson(out, 400, JSONObject().put("detail", it.message ?: "bad request").toString()) },
                )
            }
            path.startsWith("/api/pair/request/") && request.method == "GET" -> {
                return sendJson(out, 200, Pairing.requestStatus(path.removePrefix("/api/pair/request/")).toString())
            }
        }
        val local = request.remote.isLoopbackAddress
        var caller: Pairing.Device? = null
        if (!local) {
            val token = request.headers[Pairing.AUTH_HEADER.lowercase()] ?: request.query["pa"]
            val device = token?.let { Pairing.verify(it) }
            if (device == null) {
                return sendJson(out, 401, JSONObject().put("detail", "pairing required").toString())
            }
            val permission = requiredPermission(request)
                ?: return sendJson(out, 403, JSONObject().put("detail", "not available to paired devices").toString())
            if (permission.isNotEmpty() && !device.grants(permission)) {
                return sendJson(out, 403, JSONObject().put("detail", "permission $permission is not granted").toString())
            }
            caller = device
        }
        when {
            path == "/api/sync/manifest" -> sendJson(out, 200, buildManifest(caller))
            path.startsWith("/api/sync/track/") && path.endsWith("/file") -> {
                val id = path.removePrefix("/api/sync/track/").removeSuffix("/file").toLongOrNull()
                if (id != null) {
                    handleTrackFile(sock, id, request.headers["range"], request.method == "HEAD")
                } else {
                    sendSimple(out, 404, "Not Found")
                }
            }
            path.startsWith("/api/sync/album/") && path.endsWith("/cover") -> {
                val id = path.removePrefix("/api/sync/album/").removeSuffix("/cover").toLongOrNull()
                if (id != null) {
                    handleAlbumCover(sock, id)
                } else {
                    sendSimple(out, 404, "Not Found")
                }
            }
            path == "/api/pair/permissions" && request.method == "GET" -> {
                val device = caller?.let { Pairing.device(it.id) }
                if (device == null) {
                    sendJson(out, 400, JSONObject().put("detail", "only a paired device can read shared permissions").toString())
                } else {
                    sendJson(out, 200, JSONObject().put("permissions", JSONArray(device.permissions)).put("proposed", device.proposed?.let { JSONArray(it) }).toString())
                }
            }
            path == "/api/pair/permissions" && request.method == "POST" -> {
                val device = caller
                if (device == null) {
                    sendJson(out, 400, JSONObject().put("detail", "only a paired device can change shared permissions").toString())
                } else {
                    val body = runCatching { JSONObject(String(request.readBody(16 * 1024), Charsets.UTF_8)) }.getOrDefault(JSONObject())
                    val list = body.optJSONArray("permissions")
                    val permissions = if (list == null) emptyList() else (0 until list.length()).map { list.optString(it) }
                    val applied = Pairing.applyRemote(device.id, permissions)
                    sendJson(out, 200, JSONObject().put("state", if (applied) "applied" else "pending").toString())
                }
            }
            path == "/api/pair/remove" && request.method == "POST" -> {
                caller?.let { Pairing.forget(it.id) }
                PeerCatalog.dropPeer(caller?.id.orEmpty())
                sendJson(out, 200, JSONObject().put("removed", true).toString())
            }
            path == "/api/peer/upload" && request.method == "POST" -> handleUpload(out, request)
            path == "/api/peer/upload-cover" && request.method == "POST" -> handleUploadCover(out, request)
            path.startsWith("/api/sync/delete/track/") && request.method == "POST" -> {
                val id = path.removePrefix("/api/sync/delete/track/").toLongOrNull()
                if (id == null || db.trackPath(id) == null) {
                    sendJson(out, 404, JSONObject().put("detail", "track not found").toString())
                } else {
                    db.deleteTrack(id)
                    db.rebuildLibrary()
                    App.libraryTick.value++
                    sendJson(out, 200, JSONObject().put("deleted", true).toString())
                }
            }
            else -> sendSimple(out, 404, "Not Found")
        }
    }

    private fun uploadFolder(directory: String, artist: String, album: String): File {
        val root = File(context.filesDir, "library/peers")
        val parts = directory.split('/', '\\').map { it.trim() }.filter { it.isNotEmpty() && it != "." && it != ".." }
        val relative = if (parts.isNotEmpty()) parts.joinToString("/") { LocalDb.safe(it) } else "${LocalDb.safe(artist.ifBlank { "Unknown Artist" })}/${LocalDb.safe(album.ifBlank { "Unknown Album" })}"
        return File(root, relative)
    }

    private fun handleUpload(out: OutputStream, request: HttpRequest) {
        val query = request.query
        val filename = File(query["filename"].orEmpty().ifBlank { "track.flac" }).name
        val extension = filename.substringAfterLast('.', "").lowercase()
        if (extension !in setOf("mp3", "flac", "ogg", "opus", "m4a", "aac", "wav", "wv", "ape", "aiff")) {
            return sendJson(out, 400, JSONObject().put("detail", "unsupported format").toString())
        }
        val length = request.contentLength
        if (length <= 0 || length > 1024L * 1024 * 1024) {
            return sendJson(out, 400, JSONObject().put("detail", "invalid size").toString())
        }
        val folder = uploadFolder(query["directory"].orEmpty(), query["album_artist"].orEmpty().ifBlank { query["artist"].orEmpty() }, query["album"].orEmpty())
        folder.mkdirs()
        var target = File(folder, LocalDb.safe(filename.substringBeforeLast('.')).take(120) + ".$extension")
        var counter = 2
        while (target.exists()) {
            target = File(folder, LocalDb.safe(filename.substringBeforeLast('.')).take(120) + " ($counter).$extension")
            counter++
        }
        val partial = File(folder, target.name + ".part")
        try {
            partial.outputStream().use { output ->
                val buffer = ByteArray(65536)
                var remaining = length
                while (remaining > 0) {
                    val read = request.input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (read <= 0) {
                        break
                    }
                    output.write(buffer, 0, read)
                    remaining -= read
                }
                check(remaining == 0L) { "upload interrupted" }
            }
            if (!partial.renameTo(target)) {
                partial.copyTo(target, overwrite = true)
                partial.delete()
            }
        } catch (e: Exception) {
            partial.delete()
            return sendJson(out, 400, JSONObject().put("detail", e.message ?: "upload failed").toString())
        }
        val id = db.addPeerTrack(
            LocalDb.PeerTrackRecord(
                title = query["title"].orEmpty().ifBlank { filename.substringBeforeLast('.') },
                artist = query["artist"].orEmpty(),
                album = query["album"].orEmpty(),
                albumArtist = query["album_artist"]?.takeIf { it.isNotBlank() },
                year = query["year"]?.toIntOrNull(),
                trackNo = query["track_no"]?.toIntOrNull(),
                discNo = query["disc_no"]?.toIntOrNull(),
                duration = query["duration"]?.toDoubleOrNull() ?: 0.0,
                format = extension,
                bitrate = null,
                sampleRate = null,
                bitDepth = null,
                path = target.absolutePath,
                size = target.length(),
            ),
        )
        db.rebuildLibrary()
        PeerSync.changed.intValue++
        App.libraryTick.value++
        sendJson(out, 200, JSONObject().put("id", id).put("saved", true).toString())
    }

    private fun handleUploadCover(out: OutputStream, request: HttpRequest) {
        val bytes = try {
            request.readBody(24L * 1024 * 1024)
        } catch (e: Exception) {
            return sendJson(out, 400, JSONObject().put("detail", e.message ?: "invalid cover").toString())
        }
        if (bytes.isEmpty()) {
            return sendJson(out, 400, JSONObject().put("detail", "invalid cover").toString())
        }
        val folder = uploadFolder(request.query["directory"].orEmpty(), "", "")
        folder.mkdirs()
        val extension = request.query["filename"].orEmpty().substringAfterLast('.', "jpg").lowercase().takeIf { it in setOf("jpg", "jpeg", "png", "webp") } ?: "jpg"
        val cover = File(folder, "cover.$extension")
        if (!cover.exists()) {
            cover.writeBytes(bytes)
            db.rebuildLibrary()
            App.libraryTick.value++
        }
        sendJson(out, 200, JSONObject().put("saved", true).toString())
    }

    private fun readLine(input: BufferedInputStream): String? {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val next = input.read()
            if (next < 0) {
                return if (bytes.size() == 0) null else bytes.toString("ISO-8859-1")
            }
            if (next == '\n'.code) {
                return bytes.toString("ISO-8859-1").trimEnd('\r')
            }
            if (bytes.size() > 16384) {
                return null
            }
            bytes.write(next)
        }
    }

    private fun handleHealth(sock: Socket) {
        val body = JSONObject().apply {
            put("ok", true)
            put("status", "ok")
            put("pairing", 1)
        }.toString()
        sendJson(sock.getOutputStream(), 200, body)
    }

    private fun buildManifest(caller: Pairing.Device?): String {
        val musicDir = LocalScanner.defaultMusicDir.absolutePath

        val artistsArray = JSONArray()
        db.rawQuery("SELECT id, name FROM artists ORDER BY name COLLATE NOCASE").use { c ->
            while (c.moveToNext()) {
                artistsArray.put(
                    JSONObject().apply {
                        put("id", c.getLong(0))
                        put("name", c.getString(1) ?: "")
                    }
                )
            }
        }

        val albumsArray = JSONArray()
        db.rawQuery(
            "SELECT id, title, artist_credit, year, cover_path IS NOT NULL, substr(key, 1, 10), is_primary, edition_count, group_key FROM albums"
        ).use { c ->
            while (c.moveToNext()) {
                albumsArray.put(
                    JSONObject().apply {
                        put("id", c.getLong(0))
                        put("title", c.getString(1) ?: "")
                        put("artist", c.getString(2) ?: "")
                        if (c.isNull(3)) {
                            put("year", JSONObject.NULL)
                        } else {
                            put("year", c.getInt(3))
                        }
                        put("has_cover", if (c.getInt(4) == 1) 1 else 0)
                        if (c.isNull(5)) {
                            put("cover_v", JSONObject.NULL)
                        } else {
                            put("cover_v", c.getString(5))
                        }
                        put("is_primary", c.getInt(6))
                        put("edition_count", c.getInt(7))
                        put("group_key", c.getString(8) ?: "")
                    }
                )
            }
        }

        val tracksArray = JSONArray()
        db.rawQuery(
            "SELECT t.id, t.title, t.artist, a.title AS album, a.artist_credit AS album_artist, t.track_no, t.disc_no, " +
                "t.duration, t.format, t.bitrate, t.sample_rate, t.bit_depth, t.size, t.mtime, t.added_at, " +
                "t.duplicate_of, a.id AS album_id, a.cover_path IS NOT NULL, substr(a.key, 1, 10), " +
                "t.clip_start, t.path FROM tracks t JOIN albums a ON a.id = t.album_id"
        ).use { c ->
            while (c.moveToNext()) {
                val path = c.getString(20) ?: ""
                val relative = if (path.startsWith(musicDir)) {
                    path.substring(musicDir.length).trimStart('/', '\\')
                } else {
                    null
                }
                tracksArray.put(
                    JSONObject().apply {
                        put("id", c.getLong(0))
                        put("title", c.getString(1) ?: "")
                        put("artist", c.getString(2) ?: "")
                        put("album", c.getString(3) ?: "")
                        put("album_artist", c.getString(4) ?: "")
                        put("track_no", if (c.isNull(5)) JSONObject.NULL else c.getInt(5))
                        put("disc_no", if (c.isNull(6)) JSONObject.NULL else c.getInt(6))
                        put("duration", c.getDouble(7))
                        put("format", c.getString(8) ?: "")
                        put("bitrate", if (c.isNull(9)) 0 else c.getInt(9))
                        put("sample_rate", if (c.isNull(10)) 0 else c.getInt(10))
                        put("bit_depth", if (c.isNull(11)) 0 else c.getInt(11))
                        put("size", c.getLong(12))
                        put("mtime", c.getLong(13))
                        put("added_at", c.getLong(14))
                        put("duplicate_of", if (c.isNull(15)) JSONObject.NULL else c.getLong(15))
                        put("album_id", if (c.isNull(16)) JSONObject.NULL else c.getLong(16))
                        put("has_cover", if (c.getInt(17) == 1) 1 else 0)
                        put("cover_v", if (c.isNull(18)) JSONObject.NULL else c.getString(18))
                        put("cue", false)
                        put("clip", !c.isNull(19))
                        put("rel_path", relative ?: JSONObject.NULL)
                    }
                )
            }
        }

        val statsRow = db.rawQuery(
            "SELECT (SELECT COUNT(DISTINCT artist_id) FROM album_artists), " +
                "(SELECT COUNT(*) FROM albums WHERE is_primary = 1), " +
                "(SELECT COUNT(*) FROM tracks WHERE duplicate_of IS NULL), " +
                "(SELECT COUNT(*) FROM tracks WHERE duplicate_of IS NOT NULL), " +
                "(SELECT COALESCE(SUM(duration), 0) FROM tracks WHERE duplicate_of IS NULL), " +
                "(SELECT COALESCE(SUM(size), 0) FROM tracks)"
        ).use { c ->
            if (c.moveToFirst()) {
                JSONObject().apply {
                    put("artists", c.getInt(0))
                    put("albums", c.getInt(1))
                    put("tracks", c.getInt(2))
                    put("duplicates", c.getInt(3))
                    put("duration", c.getDouble(4))
                    put("size", c.getLong(5))
                }
            } else {
                JSONObject()
            }
        }

        return JSONObject().apply {
            put("schema", 1)
            put("peer_id", AppSettings.deviceId)
            put("name", Pairing.ownName())
            put("permissions", JSONArray(caller?.permissions ?: Pairing.PERMISSIONS))
            put("music_dir", musicDir)
            put("generated_at", System.currentTimeMillis() / 1000.0)
            put("stats", statsRow)
            put("artists", artistsArray)
            put("albums", albumsArray)
            put("tracks", tracksArray)
        }.toString()
    }

    private fun handleTrackFile(sock: Socket, trackId: Long, rangeHeader: String?, headOnly: Boolean) {
        val path = db.rawQuery(
            "SELECT path FROM tracks WHERE id = ?", arrayOf(trackId.toString())
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

        if (path.isNullOrBlank()) {
            sendSimple(sock.getOutputStream(), 404, "Not Found")
            return
        }

        val file = File(path)
        if (!file.exists() || !file.isFile) {
            sendSimple(sock.getOutputStream(), 410, "file is gone, rescan library")
            return
        }

        val fileSize = file.length()
        val contentType = contentTypeForFormat(file.name.substringAfterLast('.', ""))

        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            val rangeSpec = rangeHeader.removePrefix("bytes=").trim()
            val parts = rangeSpec.split("-", limit = 2)
            val start: Long
            val end: Long
            try {
                if (parts[0].isBlank()) {
                    val suffix = parts[1].toLong()
                    start = (fileSize - suffix).coerceAtLeast(0)
                    end = fileSize - 1
                } else {
                    start = parts[0].toLong()
                    end = if (parts.size > 1 && parts[1].isNotBlank()) {
                        parts[1].toLong().coerceAtMost(fileSize - 1)
                    } else {
                        fileSize - 1
                    }
                }
            } catch (_: Exception) {
                sendSimple(sock.getOutputStream(), 416, "Range Not Satisfiable")
                return
            }

            if (start > end || start >= fileSize) {
                sendSimple(sock.getOutputStream(), 416, "Range Not Satisfiable")
                return
            }

            val length = end - start + 1
            val out = sock.getOutputStream()
            writeHeaders(out, 206, length, contentType, "bytes $start-$end/$fileSize")
            if (!headOnly) {
                writeRange(out, file, start, length)
            }
            return
        }

        val out = sock.getOutputStream()
        writeHeaders(out, 200, fileSize, contentType, null)
        if (!headOnly) {
            writeRange(out, file, 0, fileSize)
        }
    }

    private fun handleAlbumCover(sock: Socket, albumId: Long) {
        val coverPath = db.rawQuery(
            "SELECT cover_path FROM albums WHERE id = ?", arrayOf(albumId.toString())
        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }

        if (coverPath.isNullOrBlank()) {
            sendSimple(sock.getOutputStream(), 404, "Not Found")
            return
        }

        val file = File(coverPath)
        if (!file.exists() || !file.isFile) {
            sendSimple(sock.getOutputStream(), 404, "Not Found")
            return
        }

        val out = sock.getOutputStream()
        val contentType = if (coverPath.lowercase().endsWith(".png")) "image/png" else "image/jpeg"
        writeHeaders(out, 200, file.length(), contentType, null)
        writeRange(out, file, 0, file.length())
    }

    private fun writeHeaders(out: OutputStream, status: Int, length: Long, contentType: String, contentRange: String?) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(" ").append(statusText(status)).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(length).append("\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        sb.append("Connection: close\r\n")
        if (contentRange != null) {
            sb.append("Content-Range: ").append(contentRange).append("\r\n")
        }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    private fun writeRange(out: OutputStream, file: File, start: Long, length: Long) {
        val buffer = ByteArray(65536)
        java.io.RandomAccessFile(file, "r").use { input ->
            input.seek(start)
            var remaining = length
            while (remaining > 0) {
                val chunk = minOf(buffer.size.toLong(), remaining).toInt()
                val read = input.read(buffer, 0, chunk)
                if (read <= 0) {
                    break
                }
                out.write(buffer, 0, read)
                remaining -= read
            }
        }
        out.flush()
    }

    private fun sendSimple(out: OutputStream, status: Int, message: String) {
        val body = message.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(" ").append(statusText(status)).append("\r\n")
        sb.append("Content-Type: text/plain; charset=utf-8\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Connection: close\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    private fun sendJson(out: OutputStream, status: Int, json: String) {
        val body = json.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(" ").append(statusText(status)).append("\r\n")
        sb.append("Content-Type: application/json; charset=utf-8\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Connection: close\r\n")
        sb.append("Cache-Control: no-store\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    private fun statusText(status: Int): String {
        return when (status) {
            200 -> "OK"
            206 -> "Partial Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            410 -> "Gone"
            416 -> "Range Not Satisfiable"
            else -> "Unknown"
        }
    }

    private fun contentTypeForFormat(format: String): String {
        return when (format.lowercase()) {
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "ogg", "oga" -> "audio/ogg"
            "m4a", "aac", "alac" -> "audio/mp4"
            "wav" -> "audio/wav"
            "opus" -> "audio/opus"
            else -> "application/octet-stream"
        }
    }
}