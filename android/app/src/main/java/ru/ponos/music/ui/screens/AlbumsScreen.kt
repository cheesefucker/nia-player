package ru.ponos.music.ui.screens

import ru.ponos.music.ui.library.screenPadding
import ru.ponos.music.ui.library.swipeMotion
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.ponos.music.App
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.library.AlbumEntry
import ru.ponos.music.ui.library.LibraryData
import ru.ponos.music.ui.theme.DisplayFont
import ru.ponos.music.ui.theme.Overlay1
import ru.ponos.music.ui.theme.TextPrimary

@Composable
fun AlbumsScreen() {
    val libraryTick by App.libraryTick
    val remote by App.remoteAlbumsCache
    LaunchedEffect(Unit) {
        App.refreshRemoteAlbums()
    }
    val albums by produceState<List<AlbumEntry>?>(null, libraryTick, remote) {
        value = LibraryData.albums()
    }
    val sorted = remember(albums) {
        (albums ?: emptyList()).sortedWith(compareBy({ it.title.lowercase() }, { it.artist.lowercase() }))
    }
    val mosaic = remember(albums) { (albums ?: emptyList()).take(16).mapNotNull { it.cover } }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = screenPadding(),
        ) {
            item(key = "title") {
                PageTitle("Альбомы", if (albums != null) sorted.size else null)
            }
            if (albums == null) {
                item { LoadingView(Modifier.padding(vertical = 48.dp)) }
            } else {
                albumRows(sorted, "albums", stylized = true)
            }
        }
    }
}

@Composable
fun PageTitle(title: String, count: Int?) {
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
        modifier = Modifier.swipeMotion().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 14.dp),
    )
}

fun plural(count: Int, one: String, few: String, many: String): String {
    val mod10 = count % 10
    val mod100 = count % 100
    return when {
        mod10 == 1 && mod100 != 11 -> one
        mod10 in 2..4 && (mod100 !in 12..14) -> few
        else -> many
    }
}

