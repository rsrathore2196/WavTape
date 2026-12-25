package com.example

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.example.data.local.PlaylistEntity
import com.example.data.model.CollectionPlaybackTarget
import com.example.data.model.MusicTrack
import com.example.ui.components.AddToPlaylistDialog
import com.example.ui.components.CollectionActionMenuPopup
import com.example.ui.components.LyricsOffsetBottomSheet
import com.example.ui.components.QueueBottomSheet
import com.example.ui.components.SleepTimerDialog
import com.example.ui.components.TrackActionMenuPopup
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.util.AdaptivePopupMetrics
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
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h480dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AdaptivePopupSizingUiTest {

    @get:Rule
    val compose = createComposeRule()

    private fun track(index: Int = 1) = MusicTrack(
        id = "t_$index",
        title = "Track Title $index",
        artist = "Artist $index",
        album = "Album $index",
        durationMs = 180_000L,
        coverUrl = "",
        audioUrl = "https://audio.example/t_$index.mp3",
        source = "JioSaavn"
    )

    @Test
    fun adaptivePopupMetricsClassifiesRepresentativeViewports() {
        val compactPortrait = AdaptivePopupMetrics(320.dp, 480.dp, isLandscape = false)
        assertTrue(compactPortrait.isCompactWidth)
        assertTrue(compactPortrait.isCompactHeight)
        assertTrue(compactPortrait.isCompact)
        assertTrue(compactPortrait.isVeryShort)
        assertTrue(compactPortrait.maxDialogWidth(360.dp) <= 296.dp)
        assertTrue(compactPortrait.maxDialogHeight(0.86f) <= 460.dp)

        val regularPortrait = AdaptivePopupMetrics(360.dp, 640.dp, isLandscape = false)
        assertFalse(regularPortrait.isCompactWidth)
        assertFalse(regularPortrait.isCompactHeight)
        assertFalse(regularPortrait.isCompact)

        val largePortrait = AdaptivePopupMetrics(430.dp, 932.dp, isLandscape = false)
        assertFalse(largePortrait.isCompact)
        assertEquals(380.dp, largePortrait.maxDialogWidth(380.dp))

        val shortLandscape = AdaptivePopupMetrics(891.dp, 411.dp, isLandscape = true)
        assertTrue(shortLandscape.isCompactHeight)
        assertTrue(shortLandscape.isVeryShort)
        assertEquals(680.dp, shortLandscape.maxDialogWidth(680.dp))
        assertTrue(shortLandscape.maxDialogHeight(0.90f) <= 391.dp)
    }

    @Test
    fun cardActionPopupFitsCompactPortraitAndLargeFontScale() {
        var dismissed = false
        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 1.3f),
                LocalAppColors provides DarkAppColors
            ) {
                MyApplicationTheme {
                    TrackActionMenuPopup(
                        track = track(1),
                        onDismiss = { dismissed = true },
                        onToggleFavorite = {},
                        onTrackInfo = {}
                    )
                }
            }
        }
        compose.waitForIdle()
        val popup = compose.onNodeWithTag("track_menu_popup_t_1").assertIsDisplayed()
        val bounds = popup.getUnclippedBoundsInRoot()
        assertTrue("Popup width ${bounds.width} must stay inside 320dp", bounds.width <= 300.dp)
        assertTrue("Popup height ${bounds.height} must stay bounded inside 480dp", bounds.height <= 420.dp)
        compose.onNodeWithText("Track Info").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Track Info").performClick()
        compose.mainClock.advanceTimeBy(400L)
        compose.waitForIdle()
        assertTrue(dismissed)
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun collectionActionPopupStaysCompactInShortLandscape() {
        compose.setContent {
            CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                MyApplicationTheme {
                    CollectionActionMenuPopup(
                        title = "Chill Beats",
                        subtitle = "Playlist",
                        artwork = null,
                        target = CollectionPlaybackTarget.SavedPlaylist(1L),
                        onDismiss = {}
                    )
                }
            }
        }
        compose.waitForIdle()
        val bounds = compose.onNodeWithTag("collection_menu_popup_saved-playlist:1")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Width ${bounds.width} must not stretch across landscape", bounds.width <= 300.dp)
        assertTrue("Height ${bounds.height} must stay inside 411dp", bounds.height <= 360.dp)
    }

    @Test
    fun queueBottomSheetAdaptsToEmptyAndLongListsOnCompactPortrait() {
        val longQueue = (1..20).map { track(it) }
        compose.setContent {
            CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                MyApplicationTheme {
                    QueueBottomSheet(
                        queue = longQueue,
                        currentTrack = longQueue.first(),
                        onTrackClick = {},
                        onMoveTrack = { _, _ -> },
                        onDismiss = {}
                    )
                }
            }
        }
        compose.waitForIdle()
        val sheetBounds = compose.onNodeWithTag("queue_bottom_sheet")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Queue sheet height ${sheetBounds.height} must stay within 480dp screen", sheetBounds.height <= 480.dp)
        compose.onNodeWithTag("queue_track_0").assertIsDisplayed()
    }

    @Test
    fun lyricsOffsetSheetFitsAndScrollsOnCompactPortrait() {
        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 1.25f),
                LocalAppColors provides DarkAppColors
            ) {
                MyApplicationTheme {
                    LyricsOffsetBottomSheet(track = track(1), onDismiss = {})
                }
            }
        }
        compose.waitForIdle()
        val sheetBounds = compose.onNodeWithTag("lyrics_offset_sheet")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Offset sheet height ${sheetBounds.height} must stay inside 480dp", sheetBounds.height <= 480.dp)
        compose.onNodeWithTag("lyrics_offset_done_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun sleepTimerAndAddToPlaylistDialogsStayCompactOnSmallPortrait() {
        val playlists = (1..12).map { idx ->
            PlaylistEntity(playlistId = idx.toLong(), title = "Playlist $idx", description = "Desc $idx")
        }
        var closed = false
        compose.setContent {
            CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                MyApplicationTheme {
                    AddToPlaylistDialog(
                        track = track(1),
                        playlists = playlists,
                        onPlaylistSelected = {},
                        onCreateNewPlaylist = {},
                        onDismiss = { closed = true }
                    )
                }
            }
        }
        compose.waitForIdle()
        val dialogBounds = compose.onNodeWithTag("add_to_playlist_popup")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Dialog width ${dialogBounds.width} must stay inside 320dp", dialogBounds.width <= 320.dp)
        assertTrue("Dialog height ${dialogBounds.height} must stay inside 480dp", dialogBounds.height <= 440.dp)
        compose.onNodeWithText("CLOSE").assertIsDisplayed().performClick()
        assertTrue(closed)
    }

    @Test
    fun sleepTimerFitsCompactPortraitViewport() {
        compose.setContent {
            CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                MyApplicationTheme {
                    SleepTimerDialog(onDismiss = {})
                }
            }
        }
        compose.waitForIdle()
        val bounds = compose.onNodeWithTag("sleep_timer_popup")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Sleep timer width ${bounds.width} must fit 320dp", bounds.width <= 300.dp)
        assertTrue("Sleep timer height ${bounds.height} must fit 480dp", bounds.height <= 440.dp)
        compose.onNodeWithTag("sleep_timer_duration_30").assertIsDisplayed()
    }
}
