package com.example

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.example.connections.AssistantConnection
import com.example.connections.ConnectionState
import com.example.connections.RecommendationProvider
import com.example.data.local.ThemePresets
import com.example.playback.AdaptivePreference
import com.example.playback.AdaptiveSoundState
import com.example.playback.AudioEffectsState
import com.example.playback.SmartEqStatus
import com.example.ui.components.AdaptiveSoundActions
import com.example.ui.components.EqualizerPage
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.resolveAppThemeColors
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h780dp-port")
class AiToolsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun adaptiveSoundVisibilityAndControlsPreserveTheManualPageAndPinnedFooter() {
        val valid = AssistantConnection("fixture-key", "fixture-revision", enabled = true, verified = true)
        val state = mutableStateOf(ConnectionState(recommendationProvider = RecommendationProvider.YOUTUBE_MUSIC))
        val sound = mutableStateOf(AdaptiveSoundState())
        val dark = mutableStateOf(false)
        val amoled = mutableStateOf(false)
        var exits = 0
        var adjustments = 0
        val actions = AdaptiveSoundActions(
            enabled = { active ->
                sound.value = sound.value.copy(enabled = active, status = if (active) SmartEqStatus.APPLIED else SmartEqStatus.OFF,
                    hasProfile = active)
            },
            preference = { sound.value = sound.value.copy(preference = it, original = false) },
            original = { sound.value = sound.value.copy(original = it) },
            feedback = { adjustments++ },
            reset = { sound.value = sound.value.copy(preference = AdaptivePreference.BALANCED, original = false) }
        )
        compose.setContent { MaterialTheme {
            val palette = ThemePresets.default(dark.value).toCustomThemeState()
            CompositionLocalProvider(LocalAppColors provides resolveAppThemeColors(dark.value, palette).copy(isAmoled = amoled.value)) {
                val available = state.value.assistant.available
                EqualizerPage(AudioEffectsState(isEnabled = true, smartAdjustActive = available && sound.value.enabled),
                    {}, {}, { _, _ -> }, {}, {}, {}, { exits++ },
                    adaptiveActions = actions.takeIf { available }, adaptiveState = sound.value)
            }
        } }
        compose.onNodeWithTag("equalizer_page").assertIsDisplayed()
        compose.onNodeWithTag("adaptive_sound_panel").assertDoesNotExist()
        compose.onNodeWithTag("equalizer_master_switch").assertIsEnabled()
        compose.runOnIdle { state.value = state.value.copy(assistant = valid.copy(verified = false)) }
        compose.onNodeWithTag("adaptive_sound_panel").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(assistant = valid.copy(enabled = false)) }
        compose.onNodeWithTag("adaptive_sound_panel").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(assistant = valid) }
        compose.onNodeWithText("WavTape AI Adaptive Sound").assertIsDisplayed()
        val toggle = compose.onNodeWithTag("adaptive_sound_switch").assertIsOff()
        toggle.performClick()
        toggle.assertIsOn()
        compose.onNodeWithTag("equalizer_master_switch").assertIsNotEnabled()
        compose.onNodeWithTag("equalizer_reset_button").assertIsNotEnabled()
        compose.onNodeWithTag("adaptive_sound_expand").performClick()
        compose.onNodeWithTag("adaptive_preference_WIDE").performScrollTo().performClick().assertIsSelected()
        assertEquals(AdaptivePreference.WIDE, sound.value.preference)
        compose.onNodeWithTag("adaptive_sound_compare").performScrollTo().performClick().assertIsSelected()
        assertEquals(true, sound.value.original)
        compose.onNodeWithText("Less bass").performScrollTo().performClick()
        assertEquals(1, adjustments)
        compose.onNodeWithTag("adaptive_sound_reset").performScrollTo().performClick()
        assertEquals(AdaptivePreference.BALANCED, sound.value.preference)
        compose.runOnIdle { dark.value = true; amoled.value = true }
        compose.onNodeWithTag("adaptive_sound_panel").assertExists()
        compose.runOnIdle { sound.value = sound.value.copy(status = SmartEqStatus.BIT_PERFECT) }
        compose.onNodeWithText("Paused · Bit-Perfect is active").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("adaptive_sound_compare").assertIsNotEnabled()
        compose.runOnIdle { state.value = state.value.copy(assistant = AssistantConnection()) }
        compose.onNodeWithTag("adaptive_sound_panel").assertDoesNotExist()
        compose.onNodeWithTag("equalizer_master_switch").assertIsEnabled()
        val close = compose.onNodeWithTag("equalizer_apply_close").assertIsDisplayed().assertHeightIsEqualTo(52.dp)
        val before = close.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("equalizer_scroll").performTouchInput { swipeUp() }
        assertEquals(before, close.fetchSemanticsNode().boundsInRoot)
        close.performClick()
        assertEquals(1, exits)
    }
}
