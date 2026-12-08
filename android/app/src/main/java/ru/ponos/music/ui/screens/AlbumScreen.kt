package ru.ponos.music.ui.screens

import ru.ponos.music.ui.library.screenPadding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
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
import ru.ponos.music.data.sync.AlbumRemoval
import androidx.compose.runtime.Composable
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
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.api.AlbumDetail
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.Edition
import ru.ponos.music.player.PlayItem
import ru.ponos.music.ui.components.ErrorView
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.cover.rememberCoverLines
import ru.ponos.music.ui.library.AlbumCard
import ru.ponos.music.ui.library.AlbumEntry
import ru.ponos.music.ui.library.BackBar
import ru.ponos.music.ui.library.BackFrame
import ru.ponos.music.ui.library.Chip
import ru.ponos.music.ui.library.DetailHeader
import ru.ponos.music.ui.library.PlayActions
import ru.ponos.music.ui.library.SectionTitle
import ru.ponos.music.ui.library.trackItems
import ru.ponos.music.ui.nowplaying.PageBackdrop
import ru.ponos.music.ui.player.CoverTheme
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary
import java.util.Locale
import ru.ponos.music.i18n.tr
import ru.ponos.music.i18n.trf
import ru.ponos.music.i18n.trn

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
    val local: Boolean = false,
    val remoteTrackIds: List<Long> = emptyList(),
    val localAlbumId: Long? = null,
    val remoteAlbumId: Long? = null,
)

