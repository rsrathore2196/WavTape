package com.example

import com.example.playback.MixDecision
import com.example.playback.MixFeatures
import com.example.playback.chooseIntelligentMix
import com.example.playback.measureMixRhythm
import org.junit.Assert.*
import org.junit.Test

class IntelligentAutoMixTest {
    @Test fun recognizesAnActualPeriodicEnvelopeAndItsPhase() {
        val levels = DoubleArray(600) { if (it % 25 == 4) .6 else .02 }
        val features = measureMixRhythm(levels, 0, .6, DoubleArray(12))
        assertEquals(120.0, features.tempo ?: 0.0, .1)
        assertEquals(80L, features.beatPhaseMs)
        assertNull(measureMixRhythm(DoubleArray(600), 0, 0.0, DoubleArray(12)).tempo)
    }

    @Test fun choosesBoundedBeatAlignmentOnlyWhenTempoAndKeyPermit() {
        val old = MixFeatures(.16, .75, 120.0, 0, 0, 0, 118_000)
        val incoming = MixFeatures(.2, .91, 122.0, 80, 0, 7, 0)
        val mix = chooseIntelligentMix(old, incoming, 130_000) as MixDecision.Overlap
        assertTrue(mix.beatAligned)
        assertEquals(80L, mix.seekInMs)
        assertEquals(122f / 120f, mix.outgoingSpeed, .001f)
        assertTrue(mix.lengthMs in 1_400..4_200)
        assertFalse((chooseIntelligentMix(old, incoming.copy(key = 1), 130_000) as MixDecision.Overlap).beatAligned)
        assertEquals(MixDecision.Gapless, chooseIntelligentMix(old, null, 130_000))
    }
}
