package cheese.nia.player

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cheese.nia.player.data.AppSettings
import cheese.nia.player.data.scan.LocalScanner
import cheese.nia.player.player.PlayerController
import cheese.nia.player.ui.components.PIcon
import cheese.nia.player.ui.player.MiniPlayer
import cheese.nia.player.ui.player.NowPlayingScreen
import cheese.nia.player.ui.player.QueuePanel
import cheese.nia.player.ui.player.RadioToast
import cheese.nia.player.ui.screens.AlbumScreen
import cheese.nia.player.ui.screens.AlbumsScreen
import cheese.nia.player.ui.screens.ArtistScreen
import cheese.nia.player.ui.screens.ArtistsScreen
import cheese.nia.player.ui.screens.DownloadsScreen
import cheese.nia.player.ui.screens.HomeScreen
import cheese.nia.player.ui.screens.MoreScreen
import cheese.nia.player.ui.screens.SettingsScreen
import cheese.nia.player.ui.theme.Accent
import cheese.nia.player.ui.theme.Base
import cheese.nia.player.ui.theme.Border
import cheese.nia.player.ui.theme.Glass
import cheese.nia.player.ui.theme.MonoFont
import cheese.nia.player.ui.theme.NiaTheme
import cheese.nia.player.ui.theme.TextFaint
import cheese.nia.player.ui.theme.TextPrimary
import cheese.nia.player.i18n.tr

class MainActivity : ComponentActivity() {

