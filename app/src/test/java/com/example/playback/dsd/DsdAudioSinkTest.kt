package com.example.playback.dsd

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.example.playback.AudioSignalPath
import com.example.playback.DsdOutputMode
import com.example.playback.DsdPlaybackPath
import com.example.playback.PcmVerification
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class DsdAudioSinkTest {
    @After fun reset() = AudioSignalPath.reset()

    @Test fun modeOffConvertsDsdAndRetainsTheFilterTailBeforeSwitchingToPcm() {
        val writes = mutableListOf<Pair<Long, Int>>()
        val formats = mutableListOf<Format>()
        val downstream = Proxy.newProxyInstance(
            AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)
        ) { _, method, args ->
            when (method.name) {
                "configure" -> {
                    formats += args[0] as Format
                    null
                }
                "handleBuffer" -> {
                    val buffer = args[0] as ByteBuffer
                    writes += (args[1] as Long) to buffer.remaining()
                    buffer.position(buffer.limit())
                    true
                }
                "isEnded" -> true
                else -> null
            }
        } as AudioSink
        val sink = DsdAudioSink(RuntimeEnvironment.getApplication(), downstream, { false },
            { DsdOutputMode.AUTOMATIC }, { false })
        val source = Format.Builder().setSampleMimeType(DsdFormat.MIME).setCodecs("DSF")
            .setSampleRate(2_822_400).setChannelCount(2).setInitializationData(listOf(DsdPacket.descriptor)).build()
        assertTrue(sink.supportsFormat(source))
        sink.configure(source, 0, null)
        sink.play()
        val dsd = ByteBuffer.allocate(DsdPacket.headerBytes + 512).apply {
            putLong(0).putInt(0).putInt(2_048)
            put(ByteArray(512) { 0x69 })
            flip()
        }
        assertTrue(sink.handleBuffer(dsd, 400_000, 1))
        assertTrue(!dsd.hasRemaining())
        assertEquals(DsdPlaybackPath.CONVERTED, AudioSignalPath.state.value.dsdPath)
        assertEquals(PcmVerification.DSD_CONVERTED, AudioSignalPath.state.value.pcmVerification)
        val pcm = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setSampleRate(48_000)
            .setPcmEncoding(C.ENCODING_PCM_16BIT).setChannelCount(2).build()
        sink.configure(pcm, 0, null)
        assertTrue(sink.handleBuffer(ByteBuffer.allocate(4), 500_000, 1))
        assertEquals(listOf(88_200, 48_000), formats.map { it.sampleRate })
        assertEquals(400_000L, writes.first().first)
        assertEquals(64 * 8, writes.dropLast(1).sumOf { it.second })
        assertEquals(500_000L to 4, writes.last())
        assertEquals(null, AudioSignalPath.state.value.dsdPath)
    }
}
