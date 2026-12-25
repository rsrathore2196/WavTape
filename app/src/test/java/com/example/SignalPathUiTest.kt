package com.example

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.media3.common.C
import com.example.playback.*
import com.example.ui.components.AudioQualityBadge
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SignalPathUiTest {
    @get:Rule val compose = createComposeRule()
    @After fun clear() { AudioSignalPath.reset() }
    private fun showBadge() {
        compose.setContent { MaterialTheme {
            AudioQualityBadge("playing", "Lossless", Color.White)
        } }
    }

    @Test fun actualQualityStaysVisibleWhenOnlyTheProviderIdChanges() {
        val uri = "xtreme-youtube://audio/abcdefghijk/stream.audio?cap=320000"
        val format = androidx.media3.common.Format.Builder().setSampleMimeType(androidx.media3.common.MimeTypes.AUDIO_AAC)
            .setAverageBitrate(128_000).setSampleRate(44100).build()
        AudioSignalPath.verifiedSource("playing", "YouTube Music", format, 128, uri = uri)
        showBadge()
        compose.onNodeWithText("AAC • 128 kbps").assertExists()
        compose.runOnIdle { AudioSignalPath.source("playing", "YouTube Music", sourceId = "youtube", uri = uri) }
        compose.onNodeWithText("AAC • 128 kbps").assertExists()
        compose.onNodeWithText("Resolving audio").assertDoesNotExist()
    }
    private fun playing() = SignalPathState(trackId = "playing", source = "YouTube Music",
        quality = StreamQualityBadge("OPUS", 160, 48000, verified = true), sourceChannels = 2,
        decoderName = "c2.android.opus.decoder", decoderEncoding = C.ENCODING_PCM_16BIT, decoderChannels = 2,
        dspEncoding = C.ENCODING_PCM_16BIT, dspRateHz = 48000,
        outputDevice = "Bluetooth TWS", outputType = "Bluetooth", inputRateHz = 48000, outputRateHz = 48000,
        outputEncoding = C.ENCODING_PCM_16BIT, outputRouteVerified = true, bufferSizeFrames = 24000)

    @Test @Config(qualifiers = "w400dp-h800dp-port")
    fun portraitBadgeKeepsOriginalTextSize() = checkBadgeTextSize(10f)

    @Test @Config(qualifiers = "w740dp-h360dp-land")
    fun landscapeBadgeUsesLargerReadableText() = checkBadgeTextSize(12f)

    private fun checkBadgeTextSize(expected: Float) {
        AudioSignalPath.update { playing() }
        showBadge()
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("OPUS • 160 kbps").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertEquals(expected, results.single().layoutInput.style.fontSize.value, .01f)
    }

    @Test fun badgeOpensPipelineWithActualStagesAndACompactCloseButton() {
        AudioSignalPath.update { playing() }
        showBadge()
        compose.onNodeWithText("OPUS • 160 kbps").performClick()
        compose.onNodeWithText("Audio Pipeline").assertExists()
        compose.onNodeWithText("Live signal path, decoder to output").assertExists()
        compose.onNodeWithTag("pipeline_0_Source").assertTextEquals("Source: YouTube Music")
        compose.onNodeWithTag("pipeline_0_Format").assertTextEquals("Format: OPUS")
        compose.onNodeWithTag("pipeline_0_Bit Depth").assertTextEquals("Bit Depth: —")
        compose.onNodeWithTag("pipeline_0_Bitrate").assertTextEquals("Bitrate: 160 kbps")
        compose.onNodeWithTag("pipeline_0_Sample Rate").assertTextEquals("Sample Rate: 48.0 kHz")
        compose.onNodeWithTag("pipeline_0_Channels").assertTextEquals("Channels: Stereo")
        compose.onNodeWithTag("pipeline_1_Decoder Name").assertTextEquals("Decoder Name: c2.android.opus.decoder")
        compose.onNodeWithText("Audio Enhancer").assertDoesNotExist()
        compose.onNodeWithTag("source_audio_enhancer").assertDoesNotExist()
        compose.onNodeWithText("Done").assertDoesNotExist()
        val close = compose.onNodeWithTag("pipeline_close").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("pipeline_3_Buffers").performScrollTo().assertTextEquals("Buffers: 500 ms, 24000 frames")
        compose.onNodeWithTag("pipeline_3_Gain").performScrollTo().assertTextEquals("Gain: —")
        compose.onNodeWithTag("pipeline_4_AudioTrack").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("pipeline_4_System").assertDoesNotExist()
        assertEquals(close, compose.onNodeWithTag("pipeline_close").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithContentDescription("Close audio pipeline").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("signal_path_popup").assertDoesNotExist()
    }

    @Test fun hiResBadgeKeepsDetailedFlacMeasurementsInsideThePopup() {
        AudioSignalPath.update { playing().copy(source = "Custom lossless server", sourceChannels = 2,
            decoderName = "c2.android.flac.decoder", decoderEncoding = C.ENCODING_PCM_FLOAT,
            inputRateHz = 96000, outputRateHz = 96000, dspEncoding = C.ENCODING_PCM_FLOAT, dspRateHz = 96000,
            outputEncoding = C.ENCODING_PCM_FLOAT,
            quality = StreamQualityBadge("FLAC", 2831, 96000, 24, lossless = true, verified = true)) }
        showBadge()
        compose.onNodeWithText("Hi-Res Lossless").performClick()
        compose.onNodeWithTag("pipeline_0_Source").assertTextEquals("Source: Custom lossless server")
        compose.onNodeWithTag("pipeline_0_Format").assertTextEquals("Format: FLAC")
        compose.onNodeWithTag("pipeline_0_Bit Depth").assertTextEquals("Bit Depth: 24-bit")
        compose.onNodeWithTag("pipeline_0_Sample Rate").assertTextEquals("Sample Rate: 96.0 kHz")
        compose.onNodeWithTag("pipeline_0_Bitrate").assertTextEquals("Bitrate: 2831 kbps")
        compose.onNodeWithTag("pipeline_0_PCM Data Rate").assertTextEquals("PCM Data Rate: 4608 kbps")
    }

    @Test fun dspBitExactRowShowsBothRequestedModeAndVerifiedOutput() {
        AudioSignalPath.update { playing().copy(
            quality = StreamQualityBadge("FLAC", 2831, 96000, 24, lossless = true, verified = true),
            decoderName = "c2.android.flac.decoder", decoderEncoding = C.ENCODING_PCM_FLOAT, decoderChannels = 2,
            inputRateHz = 96_000, outputRateHz = 96_000, outputEncoding = C.ENCODING_PCM_FLOAT,
            outputChannels = 2, outputPeriod = "period") }
        showBadge()
        compose.onNodeWithText("Hi-Res Lossless").performClick()
        compose.onNodeWithTag("pipeline_4_Bit-Perfect Mode").assertDoesNotExist()
        val mode = compose.onNodeWithTag("pipeline_3_Bit-Perfect")
        mode.performScrollTo().assertTextEquals("Bit-Perfect: Mode off")
        compose.runOnIdle { AudioSignalPath.update { it.copy(bitPerfectRequested = true) } }
        mode.assertTextEquals("Bit-Perfect: Mode on • Negotiating")
        compose.runOnIdle { AudioSignalPath.update { it.copy(bitPerfectBypassActive = true) } }
        mode.assertTextEquals("Bit-Perfect: Mode on • DSP Bypassed (Hardware Unverified)")
        compose.onNodeWithTag("pipeline_3_EQ Preset").performScrollTo().assertTextEquals("EQ Preset: Bypassed (Bit Perfect)")
        compose.onNodeWithTag("pipeline_2_Quality").performScrollTo().assertTextEquals("Quality: Matched at AudioTrack")
        compose.onNodeWithTag("pipeline_1_Format").performScrollTo().assertTextEquals("Format: 32-bit float PCM • up to 24 valid bits")
        compose.onNodeWithTag("pipeline_1_Sample Rate").performScrollTo().assertTextEquals("Sample Rate: 96.0 kHz")
        compose.onNodeWithTag("pipeline_1_Channels").performScrollTo().assertTextEquals("Channels: Stereo")

        compose.runOnIdle { AudioSignalPath.update { it.copy(outputType = "USB DAC", outputEncoding = C.ENCODING_PCM_24BIT,
            mode = "Direct", directApproved = true,
            submittedPcm = SubmittedPcm(it.pcmIdentity!!, it.quality, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_24BIT, 96_000, 2)) } }
        mode.performScrollTo().assertTextEquals("Bit-Perfect: Mode on • Android Bit-Perfect Verified")
        compose.onNodeWithTag("pipeline_4_AudioTrack").performScrollTo().assertTextEquals("AudioTrack: 24-bit PCM • 96.0 kHz • Stereo")
        compose.onNodeWithTag("pipeline_2_PCM Conversion").performScrollTo().assertTextEquals("PCM Conversion: Exact 24-bit packing")
        compose.runOnIdle { AudioSignalPath.update { it.copy(outputEncoding = C.ENCODING_PCM_16BIT) } }
        mode.performScrollTo().assertTextEquals("Bit-Perfect: Mode on • Precision Reduced")
        compose.runOnIdle { AudioSignalPath.update { it.copy(outputEncoding = C.ENCODING_PCM_24BIT, bitPerfectRequested = false) } }
        mode.performScrollTo().assertTextEquals("Bit-Perfect: Mode off • Bit-Exact Verified")
        compose.runOnIdle { AudioSignalPath.update { it.copy(directApproved = false, outputRouteVerified = false) } }
        mode.performScrollTo().assertTextEquals("Bit-Perfect: Mode off")
    }

    @Test fun dspShowsAppliedValuesForStudioMasterFlatAndAutomaticModes() {
        AudioSignalPath.update { playing().copy(
            appliedEqualizer = AudioEffectsState(isEnabled = true, selectedPreset = "Studio Master"),
            appliedGainTenthsDb = -24, appliedStereoWidthPercent = 118,
            eqActive = true, dspActive = true
        ) }
        showBadge()
        compose.onNodeWithText("OPUS • 160 kbps").performClick()
        val preset = compose.onNodeWithTag("pipeline_3_EQ Preset")
        val gain = compose.onNodeWithTag("pipeline_3_Gain")
        val width = compose.onNodeWithTag("pipeline_3_Stereo Expand")
        val crystal = compose.onNodeWithTag("pipeline_3_Crystal Audio")
        preset.performScrollTo().assertTextEquals("EQ Preset: Studio Master")
        crystal.performScrollTo().assertTextEquals("Crystal Audio: Off")
        gain.performScrollTo().assertTextEquals("Gain: -2.4 dB")
        width.performScrollTo().assertTextEquals("Stereo Expand: 118%")
        compose.runOnIdle { AudioSignalPath.update {
            it.copy(appliedEqualizer = AudioEffectsState(crystalClarityEnabled = true), eqActive = false,
                clarityEnabled = true, dspActive = true,
                appliedGainTenthsDb = 0, appliedStereoWidthPercent = 100)
        } }
        preset.performScrollTo().assertTextEquals("EQ Preset: Flat")
        crystal.performScrollTo().assertTextEquals("Crystal Audio: Active")
        gain.performScrollTo().assertTextEquals("Gain: 0.0 dB")
        width.performScrollTo().assertTextEquals("Stereo Expand: 100%")
        compose.runOnIdle { AudioSignalPath.update {
            it.copy(appliedEqualizer = AudioEffectsState(isEnabled = true, smartAdjustActive = true, crystalClarityEnabled = true),
                eqActive = true, dspActive = true)
        } }
        preset.performScrollTo().assertTextEquals("EQ Preset: Automatic (WavTape Ai Managing)")
        crystal.performScrollTo().assertTextEquals("Crystal Audio: Active")
        compose.runOnIdle { AudioSignalPath.update {
            it.copy(bitPerfectRequested = true, bitPerfectBypassActive = true, appliedEqualizer = null)
        } }
        preset.performScrollTo().assertTextEquals("EQ Preset: Bypassed (Bit Perfect)")
        crystal.performScrollTo().assertTextEquals("Crystal Audio: Bypassed (Bit Perfect)")
        gain.performScrollTo().assertTextEquals("Gain: Bypassed")
        width.performScrollTo().assertTextEquals("Stereo Expand: Bypassed")
    }

    private fun assertRemovedPipelineRows() {
        listOf("Measured", "EQ Bands", "Bass Boost", "Effects").forEach {
            compose.onNodeWithTag("pipeline_3_$it").assertDoesNotExist()
        }
        listOf("Buffer", "Glitches", "Route Verified").forEach {
            compose.onNodeWithTag("pipeline_4_$it").assertDoesNotExist()
        }
    }

    @Test @Config(qualifiers = "w740dp-h360dp-land")
    fun removedPipelineRowsStayHiddenInLandscape() {
        AudioSignalPath.update { playing() }
        showBadge()
        compose.onNodeWithText("OPUS • 160 kbps").performClick()
        compose.onNodeWithTag("pipeline_4_AudioTrack").assertExists()
        assertRemovedPipelineRows()
    }

    @Test fun oldTrackOrUnverifiedFallbackCannotProduceLosslessBadges() {
        AudioSignalPath.update { playing().copy(trackId = "previous", quality =
            StreamQualityBadge("FLAC", 1000, 96000, 24, lossless = true, verified = true)) }
        showBadge()
        compose.onNodeWithText("Resolving audio").assertExists()
        compose.onNodeWithText("Hi-Res Lossless").assertDoesNotExist()
        compose.runOnIdle { AudioSignalPath.update { it.copy(trackId = "playing", quality = it.quality.copy(verified = false)) } }
        compose.onNodeWithText("Resolving audio").assertExists()
    }

    @Test fun popupStaysCenteredAsPlaybackFormatAndBadgeLengthChange() {
        AudioSignalPath.update { playing() }
        showBadge()
        compose.onNodeWithText("OPUS • 160 kbps").performClick()
        val before = compose.onNodeWithTag("signal_path_popup").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { AudioSignalPath.update { it.copy(source = "Internet Archive",
            quality = StreamQualityBadge("FLAC", 1700, 44100, 24, lossless = true, verified = true)) } }
        compose.onNodeWithTag("pipeline_0_Source").assertTextEquals("Source: Internet Archive")
        val after = compose.onNodeWithTag("signal_path_popup").fetchSemanticsNode().boundsInRoot
        assertEquals(before.center.x, after.center.x, 0.5f)
        assertEquals(before.width, after.width, 0.5f)
    }

    @Test fun unavailableBitrateAndMeasurementsStayUnknownRatherThanUsingTheQualitySetting() {
        AudioSignalPath.update { playing().copy(quality = StreamQualityBadge("OPUS", 0, 48000, verified = true)) }
        showBadge()
        compose.onNodeWithText("OPUS • 48.0 kHz").performClick()
        compose.onNodeWithTag("pipeline_0_Bitrate").assertTextEquals("Bitrate: —")
        assertRemovedPipelineRows()
        compose.onNodeWithTag("pipeline_4_Device Name").performScrollTo().assertTextEquals("Device Name: Bluetooth TWS")
        compose.runOnIdle { AudioSignalPath.update { it.copy(outputRateHz = 44100,
            sourceChannels = 6, decoderChannels = 6, outputChannels = 6) } }
        compose.onNodeWithTag("pipeline_0_Channels").performScrollTo().assertTextEquals("Channels: 6 channels")
        compose.onNodeWithTag("pipeline_1_Channels").performScrollTo().assertTextEquals("Channels: 6 channels")
        compose.onNodeWithTag("pipeline_4_AudioTrack").performScrollTo().assertTextEquals("AudioTrack: 16-bit PCM • 44.1 kHz • 6 channels")
        compose.onNodeWithTag("pipeline_2_Type").performScrollTo().assertTextEquals("Type: Conversion unverified")
        compose.onNodeWithTag("pipeline_2_Quality").assertTextEquals("Quality: Conversion unverified")
        compose.runOnIdle { AudioSignalPath.update { it.copy(outputRouteVerified = false, outputEncoding = C.ENCODING_INVALID,
            outputRateHz = 0, dspEncoding = C.ENCODING_INVALID, dspRateHz = 0) } }
        compose.onNodeWithTag("pipeline_3_Gain").performScrollTo().assertTextEquals("Gain: —")
        compose.onNodeWithTag("pipeline_3_Output API").performScrollTo().assertTextEquals("Output API: —")
        compose.onNodeWithTag("pipeline_3_Bit-Perfect").performScrollTo().assertTextEquals("Bit-Perfect: Mode off")
        compose.onNodeWithTag("pipeline_4_Device Name").performScrollTo().assertTextEquals("Device Name: —")
        compose.onNodeWithTag("pipeline_4_Route").performScrollTo().assertTextEquals("Route: —")
    }

    @Test @Config(qualifiers = "w411dp-h915dp-port")
    fun portraitPipelineBodyKeeps420DpMaxHeightAndFinalStageScrollable() {
        AudioSignalPath.update {
            playing().copy(
                source = "Custom lossless server",
                decoderName = "c2.android.flac.decoder",
                decoderEncoding = C.ENCODING_PCM_FLOAT,
                inputRateHz = 96_000,
                outputRateHz = 96_000,
                dspEncoding = C.ENCODING_PCM_FLOAT,
                dspRateHz = 96_000,
                outputEncoding = C.ENCODING_PCM_FLOAT,
                appliedEqualizer = AudioEffectsState(isEnabled = true, selectedPreset = "Studio Master"),
                appliedGainTenthsDb = -12,
                appliedStereoWidthPercent = 112,
                eqActive = true,
                dspActive = true,
                quality = StreamQualityBadge("FLAC", 2831, 96_000, 24, lossless = true, verified = true)
            )
        }
        showBadge()
        compose.onNodeWithText("Hi-Res Lossless").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Audio Pipeline").assertIsDisplayed()
        val closeBefore = compose.onNodeWithTag("pipeline_close").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val bodyBounds = compose.onNodeWithTag("audio_pipeline_body").getUnclippedBoundsInRoot()
        val bodyHeightDp = bodyBounds.bottom - bodyBounds.top
        assertTrue(
            "Portrait audio pipeline body height $bodyHeightDp must stay <= 420.5.dp on a 915dp screen",
            bodyHeightDp <= androidx.compose.ui.unit.Dp(420.5f)
        )
        compose.onNodeWithTag("pipeline_4_AudioTrack").performScrollTo().assertIsDisplayed()
        val closeAfter = compose.onNodeWithTag("pipeline_close").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals("Close button must stay anchored while scrolling", closeBefore, closeAfter)
    }
}
