package com.example

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.model.MusicTrack
import com.example.ui.components.LocalDynamicGlassEnabled
import com.example.ui.components.LocalVisualEffectsActive
import com.example.ui.screens.LibraryScreen
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.util.LocalArtworkRequestsActive
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h800dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryOnDemandUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun libraryPinUsesOnlyTheCountUntilLikedSongsIsOpened() {
        val favorites = MutableStateFlow(listOf(MusicTrack("liked", "Saved song", "Singer", "Album", 120_000, "", "")))
        var playRequests = 0
        compose.setContent {
            MaterialTheme { CompositionLocalProvider(
                LocalAppColors provides DarkAppColors.copy(dynamicGlassEnabled = false),
                LocalDynamicGlassEnabled provides false, LocalVisualEffectsActive provides false,
                LocalArtworkRequestsActive provides false
            ) {
                LibraryScreen(favoriteTracks = emptyList(), playlists = emptyList(), favoriteTracksState = favorites,
                    favoriteCount = 1, onPlayLikedSongs = { playRequests++ }, onTrackClick = { _, _ -> },
                    onToggleFavorite = {}, onOpenPlaylist = {}, onCreatePlaylistClick = {})
            } }
        }
        compose.onNodeWithText("1 tracks liked").assertIsDisplayed()
        assertEquals(0, favorites.subscriptionCount.value)
        compose.onNodeWithTag("play_liked_songs").performClick()
        compose.runOnIdle { assertEquals(1, playRequests); assertEquals(0, favorites.subscriptionCount.value) }
        compose.onNodeWithTag("open_liked_songs").performClick()
        compose.waitUntil(5_000) { favorites.subscriptionCount.value == 1 }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Saved song").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    @Config(qualifiers = "w320dp-h720dp-port")
    fun localFilesCentersCompactActionsAndKeepsTheTrackCountBelowThem() {
        compose.setContent {
            MaterialTheme {
                LibraryScreen(favoriteTracks = emptyList(), playlists = emptyList(), onTrackClick = { _, _ -> },
                    onToggleFavorite = {}, onOpenPlaylist = {}, onCreatePlaylistClick = {})
            }
        }
        compose.onNodeWithTag("library_tab_2").performClick()
        val search = compose.onNodeWithTag("local_search_query").assertIsDisplayed()
        val filters = compose.onNodeWithTag("local_category_pills").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val divider = compose.onNodeWithTag("local_action_divider").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(search.fetchSemanticsNode().boundsInRoot.bottom < filters.bottom)
        assertTrue(filters.bottom <= divider.top)
        assertEquals(filters.center.x, divider.center.x, 1f)

        val actions = listOf("Allow audio access", "Add folder", "Open file", "Rescan").flatMap { label ->
            compose.onAllNodesWithText(label).fetchSemanticsNodes()
        }.map { it.boundsInRoot }
        assertTrue(actions.size >= 3)
        assertTrue(actions.all { it.top >= divider.bottom })
        actions.groupBy { it.top }.values.forEach { row ->
            assertEquals(filters.center.x, (row.minOf { it.left } + row.maxOf { it.right }) / 2f, 2f)
        }

        compose.waitUntil(5_000) { compose.onAllNodesWithText("0 local tracks").fetchSemanticsNodes().isNotEmpty() }
        val count = compose.onNodeWithTag("local_track_count").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(count.top > actions.maxOf { it.bottom } + 36f)
        assertEquals(filters.center.x, count.center.x, 1f)
        compose.onNodeWithText("Tracks").assertIsSelected()
        compose.onNodeWithText("Folders").performClick().assertIsSelected()
        search.performTextInput("Test song")
        search.assertTextContains("Test song")
    }

}
