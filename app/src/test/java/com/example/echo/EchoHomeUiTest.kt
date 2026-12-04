package com.example.echo

import android.Manifest
import android.app.Application
import android.media.AudioRecord
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.playback.PlaybackManager
import com.example.ui.components.HomeAppHeader
import com.example.ui.components.LocalVisualEffectsActive
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import java.io.File
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h780dp-port")
class EchoHomeUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun echoIsAlwaysAvailableBesideTheMatchingSettingsControl() {
        var opens = 0
        compose.setContent {
            MaterialTheme { HomeAppHeader(onOpenSettings = {}, onOpenEcho = { opens++ }) }
        }
        compose.onNodeWithTag("top_settings_button").assertIsDisplayed().assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
        compose.onNodeWithTag("top_echo_button").assertIsDisplayed().assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
            .performClick()
        compose.runOnIdle { assertEquals(1, opens) }
    }

    @Test fun openingEchoRequestsConsentWithoutAnOrbTapAndKeepsHistoryAndPermissionGuidance() {
        val activity = compose.activity
        File(activity.noBackupFilesDir, "echo-consent").delete()
        val playback = PlaybackManager(activity.applicationContext)
        try {
            val session = EchoSession(activity, activity.lifecycle, activity.lifecycleScope, playback)
            show(session)
            compose.onNodeWithTag("top_echo_button").performClick()
            compose.onNodeWithText("Listen with Echo").assertIsDisplayed()
            compose.onNodeWithText("Cancel", ignoreCase = true).performClick()
            compose.onNodeWithTag("echo_dialog").assertIsDisplayed()
            compose.onNodeWithText("Try Google Sound Search").assertDoesNotExist()
            compose.onNodeWithText("Song result").assertDoesNotExist()
            compose.onNodeWithContentDescription("Echo history").performClick()
            compose.onNodeWithText("Confirmed tracks will appear here.").assertIsDisplayed()
            compose.onNodeWithContentDescription("Back").performClick()
            compose.runOnIdle { session.listeningPermissionDenied(true) }
            compose.onNodeWithText("Open Android settings").assertIsDisplayed()
            compose.onNodeWithContentDescription("Close Echo").performClick()
            compose.runOnIdle { assertFalse(session.state.value.open) }
        } finally {
            compose.runOnIdle { playback.release() }
        }
    }

    @Test fun reopeningWithConsentAndPermissionStartsCaptureAndInterruptionReleasesIt() {
        val activity = compose.activity
        shadowOf(activity.application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        runBlocking { EchoStorage(activity).saveConsent() }
        val recorder = AtomicReference<AudioRecord?>()
        ShadowAudioRecord.setSourceProvider { record ->
            recorder.set(record)
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(samples: ShortArray, offset: Int, size: Int, blocking: Boolean) = 0
            }
        }
        val playback = PlaybackManager(activity.applicationContext)
        try {
            val session = EchoSession(activity, activity.lifecycle, activity.lifecycleScope, playback)
            show(session)
            compose.onNodeWithTag("top_echo_button").performClick()
            compose.onNodeWithText("Listening…").assertIsDisplayed()
            compose.waitUntil(1_200) { recorder.get() != null }
            compose.runOnIdle { session.interrupt() }
            compose.waitUntil(2_000) { recorder.get()?.state == AudioRecord.STATE_UNINITIALIZED }
            compose.onNodeWithText("Listening was interrupted. Tap to try again.").assertIsDisplayed()
        } finally {
            ShadowAudioRecord.clearSource()
            compose.runOnIdle { playback.release() }
        }
    }

    private fun show(session: EchoSession) {
        compose.setContent {
            MaterialTheme {
                val state by session.state.collectAsStateWithLifecycle()
                HomeAppHeader(onOpenSettings = {}, onOpenEcho = session::open)
                if (state.open) CompositionLocalProvider(LocalVisualEffectsActive provides false) {
                    EchoDialog(session, state, {}, {}, {})
                }
            }
        }
    }
}
