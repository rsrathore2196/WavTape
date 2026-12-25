package com.example.jam

import android.view.KeyEvent
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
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
 * Session-level authorization result for `MediaSession.Callback.onPlayerCommandRequest`.
 */
enum class JamPlayerCommandOutcome {
    /** Jam is inactive or command does not affect shared playback (e.g., volume/read). */
    ALLOW_DIRECT,

    /** Permitted Jam transport action; allow Media3 to call [JamGuardingPlayer], which routes to JamManager. */
    ROUTE_VIA_FORWARDING_PLAYER,

    /** Blocked because the user lacks playback-control permission in Host Only mode. */
    DENY_PERMISSION,

    /** Blocked because direct queue/repeat/shuffle/speed mutation is not allowed during an active Jam session. */
    DENY_UNSUPPORTED_IN_JAM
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
    fun onMediaUnsupportedInJam(actionLabel: String) {
        onMediaPermissionBlocked(actionLabel)
    }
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

    @Volatile
    private var stateChangeListener: (() -> Unit)? = null

    private val pendingBatch = AtomicReference<JamPendingPlayerBatch?>(null)

    private val TRANSPORT_COMMANDS = intArrayOf(
        Player.COMMAND_PLAY_PAUSE,
        Player.COMMAND_STOP,
        Player.COMMAND_PREPARE,
        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
        Player.COMMAND_SEEK_BACK,
        Player.COMMAND_SEEK_FORWARD,
        Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
        Player.COMMAND_SEEK_TO_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_NEXT,
        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_PREVIOUS
    )

    private val UNSUPPORTED_DIRECT_MUTATION_COMMANDS = intArrayOf(
        Player.COMMAND_SET_REPEAT_MODE,
        Player.COMMAND_SET_SHUFFLE_MODE,
        Player.COMMAND_SET_SPEED_AND_PITCH,
        Player.COMMAND_SET_MEDIA_ITEM,
        Player.COMMAND_CHANGE_MEDIA_ITEMS
    )

    fun setStateChangeListener(listener: (() -> Unit)?) {
        stateChangeListener = listener
    }

    fun updateState(
        active: Boolean,
        canControl: Boolean,
        handler: JamMediaSessionCommandHandler?
    ) {
        val effectiveCanControl = if (active) canControl else true
        val changed = isActive != active || canControlPlayback != effectiveCanControl
        isActive = active
        canControlPlayback = effectiveCanControl
        commandHandler = if (active) handler else null
        if (!active) {
            hasTakenOverPlayback = false
            pendingBatch.set(null)
        }
        if (changed) {
            stateChangeListener?.invoke()
        }
    }

    fun setTakenOverPlayback(takenOver: Boolean) {
        hasTakenOverPlayback = takenOver
    }

    fun clear() {
        val changed = isActive || !canControlPlayback
        isActive = false
        canControlPlayback = true
        hasTakenOverPlayback = false
        commandHandler = null
        pendingBatch.set(null)
        if (changed) {
            stateChangeListener?.invoke()
        }
    }

    fun stageBatch(batch: JamPendingPlayerBatch) {
        pendingBatch.set(batch)
    }

    fun takePendingBatch(): JamPendingPlayerBatch? = pendingBatch.getAndSet(null)

    fun clearPendingBatchIfMatches(expected: JamPendingPlayerBatch): Boolean =
        pendingBatch.compareAndSet(expected, null)

    fun evaluateTransportCommand(): JamSessionDecision = when {
        !isActive -> JamSessionDecision.ALLOW
        !canControlPlayback -> JamSessionDecision.DENY_HOST_ONLY
        else -> JamSessionDecision.ROUTED_TO_JAM
    }

    fun evaluatePlayerCommand(playerCommand: Int): JamPlayerCommandOutcome {
        if (!isActive) return JamPlayerCommandOutcome.ALLOW_DIRECT
        if (playerCommand in UNSUPPORTED_DIRECT_MUTATION_COMMANDS) {
            return if (canControlPlayback) {
                JamPlayerCommandOutcome.DENY_UNSUPPORTED_IN_JAM
            } else {
                JamPlayerCommandOutcome.DENY_PERMISSION
            }
        }
        if (playerCommand in TRANSPORT_COMMANDS) {
            return if (canControlPlayback) {
                JamPlayerCommandOutcome.ROUTE_VIA_FORWARDING_PLAYER
            } else {
                JamPlayerCommandOutcome.DENY_PERMISSION
            }
        }
        return JamPlayerCommandOutcome.ALLOW_DIRECT
    }

