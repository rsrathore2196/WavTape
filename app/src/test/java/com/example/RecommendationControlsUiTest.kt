package com.example

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.connections.RecommendationProvider
import com.example.ui.screens.settings.RecommendationProviderDialog
import com.example.ui.screens.settings.RecommendationProviderRow
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LocalAppColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.roundToInt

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

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @OptIn(ExperimentalComposeUiApi::class)
    fun dialogOutlineFollowsTheSelectedProvider() {
        val selected = mutableStateOf(RecommendationProvider.YOUTUBE_MUSIC)
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalAppColors provides DarkAppColors.copy(scaffoldBackground = Color.Black)) {
                RecommendationProviderDialog(selected.value, spotifyConnected = true, onDismiss = {},
                    onSelect = { selected.value = it }, assistantAvailable = true)
            }
        } }
        fun outlinePixel(): Color {
            val node = compose.onNodeWithTag("recommendation_provider_dialog").fetchSemanticsNode()
            return compose.runOnIdle {
                val view = (node.root as ViewRootForTest).view
                val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                try {
                    view.draw(Canvas(image))
                    Color(image.getPixel(node.boundsInRoot.center.x.roundToInt(), node.boundsInRoot.top.roundToInt()))
                } finally { image.recycle() }
            }
        }
        val youtube = outlinePixel()
        assertTrue("YouTube Music uses its red outline", youtube.red > maxOf(youtube.green, youtube.blue))
        compose.onNodeWithText("Spotify").performClick().assertIsSelected()
        val spotify = outlinePixel()
        assertTrue("Spotify uses its green outline, got $spotify", spotify.green > maxOf(spotify.red, spotify.blue))
        compose.onNodeWithText("WavTape Ai").performClick().assertIsSelected()
        val assistant = outlinePixel()
        assertTrue("WavTape AI uses its blue outline", assistant.blue > maxOf(assistant.red, assistant.green))
    }
}
