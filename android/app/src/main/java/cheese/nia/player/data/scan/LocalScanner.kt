package cheese.nia.player.data.scan

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import cheese.nia.player.data.db.LocalDb
import java.io.File

class ScanProgress(
    val total: Int,
    val done: Int,
    val name: String,
    val artist: String = "",
    val album: String = "",
)

object LocalScanner {
    const val UNKNOWN_ARTIST = "Неизвестный исполнитель"
    const val UNKNOWN_ALBUM = "Без альбома"
    private const val VARIOUS_ARTISTS = "Various Artists"

    private val YEAR = Regex("(19|20)\\d{2}")
    private val TRACK_PREFIX = Regex("^\\s*(\\d{1,3})\\s*[-._)]?\\s*")
    private val DISC_DIR = Regex("^(cd|disc|disk|диск)\\s*[-_]?\\s*\\d+\\b", RegexOption.IGNORE_CASE)
    private val ARTIST_SPLIT = Regex("\\s*(?:\\bfeat\\.?|\\bft\\.?|\\bfeaturing\\b|,|;|&|/|\\bx\\b|\\+)\\s*", RegexOption.IGNORE_CASE)
    private val DIR_YEAR_BRACKET = Regex("[(\\[]\\s*(19|20)\\d{2}[^)\\]]*[)\\]]")
    private val DIR_SPLIT = Regex("_-_|\\s+-\\s+|_-|-_")

