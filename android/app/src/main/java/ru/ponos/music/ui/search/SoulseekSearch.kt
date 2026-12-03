package ru.ponos.music.ui.search

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.ponos.music.data.Sources
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.SoulseekCandidate
import ru.ponos.music.data.api.SoulseekSearchResponse
import ru.ponos.music.data.local.LocalSoulseek
import ru.ponos.music.data.local.PhoneDownloads
import ru.ponos.music.ui.components.PIcon
import ru.ponos.music.ui.components.formatBytes
import ru.ponos.music.ui.screens.Tag
import ru.ponos.music.ui.screens.longDuration
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.Danger
import ru.ponos.music.ui.theme.Elevated
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.OnAccent
import ru.ponos.music.ui.theme.Surface1
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary

private const val SEARCH_DELAY_MS = 900L
private const val POLL_MS = 1500L
private const val PHONE_POLLS = 20
private const val SERVER_POLLS = 25
private const val MIN_QUERY = 3

private val losslessFormats = setOf("flac", "wav", "ape", "wv", "alac", "aiff")

@Composable
fun SoulseekSearch(query: String) {
    var search by remember { mutableStateOf<SoulseekSearchResponse?>(null) }
    var running by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var queued by remember { mutableStateOf(setOf<String>()) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var local by remember { mutableStateOf(Sources.downloadToPhone) }
    val localStatus by LocalSoulseek.status.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(query) {
        search = null
        error = null
        expanded = null
        running = false
        if (query.length < MIN_QUERY) {
            return@LaunchedEffect
        }
        delay(SEARCH_DELAY_MS)
        running = true
        local = Sources.downloadToPhone
        try {
            if (local) {
                val token = LocalSoulseek.search(query)
                for (poll in 0 until PHONE_POLLS) {
                    delay(POLL_MS)
                    val result = LocalSoulseek.results(token)
                    search = result
                    if (result.complete) {
                        break
                    }
                }
            } else {
                val started = withContext(Dispatchers.IO) { Api.soulseekSearch(query) }
                val id = started["id"]?.toString() ?: throw IllegalStateException("нет id поиска")
                for (poll in 0 until SERVER_POLLS) {
                    delay(POLL_MS)
                    val result = withContext(Dispatchers.IO) { Api.soulseekResults(id) }
                    search = result
                    if (result.complete) {
                        break
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "ошибка"
        } finally {
            running = false
        }
    }
    val result = search
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)) {
        item(key = "status") {
            Column(Modifier.padding(bottom = 6.dp)) {
                if (local) {
                    val line = when {
                        localStatus.connected -> "Ищу с телефона как ${localStatus.username.orEmpty()}"
                        localStatus.connecting -> "Подключаюсь к Soulseek…"
                        localStatus.error != null -> "Soulseek: ${localStatus.error}"
                        else -> "Поиск и загрузка идут прямо с телефона"
                    }
                    Text(line, color = if (localStatus.error != null && !localStatus.connected) Danger else TextFaint, fontSize = 12.sp, fontFamily = MonoFont, modifier = Modifier.padding(bottom = 6.dp))
                }
                val message = error
                val summary = when {
                    message != null -> message
                    query.length < MIN_QUERY -> "Введи артиста и альбом — ищу папки у пользователей Soulseek."
                    result == null -> "Ищу в Soulseek…"
                    else -> "${if (result.complete) "Нашлось" else "Ищу… нашлось"} ${result.results.size} папок · ответили ${result.response_count}"
                }
                Text(summary, color = if (message != null) Danger else TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
            }
        }
        if (result != null) {
            items(result.results, key = { "${it.username}|${it.directory}" }) { candidate ->
                val key = "${candidate.username}|${candidate.directory}"
                CandidateCard(
                    candidate = candidate,
                    queued = key in queued,
                    expanded = expanded == key,
                    onToggle = { expanded = if (expanded == key) null else key },
                    onDownload = {
                        if (local) {
                            val files = LocalSoulseek.cachedFiles(candidate.username, candidate.directory)
                            PhoneDownloads.addSoulseek(candidate.username, candidate.directory, listOf(candidate.parent, candidate.name).filter { it.isNotBlank() }.joinToString(" — "), files)
                            queued = queued + key
                        } else {
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { Api.soulseekDownload(candidate.username, candidate.directory, null) }
                                    queued = queued + key
                                } catch (e: Exception) {
                                    error = e.message
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CandidateCard(candidate: SoulseekCandidate, queued: Boolean, expanded: Boolean, onToggle: () -> Unit, onDownload: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Elevated)
            .clickable(onClick = onToggle)
            .padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(candidate.name, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(
                        candidate.parent.ifBlank { null },
                        "${candidate.track_count} тр.",
                        formatBytes(candidate.size),
                        if (candidate.duration > 0) longDuration(candidate.duration) else null,
                    ).joinToString(" · "),
                    color = TextFaint,
                    fontSize = 12.sp,
                    fontFamily = MonoFont,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            RoundAction(if (queued) "check" else "download", accent = !queued, enabled = !queued, onClick = onDownload)
        }
        FlowRow(
            Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Tag(candidateQuality(candidate), candidate.format.lowercase() in losslessFormats)
            if (candidate.in_library) {
                Tag("уже есть", true)
            }
            Tag(if (candidate.free_slot) "слот свободен" else "очередь ${candidate.queue_length}", false, dim = !candidate.free_slot)
            Tag("${formatBytes(candidate.upload_speed.toLong())}/с", false, dim = true)
        }
        if (expanded) {
            Text(candidate.username, color = TextFaint, fontSize = 12.sp, fontFamily = MonoFont, modifier = Modifier.padding(top = 8.dp))
            candidate.tracks.forEachIndexed { index, track ->
                Text("${index + 1}. $track", color = TextFaint, fontSize = 12.sp, fontFamily = MonoFont, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun RoundAction(icon: String, accent: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier
            .size(44.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(if (accent && enabled) Accent else Surface1)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        PIcon(icon, 20.dp, if (accent && enabled) OnAccent else TextFaint)
    }
}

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
