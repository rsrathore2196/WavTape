package com.example.data.repository

import android.content.Context
import android.util.LruCache
import com.example.data.model.MusicTrack
import com.example.data.model.TrackArtistCredit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class VerifiedArtistRecord(
    val browseId: String,
    val canonicalName: String,
    val aliases: Set<String> = emptySet(),
    val image: String = ""
) {
    fun toCatalogArtist(fallbackImage: String = ""): CatalogArtist = CatalogArtist(
        id = browseId,
        name = canonicalName,
        aliases = aliases.toList(),
        image = image.ifBlank { fallbackImage },
        provider = CatalogProvider.YOUTUBE_MUSIC,
        verified = true
    )
}

/**
 * Unified canonical YouTube Music artist identity registry.
 *
 * - Stores ONLY verified YouTube Music artist identities (confirmed via MUSIC_PAGE_TYPE_ARTIST
 *   endpoints, dedicated artist profiles, or verified recording credits).
 * - Never treats a bare "UC" prefix alone as sufficient proof of artist authenticity.
 * - Never merges distinct verified artists that happen to share the same name (homonym-safe).
 * - Resolves shortened names, stage names, and aliases dynamically from verified provider records
 *   and recording credits without hardcoding artist-specific names or IDs.
 */
object CanonicalArtistIdentity {
    private const val PREFS_NAME = "canonical_artist_identity_v1"
    private const val PREFS_KEY_VERSION = "schema_version"
    private const val PREFS_KEY_RECORDS = "verified_records"
    private const val PREFS_KEY_REDIRECTS = "browse_id_redirects"
    // Schema v3 drops legacy unverified overlap-based redirects while preserving verified artist records.
    private const val CURRENT_VERSION = 3
    private const val MAX_PERSISTED_RECORDS = 512

    private val placeholderArtists = setOf(
        "", "unknown", "unknown artist", "various artists", "various", "none", "null", "n/a"
    )
    private val browseIdPattern = Regex("^UC[A-Za-z0-9_-]{14,62}$")
    private val channelUrlBrowseIdPattern = Regex("""/channel/(UC[A-Za-z0-9_-]{14,62})""")
    private val topicSuffixPattern = Regex("""\s*[-–—]\s*topic\s*$""", RegexOption.IGNORE_CASE)
    private val explicitImpersonatorPattern = Regex(
        """(?i)(?:\bfan\s*(?:page|club|account|channel)\b|\bfanpage\b|\bfanclub\b|\bunofficial\b|\bimpersonator\b|\bparody\b|\bwhatsapp\s*status\b|\blyric\s*videos?\b|\bkaraoke\b|\bringtones?\b)"""
    )
    private val ambiguousTrailingFanSuffixPattern = Regex(
        """(?i)^.+\S[\s\-–—|(\[]+(?:fans|edits?|editz|shorts|clips|status|lyrics|vlogs?|reactions?|fc|tribute)[\])]*$"""
    )
    private val explicitFeatureDelimiterPattern = Regex(
        """(?i)(?:\s*(?:;|\|)\s*|\s+(?:feat\.?|ft\.?|featuring|×)\s+)"""
    )
    private val flatTextCollabDelimiterPattern = Regex(
        """(?i)(?:\s*(?:;|\|)\s*|\s+(?:feat\.?|ft\.?|featuring|×)\s+|\s+x\s+)"""
    )
    private val commaTheEpithetPattern = Regex("""(?i)^[^,]+,\s+the\s+[^,]+$""")
    // Matches single-entity series band names like "Earth, Wind & Fire", "Blood, Sweat & Tears",
    // "Crosby, Stills, Nash & Young", "Peter, Paul and Mary", "Crosby, Stills & Nash".
    private val singleWordSeriesBandPattern = Regex(
        """(?i)^[\p{L}\p{N}'.-]+(?:,\s+[\p{L}\p{N}'.-]+)+\s*(?:&|\band\b)\s+(?:the\s+)?[\p{L}\p{N}'.-]+$"""
    )
    private val trailingAmpersandSplitPattern = Regex("""\s*(?:&|\band\b)\s*""", RegexOption.IGNORE_CASE)
    private val whitespaceAmpersandSplitPattern = Regex("""\s+&\s+""")
    private val bandGroupSidePrefixPattern = Regex(
        """(?i)^(?:the|his|her|its|their|our|my)\s+|^(?:sons|friends|co\.?|company|orchestra|band|choir|ensemble|quartet|trio|duo|quintet|boys|girls|sisters|brothers|singers|players|crew|gang|family|experience|project|collective|syndicate|machine|wailers|heartbreakers|pips|revolution|miracles|supremes|impressions|vandellas|attractions|breakers|bandits)\b"""
    )

    private val byBrowseId = ConcurrentHashMap<String, VerifiedArtistRecord>()
    private val browseIdRedirects = ConcurrentHashMap<String, String>()
    /** Maps normalized name/alias -> set of verified browseIds for diagnostics and ownership matching only (never auto-verifies credits). */
    private val nameToBrowseIds = ConcurrentHashMap<String, MutableSet<String>>()
    private val trackCredits = LruCache<String, List<TrackArtistCredit>>(2048)

    private val _updates = MutableStateFlow(0L)
    /** Monotonic revision incremented whenever verified artist identities, redirects, or track credits change. */
    val updates: StateFlow<Long> = _updates.asStateFlow()

    @Volatile
    private var hydrated = false
    private val persistenceLock = Any()

    private fun notifyUpdated() {
        _updates.value = _updates.value + 1L
    }

    fun isTopicArtistName(name: String): Boolean =
        topicSuffixPattern.containsMatchIn(name.trim())

    fun stripTopicSuffix(name: String): String =
        topicSuffixPattern.replace(name.trim(), "").trim()

    /**
     * Detects explicit fan-page, impersonator, and non-artist aggregator names.
     * When `providerVerified` is true (confirmed MUSIC_PAGE_TYPE_ARTIST or dedicated artist header),
     * ambiguous trailing words (e.g., "Fans", "Status", "Reactions", "Tribute", "FC") are NOT
     * rejected solely by name heuristics so legitimate artist/band names remain protected.
     */
    fun isSuspectedImpersonatorOrFanName(name: String, providerVerified: Boolean = false): Boolean {
        val cleaned = CatalogNames.clean(name).trim()
        if (cleaned.isBlank()) return false
        if (explicitImpersonatorPattern.containsMatchIn(cleaned)) return true
        if (providerVerified) return false
        return ambiguousTrailingFanSuffixPattern.matches(cleaned)
    }

    /**
     * Checks whether a name contains explicit feature/list delimiters (feat., ft., featuring, `;`, `|`, `×`)
     * separating multiple distinct artist names. Never triggers on bare commas, ampersands, conjunctions,
     * or single-entity band names.
     */
    fun hasExplicitMultiArtistFeatureDelimiter(name: String): Boolean {
        val cleaned = CatalogNames.clean(name).trim()
        if (cleaned.isBlank() || !explicitFeatureDelimiterPattern.containsMatchIn(cleaned)) return false
        val parts = cleaned.split(explicitFeatureDelimiterPattern)
            .map { it.trim().trim(',', ';', '|', '&') }
            .filter { it.isNotBlank() && !isPlaceholderName(it) }
        return parts.size > 1
    }

    private fun shouldSplitUnverifiedAmpersandPair(cleaned: String, ownerBrowseId: String = ""): Boolean {
        if (!whitespaceAmpersandSplitPattern.containsMatchIn(cleaned)) return false
        if (isRegisteredExactSingleArtistName(cleaned)) return false
        val parts = cleaned.split(whitespaceAmpersandSplitPattern)
            .map { it.trim() }
            .filter { it.isNotBlank() && !isPlaceholderName(it) }
        if (parts.size < 2) return false
        if (parts.any { bandGroupSidePrefixPattern.containsMatchIn(it) }) return false

        val canonicalOwnerId = if (isValidBrowseIdFormat(ownerBrowseId)) canonicalBrowseId(ownerBrowseId) else ""
        val owner = canonicalOwnerId.takeIf(String::isNotBlank)?.let { byBrowseId[it] }
        if (owner != null && CatalogNames.same(owner.canonicalName, cleaned)) return false
        if (owner != null && parts.any { part ->
                CatalogNames.same(part, owner.canonicalName) ||
                    owner.aliases.any { alias -> CatalogNames.same(part, alias) } ||
                    matchesCreditAlias(part, owner.canonicalName)
            }
        ) {
            return true
        }
        // If any side is already a verified individual artist in the registry while the combined name is not,
        // treat as a combined collaboration string rather than a single band.
        val hasKnownIndividualSegment = parts.any { part ->
            val norm = CatalogNames.normalize(part)
            val ids = synchronized(nameToBrowseIds) { nameToBrowseIds[norm]?.toSet().orEmpty() }
            ids.isNotEmpty()
        }
        if (hasKnownIndividualSegment) return true

        // Multi-word full names on every side (e.g. "Diljit Dosanjh & Hard Kaur") without band-group prefixes.
        return parts.all { part -> part.split(Regex("\\s+")).count { it.isNotBlank() } >= 2 }
    }

