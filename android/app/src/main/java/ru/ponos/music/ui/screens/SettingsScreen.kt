package ru.ponos.music.ui.screens

import ru.ponos.music.ui.library.screenPadding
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.data.scan.LocalScanner
import ru.ponos.music.i18n.tr
import ru.ponos.music.i18n.trf

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    var serverUrl by remember { mutableStateOf(AppSettings.serverUrl) }
    var scanProgress by remember { mutableStateOf<Int?>(null) }
    var found by remember { mutableStateOf<List<String>?>(null) }
    var serverTest by remember { mutableStateOf<String?>(null) }
    var shareLibrary by remember { mutableStateOf(AppSettings.shareLibrary) }
    var peerScanBusy by remember { mutableStateOf(false) }
    var discovered by remember { mutableStateOf<List<ru.ponos.music.data.ServerDiscovery.FoundPeer>?>(null) }
    var importState by remember { mutableStateOf<ImportState?>(null) }
    var importSummary by remember { mutableStateOf<LocalDb.ImportResult?>(null) }

    val scope = rememberCoroutineScope()

    fun testServer() {
        scope.launch {
            serverTest = tr("Проверка…")
            val ok = withContext(Dispatchers.IO) { Api.health() }
            serverTest = if (ok) tr("Сервер доступен") else tr("Сервер недоступен")
        }
    }

    fun saveServer() {
        val value = serverUrl.trim().removeSuffix("/")
        AppSettings.serverUrl = value
        serverUrl = value
        Api.baseUrl = value
        App.remoteAlbumsCache.value = null
        App.remoteArtistsCache.value = null
        App.refreshRemoteAlbums()
        App.refreshRemoteArtists()
    }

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
                ru.ponos.music.data.scan.LibraryScan.run(context, full = true) { progress ->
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
        item {
            SettingsCard(tr("Сервер")) {
                Muted(tr("Адрес ПК с ponos: в домашней сети — http://IP:8765, снаружи — адрес Tailscale."))
                InputField(serverUrl, "http://192.168.1.10:8765") {
                    serverUrl = it
                    serverTest = null
                }
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ru.ponos.music.ui.library.PonosButton(tr("Сохранить"), accent = true) {
                        saveServer()
                        testServer()
                    }
                    ru.ponos.music.ui.library.PonosButton(tr("Проверить")) { testServer() }
                    ru.ponos.music.ui.library.PonosButton(
                        if (scanProgress != null) trf("Ищу… {}%", scanProgress) else tr("Найти в сети"),
                        "search",
                        enabled = scanProgress == null,
                    ) {
                        scanProgress = 0
                        found = null
                        scope.launch {
                            val result = ru.ponos.music.data.ServerDiscovery.scan { done, total ->
                                scanProgress = if (total > 0) done * 100 / total else 100
                            }
                            scanProgress = null
                            found = result
                            if (result.size == 1) {
                                serverUrl = result.first()
                                saveServer()
                                testServer()
                            }
                        }
                    }
                }
                val candidates = found
                if (candidates != null) {
                    if (candidates.isEmpty()) {
                        Muted(trf("В сети {} сервер не найден. ПК включён и в той же Wi-Fi сети?", ru.ponos.music.data.ServerDiscovery.localSubnets().joinToString { "$it.*" }.ifEmpty { tr("(нет Wi-Fi)") }), ru.ponos.music.ui.theme.Danger)
                    } else {
                        Muted(if (candidates.size == 1) tr("Найден сервер, адрес сохранён:") else tr("Найдены серверы, выбери:"))
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (candidate in candidates) {
                                ru.ponos.music.ui.library.Chip(candidate.removePrefix("http://"), candidate == serverUrl) {
                                    serverUrl = candidate
                                    saveServer()
                                    testServer()
                                }
                            }
                        }
                    }
                }
                val test = serverTest
                if (test != null) {
                    Muted(test, if (test == tr("Сервер доступен")) ru.ponos.music.ui.theme.Accent else ru.ponos.music.ui.theme.Danger)
                }
            }
        }
        item { AppearanceCard() }
        item { QualityCard() }
        item {
            SettingsCard(tr("Устройства")) {
                Muted(tr("Устройства в локальной сети, которые раздают свою библиотеку. Треки чужих альбомов играют прямо с них."))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Раздавать библиотеку этого телефона"), color = ru.ponos.music.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = ru.ponos.music.ui.theme.MonoFont)
                        Muted(tr("Другие устройства в сети увидят альбомы телефона и будут играть их напрямую."))
                    }
                    Switch(
                        checked = shareLibrary,
                        onCheckedChange = {
                            shareLibrary = it
                            AppSettings.shareLibrary = it
                            if (it) {
                                App.startPeerSharing()
                            } else {
                                App.stopPeerSharing()
                            }
                        },
                        colors = androidx.compose.material3.SwitchDefaults.colors(
                            checkedTrackColor = ru.ponos.music.ui.theme.Accent,
                            checkedThumbColor = ru.ponos.music.ui.theme.OnAccent,
                            uncheckedTrackColor = ru.ponos.music.ui.theme.Surface1,
                        ),
                    )
                }
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ru.ponos.music.ui.library.PonosButton(
                        if (peerScanBusy) tr("Ищу…") else tr("Найти устройства"),
                        "search",
                        enabled = !peerScanBusy,
                    ) {
                        peerScanBusy = true
                        discovered = null
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { ru.ponos.music.data.ServerDiscovery.scanUdp() }
                            discovered = result
                            peerScanBusy = false
                        }
                    }
                }
                val devices = discovered ?: ru.ponos.music.data.peers.PeerCatalog.peers.toList()
                if (devices.isEmpty()) {
                    if (discovered != null) {
                        Muted(trf("Устройств не найдено. Проверь, что устройства в той же сети и раздают библиотеку: {}", ru.ponos.music.data.ServerDiscovery.localSubnets().joinToString { "$it.*" }.ifEmpty { tr("(нет Wi-Fi)") }), ru.ponos.music.ui.theme.Danger)
                    }
                } else {
                    Muted(if (devices.size == 1) tr("Найдено устройство:") else trf("Найдено устройств: {}", devices.size))
                    Muted(tr("Синхронизация скачивает на телефон треки устройства, которых здесь нет. Удалённые на телефоне треки повторно не скачиваются."))
                    for (device in devices) {
                        PeerDeviceRow(device)
                    }
                }
            }
        }
        item { ru.ponos.music.ui.components.UpdatesCard() }
        item {
            SettingsCard(tr("Библиотека телефона")) {
                Muted(tr("Музыка берётся из папки Music прямо на месте, без копирования. Новые файлы добавляются при запуске приложения."))
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R && !android.os.Environment.isExternalStorageManager()) {
                    Muted(tr("Чтобы читать .cue (альбомы одним файлом) и обложки из папок, дай приложению доступ ко всем файлам."))
                    ru.ponos.music.ui.library.PonosButton(tr("Дать доступ к файлам")) {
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
                    ru.ponos.music.ui.library.PonosButton(tr("Пересканировать Music"), accent = true) { rescanMusicDir() }
                    ru.ponos.music.ui.library.PonosButton(tr("Импорт из папки")) { folderPicker.launch(null) }
                }
            }
        }
        item { ServerLibraryCard() }
        item { MusicBrainzCard() }
        item { SoulseekCard() }
        item { PhoneSoulseekCard() }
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

