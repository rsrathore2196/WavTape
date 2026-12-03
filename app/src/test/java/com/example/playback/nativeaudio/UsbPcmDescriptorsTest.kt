package com.example.playback.nativeaudio

import androidx.media3.common.C
import org.junit.Assert.*
import org.junit.Test

class UsbPcmDescriptorsTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun configuration(id: Int, vararg descriptors: ByteArray): ByteArray {
        val total = 9 + descriptors.sumOf { it.size }
        return bytes(9, 2, total and 255, total shr 8, 2, id, 0, 0x80, 50) +
            descriptors.fold(ByteArray(0)) { all, descriptor -> all + descriptor }
    }

    private fun intf(number: Int, alt: Int, endpoints: Int, subclass: Int, protocol: Int) =
        bytes(9, 4, number, alt, endpoints, 1, subclass, protocol, 0)

    private fun uac1(syncType: Int = 1, feedback: Boolean = true, masterControls: Int = 3, channelsMask: Int = 3, fixed: Boolean = false): ByteArray =
        configuration(1,
            intf(0, 0, 0, 1, 0),
            bytes(9, 0x24, 1, 0, 1, 30, 0, 1, 1),
            bytes(12, 0x24, 2, 1, 1, 1, 0, 2, channelsMask, 0, 0, 0),
            bytes(10, 0x24, 6, 2, 1, 1, masterControls, 0, 0, 0),
            bytes(9, 0x24, 3, 3, 1, 3, 0, 2, 0),
            intf(1, 0, 0, 2, 0),
            intf(1, 1, if (feedback) 2 else 1, 2, 0),
            bytes(7, 0x24, 1, 1, 1, 1, 0),
            if (fixed) bytes(11, 0x24, 2, 1, 2, 3, 24, 1, 0x44, 0xac, 0)
            else bytes(14, 0x24, 2, 1, 2, 3, 24, 2, 0x44, 0xac, 0, 0x80, 0xbb, 0),
            bytes(9, 5, 1, 1 or (syncType shl 2), 0x20, 1, 1, 0, if (feedback) 0x81 else 0),
            if (fixed) bytes(7, 0x25, 1, 0, 0, 0, 0) else ByteArray(0),
            if (feedback) bytes(9, 5, 0x81, 0x11, 3, 0, 1, 0, 0) else ByteArray(0)
        )

    private fun uac2(clockType: Int = 0x0a, featureFlags: Int = 0x0f, validBits: Int = 24, clockFlags: Int = 3,
        multiClock: Boolean = false, superSpeedBytes: Int? = null, superSpeedPlusBytes: Int? = null,
        channels: Int = 2, mask: Int = 3): ByteArray =
        configuration(2,
            bytes(8, 0x0b, 4, 2, 1, 0, 0x20, 0),
            intf(4, 0, 0, 1, 0x20),
            bytes(9, 0x24, 1, 0, 2, 1, 61, 0, 0),
            if (multiClock) bytes(9, 0x24, 0x0b, 8, 2, 9, 10, clockFlags, 0) +
                bytes(8, 0x24, 0x0a, 9, 3, 3, 0, 0) + bytes(8, 0x24, 0x0a, 10, 3, 1, 0, 0)
            else bytes(8, 0x24, clockType, 8, 3, clockFlags, 0, 0),
            bytes(17, 0x24, 2, 1, 1, 1, 0, 8, channels, mask and 255, mask shr 8, 0, 0, 0, 0, 0, 0),
            bytes(10 + channels * 4, 0x24, 6, 2, 1, featureFlags, 0, 0, 0) + ByteArray(1 + channels * 4),
            bytes(12, 0x24, 3, 3, 2, 3, 0, 2, 8, 0, 0, 0),
            intf(5, 0, 0, 2, 0x20),
            intf(5, 2, 2, 2, 0x20),
            bytes(16, 0x24, 1, 1, 0, 1, 1, 0, 0, 0, channels, mask and 255, mask shr 8, 0, 0, 0),
            bytes(6, 0x24, 2, 1, 4, validBits),
            bytes(7, 5, 2, 5, 0, 4, 1),
            when {
                superSpeedPlusBytes != null -> bytes(6, 0x30, 1, 0x80, 0, 4) + bytes(8, 0x31, 0, 0,
                    superSpeedPlusBytes and 255, superSpeedPlusBytes ushr 8 and 255,
                    superSpeedPlusBytes ushr 16 and 255, superSpeedPlusBytes ushr 24)
                superSpeedBytes != null -> bytes(6, 0x30, 1, 1, superSpeedBytes and 255, superSpeedBytes ushr 8)
                else -> ByteArray(0)
            },
            bytes(7, 5, 0x82, 0x11, 4, 0, 4),
            if (superSpeedBytes != null || superSpeedPlusBytes != null) bytes(6, 0x30, 0, 0, 4, 0) else ByteArray(0)
        )

    @Test fun readsTheSelectedMultiInputClockAndRejectsUnknownSelections() {
        val raw = uac2(multiClock = true, clockFlags = 1)
        fun find(pin: Int?) = UsbPcmDescriptors.find(raw, 2, 192_000, 2, listOf(C.ENCODING_PCM_32BIT), 24,
            readSelector = { control, id ->
                assertEquals(4, control)
                assertEquals(8, id)
                pin
            })
        assertEquals(10, find(2).single().clockId)
        assertEquals(listOf(UsbClockSelector(8, 2)), find(2).single().clockSelectors)
        assertEquals(9, find(1).single().clockId)
        assertTrue(find(3).isEmpty())
        assertTrue(find(null).isEmpty())
    }

    @Test fun superSpeedCapacityUsesVerifiedCompanionIntervalAndFeedback() {
        fun find(capacity: Int) = UsbPcmDescriptors.find(uac2(superSpeedBytes = capacity), 2, 192_000, 2,
            listOf(C.ENCODING_PCM_32BIT), 24)
        assertEquals(4096, find(4096).single().maxPacketBytes)
        assertTrue(find(4097).isEmpty())
        assertTrue(find(0).isEmpty())
    }

    @Test fun eightChannelPcmRequiresTheExactAndroidChannelOrderAndCompanionCapacity() {
        fun find(mask: Int, bytes: Int) = UsbPcmDescriptors.find(
            uac2(channels = 8, mask = mask, superSpeedPlusBytes = bytes), 2, 192_000, 8,
            listOf(C.ENCODING_PCM_32BIT), 24)
        val pcm = find(0x63f, 65_536).single()
        assertEquals(32, pcm.bytesPerFrame)
        assertEquals(49_152, pcm.maxPacketBytes)
        assertTrue(find(0x60f, 65_536).isEmpty())
        assertTrue(find(0x63f, 0).isEmpty())
    }

    @Test fun classOneMatchesDiscreteRatesAndLinkedFeedback() {
        val profile = UsbPcmDescriptors.find(uac1(), 1, 44100, 2, listOf(C.ENCODING_PCM_24BIT), 24).single()
        assertEquals(1, profile.protocol)
        assertEquals(1, profile.endpoint)
        assertEquals(0x81, profile.feedbackEndpoint)
        assertEquals(0, profile.controlInterface)
        assertEquals(2, profile.volumeUnit)
        assertEquals(6, profile.bytesPerFrame)
        assertTrue(UsbPcmDescriptors.find(uac1(), 1, 96000, 2, listOf(C.ENCODING_PCM_24BIT), 24).isEmpty())
    }

    @Test fun clockAndMasterControlsMustBeUnambiguous() {
        val profile = UsbPcmDescriptors.find(uac2(), 2, 192000, 2, listOf(C.ENCODING_PCM_32BIT), 24).single()
        assertEquals(8, profile.clockId)
        assertEquals(4, profile.controlInterface)
        assertEquals(24, profile.validBits)
        assertEquals(0x82, profile.feedbackEndpoint)
        assertEquals(4, profile.feedbackInterval)
        assertEquals(8, profile.bytesPerFrame)
        assertTrue(UsbPcmDescriptors.find(uac2(clockType = 0x0b), 2, 96000, 2, listOf(C.ENCODING_PCM_32BIT), 24).isEmpty())
        assertTrue(UsbPcmDescriptors.find(uac2(featureFlags = 7), 2, 96000, 2, listOf(C.ENCODING_PCM_32BIT), 24).isEmpty())
        assertTrue(UsbPcmDescriptors.find(uac2(validBits = 16), 2, 96000, 2, listOf(C.ENCODING_PCM_32BIT), 24).isEmpty())
    }

    @Test fun unsupportedFeedbackRoutesAndUnsafeFixedVolumeFailClosed() {
        val need = listOf(C.ENCODING_PCM_24BIT)
        assertTrue(UsbPcmDescriptors.find(uac1(feedback = false), 1, 48000, 2, need, 24).isEmpty())
        assertTrue(UsbPcmDescriptors.find(uac1(masterControls = 1), 1, 48000, 2, need, 24).isEmpty())
        assertTrue(UsbPcmDescriptors.find(uac1(channelsMask = 0x30), 1, 48000, 2, need, 24).isEmpty())
        assertEquals(0, UsbPcmDescriptors.find(uac1(syncType = 3, feedback = false), 1, 48000, 2, need, 24).single().feedbackEndpoint)
    }

    @Test fun fixedRateAndReadOnlyClocksRemainEligibleWithoutWritableFrequency() {
        val fixed = uac1(fixed = true)
        val pcm24 = listOf(C.ENCODING_PCM_24BIT)
        assertTrue(UsbPcmDescriptors.find(fixed, 1, 44_100, 2, pcm24, 24).single().fixedClock)
        assertTrue(UsbPcmDescriptors.find(fixed, 1, 48_000, 2, pcm24, 24).isEmpty())
        val readOnly = UsbPcmDescriptors.find(uac2(clockFlags = 1), 2, 192_000, 2,
            listOf(C.ENCODING_PCM_32BIT), 24)
        assertEquals(8, readOnly.single().clockId)
    }

    @Test fun rawDsdRequiresDocumentedAlternateAndFixedVolumeRequiresConsent() {
        val packed = listOf(C.ENCODING_PCM_32BIT)
        val descriptors = uac2(validBits = 32)
        val proJect = UsbDsdProfiles.Profile(2, 8, 3, 1, 2)
        fun nativeProfile(policy: UsbDsdProfiles.Profile?) = UsbPcmDescriptors.find(descriptors, 2, 705_600, 2, packed, 32,
            wire = UsbWireFormat.NATIVE_DSD, dsdProfile = policy)
        assertTrue(nativeProfile(null).isEmpty())
        assertEquals(2, nativeProfile(proJect).single().alternate)
        assertTrue(UsbPcmDescriptors.find(descriptors, 2, 176_400, 2, packed, 24, wire = UsbWireFormat.DOP,
            dsdProfile = proJect).isEmpty())
        assertEquals(705_600, proJect.carrierRate(UsbWireFormat.NATIVE_DSD, 22_579_200))
        assertNull(proJect.carrierRate(UsbWireFormat.DOP, 22_579_200))
        val noFeature = uac2(featureFlags = 0)
        assertTrue(UsbPcmDescriptors.find(noFeature, 2, 48_000, 2, packed, 24).isEmpty())
        assertEquals(0, UsbPcmDescriptors.find(noFeature, 2, 48_000, 2, packed, 24,
            allowFixedVolume = true).single().volumeUnit)
    }

    @Test fun activeConfigurationAndDescriptorBoundsAreEnforced() {
        val need = listOf(C.ENCODING_PCM_32BIT)
        val raw = uac1() + uac2()
        assertTrue(UsbPcmDescriptors.find(raw, 1, 48000, 2, need, 24).isEmpty())
        assertEquals(2, UsbPcmDescriptors.find(raw, 2, 48000, 2, need, 24).single().protocol)
        assertTrue(UsbPcmDescriptors.find(raw.copyOf(raw.size - 1), 2, 48000, 2, need, 24).isEmpty())
        val malformed = uac2().apply { this[9] = 0 }
        assertTrue(UsbPcmDescriptors.find(malformed, 2, 48000, 2, need, 24).isEmpty())
    }
}