    /**
     * Identifies demonstrably malformed combined multi-artist display strings in flat/unstructured text
     * (e.g., "Diljit Dosanjh, Hard Kaur", "Diljit Dosanjh & Hard Kaur", "Artist A feat. Artist B")
     * while protecting registered verified single-entity artist/band names and common band patterns.
     */
    fun isMalformedCombinedArtistName(name: String): Boolean {
        val cleaned = CatalogNames.clean(name).trim()
        if (cleaned.isBlank()) return false
        // If this exact string is already registered as a verified single-entity artist, never treat it as combined.
        if (isRegisteredExactSingleArtistName(cleaned)) return false
        if (hasExplicitMultiArtistFeatureDelimiter(cleaned)) return true
        if (flatTextCollabDelimiterPattern.containsMatchIn(cleaned)) {
            val parts = cleaned.split(flatTextCollabDelimiterPattern)
                .map { it.trim() }
                .filter { it.isNotBlank() && !isPlaceholderName(it) }
            if (parts.size > 1 && parts.all { it.length >= 2 }) return true
        }
        if (',' in cleaned) {
            if (commaTheEpithetPattern.matches(cleaned)) return false
            if (singleWordSeriesBandPattern.matches(cleaned)) return false
            val parts = cleaned.split(',').map { it.trim() }.filter { !isPlaceholderName(it) }
            if (parts.size > 1) return true
        }
        return shouldSplitUnverifiedAmpersandPair(cleaned)
    }

    /**
     * Determines whether a verified structured credit (carrying a valid browseId) has concrete
     * evidence of being a malformed combined historical credit rather than a legitimate single
     * artist/band name that happens to contain punctuation.
     */
    fun isDemonstrablyMalformedVerifiedCredit(name: String, browseId: String): Boolean {
        val cleaned = CatalogNames.clean(name).trim()
        if (cleaned.isBlank()) return false
        if (hasExplicitMultiArtistFeatureDelimiter(cleaned)) return true

        val canonicalId = if (isValidBrowseIdFormat(browseId)) canonicalBrowseId(browseId) else ""
        val owner = canonicalId.takeIf(String::isNotBlank)?.let { byBrowseId[it] }
        // If this browseId's own verified canonical record matches this exact name, protect it intact.
        if (owner != null && CatalogNames.same(owner.canonicalName, cleaned)) return false

        val candidateParts = when {
            ',' in cleaned && !commaTheEpithetPattern.matches(cleaned) && !singleWordSeriesBandPattern.matches(cleaned) ->
                cleaned.split(',').map { it.trim() }.filter { !isPlaceholderName(it) }
            whitespaceAmpersandSplitPattern.containsMatchIn(cleaned) ->
                cleaned.split(whitespaceAmpersandSplitPattern).map { it.trim() }.filter { !isPlaceholderName(it) }
            else -> emptyList()
        }
        if (candidateParts.size < 2) return false

        // Evidence 1: The browseId's known canonical record is strictly one segment of the combined string
        // (e.g., UC_diljit owns "Diljit Dosanjh", while historical credit says "Diljit Dosanjh, Hard Kaur" or "Diljit Dosanjh & Hard Kaur").
        if (owner != null && candidateParts.any { part ->
                CatalogNames.same(part, owner.canonicalName) ||
                    owner.aliases.any { alias -> CatalogNames.same(part, alias) } ||
                    matchesCreditAlias(part, owner.canonicalName)
            }
        ) {
            return true
        }

        // Evidence 2: At least one segment independently maps to a DIFFERENT verified artist browseId.
        val hasDifferentKnownArtist = candidateParts.any { part ->
            val norm = CatalogNames.normalize(part)
            val ids = synchronized(nameToBrowseIds) {
                nameToBrowseIds[norm]?.map(::canonicalBrowseId)?.toSet().orEmpty()
            }
            ids.any { it.isNotBlank() && it != canonicalId }
        }
        return hasDifferentKnownArtist
    }

    internal fun isRegisteredVerifiedSingleArtistName(name: String): Boolean =
        isRegisteredExactSingleArtistName(name)

    private fun isRegisteredExactSingleArtistName(name: String): Boolean {
        val norm = CatalogNames.normalize(name)
        if (norm.isBlank() || norm in placeholderArtists) return false
        val ids = synchronized(nameToBrowseIds) {
            nameToBrowseIds[norm]?.map(::canonicalBrowseId)?.distinct().orEmpty()
        }
        return ids.any { id ->
            val rec = byBrowseId[id]
            rec != null && CatalogNames.same(rec.canonicalName, name)
        }
    }

    /**
     * Safely splits a malformed combined multi-artist string into individual artist names in order,
     * preserving registered single-entity artist and band names intact.
     */
    fun splitMalformedCombinedArtistNames(raw: String, ownerBrowseId: String = ""): List<String> {
        val cleaned = CatalogNames.clean(raw).trim()
        if (cleaned.isBlank() || isPlaceholderName(cleaned)) return emptyList()
        if (isRegisteredExactSingleArtistName(cleaned)) return listOf(cleaned)
        val hasExplicitCollab = flatTextCollabDelimiterPattern.containsMatchIn(cleaned)
        val hasSplitAmpersand = shouldSplitUnverifiedAmpersandPair(cleaned, ownerBrowseId)
        if (!hasExplicitCollab && ',' !in cleaned && !hasSplitAmpersand) {
            return listOf(cleaned)
        }
        if (!hasExplicitCollab && !hasSplitAmpersand &&
            (commaTheEpithetPattern.matches(cleaned) || singleWordSeriesBandPattern.matches(cleaned))
        ) {
            return listOf(cleaned)
        }
        val primaryParts = if (hasExplicitCollab) {
            cleaned.split(flatTextCollabDelimiterPattern)
        } else {
            listOf(cleaned)
        }
        val results = mutableListOf<String>()
        for (segment in primaryParts) {
            val trimmed = segment.trim().trim(',', ';', '|', '&')
            if (trimmed.isBlank() || isPlaceholderName(trimmed)) continue
            if (isRegisteredExactSingleArtistName(trimmed)) {
                results.add(trimmed)
                continue
            }
            if (',' in trimmed && !commaTheEpithetPattern.matches(trimmed) && !singleWordSeriesBandPattern.matches(trimmed)) {
                val commaParts = trimmed.split(',').map { it.trim() }.filter { !isPlaceholderName(it) }
                for ((idx, part) in commaParts.withIndex()) {
                    if (idx == commaParts.lastIndex && trailingAmpersandSplitPattern.containsMatchIn(part) &&
                        !isRegisteredExactSingleArtistName(part)
                    ) {
                        val ampParts = part.split(trailingAmpersandSplitPattern)
                            .map { it.trim() }
                            .filter { !isPlaceholderName(it) }
                        if (ampParts.size > 1 && commaParts.size >= 2) {
                            results.addAll(ampParts)
                        } else {
                            results.add(part)
                        }
                    } else {
                        results.add(part)
                    }
                }
            } else if (shouldSplitUnverifiedAmpersandPair(trimmed, ownerBrowseId)) {
                trimmed.split(whitespaceAmpersandSplitPattern)
                    .map { it.trim() }
                    .filter { !isPlaceholderName(it) }
                    .forEach(results::add)
            } else {
                results.add(trimmed)
            }
        }
        return results
            .map { CatalogNames.clean(it).trim() }
            .filter { !isPlaceholderName(it) }
            .distinctBy(CatalogNames::normalize)
            .ifEmpty { listOf(cleaned) }
    }

    fun isValidBrowseIdFormat(id: String): Boolean =
        id.isNotBlank() && browseIdPattern.matches(id.trim())

    fun canonicalBrowseId(browseId: String): String {
        var current = browseId.trim()
        if (!isValidBrowseIdFormat(current)) return current
        val visited = HashSet<String>(6)
        while (visited.add(current) && visited.size <= 6) {
            val next = browseIdRedirects[current] ?: break
            if (next == current || !isValidBrowseIdFormat(next) || next in visited) break
            current = next
        }
        return current
    }

    private fun wouldCreateCycle(alias: String, target: String): Boolean {
        if (alias == target) return true
        var current = target
        val visited = HashSet<String>(8)
        while (visited.add(current) && visited.size <= 8) {
            val next = browseIdRedirects[current] ?: return false
            if (next == alias) return true
            current = next
        }
        return false
    }

