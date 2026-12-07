package com.example.search

import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogNames
import com.example.data.repository.RecordingIdentity
import com.example.data.repository.StreamResolver
import java.util.Locale
import com.example.recommendation.OriginalMusicFilter
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Deterministic hybrid search ranker with explicit, normalized signal weights:
 * - 40% Query / title relevance
 * - 25% Native provider ranking
 * - 15% Artist & recording identity
 * - 15% Requested version preference
 * -  5% Personal listening preference (when available)
 *
 * Uses zero external or LLM calls. Exact matches, artist identity, and explicitly
 * requested versions always outrank popularity or personalization.
 */
object SearchRanking {
    private const val WEIGHT_QUERY_TITLE = 400.0
    private const val WEIGHT_NATIVE_PROVIDER = 250.0
    private const val WEIGHT_ARTIST_IDENTITY = 150.0
    private const val WEIGHT_VERSION_PREFERENCE = 150.0
    private const val WEIGHT_PERSONALIZATION = 50.0

    data class ScoreBreakdown(
        val queryTitle: Double,
        val nativeProvider: Double,
        val artistIdentity: Double,
        val versionPreference: Double,
        val personalization: Double
    ) {
        val total: Int
            get() = (queryTitle * WEIGHT_QUERY_TITLE +
                nativeProvider * WEIGHT_NATIVE_PROVIDER +
                artistIdentity * WEIGHT_ARTIST_IDENTITY +
                versionPreference * WEIGHT_VERSION_PREFERENCE +
                personalization * WEIGHT_PERSONALIZATION).roundToInt()
    }

    private fun queryIntent(query: String): SearchTrackVersions.LabeledTitle =
        SearchTrackVersions.parseQueryIntent(query)

    private fun recordingTitle(track: MusicTrack, query: String = ""): SearchTrackVersions.LabeledTitle =
        SearchTrackVersions.parseRecordingTitle(track.originalProviderTitle.ifBlank { track.title }, query)

    private fun versionTags(
        track: MusicTrack,
        title: SearchTrackVersions.LabeledTitle,
        catalogueSongIds: Set<String>,
        videoIds: Set<String>
    ): Set<String> = buildSet {
        addAll(title.tags)
        addAll(SearchTrackVersions.albumVersionTags(track.album))
        if ((track.source.equals("YouTube Music", true) || track.source.equals("YouTube", true)) &&
            track.id in videoIds && track.id !in catalogueSongIds
        ) add("video")
    }

    fun isAlternativeVersion(track: MusicTrack, query: String = ""): Boolean =
        SearchTrackVersions.isAlternativeVersion(track, query = query)

    fun queryRequestsVersion(query: String): Boolean = queryIntent(query).tags.isNotEmpty()

    fun shouldFallbackToStandardCatalog(
        query: String,
        youtubeTracks: List<MusicTrack>,
        requestedLimit: Int = 10,
        youtubeFailed: Boolean = false,
        catalogueSongIds: Set<String> = emptySet(),
        videoIds: Set<String> = emptySet()
    ): Boolean {
        if (query.isBlank()) return false
        val intent = queryIntent(query)
        val rawQuery = CatalogNames.normalize(query)
        val baseQuery = CatalogNames.normalize(intent.baseTitle)
        var best = 0
        var matches = 0
        for (track in youtubeTracks) {
            val title = recordingTitle(track, query)
            val relevance = relevance(query, intent, track, title)
            val tags = versionTags(track, title, catalogueSongIds, videoIds)
            val exactOfficialTitle = title.tags.isEmpty() && CatalogNames.same(query, track.fullTitle)
            if (relevance < 30 || (intent.tags.isNotEmpty() && tags.intersect(intent.tags).isEmpty() && !exactOfficialTitle)) continue
            val confidence = if (matchTier(rawQuery, baseQuery, track, title, relevance) == 3) 100 else relevance
            best = maxOf(best, confidence)
            matches++
        }
        // One failed request is recoverable when the other group has enough strong results.
        return matches < minOf(requestedLimit.coerceAtLeast(1), 3) || best < (if (youtubeFailed) 60 else 55)
    }

