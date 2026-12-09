package cheese.nia.player.ui.screens

import cheese.nia.player.ui.library.screenPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.saveable.rememberSaveable
import cheese.nia.player.data.api.YtmAlbumCard
import cheese.nia.player.ui.library.ArtistMosaic
import cheese.nia.player.ui.library.PlayActions
import cheese.nia.player.ui.theme.DisplayFont
import cheese.nia.player.ui.theme.Elevated
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cheese.nia.player.App
import cheese.nia.player.NavTarget
import cheese.nia.player.data.api.DownloadItem
import cheese.nia.player.data.api.YtmAlbumPage
import cheese.nia.player.data.api.YtmArtistPage
import cheese.nia.player.player.PlayItem
import cheese.nia.player.player.PlayerController
import cheese.nia.player.ui.components.ErrorView
import cheese.nia.player.ui.components.LoadingView
import cheese.nia.player.ui.components.PIcon
import cheese.nia.player.ui.library.BackBar
import cheese.nia.player.ui.library.BackFrame
import cheese.nia.player.ui.library.DetailHeader
import cheese.nia.player.ui.library.DisplayTitle
import cheese.nia.player.ui.library.Eyebrow
import cheese.nia.player.ui.library.NiaButton
import cheese.nia.player.ui.library.SectionTitle
import cheese.nia.player.ui.library.trackItems
import cheese.nia.player.ui.player.CoverTheme
import cheese.nia.player.ui.theme.Accent
import cheese.nia.player.ui.theme.Danger
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.Surface1
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary
import cheese.nia.player.i18n.tr
import cheese.nia.player.i18n.trf
import cheese.nia.player.i18n.trn

private const val POPULAR_COLLAPSED = 5
private const val ALBUMS_COLLAPSED = 4
private const val BIO_COLLAPSED = 420

val ytmTypeLabels get() = mapOf("Album" to tr("Альбом"), "Single" to tr("Сингл"), "EP" to "EP")

@Composable
fun YtmAlbumScreen(target: NavTarget.YtmAlbum) {
    var generation by remember { mutableIntStateOf(0) }
    val result by produceState<Result<YtmAlbumPage>?>(null, target, generation) {
        value = runCatching { cheese.nia.player.data.Sources.ytmAlbum(target.browseId) }
    }
    val data = result?.getOrNull()
    CoverTheme(data?.thumbnail ?: target.thumbnail, App.THEME_PRIORITY_PAGE)
    val error = result?.exceptionOrNull()
    when {
        data != null -> YtmAlbumContent(target.browseId, data)
        error != null -> BackFrame {
            ErrorView(error.message ?: tr("ошибка")) { generation += 1 }
        }
        else -> BackFrame { LoadingView() }
    }
}

