package com.example

import android.app.Application
import com.example.data.model.MusicTrack
import com.example.data.remote.AudioRoutingService
import com.example.data.remote.OnlineMusicApiService
import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.remote.YouTubeMusicApiService
import com.example.data.repository.CatalogAlbum
import com.example.data.repository.CatalogProvider
import com.example.data.repository.CatalogPage
import com.example.data.repository.CatalogRepository
import com.example.search.SearchAuthenticationExpired
import com.example.search.SearchCategories
import com.example.search.SearchContextKey
import com.example.search.SearchRanking
import com.example.search.SmartSearchCache
import com.example.ui.viewmodel.CatalogBrowserState
import kotlinx.coroutines.*
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SearchDiscoveryRegressionTest {
    private fun track(id: String, title: String, artist: String = "Artist", source: String = "YouTube Music") =
        MusicTrack(id, title, artist, "Album", 180_000L, "", "", source = source, primaryArtists = listOf(artist))

    private fun shelf(title: String, rows: JSONArray, token: String? = null): JSONObject {
        val shelf = JSONObject().put("title", JSONObject().put("simpleText", title)).put("contents", rows)
        if (token != null) shelf.put("continuations", JSONArray().put(
            JSONObject().put("nextContinuationData", JSONObject().put("continuation", token))))
        return JSONObject().put("musicShelfRenderer", shelf)
    }

    private fun searchBody(vararg shelves: JSONObject): String =
        JSONObject().put("contents", JSONArray(shelves.toList())).toString()

    private fun albumRow(id: String, title: String): JSONObject {
        val endpoint = JSONObject().put("browseEndpoint", JSONObject().put("browseId", id))
        return JSONObject().put("musicTwoRowItemRenderer", JSONObject()
            .put("title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", title))))
            .put("navigationEndpoint", endpoint))
    }

    @Test fun nativeDeadlineUsesFilteredNativeSearchAndCategoriesFinishIndependently() = runTest {
        val heldArtist = CompletableDeferred<Unit>()
        val track = track("yt_first", "Search Song")
        var nativeCalls = 0
        val repository = CatalogRepository(
            trackSearchLoader = { _, _ -> AudioRoutingService.SearchPage(listOf(track), null, null) },
            unfilteredSearchLoader = { _, _, _, _ -> nativeCalls++; awaitCancellation() },
            nativeEntitySearchLoader = { _, params, _ ->
                if (params?.contains("IgAW") == true) heldArtist.await()
                if (params?.contains("IYAW") == true) {
                    searchBody(shelf("Albums", JSONArray().put(albumRow("MPREalbum", "Search Song"))))
                } else searchBody()
            },
            standardEntitySearchLoader = { _, _, _ -> error("Native results already satisfy this All search") }
        )
        val browser = CatalogBrowserState(repository, backgroundScope, preparationDispatcher = StandardTestDispatcher(testScheduler),
            observeAccountChanges = false)
        browser.submitSearch("Search Song")
        runCurrent()
        assertTrue(browser.search.value.loading)
        testScheduler.advanceTimeBy(6_000L)
        runCurrent()
        assertEquals(1, nativeCalls)
        assertEquals(listOf(track), browser.search.value.page.tracks)
        assertEquals("MPREalbum", browser.search.value.page.albums.single().id)
        assertTrue(browser.search.value.loading)
        heldArtist.complete(Unit)
        runCurrent()
        assertFalse(browser.search.value.loading)
    }

    @Test fun obsoleteTimeoutDoesNotPublishAndActiveTimeoutSettlesWithPartialResults() = runTest {
        val partial = track("yt_first", "New Track")
        val browser = CatalogBrowserState(CatalogRepository(), backgroundScope,
            preparationDispatcher = StandardTestDispatcher(testScheduler), observeAccountChanges = false,
            catalogSearch = { query, _, _, publish ->
                if (query == "New") publish(CatalogPage(tracks = listOf(partial)))
                withTimeout(10L) { awaitCancellation() }
            })
        browser.submitSearch("Old")
        runCurrent()
        browser.submitSearch("New")
        runCurrent()
        testScheduler.advanceTimeBy(10L)
        runCurrent()
        val result = browser.search.value
        assertEquals("New", result.query)
        assertEquals(listOf(partial), result.page.tracks)
        assertFalse(result.loading)
        assertNotNull(result.error)
    }

    @Test fun invalidatingAnInFlightCacheFillAlsoInvalidatesFollowers() = runTest {
        val cache = SmartSearchCache()
        val oldKey = SearchContextKey.of("title", "Tracks", "en", "US", "account", "configuration")
        val permit = CompletableDeferred<Unit>()
        val leader = async {
            runCatching { cache.getOrFetch(oldKey) { permit.await(); CatalogPage(nextPage = 2) } }
        }
        runCurrent()
        val follower = async {
            runCatching { cache.getOrFetch(oldKey) { error("A follower must not repeat an obsolete request") } }
        }
        runCurrent()
        cache.invalidateAuthenticated()
        permit.complete(Unit)
        assertTrue(leader.await().isFailure)
        assertTrue(follower.await().isFailure)
        assertNull(cache.getFresh(oldKey))
        val fresh = cache.getOrFetch(oldKey) { CatalogPage(nextPage = 3) }
        assertEquals(3, fresh.nextPage)
        assertNull(cache.getFresh(oldKey.copy(accountIdentity = "anonymous")))
        val partialKey = oldKey.copy(normalizedQuery = "partial")
        cache.getOrFetch(partialKey) { CatalogPage(warning = "retry") }
        assertNull(cache.getFresh(partialKey))
    }

    @Test fun switchAndAuthenticationExpiryRestartTheCommittedSearchInNewContext() = runTest {
        val attempts = mutableListOf<Boolean>()
        val first = CompletableDeferred<Unit>()
        YouTubeAudioStreamService.setDiscoveryConnection("SAPISID=fixture-first", null, "fixture-first", "0")
        try {
            val repository = CatalogRepository(
                unfilteredSearchLoader = { _, _, _, authenticated ->
                    attempts += authenticated
                    when (attempts.size) {
                        1 -> first.await()
                        2 -> throw SearchAuthenticationExpired()
                    }
                    searchBody()
                },
                trackSearchLoader = { _, _ -> AudioRoutingService.SearchPage(
                    listOf(track("yt_active", "Current Song")), null, null)
                },
                nativeEntitySearchLoader = { _, _, _ -> searchBody() },
                standardEntitySearchLoader = { _, _, _ -> CatalogPage() }
            )
            val browser = CatalogBrowserState(repository, backgroundScope, preparationDispatcher = StandardTestDispatcher(testScheduler))
            browser.submitSearch("Current Song")
            runCurrent()
            assertEquals(listOf(true), attempts)
            YouTubeAudioStreamService.setDiscoveryConnection("SAPISID=fixture-second", null, "fixture-second", "1")
            runCurrent()
            assertEquals(listOf(true, true, false), attempts)
            assertFalse(browser.search.value.loading)
            assertEquals("yt_active", browser.search.value.page.tracks.single().id)
            assertNull(browser.search.value.error)
        } finally {
            first.complete(Unit)
            YouTubeAudioStreamService.setDiscoveryConnection(null, null, null, null)
        }
    }

    @Test fun sparseNativeAlbumContinuationNeverMixesInStandardResults() = runTest {
        val nativeTokens = mutableListOf<String?>()
        val standardPages = mutableListOf<Int>()
        val repository = CatalogRepository(nativeEntitySearchLoader = { _, _, token ->
            nativeTokens += token
            if (token == null) searchBody(shelf("Albums", JSONArray(listOf(
                albumRow("MPREfirst", "Search One"), albumRow("MPREsecond", "Search Two"),
                albumRow("MPREthird", "Search Three"))), "native-albums-next"))
            else searchBody(shelf("Albums", JSONArray().put(albumRow("MPREfourth", "Search Four"))))
        }, standardEntitySearchLoader = { type, _, page ->
            assertEquals(SearchCategories.ALBUMS, type)
            standardPages += page
            CatalogPage(albums = listOf(CatalogAlbum("standard", "Search Five", emptyList(), "", "")))
        })
        val first = repository.discover("Search", SearchCategories.ALBUMS)
        assertEquals(3, first.albums.size)
        assertTrue(standardPages.isEmpty())
        val second = repository.discover("Search", SearchCategories.ALBUMS, 2, first)
        assertEquals(listOf(null, "native-albums-next"), nativeTokens)
        assertTrue(standardPages.isEmpty())
        assertEquals(listOf("MPREfourth"), second.albums.map { it.id })
        assertNull(second.nextPage)
    }

    @Test fun discoveryFallsBackOnlyWhenThereAreNoRelevantNativeTracks() = runBlocking {
        val native = track("yt_first", "Song")
        val standard = track("online_first", "Song", source = "JIOSAAVN")
        val yt: suspend (String, String?, YouTubeMusicApiService.SearchFilter) -> YouTubeMusicApiService.SongSearchPage =
            { _, _, _ -> YouTubeMusicApiService.SongSearchPage(listOf(native), null) }
        var standardCalls = 0
        val jio: suspend (String, Int, Int) -> OnlineMusicApiService.SongSearchPage =
            { _, _, _ -> standardCalls++; OnlineMusicApiService.SongSearchPage(listOf(standard), null) }
        val playback = AudioRoutingService.searchPage("Song", searchYouTube = yt, searchStandard = jio)
        assertEquals(listOf(native), playback.tracks)
        assertEquals(0, standardCalls)
        assertEquals(listOf(native), AudioRoutingService.discoveryPage("Song", searchYouTube = yt, searchStandard = jio).tracks)
        assertEquals(0, standardCalls)
        val fallback = AudioRoutingService.discoveryPage("Song",
            searchYouTube = { _, _, _ ->
                YouTubeMusicApiService.SongSearchPage(listOf(track("yt_weather", "Weather bulletin")), "unused")
            }, searchStandard = jio)
        assertEquals(1, standardCalls)
        assertEquals(listOf(standard), fallback.tracks)
        assertNull(fallback.youtubeNext)
        assertEquals(native, playback.tracks.single())
    }

    @Test fun allSearchKeepsTheNativeArtistDestinationAndDoesNotFillEmptyShelvesFromOtherProviders() = runTest {
        val channel = "UCabcdefghijklmnopqrstuv"
        val artist = albumRow(channel, "Yo Yo Honey Singh")
        var fallbackCalls = 0
        val repository = CatalogRepository(
            unfilteredSearchLoader = { _, _, _, _ -> searchBody(shelf("Artists", JSONArray().put(artist))) },
            trackSearchLoader = { _, cursor ->
                if (cursor.standardPage != null) fallbackCalls++
                AudioRoutingService.SearchPage(emptyList(), null, null)
            },
            nativeEntitySearchLoader = { _, _, _ -> searchBody(shelf("Artists", JSONArray().put(artist).put(artist))) },
            standardEntitySearchLoader = { _, _, _ -> fallbackCalls++; CatalogPage() }
        )
        val result = repository.discover("Honey Singh", SearchCategories.ALL)
        assertEquals(0, fallbackCalls)
        assertNull(result.nextPage)
        assertEquals(channel, result.artists.single().id)
        assertEquals(CatalogProvider.YOUTUBE_MUSIC, result.artists.single().provider)
    }

    @Test fun emptyAllSearchUsesStandardTracksAndCollectionsWhileArtistsStayNativeOnly() = runTest {
        val song = track("online_song", "Search Song", source = "JIOSAAVN")
        val calls = mutableListOf<String>()
        val repository = CatalogRepository(
            unfilteredSearchLoader = { _, _, _, _ -> searchBody() },
            trackSearchLoader = { _, cursor ->
                if (cursor.standardPage == null) AudioRoutingService.SearchPage(emptyList(), null, null)
                else AudioRoutingService.SearchPage(listOf(song), null, null)
            },
            nativeEntitySearchLoader = { _, _, _ -> searchBody() },
            standardEntitySearchLoader = { type, _, _ ->
                calls += type
                if (type == SearchCategories.ALBUMS) CatalogPage(albums = listOf(CatalogAlbum("jio", "Search Album", emptyList(), "", "")))
                else CatalogPage()
            }
        )
        val result = repository.discover("Search", SearchCategories.ALL)
        assertEquals(listOf(song), result.tracks)
        assertEquals(listOf("jio"), result.albums.map(CatalogAlbum::id))
        assertEquals(setOf(SearchCategories.ALBUMS, SearchCategories.PLAYLISTS), calls.toSet())
        assertTrue(result.artists.isEmpty())
        assertNull(result.nextPage)
        assertTrue(repository.discover("Search", SearchCategories.ARTISTS).artists.isEmpty())
        assertEquals(2, calls.size)
    }

    @Test fun searchStopsFetchingTracksAndAlbumsWhenTheResultsReachTheirLimit() = runTest {
        var trackCalls = 0
        var albumCalls = 0
        val repository = CatalogRepository(
            trackSearchLoader = { _, _ ->
                val page = ++trackCalls
                val rows = (1..10).map { track("yt_${page}_$it", "Search Song ${page}_$it") }
                AudioRoutingService.SearchPage(rows, null, "songs-$page", youtubeVideoNext = "videos-$page")
            },
            nativeEntitySearchLoader = { _, _, _ ->
                val page = ++albumCalls
                val rows = JSONArray((1..10).map { albumRow("MPRE${page}_$it", "Search Album ${page}_$it") })
                searchBody(shelf("Albums", rows, "albums-$page"))
            }
        )
        val browser = CatalogBrowserState(repository, backgroundScope, preparationDispatcher = StandardTestDispatcher(testScheduler),
            observeAccountChanges = false)
        for (category in listOf(SearchCategories.TRACKS, SearchCategories.ALBUMS)) {
            browser.submitSearch("Search", category)
            runCurrent()
            repeat(6) { browser.loadMoreSearch(); runCurrent() }
            val page = browser.search.value.page
            assertNull(page.nextPage)
            assertEquals(SearchCategories.MAX_RESULTS_PER_CATEGORY, page.tracks.size + page.albums.size)
        }
        assertEquals(3, trackCalls)
        assertEquals(3, albumCalls)
    }

    @Test fun retryReplacesFallbackWithNativeResultsAndRebuildsTheTopResult() = runTest {
        val fallback = track("online_song", "Song", source = "JIOSAAVN")
        val native = track("yt_native", "Song")
        val other = track("yt_other", "Song Again")
        var calls = 0
        val browser = CatalogBrowserState(CatalogRepository(), backgroundScope,
            preparationDispatcher = StandardTestDispatcher(testScheduler), observeAccountChanges = false,
            catalogSearch = { _, _, _, _ ->
                if (++calls == 1) CatalogPage(tracks = listOf(fallback), warning = "Retry")
                else CatalogPage(tracks = listOf(native, other))
            })
        browser.submitSearch("Song")
        runCurrent()
        assertEquals(listOf(fallback), browser.search.value.page.tracks)

        browser.retrySearch()
        runCurrent()
        assertEquals(listOf(native, other), browser.search.value.page.tracks)
        assertEquals(native, browser.search.value.display.top.first().track)
    }

    @Test fun duplicatesPauseAutomaticPaginationAndRetryAppendsWithoutMovingInitialRows() = runTest {
        val initial = track("yt_old", "Song Part One")
        val exact = track("yt_exact", "Song")
        var pages = 0
        val repository = CatalogRepository(trackSearchLoader = { _, cursor ->
            when (++pages) {
                1 -> AudioRoutingService.SearchPage(listOf(initial), null, "first")
                2 -> {
                    assertEquals("first", cursor.youtubeContinuation)
                    AudioRoutingService.SearchPage(listOf(initial), null, "second")
                }
                else -> {
                    assertEquals("second", cursor.youtubeContinuation)
                    AudioRoutingService.SearchPage(listOf(exact), null, null)
                }
            }
        })
        val browser = CatalogBrowserState(repository, backgroundScope, preparationDispatcher = StandardTestDispatcher(testScheduler),
            observeAccountChanges = false)
        browser.selectType(SearchCategories.TRACKS)
        browser.submitSearch("Song")
        runCurrent()
        browser.submitSearch("SONG")
        runCurrent()
        browser.setSearchActive(false)
        browser.loadMoreSearch()
        runCurrent()
        assertEquals(1, pages)
        browser.setSearchActive(true)
        browser.loadMoreSearch()
        runCurrent()
        assertNotNull(browser.search.value.paginationError)
        browser.loadMoreSearch()
        runCurrent()
        assertEquals(2, pages)
        browser.retryPagination()
        runCurrent()
        assertEquals(listOf(initial.id, exact.id), browser.search.value.display.songs.map { it.id })
        assertNull(browser.search.value.paginationError)
        assertNull(browser.search.value.page.nextPage)
    }

    @Test fun relevanceAndStructuredVersionSignalsBeatNativePosition() {
        val exact = track("yt_exact", "Live Forever", "Oasis")
        val remix = track("yt_remix", "Live Forever (16D Audio)", "Oasis")
        val video = track("yt_video", "Live Forever", "Oasis")
        val irrelevant = track("yt_irrelevant", "Some Other Song", "Someone Else")
        val wrongArtist = track("yt_wrong", "Live Forever", "Blur")
        fun rank(rows: List<MusicTrack>, query: String, versions: Boolean = false) =
            SearchRanking.rankTracks(query, rows, versionsOnly = versions,
                catalogueSongIds = setOf(exact.id), videoIds = setOf(video.id), providerRank = { 0 }, isArchive = { false })
        assertFalse(SearchRanking.isAlternativeVersion(exact))
        assertFalse(SearchRanking.isAlternativeVersion(track("a", "Mix It Up")))
        assertEquals(exact.id, rank(listOf(wrongArtist, remix, irrelevant, video, exact), "Live Forever Oasis").first().id)
        assertFalse(rank(listOf(irrelevant, exact), "Live Forever").any { it.id == irrelevant.id })
        assertEquals(setOf(video.id, remix.id), rank(listOf(exact, remix, video), "Live Forever", true).map { it.id }.toSet())
        assertEquals(remix.id, rank(listOf(exact, remix), "Live Forever 16d").first().id)
    }
    @Test fun independentLocalIdentityNeverEntersSearchTabResults() = runTest {
        val local = track("local-audio-fixture", "Song", source = "LOCAL")
        val online = track("yt_abcdefghijk", "Song")
        val repository = CatalogRepository(trackSearchLoader = { _, cursor ->
            assertNull(cursor.localOffset)
            AudioRoutingService.SearchPage(listOf(local, online), null, null)
        })
        assertEquals(listOf(online), repository.discover("Song", SearchCategories.TRACKS).tracks)
    }

    @Test fun richTrackHistoryRestoresMetadataAndKeepsAddonsDistinct() = runTest {
        val application = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val ytm = track("yt_abcdefghijk", "Song", "Artist").copy(
            originalProviderTitle = "Song (Acoustic)", primaryArtists = listOf("Artist", "Guest"),
            durationMs = 192_345L, isrc = "USAAA2600001", language = "english", singers = "Artist, Guest"
        )
        val addon = track("addon_fixture:song", "Song", source = "Streaming Addon: Fixture")
        val store = com.example.data.local.RecentSearchPreferences
        store.clearRecentSearches(application)
        store.addRecentEntry(application, com.example.search.RecentSearchEntry.fromTrack(ytm))
        store.addRecentEntry(application, com.example.search.RecentSearchEntry.fromTrack(addon))
        val history = store.getRecentSearchEntries(application)
        val trackEntry = history.single { it.entityId == ytm.id }
        val addonEntry = history.single { it.entityId == addon.id }
        assertNull(addonEntry.provider)
        assertNotEquals(trackEntry.dedupKey(), addonEntry.dedupKey())
        val browser = CatalogBrowserState(CatalogRepository(), backgroundScope, observeAccountChanges = false)
        val restored = requireNotNull(browser.restoreRecentTrack(trackEntry))
        assertEquals(ytm.id, restored.id)
        assertEquals(ytm.originalProviderTitle, restored.originalProviderTitle)
        assertEquals(ytm.primaryArtists, restored.primaryArtists)
        assertEquals(ytm.durationMs, restored.durationMs)
        assertEquals(ytm.isrc, restored.isrc)
        assertEquals(ytm.language, restored.language)
        assertNull(browser.restoreRecentTrack(addonEntry))
    }
    @Test fun userDisabledStandardDiscoveryDoesNotIssueFallbackRequests() = runTest {
        val repository = CatalogRepository(nativeEntitySearchLoader = { _, _, _ -> searchBody() },
            standardEntitySearchLoader = { _, _, _ -> error("Disabled provider must not be queried") })
        val result = repository.discover("Song", SearchCategories.PLAYLISTS, standardEnabled = false)
        assertTrue(result.playlists.isEmpty())
        assertNull(result.nextPage)
    }

    @Test fun filteredNativeResultsAppearWhileTheOtherNativeGroupLoads() = runBlocking {
        val native = track("yt_abcdefghijk", "Song")
        val partial = CompletableDeferred<AudioRoutingService.SearchPage>()
        val video = CompletableDeferred<Unit>()
        val result = async {
            AudioRoutingService.discoveryPage(
                query = "Song",
                searchYouTube = { _, _, filter ->
                    if (filter == YouTubeMusicApiService.SearchFilter.VIDEOS) video.await()
                    YouTubeMusicApiService.SongSearchPage(listOf(native), "native-next")
                },
                searchStandard = { _, _, _ -> error("One native track is enough") },
                onNativePartial = { partial.complete(it) }
            )
        }
        withTimeout(5_000L) {
            try {
                assertEquals(listOf(native), partial.await().tracks)
                assertFalse(result.isCompleted)
            } finally { video.complete(Unit) }
            assertEquals("native-next", result.await().youtubeNext)
        }
    }

    @Test fun videosPublishWhenSongsAreBlockedAndSatisfyingResultsAvoidFallbackAfterFailure() = runBlocking {
        val videos = listOf(track("yt_abcdefghijk", "Song"), track("yt_bcdefghijkl", "Song Again"),
            track("yt_cdefghijklm", "Song Extended"))
        val failSongs = CompletableDeferred<Unit>()
        val partial = CompletableDeferred<AudioRoutingService.SearchPage>()
        var fallbacks = 0
        val result = async {
            AudioRoutingService.discoveryPage("Song",
                searchYouTube = { _, _, filter ->
                    if (filter == YouTubeMusicApiService.SearchFilter.SONGS) {
                        failSongs.await()
                        throw java.io.IOException("Songs temporarily failed")
                    }
                    YouTubeMusicApiService.SongSearchPage(videos, "videos-next")
                },
                searchStandard = { _, _, _ -> fallbacks++; OnlineMusicApiService.SongSearchPage(emptyList(), null) },
                onNativePartial = { partial.complete(it) })
        }
        try {
            val early = withTimeout(5_000L) { partial.await() }
            assertEquals(videos.map { it.id }, early.tracks.map { it.id })
            assertFalse(result.isCompleted)
        } finally { failSongs.complete(Unit) }
        val complete = result.await()
        assertTrue(complete.youtubeFailed)
        assertFalse(complete.youtubeVideoFailed)
        assertEquals("videos-next", complete.youtubeVideoNext)
        assertFalse(complete.standardRequested)
        assertEquals(0, fallbacks)
    }

    @Test fun standaloneVersionIntentDoesNotClassifyOrdinaryProviderTitles() {
        val versions = listOf("live", "mix", "remix", "edit", "extended", "demo", "concert", "acoustic",
            "instrumental", "karaoke", "cover", "unplugged", "slowed", "sped-up", "reverb", "nightcore",
            "mashup", "bootleg", "8D", "16D", "official video", "music video", "lyric video")
        val official = track("yt_exact", "Morning Song")
        for (label in versions) {
            val variant = track("yt_variant", "Morning Song ($label)")
            val query = "Morning Song $label"
            assertTrue(query, SearchRanking.queryRequestsVersion(query))
            assertTrue(label, SearchRanking.isAlternativeVersion(variant))
            val results = AudioRoutingService.rankDiscoveryTracks(query, listOf(official, variant))
            assertEquals(label, variant.id, results.first().id)
        }
        for (title in listOf("Born to Live", "The Mix", "Last Edit", "Cover Me", "Under Cover")) {
            assertFalse(title, SearchRanking.isAlternativeVersion(track("yt_real", title)))
        }
    }

    @Test fun multilingualShelvesAndCommandContinuationsAreScopedToTheirCategory() {
        fun continuation(id: String) = JSONObject().put("continuationItemViewModel", JSONObject().put("button",
            JSONObject().put("buttonViewModel", JSONObject().put("onTap", JSONObject().put("innertubeCommand",
                JSONObject().put("continuationCommand", JSONObject().put("token", id)))))))
        val artistEndpoint = JSONObject().put("browseEndpoint", JSONObject().put("browseId", "UCfixture"))
        val artist = JSONObject().put("musicTwoRowItemRenderer", JSONObject().put("navigationEndpoint", artistEndpoint)
            .put("title", JSONObject().put("simpleText", "Fixture Artist")))
        val root = JSONObject().put("contents", JSONArray().put(
            shelf("Álbumes", JSONArray().put(albumRow("MPREfixture", "Fixture Album")).put(continuation("album-next")))
        )).put("onResponseReceivedCommands", JSONArray().put(JSONObject().put("appendContinuationItemsCommand",
            JSONObject().put("continuationItems", JSONArray().put(artist).put(continuation("artist-next"))))))
        val parsed = com.example.data.remote.YouTubeExploreParser.parseUnfilteredSearch(root, requestedCategory = SearchCategories.ARTISTS)
        assertEquals("album-next", parsed.continuationFor(SearchCategories.ALBUMS))
        assertEquals("artist-next", parsed.continuationFor(SearchCategories.ARTISTS))
        assertNull(parsed.continuationFor(SearchCategories.PLAYLISTS))

        val emptyContinuation = JSONObject().put("continuationContents", JSONObject().put("musicShelfContinuation",
            JSONObject().put("contents", JSONArray().put(continuation("filtered-next")))))
        val filtered = com.example.data.remote.YouTubeExploreParser.parseUnfilteredSearch(emptyContinuation,
            requestedCategory = "Videos")
        assertEquals("filtered-next", filtered.continuationFor("Videos"))
        assertNull(filtered.continuationFor(SearchCategories.TRACKS))
    }

    @Test fun successfulAlbumFallbackContinuesWithoutMixingInNativeResults() = runTest {
        val requestedTokens = mutableListOf<String?>()
        var jioCalls = 0
        val repository = CatalogRepository(nativeEntitySearchLoader = { _, _, token ->
            requestedTokens += token
            if (requestedTokens.size == 1) throw java.io.IOException("Native catalogue offline")
            searchBody(shelf("Álbumes", JSONArray().put(albumRow("MPREfixture", "Search Edition")), "recovered"))
        }, standardEntitySearchLoader = { _, _, page ->
            jioCalls++
            CatalogPage(albums = listOf(CatalogAlbum("standard$page", "Search Release $page", emptyList(), "", "")),
                nextPage = if (page == 1) 2 else null)
        })
        val first = repository.discover("Search", SearchCategories.ALBUMS)
        assertNull(first.warning)
        assertEquals("standard1", first.albums.single().id)
        val next = repository.discover("Search", SearchCategories.ALBUMS, 2, first)
        assertEquals(listOf<String?>(null), requestedTokens)
        assertEquals(2, jioCalls)
        assertEquals("standard2", next.albums.single().id)
        assertNull(next.nextPage)
    }

    @Test fun categoryAndLocaleChangesCannotConsumeAnotherSearchCursor() = runTest {
        val requests = mutableListOf<String?>()
        val repository = CatalogRepository(nativeEntitySearchLoader = { _, _, token ->
            requests += token
            searchBody(shelf("Albums", JSONArray().put(albumRow("MPREfixture", "Search Edition")), "album-next"))
        })
        val first = repository.discover("Search", SearchCategories.ALBUMS, standardEnabled = false)
        assertEquals("album-next", first.entitySearchContinuations[SearchCategories.ALBUMS]?.nativeToken)
        val other = repository.discover("Search", SearchCategories.ALBUMS, 2, first,
            countryCode = "IN", languageCode = "hi", standardEnabled = false)
        assertEquals(2, other.nextPage)
        val otherAccount = com.example.search.SearchDiscoverySession.connected { _, _, _, _, _ ->
            error("The deterministic catalogue fixture must own the request")
        }
        repository.discover("Search", SearchCategories.ALBUMS, 2, first,
            session = otherAccount, standardEnabled = false)
        assertEquals(listOf(null, null, null), requests)
    }

    @Test fun artworkPreparationUsesCoilsResultAndPropagatesCancellation() = runTest {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val request = coil.request.ImageRequest.Builder(context).data("https://example.invalid/cover.png").build()
        val failure = coil.request.ErrorResult(null, request, java.io.IOException("Artwork unavailable"))
        val success = coil.request.SuccessResult(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLUE),
            request, coil.decode.DataSource.MEMORY)
        val policy = com.example.search.TopResultPreparationPolicy
        assertFalse(policy.executeArtwork { failure })
        assertTrue(policy.executeArtwork { success })
        val entered = CompletableDeferred<Unit>()
        val exited = CompletableDeferred<Unit>()
        val job = launch {
            policy.executeArtwork {
                try { entered.complete(Unit); awaitCancellation() }
                finally { exited.complete(Unit) }
            }
        }
        entered.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertTrue(exited.isCompleted)
    }

}
