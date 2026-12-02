package com.example.playback.nativeaudio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.media.AudioAttributes
import androidx.media3.common.C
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
        androidMixer: () -> NativePcmTransport?
    ): NativePcmTransport? {
        if (rate !in 8_000..768_000 || channels !in 1..8) return null
        if (isUsb(device)) {
            // The permission request happens only on an observed USB media route.
            val granted = UsbPcmTransport.permissionReady(context, device)
            val independent = if (!granted) {
                UsbPcmTransport.open(context, device, rate, channels, encodings, bits)
            } else attempt(Attempt(NativePcmKind.USB, device.id, rate, channels, bits)) {
                UsbPcmTransport.open(context, device, rate, channels, encodings, bits)
            }
            if (independent != null) return independent
            val mixer = if (granted) attempt(Attempt(NativePcmKind.ANDROID_MIXER, device.id, rate, channels, bits)) {
                if (UsbPcmTransport.safeMixerVolume(context, device, rate, channels, encodings, bits)) androidMixer() else null
            } else null
            return mixer ?: if (granted) openLimited(device, rate, channels, inputEncoding, bits, NativePcmKind.USB) else null
        }
        if (device.type in wiredOutputTypes && Build.VERSION.SDK_INT >= 31) {
            val exact = attempt(Attempt(NativePcmKind.AAUDIO, device.id, rate, channels, bits)) {
                ExclusivePcmTransport.open(device, rate, channels, encodings, context.getSystemService(AudioManager::class.java))
            }
            return exact ?: openLimited(device, rate, channels, inputEncoding, bits, NativePcmKind.AAUDIO)
        }
        return null
    }

    private fun openLimited(
        device: AudioDeviceInfo, rate: Int, channels: Int, inputEncoding: Int, bits: Int, kind: NativePcmKind
    ): NativePcmTransport? {
        if (rate !in 44_100..768_000 || BitPerfectPcm.precisionBits(inputEncoding) <= 0) return null
        val advertisedRates = device.sampleRates.filter { it in 44_100..768_000 &&
            maxOf(it, rate).toLong() <= 4L * minOf(it, rate) }.distinct().sortedWith(
            compareBy<Int> { if (it == rate) 0 else if ((it % 11_025 == 0) == (rate % 11_025 == 0)) 1 else 2 }
                .thenBy { abs(it - rate) })
        val formats = device.encodings.filter { it in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT) }.distinct().sortedWith(
            compareByDescending<Int> { minOf(BitPerfectPcm.precisionBits(it), bits) }
                .thenBy { BitPerfectPcm.bytesPerSample(it) })
        for (outputRate in advertisedRates.take(2)) {
            for (encoding in formats.take(2)) {
                val precision = BitPerfectPcm.precisionBits(encoding)
                val validBits = minOf(precision, bits)
                if (outputRate == rate && precision >= bits) continue
                val key = Attempt(kind, device.id, outputRate, channels, -encoding)
                val output = attempt(key) {
                    if (kind == NativePcmKind.USB) {
                        UsbPcmTransport.open(context, device, outputRate, channels, listOf(encoding), validBits)
                    } else ExclusivePcmTransport.open(device, outputRate, channels, listOf(encoding), context.getSystemService(AudioManager::class.java))
                } ?: continue
                val resolution = (output as? UsbPcmTransport)?.validBits ?: precision
                return runCatching { DacLimitedTransport(output, inputEncoding, rate, resolution) }
                    .getOrElse { output.close(); null }
            }
        }
        return null
    }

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
