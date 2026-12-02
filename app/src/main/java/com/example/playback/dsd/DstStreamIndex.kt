package com.example.playback.dsd

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint

/** DST frames are independent. Learn sparse byte offsets as data arrives without scanning
 * the entire stream before playback or retaining one entry per compressed frame. */
@UnstableApi
internal class DstStreamIndex(private val frames: Int, private val firstByte: Long) : SeekMap {
    private val offsets = LongArray((frames + STRIDE - 1) / STRIDE)
    private var known = 1

    init { offsets[0] = firstByte }

    @Synchronized
    fun record(frame: Int, offset: Long) {
        if (frame % STRIDE == 0 && frame / STRIDE == known && offset > offsets[known - 1]) {
            offsets[known++] = offset
        }
    }

    @Synchronized
    fun frameAt(position: Long): Int {
        val index = offsets.binarySearch(position, 0, known)
        return (if (index >= 0) index else (-index - 2).coerceAtLeast(0)) * STRIDE
    }

    @Synchronized
    fun verifiedByteOffset(frame: Int): Long = offsets[frame / STRIDE]

    override fun getDurationUs(): Long = timeUs(frames)
    override fun isSeekable(): Boolean = true

    @Synchronized
    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        val requested = (timeUs.coerceIn(0, durationUs) * FRAMES_PER_SECOND / 1_000_000).coerceAtMost(frames - 1L)
        val index = (requested.toInt() / STRIDE).coerceAtMost(known - 1)
        return SeekMap.SeekPoints(SeekPoint(timeUs(index * STRIDE), offsets[index]))
    }

    companion object {
        const val FRAMES_PER_SECOND = 75
        private const val STRIDE = 75
        fun timeUs(frame: Int): Long = frame.toLong() * 1_000_000 / FRAMES_PER_SECOND
    }
}
