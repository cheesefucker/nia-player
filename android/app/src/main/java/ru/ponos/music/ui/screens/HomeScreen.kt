package ru.ponos.music.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.YtmAlbumCard
import ru.ponos.music.data.api.YtmArtistCard
import ru.ponos.music.data.api.YtmSearchResponse
import ru.ponos.music.data.db.LibraryBuilder
import ru.ponos.music.player.PlayItem
import ru.ponos.music.player.PlayerController
import ru.ponos.music.ui.components.CoverImage
import ru.ponos.music.ui.components.MiniCover
import ru.ponos.music.ui.components.PIcon
import ru.ponos.music.ui.library.AlbumCard
import ru.ponos.music.ui.library.AlbumEntry
import ru.ponos.music.ui.library.ArtistCard
import ru.ponos.music.ui.library.ArtistEntry
import ru.ponos.music.ui.library.History
import ru.ponos.music.ui.library.LibraryData
import ru.ponos.music.ui.library.LibraryStats
import ru.ponos.music.ui.library.SectionTitle
import ru.ponos.music.ui.library.mergedArtists
import ru.ponos.music.ui.library.playAlbum
import ru.ponos.music.ui.library.trackItems
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.AccentLine
import ru.ponos.music.ui.theme.Base
import ru.ponos.music.ui.theme.DisplayFont
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.OnAccent
import ru.ponos.music.ui.theme.Surface
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

private const val TILE_GAP = 12
private const val MOBILE_TARGET_TILE = 120

private enum class SearchTab { LIBRARY, YTM }

private enum class Reason(val label: String) { PLAYED("слушал"), RELATED("похожее"), RANDOM("") }

private class Pick(val album: AlbumEntry, val reason: Reason)

private class Placement(val column: Int, val row: Int, val width: Int, val height: Int, val delay: Int)

@Composable
fun HomeScreen() {
    var query by rememberSaveable { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf(SearchTab.LIBRARY) }
    val libraryTick by App.libraryTick
    val remote by App.remoteAlbumsCache
    LaunchedEffect(Unit) {
        App.refreshRemoteAlbums()
        App.refreshRemoteArtists()
    }
    val albums by produceState<List<AlbumEntry>?>(null, libraryTick, remote) {
        value = LibraryData.albums()
    }
    val stats by produceState<LibraryStats?>(null, albums) {
        val list = albums
        if (list != null) {
            value = LibraryData.stats(list)
        }
    }
    val pending by App.pendingSearch
    LaunchedEffect(pending) {
        val request = pending
        if (request != null) {
            query = request.first
            tab = if (request.second) SearchTab.YTM else SearchTab.LIBRARY
            App.pendingSearch.value = null
        }
    }
    val trimmed = query.trim()
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding(),
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 14.dp)) {
            SearchBox(query, { query = it }, tab, { tab = it })
            if (trimmed.isEmpty()) {
                Spacer(Modifier.height(14.dp))
                HeroFooter(stats)
            }
        }
        if (trimmed.isEmpty()) {
            val list = albums
            if (list != null) {
                val picks = remember(list) { recommend(list) }
                if (picks.isEmpty()) {
                    Text(
                        "Библиотека пустая. Подключи сервер в настройках или положи музыку в папку Music.",
                        color = TextFaint,
                        fontFamily = MonoFont,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(16.dp),
                    )
                } else {
                    TileWall(picks, Modifier.weight(1f).padding(horizontal = 16.dp).padding(bottom = 16.dp))
                }
            }
        } else if (tab == SearchTab.LIBRARY) {
            LibrarySearch(trimmed, albums ?: emptyList()) { tab = SearchTab.YTM }
        } else {
            YtmSearch(trimmed)
        }
    }
}

