package cheese.nia.player.ui.screens

import cheese.nia.player.ui.library.screenPadding
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cheese.nia.player.App
import cheese.nia.player.data.db.LocalDb
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trf

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    var importState by remember { mutableStateOf<ImportState?>(null) }
    var importSummary by remember { mutableStateOf<LocalDb.ImportResult?>(null) }

    val scope = rememberCoroutineScope()

    fun runImport(items: List<LocalDb.ImportedAudio>) {
        scope.launch {
            if (items.isEmpty()) {
                Toast.makeText(context, tr("Музыкальных файлов не найдено"), Toast.LENGTH_LONG).show()
                return@launch
            }
            importState = ImportState(1, items.size, items.first().title)
            val result = withContext(Dispatchers.IO) {
                val importResult = App.db.importTracks(items) { progress ->
                    importState = ImportState(progress.current, progress.total, progress.title)
                }
                App.db.rebuildLibrary()
                importResult
            }
            importState = null
            importSummary = result
            if (result.added > 0 || result.updated > 0) {
                App.libraryTick.value++
            }
        }
    }

    fun rescanMusicDir() {
        scope.launch {
            importState = ImportState(0, 1, tr("Сканирую Music…"))
            val result = withContext(Dispatchers.IO) {
                cheese.nia.player.data.scan.LibraryScan.run(context, full = true) { progress ->
                    importState = ImportState(progress.done, progress.total, progress.name)
                }
            }
            importState = null
            Toast.makeText(context, trf("Папок: {}, треков прочитано: {}, удалено: {}", result.groups, result.read, result.removed), Toast.LENGTH_LONG).show()
        }
    }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri: Uri? ->
        if (treeUri == null) return@rememberLauncherForActivityResult
        context.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        scope.launch {
            val items = withContext(Dispatchers.IO) { collectAudioFiles(context, treeUri) }
            runImport(items)
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item { PageTitle(tr("Настройки"), null, back = true) }
        item { AppearanceCard() }
        item { RadioCard() }
        item { cheese.nia.player.ui.components.UpdatesCard() }
        item {
            SettingsCard(tr("Библиотека телефона")) {
                Muted(tr("Музыка берётся из папки Music прямо на месте, без копирования. Новые файлы добавляются при запуске приложения."))
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R && !android.os.Environment.isExternalStorageManager()) {
                    Muted(tr("Чтобы читать .cue (альбомы одним файлом) и обложки из папок, дай приложению доступ ко всем файлам."))
                    cheese.nia.player.ui.library.NiaButton(tr("Дать доступ к файлам")) {
                        val intent = Intent(
                            android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + context.packageName),
                        )
                        runCatching { context.startActivity(intent) }
                    }
                }
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    cheese.nia.player.ui.library.NiaButton(tr("Пересканировать Music"), accent = true) { rescanMusicDir() }
                    cheese.nia.player.ui.library.NiaButton(tr("Импорт из папки")) { folderPicker.launch(null) }
                }
            }
        }
        item { SoulseekCard() }
    }

    importState?.let { state ->
        AlertDialog(
            onDismissRequest = { },
            confirmButton = {},
            title = { Text(tr("Импорт музыки")) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "${state.current} / ${state.total}",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        text = state.title,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
            },
        )
    }

    importSummary?.let { result ->
        AlertDialog(
            onDismissRequest = { importSummary = null },
            confirmButton = {
                TextButton(onClick = { importSummary = null }) {
                    Text(tr("Ок"))
                }
            },
            title = { Text(tr("Импорт завершён")) },
            text = {
                Column {
                    Text(
                        text = trf("Добавлено: {}, обновлено: {}", result.added, result.updated),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    if (result.errors.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = trf("Ошибки: {}", result.errors.size),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
        )
    }
}

private class ImportState(val current: Int, val total: Int, val title: String)

private fun collectAudioFiles(context: android.content.Context, treeUri: Uri): List<LocalDb.ImportedAudio> {
    val result = ArrayList<LocalDb.ImportedAudio>()
    try {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return result
        root.listFiles().forEach { file ->
            walkForAudio(context, file, result)
        }
    } catch (e: Exception) {
        Log.e("SettingsScreen", "Не удалось прочитать папку", e)
    }
    return result
}

private fun walkForAudio(context: android.content.Context, file: DocumentFile, out: MutableList<LocalDb.ImportedAudio>) {
    if (file.isDirectory) {
        val children: List<DocumentFile> = try {
            file.listFiles()?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        for (child in children) {
            walkForAudio(context, child, out)
        }
        return
    }
    val name = file.name ?: return
    val dot = name.lastIndexOf('.')
    if (dot < 0) return
    val ext = name.substring(dot + 1).lowercase()
    if (ext !in LocalDb.AUDIO_EXTENSIONS) return
    val uri = file.uri
    if (uri == null) return
    val meta = readMetadata(context, uri)
    val baseTitle = name.substring(0, dot).ifBlank { "track" }
    val sourceSize = try {
        file.length()
    } catch (e: Exception) {
        0L
    }
    val sourceMtime = try {
        file.lastModified()
    } catch (e: Exception) {
        0L
    }
    out.add(
        LocalDb.ImportedAudio(
            sourceUri = uri,
            title = meta.title ?: baseTitle,
            artist = meta.artist ?: "Неизвестный",
            album = meta.album ?: "Без альбома",
            albumArtist = meta.albumArtist,
            year = meta.year,
            trackNo = meta.trackNo,
            discNo = meta.discNo,
            duration = meta.duration,
            bitrate = meta.bitrate,
            sampleRate = meta.sampleRate,
            bitDepth = meta.bitDepth,
            size = sourceSize,
            mtime = sourceMtime,
        )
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
)

private fun readMetadata(context: android.content.Context, uri: Uri): FileMeta {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        val trackNoRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
        val trackNo = trackNoRaw?.split("/")?.first()?.toIntOrNull()
        val discNoRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)
        val discNo = discNoRaw?.split("/")?.first()?.toIntOrNull()
        return FileMeta(
            title = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)),
            artist = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)),
            album = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)),
            albumArtist = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)),
            year = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR))?.toIntOrNull(),
            trackNo = trackNo,
            discNo = discNo,
            duration = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0,
            bitrate = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE))?.toIntOrNull(),
            sampleRate = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE))?.toIntOrNull(),
            bitDepth = nullOrBlank(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE))?.toIntOrNull(),
        )
    } catch (e: Exception) {
        return FileMeta(null, null, null, null, null, null, null, 0.0, null, null, null)
    } finally {
        retriever.release()
    }
}

private fun nullOrBlank(value: String?): String? = if (value.isNullOrBlank()) null else value.trim()