    val defaultMusicDir: File
        get() = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)

    class Group(val albumDir: File) {
        val audio = ArrayList<File>()
        val cue = ArrayList<File>()

        val mtime: Long
            get() = (audio + cue).maxOf { it.lastModified() }
    }

    private class Entry(
        val source: String,
        val file: File,
        val clipStart: Double?,
        val clipEnd: Double?,
        val title: String,
        val artist: String?,
        val albumArtist: String?,
        val album: String?,
        val year: Int?,
        val trackNo: Int?,
        val discNo: Int?,
        val duration: Double,
        val bitrate: Int?,
        val sampleRate: Int?,
        val bitDepth: Int?,
        val size: Long,
        val picture: Boolean,
    )

    fun collect(root: File): Map<File, Group> {
        val groups = LinkedHashMap<File, Group>()
        walk(root, root, groups)
        return groups.filterValues { it.audio.isNotEmpty() }
    }

    fun scanFolder(context: Context, root: File, nameHint: String? = null): List<LocalDb.ImportedAudio> {
        val result = ArrayList<LocalDb.ImportedAudio>()
        for ((dir, group) in collect(root)) {
            val hint = if (dir == root) nameHint else null
            result.addAll(readGroup(context, group, hint))
        }
        return result
    }

    fun readGroup(context: Context, group: Group, nameHint: String? = null, progress: (String) -> Unit = { }): List<LocalDb.ImportedAudio> {
        val mtime = group.mtime
        val entries = ArrayList<Entry>()
        val consumed = HashSet<File>()
        for (cuePath in group.cue) {
            val siblings = group.audio.filter { it.parentFile == cuePath.parentFile }
            val sheet = CueSheet.parse(cuePath) ?: continue
            val files = sheet.resolve(siblings) ?: continue
            if (files.values.any { it in consumed }) {
                continue
            }
            val cueEntries = readCue(context, sheet, files)
            if (cueEntries.isNotEmpty()) {
                entries.addAll(cueEntries)
                consumed.addAll(files.values)
            }
        }
        for (file in group.audio) {
            if (file !in consumed) {
                progress(file.name)
                entries.add(readFile(context, file))
            }
        }
        val (dirArtist, dirAlbum, dirYear) = guessFromDir(nameHint ?: group.albumDir.name)
        val untagged = entries.filter { it.album == null }
        val looseSingles = dirArtist == null && untagged.mapNotNull { it.artist?.let { name -> primaryArtist(name).lowercase() } }.distinct().size > 1
        val byAlbum = LinkedHashMap<Pair<String, String?>, MutableList<Entry>>()
        for (entry in entries) {
            val key = if (entry.album == null && looseSingles) {
                UNKNOWN_ALBUM to (entry.artist ?: UNKNOWN_ARTIST)
            } else {
                (entry.album ?: dirAlbum ?: UNKNOWN_ALBUM) to null
            }
            byAlbum.getOrPut(key) { ArrayList() }.add(entry)
        }
        val result = ArrayList<LocalDb.ImportedAudio>()
        for ((key, albumEntries) in byAlbum) {
            val album = key.first
            val albumArtist = key.second ?: decideAlbumArtist(albumEntries, dirArtist)
            val year = albumEntries.firstNotNullOfOrNull { it.year } ?: dirYear
            for (entry in albumEntries) {
                result.add(
                    LocalDb.ImportedAudio(
                        sourceFile = entry.file,
                        title = entry.title,
                        artist = entry.artist ?: albumArtist,
                        album = album,
                        albumArtist = albumArtist,
                        year = year,
                        trackNo = entry.trackNo,
                        discNo = entry.discNo,
                        duration = entry.duration,
                        bitrate = entry.bitrate,
                        sampleRate = entry.sampleRate,
                        bitDepth = entry.bitDepth,
                        size = entry.size,
                        mtime = mtime,
                        source = entry.source,
                        albumDir = group.albumDir.absolutePath,
                        clipStart = entry.clipStart,
                        clipEnd = entry.clipEnd,
                    ),
                )
            }
        }
        return result
    }

    fun albumDirOf(dir: File): File {
        val parent = dir.parentFile
        if (parent != null && DISC_DIR.containsMatchIn(dir.name)) {
            return parent
        }
        return dir
    }

    private fun walk(root: File, dir: File, groups: MutableMap<File, Group>) {
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (child.name.startsWith(".")) {
                continue
            }
            if (child.isDirectory) {
                walk(root, child, groups)
                continue
            }
            val extension = child.extension.lowercase()
            val isAudio = extension in LocalDb.AUDIO_EXTENSIONS
            if (!isAudio && extension != "cue") {
                continue
            }
            val albumDir = if (dir == root) dir else albumDirOf(dir)
            val group = groups.getOrPut(albumDir) { Group(albumDir) }
            if (isAudio) {
                group.audio.add(child)
            } else {
                group.cue.add(child)
            }
        }
    }

    private fun readFile(context: Context, file: File): Entry {
        val meta = readMetadata(context, file)
        val (fileTitle, fileNo) = guessTitle(file)
        return Entry(
            source = file.absolutePath,
            file = file,
            clipStart = null,
            clipEnd = null,
            title = meta.title ?: fileTitle,
            artist = meta.artist,
            albumArtist = meta.albumArtist,
            album = meta.album,
            year = meta.year,
            trackNo = meta.trackNo ?: fileNo,
            discNo = meta.discNo,
            duration = meta.duration,
            bitrate = meta.bitrate,
            sampleRate = meta.sampleRate,
            bitDepth = meta.bitDepth,
            size = file.length(),
            picture = meta.hasPicture,
        )
    }

    private fun readCue(context: Context, sheet: CueSheet, files: Map<String, File>): List<Entry> {
        val result = ArrayList<Entry>()
        val metas = files.values.distinct().associateWith { readMetadata(context, it) }
        val tracksByFile = sheet.tracks.groupBy { it.file }
        for ((referenced, tracks) in tracksByFile) {
            val image = files[referenced] ?: files.values.first()
            val meta = metas[image] ?: continue
            val total = meta.duration
            for ((index, track) in tracks.withIndex()) {
                val next = tracks.getOrNull(index + 1)
                val end = next?.start ?: total
                val duration = (end - track.start).coerceAtLeast(0.0)
                result.add(
                    Entry(
                        source = "${image.absolutePath}#%02d".format(track.number),
                        file = image,
                        clipStart = track.start,
                        clipEnd = next?.start,
                        title = track.title ?: "Track ${track.number}",
                        artist = track.performer ?: sheet.performer ?: meta.artist,
                        albumArtist = sheet.performer ?: meta.albumArtist,
                        album = sheet.title ?: meta.album,
                        year = year(sheet.date) ?: meta.year,
                        trackNo = track.number,
                        discNo = null,
                        duration = duration,
                        bitrate = meta.bitrate,
                        sampleRate = meta.sampleRate,
                        bitDepth = meta.bitDepth,
                        size = if (total > 0) (image.length() * duration / total).toLong() else 0L,
                        picture = meta.hasPicture,
                    ),
                )
            }
        }
        return result
    }

    private fun decideAlbumArtist(entries: List<Entry>, dirArtist: String?): String {
        val tagged = entries.mapNotNull { it.albumArtist }
        if (tagged.isNotEmpty()) {
            return mostCommon(tagged).first
        }
        val artists = entries.mapNotNull { it.artist }
        if (artists.isEmpty()) {
            return dirArtist ?: UNKNOWN_ARTIST
        }
        val (full, fullCount) = mostCommon(artists)
        if (fullCount * 2 >= artists.size) {
            return full
        }
        val (primary, primaryCount) = mostCommon(artists.map { primaryArtist(it) })
        if (primaryCount * 2 >= artists.size) {
            return primary
        }
        return dirArtist ?: VARIOUS_ARTISTS
    }

    private fun mostCommon(items: List<String>): Pair<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        for (item in items) {
            counts[item] = (counts[item] ?: 0) + 1
        }
        val best = counts.entries.maxBy { it.value }
        return best.key to best.value
    }

    private fun primaryArtist(artist: String): String {
        return ARTIST_SPLIT.split(artist, 2).first().trim().ifEmpty { artist }
    }

    private fun guessFromDir(name: String): Triple<String?, String?, Int?> {
        val year = year(name)
        val stripped = DIR_YEAR_BRACKET.replace(name, "")
        val parts = DIR_SPLIT.split(stripped, 2)
        if (parts.size == 2) {
            return Triple(cleanName(parts[0]), cleanName(parts[1]), year)
        }
        return Triple(null, cleanName(stripped), year)
    }

    private fun guessTitle(file: File): Pair<String, Int?> {
        val stem = file.nameWithoutExtension
        val match = TRACK_PREFIX.find(stem)
        val number = match?.groupValues?.get(1)?.toIntOrNull()
        val rest = if (match != null) stem.substring(match.range.last + 1) else stem
        return (cleanName(rest) ?: cleanName(stem) ?: stem) to number
    }

    private fun cleanName(text: String): String? {
        return TextFix.clean(text.replace('_', ' '))
    }

    private fun year(text: String?): Int? {
        if (text == null) {
            return null
        }
        return YEAR.findAll(text).mapNotNull { it.value.toIntOrNull() }.firstOrNull { it != 1904 && it <= 2100 }
    }

    private class FileMeta(
        val title: String?,
        val artist: String?,
        val album: String?,
        val albumArtist: String?,
        val year: Int?,
        val trackNo: Int?,
        val discNo: Int?,
        val duration: Double,
        val bitrate: Int?,
        val sampleRate: Int?,
        val bitDepth: Int?,
        val hasPicture: Boolean,
    )

    private fun readMetadata(context: Context, file: File): FileMeta {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, Uri.fromFile(file))
            fun key(code: Int): String? = TextFix.clean(retriever.extractMetadata(code))
            val sampleRate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) key(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull() else null
            val bitDepth = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) key(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull() else null
            return FileMeta(
                title = key(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = TextFix.cleanArtist(key(MediaMetadataRetriever.METADATA_KEY_ARTIST)),
                album = key(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                albumArtist = TextFix.cleanArtist(key(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)),
                year = year(key(MediaMetadataRetriever.METADATA_KEY_YEAR)) ?: year(key(MediaMetadataRetriever.METADATA_KEY_DATE)),
                trackNo = key(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() },
                discNo = key(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() },
                duration = (key(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0,
                bitrate = key(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()?.div(1000),
                sampleRate = sampleRate,
                bitDepth = bitDepth,
                hasPicture = key(MediaMetadataRetriever.METADATA_KEY_HAS_IMAGE) == "yes",
            )
        } catch (e: Exception) {
            return FileMeta(null, null, null, null, null, null, null, 0.0, null, null, null, false)
        } finally {
            retriever.release()
        }
    }
}
