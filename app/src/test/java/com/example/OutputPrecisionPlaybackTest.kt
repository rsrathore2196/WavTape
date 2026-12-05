package com.example

import android.app.Application
import android.media.AudioDeviceInfo
import android.media.AudioTrack
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.test.core.app.ApplicationProvider
import com.example.playback.*
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class OutputPrecisionPlaybackTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private fun format(encoding: Int) = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setPcmEncoding(encoding).setSampleRate(48000).setChannelCount(2).build()
    private fun shorts(vararg values: Int) = ByteBuffer.allocateDirect(values.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        .apply { values.forEach { putShort(it.toShort()) }; flip() }
    private fun midBoost() = AudioEffectsState(isEnabled = true,
        bands = listOf(60, 230, 910, 3600, 14000).mapIndexed { index, frequency ->
            BandState(index.toShort(), frequency, if (index == 2) 600 else 0)
        })
    @org.junit.Before fun unprocessedFixture() {
        PsychoacousticAudioProcessor.settings.set(AudioEffectsState(isEnabled = false))
    }
    @After fun reset() {
        PsychoacousticAudioProcessor.settings.set(AudioEffectsState(isEnabled = false))
        PsychoacousticAudioProcessor.spatialEnabled = false
        AudioSignalPath.reset()
        AdaptiveAudioInput.select(null, null)
    }

    @Test fun adaptiveTapReadsOnlyTheSelectedDecodedPeriodAndNeverReadsBitPerfectPcm() {
        var bypass = false
        val output = Probe()
        val sink = BitPerfectAudioSink(app, output.sink, bitPerfectRequested = { bypass }, reportSignalPath = true)
        val selectedPeriod = Any()
        AdaptiveAudioInput.select("recording", selectedPeriod)
        val target = AdaptiveAudioInput.current.value!!
        AdaptiveAudioInput.capture = target
        AdaptiveAudioInput.effectOwner = target
        sink.configure(format(C.ENCODING_PCM_16BIT), 0, null)
        fun feed() {
            repeat(12) { index ->
                val block = ByteBuffer.allocateDirect(4096 * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
                    repeat(8192) { putShort((15_000 * kotlin.math.sin(it * .015)).toInt().toShort()) }
                    flip()
                }
                output.partial = true
                assertFalse(sink.handleBuffer(block, index * 85_333L, 1))
                assertTrue(sink.handleBuffer(block, index * 85_333L, 1))
                output.data.clear()
            }
        }
        try {
            sink.setAdaptivePeriod(Any())
            feed()
            assertNull(AdaptiveAudioInput.latest?.snapshot(target))
            sink.setAdaptivePeriod(selectedPeriod)
            assertNull(AdaptiveAudioInput.latest?.snapshot(target))
            feed()
            val analyzed = AdaptiveAudioInput.latest?.snapshot(target)!!
            assertTrue(analyzed.usable)
            assertEquals(12 * (672 - 128), analyzed.frames)
            bypass = true
            feed()
            assertNull(AdaptiveAudioInput.latest?.snapshot(target))
            assertTrue(AudioSignalPath.state.value.bitPerfectBypassActive)
        } finally { sink.release() }
    }

    @Test fun pcm16IsDefaultAndUnknownStoredValuesAreSafe() {
        assertEquals(OutputPrecision.PCM_16, OutputPrecision.fromStored(null))
        assertEquals(OutputPrecision.PCM_16, OutputPrecision.fromStored("obsolete"))
        assertEquals(OutputPrecision.FLOAT_32, OutputPrecision.fromStored("FLOAT_32"))
    }

    @Test fun floatRequiresRequestedCompatibleExternalRouteAndSilenceOff() {
        assertFalse(OutputPrecisionPolicy.allowsFloat(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, intArrayOf(C.ENCODING_PCM_FLOAT)))
        assertFalse(OutputPrecisionPolicy.allowsFloat(null, intArrayOf(C.ENCODING_PCM_FLOAT)))
        assertFalse(OutputPrecisionPolicy.allowsFloat(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, intArrayOf(), directFloatSupported = true))
        assertTrue(OutputPrecisionPolicy.allowsFloat(AudioDeviceInfo.TYPE_USB_DEVICE, intArrayOf(), directFloatSupported = true))
        for (type in listOf(AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_HDMI)) {
            assertTrue(OutputPrecisionPolicy.allowsFloat(type, intArrayOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)))
            assertFalse(OutputPrecisionPolicy.allowsFloat(type, intArrayOf(C.ENCODING_PCM_16BIT)))
        }
        for (precision in OutputPrecision.entries) for (supported in listOf(false, true)) for (skip in listOf(false, true)) {
            val expected = if (precision == OutputPrecision.FLOAT_32 && supported && !skip) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT
            assertEquals(expected, OutputPrecisionPolicy.encoding(precision, supported, skip))
        }
    }

    @Test fun allPcm16SamplesRoundTripThroughFloatExactlyAndReuseStorage() {
        val source = ByteBuffer.allocateDirect(65536 * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in -32768..32767) source.putShort(sample.toShort())
        source.flip()
        val toFloat = OutputPcmConverter()
        val converted = toFloat.convert(source, C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)
        val restored = OutputPcmConverter().convert(converted, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)
        for (sample in -32768..32767) assertEquals(sample.toShort(), restored.short)
        assertFalse(restored.hasRemaining())
        assertSame(converted, toFloat.convert(shorts(0, 1), C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT))
    }

    @Test fun highResolutionSamplesAreNotQuantizedTo16BeforeFloatOutput() {
        val input = ByteBuffer.allocateDirect(9).apply { put(byteArrayOf(1, 0, 0, -1, -1, 127, 0, 0, -128)); flip() }
        val result = OutputPcmConverter().convert(input, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_FLOAT)
        assertEquals(1f / 8388608f, result.float, 0f)
        assertEquals(8388607f / 8388608f, result.float, 0f)
        assertEquals(-1f, result.float, 0f)
    }

    @Test fun pcm16ConversionClampsOverloadsAndSilencesNonFiniteSamples() {
        val source = ByteBuffer.allocateDirect(7 * 4).order(ByteOrder.LITTLE_ENDIAN)
        floatArrayOf(-2f, -1f, .5f, 1f, 2f, Float.NaN, Float.POSITIVE_INFINITY).forEach(source::putFloat)
        source.flip()
        val output = OutputPcmConverter().convert(source, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT)
        for (expected in listOf(-32768, -32768, 16384, 32767, 32767, 0, 0)) assertEquals(expected.toShort(), output.short)
    }

    private class Probe {
        var encoding = C.ENCODING_INVALID
        var sampleRate = 0
        var pending = false
        var partial = false
        var failInitialization = false
        var releases = 0
        var volume = 1f
        var skipSilence = false
        var parameters = PlaybackParameters.DEFAULT
        var held: ByteBuffer? = null
        val data = mutableListOf<Byte>()
        val sink = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            when (method.name) {
                "configure" -> {
                    val input = args!![0] as Format
                    encoding = input.pcmEncoding
                    sampleRate = input.sampleRate
                    null
                }
                "hasPendingData" -> pending
                "isEnded" -> !pending && held == null
                "getCurrentPositionUs" -> 250_000L
                "setVolume" -> { volume = args!![0] as Float; null }
                "setSkipSilenceEnabled" -> { skipSilence = args!![0] as Boolean; null }
                "getSkipSilenceEnabled" -> skipSilence
                "setPlaybackParameters" -> { parameters = args!![0] as PlaybackParameters; null }
                "getPlaybackParameters" -> parameters
                "release" -> { releases++; null }
                "handleBuffer" -> {
                    if (failInitialization) throw AudioSink.InitializationException(0, 48000, 12, 1024, formatForFailure(), false, null)
                    val buffer = args!![0] as ByteBuffer
                    held?.let { assertSame("Partial write buffer changed", it, buffer) }
                    val bytes = if (partial) 2 else buffer.remaining()
                    repeat(bytes) { data.add(buffer.get()) }
                    if (partial) { partial = false; held = buffer; false } else { held = null; true }
                }
                else -> null
            }
        } as AudioSink
        private fun formatForFailure() = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setPcmEncoding(encoding).setSampleRate(48000).setChannelCount(2).build()
    }

    @Test fun bitPerfectBypassesDspSilenceAndTempoWithoutDiscardingAcceptedPcmOrSavedSettings() {
        var enabled = false
        val first = Probe()
        val replacements = mutableListOf<Probe>()
        val effects = AudioEffectsManager.presetState(AudioEffectsState(isEnabled = true), "Studio Master")
        PsychoacousticAudioProcessor.settings.set(effects)
        PsychoacousticAudioProcessor.spatialEnabled = true
        val sink = BitPerfectAudioSink(app, first.sink, floatRouteSupported = { true },
            bitPerfectRequested = { enabled }, reportSignalPath = true) {
            _, _ -> Probe().also(replacements::add).sink
        }
        try {
            sink.configure(format(C.ENCODING_PCM_16BIT), 0, null)
            sink.play()
            val original = shorts(700, -1500, 1700, -900)
            val originalBytes = ByteArray(original.remaining()).also { original.duplicate().get(it) }
            first.partial = true
            assertFalse(sink.handleBuffer(original, 0, 1))
            enabled = true
            assertTrue(sink.handleBuffer(original, 0, 1))
            assertEquals(8, first.data.size)
            assertFalse(originalBytes.contentEquals(first.data.toByteArray()))
            assertEquals("Studio Master", AudioSignalPath.state.value.appliedEqualizer?.selectedPreset)
            assertTrue(replacements.isEmpty())

            val raw = shorts(1024, -4096, 32767, -32768)
            val unaltered = ByteArray(raw.remaining()).also { raw.duplicate().get(it) }
            val speed = PlaybackParameters(1.25f, 0.9f)
            sink.setSkipSilenceEnabled(true)
            sink.setPlaybackParameters(speed)
            first.pending = true
            assertFalse(sink.handleBuffer(raw, 42, 1))
            assertEquals(0, raw.position())
            first.pending = false
            assertTrue(sink.handleBuffer(raw, 42, 1))
            val bypassed = replacements.single()
            assertArrayEquals(unaltered, bypassed.data.toByteArray())
            assertFalse(bypassed.skipSilence)
            assertEquals(PlaybackParameters.DEFAULT, bypassed.parameters)
            assertSame(effects, PsychoacousticAudioProcessor.settings.get())
            assertNull(AudioSignalPath.state.value.appliedEqualizer)
            assertNull(AudioSignalPath.state.value.appliedGainTenthsDb)
            assertNull(AudioSignalPath.state.value.appliedStereoWidthPercent)
            assertFalse(AudioSignalPath.state.value.dspActive)
            assertTrue(AudioSignalPath.state.value.bitPerfectBypassActive)

            enabled = false
            assertTrue(sink.handleBuffer(shorts(1024, -4096, 32767, -32768), 84, 1))
            val restored = replacements.last()
            assertTrue(restored.skipSilence)
            assertEquals(speed, restored.parameters)
            assertFalse(unaltered.contentEquals(restored.data.toByteArray()))
            assertFalse(AudioSignalPath.state.value.bitPerfectBypassActive)
            assertEquals(effects.bands, AudioSignalPath.state.value.appliedEqualizer?.bands)
            sink.flush()
            assertNull(AudioSignalPath.state.value.appliedEqualizer)
            assertTrue(sink.handleBuffer(shorts(1024, -4096), 0, 1))
            assertEquals(effects.bands, AudioSignalPath.state.value.appliedEqualizer?.bands)
            sink.reset()
            assertNull(AudioSignalPath.state.value.appliedEqualizer)
            assertEquals(0, AudioSignalPath.state.value.dspRateHz)
        } finally { sink.release() }
    }

    @Test fun signalPathReportsAppliedHeadroomAndStereoWidthFromProcessedPcm() {
        val effects = AudioEffectsManager.presetState(AudioEffectsState(isEnabled = true), "Studio Master")
            .copy(virtualizerStrength = 500)
        PsychoacousticAudioProcessor.settings.set(effects)
        val sink = BitPerfectAudioSink(app, Probe().sink, reportSignalPath = true)
        try {
            sink.configure(format(C.ENCODING_PCM_16BIT), 0, null)
            assertNull(AudioSignalPath.state.value.appliedGainTenthsDb)
            assertTrue(sink.handleBuffer(shorts(400, -400, 600, -600), 0, 1))
            val path = AudioSignalPath.state.value
            assertTrue(path.appliedGainTenthsDb!! < 0)
            assertEquals(115, path.appliedStereoWidthPercent)
            assertEquals("Studio Master", path.appliedEqualizer?.activePreset)
            assertFalse(path.bitPerfectBypassActive)
            sink.flush()
            assertNull(AudioSignalPath.state.value.appliedGainTenthsDb)
        } finally {
            sink.release()
        }
    }

    @Test fun disabledEqualizerFeedsExactFlatPcmAndKeepsTheSelectedCurve() {
        val previous = AudioEffectsManager.manualConfiguration()
        val output = Probe()
        val sink = BitPerfectAudioSink(app, output.sink, reportSignalPath = true)
        try {
            AudioEffectsManager.restoreConfiguration(AudioEffectsState())
            AudioEffectsManager.setEnabled(true)
            val firstEnabled = AudioEffectsManager.effectsState.value
            assertEquals("Flat", firstEnabled.activePreset)
            assertEquals(EqualizerPresets.FLAT.gainsDb, firstEnabled.bands.map { it.gainDb })
            AudioEffectsManager.applyPreset("Rock")
            val configured = AudioEffectsManager.manualConfiguration()
            AudioEffectsManager.setEnabled(false)
            val flat = AudioEffectsManager.effectsState.value
            PsychoacousticAudioProcessor.settings.set(flat)
            assertEquals("Flat", flat.selectedPreset)
            assertTrue(flat.bands.all { it.levelMb == 0.toShort() })
            sink.configure(format(C.ENCODING_PCM_16BIT), 0, null)
            val pcm = shorts(1024, -4096, 32767, -32768)
            val expected = ByteArray(pcm.remaining()).also { pcm.duplicate().get(it) }
            assertTrue(sink.handleBuffer(pcm, 0, 1))
            assertArrayEquals(expected, output.data.toByteArray())
            val path = AudioSignalPath.state.value
            assertEquals(flat.bands, path.appliedEqualizer?.bands)
            assertEquals("Flat", path.appliedEqualizer?.selectedPreset)
            assertEquals(0, path.appliedGainTenthsDb)
            assertEquals(100, path.appliedStereoWidthPercent)
            assertFalse(path.eqActive)
            assertFalse(path.bitPerfectBypassActive)
            AudioEffectsManager.setEnabled(true)
            assertEquals("Rock", AudioEffectsManager.effectsState.value.selectedPreset)
            assertEquals(configured.bands, AudioEffectsManager.effectsState.value.bands)
        } finally {
            sink.release()
            AudioEffectsManager.restoreConfiguration(previous)
        }
    }

    @Test fun bitPerfectSharedFallbackKeepsNativeRateAndUsesExactFloatFor24BitOnCapableRoutes() {
        val probe = Probe()
        PsychoacousticAudioProcessor.settings.set(midBoost())
        val sink = BitPerfectAudioSink(app, probe.sink, floatRouteSupported = { true }, bitPerfectRequested = { true })
        try {
            sink.configure(format(C.ENCODING_PCM_24BIT).buildUpon().setSampleRate(96000).build(), 0, null)
            val samples = ByteBuffer.allocateDirect(6).apply { put(byteArrayOf(1, 0, 0, -1, -1, 127)); flip() }
            assertTrue(sink.handleBuffer(samples, 0, 1))
            assertEquals(C.ENCODING_PCM_FLOAT, probe.encoding)
            assertEquals(96_000, probe.sampleRate)
            val pcm = ByteBuffer.wrap(probe.data.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(1f / 8388608f, pcm.float, 0f)
            assertEquals(8388607f / 8388608f, pcm.float, 0f)
        } finally { sink.release() }
    }

    @Test fun nativeSourceEncodingUsesVerifiedLosslessContainerDepthOnlyInBitPerfectMode() {
        val flac = ByteBuffer.allocate(42).apply {
            put("fLaC".toByteArray(Charsets.US_ASCII)).putInt(0x80000022.toInt())
            putShort(4096).putShort(4096)
            position(18)
            putLong((96_000L shl 44) or (1L shl 41) or (23L shl 36))
        }.array()
        val alac = ByteBuffer.allocate(24).apply {
            putInt(4096)
            put(5, 24)
            put(9, 2)
            putInt(20, 96_000)
        }.array()
        for ((mime, config) in listOf(MimeTypes.AUDIO_FLAC to flac, MimeTypes.AUDIO_ALAC to alac)) {
            val source = Format.Builder().setSampleMimeType(mime).setSampleRate(96_000).setChannelCount(2)
                .setInitializationData(listOf(config)).build()
            assertEquals(C.ENCODING_PCM_24BIT, BitPerfectAudioSink.nativeSourceEncoding(source, bitPerfect = true))
            assertEquals(source.pcmEncoding, BitPerfectAudioSink.nativeSourceEncoding(source, bitPerfect = false))
            val unknown = source.buildUpon().setInitializationData(listOf(config.copyOf(8))).build()
            assertEquals(source.pcmEncoding, BitPerfectAudioSink.nativeSourceEncoding(unknown, bitPerfect = true))
            val declared = source.buildUpon().setPcmEncoding(C.ENCODING_PCM_16BIT).build()
            assertEquals(C.ENCODING_PCM_16BIT, BitPerfectAudioSink.nativeSourceEncoding(declared, bitPerfect = true))
        }
    }

    @Test fun bitPerfectKeepsTheDirectRouteWithSavedDspAndSwitchesToSharedWhenMuted() {
        val shared = Probe()
        val sink = BitPerfectAudioSink(app, shared.sink, bitPerfectRequested = { true })
        org.robolectric.util.ReflectionHelpers.setField(sink, "allowDirect", { true })
        val nativeTrack = AudioTrack.Builder().setAudioFormat(android.media.AudioFormat.Builder().setSampleRate(48000)
            .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(C.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(4096).setTransferMode(AudioTrack.MODE_STREAM).build()
        var released = false
        try {
            sink.configure(format(C.ENCODING_PCM_16BIT), 0, null)
            val lease = BitPerfectAudioSink::class.java.declaredClasses.single { it.simpleName == "DirectLease" }
                .declaredConstructors.single { it.parameterCount == 5 }.apply { isAccessible = true }
                .newInstance(nativeTrack, 4096, C.ENCODING_PCM_16BIT, { released = true }, { true })
            org.robolectric.util.ReflectionHelpers.setField(sink, "native", lease)
            PsychoacousticAudioProcessor.settings.set(midBoost())
            PsychoacousticAudioProcessor.spatialEnabled = true
            sink.play()
            assertEquals(AudioTrack.PLAYSTATE_PLAYING, nativeTrack.playState)
            assertTrue(sink.handleBuffer(shorts(1234, -1234), 0L, 1))
            assertTrue(shared.data.isEmpty())
            assertFalse(released)
            sink.setVolume(0f)
            assertEquals(AudioTrack.PLAYSTATE_PAUSED, nativeTrack.playState)
            assertTrue(sink.handleBuffer(shorts(2500, -2500), 42L, 1))
            assertTrue(released)
            assertEquals(0f, shared.volume, 0f)
            assertEquals(4, shared.data.size)
        } finally { sink.release() }
    }

    @Test fun liveToggleDrainsPartialAudioAndKeepsSourceFramesAndVolume() {
        var precision = OutputPrecision.PCM_16
        val original = Probe()
        val replacements = mutableListOf<Probe>()
        val sink = BitPerfectAudioSink(app, original.sink, { precision }, { true }) { _, _ -> Probe().also(replacements::add).sink }
        try {
            sink.configure(format(C.ENCODING_PCM_16BIT), 0, null); sink.setVolume(.6f); sink.play()
            val first = shorts(1000, -1000, 2000, -2000)
            original.partial = true
            assertFalse(sink.handleBuffer(first, 0, 1))
            precision = OutputPrecision.FLOAT_32
            assertTrue(sink.handleBuffer(first, 0, 1))
            assertTrue(replacements.isEmpty())
            original.pending = true
            val next = shorts(16384, -16384, 0, 32767)
            assertFalse(sink.handleBuffer(next, 42, 1))
            assertEquals(0, next.position()); assertEquals(0, original.releases)
            original.pending = false
            assertTrue(sink.handleBuffer(next, 42, 1))
            assertEquals(1, original.releases)
            val replacement = replacements.single()
            assertEquals(C.ENCODING_PCM_FLOAT, replacement.encoding)
            assertEquals(.6f, replacement.volume, 0f)
            val output = ByteBuffer.wrap(replacement.data.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(.5f, output.float, 0f); assertEquals(-.5f, output.float, 0f)
            assertEquals(0f, output.float, 0f); assertEquals(32767f / 32768f, output.float, 0f)
            assertFalse(output.hasRemaining())
            precision = OutputPrecision.PCM_16
            assertTrue(sink.handleBuffer(shorts(9, -9), 84, 1))
            assertEquals(C.ENCODING_PCM_16BIT, replacements.last().encoding)
            assertEquals(4, replacements.last().data.size)
        } finally { sink.release() }
    }

    @Test fun routeLossFallsBackWithoutChangingSavedFloatPreference() {
        var supported = true
        val original = Probe()
        val replacements = mutableListOf<Probe>()
        val sink = BitPerfectAudioSink(app, original.sink, { OutputPrecision.FLOAT_32 }, { supported }) { _, _ -> Probe().also(replacements::add).sink }
        try {
            sink.configure(format(C.ENCODING_PCM_16BIT), 0, null)
            assertTrue(sink.handleBuffer(shorts(1, -1), 0, 1))
            assertEquals(C.ENCODING_PCM_FLOAT, original.encoding)
            assertTrue(replacements.isEmpty())
            supported = false
            assertTrue(sink.handleBuffer(shorts(2, -2), 42, 1))
            assertEquals(C.ENCODING_PCM_16BIT, replacements.last().encoding)
            supported = true
            assertTrue(sink.handleBuffer(shorts(3, -3), 84, 1))
            assertEquals(C.ENCODING_PCM_FLOAT, replacements.last().encoding)
        } finally { sink.release() }
    }

    @Test fun failedFloatAudioTrackCreationRetriesTheSameSamplesAsPcm16() {
        val original = Probe().apply { failInitialization = true }
        val replacements = mutableListOf<Probe>()
        val sink = BitPerfectAudioSink(app, original.sink, { OutputPrecision.FLOAT_32 }, { true }) { _, _ ->
            Probe().also(replacements::add).sink
        }
        try {
            sink.configure(format(C.ENCODING_PCM_16BIT), 0, null)
            assertTrue(sink.handleBuffer(shorts(1000, -1000), 0, 1))
            assertEquals(1, replacements.size)
            assertEquals(1, original.releases)
            assertEquals(C.ENCODING_PCM_16BIT, replacements.last().encoding)
            val output = ByteBuffer.wrap(replacements.last().data.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(1000.toShort(), output.short); assertEquals((-1000).toShort(), output.short)
            assertTrue(sink.handleBuffer(shorts(2000, -2000), 42, 1))
            assertEquals("No repeated attempts on a rejected route", 1, replacements.size)
        } finally { sink.release() }
    }

    @Test fun enablingMixingDrainsAnExistingDirectTrackBeforeContinuingOnTheSharedSink() {
        val shared = Probe()
        val sink = BitPerfectAudioSink(app, shared.sink)
        val nativeTrack = AudioTrack.Builder()
            .setAudioFormat(android.media.AudioFormat.Builder().setSampleRate(48000)
                .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(C.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(4096).setTransferMode(AudioTrack.MODE_STREAM).build()
        var cleared = false
        try {
            sink.configure(format(C.ENCODING_PCM_16BIT), 0, null)
            val lease = BitPerfectAudioSink::class.java.declaredClasses.single { it.simpleName == "DirectLease" }
                .declaredConstructors.single { it.parameterCount == 5 }.apply { isAccessible = true }
                .newInstance(nativeTrack, 4096, C.ENCODING_PCM_16BIT, { cleared = true }, { true })
            org.robolectric.util.ReflectionHelpers.setField(sink, "native", lease)
            org.robolectric.util.ReflectionHelpers.setField(sink, "bytesWritten", 16L)
            val next = shorts(1000, -1000)
            assertFalse("Accepted native PCM must drain before leaving direct mode", sink.handleBuffer(next, 84, 1))
            assertEquals(0, next.position())
            assertFalse(cleared)
            val accepted = ByteBuffer.allocateDirect(16)
            nativeTrack.write(accepted, 16, AudioTrack.WRITE_NON_BLOCKING)
            assertTrue(sink.handleBuffer(next, 84, 1))
            assertTrue("Crossfade requires releasing the exclusive native output", cleared)
            assertEquals(4, shared.data.size)
            val output = ByteBuffer.wrap(shared.data.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(1000.toShort(), output.short)
            assertEquals((-1000).toShort(), output.short)
        } finally { sink.release() }
    }

    @Test fun enablingEqDrainsNativePcmThenProcessesItWithoutChangingPrecisionOrVolume() {
        val state = AudioEffectsState(isEnabled = false, selectedPreset = "Flat")
        PsychoacousticAudioProcessor.settings.set(state.copy(bands = state.bands.map { it.copy(levelMb = 0) }))
        val shared = Probe()
        val selectedPrecision = OutputPrecision.PCM_16
        val sink = BitPerfectAudioSink(app, shared.sink, { selectedPrecision }, reportSignalPath = true)
        // Model an allowed native route, independently of the test machine's USB hardware.
        org.robolectric.util.ReflectionHelpers.setField(sink, "allowDirect", { true })
        val nativeTrack = AudioTrack.Builder()
            .setAudioFormat(android.media.AudioFormat.Builder().setSampleRate(48000)
                .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(C.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(4096).setTransferMode(AudioTrack.MODE_STREAM).build()
        var cleared = false
        try {
            sink.configure(format(C.ENCODING_PCM_16BIT), 0, null)
            sink.setVolume(.6f)
            val lease = BitPerfectAudioSink::class.java.declaredClasses.single { it.simpleName == "DirectLease" }
                .declaredConstructors.single { it.parameterCount == 5 }.apply { isAccessible = true }
                .newInstance(nativeTrack, 4096, C.ENCODING_PCM_16BIT, { cleared = true }, { true })
            org.robolectric.util.ReflectionHelpers.setField(sink, "native", lease)
            assertTrue(sink.handleBuffer(shorts(500, -500), 0, 1))
            assertEquals("Flat", AudioSignalPath.state.value.appliedEqualizer?.selectedPreset)
            assertFalse(AudioSignalPath.state.value.bitPerfectBypassActive)
            org.robolectric.util.ReflectionHelpers.setField(sink, "bytesWritten", 16L)
            assertTrue(sink.handleBuffer(ByteBuffer.allocateDirect(0), 0, 1))
            assertFalse("An unchanged allowed route must stay native while EQ is off", cleared)
            PsychoacousticAudioProcessor.settings.set(midBoost())
            val next = ByteBuffer.allocateDirect(2048 * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
                repeat(2048) {
                    val sample = (10000 * kotlin.math.sin(it * 2 * Math.PI * 200 / 48000)).toInt().toShort()
                    putShort(sample); putShort(sample)
                }
                flip()
            }
            val expected = ByteArray(next.remaining()).also { next.duplicate().get(it) }
            assertFalse("Already accepted native PCM must drain before enabling EQ", sink.handleBuffer(next, 84, 1))
            assertEquals(0, next.position()); assertFalse(cleared)
            nativeTrack.write(ByteBuffer.allocateDirect(16), 16, AudioTrack.WRITE_NON_BLOCKING)
            assertTrue(sink.handleBuffer(next, 84, 1))
            assertTrue("EQ must leave the direct bypass path", cleared)
            assertEquals(C.ENCODING_PCM_16BIT, shared.encoding)
            assertEquals(.6f, shared.volume, 0f)
            assertEquals(expected.size, shared.data.size)
            assertFalse("EQ must reach the newly shared output", expected.contentEquals(shared.data.toByteArray()))
            shared.data.clear()
            PsychoacousticAudioProcessor.settings.set(AudioEffectsState(isEnabled = false))
            val neutral = shorts(-32768, 32767, -1, 1, 0, 15001)
            val original = ByteArray(neutral.remaining()).also { neutral.duplicate().get(it) }
            assertTrue(sink.handleBuffer(neutral, 168, 1))
            assertArrayEquals("Switching EQ off restores unmodified PCM", original, shared.data.toByteArray())
            assertEquals(.6f, shared.volume, 0f)
        } finally { sink.release() }
    }

    @Test fun equalizerReachesBothSelectedOutputPrecisions() {
        for (precision in OutputPrecision.entries) {
            PsychoacousticAudioProcessor.settings.set(midBoost())
            val output = Probe()
            val sink = BitPerfectAudioSink(app, output.sink, { precision }, { true })
            try {
                sink.configure(format(C.ENCODING_PCM_16BIT), 0, null)
                val source = ByteBuffer.allocateDirect(4096 * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
                    repeat(4096) {
                        val value = (8000 * kotlin.math.sin(it * 2 * Math.PI * 200 / 48000)).toInt().toShort()
                        putShort(value); putShort(value)
                    }
                    flip()
                }
                assertTrue(sink.handleBuffer(source, 0, 1))
                val encoding = if (precision == OutputPrecision.FLOAT_32) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT
                assertEquals(encoding, output.encoding)
                val samples = ByteBuffer.wrap(output.data.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
                samples.position(2048 * 2 * if (encoding == C.ENCODING_PCM_FLOAT) 4 else 2)
                var power = 0.0
                var count = 0
                while (samples.hasRemaining()) {
                    val sample = if (encoding == C.ENCODING_PCM_FLOAT) samples.float else samples.short / 32768f
                    assertTrue(sample.isFinite() && sample in -1f..1f)
                    power += sample * sample; count++
                }
                val rms = kotlin.math.sqrt(power / count)
                // A midrange boost reserves headroom, so this 200 Hz probe is quieter.
                assertTrue("EQ must change the decoded signal at $precision", rms < .14)
                assertTrue("EQ must not mute the decoded signal at $precision", rms > .02)
            } finally { sink.release() }
        }
    }

    @Test fun actualMedia3AudioTrackReceivesSelectedEncodingForPcm16DecoderInput() {
        for ((mode, supported, skip, expected) in listOf(
            listOf(OutputPrecision.PCM_16, true, false, C.ENCODING_PCM_16BIT),
            listOf(OutputPrecision.FLOAT_32, true, false, C.ENCODING_PCM_FLOAT),
            listOf(OutputPrecision.FLOAT_32, false, false, C.ENCODING_PCM_16BIT),
            listOf(OutputPrecision.FLOAT_32, true, true, C.ENCODING_PCM_16BIT)
        )) {
            val tracks = mutableListOf<AudioTrack>()
            fun delegate(skipSilence: Boolean) = DefaultAudioSink.Builder(app).setEnableFloatOutput(!skipSilence)
                .setAudioTrackProvider { config, attributes, session ->
                    DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, attributes, session).also(tracks::add)
                }.build()
            val sink = BitPerfectAudioSink(app, delegate(false), { mode as OutputPrecision }, { supported as Boolean }) { silence, _ -> delegate(silence) }
            try {
                sink.setSkipSilenceEnabled(skip as Boolean)
                sink.configure(format(C.ENCODING_PCM_16BIT), 0, null)
                assertTrue(sink.handleBuffer(shorts(1000, -1000, 2000, -2000), 0, 1))
                assertEquals(expected as Int, tracks.single().audioFormat)
            } finally { sink.release() }
        }
    }
}
