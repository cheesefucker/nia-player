package cheese.nia.player.ui.screens

import cheese.nia.player.ui.library.screenPadding
import cheese.nia.player.ui.library.swipeMotion
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import cheese.nia.player.ui.components.PIcon
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cheese.nia.player.App
import cheese.nia.player.ui.components.LoadingView
import cheese.nia.player.ui.library.AlbumEntry
import cheese.nia.player.ui.library.FastScroll
import cheese.nia.player.ui.library.ScrollToTopButton
import cheese.nia.player.ui.library.LibraryData
import cheese.nia.player.ui.theme.DisplayFont
import cheese.nia.player.ui.theme.Overlay1
import cheese.nia.player.ui.theme.TextPrimary
import cheese.nia.player.i18n.tr

@Composable
fun AlbumsScreen() {
    val libraryTick by App.libraryTick
    val revision = cheese.nia.player.data.peers.PeerCatalog.revision.value
    val albums by produceState<List<AlbumEntry>?>(null, libraryTick, revision) {
        value = LibraryData.albums()
    }
    val sorted = remember(albums) {
        (albums ?: emptyList()).sortedWith(compareBy({ it.title.lowercase() }, { it.artist.lowercase() }))
    }
    val letters = remember(sorted) { cheese.nia.player.ui.library.letterIndex(sorted.map { it.title }, 2, 1) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val padding = screenPadding()
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = padding,
        ) {
            item(key = "title") {
                PageTitle(tr("Альбомы"), if (albums != null) sorted.size else null)
            }
            if (albums == null) {
                item { LoadingView(Modifier.padding(vertical = 48.dp)) }
            } else {
                albumRows(sorted, "albums", stylized = true)
            }
        }
        FastScroll(listState, letters, padding.calculateTopPadding() + 84.dp, padding.calculateBottomPadding() + 12.dp)
        ScrollToTopButton(listState, padding.calculateBottomPadding() + 16.dp)
    }
}

@Composable
fun PageTitle(title: String, count: Int?, back: Boolean = false) {
    Row(
        modifier = Modifier.swipeMotion().padding(start = if (back) 4.dp else 16.dp, end = 16.dp, top = 20.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (back) {
            Box(
                Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable { App.pop() },
                contentAlignment = Alignment.Center,
            ) {
                PIcon("back", 26.dp, TextPrimary)
            }
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = buildAnnotatedString {
                append(title)
                if (count != null) {
                    append("  ")
                    pushStyle(SpanStyle(fontSize = 16.sp, color = Overlay1, fontWeight = FontWeight.SemiBold))
                    append(count.toString())
                    pop()
                }
            },
            color = TextPrimary,
            fontSize = 32.sp,
            fontWeight = FontWeight.ExtraBold,
            fontFamily = DisplayFont,
            letterSpacing = (-0.6).sp,
        )
    }
}

