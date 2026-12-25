package com.example.jam

import android.content.Context
import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogNames
import com.example.data.repository.MusicRepository
import com.example.data.repository.TrackUnavailableException
import com.example.performance.AppDispatchers
import com.example.playback.PlaybackMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.abs

internal sealed interface JamTrackResolutionResult {
    data class Resolved(
        val track: MusicTrack,
        val playbackMode: PlaybackMode = PlaybackMode.BEST_QUALITY
    ) : JamTrackResolutionResult
    data class Failed(
        val status: JamTrackResolutionStatus,
        val reason: String
    ) : JamTrackResolutionResult
}

internal interface JamTrackResolver {
    suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult
}

/**
 * Resolves a source-independent JamTrackDescriptor independently on each participant's device
 * using WavTape's existing MusicRepository and playback resolution infrastructure.
 * Never transmits or accepts streaming URLs, cookies, or local file paths over the backend.
 */
internal class DefaultJamTrackResolver(
    private val context: Context,
    private val repository: MusicRepository
) : JamTrackResolver {

    override suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult =
        withContext(AppDispatchers.Io) {
            if (descriptor.localOnly == true || descriptor.provider.equals("local", ignoreCase = true)) {
                return@withContext JamTrackResolutionResult.Failed(
                    status = JamTrackResolutionStatus.LOCAL_ONLY,
                    reason = "This track is stored locally on another participant's device."
                )
            }

            try {
                // 1. Direct provider match when we have a stable provider track ID.
                val directCandidate = buildDirectCandidate(descriptor)
                if (directCandidate != null) {
                    try {
                        val started = repository.resolvePlaybackStart(directCandidate)
                        if (started.track.audioUrl.isNotBlank()) {
                            return@withContext JamTrackResolutionResult.Resolved(started.track, started.mode)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: TrackUnavailableException) {
                        // Fall through to cross-source search match.
                    } catch (_: Exception) {
                        // Fall through to cross-source search match.
                    }
                }

                // 2. Cross-source fallback search using ISRC / title + primary artist.
                val primaryArtist = descriptor.artists.firstOrNull().orEmpty()
                val query = listOf(descriptor.title, primaryArtist)
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                    .trim()
                if (query.isBlank()) {
                    return@withContext JamTrackResolutionResult.Failed(
                        status = JamTrackResolutionStatus.UNAVAILABLE,
                        reason = "Track metadata is incomplete."
                    )
                }

                val results = repository.search(query, context).songs
                val best = pickBestMatch(descriptor, results)
                    ?: return@withContext JamTrackResolutionResult.Failed(
                        status = JamTrackResolutionStatus.UNAVAILABLE,
                        reason = "Couldn't find '${descriptor.title}' on available sources."
                    )

                val started = repository.resolvePlaybackStart(best)
                if (started.track.audioUrl.isBlank()) {
                    return@withContext JamTrackResolutionResult.Failed(
                        status = JamTrackResolutionStatus.UNAVAILABLE,
                        reason = "No playable stream available for '${descriptor.title}'."
                    )
                }
                JamTrackResolutionResult.Resolved(started.track, started.mode)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unavail: TrackUnavailableException) {
                val msg = unavail.message.orEmpty()
                val regionBlocked = msg.contains("region", ignoreCase = true) ||
                    msg.contains("country", ignoreCase = true) ||
                    msg.contains("geo", ignoreCase = true)
                JamTrackResolutionResult.Failed(
                    status = if (regionBlocked) JamTrackResolutionStatus.REGION_RESTRICTED
                    else JamTrackResolutionStatus.UNAVAILABLE,
                    reason = if (regionBlocked) "Track is restricted in your region."
                    else "Track is unavailable right now."
                )
            } catch (_: IOException) {
                JamTrackResolutionResult.Failed(
                    status = JamTrackResolutionStatus.ERROR,
                    reason = "Network error while resolving track."
                )
            } catch (_: Exception) {
                JamTrackResolutionResult.Failed(
                    status = JamTrackResolutionStatus.ERROR,
                    reason = "Couldn't resolve '${descriptor.title}'."
                )
            }
        }

    private fun buildDirectCandidate(descriptor: JamTrackDescriptor): MusicTrack? {
        val id = when {
            descriptor.provider == "youtube_music" -> {
                val raw = descriptor.providerTrackId?.removePrefix("yt_")
                    ?: descriptor.trackId.takeIf { it.startsWith("yt_") }?.removePrefix("yt_")
                    ?: return null
                "yt_$raw"
            }
            descriptor.provider == "jiosaavn" -> {
                val raw = descriptor.providerTrackId?.removePrefix("online_")
                    ?: descriptor.trackId.takeIf { it.startsWith("online_") }?.removePrefix("online_")
                    ?: return null
                "online_$raw"
            }
            descriptor.trackId.startsWith("yt_") || descriptor.trackId.startsWith("online_") -> descriptor.trackId
            else -> return null
        }

        return MusicTrack(
            id = id,
            title = descriptor.title,
            artist = descriptor.artistDisplay,
            album = descriptor.album.orEmpty(),
            durationMs = descriptor.durationMs ?: 0L,
            coverUrl = descriptor.artworkUrl.orEmpty(),
            audioUrl = "",
            source = if (id.startsWith("yt_")) "YOUTUBE" else "JIOSAAVN",
            isrc = descriptor.isrc.orEmpty(),
            year = descriptor.year?.toString().orEmpty(),
            primaryArtists = descriptor.artists
        )
    }

    internal fun pickBestMatch(descriptor: JamTrackDescriptor, candidates: List<MusicTrack>): MusicTrack? {
        if (candidates.isEmpty()) return null
        val targetIsrc = descriptor.isrc?.uppercase()
        if (!targetIsrc.isNullOrBlank()) {
            candidates.firstOrNull { it.isrc.equals(targetIsrc, ignoreCase = true) }?.let { return it }
        }
        val targetTitle = CatalogNames.normalize(descriptor.title)
        val targetArtist = CatalogNames.normalize(descriptor.artists.firstOrNull().orEmpty())
        val targetDuration = descriptor.durationMs ?: 0L

        return candidates.maxByOrNull { candidate ->
            var score = 0
            val candTitle = CatalogNames.normalize(candidate.cleanTitle.ifBlank { candidate.title })
            val candArtist = CatalogNames.normalize(candidate.artist)
            if (candTitle == targetTitle) score += 60
            else score += CatalogNames.score(descriptor.title, candidate.title) / 2
            if (targetArtist.isNotEmpty() && candArtist.contains(targetArtist)) score += 30
            if (targetDuration > 0L && candidate.durationMs > 0L) {
                val diff = abs(candidate.durationMs - targetDuration)
                when {
                    diff <= 3_000L -> score += 20
                    diff <= 8_000L -> score += 10
                    diff > 30_000L -> score -= 20
                }
            }
            if (candidate.id == descriptor.trackId) score += 40
            score
        }?.takeIf { candidate ->
            val candTitle = CatalogNames.normalize(candidate.cleanTitle.ifBlank { candidate.title })
            candTitle == targetTitle || CatalogNames.score(descriptor.title, candidate.title) >= 40
        }
    }
}
