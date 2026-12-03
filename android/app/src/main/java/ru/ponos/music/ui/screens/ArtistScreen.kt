package ru.ponos.music.ui.screens

import ru.ponos.music.ui.library.screenPadding
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.ArtistExternal
import ru.ponos.music.data.api.ExternalRelease
import ru.ponos.music.data.db.LibraryBuilder
import ru.ponos.music.player.PlayItem
import ru.ponos.music.player.PlayerController
import ru.ponos.music.ui.components.CoverImage
import ru.ponos.music.ui.components.ErrorView
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.components.PIcon
import ru.ponos.music.ui.library.AlbumEntry
import ru.ponos.music.ui.library.ArtistMosaic
import ru.ponos.music.ui.library.BackBar
import ru.ponos.music.ui.library.Chip
import ru.ponos.music.ui.library.DisplayTitle
import ru.ponos.music.ui.library.Eyebrow
import ru.ponos.music.ui.library.PonosButton
import ru.ponos.music.ui.library.SectionTitle
import ru.ponos.music.ui.library.playAlbum
import ru.ponos.music.ui.library.trackItems
import ru.ponos.music.ui.player.CoverTheme
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.DisplayFont
import ru.ponos.music.ui.theme.Elevated
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.OnAccent
import ru.ponos.music.ui.theme.Overlay1
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary

private const val FRESH_TRACKS = 10
private const val PER_ALBUM = 2
private const val BIO_COLLAPSED = 420

private class ArtistPage(
    val name: String,
    val albums: List<AlbumEntry>,
    val appearsOn: List<AlbumEntry>,
    val tracks: List<PlayItem>,
    val external: ArtistExternal?,
    val remoteId: Long?,
)

