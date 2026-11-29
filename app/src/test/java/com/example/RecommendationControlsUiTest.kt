package com.example

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.connections.RecommendationProvider
import com.example.ui.screens.settings.RecommendationProviderDialog
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RecommendationControlsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun spotifyChoiceEnablesWhenTheAccountConnects() {
        val connected = mutableStateOf(false)
        var selected = RecommendationProvider.YOUTUBE_MUSIC
        compose.setContent {
            MaterialTheme {
                RecommendationProviderDialog(selected, connected.value, {}, { selected = it })
            }
        }
        compose.onNodeWithText("YouTube Music").assertIsEnabled()
        compose.onNodeWithText("Spotify").assertIsNotEnabled()
        compose.runOnIdle { connected.value = true }
        compose.onNodeWithText("Spotify").assertIsEnabled().performClick()
        assertEquals(RecommendationProvider.SPOTIFY, selected)
    }
}
