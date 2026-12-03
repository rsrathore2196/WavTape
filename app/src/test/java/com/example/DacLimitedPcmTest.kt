package com.example

import androidx.media3.common.C
import com.example.playback.BitPerfectPcm
import com.example.playback.DacLimitedPcm
import com.example.playback.nativeaudio.DacLimitedTransport
import com.example.playback.nativeaudio.NativePcmKind
import com.example.playback.nativeaudio.NativePcmTransport
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DacLimitedPcmTest {
    @Test fun convertedTransportRejectsWriteCountsThatDisagreeWithTheBufferPosition() {
        var valid = false
        val hardware = object : NativePcmTransport {
            override val encoding = C.ENCODING_PCM_16BIT
            override val sampleRate = 48_000
            override val channelCount = 2
            override val deviceName = "Test DAC"
            override val kind = NativePcmKind.AAUDIO
            override fun play() = true
            override fun pause() = Unit
            override fun flush() = Unit
            override fun healthy() = true
            override fun playedFrames() = 0L
            override fun write(buffer: ByteBuffer): Int = 4.also {
                if (valid) buffer.position(buffer.position() + it)
            }
            override fun close() = Unit
        }
        val transport = DacLimitedTransport(hardware, C.ENCODING_PCM_16BIT, 48_000, 16)
        val input = ByteBuffer.allocateDirect(8)
        assertEquals(8, transport.write(input))
        assertFalse(transport.healthy())
        assertEquals(-1, transport.write(ByteBuffer.allocateDirect(4)))
        transport.flush()
        valid = true
        assertEquals(4, transport.write(ByteBuffer.allocateDirect(4)))
        assertTrue(transport.healthy())
    }

    @Test fun recoversOnlyInputOutsideTheLastSubmittedSincWindow() {
        val converter = DacLimitedPcm(C.ENCODING_PCM_16BIT, 2, 96_000, 48_000, C.ENCODING_PCM_16BIT)
        val decoded = ByteBuffer.allocate(4000)
        val output = ByteBuffer.allocate(converter.destinationCapacityFor(decoded.remaining()))
        converter.process(decoded, output)
        assertEquals(1000L, converter.unsubmittedInputFrames(converter.outputFrames))
        assertEquals(551L, converter.unsubmittedInputFrames(converter.outputFrames - 201))
        // Even when no complete transport frames are queued the filter still holds new input.
        assertTrue(converter.unsubmittedInputFrames(0) in 0..1)
        assertEquals(-1L, converter.unsubmittedInputFrames(converter.outputFrames + 1))
    }

    @Test fun explicitFloatScalesReconstructSigned24BitSamples() {
        val samples = listOf(-8_388_608, -6_183_043, -1, 0, 1, 4_217_331, 8_388_607)
        for (scaling in BitPerfectPcm.FloatScaling.entries) {
            val floats = ByteBuffer.allocateDirect(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            samples.forEach { sample ->
                val value = when (scaling) {
                    BitPerfectPcm.FloatScaling.NORMALIZED -> sample / 8_388_608f
                    BitPerfectPcm.FloatScaling.MEDIA3_INTEGER -> ((sample shl 8) / 2_147_483_647.0).toFloat()
                }
                floats.putFloat(value)
            }
            floats.flip()
            val packed = ByteBuffer.allocateDirect(samples.size * 3)
            BitPerfectPcm.convertExact(floats, packed, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_24BIT, 24, scaling)
            packed.flip()
            assertEquals(samples, samples.map { BitPerfectPcm.readNormalized(packed, C.ENCODING_PCM_24BIT) shr 8 })
        }
    }

    @Test fun rejectsNonGridFloatWithoutChangingInputAndOutputPositions() {
        val input = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(0.1f).apply { flip() }
        val output = ByteBuffer.allocateDirect(4)
        for (scaling in BitPerfectPcm.FloatScaling.entries) {
            assertThrows(IllegalArgumentException::class.java) {
                BitPerfectPcm.convertExact(input, output, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_24BIT, 24, scaling)
            }
            assertEquals(0, input.position())
            assertEquals(0, output.position())
        }
    }

    @Test fun integerToFloatWideningPreservesSamplesWithoutAccepting32BitSource() {
        val samples = listOf(-8_388_608, -1, 1, 8_388_607)
        val packed = ByteBuffer.allocateDirect(samples.size * 3)
        samples.forEach { n -> for (i in 0 until 3) packed.put((n shr (8 * i)).toByte()) }
        packed.flip()
        val floats = ByteBuffer.allocateDirect(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        BitPerfectPcm.convertExact(packed, floats, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_FLOAT, 24)
        floats.flip()
        assertEquals(samples, samples.map { BitPerfectPcm.readNormalized(floats, C.ENCODING_PCM_FLOAT) shr 8 })
        assertFalse(BitPerfectPcm.canConvertExactly(C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT, 32))
        assertTrue(BitPerfectPcm.canConvertExactly(C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT, 24))
    }

    @Test fun identityValidationRejectsMisdeclaredLowBitsWithoutConsumingPcm() {
        val samples = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN).putInt(0x12345600).putInt(1).apply { flip() }
        assertThrows(IllegalArgumentException::class.java) {
            BitPerfectPcm.validateExact(samples, C.ENCODING_PCM_32BIT, 24)
        }
        assertEquals(0, samples.position())
        samples.limit(4)
        BitPerfectPcm.validateExact(samples, C.ENCODING_PCM_32BIT, 24)
        assertEquals(0, samples.position())
    }

    @Test fun rationalFramesAndChannelIdentitySurviveArbitraryChunkBoundaries() {
        val samples = makeTone(1_033, 900.0, 44_100, 2)
        val single = render(samples, 1_033, 512)
        val fragmented = render(samples, 17, 11)
        assertArrayEquals(single, fragmented)
        assertEquals(1_125 * 2, single.size)
        for (index in single.indices step 2) assertEquals(0, single[index + 1].toInt())
        assertTrue(single.indices.filter { it % 2 == 0 }.any { single[it].toInt() > 10_000 })
    }

    @Test fun lowPassSuppressesAboveNyquistAndResetClearsHistory() {
        val converter = DacLimitedPcm(C.ENCODING_PCM_32BIT, 1, 192_000, 48_000, C.ENCODING_PCM_16BIT)
        fun energy(frequency: Double): Double {
            converter.reset()
            val input = makeTone(3_072, frequency, 192_000, 1)
            val output = ByteBuffer.allocateDirect(converter.destinationCapacityFor(input.remaining())).order(ByteOrder.LITTLE_ENDIAN)
            converter.process(input, output)
            assertTrue(converter.drain(output))
            assertEquals(768L, converter.outputFrames)
            return sqrt((128 until 640).sumOf { index ->
                val sample = output.getShort(index * 2).toDouble()
                sample * sample
            } / 512.0)
        }
        assertTrue(energy(4_000.0) > 9_000.0)
        assertTrue(energy(60_000.0) < 15.0)
        assertEquals(0.0, energy(0.0), 0.0)
    }

    private fun makeTone(frames: Int, frequency: Double, rate: Int, channels: Int): ByteBuffer {
        return ByteBuffer.allocateDirect(frames * channels * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            for (frame in 0 until frames) {
                putInt((sin(2 * PI * frame * frequency / rate) * 1_180_000_000).toInt())
                repeat(channels - 1) { putInt(0) }
            }
            flip()
        }
    }

    private fun render(input: ByteBuffer, inputFrames: Int, outputFrames: Int): ShortArray {
        val converter = DacLimitedPcm(C.ENCODING_PCM_32BIT, 2, 44_100, 48_000, C.ENCODING_PCM_16BIT)
        val source = input.duplicate()
        val output = ByteBuffer.allocateDirect(outputFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
        val samples = mutableListOf<Short>()
        fun collectOutput() {
            output.flip()
            while (output.hasRemaining()) samples.add(output.short)
            output.clear()
        }
        while (source.hasRemaining()) {
            val savedLimit = source.limit()
            source.limit(minOf(savedLimit, source.position() + inputFrames * 8))
            while (source.hasRemaining()) {
                converter.process(source, output)
                collectOutput()
            }
            source.limit(savedLimit)
        }
        do {
            val complete = converter.drain(output)
            collectOutput()
        } while (!complete)
        return samples.toShortArray()
    }
}