    fun registerAliasBrowseId(aliasBrowseId: String, targetBrowseId: String, context: Context? = null) {
        val alias = aliasBrowseId.trim()
        val target = canonicalBrowseId(targetBrowseId.trim())
        if (!isValidBrowseIdFormat(alias) || !isValidBrowseIdFormat(target) || alias == target) return
        if (wouldCreateCycle(alias, target)) return

        // Guard against contradictory cross-artist redirects when both IDs already have distinct verified names.
        val aliasRecord = byBrowseId[alias]
        val targetRecord = byBrowseId[target]
        if (aliasRecord != null && targetRecord != null) {
            val aliasClean = stripTopicSuffix(aliasRecord.canonicalName)
            val targetClean = stripTopicSuffix(targetRecord.canonicalName)
            if (!CatalogNames.same(aliasClean, targetClean) && !matchesCreditAlias(aliasClean, targetClean)) {
                return
            }
        }

        val previous = browseIdRedirects.put(alias, target)
        // Flatten any existing direct redirects that previously targeted `alias` to point to `target` safely.
        browseIdRedirects.entries.toList().forEach { (k, v) ->
            if (v == alias && k != target && !wouldCreateCycle(k, target)) {
                browseIdRedirects[k] = target
            }
        }
        val existingAlias = byBrowseId.remove(alias)
        if (existingAlias != null) {
            val aliasCleanName = stripTopicSuffix(existingAlias.canonicalName).ifBlank { existingAlias.canonicalName }
            if (!hasExplicitMultiArtistFeatureDelimiter(aliasCleanName) &&
                !isSuspectedImpersonatorOrFanName(aliasCleanName, providerVerified = true)
            ) {
                putInMemory(
                    browseId = target,
                    canonicalName = aliasCleanName,
                    aliases = existingAlias.aliases + existingAlias.canonicalName,
                    image = existingAlias.image
                )
            }
        }
        synchronized(nameToBrowseIds) {
            nameToBrowseIds.values.forEach { ids ->
                if (ids.remove(alias)) ids.add(target)
            }
        }
        if (previous != target || existingAlias != null) {
            notifyUpdated()
            if (context != null) persistAsync(context)
        }
    }

    /**
     * Revokes a previously persisted redirect when fresh provider evidence proves an artist browseId
     * is distinct from its former redirect target.
     */
    fun revokeRedirect(aliasBrowseId: String, context: Context? = null): Boolean {
        val alias = aliasBrowseId.trim()
        if (!isValidBrowseIdFormat(alias)) return false
        val removed = browseIdRedirects.remove(alias) ?: return false
        notifyUpdated()
        if (context != null) persistAsync(context)
        return removed.isNotBlank()
    }

    private fun extractProfileChannels(profile: CatalogArtistProfile): Set<String> = buildSet {
        val direct = profile.youtubeChannelId.trim()
        if (isValidBrowseIdFormat(direct)) add(direct)
        val urlChannel = channelUrlBrowseIdPattern.find(profile.youtubeChannelUrl)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (isValidBrowseIdFormat(urlChannel)) add(urlChannel)
    }

    /**
     * Revalidates previously persisted redirects against freshly fetched profiles: if two profiles
     * expose distinct official YouTube channel IDs that contradict an old redirect between them,
     * revoke the stale redirect safely.
     */
    fun revalidateDistinctProfiles(profiles: List<CatalogArtistProfile>, context: Context? = null) {
        if (profiles.size < 2) return
        var changed = false
        for (i in profiles.indices) {
            for (j in i + 1 until profiles.size) {
                val a = profiles[i]
                val b = profiles[j]
                val rawA = a.artist.id.trim()
                val rawB = b.artist.id.trim()
                if (!isValidBrowseIdFormat(rawA) || !isValidBrowseIdFormat(rawB) || rawA == rawB) continue
                val chA = extractProfileChannels(a)
                val chB = extractProfileChannels(b)
                if (chA.isEmpty() || chB.isEmpty()) continue
                val sharesChannel = chA.intersect(chB).isNotEmpty() || rawB in chA || rawA in chB
                if (!sharesChannel) {
                    if (browseIdRedirects[rawA] == rawB || canonicalBrowseId(rawA) == canonicalBrowseId(rawB)) {
                        if (browseIdRedirects.remove(rawA) != null) changed = true
                        if (browseIdRedirects.remove(rawB) != null) changed = true
                    }
                }
            }
        }
        if (changed) {
            notifyUpdated()
            if (context != null) persistAsync(context)
        }
    }

    /**
     * Reconciles confirmed duplicate YouTube Music artist profiles (for example, an official
     * artist profile and its auto-generated "- Topic" channel) using ONLY explicit provider
     * identity proof:
     * - Identical canonical browse ID
     * - Direct official YouTube channel / canonical channel URL association linking the profiles
     *   with compatible artist names
     *
     * Never merges on shared albums, shared songs, collaboration credits, similar names, artwork,
     * or Topic suffixes alone. Uses direct star-clustering around the official winner rather than
     * transitive union-find so unrelated profiles can never chain-merge.
     */
    fun reconcileDuplicateArtistProfiles(
        profiles: List<CatalogArtistProfile>,
        context: Context? = null
    ): Map<String, CatalogArtist> {
        if (profiles.size < 2) return emptyMap()
        revalidateDistinctProfiles(profiles, context)

        fun profileScore(profile: CatalogArtistProfile, index: Int): Int {
            var score = 0
            if (!isTopicArtistName(profile.artist.name)) score += 1000
            if (profile.isDedicatedArtistHeader) score += 300
            if (profile.subscriberCount.isNotBlank() || profile.monthlyListeners.isNotBlank()) score += 150
            if (profile.description.isNotBlank()) score += 40
            if (profile.artist.image.isNotBlank()) score += 25
            val albumCount = profile.releases.sumOf { it.albums.size }.coerceAtMost(20)
            score += albumCount * 10 + profile.songs.size.coerceAtMost(20) * 5
            score -= index // Preserve native ordering on exact ties
            return score
        }

        fun hasDirectProviderIdentityProof(a: CatalogArtistProfile, b: CatalogArtistProfile): Boolean {
            val rawA = a.artist.id.trim()
            val rawB = b.artist.id.trim()
            val idA = canonicalBrowseId(rawA)
            val idB = canonicalBrowseId(rawB)
            if (!isValidBrowseIdFormat(idA) || !isValidBrowseIdFormat(idB)) return false
            if (idA == idB) return true

            val nameA = stripTopicSuffix(a.artist.name)
            val nameB = stripTopicSuffix(b.artist.name)
            val namesCompatible = CatalogNames.same(nameA, nameB) || matchesCreditAlias(nameA, nameB)
            if (!namesCompatible) return false

            // Require explicit official channel or canonical URL redirect association ONLY.
            val chA = extractProfileChannels(a)
            val chB = extractProfileChannels(b)
            if (chA.intersect(chB).isNotEmpty()) return true
            if (rawB in chA || idB in chA) return true
            if (rawA in chB || idA in chB) return true

            return false
        }

        // Direct star-clustering in descending official-profile priority order (prevents transitive chaining).
        val rankedIndices = profiles.indices.sortedByDescending { idx -> profileScore(profiles[idx], idx) }
        val assigned = BooleanArray(profiles.size)
        val reconciled = LinkedHashMap<String, CatalogArtist>()

        for (winnerIdx in rankedIndices) {
            if (assigned[winnerIdx]) continue
            val winnerProfile = profiles[winnerIdx]
            val directMatches = mutableListOf(winnerIdx)
            for (otherIdx in rankedIndices) {
                if (otherIdx == winnerIdx || assigned[otherIdx]) continue
                if (hasDirectProviderIdentityProof(winnerProfile, profiles[otherIdx])) {
                    directMatches.add(otherIdx)
                }
            }
            if (directMatches.size < 2) continue
            directMatches.forEach { assigned[it] = true }

            val winnerCleanName = stripTopicSuffix(winnerProfile.artist.name).ifBlank { winnerProfile.artist.name }
            val bestImage = winnerProfile.artist.image.ifBlank {
                directMatches.firstNotNullOfOrNull { profiles[it].artist.image.takeIf(String::isNotBlank) }.orEmpty()
            }
            val collectedAliases = directMatches.flatMap { idx ->
                val p = profiles[idx]
                listOf(p.artist.name, stripTopicSuffix(p.artist.name)) + p.artist.aliases
            }.map { CatalogNames.clean(it).trim() }
                .filter {
                    !isPlaceholderName(it) && !isTopicArtistName(it) &&
                        !hasExplicitMultiArtistFeatureDelimiter(it) && !CatalogNames.same(it, winnerCleanName)
                }
                .distinctBy(CatalogNames::normalize)

            val winnerArtist = registerVerifiedArtist(
                winnerProfile.artist.copy(
                    id = canonicalBrowseId(winnerProfile.artist.id),
                    name = winnerCleanName,
                    aliases = collectedAliases,
                    image = bestImage,
                    provider = CatalogProvider.YOUTUBE_MUSIC,
                    verified = true
                ),
                extraAliases = collectedAliases,
                context = context,
                fromProfileHeader = true
            )

            for (idx in directMatches) {
                val member = profiles[idx]
                val memberRawId = member.artist.id.trim()
                val memberCanonicalId = canonicalBrowseId(memberRawId)
                if (memberCanonicalId != winnerArtist.id) {
                    registerAliasBrowseId(memberCanonicalId, winnerArtist.id, context)
                }
                if (memberRawId != winnerArtist.id) {
                    registerAliasBrowseId(memberRawId, winnerArtist.id, context)
                }
                reconciled[memberRawId] = winnerArtist
                reconciled[memberCanonicalId] = winnerArtist
            }
        }
        return reconciled
    }

