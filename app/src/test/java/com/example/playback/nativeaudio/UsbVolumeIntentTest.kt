package com.example.playback.nativeaudio

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class UsbVolumeIntentTest {
    @Test fun downwardAndUnmuteCommandsDoNotAuthorizeGainIncrease() {
        val usb = Any()
        UsbVolumeIntent.attach(usb)
        try {
            UsbVolumeIntent.report(usb, 0.5f)
            assertTrue(UsbVolumeIntent.setHardware(0.3f))
            assertFalse(UsbVolumeIntent.consume(usb)!!.increase)
            assertTrue(UsbVolumeIntent.stepHardware(true))
            assertTrue(UsbVolumeIntent.consume(usb)!!.increase)
            UsbVolumeIntent.report(usb, 0f)
            assertTrue(UsbVolumeIntent.unmuteHardware())
            val unmute = UsbVolumeIntent.consume(usb)!!
            assertFalse(unmute.increase)
            assertFalse(unmute.remember)
        } finally { UsbVolumeIntent.detach(usb) }
        assertNull(UsbVolumeIntent.hardwareVolume.value)
        assertFalse(UsbVolumeIntent.stepHardware(true))
    }

    @Test fun replacementTransportCannotInheritAQueuedGainRequest() {
        val first = Any()
        val second = Any()
        UsbVolumeIntent.attach(first)
        UsbVolumeIntent.report(first, 0.25f)
        assertTrue(UsbVolumeIntent.setHardware(0.9f))
        UsbVolumeIntent.attach(second)
        try {
            assertNull(UsbVolumeIntent.consume(first))
            assertNull(UsbVolumeIntent.consume(second))
            assertNull(UsbVolumeIntent.hardwareVolume.value)
        } finally { UsbVolumeIntent.detach(second) }
    }
}
