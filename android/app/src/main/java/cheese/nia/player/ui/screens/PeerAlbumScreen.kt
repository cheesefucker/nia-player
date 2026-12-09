package cheese.nia.player.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cheese.nia.player.App
import cheese.nia.player.NavTarget
import cheese.nia.player.data.peers.Pairing
import cheese.nia.player.data.peers.PeerCatalog
import cheese.nia.player.data.peers.PeerSync
import cheese.nia.player.ui.library.NiaButton
import cheese.nia.player.player.PlayItem
import cheese.nia.player.ui.components.ErrorView
import cheese.nia.player.ui.components.LoadingView
import cheese.nia.player.ui.library.BackBar
import cheese.nia.player.ui.library.BackFrame
import cheese.nia.player.ui.library.DetailHeader
import cheese.nia.player.ui.library.PlayActions
import cheese.nia.player.ui.library.screenPadding
import cheese.nia.player.ui.library.trackItems
import cheese.nia.player.ui.nowplaying.PageBackdrop
import cheese.nia.player.ui.player.CoverTheme
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trf
import cheese.nia.player.i18n.trn
import java.util.Locale

private class PeerAlbumPage(
    val title: String,
    val artist: String,
    val cover: String?,
    val year: Int?,
    val items: List<PlayItem>,
    val duration: Double,
    val peerName: String,
    val peerUrl: String,
    val albumId: Long,
)

@Composable
fun PeerAlbumScreen(target: NavTarget.PeerAlbum) {
    var generation by remember { mutableIntStateOf(0) }
    val revision = PeerCatalog.revision.value
    var result by remember(target) { mutableStateOf<Result<PeerAlbumPage>?>(null) }
    LaunchedEffect(target, generation, revision) {
        val loaded = runCatching {
            val tracks = PeerCatalog.albumTracks(target.peerUrl, target.id)
            val first = tracks.firstOrNull()
            PeerAlbumPage(
                title = target.title.ifBlank { first?.album.orEmpty() },
                artist = target.artist.ifBlank { first?.artist.orEmpty() },
                cover = target.cover,
                year = target.year,
                items = tracks.map { PlayItem.fromPeer(it, target.peerUrl, target.peerName, target.cover) },
                duration = tracks.sumOf { it.duration ?: 0.0 },
                peerName = target.peerName,
                peerUrl = target.peerUrl,
                albumId = target.id,
            )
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
            page != null -> PeerAlbumContent(page)
            error != null -> BackFrame {
                ErrorView(error.message ?: tr("Альбом не найден")) { generation += 1 }
            }
            else -> BackFrame { LoadingView() }
        }
    }
}

@Composable
private fun PeerAlbumContent(page: PeerAlbumPage) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item(key = "bar") { BackBar() }
        item(key = "header") {
            DetailHeader(
                eyebrow = trf("С устройства «{}»", page.peerName),
                title = page.title,
                cover = page.cover,
                meta = { PeerAlbumMeta(page) },
                actions = {
                    PlayActions(page.items)
                    PeerCopyAction(page)
                },
            )
        }
        trackItems(page.items, keyPrefix = "peeralbum")
    }
}

@Composable
private fun PeerAlbumMeta(page: PeerAlbumPage) {
    Text(
        text = page.artist,
        color = TextPrimary,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        fontFamily = MonoFont,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(bottom = 4.dp),
    )
    val parts = listOfNotNull(
        page.year?.toString(),
        trn("{} треков", page.items.size),
        longDuration(page.duration),
        page.items.mapNotNull { it.format?.uppercase(Locale.ROOT) }.distinct().joinToString(", ").ifBlank { null },
    )
    Text(
        text = parts.joinToString(" · "),
        color = TextFaint,
        fontSize = 14.sp,
        fontFamily = MonoFont,
        textAlign = TextAlign.Center,
    )
}
@Composable
private fun PeerCopyAction(page: PeerAlbumPage) {
    Pairing.revision.intValue
    val peer = PeerCatalog.peerByUrl(page.peerUrl) ?: return
    val device = Pairing.device(peer.id)
    val busy = PeerSync.albumJobs[PeerSync.albumKey(page.peerUrl, page.albumId)] == true
    val state = PeerSync.states[peer.id.ifEmpty { peer.url }]
    var confirm by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (device?.receives("download") == true) {
            val label = when {
                busy && state?.running == true -> trf("Скачиваю {} / {}", state.done, state.total)
                busy -> tr("В очереди…")
                else -> tr("Скачать на телефон")
            }
            NiaButton(label, "download", enabled = !busy) {
                PeerSync.pullAlbum(peer, page.albumId)
            }
        }
        if (device?.receives("delete") == true) {
            if (confirm) {
                NiaButton(tr("Да, удалить"), "trash") {
                    confirm = false
                    PeerSync.deleteRemoteAlbum(peer, page.albumId)
                    android.widget.Toast.makeText(context, trf("Альбом удаляется с устройства {}", peer.name), android.widget.Toast.LENGTH_SHORT).show()
                    App.pop()
                }
            } else {
                NiaButton(tr("Удалить с устройства"), "trash", enabled = state?.running != true) { confirm = true }
            }
        }
    }
}
