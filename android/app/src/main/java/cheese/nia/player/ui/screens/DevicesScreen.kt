package cheese.nia.player.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import cheese.nia.player.App
import cheese.nia.player.NavTarget
import cheese.nia.player.data.AppSettings
import cheese.nia.player.data.ServerDiscovery
import cheese.nia.player.data.peers.Pairing
import cheese.nia.player.data.peers.PeerCatalog
import cheese.nia.player.data.peers.PeerSync
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trf
import cheese.nia.player.i18n.trn
import cheese.nia.player.ui.components.LoadingView
import cheese.nia.player.ui.components.PIcon
import cheese.nia.player.ui.components.formatBytes
import cheese.nia.player.ui.library.AlbumEntry
import cheese.nia.player.ui.library.NiaButton
import cheese.nia.player.ui.library.screenPadding
import cheese.nia.player.ui.theme.Accent
import cheese.nia.player.ui.theme.Danger
import cheese.nia.player.ui.theme.Elevated
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.Surface1
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary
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
    var manualOpen by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(AppSettings.shareLibrary) }

    fun refresh() {
        if (refreshing) {
            return
        }
        scope.launch { PeerCatalog.refresh(force = true) }
    }

    LaunchedEffect(Unit) { refresh() }

    dialog?.let { (name, url) -> OutgoingPairingDialog(name, url) { dialog = null } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item(key = "title") { PageTitle(tr("Устройства"), devices.size.takeIf { it > 0 }, back = true) }
        item(key = "self") {
            ThisDeviceCard(sharing) {
                sharing = it
                AppSettings.shareLibrary = it
                if (it) {
                    App.startPeerSharing()
                } else {
                    App.stopPeerSharing()
                }
            }
        }
        if (!sharing) {
            return@LazyColumn
        }
        if (devices.isEmpty()) {
            item(key = "empty") { EmptyDevices() }
        } else {
            item(key = "paired-title") { SectionTitle(tr("Мои устройства")) }
            items(devices, key = { "device:" + it.id }) { device ->
                Box(Modifier.animateItem()) { DeviceCard(device) }
            }
        }
        item(key = "nearby-title") {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 24.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(tr("Рядом"), color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont)
                if (refreshing) {
                    Radar(22.dp)
                }
                Spacer(Modifier.weight(1f))
                Row(
                    Modifier.clip(RoundedCornerShape(999.dp)).clickable(enabled = !refreshing) { refresh() }.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PIcon("search", 16.dp, if (refreshing) TextFaint else Accent)
                    Text(if (refreshing) tr("Ищу…") else tr("Найти"), color = if (refreshing) TextFaint else Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
                }
            }
        }
        if (nearby.isEmpty()) {
            item(key = "nearby-empty") {
                Box(Modifier.padding(horizontal = 16.dp)) {
                    Muted(if (refreshing) tr("Ищу устройства в сети…") else tr("Никого не видно. На другом устройстве должен быть открыт nia."))
                }
            }
        } else {
            items(nearby, key = { "nearby:" + it.url }) { peer ->
                Box(Modifier.animateItem()) { NearbyRow(peer) { dialog = peer.name to peer.url } }
            }
        }
        item(key = "manual") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (manualOpen) tr("Скрыть") else tr("Подключить по адресу"),
                    color = TextFaint,
                    fontSize = 13.sp,
                    fontFamily = MonoFont,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { manualOpen = !manualOpen }.padding(vertical = 6.dp),
                )
                AnimatedVisibility(visible = manualOpen, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        InputField(manual, "192.168.1.20:8765") { manual = it }
                        NiaButton(tr("Подключить"), "link", enabled = manual.isNotBlank()) {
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

/** Карточка с плавным появлением. */
@Composable
private fun Card(content: @Composable () -> Unit) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val amount by animateFloatAsState(if (shown) 1f else 0f, tween(420), label = "card-appear")
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .graphicsLayer {
                alpha = amount
                translationY = (1f - amount) * 36f
            }
            .clip(RoundedCornerShape(20.dp))
            .background(Elevated)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        content()
    }
}

@Composable
private fun ThisDeviceCard(sharing: Boolean, onSharing: (Boolean) -> Unit) {
    val address = remember(sharing) { ServerDiscovery.localAddress() }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            DeviceAvatar(52.dp, "wifi", sharing)
            Column(Modifier.weight(1f)) {
                Text(Pairing.ownName(), color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont, maxLines = 1)
                val line = when {
                    !sharing -> tr("скрыт от других устройств")
                    address != null && App.peerServer.isRunning -> trf("виден в сети · {}:{}", address, App.peerServer.port)
                    else -> tr("виден в сети")
                }
                Text(line, color = if (sharing) Accent else TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
            }
            NiaSwitch(sharing, onSharing)
        }
    }
}

