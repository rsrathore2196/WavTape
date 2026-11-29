package com.example.connections

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.ListeningSnapshot
import com.example.data.model.MusicTrack
import com.example.performance.BackgroundWorkCoordinator
import com.example.recommendation.DiscoveryRequestCoordinator
import com.example.recommendation.assemblePersonalHome
import com.example.recommendation.parseTasteTracks
import com.example.recommendation.rankFamiliarSongs
import com.example.recommendation.recommendationIdentity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class PersonalRecommendationsTest {
    private fun track(id: String, title: String = "A good song", artist: String = "Artist") =
        MusicTrack(id, title, artist, "Album", 180_000, "", "")

    @Test fun spotifyProviderIdentityIgnoresTokenRenewalAndSeparatesAccounts() {
        val spotify = SpotifyConnection("fixture-cookie", "old", 10, connectionId = "first")
        val youtube = YouTubeConnection("profile", "Name", "fixture")
        val base = ConnectionState(listOf(youtube), "profile", spotify)
        assertFalse(youtube.historySyncEnabled)
        assertEquals("profile|", recommendationIdentity(base))
        val selected = base.copy(recommendationProvider = RecommendationProvider.SPOTIFY)
        assertEquals(recommendationIdentity(selected), recommendationIdentity(selected.copy(spotify = spotify.copy(bearer = "new", expiresAt = 50))))
        assertNotEquals(recommendationIdentity(selected), recommendationIdentity(selected.copy(spotify = spotify.copy(connectionId = "second"))))
        assertEquals(recommendationIdentity(base), recommendationIdentity(selected.copy(spotify = null)))
    }

    @Test fun crossCatalogMatcherExcludesDifferentVersionsAndAmbiguousReleases() {
        val seed = track("seed")
        val original = track("yt_abcdefghijk")
        assertEquals(original, strictRecommendationMatch(seed, listOf(original.copy(title = "A good song (Live)"), original)))
        assertNull(strictRecommendationMatch(seed, listOf(original.copy(artist = "Different artist"))))
        assertNull(strictRecommendationMatch(seed, listOf(original.copy(album = "One album"), original.copy(album = "Another album"))))
        assertEquals(original, strictRecommendationMatch(seed, listOf(original.copy(album = "Other album"), original)))
    }

    @Test fun homeKeepsFamiliarPicksAndOffersDistinctNewRecommendations() {
        val familiar = track("yt_abcdefghijk")
        val duplicate = familiar.copy(id = "yt_zyxwvutsrqp")
        val fresh = track("yt_bbbbbbbbbbb", "A different song", "Another singer")
        val result = assemblePersonalHome(listOf(familiar), listOf(duplicate, fresh))
        assertEquals(listOf(familiar, fresh), result.quickPicks)
        assertEquals(listOf(fresh), result.forYou)
    }

    @Test fun accountHistoryUsesTheRequestedTracksAndIgnoresSuggestionShelves() {
        fun row(id: String, type: String = "MUSIC_VIDEO_TYPE_ATV") = """{"playlistVideoRenderer":{
          "videoId":"$id","title":{"simpleText":"A song"},
          "musicVideoType":"$type",
          "shortBylineText":{"runs":[{"text":"A singer"}]},"lengthSeconds":"186",
          "thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/example.jpg"}]}
        }}"""
        val root = JSONObject("""{"contents":{"sectionListRenderer":{"contents":[
          {"itemSectionRenderer":{"contents":[${row("abcdefghijk")}]}},
          {"itemSectionRenderer":{"contents":[${row("otherVideo1", "MUSIC_VIDEO_TYPE_OMV")},${row("otherVideo2", "")}]}},
          {"musicCarouselShelfRenderer":{"contents":[${row("zyxwvutsrqp")}]}},
          {"itemSectionRenderer":{"contents":[${row("abcdefghijk")}]}}
        ]}}}""")
        assertEquals(listOf("yt_abcdefghijk"), parseTasteTracks(root, playlist = false).map { it.id })
    }

    @Test fun likedMusicDoesNotTreatGenericYoutubeVideoRowsAsTracks() {
        val items = org.json.JSONArray().put(com.example.NativeFeedFixtures.song(1))
        items.put(JSONObject("""{"playlistVideoRenderer":{"videoId":"aaaaaaaaaaa","title":{"simpleText":"News at five"},
            "shortBylineText":{"runs":[{"text":"Evening News"}]},"lengthSeconds":"183"}}"""))
        val root = JSONObject().put("contents", JSONObject().put("musicPlaylistShelfRenderer", JSONObject().put("contents", items)))
        assertEquals(listOf("yt_00000000001"), parseTasteTracks(root, playlist = true).map { it.id })
        assertEquals(2, connectedYouTubePage(root).tracks.size)
    }

    @Test fun recentAndLikedArtistsImproveTheRankOfNativeSongs() {
        val listened = track("yt_abcdefghijk", "A recent song", "Favorite artist")
        val similar = track("yt_bbbbbbbbbbb", "Another recording", "Favorite artist")
        val other = track("yt_ccccccccccc", "Unrelated popular song", "Different artist")
        val ranked = rankFamiliarSongs(listOf(other, similar), listOf(listened), listOf(listened), emptyList())
        assertTrue(ranked.indexOf(similar) in 0 until ranked.indexOf(other))
    }

    @Test fun historyTrackingRejectsForeignOrUnexpectedTargetsAndUsesRealListenThresholds() {
        assertEquals(90_000L, historySyncThreshold(0))
        assertEquals(30_000L, historySyncThreshold(20_000))
        assertEquals(105_000L, historySyncThreshold(210_000))
        assertEquals(240_000L, historySyncThreshold(600_000))
        for (url in listOf("https://s.youtube.com.evil.test/api/stats/playback",
            "https://s.youtube.com/elsewhere", "https://user@s.youtube.com/api/stats/playback",
            "http://s.youtube.com/api/stats/playback")) assertNull(youtubeHistoryTrackingUrl(url, "nonce"))
        val valid = youtubeHistoryTrackingUrl("https://s.youtube.com/api/stats/playback?c=old&docid=video", "nonce")
        assertEquals("WEB_REMIX", valid?.queryParameter("c"))
        assertEquals("video", valid?.queryParameter("docid"))
        assertEquals("nonce", valid?.queryParameter("cpn"))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun historyConsentStartsWithTheNextOccurrenceAndAccountSwitchCancelsPendingWork() = runTest {
        val first = YouTubeConnection("one", "First account", "fixture")
        val second = YouTubeConnection("two", "Second account", "fixture", historySyncEnabled = true)
        val accounts = MutableStateFlow(ConnectionState(listOf(first, second), first.id))
        val started = mutableListOf<String>()
        var cancelled = false
        val sync = YouTubeHistorySync(ApplicationProvider.getApplicationContext<Application>(), accounts,
            StandardTestDispatcher(testScheduler)) { account, _ ->
            started += account.id
            if (account.id == first.id) {
                try { awaitCancellation() } finally { cancelled = true }
            }
        }
        val song = track("yt_abcdefghijk")
        fun snapshot(occurrence: String, listened: Long) = ListeningSnapshot(occurrence, song, emptyMap(), listened, false, true)
        try {
            sync.onOccurrence(song, "before-consent")
            accounts.value = accounts.value.copy(youtube = listOf(first.copy(historySyncEnabled = true), second))
            runCurrent()
            sync.accept(snapshot("before-consent", 100_000L))
            runCurrent()
            assertTrue(started.isEmpty())
            sync.onOccurrence(song, "first-qualified-play")
            sync.accept(snapshot("first-qualified-play", 89_999))
            runCurrent()
            assertTrue(started.isEmpty())
            repeat(2) { sync.accept(snapshot("first-qualified-play", 95_000)) }
            runCurrent()
            assertEquals(listOf(first.id), started)

            accounts.value = accounts.value.copy(selectedYouTube = second.id)
            runCurrent()
            assertTrue(cancelled)
            sync.accept(snapshot("first-qualified-play", 100_000))
            sync.onOccurrence(song, "repeat-play")
            sync.accept(snapshot("repeat-play", 95_000))
            runCurrent()
            assertEquals(listOf(first.id, second.id), started)
        } finally { sync.close() }
    }

    @Test fun expiredSpotifyTokenRefreshesOnceAndRestrictedRadioFallsBack() = runBlocking {
        BackgroundWorkCoordinator.resetForTesting()
        val calls = mutableListOf<String>()
        val renewals = mutableListOf<String?>()
        val id = "A".repeat(22)
        val candidate = "B".repeat(22)
        val metadata = """{"id":"$id","name":"A good song","artists":[{"name":"Artist"}],"duration_ms":180000}"""
        val response = """{"data":{"searchV2":{"tracksV2":{"items":[{"item":{"data":$metadata}}]}}}}"""
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            calls += request.url.encodedPath
            val (status, body) = when {
                request.header("Authorization") == "Bearer initial" -> 401 to "{}"
                request.url.encodedPath.contains("pathfinder") -> 200 to response
                request.url.encodedPath.contains("radio-apollo") -> 403 to "{}"
                else -> 200 to """{"items":[{"id":"$candidate","name":"Another song","artists":[{"name":"Singer"}],"duration_ms":200000}]}"""
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("Fixture")
                .body(body.toResponseBody()).build()
        }.build()
        val api = SpotifyRecommendations({ "first" }, { account, rejected ->
            renewals.add(rejected)
            SpotifyConnection("cookie", if (rejected == null) "initial" else "renewed", Long.MAX_VALUE,
                clientToken = "client", connectionId = account)
        }, http)
        val tracks = DiscoveryRequestCoordinator.withPriority(MutableStateFlow(true)) { api.related("first", track("seed"), 10) }
        assertEquals(listOf(null, "initial"), renewals)
        assertEquals(listOf(candidate), tracks.map { it.id })
        assertEquals("/pathfinder/v1/query", calls.first())
        assertEquals("/v1/recommendations", calls.last())
    }
}
