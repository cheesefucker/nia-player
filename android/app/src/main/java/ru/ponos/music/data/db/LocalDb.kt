package ru.ponos.music.data.db

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import java.io.File
import ru.ponos.music.data.scan.CoverExtractor
import ru.ponos.music.i18n.tr

class LocalDb(context: Context) :
    android.database.sqlite.SQLiteOpenHelper(context.applicationContext, "ponos_local.db", null, DB_VERSION) {

    val appContext: Context = context.applicationContext

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS tracks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                album TEXT NOT NULL,
                album_artist TEXT,
                year INTEGER,
                track_no INTEGER,
                disc_no INTEGER,
                duration REAL DEFAULT 0,
                format TEXT,
                bitrate INTEGER,
                sample_rate INTEGER,
                bit_depth INTEGER,
                album_key TEXT,
                album_id INTEGER,
                duplicate_of INTEGER,
                path TEXT,
                source TEXT,
                album_dir TEXT,
                clip_start REAL,
                clip_end REAL,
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
            CREATE TABLE IF NOT EXISTS artists (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                key TEXT UNIQUE,
                name TEXT NOT NULL,
                search TEXT
            )
            """
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS albums (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                key TEXT UNIQUE,
                title TEXT NOT NULL,
                artist_credit TEXT,
                search TEXT,
                year INTEGER,
                group_key TEXT,
                cover_path TEXT,
                is_primary INTEGER DEFAULT 0,
                edition_count INTEGER DEFAULT 1,
                quality REAL DEFAULT 0,
                has_local INTEGER DEFAULT 0,
                has_remote INTEGER DEFAULT 0,
                added_at INTEGER DEFAULT 0
            )
            """
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS album_artists (
                album_id INTEGER NOT NULL,
                artist_id INTEGER NOT NULL,
                position INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (album_id, artist_id)
            )
            """
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS track_artists (
                track_id INTEGER NOT NULL,
                artist_id INTEGER NOT NULL,
                PRIMARY KEY (track_id, artist_id)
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
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tracks_album ON tracks(album_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tracks_source ON tracks(source)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tracks_path ON tracks(path)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tracks_dup ON tracks(duplicate_of)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tracks_added ON tracks(added_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tracks_title ON tracks(title)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tracks_artist ON tracks(artist)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tracks_album_key ON tracks(album_key)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_albums_primary ON albums(is_primary)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_albums_search ON albums(search)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_artists_search ON artists(search)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_album_artists_artist ON album_artists(artist_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_track_artists_artist ON track_artists(artist_id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion >= 2) {
            migrateTracksV3(db)
            return
        }
        db.execSQL("DROP TABLE IF EXISTS tracks")
        db.execSQL("DROP TABLE IF EXISTS albums")
        db.execSQL("DROP TABLE IF EXISTS artists")
        db.execSQL("DROP TABLE IF EXISTS album_artists")
        db.execSQL("DROP TABLE IF EXISTS track_artists")
        db.execSQL("DROP TABLE IF EXISTS pc_tracks")
        db.execSQL("DROP TABLE IF EXISTS pc_albums")
        onCreate(db)
    }

    private fun migrateTracksV3(db: SQLiteDatabase) {
        val columns = "id, title, artist, album, album_artist, year, track_no, disc_no, duration, format, bitrate, " +
            "sample_rate, bit_depth, album_key, album_id, duplicate_of, path, size, mtime, added_at, cover_path, is_local, remote_id, pushed"
        db.execSQL("ALTER TABLE tracks RENAME TO tracks_v2")
        db.execSQL("DROP INDEX IF EXISTS idx_tracks_album")
        db.execSQL("DROP INDEX IF EXISTS idx_tracks_dup")
        db.execSQL("DROP INDEX IF EXISTS idx_tracks_added")
        db.execSQL("DROP INDEX IF EXISTS idx_tracks_title")
        db.execSQL("DROP INDEX IF EXISTS idx_tracks_artist")
        db.execSQL("DROP INDEX IF EXISTS idx_tracks_album_key")
        onCreate(db)
        db.execSQL("INSERT INTO tracks ($columns) SELECT $columns FROM tracks_v2")
        db.execSQL("DROP TABLE tracks_v2")
    }

    data class ImportedAudio(
        val sourceUri: Uri? = null,
        val sourceFile: File? = null,
        val title: String,
        val artist: String,
        val album: String,
        val albumArtist: String?,
        val year: Int?,
        val trackNo: Int?,
        val discNo: Int?,
        val duration: Double,
        val bitrate: Int?,
        val sampleRate: Int?,
        val bitDepth: Int?,
        val size: Long = 0L,
        val mtime: Long = 0L,
        val source: String? = null,
        val albumDir: String? = null,
        val clipStart: Double? = null,
        val clipEnd: Double? = null,
    )

    class ScannedSource(val id: Long, val mtime: Long)

    fun scannedSources(rootPrefix: String): Map<String, ScannedSource> =
        rawQuery("SELECT id, source, mtime FROM tracks WHERE source IS NOT NULL AND source LIKE ?", arrayOf("$rootPrefix%")).use { c ->
            val map = HashMap<String, ScannedSource>()
            while (c.moveToNext()) {
                map[c.getString(1)] = ScannedSource(c.getLong(0), c.getLong(2))
            }
            map
        }

    fun upsertScanned(items: List<ImportedAudio>, known: Map<String, ScannedSource>): Int {
        val db = writableDatabase
        var written = 0
        db.beginTransaction()
        try {
            for (item in items) {
                val file = item.sourceFile ?: continue
                val source = item.source ?: file.absolutePath
                val values = scannedValues(item, file)
                values.put("source", source)
                val existing = known[source]
                if (existing != null) {
                    db.update("tracks", values, "id = ?", arrayOf(existing.id.toString()))
                } else {
                    val adopted = if (item.clipStart == null) adoptCopy(db, file) else null
                    if (adopted != null) {
                        db.update("tracks", values, "id = ?", arrayOf(adopted.toString()))
                    } else {
                        values.put("added_at", System.currentTimeMillis())
                        values.put("is_local", 1)
                        values.put("pushed", 0)
                        db.insert("tracks", null, values)
                    }
                }
                written++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return written
    }

    private fun scannedValues(item: ImportedAudio, file: File): ContentValues {
        return ContentValues().apply {
            put("title", item.title)
            put("artist", item.artist)
            put("album", item.album)
            if (item.albumArtist != null) put("album_artist", item.albumArtist) else putNull("album_artist")
            if (item.year != null) put("year", item.year) else putNull("year")
            if (item.trackNo != null) put("track_no", item.trackNo) else putNull("track_no")
            if (item.discNo != null) put("disc_no", item.discNo) else putNull("disc_no")
            put("duration", item.duration)
            put("format", file.extension.lowercase())
            if (item.bitrate != null) put("bitrate", item.bitrate) else putNull("bitrate")
            if (item.sampleRate != null) put("sample_rate", item.sampleRate) else putNull("sample_rate")
            if (item.bitDepth != null) put("bit_depth", item.bitDepth) else putNull("bit_depth")
            put("path", file.absolutePath)
            if (item.albumDir != null) put("album_dir", item.albumDir) else putNull("album_dir")
            if (item.clipStart != null) put("clip_start", item.clipStart) else putNull("clip_start")
            if (item.clipEnd != null) put("clip_end", item.clipEnd) else putNull("clip_end")
            put("size", item.size)
            put("mtime", item.mtime)
            putNull("cover_path")
        }
    }

    private fun libraryCopyPrefix(): String {
        return File(appContext.filesDir, "library").absolutePath + "/"
    }

    private fun adoptCopy(db: SQLiteDatabase, file: File): Long? {
        val args = arrayOf(file.length().toString(), file.lastModified().toString(), libraryCopyPrefix() + "%")
        val found = db.rawQuery(
            "SELECT id, path FROM tracks WHERE source IS NULL AND is_local = 1 AND size = ? AND mtime = ? AND path LIKE ? LIMIT 1",
            args,
        ).use { c -> if (c.moveToFirst()) c.getLong(0) to c.getString(1) else null } ?: return null
        val copy = File(found.second)
        if (copy.absolutePath != file.absolutePath) {
            copy.delete()
        }
        return found.first
    }

    fun purgeCopies(signatures: Set<String>): Int {
        val db = writableDatabase
        val doomed = ArrayList<Pair<Long, String>>()
        db.rawQuery(
            "SELECT id, path, size, mtime FROM tracks WHERE source IS NULL AND is_local = 1 AND path LIKE ?",
            arrayOf(libraryCopyPrefix() + "%"),
        ).use { c ->
            while (c.moveToNext()) {
                if ("${c.getLong(2)}:${c.getLong(3)}" in signatures) {
                    doomed.add(c.getLong(0) to c.getString(1))
                }
            }
        }
        for ((id, path) in doomed) {
            File(path).delete()
            db.delete("tracks", "id = ?", arrayOf(id.toString()))
        }
        pruneEmptyDirs(File(appContext.filesDir, "library"))
        return doomed.size
    }

    private fun pruneEmptyDirs(dir: File) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (child.isDirectory) {
                pruneEmptyDirs(child)
                if (child.listFiles()?.isEmpty() == true) {
                    child.delete()
                }
            }
        }
    }

    fun deleteTracksByIds(ids: Collection<Long>) {
        if (ids.isEmpty()) {
            return
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (id in ids) {
                db.delete("tracks", "id = ?", arrayOf(id.toString()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    class ImportProgress(val current: Int, val total: Int, val title: String)

    data class ImportResult(val added: Int, val updated: Int, val errors: List<String>, val skipped: Int = 0)

    fun existingLocalSignatures(): Set<String> =
        rawQuery("SELECT size, mtime FROM tracks WHERE is_local = 1").use { c ->
            val set = HashSet<String>()
            while (c.moveToNext()) {
                set.add("${c.getLong(0)}:${c.getLong(1)}")
            }
            set
        }

    fun importTracks(items: List<ImportedAudio>, onProgress: (ImportProgress) -> Unit): ImportResult {
        val db = writableDatabase
        db.beginTransaction()
        var added = 0
        var updated = 0
        var skipped = 0
        val errors = ArrayList<String>()
        try {
            for ((index, item) in items.withIndex()) {
                onProgress(ImportProgress(index + 1, items.size, item.title))
                try {
                    val file = item.sourceFile
                    val uri = item.sourceUri
                    if (file == null && uri == null) throw Exception(tr("нет источника файла"))
                    val ext = if (file != null) {
                        extensionFromName(file.name)
                    } else {
                        extensionFromUri(uri)
                    }
                    val dir = File(File(File(appContext.filesDir, "library"), safe(item.albumArtist ?: item.artist)), safe(item.album)).also { it.mkdirs() }
                    val name = when {
                        item.clipStart != null && file != null -> safe(file.name)
                        item.trackNo == null -> safe(item.title) + ext
                        else -> "%02d".format(item.trackNo) + " " + safe(item.title) + ext
                    }
                    val target = File(dir, name)
                    val sharedImage = item.clipStart != null && file != null && target.exists() && target.length() == file.length()
                    if (item.clipStart == null && file != null && isUnchangedLocal(file, target, db)) {
                        db.update(
                            "tracks",
                            ContentValues().apply {
                                put("size", item.size)
                                put("mtime", item.mtime)
                            },
                            "path = ? AND (size != ? OR mtime != ?)",
                            arrayOf(target.absolutePath, item.size.toString(), item.mtime.toString()),
                        )
                        skipped++
                    } else {
                        val sourceInput: java.io.InputStream
                        if (file != null) {
                            sourceInput = file.inputStream()
                        } else {
                            if (uri == null) throw Exception(tr("нет источника файла"))
                            val stream = appContext.contentResolver.openInputStream(uri)
                            if (stream == null) throw Exception(tr("не удалось открыть файл"))
                            sourceInput = stream
                        }
                        if (!sharedImage) {
                            sourceInput.use { inStream ->
                                target.outputStream().use { output -> inStream.copyTo(output) }
                            }
                        } else {
                            sourceInput.close()
                        }
                        val values = ContentValues().apply {
                            put("title", item.title)
                            put("artist", item.artist)
                            put("album", item.album)
                            if (item.albumArtist != null) put("album_artist", item.albumArtist) else putNull("album_artist")
                            if (item.year != null) put("year", item.year) else putNull("year")
                            if (item.trackNo != null) put("track_no", item.trackNo) else putNull("track_no")
                            if (item.discNo != null) put("disc_no", item.discNo) else putNull("disc_no")
                            put("duration", item.duration)
                            put("format", ext.removePrefix("."))
                            if (item.bitrate != null) put("bitrate", item.bitrate) else putNull("bitrate")
                            if (item.sampleRate != null) put("sample_rate", item.sampleRate) else putNull("sample_rate")
                            if (item.bitDepth != null) put("bit_depth", item.bitDepth) else putNull("bit_depth")
                            putNull("album_key")
                            putNull("album_id")
                            putNull("duplicate_of")
                            put("path", target.absolutePath)
                            put("album_dir", dir.absolutePath)
                            if (item.clipStart != null) put("clip_start", item.clipStart) else putNull("clip_start")
                            if (item.clipEnd != null) put("clip_end", item.clipEnd) else putNull("clip_end")
                            put("size", if (item.size > 0) item.size else target.length())
                            put("mtime", if (item.mtime > 0) item.mtime else target.lastModified())
                            put("added_at", System.currentTimeMillis())
                            putNull("cover_path")
                            put("is_local", 1)
                            put("pushed", 0)
                        }
                        val args = arrayOf(item.album, item.artist, item.title)
                        val rowsUpdated = db.update("tracks", values, "album = ? AND artist = ? AND title = ? AND source IS NULL", args)
                        if (rowsUpdated > 0) {
                            updated++
                        } else {
                            db.insert("tracks", null, values)
                            added++
                        }
                    }
                } catch (e: Exception) {
                    errors.add("${item.title}: ${e.message}")
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return ImportResult(added, updated, errors, skipped)
    }

    private fun isUnchangedLocal(file: File, target: File, db: SQLiteDatabase): Boolean {
        val size = file.length()
        if (!target.exists() || target.length() != size) return false
        val args = arrayOf(target.absolutePath)
        db.rawQuery("SELECT size, mtime FROM tracks WHERE path = ? AND is_local = 1", args).use { c ->
            if (!c.moveToFirst()) return false
            val storedSize = c.getLong(0)
            val storedMtime = c.getLong(1)
            if (storedSize != size) return false
            if (storedMtime == 0L || storedMtime == file.lastModified()) return true
            return file.lastModified() <= storedMtime
        }
    }

    fun addPulledTrack(
        remoteId: Long,
        mtime: Double,
        title: String,
        artist: String,
        album: String,
        albumArtist: String?,
        duration: Double,
        format: String?,
        bitrate: Int?,
        sampleRate: Int?,
        bitDepth: Int?,
        localPath: String,
        size: Long,
        year: Int? = null,
        trackNo: Int? = null,
        discNo: Int? = null,
    ): Long {
        val values = ContentValues().apply {
            put("title", title)
            put("artist", artist)
            put("album", album)
            if (albumArtist != null) put("album_artist", albumArtist) else putNull("album_artist")
            if (year != null) put("year", year) else putNull("year")
            if (trackNo != null) put("track_no", trackNo) else putNull("track_no")
            if (discNo != null) put("disc_no", discNo) else putNull("disc_no")
            put("duration", duration)
            put("format", format)
            if (bitrate != null) put("bitrate", bitrate) else putNull("bitrate")
            if (sampleRate != null) put("sample_rate", sampleRate) else putNull("sample_rate")
            if (bitDepth != null) put("bit_depth", bitDepth) else putNull("bit_depth")
            putNull("album_key")
            putNull("album_id")
            putNull("duplicate_of")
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
        if (db.rawQuery("SELECT id FROM tracks WHERE remote_id = ?", args).use { it.count == 0 }) {
            db.insert("tracks", null, values)
        }
        return db.rawQuery("SELECT id FROM tracks WHERE remote_id = ?", args).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }
    }

    class PeerTrackRecord(
        val title: String,
        val artist: String,
        val album: String,
        val albumArtist: String?,
        val year: Int?,
        val trackNo: Int?,
        val discNo: Int?,
        val duration: Double,
        val format: String?,
        val bitrate: Int?,
        val sampleRate: Int?,
        val bitDepth: Int?,
        val path: String,
        val size: Long,
    )

    /** Трек, скачанный с другого устройства сети: файл в каталоге приложения, ключ — путь. */
    fun addPeerTrack(record: PeerTrackRecord): Long {
        val values = ContentValues().apply {
            put("title", record.title)
            put("artist", record.artist)
            put("album", record.album)
            if (record.albumArtist != null) put("album_artist", record.albumArtist) else putNull("album_artist")
            if (record.year != null) put("year", record.year) else putNull("year")
            if (record.trackNo != null) put("track_no", record.trackNo) else putNull("track_no")
            if (record.discNo != null) put("disc_no", record.discNo) else putNull("disc_no")
            put("duration", record.duration)
            put("format", record.format)
            if (record.bitrate != null) put("bitrate", record.bitrate) else putNull("bitrate")
            if (record.sampleRate != null) put("sample_rate", record.sampleRate) else putNull("sample_rate")
            if (record.bitDepth != null) put("bit_depth", record.bitDepth) else putNull("bit_depth")
            putNull("album_key")
            putNull("album_id")
            putNull("duplicate_of")
            put("path", record.path)
            put("album_dir", File(record.path).parent)
            put("size", record.size)
            put("mtime", File(record.path).lastModified())
            put("added_at", System.currentTimeMillis())
            putNull("cover_path")
            put("is_local", 0)
            putNull("remote_id")
            put("pushed", 1)
        }
        val db = writableDatabase
        val args = arrayOf(record.path)
        if (db.update("tracks", values, "path = ?", args) == 0) {
            return db.insert("tracks", null, values)
        }
        return db.rawQuery("SELECT id FROM tracks WHERE path = ?", args).use { if (it.moveToFirst()) it.getLong(0) else 0L }
    }

    /** Ключи (artist, album, title) → длительности всех треков на телефоне, для сравнения с каталогом пира. */
    fun trackPresence(): Map<String, List<Double>> {
        val index = HashMap<String, MutableList<Double>>()
        rawQuery("SELECT artist, album, title, duration FROM tracks WHERE path IS NOT NULL").use { c ->
            while (c.moveToNext()) {
                val key = LibraryBuilder.normalize(c.getString(0) ?: "") + "|" + LibraryBuilder.normalize(c.getString(1) ?: "") + "|" + LibraryBuilder.normalize(c.getString(2) ?: "")
                index.getOrPut(key) { ArrayList() }.add(c.getDouble(3))
            }
        }
        return index
    }

    fun deleteTrack(localTrackId: Long) {
        val db = writableDatabase
        val args = arrayOf(localTrackId.toString())
        db.rawQuery("SELECT path, source FROM tracks WHERE id = ?", args).use { c ->
            if (c.moveToFirst() && c.isNull(1)) {
                File(c.getString(0)).delete()
            }
        }
        db.delete("tracks", "id = ?", args)
    }

    /** Tracks of a local album that live only on the phone (scanned or downloaded here): local id to file path. */
    fun ownTracksOfAlbum(albumId: Long): List<Pair<Long, String?>> =
        rawQuery("SELECT id, path FROM tracks WHERE album_id = ? AND is_local = 1", arrayOf(albumId.toString())).use { c ->
            val result = ArrayList<Pair<Long, String?>>()
            while (c.moveToNext()) {
                result.add(c.getLong(0) to if (c.isNull(1)) null else c.getString(1))
            }
            result
        }

    /** Tracks of a local album that were downloaded from the PC: local id to remote id. */
    fun pulledTracksOfAlbum(albumId: Long): List<Pair<Long, Long?>> =
        rawQuery("SELECT id, remote_id FROM tracks WHERE album_id = ? AND is_local = 0", arrayOf(albumId.toString())).use { c ->
            val result = ArrayList<Pair<Long, Long?>>()
            while (c.moveToNext()) {
                result.add(c.getLong(0) to if (c.isNull(1)) null else c.getLong(1))
            }
            result
        }

    fun pulledTracksByRemote(remoteIds: Collection<Long>): List<Pair<Long, Long?>> {
        if (remoteIds.isEmpty()) return emptyList()
        return rawQuery("SELECT id, remote_id FROM tracks WHERE is_local = 0 AND remote_id IN (${remoteIds.joinToString(",")})").use { c ->
            val result = ArrayList<Pair<Long, Long?>>()
            while (c.moveToNext()) {
                result.add(c.getLong(0) to if (c.isNull(1)) null else c.getLong(1))
            }
            result
        }
    }

    fun trackPath(id: Long): String? =
        rawQuery("SELECT path FROM tracks WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }

    fun pendingUploadCount(extensions: Collection<String>): Int =
        rawQuery(
            "SELECT COUNT(*) FROM tracks WHERE is_local = 1 AND pushed = 0 AND clip_start IS NULL AND (" +
                extensions.joinToString(" OR ") { "lower(path) LIKE '%.$it'" } + ")",
        ).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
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

    fun upsertPcTrack(record: PcTrackRecord) {
        writableDatabase.insertWithOnConflict("pc_tracks", null, ContentValues().apply {
            put("id", record.id)
            put("mtime", record.mtime)
            put("title", record.title)
            put("artist", record.artist)
            put("album", record.album)
            put("rel_path", record.relPath)
            put("local_path", record.localPath)
            put("downloaded", if (record.downloaded) 1 else 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun upsertPcAlbum(record: PcAlbumRecord) {
        writableDatabase.insertWithOnConflict("pc_albums", null, ContentValues().apply {
            put("id", record.id)
            put("title", record.title)
            put("artist", record.artist)
            if (record.year != null) put("year", record.year) else putNull("year")
            put("cover_v", record.coverV)
            put("cover_path", record.coverPath)
            put("downloaded", if (record.downloaded) 1 else 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deletePcTracks(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        writableDatabase.delete("pc_tracks", "id IN (${ids.joinToString(",")})", null)
    }

    fun deletePcAlbum(id: Long) {
        writableDatabase.delete("pc_albums", "id = ?", arrayOf(id.toString()))
    }

    /** Remote track ids from [ids] whose files are already on the phone. */
    fun downloadedPcTracks(ids: Collection<Long>): Set<Long> {
        if (ids.isEmpty()) return emptySet()
        val result = HashSet<Long>()
        rawQuery("SELECT id, local_path FROM pc_tracks WHERE downloaded = 1 AND id IN (${ids.joinToString(",")})").use { c ->
            while (c.moveToNext()) {
                val path = if (c.isNull(1)) null else c.getString(1)
                if (path != null && File(path).exists()) {
                    result.add(c.getLong(0))
                }
            }
        }
        return result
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

    fun albumCover(id: Long): String? =
        rawQuery("SELECT cover_path FROM albums WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }

    fun localAlbums(): List<LocalAlbum> {
        val primaryIds = rawQuery("SELECT id FROM albums WHERE is_primary = 1").use { c ->
            val set = HashSet<Long>()
            while (c.moveToNext()) set.add(c.getLong(0))
            set
        }
        return albumQuery(primaryIds, null, null, "ORDER BY a.added_at DESC")
    }

    fun localAlbumsLike(query: String): List<LocalAlbum> {
        val words = LibraryBuilder.normalize(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val like = words.map { "%" + it + "%" }
        val primaryIds = rawQuery(
            "SELECT id FROM albums WHERE is_primary = 1 AND " +
                words.indices.joinToString(" OR ") { "search LIKE ?" },
            like.toTypedArray(),
        ).use { c ->
            val set = HashSet<Long>()
            while (c.moveToNext()) set.add(c.getLong(0))
            set
        }
        return albumQuery(primaryIds, null, null, "ORDER BY a.added_at DESC")
    }

    fun localArtists(): List<LocalArtist> =
        rawQuery(
            """
            SELECT a.id, a.name, COUNT(aa.album_id) AS album_count,
                   (SELECT b.cover_path FROM albums b
                      JOIN album_artists aa2 ON aa2.album_id = b.id AND aa2.artist_id = a.id
                      WHERE b.is_primary = 1
                      ORDER BY b.year IS NULL, b.year DESC, b.id DESC LIMIT 1) AS cover_path
            FROM artists a LEFT JOIN album_artists aa ON aa.artist_id = a.id
            GROUP BY a.id ORDER BY a.name COLLATE NOCASE
            """
        ).use { c ->
            val result = ArrayList<LocalArtist>()
            while (c.moveToNext()) {
                result.add(
                    LocalArtist(
                        id = c.getLong(0),
                        name = c.getString(1) ?: "",
                        albumCount = c.getInt(2),
                        coverPath = if (c.isNull(3)) null else c.getString(3),
                    )
                )
            }
            result
        }

    fun localArtistsLike(query: String): List<LocalArtist> {
        val words = LibraryBuilder.normalize(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val like = words.map { "%" + it + "%" }
        return rawQuery(
            "SELECT id, name, search FROM artists WHERE " +
                words.indices.joinToString(" AND ") { "search LIKE ?" },
            like.toTypedArray(),
        ).use { c ->
            val artists = ArrayList<LocalArtist>()
            while (c.moveToNext()) {
                artists.add(
                    LocalArtist(
                        id = c.getLong(0),
                        name = c.getString(1) ?: "",
                        albumCount = 0,
                        coverPath = null,
                    )
                )
            }
            for (artist in artists) {
                rawQuery(
                    "SELECT COUNT(*) FROM album_artists WHERE artist_id = ?",
                    arrayOf(artist.id.toString()),
                ).use { c ->
                    if (c.moveToFirst()) artist.albumCount = c.getInt(0)
                }
                rawQuery(
                    """
                    SELECT b.cover_path FROM albums b
                    JOIN album_artists aa ON aa.album_id = b.id AND aa.artist_id = ?
                    WHERE b.is_primary = 1 AND b.cover_path IS NOT NULL
                    ORDER BY b.year IS NULL, b.year DESC, b.id DESC LIMIT 1
                    """,
                    arrayOf(artist.id.toString()),
                ).use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) artist.coverPath = c.getString(0)
                }
            }
            artists
        }
    }

    fun localAlbumsByArtist(artistId: Long, withFeatures: Boolean): List<LocalAlbum> {
        val primaryIds = if (withFeatures) {
            rawQuery(
                """
                SELECT a.id FROM albums a
                WHERE a.is_primary = 1 AND (
                    EXISTS (SELECT 1 FROM album_artists aa WHERE aa.album_id = a.id AND aa.artist_id = ?)
                    OR EXISTS (
                        SELECT 1 FROM track_artists ta
                        JOIN tracks t ON t.id = ta.track_id
                        WHERE t.album_id = a.id AND ta.artist_id = ?
                    )
                )
                """,
                arrayOf(artistId.toString(), artistId.toString()),
            ).use { c ->
                val set = HashSet<Long>()
                while (c.moveToNext()) set.add(c.getLong(0))
                set
            }
        } else {
            rawQuery(
                "SELECT a.id FROM albums a JOIN album_artists aa ON aa.album_id = a.id AND aa.artist_id = ? WHERE a.is_primary = 1",
                arrayOf(artistId.toString()),
            ).use { c ->
                val set = HashSet<Long>()
                while (c.moveToNext()) set.add(c.getLong(0))
                set
            }
        }
        return albumQuery(primaryIds, null, null, "ORDER BY a.year IS NULL, a.year DESC, a.title")
    }

    fun localTracksByArtist(artistId: Long, withFeatures: Boolean): List<LocalTrack> {
        val where = if (withFeatures) {
            "t.duplicate_of IS NULL AND (t.album_id IN " +
                "(SELECT album_id FROM album_artists WHERE artist_id = ?) OR " +
                "EXISTS (SELECT 1 FROM track_artists ta WHERE ta.track_id = t.id AND ta.artist_id = ?))"
        } else {
            "t.duplicate_of IS NULL AND t.album_id IN (SELECT album_id FROM album_artists WHERE artist_id = ?)"
        }
        return trackQuery(
            where,
            if (withFeatures) arrayOf(artistId.toString(), artistId.toString()) else arrayOf(artistId.toString()),
            "COALESCE(t.disc_no, 1), t.track_no IS NULL, t.track_no, t.title",
        )
    }

    fun albumArtists(albumId: Long): List<Pair<Long, String>> =
        rawQuery(
            "SELECT ar.id, ar.name FROM album_artists aa JOIN artists ar ON ar.id = aa.artist_id WHERE aa.album_id = ? ORDER BY aa.position",
            arrayOf(albumId.toString()),
        ).use { c ->
            val result = ArrayList<Pair<Long, String>>()
            while (c.moveToNext()) {
                result.add(c.getLong(0) to (c.getString(1) ?: ""))
            }
            result
        }

    fun localTracksByAlbum(albumId: Long): List<LocalTrack> =
        trackQuery(
            "t.album_id = ?",
            arrayOf(albumId.toString()),
            "COALESCE(t.disc_no, 1), t.track_no IS NULL, t.track_no, t.title",
        )

    fun localTracksRecent(limit: Int = 10): List<LocalTrack> =
        trackQuery("t.duplicate_of IS NULL", null, "t.added_at DESC, t.id DESC").let { list -> list.take(limit) }

    fun localTracksAll(): List<LocalTrack> =
        trackQuery("t.duplicate_of IS NULL", null, "COALESCE(t.disc_no, 1), t.track_no IS NULL, t.track_no, t.title")

    fun localTracks(query: String): List<LocalTrack> {
        val words = LibraryBuilder.normalize(query).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val like = words.map { "%" + it + "%" }
        return trackQuery(
            "t.duplicate_of IS NULL AND " + words.indices.joinToString(" AND ") { "t.title LIKE ?" },
            like.toTypedArray(),
            "t.title",
        )
    }

    fun localTracksToPush(): List<LocalTrack> = trackQuery("t.is_local = 1 AND t.pushed = 0 AND t.clip_start IS NULL", null, "t.added_at")

    fun localStats(): LocalStats {
        rawQuery("SELECT COUNT(*), COALESCE(SUM(duration), 0), COALESCE(SUM(size), 0) FROM tracks").use { c ->
            c.moveToFirst()
            return LocalStats(c.getInt(0), c.getDouble(1), c.getLong(2))
        }
    }

    fun localAlbumCount(): Int =
        rawQuery("SELECT COUNT(*) FROM albums WHERE is_primary = 1").use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    fun artistName(id: Long): String? =
        rawQuery("SELECT name FROM artists WHERE id = ?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }

    fun rebuild(): LibraryBuilder.RebuildResult = LibraryBuilder.Builder(this).rebuild()

    fun rebuildLibrary() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            LibraryBuilder.Builder(this).rebuild()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun insertRow(table: String, values: ContentValues): Long = writableDatabase.insert(table, null, values)

    fun insertAll(table: String, rows: List<ContentValues>) {
        if (rows.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (row in rows) {
                db.insert(table, null, row)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteTableRows(table: String) {
        writableDatabase.delete(table, null, null)
    }

    fun deleteAlbums(keys: Set<String>) {
        if (keys.isEmpty()) return
        val db = writableDatabase
        val args = keys.toTypedArray()
        db.delete("album_artists", "album_id IN (SELECT id FROM albums WHERE key IN (" +
            keys.joinToString(",") { "?" } + "))", args)
        db.delete("albums", "key IN (" + keys.joinToString(",") { "?" } + ")", args)
    }

    fun updateTrackField(trackId: Long, field: String, value: Any?) {
        val values = ContentValues()
        when (value) {
            null -> values.putNull(field)
            is String -> values.put(field, value)
            is Int -> values.put(field, value)
            is Long -> values.put(field, value)
            is Double -> values.put(field, value)
            else -> values.putNull(field)
        }
        writableDatabase.update("tracks", values, "id = ?", arrayOf(trackId.toString()))
    }

    fun coverForAlbum(albumKey: String): String? = CoverExtractor.coverForAlbum(appContext, albumKey)

    fun updateAlbumCover(key: String, path: String) {
        writableDatabase.update(
            "albums",
            ContentValues().apply { put("cover_path", path) },
            "key = ?",
            arrayOf(key),
        )
    }

    fun artistIds(): Map<String, Long> =
        rawQuery("SELECT key, id FROM artists").use { c ->
            val map = HashMap<String, Long>()
            while (c.moveToNext()) {
                map[c.getString(0) ?: ""] = c.getLong(1)
            }
            map
        }

    fun localEditions(albumId: Long): List<ru.ponos.music.data.api.Edition> =
        rawQuery(
            """
            SELECT a.id, a.title, a.year, a.is_primary, COUNT(t.id),
                   GROUP_CONCAT(DISTINCT UPPER(t.format)), MAX(t.bit_depth), MAX(t.sample_rate), MIN(t.album_dir)
            FROM albums a JOIN tracks t ON t.album_id = a.id
            WHERE a.group_key = (SELECT group_key FROM albums WHERE id = ?)
            GROUP BY a.id ORDER BY a.is_primary DESC, a.quality DESC, a.id
            """,
            arrayOf(albumId.toString()),
        ).use { c ->
            val result = ArrayList<Pair<ru.ponos.music.data.api.Edition, String?>>()
            while (c.moveToNext()) {
                result.add(
                    ru.ponos.music.data.api.Edition(
                        id = c.getLong(0),
                        title = c.getString(1) ?: "",
                        year = if (c.isNull(2)) null else c.getInt(2),
                        is_primary = c.getInt(3),
                        track_count = c.getInt(4),
                        formats = c.getString(5),
                        bit_depth = if (c.isNull(6)) null else c.getInt(6),
                        sample_rate = if (c.isNull(7)) null else c.getInt(7),
                    ) to c.getString(8),
                )
            }
            val sameTitles = result.map { it.first.title.lowercase() }.distinct().size == 1
            result.map { (edition, dir) ->
                if (sameTitles && dir != null) edition.copy(title = java.io.File(dir).name.replace('_', ' ')) else edition
            }
        }

    fun pcCoverIndex(): Map<String, String> {
        val map = HashMap<String, String>()
        rawQuery("SELECT title, artist, cover_path FROM pc_albums WHERE cover_path IS NOT NULL").use { c ->
            while (c.moveToNext()) {
                val title = c.getString(0) ?: ""
                val artist = c.getString(1) ?: ""
                val path = c.getString(2)
                map[LibraryBuilder.albumMergeKey(artist, title)] = path
                map.putIfAbsent(LibraryBuilder.compact(title), path)
            }
        }
        return map
    }

    fun albumIdsByKey(): Map<String, Long> =
        rawQuery("SELECT key, id FROM albums").use { c ->
            val map = HashMap<String, Long>()
            while (c.moveToNext()) {
                map[c.getString(0) ?: ""] = c.getLong(1)
            }
            map
        }

    fun applyPrimaryUpdates(updates: List<Pair<Int, Long>>) {
        if (updates.isEmpty()) return
        val db = writableDatabase
        val ids = ArrayList<String>()
        for ((isPrimary, albumId) in updates) {
            db.update(
                "albums",
                ContentValues().apply {
                    put("is_primary", isPrimary)
                },
                "id = ?",
                arrayOf(albumId.toString()),
            )
            ids.add(albumId.toString())
        }
        db.execSQL(
            "UPDATE albums SET edition_count = " +
                "(SELECT COUNT(*) FROM albums a2 WHERE a2.group_key = albums.group_key) " +
                "WHERE id IN (" + ids.joinToString(",") { "?" } + ")",
            ids.toTypedArray(),
        )
    }

    fun applyDuplicateUpdates(updates: List<Pair<Long?, Long>>) {
        if (updates.isEmpty()) return
        val db = writableDatabase
        for ((duplicateOf, trackId) in updates) {
            val values = ContentValues()
            if (duplicateOf == null) {
                values.putNull("duplicate_of")
            } else {
                values.put("duplicate_of", duplicateOf)
            }
            db.update("tracks", values, "id = ?", arrayOf(trackId.toString()))
        }
    }

    fun setAlbumHasLocal(albumIds: List<Long>) {
        if (albumIds.isEmpty()) return
        val db = writableDatabase
        db.update("albums", ContentValues().apply { put("has_local", 0) }, null, null)
        val args = albumIds.joinToString(",")
        db.update("albums", ContentValues().apply { put("has_local", 1) }, "id IN ($args)", null)
    }

    fun setAlbumHasRemote(albumIds: List<Long>) {
        if (albumIds.isEmpty()) return
        val db = writableDatabase
        db.update("albums", ContentValues().apply { put("has_remote", 0) }, null, null)
        val args = albumIds.joinToString(",")
        db.update("albums", ContentValues().apply { put("has_remote", 1) }, "id IN ($args)", null)
    }

    private fun albumQuery(
        ids: Set<Long>,
        where: String?,
        args: Array<out String>?,
        order: String,
    ): List<LocalAlbum> {
        if (ids.isEmpty()) return emptyList()
        val inClause = ids.joinToString(",")
        val sql = StringBuilder(
            """
            SELECT a.id, a.title, COALESCE(a.artist_credit, '') AS artist, a.year, a.cover_path,
                   a.has_local, a.has_remote,
                   COUNT(t.id) AS track_count, COALESCE(SUM(t.duration), 0) AS duration, a.added_at,
                   COALESCE(MAX(t.pushed), 0)
            FROM albums a LEFT JOIN tracks t ON t.album_id = a.id AND t.duplicate_of IS NULL
            WHERE a.id IN ($inClause)
            """,
        )
        if (where != null) {
            sql.append(" AND ").append(where)
        }
        sql.append(" GROUP BY a.id ").append(order)
        return rawQuery(sql.toString(), args).use { c ->
            val result = ArrayList<LocalAlbum>()
            while (c.moveToNext()) {
                result.add(
                    LocalAlbum(
                        id = c.getLong(0),
                        title = c.getString(1) ?: "",
                        artist = c.getString(2) ?: "",
                        year = if (c.isNull(3)) null else c.getInt(3),
                        coverPath = if (c.isNull(4)) null else c.getString(4),
                        hasLocal = c.getInt(5) == 1,
                        hasRemote = c.getInt(6) == 1,
                        trackCount = c.getInt(7),
                        duration = c.getDouble(8),
                        addedAt = c.getLong(9),
                        pushed = c.getInt(10) == 1,
                    )
                )
            }
            result
        }
    }

    private fun trackQuery(where: String?, args: Array<out String>?, order: String): List<LocalTrack> {
        val sql = StringBuilder(
            "SELECT t.id, t.title, t.artist, t.album, t.year, t.track_no, t.disc_no, t.duration, " +
                "t.format, t.path, t.size, t.mtime, t.added_at, " +
                "COALESCE(t.cover_path, (SELECT b.cover_path FROM albums b WHERE b.id = t.album_id)), t.is_local, t.remote_id, " +
                "t.pushed, t.album_id, t.bitrate, t.sample_rate, t.bit_depth, " +
                "(SELECT aa.artist_id FROM album_artists aa WHERE aa.album_id = t.album_id ORDER BY aa.position LIMIT 1), " +
                "t.clip_start, t.clip_end " +
                "FROM tracks t",
        )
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
                        title = c.getString(1) ?: "",
                        artist = c.getString(2) ?: "",
                        album = c.getString(3) ?: "",
                        year = if (c.isNull(4)) null else c.getInt(4),
                        trackNo = if (c.isNull(5)) null else c.getInt(5),
                        discNo = if (c.isNull(6)) null else c.getInt(6),
                        duration = c.getDouble(7),
                        format = if (c.isNull(8)) null else c.getString(8),
                        path = c.getString(9) ?: "",
                        size = c.getLong(10),
                        mtime = c.getLong(11),
                        addedAt = c.getLong(12),
                        coverPath = if (c.isNull(13)) null else c.getString(13),
                        isLocal = c.getInt(14) == 1,
                        remoteId = if (c.isNull(15)) null else c.getLong(15),
                        pushed = c.getInt(16) == 1,
                        albumId = if (c.isNull(17)) null else c.getLong(17),
                        bitrate = if (c.isNull(18)) null else normalizeBitrate(c.getInt(18)),
                        sampleRate = if (c.isNull(19)) null else c.getInt(19),
                        bitDepth = if (c.isNull(20)) null else c.getInt(20),
                        artistId = if (c.isNull(21)) null else c.getLong(21),
                        clipStart = if (c.isNull(22)) null else c.getDouble(22),
                        clipEnd = if (c.isNull(23)) null else c.getDouble(23),
                    )
                )
            }
            result
        }
    }

    private fun normalizeBitrate(bitrate: Int): Int {
        return if (bitrate > 10000) bitrate / 1000 else bitrate
    }

    fun rawQuery(sql: String, args: Array<out String>? = null): Cursor =
        writableDatabase.rawQuery(sql, args)

    companion object {
        const val DB_VERSION = 3

        val AUDIO_EXTENSIONS = setOf(
            "mp3", "ogg", "flac", "m4a", "wav", "opus", "aac", "aiff", "wma", "mka",
        )

        fun safe(name: String): String =
            name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "unknown" }.take(150)

        private fun extensionFromUri(uri: Uri?): String = extensionFromName(uri?.lastPathSegment ?: "audio")

        private fun extensionFromName(name: String): String {
            val dot = name.lastIndexOf('.')
            return if (dot >= 0 && name.length - dot <= 6) {
                name.substring(dot).lowercase()
            } else {
                ".mp3"
            }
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
        val albumId: Long?,
        val bitrate: Int?,
        val sampleRate: Int?,
        val bitDepth: Int?,
        val artistId: Long? = null,
        val clipStart: Double? = null,
        val clipEnd: Double? = null,
    ) {
        fun uri(): String = "file://" + path
    }

    data class LocalAlbum(
        val id: Long,
        val title: String,
        val artist: String,
        val year: Int?,
        val coverPath: String?,
        val hasLocal: Boolean = false,
        val hasRemote: Boolean = false,
        val trackCount: Int,
        val duration: Double,
        val addedAt: Long = 0L,
        val pushed: Boolean = false,
    )

    class LocalArtist(
        val id: Long,
        val name: String,
        var albumCount: Int,
        var coverPath: String?,
    )

    class LocalStats(val tracks: Int, val duration: Double, val size: Long)
}
