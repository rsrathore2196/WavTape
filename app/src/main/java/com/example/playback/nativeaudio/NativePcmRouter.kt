package com.example.playback.nativeaudio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.media.AudioAttributes
import com.example.playback.BitPerfectPcm
import kotlin.math.abs

/** Prevent two renderers from opening competing direct streams. */
internal object NativeOutputOwnership {
    private var owner: Any? = null

    @Synchronized fun acquire(requester: Any): Boolean {
        if (owner != null && owner !== requester) return false
        owner = requester
        return true
    }

    @Synchronized fun release(requester: Any) {
        if (owner === requester) owner = null
    }
}

internal class NativePcmRouter(private val context: Context) {
    private data class Attempt(val backend: NativePcmKind, val deviceId: Int, val rate: Int, val channels: Int, val bits: Int)
    private val failed = LinkedHashMap<Attempt, Long>()

    fun activeDevice(attributes: AudioAttributes, preferred: AudioDeviceInfo?, observedId: Int?): AudioDeviceInfo? {
        val manager = context.getSystemService(AudioManager::class.java) ?: return null
        return runCatching {
            val outputs = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val current = if (Build.VERSION.SDK_INT >= 33) {
                // More than one route can mean duplicated output. Do not choose a
                // random device or open an exclusive stream on a different route.
                runCatching { manager.getAudioDevicesForAttributes(attributes).singleOrNull() }
                    .getOrElse { outputs.firstOrNull { output -> output.id == observedId } }
            } else outputs.firstOrNull { it.id == observedId }
            if (preferred == null) current else current?.takeIf { it.id == preferred.id }
        }.getOrNull()
    }

    fun mayOpen(device: AudioDeviceInfo): Boolean =
        isUsb(device) || device.type in wiredOutputTypes

    fun open(
        device: AudioDeviceInfo, rate: Int, channels: Int, bits: Int, inputEncoding: Int, encodings: List<Int>,
        allowFixedVolume: Boolean = false, allowConversion: Boolean = true,
        androidMixer: () -> NativePcmTransport?
    ): NativePcmTransport? {
        if (rate !in 8_000..768_000 || channels !in 1..8) return null
        if (isUsb(device)) {
            // The permission request happens only on an observed USB media route.
            val granted = UsbPcmTransport.permissionReady(context, device)
            val independent = if (!granted) {
                UsbPcmTransport.open(context, device, rate, channels, encodings, bits, allowFixedVolume)
            } else attempt(Attempt(NativePcmKind.USB, device.id, rate, channels, bits)) {
                UsbPcmTransport.open(context, device, rate, channels, encodings, bits, allowFixedVolume)
            }
            if (independent != null) return independent
            val safeMixer = Build.VERSION.SDK_INT >= 34 &&
                (allowFixedVolume && FixedUsbVolumeAuthorization.permits(UsbPcmTransport.fixedVolumeDevice(context, device)) &&
                    UsbPcmTransport.systemAtUnity(context) ||
                    granted && UsbPcmTransport.safeMixerVolume(context, device, rate, channels, encodings, bits))
            val mixer = if (safeMixer) attempt(Attempt(NativePcmKind.ANDROID_MIXER, device.id, rate, channels, bits)) {
                androidMixer()
            } else null
            return mixer ?: if (granted && allowConversion)
                openLimited(device, rate, channels, inputEncoding, bits, NativePcmKind.USB, allowFixedVolume) else null
        }
        if (device.type in wiredOutputTypes && Build.VERSION.SDK_INT >= 31) {
            val exact = attempt(Attempt(NativePcmKind.AAUDIO, device.id, rate, channels, bits)) {
                ExclusivePcmTransport.open(device, rate, channels, encodings, context.getSystemService(AudioManager::class.java))
            }
            return exact ?: if (allowConversion)
                openLimited(device, rate, channels, inputEncoding, bits, NativePcmKind.AAUDIO, false) else null
        }
        return null
    }

    private fun openLimited(
        device: AudioDeviceInfo, rate: Int, channels: Int, inputEncoding: Int, bits: Int, kind: NativePcmKind,
        allowFixedVolume: Boolean
    ): NativePcmTransport? {
        if (rate !in 44_100..768_000 || BitPerfectPcm.precisionBits(inputEncoding) <= 0) return null
        val capabilities = if (kind == NativePcmKind.USB) {
            UsbPcmTransport.capabilities(context, device, channels, rate, allowFixedVolume)
        } else device.sampleRates.flatMap { outputRate ->
            device.encodings.map { UsbPcmTransport.Capability(outputRate, it, BitPerfectPcm.precisionBits(it)) }
        }
        val alternatives = capabilities.filter {
            it.rate in 44_100..768_000 && it.validBits in 16..32 &&
                maxOf(it.rate, rate).toLong() <= 4L * minOf(it.rate, rate) &&
                (it.rate != rate || it.validBits < bits)
        }.distinct().sortedWith(
            compareBy<UsbPcmTransport.Capability> { if (it.rate == rate) 0 else if ((it.rate % 11_025 == 0) == (rate % 11_025 == 0)) 1 else 2 }
                .thenBy { abs(it.rate - rate) }
                .thenByDescending { minOf(it.validBits, bits) }
                .thenBy { BitPerfectPcm.bytesPerSample(it.encoding) }
        )
        for ((outputRate, encoding, precision) in alternatives.take(4)) {
            val validBits = minOf(precision, bits)
            val key = Attempt(kind, device.id, outputRate, channels, -encoding)
            val output = attempt(key) {
                if (kind == NativePcmKind.USB) {
                    UsbPcmTransport.open(context, device, outputRate, channels, listOf(encoding), validBits, allowFixedVolume)
                } else ExclusivePcmTransport.open(device, outputRate, channels, listOf(encoding), context.getSystemService(AudioManager::class.java))
            } ?: continue
            val resolution = (output as? UsbPcmTransport)?.validBits ?: precision
            return runCatching { DacLimitedTransport(output, inputEncoding, rate, resolution) }
                .getOrElse { output.close(); null }
        }
        return null
    }

    fun invalidateFailedOpens() = failed.clear()

    fun noteFailure(kind: NativePcmKind, deviceId: Int, rate: Int, channels: Int, bits: Int) {
        if (failed.size >= 24) failed.remove(failed.keys.first())
        failed[Attempt(kind, deviceId, rate, channels, bits)] = SystemClock.elapsedRealtime()
    }

    private inline fun attempt(key: Attempt, open: () -> NativePcmTransport?): NativePcmTransport? {
        val now = SystemClock.elapsedRealtime()
        if (failed[key]?.let { now - it < 30_000L } == true) return null
        val result = runCatching(open).getOrNull()
        if (result == null) {
            if (failed.size >= 24) failed.remove(failed.keys.first())
            failed[key] = now
        } else failed.remove(key)
        return result
    }

    companion object {
        private val wiredOutputTypes = setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL, AudioDeviceInfo.TYPE_AUX_LINE)
        fun isUsb(device: AudioDeviceInfo): Boolean = device.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
            device.type == AudioDeviceInfo.TYPE_USB_HEADSET
    }
}
