package ru.ponos.music.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

import androidx.compose.ui.Modifier
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.ponos.music.App
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.library.AlbumEntry
import ru.ponos.music.ui.library.ArtistMosaic
import ru.ponos.music.ui.library.Chip
import ru.ponos.music.ui.library.LibraryData
import ru.ponos.music.ui.theme.DisplayFont
import ru.ponos.music.ui.theme.Overlay1
import ru.ponos.music.ui.theme.TextPrimary

private enum class AlbumSort(val label: String) { ADDED("Новые"), ARTIST("Артист"), TITLE("Название"), YEAR("Год") }

@Composable
fun AlbumsScreen() {
    var sort by rememberSaveable { mutableStateOf(AlbumSort.ADDED) }
    val libraryTick by App.libraryTick
    val remote by App.remoteAlbumsCache
    LaunchedEffect(Unit) {
        App.refreshRemoteAlbums()
    }
    val albums by produceState<List<AlbumEntry>?>(null, libraryTick, remote) {
        value = LibraryData.albums()
    }
    val sorted = remember(albums, sort) {
        val list = albums ?: emptyList()
        when (sort) {
            AlbumSort.ADDED -> list.sortedByDescending { it.addedAt }
            AlbumSort.ARTIST -> list.sortedWith(compareBy({ it.artist.lowercase() }, { it.year ?: 0 }))
            AlbumSort.TITLE -> list.sortedBy { it.title.lowercase() }
            AlbumSort.YEAR -> list.sortedByDescending { it.year ?: 0 }
        }
    }
    val mosaic = remember(albums) { (albums ?: emptyList()).take(16).mapNotNull { it.cover } }
    Box(Modifier.fillMaxSize()) {
        ArtistMosaic(mosaic)
        LazyColumn(
            Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "title") {
                PageTitle("Альбомы", if (albums != null) sorted.size else null)
            }
            item(key = "sorts") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(bottom = 10.dp),
                ) {
                    items(AlbumSort.entries) { option ->
                        Chip(option.label, option == sort) { sort = option }
                    }
                }
            }
            if (albums == null) {
                item { LoadingView(Modifier.padding(vertical = 48.dp)) }
            } else {
                albumRows(sorted, "albums-$sort", stylized = true)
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
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 14.dp),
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