@Composable
fun AlbumScreen(target: NavTarget.Album) {
    var generation by remember { mutableIntStateOf(0) }
    val changed = ru.ponos.music.data.sync.AlbumDownloads.changed.intValue
    var result by remember(target) { mutableStateOf<Result<AlbumPage>?>(null) }
    LaunchedEffect(target, generation, changed) {
        val loaded = runCatching {
            withContext(Dispatchers.IO) {
                if (target.local) loadLocal(target) else loadRemote(target)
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
                                        App.navigate(NavTarget.Album(id = edition.id, title = edition.title, artist = "", cover = null, local = page.local))
                                    }
                                }
                            }
                        }
                    }
                } else {
                    null
                },
                actions = {
                    PlayActions(page.items)
                    PhoneCopyActions(page)
                    page.localAlbumId?.let { SendToDeviceAction(it) }
                    DeleteAlbumAction(page, onReload)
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
private fun PhoneCopyActions(page: AlbumPage) {
    if (page.local || page.remoteTrackIds.isEmpty()) {
        return
    }
    val changed = ru.ponos.music.data.sync.AlbumDownloads.changed.intValue
    val state = ru.ponos.music.data.sync.AlbumDownloads.states[page.currentId]
    val onPhone by produceState(-1, page.currentId, changed) {
        value = withContext(Dispatchers.IO) { App.db.downloadedPcTracks(page.remoteTrackIds).size }
    }
    val total = page.remoteTrackIds.size
    val progress = state?.progress
    when {
        state != null && state.error == null -> {
            val label = if (progress == null) tr("В очереди…") else trf("Скачиваю {} / {}", progress.current, progress.total)
            ru.ponos.music.ui.library.PonosButton(label, "download", enabled = false) {}
        }
        onPhone < 0 -> {}
        onPhone >= total -> {
            ru.ponos.music.ui.library.PonosButton(tr("На телефоне"), "check", enabled = false) {}
        }
        else -> {
            val label = if (onPhone > 0) trf("Докачать на телефон ({} из {})", onPhone, total) else tr("Скачать на телефон")
            ru.ponos.music.ui.library.PonosButton(label, "download") {
                ru.ponos.music.data.sync.AlbumDownloads.download(page.currentId)
            }
        }
    }
    val error = state?.error
    if (error != null) {
        Text(error, color = ru.ponos.music.ui.theme.Danger, fontSize = 13.sp, fontFamily = MonoFont)
    }
}

@Composable
private fun SendToDeviceAction(albumId: Long) {
    ru.ponos.music.data.peers.PeerCatalog.revision.value
    ru.ponos.music.data.peers.Pairing.revision.intValue
    var open by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val targets = ru.ponos.music.data.peers.PeerCatalog.peers.toList().filter { ru.ponos.music.data.peers.Pairing.device(it.id)?.receives("upload") == true }
    if (targets.isEmpty()) {
        return
    }
    ru.ponos.music.ui.library.PonosButton(tr("Отправить на устройство"), "peer") { open = true }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            containerColor = ru.ponos.music.ui.theme.Elevated,
            title = { Text(tr("Отправить на устройство"), color = TextPrimary, fontFamily = MonoFont, fontSize = 18.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (peer in targets) {
                        ru.ponos.music.ui.library.PonosButton(peer.name, "peer", modifier = Modifier.fillMaxWidth()) {
                            open = false
                            ru.ponos.music.data.peers.PeerSync.pushAlbum(peer, albumId)
                            android.widget.Toast.makeText(context, trf("Альбом отправляется на {} — прогресс на странице «Устройства».", peer.name), android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text(tr("Отмена"), color = TextPrimary, fontFamily = MonoFont) } },
        )
    }
}

@Composable
private fun DeleteAlbumAction(page: AlbumPage, onReload: () -> Unit) {
    val changed = ru.ponos.music.data.sync.AlbumDownloads.changed.intValue
    val online by ru.ponos.music.data.ServerStatus.online
    val phoneCount by produceState(0, page.currentId, page.localAlbumId, changed) {
        value = withContext(Dispatchers.IO) { AlbumRemoval.phoneTrackCount(page.localAlbumId, page.remoteTrackIds) }
    }
    val onPc = page.remoteAlbumId != null
    val pcReachable = onPc && online
    if (phoneCount == 0 && !pcReachable) {
        return
    }
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun remove(fromPhone: Boolean, fromPc: Boolean) {
        dialog = false
        busy = true
        error = null
        scope.launch {
            try {
                var failed = 0
                if (fromPhone) {
                    failed = AlbumRemoval.removeFromPhone(page.localAlbumId, page.remoteTrackIds).failed
                }
                val remote = page.remoteAlbumId
                if (fromPc && remote != null) {
                    AlbumRemoval.removeFromPc(remote)
                }
                busy = false
                if (failed > 0) {
                    error = trf("Не удалось удалить файлов: {}", failed)
                    onReload()
                } else if ((fromPhone && page.local) || (fromPc && !page.local) || (fromPhone && fromPc)) {
                    App.pop()
                } else {
                    onReload()
                }
            } catch (e: Exception) {
                busy = false
                error = trf("Ошибка: {}", e.message)
            }
        }
    }

    ru.ponos.music.ui.library.PonosButton(if (busy) tr("Удаляю…") else tr("Удалить"), "trash", enabled = !busy) { dialog = true }
    val message = error
    if (message != null) {
        Text(message, color = ru.ponos.music.ui.theme.Danger, fontSize = 13.sp, fontFamily = MonoFont)
    }
    if (dialog) {
        AlertDialog(
            onDismissRequest = { dialog = false },
            containerColor = ru.ponos.music.ui.theme.Elevated,
            title = { Text(trf("Удалить «{}»?", page.title), color = TextPrimary, fontFamily = MonoFont, fontSize = 18.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val where = buildList {
                        if (phoneCount > 0) {
                            add(trn("на телефоне: {} треков", phoneCount))
                        }
                        if (onPc) {
                            add(if (online) tr("на ПК") else tr("на ПК (не подключён)"))
                        }
                    }
                    Text(trf("Альбом есть {}. Файлы удаляются насовсем.", where.joinToString(", ")), color = TextFaint, fontFamily = MonoFont, fontSize = 14.sp)
                    if (phoneCount > 0) {
                        ru.ponos.music.ui.library.PonosButton(tr("Удалить с телефона"), "phone", modifier = Modifier.fillMaxWidth()) { remove(fromPhone = true, fromPc = false) }
                    }
                    if (pcReachable) {
                        ru.ponos.music.ui.library.PonosButton(tr("Удалить с ПК"), "pc", modifier = Modifier.fillMaxWidth()) { remove(fromPhone = false, fromPc = true) }
                    }
                    if (phoneCount > 0 && pcReachable) {
                        ru.ponos.music.ui.library.PonosButton(tr("Удалить отовсюду"), "trash", modifier = Modifier.fillMaxWidth()) { remove(fromPhone = true, fromPc = true) }
                    }
                }
            },
            confirmButton = {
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
            artists.map { (id, name) -> NavTarget.Artist(id = id, name = name, local = true) to name }
        },
        cover = cover,
        year = target.year ?: first?.year,
        items = tracks.map { PlayItem.fromLocal(it) },
        duration = tracks.sumOf { it.duration },
        editions = App.db.localEditions(target.id),
        currentId = target.id,
        more = more,
        moreArtist = artists.firstOrNull()?.second,
        local = true,
        localAlbumId = target.id,
        remoteAlbumId = App.db.localAlbums().firstOrNull { it.id == target.id }?.let { AlbumRemoval.remoteAlbumFor(it.artist, it.title) },
    )
}

private fun loadRemote(target: NavTarget.Album): AlbumPage {
    val detail: AlbumDetail = Api.albumDetail(target.id)
    val artistId = detail.artists.firstOrNull()?.id ?: detail.artist_id
    val artist = if (artistId != null) {
        try {
            Api.artistDetail(artistId)
        } catch (e: Exception) {
            null
        }
    } else {
        null
    }
    return AlbumPage(
        title = detail.title,
        artists = if (detail.artists.isEmpty()) {
            listOf(null to detail.artist)
        } else {
            detail.artists.map { NavTarget.Artist(id = it.id, name = it.name) to it.name }
        },
        cover = if (detail.has_cover == 1) Api.albumCoverUrl(detail.id) else target.cover,
        year = detail.year,
        items = App.toPlayItems(detail.tracks),
        duration = detail.duration,
        editions = detail.editions,
        currentId = detail.id,
        more = artist?.albums?.filter { it.id != detail.id }?.map { AlbumEntry.fromRemote(it) } ?: emptyList(),
        moreArtist = artist?.name,
        remoteTrackIds = detail.tracks.filter { it.source == null && it.video_id == null }.map { it.id },
        localAlbumId = AlbumRemoval.localAlbumFor(detail.artist, detail.title),
        remoteAlbumId = detail.id,
    )
}
