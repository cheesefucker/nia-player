package cheese.nia.player.ui.search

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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import kotlinx.coroutines.withContext
import cheese.nia.player.App
import cheese.nia.player.data.db.LibraryBuilder
import cheese.nia.player.ui.library.LibraryData
import cheese.nia.player.data.api.SoulseekCandidate
import cheese.nia.player.data.api.SoulseekSearchResponse
import cheese.nia.player.data.local.LocalSoulseek
import cheese.nia.player.data.local.PhoneDownloads
import cheese.nia.player.ui.components.PIcon
import cheese.nia.player.ui.components.formatBytes
import cheese.nia.player.ui.screens.Tag
import cheese.nia.player.ui.screens.longDuration
import cheese.nia.player.ui.theme.Accent
import cheese.nia.player.ui.theme.Danger
import cheese.nia.player.ui.theme.Elevated
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.OnAccent
import cheese.nia.player.ui.theme.Surface1
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trf

private const val SEARCH_DELAY_MS = 900L
private const val POLL_MS = 1500L
private const val POLLS = 20
private const val MIN_QUERY = 3

private val TITLE_SEPARATOR = Regex("\\s+-\\s+")
private val YEAR_PREFIX = Regex("^\\s*[(\\[]?\\d{4}[)\\]]?\\s*[-.]?\\s*")

private val losslessFormats = setOf("flac", "wav", "ape", "wv", "alac", "aiff")

private object LastSearch {
    var query: String? = null
    var result: SoulseekSearchResponse? = null
}

@Composable
fun SoulseekSearch(query: String, active: Boolean) {
    var search by remember { mutableStateOf(if (LastSearch.query == query) LastSearch.result else null) }
    var running by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var queued by remember { mutableStateOf(setOf<String>()) }
    var expanded by remember { mutableStateOf<String?>(null) }
    val localStatus by LocalSoulseek.status.collectAsState()
    val libraryTick by App.libraryTick
    val library by produceState(emptyList<Pair<String, String>>(), libraryTick) {
        value = withContext(Dispatchers.Default) {
            LibraryData.albums().map { LibraryBuilder.albumBaseKey(it.title) to LibraryBuilder.compact(it.artist) }
        }
    }
    LaunchedEffect(query, active) {
        val cached = LastSearch.result
        if (LastSearch.query == query && cached != null && cached.complete) {
            search = cached
            return@LaunchedEffect
        }
        search = null
        error = null
        expanded = null
        running = false
        if (query.length < MIN_QUERY || !active) {
            return@LaunchedEffect
        }
        delay(SEARCH_DELAY_MS)
        running = true
        try {
            val token = LocalSoulseek.search(query)
            for (poll in 0 until POLLS) {
                delay(POLL_MS)
                val result = LocalSoulseek.results(token)
                search = result
                LastSearch.query = query
                LastSearch.result = result
                if (result.complete) {
                    break
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: tr("ошибка")
        } finally {
            running = false
        }
    }
    val result = search
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)) {
        item(key = "status") {
            Column(Modifier.padding(bottom = 6.dp)) {
                if (localStatus.error != null && !localStatus.connected) {
                    Text("Soulseek: ${localStatus.error}", color = Danger, fontSize = 12.sp, fontFamily = MonoFont, modifier = Modifier.padding(bottom = 6.dp))
                }
                val message = error
                val summary = when {
                    message != null -> message
                    query.length < MIN_QUERY -> tr("Введи артиста и альбом — ищу папки у пользователей Soulseek.")
                    result == null -> tr("Ищу в Soulseek…")
                    result.complete -> trf(tr("Нашлось {} папок · ответили {}"), result.results.size, result.response_count)
                    else -> trf(tr("Ищу… нашлось {} папок · ответили {}"), result.results.size, result.response_count)
                }
                Text(summary, color = if (message != null) Danger else TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
            }
        }
        if (result != null) {
            items(result.results, key = { "${it.username}|${it.directory}" }) { candidate ->
                val key = "${candidate.username}|${candidate.directory}"
                CandidateCard(
                    candidate = candidate,
                    inLibrary = candidate.in_library || inLibrary(candidate, library),
                    queued = key in queued,
                    expanded = expanded == key,
                    onToggle = { expanded = if (expanded == key) null else key },
                    onDownload = {
                        val files = LocalSoulseek.cachedFiles(candidate.username, candidate.directory)
                        PhoneDownloads.addSoulseek(candidate.username, candidate.directory, listOf(candidate.parent, candidate.name).filter { it.isNotBlank() }.joinToString(" — "), files)
                        queued = queued + key
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CandidateCard(candidate: SoulseekCandidate, inLibrary: Boolean, queued: Boolean, expanded: Boolean, onToggle: () -> Unit, onDownload: () -> Unit) {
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
                        trf("{} тр.", candidate.track_count),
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
            if (inLibrary) {
                Tag(tr("уже есть"), true)
            }
            Tag(if (candidate.free_slot) tr("слот свободен") else trf("очередь {}", candidate.queue_length), false, dim = !candidate.free_slot)
            Tag(trf("{}/с", formatBytes(candidate.upload_speed.toLong())), false, dim = true)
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

private fun inLibrary(candidate: SoulseekCandidate, library: List<Pair<String, String>>): Boolean {
    val titlePart = candidate.name.split(TITLE_SEPARATOR).last()
    val base = LibraryBuilder.albumBaseKey(YEAR_PREFIX.replace(titlePart, ""))
    val path = LibraryBuilder.compact(candidate.directory)
    return library.any { (albumKey, artist) -> base == albumKey && artist.isNotEmpty() && path.contains(artist) }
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
