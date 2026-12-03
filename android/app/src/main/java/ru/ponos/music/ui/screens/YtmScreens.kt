package ru.ponos.music.ui.screens

import ru.ponos.music.ui.library.screenPadding
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.DownloadItem
import ru.ponos.music.data.api.YtmAlbumPage
import ru.ponos.music.data.api.YtmArtistPage
import ru.ponos.music.player.PlayItem
import ru.ponos.music.player.PlayerController
import ru.ponos.music.ui.components.CoverImage
import ru.ponos.music.ui.components.ErrorView
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.components.PIcon
import ru.ponos.music.ui.library.BackBar
import ru.ponos.music.ui.library.DetailHeader
import ru.ponos.music.ui.library.DisplayTitle
import ru.ponos.music.ui.library.Eyebrow
import ru.ponos.music.ui.library.PonosButton
import ru.ponos.music.ui.library.SectionTitle
import ru.ponos.music.ui.library.trackItems
import ru.ponos.music.ui.player.CoverTheme
import ru.ponos.music.ui.theme.Accent
import ru.ponos.music.ui.theme.Danger
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.Surface1
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary

val ytmTypeLabels = mapOf("Album" to "Альбом", "Single" to "Сингл", "EP" to "EP")

@Composable
fun YtmAlbumScreen(target: NavTarget.YtmAlbum) {
    var generation by remember { mutableIntStateOf(0) }
    val result by produceState<Result<YtmAlbumPage>?>(null, target, generation) {
        value = runCatching { ru.ponos.music.data.Sources.ytmAlbum(target.browseId) }
    }
    val data = result?.getOrNull()
    CoverTheme(data?.thumbnail ?: target.thumbnail, App.THEME_PRIORITY_PAGE)
    val error = result?.exceptionOrNull()
    when {
        data != null -> YtmAlbumContent(target.browseId, data)
        error != null -> Box(Modifier.statusBarsPadding()) {
            ErrorView(error.message ?: "ошибка") { generation += 1 }
        }
        else -> LoadingView()
    }
}

