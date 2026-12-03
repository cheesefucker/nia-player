package ru.ponos.music.ui.screens

import ru.ponos.music.ui.library.screenPadding
import ru.ponos.music.ui.library.swipeMotion
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.DownloadItem
import ru.ponos.music.data.api.SoulseekCandidate
import ru.ponos.music.data.api.SoulseekSearchResponse
import ru.ponos.music.ui.components.PIcon
import ru.ponos.music.ui.components.formatBytes
import ru.ponos.music.ui.components.formatDuration
import ru.ponos.music.ui.library.PonosButton
import ru.ponos.music.ui.library.SectionTitle
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.AccentLine
import ru.ponos.music.ui.theme.Border
import ru.ponos.music.ui.theme.Danger
import ru.ponos.music.ui.theme.Elevated
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.Overlay1
import ru.ponos.music.ui.theme.Surface1
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary

private val statusLabels = mapOf(
    "queued" to "В очереди",
    "downloading" to "Качается",
    "importing" to "Импорт",
    "done" to "В библиотеке",
    "error" to "Ошибка",
)

private val sourceLabels = mapOf("torrent" to "Торрент", "soulseek" to "Soulseek", "youtube" to "YouTube")

object DownloadsInbox {
    val message = mutableStateOf<Pair<String, Boolean>?>(null)
    private val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Main + kotlinx.coroutines.SupervisorJob())

    fun addMagnet(magnet: String) {
        if (ru.ponos.music.data.Sources.downloadToPhone) {
            ru.ponos.music.data.local.PhoneDownloads.addMagnet(magnet)
            message.value = "Качаю на телефон" to false
            return
        }
        scope.launch {
            message.value = try {
                val item = withContext(Dispatchers.IO) { Api.addMagnet(magnet) }
                "Добавлено: ${item.title}" to false
            } catch (e: Exception) {
                (e.message ?: "ошибка") to true
            }
        }
    }

    fun addTorrent(name: String, bytes: ByteArray) {
        if (ru.ponos.music.data.Sources.downloadToPhone) {
            ru.ponos.music.data.local.PhoneDownloads.addTorrent(name, bytes)
            message.value = "Качаю на телефон: $name" to false
            return
        }
        scope.launch {
            message.value = try {
                val item = withContext(Dispatchers.IO) { Api.addTorrentFile(name, bytes) }
                "Добавлено: ${item.title}" to false
            } catch (e: Exception) {
                (e.message ?: "ошибка") to true
            }
        }
    }
}

