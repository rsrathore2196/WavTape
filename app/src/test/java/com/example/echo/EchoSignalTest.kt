package com.example.echo

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class EchoSignalTest {
    private fun tone(frequency: Double, amplitude: Int = 10_000) =
        ShortArray(1024) { (amplitude * sin(2 * PI * frequency * it / ECHO_RATE)).toInt().toShort() }

    @Test fun realSignalMovesBandsAndPitchWhileSilenceAndDcSettle() {
        val signal = EchoSignal()
        val low = signal.analyze(tone(180.0)).visual
        val high = signal.analyze(tone(1_050.0)).visual
        assertEquals(180f, low.pitch, 3f)
        assertEquals(1_050f, high.pitch, 12f)
        assertTrue(high.bands.indices.maxBy { high.bands[it] } > low.bands.indices.maxBy { low.bands[it] } + 8)
        assertTrue(low.wave.any { abs(it) > .1 })
        assertTrue(signal.analyze(tone(180.0, 18_000)).visual.level > low.level)
        assertFalse(signal.analyze(ShortArray(1024) { 500 }).usable)
        val silence = signal.analyze(ShortArray(1024)).visual
        assertEquals(0f, silence.level, 0f)
        assertTrue(silence.bands.all { it == 0f } && silence.wave.all { it == 0f })
    }

    @Test fun clippingAndSteadyPulseAreDetectedWithoutAFabricatedSilenceTempo() {
        val signal = EchoSignal()
        assertTrue(signal.analyze(ShortArray(1024) { if (it % 20 < 10) 32767 else -32768 }).clipped)
        val rhythm = EchoRhythm()
        repeat(80) { step ->
            val tone = EchoVisual(.68f, FloatArray(ECHO_BANDS), if (step < 32) 200f else 300f, FloatArray(ECHO_WAVE_POINTS))
            rhythm.observe(if (step % 8 == 0) tone else tone.copy(level = .03f))
        }
        assertEquals(117, rhythm.pulseBpm())
        assertEquals(1, rhythm.melodyChanges)
        assertNull(EchoRhythm().pulseBpm())
    }

    @Test fun waveHasAStandardMonoPcmHeaderAndHeadroom() {
        val output = ByteBuffer.wrap(echoWave(tone(440.0, 32_000), 1024)).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x46464952, output.int)
        assertEquals(36 + 2048, output.int)
        assertEquals(0x45564157, output.int)
        assertEquals(0x20746d66, output.int)
        assertEquals(16, output.int)
        assertEquals(1, output.short.toInt())
        assertEquals(1, output.short.toInt())
        assertEquals(ECHO_RATE, output.int)
        assertEquals(2 * ECHO_RATE, output.int)
        assertEquals(2, output.short.toInt())
        assertEquals(16, output.short.toInt())
        assertEquals(0x61746164, output.int)
        assertEquals(2048, output.int)
        assertTrue((0 until 1024).map { abs(output.short.toInt()) }.max() in 27_950..28_002)
        assertFalse(output.hasRemaining())
    }
}
