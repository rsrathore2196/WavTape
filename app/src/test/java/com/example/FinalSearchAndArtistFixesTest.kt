package com.example

import com.example.data.cache.RecommendationTrackCodec
import com.example.data.local.PlaybackIntegrationSettings
import com.example.data.model.MusicTrack
import com.example.data.model.TrackArtistCredit
import com.example.data.remote.InternetArchiveApiService
import com.example.data.remote.StreamingAddons
import com.example.data.remote.YouTubeExploreParser
import com.example.data.remote.YouTubeMusicApiService
import com.example.data.repository.CanonicalArtistIdentity
import com.example.data.repository.CatalogArtist
import com.example.data.repository.CatalogDestination
import com.example.data.repository.CatalogPage
import com.example.data.repository.CatalogProvider
import com.example.data.repository.CatalogRepository
import com.example.data.repository.NativeSearchResult
import com.example.data.repository.TrackMetadataMerger
import com.example.playback.AudioQualityCeiling
import com.example.playback.LosslessDiagnostics
import com.example.playback.PlaybackSourcePolicy
import com.example.search.SearchCategories
import com.example.search.SearchTrackVersions
import com.example.ui.viewmodel.CatalogBrowserState
import com.example.ui.viewmodel.OptionalProviderStatus
import com.example.ui.viewmodel.isConfirmedEmpty
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import android.app.Application
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class FinalSearchAndArtistFixesTest {

    @Before
    fun resetCaches() {
        // Each test uses unique browse/track IDs so tests remain fully isolated.
    }

    private suspend fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) delay(15)
        }
    }

    // -------------------------------------------------------------------------
    // Fix 1: Recording-level deduplication
    // -------------------------------------------------------------------------

    @Test
    fun recordingLevelDeduplicationCollapsesEquivalentIdsAndPreservesDistinctVersionsAndOrder() {
        val studioYt = MusicTrack(
            id = "yt_studio00001",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationMs = 200_000L,
            coverUrl = "https://img.example/1.jpg",
            audioUrl = "",
            isrc = "USUG11904206",
            source = "Extended Stream"
        )
        val duplicateByIsrc = studioYt.copy(
            id = "yt_studio00002",
            title = "Blinding Lights (Official Audio)",
            album = "After Hours",
            durationMs = 201_500L,
            artistCredits = listOf(TrackArtistCredit("The Weeknd", "UC0WP5P-ufpRfjbNrmOWwLBQ", true))
        )
        val duplicateByMetadataNoIsrc = studioYt.copy(
            id = "yt_studio00003",
            isrc = "",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationMs = 202_000L
        )
        val remix = studioYt.copy(
            id = "yt_remix00001",
            title = "Blinding Lights (Chromatics Remix)",
            isrc = "",
            durationMs = 260_000L
        )
        val live = studioYt.copy(
            id = "yt_live000001",
            title = "Blinding Lights (Live)",
            isrc = "",
            durationMs = 215_000L
        )
        val secondSong = MusicTrack(
            id = "yt_second0001",
            title = "Save Your Tears",
            artist = "The Weeknd",
            album = "After Hours",
            durationMs = 215_000L,
            coverUrl = "https://img.example/2.jpg",
            audioUrl = "",
            source = "Extended Stream"
        )

        val merged = SearchTrackVersions.mergeUniqueTracks(
            existing = emptyList(),
            candidates = listOf(studioYt, duplicateByIsrc, duplicateByMetadataNoIsrc, secondSong, remix, live),
            catalogueSongIds = setOf(studioYt.id, duplicateByIsrc.id, duplicateByMetadataNoIsrc.id, secondSong.id, remix.id, live.id)
        )

        // Native ordering preserved: Blinding Lights -> Save Your Tears -> Remix -> Live
        assertEquals(listOf(studioYt.id, secondSong.id, remix.id, live.id), merged.map { it.id })
        // Richer verified credits from the duplicate recording were merged into the retained row.
        assertEquals("UC0WP5P-ufpRfjbNrmOWwLBQ", merged.first().artistCredits.single().browseId)
    }

    @Test
    fun recordingLevelDeduplicationPreservesDistinctStudioVsAcousticAndSameTitleDifferentDuration() {
        val original = MusicTrack(
            id = "yt_orig000001",
            title = "Midnight",
            artist = "Artist A",
            album = "Album One",
            durationMs = 190_000L,
            coverUrl = "",
            audioUrl = ""
        )
        val acoustic = original.copy(
            id = "yt_acou000001",
            title = "Midnight - Acoustic",
            durationMs = 192_000L
        )
        val differentRecordingLonger = original.copy(
            id = "yt_long000001",
            album = "Album Two",
            durationMs = 260_000L
        )
        val merged = SearchTrackVersions.mergeUniqueTracks(
            existing = emptyList(),
            candidates = listOf(original, acoustic, differentRecordingLonger)
        )
        assertEquals(listOf(original.id, acoustic.id, differentRecordingLonger.id), merged.map { it.id })
    }

    // -------------------------------------------------------------------------
    // Fix 2: Artist identity verification (missing MUSIC_PAGE_TYPE_ARTIST)
    // -------------------------------------------------------------------------

    @Test
    fun unverifiedArtistCandidateIsVerifiedViaBoundedBrowseAndCachedWhileNonArtistChannelIsRejected() = runBlocking {
        val legitimateId = "UC1111111111111111111111"
        val nonArtistChannelId = "UC2222222222222222222222"
        val browseCalls = AtomicInteger(0)

        fun artistHeaderResponse(name: String, channelId: String): String = JSONObject().apply {
            put("header", JSONObject().apply {
                put("musicImmersiveHeaderRenderer", JSONObject().apply {
                    put("title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", name))))
                    put("subscriptionButton", JSONObject().apply {
                        put("subscribeButtonRenderer", JSONObject().put("channelId", channelId))
                    })
                })
            })
            put("contents", JSONObject().put("singleColumnBrowseResultsRenderer", JSONObject().put("tabs", JSONArray())))
        }.toString()

        fun nonArtistChannelResponse(): String = JSONObject().apply {
            put("header", JSONObject().apply {
                put("c4TabbedHeaderRenderer", JSONObject().apply {
                    put("title", "Random Fan Upload Channel")
                })
            })
            put("contents", JSONObject().put("singleColumnBrowseResultsRenderer", JSONObject().put("tabs", JSONArray())))
        }.toString()

        val candidates = listOf(
            CatalogArtist(id = legitimateId, name = "Daft Punk", provider = CatalogProvider.YOUTUBE_MUSIC, verified = false),
            CatalogArtist(id = nonArtistChannelId, name = "Fan Uploads", provider = CatalogProvider.YOUTUBE_MUSIC, verified = false)
        )

        val fetcher: suspend (String) -> String = { browseId ->
            browseCalls.incrementAndGet()
            when (browseId) {
                legitimateId -> artistHeaderResponse("Daft Punk", legitimateId)
                else -> nonArtistChannelResponse()
            }
        }

        val firstPass = YouTubeMusicApiService.verifyArtistCandidates(candidates, maxNetworkCalls = 4, browseFetcher = fetcher)
        assertEquals(1, firstPass.values.distinctBy { it.id }.size)
        assertEquals(legitimateId, firstPass[legitimateId]?.id)
        assertTrue(firstPass[legitimateId]?.verified == true)
        assertFalse(firstPass.containsKey(nonArtistChannelId))
        assertEquals(2, browseCalls.get())

        // Second pass must hit positive + negative caches with ZERO additional browse calls.
        val secondPass = YouTubeMusicApiService.verifyArtistCandidates(candidates, maxNetworkCalls = 4, browseFetcher = fetcher)
        assertEquals(legitimateId, secondPass[legitimateId]?.id)
        assertFalse(secondPass.containsKey(nonArtistChannelId))
        assertEquals(2, browseCalls.get())
    }

    @Test
    fun homonymArtistsWithDifferentVerifiedBrowseIdsAreNeverMerged() {
        val first = CanonicalArtistIdentity.registerVerifiedArtist(
            CatalogArtist(id = "UC3333333333333333333333", name = "Nirvana", provider = CatalogProvider.YOUTUBE_MUSIC, verified = true)
        )
        val second = CanonicalArtistIdentity.registerVerifiedArtist(
            CatalogArtist(id = "UC4444444444444444444444", name = "Nirvana", provider = CatalogProvider.YOUTUBE_MUSIC, verified = true)
        )
        assertEquals("UC3333333333333333333333", CanonicalArtistIdentity.canonicalBrowseId(first.id))
        assertEquals("UC4444444444444444444444", CanonicalArtistIdentity.canonicalBrowseId(second.id))
        assertFalse(first.id == second.id)
    }

    // -------------------------------------------------------------------------
    // Fix 3: Controlled multi-batch background artist metadata recovery
    // -------------------------------------------------------------------------

    @Test
    fun multiBatchBackgroundArtistRecoveryUpdatesRemainingTracksInPlacePreservingTopAndOrder() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tracks = (1..12).map { idx ->
            MusicTrack(
                id = "yt_unk%08d".format(idx),
                title = "Track $idx",
                artist = "Unknown Artist",
                album = "Album $idx",
                durationMs = 180_000L + idx * 1_000L,
                coverUrl = "https://img.example/$idx.jpg",
                audioUrl = "",
                source = "Extended Stream"
            )
        }
        val batchCalls = AtomicInteger(0)
        val seenAcrossBatches = mutableSetOf<String>()

        val browser = CatalogBrowserState(
            repository = CatalogRepository(),
            scope = scope,
            catalogSearch = { _, _, _, _ ->
                CatalogPage(
                    tracks = tracks,
                    nativeTopResults = tracks.take(3).map { NativeSearchResult(track = it) },
                    catalogueSongIds = tracks.mapTo(mutableSetOf()) { it.id }
                )
            },
            observeAccountChanges = false,
            allowSupplementalDiscovery = false,
            deferredArtistRecoverer = { eligible, excluded, maxCalls ->
                batchCalls.incrementAndGet()
                // No ID already attempted should ever be passed in again.
                assertTrue(eligible.none { it.id in excluded })
                val slice = eligible.take(maxCalls)
                val recovered = slice.associate { t ->
                    seenAcrossBatches.add(t.id)
                    val verifiedId = "UC%022d".format(t.id.filter(Char::isDigit).toInt())
                    t.id to t.copy(
                        artist = "Recovered Artist ${t.id}",
                        artistCredits = listOf(TrackArtistCredit("Recovered Artist ${t.id}", verifiedId, true))
                    )
                }
                YouTubeMusicApiService.DeferredRecoveryBatch(
                    recovered = recovered,
                    attemptedIds = slice.mapTo(mutableSetOf()) { it.id }
                )
            }
        )

        try {
            browser.submitSearch("Track", SearchCategories.ALL)
            awaitCondition {
                val state = browser.search.value
                !state.loading && state.page.tracks.size == 12 &&
                    state.page.tracks.none { YouTubeExploreParser.isUnknownArtist(it.artist) }
            }
            val finalState = browser.search.value
            // 12 tracks recovered across 2 bounded batches (8 + 4), never repeated.
            assertEquals(2, batchCalls.get())
            assertEquals(12, seenAcrossBatches.size)
            // Original native ordering and Top Results keys preserved in place.
            assertEquals(tracks.map { it.id }, finalState.page.tracks.map { it.id })
            assertEquals(tracks.take(3).map { it.id }, finalState.display.top.mapNotNull { it.track?.id })
            assertTrue(finalState.display.top.all { !YouTubeExploreParser.isUnknownArtist(it.track?.artist.orEmpty()) })
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // Fix 4: Empty artist-credit handling
    // -------------------------------------------------------------------------

    @Test
    fun emptyInvalidAndUnverifiedCreditsFallBackToRegisteredVerifiedCreditsAndNeverOverwrite() {
        val trackId = "yt_credit0001"
        val verified = listOf(
            TrackArtistCredit("A. R. Rahman", "UC5555555555555555555555", true),
            TrackArtistCredit("Arijit Singh", "UC6666666666666666666666", true)
        )
        CanonicalArtistIdentity.registerTrackCredits(trackId, verified)

        // Null, blank, "[]", invalid JSON, and unverified-only JSON must fall back to verified registered credits.
        assertEquals(verified, CanonicalArtistIdentity.decodeTrackCredits(null, trackId))
        assertEquals(verified, CanonicalArtistIdentity.decodeTrackCredits("", trackId))
        assertEquals(verified, CanonicalArtistIdentity.decodeTrackCredits("   ", trackId))
        assertEquals(verified, CanonicalArtistIdentity.decodeTrackCredits("[]", trackId))
        assertEquals(verified, CanonicalArtistIdentity.decodeTrackCredits("{broken json", trackId))
        assertEquals(
            verified,
            CanonicalArtistIdentity.decodeTrackCredits("""[{"name":"A. R. Rahman","browseId":"","verified":false}]""", trackId)
        )

        // resolveEncodedTrackCredits must never overwrite valid fallback credits with "[]" or blank.
        val validJson = CanonicalArtistIdentity.encodeTrackCredits(verified, trackId)
        val preserved = CanonicalArtistIdentity.resolveEncodedTrackCredits("[]", trackId, fallbackRaw = validJson)
        assertEquals(verified, CanonicalArtistIdentity.decodeTrackCredits(preserved))

        // TrackMetadataMerger must preserve verified credits when incoming has empty credits.
        val existing = MusicTrack(trackId, "Agar Tum Saath Ho", "A. R. Rahman, Arijit Singh", "Tamasha", 341_000L, "", "", artistCredits = verified)
        val incomingEmpty = existing.copy(artistCredits = emptyList())
        val merged = TrackMetadataMerger.merge(existing, incomingEmpty)
        assertEquals(verified, merged.artistCredits)

        // RecommendationTrackCodec must decode/preserve registered verified credits even when JSON has empty credits.
        val legacyJson = JSONObject().apply {
            put("id", trackId)
            put("title", "Agar Tum Saath Ho")
            put("artist", "A. R. Rahman, Arijit Singh")
            put("album", "Tamasha")
            put("duration", 341_000L)
            put("cover", "")
            put("artistCredits", "[]")
        }
        val decoded = RecommendationTrackCodec.decode(JSONArray().put(legacyJson)).singleOrNull()
        assertNotNull(decoded)
        assertEquals(verified, decoded!!.artistCredits)
    }

    // -------------------------------------------------------------------------
    // Fix 5: Optional-provider failure handling
    // -------------------------------------------------------------------------

    @Test
    fun optionalAddonFailureIsSurfacedNeverConfirmedEmptyAndPreservesCoreResults() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val server = "https://addon.example"
        val coreTrack = MusicTrack("yt_core000001", "Starboy", "The Weeknd", "Starboy", 230_000L, "", "")
        val browser = CatalogBrowserState(
            repository = CatalogRepository(),
            scope = scope,
            catalogSearch = { _, _, _, _ -> CatalogPage(tracks = listOf(coreTrack), catalogueSongIds = setOf(coreTrack.id)) },
            addonSearch = { _, _ -> throw IOException("Addon unreachable") },
            observeAccountChanges = false,
            allowSupplementalDiscovery = true
        )
        try {
            browser.setSourcePolicy(PlaybackSourcePolicy(AudioQualityCeiling.MAX))
            browser.setStreamingAddon(PlaybackIntegrationSettings(addonEnabled = true, addonUrl = server))
            browser.submitSearch("Starboy", SearchCategories.ALL)
            awaitCondition {
                val s = browser.search.value
                !s.loading && !s.addonLoading && s.addonStatus == OptionalProviderStatus.FAILED
            }
            val state = browser.search.value
            assertEquals(OptionalProviderStatus.FAILED, state.addonStatus)
            assertNotNull(state.addonError)
            assertFalse(state.isConfirmedEmpty())
            assertEquals(listOf(coreTrack.id), state.page.tracks.map { it.id })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun emptyCoreWithFailedAddonOrArchiveNeverReportsConfirmedEmpty() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val server = "https://addon.example"
        val browser = CatalogBrowserState(
            repository = CatalogRepository(),
            scope = scope,
            catalogSearch = { _, _, _, _ -> CatalogPage() },
            addonSearch = { _, _ -> throw IOException("Server 503") },
            archiveSearch = { _, _, _, _ ->
                InternetArchiveApiService.LosslessSearchPage(
                    isSuccessful = false,
                    failure = LosslessDiagnostics.Reason.NETWORK_TIMEOUT,
                    exhaustive = false
                )
            },
            observeAccountChanges = false,
            allowSupplementalDiscovery = true
        )
        try {
            browser.setSourcePolicy(PlaybackSourcePolicy(AudioQualityCeiling.MAX))
            browser.setStreamingAddon(PlaybackIntegrationSettings(addonEnabled = true, addonUrl = server))
            browser.submitSearch("Rare Recording", SearchCategories.ALL)
            awaitCondition {
                val s = browser.search.value
                !s.loading && !s.addonLoading && !s.archiveLoading &&
                    s.addonStatus == OptionalProviderStatus.FAILED &&
                    s.archiveStatus == OptionalProviderStatus.FAILED
            }
            val state = browser.search.value
            assertFalse("Must never report confirmed empty when eligible optional providers failed", state.isConfirmedEmpty())
            assertEquals(OptionalProviderStatus.FAILED, state.addonStatus)
            assertEquals(OptionalProviderStatus.FAILED, state.archiveStatus)
            assertNotNull(state.addonError)
            assertNotNull(state.archiveMessage)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun disabledAndSkippedOptionalProvidersAreDistinguishedFromFailedAndEmpty() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val browser = CatalogBrowserState(
            repository = CatalogRepository(),
            scope = scope,
            catalogSearch = { _, _, _, _ -> CatalogPage() },
            observeAccountChanges = false,
            allowSupplementalDiscovery = true
        )
        try {
            browser.submitSearch("Nothing Here", SearchCategories.ALL)
            awaitCondition { !browser.search.value.loading && browser.search.value.initialCompleted }
            val disabledState = browser.search.value
            assertEquals(OptionalProviderStatus.DISABLED, disabledState.addonStatus)
            assertEquals(OptionalProviderStatus.DISABLED, disabledState.archiveStatus)
            assertTrue(disabledState.isConfirmedEmpty())

            browser.selectType(SearchCategories.ALBUMS)
            awaitCondition { !browser.search.value.loading && browser.search.value.type == SearchCategories.ALBUMS }
            val skippedState = browser.search.value
            assertEquals(OptionalProviderStatus.SKIPPED, skippedState.addonStatus)
            assertEquals(OptionalProviderStatus.SKIPPED, skippedState.archiveStatus)
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // Fix 6: Optimised partial-search retries
    // -------------------------------------------------------------------------

    @Test
    fun retrySearchRetriesOnlyFailedOptionalAddonWithoutRepeatingCoreSearch() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val server = "https://addon.example"
        val coreCalls = AtomicInteger(0)
        val addonCalls = AtomicInteger(0)
        val coreTrack = MusicTrack("yt_core000002", "Instant Crush", "Daft Punk", "RAM", 337_000L, "", "")
        val addonTrack = MusicTrack(
            id = StreamingAddons.catalogTrackId(server, "ic-live"),
            title = "Instant Crush (Extended)",
            artist = "Daft Punk",
            album = "RAM",
            durationMs = 400_000L,
            coverUrl = "",
            audioUrl = "",
            source = "Streaming Addon: Personal"
        )
        val browser = CatalogBrowserState(
            repository = CatalogRepository(),
            scope = scope,
            catalogSearch = { _, _, _, _ ->
                coreCalls.incrementAndGet()
                CatalogPage(tracks = listOf(coreTrack), catalogueSongIds = setOf(coreTrack.id))
            },
            addonSearch = { _, _ ->
                if (addonCalls.incrementAndGet() == 1) throw IOException("Temporary failure")
                listOf(addonTrack)
            },
            observeAccountChanges = false,
            allowSupplementalDiscovery = true
        )
        try {
            browser.setSourcePolicy(PlaybackSourcePolicy(AudioQualityCeiling.MAX))
            browser.setStreamingAddon(PlaybackIntegrationSettings(addonEnabled = true, addonUrl = server))
            browser.submitSearch("Instant Crush", SearchCategories.ALL)
            awaitCondition {
                val s = browser.search.value
                !s.loading && !s.addonLoading && s.addonStatus == OptionalProviderStatus.FAILED
            }
            assertEquals(1, coreCalls.get())
            assertEquals(1, addonCalls.get())

            browser.retrySearch()
            awaitCondition {
                val s = browser.search.value
                !s.addonLoading && s.addonStatus == OptionalProviderStatus.SUCCESS
            }
            // Core catalogue search MUST NOT have been repeated!
            assertEquals(1, coreCalls.get())
            assertEquals(2, addonCalls.get())
            assertEquals(listOf(coreTrack.id, addonTrack.id), browser.search.value.page.tracks.map { it.id })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun retrySearchInAllRetriesOnlyFailedCategoryAndPreservesSuccessfulCategoriesAndOrder() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val unfilteredCalls = AtomicInteger(0)
        val albumsCalls = AtomicInteger(0)
        val playlistsCalls = AtomicInteger(0)
        val trackCalls = AtomicInteger(0)

        val nativeTrack = MusicTrack("yt_daft000001", "Get Lucky", "Daft Punk", "RAM", 248_000L, "", "")
        val albumJson = JSONObject().apply {
            put("contents", JSONObject().apply {
                put("tabbedSearchResultsRenderer", JSONObject().apply {
                    put("tabs", JSONArray().put(JSONObject().apply {
                        put("tabRenderer", JSONObject().apply {
                            put("content", JSONObject().apply {
                                put("sectionListRenderer", JSONObject().apply {
                                    put("contents", JSONArray().put(JSONObject().apply {
                                        put("musicShelfRenderer", JSONObject().apply {
                                            put("title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "Albums"))))
                                            put("contents", JSONArray().put(JSONObject().apply {
                                                put("musicResponsiveListItemRenderer", JSONObject().apply {
                                                    put("navigationEndpoint", JSONObject().apply {
                                                        put("browseEndpoint", JSONObject().apply {
                                                            put("browseId", "MPREb_ram12345")
                                                            put("browseEndpointContextSupportedConfigs", JSONObject().apply {
                                                                put("browseEndpointContextMusicConfig", JSONObject().put("pageType", "MUSIC_PAGE_TYPE_ALBUM"))
                                                            })
                                                        })
                                                    })
                                                    put("flexColumns", JSONArray().apply {
                                                        put(JSONObject().put("musicResponsiveListItemFlexColumnRenderer", JSONObject().put("text", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "Random Access Memories"))))))
                                                        put(JSONObject().put("musicResponsiveListItemFlexColumnRenderer", JSONObject().put("text", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "Album")).put(JSONObject().put("text", " • ")).put(JSONObject().put("text", "Daft Punk"))))))
                                                    })
                                                })
                                            }))
                                        })
                                    }))
                                })
                            })
                        })
                    }))
                })
            })
        }.toString()

        val emptyShelfJson = JSONObject().apply {
            put("contents", JSONObject().apply {
                put("tabbedSearchResultsRenderer", JSONObject().apply {
                    put("tabs", JSONArray().put(JSONObject().apply {
                        put("tabRenderer", JSONObject().apply {
                            put("content", JSONObject().apply {
                                put("sectionListRenderer", JSONObject().put("contents", JSONArray()))
                            })
                        })
                    }))
                })
            })
        }.toString()

        val repo = CatalogRepository(
            trackSearchLoader = { _, _ ->
                trackCalls.incrementAndGet()
                com.example.data.remote.AudioRoutingService.SearchPage(
                    tracks = listOf(nativeTrack),
                    standardNext = null,
                    youtubeNext = null,
                    catalogueSongIds = setOf(nativeTrack.id)
                )
            },
            unfilteredSearchLoader = { _, _, _, _ ->
                unfilteredCalls.incrementAndGet()
                emptyShelfJson
            },
            nativeEntitySearchLoader = { _, params, _ ->
                when (params) {
                    "EgWKAQIYAWoKEAkQChAFEAMQBA==" -> { // ALBUMS
                        if (albumsCalls.incrementAndGet() == 1) throw IOException("Albums failed")
                        albumJson
                    }
                    "EgWKAQIoAWoKEAkQChAFEAMQBA==" -> { // PLAYLISTS
                        playlistsCalls.incrementAndGet()
                        emptyShelfJson
                    }
                    else -> emptyShelfJson
                }
            }
        )

        val browser = CatalogBrowserState(
            repository = repo,
            scope = scope,
            observeAccountChanges = false,
            allowSupplementalDiscovery = false
        )

        try {
            browser.submitSearch("Daft Punk", SearchCategories.ALL)
            awaitCondition {
                val s = browser.search.value
                !s.loading && s.initialCompleted && s.page.warning != null
            }
            assertEquals(1, unfilteredCalls.get())
            assertEquals(1, trackCalls.get())
            assertEquals(1, albumsCalls.get())
            assertEquals(1, playlistsCalls.get())
            assertEquals(listOf(nativeTrack.id), browser.search.value.page.tracks.map { it.id })
            assertTrue(browser.search.value.page.albums.isEmpty())

            // Retry must re-request ONLY failed Albums, NOT unfiltered, tracks, or playlists!
            browser.retrySearch()
            awaitCondition {
                val s = browser.search.value
                !s.loading && s.page.albums.isNotEmpty()
            }
            assertEquals(1, unfilteredCalls.get())
            assertEquals(1, trackCalls.get())
            assertEquals(1, playlistsCalls.get())
            assertEquals(2, albumsCalls.get())
            assertEquals(listOf(nativeTrack.id), browser.search.value.page.tracks.map { it.id })
            assertEquals("Random Access Memories", browser.search.value.page.albums.single().title)
        } finally {
            scope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // Fix 7: Alternative-version detection
    // -------------------------------------------------------------------------

    @Test
    fun alternativeVersionDetectionProtectsLegitimateTitlesAndRecognizesUnambiguousVersionsAndQueryIntent() {
        fun track(id: String, title: String, album: String = "Studio Album") = MusicTrack(
            id = id,
            title = title,
            artist = "Artist",
            album = album,
            durationMs = 200_000L,
            coverUrl = "",
            audioUrl = ""
        )

        // Legitimate song titles containing Live, Mix, Edit, Cover, Acoustic words must NOT be misclassified.
        val protectedTitles = listOf(
            "Born to Live",
            "Live Forever",
            "Live and Let Die",
            "The Mix",
            "Mix Tape",
            "Last Edit",
            "Edit the Sad Parts",
            "Cover Me",
            "Under Cover",
            "Undercover",
            "Cover Girl",
            "Radio",
            "Instrumental Love"
        )
        for ((idx, title) in protectedTitles.withIndex()) {
            val t = track("yt_safe%06d".format(idx), title)
            assertFalse("Expected '$title' NOT to be classified as alternative version",
                SearchTrackVersions.isAlternativeVersion(t, catalogueSongIds = setOf(t.id), query = title))
        }

        // Decorated and unambiguous undecorated version labels MUST be recognized.
        val clearVersions = listOf(
            "Blinding Lights (Live)" to "",
            "Blinding Lights - Acoustic" to "",
            "Blinding Lights Remix" to "",
            "Blinding Lights Slowed + Reverb" to "",
            "Blinding Lights Sped Up" to "",
            "Blinding Lights Karaoke" to "",
            "Blinding Lights Radio Edit" to "",
            "Blinding Lights Live at Wembley" to "",
            "Blinding Lights" to "After Hours (Live Edition)"
        )
        for ((idx, pair) in clearVersions.withIndex()) {
            val (title, album) = pair
            val t = track("yt_ver%07d".format(idx), title, album.ifBlank { "Studio Album" })
            assertTrue("Expected '$title' (album='$album') to be classified as alternative version",
                SearchTrackVersions.isAlternativeVersion(t, catalogueSongIds = setOf(t.id), query = "Blinding Lights"))
        }

        // Ambiguous undecorated suffix ("Blinding Lights Live") recognized when query explicitly expresses live intent,
        // while keeping "Live Forever" protected even when query is "Live Forever"!
        val undecoratedLive = track("yt_live000009", "Blinding Lights Live")
        assertTrue(
            SearchTrackVersions.isAlternativeVersion(
                undecoratedLive,
                catalogueSongIds = setOf(undecoratedLive.id),
                query = "blinding lights live"
            )
        )
        val liveForever = track("yt_safe999999", "Live Forever")
        assertFalse(
            SearchTrackVersions.isAlternativeVersion(
                liveForever,
                catalogueSongIds = setOf(liveForever.id),
                query = "live forever"
            )
        )
    }

    @Test
    fun roomMigration21To22PreservesUserDataAndNeverOverwritesValidCreditsWithEmptyPayload() = runBlocking {
        val context: android.content.Context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        val dbName = "final_fixes_migration_v21_to_v22.db"
        context.deleteDatabase(dbName)
        try {
            val schemaFile = listOf(
                java.io.File("schemas/com.example.data.local.MusicDatabase/21.json"),
                java.io.File("app/schemas/com.example.data.local.MusicDatabase/21.json"),
                java.io.File("../app/schemas/com.example.data.local.MusicDatabase/21.json")
            ).firstOrNull { it.exists() } ?: error("21.json schema not found")
            val fixtureSchema = JSONObject(schemaFile.readText()).getJSONObject("database")

            androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(dbName)
                    .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(21) {
                        override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                            val entities = fixtureSchema.getJSONArray("entities")
                            for (i in 0 until entities.length()) {
                                val entity = entities.getJSONObject(i)
                                val table = entity.getString("tableName")
                                db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                                val indices = entity.optJSONArray("indices")
                                if (indices != null) {
                                    for (j in 0 until indices.length()) {
                                        db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                                    }
                                }
                            }
                            db.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                            db.execSQL("INSERT INTO room_master_table (id, identity_hash) VALUES (42, ?)", arrayOf(fixtureSchema.getString("identityHash")))
                            db.execSQL(
                                """
                                INSERT INTO tracks (id, title, artist, album, durationMs, coverUrl, audioUrl, bitrateKbps, qualityBadge, genre, isLiked, isCached, lastPlayedAt, addedAt, singers, writer, language, year, source, isrc)
                                VALUES ('yt_mig0000001', 'Saved Song', 'Original Artist', 'Album', 210000, 'file:///cover.jpg', 'file:///song.mp3', 320, 'HD', 'Pop', 1, 1, 1700000000000, 1690000000000, 'Original Artist', '', 'English', '2024', 'YouTube Music', 'USMIG2400001')
                                """.trimIndent()
                            )
                        }

                        override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                            error("Unexpected upgrade during fixture creation")
                        }
                    }).build()
            ).use { old ->
                assertEquals(21, old.writableDatabase.version)
            }

            val room = androidx.room.Room.databaseBuilder(
                context,
                com.example.data.local.MusicDatabase::class.java,
                dbName
            )
                .addMigrations(*com.example.data.local.MusicDatabase.ALL_MIGRATIONS)
                .allowMainThreadQueries()
                .build()
            try {
                assertEquals(22, room.openHelper.writableDatabase.version)
                val migrated = requireNotNull(room.musicDao().getTrackById("yt_mig0000001"))
                assertEquals("Saved Song", migrated.title)
                assertTrue(migrated.isLiked)
                assertTrue(migrated.isCached)
                assertEquals("[]", migrated.artistCredits)

                val verified = TrackArtistCredit("Original Artist", "UC9876543210987654321098", verified = true)
                CanonicalArtistIdentity.registerTrackCredits("yt_mig0000001", listOf(verified))
                // Even when stored column is "[]", toMusicTrack falls back to verified credits for this trackId.
                assertEquals(listOf(verified), migrated.toMusicTrack().artistCredits)

                // Persisting verified credits and later merging an entity with empty "[]" must preserve valid credits.
                val enriched = com.example.data.local.TrackEntity.fromMusicTrack(migrated.toMusicTrack().copy(artistCredits = listOf(verified)))
                room.musicDao().mergeTracksMetadata(listOf(enriched))
                room.musicDao().mergeTracksMetadata(listOf(enriched.copy(artistCredits = "[]")))
                val storedAfterEmptyMerge = requireNotNull(room.musicDao().getTrackById("yt_mig0000001"))
                assertTrue(storedAfterEmptyMerge.isLiked)
                assertTrue(storedAfterEmptyMerge.isCached)
                assertEquals(listOf(verified), storedAfterEmptyMerge.toMusicTrack().artistCredits)
            } finally {
                room.close()
            }
        } finally {
            context.deleteDatabase(dbName)
        }
    }
}
