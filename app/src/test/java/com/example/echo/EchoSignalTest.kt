package com.example.echo

import org.junit.Assert.*
import org.junit.Test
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

    @Test fun clippingSettlesWhenTheMicrophoneGoesSilent() {
        val signal = EchoSignal()
        val peaks = IntArray(ECHO_PEAK_BANDS)
        assertTrue(signal.analyze(ShortArray(ECHO_FRAME) { if (it % 20 < 10) 32767 else -32768 }, peaks).clipped)
        assertTrue(peaks.any { it != 0 })
        assertFalse(signal.analyze(ShortArray(ECHO_FRAME), peaks).usable)
        assertTrue(peaks.all { it == 0 })
    }
}
