package com.example

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.example.data.model.MusicTrack
import com.example.data.repository.*
import com.example.ui.components.LocalDynamicGlassEnabled
import com.example.ui.screens.SearchScreen
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LightAppColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.viewmodel.SearchUiState
import com.example.ui.viewmodel.CatalogSearchState
import com.github.takahirom.roborazzi.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchGenreNavigationTest {
    @get:Rule val compose = createComposeRule()

    private fun recentAlbum(title: String) = requireNotNull(com.example.search.RecentSearchEntry.fromDestination(
        CatalogDestination.Album(CatalogAlbum("MPRE${title.replace(" ", "")}", title, emptyList(), "", "",
            provider = com.example.data.repository.CatalogProvider.YOUTUBE_MUSIC))
    ))

    private fun content(block: @Composable () -> Unit) = compose.setContent {
        MaterialTheme { CompositionLocalProvider(LocalAppColors provides DarkAppColors.copy(dynamicGlassEnabled = false),
            LocalDynamicGlassEnabled provides false, content = block) }
    }

    @Test @Config(qualifiers = "w411dp-h891dp-port")
    fun searchControlsAlignAndKeepTheirActions() = checkSearchControls()
    @Test @Config(qualifiers = "w320dp-h740dp-port")
    fun narrowSearchControlsFitWithoutOverlapping() = checkSearchControls()
    @Test @Config(qualifiers = "w891dp-h411dp-land")
    fun landscapeSearchControlsMatchTheSearchField() = checkSearchControls()

    private fun checkSearchControls() {
        var colors by mutableStateOf(DarkAppColors.copy(dynamicGlassEnabled = false))
        var catalog by mutableStateOf(CatalogSearchState())
        var searched: String? = null
        var remembered: String? = null
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalAppColors provides colors, LocalDynamicGlassEnabled provides false) {
                SearchScreen(SearchUiState(query = "track title"), onQueryChange = { searched = it },
                    onSelectGenre = {}, onTrackClick = { _, _ -> }, onToggleFavorite = {},
                    catalogState = catalog, onSelectType = { catalog = catalog.copy(type = it) },
                    onRememberSearch = { remembered = it })
            }
        } }
        val header = compose.onNodeWithTag("search_fixed_header").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        for (theme in listOf(DarkAppColors, LightAppColors)) {
            compose.runOnIdle { colors = theme.copy(dynamicGlassEnabled = false) }
            val field = compose.onNodeWithTag("search_query_input").fetchSemanticsNode().boundsInRoot
            val filterBar = compose.onNodeWithTag("search_type_filters").assertIsDisplayed()
            val filterBarBounds = filterBar.fetchSemanticsNode().boundsInRoot
            assertEquals(field.left, filterBarBounds.left, 1f)
            assertEquals(field.right, filterBarBounds.right, 1f)
            assertTrue(filterBarBounds.top >= field.bottom)
            val initialVisiblePills = listOf("all", "tracks", "artists").map { tag ->
                compose.onNodeWithTag("filter_pill_$tag").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            }
            initialVisiblePills.zipWithNext().forEach { (left, right) -> assertTrue(left.right < right.left) }
            val action = compose.onNodeWithTag("finish_search_button").assertIsDisplayed()
                .assertWidthIsAtLeast(54.dp).assertHeightIsAtLeast(40.dp)
            val bounds = action.fetchSemanticsNode().boundsInRoot
            assertTrue("Search button must be pill-shaped (wider than tall)", bounds.width > bounds.height)
            assertTrue(bounds.left >= field.left && bounds.right <= field.right)
            val mic = compose.onNodeWithTag("voice_search_button").assertIsDisplayed()
            val micBounds = mic.fetchSemanticsNode().boundsInRoot
            assertTrue("Mic button must sit inside search bar to the left of search button",
                micBounds.left >= field.left && micBounds.right < bounds.left)
            compose.onNodeWithContentDescription("Voice search").assertIsDisplayed()
            compose.onNodeWithContentDescription("Search").assertIsDisplayed()
            action.performClick()
            compose.runOnIdle { assertEquals("track title", searched); assertEquals("track title", remembered) }
            listOf("Tracks", "Artists", "Albums", "Playlists", "Versions", "All").forEach { type ->
                filterBar.performScrollToNode(hasTestTag("filter_pill_${type.lowercase()}"))
                compose.onNodeWithTag("filter_pill_${type.lowercase()}").performClick()
                compose.runOnIdle { assertEquals(type, catalog.type) }
            }
        }
        compose.onNodeWithTag("search_screen").performTouchInput { swipeUp() }
        assertEquals(header, compose.onNodeWithTag("search_fixed_header").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithTag("top_settings_button").assertDoesNotExist()
        compose.onNodeWithText("WavTape").assertDoesNotExist()
        compose.onNodeWithText("Search Online Music").assertIsDisplayed()
        val preview = java.io.File("build/reports/accent-adaptation/search-header.png").apply { parentFile.mkdirs() }
        compose.onRoot().captureRoboImage(preview.absolutePath, roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))

    }

    @Test fun focusedHistoryShowsOnlyRichEntriesAndKeepsNavigationRemovalAndClearWorking() {
        var opened: CatalogDestination? = null
        var remembered: com.example.search.RecentSearchEntry? = null
        var removed: String? = null
        val raw = com.example.search.RecentSearchEntry.rawQuery("Legacy text query")
        var state by mutableStateOf(SearchUiState(recentSearches = listOf(raw.query), recentSearchEntries =
            listOf(raw) + (1..25).map { recentAlbum("Album $it") }))
        content {
            SearchScreen(state, onQueryChange = { state = state.copy(query = it) },
                onSelectGenre = {}, onTrackClick = { _, _ -> }, onToggleFavorite = {},
                onOpenCatalog = { opened = it }, onRememberRecentEntry = { remembered = it },
                onRemoveRecentEntry = { entry ->
                    removed = entry.title
                    state = state.copy(recentSearchEntries = state.recentSearchEntries.filterNot { it.id == entry.id })
                },
                onClearRecentSearches = { state = state.copy(recentSearchEntries = emptyList()) })
        }
        compose.onNodeWithTag("recent_searches_list").assertDoesNotExist()
        compose.onNodeWithTag("search_query_input").performClick().assertIsFocused()
        val list = compose.onNodeWithTag("recent_searches_list").assertIsDisplayed()
        val field = compose.onNodeWithTag("search_query_input").fetchSemanticsNode().boundsInRoot
        val history = list.fetchSemanticsNode().boundsInRoot
        assertTrue(history.top >= field.bottom)
        assertEquals(field.left, history.left, 1f)
        assertEquals(field.right, history.right, 1f)
        compose.onNodeWithText(raw.query).assertDoesNotExist()
        list.performScrollToNode(hasTestTag("recent_search_item_Album 10"))
        compose.onNodeWithTag("recent_search_item_Album 10").assertIsDisplayed()
        compose.onNodeWithTag("recent_search_item_Album 11").assertDoesNotExist()
        compose.onNodeWithTag("remove_recent_search_Album 10").performClick()
        compose.runOnIdle { assertEquals("Album 10", removed); assertNull(opened); assertNull(remembered) }
        compose.onNodeWithTag("search_query_input").assertIsFocused()
        compose.onNodeWithTag("recent_search_item_Album 10").assertDoesNotExist()
        list.performScrollToNode(hasTestTag("recent_search_item_Album 9"))
        compose.onNodeWithTag("recent_search_item_Album 9").performClick()
        compose.runOnIdle {
            assertEquals("MPREAlbum9", (opened as? CatalogDestination.Album)?.album?.id)
            assertEquals("Album 9", remembered?.title)
        }
        list.assertDoesNotExist()
        // Activating the field again brings back recent searches so Clear all works.
        compose.onNodeWithTag("search_query_input").performClick().assertIsFocused()
        list.assertIsDisplayed().performScrollToNode(hasTestTag("clear_recent_searches_button"))
        compose.onNodeWithTag("clear_recent_searches_button").performClick()
        list.assertDoesNotExist()
    }

    @Test fun legacyTextOnlyHistoryDoesNotRenderTheOldList() {
        val query = com.example.search.RecentSearchEntry.rawQuery("Legacy search")
        content {
            SearchScreen(SearchUiState(recentSearches = listOf(query.query), recentSearchEntries = listOf(query)),
                onQueryChange = {}, onSelectGenre = {}, onTrackClick = { _, _ -> }, onToggleFavorite = {})
        }
        compose.onNodeWithTag("search_query_input").performClick().assertIsFocused()
        compose.onNodeWithTag("recent_searches_list").assertDoesNotExist()
    }

    @Test fun historyIsShownWhenEmptyHiddenOnceTypingStartsAndHiddenWhenTabIsInactive() = checkHistoryVisibility()

    @Test @Config(qualifiers = "w891dp-h411dp-land")
    fun landscapeHistoryFitsBelowTheFocusedField() = checkHistoryVisibility()

    private fun checkHistoryVisibility() {
        val track = MusicTrack("yt_result001", "Mix Track", "Artist", "Album", 180000, "", "")
        var state by mutableStateOf(SearchUiState(recentSearchEntries = listOf(recentAlbum("First"), recentAlbum("Second"))))
        var catalog by mutableStateOf(CatalogSearchState())
        var active by mutableStateOf(true)
        content {
            SearchScreen(state, onQueryChange = { q ->
                state = state.copy(query = q)
                catalog = if (q.isBlank()) CatalogSearchState() else CatalogSearchState(
                    query = q,
                    page = CatalogPage(tracks = listOf(track)),
                    display = com.example.ui.viewmodel.CatalogSearchDisplay(songs = listOf(track))
                )
            }, onSelectGenre = {}, onTrackClick = { _, _ -> }, onToggleFavorite = {},
                isScreenActive = active, catalogState = catalog)
        }
        compose.onNodeWithTag("search_query_input").performClick().assertIsFocused()
        val field = compose.onNodeWithTag("search_query_input").fetchSemanticsNode().boundsInRoot
        val history = compose.onNodeWithTag("recent_searches_list").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("History stays below the focused field", history.top >= field.bottom)
        compose.onNodeWithTag("recent_search_item_Second").assertIsDisplayed()

        // Typing even a single letter hides recent searches and prioritizes search results immediately.
        compose.onNodeWithTag("search_query_input").performTextInput("m")
        compose.onNodeWithTag("recent_searches_list").assertDoesNotExist()
        compose.onNodeWithText("Mix Track").assertIsDisplayed()

        // Clearing back to empty while focused shows recent searches again.
        compose.runOnIdle { state = state.copy(query = ""); catalog = CatalogSearchState() }
        compose.onNodeWithTag("recent_searches_list").assertIsDisplayed()

        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithTag("recent_searches_list").assertDoesNotExist()

        compose.onNodeWithTag("search_query_input").performClick()
        compose.onNodeWithTag("recent_searches_list").assertIsDisplayed()
        compose.runOnIdle { active = false }
        compose.onNodeWithTag("recent_searches_list").assertDoesNotExist()
        compose.runOnIdle { active = true }
        compose.onNodeWithTag("recent_searches_list").assertDoesNotExist()
        compose.onNodeWithTag("search_query_input").performClick()
        compose.onNodeWithTag("recent_searches_list").assertIsDisplayed()
        compose.onNodeWithTag("finish_search_button").performClick()
        compose.onNodeWithTag("recent_searches_list").assertDoesNotExist()
    }

    @Test fun swipingDownOnRecentSearchesKeepsKeyboardFocusAndHistoryOpen() {
        var state by mutableStateOf(SearchUiState(recentSearchEntries = (1..10).map { recentAlbum("Album $it") }))
        content {
            SearchScreen(state, onQueryChange = { state = state.copy(query = it) },
                onSelectGenre = {}, onTrackClick = { _, _ -> }, onToggleFavorite = {})
        }
        compose.onNodeWithTag("search_query_input").performClick().assertIsFocused()
        val list = compose.onNodeWithTag("recent_searches_list").assertIsDisplayed()

        // Swiping down from the top of the scrollable history list must not dismiss keyboard/focus.
        list.performTouchInput { swipeDown() }
        compose.waitForIdle()
        compose.onNodeWithTag("search_query_input").assertIsFocused()
        compose.onNodeWithTag("recent_searches_list").assertIsDisplayed()

        // Swiping up and back down inside history must also preserve focus.
        list.performTouchInput { swipeUp() }
        list.performTouchInput { swipeDown() }
        compose.waitForIdle()
        compose.onNodeWithTag("search_query_input").assertIsFocused()
        compose.onNodeWithTag("recent_searches_list").assertIsDisplayed()

        // Even with a short (non-scrollable) history list, swiping down must not dismiss keyboard/focus.
        compose.runOnIdle { state = state.copy(recentSearchEntries = listOf(recentAlbum("One"), recentAlbum("Two"))) }
        compose.onNodeWithTag("recent_searches_list").performTouchInput { swipeDown() }
        compose.waitForIdle()
        compose.onNodeWithTag("search_query_input").assertIsFocused()
        compose.onNodeWithTag("recent_searches_list").assertIsDisplayed()
    }

    @Test fun preImeBackKeyAndImeCloseHideRecentSearchesWhenKeyboardDismisses() {
        var state by mutableStateOf(SearchUiState(recentSearchEntries = listOf(recentAlbum("First"), recentAlbum("Second"))))
        lateinit var hostView: android.view.View
        content {
            hostView = androidx.compose.ui.platform.LocalView.current
            SearchScreen(state, onQueryChange = { state = state.copy(query = it) },
                onSelectGenre = {}, onTrackClick = { _, _ -> }, onToggleFavorite = {})
        }
        // 1. Pre-IME Back key (Android 3-button back while soft keyboard is open)
        compose.onNodeWithTag("search_query_input").performClick()
        compose.onNodeWithTag("recent_searches_list").assertIsDisplayed()
        compose.runOnUiThread {
            hostView.dispatchKeyEventPreIme(
                android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_BACK)
            )
        }
        compose.waitForIdle()
        compose.onNodeWithTag("recent_searches_list").assertDoesNotExist()
        compose.onNodeWithTag("search_query_input").assertIsNotFocused()

        // 2. IME WindowInsets open -> close (Android back gesture / predictive back / keyboard hide button)
        val insetsTarget = (hostView.parent as? android.view.View) ?: hostView
        compose.onNodeWithTag("search_query_input").performClick()
        compose.onNodeWithTag("recent_searches_list").assertIsDisplayed()
        compose.runOnUiThread {
            val imeOpen = androidx.core.view.WindowInsetsCompat.Builder()
                .setInsets(androidx.core.view.WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.of(0, 0, 0, 600))
                .setVisible(androidx.core.view.WindowInsetsCompat.Type.ime(), true)
                .build()
            androidx.core.view.ViewCompat.dispatchApplyWindowInsets(insetsTarget, imeOpen)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("recent_searches_list").assertIsDisplayed()
        compose.runOnUiThread {
            val imeClosed = androidx.core.view.WindowInsetsCompat.Builder()
                .setInsets(androidx.core.view.WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.NONE)
                .setVisible(androidx.core.view.WindowInsetsCompat.Type.ime(), false)
                .build()
            androidx.core.view.ViewCompat.dispatchApplyWindowInsets(insetsTarget, imeClosed)
        }
        compose.waitForIdle()
        compose.onNodeWithTag("recent_searches_list").assertDoesNotExist()
        compose.onNodeWithTag("search_query_input").assertIsNotFocused()
    }

    @Test fun genreOpensItsOwnPageWithPlayableSongsAlbumsAndBackNavigation() {
        val track = MusicTrack("yt_abcdefghijk", "Pop Song", "Artist", "Pop Album", 180000, "", "")
        val album = CatalogAlbum("pop_album", "Pop Album", listOf(CatalogArtist("artist", "Artist")), "", "2026")
        val results = SearchResultCategory(songs = listOf(track), catalogAlbums = listOf(album))
        val category = ExploreCategory("Pop", "FEmusic_pop", kind = ExploreCategoryKind.GENRE)
        var state by mutableStateOf(SearchUiState(exploreIndexReady = true, exploreCategories = listOf(category)))
        var played: MusicTrack? = null
        var queue: List<MusicTrack> = emptyList()
        var opened: CatalogDestination? = null
        content {
            SearchScreen(state, onQueryChange = {},
                onSelectGenre = { state = state.copy(selectedGenre = it, result = if (it == "All") SearchResultCategory() else results) },
                onTrackClick = { song, songs -> played = song; queue = songs }, onToggleFavorite = {},
                onOpenCatalog = { opened = it })
        }
        compose.onNodeWithTag("search_screen").performScrollToNode(hasTestTag("explore_chip_${category.key}"))
        compose.onNodeWithTag("explore_chip_${category.key}").performClick()
        compose.onNodeWithTag("genre_results_page").assertExists()
        compose.onNodeWithTag("search_screen").assertDoesNotExist()
        compose.onNodeWithText("Explore Genres").assertDoesNotExist()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Pop").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(Typography().titleLarge.fontSize.value * 1.2f, layouts.single().layoutInput.style.fontSize.value, .01f)
        compose.onNodeWithText("Pop Song").performClick()
        compose.runOnIdle { assertEquals(track, played); assertEquals(listOf(track), queue) }
        compose.onNodeWithTag("genre_results_page").performScrollToNode(hasText("Pop Album"))
        compose.onNodeWithText("Pop Album").performClick()
        compose.runOnIdle { assertEquals(CatalogDestination.Album(album), opened) }
        compose.onNodeWithTag("back_to_all_genres_button").assertDoesNotExist()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithTag("search_screen").assertExists()
        compose.onNodeWithTag("genre_results_page").assertDoesNotExist()
        compose.onNodeWithTag("explore_chip_${category.key}").assertIsDisplayed()
    }

    @Test fun voiceSearchMicButtonLaunchesSpeechRecognizerAndExecutesRecognizedTrackQuery() {
        var launchedIntent: android.content.Intent? = null
        var searched: String? = null
        var remembered: String? = null
        val registry = object : androidx.activity.result.ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: androidx.activity.result.contract.ActivityResultContract<I, O>,
                input: I,
                options: androidx.core.app.ActivityOptionsCompat?
            ) {
                launchedIntent = input as? android.content.Intent
                val resultIntent = android.content.Intent().putStringArrayListExtra(
                    android.speech.RecognizerIntent.EXTRA_RESULTS,
                    arrayListOf("  Blinding Lights  ")
                )
                dispatchResult(
                    requestCode,
                    androidx.activity.result.ActivityResult(android.app.Activity.RESULT_OK, resultIntent)
                )
            }
        }
        val owner = object : androidx.activity.result.ActivityResultRegistryOwner {
            override val activityResultRegistry: androidx.activity.result.ActivityResultRegistry = registry
        }
        content {
            val locale = java.util.Locale.forLanguageTag("pt-BR")
            val config = android.content.res.Configuration(LocalConfiguration.current).apply { setLocale(locale) }
            CompositionLocalProvider(
                androidx.activity.compose.LocalActivityResultRegistryOwner provides owner,
                LocalConfiguration provides config
            ) {
                SearchScreen(
                    SearchUiState(query = ""),
                    onQueryChange = { searched = it },
                    onSelectGenre = {},
                    onTrackClick = { _, _ -> },
                    onToggleFavorite = {},
                    onRememberSearch = { remembered = it }
                )
            }
        }
        compose.onNodeWithTag("voice_search_button").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertNotNull("Mic button must launch speech recognizer intent", launchedIntent)
            assertEquals(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH, launchedIntent?.action)
            assertEquals(
                android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                launchedIntent?.getStringExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL)
            )
            assertEquals("pt-BR", launchedIntent?.getStringExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE))
            assertEquals("Blinding Lights", searched)
            assertEquals("Blinding Lights", remembered)
        }
    }

    @Test fun rapidTypingWithDelayedSearchStateEchoesPreservesCharacterOrderAndCursor() {
        var state by mutableStateOf(SearchUiState(query = ""))
        val emitted = mutableListOf<String>()
        var submitted: String? = null
        content {
            SearchScreen(
                state,
                onQueryChange = { q -> emitted += q },
                onSelectGenre = {},
                onTrackClick = { _, _ -> },
                onToggleFavorite = {},
                onRememberSearch = { submitted = it }
            )
        }
        val input = compose.onNodeWithTag("search_query_input")
        input.performClick().assertIsFocused()

        // Simulate rapid typing while ViewModel's background-dispatched searchState.query
        // lags 1-2 frames behind and echoes stale prefixes between keystrokes.
        input.performTextInput("s")
        input.performTextInput("o")
        compose.runOnIdle { state = state.copy(query = "s") } // stale echo for "s"
        compose.waitForIdle()

        input.performTextInput("n")
        compose.runOnIdle { state = state.copy(query = "so") } // stale echo for "so"
        compose.waitForIdle()

        input.performTextInput("g")
        compose.runOnIdle { state = state.copy(query = "son") } // stale echo for "son"
        compose.waitForIdle()

        input.assertTextContains("song")
        compose.onNodeWithTag("finish_search_button").performClick()
        compose.runOnIdle {
            assertEquals("song", submitted)
            assertEquals("song", emitted.last())
        }
    }

    @Test fun explicitClearDoesNotAllowAnOlderQueryEchoToRestoreText() {
        var state by mutableStateOf(SearchUiState())
        val emitted = mutableListOf<String>()
        content {
            SearchScreen(state, onQueryChange = { emitted += it }, onSelectGenre = {},
                onTrackClick = { _, _ -> }, onToggleFavorite = {})
        }
        val input = compose.onNodeWithTag("search_query_input")
        input.performClick().performTextInput("m")
        compose.runOnIdle { state = state.copy(query = "m") }
        input.performTextInput("o")
        input.assertTextContains("mo")
        compose.onNodeWithContentDescription("Clear").performClick()
        compose.runOnIdle {
            assertEquals(listOf("m", "mo", ""), emitted)
            state = state.copy(query = "mo")
        }
        input.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.onNodeWithText("Explore Genres").assertIsDisplayed()
        compose.runOnIdle { state = state.copy(query = "") }
        input.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        compose.runOnIdle { state = state.copy(query = "new selection") }
        input.assertTextContains("new selection")
    }
}
