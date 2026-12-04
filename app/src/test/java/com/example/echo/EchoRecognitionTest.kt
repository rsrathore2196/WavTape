package com.example.echo

import android.app.Application
import android.content.Intent
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.example.assistant.CatalogueQuery
import com.example.assistant.geminiWavePart
import com.example.connections.AssistantConnection
import com.example.data.model.MusicTrack
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EchoRecognitionTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private fun track(id: String, title: String = "Tu Juliet Jatt Di", artist: String = "Diljit Dosanjh",
        album: String = "Jatt and Juliet") = MusicTrack(id, title, artist, album, 218000, "https://cdn.example.org/art.jpg",
        "https://provider.example.org/audio?token=ephemeral", primaryArtists = listOf(artist))

    @Test fun candidateParsingPreservesIndicScriptAndRejectsUnsafeOrIncompleteValues() {
        fun row(title: String, artist: String) = JSONObject().put("song_name", title).put("artist_name", artist)
        val rows = JSONArray()
            .put(row("ਮੇਰਾ ਦਿਲ", "ਦਿਲਜੀਤ ਦੋਸਾਂਝ").put("certainty", "uncertain"))
            .put(row("ਮੇਰਾ ਦਿਲ", "ਦਿਲਜੀਤ ਦੋਸਾਂਝ"))
            .put(row("https://example.org", "Artist"))
            .put(row("Song", ""))
        val items = decodeEchoCandidates(JSONObject().put("candidates", rows))
        assertEquals(listOf(CatalogueQuery("ਮੇਰਾ ਦਿਲ", "ਦਿਲਜੀਤ ਦੋਸਾਂਝ")), items.map { it.recording })
        assertTrue(items.single().uncertain)
    }

    @Test fun onlyCompatibleCatalogueTracksAreRankedAndAnotherProviderIsConsulted() = runBlocking {
        val candidate = EchoCandidate(CatalogueQuery("Tu Juliet Jatt Di", "Diljit Dosanjh"), "Jatt and Juliet")
        val incorrect = track("yt_other", artist = "Bunny")
        val cover = track("yt_cover", title = "Tu Juliet Jatt Di (Cover)")
        val remix = track("yt_remix", title = "Tu Juliet Jatt Di (Remix)")
        val original = track("online_song")
        assertTrue(rankEchoTracks(candidate, listOf(incorrect, cover, remix, track("local-test"))).isEmpty())
        assertEquals(listOf(original), EchoRecognition.resolve(listOf(candidate),
            search = { listOf(incorrect, cover) }, standardSearch = { listOf(original, remix) }))
        val otherRelease = track("online_rerecording", album = "Decades later")
        assertEquals(original, rankEchoTracks(candidate, listOf(otherRelease, original)).first())
        assertEquals(listOf(remix), rankEchoTracks(candidate.copy(
            recording = candidate.recording.copy(title = "Tu Juliet Jatt Di (Remix)")), listOf(original, remix)))
    }

    @Test fun sharesAreBoundedAndOnlyKnownTrackEndpointsAreCanonicalized() {
        val url = parseEchoImport("Check this out https://youtu.be/eBG7P-K-r1Y?si=tracking") as EchoImport.Link
        assertEquals("https://www.youtube.com/watch?v=eBG7P-K-r1Y", url.url)
        assertEquals("eBG7P-K-r1Y", url.videoId)
        assertNull(parseEchoImport("https://music.youtube.com.evil.test/watch?v=eBG7P-K-r1Y"))
        assertNull(parseEchoImport("https://youtu.be:8443/eBG7P-K-r1Y"))
        assertNull(parseEchoImport("https://evil@youtu.be/eBG7P-K-r1Y"))
        assertNull(parseEchoImport("https://www.youtube.com/playlist?list=PL123"))
        assertNull(parseEchoImport("http://youtu.be/eBG7P-K-r1Y"))
        assertNull(parseEchoImport("x".repeat(513)))
        val terms = parseEchoImport("“ਇੱਕ ਕੁੜੀ” — ਦਿਲਜੀਤ ਦੋਸਾਂਝ") as EchoImport.Terms
        assertEquals("ਇੱਕ ਕੁੜੀ", terms.candidate.recording.title)
        val plain = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Track by Artist")
        assertEquals("Track by Artist", echoSharedText(plain))
        assertNull(echoSharedText(Intent(plain).setAction(Intent.ACTION_VIEW)))
        assertNull(echoSharedText(Intent(plain).setType("image/*")))
        assertEquals("com.google.android.googlequicksearchbox.MUSIC_SEARCH", googleEchoIntent().action)
        assertEquals("com.google.android.googlequicksearchbox", googleEchoIntent().`package`)
        assertFalse(app.canLaunchGoogleEcho())
    }

    @Test fun aShareNeedsFreshAuthorizationForTheSameConnectionAndCanBeConsumedOnlyOnce() = runBlocking {
        var timestamp = 100_000L
        val storage = EchoStorage(app) { timestamp }
        storage.endHandoff()
        assertFalse(storage.waitingForShare("first"))
        storage.beginHandoff("first")
        assertFalse(storage.waitingForShare("reconfigured"))
        assertTrue(EchoStorage(app) { timestamp }.waitingForShare("first", consume = true))
        assertFalse(storage.waitingForShare("first", consume = true))
        storage.beginHandoff("first")
        timestamp += 600_001L
        assertFalse(storage.waitingForShare("first"))
        storage.endHandoff()
    }

    @Test fun historyPersistsWithThreeDistinctMostRecentTracksAndCacheIsRevisionBound() = runBlocking {
        val storage = EchoStorage(app)
        val tracks = (1..4).map { track("yt_0$it", title = "Song $it") }
        for (track in tracks) storage.confirm(track)
        assertEquals(tracks.reversed().take(3).map { it.id }, EchoStorage(app).history().map { it.id })
        storage.confirm(tracks[1])
        val restored = storage.history()
        assertEquals(listOf("yt_02", "yt_04", "yt_03"), restored.map { it.id })
        assertTrue(restored.all { it.audioUrl.isEmpty() })
        assertFalse(app.noBackupFilesDir.resolve("echo-history.json").readText().contains("ephemeral"))
        val cache = EchoMatchCache()
        cache.put("a", "clip", tracks[0])
        assertEquals(tracks[0], cache.get("a", "clip"))
        assertNull(cache.get("b", "clip"))
        cache.clear()
        assertNull(cache.get("a", "clip"))
    }

    @Test fun configurationRequiresVerifiedEnabledCredentialsAndAudioPayloadIsInlineWave() {
        val valid = AssistantConnection("fixture-key", "fixture-revision", enabled = true, verified = true)
        assertTrue(valid.available)
        assertFalse(valid.copy(verified = false).available)
        assertFalse(valid.copy(enabled = false).available)
        assertFalse(valid.copy(key = "").available)
        val wav = echoWave(ShortArray(1024), 1024)
        val part = geminiWavePart(wav).getJSONObject("inlineData")
        assertEquals("audio/wav", part.getString("mimeType"))
        assertArrayEquals(wav, Base64.decode(part.getString("data"), Base64.NO_WRAP))
    }
}
