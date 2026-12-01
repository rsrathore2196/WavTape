package com.example

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.example.data.local.*
import com.example.data.model.MusicTrack
import com.example.data.repository.*
import com.example.ui.components.LocalDynamicGlassEnabled
import com.example.ui.components.LocalVisualEffectsActive
import com.example.ui.screens.*
import com.example.ui.theme.*
import com.example.ui.util.ListeningStatsImage
import com.example.ui.util.LocalArtworkRequestsActive
import com.github.takahirom.roborazzi.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
class ListeningStatsUiTest {
    @get:Rule val compose = createComposeRule()
    private val song = MusicTrack("one", "Favorite Song", "Main Artist", "Album", 120_000, "", "local-source", isLiked = true)
    private fun content(light: Boolean = false, block: @Composable () -> Unit) = compose.setContent {
        MaterialTheme { CompositionLocalProvider(LocalAppColors provides (if (light) LightAppColors else DarkAppColors).copy(dynamicGlassEnabled = false),
            LocalDynamicGlassEnabled provides false, LocalArtworkRequestsActive provides false,
            LocalVisualEffectsActive provides false) { Box(Modifier.width(400.dp).fillMaxHeight()) { block() } } }
    }
    @Composable private fun scrollingFixture() = androidx.compose.foundation.lazy.rememberLazyListState(
        // Keep Android's speculative prefetch from endlessly reposting while
        // Robolectric/Espresso drains a programmatic scroll on a paused clock.
        prefetchStrategy = remember {
            object : androidx.compose.foundation.lazy.LazyListPrefetchStrategy {
                override fun androidx.compose.foundation.lazy.LazyListPrefetchScope.onScroll(delta: Float, layoutInfo: androidx.compose.foundation.lazy.LazyListLayoutInfo) {}
                override fun androidx.compose.foundation.lazy.LazyListPrefetchScope.onVisibleItemsUpdated(layoutInfo: androidx.compose.foundation.lazy.LazyListLayoutInfo) {}
                override fun androidx.compose.foundation.lazy.layout.NestedPrefetchScope.onNestedPrefetch(firstVisibleItemIndex: Int) {}
            }
        })
    @Test fun likedPlayConsumesItsClickAndTheWholeRowOpensTheExistingList() {
        var plays = 0
        var queue = emptyList<MusicTrack>()
        var selected: MusicTrack? = null
        val favorites = listOf(song, song.copy(id = "two", title = "Second Song"), song.copy(id = "three", title = "Third Song"))
        content {
            LibraryScreen(favorites, emptyList(), onTrackClick = { track, tracks -> plays++; queue = tracks; selected = track },
                onToggleFavorite = {}, onOpenPlaylist = {}, onCreatePlaylistClick = {})
        }
        compose.onNodeWithText("Listening Stats").assertExists()
        compose.onNodeWithTag("play_liked_songs").performClick()
        compose.runOnIdle { assertEquals(1, plays); assertEquals(favorites, queue) }
        compose.onNodeWithTag("library_screen").assertExists()
        compose.onNodeWithTag("open_liked_songs").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("playlist_detail_screen").fetchSemanticsNodes().isNotEmpty() }
        // The full-size collection header can put tracks below the fold on a short display.
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Favorite Song"))
        compose.onNodeWithTag("library_screen").assertDoesNotExist()
        compose.onNodeWithText("Favorite Song").assertExists()
        compose.runOnIdle { assertEquals("Opening liked songs must not start playback", 1, plays) }
        compose.onNodeWithContentDescription("Play all").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(2, plays); assertEquals(favorites.map { it.id }, queue.map { it.id }) }
        compose.onNodeWithContentDescription("Shuffle").performScrollTo().assertIsDisplayed().performClick()
        compose.waitUntil(5000) { plays == 3 }
        compose.runOnIdle {
            assertEquals(favorites.map { it.id }.toSet(), queue.map { it.id }.toSet())
            assertEquals(3, queue.size); assertEquals(queue.first().id, selected?.id)
        }
    }
    @Test fun statsNavigationKeepsTheSelectedPeriodWhenReopened() {
        var creates = 0
        content {
            LibraryScreen(emptyList(), emptyList(), onTrackClick = { _, _ -> },
                onToggleFavorite = {}, onOpenPlaylist = {}, onCreatePlaylistClick = { creates++ })
        }
        compose.onNodeWithTag("create_playlist_button").performClick()
        compose.runOnIdle { assertEquals(1, creates) }
        compose.onNodeWithText("Listening Stats").performClick()
        compose.onNodeWithTag("listening_stats_page").assertExists()
        compose.onNodeWithTag("library_screen").assertExists()
        compose.onNodeWithText("Your Library").assertIsDisplayed()
        compose.onNodeWithText("Playlists").assertIsDisplayed()
        compose.onNodeWithText("Listening Stats").assertIsSelected()
        compose.onNodeWithTag("create_playlist_button").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
        compose.onNodeWithText("Yearly").performClick()
        compose.onNodeWithText("Yearly").assertIsSelected()
        compose.onNodeWithText("Playlists").performClick()
        compose.onNodeWithTag("library_screen").assertExists()
        compose.onNodeWithTag("create_playlist_button").assertIsDisplayed()
        compose.onNodeWithTag("open_downloads").performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("playlist_profile_header").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("playlist_back_button").assertDoesNotExist()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithTag("library_screen").performScrollToNode(hasText("Listening Stats"))
        compose.onNodeWithText("Listening Stats").performClick()
        compose.onNodeWithText("Yearly").assertIsSelected()
    }

    @Test @OptIn(ExperimentalRoborazziApi::class)
    fun libraryTabsUseTheAccentGradientAndKeepTheIndicatorMovingAcrossContentChanges() {
        var colors by mutableStateOf(DarkAppColors.copy(primaryAccent = Color(0xFF7651D0)))
        compose.mainClock.autoAdvance = false
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalAppColors provides colors, LocalDynamicGlassEnabled provides false,
                LocalArtworkRequestsActive provides false, LocalVisualEffectsActive provides false) {
                Box(Modifier.width(400.dp).fillMaxHeight()) {
                    LibraryScreen(emptyList(), emptyList(), onTrackClick = { _, _ -> },
                        onToggleFavorite = {}, onOpenPlaylist = {}, onCreatePlaylistClick = {})
                }
            }
        } }
        fun indicatorCenter(): Float {
            val file = java.io.File.createTempFile("library-selection-", ".png")
            try {
                compose.onNodeWithTag("library_tabs").captureRoboImage(file.absolutePath,
                    roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
                val image = javax.imageio.ImageIO.read(file)
                var left = image.width; var right = -1; var count = 0
                for (y in 0 until image.height) for (x in 0 until image.width) {
                    val pixel = java.awt.Color(image.getRGB(x, y), true)
                    val start = listOf(colors.primaryAccent.red, colors.primaryAccent.green, colors.primaryAccent.blue).map { it * 255 }
                    val end = listOf(colors.secondaryAccent.red, colors.secondaryAccent.green, colors.secondaryAccent.blue).map { it * 255 }
                    val sample = listOf(pixel.red.toFloat(), pixel.green.toFloat(), pixel.blue.toFloat())
                    val delta = start.indices.map { end[it] - start[it] }
                    val amount = start.indices.sumOf { ((sample[it] - start[it]) * delta[it]).toDouble() } /
                        delta.sumOf { (it * it).toDouble() }.coerceAtLeast(1.0)
                    val matchesGradient = amount in -.02..1.02 && start.indices.all {
                        kotlin.math.abs(sample[it] - (start[it] + amount * delta[it])) < 4
                    }
                    if (pixel.alpha > 240 && matchesGradient) {
                        left = minOf(left, x); right = maxOf(right, x); count++
                    }
                }
                assertTrue("The active tab has an opaque accent gradient, including when glass is enabled", count > image.width * image.height / 4)
                return (left + right) / 2f
            } finally { file.delete() }
        }
        compose.mainClock.advanceTimeBy(800)
        val start = indicatorCenter()
        compose.onNodeWithText("Listening Stats").performClick()
        compose.onNodeWithText("Listening Stats").assertIsSelected()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(96)
        val middle = indicatorCenter()
        compose.mainClock.advanceTimeBy(800)
        val end = indicatorCenter()
        assertTrue("The shared indicator slides instead of snapping when the header is recreated", middle > start + 2 && middle < end - 2)
        compose.runOnIdle { colors = LightAppColors.copy(primaryAccent = Color(0xFFB8E9E7)) }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(800)
        indicatorCenter()
        compose.onNodeWithText("Playlists").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        compose.onNodeWithText("Playlists").assertIsSelected()
        compose.mainClock.advanceTimeBy(800)
        assertTrue(indicatorCenter() < end - 2)
    }
    @Test fun fourSquareCardsAndOnlyTheTwoRequestedSectionsWorkInLightTheme() {
        var period by mutableStateOf(ListeningPeriod.WEEKLY)
        val empty = ListeningSummary(0, 0, emptyList(), emptyList())
        content(light = true) {
            ListeningStatsContent(empty, period, { period = it }, {}, { _, _ -> }, {}, listState = scrollingFixture())
        }
        val tags = listOf("stats_card_Minutes Played", "stats_card_Top Song", "stats_card_Top Artist", "stats_card_Songs Played")
        val bounds = tags.map { compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot }
        assertEquals(bounds[0].width, bounds[0].height, 1f)
        assertTrue(bounds.all { kotlin.math.abs(it.width - bounds[0].width) < 1 && kotlin.math.abs(it.height - bounds[0].height) < 1 })
        assertTrue(bounds[0].left < bounds[1].left && bounds[0].top == bounds[1].top)
        assertTrue(bounds[2].left < bounds[3].left && bounds[2].top == bounds[3].top)
        tags.forEachIndexed { index, tag ->
            val logo = compose.onNodeWithTag("stats_logo_${tag.removePrefix("stats_card_")}")
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(logo.right <= bounds[index].right && logo.left > bounds[index].center.x)
            assertTrue(logo.top >= bounds[index].top && logo.bottom < bounds[index].center.y)
        }
        compose.onNodeWithText("Yearly").performClick()
        compose.runOnIdle { assertEquals(ListeningPeriod.YEARLY, period) }
        compose.onNodeWithText("No listening activity in this period yet.").assertExists()
        compose.onNodeWithTag("listening_stats_page").performScrollToNode(hasText("Top Artists"))
        compose.onNodeWithText("Top Artists").assertExists()
    }

    @Test fun portraitStatsUsesTheShareGradients() = assertStatsMatchesShareGradients()

    @Test
    @Config(qualifiers = "w740dp-h420dp-land")
    fun landscapeStatsUsesTheShareGradients() = assertStatsMatchesShareGradients()

    @OptIn(ExperimentalRoborazziApi::class)
    private fun assertStatsMatchesShareGradients() {
        val summary = ListeningSummary(0, 0, emptyList(), emptyList())
        val period = ListeningPeriod.WEEKLY
        var light by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides if (light) LightAppColors else DarkAppColors) {
                    ListeningStatsContent(summary, period, {}, {}, { _, _ -> }, {}, embedded = true,
                        listState = scrollingFixture())
                }
            }
        }
        val capture = java.io.File.createTempFile("listening-stats-screen-", ".png")
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        try {
            for (isLight in listOf(true, false)) {
                compose.runOnIdle { light = isLight }
                val poster = ListeningStatsImage.render(context,
                    ListeningStatsImage.requestForMode(summary, period, isDark = !isLight), "")
                try {
                    compose.onNodeWithTag("listening_stats_page").captureRoboImage(capture.absolutePath,
                        roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
                    val page = javax.imageio.ImageIO.read(capture)
                    // The gutters show the background all the way to the bottom, clear of text and cards.
                    for (x in listOf(.015, .985)) for (y in listOf(.25, .62, .92)) {
                        val live = java.awt.Color(page.getRGB((page.width * x).toInt(), (page.height * y).toInt()))
                        val exported = java.awt.Color(poster.getPixel((poster.width * x).toInt(), (poster.height * y).toInt()))
                        val sample = "at ($x, $y), light=$isLight"
                        assertEquals("Red $sample", exported.red.toDouble(), live.red.toDouble(), 12.0)
                        assertEquals("Green $sample", exported.green.toDouble(), live.green.toDouble(), 12.0)
                        assertEquals("Blue $sample", exported.blue.toDouble(), live.blue.toDouble(), 12.0)
                    }
                } finally {
                    poster.recycle()
                }
            }
        } finally {
            capture.delete()
        }
    }

    @Test fun topSongAndArtistRowsUseExistingPlaybackAndCatalogNavigation() {
        val songRow = ListeningTotal("o", "2026-10", "song", "song-key", "one", "Favorite Song", "Main Artist", "UC_exact", "", 120_000, "", 90_000, 2)
        val artistRow = songRow.copy(kind = "artist", identity = "UC_exact")
        val summary = ListeningSummary(90_000, 2, listOf(songRow), listOf(artistRow))
        var playing: MusicTrack? = null
        var artist: CatalogArtist? = null
        content {
            ListeningStatsContent(summary, ListeningPeriod.MONTHLY, {}, {}, { track, _ -> playing = track }, { artist = it }, listState = scrollingFixture())
        }
        compose.onNodeWithTag("listening_stats_page").performScrollToNode(hasText("2 plays"))
        compose.onNodeWithText("2 plays").performClick()
        compose.runOnIdle { assertEquals("one", playing?.id) }
        compose.onNodeWithTag("listening_stats_page").performScrollToNode(hasText("1.5 minutes played"))
        compose.onNodeWithText("1.5 minutes played").performClick()
        compose.runOnIdle { assertEquals("UC_exact", artist?.id); assertEquals("Main Artist", artist?.name) }
    }
}
