package ru.ponos.music.data.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import java.io.File

class LocalDb(context: Context) :
    android.database.sqlite.SQLiteOpenHelper(context.applicationContext, "ponos_local.db", null, 1) {

    private val appContext = context.applicationContext

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS tracks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                album TEXT NOT NULL,
                year INTEGER,
                track_no INTEGER,
                disc_no INTEGER,
                duration REAL DEFAULT 0,
                format TEXT,
                path TEXT UNIQUE,
                size INTEGER DEFAULT 0,
                mtime INTEGER DEFAULT 0,
                added_at INTEGER DEFAULT 0,
                cover_path TEXT,
                is_local INTEGER DEFAULT 1,
                remote_id INTEGER,
                pushed INTEGER DEFAULT 0
            )
            """
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS albums (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                year INTEGER,
                cover_path TEXT,
                UNIQUE(title, artist)
            )
            """
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS pc_tracks (
                id INTEGER PRIMARY KEY,
                mtime REAL,
                title TEXT,
                artist TEXT,
                album TEXT,
                rel_path TEXT,
                local_path TEXT,
                downloaded INTEGER DEFAULT 0
            )
            """
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS pc_albums (
                id INTEGER PRIMARY KEY,
                title TEXT,
                artist TEXT,
                year INTEGER,
                cover_v TEXT,
                cover_path TEXT,
                downloaded INTEGER DEFAULT 0
            )
            """
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tracks_search ON tracks(title, artist, album)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS tracks")
        db.execSQL("DROP TABLE IF EXISTS albums")
        db.execSQL("DROP TABLE IF EXISTS pc_tracks")
        db.execSQL("DROP TABLE IF EXISTS pc_albums")
        onCreate(db)
    }

    fun addTrack(
        source: Uri,
        title: String,
        artist: String,
        album: String,
        year: Int?,
        trackNo: Int?,
        duration: Double,
        coverUri: Uri?,
    ): Long {
        val dir = File(File(File(appContext.filesDir, "library"), safe(artist)), safe(album)).also { it.mkdirs() }
        val ext = extensionFromUri(source)
        val name = when (trackNo) {
            null -> safe(title) + ext
            else -> "%02d".format(trackNo) + " " + safe(title) + ext
        }
        val target = File(dir, name)
        val sourceInput = appContext.contentResolver.openInputStream(source) ?: return 0L
        sourceInput.use { inStream ->
            target.outputStream().use { output -> inStream.copyTo(output) }
        }
        val coverPath: String? = coverUri?.let { uri ->
            val coverFile = File(dir, "cover" + imageExtensionFromUri(uri))
            val coverInput = appContext.contentResolver.openInputStream(uri) ?: return@let null
            coverInput.use { inStream ->
                coverFile.outputStream().use { output -> inStream.copyTo(output) }
            }
            coverFile.absolutePath
        }
        ensureAlbum(album, artist, year, coverPath)
        val values = ContentValues().apply {
            put("title", title)
            put("artist", artist)
            put("album", album)
            if (year != null) put("year", year) else putNull("year")
            if (trackNo != null) put("track_no", trackNo) else putNull("track_no")
            putNull("disc_no")
            put("duration", duration)
            put("format", ext.removePrefix("."))
            put("path", target.absolutePath)
            put("size", target.length())
            put("mtime", target.lastModified())
            put("added_at", System.currentTimeMillis())
            put("cover_path", coverPath)
            put("is_local", 1)
            put("pushed", 0)
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.update("tracks", values, "album = ? AND artist = ? AND title = ?", arrayOf(album, artist, title))
            if (db.rawQuery("SELECT id FROM tracks WHERE album = ? AND artist = ? AND title = ?", arrayOf(album, artist, title)).count == 0) {
                db.insert("tracks", null, values)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return rawQuery("SELECT id FROM tracks WHERE path = ?", arrayOf(target.absolutePath)).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }
    }

    fun addPulledTrack(
        remoteId: Long,
        mtime: Double,
        title: String,
        artist: String,
        album: String,
        relPath: String,
        localPath: String,
        size: Long,
        duration: Double,
        format: String?,
    ): Long {
        val values = ContentValues().apply {
            put("title", title)
            put("artist", artist)
            put("album", album)
            putNull("year")
            putNull("track_no")
            putNull("disc_no")
            put("duration", duration)
            put("format", format)
            put("path", localPath)
            put("size", size)
            put("mtime", mtime.toLong())
            put("added_at", System.currentTimeMillis())
            putNull("cover_path")
            put("is_local", 0)
            put("remote_id", remoteId)
            put("pushed", 0)
        }
        val db = writableDatabase
        val args = arrayOf(remoteId.toString())
        db.update("tracks", values, "remote_id = ?", args)
        rawQuery("SELECT id FROM tracks WHERE remote_id = ?", args).use {
            if (it.count == 0) db.insert("tracks", null, values)
        }
        return rawQuery("SELECT id FROM tracks WHERE remote_id = ?", args).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }
    }

    fun ensureAlbum(title: String, artist: String, year: Int?, coverPath: String?): Long {
        val db = writableDatabase
        rawQuery("SELECT id FROM albums WHERE title = ? AND artist = ?", arrayOf(title, artist)).use {
            if (it.moveToFirst()) return it.getLong(0)
        }
        val values = ContentValues().apply {
            put("title", title)
            put("artist", artist)
            put("year", year)
            put("cover_path", coverPath)
        }
        val id = db.insert("albums", null, values)
        db.update("albums", ContentValues().apply { put("cover_path", coverPath) }, "id = ?", arrayOf(id.toString()))
        return id
    }

    fun deleteTrack(localTrackId: Long) {
        val db = writableDatabase
        val args = arrayOf(localTrackId.toString())
        rawQuery("SELECT path FROM tracks WHERE id = ?", args).use {
            if (it.moveToFirst()) {
                File(it.getString(0)).delete()
            }
        }
        db.delete("tracks", "id = ?", args)
    }

    fun markPushed(localTrackId: Long, remoteId: Long) {
        writableDatabase.update(
            "tracks",
            ContentValues().apply {
                put("pushed", 1)
                put("remote_id", remoteId)
            },
            "id = ?",
            arrayOf(localTrackId.toString()),
        )
    }

    fun setPcTracks(list: List<PcTrackRecord>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("pc_tracks", null, null)
            for (record in list) {
                db.insert("pc_tracks", null, ContentValues().apply {
                    put("id", record.id)
                    put("mtime", record.mtime)
                    put("title", record.title)
                    put("artist", record.artist)
                    put("album", record.album)
                    put("rel_path", record.relPath)
                    put("local_path", record.localPath)
                    put("downloaded", if (record.downloaded) 1 else 0)
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun setPcAlbums(list: List<PcAlbumRecord>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("pc_albums", null, null)
            for (record in list) {
                db.insert("pc_albums", null, ContentValues().apply {
                    put("id", record.id)
                    put("title", record.title)
                    put("artist", record.artist)
                    if (record.year != null) put("year", record.year) else putNull("year")
                    put("cover_v", record.coverV)
                    put("cover_path", record.coverPath)
                    put("downloaded", if (record.downloaded) 1 else 0)
                })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun pcTracks(): List<PcTrackRecord> =
        rawQuery("SELECT id, mtime, title, artist, album, rel_path, local_path, downloaded FROM pc_tracks").use { c ->
            val result = ArrayList<PcTrackRecord>()
            while (c.moveToNext()) {
                result.add(
                    PcTrackRecord(
                        id = c.getLong(0),
                        mtime = c.getDouble(1),
                        title = c.getString(2) ?: "",
                        artist = c.getString(3) ?: "",
                        album = c.getString(4) ?: "",
                        relPath = if (c.isNull(5)) null else c.getString(5),
                        localPath = if (c.isNull(6)) null else c.getString(6),
                        downloaded = c.getInt(7) == 1,
                    )
                )
            }
            result
        }

    fun pcAlbums(): List<PcAlbumRecord> =
        rawQuery("SELECT id, title, artist, year, cover_v, cover_path, downloaded FROM pc_albums").use { c ->
            val result = ArrayList<PcAlbumRecord>()
            while (c.moveToNext()) {
                result.add(
                    PcAlbumRecord(
                        id = c.getLong(0),
                        title = c.getString(1) ?: "",
                        artist = c.getString(2) ?: "",
                        year = if (c.isNull(3)) null else c.getInt(3),
                        coverV = if (c.isNull(4)) null else c.getString(4),
                        coverPath = if (c.isNull(5)) null else c.getString(5),
                        downloaded = c.getInt(6) == 1,
                    )
                )
            }
            result
        }

    fun localAlbums(): List<LocalAlbum> =
        rawQuery(
            """
            SELECT a.id, a.title, a.artist, a.year, a.cover_path,
                   COUNT(t.id) AS track_count, COALESCE(SUM(t.duration), 0) AS duration
            FROM albums a LEFT JOIN tracks t ON t.album = a.title AND t.artist = a.artist
            GROUP BY a.id ORDER BY a.title COLLATE NOCASE
            """
        ).use { c ->
            val result = ArrayList<LocalAlbum>()
            while (c.moveToNext()) {
                result.add(
                    LocalAlbum(
                        id = c.getLong(0),
                        title = c.getString(1),
                        artist = c.getString(2),
                        year = if (c.isNull(3)) null else c.getInt(3),
                        coverPath = if (c.isNull(4)) null else c.getString(4),
                        trackCount = c.getInt(5),
                        duration = c.getDouble(6),
                    )
                )
            }
            result
        }

    fun localArtists(): List<LocalArtist> =
        rawQuery(
            """
            SELECT MIN(id) AS id, artist, COUNT(DISTINCT album) AS album_count,
                   (SELECT t.cover_path FROM tracks t WHERE t.artist = tracks.artist AND t.cover_path IS NOT NULL LIMIT 1) AS cover_path
            FROM tracks GROUP BY artist ORDER BY artist COLLATE NOCASE
            """
        ).use { c ->
            val result = ArrayList<LocalArtist>()
            while (c.moveToNext()) {
                result.add(
                    LocalArtist(
                        id = c.getLong(0),
                        name = c.getString(1),
                        albumCount = c.getInt(2),
                        coverPath = if (c.isNull(3)) null else c.getString(3),
                    )
                )
            }
            result
        }

    fun localTracksByArtist(artist: String): List<LocalTrack> =
        queryTracks("artist = ?", arrayOf(artist), "album, track_no IS NULL, track_no, title")

    fun localAlbumsByArtist(artist: String): List<LocalAlbum> =
        rawQuery(
            """
            SELECT a.id, a.title, a.artist, a.year, a.cover_path,
                   COUNT(t.id) AS track_count, COALESCE(SUM(t.duration), 0) AS duration
            FROM albums a LEFT JOIN tracks t ON t.album = a.title AND t.artist = a.artist
            WHERE a.artist = ?
            GROUP BY a.id ORDER BY a.year IS NULL, a.year DESC, a.title
            """
        ).use { c ->
            val result = ArrayList<LocalAlbum>()
            while (c.moveToNext()) {
                result.add(
                    LocalAlbum(
                        id = c.getLong(0),
                        title = c.getString(1),
                        artist = c.getString(2),
                        year = if (c.isNull(3)) null else c.getInt(3),
                        coverPath = if (c.isNull(4)) null else c.getString(4),
                        trackCount = c.getInt(5),
                        duration = c.getDouble(6),
                    )
                )
            }
            result
        }

    fun localTracksRecent(limit: Int = 10): List<LocalTrack> =
        queryTracks(null, null, "added_at DESC").let { list -> list.take(limit) }

    fun localTracksAll(): List<LocalTrack> = queryTracks(null, null, "album, track_no IS NULL, track_no, title")

    fun localTracksByAlbum(title: String, artist: String): List<LocalTrack> =
        queryTracks("album = ? AND artist = ?", arrayOf(title, artist), "track_no IS NULL, track_no, title")

    fun localTracks(query: String): List<LocalTrack> =
        queryTracks("title LIKE ? OR artist LIKE ? OR album LIKE ?", arrayOf("%$query%", "%$query%", "%$query%"), "title")

    fun localAlbumsLike(query: String): List<LocalAlbum> =
        rawQuery(
            """
            SELECT a.id, a.title, a.artist, a.year, a.cover_path,
                   COUNT(t.id) AS track_count, COALESCE(SUM(t.duration), 0) AS duration
            FROM albums a LEFT JOIN tracks t ON t.album = a.title AND t.artist = a.artist
            WHERE a.title LIKE ? OR a.artist LIKE ?
            GROUP BY a.id ORDER BY a.title COLLATE NOCASE
            """,
            arrayOf("%$query%", "%$query%"),
        ).use { c ->
            val result = ArrayList<LocalAlbum>()
            while (c.moveToNext()) {
                result.add(
                    LocalAlbum(
                        id = c.getLong(0),
                        title = c.getString(1),
                        artist = c.getString(2),
                        year = if (c.isNull(3)) null else c.getInt(3),
                        coverPath = if (c.isNull(4)) null else c.getString(4),
                        trackCount = c.getInt(5),
                        duration = c.getDouble(6),
                    )
                )
            }
            result
        }

    fun localArtistsLike(query: String): List<LocalArtist> =
        rawQuery(
            """
            SELECT MIN(id) AS id, artist, COUNT(DISTINCT album) AS album_count,
                   (SELECT t.cover_path FROM tracks t WHERE t.artist = tracks.artist AND t.cover_path IS NOT NULL LIMIT 1) AS cover_path
            FROM tracks WHERE artist LIKE ? GROUP BY artist ORDER BY artist COLLATE NOCASE
            """,
            arrayOf("%$query%"),
        ).use { c ->
            val result = ArrayList<LocalArtist>()
            while (c.moveToNext()) {
                result.add(
                    LocalArtist(
                        id = c.getLong(0),
                        name = c.getString(1),
                        albumCount = c.getInt(2),
                        coverPath = if (c.isNull(3)) null else c.getString(3),
                    )
                )
            }
            result
        }

    fun localTracksToPush(): List<LocalTrack> =
        queryTracks("is_local = 1 AND pushed = 0", null, "added_at")

    fun localStats(): LocalStats {
        rawQuery(
            "SELECT COUNT(*), COALESCE(SUM(duration), 0), COALESCE(SUM(size), 0) FROM tracks"
        ).use { c ->
            c.moveToFirst()
            return LocalStats(c.getInt(0), c.getDouble(1), c.getLong(2))
        }
    }

    fun localAlbumCount(): Int =
        rawQuery("SELECT COUNT(*) FROM albums").use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    private fun queryTracks(where: String?, args: Array<String>?, order: String): List<LocalTrack> {
        val sql = StringBuilder("SELECT id, title, artist, album, year, track_no, disc_no, duration, format, path, size, mtime, added_at, cover_path, is_local, remote_id, pushed FROM tracks")
        if (where != null) {
            sql.append(" WHERE ").append(where)
        }
        sql.append(" ORDER BY ").append(order)
        return rawQuery(sql.toString(), args).use { c ->
            val result = ArrayList<LocalTrack>()
            while (c.moveToNext()) {
                result.add(
                    LocalTrack(
                        id = c.getLong(0),
                        title = c.getString(1),
                        artist = c.getString(2),
                        album = c.getString(3),
                        year = if (c.isNull(4)) null else c.getInt(4),
                        trackNo = if (c.isNull(5)) null else c.getInt(5),
                        discNo = if (c.isNull(6)) null else c.getInt(6),
                        duration = c.getDouble(7),
                        format = if (c.isNull(8)) null else c.getString(8),
                        path = c.getString(9),
                        size = c.getLong(10),
                        mtime = c.getLong(11),
                        addedAt = c.getLong(12),
                        coverPath = if (c.isNull(13)) null else c.getString(13),
                        isLocal = c.getInt(14) == 1,
                        remoteId = if (c.isNull(15)) null else c.getLong(15),
                        pushed = c.getInt(16) == 1,
                    )
                )
            }
            result
        }
    }

    @Suppress("FunctionName")
    private fun rawQuery(sql: String, args: Array<out String>? = null): android.database.Cursor =
        writableDatabase.rawQuery(sql, args)

    companion object {
        private fun safe(name: String): String =
            name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "unknown" }.take(150)

        private fun extensionFromUri(uri: Uri): String {
            val name = uri.lastPathSegment ?: "audio"
            val dot = name.lastIndexOf('.')
            return if (dot >= 0 && name.length - dot <= 6) {
                name.substring(dot).lowercase()
            } else {
                ".mp3"
            }
        }

        private fun imageExtensionFromUri(uri: Uri): String {
            val name = uri.lastPathSegment ?: "cover.png"
            val dot = name.lastIndexOf('.')
            return if (dot >= 0) name.substring(dot).lowercase() else ".png"
        }
    }

    data class PcTrackRecord(
        val id: Long,
        val mtime: Double,
        val title: String,
        val artist: String,
        val album: String,
        val relPath: String?,
        val localPath: String?,
        val downloaded: Boolean,
    )

    data class PcAlbumRecord(
        val id: Long,
        val title: String,
        val artist: String,
        val year: Int?,
        val coverV: String?,
        val coverPath: String?,
        val downloaded: Boolean,
    )

    data class LocalTrack(
        val id: Long,
        val title: String,
        val artist: String,
        val album: String,
        val year: Int?,
        val trackNo: Int?,
        val discNo: Int?,
        val duration: Double,
        val format: String?,
        val path: String,
        val size: Long,
        val mtime: Long,
        val addedAt: Long,
        val coverPath: String?,
        val isLocal: Boolean,
        val remoteId: Long?,
        val pushed: Boolean,
    ) {
        fun uri(): String = "file://" + path
    }

    data class LocalAlbum(
        val id: Long,
        val title: String,
        val artist: String,
        val year: Int?,
        val coverPath: String?,
        val trackCount: Int,
        val duration: Double,
    )

    data class LocalArtist(
        val id: Long,
        val name: String,
        val albumCount: Int,
        val coverPath: String?,
    )

    class LocalStats(val tracks: Int, val duration: Double, val size: Long)
}
