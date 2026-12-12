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
    @Test fun estimatesModeFromAChromagramAndAcceptsCompatibleHalfTime() {
        val cMajor = doubleArrayOf(1.0, .02, .2, .02, .78, .26, .04, .81, .02, .2, .04, .11)
        val aMinor = doubleArrayOf(.75, .02, .16, .03, .69, .28, .03, .20, .01, 1.0, .01, .18)
        assertEquals(com.example.playback.MixKey(0, false), com.example.playback.estimateMixKey(cMajor))
        assertEquals(com.example.playback.MixKey(9, true), com.example.playback.estimateMixKey(aMinor))
        assertNull(com.example.playback.estimateMixKey(DoubleArray(12) { 1.0 }))
        val old = MixFeatures(.16, .75, 60.0, 0, 0, 0, 118_000, minor = false)
        val incoming = MixFeatures(.18, .86, 120.0, 0, 0, 9, 0, minor = true)
        assertTrue((chooseIntelligentMix(old, incoming, 130_000) as MixDecision.Overlap).beatAligned)
    }
}
