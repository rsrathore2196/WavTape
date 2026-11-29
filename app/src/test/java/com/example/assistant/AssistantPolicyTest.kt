package com.example.assistant

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.example.connections.AssistantConnection
import com.example.connections.ConnectionState
import com.example.connections.ConnectionStore
import com.example.connections.RecommendationProvider
import com.example.data.local.ListeningEventEntity
import com.example.data.local.ListeningPeriod
import com.example.data.local.AudioQualityPreferences
import com.example.data.local.OtherSettingsPreferences
import com.example.data.local.UserProfile
import com.example.data.model.MusicTrack
import com.example.data.model.ServerHomeItem
import com.example.data.model.ServerHomeShelf
import com.example.data.repository.MusicRepository
import com.example.data.repository.ListeningSummary
import com.example.playback.PlaybackManager
import com.example.playback.PlaybackMode
import com.example.recommendation.recommendationIdentity
import com.example.ui.viewmodel.HomeShelfPresentation
import com.example.ui.viewmodel.PlayerViewModel
import com.example.ui.viewmodel.applyAiShelfOrder
import com.example.ui.viewmodel.insertAiShelves
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.coroutines.runBlocking
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistantPolicyTest {
    @Test fun spokenRequestsKeepSongVersionsArtistsAndMoodDistinct() {
        assertEquals(AssistantCommand.Song("On Top", "Karan Aujla", false),
            parseAssistantCommand("Play On Top by Karan Aujla"))
        assertEquals(AssistantCommand.Song("On Top (Slowed + Reverb)", "Karan Aujla", true),
            parseAssistantCommand("Add On Top (Slowed + Reverb) by Karan Aujla to the queue"))
        assertEquals(AssistantCommand.Song("Happy", "Pharrell Williams", false),
            parseAssistantCommand("Play Happy by Pharrell Williams"))
        assertEquals(AssistantCommand.Mood(MusicMood.SAD), parseAssistantCommand("I'm feeling sad play something nice"))
        assertEquals(AssistantCommand.Artist("Karan Aujla"), parseAssistantCommand("Play songs by Karan Aujla"))
        assertEquals(AssistantCommand.Artist("Karan Aujla", queue = true), parseAssistantCommand("Queue songs by Karan Aujla"))
        assertEquals(AssistantCommand.Song("Sad Songs", null, queue = true), parseAssistantCommand("Queue Sad Songs"))
        assertEquals(AssistantCommand.Pick(1), parseAssistantCommand("Option two"))
        assertEquals(AssistantCommand.Control(AssistantCommand.Action.PAUSE), parseAssistantCommand("Pause the music"))
        assertEquals(AssistantCommand.Control(AssistantCommand.Action.SHUFFLE), parseAssistantCommand("Shuffle the queue"))
        assertEquals(AssistantCommand.Mood(MusicMood.DISCOVER, "jazz"), parseAssistantCommand("Play some jazz music"))
        assertEquals(AssistantCommand.Queue(listOf(AssistantCommand.Song("One", "Singer A", true),
            AssistantCommand.Song("Two", "Singer B", true))),
            parseAssistantCommand("Queue One by Singer A, then Two by Singer B"))
    }

    @Test fun profileDetailsAreReadLocallyAndOnlyMusicPreferencesReachGemini() {
        val profile = UserProfile(name = "  Ravinder Singh  ", languages = listOf("pa", " Hindi ", "Punjabi", "private-value"),
            country = "India", countryCode = "in", avatarUri = "content://private/avatar")
        val assistant = AssistantProfile(profile, "en")
        assertEquals(AssistantCommand.Profile(AssistantProfileField.NAME), parseAssistantCommand("What's my name?"))
        assertEquals(AssistantCommand.Profile(AssistantProfileField.MUSIC_LANGUAGES), parseAssistantCommand("What are my recommendation languages?"))
        assertEquals("Ravinder", assistant.firstName)
        assertTrue(assistant.answer(AssistantProfileField.NAME, Locale.ENGLISH).text.contains("Ravinder Singh"))
        assertTrue(assistant.answer(AssistantProfileField.REGION, Locale.ENGLISH).text.contains("India"))
        val hints = JSONObject().also(assistant.music::putHints)
        assertEquals("IN", hints.getString("region"))
        assertEquals("en", hints.getString("language"))
        assertEquals("[\"Punjabi\",\"Hindi\"]", hints.getJSONArray("preferred_music_languages").toString())
        val payload = geminiToolPayload(GeminiTool.MOOD, hints, null).toString()
        assertFalse(payload.contains("Ravinder"))
        assertFalse(payload.contains("avatar"))
        assertFalse(payload.contains("private-value"))
        assertEquals(assistant.music.cacheKey, AssistantProfile(profile.copy(name = "New Name"), "en").music.cacheKey)
        assertNotEquals(assistant.music.cacheKey, AssistantProfile(profile.copy(languages = listOf("English")), "en").music.cacheKey)
    }

    @Test fun settingsPhrasesStayLocalAndWriteThroughTheAppPreferences() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val repository = MusicRepository(app)
        val playback = PlaybackManager(app, repository)
        val models = ViewModelStore()
        val player = ViewModelProvider.create(models, object : ViewModelProvider.Factory {
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                modelClass.cast(PlayerViewModel(repository, playback, app))!!
        })[PlayerViewModel::class]
        val settings = AssistantSettings(app, player, ConnectionStore.get(app))
        try {
            suspend fun change(input: String) = settings.change((parseAssistantCommand(input) as AssistantCommand.Setting).request).text
            assertEquals("Crossfade is now on.", change("Please turn on crossfade"))
            assertTrue(OtherSettingsPreferences.playerExperienceSettings(app).crossfade)
            assertEquals("Crossfade is now off.", change("Turn crossfade off"))
            assertFalse(OtherSettingsPreferences.playerExperienceSettings(app).crossfade)
            assertEquals("Playback mode is now Fast Start.", change("Change Playback Mode to Fast Start"))
            assertEquals(PlaybackMode.FAST_START, AudioQualityPreferences.playbackMode(app))
            assertTrue(change("Set Playback Mode to Invalid").contains("isn't an available value"))
            assertEquals(PlaybackMode.FAST_START, AudioQualityPreferences.playbackMode(app))
            val secret = "user-private-value"
            val command = parseAssistantCommand("Set connection password to $secret")
            assertTrue(command is AssistantCommand.Setting)
            assertFalse(command.toString().contains(secret))
            assertEquals("Change that setting directly in Settings.", change("Set connection password to $secret"))
        } finally {
            models.clear()
            playback.release()
        }
    }

    @Test fun queueAuthorizationAndChoicesRejectUnexpectedOrStaleInputs() {
        val a = CatalogueQuery("One", "Singer A")
        val b = CatalogueQuery("Two", "Singer B")
        assertTrue(authorizesAssistantQueue(listOf(a, b), listOf(b, a)))
        assertFalse(authorizesAssistantQueue(listOf(a, b), listOf(a, a)))
        assertFalse(authorizesAssistantQueue(listOf(a, b), listOf(a, CatalogueQuery("Three", "Singer B"))))
        val profile = AssistantMusicPreferences.from(UserProfile(), "en")
        val selection = AssistantSelection(1, 2, "track")
        val choices = AssistantSongChoices(selection, profile, emptyList(), queue = true, expiresAt = 100L)
        assertTrue(choices.isCurrent(selection, profile, 99L))
        assertFalse(choices.isCurrent(selection.copy(index = 3), profile, 99L))
        assertFalse(choices.isCurrent(selection, profile, 100L))
    }

    @Test fun exhaustedRadioRefillsAfterShortCooldownWithoutReplacingUsableCache() {
        val cached = AiRadioResult(100L, emptyList())
        assertFalse(cached.shouldRefresh(100L + AI_RADIO_RETRY_MS - 1, eligibleCount = 0, requested = 3))
        assertTrue(cached.shouldRefresh(100L + AI_RADIO_RETRY_MS, eligibleCount = 0, requested = 3))
        assertFalse(cached.shouldRefresh(100L + AI_RADIO_RETRY_MS, eligibleCount = 3, requested = 3))
        assertTrue(cached.shouldRefresh(100L + AI_RADIO_TTL_MS, eligibleCount = 3, requested = 3))
    }

    @Test fun voiceNavigationSeparatesOpeningStatsFromReadingThemAndKeepsNamedDestinations() {
        val openStats = AssistantNavigationRequest.Open(AssistantDestination.Library(AssistantLibraryPage.STATS, ListeningPeriod.WEEKLY))
        assertEquals(AssistantCommand.Navigate(openStats), parseAssistantCommand("Open listening stats"))
        assertEquals(AssistantCommand.Navigate(AssistantNavigationRequest.Stats(ListeningPeriod.MONTHLY)),
            parseAssistantCommand("What are my listening stats this month?"))
        assertEquals(AssistantNavigationRequest.Named(AssistantNavigationRequest.Kind.PLAYLIST, "Road Trip"),
            parseAssistantNavigation("Open my playlist called Road Trip"))
        assertEquals(AssistantNavigationRequest.Named(AssistantNavigationRequest.Kind.ARTIST, "Karan Aujla"),
            parseAssistantNavigation("Open the artist page for Karan Aujla"))
        assertEquals(AssistantNavigationRequest.Named(AssistantNavigationRequest.Kind.ALBUM, "Making Memories", "Karan Aujla"),
            parseAssistantNavigation("Open album Making Memories by Karan Aujla"))
        assertNull(parseAssistantNavigation("Play Top Songs"))
        assertEquals(AssistantCommand.Song("Listening Stats", "Example", false),
            parseAssistantCommand("Play Listening Stats by Example"))
        assertEquals("Over the last 7 days, you listened for 1 hour and 5 minutes, with 11 plays across 4 songs.",
            spokenListeningSummary(ListeningPeriod.WEEKLY, ListeningSummary(3_900_000L, 11L, emptyList(), emptyList(), 4), Locale.US))
        assertTrue(spokenListeningSummary(ListeningPeriod.LIFETIME, ListeningSummary(0, 0, emptyList(), emptyList()), Locale.US)
            .contains("haven't recorded any listening"))
    }

    @Test fun rawTextWithPrivateDetailsDoesNotBecomeAGeminiTopicOrLookup() {
        assertEquals(AssistantCommand.Unknown, parseAssistantCommand("Play something for music@example.com"))
        assertEquals(AssistantCommand.Unknown, parseAssistantCommand("Play my phone 1234567890"))
        assertEquals(AssistantCommand.Unknown, parseAssistantCommand("My address is 12 High Street"))
        assertEquals(AssistantCommand.Chat(ChatTopic.PUNJABI), parseAssistantCommand("Why does Punjabi pop sound so different?"))
        assertEquals(AssistantCommand.Chat(ChatTopic.FOLLOW_UP), parseAssistantCommand("Tell me more"))
        assertEquals(AssistantCommand.PublicQuestion("what is the capital of australia"),
            parseAssistantCommand("What is the capital of Australia?"))
    }

    @Test fun exactMatcherRejectsOtherArtistsAndVersionsAndPreservesAmbiguity() {
        val original = song("yt_abcdefghijk", "On Top", "Karan Aujla")
        val reverb = song("yt_bcdefghijkl", "On Top (Slowed + Reverb)", "Karan Aujla")
        val otherArtist = song("yt_cdefghijklm", "On Top", "Different Artist")
        assertEquals(listOf(original), matchingAssistantSongs(AssistantCommand.Song("On Top", "Karan Aujla", false),
            listOf(reverb, otherArtist, original)))
        assertEquals(listOf(otherArtist, original), matchingAssistantSongs(AssistantCommand.Song("On Top", null, false),
            listOf(reverb, otherArtist, original)))
        assertEquals(listOf(reverb), matchingAssistantSongs(AssistantCommand.Song("On Top (Slowed + Reverb)", "Karan Aujla", false),
            listOf(original, reverb)))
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

    @Test fun googleRequestDeclaresExactlyOneAuthorizedToolAndOneTokenKeyProbe() {
        assertEquals("gemini-2.5-flash", GEMINI_ASSISTANT_MODEL)
        val probe = keyVerificationPayload()
        assertEquals(1, probe.getJSONObject("generationConfig").getInt("maxOutputTokens"))
        val context = CatalogueQuery("On Top", "Karan Aujla")
        val payload = geminiToolPayload(GeminiTool.CONTROL, JSONObject().put("action", "shuffle"), context)
        val calls = payload.getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations")
        assertEquals(1, calls.length())
        assertEquals("control_playback", calls.getJSONObject(0).getString("name"))
        assertEquals("ANY", payload.getJSONObject("toolConfig").getJSONObject("functionCallingConfig").getString("mode"))
        assertTrue(payload.toString().contains("Karan Aujla"))
        assertFalse(payload.getJSONObject("generationConfig").has("responseMimeType"))
    }

    @Test fun toolResultsCannotChangeOperationOrQueueUnverifiedQueries() {
        val call = JSONObject().put("functionCall", JSONObject().put("name", "play_specific_track")
            .put("args", CatalogueQuery("On Top", "Karan Aujla").json()))
        assertNull(decodeGeminiTool(JSONArray().put(call), GeminiTool.QUEUE))
        assertNull(decodeGeminiTool(JSONArray().put(call).put(call), GeminiTool.PLAY))
        val accepted = decodeCatalogueQuery(decodeGeminiTool(JSONArray().put(call), GeminiTool.PLAY))
        assertEquals(CatalogueQuery("On Top", "Karan Aujla"), accepted)
        assertNull(decodeCatalogueQuery(CatalogueQuery("https://example.com", "Someone").json()))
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

    @Test fun audioLevelRespondsToActualSamplesAndSilence() {
        assertEquals(0f, speechLevel(12) { 0f }, .0001f)
        assertEquals(.3f, speechLevel(12) { if (it % 2 == 0) .1f else -.1f }, .0001f)
        assertEquals(1f, speechLevel(12) { 1f }, .0001f)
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
        val themed = insertAiShelves(cards, listOf(AiShelf("Late nights", listOf(b, a))))
        assertEquals("Late nights", themed.first().shelf?.title)
        assertSame(factual, themed.last())
    }

    private fun song(id: String, title: String, artist: String) =
        MusicTrack(id, title, artist, title, 190_000L, "", "", primaryArtists = listOf(artist))
}
