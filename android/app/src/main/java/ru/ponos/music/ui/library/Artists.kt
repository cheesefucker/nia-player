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
import ru.ponos.music.ui.components.MiniCover
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary

data class ArtistEntry(
    val name: String,
    val cover: String?,
    val albumCount: Int,
    val localId: Long?,
    val remoteId: Long?,
) {
    val key: String
        get() = if (localId != null) "l$localId" else "r$remoteId"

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
    }
}

suspend fun mergedArtists(local: List<LocalDb.LocalArtist>, remote: List<Artist>): List<ArtistEntry> {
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
        enriched + remoteEntries
    }
}

@Composable
fun ArtistCard(artist: ArtistEntry, modifier: Modifier = Modifier, onClick: () -> Unit = { App.navigate(artist.nav()) }) {
    Column(
        modifier.swipeMotion()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .shadow(12.dp, RoundedCornerShape(12.dp)),
        ) {
            CoverImage(uri = artist.cover, modifier = Modifier.fillMaxSize(), radius = 12)
            if (AppSettings.stylizedCovers && artist.cover != null) {
                MiniCover(artist.cover, modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)))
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
        if (artist.albumCount > 0) {
            Text(
                text = "${artist.albumCount} альб.",
                color = TextFaint,
                fontSize = 13.sp,
                fontFamily = MonoFont,
                maxLines = 1,
                modifier = Modifier.padding(top = 3.dp, bottom = 4.dp),
            )
        }
    }
}
