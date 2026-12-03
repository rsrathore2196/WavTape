package com.example.playback.dsd

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class DsdNativeDecimatorTest {
    @Test fun prefersAnActiveOrSupportedDirectPcmRateOverAnAdvertisedRate() {
        val advertised = intArrayOf(88_200, 176_400, 352_800)
        assertEquals(176_400, DsdPcmDecimator.selectOutputRate(11_289_600, advertised, 176_400) { true })
        assertEquals(352_800, DsdPcmDecimator.selectOutputRate(11_289_600, advertised, null) { it == 352_800 })
        assertEquals(176_400, DsdPcmDecimator.selectOutputRate(2_822_400, advertised, 352_800) { true })
        assertEquals(88_200, DsdPcmDecimator.selectOutputRate(11_289_600, advertised, null) { false })
    }

    @Test fun seekWithHistoryIsSampleExactForNativeAndKotlinDecimation() {
        assumeTrue(System.getenv("WAVTAPE_DSD_NATIVE_TEST") == "1")
        val frames = 4_099
        for (rate in listOf(2_822_400, 5_644_800, 11_289_600, 22_579_200, 45_158_400)) for (channels in 1..2) {
            val sourceFrameBytes = 2 * channels
            val targetFrameBytes = 4 * channels
            val data = ByteBuffer.allocateDirect(frames * sourceFrameBytes)
            repeat(data.capacity()) { index -> data.put((index * 97 + index / 23).toByte()) }
            data.flip()
            for (native in listOf(false, true)) for (outputRate in listOf(88_200, 176_400, 352_800)) {
                if (outputRate > rate / 16) continue
                DsdPcmDecimator(rate, channels, outputRate, allowNative = native).use { converter ->
                    fun decode(input: ByteBuffer): ByteArray {
                        val out = ByteBuffer.allocateDirect(converter.maxOutputBytes(input.remaining()) + converter.maxDrainBytes)
                        converter.process(input, out)
                        converter.drain(out)
                        out.flip()
                        return ByteArray(out.remaining()).also { out.get(it) }
                    }
                    val played = decode(data.duplicate())
                    assertEquals(native, converter.usingNative)
                    for (start in listOf(0, 3, 3863, frames - 1)) {
                        converter.reset()
                        val prefix = data.duplicate().apply {
                            position((start - DsdPacket.historyFrames(rate)).coerceAtLeast(0) * sourceFrameBytes)
                            limit(start * sourceFrameBytes)
                        }
                        val remove = converter.prime(prefix, start.toLong())
                        val after = decode(data.duplicate().apply { position(start * sourceFrameBytes) })
                        val step = converter.carrierFramesPerPcm
                        val expectedStart = (start + step - 1) / step * targetFrameBytes
                        assertArrayEquals("DSD $rate to $outputRate Hz, $channels channels at $start",
                            played.copyOfRange(expectedStart, played.size), after.copyOfRange(remove * targetFrameBytes, after.size))
                    }
                }
            }
        }
    }

    @Test fun nativeDsd1024AgreesWithReferenceAcrossBuffersResetAndDrain() {
        assumeTrue(System.getenv("WAVTAPE_DSD_NATIVE_TEST") == "1")
        val input = ByteBuffer.allocateDirect(7_001 * 4)
        repeat(7_001) {
            input.put(0x69).put(0x69).put((it * 17).toByte()).put((it * 9).toByte())
        }
        input.flip()
        for (rate in listOf(88_200, 176_400, 352_800)) {
            val native = DsdPcmDecimator(45_158_400, 2, rate)
            val kotlin = DsdPcmDecimator(45_158_400, 2, rate, allowNative = false)
            try {
                fun run(converter: DsdPcmDecimator): ByteBuffer {
                    val output = ByteBuffer.allocateDirect(converter.maxOutputBytes(input.limit()) + converter.maxDrainBytes + 24)
                        .order(ByteOrder.LITTLE_ENDIAN)
                    val segment = input.duplicate()
                    segment.limit(1020)
                    converter.process(segment, output)
                    segment.limit(input.limit())
                    converter.process(segment, output)
                    converter.drain(output)
                    output.flip()
                    return output
                }
                repeat(2) {
                    val actual = run(native)
                    val expected = run(kotlin)
                    assertTrue(native.usingNative)
                    assertEquals(expected.remaining(), actual.remaining())
                    val factor = 45_158_400 / 16 / rate
                    assertEquals((7_001 + factor - 1) / factor * 8, actual.remaining())
                    while (actual.hasRemaining()) {
                        val a = actual.float
                        val e = expected.float
                        assertTrue(abs(a - e) < 1e-6f && a in -1f..1f)
                    }
                    native.reset()
                    kotlin.reset()
                }
            } finally {
                native.close()
                kotlin.close()
            }
        }
    }
}
