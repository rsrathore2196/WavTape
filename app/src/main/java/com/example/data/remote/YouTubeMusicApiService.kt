package com.example.data.remote

import com.example.performance.AppDispatchers

import android.util.Log
import com.example.data.model.MusicTrack
import com.metrolist.innertubex.models.YouTubeClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

object YouTubeMusicApiService {
    private const val TAG = "YouTubeMusicApiService"
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }
    data class SongSearchPage(
        val tracks: List<MusicTrack>,
        val continuation: String?,
        val artistCredits: Map<String, List<String>> = emptyMap(),
        val catalogueSongIds: Set<String> = emptySet(),
        val ambiguousTrackIds: Set<String> = emptySet()
    )
    enum class SearchFilter(val params: String) {
        SONGS("EgWKAQIIAWoKEAkQBRAKEAMQBA=="),
        VIDEOS("EgWKAQIQAWoKEAkQChAFEAMQBA==")
    }

    data class RecordingYouTubeMetadata(
        val videoId: String,
        val musicVideoType: String,
        val title: String,
        val artistCredits: List<com.example.data.model.TrackArtistCredit>,
        val album: String,
        val durationMs: Long,
        val coverUrl: String
    ) {
        val isCatalogueAudioTrack: Boolean
            get() = musicVideoType == YOUTUBE_AUDIO_TRACK ||
                (musicVideoType.isBlank() && artistCredits.any { it.verified } &&
                    album.isNotBlank() && album.lowercase(java.util.Locale.ROOT) !in setOf(
                        "unknown", "unknown album", "single", "youtube music", "youtube playlist", "online stream"
                    ))
    }

    private val recordingMetaCache = android.util.LruCache<String, RecordingYouTubeMetadata>(512)
    /** Bounded cooldown cache for failed/unresolved recording metadata lookups to avoid repeated retries. */
    private val recordingMetaMissCache = android.util.LruCache<String, Long>(512)
    private val recordingMetaLocks = Array(8) { Mutex() }
    /** Bounded verification cache for artist candidates missing explicit pageType (positive & rejected channels). */
    private val verifiedArtistChannelCache = android.util.LruCache<String, Pair<Long, com.example.data.repository.CatalogArtist?>>(256)
    /** Bounded cache of verified non-duplicate homonym artist pairs to prevent repeated profile probes. */
    private val nonDuplicateArtistPairs = android.util.LruCache<String, Long>(256)
    /** Bounded positive/negative cache for recording-aware individual artist verification keyed by (trackId, normalizedName). */
    private val recordingArtistLookupCache = android.util.LruCache<String, Pair<Long, com.example.data.repository.CatalogArtist?>>(256)
    private val recordingArtistLookupLocks = Array(16) { Mutex() }
    private val artistVerifyLocks = Array(8) { Mutex() }
    private val artistSearchClient by lazy { httpClient.newBuilder().callTimeout(15, TimeUnit.SECONDS).build() }
    private val artistSearchCache = android.util.LruCache<String, Pair<Long, SongSearchPage>>(48)
    private val artistSearchLocks = Array(8) { Mutex() }

    object LanguageCodeMapper {
        private val nameToCode = mapOf(
            "hindi" to "hi",
            "punjabi" to "pa",
            "tamil" to "ta",
            "telugu" to "te",
            "malayalam" to "ml",
            "bengali" to "bn",
            "marathi" to "mr",
            "gujarati" to "gu",
            "kannada" to "kn",
            "urdu" to "ur",
            "bhojpuri" to "bho",
            "haryanvi" to "bgc",
            "rajasthani" to "raj",
            "assamese" to "as",
            "odia" to "or",
            "english" to "en",
            "spanish" to "es",
            "french" to "fr",
            "german" to "de",
            "japanese" to "ja",
            "korean" to "ko",
            "chinese" to "zh",
            "arabic" to "ar",
            "russian" to "ru",
            "portuguese" to "pt",
            "italian" to "it",
            "turkish" to "tr",
            "indonesian" to "id",
            "thai" to "th",
            "vietnamese" to "vi"
        )

        fun toBcp47(input: String): String {
            val trimmed = input.trim().lowercase(java.util.Locale.ROOT)
            if (trimmed.matches(Regex("^[a-z]{2,3}(?:-[a-z0-9]{2,8})*$"))) {
                return trimmed
            }
            return nameToCode[trimmed] ?: "en"
        }
    }

    /** Incremental songs-only fallback for artist pages; never loads an entire discography. */
    suspend fun searchSongsPage(query: String, continuation: String? = null,
        useInnerTubeX: Boolean = false, forceRefresh: Boolean = false, countryCode: String? = null, languageCode: String? = null,
        transportTimeoutMs: Long? = null): SongSearchPage =
        searchMusicPage(query, continuation, SearchFilter.SONGS, useInnerTubeX, forceRefresh, countryCode, languageCode, transportTimeoutMs)

    /** Videos includes user-uploaded mixes and edits absent from the licensed Songs catalog. */
    suspend fun searchMusicPage(query: String, continuation: String? = null, filter: SearchFilter = SearchFilter.SONGS,
        useInnerTubeX: Boolean = true, forceRefresh: Boolean = false, countryCode: String? = null, languageCode: String? = null,
        transportTimeoutMs: Long? = null): SongSearchPage = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext SongSearchPage(emptyList(), null)
        val validLang = languageCode?.let { LanguageCodeMapper.toBcp47(it) } ?: com.example.data.local.AppLanguage.catalogTag
        val key = "${filter.name}|${query.trim().lowercase(java.util.Locale.ROOT)}|${continuation.orEmpty()}|$useInnerTubeX|${countryCode.orEmpty()}|$validLang"
        artistSearchLocks[(key.hashCode() and Int.MAX_VALUE) % artistSearchLocks.size].withLock {
            if (forceRefresh) artistSearchCache.remove(key)
            artistSearchCache.get(key)?.takeIf { System.currentTimeMillis() - it.first < 300_000L }
                ?.let { return@withLock it.second }
            if (useInnerTubeX) {
                val page = try {
                    val body = com.example.recommendation.DiscoveryRequestCoordinator.network(
                        essential = com.example.recommendation.DiscoveryRequestCoordinator.requestUrgency() == null, timeoutMillis = null) {
                        timedSearchTransport(transportTimeoutMs) {
                            YouTubeAudioStreamService.searchMusicResponse(query.trim(), continuation, filter.params,
                                countryCode = countryCode, languageCode = validLang)
                        }
                    }
                    withContext(AppDispatchers.CpuBounded) { parseSongSearchPage(body) }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
                if (page != null) {
                    val result = page.copy(continuation = page.continuation?.takeUnless { it == continuation })
                    artistSearchCache.put(key, System.currentTimeMillis() to result)
                    return@withLock result
                }
            }
            val profile = YouTubeClient.WEB_REMIX
            val payload = JSONObject().put("context", JSONObject().put("client", JSONObject()
                .put("clientName", profile.clientName).put("clientVersion", profile.clientVersion)
                .put("hl", validLang).put("gl", countryCode?.takeIf { it.matches(Regex("[A-Za-z]{2}")) }?.uppercase(java.util.Locale.ROOT) ?: "US")))
            if (continuation == null) payload.put("query", query.trim()).put("params", filter.params)
            // Search continuations are URL parameters, as in InnerTubeX's search API.
            val url = "https://music.youtube.com/youtubei/v1/search".toHttpUrl().newBuilder().apply {
                if (continuation != null) {
                    addQueryParameter("continuation", continuation)
                    addQueryParameter("ctoken", continuation)
                }
            }.build()
            val request = Request.Builder().url(url)
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("User-Agent", profile.userAgent).header("Referer", "https://music.youtube.com/")
                .header("Origin", "https://music.youtube.com")
                .header("X-YouTube-Client-Name", profile.clientId)
                .header("X-YouTube-Client-Version", profile.clientVersion).build()
            val body = com.example.recommendation.DiscoveryRequestCoordinator.network(
                essential = com.example.recommendation.DiscoveryRequestCoordinator.requestUrgency() == null, timeoutMillis = null) {
                timedSearchTransport(transportTimeoutMs) { artistSearchClient.catalogRequest(request) }
            }
            val page = withContext(AppDispatchers.CpuBounded) { parseSongSearchPage(body) }
            val result = page.copy(continuation = page.continuation?.takeUnless { it == continuation })
            artistSearchCache.put(key, System.currentTimeMillis() to result)
            result
        }
    }

    /** Search-tab continuations stay on the exact session and transport that issued the token. */
    internal suspend fun discoverMusicPage(
        query: String, continuation: String?, filter: SearchFilter, countryCode: String?,
        languageCode: String?, session: com.example.search.SearchDiscoverySession
    ): SongSearchPage {
        if (filter == SearchFilter.VIDEOS) return SongSearchPage(emptyList(), null)
        val body = com.example.recommendation.DiscoveryRequestCoordinator.network(essential = true) {
            session.request(query, countryCode ?: "US", languageCode ?: "en", filter.params, continuation)
        }
        return withContext(AppDispatchers.CpuBounded) {
            val job = kotlinx.coroutines.currentCoroutineContext()
            val parsed = YouTubeExploreParser.parseUnfilteredSearch(
                JSONObject(body), countryCode ?: "US", languageCode ?: "en", requestedCategory = "Tracks"
            ) { job.ensureActive() }
            val tracks = parsed.tracks.filterNot { it.id in parsed.videoIds }
            SongSearchPage(
                tracks = tracks,
                continuation = parsed.continuationFor("Tracks"),
                catalogueSongIds = parsed.catalogueSongIds,
                ambiguousTrackIds = parsed.ambiguousTrackIds
            )
        }
    }

    internal suspend fun <T : Any> timedSearchTransport(timeoutMs: Long?, block: suspend () -> T): T =
        if (timeoutMs == null) block() else kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { block() }
            ?: throw java.io.IOException("Search transport timed out")

    internal fun parseSongSearchPage(body: String): SongSearchPage {
        val root = JSONObject(body)
        if (root.has("error") || listOf("contents", "continuationContents", "onResponseReceivedActions",
                "onResponseReceivedCommands", "onResponseReceivedEndpoints").none(root::has))
            throw IOException("YouTube Music song catalogue unavailable")
        val tracks = linkedMapOf<String, MusicTrack>()
        val credits = mutableMapOf<String, List<String>>()
        val catalogue = linkedSetOf<String>()
        val ambiguous = linkedSetOf<String>()
        var continuation: String? = null

        fun addSongRow(item: JSONObject, parentArtist: com.example.data.repository.CatalogArtist? = null) {
            val track = parseListItemRenderer(item, parentArtist = parentArtist) ?: return
            val verdict = classifyYouTubeTrack(item, track)
            if (verdict == YouTubeTrackVerdict.REJECTED_VIDEO) return
            val existing = tracks[track.id]
            val merged = if (existing == null) track else com.example.data.repository.TrackMetadataMerger.merge(existing, track)
            tracks[merged.id] = merged
            when (verdict) {
                YouTubeTrackVerdict.VERIFIED_CATALOGUE_SONG -> {
                    catalogue.add(merged.id)
                    ambiguous.remove(merged.id)
                }
                YouTubeTrackVerdict.AMBIGUOUS -> {
                    if (merged.id !in catalogue) ambiguous.add(merged.id)
                }
                YouTubeTrackVerdict.REJECTED_VIDEO -> Unit
            }
            val verifiedNames = merged.artistCredits.filter { it.verified }.map { it.name }.distinct()
            if (verifiedNames.isNotEmpty()) {
                credits[merged.id] = verifiedNames
            } else if (merged.primaryArtists.isNotEmpty()) {
                credits.putIfAbsent(merged.id, merged.primaryArtists)
            }
        }

        fun shelf(value: JSONObject) {
            val contents = value.optJSONArray("contents") ?: value.optJSONArray("continuationItems")
            for (i in 0 until (contents?.length() ?: 0)) {
                val item = contents?.optJSONObject(i)?.optJSONObject("musicResponsiveListItemRenderer") ?: continue
                addSongRow(item)
            }
            extractContinuationToken(value)?.let { continuation = it }
        }
        fun visit(node: Any?, depth: Int = 0) {
            if (depth > 24) return
            when (node) {
                is JSONObject -> {
                    val card = node.optJSONObject("musicCardShelfRenderer")
                    if (card != null) {
                        val cardTarget = card.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                            ?: card.optJSONObject("onTap")?.optJSONObject("browseEndpoint")
                            ?: card.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)
                                ?.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")
                        val cardId = cardTarget?.optString("browseId").orEmpty()
                        val cardType = cardTarget?.optJSONObject("browseEndpointContextSupportedConfigs")
                            ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
                        val cardTitle = card.optJSONObject("title")?.optJSONArray("runs")?.let { runs ->
                            (0 until runs.length()).joinToString("") { runs.optJSONObject(it)?.optString("text").orEmpty() }.trim()
                        }.orEmpty()
                        val parentArtist = if (cardType == "MUSIC_PAGE_TYPE_ARTIST" &&
                            com.example.data.repository.CanonicalArtistIdentity.isValidBrowseIdFormat(cardId) &&
                            !YouTubeExploreParser.isUnknownArtist(cardTitle)
                        ) {
                            com.example.data.repository.CanonicalArtistIdentity.registerVerifiedArtist(
                                com.example.data.repository.CatalogArtist(
                                    id = cardId,
                                    name = cardTitle,
                                    image = YouTubeExploreParser.thumbnail(card),
                                    provider = com.example.data.repository.CatalogProvider.YOUTUBE_MUSIC,
                                    verified = true
                                )
                            )
                        } else null
                        val cardContents = card.optJSONArray("contents")
                        for (i in 0 until (cardContents?.length() ?: 0)) {
                            cardContents?.optJSONObject(i)?.optJSONObject("musicResponsiveListItemRenderer")?.let { row ->
                                addSongRow(row, parentArtist = parentArtist)
                            }
                        }
                        return
                    }
                    val page = node.optJSONObject("musicShelfRenderer") ?: node.optJSONObject("musicShelfContinuation")
                        ?: node.optJSONObject("appendContinuationItemsAction")
                    if (page != null) shelf(page)
                    else {
                        // Corrected searches and Top Results can wrap songs outside musicShelfRenderer.
                        node.optJSONObject("musicResponsiveListItemRenderer")?.let { item ->
                            addSongRow(item)
                            return
                        }
                        node.keys().forEach { visit(node.opt(it), depth + 1) }
                        if (continuation == null && node.has("continuations"))
                            continuation = extractContinuationToken(node)
                    }
                }
                is JSONArray -> for (i in 0 until node.length()) visit(node.opt(i), depth + 1)
            }
        }
        visit(root)
        return SongSearchPage(tracks.values.toList(), continuation, credits, catalogue, ambiguous)
    }

    /**
     * Fetches authoritative recording metadata directly from YouTube Music's `next` endpoint
     * for a specific videoId. Used to recover missing/"Unknown" artist credits, verify ambiguous
     * content types (ATV vs OMV/UGC), and resolve shortened/stage artist aliases from exact credits.
     */
    suspend fun fetchRecordingMetadata(
        videoId: String,
        context: android.content.Context? = null
    ): RecordingYouTubeMetadata? = withContext(AppDispatchers.Io) {
        if (!YouTubeAudioStreamService.isVideoId(videoId)) return@withContext null
        recordingMetaCache.get(videoId)?.let { return@withContext it }
        recordingMetaLocks[(videoId.hashCode() and Int.MAX_VALUE) % recordingMetaLocks.size].withLock {
            recordingMetaCache.get(videoId)?.let { return@withLock it }
            val profile = YouTubeClient.WEB_REMIX
            val payload = JSONObject().put("context", JSONObject().put("client", JSONObject()
                .put("clientName", profile.clientName).put("clientVersion", profile.clientVersion)
                .put("hl", "en").put("gl", "US")))
                .put("videoId", videoId)
                .put("isAudioOnly", true)
            val request = Request.Builder().url("https://music.youtube.com/youtubei/v1/next")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("User-Agent", profile.userAgent)
                .header("Referer", "https://music.youtube.com/")
                .header("Origin", "https://music.youtube.com")
                .header("X-YouTube-Client-Name", profile.clientId)
                .header("X-YouTube-Client-Version", profile.clientVersion)
                .build()
            val body = try {
                com.example.recommendation.DiscoveryRequestCoordinator.network(essential = false) {
                    timedSearchTransport(3_500L) { httpClient.catalogRequest(request) }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@withLock null
            }
            val parsed = withContext(AppDispatchers.CpuBounded) {
                parseRecordingMetadata(videoId, body)
            } ?: return@withLock null
            if (parsed.artistCredits.isNotEmpty()) {
                com.example.data.repository.CanonicalArtistIdentity.registerTrackCredits(
                    "yt_$videoId",
                    parsed.artistCredits,
                    context
                )
            }
            recordingMetaCache.put(videoId, parsed)
            parsed
        }
    }

    internal fun parseRecordingMetadata(videoId: String, body: String): RecordingYouTubeMetadata? {
        val root = try { JSONObject(body) } catch (_: Exception) { return null }
        var renderer: JSONObject? = null
        fun findRenderer(node: Any?, depth: Int = 0) {
            if (renderer != null || depth > 24) return
            when (node) {
                is JSONObject -> {
                    val panel = node.optJSONObject("playlistPanelVideoRenderer")
                    if (panel != null && panel.optString("videoId") == videoId) {
                        renderer = panel
                        return
                    }
                    node.keys().forEach { findRenderer(node.opt(it), depth + 1) }
                }
                is JSONArray -> for (i in 0 until node.length()) findRenderer(node.opt(i), depth + 1)
            }
        }
        findRenderer(root)
        val item = renderer ?: return null
        val musicVideoType = youtubeMusicVideoType(item)
        val titleRuns = item.optJSONObject("title")?.optJSONArray("runs")
        val title = if (titleRuns != null) {
            (0 until titleRuns.length()).joinToString("") { titleRuns.optJSONObject(it)?.optString("text").orEmpty() }.trim()
        } else item.optJSONObject("title")?.optString("simpleText").orEmpty().trim()
        val artistCredits = YouTubeExploreParser.trackArtistCredits(item)
        var album = ""
        val bylineRuns = (item.optJSONObject("longBylineText") ?: item.optJSONObject("shortBylineText"))?.optJSONArray("runs")
        for (i in 0 until (bylineRuns?.length() ?: 0)) {
            val run = bylineRuns?.optJSONObject(i) ?: continue
            val endpoint = run.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint") ?: continue
            val browseId = endpoint.optString("browseId")
            val pageType = endpoint.optJSONObject("browseEndpointContextSupportedConfigs")
                ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
            if (pageType == "MUSIC_PAGE_TYPE_ALBUM" || browseId.startsWith("MPRE") || browseId.startsWith("OLAK5uy_")) {
                album = run.optString("text").trim()
                break
            }
        }
        val lengthText = item.optJSONObject("lengthText")?.let { lt ->
            lt.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: lt.optString("simpleText")
        }.orEmpty()
        val durationMs = parseDurationText(lengthText)
        val coverUrl = YouTubeExploreParser.thumbnail(item, squareOnly = true)
            .ifBlank { YouTubeExploreParser.thumbnail(item) }
        return RecordingYouTubeMetadata(
            videoId = videoId,
            musicVideoType = musicVideoType,
            title = title,
            artistCredits = artistCredits,
            album = album,
            durationMs = durationMs,
            coverUrl = coverUrl
        )
    }

    private fun applyRecordingMetadata(track: MusicTrack, meta: RecordingYouTubeMetadata): MusicTrack {
        val mergedCredits = com.example.data.repository.CanonicalArtistIdentity.mergeTrackArtistCredits(
            meta.artistCredits,
            track.artistCredits
        )
        val creditNames = mergedCredits.map { it.name }.filterNot(YouTubeExploreParser::isUnknownArtist)
            .distinctBy(com.example.data.repository.CatalogNames::normalize)
        val verifiedNames = mergedCredits.filter { it.verified }.map { it.name }
            .distinctBy(com.example.data.repository.CatalogNames::normalize)
        val resolvedArtist = when {
            creditNames.isNotEmpty() && (YouTubeExploreParser.isUnknownArtist(track.artist) ||
                creditNames.size > track.artist.split(',', '&').size) -> creditNames.joinToString(", ")
            !YouTubeExploreParser.isUnknownArtist(track.artist) -> track.artist
            else -> creditNames.joinToString(", ").ifBlank { track.artist }
        }
        val resolvedAlbum = if (track.album.isBlank() || track.album.equals("Unknown", true) || track.album.equals("Single", true)) {
            meta.album.ifBlank { track.album }
        } else track.album
        val resolvedCover = if (track.coverUrl.isBlank() ||
            (com.example.data.repository.TrackMetadataResolver.isVideoThumbnailUrl(track.coverUrl) &&
                meta.coverUrl.isNotBlank() && !com.example.data.repository.TrackMetadataResolver.isVideoThumbnailUrl(meta.coverUrl))
        ) meta.coverUrl else track.coverUrl
        return track.copy(
            artist = resolvedArtist,
            album = resolvedAlbum,
            durationMs = if (track.durationMs > 0L) track.durationMs else meta.durationMs,
            coverUrl = resolvedCover,
            primaryArtists = verifiedNames.ifEmpty { creditNames }.ifEmpty { track.primaryArtists },
            singers = YouTubeExploreParser.singerCredits(creditNames, verifiedNames).ifBlank { track.singers },
            artistCredits = mergedCredits
        )
    }

    /**
     * Verifies ambiguous tracks via exact recording metadata (rejecting non-catalogue videos) and
     * recovers missing/"Unknown" artist metadata while preserving original recording ID and durationMs.
     */
    suspend fun verifyAndRecoverTracks(
        tracks: List<MusicTrack>,
        ambiguousIds: Set<String> = emptySet(),
        context: android.content.Context? = null,
        maxNetworkCalls: Int = 10
    ): List<MusicTrack> {
        if (tracks.isEmpty()) return emptyList()
        com.example.data.repository.CanonicalArtistIdentity.hydrate(context)
        val needsLookupIds = linkedSetOf<String>()
        for (track in tracks) {
            if (!track.id.startsWith("yt_")) continue
            val isAmbiguous = track.id in ambiguousIds
            val unknownArtist = YouTubeExploreParser.isUnknownArtist(track.artist)
            if (isAmbiguous || unknownArtist) {
                if (needsLookupIds.size < maxNetworkCalls) needsLookupIds.add(track.id)
            }
        }
        val fetched = if (needsLookupIds.isEmpty()) emptyMap() else coroutineScope {
            val semaphore = kotlinx.coroutines.sync.Semaphore(4)
            needsLookupIds.map { trackId ->
                async {
                    val videoId = trackId.removePrefix("yt_")
                    val meta = semaphore.acquire().let {
                        try {
                            fetchRecordingMetadata(videoId, context)
                        } finally {
                            semaphore.release()
                        }
                    }
                    trackId to meta
                }
            }.awaitAll().toMap()
        }
        return tracks.mapNotNull { track ->
            val cachedCredits = com.example.data.repository.CanonicalArtistIdentity.creditsForTrack(track.id)
            val withCachedCredits = if (cachedCredits.isNotEmpty()) {
                val merged = com.example.data.repository.CanonicalArtistIdentity.mergeTrackArtistCredits(track.artistCredits, cachedCredits)
                val names = merged.map { it.name }.filterNot(YouTubeExploreParser::isUnknownArtist)
                val verifiedNames = merged.filter { it.verified }.map { it.name }
                track.copy(
                    artist = if (YouTubeExploreParser.isUnknownArtist(track.artist) && names.isNotEmpty()) names.joinToString(", ") else track.artist,
                    primaryArtists = verifiedNames.ifEmpty { track.primaryArtists },
                    artistCredits = merged
                )
            } else track
            val isAmbiguous = track.id in ambiguousIds
            val meta = fetched[track.id] ?: if (track.id.startsWith("yt_")) recordingMetaCache.get(track.id.removePrefix("yt_")) else null
            if (isAmbiguous) {
                if (meta == null || !meta.isCatalogueAudioTrack) return@mapNotNull null
                applyRecordingMetadata(withCachedCredits, meta)
            } else if (meta != null && (YouTubeExploreParser.isUnknownArtist(withCachedCredits.artist) ||
                    withCachedCredits.artistCredits.none { it.verified })) {
                applyRecordingMetadata(withCachedCredits, meta)
            } else {
                withCachedCredits
            }
        }
    }

    data class DeferredRecoveryBatch(
        val recovered: Map<String, MusicTrack>,
        val attemptedIds: Set<String>
    )

    /**
     * Bounded deferred recovery for YouTube tracks that still have missing/"Unknown" artist
     * metadata (for example, beyond the initial budget). Respects `excludeIds` and a bounded
     * failure cooldown so subsequent batches advance cleanly without repeated or infinite requests.
     */
    suspend fun recoverDeferredUnknownArtists(
        tracks: List<MusicTrack>,
        context: android.content.Context? = null,
        maxNetworkCalls: Int = 10,
        excludeIds: Set<String> = emptySet(),
        metadataFetcher: (suspend (String) -> RecordingYouTubeMetadata?)? = null
    ): Map<String, MusicTrack> = recoverDeferredUnknownArtistsBatch(
        tracks = tracks,
        context = context,
        maxNetworkCalls = maxNetworkCalls,
        excludeIds = excludeIds,
        metadataFetcher = metadataFetcher
    ).recovered

    internal suspend fun recoverDeferredUnknownArtistsBatch(
        tracks: List<MusicTrack>,
        context: android.content.Context? = null,
        maxNetworkCalls: Int = 10,
        excludeIds: Set<String> = emptySet(),
        metadataFetcher: (suspend (String) -> RecordingYouTubeMetadata?)? = null
    ): DeferredRecoveryBatch {
        if (tracks.isEmpty() || maxNetworkCalls <= 0) return DeferredRecoveryBatch(emptyMap(), emptySet())
        com.example.data.repository.CanonicalArtistIdentity.hydrate(context)
        val now = System.currentTimeMillis()
        val eligible = tracks
            .filter {
                it.id.startsWith("yt_") &&
                    it.id !in excludeIds &&
                    YouTubeExploreParser.isUnknownArtist(it.artist)
            }
            .distinctBy { it.id }
        if (eligible.isEmpty()) return DeferredRecoveryBatch(emptyMap(), emptySet())

        val recovered = LinkedHashMap<String, MusicTrack>()
        val attempted = LinkedHashSet<String>()
        val networkBatch = mutableListOf<MusicTrack>()

        for (track in eligible) {
            val videoId = track.id.removePrefix("yt_")
            val cached = recordingMetaCache.get(videoId)
            if (cached != null) {
                attempted.add(track.id)
                val updated = applyRecordingMetadata(track, cached)
                if (!YouTubeExploreParser.isUnknownArtist(updated.artist) ||
                    (updated.artistCredits.any { it.verified } && track.artistCredits.none { it.verified })
                ) {
                    recovered[track.id] = updated
                }
                continue
            }
            val registeredCredits = com.example.data.repository.CanonicalArtistIdentity.creditsForTrack(track.id)
            if (registeredCredits.any { it.verified } && registeredCredits.any { !YouTubeExploreParser.isUnknownArtist(it.name) }) {
                attempted.add(track.id)
                val names = registeredCredits.map { it.name }.filterNot(YouTubeExploreParser::isUnknownArtist)
                    .distinctBy(com.example.data.repository.CatalogNames::normalize)
                val verifiedNames = registeredCredits.filter { it.verified }.map { it.name }
                    .distinctBy(com.example.data.repository.CatalogNames::normalize)
                if (names.isNotEmpty()) {
                    recovered[track.id] = track.copy(
                        artist = names.joinToString(", "),
                        primaryArtists = verifiedNames.ifEmpty { names },
                        singers = YouTubeExploreParser.singerCredits(names, verifiedNames).ifBlank { track.singers },
                        artistCredits = registeredCredits
                    )
                    continue
                }
            }
            val missUntil = recordingMetaMissCache.get(videoId)
            if (missUntil != null && missUntil > now) {
                attempted.add(track.id)
                continue
            }
            if (networkBatch.size < maxNetworkCalls) {
                networkBatch.add(track)
            }
        }

        if (networkBatch.isNotEmpty()) {
            val fetched = coroutineScope {
                val semaphore = kotlinx.coroutines.sync.Semaphore(3)
                networkBatch.map { track ->
                    async {
                        val videoId = track.id.removePrefix("yt_")
                        val meta = semaphore.acquire().let {
                            try {
                                kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                                    if (metadataFetcher != null) metadataFetcher(videoId)
                                    else fetchRecordingMetadata(videoId, context)
                                }
                            } finally {
                                semaphore.release()
                            }
                        }
                        if (meta == null) {
                            recordingMetaMissCache.put(videoId, System.currentTimeMillis() + 180_000L)
                            return@async track.id to null
                        }
                        if (meta.artistCredits.isNotEmpty()) {
                            com.example.data.repository.CanonicalArtistIdentity.registerTrackCredits(
                                track.id,
                                meta.artistCredits,
                                context
                            )
                        }
                        recordingMetaCache.put(videoId, meta)
                        recordingMetaMissCache.remove(videoId)
                        val updated = applyRecordingMetadata(track, meta)
                        if (!YouTubeExploreParser.isUnknownArtist(updated.artist) ||
                            (updated.artistCredits.any { it.verified } && track.artistCredits.none { it.verified })
                        ) {
                            track.id to updated
                        } else {
                            recordingMetaMissCache.put(videoId, System.currentTimeMillis() + 300_000L)
                            track.id to null
                        }
                    }
                }.awaitAll()
            }
            for ((trackId, updated) in fetched) {
                attempted.add(trackId)
                if (updated != null) recovered[trackId] = updated
            }
        }
        return DeferredRecoveryBatch(recovered = recovered, attemptedIds = attempted)
    }

    /**
     * Lightweight, bounded verification for legitimate artist candidates whose search endpoint
     * omitted explicit `MUSIC_PAGE_TYPE_ARTIST`. Verifies each candidate via existing YouTube Music
     * channel browse and strict artist header validation, caching both verified artists and
     * rejected non-artist channels to avoid repeated network requests.
     */
    internal suspend fun verifyArtistCandidates(
        candidates: List<com.example.data.repository.CatalogArtist>,
        context: android.content.Context? = null,
        maxNetworkCalls: Int = 4,
        browseFetcher: (suspend (String) -> String)? = null
    ): Map<String, com.example.data.repository.CatalogArtist> {
        if (candidates.isEmpty()) return emptyMap()
        com.example.data.repository.CanonicalArtistIdentity.hydrate(context)
        val now = System.currentTimeMillis()
        val verified = LinkedHashMap<String, com.example.data.repository.CatalogArtist>()
        val uncached = mutableListOf<com.example.data.repository.CatalogArtist>()

        for (candidate in candidates.distinctBy { com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(it.id) }) {
            val canonicalId = com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(candidate.id)
            if (!com.example.data.repository.CanonicalArtistIdentity.isValidBrowseIdFormat(canonicalId) ||
                YouTubeExploreParser.isUnknownArtist(candidate.name)
            ) continue

            // 1. Already verified in canonical registry (zero network)
            com.example.data.repository.CanonicalArtistIdentity.byBrowseId(canonicalId)?.let { record ->
                val resolved = record.toCatalogArtist(candidate.image)
                verified[candidate.id] = resolved
                verified[canonicalId] = resolved
                continue
            }

            // 2. Bounded positive/negative channel verification cache (zero network)
            verifiedArtistChannelCache.get(canonicalId)?.takeIf { it.first > now }?.let { cached ->
                cached.second?.let { artist ->
                    verified[candidate.id] = artist
                    verified[canonicalId] = artist
                }
                continue
            }

            // 3. Existing profile/identity caches (zero network)
            profileCache.get("id:$canonicalId")?.takeIf { it.expires > now && !it.temporaryFailure }?.profile?.artist?.let { artist ->
                val registered = com.example.data.repository.CanonicalArtistIdentity.registerVerifiedArtist(artist, context = context)
                verifiedArtistChannelCache.put(canonicalId, now + 3_600_000L to registered)
                verified[candidate.id] = registered
                verified[canonicalId] = registered
                continue
            }
            artistIdentityCache.get("id:$canonicalId")?.takeIf { it.first > now }?.second?.let { artist ->
                val registered = com.example.data.repository.CanonicalArtistIdentity.registerVerifiedArtist(artist, context = context)
                verifiedArtistChannelCache.put(canonicalId, now + 3_600_000L to registered)
                verified[candidate.id] = registered
                verified[canonicalId] = registered
                continue
            }

            if (uncached.size < maxNetworkCalls) {
                uncached.add(candidate.copy(id = canonicalId))
            }
        }

        if (uncached.isEmpty()) return verified

        val resolvedList = coroutineScope {
            val semaphore = kotlinx.coroutines.sync.Semaphore(2)
            uncached.map { candidate ->
                async {
                    val canonicalId = candidate.id
                    artistVerifyLocks[(canonicalId.hashCode() and Int.MAX_VALUE) % artistVerifyLocks.size].withLock {
                        val currentNow = System.currentTimeMillis()
                        com.example.data.repository.CanonicalArtistIdentity.byBrowseId(canonicalId)?.let { record ->
                            return@withLock candidate.id to record.toCatalogArtist(candidate.image)
                        }
                        verifiedArtistChannelCache.get(canonicalId)?.takeIf { it.first > currentNow }?.let { cached ->
                            return@withLock candidate.id to cached.second
                        }
                        val body = try {
                            semaphore.acquire().let {
                                try {
                                    if (browseFetcher != null) {
                                        kotlinx.coroutines.withTimeoutOrNull(3_500L) { browseFetcher(canonicalId) }
                                    } else {
                                        com.example.recommendation.DiscoveryRequestCoordinator.network(essential = false) {
                                            timedSearchTransport(3_500L) {
                                                YouTubeAudioStreamService.discoveryResponse("browse", canonicalId, "US")
                                            }
                                        }
                                    }
                                } finally {
                                    semaphore.release()
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // Transient network failure: do NOT negatively cache and NEVER accept unverified channel.
                            return@withLock candidate.id to null
                        } ?: return@withLock candidate.id to null

                        val profile = try {
                            withContext(AppDispatchers.CpuBounded) {
                                YouTubeExploreParser.artistProfile(JSONObject(body), candidate)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // Explicit parser rejection (no dedicated YouTube Music artist header or wrong channel):
                            // cache negative decision so non-artist channels are never re-queried repeatedly.
                            verifiedArtistChannelCache.put(canonicalId, System.currentTimeMillis() + 1_800_000L to null)
                            return@withLock candidate.id to null
                        }

                        if (com.example.data.repository.CanonicalArtistIdentity.isValidBrowseIdFormat(canonicalId) &&
                            com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(canonicalId) !=
                            com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(profile.artist.id)
                        ) {
                            com.example.data.repository.CanonicalArtistIdentity.registerAliasBrowseId(
                                canonicalId, profile.artist.id, context
                            )
                        }
                        val registered = com.example.data.repository.CanonicalArtistIdentity.registerVerifiedArtist(
                            profile.artist.copy(image = profile.artist.image.ifBlank { candidate.image }),
                            extraAliases = listOf(candidate.name) + candidate.aliases,
                            context = context
                        )
                        val exp = System.currentTimeMillis() + 3_600_000L
                        verifiedArtistChannelCache.put(canonicalId, exp to registered)
                        verifiedArtistChannelCache.put(registered.id, exp to registered)
                        artistIdentityCache.put("id:${registered.id}", exp to registered)
                        profileCache.put("id:${registered.id}", ProfileLookup(exp, profile))
                        candidate.id to registered
                    }
                }
            }.awaitAll()
        }

        for ((rawId, resolved) in resolvedList) {
            if (resolved != null) {
                verified[rawId] = resolved
                verified[resolved.id] = resolved
            }
        }
        return verified
    }

    private fun artistPairKey(firstId: String, secondId: String): String {
        val a = com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(firstId)
        val b = com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(secondId)
        return if (a <= b) "$a|$b" else "$b|$a"
    }

    /**
     * Reconciles confirmed duplicate artist profiles (such as an official artist profile alongside
     * a "- Topic" or secondary channel) using bounded profile inspection and verified provider
     * identity evidence, while keeping genuinely different homonymous artists separate and
     * excluding non-artist/fan channels.
     */
    internal suspend fun reconcileDuplicateArtists(
        artists: List<com.example.data.repository.CatalogArtist>,
        context: android.content.Context? = null,
        maxNetworkCalls: Int = 4,
        browseFetcher: (suspend (String) -> String)? = null
    ): List<com.example.data.repository.CatalogArtist> {
        com.example.data.repository.CanonicalArtistIdentity.hydrate(context)
        val consolidated = com.example.data.repository.CanonicalArtistIdentity.consolidateArtists(artists)
        if (consolidated.size < 2) return consolidated

        val now = System.currentTimeMillis()
        // Group artists that share a normalized base name (ignoring "- Topic") or alias compatibility.
        val groups = mutableListOf<MutableList<com.example.data.repository.CatalogArtist>>()
        for (artist in consolidated) {
            val baseName = com.example.data.repository.CanonicalArtistIdentity.stripTopicSuffix(artist.name)
            val targetGroup = groups.firstOrNull { group ->
                group.any { member ->
                    val memberBase = com.example.data.repository.CanonicalArtistIdentity.stripTopicSuffix(member.name)
                    com.example.data.repository.CatalogNames.same(baseName, memberBase) ||
                        ((com.example.data.repository.CanonicalArtistIdentity.isTopicArtistName(artist.name) ||
                            com.example.data.repository.CanonicalArtistIdentity.isTopicArtistName(member.name)) &&
                            com.example.data.repository.CanonicalArtistIdentity.matchesCreditAlias(baseName, memberBase))
                }
            }
            if (targetGroup != null) targetGroup.add(artist) else groups.add(mutableListOf(artist))
        }

        val collidingGroups = groups.filter { it.size >= 2 }
        if (collidingGroups.isEmpty()) return consolidated

        val toFetch = LinkedHashMap<String, com.example.data.repository.CatalogArtist>()
        val cachedProfiles = LinkedHashMap<String, com.example.data.repository.CatalogArtistProfile>()
        val rejectedIds = LinkedHashSet<String>()

        for (group in collidingGroups) {
            var hasUncheckedPair = false
            for (i in group.indices) {
                for (j in i + 1 until group.size) {
                    val key = artistPairKey(group[i].id, group[j].id)
                    val checkedUntil = nonDuplicateArtistPairs.get(key)
                    if (checkedUntil == null || checkedUntil <= now) {
                        hasUncheckedPair = true
                        break
                    }
                }
                if (hasUncheckedPair) break
            }
            if (!hasUncheckedPair) continue

            for (artist in group) {
                val id = com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(artist.id)
                verifiedArtistChannelCache.get(id)?.takeIf { it.first > now && it.second == null }?.let {
                    rejectedIds.add(id)
                    continue
                }
                val cached = profileCache.get("id:$id")?.takeIf { it.expires > now && !it.temporaryFailure }?.profile
                if (cached != null) {
                    cachedProfiles[id] = cached
                } else if (toFetch.size < maxNetworkCalls) {
                    toFetch.putIfAbsent(id, artist.copy(id = id))
                }
            }
        }

        if (toFetch.isNotEmpty()) {
            val fetched = coroutineScope {
                val semaphore = kotlinx.coroutines.sync.Semaphore(2)
                toFetch.values.map { candidate ->
                    async {
                        val id = candidate.id
                        artistVerifyLocks[(id.hashCode() and Int.MAX_VALUE) % artistVerifyLocks.size].withLock {
                            val currentNow = System.currentTimeMillis()
                            profileCache.get("id:$id")?.takeIf { it.expires > currentNow && !it.temporaryFailure }?.profile?.let {
                                return@withLock Triple(id, it, false)
                            }
                            val body = try {
                                semaphore.acquire().let {
                                    try {
                                        if (browseFetcher != null) {
                                            kotlinx.coroutines.withTimeoutOrNull(3_500L) { browseFetcher(id) }
                                        } else {
                                            com.example.recommendation.DiscoveryRequestCoordinator.network(essential = false) {
                                                timedSearchTransport(3_500L) {
                                                    YouTubeAudioStreamService.discoveryResponse("browse", id, "US")
                                                }
                                            }
                                        }
                                    } finally {
                                        semaphore.release()
                                    }
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                return@withLock Triple(id, null, false)
                            } ?: return@withLock Triple(id, null, false)

                            val parsedProfile = try {
                                withContext(AppDispatchers.CpuBounded) {
                                    YouTubeExploreParser.artistProfile(JSONObject(body), candidate)
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                verifiedArtistChannelCache.put(id, System.currentTimeMillis() + 1_800_000L to null)
                                return@withLock Triple(id, null, true)
                            }

                            val exp = System.currentTimeMillis() + 3_600_000L
                            profileCache.put("id:$id", ProfileLookup(exp, parsedProfile))
                            profileCache.put("id:${parsedProfile.artist.id}", ProfileLookup(exp, parsedProfile))
                            Triple(id, parsedProfile, false)
                        }
                    }
                }.awaitAll()
            }
            for ((id, profile, rejected) in fetched) {
                if (rejected) rejectedIds.add(id)
                else if (profile != null) cachedProfiles[id] = profile
            }
        }

        val resolvedMap = LinkedHashMap<String, com.example.data.repository.CatalogArtist>()
        val pairExpiry = System.currentTimeMillis() + 1_800_000L
        for (group in collidingGroups) {
            val profilesForGroup = group.mapNotNull { member ->
                val id = com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(member.id)
                if (id in rejectedIds) null else cachedProfiles[id]
            }
            if (profilesForGroup.size >= 2) {
                val reconciled = com.example.data.repository.CanonicalArtistIdentity.reconcileDuplicateArtistProfiles(
                    profilesForGroup,
                    context
                )
                resolvedMap.putAll(reconciled)
                // Cache pairs that remained distinct after full profile inspection so they aren't re-probed.
                for (i in profilesForGroup.indices) {
                    for (j in i + 1 until profilesForGroup.size) {
                        val idA = com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(profilesForGroup[i].artist.id)
                        val idB = com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(profilesForGroup[j].artist.id)
                        if (idA != idB) {
                            nonDuplicateArtistPairs.put(artistPairKey(idA, idB), pairExpiry)
                        }
                    }
                }
            }
        }

        val updated = consolidated.mapNotNull { artist ->
            val id = com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(artist.id)
            if (id in rejectedIds) return@mapNotNull null
            resolvedMap[artist.id] ?: resolvedMap[id] ?: com.example.data.repository.CanonicalArtistIdentity.canonicalize(artist)
        }
        return com.example.data.repository.CanonicalArtistIdentity.consolidateArtists(updated)
    }

    internal fun clearRecordingArtistLookupCache(trackId: String? = null) {
        if (trackId.isNullOrBlank()) {
            recordingArtistLookupCache.evictAll()
        } else {
            val prefix = "$trackId|"
            val keys = recordingArtistLookupCache.snapshot().keys.filter { it.startsWith(prefix) }
            keys.forEach { recordingArtistLookupCache.remove(it) }
        }
    }

    private fun isGenericAlbumTitle(albumTitle: String): Boolean {
        val norm = com.example.data.repository.CatalogNames.normalize(albumTitle)
        return norm.isBlank() || norm in setOf(
            "unknown", "unknown album", "single", "youtube music", "youtube playlist", "online stream", "various artists"
        )
    }

    private fun profileCorroboratesRecording(
        profile: com.example.data.repository.CatalogArtistProfile,
        track: MusicTrack,
        albumId: String
    ): Boolean {
        val trackId = track.id.trim()
        val trackTitle = track.cleanTitle.ifBlank { track.title }
        val trackTitleNorm = com.example.data.repository.CatalogNames.normalize(trackTitle)
        val trackAlbum = track.album.trim()
        val trackAlbumGeneric = isGenericAlbumTitle(trackAlbum)
        val trackYear = track.year.trim().takeIf { it.matches(Regex("(?:19|20)[0-9]{2}")) }.orEmpty()
        val candidateBaseName = com.example.data.repository.CanonicalArtistIdentity.stripTopicSuffix(profile.artist.name)
        val coArtistNorms = (track.artistCredits.map { it.name } +
            com.example.data.repository.CanonicalArtistIdentity.splitMalformedCombinedArtistNames(track.artist))
            .map { com.example.data.repository.CatalogNames.normalize(it) }
            .filter {
                it.isNotBlank() &&
                    !com.example.data.repository.CatalogNames.same(it, candidateBaseName)
            }
            .toSet()

        // 1. Exact recording ID or corroborated song match in the artist's discography.
        for (song in profile.songs) {
            if (trackId.isNotBlank() && song.id == trackId) return true
            val songTitle = song.cleanTitle.ifBlank { song.title }
            val songTitleNorm = com.example.data.repository.CatalogNames.normalize(songTitle)
            if (trackTitleNorm.length >= 2 && songTitleNorm == trackTitleNorm) {
                val durationCompatible = track.durationMs > 0L && song.durationMs > 0L &&
                    kotlin.math.abs(track.durationMs - song.durationMs) <= 5_000L
                val albumCompatible = !trackAlbumGeneric && !isGenericAlbumTitle(song.album) &&
                    com.example.data.repository.CatalogNames.same(trackAlbum, song.album)
                val songArtists = (song.artistCredits.map { it.name } +
                    com.example.data.repository.CanonicalArtistIdentity.splitMalformedCombinedArtistNames(song.artist))
                    .map { com.example.data.repository.CatalogNames.normalize(it) }
                val coArtistCompatible = coArtistNorms.isNotEmpty() && songArtists.any { it in coArtistNorms }
                if (durationCompatible || albumCompatible || coArtistCompatible) return true
            }
        }

        // 2. Exact album browseId or corroborated non-generic release match in the artist's discography.
        val albums = profile.releases.flatMap { it.albums }
        for (album in albums) {
            if (albumId.isNotBlank() && album.id == albumId) return true
            if (!trackAlbumGeneric && com.example.data.repository.CatalogNames.same(album.title, trackAlbum)) {
                val yearMatch = trackYear.isNotBlank() && album.year.trim() == trackYear
                val coArtistOnAlbum = coArtistNorms.isNotEmpty() && album.artists.any {
                    com.example.data.repository.CatalogNames.normalize(it.name) in coArtistNorms
                }
                val distinctTitle = com.example.data.repository.CatalogNames.normalize(trackAlbum).length >= 6
                if (yearMatch || coArtistOnAlbum || distinctTitle) return true
            }
        }
        return false
    }

    /**
     * Strictly recording-aware lookup for a single unverified credited artist name on a specific track.
     *
     * Never auto-verifies from a global name-only registry match or from an uncorroborated search hit.
     * Accepts a verified browseId ONLY when corroborated against this specific recording via:
     * 1. Verified structured credits on the recording itself (or exact recording metadata),
     * 2. Exact album browse track credits containing this recording, or
     * 3. A single canonical candidate artist profile whose discography explicitly corroborates this recording.
     */
    internal suspend fun resolveIndividualArtistCredit(
        name: String,
        track: MusicTrack,
        context: android.content.Context? = null,
        albumId: String = "",
        recordingMetadataFetcher: (suspend (String) -> RecordingYouTubeMetadata?)? = null,
        albumBrowseFetcher: (suspend (String) -> String)? = null,
        searchFetcher: (suspend (String) -> String)? = null,
        browseFetcher: (suspend (String) -> String)? = null
    ): com.example.data.repository.CatalogArtist? {
        val clean = com.example.data.repository.CatalogNames.clean(name).trim()
        if (YouTubeExploreParser.isUnknownArtist(clean) ||
            com.example.data.repository.CanonicalArtistIdentity.isMalformedCombinedArtistName(clean) ||
            com.example.data.repository.CanonicalArtistIdentity.isSuspectedImpersonatorOrFanName(clean, providerVerified = false)
        ) return null
        com.example.data.repository.CanonicalArtistIdentity.hydrate(context)

        val norm = com.example.data.repository.CatalogNames.normalize(clean)
        val cacheKey = "${track.id}|$norm"
        val lock = recordingArtistLookupLocks[(cacheKey.hashCode() and Int.MAX_VALUE) % recordingArtistLookupLocks.size]

        return lock.withLock {
            val now = System.currentTimeMillis()
            recordingArtistLookupCache.get(cacheKey)?.takeIf { it.first > now }?.let { cached ->
                return@withLock cached.second?.let {
                    com.example.data.repository.CanonicalArtistIdentity.canonicalize(it.copy(sourceTrackId = track.id))
                }
            }

            fun cacheAndReturn(artist: com.example.data.repository.CatalogArtist?): com.example.data.repository.CatalogArtist? {
                val registered = artist?.takeIf {
                    com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(it)
                }?.let { verified ->
                    val saved = com.example.data.repository.CanonicalArtistIdentity.registerVerifiedArtist(
                        verified.copy(sourceTrackId = track.id),
                        extraAliases = listOf(clean),
                        context = context
                    )
                    com.example.data.repository.CanonicalArtistIdentity.registerTrackCredits(
                        track.id,
                        listOf(
                            com.example.data.model.TrackArtistCredit(
                                name = saved.name,
                                browseId = saved.id,
                                verified = true
                            )
                        ),
                        context = context
                    )
                    saved.copy(sourceTrackId = track.id)
                }
                val ttlMs = if (registered != null) 3_600_000L else 300_000L
                recordingArtistLookupCache.put(cacheKey, (System.currentTimeMillis() + ttlMs) to registered)
                return registered
            }

            fun matchVerifiedCredit(credits: List<com.example.data.model.TrackArtistCredit>): com.example.data.repository.CatalogArtist? {
                val verified = com.example.data.repository.CanonicalArtistIdentity.repairCredits(credits)
                    .filter {
                        it.verified && com.example.data.repository.CanonicalArtistIdentity.isValidBrowseIdFormat(it.browseId)
                    }
                val hit = verified.firstOrNull { com.example.data.repository.CatalogNames.same(clean, it.name) }
                    ?: verified.singleOrNull { com.example.data.repository.CanonicalArtistIdentity.matchesCreditAlias(clean, it.name) }
                    ?: return null
                return com.example.data.repository.CatalogArtist(
                    id = com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(hit.browseId),
                    name = hit.name,
                    provider = com.example.data.repository.CatalogProvider.YOUTUBE_MUSIC,
                    verified = true,
                    sourceTrackId = track.id
                )
            }

            // Path A: Existing verified credits already known for THIS exact recording.
            matchVerifiedCredit(
                track.artistCredits + com.example.data.repository.CanonicalArtistIdentity.creditsForTrack(track.id)
            )?.let { return@withLock cacheAndReturn(it) }

            // Path B: Exact recording metadata from YouTube Music for THIS track's videoId.
            val videoId = track.id.removePrefix("yt_").takeIf { track.id.startsWith("yt_") && it.isNotBlank() }.orEmpty()
            if (videoId.isNotBlank() || recordingMetadataFetcher != null) {
                val meta = try {
                    kotlinx.coroutines.withTimeoutOrNull(3_500L) {
                        if (recordingMetadataFetcher != null) recordingMetadataFetcher(videoId.ifBlank { track.id })
                        else fetchRecordingMetadata(videoId, context)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (meta != null) {
                    matchVerifiedCredit(meta.artistCredits)?.let { return@withLock cacheAndReturn(it) }
                }
            }

            // Path C: Exact album browse for THIS track's album browseId (MPRE/OLAK5uy_).
            val normalizedAlbumId = albumId.trim()
            if (normalizedAlbumId.startsWith("MPRE") || normalizedAlbumId.startsWith("OLAK5uy_") || albumBrowseFetcher != null) {
                val albumBody = try {
                    if (albumBrowseFetcher != null) {
                        kotlinx.coroutines.withTimeoutOrNull(3_500L) { albumBrowseFetcher(normalizedAlbumId) }
                    } else if (normalizedAlbumId.isNotBlank()) {
                        com.example.recommendation.DiscoveryRequestCoordinator.network(essential = false) {
                            timedSearchTransport(3_500L) {
                                YouTubeAudioStreamService.discoveryResponse(
                                    operation = "browse",
                                    value = normalizedAlbumId,
                                    countryCode = "US",
                                    languageCode = "en"
                                )
                            }
                        }
                    } else null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (!albumBody.isNullOrBlank()) {
                    val albumPage = try {
                        withContext(AppDispatchers.CpuBounded) {
                            YouTubeExploreParser.page(
                                JSONObject(albumBody),
                                country = "US",
                                language = "en",
                                collectionOnly = true,
                                isAlbumCollection = true
                            )
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    val targetTitle = track.cleanTitle.ifBlank { track.title }
                    val matchedRow = albumPage?.tracks?.firstOrNull { row ->
                        row.id == track.id || (
                            com.example.data.repository.CatalogNames.same(row.cleanTitle.ifBlank { row.title }, targetTitle) &&
                                (track.durationMs <= 0L || row.durationMs <= 0L ||
                                    kotlin.math.abs(track.durationMs - row.durationMs) <= 5_000L)
                            )
                    }
                    if (matchedRow != null) {
                        matchVerifiedCredit(matchedRow.artistCredits)?.let { return@withLock cacheAndReturn(it) }
                    }
                }
            }

            // Path D: Bounded candidate artist search + recording-corroborating profile discography check.
            // A unique exact-name search hit alone NEVER establishes identity without recording corroboration.
            val searchBody = try {
                if (searchFetcher != null) {
                    kotlinx.coroutines.withTimeoutOrNull(3_500L) { searchFetcher(clean) }
                } else {
                    com.example.recommendation.DiscoveryRequestCoordinator.network(essential = false) {
                        timedSearchTransport(3_500L) {
                            YouTubeAudioStreamService.discoveryResponse(
                                operation = "search",
                                value = clean,
                                countryCode = "US",
                                languageCode = "en",
                                params = "EgWKAQIgAWoKEAkQChAFEAMQBA=="
                            )
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@withLock cacheAndReturn(null)
            } ?: return@withLock cacheAndReturn(null)

            val exactMatches = try {
                withContext(AppDispatchers.CpuBounded) {
                    YouTubeExploreParser.artistMatches(JSONObject(searchBody), clean)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@withLock cacheAndReturn(null)
            }

            val consolidated = if (exactMatches.size >= 2) {
                reconcileDuplicateArtists(exactMatches, context, maxNetworkCalls = 2, browseFetcher = browseFetcher)
            } else {
                com.example.data.repository.CanonicalArtistIdentity.consolidateArtists(exactMatches)
            }

            val corroboratedByCanonicalId = LinkedHashMap<String, com.example.data.repository.CatalogArtist>()
            for (candidate in consolidated.take(2)) {
                val candId = com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(candidate.id)
                if (!com.example.data.repository.CanonicalArtistIdentity.isValidBrowseIdFormat(candId)) continue
                val cachedProfile = profileCache.get("id:$candId")?.takeIf { it.expires > now }?.profile
                val profile = cachedProfile ?: run {
                    val body = try {
                        if (browseFetcher != null) {
                            kotlinx.coroutines.withTimeoutOrNull(3_500L) { browseFetcher(candId) }
                        } else {
                            com.example.recommendation.DiscoveryRequestCoordinator.network(essential = false) {
                                timedSearchTransport(3_500L) {
                                    YouTubeAudioStreamService.discoveryResponse(
                                        operation = "browse",
                                        value = candId,
                                        countryCode = "US",
                                        languageCode = "en"
                                    )
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    } ?: return@run null
                    try {
                        withContext(AppDispatchers.CpuBounded) {
                            YouTubeExploreParser.artistProfile(JSONObject(body), candidate)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                } ?: continue

                if (profileCorroboratesRecording(profile, track, normalizedAlbumId)) {
                    val canonicalId = com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(profile.artist.id)
                    corroboratedByCanonicalId.putIfAbsent(canonicalId, profile.artist.copy(id = canonicalId))
                }
            }

            val singleCorroborated = corroboratedByCanonicalId.values.singleOrNull()
            cacheAndReturn(singleCorroborated)
        }
    }

    /** Ensures Top Results carry verified artist browse IDs by checking exact recording metadata when missing. */
    suspend fun ensureVerifiedArtistCredits(
        tracks: List<MusicTrack>,
        context: android.content.Context? = null
    ): List<MusicTrack> {
        if (tracks.isEmpty()) return emptyList()
        com.example.data.repository.CanonicalArtistIdentity.hydrate(context)
        return coroutineScope {
            tracks.map { track ->
                async {
                    if (!track.id.startsWith("yt_")) return@async track
                    val existing = com.example.data.repository.CanonicalArtistIdentity.mergeTrackArtistCredits(
                        track.artistCredits,
                        com.example.data.repository.CanonicalArtistIdentity.creditsForTrack(track.id)
                    )
                    if (existing.any { it.verified } && !YouTubeExploreParser.isUnknownArtist(track.artist)) {
                        return@async track.copy(artistCredits = existing)
                    }
                    val meta = fetchRecordingMetadata(track.id.removePrefix("yt_"), context)
                    if (meta != null) applyRecordingMetadata(track, meta) else track
                }
            }.awaitAll()
        }
    }

    /** Resolve the selected video itself, retaining its identity and metadata. */
    suspend fun resolveAudio(track: MusicTrack, quality: com.example.playback.AudioQuality,
        forceRefresh: Boolean = false, requireOpus: Boolean = false, maxBitrateBps: Int? = null): MusicTrack? {
        val videoId = YouTubeAudioStreamService.videoIdFromReference(track.id, track.audioUrl) ?: return null
        val audio = YouTubeAudioStreamService.resolve(videoId, quality, forceRefresh,
            maxBitrateBps = maxBitrateBps, requireOpus = requireOpus)
        if (audio.videoId != videoId) throw IOException("YouTube returned a different recording")
        // Persist the resolved source identity, not an expiring signed CDN URL.
        return track.copy(audioUrl = YouTubeAudioStreamService.playbackUri("yt_$videoId", audio.url, requireOpus), bitrateKbps = audio.bitrateKbps,
            qualityBadge = audio.qualityBadge,
            isLossless = false)
    }

    private data class ProfileLookup(val expires: Long, val profile: com.example.data.repository.CatalogArtistProfile?,
        val temporaryFailure: Boolean = false)
    private val profileCache = android.util.LruCache<String, ProfileLookup>(64)
    private val profileLocks = Array(8) { Mutex() }

    private val artistIdentityLocks = Array(8) { Mutex() }
    private val artistIdentityCache = android.util.LruCache<String, Pair<Long, com.example.data.repository.CatalogArtist>>(128)

    /** Portraits need a verified artist entity, not the entire biography/discography.
     * Share its channel/URL with detail browsing through the same bounded lock/cache. */
    suspend fun artistIdentity(selected: com.example.data.repository.CatalogArtist, context: android.content.Context):
        com.example.data.repository.CatalogArtist? = withContext(AppDispatchers.Io) {
        val name = com.example.data.repository.CatalogNames.normalize(selected.name)
        if (name.isBlank()) return@withContext null
        val artist = lookupArtistIdentity(selected, context) ?: return@withContext null
        if (artist.image.isNotBlank()) artist else artistProfile(artist, context)?.artist ?: artist
    }

    private suspend fun lookupArtistIdentity(selected: com.example.data.repository.CatalogArtist,
        context: android.content.Context?): com.example.data.repository.CatalogArtist? {
        com.example.data.repository.CanonicalArtistIdentity.hydrate(context)
        val canonical = com.example.data.repository.CanonicalArtistIdentity.canonicalize(selected)
        val lockKey = canonical.id.takeIf { it.isNotBlank() }
            ?: com.example.data.repository.CatalogNames.normalize(canonical.name)
        // Identity requests share each other, without parking a visible portrait
        // behind a profile mutex held through a slow biography/discography browse.
        return artistIdentityLocks[(lockKey.hashCode() and Int.MAX_VALUE) % artistIdentityLocks.size].withLock {
            loadArtistIdentity(canonical, context)
        }
    }

    private suspend fun loadArtistIdentity(selected: com.example.data.repository.CatalogArtist,
        context: android.content.Context?): com.example.data.repository.CatalogArtist? {
        val name = com.example.data.repository.CatalogNames.normalize(selected.name)
        val now = System.currentTimeMillis()
        val verifiedSelected = com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(selected)
        val canonicalSelectedId = com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(selected.id)
        val key = if (verifiedSelected) "id:$canonicalSelectedId" else "name:$name"
        fun compatible(artist: com.example.data.repository.CatalogArtist): Boolean =
            com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(artist) &&
                (!verifiedSelected || com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(artist.id) == canonicalSelectedId)
        artistIdentityCache.get(key)?.takeIf { it.first > now && compatible(it.second) }?.let { return it.second }

        val metadata = context?.let(com.example.data.cache.RecommendationCache::get)
        val channelKey = if (verifiedSelected) "artist-channel-v3:id:$canonicalSelectedId" else "artist-channel-v3:name:$name"
        var expires = now + TimeUnit.DAYS.toMillis(7)
        val saved = metadata?.get(channelKey)?.takeIf { it.expiresAt > now }?.let { row ->
            expires = row.expiresAt
            try { withContext(AppDispatchers.CpuBounded) { YouTubeExploreParser.decodeArtistIdentity(row.body, selected) } }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        }

        // If navigated from a specific YouTube recording, resolve the exact credited YouTube Music
        // artist from that recording first (dynamically handles shortened/stage names and homonyms).
        val fromRecording = if (saved == null && !verifiedSelected && selected.sourceTrackId.startsWith("yt_")) {
            val meta = fetchRecordingMetadata(selected.sourceTrackId.removePrefix("yt_"), context)
            val verifiedCredits = meta?.artistCredits.orEmpty().filter { it.verified && it.browseId.isNotBlank() }
            val matchedCredit = verifiedCredits.firstOrNull {
                com.example.data.repository.CatalogNames.same(selected.name, it.name)
            } ?: verifiedCredits.singleOrNull {
                com.example.data.repository.CanonicalArtistIdentity.matchesCreditAlias(selected.name, it.name)
            }
            matchedCredit?.let { credit ->
                com.example.data.repository.CanonicalArtistIdentity.registerVerifiedArtist(
                    com.example.data.repository.CatalogArtist(
                        id = credit.browseId,
                        name = credit.name,
                        aliases = listOf(selected.name).filterNot { com.example.data.repository.CatalogNames.same(it, credit.name) },
                        provider = com.example.data.repository.CatalogProvider.YOUTUBE_MUSIC,
                        verified = true,
                        sourceTrackId = selected.sourceTrackId
                    ),
                    extraAliases = listOf(selected.name) + selected.aliases,
                    context = context
                )
            }
        } else null

        val artist = saved ?: fromRecording ?: if (verifiedSelected) selected else {
            suspend fun search(operation: String, params: String?): com.example.data.repository.CatalogArtist? {
                val body = com.example.recommendation.DiscoveryRequestCoordinator.network(essential = true) {
                    YouTubeAudioStreamService.discoveryResponse(operation, selected.name, "US", params)
                }
                return withContext(AppDispatchers.CpuBounded) { YouTubeExploreParser.artistMatch(JSONObject(body), selected.name) }
            }
            search("search", "EgWKAQIgAWoKEAkQChAFEAMQBA==") ?: search("searchAll", null)
        } ?: return null

        val registered = com.example.data.repository.CanonicalArtistIdentity.registerVerifiedArtist(
            artist,
            extraAliases = listOf(selected.name) + selected.aliases,
            context = context
        )
        artistIdentityCache.put(key, expires to registered)
        artistIdentityCache.put("id:${registered.id}", expires to registered)
        if (saved == null) {
            val encoded = withContext(AppDispatchers.CpuBounded) {
                YouTubeExploreParser.encodeArtistIdentity(registered)
            }
            metadata?.putBody("artist-channel-v3:id:${registered.id}", encoded, TimeUnit.DAYS.toMillis(7), checkpoint = true)
            if (!verifiedSelected) {
                metadata?.putBody(channelKey, encoded, TimeUnit.DAYS.toMillis(7), checkpoint = true)
            }
        }
        return registered
    }

    /** Shared artist-filtered search and channel browse, independent of song artwork.
     * Public profiles and verified channel IDs reuse the existing persistent metadata cache. */
    suspend fun artistProfile(selected: com.example.data.repository.CatalogArtist,
        context: android.content.Context? = null): com.example.data.repository.CatalogArtistProfile? =
        withContext(AppDispatchers.Io) {
            com.example.data.repository.CanonicalArtistIdentity.hydrate(context)
            val canonical = com.example.data.repository.CanonicalArtistIdentity.canonicalize(selected)
            val name = com.example.data.repository.CatalogNames.normalize(canonical.name)
            val verifiedSelected = com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(canonical)
            if (name.isBlank() && !verifiedSelected) return@withContext null
            val canonicalId = com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(canonical.id)
            val lockKey = if (verifiedSelected) canonicalId else name
            profileLocks[(lockKey.hashCode() and Int.MAX_VALUE) % profileLocks.size].withLock {
                val key = if (verifiedSelected) "id:$canonicalId" else "name:$name"
                val cached = profileCache.get(key)
                    ?: if (!verifiedSelected) null else profileCache.get("name:$name")?.takeIf {
                        com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(it.profile?.artist?.id.orEmpty()) == canonicalId
                    }
                val now = System.currentTimeMillis()
                if (cached != null && cached.expires > now) {
                    if (cached.temporaryFailure) throw IOException("Artist profile temporarily unavailable")
                    return@withLock cached.profile
                }
                val metadata = context?.let(com.example.data.cache.RecommendationCache::get)
                val profileKey = if (verifiedSelected) "artist-profile-v3:id:$canonicalId" else "artist-profile-v3:name:$name"
                var fallback = cached?.profile
                suspend fun <T> restored(cacheKey: String, decode: (String) -> T): Pair<Long, T>? {
                    val entry = metadata?.get(cacheKey)?.takeIf {
                        now >= it.fetchedAt && now - it.fetchedAt < TimeUnit.DAYS.toMillis(7)
                    } ?: return null
                    return try { entry.expiresAt to withContext(AppDispatchers.CpuBounded) { decode(entry.body) } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                }
                val saved = restored(profileKey) {
                    YouTubeExploreParser.decodeArtistProfile(it, canonical)
                }
                if (saved != null) {
                    val profile = saved.second
                    fallback = profile
                    if (saved.first > now) {
                        val entry = ProfileLookup(saved.first, profile)
                        profileCache.put(key, entry)
                        profileCache.put("id:${profile.artist.id}", entry)
                        return@withLock profile
                    }
                }
                try {
                    val artist = fallback?.artist ?: lookupArtistIdentity(canonical, context)
                        ?: return@withLock null.also { profileCache.put(key, ProfileLookup(now + 60_000L, null)) }
                    val idProfileKey = "artist-profile-v3:id:${artist.id}"
                    if (fallback == null && idProfileKey != profileKey) {
                        restored(idProfileKey) { YouTubeExploreParser.decodeArtistProfile(it, artist) }?.let { byIdSaved ->
                            fallback = byIdSaved.second
                            if (byIdSaved.first > now) {
                                val entry = ProfileLookup(byIdSaved.first, byIdSaved.second)
                                profileCache.put(key, entry)
                                profileCache.put("id:${artist.id}", entry)
                                return@withLock byIdSaved.second
                            }
                        }
                    }
                    val body = com.example.recommendation.DiscoveryRequestCoordinator.network(essential = true) {
                        YouTubeAudioStreamService.discoveryResponse("browse", artist.id, "US")
                    }
                    val profile = withContext(AppDispatchers.CpuBounded) { YouTubeExploreParser.artistProfile(JSONObject(body), artist) }
                    if (com.example.data.repository.CanonicalArtistIdentity.isValidBrowseIdFormat(artist.id) &&
                        com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(artist.id) !=
                        com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(profile.artist.id)
                    ) {
                        com.example.data.repository.CanonicalArtistIdentity.registerAliasBrowseId(artist.id, profile.artist.id, context)
                    }
                    if (com.example.data.repository.CanonicalArtistIdentity.isValidBrowseIdFormat(selected.id) &&
                        com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(selected.id) !=
                        com.example.data.repository.CanonicalArtistIdentity.canonicalBrowseId(profile.artist.id)
                    ) {
                        com.example.data.repository.CanonicalArtistIdentity.registerAliasBrowseId(selected.id, profile.artist.id, context)
                    }
                    com.example.data.repository.CanonicalArtistIdentity.registerVerifiedArtist(
                        profile.artist,
                        extraAliases = listOf(selected.name, canonical.name) + selected.aliases + canonical.aliases,
                        context = context
                    )
                    val entry = ProfileLookup(System.currentTimeMillis() + 3_600_000L, profile)
                    profileCache.put(key, entry)
                    profileCache.put("id:${profile.artist.id}", entry)
                    val encoded = withContext(AppDispatchers.CpuBounded) { YouTubeExploreParser.encodeArtistProfile(profile) }
                    if (encoded.length <= 512 * 1024) {
                        metadata?.putBody("artist-profile-v3:id:${profile.artist.id}", encoded, 3_600_000L, checkpoint = true)
                    }
                    profile
                } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    profileCache.put(key, ProfileLookup(System.currentTimeMillis() + 30_000L, fallback, fallback == null))
                    fallback ?: throw IOException("Artist profile timed out", timeout)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    // A stale verified profile remains useful offline. Failures never
                    // become a permanent artist-not-found result or erase the browse ID.
                    profileCache.put(key, ProfileLookup(System.currentTimeMillis() + 30_000L, fallback, fallback == null))
                    fallback ?: throw error
                }
            }
        }

    suspend fun artistPhoto(name: String): String? = artistProfile(com.example.data.repository.CatalogArtist("", name))?.artist?.image

    internal suspend fun postYouTubeWeb(endpoint: String, payload: JSONObject): String = withContext(AppDispatchers.Io) {
        val body = JSONObject(payload.toString()).apply {
            if (!has("context")) {
                put("context", JSONObject().put("client", JSONObject()
                    .put("clientName", "WEB")
                    .put("clientVersion", "2.20250101.00.00")
                    .put("hl", "en")
                    .put("gl", "US")))
            }
        }
        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/$endpoint")
            .post(body.toString().toRequestBody(jsonMediaType))
            .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .addHeader("Origin", "https://www.youtube.com")
            .addHeader("Referer", "https://www.youtube.com/")
            .build()
        httpClient.catalogRequest(request)
    }


    /**
     * Searches YouTube Music using the official Innertube WEB_REMIX API.
     * Returns a list of standardized MusicTrack objects with source = "YouTube Music".
     */
    suspend fun searchSongs(query: String, limit: Int = 25, songsOnly: Boolean = false): List<MusicTrack> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()

        try {
            if (songsOnly) return@withContext searchSongsPage(query).tracks.take(limit)
            val profile = YouTubeClient.WEB_REMIX
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", profile.clientName)
                        put("clientVersion", profile.clientVersion)
                        put("hl", "en")
                        put("gl", "US")
                    })
                })
                put("query", query.trim())
                if (songsOnly) put("params", "EgWKAQIIAWoKEAkQBRAKEAMQBA==")
            }

            val request = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/search")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .addHeader("User-Agent", profile.userAgent)
                .addHeader("Referer", "https://music.youtube.com/")
                .addHeader("Origin", "https://music.youtube.com")
                .addHeader("X-YouTube-Client-Name", profile.clientId)
                .addHeader("X-YouTube-Client-Version", profile.clientVersion)
                .build()

            val body = httpClient.catalogRequest(request)
            withContext(AppDispatchers.CpuBounded) {
                (parseSearchResults(body, limit) + parseSongSearchPage(body).tracks).distinctBy { it.id }.take(limit)
            }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            Log.e(TAG, "Error searching YouTube Music: ${e.message}")
            emptyList()
        }
    }

    fun hasAuthenticatedAccount(): Boolean = YouTubeAudioStreamService.discoveryAccountSession() != null

    /** Opaque cache partition from an actual SDK account; no credentials are persisted. */
    fun discoveryAccountIdentity(): String = YouTubeAudioStreamService.accountIdentity(YouTubeAudioStreamService.discoveryAccountSession())

    internal suspend fun homeWithFallback(primary: suspend () -> YouTubeHomeParser.ParsedHomeFeed,
        fallback: suspend () -> YouTubeHomeParser.ParsedHomeFeed): YouTubeHomeParser.ParsedHomeFeed {
        var primaryFailure: String? = null
        val native = try { primary() } catch (cancelled: CancellationException) {
            android.util.Log.d("NativeHome", "failure stage=primary category=cancelled"); throw cancelled
        } catch (error: Exception) {
            primaryFailure = error.javaClass.simpleName
            android.util.Log.d("NativeHome", "failure stage=primary category=$primaryFailure")
            null
        }
        if (native != null && !native.isError) return native
        return try { fallback() } catch (cancelled: CancellationException) {
            android.util.Log.d("NativeHome", "failure stage=fallback category=cancelled"); throw cancelled
        } catch (error: Exception) {
            android.util.Log.d("NativeHome", "failure stage=fallback category=${error.javaClass.simpleName}")
            YouTubeHomeParser.ParsedHomeFeed(emptyList(), null, isError = true,
                errorMessage = "Native browse failed (${primaryFailure ?: native?.errorMessage ?: "empty"}); fallback failed (${error.javaClass.simpleName})")
        }
    }

    /** Successful empty feeds are authoritative; ordinary failures get one anonymous HTTP fallback. */
    suspend fun getHomeRecommendations(countryCode: String, continuation: String? = null,
        languageCode: String = com.example.data.local.AppLanguage.catalogTag, includeAccount: Boolean = hasAuthenticatedAccount(), essential: Boolean = false,
        browseId: String = "FEmusic_home"
    ): YouTubeHomeParser.ParsedHomeFeed = withContext(AppDispatchers.Io) {
        require(browseId in setOf("FEmusic_home", "FEmusic_new_releases", "FEmusic_explore"))
        val region = countryCode.takeIf { it.matches(Regex("[A-Za-z]{2}")) }?.uppercase(java.util.Locale.ROOT) ?: "US"
        val account = YouTubeAudioStreamService.discoveryAccountSession().takeIf { includeAccount }
        val identity = YouTubeAudioStreamService.accountIdentity(account)
        android.util.Log.d("NativeHome", "request browse=$browseId authRequested=$includeAccount region=$region language=$languageCode continuation=${continuation != null}")
        homeWithFallback(primary = {
            val body = com.example.recommendation.DiscoveryRequestCoordinator.network(essential = essential) {
                kotlinx.coroutines.withTimeoutOrNull(4_000L) {
                    if (account != null) YouTubeAudioStreamService.connectedDiscoveryResponse(account, "browse", browseId,
                        continuation, region, languageCode)
                    else YouTubeAudioStreamService.discoveryResponse("browse", browseId, region,
                        continuation = continuation, languageCode = languageCode)
                } ?: throw java.io.IOException("Home request timed out")
            }
            withContext(AppDispatchers.CpuBounded) { val root = com.example.performance.BackgroundWorkCoordinator.traceWork("Home JSON decoding") { JSONObject(body) }
                android.util.Log.d("NativeHome", "shape=" + listOf("contents", "continuationContents", "onResponseReceivedActions", "onResponseReceivedCommands", "onResponseReceivedEndpoints", "error").filter(root::has).joinToString(","))
                YouTubeHomeParser.parseHomeFeedCooperatively(root, continuation, region, languageCode)
                .copy(accountIdentity = identity) }
        }, fallback = {
            // An account-scoped cursor cannot be appended to an anonymous feed.
            if (continuation != null && includeAccount) throw java.io.IOException("Home continuation requires its original session")
            val client = YouTubeClient.WEB_REMIX
            val payload = JSONObject().put("context", JSONObject().put("client", JSONObject()
                .put("clientName", client.clientName).put("clientVersion", client.clientVersion)
                .put("hl", languageCode).put("gl", region)))
            if (continuation == null) payload.put("browseId", browseId) else payload.put("continuation", continuation)
            val request = Request.Builder().url("https://music.youtube.com/youtubei/v1/browse")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("User-Agent", client.userAgent).header("Referer", "https://music.youtube.com/")
                .header("Origin", "https://music.youtube.com").header("X-YouTube-Client-Name", client.clientId)
                .header("X-YouTube-Client-Version", client.clientVersion).build()
            val body = com.example.recommendation.DiscoveryRequestCoordinator.network(essential = essential) {
                kotlinx.coroutines.withTimeoutOrNull(4_000L) { httpClient.catalogRequest(request) }
                    ?: throw java.io.IOException("Home fallback timed out")
            }
            withContext(AppDispatchers.CpuBounded) { YouTubeHomeParser.parseHomeFeedCooperatively(
                com.example.performance.BackgroundWorkCoordinator.traceWork("Home JSON decoding") { JSONObject(body) }, continuation, region, languageCode)
                .copy(accountIdentity = "anonymous") }
        }).also { result ->
            android.util.Log.d("NativeHome", "response browse=$browseId auth=${result.accountIdentity != null && result.accountIdentity != "anonymous"} shelves=${result.shelves.size} cursor=${result.continuationToken != null} result=${if (result.isError) "failed" else if (result.shelves.isEmpty()) "empty" else "success"}")
        }
    }

    /**
     * Profile-based recommendation shelf ("Music for You") using selected country and languages.
     * Lightweight, bounded (max 3 targeted queries), rotating strategy for >3 languages, preserving server relevance ordering.
     */
    data class ProfileShelfResult(val shelf: com.example.data.model.ServerHomeShelf?, val isError: Boolean = false)
    suspend fun getProfileShelf(countryCode: String, languages: List<String>, rotationOffset: Int = 0): com.example.data.model.ServerHomeShelf? =
        getProfileShelfResult(countryCode, languages, rotationOffset).shelf

    suspend fun getProfileShelfResult(countryCode: String, languages: List<String>, rotationOffset: Int = 0,
        forceRefresh: Boolean = false): ProfileShelfResult = withContext(AppDispatchers.Io) {
        profileShelfResult(countryCode, languages, rotationOffset, queryOwnsTimeout = true) { query, language, region ->
            // One transport per language. The general search helper's native+HTTP
            // fallback can otherwise multiply three optional queries into many requests.
            searchSongsPage(query, useInnerTubeX = false, countryCode = region,
                languageCode = language, forceRefresh = forceRefresh, transportTimeoutMs = 4_000L).let { page ->
                page.copy(tracks = page.tracks.filter { it.id in page.catalogueSongIds &&
                    com.example.recommendation.HomeRecommendationPolicy.verified(it) })
            }
        }.let { result ->
            result.copy(shelf = result.shelf?.let { shelf ->
                shelf.copy(items = shelf.tracks.map { com.example.data.model.ServerHomeItem.Song(it, YOUTUBE_AUDIO_TRACK) })
            })
        }
    }

    internal suspend fun profileShelfResult(countryCode: String, languages: List<String>, rotationOffset: Int = 0,
        queryOwnsTimeout: Boolean = false, languageCode: String = com.example.data.local.AppLanguage.catalogTag,
        query: suspend (String, String, String) -> SongSearchPage): ProfileShelfResult {
        val region = countryCode.takeIf { it.matches(Regex("[A-Za-z]{2}")) }?.uppercase(java.util.Locale.ROOT) ?: "US"
        val cleaned = languages.map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase(java.util.Locale.ROOT) }
        
        // Rotating window for >3 selected languages across refreshes
        val selectedLanguages = if (cleaned.isEmpty()) emptyList() else if (cleaned.size <= 3) cleaned else {
            val offset = (rotationOffset % cleaned.size + cleaned.size) % cleaned.size
            (0 until minOf(3, cleaned.size)).map { cleaned[(offset + it) % cleaned.size] }
        }

        val queries = selectedLanguages.map { "$it Hits" }.ifEmpty { listOf("Top Hits") }
        val results = mutableListOf<List<MusicTrack>>()
        var hadResponse = false
        for (q in queries) {
            val page = try {
                com.example.performance.BackgroundWorkCoordinator.awaitOptionalBatch()
                // Production searches time only their transport. An admitted CPU
                // continuation may wait through a gesture without losing its response.
                if (queryOwnsTimeout) query(q, languageCode, region)
                else kotlinx.coroutines.withTimeoutOrNull(4_000L) { query(q, languageCode, region) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { null }
            if (page != null) hadResponse = true
            if (page != null && page.tracks.isNotEmpty()) {
                results.add(page.tracks)
            }
        }
        if (results.isEmpty()) return ProfileShelfResult(null, isError = !hadResponse)
        return withContext(AppDispatchers.CpuBounded) {
            val interleaved = mutableListOf<MusicTrack>()
            val seen = mutableSetOf<String>()
            val maxLen = results.maxOf { it.size }
            for (i in 0 until maxLen) {
                for (list in results) {
                    if (i < list.size) {
                        val t = list[i]
                        if (seen.add(t.id)) {
                            interleaved.add(t)
                            if (interleaved.size >= 15) break
                        }
                    }
                }
                if (interleaved.size >= 15) break
            }
            if (interleaved.isEmpty()) return@withContext ProfileShelfResult(null)
            ProfileShelfResult(com.example.data.model.ServerHomeShelf(
                id = "profile_shelf_music_for_you",
                title = "Music for You",
                subtitle = "Based on your music preferences",
                tracks = interleaved
            ))
        }
    }

    /**
     * Resolves genuine YouTube video ID for any seed track (using direct reference or accurate search).
     */
    suspend fun resolveSeedVideoId(seed: MusicTrack): String? = withContext(Dispatchers.IO) {
        val direct = YouTubeAudioStreamService.videoIdFromReference(seed.id, seed.audioUrl)
        if (direct != null && YouTubeAudioStreamService.isVideoId(direct)) return@withContext direct
        val query = "${seed.title} ${seed.artist}".trim()
        if (query.isBlank()) return@withContext null
        try {
            val native = try { searchSongsPage(query, useInnerTubeX = true).tracks }
                catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            val candidates = native.ifEmpty {
                try { searchSongsPage(query, useInnerTubeX = false).tracks } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            }
            val candidate = withContext(AppDispatchers.CpuBounded) { matchRadioSeed(seed, candidates) }
            candidate?.let { YouTubeAudioStreamService.videoIdFromReference(it.id, it.audioUrl) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { null }
    }

    internal fun matchRadioSeed(seed: MusicTrack, candidates: List<MusicTrack>): MusicTrack? =
        candidates.firstOrNull { com.example.data.repository.RecordingIdentity.providerConfidence(seed, it) != null }

    /** Direct native YouTube Music radio recommendations preserving server ordering. */
    suspend fun getRadioRecommendations(videoId: String, limit: Int = 40, countryCode: String? = null,
        excludedTrackIds: Set<String> = emptySet(), catalogueOnly: Boolean = false): List<MusicTrack> = withContext(Dispatchers.IO) {
        if (!YouTubeAudioStreamService.isVideoId(videoId) || limit <= 0) return@withContext emptyList()
        val region = countryCode?.takeIf { it.matches(Regex("[A-Za-z]{2}")) }?.uppercase(java.util.Locale.ROOT) ?: "US"
        val language = com.example.data.local.AppLanguage.catalogTag
        val account = YouTubeAudioStreamService.discoveryAccountSession()
        if (account != null) {
            try {
                val personalized = loadYouTubeRadioQueue(videoId, excludedTrackIds, limit, catalogueOnly) { request ->
                    YouTubeAudioStreamService.connectedDiscoveryResponse(account, "radio", request.videoId.orEmpty(),
                        request.continuation, region, language, request.playlistId)
                }
                if (personalized.isNotEmpty()) return@withContext personalized
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { /* A fresh public request owns its own cursor. */ }
        }
        try {
            val parsed = loadYouTubeRadioQueue(videoId, excludedTrackIds, limit, catalogueOnly) { request ->
                YouTubeAudioStreamService.discoveryResponse("radio", request.videoId.orEmpty(), region,
                    params = request.playlistId, continuation = request.continuation, languageCode = language)
            }
            if (parsed.isNotEmpty()) return@withContext parsed
        } catch (e: CancellationException) { throw e } catch (_: Exception) {}

        try {
            val parsed = loadYouTubeRadioQueue(videoId, excludedTrackIds, limit, catalogueOnly) { page ->
                val payload = JSONObject().apply {
                    put("context", JSONObject().put("client", JSONObject()
                        .put("clientName", "WEB_REMIX").put("clientVersion", "1.20231204.01.00")
                        .put("hl", language).put("gl", region)))
                    if (page.continuation != null) put("continuation", page.continuation)
                    else {
                        page.videoId?.let { put("videoId", it) }
                        put("playlistId", page.playlistId)
                        put("params", "wAEB")
                        put("isAudioOnly", true)
                    }
                }
                val request = Request.Builder().url("https://music.youtube.com/youtubei/v1/next")
                    .post(payload.toString().toRequestBody(jsonMediaType))
                    .header("User-Agent", "Mozilla/5.0").header("Referer", "https://music.youtube.com/").build()
                httpClient.catalogRequest(request)
            }
            if (parsed.isNotEmpty()) return@withContext parsed
        } catch (e: CancellationException) { throw e } catch (_: Exception) {}

        try {
            loadYouTubeRadioQueue(videoId, excludedTrackIds, limit, catalogueOnly) { request ->
                val initial = request.videoId != null
                YouTubeAudioStreamService.discoveryResponse(if (initial) "related" else "radio",
                    request.videoId.orEmpty(), region, params = request.playlistId,
                    continuation = request.continuation, languageCode = language)
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
    }

    private fun parseSearchResults(jsonString: String, limit: Int): List<MusicTrack> {
        val tracks = mutableListOf<MusicTrack>()
        try {
            val root = JSONObject(jsonString)
            val contents = root.optJSONObject("contents") ?: return emptyList()
            val tabbed = contents.optJSONObject("tabbedSearchResultsRenderer") ?: return emptyList()
            val tabs = tabbed.optJSONArray("tabs") ?: return emptyList()
            if (tabs.length() == 0) return emptyList()

            val tabRenderer = tabs.getJSONObject(0).optJSONObject("tabRenderer") ?: return emptyList()
            val content = tabRenderer.optJSONObject("content") ?: return emptyList()
            val sectionListRenderer = content.optJSONObject("sectionListRenderer") ?: return emptyList()
            val sections = sectionListRenderer.optJSONArray("contents") ?: return emptyList()

            for (i in 0 until sections.length()) {
                val section = sections.getJSONObject(i)
                val itemSection = section.optJSONObject("itemSectionRenderer")
                val musicShelf = section.optJSONObject("musicShelfRenderer")

                val items: JSONArray? = itemSection?.optJSONArray("contents")
                    ?: musicShelf?.optJSONArray("contents")

                if (items != null) {
                    for (j in 0 until items.length()) {
                        val itemObj = items.getJSONObject(j)
                        val r = itemObj.optJSONObject("musicResponsiveListItemRenderer") ?: continue

                        val track = parseListItemRenderer(r)
                        if (track != null) {
                            tracks.add(track)
                            if (tracks.size >= limit) return tracks
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error parsing YTMusic search results: ${e.message}")
        }
        return tracks
    }

    internal fun parseListItemRenderer(
        r: JSONObject,
        parentArtist: com.example.data.repository.CatalogArtist? = null
    ): MusicTrack? {
        try {
            val flexCols = r.optJSONArray("flexColumns") ?: return null
            if (flexCols.length() == 0) return null

            // Title
            val col0 = flexCols.getJSONObject(0)
            val text0 = col0.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")
            val runs0 = text0?.optJSONArray("runs") ?: return null
            if (runs0.length() == 0) return null
            val rawTitle = (0 until runs0.length()).joinToString("") {
                runs0.optJSONObject(it)?.optString("text").orEmpty()
            }.trim()
            if (rawTitle.isBlank()) return null

            // Only verified MUSIC_PAGE_TYPE_ARTIST / album browse endpoints identify structured fields.
            var album = "Unknown"
            var durationMs = 0L
            var releaseYear = ""
            for (columnIndex in 1 until flexCols.length()) {
                val runs = flexCols.optJSONObject(columnIndex)
                    ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.optJSONObject("text")?.optJSONArray("runs") ?: continue
                for (index in 0 until runs.length()) {
                    val run = runs.optJSONObject(index) ?: continue
                    val text = run.optString("text").trim()
                    val nav = run.optJSONObject("navigationEndpoint")
                    val endpoint = nav?.optJSONObject("browseEndpoint")
                        ?: nav?.optJSONObject("innertubeCommand")?.optJSONObject("browseEndpoint")
                    val type = endpoint?.optJSONObject("browseEndpointContextSupportedConfigs")
                        ?.optJSONObject("browseEndpointContextMusicConfig")?.optString("pageType").orEmpty()
                    val browseId = endpoint?.optString("browseId").orEmpty()
                    when {
                        text.isNotBlank() && (type == "MUSIC_PAGE_TYPE_ALBUM" || browseId.startsWith("MPRE") || browseId.startsWith("OLAK5uy_")) -> album = text
                        text.matches(Regex("[0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?")) -> durationMs = parseDurationText(text)
                        text.matches(Regex("(?:19|20)[0-9]{2}")) -> releaseYear = text
                    }
                }
            }
            val fixedColumns = r.optJSONArray("fixedColumns")
            for (index in 0 until (fixedColumns?.length() ?: 0)) {
                val text = fixedColumns?.optJSONObject(index)?.optJSONObject("musicResponsiveListItemFixedColumnRenderer")
                    ?.optJSONObject("text")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text").orEmpty()
                if (text.matches(Regex("[0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?"))) durationMs = parseDurationText(text)
            }

            // Video ID
            var videoId = r.optJSONObject("playlistItemData")?.optString("videoId", "") ?: ""
            if (videoId.isBlank()) {
                val overlay = r.optJSONObject("overlay")
                    ?.optJSONObject("musicItemThumbnailOverlayRenderer")
                    ?.optJSONObject("content")
                    ?.optJSONObject("musicPlayButtonRenderer")
                videoId = overlay?.optJSONObject("playNavigationEndpoint")
                    ?.optJSONObject("watchEndpoint")
                    ?.optString("videoId", "") ?: ""
            }
            if (videoId.isBlank()) {
                videoId = r.optJSONObject("navigationEndpoint")
                    ?.optJSONObject("watchEndpoint")
                    ?.optString("videoId", "") ?: ""
            }
            if (!YouTubeAudioStreamService.isVideoId(videoId)) return null

            val trackCredits = YouTubeExploreParser.trackArtistCredits(r, parentArtist)
            val verifiedArtistNames = trackCredits.filter { it.verified }.map { it.name }
                .distinctBy(com.example.data.repository.CatalogNames::normalize)
            val displayArtists = trackCredits.map { it.name }
                .distinctBy(com.example.data.repository.CatalogNames::normalize)
            if (trackCredits.isNotEmpty()) {
                com.example.data.repository.CanonicalArtistIdentity.registerTrackCredits("yt_$videoId", trackCredits)
            }

            // Thumbnail
            var thumbUrl = YouTubeExploreParser.thumbnail(r, squareOnly = true).ifBlank { YouTubeExploreParser.thumbnail(r) }
            if (thumbUrl.isBlank()) {
                thumbUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
            }

            val cleanTitle = rawTitle.replace(Regex("&amp;"), "&")
                .replace(Regex("&#39;"), "'")
                .replace(Regex("&quot;"), "\"")
                .replace(Regex("(?i)\\b(?:youtube\\s*music|youtube|jiosaavn|saavn)\\b"), "")
                .trim()

            val artistJoined = displayArtists.joinToString(", ")
                .replace(Regex("(?i)\\b(?:youtube\\s*music|youtube|jiosaavn|saavn)\\b"), "")
                .trim()
            val cleanArtist = artistJoined.ifBlank { "Unknown" }

            val cleanAlbum = album.replace(Regex("(?i)\\b(?:youtube\\s*music|youtube|jiosaavn|saavn)\\b"), "")
                .trim().ifBlank { "Single" }

            return MusicTrack(
                id = "yt_$videoId",
                title = cleanTitle,
                originalProviderTitle = rawTitle,
                artist = cleanArtist,
                album = cleanAlbum,
                durationMs = durationMs,
                coverUrl = thumbUrl,
                audioUrl = YouTubeAudioStreamService.playbackUri("yt_$videoId", ""),
                bitrateKbps = 0,
                qualityBadge = "HQ Stream",
                genre = r.optString("genre", "Unknown").ifBlank { "Unknown" },
                language = r.optString("language", "Unknown").ifBlank { "Unknown" },
                year = releaseYear,
                isrc = r.optString("isrc", ""),
                source = "YouTube Music",
                singers = YouTubeExploreParser.singerCredits(displayArtists, verifiedArtistNames),
                primaryArtists = verifiedArtistNames.ifEmpty { displayArtists },
                artistCredits = trackCredits
            )
        } catch (e: Exception) {
            return null
        }
    }

    private fun parseDurationText(text: String): Long {
        return try {
            val parts = text.split(":").map { it.trim().toLong() }
            when (parts.size) {
                2 -> (parts[0] * 60 + parts[1]) * 1000L
                3 -> (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000L
                else -> 0L
            }
        } catch (e: Exception) {
            0L
        }
    }

    data class YouTubePlaylistDetails(
        val title: String,
        val description: String,
        val coverUrl: String,
        val tracks: List<MusicTrack>
    )

    /**
     * Fetches tracks and metadata from a YouTube Music playlist ID using Innertube browse API.
     */
    suspend fun getPlaylistDetails(playlistId: String): YouTubePlaylistDetails? = withContext(Dispatchers.IO) {
        val cleanId = playlistId.removePrefix("VL")
        val browseId = if (cleanId.startsWith("MPREb_") || cleanId.startsWith("OLAK5uy_")) cleanId else "VL$cleanId"
        try {
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", "WEB_REMIX")
                        put("clientVersion", "1.20231204.01.00")
                        put("hl", "en")
                        put("gl", "US")
                    })
                })
                put("browseId", browseId)
            }

            val request = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/browse")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                .addHeader("Referer", "https://music.youtube.com/")
                .build()

            val body = httpClient.catalogRequest(request)
            val root = JSONObject(body)

            // Metadata from microformat
            val mf = root.optJSONObject("microformat")?.optJSONObject("microformatDataRenderer")
            var title = mf?.optString("title", "").orEmpty()
            val desc = mf?.optString("description", "").orEmpty()
            val thumbObj = mf?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            var coverUrl = if (thumbObj != null && thumbObj.length() > 0) {
                thumbObj.getJSONObject(thumbObj.length() - 1).optString("url", "")
            } else ""

            val contents = root.optJSONObject("contents")
            val tracks = mutableListOf<MusicTrack>()

            val twoCol = contents?.optJSONObject("twoColumnBrowseResultsRenderer")
            val singleCol = contents?.optJSONObject("singleColumnBrowseResultsRenderer")

            if (title.isBlank()) {
                val header = root.optJSONObject("header")
                    ?: twoCol?.optJSONObject("header")
                    ?: singleCol?.optJSONObject("header")
                val rHeader = header?.optJSONObject("musicResponsiveHeaderRenderer")
                    ?: header?.optJSONObject("musicDetailHeaderRenderer")
                    ?: header?.optJSONObject("musicEditablePlaylistDetailHeaderRenderer")?.optJSONObject("header")?.optJSONObject("musicResponsiveHeaderRenderer")
                    ?: header?.optJSONObject("musicEditablePlaylistDetailHeaderRenderer")?.optJSONObject("header")?.optJSONObject("musicDetailHeaderRenderer")
                    ?: header?.optJSONObject("musicHeaderRenderer")
                title = rHeader?.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text", "")
                    ?: rHeader?.optJSONObject("title")?.optString("simpleText", "").orEmpty()
                if (title.isBlank()) {
                    title = header?.optJSONObject("musicVisualHeaderRenderer")?.optJSONObject("title")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text", "")
                        ?: header?.optJSONObject("musicVisualHeaderRenderer")?.optJSONObject("title")?.optString("simpleText", "")
                        ?: root.optJSONObject("metadata")?.optJSONObject("playlistMetadataRenderer")?.optString("title", "").orEmpty()
                }
                if (coverUrl.isBlank()) {
                    val hThumbs = rHeader?.optJSONObject("thumbnail")?.optJSONObject("musicThumbnailRenderer")?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                    if (hThumbs != null && hThumbs.length() > 0) {
                        coverUrl = hThumbs.getJSONObject(hThumbs.length() - 1).optString("url", "")
                    }
                }
            }

            val first = com.example.connections.connectedYouTubePage(root)
            tracks += first.tracks.take(1000)
            var continuationToken = first.continuation

            var usedWebClient = false

            // Fallback to standard YouTube WEB client if WEB_REMIX returned no tracks (e.g. standard YouTube playlists)
            if (tracks.isEmpty() && continuationToken.isNullOrBlank()) {
                try {
                    val webPayload = JSONObject().apply {
                        put("context", JSONObject().apply {
                            put("client", JSONObject().apply {
                                put("clientName", "WEB")
                                put("clientVersion", "2.20240101.00.00")
                                put("hl", "en")
                                put("gl", "US")
                            })
                        })
                        put("browseId", browseId)
                    }

                    val webReq = Request.Builder()
                        .url("https://www.youtube.com/youtubei/v1/browse")
                        .post(webPayload.toString().toRequestBody(jsonMediaType))
                        .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                        .build()

                    run {
                        val webRoot = JSONObject(httpClient.catalogRequest(webReq))
                        val page = com.example.connections.connectedYouTubePage(webRoot)
                        tracks += page.tracks.take(1000)
                        continuationToken = page.continuation
                        usedWebClient = true

                        // Check web metadata
                        val webHeader = webRoot.optJSONObject("header")
                        if (title.isBlank()) {
                            val plHeader = webHeader?.optJSONObject("playlistHeaderRenderer")
                            title = plHeader?.optJSONObject("title")?.optString("simpleText", "").orEmpty()
                        }
                    }
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Log.w(TAG, "YouTube WEB client fallback error: ${e.message}")
                }
            }

            // PAGINATION: Continuously follow continuation tokens up to 1000 songs
            val seenContinuations = mutableSetOf<String>()
            while (tracks.size < 1000 && seenContinuations.size < 100) {
                val token = continuationToken?.takeIf { it.isNotBlank() && seenContinuations.add(it) } ?: break
                try {
                    val clientName = if (usedWebClient) "WEB" else "WEB_REMIX"
                    val clientVer = if (usedWebClient) "2.20240101.00.00" else "1.20231204.01.00"
                    val apiUrl = if (usedWebClient) "https://www.youtube.com/youtubei/v1/browse".toHttpUrl()
                    else "https://music.youtube.com/youtubei/v1/browse".toHttpUrl().newBuilder()
                        .addQueryParameter("ctoken", token).addQueryParameter("continuation", token).build()

                    val contPayload = JSONObject().apply {
                        put("context", JSONObject().apply {
                            put("client", JSONObject().apply {
                                put("clientName", clientName)
                                put("clientVersion", clientVer)
                                put("hl", "en")
                                put("gl", "US")
                            })
                        })
                        put("continuation", token)
                    }

                    val contRequest = Request.Builder()
                        .url(apiUrl)
                        .post(contPayload.toString().toRequestBody(jsonMediaType))
                        .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                        .apply {
                            if (!usedWebClient) addHeader("Referer", "https://music.youtube.com/")
                        }
                        .build()

                    val contBody = httpClient.catalogRequest(contRequest)
                    val contRoot = JSONObject(contBody)

                    val page = com.example.connections.connectedYouTubePage(contRoot)
                    tracks += page.tracks.take(1000 - tracks.size)
                    continuationToken = page.continuation
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    Log.w(TAG, "Pagination error fetching continuation: ${e.message}")
                    break
                }
            }

            if (title.isBlank()) title = "YouTube Music Playlist"

            YouTubePlaylistDetails(
                title = title,
                description = desc.ifBlank { "Imported from YouTube Music" },
                coverUrl = coverUrl,
                tracks = tracks
            )
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            Log.e(TAG, "Error fetching playlist details: ${e.message}")
            null
        }
    }

    internal fun parseAnyRenderer(
        item: JSONObject,
        parentArtist: com.example.data.repository.CatalogArtist? = null
    ): MusicTrack? {
        val r = item.optJSONObject("musicResponsiveListItemRenderer")
        if (r != null) return parseListItemRenderer(r, parentArtist = parentArtist)

        val pvr = item.optJSONObject("playlistVideoRenderer") ?: item.optJSONObject("playlistPanelVideoRenderer")
        if (pvr != null) {
            val vid = pvr.optString("videoId", "")
            val title = pvr.optJSONObject("title")
            val titleRuns = title?.optJSONArray("runs")
            val rawTitle = if (titleRuns != null) (0 until titleRuns.length()).joinToString("") {
                titleRuns.optJSONObject(it)?.optString("text").orEmpty()
            } else title?.optString("simpleText").orEmpty()
            val byline = pvr.optJSONObject("longBylineText") ?: pvr.optJSONObject("shortBylineText")
            val trackCredits = YouTubeExploreParser.trackArtistCredits(pvr, parentArtist)
            val verifiedNames = trackCredits.filter { it.verified }.map { it.name }
            val displayArtists = trackCredits.map { it.name }
            val bylineRuns = byline?.optJSONArray("runs")
            val rawArtist = displayArtists.joinToString(", ").ifBlank {
                // Preserve the complete leading byline, excluding view/like counts.
                (0 until (bylineRuns?.length() ?: 0)).map { bylineRuns?.optJSONObject(it)?.optString("text").orEmpty() }
                    .takeWhile { !it.contains('•') && !it.contains('·') }.joinToString("").trim()
                    .ifBlank { byline?.optString("simpleText").orEmpty() }
            }
            val durSec = pvr.optString("lengthSeconds", "0").toLongOrNull() ?: 0L
            val thumbUrl = YouTubeExploreParser.thumbnail(pvr)

            if (YouTubeAudioStreamService.isVideoId(vid) && rawTitle.isNotBlank() && rawTitle != "Private video" && rawTitle != "Deleted video") {
                if (trackCredits.isNotEmpty()) {
                    com.example.data.repository.CanonicalArtistIdentity.registerTrackCredits("yt_$vid", trackCredits)
                }
                val cleanTitle = cleanTitle(rawTitle)
                val cleanArtist = rawArtist.ifBlank { parentArtist?.name.orEmpty().ifBlank { "Unknown" } }
                return MusicTrack(
                    id = "yt_$vid",
                    title = cleanTitle,
                    originalProviderTitle = rawTitle,
                    artist = cleanArtist,
                    album = if (item.has("playlistPanelVideoRenderer")) "Unknown" else "YouTube Playlist",
                    durationMs = if (durSec > 0) durSec * 1000L else parseDurationText(pvr.optJSONObject("lengthText")?.optString("simpleText").orEmpty()),
                    coverUrl = thumbUrl.ifBlank { "https://i.ytimg.com/vi/$vid/maxresdefault.jpg" },
                    audioUrl = YouTubeAudioStreamService.playbackUri("yt_$vid", ""),
                    bitrateKbps = 0,
                    qualityBadge = "HQ Stream",
                    genre = "Unknown",
                    source = "YouTube Music",
                    singers = YouTubeExploreParser.singerCredits(displayArtists, verifiedNames),
                    primaryArtists = verifiedNames.ifEmpty { displayArtists },
                    artistCredits = trackCredits
                )
            }
        }

        val lvm = item.optJSONObject("lockupViewModel")
        if (lvm != null) {
            val vid = lvm.optString("contentId", "")
            val meta = lvm.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
            val rawTitle = meta?.optJSONObject("title")?.optString("content", "").orEmpty()
            val metadata = meta?.optJSONObject("metadata")
            val rawArtist = metadata?.optJSONArray("lines")?.optJSONObject(0)?.optJSONArray("runs")
                ?.optJSONObject(0)?.optString("text").orEmpty().ifBlank {
                    metadata?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")?.optJSONObject(0)
                        ?.optJSONArray("metadataParts")?.optJSONObject(0)?.optJSONObject("text")?.optString("content").orEmpty()
                }

            if (YouTubeAudioStreamService.isVideoId(vid) && rawTitle.isNotBlank() && rawTitle != "Private video" && rawTitle != "Deleted video") {
                val cleanTitle = cleanTitle(rawTitle)
                val cleanArtist = rawArtist.ifBlank { "YouTube Artist" }
                return MusicTrack(
                    id = "yt_$vid",
                    title = cleanTitle,
                    originalProviderTitle = rawTitle,
                    artist = cleanArtist,
                    album = "YouTube Playlist",
                    durationMs = 0L,
                    coverUrl = "https://i.ytimg.com/vi/$vid/maxresdefault.jpg",
                    audioUrl = YouTubeAudioStreamService.playbackUri("yt_$vid", ""),
                    bitrateKbps = 0,
                    qualityBadge = "HQ Stream",
                    genre = "Unknown",
                    source = "YouTube Music"
                )
            }
        }

        return null
    }

    private fun cleanTitle(raw: String): String = com.example.data.repository.CatalogNames.clean(raw)

    internal fun extractContinuationToken(obj: Any?): String? {
        if (obj == null) return null
        if (obj is JSONObject) {
            val continuations = obj.optJSONArray("continuations")
            if (continuations != null) {
                for (i in 0 until continuations.length()) {
                    val nextCont = continuations.optJSONObject(i)?.optJSONObject("nextContinuationData")
                        ?: continuations.optJSONObject(i)?.optJSONObject("reloadContinuationData")
                    val token = nextCont?.optString("continuation", "")
                    if (!token.isNullOrBlank()) return token
                }
            }
            val contents = obj.optJSONArray("contents") ?: obj.optJSONArray("items") ?: obj.optJSONArray("continuationItems")
            if (contents != null) {
                val tok = extractContinuationToken(contents)
                if (!tok.isNullOrBlank()) return tok
            }
        } else if (obj is JSONArray) {
            for (i in (obj.length() - 1) downTo 0) {
                val it = obj.optJSONObject(i) ?: continue
                val cir = it.optJSONObject("continuationItemRenderer")
                if (cir != null) {
                    val endpoint = cir.optJSONObject("continuationEndpoint")
                    val cmd = endpoint?.optJSONObject("continuationCommand") ?: endpoint?.optJSONObject("innertubeCommand")?.optJSONObject("continuationCommand")
                    val tok = cmd?.optString("token", "")
                    if (!tok.isNullOrBlank()) return tok
                }
                val civm = it.optJSONObject("continuationItemViewModel")
                if (civm != null) {
                    val cmd = civm.optJSONObject("continuationCommand")
                    var tok = cmd?.optString("token", "")
                    if (tok.isNullOrBlank()) {
                        tok = cmd?.optJSONObject("continuationCommand")?.optString("token", "")
                    }
                    if (tok.isNullOrBlank()) {
                        tok = cmd?.optJSONObject("innertubeCommand")?.optJSONObject("continuationCommand")?.optString("token", "")
                    }
                    if (!tok.isNullOrBlank()) return tok
                }
            }
        }
        return null
    }

    /**
     * Fetches tracks from a YouTube Music playlist ID using Innertube browse API.
     */
    suspend fun getPlaylistTracks(playlistId: String): List<MusicTrack> = withContext(Dispatchers.IO) {
        getPlaylistDetails(playlistId)?.tracks.orEmpty()
    }

    /**
     * Fetches trending recommendation songs for the Home Screen exclusively via YouTube Music API.
     */
    suspend fun getTrendingSongs(limit: Int = 25): List<MusicTrack> = withContext(Dispatchers.IO) {
        val trendingQueries = listOf("Top Hits", "Trending Songs", "Global Hits", "Billboard Top 50")
        try {
            val results = coroutineScope {
                trendingQueries.map { q ->
                    async {
                        try {
                            searchSongs(q, limit = limit / 2 + 5)
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }.awaitAll()
            }
            val flattened = results.flatten().distinctBy { it.id }
            if (flattened.isNotEmpty()) flattened.take(limit) else searchSongs("Top Music Hits", limit)
        } catch (e: Exception) {
            Log.w(TAG, "Error fetching trending songs from YouTube Music: ${e.message}")
            searchSongs("Top Music", limit)
        }
    }

    /**
     * Fetches profile/language/country tailored recommendation tracks exclusively via YouTube Music API.
     */
    suspend fun getTrendingSongsForProfile(
        country: String,
        languages: List<String>,
        limit: Int = 25
    ): List<MusicTrack> = withContext(Dispatchers.IO) {
        try {
            val queries = mutableListOf<String>()
            languages.filter { it.isNotBlank() }.forEach { lang ->
                queries.add("$lang top songs")
                queries.add("$lang trending hits")
            }
            if (country.isNotBlank()) {
                queries.add("Top songs in $country")
            }
            if (queries.isEmpty()) {
                queries.add("Top Worldwide Hits")
            }

            val results = coroutineScope {
                queries.take(6).map { q ->
                    async {
                        try {
                            searchSongs(q, limit = 8)
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }.awaitAll()
            }
            results.flatten().distinctBy { it.id }.take(limit)
        } catch (e: Exception) {
            Log.w(TAG, "Error fetching profile recommendations from YouTube Music: ${e.message}")
            emptyList()
        }
    }

    /**
     * Fetches Punjabi hits exclusively via YouTube Music API.
     */
    suspend fun getPunjabiHits(limit: Int = 15): List<MusicTrack> = withContext(Dispatchers.IO) {
        val queries = listOf("Diljit Dosanjh hits", "Sidhu Moose Wala hits", "Karan Aujla hits", "AP Dhillon hits", "Amrinder Gill hits", "Top Punjabi Hits")
        try {
            val results = coroutineScope {
                queries.map { q ->
                    async {
                        try {
                            searchSongs(q, limit = 6)
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }.awaitAll()
            }
            results.flatten().distinctBy { it.id }.take(limit)
        } catch (e: Exception) {
            Log.w(TAG, "Error fetching Punjabi hits from YouTube Music: ${e.message}")
            searchSongs("Top Punjabi Songs", limit)
        }
    }

    /**
     * Fetches Era-specific hits exclusively via YouTube Music API.
     */
    suspend fun getEraHits(limit: Int = 15): List<MusicTrack> = withContext(Dispatchers.IO) {
        val queries = listOf("90s Bollywood Classics", "2000s Bollywood Hits", "Retro Golden Hits", "Kumar Sanu hits", "Udit Narayan hits", "Sonu Nigam hits")
        try {
            val results = coroutineScope {
                queries.map { q ->
                    async {
                        try {
                            searchSongs(q, limit = 6)
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }.awaitAll()
            }
            results.flatten().distinctBy { it.id }.take(limit)
        } catch (e: Exception) {
            Log.w(TAG, "Error fetching Era hits from YouTube Music: ${e.message}")
            searchSongs("90s and 2000s Bollywood Hits", limit)
        }
    }

}
