package com.example.search

import com.example.data.model.MusicTrack
import com.example.data.remote.YouTubeExploreParser
import com.example.data.repository.CatalogNames
import com.example.data.repository.RecordingIdentity
import com.example.data.repository.RecordingVersions
import com.example.data.repository.TrackMetadataMerger
import java.util.Locale
import kotlin.math.abs

internal object SearchTrackVersions {
    internal data class LabeledTitle(val baseTitle: String, val tags: Set<String>)

    private val qualifiedLabels = Regex(
        """(?i)\b(remix(?:ed)?|rmx|rework(?:ed)?|bootleg|mash[ -]*up|slow(?:ed)?(?:\s*[+&]\s*reverb(?:ed)?)?|slow(?:ed)?(?:\s+and\s+reverb(?:ed)?)?|reverb(?:ed|erated)?|sped[ -]*up|speed[ -]*up|nightcore|daycore|lo[ -]?fi|(?:2|3|8|16)d(?:\s+audio)?|bass[ -]*boost(?:ed)?|chopped|screwed|acoustic|instrumental|karaoke|cover|unplugged|(?:(?:official\s+(?:music\s+)?|music\s+|lyric(?:s)?\s+)?video)|live|concert|mix(?:ed)?|edit|extended|demo|remaster(?:ed)?)\b"""
    )
    private val decoratedLabel = Regex("""\(([^)]*)\)|\[([^]]*)]|(?:\s[-–—|]\s)([^|]+)$""")

    // Unambiguous undecorated trailing version qualifiers (always require non-empty base title before them).
    // Ambiguous single words ("live", "mix", "edit", "cover", "demo", "extended", "concert", "remaster")
    // require either a qualifier pair (e.g. "Club Mix", "Radio Edit", "Live 2023", "Live at Wembley"),
    // decoration ("(Live)", "- Mix"), or explicit query intent.
    private val unambiguousRecordingSuffix = Regex(
        """(?i)^(.+?)\s+(?:remix(?:ed)?|rmx|rework(?:ed)?|bootleg|mash[ -]*up|reverb(?:ed|erated)?|slowed(?:\s*(?:\+|&|and)\s*reverb(?:ed)?)?|sped[ -]*up|speed[ -]*up|nightcore|daycore|lo[ -]?fi|(?:2|3|8|16)d(?:\s+audio)?|unplugged|karaoke|instrumental|acoustic(?:\s+version)?|bass[ -]*boost(?:ed)?|chopped\s*(?:&|and)\s*screwed|(?:live|cover|demo|extended|instrumental|acoustic|unplugged|remix|karaoke|studio)\s+version|live\s+(?:at|in|from|on)\s+.+|live\s+(?:session|performance|concert|recording|set|medley|acoustic|\d{4})|(?:club|dance|dj|extended|dub|festival|radio|original|vip|house|techno|trap|lofi|lo-fi)\s+mix|(?:radio|club|extended|clean|explicit|single|album|video|short|dj)\s+edit|\d{4}\s+remaster(?:ed)?|remaster(?:ed)?\s+\d{4}|(?:official\s+(?:music\s+)?|music\s+|lyric(?:s)?\s+)video|cover\s+by\s+.+)$"""
    )

    // Explicit query trailing version intent (includes single ambiguous words when the user explicitly
    // appends them after a base title, e.g. "blinding lights live", "kesariya mix").
    private val queryTrailingIntent = Regex(
        """(?i)^(.+?)\s+(live|mix|edit|demo|extended|concert|cover|video|remix(?:ed)?|rmx|rework(?:ed)?|bootleg|mash[ -]*up|reverb(?:ed|erated)?|slowed(?:\s*(?:\+|&|and)\s*reverb(?:ed)?)?|sped[ -]*up|speed[ -]*up|nightcore|daycore|lo[ -]?fi|(?:2|3|8|16)d(?:\s+audio)?|acoustic|instrumental|karaoke|unplugged|remaster(?:ed)?|live\s+(?:at|in|from|on)\s+.+|(?:club|dance|dj|extended)\s+mix|radio\s+edit|bass[ -]*boost(?:ed)?|(?:official\s+(?:music\s+)?|music\s+|lyric(?:s)?\s+)video)(?:\s+version)?$"""
    )

