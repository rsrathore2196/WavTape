package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.ReactiveSettingsRepository
import com.example.data.local.RecentSearchPreferences
import com.example.data.local.localSearchTokens
import com.example.data.model.MusicTrack
import com.example.data.remote.AudioRoutingService
import com.example.data.remote.YouTubeExploreParser
import com.example.data.repository.CatalogAlbum
import com.example.data.repository.CatalogArtist
import com.example.data.repository.CatalogDestination
import com.example.data.repository.CatalogPage
import com.example.data.repository.CatalogPlaylist
import com.example.data.repository.CatalogRepository
import com.example.data.repository.TrackSearchContinuation
import com.example.playback.AudioQualityCeiling
import com.example.playback.PlaybackSourcePolicy
import com.example.search.RecentSearchEntry
import com.example.search.RecentSearchEntryType
import com.example.search.SearchCategories
import com.example.search.SearchContextKey
import com.example.search.SearchMediaKind
import com.example.search.SearchPersonalizationProfile
import com.example.search.SearchRanking
import com.example.search.SmartSearchCache
import com.example.search.TopResultPreparationPolicy
import com.example.ui.viewmodel.CatalogBrowserState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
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
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartSearchOptimizationTest {

    private fun track(
        id: String,
        title: String,
        artist: String = "The Weeknd",
        album: String = "After Hours",
        source: String = "YouTube Music",
        audioUrl: String = ""
    ) = MusicTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = 200_000L,
        coverUrl = "https://img.example/$id.jpg",
        audioUrl = audioUrl,
        source = source
    )

    // ── 1. Unified LRU Cache, TTL, Prefix Preview, Coalescing, Isolation ────

    @Test
    fun unifiedSearchCacheEnforces100EntryLru5MinTtlAndAccountIsolation() {
        var now = 1_000L
        val cache = SmartSearchCache(
            maxEntries = 100,
            ttlMs = SmartSearchCache.DEFAULT_TTL_MS,
            clock = { now }
        )

        // Fill 105 entries -> oldest 5 evicted
        for (i in 1..105) {
            val key = SearchContextKey.of("query $i", SearchCategories.ALL, "en", "US", "anonymous", "cfg1")
            cache.put(key, CatalogPage(tracks = listOf(track("yt_$i", "Song $i"))))
        }
        assertEquals(100, cache.size())
        assertNull(cache.getFresh(SearchContextKey.of("query 1", SearchCategories.ALL, "en", "US", "anonymous", "cfg1")))
        assertNotNull(cache.getFresh(SearchContextKey.of("query 105", SearchCategories.ALL, "en", "US", "anonymous", "cfg1")))

        // Account isolation & selective invalidation
        val anonKey = SearchContextKey.of("blinding lights", SearchCategories.ALL, "en", "US", "anonymous", "cfg1")
        val authKey = SearchContextKey.of("blinding lights", SearchCategories.ALL, "en", "US", "yt_account:u1", "cfg1")
        cache.put(anonKey, CatalogPage(tracks = listOf(track("yt_anon", "Blinding Lights"))))
        cache.put(authKey, CatalogPage(tracks = listOf(track("yt_auth", "Blinding Lights"))))
        assertEquals("yt_anon", cache.getFresh(anonKey)?.page?.tracks?.single()?.id)
        assertEquals("yt_auth", cache.getFresh(authKey)?.page?.tracks?.single()?.id)

        // Prefix preview finds safe matching entry within same scope
        val prefixKey = SearchContextKey.of("blinding", SearchCategories.ALL, "en", "US", "yt_account:u1", "cfg1")
        val prefixHit = cache.findPrefixPreview(prefixKey)
        assertEquals("yt_auth", prefixHit?.tracks?.single()?.id)

        // Account invalidation removes only authenticated entry
        cache.invalidateAccount("yt_account:u1")
        assertNull(cache.getFresh(authKey))
        assertNotNull(cache.getFresh(anonKey))

        // 5-minute TTL expiration
        now += SmartSearchCache.DEFAULT_TTL_MS + 1L
        assertNull(cache.getFresh(anonKey))
    }

    @Test
    fun unifiedSearchCacheCoalescesConcurrentIdenticalRequests() = runBlocking {
        val cache = SmartSearchCache()
        val key = SearchContextKey.of("starboy", SearchCategories.ALL, "en", "US", "anonymous", "cfg1")
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger(0)

        val d1 = async {
            cache.getOrFetch(key) {
                calls.incrementAndGet()
                started.complete(Unit)
                release.await()
                CatalogPage(tracks = listOf(track("yt_sb", "Starboy")))
            }
        }
        started.await()
        val d2 = async {
            cache.getOrFetch(key) {
                calls.incrementAndGet()
                CatalogPage(tracks = listOf(track("yt_sb2", "Starboy Duplicate")))
            }
        }
        release.complete(Unit)
        val results = awaitAll(d1, d2)
        assertEquals(1, calls.get())
        assertEquals("yt_sb", results[0].tracks.single().id)
        assertEquals("yt_sb", results[1].tracks.single().id)
    }

    // ── 2. Hybrid Deterministic Ranking & JioSaavn Intelligent Fallback ─────

    @Test
    fun hybridRankingPrefersExactOriginalAndRespectsExplicitVersionRequests() {
        val original = track("yt_orig", "Blinding Lights", "The Weeknd")
        val slowed = track("yt_slow", "Blinding Lights (Slowed + Reverb)", "The Weeknd")
        val live = track("yt_live", "Blinding Lights (Live at SoFi)", "The Weeknd")
        val unrelatedFav = track("yt_fav", "Random Other Track", "Favorite Artist")

        val profile = SearchPersonalizationProfile(
            favoriteTrackIds = setOf("yt_fav"),
            favoriteArtists = mapOf("favorite artist" to 1.0f)
        )

        // Normal query prioritizes official original over slowed/live and unrelated favorites
        val rankedOriginal = SearchRanking.rankTracks(
            query = "Blinding Lights The Weeknd",
            tracks = listOf(slowed, live, unrelatedFav, original),
            personalization = profile,
            providerRank = { 0 },
            isArchive = { false },
            mergeFn = { it }
        )
        assertEquals("yt_orig", rankedOriginal.first().id)

        // Explicit version query promotes requested version cleanly
        val rankedSlowed = SearchRanking.rankTracks(
            query = "Blinding Lights slowed reverb",
            tracks = listOf(original, live, slowed),
            personalization = profile,
            providerRank = { 0 },
            isArchive = { false },
            mergeFn = { it }
        )
        assertEquals("yt_slow", rankedSlowed.first().id)

        // Versions category filters strictly to alternative versions
        val versionsOnly = SearchRanking.rankTracks(
            query = "Blinding Lights",
            tracks = listOf(original, slowed, live),
            versionsOnly = true,
            providerRank = { 0 },
            isArchive = { false },
            mergeFn = { it }
        )
        assertFalse(versionsOnly.any { it.id == "yt_orig" })
        assertEquals(setOf("yt_slow", "yt_live"), versionsOnly.map { it.id }.toSet())
    }

    @Test
    fun intelligentJioSaavnFallbackTriggersOnInsufficientOrLowConfidenceYoutubeResults() {
        // Empty YouTube -> fallback true
        assertTrue(SearchRanking.shouldFallbackToStandardCatalog("Kesariya", emptyList(), youtubeFailed = false))
        // Failed YouTube -> fallback true
        assertTrue(SearchRanking.shouldFallbackToStandardCatalog("Kesariya", listOf(track("yt_1", "Kesariya")), youtubeFailed = true))
        // Irrelevant YouTube results -> fallback true
        val irrelevant = (1..5).map { track("yt_irr_$it", "Unrelated Podcast $it", "Someone Else") }
        assertTrue(SearchRanking.shouldFallbackToStandardCatalog("Kesariya Arijit", irrelevant, youtubeFailed = false))
        // Strong sufficient YouTube matches -> skip redundant JioSaavn call
        val strong = listOf(
            track("yt_k1", "Kesariya", "Arijit Singh"),
            track("yt_k2", "Kesariya (Dance Mix)", "Arijit Singh"),
            track("yt_k3", "Kesariya (Acoustic)", "Arijit Singh")
        )
        assertFalse(SearchRanking.shouldFallbackToStandardCatalog("Kesariya", strong, youtubeFailed = false))
    }

    // ── 3. Unfiltered Native Search & Suggestions Parsing ───────────────────

    @Test
    fun unfilteredSearchParserExtractsNativeTopCardSongsAlbumsArtistsAndPlaylistsInOnePass() {
        val sampleJson = """
        {
          "contents": {
            "tabbedSearchResultsRenderer": {
              "tabs": [{
                "tabRenderer": {
                  "content": {
                    "sectionListRenderer": {
                      "contents": [
                        {
                          "musicCardShelfRenderer": {
                            "title": {
                              "runs": [{
                                "text": "Starboy",
                                "navigationEndpoint": {
                                  "watchEndpoint": { "videoId": "34Na4j8AVgA" }
                                }
                              }]
                            },
                            "subtitle": {
                              "runs": [
                                { "text": "Song" },
                                { "text": " • " },
                                { "text": "The Weeknd" },
                                { "text": " • " },
                                { "text": "3:50" }
                              ]
                            },
                            "thumbnail": {
                              "musicThumbnailRenderer": {
                                "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/starboy.jpg" }] }
                              }
                            }
                          }
                        },
                        {
                          "musicShelfRenderer": {
                            "title": { "runs": [{ "text": "Albums" }] },
                            "contents": [{
                              "musicResponsiveListItemRenderer": {
                                "navigationEndpoint": {
                                  "browseEndpoint": { "browseId": "MPREb_starboy01" }
                                },
                                "flexColumns": [
                                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Starboy" }] } } },
                                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Album" }, { "text": " • " }, { "text": "The Weeknd" }] } } }
                                ]
                              }
                            }]
                          }
                        },
                        {
                          "musicShelfRenderer": {
                            "title": { "runs": [{ "text": "Artists" }] },
                            "contents": [{
                              "musicResponsiveListItemRenderer": {
                                "navigationEndpoint": {
                                  "browseEndpoint": { "browseId": "UC0WP5P-ufpRfjbNrmOWwLBQ" }
                                },
                                "flexColumns": [
                                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "The Weeknd" }] } } },
                                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist" }] } } }
                                ]
                              }
                            }]
                          }
                        },
                        {
                          "musicShelfRenderer": {
                            "title": { "runs": [{ "text": "Community playlists" }] },
                            "contents": [{
                              "musicResponsiveListItemRenderer": {
                                "navigationEndpoint": {
                                  "browseEndpoint": { "browseId": "VLPL_weeknd_hits" }
                                },
                                "flexColumns": [
                                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "The Weeknd Essentials" }] } } },
                                  { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Playlist" }, { "text": " • " }, { "text": "Curator" }] } } }
                                ]
                              }
                            }]
                          }
                        }
                      ]
                    }
                  }
                }
              }]
            }
          }
        }
        """.trimIndent()

        val parsed = YouTubeExploreParser.parseUnfilteredSearch(JSONObject(sampleJson))
        assertNotNull(parsed.topResultTrack)
        assertEquals("yt_34Na4j8AVgA", parsed.topResultTrack?.id)
        assertEquals("Starboy", parsed.topResultTrack?.title)
        assertEquals("MPREb_starboy01", parsed.albums.single().id)
        assertEquals("UC0WP5P-ufpRfjbNrmOWwLBQ", parsed.artists.single().id)
        assertEquals("VLPL_weeknd_hits", parsed.playlists.single().id)
    }

    @Test
    fun parseSearchSuggestionsExtractsTextAndCappedLiveMedia() {
        val sampleJson = """
        {
          "contents": [{
            "searchSuggestionsSectionRenderer": {
              "contents": [
                {
                  "searchSuggestionRenderer": {
                    "navigationEndpoint": { "searchEndpoint": { "query": "starboy the weeknd" } },
                    "suggestion": { "runs": [{ "text": "starboy the weeknd" }] }
                  }
                },
                {
                  "musicResponsiveListItemRenderer": {
                    "navigationEndpoint": { "browseEndpoint": { "browseId": "UC0WP5P-ufpRfjbNrmOWwLBQ" } },
                    "flexColumns": [
                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "The Weeknd" }] } } },
                      { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{ "text": "Artist" }] } } }
                    ]
                  }
                }
              ]
            }
          }]
        }
        """.trimIndent()

        val snapshot = YouTubeExploreParser.parseSearchSuggestions("star", JSONObject(sampleJson))
        assertEquals(listOf("starboy the weeknd"), snapshot.textSuggestions.map { it.text })
        assertEquals(1, snapshot.mediaSuggestions.size)
        assertEquals(SearchMediaKind.ARTIST, snapshot.mediaSuggestions.single().kind)
        assertEquals("The Weeknd", snapshot.mediaSuggestions.single().title)
    }

    // ── 4. Rich Recent Search History & Lossless Legacy Migration ───────────

    @Test
    fun richRecentSearchMigratesLegacyPlainStringsAndPersistsEntitiesAndRawQueriesUpToTen() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val prefs = ReactiveSettingsRepository.preferences(app, "xtreme_recent_searches_prefs")
        prefs.edit()
            .clear()
            .putString("recent_search_queries", JSONArray(listOf("legacy one", "legacy two")).toString())
            .commit()

        val migrated = RecentSearchPreferences.getRecentSearchEntries(app)
        assertEquals(2, migrated.size)
        assertTrue(migrated.all { it.type == RecentSearchEntryType.QUERY })
        assertEquals(listOf("legacy one", "legacy two"), migrated.map { it.query })

        // Add rich entities (track, album, artist, playlist) + raw query
        val t = track("yt_t1", "Die For You", "The Weeknd")
        RecentSearchPreferences.addRecentEntry(app, RecentSearchEntry.fromTrack(t))
        RecentSearchPreferences.addRecentEntry(
            app,
            RecentSearchEntry.fromDestination(
                CatalogDestination.Album(
                    CatalogAlbum("MPRE_1", "Starboy", listOf(CatalogArtist("UC_1", "The Weeknd")), "https://img/a.jpg", "2016")
                )
            )!!
        )
        RecentSearchPreferences.addRecentEntry(
            app,
            RecentSearchEntry.fromDestination(
                CatalogDestination.Artist(CatalogArtist("UC_1", "The Weeknd", image = "https://img/art.jpg"))
            )!!
        )
        RecentSearchPreferences.addRecentEntry(
            app,
            RecentSearchEntry.fromDestination(
                CatalogDestination.Playlist(CatalogPlaylist("VLPL_1", "After Hours Radio", "https://img/pl.jpg"))
            )!!
        )
        RecentSearchPreferences.addRecentSearch(app, "raw search term")

        val entries = RecentSearchPreferences.getRecentSearchEntries(app)
        assertEquals(RecentSearchEntryType.QUERY, entries[0].type)
        assertEquals("raw search term", entries[0].query)
        assertEquals(RecentSearchEntryType.PLAYLIST, entries[1].type)
        assertEquals(RecentSearchEntryType.ARTIST, entries[2].type)
        assertEquals(RecentSearchEntryType.ALBUM, entries[3].type)
        assertEquals(RecentSearchEntryType.TRACK, entries[4].type)
        assertEquals("yt_t1", entries[4].toTrackOrNull()?.id)

        // Cap at 10 entries
        for (i in 1..12) {
            RecentSearchPreferences.addRecentSearch(app, "extra $i")
        }
        assertEquals(10, RecentSearchPreferences.getRecentSearchEntries(app).size)

        // Remove individual & clear all
        val first = RecentSearchPreferences.getRecentSearchEntries(app).first()
        RecentSearchPreferences.removeRecentEntry(app, first)
        assertEquals(9, RecentSearchPreferences.getRecentSearchEntries(app).size)
        RecentSearchPreferences.clearRecentSearches(app)
        assertTrue(RecentSearchPreferences.getRecentSearchEntries(app).isEmpty())
    }

    // ── 5. Strict Separation of Online Search & Local Files Search ──────────

    @Test
    fun localSearchTokenizationSupportsMultiWordOfflineFilteringAcrossTitleArtistAndAlbum() {
        val tokens = localSearchTokens("  Weeknd   After   Hours  Remix  Extra  ")
        assertEquals(listOf("weeknd", "after", "hours", "remix"), tokens)
        assertEquals(emptyList<String>(), localSearchTokens("   "))
    }

    // ── 6. Repeated-Token Pagination Loop Prevention & Error Preservation ───

    @Test
    fun repeatedContinuationTokenHaltsPaginationLoopSafely() = runBlocking {
        val requests = AtomicInteger(0)
        val repository = CatalogRepository(trackSearchLoader = { _, _ ->
            requests.incrementAndGet()
            AudioRoutingService.SearchPage(
                tracks = listOf(track("yt_${requests.get()}", "Loop Song ${requests.get()}")),
                standardNext = null,
                youtubeNext = "stuck-token"
            )
        })
        val p1 = repository.search("Loop Song", SearchCategories.TRACKS)
        assertEquals(2, p1.nextPage)
        // Second call receives the exact same token ("stuck-token") -> loop guard stops continuation!
        val p2 = repository.search("Loop Song", SearchCategories.TRACKS, page = 2, previousPage = p1)
        assertNull("Repeated continuation token must halt pagination", p2.nextPage)
    }

    @Test
    fun paginationFailurePreservesLoadedResultsAndAllowsInlineRetry() = runTest {
        val page2Attempts = AtomicInteger(0)
        val firstTrack = track("yt_p1", "Page One Track")
        val secondTrack = track("yt_p2", "Page Two Track")
        val repository = CatalogRepository(trackSearchLoader = { _, cursor ->
            if (cursor.youtubeContinuation == null) {
                AudioRoutingService.SearchPage(
                    tracks = listOf(firstTrack),
                    standardNext = null,
                    youtubeNext = "tok2"
                )
            } else {
                if (page2Attempts.incrementAndGet() == 1) throw IOException("Temporary timeout")
                AudioRoutingService.SearchPage(
                    tracks = listOf(secondTrack),
                    standardNext = null,
                    youtubeNext = null
                )
            }
        })
        val browser = CatalogBrowserState(
            repository = repository,
            scope = backgroundScope,
            preparationDispatcher = StandardTestDispatcher(testScheduler)
        )
        browser.selectType(SearchCategories.TRACKS)
        browser.submitSearch("Page")
        runCurrent()
        assertEquals(listOf("yt_p1"), browser.search.value.page.tracks.map { it.id })

        // First pagination fails -> loaded results preserved + inline paginationError set
        browser.loadMoreSearch()
        runCurrent()
        assertEquals(listOf("yt_p1"), browser.search.value.page.tracks.map { it.id })
        assertNotNull(browser.search.value.paginationError)
        assertNull("Full-screen error must stay null on pagination failure", browser.search.value.error)

        // Inline retry recovers and appends page 2
        browser.retryPagination()
        runCurrent()
        assertNull(browser.search.value.paginationError)
        assertEquals(listOf("yt_p1", "yt_p2"), browser.search.value.page.tracks.map { it.id })
    }

    // ── 7. Safe Top-Result Preparation Policy Guards ────────────────────────

    @Test
    fun topResultPreparationRespectsConfidenceMeteredPowerSaveAndBufferingGuards() {
        val exact = track("yt_exact", "Starboy", "The Weeknd")
        val policy = PlaybackSourcePolicy(AudioQualityCeiling.HIGH)
        val idealEnv = TopResultPreparationPolicy.Environment(
            isOnline = true,
            isMetered = false,
            isPowerSaveMode = false,
            isPlaybackBuffering = false
        )

        assertTrue(TopResultPreparationPolicy.canPrepare(exact, confidenceScore = 95, policy = policy, env = idealEnv))
        assertFalse(TopResultPreparationPolicy.canPrepare(exact, confidenceScore = 50, policy = policy, env = idealEnv))
        assertFalse(TopResultPreparationPolicy.canPrepare(exact, confidenceScore = 95, policy = policy, env = idealEnv.copy(isMetered = true)))
        assertFalse(TopResultPreparationPolicy.canPrepare(exact, confidenceScore = 95, policy = policy, env = idealEnv.copy(isPowerSaveMode = true)))
        assertFalse(TopResultPreparationPolicy.canPrepare(exact, confidenceScore = 95, policy = policy, env = idealEnv.copy(isPlaybackBuffering = true)))
        assertFalse(TopResultPreparationPolicy.canPrepare(exact, confidenceScore = 95, policy = policy, env = idealEnv.copy(isOnline = false)))
    }
}
