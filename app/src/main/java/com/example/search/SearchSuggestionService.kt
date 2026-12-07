package com.example.search

import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.remote.YouTubeExploreParser
import com.example.data.remote.catalogRequest
import com.example.data.repository.CatalogDestination
import com.example.data.repository.CatalogNames
import com.example.performance.AppDispatchers
import com.example.recommendation.DiscoveryRequestCoordinator
import com.metrolist.innertubex.models.YouTubeClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Lightweight, strictly anonymous search suggestion & live media preview service.
 *
 * - Never sends account cookies or login headers so intermediate typing never
 *   pollutes account search history.
 * - Shares a single parsed response between the 180 ms text autocomplete stage
 *   and the 350 ms live media stage via in-flight coalescing and a bounded LRU cache.
 * - Falls back to anonymous unfiltered media search when suggestions return
 *   insufficient live media results (capped at 15 items).
 */
class SearchSuggestionService(
    private val fetchSuggestionsJson: suspend (query: String, region: String, language: String) -> String =
        ::defaultFetchSuggestionsJson,
    private val fetchAnonymousMediaJson: suspend (query: String, region: String, language: String) -> String =
        ::defaultFetchAnonymousMediaJson,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = AppDispatchers.Io,
    private val parsingDispatcher: CoroutineDispatcher = AppDispatchers.CpuBounded
) {
    private data class CacheKey(val normalizedQuery: String, val region: String, val language: String)
    private data class CachedSnapshot(val snapshot: SearchSuggestionsSnapshot, val storedAtMs: Long)

    private val lock = Any()
    private val cache = object : LinkedHashMap<CacheKey, CachedSnapshot>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, CachedSnapshot>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }
    private val inFlight = mutableMapOf<CacheKey, CompletableDeferred<SearchSuggestionsSnapshot>>()
    private var epoch = 0L

    private val fallbackCache = object : LinkedHashMap<CacheKey, Pair<Long, List<SearchLiveMediaItem>>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, Pair<Long, List<SearchLiveMediaItem>>>?): Boolean =
            size > 32
    }
    private val fallbackInFlight = mutableMapOf<CacheKey, CompletableDeferred<List<SearchLiveMediaItem>>>()

    fun getCached(query: String, region: String, language: String): SearchSuggestionsSnapshot? {
        val key = keyOf(query, region, language) ?: return null
        return synchronized(lock) {
            val hit = cache[key] ?: return null
            if (clock() - hit.storedAtMs > CACHE_TTL_MS) {
                cache.remove(key)
                null
            } else {
                hit.snapshot
            }
        }
    }

    /**
     * Fetches (or reuses cached/in-flight) anonymous suggestion response containing BOTH
     * text autocomplete suggestions and live media suggestions so neither pipeline duplicates requests.
     */
    suspend fun fetchSuggestions(
        query: String,
        region: String = "US",
        language: String = "en"
    ): SearchSuggestionsSnapshot {
        val trimmed = query.trim()
        val key = keyOf(trimmed, region, language)
            ?: return SearchSuggestionsSnapshot(query = trimmed, isComplete = true)
        while (true) {
            currentCoroutineContext().ensureActive()
            val created = CompletableDeferred<SearchSuggestionsSnapshot>()
            val existing = synchronized(lock) {
                getCached(trimmed, region, language)?.let { return it }
                inFlight.putIfAbsent(key, created)
            }
            if (existing != null) {
                try {
                    return existing.await()
                } catch (cancelled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    if (cancelled is SuggestionsInvalidated) throw cancelled
                    continue
                }
            }
            try {
                val body = withTimeoutOrNull(SUGGESTION_TIMEOUT_MS) {
                    withContext(ioDispatcher) {
                        fetchSuggestionsJson(trimmed, key.region, key.language)
                    }
                }
                val parsed = if (body.isNullOrBlank()) {
                    SearchSuggestionsSnapshot(query = trimmed, isComplete = true)
                } else {
                    withContext(parsingDispatcher) {
                        YouTubeExploreParser.parseSearchSuggestions(
                            query = trimmed,
                            root = JSONObject(body),
                            country = key.region,
                            language = key.language,
                            maxText = MAX_TEXT_SUGGESTIONS,
                            maxMedia = MAX_LIVE_MEDIA_SUGGESTIONS
                        )
                    }
                }
                currentCoroutineContext().ensureActive()
                synchronized(lock) {
                    if (inFlight[key] !== created) throw SuggestionsInvalidated()
                    if (!body.isNullOrBlank()) cache[key] = CachedSnapshot(parsed, clock())
                    created.complete(parsed)
                }
                return parsed
            } catch (cancelled: CancellationException) {
                created.cancel(cancelled)
                throw cancelled
            } catch (_: Exception) {
                val empty = SearchSuggestionsSnapshot(query = trimmed, isComplete = true)
                created.complete(empty)
                return empty
            } finally {
                synchronized(lock) { inFlight.remove(key, created) }
            }
        }
    }

    /**
     * Resolves live media suggestions (tracks, artists, albums, capped at 15).
     * Reuses the shared suggestion response first; only calls anonymous media-search fallback
     * when the suggestion response contains fewer than [MIN_MEDIA_BEFORE_FALLBACK] items.
     */
    suspend fun fetchLiveMediaSuggestions(
        query: String,
        region: String = "US",
        language: String = "en"
    ): SearchSuggestionsSnapshot {
        val trimmed = query.trim()
        val revision = synchronized(lock) { epoch }
        val base = fetchSuggestions(trimmed, region, language)
        if (base.mediaSuggestions.size >= MIN_MEDIA_BEFORE_FALLBACK || trimmed.length < 2) {
            return base.copy(mediaSuggestions = base.mediaSuggestions.take(MAX_LIVE_MEDIA_SUGGESTIONS))
        }
        if (base.fromFallback) return base
        val fallbackMedia = fetchAnonymousMediaFallback(trimmed, region, language)
        if (fallbackMedia.isEmpty()) return base
        val merged = linkedMapOf<String, SearchLiveMediaItem>()
        base.mediaSuggestions.forEach { merged.putIfAbsent(it.key, it) }
        fallbackMedia.forEach { if (merged.size < MAX_LIVE_MEDIA_SUGGESTIONS) merged.putIfAbsent(it.key, it) }
        val updated = base.copy(
            mediaSuggestions = merged.values.take(MAX_LIVE_MEDIA_SUGGESTIONS),
            fromFallback = true,
            isComplete = true
        )
        currentCoroutineContext().ensureActive()
        keyOf(trimmed, region, language)?.let { key ->
            synchronized(lock) {
                if (revision != epoch) throw SuggestionsInvalidated()
                cache[key] = CachedSnapshot(updated, clock())
            }
        }
        return updated
    }

    private suspend fun fetchAnonymousMediaFallback(
        query: String,
        region: String,
        language: String
    ): List<SearchLiveMediaItem> {
        val key = keyOf(query, region, language) ?: return emptyList()
        while (true) {
            currentCoroutineContext().ensureActive()
            val created = CompletableDeferred<List<SearchLiveMediaItem>>()
            val existing = synchronized(lock) {
                fallbackCache[key]?.takeIf { clock() - it.first in 0..CACHE_TTL_MS }?.let { return it.second }
                fallbackInFlight.putIfAbsent(key, created)
            }
            if (existing != null) {
                try {
                    return existing.await()
                } catch (cancelled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    if (cancelled is SuggestionsInvalidated) throw cancelled
                    continue
                }
            }
            try {
                val body = withTimeoutOrNull(FALLBACK_MEDIA_TIMEOUT_MS) {
                    withContext(ioDispatcher) {
                        fetchAnonymousMediaJson(query, key.region, key.language)
                    }
                }
                val items = if (body.isNullOrBlank()) {
                    emptyList()
                } else {
                    withContext(parsingDispatcher) {
                        val job = currentCoroutineContext()
                        val parsed = YouTubeExploreParser.parseUnfilteredSearch(
                            root = JSONObject(body),
                            country = key.region,
                            language = key.language
                        ) { job.ensureActive() }
                        buildLiveMediaFromUnfiltered(parsed, MAX_LIVE_MEDIA_SUGGESTIONS)
                    }
                }
                currentCoroutineContext().ensureActive()
                synchronized(lock) {
                    if (fallbackInFlight[key] !== created) throw SuggestionsInvalidated()
                    if (!body.isNullOrBlank()) fallbackCache[key] = clock() to items
                    created.complete(items)
                }
                return items
            } catch (cancelled: CancellationException) {
                created.cancel(cancelled)
                throw cancelled
            } catch (_: Exception) {
                created.complete(emptyList())
                return emptyList()
            } finally {
                synchronized(lock) { fallbackInFlight.remove(key, created) }
            }
        }
    }

    fun clear() = synchronized(lock) {
        epoch++
        cache.clear()
        fallbackCache.clear()
        inFlight.values.forEach { it.cancel(SuggestionsInvalidated()) }
        fallbackInFlight.values.forEach { it.cancel(SuggestionsInvalidated()) }
        inFlight.clear()
        fallbackInFlight.clear()
    }

    private class SuggestionsInvalidated : CancellationException("Search suggestions invalidated")

    private fun keyOf(query: String, region: String, language: String): CacheKey? {
        val norm = CatalogNames.normalize(query)
        if (norm.isBlank()) return null
        val gl = region.trim().uppercase(Locale.ROOT).takeIf { it.matches(Regex("[A-Z]{2}")) } ?: "US"
        val hl = language.trim().lowercase(Locale.ROOT).ifBlank { "en" }
        return CacheKey(norm, gl, hl)
    }

    companion object {
        const val MAX_TEXT_SUGGESTIONS = 8
        const val MAX_LIVE_MEDIA_SUGGESTIONS = 15
        const val MIN_MEDIA_BEFORE_FALLBACK = 3
        private const val MAX_CACHE_ENTRIES = 64
        private const val CACHE_TTL_MS = 2 * 60 * 1000L
        private const val SUGGESTION_TIMEOUT_MS = 3_000L
        private const val FALLBACK_MEDIA_TIMEOUT_MS = 4_500L

        private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
        private val suggestionHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .callTimeout(6, TimeUnit.SECONDS)
                .build()
        }

        internal fun buildLiveMediaFromUnfiltered(
            parsed: YouTubeExploreParser.UnfilteredSearchResult,
            limit: Int = MAX_LIVE_MEDIA_SUGGESTIONS
        ): List<SearchLiveMediaItem> {
            val out = linkedMapOf<String, SearchLiveMediaItem>()
            fun isVerifiedSong(track: com.example.data.model.MusicTrack): Boolean =
                track.id in parsed.catalogueSongIds &&
                    track.id !in parsed.videoIds &&
                    track.id !in parsed.ambiguousTrackIds

            // Promote top result first if present and verified
            parsed.topResultTrack?.takeIf(::isVerifiedSong)?.let { track ->
                out.putIfAbsent(
                    "song:${track.id}",
                    SearchLiveMediaItem(
                        key = "song:${track.id}",
                        kind = SearchMediaKind.TRACK,
                        title = track.title,
                        subtitle = listOfNotNull(
                            track.artist.takeIf { !YouTubeExploreParser.isUnknownArtist(it) },
                            "Song"
                        ).joinToString(" • "),
                        artworkUrl = track.coverUrl,
                        track = track
                    )
                )
            }
            when (val topDest = parsed.topResultDestination) {
                is CatalogDestination.Artist -> {
                    val canonicalArtist = com.example.data.repository.CanonicalArtistIdentity.canonicalize(topDest.artist)
                    if (com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(canonicalArtist)) {
                        out.putIfAbsent(
                            "artist:${canonicalArtist.id}",
                            SearchLiveMediaItem(
                                key = "artist:${canonicalArtist.id}",
                                kind = SearchMediaKind.ARTIST,
                                title = canonicalArtist.name,
                                subtitle = "Artist",
                                artworkUrl = canonicalArtist.image,
                                destination = CatalogDestination.Artist(canonicalArtist)
                            )
                        )
                    }
                }
                is CatalogDestination.Album -> {
                    val artistLine = topDest.album.artists.joinToString(", ") { it.name }
                    out.putIfAbsent(
                        "album:${topDest.album.id}",
                        SearchLiveMediaItem(
                            key = "album:${topDest.album.id}",
                            kind = SearchMediaKind.ALBUM,
                            title = topDest.album.title,
                            subtitle = listOfNotNull(artistLine.takeIf { it.isNotBlank() }, "Album").joinToString(" • "),
                            artworkUrl = topDest.album.image,
                            destination = topDest
                        )
                    )
                }
                else -> Unit
            }

            // Balanced mix of verified artists, albums, and verified catalogue audio tracks capped at 15 total
            com.example.data.repository.CanonicalArtistIdentity.consolidateArtists(parsed.artists)
                .take(3).forEach { artist ->
                if (out.size >= limit) return@forEach
                out.putIfAbsent(
                    "artist:${artist.id}",
                    SearchLiveMediaItem(
                        key = "artist:${artist.id}",
                        kind = SearchMediaKind.ARTIST,
                        title = artist.name,
                        subtitle = "Artist",
                        artworkUrl = artist.image,
                        destination = CatalogDestination.Artist(artist)
                    )
                )
            }
            parsed.albums.take(3).forEach { album ->
                if (out.size >= limit) return@forEach
                val artistLine = album.artists.joinToString(", ") { it.name }
                out.putIfAbsent(
                    "album:${album.id}",
                    SearchLiveMediaItem(
                        key = "album:${album.id}",
                        kind = SearchMediaKind.ALBUM,
                        title = album.title,
                        subtitle = listOfNotNull(artistLine.takeIf { it.isNotBlank() }, "Album").joinToString(" • "),
                        artworkUrl = album.image,
                        destination = CatalogDestination.Album(album)
                    )
                )
            }
            parsed.tracks.filter(::isVerifiedSong).forEach { track ->
                if (out.size >= limit) return@forEach
                out.putIfAbsent(
                    "song:${track.id}",
                    SearchLiveMediaItem(
                        key = "song:${track.id}",
                        kind = SearchMediaKind.TRACK,
                        title = track.title,
                        subtitle = listOfNotNull(
                            track.artist.takeIf { !YouTubeExploreParser.isUnknownArtist(it) },
                            "Song"
                        ).joinToString(" • "),
                        artworkUrl = track.coverUrl,
                        track = track
                    )
                )
            }
            return out.values.take(limit)
        }

        private suspend fun defaultFetchSuggestionsJson(
            query: String,
            region: String,
            language: String
        ): String {
            val profile = YouTubeClient.WEB_REMIX
            val payload = JSONObject()
                .put(
                    "context",
                    JSONObject().put(
                        "client",
                        JSONObject()
                            .put("clientName", profile.clientName)
                            .put("clientVersion", profile.clientVersion)
                            .put("hl", language)
                            .put("gl", region)
                    )
                )
                .put("input", query)

            val request = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/music/get_search_suggestions")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("User-Agent", profile.userAgent)
                .header("Referer", "https://music.youtube.com/")
                .header("Origin", "https://music.youtube.com")
                .header("X-YouTube-Client-Name", profile.clientId)
                .header("X-YouTube-Client-Version", profile.clientVersion)
                .build()

            return DiscoveryRequestCoordinator.network(essential = false, timeoutMillis = SUGGESTION_TIMEOUT_MS) {
                suggestionHttpClient.catalogRequest(request)
            }
        }

        private suspend fun defaultFetchAnonymousMediaJson(
            query: String,
            region: String,
            language: String
        ): String = DiscoveryRequestCoordinator.network(essential = false, timeoutMillis = FALLBACK_MEDIA_TIMEOUT_MS) {
            YouTubeAudioStreamService.discoveryResponse(
                operation = "searchAll",
                value = query,
                countryCode = region,
                languageCode = language,
                includeAccount = false
            )
        }
    }
}
