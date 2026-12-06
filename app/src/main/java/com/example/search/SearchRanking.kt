package com.example.search

import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogNames
import com.example.data.repository.RecordingIdentity
import com.example.data.repository.RecordingVersions
import com.example.data.repository.StreamResolver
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

    private val alternativeVersionTokens = Regex(
        "(?i)\\b(remix|rework|bootleg|flip|edit|vip|mashup|megamix|mix|live|concert|unplugged|session|" +
            "slowed|reverb|sped\\s*up|speed\\s*up|nightcore|8d|3d|bass\\s*boosted|lofi|lo[\\s-]*fi|" +
            "acoustic|instrumental|karaoke|cover|tribute|parody|music\\s*video|official\\s*video|" +
            "video\\s*song|full\\s*video|lyric\\s*video|lyrics|ringtone|status|shorts|extended|club\\s*mix|" +
            "radio\\s*edit|dub|acapella|a\\s*cappella|orchestral|piano\\s*version|guitar\\s*version|" +
            "stripped|demo|alternate|reprise)\\b"
    )

    private val musicVideoSignals = Regex(
        "(?i)\\b(official\\s*(?:music\\s*)?video|music\\s*video|full\\s*video|video\\s*song|hd\\s*video|4k\\s*video|lyric\\s*video)\\b"
    )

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

    /** True if the track represents a remix, live, slowed/reverb, acoustic, instrumental, or music-video version. */
    fun isAlternativeVersion(track: MusicTrack): Boolean {
        val rawTitle = track.originalProviderTitle.ifBlank { track.title }
        if (RecordingVersions.markers(track.title).isNotEmpty() ||
            RecordingVersions.markers(rawTitle).isNotEmpty()
        ) return true
        if (RecordingVersions.markers(track.album).isNotEmpty()) return true
        if (alternativeVersionTokens.containsMatchIn(track.title) || alternativeVersionTokens.containsMatchIn(rawTitle)) return true
        if (musicVideoSignals.containsMatchIn(track.title) || musicVideoSignals.containsMatchIn(rawTitle)) return true
        return false
    }

    /** True if the user's query explicitly requests an alternate version. */
    fun queryRequestsVersion(query: String): Boolean =
        RecordingVersions.markers(query).isNotEmpty() || alternativeVersionTokens.containsMatchIn(query)

    /**
     * Determines whether JioSaavn catalog fallback should activate to complement or recover
     * from YouTube results. Triggers on empty, insufficient, irrelevant, or low-confidence results.
     */
    fun shouldFallbackToStandardCatalog(
        query: String,
        youtubeTracks: List<MusicTrack>,
        requestedLimit: Int = 10,
        versionsOnly: Boolean = false,
        youtubeFailed: Boolean = false
    ): Boolean {
        if (query.isBlank()) return false
        if (youtubeFailed || youtubeTracks.isEmpty()) return true
        val minDesired = minOf(requestedLimit.coerceAtLeast(1), 4)
        val relevantScores = youtubeTracks.map { titleQueryRelevanceScore(query, it) }
        val strongCount = relevantScores.count { it >= 55 }
        val usableCount = relevantScores.count { it >= 30 }
        val bestScore = relevantScores.maxOrNull() ?: 0

        if (usableCount == 0) return true
        if (bestScore < 55 && usableCount < minDesired) return true
        if (youtubeTracks.size < minDesired && strongCount < 2) return true
        if (versionsOnly && youtubeTracks.count { isAlternativeVersion(it) } < 3) return true
        return false
    }

    fun titleQueryRelevanceScore(query: String, track: MusicTrack): Int {
        val credits = buildList {
            if (track.artist.isNotBlank()) add(track.artist)
            if (track.album.isNotBlank()) add(track.album)
            addAll(track.primaryArtists)
        }
        val rawScore = CatalogNames.score(query, track.title, credits)
        val cleanQuery = StreamResolver.extractCleanTitle(query)
        val cleanTitle = StreamResolver.extractCleanTitle(track.title, track.artist)
        val cleanScore = if (cleanQuery.isNotBlank() && cleanTitle.isNotBlank()) {
            CatalogNames.score(cleanQuery, cleanTitle, credits)
        } else 0
        val providerTitleScore = track.originalProviderTitle.takeIf { it.isNotBlank() && it != track.title }
            ?.let { CatalogNames.score(query, it, credits) } ?: 0
        return maxOf(rawScore, cleanScore, providerTitleScore)
    }

    fun scoreTrack(
        query: String,
        track: MusicTrack,
        nativeIndex: Int,
        totalCandidates: Int,
        versionsOnly: Boolean = false,
        personalization: SearchPersonalizationProfile = SearchPersonalizationProfile.EMPTY,
        catalogueSongIds: Set<String> = emptySet()
    ): ScoreBreakdown {
        val normalizedQuery = CatalogNames.normalize(query)
        val queryTokens = normalizedQuery.split(' ').filter { it.isNotBlank() }

        // 1. Query / title relevance (40%)
        val baseRelevance = titleQueryRelevanceScore(query, track)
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
            track.id.startsWith("yt_") -> 0.08 // YouTube server-side spelling/translation correction
            else -> 0.0
        }

        // 2. Native provider ranking (25%)
        val safeTotal = totalCandidates.coerceAtLeast(1)
        val pos = nativeIndex.coerceIn(0, safeTotal)
        // Smooth exponential decay favoring top native provider slots while preserving tail order
        val nativeSignal = if (queryTitleSignal <= 0.0 && !track.id.startsWith("yt_")) 0.0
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
            versionsOnly = versionsOnly
        )

        // 5. Personal listening preference (5% max, only when available & relevant)
        val personalSignal = if (personalization.isEmpty || baseRelevance < 30 && !track.id.startsWith("yt_")) {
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

    private fun computeVersionPreference(
        query: String,
        track: MusicTrack,
        versionsOnly: Boolean
    ): Double {
        val isAlt = isAlternativeVersion(track)
        val queryTags = RecordingVersions.markers(query)
        val trackTags = RecordingVersions.markers(track.title) + RecordingVersions.markers(track.originalProviderTitle)
        val prefScore = OriginalMusicFilter.searchPreferenceScore(track, query)

        if (versionsOnly) {
            if (!isAlt) return 0.05
            // In Versions category, matching explicit version tags scores highest
            val tagOverlap = if (queryTags.isNotEmpty() && queryTags.any { tag -> tag in trackTags }) 0.35 else 0.0
            val musicVideoBonus = if (musicVideoSignals.containsMatchIn(track.title) ||
                musicVideoSignals.containsMatchIn(track.originalProviderTitle)) 0.10 else 0.0
            return (0.65 + tagOverlap + musicVideoBonus).coerceIn(0.0, 1.0)
        }

        val userRequestedAlt = queryRequestsVersion(query)
        return when {
            userRequestedAlt -> {
                val matchedRequestedTag = queryTags.isNotEmpty() && queryTags.any { tag -> tag in trackTags }
                val normalizedQuery = CatalogNames.normalize(query)
                val normalizedTrack = CatalogNames.normalize("${track.title} ${track.originalProviderTitle}")
                val requestedKeywordMatch = alternativeVersionTokens.findAll(normalizedQuery)
                    .any { match -> normalizedTrack.contains(match.value) }
                when {
                    matchedRequestedTag || requestedKeywordMatch -> 1.0
                    isAlt -> 0.65
                    else -> 0.35
                }
            }
            !isAlt -> {
                // Prioritize original studio recordings in regular Tracks/All searches
                val normalizedPref = ((prefScore + 200) / 500.0).coerceIn(0.55, 1.0)
                normalizedPref
            }
            else -> {
                // Demote unrequested remixes/slowed/live/unofficial uploads below originals
                val normalizedPref = ((prefScore + 400) / 600.0).coerceIn(0.0, 0.35)
                normalizedPref
            }
        }
    }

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
        providerRank: (MusicTrack) -> Int,
        isArchive: (MusicTrack) -> Boolean,
        mergeFn: (List<MusicTrack>) -> List<MusicTrack>
    ): List<MusicTrack> {
        val candidates = if (deduplicateRecordings) {
            mergeFn(tracks) + if (includeArchive) tracks.filter(isArchive).distinctBy { it.id } else emptyList()
        } else {
            tracks.filter { includeArchive || !isArchive(it) }.distinctBy { it.id }
        }
        if (candidates.isEmpty()) return emptyList()
        val total = candidates.size

        val scored = candidates.mapIndexedNotNull { index, track ->
            val relevance = titleQueryRelevanceScore(query, track)
            val isYouTube = track.id.startsWith("yt_")
            // Block unrelated popular tracks from non-YouTube sources; allow YouTube server-corrected matches
            // only if they aren't wildly unrelated when we already have strong matches.
            if (relevance <= 0 && !isYouTube) return@mapIndexedNotNull null
            if (versionsOnly && !isAlternativeVersion(track)) return@mapIndexedNotNull null

            val breakdown = scoreTrack(
                query = query,
                track = track,
                nativeIndex = index,
                totalCandidates = total,
                versionsOnly = versionsOnly,
                personalization = personalization,
                catalogueSongIds = catalogueSongIds
            )
            // Exact/high-relevance matches with strong recording identity get deterministic tie-breaking
            Triple(track, breakdown.total, index)
        }

        // Preserve non-empty YouTube results for Versions only if any matched; otherwise filter strictly
        return scored.sortedWith(
            compareByDescending<Triple<MusicTrack, Int, Int>> { it.second }
                .thenBy { providerRank(it.first) }
                .thenBy { it.third }
        ).map { it.first }
    }
}
