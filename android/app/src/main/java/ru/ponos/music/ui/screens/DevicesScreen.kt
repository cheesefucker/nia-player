package ru.ponos.music.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.ServerDiscovery
import ru.ponos.music.data.peers.PeerCatalog
import ru.ponos.music.data.peers.PeerSync
import ru.ponos.music.i18n.tr
import ru.ponos.music.i18n.trf
import ru.ponos.music.i18n.trn
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.library.AlbumEntry
import ru.ponos.music.ui.library.PonosButton
import ru.ponos.music.ui.library.screenPadding
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.Danger
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.OnAccent
import ru.ponos.music.ui.theme.Surface1
import ru.ponos.music.ui.theme.TextPrimary
import java.text.DateFormat
import java.util.Date

@Composable
fun DevicesScreen() {
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    PeerCatalog.revision.value
    val peers = PeerCatalog.peers.toList()

    fun refresh() {
        if (refreshing) {
            return
        }
        refreshing = true
        scope.launch {
            PeerCatalog.refresh(force = true)
            refreshing = false
        }
    }

    LaunchedEffect(Unit) { refresh() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item(key = "title") { PageTitle(tr("Устройства"), peers.size, back = true) }
        item(key = "intro") {
            Box(Modifier.padding(horizontal = 16.dp)) {
                Muted(tr("Устройства с ponos в одной локальной сети объединяются в общую сеть: их библиотеки видны в поиске и альбомах, чужие треки играют напрямую, а синхронизация копирует недостающие треки к себе."))
            }
        }
        item(key = "self") { ThisDeviceCard() }
        item(key = "actions") {
            FlowRow(
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PonosButton(if (refreshing) tr("Ищу…") else tr("Найти устройства"), "search", enabled = !refreshing) { refresh() }
            }
        }
        if (peers.isEmpty()) {
            item(key = "empty") {
                SettingsCard("") {
                    if (refreshing) {
                        LoadingView(Modifier.padding(vertical = 16.dp))
                    } else {
                        val subnets = ServerDiscovery.localSubnets().joinToString { "$it.*" }.ifEmpty { tr("(нет Wi-Fi)") }
                        Muted(trf("Устройств не найдено. Проверь, что устройства в той же сети и раздают библиотеку: {}", subnets))
                    }
                }
            }
        } else {
            items(peers, key = { "peer:" + it.id.ifEmpty { it.url } }) { peer -> PeerCard(peer) }
        }
    }
}

@Composable
private fun ThisDeviceCard() {
    var sharing by remember { mutableStateOf(AppSettings.shareLibrary) }
    val address = remember(sharing) { ServerDiscovery.localAddress() }
    SettingsCard(tr("Это устройство")) {
        Text(android.os.Build.MODEL ?: "android", color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
        val details = listOfNotNull(
            if (sharing && address != null && App.peerServer.isRunning) "http://$address:${App.peerServer.port}" else null,
            "id " + AppSettings.deviceId.take(8),
        )
        Muted(details.joinToString(" · "))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("Раздавать библиотеку этого телефона"), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
                Muted(tr("Другие устройства в сети увидят альбомы телефона и будут играть их напрямую."))
            }
            PonosSwitch(sharing) {
                sharing = it
                AppSettings.shareLibrary = it
                if (it) {
                    App.startPeerSharing()
                } else {
                    App.stopPeerSharing()
                }
            }
        }
    }
}

