package com.example.echo

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.example.connections.AssistantConnection
import com.example.connections.ConnectionState
import com.example.connections.ConnectionStore
import com.example.playback.PlaybackManager
import kotlinx.coroutines.flow.MutableStateFlow
import com.example.ui.components.HomeAppHeader
import com.example.ui.components.LocalVisualEffectsActive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h780dp-port")
class EchoHomeUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun verifiedAiShowsEchoImmediatelyBeforeTheMatchingSettingsControl() {
        val connected = AssistantConnection("fixture-key", "revision", enabled = true, verified = true)
        val config = mutableStateOf(connected.copy(verified = false))
        var opens = 0
        compose.setContent {
            MaterialTheme {
                HomeAppHeader(onOpenSettings = {}, onOpenEcho = if (config.value.available) ({ opens++ }) else null)
            }
        }
        val echo = compose.onNodeWithTag("top_echo_button")
        val settings = compose.onNodeWithTag("top_settings_button")
        echo.assertDoesNotExist()
        settings.assertIsDisplayed().assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
        compose.runOnIdle { config.value = connected }
        echo.assertIsDisplayed().assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp).performClick()
        compose.runOnIdle {
            assertEquals(1, opens)
            config.value = connected.copy(enabled = false)
        }
        echo.assertDoesNotExist()
        settings.assertIsDisplayed()
    }

    @Test fun modalHistoryPermissionGuidanceAndConfigurationRevocationUseTheLiveSession() {
        val activity = compose.activity
        val valid = AssistantConnection("fixture-key", "revision", enabled = true, verified = true)
        val store = ConnectionStore.get(activity)
        // The fixture only publishes account state. It never stores or submits a credential.
        @Suppress("UNCHECKED_CAST")
        val accounts = ConnectionStore::class.java.getDeclaredField("_state").apply { isAccessible = true }
            .get(store) as MutableStateFlow<ConnectionState>
        val previous = accounts.value
        accounts.value = previous.copy(assistant = valid)
        val playback = PlaybackManager(activity.applicationContext)
        try {
            val session = EchoSession(activity, activity.lifecycle, activity.lifecycleScope, playback)
            compose.setContent {
                MaterialTheme {
                    val available by session.availability.collectAsStateWithLifecycle(initialValue = null)
                    val state by session.state.collectAsStateWithLifecycle()
                    HomeAppHeader(onOpenSettings = {}, onOpenEcho = if (available == null) null else session::open)
                    if (available != null && state.open) {
                        // Give Espresso a stable frame while it exercises modal interactions.
                        CompositionLocalProvider(LocalVisualEffectsActive provides false) {
                            EchoDialog(session, state, {}, {}, {})
                        }
                    }
                }
            }
            compose.onNodeWithTag("top_echo_button").performClick()
            compose.onNodeWithTag("echo_dialog").assertIsDisplayed()
            compose.onNodeWithText("Tap to listen").assertIsDisplayed()
            compose.onNodeWithText("Try Google Sound Search").assertDoesNotExist()
            compose.onNodeWithContentDescription("Echo history").performClick()
            compose.onNodeWithText("Confirmed tracks will appear here.").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithTag("echo_orb").performClick()
            compose.waitUntil(3_000) { compose.onAllNodes(
                androidx.compose.ui.test.hasText("Listen with Echo")).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Cancel", ignoreCase = true).performClick()
            compose.runOnIdle { session.listeningPermissionDenied(true) }
            compose.onNodeWithText("Open Android settings").assertIsDisplayed()
            compose.runOnIdle { accounts.value = previous.copy(assistant = valid.copy(verified = false)) }
            compose.onNodeWithTag("echo_dialog").assertDoesNotExist()
            compose.onNodeWithTag("top_echo_button").assertDoesNotExist()
            compose.runOnIdle { assertFalse(session.state.value.open) }
        } finally {
            accounts.value = previous
            compose.runOnIdle { playback.release() }
        }
    }
}