    private val storagePermissionLauncher: ActivityResultLauncher<Array<String>> =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result.values.any { it }) {
                doLocalScan()
            }
        }

    private val manageAllFilesLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (android.os.Environment.isExternalStorageManager()) {
                doLocalScan()
            }
        }

    internal var manageAllFilesPrompt by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        App.init(this)
        cheese.nia.player.data.Updates.start()
        cheese.nia.player.data.share.ZipImport.prune(this)
        launchLocalScan()
        handleShareIntent(intent)
        handleDebugIntent(intent)
        setContent {
            NiaTheme {
                Box(Modifier.fillMaxSize()) {
                    RootContent()
                    cheese.nia.player.ui.components.SplashOverlay()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        cheese.nia.player.data.Updates.resume()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && android.os.Environment.isExternalStorageManager()) {
            doLocalScan()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
        handleDebugIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) {
            return
        }
        val magnet = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { MAGNET.find(it)?.value }
            Intent.ACTION_VIEW -> intent.dataString?.takeIf { it.startsWith("magnet:") }
            else -> null
        }
        if (magnet != null) {
            App.goToRoot(NavTarget.Downloads)
            cheese.nia.player.ui.screens.DownloadsInbox.addMagnet(magnet)
            return
        }
        val streams = sharedStreams(intent)
        if (streams.isEmpty()) {
            return
        }
        val described = streams.map { it to cheese.nia.player.data.share.SharedImport.describe(this, it) }
        val singleZip = described.singleOrNull()?.second
        if (singleZip != null && singleZip.kind == cheese.nia.player.data.share.IncomingFile.Kind.ZIP) {
            cheese.nia.player.data.share.ZipImport.start(this, singleZip)
            return
        }
        App.goToRoot(NavTarget.Downloads)
        val files = described.mapNotNull { it.second }.filter { it.kind != cheese.nia.player.data.share.IncomingFile.Kind.TORRENT }
        var accepted = false
        for ((uri, file) in described) {
            if (file != null && file.kind == cheese.nia.player.data.share.IncomingFile.Kind.TORRENT) {
                val bytes = try {
                    contentResolver.openInputStream(uri)?.use { it.readBytes() }
                } catch (e: Exception) {
                    null
                }
                if (bytes != null) {
                    cheese.nia.player.ui.screens.DownloadsInbox.addTorrent(file.name, bytes)
                    accepted = true
                }
            }
        }
        val legacyTorrent = described.firstOrNull { it.second == null }
        if (legacyTorrent != null && !accepted && files.isEmpty()) {
            val bytes = try {
                contentResolver.openInputStream(legacyTorrent.first)?.use { it.readBytes() }
            } catch (e: Exception) {
                null
            }
            if (bytes != null) {
                cheese.nia.player.ui.screens.DownloadsInbox.addTorrent(legacyTorrent.first.lastPathSegment ?: "shared.torrent", bytes)
                accepted = true
            }
        }
        if (files.any { it.kind != cheese.nia.player.data.share.IncomingFile.Kind.EXTRA }) {
            cheese.nia.player.ui.screens.DownloadsInbox.addFiles(files)
            accepted = true
        }
        if (!accepted) {
            cheese.nia.player.ui.screens.DownloadsInbox.message.value = tr("В том, чем поделились, нет музыки, zip-архива, magnet-ссылки или .torrent") to true
        }
    }

    private fun sharedStreams(intent: Intent): List<android.net.Uri> {
        return when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, android.net.Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> androidx.core.content.IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, android.net.Uri::class.java).orEmpty()
            Intent.ACTION_VIEW -> listOfNotNull(intent.data?.takeIf { it.scheme == "content" || it.scheme == "file" })
            else -> emptyList()
        }
    }

    private fun handleDebugIntent(intent: Intent?) {
        if (!BuildConfig.DEBUG || intent?.action != DEBUG_ACTION) {
            return
        }
        when (intent.getStringExtra("cmd")) {
            "play" -> {
                val tracks = App.db.localTracksAll()
                if (tracks.isNotEmpty()) {
                    PlayerController.playQueue(App.toLocalPlayItems(tracks.shuffled().take(50)), 0)
                }
            }
            "playq" -> {
                val query = intent.getStringExtra("q").orEmpty().lowercase()
                val tracks = App.db.localTracksAll().filter { it.title.lowercase().contains(query) || it.artist.lowercase().contains(query) }
                if (tracks.isNotEmpty()) {
                    PlayerController.playQueue(App.toLocalPlayItems(tracks.take(20)), 0)
                }
            }
            "toggle" -> PlayerController.toggle()
            "next" -> PlayerController.next()
            "np" -> App.nowPlayingOpen.value = true
            "queue" -> App.queueOpen.value = true
            "close" -> {
                App.queueOpen.value = false
                App.nowPlayingOpen.value = false
            }
            "radio" -> PlayerController.current?.let { PlayerController.startRadio(it) }
            "albums" -> App.goToRoot(NavTarget.Albums)
            "artists" -> App.goToRoot(NavTarget.Artists)
            "home" -> App.goToRoot(NavTarget.Home)
            "search" -> App.openSearch(intent.getStringExtra("q"), SearchSource.LIBRARY)
            "ytsearch" -> App.openSearch(intent.getStringExtra("q").orEmpty(), SearchSource.YOUTUBE)
            "slsearch" -> App.openSearch(intent.getStringExtra("q").orEmpty(), SearchSource.SOULSEEK)
            "ytplay" -> {
                val query = intent.getStringExtra("q").orEmpty()
                lifecycleScope.launch {
                    val result = runCatching { cheese.nia.player.data.Sources.ytmSearch(query) }
                    result.exceptionOrNull()?.let { android.util.Log.w("DebugCmd", "ytsearch failed", it) }
                    val songs = result.getOrNull()?.songs.orEmpty()
                    if (songs.isNotEmpty()) {
                        App.playTrack(songs.first(), songs)
                        App.nowPlayingOpen.value = true
                    }
                }
            }
            "slsk" -> {
                val query = intent.getStringExtra("q").orEmpty()
                val grab = intent.getBooleanExtra("dl", false)
                lifecycleScope.launch {
                    try {
                        val token = cheese.nia.player.data.local.LocalSoulseek.search(query)
                        kotlinx.coroutines.delay(20_000)
                        val result = cheese.nia.player.data.local.LocalSoulseek.results(token)
                        android.util.Log.i("DebugCmd", "slsk responses=${result.response_count} folders=${result.results.size}")
                        for (candidate in result.results.take(5)) {
                            android.util.Log.i("DebugCmd", "slsk ${candidate.username} ${candidate.directory} ${candidate.format} ${candidate.track_count} free=${candidate.free_slot}")
                        }
                        val pick = result.results.firstOrNull { it.free_slot }
                        if (grab && pick != null) {
                            val files = cheese.nia.player.data.local.LocalSoulseek.cachedFiles(pick.username, pick.directory)
                            cheese.nia.player.data.local.PhoneDownloads.addSoulseek(pick.username, pick.directory, pick.name, files)
                        }
                    } catch (e: Exception) {
                        android.util.Log.w("DebugCmd", "slsk failed", e)
                    }
                }
            }
            "ytartist" -> {
                val query = intent.getStringExtra("q").orEmpty()
                lifecycleScope.launch {
                    try {
                        val artist = cheese.nia.player.data.Sources.ytmSearch(query).artists.first()
                        App.navigate(NavTarget.YtmArtist(artist.browse_id, artist.name, artist.thumbnail))
                    } catch (e: Exception) {
                        android.util.Log.w("DebugCmd", "ytartist failed", e)
                    }
                }
            }
            "ytalbumview" -> {
                val query = intent.getStringExtra("q").orEmpty()
                lifecycleScope.launch {
                    try {
                        val album = cheese.nia.player.data.Sources.ytmSearch(query).albums.first()
                        App.navigate(NavTarget.YtmAlbum(album.browse_id, album.title, album.thumbnail))
                    } catch (e: Exception) {
                        android.util.Log.w("DebugCmd", "ytalbumview failed", e)
                    }
                }
            }
            "ytalbum" -> {
                val query = intent.getStringExtra("q").orEmpty()
                lifecycleScope.launch {
                    try {
                        val albums = cheese.nia.player.data.local.LocalYoutube.search(query).albums
                        val card = albums.first()
                        val page = cheese.nia.player.data.local.LocalYoutube.album(card.browse_id)
                        android.util.Log.i("DebugCmd", "ytalbum ${page.title} type=${page.type} tracks=${page.tracks.size}")
                        if (intent.getBooleanExtra("dry", false)) {
                            return@launch
                        }
                        cheese.nia.player.data.local.PhoneDownloads.addYoutubeAlbum(page.browse_id, page.title, page.artist, page.thumbnail, page.tracks)
                        App.navigate(NavTarget.YtmAlbum(page.browse_id, page.title, page.thumbnail))
                    } catch (e: Exception) {
                        android.util.Log.w("DebugCmd", "ytalbum failed", e)
                    }
                }
            }
            "dropalbum" -> {
                val album = intent.getStringExtra("album").orEmpty()
                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val tracks = App.db.localTracksAll().filter { it.album == album }
                    for (track in tracks) {
                        App.db.deleteTrack(track.id)
                    }
                    App.db.rebuildLibrary()
                    App.libraryTick.value++
                    android.util.Log.i("DebugCmd", "dropped ${tracks.size} tracks of $album")
                }
            }
            "downloads" -> App.goToRoot(NavTarget.Downloads)
            "settings" -> App.navigate(NavTarget.Settings)
            "devices" -> App.navigate(NavTarget.Devices)
            "lang" -> AppSettings.language = intent.getStringExtra("code").orEmpty()
            "back" -> App.pop()
            "album" -> App.db.localAlbums().firstOrNull { album -> album.title.contains(intent.getStringExtra("q").orEmpty(), ignoreCase = true) }?.let {
                App.navigate(NavTarget.Album(id = it.id, title = it.title, artist = it.artist, cover = it.coverPath))
                val index = intent.getIntExtra("i", -1)
                if (index >= 0) {
                    PlayerController.playQueue(App.toLocalPlayItems(App.db.localTracksByAlbum(it.id)), index)
                    App.nowPlayingOpen.value = true
                }
            }
            "artist" -> {
                val query = intent.getStringExtra("q").orEmpty()
                val local = App.db.localArtists().firstOrNull { artist -> artist.albumCount > 1 && artist.name.contains(query, ignoreCase = true) }
                if (local != null) {
                    App.navigate(NavTarget.Artist(id = local.id, name = local.name, cover = local.coverPath))
                }
            }
        }
    }

    override fun onStop() {
        PlayerController.save()
        super.onStop()
    }

    private fun launchLocalScan() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (android.os.Environment.isExternalStorageManager()) {
                doLocalScan()
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val mediaGranted = ContextCompat.checkSelfPermission(this, android.Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
                if (mediaGranted) {
                    openManageAllFiles()
                } else {
                    manageAllFilesPrompt = true
                }
                return
            }
        }
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
            doLocalScan()
            return
        }
        storagePermissionLauncher.launch(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE))
    }

    internal fun openManageAllFiles() {
        val intent = Intent(
            android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            android.net.Uri.parse("package:$packageName"),
        )
        runCatching { manageAllFilesLauncher.launch(intent) }
    }

    private fun doLocalScan() {
        if (localScanDone) return
        localScanDone = true
        val musicDir = LocalScanner.defaultMusicDir
        if (!musicDir.exists()) return
        App.beginScan()
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                try {
                    val result = cheese.nia.player.data.scan.LibraryScan.run(this@MainActivity, musicDir) { progress ->
                        App.onScanProgress(progress)
                    }
                    android.util.Log.i("LocalScan", "папок: ${result.groups}, прочитано: ${result.read}, удалено: ${result.removed}, копий заменено: ${result.adoptedCopies}")
                    android.util.Log.i("LocalScan", "библиотека пересобрана")
                } catch (e: Exception) {
                    android.util.Log.e("LocalScan", "ошибка сканирования: " + e.message, e)
                } finally {
                    App.finishScan()
                }
            }
        }
    }

    companion object {
        private const val DEBUG_ACTION = "cheese.nia.player.DEBUG"
        private val MAGNET = Regex("magnet:\\?[^\\s\"'<>]+")
        private var localScanDone = false
    }
}

