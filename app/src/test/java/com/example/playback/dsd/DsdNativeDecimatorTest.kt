package com.example.playback.dsd

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class DsdNativeDecimatorTest {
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
