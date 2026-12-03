package ru.ponos.music

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.ponos.music.data.AppSettings
import ru.ponos.music.data.scan.LocalScanner
import ru.ponos.music.data.sync.SyncManager
import ru.ponos.music.player.PlayerController
import ru.ponos.music.ui.components.CoverImage
import ru.ponos.music.ui.components.formatDurationShort
import ru.ponos.music.ui.screens.AlbumScreen
import ru.ponos.music.ui.screens.AlbumsScreen
import ru.ponos.music.ui.screens.ArtistScreen
import ru.ponos.music.ui.screens.ArtistsScreen
import ru.ponos.music.ui.screens.DownloadsScreen
import ru.ponos.music.ui.screens.HomeScreen
import ru.ponos.music.ui.screens.MoreScreen
import ru.ponos.music.ui.screens.NowPlayingScreen
import ru.ponos.music.ui.screens.SearchScreen
import ru.ponos.music.ui.screens.SettingsScreen
import ru.ponos.music.ui.screens.SyncScreen
import ru.ponos.music.ui.theme.PonosTheme

class MainActivity : ComponentActivity() {

    private val storagePermissionLauncher: ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                doLocalScan()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        App.init(this)
        if (AppSettings.autoSync && AppSettings.serverUrl.isNotBlank()) {
            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    try {
                        SyncManager.pull(this@MainActivity, App.db) { }
                        AppSettings.lastPull = System.currentTimeMillis()
                    } catch (e: Exception) {
                    }
                }
            }
        }
        launchLocalScan()
        setContent {
            PonosTheme {
                RootContent()
            }
        }
    }

    private fun storagePermission(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            android.Manifest.permission.READ_MEDIA_AUDIO
        } else {
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        }

    private fun launchLocalScan() {
        if (ContextCompat.checkSelfPermission(this, storagePermission()) == PackageManager.PERMISSION_GRANTED) {
            doLocalScan()
        } else {
            storagePermissionLauncher.launch(storagePermission())
        }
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
                    val existing = App.db.existingLocalSignatures()
                    val scan = LocalScanner.scanDir(musicDir, this@MainActivity, existing) { progress ->
                        App.onScanProgress(progress)
                    }
                    android.util.Log.i("LocalScan", "всего файлов: ${scan.total}, новых/изменённых: ${scan.items.size}")
                    if (scan.items.isNotEmpty()) {
                        val result = App.db.importTracks(scan.items) { progress ->
                            App.onImportProgress(progress.total, progress.current, progress.title)
                        }
                        android.util.Log.i("LocalScan", "добавлено: ${result.added}, обновлено: ${result.updated}, пропущено: ${result.skipped}, ошибок: ${result.errors.size}")
                        if (result.errors.isNotEmpty()) {
                            android.util.Log.i("LocalScan", "первые ошибки: " + result.errors.take(5))
                        }
                    }
                    App.db.rebuildLibrary()
                    App.libraryTick.value++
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
        private var localScanDone = false
    }
}

@Composable
private fun RootContent() {
    val stack by App.stack
    val current = stack.last()
    val playerState by PlayerController.state.collectAsState()

    val context = LocalContext.current
    BackHandler {
        when (current) {
            is NavTarget.NowPlaying -> Unit
            else -> if (!App.pop()) {
                (context as? ComponentActivity)?.let { it.finish() }
            }
        }
    }

    val isRoot = current is NavTarget.Home ||
        current is NavTarget.Albums ||
        current is NavTarget.Artists ||
        current is NavTarget.Search ||
        current is NavTarget.More

    val miniVisible = playerState.items.isNotEmpty() && current !is NavTarget.NowPlaying

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            Column {
                if (miniVisible) {
                    MiniPlayer(onOpen = { App.navigate(NavTarget.NowPlaying) })
                }
                if (isRoot) {
                    BottomNav(current = current, onNavigate = { root -> App.goToRoot(root) })
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when (current) {
                is NavTarget.Home -> HomeScreen()
                is NavTarget.Albums -> AlbumsScreen()
                is NavTarget.Artists -> ArtistsScreen()
                is NavTarget.Search -> SearchScreen()
                is NavTarget.More -> MoreScreen()
                is NavTarget.Downloads -> DownloadsScreen()
                is NavTarget.Settings -> SettingsScreen()
                is NavTarget.Sync -> SyncScreen()
                is NavTarget.Album -> AlbumScreen(current)
                is NavTarget.Artist -> ArtistScreen(current)
                is NavTarget.NowPlaying -> NowPlayingScreen()
                is NavTarget.YtmAlbum -> Unit
                is NavTarget.YtmArtist -> Unit
            }
        }
    }
}

@Composable
private fun MiniPlayer(onOpen: () -> Unit) {
    val state by PlayerController.state.collectAsState()
    val item = state.items.getOrNull(state.currentIndex)
    if (item == null) return

    LaunchedEffect(state.currentIndex) {
        while (true) {
            PlayerController.refreshProgress()
            kotlinx.coroutines.delay(500)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onOpen)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(uri = item.cover, modifier = Modifier.size(40.dp), radius = 8)
        Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (state.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when {
                    state.error != null -> "Ошибка: ${state.error}"
                    state.paused -> "Пауза"
                    else -> item.artist
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (state.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = { PlayerController.togglePlayPause() }) {
            Icon(
                imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (state.isPlaying) "Пауза" else "Играть",
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        IconButton(onClick = {
            PlayerController.next()
        }) {
            Icon(Icons.Filled.SkipNext, contentDescription = "Следующий", tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun BottomNav(current: NavTarget, onNavigate: (NavTarget) -> Unit) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
        NavigationBarItem(
            selected = current is NavTarget.Home,
            onClick = { onNavigate(NavTarget.Home) },
            icon = { Icon(Icons.Filled.Home, contentDescription = "Главная") },
            label = { Text("Главная") },
        )
        NavigationBarItem(
            selected = current is NavTarget.Albums,
            onClick = { onNavigate(NavTarget.Albums) },
            icon = { Icon(Icons.Filled.LibraryMusic, contentDescription = "Альбомы") },
            label = { Text("Альбомы") },
        )
        NavigationBarItem(
            selected = current is NavTarget.Artists,
            onClick = { onNavigate(NavTarget.Artists) },
            icon = { Icon(Icons.Filled.FolderOpen, contentDescription = "Артисты") },
            label = { Text("Артисты") },
        )
        NavigationBarItem(
            selected = current is NavTarget.Search,
            onClick = { onNavigate(NavTarget.Search) },
            icon = { Icon(Icons.Filled.Search, contentDescription = "Поиск") },
            label = { Text("Поиск") },
        )
        NavigationBarItem(
            selected = current is NavTarget.More,
            onClick = { onNavigate(NavTarget.More) },
            icon = { Icon(Icons.Filled.MoreHoriz, contentDescription = "Ещё") },
            label = { Text("Ещё") },
        )
    }
}
