package ru.ponos.music.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import ru.ponos.music.audio.AudioTap
import java.io.File
import kotlin.random.Random

enum class Source { LOCAL, REMOTE, YOUTUBE }

enum class RepeatMode { OFF, ONE, ALL }

data class PlayItem(
    val key: Long,
    val title: String,
    val artist: String = "",
    val album: String? = null,
    val duration: Double? = null,
    val cover: String? = null,
    val source: Source,
    val url: String,
    val trackNo: Int? = null,
)

data class PlaybackState(
    val items: List<PlayItem> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffle: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    val error: String? = null,
    val paused: Boolean = false,
    val playerState: String = "idle",
)

object PlayerController {

    private const val TAG = "PlayerController"

    private lateinit var player: ExoPlayer
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state

    val current: PlayItem?
        get() {
            val s = _state.value
            return if (s.currentIndex in s.items.indices) s.items[s.currentIndex] else null
        }

    fun init(context: Context) {
        if (::player.isInitialized) return
        AudioTap.startMeterTicker()
        val tap = AudioTap.TappingProcessor()
        val renderersFactory = AudioTap.TappingRenderersFactory(context.applicationContext, tap)
        player = ExoPlayer.Builder(context.applicationContext, renderersFactory)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            .setHandleAudioBecomingNoisy(true)
            .setUsePlatformDiagnostics(true)
            .build()
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                emit { it.copy(isPlaying = isPlaying) }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val name = when (playbackState) {
                    Player.STATE_IDLE -> "idle"
                    Player.STATE_BUFFERING -> "buffering"
                    Player.STATE_READY -> "ready"
                    Player.STATE_ENDED -> "ended"
                    else -> "unknown"
                }
                emit { it.copy(playerState = name) }
                Log.d(TAG, "Состояние плеера: $name, playWhenReady=${player.playWhenReady}, isError=${player.playerError != null}")
                if (playbackState == Player.STATE_ENDED) {
                    onEnded()
                }
                if (playbackState == Player.STATE_IDLE) {
                    emit { it.copy(isPlaying = false) }
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                refreshProgress()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, playWhenReadyChangedReason: Int) {
                if (!playWhenReady && _state.value.isPlaying) {
                    emit { it.copy(isPlaying = false, paused = true) }
                } else if (playWhenReady) {
                    emit { it.copy(paused = false) }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val s = _state.value
                val name = s.items.getOrNull(s.currentIndex)?.title.orEmpty()
                Log.e(TAG, "Ошибка воспроизведения: ${error.errorCodeName} (${error.errorCode}), трек: $name", error)
                emit { it.copy(error = "${error.errorCodeName ?: "ошибка воспроизведения"}: $name", isPlaying = false) }
            }
        })
    }

    fun clear() {
        if (!::player.isInitialized) return
        player.clearMediaItems()
        _state.value = PlaybackState()
    }

    fun playQueue(items: List<PlayItem>, startIndex: Int) {
        if (items.isEmpty() || !::player.isInitialized) return
        val start = startIndex.coerceIn(0, items.size - 1)
        val mediaItems = items.map { toMediaItem(it) }
        Log.d(TAG, "Воспроизведение: ${items[start].title} [${items[start].source}] ${items[start].url}, очередь ${items.size}")
        player.setMediaItems(mediaItems, start, 0L)
        player.prepare()
        _state.value = PlaybackState(
            items = items,
            currentIndex = start,
            isPlaying = true,
            positionMs = 0L,
            durationMs = items[start].duration?.toLong()?.times(1000) ?: 0L,
            shuffle = _state.value.shuffle,
            repeat = _state.value.repeat,
        )
        player.playWhenReady = true
        player.play()
    }

    fun playNext(items: List<PlayItem>, afterIndex: Int) {
        val s = _state.value
        if (s.currentIndex < 0) {
            playQueue(items, 0)
            return
        }
        val insertAt = (s.currentIndex + 1).coerceAtMost(s.items.size)
        val merged = s.items.toMutableList()
        merged.addAll(insertAt, items)
        val mediaItems = merged.map { toMediaItem(it) }
        player.setMediaItems(mediaItems, s.currentIndex, player.currentPosition)
        _state.value = PlaybackState(items = merged, currentIndex = s.currentIndex, isPlaying = true, positionMs = player.currentPosition, durationMs = s.durationMs, shuffle = s.shuffle, repeat = s.repeat)
    }

    fun playRandom(items: List<PlayItem>) {
        if (items.isEmpty()) return
        playQueue(items, Random.nextInt(items.size))
    }

    fun next() {
        if (!::player.isInitialized) return
        player.seekToNextMediaItem()
        refreshProgress()
    }

    fun previous() {
        if (!::player.isInitialized) return
        if (player.currentPosition > 3000) {
            player.seekTo(0L)
        } else {
            player.seekToPreviousMediaItem()
        }
        refreshProgress()
    }

    fun togglePlayPause() {
        if (!::player.isInitialized) return
        if (player.isPlaying) player.pause() else player.play()
    }

    fun seekToItem(index: Int) {
        if (!::player.isInitialized) return
        val s = _state.value
        if (index !in s.items.indices) return
        player.seekTo(index, 0L)
        emit { it.copy(currentIndex = index) }
        refreshProgress()
    }

    fun seekTo(ms: Long) {
        if (!::player.isInitialized) return
        player.seekTo(ms)
        emit { it.copy(positionMs = ms) }
    }

    fun setShuffle(enabled: Boolean) {
        if (!_state.value.items.isNotEmpty()) return
        if (enabled) {
            val order = _state.value.items.indices.shuffled()
            val keep = _state.value.currentIndex
            val ordered = order.map { _state.value.items[it] }
            val newIndex = ordered.indexOfFirst { it.key == _state.value.items[keep].key }.coerceAtLeast(0)
            player.setMediaItems(ordered.map { toMediaItem(it) }, newIndex, player.currentPosition)
            _state.value = PlaybackState(items = ordered, currentIndex = newIndex, isPlaying = true, positionMs = player.currentPosition, durationMs = _state.value.durationMs, shuffle = true, repeat = _state.value.repeat)
        } else {
            val items = _state.value.items
            val currentIndex = _state.value.currentIndex
            player.setMediaItems(items.map { toMediaItem(it) }, currentIndex, player.currentPosition)
            _state.value = PlaybackState(items = items, currentIndex = currentIndex, isPlaying = true, positionMs = player.currentPosition, durationMs = _state.value.durationMs, shuffle = false, repeat = _state.value.repeat)
        }
    }

    fun setRepeat(mode: RepeatMode) {
        emit { it.copy(repeat = mode) }
    }

    fun removeCurrent() {
        val s = _state.value
        if (s.items.size <= 1) {
            clear()
            return
        }
        val remaining = s.items.filterIndexed { index, _ -> index != s.currentIndex }
        playQueue(remaining, 0)
    }

    fun refreshProgress() {
        if (!::player.isInitialized) return
        val s = _state.value
        emit {
            PlaybackState(
                items = s.items,
                currentIndex = s.currentIndex,
                isPlaying = s.isPlaying,
                positionMs = player.currentPosition,
                durationMs = player.duration.takeIf { it > 0 } ?: s.durationMs,
                shuffle = s.shuffle,
                repeat = s.repeat,
                error = s.error,
                paused = s.paused,
                playerState = s.playerState,
            )
        }
    }

    private fun onEnded() {
        val s = _state.value
        if (s.repeat == RepeatMode.ONE) {
            player.seekTo(0L)
            player.play()
            return
        }
        val atLast = player.currentMediaItemIndex >= player.mediaItemCount - 1
        if (atLast && s.repeat == RepeatMode.ALL) {
            player.seekTo(0, 0L)
            player.play()
            return
        }
        if (atLast) {
            emit { it.copy(isPlaying = false, positionMs = 0L) }
            return
        }
        player.seekToNextMediaItem()
        player.play()
        refreshProgress()
    }

    private fun toMediaItem(item: PlayItem): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(item.title)
            .setArtist(item.artist)
            .setAlbumTitle(item.album)
            .build()
        val uri = if (item.source == Source.LOCAL) {
            Uri.fromFile(File(item.url.substringAfter("file://")))
        } else {
            Uri.parse(item.url)
        }
        return MediaItem.Builder()
            .setUri(uri)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun emit(transform: (PlaybackState) -> PlaybackState) {
        _state.value = transform(_state.value)
    }
}
