package com.example.assistant

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.ViewConfiguration

internal class AssistantVolumeShortcut(private val canOpen: () -> Boolean, private val open: () -> Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var holding = false
    private val openWhileHeld = Runnable { if (holding && canOpen()) open() }

    /** Return true only for repeats during the shortcut. Android handles the normal volume press. */
    fun handle(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_POWER) cancel()
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        if (event.action == KeyEvent.ACTION_UP || event.isCanceled) {
            cancel()
            return false
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (event.repeatCount > 0) return holding && canOpen()
        cancel()
        if (canOpen()) {
            holding = true
            handler.postAtTime(openWhileHeld, event.downTime + ViewConfiguration.getLongPressTimeout())
        }
        return false
    }

    fun cancel() {
        holding = false
        handler.removeCallbacks(openWhileHeld)
    }
}
