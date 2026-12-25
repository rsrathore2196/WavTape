package com.example.assistant

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.LinkAnnotation
import androidx.test.core.app.ApplicationProvider
import com.example.connections.AssistantConnection
import com.example.connections.ConnectionStore
import com.example.ui.screens.settings.AssistantLegalLinks
import com.example.ui.screens.settings.WavTapeAiSettings
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistantSettingsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun configurationLinksPointToSeparateReadableDocuments() {
        compose.setContent { MaterialTheme { AssistantLegalLinks() } }
        val text = compose.onNodeWithTag("assistant_legal_links").fetchSemanticsNode().config[SemanticsProperties.Text].single()
        val documents = text.getLinkAnnotations(0, text.length).associate { range ->
            text.text.substring(range.start, range.end) to (range.item as LinkAnnotation.Url).url
        }
        val base = "https://github.com/rsrathore2196/WavTape/blob/main/docs/"
        assertEquals(mapOf("User Agreement" to "${base}user-agreement.md", "Privacy Policy" to "${base}privacy-policy.md"), documents)
    }

    @Test fun connectionShowsTheServingModelOnlyForItsOwnRevision() {
        val store = ConnectionStore.get(ApplicationProvider.getApplicationContext<Application>())
        val connection = AssistantConnection("key", "serving-model-test", enabled = true, verified = true)
        compose.setContent { MaterialTheme { WavTapeAiSettings(store, connection, ready = true) } }
        GeminiAssistant.recordModel("other-revision", "gemini-3.8-flash-001")
        compose.onNodeWithTag("assistant_connection_status", useUnmergedTree = true).assertTextEquals("Connected")
        GeminiAssistant.recordModel(connection.revision, "gemini-4-hydrogen-001")
        compose.onNodeWithTag("assistant_connection_status", useUnmergedTree = true)
            .assertTextEquals("Connected · gemini-4-hydrogen-001")
    }

    @Test fun recommendationSetupKeepsConnectionStatusAndEnableSwitch() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val store = ConnectionStore.get(context)
        val connection = AssistantConnection("key", "revision", enabled = true, verified = true)
        compose.setContent { MaterialTheme { WavTapeAiSettings(store, connection, ready = true) } }
        compose.onNodeWithTag("assistant_connection_status", useUnmergedTree = true).assertTextEquals("Connected")
        compose.onNodeWithTag("assistant_enable").assertIsEnabled().assertIsOn()
        compose.onNodeWithTag("assistant_wake_word").assertDoesNotExist()
        compose.onNodeWithTag("assistant_volume_shortcut").assertDoesNotExist()
        compose.onNodeWithTag("assistant_voice_male").assertDoesNotExist()
        compose.onNodeWithText("Download speech packs").assertDoesNotExist()
        compose.onNodeWithTag("connection_card_wavtapeai").performClick()
        compose.onNodeWithTag("assistant_key").assertExists()
        compose.onNodeWithTag("assistant_legal_links").assertExists()
        val notice = context.getString(com.example.R.string.assistant_connection_notice)
        org.junit.Assert.assertTrue("Expected compact 2-3 line notice, was ${notice.length} chars", notice.length <= 180)
        compose.onNodeWithText(notice).assertExists()
    }
}
