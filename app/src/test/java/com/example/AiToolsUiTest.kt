package com.example

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.example.assistant.ListeningOverview
import com.example.assistant.ListeningOverviewResult
import com.example.data.local.ListeningPeriod
import com.example.data.repository.ListeningSummary
import com.example.playback.AudioEffectsState
import com.example.playback.SmartEqStatus
import com.example.ui.components.EqualizerPage
import com.example.ui.screens.ListeningOverviewDialog
import com.example.ui.screens.ListeningStatsContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-port")
class AiToolsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun historicOverviewAppearsBelowShareAndKeepsItsCloseButtonVisible() {
        val available = mutableStateOf(false)
        val showing = mutableStateOf(false)
        val summary = ListeningSummary(120_000, 2, emptyList(), emptyList())
        compose.setContent { MaterialTheme {
            ListeningStatsContent(summary, ListeningPeriod.WEEKLY, {}, {}, { _, _ -> }, {},
                onOverview = if (available.value) ({ showing.value = true }) else null)
            if (showing.value) ListeningOverviewDialog(load = {
                ListeningOverviewResult.Ready(ListeningOverview("Calm music. ".repeat(65), "Monthly listening patterns.",
                    "The selected songs have a mellow sound.", "Listening energy varied."))
            }, onDismiss = { showing.value = false }, available = available.value)
        } }
        compose.onNodeWithTag("historic_overview_button").assertDoesNotExist()
        compose.runOnIdle { available.value = true }
        val stats = compose.onNodeWithTag("listening_stats_page")
        stats.performScrollToKey("historic_overview")
        val share = compose.onNodeWithTag("share_listening_stats").fetchSemanticsNode().boundsInRoot
        val overview = compose.onNodeWithTag("historic_overview_button").assertIsDisplayed()
        assertTrue(share.bottom <= overview.fetchSemanticsNode().boundsInRoot.top)
        overview.performClick()
        compose.onNode(hasText("Historic Overview") and hasAnyAncestor(hasTestTag("historic_overview_dialog")))
            .assertIsDisplayed()
        val close = compose.onNodeWithTag("historic_overview_close").assertIsDisplayed()
        val before = close.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("historic_overview_scroll").performTouchInput { swipeUp() }
        assertEquals(before, close.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { available.value = false }
        compose.onNodeWithTag("historic_overview_button").assertDoesNotExist()
        compose.onNodeWithText("WavTape Ai couldn’t load an overview. Close this window and try again.")
            .assertIsDisplayed()
        close.performClick()
        compose.onNodeWithTag("historic_overview_dialog").assertDoesNotExist()
    }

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
