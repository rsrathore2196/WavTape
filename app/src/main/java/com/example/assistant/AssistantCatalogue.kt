package com.example.assistant

import com.example.data.model.MusicTrack
import com.example.data.remote.YouTubeMusicApiService
import com.example.data.remote.hasYouTubeAlbumCredits
import com.example.data.repository.CatalogNames
import com.example.data.repository.RecordingIdentity
import com.example.recommendation.HomeRecommendationPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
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

internal data class PulseCatalogueMatches(val tracks: List<MusicTrack>, val completed: Set<CatalogueQuery>)

internal object AssistantCatalogue {
    private val network = Semaphore(2)
    private val starterNetwork = Semaphore(2)

    private suspend fun search(query: String, region: String, language: String, starter: Boolean): List<MusicTrack> =
        (if (starter) starterNetwork else network).withPermit {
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

    private suspend fun resolve(query: CatalogueQuery, region: String, language: String,
        searchSongs: suspend (String, String, String) -> List<MusicTrack>): MusicTrack? {
        val title = assistantSearchTerm(query.title, 130) ?: return null
        val artist = assistantSearchTerm(query.artist, 110) ?: return null
        return matchingRecommendationSongs(query, searchSongs("$title $artist", region, language)).singleOrNull()
            ?.takeIf(HomeRecommendationPolicy::verified)
    }

    suspend fun firstRecommendation(queries: List<CatalogueQuery>, region: String, language: String,
        eligible: (MusicTrack) -> Boolean = { true },
        searchSongs: suspend (String, String, String) -> List<MusicTrack> = { query, country, locale ->
            search(query, country, locale, starter = true)
        }): MusicTrack? = coroutineScope {
        val batch = queries.take(3)
        val results = Channel<MusicTrack?>(batch.size)
        val jobs = batch.map { query -> launch { results.send(resolve(query, region, language, searchSongs)) } }
        try {
            repeat(batch.size) { results.receive()?.takeIf(eligible)?.let { return@coroutineScope it } }
            null
        } finally {
            jobs.forEach { it.cancel() }
            results.cancel()
        }
    }

    suspend fun recommendations(queries: List<CatalogueQuery>, region: String, language: String,
        searchBudgetMs: Long? = null,
        searchSongs: suspend (String, String, String) -> List<MusicTrack> = { query, country, locale ->
            search(query, country, locale, starter = false)
        }): List<MusicTrack> = HomeRecommendationPolicy.originals(
        resolveBatch(queries.take(12), region, language, searchBudgetMs, searchSongs).filterNotNull().distinctBy(MusicTrack::id))

    suspend fun pulseRecommendations(queries: List<CatalogueQuery>, region: String, language: String,
        searchBudgetMs: Long, searchSongs: suspend (String, String, String) -> List<MusicTrack> = { query, country, locale ->
            search(query, country, locale, starter = false)
        }): PulseCatalogueMatches {
        val batch = queries.take(12)
        val completed = BooleanArray(batch.size)
        val matches = resolveBatch(batch, region, language, searchBudgetMs, searchSongs) { completed[it] = true }
        val tracks = HomeRecommendationPolicy.originals(matches.filterNotNull().distinctBy(MusicTrack::id))
        return PulseCatalogueMatches(tracks, batch.filterIndexed { index, _ -> completed[index] }.toSet())
    }

    /** Interleave themes before acquiring the shared search slots so each has a chance to find a radio seed. */
    suspend fun homeRecommendations(groups: List<List<CatalogueQuery>>, region: String, language: String,
        searchBudgetMs: Long, searchSongs: suspend (String, String, String) -> List<MusicTrack> = { query, country, locale ->
            search(query, country, locale, starter = false)
        }): List<List<MusicTrack>> {
        val ordered = (0 until (groups.maxOfOrNull { it.size } ?: 0)).flatMap { rank ->
            groups.mapIndexedNotNull { group, queries -> queries.getOrNull(rank)?.let { group to it } }
        }
        val matches = resolveBatch(ordered.map { it.second }, region, language, searchBudgetMs, searchSongs)
        val resolved = List(groups.size) { mutableListOf<MusicTrack>() }
        matches.forEachIndexed { index, track -> track?.let { resolved[ordered[index].first].add(it) } }
        return resolved.map { HomeRecommendationPolicy.originals(it.distinctBy(MusicTrack::id)) }
    }

    private suspend fun resolveBatch(queries: List<CatalogueQuery>, region: String, language: String, searchBudgetMs: Long?,
        searchSongs: suspend (String, String, String) -> List<MusicTrack>,
        onResolved: (Int) -> Unit = {}
    ): Array<MusicTrack?> {
        val matches = arrayOfNulls<MusicTrack>(queries.size)
        suspend fun resolve() = coroutineScope {
            queries.mapIndexed { index, query -> async(start = CoroutineStart.UNDISPATCHED) {
                matches[index] = resolve(query, region, language, searchSongs)
                onResolved(index)
            } }.awaitAll()
        }
        if (searchBudgetMs == null) resolve() else withTimeoutOrNull(searchBudgetMs) { resolve() }
        return matches
    }
}
