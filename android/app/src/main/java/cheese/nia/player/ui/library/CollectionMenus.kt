package cheese.nia.player.ui.library

import androidx.compose.runtime.Composable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import cheese.nia.player.App
import cheese.nia.player.NavTarget
import cheese.nia.player.data.local.ArtistPhotos
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trf
import cheese.nia.player.data.Sources
import cheese.nia.player.data.api.YtmAlbumCard
import cheese.nia.player.data.api.YtmArtistCard
import cheese.nia.player.player.PlayItem

@Composable
fun AlbumMenu(album: AlbumEntry, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val meta = listOfNotNull(
        album.year?.toString(),
        album.trackCount.takeIf { it > 0 }?.let { cheese.nia.player.i18n.trn("{} треков", it) },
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
    val localId = album.localId
    if (localId != null && !album.isPeer) {
        links.add(MenuLinkItem("share", tr("Поделиться"), tr("zip-архивом в мессенджер или другое приложение"), false) {
            onDismiss()
            cheese.nia.player.data.share.LibraryShare.shareAlbum(context, localId)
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
    val photo = if (artist.localId != null) ArtistPhotos.photo(artist.name) else null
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
    val local = artist.localId ?: return emptyList()
    return App.db.localTracksByArtist(local, true).map { PlayItem.fromLocal(it) }
}

private fun openAlbumArtist(album: AlbumEntry) {
    val local = album.localId
    if (local != null) {
        val first = App.db.albumArtists(local).firstOrNull()
        if (first != null) {
            App.navigate(NavTarget.Artist(id = first.first, name = first.second))
            return
        }
    }
    val key = cheese.nia.player.data.db.LibraryBuilder.artistMergeKey(album.artist)
    val localArtist = App.db.localArtists().firstOrNull { cheese.nia.player.data.db.LibraryBuilder.artistMergeKey(it.name) == key }
    if (localArtist != null) {
        App.navigate(NavTarget.Artist(id = localArtist.id, name = localArtist.name))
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
        cheese.nia.player.data.local.PhoneDownloads.addYoutubeAlbum(album.browse_id, page.title, page.artist, page.thumbnail, page.tracks)
    }
}
