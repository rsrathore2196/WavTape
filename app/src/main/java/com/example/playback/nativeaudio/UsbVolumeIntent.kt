package com.example.playback.nativeaudio

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Deliberate gain commands stay bound to the active, read-back USB volume path. */
internal object UsbVolumeIntent {
    data class Gain(val fraction: Float, val increase: Boolean, val remember: Boolean = true)
    private data class Request(val gain: Gain, val timeMs: Long)
    private var owner: Any? = null
    private var request: Request? = null
    private val volume = MutableStateFlow<Float?>(null)
    val hardwareVolume = volume.asStateFlow()

    @Synchronized
    fun attach(transport: Any) {
        if (owner === transport) return
        owner = transport
        request = null
        volume.value = null
    }

    @Synchronized
    fun detach(transport: Any) {
        if (owner !== transport) return
        owner = null
        request = null
        volume.value = null
    }

    @Synchronized
    fun report(transport: Any, fraction: Float?) {
        if (owner === transport) volume.value = fraction
    }

    @Synchronized
    fun setHardware(fraction: Float): Boolean {
        val active = volume.value ?: return false
        if (owner == null || fraction !in 0f..1f) return false
        request = Request(Gain(fraction, fraction > active), SystemClock.elapsedRealtime())
        return true
    }

    @Synchronized
    fun unmuteHardware(): Boolean {
        if (owner == null || volume.value != 0f) return false
        request = Request(Gain(1f, increase = false, remember = false), SystemClock.elapsedRealtime())
        return true
    }

    @Synchronized
    fun stepHardware(increase: Boolean): Boolean {
        val active = volume.value ?: return false
        val previous = request?.takeIf { it.gain.increase == increase &&
            SystemClock.elapsedRealtime() - it.timeMs < 1_500L }?.gain?.fraction ?: active
        val next = if (increase) previous + 0.025f else previous - 0.025f
        return setHardware(next.coerceIn(0f, 1f))
    }

    @Synchronized
    fun consume(transport: Any): Gain? {
        if (transport !== owner) return null
        val saved = request ?: return null
        request = null
        return saved.gain.takeIf { SystemClock.elapsedRealtime() - saved.timeMs <= 1_500L }
    }
}
