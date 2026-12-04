package com.example.echo

import android.icu.text.Transliterator
import android.os.Build
import androidx.annotation.RequiresApi
import com.example.data.model.MusicTrack
import com.example.data.model.isLocalRecording
import com.example.data.remote.AudioRoutingService
import com.example.data.remote.LyricsProvider
import com.example.data.remote.YouTubeMusicApiService
import com.example.data.repository.RecordingIdentity
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.Normalizer
import java.util.Locale

internal sealed interface EchoCatalogueResult {
    data class Found(val tracks: List<MusicTrack>) : EchoCatalogueResult
    data object Empty : EchoCatalogueResult
    data object Failed : EchoCatalogueResult
}

internal object EchoRecognition {
    suspend fun fromLyrics(
        phrase: String,
        search: suspend (String, Boolean) -> AudioRoutingService.SearchPage = { query, useStandard ->
            AudioRoutingService.searchPage(query, standardPage = if (useStandard) 1 else null,
                fetchYouTube = !useStandard, limit = 10, fetchYouTubeVideos = false,
                searchYouTube = { text, page, filter ->
                    YouTubeMusicApiService.searchMusicPage(text, page, filter, useInnerTubeX = false)
                })
        },
        lyrics: suspend (MusicTrack) -> List<String> = { track ->
            LyricsProvider.getLyricsForTrack(track).lines.flatMap { line ->
                listOfNotNull(line.text, line.romanization)
            }
        }
    ): EchoCatalogueResult = withContext(AppDispatchers.Io) {
        val terms = echoLyricPhrase(phrase) ?: return@withContext EchoCatalogueResult.Empty
        var failed = false
        val examined = ArrayList<MusicTrack>()
        for (useStandard in listOf(false, true)) {
            val page = try {
                withTimeoutOrNull(5_500L) { search(terms, useStandard) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (page == null || (page.tracks.isEmpty() && (page.standardFailed || page.youtubeFailed))) {
                failed = true
                continue
            }
            val candidates = uniqueEchoTracks(page.tracks.filter { track ->
                (track.id.startsWith("yt_") || track.id.startsWith("online_")) &&
                    track.artist.isNotBlank() && track.fullTitle.isNotBlank() &&
                    examined.none { echoSameTrack(it, track) }
            }).take(4)
            val checked = ArrayList<Pair<MusicTrack, Int>>()
            for (group in candidates.chunked(2)) {
                val scores = coroutineScope {
                    group.map { track -> async {
                        val lines = try {
                            withTimeoutOrNull(3_000L) { lyrics(track) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        track to lines?.let { echoLyricEvidence(terms, it) }
                    } }.awaitAll()
                }
                for ((track, score) in scores) {
                    if (score == null) failed = true
                    else {
                        examined += track
                        if (score > 0) checked += track to score
                    }
                }
            }
            if (checked.isNotEmpty()) {
                val ordered = checked.sortedByDescending { it.second }
                val best = ordered.first().second
                return@withContext EchoCatalogueResult.Found(ordered.filter { it.second >= best - 1 }.map { it.first })
            }
        }
        if (failed) EchoCatalogueResult.Failed else EchoCatalogueResult.Empty
    }
}

private val word = Regex("[\\p{L}][\\p{L}\\p{M}']*")
private fun words(text: String): List<String> = word.findAll(Normalizer.normalize(text, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).replace('’', '\'')).map { it.value }.toList()

internal fun echoLyricPhrase(text: String): String? {
    val terms = words(text.take(640)).filterNot {
        it in setOf("uh", "um", "la", "hmm", "mmm", "na", "oh", "ah")
    }.take(10)
    return terms.takeIf { it.size >= 5 && it.distinct().size >= 4 }?.joinToString(" ")?.take(180)
}

/** Only lyric content can score a result. A title, search rank or matching artist cannot confirm words. */
internal fun echoLyricEvidence(phrase: String, lines: List<String>): Int {
    val selected = lines.take(240).map { it.take(300) }
    val direct = wordRun(words(phrase), selected)
    if (direct > 0) return direct
    if (Build.VERSION.SDK_INT >= 29) {
        transliteratedWordRun(phrase, selected).takeIf { it > 0 }?.let { return it }
    }
    // The upstream fuzzy phonetic verifier is trained around Latin text. Keep the
    // exact/transliterated comparison for other scripts and for short phrases.
    val latin = phrase.all { it.isWhitespace() || it == '\'' || it in 'a'..'z' }
    return if (latin && EchoNative.available) EchoNative.lyricEvidence(phrase, selected.joinToString("\n").take(64_000)) else 0
}

@RequiresApi(29)
private fun transliteratedWordRun(phrase: String, selected: List<String>): Int {
    val transliterator = Transliterator.getInstance("Any-Latin; Latin-ASCII")
    return wordRun(words(transliterator.transliterate(phrase)), selected.map(transliterator::transliterate))
}

private fun wordRun(query: List<String>, lines: List<String>): Int {
    if (query.size < 5) return 0
    var best = 0
    // Include adjacent lines so a lyric phrase may span a verified line break.
    for (index in lines.indices) {
        val lyric = words(lines[index] + " " + lines.getOrElse(index + 1) { "" })
        for (from in query.indices) for (start in lyric.indices) {
            var count = 0
            while (from + count < query.size && start + count < lyric.size && query[from + count] == lyric[start + count])
                count++
            best = maxOf(best, count)
        }
    }
    return best.takeIf { it >= 5 && it * 5 >= query.size * 4 } ?: 0
}

internal fun uniqueEchoTracks(tracks: List<MusicTrack>): List<MusicTrack> = buildList {
    for (track in tracks) if (none { echoSameTrack(it, track) }) add(track)
}

internal fun echoSameTrack(a: MusicTrack, b: MusicTrack): Boolean = a.id == b.id ||
    (!isLocalRecording(a.id) && !isLocalRecording(b.id) &&
        a.durationMs > 0 && b.durationMs > 0 && RecordingIdentity.same(a, b, requireAlbum = true))
