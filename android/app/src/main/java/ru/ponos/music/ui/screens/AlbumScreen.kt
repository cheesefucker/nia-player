package ru.ponos.music.ui.screens

import ru.ponos.music.ui.library.screenPadding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.ponos.music.App
import ru.ponos.music.NavTarget
import ru.ponos.music.data.api.AlbumDetail
import ru.ponos.music.data.api.Api
import ru.ponos.music.data.api.Edition
import ru.ponos.music.player.PlayItem
import ru.ponos.music.ui.components.ErrorView
import ru.ponos.music.ui.components.LoadingView
import ru.ponos.music.ui.cover.rememberCoverLines
import ru.ponos.music.ui.library.AlbumCard
import ru.ponos.music.ui.library.AlbumEntry
import ru.ponos.music.ui.library.BackBar
import ru.ponos.music.ui.library.BackFrame
import ru.ponos.music.ui.library.Chip
import ru.ponos.music.ui.library.DetailHeader
import ru.ponos.music.ui.library.PlayActions
import ru.ponos.music.ui.library.SectionTitle
import ru.ponos.music.ui.library.trackItems
import ru.ponos.music.ui.nowplaying.PageBackdrop
import ru.ponos.music.ui.player.CoverTheme
import ru.ponos.music.ui.theme.MonoFont
import ru.ponos.music.ui.theme.TextFaint
import ru.ponos.music.ui.theme.TextPrimary
import java.util.Locale
import ru.ponos.music.i18n.tr
import ru.ponos.music.i18n.trf
import ru.ponos.music.i18n.trn

private class AlbumPage(
    val title: String,
    val artists: List<Pair<NavTarget?, String>>,
    val cover: String?,
    val year: Int?,
    val items: List<PlayItem>,
    val duration: Double,
    val editions: List<Edition>,
    val currentId: Long,
    val more: List<AlbumEntry>,
    val moreArtist: String?,
    val local: Boolean = false,
    val remoteTrackIds: List<Long> = emptyList(),
    val pulledCount: Int = 0,
)

