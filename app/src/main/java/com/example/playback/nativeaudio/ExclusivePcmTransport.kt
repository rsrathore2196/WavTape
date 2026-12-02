package com.example.playback.nativeaudio

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.Keep
import androidx.media3.common.C
import com.example.playback.BitPerfectPcm
import java.nio.ByteBuffer

/** Exact-format Oboe stream. AAudio exclusivity describes the stream, not physical DAC proof. */
@Keep
internal class ExclusivePcmTransport private constructor(
    @Volatile private var handle: Long,
    private val device: AudioDeviceInfo,
    private val manager: AudioManager?,
    override val sampleRate: Int,
    override val channelCount: Int,
    override val encoding: Int
) : NativePcmTransport {
    override val kind = NativePcmKind.AAUDIO
    override val deviceName = device.productName.toString()
    private val frameBytes = BitPerfectPcm.bytesPerSample(encoding) * channelCount
    @Volatile private var revoked = false

    private val routeCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (removedDevices.any { it.id == device.id }) {
                revoked = true
                val active = handle
                if (active != 0L) nativeInvalidate(active)
            }
        }
    }

    override fun play(): Boolean {
        val active = handle
        return active != 0L && !revoked && nativePlay(active)
    }

    override fun pause() {
        val active = handle
        if (active != 0L) nativePause(active)
    }

    override fun flush() {
        val active = handle
        if (active != 0L) nativeFlush(active)
    }

    override fun healthy(): Boolean {
        val active = handle
        return active != 0L && !revoked && nativeHealthy(active)
    }

    override fun write(buffer: ByteBuffer): Int {
        val active = handle
        if (active == 0L || revoked || !buffer.isDirect || buffer.remaining() % frameBytes != 0) return -1
        val count = minOf(buffer.remaining(), MAX_WRITE_BYTES / frameBytes * frameBytes)
        val position = buffer.position()
        val accepted = nativeWrite(active, buffer, position, count)
        if (accepted > 0) buffer.position(position + accepted)
        return accepted
    }

    override fun playedFrames(): Long {
        val active = handle
        return if (active == 0L) 0L else nativePlayedFrames(active)
    }

    override fun close() {
        val active = handle
        handle = 0L
        if (active == 0L) return
        try {
            manager?.unregisterAudioDeviceCallback(routeCallback)
        } finally {
            nativeClose(active)
        }
    }

    private external fun nativeWrite(handle: Long, buffer: ByteBuffer, offset: Int, count: Int): Int
    private external fun nativePlay(handle: Long): Boolean
    private external fun nativePause(handle: Long)
    private external fun nativeFlush(handle: Long)
    private external fun nativeHealthy(handle: Long): Boolean
    private external fun nativePlayedFrames(handle: Long): Long
    internal fun routeLost(): Boolean {
        val active = handle
        return revoked || (active != 0L && nativeRouteLost(active))
    }

    private external fun nativeRouteLost(handle: Long): Boolean
    private external fun nativeInvalidate(handle: Long)
    private external fun nativeClose(handle: Long)

    companion object {
        private const val MAX_WRITE_BYTES = 256 * 1024

        private val available by lazy {
            try {
                System.loadLibrary("wavtape_audio")
                true
            } catch (_: LinkageError) {
                false
            }
        }

        @JvmStatic private external fun nativeOpen(rate: Int, channels: Int, formatCode: Int, deviceId: Int): Long

        fun open(
            device: AudioDeviceInfo,
            sampleRate: Int,
            channelCount: Int,
            encodings: List<Int>,
            manager: AudioManager? = null
        ): ExclusivePcmTransport? {
            if (Build.VERSION.SDK_INT < 31 || !device.isSink || device.id <= 0 ||
                !isExclusiveWiredRoute(device.type) || sampleRate !in 8_000..768_000 ||
                channelCount !in 1..2 || !available) return null
            for (encoding in encodings) {
                val format = when (encoding) {
                    C.ENCODING_PCM_16BIT -> 16
                    C.ENCODING_PCM_24BIT -> 24
                    C.ENCODING_PCM_32BIT -> 32
                    C.ENCODING_PCM_FLOAT -> 132
                    else -> continue
                }
                val handle = nativeOpen(sampleRate, channelCount, format, device.id)
                if (handle == 0L) continue
                val candidate = ExclusivePcmTransport(handle, device, manager, sampleRate, channelCount, encoding)
                try {
                    manager?.registerAudioDeviceCallback(candidate.routeCallback, Handler(Looper.myLooper() ?: Looper.getMainLooper()))
                    // Close the race between opening the stream and observing device removal.
                    if (manager == null || manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.id == device.id }) {
                        if (candidate.healthy()) return candidate
                    }
                } catch (_: RuntimeException) {
                    // A route we cannot observe safely remains on the shared path.
                }
                runCatching { candidate.close() }
            }
            return null
        }

        internal fun isExclusiveWiredRoute(type: Int): Boolean = when (type) {
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_AUX_LINE -> true
            else -> false
        }
    }
}