    /**
     * Consolidates a list of artists by filtering out unverified or explicit impersonator
     * channels, resolving canonical browse ID redirects, and deduplicating by canonical browse ID
     * while preserving native ordering and preferring official non-Topic names and portraits.
     */
    fun consolidateArtists(artists: List<CatalogArtist>): List<CatalogArtist> {
        val merged = LinkedHashMap<String, CatalogArtist>()
        for (raw in artists) {
            if (!isVerifiedBrowseId(raw)) continue
            if (isSuspectedImpersonatorOrFanName(raw.name, providerVerified = true) ||
                isDemonstrablyMalformedVerifiedCredit(raw.name, raw.id)
            ) continue
            val canonical = canonicalize(raw)
            if (!isVerifiedBrowseId(canonical) ||
                isSuspectedImpersonatorOrFanName(canonical.name, providerVerified = true)
            ) continue
            val existing = merged[canonical.id]
            if (existing == null) {
                merged[canonical.id] = canonical
            } else {
                val chosenName = when {
                    isTopicArtistName(existing.name) && !isTopicArtistName(canonical.name) -> canonical.name
                    else -> existing.name
                }
                merged[canonical.id] = existing.copy(
                    name = chosenName,
                    image = existing.image.ifBlank { canonical.image },
                    aliases = (existing.aliases + canonical.aliases + existing.name + canonical.name)
                        .map { CatalogNames.clean(it).trim() }
                        .filter {
                            !isPlaceholderName(it) && !isTopicArtistName(it) &&
                                !hasExplicitMultiArtistFeatureDelimiter(it) && !CatalogNames.same(it, chosenName)
                        }
                        .distinctBy(CatalogNames::normalize)
                )
            }
        }
        return merged.values.toList()
    }

    /**
     * Checks valid YouTube Music artist channel browseId format.
     * Callers inspecting untrusted strings must ALSO require provider verification
     * (`artist.verified`, `credit.verified`, `MUSIC_PAGE_TYPE_ARTIST`, or `isRegisteredVerifiedBrowseId`).
     */
    fun isVerifiedBrowseId(id: String): Boolean = isValidBrowseIdFormat(id)

    /** Checks whether a raw browseId string has already been verified and registered in the canonical registry. */
    fun isRegisteredVerifiedBrowseId(id: String): Boolean {
        val canonical = canonicalBrowseId(id)
        return isValidBrowseIdFormat(canonical) && byBrowseId.containsKey(canonical)
    }

    /**
     * Strict authenticity check for a CatalogArtist: a "UC" prefix alone is NEVER sufficient.
     * Requires YOUTUBE_MUSIC provider, valid browseId format, AND explicit provider verification
     * (or an already-verified canonical registry entry). Protects legitimate single-entity artist
     * and band names while rejecting explicit impersonators and demonstrably malformed credits.
     */
    fun isVerifiedBrowseId(artist: CatalogArtist?): Boolean {
        if (artist == null) return false
        if (artist.provider != CatalogProvider.YOUTUBE_MUSIC) return false
        val id = canonicalBrowseId(artist.id)
        if (!isValidBrowseIdFormat(id)) return false
        val providerVerified = artist.verified || byBrowseId.containsKey(id)
        if (!providerVerified) return false
        val cleanName = CatalogNames.clean(artist.name).trim()
        if (isSuspectedImpersonatorOrFanName(cleanName, providerVerified = true)) return false
        if (isDemonstrablyMalformedVerifiedCredit(cleanName, id)) return false
        return true
    }

    fun hydrate(context: Context?) {
        val ctx = context?.applicationContext ?: return
        if (hydrated) return
        synchronized(persistenceLock) {
            if (hydrated) return
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val version = prefs.getInt(PREFS_KEY_VERSION, 0)
            if (version !in 1..CURRENT_VERSION) {
                prefs.edit().clear().putInt(PREFS_KEY_VERSION, CURRENT_VERSION).apply()
                hydrated = true
                return
            }
            var repaired = false
            // Drop legacy redirects persisted prior to v3 (created under older overlap heuristics);
            // keep all verified artist records intact and only hydrate v3+ provider-proven redirects.
            if (version >= CURRENT_VERSION) {
                val rawRedirects = prefs.getString(PREFS_KEY_REDIRECTS, null)
                if (!rawRedirects.isNullOrBlank()) {
                    runCatching {
                        val obj = JSONObject(rawRedirects)
                        val keys = obj.keys()
                        while (keys.hasNext()) {
                            val alias = keys.next().trim()
                            val target = obj.optString(alias).trim()
                            if (isValidBrowseIdFormat(alias) && isValidBrowseIdFormat(target) &&
                                alias != target && !wouldCreateCycle(alias, target)
                            ) {
                                browseIdRedirects[alias] = target
                            } else {
                                repaired = true
                            }
                        }
                    }
                }
            } else {
                repaired = true
            }
            val raw = prefs.getString(PREFS_KEY_RECORDS, null)
            if (!raw.isNullOrBlank()) {
                runCatching {
                    val array = JSONArray(raw)
                    for (i in 0 until array.length()) {
                        val obj = array.optJSONObject(i) ?: continue
                        val id = canonicalBrowseId(obj.optString("id"))
                        val rawName = CatalogNames.clean(obj.optString("name")).trim()
                        if (!isValidBrowseIdFormat(id) || isPlaceholderName(rawName)) continue
                        // Self-heal historical explicit impersonators or explicit multi-artist combined names
                        // while protecting legitimate band/artist names with commas or ampersands.
                        if (hasExplicitMultiArtistFeatureDelimiter(rawName) ||
                            isSuspectedImpersonatorOrFanName(rawName, providerVerified = true)
                        ) {
                            repaired = true
                            continue
                        }
                        val name = stripTopicSuffix(rawName).ifBlank { rawName }
                        if (name != rawName) repaired = true
                        val image = obj.optString("image").trim()
                        val aliases = mutableListOf<String>()
                        obj.optJSONArray("aliases")?.let { arr ->
                            for (j in 0 until arr.length()) {
                                val alias = CatalogNames.clean(arr.optString(j)).trim()
                                if (!isPlaceholderName(alias) && !hasExplicitMultiArtistFeatureDelimiter(alias) &&
                                    !isSuspectedImpersonatorOrFanName(alias, providerVerified = true) && !isTopicArtistName(alias)
                                ) {
                                    aliases.add(alias)
                                } else if (alias.isNotBlank()) {
                                    repaired = true
                                }
                            }
                        }
                        putInMemory(id, name, aliases, image)
                    }
                }
            }
            if (version < CURRENT_VERSION || repaired) {
                persistAsync(ctx)
            }
            hydrated = true
            notifyUpdated()
        }
    }

    fun byBrowseId(browseId: String): VerifiedArtistRecord? =
        canonicalBrowseId(browseId).takeIf(::isValidBrowseIdFormat)?.let { byBrowseId[it] }

    /**
     * Exact normalized name/alias lookup.
     * Homonym-safe: returns a record ONLY if exactly ONE verified YouTube Music artist
     * maps to this normalized name. Never merges genuinely different artists sharing a name.
     */
    fun byExactName(name: String): VerifiedArtistRecord? {
        val clean = CatalogNames.clean(name).trim()
        if (isPlaceholderName(clean) || isMalformedCombinedArtistName(clean) || isSuspectedImpersonatorOrFanName(clean)) {
            return null
        }
        val norm = CatalogNames.normalize(clean)
        if (norm.isBlank() || norm in placeholderArtists) return null
        val ids = synchronized(nameToBrowseIds) {
            nameToBrowseIds[norm]?.map(::canonicalBrowseId)?.distinct().orEmpty()
        }
        val singleId = ids.singleOrNull() ?: return null
        return byBrowseId[singleId]
    }

    fun register(
        browseId: String,
        canonicalName: String,
        aliases: Collection<String> = emptyList(),
        image: String = "",
        context: Context? = null,
        fromProfileHeader: Boolean = false
    ): VerifiedArtistRecord? {
        val cleanId = canonicalBrowseId(browseId)
        val rawClean = CatalogNames.clean(canonicalName).trim()
        if (!isValidBrowseIdFormat(cleanId) || isPlaceholderName(rawClean)) return null
        if (isSuspectedImpersonatorOrFanName(rawClean, providerVerified = true)) return null
        if (isDemonstrablyMalformedVerifiedCredit(rawClean, cleanId)) return null
        val cleanName = if (isTopicArtistName(rawClean)) {
            stripTopicSuffix(rawClean).ifBlank { rawClean }
        } else rawClean
        val safeAliases = aliases.map { CatalogNames.clean(it).trim() }.filter {
            !isPlaceholderName(it) && !hasExplicitMultiArtistFeatureDelimiter(it) &&
                !isSuspectedImpersonatorOrFanName(it, providerVerified = true) && !isTopicArtistName(it)
        }
        val previous = byBrowseId[cleanId]
        val record = putInMemory(cleanId, cleanName, safeAliases, image.trim(), fromProfileHeader = fromProfileHeader)
        if (previous != record) notifyUpdated()
        if (context != null) persistAsync(context)
        return record
    }

