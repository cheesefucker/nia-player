package ru.ponos.music.ui.screens

import ru.ponos.music.ui.library.swipeMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.MbStatus
import ru.ponos.music.data.api.ScanStatus
import ru.ponos.music.data.api.SoulseekStatus
import ru.ponos.music.player.PlayerController
import ru.ponos.music.ui.library.Chip
import ru.ponos.music.ui.library.PonosButton
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.Danger
import ru.ponos.music.ui.theme.DisplayFont
import ru.ponos.music.ui.theme.Elevated
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.OnAccent
import ru.ponos.music.ui.theme.Surface1
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import ru.ponos.music.i18n.tr
import ru.ponos.music.i18n.trf
import ru.ponos.music.i18n.trm

@Composable
fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.swipeMotion()
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Elevated)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, color = TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold, fontFamily = DisplayFont)
        content()
    }
}

@Composable
fun Muted(text: String, color: androidx.compose.ui.graphics.Color = TextFaint) {
    Text(text, color = color, fontSize = 13.sp, lineHeight = 19.sp, fontFamily = MonoFont)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearanceCard() {
    SettingsCard(tr("Внешний вид")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("Стилизованные обложки"), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
                Muted(tr("Векторные версии на главной, в альбомах и артистах."))
            }
            Switch(
                checked = AppSettings.stylizedCovers,
                onCheckedChange = { AppSettings.stylizedCovers = it },
                colors = SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = OnAccent, uncheckedTrackColor = Surface1),
            )
        }
        var language by remember { mutableStateOf(AppSettings.language) }
        Text(tr("Язык"), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val choices = listOf("" to tr("Как в системе")) + ru.ponos.music.i18n.Lang.entries.map { it.code to it.nativeName }
            for ((code, label) in choices) {
                Chip(label, language == code) {
                    language = code
                    AppSettings.language = code
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QualityCard() {
    var quality by remember { mutableStateOf(AppSettings.streamQuality) }
    SettingsCard(tr("Качество потока")) {
        Muted(tr("Для треков, которые играют с сервера. Файлы на телефоне всегда в оригинале."))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((value, label) in listOf("original" to tr("Оригинал"), "high" to "Opus 160", "low" to "Opus 64")) {
                Chip(label, quality == value) {
                    quality = value
                    PlayerController.setQuality(value)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ServerLibraryCard() {
    var status by remember { mutableStateOf<ScanStatus?>(null) }
    var poke by remember { mutableIntStateOf(0) }
    var errorsOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(poke) {
        while (true) {
            status = runCatching { withContext(Dispatchers.IO) { Api.libraryStatus() } }.getOrNull()
            delay(if (status?.running == true) 700 else 5000)
        }
    }
    SettingsCard(tr("Библиотека на сервере")) {
        val current = status
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PonosButton(tr("Пересканировать"), accent = true, enabled = current?.running != true) {
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { Api.startLibraryScan(false) } }
                    poke += 1
                }
            }
            PonosButton(tr("Полное"), enabled = current?.running != true) {
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { Api.startLibraryScan(true) } }
                    poke += 1
                }
            }
        }
        if (current == null) {
            Muted(tr("Сервер недоступен"))
        } else if (current.running) {
            Text(trf("Сканирую… {} / {} папок", current.processed, current.total), color = TextPrimary, fontSize = 14.sp, fontFamily = MonoFont)
        } else {
            val finished = current.finished_at
            if (finished != null) {
                val date = SimpleDateFormat("d MMM HH:mm", Locale("ru")).format(Date((finished * 1000).toLong()))
                Muted(trf("Последний скан: {} · добавлено {}, обновлено {}, удалено {}", date, current.added, current.updated, current.removed))
            }
        }
        if (current != null && current.errors.isNotEmpty()) {
            Text(
                trf("Ошибки ({})", current.errors.size),
                color = Danger,
                fontSize = 13.sp,
                fontFamily = MonoFont,
                modifier = Modifier.clickable { errorsOpen = !errorsOpen },
            )
            if (errorsOpen) {
                Muted(current.errors.joinToString("\n"))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MusicBrainzCard() {
    var status by remember { mutableStateOf<MbStatus?>(null) }
    var poke by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(poke) {
        while (true) {
            status = runCatching { withContext(Dispatchers.IO) { Api.musicbrainzStatus() } }.getOrNull()
            delay(if (status?.running == true) 1500 else 10000)
        }
    }
    SettingsCard("MusicBrainz") {
        Muted(tr("Сверка альбомов с открытой музыкальной базой: канонические имена артистов, состав совместных релизов и группировка изданий."))
        val current = status
        if (current != null) {
            Text(
                if (current.running) trf("Сверяю… {} из {}", current.processed, current.total) else trf("Сверено {} из {} альбомов, найдено {}", current.checked, current.albums, current.matched),
                color = TextPrimary,
                fontSize = 14.sp,
                fontFamily = MonoFont,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PonosButton(tr("Сверить новые"), accent = true, enabled = current?.running != true) {
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { Api.musicbrainzSync(false) } }
                    poke += 1
                }
            }
            PonosButton(tr("Перепроверить ненайденные"), enabled = current?.running != true) {
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { Api.musicbrainzSync(true) } }
                    poke += 1
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SoulseekCard() {
    var status by remember { mutableStateOf<SoulseekStatus?>(null) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        status = runCatching {
            val sources = withContext(Dispatchers.IO) { Api.sourcesStatus() }
            val raw = sources["soulseek"] as? Map<*, *>
            if (raw == null) {
                null
            } else {
                SoulseekStatus(
                    ok = raw["ok"] == true,
                    connected = raw["connected"] == true,
                    logged_in = raw["logged_in"] == true,
                    username = raw["username"] as? String,
                    error = raw["error"] as? String,
                )
            }
        }.getOrNull()
    }
    SettingsCard("Soulseek") {
        val current = status
        val online = current?.logged_in == true
        if (current != null && !current.ok) {
            Muted(trf("slskd недоступен: {}", trm(current.error)), Danger)
        }
        if (current != null && current.ok) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (online) Accent else Danger))
                Spacer(Modifier.size(8.dp))
                Text(
                    when {
                        online -> trf("Подключён как {}", current.username.orEmpty())
                        current.username != null -> trf("Не подключён (ник {})", current.username)
                        else -> tr("Не подключён")
                    },
                    color = TextPrimary,
                    fontSize = 14.sp,
                    fontFamily = MonoFont,
                )
            }
        }
        if (online && !editing) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                PonosButton(tr("Сменить аккаунт"), enabled = !busy) { editing = true }
                PonosButton(tr("Отключить"), enabled = !busy) {
                    busy = true
                    scope.launch {
                        try {
                            status = withContext(Dispatchers.IO) { Api.soulseekDisconnect() }
                        } catch (e: Exception) {
                            error = e.message
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        }
        if (!online || editing) {
            Muted(tr("Регистрация не нужна: если ника ещё нет в Soulseek, аккаунт создастся при первом входе. Пароль хранится только на сервере, в конфиге slskd."))
            InputField(username, tr("Ник")) { username = it.take(30) }
            InputField(password, tr("Пароль")) { password = it }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PonosButton(if (busy) tr("Подключаюсь…") else tr("Подключить"), accent = true, enabled = !busy && username.isNotBlank() && password.isNotEmpty()) {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) { Api.soulseekConnect(username.trim(), password) }
                            status = result
                            if (result.error != null) {
                                error = result.error
                            } else {
                                password = ""
                                editing = false
                            }
                        } catch (e: Exception) {
                            error = e.message
                        } finally {
                            busy = false
                        }
                    }
                }
                if (editing) {
                    PonosButton(tr("Отмена"), enabled = !busy) { editing = false }
                }
            }
        }
        val message = error
        if (message != null) {
            Muted(message, Danger)
        }
        Spacer(Modifier.height(0.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhoneSoulseekCard() {
    val status by ru.ponos.music.data.local.LocalSoulseek.status.collectAsState()
    var editing by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val nick = remember(editing, status) { AppSettings.soulseekCredentials().first }
    SettingsCard(tr("Soulseek на телефоне")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (status.connected) Accent else TextFaint))
            Spacer(Modifier.size(8.dp))
            Text(
                when {
                    status.connected -> trf("Подключён как {}", nick)
                    status.connecting -> trf("Подключаюсь как {}…", nick)
                    else -> trf("Ник {} · подключается при поиске", nick)
                },
                color = TextPrimary,
                fontSize = 14.sp,
                fontFamily = MonoFont,
            )
        }
        Muted(tr("Без ПК поиск и загрузка из Soulseek идут прямо с телефона под отдельным ником, чтобы не выбивать slskd на ПК. Ник придуман автоматически, аккаунт создаётся при первом входе."))
        val message = status.error
        if (message != null && !status.connected) {
            Muted(message, Danger)
        }
        if (editing) {
            InputField(username, tr("Ник")) { username = it.take(30) }
            InputField(password, tr("Пароль")) { password = it }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PonosButton(tr("Сохранить"), accent = true, enabled = username.isNotBlank() && password.isNotEmpty()) {
                    AppSettings.setSoulseekCredentials(username.trim(), password)
                    ru.ponos.music.data.local.LocalSoulseek.disconnect()
                    password = ""
                    editing = false
                }
                PonosButton(tr("Отмена")) { editing = false }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (status.connected) {
                    PonosButton(tr("Отключить")) { ru.ponos.music.data.local.LocalSoulseek.disconnect() }
                } else {
                    PonosButton(if (busy) tr("Подключаюсь…") else tr("Проверить вход"), enabled = !busy) {
                        busy = true
                        scope.launch {
                            runCatching { ru.ponos.music.data.local.LocalSoulseek.connect() }
                            busy = false
                        }
                    }
                }
                PonosButton(tr("Свой ник")) {
                    username = nick
                    editing = true
                }
            }
        }
    }
}
