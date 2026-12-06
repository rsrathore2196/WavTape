package com.example

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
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
        compose.onNodeWithText("Recap").assertExists()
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
        compose.onNodeWithText("Recap").performClick()
        compose.onNodeWithTag("listening_stats_page").assertExists()
        compose.onNodeWithTag("library_screen").assertExists()
        compose.onNodeWithText("Your Library").assertIsDisplayed()
        compose.onNodeWithText("Playlists").assertIsDisplayed()
        compose.onNodeWithText("Recap").assertIsSelected()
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
        compose.onNodeWithTag("library_screen").performScrollToNode(hasText("Recap"))
        compose.onNodeWithText("Recap").performClick()
        compose.onNodeWithText("Yearly").assertIsSelected()
    }

    @Test @OptIn(ExperimentalRoborazziApi::class)
    fun libraryTabsUseTheAccentGradientAndKeepTheIndicatorMovingAcrossContentChanges() {
        var colors by mutableStateOf(DarkAppColors.copy(primaryAccent = Color(0xFF7651D0),
            secondaryAccent = Color(0xFFAB3887), dynamicGlassEnabled = false))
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
            val tab = compose.onNodeWithTag("library_tab_0").fetchSemanticsNode().boundsInRoot
            val file = java.io.File.createTempFile("library-selection-", ".png")
            try {
                compose.onNodeWithTag("library_tabs").captureRoboImage(file.absolutePath,
                    roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
                val image = javax.imageio.ImageIO.read(file)
                val fill = colors.accentStops.textFill
                val stops = (0..24).map { step ->
                    val t = step / 24f
                    Color(
                        fill.start.red + (fill.end.red - fill.start.red) * t,
                        fill.start.green + (fill.end.green - fill.start.green) * t,
                        fill.start.blue + (fill.end.blue - fill.start.blue) * t
                    ).toArgb()
                }
                fun channelDistance(pixel: Int, expected: Int, shift: Int): Int =
                    kotlin.math.abs(((pixel shr shift) and 255) - ((expected shr shift) and 255))
                fun isFill(pixel: Int): Boolean = stops.any { expected ->
                    channelDistance(pixel, expected, 16) <= 5 && channelDistance(pixel, expected, 8) <= 5 &&
                        channelDistance(pixel, expected, 0) <= 5
                }
                // Ignore isolated pixels in the outer glass rim with the same shade.
                val filledColumns = (0 until image.width).filter { x ->
                    (0 until image.height).count { y -> isFill(image.getRGB(x, y)) } >= tab.height * .55f
                }
                // The indicator occupies one tab, with pixels lost to corners and label text.
                assertTrue("The accent indicator covers the selected tab", filledColumns.size >= tab.width * .8f)
                val y = (image.height * .25f).toInt()
                assertNotEquals(image.getRGB(filledColumns[filledColumns.size / 4], y),
                    image.getRGB(filledColumns[filledColumns.size * 3 / 4], y))
                return (filledColumns.first() + filledColumns.last()) / 2f
            } finally { file.delete() }
        }
        compose.mainClock.advanceTimeBy(800)
        val start = indicatorCenter()
        compose.onNodeWithText("Recap").performClick()
        compose.onNodeWithText("Recap").assertIsSelected()
        compose.mainClock.advanceTimeByFrame()
        val intermediatePositions = List(5) {
            compose.mainClock.advanceTimeBy(32)
            indicatorCenter()
        }
        compose.mainClock.advanceTimeBy(800)
        val end = indicatorCenter()
        assertTrue("The indicator should slide from $start to $end, sampled $intermediatePositions",
            intermediatePositions.any { it > start + 2 && it < end - 2 })
        compose.runOnIdle {
            colors = LightAppColors.copy(primaryAccent = Color(0xFFB8E9E7),
                secondaryAccent = Color(0xFF79CBC4), dynamicGlassEnabled = false)
        }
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

    @Test fun delayedPeriodChangesKeepThePreviousStatsAndSharePeriodUntilTheLatestDataArrives() {
        var period by mutableStateOf(ListeningPeriod.WEEKLY)
        val weekly = ListeningSummary(60_000, 7, emptyList(), emptyList())
        val yearly = ListeningSummary(180_000, 53, emptyList(), emptyList())
        val loaded = mutableStateMapOf(ListeningPeriod.WEEKLY to weekly)
        var shared: Pair<ListeningSummary, ListeningPeriod>? = null
        content {
            ListeningStatsContent(loaded[period], period, { period = it }, {}, { _, _ -> }, {},
                embedded = true, listState = scrollingFixture(), onShare = { summary, selected -> shared = summary to selected })
        }
        compose.onNodeWithText("Monthly").performClick().assertIsSelected()
        compose.onNodeWithText("7").assertIsDisplayed()
        compose.onNodeWithTag("listening_stats_page").performScrollToKey("share_stats")
        compose.onNodeWithTag("share_listening_stats").performClick()
        compose.runOnIdle { assertEquals(weekly to ListeningPeriod.WEEKLY, shared) }
        compose.onNodeWithTag("listening_stats_page").performScrollToKey("stats_periods")
        compose.onNodeWithText("Yearly").performClick().assertIsSelected()
        compose.runOnIdle { loaded[ListeningPeriod.MONTHLY] = ListeningSummary(120_000, 29, emptyList(), emptyList()) }
        compose.onNodeWithText("7").assertIsDisplayed()
        compose.onNodeWithText("29").assertDoesNotExist()
        compose.runOnIdle { loaded[ListeningPeriod.YEARLY] = yearly }
        compose.onNodeWithText("53").assertIsDisplayed()
        compose.onNodeWithText("7").assertDoesNotExist()
        compose.onNodeWithTag("listening_stats_page").performScrollToKey("share_stats")
        compose.onNodeWithTag("share_listening_stats").performClick()
        compose.runOnIdle { assertEquals(yearly to ListeningPeriod.YEARLY, shared) }
    }

    @Test @OptIn(ExperimentalRoborazziApi::class)
    fun statsCardUsesBothThemeColorsAndKeepsTheLogoOnTheCardSurface() {
        var theme by mutableStateOf(LightAppColors)
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides theme) {
                    ListeningStatsContent(ListeningSummary(0, 0, emptyList(), emptyList()), ListeningPeriod.WEEKLY,
                        {}, {}, { _, _ -> }, {}, embedded = true, listState = scrollingFixture())
                }
            }
        }
        val card = compose.onNodeWithTag("stats_card_Minutes Played").assertIsDisplayed()
        val bounds = card.fetchSemanticsNode().boundsInRoot
        val logo = compose.onNodeWithTag("stats_logo_Minutes Played").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val file = java.io.File.createTempFile("listening-card-", ".png")
        fun captureCard(): java.awt.image.BufferedImage {
            card.captureRoboImage(file.absolutePath, roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
            return javax.imageio.ImageIO.read(file)
        }
        try {
            val original = captureCard()
            val x = (logo.left - bounds.left).toInt()
            val y = (logo.center.y - bounds.top).toInt()
            val edge = with(compose.density) { 2.dp.roundToPx() }
            val gap = with(compose.density) { 5.dp.roundToPx() }
            val nearLogo = java.awt.Color(original.getRGB(x - edge, y))
            val cardSurface = java.awt.Color(original.getRGB(x - gap, y))
            assertEquals("The gradient continues behind the logo", cardSurface.red.toDouble(), nearLogo.red.toDouble(), 5.0)
            assertEquals(cardSurface.green.toDouble(), nearLogo.green.toDouble(), 5.0)
            assertEquals(cardSurface.blue.toDouble(), nearLogo.blue.toDouble(), 5.0)

            compose.runOnIdle {
                theme = theme.copy(secondaryAccent = Color(0xFF8C48B2))
            }
            val recolored = captureCard()
            val sampleX = original.width * 4 / 5
            val sampleY = original.height * 3 / 5
            assertNotEquals("Changing the secondary theme color recolors the card gradient",
                original.getRGB(sampleX, sampleY), recolored.getRGB(sampleX, sampleY))
        } finally {
            file.delete()
        }
    }

    @Test fun portraitStatsUsesTheActiveAppBackground() = assertStatsMatchesAppBackground()

    @Test
    @Config(qualifiers = "w740dp-h420dp-land")
    fun landscapeStatsUsesTheActiveAppBackground() = assertStatsMatchesAppBackground()

    @OptIn(ExperimentalRoborazziApi::class)
    private fun assertStatsMatchesAppBackground() {
        val summary = ListeningSummary(0, 0, emptyList(), emptyList())
        val period = ListeningPeriod.WEEKLY
        val themes = listOf(
            LightAppColors,
            DarkAppColors,
            resolveAppThemeColors(false, ThemePresets.CherryBlossom.toCustomThemeState()),
            DarkAppColors.copy(isAmoled = true, scaffoldBackground = Color.Black)
        )
        var theme by mutableStateOf(themes.first())
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides theme) {
                    ListeningStatsContent(summary, period, {}, {}, { _, _ -> }, {}, embedded = true,
                        listState = scrollingFixture())
                }
            }
        }
        val capture = java.io.File.createTempFile("listening-stats-screen-", ".png")
        try {
            for (colors in themes) {
                compose.runOnIdle { theme = colors }
                compose.onNodeWithTag("listening_stats_page").captureRoboImage(capture.absolutePath,
                    roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
                val page = javax.imageio.ImageIO.read(capture)
                // The gutters show the app background, clear of the text and cards.
                val expected = java.awt.Color(colors.scaffoldBackground.toArgb())
                for (x in listOf(.015, .985)) for (y in listOf(.25, .62, .92)) {
                    val pixel = java.awt.Color(page.getRGB((page.width * x).toInt(), (page.height * y).toInt()))
                    // A landscape card's shadow can darken the nearest gutter by one level.
                    assertEquals("Scaffold red at ($x, $y)", expected.red.toDouble(), pixel.red.toDouble(), 2.0)
                    assertEquals("Scaffold green at ($x, $y)", expected.green.toDouble(), pixel.green.toDouble(), 2.0)
                    assertEquals("Scaffold blue at ($x, $y)", expected.blue.toDouble(), pixel.blue.toDouble(), 2.0)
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
