package com.example.assistant

import android.app.Application
import com.example.connections.AssistantConnection
import com.example.connections.ConnectionState
import com.example.connections.RecommendationProvider
import com.example.data.local.ListeningEventEntity
import com.example.data.local.UserProfile
import com.example.data.model.MusicTrack
import com.example.data.model.ServerHomeItem
import com.example.data.model.ServerHomeShelf
import com.example.recommendation.recommendationIdentity
import com.example.recommendation.MoodRadio
import com.example.recommendation.HomeRecommendationPolicy
import com.example.recommendation.PersonalHomePicks
import com.example.ui.viewmodel.HomeShelfPresentation
import com.example.ui.viewmodel.applyAiShelfOrder
import com.example.ui.viewmodel.insertAiShelves
import com.example.ui.viewmodel.presentAiHome
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AiRecommendationPolicyTest {
    @get:Rule val directory = TemporaryFolder()
    @Test fun exhaustedRadioRefillsAfterShortCooldownWithoutReplacingUsableCache() {
        val cached = AiRadioResult(100L, emptyList())
        assertFalse(cached.shouldRefresh(100L + AI_RADIO_RETRY_MS - 1, eligibleCount = 0, requested = 3))
        assertTrue(cached.shouldRefresh(100L + AI_RADIO_RETRY_MS, eligibleCount = 0, requested = 3))
        assertFalse(cached.shouldRefresh(100L + AI_RADIO_RETRY_MS, eligibleCount = 3, requested = 3))
        assertTrue(cached.shouldRefresh(100L + AI_RADIO_TTL_MS, eligibleCount = 3, requested = 3))
    }

    @Test fun aFailedMoodRefillKeepsVerifiedTracksAvailableToRestartTheStation() {
        val track = song("yt_abcdefghijk", "Quiet Night", "Example Artist")
        val seeded = rememberMoodCandidates(null, listOf(track), 100L, emptyRefill = false)
        val failed = rememberMoodCandidates(seeded, emptyList(), 200L, emptyRefill = true)
        assertEquals(100L, failed.at)
        assertEquals(200L, failed.failedRefillAt)
        assertEquals(emptyList<MusicTrack>(), newMoodRadioRecordings(failed.tracks, listOf(track), emptySet()))
        assertEquals(listOf(track), newMoodRadioRecordings(failed.tracks, emptyList(), emptySet()))
    }

    @Test fun radioCatalogueDeadlineKeepsMatchesThatResolveBeforeSlowCandidates() = runTest {
        val first = song("yt_abcdefghijk", "Quiet Night", "Example Artist")
        val slow = song("yt_bcdefghijkl", "Long Way", "Different Artist")
        val queries = listOf(CatalogueQuery(first.title, first.artist), CatalogueQuery(slow.title, slow.artist))
        val budget = aiCatalogueBudget(1_400)
        val tracks = AssistantCatalogue.recommendations(queries, "US", "en", searchBudgetMs = budget) { query, _, _ ->
            if (query.startsWith(first.title)) {
                delay(200)
                listOf(first)
            } else {
                delay(4_500)
                listOf(slow)
            }
        }
        assertEquals(listOf(first), tracks)
        assertEquals(0L, aiCatalogueBudget(350))
    }

    @Test fun aMoodStarterUsesTheFirstEligibleCatalogueHitAndCancelsTheSlowSearch() = runTest {
        val slow = song("yt_abcdefghijk", "Slow", "Artist One")
        val skipped = song("yt_bcdefghijkl", "Skipped", "Artist Two")
        val fast = song("yt_cdefghijklm", "Fast", "Artist Three")
        var slowCancelled = false
        val start = AssistantCatalogue.firstRecommendation(listOf(slow, skipped, fast).map { CatalogueQuery(it.title, it.artist) },
            "US", "en", eligible = { it.id != skipped.id }) { query, _, _ ->
            when {
                query.startsWith("Slow") -> try { awaitCancellation() } finally { slowCancelled = true }
                query.startsWith("Skipped") -> listOf(skipped)
                else -> { delay(100); listOf(fast) }
            }
        }
        assertEquals(fast, start)
        assertTrue(slowCancelled)
    }

    @Test fun moodArtworkUsesAlbumCoverUrlsAndRejectsVideoThumbnailFallbacks() {
        val cover = "https://lh3.googleusercontent.com/song-cover=w240-h240"
        val track = song("yt_abcdefghijk", "Quiet Night", "Example Artist").copy(coverUrl = cover)
        val videoImage = track.copy(coverUrl = "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg")
        assertEquals(listOf(cover), moodAlbumCoverUrls(listOf(videoImage, track, track)))
    }

    @Test fun sparseMoodWarmupKeepsThreeDistinctVerifiedAlbumCoversEvenWithDuplicates() {
        val tracks = (0..4).map { index ->
            numberedSong(index).copy(coverUrl = "https://lh3.googleusercontent.com/cover-$index=w240-h240")
        }
        val sameAlbum = tracks[1].copy(coverUrl = tracks[0].coverUrl)
        val videoCover = tracks[2].copy(coverUrl = "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg")
        val candidates = listOf(tracks[0], sameAlbum, videoCover, tracks[3], tracks[4])
        assertEquals(listOf(tracks[0], tracks[3], tracks[4]), moodArtworkStarters(candidates))
        assertEquals(3, moodAlbumCoverUrls(moodArtworkStarters(candidates)).size)
    }

    @Test fun moodCoversDoNotCountWideImagesOrAnotherSizeOfTheSameCover() {
        val base = "https://lh3.googleusercontent.com/"
        val covers = listOf("cover=w120-h120", "cover=w240-h240", "video=w320-h180", "second=s120", "third=s120")
        val tracks = covers.mapIndexed { index, image -> numberedSong(index).copy(coverUrl = base + image) }
        assertEquals(listOf(tracks[0], tracks[3], tracks[4]), moodArtworkStarters(tracks))
        assertEquals(listOf(covers[0], covers[3], covers[4]).map { base + it }, moodAlbumCoverUrls(tracks))
    }

    @Test fun moodCoverWarmupPublishesThreeVerifiedCoversWhileASlowerMoodIsStillLoading() = runTest {
        val tracks = (0..8).map { index ->
            numberedSong(index).copy(coverUrl = "https://lh3.googleusercontent.com/cover-${index}=w240-h240")
        }
        val groups = tracks.chunked(3).map { group -> group.map { CatalogueQuery(it.title, it.artist) } }
        val byQuery = tracks.associateBy { "${it.title} ${it.artist}" }
        val progress = mutableListOf<Pair<Int, Int>>()
        val result = AssistantCatalogue.moodRecommendations(groups, List(groups.size) { emptyList() }, "US", "en",
            searchBudgetMs = 3_000L, onReady = { mood, picks -> progress += mood to moodAlbumCoverUrls(picks).size }
        ) { query, _, _ ->
            val track = byQuery.getValue(query)
            delay(if (track in tracks.subList(3, 6)) 2_500L else 30L)
            listOf(track)
        }
        assertTrue(progress.indexOf(0 to 3) in 0 until progress.indexOfFirst { it.first == 1 })
        assertEquals(3, moodAlbumCoverUrls(result[0]).size)
        assertEquals(3, moodAlbumCoverUrls(result[2]).size)
    }

    @Test fun moodStartersRestoreAcrossProcessAndExpireWithinTheirProfileScope() = runTest {
        val track = song("yt_abcdefghijk", "Quiet Night", "Example Artist").copy(audioUrl = "https://example.test/signed")
        val root = directory.newFolder("starters")
        var now = 100L
        val another = song("yt_bcdefghijkl", "Moonlight", "Example Artist").copy(coverUrl = "https://example.test/moonlight.jpg")
        val current = AiMoodStarterCache(root) { now }
        current.remember("first-key|US|en", MoodRadio.SLEEP, listOf(track, another, track)) { true }
        assertEquals(listOf(track, another), current.read("first-key|US|en")[MoodRadio.SLEEP])
        assertTrue(AiMoodStarterCache(root) { now }.read("first-key|US|en").isEmpty())
        current.persist("first-key|US|en") { true }
        val restarted = AiMoodStarterCache(root) { now }
        assertEquals(listOf(track.copy(audioUrl = ""), another), restarted.read("first-key|US|en")[MoodRadio.SLEEP])
        assertTrue(restarted.read("second-key|US|en").isEmpty())
        now += AI_HOME_TTL_MS
        assertTrue(restarted.read("first-key|US|en").isEmpty())
    }

    @Test fun aiHomeAllocatesSeparateRecordingsToEachManagedShelfAndPreservesTheChart() {
        val tracks = (0 until 64).map(::numberedSong)
        val alias = tracks.first().copy(id = "yt_z0000000000")
        fun shelf(id: String, title: String, songs: List<MusicTrack>) = ServerHomeShelf(id, title, tracks = songs,
            items = songs.map { ServerHomeItem.Song(it) })
        val chart = HomeShelfPresentation("chart", shelf("chart", "Trending", listOf(tracks.last())))
        val quick = HomeShelfPresentation("quick", shelf("quick", "Quick picks", tracks.subList(30, 50)))
        val native = HomeShelfPresentation("native", shelf("native", "Based on this song", listOf(alias, tracks[61])))
        val picks = PersonalHomePicks(tracks.take(6), tracks.subList(48, 61),
            listOf(AiShelf("Quiet songs", tracks.subList(0, 14)),
                AiShelf("Night drive", listOf(alias) + tracks.subList(14, 30))),
            aiBackfill = tracks.subList(32, 62))
        val presentation = presentAiHome(listOf(quick, native, chart), shelf("profile", "Music for You", tracks.take(6)), picks)
        val projectedQuick = presentation.cards.first { it.key == "quick" }.shelf!!
        val themed = presentation.cards.filter { it.key.startsWith("wavtape_ai_shelf_") }
        assertEquals(2, themed.size)
        assertEquals(20, projectedQuick.tracks.size)
        assertTrue(themed.all { it.shelf?.tracks?.size == 12 })
        assertNotNull(presentation.profile)
        assertEquals(listOf(tracks[61]), presentation.cards.first { it.key == "native" }.shelf!!.tracks)
        assertSame(chart, presentation.cards.first { it.key == "chart" })
        val recordings = HomeRecommendationPolicy.Recordings()
        val projected = presentation.cards.flatMap { it.shelf?.tracks.orEmpty() } + presentation.profile!!.tracks
        assertEquals(projected.size, projected.map { it.id }.distinct().size)
        assertTrue(projected.all(recordings::add))
        assertEquals(projectedQuick.tracks, projectedQuick.items.filterIsInstance<ServerHomeItem.Song>().map { it.track })
    }

    @Test fun fullQuickPicksCanReuseFactualTracksAndIncompleteThemesStayHidden() {
        val available = (0 until 20).map(::numberedSong)
        val theme = AiShelf("Quiet songs", available.take(4))
        val chart = HomeShelfPresentation("chart", ServerHomeShelf("chart", "Trending",
            tracks = available, items = available.map { ServerHomeItem.Song(it) }))
        val projection = presentAiHome(listOf(chart), null, PersonalHomePicks(
            quickPicks = available.take(2), forYou = emptyList(), aiShelves = listOf(theme), aiBackfill = available))
        assertEquals(20, projection.cards.first().shelf?.tracks?.size)
        assertEquals(listOf("personal_quick_picks", "chart"), projection.cards.map { it.key })
        assertSame(chart, projection.cards.last())
    }

    @Test fun homePlansAllowEnoughVerifiedMatchesForTwelveCards() = runTest {
        val tracks = (0 until 16).map(::numberedSong)
        val queries = JSONArray(tracks.map { CatalogueQuery(it.title, it.artist).json() })
        val response = JSONArray().put(JSONObject().put("title", "Piano evenings").put("tracks", queries))
        val plan = decodeAiShelfPlans(response).single()
        assertEquals(tracks.size, plan.queries.size)
        val byQuery = tracks.associateBy { "${it.title} ${it.artist}" }
        val verified = AssistantCatalogue.homeRecommendations(listOf(plan.queries), "US", "en", 2_000L) { term, _, _ ->
            listOfNotNull(byQuery[term]?.takeUnless { tracks.indexOf(it) % 4 == 0 })
        }.single()
        assertEquals(12, verified.size)
    }

    @Test fun aSlowThemeDoesNotUseTheOtherThemesCatalogueBudget() = runTest {
        val tracks = (0 until 8).map(::numberedSong)
        val groups = tracks.chunked(4).map { group -> group.map { CatalogueQuery(it.title, it.artist) } }
        val slots = kotlinx.coroutines.sync.Semaphore(2)
        val byQuery = tracks.associateBy { "${it.title} ${it.artist}" }
        val verified = AssistantCatalogue.homeRecommendations(groups, "US", "en", 800L) { query, _, _ ->
            slots.acquire()
            try {
                val track = byQuery.getValue(query)
                if (track in tracks.take(4)) delay(5_000L) else delay(80L)
                listOf(track)
            } finally { slots.release() }
        }
        assertTrue(verified.first().isEmpty())
        assertEquals(listOf(tracks[4]), verified[1])
    }

    @Test fun moodRadioStartsAndRefillsWithTheSameBriefAndOnlyPublicStationTracks() {
        val preferences = AssistantMusicPreferences.from(UserProfile(name = "Private name"), "en")
        val taste = AiListeningTaste(listOf("ambient"), emptyList(), setOf("private-skip-id"))
        val queued = song("yt_abcdefghijk", "Quiet Night", "Example Artist")
        val privateTrack = song("local-id", "Private recording", "Home artist")
        val start = moodRadioInput(MoodRadio.SLEEP, preferences, taste, emptyList())
        val refill = moodRadioInput(MoodRadio.SLEEP, preferences, taste, listOf(privateTrack, queued))
        assertEquals(start.getString("mood"), refill.getString("mood"))
        assertNotEquals(start.getString("mood"), moodRadioInput(MoodRadio.PARTY, preferences, taste, emptyList()).getString("mood"))
        assertFalse(start.has("already_in_station"))
        val stations = refill.getJSONArray("already_in_station")
        assertEquals(1, stations.length())
        assertEquals(queued.title, stations.getJSONObject(0).getString("song_name"))
        assertFalse(refill.toString().contains("Private"))
        assertFalse(refill.toString().contains("private-skip-id"))
        assertFalse(refill.toString().contains(queued.id))
        assertEquals(12, MoodRadio.entries.map { it.musicBrief }.toSet().size)
    }

    @Test fun moodRadioRefillAdmitsOnlyNewVerifiedRecordingsInOrder() {
        val queued = song("yt_abcdefghijk", "Quiet Night", "Example Artist")
        val alias = queued.copy(id = "yt_bcdefghijkl")
        val skipped = song("yt_cdefghijklm", "Skipped song", "Example Artist")
        val first = song("yt_defghijklmn", "Portrait", "Another Artist")
        val second = song("yt_efghijklmno", "Moonbeam", "Another Artist")
        val video = song("yt_fghijklmnop", "Podcast interview", "Example Artist")
        assertEquals(listOf(first, second), newMoodRadioRecordings(
            listOf(alias, skipped, first, video, first, second), listOf(queued), setOf(skipped.id)))
    }

    @Test fun profileHintsContainOnlyMusicPreferences() {
        val profile = UserProfile(name = "Ravinder Singh", languages = listOf("pa", " Hindi ", "Punjabi", "private-value"),
            country = "India", countryCode = "in", avatarUri = "content://private/avatar")
        val preferences = AssistantMusicPreferences.from(profile, "en")
        val hints = JSONObject().also(preferences::putHints)
        assertEquals("IN", hints.getString("region"))
        assertEquals("en", hints.getString("language"))
        assertEquals(listOf("Punjabi", "Hindi"), preferences.musicLanguages)
        assertFalse(hints.toString().contains("Ravinder"))
        assertFalse(hints.toString().contains("avatar"))
        assertFalse(hints.toString().contains("private-value"))
        assertEquals(preferences.cacheKey, AssistantMusicPreferences.from(profile.copy(name = "New Name"), "en").cacheKey)
        assertNotEquals(preferences.cacheKey, AssistantMusicPreferences.from(profile.copy(languages = listOf("English")), "en").cacheKey)
    }

    @Test fun exactMatcherRejectsOtherArtistsAndVersionsAndPreservesAmbiguity() {
        val original = song("yt_abcdefghijk", "On Top", "Karan Aujla")
        val reverb = song("yt_bcdefghijkl", "On Top (Slowed + Reverb)", "Karan Aujla")
        val otherArtist = song("yt_cdefghijklm", "On Top", "Different Artist")
        val request = CatalogueQuery("On Top", "Karan Aujla")
        assertEquals(listOf(original), matchingRecommendationSongs(request, listOf(reverb, otherArtist, original)))
        val alternative = original.copy(id = "yt_defghijklmn", album = "Another album")
        assertNull(matchingRecommendationSongs(request, listOf(original, alternative)).singleOrNull())
        assertEquals(listOf(reverb), matchingRecommendationSongs(request.copy(title = "On Top (Slowed + Reverb)"),
            listOf(original, reverb)))
    }

    @Test fun savedConnectionsRetainRecommendationAccessAfterUpgrade() {
        val legacy = JSONObject().put("key", "example-test-key").put("revision", "generation-1")
            .put("enabled", true).put("verified", true).put("voice", "MALE")
            .put("wakeWordEnabled", true).put("volumeShortcutEnabled", true)
        val connection = AssistantConnection.fromJson(legacy)
        assertTrue(connection.available)
        assertEquals("example-test-key", connection.key)
        assertEquals("generation-1", connection.revision)
        assertEquals(setOf("key", "revision", "enabled", "verified"), connection.toJson().keys().asSequence().toSet())
        assertEquals(connection, AssistantConnection.fromJson(connection.toJson()))
    }

    @Test fun credentialVerificationIsAOneTokenProbe() {
        assertEquals("gemini-2.5-flash", GEMINI_ASSISTANT_MODEL)
        val probe = keyVerificationPayload()
        assertEquals(1, probe.getJSONObject("generationConfig").getInt("maxOutputTokens"))
        assertFalse(probe.has("tools"))
    }

    @Test fun aiProviderRequiresVerifiedEnabledConnectionAndPartitionsCachesWithoutKey() {
        val key = "private-test-key"
        val connected = AssistantConnection(key, "generation-1", enabled = true, verified = true)
        val selected = ConnectionState(recommendationProvider = RecommendationProvider.WAVTAPE_AI, assistant = connected)
        assertEquals(RecommendationProvider.WAVTAPE_AI, selected.withAvailableProvider().recommendationProvider)
        assertEquals(RecommendationProvider.YOUTUBE_MUSIC, selected.copy(assistant = connected.copy(enabled = false))
            .withAvailableProvider().recommendationProvider)
        assertEquals(RecommendationProvider.YOUTUBE_MUSIC, selected.copy(assistant = connected.copy(verified = false))
            .withAvailableProvider().recommendationProvider)
        assertNotEquals(recommendationIdentity(selected), recommendationIdentity(selected.copy(assistant = connected.copy(revision = "generation-2"))))
        assertFalse(recommendationIdentity(selected).contains(key))
        assertFalse(selected.toString().contains(key))
    }

    @Test fun googleErrorsAreClassified() {
        assertEquals(AiFailure.QUOTA, apiFailure(429, null))
        assertEquals(AiFailure.KEY, apiFailure(400, JSONObject("""{"error":{"details":[{"reason":"API_KEY_INVALID"}]}}""")))
        assertEquals(AiFailure.REGION, apiFailure(400, JSONObject("""{"error":{"message":"User location is not supported"}}""")))
        assertEquals(AiFailure.MODEL, apiFailure(404, null))
        assertEquals(AiFailure.NETWORK, apiFailure(503, null))
    }

    @Test fun aiShelvesUseVerifiedCatalogueQueriesAndSkipHintsContainNoRecordingIdentifiers() {
        val shelfResponse = JSONArray().put(JSONObject().put("title", "Late-night jazz").put("tracks", JSONArray()
            .put(CatalogueQuery("Blue in Green", "Miles Davis").json())
            .put(CatalogueQuery("Blue in Green", "Miles Davis").json())
            .put(CatalogueQuery("Record@example.com", "Artist").json())))
        assertEquals(listOf(AiShelfPlan("Late-night jazz", listOf(CatalogueQuery("Blue in Green", "Miles Davis")))),
            decodeAiShelfPlans(shelfResponse))
        val taste = aiListeningTaste(listOf(ListeningEventEntity(trackId = "skipped-id", artistName = "Private name", genre = "rock", skipped = true),
            ListeningEventEntity(trackId = "public-id", genre = "jazz", liked = true, playedDurationMs = 60_000L, eventType = "ACTUAL_PLAY")))
        assertEquals(setOf("skipped-id"), taste.skipIds)
        val hints = JSONObject().also(taste::putHints).toString()
        assertTrue(hints.contains("rock"))
        assertTrue(hints.contains("jazz"))
        assertFalse(hints.contains("skipped-id"))
        assertFalse(hints.contains("Private name"))
        assertEquals(18_000_000L, AI_HOME_TTL_MS)
    }

    @Test fun aiShelfOrderReordersOnlyPersonalizedSongs() {
        val a = song("yt_abcdefghijk", "One", "Artist A")
        val b = song("yt_bcdefghijkl", "Two", "Artist B")
        fun shelf(title: String) = HomeShelfPresentation(title, ServerHomeShelf(title, title, "", listOf(a, b),
            items = listOf(ServerHomeItem.Song(a), ServerHomeItem.Song(b))))
        val factual = shelf("New Releases")
        val cards = applyAiShelfOrder(listOf(shelf("Recommended for you"), factual), listOf(b, a))
        assertEquals(listOf(b, a), cards[0].shelf?.tracks)
        assertEquals(listOf(b, a), cards[0].shelf?.items?.filterIsInstance<ServerHomeItem.Song>()?.map { it.track })
        assertSame(factual, cards[1])
        val themed = insertAiShelves(cards, listOf(AiShelf("Late nights", listOf(b, a) + (0 until 10).map(::numberedSong))))
        assertEquals("Late nights", themed.first().shelf?.title)
        assertSame(factual, themed.last())
    }

    private fun numberedSong(number: Int) = song("yt_${number.toString().padStart(11, '0')}", "Song $number", "Artist $number")

    private fun song(id: String, title: String, artist: String) =
        MusicTrack(id, title, artist, title, 190_000L, "", "", primaryArtists = listOf(artist))
}
