package cheese.nia.player.ui.screens

import cheese.nia.player.ui.library.screenPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import cheese.nia.player.App
import cheese.nia.player.data.peers.PeerCatalog
import cheese.nia.player.ui.components.LoadingView
import cheese.nia.player.ui.library.ArtistCard
import cheese.nia.player.ui.library.ArtistEntry
import cheese.nia.player.ui.library.FastScroll
import cheese.nia.player.ui.library.ScrollToTopButton
import cheese.nia.player.ui.library.mergedArtists
import cheese.nia.player.i18n.tr

@Composable
fun ArtistsScreen() {
    val libraryTick by App.libraryTick
    val revision = PeerCatalog.revision.value
    LaunchedEffect(Unit) {
        PeerCatalog.refresh()
    }
    val artists by produceState<List<ArtistEntry>?>(null, libraryTick, revision) {
        val local = withContext(Dispatchers.IO) { App.db.localArtists() }
        value = mergedArtists(local, PeerCatalog.searchArtists("")).sortedBy { it.name.lowercase() }
    }
    val visible = artists ?: emptyList()
    val letters = remember(artists) { cheese.nia.player.ui.library.letterIndex(visible.map { it.name }, 2, 1) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val padding = screenPadding()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = padding,
        ) {
            item(key = "title") { PageTitle(tr("Артисты"), if (artists != null) visible.size else null) }
            if (artists == null) {
                item { LoadingView(Modifier.padding(vertical = 48.dp)) }
            } else {
                visible.chunked(2).forEachIndexed { index, row ->
                    item(key = "row-$index") {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            for (artist in row) {
                                ArtistCard(artist, Modifier.weight(1f))
                            }
                            if (row.size < 2) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
        FastScroll(listState, letters, padding.calculateTopPadding() + 84.dp, padding.calculateBottomPadding() + 12.dp)
        ScrollToTopButton(listState, padding.calculateBottomPadding() + 16.dp)
    }
}
