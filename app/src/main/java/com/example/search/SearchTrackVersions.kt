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

    /** Keep displayed rows in place. Distinct versions and distinct files retain their identities. */
    internal fun appendUniqueTracks(existing: List<MusicTrack>, candidates: List<MusicTrack>,
        videoIds: Set<String> = emptySet(), catalogueSongIds: Set<String> = emptySet()): List<MusicTrack> {
        if (candidates.isEmpty()) return emptyList()
        val ids = existing.mapTo(HashSet(), MusicTrack::searchKey)
        if (candidates.all { it.searchKey() in ids }) return emptyList()
        val indexes = HashMap<String, MutableList<RecordingEvidence>>()
        fun evidence(track: MusicTrack): RecordingEvidence {
            val tags = versionTags(track, catalogueSongIds, videoIds)
            val signature = RecordingIdentity.signature(track).copy(versions = tags)
            return RecordingEvidence(searchTrackProvider(track.id, track.source), signature)
        }
        fun add(row: RecordingEvidence) {
            indexes.getOrPut("title:${row.recording.title}", ::mutableListOf).add(row)
            row.recording.isrc?.let { indexes.getOrPut("isrc:$it", ::mutableListOf).add(row) }
        }
        existing.forEach { add(evidence(it)) }
        return candidates.filter { track ->
            val key = track.searchKey()
            if (key in ids) return@filter false
            val row = evidence(track)
            val signature = row.recording
            val sameTitle = indexes["title:${signature.title}"].orEmpty()
            val sameIsrc = signature.isrc?.let { indexes["isrc:$it"].orEmpty() }.orEmpty()
            val duplicate = (sameTitle.asSequence() + sameIsrc.asSequence()).any { previous ->
                val sameCode = previous.recording.isrc != null && previous.recording.isrc == signature.isrc
                (sameCode || previous.provider != row.provider) &&
                    RecordingIdentity.same(previous.recording, signature, requireDuration = !sameCode, requireAlbum = true)
            }
            if (!duplicate) {
                ids.add(key)
                add(row)
            }
            !duplicate
        }
    }

    private data class RecordingEvidence(val provider: String, val recording: RecordingIdentity.Signature)

}
