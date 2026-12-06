package com.example.search

import android.content.Context
import android.os.PowerManager
import coil.imageLoader
import coil.request.ImageRequest
import com.example.data.model.MusicTrack
import com.example.playback.NetworkConnectionType
import com.example.playback.NetworkQualityMonitor
import com.example.playback.PlaybackSourcePolicy

/**
 * Optional, non-invasive top-result preparation after a committed search.
 *
 * Strictly avoids modifying playback routing, stream resolution, source priority,
 * or downloading audio speculatively. Only pre-warms lightweight artwork metadata
 * for a single high-confidence playable top result when network, battery, playback,
 * and source-policy conditions are favorable.
 */
object TopResultPreparationPolicy {
    private const val MIN_CONFIDENCE_SCORE = 80

    data class Environment(
        val isOnline: Boolean,
        val isMetered: Boolean,
        val isPowerSaveMode: Boolean,
        val isPlaybackBuffering: Boolean
    )

    fun canPrepare(
        topTrack: MusicTrack?,
        confidenceScore: Int,
        policy: PlaybackSourcePolicy,
        env: Environment
    ): Boolean {
        if (topTrack == null) return false
        if (confidenceScore < MIN_CONFIDENCE_SCORE) return false
        if (topTrack.coverUrl.isBlank()) return false
        if (!policy.online || !env.isOnline) return false
        if (env.isMetered) return false
        if (env.isPowerSaveMode) return false
        if (env.isPlaybackBuffering) return false
        return true
    }

    fun inspectEnvironment(
        context: Context?,
        isPlaybackBuffering: () -> Boolean
    ): Environment {
        val app = context?.applicationContext ?: return Environment(
            isOnline = false,
            isMetered = true,
            isPowerSaveMode = true,
            isPlaybackBuffering = true
        )
        val networkType = runCatching {
            NetworkQualityMonitor.getInstance(app).snapshot().connectionType
        }.getOrDefault(NetworkConnectionType.OFFLINE)
        val powerSave = runCatching {
            app.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
        }.getOrDefault(false)
        val isOnline = networkType != NetworkConnectionType.OFFLINE
        val isMetered = networkType != NetworkConnectionType.UNMETERED_WIFI_OR_ETHERNET
        return Environment(
            isOnline = isOnline,
            isMetered = isMetered,
            isPowerSaveMode = powerSave,
            isPlaybackBuffering = runCatching { isPlaybackBuffering() }.getOrDefault(false)
        )
    }

    fun prepareTopResultArtworkIfAllowed(
        context: Context?,
        topTrack: MusicTrack?,
        confidenceScore: Int,
        policy: PlaybackSourcePolicy,
        isPlaybackBuffering: () -> Boolean
    ): Boolean {
        val app = context?.applicationContext ?: return false
        val env = inspectEnvironment(app, isPlaybackBuffering)
        if (!canPrepare(topTrack, confidenceScore, policy, env)) return false
        val coverUrl = topTrack?.coverUrl?.takeIf { it.startsWith("https://") } ?: return false
        runCatching {
            val request = ImageRequest.Builder(app)
                .data(coverUrl)
                .size(256, 256)
                .build()
            app.imageLoader.enqueue(request)
        }
        return true
    }
}