@Composable
private fun YtmAlbumContent(browseId: String, data: YtmAlbumPage) {
    val items = remember(data) { data.tracks.map { PlayItem.fromRemote(it) } }
    val allLocal = data.tracks.isNotEmpty() && data.local_count == data.tracks.size
    var error by remember { mutableStateOf<String?>(null) }
    val phoneJobs by cheese.nia.player.data.local.PhoneDownloads.jobs.collectAsState()
    val current = phoneAlbumState(phoneJobs.filter { it.group == browseId })
    val downloading = current != null && (current.status == "queued" || current.status == "downloading")
    val label = when {
        downloading -> trf("Качаю… {}%", Math.round((current?.progress ?: 0.0) * 100))
        current?.status == "done" -> tr("Скачан")
        current?.status == "error" -> tr("Докачать")
        else -> tr("Скачать")
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item(key = "bar") { BackBar() }
        item(key = "header") {
            DetailHeader(
                eyebrow = "${data.type?.let { ytmTypeLabels[it] ?: it } ?: tr("Альбом")} · YouTube Music",
                title = data.title,
                cover = data.thumbnail,
                meta = {
                    Text(
                        text = data.artist.ifBlank { data.tracks.firstOrNull()?.artist.orEmpty() },
                        color = TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = MonoFont,
                        modifier = Modifier.clickable(enabled = data.artist_browse_id != null) {
                            val id = data.artist_browse_id
                            if (id != null) {
                                App.navigate(NavTarget.YtmArtist(id, data.artist))
                            }
                        },
                    )
                    Text(
                        text = listOfNotNull(data.year, trn("{} треков", data.tracks.size), data.duration?.let { longDuration(it) }).joinToString(" · "),
                        color = TextFaint,
                        fontSize = 14.sp,
                        fontFamily = MonoFont,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    if (data.local_count > 0) {
                        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            PIcon("check", 16.dp, Accent)
                            Text(
                                text = " " + if (allLocal) tr("Весь альбом уже есть в библиотеке") else trf("В библиотеке {} из {}", data.local_count, data.tracks.size),
                                color = Accent,
                                fontSize = 13.sp,
                                fontFamily = MonoFont,
                            )
                        }
                    }
                },
                extra = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (downloading) {
                            Box(
                                Modifier
                                    .fillMaxWidth(0.8f)
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(Surface1),
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth(((current?.progress ?: 0.0).toFloat()).coerceIn(0f, 1f))
                                        .height(6.dp)
                                        .background(Accent),
                                )
                            }
                        }
                        val message = error ?: current?.error?.takeIf { current.status == "error" }
                        if (message != null) {
                            Text(message, color = Danger, fontSize = 13.sp, fontFamily = MonoFont, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
                        }
                        if (!allLocal) {
                            Text(
                                tr("С YouTube качество Opus ~130 кбит/с. Lossless лучше искать в Soulseek или на RuTracker."),
                                color = TextFaint,
                                fontSize = 12.sp,
                                fontFamily = MonoFont,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                },
                actions = {
                    PlayActions(items)
                    if (!allLocal) {
                        NiaButton(label, if (current?.status == "done") "check" else "download", enabled = !downloading && current?.status != "done") {
                            error = null
                            cheese.nia.player.data.local.PhoneDownloads.addYoutubeAlbum(browseId, data.title, data.artist, data.thumbnail, data.tracks)
                        }
                    }
                },
            )
        }
        trackItems(items, keyPrefix = "ytm-album")
    }
}

private fun phoneAlbumState(jobs: List<cheese.nia.player.data.local.PhoneJob>): DownloadItem? {
    if (jobs.isEmpty()) {
        return null
    }
    val progress = jobs.sumOf { if (it.status == "done") 1.0 else if (it.status == "error") 0.0 else it.progress } / jobs.size
    val failed = jobs.filter { it.status == "error" }
    val status = when {
        jobs.any { it.active } -> "downloading"
        failed.isNotEmpty() -> "error"
        else -> "done"
    }
    val error = if (failed.isEmpty()) null else trf("Не скачалось {} из {}: {}", failed.size, jobs.size, failed.first().error.orEmpty())
    return DownloadItem(id = 0, source = "youtube", title = "", status = status, progress = progress, error = error)
}

@Composable
fun YtmArtistScreen(target: NavTarget.YtmArtist) {
    var generation by remember { mutableIntStateOf(0) }
    val result by produceState<Result<YtmArtistPage>?>(null, target, generation) {
        value = runCatching { cheese.nia.player.data.Sources.ytmArtist(target.browseId) }
    }
    val data = result?.getOrNull()
    CoverTheme(data?.thumbnail ?: target.thumbnail, App.THEME_PRIORITY_PAGE)
    val error = result?.exceptionOrNull()
    when {
        data != null -> YtmArtistContent(data)
        error != null -> BackFrame {
            ErrorView(error.message ?: tr("ошибка")) { generation += 1 }
        }
        else -> BackFrame { LoadingView() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun YtmArtistContent(data: YtmArtistPage) {
    val songs = remember(data) { data.songs.map { PlayItem.fromRemote(it) } }
    val releases = data.albums + data.singles
    val covers = remember(data) { releases.mapNotNull { it.thumbnail } }
    val years = releases.mapNotNull { it.year?.toIntOrNull() }
    var popularExpanded by rememberSaveable(data.browse_id) { mutableStateOf(false) }
    var albumsExpanded by rememberSaveable(data.browse_id) { mutableStateOf(false) }
    var singlesExpanded by rememberSaveable(data.browse_id) { mutableStateOf(false) }
    val popularShown = if (popularExpanded) songs else songs.take(POPULAR_COLLAPSED)
    Box(Modifier.fillMaxSize()) {
        ArtistMosaic(covers)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
            item(key = "bar") { BackBar() }
            item(key = "hero") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Eyebrow("${tr("Артист")} · YouTube Music")
                    Spacer(Modifier.height(6.dp))
                    DisplayTitle(data.name, size = 40, textAlign = TextAlign.Start)
                    val listeners = data.monthly_listeners
                    if (listeners != null) {
                        Text(trf("{} слушателей в месяц", listeners), color = TextFaint, fontSize = 14.sp, fontFamily = MonoFont, modifier = Modifier.padding(top = 12.dp))
                    }
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                        if (data.albums.isNotEmpty()) {
                            Stat(data.albums.size.toString(), trn("альбомов", data.albums.size))
                        }
                        if (data.singles.isNotEmpty()) {
                            Stat(data.singles.size.toString(), trn("синглов", data.singles.size))
                        }
                        if (years.isNotEmpty()) {
                            val first = years.min()
                            val last = years.max()
                            Stat(if (first == last) "$first" else "$first–$last", tr("годы"))
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        NiaButton(tr("Популярное"), "play", accent = true, enabled = songs.isNotEmpty()) {
                            PlayerController.playQueue(songs, 0)
                        }
                        NiaButton(tr("Вперемешку"), "shuffle", enabled = songs.isNotEmpty()) {
                            PlayerController.playQueue(songs.shuffled(), 0)
                        }
                        NiaButton(tr("Радио"), "radio", enabled = songs.isNotEmpty()) {
                            PlayerController.startRadio(songs.first())
                        }
                    }
                }
            }
            val description = data.description
            if (description != null) {
                item(key = "about") { YtmAbout(description) }
            }
            if (songs.isNotEmpty()) {
                item(key = "songs-title") {
                    SectionTitle(tr("Популярные треки")) {
                        Text(songs.size.toString(), color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
                    }
                }
                trackItems(popularShown, showCover = true, showAlbum = true, numbers = false, keyPrefix = "ytm-songs") { index ->
                    PlayerController.playQueue(songs, index)
                }
                if (songs.size > POPULAR_COLLAPSED) {
                    item(key = "songs-toggle") {
                        ExpandToggle(popularExpanded, songs.size) { popularExpanded = !popularExpanded }
                    }
                }
            }
            ytmDiscography(tr("Альбомы"), data.albums, albumsExpanded) { albumsExpanded = !albumsExpanded }
            ytmDiscography(tr("Синглы и EP"), data.singles, singlesExpanded) { singlesExpanded = !singlesExpanded }
            if (data.related.isNotEmpty()) {
                item(key = "related-title") { SectionTitle(tr("Похожие артисты")) }
                item(key = "related") { YtmArtistRow(data.related) }
            }
        }
    }
}

private fun LazyListScope.ytmDiscography(title: String, albums: List<YtmAlbumCard>, expanded: Boolean, onToggle: () -> Unit) {
    if (albums.isEmpty()) {
        return
    }
    item(key = "disc-$title") {
        SectionTitle(title) {
            Text(albums.size.toString(), color = TextFaint, fontSize = 13.sp, fontFamily = MonoFont)
        }
    }
    val sorted = albums.sortedByDescending { it.year?.toIntOrNull() ?: 0 }
    val shown = if (expanded) sorted else sorted.take(ALBUMS_COLLAPSED)
    for (album in shown) {
        item(key = "disc-$title-${album.browse_id}") {
            var menu by remember { mutableStateOf(false) }
            if (menu) {
                cheese.nia.player.ui.library.YtmAlbumMenu(album, onDismiss = { menu = false })
            }
            DiscLine(
                cover = album.thumbnail,
                title = album.title,
                subtitle = listOfNotNull(album.year, album.type?.let { ytmTypeLabels[it] ?: it }).joinToString(" · "),
                onClick = { App.navigate(NavTarget.YtmAlbum(album.browse_id, album.title, album.thumbnail)) },
                onLongClick = { menu = true },
            )
        }
    }
    if (sorted.size > ALBUMS_COLLAPSED) {
        item(key = "disc-$title-toggle") {
            ExpandToggle(expanded, sorted.size, onToggle)
        }
    }
}

@Composable
private fun YtmAbout(text: String) {
    var expanded by remember { mutableStateOf(false) }
    val long = text.length > BIO_COLLAPSED
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Elevated)
            .padding(16.dp),
    ) {
        Text(tr("Об артисте"), color = TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold, fontFamily = DisplayFont)
        Text(
            text = if (long && !expanded) text.take(BIO_COLLAPSED).trimEnd() + "…" else text,
            color = TextFaint,
            fontSize = 14.sp,
            lineHeight = 21.sp,
            fontFamily = MonoFont,
            modifier = Modifier.padding(top = 12.dp),
        )
        if (long) {
            Text(
                text = if (expanded) tr("Свернуть") else tr("Читать дальше"),
                color = Accent,
                fontSize = 13.sp,
                fontFamily = MonoFont,
                modifier = Modifier
                    .padding(top = 6.dp)
                    .clickable { expanded = !expanded },
            )
        }
    }
}
