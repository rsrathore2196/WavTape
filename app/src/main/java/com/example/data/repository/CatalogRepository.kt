package com.example.data.repository

import com.example.performance.AppDispatchers
import android.content.Context
import com.example.data.cache.RecommendationCache
import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.remote.YouTubeExploreParser
import com.example.recommendation.DiscoveryRequestCoordinator

import com.example.data.local.LocalMusicCatalog
import com.example.data.model.MusicTrack
import com.example.data.remote.OnlineMusicApiService
import com.example.data.remote.AudioRoutingService
import com.example.data.remote.YouTubeMusicApiService
import com.example.playback.AudioQuality
import com.example.data.remote.catalogGet
import com.example.search.SearchAuthenticationExpired
import com.example.search.SearchDiscoverySession
import com.example.search.SearchCategories
import com.example.search.SearchTrackVersions
import com.example.search.isYouTubeSearchArtist
import com.example.search.searchKey
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Publish completed categories in their existing display order. The callback
 * consumes prepared data; one slow/failing category cannot withhold the others. */
internal suspend fun loadSearchCategories(load: suspend (String) -> CatalogPage,
    onPartial: (suspend (CatalogPage) -> Unit)?,
    related: (suspend () -> CatalogPage)? = null): CatalogPage = supervisorScope {
    val kinds = listOf("Tracks", "Albums", "Artists") + if (related != null) listOf("Related") else emptyList()
    val updates = Channel<Pair<Int, CatalogPage?>>(kinds.size)
    val rows = arrayOfNulls<CatalogPage>(kinds.size)
    var failed = false
    fun snapshot(): CatalogPage {
        val tracks = rows[0] ?: CatalogPage()
        val entities = rows.getOrNull(3)
        return tracks.copy(
            albums = (entities?.albums.orEmpty() + rows[1]?.albums.orEmpty()).distinctBy { it.id },
            artists = (entities?.artists.orEmpty() + rows[2]?.artists.orEmpty()).distinctBy { it.id },
            warning = rows.mapNotNull { it?.warning }.firstOrNull()
            ?: "Some results couldn't load. Tap to retry.".takeIf { failed })
    }
    val workers = kinds.mapIndexed { index, kind -> launch {
        val result = try { if (index == 3 && related != null) related() else load(kind) } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            null // A category's own timeout must settle, not strand its siblings.
        }
            catch (_: Exception) { null }
        updates.send(index to result)
    } }
    try {
        repeat(kinds.size) {
            val (index, page) = updates.receive()
            rows[index] = page
            if (page != null) onPartial?.invoke(snapshot())
            else if (index != 3) failed = true
        }
        if (rows.all { it == null }) throw IOException("Search unavailable")
        snapshot()
    } finally { workers.forEach { it.cancel() }; updates.cancel() }
}