@Composable
private fun PeerCard(peer: ServerDiscovery.FoundPeer) {
    val key = peer.id.ifEmpty { peer.url }
    var enabled by remember(key) { mutableStateOf(PeerSync.isEnabled(peer.id)) }
    val state = PeerSync.states[key]
    val albums = PeerCatalog.albumsOf(peer.url)
    val tracks = PeerCatalog.trackCount(peer.url)
    SettingsCard("") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val online = tracks != null
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (online) Accent else Danger))
            Spacer(Modifier.width(8.dp))
            Text(peer.name.ifBlank { tr("Без имени") }, color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
        }
        val meta = listOfNotNull(
            peer.url,
            tracks?.let { trn("{} треков", it) },
            if (tracks != null) trn("{} альбомов", albums.size) else null,
        )
        Muted(meta.joinToString(" · "))
        if (tracks == null) {
            Muted(tr("Каталог устройства недоступен"), Danger)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("Синхронизация"), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
                Muted(tr("Скачивать на телефон треки этого устройства, которых здесь нет. Удалённые на телефоне треки повторно не скачиваются."))
            }
            PonosSwitch(enabled) {
                enabled = it
                PeerSync.setEnabled(peer, it)
            }
        }
        when {
            state?.running == true -> {
                val fraction = if (state.total > 0) state.done.toFloat() / state.total else 0f
                Text(
                    trf("Скачиваю «{}» — {} из {}", state.current, minOf(state.done + 1, state.total), state.total),
                    color = Accent,
                    fontSize = 13.sp,
                    fontFamily = MonoFont,
                )
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth(),
                    color = Accent,
                    trackColor = Surface1,
                )
            }
            state != null && state.lastSync > 0 -> {
                val parts = mutableListOf(trf("Последняя синхронизация: {}", DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(state.lastSync))))
                if (state.downloaded > 0) {
                    parts.add(trn("скачано {} треков", state.downloaded))
                }
                Muted(parts.joinToString(" · "))
            }
        }
        val error = state?.lastError
        if (state?.running != true && error != null) {
            Muted(if (state.errors > 1) trf("Ошибок: {}. Последняя: {}", state.errors, error) else error, Danger)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PonosButton(tr("Библиотека устройства"), "albums", enabled = tracks != null) {
                App.navigate(NavTarget.PeerLibrary(peer.id, peer.name, peer.url))
            }
            val running = state?.running == true
            PonosButton(if (running) tr("Синхронизируется…") else tr("Синхронизировать сейчас"), "download", enabled = tracks != null && !running) {
                PeerSync.sync(peer)
            }
        }
    }
}

@Composable
private fun PonosSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        colors = SwitchDefaults.colors(
            checkedTrackColor = Accent,
            checkedThumbColor = OnAccent,
            uncheckedTrackColor = Surface1,
        ),
    )
}

@Composable
fun PeerLibraryScreen(target: NavTarget.PeerLibrary) {
    PeerCatalog.revision.value
    val albums = PeerCatalog.albumsOf(target.peerUrl)
    val loaded = PeerCatalog.trackCount(target.peerUrl) != null
    val peer = PeerCatalog.peerByUrl(target.peerUrl)
    val running = peer != null && PeerSync.states[peer.id.ifEmpty { peer.url }]?.running == true
    LaunchedEffect(target) {
        if (!loaded) {
            PeerCatalog.refresh(force = true)
        }
    }
    val entries = remember(albums) { albums.map { AlbumEntry.fromPeer(it) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item(key = "title") { PageTitle(target.peerName.ifBlank { tr("Без имени") }, if (loaded) entries.size else null, back = true) }
        item(key = "meta") {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Muted(trf("Библиотека устройства {} · {}", target.peerName, target.peerUrl))
                Spacer(Modifier.height(10.dp))
                if (peer != null && entries.isNotEmpty()) {
                    PonosButton(if (running) tr("Синхронизируется…") else tr("Скачать всё на телефон"), "download", enabled = !running) {
                        PeerSync.sync(peer)
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
        when {
            !loaded -> item(key = "loading") { LoadingView(Modifier.padding(vertical = 48.dp)) }
            entries.isEmpty() -> item(key = "empty") { Box(Modifier.padding(16.dp)) { Muted(tr("На устройстве нет альбомов")) } }
            else -> albumRows(entries, "peerlib")
        }
    }
}