    // Unambiguous alternative-edition indicators in provider album metadata (avoids matching generic
    // studio album names containing standalone words like "Live", "Mix", "Edit", or "Cover").
    private val unambiguousAlbumMarkers = Regex(
        """(?i)\b(live\s+(?:at|in|from|on)\s+\S+|live\s+(?:edition|album|version|sessions?|concert|recordings?)|mtv\s+unplugged|unplugged|karaoke|remixes|(?:acoustic|remix)\s+(?:edition|album|sessions?)|slowed\s*(?:\+|&|and)\s*reverb|sped[ -]*up|nightcore|instrumental\s+(?:version|album|edition)|tribute\s+to\s+\S+)\b"""
    )

    private val multiSpaces = Regex("""\s+""")
    private val genericAlbums = setOf(
        "", "unknown", "unknown album", "single", "youtube music", "youtube playlist", "online stream"
    )

    internal fun canonicalLabel(label: String): String {
        val normalized = label.trim().lowercase(Locale.ROOT)
            .replace('-', ' ')
            .replace(multiSpaces, " ")
        return when {
            normalized == "8d audio" -> "8d"
            normalized == "16d audio" -> "16d"
            normalized == "3d audio" -> "3d"
            normalized == "2d audio" -> "2d"
            normalized.startsWith("slowed") && normalized.contains("reverb") -> "slowed"
            normalized == "slow" || normalized == "slowed" -> "slowed"
            normalized == "reverbed" || normalized == "reverberated" -> "reverb"
            normalized == "rmx" || normalized == "remixed" || normalized == "remixes" -> "remix"
            normalized == "reworked" -> "rework"
            normalized == "mixed" -> "mix"
            normalized == "remastered" -> "remaster"
            normalized == "mash up" || normalized == "mashup" -> "mashup"
            normalized == "spedup" || normalized == "speedup" || normalized == "speed up" -> "sped up"
            normalized == "lo fi" || normalized == "lofi" -> "lofi"
            normalized == "bass boost" || normalized == "bass boosted" -> "bass boosted"
            normalized.endsWith("video") -> "video"
            else -> normalized
        }
    }

