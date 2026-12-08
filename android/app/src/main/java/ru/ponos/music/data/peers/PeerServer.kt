package ru.ponos.music.data.peers

import android.content.Context
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.data.scan.LocalScanner
import java.io.BufferedReader
import java.io.File
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * Лёгкий HTTP-сервер для раздачи библиотеки другим пирам по локальной сети.
 *
 * Контракт совместим с десктоп-нодой (ponos-server/src/sync.rs):
 *   GET /api/health                  — {"status":"ok","music_dir":...}
 *   GET /api/sync/manifest           — JSON-манифест библиотеки
 *   GET /api/sync/track/{id}/file    — аудиофайл (поддержка Range)
 *   GET /api/sync/album/{id}/cover   — обложка альбома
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

    private fun handleClient(client: Socket) {
        try {
            client.use { sock ->
                val input = BufferedReader(sock.inputStream.reader(Charsets.ISO_8859_1))
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) {
                    return
                }

                val method = parts[0]
                val rawPath = parts[1]
                val path = rawPath.substringBefore("?")

                var rangeHeader: String? = null
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) {
                        break
                    }
                    if (line.lowercase().startsWith("range:")) {
                        rangeHeader = line.substringAfter(":").trim()
                    }
                }

                if (method != "GET" && method != "HEAD") {
                    sendSimple(sock.getOutputStream(), 405, "Method Not Allowed")
                    return
                }

                when {
                    path == "/api/health" -> handleHealth(sock)
                    path == "/api/sync/manifest" -> handleManifest(sock)
                    path.startsWith("/api/sync/track/") && path.endsWith("/file") -> {
                        val id = path.removePrefix("/api/sync/track/").removeSuffix("/file").toLongOrNull()
                        if (id != null) {
                            handleTrackFile(sock, id, rangeHeader, method == "HEAD")
                        } else {
                            sendSimple(sock.getOutputStream(), 404, "Not Found")
                        }
                    }
                    path.startsWith("/api/sync/album/") && path.endsWith("/cover") -> {
                        val id = path.removePrefix("/api/sync/album/").removeSuffix("/cover").toLongOrNull()
                        if (id != null) {
                            handleAlbumCover(sock, id)
                        } else {
                            sendSimple(sock.getOutputStream(), 404, "Not Found")
                        }
                    }
                    else -> sendSimple(sock.getOutputStream(), 404, "Not Found")
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun readLine(reader: BufferedReader): String? {
        val line = reader.readLine() ?: return null
        return line.trimEnd('\r')
    }

    private fun handleHealth(sock: Socket) {
        val musicDir = LocalScanner.defaultMusicDir.absolutePath
        val body = JSONObject().apply {
            put("status", "ok")
            put("music_dir", musicDir)
        }.toString()
        sendJson(sock.getOutputStream(), 200, body)
    }

    private fun handleManifest(sock: Socket) {
        sendJson(sock.getOutputStream(), 200, buildManifest())
    }

    private fun buildManifest(): String {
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