package com.example.echo

import com.example.data.model.MusicTrack
import com.example.performance.AppDispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.roundToInt

internal const val ECHO_FRAME = 1024
internal const val ECHO_REFERENCE_SECONDS = 96
internal const val ECHO_REFERENCE_FRAMES = ECHO_REFERENCE_SECONDS * ECHO_RATE / ECHO_FRAME
internal const val ECHO_PEAK_BANDS = 4
private const val MAX_NOTES = 300
private const val FRAME_BITS = 11
private const val FRAME_MASK = (1 shl FRAME_BITS) - 1
private val peakDelays = intArrayOf(2, 4, 7)

internal data class EchoNote(val pitch: Float, val frames: Int)
internal data class EchoFeatures(val landmarks: LongArray, val notes: List<EchoNote>, val frames: Int)

internal class EchoFeatureBuilder {
    private val peaks = Array(8) { IntArray(ECHO_PEAK_BANDS) }
    private var landmarks = LongArray(2_048)
    private var size = 0
    private val notes = ArrayList<EchoNote>()
    private var pitch = 0f
    private var run = 0
    private var silence = 0
    private var next = 0f
    private var change = 0
    var frames = 0
        private set

    fun append(spectralPeaks: IntArray, hz: Float) {
        if (frames >= ECHO_REFERENCE_FRAMES) return
        spectralPeaks.copyInto(peaks[frames and 7])
        for (delay in peakDelays) {
            if (frames < delay) continue
            val anchor = peaks[(frames - delay) and 7]
            for (band in anchor.indices) {
                if (anchor[band] == 0) continue
                for (targetBand in band..minOf(band + 1, anchor.lastIndex)) {
                    val target = spectralPeaks[targetBand]
                    if (target > 0) {
                        // Fixed-distance landmark pairs allow matching by their shared time offset.
                        val hash = ((anchor[band] * 256 + target) shl 3) or delay
                        if (size == landmarks.size) landmarks = landmarks.copyOf(landmarks.size * 2)
                        landmarks[size++] = (hash.toLong() shl FRAME_BITS) or (frames - delay).toLong()
                    }
                }
            }
        }
        frames++
        observePitch(hz)
    }

    private fun observePitch(hz: Float) {
        if (hz <= 0f) {
            change = 0
            if (++silence == 3) finishNote()
            return
        }
        silence = 0
        val semitone = (69 + 12 * log2(hz / 440f))
        if (run == 0 || abs(semitone - pitch) < .75f) {
            pitch = if (run == 0) semitone else pitch * .85f + semitone * .15f
            run++
            change = 0
        } else {
            if (change == 0 || abs(semitone - next) > .8f) {
                next = semitone
                change = 1
            } else if (++change == 2) {
                finishNote()
                pitch = (next + semitone) / 2
                run = 2
            }
        }
    }

    private fun finishNote() {
        if (run >= 2 && notes.size < MAX_NOTES) notes += EchoNote(pitch, run)
        run = 0
        change = 0
    }

    fun snapshot() = EchoFeatures(landmarks.copyOf(size).apply { sort() },
        if (run >= 2 && notes.size < MAX_NOTES) notes + EchoNote(pitch, run) else notes.toList(), frames)
}

internal data class EchoReference(val track: MusicTrack, val features: EchoFeatures)
internal data class EchoMatches(val tracks: List<MusicTrack>, val reliable: Boolean)

internal suspend fun findEchoMatches(query: EchoFeatures, references: List<EchoReference>): EchoMatches =
    withContext(AppDispatchers.CpuBounded) {
        val fingerprints = references.mapNotNull { ref ->
            currentCoroutineContext().ensureActive()
            acousticEvidence(query, ref.features)?.let { ref.track to it }
        }.sortedByDescending { it.second }
        if (fingerprints.isNotEmpty()) {
            val best = fingerprints.first().second
            val near = uniqueEchoTracks(fingerprints.takeWhile { it.second >= best * .78 }.map { it.first })
            return@withContext EchoMatches(near.take(4), near.size == 1)
        }

        val melodies = references.mapNotNull { ref ->
            currentCoroutineContext().ensureActive()
            melodyError(query.notes, ref.features.notes)?.let { ref.track to it }
        }.sortedBy { it.second }
        val best = melodies.firstOrNull()?.second ?: return@withContext EchoMatches(emptyList(), false)
        val near = uniqueEchoTracks(melodies.takeWhile { it.second <= best + .21 }.map { it.first })
        EchoMatches(near.take(4), best <= .52 && near.size == 1)
    }

