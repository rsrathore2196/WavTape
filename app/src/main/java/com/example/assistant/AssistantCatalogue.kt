package com.example.assistant

import com.example.data.model.MusicTrack
import com.example.data.remote.YouTubeMusicApiService
import com.example.data.remote.hasYouTubeAlbumCredits
import com.example.data.repository.CatalogNames
import com.example.recommendation.HomeRecommendationPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal fun trackQuery(track: MusicTrack) = CatalogueQuery(track.fullTitle.take(130),
    (track.primaryArtists.firstOrNull() ?: track.artist).take(110))

internal fun matchesQuery(a: CatalogueQuery, b: CatalogueQuery): Boolean =
    CatalogNames.same(a.title, b.title) && CatalogNames.same(a.artist, b.artist)

internal fun authorizesAssistantQueue(offered: List<CatalogueQuery>, selected: List<CatalogueQuery>): Boolean =
    offered.isNotEmpty() && offered.size == selected.size &&
        offered.all { expected -> selected.count { matchesQuery(it, expected) } == 1 } &&
        selected.all { approved -> offered.count { matchesQuery(it, approved) } == 1 }

internal fun publicAssistantRecording(track: MusicTrack) =
    HomeRecommendationPolicy.verified(track) && hasYouTubeAlbumCredits(track)

internal fun assistantSearchTerm(value: String, max: Int): String? {
    val text = value.trim()
    return text.takeIf { it.length in 1..max && it.any(Char::isLetterOrDigit) &&
        it.none { ch -> ch.isISOControl() || ch == '@' || ch == '\\' } &&
        !it.contains("://") && !it.contains(Regex("\\d{7,}")) }
}

internal fun decodeCatalogueQuery(row: JSONObject?): CatalogueQuery? {
    val title = assistantSearchTerm(row?.opt("song_name") as? String ?: return null, 130) ?: return null
    val artist = assistantSearchTerm(row.opt("artist_name") as? String ?: return null, 110) ?: return null
    return CatalogueQuery(title, artist)
}

internal fun decodeCatalogueQueries(rows: JSONArray?, max: Int): List<CatalogueQuery> =
    if (rows == null) emptyList() else (0 until minOf(rows.length(), max))
        .mapNotNull { decodeCatalogueQuery(rows.optJSONObject(it)) }
        .distinctBy { CatalogNames.normalize(it.title) to CatalogNames.normalize(it.artist) }

internal fun decodeMoodSearches(rows: JSONArray?): List<String> =
    if (rows == null) emptyList() else (0 until minOf(rows.length(), 4))
        .mapNotNull { assistantSearchTerm(rows.opt(it) as? String ?: "", 70) }.distinct()

internal object AssistantCatalogue {
    private val network = Semaphore(3)
    private val recommendationSearches = Semaphore(2)

    suspend fun search(query: String, region: String, language: String): List<MusicTrack> =
        network.withPermit {
            withTimeoutOrNull(4_500L) {
                try {
                    val page = YouTubeMusicApiService.searchSongsPage(query, useInnerTubeX = true,
                        countryCode = region, languageCode = language, transportTimeoutMs = 3_500L)
                    page.tracks.filter { it.id in page.catalogueSongIds }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
            }.orEmpty()
        }

    suspend fun match(song: AssistantCommand.Song, region: String, language: String): List<MusicTrack> {
        val title = assistantSearchTerm(song.title, 130) ?: return emptyList()
        val artist = song.artist?.let { assistantSearchTerm(it, 110) ?: return emptyList() }
        return matchingAssistantSongs(song, search(listOfNotNull(title, artist).joinToString(" "), region, language))
    }

    suspend fun resolveRequests(songs: List<AssistantCommand.Song>, region: String, language: String, background: Boolean = false): List<MusicTrack> =
        coroutineScope {
            songs.take(12).map { song -> async {
                if (background) recommendationSearches.withPermit { match(song, region, language).singleOrNull() }
                else match(song, region, language).singleOrNull()
            } }.awaitAll().filterNotNull().distinctBy(MusicTrack::id)
        }

    suspend fun recommendations(queries: List<CatalogueQuery>, region: String, language: String): List<MusicTrack> =
        HomeRecommendationPolicy.originals(resolveRequests(queries.map { AssistantCommand.Song(it.title, it.artist, false) },
            region, language, background = true)).filter(HomeRecommendationPolicy::verified)

    suspend fun mood(queries: List<String>, region: String, language: String): List<MusicTrack> {
        val results = coroutineScope { queries.take(4).map { query -> async { search(query, region, language) } }.awaitAll() }
        return HomeRecommendationPolicy.diversify(HomeRecommendationPolicy.originals(HomeRecommendationPolicy.interleave(results))
            .filter(HomeRecommendationPolicy::verified), 10)
    }
}