    fun titleQueryRelevanceScore(query: String, track: MusicTrack): Int =
        relevance(query, queryIntent(query), track, recordingTitle(track, query))

    private fun relevance(query: String, intent: SearchTrackVersions.LabeledTitle, track: MusicTrack, title: SearchTrackVersions.LabeledTitle): Int {
        val credits = listOf(track.artist, track.album) + track.primaryArtists
        val raw = CatalogNames.score(query, track.title, credits)
        if (raw == 100) return raw
        val clean = StreamResolver.extractCleanTitle(title.baseTitle, track.artist)
        val provider = track.originalProviderTitle.takeIf { it.isNotBlank() && it != track.title }
        return maxOf(raw, CatalogNames.score(intent.baseTitle.ifBlank { query }, clean, credits),
            provider?.let { CatalogNames.score(query, it, credits) } ?: 0)
    }

    private fun scoreTrack(
        query: String,
        normalizedQuery: String,
        queryTokens: List<String>,
        track: MusicTrack,
        nativeIndex: Int,
        versionsOnly: Boolean,
        personalization: SearchPersonalizationProfile,
        catalogueSongIds: Set<String>,
        baseRelevance: Int,
        requested: Set<String>,
        tags: Set<String>
    ): ScoreBreakdown {
        // 1. Query / title relevance (40%)
        val exactCleanTitle = CatalogNames.same(
            StreamResolver.extractCleanTitle(query),
            StreamResolver.extractCleanTitle(track.title, track.artist)
        )
        val queryTitleSignal = when {
            baseRelevance >= 100 -> 1.0
            exactCleanTitle -> 0.96
            baseRelevance >= 80 -> 0.86
            baseRelevance >= 60 -> 0.72
            baseRelevance >= 55 -> 0.64
            baseRelevance >= 40 -> 0.50
            baseRelevance >= 30 -> 0.36
            else -> 0.0
        }

        // 2. Native provider ranking (25%)
        val pos = nativeIndex.coerceAtLeast(0)
        // Smooth exponential decay favoring top native provider slots while preserving tail order
        val nativeSignal = if (queryTitleSignal <= 0.0 || nativeIndex == Int.MAX_VALUE) 0.0
        else exp(-pos * 0.14).coerceIn(0.05, 1.0)

        // 3. Artist & recording identity (15%)
        val artistSignal = computeArtistAndRecordingIdentity(
            normalizedQuery = normalizedQuery,
            queryTokens = queryTokens,
            track = track,
            catalogueSongIds = catalogueSongIds
        )

        // 4. Requested version preference (15%)
        val versionSignal = computeVersionPreference(
            query = query,
            track = track,
            versionsOnly = versionsOnly,
            requested = requested, tags = tags
        )

        // 5. Personal listening preference (5% max, only when available & relevant)
        val personalSignal = if (personalization.isEmpty || baseRelevance < 30) {
            0.0
        } else {
            computePersonalizationSignal(track, personalization)
        }

        return ScoreBreakdown(
            queryTitle = queryTitleSignal,
            nativeProvider = nativeSignal,
            artistIdentity = artistSignal,
            versionPreference = versionSignal,
            personalization = personalSignal
        )
    }

