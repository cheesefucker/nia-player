package ru.ponos.music.ui.screens

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.SourceMode
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.db.LocalDb

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    var serverUrl by remember { mutableStateOf(AppSettings.serverUrl) }
    var serverTest by remember { mutableStateOf<String?>(null) }
    var quality by remember { mutableStateOf(AppSettings.streamQuality) }
    var autoSync by remember { mutableStateOf(AppSettings.autoSync) }
    var localTracksTick by remember { mutableStateOf(0) }
    var pendingAudio by remember { mutableStateOf<PendingAudio?>(null) }
    var coverUri by remember { mutableStateOf<Uri?>(null) }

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
        App.applySourceMode(App.sourceMode)
    }

    val audioPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val name = withContext(Dispatchers.IO) { displayName(context, uri) }
            val duration = withContext(Dispatchers.IO) { readDuration(context, uri) }
            coverUri = null
            pendingAudio = PendingAudio(
                uri = uri,
                fileName = name ?: "track",
                duration = duration,
                title = (name ?: "track").removeSuffix(extensionOf(name ?: "track")),
            )
        }
    }

    val coverPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) coverUri = uri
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
            SectionTitle("Источник")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = App.sourceMode == SourceMode.LOCAL,
                    onClick = { App.applySourceMode(SourceMode.LOCAL) },
                    label = { Text("Библиотека телефона") },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = App.sourceMode == SourceMode.REMOTE,
                    onClick = { App.applySourceMode(SourceMode.REMOTE) },
                    label = { Text("Библиотека ПК") },
                    modifier = Modifier.weight(1f),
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
            SectionTitle("Треки с телефона")
            OutlinedButton(
                onClick = { audioPicker.launch(arrayOf("audio/*")) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            ) {
                Text("Добавить трек")
            }
            Spacer(Modifier.height(8.dp))
        }

        item {
            LocalTracksSection(tick = localTracksTick, onChanged = { localTracksTick++ })
        }
    }

    pendingAudio?.let { pending ->
        TrackAddDialog(
            pending = pending,
            coverUri = coverUri,
            onPickCover = { coverPicker.launch(arrayOf("image/*")) },
            onClearCover = { coverUri = null },
            onDismiss = {
                pendingAudio = null
                coverUri = null
            },
            onSave = { title, artist, album, year, trackNo ->
                pendingAudio = null
                scope.launch {
                    var added = false
                    var failMessage: String? = null
                    withContext(Dispatchers.IO) {
                        try {
                            App.db.addTrack(
                                source = pending.uri,
                                title = title.ifBlank { "Без названия" },
                                artist = artist.ifBlank { "Неизвестный" },
                                album = album.ifBlank { "Без альбома" },
                                year = year.toIntOrNull(),
                                trackNo = trackNo.toIntOrNull(),
                                duration = pending.duration,
                                coverUri = coverUri,
                            )
                            added = true
                        } catch (e: Exception) {
                            Log.e("SettingsScreen", "Не удалось добавить трек", e)
                            failMessage = "Не удалось сохранить трек: ${e.message}"
                        }
                    }
                    coverUri = null
                    if (added) {
                        localTracksTick++
                        App.applySourceMode(SourceMode.LOCAL)
                    }
                    failMessage?.let { message ->
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }
                }
            },
        )
    }
}

class PendingAudio(
    val uri: Uri,
    val fileName: String,
    val duration: Double,
    val title: String,
)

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

@Composable
private fun TrackAddDialog(
    pending: PendingAudio,
    coverUri: Uri?,
    onPickCover: () -> Unit,
    onClearCover: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String, String) -> Unit,
) {
    var title by remember { mutableStateOf(pending.title) }
    var artist by remember { mutableStateOf("") }
    var album by remember { mutableStateOf("") }
    var year by remember { mutableStateOf("") }
    var trackNo by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Добавить трек") },
        text = {
            Column {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Название") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = artist,
                    onValueChange = { artist = it },
                    label = { Text("Исполнитель") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = album,
                    onValueChange = { album = it },
                    label = { Text("Альбом") },
                    singleLine = true,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = year,
                        onValueChange = { year = it },
                        label = { Text("Год") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = trackNo,
                        onValueChange = { trackNo = it },
                        label = { Text("№") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f),
                    )
                }
                if (coverUri != null) {
                    TextButton(onClick = onClearCover) { Text("Убрать обложку") }
                } else {
                    TextButton(onClick = onPickCover) { Text("Выбрать обложку") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(title, artist, album, year, trackNo) }) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        },
    )
}

private fun displayName(context: Context, uri: Uri): String? {
    context.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val index = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
        if (index >= 0 && c.moveToFirst()) {
            return c.getString(index)
        }
    }
    return uri.lastPathSegment
}

private fun readDuration(context: Context, uri: Uri): Double {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        val value = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
        return (value?.toLongOrNull() ?: 0L) / 1000.0
    } catch (e: Exception) {
        return 0.0
    } finally {
        retriever.release()
    }
}

private fun extensionOf(name: String): String {
    val dot = name.lastIndexOf('.')
    return if (dot >= 0 && name.length - dot <= 6) name.substring(dot) else ""
}
