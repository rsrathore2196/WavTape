package com.example.playback

import android.app.Application
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@UnstableApi
class WavTapeLosslessRendererTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val fixtures get() = System.getenv("WAVTAPE_LOSSLESS_FIXTURES")
    private data class Pcm(val encoding: Int, val timeUs: Long, val data: ByteArray)

    @Test fun actualRendererDecodesFlacAndAlacWithoutPlatformCodecAcrossPeriodsAndSeek() = runBlocking {
        assumeTrue(fixtures != null)
        val root = File(checkNotNull(fixtures))
        val output = CopyOnWriteArrayList<Pcm>()
        val factory = MediaCodecAdapter.Factory { error("No platform decoder should be queried") }
        for ((bits, encoding) in listOf(16 to C.ENCODING_PCM_16BIT, 24 to C.ENCODING_PCM_24BIT, 32 to C.ENCODING_PCM_32BIT)) {
            output.clear()
            val player = player(output, MediaCodecSelector { _, _, _ -> emptyList() }, factory)
            try {
                val first = item(File(root, "$bits.flac"))
                val second = item(File(root, "$bits.m4a"))
                player.setMediaItems(listOf(first, second))
                player.prepare()
                player.play()
                await(player) { player.playbackState == Player.STATE_ENDED }
                assertEquals(1, player.currentMediaItemIndex)
                val flac = File(root, "flac-$bits.pcm").readBytes()
                val alac = File(root, "alac-$bits.pcm").readBytes()
                assertTrue(output.all { it.encoding == encoding })
                assertArrayEquals(flac + alac, pcmBytes(output))
                assertTrue(output.zipWithNext().all { (left, right) -> right.timeUs >= left.timeUs })
                output.clear()
                player.seekTo(1, 0)
                player.play()
                await(player) { player.playbackState == Player.STATE_ENDED && output.isNotEmpty() }
                assertArrayEquals(alac, pcmBytes(output))
            } finally { player.release() }
        }
    }

    @Test fun rendererSwitchesFromMeasured16BitPlatformOutputToNative32BitWithoutReplayingPackets() = runBlocking {
        assumeTrue(fixtures != null)
        val root = File(checkNotNull(fixtures))
        val output = CopyOnWriteArrayList<Pcm>()
        val platformStarts = CopyOnWriteArrayList<String>()
        val capabilities = MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder()
            .setMediaFormat(MediaFormat.createAudioFormat(MimeTypes.AUDIO_FLAC, 48_000, 2)).setIsEncoder(false).build()
        val reduced = MediaCodecInfo.newInstance("wavtape_test_flac", MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_FLAC,
            capabilities, false, true, false, true, false)
        val player = player(output, MediaCodecSelector { mime, _, _ ->
            if (mime == MimeTypes.AUDIO_FLAC) listOf(reduced) else emptyList()
        }, MediaCodecAdapter.Factory { config ->
            platformStarts.add(config.codecInfo.name)
            val software = checkNotNull(LosslessSoftwareCodec.decoderInfo(config.format))
            val adapter = LosslessSoftwareCodec.factory { error("Expected the native decoder") }.createAdapter(
                MediaCodecAdapter.Configuration.createForAudioDecoding(software, config.mediaFormat, config.format, null, null))
            reducedPrecision(adapter)
        })
        try {
            player.setMediaItem(item(File(root, "32.flac")))
            player.prepare()
            player.play()
            await(player) { player.playbackState == Player.STATE_ENDED }
            assertEquals(listOf(reduced.name), platformStarts)
            val afterSwitch = output.filter { it.encoding == C.ENCODING_PCM_32BIT }
            assertTrue("The renderer should switch to the native integer decoder", afterSwitch.isNotEmpty())
            val reference = File(root, "flac-32.pcm").readBytes()
            val exactTail = pcmBytes(afterSwitch)
            assertEquals(reference.size / 2,
                pcmBytes(output.filter { it.encoding == C.ENCODING_PCM_16BIT }).size + exactTail.size / 2)
            assertArrayEquals(reference.copyOfRange(reference.size - exactTail.size, reference.size), exactTail)
            assertTrue(output.zipWithNext().all { (left, right) -> right.timeUs > left.timeUs })
        } finally { player.release() }
    }

    private suspend fun await(player: ExoPlayer, done: () -> Boolean) {
        val startedAt = System.nanoTime()
        val clockAtStart = android.os.SystemClock.elapsedRealtime()
        withTimeout(8_000L) {
            while (!done()) {
                val target = clockAtStart + (System.nanoTime() - startedAt) / 1_000_000L
                val advance = target - android.os.SystemClock.elapsedRealtime()
                if (advance > 0) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(advance))
                else shadowOf(Looper.getMainLooper()).idle()
                player.playerError?.let { throw AssertionError("Production renderer failed", it) }
                delay(5L)
            }
        }
    }

    private fun item(file: File) = MediaItem.fromUri(Uri.fromFile(file))
    private fun pcmBytes(output: List<Pcm>) = java.io.ByteArrayOutputStream().apply {
        output.forEach { write(it.data) }
    }.toByteArray()

    private fun player(output: MutableList<Pcm>, selector: MediaCodecSelector, platform: MediaCodecAdapter.Factory): ExoPlayer {
        val renderer = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink {
                val sink = DefaultAudioSink.Builder(context).build()
                return object : AudioSink by sink {
                    private var encoding = C.ENCODING_INVALID
                    private var frameBytes = 1
                    private var rate = 1
                    private var position = AudioSink.CURRENT_POSITION_NOT_SET
                    override fun supportsFormat(format: Format) = format.sampleMimeType == MimeTypes.AUDIO_RAW
                    override fun getFormatSupport(format: Format) = if (supportsFormat(format))
                        AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED
                    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
                        encoding = inputFormat.pcmEncoding
                        frameBytes = BitPerfectPcm.bytesPerSample(encoding) * inputFormat.channelCount
                        rate = inputFormat.sampleRate
                    }
                    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
                        val bytes = buffer.remaining()
                        if (bytes > 0) output.add(Pcm(encoding, presentationTimeUs, ByteArray(bytes).also(buffer::get)))
                        position = presentationTimeUs + (bytes.toLong() / frameBytes) * 1_000_000L / rate
                        return true
                    }
                    override fun getCurrentPositionUs(sourceEnded: Boolean) = position
                    override fun getAudioTrackBufferSizeUs() = C.TIME_UNSET
                    override fun handleDiscontinuity() = Unit
                    override fun hasPendingData() = false
                    override fun isEnded() = true
                    override fun flush() { position = AudioSink.CURRENT_POSITION_NOT_SET }
                }
            }

            override fun buildAudioRenderers(context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean, audioSink: AudioSink, eventHandler: Handler, eventListener: AudioRendererEventListener,
                out: ArrayList<Renderer>) {
                out.add(WavTapeLosslessRenderer(context, platform, selector, true, eventHandler, eventListener,
                    audioSink, reportSignalPath = true, bitPerfect = { true }))
            }
        }
        return ExoPlayer.Builder(context, renderer).setUsePlatformDiagnostics(false).build()
    }

    private fun reducedPrecision(adapter: MediaCodecAdapter): MediaCodecAdapter = object : MediaCodecAdapter by adapter {
        private var output = ByteBuffer.allocateDirect(0)
        override fun getOutputFormat(): MediaFormat = adapter.outputFormat.apply {
            setInteger(MediaFormat.KEY_PCM_ENCODING, C.ENCODING_PCM_16BIT)
        }
        override fun dequeueOutputBufferIndex(bufferInfo: MediaCodec.BufferInfo): Int {
            val index = adapter.dequeueOutputBufferIndex(bufferInfo)
            if (index >= 0 && bufferInfo.size > 0) {
                val original = checkNotNull(adapter.getOutputBuffer(index)).duplicate().order(ByteOrder.LITTLE_ENDIAN)
                original.limit(bufferInfo.size)
                output = ByteBuffer.allocateDirect(bufferInfo.size / 2).order(ByteOrder.LITTLE_ENDIAN)
                while (original.hasRemaining()) output.putShort((original.int shr 16).toShort())
                output.flip()
                bufferInfo.size = output.remaining()
            }
            return index
        }
        override fun getOutputBuffer(index: Int): ByteBuffer = output
    }
}
