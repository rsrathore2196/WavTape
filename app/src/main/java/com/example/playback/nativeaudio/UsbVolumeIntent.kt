package com.example.playback.nativeaudio

import android.os.SystemClock

/** One short-lived gain request from the existing in-app volume controls.
 * Android device changes and system volume observers do not authorize increases. */
internal object UsbVolumeIntent {
    private data class Request(val level: Int, val max: Int, val timeMs: Long)
    private var owner: Any? = null
    private var request: Request? = null

    @Synchronized
    fun attach(transport: Any) {
        if (owner === transport) return
        owner = transport
        request = null
    }

    @Synchronized
    fun detach(transport: Any) {
        if (owner !== transport) return
        owner = null
        request = null
    }

    @Synchronized
    fun fromOutputControl(level: Int, max: Int) {
        if (owner != null && max > 0 && level in 0..max) {
            request = Request(level, max, SystemClock.elapsedRealtime())
        }
    }

    @Synchronized
    fun consume(transport: Any, level: Int, max: Int): Boolean {
        if (transport !== owner) return false
        val saved = request ?: return false
        if (SystemClock.elapsedRealtime() - saved.timeMs > 1_500L) {
            request = null
            return false
        }
        if (saved.level != level || saved.max != max) return false
        request = null
        return true
    }
}
