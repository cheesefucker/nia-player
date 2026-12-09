package cheese.nia.player.audio

import android.os.SystemClock
import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

object Spectrum {
    const val FFT_SIZE = 2048
    const val BINS = FFT_SIZE / 2

    private const val HOP = 1024
    private const val RING = 160
    private const val MIN_DB = -100f
    private const val MAX_DB = -30f
    private const val SMOOTHING = 0.72f
    private const val MAX_EXTRAPOLATION_US = 120_000L
    private const val STALE_US = 250_000L

    private val lock = Any()
    private val consumers = java.util.concurrent.atomic.AtomicInteger(0)

    private var encoding = C.ENCODING_INVALID
    private var channels = 0
    private var sampleRate = 44100
    private var accLen = 0
    private var lastBufferPts = Long.MIN_VALUE
    private var ringHead = 0
    private var ringCount = 0
    private var playheadUs = C.TIME_UNSET
    private var playheadAtNs = 0L

    private val ringPts = LongArray(RING)
    private val window = FloatArray(FFT_SIZE)
    private val acc = FloatArray(FFT_SIZE)
    private val re = FloatArray(FFT_SIZE)
    private val im = FloatArray(FFT_SIZE)
    private val cosTable = FloatArray(FFT_SIZE / 2)
    private val sinTable = FloatArray(FFT_SIZE / 2)
    private val smoothed = FloatArray(BINS)
    private val reversed = IntArray(FFT_SIZE)
    private val ring = Array(RING) { FloatArray(BINS) }

    val binHz: Float
        get() = sampleRate.toFloat() / FFT_SIZE

    init {
        for (i in 0 until FFT_SIZE) {
            val a = 2.0 * PI * i / FFT_SIZE
            window[i] = (0.42 - 0.5 * cos(a) + 0.08 * cos(2.0 * a)).toFloat()
            reversed[i] = Integer.reverse(i) ushr (32 - 11)
        }
        for (i in 0 until FFT_SIZE / 2) {
            val a = -2.0 * PI * i / FFT_SIZE
            cosTable[i] = cos(a).toFloat()
            sinTable[i] = sin(a).toFloat()
        }
    }

    fun configure(pcmEncoding: Int, channelCount: Int, rate: Int) {
        synchronized(lock) {
            encoding = pcmEncoding
            channels = channelCount
            if (rate > 0) {
                sampleRate = rate
            }
            resetLocked()
        }
    }

    fun flush() {
        synchronized(lock) {
            resetLocked()
        }
    }

    fun acquire() {
        consumers.incrementAndGet()
    }

    fun release() {
        if (consumers.decrementAndGet() <= 0) {
            consumers.set(0)
            flush()
        }
    }

    fun onPlayhead(positionUs: Long) {
        playheadUs = positionUs
        playheadAtNs = SystemClock.elapsedRealtimeNanos()
    }

    fun feed(buffer: ByteBuffer, presentationTimeUs: Long) {
        if (consumers.get() == 0 || presentationTimeUs == lastBufferPts) {
            return
        }
        lastBufferPts = presentationTimeUs
        val bytesPerSample = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }
        if (bytesPerSample == 0 || channels <= 0) {
            return
        }
        val data = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val frameBytes = bytesPerSample * channels
        val start = data.position()
        val frames = data.remaining() / frameBytes
        val usPerFrame = 1_000_000.0 / sampleRate
        synchronized(lock) {
            for (frame in 0 until frames) {
                val base = start + frame * frameBytes
                var sum = 0f
                for (channel in 0 until channels) {
                    sum += readSample(data, base + channel * bytesPerSample)
                }
                acc[accLen] = sum / channels
                accLen += 1
                if (accLen == FFT_SIZE) {
                    val pts = presentationTimeUs + ((frame + 1) * usPerFrame).toLong()
                    analyzeLocked(pts)
                    System.arraycopy(acc, HOP, acc, 0, FFT_SIZE - HOP)
                    accLen = FFT_SIZE - HOP
                }
            }
        }
    }

    fun read(out: FloatArray): Boolean {
        val head = playheadUs
        if (head == C.TIME_UNSET) {
            return false
        }
        val elapsedUs = (SystemClock.elapsedRealtimeNanos() - playheadAtNs) / 1000L
        val now = head + min(elapsedUs, MAX_EXTRAPOLATION_US)
        synchronized(lock) {
            var found = -1
            for (i in 0 until ringCount) {
                val slot = (ringHead - 1 - i + RING) % RING
                if (ringPts[slot] <= now) {
                    found = slot
                    break
                }
            }
            if (found < 0 || now - ringPts[found] > STALE_US) {
                return false
            }
            System.arraycopy(ring[found], 0, out, 0, min(out.size, BINS))
            return true
        }
    }

    fun averageRange(data: FloatArray, fromHz: Float, toHz: Float): Float {
        val hz = binHz
        val start = max(1, (fromHz / hz).toInt())
        val end = min(data.size - 1, max(start, kotlin.math.ceil(toHz / hz).toInt()))
        var sum = 0f
        for (i in start..end) {
            sum += data[i]
        }
        return sum / (end - start + 1)
    }

    private fun readSample(data: ByteBuffer, offset: Int): Float {
        return when (encoding) {
            C.ENCODING_PCM_16BIT -> data.getShort(offset) / 32768f
            C.ENCODING_PCM_24BIT -> {
                val low = data.get(offset).toInt() and 0xFF
                val mid = data.get(offset + 1).toInt() and 0xFF
                val high = data.get(offset + 2).toInt()
                ((high shl 16) or (mid shl 8) or low) / 8388608f
            }
            C.ENCODING_PCM_32BIT -> data.getInt(offset) / 2147483648f
            C.ENCODING_PCM_FLOAT -> data.getFloat(offset)
            else -> 0f
        }
    }

    private fun resetLocked() {
        accLen = 0
        ringCount = 0
        ringHead = 0
        lastBufferPts = Long.MIN_VALUE
        smoothed.fill(0f)
    }

    private fun analyzeLocked(pts: Long) {
        for (i in 0 until FFT_SIZE) {
            val j = reversed[i]
            re[j] = acc[i] * window[i]
            im[j] = 0f
        }
        var size = 2
        while (size <= FFT_SIZE) {
            val half = size / 2
            val step = FFT_SIZE / size
            var i = 0
            while (i < FFT_SIZE) {
                for (k in 0 until half) {
                    val a = i + k
                    val b = a + half
                    val c = cosTable[k * step]
                    val s = sinTable[k * step]
                    val tr = re[b] * c - im[b] * s
                    val ti = re[b] * s + im[b] * c
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                }
                i += size
            }
            size *= 2
        }
        val target = ring[ringHead]
        val range = MAX_DB - MIN_DB
        for (k in 0 until BINS) {
            val magnitude = sqrt(re[k] * re[k] + im[k] * im[k]) / FFT_SIZE
            smoothed[k] = SMOOTHING * smoothed[k] + (1f - SMOOTHING) * magnitude
            val db = 20f * log10(smoothed[k] + 1e-12f)
            target[k] = ((db - MIN_DB) / range).coerceIn(0f, 1f)
        }
        ringPts[ringHead] = pts
        ringHead = (ringHead + 1) % RING
        ringCount = min(RING, ringCount + 1)
    }
}
