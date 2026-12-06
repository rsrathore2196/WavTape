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
import com.example.data.remote.catalogRequest
import com.example.search.SearchAuthenticationExpired
import com.example.search.SearchDiscoverySession
import com.example.search.SearchCategories
import com.example.search.SearchPersonalizationProfile
import com.example.search.SearchRanking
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
import okhttp3.Request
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
    private val nativeEntitySearchLoader: (suspend (String, String?, String?) -> String)? = null,
    private val standardEntitySearchLoader: (suspend (String, String, Int) -> CatalogPage)? = null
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
    private suspend fun request(call: String, vararg params: Pair<String, String>, artistBrowse: Boolean = false): JSONObject = withContext(Dispatchers.IO) {
        val url = "https://www.jiosaavn.com/api.php".toHttpUrl().newBuilder()
            .addQueryParameter("__call", call).addQueryParameter("_format", "json").addQueryParameter("_marker", "0")
            .addQueryParameter("api_version", "4").addQueryParameter("ctx", "web6dot0")
            .apply {
                params.forEach { (k, v) -> addQueryParameter(k, v) }
                if (artistBrowse) { addQueryParameter("cc", "in"); addQueryParameter("includeMetaTags", "1") }
            }.build().toString()
        locks[(url.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
            val cached = synchronized(cache) { cache.get(url) }
            if (cached != null && System.currentTimeMillis() - cached.first < 300_000)
                return@withLock withContext(AppDispatchers.CpuBounded) { JSONObject(cached.second) }
            try {
                val body = if (artistBrowse) client.catalogRequest(Request.Builder().url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                    .header("Accept", "application/json").build()) else client.catalogGet(url)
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
        val call = when (type) { "Albums" -> "search.getAlbumResults"; "Artists" -> "search.getArtistResults"; "Playlists" -> "search.getPlaylistResults"; else -> return@withContext CatalogPage() }
        val root = request(call, "q" to query, "p" to page.toString(), "n" to "10")
        val raw = root.optJSONArray("results").objects()
        if (!root.has("results")) throw IOException("Invalid catalog response")
        val next = if (raw.isNotEmpty() && (if (root.has("total")) page * 10 < root.optInt("total") else raw.size >= 10)) page + 1 else null
        when (type) {
            "Albums" -> CatalogPage(albums = raw.mapNotNull(::album).distinctBy { it.id }
                .sortedByDescending { CatalogNames.score(query, it.title, it.artists.map { a -> a.name }) }, nextPage = next)
            "Artists" -> CatalogPage(artists = raw.mapNotNull(::artist).distinctBy { it.id }
                .sortedByDescending { CatalogNames.score(query, it.name, it.aliases) }, nextPage = next)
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
        personalization: SearchPersonalizationProfile = SearchPersonalizationProfile.EMPTY,
        countryCode: String = "US",
        languageCode: String = "en",
        session: SearchDiscoverySession = SearchDiscoverySession.Anonymous,
        standardEnabled: Boolean = true,
        retryFailed: Boolean = false
    ): CatalogPage {
        val text = query.trim()
        if (text.isBlank()) return CatalogPage()
        val (region, language) = locale(countryCode, languageCode)
        val native = SearchDiscoveryRequest(text, region, language, session, standardEnabled)
        val cursorContext = com.example.search.SearchContextKey.of(text, type, language, region,
            session.cursorIdentity.toString(), standardEnabled.toString())
        val previous = previousPage?.takeIf { it.searchCursorContext == cursorContext }
        val requestedPage = if (previous != null) page else 1
        if (requestedPage > SearchCategories.MAX_RESULT_PAGES) return CatalogPage()
        val partial: (suspend (CatalogPage) -> Unit)? = onPartial?.let { publish ->
            { result -> publish(result.withSearchLimits(type, requestedPage, previous)) }
        }
        val result = when {
            type == SearchCategories.ALL && requestedPage == 1 -> discoverAll(native, personalization, partial)
            SearchCategories.isTrackBearing(type) -> discoverTracks(
                native, requestedPage, previous, versionsOnly = type == SearchCategories.VERSIONS,
                personalization = personalization, onPartial = partial.takeIf { page == 1 }, retryFailed = retryFailed
            )
            else -> discoverEntities(native, type, requestedPage, previous?.entitySearchContinuations?.get(type),
                retryFailed)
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

    private data class SearchDiscoveryRequest(
        val query: String,
        val region: String,
        val language: String,
        val session: SearchDiscoverySession,
        val standardEnabled: Boolean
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

    private fun searchableEntities(query: String, type: String, page: CatalogPage): CatalogPage {
        fun <T> rank(rows: List<T>, label: (T) -> String, credits: (T) -> List<String>, key: (T) -> String) =
            rows.distinctBy(key).map { it to CatalogNames.score(query, label(it), credits(it)) }
                .filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
        return page.copy(
            tracks = emptyList(),
            albums = if (type == SearchCategories.ALBUMS)
                rank(page.albums, { it.title }, { it.artists.map(CatalogArtist::name) }, { CatalogDestination.Album(it).searchKey() }) else emptyList(),
            artists = if (type == SearchCategories.ARTISTS)
                rank(page.artists.filter(CatalogArtist::isYouTubeSearchArtist), { it.name }, { it.aliases },
                    { CatalogDestination.Artist(it).searchKey() }) else emptyList(),
            playlists = if (type == SearchCategories.PLAYLISTS)
                rank(page.playlists, { it.title }, { emptyList() }, { CatalogDestination.Playlist(it).searchKey() }) else emptyList()
        )
    }

    private fun entityCount(page: CatalogPage) = page.albums.size + page.artists.size + page.playlists.size

    private suspend fun discoverEntities(request: SearchDiscoveryRequest, type: String, page: Int,
        previous: EntitySearchContinuation? = null,
        retryFailed: Boolean = false): CatalogPage {
        val (params, call) = when (type) {
            SearchCategories.ALBUMS -> "EgWKAQIYAWoKEAkQChAFEAMQBA==" to "search.getAlbumResults"
            SearchCategories.ARTISTS -> "EgWKAQIgAWoKEAkQChAFEAMQBA==" to "search.getArtistResults"
            SearchCategories.PLAYLISTS -> "EgWKAQIoAWoKEAkQChAFEAMQBA==" to "search.getPlaylistResults"
            else -> return CatalogPage()
        }
        val standardEnabled = request.standardEnabled && type != SearchCategories.ARTISTS
        val cursor = previous ?: EntitySearchContinuation(standardPage = 1.takeIf { standardEnabled })
        val nativePending = cursor.nativeState == SearchProviderState.TEMPORARILY_FAILED
        val standardPending = cursor.standardState == SearchProviderState.TEMPORARILY_FAILED
        val recovering = retryFailed && (nativePending || standardPending)
        val wantsNative = cursor.nativeHasMore && (!recovering || nativePending)
        val native = if (wantsNative) nativeSearch(request, params, cursor.nativeToken, type) else null
        val nativePage = searchableEntities(request.query, type, native?.toCatalogPage() ?: CatalogPage())
        val wantsStandard = standardEnabled && cursor.standardPage != null && entityCount(nativePage) == 0 &&
            (!recovering || standardPending || nativePending)
        val standard = if (wantsStandard) discoveryAttempt(9_000L) {
            val next = requireNotNull(cursor.standardPage)
            standardEntitySearchLoader?.invoke(type, request.query, next)
                ?: requestStandardEntityPage(call, type, request.query, next)
        } else null
        val standardPage = searchableEntities(request.query, type, standard ?: CatalogPage())
        val usingFallback = entityCount(standardPage) > 0
        val nativeFailed = wantsNative && native == null && !usingFallback
        val standardFailed = wantsStandard && standard == null
        val seen = cursor.seenTokens + setOfNotNull(cursor.nativeToken)
        val token = if (usingFallback) null else if (!wantsNative || nativeFailed) cursor.nativeToken else
            native?.continuationFor(type)?.takeUnless(seen::contains)
        val standardNext = when {
            !standardEnabled || entityCount(nativePage) > 0 -> null
            !wantsStandard || standardFailed -> cursor.standardPage
            else -> standard?.nextPage?.takeIf { it > requireNotNull(cursor.standardPage) }
        }
        val next = cursor.copy(
            nativeToken = token,
            nativeHasMore = !usingFallback && (if (!wantsNative) cursor.nativeHasMore else nativeFailed || token != null),
            standardPage = standardNext,
            standardState = providerState(cursor.standardState, wantsStandard, standardFailed, standardNext),
            seenTokens = seen,
            nativeState = nativeState(cursor.nativeState, wantsNative, nativeFailed, token)
        )
        return searchableEntities(request.query, type, nativePage.copy(
            albums = nativePage.albums.ifEmpty { standardPage.albums },
            artists = nativePage.artists,
            playlists = nativePage.playlists.ifEmpty { standardPage.playlists },
            nextPage = (page + 1).takeIf { next.nativeHasMore || standardNext != null },
            warning = incompleteSearch.takeIf { nativeFailed || standardFailed },
            entitySearchContinuations = mapOf(type to next)
        ))
    }

    private fun providerState(previous: SearchProviderState, requested: Boolean, failed: Boolean, next: Int?) =
        when {
            !requested -> previous
            failed -> SearchProviderState.TEMPORARILY_FAILED
            next != null -> SearchProviderState.ACTIVE
            else -> SearchProviderState.EXHAUSTED
        }

    private fun nativeState(previous: SearchProviderState, requested: Boolean, failed: Boolean, token: String?) =
        providerState(previous, requested, failed, if (token == null) null else 1)

    private suspend fun discoverAll(request: SearchDiscoveryRequest, personalization: SearchPersonalizationProfile,
        onPartial: (suspend (CatalogPage) -> Unit)?): CatalogPage = supervisorScope {
        val nativeOnly = request.copy(standardEnabled = false)
        val native = nativeSearch(request)
        val tracks = native?.tracks.orEmpty()
        val nativePositions = tracks.withIndex().associate { it.value.id to it.index }
        val catalogueIds = native?.catalogueSongIds.orEmpty()
        val videos = native?.videoIds.orEmpty()
        val ranked = AudioRoutingService.rankDiscoveryTracks(
            request.query, tracks, personalization = personalization, catalogueSongIds = catalogueIds,
            nativePositions = nativePositions, videoIds = videos
        )
        val base = native?.toCatalogPage() ?: CatalogPage()
        val entities = entityCategories.associateWith {
            EntitySearchContinuation(nativeToken = native?.continuations?.get(it),
                standardPage = null,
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
            tracks = ranked,
            albums = searchableEntities(request.query, SearchCategories.ALBUMS, base).albums,
            artists = searchableEntities(request.query, SearchCategories.ARTISTS, base).artists,
            playlists = searchableEntities(request.query, SearchCategories.PLAYLISTS, base).playlists,
            nextPage = 2,
            trackSearchContinuation = cursor,
            entitySearchContinuations = entities,
            nativeTopTrack = native?.topResultTrack,
            nativeTopDestination = native?.topResultDestination,
            catalogueSongIds = catalogueIds,
            searchVideoIds = videos,
            searchNativePositions = nativePositions
        )
        if (ranked.isNotEmpty() || entityCount(current) > 0) onPartial?.invoke(current)

        val kinds = buildList {
            if (ranked.size < 10) add(SearchCategories.TRACKS)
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
                            discoverTracks(nativeOnly, 1, initialPage, pageSize = 13, personalization = personalization, onPartial = publish)
                        } else {
                            discoverEntities(nativeOnly, kind, 1, entities.getValue(kind))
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
                    val mergedTracks = if (complete && outcome.isSuccess) ranked + result.tracks
                        else current.tracks + result.tracks
                    current.copy(
                        tracks = AudioRoutingService.rankDiscoveryTracks(
                            request.query, mergedTracks, personalization = personalization,
                            catalogueSongIds = catalogueIds + result.catalogueSongIds,
                            nativePositions = nativePositions + result.searchNativePositions.filterKeys { it !in nativePositions },
                            videoIds = videos + result.searchVideoIds
                        ),
                        nextPage = if (complete && outcome.isSuccess) result.nextPage else current.nextPage,
                        trackSearchContinuation = result.trackSearchContinuation ?: current.trackSearchContinuation,
                        catalogueSongIds = catalogueIds + result.catalogueSongIds,
                        searchVideoIds = videos + result.searchVideoIds,
                        searchNativePositions = result.searchNativePositions + nativePositions,
                        warning = current.warning ?: result.warning
                    )
                } else {
                    current.copy(
                        albums = (result.albums + current.albums).distinctBy { CatalogDestination.Album(it).searchKey() },
                        artists = (result.artists + current.artists).distinctBy { CatalogDestination.Artist(it).searchKey() },
                        playlists = (result.playlists + current.playlists).distinctBy { CatalogDestination.Playlist(it).searchKey() },
                        entitySearchContinuations = current.entitySearchContinuations + result.entitySearchContinuations,
                        warning = current.warning ?: result.warning
                    )
                }
                onPartial?.invoke(current)
            }
            if (current.tracks.isNotEmpty() || entityCount(current) > 0 || !request.standardEnabled) {
                current
            } else {
                val tracksFallback = async {
                    val fallback = CatalogPage(trackSearchContinuation = TrackSearchContinuation(
                        request.query, standardPage = 1, youtubeHasMore = false, youtubeVideoHasMore = false
                    ))
                    discoverTracks(request, 1, fallback, pageSize = 13, personalization = personalization)
                }
                val fallbackCursor = EntitySearchContinuation(nativeHasMore = false)
                val albumsFallback = async { discoverEntities(request, SearchCategories.ALBUMS, 1, fallbackCursor) }
                val playlistsFallback = async { discoverEntities(request, SearchCategories.PLAYLISTS, 1, fallbackCursor) }
                val songPage = tracksFallback.await()
                val albumPage = albumsFallback.await()
                val playlistPage = playlistsFallback.await()
                val combined = songPage.copy(
                    albums = albumPage.albums, playlists = playlistPage.playlists,
                    entitySearchContinuations = albumPage.entitySearchContinuations + playlistPage.entitySearchContinuations,
                    warning = songPage.warning ?: albumPage.warning ?: playlistPage.warning
                )
                if (combined.tracks.isEmpty() && entityCount(combined) == 0) {
                    combined.copy(warning = combined.warning ?: current.warning)
                } else combined
            }
        } finally { updates.cancel() }
    }

    /** Search-tab track pages never query local audio or change playback provider eligibility. */
    private suspend fun discoverTracks(
        request: SearchDiscoveryRequest, page: Int, previousPage: CatalogPage?,
        pageSize: Int = 10, versionsOnly: Boolean = false,
        personalization: SearchPersonalizationProfile = SearchPersonalizationProfile.EMPTY,
        onPartial: (suspend (CatalogPage) -> Unit)? = null,
        retryFailed: Boolean = false
    ): CatalogPage {
        val query = request.query
        val normalizedQuery = CatalogNames.normalize(query)
        val cursor = previousPage?.trackSearchContinuation?.takeIf { CatalogNames.normalize(it.query) == normalizedQuery }
            ?: TrackSearchContinuation(query, standardPage = page.takeIf { request.standardEnabled })
        val songPending = cursor.songState == SearchProviderState.TEMPORARILY_FAILED
        val videoPending = cursor.videoState == SearchProviderState.TEMPORARILY_FAILED
        val standardPending = cursor.standardState == SearchProviderState.TEMPORARILY_FAILED
        val recovering = retryFailed && (songPending || videoPending || standardPending)
        val fetchSongs = cursor.youtubeHasMore && (!recovering || songPending)
        val fetchVideos = cursor.youtubeVideoHasMore && (!recovering || videoPending)
        val hasNativeResults = previousPage?.tracks.orEmpty().any { it.id.startsWith("yt_") } ||
            cursor.pendingTracks.any { it.id.startsWith("yt_") }
        val standardPage = cursor.standardPage.takeIf { request.standardEnabled && !hasNativeResults &&
            (!recovering || standardPending || songPending || videoPending) }
        val fetch = (recovering || cursor.pendingTracks.size < pageSize) &&
            (fetchSongs || fetchVideos || standardPage != null)
        val nativePartial: (suspend (AudioRoutingService.SearchPage) -> Unit)? = onPartial?.let { publish ->
            { partial ->
                publish(CatalogPage(
                    tracks = SearchRanking.appendUniqueTracks(previousPage?.tracks.orEmpty(),
                        partial.tracks, partial.videoIds, partial.catalogueSongIds).take(pageSize),
                    catalogueSongIds = partial.catalogueSongIds,
                    searchVideoIds = partial.videoIds,
                    searchNativePositions = partial.nativePositions
                ))
            }
        }
        val result = if (fetch) {
            trackSearchLoader?.invoke(query, cursor) ?: AudioRoutingService.discoveryPage(
                query = query, standardPage = standardPage,
                youtubeContinuation = cursor.youtubeContinuation, fetchYouTube = fetchSongs,
                limit = pageSize, youtubeVideoContinuation = cursor.youtubeVideoContinuation,
                fetchYouTubeVideos = fetchVideos, versionsOnly = versionsOnly,
                personalization = personalization, countryCode = request.region, languageCode = request.language,
                session = request.session,
                onNativePartial = nativePartial
            )
        } else null

        val catalogueIds = previousPage?.catalogueSongIds.orEmpty() + result?.catalogueSongIds.orEmpty()
        val videos = cursor.videoIds + result?.videoIds.orEmpty()
        val tracks = SearchRanking.appendUniqueTracks(previousPage?.tracks.orEmpty(),
            (cursor.pendingTracks + result?.tracks.orEmpty()).filterNot {
                it.source.equals("LOCAL", true) || com.example.data.model.isLocalRecording(it.id)
            }, videos, catalogueIds)
        val pending = tracks.drop(pageSize)
        val seenYt = cursor.seenYoutubeTokens + setOfNotNull(cursor.youtubeContinuation)
        val seenVid = cursor.seenYoutubeVideoTokens + setOfNotNull(cursor.youtubeVideoContinuation)
        val youtubeNext = if (!fetch || !fetchSongs || result?.youtubeFailed == true) cursor.youtubeContinuation
            else result?.youtubeNext?.takeUnless(seenYt::contains)
        val videoNext = if (!fetch || !fetchVideos || result?.youtubeVideoFailed == true) cursor.youtubeVideoContinuation
            else result?.youtubeVideoNext?.takeUnless(seenVid::contains)
        val youtubeHasMore = if (!fetch || !fetchSongs || result?.youtubeFailed == true) cursor.youtubeHasMore else youtubeNext != null
        val videoHasMore = if (!fetch || !fetchVideos || result?.youtubeVideoFailed == true) cursor.youtubeVideoHasMore else videoNext != null
        val standardRequested = result?.standardRequested == true
        val standardFailed = standardRequested && result.standardFailed
        val standardNext = when {
            !request.standardEnabled || hasNativeResults || tracks.any { it.id.startsWith("yt_") } -> null
            !standardRequested || standardFailed -> cursor.standardPage
            else -> result.standardNext?.takeIf { it > (cursor.standardPage ?: 0) }
        }
        val hasMore = pending.isNotEmpty() || standardNext != null || youtubeHasMore || videoHasMore
        val failed = standardFailed || result?.youtubeFailed == true || result?.youtubeVideoFailed == true

        return CatalogPage(
            tracks = tracks.take(pageSize),
            nextPage = (page + 1).takeIf { hasMore },
            warning = incompleteSearch.takeIf { failed } ?: previousPage?.warning?.takeIf { !fetch },
            trackSearchContinuation = TrackSearchContinuation(
                query = query, standardPage = standardNext, pendingTracks = pending,
                youtubeContinuation = youtubeNext, youtubeHasMore = youtubeHasMore,
                youtubeVideoContinuation = videoNext, youtubeVideoHasMore = videoHasMore,
                seenYoutubeTokens = seenYt, seenYoutubeVideoTokens = seenVid,
                standardState = providerState(cursor.standardState, standardRequested, standardFailed, standardNext),
                videoIds = videos,
                songState = nativeState(cursor.songState, result != null && fetchSongs,
                    result?.youtubeFailed == true, youtubeNext),
                videoState = nativeState(cursor.videoState, result != null && fetchVideos,
                    result?.youtubeVideoFailed == true, videoNext)
            ),
            catalogueSongIds = catalogueIds,
            searchVideoIds = videos,
            searchNativePositions = result?.nativePositions.orEmpty()
        )
    }

    private val incompleteSearch = "Some catalog results couldn't load. Tap to retry."

    private suspend fun requestStandardEntityPage(
        call: String,
        type: String,
        query: String,
        page: Int
    ): CatalogPage {
        val root = request(call, "q" to query, "p" to page.toString(), "n" to "10")
        val raw = root.optJSONArray("results").objects()
        if (!root.has("results")) throw IOException("Invalid catalog response")
        val next = if (raw.isNotEmpty() && (if (root.has("total")) page * 10 < root.optInt("total") else raw.size >= 10)) page + 1 else null
        return when (type) {
            SearchCategories.ALBUMS -> CatalogPage(
                albums = raw.mapNotNull(::album).distinctBy { it.id }
                    .sortedByDescending { CatalogNames.score(query, it.title, it.artists.map { a -> a.name }) },
                nextPage = next
            )
            SearchCategories.ARTISTS -> CatalogPage(
                artists = raw.mapNotNull(::artist).map { it.copy(provider = CatalogProvider.JIOSAAVN) }.distinctBy { it.id }
                    .sortedByDescending { CatalogNames.score(query, it.name, it.aliases) },
                nextPage = next
            )
            else -> CatalogPage(
                playlists = raw.mapNotNull(::playlist).distinctBy { it.id }
                    .filter { CatalogNames.score(query, it.title) > 0 }
                    .sortedByDescending { CatalogNames.score(query, it.title) },
                nextPage = next
            )
        }
    }

    private fun sameArtistName(requested: String, credited: String): Boolean {
        val first = CatalogNames.normalize(requested)
        val second = CatalogNames.normalize(credited)
        // Catalog/YouTube credits can spell the same name as EdSheeran or Ed Sheeran.
        // Only punctuation/spacing differences qualify; partial names never identify artists.
        return first.isNotBlank() && first.replace(" ", "") == second.replace(" ", "")
    }
    private fun artistQueries(name: String): List<String> {
        val clean = CatalogNames.clean(name).trim()
        return listOf(clean, clean.replace(Regex("(?<=\\p{Ll})(?=\\p{Lu})"), " "))
            .filter(String::isNotBlank).distinct()
    }
    suspend fun resolveArtist(selected: CatalogArtist): CatalogArtist = withContext(AppDispatchers.CpuBounded) {
        if (selected.id.isNotBlank()) return@withContext selected
        // Failure to find a JioSaavn ID does not make the artist unavailable elsewhere.
        withTimeoutOrNull(6_000L) { resolveJioArtist(selected) } ?: selected
    }
    private suspend fun resolveJioArtist(selected: CatalogArtist): CatalogArtist? = withContext(AppDispatchers.CpuBounded) {
        val queries = (artistQueries(selected.name) + selected.aliases.flatMap(::artistQueries)).distinct().take(3)
        val names = listOf(selected.name) + selected.aliases
        for (query in queries) {
            val root = try { request("search.getArtistResults", "q" to query, "p" to "1", "n" to "10", artistBrowse = true) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            val matches = root?.optJSONArray("results").objects().mapNotNull(::artist).filter { candidate ->
                (listOf(candidate.name) + candidate.aliases).any { credit -> names.any { sameArtistName(it, credit) } } &&
                    (selected.musicBrainzId.isBlank() || candidate.musicBrainzId.isBlank() ||
                        selected.musicBrainzId.equals(candidate.musicBrainzId, ignoreCase = true))
            }.distinctBy { it.id }
            matches.singleOrNull()?.let { return@withContext it.copy(
                musicBrainzId = it.musicBrainzId.ifBlank { selected.musicBrainzId },
                aliases = (it.aliases + selected.aliases + selected.name).filter { name -> name != it.name }.distinct()) }
        }
        // Artist search sometimes omits an otherwise available performer. Resolve only a
        // unique, exact performer credit from real songs, not their title or popularity.
        for (query in queries) {
            val root = try { request("search.getResults", "q" to query, "p" to "1", "n" to "10", artistBrowse = true) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            val matches = root?.optJSONArray("results").objects().flatMap { credits(it) }
                .filter { candidate -> (listOf(candidate.name) + candidate.aliases)
                    .any { credit -> names.any { sameArtistName(it, credit) } } &&
                        (selected.musicBrainzId.isBlank() || candidate.musicBrainzId.isBlank() ||
                            selected.musicBrainzId.equals(candidate.musicBrainzId, true)) }
                .distinctBy { it.id }
            matches.singleOrNull()?.let { return@withContext it.copy(
                musicBrainzId = it.musicBrainzId.ifBlank { selected.musicBrainzId },
                aliases = (it.aliases + selected.aliases + selected.name).filter { name -> name != it.name }.distinct()) }
        }
        null
    }
    private val artistPageSizes = object : android.util.LruCache<String, Int>(40) {}
    private val artistCoverVersion = Regex("(?i)\\bcover\\b")
    private fun verifiedArtistTracks(entries: List<JSONObject>, selected: CatalogArtist): List<MusicTrack> {
        val names = listOf(selected.name) + selected.aliases
        val performerCredits = entries.associateWith { credits(it) }
        val ids = if (selected.id.isNotBlank()) setOf(selected.id) else {
            // Name-only Home routes can still find songs when the artist-search endpoint
            // fails. Resolve a unique credited performer, never a title/keyword match.
            performerCredits.values.flatten().filter { candidate ->
                (listOf(candidate.name) + candidate.aliases).any { name -> names.any { sameArtistName(it, name) } } &&
                    (selected.musicBrainzId.isBlank() || candidate.musicBrainzId.isBlank() ||
                        selected.musicBrainzId.equals(candidate.musicBrainzId, true))
            }.map { it.id }.distinct().singleOrNull()?.let(::setOf).orEmpty()
        }
        return uniqueTracks(entries.filter { item -> performerCredits.getValue(item).any { it.id in ids } }.mapNotNull(::track))
            .filterNot { unofficial.containsMatchIn(it.title) || artistCoverVersion.containsMatchIn(it.title) }
    }
    private suspend fun artistSearchPage(selected: CatalogArtist, page: Int): CatalogPage {
        val root = withTimeoutOrNull(8_000L) {
            request("search.getResults", "q" to selected.name, "p" to page.toString(), "n" to "10", artistBrowse = true)
        } ?: throw IOException("Artist song search timed out")
        val entries = root.optJSONArray("results") ?: throw IOException("Missing artist song search results")
        val raw = entries.objects()
        val total = root.optInt("total", -1)
        val more = raw.isNotEmpty() && (if (total >= 0) page.toLong() * 10 < total else raw.size >= 10)
        // Negative cursors distinguish this one-based search from the zero-based artist
        // endpoint, so a retry/fallback cannot silently skip or repeat provider pages.
        return CatalogPage(tracks = verifiedArtistTracks(raw, selected), nextPage = if (more) -(page + 1) else null)
    }
    private suspend fun artistSearchPages(selected: CatalogArtist, start: Int, existing: List<MusicTrack>): CatalogPage {
        val collected = mutableListOf<MusicTrack>()
        var number = start
        var next: Int? = null
        repeat(3) {
            val result = try { artistSearchPage(selected, number) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val fresh = uniqueTracks(existing + collected).drop(existing.size)
                if (fresh.isEmpty()) throw e
                return CatalogPage(tracks = fresh, nextPage = -number,
                    warning = "Some songs couldn't load. Tap See More to retry.")
            }
            collected += result.tracks
            next = result.nextPage
            val fresh = uniqueTracks(existing + collected).drop(existing.size)
            if (fresh.size >= 10 || next == null) return result.copy(tracks = fresh)
            number = -requireNotNull(next)
        }
        return CatalogPage(tracks = uniqueTracks(existing + collected).drop(existing.size), nextPage = next)
    }
    private suspend fun artistProviderPage(selected: CatalogArtist, page: Int, details: Boolean = false): CatalogPage {
        val response = if (details) request("artist.getArtistPageDetails", "artistId" to selected.id,
            "page" to "0", "n_song" to "10", "n_album" to "0", "category" to "popularity", "sort_order" to "desc", artistBrowse = true)
        else request("artist.getArtistMoreSong", "artistId" to selected.id, "page" to page.toString(),
            "category" to "popularity", "sort_order" to "desc", artistBrowse = true)
        val root = response.optJSONObject("data") ?: response
        val responseArtist = text(root, "artistId").ifBlank { text(root, "id") }
        // Some API responses do not echo artistId; every song must still credit it.
        if (responseArtist.isNotBlank() && responseArtist != selected.id) throw IOException("Artist identity mismatch")
        val responseName = text(root, "name")
        if (responseName.isNotBlank() && (listOf(selected.name) + selected.aliases).none { sameArtistName(it, responseName) })
            throw IOException("Artist name mismatch")
        val songs = root.optJSONObject("topSongs")
        val entries = songs?.optJSONArray("songs") ?: root.optJSONArray("topSongs")
            ?: root.optJSONArray("songs") ?: root.optJSONArray("results") ?: root.optJSONArray("list")
            ?: throw IOException("Missing artist songs")
        val raw = entries.objects()
        val tracks = verifiedArtistTracks(raw, selected)
        if (page == 0 && tracks.isEmpty()) throw IOException("No verified songs in artist response")
        val total = songs?.optInt("total", -1)?.takeIf { it >= 0 } ?: root.optInt("total", -1)
        val size = synchronized(artistPageSizes) {
            val width = maxOf(artistPageSizes.get(selected.id) ?: 10, raw.size)
            artistPageSizes.put(selected.id, width)
            width
        }
        val start = songs?.optLong("start", -1)?.takeIf { it >= 0 } ?: root.optLong("start", -1)
        val consumed = (start.takeIf { it >= 0 } ?: page.toLong() * size) + raw.size
        val more = raw.isNotEmpty() && (if (total >= 0) consumed < total else raw.size >= size)
        // The overview's ten-song window is independent of the MoreSong endpoint's
        // page size. Continue through song search rather than skipping a provider page.
        return CatalogPage(tracks = tracks, nextPage = if (more) { if (details) -1 else page + 1 } else null)
    }
    private suspend fun youtubeArtistPage(selected: CatalogArtist, query: String, token: String?, page: Int,
        existing: List<MusicTrack>): CatalogPage {
        val names = (listOf(selected.name) + selected.aliases).filter(String::isNotBlank)
        val collected = mutableListOf<MusicTrack>()
        var continuation = token
        val visited = mutableSetOf<String>().apply { token?.let(::add) }
        // Skip a small number of empty/overlapping provider pages, rather than making
        // See More appear stuck. Further pages remain truly incremental.
        repeat(3) {
            val result = try { withTimeoutOrNull(12_000L) { YouTubeMusicApiService.searchSongsPage(query, continuation) }
                ?: throw IOException("Artist song fallback timed out") }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val fresh = uniqueTracks(existing + collected).drop(existing.size)
                if (fresh.isEmpty()) throw e
                return CatalogPage(tracks = fresh, nextPage = page.coerceAtLeast(0) + 1,
                    artistContinuation = continuation?.let { ArtistCatalogContinuation(query, it) },
                    warning = "Some songs couldn't load. Tap See More to retry.")
            }
            collected += result.tracks.filter { track ->
                result.artistCredits[track.id].orEmpty().any { credit -> names.any { sameArtistName(it, credit) } } &&
                    !unofficial.containsMatchIn(track.title) && !artistCoverVersion.containsMatchIn(track.title)
            }
            val fresh = uniqueTracks(existing + collected).drop(existing.size)
            continuation = result.continuation?.takeIf(visited::add)
            if (fresh.size >= 10 || continuation == null || existing.isEmpty() && fresh.isEmpty()) return CatalogPage(tracks = fresh,
                nextPage = if (continuation != null) page.coerceAtLeast(0) + 1 else null,
                artistContinuation = continuation?.let { ArtistCatalogContinuation(query, it) })
        }
        return CatalogPage(tracks = uniqueTracks(existing + collected).drop(existing.size),
            nextPage = page.coerceAtLeast(0) + 1,
            artistContinuation = continuation?.let { ArtistCatalogContinuation(query, it) })
    }
    suspend fun artistProfile(artist: CatalogArtist): CatalogArtistProfile? = YouTubeMusicApiService.artistProfile(artist, application)

    suspend fun artistSongs(selected: CatalogArtist, page: Int,
        continuation: ArtistCatalogContinuation? = null, existing: List<MusicTrack> = emptyList(),
        browseContinuation: CatalogBrowseContinuation? = null
    ): CatalogPage = withContext(AppDispatchers.CpuBounded) {
        if (selected.name.isBlank()) return@withContext CatalogPage()
        if (selected.id.startsWith("UC") && continuation == null) {
            val profile = try { artistProfile(selected) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            if (profile != null) {
                val top = profile.moreSongsBrowseId?.let { id ->
                    try { youtubeBrowse(id, null, "US", "en", browseContinuation, true) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                }
                if (top != null && top.tracks.isNotEmpty()) return@withContext top.copy(
                    resolvedArtist = profile.artist, artistProfile = profile)
                if (existing.isEmpty() && profile.songs.isNotEmpty()) return@withContext CatalogPage(
                    tracks = profile.songs, resolvedArtist = profile.artist, artistProfile = profile)
            }
        }
        var failure: Exception? = null
        var available: CatalogPage? = null
        val attemptedQueries = mutableSetOf<String>()
        suspend fun attempt(load: suspend () -> CatalogPage): CatalogPage? = try {
            load().also { if (available == null || it.tracks.isNotEmpty() || it.nextPage != null ||
                available?.nextPage == null) available = it }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure = e; null }
        if (continuation != null) {
            attempt { youtubeArtistPage(selected, continuation.query, continuation.token, page, existing) }
                ?.let { return@withContext it.copy(resolvedArtist = selected) }
        }
        suspend fun catalogSongs(artist: CatalogArtist): CatalogPage? {
            if (artist.id.isNotBlank() && page >= 0) {
                val primary = attempt {
                    withTimeoutOrNull(8_000L) { artistProviderPage(artist, if (continuation != null) 0 else page) }
                        ?: throw IOException("Artist provider timed out")
                }
                if (primary != null && uniqueTracks(existing + primary.tracks).size > existing.size)
                    return primary.copy(resolvedArtist = artist)
                if (primary == null && existing.isEmpty()) {
                    val overview = attempt {
                        withTimeoutOrNull(8_000L) { artistProviderPage(artist, 0, details = true) }
                            ?: throw IOException("Artist overview timed out")
                    }
                    if (overview != null && overview.tracks.isNotEmpty()) return overview.copy(resolvedArtist = artist)
                }
            }
            // Song credits can identify a performer even if artist-ID lookup failed.
            val fallback = attempt { artistSearchPages(artist, if (page < 0 && continuation == null) -page else 1, existing) }
            if (fallback != null && fallback.tracks.isNotEmpty()) return fallback.copy(resolvedArtist = artist)
            return null
        }
        suspend fun youtubeSongs(artist: CatalogArtist): CatalogPage? {
            val queries = (artistQueries(artist.name) + artist.aliases.flatMap(::artistQueries)).distinct().take(3)
            for (query in queries) {
                if (!attemptedQueries.add(query)) continue
                val fallback = attempt { youtubeArtistPage(artist, query, null, page, existing) }
                if (fallback != null && fallback.tracks.isNotEmpty()) return fallback.copy(resolvedArtist = artist)
            }
            return null
        }
        catalogSongs(selected)?.let { return@withContext it }
        youtubeSongs(selected)?.let { return@withContext it }
        // Recover stage-name/spelling variants from verified metadata, never by
        // accepting a similarly named performer or relaxing track-credit checks.
        val resolved = try { withTimeoutOrNull(6_000L) { resolveJioArtist(selected) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        val recovered = resolved ?: selected
        if (recovered != selected) {
            catalogSongs(recovered)?.let { return@withContext it }
            // An earlier empty search page can now pass credit verification using
            // a learned alias; the response cache prevents another network request.
            attemptedQueries.clear()
            youtubeSongs(recovered)?.let { return@withContext it }
        }
        // Genuine empty responses use the existing empty state. Only total provider
        // failure is retryable; one failing API must not hide another API's real songs.
        available ?: throw IOException("Artist catalogues are temporarily unavailable", failure)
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
