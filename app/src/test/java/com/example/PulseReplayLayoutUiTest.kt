package com.example

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.example.assistant.PulseReplayArtist
import com.example.assistant.PulseReplayPeakDay
import com.example.assistant.PulseReplaySnapshot
import com.example.assistant.PulseReplayTrack
import com.example.ui.screens.PulseReplaySlide
import com.example.ui.screens.PulseReplayStory
import com.example.ui.screens.pulseReplayGradientFor
import org.junit.Assert.assertEquals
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
class PulseReplayLayoutUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun compactPortraitKeepsBothRankingsAndShareReadable() {
        assertSummaryFits(320, 504)
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land")
    fun shortLandscapeKeepsBothRankingsAndShareReadable() {
        assertSummaryFits(690, 316)
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land")
    fun veryShortStoryLetsYouScrollToSummaryMetricsWithoutMovingShare() {
        render(690, 225)
        val share = compose.onNodeWithTag("pulse_replay_share").assertIsDisplayed()
        val originalBounds = share.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("pulse_replay_story_scroll").assertIsDisplayed()
        compose.onNodeWithText("Top genre").performScrollTo().assertIsDisplayed()
        assertEquals(originalBounds, share.fetchSemanticsNode().boundsInRoot)
    }

    @Test
    @Config(qualifiers = "en-rUS-w740dp-h360dp-land")
    fun monthlyHeatmapScrollsToTheActualPeakWithShareStillVisible() {
        val date = "2026-11-29"
        val snapshot = replayFixture().copy(dailyMillis = mapOf(date to 4_620_000L),
            peakDay = PulseReplayPeakDay(date, 29, "November", 4_620_000L, "Track 1", "", "track1"))
        var shares = 0
        render(690, 225, PulseReplaySlide.BIGGEST_DAY, snapshot) { shares++ }
        compose.mainClock.advanceTimeBy(1_650)
        val share = compose.onNodeWithTag("pulse_replay_share").assertIsDisplayed()
        val originalBounds = share.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("Pulse Replay · Nov 2026").assertIsDisplayed()
        compose.onNodeWithText("Week 1").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Sunday 29, 77 minutes listened, most listened day")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Mostly Track 1").performScrollTo().assertIsDisplayed()
        assertEquals(originalBounds, share.fetchSemanticsNode().boundsInRoot)
        share.performClick()
        assertEquals(1, shares)
    }

    private fun assertSummaryFits(width: Int, height: Int) {
        var shares = 0
        render(width, height) { shares++ }
        compose.mainClock.advanceTimeBy(1_650)
        val stage = compose.onNodeWithTag("pulse_replay_stage").fetchSemanticsNode().boundsInRoot
        val metrics = compose.onNodeWithTag("pulse_replay_metrics").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val share = compose.onNodeWithTag("pulse_replay_share").assertIsDisplayed()
        assertTrue(metrics.bottom <= stage.bottom)
        assertTrue(stage.bottom < share.fetchSemanticsNode().boundsInRoot.top)
        compose.onNodeWithText("Artist 5").assertIsDisplayed()
        compose.onNodeWithText("Track 5").assertIsDisplayed()
        share.performClick()
        assertEquals(1, shares)
    }

    private fun render(width: Int, height: Int, slide: PulseReplaySlide = PulseReplaySlide.SUMMARY,
        snapshot: PulseReplaySnapshot = replayFixture(), onShare: () -> Unit = {}) {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(width.dp).height(height.dp)) {
                    PulseReplayStory(snapshot, listOf(slide), 0, .6f, loading = false,
                        paused = true, muted = true, sharing = false,
                        background = Brush.verticalGradient(pulseReplayGradientFor(slide)),
                        onMute = {}, onClose = {}, onShare = onShare)
                }
            }
        }
    }
}

internal fun replayFixture(artwork: String = "") = PulseReplaySnapshot(
    year = 2026, snapshotMonth = "2026-11", updatedOnLabel = "Updated Nov 1", nextUpdateLabel = "Next update Dec 1",
    totalMillis = 36_780_000L, totalPlays = 212L, totalMinutes = 613, totalHours = 10, distinctSongs = 110,
    distinctArtists = 45, distinctAlbums = 72, collageArtworkUrls = emptyList(), dailyMillis = emptyMap(),
    peakDay = null, peakHour = null, topGenres = listOf("Punjabi pop"), builtOnEpochDay = 0,
    topArtists = (1..5).map { PulseReplayArtist("artist$it", "Artist $it", artwork, 600_000L, 12L) },
    topSongs = (1..5).map { PulseReplayTrack("track$it", "Track $it", "Artist $it", "Album $it", artwork, 300_000L, 5L) },
    topAlbums = emptyList()
)
