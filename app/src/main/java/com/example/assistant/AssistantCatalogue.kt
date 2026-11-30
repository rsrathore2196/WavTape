package com.example.assistant

import com.example.data.model.MusicTrack
import com.example.data.remote.YouTubeMusicApiService
import com.example.data.remote.hasYouTubeAlbumCredits
import com.example.data.repository.CatalogNames
import com.example.data.repository.RecordingIdentity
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

internal fun matchingRecommendationSongs(query: CatalogueQuery, catalogue: List<MusicTrack>): List<MusicTrack> {
    val sample = MusicTrack("", query.title, query.artist, "", 0L, "", "")
    val wanted = RecordingIdentity.signature(sample)
    val matches = catalogue.filter { candidate ->
        val found = RecordingIdentity.signature(candidate)
        wanted.title.isNotBlank() && wanted.versions == found.versions && wanted.title == found.title &&
            found.artists.firstOrNull() in wanted.artists
    }
    val recordings = mutableListOf<MusicTrack>()
    for (track in matches) {
        if (recordings.none { RecordingIdentity.same(it, track, requireAlbum = true) }) recordings.add(track)
        if (recordings.size == 4) break
    }
    return recordings
}

internal object AssistantCatalogue {
    private val network = Semaphore(2)

    private suspend fun search(query: String, region: String, language: String): List<MusicTrack> =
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

    suspend fun recommendations(queries: List<CatalogueQuery>, region: String, language: String,
        searchBudgetMs: Long? = null,
        searchSongs: suspend (String, String, String) -> List<MusicTrack> = ::search): List<MusicTrack> {
        val batch = queries.take(12)
        val matches = arrayOfNulls<MusicTrack>(batch.size)
        suspend fun resolve() = coroutineScope {
            batch.mapIndexed { index, query -> async {
                val title = assistantSearchTerm(query.title, 130) ?: return@async
                val artist = assistantSearchTerm(query.artist, 110) ?: return@async
                matches[index] = matchingRecommendationSongs(query, searchSongs("$title $artist", region, language)).singleOrNull()
            } }.awaitAll()
        }
        if (searchBudgetMs == null) resolve() else withTimeoutOrNull(searchBudgetMs) { resolve() }
        return HomeRecommendationPolicy.originals(matches.filterNotNull().distinctBy(MusicTrack::id))
            .filter(HomeRecommendationPolicy::verified)
    }
}
