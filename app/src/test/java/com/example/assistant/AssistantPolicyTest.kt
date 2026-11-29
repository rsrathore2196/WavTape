package com.example.assistant

import android.app.Application
import com.example.connections.AssistantConnection
import com.example.connections.ConnectionState
import com.example.connections.RecommendationProvider
import com.example.data.local.ListeningEventEntity
import com.example.data.model.MusicTrack
import com.example.data.model.ServerHomeItem
import com.example.data.model.ServerHomeShelf
import com.example.recommendation.recommendationIdentity
import com.example.ui.viewmodel.HomeShelfPresentation
import com.example.ui.viewmodel.applyAiShelfOrder
import com.example.ui.viewmodel.insertAiShelves
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
        assertEquals(AssistantCommand.Pick(1), parseAssistantCommand("Option two"))
        assertEquals(AssistantCommand.Control(AssistantCommand.Action.PAUSE), parseAssistantCommand("Pause the music"))
        assertEquals(AssistantCommand.Control(AssistantCommand.Action.SHUFFLE), parseAssistantCommand("Shuffle the queue"))
        assertEquals(AssistantCommand.Mood(MusicMood.DISCOVER, "jazz"), parseAssistantCommand("Play some jazz music"))
        assertEquals(AssistantCommand.Queue(listOf(AssistantCommand.Song("One", "Singer A", true),
            AssistantCommand.Song("Two", "Singer B", true))),
            parseAssistantCommand("Queue One by Singer A, then Two by Singer B"))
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
