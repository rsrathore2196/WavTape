package com.example.search

import android.content.Context
import android.os.PowerManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.request.SuccessResult
import com.example.data.model.MusicTrack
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
        val network = runCatching {
            val manager = app.getSystemService(ConnectivityManager::class.java)
            manager?.getNetworkCapabilities(manager.activeNetwork)
        }.getOrNull()
        val powerSave = runCatching {
            app.getSystemService(PowerManager::class.java)?.isPowerSaveMode ?: true
        }.getOrDefault(true)
        val isOnline = network?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val isMetered = network?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
        return Environment(
            isOnline = isOnline,
            isMetered = isMetered,
            isPowerSaveMode = powerSave,
            isPlaybackBuffering = runCatching { isPlaybackBuffering() }.getOrDefault(false)
        )
    }

    suspend fun prepareTopResultArtworkIfAllowed(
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
        val request = ImageRequest.Builder(app)
            .data(coverUrl)
            .size(256, 256)
            .build()
        return executeArtwork { app.imageLoader.execute(request) }
    }
    internal suspend fun executeArtwork(load: suspend () -> ImageResult): Boolean = try {
        load() is SuccessResult
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
}