@Composable
fun ArtistScreen(target: NavTarget.Artist) {
    var generation by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableStateOf(false) }
    val result by produceState<Result<ArtistPage>?>(null, target, generation) {
        value = runCatching { withContext(Dispatchers.IO) { loadArtist(target, refresh) } }
    }
    CoverTheme(App.NEUTRAL_THEME, App.THEME_PRIORITY_PAGE)
    val loaded = result?.getOrNull()
    val external by produceState<ArtistExternal?>(null, loaded, generation) {
        val base = loaded ?: return@produceState
        value = withContext(Dispatchers.IO) { loadExternal(base, refresh) }
    }
    val page = loaded?.let { base -> if (external != null) base.withExternal(external) else base }
    val covers = remember(loaded) {
        val own = page?.albums?.mapNotNull { it.cover } ?: emptyList()
        own.ifEmpty { page?.appearsOn?.mapNotNull { it.cover } ?: emptyList() }
    }
    Box(Modifier.fillMaxSize()) {
        ArtistMosaic(covers)
        val error = result?.exceptionOrNull()
        when {
            page != null -> ArtistContent(page) {
                refresh = true
                generation += 1
            }
            error != null -> Box(Modifier.statusBarsPadding()) {
                ErrorView(error.message ?: "Артист не найден") { generation += 1 }
            }
            else -> LoadingView()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArtistContent(page: ArtistPage, onRefresh: () -> Unit) {
    val all = page.albums + page.appearsOn
    val years = all.mapNotNull { it.year }.filter { it > 0 }
    val duration = page.tracks.sumOf { it.duration ?: 0.0 }
    val latest = (page.albums.ifEmpty { page.appearsOn }).sortedWith(compareByDescending<AlbumEntry> { it.year ?: 0 }.thenByDescending { it.addedAt }).firstOrNull()
    val fresh = remember(page) { freshTracks(page.tracks, all) }
    val info = page.external?.takeIf { it.available }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item(key = "bar") { BackBar() }
        item(key = "hero") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Eyebrow("Артист")
                Spacer(Modifier.height(6.dp))
                DisplayTitle(page.name, size = 40, textAlign = androidx.compose.ui.text.style.TextAlign.Start)
                if (info != null) {
                    Facts(info)
                }
                Spacer(Modifier.height(18.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    Stat(page.albums.size.toString(), plural(page.albums.size, "альбом", "альбома", "альбомов"))
                    Stat(page.tracks.size.toString(), plural(page.tracks.size, "трек", "трека", "треков"))
                    Stat(longDuration(duration), "музыки")
                    if (years.isNotEmpty()) {
                        val first = years.min()
                        val last = years.max()
                        Stat(if (first == last) "$first" else "$first–$last", "годы")
                    }
                }
                Spacer(Modifier.height(20.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PonosButton("Играть всё", "play", accent = true, enabled = page.tracks.isNotEmpty()) {
                        PlayerController.playQueue(page.tracks, 0)
                    }
                    PonosButton("Вперемешку", "shuffle", enabled = page.tracks.isNotEmpty()) {
                        PlayerController.playQueue(page.tracks.shuffled(), 0)
                    }
                }
            }
        }
        if (latest != null) {
            item(key = "latest") { Latest(latest) }
        }
        if (info != null && (info.bio != null || info.links.isNotEmpty())) {
            item(key = "about") { About(info, onRefresh) }
        }
        if (fresh.isNotEmpty()) {
            item(key = "fresh-title") { SectionTitle("Свежие треки") }
            trackItems(fresh, showCover = true, showAlbum = true, numbers = false, keyPrefix = "fresh")
        }
        if (page.albums.isNotEmpty()) {
            discography("Дискография", page.albums, showArtist = false)
        }
        if (info != null) {
            missing(page.name, info.releases)
        }
        if (page.appearsOn.isNotEmpty()) {
            discography("Участвует в", page.appearsOn, showArtist = true)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Facts(info: ArtistExternal) {
    val facts = ArrayList<String>()
    val country = info.country
    if (country != null) {
        facts.add(country)
    }
    val begin = info.begin
    if (begin != null) {
        facts.add(if (info.type == "Person") "род. $begin" else "с $begin" + (info.end?.let { " по $it" } ?: ""))
    }
    if (facts.isEmpty() && info.genres.isEmpty()) {
        return
    }
    FlowRow(
        Modifier.padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (facts.isNotEmpty()) {
            Text(facts.joinToString(" · "), color = TextFaint, fontSize = 14.sp, fontFamily = MonoFont, modifier = Modifier.padding(end = 6.dp, top = 6.dp))
        }
        for (genre in info.genres) {
            Chip(genre, false) { }
        }
    }
}

@Composable
private fun Stat(value: String, label: String) {
    Column {
        Text(value, color = TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = DisplayFont)
        Text(label.uppercase(), color = TextFaint, fontSize = 11.sp, fontFamily = MonoFont, letterSpacing = 1.2.sp)
    }
}

@Composable
private fun Latest(album: AlbumEntry) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Elevated)
            .clickable { App.navigate(album.nav()) }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(uri = album.cover, modifier = Modifier.size(84.dp), radius = 10)
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 14.dp),
        ) {
            Eyebrow("Последний релиз")
            Text(album.title, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, fontFamily = MonoFont, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(vertical = 4.dp))
            Text(
                text = listOfNotNull(album.year?.toString(), "${album.trackCount} ${plural(album.trackCount, "трек", "трека", "треков")}", longDuration(album.duration)).joinToString(" · "),
                color = TextFaint,
                fontSize = 13.sp,
                fontFamily = MonoFont,
            )
        }
        Box(
            Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(Accent)
                .clickable { playAlbum(album) },
            contentAlignment = Alignment.Center,
        ) {
            PIcon("play", 22.dp, OnAccent)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun About(info: ArtistExternal, onRefresh: () -> Unit) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    val bio = info.bio
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Elevated)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Об артисте", color = TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold, fontFamily = DisplayFont, modifier = Modifier.weight(1f))
            Text("Обновить", color = Accent, fontSize = 13.sp, fontFamily = MonoFont, modifier = Modifier.clickable(onClick = onRefresh))
        }
        if (bio != null) {
            val long = bio.text.length > BIO_COLLAPSED
            Text(
                text = if (long && !expanded) bio.text.take(BIO_COLLAPSED).trimEnd() + "…" else bio.text,
                color = TextFaint,
                fontSize = 14.sp,
                lineHeight = 21.sp,
                fontFamily = MonoFont,
                modifier = Modifier.padding(top = 12.dp),
            )
            if (long) {
                Text(
                    text = if (expanded) "Свернуть" else "Читать дальше",
                    color = Accent,
                    fontSize = 13.sp,
                    fontFamily = MonoFont,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .clickable { expanded = !expanded },
                )
            }
        }
        val links = info.links + listOfNotNull(bio?.url?.let { ru.ponos.music.data.api.ExternalLink("Википедия", it) })
        if (links.isNotEmpty()) {
            FlowRow(
                Modifier.padding(top = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (link in links.distinctBy { it.url }) {
                    Chip(link.label, false) {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.url)))
                        } catch (e: Exception) {
                            android.util.Log.w("Artist", "cannot open link", e)
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.discography(title: String, albums: List<AlbumEntry>, showArtist: Boolean) {
    item(key = "disc-$title") {
        SectionTitle(title) {
            Text(albums.size.toString(), color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
        }
    }
    val groups = albums.sortedByDescending { it.year ?: 0 }.groupBy { it.year?.toString() ?: "—" }
    for ((year, items) in groups) {
        item(key = "disc-$title-$year") {
            Text(
                text = year,
                color = Overlay1,
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = DisplayFont,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
            )
        }
        albumRows(items, "disc-$title-$year-rows", showArtist = showArtist)
    }
}

private fun LazyListScope.missing(artist: String, releases: List<ExternalRelease>) {
    val missing = releases.filter { !it.owned }.sortedByDescending { it.year ?: 0 }
    if (missing.isEmpty()) {
        return
    }
    item(key = "missing-title") {
        SectionTitle("Нет в библиотеке") {
            Text("MusicBrainz · ${missing.size}", color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
        }
    }
    val groups = listOf(
        "Альбомы" to missing.filter { it.type == "Album" },
        "EP" to missing.filter { it.type == "EP" },
        "Синглы и другое" to missing.filter { it.type != "Album" && it.type != "EP" },
    ).filter { it.second.isNotEmpty() }
    for ((title, items) in groups) {
        item(key = "missing-$title") {
            Column {
                Text(title.uppercase(), color = TextFaint, fontSize = 12.sp, fontFamily = MonoFont, letterSpacing = 1.4.sp, modifier = Modifier.padding(start = 16.dp, top = 6.dp, bottom = 8.dp))
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(items, key = { it.id }) { release ->
                        MissingCard(artist, release)
                    }
                }
            }
        }
    }
}

private val typeLabels = mapOf("Album" to "Альбом", "EP" to "EP", "Single" to "Сингл", "Broadcast" to "Эфир", "Other" to "Другое")
private val secondaryLabels = mapOf("Live" to "лайв", "Remix" to "ремиксы", "Compilation" to "сборник", "Mixtape/Street" to "микстейп", "Soundtrack" to "саундтрек", "Demo" to "демо")

@Composable
private fun MissingCard(artist: String, release: ExternalRelease) {
    val kind = (listOfNotNull(release.type?.let { typeLabels[it] ?: it }) + release.secondary.map { secondaryLabels[it] ?: it.lowercase() }).joinToString(", ")
    Column(
        Modifier
            .width(130.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable {
                App.openSearch("$artist ${release.title}", youtube = true)
            },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            CoverImage(uri = Api.mbCoverUrl(release.id), modifier = Modifier.fillMaxSize(), radius = 12)
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Accent),
                contentAlignment = Alignment.Center,
            ) {
                PIcon("search", 16.dp, OnAccent)
            }
        }
        Text(release.title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        Text(listOfNotNull(release.year?.toString(), kind.ifBlank { null }).joinToString(" · "), color = TextFaint, fontSize = 12.sp, fontFamily = MonoFont, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun freshTracks(tracks: List<PlayItem>, albums: List<AlbumEntry>): List<PlayItem> {
    val yearsByAlbum = HashMap<String, Int>()
    for (album in albums) {
        yearsByAlbum[album.title.lowercase()] = album.year ?: 0
    }
    val taken = HashMap<String, Int>()
    return tracks
        .mapIndexed { order, track -> Triple(track, order, yearsByAlbum[track.album.orEmpty().lowercase()] ?: track.year ?: 0) }
        .sortedWith(compareByDescending<Triple<PlayItem, Int, Int>> { it.third }.thenBy { it.second })
        .filter { (track, _, _) ->
            val key = track.album.orEmpty()
            val count = taken[key] ?: 0
            taken[key] = count + 1
            count < PER_ALBUM
        }
        .take(FRESH_TRACKS)
        .map { it.first }
}

private fun ArtistPage.withExternal(info: ArtistExternal?): ArtistPage {
    return ArtistPage(name, albums, appearsOn, tracks, info, remoteId)
}

private fun loadExternal(page: ArtistPage, refresh: Boolean): ArtistExternal? {
    val remote = page.remoteId
    if (remote != null && ru.ponos.music.data.ServerStatus.current()) {
        val fromServer = runCatching { Api.artistExternal(remote, refresh) }.getOrNull()
        if (fromServer != null && fromServer.available) {
            return fromServer
        }
    }
    val owned = (page.albums + page.appearsOn).map { it.title }
    return ru.ponos.music.data.local.LocalArtistInfo.get(page.name, owned, refresh)
}

private fun loadArtist(target: NavTarget.Artist, refresh: Boolean): ArtistPage {
    if (target.local) {
        val own = App.db.localAlbumsByArtist(target.id, false)
        val ownIds = own.map { it.id }.toSet()
        val features = App.db.localAlbumsByArtist(target.id, true).filter { it.id !in ownIds }
        val tracks = App.db.localTracksByArtist(target.id, true).map { PlayItem.fromLocal(it) }
        val name = App.db.artistName(target.id) ?: target.name
        val remoteId = App.remoteArtistsCache.value?.items
            ?.firstOrNull { LibraryBuilder.artistMergeKey(it.name) == LibraryBuilder.artistMergeKey(name) }
            ?.id
        val external: ArtistExternal? = null
        return ArtistPage(
            name = name,
            albums = own.map { AlbumEntry.fromLocal(it) },
            appearsOn = features.map { AlbumEntry.fromLocal(it) },
            tracks = tracks,
            external = external,
            remoteId = remoteId,
        )
    }
    val detail = Api.artistDetail(target.id)
    val tracks = runCatching { App.toPlayItems(Api.artistTracks(target.id)) }.getOrDefault(emptyList())
    val external: ArtistExternal? = null
    return ArtistPage(
        name = detail.name,
        albums = detail.albums.map { AlbumEntry.fromRemote(it) },
        appearsOn = detail.appears_on.map { AlbumEntry.fromRemote(it) },
        tracks = tracks,
        external = external,
        remoteId = target.id,
    )
}
