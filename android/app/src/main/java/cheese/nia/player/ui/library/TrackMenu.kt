package cheese.nia.player.ui.library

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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cheese.nia.player.App
import cheese.nia.player.SearchSource
import cheese.nia.player.i18n.tr
import cheese.nia.player.player.PlayItem
import cheese.nia.player.player.PlayerController
import cheese.nia.player.ui.components.CoverImage
import cheese.nia.player.ui.components.PIcon
import cheese.nia.player.ui.components.formatDuration
import cheese.nia.player.ui.player.YtBadge
import cheese.nia.player.ui.theme.Accent
import cheese.nia.player.ui.theme.AccentSoft
import cheese.nia.player.ui.theme.DisplayFont
import cheese.nia.player.ui.theme.Elevated
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.Overlay0
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary
import java.util.Locale

class MenuTile(val icon: String, val label: String, val onClick: () -> Unit)

class MenuLinkItem(val icon: String, val title: String, val subtitle: String?, val chevron: Boolean, val onClick: () -> Unit)

private val menuScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MenuSheet(onDismiss: () -> Unit, header: @Composable () -> Unit, tiles: List<MenuTile>, links: List<MenuLinkItem>) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
            header()
            Spacer(Modifier.height(18.dp))
            if (tiles.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (tile in tiles) {
                        MenuTileView(tile, Modifier.weight(1f))
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            if (links.isNotEmpty()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(TextPrimary.copy(alpha = 0.05f)),
                ) {
                    for (link in links) {
                        MenuLink(link)
                    }
                }
            }
        }
    }
}

@Composable
fun MenuHeader(cover: String?, title: String, subtitle: String, meta: String?, youtube: Boolean = false, round: Boolean = false, placeholder: (@Composable () -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        val shape = if (round) CircleShape else RoundedCornerShape(10.dp)
        Box(
            Modifier
                .size(68.dp)
                .shadow(12.dp, shape)
                .clip(shape),
        ) {
            if (cover == null && placeholder != null) {
                placeholder()
            } else {
                CoverImage(uri = cover, modifier = Modifier.size(68.dp), radius = if (round) 34 else 10)
            }
        }
        Column(
            Modifier
                .weight(1f)
                .padding(start = 14.dp),
        ) {
            Text(
                text = title,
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
                if (youtube) {
                    YtBadge()
                }
                Text(subtitle, color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!meta.isNullOrEmpty()) {
                Text(meta, color = Overlay0, fontSize = 12.sp, fontFamily = MonoFont, maxLines = 1)
            }
        }
    }
}

/** Opens search with the query filled in: from YouTube results it looks elsewhere (Soulseek), otherwise on YouTube. */
fun searchLink(query: String, fromYoutube: Boolean, onDismiss: () -> Unit): MenuLinkItem {
    return MenuLinkItem("search", tr("Найти"), query, true) {
        onDismiss()
        App.openSearch(query, if (fromYoutube) SearchSource.SOULSEEK else SearchSource.YOUTUBE)
    }
}

/** Loads a collection's tracks off the main thread and acts on them; the sheet may already be gone. */
fun withItems(load: suspend () -> List<PlayItem>, action: (List<PlayItem>) -> Unit) {
    menuScope.launch {
        val items = try {
            withContext(Dispatchers.IO) { load() }
        } catch (e: Exception) {
            android.util.Log.w("Menu", "loading tracks failed", e)
            emptyList()
        }
        if (items.isNotEmpty()) {
            action(items)
        }
    }
}

fun collectionTiles(load: suspend () -> List<PlayItem>, onDismiss: () -> Unit): List<MenuTile> {
    return listOf(
        MenuTile("play", tr("Играть")) {
            withItems(load) { PlayerController.playQueue(it, 0) }
            onDismiss()
        },
        MenuTile("shuffle", tr("Вперемешку")) {
            withItems(load) { PlayerController.playQueue(it.shuffled(), 0) }
            onDismiss()
        },
        MenuTile("next", tr("Следующим")) {
            withItems(load) { PlayerController.playNext(it) }
            onDismiss()
        },
        MenuTile("plus", tr("В очередь")) {
            withItems(load) { PlayerController.addToQueue(it) }
            onDismiss()
        },
    )
}

@Composable
fun TrackMenu(item: PlayItem, onDismiss: () -> Unit, queueIndex: Int? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val current = PlayerController.state.collectAsState().value.index
    val meta = listOfNotNull(
        formatDuration(item.duration).takeIf { it != "—" },
        item.format?.uppercase(Locale.ROOT),
    ).joinToString(" · ")
    MenuSheet(
        onDismiss = onDismiss,
        header = { MenuHeader(item.cover, item.title, item.artist, meta, youtube = item.isYoutube) },
        tiles = trackTiles(item, queueIndex, current, onDismiss),
        links = trackLinks(context, item, onDismiss),
    )
}

private fun trackTiles(item: PlayItem, queueIndex: Int?, current: Int, onDismiss: () -> Unit): List<MenuTile> {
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
    if (!item.isPeer) {
        tiles.add(MenuTile("radio", tr("Радио")) {
            PlayerController.startRadio(item)
            onDismiss()
        })
    }
    return tiles
}

private fun trackLinks(context: android.content.Context, item: PlayItem, onDismiss: () -> Unit): List<MenuLinkItem> {
    val links = ArrayList<MenuLinkItem>()
    val album = albumNav(item)
    if (album != null) {
        links.add(MenuLinkItem("albums", tr("К альбому"), item.album, true) {
            onDismiss()
            App.navigate(album)
        })
    }
    val artist = artistNav(item)
    if (artist != null) {
        links.add(MenuLinkItem("artists", tr("К артисту"), item.artist, true) {
            onDismiss()
            App.navigate(artist)
        })
    }
    links.add(searchLink("${item.artist} ${item.title}".trim(), item.isYoutube, onDismiss))
    if (item.isYoutube) {
        links.add(MenuLinkItem("download", tr("Скачать в библиотеку"), null, false) {
            PlayerController.saveToLibrary(item) { }
            onDismiss()
        })
    }
    val path = item.path
    if (item.localId != null && path != null && cheese.nia.player.data.share.LibraryShare.canShareTrack(path, item.clipStart)) {
        links.add(MenuLinkItem("share", tr("Поделиться"), tr("файлом в мессенджер или другое приложение"), false) {
            onDismiss()
            cheese.nia.player.data.share.LibraryShare.shareTrack(context, path, "${item.artist} — ${item.title}")
        })
    }
    return links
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
private fun MenuLink(link: MenuLinkItem) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = link.onClick)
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
            PIcon(link.icon, 18.dp, Accent)
        }
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 12.dp),
        ) {
            Text(link.title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium, fontFamily = MonoFont, maxLines = 1)
            if (!link.subtitle.isNullOrBlank()) {
                Text(link.subtitle, color = TextFaint, fontSize = 12.sp, fontFamily = MonoFont, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (link.chevron) {
            PIcon("forward", 18.dp, TextFaint)
        }
    }
}
