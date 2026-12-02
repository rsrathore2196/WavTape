package com.example.playback.dsd

import androidx.annotation.Keep
import java.nio.ByteBuffer

/** Decodes a single independently seekable DST frame into time-interleaved DSD bytes. */
@Keep
internal class DstDecoder(maximumBytes: Int) {
    private val encoded = ByteBuffer.allocateDirect(maximumBytes)
    private val decoded = ByteBuffer.allocateDirect(maximumBytes - 1)

    fun decode(bytes: ByteArray, size: Int, channels: Int, samples: Int, crc: Long): ByteBuffer? {
        if (!isAvailable || size !in 2..encoded.capacity()) return null
        encoded.clear()
        encoded.put(bytes, 0, size)
        if (!nativeDecode(encoded, size, decoded, channels, samples, crc)) return null
        decoded.position(0)
        decoded.limit(samples / 8 * channels)
        return decoded
    }

    private external fun nativeDecode(encoded: ByteBuffer, size: Int, decoded: ByteBuffer, channels: Int,
        samplesPerChannel: Int, expectedCrc: Long): Boolean

    companion object {
        val isAvailable by lazy { runCatching { System.loadLibrary("wavtape_dst") }.isSuccess }
    }
}
