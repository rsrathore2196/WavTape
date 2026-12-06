package com.example.ui.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import coil.imageLoader
import coil.request.SuccessResult
import com.example.data.local.MusicDatabase
import com.example.data.model.MusicTrack
import com.example.data.remote.resolveNativeSongCover
import com.example.data.repository.ArtistPhotoRepository
import com.example.data.repository.CatalogArtist
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

/** Use the same artwork rendition fallback as the player, including for blank history URLs. */
internal suspend fun listeningCoverUrl(track: MusicTrack): String? = try {
    withTimeoutOrNull(5_000L) { resolveNativeSongCover(track, "") }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

internal suspend fun listeningArtistPhotoUrl(context: Context, artist: CatalogArtist, failedUrl: String = ""): String? {
    if (failedUrl.isNotBlank() && failedUrl == ArtistPhotoRepository.initialPhoto(artist)) {
        ArtistPhotoRepository.rejectPhoto(failedUrl)
    }
    return try {
        withTimeoutOrNull(5_000L) { ArtistPhotoRepository.photo(context, artist) }?.takeUnless { it == failedUrl }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

internal suspend fun loadListeningArtwork(
    context: Context,
    url: String,
    size: Int,
    track: MusicTrack? = null,
    savedCover: String? = null,
    artist: CatalogArtist? = null
): Bitmap? = withContext(AppDispatchers.Io) {
    suspend fun decode(source: String, videoFallback: Boolean): Bitmap? {
        if (source.isBlank() && !videoFallback) return null
        return try {
            val request = buildOptimizedImageRequest(context, source, size, track,
                preferStableArtwork = false, allowVideoFallback = videoFallback)
                .newBuilder().size(size).allowHardware(false).bitmapConfig(Bitmap.Config.ARGB_8888).build()
            val image = withTimeoutOrNull(2_500L) { context.imageLoader.execute(request) } as? SuccessResult
            (image?.drawable as? BitmapDrawable)?.bitmap
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    val tried = mutableSetOf<String>()
    suspend fun tryUrl(candidate: String?): Bitmap? =
        if (!candidate.isNullOrBlank() && tried.add(candidate)) decode(candidate, false) else null

    tryUrl(url)?.let { return@withContext it }
    if (artist != null) tryUrl(listeningArtistPhotoUrl(context, artist, url))?.let { return@withContext it }
    if (track == null || track.id.isBlank()) return@withContext null
    tryUrl(track.coverUrl)?.let { return@withContext it }
    val stored = savedCover ?: try {
        MusicDatabase.getDatabase(context).musicDao().getTrackById(track.id)?.coverUrl
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    tryUrl(stored)?.let { return@withContext it }
    tryUrl(listeningCoverUrl(track))?.let { return@withContext it }
    if (track.id.startsWith("yt_")) decode("", true) else null
}
