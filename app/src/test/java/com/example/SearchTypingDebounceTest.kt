package com.example

import android.app.Application
import com.example.data.local.PlaybackIntegrationSettings
import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogPage
import com.example.data.repository.CatalogRepository
import com.example.playback.AudioQualityCeiling
import com.example.playback.PlaybackSourcePolicy
import com.example.search.RecentSearchEntry
import com.example.search.SearchSuggestionService
import com.example.ui.viewmodel.CatalogBrowserState
import com.example.ui.viewmodel.SEARCH_AUTOCOMPLETE_DEBOUNCE_MS
import com.example.ui.viewmodel.SEARCH_LIVE_MEDIA_DEBOUNCE_MS
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class SearchTypingDebounceTest {
    private fun track(id: String, title: String) =
        MusicTrack(id, title, "Artist", "Album", 180000, "", "")

    private fun page(query: String) = CatalogPage(tracks = listOf(track("yt_$query", query)))

    private fun suggestionsJson(query: String, mediaCount: Int = 18): String {
        val mediaRows = (1..mediaCount).joinToString(",") { i ->
            val vid = "abcdefgh${i.toString().padStart(3, '0')}"
            """
            {
              "musicResponsiveListItemRenderer": {
                "playlistItemData": { "videoId": "$vid" },
                "flexColumns": [
                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "$query Track $i", "navigationEndpoint": { "watchEndpoint": { "videoId": "$vid" } } }] } } },
                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Song" }, { "text": " • " }, { "text": "Artist $i" }, { "text": " • " }, { "text": "3:10" }] } } }
                ]
              }
            }
            """.trimIndent()
        }
        val comma = if (mediaRows.isNotEmpty()) ",$mediaRows" else ""
        return """
        {
          "contents": [{
            "searchSuggestionsSectionRenderer": {
              "contents": [
                { "searchSuggestionRenderer": { "suggestion": { "runs": [{ "text": "$query lights" }] } } },
                { "searchSuggestionRenderer": { "suggestion": { "runs": [{ "text": "$query remix" }] } } }
                $comma
              ]
            }
          }]
        }
        """.trimIndent()
    }

    private fun fallbackMediaJson(query: String): String = """
    {
      "contents": {
        "tabbedSearchResultsRenderer": {
          "tabs": [{
            "tabRenderer": {
              "content": {
                "sectionListRenderer": {
                  "contents": [{
                    "musicShelfRenderer": {
                      "title": { "runs": [{ "text": "Songs" }] },
                      "contents": [{
                        "musicResponsiveListItemRenderer": {
                          "playlistItemData": { "videoId": "fallback001" },
                          "flexColumns": [
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "$query Fallback Hit", "navigationEndpoint": { "watchEndpoint": { "videoId": "fallback001" } } }] } } },
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Song" }, { "text": " • " }, { "text": "Fallback Artist" }, { "text": " • " }, { "text": "3:20" }] } } }
                          ]
                        }
                      }]
                    }
                  }]
                }
              }
            }
          }]
        }
      }
    }
    """.trimIndent()

    @Test
    fun threeStagePipelineShowsRecentAt0msTextAt180msAndLiveMediaAt350msWithSharedResponse() = runTest {
        val fullSearchCalls = mutableListOf<String>()
        var suggestionCalls = 0
        var fallbackCalls = 0
        val suggestionService = SearchSuggestionService(
            ioDispatcher = StandardTestDispatcher(testScheduler),
            parsingDispatcher = StandardTestDispatcher(testScheduler),
            fetchSuggestionsJson = { query, _, _ ->
                suggestionCalls++
                suggestionsJson(query, mediaCount = 18)
            },
            fetchAnonymousMediaJson = { query, _, _ ->
                fallbackCalls++
                fallbackMediaJson(query)
            }
        )
        val browser = CatalogBrowserState(
            repository = CatalogRepository(),
            scope = backgroundScope,
            catalogSearch = { query, _, _, _ -> fullSearchCalls.add(query); page(query) },
            preparationDispatcher = StandardTestDispatcher(testScheduler),
            suggestionService = suggestionService,
            recentEntriesProvider = { listOf(RecentSearchEntry.rawQuery("Blinding Lights")) },
            observeAccountChanges = false
        )

        // Stage 0 (0 ms): immediate matching recent searches without hitting network
        browser.queryChanged("Blin")
        runCurrent()
        assertTrue(browser.search.value.isTypingPreview)
        assertEquals(listOf("Blinding Lights"), browser.search.value.textSuggestions.map { it.text })
        assertTrue(browser.search.value.liveMediaSuggestions.isEmpty())
        assertEquals(0, suggestionCalls)
        assertTrue(fullSearchCalls.isEmpty())

        // Before 180 ms: still no suggestion network request
        advanceTimeBy(SEARCH_AUTOCOMPLETE_DEBOUNCE_MS - 1)
        runCurrent()
        assertEquals(0, suggestionCalls)

        // Stage 1 (180 ms): lightweight text autocomplete fetched once; live media waits for 350 ms
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, suggestionCalls)
        assertTrue(browser.search.value.textSuggestions.any { it.text == "Blin lights" })
        assertTrue("Live media should wait until 350 ms stage", browser.search.value.liveMediaSuggestions.isEmpty())

        // Stage 2 (350 ms): publishes live media capped at 15 WITHOUT duplicating the suggestion request
        advanceTimeBy(SEARCH_LIVE_MEDIA_DEBOUNCE_MS - SEARCH_AUTOCOMPLETE_DEBOUNCE_MS)
        runCurrent()
        assertEquals("Shared response must not issue duplicate requests", 1, suggestionCalls)
        assertEquals("Sufficient media suggestions must not trigger fallback", 0, fallbackCalls)
        assertEquals(15, browser.search.value.liveMediaSuggestions.size)
        assertTrue("Typing preview must not trigger full catalog search automatically", fullSearchCalls.isEmpty())
    }

    @Test
    fun insufficientMediaSuggestionsTriggerAnonymousMediaFallbackAt350ms() = runTest {
        var fallbackCalls = 0
        val suggestionService = SearchSuggestionService(
            ioDispatcher = StandardTestDispatcher(testScheduler),
            parsingDispatcher = StandardTestDispatcher(testScheduler),
            fetchSuggestionsJson = { query, _, _ -> suggestionsJson(query, mediaCount = 0) },
            fetchAnonymousMediaJson = { query, _, _ ->
                fallbackCalls++
                fallbackMediaJson(query)
            }
        )
        val browser = CatalogBrowserState(
            repository = CatalogRepository(),
            scope = backgroundScope,
            catalogSearch = { query, _, _, _ -> page(query) },
            preparationDispatcher = StandardTestDispatcher(testScheduler),
            suggestionService = suggestionService,
            observeAccountChanges = false
        )

        browser.queryChanged("Starboy")
        advanceTimeBy(SEARCH_LIVE_MEDIA_DEBOUNCE_MS)
        runCurrent()
        assertEquals(1, fallbackCalls)
        assertTrue(browser.search.value.liveMediaSuggestions.any { it.title == "Starboy Fallback Hit" })
    }

    @Test
    fun continuousTypingCancelsPendingStagesAndOnlyFetchesFinalQuery() = runTest {
        val requestedSuggestions = mutableListOf<String>()
        val suggestionService = SearchSuggestionService(
            ioDispatcher = StandardTestDispatcher(testScheduler),
            parsingDispatcher = StandardTestDispatcher(testScheduler),
            fetchSuggestionsJson = { query, _, _ ->
                requestedSuggestions += query
                suggestionsJson(query, mediaCount = 4)
            },
            fetchAnonymousMediaJson = { _, _, _ -> "{}" }
        )
        val browser = CatalogBrowserState(
            repository = CatalogRepository(),
            scope = backgroundScope,
            catalogSearch = { query, _, _, _ -> page(query) },
            preparationDispatcher = StandardTestDispatcher(testScheduler),
            suggestionService = suggestionService,
            observeAccountChanges = false
        )
        browser.queryChanged("S")
        runCurrent()
        advanceTimeBy(100)
        browser.queryChanged("So")
        runCurrent()
        advanceTimeBy(100)
        browser.queryChanged("Song")
        runCurrent()
        advanceTimeBy(SEARCH_LIVE_MEDIA_DEBOUNCE_MS)
        runCurrent()
        assertEquals(listOf("Song"), requestedSuggestions)
        assertEquals("Song Track 1", browser.search.value.liveMediaSuggestions.first().title)
    }

    @Test
    fun clearingTheQueryCancelsPendingSuggestionsAndResetsState() = runTest {
        val calls = mutableListOf<String>()
        val suggestionService = SearchSuggestionService(
            ioDispatcher = StandardTestDispatcher(testScheduler),
            parsingDispatcher = StandardTestDispatcher(testScheduler),
            fetchSuggestionsJson = { query, _, _ ->
                calls.add("suggest:$query")
                suggestionsJson(query, mediaCount = 3)
            },
            fetchAnonymousMediaJson = { _, _, _ -> "{}" }
        )
        val browser = CatalogBrowserState(
            repository = CatalogRepository(),
            scope = backgroundScope,
            catalogSearch = { query, _, _, _ -> calls.add(query); page(query) },
            preparationDispatcher = StandardTestDispatcher(testScheduler),
            suggestionService = suggestionService,
            observeAccountChanges = false
        )
        browser.queryChanged("Song")
        runCurrent()
        advanceTimeBy(SEARCH_AUTOCOMPLETE_DEBOUNCE_MS - 10)
        browser.queryChanged("")
        advanceTimeBy(SEARCH_LIVE_MEDIA_DEBOUNCE_MS)
        runCurrent()
        assertTrue(calls.isEmpty())
        assertEquals("", browser.search.value.query)
        assertTrue(browser.search.value.page.tracks.isEmpty())
        assertTrue(browser.search.value.textSuggestions.isEmpty())
        assertTrue(browser.search.value.liveMediaSuggestions.isEmpty())
        assertFalse(browser.search.value.loading)
        assertFalse(browser.search.value.isTypingPreview)
    }

    @Test
    fun submitSearchExecutesFullSearchImmediatelyWithZeroDebounce() = runTest {
        val calls = mutableListOf<String>()
        val browser = CatalogBrowserState(
            repository = CatalogRepository(),
            scope = backgroundScope,
            catalogSearch = { query, _, _, _ -> calls.add(query); page(query) },
            preparationDispatcher = StandardTestDispatcher(testScheduler),
            observeAccountChanges = false
        )
        browser.submitSearch("Starboy")
        runCurrent()
        assertEquals(listOf("Starboy"), calls)
        assertFalse(browser.search.value.isTypingPreview)
        assertEquals("Starboy", browser.search.value.page.tracks.single().title)
    }

    @Test
    fun resultsFromAnObsoleteUncooperativeRequestCannotReplaceTheNewQuery() = runTest {
        val releaseOld = CompletableDeferred<Unit>()
        val oldStarted = CompletableDeferred<Unit>()
        val browser = CatalogBrowserState(
            repository = CatalogRepository(),
            scope = backgroundScope,
            catalogSearch = { query, _, _, partial ->
                if (query == "Old") {
                    oldStarted.complete(Unit)
                    withContext(NonCancellable) { releaseOld.await(); partial(page(query)) }
                }
                page(query)
            },
            preparationDispatcher = StandardTestDispatcher(testScheduler),
            observeAccountChanges = false
        )
        try {
            browser.submitSearch("Old")
            runCurrent()
            assertTrue(oldStarted.isCompleted)
            browser.submitSearch("Current")
            runCurrent()
            releaseOld.complete(Unit)
            runCurrent()
            assertEquals("Current", browser.search.value.query)
            assertEquals("Current", browser.search.value.page.tracks.single().title)
        } finally {
            releaseOld.complete(Unit)
        }
    }

    @Test
    fun sourceAndAddonChangesDoNotTriggerAddonLookupDuringTypingPreview() = runTest {
        val browser = CatalogBrowserState(
            repository = CatalogRepository(),
            scope = backgroundScope,
            addonSearch = { _, _ -> emptyList() },
            catalogSearch = { query, _, _, _ -> page(query) },
            preparationDispatcher = StandardTestDispatcher(testScheduler),
            observeAccountChanges = false
        )
        browser.setSourcePolicy(PlaybackSourcePolicy(AudioQualityCeiling.MAX))
        browser.queryChanged("Song")
        browser.setStreamingAddon(PlaybackIntegrationSettings(addonEnabled = true, addonUrl = "https://addons.example"))
        browser.setSourcePolicy(PlaybackSourcePolicy(AudioQualityCeiling.MAX, enhancer = true))
        runCurrent()
        val worker = CatalogBrowserState::class.java.getDeclaredField("addonSearchJob").apply { isAccessible = true }
        assertNull("Typing preview should not trigger addon lookup", worker.get(browser))

        // Committed full search runs addons immediately
        browser.submitSearch("Song")
        runCurrent()
        assertNotNull(worker.get(browser))
        assertEquals("Song", browser.search.value.page.tracks.single().title)
    }

    @Test
    fun explicitRetryRunsImmediatelyWithoutDebounce() = runTest {
        val calls = mutableListOf<String>()
        val browser = CatalogBrowserState(
            repository = CatalogRepository(),
            scope = backgroundScope,
            catalogSearch = { query, _, _, _ -> calls.add(query); page(query) },
            preparationDispatcher = StandardTestDispatcher(testScheduler),
            observeAccountChanges = false
        )
        browser.queryChanged("Song")
        browser.retrySearch()
        runCurrent()
        assertEquals(listOf("Song"), calls)
        assertFalse(browser.search.value.loading)
    }
}