@Composable
fun AlbumScreen(target: NavTarget.Album) {
    var generation by remember { mutableIntStateOf(0) }
    val result by produceState<Result<AlbumPage>?>(null, target, generation) {
        value = runCatching {
            withContext(Dispatchers.IO) {
                if (target.local) loadLocal(target) else loadRemote(target)
            }
        }
    }
    CoverTheme(result?.getOrNull()?.cover ?: target.cover, App.THEME_PRIORITY_PAGE)
    Box(Modifier.fillMaxSize()) {
        PageBackdrop(result?.getOrNull()?.cover ?: target.cover)
        val page = result?.getOrNull()
        val error = result?.exceptionOrNull()
        when {
            page != null -> AlbumContent(page)
            error != null -> BackFrame {
                ErrorView(error.message ?: tr("Альбом не найден")) { generation += 1 }
            }
            else -> BackFrame { LoadingView() }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlbumContent(page: AlbumPage) {
    val lines = rememberCoverLines(page.cover)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding()) {
        item(key = "bar") { BackBar() }
        item(key = "header") {
            DetailHeader(
                eyebrow = tr("Альбом"),
                title = page.title,
                cover = page.cover,
                meta = { AlbumMeta(page) },
                extra = if (page.editions.size > 1) {
                    {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            for (edition in page.editions) {
                                Chip(editionLabel(edition), edition.id == page.currentId) {
                                    if (edition.id != page.currentId) {
                                        App.navigate(NavTarget.Album(id = edition.id, title = edition.title, artist = "", cover = null, local = page.local))
                                    }
                                }
                            }
                        }
                    }
                } else {
                    null
                },
                actions = {
                    PlayActions(page.items)
                    PhoneCopyActions(page)
                },
            )
        }
        trackItems(page.items, keyPrefix = "album")
        if (page.more.isNotEmpty()) {
            item(key = "more-title") {
                SectionTitle(trf("Ещё от {}", page.moreArtist.orEmpty()))
            }
            item(key = "more") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(page.more, key = { it.key }) { album ->
                        AlbumCard(album, showArtist = false, remap = lines?.centers, modifier = Modifier.width(148.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlbumMeta(page: AlbumPage) {
    val parts = listOfNotNull(
        page.year?.toString(),
        trn(tr("{} треков"), page.items.size),
        longDuration(page.duration),
        page.items.mapNotNull { it.format?.uppercase(Locale.ROOT) }.distinct().joinToString(", ").ifBlank { null },
    )
    FlowRow(horizontalArrangement = Arrangement.Center, modifier = Modifier.padding(bottom = 4.dp)) {
        page.artists.forEachIndexed { index, (target, name) ->
            val separator = when {
                index == 0 -> ""
                index == page.artists.size - 1 -> " & "
                else -> ", "
            }
            Text(
                text = separator + name,
                color = TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = MonoFont,
                modifier = if (target != null) Modifier.clickable { App.navigate(target) } else Modifier,
            )
        }
    }
    Text(
        text = parts.joinToString(" · "),
        color = TextFaint,
        fontSize = 14.sp,
        fontFamily = MonoFont,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun PhoneCopyActions(page: AlbumPage) {
    if (page.local) {
        if (page.pulledCount > 0) {
            ru.ponos.music.ui.library.PonosButton(tr("Удалить с телефона"), "trash") {
                ru.ponos.music.data.sync.AlbumDownloads.removeLocalAlbum(page.currentId) { App.pop() }
            }
        }
        return
    }
    if (page.remoteTrackIds.isEmpty()) {
        return
    }
    val changed = ru.ponos.music.data.sync.AlbumDownloads.changed.intValue
    val state = ru.ponos.music.data.sync.AlbumDownloads.states[page.currentId]
    val onPhone by produceState(-1, page.currentId, changed) {
        value = withContext(Dispatchers.IO) { App.db.downloadedPcTracks(page.remoteTrackIds).size }
    }
    val total = page.remoteTrackIds.size
    val progress = state?.progress
    when {
        state != null && state.error == null -> {
            val label = if (progress == null) tr("В очереди…") else trf("Скачиваю {} / {}", progress.current, progress.total)
            ru.ponos.music.ui.library.PonosButton(label, "download", enabled = false) {}
        }
        onPhone < 0 -> {}
        onPhone >= total -> {
            ru.ponos.music.ui.library.PonosButton(tr("На телефоне"), "check", enabled = false) {}
            ru.ponos.music.ui.library.PonosButton(tr("Удалить с телефона"), "trash") {
                ru.ponos.music.data.sync.AlbumDownloads.removeRemoteAlbum(page.remoteTrackIds)
            }
        }
        else -> {
            val label = if (onPhone > 0) trf("Докачать на телефон ({} из {})", onPhone, total) else tr("Скачать на телефон")
            ru.ponos.music.ui.library.PonosButton(label, "download") {
                ru.ponos.music.data.sync.AlbumDownloads.download(page.currentId)
            }
        }
    }
    val error = state?.error
    if (error != null) {
        Text(error, color = ru.ponos.music.ui.theme.Danger, fontSize = 13.sp, fontFamily = MonoFont)
    }
}

fun longDuration(seconds: Double): String {
    val hours = (seconds / 3600).toInt()
    val minutes = Math.round((seconds % 3600) / 60).toInt()
    return if (hours > 0) trf("{} ч {} мин", hours, minutes) else trf("{} мин", minutes)
}

private fun editionLabel(edition: Edition): String {
    val parts = ArrayList<String>()
    val suffix = Regex("[(\\[]([^)\\]]+)[)\\]]\\s*$").find(edition.title)
    if (suffix != null) {
        parts.add(suffix.groupValues[1])
    }
    parts.add(edition.formats ?: "?")
    val depth = edition.bit_depth
    if (depth != null && depth > 16) {
        parts.add("$depth/${Math.round((edition.sample_rate ?: 44100) / 1000.0)}")
    }
    parts.add(trf("{} тр.", edition.track_count))
    return parts.joinToString(" · ")
}

private fun loadLocal(target: NavTarget.Album): AlbumPage {
    val tracks = App.db.localTracksByAlbum(target.id)
    val artists = App.db.albumArtists(target.id)
    val first = tracks.firstOrNull()
    val cover = App.db.albumCover(target.id) ?: target.cover ?: first?.coverPath
    val artistId = artists.firstOrNull()?.first
    val more = if (artistId != null) {
        App.db.localAlbumsByArtist(artistId, false).filter { it.id != target.id }.map { AlbumEntry.fromLocal(it) }
    } else {
        emptyList()
    }
    return AlbumPage(
        title = target.title.ifBlank { first?.album.orEmpty() },
        artists = if (artists.isEmpty()) {
            listOf(null to (target.artist.ifBlank { first?.artist.orEmpty() }))
        } else {
            artists.map { (id, name) -> NavTarget.Artist(id = id, name = name, local = true) to name }
        },
        cover = cover,
        year = target.year ?: first?.year,
        items = tracks.map { PlayItem.fromLocal(it) },
        duration = tracks.sumOf { it.duration },
        editions = App.db.localEditions(target.id),
        currentId = target.id,
        more = more,
        moreArtist = artists.firstOrNull()?.second,
        local = true,
        pulledCount = App.db.pulledTracksOfAlbum(target.id).size,
    )
}

private fun loadRemote(target: NavTarget.Album): AlbumPage {
    val detail: AlbumDetail = Api.albumDetail(target.id)
    val artistId = detail.artists.firstOrNull()?.id ?: detail.artist_id
    val artist = if (artistId != null) {
        try {
            Api.artistDetail(artistId)
        } catch (e: Exception) {
            null
        }
    } else {
        null
    }
    return AlbumPage(
        title = detail.title,
        artists = if (detail.artists.isEmpty()) {
            listOf(null to detail.artist)
        } else {
            detail.artists.map { NavTarget.Artist(id = it.id, name = it.name) to it.name }
        },
        cover = if (detail.has_cover == 1) Api.albumCoverUrl(detail.id) else target.cover,
        year = detail.year,
        items = App.toPlayItems(detail.tracks),
        duration = detail.duration,
        editions = detail.editions,
        currentId = detail.id,
        more = artist?.albums?.filter { it.id != detail.id }?.map { AlbumEntry.fromRemote(it) } ?: emptyList(),
        moreArtist = artist?.name,
        remoteTrackIds = detail.tracks.filter { it.source == null && it.video_id == null }.map { it.id },
    )
}
