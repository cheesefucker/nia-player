package cheese.nia.player.ui.library

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import cheese.nia.player.App
import cheese.nia.player.NavTarget
import cheese.nia.player.data.AppSettings
import cheese.nia.player.data.api.Album
import cheese.nia.player.data.db.LocalDb
import cheese.nia.player.data.peers.PeerCatalog
import cheese.nia.player.player.PlayItem
import cheese.nia.player.player.PlayerController
import cheese.nia.player.ui.components.CoverImage
import cheese.nia.player.ui.components.MiniCover
import cheese.nia.player.ui.cover.CoverColor
import cheese.nia.player.ui.theme.Crust
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary
import cheese.nia.player.i18n.trf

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
            else -> "a$title:$artist"
        }

    fun nav(): NavTarget {
        val local = localId
        if (local != null) {
            return NavTarget.Album(id = local, title = title, artist = artist, cover = cover, year = year, trackCount = trackCount, duration = duration)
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
        return NavTarget.Album(id = 0L, title = title, artist = artist, cover = cover, year = year, trackCount = trackCount, duration = duration)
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
            )
        }

        fun fromPeer(album: cheese.nia.player.data.peers.PeerAlbum): AlbumEntry {
            return AlbumEntry(
                title = album.title,
                artist = album.artist,
                cover = if (album.hasCover) cheese.nia.player.data.peers.PeerCatalog.coverUrl(album.peerUrl, album.id) else null,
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
            emptyList()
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
