package com.example.data.repository

import android.content.Context
import android.util.LruCache
import com.example.data.model.MusicTrack
import com.example.data.model.TrackArtistCredit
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
    private const val CURRENT_VERSION = 2
    private const val MAX_PERSISTED_RECORDS = 512

    private val placeholderArtists = setOf(
        "", "unknown", "unknown artist", "various artists", "various", "none", "null", "n/a"
    )
    private val browseIdPattern = Regex("^UC[A-Za-z0-9_-]{14,62}$")

    private val byBrowseId = ConcurrentHashMap<String, VerifiedArtistRecord>()
    private val browseIdRedirects = ConcurrentHashMap<String, String>()
    /** Maps normalized name/alias -> set of verified browseIds. Only unambiguous (size == 1) lookups resolve by name. */
    private val nameToBrowseIds = ConcurrentHashMap<String, MutableSet<String>>()
    private val trackCredits = LruCache<String, List<TrackArtistCredit>>(2048)

    @Volatile
    private var hydrated = false
    private val persistenceLock = Any()

    fun isValidBrowseIdFormat(id: String): Boolean =
        id.isNotBlank() && browseIdPattern.matches(id.trim())

    fun canonicalBrowseId(browseId: String): String {
        var current = browseId.trim()
        if (!isValidBrowseIdFormat(current)) return current
        var hops = 0
        while (hops < 5) {
            val next = browseIdRedirects[current] ?: break
            if (next == current || !isValidBrowseIdFormat(next)) break
            current = next
            hops++
        }
        return current
    }

    fun registerAliasBrowseId(aliasBrowseId: String, targetBrowseId: String, context: Context? = null) {
        val alias = aliasBrowseId.trim()
        val target = canonicalBrowseId(targetBrowseId.trim())
        if (!isValidBrowseIdFormat(alias) || !isValidBrowseIdFormat(target) || alias == target) return
        if (canonicalBrowseId(target) == alias) return
        browseIdRedirects[alias] = target
        val existingAlias = byBrowseId.remove(alias)
        if (existingAlias != null) {
            putInMemory(
                browseId = target,
                canonicalName = existingAlias.canonicalName,
                aliases = existingAlias.aliases + existingAlias.canonicalName,
                image = existingAlias.image
            )
        }
        synchronized(nameToBrowseIds) {
            nameToBrowseIds.values.forEach { ids ->
                if (ids.remove(alias)) ids.add(target)
            }
        }
        if (context != null) persistAsync(context)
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
     * (or an already-verified canonical registry entry).
     */
    fun isVerifiedBrowseId(artist: CatalogArtist?): Boolean {
        if (artist == null) return false
        if (artist.provider != CatalogProvider.YOUTUBE_MUSIC) return false
        val id = canonicalBrowseId(artist.id)
        if (!isValidBrowseIdFormat(id)) return false
        return artist.verified || byBrowseId.containsKey(id)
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
            val rawRedirects = prefs.getString(PREFS_KEY_REDIRECTS, null)
            if (!rawRedirects.isNullOrBlank()) {
                runCatching {
                    val obj = JSONObject(rawRedirects)
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val alias = keys.next().trim()
                        val target = obj.optString(alias).trim()
                        if (isValidBrowseIdFormat(alias) && isValidBrowseIdFormat(target) && alias != target) {
                            browseIdRedirects[alias] = target
                        }
                    }
                }
            }
            val raw = prefs.getString(PREFS_KEY_RECORDS, null)
            if (!raw.isNullOrBlank()) {
                runCatching {
                    val array = JSONArray(raw)
                    for (i in 0 until array.length()) {
                        val obj = array.optJSONObject(i) ?: continue
                        val id = canonicalBrowseId(obj.optString("id"))
                        val name = CatalogNames.clean(obj.optString("name")).trim()
                        if (!isValidBrowseIdFormat(id) || isPlaceholderName(name)) continue
                        val image = obj.optString("image").trim()
                        val aliases = mutableListOf<String>()
                        obj.optJSONArray("aliases")?.let { arr ->
                            for (j in 0 until arr.length()) {
                                val alias = CatalogNames.clean(arr.optString(j)).trim()
                                if (!isPlaceholderName(alias)) aliases.add(alias)
                            }
                        }
                        putInMemory(id, name, aliases, image)
                    }
                }
            }
            if (version < CURRENT_VERSION) {
                prefs.edit().putInt(PREFS_KEY_VERSION, CURRENT_VERSION).apply()
            }
            hydrated = true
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
        val norm = CatalogNames.normalize(name)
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
        context: Context? = null
    ): VerifiedArtistRecord? {
        val cleanId = canonicalBrowseId(browseId)
        val cleanName = CatalogNames.clean(canonicalName).trim()
        if (!isValidBrowseIdFormat(cleanId) || isPlaceholderName(cleanName)) return null
        val record = putInMemory(cleanId, cleanName, aliases, image.trim())
        if (context != null) persistAsync(context)
        return record
    }

    fun registerVerifiedArtist(
        artist: CatalogArtist,
        extraAliases: Collection<String> = emptyList(),
        context: Context? = null
    ): CatalogArtist {
        if (!isVerifiedBrowseId(artist)) return artist
        val allAliases = (artist.aliases + extraAliases)
            .map { CatalogNames.clean(it).trim() }
            .filter { !isPlaceholderName(it) && !CatalogNames.same(it, artist.name) }
            .distinctBy { CatalogNames.normalize(it) }
        val record = register(
            browseId = artist.id,
            canonicalName = artist.name,
            aliases = allAliases,
            image = artist.image,
            context = context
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

    fun registerTrackCredits(trackId: String, credits: List<TrackArtistCredit>, context: Context? = null) {
        if (trackId.isBlank() || credits.isEmpty()) return
        var anyVerified = false
        val cleaned = credits.mapNotNull { credit ->
            val name = CatalogNames.clean(credit.name).trim()
            if (isPlaceholderName(name)) return@mapNotNull null
            val canonicalId = if (credit.verified && isValidBrowseIdFormat(credit.browseId)) {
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
        trackCredits.put(trackId, merged)
        if (anyVerified && context != null) persistAsync(context)
    }

    fun rememberTrackCredits(trackId: String, credits: List<TrackArtistCredit>, context: Context? = null) =
        registerTrackCredits(trackId, credits, context)

    fun creditsForTrack(trackId: String): List<TrackArtistCredit> =
        if (trackId.isBlank()) emptyList() else trackCredits.get(trackId).orEmpty()

    fun encodeTrackCredits(credits: List<TrackArtistCredit>, trackId: String = ""): String {
        val registered = if (trackId.isNotBlank()) creditsForTrack(trackId) else emptyList()
        val combined = when {
            credits.isEmpty() -> registered
            registered.isEmpty() -> credits
            credits.any { it.verified } -> mergeTrackArtistCredits(credits, registered)
            else -> mergeTrackArtistCredits(registered, credits)
        }
        val array = JSONArray()
        val seenKeys = LinkedHashSet<String>()
        for (credit in combined) {
            val name = CatalogNames.clean(credit.name).trim()
            if (isPlaceholderName(name)) continue
            val canonicalId = if (credit.verified && isValidBrowseIdFormat(credit.browseId)) {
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
        val registered = if (trackId.isNotBlank()) creditsForTrack(trackId) else emptyList()
        val merged = when {
            parsed.isEmpty() -> registered
            registered.isEmpty() -> parsed
            parsed.any { it.verified } -> mergeTrackArtistCredits(parsed, registered)
            else -> mergeTrackArtistCredits(registered, parsed)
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
        if (primary.isEmpty()) return secondary
        if (secondary.isEmpty()) return primary
        val merged = LinkedHashMap<String, TrackArtistCredit>()
        val nameIndex = LinkedHashMap<String, String>()

        fun add(credit: TrackArtistCredit) {
            val name = CatalogNames.clean(credit.name).trim()
            if (isPlaceholderName(name)) return
            val canonicalId = if (credit.verified && isValidBrowseIdFormat(credit.browseId)) {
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

        primary.forEach(::add)
        secondary.forEach(::add)
        return merged.values.toList()
    }

    /**
     * Resolves an artist into its canonical verified YouTube Music identity when available:
     * 1. Verified browseId already present -> enrich with canonical record.
     * 2. Source recording (`sourceTrackId`) has verified track credits matching name or alias -> resolve directly.
     * 3. Unambiguous verified record by exact normalized name/alias (homonym-safe) -> resolve.
     * 4. Otherwise strip any unverified/non-YouTube ID so callers never navigate to an unverified channel.
     */
    fun canonicalize(artist: CatalogArtist): CatalogArtist {
        val cleanName = CatalogNames.clean(artist.name).trim()
        // 1. Already verified YouTube Music browseId
        if (isVerifiedBrowseId(artist)) {
            val id = canonicalBrowseId(artist.id)
            val record = byBrowseId[id]
            val resolvedName = record?.canonicalName?.takeIf { !isPlaceholderName(it) } ?: cleanName
            val mergedAliases = ((record?.aliases.orEmpty() + artist.aliases + cleanName)
                .map { CatalogNames.clean(it).trim() }
                .filter { !isPlaceholderName(it) && !CatalogNames.same(it, resolvedName) }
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

        // 2. Resolve from exact recording credits if sourceTrackId is known
        if (artist.sourceTrackId.isNotBlank() && !isPlaceholderName(cleanName)) {
            val credits = creditsForTrack(artist.sourceTrackId).filter { it.verified && isValidBrowseIdFormat(it.browseId) }
            val matched = credits.firstOrNull { CatalogNames.same(cleanName, it.name) }
                ?: credits.singleOrNull { matchesCreditAlias(cleanName, it.name) }
            if (matched != null) {
                val canonicalId = canonicalBrowseId(matched.browseId)
                val record = byBrowseId[canonicalId]
                val resolvedName = record?.canonicalName?.takeIf { !isPlaceholderName(it) } ?: matched.name
                return artist.copy(
                    id = canonicalId,
                    name = resolvedName,
                    aliases = (artist.aliases + cleanName + record?.aliases.orEmpty())
                        .filter { !isPlaceholderName(it) && !CatalogNames.same(it, resolvedName) }
                        .distinctBy { CatalogNames.normalize(it) },
                    image = artist.image.ifBlank { record?.image.orEmpty() },
                    provider = CatalogProvider.YOUTUBE_MUSIC,
                    verified = true
                )
            }
        }

        // 3. Unambiguous verified record by exact normalized name/alias
        val byName = byExactName(cleanName)
        if (byName != null) {
            return artist.copy(
                id = byName.browseId,
                name = byName.canonicalName,
                aliases = (artist.aliases + cleanName + byName.aliases)
                    .filter { !isPlaceholderName(it) && !CatalogNames.same(it, byName.canonicalName) }
                    .distinctBy { CatalogNames.normalize(it) },
                image = artist.image.ifBlank { byName.image },
                provider = CatalogProvider.YOUTUBE_MUSIC,
                verified = true
            )
        }

        // 4. Unverified: clear any non-verified / non-YouTube ID so callers resolve properly via YouTube Music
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
     * Returns a record only when verified recording credits unambiguously identify one artist.
     */
    fun resolveFromTracks(artistName: String, tracks: Collection<MusicTrack>): VerifiedArtistRecord? {
        if (isPlaceholderName(artistName)) return null
        val matchedIds = LinkedHashSet<String>()
        var matchedCredit: TrackArtistCredit? = null
        for (track in tracks) {
            val credits = track.artistCredits.ifEmpty { creditsForTrack(track.id) }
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
        return byExactName(artistName)
    }

    /**
     * Dynamically determines whether a shortened/stage name and a canonical credited name refer to
     * the same artist (e.g. "Diljit" <-> "Diljit Dosanjh") without hardcoding any artist names.
     *
     * Intended strictly for use alongside verified provider identities or recording credits,
     * never for blind text matching across unrelated artists.
     */
    fun matchesCreditAlias(first: String, second: String): Boolean {
        val a = CatalogNames.normalize(first)
        val b = CatalogNames.normalize(second)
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
        image: String
    ): VerifiedArtistRecord {
        val canonicalId = canonicalBrowseId(browseId)
        val existing = byBrowseId[canonicalId]
        val chosenName = chooseCanonicalName(existing?.canonicalName, canonicalName)
        val mergedAliases = LinkedHashSet<String>().apply {
            existing?.aliases?.forEach { add(it) }
            if (existing != null && !CatalogNames.same(existing.canonicalName, chosenName)) {
                add(existing.canonicalName)
            }
            if (!CatalogNames.same(canonicalName, chosenName)) {
                add(canonicalName)
            }
            aliases.forEach { raw ->
                val clean = CatalogNames.clean(raw).trim()
                if (!isPlaceholderName(clean) && !CatalogNames.same(clean, chosenName)) {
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

    private fun chooseCanonicalName(existing: String?, incoming: String): String {
        if (existing.isNullOrBlank() || isPlaceholderName(existing)) return incoming
        if (isPlaceholderName(incoming)) return existing
        if (CatalogNames.same(existing, incoming)) {
            return if (incoming.any(Char::isUpperCase) && !existing.any(Char::isUpperCase)) incoming else existing
        }
        // If one is a shortened alias of the other, prefer the full canonical name.
        if (matchesCreditAlias(existing, incoming)) {
            return if (incoming.length > existing.length) incoming else existing
        }
        return incoming
    }

    private fun indexName(name: String, browseId: String) {
        val norm = CatalogNames.normalize(name)
        if (norm.isBlank() || norm in placeholderArtists) return
        synchronized(nameToBrowseIds) {
            nameToBrowseIds.getOrPut(norm) { LinkedHashSet() }.add(canonicalBrowseId(browseId))
        }
    }

    private fun persistAsync(context: Context) {
        val app = context.applicationContext
        val snapshot = byBrowseId.values.toList().takeLast(MAX_PERSISTED_RECORDS)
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
            CanonicalArtistIdentity.mergeTrackArtistCredits(existing.artistCredits, incoming.artistCredits),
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
            isLiked = existing.isLiked || incoming.isLiked,
            isCached = existing.isCached || incoming.isCached,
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
        val verifiedCreditDisplay = mergedCredits
            .filter { it.verified && !isUnknownArtist(it.name) }
            .map { it.name }
            .distinctBy { CatalogNames.normalize(it) }
            .joinToString(", ")

        if (existingUnknown && !incomingUnknown) return incoming.artist
        if (!existingUnknown && incomingUnknown) return existing.artist
        if (existingUnknown && incomingUnknown) {
            return verifiedCreditDisplay.ifBlank { existing.artist }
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
        if (verifiedCreditDisplay.isNotBlank() &&
            splitArtists(verifiedCreditDisplay).size > existingParts.size
        ) {
            return verifiedCreditDisplay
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
        raw.split(",", "&", " feat. ", " ft. ", " featuring ", " x ", "×")
            .map { it.trim() }
            .filter { !isUnknownArtist(it) }
            .distinctBy { CatalogNames.normalize(it) }
}
