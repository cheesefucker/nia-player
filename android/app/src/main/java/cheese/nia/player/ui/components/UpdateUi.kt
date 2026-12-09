package cheese.nia.player.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cheese.nia.player.data.AppSettings
import cheese.nia.player.data.Updates
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trf
import cheese.nia.player.ui.library.NiaButton
import cheese.nia.player.ui.screens.Muted
import cheese.nia.player.ui.screens.SettingsCard
import cheese.nia.player.ui.theme.Accent
import cheese.nia.player.ui.theme.Border
import cheese.nia.player.ui.theme.Danger
import cheese.nia.player.ui.theme.Elevated
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.OnAccent
import cheese.nia.player.ui.theme.Surface1
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun UpdateBanner(modifier: Modifier = Modifier) {
    val release = Updates.available.value ?: return
    val phase = Updates.phase.value
    if (release.version == AppSettings.skippedUpdate && phase !is Updates.Phase.Downloading && phase != Updates.Phase.NeedsPermission) {
        return
    }
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(shape)
            .background(Elevated)
            .border(1.dp, Border, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(trf("Доступна версия {}", release.version), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
                Muted(trf("Сейчас установлена {}", Updates.currentVersion))
            }
            Box(
                Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable { Updates.dismiss() },
                contentAlignment = Alignment.Center,
            ) {
                PIcon("close", 18.dp, TextFaint)
            }
        }
        UpdateActions(release)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpdateActions(release: Updates.Release) {
    when (val phase = Updates.phase.value) {
        is Updates.Phase.Downloading -> {
            ProgressLine(phase.fraction)
            Muted(trf("Скачиваю обновление… {}%", (phase.fraction * 100).toInt()))
        }
        is Updates.Phase.Failed -> {
            Muted(phase.message, Danger)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                NiaButton(tr("Повторить"), "download", accent = true) { Updates.install() }
                NiaButton(tr("Страница релиза")) { Updates.openReleasePage() }
            }
        }
        Updates.Phase.NeedsPermission -> {
            Muted(tr("Разрешите nia устанавливать приложения и вернитесь — установка продолжится."))
            NiaButton(tr("Установить"), "download", accent = true) { Updates.install() }
        }
        else -> {
            val size = if (release.size > 0) " · " + trf("{} МБ", release.size / (1024 * 1024)) else ""
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                NiaButton(trf("Обновить до {}", release.version) + size, "download", accent = true) { Updates.install() }
                NiaButton(tr("Что нового")) { Updates.openReleasePage() }
            }
        }
    }
}

@Composable
fun ProgressLine(fraction: Double) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Surface1),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.toFloat().coerceIn(0f, 1f))
                .height(4.dp)
                .background(Accent),
        )
    }
}

@Composable
fun UpdatesCard() {
    var auto by remember { mutableStateOf(AppSettings.checkUpdates) }
    val release = Updates.available.value
    val phase = Updates.phase.value
    val checked = Updates.lastChecked.value
    SettingsCard(tr("Обновления")) {
        Muted(trf("Версия приложения: {}", Updates.currentVersion), TextPrimary)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("Проверять автоматически"), color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
                Muted(tr("Раз в несколько часов смотреть новые версии на GitHub."))
            }
            Switch(
                checked = auto,
                onCheckedChange = {
                    auto = it
                    AppSettings.checkUpdates = it
                },
                colors = androidx.compose.material3.SwitchDefaults.colors(
                    checkedTrackColor = Accent,
                    checkedThumbColor = OnAccent,
                    uncheckedTrackColor = Surface1,
                ),
            )
        }
        when {
            phase == Updates.Phase.Checking -> Muted(tr("Проверяю…"))
            release != null -> {
                Text(trf("Доступна версия {}", release.version), color = Accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
                UpdateActions(release)
            }
            phase is Updates.Phase.Failed -> Muted(phase.message, Danger)
            checked > 0 -> Muted(trf("Установлена последняя версия · проверено {}", SimpleDateFormat("dd.MM HH:mm", Locale.ROOT).format(Date(checked))))
        }
        if (phase != Updates.Phase.Checking && phase !is Updates.Phase.Downloading) {
            NiaButton(tr("Проверить обновления"), "sync") { Updates.checkNow() }
        }
    }
}
