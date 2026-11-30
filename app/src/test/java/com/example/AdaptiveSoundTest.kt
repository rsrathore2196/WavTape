package com.example

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.example.data.model.MusicTrack
import com.example.playback.*
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AdaptiveSoundTest {
    @get:Rule val files = TemporaryFolder()
    private val input = AdaptiveInput("public-song", Any(), 1)
    private val rate = 48_000

    @After fun cleanUp() {
        AdaptiveAudioInput.select(null, null)
        AudioEffectsManager.setSmartAdjustment(false, null)
        PsychoacousticAudioProcessor.settings.set(AudioEffectsState())
        PsychoacousticAudioProcessor.spatialEnabled = false
    }

    private fun pcm(hz: Double, loud: Float = .3f, right: Float = 1f, channels: Int = 2, frames: Int = 4096,
        startFrame: Int = 0) =
        ByteBuffer.allocateDirect(frames * channels * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(frames) { frame ->
                val sample = (loud * sin(2.0 * PI * hz * (startFrame + frame) / rate)).toFloat()
                repeat(channels) { putFloat(if (it == 1) sample * right else sample) }
            }
            flip()
        }

    private fun measure(hz: Double, loud: Float = .3f, right: Float = 1f, channels: Int = 2): AdaptiveAnalysis {
        val meter = AdaptivePcmMeter()
        repeat(12) { index ->
            val block = pcm(hz, loud, right, channels, startFrame = index * 4096)
            meter.capture(input, block, rate, channels, C.ENCODING_PCM_FLOAT)
            assertEquals(0, block.position())
            assertEquals(ByteOrder.LITTLE_ENDIAN, block.order())
        }
        return meter.snapshot(input)!!
    }

    @Test fun realPcmDistinguishesBassLowMidAndTrebleAndMeasuresStereoAndPeakRisk() {
        val bass = measure(55.0)
        val lowMid = measure(340.0)
        val treble = measure(9200.0, loud = 1.04f, right = -.5f)
        assertTrue(bass.bass > .75f)
        assertTrue(lowMid.lowMid > bass.lowMid)
        assertTrue(treble.treble > .65f)
        assertEquals(-1f, treble.stereoCorrelation!!, .01f)
        assertEquals(6f, treble.channelBalanceDb!!, .03f)
        assertEquals(-13.5f, bass.rmsDb, .3f)
        assertEquals(-10.5f, bass.peakDb, .1f)
        assertEquals(3f, bass.crestDb, .3f)
        assertTrue(treble.hot)
        assertTrue(treble.clippedFraction > .01f)
        assertNull(measure(55.0, channels = 1).stereoCorrelation)
        assertNull(measure(55.0, channels = 6).channelBalanceDb)
        val silence = measure(0.0)
        assertFalse(silence.usable)
        assertFalse(silence.hot)
    }

    @Test fun burstsCaptureLevelVariationAndNeverReuseAnOldTrackOrSeek() {
        val meter = AdaptivePcmMeter()
        val quiet = pcm(400.0, loud = .1f)
        val loud = pcm(400.0, loud = .4f)
        repeat(12) { meter.capture(input, if (it % 2 == 0) quiet else loud, rate, 2, C.ENCODING_PCM_FLOAT) }
        assertEquals(12f, meter.snapshot(input)!!.dynamicSpanDb, .2f)
        val seek = input.copy(epoch = 2)
        meter.capture(seek, quiet, rate, 2, C.ENCODING_PCM_FLOAT)
        assertNull(meter.snapshot(input))
        assertNull(meter.snapshot(seek))
        repeat(11) { meter.capture(seek, quiet, rate, 2, C.ENCODING_PCM_FLOAT) }
        assertEquals(0f, meter.snapshot(seek)!!.dynamicSpanDb, .1f)
        meter.reset()
        assertNull(meter.snapshot(seek))
    }

    @Test fun integerPcmHandlesEndianAndPositionWithoutMutatingTheBuffer() {
        for ((bits, encoding, order) in listOf(
            Triple(2, C.ENCODING_PCM_16BIT, ByteOrder.LITTLE_ENDIAN),
            Triple(2, C.ENCODING_PCM_16BIT_BIG_ENDIAN, ByteOrder.BIG_ENDIAN),
            Triple(4, C.ENCODING_PCM_32BIT_BIG_ENDIAN, ByteOrder.BIG_ENDIAN)
        )) {
            val block = ByteBuffer.allocateDirect(4096 * bits + 8).order(order)
            block.position(8)
            repeat(4096) {
                val value = sin(2.0 * PI * 55 * it / rate) * .4
                if (bits == 2) block.putShort((value * Short.MAX_VALUE).toInt().toShort())
                else block.putInt((value * Int.MAX_VALUE).toInt())
            }
            block.flip(); block.position(8)
            val meter = AdaptivePcmMeter()
            repeat(12) { meter.capture(input, block, rate, 1, encoding) }
            assertEquals(-8f, meter.snapshot(input)!!.peakDb, .1f)
            assertEquals(8, block.position())
            assertEquals(order, block.order())
        }
    }

    @Test fun profilesAreDistinctAndOnlySustainedMeasurementsChangeSafeTargets() {
        val stableStereo = measure(1200.0, right = -.5f).copy(stereoCorrelation = .45f, channelBalanceDb = 1f)
        val profiles = AdaptivePreference.entries.map { preference ->
            adaptiveDecision(AdaptivePreferences(true, preference), null, stableStereo, null, true).curve
        }
        assertEquals(6, profiles.distinct().size)
        assertTrue(profiles[1].bassBoostPercent > profiles[0].bassBoostPercent)
        assertTrue(profiles.last().virtualizerPercent > 0)
        assertTrue(profiles.all { it.gainsDb.size == 15 && it.gainsDb.all { gain -> gain in -3f..3f } })
        val saved = AdaptivePreferences(true, AdaptivePreference.DEEP_BASS)
        assertTrue(adaptiveDecision(saved.add(AdaptiveFeedback.LESS_BASS), null, stableStereo, null, true)
            .curve.bassBoostPercent < profiles[1].bassBoostPercent)
        val fallback = adaptiveDecision(saved, null, null, null, true).curve
        assertTrue(fallback.gainsDb.all { it == 0f })
        val brightAndHot = measure(9_000.0, 1.04f)
        val loud = adaptiveDecision(saved, profiles[1], brightAndHot, null, true)
        assertEquals(AdaptiveObservation.HIGH_PEAKS, loud.observation)
        assertTrue(loud.curve.gainsDb.all { it <= .3f })
        assertTrue(loud.curve.bassBoostPercent <= 7)
        for (channels in listOf(1, 6)) {
            assertEquals(0, adaptiveDecision(AdaptivePreferences(true, AdaptivePreference.WIDE),
                profiles.last(), stableStereo.copy(channels = channels), null, true).curve.virtualizerPercent)
        }
        assertEquals(0, adaptiveDecision(AdaptivePreferences(true, AdaptivePreference.WIDE),
            profiles.last(), stableStereo, null, false).curve.virtualizerPercent)

        val detector = AdaptiveHysteresis()
        assertFalse(detector.accept(8, 0))
        assertFalse(detector.accept(2, 1_000))
        assertTrue(detector.accept(2, 2_000))
        assertFalse(detector.accept(4, 3_000))
        assertFalse(detector.accept(4, 4_000))
        assertTrue(detector.accept(4, 6_000))
        assertFalse(detector.accept(4, 10_000))
        assertFalse(detector.accept(4 or 16, 11_000))
        assertTrue(detector.accept(4 or 16, 12_000))
    }

    @Test fun persistedPredictionCanBeRestoredAndCheckedAgainstTheActualFormat() {
        val track = MusicTrack("yt_abcdefghijk", "Catalog title", "Artist", "Album", 100_000L, "", "")
        val predicted = adaptiveCacheKey("connection", track, AdaptivePreference.WIDE, null)
        val stereo = SmartEqFeatures(channelCount = 2, sampleRate = rate, codec = "audio/flac")
        val mono = stereo.copy(channelCount = 1)
        assertNotEquals(predicted, adaptiveCacheKey("connection", track, AdaptivePreference.WIDE, stereo))
        assertNotEquals(adaptiveCacheKey("connection", track, AdaptivePreference.WIDE, stereo),
            adaptiveCacheKey("connection", track, AdaptivePreference.WIDE, mono))
        assertNotEquals(predicted, adaptiveCacheKey("replacement-key", track, AdaptivePreference.WIDE, null))
        assertNotEquals(adaptiveLocalKey(predicted, AdaptivePreferences()),
            adaptiveLocalKey(predicted, AdaptivePreferences(lessBass = 2)))
        val strategy = AdaptiveStrategy(SmartEqProfile.bounded(List(15) { 8f }, 29, 45, 2, rate), "A gentle tonal curve.")
        var now = 10L
        val root = files.newFolder()
        AdaptiveStrategyCache(root) { now }.write(predicted, strategy)
        val restored = AdaptiveStrategyCache(root) { now }.read(predicted)!!
        assertEquals(strategy, restored)
        assertEquals(0, adaptiveDecision(AdaptivePreferences(true, AdaptivePreference.WIDE), restored.curve,
            null, mono, false).curve.virtualizerPercent)
        val payload = root.listFiles()!!.single().readText()
        assertFalse(payload.contains(track.id))
        assertFalse(payload.contains(track.title))
        assertNull(AdaptiveStrategy.decode(strategy.json().put("explanation", "file://private")))
        assertNull(AdaptiveStrategy.decode(JSONObject().put("explanation", "Malformed curve")))
        now += 22L * 86_400_000L
        assertNull(AdaptiveStrategyCache(root) { now }.read(predicted))
    }

    @Test fun evenRecognizedRecordingsKeepTheirLocalSourcesOutOfGemini() {
        val public = MusicTrack("yt_abcdefghijk", "Public Song", "Public Artist", "Album", 100_000L, "", "")
        val metadata = SmartEqFeatures(genre = "jazz", channelCount = 2, sampleRate = 48_000)
        assertNotNull(adaptivePublicHints(public, metadata, actualLocal = false))
        assertNull(adaptivePublicHints(public, metadata, actualLocal = true))
        for (address in listOf("file:///private", "content://local/song", "xtreme-cached://saved", "xtreme-offline://saved")) {
            assertNull(adaptivePublicHints(public.copy(audioUrl = address), metadata, actualLocal = false))
        }
        assertNull(adaptivePublicHints(public.copy(id = "my-private-song"), metadata, actualLocal = false))
    }

    @Test fun adaptiveOutputTransitionsToOriginalAndBackWithoutLosingManualPresets() {
        val before = AudioEffectsManager.manualConfiguration()
        val manual = AudioEffectsState(isEnabled = true, bassBoostStrength = 370)
        try {
            AudioEffectsManager.restoreConfiguration(manual)
            AdaptiveAudioInput.select(input.recordingId, input.periodUid)
            val owner = AdaptiveAudioInput.current.value!!
            val settings = SmartEqProfile.bounded(List(15) { if (it == 7) 3f else 0f }, 20, 0, 2, rate)
            val processor = PsychoacousticAudioProcessor().apply {
                configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT)); flush()
            }
            fun render(original: Boolean): FloatArray {
                AudioEffectsManager.setSmartAdjustment(true, settings, owner, original)
                processor.queueInputFor(pcm(630.0, loud = .6f, frames = 16_000), AudioEffectsManager.effectsState.value)
                val result = processor.output.order(ByteOrder.LITTLE_ENDIAN)
                return FloatArray(result.remaining() / 4) { result.float }
            }
            val adapted = render(false)
            val original = render(true)
            for (frame in 8_000 until 16_000) {
                val exact = (.6f * sin(2.0 * PI * 630.0 * frame / rate)).toFloat()
                assertEquals(exact, original[frame * 2], 1e-6f)
            }
            assertTrue(adapted.asSequence().zip(original.asSequence()).drop(16_000).any { abs(it.first - it.second) > .01f })
            val reapplied = render(false)
            assertTrue(reapplied.all { it.isFinite() && abs(it) < 1f })
            AudioEffectsManager.setSmartAdjustment(false, null)
            assertEquals(370, AudioEffectsManager.effectsState.value.bassBoostStrength)
            assertEquals(manual.bands, AudioEffectsManager.effectsState.value.bands)
        } finally {
            AudioEffectsManager.setSmartAdjustment(false, null)
            AudioEffectsManager.restoreConfiguration(before)
        }
    }

    @Test fun syntheticTapUsesBoundedWorkAndReportsHostCost() {
        val meter = AdaptivePcmMeter()
        val block = pcm(738.0)
        repeat(200) { meter.capture(input, block, rate, 2, C.ENCODING_PCM_FLOAT) }
        val mx = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        val thread = Thread.currentThread().threadId()
        val allocatedBefore = mx?.getThreadAllocatedBytes(thread) ?: -1
        val cpuBefore = mx?.currentThreadCpuTime ?: -1
        repeat(1_200) { meter.capture(input, block, rate, 2, C.ENCODING_PCM_FLOAT) }
        val cpuAfter = mx?.currentThreadCpuTime ?: -1
        val allocatedAfter = mx?.getThreadAllocatedBytes(thread) ?: -1
        assertNotNull(meter.snapshot(input))
        println("Adaptive tap host sample: ${1_200 * 4096 / rate}s stereo PCM, renderer CPU ${(cpuAfter - cpuBefore) / 1000} µs, allocated ${allocatedAfter - allocatedBefore} bytes")
    }
}
