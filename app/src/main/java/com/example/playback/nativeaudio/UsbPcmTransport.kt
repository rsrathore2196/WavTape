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
import androidx.media3.common.C
import com.example.playback.dsd.DsdWire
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
    private val descriptorEvidenceDigest: String?,
    private val fixedVolumeDevice: FixedUsbVolumeAuthorization.Device,
    val wireFormat: UsbWireFormat,
    val dsdWire: DsdWire?,
    private val allowFixedVolume: Boolean,
    private val volumeMemory: UsbVolumeMemory.Session?,
    private val manager: UsbManager,
    private val address: String,
    private val deviceId: Int
) : NativePcmTransport {
    internal data class Capability(val rate: Int, val encoding: Int, val validBits: Int)

    override val kind = NativePcmKind.USB
    override val encoding get() = profile.encoding
    val validBits get() = profile.validBits
    val fixedVolume get() = profile.volumeUnit == 0

    private var handle = 0L
    private var failed = false

    private fun startConnection(): Boolean {
        val fd = connection.fileDescriptor
        if (fd < 0) return false
        handle = nativeOpen(
            fd, profile.streamInterface, profile.alternate, profile.endpoint, profile.feedbackEndpoint, channelCount,
            profile.protocol, profile.clockId, profile.controlInterface, sampleRate, profile.bytesPerFrame,
            profile.maxPacketBytes, profile.interval, profile.feedbackInterval, profile.volumeUnit,
            allowFixedVolume, when (dsdWire) {
                DsdWire.DOP_24 -> 3
                DsdWire.DOP_32 -> 4
                DsdWire.RAW_U32_BE -> 8
                DsdWire.RAW_U32_LE -> 9
                null -> 0
            },
            profile.clockSelectors.flatMap { listOf(it.entity, it.pin) }.toIntArray()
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

    override fun healthy(): Boolean = handle != 0L && !failed &&
        (!fixedVolume || FixedUsbVolumeAuthorization.permits(fixedVolumeDevice) && connected()) && nativeHealthy(handle)

    internal fun connected(): Boolean = runCatching {
        manager.deviceList[address]?.deviceId == deviceId
    }.getOrDefault(false)

    internal fun integrity(): Boolean = handle != 0L && !failed && nativeIntegrity(handle)

    internal fun discontinuities(): Long = if (handle == 0L) 0L else nativeDiscontinuities(handle).coerceAtLeast(0L)

    internal fun unsubmittedFrames(): Long = if (handle != 0L) nativeUnsubmittedFrames(handle) else -1L

    internal fun bufferSnapshot(): Long = if (handle != 0L && !failed) nativeBufferSnapshot(handle) else -1L

    internal fun hardwareVolumeFraction(): Float? {
        if (handle == 0L || failed || fixedVolume) return null
        val snapshot = nativeVolumeSnapshot(handle)
        if (snapshot < 0L) return null
        val minimum = (snapshot ushr 17).toShort().toInt()
        val maximum = (snapshot ushr 33).toShort().toInt()
        val gain = snapshot.toShort().toInt()
        if (maximum <= minimum || gain !in minimum..maximum) return null
        return if ((snapshot and 0x10000L) != 0L) 0f else (gain - minimum).toFloat() / (maximum - minimum)
    }

    private var lastHardwareState = -1
    private var lastEvidence: PhysicalPcmEvidence? = null

    fun physicalEvidence(): PhysicalPcmEvidence? {
        if (wireFormat != UsbWireFormat.PCM) return null
        val device = deviceEvidenceDigest ?: return null
        val descriptors = descriptorEvidenceDigest ?: return null
        if (handle == 0L || failed) return null
        val hardware = nativeHardwareState(handle)
        if (hardware !in 0..0xffff) return null // Unknown or muted.
        if (lastHardwareState == hardware) return lastEvidence
        lastHardwareState = hardware
        val format = when (encoding) {
            C.ENCODING_PCM_16BIT -> "s16le"
            C.ENCODING_PCM_24BIT -> "s24le"
            C.ENCODING_PCM_32BIT -> "s32le"
            else -> return null
        }
        val transport = evidenceTransport("WAVTAPE-USB-CONFIG-1", descriptors, hardware)
        lastEvidence = PhysicalPcmEvidenceStore.matching(PhysicalPcmConfiguration(
            device, PhysicalPcmEvidenceStore.sha256(Build.FINGERPRINT.toByteArray()), "native-usb",
            format, sampleRate, validBits, channelCount, PhysicalPcmEvidenceStore.sha256(transport.toByteArray())))
        return lastEvidence
    }

    private var lastDsdKey: Triple<String, Int, Int>? = null
    private var lastDsdEvidence: PhysicalDsdEvidence? = null

    fun physicalDsdEvidence(source: String, dsdRate: Int): PhysicalDsdEvidence? {
        val wire = dsdWire ?: return null
        val device = deviceEvidenceDigest ?: return null
        val descriptors = descriptorEvidenceDigest ?: return null
        val hardware = if (handle != 0L && !failed) nativeHardwareState(handle) else -1
        if (hardware !in 0..0xffff) return null
        val key = Triple(source, dsdRate, hardware)
        if (lastDsdKey == key) return lastDsdEvidence
        lastDsdKey = key
        val transport = evidenceTransport("WAVTAPE-USB-DSD-CONFIG-1", descriptors, hardware)
        lastDsdEvidence = PhysicalPcmEvidenceStore.matchingDsd(PhysicalDsdConfiguration(device,
            PhysicalPcmEvidenceStore.sha256(Build.FINGERPRINT.toByteArray()), source.lowercase(Locale.ROOT),
            wire.evidenceName, dsdRate, sampleRate, channelCount, PhysicalPcmEvidenceStore.sha256(transport.toByteArray())))
        return lastDsdEvidence
    }

    private fun evidenceTransport(schema: String, descriptors: String, hardware: Int) =
        listOf(schema, descriptors, profile.protocol, profile.controlInterface, profile.streamInterface,
            profile.alternate, profile.endpoint, profile.feedbackEndpoint, profile.clockId, profile.interval,
            profile.feedbackInterval, profile.bytesPerFrame, profile.maxPacketBytes, profile.volumeUnit, hardware)
            .joinToString("\n", postfix = "\n")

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

    internal fun setHardwareVolume(level: Float, userInitiated: Boolean = false, explicit: Boolean = userInitiated): Boolean {
        if (handle == 0L || failed || level !in 0f..1f) return false
        if (fixedVolume) return FixedUsbVolumeAuthorization.permits(fixedVolumeDevice) && nativeSetVolume(handle, level)
        if (explicit) {
            val accepted = if (userInitiated) nativeSetUserVolume(handle, level) else nativeSetVolume(handle, level)
            if (accepted) volumeMemory?.remember(level)
            return accepted
        }
        // Automatic commands can attenuate or mute only. Keep the lower
        // remembered setting when reopening and never use it to increase gain.
        val safeLevel = volumeMemory?.initialCeiling()?.let { minOf(it, level) } ?: level
        return nativeSetVolume(handle, safeLevel)
    }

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
        fd: Int, streamInterface: Int, alternate: Int, endpoint: Int, feedbackEndpoint: Int, channels: Int, protocol: Int,
        clockId: Int, controlInterface: Int, sampleRate: Int, bytesPerFrame: Int, maxPacketBytes: Int,
        interval: Int, feedbackInterval: Int, volumeUnit: Int, allowFixedVolume: Boolean, wireMode: Int,
        clockSelectors: IntArray
    ): Long
    private external fun nativeStart(handle: Long): Boolean
    private external fun nativePause(handle: Long): Boolean
    private external fun nativeFlush(handle: Long): Boolean
    private external fun nativeHealthy(handle: Long): Boolean
    private external fun nativeIntegrity(handle: Long): Boolean
    private external fun nativeDiscontinuities(handle: Long): Long
    private external fun nativeHardwareState(handle: Long): Int
    private external fun nativeVolumeSnapshot(handle: Long): Long
    private external fun nativeBufferSnapshot(handle: Long): Long
    private external fun nativeUnsubmittedFrames(handle: Long): Long
    private external fun nativePlayedFrames(handle: Long): Long
    private external fun nativeWrite(handle: Long, buffer: ByteBuffer, offset: Int, count: Int): Int
    private external fun nativeClose(handle: Long)
    private external fun nativeSetVolume(handle: Long, value: Float): Boolean
    private external fun nativeSetUserVolume(handle: Long, value: Float): Boolean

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

        fun pendingDsdPermission(context: Context, output: AudioDeviceInfo): Boolean = runCatching {
            if (!supportsUsbHostOutput(output)) return false
            val manager = context.getSystemService(UsbManager::class.java) ?: return false
            val device = selectDevice(context, manager, output) ?: return false
            UsbDsdProfiles.find(device.vendorId, device.productId).nativeAlternate > 0 && !manager.hasPermission(device)
        }.getOrDefault(false)

        fun open(
            context: Context,
            device: AudioDeviceInfo,
            rate: Int,
            channels: Int,
            encodings: List<Int>,
            sourceValidBits: Int,
            allowFixedVolume: Boolean = false
        ): UsbPcmTransport? = openWire(context, device, rate, channels, encodings, sourceValidBits,
            allowFixedVolume, UsbWireFormat.PCM)

        fun openDop(
            context: Context, device: AudioDeviceInfo, dsdRate: Int, channels: Int, allowFixedVolume: Boolean = false
        ): UsbPcmTransport? = openWire(context, device, dsdRate, channels,
            listOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT), 24, allowFixedVolume, UsbWireFormat.DOP)

        fun openNativeDsd(
            context: Context, device: AudioDeviceInfo, dsdRate: Int, channels: Int, allowFixedVolume: Boolean = false
        ): UsbPcmTransport? = openWire(context, device, dsdRate, channels,
            listOf(C.ENCODING_PCM_32BIT), 32, allowFixedVolume, UsbWireFormat.NATIVE_DSD)

        private fun openWire(
            context: Context,
            device: AudioDeviceInfo,
            sourceRate: Int,
            channels: Int,
            encodings: List<Int>,
            sourceValidBits: Int,
            allowFixedVolume: Boolean,
            wire: UsbWireFormat
        ): UsbPcmTransport? {
            if (!supportsUsbHostOutput(device) || channels !in 1..(if (wire == UsbWireFormat.PCM) 8 else 2) ||
                sourceValidBits !in 1..32 || !available) return null
            val manager = context.getSystemService(UsbManager::class.java) ?: return null
            val usb = runCatching { selectDevice(context, manager, device) }.getOrNull() ?: return null
            if (wire != UsbWireFormat.PCM && UsbDsdProfiles.find(usb.vendorId, usb.productId).nativeAlternate == 0) return null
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
                val dsdProfile = UsbDsdProfiles.find(descriptors, usb.vendorId, usb.productId)
                val rate = if (wire == UsbWireFormat.PCM) sourceRate else dsdProfile.carrierRate(wire, sourceRate) ?: return null
                val fixedClaim = fixedVolumeDevice(device, usb)
                val allowFixed = allowFixedVolume && FixedUsbVolumeAuthorization.permits(fixedClaim) && systemAtUnity(context)
                val profiles = UsbPcmDescriptors.find(
                    descriptors, active[0].toInt() and 255, rate, channels, encodings, sourceValidBits,
                    allowFixed, wire, dsdProfile, selectorReader(connection)
                )
                val serial = runCatching { usb.serialNumber }.getOrNull()
                val identity = UsbVolumeMemory.deviceKey(usb.vendorId, usb.productId, serial)
                val descriptorDigest = identity?.let { PhysicalPcmEvidenceStore.sha256(descriptors) }
                val name = usb.productName?.trim()?.takeIf(String::isNotBlank) ?: device.productName.toString()
                // A control transaction can block while a DAC is unplugging.
                // A few ordered candidates cover the common slot-width choices.
                for (profile in profiles.take(4)) {
                    val memory = if (identity == null || descriptorDigest == null || profile.volumeUnit == 0) null else
                        UsbVolumeMemory.load(context, identity, descriptorDigest, profile.controlInterface, profile.volumeUnit)
                    val dsdWire = when (wire) {
                        UsbWireFormat.PCM -> null
                        UsbWireFormat.NATIVE_DSD -> dsdProfile.rawOrder ?: continue
                        UsbWireFormat.DOP -> if (profile.bytesPerFrame / channels == 4) DsdWire.DOP_32 else DsdWire.DOP_24
                    }
                    val output = UsbPcmTransport(connection, profile, rate, channels, name,
                        identity.takeIf { PhysicalPcmEvidenceStore.hasTrustedRecords }, descriptorDigest, fixedClaim, wire, dsdWire, allowFixed, memory,
                        manager, usb.deviceName, usb.deviceId)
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
                    val descriptors = connection.rawDescriptors ?: return false
                    val profile = UsbPcmDescriptors.find(descriptors, active[0].toInt() and 0xff,
                        rate, channels, encodings, bits, dsdProfile = UsbDsdProfiles.find(descriptors, usb.vendorId, usb.productId),
                        readSelector = selectorReader(connection)).firstOrNull() ?: return false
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

        fun fixedVolumeDevice(context: Context, output: AudioDeviceInfo): FixedUsbVolumeAuthorization.Device? {
            if (!supportsUsbHostOutput(output)) return null
            val manager = context.getSystemService(UsbManager::class.java) ?: return null
            return runCatching { selectDevice(context, manager, output)?.let { fixedVolumeDevice(output, it) } }.getOrNull()
        }

        private fun fixedVolumeDevice(output: AudioDeviceInfo, usb: UsbDevice) = FixedUsbVolumeAuthorization.Device(
            output.id, output.address.orEmpty(), usb.deviceId, usb.deviceName, usb.vendorId, usb.productId, usb.version
        )

        /** The Android route can use its mixer without an independent-driver grant
         * only after the user has explicitly authorized external volume control. */
        fun systemAtUnity(context: Context): Boolean = runCatching {
            val audio = context.getSystemService(AudioManager::class.java) ?: return false
            val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            maximum > 0 && !audio.isStreamMute(AudioManager.STREAM_MUSIC) &&
                audio.getStreamVolume(AudioManager.STREAM_MUSIC) == maximum
        }.getOrDefault(false)

        /** Descriptor/range evidence is a candidate filter. Native readback still
         * has to confirm the selected rate after opening the alternate. */
        fun capabilities(context: Context, output: AudioDeviceInfo, channels: Int, preferredRate: Int,
            allowFixedVolume: Boolean): List<Capability> {
            if (!supportsUsbHostOutput(output) || channels !in 1..8) return emptyList()
            val manager = context.getSystemService(UsbManager::class.java) ?: return emptyList()
            return runCatching {
                val usb = selectDevice(context, manager, output) ?: return emptyList()
                if (!manager.hasPermission(usb)) return emptyList()
                val connection = manager.openDevice(usb) ?: return emptyList()
                try {
                    val active = ByteArray(1)
                    if (connection.controlTransfer(0x80, 8, 0, 0, active, active.size, 100) != 1) return emptyList()
                    val descriptors = connection.rawDescriptors ?: return emptyList()
                    val profiles = UsbPcmDescriptors.readProfiles(descriptors,
                        active[0].toInt() and 255, channels, allowFixedVolume && FixedUsbVolumeAuthorization.permits(fixedVolumeDevice(output, usb)) &&
                            systemAtUnity(context),
                        dsdProfile = UsbDsdProfiles.find(descriptors, usb.vendorId, usb.productId), readSelector = selectorReader(connection))
                    val hostRates = listOf(preferredRate, 44_100, 48_000, 88_200, 96_000, 176_400, 192_000,
                        352_800, 384_000, 705_600, 768_000)
                    val clockRates = HashMap<Pair<Int, Int>, List<Int>>()
                    profiles.take(24).flatMap { profile ->
                        val rates = if (profile.protocol == 1) profile.discreteRates +
                            hostRates.filter { it in profile.minimumRate..profile.maximumRate }
                        else clockRates.getOrPut(profile.controlInterface to profile.clockId) {
                            if (clockRates.size < 4) queryClockRates(connection, profile, hostRates) else emptyList()
                        }
                        rates.filter { it in 8_000..768_000 }.map { Capability(it, profile.encoding, profile.validBits) }
                    }.distinct()
                } finally {
                    connection.close()
                }
            }.getOrDefault(emptyList())
        }

        private fun selectorReader(connection: UsbDeviceConnection): (Int, Int) -> Int? {
            val read = HashMap<Pair<Int, Int>, Int>()
            val value = ByteArray(1)
            return { unit, entity ->
                val key = unit to entity
                val pin = read[key] ?: if (read.size < 8) {
                    val result = if (connection.controlTransfer(0xa1, 1, 0x100, entity shl 8 or unit,
                            value, value.size, 100) == 1) value[0].toInt() and 255 else 0
                    read[key] = result
                    result
                } else 0
                pin.takeIf { it > 0 }
            }
        }

        private fun queryClockRates(connection: UsbDeviceConnection, profile: UsbPcmProfile, candidates: List<Int>): List<Int> {
            val index = profile.clockId shl 8 or profile.controlInterface
            val range = ByteArray(2 + 12 * 16)
            val length = connection.controlTransfer(0xa1, 2, 0x100, index, range, range.size, 100)
            val available = UsbClockRanges.parse(range, length, candidates)
            if (available.isNotEmpty()) return available
            val current = ByteArray(4)
            return if (connection.controlTransfer(0xa1, 1, 0x100, index, current, current.size, 100) == current.size) {
                listOfNotNull(UsbClockRanges.little32(current, 0)?.takeIf { it in 8_000..768_000L }?.toInt())
            } else emptyList()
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
