package com.example

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.connections.RecommendationProvider
import com.example.ui.screens.settings.RecommendationProviderDialog
import com.example.ui.screens.settings.RecommendationProviderRow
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

    @Test fun providerRowChangesItsBrandAndRemainsClickable() {
        val provider = mutableStateOf(RecommendationProvider.YOUTUBE_MUSIC)
        var clicks = 0
        compose.setContent {
            MaterialTheme {
                RecommendationProviderRow(provider.value, enabled = true, onClick = { clicks++ })
            }
        }
        compose.onNodeWithTag("recommendation_provider_icon_youtube", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("YouTube Music").assertExists()
        compose.onNodeWithTag("recommendation_provider").performClick()
        compose.runOnIdle { provider.value = RecommendationProvider.SPOTIFY }
        compose.onNodeWithTag("recommendation_provider_icon_youtube", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("recommendation_provider_icon_spotify", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Spotify").assertExists()
        compose.onNodeWithTag("recommendation_provider").performClick()
        compose.runOnIdle { assertEquals(2, clicks) }
    }

    @Test fun assistantChoiceRequiresAnEnabledConnectionEvenWithoutSpotify() {
        val enabled = mutableStateOf(false)
        var selected = RecommendationProvider.YOUTUBE_MUSIC
        compose.setContent {
            MaterialTheme {
                RecommendationProviderDialog(selected, spotifyConnected = false, onDismiss = {},
                    onSelect = { selected = it }, assistantAvailable = enabled.value)
            }
        }
        compose.onNodeWithText("WavTape Ai").assertIsNotEnabled()
        compose.runOnIdle { enabled.value = true }
        compose.onNodeWithText("WavTape Ai").assertIsEnabled().performClick()
        assertEquals(RecommendationProvider.WAVTAPE_AI, selected)
        compose.onNodeWithText("Spotify").assertIsNotEnabled()
    }
}
