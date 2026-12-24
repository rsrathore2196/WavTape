package com.example.jam

import android.view.KeyEvent
import androidx.media3.common.MediaItem
import java.util.concurrent.atomic.AtomicReference

/**
 * Outcome when a MediaSession / MediaButton / external MediaController command
 * is evaluated while WavTape Jam may be active.
 */
enum class JamSessionDecision {
    /** Jam is inactive; delegate directly to ExoPlayer as usual. */
    ALLOW,

    /** Jam is active and this user has permission; route through JamManager instead of local mutation. */
    ROUTED_TO_JAM,

    /** Jam is active in Host Only mode and this user lacks playback permission; block command. */
    DENY_HOST_ONLY
}

/**
 * Callbacks implemented by [JamManager] to receive permitted playback actions coming from
 * Android MediaSession (notification, lock screen, Bluetooth/headset, Android Auto, external controllers).
 */
interface JamMediaSessionCommandHandler {
    fun onMediaPlay(positionMs: Long)
    fun onMediaPause(positionMs: Long)
    fun onMediaTogglePlayPause(isCurrentlyPlaying: Boolean, positionMs: Long)
    fun onMediaSeekTo(positionMs: Long)
    fun onMediaSkipNext()
    fun onMediaSkipPrevious(currentPositionMs: Long)
    fun onMediaPermissionBlocked(actionLabel: String)
}

/**
 * Atomic in-process batch used by PlaybackManager -> MusicService custom command to apply
 * authoritative remote Jam track loads or full pre-Jam queue restoration directly onto the
 * single existing ExoPlayer without hitting Binder transaction size limits or racing
 * MediaSession permission checks.
 */
data class JamPendingPlayerBatch(
    val items: List<MediaItem>,
    val startIndex: Int,
    val startPositionMs: Long,
    val playImmediately: Boolean,
    val playbackRate: Float? = null,
    val repeatMode: Int? = null,
    val shuffleModeEnabled: Boolean? = null,
    val isRestore: Boolean = false
)

/**
 * Lightweight, leak-free process-local coordinator between [JamManager], PlaybackManager,
 * and MusicService's MediaLibrarySession. Never holds Context, Activity, or ExoPlayer references.
 */
object JamMediaSessionGate {
    @Volatile
    var isActive: Boolean = false
        private set

    @Volatile
    var canControlPlayback: Boolean = true
        private set

    @Volatile
    var hasTakenOverPlayback: Boolean = false
        private set

    @Volatile
    private var commandHandler: JamMediaSessionCommandHandler? = null

    private val pendingBatch = AtomicReference<JamPendingPlayerBatch?>(null)

    fun updateState(
        active: Boolean,
        canControl: Boolean,
        handler: JamMediaSessionCommandHandler?
    ) {
        isActive = active
        canControlPlayback = if (active) canControl else true
        commandHandler = if (active) handler else null
        if (!active) {
            hasTakenOverPlayback = false
            pendingBatch.set(null)
        }
    }

    fun setTakenOverPlayback(takenOver: Boolean) {
        hasTakenOverPlayback = takenOver
    }

    fun clear() {
        isActive = false
        canControlPlayback = true
        hasTakenOverPlayback = false
        commandHandler = null
        pendingBatch.set(null)
    }

    fun stageBatch(batch: JamPendingPlayerBatch) {
        pendingBatch.set(batch)
    }

    fun takePendingBatch(): JamPendingPlayerBatch? = pendingBatch.getAndSet(null)

    fun evaluateTransportCommand(): JamSessionDecision = when {
        !isActive -> JamSessionDecision.ALLOW
        !canControlPlayback -> JamSessionDecision.DENY_HOST_ONLY
        else -> JamSessionDecision.ROUTED_TO_JAM
    }