@Composable
fun DownloadsScreen() {
    val context = LocalContext.current
    var items by remember { mutableStateOf<List<DownloadItem>>(emptyList()) }
    var qbitError by remember { mutableStateOf<String?>(null) }
    var magnet by remember { mutableStateOf("") }
    val message by DownloadsInbox.message
    val phoneJobs by ru.ponos.music.data.local.PhoneDownloads.jobs.collectAsState()
    val scope = rememberCoroutineScope()
    var tick by remember { mutableStateOf(0) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        for (uri in uris) {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: continue
            DownloadsInbox.addTorrent(displayName(context, uri), bytes)
        }
    }
    LaunchedEffect(Unit) {
        qbitError = runCatching {
            val status = withContext(Dispatchers.IO) { Api.sourcesStatus() }
            val qbit = status["qbittorrent"] as? Map<*, *>
            if (qbit != null && qbit["ok"] != true) (qbit["error"]?.toString() ?: "недоступен") else null
        }.getOrNull()
    }
    LaunchedEffect(tick, message) {
        while (true) {
            items = runCatching { withContext(Dispatchers.IO) { Api.downloads() } }.getOrDefault(items)
            delay(2000)
        }
    }
    val active = items.filter { it.status != "done" && it.status != "error" }
    val finished = items.filter { it.status == "done" || it.status == "error" }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item(key = "title") { PageTitle("Загрузки", null) }
        item(key = "soulseek-title") { SectionTitle("Поиск в Soulseek") }
        item(key = "soulseek") {
            Column(Modifier.padding(bottom = 16.dp)) {
                SoulseekPanel()
            }
        }
        val error = qbitError
        if (error != null) {
            item(key = "qbit") { Notice("qBittorrent недоступен: $error", true) }
        }
        item(key = "add") {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Elevated)
                    .padding(16.dp),
            ) {
                Text("Добавить с RuTracker", color = TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold, fontFamily = ru.ponos.music.ui.theme.DisplayFont)
                Text(
                    "Найди раздачу в браузере и вставь magnet-ссылку, выбери .torrent или в браузере нажми «Поделиться» → ponos music.",
                    color = TextFaint,
                    fontSize = 13.sp,
                    fontFamily = MonoFont,
                    modifier = Modifier.padding(vertical = 10.dp),
                )
                InputField(magnet, "magnet:?xt=urn:btih:…") { magnet = it }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PonosButton("Скачать", "download", accent = true, enabled = magnet.isNotBlank()) {
                        DownloadsInbox.addMagnet(magnet.trim())
                        magnet = ""
                    }
                    PonosButton(".torrent") {
                        picker.launch("application/x-bittorrent")
                    }
                }
                val note = message
                if (note != null) {
                    Text(note.first, color = if (note.second) Danger else Accent, fontSize = 13.sp, fontFamily = MonoFont, modifier = Modifier.padding(top = 10.dp))
                }
            }
        }
        item(key = "target") { TargetSelector() }
        if (phoneJobs.isNotEmpty()) {
            item(key = "phone-title") { SectionTitle("На телефоне") }
            items(phoneJobs, key = { "p${it.id}" }) { job ->
                DownloadRow(
                    DownloadItem(id = job.id, source = job.kind, title = job.title, status = job.status, progress = job.progress, size = job.size, speed = job.speed, error = job.error),
                    job.note,
                ) {
                    ru.ponos.music.data.local.PhoneDownloads.remove(job.id)
                }
            }
        }
        if (active.isNotEmpty()) {
            item(key = "active-title") { SectionTitle("Активные") }
            items(active, key = { "a${it.id}" }) { item ->
                DownloadRow(item) {
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { Api.deleteDownload(item.id) } }
                        tick += 1
                    }
                }
            }
        }
        if (finished.isNotEmpty()) {
            item(key = "done-title") { SectionTitle("Готово") }
            items(finished, key = { "f${it.id}" }) { item ->
                DownloadRow(item) {
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { Api.deleteDownload(item.id) } }
                        tick += 1
                    }
                }
            }
        }
        if (items.isEmpty()) {
            item(key = "empty") {
                Text("Пока ничего не качали.", color = TextFaint, fontSize = 14.sp, fontFamily = MonoFont, modifier = Modifier.padding(16.dp))
            }
        }
    }
}

private fun displayName(context: android.content.Context, uri: Uri): String {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val name = cursor.getString(0)
            if (!name.isNullOrBlank()) {
                return name
            }
        }
    }
    return "file.torrent"
}

@Composable
fun Notice(text: String, error: Boolean) {
    Text(
        text = text,
        color = if (error) Danger else TextFaint,
        fontSize = 14.sp,
        fontFamily = MonoFont,
        modifier = Modifier.swipeMotion()
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (error) Danger.copy(alpha = 0.12f) else Elevated)
            .padding(12.dp),
    )
}

