package com.example.echo

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

internal suspend fun readEchoFeatures(open: MediaExtractor.() -> Unit): EchoFeatures? {
    val extractor = MediaExtractor()
    try {
        extractor.open()
        val audio = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: return null
        extractor.selectTrack(audio)
        val input = extractor.getTrackFormat(audio)
        val mime = input.getString(MediaFormat.KEY_MIME) ?: return null
        val pcm = EchoReferencePcm()
        val until = SystemClock.elapsedRealtime() + 3_500L
        if (mime == "audio/raw") {
            val buffer = ByteBuffer.allocateDirect(256 * 1024)
            while (!pcm.complete && SystemClock.elapsedRealtime() < until) {
                currentCoroutineContext().ensureActive()
                buffer.clear()
                val bytes = extractor.readSampleData(buffer, 0)
                if (bytes <= 0) break
                buffer.position(0).limit(bytes)
                pcm.accept(buffer, input)
                if (!extractor.advance()) break
            }
        } else {
            val codec = MediaCodec.createDecoderByType(mime)
            try {
                codec.configure(input, null, null, 0)
                codec.start()
                decodeEchoPcm(extractor, codec, pcm, until)
            } finally {
                codec.release()
            }
        }
        return pcm.features()
    } finally {
        extractor.release()
    }
}

private suspend fun decodeEchoPcm(extractor: MediaExtractor, codec: MediaCodec, pcm: EchoReferencePcm, until: Long) {
    val info = MediaCodec.BufferInfo()
    var inputEnded = false
    var outputEnded = false
    while (!pcm.complete && !outputEnded && SystemClock.elapsedRealtime() < until) {
        currentCoroutineContext().ensureActive()
        if (!inputEnded) {
            val index = codec.dequeueInputBuffer(4_000)
            if (index >= 0) {
                val input = checkNotNull(codec.getInputBuffer(index))
                input.clear()
                val size = extractor.readSampleData(input, 0)
                if (size < 0) {
                    codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputEnded = true
                } else {
                    codec.queueInputBuffer(index, 0, size, extractor.sampleTime.coerceAtLeast(0), 0)
                    extractor.advance()
                }
            }
        }
        val index = codec.dequeueOutputBuffer(info, 4_000)
        if (index >= 0) {
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val buffer = checkNotNull(codec.getOutputBuffer(index))
                    buffer.limit(info.offset + info.size).position(info.offset)
                    pcm.accept(buffer, codec.outputFormat)
                }
                outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            } finally {
                codec.releaseOutputBuffer(index, false)
            }
        }
    }
}

private class EchoReferencePcm {
    private val frame = ShortArray(ECHO_FRAME)
    private val signal = EchoSignal()
    private val builder = EchoFeatureBuilder()
    private val peaks = IntArray(ECHO_PEAK_BANDS)
    private var position = 0
    private var accumulator = 0
    private var sum = 0.0
    private var samples = 0
    private var previousRate = 0
    val complete: Boolean get() = builder.frames >= ECHO_REFERENCE_FRAMES

    fun accept(pcm: ByteBuffer, format: MediaFormat) {
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        if (rate !in 8_000..384_000 || channels !in 1..8) return
        if (rate != previousRate) {
            accumulator = 0
            sum = 0.0
            samples = 0
            previousRate = rate
        }
        val encoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING))
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
        val width = when (encoding) {
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_16BIT -> 2
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
            else -> return
        }
        pcm.order(ByteOrder.LITTLE_ENDIAN)
        while (pcm.remaining() >= width * channels && !complete) {
            var mono = 0.0
            repeat(channels) {
                mono += when (encoding) {
                    AudioFormat.ENCODING_PCM_8BIT -> ((pcm.get().toInt() and 255) - 128) * 256.0
                    AudioFormat.ENCODING_PCM_16BIT -> pcm.short.toDouble()
                    AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                        pcm.get()
                        (pcm.get().toInt() and 255 or (pcm.get().toInt() shl 8)).toDouble()
                    }
                    AudioFormat.ENCODING_PCM_32BIT -> (pcm.int shr 16).toDouble()
                    else -> pcm.float.takeIf(Float::isFinite)?.coerceIn(-1f, 1f)?.times(32_767.0) ?: 0.0
                }
            }
            sum += mono / channels
            samples++
            accumulator += ECHO_RATE
            while (accumulator >= rate && !complete) {
                accumulator -= rate
                frame[position++] = (sum / samples).roundToInt().toShort()
                if (position == frame.size) {
                    val analysis = signal.analyze(frame, peaks, render = false)
                    builder.append(peaks, analysis.visual.pitch)
                    position = 0
                }
            }
            if (accumulator < ECHO_RATE) {
                sum = 0.0
                samples = 0
            }
        }
    }

    fun features(): EchoFeatures = builder.snapshot()
}
