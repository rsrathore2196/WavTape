package com.example.search

import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogAlbum
import com.example.data.repository.CatalogDestination
import com.example.data.repository.CatalogArtist
import com.example.data.repository.CatalogNames
import com.example.data.repository.CatalogPage
import com.example.data.repository.CatalogPlaylist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Bounded 100-entry in-memory LRU search cache with 5-minute freshness,
 * safe prefix-cache previews, concurrent request coalescing, and selective invalidation.
 * Never caches audio streams or media bytes.
 */
class SmartSearchCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    data class CachedEntry(
        val key: SearchContextKey,
        val page: CatalogPage,
        val storedAtMs: Long,
        val complete: Boolean = true,
        internal val estimatedBytes: Int = 0
    )

    data class PrefixPreview(
        val sourceQuery: String,
        val tracks: List<MusicTrack>,
        val artists: List<CatalogArtist>,
        val albums: List<CatalogAlbum>,
        val playlists: List<CatalogPlaylist>
    ) {
        val isEmpty: Boolean
            get() = tracks.isEmpty() && artists.isEmpty() && albums.isEmpty() && playlists.isEmpty()
    }

    private val lock = Any()
    private val lru = LinkedHashMap<SearchContextKey, CachedEntry>(maxEntries + 16, 0.75f, true)
    private val inFlight = mutableMapOf<SearchContextKey, CompletableDeferred<CatalogPage>>()

    fun size(): Int = synchronized(lock) { lru.size }

    private fun isVerifiedCatalogueTrack(track: MusicTrack, page: CatalogPage): Boolean {
        if (!track.id.startsWith("yt_")) return false
        if (track.source.equals("LOCAL", ignoreCase = true) ||
            track.source.equals("JioSaavn", ignoreCase = true) ||
            track.source.equals("INTERNET_ARCHIVE", ignoreCase = true)) return false
        if (track.id in page.searchVideoIds) return false
        return track.id in page.catalogueSongIds
    }

    private fun sanitizeCataloguePage(page: CatalogPage): CatalogPage {
        val cleanTracks = page.tracks.filter { isVerifiedCatalogueTrack(it, page) }
        val cleanContinuation = page.trackSearchContinuation?.let { cursor ->
            cursor.copy(
                standardPage = null,
                standardState = com.example.data.repository.SearchProviderState.EXHAUSTED,
                youtubeVideoContinuation = null,
                youtubeVideoHasMore = false,
                videoState = com.example.data.repository.SearchProviderState.EXHAUSTED,
                pendingTracks = cursor.pendingTracks.filter { isVerifiedCatalogueTrack(it, page) }
            )
        }
        val cleanNativeTopTrack = page.nativeTopTrack?.takeIf { isVerifiedCatalogueTrack(it, page) }
        val cleanNativeTopResults = page.nativeTopResults.filter { entry ->
            when {
                entry.track != null -> isVerifiedCatalogueTrack(entry.track, page)
                entry.destination is CatalogDestination.Artist ->
                    com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(entry.destination.artist)
                else -> entry.destination != null
            }
        }
        val cleanArtists = page.artists.filter {
            com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(it)
        }
        return page.copy(
            tracks = cleanTracks,
            artists = cleanArtists,
            trackSearchContinuation = cleanContinuation,
            nativeTopTrack = cleanNativeTopTrack,
            nativeTopResults = cleanNativeTopResults
        )
    }

    fun getFresh(key: SearchContextKey): CachedEntry? = synchronized(lock) {
        val entry = lru[key] ?: return null
        if (clock() - entry.storedAtMs !in 0..ttlMs) {
            lru.remove(key)
            return null
        }
        entry.copy(page = sanitizeCataloguePage(entry.page))
    }

    fun put(key: SearchContextKey, page: CatalogPage, complete: Boolean = true) = synchronized(lock) {
        if (!complete || page.warning != null || key.normalizedQuery.isBlank()) return@synchronized
        val sanitized = sanitizeCataloguePage(page)
        val count = resultCount(sanitized)
        // Large result collections remain usable by the active search. Never trim a
        // cached page while retaining a continuation that has already consumed its rows.
        if (count > MAX_RESULTS_PER_ENTRY) return@synchronized
        val bytes = estimatedBytes(sanitized)
        if (bytes > MAX_ENTRY_BYTES) return@synchronized
        lru[key] = CachedEntry(key, sanitized, clock(), estimatedBytes = bytes)
        var total = lru.values.sumOf { it.estimatedBytes }
        val iterator = lru.entries.iterator()
        while ((lru.size > maxEntries || total > MAX_CACHE_BYTES) && iterator.hasNext()) {
            total -= iterator.next().value.estimatedBytes
            iterator.remove()
        }
    }

    private fun resultCount(page: CatalogPage) = page.tracks.size + page.artists.size + page.albums.size +
        page.playlists.size + (page.trackSearchContinuation?.pendingTracks?.size ?: 0) +
        page.entitySearchContinuations.values.sumOf { it.seenTokens.size }

    private fun estimatedBytes(page: CatalogPage): Int {
        fun text(vararg fields: String) = 160 + fields.sumOf { it.length * 2 }
        fun artist(row: CatalogArtist) = text(row.id, row.name, row.musicBrainzId, row.image) + row.aliases.sumOf { text(it) }
        fun track(row: MusicTrack) = text(row.id, row.title, row.originalProviderTitle, row.artist, row.source,
            row.album, row.coverUrl, row.audioUrl, row.genre, row.singers, row.writer, row.language, row.isrc,
            row.motionArtworkUrl.orEmpty()) + row.primaryArtists.sumOf { text(it) } +
            row.artistCredits.sumOf { text(it.name, it.browseId) }
        val cursor = page.trackSearchContinuation
        return 256 + page.tracks.sumOf(::track) + cursor?.pendingTracks.orEmpty().sumOf(::track) +
            page.artists.sumOf(::artist) + page.albums.sumOf { album ->
                text(album.id, album.title, album.image, album.browseParams.orEmpty()) + album.artists.sumOf(::artist)
            } + page.playlists.sumOf { text(it.id, it.title, it.image, it.browseParams.orEmpty()) } +
            page.entitySearchContinuations.values.sumOf { it.seenTokens.sumOf { token -> text(token) } + text(it.nativeToken.orEmpty()) } +
            cursor?.seenYoutubeTokens.orEmpty().sumOf { text(it) } +
            cursor?.seenYoutubeVideoTokens.orEmpty().sumOf { text(it) } +
            text(cursor?.youtubeContinuation.orEmpty(), cursor?.youtubeVideoContinuation.orEmpty()) +
            page.catalogueSongIds.sumOf { text(it) } + page.searchVideoIds.sumOf { text(it) } +
            (page.searchCursorContext?.let {
                text(it.normalizedQuery, it.category, it.language, it.region, it.configKey, it.accountIdentity)
            } ?: 0)
    }

    /**
     * Finds relevant cached matches for the current partial query from fresh cache entries
     * belonging to the exact same language, region, account identity, and configuration.
     * Results are strictly filtered to match the typed prefix and are intended only as
     * instant previews, never presented as final authoritative results.
     */
    fun findPrefixPreview(
        key: SearchContextKey,
        maxTracks: Int = 6,
        maxArtists: Int = 3,
        maxAlbums: Int = 3,
        maxPlaylists: Int = 2
    ): PrefixPreview? {
        val query = key.normalizedQuery
        if (query.length < 2) return null
        val now = clock()
        val matchingEntries = synchronized(lock) {
            lru.values.filter { entry ->
                now - entry.storedAtMs in 0..ttlMs &&
                    entry.key.language == key.language &&
                    entry.key.region == key.region &&
                    entry.key.accountIdentity == key.accountIdentity &&
                    entry.key.configKey == key.configKey &&
                    (entry.key.category == key.category ||
                        entry.key.category == SearchCategories.ALL ||
                        key.category == SearchCategories.ALL) &&
                    (entry.key.normalizedQuery == query ||
                        entry.key.normalizedQuery.startsWith(query) ||
                        query.startsWith(entry.key.normalizedQuery) && entry.key.normalizedQuery.length >= 2)
            }.sortedByDescending { entry ->
                val exactBonus = if (entry.key.normalizedQuery == query) 10_000L else 0L
                val categoryBonus = if (entry.key.category == key.category) 5_000L else 0L
                val prefixBonus = if (entry.key.normalizedQuery.startsWith(query)) 2_000L else 0L
                exactBonus + categoryBonus + prefixBonus
            }.take(8)
        }
        if (matchingEntries.isEmpty()) return null

        val tracks = LinkedHashMap<String, MusicTrack>()
        val artists = LinkedHashMap<String, CatalogArtist>()
        val albums = LinkedHashMap<String, CatalogAlbum>()
        val playlists = LinkedHashMap<String, CatalogPlaylist>()

        for (entry in matchingEntries) {
            val page = entry.page
            for (track in page.tracks) {
                if (tracks.size >= maxTracks) break
                if (!isVerifiedCatalogueTrack(track, page)) continue
                val identity = track.searchKey()
                if (identity !in tracks && matchesPrefix(query, track.title, listOf(track.artist, track.album))) {
                    tracks[identity] = track
                }
            }
            for (artist in page.artists) {
                if (artists.size >= maxArtists) break
                if (!com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(artist)) continue
                val identity = CatalogDestination.Artist(artist).searchKey()
                if (identity !in artists && matchesPrefix(query, artist.name, artist.aliases)) {
                    artists[identity] = artist
                }
            }
            for (album in page.albums) {
                if (albums.size >= maxAlbums) break
                val identity = CatalogDestination.Album(album).searchKey()
                if (identity !in albums && matchesPrefix(query, album.title, album.artists.map { it.name })) {
                    albums[identity] = album
                }
            }
            for (playlist in page.playlists) {
                if (playlists.size >= maxPlaylists) break
                val identity = CatalogDestination.Playlist(playlist).searchKey()
                if (identity !in playlists && matchesPrefix(query, playlist.title, emptyList())) {
                    playlists[identity] = playlist
                }
            }
            if (tracks.size >= maxTracks && artists.size >= maxArtists &&
                albums.size >= maxAlbums && playlists.size >= maxPlaylists) {
                break
            }
        }

        val preview = PrefixPreview(
            sourceQuery = matchingEntries.first().key.normalizedQuery,
            tracks = tracks.values.toList(),
            artists = artists.values.toList(),
            albums = albums.values.toList(),
            playlists = playlists.values.toList()
        )
        return preview.takeUnless { it.isEmpty }
    }

    /**
     * Returns a fresh cached page if present, or coalesces identical concurrent requests so
     * only one network fetch runs for the same SearchContextKey at a time.
     */
    suspend fun getOrFetch(
        key: SearchContextKey,
        forceRefresh: Boolean = false,
        loader: suspend () -> CatalogPage
    ): CatalogPage {
        while (true) {
            currentCoroutineContext().ensureActive()
            val created = CompletableDeferred<CatalogPage>()
            val existing = synchronized(lock) {
                if (!forceRefresh) getFresh(key)?.let { return it.page }
                inFlight.putIfAbsent(key, created)
            }
            if (existing != null) {
                try {
                    return existing.await()
                } catch (cancelled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    if (cancelled is InvalidatedSearch) throw cancelled
                    // A follower can take over when only the original caller was cancelled.
                    continue
                }
            }
            try {
                val loaded = loader()
                currentCoroutineContext().ensureActive()
                synchronized(lock) {
                    if (inFlight[key] !== created) throw InvalidatedSearch()
                    put(key, loaded)
                    created.complete(loaded)
                }
                return loaded
            } catch (cancelled: CancellationException) {
                created.cancel(cancelled)
                throw cancelled
            } catch (error: Throwable) {
                created.completeExceptionally(error)
                throw error
            } finally {
                synchronized(lock) { inFlight.remove(key, created) }
            }
        }
    }

    fun invalidateAccount(accountIdentity: String) = invalidateWhere { it.accountIdentity == accountIdentity }

    fun invalidateAuthenticated() = invalidateWhere { it.accountIdentity != "anonymous" }

    fun invalidateConfig(configKey: String) = invalidateWhere { it.configKey == configKey }

    fun invalidateWhere(predicate: (SearchContextKey) -> Boolean) = synchronized(lock) {
        lru.keys.removeAll(predicate)
        val flights = inFlight.entries.iterator()
        while (flights.hasNext()) {
            val flight = flights.next()
            if (!predicate(flight.key)) continue
            flight.value.cancel(InvalidatedSearch())
            flights.remove()
        }
    }

    fun clear() = invalidateWhere { true }

    private class InvalidatedSearch : CancellationException("Search context changed")

    private fun matchesPrefix(normalizedQuery: String, title: String, credits: List<String>): Boolean {
        val normTitle = CatalogNames.normalize(title)
        if (normTitle.contains(normalizedQuery)) return true
        val tokens = normalizedQuery.split(' ').filter { it.isNotBlank() }
        if (tokens.isEmpty()) return false
        val combined = buildList {
            add(normTitle)
            credits.forEach { add(CatalogNames.normalize(it)) }
        }.joinToString(" ")
        val words = combined.split(' ').filter { it.isNotBlank() }
        return tokens.all { token ->
            words.any { word -> word.startsWith(token) || CatalogNames.spellingEquivalent(token, word) }
        }
    }

    companion object {
        private const val MAX_RESULTS_PER_ENTRY = 100
        private const val MAX_ENTRY_BYTES = 256 * 1024
        private const val MAX_CACHE_BYTES = 4 * 1024 * 1024
        const val DEFAULT_MAX_ENTRIES = 100
        const val DEFAULT_TTL_MS = 5 * 60 * 1000L
    }
}
