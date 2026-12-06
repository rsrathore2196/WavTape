package com.example.data.remote

import android.content.Context
import com.example.data.model.MusicTrack
import com.example.data.repository.RecordingIdentity
import com.example.performance.AppDispatchers
import com.example.search.SearchPersonalizationProfile
import com.example.search.SearchRanking
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

data class RoutedSearchResult(val tracks: List<MusicTrack>, val isLossless: Boolean)

/**
 * YouTube-first song catalog with intelligent JioSaavn fallback and deterministic hybrid ranking.
 * Activates JioSaavn fallback when YouTube returns empty, insufficient, irrelevant, or low-confidence results,
 * and merges equivalent recordings via RecordingIdentity while preserving distinct versions.
 */
object AudioRoutingService {
    private val requests = Semaphore(2)

    data class SearchPage(
        val tracks: List<MusicTrack>,
        val standardNext: Int?,
        val youtubeNext: String?,
        val standardFailed: Boolean = false,
        val youtubeFailed: Boolean = false,
        val youtubeVideoNext: String? = null,
        val youtubeVideoFailed: Boolean = false,
        val catalogueSongIds: Set<String> = emptySet()
    )

    suspend fun searchPage(
        query: String,
        standardPage: Int? = 1,
        youtubeContinuation: String? = null,
        fetchYouTube: Boolean = true,
        limit: Int = 10,
        youtubeVideoContinuation: String? = null,
        fetchYouTubeVideos: Boolean = true,
        versionsOnly: Boolean = false,
        personalization: SearchPersonalizationProfile = SearchPersonalizationProfile.EMPTY,
        countryCode: String? = null,
        languageCode: String? = null,
        useAccountSession: Boolean = false,
        searchYouTube: suspend (String, String?, YouTubeMusicApiService.SearchFilter) -> YouTubeMusicApiService.SongSearchPage =
            { text, token, filter ->
                YouTubeMusicApiService.searchMusicPage(
                    query = text,
                    continuation = token,
                    filter = filter,
                    countryCode = countryCode,
                    languageCode = languageCode,
                    useAccountSession = useAccountSession
                )
            },
        searchStandard: suspend (String, Int, Int) -> OnlineMusicApiService.SongSearchPage =
            { text, count, page -> OnlineMusicApiService.searchSongPage(text, limit = count, page = page) }
    ): SearchPage = withContext(AppDispatchers.CpuBounded) {
        // Search the user's words verbatim; playback title cleanup is not a search query policy.
        val text = query.trim()
        if (text.isBlank()) return@withContext SearchPage(emptyList(), null, null)
        supervisorScope {
            suspend fun <T> request(block: suspend () -> T): T? = try {
                withTimeoutOrNull(12_000L) { requests.withPermit { block() } }
            } catch (e: TimeoutCancellationException) {
                coroutineContext.ensureActive()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }

            val songs = async {
                if (fetchYouTube) request {
                    withContext(AppDispatchers.Io) {
                        searchYouTube(text, youtubeContinuation, YouTubeMusicApiService.SearchFilter.SONGS)
                    }
                } else null
            }
            val videos = async {
                if (fetchYouTubeVideos) request {
                    withContext(AppDispatchers.Io) {
                        searchYouTube(text, youtubeVideoContinuation, YouTubeMusicApiService.SearchFilter.VIDEOS)
                    }
                } else null
            }
            val songPage = songs.await()
            val videoPage = videos.await()
            val catalogueIds = songPage?.catalogueSongIds.orEmpty() + videoPage?.catalogueSongIds.orEmpty()
            val rawYoutube = songPage?.tracks.orEmpty() + videoPage?.tracks.orEmpty()
            val youtubeTracks = rankTracks(
                query = query,
                tracks = rawYoutube,
                versionsOnly = versionsOnly,
                personalization = personalization,
                catalogueSongIds = catalogueIds
            )
            // Activate JioSaavn fallback when YouTube returns empty, insufficient, irrelevant,
            // or low-confidence results (never replaying Jio's page 1 after later YT continuations).
            val isContinuationOnly = youtubeContinuation != null || youtubeVideoContinuation != null
            val useStandard = standardPage != null && (
                youtubeTracks.isEmpty() ||
                    (!isContinuationOnly && SearchRanking.shouldFallbackToStandardCatalog(
                        query = query,
                        youtubeTracks = youtubeTracks,
                        requestedLimit = limit,
                        versionsOnly = versionsOnly
                    ))
                )
            val standard = if (useStandard && standardPage != null) request {
                withContext(AppDispatchers.Io) { searchStandard(text, limit, standardPage) }
            } else null

            val mergedRanked = if (standard != null && standard.tracks.isNotEmpty()) {
                rankTracks(
                    query = query,
                    tracks = youtubeTracks + standard.tracks,
                    deduplicateRecordings = true,
                    versionsOnly = versionsOnly,
                    personalization = personalization,
                    catalogueSongIds = catalogueIds
                )
            } else {
                youtubeTracks
            }

            SearchPage(
                tracks = mergedRanked,
                standardNext = standard?.nextPage,
                youtubeNext = songPage?.continuation,
                standardFailed = useStandard && standard == null,
                youtubeFailed = fetchYouTube && songPage == null,
                youtubeVideoNext = videoPage?.continuation,
                youtubeVideoFailed = fetchYouTubeVideos && videoPage == null,
                catalogueSongIds = catalogueIds
            )
        }
    }

