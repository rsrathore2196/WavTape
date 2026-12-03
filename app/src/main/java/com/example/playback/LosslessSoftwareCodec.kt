package com.example.playback

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.PersistableBundle
import android.view.Surface
import androidx.annotation.Keep
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A synchronous one-packet codec on Media3's playback thread. Media3 keeps
 * its original extractor, timestamps, stream, renderer and sink. */
@Keep
@androidx.annotation.OptIn(UnstableApi::class)
internal class LosslessSoftwareCodec private constructor(private val stream: Stream) : MediaCodecAdapter {
    data class Stream(val mime: String, val config: ByteArray, val bits: Int, val channels: Int,
        val rate: Int, val maxFrames: Int, val maxInput: Int) {
        val encoding: Int get() = when (bits) {
            in 1..16 -> C.ENCODING_PCM_16BIT
            in 17..24 -> C.ENCODING_PCM_24BIT
            else -> C.ENCODING_PCM_32BIT
        }
    }

    private val input = ByteBuffer.allocateDirect(stream.maxInput + 64).apply { limit(stream.maxInput) }
    private val output = ByteBuffer.allocateDirect(stream.maxFrames * stream.channels * BitPerfectPcm.bytesPerSample(stream.encoding))
        .order(ByteOrder.LITTLE_ENDIAN)
    private var handle = nativeOpen(stream.mime == MimeTypes.AUDIO_FLAC, stream.config, stream.channels, stream.rate)
    private val pcm = MediaFormat.createAudioFormat(MimeTypes.AUDIO_RAW, stream.rate, stream.channels).apply {
        setInteger(MediaFormat.KEY_PCM_ENCODING, stream.encoding)
    }
    private var formatPending = true
    private var outputPending = false
    private var ended = false
    private var pts = 0L
    private var size = 0

    init { if (handle == 0L) throw IOException("Cannot configure ${stream.mime} software decoder") }

    override fun dequeueInputBufferIndex(): Int {
        if (ended || outputPending) return MediaCodec.INFO_TRY_AGAIN_LATER
        input.clear()
        return 0
    }

    override fun dequeueOutputBufferIndex(bufferInfo: MediaCodec.BufferInfo): Int {
        if (!outputPending) return MediaCodec.INFO_TRY_AGAIN_LATER
        if (formatPending && !ended) {
            formatPending = false
            return MediaCodec.INFO_OUTPUT_FORMAT_CHANGED
        }
        bufferInfo.set(0, size, pts, if (ended) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
        return 0
    }

    override fun getOutputFormat(): MediaFormat = pcm
    override fun getInputBuffer(index: Int): ByteBuffer = input
    override fun getOutputBuffer(index: Int): ByteBuffer = output

    override fun queueInputBuffer(index: Int, offset: Int, size: Int, presentationTimeUs: Long, flags: Int) {
        check(handle != 0L && index == 0 && offset == 0 && !outputPending && !ended)
        ended = flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
        pts = presentationTimeUs
        this.size = if (ended) 0 else {
            check(size in 1..stream.maxInput)
            nativeDecode(handle, input, size, output).also {
                if (it <= 0) throw IOException("Invalid or incompatible ${stream.mime} audio frame")
            }
        }
        output.clear()
        outputPending = true
    }

    override fun queueSecureInputBuffer(index: Int, offset: Int, info: CryptoInfo, presentationTimeUs: Long, flags: Int) {
        throw UnsupportedOperationException("Encrypted input is unavailable to the software decoder")
    }

    override fun flush() {
        nativeFlush(handle)
        outputPending = false
        ended = false
        formatPending = true
    }

    override fun release() {
        nativeClose(handle)
        handle = 0
    }

    override fun releaseOutputBuffer(index: Int, render: Boolean) { outputPending = false }
    override fun releaseOutputBuffer(index: Int, renderTimeStampNs: Long) = releaseOutputBuffer(index, false)
    override fun setOnFrameRenderedListener(listener: MediaCodecAdapter.OnFrameRenderedListener, handler: Handler) = Unit
    override fun setOutputSurface(surface: Surface) = throw UnsupportedOperationException("Audio-only decoder")
    override fun detachOutputSurface() = Unit
    override fun setParameters(params: Bundle) = Unit
    override fun setVideoScalingMode(scalingMode: Int) = Unit
    override fun needsReconfiguration(): Boolean = false
    override fun getMetrics(): PersistableBundle = PersistableBundle.EMPTY

    private external fun nativeOpen(flac: Boolean, config: ByteArray, channels: Int, rate: Int): Long
    private external fun nativeDecode(handle: Long, input: ByteBuffer, size: Int, output: ByteBuffer): Int
    private external fun nativeFlush(handle: Long)
    private external fun nativeClose(handle: Long)

    companion object {
        const val NAME = "WavTape software lossless"
        private val available by lazy { runCatching { System.loadLibrary("wavtape_lossless") }.isSuccess }

        fun stream(format: Format): Stream? {
            val mime = format.sampleMimeType ?: return null
            if (format.drmInitData != null || format.cryptoType != C.CRYPTO_TYPE_NONE ||
                format.channelCount !in 1..8 || format.sampleRate !in 8_000..768_000) return null
            val data = format.initializationData.firstOrNull() ?: return null
            val config: ByteArray
            val frames: Int
            val bits: Int
            when (mime) {
                MimeTypes.AUDIO_FLAC -> {
                    if (data.size < 42 || data.decodeToString(0, 4) != "fLaC" || data[4].toInt() and 0x7f != 0 ||
                        data[5] != 0.toByte() || data[6] != 0.toByte() || data[7] != 34.toByte()) return null
                    config = data.copyOfRange(8, 42)
                    val metadata = androidx.media3.extractor.FlacStreamMetadata(config, 0)
                    if (metadata.channels != format.channelCount || metadata.sampleRate != format.sampleRate) return null
                    frames = metadata.maxBlockSizeSamples
                    bits = metadata.bitsPerSample
                }
                MimeTypes.AUDIO_ALAC -> {
                    if (data.size != 24 || data[4] != 0.toByte()) return null
                    config = data
                    frames = ByteBuffer.wrap(config).int
                    bits = config[5].toInt() and 255
                    if (bits !in listOf(16, 20, 24, 32) ||
                        config[9].toInt() and 255 != format.channelCount ||
                        ByteBuffer.wrap(config).getInt(20) != format.sampleRate) return null
                }
                else -> return null
            }
            if (frames !in 1..65_535 || bits !in 4..32) return null
            val maxInput = maxOf(format.maxInputSize, frames * format.channelCount * 6 + 4096)
            if (maxInput > 4 * 1024 * 1024) return null
            return Stream(mime, config, bits, format.channelCount, format.sampleRate, maxInput = maxInput, maxFrames = frames)
        }

        fun decoderInfo(format: Format): MediaCodecInfo? {
            val source = stream(format) ?: return null
            if (!available) return null
            return MediaCodecInfo.newInstance(NAME, source.mime, source.mime, null, false, true, false, true, false)
        }

        fun factory(platform: MediaCodecAdapter.Factory): MediaCodecAdapter.Factory = MediaCodecAdapter.Factory { configuration ->
            if (configuration.codecInfo.name == NAME && configuration.crypto == null) {
                LosslessSoftwareCodec(stream(configuration.format) ?: throw IOException("Invalid lossless codec configuration"))
            } else platform.createAdapter(configuration)
        }
    }
}
