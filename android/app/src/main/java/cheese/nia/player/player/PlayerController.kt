package cheese.nia.player.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import cheese.nia.player.audio.AnalyzingRenderersFactory
import cheese.nia.player.data.api.RadioMood
import cheese.nia.player.data.api.RadioResult
import cheese.nia.player.data.api.Track
import java.io.File
import cheese.nia.player.i18n.tr

data class PlaybackState(
    val items: List<PlayItem> = emptyList(),
    val index: Int = -1,
    val isPlaying: Boolean = false,
    val buffering: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val error: String? = null,
    val radioLoading: Boolean = false,
    val radioError: String? = null,
    val radioVideo: String? = null,
    val radioMoods: List<RadioMood> = emptyList(),
    val radioMood: String? = null,
) {
    val current: PlayItem?
        get() = items.getOrNull(index)
}

object PlayerController {

    private const val TAG = "PlayerController"
    private const val ERROR_SKIP_DELAY_MS = 1500L
    private const val SAVE_INTERVAL_MS = 5000L
    private const val RESTART_THRESHOLD_MS = 3000L

    lateinit var player: ExoPlayer
        private set

    private val mutableState = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = mutableState

    private val main = Handler(Looper.getMainLooper())
    private val io = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private lateinit var appContext: Context
    private lateinit var store: PlayerStore
    private var unshuffled: List<PlayItem>? = null
    private val listeners = mutableListOf<(PlayItem) -> Unit>()

    private val saveTick = object : Runnable {
        override fun run() {
            save()
            if (::player.isInitialized && player.isPlaying) {
                main.postDelayed(this, SAVE_INTERVAL_MS)
            }
        }
    }

    private val errorSkip = Runnable {
        if (player.playerError != null && player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
            player.prepare()
            player.play()
        }
    }

    val current: PlayItem?
        get() = mutableState.value.current

    val isReady: Boolean
        get() = ::player.isInitialized