    fun playerCommandActionLabel(playerCommand: Int): String = when (playerCommand) {
        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
        Player.COMMAND_SEEK_BACK,
        Player.COMMAND_SEEK_FORWARD,
        Player.COMMAND_SEEK_TO_DEFAULT_POSITION -> "seek"
        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_NEXT -> "skip"
        Player.COMMAND_SEEK_TO_MEDIA_ITEM,
        Player.COMMAND_SET_MEDIA_ITEM,
        Player.COMMAND_CHANGE_MEDIA_ITEMS -> "change tracks or modify the queue"
        Player.COMMAND_SET_REPEAT_MODE -> "change repeat mode"
        Player.COMMAND_SET_SHUFFLE_MODE -> "change shuffle mode"
        Player.COMMAND_SET_SPEED_AND_PITCH -> "change playback speed"
        else -> "control playback"
    }

    /**
     * Filters [baseCommands] using the active Jam room role and mode while preserving all
     * read/metadata and volume commands unconditionally.
     */
    fun filterPlayerCommands(baseCommands: Player.Commands): Player.Commands {
        if (!isActive) return baseCommands
        val builder = baseCommands.buildUpon()
        for (command in UNSUPPORTED_DIRECT_MUTATION_COMMANDS) {
            builder.remove(command)
        }
        if (!canControlPlayback) {
            for (command in TRANSPORT_COMMANDS) {
                builder.remove(command)
            }
        }
        return builder.build()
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

    fun notifyUnsupportedInJam(actionLabel: String) {
        commandHandler?.onMediaUnsupportedInJam(actionLabel)
    }

    private fun mediaKeyActionLabel(keyCode: Int): String = when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_NEXT -> "skip"
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND -> "seek"
        else -> "control playback"
    }
}

/**
 * Forwarding wrapper passed to MediaLibrarySession so every direct MediaSession player command
 * enforces Jam permissions and routes permitted transport commands to [JamManager] without
 * directly mutating the single underlying ExoPlayer. Authoritative remote Jam updates and
 * pre-Jam session restores run directly on the raw ExoPlayer via MusicService's app-UID-only
 * `COMMAND_JAM_APPLY` handler.
 */
@UnstableApi
internal class JamGuardingPlayer(delegate: Player) : ForwardingPlayer(delegate) {

    private fun gateOrRun(actionLabel: String, onAllowed: () -> Unit, onInactive: () -> Unit) {
        when (JamMediaSessionGate.evaluateTransportCommand()) {
            JamSessionDecision.ALLOW -> onInactive()
            JamSessionDecision.DENY_HOST_ONLY -> JamMediaSessionGate.notifyPermissionBlocked(actionLabel)
            JamSessionDecision.ROUTED_TO_JAM -> onAllowed()
        }
    }

    private fun blockDirectMutationDuringJam(actionLabel: String, onInactive: () -> Unit) {
        when (JamMediaSessionGate.evaluateTransportCommand()) {
            JamSessionDecision.ALLOW -> onInactive()
            JamSessionDecision.DENY_HOST_ONLY -> JamMediaSessionGate.notifyPermissionBlocked(actionLabel)
            JamSessionDecision.ROUTED_TO_JAM -> JamMediaSessionGate.notifyUnsupportedInJam(actionLabel)
        }
    }

    override fun getAvailableCommands(): Player.Commands =
        JamMediaSessionGate.filterPlayerCommands(super.getAvailableCommands())

    override fun isCommandAvailable(command: Int): Boolean =
        availableCommands.contains(command)

    override fun prepare() = gateOrRun(
        "control playback",
        onAllowed = { /* Controlled by authoritative Jam state; do not mutate ExoPlayer locally. */ },
        onInactive = { super.prepare() }
    )

    override fun play() = gateOrRun(
        "control playback",
        onAllowed = { JamMediaSessionGate.dispatchPlay(wrappedPlayer.currentPosition) },
        onInactive = { super.play() }
    )

    override fun pause() = gateOrRun(
        "control playback",
        onAllowed = { JamMediaSessionGate.dispatchPause(wrappedPlayer.currentPosition) },
        onInactive = { super.pause() }
    )

    override fun setPlayWhenReady(playWhenReady: Boolean) = gateOrRun(
        "control playback",
        onAllowed = {
            if (playWhenReady) JamMediaSessionGate.dispatchPlay(wrappedPlayer.currentPosition)
            else JamMediaSessionGate.dispatchPause(wrappedPlayer.currentPosition)
        },
        onInactive = { super.setPlayWhenReady(playWhenReady) }
    )

    override fun stop() = gateOrRun(
        "control playback",
        onAllowed = { JamMediaSessionGate.dispatchPause(wrappedPlayer.currentPosition) },
        onInactive = { super.stop() }
    )

