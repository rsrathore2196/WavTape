package com.example.data.remote

import com.example.performance.AppDispatchers

import android.content.Context
import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogNames
import com.example.data.repository.RecordingIdentity
import com.example.data.repository.StreamResolver
import com.example.recommendation.OriginalMusicFilter
import com.example.search.SearchPersonalizationProfile
import com.example.search.SearchRanking
import com.example.search.SearchDiscoverySession
import com.example.search.SearchAuthenticationExpired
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

/** YouTube-first song catalog with a provider-failure fallback. The browser adds policy-gated, verified Archive files independently. */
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
        val catalogueSongIds: Set<String> = emptySet(),
        val standardRequested: Boolean = true,
        val nativePositions: Map<String, Int> = emptyMap(),
        val videoIds: Set<String> = emptySet()
    )

    suspend fun searchPage(query: String, standardPage: Int? = 1,
        youtubeContinuation: String? = null, fetchYouTube: Boolean = true, limit: Int = 10,
        youtubeVideoContinuation: String? = null, fetchYouTubeVideos: Boolean = true,
        searchYouTube: suspend (String, String?, YouTubeMusicApiService.SearchFilter) -> YouTubeMusicApiService.SongSearchPage =
            { text, token, filter -> YouTubeMusicApiService.searchMusicPage(text, token, filter) },
        searchStandard: suspend (String, Int, Int) -> OnlineMusicApiService.SongSearchPage =
            { text, count, page -> OnlineMusicApiService.searchSongPage(text, limit = count, page = page) }
    ): SearchPage = withContext(AppDispatchers.CpuBounded) {
        // Search the user's words verbatim; playback title cleanup is not a search query policy.
        val text = query.trim()
        if (text.isBlank()) return@withContext SearchPage(emptyList(), null, null)
        supervisorScope {
            suspend fun <T> request(block: suspend () -> T): T? = try {
                withTimeoutOrNull(12_000L) { requests.withPermit { block() } }
            } catch (e: TimeoutCancellationException) { coroutineContext.ensureActive(); null }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            // A successful but empty/unusable page also needs catalog fallback.
            // Never replay Jio's first page after a later YouTube continuation fails.
            val songs = async { if (fetchYouTube) request {
                withContext(AppDispatchers.Io) { searchYouTube(text, youtubeContinuation, YouTubeMusicApiService.SearchFilter.SONGS) }
            } else null }
            val videos = async { if (fetchYouTubeVideos) request {
                withContext(AppDispatchers.Io) { searchYouTube(text, youtubeVideoContinuation, YouTubeMusicApiService.SearchFilter.VIDEOS) }
            } else null }
            val songPage = songs.await()
            val videoPage = videos.await()
            val youtubeTracks = rankTracks(query, songPage?.tracks.orEmpty() + videoPage?.tracks.orEmpty())
            val useStandard = youtubeTracks.isEmpty() && standardPage != null
            val standard = if (useStandard) request {
                withContext(AppDispatchers.Io) { searchStandard(text, limit, requireNotNull(standardPage)) }
            } else null
            SearchPage(youtubeTracks.ifEmpty { rankTracks(query, standard?.tracks.orEmpty()) },
                standard?.nextPage, songPage?.continuation, useStandard && standard == null,
                fetchYouTube && songPage == null, videoPage?.continuation, fetchYouTubeVideos && videoPage == null)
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

    /** Merge equivalent providers, but keep distinct YouTube uploads as the provider returned them. */
    fun mergeTracks(tracks: List<MusicTrack>): List<MusicTrack> {
        val result = mutableListOf<MusicTrack>()
        val identities = mutableListOf<RecordingIdentity.Signature>()
        for (track in tracks) {
            if (isArchiveResult(track) ||
                track.id.startsWith("xtreme_") || track.audioUrl.contains("soundhelix", true)) continue
            val identity = RecordingIdentity.signature(track)
            val existing = result.indices.firstOrNull { result[it].id == track.id ||
                result[it].source != "LOCAL" && track.source != "LOCAL" &&
                !(result[it].id.startsWith("yt_") && track.id.startsWith("yt_")) &&
                RecordingIdentity.same(identities[it], identity, requireAlbum = true) }
            if (existing == null) { result.add(track); identities.add(identity) }
            else if (providerRank(track) < providerRank(result[existing])) {
                result[existing] = track; identities[existing] = identity
            }
        }
        return result
    }

    fun rankTracks(query: String, tracks: List<MusicTrack>, includeArchive: Boolean = false,
        deduplicateRecordings: Boolean = true): List<MusicTrack> =
        (if (deduplicateRecordings) mergeTracks(tracks) +
            if (includeArchive) tracks.filter(::isArchiveResult).distinctBy { it.id } else emptyList()
        else tracks.filter { includeArchive || !isArchiveResult(it) }.distinctBy { it.id })
        .mapNotNull { track ->
            val relevance = maxOf(CatalogNames.score(query, track.title, listOf(track.artist, track.album)),
                CatalogNames.score(StreamResolver.extractCleanTitle(query),
                    StreamResolver.extractCleanTitle(track.title, track.artist), listOf(track.artist, track.album)),
                // YouTube already matched/corrected these results. Uploaders need not be
                // the credited artist, and translated titles need not repeat every query word.
                if (track.id.startsWith("yt_")) 1 else 0)
            if (relevance <= 0) null else track to (relevance * 10 + OriginalMusicFilter.searchPreferenceScore(track, query))
        }.sortedWith(compareByDescending<Pair<MusicTrack, Int>> { it.second }
            .thenBy { providerRank(it.first) }).map { it.first }

    private val discoveryRequests = Semaphore(2)

    internal suspend fun discoveryPage(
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
        session: SearchDiscoverySession = SearchDiscoverySession.Anonymous,
        retryStandard: Boolean = false,
        onNativePartial: (suspend (SearchPage) -> Unit)? = null,
        searchYouTube: suspend (String, String?, YouTubeMusicApiService.SearchFilter) -> YouTubeMusicApiService.SongSearchPage =
            { text, token, filter ->
                YouTubeMusicApiService.discoverMusicPage(
                    query = text,
                    continuation = token,
                    filter = filter,
                    countryCode = countryCode,
                    languageCode = languageCode,
                    session = session
                )
            },
        searchStandard: suspend (String, Int, Int) -> OnlineMusicApiService.SongSearchPage =
            { text, count, page -> OnlineMusicApiService.searchSongPage(text, limit = count, page = page) }
    ): SearchPage = withContext(AppDispatchers.CpuBounded) {
        // Search the user's words verbatim; playback title cleanup is not a search query policy.
        val text = query.trim()
        if (text.isBlank()) return@withContext SearchPage(emptyList(), null, null)
        kotlinx.coroutines.coroutineScope {
            suspend fun <T> request(block: suspend () -> T): T? = try {
                withTimeoutOrNull(12_000L) { discoveryRequests.withPermit { block() } }
            } catch (e: TimeoutCancellationException) {
                coroutineContext.ensureActive()
                null
            } catch (e: SearchAuthenticationExpired) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }

            val songs = if (fetchYouTube) async {
                request { withContext(AppDispatchers.Io) {
                    searchYouTube(text, youtubeContinuation, YouTubeMusicApiService.SearchFilter.SONGS)
                } }
            } else null
            val videos = if (fetchYouTubeVideos) async {
                request { withContext(AppDispatchers.Io) {
                    searchYouTube(text, youtubeVideoContinuation, YouTubeMusicApiService.SearchFilter.VIDEOS)
                } }
            } else null

            fun nativeSnapshot(songPage: YouTubeMusicApiService.SongSearchPage?,
                videoPage: YouTubeMusicApiService.SongSearchPage?): SearchPage {
                val catalogueIds = songPage?.catalogueSongIds.orEmpty() + videoPage?.catalogueSongIds.orEmpty()
                val videoIds = videoPage?.tracks.orEmpty().mapTo(mutableSetOf()) { it.id } - catalogueIds
                val positions = (songPage?.tracks.orEmpty().mapIndexed { index, track -> track.id to index } +
                    videoPage?.tracks.orEmpty().mapIndexed { index, track -> track.id to index })
                    .distinctBy { it.first }.toMap()
                return SearchPage(
                    tracks = rankDiscoveryTracks(query, songPage?.tracks.orEmpty() + videoPage?.tracks.orEmpty(),
                        versionsOnly = versionsOnly, personalization = personalization,
                        catalogueSongIds = catalogueIds, nativePositions = positions, videoIds = videoIds),
                    standardNext = standardPage, youtubeNext = songPage?.continuation,
                    youtubeVideoNext = videoPage?.continuation, catalogueSongIds = catalogueIds,
                    standardRequested = false, nativePositions = positions, videoIds = videoIds
                )
            }

            var published: List<MusicTrack> = emptyList()
            suspend fun publish(page: SearchPage) {
                if (onNativePartial != null && page.tracks.isNotEmpty() && page.tracks != published) {
                    coroutineContext.ensureActive()
                    onNativePartial(page)
                    published = page.tracks
                }
            }
            if (onNativePartial != null && songs != null && videos != null) {
                val first = kotlinx.coroutines.selects.select<SearchPage> {
                    songs.onAwait { nativeSnapshot(it, null) }
                    videos.onAwait { nativeSnapshot(null, it) }
                }
                publish(first)
            }
            val songPage = songs?.await()
            val videoPage = videos?.await()
            val native = nativeSnapshot(songPage, videoPage)
            publish(native)

            val songFailed = fetchYouTube && songPage == null
            val videoFailed = fetchYouTubeVideos && videoPage == null
            val useStandard = standardPage != null && (retryStandard || SearchRanking.shouldFallbackToStandardCatalog(
                query, native.tracks, limit, youtubeFailed = songFailed || videoFailed,
                catalogueSongIds = native.catalogueSongIds, videoIds = native.videoIds
            ))
            val standard = if (useStandard) request {
                withContext(AppDispatchers.Io) { searchStandard(text, limit, standardPage) }
            } else null

            val mergedRanked = if (standard != null && standard.tracks.isNotEmpty()) {
                rankDiscoveryTracks(
                    query = query,
                    tracks = songPage?.tracks.orEmpty() + videoPage?.tracks.orEmpty() + standard.tracks,
                    deduplicateRecordings = true,
                    versionsOnly = versionsOnly,
                    personalization = personalization,
                    catalogueSongIds = native.catalogueSongIds,
                    nativePositions = native.nativePositions,
                    videoIds = native.videoIds
                )
            } else {
                native.tracks
            }

            native.copy(
                tracks = mergedRanked,
                standardNext = standard?.nextPage,
                standardFailed = useStandard && standard == null,
                youtubeFailed = songFailed,
                youtubeVideoFailed = videoFailed,
                standardRequested = useStandard
            )
        }
    }

    internal fun rankDiscoveryTracks(
        query: String,
        tracks: List<MusicTrack>,
        includeArchive: Boolean = false,
        deduplicateRecordings: Boolean = true,
        versionsOnly: Boolean = false,
        personalization: SearchPersonalizationProfile = SearchPersonalizationProfile.EMPTY,
        catalogueSongIds: Set<String> = emptySet(),
        nativePositions: Map<String, Int>? = null,
        videoIds: Set<String> = emptySet()
    ): List<MusicTrack> = SearchRanking.rankTracks(
        query = query,
        tracks = tracks,
        includeArchive = includeArchive,
        deduplicateRecordings = deduplicateRecordings,
        versionsOnly = versionsOnly,
        personalization = personalization,
        catalogueSongIds = catalogueSongIds,
        nativePositions = nativePositions,
        videoIds = videoIds,
        providerRank = ::providerRank,
        isArchive = ::isArchiveResult
    )
}