    fun isManagedMediaKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_PLAY,
        KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_HEADSETHOOK,
        KeyEvent.KEYCODE_MEDIA_STOP,
        KeyEvent.KEYCODE_MEDIA_NEXT,
        KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
        KeyEvent.KEYCODE_MEDIA_REWIND -> true
        else -> false
    }

    /**
     * Evaluates a hardware/Bluetooth/headset media key. Returns [JamSessionDecision.ALLOW]
     * when Jam is inactive or the key is unrelated to transport control.
     */
    fun evaluateMediaKey(keyCode: Int): JamSessionDecision {
        if (!isActive || !isManagedMediaKey(keyCode)) return JamSessionDecision.ALLOW
        return if (canControlPlayback) JamSessionDecision.ROUTED_TO_JAM else JamSessionDecision.DENY_HOST_ONLY
    }

    /**
     * Handles a media key event while Jam is active. Returns `true` when the key was consumed
     * (either routed through JamManager or blocked in Host Only mode).
     */
    fun handleMediaKeyEvent(
        keyCode: Int,
        isActionDown: Boolean,
        isCurrentlyPlaying: Boolean,
        currentPositionMs: Long,
        seekForwardIncrementMs: Long = 10_000L,
        seekBackIncrementMs: Long = 10_000L
    ): Boolean {
        val decision = evaluateMediaKey(keyCode)
        if (decision == JamSessionDecision.ALLOW) return false
        // Always consume both ACTION_DOWN and ACTION_UP for managed keys during Jam so the
        // system fallback never bypasses permission checks or double-fires on release.
        if (!isActionDown) return true
        if (decision == JamSessionDecision.DENY_HOST_ONLY) {
            notifyPermissionBlocked(mediaKeyActionLabel(keyCode))
            return true
        }
        val pos = currentPositionMs.coerceAtLeast(0L)
        when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> dispatchPlay(pos)
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> dispatchPause(pos)
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK ->
                dispatchTogglePlayPause(isCurrentlyPlaying, pos)
            KeyEvent.KEYCODE_MEDIA_NEXT -> dispatchSkipNext()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> dispatchSkipPrevious(pos)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> dispatchSeekTo(pos + seekForwardIncrementMs.coerceAtLeast(1_000L))
            KeyEvent.KEYCODE_MEDIA_REWIND -> dispatchSeekTo((pos - seekBackIncrementMs.coerceAtLeast(1_000L)).coerceAtLeast(0L))
        }
        return true
    }

    fun dispatchPlay(positionMs: Long) {
        if (!canControlPlayback) {
            notifyPermissionBlocked("control playback")
            return
        }
        commandHandler?.onMediaPlay(positionMs.coerceAtLeast(0L))
    }

    fun dispatchPause(positionMs: Long) {
        if (!canControlPlayback) {
            notifyPermissionBlocked("control playback")
            return
        }
        commandHandler?.onMediaPause(positionMs.coerceAtLeast(0L))
    }

    fun dispatchTogglePlayPause(isCurrentlyPlaying: Boolean, positionMs: Long) {
        if (!canControlPlayback) {
            notifyPermissionBlocked("control playback")
            return
        }
        commandHandler?.onMediaTogglePlayPause(isCurrentlyPlaying, positionMs.coerceAtLeast(0L))
    }

    fun dispatchSeekTo(positionMs: Long) {
        if (!canControlPlayback) {
            notifyPermissionBlocked("seek")
            return
        }
        commandHandler?.onMediaSeekTo(positionMs.coerceAtLeast(0L))
    }

    fun dispatchSkipNext() {
        if (!canControlPlayback) {
            notifyPermissionBlocked("skip")
            return
        }
        commandHandler?.onMediaSkipNext()
    }

    fun dispatchSkipPrevious(currentPositionMs: Long) {
        if (!canControlPlayback) {
            notifyPermissionBlocked("control playback")
            return
        }
        commandHandler?.onMediaSkipPrevious(currentPositionMs.coerceAtLeast(0L))
    }

    fun notifyPermissionBlocked(actionLabel: String) {
        commandHandler?.onMediaPermissionBlocked(actionLabel)
    }

    private fun mediaKeyActionLabel(keyCode: Int): String = when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_NEXT -> "skip"
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND -> "seek"
        else -> "control playback"
    }
}
