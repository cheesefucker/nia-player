package cheese.nia.player.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cheese.nia.player.data.db.LocalDb
import cheese.nia.player.data.share.ZipImport
import cheese.nia.player.data.share.ZipImportState
import cheese.nia.player.data.share.ZipPhase
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trn
import cheese.nia.player.ui.components.CoverImage
import cheese.nia.player.ui.components.formatDurationShort
import cheese.nia.player.ui.library.NiaButton
import cheese.nia.player.ui.theme.Accent
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.Surface1
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary

/** Попап импорта zip-архива, присланного из другого приложения: превью альбома → подтверждение → импорт. */
@Composable
fun ZipImportDialog() {
    val state = ZipImport.pending.value ?: return
    NiaDialog(onDismiss = { ZipImport.cancel() }) {
        when (state.phase) {
            ZipPhase.READING -> ReadingBlock(state)
            ZipPhase.READY -> ReadyBlock(state)
            ZipPhase.IMPORTING -> ImportingBlock(state)
            ZipPhase.ERROR -> ErrorBlock(state)
        }
    }
}

@Composable
private fun ReadingBlock(state: ZipImportState) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        CoverImage(null, Modifier.size(84.dp), 14)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(state.fileName, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(tr("Читаю…"), color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
        }
    }
}

@Composable
private fun ReadyBlock(state: ZipImportState) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        CoverImage(state.cover?.absolutePath, Modifier.size(84.dp), 14)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (state.albumArtist.isNotBlank()) {
                Text(state.albumArtist.uppercase(), color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont, letterSpacing = 1.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(state.album, color = TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(trn("{} треков", state.trackCount), color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
        }
    }
    if (state.duplicate) {
        Notice(tr("Этот альбом уже в библиотеке"), true)
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        state.tracks.forEachIndexed { index, track ->
            TrackRow(index, track)
        }
    }
    DialogButtons(tr("Импортировать"), "check", tr("Отмена"), { ZipImport.confirm() }, { ZipImport.cancel() })
}

@Composable
private fun TrackRow(index: Int, track: LocalDb.ImportedAudio) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text((index + 1).toString(), color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont, modifier = Modifier.width(24.dp))
        Text(track.title, color = TextPrimary, fontSize = 14.sp, fontFamily = MonoFont, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(formatDurationShort(track.duration), color = TextFaint, fontSize = 12.sp, fontFamily = MonoFont)
    }
}

@Composable
private fun ImportingBlock(state: ZipImportState) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(state.fileName, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(tr("Импорт") + " · " + Math.round(state.progress * 100) + "%", color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
        Box(
            Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Surface1),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(state.progress.toFloat().coerceIn(0f, 1f))
                    .height(4.dp)
                    .background(Accent),
            )
        }
    }
}

@Composable
private fun ErrorBlock(state: ZipImportState) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(state.fileName, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Notice(state.error ?: tr("Ошибка"), true)
        NiaButton(tr("Отмена"), "close", modifier = Modifier.fillMaxWidth()) { ZipImport.cancel() }
    }
}