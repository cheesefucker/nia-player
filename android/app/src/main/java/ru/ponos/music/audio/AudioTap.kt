package ru.ponos.music.audio

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.launch

object AudioTap {

    val meter = BandMeter()

    private val tickerScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default
    )
    private var tickerStarted = false

    fun startMeterTicker() {
        if (!tickerStarted) {
            tickerStarted = true
            tickerScope.launch {
                while (true) {
                    if (ru.ponos.music.player.PlayerController.state.value.isPlaying) {
                        meter.updateBandLevels()
                    } else {
                        meter.idleUpdate()
                    }
                    kotlinx.coroutines.delay(16L)
                }
            }
        }
    }

    class TappingProcessor : AudioProcessor {

        private var inputFormat: AudioFormat? = null
        private var pending: ByteBuffer? = null
        private var ended = false
        private val carry = FloatArray(CARRY_CAP)
        private var carryLen = 0

        override fun configure(format: AudioFormat): AudioFormat {
            inputFormat = format
            ended = false
            pending = null
            carryLen = 0
            return when (format.encoding) {
                C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT -> format
                C.ENCODING_OPUS,
                C.ENCODING_MP3,
                C.ENCODING_AAC_LC,
                C.ENCODING_AAC_HE_V1,
                C.ENCODING_AAC_HE_V2,
                C.ENCODING_AAC_XHE,
                C.ENCODING_AAC_ELD,
                C.ENCODING_AAC_ER_BSAC -> format
                else -> throw UnhandledAudioFormatException(format)
            }
        }

        override fun isActive(): Boolean = true

        override fun queueInput(input: ByteBuffer) {
            val format = inputFormat
            if (format == null) {
                return
            }
            when (format.encoding) {
                C.ENCODING_PCM_16BIT -> feedPcm16(input, format.channelCount)
                C.ENCODING_PCM_FLOAT -> feedPcmFloat(input, format.channelCount)
            }
            pending = input
        }

        override fun queueEndOfStream() {
            ended = true
        }

        override fun getOutput(): ByteBuffer {
            val buffer = pending
            pending = null
            return buffer ?: AudioProcessor.EMPTY_BUFFER
        }

        override fun isEnded(): Boolean = ended

        override fun flush() {
            pending = null
            carryLen = 0
        }

        override fun reset() {
            flush()
            inputFormat = null
            ended = false
        }

        private fun feedPcm16(input: ByteBuffer, channels: Int) {
            val data = ByteArray(input.remaining())
            input.get(data)
            val ch = channels.coerceIn(1, 2)
            val frames = data.size / (ch * 2)
            val mono = FloatArray(frames)
            for (f in 0 until frames) {
                val s0 = (data[f * ch * 2].toInt() shl 8) or (data[f * ch * 2 + 1].toInt() and 0xFF)
                val v0 = s0 / 32768f
                mono[f] = if (ch == 2) {
                    val s1 = (data[f * ch * 2 + 2].toInt() shl 8) or (data[f * ch * 2 + 3].toInt() and 0xFF)
                    (v0 + s1 / 32768f) * 0.5f
                } else {
                    v0
                }
            }
            feedMono(mono)
        }

        private fun feedPcmFloat(input: ByteBuffer, channels: Int) {
            val view = input.asReadOnlyBuffer()
            view.order(ByteOrder.nativeOrder())
            val ch = channels.coerceIn(1, 2)
            val frames = view.remaining() / (ch * 4)
            val mono = FloatArray(frames)
            for (f in 0 until frames) {
                val v0 = view.getFloat(f * ch * 4)
                mono[f] = if (ch == 2) (v0 + view.getFloat(f * ch * 4 + 4)) * 0.5f else v0
            }
            feedMono(mono)
        }

        private fun feedMono(mono: FloatArray) {
            val total = carryLen + mono.size
            val combined = if (carryLen == 0) {
                mono
            } else {
                val arr = FloatArray(total)
                System.arraycopy(carry, 0, arr, 0, carryLen)
                System.arraycopy(mono, 0, arr, carryLen, mono.size)
                arr
            }
            var offset = 0
            while (offset + FFT_FRAME <= total) {
                meter.process(combined, offset, FFT_FRAME, formatSampleRate())
                offset += FFT_FRAME
            }
            val remainder = total - offset
            if (remainder > 0) {
                System.arraycopy(combined, offset, carry, 0, remainder)
                carryLen = remainder
            } else {
                carryLen = 0
            }
        }

        private fun formatSampleRate(): Int = inputFormat?.sampleRate ?: 44100

        private companion object {
            const val CARRY_CAP = 16384
            const val FFT_FRAME = 2048
        }
    }

    class TappingRenderersFactory(appContext: Context, private val tap: TappingProcessor) : RenderersFactory {
        private val appContext: Context = appContext
        private val base = DefaultRenderersFactory(appContext)

        override fun createRenderers(
            clockHandler: Handler,
            videoRendererEventListener: VideoRendererEventListener,
            audioRendererEventListener: AudioRendererEventListener,
            textOutput: TextOutput,
            metadataOutput: MetadataOutput,
        ): Array<Renderer> {
            val renderers = base.createRenderers(
                clockHandler,
                videoRendererEventListener,
                audioRendererEventListener,
                textOutput,
                metadataOutput,
            )
            val replacement = MediaCodecAudioRenderer(
                appContext,
                MediaCodecSelector.DEFAULT,
                Handler(Looper.getMainLooper()),
                audioRendererEventListener,
                AudioCapabilities.DEFAULT_AUDIO_CAPABILITIES,
                tap,
            )
            renderers[0] = replacement
            return renderers
        }
    }
}