@Composable
private fun RootContent() {
    val stack by App.stack
    val current = stack.last()
    val playerState by PlayerController.state.collectAsState()
    val nowPlayingOpen by App.nowPlayingOpen
    val queueOpen by App.queueOpen
    val searchOpen by App.searchOpen
    val context = LocalContext.current
    val swipeScope = androidx.compose.runtime.rememberCoroutineScope()
    val dismissVelocity = with(androidx.compose.ui.platform.LocalDensity.current) { DISMISS_VELOCITY_DP.dp.toPx() }
    val detailSwipe = remember(swipeScope, dismissVelocity) {
        DetailSwipe(swipeScope, dismissVelocity) {
            App.pop()
        }
    }
    val screens = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val layers = stack.filterIndexed { index, target -> index > 0 || navEntries.none { it.target::class == target::class } }
    val transitions = remember { LayerTransitions(swipeScope) }
    transitions.update(layers, detailSwipe)

    BackHandler {
        when {
            queueOpen -> App.queueOpen.value = false
            nowPlayingOpen -> App.nowPlayingOpen.value = false
            searchOpen -> App.searchOpen.value = false
            !App.pop() -> (context as? ComponentActivity)?.moveTaskToBack(true)
        }
    }

    val isRoot = layers.isEmpty()
    val hasTrack = playerState.items.isNotEmpty()
    val stackRoot = stack.first()
    val pager = rememberPagerState(
        initialPage = navEntries.indexOfFirst { it.target::class == stackRoot::class }.coerceAtLeast(0),
        pageCount = { navEntries.size },
    )
    val rootTarget = navEntries.indexOfFirst { it.target::class == stackRoot::class }
    LaunchedEffect(rootTarget) {
        if (rootTarget >= 0 && pager.currentPage != rootTarget) {
            pager.animateScrollToPage(rootTarget)
        }
    }
    LaunchedEffect(pager.settledPage) {
        val entry = navEntries[pager.settledPage]
        val stackNow = App.stack.value
        if (stackNow.size == 1 && stackNow.first()::class != entry.target::class) {
            App.stack.value = listOf(entry.target)
        }
    }

    val navInset = androidx.compose.foundation.layout.WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val navPad = BOTTOM_NAV_HEIGHT + navInset
    val navShown by animateFloatAsState(if (isRoot) 1f else 0f, tween(if (isRoot) 240 else 160), label = "bottom-nav")
    val navLift = with(androidx.compose.ui.platform.LocalDensity.current) { (navPad - navInset).toPx() }
    Box(Modifier.fillMaxSize().background(Base)) {
        Box(Modifier.fillMaxSize()) {
            val onRoot = stack.size == 1 && navEntries.any { it.target::class == current::class }
            val libraryTick by App.libraryTick
            val wallpaper by produceState(emptyList<String>(), libraryTick) {
                value = cheese.nia.player.ui.library.LibraryData.albums().mapNotNull { it.cover }.take(24)
            }
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .padding(bottom = navPad)
                    .clipToBounds()
                    .graphicsLayer { alpha = if (layers.isEmpty() || (layers.size == 1 && detailSwipe.offset.floatValue > 0f)) 1f else 0f },
            ) {
                val widthPx = constraints.maxWidth.toFloat()
                Box(
                    Modifier
                        .requiredWidth(maxWidth * 2)
                        .fillMaxHeight()
                        .graphicsLayer {
                            val progress = pager.currentPage + pager.currentPageOffsetFraction
                            translationX = widthPx / 2f - progress / (navEntries.size - 1) * widthPx
                        },
                ) {
                    cheese.nia.player.ui.library.ArtistMosaic(wallpaper, opacity = 0.18f, columns = 6, rows = 8)
                }
            }
            cheese.nia.player.ui.search.PullToSearch(enabled = !searchOpen) {
                Box(Modifier.fillMaxSize()) {
                HorizontalPager(
                    state = pager,
                    key = { navEntries[it].label },
                    userScrollEnabled = onRoot,
                    beyondViewportPageCount = 1,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = navPad)
                        .graphicsLayer { alpha = if (layers.isEmpty() || (layers.size == 1 && detailSwipe.offset.floatValue > 0f)) 1f else 0f },
                ) { page ->
                    Box(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val raw = (pager.currentPage - page) + pager.currentPageOffsetFraction
                                val distance = kotlin.math.abs(raw).coerceIn(0f, 1f)
                                val eased = distance * distance * (3f - 2f * distance)
                                val scale = 1f - PAGE_SCALE_DEPTH * eased
                                scaleX = scale
                                scaleY = scale
                                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(if (raw > 0f) 1f else 0f, 0.5f)
                            },
                    ) {
                        val pageOffset = remember(page) { { (pager.currentPage - page) + pager.currentPageOffsetFraction } }
                        androidx.compose.runtime.CompositionLocalProvider(cheese.nia.player.ui.library.LocalPageOffset provides pageOffset) {
                            ScreenFor(navEntries[page].target)
                        }
                    }
                }
                val shown = transitions.shown(layers)
                val revealing = detailSwipe.offset.floatValue > 0f
                shown.forEachIndexed { index, target ->
                    androidx.compose.runtime.key(App.screenKey(target)) {
                        val exiting = transitions.isExiting(target)
                        val top = index == layers.lastIndex && !exiting
                        val visible = exiting || top || (index == layers.lastIndex - 1 && revealing)
                        val enter = transitions.enterProgress(target)
                        val swipeable = top && App.isDetail(target)
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val progress = enter.value
                                    if (exiting) {
                                        alpha = 1f
                                        translationY = (1f - progress) * size.height
                                    } else {
                                        alpha = if (visible) progress else 0f
                                        translationY = (1f - progress) * LAYER_SHIFT_DP * density
                                    }
                                }
                                .then(if (swipeable) Modifier.detailSwipe(detailSwipe) else Modifier)
                                .background(Base)
                                .then(
                                    if (top) {
                                        Modifier.pointerInput(Unit) {
                                            awaitPointerEventScope {
                                                while (true) {
                                                    awaitPointerEvent()
                                                }
                                            }
                                        }
                                    } else {
                                        Modifier
                                    },
                                ),
                        ) {
                            Box(Modifier.fillMaxSize().navigationBarsPadding()) {
                                screens.SaveableStateProvider(App.screenKey(target)) {
                                    ScreenFor(target)
                                }
                            }
                        }
                    }
                }
                }
            }
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .graphicsLayer {
                        alpha = navShown
                        translationY = (1f - navShown) * size.height
                    }
                    .background(Glass),
            ) {
                if (navShown > 0f) {
                    BottomNav(current = navEntries[pager.targetPage].target, onNavigate = { root -> App.goToRoot(root) })
                }
            }
            AnimatedVisibility(
                visible = hasTrack,
                enter = slideInVertically(tween(260)) { it } + fadeIn(tween(200)),
                exit = slideOutVertically(tween(200)) { it } + fadeOut(tween(160)),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = navInset)
                    .graphicsLayer { translationY = -navLift * navShown },
            ) {
                MiniPlayer(
                    onOpen = { App.nowPlayingOpen.value = true },
                    onOpenQueue = { App.queueOpen.value = true },
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            AnimatedVisibility(
                visible = searchOpen,
                enter = slideInVertically(tween(280)) { -it / 4 } + fadeIn(tween(200)),
                exit = slideOutVertically(tween(200)) { -it / 4 } + fadeOut(tween(160)),
                modifier = Modifier.padding(bottom = if (isRoot) navPad else navInset),
            ) {
                cheese.nia.player.ui.search.SearchOverlay(onClose = { App.searchOpen.value = false })
            }
        }

        AnimatedVisibility(
            visible = nowPlayingOpen && hasTrack,
            enter = slideInVertically(tween(380)) { it / 3 } + fadeIn(tween(280)),
            exit = slideOutVertically(tween(260)) { it / 3 } + fadeOut(tween(220)),
        ) {
            NowPlayingScreen(
                onClose = { App.nowPlayingOpen.value = false },
                onOpenQueue = { App.queueOpen.value = true },
            )
        }

        AnimatedVisibility(
            visible = queueOpen && hasTrack,
            enter = slideInVertically(tween(380)) { it / 3 } + fadeIn(tween(280)),
            exit = slideOutVertically(tween(260)) { it / 3 } + fadeOut(tween(220)),
        ) {
            QueuePanel(onClose = { App.queueOpen.value = false })
        }

        cheese.nia.player.ui.screens.PairingRequestDialog()

        val activity = context as? MainActivity
        if (activity != null && activity.manageAllFilesPrompt && !App.splashVisible.value) {
            AllFilesAccessDialog(
                onOpenSettings = {
                    activity.manageAllFilesPrompt = false
                    activity.openManageAllFiles()
                },
                onCancel = { activity.manageAllFilesPrompt = false },
            )
        }

        cheese.nia.player.ui.screens.ZipImportDialog()

        val scanState = App.scanState.value
        if (scanState != null && !App.splashVisible.value) {
            ScanProgressDialog(scanState)
        }

        RadioToast(
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 150.dp),
        )

        AnimatedVisibility(
            visible = !nowPlayingOpen && !queueOpen && cheese.nia.player.data.Updates.bannerVisible(),
            enter = slideInVertically(tween(320)) { -it } + fadeIn(tween(220)),
            exit = slideOutVertically(tween(220)) { -it } + fadeOut(tween(180)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 8.dp),
        ) {
            cheese.nia.player.ui.components.UpdateBanner()
        }
    }
}

