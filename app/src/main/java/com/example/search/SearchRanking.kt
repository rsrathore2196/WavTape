package com.example.search

import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogNames
import com.example.data.repository.RecordingIdentity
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

    private val explicitLabels = Regex(
        """(?i)\b(remix|rmx|rework|bootleg|mashup|slowed|reverb(?:ed)?|sped[ -]*up|nightcore|(?:8|16)d(?: audio)?|bass[ -]*boosted|acoustic|instrumental|karaoke|cover|unplugged|music video|official video|lyric video|live (?:at|in|from)|club mix|radio edit)\b"""
    )
    private val shortLabel = Regex("""(?i)^(live|mix|edit|concert|demo|extended|video)$""")
    private val decoratedLabel = Regex("""\(([^)]*)\)|\[([^]]*)\]|(?:\s[-–—|]\s)([^|]+)$""")
    private val trailingLabel = Regex(
        """(?i)\s+(remix|rmx|reworked|reverbed|reverb|slowed(?:\s*(?:\+|and)\s*reverb)?|sped[ -]*up|nightcore|(?:8|16)d(?: audio)?|acoustic(?: version)?|instrumental|karaoke|cover|unplugged|live(?: (?:at|in|from) .+)?|club mix|radio edit|bass boosted|(?:official |music |lyric )video)$"""
    )
    private val spaces = Regex("""\s+""")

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

    private fun labels(text: String): Set<String> = buildSet {
        decoratedLabel.findAll(text).forEach { match ->
            val tag = match.groupValues.drop(1).firstOrNull(String::isNotBlank)?.trim().orEmpty()
            if (shortLabel.matches(tag)) add(tag.lowercase(java.util.Locale.ROOT))
            explicitLabels.findAll(tag).forEach { add(canonicalLabel(it.value)) }
        }
        trailingLabel.find(text)?.value?.trim()?.takeIf { it.length < text.length }?.let { tag ->
            if (shortLabel.matches(tag)) add(tag.lowercase(java.util.Locale.ROOT))
            explicitLabels.findAll(tag).forEach { add(canonicalLabel(it.value)) }
        }
    }

    private fun canonicalLabel(label: String): String = when (val value = label.lowercase(java.util.Locale.ROOT)) {
        "8d audio" -> "8d"
        "16d audio" -> "16d"
        "reverbed" -> "reverb"
        "rmx" -> "remix"
        "official video", "music video", "lyric video" -> "video"
        else -> if (value.startsWith("live ")) "live" else value.replace('-', ' ')
    }

    private fun versionTags(track: MusicTrack, catalogueSongIds: Set<String>, videoIds: Set<String>): Set<String> {
        val fullTitle = track.originalProviderTitle.ifBlank { track.title }
        val tags = labels(fullTitle) + labels(track.title)
        // Structured audio/ISRC data outranks an ambiguous trailing word in an official title.
        val ambiguous = fullTitle.endsWith(" live", ignoreCase = true) &&
            decoratedLabel.findAll(fullTitle).none { it.value.contains("live", ignoreCase = true) }
        return (if (ambiguous && (track.id in catalogueSongIds || track.isrc.isNotBlank())) tags - "live" else tags) +
            if (track.id in videoIds && track.id !in catalogueSongIds) setOf("video") else emptySet()
    }

    fun isAlternativeVersion(track: MusicTrack): Boolean = versionTags(track, emptySet(), emptySet()).isNotEmpty()

    fun queryRequestsVersion(query: String): Boolean = labels(query).isNotEmpty()

    /**
     * Determines whether JioSaavn catalog fallback should activate to complement or recover
     * from YouTube results. Triggers on empty, insufficient, irrelevant, or low-confidence results.
     */
    fun shouldFallbackToStandardCatalog(
        query: String,
        youtubeTracks: List<MusicTrack>,
        requestedLimit: Int = 10,
        youtubeFailed: Boolean = false
    ): Boolean {
        if (query.isBlank()) return false
        if (youtubeFailed || youtubeTracks.isEmpty()) return true
        val minDesired = minOf(requestedLimit.coerceAtLeast(1), 3)
        val relevantScores = youtubeTracks.map { titleQueryRelevanceScore(query, it) }
        val usableCount = relevantScores.count { it >= 30 }
        val bestScore = relevantScores.maxOrNull() ?: 0

        if (usableCount == 0) return true
        if (bestScore < 55) return true
        if (usableCount < minDesired) return true
        return false
    }

    fun titleQueryRelevanceScore(query: String, track: MusicTrack): Int {
        val credits = buildList {
            if (track.artist.isNotBlank()) add(track.artist)
            if (track.album.isNotBlank()) add(track.album)
            addAll(track.primaryArtists)
        }
        val rawScore = CatalogNames.score(query, track.title, credits)
        val cleanQuery = if (queryRequestsVersion(query)) withoutVersion(query) else query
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
        versionsOnly: Boolean = false,
        personalization: SearchPersonalizationProfile = SearchPersonalizationProfile.EMPTY,
        catalogueSongIds: Set<String> = emptySet(),
        videoIds: Set<String> = emptySet(),
        relevance: Int = titleQueryRelevanceScore(query, track)
    ): ScoreBreakdown {
        val normalizedQuery = CatalogNames.normalize(query)
        val queryTokens = normalizedQuery.split(' ').filter { it.isNotBlank() }

        // 1. Query / title relevance (40%)
        val baseRelevance = relevance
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
            tags = versionTags(track, catalogueSongIds, videoIds)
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

    private fun computeVersionPreference(query: String, track: MusicTrack, versionsOnly: Boolean, tags: Set<String>): Double {
        val requested = labels(query)
        return when {
            requested.any(tags::contains) -> 1.0
            requested.isNotEmpty() && tags.isNotEmpty() -> 0.35
            requested.isNotEmpty() -> 0.15
            versionsOnly && "video" in tags -> 0.75
            versionsOnly -> 0.65
            tags.isNotEmpty() -> 0.25
            else -> ((OriginalMusicFilter.searchPreferenceScore(track, query) + 200) / 500.0).coerceIn(0.55, 1.0)
        }
    }

    private fun withoutVersion(value: String): String = value.replace(decoratedLabel) {
        if (labels(it.value).isNotEmpty()) " " else it.value
    }.replace(trailingLabel, "").replace(spaces, " ").trim()

    internal fun matchTier(query: String, track: MusicTrack, relevance: Int): Int {
        val wantsVersion = queryRequestsVersion(query)
        val q = CatalogNames.normalize(if (wantsVersion) withoutVersion(query) else query)
        val title = CatalogNames.normalize(if (wantsVersion || labels(track.fullTitle).isNotEmpty())
            withoutVersion(track.fullTitle) else track.fullTitle)
        val exact = title.isNotBlank() && (q == title || (track.primaryArtists + track.artist).any { artist ->
            val credit = CatalogNames.normalize(artist)
            credit.isNotBlank() && (q == "$title $credit" || q == "$credit $title")
        })
        return when {
            exact -> 3
            relevance >= 80 -> 2
            relevance >= 55 -> 1
            else -> 0
        }
    }

    /** Keep displayed rows in place and require recording evidence before merging provider IDs. */
    internal fun appendUniqueTracks(existing: List<MusicTrack>, candidates: List<MusicTrack>,
        videoIds: Set<String> = emptySet()): List<MusicTrack> {
        val ids = HashSet<Pair<String, String>>()
        val signatures = HashMap<String, MutableList<Pair<MusicTrack, RecordingIdentity.Signature>>>()
        fun identity(track: MusicTrack) = track.source.uppercase(java.util.Locale.ROOT) to track.id
        fun key(signature: RecordingIdentity.Signature) = signature.isrc ?: signature.title
        fun insert(track: MusicTrack, sig: RecordingIdentity.Signature) {
            ids.add(identity(track))
            signatures.getOrPut(key(sig), ::mutableListOf).add(track to sig)
            if (sig.isrc != null) signatures.getOrPut(sig.title, ::mutableListOf).add(track to sig)
        }
        existing.forEach { insert(it, RecordingIdentity.signature(it)) }
        return candidates.filter { track ->
            if (identity(track) in ids) return@filter false
            val sig = RecordingIdentity.signature(track)
            val versions = versionTags(track, emptySet(), videoIds)
            val bucket = signatures[key(sig)].orEmpty() + if (sig.isrc == null) emptyList() else signatures[sig.title].orEmpty()
            val duplicate = bucket.any { (previous, reference) ->
                val sameCode = reference.isrc != null && reference.isrc == sig.isrc
                (sameCode || identity(previous).first != identity(track).first) &&
                    versions == versionTags(previous, emptySet(), videoIds) &&
                    RecordingIdentity.same(reference, sig, requireDuration = !sameCode, requireAlbum = true)
            }
            if (!duplicate) insert(track, sig)
            !duplicate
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
        val requested = labels(query)
        data class Ranked(val track: MusicTrack, val tier: Int, val version: Int, val score: Int, val index: Int)
        val ranked = candidates.mapNotNull { track ->
            val relevance = titleQueryRelevanceScore(query, track)
            if (relevance <= 0) return@mapNotNull null
            val tags = versionTags(track, catalogueSongIds, videoIds)
            if (versionsOnly && tags.isEmpty()) return@mapNotNull null
            val position = positions[track.id] ?: Int.MAX_VALUE
            val score = scoreTrack(query, track, position, versionsOnly,
                personalization, catalogueSongIds, videoIds, relevance)
            val version = when {
                requested.any(tags::contains) -> 2
                requested.isEmpty() && tags.isEmpty() -> 2
                else -> 0
            }
            Ranked(track, matchTier(query, track, relevance), version, score.total, position)
        }.sortedWith(compareByDescending<Ranked> { it.tier }
            .thenByDescending { it.version }.thenByDescending { it.score }
            .thenBy { providerRank(it.track) }.thenBy { it.index }.thenBy { it.track.id })
            .map { it.track }
        return if (deduplicateRecordings) appendUniqueTracks(emptyList(), ranked, videoIds)
            else ranked.distinctBy { it.source to it.id }
    }
}
