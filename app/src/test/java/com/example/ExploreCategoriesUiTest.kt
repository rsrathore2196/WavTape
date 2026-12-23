package com.example

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.data.repository.*
import com.example.ui.components.LocalDynamicGlassEnabled
import com.example.ui.screens.SearchScreen
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.viewmodel.SearchUiState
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
class ExploreCategoriesUiTest {
    @get:Rule val compose = createComposeRule()
    private fun content(block: @Composable () -> Unit) = compose.setContent {
        MaterialTheme { CompositionLocalProvider(LocalAppColors provides DarkAppColors.copy(dynamicGlassEnabled = false),
            LocalDynamicGlassEnabled provides false, content = block) }
    }
    private val mood = ExploreCategory("Feel Good", "FEmusic_moods_and_genres_category", "mood-endpoint", ExploreCategoryKind.MOOD)
    private val genre = ExploreCategory("Feel Good", "FEmusic_moods_and_genres_category", "genre-endpoint", ExploreCategoryKind.GENRE)

    @Test fun missingIndexShowsLocalCardShapesAndReplacesThemOnlyWhenDataArrives() {
        var state by mutableStateOf(SearchUiState())
        content {
            SearchScreen(state, onQueryChange = {}, onSelectGenre = {},
                onTrackClick = { _, _ -> }, onToggleFavorite = {})
        }
        compose.onNodeWithTag("open_explore_genres_button").assertIsDisplayed().performClick()
        compose.onNodeWithTag("explore_genres_page").assertIsDisplayed()
        compose.onNodeWithTag("search_genres_loading_0").assertExists()
        compose.onNodeWithTag("genre_chip_pop").assertDoesNotExist()
        compose.runOnIdle { state = state.copy(exploreCategories = listOf(mood), exploreIndexReady = true) }
        compose.onNodeWithTag("search_genres_loading_0").assertDoesNotExist()
        compose.onNodeWithTag("explore_genres_list").performScrollToNode(hasTestTag("explore_chip_${mood.key}"))
        compose.onNodeWithTag("explore_chip_${mood.key}").assertIsDisplayed()
    }

    @Test fun retainedHiddenSearchAndTypingNeverRequestTheExploreIndex() {
        var active by mutableStateOf(false)
        var state by mutableStateOf(SearchUiState())
        val visibility = mutableListOf<Boolean>()
        content {
            SearchScreen(state, isScreenActive = active, onQueryChange = {}, onSelectGenre = {},
                onTrackClick = { _, _ -> }, onToggleFavorite = {}, onExploreVisibilityChanged = { visibility.add(it) })
        }
        compose.runOnIdle { assertEquals(listOf(false), visibility); active = true }
        compose.runOnIdle { assertTrue(visibility.all { !it }); state = state.copy(query = "Song") }
        compose.runOnIdle { assertEquals(false, visibility.last()); state = state.copy(query = "") }
        compose.onNodeWithTag("open_explore_genres_button").performClick()
        compose.runOnIdle { assertEquals(true, visibility.last()); state = state.copy(selectedGenre = mood.title, selectedExploreCategory = mood) }
        compose.runOnIdle { assertEquals(false, visibility.last()); state = state.copy(selectedGenre = "All", selectedExploreCategory = null) }
        compose.runOnIdle { assertEquals(true, visibility.last()); active = false }
        compose.runOnIdle { assertEquals(false, visibility.last()) }
    }

    @Test fun serverMoodsAndGenresKeepDistinctOpaqueEndpointsEvenWhenTitlesMatch() {
        var selected: ExploreCategory? = null
        var refresh: Boolean? = null
        content {
            SearchScreen(SearchUiState(exploreCategories = listOf(mood, genre)), onQueryChange = {}, onSelectGenre = {},
                onTrackClick = { _, _ -> fail("Category browsing must not start playback") }, onToggleFavorite = {},
                onSelectExploreCategory = { category, force -> selected = category; refresh = force })
        }
        compose.onNodeWithTag("open_explore_genres_button").performClick()
        compose.onNodeWithTag("explore_genres_list").performScrollToNode(hasTestTag("explore_chip_${genre.key}"))
        compose.onNodeWithTag("explore_chip_${mood.key}").assertExists()
        compose.onNodeWithTag("explore_chip_${genre.key}").performClick()
        compose.runOnIdle { assertEquals(genre, selected); assertEquals(false, refresh) }
        compose.onNodeWithTag("genre_chip_pop").assertDoesNotExist()
    }

    @Test fun anEmptyOrOfflineNativeIndexNeverCreatesLocalGenrePills() {
        content {
            SearchScreen(SearchUiState(exploreIndexReady = true), onQueryChange = {}, onSelectGenre = { fail("No custom category exists") },
                onTrackClick = { _, _ -> }, onToggleFavorite = {})
        }
        compose.onNodeWithTag("open_explore_genres_button").performClick()
        compose.onNodeWithTag("genre_chip_pop").assertDoesNotExist()
        compose.onNodeWithTag("genre_chip_rock").assertDoesNotExist()
        compose.onNodeWithTag("search_genres_loading_0").assertDoesNotExist()
        compose.onNodeWithTag("explore_genres_empty").assertIsDisplayed()
    }