@Composable
private fun ScreenFor(target: NavTarget) {
    when (target) {
        is NavTarget.Home -> HomeScreen()
        is NavTarget.Albums -> AlbumsScreen()
        is NavTarget.Artists -> ArtistsScreen()
        is NavTarget.Search -> HomeScreen()
        is NavTarget.More -> MoreScreen()
        is NavTarget.Downloads -> DownloadsScreen()
        is NavTarget.Settings -> SettingsScreen()
        is NavTarget.Devices -> cheese.nia.player.ui.screens.DevicesScreen()
        is NavTarget.PeerLibrary -> cheese.nia.player.ui.screens.PeerLibraryScreen(target)
        is NavTarget.Album -> AlbumScreen(target)
        is NavTarget.PeerAlbum -> cheese.nia.player.ui.screens.PeerAlbumScreen(target)
        is NavTarget.Artist -> ArtistScreen(target)
        is NavTarget.YtmAlbum -> cheese.nia.player.ui.screens.YtmAlbumScreen(target)
        is NavTarget.YtmArtist -> cheese.nia.player.ui.screens.YtmArtistScreen(target)
    }
}

@Composable
private fun AllFilesAccessDialog(onOpenSettings: () -> Unit, onCancel: () -> Unit) {
    cheese.nia.player.ui.screens.NiaDialog(onDismiss = onCancel) {
        Text(
            tr("Для чтения папки Music нужен доступ ко всем файлам"),
            color = TextPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = MonoFont,
        )
        Text(
            tr("Разрешения на медиа не дают прямого доступа к файлам на Android 13+. Откройте настройки и выберите «Все файлы»."),
            color = TextFaint,
            fontSize = 13.sp,
            fontFamily = MonoFont,
        )
        cheese.nia.player.ui.screens.DialogButtons(tr("Открыть настройки"), "check", tr("Отмена"), onOpenSettings, onCancel)
    }
}

