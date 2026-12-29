package com.example

import android.app.Application
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil.request.ImageRequest
import com.example.data.local.PlayerScreenStyle
import com.example.data.model.LyricLine
import com.example.data.model.MusicTrack
import com.example.data.model.TrackLyrics
import com.example.playback.PlayerUiState
import com.example.ui.components.PlayerScreenStyleDialog
import com.example.ui.components.PlayerStyleSelectorHost
import com.example.ui.components.PosterPlayerLayout
import com.example.ui.components.TurntablePlayerLayout
import com.example.ui.components.playerStyleHoldGesture
import com.example.ui.components.rememberPlayerStyleSelectorState
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LocalAppColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerScreenStyleUiTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val sampleTrack = MusicTrack(
        id = "style-track-1",
        title = "Midnight Groove",
        artist = "Sample Artist",
        album = "Analog Nights",
        durationMs = 210_000L,
        coverUrl = "",
        audioUrl = "https://example.com/audio"
    )
    private val sampleLyrics = TrackLyrics(
        trackId = sampleTrack.id,
        title = sampleTrack.title,
        artist = sampleTrack.artist,
        provider = "LrcLib",
        isSynced = true,
        lines = listOf(
            LyricLine(timestampMs = 0L, text = "First warm lyric line"),
            LyricLine(timestampMs = 15_000L, text = "Second glowing lyric line")
        )
    )

    @Test
    fun styleDialogShowsThreeChoicesAndAppliesSelection() {
        var selected: PlayerScreenStyle? = null
        var dismissed = false
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                    PlayerScreenStyleDialog(
                        currentStyle = PlayerScreenStyle.DEFAULT,
                        onSelectStyle = { selected = it },
                        onDismiss = { dismissed = true }
                    )
                }
            }
        }
        compose.onNodeWithTag("player_screen_style_dialog").assertIsDisplayed()
        compose.onNodeWithText("WavTape (Default)").assertIsDisplayed()
        compose.onNodeWithText("Turntable").assertIsDisplayed()
        compose.onNodeWithText("Poster").assertIsDisplayed()

        compose.onNodeWithTag("player_style_option_turntable").performClick()
        assertEquals(PlayerScreenStyle.TURNTABLE, selected)
        assertTrue(dismissed)
    }

    @Test
    fun turntableLayoutRendersMetadataLyricsAndHandlesControls() {
        var toggledPlay = false
        var skippedNext = false
        var skippedPrev = false
        var favorited = false
        var menuOpened = false
        val request = ImageRequest.Builder(context).data(null).build()

        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                    TurntablePlayerLayout(
                        track = sampleTrack,
                        uiState = PlayerUiState(currentTrack = sampleTrack, isPlaying = false, isFavorite = false),
                        artworkRequest = request,
                        displayedQuality = "FLAC 24-bit",
                        artistLabel = "Sample Artist",
                        topColor = remember { mutableStateOf(Color(0xFF3A2D24)) },
                        bottomColor = remember { mutableStateOf(Color(0xFF141216)) },
                        lyrics = sampleLyrics,
                        lyricsOffsetMs = 0,
                        currentPositionProvider = { 16_000L },
                        trackDurationProvider = { 210_000L },
                        onPlayPause = { toggledPlay = true },
                        onSeekTo = {},
                        onSkipNext = { skippedNext = true },
                        onSkipPrevious = { skippedPrev = true },
                        onToggleFavorite = { favorited = true },
                        onOpenMenu = { menuOpened = true },
                        menuContent = {},
                        isScreenVisible = false
                    )
                }
            }
        }

        compose.onNodeWithText("Midnight Groove").assertIsDisplayed()
        compose.onNodeWithText("FLAC 24-bit").assertIsDisplayed()
        compose.onNodeWithText("Second glowing lyric line").assertIsDisplayed()

        compose.onNodeWithContentDescription("Play").performClick()
        compose.onNodeWithContentDescription("Next").performClick()
        compose.onNodeWithContentDescription("Previous").performClick()
        compose.onNodeWithContentDescription("Favorite").performClick()
        compose.onNodeWithContentDescription("Player options").performClick()

        assertTrue(toggledPlay)
        assertTrue(skippedNext)
        assertTrue(skippedPrev)
        assertTrue(favorited)
        assertTrue(menuOpened)
    }

    @Test
    fun posterLayoutFallsBackWhenLyricsUnavailableAndSupportsRetry() {
        var retried = false
        val request = ImageRequest.Builder(context).data(null).build()

        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                    PosterPlayerLayout(
                        track = sampleTrack,
                        uiState = PlayerUiState(currentTrack = sampleTrack, isPlaying = false),
                        artworkRequest = request,
                        artistLabel = "Sample Artist",
                        topColor = remember { mutableStateOf(Color(0xFF282032)) },
                        bottomColor = remember { mutableStateOf(Color(0xFF0E0E12)) },
                        accentColor = remember { mutableStateOf(Color(0xFF9C7AFF)) },
                        lyrics = null,
                        lyricsOffsetMs = 0,
                        playbackPositionFlow = null,
                        currentPositionProvider = { 5_000L },
                        trackDurationProvider = { 210_000L },
                        showRomanization = false,
                        showTranslation = false,
                        onRetryLyrics = { retried = true },
                        onPlayPause = {},
                        onSeekTo = {},
                        onSkipNext = {},
                        onSkipPrevious = {},
                        onToggleFavorite = {},
                        onOpenMenu = {},
                        menuContent = {},
                        isScreenVisible = false
                    )
                }
            }
        }

        compose.onNodeWithTag("poster_lyrics_fallback").assertIsDisplayed()
        compose.onNodeWithText("Load lyrics").assertIsDisplayed().performClick()
        assertTrue(retried)
    }

    @Test
    fun holdGestureRespectsInteractiveChildrenAndTouchSlop() {
        var triggeredCount = 0
        var childClicked = false

        compose.setContent {
            MaterialTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("hold_host")
                        .playerStyleHoldGesture(
                            enabled = { true },
                            onTrigger = { triggeredCount++ }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(100.dp)
                            .testTag("interactive_child")
                            .clickable { childClicked = true }
                    )
                }
            }
        }

        // Short tap on empty background must NOT trigger hold selector.
        compose.onNodeWithTag("hold_host").performTouchInput {
            down(Offset(20f, 20f))
            advanceEventTime(100L)
            up()
        }
        assertEquals(0, triggeredCount)

        // Dragging past slop must NOT trigger hold selector.
        compose.onNodeWithTag("hold_host").performTouchInput {
            down(Offset(20f, 20f))
            moveBy(Offset(120f, 0f))
            advanceEventTime(700L)
            up()
        }
        assertEquals(0, triggeredCount)

        // Holding on interactive child must NOT steal child press.
        compose.onNodeWithTag("interactive_child").performClick()
        assertTrue(childClicked)
        assertEquals(0, triggeredCount)

        // Holding steadily on empty background DOES trigger selector.
        compose.onNodeWithTag("hold_host").performTouchInput {
            down(Offset(20f, 20f))
            advanceEventTime(750L)
            up()
        }
        assertEquals(1, triggeredCount)
    }

    @Test
    fun styleSelectorHostAppliesChosenStyleAndCloses() {
        var current by mutableStateOf(PlayerScreenStyle.DEFAULT)
        var opened = false
        val request = ImageRequest.Builder(context).data(null).build()

        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                    val state = rememberPlayerStyleSelectorState(current)
                    PlayerStyleSelectorHost(
                        state = state,
                        activeStyle = current,
                        track = sampleTrack,
                        uiState = PlayerUiState(currentTrack = sampleTrack, isPlaying = false),
                        artworkRequest = request,
                        displayedQuality = "AAC 256",
                        artistLabel = "Sample Artist",
                        topColor = remember { mutableStateOf(Color(0xFF202030)) },
                        bottomColor = remember { mutableStateOf(Color(0xFF101016)) },
                        accentColor = remember { mutableStateOf(Color(0xFF7B61FF)) },
                        currentPositionProvider = { 0L },
                        trackDurationProvider = { 210_000L },
                        onSelectStyle = { current = it }
                    ) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .testTag("live_player_slot")
                                .clickable {
                                    opened = true
                                    state.open(current)
                                }
                        )
                    }
                }
            }
        }

        compose.onNodeWithTag("live_player_slot").performClick()
        compose.waitForIdle()
        assertTrue(opened)
        compose.onNodeWithTag("player_style_selector_overlay").assertIsDisplayed()
        compose.onNodeWithTag("player_style_selector_close").performClick()
        compose.waitForIdle()
        assertFalse(current != PlayerScreenStyle.DEFAULT)
    }
}
