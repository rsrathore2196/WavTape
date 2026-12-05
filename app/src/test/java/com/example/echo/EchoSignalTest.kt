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

    @Test fun aQuietTonalSignalRemainsUsable() {
        val result = EchoSignal().analyze(tone(250.0, amplitude = 125))
        assertTrue(result.usable)
        assertEquals(250f, result.visual.pitch, 3f)
    }

    @Test fun quietHarmonicVoiceRemainsUsableWithoutAcceptingQuietBroadbandNoise() {
        val signal = EchoSignal()
        val fundamental = 156.25
        val hum = ShortArray(ECHO_FRAME) { i ->
            (65 * (1..4).sumOf { sin(2 * PI * fundamental * it * i / ECHO_RATE) }).toInt().toShort()
        }
        val result = signal.analyze(hum)
        assertTrue(result.usable)
        assertEquals(fundamental.toFloat(), result.visual.pitch, 3f)
        val source = kotlin.random.Random(123)
        val noise = ShortArray(ECHO_FRAME) { source.nextInt(-133, 134).toShort() }
        assertFalse(signal.analyze(noise).usable)
    }

    @Test fun clippingSettlesWhenTheMicrophoneGoesSilent() {
        val signal = EchoSignal()
        val clipped = signal.analyze(ShortArray(ECHO_FRAME) { if (it % 20 < 10) 32767 else -32768 })
        assertTrue(clipped.clipped)
        assertTrue(clipped.visual.bands.any { it > 0f })
        val silence = signal.analyze(ShortArray(ECHO_FRAME))
        assertFalse(silence.usable)
        assertFalse(silence.clipped)
        assertTrue(silence.visual.bands.all { it == 0f })
    }
}
