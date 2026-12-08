package ru.ponos.music.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.material3.LinearProgressIndicator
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
import ru.ponos.music.data.peers.Pairing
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
import ru.ponos.music.ui.theme.Surface1
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary
import java.text.DateFormat
import java.util.Date

@Composable
fun DevicesScreen() {
    val scope = rememberCoroutineScope()
    PeerCatalog.revision.value
    Pairing.revision.intValue
    val refreshing = PeerCatalog.searching.value
    val devices = Pairing.devices()
    val nearby = PeerCatalog.nearby.toList()
    var dialog by remember { mutableStateOf<Pair<String, String>?>(null) }
    var manual by remember { mutableStateOf("") }

    fun refresh() {
        if (refreshing) {
            return
        }
        scope.launch { PeerCatalog.refresh(force = true) }
    }

    LaunchedEffect(Unit) { refresh() }

    dialog?.let { (name, url) -> OutgoingPairingDialog(name, url) { dialog = null } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item(key = "title") { PageTitle(tr("Устройства"), devices.size, back = true) }
        item(key = "intro") {
            Box(Modifier.padding(horizontal = 16.dp)) {
                Muted(tr("Спаренные устройства объединяются в общую сеть: их библиотеки видны в поиске и альбомах, треки играют напрямую, а синхронизация копирует недостающие треки к себе. Спаривать можно и свои устройства, и устройства друзей — каждому выдаются свои права."))
            }
        }
        item(key = "self") { ThisDeviceCard() }
        item(key = "actions") {
            FlowRow(
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PonosButton(if (refreshing) tr("Ищу…") else tr("Найти устройства"), "search", accent = true, enabled = !refreshing) { refresh() }
            }
        }
        item(key = "paired-title") { SectionTitle(tr("Спаренные устройства")) }
        if (devices.isEmpty()) {
            item(key = "paired-empty") {
                Box(Modifier.padding(horizontal = 16.dp)) {
                    Muted(tr("Пока нет спаренных устройств. Нажмите «Найти устройства», чтобы подключить своё устройство или устройство друга."))
                }
            }
        } else {
            items(devices, key = { "device:" + it.id }) { device -> DeviceCard(device) }
        }
        item(key = "nearby-title") { SectionTitle(tr("Рядом")) }
        if (nearby.isEmpty()) {
            item(key = "nearby-empty") {
                Box(Modifier.padding(horizontal = 16.dp)) {
                    if (refreshing) {
                        LoadingView(Modifier.padding(vertical = 16.dp))
                    } else {
                        val subnets = ServerDiscovery.localSubnets().joinToString { "$it.*" }.ifEmpty { tr("(нет Wi-Fi)") }
                        Muted(trf("Новых устройств в сети не найдено. На другом устройстве должен быть запущен ponos с включённым участием в сети. Сеть: {}", subnets))
                    }
                }
            }
        } else {
            items(nearby, key = { "nearby:" + it.url }) { peer ->
                val pairable = !peer.id.startsWith("http")
                Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(peer.name.ifBlank { tr("Без имени") }, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
                        Muted(if (pairable) peer.url else trf("{} · старая версия ponos — обновите, чтобы спарить", peer.url))
                    }
                    PonosButton(tr("Подключить"), "plus", enabled = pairable) { dialog = peer.name to peer.url }
                }
            }
        }
        item(key = "manual") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                InputField(manual, tr("Адрес устройства, например 192.168.1.20:8765")) { manual = it }
                PonosButton(tr("Подключить по адресу"), "plus", enabled = manual.isNotBlank()) {
                    val raw = manual.trim().trimEnd('/')
                    val withScheme = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "http://$raw"
                    val hasPort = withScheme.substringAfter("//").contains(':')
                    val url = if (hasPort) withScheme else "$withScheme:8765"
                    dialog = url to url
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        color = TextPrimary,
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = MonoFont,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
private fun ThisDeviceCard() {
    var sharing by remember { mutableStateOf(AppSettings.shareLibrary) }
    val address = remember(sharing) { ServerDiscovery.localAddress() }
    SettingsCard(tr("Это устройство")) {
        Text(Pairing.ownName(), color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
        val details = listOfNotNull(
            if (sharing && address != null && App.peerServer.isRunning) "http://$address:${App.peerServer.port}" else null,
            "id " + AppSettings.deviceId.take(8),
        )
        Muted(details.joinToString(" · "))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("Участвовать в сети устройств"), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
                Muted(tr("Телефон виден в локальной сети и может спариваться с другими устройствами. Без спаривания к библиотеке никто не получит доступ."))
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
private fun DeviceCard(device: Pairing.Device) {
    val peer = PeerCatalog.peerById(device.id)
    val online = peer != null
    val url = peer?.url ?: device.url
    val found = peer ?: ServerDiscovery.FoundPeer(device.id, device.name, device.url)
    var enabled by remember(device.id) { mutableStateOf(PeerSync.isEnabled(device.id)) }
    var editing by remember(device.id) { mutableStateOf(false) }
    var confirm by remember(device.id) { mutableStateOf(false) }
    val state = PeerSync.states[device.id]
    val tracks = if (online) PeerCatalog.trackCount(url) else null
    val albums = if (online) PeerCatalog.albumsOf(url) else emptyList()
    val error = if (online) PeerCatalog.errorOf(url) else null
    SettingsCard("") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (online) Accent else TextFaint))
            Spacer(Modifier.width(8.dp))
            Text(device.name.ifBlank { tr("Без имени") }, color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont, modifier = Modifier.weight(1f))
            Text(if (online) tr("в сети") else tr("не в сети"), color = if (online) Accent else TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
        }
        val meta = listOfNotNull(
            url,
            tracks?.let { trn("{} треков", it) },
            if (tracks != null) trn("{} альбомов", albums.size) else null,
        )
        Muted(meta.joinToString(" · "))
        if (error != null) {
            Muted(error, Danger)
        }
        Muted(trf("Вы разрешаете: {}", permissionList(device.granted)))
        Muted(trf("Устройство разрешает вам: {}", permissionList(device.received)))
        if (editing) {
            PermissionSwitches(device.granted) { Pairing.setGrant(device.id, it) }
        }
        if (device.receives("download")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Синхронизация"), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
                    Muted(tr("Скачивать на телефон треки этого устройства, которых здесь нет. Удалённые на телефоне треки повторно не скачиваются."))
                }
                PonosSwitch(enabled) {
                    enabled = it
                    PeerSync.setEnabled(found, it)
                }
            }
        }
        when {
            state?.running == true -> {
                val fraction = if (state.total > 0) state.done.toFloat() / state.total else 0f
                val progress = when (state.mode) {
                    "push" -> trf("Отправляю «{}» — {} из {}", state.current, minOf(state.done + 1, state.total), state.total)
                    "delete" -> trf("Удаляю «{}» — {} из {}", state.current, minOf(state.done + 1, state.total), state.total)
                    else -> trf("Скачиваю «{}» — {} из {}", state.current, minOf(state.done + 1, state.total), state.total)
                }
                Text(progress, color = Accent, fontSize = 13.sp, fontFamily = MonoFont)
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(), color = Accent, trackColor = Surface1)
            }
            state != null && state.lastSync > 0 -> {
                val parts = mutableListOf(trf("Последняя операция: {}", DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(state.lastSync))))
                if (state.downloaded > 0) {
                    parts.add(
                        when (state.mode) {
                            "push" -> trn("отправлено {} треков", state.downloaded)
                            "delete" -> trn("удалено {} треков", state.downloaded)
                            else -> trn("скачано {} треков", state.downloaded)
                        },
                    )
                }
                Muted(parts.joinToString(" · "))
            }
        }
        val syncError = state?.lastError
        if (state?.running != true && syncError != null) {
            Muted(if (state.errors > 1) trf("Ошибок: {}. Последняя: {}", state.errors, syncError) else syncError, Danger)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (device.receives("listen")) {
                PonosButton(tr("Библиотека устройства"), "albums", enabled = tracks != null) {
                    App.navigate(NavTarget.PeerLibrary(device.id, device.name, url))
                }
            }
            if (device.receives("download")) {
                val running = state?.running == true
                PonosButton(if (running) tr("Синхронизируется…") else tr("Синхронизировать сейчас"), "download", enabled = tracks != null && !running) {
                    PeerSync.sync(found)
                }
            }
            PonosButton(if (editing) tr("Готово") else tr("Изменить права"), "check") { editing = !editing }
            if (confirm) {
                PonosButton(tr("Да, разорвать пару"), "trash", accent = true) {
                    confirm = false
                    Pairing.unpair(device.id)
                }
                PonosButton(tr("Отмена"), "close") { confirm = false }
            } else {
                PonosButton(tr("Разорвать пару"), "trash") { confirm = true }
            }
        }
    }
}

@Composable
fun PeerLibraryScreen(target: NavTarget.PeerLibrary) {
    PeerCatalog.revision.value
    val albums = PeerCatalog.albumsOf(target.peerUrl)
    val loaded = PeerCatalog.trackCount(target.peerUrl) != null
    val peer = PeerCatalog.peerByUrl(target.peerUrl)
    val running = peer != null && PeerSync.states[peer.id.ifEmpty { peer.url }]?.running == true
    val canDownload = peer != null && PeerSync.canDownload(peer.id)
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
                if (peer != null && canDownload && entries.isNotEmpty()) {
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
