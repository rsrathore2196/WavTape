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
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil.request.ImageRequest
import com.example.data.local.OtherSettingsPreferences
import com.example.data.local.PlayerScreenStyle
import com.example.data.model.LyricLine
import com.example.data.model.MusicTrack
import com.example.data.model.TrackLyrics
import com.example.playback.PlayerUiState
import com.example.playback.RepeatMode
import com.example.ui.components.ExpandedPlayerScreen
import com.example.ui.components.PlayerOptionsMenu
import com.example.ui.components.PlayerScreenStyleDialog
import com.example.ui.components.PlayerStyleSelectorHost
import com.example.ui.components.PosterPlayerLayout
import com.example.ui.components.TurntablePlayerLayout
import com.example.ui.components.playerStyleHoldGesture
import com.example.ui.components.rememberPlayerStyleSelectorState
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LocalAppColors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class, qualifiers = "w411dp-h891dp-port")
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

    @Before
    fun resetStyleBefore() {
        OtherSettingsPreferences.setPlayerScreenStyle(context, PlayerScreenStyle.DEFAULT)
    }

    @After
    fun resetStyleAfter() {
        OtherSettingsPreferences.setPlayerScreenStyle(context, PlayerScreenStyle.DEFAULT)
        com.example.playback.AudioSignalPath.reset()
        val instance = com.example.playback.NetworkQualityMonitor::class.java.getDeclaredField("instance").apply { isAccessible = true }
        (instance.get(null) as? com.example.playback.NetworkQualityMonitor)?.let {
            (com.example.playback.NetworkQualityMonitor::class.java.getDeclaredField("scope").apply { isAccessible = true }
                .get(it) as kotlinx.coroutines.CoroutineScope).coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
        instance.set(null, null)
    }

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
    fun turntableLayoutRendersMetadataLyricsAndHandlesControlsAndPreviewTap() {
        var toggledPlay = false
        var skippedNext = false
        var skippedPrev = false
        var favorited = false
        var menuOpened = false
        var lyricsOpened = false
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
                        isScreenVisible = false,
                        onOpenLyricsPreview = { lyricsOpened = true }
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
        compose.onNodeWithTag("turntable_lyric_peek").performClick()

        assertTrue(toggledPlay)
        assertTrue(skippedNext)
        assertTrue(skippedPrev)
        assertTrue(favorited)
        assertTrue(menuOpened)
        assertTrue(lyricsOpened)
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
                        isScreenVisible = false,
                        onToggleRomanize = {},
                        onToggleTranslate = {}
                    )
                }
            }
        }

        compose.onNodeWithTag("poster_lyrics_fallback").assertIsDisplayed()
        compose.onNodeWithText("Load lyrics").assertIsDisplayed().performClick()
        compose.onNodeWithTag("lyrics_romanize_button").assertIsNotEnabled()
        compose.onNodeWithTag("lyrics_translate_button").assertIsNotEnabled()
        assertTrue(retried)
    }

    @Test
    fun posterTransformControlsInvokeCallbacksWhenLyricsAvailable() {
        var romanizeTaps = 0
        var translateTaps = 0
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
                        lyrics = sampleLyrics,
                        lyricsOffsetMs = 0,
                        playbackPositionFlow = null,
                        currentPositionProvider = { 5_000L },
                        trackDurationProvider = { 210_000L },
                        showRomanization = true,
                        showTranslation = false,
                        onRetryLyrics = {},
                        onPlayPause = {},
                        onSeekTo = {},
                        onSkipNext = {},
                        onSkipPrevious = {},
                        onToggleFavorite = {},
                        onOpenMenu = {},
                        menuContent = {},
                        isScreenVisible = false,
                        onToggleRomanize = { romanizeTaps++ },
                        onToggleTranslate = { translateTaps++ }
                    )
                }
            }
        }

        compose.onNodeWithTag("lyrics_romanize_button").assertIsEnabled().performClick()
        compose.onNodeWithTag("lyrics_translate_button").assertIsEnabled().performClick()
        assertEquals(1, romanizeTaps)
        assertEquals(1, translateTaps)
    }

    @Test
    fun optionsMenuExposesQueueShuffleRepeatOutputAndLyricsActions() {
        var openQueueCount = 0
        var addToQueueCount = 0
        var shuffleCount = 0
        var repeatCount = 0
        var audioOutputCount = 0
        var openLyricsCount = 0
        var shuffleState by mutableStateOf(false)
        var repeatState by mutableStateOf(RepeatMode.OFF)
        var expanded by mutableStateOf(true)

        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                    PlayerOptionsMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        track = sampleTrack,
                        onOpenQueue = { openQueueCount++ },
                        onAddToQueue = { addToQueueCount++ },
                        onAddToPlaylist = {},
                        onOpenEqualizer = {},
                        onOpenSleepTimer = {},
                        isShuffle = shuffleState,
                        repeatMode = repeatState,
                        onToggleShuffle = {
                            shuffleCount++
                            shuffleState = !shuffleState
                        },
                        onToggleRepeat = {
                            repeatCount++
                            repeatState = if (repeatState == RepeatMode.OFF) RepeatMode.ALL else RepeatMode.ONE
                        },
                        onOpenAudioOutput = { audioOutputCount++ },
                        onOpenLyrics = { openLyricsCount++ }
                    )
                }
            }
        }

        compose.onNodeWithTag("player_option_shuffle").performClick()
        compose.onNodeWithTag("player_option_repeat").performClick()
        assertEquals(1, shuffleCount)
        assertEquals(1, repeatCount)
        assertTrue(shuffleState)
        assertEquals(RepeatMode.ALL, repeatState)

        compose.onNodeWithTag("player_option_open_queue").performClick()
        assertEquals(1, openQueueCount)
        assertEquals(0, addToQueueCount)

        compose.runOnIdle { expanded = true }
        compose.onNodeWithTag("player_option_audio_output").performClick()
        assertEquals(1, audioOutputCount)

        compose.runOnIdle { expanded = true }
        compose.onNodeWithTag("player_option_open_lyrics").performClick()
        assertEquals(1, openLyricsCount)
    }

    @Test
    fun expandedPlayerTurntableOpensLyricsOverlayAndConnectsMenuActions() {
        OtherSettingsPreferences.setPlayerScreenStyle(context, PlayerScreenStyle.TURNTABLE)
        var shuffleToggled = false
        var repeatToggled = false
        var queueOpened = false
        var equalizerOpened = false
        var jamOpened = false

        compose.mainClock.autoAdvance = false
        fun settle() {
            repeat(2) {
                compose.mainClock.advanceTimeBy(350L)
                compose.waitForIdle()
            }
        }

        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalAppColors provides DarkAppColors,
                    com.example.ui.components.LocalLiquidGlassProfile provides com.example.performance.LiquidGlassProfile.PERFORMANCE
                ) {
                    ExpandedPlayerScreen(
                        uiState = PlayerUiState(currentTrack = sampleTrack, isPlaying = false),
                        onMinimize = {},
                        onPlayPause = {},
                        onSeekTo = {},
                        onSkipNext = {},
                        onSkipPrevious = {},
                        onToggleShuffle = { shuffleToggled = true },
                        onToggleRepeat = { repeatToggled = true },
                        onToggleFavorite = {},
                        onOpenQueue = { queueOpened = true },
                        onOpenEqualizer = { equalizerOpened = true },
                        onOpenJam = { jamOpened = true },
                        onAddToPlaylist = {},
                        lyrics = sampleLyrics,
                        isScreenVisible = true
                    )
                }
            }
        }
        settle()

        // Tapping Turntable lyric peek opens WavTape's synced lyrics overlay.
        compose.onNodeWithTag("turntable_lyric_peek").performClick()
        settle()
        compose.onNodeWithTag("turntable_lyrics_overlay", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("turntable_synced_lyrics", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("turntable_lyrics_close").performClick()
        settle()
        compose.onNodeWithTag("turntable_lyrics_overlay", useUnmergedTree = true).assertDoesNotExist()

        // Options menu reaches shuffle, repeat, and queue.
        compose.onNodeWithTag("turntable_options_button").performClick()
        settle()
        compose.onNodeWithTag("player_option_shuffle").performClick()
        compose.onNodeWithTag("player_option_repeat").performClick()
        compose.onNodeWithTag("player_option_open_queue").performClick()
        settle()
        assertTrue(shuffleToggled)
        assertTrue(repeatToggled)
        assertTrue(queueOpened)

        // Equalizer & Jam remain accessible.
        compose.onNodeWithTag("turntable_options_button").performClick()
        settle()
        compose.onNodeWithText("Equalizer").performClick()
        settle()
        assertTrue(equalizerOpened)

        compose.onNodeWithTag("turntable_options_button").performClick()
        settle()
        compose.onNodeWithText("Listen Together").performClick()
        settle()
        assertTrue(jamOpened)
    }

    @Test
    fun expandedPlayerPosterShowsTransformControlsAndPreservesState() {
        OtherSettingsPreferences.setPlayerScreenStyle(context, PlayerScreenStyle.POSTER)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalAppColors provides DarkAppColors,
                    com.example.ui.components.LocalLiquidGlassProfile provides com.example.performance.LiquidGlassProfile.PERFORMANCE
                ) {
                    ExpandedPlayerScreen(
                        uiState = PlayerUiState(currentTrack = sampleTrack, isPlaying = false),
                        onMinimize = {},
                        onPlayPause = {},
                        onSeekTo = {},
                        onSkipNext = {},
                        onSkipPrevious = {},
                        onToggleShuffle = {},
                        onToggleRepeat = {},
                        onToggleFavorite = {},
                        onOpenQueue = {},
                        onAddToPlaylist = {},
                        lyrics = sampleLyrics,
                        isScreenVisible = true
                    )
                }
            }
        }

        compose.onNodeWithTag("lyrics_romanize_button").assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithTag("lyrics_translate_button").assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun holdGestureRespectsInteractiveChildrenSlopAndMultiTouch() {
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

        // Horizontal drag past slop must NOT trigger hold selector.
        compose.onNodeWithTag("hold_host").performTouchInput {
            down(Offset(20f, 20f))
            moveBy(Offset(120f, 0f))
            advanceEventTime(700L)
            up()
        }
        assertEquals(0, triggeredCount)

        // Vertical swipe-down past slop must NOT trigger hold selector.
        compose.onNodeWithTag("hold_host").performTouchInput {
            down(Offset(20f, 20f))
            moveBy(Offset(0f, 150f))
            advanceEventTime(700L)
            up()
        }
        assertEquals(0, triggeredCount)

        // Multi-pointer gesture must NOT trigger hold selector.
        compose.onNodeWithTag("hold_host").performTouchInput {
            down(0, Offset(20f, 20f))
            down(1, Offset(80f, 20f))
            advanceEventTime(700L)
            up(0)
            up(1)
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
    fun styleSelectorSwipesSelectsTurntableAndPosterAndCancelPreservesChoice() {
        var current by mutableStateOf(OtherSettingsPreferences.playerExperienceSettings(context).playerStyle)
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
                        onSelectStyle = {
                            current = it
                            OtherSettingsPreferences.setPlayerScreenStyle(context, it)
                        }
                    ) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .testTag("live_player_slot_${current.storageKey}")
                                .clickable { state.open(current) }
                        )
                    }
                }
            }
        }

        // Open selector, swipe left to Turntable, and apply.
        compose.onNodeWithTag("live_player_slot_default").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("player_style_selector_overlay").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithTag("player_style_selector_apply").performClick()
        compose.waitForIdle()

        assertEquals(PlayerScreenStyle.TURNTABLE, current)
        assertEquals(PlayerScreenStyle.TURNTABLE, OtherSettingsPreferences.playerExperienceSettings(context).playerStyle)
        compose.onNodeWithTag("live_player_slot_turntable").assertIsDisplayed()

        // Re-open, swipe left to Poster, and apply.
        compose.onNodeWithTag("live_player_slot_turntable").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("player_style_selector_overlay").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.onNodeWithTag("player_style_selector_apply").performClick()
        compose.waitForIdle()

        assertEquals(PlayerScreenStyle.POSTER, current)
        assertEquals(PlayerScreenStyle.POSTER, OtherSettingsPreferences.playerExperienceSettings(context).playerStyle)
        compose.onNodeWithTag("live_player_slot_poster").assertIsDisplayed()

        // Re-open, swipe right, then cancel — choice must stay Poster.
        compose.onNodeWithTag("live_player_slot_poster").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("player_style_selector_overlay").performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.onNodeWithTag("player_style_selector_close").performClick()
        compose.waitForIdle()

        assertEquals(PlayerScreenStyle.POSTER, current)
        assertEquals(PlayerScreenStyle.POSTER, OtherSettingsPreferences.playerExperienceSettings(context).playerStyle)
        assertFalse(current == PlayerScreenStyle.DEFAULT)
    }
}