/** Returns the number of distinct aligned query frames, after rejecting repeated hashes and weak votes. */
private fun acousticEvidence(query: EchoFeatures, reference: EchoFeatures): Int? {
    if (query.landmarks.size < 48 || reference.landmarks.size < 48) return null
    val a = query.landmarks
    val b = reference.landmarks
    val offsets = IntArray(query.frames + reference.frames + 1)
    val seen = IntArray(offsets.size) { -1 }
    // Queries are hash-sorted. Count distinct (offset, query frame) in a second pass at the winning offset.
    var i = 0
    var j = 0
    var pairs = 0
    while (i < a.size && j < b.size) {
        val hash = a[i] ushr FRAME_BITS
        val other = b[j] ushr FRAME_BITS
        if (hash < other) { i++; continue }
        if (other < hash) { j++; continue }
        var nextA = i + 1
        var nextB = j + 1
        while (nextA < a.size && a[nextA] ushr FRAME_BITS == hash) nextA++
        while (nextB < b.size && b[nextB] ushr FRAME_BITS == hash) nextB++
        if (nextA - i <= 8 && nextB - j <= 10) for (q in i until nextA) {
            val t = a[q].toInt() and FRAME_MASK
            for (r in j until nextB) {
                val offset = (b[r].toInt() and FRAME_MASK) - t + query.frames
                if (seen[offset] != q) {
                    offsets[offset]++
                    seen[offset] = q
                    pairs++
                }
            }
        }
        i = nextA
        j = nextB
    }
    val best = offsets.indices.maxByOrNull { offsets[it] } ?: return null
    val votes = offsets[best]
    if (votes < 27 || votes * 9 < pairs) return null
    val second = offsets.indices.filter { abs(it - best) > 2 }.maxOfOrNull { offsets[it] } ?: 0
    if (votes < second * 2 + 8) return null
    val anchors = BooleanArray(query.frames)
    i = 0
    j = 0
    while (i < a.size && j < b.size) {
        val hash = a[i] ushr FRAME_BITS
        val other = b[j] ushr FRAME_BITS
        if (hash < other) { i++; continue }
        if (other < hash) { j++; continue }
        var endA = i + 1
        var endB = j + 1
        while (endA < a.size && a[endA] ushr FRAME_BITS == hash) endA++
        while (endB < b.size && b[endB] ushr FRAME_BITS == hash) endB++
        if (endA - i <= 8 && endB - j <= 10) for (q in i until endA) {
            val t = a[q].toInt() and FRAME_MASK
            for (r in j until endB) {
                val offset = (b[r].toInt() and FRAME_MASK) - t + query.frames
                if (abs(offset - best) <= 1) anchors[t] = true
            }
        }
        i = endA
        j = endB
    }
    val distinct = anchors.count { it }
    val span = anchors.indexOfLast { it } - anchors.indexOfFirst { it }
    return distinct.takeIf { it >= 15 && span >= 25 && it >= query.frames * .16 }
}

/** Compare pitch intervals and relative note lengths over each plausible reference alignment. */
private fun melodyError(allNotes: List<EchoNote>, reference: List<EchoNote>): Double? {
    val query = allNotes.take(24)
    if (query.size < 7 || reference.size < query.size ||
        query.zipWithNext().count { (a, b) -> abs(a.pitch - b.pitch) >= 1.25f } < 5) return null
    val queryDuration = query.sumOf(EchoNote::frames).toDouble()
    var best = Double.POSITIVE_INFINITY
    for (start in 0..reference.size - query.size) {
        val key = reference[start].pitch - query[0].pitch
        var duration = 0
        var error = 0.0
        for (i in query.indices) {
            val candidate = reference[start + i]
            duration += candidate.frames
            val diff = candidate.pitch - query[i].pitch - key
            val distance = abs(diff - (diff / 12).roundToInt() * 12)
            error += distance.coerceAtMost(4f)
        }
        val pitchError = error / query.size
        val tempo = duration / queryDuration
        if (tempo !in .55..1.85 || pitchError >= 1.05 || pitchError >= best) continue
        var timing = 0.0
        for (i in query.indices) {
            val relative = reference[start + i].frames / (query[i].frames * tempo)
            timing += abs(log2(relative)).coerceAtMost(1.5)
        }
        best = minOf(best, pitchError + .65 * timing / query.size)
    }
    return best.takeIf { it <= .95 }
}