@Composable
private fun SearchBox(query: String, onQuery: (String) -> Unit, tab: SearchTab, onTab: (SearchTab) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .shadow(24.dp, shape)
            .clip(shape)
            .background(Base.copy(alpha = 0.82f))
            .border(1.5.dp, if (focused) Accent else TextPrimary.copy(alpha = 0.14f), shape)
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PIcon("search", 22.dp, if (focused) Accent else TextFaint)
            Spacer(Modifier.width(14.dp))
            Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
                if (query.isEmpty()) {
                    Text("артист, альбом или трек", color = ru.ponos.music.ui.theme.Overlay1, fontSize = 17.sp, fontFamily = MonoFont)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQuery,
                    singleLine = true,
                    textStyle = TextStyle(color = TextPrimary, fontSize = 17.sp, fontFamily = MonoFont),
                    cursorBrush = SolidColor(Accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused },
                )
            }
            if (query.isNotEmpty()) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable { onQuery("") },
                    contentAlignment = Alignment.Center,
                ) {
                    PIcon("close", 20.dp, TextFaint)
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(end = 0.dp, top = 2.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(TextPrimary.copy(alpha = 0.07f))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TabButton("Библиотека", tab == SearchTab.LIBRARY, Modifier.weight(1f)) { onTab(SearchTab.LIBRARY) }
            TabButton("YouTube", tab == SearchTab.YTM, Modifier.weight(1f)) { onTab(SearchTab.YTM) }
        }
    }
}

@Composable
private fun TabButton(text: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) Accent else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (active) OnAccent else TextFaint, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
    }
}

@Composable
private fun HeroFooter(stats: LibraryStats?) {
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (stats != null) {
            val parts = listOf(
                stats.artists.toString() to " артистов · ",
                stats.albums.toString() to " альбомов · ",
                stats.tracks.toString() to " треков · ",
                longDuration(stats.duration) to " · ",
                String.format(Locale.US, "%.1f", stats.size / 1024.0 / 1024.0 / 1024.0) to " ГБ",
            )
            Text(
                text = androidx.compose.ui.text.buildAnnotatedString {
                    for ((value, label) in parts) {
                        pushStyle(androidx.compose.ui.text.SpanStyle(color = Accent, fontWeight = FontWeight.Bold))
                        append(value)
                        pop()
                        append(label)
                    }
                },
                color = TextFaint,
                fontSize = 14.sp,
                fontFamily = MonoFont,
            )
        }
        Row(
            Modifier
                .clip(RoundedCornerShape(999.dp))
                .border(1.dp, AccentLine, RoundedCornerShape(999.dp))
                .clickable { scope.launch { playMix() } }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PIcon("dice", 18.dp, Accent)
            Text("микс", color = Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont)
        }
    }
}

