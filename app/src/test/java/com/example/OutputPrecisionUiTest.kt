package com.example

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.OtherSettingsPreferences
import com.example.data.local.ThemePresets
import com.example.playback.AudioEffectsState
import com.example.playback.AudioSignalPath
import com.example.playback.DsdOutputMode
import com.example.ui.screens.settings.MusicPlaybackPage
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OutputPrecisionUiTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    @Before fun clear() = runBlocking {
        withContext(Dispatchers.IO) { context.getSharedPreferences("xtreme_other_settings", 0).edit().clear().commit() }
        Unit
    }
    @After fun reset() { AudioSignalPath.reset() }

    @Test fun bitPerfectSwitchStartsOffAndPersistsWithoutOverwritingProcessingPreferences() {
        OtherSettingsPreferences.setCrossfade(context, true)
        OtherSettingsPreferences.setSpatialAudio(context, true)
        OtherSettingsPreferences.setSkipSilence(context, true)
        var effects by mutableStateOf(AudioEffectsState())
        compose.setContent {
            MyApplicationTheme(customThemeState = ThemePresets.StudioNight.toCustomThemeState()) {
                MusicPlaybackPage(effects, true, {}, { effects = effects.copy(isEnabled = it) }, {}, {})
            }
        }
        val equalizer = compose.onNodeWithTag("switch_equalizer_master").performScrollTo()
        equalizer.assertIsOff()
        compose.onNodeWithText("ACTIVE PRESET · Flat").assertExists()
        equalizer.performClick().assertIsOn()
        compose.onNodeWithText("Studio Master").performScrollTo().assertIsDisplayed()
        equalizer.performScrollTo().performClick().assertIsOff()
        compose.onNodeWithText("ACTIVE PRESET · Flat").assertExists()
        equalizer.performClick().assertIsOn()
        val switch = compose.onNodeWithTag("switch_bit_perfect")
        switch.performScrollTo().assertIsOff().performClick()
        compose.waitUntil(5_000L) { OtherSettingsPreferences.playerExperienceSettings(context).bitPerfect }
        val selected = OtherSettingsPreferences.playerExperienceSettings(context)
        Assert.assertTrue(selected.crossfade && selected.spatialAudio && selected.skipSilence)
        compose.waitUntil(5_000L) { switch.fetchSemanticsNode().config[
            androidx.compose.ui.semantics.SemanticsProperties.ToggleableState] == androidx.compose.ui.state.ToggleableState.On }
        switch.performClick()
        compose.waitUntil(5_000L) { !OtherSettingsPreferences.playerExperienceSettings(context).bitPerfect }
    }

    @Test fun settingsControlSelectsBothModesAndShowsActualOutputWithoutTheOldStaticRow() {
        AudioSignalPath.update { it.copy(outputDevice = "USB-C DAC", outputEncoding = C.ENCODING_PCM_16BIT, outputRateHz = 48000) }
        compose.setContent {
            MyApplicationTheme(customThemeState = ThemePresets.StudioNight.toCustomThemeState()) {
                Box(Modifier.width(320.dp)) {
                    MusicPlaybackPage(AudioEffectsState(), true, {}, {}, {}, {})
                }
            }
        }
        compose.onNodeWithTag("output_precision_PCM_16").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("output_precision_FLOAT_32").assertIsNotSelected().performClick()
        compose.waitUntil(3_000) {
            compose.onNodeWithTag("output_precision_FLOAT_32").fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.Selected]
        }
        compose.onNodeWithTag("output_precision_FLOAT_32").assertIsSelected()
        // Selection is an intent: never invent float telemetry while PCM16 is audible.
        compose.onNodeWithTag("output_precision_status").assertTextEquals("AudioTrack · USB-C DAC · 48.0 kHz · 16-bit PCM")
        compose.runOnIdle { AudioSignalPath.update { it.copy(outputEncoding = C.ENCODING_PCM_FLOAT, outputRateHz = 96000) } }
        compose.onNodeWithTag("output_precision_status").assertTextEquals("AudioTrack · USB-C DAC · 96.0 kHz · 32-bit float")
        compose.onNodeWithText("16-bit PCM Hardware Output").assertDoesNotExist()
        compose.onNodeWithTag("output_precision_PCM_16").performClick()
        compose.waitUntil(3_000) {
            compose.onNodeWithTag("output_precision_PCM_16").fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.Selected]
        }
        compose.onNodeWithTag("output_precision_PCM_16").assertIsSelected()
    }

    @Test fun fixedVolumeRequiresExplicitSafetyConfirmationAndDsdModeIsSelectable() {
        compose.setContent {
            MyApplicationTheme(customThemeState = ThemePresets.StudioNight.toCustomThemeState()) {
                MusicPlaybackPage(AudioEffectsState(), true, {}, {}, {}, {})
            }
        }
        compose.onNodeWithTag("dsd_output_mode").performScrollTo().performClick()
        compose.onNodeWithTag("dsd_output_AUTOMATIC").assertIsSelected()
        compose.onNodeWithTag("dsd_output_DOP").assertIsNotSelected().performClick()
        compose.waitUntil(5_000L) {
            OtherSettingsPreferences.playerExperienceSettings(context).dsdOutputMode == DsdOutputMode.DOP
        }
        val fixedVolume = compose.onNodeWithTag("switch_fixed_volume_usb")
        fixedVolume.performScrollTo().assertIsOff().performClick()
        compose.onNodeWithText("Allow fixed-volume USB output?").assertIsDisplayed()
        Assert.assertFalse(OtherSettingsPreferences.playerExperienceSettings(context).allowFixedVolumeUsbDacs)
        compose.onNodeWithText("Cancel").performClick()
        fixedVolume.performScrollTo().assertIsOff().performClick()
        compose.onNodeWithTag("confirm_fixed_volume_usb").assertIsDisplayed().performClick()
        fixedVolume.performScrollTo().assertIsOff()
        compose.onNodeWithText("Connect and route audio to a USB DAC, then confirm again.").assertIsDisplayed()
        Assert.assertFalse(OtherSettingsPreferences.playerExperienceSettings(context).allowFixedVolumeUsbDacs)

        val conversion = compose.onNodeWithTag("switch_dac_compatibility_conversion")
        conversion.performScrollTo().assertIsOn().performClick()
        compose.waitUntil(5_000L) { !OtherSettingsPreferences.playerExperienceSettings(context).dacCompatibilityConversion }
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-port")
    fun pcmOptionDescriptionIsFullyVisibleAboveDone() {
        compose.setContent {
            MyApplicationTheme(customThemeState = ThemePresets.StudioNight.toCustomThemeState()) {
                MusicPlaybackPage(AudioEffectsState(), true, {}, {}, {}, {})
            }
        }
        compose.onNodeWithTag("dsd_output_mode").performScrollTo().performClick()
        val description = compose.onNodeWithText("Decode DSD to PCM for ordinary output", useUnmergedTree = true)
        val visible = description.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val full = description.getUnclippedBoundsInRoot()
        val fullHeight = with(compose.density) { (full.bottom - full.top).toPx() }
        val doneTop = compose.onNodeWithText("Done").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        Assert.assertEquals(fullHeight, visible.height, 1f)
        Assert.assertTrue(visible.bottom < doneTop)
        compose.onNodeWithTag("dsd_output_CONVERT_TO_PCM").performClick()
        compose.waitUntil(5_000L) {
            OtherSettingsPreferences.playerExperienceSettings(context).dsdOutputMode == DsdOutputMode.CONVERT_TO_PCM
        }
    }

}
