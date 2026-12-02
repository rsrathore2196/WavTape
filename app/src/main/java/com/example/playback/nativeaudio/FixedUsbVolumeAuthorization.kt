package com.example.playback.nativeaudio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager

/** External attenuation consent is valid only for the connected route that was confirmed. */
internal object FixedUsbVolumeAuthorization {
    internal data class Device(
        val routeId: Int,
        val routeAddress: String,
        val connectionId: Int,
        val connectionAddress: String,
        val vendor: Int,
        val product: Int,
        val revision: String
    )

    @Volatile private var confirmed: Device? = null

    fun confirm(context: Context) {
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        confirmed = NativePcmRouter(context).activeDevice(attributes, null, null)?.let {
            UsbPcmTransport.fixedVolumeDevice(context, it)
        }
    }

    fun revoke() { confirmed = null }

    fun permits(device: Device?): Boolean = device != null && device == confirmed
}