    fun registerVerifiedArtist(
        artist: CatalogArtist,
        extraAliases: Collection<String> = emptyList(),
        context: Context? = null,
        fromProfileHeader: Boolean = false
    ): CatalogArtist {
        if (!isVerifiedBrowseId(artist)) return artist
        val allAliases = (artist.aliases + extraAliases)
            .map { CatalogNames.clean(it).trim() }
            .filter {
                !isPlaceholderName(it) && !hasExplicitMultiArtistFeatureDelimiter(it) &&
                    !isSuspectedImpersonatorOrFanName(it, providerVerified = true) && !isTopicArtistName(it) &&
                    !CatalogNames.same(it, artist.name)
            }
            .distinctBy { CatalogNames.normalize(it) }
        val record = register(
            browseId = artist.id,
            canonicalName = artist.name,
            aliases = allAliases,
            image = artist.image,
            context = context,
            fromProfileHeader = fromProfileHeader
        ) ?: return artist
        return artist.copy(
            id = record.browseId,
            name = record.canonicalName,
            aliases = record.aliases.toList(),
            image = artist.image.ifBlank { record.image },
            provider = CatalogProvider.YOUTUBE_MUSIC,
            verified = true
        )
    }

    /**
     * Repairs structured artist credits:
     * - Preserves verified single-entity provider credits intact (including bands/multilingual names with punctuation).
     * - Splits demonstrably malformed combined credits (explicit feature markers, unverified flat lists,
     *   or historical single-ID credits combining a known artist with unlinked collaborators).
     * - Never shares one artist's browseId across collaborators and NEVER promotes unverified names
     *   using global name-only registry lookups without recording-specific evidence.
     */
    fun repairCredits(
        credits: List<TrackArtistCredit>,
        fallbackArtistText: String = "",
        fallbackPrimaryArtists: List<String> = emptyList()
    ): List<TrackArtistCredit> {
        val repaired = mutableListOf<TrackArtistCredit>()
        val seenKeys = LinkedHashSet<String>()

        fun emit(credit: TrackArtistCredit) {
            val clean = CatalogNames.clean(credit.name).trim()
            if (isPlaceholderName(clean)) return
            val canonicalId = if (credit.verified && isValidBrowseIdFormat(credit.browseId) &&
                !isSuspectedImpersonatorOrFanName(clean, providerVerified = true)
            ) {
                canonicalBrowseId(credit.browseId)
            } else ""
            val verified = credit.verified && isValidBrowseIdFormat(canonicalId)
            val key = if (verified) "id:$canonicalId" else "name:${CatalogNames.normalize(clean)}"
            if (!seenKeys.add(key)) return
            repaired.add(TrackArtistCredit(name = clean, browseId = if (verified) canonicalId else "", verified = verified))
        }

        for (credit in credits) {
            val cleanName = CatalogNames.clean(credit.name).trim()
            if (isPlaceholderName(cleanName)) continue
            val hasVerifiedId = credit.verified && isValidBrowseIdFormat(credit.browseId)
            val shouldSplit = if (hasVerifiedId) {
                isDemonstrablyMalformedVerifiedCredit(cleanName, credit.browseId)
            } else {
                isMalformedCombinedArtistName(cleanName)
            }
            if (!shouldSplit) {
                val canonicalId = if (hasVerifiedId) canonicalBrowseId(credit.browseId) else ""
                val resolvedRecord = canonicalId.takeIf(String::isNotBlank)?.let { byBrowseId[it] }
                val finalName = when {
                    resolvedRecord != null && !hasExplicitMultiArtistFeatureDelimiter(resolvedRecord.canonicalName) &&
                        (CatalogNames.same(cleanName, resolvedRecord.canonicalName) ||
                            matchesCreditAlias(cleanName, resolvedRecord.canonicalName)) -> resolvedRecord.canonicalName
                    else -> cleanName
                }
                if (canonicalId.isNotBlank()) {
                    emit(TrackArtistCredit(finalName, canonicalId, verified = true))
                } else {
                    // Never auto-verify unlinked credits via global name-only lookup.
                    emit(TrackArtistCredit(finalName, "", verified = false))
                }
            } else {
                // Demonstrably malformed combined string: split into individual artists and
                // NEVER share one artist's browseId across collaborators or auto-verify by name alone.
                val parts = splitMalformedCombinedArtistNames(cleanName, credit.browseId)
                val rawVerifiedId = if (hasVerifiedId) canonicalBrowseId(credit.browseId) else ""
                val ownerRecord = rawVerifiedId.takeIf(String::isNotBlank)?.let { byBrowseId[it] }
                    ?.takeUnless { hasExplicitMultiArtistFeatureDelimiter(it.canonicalName) }
                val matchedOwnerIndex = if (ownerRecord != null) {
                    parts.indexOfFirst { part ->
                        CatalogNames.same(part, ownerRecord.canonicalName) ||
                            ownerRecord.aliases.any { alias -> CatalogNames.same(part, alias) } ||
                            matchesCreditAlias(part, ownerRecord.canonicalName)
                    }
                } else -1

                parts.forEachIndexed { idx, part ->
                    if (idx == matchedOwnerIndex && ownerRecord != null) {
                        emit(TrackArtistCredit(ownerRecord.canonicalName, ownerRecord.browseId, verified = true))
                    } else {
                        emit(TrackArtistCredit(part, "", verified = false))
                    }
                }
            }
        }

        if (repaired.isEmpty()) {
            val seeds = fallbackPrimaryArtists
                .flatMap { splitMalformedCombinedArtistNames(it) }
                .ifEmpty { splitMalformedCombinedArtistNames(fallbackArtistText) }
            for (name in seeds) {
                emit(TrackArtistCredit(name, "", verified = false))
            }
        }
        return repaired
    }

    fun registerTrackCredits(trackId: String, credits: List<TrackArtistCredit>, context: Context? = null) {
        if (trackId.isBlank() || credits.isEmpty()) return
        var anyVerified = false
        val repaired = repairCredits(credits)
        val cleaned = repaired.mapNotNull { credit ->
            val name = CatalogNames.clean(credit.name).trim()
            if (isPlaceholderName(name)) return@mapNotNull null
            val canonicalId = if (credit.verified && isValidBrowseIdFormat(credit.browseId) &&
                !isSuspectedImpersonatorOrFanName(name, providerVerified = true) &&
                !isDemonstrablyMalformedVerifiedCredit(name, credit.browseId)
            ) {
                canonicalBrowseId(credit.browseId)
            } else ""
            val verified = credit.verified && isValidBrowseIdFormat(canonicalId)
            if (verified) {
                putInMemory(canonicalId, name, emptyList(), "")
                anyVerified = true
            }
            TrackArtistCredit(
                name = name,
                browseId = if (verified) canonicalId else "",
                verified = verified
            )
        }
        if (cleaned.isEmpty()) return
        val existing = trackCredits.get(trackId).orEmpty()
        val merged = mergeTrackArtistCredits(existing, cleaned)
        if (merged != existing) {
            trackCredits.put(trackId, merged)
            notifyUpdated()
        }
        if (anyVerified && context != null) persistAsync(context)
    }

    fun rememberTrackCredits(trackId: String, credits: List<TrackArtistCredit>, context: Context? = null) =
        registerTrackCredits(trackId, credits, context)

    fun creditsForTrack(trackId: String): List<TrackArtistCredit> =
        if (trackId.isBlank()) emptyList() else repairCredits(trackCredits.get(trackId).orEmpty())

    fun encodeTrackCredits(credits: List<TrackArtistCredit>, trackId: String = ""): String {
        val registered = if (trackId.isNotBlank()) creditsForTrack(trackId) else emptyList()
        val repairedInput = repairCredits(credits)
        val combined = when {
            repairedInput.isEmpty() -> registered
            registered.isEmpty() -> repairedInput
            repairedInput.any { it.verified } -> mergeTrackArtistCredits(repairedInput, registered)
            else -> mergeTrackArtistCredits(registered, repairedInput)
        }
        val array = JSONArray()
        val seenKeys = LinkedHashSet<String>()
        for (credit in combined) {
            val name = CatalogNames.clean(credit.name).trim()
            if (isPlaceholderName(name)) continue
            val canonicalId = if (credit.verified && isValidBrowseIdFormat(credit.browseId) &&
                !isDemonstrablyMalformedVerifiedCredit(name, credit.browseId)
            ) {
                canonicalBrowseId(credit.browseId)
            } else ""
            val verified = credit.verified && isValidBrowseIdFormat(canonicalId)
            val key = if (verified) "id:$canonicalId" else "name:${CatalogNames.normalize(name)}"
            if (!seenKeys.add(key)) continue
            array.put(
                JSONObject()
                    .put("name", name)
                    .put("browseId", canonicalId)
                    .put("verified", verified)
            )
        }
        return array.toString()
    }