private suspend fun playMix() {
    val items = withContext(Dispatchers.IO) {
        val remote = try {
            if (Api.isConfigured()) App.toPlayItems(Api.randomTracks(100)) else emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        remote.ifEmpty { App.db.localTracksAll().shuffled().take(100).map { PlayItem.fromLocal(it) } }
    }
    PlayerController.playQueue(items, 0)
}

private fun recommend(albums: List<AlbumEntry>): List<Pick> {
    val byKey = albums.associateBy { it.key }
    val result = ArrayList<Pick>()
    val used = HashSet<String>()
    fun push(album: AlbumEntry?, reason: Reason) {
        if (album != null && used.add(album.key)) {
            result.add(Pick(album, reason))
        }
    }
    val played = History.read().mapNotNull { byKey[it] }
    played.forEach { push(it, Reason.PLAYED) }
    val artists = played.map { LibraryBuilder.artistMergeKey(it.artist) }.toSet()
    albums.filter { LibraryBuilder.artistMergeKey(it.artist) in artists }.shuffled().forEach { push(it, Reason.RELATED) }
    albums.shuffled().forEach { push(it, Reason.RANDOM) }
    return result
}

private fun pack(columns: Int, rows: Int, seed: Long): List<Placement> {
    val random = java.util.Random(seed)
    val taken = Array(rows) { BooleanArray(columns) }
    fun fits(column: Int, row: Int, width: Int, height: Int): Boolean {
        if (column + width > columns || row + height > rows) {
            return false
        }
        for (y in row until row + height) {
            for (x in column until column + width) {
                if (taken[y][x]) {
                    return false
                }
            }
        }
        return true
    }
    val shapes = listOf(Triple(2, 2, 0.08), Triple(2, 1, 0.12), Triple(1, 2, 0.12), Triple(1, 1, 0.68))
    val placements = ArrayList<Placement>()
    for (row in 0 until rows) {
        for (column in 0 until columns) {
            if (taken[row][column]) {
                continue
            }
            var chosen = 1 to 1
            if (placements.isEmpty() && rows >= 2 && fits(column, row, 2, 2)) {
                chosen = 2 to 2
            } else {
                val roll = random.nextDouble()
                var accumulated = 0.0
                val shape = shapes.firstOrNull { (_, _, weight) ->
                    accumulated += weight
                    roll < accumulated
                }
                if (shape != null && fits(column, row, shape.first, shape.second)) {
                    chosen = shape.first to shape.second
                }
            }
            for (y in row until row + chosen.second) {
                for (x in column until column + chosen.first) {
                    taken[y][x] = true
                }
            }
            placements.add(Placement(column, row, chosen.first, chosen.second, random.nextInt(600)))
        }
    }
    return placements
}

@Composable
private fun TileWall(picks: List<Pick>, modifier: Modifier) {
    val seed = rememberSaveable { System.nanoTime() }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val width = maxWidth.value
        val height = maxHeight.value
        val columns = max(3, ((width + TILE_GAP) / (MOBILE_TARGET_TILE + TILE_GAP)).roundToInt())
        val cell = (width - TILE_GAP * (columns - 1)) / columns
        val rows = max(2, ((height + TILE_GAP) / (cell + TILE_GAP)).roundToInt())
        val cellHeight = (height - TILE_GAP * (rows - 1)) / rows
        val placements = remember(columns, rows, seed) { pack(columns, rows, seed) }
        placements.take(picks.size).forEachIndexed { index, placement ->
            val pick = picks[index]
            val tileWidth = cell * placement.width + TILE_GAP * (placement.width - 1)
            val tileHeight = cellHeight * placement.height + TILE_GAP * (placement.height - 1)
            Tile(
                pick = pick,
                placement = placement,
                modifier = Modifier
                    .offset(x = ((cell + TILE_GAP) * placement.column).dp, y = ((cellHeight + TILE_GAP) * placement.row).dp)
                    .size(tileWidth.dp, tileHeight.dp),
            )
        }
    }
}