    private fun computeArtistAndRecordingIdentity(
        normalizedQuery: String,
        queryTokens: List<String>,
        track: MusicTrack,
        catalogueSongIds: Set<String>
    ): Double {
        var score = 0.0
        val artistCandidates = buildList {
            if (track.artist.isNotBlank() && !track.artist.equals("Unknown", true)) add(track.artist)
            addAll(track.primaryArtists.filter { it.isNotBlank() })
        }
        val normArtists = artistCandidates.map { CatalogNames.normalize(it) }.filter { it.isNotBlank() }

        // Artist alignment with query
        val exactArtistMatch = normArtists.any { it == normalizedQuery }
        val artistContainedInQuery = normArtists.any { artist ->
            artist.length >= 3 && " $normalizedQuery ".contains(" $artist ")
        }
        val queryTokensInArtist = queryTokens.isNotEmpty() && normArtists.any { artist ->
            val artistWords = artist.split(' ')
            queryTokens.any { token -> token.length >= 3 && artistWords.any { it == token || CatalogNames.spellingEquivalent(token, it) } }
        }
        score += when {
            exactArtistMatch -> 0.55
            artistContainedInQuery -> 0.45
            queryTokensInArtist -> 0.25
            normArtists.isNotEmpty() -> 0.12
            else -> 0.0
        }

        // Recording metadata & identity quality (ISRC, duration sanity, album, official catalog)
        if (!track.isrc.isNullOrBlank()) score += 0.15
        if (track.id in catalogueSongIds) score += 0.15
        if (track.durationMs in 45_000L..900_000L) score += 0.10
        else if (track.durationMs in 1L..29_999L) score -= 0.15
        if (track.album.isNotBlank() && !track.album.equals("Unknown", true) && !track.album.equals("Single", true)) {
            val albumScore = CatalogNames.score(normalizedQuery, track.album)
            score += if (albumScore >= 55) 0.15 else 0.05
        }
        return score.coerceIn(0.0, 1.0)
    }

    private fun computeVersionPreference(query: String, track: MusicTrack, versionsOnly: Boolean,
        requested: Set<String>, tags: Set<String>): Double = when {
        requested.any(tags::contains) -> 1.0
        requested.isNotEmpty() && tags.isNotEmpty() -> 0.35
        requested.isNotEmpty() -> 0.15
        versionsOnly && "video" in tags -> 0.75
        versionsOnly -> 0.65
        tags.isNotEmpty() -> 0.25
        else -> ((OriginalMusicFilter.searchPreferenceScore(track, query) + 200) / 500.0).coerceIn(0.55, 1.0)
    }

    internal fun matchTier(query: String, track: MusicTrack, relevance: Int): Int =
        matchTier(CatalogNames.normalize(query), CatalogNames.normalize(queryIntent(query).baseTitle), track, recordingTitle(track, query), relevance)

    private fun matchTier(rawQuery: String, baseQuery: String, track: MusicTrack, title: SearchTrackVersions.LabeledTitle, relevance: Int): Int {
        val raw = CatalogNames.normalize(track.fullTitle)
        val base = CatalogNames.normalize(title.baseTitle)
        fun exact(query: String, name: String) = name.isNotBlank() && (query == name ||
            (track.primaryArtists + track.artist).any { artist ->
                val credit = CatalogNames.normalize(artist)
                credit.isNotBlank() && (query == "$name $credit" || query == "$credit $name")
            })
        return when {
            exact(rawQuery, raw) || exact(baseQuery, base) -> 3
            relevance >= 80 -> 2
            relevance >= 55 -> 1
            else -> 0
        }
    }

    /** Deduplicate a batch strictly by provider identity while merging complete verified metadata. */
    internal fun deduplicateWithMerge(
        candidates: List<MusicTrack>,
        videoIds: Set<String> = emptySet(),
        catalogueSongIds: Set<String> = emptySet()
    ): List<MusicTrack> =
        SearchTrackVersions.mergeUniqueTracks(emptyList(), candidates, videoIds, catalogueSongIds)

    /** Keep displayed rows in place. Deduplicates strictly by provider identity. */
    internal fun appendUniqueTracks(
        existing: List<MusicTrack>,
        candidates: List<MusicTrack>,
        videoIds: Set<String> = emptySet(),
        catalogueSongIds: Set<String> = emptySet()
    ): List<MusicTrack> =
        SearchTrackVersions.appendUniqueTracks(existing, candidates, videoIds, catalogueSongIds)