    @Suppress("UNUSED_PARAMETER") // Existing callers need no quality-specific route.
    suspend fun resolveSearchTracks(context: Context?, query: String, limit: Int = 25): RoutedSearchResult {
        val page = searchPage(query, limit = limit)
        return RoutedSearchResult(page.tracks, isLossless = false)
    }

    private fun providerRank(track: MusicTrack): Int = when {
        isArchiveResult(track) -> 2
        track.id.startsWith("yt_") -> 0
        track.id.startsWith("online_") -> 1
        else -> 2
    }

    internal fun isArchiveResult(track: MusicTrack): Boolean = track.id.startsWith("ia_") ||
        track.source.equals("INTERNET_ARCHIVE", true) || android.net.Uri.parse(track.audioUrl).host.orEmpty().let {
            it == "archive.org" || it.endsWith(".archive.org")
        }

    /** Merge equivalent providers using RecordingIdentity, preserving distinct versions and uploads. */
    fun mergeTracks(tracks: List<MusicTrack>): List<MusicTrack> {
        val result = mutableListOf<MusicTrack>()
        val identities = mutableListOf<RecordingIdentity.Signature>()
        for (track in tracks) {
            if (isArchiveResult(track) ||
                track.id.startsWith("xtreme_") || track.audioUrl.contains("soundhelix", true)) continue
            val identity = RecordingIdentity.signature(track)
            val existing = result.indices.firstOrNull {
                result[it].id == track.id ||
                    result[it].source != "LOCAL" && track.source != "LOCAL" &&
                    !(result[it].id.startsWith("yt_") && track.id.startsWith("yt_")) &&
                    RecordingIdentity.same(identities[it], identity, requireAlbum = true)
            }
            if (existing == null) {
                result.add(track)
                identities.add(identity)
            } else if (providerRank(track) < providerRank(result[existing])) {
                result[existing] = track
                identities[existing] = identity
            }
        }
        return result
    }

    fun rankTracks(
        query: String,
        tracks: List<MusicTrack>,
        includeArchive: Boolean = false,
        deduplicateRecordings: Boolean = true,
        versionsOnly: Boolean = false,
        personalization: SearchPersonalizationProfile = SearchPersonalizationProfile.EMPTY,
        catalogueSongIds: Set<String> = emptySet()
    ): List<MusicTrack> = SearchRanking.rankTracks(
        query = query,
        tracks = tracks,
        includeArchive = includeArchive,
        deduplicateRecordings = deduplicateRecordings,
        versionsOnly = versionsOnly,
        personalization = personalization,
        catalogueSongIds = catalogueSongIds,
        providerRank = ::providerRank,
        isArchive = ::isArchiveResult,
        mergeFn = ::mergeTracks
    )
}
