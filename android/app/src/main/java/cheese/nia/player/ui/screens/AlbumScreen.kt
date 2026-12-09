package cheese.nia.player.ui.screens

import cheese.nia.player.ui.library.screenPadding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import cheese.nia.player.data.local.AlbumRemoval
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import cheese.nia.player.App
import cheese.nia.player.NavTarget
import cheese.nia.player.data.api.Edition
import cheese.nia.player.player.PlayItem
import cheese.nia.player.ui.components.ErrorView
import cheese.nia.player.ui.components.LoadingView
import cheese.nia.player.ui.cover.rememberCoverLines
import cheese.nia.player.ui.library.AlbumCard
import cheese.nia.player.ui.library.AlbumEntry
import cheese.nia.player.ui.library.BackBar
import cheese.nia.player.ui.library.BackFrame
import cheese.nia.player.ui.library.Chip
import cheese.nia.player.ui.library.DetailHeader
import cheese.nia.player.ui.library.PlayActions
import cheese.nia.player.ui.library.ActionTile
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import cheese.nia.player.ui.library.SectionTitle
import cheese.nia.player.ui.library.trackItems
import cheese.nia.player.ui.nowplaying.PageBackdrop
import cheese.nia.player.ui.player.CoverTheme
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary
import java.util.Locale
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trf
import cheese.nia.player.i18n.trn

private class AlbumPage(
    val title: String,
    val artists: List<Pair<NavTarget?, String>>,
    val cover: String?,
    val year: Int?,
    val items: List<PlayItem>,
    val duration: Double,
    val editions: List<Edition>,
    val currentId: Long,
    val more: List<AlbumEntry>,
    val moreArtist: String?,
    val localAlbumId: Long,
)

