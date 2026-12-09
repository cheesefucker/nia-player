package cheese.nia.player.ui.screens

import cheese.nia.player.ui.library.screenPadding
import cheese.nia.player.ui.library.swipeMotion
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import kotlinx.coroutines.launch
import cheese.nia.player.App
import cheese.nia.player.NavTarget
import cheese.nia.player.data.api.Api
import cheese.nia.player.data.api.DownloadItem
import cheese.nia.player.data.api.SoulseekCandidate
import cheese.nia.player.data.api.SoulseekSearchResponse
import cheese.nia.player.ui.components.PIcon
import cheese.nia.player.ui.components.formatBytes
import cheese.nia.player.ui.components.formatDuration
import cheese.nia.player.ui.library.NiaButton
import cheese.nia.player.ui.library.SectionTitle
import cheese.nia.player.ui.theme.Accent
import cheese.nia.player.ui.theme.AccentLine
import cheese.nia.player.ui.theme.Border
import cheese.nia.player.ui.theme.Danger
import cheese.nia.player.ui.theme.Elevated
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.Overlay1
import cheese.nia.player.ui.theme.Surface1
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trf
import cheese.nia.player.i18n.trm

private val statusLabels get() = mapOf(
    "queued" to tr("В очереди"),
    "downloading" to tr("Качается"),
    "importing" to tr("Импорт"),
    "done" to tr("В библиотеке"),
    "error" to tr("Ошибка"),
)

private const val FINISHED_PREVIEW = 3

private val sourceLabels get() = mapOf("torrent" to tr("Торрент"), "soulseek" to "Soulseek", "youtube" to "YouTube", "files" to tr("Файлы"))

object DownloadsInbox {
    val message = mutableStateOf<Pair<String, Boolean>?>(null)

    fun addMagnet(magnet: String) {
        cheese.nia.player.data.local.PhoneDownloads.addMagnet(magnet)
        message.value = tr("Качаю на телефон") to false
    }

    fun addTorrent(name: String, bytes: ByteArray) {
        cheese.nia.player.data.local.PhoneDownloads.addTorrent(name, bytes)
        message.value = trf("Качаю на телефон: {}", name) to false
    }

    fun addFiles(files: List<cheese.nia.player.data.share.IncomingFile>) {
        val title = if (files.size == 1) {
            files.first().name
        } else {
            trf("{} и ещё {}", files.first().name, files.size - 1)
        }
        cheese.nia.player.data.local.PhoneDownloads.addFiles(title, files)
        message.value = trf("Добавляю в библиотеку: {}", title) to false
    }
}

@Composable
fun DownloadsScreen() {
    val context = LocalContext.current
    var showAllFinished by rememberSaveable { mutableStateOf(false) }
    val message by DownloadsInbox.message
    val phoneJobs by cheese.nia.player.data.local.PhoneDownloads.jobs.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        for (uri in uris) {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: continue
            DownloadsInbox.addTorrent(displayName(context, uri), bytes)
        }
    }
    val entries = phoneJobs.map { job ->
        DownloadEntry(
            key = "p${job.id}",
            item = DownloadItem(id = job.id, source = job.kind, title = job.title, status = job.status, progress = job.progress, size = job.size, speed = job.speed, error = job.error),
            note = job.note,
            onRemove = { cheese.nia.player.data.local.PhoneDownloads.remove(job.id) },
        )
    }
    val active = entries.filter { it.item.status != "done" && it.item.status != "error" }
    val finished = entries.filter { it.item.status == "done" || it.item.status == "error" }
    val shownFinished = if (showAllFinished) finished else finished.take(FINISHED_PREVIEW)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item(key = "title") { PageTitle(tr("Загрузки"), null) }
        item(key = "torrent-title") { SectionTitle(tr("Торрент")) }
        item(key = "torrent") {
            TorrentPanel(message) { picker.launch("application/x-bittorrent") }
        }
        if (active.isNotEmpty()) {
            item(key = "active-title") { SectionTitle(trf("Качается · {}", active.size)) }
            items(active, key = { it.key }) { entry ->
                DownloadRow(entry.item, entry.note, entry.onRemove)
            }
        }
        if (finished.isNotEmpty()) {
            item(key = "done-title") {
                SectionTitle(trf("Готово · {}", finished.size)) {
                    if (finished.size > FINISHED_PREVIEW) {
                        Text(
                            if (showAllFinished) tr("Свернуть") else tr("Все"),
                            color = Accent,
                            fontSize = 14.sp,
                            fontFamily = MonoFont,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { showAllFinished = !showAllFinished }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }
            }
            items(shownFinished, key = { it.key }) { entry ->
                DownloadRow(entry.item, entry.note, entry.onRemove)
            }
        }
        if (entries.isEmpty()) {
            item(key = "empty") {
                Text(tr("Пока ничего не качали."), color = TextFaint, fontSize = 14.sp, fontFamily = MonoFont, modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp))
            }
        }
    }
}

private class DownloadEntry(
    val key: String,
    val item: DownloadItem,
    val note: String?,
    val onRemove: () -> Unit,
)

@Composable
private fun TorrentPanel(message: Pair<String, Boolean>?, onPickFile: () -> Unit) {
    var magnet by remember { mutableStateOf("") }
    Column(Modifier.padding(horizontal = 16.dp)) {
        InputField(magnet, "magnet:?xt=urn:btih:…") { magnet = it }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NiaButton(tr("Скачать"), "download", accent = true, enabled = magnet.isNotBlank()) {
                DownloadsInbox.addMagnet(magnet.trim())
                magnet = ""
            }
            NiaButton(".torrent", onClick = onPickFile)
        }
        if (message != null) {
            Text(message.first, color = if (message.second) Danger else Accent, fontSize = 13.sp, fontFamily = MonoFont, modifier = Modifier.padding(top = 10.dp))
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
fun InputField(value: String, placeholder: String, modifier: Modifier = Modifier, onSubmit: (() -> Unit)? = null, onValue: (String) -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .fillMaxWidth()
            .background(cheese.nia.player.ui.theme.Base, shape)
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
            keyboardOptions = if (onSubmit != null) KeyboardOptions(imeAction = ImeAction.Search) else KeyboardOptions.Default,
            keyboardActions = KeyboardActions(onSearch = { onSubmit?.invoke() }),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DownloadRow(item: DownloadItem, note: String?, onRemove: () -> Unit) {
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
                        append("$percent% · ${formatBytes(item.size ?: 0)} · ${trf("{}/с", formatBytes((item.speed ?: 0.0).toLong()))}")
                        val eta = item.eta
                        if (eta != null && eta > 0) {
                            append(" · ").append(trf("ещё {}", formatDuration(eta)))
                        }
                    }
                    item.status == "queued" && item.source == "torrent" -> tr("получаю метаданные…")
                    item.status == "error" -> trm(item.error)
                    item.status == "done" -> trm(item.error)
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
fun Tag(text: String, accent: Boolean, dim: Boolean = false) {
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
