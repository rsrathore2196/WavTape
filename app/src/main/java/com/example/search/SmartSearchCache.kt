package com.example.search

import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogAlbum
import com.example.data.repository.CatalogArtist
import com.example.data.repository.CatalogNames
import com.example.data.repository.CatalogPage
import com.example.data.repository.CatalogPlaylist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentHashMap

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
        val complete: Boolean = true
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
    private val lru = object : LinkedHashMap<SearchContextKey, CachedEntry>(maxEntries + 16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<SearchContextKey, CachedEntry>?): Boolean =
            size > maxEntries
    }

    private val inFlight = ConcurrentHashMap<SearchContextKey, CompletableDeferred<CatalogPage>>()

    fun size(): Int = synchronized(lock) { lru.size }

    fun getFresh(key: SearchContextKey): CachedEntry? = synchronized(lock) {
        val entry = lru[key] ?: return null
        if (clock() - entry.storedAtMs > ttlMs) {
            lru.remove(key)
            return null
        }
        entry
    }

    fun put(key: SearchContextKey, page: CatalogPage, complete: Boolean = true) {
        if (key.normalizedQuery.isBlank()) return
        synchronized(lock) {
            lru[key] = CachedEntry(
                key = key,
                page = page,
                storedAtMs = clock(),
                complete = complete
            )
        }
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
                now - entry.storedAtMs <= ttlMs &&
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
                exactBonus + categoryBonus + prefixBonus + (entry.storedAtMs % 1_000L)
            }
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
                if (track.id !in tracks && matchesPrefix(query, track.title, listOf(track.artist, track.album))) {
                    tracks[track.id] = track
                }
            }
            for (artist in page.artists) {
                if (artists.size >= maxArtists) break
                if (artist.id !in artists && matchesPrefix(query, artist.name, artist.aliases)) {
                    artists[artist.id] = artist
                }
            }
            for (album in page.albums) {
                if (albums.size >= maxAlbums) break
                if (album.id !in albums && matchesPrefix(query, album.title, album.artists.map { it.name })) {
                    albums[album.id] = album
                }
            }
            for (playlist in page.playlists) {
                if (playlists.size >= maxPlaylists) break
                if (playlist.id !in playlists && matchesPrefix(query, playlist.title, emptyList())) {
                    playlists[playlist.id] = playlist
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
        if (!forceRefresh) {
            getFresh(key)?.let { return it.page }
        }
        while (true) {
            currentCoroutineContext().ensureActive()
            val existing = inFlight[key]
            if (existing != null) {
                try {
                    return existing.await()
                } catch (cancelled: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    // The leader was cancelled; retry to become the new leader.
                    continue
                }
            }
            val created = CompletableDeferred<CatalogPage>()
            if (inFlight.putIfAbsent(key, created) != null) continue
            try {
                val loaded = loader()
                put(key, loaded, complete = true)
                created.complete(loaded)
                return loaded
            } catch (cancelled: CancellationException) {
                created.cancel(cancelled)
                throw cancelled
            } catch (error: Throwable) {
                created.completeExceptionally(error)
                throw error
            } finally {
                inFlight.remove(key, created)
            }
        }
    }

    fun invalidateAccount(accountIdentity: String) {
        synchronized(lock) {
            val iterator = lru.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().key.accountIdentity == accountIdentity) iterator.remove()
            }
        }
        inFlight.keys.filter { it.accountIdentity == accountIdentity }.forEach { inFlight.remove(it) }
    }

    fun invalidateAuthenticated() {
        synchronized(lock) {
            val iterator = lru.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().key.accountIdentity != "anonymous") iterator.remove()
            }
        }
        inFlight.keys.filter { it.accountIdentity != "anonymous" }.forEach { inFlight.remove(it) }
    }

    fun invalidateConfig(configKey: String) {
        synchronized(lock) {
            val iterator = lru.entries.iterator()
            while (iterator.hasNext()) {
                if (iterator.next().key.configKey == configKey) iterator.remove()
            }
        }
        inFlight.keys.filter { it.configKey == configKey }.forEach { inFlight.remove(it) }
    }

    fun invalidateWhere(predicate: (SearchContextKey) -> Boolean) {
        synchronized(lock) {
            val iterator = lru.entries.iterator()
            while (iterator.hasNext()) {
                if (predicate(iterator.next().key)) iterator.remove()
            }
        }
        inFlight.keys.filter(predicate).forEach { inFlight.remove(it) }
    }

    fun clear() {
        synchronized(lock) { lru.clear() }
        inFlight.clear()
    }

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
        const val DEFAULT_MAX_ENTRIES = 100
        const val DEFAULT_TTL_MS = 5 * 60 * 1000L
    }
}