@Composable
private fun PeerDeviceRow(device: ru.ponos.music.data.ServerDiscovery.FoundPeer) {
    var enabled by remember(device.id) { mutableStateOf(ru.ponos.music.data.peers.PeerSync.isEnabled(device.id)) }
    val state = ru.ponos.music.data.peers.PeerSync.states[device.id.ifEmpty { device.url }]
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(device.name.ifBlank { tr("Без имени") }, color = ru.ponos.music.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = ru.ponos.music.ui.theme.MonoFont)
            Muted(device.url)
            when {
                state?.running == true -> Muted(trf("Синхронизация: {} из {}", state.done, state.total))
                state?.lastError != null -> Muted(state.lastError, ru.ponos.music.ui.theme.Danger)
                enabled && state != null && state.lastSync > 0 -> Muted(tr("Синхронизировано"))
            }
        }
        if (device.id.isNotEmpty()) {
            Switch(
                checked = enabled,
                onCheckedChange = {
                    enabled = it
                    ru.ponos.music.data.peers.PeerSync.setEnabled(device, it)
                },
                colors = androidx.compose.material3.SwitchDefaults.colors(
                    checkedTrackColor = ru.ponos.music.ui.theme.Accent,
                    checkedThumbColor = ru.ponos.music.ui.theme.OnAccent,
                    uncheckedTrackColor = ru.ponos.music.ui.theme.Surface1,
                ),
            )
        }
    }
}