    fun decodeTrackCredits(raw: String?, trackId: String = ""): List<TrackArtistCredit> {
        val trimmed = raw?.trim().orEmpty()
        val parsed = if (trimmed.isEmpty() || trimmed == "[]" || trimmed.equals("null", true)) {
            emptyList()
        } else {
            runCatching {
                val array = JSONArray(trimmed)
                buildList {
                    for (i in 0 until array.length()) {
                        val obj = array.optJSONObject(i) ?: continue
                        val rawName = obj.optString("name").ifBlank { obj.optString("n") }
                        val name = CatalogNames.clean(rawName).trim()
                        if (isPlaceholderName(name)) continue
                        val rawId = obj.optString("browseId").ifBlank { obj.optString("id") }.trim()
                        val canonicalId = if (isValidBrowseIdFormat(rawId)) canonicalBrowseId(rawId) else ""
                        val rawVerified = if (obj.has("verified")) obj.optBoolean("verified", false)
                            else obj.optBoolean("v", false)
                        val verified = rawVerified && isValidBrowseIdFormat(canonicalId)
                        add(TrackArtistCredit(name = name, browseId = if (verified) canonicalId else "", verified = verified))
                    }
                }
            }.getOrDefault(emptyList())
        }
        val repairedParsed = repairCredits(parsed)
        val registered = if (trackId.isNotBlank()) creditsForTrack(trackId) else emptyList()
        val merged = when {
            repairedParsed.isEmpty() -> registered
            registered.isEmpty() -> repairedParsed
            repairedParsed.any { it.verified } -> mergeTrackArtistCredits(repairedParsed, registered)
            else -> mergeTrackArtistCredits(registered, repairedParsed)
        }
        if (merged.isNotEmpty() && trackId.isNotBlank()) {
            registerTrackCredits(trackId, merged)
        }
        return merged
    }

    /**
     * Resolves and canonically encodes artist credits from potentially empty, blank, `"[]"`,
     * or invalid JSON strings by combining with an optional fallback JSON string and any
     * verified credits registered for `trackId`.
     */
    fun resolveEncodedTrackCredits(
        raw: String?,
        trackId: String = "",
        fallbackRaw: String? = null
    ): String {
        val primary = decodeTrackCredits(raw, trackId)
        val fallback = if (!fallbackRaw.isNullOrBlank()) decodeTrackCredits(fallbackRaw, trackId) else emptyList()
        val merged = when {
            primary.isEmpty() -> fallback
            fallback.isEmpty() -> primary
            primary.any { it.verified } -> mergeTrackArtistCredits(primary, fallback)
            else -> mergeTrackArtistCredits(fallback, primary)
        }
        if (merged.isNotEmpty() && trackId.isNotBlank()) {
            registerTrackCredits(trackId, merged)
        }
        return encodeTrackCredits(merged, trackId)
    }

    fun mergeTrackArtistCredits(
        primary: List<TrackArtistCredit>,
        secondary: List<TrackArtistCredit>
    ): List<TrackArtistCredit> {
        val cleanPrimary = repairCredits(primary)
        val cleanSecondary = repairCredits(secondary)
        if (cleanPrimary.isEmpty()) return cleanSecondary
        if (cleanSecondary.isEmpty()) return cleanPrimary
        val merged = LinkedHashMap<String, TrackArtistCredit>()
        val nameIndex = LinkedHashMap<String, String>()

        fun add(credit: TrackArtistCredit) {
            val name = CatalogNames.clean(credit.name).trim()
            if (isPlaceholderName(name)) return
            val canonicalId = if (credit.verified && isValidBrowseIdFormat(credit.browseId) &&
                !isDemonstrablyMalformedVerifiedCredit(name, credit.browseId)
            ) {
                canonicalBrowseId(credit.browseId)
            } else ""
            val verified = credit.verified && isValidBrowseIdFormat(canonicalId)
            val norm = CatalogNames.normalize(name)
            val key = if (verified) "id:$canonicalId" else "name:$norm"
            val normalizedCredit = TrackArtistCredit(
                name = name,
                browseId = if (verified) canonicalId else "",
                verified = verified
            )
            val existingByKey = merged[key]
            if (existingByKey != null) {
                val bestName = if (name.length > existingByKey.name.length &&
                    (CatalogNames.same(name, existingByKey.name) || matchesCreditAlias(existingByKey.name, name))
                ) name else existingByKey.name
                merged[key] = existingByKey.copy(name = bestName)
                nameIndex[norm] = key
                return
            }
            val existingNameKey = nameIndex[norm]
            if (existingNameKey != null) {
                val existing = merged[existingNameKey]
                if (existing != null) {
                    if (!existing.verified && verified) {
                        merged.remove(existingNameKey)
                        merged[key] = normalizedCredit
                        nameIndex[norm] = key
                    }
                    return
                }
            }
            // If incoming is verified and matches an existing unverified alias (e.g. shortened name -> full verified name), upgrade it.
            if (verified) {
                val aliasKey = merged.entries.firstOrNull { (_, existing) ->
                    !existing.verified && matchesCreditAlias(existing.name, name)
                }?.key
                if (aliasKey != null) {
                    merged.remove(aliasKey)
                    merged[key] = normalizedCredit
                    nameIndex[norm] = key
                    return
                }
            } else {
                // If incoming is unverified and an existing verified credit already covers it as an alias, keep the verified one.
                if (merged.values.any { it.verified && matchesCreditAlias(name, it.name) }) return
            }
            merged[key] = normalizedCredit
            nameIndex[norm] = key
        }

        cleanPrimary.forEach(::add)
        cleanSecondary.forEach(::add)
        return merged.values.toList()
    }

    /**
     * Resolves an artist into its canonical verified YouTube Music identity when recording-backed
     * or explicitly verified provider evidence exists:
     * 1. Verified browseId already present -> enrich with canonical record (protecting legitimate band names).
     * 2. Source recording (`sourceTrackId`) has verified track credits matching name or alias -> resolve directly.
     * 3. Otherwise strip any unverified/non-YouTube ID so callers never bind an unverified name
     *    to an unrelated artist solely via a global name-only registry match.
     */
    fun canonicalize(artist: CatalogArtist): CatalogArtist {
        val cleanName = CatalogNames.clean(artist.name).trim()
        // 1. Already verified YouTube Music browseId
        if (isVerifiedBrowseId(artist)) {
            val id = canonicalBrowseId(artist.id)
            val record = byBrowseId[id]
            val resolvedName = record?.canonicalName
                ?.takeIf { !isPlaceholderName(it) && !hasExplicitMultiArtistFeatureDelimiter(it) }
                ?: stripTopicSuffix(cleanName).ifBlank { cleanName }
            val mergedAliases = ((record?.aliases.orEmpty() + artist.aliases + cleanName)
                .map { CatalogNames.clean(it).trim() }
                .filter {
                    !isPlaceholderName(it) && !hasExplicitMultiArtistFeatureDelimiter(it) &&
                        !isTopicArtistName(it) && !CatalogNames.same(it, resolvedName)
                }
                .distinctBy { CatalogNames.normalize(it) })
            return artist.copy(
                id = id,
                name = resolvedName,
                aliases = mergedAliases,
                image = artist.image.ifBlank { record?.image.orEmpty() },
                provider = CatalogProvider.YOUTUBE_MUSIC,
                verified = true
            )
        }

        // Never allow explicit impersonators or malformed combined strings to bind to a single identity.
        if (isSuspectedImpersonatorOrFanName(cleanName, providerVerified = false) ||
            isMalformedCombinedArtistName(cleanName)
        ) {
            return artist.copy(
                id = "",
                name = cleanName,
                provider = CatalogProvider.YOUTUBE_MUSIC,
                verified = false
            )
        }

        // 2. Resolve ONLY from exact recording credits if sourceTrackId is known (recording-aware).
        if (artist.sourceTrackId.isNotBlank() && !isPlaceholderName(cleanName)) {
            val credits = creditsForTrack(artist.sourceTrackId).filter { it.verified && isValidBrowseIdFormat(it.browseId) }
            val matched = credits.firstOrNull { CatalogNames.same(cleanName, it.name) }
                ?: credits.singleOrNull { matchesCreditAlias(cleanName, it.name) }
            if (matched != null) {
                val canonicalId = canonicalBrowseId(matched.browseId)
                val record = byBrowseId[canonicalId]
                val resolvedName = record?.canonicalName
                    ?.takeIf { !isPlaceholderName(it) && !hasExplicitMultiArtistFeatureDelimiter(it) }
                    ?: matched.name
                return artist.copy(
                    id = canonicalId,
                    name = resolvedName,
                    aliases = (artist.aliases + cleanName + record?.aliases.orEmpty())
                        .filter { !isPlaceholderName(it) && !hasExplicitMultiArtistFeatureDelimiter(it) && !CatalogNames.same(it, resolvedName) }
                        .distinctBy { CatalogNames.normalize(it) },
                    image = artist.image.ifBlank { record?.image.orEmpty() },
                    provider = CatalogProvider.YOUTUBE_MUSIC,
                    verified = true
                )
            }
        }

        // 3. Unverified: clear any non-verified / non-YouTube ID; never auto-verify from name-only cache.
        return artist.copy(
            id = "",
            name = cleanName,
            provider = CatalogProvider.YOUTUBE_MUSIC,
            verified = false
        )
    }

