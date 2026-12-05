package com.example.echo

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.MusicTrack
import com.example.data.remote.AudioRoutingService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EchoRecognitionTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()

    private fun track(id: String, name: String = "A Song", artist: String = "An Artist") =
        MusicTrack(id, name, artist, "An Album", 218_000, "https://cdn.example.org/art.jpg?token=ephemeral",
            "https://provider.example.org/audio?token=ephemeral", primaryArtists = listOf(artist))

    @Test fun lyricLookupOnlyReturnsTracksWithVerifiedWordsAndKeepsVersionsSeparate() = runBlocking {
        val phrase = "I found a new road to the ocean"
        val original = track("yt_original")
        val live = track("yt_live", "A Song (Live)")
        val unrelated = track("yt_unrelated", phrase)
        val result = EchoRecognition.fromLyrics(phrase,
            search = { text, useStandard ->
                assertEquals(phrase.lowercase(), text)
                assertFalse(useStandard)
                AudioRoutingService.SearchPage(listOf(unrelated, original, original, live), null, null)
            }, lyrics = {
                if (it == unrelated) listOf("Unrelated words") else listOf("I found a new road", "to the ocean and beyond")
            }) as EchoCatalogueResult.Found
        assertEquals(listOf(original, live), result.tracks)
    }

    @Test fun incompleteSpeechAndNetworkAndCatalogueFailuresStayDistinct() = runBlocking {
        assertEquals(EchoCatalogueResult.Empty, EchoRecognition.fromLyrics("la la hmm hmm",
            search = { _, _ -> error("Non-words cannot be sent to the catalogue") }))
        val phrase = "this road leads down to the sea"
        assertEquals(EchoCatalogueResult.Failed, EchoRecognition.fromLyrics(phrase,
            search = { _, _ -> AudioRoutingService.SearchPage(emptyList(), null, null, youtubeFailed = true) }))
        assertEquals(EchoCatalogueResult.Empty, EchoRecognition.fromLyrics(phrase,
            search = { _, _ -> AudioRoutingService.SearchPage(listOf(track("yt_a")), null, null) }, lyrics = { emptyList() }))
        assertEquals(EchoCatalogueResult.Failed, EchoRecognition.fromLyrics(phrase,
            search = { _, _ -> AudioRoutingService.SearchPage(listOf(track("yt_a")), null, null) },
            lyrics = { throw java.io.IOException("Offline") }))
    }

    @Test fun anUnverifiedPrimaryResultFallsBackToASecondCatalogue() = runBlocking {
        val candidate = track("online_second")
        val requested = ArrayList<Boolean>()
        val phrase = "this road leads all the way to the sea"
        val result = EchoRecognition.fromLyrics(phrase, search = { _, useStandard ->
            requested += useStandard
            AudioRoutingService.SearchPage(listOf(if (useStandard) candidate else track("yt_wrong", "Wrong")), null, null)
        }, lyrics = { if (it == candidate) listOf(phrase) else emptyList() })
        assertEquals(listOf(false, true), requested)
        assertEquals(EchoCatalogueResult.Found(listOf(candidate)), result)
    }

    @Test fun corroborationRanksTheSameRecordingWithoutHidingOtherVersions() {
        val local = track("local-audio-a").copy(source = "LOCAL")
        val equivalent = track("yt_equivalent")
        val alternate = track("yt_live", name = "A Song (Live)")
        val unrelated = track("online_other", name = "Another Song")
        val result = combineEchoEvidence(listOf(unrelated, local), listOf(equivalent, alternate), listOf(equivalent))
        assertEquals(listOf(local, unrelated, alternate), result)
    }

    @Test fun melodyAndLyricsRunTogetherAndCancellationEndsBoth() = runBlocking {
        val melodyStarted = CompletableDeferred<Unit>()
        val lyricsStarted = CompletableDeferred<Unit>()
        val melodyStopped = CompletableDeferred<Unit>()
        val lyricsStopped = CompletableDeferred<Unit>()
        val job = launch {
            echoFallbacks(
                melody = {
                    melodyStarted.complete(Unit)
                    try { awaitCancellation() } finally { melodyStopped.complete(Unit) }
                },
                lyrics = {
                    lyricsStarted.complete(Unit)
                    try { awaitCancellation() } finally { lyricsStopped.complete(Unit) }
                }
            )
        }
        withTimeout(1_000L) {
            melodyStarted.await()
            lyricsStarted.await()
        }
        job.cancelAndJoin()
        assertTrue(melodyStopped.isCompleted)
        assertTrue(lyricsStopped.isCompleted)
    }

    @Test fun matchingHandlesIndicWordsWithoutFuzzyTitleOnlyAcceptance() {
        val lyrics = "ਇਹ ਦਿਲ ਤੇਰਾ ਨਾਮ ਸਦਾ ਬੋਲਦਾ ਹੈ"
        assertEquals(lyrics, echoLyricPhrase(lyrics))
        assertTrue(echoLyricEvidence(lyrics, listOf("ਇਹ ਦਿਲ ਤੇਰਾ ਨਾਮ", "ਸਦਾ ਬੋਲਦਾ ਹੈ")) >= 5)
        assertEquals(0, echoLyricEvidence(lyrics, listOf("ਇਹ ਦਿਲ ਤੇਰਾ ਨਾਮ", "ਕਿਸੇ ਹੋਰ ਨੂੰ ਯਾਦ ਹੈ")))
        assertEquals(0, echoLyricEvidence("i came home today", listOf("i came home today")))
    }

    @Test
    @Config(sdk = [28])
    fun olderAndroidStillVerifiesExactWordsWithoutTheNewerTransliterator() {
        val phrase = "this road leads down to the sea"
        assertTrue(echoLyricEvidence(phrase, listOf(phrase)) >= 5)
        assertEquals(0, echoLyricEvidence(phrase, listOf("ਇਹ ਦਿਲ ਤੇਰਾ ਨਾਮ ਸਦਾ ਬੋਲਦਾ ਹੈ")))
    }

    @Test fun threeEntryHistoryPreservesLocalIdsWithoutStoringUrisAndMigratesConsent() = runBlocking {
        val storage = EchoStorage(app)
        File(app.noBackupFilesDir, "echo-consent").writeText("1")
        assertFalse(storage.hasConsent())
        storage.saveConsent()
        assertTrue(EchoStorage(app).hasConsent())
        val tracks = (1..4).map { track("yt_0$it", name = "Song $it") }
        for (item in tracks) storage.confirm(item)
        assertEquals(tracks.reversed().take(3).map { it.id }, EchoStorage(app).history().map { it.id })
        val local = track("local-audio-unique").copy(audioUrl = "content://private/item", source = "LOCAL")
        storage.confirm(local)
        storage.confirm(tracks[2].copy(isCached = true))
        assertEquals(listOf("yt_03", "local-audio-unique", "yt_04"), storage.history().map { it.id })
        assertTrue(storage.history().first().isCached)
        assertTrue(storage.history().all { it.audioUrl.isEmpty() })
        val persisted = File(app.noBackupFilesDir, "echo-history.json").readText()
        assertFalse(persisted.contains("content://"))
        assertFalse(persisted.contains("ephemeral"))
    }
}
