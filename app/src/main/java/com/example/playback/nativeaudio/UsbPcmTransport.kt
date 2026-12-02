package com.example.playback.nativeaudio

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.annotation.Keep
import java.nio.ByteBuffer
import java.util.Locale

/**
 * Owns an authorized USB connection alongside the native host stream.
 * The audio renderer serializes all operations. This object never uses AudioTrack.
 */
@Keep
internal class UsbPcmTransport private constructor(
    private val connection: UsbDeviceConnection,
    private val profile: UsbPcmProfile,
    override val sampleRate: Int,
    override val channelCount: Int,
    override val deviceName: String,
    private val deviceEvidenceDigest: String?,
    private val descriptorEvidenceDigest: String?
) : NativePcmTransport {
    override val kind = NativePcmKind.USB
    override val encoding get() = profile.encoding
    val validBits get() = profile.validBits

    private var handle = 0L
    private var failed = false

    private fun startConnection(): Boolean {
        val fd = connection.fileDescriptor
        if (fd < 0) return false
        handle = nativeOpen(
            fd, profile.streamInterface, profile.alternate, profile.endpoint, profile.feedbackEndpoint,
            profile.protocol, profile.clockId, profile.controlInterface, sampleRate, profile.bytesPerFrame,
            profile.maxPacketBytes, profile.interval, profile.feedbackInterval, profile.volumeUnit
        )
        return handle != 0L
    }

    override fun play(): Boolean {
        if (handle == 0L || failed) return false
        return nativeStart(handle).also { if (!it) failed = true }
    }

    override fun pause() {
        if (handle != 0L && !nativePause(handle)) failed = true
    }

    override fun flush() {
        if (handle != 0L && !nativeFlush(handle)) failed = true
    }

    override fun healthy(): Boolean = handle != 0L && !failed && nativeHealthy(handle)

    internal fun integrity(): Boolean = handle != 0L && !failed && nativeIntegrity(handle)

    private var lastHardwareState = -1
    private var lastEvidence: PhysicalPcmEvidence? = null

    fun physicalEvidence(): PhysicalPcmEvidence? {
        val device = deviceEvidenceDigest ?: return null
        val descriptors = descriptorEvidenceDigest ?: return null
        if (handle == 0L || failed) return null
        val hardware = nativeHardwareState(handle)
        if (hardware !in 0..0xffff) return null // Unknown or muted.
        if (lastHardwareState == hardware) return lastEvidence
        lastHardwareState = hardware
        val format = when (encoding) {
            androidx.media3.common.C.ENCODING_PCM_16BIT -> "s16le"
            androidx.media3.common.C.ENCODING_PCM_24BIT -> "s24le"
            androidx.media3.common.C.ENCODING_PCM_32BIT -> "s32le"
            else -> return null
        }
        val transport = listOf("WAVTAPE-USB-CONFIG-1", descriptors, profile.protocol, profile.controlInterface,
            profile.streamInterface, profile.alternate, profile.endpoint, profile.feedbackEndpoint, profile.clockId,
            profile.interval, profile.feedbackInterval, profile.bytesPerFrame, profile.maxPacketBytes, profile.volumeUnit,
            hardware).joinToString("\n", postfix = "\n")
        lastEvidence = PhysicalPcmEvidenceStore.matching(PhysicalPcmConfiguration(
            device, PhysicalPcmEvidenceStore.sha256(Build.FINGERPRINT.toByteArray()), "native-usb",
            format, sampleRate, validBits, channelCount, PhysicalPcmEvidenceStore.sha256(transport.toByteArray())))
        return lastEvidence
    }

    override fun write(buffer: ByteBuffer): Int {
        if (handle == 0L || failed || !buffer.isDirect || buffer.remaining() % profile.bytesPerFrame != 0) return -1
        if (!buffer.hasRemaining()) return 0
        val written = nativeWrite(handle, buffer, buffer.position(), buffer.remaining())
        if (written !in 0..buffer.remaining() || written % profile.bytesPerFrame != 0) {
            failed = true
            return -1
        }
        buffer.position(buffer.position() + written)
        return written
    }

    override fun playedFrames(): Long = if (handle != 0L) nativePlayedFrames(handle).coerceAtLeast(0L) else 0L

    internal fun setHardwareVolume(level: Float): Boolean =
        handle != 0L && !failed && level.isFinite() && level in 0f..1f && nativeSetVolume(handle, level)

    override fun close() {
        val openHandle = handle
        if (openHandle == 0L) return
        handle = 0L
        // Native close waits for every outstanding transfer callback before
        // freeing any buffer or relinquishing the claimed USB interface.
        try { nativeClose(openHandle) }
        finally { connection.close() }
    }

    private external fun nativeOpen(
        fd: Int, streamInterface: Int, alternate: Int, endpoint: Int, feedbackEndpoint: Int, protocol: Int,
        clockId: Int, controlInterface: Int, sampleRate: Int, bytesPerFrame: Int, maxPacketBytes: Int,
        interval: Int, feedbackInterval: Int, volumeUnit: Int
    ): Long
    private external fun nativeStart(handle: Long): Boolean
    private external fun nativePause(handle: Long): Boolean
    private external fun nativeFlush(handle: Long): Boolean
    private external fun nativeHealthy(handle: Long): Boolean
    private external fun nativeIntegrity(handle: Long): Boolean
    private external fun nativeHardwareState(handle: Long): Int
    private external fun nativePlayedFrames(handle: Long): Long
    private external fun nativeWrite(handle: Long, buffer: ByteBuffer, offset: Int, count: Int): Int
    private external fun nativeClose(handle: Long)
    private external fun nativeSetVolume(handle: Long, value: Float): Boolean

    companion object {
        private val available by lazy {
            runCatching { System.loadLibrary("wavtape_audio") }.isSuccess
        }
        private val requested = LinkedHashSet<String>()

        /** Nonprompting route polling. Android permission state is the authoritative grant. */
        fun permissionReady(context: Context, output: AudioDeviceInfo): Boolean {
            if (!supportsUsbHostOutput(output)) return false
            val manager = context.getSystemService(UsbManager::class.java) ?: return false
            return runCatching {
                selectDevice(context, manager, output)?.let(manager::hasPermission) == true
            }.getOrDefault(false)
        }

        fun open(
            context: Context,
            device: AudioDeviceInfo,
            rate: Int,
            channels: Int,
            encodings: List<Int>,
            sourceValidBits: Int
        ): UsbPcmTransport? {
            if (!supportsUsbHostOutput(device) || rate !in 8_000..768_000 || channels !in 1..2 ||
                sourceValidBits !in 1..32 || !available) return null
            val manager = context.getSystemService(UsbManager::class.java) ?: return null
            val usb = runCatching { selectDevice(context, manager, device) }.getOrNull() ?: return null
            if (!runCatching { manager.hasPermission(usb) }.getOrDefault(false)) {
                requestOnceWhenVisible(context, manager, usb)
                return null
            }
            val connection = runCatching { manager.openDevice(usb) }.getOrNull() ?: return null
            var opened = false
            try {
                val active = ByteArray(1)
                val read = connection.controlTransfer(
                    UsbConstants.USB_DIR_IN or UsbConstants.USB_TYPE_STANDARD,
                    8, // GET_CONFIGURATION
                    0, 0, active, active.size, 300
                )
                if (read != 1) return null
                val descriptors = connection.rawDescriptors ?: return null
                val profiles = UsbPcmDescriptors.find(
                    descriptors, active[0].toInt() and 255, rate, channels, encodings, sourceValidBits
                )
                val identity = if (PhysicalPcmEvidenceStore.hasTrustedRecords) {
                    val serial = runCatching { usb.serialNumber }.getOrNull()?.takeIf { it.isNotBlank() }
                    serial?.let {
                        val bytes = listOf("WAVTAPE-USB-DEVICE-1", usb.vendorId, usb.productId, it)
                            .joinToString("\n", postfix = "\n").toByteArray()
                        PhysicalPcmEvidenceStore.sha256(bytes)
                    }
                } else null
                val descriptorDigest = identity?.let { PhysicalPcmEvidenceStore.sha256(descriptors) }
                val name = usb.productName?.trim()?.takeIf(String::isNotBlank) ?: device.productName.toString()
                // A control transaction can block while a DAC is unplugging.
                // A few ordered candidates cover the common slot-width choices.
                for (profile in profiles.take(4)) {
                    val output = UsbPcmTransport(connection, profile, rate, channels, name, identity, descriptorDigest)
                    if (output.startConnection()) {
                        opened = true
                        return output
                    }
                }
                return null
            } catch (_: RuntimeException) {
                return null
            } catch (_: LinkageError) {
                return null
            } finally {
                if (!opened) connection.close()
            }
        }

        /**
         * A platform BIT_PERFECT mixer may ignore software attenuation. Use it
         * only after an authorized readback of a safely attenuated writable
         * hardware Feature Unit. Some kernel drivers deny even read-only
         * control transfers while owning the interface; use shared output then.
         */
        fun safeMixerVolume(
            context: Context, output: AudioDeviceInfo, rate: Int, channels: Int, encodings: List<Int>, bits: Int
        ): Boolean {
            if (!supportsUsbHostOutput(output) || bits !in 1..32) return false
            val manager = context.getSystemService(UsbManager::class.java) ?: return false
            return runCatching {
                val usb = selectDevice(context, manager, output) ?: return false
                if (!manager.hasPermission(usb)) return false
                val connection = manager.openDevice(usb) ?: return false
                try {
                    val active = ByteArray(1)
                    if (connection.controlTransfer(0x80, 8, 0, 0, active, active.size, 100) != 1) return false
                    val profile = UsbPcmDescriptors.find(connection.rawDescriptors ?: return false, active[0].toInt() and 0xff,
                        rate, channels, encodings, bits).firstOrNull() ?: return false
                    val request = if (profile.protocol == 2) 1 else 0x81
                    val target = profile.volumeUnit shl 8 or profile.controlInterface
                    val volume = ByteArray(2)
                    val mute = ByteArray(1)
                    if (connection.controlTransfer(0xa1, request, 0x200, target, volume, volume.size, 100) != volume.size ||
                        connection.controlTransfer(0xa1, request, 0x100, target, mute, mute.size, 100) != mute.size) return false
                    val gain = (volume[0].toInt() and 0xff) or (volume[1].toInt() shl 8)
                    gain in -32767..(-40 * 256) && mute[0] == 0.toByte()
                } finally {
                    connection.close()
                }
            }.getOrDefault(false)
        }

        private fun supportsUsbHostOutput(output: AudioDeviceInfo): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && output.isSink &&
                (output.type == AudioDeviceInfo.TYPE_USB_DEVICE || output.type == AudioDeviceInfo.TYPE_USB_HEADSET)

        private fun selectDevice(context: Context, manager: UsbManager, output: AudioDeviceInfo): UsbDevice? {
            val devices = manager.deviceList.values
            if (devices.size > 64) return null
            val candidates = devices.filter(::hasIsochronousAudioOutput)
            if (candidates.isEmpty()) return null
            candidates.singleOrNull { it.deviceName == output.address }?.let { return it }

            val routedName = normalizedProduct(output.productName.toString())
            val byName = candidates.filter { routedName.isNotEmpty() && normalizedProduct(it.productName.orEmpty()) == routedName }
            if (byName.isNotEmpty()) return byName.singleOrNull()

            // USB AudioDeviceInfo addresses generally identify an ALSA card,
            // while UsbDevice names identify a bus node. Correlate by uniqueness
            // only when there is one USB audio route and one USB DAC present.
            val selection = candidates.singleOrNull() ?: return null
            val audio = context.getSystemService(AudioManager::class.java) ?: return null
            val usbRoute = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter(::supportsUsbHostOutput).singleOrNull()
            return selection.takeIf { usbRoute?.id == output.id }
        }

        private fun normalizedProduct(value: String): String =
            value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

        private fun hasIsochronousAudioOutput(device: UsbDevice): Boolean {
            if (device.interfaceCount !in 1..128) return false
            var audioOutput = false
            for (index in 0 until device.interfaceCount) {
                val intf = device.getInterface(index)
                // USB permission for a video composite device may require
                // Android camera permission. This is an audio-only route.
                if (intf.interfaceClass == UsbConstants.USB_CLASS_VIDEO) return false
                if (intf.interfaceClass != UsbConstants.USB_CLASS_AUDIO || intf.interfaceSubclass != 2 ||
                    intf.interfaceProtocol !in listOf(0, 0x20) || intf.endpointCount !in 1..16) continue
                for (endpoint in 0 until intf.endpointCount) {
                    val ep = intf.getEndpoint(endpoint)
                    if (ep.type == UsbConstants.USB_ENDPOINT_XFER_ISOC && ep.direction == UsbConstants.USB_DIR_OUT)
                        audioOutput = true
                }
            }
            return audioOutput
        }

        private fun requestOnceWhenVisible(context: Context, manager: UsbManager, device: UsbDevice) {
            val process = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(process)
            if (process.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) return
            val pending = synchronized(requested) {
                val attached = manager.deviceList.keys
                requested.retainAll(attached)
                if (requested.size >= 64 || !requested.add(device.deviceName)) return
                PendingIntent.getBroadcast(
                    context, device.deviceId, Intent("${context.packageName}.USB_AUDIO_PERMISSION").setPackage(context.packageName),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT
                )
            }
            if (runCatching { manager.requestPermission(device, pending) }.isFailure) pending.cancel()
        }
    }
}