    /**
     * Resolves a verified YouTube Music artist record from a collection of tracks
     * (for example, Home's Most Listened Artists or Listening Stats rows).
     * Returns a record ONLY when verified recording credits on those tracks unambiguously identify one artist.
     */
    fun resolveFromTracks(artistName: String, tracks: Collection<MusicTrack>): VerifiedArtistRecord? {
        if (isPlaceholderName(artistName) || hasExplicitMultiArtistFeatureDelimiter(artistName)) return null
        val matchedIds = LinkedHashSet<String>()
        var matchedCredit: TrackArtistCredit? = null
        for (track in tracks) {
            val credits = repairCredits(track.artistCredits.ifEmpty { creditsForTrack(track.id) })
                .filter { it.verified && isValidBrowseIdFormat(it.browseId) }
            val hit = credits.firstOrNull { CatalogNames.same(artistName, it.name) }
                ?: credits.singleOrNull { matchesCreditAlias(artistName, it.name) }
            if (hit != null) {
                matchedIds.add(canonicalBrowseId(hit.browseId))
                if (matchedCredit == null) matchedCredit = hit
            }
        }
        val singleId = matchedIds.singleOrNull()
        if (singleId != null) {
            val credit = matchedCredit!!
            return byBrowseId[singleId] ?: putInMemory(singleId, credit.name, listOf(artistName), "")
        }
        return null
    }

    /**
     * Dynamically determines whether a shortened/stage name and a canonical credited name refer to
     * the same artist (e.g. "Diljit" <-> "Diljit Dosanjh") without hardcoding any artist names.
     *
     * Never matches a single artist name against a combined multi-artist string
     * (e.g. "Diljit Dosanjh" must NEVER match "Diljit Dosanjh, Hard Kaur").
     */
    fun matchesCreditAlias(first: String, second: String): Boolean {
        val rawFirst = CatalogNames.clean(first).trim()
        val rawSecond = CatalogNames.clean(second).trim()
        val firstCombined = isMalformedCombinedArtistName(rawFirst)
        val secondCombined = isMalformedCombinedArtistName(rawSecond)
        if (firstCombined != secondCombined) return false
        if (firstCombined || secondCombined) return false
        val a = CatalogNames.normalize(stripTopicSuffix(rawFirst))
        val b = CatalogNames.normalize(stripTopicSuffix(rawSecond))
        if (a.isBlank() || b.isBlank()) return false
        if (a == b) return true
        val tokensA = a.split(' ').filter(String::isNotBlank)
        val tokensB = b.split(' ').filter(String::isNotBlank)
        if (tokensA.isEmpty() || tokensB.isEmpty()) return false
        val (shorter, longer) = if (tokensA.size <= tokensB.size) tokensA to tokensB else tokensB to tokensA
        if (shorter.size >= longer.size) return false
        // Require a meaningful lead token (>= 4 chars, or >= 2 tokens) to avoid ambiguous initials/short words.
        val joinedShort = shorter.joinToString(" ")
        if (shorter.size == 1 && joinedShort.length < 4) return false
        // Leading full-token prefix match (e.g. ["diljit"] is prefix of ["diljit", "dosanjh"]).
        val prefixMatch = shorter.indices.all { idx -> longer[idx] == shorter[idx] }
        if (prefixMatch) return true
        // Also handle spaced/unspaced variants (e.g. "AP Dhillon" vs "APDhillon")
        val compactShort = shorter.joinToString("")
        val compactLong = longer.joinToString("")
        return compactShort.length >= 4 && compactLong == compactShort
    }

    private fun isPlaceholderName(name: String): Boolean =
        CatalogNames.normalize(name) in placeholderArtists

    private fun putInMemory(
        browseId: String,
        canonicalName: String,
        aliases: Collection<String>,
        image: String,
        fromProfileHeader: Boolean = false
    ): VerifiedArtistRecord {
        val canonicalId = canonicalBrowseId(browseId)
        val existing = byBrowseId[canonicalId]
        val chosenName = chooseCanonicalName(existing?.canonicalName, canonicalName, fromProfileHeader)
        // If an older record had a demonstrably malformed canonicalName, purge it from nameToBrowseIds.
        if (existing != null && hasExplicitMultiArtistFeatureDelimiter(existing.canonicalName) &&
            !CatalogNames.same(existing.canonicalName, chosenName)
        ) {
            removeNameIndex(existing.canonicalName, canonicalId)
        }
        val mergedAliases = LinkedHashSet<String>().apply {
            existing?.aliases?.forEach {
                if (!isPlaceholderName(it) && !hasExplicitMultiArtistFeatureDelimiter(it) && !isTopicArtistName(it)) add(it)
            }
            if (existing != null && !CatalogNames.same(existing.canonicalName, chosenName) &&
                !hasExplicitMultiArtistFeatureDelimiter(existing.canonicalName) && !isTopicArtistName(existing.canonicalName)
            ) {
                add(existing.canonicalName)
            }
            if (!CatalogNames.same(canonicalName, chosenName) &&
                !hasExplicitMultiArtistFeatureDelimiter(canonicalName) && !isTopicArtistName(canonicalName)
            ) {
                add(canonicalName)
            }
            aliases.forEach { raw ->
                val clean = CatalogNames.clean(raw).trim()
                if (!isPlaceholderName(clean) && !hasExplicitMultiArtistFeatureDelimiter(clean) &&
                    !isSuspectedImpersonatorOrFanName(clean, providerVerified = true) && !isTopicArtistName(clean) &&
                    !CatalogNames.same(clean, chosenName)
                ) {
                    add(clean)
                }
            }
        }
        val chosenImage = image.ifBlank { existing?.image.orEmpty() }
        val record = VerifiedArtistRecord(
            browseId = canonicalId,
            canonicalName = chosenName,
            aliases = mergedAliases,
            image = chosenImage
        )
        byBrowseId[canonicalId] = record
        indexName(chosenName, canonicalId)
        mergedAliases.forEach { indexName(it, canonicalId) }
        return record
    }

    private fun chooseCanonicalName(
        existing: String?,
        incoming: String,
        fromProfileHeader: Boolean = false
    ): String {
        if (existing.isNullOrBlank() || isPlaceholderName(existing)) return incoming
        if (isPlaceholderName(incoming)) return existing
        if (hasExplicitMultiArtistFeatureDelimiter(existing) && !hasExplicitMultiArtistFeatureDelimiter(incoming)) return incoming
        if (!hasExplicitMultiArtistFeatureDelimiter(existing) && hasExplicitMultiArtistFeatureDelimiter(incoming)) return existing
        if (isTopicArtistName(existing) && !isTopicArtistName(incoming)) return incoming
        if (!isTopicArtistName(existing) && isTopicArtistName(incoming)) return existing
        if (CatalogNames.same(existing, incoming)) {
            return if (incoming.any(Char::isUpperCase) && !existing.any(Char::isUpperCase)) incoming else existing
        }
        // If one is a shortened alias of the other, prefer the full canonical name.
        if (matchesCreditAlias(existing, incoming)) {
            return if (incoming.length > existing.length) incoming else existing
        }
        return if (fromProfileHeader) incoming else existing
    }

    private fun indexName(name: String, browseId: String) {
        if (hasExplicitMultiArtistFeatureDelimiter(name) || isSuspectedImpersonatorOrFanName(name, providerVerified = true)) return
        val norm = CatalogNames.normalize(name)
        if (norm.isBlank() || norm in placeholderArtists) return
        synchronized(nameToBrowseIds) {
            nameToBrowseIds.getOrPut(norm) { LinkedHashSet() }.add(canonicalBrowseId(browseId))
        }
    }

    private fun removeNameIndex(name: String, browseId: String) {
        val norm = CatalogNames.normalize(name)
        if (norm.isBlank()) return
        synchronized(nameToBrowseIds) {
            nameToBrowseIds[norm]?.remove(canonicalBrowseId(browseId))
            if (nameToBrowseIds[norm]?.isEmpty() == true) nameToBrowseIds.remove(norm)
        }
    }

    internal fun clearForTests() {
        synchronized(persistenceLock) {
            byBrowseId.clear()
            browseIdRedirects.clear()
            synchronized(nameToBrowseIds) { nameToBrowseIds.clear() }
            trackCredits.evictAll()
            hydrated = false
            notifyUpdated()
        }
    }

