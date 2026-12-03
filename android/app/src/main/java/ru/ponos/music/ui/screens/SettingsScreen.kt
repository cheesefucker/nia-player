package ru.ponos.music.ui.screens

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.data.scan.LocalScanner

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    var serverUrl by remember { mutableStateOf(AppSettings.serverUrl) }
    var serverTest by remember { mutableStateOf<String?>(null) }
    var quality by remember { mutableStateOf(AppSettings.streamQuality) }
    var autoSync by remember { mutableStateOf(AppSettings.autoSync) }
    val libraryTick by App.libraryTick
    var importState by remember { mutableStateOf<ImportState?>(null) }
    var importSummary by remember { mutableStateOf<LocalDb.ImportResult?>(null) }

    val scope = rememberCoroutineScope()

    fun testServer() {
        scope.launch {
            serverTest = "Проверка…"
            val ok = withContext(Dispatchers.IO) { Api.health() }
            serverTest = if (ok) "Сервер доступен" else "Сервер недоступен"
        }
    }

    fun saveServer() {
        val value = serverUrl.trim().removeSuffix("/")
        AppSettings.serverUrl = value
        serverUrl = value
        Api.baseUrl = value
    }

    fun runImport(items: List<LocalDb.ImportedAudio>) {
        scope.launch {
            if (items.isEmpty()) {
                Toast.makeText(context, "Музыкальных файлов не найдено", Toast.LENGTH_LONG).show()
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
            val scan = withContext(Dispatchers.IO) {
                val existing = App.db.existingLocalSignatures()
                LocalScanner.scanDir(LocalScanner.defaultMusicDir, context, existing)
            }
            runImport(scan.items)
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

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Text(
                text = "Настройки",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }

        item {
            SectionTitle("Сервер")
            OutlinedTextField(
                value = serverUrl,
                onValueChange = {
                    serverUrl = it
                    serverTest = null
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                placeholder = { Text("http://192.168.1.50:8765") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { saveServer() }),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { saveServer() }, modifier = Modifier.weight(1f)) {
                    Text("Сохранить адрес")
                }
                TextButton(onClick = { testServer() }, modifier = Modifier.weight(1f)) {
                    Text("Проверить")
                }
            }
            serverTest?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (it == "Сервер доступен") MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }

        item {
            SectionTitle("Качество потока")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = quality == "original",
                    onClick = {
                        quality = "original"
                        AppSettings.streamQuality = "original"
                    },
                    label = { Text("Оригинал") },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = quality == "high",
                    onClick = {
                        quality = "high"
                        AppSettings.streamQuality = "high"
                    },
                    label = { Text("Высокое") },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = quality == "low",
                    onClick = {
                        quality = "low"
                        AppSettings.streamQuality = "low"
                    },
                    label = { Text("Экономия") },
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = "Оригинал — файл как на диске, Высокое — Opus 160 кбит/с, Экономия — Opus 64 кбит/с.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        item {
            SectionTitle("Синхронизация")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Автоматическая синхронизация", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = "Получать обновления библиотеки ПК при запуске приложения.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = autoSync,
                    onCheckedChange = {
                        autoSync = it
                        AppSettings.autoSync = it
                    },
                )
            }
            OutlinedButton(
                onClick = { App.navigate(NavTarget.Sync) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Text("Открыть синхронизацию")
            }
            Spacer(Modifier.height(8.dp))
        }

        item {
            SectionTitle("Библиотека телефона")
            Text(
                text = "По умолчанию музыка берётся из папки Music телефона. При запуске новая музыка добавляется автоматически.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            )
            OutlinedButton(
                onClick = { rescanMusicDir() },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Text("Пересканировать папку Music")
            }
            OutlinedButton(
                onClick = { folderPicker.launch(null) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Text("Выбрать другую папку")
            }
            Spacer(Modifier.height(8.dp))
        }

        item {
            LocalTracksSection(tick = libraryTick, onChanged = { App.libraryTick.value++ })
        }
    }

    importState?.let { state ->
        AlertDialog(
            onDismissRequest = { },
            confirmButton = {},
            title = { Text("Импорт музыки") },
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
                    Text("Ок")
                }
            },
            title = { Text("Импорт завершён") },
            text = {
                Column {
                    Text(
                        text = "Добавлено: ${result.added}, обновлено: ${result.updated}",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    if (result.errors.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Ошибки: ${result.errors.size}",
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

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
    )
}

@Composable
private fun LocalTracksSection(tick: Int, onChanged: () -> Unit) {
    val tracks = remember(tick) { App.db.localTracksAll() }
    if (tracks.isEmpty()) {
        Text(
            text = "Треков пока нет",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        return
    }
    Column {
        tracks.forEach { track ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(track.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                    Text(
                        text = "${track.artist} · ${track.album}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                TextButton(onClick = {
                    val queue = App.db.localTracksAll()
                    App.playLocalTrack(track, queue)
                }) {
                    Text("Слушать")
                }
                TextButton(onClick = {
                    App.db.deleteTrack(track.id)
                    onChanged()
                }) {
                    Text("Удалить", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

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
