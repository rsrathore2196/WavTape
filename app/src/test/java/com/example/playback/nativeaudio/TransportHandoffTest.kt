package com.example.playback.nativeaudio

import androidx.media3.common.C
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class TransportHandoffTest {
    @Test fun ringRecoversOnlyUnplayedFramesAndRejectsOverwrittenData() {
        val history = PcmHandoffHistory(frameBytes = 2, frameCapacity = 4)
        val first = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4, 5, 6))
        val second = ByteBuffer.wrap(byteArrayOf(0, 7, 8, 9, 10, 0))
        history.append(first, 0, 6, 0)
        history.append(second, 1, 4, 3)

        assertNull(history.recover(0, 5))
        val replay = history.recover(2, 5)!!
        val bytes = ByteArray(replay.remaining())
        replay.get(bytes)
        assertArrayEquals(byteArrayOf(5, 6, 7, 8, 9, 10), bytes)
        assertEquals(0, first.position())
        assertEquals(0, second.position())

        history.clear()
        assertNull(history.recover(2, 5))
    }

    @Test fun aSecondRendererCannotOpenAnOwnedDirectPathOrReleaseIt() {
        val first = Any()
        val second = Any()
        try {
            assertTrue(NativeOutputOwnership.acquire(first))
            assertFalse(NativeOutputOwnership.acquire(second))
            NativeOutputOwnership.release(second)
            assertFalse(NativeOutputOwnership.acquire(second))
            NativeOutputOwnership.release(first)
            assertTrue(NativeOutputOwnership.acquire(second))
        } finally {
            NativeOutputOwnership.release(first)
            NativeOutputOwnership.release(second)
        }
    }

    @Test fun dacLimitedAdapterDrainsTheTailAcrossPartialWritesAndMapsTheClock() {
        val output = TestTransport()
        val adapter = DacLimitedTransport(output, C.ENCODING_PCM_16BIT, 44_100, 16)
        val source = ByteBuffer.allocateDirect(4410 * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(4410) { putShort((it % 71).toShort()) }
            flip()
        }
        assertEquals(8820, adapter.write(source))
        assertFalse(source.hasRemaining())
        assertFalse(adapter.drain())
        repeat(200) { if (adapter.drain()) return@repeat }
        assertTrue(adapter.drain())

        assertEquals(4800 * 2, output.written.size())
        assertEquals(4410L, adapter.playedFrames())
        adapter.flush()
        assertEquals(0L, adapter.playedFrames())
    }

    private class TestTransport : NativePcmTransport {
        val written = ByteArrayOutputStream()
        override val encoding = C.ENCODING_PCM_16BIT
        override val sampleRate = 48_000
        override val channelCount = 1
        override val deviceName = "Test transport"
        override val kind = NativePcmKind.AAUDIO
        override fun play() = true
        override fun pause() = Unit
        override fun flush() = written.reset()
        override fun healthy() = true
        override fun playedFrames() = written.size() / 2L
        override fun close() = Unit
        override fun write(buffer: ByteBuffer): Int {
            val size = minOf(128, buffer.remaining())
            repeat(size) { written.write(buffer.get().toInt()) }
            return size
        }
    }
}
