package cheese.nia.player.ui.library

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cheese.nia.player.App
import cheese.nia.player.NavTarget
import cheese.nia.player.player.PlayItem
import cheese.nia.player.player.PlayerController
import cheese.nia.player.player.Source
import cheese.nia.player.ui.components.CoverImage
import cheese.nia.player.ui.components.PIcon
import cheese.nia.player.ui.components.formatDuration
import cheese.nia.player.ui.player.YtBadge
import cheese.nia.player.ui.theme.Accent
import cheese.nia.player.ui.theme.AccentSoft
import cheese.nia.player.ui.theme.Border
import cheese.nia.player.ui.theme.DisplayFont
import cheese.nia.player.ui.theme.Elevated
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.OnAccent
import cheese.nia.player.ui.theme.Overlay1
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trf

@Composable
fun Eyebrow(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text.uppercase(),
        color = Accent,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        fontFamily = MonoFont,
        letterSpacing = 1.5.sp,
        modifier = modifier,
    )
}

@Composable
fun DisplayTitle(text: String, size: Int = 30, modifier: Modifier = Modifier, textAlign: TextAlign = TextAlign.Center) {
    Text(
        text = text.uppercase(),
        color = TextPrimary,
        fontSize = size.sp,
        lineHeight = (size * 1.02f).sp,
        fontWeight = FontWeight.Black,
        fontFamily = DisplayFont,
        letterSpacing = (-0.025f * size).sp,
        textAlign = textAlign,
        modifier = modifier,
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Row(
        modifier.swipeMotion()
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            color = TextPrimary,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = DisplayFont,
            letterSpacing = (-0.2).sp,
            modifier = Modifier.weight(1f),
        )
        if (action != null) {
            action()
        }
    }
}

@Composable
fun NiaButton(
    text: String,
    icon: String? = null,
    accent: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier
            .clip(shape)
            .background(if (accent) Accent else Elevated)
            .border(1.dp, if (accent) Accent else Border, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (accent) 24.dp else 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        val color = if (accent) OnAccent else TextPrimary
        if (icon != null) {
            PIcon(icon, 18.dp, color)
        }
        Text(
            text = text,
            color = color.copy(alpha = if (enabled) 1f else 0.5f),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = MonoFont,
        )
    }
}

@Composable
fun Chip(text: String, active: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(999.dp)
    Text(
        text = text,
        color = if (active) OnAccent else TextFaint,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        fontFamily = MonoFont,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .clip(shape)
            .background(if (active) Accent else Color.Transparent)
            .border(1.dp, if (active) Accent else Border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailHeader(
    eyebrow: String,
    title: String,
    cover: String?,
    meta: @Composable () -> Unit,
    round: Boolean = false,
    extra: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val shape = if (round) RoundedCornerShape(50) else RoundedCornerShape(14.dp)
        Box(
            Modifier
                .size(240.dp)
                .shadow(32.dp, shape),
        ) {
            CoverImage(uri = cover, modifier = Modifier.size(240.dp), radius = if (round) 120 else 14)
        }
        Spacer(Modifier.height(18.dp))
        Eyebrow(eyebrow)
        Spacer(Modifier.height(6.dp))
        DisplayTitle(title)
        Spacer(Modifier.height(12.dp))
        meta()
        if (extra != null) {
            Spacer(Modifier.height(12.dp))
            extra()
        }
        Spacer(Modifier.height(22.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            actions()
        }
    }
}

@Composable
fun MetaText(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = TextFaint,
        fontSize = 15.sp,
        fontFamily = MonoFont,
        textAlign = TextAlign.Center,
        modifier = modifier,
    )
}

/**
 * Кнопки под обложкой: «Играть» и «Вперемешку» крупно в один ряд, остальные действия —
 * круглые иконки с подписями во втором ряду ([tiles] добавляет свои плитки в конец ряда).
 */
@Composable
fun PlayActions(items: List<PlayItem>, tiles: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {}) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NiaButton(tr("Играть"), "play", accent = true, enabled = items.isNotEmpty(), modifier = Modifier.weight(1f)) {
                PlayerController.playQueue(items, 0)
            }
            NiaButton(tr("Вперемешку"), "shuffle", enabled = items.isNotEmpty(), modifier = Modifier.weight(1f)) {
                PlayerController.playQueue(items.shuffled(), 0)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Top) {
            ActionTile("next", tr("Следующим"), enabled = items.isNotEmpty()) { PlayerController.playNext(items) }
            ActionTile("plus", tr("В очередь"), enabled = items.isNotEmpty()) { PlayerController.addToQueue(items) }
            tiles()
        }
    }
}

