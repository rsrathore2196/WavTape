package com.example.playback.dsd

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import java.nio.ByteBuffer

/** Verified sparse anchors and an optional, structurally validated DSDIFF DSTI table. */
@UnstableApi
internal class DstStreamIndex(private val frames: Int, private val firstByte: Long) : SeekMap {
    private val offsets = LongArray((frames + STRIDE - 1) / STRIDE)
    private var known = 1
    private var declared: Declared? = null

    private data class Declared(val offsets: LongArray, val sizes: IntArray)

    init { offsets[0] = firstByte }

    @Synchronized
    fun record(frame: Int, offset: Long) {
        if (frame % STRIDE == 0 && frame / STRIDE == known && offset > offsets[known - 1]) {
            offsets[known++] = offset
        }
    }

    @Synchronized
    fun frameAt(position: Long): Int {
        val table = declared?.offsets
        if (table != null) return preceding(table.binarySearch(position), 1)
        return preceding(offsets.binarySearch(position, 0, known), STRIDE)
    }

    @Synchronized
    fun byteOffset(frame: Int): Long = declared?.offsets?.get(frame) ?: offsets[frame / STRIDE]

    @Synchronized
    fun declaredSize(frame: Int): Int? = declared?.sizes?.get(frame)

    @Synchronized
    fun discardDeclared() { declared = null }

    fun frameAtTime(timeUs: Long): Int =
        (((timeUs.coerceIn(0, durationUs) + 1) * FRAMES_PER_SECOND - 1) / 1_000_000)
            .coerceAtMost(frames - 1L).toInt()

    /** DSTI offsets are absolute positions of DSTF payloads. Each neighboring
     * extent must account for precisely one frame and its optional CRC chunk. */
    fun load(input: ExtractorInput, length: Long, end: Long, maxFrameBytes: Int): Boolean {
        if (length != frames * ENTRY_BYTES.toLong() || length > MAX_INDEX_BYTES) return false
        val positions = LongArray(frames)
        val sizes = IntArray(frames)
        val entry = ByteBuffer.allocate(ENTRY_BYTES * 256)
        var frame = 0
        var previousEnd = firstByte
        var crcBytes = -1
        while (frame < frames) {
            val count = minOf(256, frames - frame)
            input.readFully(entry.array(), 0, count * ENTRY_BYTES)
            entry.position(0)
            repeat(count) {
                val payload = entry.long
                val size = entry.int
                if (payload !in firstByte + 12..end || size !in 2..maxFrameBytes) return false
                val header = payload - 12
                val gap = header - previousEnd
                if (frame == 0 && gap != 0L || frame > 0 && gap != 0L && gap != CRC_CHUNK_BYTES.toLong()) return false
                if (frame == 1) crcBytes = gap.toInt()
                if (frame > 1 && gap != crcBytes.toLong()) return false
                val extent = size.toLong() + (size and 1)
                if (extent > end - payload) return false
                positions[frame] = header
                sizes[frame++] = size
                previousEnd = payload + extent
            }
        }
        val tail = end - previousEnd
        if (crcBytes >= 0 && tail != crcBytes.toLong() || crcBytes < 0 && tail != 0L && tail != CRC_CHUNK_BYTES.toLong()) return false
        synchronized(this) { declared = Declared(positions, sizes) }
        return true
    }

    override fun getDurationUs(): Long = timeUs(frames)
    override fun isSeekable(): Boolean = true

    @Synchronized
    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        val requested = frameAtTime(timeUs)
        val table = declared?.offsets
        if (table != null) return SeekMap.SeekPoints(SeekPoint(timeUs(requested), table[requested]))
        val index = (requested / STRIDE).coerceAtMost(known - 1)
        return SeekMap.SeekPoints(SeekPoint(timeUs(index * STRIDE), offsets[index]))
    }

    private fun preceding(result: Int, step: Int) =
        (if (result >= 0) result else (-result - 2).coerceAtLeast(0)) * step

    companion object {
        const val FRAMES_PER_SECOND = 75
        private const val STRIDE = 75
        private const val ENTRY_BYTES = 12
        private const val CRC_CHUNK_BYTES = 16
        private const val MAX_INDEX_BYTES = 8 * 1024 * 1024
        fun timeUs(frame: Int): Long = frame.toLong() * 1_000_000 / FRAMES_PER_SECOND
    }
}