@Composable
private fun EmptyDevices() {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DeviceAvatar(72.dp, "link", false)
        Text(tr("Пока ни одного устройства"), color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont)
        Muted(tr("Найдите телефон или компьютер рядом и подключите его"))
    }
}

@Composable
private fun NearbyRow(peer: ServerDiscovery.FoundPeer, onConnect: () -> Unit) {
    val pairable = !peer.id.startsWith("http")
    Card {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DeviceAvatar(40.dp, "peer", false)
            Column(Modifier.weight(1f)) {
                Text(peer.name.ifBlank { tr("Без имени") }, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont, maxLines = 1)
                Muted(if (pairable) tr("готово к подключению") else tr("старая версия — обновите nia"))
            }
            NiaButton(tr("Подключить"), "link", accent = true, enabled = pairable) { onConnect() }
        }
    }
}

@Composable
private fun IconAction(icon: String, on: Boolean = false, busy: Boolean = false, onClick: () -> Unit) {
    val transition = rememberInfiniteTransition(label = "spin")
    val angle by transition.animateFloat(0f, 360f, infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "spin-angle")
    val spin = if (busy) angle else 0f
    Box(
        Modifier.size(40.dp).clip(CircleShape).background(if (on) Accent.copy(alpha = 0.16f) else Surface1.copy(alpha = 0f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.graphicsLayer { rotationZ = -spin }) { PIcon(icon, 20.dp, if (on) Accent else TextFaint) }
    }
}

@Composable
private fun DeviceCard(device: Pairing.Device) {
    val peer = PeerCatalog.peerById(device.id)
    val online = peer != null
    val url = peer?.url ?: device.url
    val found = peer ?: ServerDiscovery.FoundPeer(device.id, device.name, device.url)
    var syncOn by remember(device.id) { mutableStateOf(PeerSync.isEnabled(device.id)) }
    var confirm by remember(device.id) { mutableStateOf(false) }
    var asking by remember(device.id) { mutableStateOf(false) }
    val state = PeerSync.states[device.id]
    val tracks = if (online) PeerCatalog.trackCount(url) else null
    val error = if (online) PeerCatalog.errorOf(url) else null
    if (asking) {
        SyncConfirmDialog(found, onDismiss = { asking = false }) {
            asking = false
            syncOn = true
            PeerSync.setEnabled(found, true)
        }
    }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DeviceAvatar(46.dp, "peer", online)
            Column(Modifier.weight(1f)) {
                Text(device.name.ifBlank { tr("Без имени") }, color = TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont, maxLines = 1)
                val status = when {
                    online && tracks != null -> trf("в сети · {}", trn("{} треков", tracks))
                    online -> tr("в сети")
                    else -> tr("не в сети")
                }
                Text(status, color = if (online) Accent else TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
            }
            if (device.receives("listen") && tracks != null) {
                IconAction("albums") { App.navigate(NavTarget.PeerLibrary(device.id, device.name, url)) }
            }
            if (device.receives("download")) {
                IconAction("sync", on = syncOn, busy = state?.running == true) {
                    if (syncOn) {
                        syncOn = false
                        PeerSync.setEnabled(found, false)
                        if (state?.running == true && state.mode == "pull") {
                            PeerSync.cancel(found)
                        }
                    } else {
                        asking = true
                    }
                }
            }
            IconAction("unlink", on = confirm) { confirm = !confirm }
        }
        val pending = device.proposed.orEmpty()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PermissionIcons(device.permissions, pending) { permission ->
                val base = device.proposed ?: device.permissions
                val had = permission in device.permissions || permission in pending
                Pairing.changePermissions(device.id, if (had) base - permission else base + permission)
            }
            AnimatedVisibility(visible = device.proposed != null, enter = fadeIn(), exit = fadeOut()) {
                Muted(tr("ждёт подтверждения"))
            }
        }
        val offered = device.offered
        AnimatedVisibility(visible = offered != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Accent.copy(alpha = 0.14f)).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(tr("Предлагает:"), color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
                for (permission in Pairing.PERMISSIONS.filter { it in offered.orEmpty() }) {
                    PIcon(permissionIcon(permission), 16.dp, Accent)
                }
                Spacer(Modifier.weight(1f))
                IconAction("close") { Pairing.rejectOffer(device.id) }
                IconAction("check", on = true) { Pairing.changePermissions(device.id, offered.orEmpty()) }
            }
        }
        if (state?.running == true) {
            val fraction = if (state.total > 0) state.done.toFloat() / state.total else 0f
            val shown by animateFloatAsState(fraction, tween(400), label = "sync-progress")
            val progress = when (state.mode) {
                "push" -> trf("Отправляю «{}» — {} из {}", state.current, minOf(state.done + 1, state.total), state.total)
                "delete" -> trf("Удаляю «{}» — {} из {}", state.current, minOf(state.done + 1, state.total), state.total)
                else -> trf("Скачиваю «{}» — {} из {}", state.current, minOf(state.done + 1, state.total), state.total)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(progress, color = Accent, fontSize = 13.sp, fontFamily = MonoFont, maxLines = 1, modifier = Modifier.weight(1f))
                Row(
                    Modifier.clip(RoundedCornerShape(999.dp)).background(Surface1).clickable {
                        PeerSync.cancel(found)
                        if (state.mode == "pull") {
                            syncOn = false
                        }
                    }.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PIcon("close", 14.dp, TextPrimary)
                    Text(tr("Остановить"), color = TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
                }
            }
            LinearProgressIndicator(progress = { shown }, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(2.dp)), color = Accent, trackColor = Surface1)
        } else if (state != null && state.cancelled) {
            val stoppedText = when (state.mode) {
                "push" -> trf("Остановлено — отправлено {} из {}", state.downloaded, state.total)
                "delete" -> trf("Остановлено — удалено {} из {}", state.downloaded, state.total)
                else -> trf("Остановлено — скачано {} из {}", state.downloaded, state.total)
            }
            Muted(stoppedText)
        } else if (state != null && state.lastSync > 0 && state.downloaded > 0) {
            val done = when (state.mode) {
                "push" -> trn("отправлено {} треков", state.downloaded)
                "delete" -> trn("удалено {} треков", state.downloaded)
                else -> trn("скачано {} треков", state.downloaded)
            }
            Muted(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(state.lastSync)) + " · " + done)
        }
        val shownError = error ?: state?.lastError?.takeIf { state.running != true }
        if (shownError != null && online) {
            Muted(shownError, Danger)
        }
        AnimatedVisibility(visible = confirm, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("Разорвать пару?"), color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont, modifier = Modifier.weight(1f))
                NiaButton(tr("Разорвать"), "unlink", accent = true) {
                    confirm = false
                    Pairing.unpair(device.id)
                }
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
                    NiaButton(if (running) tr("Синхронизируется…") else tr("Скачать всё на телефон"), "download", enabled = !running) {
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

@Composable
private fun SyncConfirmDialog(peer: ServerDiscovery.FoundPeer, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    var preview by remember(peer.id) { mutableStateOf<PeerSync.Preview?>(null) }
    var error by remember(peer.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(peer.id) {
        try {
            preview = PeerSync.preview(peer)
        } catch (e: Exception) {
            error = e.message ?: tr("Не удалось подключиться")
        }
    }
    NiaDialog(onDismiss = onDismiss) {
        DialogHeader(tr("Синхронизация"), peer.name, true, icon = "sync")
        Text(
            trf("Всё, чего нет на этом телефоне, скачается с {}. Новые треки будут докачиваться сами, пока синхронизация включена.", peer.name),
            color = TextFaint,
            fontSize = 14.sp,
            fontFamily = MonoFont,
        )
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Accent.copy(alpha = 0.14f)).padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val current = preview
            when {
                current != null && current.tracks == 0 -> {
                    Text(tr("Всё уже есть здесь"), color = Accent, fontSize = 18.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont)
                    Muted(tr("Будут скачиваться только новые треки"))
                }
                current != null -> {
                    Text(trn("{} треков", current.tracks), color = Accent, fontSize = 24.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont)
                    Muted(trf("≈ {} на диске", formatBytes(current.bytes)))
                }
                error != null -> Muted(error.orEmpty(), Danger)
                else -> WaitingDots(tr("Считаю, что скачать"))
            }
        }
        DialogButtons(
            tr("Синхронизировать"),
            "download",
            tr("Отмена"),
            {
                if (preview != null) {
                    onConfirm()
                }
            },
            onDismiss,
        )
    }
}