    @OptIn(UnstableApi::class)
    fun init(context: Context) {
        if (::player.isInitialized) {
            return
        }
        appContext = context.applicationContext
        store = PlayerStore(appContext)
        val resolver = androidx.media3.datasource.ResolvingDataSource.Resolver { spec ->
            if (spec.uri.scheme == "yt") {
                val video = spec.uri.host.orEmpty()
                spec.withUri(Uri.parse(cheese.nia.player.data.Sources.youtubeStream(video)))
            } else {
                spec
            }
        }
        val dataSource = androidx.media3.datasource.ResolvingDataSource.Factory(
            androidx.media3.datasource.DefaultDataSource.Factory(appContext),
            resolver,
        )
        player = ExoPlayer.Builder(appContext, AnalyzingRenderersFactory(appContext))
            .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dataSource))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(PlayerListener())
        restore()
    }

    fun ensureService(context: Context) {
        try {
            context.startService(Intent(context, PlaybackService::class.java))
        } catch (e: Exception) {
            Log.w(TAG, "Не удалось запустить сервис воспроизведения", e)
        }
    }

    fun onPlay(listener: (PlayItem) -> Unit) {
        listeners.add(listener)
    }

    fun positionMs(): Long {
        return if (isReady) player.currentPosition.coerceAtLeast(0L) else 0L
    }

    fun durationMs(): Long {
        if (!isReady) {
            return 0L
        }
        val duration = player.duration
        if (duration != C.TIME_UNSET && duration > 0) {
            return duration
        }
        val fallback = current?.duration ?: 0.0
        return (fallback * 1000).toLong()
    }

    fun playQueue(items: List<PlayItem>, startIndex: Int, startPositionMs: Long = 0L) {
        if (items.isEmpty() || !isReady) {
            return
        }
        val start = startIndex.coerceIn(0, items.size - 1)
        unshuffled = null
        player.shuffleModeEnabled = false
        player.setMediaItems(items.map { toMediaItem(it) }, start, startPositionMs)
        player.prepare()
        player.play()
        ensureService(appContext)
        emit { it.copy(radioVideo = null, radioMoods = emptyList(), radioMood = null) }
        sync()
    }

    fun playTracks(tracks: List<Track>, startIndex: Int) {
        playQueue(tracks.map { PlayItem.fromRemote(it) }, startIndex)
    }

    fun playRandom(items: List<PlayItem>) {
        if (items.isEmpty()) {
            return
        }
        playQueue(items.shuffled(), 0)
    }

    fun playAt(index: Int) {
        if (!isReady || index !in 0 until player.mediaItemCount) {
            return
        }
        player.seekTo(index, 0L)
        if (player.playbackState == Player.STATE_IDLE) {
            player.prepare()
        }
        player.play()
    }

    fun playNext(items: List<PlayItem>) {
        if (items.isEmpty() || !isReady) {
            return
        }
        if (player.mediaItemCount == 0) {
            playQueue(items, 0)
            return
        }
        val at = player.currentMediaItemIndex + 1
        player.addMediaItems(at, items.map { toMediaItem(it) })
        val original = unshuffled
        val currentItem = current
        if (original != null && currentItem != null) {
            val position = original.indexOf(currentItem)
            val list = original.toMutableList()
            list.addAll(if (position >= 0) position + 1 else list.size, items)
            unshuffled = list
        }
        sync()
    }

    fun addToQueue(items: List<PlayItem>) {
        if (items.isEmpty() || !isReady) {
            return
        }
        if (player.mediaItemCount == 0) {
            playQueue(items, 0)
            return
        }
        player.addMediaItems(items.map { toMediaItem(it) })
        val original = unshuffled
        if (original != null) {
            unshuffled = original + items
        }
        sync()
    }

    fun removeAt(index: Int) {
        if (!isReady || index !in 0 until player.mediaItemCount || index == player.currentMediaItemIndex) {
            return
        }
        val removed = itemAt(index)
        player.removeMediaItem(index)
        val original = unshuffled
        if (original != null && removed != null) {
            unshuffled = original - removed
        }
        sync()
    }

    fun moveItem(from: Int, to: Int) {
        if (!isReady || from == to || from !in 0 until player.mediaItemCount || to !in 0 until player.mediaItemCount) {
            return
        }
        player.moveMediaItem(from, to)
        sync()
    }

    fun clear() {
        if (!isReady) {
            return
        }
        player.stop()
        player.clearMediaItems()
        unshuffled = null
        sync()
        save()
    }

    fun toggle() {
        if (!isReady || player.mediaItemCount == 0) {
            return
        }
        if (player.isPlaying) {
            player.pause()
            return
        }
        if (player.playbackState == Player.STATE_IDLE) {
            player.prepare()
        }
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(player.currentMediaItemIndex, 0L)
        }
        player.play()
        ensureService(appContext)
    }

    fun next() {
        if (!isReady) {
            return
        }
        if (player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
        } else if (player.mediaItemCount > 0 && player.repeatMode == Player.REPEAT_MODE_ALL) {
            player.seekTo(0, 0L)
        }
    }

    fun previous() {
        if (!isReady) {
            return
        }
        if (player.currentPosition > RESTART_THRESHOLD_MS || !player.hasPreviousMediaItem()) {
            player.seekTo(0L)
            return
        }
        player.seekToPreviousMediaItem()
    }

    fun canSkip(forward: Boolean): Boolean {
        if (!isReady || player.mediaItemCount == 0) {
            return false
        }
        if (forward) {
            return player.hasNextMediaItem() || player.repeatMode == Player.REPEAT_MODE_ALL
        }
        return player.hasPreviousMediaItem()
    }

    fun previousTrack() {
        if (!isReady) {
            return
        }
        if (player.hasPreviousMediaItem()) {
            player.seekToPreviousMediaItem()
        } else {
            player.seekTo(0L)
        }
    }

    fun seekTo(ms: Long) {
        if (!isReady) {
            return
        }
        player.seekTo(ms.coerceAtLeast(0L))
        save()
    }

    fun toggleShuffle() {
        if (!isReady) {
            return
        }
        val items = items()
        val index = player.currentMediaItemIndex
        val currentItem = items.getOrNull(index)
        if (currentItem == null) {
            emit { it.copy(shuffle = !it.shuffle) }
            return
        }
        val original = unshuffled
        if (original != null) {
            val position = original.indexOf(currentItem).coerceAtLeast(0)
            replaceAround(original.subList(0, position), original.subList((position + 1).coerceAtMost(original.size), original.size))
            unshuffled = null
        } else {
            unshuffled = items
            val rest = items.filterIndexed { i, _ -> i != index }.shuffled()
            replaceAround(emptyList(), rest)
        }
        sync()
        save()
    }

    fun cycleRepeat() {
        if (!isReady) {
            return
        }
        player.repeatMode = when (player.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    fun startRadio(seed: PlayItem) {
        loadRadio(seed.videoId, seed.title, seed.artist, null) { result ->
            applyRadio(seed, result)
        }
    }

    fun retuneRadio(mood: RadioMood) {
        val state = mutableState.value
        val video = state.radioVideo ?: return
        if (state.radioMood == mood.id) {
            return
        }
        loadRadio(video, null, null, mood) { result ->
            applyRetune(result)
        }
    }

    private fun loadRadio(videoId: String?, title: String?, artist: String?, mood: RadioMood?, onReady: (RadioResult) -> Unit) {
        if (mutableState.value.radioLoading) {
            return
        }
        val known = if (mood == null) emptyList() else mutableState.value.radioMoods
        emit { it.copy(radioLoading = true, radioError = null) }
        io.launch {
            try {
                val result = cheese.nia.player.data.Sources.radio(
                    videoId = videoId,
                    title = if (videoId == null) title else null,
                    artist = if (videoId == null) artist else null,
                    mood = mood,
                    moods = known,
                )
                withContext(Dispatchers.Main) {
                    onReady(result)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Радио не собралось", e)
                withContext(Dispatchers.Main) {
                    emit { it.copy(radioLoading = false, radioError = e.message ?: tr("ошибка")) }
                    main.postDelayed({ emit { s -> s.copy(radioError = null) } }, 4000L)
                }
            }
        }
    }

    fun saveToLibrary(item: PlayItem, onResult: (String?) -> Unit) {
        val video = item.videoId
        if (video == null) {
            onResult(tr("не YouTube-трек"))
            return
        }
        io.launch {
            val error = try {
                cheese.nia.player.data.local.PhoneDownloads.addYoutube(video, item.title, item.artist, item.album, item.thumbnail, item.duration)
                null
            } catch (e: Exception) {
                e.message ?: tr("ошибка")
            }
            withContext(Dispatchers.Main) {
                onResult(error)
            }
        }
    }

    fun save() {
        if (!isReady) {
            return
        }
        val items = items()
        val snapshot = PlayerSnapshot(
            items = items,
            index = player.currentMediaItemIndex,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            repeat = when (player.repeatMode) {
                Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                else -> RepeatMode.OFF
            },
            unshuffled = unshuffled,
        )
        io.launch {
            store.write(snapshot)
        }
    }

    private fun restore() {
        val snapshot = store.read()
        if (snapshot == null || snapshot.items.isEmpty()) {
            sync()
            return
        }
        unshuffled = snapshot.unshuffled
        val index = snapshot.index.coerceIn(0, snapshot.items.size - 1)
        player.setMediaItems(snapshot.items.map { toMediaItem(it) }, index, snapshot.positionMs)
        player.repeatMode = when (snapshot.repeat) {
            RepeatMode.ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        }
        player.playWhenReady = false
        player.prepare()
        sync()
    }

    private fun applyRadio(seed: PlayItem, result: RadioResult) {
        val tracks = result.tracks.map { PlayItem.fromRemote(it) }
        if (tracks.isEmpty()) {
            radioEmpty()
            return
        }
        val currentItem = current
        val playingSeed = currentItem != null && currentItem.key == seed.key && player.isPlaying
        if (playingSeed) {
            val rest = tracks.filter { it.key != seed.key && (seed.videoId == null || it.videoId != seed.videoId) }
            unshuffled = null
            replaceAround(emptyList(), rest)
            sync()
            save()
        } else {
            playQueue(tracks, 0)
        }
        emit { it.copy(radioLoading = false, radioVideo = result.videoId, radioMoods = result.moods, radioMood = result.mood) }
    }

    private fun applyRetune(result: RadioResult) {
        val tracks = result.tracks.map { PlayItem.fromRemote(it) }
        val items = items()
        val index = player.currentMediaItemIndex
        if (tracks.isEmpty() || index !in items.indices) {
            radioEmpty()
            return
        }
        val kept = items.take(index + 1)
        val keys = kept.map { it.key }.toHashSet()
        val videos = kept.mapNotNull { it.videoId }.toHashSet()
        val rest = tracks.filter { it.key !in keys && (it.videoId == null || it.videoId !in videos) }
        unshuffled = null
        replaceAround(items.take(index), rest)
        sync()
        save()
        emit { it.copy(radioLoading = false, radioMood = result.mood) }
    }

    private fun radioEmpty() {
        emit { it.copy(radioLoading = false, radioError = tr("YouTube Music ничего не предложил")) }
        main.postDelayed({ emit { s -> s.copy(radioError = null) } }, 4000L)
    }

    private fun replaceAround(before: List<PlayItem>, after: List<PlayItem>) {
        val index = player.currentMediaItemIndex
        val count = player.mediaItemCount
        if (index + 1 < count) {
            player.removeMediaItems(index + 1, count)
        }
        if (index > 0) {
            player.removeMediaItems(0, index)
        }
        if (before.isNotEmpty()) {
            player.addMediaItems(0, before.map { toMediaItem(it) })
        }
        if (after.isNotEmpty()) {
            player.addMediaItems(before.size + 1, after.map { toMediaItem(it) })
        }
    }

    private fun itemAt(index: Int): PlayItem? {
        if (index !in 0 until player.mediaItemCount) {
            return null
        }
        return player.getMediaItemAt(index).localConfiguration?.tag as? PlayItem
    }

    private fun items(): List<PlayItem> {
        val result = ArrayList<PlayItem>(player.mediaItemCount)
        for (i in 0 until player.mediaItemCount) {
            val item = itemAt(i)
            if (item != null) {
                result.add(item)
            }
        }
        return result
    }

    private fun sync() {
        if (!isReady) {
            return
        }
        val items = items()
        emit {
            it.copy(
                items = items,
                index = if (items.isEmpty()) -1 else player.currentMediaItemIndex,
                isPlaying = player.isPlaying,
                buffering = player.playbackState == Player.STATE_BUFFERING,
                shuffle = unshuffled != null,
                repeat = when (player.repeatMode) {
                    Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                    Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                    else -> RepeatMode.OFF
                },
            )
        }
    }

    private fun toMediaItem(item: PlayItem): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(item.title)
            .setArtist(item.artist)
            .setAlbumTitle(item.album)
            .setTrackNumber(item.trackNo)
            .setArtworkUri(artworkUri(item.cover))
            .build()
        val builder = MediaItem.Builder()
            .setMediaId(item.key)
            .setUri(item.streamUri())
            .setMediaMetadata(metadata)
            .setTag(item)
        val start = item.clipStart
        if (item.source == Source.LOCAL && start != null) {
            val clipping = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs((start * 1000).toLong())
            val end = item.clipEnd
            if (end != null) {
                clipping.setEndPositionMs((end * 1000).toLong())
            }
            builder.setClippingConfiguration(clipping.build())
        }
        return builder.build()
    }

    private fun artworkUri(cover: String?): Uri? {
        if (cover.isNullOrBlank()) {
            return null
        }
        if (cover.startsWith("http://") || cover.startsWith("https://")) {
            return Uri.parse(cover)
        }
        val file = File(cover.removePrefix("file://"))
        return if (file.exists()) Uri.fromFile(file) else null
    }

    private fun emit(transform: (PlaybackState) -> PlaybackState) {
        mutableState.value = transform(mutableState.value)
    }

    private class PlayerListener : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            sync()
            save()
            if (isPlaying) {
                main.removeCallbacks(saveTick)
                main.postDelayed(saveTick, SAVE_INTERVAL_MS)
                val item = current
                if (item != null) {
                    listeners.forEach { it(item) }
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                emit { it.copy(error = null) }
            }
            sync()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            main.removeCallbacks(errorSkip)
            emit { it.copy(error = null) }
            sync()
            save()
            val item = mediaItem?.localConfiguration?.tag as? PlayItem
            if (item != null && player.isPlaying) {
                listeners.forEach { it(item) }
            }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            sync()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            sync()
            save()
        }

        override fun onPlayerError(error: PlaybackException) {
            val name = current?.title.orEmpty()
            Log.e(TAG, "Ошибка воспроизведения: ${error.errorCodeName}, трек: $name", error)
            emit { it.copy(error = "${error.errorCodeName}: $name") }
            sync()
            main.removeCallbacks(errorSkip)
            main.postDelayed(errorSkip, ERROR_SKIP_DELAY_MS)
        }
    }
}
