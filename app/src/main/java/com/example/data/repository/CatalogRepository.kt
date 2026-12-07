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
        val ordered = mutableListOf<MusicTrack>()
        val byId = mutableMapOf<String, Int>()
        val byRecording = mutableMapOf<String, Int>()
        val byName = mutableMapOf<String, Int>()
        tracks.forEach { track ->
            val isrc = recordingCode(track)
            val unknownArtist = YouTubeExploreParser.isUnknownArtist(track.artist)
            val key = if (unknownArtist) null else recordingName(track)
            val existingIndex = byId[track.id]
                ?: isrc?.let { byRecording[it] }
                ?: key?.let { byName[it] }
            if (existingIndex != null) {
                val merged = TrackMetadataMerger.merge(ordered[existingIndex], track)
                ordered[existingIndex] = merged
                byId.putIfAbsent(merged.id, existingIndex)
                recordingCode(merged)?.let { byRecording.putIfAbsent(it, existingIndex) }
                if (!YouTubeExploreParser.isUnknownArtist(merged.artist)) {
                    byName.putIfAbsent(recordingName(merged), existingIndex)
                }
            } else {
                val index = ordered.size
                ordered.add(track)
                byId[track.id] = index
                isrc?.let { byRecording[it] = index }
                key?.let { byName[it] = index }
            }
        }
        return ordered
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
        if (type == "Artists") {
            return@withContext discoverEntities(
                SearchDiscoveryRequest(query.trim(), "US", "en", SearchDiscoverySession.Anonymous, standardEnabled = false),
                SearchCategories.ARTISTS,
                page
            )
        }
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
            youtubeVideoContinuation = null, fetchYouTubeVideos = false) else null
        val localPage = localSearch?.await().orEmpty()
        val localResults = localPage.take(4)
        val localNext = cursor.localOffset?.let { offset -> (offset + 4).takeIf { localPage.size > 4 } }
        if (result?.standardFailed == true && result.youtubeFailed &&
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
        val hasMore = pending.isNotEmpty() || standardNext != null || youtubeHasMore || localNext != null
        CatalogPage(tracks = tracks.take(pageSize), nextPage = if (hasMore) page + 1 else null,
            warning = if (result?.standardFailed == true || result?.youtubeFailed == true)
                "Some catalog results couldn't load. Tap to retry." else previousPage?.warning?.takeIf { !fetch },
            trackSearchContinuation = TrackSearchContinuation(query, standardNext, pending, youtubeNext, youtubeHasMore,
                null, false, localNext, videoState = SearchProviderState.EXHAUSTED))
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
        if (text.isBlank() || (type == SearchCategories.ALL && page != 1)) return CatalogPage()
        val (region, language) = locale(countryCode, languageCode)
        val native = SearchDiscoveryRequest(text, region, language, session, standardEnabled)
        val cursorContext = com.example.search.SearchContextKey.of(text, type, language, region,
            session.cursorIdentity.toString(), standardEnabled.toString())
        val previous = previousPage?.takeIf { it.searchCursorContext == cursorContext }
        val requestedPage = if (previous != null) page else 1
        val result = when {
            type == SearchCategories.ALL -> discoverAll(native, personalization, onPartial)
            SearchCategories.isTrackBearing(type) -> discoverTracks(
                native, requestedPage, previous, versionsOnly = type == SearchCategories.VERSIONS,
                personalization = personalization, onPartial = onPartial.takeIf { page == 1 }, retryFailed = retryFailed
            )
            else -> discoverEntities(native, type, requestedPage, previous?.entitySearchContinuations?.get(type),
                onPartial.takeIf { page == 1 }, retryFailed)
        }
        return result.copy(searchCursorContext = cursorContext)
    }

    private class SearchDiscoveryRequest(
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

    private fun verifiedYouTubeArtists(artists: List<CatalogArtist>): List<CatalogArtist> {
        val merged = LinkedHashMap<String, CatalogArtist>()
        artists.forEach { raw ->
            if (raw.provider != CatalogProvider.YOUTUBE_MUSIC || !raw.verified ||
                !CanonicalArtistIdentity.isVerifiedBrowseId(raw.id)) return@forEach
            val canonical = CanonicalArtistIdentity.canonicalize(raw)
            val existing = merged[canonical.id]
            merged[canonical.id] = if (existing == null) canonical else existing.copy(
                image = existing.image.ifBlank { canonical.image },
                aliases = (existing.aliases + canonical.aliases).filter { it != existing.name }.distinct()
            )
        }
        return merged.values.toList()
    }

    private fun deriveArtistsFromTopResults(
        topResults: List<NativeSearchResult>,
        portraitPool: List<CatalogArtist>
    ): List<CatalogArtist> {
        val portraitsById = verifiedYouTubeArtists(portraitPool).associateBy { it.id }
        val derived = LinkedHashMap<String, CatalogArtist>()
        fun addVerified(artist: CatalogArtist) {
            if (artist.provider != CatalogProvider.YOUTUBE_MUSIC || !artist.verified ||
                !CanonicalArtistIdentity.isVerifiedBrowseId(artist.id)) return
            val canonical = CanonicalArtistIdentity.canonicalize(artist)
            val portrait = canonical.image.ifBlank { portraitsById[canonical.id]?.image.orEmpty() }
            val enriched = if (portrait != canonical.image) canonical.copy(image = portrait) else canonical
            val existing = derived[enriched.id]
            if (existing == null) {
                derived[enriched.id] = enriched
            } else if (existing.image.isBlank() && enriched.image.isNotBlank()) {
                derived[enriched.id] = existing.copy(image = enriched.image)
            }
        }
        topResults.take(3).forEach { result ->
            when (val dest = result.destination) {
                is CatalogDestination.Artist -> addVerified(dest.artist)
                is CatalogDestination.Album -> dest.album.artists.forEach(::addVerified)
                else -> Unit
            }
            result.track?.let { track ->
                val credits = track.artistCredits.ifEmpty { CanonicalArtistIdentity.creditsForTrack(track.id) }
                credits.forEach { credit ->
                    if (credit.verified && CanonicalArtistIdentity.isVerifiedBrowseId(credit.browseId)) {
                        val known = portraitsById[credit.browseId]
                        addVerified(
                            CatalogArtist(
                                id = credit.browseId,
                                name = known?.name?.ifBlank { credit.name } ?: credit.name,
                                aliases = known?.aliases.orEmpty(),
                                image = known?.image.orEmpty(),
                                provider = CatalogProvider.YOUTUBE_MUSIC,
                                verified = true,
                                sourceTrackId = track.id
                            )
                        )
                    }
                }
            }
        }
        return derived.values.toList()
    }

    private fun searchableEntities(query: String, type: String, page: CatalogPage): CatalogPage {
        fun <T> rank(rows: List<T>, label: (T) -> String, credits: (T) -> List<String>, key: (T) -> String) =
            rows.distinctBy(key).map { it to CatalogNames.score(query, label(it), credits(it)) }
                .filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
        return page.copy(
            tracks = emptyList(),
            albums = if (type == SearchCategories.ALBUMS)
                rank(page.albums, { it.title }, { it.artists.map(CatalogArtist::name) }, { CatalogDestination.Album(it).searchKey() }) else emptyList(),
            artists = if (type == SearchCategories.ARTISTS)
                verifiedYouTubeArtists(page.artists) else emptyList(),
            playlists = if (type == SearchCategories.PLAYLISTS)
                rank(page.playlists, { it.title }, { emptyList() }, { CatalogDestination.Playlist(it).searchKey() }) else emptyList()
        )
    }

    private fun entityCount(page: CatalogPage) = page.albums.size + page.artists.size + page.playlists.size

    private suspend fun discoverEntities(request: SearchDiscoveryRequest, type: String, page: Int,
        previous: EntitySearchContinuation? = null, onPartial: (suspend (CatalogPage) -> Unit)? = null,
        retryFailed: Boolean = false): CatalogPage {
        CanonicalArtistIdentity.hydrate(application)
        val (params, call) = when (type) {
            SearchCategories.ALBUMS -> "EgWKAQIYAWoKEAkQChAFEAMQBA==" to "search.getAlbumResults"
            SearchCategories.ARTISTS -> "EgWKAQIgAWoKEAkQChAFEAMQBA==" to null
            SearchCategories.PLAYLISTS -> "EgWKAQIoAWoKEAkQChAFEAMQBA==" to "search.getPlaylistResults"
            else -> return CatalogPage()
        }
        val allowStandard = request.standardEnabled && call != null && type != SearchCategories.ARTISTS
        val cursor = previous ?: EntitySearchContinuation(
            standardPage = 1.takeIf { allowStandard },
            standardState = if (allowStandard) SearchProviderState.NOT_STARTED else SearchProviderState.EXHAUSTED
        )
        val nativePending = cursor.nativeState == SearchProviderState.TEMPORARILY_FAILED
        val standardPending = allowStandard && cursor.standardState == SearchProviderState.TEMPORARILY_FAILED
        val recovering = retryFailed && (nativePending || standardPending)
        val wantsNative = cursor.nativeHasMore && (!recovering || nativePending)
        val native = if (wantsNative) nativeSearch(request, params, cursor.nativeToken, type) else null
        val nativePage = searchableEntities(request.query, type, native?.toCatalogPage() ?: CatalogPage())
        val wantsStandard = allowStandard && cursor.standardPage != null &&
            (if (recovering) standardPending else entityCount(nativePage) < 3 || standardPending)
        if (wantsStandard && entityCount(nativePage) > 0) onPartial?.invoke(nativePage)
        val standard = if (wantsStandard && call != null) discoveryAttempt(9_000L) {
            val next = requireNotNull(cursor.standardPage)
            standardEntitySearchLoader?.invoke(type, request.query, next)
                ?: requestStandardEntityPage(call, type, request.query, next)
        } else null
        val nativeFailed = wantsNative && native == null
        val standardFailed = wantsStandard && standard == null
        val seen = cursor.seenTokens + setOfNotNull(cursor.nativeToken)
        val token = if (!wantsNative || nativeFailed) cursor.nativeToken else
            native?.continuationFor(type)?.takeUnless(seen::contains)
        val standardNext = when {
            !allowStandard -> null
            !wantsStandard || standardFailed -> cursor.standardPage
            else -> standard?.nextPage?.takeIf { it > requireNotNull(cursor.standardPage) }
        }
        val next = cursor.copy(
            nativeToken = token,
            nativeHasMore = if (!wantsNative) cursor.nativeHasMore else nativeFailed || token != null,
            standardPage = standardNext,
            standardState = if (!allowStandard) SearchProviderState.EXHAUSTED
                else providerState(cursor.standardState, wantsStandard, standardFailed, standardNext),
            seenTokens = seen,
            nativeState = nativeState(cursor.nativeState, wantsNative, nativeFailed, token)
        )
        return searchableEntities(request.query, type, nativePage.copy(
            albums = nativePage.albums + standard?.albums.orEmpty(),
            artists = if (type == SearchCategories.ARTISTS) nativePage.artists else nativePage.artists + standard?.artists.orEmpty(),
            playlists = nativePage.playlists + standard?.playlists.orEmpty(),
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
        CanonicalArtistIdentity.hydrate(application)
        val native = nativeSearch(request)
        val rawNativeTracks = buildList {
            native?.tracks?.forEach(::add)
            native?.topResultTrack?.let(::add)
            native?.nativeTopResults?.mapNotNull { it.track }?.forEach(::add)
        }
        val verifiedPool = YouTubeMusicApiService.verifyAndRecoverTracks(
            rawNativeTracks,
            native?.ambiguousTrackIds.orEmpty(),
            application
        )
        val verifiedById = verifiedPool.associateBy { it.id }
        val nativeTracks = native?.tracks.orEmpty().mapNotNull { verifiedById[it.id] }
            .let { uniqueTracks(it) }
        val nativePositions = nativeTracks.withIndex().associate { it.value.id to it.index }
        val catalogueIds = nativeTracks.filter { it.id.startsWith("yt_") }.mapTo(mutableSetOf()) { it.id }

        val candidateTop = buildList {
            val seenKeys = mutableSetOf<String>()
            fun push(item: NativeSearchResult) {
                if (size >= 3) return
                val normalized = when {
                    item.track != null -> {
                        val verified = verifiedById[item.track.id] ?: return
                        item.copy(track = verified)
                    }
                    item.destination is CatalogDestination.Artist -> {
                        val a = item.destination.artist
                        if (a.provider != CatalogProvider.YOUTUBE_MUSIC || !a.verified ||
                            !CanonicalArtistIdentity.isVerifiedBrowseId(a.id)) return
                        item.copy(destination = CatalogDestination.Artist(CanonicalArtistIdentity.canonicalize(a)))
                    }
                    item.destination != null -> item
                    else -> return
                }
                val key = normalized.track?.searchKey() ?: normalized.destination?.searchKey() ?: return
                if (seenKeys.add(key)) add(normalized)
            }
            native?.nativeTopResults.orEmpty().forEach(::push)
            native?.topResultDestination?.let { push(NativeSearchResult(destination = it)) }
            native?.topResultTrack?.let { push(NativeSearchResult(track = it)) }
            nativeTracks.forEach { push(NativeSearchResult(track = it)) }
        }

        val topTracksWithCredits = YouTubeMusicApiService.ensureVerifiedArtistCredits(
            candidateTop.mapNotNull { it.track },
            application
        ).associateBy { it.id }
        val topResults = candidateTop.map { item ->
            val track = item.track ?: return@map item
            item.copy(track = topTracksWithCredits[track.id] ?: track)
        }
        val orderedTracks = nativeTracks.map { topTracksWithCredits[it.id] ?: it }
        val topTrack = topResults.firstOrNull { it.track != null }?.track
            ?: native?.topResultTrack?.let { topTracksWithCredits[it.id] ?: verifiedById[it.id] }
        val topDest = topResults.firstOrNull { it.destination != null }?.destination
            ?: native?.topResultDestination?.takeUnless {
                it is CatalogDestination.Artist && (!it.artist.verified || !CanonicalArtistIdentity.isVerifiedBrowseId(it.artist.id))
            }

        val derivedArtists = deriveArtistsFromTopResults(topResults, native?.artists.orEmpty())
        val base = native?.toCatalogPage() ?: CatalogPage()
        val entities = entityCategories.associateWith { kind ->
            val allowStd = request.standardEnabled && kind != SearchCategories.ARTISTS
            EntitySearchContinuation(
                nativeToken = native?.continuations?.get(kind),
                standardPage = 1.takeIf { allowStd },
                standardState = if (allowStd) SearchProviderState.NOT_STARTED else SearchProviderState.EXHAUSTED,
                nativeState = if (native?.continuations?.get(kind) == null) SearchProviderState.NOT_STARTED else SearchProviderState.ACTIVE
            )
        }
        val cursor = TrackSearchContinuation(
            request.query, standardPage = 1.takeIf { request.standardEnabled },
            youtubeContinuation = native?.continuations?.get(SearchCategories.TRACKS),
            youtubeVideoContinuation = null,
            youtubeVideoHasMore = false,
            videoIds = emptySet(),
            songState = if (native?.continuations?.get(SearchCategories.TRACKS) == null) SearchProviderState.NOT_STARTED else SearchProviderState.ACTIVE,
            videoState = SearchProviderState.EXHAUSTED
        )
        var current = base.copy(
            tracks = orderedTracks,
            albums = base.albums.distinctBy { CatalogDestination.Album(it).searchKey() },
            artists = derivedArtists,
            playlists = base.playlists.distinctBy { CatalogDestination.Playlist(it).searchKey() },
            trackSearchContinuation = cursor,
            entitySearchContinuations = entities,
            nativeTopTrack = topTrack,
            nativeTopDestination = topDest,
            nativeTopResults = topResults,
            catalogueSongIds = catalogueIds,
            searchVideoIds = emptySet(),
            searchNativePositions = nativePositions
        )
        if (orderedTracks.isNotEmpty() || entityCount(current) > 0) onPartial?.invoke(current)

        // All's Artists section is derived exclusively from the verified credits of Top Results,
        // so never launch an independent text-matched ARTISTS backfill inside discoverAll.
        val kinds = buildList {
            // Keep the native Songs continuation available for the Tracks tab.
            if (orderedTracks.size < 10 && cursor.youtubeContinuation == null) add(SearchCategories.TRACKS)
            if (current.albums.size < 2) add(SearchCategories.ALBUMS)
            if (current.playlists.isEmpty()) add(SearchCategories.PLAYLISTS)
        }
        val initialPage = current
        val updates = Channel<Triple<String, Result<CatalogPage>, Boolean>>(kinds.size.coerceAtLeast(1) * 2)
        kinds.forEach { kind ->
            launch {
                val publish: (suspend (CatalogPage) -> Unit)? = if (onPartial == null) null else
                    { partial -> updates.send(Triple(kind, Result.success(partial), false)) }
                val result = try {
                    discoveryCategorySlots.acquire()
                    try {
                        Result.success(if (kind == SearchCategories.TRACKS) {
                            discoverTracks(request, 1, initialPage, pageSize = 13, personalization = personalization, onPartial = publish)
                        } else {
                            discoverEntities(request, kind, 1, entities.getValue(kind), onPartial = publish)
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
                    // Preserve native YouTube Music ordering for All; append backfilled tracks after native ones.
                    val baseTracks = if (complete && outcome.isSuccess) orderedTracks else current.tracks
                    val appended = SearchRanking.appendUniqueTracks(
                        baseTracks, result.tracks, emptySet(), catalogueIds + result.catalogueSongIds
                    )
                    val combinedTracks = uniqueTracks(baseTracks + appended)
                    val refreshedTop = if (current.nativeTopResults.isEmpty() && combinedTracks.isNotEmpty()) {
                        val hydratedTop = YouTubeMusicApiService.ensureVerifiedArtistCredits(
                            combinedTracks.take(3), application
                        )
                        hydratedTop.map { NativeSearchResult(track = it) }
                    } else current.nativeTopResults
                    val refreshedArtists = if (current.artists.isEmpty() && refreshedTop.isNotEmpty()) {
                        deriveArtistsFromTopResults(refreshedTop, native?.artists.orEmpty())
                    } else current.artists
                    current.copy(
                        tracks = combinedTracks,
                        artists = refreshedArtists,
                        nativeTopResults = refreshedTop,
                        trackSearchContinuation = result.trackSearchContinuation ?: current.trackSearchContinuation,
                        catalogueSongIds = catalogueIds + result.catalogueSongIds,
                        searchVideoIds = emptySet(),
                        searchNativePositions = result.searchNativePositions + nativePositions,
                        warning = current.warning ?: result.warning
                    )
                } else {
                    current.copy(
                        albums = (current.albums + result.albums).distinctBy { CatalogDestination.Album(it).searchKey() },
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
        personalization: SearchPersonalizationProfile = SearchPersonalizationProfile.EMPTY,
        onPartial: (suspend (CatalogPage) -> Unit)? = null,
        retryFailed: Boolean = false
    ): CatalogPage {
        CanonicalArtistIdentity.hydrate(application)
        val query = request.query
        val normalizedQuery = CatalogNames.normalize(query)
        val cursor = previousPage?.trackSearchContinuation?.takeIf { CatalogNames.normalize(it.query) == normalizedQuery }
            ?: TrackSearchContinuation(
                query,
                standardPage = page.takeIf { request.standardEnabled },
                youtubeVideoContinuation = null,
                youtubeVideoHasMore = false,
                videoState = SearchProviderState.EXHAUSTED
            )
        val songPending = cursor.songState == SearchProviderState.TEMPORARILY_FAILED
        val standardPending = cursor.standardState == SearchProviderState.TEMPORARILY_FAILED
        val recovering = retryFailed && (songPending || standardPending)
        val fetchSongs = cursor.youtubeHasMore && (!recovering || songPending)
        val standardPage = cursor.standardPage.takeIf { !recovering || standardPending }
        val fetch = (recovering || cursor.pendingTracks.size < pageSize) &&
            (fetchSongs || standardPage != null)
        val nativePartial: (suspend (AudioRoutingService.SearchPage) -> Unit)? = onPartial?.let { publish ->
            { partial ->
                publish(CatalogPage(
                    tracks = SearchRanking.appendUniqueTracks(previousPage?.tracks.orEmpty(),
                        partial.tracks, emptySet(), partial.catalogueSongIds).take(pageSize),
                    catalogueSongIds = partial.catalogueSongIds,
                    searchVideoIds = emptySet(),
                    searchNativePositions = partial.nativePositions
                ))
            }
        }
        val result = if (fetch) {
            trackSearchLoader?.invoke(query, cursor) ?: AudioRoutingService.discoveryPage(
                query = query, standardPage = standardPage,
                youtubeContinuation = cursor.youtubeContinuation, fetchYouTube = fetchSongs,
                limit = pageSize, youtubeVideoContinuation = null,
                fetchYouTubeVideos = false, versionsOnly = versionsOnly,
                personalization = personalization, countryCode = request.region, languageCode = request.language,
                session = request.session, retryStandard = standardPending,
                onNativePartial = nativePartial
            )
        } else null

        val catalogueIds = previousPage?.catalogueSongIds.orEmpty() + result?.catalogueSongIds.orEmpty()
        val tracks = SearchRanking.appendUniqueTracks(previousPage?.tracks.orEmpty(),
            (cursor.pendingTracks + result?.tracks.orEmpty()).filterNot {
                it.source.equals("LOCAL", true) || com.example.data.model.isLocalRecording(it.id)
            }, emptySet(), catalogueIds)
        val pending = tracks.drop(pageSize)
        val seenYt = cursor.seenYoutubeTokens + setOfNotNull(cursor.youtubeContinuation)
        val youtubeNext = if (!fetch || !fetchSongs || result?.youtubeFailed == true) cursor.youtubeContinuation
            else result?.youtubeNext?.takeUnless(seenYt::contains)
        val youtubeHasMore = if (!fetch || !fetchSongs || result?.youtubeFailed == true) cursor.youtubeHasMore else youtubeNext != null
        val standardRequested = result?.standardRequested == true
        val standardFailed = standardRequested && result.standardFailed
        val standardNext = when {
            !request.standardEnabled -> null
            !standardRequested || standardFailed -> cursor.standardPage
            else -> result.standardNext?.takeIf { it > (cursor.standardPage ?: 0) }
        }
        val hasMore = pending.isNotEmpty() || standardNext != null || youtubeHasMore
        val failed = standardFailed || result?.youtubeFailed == true

        return CatalogPage(
            tracks = tracks.take(pageSize),
            nextPage = (page + 1).takeIf { hasMore },
            warning = incompleteSearch.takeIf { failed } ?: previousPage?.warning?.takeIf { !fetch },
            trackSearchContinuation = TrackSearchContinuation(
                query = query, standardPage = standardNext, pendingTracks = pending,
                youtubeContinuation = youtubeNext, youtubeHasMore = youtubeHasMore,
                youtubeVideoContinuation = null, youtubeVideoHasMore = false,
                seenYoutubeTokens = seenYt, seenYoutubeVideoTokens = emptySet(),
                standardState = providerState(cursor.standardState, standardRequested, standardFailed, standardNext),
                videoIds = emptySet(),
                songState = nativeState(cursor.songState, result != null && fetchSongs,
                    result?.youtubeFailed == true, youtubeNext),
                videoState = SearchProviderState.EXHAUSTED
            ),
            catalogueSongIds = catalogueIds,
            searchVideoIds = emptySet(),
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
            SearchCategories.ARTISTS -> CatalogPage()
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
        CanonicalArtistIdentity.hydrate(application)
        val canonical = CanonicalArtistIdentity.canonicalize(selected)
        if (canonical.provider == CatalogProvider.YOUTUBE_MUSIC && canonical.verified &&
            CanonicalArtistIdentity.isVerifiedBrowseId(canonical.id)) {
            return@withContext canonical
        }
        val profile = try {
            withTimeoutOrNull(8_000L) { YouTubeMusicApiService.artistProfile(canonical, application) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        profile?.artist ?: canonical
    }

    suspend fun artistProfile(artist: CatalogArtist): CatalogArtistProfile? {
        CanonicalArtistIdentity.hydrate(application)
        return YouTubeMusicApiService.artistProfile(CanonicalArtistIdentity.canonicalize(artist), application)
    }

    private fun applyArtistFallback(tracks: List<MusicTrack>, artist: CatalogArtist): List<MusicTrack> {
        if (YouTubeExploreParser.isUnknownArtist(artist.name)) return tracks
        val verified = artist.provider == CatalogProvider.YOUTUBE_MUSIC && artist.verified &&
            CanonicalArtistIdentity.isVerifiedBrowseId(artist.id)
        val fallbackCredit = com.example.data.model.TrackArtistCredit(
            name = artist.name,
            browseId = if (verified) artist.id else "",
            verified = verified
        )
        return tracks.map { track ->
            val unknown = YouTubeExploreParser.isUnknownArtist(track.artist)
            val updatedCredits = if (track.artistCredits.any { it.verified }) track.artistCredits
                else if (verified) CanonicalArtistIdentity.mergeTrackArtistCredits(track.artistCredits, listOf(fallbackCredit))
                else track.artistCredits
            if (unknown) {
                track.copy(
                    artist = artist.name,
                    primaryArtists = track.primaryArtists.ifEmpty { listOf(artist.name) },
                    artistCredits = updatedCredits
                )
            } else if (updatedCredits != track.artistCredits) {
                track.copy(artistCredits = updatedCredits)
            } else track
        }
    }

    suspend fun artistSongs(selected: CatalogArtist, page: Int,
        continuation: ArtistCatalogContinuation? = null, existing: List<MusicTrack> = emptyList(),
        browseContinuation: CatalogBrowseContinuation? = null
    ): CatalogPage = withContext(AppDispatchers.CpuBounded) {
        CanonicalArtistIdentity.hydrate(application)
        val canonical = CanonicalArtistIdentity.canonicalize(selected)
        if (canonical.name.isBlank() && !CanonicalArtistIdentity.isVerifiedBrowseId(canonical.id)) {
            throw IOException("Couldn't load artist profile. Tap to retry.")
        }
        val profile = artistProfile(canonical)
            ?: throw IOException("Couldn't load artist profile. Tap to retry.")
        val resolvedArtist = profile.artist
        val moreId = profile.moreSongsBrowseId
        if (moreId != null) {
            val top = try {
                youtubeBrowse(moreId, null, "US", "en", browseContinuation, collectionOnly = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (top != null && top.tracks.isNotEmpty()) {
                val tracks = applyArtistFallback(top.tracks, resolvedArtist)
                return@withContext top.copy(
                    tracks = tracks,
                    resolvedArtist = resolvedArtist,
                    artistProfile = profile
                )
            }
        }
        if (existing.isEmpty()) {
            return@withContext CatalogPage(
                tracks = applyArtistFallback(profile.songs, resolvedArtist),
                resolvedArtist = resolvedArtist,
                artistProfile = profile
            )
        }
        CatalogPage(
            tracks = emptyList(),
            resolvedArtist = resolvedArtist,
            artistProfile = profile
        )
    }
    suspend fun albumSongs(selected: CatalogAlbum, continuation: CatalogBrowseContinuation? = null): CatalogPage = withContext(AppDispatchers.CpuBounded) {
        CanonicalArtistIdentity.hydrate(application)
        if (selected.provider == CatalogProvider.YOUTUBE_MUSIC) {
            val page = youtubeBrowse(selected.id, selected.browseParams, selected.countryCode,
                selected.languageCode, continuation, collectionOnly = true, isAlbumCollection = true)
            val fallbackArtists = selected.artists.filter { !YouTubeExploreParser.isUnknownArtist(it.name) }
            val fallbackArtistText = fallbackArtists.joinToString(", ") { it.name }
            val fallbackPrimary = fallbackArtists.filter {
                it.verified && CanonicalArtistIdentity.isVerifiedBrowseId(it.id)
            }.map { it.name }
            val fallbackCredits = fallbackArtists.map { artist ->
                val verified = artist.provider == CatalogProvider.YOUTUBE_MUSIC && artist.verified &&
                    CanonicalArtistIdentity.isVerifiedBrowseId(artist.id)
                com.example.data.model.TrackArtistCredit(
                    name = artist.name,
                    browseId = if (verified) artist.id else "",
                    verified = verified
                )
            }
            // Album rows often omit thumbnails and album-level artist credits.
            // Keep this exact release's catalog cover and inherit missing artists from the album.
            return@withContext page.copy(tracks = page.tracks.map { track ->
                val resolvedCover = if (selected.image.isBlank()) track.coverUrl else selected.image
                val mergedCredits = if (track.artistCredits.any { it.verified }) track.artistCredits
                    else CanonicalArtistIdentity.mergeTrackArtistCredits(track.artistCredits, fallbackCredits)
                if (fallbackArtistText.isNotBlank() && YouTubeExploreParser.isUnknownArtist(track.artist)) {
                    track.copy(
                        coverUrl = resolvedCover,
                        artist = fallbackArtistText,
                        primaryArtists = track.primaryArtists.ifEmpty { fallbackPrimary },
                        artistCredits = mergedCredits
                    )
                } else if (resolvedCover != track.coverUrl || mergedCredits != track.artistCredits) {
                    track.copy(coverUrl = resolvedCover, artistCredits = mergedCredits)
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
