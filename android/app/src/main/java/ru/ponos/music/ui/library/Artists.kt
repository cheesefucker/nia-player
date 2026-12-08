package ru.ponos.music.ui.library

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.Artist
import ru.ponos.music.data.db.LibraryBuilder
import ru.ponos.music.data.db.LocalDb
import ru.ponos.music.data.AppSettings
import ru.ponos.music.ui.components.CoverImage
import ru.ponos.music.data.local.ArtistPhotos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import ru.ponos.music.ui.components.MiniCover
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary
import ru.ponos.music.i18n.trf

data class ArtistEntry(
    val name: String,
    val cover: String?,
    val albumCount: Int,
    val localId: Long?,
    val remoteId: Long?,
    val peerId: String? = null,
    val peerName: String? = null,
    val peerUrl: String? = null,
) {
    val isPeer: Boolean
        get() = peerUrl != null

    val key: String
        get() = when {
            localId != null -> "l$localId"
            isPeer -> "p$peerName:$name"
            else -> "r$remoteId"
        }

    fun nav(): NavTarget {
        val local = localId
        if (local != null) {
            return NavTarget.Artist(id = local, name = name, cover = cover, local = true)
        }
        return NavTarget.Artist(id = remoteId ?: 0L, name = name, cover = cover)
    }

    companion object {
        fun fromLocal(artist: LocalDb.LocalArtist): ArtistEntry {
            return ArtistEntry(artist.name, artist.coverPath, artist.albumCount, artist.id, null)
        }

        fun fromRemote(artist: Artist): ArtistEntry {
            val coverAlbum = artist.cover_album_id
            return ArtistEntry(
                name = artist.name,
                cover = if (coverAlbum != null) Api.albumCoverUrl(coverAlbum) else null,
                albumCount = artist.album_count,
                localId = null,
                remoteId = artist.id,
            )
        }

        fun fromPeer(artist: ru.ponos.music.data.peers.PeerArtist): ArtistEntry {
            return ArtistEntry(
                name = artist.name,
                cover = null,
                albumCount = artist.albumCount,
                localId = null,
                remoteId = null,
                peerId = artist.peerId,
                peerName = artist.peerName,
                peerUrl = artist.peerUrl,
            )
        }
    }
}

suspend fun mergedArtists(
    local: List<LocalDb.LocalArtist>,
    remote: List<Artist>,
    peers: List<ru.ponos.music.data.peers.PeerArtist> = emptyList(),
): List<ArtistEntry> {
    return withContext(Dispatchers.Default) {
        val localEntries = local.map { ArtistEntry.fromLocal(it) }
        val remoteByKey = remote.associateBy { LibraryBuilder.artistMergeKey(it.name) }
        val enriched = localEntries.map { entry ->
            val match = remoteByKey[LibraryBuilder.artistMergeKey(entry.name)]
            if (entry.cover == null && match != null) entry.copy(cover = ArtistEntry.fromRemote(match).cover) else entry
        }
        val localKeys = local.map { LibraryBuilder.artistMergeKey(it.name) }.toSet()
        val remoteEntries = remote
            .filter { LibraryBuilder.artistMergeKey(it.name) !in localKeys }
            .map { ArtistEntry.fromRemote(it) }
        val coveredKeys = localKeys + remote.map { LibraryBuilder.artistMergeKey(it.name) }.toSet()
        val peerEntries = peers
            .filter { LibraryBuilder.artistMergeKey(it.name) !in coveredKeys }
            .map { ArtistEntry.fromPeer(it) }
        enriched + remoteEntries + peerEntries
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ArtistCard(
    artist: ArtistEntry,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit = { if (!artist.isPeer) App.navigate(artist.nav()) },
) {
    val hasMenu = onLongClick == null && (artist.localId != null || artist.remoteId != null || artist.isPeer)
    var menu by remember { mutableStateOf(false) }
    if (menu) {
        ArtistMenu(artist, onDismiss = { menu = false })
    }
    Column(
        modifier.swipeMotion()
            .clip(RoundedCornerShape(12.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick ?: if (hasMenu) ({ menu = true }) else null),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .shadow(12.dp, RoundedCornerShape(12.dp)),
        ) {
            val photo = if (artist.localId != null || artist.remoteId != null) ArtistPhotos.photo(artist.name) else null
            val image = photo ?: artist.cover
            if (image == null) {
                ArtistPlaceholder(artist.name, Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)))
            } else {
                CoverImage(uri = image, modifier = Modifier.fillMaxSize(), radius = 12)
                if (AppSettings.stylizedCovers) {
                    MiniCover(image, modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = artist.name,
            color = TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = MonoFont,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (artist.isPeer) {
            Spacer(Modifier.height(4.dp))
            PeerBadge(name = artist.peerName.orEmpty(), modifier = Modifier.fillMaxWidth())
        }
        if (artist.albumCount > 0) {
            Text(
                text = trf("{} альб.", artist.albumCount),
                color = TextFaint,
                fontSize = 13.sp,
                fontFamily = MonoFont,
                maxLines = 1,
                modifier = Modifier.padding(top = 3.dp, bottom = 4.dp),
            )
        }
    }
}

@Composable
fun ArtistPlaceholder(name: String, modifier: Modifier = Modifier) {
    val hue = remember(name) { nameHue(name) }
    val letters = remember(name) { initials(name) }
    val top = Color.hsl(hue, 0.42f, 0.30f)
    val bottom = Color.hsl((hue + 40f) % 360f, 0.28f, 0.11f)
    val glow = Color.hsl(hue, 0.45f, 0.36f, 0.85f)
    val figure = Color.hsl(hue, 0.40f, 0.78f, 0.16f)
    val text = Color.hsl(hue, 0.50f, 0.86f, 0.75f)
    BoxWithConstraints(
        modifier.background(Brush.linearGradient(listOf(top, bottom), start = Offset.Zero, end = Offset.Infinite)),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Brush.radialGradient(listOf(glow, Color.Transparent), center = Offset(size.width * 0.2f, size.height * 0.1f), radius = size.width * 0.9f))
            val width = size.width * 0.78f
            val left = (size.width - width) / 2f
            val unit = width / 100f
            val bottomY = size.height
            drawCircle(figure, radius = 17f * unit, center = Offset(left + 50f * unit, bottomY - 60f * unit))
            val body = Path().apply {
                moveTo(left + 14f * unit, bottomY)
                cubicTo(left + 14f * unit, bottomY - 21f * unit, left + 30f * unit, bottomY - 35f * unit, left + 50f * unit, bottomY - 35f * unit)
                cubicTo(left + 70f * unit, bottomY - 35f * unit, left + 86f * unit, bottomY - 21f * unit, left + 86f * unit, bottomY)
                close()
            }
            drawPath(body, figure)
        }
        Text(
            text = letters,
            color = text,
            fontSize = (maxWidth.value * 0.09f).coerceIn(11f, 18f).sp,
            fontWeight = FontWeight.Bold,
            fontFamily = MonoFont,
            letterSpacing = 0.6.sp,
            modifier = Modifier.padding(start = maxWidth * 0.07f, top = maxWidth * 0.06f),
        )
    }
}

private fun nameHue(name: String): Float {
    var hash = 0L
    for (ch in name) {
        hash = (hash * 31 + ch.code) and 0xffffffffL
    }
    return (hash % 360).toFloat()
}

private fun initials(name: String): String {
    val words = name.replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) {
        return "♪"
    }
    if (words.size == 1) {
        return words[0].take(2).uppercase()
    }
    return (words[0].take(1) + words[1].take(1)).uppercase()
}