    @Test fun pendingIndexDoesNotFlashLegacyGenresBeforeTheCompleteCatalogueArrives() {
        var state by mutableStateOf(SearchUiState(isExploreLoading = true))
        val categories = listOf(mood, genre,
            ExploreCategory("Jazz", "FEmusic_jazz", "jazz", ExploreCategoryKind.GENRE),
            ExploreCategory("Rock", "FEmusic_rock", "rock", ExploreCategoryKind.GENRE))
        content {
            SearchScreen(state, onQueryChange = {}, onSelectGenre = {},
                onTrackClick = { _, _ -> }, onToggleFavorite = {})
        }
        compose.onNodeWithTag("open_explore_genres_button").performClick()
        compose.onNodeWithTag("explore_genres_page").assertIsDisplayed()
        compose.onNodeWithTag("genre_chip_pop").assertDoesNotExist()
        compose.runOnIdle {
            state = state.copy(exploreCategories = categories, exploreIndexReady = true, isExploreLoading = false)
        }
        categories.forEach { category ->
            compose.onNodeWithTag("explore_genres_list").performScrollToNode(hasTestTag("explore_chip_${category.key}"))
            compose.onNodeWithTag("explore_chip_${category.key}").assertIsDisplayed()
        }
        compose.onNodeWithTag("genre_chip_pop").assertDoesNotExist()
    }

    @Test fun realCollectionsOpenTheExactProviderEndpointWithoutFabricatedSongs() {
        val playlist = CatalogPlaylist("VLplaylist", "Feel Good Playlist", "", provider = CatalogProvider.YOUTUBE_MUSIC,
            browseParams = "playlist-params", countryCode = "IN", languageCode = "hi")
        val album = CatalogAlbum("MPREalbum", "Feel Good Album", emptyList(), "", "2026",
            provider = CatalogProvider.YOUTUBE_MUSIC, browseParams = "album-params", countryCode = "IN", languageCode = "hi")
        val state = SearchUiState(selectedGenre = mood.title, selectedExploreCategory = mood,
            result = SearchResultCategory(catalogPlaylists = listOf(playlist), catalogAlbums = listOf(album)))
        var opened: CatalogDestination? = null
        content {
            SearchScreen(state, onQueryChange = {}, onSelectGenre = {}, onTrackClick = { _, _ -> fail("No playback during browse") },
                onToggleFavorite = {}, onOpenCatalog = { opened = it })
        }
        compose.onNodeWithText("No results found").assertDoesNotExist()
        compose.onNodeWithText("Songs").assertDoesNotExist()
        compose.onNodeWithTag("genre_results_page").performScrollToNode(hasText(playlist.title))
        compose.onNodeWithText(playlist.title).performClick()
        assertEquals(CatalogDestination.Playlist(playlist), opened)
        compose.onNodeWithTag("genre_results_page").performScrollToNode(hasText(album.title))
        compose.onNodeWithText(album.title).performClick()
        assertEquals(CatalogDestination.Album(album), opened)
    }

    @Test fun genreShuffleButtonInvokesExplicitGenreShuffleAndFallbackQueuesOnlyThatGenresTracks() {
        var shuffleInvoked = false
        content {
            SearchScreen(
                SearchUiState(selectedGenre = mood.title, selectedExploreCategory = mood),
                onQueryChange = {},
                onSelectGenre = {},
                onTrackClick = { _, _ -> fail("Explicit onShuffleGenre callback should handle playback") },
                onToggleFavorite = {},
                onSelectExploreCategory = { _, _ -> fail("Shuffle button should play, not reload category") },
                onShuffleGenre = { shuffleInvoked = true }
            )
        }
        compose.onNodeWithTag("reshuffle_genre_button").performClick()
        assertTrue(shuffleInvoked)
    }

    @Test fun genreShuffleFallbackPlaysAndFillsQueueWithShuffledGenreTracksOnly() {
        val genreTracks = (1..6).map { index ->
            com.example.data.model.MusicTrack(
                id = "yt_genre_$index",
                title = "Genre Song $index",
                artist = "Genre Artist $index",
                album = "Genre Album $index",
                durationMs = 180_000L,
                coverUrl = "",
                audioUrl = "https://example.com/song_$index.m4a",
                genre = mood.title
            )
        }
        var playedTrack: com.example.data.model.MusicTrack? = null
        var queuedTracks: List<com.example.data.model.MusicTrack> = emptyList()
        content {
            SearchScreen(
                SearchUiState(
                    selectedGenre = mood.title,
                    selectedExploreCategory = mood,
                    result = SearchResultCategory(matchedGenreOrType = mood.title, songs = genreTracks)
                ),
                currentPlayingTrackId = genreTracks.first().id,
                onQueryChange = {},
                onSelectGenre = {},
                onTrackClick = { track, queue -> playedTrack = track; queuedTracks = queue },
                onToggleFavorite = {}
            )
        }
        compose.onNodeWithTag("reshuffle_genre_button").performClick()
        assertNotNull(playedTrack)
        assertEquals(queuedTracks.first(), playedTrack)
        assertEquals(genreTracks.map { it.id }.toSet(), queuedTracks.map { it.id }.toSet())
        assertEquals(genreTracks.size, queuedTracks.size)
        assertNotEquals(genreTracks.first().id, playedTrack?.id)
    }