/** Typed browsing through the app's existing catalog provider and stream URL decoder. */
class CatalogRepository(context: Context? = null,
    private val trackSearchLoader: (suspend (String, TrackSearchContinuation) -> AudioRoutingService.SearchPage)? = null,
    private val likedTracksSource: (() -> Flow<List<MusicTrack>>)? = null,
    private val browseLoader: suspend (String, String?, String?, String, String) -> String =
        { id, params, continuation, country, language ->
            YouTubeAudioStreamService.discoveryResponse("browse", id, country, params, continuation, language)
        },
    private val unfilteredSearchLoader: (suspend (String, String, String, Boolean) -> String)? = null,
    private val nativeEntitySearchLoader: (suspend (String, String?, String?) -> String)? = null
) {
    private val application = context?.applicationContext
    internal fun likedSongs(): Flow<List<MusicTrack>> = likedTracksSource?.invoke() ?: application?.let { app ->
        com.example.data.local.MusicDatabase.getDatabase(app).musicDao().getFavoriteTracks()
            .map { rows -> rows.map { it.toMusicTrack() } }
    } ?: flowOf(emptyList())
    private val metadataCache by lazy { application?.let(RecommendationCache::get) }
    // Construct TLS/network resources on the first IO request, not a UI-owned browser constructor.
    private val client by lazy { OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build() }
    private val cache = object : android.util.LruCache<String, Pair<Long, String>>(80) {}
    private val locks = Array(8) { Mutex() }
    companion object { private val browseLocks = Array(8) { Mutex() } }
    private fun locale(country: String, language: String): Pair<String, String> =
        (country.uppercase(java.util.Locale.ROOT).takeIf { it.matches(Regex("[A-Z]{2}")) } ?: "US") to
            (language.replace('_', '-').takeIf { it.matches(Regex("[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8})*")) } ?: "en")
    private fun browseCacheKey(kind: String, country: String, language: String, id: String,
        params: String?, continuation: String?): String {
        val descriptor = JSONArray(listOf(kind, country, language, id, params.orEmpty(), continuation.orEmpty())).toString()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(descriptor.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(java.util.Locale.ROOT, it.toInt() and 255) }
        return "explore-catalog-v2:$digest"
    }
    private suspend fun <T> cachedBrowse(key: String, ttl: Long, forceRefresh: Boolean,
        decode: (String) -> T, encode: (T) -> String, checkpoint: Boolean = false,
        cacheable: (T) -> Boolean = { true }, load: suspend () -> T): T = withContext(AppDispatchers.Io) {
        browseLocks[(key.hashCode() and Int.MAX_VALUE) % browseLocks.size].withLock {
            var cached = synchronized(cache) { cache.get(key) }
            if (cached == null) metadataCache?.get(key)?.let { entry ->
                cached = entry.fetchedAt to entry.body
                synchronized(cache) { cache.put(key, cached!!) }
            }
            val now = System.currentTimeMillis()
            suspend fun decoded(): T? = cached?.takeIf { now >= it.first && now - it.first < TimeUnit.DAYS.toMillis(7) }?.let {
                try { withContext(AppDispatchers.CpuBounded) { decode(it.second) } }
                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            }
            if (!forceRefresh && cached?.let { now >= it.first && now - it.first < ttl } == true)
                decoded()?.let { return@withLock it }
            try {
                val result = load()
                currentCoroutineContext().ensureActive()
                val body = withContext(AppDispatchers.CpuBounded) { encode(result) }
                // Public catalogue metadata only, bounded independently of audio buffers.
                if (body.length <= 512 * 1024 && cacheable(result)) {
                    synchronized(cache) { cache.put(key, System.currentTimeMillis() to body) }
                    metadataCache?.putBody(key, body, ttl, checkpoint)
                }
                result
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { decoded() ?: throw failure }
        }
    }
    /** Startup cache restoration must never invoke the browse transport. */
    suspend fun cachedExploreCategories(countryCode: String = "US", languageCode: String = "en"): List<ExploreCategory> = withContext(AppDispatchers.Io) {
        val (country, language) = locale(countryCode, languageCode)
        val key = browseCacheKey("categories", country, language, "FEmusic_moods_and_genres", null, null)
        val saved = synchronized(cache) { cache.get(key) } ?: metadataCache?.get(key)?.let { it.fetchedAt to it.body }
            ?: return@withContext emptyList()
        if (System.currentTimeMillis() - saved.first !in 0 until TimeUnit.DAYS.toMillis(7)) return@withContext emptyList()
        try { withContext(AppDispatchers.CpuBounded) { YouTubeExploreParser.decodeCategories(saved.second) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { emptyList() }
    }

    suspend fun exploreCategories(countryCode: String = "US", languageCode: String = "en",
        forceRefresh: Boolean = false): List<ExploreCategory> {
        val (country, language) = locale(countryCode, languageCode)
        val key = browseCacheKey("categories", country, language, "FEmusic_moods_and_genres", null, null)
        return cachedBrowse(key, TimeUnit.DAYS.toMillis(1), forceRefresh, YouTubeExploreParser::decodeCategories,
            YouTubeExploreParser::encodeCategories, checkpoint = true) {
            val body = DiscoveryRequestCoordinator.network(essential = true) {
                browseLoader("FEmusic_moods_and_genres", null, null, country, language)
            }
            withContext(AppDispatchers.CpuBounded) {
                val job = currentCoroutineContext()
                YouTubeExploreParser.categories(JSONObject(body)) { job.ensureActive() }
            }
        }
    }
    suspend fun exploreCategory(category: ExploreCategory, countryCode: String = "US", languageCode: String = "en",
        forceRefresh: Boolean = false, fillMissingShelves: Boolean = false): CatalogPage {
        if (category.provider != CatalogProvider.YOUTUBE_MUSIC || category.browseId.isBlank())
            throw IOException("Music category is unavailable")
        val first = youtubeBrowse(category.browseId, category.params, countryCode, languageCode, null,
            collectionOnly = false, forceRefresh = forceRefresh, exploreShelves = fillMissingShelves)
        if (!fillMissingShelves || first.tracks.isNotEmpty() && first.albums.isNotEmpty()) return first

        var result = first
        var continuation = first.browseContinuation
        fun needsMedia() = result.tracks.isEmpty() || result.albums.isEmpty()
        fun merge(page: CatalogPage) {
            result = result.copy(
                tracks = (result.tracks + page.tracks).distinctBy { it.id },
                albums = (result.albums + page.albums).distinctBy { CatalogDestination.Album(it).key },
                playlists = (result.playlists + page.playlists).distinctBy { CatalogDestination.Playlist(it).key },
                exploreShelfLinks = (result.exploreShelfLinks + page.exploreShelfLinks).distinct())
        }
        suspend fun supplemental(load: suspend () -> CatalogPage): CatalogPage? = try { load() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }

        // Follow the provider's own recommendations for this genre, with a bound on
        // both the number of requests and the time spent filling missing shelves.
        withTimeoutOrNull(7_000L) {
            for (attempt in 0 until 2) {
                val cursor = continuation ?: break
                if (!needsMedia()) break
                val page = supplemental {
                    youtubeBrowse(category.browseId, category.params, countryCode, languageCode, cursor,
                        collectionOnly = false, forceRefresh = forceRefresh, exploreShelves = true)
                } ?: break
                continuation = page.browseContinuation
                merge(page)
            }
            for (link in result.exploreShelfLinks.filterNot {
                it.browseId == category.browseId && it.params.orEmpty() == category.params.orEmpty()
            }.take(2)) {
                if (!needsMedia()) break
                supplemental {
                    youtubeBrowse(link.browseId, link.params, countryCode, languageCode, null,
                        collectionOnly = false, forceRefresh = forceRefresh, exploreShelves = true)
                }?.let(::merge)
            }
            val playlistLinks = result.playlists.asSequence().filterNot { it.isAppLikedSongs() }.map { playlist ->
                val id = playlist.id.let { if (it.startsWith("VL")) it else "VL$it" }
                ExploreShelfLink(id, playlist.browseParams)
            }
            for (link in playlistLinks.distinctBy { it.browseId to it.params.orEmpty() }.take(2)) {
                if (!needsMedia()) break
                supplemental {
                    youtubeBrowse(link.browseId, link.params, countryCode, languageCode, null,
                        collectionOnly = true, forceRefresh = forceRefresh, exploreShelves = true)
                }?.let(::merge)
            }
        }
        return result.copy(browseContinuation = continuation, nextPage = continuation?.page)
    }
    private suspend fun youtubeBrowse(id: String, params: String?, countryCode: String, languageCode: String,
        continuation: CatalogBrowseContinuation?, collectionOnly: Boolean, forceRefresh: Boolean = false,
        isAlbumCollection: Boolean = false, exploreShelves: Boolean = false): CatalogPage {
        val (country, language) = locale(countryCode, languageCode)
        if (continuation != null && (continuation.browseId != id || continuation.params != params ||
                continuation.countryCode != country || continuation.languageCode != language))
            throw IOException("Music continuation does not belong to this collection")
        val kind = when {
            exploreShelves && collectionOnly -> "explore-playlist"
            exploreShelves -> "explore-shelves"
            collectionOnly -> "collection"
            else -> "category"
        }
        val key = browseCacheKey(kind, country, language, id, params, continuation?.token)
        val page = cachedBrowse(key, TimeUnit.MINUTES.toMillis(30), forceRefresh,
            { YouTubeExploreParser.decodePage(it, country, language) }, YouTubeExploreParser::encodePage,
            cacheable = { it.tracks.isNotEmpty() || it.albums.isNotEmpty() || it.playlists.isNotEmpty() ||
                it.browseContinuation != null || it.exploreShelfLinks.isNotEmpty() }) {
            val body = DiscoveryRequestCoordinator.network(essential = true) {
                browseLoader(id, params, continuation?.token, country, language)
            }
            withContext(AppDispatchers.CpuBounded) {
                val job = currentCoroutineContext()
                YouTubeExploreParser.page(JSONObject(body), country, language, collectionOnly, isAlbumCollection,
                    exploreShelves) { job.ensureActive() }
            }
        }
        val seen = continuation?.seenTokens.orEmpty() + listOfNotNull(continuation?.token)
        val next = page.browseContinuation?.token?.takeUnless { it in seen }
        val marker = (continuation?.page ?: 1) + 1
        return page.copy(nextPage = marker.takeIf { next != null }, browseContinuation = next?.let {
            CatalogBrowseContinuation(id, params, it, country, language, seen, marker)
        })
    }
    private suspend fun request(call: String, vararg params: Pair<String, String>): JSONObject = withContext(Dispatchers.IO) {
        val url = "https://www.jiosaavn.com/api.php".toHttpUrl().newBuilder()
            .addQueryParameter("__call", call).addQueryParameter("_format", "json").addQueryParameter("_marker", "0")
            .addQueryParameter("api_version", "4").addQueryParameter("ctx", "web6dot0")
            .apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }.build().toString()
        locks[(url.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
            val cached = synchronized(cache) { cache.get(url) }
            if (cached != null && System.currentTimeMillis() - cached.first < 300_000)
                return@withLock withContext(AppDispatchers.CpuBounded) { JSONObject(cached.second) }
            try {
                val body = client.catalogGet(url)
                val json = withContext(AppDispatchers.CpuBounded) { JSONObject(body) }
                if (json.opt("error")?.let { it != JSONObject.NULL && it != false && it != "" && it != 0 } == true) throw IOException("Catalog unavailable")
                synchronized(cache) { cache.put(url, System.currentTimeMillis() to body) }
                json
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { cached?.let { withContext(AppDispatchers.CpuBounded) { JSONObject(it.second) } } ?: throw e }
        }
    }
    private fun JSONArray?.objects(): List<JSONObject> = (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }
    private fun text(o: JSONObject, key: String) = o.optString(key).takeUnless { it == "null" }.orEmpty().let(CatalogNames::clean)
    private fun image(o: JSONObject) = text(o, "image").replace("150x150", "500x500").replace("50x50", "500x500").replaceFirst("http://", "https://")
    private fun artist(o: JSONObject): CatalogArtist? {
        val id = text(o, "id"); val name = text(o, "name").ifBlank { text(o, "title") }
        if (id.isBlank() || name.isBlank() || text(o, "type").let { it.isNotBlank() && it != "artist" }) return null
        if (CatalogNames.normalize(name) in setOf("unknown", "unknown artist", "various artists")) return null
        return CatalogArtist(id, name, text(o, "musicbrainz_id"), text(o, "aka").split(';', '|').filter(String::isNotBlank), image(o))
    }
    private fun credits(o: JSONObject, album: Boolean = false): List<CatalogArtist> {
        val map = o.optJSONObject("more_info")?.optJSONObject("artistMap") ?: return emptyList()
        val direct = (map.optJSONArray("primary_artists").objects() + map.optJSONArray("featured_artists").objects())
        val performers = if (album) direct else direct + map.optJSONArray("artists").objects().filter {
            text(it, "role").lowercase() in setOf("singer", "primary_artists", "featured_artists", "vocalist")
        }
        return performers.mapNotNull(::artist).distinctBy { it.id }
    }
    private val unofficial = Regex("(?i)\\b(?:unofficial|bootleg|karaoke|tribute to|fan cover|cover version|slowed|reverb|jukebox|user playlist)\\b")
    private fun album(o: JSONObject): CatalogAlbum? {
        val id = text(o, "id"); val title = text(o, "title"); val directArtists = credits(o, album = true)
        val resolvedArtists = if (directArtists.isNotEmpty()) directArtists else {
            val fallbackName = o.optJSONObject("more_info")?.optString("primary_artists")?.takeIf { it.isNotBlank() }
                ?: o.optJSONObject("more_info")?.optString("music")?.takeIf { it.isNotBlank() }
                ?: text(o, "subtitle").takeIf { it.isNotBlank() }
                ?: "Various Artists"
            listOf(CatalogArtist(id = "", name = fallbackName))
        }
        val rawYear = text(o, "year").ifBlank { o.optJSONObject("more_info")?.let { text(it, "year") }.orEmpty() }
        val year = if (rawYear.toIntOrNull() != null) rawYear else "2024"
        val img = image(o).ifBlank { o.optJSONObject("more_info")?.optString("image")?.replace("150x150", "500x500")?.replaceFirst("http://", "https://").orEmpty() }
        val type = text(o, "type")
        if ((type.isNotBlank() && type != "album") || id.isBlank() || title.isBlank() || unofficial.containsMatchIn(title)) return null
        return CatalogAlbum(id, title, resolvedArtists, img, year)
    }
    private fun playlist(o: JSONObject): CatalogPlaylist? {
        if (text(o, "type") != "playlist" || text(o, "id").isBlank() || text(o, "title").isBlank()) return null
        return CatalogPlaylist(text(o, "id"), text(o, "title"), image(o))
    }
    private fun track(o: JSONObject): MusicTrack? {
        val parsed = OnlineMusicApiService.parseSong(o, allowMissingStream = true) ?: return null
        val artists = credits(o)
        // Some genuine search rows have primary_artists/singers without artistMap.
        // Use the shared parser's explicit performer credits instead of dropping them.
        if (artists.isEmpty()) return parsed.takeIf {
            CatalogNames.normalize(it.artist) !in setOf("", "unknown", "unknown artist", "various artists")
        }
        return parsed.copy(
            artist = artists.joinToString(", ") { it.name }, singers = artists.joinToString(", ") { it.name })
    }
    private fun recordingCode(track: MusicTrack) = RecordingIdentity.isrc(track.isrc)?.let { code ->
        code + "|" + RecordingVersions.markers(track.fullTitle).sorted().joinToString("|")
    }
    private fun recordingName(track: MusicTrack) = CatalogNames.normalize(track.fullTitle) + "|" +
        track.artist.split(',').map(CatalogNames::normalize).sorted().joinToString(",")

    fun uniqueTracks(tracks: List<MusicTrack>): List<MusicTrack> {
        val ids = mutableSetOf<String>()
        val recordings = mutableSetOf<String>()
        val metadata = mutableSetOf<String>()
        return tracks.filter { track ->
            val isrc = recordingCode(track)
            // Keep version text and non-Latin vowel marks; neither is disposable punctuation.
            val key = recordingName(track)
            val fresh = track.id !in ids && key !in metadata && (isrc == null || isrc !in recordings)
            // A rejected alias must not claim other identities and hide a later, distinct song.
            if (fresh) {
                ids.add(track.id); metadata.add(key); isrc?.let(recordings::add)
            }
            fresh
        }
    }
    suspend fun search(query: String, type: String, page: Int = 1,
        quality: AudioQuality = AudioQuality.ULTRA_HD_320, previousPage: CatalogPage? = null,
        onPartial: (suspend (CatalogPage) -> Unit)? = null
    ): CatalogPage = withContext(AppDispatchers.CpuBounded) {
        if (query.isBlank()) return@withContext CatalogPage()
        if (type == "All") return@withContext if (page != 1) trackSearch(query.trim(), page, previousPage)
        else loadSearchCategories(
            load = { kind ->
                if (kind == "Tracks") trackSearch(query.trim(), 1, null, pageSize = 13)
                else search(query, kind, 1, quality)
            }, onPartial = onPartial,
            related = { searchRelatedEntities(query.trim()) })
        if (type == "Tracks") return@withContext trackSearch(query.trim(), page, previousPage)
        if (type == "Artists") return@withContext discover(query, SearchCategories.ARTISTS, page, previousPage)
        val call = when (type) { "Albums" -> "search.getAlbumResults"; "Playlists" -> "search.getPlaylistResults"; else -> return@withContext CatalogPage() }
        val root = request(call, "q" to query, "p" to page.toString(), "n" to "10")
        val raw = root.optJSONArray("results").objects()
        if (!root.has("results")) throw IOException("Invalid catalog response")
        val next = if (raw.isNotEmpty() && (if (root.has("total")) page * 10 < root.optInt("total") else raw.size >= 10)) page + 1 else null
        when (type) {
            "Albums" -> CatalogPage(albums = raw.mapNotNull(::album).distinctBy { it.id }
                .sortedByDescending { CatalogNames.score(query, it.title, it.artists.map { a -> a.name }) }, nextPage = next)
            else -> CatalogPage(playlists = raw.mapNotNull(::playlist).distinctBy { it.id }.filter { CatalogNames.score(query, it.title) > 0 }
                .sortedByDescending { CatalogNames.score(query, it.title) }, nextPage = next)
        }
    }

    private suspend fun searchRelatedEntities(query: String): CatalogPage {
        val key = "related-search:$query"
        return withTimeout(6_000L) {
            val saved = cache.get(key)?.takeIf { System.currentTimeMillis() - it.first < 300_000L }
            val body = saved?.second ?: DiscoveryRequestCoordinator.network(essential = true) {
                YouTubeAudioStreamService.discoveryResponse("searchAll", query, "US")
            }
            val job = currentCoroutineContext()
            YouTubeExploreParser.searchEntities(JSONObject(body)) { job.ensureActive() }.also {
                if (saved == null && body.length <= 512 * 1024) cache.put(key, System.currentTimeMillis() to body)
            }
        }
    }

    private suspend fun trackSearch(query: String, page: Int, previousPage: CatalogPage?, pageSize: Int = 10): CatalogPage = coroutineScope {
        val cursor = previousPage?.trackSearchContinuation?.takeIf { it.query == query }
            ?: TrackSearchContinuation(query, standardPage = page, localOffset = 0)
        val localSearch = application?.let { app -> cursor.localOffset?.let { offset ->
            async {
                LocalMusicCatalog.get(app).tracks(query, "", "", "Title", 5, offset).map { it.track() }
            }
        } }
        val fetch = cursor.pendingTracks.size < pageSize
        val result = if (fetch) trackSearchLoader?.invoke(query, cursor) ?: AudioRoutingService.searchPage(query, cursor.standardPage,
            cursor.youtubeContinuation, cursor.youtubeHasMore,
            youtubeVideoContinuation = cursor.youtubeVideoContinuation, fetchYouTubeVideos = cursor.youtubeVideoHasMore) else null
        val localPage = localSearch?.await().orEmpty()
        val localResults = localPage.take(4)
        val localNext = cursor.localOffset?.let { offset -> (offset + 4).takeIf { localPage.size > 4 } }
        if (result?.standardFailed == true && result.youtubeFailed && result.youtubeVideoFailed &&
            cursor.pendingTracks.isEmpty() && localResults.isEmpty())
            throw IOException("Search unavailable")
        val ranked = AudioRoutingService.rankTracks(query, cursor.pendingTracks + result?.tracks.orEmpty())
        val previousTracks = previousPage?.tracks.orEmpty()
        val previousIds = previousTracks.mapTo(mutableSetOf()) { it.id }
        val tracks = AudioRoutingService.mergeTracks(previousTracks + localResults + ranked).filter { it.id !in previousIds }
        val pending = tracks.drop(pageSize)
        // A failed provider retains its cursor, rather than silently marking its catalog exhausted.
        val standardNext = if (!fetch || result?.standardFailed == true) cursor.standardPage else result?.standardNext
        val youtubeNext = if (!fetch || result?.youtubeFailed == true) cursor.youtubeContinuation else result?.youtubeNext
        val youtubeHasMore = if (!fetch || result?.youtubeFailed == true) cursor.youtubeHasMore else youtubeNext != null
        val videoNext = if (!fetch || result?.youtubeVideoFailed == true) cursor.youtubeVideoContinuation else result?.youtubeVideoNext
        val videoHasMore = if (!fetch || result?.youtubeVideoFailed == true) cursor.youtubeVideoHasMore else videoNext != null
        val hasMore = pending.isNotEmpty() || standardNext != null || youtubeHasMore || videoHasMore || localNext != null
        CatalogPage(tracks = tracks.take(pageSize), nextPage = if (hasMore) page + 1 else null,
            warning = if (result?.standardFailed == true || result?.youtubeFailed == true || result?.youtubeVideoFailed == true)
                "Some catalog results couldn't load. Tap to retry." else previousPage?.warning?.takeIf { !fetch },
            trackSearchContinuation = TrackSearchContinuation(query, standardNext, pending, youtubeNext, youtubeHasMore,
                videoNext, videoHasMore, localNext))
    }

    internal suspend fun discover(
        query: String,
        type: String,
        page: Int = 1,
        previousPage: CatalogPage? = null,
        onPartial: (suspend (CatalogPage) -> Unit)? = null,
        countryCode: String = "US",
        languageCode: String = "en",
        session: SearchDiscoverySession = SearchDiscoverySession.Anonymous,
        retryFailed: Boolean = false
    ): CatalogPage {
        val text = query.trim()
        if (text.isBlank()) return CatalogPage()
        val (region, language) = locale(countryCode, languageCode)
        val native = SearchDiscoveryRequest(text, region, language, session)
        val cursorContext = com.example.search.SearchContextKey.of(text, type, language, region,
            session.cursorIdentity.toString(), "youtube-music")
        val previous = previousPage?.takeIf { it.searchCursorContext == cursorContext }
        val requestedPage = if (previous != null) page else 1
        if (requestedPage > SearchCategories.MAX_RESULT_PAGES) return CatalogPage()
        val partial: (suspend (CatalogPage) -> Unit)? = onPartial?.let { publish ->
            { result -> publish(result.withSearchLimits(type, requestedPage, previous)) }
        }
        val result = when {
            type == SearchCategories.ALL && requestedPage == 1 -> discoverAll(native, partial)
            SearchCategories.isTrackBearing(type) -> discoverTracks(
                native, requestedPage, previous, versionsOnly = type == SearchCategories.VERSIONS,
                onPartial = partial.takeIf { page == 1 }, retryFailed = retryFailed
            )
            else -> discoverEntities(native, type, requestedPage, previous?.entitySearchContinuations?.get(type))
        }
        return result.withSearchLimits(type, requestedPage, previous).copy(searchCursorContext = cursorContext)
    }

    private fun CatalogPage.withSearchLimits(type: String, page: Int, previous: CatalogPage?): CatalogPage {
        val limit = SearchCategories.MAX_RESULTS_PER_CATEGORY
        fun <T> newRows(rows: List<T>, existing: List<T>, key: (T) -> String): List<T> {
            val seen = existing.mapTo(HashSet(), key)
            return rows.filter { seen.add(key(it)) }.take((limit - existing.size).coerceAtLeast(0))
        }
        val tracks = tracks.take((limit - previous?.tracks.orEmpty().size).coerceAtLeast(0))
        val albums = newRows(albums, previous?.albums.orEmpty()) { CatalogDestination.Album(it).searchKey() }
        val artists = newRows(artists, previous?.artists.orEmpty()) { CatalogDestination.Artist(it).searchKey() }
        val playlists = newRows(playlists, previous?.playlists.orEmpty()) { CatalogDestination.Playlist(it).searchKey() }
        val count = tracks.size + albums.size + artists.size + playlists.size
        val hasRoom = page < SearchCategories.MAX_RESULT_PAGES && count + (previous?.let {
            it.tracks.size + entityCount(it)
        } ?: 0) < limit
        return copy(tracks = tracks, albums = albums, artists = artists, playlists = playlists,
            nextPage = nextPage.takeIf { type != SearchCategories.ALL && hasRoom })
    }

    private class SearchDiscoveryRequest(
        val query: String,
        val region: String,
        val language: String,
        val session: SearchDiscoverySession
    )

    private val discoveryCategorySlots = kotlinx.coroutines.sync.Semaphore(3)

    private suspend fun <T : Any> discoveryAttempt(timeout: Long, load: suspend () -> T): T? =
        try {
            withTimeoutOrNull(timeout) { load() }
        } catch (expired: SearchAuthenticationExpired) {
            throw expired
        } catch (timeout: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    private suspend fun nativeSearch(request: SearchDiscoveryRequest, params: String? = null,
        cursor: String? = null, category: String? = null): YouTubeExploreParser.UnfilteredSearchResult? = discoveryAttempt(6_000L) {
        val body = if (params == null && cursor == null && unfilteredSearchLoader != null) {
            unfilteredSearchLoader.invoke(request.query, request.region, request.language, request.session.authenticated)
        } else if (nativeEntitySearchLoader != null && (params != null || cursor != null)) {
            nativeEntitySearchLoader.invoke(request.query, params, cursor)
        } else {
            DiscoveryRequestCoordinator.network(essential = true) {
                request.session.request(request.query, request.region, request.language, params, cursor)
            }
        }
        val job = currentCoroutineContext()
        YouTubeExploreParser.parseUnfilteredSearch(JSONObject(body), request.region, request.language, requestedCategory = category) { job.ensureActive() }
    }

    private val entityCategories = listOf(SearchCategories.ALBUMS, SearchCategories.ARTISTS, SearchCategories.PLAYLISTS)

    private fun searchableEntities(type: String, page: CatalogPage): CatalogPage = page.copy(
        tracks = emptyList(),
        albums = page.albums.filter { it.provider == CatalogProvider.YOUTUBE_MUSIC }.takeIf { type == SearchCategories.ALBUMS }.orEmpty(),
        artists = page.artists.filter(CatalogArtist::isYouTubeSearchArtist).takeIf { type == SearchCategories.ARTISTS }.orEmpty(),
        playlists = page.playlists.filter { it.provider == CatalogProvider.YOUTUBE_MUSIC }.takeIf { type == SearchCategories.PLAYLISTS }.orEmpty()
    )

    private fun entityCount(page: CatalogPage) = page.albums.size + page.artists.size + page.playlists.size

    private suspend fun discoverEntities(request: SearchDiscoveryRequest, type: String, page: Int,
        previous: EntitySearchContinuation? = null): CatalogPage {
        val params = when (type) {
            SearchCategories.ALBUMS -> "EgWKAQIYAWoKEAkQChAFEAMQBA=="
            SearchCategories.ARTISTS -> "EgWKAQIgAWoKEAkQChAFEAMQBA=="
            SearchCategories.PLAYLISTS -> "EgWKAQIoAWoKEAkQChAFEAMQBA=="
            else -> return CatalogPage()
        }
        val cursor = previous ?: EntitySearchContinuation()
        if (!cursor.nativeHasMore) return CatalogPage()
        val native = nativeSearch(request, params, cursor.nativeToken, type)
        val nativePage = searchableEntities(type, native?.toCatalogPage() ?: CatalogPage())
        val seen = cursor.seenTokens + setOfNotNull(cursor.nativeToken)
        val token = if (native == null) cursor.nativeToken else native.continuationFor(type)?.takeUnless(seen::contains)
        val next = cursor.copy(nativeToken = token, nativeHasMore = native == null || token != null, seenTokens = seen,
            nativeState = nativeState(cursor.nativeState, requested = true, failed = native == null, token = token))
        return nativePage.copy(
            nextPage = (page + 1).takeIf { next.nativeHasMore },
            warning = incompleteSearch.takeIf { native == null },
            entitySearchContinuations = mapOf(type to next)
        )
    }

    private fun nativeState(previous: SearchProviderState, requested: Boolean, failed: Boolean, token: String?) =
        when {
            !requested -> previous
            failed -> SearchProviderState.TEMPORARILY_FAILED
            token != null -> SearchProviderState.ACTIVE
            else -> SearchProviderState.EXHAUSTED
        }

    private suspend fun discoverAll(request: SearchDiscoveryRequest,
        onPartial: (suspend (CatalogPage) -> Unit)?): CatalogPage = supervisorScope {
        val native = nativeSearch(request)
        val tracks = native?.tracks.orEmpty()
        val catalogueIds = native?.catalogueSongIds.orEmpty()
        val videos = native?.videoIds.orEmpty()
        val base = native?.toCatalogPage() ?: CatalogPage()
        val entities = entityCategories.associateWith {
            EntitySearchContinuation(nativeToken = native?.continuations?.get(it),
                nativeState = if (native?.continuations?.get(it) == null) SearchProviderState.NOT_STARTED else SearchProviderState.ACTIVE)
        }
        val cursor = TrackSearchContinuation(
            request.query,
            youtubeContinuation = native?.continuations?.get(SearchCategories.TRACKS),
            youtubeVideoContinuation = native?.continuations?.get("Videos"),
            videoIds = videos,
            songState = if (native?.continuations?.get(SearchCategories.TRACKS) == null) SearchProviderState.NOT_STARTED else SearchProviderState.ACTIVE,
            videoState = if (native?.continuations?.get("Videos") == null) SearchProviderState.NOT_STARTED else SearchProviderState.ACTIVE
        )
        var current = base.copy(
            tracks = tracks,
            albums = searchableEntities(SearchCategories.ALBUMS, base).albums,
            artists = searchableEntities(SearchCategories.ARTISTS, base).artists,
            playlists = searchableEntities(SearchCategories.PLAYLISTS, base).playlists,
            nextPage = 2,
            trackSearchContinuation = cursor,
            entitySearchContinuations = entities,
            nativeTopTrack = native?.topResultTrack,
            nativeTopDestination = native?.topResultDestination,
            catalogueSongIds = catalogueIds,
            searchVideoIds = videos
        )
        if (tracks.isNotEmpty() || entityCount(current) > 0) onPartial?.invoke(current)

        val kinds = buildList {
            if (tracks.size < 10) add(SearchCategories.TRACKS)
            if (current.albums.size < 2) add(SearchCategories.ALBUMS)
            if (current.artists.size < 2) add(SearchCategories.ARTISTS)
            if (current.playlists.isEmpty()) add(SearchCategories.PLAYLISTS)
        }
        val initialPage = current
        val updates = Channel<Triple<String, Result<CatalogPage>, Boolean>>(kinds.size * 2)
        kinds.forEach { kind ->
            launch {
                val publish: (suspend (CatalogPage) -> Unit)? = if (onPartial == null) null else
                    { partial -> updates.send(Triple(kind, Result.success(partial), false)) }
                val result = try {
                    discoveryCategorySlots.acquire()
                    try {
                        Result.success(if (kind == SearchCategories.TRACKS) {
                            discoverTracks(request, 1, initialPage, pageSize = 13, onPartial = publish)
                        } else {
                            discoverEntities(request, kind, 1, entities.getValue(kind))
                        })
                    } finally { discoveryCategorySlots.release() }
                } catch (cancelled: CancellationException) {
                    ensureActive()
                    Result.failure(cancelled)
                } catch (failure: Exception) {
                    Result.failure(failure)
                }
                updates.send(Triple(kind, result, true))
            }
        }
        try {
            var remaining = kinds.size
            while (remaining > 0) {
                val (kind, outcome, complete) = updates.receive()
                if (complete) remaining--
                val result = outcome.getOrElse {
                    if (it is SearchAuthenticationExpired) throw it
                    CatalogPage(warning = incompleteSearch)
                }
                current = if (kind == SearchCategories.TRACKS) {
                    val mergedTracks = if (complete && outcome.isSuccess) tracks + result.tracks
                        else current.tracks + result.tracks
                    current.copy(
                        tracks = mergedTracks.distinctBy(MusicTrack::searchKey),
                        nextPage = if (complete && outcome.isSuccess) result.nextPage else current.nextPage,
                        trackSearchContinuation = result.trackSearchContinuation ?: current.trackSearchContinuation,
                        catalogueSongIds = catalogueIds + result.catalogueSongIds,
                        searchVideoIds = videos + result.searchVideoIds,
                        warning = current.warning ?: result.warning
                    )
                } else {
                    current.copy(
                        albums = (current.albums + result.albums).distinctBy { CatalogDestination.Album(it).searchKey() },
                        artists = (current.artists + result.artists).distinctBy { CatalogDestination.Artist(it).searchKey() },
                        playlists = (current.playlists + result.playlists).distinctBy { CatalogDestination.Playlist(it).searchKey() },
                        entitySearchContinuations = current.entitySearchContinuations + result.entitySearchContinuations,
                        warning = current.warning ?: result.warning
                    )
                }
                onPartial?.invoke(current)
            }
            current
        } finally { updates.cancel() }
    }

    /** Search-tab track pages never query local audio or change playback provider eligibility. */
    private suspend fun discoverTracks(
        request: SearchDiscoveryRequest, page: Int, previousPage: CatalogPage?,
        pageSize: Int = 10, versionsOnly: Boolean = false,
        onPartial: (suspend (CatalogPage) -> Unit)? = null,
        retryFailed: Boolean = false
    ): CatalogPage {
        val query = request.query
        val normalizedQuery = CatalogNames.normalize(query)
        val cursor = previousPage?.trackSearchContinuation?.takeIf { CatalogNames.normalize(it.query) == normalizedQuery }
            ?: TrackSearchContinuation(query)
        val songPending = cursor.songState == SearchProviderState.TEMPORARILY_FAILED
        val videoPending = cursor.videoState == SearchProviderState.TEMPORARILY_FAILED
        val recovering = retryFailed && (songPending || videoPending)
        val fetchSongs = cursor.youtubeHasMore && (!recovering || songPending)
        val fetchVideos = cursor.youtubeVideoHasMore && (!recovering || videoPending)
        val fetch = (recovering || cursor.pendingTracks.size < pageSize) && (fetchSongs || fetchVideos)
        val previousIds = previousPage?.tracks.orEmpty().mapTo(HashSet(), MusicTrack::searchKey)
        fun newTracks(rows: List<MusicTrack>, songs: Set<String>, videos: Set<String>) =
            rows.filter { it.id.startsWith("yt_") && it.searchKey() !in previousIds &&
                !com.example.data.model.isLocalTrackIdOrSource(it.id, it.source) &&
                (!versionsOnly || SearchTrackVersions.isAlternativeVersion(it, songs, videos)) }.distinctBy(MusicTrack::searchKey)
        val nativePartial: (suspend (AudioRoutingService.SearchPage) -> Unit)? = onPartial?.let { publish ->
            { partial ->
                publish(CatalogPage(
                    tracks = newTracks(partial.tracks, partial.catalogueSongIds, partial.videoIds).take(pageSize),
                    catalogueSongIds = partial.catalogueSongIds,
                    searchVideoIds = partial.videoIds
                ))
            }
        }
        val result = if (fetch) {
            trackSearchLoader?.invoke(query, cursor) ?: AudioRoutingService.discoveryPage(
                query = query,
                youtubeContinuation = cursor.youtubeContinuation, fetchYouTube = fetchSongs,
                youtubeVideoContinuation = cursor.youtubeVideoContinuation,
                fetchYouTubeVideos = fetchVideos, versionsOnly = versionsOnly,
                countryCode = request.region, languageCode = request.language,
                session = request.session,
                onNativePartial = nativePartial
            )
        } else null

        val catalogueIds = previousPage?.catalogueSongIds.orEmpty() + result?.catalogueSongIds.orEmpty()
        val videos = cursor.videoIds + result?.videoIds.orEmpty()
        val tracks = newTracks(cursor.pendingTracks + result?.tracks.orEmpty(), catalogueIds, videos)
        val pending = tracks.drop(pageSize)
        val seenYt = cursor.seenYoutubeTokens + setOfNotNull(cursor.youtubeContinuation)
        val seenVid = cursor.seenYoutubeVideoTokens + setOfNotNull(cursor.youtubeVideoContinuation)
        val youtubeNext = if (!fetch || !fetchSongs || result?.youtubeFailed == true) cursor.youtubeContinuation
            else result?.youtubeNext?.takeUnless(seenYt::contains)
        val videoNext = if (!fetch || !fetchVideos || result?.youtubeVideoFailed == true) cursor.youtubeVideoContinuation
            else result?.youtubeVideoNext?.takeUnless(seenVid::contains)
        val youtubeHasMore = if (!fetch || !fetchSongs || result?.youtubeFailed == true) cursor.youtubeHasMore else youtubeNext != null
        val videoHasMore = if (!fetch || !fetchVideos || result?.youtubeVideoFailed == true) cursor.youtubeVideoHasMore else videoNext != null
        val hasMore = pending.isNotEmpty() || youtubeHasMore || videoHasMore
        val failed = result?.youtubeFailed == true || result?.youtubeVideoFailed == true

        return CatalogPage(
            tracks = tracks.take(pageSize),
            nextPage = (page + 1).takeIf { hasMore },
            warning = incompleteSearch.takeIf { failed } ?: previousPage?.warning?.takeIf { !fetch },
            trackSearchContinuation = TrackSearchContinuation(
                query = query, pendingTracks = pending,
                youtubeContinuation = youtubeNext, youtubeHasMore = youtubeHasMore,
                youtubeVideoContinuation = videoNext, youtubeVideoHasMore = videoHasMore,
                seenYoutubeTokens = seenYt, seenYoutubeVideoTokens = seenVid,
                videoIds = videos,
                songState = nativeState(cursor.songState, result != null && fetchSongs,
                    result?.youtubeFailed == true, youtubeNext),
                videoState = nativeState(cursor.videoState, result != null && fetchVideos,
                    result?.youtubeVideoFailed == true, videoNext)
            ),
            catalogueSongIds = catalogueIds,
            searchVideoIds = videos
        )
    }

    private val incompleteSearch = "Some catalog results couldn't load. Tap to retry."

    suspend fun artistProfile(artist: CatalogArtist): CatalogArtistProfile? {
        val native = artist.copy(
            id = artist.id.takeIf { it.startsWith("UC") }.orEmpty(),
            image = artist.image.takeIf { artist.id.startsWith("UC") }.orEmpty(),
            provider = CatalogProvider.YOUTUBE_MUSIC
        )
        return YouTubeMusicApiService.artistProfile(native, application)
    }

    suspend fun artistSongs(
        profile: CatalogArtistProfile,
        continuation: CatalogBrowseContinuation? = null
    ): CatalogPage = withContext(AppDispatchers.CpuBounded) {
        check(profile.artist.isYouTubeSearchArtist())
        val browseId = profile.moreSongsBrowseId
        val top = if (browseId == null) null else try {
            youtubeBrowse(browseId, null, "US", "en", continuation, collectionOnly = true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (continuation != null || profile.songs.isEmpty()) throw error
            null
        }
        (top?.takeIf { it.tracks.isNotEmpty() || it.nextPage != null || continuation != null }
            ?: CatalogPage(tracks = profile.songs)).copy(resolvedArtist = profile.artist, artistProfile = profile)
    }

    suspend fun albumSongs(selected: CatalogAlbum, continuation: CatalogBrowseContinuation? = null): CatalogPage = withContext(AppDispatchers.CpuBounded) {
        if (selected.provider == CatalogProvider.YOUTUBE_MUSIC) {
            val page = youtubeBrowse(selected.id, selected.browseParams, selected.countryCode,
                selected.languageCode, continuation, collectionOnly = true, isAlbumCollection = true)
            val fallbackArtists = selected.artists.filter { !YouTubeExploreParser.isUnknownArtist(it.name) }
            val fallbackArtistText = fallbackArtists.joinToString(", ") { it.name }
            val fallbackPrimary = fallbackArtists.filter { it.id.startsWith("UC") }.map { it.name }
            // Album rows often omit thumbnails and album-level artist credits.
            // Keep this exact release's catalog cover and inherit missing artists from the album.
            return@withContext page.copy(tracks = page.tracks.map { track ->
                val resolvedCover = if (selected.image.isBlank()) track.coverUrl else selected.image
                if (fallbackArtistText.isNotBlank() && YouTubeExploreParser.isUnknownArtist(track.artist)) {
                    track.copy(
                        coverUrl = resolvedCover,
                        artist = fallbackArtistText,
                        primaryArtists = track.primaryArtists.ifEmpty { fallbackPrimary }
                    )
                } else if (resolvedCover != track.coverUrl) {
                    track.copy(coverUrl = resolvedCover)
                } else {
                    track
                }
            })
        }
        val root = try {
            request("content.getAlbumDetails", "albumid" to selected.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        val raw = root?.optJSONArray("list")?.objects().orEmpty()
        val members = raw.filter { item -> item.optJSONObject("more_info")?.let { text(it, "album_id") } == selected.id }.ifEmpty { raw }
        val ordered = if (members.all { (it.optJSONObject("more_info")?.optInt("track_number", 0) ?: 0) > 0 })
            members.sortedWith(compareBy<JSONObject> { it.optJSONObject("more_info")?.optInt("disc_number", 1) ?: 1 }.thenBy { it.optJSONObject("more_info")?.optInt("track_number") ?: 0 }) else members
        val parsedTracks = ordered.mapNotNull(::track).distinctBy { it.id }

        if (parsedTracks.isNotEmpty()) {
            return@withContext CatalogPage(tracks = parsedTracks, warning =
                if (root?.optJSONObject("more_info")?.optInt("song_count", raw.size)?.let { it > raw.size } == true) "The catalog returned only part of this release." else null)
        }

        // Fallback: fetch songs belonging to this album via YouTube search
        val artistName = selected.artists.firstOrNull()?.name ?: ""
        val searchQ = if (artistName.isNotBlank() && artistName != "Various Artists") {
            "${selected.title} $artistName"
        } else {
            selected.title
        }
        val fallbackTracks = try {
            YouTubeMusicApiService.searchSongs(searchQ, limit = 20)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        CatalogPage(tracks = fallbackTracks)
    }
    suspend fun playlistSongs(selected: CatalogPlaylist, page: Int, continuation: CatalogBrowseContinuation? = null): CatalogPage = withContext(AppDispatchers.CpuBounded) {
        if (selected.isAppLikedSongs()) return@withContext CatalogPage(tracks = likedSongs().first())
        if (selected.provider == CatalogProvider.YOUTUBE_MUSIC) return@withContext youtubeBrowse(selected.id,
            selected.browseParams, selected.countryCode, selected.languageCode, continuation, collectionOnly = true)
        val root = request("playlist.getDetails", "listid" to selected.id, "p" to page.toString(), "n" to "10")
        if (text(root, "id").ifBlank { text(root, "listid") } != selected.id) throw IOException("Playlist identity mismatch")
        val raw = (root.optJSONArray("list") ?: root.optJSONArray("songs")).objects()
        val count = root.optJSONObject("more_info")?.optInt("song_count", -1) ?: root.optInt("list_count", -1)
        CatalogPage(tracks = uniqueTracks(raw.mapNotNull(::track)), nextPage = if (raw.isNotEmpty() && (if (count >= 0) page * 10 < count else raw.size >= 10)) page + 1 else null)
    }
}