@Composable
private fun ScanProgressDialog(state: ScanState) {
    cheese.nia.player.ui.screens.NiaDialog(onDismiss = {}) {
        Text(
            tr("Сканирование музыки"),
            color = TextPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = MonoFont,
        )
        val fraction = if (state.total > 0) state.done.toFloat() / state.total else 0f
        val animatedFraction by animateFloatAsState(fraction, tween(250), label = "scan-progress")
        Box(
            Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(Glass),
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(animatedFraction)
                    .background(Accent),
            )
        }
        Text(
            "${state.done} / ${state.total}",
            color = TextFaint,
            fontSize = 13.sp,
            fontFamily = MonoFont,
        )
        if (state.fileName.isNotEmpty()) {
            Text(
                state.fileName,
                color = TextFaint,
                fontSize = 13.sp,
                fontFamily = MonoFont,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val PAGE_SCALE_DEPTH = 0.04f
private const val LAYER_SHIFT_DP = 28f
private val BOTTOM_NAV_HEIGHT = 61.dp
private const val LAYER_ENTER_MS = 220
private const val LAYER_EXIT_MS = 240

/** Keeps every open screen of the stack composed and animates screens in and out. */
private class LayerTransitions(private val scope: kotlinx.coroutines.CoroutineScope) {
    var exiting by mutableStateOf<NavTarget?>(null)
        private set
    private var previous: List<NavTarget> = emptyList()
    private var exitIndex = 0
    private val progress = HashMap<String, androidx.compose.animation.core.Animatable<Float, androidx.compose.animation.core.AnimationVector1D>>()
    private var exitJob: kotlinx.coroutines.Job? = null

    fun update(layers: List<NavTarget>, swipe: DetailSwipe) {
        if (layers == previous) {
            return
        }
        val keys = layers.map { App.screenKey(it) }.toSet()
        val removed = previous.lastOrNull()?.takeIf { App.screenKey(it) !in keys }
        val popped = removed != null && layers.size < previous.size && layers == previous.subList(0, layers.size)
        val swiped = swipe.offset.floatValue > 0f
        val added = layers.lastOrNull()?.takeIf { top -> previous.none { App.screenKey(it) == App.screenKey(top) } }
        exitJob?.cancel()
        exiting = null
        if (popped && !swiped && removed != null) {
            exitIndex = previous.lastIndex
            exiting = removed
            val animatable = progress.getOrPut(App.screenKey(removed)) { androidx.compose.animation.core.Animatable(1f) }
            exitJob = scope.launch {
                animatable.animateTo(0f, tween(LAYER_EXIT_MS))
                exiting = null
                progress.remove(App.screenKey(removed))
            }
        }
        if (swiped) {
            swipe.reset()
        }
        if (added != null) {
            val animatable = androidx.compose.animation.core.Animatable(0f)
            progress[App.screenKey(added)] = animatable
            scope.launch { animatable.animateTo(1f, tween(LAYER_ENTER_MS)) }
        }
        previous = layers
        progress.keys.retainAll(keys + listOfNotNull(exiting?.let { App.screenKey(it) }))
    }

    fun shown(layers: List<NavTarget>): List<NavTarget> {
        val leaving = exiting ?: return layers
        return layers + leaving
    }

    fun isExiting(target: NavTarget): Boolean {
        val leaving = exiting ?: return false
        return App.screenKey(leaving) == App.screenKey(target)
    }

    fun enterProgress(target: NavTarget): androidx.compose.runtime.State<Float> {
        val animatable = progress[App.screenKey(target)] ?: return FULL
        return animatable.asState()
    }

    companion object {
        private val FULL = mutableStateOf(1f)
    }
}
private const val DISMISS_FRACTION = 0.18f
private const val DISMISS_VELOCITY_DP = 900f

private class DetailSwipe(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val dismissVelocity: Float,
    private val onDismiss: () -> Unit,
) {
    val offset = androidx.compose.runtime.mutableFloatStateOf(0f)
    var height = 0f
    private var job: kotlinx.coroutines.Job? = null

    val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput || available.y >= 0f || offset.floatValue <= 0f) {
                return Offset.Zero
            }
            return Offset(0f, drag(available.y))
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput || available.y <= 0f) {
                return Offset.Zero
            }
            drag(available.y)
            return Offset(0f, available.y)
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (offset.floatValue <= 0f) {
                return Velocity.Zero
            }
            release(available.y)
            return available
        }
    }

    fun drag(delta: Float): Float {
        job?.cancel()
        val old = offset.floatValue
        val next = (old + delta).coerceAtLeast(0f)
        offset.floatValue = next
        return next - old
    }

    fun release(velocity: Float) {
        val start = offset.floatValue
        if (start <= 0f) {
            return
        }
        val dismiss = start > height * DISMISS_FRACTION || velocity > dismissVelocity
        val target = if (dismiss) height else 0f
        job?.cancel()
        job = scope.launch {
            androidx.compose.animation.core.animate(start, target, animationSpec = tween(if (dismiss) 200 else 220)) { position, _ ->
                offset.floatValue = position
            }
            if (dismiss) {
                onDismiss()
            }
        }
    }

    fun reset() {
        job?.cancel()
        job = null
        offset.floatValue = 0f
    }
}

