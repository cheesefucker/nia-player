package ru.ponos.music.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import ru.ponos.music.data.peers.Pairing
import ru.ponos.music.i18n.tr
import ru.ponos.music.i18n.trf
import ru.ponos.music.ui.library.PonosButton
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.Danger
import ru.ponos.music.ui.theme.Elevated
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.OnAccent
import ru.ponos.music.ui.theme.Surface1
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary

fun permissionLabel(permission: String): String = when (permission) {
    "listen" -> tr("Видеть и слушать библиотеку")
    "download" -> tr("Скачивать треки")
    "upload" -> tr("Добавлять треки")
    "delete" -> tr("Удалять треки")
    else -> permission
}

fun permissionList(permissions: List<String>): String {
    val labels = Pairing.PERMISSIONS.filter { it in permissions }.map { permissionLabel(it).lowercase() }
    return if (labels.isEmpty()) tr("ничего") else labels.joinToString(", ")
}

fun formatCode(code: String): String = if (code.length == 6) "${code.take(3)} ${code.drop(3)}" else code

@Composable
fun PonosSwitch(checked: Boolean, onChange: (Boolean) -> Unit) {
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
fun PermissionSwitches(grant: List<String>, onChange: (List<String>) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (permission in Pairing.PERMISSIONS) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(permissionLabel(permission), color = TextPrimary, fontSize = 15.sp, fontFamily = MonoFont, modifier = Modifier.weight(1f))
                PonosSwitch(permission in grant) { enabled ->
                    val next = if (enabled) grant + permission else grant - permission
                    onChange(Pairing.clean(next))
                }
            }
        }
    }
}

@Composable
private fun CodeBlock(code: String) {
    Text(tr("Код сверки должен совпадать на обоих устройствах:"), color = TextFaint, fontSize = 14.sp, fontFamily = MonoFont)
    Text(formatCode(code), color = Accent, fontSize = 34.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont)
}

/** Окно входящего запроса на спаривание; показывается поверх любого экрана. */
@Composable
fun PairingRequestDialog() {
    Pairing.revision.intValue
    val request = Pairing.pending().firstOrNull() ?: return
    var grant by remember(request.requestId) { mutableStateOf(listOf("listen")) }
    AlertDialog(
        onDismissRequest = {},
        containerColor = Elevated,
        title = { Text(tr("Запрос на спаривание"), color = TextPrimary, fontFamily = MonoFont, fontSize = 18.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(request.name, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont)
                Text(request.url, color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
                if (Pairing.isPaired(request.id)) {
                    Text(tr("Это устройство уже спарено — подтверждение заменит прежнюю пару."), color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
                }
                CodeBlock(request.code)
                Text(trf("Устройство разрешает вам: {}", permissionList(request.offered)), color = TextFaint, fontSize = 14.sp, fontFamily = MonoFont)
                Text(tr("Разрешить этому устройству:"), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
                PermissionSwitches(grant) { grant = it }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PonosButton(tr("Подтвердить"), "check", accent = true) { Pairing.accept(request.requestId, grant) }
                    PonosButton(tr("Отклонить"), "close") { Pairing.reject(request.requestId) }
                }
            }
        },
        confirmButton = {},
    )
}

/** Диалог исходящего спаривания: выбор прав → код сверки → результат. */
@Composable
fun OutgoingPairingDialog(name: String, url: String, onClose: () -> Unit) {
    Pairing.revision.intValue
    val scope = rememberCoroutineScope()
    var grant by remember { mutableStateOf(listOf("listen")) }
    var pairingId by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val state = pairingId?.let { Pairing.outgoing(it) }
    fun close() {
        pairingId?.let { Pairing.dismiss(it) }
        onClose()
    }
    AlertDialog(
        onDismissRequest = { close() },
        containerColor = Elevated,
        title = { Text(tr("Спаривание"), color = TextPrimary, fontFamily = MonoFont, fontSize = 18.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Text(state?.name ?: name, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont)
                Text(url, color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
                when {
                    error != null -> {
                        Text(error.orEmpty(), color = Danger, fontSize = 14.sp, fontFamily = MonoFont)
                        PonosButton(tr("Закрыть"), "check", accent = true) { close() }
                    }
                    state == null -> {
                        Text(tr("Разрешить этому устройству:"), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
                        PermissionSwitches(grant) { grant = it }
                        Text(tr("На другом устройстве появится окно с кодом сверки — там решат, какие права дать вам."), color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PonosButton(if (sending) tr("Отправляю запрос…") else tr("Отправить запрос"), "check", accent = true, enabled = !sending) {
                                sending = true
                                scope.launch {
                                    try {
                                        pairingId = Pairing.start(url, grant).pairingId
                                    } catch (e: Exception) {
                                        error = e.message ?: tr("Не удалось спарить устройства.")
                                    }
                                    sending = false
                                }
                            }
                            PonosButton(tr("Отмена"), "close") { close() }
                        }
                    }
                    state.state == "waiting" -> {
                        CodeBlock(state.code)
                        Text(tr("Подтвердите запрос на другом устройстве и сверьте код. Окно закроется само."), color = TextFaint, fontSize = 14.sp, fontFamily = MonoFont)
                        PonosButton(tr("Отмена"), "close") { close() }
                    }
                    else -> {
                        val (text, failed) = when (state.state) {
                            "accepted" -> trf("Готово: {} спарено.", state.name) to false
                            "rejected" -> tr("Запрос отклонён на другом устройстве.") to true
                            "expired" -> tr("Запрос истёк — на другом устройстве его не подтвердили.") to true
                            else -> (state.error ?: tr("Не удалось спарить устройства.")) to true
                        }
                        Text(text, color = if (failed) Danger else Accent, fontSize = 15.sp, fontFamily = MonoFont)
                        PonosButton(tr("Закрыть"), "check", accent = true) { close() }
                    }
                }
            }
        },
        confirmButton = {},
    )
}