    override fun seekTo(positionMs: Long) = gateOrRun(
        "seek",
        onAllowed = { JamMediaSessionGate.dispatchSeekTo(positionMs) },
        onInactive = { super.seekTo(positionMs) }
    )

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) = gateOrRun(
        "seek",
        onAllowed = {
            if (mediaItemIndex == wrappedPlayer.currentMediaItemIndex) {
                JamMediaSessionGate.dispatchSeekTo(positionMs)
            } else {
                JamMediaSessionGate.notifyUnsupportedInJam("change tracks or modify the queue")
            }
        },
        onInactive = { super.seekTo(mediaItemIndex, positionMs) }
    )

    override fun seekToDefaultPosition() = gateOrRun(
        "seek",
        onAllowed = { JamMediaSessionGate.dispatchSeekTo(0L) },
        onInactive = { super.seekToDefaultPosition() }
    )

    override fun seekToDefaultPosition(mediaItemIndex: Int) = gateOrRun(
        "seek",
        onAllowed = {
            if (mediaItemIndex == wrappedPlayer.currentMediaItemIndex) {
                JamMediaSessionGate.dispatchSeekTo(0L)
            } else {
                JamMediaSessionGate.notifyUnsupportedInJam("change tracks or modify the queue")
            }
        },
        onInactive = { super.seekToDefaultPosition(mediaItemIndex) }
    )

    override fun seekForward() = gateOrRun(
        "seek",
        onAllowed = {
            val target = (wrappedPlayer.currentPosition + wrappedPlayer.seekForwardIncrement).coerceAtLeast(0L)
            JamMediaSessionGate.dispatchSeekTo(target)
        },
        onInactive = { super.seekForward() }
    )

    override fun seekBack() = gateOrRun(
        "seek",
        onAllowed = {
            val target = (wrappedPlayer.currentPosition - wrappedPlayer.seekBackIncrement).coerceAtLeast(0L)
            JamMediaSessionGate.dispatchSeekTo(target)
        },
        onInactive = { super.seekBack() }
    )

    override fun seekToNext() = gateOrRun(
        "skip",
        onAllowed = { JamMediaSessionGate.dispatchSkipNext() },
        onInactive = { super.seekToNext() }
    )

    override fun seekToNextMediaItem() = gateOrRun(
        "skip",
        onAllowed = { JamMediaSessionGate.dispatchSkipNext() },
        onInactive = { super.seekToNextMediaItem() }
    )

    override fun seekToPrevious() = gateOrRun(
        "control playback",
        onAllowed = { JamMediaSessionGate.dispatchSkipPrevious(wrappedPlayer.currentPosition) },
        onInactive = { super.seekToPrevious() }
    )

    override fun seekToPreviousMediaItem() = gateOrRun(
        "control playback",
        onAllowed = { JamMediaSessionGate.dispatchSkipPrevious(wrappedPlayer.currentPosition) },
        onInactive = { super.seekToPreviousMediaItem() }
    )

    override fun setRepeatMode(repeatMode: Int) =
        blockDirectMutationDuringJam("change repeat mode") { super.setRepeatMode(repeatMode) }

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) =
        blockDirectMutationDuringJam("change shuffle mode") { super.setShuffleModeEnabled(shuffleModeEnabled) }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) =
        blockDirectMutationDuringJam("change playback speed") { super.setPlaybackParameters(playbackParameters) }

    override fun setPlaybackSpeed(speed: Float) =
        blockDirectMutationDuringJam("change playback speed") { super.setPlaybackSpeed(speed) }

    override fun setMediaItem(mediaItem: MediaItem) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.setMediaItem(mediaItem) }

    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.setMediaItem(mediaItem, startPositionMs) }

    override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.setMediaItem(mediaItem, resetPosition) }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.setMediaItems(mediaItems) }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.setMediaItems(mediaItems, resetPosition) }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.setMediaItems(mediaItems, startIndex, startPositionMs) }

    override fun addMediaItem(mediaItem: MediaItem) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.addMediaItem(mediaItem) }

    override fun addMediaItem(index: Int, mediaItem: MediaItem) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.addMediaItem(index, mediaItem) }

    override fun addMediaItems(mediaItems: MutableList<MediaItem>) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.addMediaItems(mediaItems) }

    override fun addMediaItems(index: Int, mediaItems: MutableList<MediaItem>) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.addMediaItems(index, mediaItems) }

    override fun replaceMediaItem(index: Int, mediaItem: MediaItem) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.replaceMediaItem(index, mediaItem) }

    override fun replaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: MutableList<MediaItem>) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.replaceMediaItems(fromIndex, toIndex, mediaItems) }

    override fun removeMediaItem(index: Int) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.removeMediaItem(index) }

    override fun removeMediaItems(fromIndex: Int, toIndex: Int) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.removeMediaItems(fromIndex, toIndex) }

    override fun moveMediaItem(currentIndex: Int, newIndex: Int) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.moveMediaItem(currentIndex, newIndex) }

    override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.moveMediaItems(fromIndex, toIndex, newIndex) }

    override fun clearMediaItems() =
        blockDirectMutationDuringJam("change tracks or modify the queue") { super.clearMediaItems() }
}