    private fun persistAsync(context: Context) {
        val app = context.applicationContext
        val snapshot = byBrowseId.values
            .filter {
                !hasExplicitMultiArtistFeatureDelimiter(it.canonicalName) &&
                    !isSuspectedImpersonatorOrFanName(it.canonicalName, providerVerified = true)
            }
            .takeLast(MAX_PERSISTED_RECORDS)
        val array = JSONArray()
        for (record in snapshot) {
            array.put(
                JSONObject()
                    .put("id", record.browseId)
                    .put("name", record.canonicalName)
                    .put("image", record.image)
                    .put("aliases", JSONArray(record.aliases.toList()))
            )
        }
        val redirectsObj = JSONObject()
        browseIdRedirects.entries.toList().takeLast(MAX_PERSISTED_RECORDS).forEach { (alias, target) ->
            redirectsObj.put(alias, target)
        }
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(PREFS_KEY_VERSION, CURRENT_VERSION)
            .putString(PREFS_KEY_RECORDS, array.toString())
            .putString(PREFS_KEY_REDIRECTS, redirectsObj.toString())
            .apply()
    }
}

/**
 * Merges duplicate representations of the same recording by preferring complete, verified metadata
 * over incomplete or "Unknown" artist placeholders.
 *
 * Strictly isolates recording-identity-specific fields (`id`, `source`, `audioUrl`, `bitrateKbps`,
 * `qualityBadge`, `isLossless`, `isLiked`, `isCached`) when merging distinct provider IDs
 * (`existing.id != incoming.id`), enriching only safe descriptive metadata.
 */
object TrackMetadataMerger {
    private val placeholderArtists = setOf(
        "", "unknown", "unknown artist", "various artists", "various", "none", "null"
    )
    private val placeholderAlbums = setOf(
        "", "unknown", "single", "youtube music", "youtube playlist", "online stream", "unknown album"
    )

    fun isUnknownArtist(value: String): Boolean =
        CatalogNames.normalize(value) in placeholderArtists

    private fun isPlaceholderAlbum(value: String): Boolean =
        value.trim().lowercase(Locale.ROOT) in placeholderAlbums

    fun merge(existing: MusicTrack, incoming: MusicTrack): MusicTrack {
        val registered = CanonicalArtistIdentity.creditsForTrack(existing.id)
        val mergedCredits = CanonicalArtistIdentity.mergeTrackArtistCredits(
            CanonicalArtistIdentity.mergeTrackArtistCredits(
                CanonicalArtistIdentity.repairCredits(existing.artistCredits),
                CanonicalArtistIdentity.repairCredits(incoming.artistCredits)
            ),
            registered
        )

        val chosenArtist = pickBetterArtist(existing, incoming, mergedCredits)
        val chosenPrimary = pickBetterPrimaryArtists(existing.primaryArtists, incoming.primaryArtists, mergedCredits)
        val chosenSingers = pickBetterSingers(existing.singers, incoming.singers, chosenArtist)
        val chosenAlbum = when {
            !isPlaceholderAlbum(existing.album) && isPlaceholderAlbum(incoming.album) -> existing.album
            isPlaceholderAlbum(existing.album) && !isPlaceholderAlbum(incoming.album) -> incoming.album
            else -> if (incoming.album.length > existing.album.length) incoming.album else existing.album
        }
        val chosenCover = pickBetterCover(existing.coverUrl, incoming.coverUrl)
        val chosenDuration = when {
            existing.durationMs > 0L && incoming.durationMs <= 0L -> existing.durationMs
            existing.durationMs <= 0L && incoming.durationMs > 0L -> incoming.durationMs
            else -> existing.durationMs
        }
        val chosenTitle = when {
            existing.title.isBlank() -> incoming.title
            incoming.title.isBlank() -> existing.title
            else -> existing.title
        }
        val chosenOriginalTitle = existing.originalProviderTitle.ifBlank { incoming.originalProviderTitle }
        val sameIdentity = existing.id == incoming.id

        return existing.copy(
            title = chosenTitle,
            artist = chosenArtist,
            album = chosenAlbum,
            durationMs = chosenDuration,
            coverUrl = chosenCover,
            audioUrl = if (sameIdentity) existing.audioUrl.ifBlank { incoming.audioUrl } else existing.audioUrl,
            bitrateKbps = if (sameIdentity) maxOf(existing.bitrateKbps, incoming.bitrateKbps) else existing.bitrateKbps,
            qualityBadge = if (sameIdentity) existing.qualityBadge.ifBlank { incoming.qualityBadge } else existing.qualityBadge,
            genre = if (existing.genre.equals("Unknown", true) || existing.genre.isBlank()) incoming.genre else existing.genre,
            isLiked = if (sameIdentity) existing.isLiked || incoming.isLiked else existing.isLiked,
            isCached = if (sameIdentity) existing.isCached || incoming.isCached else existing.isCached,
            singers = chosenSingers,
            writer = existing.writer.ifBlank { incoming.writer },
            language = if (existing.language.equals("Unknown", true) || existing.language.isBlank()) incoming.language else existing.language,
            year = existing.year.ifBlank { incoming.year },
            isrc = existing.isrc.ifBlank { incoming.isrc },
            isLossless = if (sameIdentity) existing.isLossless || incoming.isLossless else existing.isLossless,
            motionArtworkUrl = existing.motionArtworkUrl ?: incoming.motionArtworkUrl,
            primaryArtists = chosenPrimary,
            originalProviderTitle = chosenOriginalTitle,
            artistCredits = mergedCredits
        )
    }

    private fun pickBetterArtist(
        existing: MusicTrack,
        incoming: MusicTrack,
        mergedCredits: List<TrackArtistCredit>
    ): String {
        val existingUnknown = isUnknownArtist(existing.artist)
        val incomingUnknown = isUnknownArtist(incoming.artist)
        val creditDisplay = mergedCredits
            .filter { !isUnknownArtist(it.name) }
            .map { it.name }
            .distinctBy { CatalogNames.normalize(it) }
            .joinToString(", ")

        if (existingUnknown && !incomingUnknown) return incoming.artist
        if (!existingUnknown && incomingUnknown) return existing.artist
        if (existingUnknown && incomingUnknown) {
            return creditDisplay.ifBlank { existing.artist }
        }
        // Both non-unknown: prefer the one with more verified credits / complete collaborator list.
        val existingVerifiedCount = existing.artistCredits.count { it.verified }
        val incomingVerifiedCount = incoming.artistCredits.count { it.verified }
        if (incomingVerifiedCount > existingVerifiedCount) {
            return incoming.artist
        }
        if (existingVerifiedCount > incomingVerifiedCount) {
            return existing.artist
        }
        val existingParts = splitArtists(existing.artist)
        val incomingParts = splitArtists(incoming.artist)
        if (incomingParts.size > existingParts.size) return incoming.artist
        if (existingParts.size > incomingParts.size) return existing.artist
        if (creditDisplay.isNotBlank() &&
            splitArtists(creditDisplay).size > existingParts.size
        ) {
            return creditDisplay
        }
        return if (incoming.artist.length > existing.artist.length &&
            CanonicalArtistIdentity.matchesCreditAlias(existing.artist, incoming.artist)
        ) incoming.artist else existing.artist
    }

    private fun pickBetterPrimaryArtists(
        existing: List<String>,
        incoming: List<String>,
        mergedCredits: List<TrackArtistCredit>
    ): List<String> {
        val creditNames = mergedCredits
            .filter { it.verified && !isUnknownArtist(it.name) }
            .map { it.name }
            .distinctBy { CatalogNames.normalize(it) }
        val cleanExisting = existing.filter { !isUnknownArtist(it) }
        val cleanIncoming = incoming.filter { !isUnknownArtist(it) }
        return when {
            creditNames.size >= maxOf(cleanExisting.size, cleanIncoming.size) && creditNames.isNotEmpty() -> creditNames
            cleanIncoming.size > cleanExisting.size -> cleanIncoming
            cleanExisting.isNotEmpty() -> cleanExisting
            else -> cleanIncoming
        }
    }

    private fun pickBetterSingers(existing: String, incoming: String, artistFallback: String): String {
        val cleanExisting = existing.takeUnless(::isUnknownArtist).orEmpty()
        val cleanIncoming = incoming.takeUnless(::isUnknownArtist).orEmpty()
        if (cleanExisting.isBlank() && cleanIncoming.isBlank()) {
            return if (existing.isBlank() && incoming.isBlank()) "" else artistFallback.takeUnless(::isUnknownArtist).orEmpty()
        }
        if (cleanExisting.isBlank()) return cleanIncoming
        if (cleanIncoming.isBlank()) return cleanExisting
        return if (splitArtists(cleanIncoming).size > splitArtists(cleanExisting).size) cleanIncoming else cleanExisting
    }

    private fun pickBetterCover(existing: String, incoming: String): String {
        if (existing.isBlank()) return incoming
        if (incoming.isBlank()) return existing
        val existingSq = existing.contains("lh3.googleusercontent.com")
        val incomingSq = incoming.contains("lh3.googleusercontent.com")
        if (incomingSq && !existingSq) return incoming
        return existing
    }

    private fun splitArtists(raw: String): List<String> =
        CanonicalArtistIdentity.splitMalformedCombinedArtistNames(raw)
            .filter { !isUnknownArtist(it) }
            .distinctBy { CatalogNames.normalize(it) }
}
