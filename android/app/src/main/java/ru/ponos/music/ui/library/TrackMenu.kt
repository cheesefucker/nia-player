package ru.ponos.music.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.ponos.music.App
import ru.ponos.music.i18n.tr
import ru.ponos.music.player.PlayItem
import ru.ponos.music.player.PlayerController
import ru.ponos.music.ui.components.CoverImage
import ru.ponos.music.ui.components.PIcon
import ru.ponos.music.ui.components.formatDuration
import ru.ponos.music.ui.player.YtBadge
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.AccentSoft
import ru.ponos.music.ui.theme.DisplayFont
import ru.ponos.music.ui.theme.Elevated
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.Overlay0
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary
import java.util.Locale

private class MenuTile(val icon: String, val label: String, val onClick: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackMenu(item: PlayItem, onDismiss: () -> Unit, queueIndex: Int? = null) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val current = PlayerController.state.collectAsState().value.index
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheet,
        containerColor = Elevated,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = { MenuHandle() },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            MenuHeader(item)
            Spacer(Modifier.height(18.dp))
            val tiles = menuTiles(item, queueIndex, current, onDismiss)
            if (tiles.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (tile in tiles) {
                        MenuTileView(tile, Modifier.weight(1f))
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            MenuLinks(item, onDismiss)
        }
    }
}

private fun menuTiles(item: PlayItem, queueIndex: Int?, current: Int, onDismiss: () -> Unit): List<MenuTile> {
    val tiles = ArrayList<MenuTile>()
    if (queueIndex == null) {
        tiles.add(MenuTile("next", tr("Следующим")) {
            PlayerController.playNext(listOf(item))
            onDismiss()
        })
        tiles.add(MenuTile("plus", tr("В очередь")) {
            PlayerController.addToQueue(listOf(item))
            onDismiss()
        })
    } else if (queueIndex != current) {
        tiles.add(MenuTile("play", tr("Играть")) {
            PlayerController.playAt(queueIndex)
            onDismiss()
        })
        if (queueIndex != current + 1) {
            tiles.add(MenuTile("next", tr("Следующим")) {
                PlayerController.moveItem(queueIndex, if (queueIndex < current) current else current + 1)
                onDismiss()
            })
        }
        tiles.add(MenuTile("close", tr("Убрать")) {
            PlayerController.removeAt(queueIndex)
            onDismiss()
        })
    }
    tiles.add(MenuTile("radio", tr("Радио")) {
        PlayerController.startRadio(item)
        onDismiss()
    })
    return tiles
}

@Composable
private fun MenuHandle() {
    Box(
        Modifier
            .padding(top = 10.dp, bottom = 14.dp)
            .size(width = 36.dp, height = 4.dp)
            .clip(CircleShape)
            .background(Overlay0),
    )
}

@Composable
private fun MenuHeader(item: PlayItem) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.shadow(12.dp, RoundedCornerShape(10.dp))) {
            CoverImage(uri = item.cover, modifier = Modifier.size(68.dp), radius = 10)
        }
        Column(
            Modifier
                .weight(1f)
                .padding(start = 14.dp),
        ) {
            Text(
                text = item.title,
                color = TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = DisplayFont,
                letterSpacing = (-0.3).sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.isYoutube) {
                    YtBadge()
                }
                Text(item.artist, color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val meta = listOfNotNull(
                formatDuration(item.duration).takeIf { it != "—" },
                item.format?.uppercase(Locale.ROOT),
            ).joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(meta, color = Overlay0, fontSize = 12.sp, fontFamily = MonoFont, maxLines = 1)
            }
        }
    }
}

@Composable
private fun MenuTileView(tile: MenuTile, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(AccentSoft)
            .clickable(onClick = tile.onClick)
            .padding(vertical = 14.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PIcon(tile.icon, 22.dp, Accent)
        Spacer(Modifier.height(8.dp))
        Text(
            text = tile.label,
            color = TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = MonoFont,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MenuLinks(item: PlayItem, onDismiss: () -> Unit) {
    val album = albumNav(item)
    val artist = artistNav(item)
    val download = item.isYoutube
    if (album == null && artist == null && !download) {
        return
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(TextPrimary.copy(alpha = 0.05f)),
    ) {
        if (album != null) {
            MenuLink("albums", tr("К альбому"), item.album, chevron = true) {
                onDismiss()
                App.navigate(album)
            }
        }
        if (artist != null) {
            MenuLink("artists", tr("К артисту"), item.artist, chevron = true) {
                onDismiss()
                App.navigate(artist)
            }
        }
        if (download) {
            MenuLink("download", tr("Скачать в библиотеку"), null, chevron = false) {
                PlayerController.saveToLibrary(item) { }
                onDismiss()
            }
        }
    }
}

@Composable
private fun MenuLink(icon: String, title: String, subtitle: String?, chevron: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(AccentSoft),
            contentAlignment = Alignment.Center,
        ) {
            PIcon(icon, 18.dp, Accent)
        }
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
        ) {
            Text(title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium, fontFamily = MonoFont, maxLines = 1)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, color = TextFaint, fontSize = 12.sp, fontFamily = MonoFont, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (chevron) {
            PIcon("forward", 18.dp, TextFaint)
        }
    }
}
