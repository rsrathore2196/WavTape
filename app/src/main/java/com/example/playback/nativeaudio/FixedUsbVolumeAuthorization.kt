package com.example.playback.nativeaudio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.example.data.local.OtherSettingsPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    private val grant = MutableStateFlow<Device?>(null)
    val authorization = grant.asStateFlow()
    private var unregister: (() -> Unit)? = null

    fun confirm(context: Context): Boolean {
        val app = context.applicationContext
        revoke(app)
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val manager = app.getSystemService(AudioManager::class.java) ?: return false
        val route = NativePcmRouter(app).activeDevice(attributes, null, null) ?: return false
        val device = UsbPcmTransport.fixedVolumeDevice(app, route) ?: return false
        val routes = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                if (grant.value == device && removedDevices.any { it.id == device.routeId }) revoke(app)
            }
        }
        val detach = object : BroadcastReceiver() {
            @Suppress("DEPRECATION")
            override fun onReceive(context: Context, intent: Intent) {
                val usb = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                if (grant.value == device && usb != null &&
                    (usb.deviceId == device.connectionId || usb.deviceName == device.connectionAddress)) revoke(app)
            }
        }
        if (runCatching {
            manager.registerAudioDeviceCallback(routes, Handler(Looper.getMainLooper()))
            ContextCompat.registerReceiver(app, detach, IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED),
                ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isFailure) {
            runCatching { manager.unregisterAudioDeviceCallback(routes) }
            runCatching { app.unregisterReceiver(detach) }
            return false
        }
        unregister = {
            runCatching { manager.unregisterAudioDeviceCallback(routes) }
            runCatching { app.unregisterReceiver(detach) }
        }
        if (UsbPcmTransport.fixedVolumeDevice(app, route) != device) {
            revoke(app)
            return false
        }
        grant.value = device
        OtherSettingsPreferences.setAllowFixedVolumeUsbDacs(app, true)
        return true
    }

    fun revoke(context: Context) {
        grant.value = null
        unregister?.invoke()
        unregister = null
        OtherSettingsPreferences.setAllowFixedVolumeUsbDacs(context, false)
    }

    fun permits(device: Device?): Boolean = device != null && device == grant.value
}
