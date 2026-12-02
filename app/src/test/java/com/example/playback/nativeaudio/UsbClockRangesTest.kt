package com.example.playback.nativeaudio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class UsbClockRangesTest {
    @Test fun retainsDiscreteRangesAndValidRateIncrements() {
        val wire = ByteBuffer.allocate(26).order(ByteOrder.LITTLE_ENDIAN).putShort(2)
            .putInt(44_100).putInt(44_100).putInt(0)
            .putInt(48_000).putInt(192_000).putInt(48_000).array()
        assertEquals(listOf(44_100, 48_000, 96_000, 192_000),
            UsbClockRanges.parse(wire, 26, listOf(48_000, 50_000, 96_000, 192_000, 384_000)))
        assertEquals(emptyList<Int>(), UsbClockRanges.parse(wire, 25, listOf(48_000)))
    }

    @Test fun volumePersistenceRejectsPlaceholderIdentityAndIsBoundToDevice() {
        assertNull(UsbVolumeMemory.deviceKey(1, 2, null))
        assertNull(UsbVolumeMemory.deviceKey(1, 2, "000000"))
        val serial = "device-unique"
        assertEquals(UsbVolumeMemory.deviceKey(1, 2, serial), UsbVolumeMemory.deviceKey(1, 2, " $serial "))
        assertFalse(UsbVolumeMemory.deviceKey(1, 2, serial) == UsbVolumeMemory.deviceKey(1, 3, serial))
    }
}
