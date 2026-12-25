package com.example.jam

import com.example.data.model.MusicTrack
import com.example.playback.PlaybackMode

/**
 * Callback interface invoked by PlaybackManager when the local user performs a transport
 * action while a Jam session is active. Never invoked when JamManager itself applies a remote update.
 */
interface JamLocalCommandListener {
    fun onLocalPlayPause(willPlay: Boolean, positionMs: Long)
    fun onLocalSeek(positionMs: Long)
    fun onLocalSkipNext()
    fun onLocalSkipPrevious(currentPositionMs: Long)
    fun onLocalTrackSelected(track: MusicTrack)
    fun onLocalTrackEnded(trackId: String)
    fun onLocalPlaybackLoaded(trackId: String) {}
    fun onLocalPlaybackApplyFailed(trackId: String?, reason: String) {}
}

/**
 * Thin playback abstraction implemented by WavTape's existing PlaybackManager.
 * Guarantees Jam reuses the single existing ExoPlayer/MediaController instance.
 */
interface JamPlaybackBridge {
    fun setLocalCommandListener(listener: JamLocalCommandListener?)
    fun captureOriginalSessionForJam() {}
    fun restoreOriginalSessionAfterJam() {}
    fun playResolvedTrackForJam(
        track: MusicTrack,
        positionMs: Long,
        playImmediately: Boolean,
        playbackRate: Float = 1f
    )
    fun playResolvedTrackForJam(
        track: MusicTrack,
        positionMs: Long,
        playImmediately: Boolean,
        playbackRate: Float = 1f,
        playbackMode: PlaybackMode = PlaybackMode.BEST_QUALITY
    ) {
        playResolvedTrackForJam(track, positionMs, playImmediately, playbackRate)
    }
    fun setPlayingForJam(playing: Boolean, positionMs: Long? = null, playbackRate: Float? = null)
    fun seekForJam(positionMs: Long)
    fun setPlaybackSpeedForJam(speed: Float)
    fun currentTrack(): MusicTrack?
    fun currentTrackId(): String?
    fun confirmedLoadedTrackId(): String? = null
    fun isTrackPendingForJam(trackId: String): Boolean = false
    fun isPlaying(): Boolean
    fun isBuffering(): Boolean
    fun currentPositionMs(): Long
}
