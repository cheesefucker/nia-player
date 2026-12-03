package ru.ponos.music.data.scan

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import ru.ponos.music.data.db.LocalDb
import java.io.File

class ScanProgress(
    val total: Int,
    val done: Int,
    val name: String,
    val artist: String = "",
    val album: String = "",
)

object LocalScanner {

    val defaultMusicDir: File
        get() = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)

    fun audioFiles(root: File): List<File> {
        val result = ArrayList<File>()
        if (root.isDirectory) {
            collectAudioFiles(root, result)
        }
        return result
    }

    data class ScanResult(
        val total: Int,
        val items: List<LocalDb.ImportedAudio>,
    )

    fun scanDir(
        root: File,
        context: Context,
        existing: Set<String> = emptySet(),
        progress: (ScanProgress) -> Unit = { },
    ): ScanResult {
        val files = audioFiles(root)
        val result = ArrayList<LocalDb.ImportedAudio>()
        for ((index, file) in files.withIndex()) {
            progress(ScanProgress(files.size, index + 1, file.name))
            if (signatureOf(file) !in existing) {
                val item = importedFrom(context, file)
                progress(ScanProgress(files.size, index + 1, file.name, item.artist, item.album))
                result.add(item)
            }
        }
        return ScanResult(files.size, result)
    }

    fun signatureOf(file: File): String = "${file.length()}:${file.lastModified()}"

    private fun collectAudioFiles(dir: File, out: MutableList<File>) {
        val children = dir.listFiles()?.toList() ?: emptyList()
        for (child in children) {
            if (child.isDirectory) {
                collectAudioFiles(child, out)
            } else if (child.extension.lowercase() in LocalDb.AUDIO_EXTENSIONS) {
                out.add(child)
            }
        }
    }

    private fun importedFrom(context: Context, file: File): LocalDb.ImportedAudio {
        val meta = readMetadata(context, file)
        val baseTitle = file.nameWithoutExtension.ifBlank { "track" }
        val artist = meta.artist ?: "Неизвестный"
        val album = meta.album ?: "Без альбома"
        CoverExtractor.importCover(context, file, meta.albumArtist ?: artist, album, meta.picture)
        return LocalDb.ImportedAudio(
            sourceUri = null,
            sourceFile = file,
            title = meta.title ?: baseTitle,
            artist = artist,
            album = album,
            albumArtist = meta.albumArtist,
            year = meta.year,
            trackNo = meta.trackNo,
            discNo = meta.discNo,
            duration = meta.duration,
            bitrate = meta.bitrate,
            sampleRate = meta.sampleRate,
            bitDepth = meta.bitDepth,
            size = file.length(),
            mtime = file.lastModified(),
        )
    }

    private data class FileMeta(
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
        val picture: ByteArray?,
    )

    private fun readMetadata(context: Context, file: File): FileMeta {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, Uri.fromFile(file))
            val trackNoRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
            val discNoRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)
            val picture = try {
                retriever.embeddedPicture
            } catch (e: Exception) {
                null
            }
            return FileMeta(
                title = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)),
                artist = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)),
                album = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)),
                albumArtist = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)),
                year = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR))?.toIntOrNull(),
                trackNo = trackNoRaw?.split("/")?.first()?.toIntOrNull(),
                discNo = discNoRaw?.split("/")?.first()?.toIntOrNull(),
                duration = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0,
                bitrate = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE))?.toIntOrNull()?.div(1000),
                sampleRate = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE))?.toIntOrNull(),
                bitDepth = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE))?.toIntOrNull(),
                picture = picture,
            )
        } catch (e: Exception) {
            return FileMeta(null, null, null, null, null, null, null, 0.0, null, null, null, null)
        } finally {
            retriever.release()
        }
    }

    private fun nullOrBlank(value: String?): String? = if (value.isNullOrBlank()) null else value.trim()
}
