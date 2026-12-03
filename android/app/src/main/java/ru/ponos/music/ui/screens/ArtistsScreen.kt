package ru.ponos.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.data.db.LibraryBuilder
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.library.ArtistCard
import ru.ponos.music.ui.library.ArtistEntry
import ru.ponos.music.ui.library.ArtistMosaic
import ru.ponos.music.ui.library.mergedArtists
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.Border
import ru.ponos.music.ui.theme.Elevated
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.Overlay1
import ru.ponos.music.ui.theme.TextPrimary

@Composable
fun ArtistsScreen() {
    var filter by rememberSaveable { mutableStateOf("") }
    val libraryTick by App.libraryTick
    val remote by App.remoteArtistsCache
    LaunchedEffect(Unit) {
        App.refreshRemoteArtists()
    }
    val artists by produceState<List<ArtistEntry>?>(null, libraryTick, remote) {
        val local = withContext(Dispatchers.IO) { App.db.localArtists() }
        value = mergedArtists(local, remote?.items ?: emptyList()).sortedBy { it.name.lowercase() }
    }
    val visible = remember(artists, filter) {
        val words = LibraryBuilder.normalize(filter).split(' ').filter { it.isNotEmpty() }
        (artists ?: emptyList()).filter { artist ->
            val name = LibraryBuilder.normalize(artist.name)
            words.all { name.contains(it) }
        }
    }
    val mosaic = remember(artists) { (artists ?: emptyList()).mapNotNull { it.cover }.take(16) }
    Box(Modifier.fillMaxSize()) {
        ArtistMosaic(mosaic)
        LazyColumn(
            Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "title") { PageTitle("Артисты", if (artists != null) visible.size else null) }
            item(key = "filter") { FilterField(filter) { filter = it } }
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
    }
}

@Composable
fun FilterField(value: String, onValue: (String) -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
            .background(Elevated, shape)
            .border(1.dp, Border, shape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        if (value.isEmpty()) {
            Text("Фильтр", color = Overlay1, fontSize = 15.sp, fontFamily = MonoFont)
        }
        BasicTextField(
            value = value,
            onValueChange = onValue,
            singleLine = true,
            textStyle = TextStyle(color = TextPrimary, fontSize = 15.sp, fontFamily = MonoFont),
            cursorBrush = SolidColor(Accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
