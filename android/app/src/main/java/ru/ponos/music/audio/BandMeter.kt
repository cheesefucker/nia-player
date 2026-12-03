package ru.ponos.music.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

class BandMeter {

    private val fftSize = 2048
    private val binCount = fftSize / 2
    private val minDb = -100f
    private val maxDb = -30f
    private val smoothing = 0.72f

    private var sampleRate = 44100f
    private val window = FloatArray(fftSize)
    private val re = FloatArray(fftSize)
    private val im = FloatArray(fftSize)
    private val cosTable = FloatArray(fftSize / 2)
    private val sinTable = FloatArray(fftSize / 2)
    private val reversed = IntArray(fftSize)
    private val spectrum = FloatArray(binCount)
    private var hasSpectrum = false

    private val bandMeans = FloatArray(BANDS)
    private val bandLevels = FloatArray(BANDS)
    private val levels = FloatArray(BANDS)

    init {
        for (i in 0 until fftSize) {
            window[i] = 0.5f * (1f - cos((2.0 * PI * i / (fftSize - 1)).toDouble()).toFloat())
            val bits = i.toString(2).padStart(12, '0').reversed().toInt(2)
            reversed[i] = bits
            cosTable[i] = cos((2.0 * PI * i / fftSize).toDouble()).toFloat()
            sinTable[i] = sin((2.0 * PI * i / fftSize).toDouble()).toFloat()
        }
    }

    fun setSampleRate(rate: Int) {
        if (rate > 0) {
            sampleRate = rate.toFloat()
        }
    }

    fun binHz(): Float = sampleRate / fftSize

    fun process(samples: FloatArray, offset: Int, length: Int, sampleRate: Int) {
        setSampleRate(sampleRate)
        val n = min(fftSize, length)
        if (n < 64) {
            return
        }
        for (i in 0 until n) {
            re[i] = samples[offset + i] * window[i]
            im[i] = 0f
        }
        for (i in n until fftSize) {
            re[i] = 0f
            im[i] = 0f
        }
        for (i in 0 until fftSize) {
            if (reversed[i] > i) {
                val rt = re[i]
                re[i] = re[reversed[i]]
                re[reversed[i]] = rt
                val it = im[i]
                im[i] = im[reversed[i]]
                im[reversed[i]] = it
            }
        }
        var size = 2
        while (size <= fftSize) {
            val half = size / 2
            val step = fftSize / size
            for (i in 0 until fftSize step size) {
                for (j in i until i + half) {
                    val k = j + half
                    val t = (j - i) * step
                    val tr = re[k] * cosTable[t] - im[k] * sinTable[t]
                    val ti = re[k] * sinTable[t] + im[k] * cosTable[t]
                    re[k] = re[j] - tr
                    im[k] = im[j] - ti
                    re[j] += tr
                    im[j] += ti
                }
            }
            size *= 2
        }
        val dbRange = maxDb - minDb
        for (i in 0 until binCount) {
            val magnitude = kotlin.math.hypot(re[i].toDouble(), im[i].toDouble()).toFloat()
            var db = 20f * ln(magnitude + 1e-8f) / ln(10f)
            if (db < minDb) {
                db = minDb
            }
            if (db > maxDb) {
                db = maxDb
            }
            val target = (db - minDb) / dbRange
            spectrum[i] = if (hasSpectrum) smoothing * spectrum[i] + (1f - smoothing) * target else target
        }
        hasSpectrum = true
    }

    fun averageRange(fromHz: Float, toHz: Float): Float {
        if (!hasSpectrum) {
            return 0f
        }
        val binHz = binHz()
        val start = max(1, (fromHz / binHz).toInt())
        val end = min(binCount - 1, max(start, (toHz / binHz).toInt()))
        if (end < start) {
            return 0f
        }
        var sum = 0f
        for (i in start..end) {
            sum += spectrum[i]
        }
        return sum / (end - start + 1)
    }

    fun updateBandLevels(): FloatArray {
        for (band in 0 until BANDS) {
            val raw = averageRange(BAND_EDGES[band], BAND_EDGES[band + 1])
            bandMeans[band] += (raw - bandMeans[band]) * MEAN_RATE
            val target = min(1f, max(0f, (raw - bandMeans[band] * 0.8f) * 3.2f))
            val rate = if (target > bandLevels[band]) ATTACK else RELEASE
            bandLevels[band] += (target - bandLevels[band]) * rate
        }
        System.arraycopy(bandLevels, 0, levels, 0, BANDS)
        return levels
    }

    fun idleUpdate() {
        for (band in 0 until BANDS) {
            bandMeans[band] += (0f - bandMeans[band]) * MEAN_RATE
            val target = min(1f, max(0f, (0f - bandMeans[band] * 0.8f) * 3.2f))
            val rate = if (target > bandLevels[band]) ATTACK else RELEASE
            bandLevels[band] += (target - bandLevels[band]) * rate
        }
        System.arraycopy(bandLevels, 0, levels, 0, BANDS)
    }

    fun levelsSnapshot(): FloatArray = levels.copyOf()

    companion object {
        const val BANDS = 4

        val BAND_EDGES = floatArrayOf(30f, 160f, 700f, 3000f, 12000f)
        private const val MEAN_RATE = 0.03f
        private const val ATTACK = 0.6f
        private const val RELEASE = 0.12f
    }
}

object SpectrumBarsMath {

    const val MIN_HZ = 40f
    private const val MAX_HZ = 12000f
    private const val GRAVITY = 0.0035f
    private const val MONSTERCAT = 1.6f
    const val MIN_LEVEL = 0.004f

    class State(private val count: Int) {
        val levels = FloatArray(count)
        private val fall = FloatArray(count)
        private val targets = FloatArray(count)
        var idleFrames = 0

        fun step(averageRange: (Float, Float) -> Float, active: Boolean): Float {
            if (!active && idleFrames > 90) {
                return 0f
            }
            val ratio = MAX_HZ / MIN_HZ
            for (i in 0 until count) {
                val from = MIN_HZ * ratio.pow(i.toFloat() / count)
                val to = MIN_HZ * ratio.pow((i + 1).toFloat() / count)
                val raw = if (active) averageRange(from, to) else 0f
                targets[i] = max(0f, (raw - 0.15f) / 0.85f).pow(1.5f)
            }
            for (i in 0 until count) {
                for (j in 0 until count) {
                    if (j != i) {
                        val spread = targets[i] / MONSTERCAT.pow(kotlin.math.abs(i - j).toFloat())
                        if (spread > targets[j]) {
                            targets[j] = spread
                        }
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
            idleFrames = if (total < 0.01f) idleFrames + 1 else 0
            return total
        }
    }
}
