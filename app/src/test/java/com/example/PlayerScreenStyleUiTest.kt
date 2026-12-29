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
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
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

    @Test
    fun turntableAndPosterExposeTrackCreditsAndNavigationCallbacks() {
        val richTrack = sampleTrack.copy(
            id = "credits-track-1",
            album = "Analog Nights",
            genre = "Indie Electronic",
            language = "English",
            year = "2026",
            isrc = "USWAV2600001",
            artistCredits = listOf(
                com.example.data.model.TrackArtistCredit(
                    name = "Sample Artist",
                    browseId = "UC1234567890123456789012",
                    verified = true
                )
            )
        )
        var openedAlbumByName: Pair<String, String?>? = null
        var openedGenre: String? = null
        var openedArtist: com.example.data.repository.CatalogArtist? = null

        compose.mainClock.autoAdvance = false
        fun settle() {
            repeat(2) {
                compose.mainClock.advanceTimeBy(350L)
                compose.waitForIdle()
            }
        }

        var style by mutableStateOf(PlayerScreenStyle.TURNTABLE)
        OtherSettingsPreferences.setPlayerScreenStyle(context, style)

        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalAppColors provides DarkAppColors,
                    com.example.ui.components.LocalLiquidGlassProfile provides com.example.performance.LiquidGlassProfile.PERFORMANCE
                ) {
                    ExpandedPlayerScreen(
                        uiState = PlayerUiState(currentTrack = richTrack, isPlaying = false),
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
                        onOpenArtist = { artist -> openedArtist = artist },
                        onOpenAlbumByName = { title, artist -> openedAlbumByName = title to artist },
                        onOpenGenre = { genre -> openedGenre = genre },
                        lyrics = sampleLyrics,
                        isScreenVisible = true
                    )
                }
            }
        }
        settle()

        // Turntable: open Track Credits dialog and verify metadata + album navigation.
        compose.onNodeWithTag("turntable_options_button").performClick()
        settle()
        compose.onNodeWithTag("player_option_credits").performClick()
        settle()
        compose.onNodeWithTag("alt_track_credits_dialog").assertIsDisplayed()
        compose.onNodeWithText("Analog Nights").assertIsDisplayed()
        compose.onNodeWithText("Indie Electronic").assertIsDisplayed()
        compose.onNodeWithText("English • 2026").assertIsDisplayed()
        compose.onNodeWithText("USWAV2600001").assertIsDisplayed()
        compose.onNodeWithTag("credits_album_value", useUnmergedTree = true).performClick()
        settle()
        assertEquals("Analog Nights" to "Sample Artist", openedAlbumByName)
        compose.onNodeWithTag("alt_track_credits_dialog").assertDoesNotExist()

        // Turntable: reopen credits and verify verified artist navigation + dialog dismissal.
        compose.onNodeWithTag("turntable_options_button").performClick()
        settle()
        compose.onNodeWithTag("player_option_credits").performClick()
        settle()
        compose.onNodeWithTag("credits_artists_value", useUnmergedTree = true).performTouchInput {
            click(percentOffset(0.5f, 0.5f))
        }
        settle()
        assertEquals("Sample Artist", openedArtist?.name)
        assertEquals("UC1234567890123456789012", openedArtist?.id)
        assertTrue(openedArtist?.verified == true)
        compose.onNodeWithTag("alt_track_credits_dialog").assertDoesNotExist()

        // Switch to Poster and verify Track Credits + artist + genre navigation + close button.
        openedArtist = null
        compose.runOnIdle {
            style = PlayerScreenStyle.POSTER
            OtherSettingsPreferences.setPlayerScreenStyle(context, PlayerScreenStyle.POSTER)
        }
        settle()
        compose.onNodeWithTag("poster_options_button").performClick()
        settle()
        compose.onNodeWithTag("player_option_credits").performClick()
        settle()
        compose.onNodeWithTag("alt_track_credits_dialog").assertIsDisplayed()
        compose.onNodeWithTag("credits_artists_value", useUnmergedTree = true).performTouchInput {
            click(percentOffset(0.5f, 0.5f))
        }
        settle()
        assertEquals("Sample Artist", openedArtist?.name)
        assertEquals("UC1234567890123456789012", openedArtist?.id)
        assertTrue(openedArtist?.verified == true)
        compose.onNodeWithTag("alt_track_credits_dialog").assertDoesNotExist()

        compose.onNodeWithTag("poster_options_button").performClick()
        settle()
        compose.onNodeWithTag("player_option_credits").performClick()
        settle()
        compose.onNodeWithTag("alt_track_credits_dialog").assertIsDisplayed()
        compose.onNodeWithTag("credits_genre_value", useUnmergedTree = true).performClick()
        settle()
        assertEquals("Indie Electronic", openedGenre)
        compose.onNodeWithTag("alt_track_credits_dialog").assertDoesNotExist()

        // Reopen and close via close button.
        compose.onNodeWithTag("poster_options_button").performClick()
        settle()
        compose.onNodeWithTag("player_option_credits").performClick()
        settle()
        compose.onNodeWithTag("alt_track_credits_close").performClick()
        settle()
        compose.onNodeWithTag("alt_track_credits_dialog").assertDoesNotExist()
    }

    @Test
    fun posterCreditsHandlesMissingOptionalMetadataSafely() {
        val bareTrack = MusicTrack(
            id = "bare-track-1",
            title = "Mystery Demo",
            artist = "",
            album = "",
            durationMs = 120_000L,
            coverUrl = "",
            audioUrl = "https://example.com/demo"
        )
        OtherSettingsPreferences.setPlayerScreenStyle(context, PlayerScreenStyle.POSTER)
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
                        uiState = PlayerUiState(currentTrack = bareTrack, isPlaying = false),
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
                        lyrics = null,
                        isScreenVisible = true
                    )
                }
            }
        }
        settle()

        compose.onNodeWithTag("poster_options_button").performClick()
        settle()
        compose.onNodeWithTag("player_option_credits").performClick()
        settle()
        compose.onNodeWithTag("alt_track_credits_dialog").assertIsDisplayed()
        compose.onNodeWithTag("alt_track_credits_close").performClick()
        settle()
        compose.onNodeWithTag("alt_track_credits_dialog").assertDoesNotExist()
    }

    @Test
    fun posterLyricsManagementAndAudioQualityBadgeWorkAcrossStates() {
        val request = ImageRequest.Builder(context).data(null).build()
        var quality by mutableStateOf("FLAC • 24-bit / 96 kHz")
        var lyricsState by mutableStateOf<TrackLyrics?>(sampleLyrics)
        var sizeClicks = 0
        var providerClicks = 0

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
                        lyrics = lyricsState,
                        lyricsOffsetMs = 0,
                        playbackPositionFlow = null,
                        currentPositionProvider = { 5_000L },
                        trackDurationProvider = { 210_000L },
                        showRomanization = false,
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
                        displayedQuality = quality,
                        lyricsProviderName = "LrcLib",
                        onToggleRomanize = {},
                        onToggleTranslate = {},
                        onOpenLyricsSize = { sizeClicks++ },
                        onOpenLyricsProvider = { providerClicks++ }
                    )
                }
            }
        }

        // Verified audio quality displays and updates dynamically.
        compose.onNodeWithTag("poster_quality_badge").assertIsDisplayed()
        compose.onNodeWithText("FLAC • 24-bit / 96 kHz").assertIsDisplayed()

        // Lyrics management controls work with lyrics present.
        compose.onNodeWithTag("player_lyrics_text_size_button").assertIsDisplayed().performClick()
        compose.onNodeWithTag("lyrics_provider_pill").assertIsDisplayed().performClick()
        assertEquals(1, sizeClicks)
        assertEquals(1, providerClicks)

        // Blank quality hides the badge; controls stay accessible when lyrics are unavailable.
        compose.runOnIdle {
            quality = ""
            lyricsState = null
        }
        compose.onNodeWithTag("poster_quality_badge").assertDoesNotExist()
        compose.onNodeWithTag("poster_lyrics_fallback").assertIsDisplayed()
        compose.onNodeWithTag("player_lyrics_text_size_button").assertIsDisplayed().performClick()
        compose.onNodeWithTag("lyrics_provider_pill").assertIsDisplayed().performClick()
        assertEquals(2, sizeClicks)
        assertEquals(2, providerClicks)

        // Very long quality label renders without crashing/overflow.
        val longLabel = "FLAC • 24-bit / 192 kHz Ultra High Resolution Studio Master Edition"
        compose.runOnIdle { quality = longLabel }
        compose.onNodeWithTag("poster_quality_badge").assertIsDisplayed()
        compose.onNodeWithText(longLabel).assertIsDisplayed()
    }

    @Test
    fun turntableTonearmAndVinylHoldsBlockSelectorWhileBackgroundHoldAndSeekStillWork() {
        val request = ImageRequest.Builder(context).data(null).build()
        var holdTriggered = 0
        var lastSeekMs = -1L
        var durationMs by mutableStateOf(210_000L)

        compose.setContent {
            MaterialTheme {
                val holdGuard = remember { com.example.ui.components.PlayerHoldGuard() }
                CompositionLocalProvider(
                    LocalAppColors provides DarkAppColors,
                    com.example.ui.components.LocalPlayerHoldGuard provides holdGuard
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("turntable_hold_host")
                            .playerStyleHoldGesture(
                                enabled = { true },
                                onTrigger = { holdTriggered++ }
                            )
                    ) {
                        TurntablePlayerLayout(
                            track = sampleTrack,
                            uiState = PlayerUiState(currentTrack = sampleTrack, isPlaying = false),
                            artworkRequest = request,
                            displayedQuality = "AAC 256",
                            artistLabel = "Sample Artist",
                            topColor = remember { mutableStateOf(Color(0xFF3A2D24)) },
                            bottomColor = remember { mutableStateOf(Color(0xFF141216)) },
                            lyrics = sampleLyrics,
                            lyricsOffsetMs = 0,
                            currentPositionProvider = { 60_000L },
                            trackDurationProvider = { durationMs },
                            onPlayPause = {},
                            onSeekTo = { lastSeekMs = it },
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
        }
        compose.waitForIdle()

        val stageBounds = compose.onNodeWithTag("turntable_stage").fetchSemanticsNode().boundsInRoot
        val stageW = stageBounds.width
        val pivot = Offset(
            com.example.ui.components.TurntableGeometry.PIVOT_X * stageW,
            com.example.ui.components.TurntableGeometry.PIVOT_Y * stageW
        )
        val armAngle = com.example.ui.components.TurntableGeometry.angleFor(60_000L, 210_000L)
        val stylus = com.example.ui.components.TurntableGeometry.stylusOffset(pivot, armAngle, stageW)
        val discCenter = Offset(
            com.example.ui.components.TurntableGeometry.RECORD_CENTER_X * stageW,
            com.example.ui.components.TurntableGeometry.RECORD_CENTER_Y * stageW
        )

        // Holding on tonearm must NOT open style selector.
        compose.onNodeWithTag("turntable_stage").performTouchInput {
            down(stylus)
            advanceEventTime(750L)
            up()
        }
        assertEquals(0, holdTriggered)

        // Holding on vinyl disc must NOT open style selector.
        compose.onNodeWithTag("turntable_stage").performTouchInput {
            down(discCenter)
            advanceEventTime(750L)
            up()
        }
        assertEquals(0, holdTriggered)

        // Holding on tonearm when duration is unknown (0L) must still NOT open style selector.
        compose.runOnIdle { durationMs = 0L }
        compose.onNodeWithTag("turntable_stage").performTouchInput {
            down(stylus)
            advanceEventTime(750L)
            up()
        }
        assertEquals(0, holdTriggered)
        compose.runOnIdle { durationMs = 210_000L }

        // Dragging tonearm invokes onSeekTo.
        compose.onNodeWithTag("turntable_stage").performTouchInput {
            down(stylus)
            moveBy(Offset(-60f, 0f))
            advanceEventTime(120L)
            up()
        }
        assertTrue("Expected tonearm drag to seek, got $lastSeekMs", lastSeekMs >= 0L)
        assertEquals(0, holdTriggered)

        // Holding on eligible background area outside stage DOES open style selector.
        val hostBounds = compose.onNodeWithTag("turntable_hold_host").fetchSemanticsNode().boundsInRoot
        val backgroundPoint = Offset(24f, (stageBounds.bottom + 40f).coerceAtMost(hostBounds.bottom - 24f))
        compose.onNodeWithTag("turntable_hold_host").performTouchInput {
            down(backgroundPoint)
            advanceEventTime(750L)
            up()
        }
        assertEquals(1, holdTriggered)
    }

    @Test
    fun posterSeekRingHoldBlocksSelectorWhileArcDragSeeksAndBackgroundHoldWorks() {
        val request = ImageRequest.Builder(context).data(null).build()
        var holdTriggered = 0
        var lastSeekMs = -1L
        var durationMs by mutableStateOf(210_000L)

        compose.setContent {
            MaterialTheme {
                val holdGuard = remember { com.example.ui.components.PlayerHoldGuard() }
                CompositionLocalProvider(
                    LocalAppColors provides DarkAppColors,
                    com.example.ui.components.LocalPlayerHoldGuard provides holdGuard
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("poster_hold_host")
                            .playerStyleHoldGesture(
                                enabled = { true },
                                onTrigger = { holdTriggered++ }
                            )
                    ) {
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
                            currentPositionProvider = { 60_000L },
                            trackDurationProvider = { durationMs },
                            showRomanization = false,
                            showTranslation = false,
                            onRetryLyrics = {},
                            onPlayPause = {},
                            onSeekTo = { lastSeekMs = it },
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
        }
        compose.waitForIdle()

        val ringBounds = compose.onNodeWithTag("poster_seek_ring").fetchSemanticsNode().boundsInRoot
        val posterUnit = ringBounds.width
        val center = Offset(
            com.example.ui.components.PosterRingGeometry.PORTRAIT_CENTER_X * posterUnit,
            com.example.ui.components.PosterRingGeometry.PORTRAIT_CENTER_Y * posterUnit
        )
        val radius = com.example.ui.components.PosterRingGeometry.PORTRAIT_RADIUS * posterUnit
        val (startDeg, sweepDeg) = com.example.ui.components.PosterRingGeometry.arcSpanDegrees(landscape = false)
        val midRad = Math.toRadians((startDeg + sweepDeg * 0.45f).toDouble())
        val onRim = Offset(
            center.x + kotlin.math.cos(midRad).toFloat() * radius,
            center.y + kotlin.math.sin(midRad).toFloat() * radius
        )
        val dragTargetRad = Math.toRadians((startDeg + sweepDeg * 0.65f).toDouble())
        val onRimTarget = Offset(
            center.x + kotlin.math.cos(dragTargetRad).toFloat() * radius,
            center.y + kotlin.math.sin(dragTargetRad).toFloat() * radius
        )

        // Holding on the circular seek ring must NOT open style selector.
        compose.onNodeWithTag("poster_seek_ring").performTouchInput {
            down(onRim)
            advanceEventTime(750L)
            up()
        }
        assertEquals(0, holdTriggered)

        // Holding on the seek ring when duration is unknown (0L) must still NOT open style selector.
        compose.runOnIdle { durationMs = 0L }
        compose.onNodeWithTag("poster_seek_ring").performTouchInput {
            down(onRim)
            advanceEventTime(750L)
            up()
        }
        assertEquals(0, holdTriggered)
        compose.runOnIdle { durationMs = 210_000L }

        // Dragging along the seek ring tangent invokes onSeekTo without opening selector.
        compose.onNodeWithTag("poster_seek_ring").performTouchInput {
            down(onRim)
            moveTo(Offset((onRim.x + onRimTarget.x) / 2f, (onRim.y + onRimTarget.y) / 2f))
            advanceEventTime(80L)
            moveTo(onRimTarget)
            advanceEventTime(80L)
            up()
        }
        assertTrue("Expected Poster arc drag to seek, got $lastSeekMs", lastSeekMs > 0L)
        assertEquals(0, holdTriggered)

        // Holding on eligible interior artwork area (far from seek rim) DOES open style selector.
        compose.onNodeWithTag("poster_hold_host").performTouchInput {
            down(Offset(posterUnit * 0.30f, posterUnit * 0.25f))
            advanceEventTime(750L)
            up()
        }
        assertEquals(1, holdTriggered)
    }

    @Test
    fun turntableAndPosterSwipeDownToMinimizeAndSeekSeparation() {
        var minimizedCount = 0
        var seekCount = 0
        var style by mutableStateOf(PlayerScreenStyle.TURNTABLE)
        OtherSettingsPreferences.setPlayerScreenStyle(context, style)

        compose.mainClock.autoAdvance = false
        fun settle() {
            repeat(3) {
                compose.mainClock.advanceTimeBy(300L)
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
                        onMinimize = { minimizedCount++ },
                        onPlayPause = {},
                        onSeekTo = { seekCount++ },
                        onSkipNext = {},
                        onSkipPrevious = {},
                        onToggleShuffle = {},
                        onToggleRepeat = {},
                        onToggleFavorite = {},
                        onOpenQueue = {},
                        onAddToPlaylist = {},
                        lyrics = sampleLyrics,
                        isScreenVisible = true,
                        modifier = Modifier.testTag("expanded_player_test_root")
                    )
                }
            }
        }
        settle()

        // Turntable: downward swipe over vinyl disc minimizes once, does NOT seek, and does NOT open selector.
        val stageBounds = compose.onNodeWithTag("turntable_stage", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val stageW = stageBounds.width
        val discCenter = Offset(
            com.example.ui.components.TurntableGeometry.RECORD_CENTER_X * stageW,
            com.example.ui.components.TurntableGeometry.RECORD_CENTER_Y * stageW
        )
        minimizedCount = 0
        seekCount = 0
        compose.onNodeWithTag("turntable_stage", useUnmergedTree = true).performTouchInput {
            down(discCenter)
            moveBy(Offset(0f, 180f))
            advanceEventTime(160L)
            up()
        }
        settle()
        assertEquals(1, minimizedCount)
        assertEquals(0, seekCount)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertDoesNotExist()

        // Turntable: downward swipe from valid non-interactive background inside root bounds invokes onMinimize.
        minimizedCount = 0
        seekCount = 0
        val rootBounds = compose.onNodeWithTag("expanded_player_test_root", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val bgStart = Offset(rootBounds.left + 24f, (stageBounds.bottom + 24f).coerceAtMost(rootBounds.bottom - 240f))
        compose.onNodeWithTag("expanded_player_test_root").performTouchInput {
            down(bgStart)
            moveBy(Offset(0f, 220f))
            advanceEventTime(180L)
            up()
        }
        settle()
        assertEquals(1, minimizedCount)
        assertEquals(0, seekCount)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertDoesNotExist()

        // Turntable: deliberate horizontal drag on vinyl face seeks without minimizing.
        minimizedCount = 0
        seekCount = 0
        compose.onNodeWithTag("turntable_stage", useUnmergedTree = true).performTouchInput {
            down(discCenter)
            moveBy(Offset(140f, 0f))
            advanceEventTime(160L)
            up()
        }
        settle()
        assertEquals(1, seekCount)
        assertEquals(0, minimizedCount)

        // Switch to Poster.
        compose.runOnIdle {
            style = PlayerScreenStyle.POSTER
            OtherSettingsPreferences.setPlayerScreenStyle(context, PlayerScreenStyle.POSTER)
        }
        settle()

        val ringBounds = compose.onNodeWithTag("poster_seek_ring", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val posterUnit = ringBounds.width
        val center = Offset(
            com.example.ui.components.PosterRingGeometry.PORTRAIT_CENTER_X * posterUnit,
            com.example.ui.components.PosterRingGeometry.PORTRAIT_CENTER_Y * posterUnit
        )
        val radius = com.example.ui.components.PosterRingGeometry.PORTRAIT_RADIUS * posterUnit
        val (startDeg, sweepDeg) = com.example.ui.components.PosterRingGeometry.arcSpanDegrees(landscape = false)
        val midRad = Math.toRadians((startDeg + sweepDeg * 0.45f).toDouble())
        val onRim = Offset(
            center.x + kotlin.math.cos(midRad).toFloat() * radius,
            center.y + kotlin.math.sin(midRad).toFloat() * radius
        )
        val radialOut = Offset(
            kotlin.math.cos(midRad).toFloat() * 140f,
            kotlin.math.sin(midRad).toFloat() * 140f
        )

        // Poster: radial/vertical drag across seek ring must NOT seek or open selector.
        minimizedCount = 0
        seekCount = 0
        compose.onNodeWithTag("poster_seek_ring", useUnmergedTree = true).performTouchInput {
            down(onRim)
            moveBy(radialOut)
            advanceEventTime(160L)
            up()
        }
        settle()
        assertEquals(0, seekCount)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertDoesNotExist()

        // Poster: downward swipe in non-interactive interior artwork area invokes onMinimize.
        minimizedCount = 0
        seekCount = 0
        compose.onNodeWithTag("poster_seek_ring", useUnmergedTree = true).performTouchInput {
            down(Offset(posterUnit * 0.30f, posterUnit * 0.25f))
            moveBy(Offset(0f, 300f))
            advanceEventTime(180L)
            up()
        }
        settle()
        assertEquals(1, minimizedCount)
        assertEquals(0, seekCount)

        // Poster: tangent arc drag seeks without minimizing or opening selector.
        minimizedCount = 0
        seekCount = 0
        val dragTargetRad = Math.toRadians((startDeg + sweepDeg * 0.65f).toDouble())
        val onRimTarget = Offset(
            center.x + kotlin.math.cos(dragTargetRad).toFloat() * radius,
            center.y + kotlin.math.sin(dragTargetRad).toFloat() * radius
        )
        compose.onNodeWithTag("poster_seek_ring", useUnmergedTree = true).performTouchInput {
            down(onRim)
            moveTo(Offset((onRim.x + onRimTarget.x) / 2f, (onRim.y + onRimTarget.y) / 2f))
            advanceEventTime(80L)
            moveTo(onRimTarget)
            advanceEventTime(80L)
            up()
        }
        settle()
        assertEquals(1, seekCount)
        assertEquals(0, minimizedCount)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun expandedPlayerSelectorPreferenceSyncSwipeTapApplyCloseAndBackLifecycle() {
        OtherSettingsPreferences.setPlayerScreenStyle(context, PlayerScreenStyle.DEFAULT)
        var backDispatcher: androidx.activity.OnBackPressedDispatcher? = null

        compose.mainClock.autoAdvance = false
        fun advanceFrames(totalMs: Long, stepMs: Long = 50L) {
            var elapsed = 0L
            while (elapsed < totalMs) {
                compose.mainClock.advanceTimeBy(stepMs)
                compose.waitForIdle()
                elapsed += stepMs
            }
        }

        compose.setContent {
            backDispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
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
                        isScreenVisible = true,
                        modifier = Modifier.testTag("expanded_player_test_root")
                    )
                }
            }
        }
        advanceFrames(400L)

        // 1. Long-press eligible background area (outside minimize button and flip artwork card) to open selector.
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertDoesNotExist()
        val minimizeBounds = compose.onNodeWithTag("player_minimize_button", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val artBounds = compose.onNodeWithTag("flip_album_art_card", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val rootBounds = compose.onNodeWithTag("expanded_player_test_root", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val openPoint = Offset(rootBounds.left + 8f, minimizeBounds.center.y)
        compose.onNodeWithTag("expanded_player_test_root").performTouchInput {
            down(openPoint)
            advanceEventTime(800L)
        }
        advanceFrames(800L)
        compose.onNodeWithTag("expanded_player_test_root").performTouchInput {
            up()
        }
        advanceFrames(700L)
        val overlayMatches = compose.onAllNodesWithTag("player_style_selector_overlay", useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(
            "Expected overlay after long-press at $openPoint (root=$rootBounds, min=$minimizeBounds, art=$artBounds, style=${OtherSettingsPreferences.playerExperienceSettings(context).playerStyle})",
            overlayMatches.isNotEmpty()
        )
        val overlayNode = overlayMatches.first()
        assertTrue("Expected overlay with non-empty bounds, got ${overlayNode.boundsInRoot}", overlayNode.boundsInRoot.width > 0f && overlayNode.boundsInRoot.height > 0f)
        compose.onNodeWithText("WavTape (Default)").assertIsDisplayed()

        // 2. Short horizontal swipe must NOT accidentally commit or close the selector.
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(-36f, 0f))
            advanceEventTime(220L)
            up()
        }
        advanceFrames(400L)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertExists()
        assertEquals(PlayerScreenStyle.DEFAULT, OtherSettingsPreferences.playerExperienceSettings(context).playerStyle)

        // 3. Full swipe left focuses Turntable, then Apply commits and syncExternalStyle runs.
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).performTouchInput { swipeLeft() }
        advanceFrames(600L)
        compose.onNodeWithText("Turntable").assertIsDisplayed()
        compose.onNodeWithTag("player_style_selector_apply").performClick()

        // Wait for preference sync + full closing animation; must NOT freeze with preview cards visible.
        advanceFrames(1200L)
        assertEquals(PlayerScreenStyle.TURNTABLE, OtherSettingsPreferences.playerExperienceSettings(context).playerStyle)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("player_style_card_default", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("player_style_card_poster", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("turntable_stage", useUnmergedTree = true).assertIsDisplayed()

        // 4. Reopen immediately on Turntable, swipe left to Poster, and tap centered preview to commit.
        val turntableStage = compose.onNodeWithTag("turntable_stage", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("expanded_player_test_root").performTouchInput {
            down(Offset(24f, turntableStage.bottom + 24f))
            advanceEventTime(800L)
        }
        advanceFrames(800L)
        compose.onNodeWithTag("expanded_player_test_root").performTouchInput { up() }
        advanceFrames(700L)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).performTouchInput { swipeLeft() }
        advanceFrames(600L)
        compose.onNodeWithText("Poster").assertIsDisplayed()
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).performTouchInput {
            click(center)
        }
        advanceFrames(1200L)
        assertEquals(PlayerScreenStyle.POSTER, OtherSettingsPreferences.playerExperienceSettings(context).playerStyle)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("player_style_card_default", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("player_style_card_turntable", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("poster_seek_ring", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("poster_circular_artwork", useUnmergedTree = true).assertExists()

        // 5. Reopen on Poster, swipe right, dismiss via Close button -> saved choice remains Poster.
        val posterRing = compose.onNodeWithTag("poster_seek_ring", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val interiorArtwork = Offset(posterRing.width * 0.30f, posterRing.width * 0.25f)
        compose.onNodeWithTag("expanded_player_test_root").performTouchInput {
            down(interiorArtwork)
            advanceEventTime(800L)
        }
        advanceFrames(800L)
        compose.onNodeWithTag("expanded_player_test_root").performTouchInput { up() }
        advanceFrames(700L)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).performTouchInput { swipeRight() }
        advanceFrames(500L)
        compose.onNodeWithTag("player_style_selector_close").performClick()
        advanceFrames(1200L)
        assertEquals(PlayerScreenStyle.POSTER, OtherSettingsPreferences.playerExperienceSettings(context).playerStyle)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("player_style_card_turntable", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("poster_seek_ring", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("poster_circular_artwork", useUnmergedTree = true).assertExists()

        // 6. Reopen on Poster, press Android Back -> dismisses without changing saved Poster choice.
        compose.onNodeWithTag("expanded_player_test_root").performTouchInput {
            down(interiorArtwork)
            advanceEventTime(800L)
        }
        advanceFrames(800L)
        compose.onNodeWithTag("expanded_player_test_root").performTouchInput { up() }
        advanceFrames(700L)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertExists()
        compose.runOnIdle { backDispatcher?.onBackPressed() }
        advanceFrames(1200L)
        assertEquals(PlayerScreenStyle.POSTER, OtherSettingsPreferences.playerExperienceSettings(context).playerStyle)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("player_style_card_default", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("poster_seek_ring", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("poster_circular_artwork", useUnmergedTree = true).assertExists()

        // 7. Reopen once more and tap outside card bounds -> dismisses cleanly without changing Poster.
        compose.onNodeWithTag("expanded_player_test_root").performTouchInput {
            down(interiorArtwork)
            advanceEventTime(800L)
        }
        advanceFrames(800L)
        compose.onNodeWithTag("expanded_player_test_root").performTouchInput { up() }
        advanceFrames(700L)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).performTouchInput {
            click(Offset(24f, 90f))
        }
        advanceFrames(1200L)
        assertEquals(PlayerScreenStyle.POSTER, OtherSettingsPreferences.playerExperienceSettings(context).playerStyle)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("player_style_card_turntable", useUnmergedTree = true).assertDoesNotExist()

        // 8. Swipe while opening animation is still in flight, then perform repeated interrupted swipes
        //    in the same session to verify the drag consumer stays alive before applying.
        compose.onNodeWithTag("expanded_player_test_root").performTouchInput {
            down(interiorArtwork)
            advanceEventTime(800L)
        }
        // Advance just past longPressTimeoutMillis so open() has triggered while progress is still mid-flight.
        advanceFrames(550L)
        compose.onNodeWithTag("expanded_player_test_root").performTouchInput { up() }
        advanceFrames(50L)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).performTouchInput { swipeRight() }
        advanceFrames(50L)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).performTouchInput { swipeLeft() }
        advanceFrames(50L)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).performTouchInput { swipeRight() }
        advanceFrames(800L)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Turntable").assertIsDisplayed()
        compose.onNodeWithTag("player_style_selector_apply").performClick()

        // 9. Immediately confirm closing clears overlay/cards and leaves Turntable active & interactive.
        advanceFrames(1200L)
        assertEquals(PlayerScreenStyle.TURNTABLE, OtherSettingsPreferences.playerExperienceSettings(context).playerStyle)
        compose.onNodeWithTag("player_style_selector_overlay", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("player_style_card_default", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("player_style_card_poster", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("turntable_stage", useUnmergedTree = true).assertIsDisplayed()
    }
}
