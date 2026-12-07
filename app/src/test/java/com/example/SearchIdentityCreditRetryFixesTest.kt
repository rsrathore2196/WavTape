package com.example

import android.app.Application
import com.example.data.local.ListeningTotal
import com.example.data.local.PlaybackIntegrationSettings
import com.example.data.local.TrackEntity
import com.example.data.model.MusicTrack
import com.example.data.model.TrackArtistCredit
import com.example.data.remote.StreamingAddons
import com.example.data.remote.YouTubeExploreParser
import com.example.data.remote.YouTubeMusicApiService
import com.example.data.repository.ArtistReleaseSection
import com.example.data.repository.CanonicalArtistIdentity
import com.example.data.repository.CatalogAlbum
import com.example.data.repository.CatalogArtist
import com.example.data.repository.CatalogArtistProfile
import com.example.data.repository.CatalogDestination
import com.example.data.repository.CatalogPage
import com.example.data.repository.CatalogProvider
import com.example.data.repository.CatalogRepository
import com.example.data.repository.ListeningSummary
import com.example.data.repository.NativeSearchResult
import com.example.data.repository.TrackMetadataMerger
import com.example.data.repository.TrackMetadataResolver
import com.example.recommendation.HomeRecommendationPolicy
import com.example.playback.AudioQualityCeiling
import com.example.playback.PlaybackSource
import com.example.playback.PlaybackSourceKind
import com.example.playback.PlaybackSourcePolicy
import com.example.search.SearchCategories
import com.example.search.SearchMediaKind
import com.example.ui.viewmodel.CatalogBrowserState
import com.example.ui.viewmodel.CatalogSearchState
import com.example.ui.viewmodel.OptionalProviderStatus
import com.example.ui.viewmodel.withPage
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class SearchIdentityCreditRetryFixesTest {

    private suspend fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) delay(15)
        }
    }

    // =========================================================================
    // Fix 1: Canonical artist profile deduplication
    // =========================================================================

    @Test
    fun canonicalArtistDeduplicationConsolidatesOfficialAndTopicProfilesAcrossSurfaces() = runBlocking {
        val officialId = "UC_OFFICIAL_DD_10000001"
        val topicId = "UC_TOPIC_DD_10000000002"
        val fanId = "UC_FAN_DD_1000000000003"
        val sharedSong = MusicTrack(
            id = "yt_ddsong00001",
            title = "G.O.A.T.",
            artist = "Diljit Dosanjh",
            album = "G.O.A.T.",
            durationMs = 223_000L,
            coverUrl = "https://img.example/goat.jpg",
            audioUrl = ""
        )

        val candidates = listOf(
            CatalogArtist(
                id = topicId,
                name = "Diljit Dosanjh - Topic",
                image = "https://img.example/dd_topic.jpg",
                provider = CatalogProvider.YOUTUBE_MUSIC,
                verified = true
            ),
            CatalogArtist(
                id = officialId,
                name = "Diljit Dosanjh",
                image = "https://img.example/dd_official.jpg",
                provider = CatalogProvider.YOUTUBE_MUSIC,
                verified = true
            ),
            CatalogArtist(
                id = fanId,
                name = "Diljit Dosanjh Fan Page",
                image = "https://img.example/dd_fan.jpg",
                provider = CatalogProvider.YOUTUBE_MUSIC,
                verified = true
            )
        )

        val fetchCalls = AtomicInteger(0)
        val reconciled = YouTubeMusicApiService.reconcileDuplicateArtists(
            artists = candidates,
            context = null,
            maxNetworkCalls = 4
        ) { browseId ->
            fetchCalls.incrementAndGet()
            when (browseId) {
                officialId -> artistBrowseJson(
                    title = "Diljit Dosanjh",
                    channelId = officialId,
                    subscribers = "10M subscribers",
                    songId = "ddsong00001",
                    songTitle = "G.O.A.T.",
                    albumId = "MPREb_goat001",
                    albumTitle = "G.O.A.T.",
                    dedicatedHeader = true
                )
                topicId -> artistBrowseJson(
                    title = "Diljit Dosanjh - Topic",
                    channelId = officialId,
                    subscribers = "",
                    songId = "ddsong00001",
                    songTitle = "G.O.A.T.",
                    albumId = "MPREb_goat001",
                    albumTitle = "G.O.A.T.",
                    dedicatedHeader = false
                )
                else -> "{}"
            }
        }

        // Topic + official consolidate into the single official YouTube Music profile; fan page is excluded.
        assertEquals(1, reconciled.size)
        assertEquals(officialId, reconciled.single().id)
        assertEquals("Diljit Dosanjh", reconciled.single().name)
        assertEquals(officialId, CanonicalArtistIdentity.canonicalBrowseId(topicId))

        // Artists tab, Top Results, and All-tab Artists shelf stay consolidated.
        val page = CatalogPage(
            tracks = listOf(sharedSong),
            artists = candidates,
            nativeTopResults = listOf(
                NativeSearchResult(destination = CatalogDestination.Artist(candidates[0])),
                NativeSearchResult(destination = CatalogDestination.Artist(candidates[1]))
            )
        )
        val allState = CatalogSearchState(query = "Diljit Dosanjh", type = SearchCategories.ALL).withPage(page)
        assertEquals(1, allState.display.top.count { it.destination is CatalogDestination.Artist })
        assertEquals(officialId, (allState.display.top.first().destination as CatalogDestination.Artist).artist.id)
        assertEquals(1, allState.display.artists.size)
        assertEquals(officialId, allState.display.artists.single().id)

        val artistsTabState = CatalogSearchState(query = "Diljit Dosanjh", type = SearchCategories.ARTISTS).withPage(page)
        assertEquals(1, artistsTabState.display.artists.size)
        assertEquals(officialId, artistsTabState.display.artists.single().id)

        // Suggestions surface also deduplicates by canonical ID and excludes fan channels.
        val suggestionJson = JSONObject().put(
            "contents", JSONArray().put(
                JSONObject().put(
                    "searchSuggestionsSectionRenderer", JSONObject().put(
                        "contents", JSONArray()
                            .put(artistShelfItem("Diljit Dosanjh - Topic", topicId))
                            .put(artistShelfItem("Diljit Dosanjh", officialId))
                            .put(artistShelfItem("Diljit Dosanjh Fan Club", fanId))
                    )
                )
            )
        )
        val suggestions = YouTubeExploreParser.parseSearchSuggestions("Diljit Dosanjh", suggestionJson)
        val suggestionArtists = suggestions.mediaSuggestions.filter { it.kind == SearchMediaKind.ARTIST }
        assertEquals(1, suggestionArtists.size)
        assertEquals(
            officialId,
            (suggestionArtists.single().destination as CatalogDestination.Artist).artist.id
        )
    }

    @Test
    fun canonicalArtistDeduplicationPreservesDistinctHomonymousArtistsAndCachesNegativeResult() = runBlocking {
        val homonymA = "UC_HOMONYM_ALPHA_100001"
        val homonymB = "UC_HOMONYM_BETA_1000002"
        val artistA = CatalogArtist(
            id = homonymA,
            name = "Rohan",
            image = "https://img.example/rohan_a.jpg",
            provider = CatalogProvider.YOUTUBE_MUSIC,
            verified = true
        )
        val artistB = CatalogArtist(
            id = homonymB,
            name = "Rohan",
            image = "https://img.example/rohan_b.jpg",
            provider = CatalogProvider.YOUTUBE_MUSIC,
            verified = true
        )

        val candidates = listOf(artistA, artistB)
        val calls = AtomicInteger(0)
        val firstPass = YouTubeMusicApiService.reconcileDuplicateArtists(
            artists = candidates,
            context = null,
            maxNetworkCalls = 4
        ) { browseId ->
            calls.incrementAndGet()
            when (browseId) {
                homonymA -> artistBrowseJson(
                    title = "Rohan",
                    channelId = homonymA,
                    subscribers = "50K subscribers",
                    songId = "rohan_a_001",
                    songTitle = "Desert Wind",
                    albumId = "MPREb_rohan_a",
                    albumTitle = "Mirage",
                    dedicatedHeader = true
                )
                homonymB -> artistBrowseJson(
                    title = "Rohan",
                    channelId = homonymB,
                    subscribers = "80K subscribers",
                    songId = "rohan_b_001",
                    songTitle = "Neon Subway",
                    albumId = "MPREb_rohan_b",
                    albumTitle = "Nightline",
                    dedicatedHeader = true
                )
                else -> "{}"
            }
        }

        assertEquals(2, firstPass.size)
        assertEquals(setOf(homonymA, homonymB), firstPass.map { it.id }.toSet())
        assertEquals(homonymA, CanonicalArtistIdentity.canonicalBrowseId(homonymA))
        assertEquals(homonymB, CanonicalArtistIdentity.canonicalBrowseId(homonymB))
        assertEquals(2, calls.get())

        // Second pass reuses cached non-duplicate pair without extra network lookups.
        val secondPass = YouTubeMusicApiService.reconcileDuplicateArtists(
            artists = candidates,
            context = null,
            maxNetworkCalls = 4
        ) { _ ->
            calls.incrementAndGet()
            "{}"
        }
        assertEquals(2, secondPass.size)
        assertEquals(2, calls.get())
    }

    // =========================================================================
    // Fix 2: Multi-artist credits and individual artist navigation
    // =========================================================================

    @Test
    fun multiArtistCreditsStayIndependentRepairMalformedHistoricalStringsAndProtectBandNames() = runBlocking {
        val diljitId = "UC_DILJIT_VERIFY_200001"
        val hardKaurId = "UC_HARDKAUR_VER_2000002"
        val simonGarfunkelId = "UC_SIMON_GARFUN_2000003"
        val tylerId = "UC_TYLER_CREATO_2000004"
        val ewfId = "UC_EARTH_WIND_F_2000005"

        // Combined string must NEVER match a single artist alias or pollute canonical identity.
        assertFalse(CanonicalArtistIdentity.matchesCreditAlias("Diljit Dosanjh", "Diljit Dosanjh, Hard Kaur"))
        assertTrue(CanonicalArtistIdentity.isMalformedCombinedArtistName("Diljit Dosanjh, Hard Kaur"))
        assertEquals(
            listOf("Diljit Dosanjh", "Hard Kaur"),
            CanonicalArtistIdentity.splitMalformedCombinedArtistNames("Diljit Dosanjh, Hard Kaur")
        )

        // Legitimate band/artist names with "&" or "," are NOT split.
        assertFalse(CanonicalArtistIdentity.isMalformedCombinedArtistName("Simon & Garfunkel"))
        assertFalse(CanonicalArtistIdentity.isMalformedCombinedArtistName("Tyler, The Creator"))
        assertFalse(CanonicalArtistIdentity.isMalformedCombinedArtistName("Earth, Wind & Fire"))
        assertEquals(listOf("Simon & Garfunkel"), CanonicalArtistIdentity.splitMalformedCombinedArtistNames("Simon & Garfunkel"))
        assertEquals(listOf("Tyler, The Creator"), CanonicalArtistIdentity.splitMalformedCombinedArtistNames("Tyler, The Creator"))
        assertEquals(listOf("Earth, Wind & Fire"), CanonicalArtistIdentity.splitMalformedCombinedArtistNames("Earth, Wind & Fire"))

        // Register legitimate band and primary artist cleanly.
        CanonicalArtistIdentity.register(diljitId, "Diljit Dosanjh")
        CanonicalArtistIdentity.register(simonGarfunkelId, "Simon & Garfunkel")
        CanonicalArtistIdentity.register(tylerId, "Tyler, The Creator")
        CanonicalArtistIdentity.register(ewfId, "Earth, Wind & Fire")
        // Attempting to register a malformed combined string must NOT overwrite Diljit's canonical name.
        assertNull(CanonicalArtistIdentity.register(diljitId, "Diljit Dosanjh, Hard Kaur"))
        assertEquals("Diljit Dosanjh", CanonicalArtistIdentity.byBrowseId(diljitId)?.canonicalName)

        // Historical malformed single credit carrying Diljit's browseId for a combined string is safely repaired:
        // Diljit keeps his verified ID; Hard Kaur becomes an independent unverified credit (never linked to Diljit's ID).
        val malformed = listOf(TrackArtistCredit("Diljit Dosanjh, Hard Kaur", diljitId, verified = true))
        val repaired = CanonicalArtistIdentity.repairCredits(malformed)
        assertEquals(2, repaired.size)
        assertEquals("Diljit Dosanjh", repaired[0].name)
        assertEquals(diljitId, repaired[0].browseId)
        assertTrue(repaired[0].verified)
        assertEquals("Hard Kaur", repaired[1].name)
        assertEquals("", repaired[1].browseId)
        assertFalse(repaired[1].verified)

        // Room persistence round-trip preserves repaired structured credits accurately.
        val trackWithMalformed = MusicTrack(
            id = "yt_collab_track_01",
            title = "Move Your Lakk",
            artist = "Diljit Dosanjh, Hard Kaur",
            album = "Noor",
            durationMs = 205_000L,
            coverUrl = "https://img.example/noor.jpg",
            audioUrl = "",
            artistCredits = malformed
        )
        val roundTripped = TrackEntity.fromMusicTrack(trackWithMalformed).toMusicTrack()
        assertEquals(2, roundTripped.artistCredits.size)
        assertEquals("Diljit Dosanjh", roundTripped.artistCredits[0].name)
        assertEquals(diljitId, roundTripped.artistCredits[0].browseId)
        assertTrue(roundTripped.artistCredits[0].verified)
        assertEquals("Hard Kaur", roundTripped.artistCredits[1].name)
        assertEquals("", roundTripped.artistCredits[1].browseId)
        assertFalse(roundTripped.artistCredits[1].verified)

        // TrackMetadataResolver.initial reflects independent credits: primary verified, collaborator unverified.
        val initial = TrackMetadataResolver.initial(roundTripped)
        assertEquals(2, initial.artists.size)
        assertTrue(CanonicalArtistIdentity.isVerifiedBrowseId(initial.artists[0]))
        assertEquals(diljitId, initial.artists[0].id)
        assertFalse(CanonicalArtistIdentity.isVerifiedBrowseId(initial.artists[1]))
        assertEquals("Hard Kaur", initial.artists[1].name)

        // Bounded individual resolution verifies Hard Kaur to her own canonical ID without touching Diljit's ID,
        // while keeping unverified third collaborator unverified.
        val trackThreeArtists = MusicTrack(
            id = "yt_collab_track_02",
            title = "Collaboration Anthem",
            artist = "Diljit Dosanjh, Hard Kaur, Guest Vocalist",
            album = "Anthology",
            durationMs = 210_000L,
            coverUrl = "https://img.example/anthology.jpg",
            audioUrl = "",
            artistCredits = listOf(
                TrackArtistCredit("Diljit Dosanjh", diljitId, verified = true),
                TrackArtistCredit("Hard Kaur", "", verified = false),
                TrackArtistCredit("Guest Vocalist", "", verified = false)
            )
        )
        val context = RuntimeEnvironment.getApplication()
        val resolved = TrackMetadataResolver.resolve(
            context = context,
            track = trackThreeArtists,
            individualArtistResolver = { name ->
                when (name) {
                    "Hard Kaur" -> CatalogArtist(
                        id = hardKaurId,
                        name = "Hard Kaur",
                        provider = CatalogProvider.YOUTUBE_MUSIC,
                        verified = true
                    )
                    else -> null
                }
            }
        )
        assertEquals(3, resolved.artists.size)
        assertEquals("Diljit Dosanjh", resolved.artists[0].name)
        assertEquals(diljitId, resolved.artists[0].id)
        assertTrue(CanonicalArtistIdentity.isVerifiedBrowseId(resolved.artists[0]))

        assertEquals("Hard Kaur", resolved.artists[1].name)
        assertEquals(hardKaurId, resolved.artists[1].id)
        assertTrue(CanonicalArtistIdentity.isVerifiedBrowseId(resolved.artists[1]))

        assertEquals("Guest Vocalist", resolved.artists[2].name)
        assertFalse(CanonicalArtistIdentity.isVerifiedBrowseId(resolved.artists[2]))
    }

    // =========================================================================
    // Fix 3: Prevent cross-recording metadata contamination
    // =========================================================================

    @Test
    fun trackMetadataMergerPreventsCrossRecordingContaminationWhilePreservingSameIdMerge() {
        val existing = MusicTrack(
            id = "yt_rec_primary001",
            title = "Starboy",
            artist = "The Weeknd",
            album = "",
            durationMs = 230_000L,
            coverUrl = "https://img.example/starboy.jpg",
            audioUrl = "https://stream.example/primary.opus",
            isLiked = false,
            isCached = false,
            source = "Extended Stream",
            isrc = "",
            bitrateKbps = 128,
            qualityBadge = "",
            isLossless = false
        )
        val differentIdIncoming = MusicTrack(
            id = "yt_rec_duplicate2",
            title = "Starboy",
            artist = "The Weeknd, Daft Punk",
            album = "Starboy",
            durationMs = 230_500L,
            coverUrl = "https://img.example/starboy_hd.jpg",
            audioUrl = "https://stream.example/incoming_flac.flac",
            isLiked = true,
            isCached = true,
            source = "Streaming Addon: Lossless",
            isrc = "USUG11600976",
            year = "2016",
            bitrateKbps = 1411,
            qualityBadge = "FLAC",
            isLossless = true,
            artistCredits = listOf(
                TrackArtistCredit("The Weeknd", "UC0WP5P-ufpRfjbNrmOWwLBQ", true),
                TrackArtistCredit("Daft Punk", "UC_kRDKYrUlrbtrSiyu5Tflg", true)
            )
        )

        val crossMerged = TrackMetadataMerger.merge(existing, differentIdIncoming)
        // Identity-specific and user/storage/stream fields MUST stay bound to existing.
        assertEquals(existing.id, crossMerged.id)
        assertEquals(existing.source, crossMerged.source)
        assertEquals(existing.audioUrl, crossMerged.audioUrl)
        assertEquals(existing.bitrateKbps, crossMerged.bitrateKbps)
        assertEquals(existing.qualityBadge, crossMerged.qualityBadge)
        assertFalse(crossMerged.isLossless)
        assertFalse("Cross-ID merge must not inherit isLiked", crossMerged.isLiked)
        assertFalse("Cross-ID merge must not inherit isCached", crossMerged.isCached)
        // Safe descriptive metadata IS still enriched.
        assertEquals("Starboy", crossMerged.album)
        assertEquals("USUG11600976", crossMerged.isrc)
        assertEquals("2016", crossMerged.year)
        assertEquals(2, crossMerged.artistCredits.size)

        // Same-ID merge preserves normal OR-merging of isLiked, isCached, and quality upgrades.
        val sameIdIncoming = differentIdIncoming.copy(id = existing.id)
        val sameMerged = TrackMetadataMerger.merge(existing, sameIdIncoming)
        assertEquals(existing.id, sameMerged.id)
        assertTrue(sameMerged.isLiked)
        assertTrue(sameMerged.isCached)
        assertTrue(sameMerged.isLossless)
        assertEquals(1411, sameMerged.bitrateKbps)
        assertEquals("FLAC", sameMerged.qualityBadge)
    }

    // =========================================================================
    // Fix 4: Granular per-server add-on retries
    // =========================================================================

    @Test
    fun granularAddonRetryOnlyRetriesFailedServersPreservesSuccessfulTracksAndResetsOnConfigChange() = runBlocking {
        val serverAUrl = "https://addon-alpha.example"
        val serverBUrl = "https://addon-beta.example"
        val serverA = PlaybackSource(
            id = PlaybackSource.addonId(serverAUrl),
            kind = PlaybackSourceKind.ADDON,
            name = "Alpha Server",
            enabled = true,
            baseUrl = serverAUrl
        )
        val serverB = PlaybackSource(
            id = PlaybackSource.addonId(serverBUrl),
            kind = PlaybackSourceKind.ADDON,
            name = "Beta Server",
            enabled = true,
            baseUrl = serverBUrl
        )
        val trackA = MusicTrack(
            id = StreamingAddons.catalogTrackId(serverAUrl, "alpha-1"),
            title = "Midnight Echoes",
            artist = "Aurora",
            album = "Alpha Album",
            durationMs = 200_000L,
            coverUrl = "https://img.example/a.jpg",
            audioUrl = "",
            source = "Streaming Addon: Alpha Server"
        )
        val trackB = MusicTrack(
            id = StreamingAddons.catalogTrackId(serverBUrl, "beta-1"),
            title = "Midnight Echoes (Acoustic)",
            artist = "Aurora",
            album = "Beta Album",
            durationMs = 215_000L,
            coverUrl = "https://img.example/b.jpg",
            audioUrl = "",
            source = "Streaming Addon: Beta Server"
        )
        val coreTrack = MusicTrack(
            id = "yt_core_aurora01",
            title = "Core Track",
            artist = "Aurora",
            album = "Core Album",
            durationMs = 195_000L,
            coverUrl = "https://img.example/core.jpg",
            audioUrl = ""
        )

        val serverACalls = AtomicInteger(0)
        val serverBCalls = AtomicInteger(0)
        val recordedTargetSets = CopyOnWriteArrayList<Set<String>?>()
        var failServerB = true

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val browser = CatalogBrowserState(
                repository = CatalogRepository(),
                scope = scope,
                observeAccountChanges = false,
                allowSupplementalDiscovery = true,
                catalogSearch = { _, _, _, _ ->
                    CatalogPage(tracks = listOf(coreTrack))
                },
                addonSelectiveSearchOutcome = { _, _, onlySourceIds ->
                    recordedTargetSets.add(onlySourceIds)
                    val targetSources = listOf(serverA, serverB).filter {
                        onlySourceIds == null || it.id in onlySourceIds
                    }
                    val outcomes = targetSources.map { src ->
                        if (src.id == serverA.id) {
                            serverACalls.incrementAndGet()
                            StreamingAddons.AddonServerOutcome(
                                sourceId = src.id,
                                status = StreamingAddons.AddonServerStatus.SUCCESS,
                                tracks = listOf(trackA)
                            )
                        } else {
                            serverBCalls.incrementAndGet()
                            if (failServerB) {
                                StreamingAddons.AddonServerOutcome(
                                    sourceId = src.id,
                                    status = StreamingAddons.AddonServerStatus.TIMED_OUT
                                )
                            } else {
                                StreamingAddons.AddonServerOutcome(
                                    sourceId = src.id,
                                    status = StreamingAddons.AddonServerStatus.SUCCESS,
                                    tracks = listOf(trackB)
                                )
                            }
                        }
                    }
                    val combinedTracks = outcomes.flatMap { it.tracks }
                    val failedCount = outcomes.count {
                        it.status == StreamingAddons.AddonServerStatus.FAILED ||
                            it.status == StreamingAddons.AddonServerStatus.TIMED_OUT
                    }
                    StreamingAddons.AddonSearchOutcome(
                        tracks = combinedTracks,
                        eligibleCount = outcomes.size,
                        succeededCount = outcomes.size - failedCount,
                        failedCount = failedCount,
                        timedOut = outcomes.any { it.status == StreamingAddons.AddonServerStatus.TIMED_OUT },
                        serverOutcomes = outcomes.associateBy { it.sourceId }
                    )
                }
            )
            browser.setSourcePolicy(PlaybackSourcePolicy(AudioQualityCeiling.MAX, online = true))
            browser.setStreamingAddon(PlaybackIntegrationSettings(sources = listOf(serverA, serverB)))

            browser.submitSearch("Aurora", SearchCategories.TRACKS)
            awaitCondition {
                val s = browser.search.value
                !s.loading && !s.addonLoading && s.addonStatus == OptionalProviderStatus.FAILED
            }

            // Initial search hit both servers; Server A succeeded and its track is preserved; Server B timed out.
            assertEquals(1, serverACalls.get())
            assertEquals(1, serverBCalls.get())
            assertNull(recordedTargetSets[0])
            assertTrue(browser.search.value.display.songs.any { it.id == trackA.id })
            assertFalse(browser.search.value.display.songs.any { it.id == trackB.id })

            // Now recover Server B and call retrySearch(): ONLY Server B is retried; Server A is NOT repeated.
            failServerB = false
            browser.retrySearch()
            awaitCondition {
                val s = browser.search.value
                !s.addonLoading && s.addonStatus == OptionalProviderStatus.SUCCESS
            }

            assertEquals("Already-successful Server A must not be retried", 1, serverACalls.get())
            assertEquals("Failed Server B must be retried once", 2, serverBCalls.get())
            assertEquals(setOf(serverB.id), recordedTargetSets[1])
            val finalIds = browser.search.value.display.songs.map { it.id }
            assertTrue(coreTrack.id in finalIds)
            assertTrue(trackA.id in finalIds)
            assertTrue(trackB.id in finalIds)

            // Config change resets per-server retry tracking cleanly (removing serverB triggers a fresh search).
            browser.setStreamingAddon(PlaybackIntegrationSettings(sources = listOf(serverA)))
            awaitCondition { !browser.search.value.addonLoading && serverACalls.get() == 2 }
            assertNull(recordedTargetSets.last())
            assertFalse(browser.search.value.display.songs.any { it.id == trackB.id })
        } finally {
            scope.cancel()
        }
    }

    // =========================================================================
    // Fix 5: Duplicate recordings in Top Results
    // =========================================================================

    @Test
    fun topResultsDeduplicatesRecordingEquivalentTracksPreservesDistinctVersionsAndExcludesFromSongsShelf() {
        val officialAudio = MusicTrack(
            id = "yt_top_official1",
            title = "Kesariya",
            artist = "Arijit Singh",
            album = "",
            durationMs = 268_000L,
            coverUrl = "https://img.example/kesariya_1.jpg",
            audioUrl = "",
            isrc = "INZ031410234",
            source = "Extended Stream"
        )
        val duplicateRecordingDifferentId = MusicTrack(
            id = "yt_top_duplicat2",
            title = "Kesariya (Official Audio)",
            artist = "Arijit Singh",
            album = "Brahmastra",
            durationMs = 269_000L,
            coverUrl = "https://img.example/kesariya_2.jpg",
            audioUrl = "",
            isrc = "INZ031410234",
            year = "2022",
            isLiked = true, // Must NOT contaminate officialAudio across different IDs.
            source = "Extended Stream"
        )
        val liveVersion = MusicTrack(
            id = "yt_top_live_0003",
            title = "Kesariya (Live)",
            artist = "Arijit Singh",
            album = "Live in Concert",
            durationMs = 290_000L,
            coverUrl = "https://img.example/kesariya_live.jpg",
            audioUrl = "",
            source = "Extended Stream"
        )
        val secondSong = MusicTrack(
            id = "yt_song_other004",
            title = "Deva Deva",
            artist = "Arijit Singh",
            album = "Brahmastra",
            durationMs = 279_000L,
            coverUrl = "https://img.example/deva.jpg",
            audioUrl = "",
            source = "Extended Stream"
        )
        val thirdDuplicateInSongsShelf = officialAudio.copy(
            id = "yt_song_dup_0005",
            title = "Kesariya (Audio)",
            album = "Brahmastra"
        )

        val page = CatalogPage(
            tracks = listOf(officialAudio, thirdDuplicateInSongsShelf, liveVersion, secondSong),
            nativeTopResults = listOf(
                NativeSearchResult(track = officialAudio),
                NativeSearchResult(track = duplicateRecordingDifferentId),
                NativeSearchResult(track = liveVersion),
                NativeSearchResult(track = secondSong)
            ),
            catalogueSongIds = setOf(officialAudio.id, duplicateRecordingDifferentId.id, liveVersion.id, secondSong.id)
        )

        val state = CatalogSearchState(query = "Kesariya", type = SearchCategories.ALL).withPage(page)

        // Top Results keeps 3-item cap, deduplicates equivalent recording, preserves native order & distinct Live version.
        assertEquals(3, state.display.top.size)
        val topTracks = state.display.top.mapNotNull { it.track }
        assertEquals(listOf(officialAudio.id, liveVersion.id, secondSong.id), topTracks.map { it.id })
        // Safe descriptive metadata merged into first-priority recording without cross-ID isLiked contamination.
        assertEquals("Brahmastra", topTracks[0].album)
        assertEquals("2022", topTracks[0].year)
        assertFalse(topTracks[0].isLiked)

        // All -> Songs shelf excludes recordings equivalent to Top Results (even with different IDs).
        assertFalse(
            "Songs shelf must not repeat recording already shown in Top Results",
            state.display.songs.any { it.id == thirdDuplicateInSongsShelf.id || it.id == officialAudio.id }
        )
        assertNotEquals(officialAudio.id, thirdDuplicateInSongsShelf.id)
        assertNotNull(state.display.top.firstOrNull { it.track?.id == liveVersion.id })
    }

    // =========================================================================
    // Final Reliability Fixes: Strict reconciliation, schema v3 upgrade,
    // band/multilingual protection, recording-aware verification, stale refresh,
    // and Most Listened Artists combined-name separation
    // =========================================================================

    @Test
    fun canonicalReconciliationRequiresExplicitChannelProofPreventsCyclesAndDropsLegacyRedirectsOnV3Upgrade() {
        val context = RuntimeEnvironment.getApplication()
        val artistA = "UC_COLLAB_ALPHA_3000001"
        val artistB = "UC_COLLAB_BETA_30000002"
        val sameNameA = "UC_HOMONYM_ONE_30000003"
        val sameNameB = "UC_HOMONYM_TWO_30000004"

        // 1. Collaborating or same-name artists sharing songs/albums WITHOUT shared channel ID MUST NOT merge.
        val sharedSong = MusicTrack(
            id = "yt_shared_collab_1",
            title = "Shared Single",
            artist = "Maya, Maya",
            album = "Joint EP",
            durationMs = 200_000L,
            coverUrl = "https://img.example/joint.jpg",
            audioUrl = ""
        )
        val sharedAlbum = CatalogAlbum(
            id = "MPREb_joint_ep_001",
            title = "Joint EP",
            artists = emptyList(),
            image = "https://img.example/joint.jpg",
            year = "2024",
            provider = CatalogProvider.YOUTUBE_MUSIC
        )
        val profileA = CatalogArtistProfile(
            artist = CatalogArtist(sameNameA, "Maya", verified = true),
            songs = listOf(sharedSong),
            releases = listOf(ArtistReleaseSection("Albums", listOf(sharedAlbum))),
            youtubeChannelId = sameNameA,
            isDedicatedArtistHeader = true
        )
        val profileB = CatalogArtistProfile(
            artist = CatalogArtist(sameNameB, "Maya - Topic", verified = true),
            songs = listOf(sharedSong),
            releases = listOf(ArtistReleaseSection("Albums", listOf(sharedAlbum))),
            youtubeChannelId = sameNameB, // Different explicit channel ID — no proof they are the same entity!
            isDedicatedArtistHeader = false
        )
        val reconciled = CanonicalArtistIdentity.reconcileDuplicateArtistProfiles(listOf(profileA, profileB))
        assertEquals(sameNameA, CanonicalArtistIdentity.canonicalBrowseId(sameNameA))
        assertEquals(sameNameB, CanonicalArtistIdentity.canonicalBrowseId(sameNameB))
        assertTrue("Distinct profiles without shared channel proof must produce no merge redirects", reconciled.isEmpty())

        // 2. Circular redirects are blocked and contradictory persisted redirects are revoked on revalidation.
        CanonicalArtistIdentity.register(artistA, "Artist Alpha")
        CanonicalArtistIdentity.register(artistB, "Artist Alpha")
        CanonicalArtistIdentity.registerAliasBrowseId(artistB, artistA)
        assertEquals(artistA, CanonicalArtistIdentity.canonicalBrowseId(artistB))
        // Reverse redirect would create a cycle A -> B -> A and must be ignored.
        CanonicalArtistIdentity.registerAliasBrowseId(artistA, artistB)
        assertEquals(artistA, CanonicalArtistIdentity.canonicalBrowseId(artistA))
        assertEquals(artistA, CanonicalArtistIdentity.canonicalBrowseId(artistB))
        // Revalidation with distinct explicit channel IDs revokes the stale redirect.
        CanonicalArtistIdentity.revalidateDistinctProfiles(
            listOf(
                CatalogArtistProfile(CatalogArtist(artistA, "Artist Alpha", verified = true), youtubeChannelId = artistA),
                CatalogArtistProfile(CatalogArtist(artistB, "Artist Alpha", verified = true), youtubeChannelId = artistB)
            )
        )
        assertEquals(artistA, CanonicalArtistIdentity.canonicalBrowseId(artistA))
        assertEquals(artistB, CanonicalArtistIdentity.canonicalBrowseId(artistB))

        // 3. Schema v2 -> v3 upgrade drops unverified legacy redirects while keeping verified artist records.
        val legacyKeepId = "UC_LEGACY_KEEP_30000005"
        val legacyAliasId = "UC_LEGACY_ALIAS_3000006"
        val prefs = context.getSharedPreferences("canonical_artist_identity_v1", android.content.Context.MODE_PRIVATE)
        val recordsArray = JSONArray()
            .put(JSONObject().put("id", legacyKeepId).put("name", "Legacy Verified Artist").put("aliases", JSONArray()).put("image", ""))
            .put(JSONObject().put("id", legacyAliasId).put("name", "Other Artist").put("aliases", JSONArray()).put("image", ""))
        val redirectsObj = JSONObject().put(legacyAliasId, legacyKeepId)
        prefs.edit()
            .putInt("schema_version", 2)
            .putString("verified_records", recordsArray.toString())
            .putString("browse_id_redirects", redirectsObj.toString())
            .commit()

        CanonicalArtistIdentity.clearForTests()
        CanonicalArtistIdentity.hydrate(context)
        assertEquals("Legacy Verified Artist", CanonicalArtistIdentity.byBrowseId(legacyKeepId)?.canonicalName)
        assertEquals("Other Artist", CanonicalArtistIdentity.byBrowseId(legacyAliasId)?.canonicalName)
        assertEquals(
            "Legacy v2 unverified redirect must be dropped on v3 upgrade",
            legacyAliasId,
            CanonicalArtistIdentity.canonicalBrowseId(legacyAliasId)
        )
        assertEquals(3, prefs.getInt("schema_version", 0))
    }

    @Test
    fun verifiedBandNamesMultilingualCreditsAndAmbiguousProviderVerifiedNamesStayProtected() {
        val csnId = "UC_CROSBY_STILL_4000001"
        val lilNasId = "UC_LIL_NAS_X_ID_4000002"
        val gimmeId = "UC_ME_FIRST_GIM_4000003"
        val hindiBandId = "UC_HINDI_BAND_I_4000004"
        val royalStatusId = "UC_ROYAL_STATUS_4000005"

        // Verified structured provider credits with punctuation, conjunctions, x, multilingual scripts, or trailing "Status"
        // are NEVER split or rejected when provider-verified.
        assertFalse(CanonicalArtistIdentity.isDemonstrablyMalformedVerifiedCredit("Crosby, Stills & Nash", csnId))
        assertFalse(CanonicalArtistIdentity.isDemonstrablyMalformedVerifiedCredit("Lil Nas X", lilNasId))
        assertFalse(CanonicalArtistIdentity.isDemonstrablyMalformedVerifiedCredit("Me First and the Gimme Gimmes", gimmeId))
        assertFalse(CanonicalArtistIdentity.isDemonstrablyMalformedVerifiedCredit("अरिजीत & बैंड", hindiBandId))
        assertFalse(CanonicalArtistIdentity.isSuspectedImpersonatorOrFanName("Royal Status", providerVerified = true))
        assertFalse(CanonicalArtistIdentity.isSuspectedImpersonatorOrFanName("The Reactions", providerVerified = true))

        // Unverified ambiguous trailing fan words and explicit impersonators ARE still rejected.
        assertTrue(CanonicalArtistIdentity.isSuspectedImpersonatorOrFanName("Royal Status", providerVerified = false))
        assertTrue(CanonicalArtistIdentity.isSuspectedImpersonatorOrFanName("Some Artist Fan Page", providerVerified = true))

        // Register verified band names and verify parser keeps MUSIC_PAGE_TYPE_ARTIST runs intact.
        CanonicalArtistIdentity.register(csnId, "Crosby, Stills & Nash")
        CanonicalArtistIdentity.register(hindiBandId, "अरिजीत & बैंड")
        CanonicalArtistIdentity.register(royalStatusId, "Royal Status")
        assertEquals(listOf("Crosby, Stills & Nash"), CanonicalArtistIdentity.splitMalformedCombinedArtistNames("Crosby, Stills & Nash"))
        assertEquals(listOf("अरिजीत & बैंड"), CanonicalArtistIdentity.splitMalformedCombinedArtistNames("अरिजीत & बैंड"))

        val searchJson = JSONObject().put(
            "contents", JSONObject().put(
                "tabbedSearchResultsRenderer", JSONObject().put(
                    "tabs", JSONArray().put(
                        JSONObject().put(
                            "tabRenderer", JSONObject().put(
                                "content", JSONObject().put(
                                    "sectionListRenderer", JSONObject().put(
                                        "contents", JSONArray().put(
                                            JSONObject().put(
                                                "musicShelfRenderer", JSONObject()
                                                    .put("title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "Artists"))))
                                                    .put(
                                                        "contents", JSONArray()
                                                            .put(artistShelfItem("Royal Status", royalStatusId))
                                                            .put(artistShelfItem("Crosby, Stills & Nash", csnId))
                                                            .put(artistShelfItem("अरिजीत & बैंड", hindiBandId))
                                                    )
                                            )
                                        )
                                    )
                                )
                            )
                        )
                    )
                )
            )
        )
        val parsed = YouTubeExploreParser.parseUnfilteredSearch(searchJson, "US", "en", requestedCategory = "Artists")
        val ids = parsed.artists.map { it.id }.toSet()
        assertTrue(royalStatusId in ids)
        assertTrue(csnId in ids)
        assertTrue(hindiBandId in ids)
    }

    @Test
    fun individualArtistVerificationRequiresRecordingCorroborationAndNeverAutoVerifiesByNameAlone() = runBlocking {
        CanonicalArtistIdentity.clearForTests()
        YouTubeMusicApiService.clearRecordingArtistLookupCache()

        val diljitId = "UC_DILJIT_REC_500000001"
        val hardKaurId = "UC_HARDKAUR_REC_5000002"
        val unrelatedArtistId = "UC_UNRELATED_AR_5000003"
        CanonicalArtistIdentity.register(diljitId, "Diljit Dosanjh")
        // Pre-register Hard Kaur in global registry to prove global name-only lookup does NOT auto-verify unrelated tracks!
        CanonicalArtistIdentity.register(hardKaurId, "Hard Kaur")
        CanonicalArtistIdentity.register(unrelatedArtistId, "Unique Solo Name")

        val trackWithoutEvidence = MusicTrack(
            id = "yt_unverified_rec_01",
            title = "Mystery Track",
            artist = "Diljit Dosanjh, Unique Solo Name",
            album = "Unknown Album",
            durationMs = 200_000L,
            coverUrl = "",
            audioUrl = "",
            artistCredits = listOf(
                TrackArtistCredit("Diljit Dosanjh", diljitId, verified = true),
                TrackArtistCredit("Unique Solo Name", "", verified = false)
            )
        )
        val uniqueSearchResponse = JSONObject().put(
            "contents", JSONObject().put(
                "tabbedSearchResultsRenderer", JSONObject().put(
                    "tabs", JSONArray().put(
                        JSONObject().put(
                            "tabRenderer", JSONObject().put(
                                "content", JSONObject().put(
                                    "sectionListRenderer", JSONObject().put(
                                        "contents", JSONArray().put(
                                            JSONObject().put(
                                                "musicShelfRenderer", JSONObject()
                                                    .put("title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "Artists"))))
                                                    .put("contents", JSONArray().put(artistShelfItem("Unique Solo Name", unrelatedArtistId)))
                                            )
                                        )
                                    )
                                )
                            )
                        )
                    )
                )
            )
        ).toString()

        // Unique search result whose profile does NOT corroborate this recording MUST return null (plain text).
        val uncorroborated = YouTubeMusicApiService.resolveIndividualArtistCredit(
            name = "Unique Solo Name",
            track = trackWithoutEvidence,
            recordingMetadataFetcher = { null },
            searchFetcher = { uniqueSearchResponse },
            browseFetcher = {
                artistBrowseJson(
                    title = "Unique Solo Name",
                    channelId = unrelatedArtistId,
                    subscribers = "100K subscribers",
                    songId = "completely_other_song",
                    songTitle = "Unrelated Song",
                    albumId = "MPREb_unrelated_album",
                    albumTitle = "Different LP",
                    dedicatedHeader = true
                )
            }
        )
        assertNull("Unique exact-name search hit without recording corroboration must remain unverified", uncorroborated)

        // Now verify Hard Kaur when her artist profile discography DOES corroborate this exact recording!
        val corroboratedTrack = MusicTrack(
            id = "yt_juliet_jatt_01",
            title = "Tu Juliet Jatt Di",
            artist = "Diljit Dosanjh & Hard Kaur",
            album = "Jatt & Juliet 3",
            durationMs = 212_000L,
            coverUrl = "",
            audioUrl = "",
            artistCredits = listOf(
                TrackArtistCredit("Diljit Dosanjh", diljitId, verified = true),
                TrackArtistCredit("Hard Kaur", "", verified = false)
            )
        )
        val hardKaurSearchResponse = JSONObject().put(
            "contents", JSONObject().put(
                "tabbedSearchResultsRenderer", JSONObject().put(
                    "tabs", JSONArray().put(
                        JSONObject().put(
                            "tabRenderer", JSONObject().put(
                                "content", JSONObject().put(
                                    "sectionListRenderer", JSONObject().put(
                                        "contents", JSONArray().put(
                                            JSONObject().put(
                                                "musicShelfRenderer", JSONObject()
                                                    .put("title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "Artists"))))
                                                    .put("contents", JSONArray().put(artistShelfItem("Hard Kaur", hardKaurId)))
                                            )
                                        )
                                    )
                                )
                            )
                        )
                    )
                )
            )
        ).toString()

        val corroborated = YouTubeMusicApiService.resolveIndividualArtistCredit(
            name = "Hard Kaur",
            track = corroboratedTrack,
            recordingMetadataFetcher = { null },
            searchFetcher = { hardKaurSearchResponse },
            browseFetcher = {
                artistBrowseJson(
                    title = "Hard Kaur",
                    channelId = hardKaurId,
                    subscribers = "1.2M subscribers",
                    songId = "juliet_jatt_01",
                    songTitle = "Tu Juliet Jatt Di",
                    albumId = "MPREb_jatt_juliet_3",
                    albumTitle = "Jatt & Juliet 3",
                    dedicatedHeader = true
                )
            }
        )
        assertNotNull(corroborated)
        assertEquals(hardKaurId, corroborated?.id)
        assertEquals("Hard Kaur", corroborated?.name)
        assertTrue(corroborated?.verified == true)

        // Recording-scoped cache isolation: another unrelated track mentioning "Hard Kaur" is NOT auto-verified!
        val otherTrack = MusicTrack(
            id = "yt_other_track_99",
            title = "Different Recording",
            artist = "Hard Kaur",
            album = "Other Album",
            durationMs = 190_000L,
            coverUrl = "",
            audioUrl = ""
        )
        val notContaminated = YouTubeMusicApiService.resolveIndividualArtistCredit(
            name = "Hard Kaur",
            track = otherTrack,
            recordingMetadataFetcher = { null },
            searchFetcher = { hardKaurSearchResponse },
            browseFetcher = {
                artistBrowseJson(
                    title = "Hard Kaur",
                    channelId = hardKaurId,
                    subscribers = "1.2M subscribers",
                    songId = "juliet_jatt_01",
                    songTitle = "Tu Juliet Jatt Di",
                    albumId = "MPREb_jatt_juliet_3",
                    albumTitle = "Jatt & Juliet 3",
                    dedicatedHeader = true
                )
            }
        )
        assertNull("Verification on one track must not auto-verify an uncorroborated different track", notContaminated)
    }

    @Test
    fun staleArtistCreditsRefreshWhenCollaboratorUpgradesWithSameArtistCount() = runBlocking {
        CanonicalArtistIdentity.clearForTests()
        val context = RuntimeEnvironment.getApplication()
        val diljitId = "UC_DILJIT_REF_600000001"
        val hardKaurId = "UC_HARDKAUR_REF_6000002"
        CanonicalArtistIdentity.register(diljitId, "Diljit Dosanjh")

        val track = MusicTrack(
            id = "yt_refresh_same_count_1",
            title = "Tu Juliet Jatt Di",
            artist = "Diljit Dosanjh, Hard Kaur",
            album = "Jatt & Juliet 3",
            durationMs = 212_000L,
            coverUrl = "https://img.example/jj3.jpg",
            audioUrl = "",
            artistCredits = listOf(
                TrackArtistCredit("Diljit Dosanjh", diljitId, verified = true),
                TrackArtistCredit("Hard Kaur", "", verified = false)
            )
        )

        // First enrichment leaves Hard Kaur unverified (count = 2).
        val firstResolved = TrackMetadataResolver.resolve(
            context = context,
            track = track,
            individualArtistResolver = { null }
        )
        assertTrue(firstResolved.isEnriched)
        assertEquals(2, firstResolved.artists.size)
        assertTrue(CanonicalArtistIdentity.isVerifiedBrowseId(firstResolved.artists[0]))
        assertFalse(CanonicalArtistIdentity.isVerifiedBrowseId(firstResolved.artists[1]))

        // Later recording evidence arrives verifying Hard Kaur (count is STILL 2!).
        val revBefore = CanonicalArtistIdentity.updates.value
        CanonicalArtistIdentity.registerTrackCredits(
            track.id,
            listOf(
                TrackArtistCredit("Diljit Dosanjh", diljitId, verified = true),
                TrackArtistCredit("Hard Kaur", hardKaurId, verified = true)
            )
        )
        assertTrue("CanonicalArtistIdentity.updates must increment on track credit update", CanonicalArtistIdentity.updates.value > revBefore)

        val refreshedInitial = TrackMetadataResolver.initial(track)
        assertEquals(2, refreshedInitial.artists.size)
        assertTrue(
            "hasMeaningfulArtistChange must detect collaborator verification even when artist count is unchanged",
            TrackMetadataResolver.hasMeaningfulArtistChange(firstResolved.artists, refreshedInitial.artists)
        )
        assertEquals(diljitId, refreshedInitial.artists[0].id)
        assertEquals(hardKaurId, refreshedInitial.artists[1].id)
        assertTrue(CanonicalArtistIdentity.isVerifiedBrowseId(refreshedInitial.artists[1]))
    }

    @Test
    fun mostListenedArtistsAndListeningSummarySplitCombinedCollaborationsWhileProtectingBands() {
        CanonicalArtistIdentity.clearForTests()
        val diljitId = "UC_DILJIT_MLA_700000001"
        val bandId = "UC_SIMON_GARF_700000002"
        CanonicalArtistIdentity.register(diljitId, "Diljit Dosanjh")
        CanonicalArtistIdentity.register(bandId, "Simon & Garfunkel")

        // Historical persisted ListeningTotal row with combined "Diljit Dosanjh & Hard Kaur"
        // alongside an existing Diljit row and a verified single-entity band row ("Simon & Garfunkel").
        val rows = listOf(
            ListeningTotal(
                origin = "",
                bucket = "2026-12",
                kind = "artist",
                identity = "name:diljit dosanjh & hard kaur",
                trackId = "yt_tu_juliet_01",
                title = "Tu Juliet Jatt Di",
                artist = "Diljit Dosanjh & Hard Kaur",
                artistId = diljitId,
                coverUrl = "https://img.example/jj3.jpg",
                durationMs = 212_000L,
                isrc = "",
                listenedMs = 180_000L,
                plays = 2L
            ),
            ListeningTotal(
                origin = "",
                bucket = "2026-12",
                kind = "artist",
                identity = "id:$diljitId",
                trackId = "yt_lehnga_01",
                title = "Lehnga",
                artist = "Diljit Dosanjh",
                artistId = diljitId,
                coverUrl = "https://img.example/lehnga.jpg",
                durationMs = 200_000L,
                isrc = "",
                listenedMs = 120_000L,
                plays = 1L
            ),
            ListeningTotal(
                origin = "",
                bucket = "2026-12",
                kind = "artist",
                identity = "id:$bandId",
                trackId = "yt_sound_of_silence_01",
                title = "The Sound of Silence",
                artist = "Simon & Garfunkel",
                artistId = bandId,
                coverUrl = "https://img.example/sg.jpg",
                durationMs = 185_000L,
                isrc = "",
                listenedMs = 150_000L,
                plays = 1L
            )
        )

        val summary = ListeningSummary.from(emptyList(), rows, artistLimit = 15)
        val names = summary.artists.map { it.artist }

        // Combined "Diljit Dosanjh & Hard Kaur" card must NEVER appear as a single card.
        assertFalse(names.any { it.contains("Diljit Dosanjh & Hard Kaur", ignoreCase = true) })
        // Diljit Dosanjh merges his plays cleanly (3 plays, 300_000ms) with his verified browseId.
        val diljitRow = summary.artists.firstOrNull { it.artist == "Diljit Dosanjh" }
        assertNotNull(diljitRow)
        assertEquals(diljitId, diljitRow?.artistId)
        assertEquals(3L, diljitRow?.plays)
        assertEquals(300_000L, diljitRow?.listenedMs)
        // Hard Kaur becomes her own separate card WITHOUT inheriting Diljit's browseId!
        val hardKaurRow = summary.artists.firstOrNull { it.artist == "Hard Kaur" }
        assertNotNull(hardKaurRow)
        assertEquals("", hardKaurRow?.artistId)
        assertEquals(2L, hardKaurRow?.plays)
        // Legitimate verified single-entity band "Simon & Garfunkel" stays intact as ONE card!
        val bandRow = summary.artists.firstOrNull { it.artist == "Simon & Garfunkel" }
        assertNotNull(bandRow)
        assertEquals(bandId, bandRow?.artistId)

        // HomeRecommendationPolicy.mainArtists also splits combined "Diljit Dosanjh & Hard Kaur" even in primaryArtists.
        val track = MusicTrack(
            id = "yt_tu_juliet_01",
            title = "Tu Juliet Jatt Di",
            artist = "Diljit Dosanjh & Hard Kaur",
            album = "Jatt & Juliet 3",
            durationMs = 212_000L,
            coverUrl = "",
            audioUrl = "",
            primaryArtists = listOf("Diljit Dosanjh & Hard Kaur")
        )
        assertEquals(listOf("Diljit Dosanjh", "Hard Kaur"), HomeRecommendationPolicy.mainArtists(track))
    }

    private fun artistBrowseJson(
        title: String,
        channelId: String,
        subscribers: String,
        songId: String,
        songTitle: String,
        albumId: String,
        albumTitle: String,
        dedicatedHeader: Boolean
    ): String {
        val headerObj = JSONObject().put(
            "title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", title)))
        ).put(
            "subscriptionButton", JSONObject().put(
                "subscribeButtonRenderer", JSONObject()
                    .put("channelId", channelId)
                    .put("subscriberCountText", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", subscribers))))
            )
        )
        val headerWrapper = if (dedicatedHeader) {
            JSONObject().put("musicImmersiveHeaderRenderer", headerObj)
        } else {
            JSONObject().put("musicVisualHeaderRenderer", headerObj)
        }
        val songItem = JSONObject().put(
            "musicResponsiveListItemRenderer", JSONObject()
                .put("playlistItemData", JSONObject().put("videoId", songId))
                .put(
                    "flexColumns", JSONArray()
                        .put(
                            JSONObject().put(
                                "musicResponsiveListItemFlexColumnRenderer", JSONObject().put(
                                    "text", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", songTitle)))
                                )
                            )
                        )
                        .put(
                            JSONObject().put(
                                "musicResponsiveListItemFlexColumnRenderer", JSONObject().put(
                                    "text", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", title)))
                                )
                            )
                        )
                )
        )
        val albumItem = JSONObject().put(
            "musicTwoRowItemRenderer", JSONObject()
                .put("title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", albumTitle))))
                .put(
                    "navigationEndpoint", JSONObject().put(
                        "browseEndpoint", JSONObject()
                            .put("browseId", albumId)
                            .put(
                                "browseEndpointContextSupportedConfigs", JSONObject().put(
                                    "browseEndpointContextMusicConfig", JSONObject()
                                        .put("pageType", "MUSIC_PAGE_TYPE_ALBUM")
                                )
                            )
                    )
                )
        )
        val sections = JSONArray()
            .put(
                JSONObject().put(
                    "musicShelfRenderer", JSONObject()
                        .put("title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "Songs"))))
                        .put("contents", JSONArray().put(songItem))
                )
            )
            .put(
                JSONObject().put(
                    "musicCarouselShelfRenderer", JSONObject()
                        .put(
                            "header", JSONObject().put(
                                "musicCarouselShelfBasicHeaderRenderer", JSONObject().put(
                                    "title", JSONObject().put("runs", JSONArray().put(JSONObject().put("text", "Albums")))
                                )
                            )
                        )
                        .put("contents", JSONArray().put(albumItem))
                )
            )
        return JSONObject()
            .put("header", headerWrapper)
            .put(
                "contents", JSONObject().put(
                    "singleColumnBrowseResultsRenderer", JSONObject().put(
                        "tabs", JSONArray().put(
                            JSONObject().put(
                                "tabRenderer", JSONObject().put(
                                    "content", JSONObject().put(
                                        "sectionListRenderer", JSONObject().put("contents", sections)
                                    )
                                )
                            )
                        )
                    )
                )
            )
            .toString()
    }

    private fun artistShelfItem(name: String, browseId: String): JSONObject =
        JSONObject().put(
            "musicResponsiveListItemRenderer", JSONObject()
                .put(
                    "navigationEndpoint", JSONObject().put(
                        "browseEndpoint", JSONObject()
                            .put("browseId", browseId)
                            .put(
                                "browseEndpointContextSupportedConfigs", JSONObject().put(
                                    "browseEndpointContextMusicConfig", JSONObject()
                                        .put("pageType", "MUSIC_PAGE_TYPE_ARTIST")
                                )
                            )
                    )
                )
                .put(
                    "flexColumns", JSONArray()
                        .put(
                            JSONObject().put(
                                "musicResponsiveListItemFlexColumnRenderer", JSONObject().put(
                                    "text", JSONObject().put(
                                        "runs", JSONArray().put(JSONObject().put("text", name))
                                    )
                                )
                            )
                        )
                        .put(
                            JSONObject().put(
                                "musicResponsiveListItemFlexColumnRenderer", JSONObject().put(
                                    "text", JSONObject().put(
                                        "runs", JSONArray().put(JSONObject().put("text", "Artist"))
                                    )
                                )
                            )
                        )
                )
        )
}