@Composable
fun InputField(value: String, placeholder: String, onValue: (String) -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .background(ru.ponos.music.ui.theme.Base, shape)
            .border(1.dp, Border, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        if (value.isEmpty()) {
            Text(placeholder, color = Overlay1, fontSize = 15.sp, fontFamily = MonoFont, maxLines = 1)
        }
        BasicTextField(
            value = value,
            onValueChange = onValue,
            singleLine = true,
            textStyle = TextStyle(color = TextPrimary, fontSize = 15.sp, fontFamily = MonoFont),
            cursorBrush = SolidColor(Accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DownloadRow(item: DownloadItem, note: String? = null, onRemove: () -> Unit) {
    val percent = Math.round(item.progress * 100)
    Row(
        Modifier.swipeMotion()
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Elevated)
            .clickable(enabled = item.status == "done") { App.goToRoot(NavTarget.Albums) }
            .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(item.title.ifBlank { item.ref }, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont, maxLines = 2, overflow = TextOverflow.Ellipsis)
            FlowRow(
                Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Tag(sourceLabels[item.source] ?: item.source, false)
                Text(
                    statusLabels[item.status] ?: item.status,
                    color = when (item.status) {
                        "done" -> Accent
                        "error" -> Danger
                        else -> TextPrimary
                    },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = MonoFont,
                )
                val detail = when {
                    item.status == "downloading" && note != null && (item.speed ?: 0.0) <= 0.0 -> note
                    item.status == "downloading" -> buildString {
                        append("$percent% · ${formatBytes(item.size ?: 0)} · ${formatBytes((item.speed ?: 0.0).toLong())}/с")
                        val eta = item.eta
                        if (eta != null && eta > 0) {
                            append(" · ещё ${formatDuration(eta)}")
                        }
                    }
                    item.status == "queued" && item.source == "torrent" -> "получаю метаданные…"
                    item.status == "error" -> item.error.orEmpty()
                    item.status == "done" -> item.error.orEmpty()
                    else -> ""
                }
                if (detail.isNotBlank()) {
                    Text(detail, color = if (item.error != null && item.status != "downloading") Danger else TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
                }
            }
            if (item.status == "downloading" || item.status == "queued" || item.status == "importing") {
                Box(
                    Modifier
                        .padding(top = 10.dp)
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Surface1),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(item.progress.toFloat().coerceIn(0f, 1f))
                            .height(4.dp)
                            .background(Accent),
                    )
                }
            }
        }
        Box(
            Modifier
                .padding(start = 6.dp)
                .clip(RoundedCornerShape(20.dp))
                .clickable(onClick = onRemove)
                .padding(10.dp),
        ) {
            PIcon(if (item.status == "done") "close" else "trash", 18.dp, TextFaint)
        }
    }
}

@Composable
private fun Tag(text: String, accent: Boolean, dim: Boolean = false) {
    val shape = RoundedCornerShape(6.dp)
    Text(
        text = text,
        color = if (accent) Accent else if (dim) TextFaint else TextPrimary,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        fontFamily = MonoFont,
        modifier = Modifier
            .border(1.dp, if (accent) AccentLine else Border, shape)
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

private val losslessFormats = setOf("flac", "wav", "ape", "wv", "alac", "aiff")

private fun candidateQuality(candidate: SoulseekCandidate): String {
    val format = candidate.format.uppercase()
    val depth = candidate.bit_depth
    val rate = candidate.sample_rate
    if (depth != null && rate != null) {
        return "$format $depth/${String.format(java.util.Locale.US, "%.1f", rate / 1000.0)}"
    }
    val bitrate = candidate.bitrate
    if (bitrate != null) {
        return "$format $bitrate"
    }
    return format
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SoulseekPanel() {
    var query by remember { mutableStateOf("") }
    var search by remember { mutableStateOf<SoulseekSearchResponse?>(null) }
    var running by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var queued by remember { mutableStateOf(setOf<String>()) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var local by remember { mutableStateOf(ru.ponos.music.data.Sources.downloadToPhone) }
    val localStatus by ru.ponos.music.data.local.LocalSoulseek.status.collectAsState()
    val scope = rememberCoroutineScope()
    Column(Modifier.padding(horizontal = 16.dp)) {
        if (ru.ponos.music.data.Sources.downloadToPhone) {
            val line = when {
                localStatus.connected -> "Soulseek прямо с телефона · ${localStatus.username.orEmpty()}"
                localStatus.connecting -> "Подключаюсь к Soulseek…"
                localStatus.error != null -> "Soulseek: ${localStatus.error}"
                else -> "Поиск и загрузка идут прямо с телефона, без ПК"
            }
            Text(line, color = if (localStatus.error != null && !localStatus.connected) Danger else TextFaint, fontSize = 13.sp, fontFamily = MonoFont, modifier = Modifier.padding(bottom = 10.dp))
        }
        InputField(query, "артист альбом") { query = it }
        Spacer(Modifier.height(10.dp))
        PonosButton(if (running) "Ищу в Soulseek…" else "Искать в Soulseek", "search", accent = true, enabled = !running && query.isNotBlank()) {
            error = null
            running = true
            search = null
            local = ru.ponos.music.data.Sources.downloadToPhone
            val onPhone = local
            scope.launch {
                try {
                    if (onPhone) {
                        val token = ru.ponos.music.data.local.LocalSoulseek.search(query.trim())
                        for (poll in 0 until 20) {
                            delay(1500)
                            val result = ru.ponos.music.data.local.LocalSoulseek.results(token)
                            search = result
                            if (result.complete) {
                                break
                            }
                        }
                        return@launch
                    }
                    val started = withContext(Dispatchers.IO) { Api.soulseekSearch(query.trim()) }
                    val id = started["id"]?.toString() ?: throw IllegalStateException("нет id поиска")
                    for (poll in 0 until 25) {
                        delay(1500)
                        val result = withContext(Dispatchers.IO) { Api.soulseekResults(id) }
                        search = result
                        if (result.complete) {
                            break
                        }
                    }
                } catch (e: Exception) {
                    error = e.message
                } finally {
                    running = false
                }
            }
        }
        val message = error
        if (message != null) {
            Text(message, color = Danger, fontSize = 13.sp, fontFamily = MonoFont, modifier = Modifier.padding(top = 8.dp))
        }
        val result = search
        if (result != null) {
            Text(
                "${if (result.complete) "Готово" else "Ищу…"} · ответили ${result.response_count} · нашлось ${result.results.size} папок",
                color = TextFaint,
                fontSize = 13.sp,
                fontFamily = MonoFont,
                modifier = Modifier.padding(vertical = 10.dp),
            )
            for (candidate in result.results) {
                val key = "${candidate.username}|${candidate.directory}"
                val isQueued = key in queued
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Elevated)
                        .clickable { expanded = if (expanded == key) null else key }
                        .padding(12.dp),
                ) {
                    Text(candidate.name, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(
                            candidate.parent.ifBlank { null },
                            "${candidate.track_count} тр.",
                            formatBytes(candidate.size),
                            if (candidate.duration > 0) longDuration(candidate.duration) else null,
                        ).joinToString(" · "),
                        color = TextFaint,
                        fontSize = 13.sp,
                        fontFamily = MonoFont,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Tag(candidateQuality(candidate), candidate.format.lowercase() in losslessFormats)
                        if (candidate.in_library) {
                            Tag("уже в библиотеке", true)
                        }
                        Tag(if (candidate.free_slot) "слот свободен" else "очередь ${candidate.queue_length}", false, dim = !candidate.free_slot)
                        Tag("${formatBytes(candidate.upload_speed.toLong())}/с", false, dim = true)
                        Tag(candidate.username, false, dim = true)
                    }
                    if (expanded == key) {
                        candidate.tracks.forEachIndexed { index, track ->
                            Text("${index + 1}. $track", color = TextFaint, fontSize = 12.sp, fontFamily = MonoFont, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    PonosButton(if (isQueued) "В загрузках" else if (local) "Скачать на телефон" else "Скачать", if (isQueued) "check" else "download", accent = !isQueued, enabled = !isQueued) {
                        if (local) {
                            val files = ru.ponos.music.data.local.LocalSoulseek.cachedFiles(candidate.username, candidate.directory)
                            ru.ponos.music.data.local.PhoneDownloads.addSoulseek(candidate.username, candidate.directory, listOf(candidate.parent, candidate.name).filter { it.isNotBlank() }.joinToString(" — "), files)
                            queued = queued + key
                            return@PonosButton
                        }
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { Api.soulseekDownload(candidate.username, candidate.directory, null) }
                                queued = queued + key
                            } catch (e: Exception) {
                                error = e.message
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TargetSelector() {
    val online by ru.ponos.music.data.ServerStatus.online
    val target = ru.ponos.music.data.AppSettings.downloadTarget
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("Куда качать", color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ru.ponos.music.ui.library.Chip("На ПК", online && target == "pc") {
                ru.ponos.music.data.AppSettings.downloadTarget = "pc"
            }
            ru.ponos.music.ui.library.Chip("На телефон", !online || target == "phone") {
                ru.ponos.music.data.AppSettings.downloadTarget = "phone"
            }
        }
        if (!online) {
            Text("ПК недоступен — торренты, YouTube и Soulseek качаются прямо на телефон", color = TextFaint, fontSize = 12.sp, fontFamily = MonoFont, modifier = Modifier.padding(top = 6.dp))
        }
    }
}
