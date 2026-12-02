package com.example.playback.dsd

import java.nio.ByteBuffer

/** Convert chronological, MSB-first DSD to the selected USB representation. */
internal class DsdWirePacker(private val channels: Int, val wire: DsdWire) {
    init { require(channels in 1..2) }

    val sourceFrameBytes = 2 * channels
    val outputFrameBytes = wire.slotBytes * channels
    val sourceFramesPerOutput = if (wire == DsdWire.RAW_U32_BE) 2 else 1
    private var marker = 0x05

    fun pack(first: ByteBuffer, second: ByteBuffer?, output: ByteBuffer) {
        require(first.remaining() >= sourceFrameBytes && output.remaining() >= outputFrameBytes)
        if (wire == DsdWire.RAW_U32_BE) {
            val firstPosition = first.position()
            val nextPosition = if (second === first) firstPosition + sourceFrameBytes else second?.position() ?: 0
            require(second == null || second.limit() - nextPosition >= sourceFrameBytes)
            for (channel in 0 until channels) {
                output.put(first.get(firstPosition + channel * 2)).put(first.get(firstPosition + channel * 2 + 1))
                if (second == null) output.put(DSD_SILENCE).put(DSD_SILENCE)
                else output.put(second.get(nextPosition + channel * 2)).put(second.get(nextPosition + channel * 2 + 1))
            }
            first.position(firstPosition + sourceFrameBytes)
            second?.position(nextPosition + sourceFrameBytes)
        } else {
            require(second == null)
            repeat(channels) {
                val older = first.get()
                val newer = first.get()
                if (wire == DsdWire.DOP_32) output.put(0)
                output.put(newer).put(older).put(marker.toByte())
            }
            marker = marker xor 0xff
        }
    }

    fun reset() { marker = 0x05 }

    companion object {
        private const val DSD_SILENCE: Byte = 0x69
    }
}

internal enum class DsdWire(val slotBytes: Int) { DOP_24(3), DOP_32(4), RAW_U32_BE(4) }
