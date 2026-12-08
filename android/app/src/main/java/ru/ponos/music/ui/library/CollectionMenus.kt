package ru.ponos.music.ui.library

import androidx.compose.runtime.Composable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.local.ArtistPhotos
import ru.ponos.music.data.sync.AlbumDownloads
import ru.ponos.music.i18n.tr
import ru.ponos.music.i18n.trf
import ru.ponos.music.data.Sources
import ru.ponos.music.data.api.YtmAlbumCard
import ru.ponos.music.data.api.YtmArtistCard
import ru.ponos.music.player.PlayItem

@Composable
fun AlbumMenu(album: AlbumEntry, onDismiss: () -> Unit) {
    val meta = listOfNotNull(
        album.year?.toString(),
        album.trackCount.takeIf { it > 0 }?.let { ru.ponos.music.i18n.trn("{} треков", it) },
    ).joinToString(" · ")
    val links = ArrayList<MenuLinkItem>()
    links.add(MenuLinkItem("albums", tr("К альбому"), album.title, true) {
        onDismiss()
        App.navigate(album.nav())
    })
    if (!album.isPeer && album.artist.isNotBlank()) {
        links.add(MenuLinkItem("artists", tr("К артисту"), album.artist, true) {
            onDismiss()
            openAlbumArtist(album)
        })
    }
    links.add(searchLink("${album.artist} ${album.title}".trim(), false, onDismiss))
    val remote = album.remoteId
    if (remote != null && !album.onPhone && !album.isPeer) {
        links.add(MenuLinkItem("download", tr("Скачать на телефон"), null, false) {
            AlbumDownloads.download(remote)
            onDismiss()
        })
    }
    MenuSheet(
        onDismiss = onDismiss,
        header = { MenuHeader(album.cover, album.title, album.artist, meta) },
        tiles = collectionTiles({ loadAlbumItems(album) }, onDismiss),
        links = links,
    )
}

@Composable
fun ArtistMenu(artist: ArtistEntry, onDismiss: () -> Unit) {
    val photo = if (artist.localId != null || artist.remoteId != null) ArtistPhotos.photo(artist.name) else null
    val tiles = if (artist.isPeer) emptyList() else collectionTiles({ loadArtistItems(artist) }, onDismiss)
    val links = if (artist.isPeer) {
        listOf(searchLink(artist.name, false, onDismiss))
    } else {
        listOf(
            MenuLinkItem("artists", tr("К артисту"), artist.name, true) {
                onDismiss()
                App.navigate(artist.nav())
            },
            searchLink(artist.name, false, onDismiss),
        )
    }
    MenuSheet(
        onDismiss = onDismiss,
        header = {
            MenuHeader(
                cover = photo ?: artist.cover,
                title = artist.name,
                subtitle = if (artist.albumCount > 0) trf("{} альб.", artist.albumCount) else tr("Артист"),
                meta = null,
                round = true,
            )
        },
        tiles = tiles,
        links = links,
    )
}

private fun loadArtistItems(artist: ArtistEntry): List<PlayItem> {
    val local = artist.localId
    if (local != null) {
        return App.db.localTracksByArtist(local, true).map { PlayItem.fromLocal(it) }
    }
    return App.toPlayItems(Api.artistTracks(artist.remoteId ?: return emptyList()))
}

private fun openAlbumArtist(album: AlbumEntry) {
    val local = album.localId
    if (local != null) {
        val first = App.db.albumArtists(local).firstOrNull()
        if (first != null) {
            App.navigate(NavTarget.Artist(id = first.first, name = first.second, local = true))
            return
        }
    }
    val key = ru.ponos.music.data.db.LibraryBuilder.artistMergeKey(album.artist)
    val localArtist = App.db.localArtists().firstOrNull { ru.ponos.music.data.db.LibraryBuilder.artistMergeKey(it.name) == key }
    if (localArtist != null) {
        App.navigate(NavTarget.Artist(id = localArtist.id, name = localArtist.name, local = true))
        return
    }
    val remoteArtist = App.remoteArtistsCache.value?.items?.firstOrNull { ru.ponos.music.data.db.LibraryBuilder.artistMergeKey(it.name) == key }
    if (remoteArtist != null) {
        App.navigate(NavTarget.Artist(id = remoteArtist.id, name = remoteArtist.name))
    }
}

@Composable
fun YtmAlbumMenu(album: YtmAlbumCard, onDismiss: () -> Unit) {
    val meta = listOfNotNull(album.type, album.year).joinToString(" · ")
    val load: suspend () -> List<PlayItem> = { Sources.ytmAlbum(album.browse_id).tracks.map { PlayItem.fromRemote(it) } }
    MenuSheet(
        onDismiss = onDismiss,
        header = { MenuHeader(album.thumbnail, album.title, album.artist, meta, youtube = true) },
        tiles = collectionTiles(load, onDismiss),
        links = listOf(
            MenuLinkItem("albums", tr("К альбому"), album.title, true) {
                onDismiss()
                App.navigate(NavTarget.YtmAlbum(album.browse_id, album.title, album.thumbnail))
            },
            searchLink("${album.artist} ${album.title}".trim(), true, onDismiss),
            MenuLinkItem("download", tr("Скачать в библиотеку"), null, false) {
                onDismiss()
                downloadYtmAlbum(album)
            },
        ),
    )
}

@Composable
fun YtmArtistMenu(artist: YtmArtistCard, onDismiss: () -> Unit) {
    val load: suspend () -> List<PlayItem> = { Sources.ytmArtist(artist.browse_id).songs.map { PlayItem.fromRemote(it) } }
    MenuSheet(
        onDismiss = onDismiss,
        header = { MenuHeader(artist.thumbnail, artist.name, "YouTube Music", null, youtube = true, round = true) },
        tiles = collectionTiles(load, onDismiss),
        links = listOf(
            MenuLinkItem("artists", tr("К артисту"), artist.name, true) {
                onDismiss()
                App.navigate(NavTarget.YtmArtist(artist.browse_id, artist.name, artist.thumbnail))
            },
            searchLink(artist.name, true, onDismiss),
        ),
    )
}

private val downloadScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

private fun downloadYtmAlbum(album: YtmAlbumCard) {
    downloadScope.launch {
        val page = runCatching { Sources.ytmAlbum(album.browse_id) }.getOrNull() ?: return@launch
        ru.ponos.music.data.local.PhoneDownloads.addYoutubeAlbum(album.browse_id, page.title, page.artist, page.thumbnail, page.tracks)
    }
}
