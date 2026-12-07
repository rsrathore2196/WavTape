package com.example.search

import com.example.data.model.MusicTrack
import com.example.data.repository.RecordingIdentity
import java.util.Locale

internal object SearchTrackVersions {
    private val qualifiedLabels = Regex(
        """(?i)\b(remix(?:ed)?|rmx|rework(?:ed)?|bootleg|mash[ -]*up|slowed|reverb(?:ed)?|sped[ -]*up|nightcore|(?:8|16)d(?: audio)?|bass[ -]*boosted|acoustic|instrumental|karaoke|cover|unplugged|(?:(?:official |music |lyric )?video)|live|concert|mix|edit|extended|demo)\b"""
    )
    private val decoratedLabel = Regex("""\(([^)]*)\)|\[([^]]*)\]|(?:\s[-–—|]\s)([^|]+)$""")
    private val recordingSuffix = Regex(
        """(?i)\s+(?:remix(?:ed)?|rmx|rework(?:ed)?|bootleg|mash[ -]*up|reverb(?:ed)?|slowed(?:\s*(?:\+|and)\s*reverb)?|sped[ -]*up|nightcore|(?:8|16)d(?: audio)?|unplugged|karaoke|(?:acoustic|instrumental|demo|extended) version|live (?:at|in|from) .+|(?:club|dance) mix|radio edit|bass[ -]*boosted|(?:official (?:music )?|music |lyric )video)$"""
    )

    private fun versionTags(track: MusicTrack, catalogueSongIds: Set<String>, videoIds: Set<String>): Set<String> {
        val title = track.originalProviderTitle.ifBlank { track.title }.trim()
        return buildSet {
            val base = title.replace(decoratedLabel) { match ->
                val label = match.groupValues.drop(1).firstOrNull(String::isNotBlank)?.trim().orEmpty()
                val tags = qualifiedLabels.findAll(label).map { canonicalLabel(it.value) }.toList()
                if (tags.isEmpty() || label.startsWith("from ", true) || label.startsWith("feat", true)) {
                    match.value
                } else {
                    addAll(tags)
                    " "
                }
            }
            recordingSuffix.find(base.trim())?.value?.let { suffix ->
                qualifiedLabels.findAll(suffix).forEach { add(canonicalLabel(it.value)) }
            }
            if ((track.source.equals("YouTube Music", true) || track.source.equals("YouTube", true)) &&
                track.id in videoIds && track.id !in catalogueSongIds) add("video")
        }
    }

    fun isAlternativeVersion(track: MusicTrack, catalogueSongIds: Set<String> = emptySet(),
        videoIds: Set<String> = emptySet()): Boolean =
        versionTags(track, catalogueSongIds, videoIds).isNotEmpty()

    private fun canonicalLabel(label: String): String = when (val value = label.lowercase(Locale.ROOT)) {
        "8d audio" -> "8d"
        "16d audio" -> "16d"
        "reverbed" -> "reverb"
        "rmx", "remixed" -> "remix"
        "reworked" -> "rework"
        "mash-up", "mash up" -> "mashup"
        else -> if (value.endsWith("video")) "video" else value.replace('-', ' ').replace("spedup", "sped up")
    }

    /**
     * Merge candidate tracks into existing tracks strictly by provider identity (`searchKey`),
     * preserving native provider ordering and updating existing entries in place when a duplicate
     * brings more complete/verified metadata.
     */
    internal fun mergeUniqueTracks(
        existing: List<MusicTrack>,
        candidates: List<MusicTrack>,
        @Suppress("UNUSED_PARAMETER") videoIds: Set<String> = emptySet(),
        @Suppress("UNUSED_PARAMETER") catalogueSongIds: Set<String> = emptySet()
    ): List<MusicTrack> {
        if (existing.isEmpty() && candidates.isEmpty()) return emptyList()
        val merged = LinkedHashMap<String, MusicTrack>(existing.size + candidates.size)
        for (track in existing) {
            val key = track.searchKey()
            val prev = merged[key]
            merged[key] = if (prev == null) track else com.example.data.repository.TrackMetadataMerger.merge(prev, track)
        }
        for (track in candidates) {
            val key = track.searchKey()
            val prev = merged[key]
            merged[key] = if (prev == null) track else com.example.data.repository.TrackMetadataMerger.merge(prev, track)
        }
        return merged.values.toList()
    }

    /** Keep displayed rows in place. Deduplicates strictly by provider identity (`searchKey`). */
    internal fun appendUniqueTracks(
        existing: List<MusicTrack>,
        candidates: List<MusicTrack>,
        @Suppress("UNUSED_PARAMETER") videoIds: Set<String> = emptySet(),
        @Suppress("UNUSED_PARAMETER") catalogueSongIds: Set<String> = emptySet()
    ): List<MusicTrack> {
        if (candidates.isEmpty()) return emptyList()
        val existingKeys = existing.mapTo(HashSet(), MusicTrack::searchKey)
        val additions = LinkedHashMap<String, MusicTrack>()
        for (track in candidates) {
            val key = track.searchKey()
            if (key in existingKeys) continue
            val prev = additions[key]
            additions[key] = if (prev == null) track else com.example.data.repository.TrackMetadataMerger.merge(prev, track)
        }
        return additions.values.toList()
    }
}
