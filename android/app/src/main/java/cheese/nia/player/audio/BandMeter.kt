package cheese.nia.player.audio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class SpectrumFrame {
    val data = FloatArray(Spectrum.BINS)
    var valid = false
        private set

    fun refresh(active: Boolean): SpectrumFrame? {
        valid = active && Spectrum.read(data)
        return if (valid) this else null
    }

    fun average(fromHz: Float, toHz: Float): Float {
        return Spectrum.averageRange(data, fromHz, toHz)
    }
}

class BandMeter {
    val levels = FloatArray(BANDS)

    private val means = FloatArray(BANDS)

    fun update(spectrum: SpectrumFrame?): FloatArray {
        for (band in 0 until BANDS) {
            val raw = spectrum?.average(BAND_EDGES[band], BAND_EDGES[band + 1]) ?: 0f
            means[band] += (raw - means[band]) * MEAN_RATE
            val target = min(1f, max(0f, (raw - means[band] * 0.8f) * 3.2f))
            val rate = if (target > levels[band]) ATTACK else RELEASE
            levels[band] += (target - levels[band]) * rate
        }
        return levels
    }

    companion object {
        const val BANDS = 4

        private const val MEAN_RATE = 0.03f
        private const val ATTACK = 0.6f
        private const val RELEASE = 0.12f
        private val BAND_EDGES = floatArrayOf(30f, 160f, 700f, 3000f, 12000f)
    }
}

class BarsMeter(val count: Int) {
    val levels = FloatArray(count)

    private val fall = FloatArray(count)
    private val targets = FloatArray(count)

    fun update(spectrum: SpectrumFrame?): Float {
        val ratio = MAX_HZ / MIN_HZ
        for (i in 0 until count) {
            val from = MIN_HZ * ratio.pow(i.toFloat() / count)
            val to = MIN_HZ * ratio.pow((i + 1).toFloat() / count)
            val raw = spectrum?.average(from, to) ?: 0f
            targets[i] = max(0f, (raw - 0.15f) / 0.85f).pow(1.5f)
        }
        for (i in 0 until count) {
            for (j in 0 until count) {
                if (j != i) {
                    targets[j] = max(targets[j], targets[i] / MONSTERCAT.pow(abs(i - j).toFloat()))
                }
            }
        }
        var total = 0f
        for (i in 0 until count) {
            if (targets[i] >= levels[i]) {
                levels[i] = targets[i]
                fall[i] = 0f
            } else {
                fall[i] += GRAVITY
                levels[i] = max(targets[i], levels[i] - fall[i])
            }
            total += levels[i]
        }
        return total
    }

    companion object {
        const val MIN_LEVEL = 0.004f

        private const val MIN_HZ = 40f
        private const val MAX_HZ = 12000f
        private const val GRAVITY = 0.0035f
        private const val MONSTERCAT = 1.6f
    }
}

private const val FRAME_INTERVAL_NS = 16_666_667L
private const val IDLE_POLL_MS = 250L

@Composable
fun AnalyserFrame(enabledWhenVisible: Boolean, onFrame: () -> Boolean) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val lifecycleState = lifecycle.currentStateFlow.collectAsState()
    val enabled = enabledWhenVisible && lifecycleState.value.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    val callback = rememberUpdatedState(onFrame)
    androidx.compose.runtime.DisposableEffect(enabled) {
        if (enabled) {
            Spectrum.acquire()
        }
        onDispose {
            if (enabled) {
                Spectrum.release()
            }
        }
    }
    LaunchedEffect(enabled) {
        if (!enabled) {
            return@LaunchedEffect
        }
        var lastBucket = -1L
        while (true) {
            val bucket = withFrameNanos { it } / FRAME_INTERVAL_NS
            if (bucket == lastBucket) {
                continue
            }
            lastBucket = bucket
            if (!callback.value()) {
                kotlinx.coroutines.delay(IDLE_POLL_MS)
            }
        }
    }
}
