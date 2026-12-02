package com.example.playback.dsd

import java.nio.ByteBuffer

/** Convert chronological, MSB-first DSD to the selected USB representation. */
internal class DsdWirePacker(private val channels: Int, val wire: DsdWire) {
    init { require(channels in 1..2) }

    val sourceFrameBytes = 2 * channels
    val outputFrameBytes = wire.slotBytes * channels
    val sourceFramesPerOutput = if (wire.isRaw) 2 else 1
    private var marker = 0x05

    fun pack(first: ByteBuffer, second: ByteBuffer?, output: ByteBuffer) {
        require(first.remaining() >= sourceFrameBytes && output.remaining() >= outputFrameBytes)
        val firstStart = first.position()
        val secondStart = if (second === first) firstStart + sourceFrameBytes else second?.position() ?: 0
        val outputStart = output.position()
        val phase = marker
        if (wire.isRaw) {
            val firstPosition = first.position()
            val nextPosition = if (second === first) firstPosition + sourceFrameBytes else second?.position() ?: 0
            require(second == null || second.limit() - nextPosition >= sourceFrameBytes)
            for (channel in 0 until channels) {
                val older = firstPosition + channel * 2
                val newer = nextPosition + channel * 2
                val firstByte = first.get(older)
                val secondByte = first.get(older + 1)
                val thirdByte = second?.get(newer) ?: DSD_SILENCE
                val fourthByte = second?.get(newer + 1) ?: DSD_SILENCE
                if (wire == DsdWire.RAW_U32_LE) output.put(fourthByte).put(thirdByte).put(secondByte).put(firstByte)
                else output.put(firstByte).put(secondByte).put(thirdByte).put(fourthByte)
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
        // Check the packed frame using the inverse byte layout before any native write.
        for (channel in 0 until channels) {
            val wireStart = outputStart + channel * wire.slotBytes
            val source = firstStart + channel * 2
            val following = secondStart + channel * 2
            if (!wire.isRaw) check((output.get(wireStart + wire.slotBytes - 1).toInt() and 255) == phase)
            check(payloadByte(output, wireStart, 0) == first.get(source))
            check(payloadByte(output, wireStart, 1) == first.get(source + 1))
            if (wire.isRaw) {
                check(payloadByte(output, wireStart, 2) == (second?.get(following) ?: DSD_SILENCE))
                check(payloadByte(output, wireStart, 3) == (second?.get(following + 1) ?: DSD_SILENCE))
            }
        }
    }

    private fun payloadByte(source: ByteBuffer, slot: Int, chronological: Int): Byte = when (wire) {
        DsdWire.RAW_U32_BE -> source.get(slot + chronological)
        DsdWire.RAW_U32_LE -> source.get(slot + 3 - chronological)
        DsdWire.DOP_24, DsdWire.DOP_32 -> source.get(slot + wire.slotBytes - 2 - chronological)
    }

    /** Recover the original DSD bytes retained from a paused, quiescent driver. */
    fun unpack(source: ByteBuffer): ByteBuffer {
        require(source.remaining() % outputFrameBytes == 0)
        val output = ByteBuffer.allocateDirect(source.remaining() / outputFrameBytes * sourceFramesPerOutput * sourceFrameBytes)
        for (offset in source.position() until source.limit() step outputFrameBytes) {
            for (frame in 0 until sourceFramesPerOutput) {
                for (channel in 0 until channels) {
                    val slot = offset + channel * wire.slotBytes
                    output.put(payloadByte(source, slot, 2 * frame)).put(payloadByte(source, slot, 2 * frame + 1))
                }
            }
        }
        output.flip()
        return output
    }

    fun reset() { marker = 0x05 }

    companion object {
        private const val DSD_SILENCE: Byte = 0x69
    }
}

internal enum class DsdWire(val slotBytes: Int, val evidenceName: String, val isRaw: Boolean = false) {
    DOP_24(3, "dop24le"), DOP_32(4, "dop32le"),
    RAW_U32_BE(4, "native-dsd32be", true), RAW_U32_LE(4, "native-dsd32le", true)
}
