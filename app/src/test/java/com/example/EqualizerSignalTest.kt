package com.example

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.example.playback.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class EqualizerSignalTest {
    private fun base() = AudioEffectsState(isEnabled = true,
        bands = listOf(60, 230, 910, 3600, 14000).mapIndexed { i, f -> BandState(i.toShort(), f, 0) })
    private fun preset(name: String) = AudioEffectsManager.presetState(AudioEffectsState(isEnabled = true), name)
    @After fun reset() {
        AdaptiveAudioInput.select(null, null)
        PsychoacousticAudioProcessor.settings.set(AudioEffectsState())
        PsychoacousticAudioProcessor.spatialEnabled = false
    }
    private fun processor(rate: Int = 48000, channels: Int = 2, encoding: Int = C.ENCODING_PCM_FLOAT) =
        PsychoacousticAudioProcessor().apply { configure(AudioProcessor.AudioFormat(rate, channels, encoding)); flush() }
    private fun tone(frequency: Double, rate: Int = 48000, frames: Int = rate / 2, channels: Int = 2,
        amplitude: Double = .05, onlyFirstChannel: Boolean = false): ByteBuffer =
        ByteBuffer.allocateDirect(frames * channels * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(frames) { frame -> repeat(channels) { channel ->
                putFloat(if (onlyFirstChannel && channel > 0) 0f else (amplitude * sin(2 * PI * frequency * frame / rate)).toFloat())
            } }; flip()
        }
    private fun bytes(buffer: ByteBuffer) = ByteArray(buffer.remaining()).also(buffer::get)

    private fun clarityInput(start: Int, frames: Int, channels: Int, stressPeaks: Boolean = false) =
        ByteBuffer.allocateDirect(frames * channels * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            for (frame in start until start + frames) {
                val divisor = if (stressPeaks && frame in 256 until 512) 128f else 512f
                repeat(channels) { ch -> putFloat((((frame * 73 + ch * 29) and 255) - 128) / divisor) }
            }
            flip()
        }

    @Test fun clarityMatchesTheReferenceResponseAcrossRatesAndChannelLayouts() {
        val checkpoints = intArrayOf(0, 15, 47, 95, 255, 300, 600, 4095)
        val mono = floatArrayOf(-.000760344497f, -.110274181f, -.0633094758f, -.242248103f,
            .133801475f, .048187498f, -.166331798f, .12683408f)
        val stereo = floatArrayOf(-.000111399197f, -.0000816810716f, -.0230006929f, .000964671606f,
            -.0139773488f, .040979363f, -.427179724f, -.317067683f, .234287441f, .244761929f,
            .184416518f, .444211632f, -.234590456f, -.199813902f, .178368375f, .190034285f)
        val highRate = floatArrayOf(-.00000808035111f, -.00000590984291f, -.00121051655f, -.000319345359f,
            -.00434782216f, .000516345608f, -.0649163127f, -.0432456248f, .179201141f, .210428178f,
            -.012340745f, .373209447f, -.24551554f, -.171040729f, .14805837f, .171921358f)
        for ((rate, channels, reference) in listOf(Triple(16000, 1, mono), Triple(48000, 2, stereo),
            Triple(192000, 2, highRate))) {
            val eq = processor(rate, channels)
            eq.queueInputFor(clarityInput(0, 4096, channels, stressPeaks = true), base().copy(crystalClarityEnabled = true))
            val output = eq.output.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            checkpoints.forEachIndexed { index, frame ->
                repeat(channels) { ch ->
                    assertEquals("$rate Hz, frame $frame, channel $ch", reference[index * channels + ch],
                        output.get(frame * channels + ch), 2e-6f)
                }
            }
        }
    }

    @Test fun claritySwitchRampsWithoutFlushingThenReturnsToExactBypass() {
        val eq = processor(rate = 16000, channels = 1)
        val off = base()
        val on = off.copy(crystalClarityEnabled = true)
        val checkpoints = intArrayOf(0, 15, 31, 199, 399, 599, 798)
        val engaging = floatArrayOf(-.000602107204f, -.0571973957f, .167651772f, .12242087f,
            .128118202f, .145617872f, .0389242917f)
        val releasing = floatArrayOf(-.240810797f, -.194856763f, .188913599f, .122871861f,
            .128103465f, .150602639f, .0305290222f)
        val dry = clarityInput(0, 1024, 1)
        eq.queueInputFor(dry.duplicate(), off)
        assertArrayEquals(bytes(dry), bytes(eq.output))
        eq.queueInputFor(clarityInput(1024, 1024, 1), on)
        val enabled = eq.output.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        checkpoints.forEachIndexed { index, frame -> assertEquals(engaging[index], enabled.get(frame), 2e-6f) }

        assertTrue(eq.isProcessingFor(off))
        eq.queueInputFor(clarityInput(2048, 1024, 1), off)
        val disabled = eq.output.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        checkpoints.forEachIndexed { index, frame -> assertEquals(releasing[index], disabled.get(frame), 2e-6f) }
        assertEquals(1024, disabled.remaining())
        val tail = clarityInput(2872, 200, 1).asFloatBuffer()
        repeat(200) { assertEquals(tail.get(it), disabled.get(824 + it), 0f) }
        assertFalse(eq.isProcessingFor(off))
    }

    @Test fun clarityFullyBypassesAfterItsLimiterEngages() {
        val off = base()
        val on = off.copy(crystalClarityEnabled = true)
        for (rate in listOf(48_000, 192_000)) for (channels in 1..2) {
            val eq = processor(rate, channels)
            eq.queueInputFor(tone(15_300.0, rate, rate / 20, channels, amplitude = .99), on)
            eq.output
            assertTrue(eq.isProcessingFor(off))
            repeat(6) {
                eq.queueInputFor(tone(330.0, rate, rate / 2, channels), off)
                eq.output
            }
            assertFalse("Limiter release must finish at $rate Hz with $channels channels", eq.isProcessingFor(off))
            val dry = tone(330.0, rate, 128, channels)
            eq.queueInputFor(dry.duplicate(), off)
            assertArrayEquals(bytes(dry), bytes(eq.output))
        }
    }

    @Test fun surroundBypassesClarityWithoutDisablingOtherEqualizerBands() {
        val channels = 6
        val input = clarityInput(0, 128, channels)
        val flat = base()
        val clarity = flat.copy(crystalClarityEnabled = true)
        val eq = processor(channels = channels)
        assertFalse(eq.isProcessingFor(clarity))
        eq.queueInputFor(input.duplicate(), clarity)
        assertArrayEquals(bytes(input.duplicate()), bytes(eq.output))

        val equalized = preset("Bass Booster")
        fun render(state: AudioEffectsState) = processor(channels = channels).run {
            queueInputFor(input.duplicate(), state)
            bytes(output)
        }
        assertFalse(bytes(input.duplicate()).contentEquals(render(equalized)))
        assertArrayEquals(render(equalized), render(equalized.copy(crystalClarityEnabled = true)))
    }

    @Test fun offAndNeutralFlatAreByteExactForEverySupportedPcmEncodingAndChannelLayout() {
        val formats = listOf(C.ENCODING_PCM_8BIT to 1, C.ENCODING_PCM_16BIT to 2,
            C.ENCODING_PCM_24BIT to 3, C.ENCODING_PCM_32BIT to 4, C.ENCODING_PCM_FLOAT to 4,
            C.ENCODING_PCM_16BIT_BIG_ENDIAN to 2, C.ENCODING_PCM_24BIT_BIG_ENDIAN to 3, C.ENCODING_PCM_32BIT_BIG_ENDIAN to 4)
        for ((encoding, size) in formats) for (channels in listOf(1, 2, 6, 8)) {
            val original = ByteArray(64 * channels * size) { ((it * 73 + 19) and 255).toByte() }
            for (state in listOf(preset("Deep Sub").copy(isEnabled = false,
                bassBoostStrength = 1000, virtualizerStrength = 1000, loudnessGainMb = 800), base())) {
                PsychoacousticAudioProcessor.settings.set(state)
                val eq = processor(channels = channels, encoding = encoding)
                assertFalse(eq.isProcessing)
                eq.queueInput(ByteBuffer.allocateDirect(original.size).put(original).apply { flip() })
                assertArrayEquals("encoding=$encoding channels=$channels", original, bytes(eq.output))
            }
        }
    }

    @Test fun crystalClarityHasItsOwnPcmEffectAlongsideManualAndAdaptiveEq() {
        val dry = AudioEffectsState()
        val crystal = dry.copy(crystalClarityEnabled = true)
        val rock = preset("Rock")
        val input = clarityInput(0, 4096, 2)
        fun render(state: AudioEffectsState) = processor().run {
            queueInputFor(input.duplicate(), state)
            bytes(output)
        }
        val alone = render(crystal)
        assertFalse(bytes(input.duplicate()).contentEquals(alone))
        assertArrayEquals(alone, render(crystal.copy(isEnabled = true)))
        assertFalse(render(rock).contentEquals(render(rock.copy(crystalClarityEnabled = true))))

        AdaptiveAudioInput.select("crystal-test", "crystal-period")
        val owner = requireNotNull(AdaptiveAudioInput.current.value)
        val flat = SmartEqProfile.bounded(List(15) { 0f }, 0, 0, 2, 48000)
        val adaptive = flat.applyTo(crystal).copy(adaptiveRender = AdaptiveRender(owner, crystal))
        assertArrayEquals("An Adaptive Sound ramp must keep the independent Crystal signal", alone, render(adaptive))
        val boosted = SmartEqProfile.bounded(List(15) { if (it == 8) 3f else 0f }, 35, 20, 2, 48000)
        val boostedCrystal = boosted.applyTo(crystal).copy(adaptiveRender = AdaptiveRender(owner, crystal))
        val boostedDry = boosted.applyTo(dry).copy(adaptiveRender = AdaptiveRender(owner, dry))
        assertFalse(render(boostedCrystal).contentEquals(alone))
        assertFalse(render(boostedCrystal).contentEquals(render(boostedDry)))
    }

    @Test fun sinkStyleBypassClearsOldFilterHistoryBeforeTheSamePresetIsReenabled() {
        val state = preset("Bass Booster")
        PsychoacousticAudioProcessor.settings.set(state)
        val eq = processor()
        eq.queueInput(tone(60.0)); eq.output
        PsychoacousticAudioProcessor.settings.set(state.copy(isEnabled = false))
        assertFalse(eq.isProcessing) // The sink skips queueInput in this state.
        PsychoacousticAudioProcessor.settings.set(state)
        eq.queueInput(ByteBuffer.allocateDirect(4096 * 8))
        val output = eq.output.order(ByteOrder.LITTLE_ENDIAN)
        while (output.hasRemaining()) assertEquals("No stale note or DC tail", 0f, output.float, 0f)
    }

    @Test fun enablingABoostDoesNotIntroduceAnAbruptPreampVolumeStep() {
        val steady = AudioEffectsState(isEnabled = true).let { state ->
            state.copy(bands = state.bands.map { it.copy(levelMb = if (it.centerFreqHz == 160) -15 else 0) })
        }
        fun firstSample(next: AudioEffectsState): Float {
            PsychoacousticAudioProcessor.settings.set(steady)
            val eq = processor()
            eq.queueInput(tone(1000.0, amplitude = .4)); eq.output
            PsychoacousticAudioProcessor.settings.set(next)
            eq.queueInput(ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN).apply {
                putFloat(.4f); putFloat(.4f); flip()
            })
            val output = eq.output.order(ByteOrder.LITTLE_ENDIAN)
            val left = output.float
            assertEquals(left, output.float, 0f)
            return left
        }
        assertEquals("A preset change on an active EQ should ramp the gain", firstSample(steady),
            firstSample(preset(EqualizerPresets.DEEP_BASS_CLEAN.name)), .03f)
    }

    private fun gainDb(state: AudioEffectsState, frequency: Double): Double {
        PsychoacousticAudioProcessor.settings.set(state)
        val eq = processor()
        eq.queueInput(tone(frequency))
        val output = eq.output.order(ByteOrder.LITTLE_ENDIAN)
        var energy = 0.0; var count = 0
        repeat(24000) { frame ->
            val value = output.float; output.float
            if (frame >= 12000) { energy += value * value; count++ }
        }
        return 20 * log10(sqrt(energy / count) / (.05 / sqrt(2.0)))
    }

    @Test fun presetsHaveAudibleIntendedContoursWithoutTheOldSummedBoostVolumePenalty() {
        val deep = preset(EqualizerPresets.DEEP_BASS_CLEAN.name)
        val voice = preset(EqualizerPresets.VOCAL_CLARITY.name)
        val air = preset(EqualizerPresets.TREBLE_AIR.name)
        val electronic = preset(EqualizerPresets.ELECTRONIC.name)
        assertTrue(gainDb(deep, 63.0) - gainDb(deep, 1000.0) > 3)
        assertTrue(gainDb(voice, 1600.0) - gainDb(voice, 63.0) > 3)
        assertTrue(gainDb(air, 10000.0) - gainDb(air, 630.0) > 2)
        assertTrue("The electronic preset should retain low-end emphasis against the lower midrange",
            gainDb(electronic, 63.0) - gainDb(electronic, 400.0) > 1)
    }

    @Test fun everyPresetIsFiniteAndBoundedAcrossSourceRatesAndSurroundChannelsRemainIsolated() {
        for (name in base().availablePresets) for (rate in listOf(16000, 44100, 48000, 96000, 192000)) {
            PsychoacousticAudioProcessor.settings.set(preset(name))
            PsychoacousticAudioProcessor.spatialEnabled = true
            val eq = processor(rate, 6)
            eq.queueInput(tone(910.0, rate, frames = 4096, channels = 6, amplitude = .999, onlyFirstChannel = true))
            val output = eq.output.order(ByteOrder.LITTLE_ENDIAN)
            var audible = false
            repeat(4096) { repeat(6) { channel ->
                val sample = output.float
                assertTrue("$name $rate Hz", sample.isFinite() && sample in -1f..1f)
                if (channel > 0) assertEquals("Surround EQ must not mix channels", 0f, sample, 0f)
                else if (abs(sample) > .01f) audible = true
            } }
            assertTrue(audible)
        }
    }

    @Test fun turningEqOffPreservesIndependentSpatialAndSpatialDoesNotStackPresetWidening() {
        PsychoacousticAudioProcessor.spatialEnabled = true
        fun render(state: AudioEffectsState): ByteArray {
            PsychoacousticAudioProcessor.settings.set(state)
            val eq = processor()
            val input = tone(200.0)
            // Feed a stereo signal with side information.
            for (i in 0 until input.limit() / 8) input.putFloat(i * 8 + 4, -input.getFloat(i * 8))
            eq.queueInput(input)
            return bytes(eq.output)
        }
        assertArrayEquals(render(base().copy(isEnabled = false)), render(preset("Crystal Clarity").copy(isEnabled = false)))
        val gaming = preset(EqualizerPresets.TREBLE_AIR.name).copy(virtualizerStrength = 420)
        assertArrayEquals(render(gaming.copy(virtualizerStrength = 0)), render(gaming))
        PsychoacousticAudioProcessor.spatialEnabled = false
        assertFalse(render(gaming.copy(virtualizerStrength = 0)).contentEquals(render(gaming)))
    }

    @Test fun smartAutoEqBassAndVirtualizerReachThePcmProcessor() {
        val profile = SmartEqProfile.decode(JSONObject()
            .put("band_gains_db", JSONArray(List(EQ_BAND_FREQS_HZ.size) { 0 }))
            .put("bass_boost_percent", 40).put("virtualizer_percent", 35), channelCount = 2)!!
        val state = profile.applyTo(AudioEffectsState())
        assertTrue(gainDb(state, 60.0) - gainDb(state, 1000.0) > 1.2)

        fun rightChannelPeak(effects: AudioEffectsState): Float {
            PsychoacousticAudioProcessor.settings.set(effects)
            val eq = processor()
            eq.queueInput(tone(1000.0, onlyFirstChannel = true))
            val output = eq.output.order(ByteOrder.LITTLE_ENDIAN)
            var peak = 0f
            while (output.remaining() >= 8) {
                output.float
                peak = max(peak, abs(output.float))
            }
            return peak
        }

        assertEquals(0f, rightChannelPeak(state.copy(virtualizerStrength = 0)), 0f)
        assertTrue(rightChannelPeak(state) > .001f)
    }

    @Test fun aboveNyquistBandsDoNotMoveIntoTheAudibleMidrange() {
        val state = base().copy(bands = base().bands.map { it.copy(levelMb = if (it.centerFreqHz == 14000) 1500 else 0) })
        PsychoacousticAudioProcessor.settings.set(state)
        val eq = processor(16000)
        assertFalse(eq.isProcessing)
        val input = tone(3600.0, 16000, amplitude = .99)
        val expected = bytes(input.duplicate())
        eq.queueInput(input)
        assertArrayEquals(expected, bytes(eq.output))
    }
}
