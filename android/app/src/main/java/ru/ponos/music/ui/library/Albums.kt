package ru.ponos.music.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.api.Album
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.data.peers.PeerCatalog
import ru.ponos.music.player.PlayItem
import ru.ponos.music.player.PlayerController
import ru.ponos.music.ui.components.CoverImage
import ru.ponos.music.ui.components.MiniCover
import ru.ponos.music.ui.components.PIcon
import ru.ponos.music.ui.cover.CoverColor
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.Crust
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.OnAccent
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary
import ru.ponos.music.i18n.trf

data class AlbumEntry(
    val title: String,
    val artist: String,
    val cover: String?,
    val year: Int?,
    val trackCount: Int,
    val duration: Double,
    val addedAt: Long,
    val localId: Long?,
    val remoteId: Long?,
    val editions: Int = 1,
    val onPhone: Boolean = localId != null,
    val onPc: Boolean = remoteId != null,
    val peerId: String? = null,
    val peerName: String? = null,
    val peerUrl: String? = null,
) {
    val isPeer: Boolean
        get() = peerUrl != null

    val key: String
        get() = when {
            localId != null -> "l$localId"
            isPeer -> "p${peerUrl}:${remoteId}"
            else -> "r$remoteId"
        }

    fun nav(): NavTarget {
        val local = localId
        if (local != null) {
            return NavTarget.Album(id = local, title = title, artist = artist, cover = cover, year = year, trackCount = trackCount, duration = duration, local = true)
        }
        val peer = peerUrl
        if (isPeer && peer != null) {
            return NavTarget.PeerAlbum(
                id = remoteId ?: 0L,
                title = title,
                artist = artist,
                cover = cover,
                year = year,
                trackCount = trackCount,
                duration = duration,
                peerUrl = peer,
                peerName = peerName.orEmpty(),
            )
        }
        return NavTarget.Album(id = remoteId ?: 0L, title = title, artist = artist, cover = cover, year = year, trackCount = trackCount, duration = duration)
    }

    companion object {
        fun fromLocal(album: LocalDb.LocalAlbum, fallbackCover: String? = null): AlbumEntry {
            return AlbumEntry(
                title = album.title,
                artist = album.artist,
                cover = album.coverPath ?: fallbackCover,
                year = album.year,
                trackCount = album.trackCount,
                duration = album.duration,
                addedAt = album.addedAt,
                localId = album.id,
                remoteId = null,
                onPhone = true,
                onPc = album.hasRemote || album.pushed,
            )
        }

        fun fromRemote(album: Album): AlbumEntry {
            return AlbumEntry(
                title = album.title,
                artist = album.artist,
                cover = if (album.has_cover == 1) Api.albumCoverUrl(album.id) else null,
                year = album.year,
                trackCount = album.track_count,
                duration = album.duration,
                addedAt = (album.added_at * 1000).toLong(),
                localId = null,
                remoteId = album.id,
                editions = album.edition_count,
            )
        }

        fun fromPeer(album: ru.ponos.music.data.peers.PeerAlbum): AlbumEntry {
            return AlbumEntry(
                title = album.title,
                artist = album.artist,
                cover = if (album.hasCover) ru.ponos.music.data.peers.PeerCatalog.coverUrl(album.peerUrl, album.id) else null,
                year = album.year,
                trackCount = album.trackCount,
                duration = album.duration,
                addedAt = 0L,
                localId = null,
                remoteId = album.id,
                peerId = album.peerId,
                peerName = album.peerName,
                peerUrl = album.peerUrl,
            )
        }
    }
}

private val albumScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

suspend fun loadAlbumItems(album: AlbumEntry): List<PlayItem> {
    return withContext(Dispatchers.IO) {
        val local = album.localId
        if (local != null) {
            App.db.localTracksByAlbum(local).map { PlayItem.fromLocal(it) }
        } else if (album.isPeer) {
            val peerUrl = album.peerUrl.orEmpty()
            val tracks = PeerCatalog.albumTracks(peerUrl, album.remoteId ?: 0L)
            tracks.map { PlayItem.fromPeer(it, peerUrl, album.peerName.orEmpty(), album.cover) }
        } else {
            App.toPlayItems(Api.albumDetail(album.remoteId ?: 0L).tracks)
        }
    }
}

fun playAlbum(album: AlbumEntry) {
    albumScope.launch {
        try {
            val items = loadAlbumItems(album)
            PlayerController.playQueue(items, 0)
        } catch (e: Exception) {
            android.util.Log.w("Albums", "play album failed", e)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AlbumCard(
    album: AlbumEntry,
    showArtist: Boolean = true,
    stylized: Boolean = false,
    remap: List<CoverColor>? = null,
    modifier: Modifier = Modifier,
) {
    var menu by remember { mutableStateOf(false) }
    if (menu) {
        AlbumMenu(album, onDismiss = { menu = false })
    }
    Column(
        modifier.swipeMotion()
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = { App.navigate(album.nav()) }, onLongClick = { menu = true }),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .shadow(12.dp, RoundedCornerShape(12.dp)),
        ) {
            CoverImage(uri = album.cover, modifier = Modifier.fillMaxSize(), radius = 12)
            val showMini = (stylized && AppSettings.stylizedCovers) || remap != null
            if (showMini && album.cover != null) {
                MiniCover(
                    src = album.cover,
                    target = remap,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(12.dp)),
                )
            }
            if (album.editions > 1) {
                Text(
                    text = trf("{} изд.", album.editions),
                    color = TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = MonoFont,
                    modifier = Modifier
                        .padding(8.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Crust.copy(alpha = 0.8f))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
            if (album.isPeer) {
                PeerBadge(name = album.peerName.orEmpty(), modifier = Modifier.align(Alignment.TopEnd).padding(8.dp))
            } else {
                LocationBadge(
                    onPhone = album.onPhone,
                    onPc = album.onPc,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = album.title,
            color = TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = MonoFont,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val sub = if (showArtist) {
            listOfNotNull(album.artist, album.year?.toString()).joinToString(" · ")
        } else {
            album.year?.toString().orEmpty()
        }
        Text(
            text = sub,
            color = TextFaint,
            fontSize = 13.sp,
            fontFamily = MonoFont,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 3.dp, bottom = 4.dp),
        )
    }
}

@Composable
fun LocationBadge(onPhone: Boolean, onPc: Boolean, modifier: Modifier = Modifier) {
    if (!onPhone && !onPc) {
        return
    }
    Row(
        modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Crust.copy(alpha = 0.82f))
            .padding(horizontal = 7.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onPhone) {
            PIcon("phone", 14.dp, if (onPc) TextPrimary else Accent)
        }
        if (onPhone && onPc) {
            Box(
                Modifier
                    .padding(horizontal = 5.dp)
                    .size(width = 1.dp, height = 10.dp)
                    .background(TextFaint.copy(alpha = 0.5f)),
            )
        }
        if (onPc) {
            PIcon("pc", 14.dp, if (onPhone) TextPrimary else TextFaint)
        }
    }
}

@Composable
fun PeerBadge(name: String, modifier: Modifier = Modifier) {
    Text(
        text = name,
        color = TextPrimary,
        fontSize = 12.sp,
        fontFamily = MonoFont,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Crust.copy(alpha = 0.82f))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}
