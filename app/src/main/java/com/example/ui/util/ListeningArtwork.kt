package com.example.ui.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import coil.imageLoader
import coil.request.SuccessResult
import com.example.data.local.LocalMusicCatalog
import com.example.data.local.MusicDatabase
import com.example.data.model.MusicTrack
import com.example.data.model.isLocalRecording
import com.example.data.remote.OnlineMusicApiService
import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.remote.resolveReplaySongCover
import com.example.data.remote.resolveNativeSongCover
import com.example.data.repository.ArtistPhotoRepository
import com.example.data.repository.CatalogArtist
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

/** Use the same artwork rendition fallback as the player, including for blank history URLs. */
internal suspend fun listeningCoverUrl(track: MusicTrack): String? = try {
    withTimeoutOrNull(9_000L) { resolveNativeSongCover(track, "") }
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
    artist: CatalogArtist? = null,
    onResolvedUrl: ((String) -> Unit)? = null
): Bitmap? = withContext(AppDispatchers.Io) {
    suspend fun decode(source: String, videoFallback: Boolean, decodeTrack: MusicTrack? = track): Bitmap? {
        if (source.isBlank() && !videoFallback) return null
        return try {
            val request = buildOptimizedImageRequest(context, source, size, decodeTrack,
                preferStableArtwork = false, allowVideoFallback = videoFallback)
                .newBuilder().size(size).allowHardware(false).bitmapConfig(Bitmap.Config.ARGB_8888).build()
            val image = withTimeoutOrNull(8_000L) { context.imageLoader.execute(request) } as? SuccessResult
            val bitmap = (image?.drawable as? BitmapDrawable)?.bitmap
            if (bitmap != null && onResolvedUrl != null) {
                val resolved = (image.request.data as? String)?.takeIf { it.isNotBlank() }
                if (resolved != null && resolved != url && (source != url || resolved != request.data)) {
                    onResolvedUrl(resolved)
                }
            }
            bitmap
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    val tried = mutableSetOf<String>()
    suspend fun tryUrl(candidate: String?, decodeTrack: MusicTrack? = track): Bitmap? =
        if (!candidate.isNullOrBlank() && tried.add(candidate)) decode(candidate, false, decodeTrack) else null

    tryUrl(url)?.let { return@withContext it }
    if (artist != null) tryUrl(listeningArtistPhotoUrl(context, artist, url))?.let { return@withContext it }
    if (track == null || track.id.isBlank()) {
        if (track != null) {
            tryUrl(track.coverUrl, track)?.let { return@withContext it }
            tryUrl(savedCover, track)?.let { return@withContext it }
        }
        val fallbackUrls = listOfNotNull(
            url.takeIf(String::isNotBlank),
            track?.coverUrl?.takeIf(String::isNotBlank),
            savedCover?.takeIf(String::isNotBlank)
        )
        if (fallbackUrls.isNotEmpty() && youtubeArtworkAlternatives(null, fallbackUrls).isNotEmpty()) {
            decode(fallbackUrls.first(), true, track)?.let { return@withContext it }
        }
        return@withContext null
    }
    tryUrl(track.coverUrl)?.let { return@withContext it }
    val savedEntity = try {
        MusicDatabase.getDatabase(context).musicDao().getTrackById(track.id)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    val resolvedTrack = if (savedEntity != null) {
        track.copy(
            title = track.title.ifBlank { savedEntity.title },
            artist = track.artist.ifBlank { savedEntity.artist },
            album = track.album.ifBlank { savedEntity.album },
            coverUrl = track.coverUrl.ifBlank { savedEntity.coverUrl },
            audioUrl = track.audioUrl.ifBlank { savedEntity.audioUrl },
            isrc = track.isrc.ifBlank { savedEntity.isrc }
        )
    } else track
    tryUrl(savedCover, resolvedTrack)?.let { return@withContext it }
    tryUrl(savedEntity?.coverUrl, resolvedTrack)?.let { return@withContext it }
    if (isLocalRecording(resolvedTrack.id)) {
        val localCover = try {
            LocalMusicCatalog.get(context).resolve(resolvedTrack)?.coverUrl
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        tryUrl(localCover, resolvedTrack)?.let { return@withContext it }
    }
    // Refresh only after saved artwork misses, and keep verification tied to the recording.
    val lookupTrack = resolvedTrack.copy(coverUrl = "")
    val refreshed = if (onResolvedUrl == null) listeningCoverUrl(lookupTrack) else {
        try {
            withTimeoutOrNull(9_000L) {
                if (resolvedTrack.id.startsWith("online_")) {
                    val catalogId = resolvedTrack.id.removePrefix("online_")
                    OnlineMusicApiService.fetchSongDetails(catalogId, forceRefresh = true)
                        ?.takeIf { it.id == resolvedTrack.id }?.coverUrl
                } else resolveReplaySongCover(lookupTrack, tried)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    tryUrl(refreshed, resolvedTrack)?.let { return@withContext it }
    val videoId = YouTubeAudioStreamService.videoIdFromReference(resolvedTrack.id, resolvedTrack.audioUrl)
    val fallbackTrack = if (videoId != null && !resolvedTrack.id.startsWith("yt_")) {
        resolvedTrack.copy(id = "yt_$videoId")
    } else resolvedTrack
    val fallbackUrls = listOfNotNull(
        url.takeIf(String::isNotBlank),
        resolvedTrack.coverUrl.takeIf(String::isNotBlank),
        savedCover?.takeIf(String::isNotBlank)
    )
    if (videoId != null || youtubeArtworkAlternatives(fallbackTrack.id, fallbackUrls).isNotEmpty()) {
        decode(fallbackUrls.firstOrNull().orEmpty(), true, fallbackTrack)
    } else null
}