    private fun computePersonalizationSignal(
        track: MusicTrack,
        profile: SearchPersonalizationProfile
    ): Double {
        var signal = 0.0
        if (track.id in profile.favoriteTrackIds) signal = maxOf(signal, 1.0)
        if (track.id in profile.recentTrackIds) signal = maxOf(signal, 0.75)

        val artistKeys = buildList {
            track.artist.split(",", "&", " feat. ", " ft. ").forEach { add(CatalogNames.normalize(it)) }
            track.primaryArtists.forEach { add(CatalogNames.normalize(it)) }
        }.filter { it.length >= 2 }

        for (artist in artistKeys) {
            profile.favoriteArtists[artist]?.let { signal = maxOf(signal, (it * 0.85).coerceAtMost(0.85)) }
            profile.recentArtists[artist]?.let { signal = maxOf(signal, (it * 0.65).coerceAtMost(0.65)) }
        }
        return signal.coerceIn(0.0, 1.0)
    }

    fun rankTracks(
        query: String,
        tracks: List<MusicTrack>,
        includeArchive: Boolean = false,
        deduplicateRecordings: Boolean = true,
        versionsOnly: Boolean = false,
        personalization: SearchPersonalizationProfile = SearchPersonalizationProfile.EMPTY,
        catalogueSongIds: Set<String> = emptySet(),
        nativePositions: Map<String, Int>? = null,
        videoIds: Set<String> = emptySet(),
        providerRank: (MusicTrack) -> Int,
        isArchive: (MusicTrack) -> Boolean
    ): List<MusicTrack> {
        val positions = nativePositions ?: tracks.withIndex().associate { it.value.id to it.index }
        val candidates = tracks.filter { track ->
            (includeArchive || !isArchive(track)) && !track.source.equals("LOCAL", true) &&
                !com.example.data.model.isLocalRecording(track.id) &&
                !track.audioUrl.contains("soundhelix", true) && !track.id.startsWith("xtreme_")
        }
        val intent = queryIntent(query)
        val rawQuery = CatalogNames.normalize(query)
        val baseQuery = CatalogNames.normalize(intent.baseTitle)
        val queryTokens = rawQuery.split(' ').filter { it.isNotBlank() }
        val requested = intent.tags
        data class Ranked(val track: MusicTrack, val tier: Int, val version: Int, val score: Int, val index: Int)
        val ranked = candidates.mapNotNull { track ->
            val title = recordingTitle(track, query)
            val relevance = relevance(query, intent, track, title)
            if (relevance <= 0) return@mapNotNull null
            val tags = versionTags(track, title, catalogueSongIds, videoIds)
            if (versionsOnly && tags.isEmpty()) return@mapNotNull null
            val position = if (nativePositions == null || searchTrackProvider(track.id, track.source) == "YOUTUBE_MUSIC")
                positions[track.id] ?: Int.MAX_VALUE else Int.MAX_VALUE
            val score = scoreTrack(query, rawQuery, queryTokens, track, position, versionsOnly,
                personalization, catalogueSongIds, relevance, requested, tags)
            val version = when {
                requested.any(tags::contains) -> 3
                tags.isEmpty() && rawQuery == CatalogNames.normalize(track.fullTitle) -> 2
                requested.isEmpty() && tags.isEmpty() -> 2
                else -> 0
            }
            Ranked(track, matchTier(rawQuery, baseQuery, track, title, relevance), version, score.total, position)
        }.sortedWith(compareByDescending<Ranked> { it.tier }
            .thenByDescending { it.version }.thenByDescending { it.score }
            .thenBy { providerRank(it.track) }.thenBy { it.index }.thenBy { it.track.id })
            .map { it.track }
        return if (deduplicateRecordings) deduplicateWithMerge(ranked, videoIds, catalogueSongIds)
            else ranked.distinctBy(MusicTrack::searchKey)
    }
}
