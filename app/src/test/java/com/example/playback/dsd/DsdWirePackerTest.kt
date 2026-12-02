package com.example.playback.dsd

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class DsdWirePackerTest {
    @Test fun dopUsesOneMarkerForBothChannelsAndContinuesAcrossBuffers() {
        for (wire in listOf(DsdWire.DOP_24, DsdWire.DOP_32)) {
            val packer = DsdWirePacker(2, wire)
            val first = ByteBuffer.allocate(packer.outputFrameBytes)
            val second = ByteBuffer.allocate(packer.outputFrameBytes)
            packer.pack(ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4)), null, first)
            packer.pack(ByteBuffer.wrap(byteArrayOf(5, 6, 7, 8)), null, second)
            fun slot(newer: Byte, older: Byte, marker: Byte) =
                if (wire == DsdWire.DOP_32) byteArrayOf(0, newer, older, marker)
                else byteArrayOf(newer, older, marker)
            assertArrayEquals(slot(2, 1, 5) + slot(4, 3, 5), first.array())
            assertArrayEquals(slot(6, 5, 0xfa.toByte()) + slot(8, 7, 0xfa.toByte()), second.array())
            packer.reset()
            second.clear()
            packer.pack(ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4)), null, second)
            assertArrayEquals(first.array(), second.array())
        }
    }

    @Test fun littleEndianNativeDsdReversesWordsWithoutChangingChannelIdentity() {
        val packer = DsdWirePacker(2, DsdWire.RAW_U32_LE)
        val input = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        val output = ByteBuffer.allocate(8)
        packer.pack(input, input, output)
        assertArrayEquals(byteArrayOf(6, 5, 2, 1, 8, 7, 4, 3), output.array())
    }

    @Test fun nativeDsdPacksChronologicalBytesWithoutSwappingChannels() {
        val packer = DsdWirePacker(2, DsdWire.RAW_U32_BE)
        val frames = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        val output = ByteBuffer.allocate(8)
        packer.pack(frames, frames, output)
        assertEquals(8, frames.position())
        assertArrayEquals(byteArrayOf(1, 2, 5, 6, 3, 4, 7, 8), output.array())
        output.clear()
        frames.rewind()
        packer.pack(frames, null, output)
        assertEquals(4, frames.position())
        assertArrayEquals(byteArrayOf(1, 2, 0x69, 0x69, 3, 4, 0x69, 0x69), output.array())
    }
}
