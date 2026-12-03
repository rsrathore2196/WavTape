package com.example

import android.Manifest
import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.Shadows.shadowOf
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
    fun localFilesCentersAudioAccessAndMovesActionsToItsHeaderMenu() {
        compose.setContent {
            MaterialTheme {
                LibraryScreen(favoriteTracks = emptyList(), playlists = emptyList(), onTrackClick = { _, _ -> },
                    onToggleFavorite = {}, onOpenPlaylist = {}, onCreatePlaylistClick = {})
            }
        }
        val createPlaylist = compose.onNodeWithTag("create_playlist_button").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("local_library_menu").assertDoesNotExist()
        compose.onNodeWithTag("library_tab_2").performClick()
        compose.onNodeWithTag("create_playlist_button").assertDoesNotExist()
        val menu = compose.onNodeWithTag("local_library_menu").assertIsDisplayed()
        val menuBounds = menu.fetchSemanticsNode().boundsInRoot
        assertEquals(createPlaylist.width, menuBounds.width, 1f)
        assertEquals(createPlaylist.height, menuBounds.height, 1f)
        val search = compose.onNodeWithTag("local_search_query").assertIsDisplayed()
        val filters = compose.onNodeWithTag("local_category_pills").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val divider = compose.onNodeWithTag("local_action_divider").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(search.fetchSemanticsNode().boundsInRoot.bottom < filters.bottom)
        assertTrue(filters.bottom <= divider.top)
        assertEquals(filters.center.x, divider.center.x, 1f)

        val access = compose.onNode(hasText("Allow audio access") and hasClickAction()).assertIsDisplayed()
        assertCentered(access)
        val actions = listOf("Add folder", "Open file", "Rescan", "Filters")
        actions.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        menu.performClick()
        actions.forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        listOf("Play all", "Shuffle", "Sort by Title").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        compose.onNodeWithText("Filters").performClick()
        compose.onNodeWithText("Hide non-music audio").assertIsDisplayed()
        compose.onNodeWithText("Back to actions").performClick()
        compose.onNodeWithText("Rescan").performClick()

        compose.waitUntil(5_000) { compose.onAllNodesWithText("0 local tracks").fetchSemanticsNodes().isNotEmpty() }
        val count = compose.onNodeWithTag("local_track_count").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(count.top > access.fetchSemanticsNode().boundsInRoot.bottom)
        assertEquals(filters.center.x, count.center.x, 1f)
        compose.onNodeWithText("Tracks").assertIsSelected()
        compose.onNodeWithText("Folders").performClick().assertIsSelected()
        search.performTextInput("Test song")
        search.assertTextContains("Test song")
        compose.onNodeWithTag("library_tab_0").performClick()
        compose.onNodeWithTag("local_library_menu").assertDoesNotExist()
    }

    @Test fun localFilesCentersTheNoMatchesMessageAfterFiltering() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_AUDIO)
        compose.setContent {
            MaterialTheme {
                LibraryScreen(favoriteTracks = emptyList(), playlists = emptyList(), onTrackClick = { _, _ -> },
                    onToggleFavorite = {}, onOpenPlaylist = {}, onCreatePlaylistClick = {})
            }
        }
        compose.onNodeWithTag("library_tab_2").performClick()
        compose.onNodeWithTag("local_library_menu").performClick()
        compose.onNodeWithText("Filters").performClick()
        compose.onNodeWithText("At least 60s").performClick()
        val message = compose.onNodeWithText("No recordings match these filters.")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("No recordings match these filters.").fetchSemanticsNodes().isNotEmpty() }
        assertCentered(message.assertIsDisplayed())
        compose.onNodeWithText("Allow audio access").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w720dp-h360dp-land")
    fun localFilesAccessStaysBelowSearchControlsOnShortScreens() {
        compose.setContent {
            MaterialTheme {
                LibraryScreen(favoriteTracks = emptyList(), playlists = emptyList(), onTrackClick = { _, _ -> },
                    onToggleFavorite = {}, onOpenPlaylist = {}, onCreatePlaylistClick = {})
            }
        }
        compose.onNodeWithTag("library_tab_2").performClick()
        val divider = compose.onNodeWithTag("local_action_divider").fetchSemanticsNode().boundsInRoot
        val access = compose.onNode(hasText("Allow audio access") and hasClickAction()).assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        assertEquals(divider.center.x, access.center.x, 1f)
        assertTrue(divider.bottom <= access.top)
    }

    private fun assertCentered(node: SemanticsNodeInteraction) {
        val center = compose.onRoot().fetchSemanticsNode().boundsInRoot.center
        val nodeCenter = node.fetchSemanticsNode().boundsInRoot.center
        assertEquals(center.x, nodeCenter.x, 1f)
        assertEquals(center.y, nodeCenter.y, 1f)
    }

}
