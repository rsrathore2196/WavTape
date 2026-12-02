package com.example.playback.nativeaudio

import java.nio.ByteBuffer

/** Bounded decoder PCM retained for handoffs from a paused, healthy transport. */
internal class PcmHandoffHistory(private val frameBytes: Int, frameCapacity: Int) {
    private val bytes = ByteArray(frameBytes * frameCapacity)
    private var start = 0L
    private var end = 0L

    fun append(buffer: ByteBuffer, position: Int, length: Int, firstFrame: Long) {
        require(length % frameBytes == 0)
        val first = firstFrame * frameBytes
        if (first != end) start = first
        val kept = minOf(length, bytes.size)
        val from = first + length - kept
        val offset = (from % bytes.size).toInt()
        val source = buffer.duplicate().apply {
            limit(position + length)
            position(position + length - kept)
        }
        val initial = minOf(kept, bytes.size - offset)
        source.get(bytes, offset, initial)
        if (kept > initial) source.get(bytes, 0, kept - initial)
        end = first + length
        start = maxOf(start, end - bytes.size)
    }

    fun recover(firstFrame: Long, endFrame: Long): ByteBuffer? {
        val first = firstFrame * frameBytes
        val last = endFrame * frameBytes
        if (first < start || last > end || last <= first) return null
        val size = (last - first).toInt()
        val offset = (first % bytes.size).toInt()
        val initial = minOf(size, bytes.size - offset)
        return ByteBuffer.allocateDirect(size).apply {
            put(bytes, offset, initial)
            if (initial < size) put(bytes, 0, size - initial)
            flip()
        }
    }

    fun clear() {
        start = 0
        end = 0
    }
}