@Composable
private fun Tile(pick: Pick, placement: Placement, modifier: Modifier) {
    val album = pick.album
    val scale = remember { Animatable(0.6f) }
    LaunchedEffect(Unit) {
        delay(placement.delay.toLong())
        scale.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessLow))
    }
    val shape = RoundedCornerShape(8.dp)
    val big = placement.width > 1 && placement.height > 1
    val wide = placement.width > 1 && placement.height == 1
    val tall = placement.height > 1 && placement.width == 1
    Box(
        modifier
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                alpha = ((scale.value - 0.6f) / 0.4f).coerceIn(0f, 1f)
            }
            .shadow(14.dp, shape)
            .clip(shape)
            .background(Surface.copy(alpha = 0.85f))
            .border(1.dp, TextPrimary.copy(alpha = if (wide || tall) 0.1f else 0.08f), shape)
            .clickable { App.navigate(album.nav()) },
    ) {
        when {
            wide -> Row(Modifier.fillMaxSize()) {
                TileArt(album, Modifier.fillMaxHeight().aspectRatio(1f))
                TileSideInfo(album, Modifier.weight(1f))
            }
            tall -> Column(Modifier.fillMaxSize()) {
                TileArt(album, Modifier.fillMaxWidth().aspectRatio(1f))
                TileSideInfo(album, Modifier.weight(1f))
            }
            else -> {
                TileArt(album, Modifier.fillMaxSize())
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.4f to Color.Transparent,
                                0.62f to Color.Black.copy(alpha = 0.25f),
                                1f to Color.Black.copy(alpha = 0.82f),
                            ),
                        ),
                )
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = if (big) 16.dp else 10.dp, end = if (big) 76.dp else 10.dp, bottom = if (big) 16.dp else 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    if (big) {
                        Text(
                            text = album.title.uppercase(),
                            color = Color.White,
                            fontSize = 20.sp,
                            lineHeight = 21.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontFamily = DisplayFont,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Text(album.title, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(album.artist, color = Color.White.copy(alpha = 0.72f), fontSize = if (big) 13.sp else 10.sp, fontFamily = MonoFont, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (big) {
                        Text(
                            text = tileMeta(album),
                            color = Color.White.copy(alpha = 0.6f),
                            fontSize = 12.sp,
                            fontFamily = MonoFont,
                            maxLines = 1,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                if (big) {
                    Box(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(16.dp)
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(Accent)
                            .clickable { playAlbum(album) },
                        contentAlignment = Alignment.Center,
                    ) {
                        PIcon("play", 24.dp, OnAccent)
                    }
                }
            }
        }
        if (pick.reason != Reason.RANDOM) {
            Text(
                text = pick.reason.label.uppercase(),
                color = OnAccent,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = MonoFont,
                letterSpacing = 0.6.sp,
                modifier = Modifier
                    .padding(if (big) 14.dp else 8.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Accent)
                    .padding(horizontal = 7.dp, vertical = 2.dp),
            )
        }
    }
}

private fun tileMeta(album: AlbumEntry): String {
    return listOfNotNull(album.year?.toString(), "${album.trackCount} тр.", longDuration(album.duration)).joinToString(" · ")
}

@Composable
private fun TileArt(album: AlbumEntry, modifier: Modifier) {
    Box(modifier) {
        CoverImage(uri = album.cover, modifier = Modifier.fillMaxSize(), radius = 0)
        if (ru.ponos.music.data.AppSettings.stylizedCovers && album.cover != null) {
            MiniCover(album.cover, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun TileSideInfo(album: AlbumEntry, modifier: Modifier) {
    Column(
        modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = album.title.uppercase(),
            color = TextPrimary,
            fontSize = 13.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.ExtraBold,
            fontFamily = DisplayFont,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = album.artist,
            color = Accent,
            fontSize = 12.sp,
            fontFamily = MonoFont,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        Text(
            text = tileMeta(album),
            color = TextFaint,
            fontSize = 11.sp,
            fontFamily = MonoFont,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

private class LibraryResults(val artists: List<ArtistEntry>, val albums: List<AlbumEntry>, val tracks: List<PlayItem>)

@Composable
private fun LibrarySearch(query: String, albums: List<AlbumEntry>, onYoutube: () -> Unit) {
    val results by produceState<LibraryResults?>(null, query) {
        delay(200)
        value = searchLibrary(query, albums)
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        val data = results
        if (data != null) {
            if (data.artists.isEmpty() && data.albums.isEmpty() && data.tracks.isEmpty()) {
                item { Hint("В библиотеке ничего нет — можно поискать в YouTube Music.") }
            }
            if (data.artists.isNotEmpty()) {
                item(key = "artists-title") { SectionTitle("Артисты") }
                item(key = "artists") {
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        items(data.artists, key = { it.key }) { artist ->
                            ArtistCard(artist, Modifier.width(120.dp))
                        }
                    }
                }
            }
            if (data.tracks.isNotEmpty()) {
                item(key = "tracks-title") { SectionTitle("Треки") }
                trackItems(data.tracks, showCover = true, showAlbum = true, numbers = false, keyPrefix = "search")
            }
            if (data.albums.isNotEmpty()) {
                item(key = "albums-title") { SectionTitle("Альбомы") }
                albumRows(data.albums, "search-albums")
            }
        }
        if (query.length >= 3) {
            item(key = "ytm-hint") {
                Row(Modifier.padding(16.dp)) {
                    Text("Нет нужного? ", color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
                    Text(
                        "Поищи в YouTube Music",
                        color = Accent,
                        fontSize = 13.sp,
                        fontFamily = MonoFont,
                        modifier = Modifier.clickable(onClick = onYoutube),
                    )
                }
            }
        }
    }
}

fun LazyListScope.albumRows(albums: List<AlbumEntry>, keyPrefix: String, columns: Int = 2, showArtist: Boolean = true, stylized: Boolean = false) {
    albums.chunked(columns).forEachIndexed { index, row ->
        item(key = "$keyPrefix-$index") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                for (album in row) {
                    AlbumCard(album, showArtist = showArtist, stylized = stylized, modifier = Modifier.weight(1f))
                }
                for (i in row.size until columns) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, color = TextFaint, fontSize = 14.sp, fontFamily = MonoFont, modifier = Modifier.padding(16.dp))
}

private suspend fun searchLibrary(query: String, albums: List<AlbumEntry>): LibraryResults {
    return withContext(Dispatchers.IO) {
        val words = LibraryBuilder.normalize(query).split(' ').filter { it.isNotEmpty() }
        fun matches(text: String): Boolean {
            val normalized = LibraryBuilder.normalize(text)
            return words.all { normalized.contains(it) }
        }
        val remote = try {
            if (Api.isConfigured()) Api.search(query) else null
        } catch (e: Exception) {
            null
        }
        val localTracks = App.db.localTracksAll()
            .filter { matches("${it.title} ${it.artist} ${it.album}") }
            .take(50)
            .map { PlayItem.fromLocal(it) }
        val localKeys = localTracks.map { LibraryBuilder.albumMergeKey(it.artist, it.title) }.toSet()
        val remoteTracks = remote?.tracks
            ?.let { App.toPlayItems(it) }
            ?.filter { LibraryBuilder.albumMergeKey(it.artist, it.title) !in localKeys }
            ?: emptyList()
        val artists = mergedArtists(App.db.localArtistsLike(query), remote?.artists ?: emptyList())
        val albumResults = albums.filter { matches("${it.title} ${it.artist}") }.take(40)
        LibraryResults(artists, albumResults, localTracks + remoteTracks)
    }
}

@Composable
private fun YtmSearch(query: String) {
    val state by produceState<Result<YtmSearchResponse>?>(null, query) {
        value = null
        if (query.length < 2) {
            return@produceState
        }
        delay(500)
        value = runCatching { withContext(Dispatchers.IO) { Api.ytmSearch(query) } }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        val result = state
        val data = result?.getOrNull()
        when {
            result == null -> item { Hint(if (query.length < 2) "Введи артиста, альбом или трек." else "Ищу в YouTube Music…") }
            data == null -> item { Hint(result.exceptionOrNull()?.message ?: "ошибка") }
            else -> {
                if (data.artists.isNotEmpty()) {
                    item(key = "yt-artists-title") { SectionTitle("Артисты") }
                    item(key = "yt-artists") { YtmArtistRow(data.artists) }
                }
                if (data.albums.isNotEmpty()) {
                    item(key = "yt-albums-title") { SectionTitle("Альбомы и синглы") }
                    ytmAlbumRows(data.albums, "yt-albums")
                }
                if (data.songs.isNotEmpty()) {
                    item(key = "yt-songs-title") { SectionTitle("Треки") }
                    trackItems(data.songs.map { PlayItem.fromRemote(it) }, showCover = true, showAlbum = true, numbers = false, keyPrefix = "yt")
                }
            }
        }
    }
}

@Composable
fun YtmArtistRow(artists: List<YtmArtistCard>) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        items(artists, key = { it.browse_id }) { artist ->
            ArtistCard(
                ArtistEntry(artist.name, artist.thumbnail, 0, null, null),
                Modifier.width(120.dp),
            ) {
                App.navigate(NavTarget.YtmArtist(artist.browse_id, artist.name, artist.thumbnail))
            }
        }
    }
}

fun LazyListScope.ytmAlbumRows(albums: List<YtmAlbumCard>, keyPrefix: String) {
    albums.chunked(2).forEachIndexed { index, row ->
        item(key = "$keyPrefix-$index") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                for (album in row) {
                    YtmAlbumCardView(album, Modifier.weight(1f))
                }
                if (row.size < 2) {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
fun YtmAlbumCardView(album: YtmAlbumCard, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable { App.navigate(NavTarget.YtmAlbum(album.browse_id, album.title, album.thumbnail)) },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .shadow(12.dp, RoundedCornerShape(12.dp)),
        ) {
            CoverImage(uri = album.thumbnail, modifier = Modifier.fillMaxSize(), radius = 12)
        }
        Spacer(Modifier.height(10.dp))
        Text(album.title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            text = listOfNotNull(album.artist.ifBlank { null }, album.type?.let { ytmTypeLabels[it] ?: it }, album.year).joinToString(" · "),
            color = TextFaint,
            fontSize = 13.sp,
            fontFamily = MonoFont,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 3.dp, bottom = 4.dp),
        )
    }
}
