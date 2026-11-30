package com.example

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.example.playback.AudioEffectsState
import com.example.playback.SmartEqStatus
import com.example.ui.components.EqualizerPage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-port")
class AiToolsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun equalizerPageHidesSmartAutoEqUntilAvailableAndLocksManualControlsWhenOn() {
        val available = mutableStateOf(false)
        val active = mutableStateOf(false)
        var exits = 0
        compose.setContent { MaterialTheme {
            EqualizerPage(AudioEffectsState(isEnabled = true, smartAdjustActive = active.value),
                {}, {}, { _, _ -> }, {}, {}, {}, { exits++ },
                onSmartAutoEqChanged = if (available.value) ({ active.value = it }) else null,
                smartStatus = if (active.value) SmartEqStatus.APPLIED else SmartEqStatus.OFF)
        } }
        compose.onNodeWithTag("equalizer_page").assertIsDisplayed()
        compose.onNodeWithTag("smart_auto_eq_switch").assertDoesNotExist()
        compose.onNodeWithTag("equalizer_back").assertDoesNotExist()
        compose.onNodeWithTag("equalizer_master_switch").assertIsEnabled()
        compose.runOnIdle { available.value = true }
        compose.onNodeWithText("Smart Auto EQ").assertIsDisplayed()
        val toggle = compose.onNodeWithTag("smart_auto_eq_switch").assertIsOff()
        toggle.performClick()
        toggle.assertIsOn()
        compose.onNodeWithTag("equalizer_master_switch").assertIsNotEnabled()
        compose.onNodeWithTag("equalizer_reset_button").assertIsNotEnabled()
        toggle.performClick()
        compose.onNodeWithTag("equalizer_master_switch").assertIsEnabled()
        val close = compose.onNodeWithTag("equalizer_apply_close").assertIsDisplayed().assertHeightIsEqualTo(52.dp)
        val before = close.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("equalizer_scroll").performTouchInput { swipeUp() }
        assertEquals(before, close.fetchSemanticsNode().boundsInRoot)
        close.performClick()
        assertEquals(1, exits)
    }
}