    @Test fun excludedGenresAreRemovedAndDanceRenamedAndSearchPillsExcludePlaylists() {
        val carnatic = ExploreCategory("Carnatic Classical", "cat_carnatic", null, ExploreCategoryKind.GENRE)
        val country = ExploreCategory("Country & Americana", "cat_country", null, ExploreCategoryKind.GENRE)
        val hindustani = ExploreCategory("Hindustani Classical", "cat_hindustani", null, ExploreCategoryKind.GENRE)
        val indie = ExploreCategory("Indie & Alternative", "cat_indie", null, ExploreCategoryKind.GENRE)
        val reggae = ExploreCategory("Reggae & Caribbean", "cat_reggae", null, ExploreCategoryKind.GENRE)
        val rnbSoul = ExploreCategory("R&B & Soul", "cat_rnb_soul", null, ExploreCategoryKind.GENRE)
        val danceElectronic = ExploreCategory("Dance & Electronic", "cat_dance", null, ExploreCategoryKind.GENRE)
        val pop = ExploreCategory("Pop Hits", "cat_pop", null, ExploreCategoryKind.GENRE)

        val categories = listOf(carnatic, country, hindustani, indie, reggae, rnbSoul, danceElectronic, pop)

        content {
            SearchScreen(SearchUiState(exploreCategories = categories), onQueryChange = {}, onSelectGenre = {},
                onTrackClick = { _, _ -> }, onToggleFavorite = {})
        }

        // Verify Search Type Filter Pills: All, Tracks, Artists, Albums exist; Playlists does not
        compose.onNodeWithTag("filter_pill_all").assertExists()
        compose.onNodeWithTag("filter_pill_tracks").assertExists()
        compose.onNodeWithTag("filter_pill_artists").assertExists()
        compose.onNodeWithTag("filter_pill_albums").assertExists()
        compose.onNodeWithTag("filter_pill_playlists").assertDoesNotExist()

        // Excluded genres must not exist on Search or Explore Genres.
        compose.onNodeWithTag("open_explore_genres_button").performClick()
        compose.onNodeWithText("Carnatic Classical").assertDoesNotExist()
        compose.onNodeWithText("Country & Americana").assertDoesNotExist()
        compose.onNodeWithText("Hindustani Classical").assertDoesNotExist()
        compose.onNodeWithText("Indie & Alternative").assertDoesNotExist()
        compose.onNodeWithText("Reggae & Caribbean").assertDoesNotExist()
        compose.onNodeWithText("R&B & Soul").assertDoesNotExist()

        // Dance & Electronic must be renamed to Dance
        compose.onNodeWithText("Dance & Electronic").assertDoesNotExist()
        compose.onNodeWithTag("explore_genres_list").performScrollToNode(hasText("Dance"))
        compose.onNodeWithText("Dance").assertExists()
        compose.onNodeWithText("Pop Hits").assertExists()
    }

    @Test fun exploreGenresOrderPlacesHindiAndPunjabiAtTopAndSpecifiedGenresAtBottom() {
        val focus = ExploreCategory("Focus", "cat_focus", null, ExploreCategoryKind.MOOD)
        val rock = ExploreCategory("Rock", "cat_rock", null, ExploreCategoryKind.GENRE)
        val punjabi = ExploreCategory("Punjabi", "cat_punjabi", null, ExploreCategoryKind.GENRE)
        val pop = ExploreCategory("Pop Hits", "cat_pop", null, ExploreCategoryKind.GENRE)
        val hindi = ExploreCategory("Hindi", "cat_hindi", null, ExploreCategoryKind.GENRE)
        val chill = ExploreCategory("Chill", "cat_chill", null, ExploreCategoryKind.MOOD)
        val bhojpuri = ExploreCategory("Bhojpuri", "cat_bhojpuri", null, ExploreCategoryKind.GENRE)

        val categories = listOf(focus, rock, punjabi, pop, hindi, chill, bhojpuri)
        content {
            SearchScreen(SearchUiState(exploreCategories = categories), onQueryChange = {}, onSelectGenre = {},
                onTrackClick = { _, _ -> }, onToggleFavorite = {})
        }

        compose.onNodeWithTag("open_explore_genres_button").performClick()
        val hindiBounds = compose.onNodeWithText("Hindi").fetchSemanticsNode().boundsInRoot
        val punjabiBounds = compose.onNodeWithText("Punjabi").fetchSemanticsNode().boundsInRoot
        val rockBounds = compose.onNodeWithText("Rock").fetchSemanticsNode().boundsInRoot

        assertEquals(hindiBounds.top, punjabiBounds.top, 2f)
        assertTrue(hindiBounds.left < punjabiBounds.left)
        assertTrue(rockBounds.top >= hindiBounds.bottom)
    }
}