    private fun extractTagsFromFragment(fragment: String): Set<String> {
        val trimmed = fragment.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("from ", true) || trimmed.startsWith("feat", true)) {
            return emptySet()
        }
        return buildSet {
            qualifiedLabels.findAll(trimmed).forEach { match ->
                val raw = match.value.lowercase(Locale.ROOT)
                if (raw.contains("slow") && raw.contains("reverb")) {
                    add("slowed")
                    add("reverb")
                } else {
                    add(canonicalLabel(raw))
                }
            }
        }
    }

    private val nonQualifierPrecedingTokens = setOf(
        "to", "the", "a", "an", "in", "on", "of", "for", "with", "without", "under", "over",
        "my", "your", "his", "her", "our", "their", "this", "that", "these", "those",
        "last", "first", "next", "one", "just", "never", "still", "born", "made", "ready",
        "how", "where", "when", "no", "not", "all", "new", "old", "big", "good", "bad",
        "dont", "cant", "wont", "want", "need", "let", "be", "is", "are", "was", "were"
    )
    private val ambiguousSingleVersionTokens = setOf(
        "live", "mix", "edit", "cover", "demo", "extended", "concert", "video", "acoustic", "instrumental"
    )

    private fun isAmbiguousTitlePhrase(candidateBase: String, trailing: String): Boolean {
        val trailingNorm = CatalogNames.normalize(trailing)
        if (trailingNorm !in ambiguousSingleVersionTokens) return false
        val lastBaseToken = CatalogNames.normalize(candidateBase).substringAfterLast(' ')
        return lastBaseToken in nonQualifierPrecedingTokens
    }

    internal fun parseQueryIntent(query: String): LabeledTitle {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return LabeledTitle("", emptySet())
        val tags = linkedSetOf<String>()
        var base = trimmed.replace(decoratedLabel) { match ->
            val label = match.groupValues.drop(1).firstOrNull(String::isNotBlank)?.trim().orEmpty()
            val found = extractTagsFromFragment(label)
            if (found.isEmpty()) match.value else {
                tags += found
                " "
            }
        }.replace(multiSpaces, " ").trim()

        queryTrailingIntent.matchEntire(base)?.let { match ->
            val candidateBase = match.groupValues[1].trim()
            val trailing = match.groupValues[2].trim()
            val found = extractTagsFromFragment(trailing)
            if (candidateBase.isNotEmpty() && found.isNotEmpty() && !isAmbiguousTitlePhrase(candidateBase, trailing)) {
                tags += found
                base = candidateBase
            }
        }
        return LabeledTitle(base.replace(multiSpaces, " ").trim(), tags)
    }

    internal fun parseRecordingTitle(title: String, query: String = ""): LabeledTitle {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return LabeledTitle("", emptySet())
        val tags = linkedSetOf<String>()
        var base = trimmed.replace(decoratedLabel) { match ->
            val label = match.groupValues.drop(1).firstOrNull(String::isNotBlank)?.trim().orEmpty()
            val found = extractTagsFromFragment(label)
            if (found.isEmpty()) match.value else {
                tags += found
                " "
            }
        }.replace(multiSpaces, " ").trim()

        // Strip trailing unambiguous version qualifiers (may appear chained, e.g., "Song Acoustic Remix").
        var guard = 0
        while (guard++ < 3) {
            val match = unambiguousRecordingSuffix.matchEntire(base) ?: break
            val candidateBase = match.groupValues[1].trim()
            val suffix = base.substring(candidateBase.length).trim()
            val found = extractTagsFromFragment(suffix)
            if (candidateBase.isEmpty() || found.isEmpty()) break
            // Protect real titles whose entire body is just a 1-2 word phrase starting with a version word
            // or idiomatic phrases like "Slowed Down".
            if (CatalogNames.normalize(candidateBase).length < 2) break
            if (isAmbiguousTitlePhrase(candidateBase, suffix)) break
            tags += found
            base = candidateBase
        }

        // If the query explicitly asks for an ambiguous trailing version word (e.g., "blinding lights live")
        // and this title shares that base title plus the trailing version word (e.g., "Blinding Lights Live"),
        // recognize it without misclassifying ordinary titles like "Live Forever" or "Born to Live".
        if (query.isNotBlank()) {
            val intent = parseQueryIntent(query)
            if (intent.tags.isNotEmpty() && intent.baseTitle.isNotBlank()) {
                val match = queryTrailingIntent.matchEntire(base)
                if (match != null) {
                    val candidateBase = match.groupValues[1].trim()
                    val trailingRaw = match.groupValues[2].trim()
                    val trailingTags = extractTagsFromFragment(trailingRaw)
                    if (!isAmbiguousTitlePhrase(candidateBase, trailingRaw) &&
                        trailingTags.any(intent.tags::contains) &&
                        CatalogNames.same(candidateBase, intent.baseTitle)
                    ) {
                        tags += trailingTags
                        base = candidateBase
                    }
                }
            }
        }

        return LabeledTitle(base.replace(multiSpaces, " ").trim(), tags)
    }

    internal fun albumVersionTags(album: String): Set<String> {
        val trimmed = album.trim()
        if (trimmed.isEmpty() || trimmed.lowercase(Locale.ROOT) in genericAlbums) return emptySet()
        return buildSet {
            unambiguousAlbumMarkers.findAll(trimmed).forEach { match ->
                val raw = match.value.lowercase(Locale.ROOT)
                when {
                    raw.startsWith("live ") -> add("live")
                    raw.contains("unplugged") -> add("unplugged")
                    raw.contains("karaoke") -> add("karaoke")
                    raw.contains("remix") -> add("remix")
                    raw.contains("acoustic") -> add("acoustic")
                    raw.contains("slowed") && raw.contains("reverb") -> {
                        add("slowed"); add("reverb")
                    }
                    raw.contains("sped") || raw.contains("speed") -> add("sped up")
                    raw.contains("nightcore") -> add("nightcore")
                    raw.contains("instrumental") -> add("instrumental")
                    raw.contains("tribute") -> add("cover")
                }
            }
        }
    }

    internal fun versionTags(
        track: MusicTrack,
        catalogueSongIds: Set<String> = emptySet(),
        videoIds: Set<String> = emptySet(),
        query: String = ""
    ): Set<String> {
        val rawTitle = track.originalProviderTitle.ifBlank { track.title }.trim()
        val parsed = parseRecordingTitle(rawTitle, query)
        return buildSet {
            addAll(parsed.tags)
            addAll(albumVersionTags(track.album))
            if ((track.source.equals("YouTube Music", true) || track.source.equals("YouTube", true)) &&
                track.id in videoIds && track.id !in catalogueSongIds
            ) {
                add("video")
            }
        }
    }

    fun isAlternativeVersion(
        track: MusicTrack,
        catalogueSongIds: Set<String> = emptySet(),
        videoIds: Set<String> = emptySet(),
        query: String = ""
    ): Boolean = versionTags(track, catalogueSongIds, videoIds, query).isNotEmpty()

    private class TrackFingerprint(
        val searchKey: String,
        val sig: RecordingIdentity.Signature,
        val versions: Set<String>,
        val unknownArtist: Boolean,
        val artistNames: Set<String>,
        val verifiedArtistIds: Set<String>,
        val albumNormalized: String,
        val hasExplicitAlbum: Boolean
    )

    private fun fingerprint(
        track: MusicTrack,
        videoIds: Set<String>,
        catalogueSongIds: Set<String>
    ): TrackFingerprint {
        val sig = RecordingIdentity.signature(track)
        val versions = sig.versions + versionTags(track, catalogueSongIds, videoIds)
        val unknown = YouTubeExploreParser.isUnknownArtist(track.artist) &&
            track.artistCredits.none { !YouTubeExploreParser.isUnknownArtist(it.name) } &&
            track.primaryArtists.none { !YouTubeExploreParser.isUnknownArtist(it) }
        val names = buildSet {
            if (!YouTubeExploreParser.isUnknownArtist(track.artist)) {
                val n = CatalogNames.normalize(track.artist)
                if (n.isNotEmpty()) add(n)
            }
            track.primaryArtists.forEach {
                if (!YouTubeExploreParser.isUnknownArtist(it)) {
                    val n = CatalogNames.normalize(it)
                    if (n.isNotEmpty()) add(n)
                }
            }
            track.artistCredits.forEach {
                if (!YouTubeExploreParser.isUnknownArtist(it.name)) {
                    val n = CatalogNames.normalize(it.name)
                    if (n.isNotEmpty()) add(n)
                }
            }
        }
        val verifiedIds = track.artistCredits.asSequence()
            .filter { it.verified && it.browseId.isNotBlank() }
            .map { it.browseId }
            .toSet()
        val albumRaw = track.album.trim().lowercase(Locale.ROOT)
        val albumNorm = sig.album.orEmpty()
        val explicitAlbum = albumRaw !in genericAlbums && albumNorm.isNotEmpty() && albumNorm != sig.title
        return TrackFingerprint(
            searchKey = track.searchKey(),
            sig = sig,
            versions = versions,
            unknownArtist = unknown,
            artistNames = names,
            verifiedArtistIds = verifiedIds,
            albumNormalized = albumNorm,
            hasExplicitAlbum = explicitAlbum
        )
    }

    private fun compatibleArtists(a: TrackFingerprint, b: TrackFingerprint): Boolean {
        if (a.unknownArtist || b.unknownArtist) return false
        if (a.verifiedArtistIds.isNotEmpty() && b.verifiedArtistIds.isNotEmpty()) {
            if (a.verifiedArtistIds.any(b.verifiedArtistIds::contains)) return true
        }
        val sigA = a.sig.artists
        val sigB = b.sig.artists
        if (sigA.isNotEmpty() && sigB.isNotEmpty()) {
            if (sigA.first() == sigB.first() || sigA.toSet() == sigB.toSet()) return true
            if (sigA.any { left -> sigB.any { right -> CatalogNames.spellingEquivalent(left, right) } }) return true
        }
        if (a.artistNames.isNotEmpty() && b.artistNames.isNotEmpty()) {
            return a.artistNames.any { left ->
                b.artistNames.any { right -> left == right || CatalogNames.spellingEquivalent(left, right) }
            }
        }
        return false
    }

    private fun sameRecording(a: TrackFingerprint, b: TrackFingerprint): Boolean {
        if (a.searchKey == b.searchKey) return true
        // Distinct versions, remixes, live performances, acoustic/slowed/etc. NEVER collapse.
        if (a.versions != b.versions) return false
        // When both carry ISRCs, ISRC is authoritative (distinct ISRCs are distinct recordings).
        val isrcA = a.sig.isrc.orEmpty()
        val isrcB = b.sig.isrc.orEmpty()
        if (isrcA.isNotEmpty() && isrcB.isNotEmpty()) {
            return isrcA == isrcB
        }
        if (a.sig.title.isEmpty() || a.sig.title != b.sig.title) return false
        if (!compatibleArtists(a, b)) return false
        val hasDurations = a.sig.durationMs > 0L && b.sig.durationMs > 0L
        val durationDiff = if (hasDurations) abs(a.sig.durationMs - b.sig.durationMs) else -1L
        if (hasDurations && durationDiff > 3_500L) return false
        if (a.hasExplicitAlbum && b.hasExplicitAlbum && a.albumNormalized != b.albumNormalized) {
            // Different explicit albums with missing or drifted duration (>1.5s) are kept distinct
            // (e.g. re-recording vs original album). Identical-length masters still deduplicate.
            if (!hasDurations || durationDiff > 1_500L) return false
        }
        return true
    }

    /** Public helper for verifying whether two tracks represent the same recording. */
    internal fun isSameRecording(
        first: MusicTrack,
        second: MusicTrack,
        videoIds: Set<String> = emptySet(),
        catalogueSongIds: Set<String> = emptySet()
    ): Boolean = sameRecording(
        fingerprint(first, videoIds, catalogueSongIds),
        fingerprint(second, videoIds, catalogueSongIds)
    )

    private class RecordingIndex(initialCapacity: Int) {
        val tracks = ArrayList<MusicTrack>(initialCapacity)
        val fps = ArrayList<TrackFingerprint>(initialCapacity)
        private val bySearchKey = HashMap<String, Int>(initialCapacity * 2)
        private val byIsrc = HashMap<String, MutableList<Int>>()
        private val byTitle = HashMap<String, MutableList<Int>>()

        fun findMatch(fp: TrackFingerprint): Int {
            bySearchKey[fp.searchKey]?.let { return it }
            val isrc = fp.sig.isrc.orEmpty()
            if (isrc.isNotEmpty()) {
                byIsrc[isrc]?.forEach { idx ->
                    if (sameRecording(fps[idx], fp)) return idx
                }
            }
            if (fp.sig.title.isNotEmpty()) {
                byTitle[fp.sig.title]?.forEach { idx ->
                    if (sameRecording(fps[idx], fp)) return idx
                }
            }
            return -1
        }

        fun findBySearchKey(searchKey: String): Int = bySearchKey[searchKey] ?: -1

        fun add(track: MusicTrack, fp: TrackFingerprint): Int {
            val idx = tracks.size
            tracks.add(track)
            fps.add(fp)
            bySearchKey[fp.searchKey] = idx
            val isrc = fp.sig.isrc.orEmpty()
            if (isrc.isNotEmpty()) {
                byIsrc.getOrPut(isrc) { ArrayList(2) }.add(idx)
            }
            if (fp.sig.title.isNotEmpty()) {
                byTitle.getOrPut(fp.sig.title) { ArrayList(2) }.add(idx)
            }
            return idx
        }

        fun updateInPlace(idx: Int, merged: MusicTrack, videoIds: Set<String>, catalogueSongIds: Set<String>) {
            val prevFp = fps[idx]
            val updatedFp = fingerprint(merged, videoIds, catalogueSongIds)
            tracks[idx] = merged
            fps[idx] = updatedFp
            val updatedIsrc = updatedFp.sig.isrc.orEmpty()
            if (updatedIsrc.isNotEmpty() && updatedIsrc != prevFp.sig.isrc.orEmpty()) {
                byIsrc.getOrPut(updatedIsrc) { ArrayList(2) }.add(idx)
            }
        }
    }

    /**
     * Merges candidate tracks into existing tracks using O(1)-indexed recording-level deduplication
     * (provider identity, ISRC, normalized title, artist, duration, album, and version metadata).
     * Preserves native ordering and existing displayed slots while upgrading incomplete metadata
     * in place and keeping genuinely distinct versions/remixes/live recordings separate.
     */
    internal fun mergeUniqueTracks(
        existing: List<MusicTrack>,
        candidates: List<MusicTrack>,
        videoIds: Set<String> = emptySet(),
        catalogueSongIds: Set<String> = emptySet()
    ): List<MusicTrack> {
        if (existing.isEmpty() && candidates.isEmpty()) return emptyList()
        val index = RecordingIndex(existing.size + candidates.size)
        // Preserve already-displayed existing rows in their exact order without evicting them.
        for (track in existing) {
            val fp = fingerprint(track, videoIds, catalogueSongIds)
            val existingIdx = index.findBySearchKey(fp.searchKey)
            if (existingIdx >= 0) {
                val merged = TrackMetadataMerger.merge(index.tracks[existingIdx], track)
                index.updateInPlace(existingIdx, merged, videoIds, catalogueSongIds)
            } else {
                index.add(track, fp)
            }
        }
        // Deduplicate all incoming candidates against existing rows and each other by recording identity.
        for (track in candidates) {
            val fp = fingerprint(track, videoIds, catalogueSongIds)
            val matchIdx = index.findMatch(fp)
            if (matchIdx >= 0) {
                val current = index.tracks[matchIdx]
                val merged = TrackMetadataMerger.merge(current, track)
                if (merged != current) {
                    index.updateInPlace(matchIdx, merged, videoIds, catalogueSongIds)
                }
            } else {
                index.add(track, fp)
            }
        }
        return index.tracks
    }

    /**
     * Returns only genuinely new, non-duplicate recordings to append after already-displayed rows,
     * preserving existing rows and scroll position without mutating them.
     */
    internal fun appendUniqueTracks(
        existing: List<MusicTrack>,
        candidates: List<MusicTrack>,
        videoIds: Set<String> = emptySet(),
        catalogueSongIds: Set<String> = emptySet()
    ): List<MusicTrack> {
        if (candidates.isEmpty()) return emptyList()
        val existingIndex = RecordingIndex(existing.size)
        for (track in existing) {
            existingIndex.add(track, fingerprint(track, videoIds, catalogueSongIds))
        }
        val additions = RecordingIndex(candidates.size)
        for (track in candidates) {
            val fp = fingerprint(track, videoIds, catalogueSongIds)
            if (existingIndex.findMatch(fp) >= 0) continue
            val dupIdx = additions.findMatch(fp)
            if (dupIdx >= 0) {
                val merged = TrackMetadataMerger.merge(additions.tracks[dupIdx], track)
                additions.updateInPlace(dupIdx, merged, videoIds, catalogueSongIds)
            } else {
                additions.add(track, fp)
            }
        }
        return additions.tracks
    }
}
