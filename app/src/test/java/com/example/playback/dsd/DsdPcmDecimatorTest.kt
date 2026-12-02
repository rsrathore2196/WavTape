package com.example.playback.dsd

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class DsdPcmDecimatorTest {
    @Test fun deterministicChunkBoundariesAndDrainPreserveDurationAtEverySupportedDsdRate() {
        for (rate in intArrayOf(2_822_400, 5_644_800, 11_289_600, 22_579_200)) {
            val filter = DsdPcmDecimator(rate, 2)
            val carrierFrames = DsdFormat.carrierRateHz(rate) / filter.outputRateHz * 160 + 1
            val input = ByteArray(carrierFrames * 4) { (it * 47 + 89).toByte() }
            val first = render(filter, input, carrierFrames)
            val next = render(filter, input, 7)

            assertArrayEquals(first, next)
            assertEquals(161 * 2 * 4, first.size)
            assertEquals(88_200, filter.outputRateHz)
            assertTrue(samples(first).all { it.isFinite() && abs(it) <= 1 })
        }
    }

    @Test fun lowPassRejectsUltrasonicEnergyAndPreservesChannelIdentityWithHeadroom() {
        val rate = 2_822_400
        val filter = DsdPcmDecimator(rate, 2)
        // Encode 1 kHz and 150 kHz in different channels using one-bit sigma-delta fixtures.
        val encoded = sigmaDelta(rate, 8192, frequencies = intArrayOf(1000, 150_000))
        val output = samples(render(filter, encoded, 257))
        val kept = rms(output, 0)
        val rejected = rms(output, 1)
        assertTrue("1 kHz must remain within the expected −6 dB headroom: $kept", kept in 0.18..0.25)
        assertTrue("Ultrasonic energy leaked into PCM: $rejected", rejected < kept * 0.02)
    }

    private fun render(filter: DsdPcmDecimator, input: ByteArray, chunkFrames: Int): ByteArray {
        filter.reset()
        val output = ByteBuffer.allocateDirect(input.size * 2 + filter.maxDrainBytes)
        var offset = 0
        while (offset < input.size) {
            val size = minOf(input.size - offset, chunkFrames * filter.inputFrameBytes)
            val chunk = ByteBuffer.wrap(input, offset, size)
            filter.process(chunk, output)
            assertTrue(!chunk.hasRemaining())
            offset += size
        }
        assertTrue(filter.drain(output) > 0)
        assertEquals(0, filter.drain(output))
        val bytes = ByteArray(output.position())
        output.flip()
        output.get(bytes)
        return bytes
    }

    private fun sigmaDelta(rate: Int, frames: Int, frequencies: IntArray): ByteArray {
        val accum = DoubleArray(frequencies.size)
        return ByteArray(frames * frequencies.size * 2).also { bytes ->
            for (frame in 0 until frames) for (channel in frequencies.indices) for (i in 0..1) {
                var packed = 0
                for (bit in 0..7) {
                    val time = (frame * 16 + i * 8 + bit).toDouble() / rate
                    accum[channel] += 0.6 * sin(2 * PI * frequencies[channel] * time)
                    if (accum[channel] >= 0) {
                        packed = packed or (0x80 ushr bit)
                        accum[channel] -= 1
                    } else {
                        accum[channel] += 1
                    }
                }
                bytes[(frame * frequencies.size + channel) * 2 + i] = packed.toByte()
            }
        }
    }

    private fun rms(values: FloatArray, channel: Int): Double {
        var sum = 0.0
        val frames = values.size / 2
        for (i in 64 until frames - 64) {
            val v = values[i * 2 + channel].toDouble()
            sum += v * v
        }
        return sqrt(sum / (frames - 128))
    }

    private fun samples(input: ByteArray): FloatArray {
        val floats = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(floats.remaining()).also { floats.get(it) }
    }
}