@Composable
fun AlbumScreen(target: NavTarget.Album) {
    var generation by remember { mutableIntStateOf(0) }
    var result by remember(target) { mutableStateOf<Result<AlbumPage>?>(null) }
    LaunchedEffect(target, generation) {
        val loaded = runCatching {
            withContext(Dispatchers.IO) {
                loadLocal(target)
            }
        }
        if (loaded.isSuccess || result?.isSuccess != true) {
            result = loaded
        }
    }
    CoverTheme(result?.getOrNull()?.cover ?: target.cover, App.THEME_PRIORITY_PAGE)
    Box(Modifier.fillMaxSize()) {
        PageBackdrop(result?.getOrNull()?.cover ?: target.cover)
        val page = result?.getOrNull()
        val error = result?.exceptionOrNull()
        when {
            page != null -> AlbumContent(page) { generation += 1 }
            error != null -> BackFrame {
                ErrorView(error.message ?: tr("Альбом не найден")) { generation += 1 }
            }
            else -> BackFrame { LoadingView() }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlbumContent(page: AlbumPage, onReload: () -> Unit) {
    val lines = rememberCoverLines(page.cover)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item(key = "bar") { BackBar() }
        item(key = "header") {
            DetailHeader(
                eyebrow = tr("Альбом"),
                title = page.title,
                cover = page.cover,
                meta = { AlbumMeta(page) },
                extra = if (page.editions.size > 1) {
                    {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (edition in page.editions) {
                                Chip(editionLabel(edition), edition.id == page.currentId) {
                                    if (edition.id != page.currentId) {
                                        App.navigate(NavTarget.Album(id = edition.id, title = edition.title, artist = "", cover = null))
                                    }
                                }
                            }
                        }
                    }
                } else {
                    null
                },
                actions = {
                    PlayActions(page.items) {
                        ShareAlbumAction(page.localAlbumId)
                        SendToDeviceAction(page.localAlbumId, page.title)
                        DeleteAlbumAction(page, onReload)
                    }
                },
            )
        }
        trackItems(page.items, keyPrefix = "album")
        if (page.more.isNotEmpty()) {
            item(key = "more-title") {
                SectionTitle(trf("Ещё от {}", page.moreArtist.orEmpty()))
            }
            item(key = "more") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(page.more, key = { it.key }) { album ->
                        AlbumCard(album, showArtist = false, remap = lines?.centers, modifier = Modifier.width(148.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlbumMeta(page: AlbumPage) {
    val parts = listOfNotNull(
        page.year?.toString(),
        trn("{} треков", page.items.size),
        longDuration(page.duration),
        page.items.mapNotNull { it.format?.uppercase(Locale.ROOT) }.distinct().joinToString(", ").ifBlank { null },
    )
    FlowRow(horizontalArrangement = Arrangement.Center, modifier = Modifier.padding(bottom = 4.dp)) {
        page.artists.forEachIndexed { index, (target, name) ->
            val separator = when {
                index == 0 -> ""
                index == page.artists.size - 1 -> " & "
                else -> ", "
            }
            Text(
                text = separator + name,
                color = TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = MonoFont,
                modifier = if (target != null) Modifier.clickable { App.navigate(target) } else Modifier,
            )
        }
    }
    Text(
        text = parts.joinToString(" · "),
        color = TextFaint,
        fontSize = 14.sp,
        fontFamily = MonoFont,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.ShareAlbumAction(albumId: Long) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val packing by cheese.nia.player.data.share.LibraryShare.packingAlbum.collectAsState()
    val busy = packing == albumId
    ActionTile("share", if (busy) tr("Упаковываю…") else tr("Поделиться"), enabled = packing == null) {
        cheese.nia.player.data.share.LibraryShare.shareAlbum(context, albumId)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.SendToDeviceAction(albumId: Long, title: String) {
    cheese.nia.player.data.peers.PeerCatalog.revision.value
    cheese.nia.player.data.peers.Pairing.revision.intValue
    var open by remember { mutableStateOf(false) }
    if (cheese.nia.player.data.peers.Pairing.devices().isEmpty()) {
        return
    }
    ActionTile("upload", tr("На устройство")) { open = true }
    if (open) {
        SendToDeviceDialog(albumId, title) { open = false }
    }
}

/** Попап выбора устройства: все спаренные устройства со статусом; отправить можно на те, что в сети и разрешают добавлять. */
@Composable
private fun SendToDeviceDialog(albumId: Long, title: String, onClose: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var sent by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(sent) {
        if (sent != null) {
            kotlinx.coroutines.delay(900)
            onClose()
        }
    }
    NiaDialog(onDismiss = onClose) {
        DialogHeader(tr("Отправить на устройство"), title, false, icon = "upload")
        for (device in cheese.nia.player.data.peers.Pairing.devices()) {
            val peer = cheese.nia.player.data.peers.PeerCatalog.peerById(device.id)
            val ready = peer != null && device.receives("upload")
            val status = when {
                peer == null -> tr("не в сети")
                !device.receives("upload") -> tr("не разрешает добавлять")
                else -> tr("в сети")
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .alpha(if (ready) 1f else 0.55f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(cheese.nia.player.ui.theme.Surface1.copy(alpha = 0.6f))
                    .clickable(enabled = ready && sent == null) {
                        cheese.nia.player.data.peers.PeerSync.pushAlbum(peer!!, albumId)
                        android.widget.Toast.makeText(context, trf("Альбом отправляется на {} — прогресс на странице «Устройства».", device.name), android.widget.Toast.LENGTH_SHORT).show()
                        sent = device.id
                    }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DeviceAvatar(40.dp, "peer", peer != null)
                Column(Modifier.weight(1f)) {
                    Text(device.name, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont, maxLines = 1)
                    Text(status, color = if (ready) cheese.nia.player.ui.theme.Accent else TextFaint, fontSize = 12.sp, fontFamily = MonoFont)
                }
                androidx.compose.animation.AnimatedContent(targetState = sent == device.id, label = "sent") { done ->
                    Box(
                        Modifier.size(36.dp).clip(CircleShape).background(if (done) cheese.nia.player.ui.theme.Accent else cheese.nia.player.ui.theme.Accent.copy(alpha = if (ready) 0.16f else 0f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        cheese.nia.player.ui.components.PIcon(
                            if (done) "check" else "upload",
                            18.dp,
                            if (done) cheese.nia.player.ui.theme.OnAccent else if (ready) cheese.nia.player.ui.theme.Accent else TextFaint,
                        )
                    }
                }
            }
        }
        cheese.nia.player.ui.library.NiaButton(tr("Закрыть"), "close", modifier = Modifier.fillMaxWidth()) { onClose() }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.DeleteAlbumAction(page: AlbumPage, onReload: () -> Unit) {
    val phoneCount by produceState(0, page.currentId) {
        value = withContext(Dispatchers.IO) { AlbumRemoval.phoneTrackCount(page.localAlbumId) }
    }
    if (phoneCount == 0) {
        return
    }
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun remove() {
        dialog = false
        busy = true
        error = null
        scope.launch {
            try {
                val failed = AlbumRemoval.removeFromPhone(page.localAlbumId).failed
                busy = false
                if (failed > 0) {
                    error = trf("Не удалось удалить файлов: {}", failed)
                    onReload()
                } else {
                    App.pop()
                }
            } catch (e: Exception) {
                busy = false
                error = trf("Ошибка: {}", e.message)
            }
        }
    }

    ActionTile("trash", if (busy) tr("Удаляю…") else tr("Удалить"), enabled = !busy) { dialog = true }
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(error) {
        val message = error ?: return@LaunchedEffect
        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
        error = null
    }
    if (dialog) {
        AlertDialog(
            onDismissRequest = { dialog = false },
            containerColor = cheese.nia.player.ui.theme.Elevated,
            title = { Text(trf("Удалить «{}»?", page.title), color = TextPrimary, fontFamily = MonoFont, fontSize = 18.sp) },
            text = {
                Text(trn("{} треков удалятся с устройства насовсем.", phoneCount), color = TextFaint, fontFamily = MonoFont, fontSize = 14.sp)
            },
            confirmButton = {
                TextButton(onClick = { remove() }) {
                    Text(tr("Удалить"), color = cheese.nia.player.ui.theme.Danger, fontFamily = MonoFont)
                }
            },
            dismissButton = {
                TextButton(onClick = { dialog = false }) {
                    Text(tr("Отмена"), color = TextPrimary, fontFamily = MonoFont)
                }
            },
        )
    }
}

fun longDuration(seconds: Double): String {
    val hours = (seconds / 3600).toInt()
    val minutes = Math.round((seconds % 3600) / 60).toInt()
    return if (hours > 0) trf("{} ч {} мин", hours, minutes) else trf("{} мин", minutes)
}

private fun editionLabel(edition: Edition): String {
    val parts = ArrayList<String>()
    val suffix = Regex("[(\\[]([^)\\]]+)[)\\]]\\s*$").find(edition.title)
    if (suffix != null) {
        parts.add(suffix.groupValues[1])
    }
    parts.add(edition.formats ?: "?")
    val depth = edition.bit_depth
    if (depth != null && depth > 16) {
        parts.add("$depth/${Math.round((edition.sample_rate ?: 44100) / 1000.0)}")
    }
    parts.add(trf("{} тр.", edition.track_count))
    return parts.joinToString(" · ")
}

private fun loadLocal(target: NavTarget.Album): AlbumPage {
    val tracks = App.db.localTracksByAlbum(target.id)
    val artists = App.db.albumArtists(target.id)
    val first = tracks.firstOrNull()
    val cover = App.db.albumCover(target.id) ?: target.cover ?: first?.coverPath
    val artistId = artists.firstOrNull()?.first
    val more = if (artistId != null) {
        App.db.localAlbumsByArtist(artistId, false).filter { it.id != target.id }.map { AlbumEntry.fromLocal(it) }
    } else {
        emptyList()
    }
    return AlbumPage(
        title = target.title.ifBlank { first?.album.orEmpty() },
        artists = if (artists.isEmpty()) {
            listOf(null to (target.artist.ifBlank { first?.artist.orEmpty() }))
        } else {
            artists.map { (id, name) -> NavTarget.Artist(id = id, name = name) to name }
        },
        cover = cover,
        year = target.year ?: first?.year,
        items = tracks.map { PlayItem.fromLocal(it) },
        duration = tracks.sumOf { it.duration },
        editions = App.db.localEditions(target.id),
        currentId = target.id,
        more = more,
        moreArtist = artists.firstOrNull()?.second,
        localAlbumId = target.id,
    )
}