@Composable
private fun YtmAlbumContent(browseId: String, data: YtmAlbumPage) {
    val items = remember(data) { data.tracks.map { PlayItem.fromRemote(it) } }
    val allLocal = data.tracks.isNotEmpty() && data.local_count == data.tracks.size
    var download by remember { mutableStateOf<DownloadItem?>(null) }
    var poll by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val toPhone = browseId.startsWith(ru.ponos.music.data.local.LocalYoutube.PREFIX) || ru.ponos.music.data.Sources.downloadToPhone
    val phoneJobs by ru.ponos.music.data.local.PhoneDownloads.jobs.collectAsState()
    LaunchedEffect(browseId, poll, toPhone) {
        if (toPhone) {
            return@LaunchedEffect
        }
        while (true) {
            val found = runCatching {
                withContext(Dispatchers.IO) { Api.downloads() }.firstOrNull { it.source == "youtube" && it.ref == "album:$browseId" }
            }.getOrNull()
            download = found
            if (found == null || (found.status != "queued" && found.status != "downloading")) {
                break
            }
            delay(1500)
        }
    }
    val current = if (toPhone) phoneAlbumState(phoneJobs.filter { it.group == browseId }) else download
    val downloading = current != null && (current.status == "queued" || current.status == "downloading")
    val label = when {
        downloading -> "Качаю… ${Math.round((current?.progress ?: 0.0) * 100)}%"
        current?.status == "done" -> "Скачан"
        current?.status == "error" -> "Докачать"
        toPhone -> "Скачать на телефон"
        else -> "Скачать альбом"
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item(key = "bar") { BackBar() }
        item(key = "header") {
            DetailHeader(
                eyebrow = "${data.type?.let { ytmTypeLabels[it] ?: it } ?: "Альбом"} · YouTube Music",
                title = data.title,
                cover = data.thumbnail,
                meta = {
                    Text(
                        text = data.artist,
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
                        text = listOfNotNull(data.year, "${data.tracks.size} треков", data.duration?.let { longDuration(it) }).joinToString(" · "),
                        color = TextFaint,
                        fontSize = 14.sp,
                        fontFamily = MonoFont,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    if (data.local_count > 0) {
                        Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            PIcon("check", 16.dp, Accent)
                            Text(
                                text = if (allLocal) " Весь альбом уже есть в библиотеке" else " В библиотеке ${data.local_count} из ${data.tracks.size}",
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
                                "С YouTube качество Opus ~130 кбит/с. Lossless лучше искать в Soulseek или на RuTracker.",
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
                    PonosButton("Играть", "play", accent = true, enabled = items.isNotEmpty()) {
                        PlayerController.playQueue(items, 0)
                    }
                    if (!allLocal) {
                        PonosButton(label, if (current?.status == "done") "check" else "download", enabled = !downloading && current?.status != "done") {
                            error = null
                            if (toPhone) {
                                ru.ponos.music.data.local.PhoneDownloads.addYoutubeAlbum(browseId, data.title, data.artist, data.thumbnail, data.tracks)
                                return@PonosButton
                            }
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { Api.ytmAlbumDownload(browseId) }
                                    poll += 1
                                } catch (e: Exception) {
                                    error = e.message
                                }
                            }
                        }
                    }
                    PonosButton("В очередь", "plus", enabled = items.isNotEmpty()) {
                        PlayerController.addToQueue(items)
                    }
                },
            )
        }
        trackItems(items, keyPrefix = "ytm-album")
    }
}

private fun phoneAlbumState(jobs: List<ru.ponos.music.data.local.PhoneJob>): DownloadItem? {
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
    val error = if (failed.isEmpty()) null else "Не скачалось ${failed.size} из ${jobs.size}: ${failed.first().error.orEmpty()}"
    return DownloadItem(id = 0, source = "youtube", title = "", status = status, progress = progress, error = error)
}

@Composable
fun YtmArtistScreen(target: NavTarget.YtmArtist) {
    var generation by remember { mutableIntStateOf(0) }
    val result by produceState<Result<YtmArtistPage>?>(null, target, generation) {
        value = runCatching { ru.ponos.music.data.Sources.ytmArtist(target.browseId) }
    }
    val data = result?.getOrNull()
    CoverTheme(data?.thumbnail ?: target.thumbnail, App.THEME_PRIORITY_PAGE)
    val error = result?.exceptionOrNull()
    when {
        data != null -> YtmArtistContent(data)
        error != null -> Box(Modifier.statusBarsPadding()) {
            ErrorView(error.message ?: "ошибка") { generation += 1 }
        }
        else -> LoadingView()
    }
}

@Composable
private fun YtmArtistContent(data: YtmArtistPage) {
    val songs = remember(data) { data.songs.map { PlayItem.fromRemote(it) } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "hero") {
            Box(Modifier.fillMaxWidth().height(340.dp)) {
                CoverImage(uri = data.thumbnail, modifier = Modifier.fillMaxSize(), radius = 0, placeholder = false)
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            androidx.compose.ui.graphics.Brush.verticalGradient(
                                0f to ru.ponos.music.ui.theme.Base.copy(alpha = 0.3f),
                                0.95f to ru.ponos.music.ui.theme.Base,
                            ),
                        ),
                )
                Column(Modifier.statusBarsPadding()) {
                    BackBar()
                }
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(16.dp),
                ) {
                    Eyebrow("Артист · YouTube Music")
                    Spacer(Modifier.height(6.dp))
                    DisplayTitle(data.name, size = 36, textAlign = TextAlign.Start)
                    val listeners = data.monthly_listeners
                    if (listeners != null) {
                        Text("$listeners слушателей в месяц", color = TextFaint, fontSize = 14.sp, fontFamily = MonoFont, modifier = Modifier.padding(top = 8.dp))
                    }
                    if (songs.isNotEmpty()) {
                        Row(Modifier.padding(top = 16.dp)) {
                            PonosButton("Популярное", "play", accent = true) {
                                PlayerController.playQueue(songs, 0)
                            }
                            Spacer(Modifier.padding(5.dp))
                            PonosButton("Радио артиста", "radio") {
                                PlayerController.startRadio(songs.first())
                            }
                        }
                    }
                }
            }
        }
        if (songs.isNotEmpty()) {
            item(key = "songs-title") { SectionTitle("Популярные треки") }
            trackItems(songs, showCover = true, showAlbum = true, numbers = false, keyPrefix = "ytm-songs")
        }
        if (data.albums.isNotEmpty()) {
            item(key = "albums-title") { SectionTitle("Альбомы") }
            ytmAlbumRows(data.albums, "ytm-albums")
        }
        if (data.singles.isNotEmpty()) {
            item(key = "singles-title") { SectionTitle("Синглы и EP") }
            ytmAlbumRows(data.singles, "ytm-singles")
        }
        if (data.related.isNotEmpty()) {
            item(key = "related-title") { SectionTitle("Похожие артисты") }
            item(key = "related") { YtmArtistRow(data.related) }
        }
        val description = data.description
        if (description != null) {
            item(key = "about-title") { SectionTitle("Об артисте") }
            item(key = "about") {
                Text(description, color = TextFaint, fontSize = 14.sp, lineHeight = 21.sp, fontFamily = MonoFont, modifier = Modifier.padding(horizontal = 16.dp))
            }
        }
    }
}