private fun Modifier.detailSwipe(swipe: DetailSwipe): Modifier =
    this
        .onSizeChanged { swipe.height = it.height.toFloat() }
        .graphicsLayer { translationY = swipe.offset.floatValue }
        .nestedScroll(swipe.connection)
        .pointerInput(swipe) {
            val tracker = VelocityTracker()
            detectVerticalDragGestures(
                onDragStart = { tracker.resetTracking() },
                onDragEnd = { swipe.release(tracker.calculateVelocity().y) },
                onDragCancel = { swipe.release(0f) },
                onVerticalDrag = { change, amount ->
                    if (amount > 0f || swipe.offset.floatValue > 0f) {
                        change.consume()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        swipe.drag(amount)
                    }
                },
            )
        }

private class NavEntry(val target: NavTarget, val label: String, val icon: String)

private val navEntries get() = listOf(
    NavEntry(NavTarget.Home, tr("Главная"), "home"),
    NavEntry(NavTarget.Artists, tr("Артисты"), "artists"),
    NavEntry(NavTarget.Albums, tr("Альбомы"), "albums"),
    NavEntry(NavTarget.Downloads, tr("Загрузки"), "download"),
    NavEntry(NavTarget.More, tr("Ещё"), "more"),
)

@Composable
private fun BottomNav(current: NavTarget, onNavigate: (NavTarget) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Border),
        )
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(60.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (entry in navEntries) {
                val selected = entry.target::class == current::class
                val color = if (selected) Accent else TextFaint
                Column(
                    Modifier
                        .weight(1f)
                        .clickable { onNavigate(entry.target) }
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    PIcon(entry.icon, 22.dp, color)
                    Text(entry.label, color = if (selected) TextPrimary else TextFaint, fontSize = 12.sp, fontFamily = MonoFont)
                }
            }
        }
    }
}