/** Круглая кнопка-иконка с короткой подписью под ней. */
@Composable
fun androidx.compose.foundation.layout.RowScope.ActionTile(icon: String, label: String, enabled: Boolean = true, tint: Color = TextPrimary, onClick: () -> Unit) {
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.88f else 1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy), label = "tile-press")
    Column(
        Modifier
            .weight(1f, fill = false)
            .width(76.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
            .padding(vertical = 4.dp)
            .alpha(if (enabled) 1f else 0.4f),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier.size(48.dp).scale(scale).clip(CircleShape).background(Elevated).border(1.dp, Border, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            PIcon(icon, 20.dp, tint)
        }
        Text(label, color = TextFaint, fontSize = 11.sp, fontFamily = MonoFont, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
fun EqIndicator(color: Color = Accent) {
    val transition = rememberInfiniteTransition(label = "eq")
    Row(
        Modifier.height(14.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        for (i in 0 until 3) {
            val height by transition.animateFloat(
                initialValue = 4f,
                targetValue = 14f,
                animationSpec = infiniteRepeatable(tween(450, delayMillis = i * 150), RepeatMode.Reverse),
                label = "bar$i",
            )
            Box(
                Modifier
                    .width(3.dp)
                    .height(height.dp)
                    .background(color),
            )
        }
    }
}

fun LazyListScope.trackItems(
    items: List<PlayItem>,
    showCover: Boolean = false,
    showAlbum: Boolean = false,
    numbers: Boolean = true,
    keyPrefix: String = "t",
    onPlay: (Int) -> Unit = { index -> PlayerController.playQueue(items, index) },
) {
    val multiDisc = items.mapNotNull { it.discNo ?: 1 }.toSet().size > 1
    items.forEachIndexed { index, item ->
        val disc = item.discNo ?: 1
        val previousDisc = if (index > 0) items[index - 1].discNo ?: 1 else -1
        if (multiDisc && disc != previousDisc) {
            item(key = "$keyPrefix-disc-$disc-$index") {
                Text(
                    text = trf("Диск {}", disc),
                    color = TextFaint,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = MonoFont,
                    modifier = Modifier.padding(start = 16.dp, top = 18.dp, bottom = 6.dp),
                )
            }
        }
        item(key = "$keyPrefix-$index-${item.key}") {
            TrackRow(
                item = item,
                number = if (numbers) item.trackNo ?: (index + 1) else null,
                showCover = showCover,
                showAlbum = showAlbum,
                onClick = { onPlay(index) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrackRow(
    item: PlayItem,
    number: Int?,
    showCover: Boolean,
    showAlbum: Boolean,
    onClick: () -> Unit,
) {
    val state by PlayerController.state.collectAsState()
    val current = state.current
    val active = current != null && sameTrack(current, item)
    var menu by remember { mutableStateOf(false) }
    val swipe = rememberQueueSwipe(item)
    Box(
        Modifier.swipeMotion()
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(10.dp)),
    ) {
    QueueSwipeHint(swipe, Modifier.matchParentSize())
    Row(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { translationX = swipe.offset.value }
            .queueSwipe(swipe)
            .background(if (active) AccentSoft else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = { menu = true })
            .heightIn(min = 52.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(if (showCover) 44.dp else 32.dp), contentAlignment = Alignment.Center) {
            if (showCover) {
                CoverImage(uri = item.cover, modifier = Modifier.size(40.dp), radius = 4)
                if (active && state.isPlaying) {
                    Box(
                        Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.Black.copy(alpha = 0.45f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        EqIndicator()
                    }
                }
            } else if (active && state.isPlaying) {
                EqIndicator()
            } else {
                Text(
                    text = number?.toString().orEmpty(),
                    color = TextFaint,
                    fontSize = 15.sp,
                    fontFamily = MonoFont,
                )
            }
        }
        Column(
            Modifier
                .weight(1f)
                .padding(start = 12.dp, end = 8.dp),
        ) {
            Text(
                text = item.title,
                color = if (active) Accent else TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = MonoFont,
                letterSpacing = (-0.1).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.isYoutube) {
                    YtBadge()
                }
                val album = item.album
                val sub = if (showAlbum && !album.isNullOrBlank()) "${item.artist} · $album" else item.artist
                Text(
                    text = sub,
                    color = TextFaint,
                    fontSize = 13.sp,
                    fontFamily = MonoFont,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        SourceMark(item)
        Text(
            text = formatDuration(item.duration).let { if (it == "—") "" else it },
            color = TextFaint,
            fontSize = 14.sp,
            fontFamily = MonoFont,
            textAlign = TextAlign.End,
            modifier = Modifier.width(52.dp),
        )
    }
    }
    if (menu) {
        TrackMenu(item, onDismiss = { menu = false })
    }
}

@Composable
private fun SourceMark(item: PlayItem) {
    val icon = when {
        item.source == Source.LOCAL -> "phone"
        item.source == Source.PEER -> "peer"
        else -> null
    }
    if (icon != null) {
        PIcon(icon, 15.dp, Overlay1)
    }
}

fun sameTrack(a: PlayItem, b: PlayItem): Boolean {
    if (a.key == b.key) {
        return true
    }
    val remote = a.remoteId
    if (remote != null && b.remoteId == remote && !a.isYoutube && !b.isYoutube) {
        return true
    }
    val local = a.localId
    return local != null && b.localId == local
}

fun albumNav(item: PlayItem): NavTarget? {
    val local = item.localAlbumId
    if (local != null) {
        return NavTarget.Album(id = local, title = item.album.orEmpty(), artist = item.artist, cover = item.cover)
    }
    val ytmAlbum = item.ytmAlbumId
    if (item.isYoutube && ytmAlbum != null) {
        return NavTarget.YtmAlbum(browseId = ytmAlbum, title = item.album.orEmpty(), thumbnail = item.cover)
    }
    val peerUrl = item.peerUrl
    if (item.isPeer && peerUrl != null) {
        val remote = item.albumId
        if (remote != null) {
            return NavTarget.PeerAlbum(
                id = remote,
                title = item.album.orEmpty(),
                artist = item.artist,
                cover = item.cover,
                peerUrl = peerUrl,
                peerName = item.peerName.orEmpty(),
            )
        }
        return null
    }
    val remote = item.albumId
    if (remote != null && !item.isYoutube) {
        return NavTarget.Album(id = remote, title = item.album.orEmpty(), artist = item.artist, cover = item.cover)
    }
    return null
}

fun artistNav(item: PlayItem): NavTarget? {
    val local = item.localArtistId
    if (local != null) {
        return NavTarget.Artist(id = local, name = item.artist)
    }
    val ytmArtist = item.ytmArtistId
    if (item.isYoutube && ytmArtist != null) {
        return NavTarget.YtmArtist(browseId = ytmArtist, name = item.artist)
    }
    if (item.isPeer) {
        return null
    }
    val remote = item.artistId
    if (remote != null && !item.isYoutube) {
        return NavTarget.Artist(id = remote, name = item.artist)
    }
    return null
}

@Composable
fun BackBar(title: String? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(22.dp))
                .clickable { App.pop() },
            contentAlignment = Alignment.Center,
        ) {
            PIcon("back", 24.dp, TextPrimary)
        }
        Text(
            text = title.orEmpty(),
            color = TextPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = MonoFont,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            trailing()
        }
    }
}

@Composable
fun BackFrame(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        BackBar()
        Box(Modifier.fillMaxWidth().weight(1f)) {
            content()
        }
    }
}
