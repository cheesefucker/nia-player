package cheese.nia.player.ui.screens

import cheese.nia.player.ui.library.swipeMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import cheese.nia.player.data.AppSettings
import cheese.nia.player.ui.library.Chip
import cheese.nia.player.ui.library.NiaButton
import cheese.nia.player.ui.theme.Accent
import cheese.nia.player.ui.theme.Danger
import cheese.nia.player.ui.theme.DisplayFont
import cheese.nia.player.ui.theme.Elevated
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.OnAccent
import cheese.nia.player.ui.theme.Surface1
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trf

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
            val choices = listOf("" to tr("Как в системе")) + cheese.nia.player.i18n.Lang.entries.map { it.code to it.nativeName }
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
fun RadioCard() {
    var mood by remember { mutableStateOf(AppSettings.radioMood) }
    var blend by remember { mutableStateOf(AppSettings.radioBlend) }
    var limit by remember { mutableStateOf(AppSettings.radioArtistLimit) }
    var spread by remember { mutableStateOf(AppSettings.radioSpread) }
    var drift by remember { mutableStateOf(AppSettings.radioDrift) }
    SettingsCard(tr("Радио")) {
        Text(tr("Режим по умолчанию"), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
        Muted(tr("Его можно сменить и в очереди, когда играет радио."))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (id in cheese.nia.player.ui.player.RADIO_MOODS) {
                Chip(cheese.nia.player.ui.player.radioMoodLabel(id, id), mood == id) {
                    mood = id
                    AppSettings.radioMood = id
                }
            }
        }
        RadioSwitch(tr("Подмешивать новое"), tr("К обычному радио добавлять ленту Discover: больше незнакомых исполнителей."), blend) {
            blend = it
            AppSettings.radioBlend = it
        }
        Text(tr("Треков одного исполнителя"), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (choice in listOf(1, 2, 3, 5, 0)) {
                Chip(if (choice == 0) tr("Без ограничения") else choice.toString(), limit == choice) {
                    limit = choice
                    AppSettings.radioArtistLimit = choice
                }
            }
        }
        RadioSwitch(tr("Не ставить исполнителя подряд"), tr("Треки одного исполнителя разносятся по подборке."), spread) {
            spread = it
            AppSettings.radioSpread = it
        }
        RadioSwitch(tr("Уходить дальше"), tr("Добирать радио от пары треков из середины подборки: она уходит дальше от исходного трека."), drift) {
            drift = it
            AppSettings.radioDrift = it
        }
    }
}

@Composable
private fun RadioSwitch(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
            Muted(hint)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = Accent, checkedThumbColor = OnAccent, uncheckedTrackColor = Surface1),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SoulseekCard() {
    val status by cheese.nia.player.data.local.LocalSoulseek.status.collectAsState()
    var editing by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val nick = remember(editing, status) { AppSettings.soulseekCredentials().first }
    SettingsCard("Soulseek") {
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
        Muted(tr("Поиск и загрузка из Soulseek идут прямо с телефона под своим ником. Ник придуман автоматически, аккаунт создаётся при первом входе — можно задать свой."))
        val message = status.error
        if (message != null && !status.connected) {
            Muted(message, Danger)
        }
        if (editing) {
            InputField(username, tr("Ник")) { username = it.take(30) }
            InputField(password, tr("Пароль")) { password = it }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NiaButton(tr("Сохранить"), accent = true, enabled = username.isNotBlank() && password.isNotEmpty()) {
                    AppSettings.setSoulseekCredentials(username.trim(), password)
                    cheese.nia.player.data.local.LocalSoulseek.disconnect()
                    password = ""
                    editing = false
                }
                NiaButton(tr("Отмена")) { editing = false }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (status.connected) {
                    NiaButton(tr("Отключить")) { cheese.nia.player.data.local.LocalSoulseek.disconnect() }
                } else {
                    NiaButton(if (busy) tr("Подключаюсь…") else tr("Проверить вход"), enabled = !busy) {
                        busy = true
                        scope.launch {
                            runCatching { cheese.nia.player.data.local.LocalSoulseek.connect() }
                            busy = false
                        }
                    }
                }
                NiaButton(tr("Свой ник")) {
                    username = nick
                    editing = true
                }
            }
        }
    }
}
