package ru.ponos.music.ui.screens

import ru.ponos.music.ui.library.swipeMotion
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.ui.components.PIcon
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.Elevated
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary
import ru.ponos.music.i18n.tr

@Composable
fun MoreScreen() {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        PageTitle(tr("Ещё"), null)
        MoreRow("peer", tr("Устройства"), tr("Сеть устройств, общая библиотека и синхронизация")) {
            App.navigate(NavTarget.Devices)
        }
        MoreRow("settings", tr("Настройки"), tr("Внешний вид, обновления, библиотека, Soulseek")) {
            App.navigate(NavTarget.Settings)
        }
    }
}

@Composable
private fun MoreRow(icon: String, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.swipeMotion()
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Elevated)
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PIcon(icon, 24.dp, Accent)
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
            Text(subtitle, color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
        }
    }
}
