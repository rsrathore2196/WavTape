package com.example.jam

import com.example.data.model.MusicTrack
import com.example.playback.PlaybackMode

/**
 * Callback interface invoked by PlaybackManager for Jam-bound actions. Transport ownership is
 * declared separately because an empty room must leave local playback under normal control.
 */
interface JamLocalCommandListener {
    /** Whether Jam owns transport and natural-end handling for the currently selected track. */
    fun ownsJamPlayback(): Boolean = true
    /** Whether selecting a new track should route through Jam instead of playing locally. */
    fun shouldRouteLocalTrackSelectionToJam(): Boolean = ownsJamPlayback()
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
