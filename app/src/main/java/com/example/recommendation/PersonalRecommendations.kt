package com.example.recommendation

import android.content.Context
import android.os.SystemClock
import android.util.LruCache
import com.example.connections.ConnectionState
import com.example.connections.ConnectionStore
import com.example.connections.RecommendationProvider
import com.example.connections.SpotifyRecommendations
import com.example.connections.connectedYouTubePage
import com.example.connections.strictRecommendationMatch
import com.example.data.cache.HomeCacheIdentity
import com.example.data.local.AppLanguage
import com.example.data.local.UserProfile
import com.example.data.model.MusicTrack
import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.remote.YouTubeMusicApiService
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal fun recommendationIdentity(state: ConnectionState): String {
    val spotify = state.spotify?.connectionId.takeIf { state.recommendationProvider == RecommendationProvider.SPOTIFY }
    return "${state.activeYouTube?.id.orEmpty()}|${spotify.orEmpty()}"
}

internal data class PersonalHomePicks(val quickPicks: List<MusicTrack>, val forYou: List<MusicTrack>)

internal class PersonalRecommendations private constructor(context: Context) {
    private val store = ConnectionStore.get(context)
    private val spotify by lazy { SpotifyRecommendations(context) }
    private val tasteLock = Mutex()
    private val tasteCache = LruCache<String, Cached<List<MusicTrack>>>(6)
    private val radioCache = LruCache<String, Cached<List<MusicTrack>>>(32)
    private val matches = LruCache<String, Cached<MusicTrack?>>(128)
    private val homeCache = LruCache<String, Cached<PersonalHomePicks>>(4)
    private val matchSlots = Semaphore(2)
    private data class Cached<T>(val value: T, val expires: Long) {
        fun current() = expires > SystemClock.elapsedRealtime()
    }
    private fun <T> cached(value: T, duration: Long) = Cached(value, SystemClock.elapsedRealtime() + duration)

    val changes = store.state.map(::recommendationIdentity).distinctUntilChanged()
    fun identity() = recommendationIdentity(store.state.value)
    private fun homeKey(identity: String, profile: UserProfile) =
        "$identity|${HomeCacheIdentity.region(profile)}|${AppLanguage.catalogTag}|${profile.languages.joinToString(",")}"
    fun cachedQuickPicks(profile: UserProfile): List<MusicTrack> =
        homeCache.get(homeKey(identity(), profile))?.takeIf { it.current() }?.value?.quickPicks.orEmpty()

    suspend fun home(profile: UserProfile, native: List<MusicTrack>, recent: List<MusicTrack>, favorites: List<MusicTrack>,
        force: Boolean = false, onFamiliar: (PersonalHomePicks) -> Unit = {}): PersonalHomePicks = withContext(AppDispatchers.Io) {
        val key = identity()
        val region = HomeCacheIdentity.region(profile)
        val language = AppLanguage.catalogTag
        val signals = if (store.state.value.activeYouTube != null) taste(region, language, force) else emptyList()
        val familiar = HomeRecommendationPolicy.interleave(listOf(native.take(40), recent.take(20), favorites.take(20), signals))
        val profileDiscoveries = if (store.state.value.activeYouTube == null) emptyList() else withContext(AppDispatchers.CpuBounded) {
            val listened = HomeRecommendationPolicy.Recordings()
            (recent + favorites + signals).forEach(listened::add)
            native.filterNot(listened::contains)
        }
        if (key == identity() && language == AppLanguage.catalogTag) {
            onFamiliar(withContext(AppDispatchers.CpuBounded) { assemblePersonalHome(familiar, emptyList(), profileDiscoveries) })
        }
        val seeds = HomeRecommendationPolicy.originals(recent + signals + favorites + native)
            .filter { it.title.isNotBlank() && it.artist.isNotBlank() }
            .distinctBy { HomeRecommendationPolicy.artists(it).firstOrNull() }
            .take(if (store.state.value.recommendationProvider == RecommendationProvider.SPOTIFY) 1 else 2)
        val related = HomeRecommendationPolicy.interleave(seeds.map { seed ->
            // Optional enrichment cannot delay publishing the native or cached rows.
            withTimeoutOrNull(7_000L) {
                related(seed, emptySet(), 20, region) {
                    val video = YouTubeMusicApiService.resolveSeedVideoId(seed) ?: return@related emptyList()
                    DiscoveryRequestCoordinator.network { YouTubeMusicApiService.getRadioRecommendations(video, 20, region) }
                }
            }.orEmpty()
        })
        if (key != identity() || language != AppLanguage.catalogTag) return@withContext PersonalHomePicks(emptyList(), emptyList())
        withContext(AppDispatchers.CpuBounded) { assemblePersonalHome(familiar, related, profileDiscoveries) }.also {
            if (key == identity() && language == AppLanguage.catalogTag)
                homeCache.put(homeKey(key, profile), cached(it, 10 * 60_000L))
        }
    }

    suspend fun related(seed: MusicTrack, excluded: Set<String>, limit: Int, region: String,
        youtube: suspend () -> List<MusicTrack>): List<MusicTrack> {
        if (limit <= 0) return emptyList()
        val before = store.state.value
        val identity = recommendationIdentity(before)
        val connection = before.spotify.takeIf { before.recommendationProvider == RecommendationProvider.SPOTIFY }
        val seedIdentity = HomeRecommendationPolicy.Recordings().apply { add(seed) }
        fun eligible(track: MusicTrack) = track.id !in excluded && track.id != seed.id && !seedIdentity.contains(track)
        val found = connection?.let { session ->
            recoverMetadata { spotifyMatches(session.connectionId, seed, region, limit) }
        }.orEmpty().filter(::eligible)
        if (identity != identity()) return emptyList()
        if (found.size >= minOf(3, limit)) return found.take(limit)
        val fallback = recoverMetadata { youtube() }.orEmpty()
        if (identity != identity()) return emptyList()
        return HomeRecommendationPolicy.originals(found + fallback.filter(::eligible)).take(limit)
    }

    private suspend fun spotifyMatches(connection: String, seed: MusicTrack, region: String, limit: Int): List<MusicTrack> {
        val language = AppLanguage.catalogTag
        val cacheKey = "$connection|${HomeRecommendationPolicy.seedKey(seed)}|$region|$language|$limit"
        radioCache.get(cacheKey)?.takeIf { it.current() }?.let { return it.value }
        // Small waves allow the prefix to become useful without fanning out all searches.
        val matched = mutableListOf<MusicTrack>()
        withTimeoutOrNull(6_000L) {
            val candidates = spotify.related(connection, seed, 24)
            for (wave in candidates.chunked(2)) {
                matched += coroutineScope { wave.map { candidate -> async {
                    val key = "${candidate.id}|$region|$language"
                    val prior = matches.get(key)?.takeIf { it.current() }
                    if (prior != null) return@async prior.value
                    val found = matchSlots.withPermit { matchYouTubeRecording(candidate, region, language) }
                    matches.put(key, cached(found, if (found == null) 60_000L else 30 * 60_000L))
                    found
                } }.awaitAll().filterNotNull() }
                if (matched.size >= limit.coerceIn(3, 12)) break
            }
        }
        return HomeRecommendationPolicy.originals(matched).filter(HomeRecommendationPolicy::verified).also { result ->
            radioCache.put(cacheKey, cached(result, if (result.isEmpty()) 60_000L else 10 * 60_000L))
        }
    }

    private suspend fun taste(region: String, language: String, force: Boolean): List<MusicTrack> = tasteLock.withLock {
        val account = YouTubeAudioStreamService.discoveryAccountSession() ?: return@withLock emptyList()
        val identity = YouTubeAudioStreamService.accountIdentity(account)
        val key = "$identity|$region|$language"
        if (!force) tasteCache.get(key)?.takeIf { it.current() }?.let { return@withLock it.value }
        suspend fun read(browse: String): List<MusicTrack> = recoverMetadata {
            val body = DiscoveryRequestCoordinator.network {
                withTimeoutOrNull(4_000L) {
                    YouTubeAudioStreamService.connectedDiscoveryResponse(account, "browse", browse, countryCode = region, languageCode = language)
                }
            } ?: return@recoverMetadata emptyList()
            withContext(AppDispatchers.CpuBounded) { parseTasteTracks(JSONObject(body), browse == "VLLM") }
        }.orEmpty()
        val result = coroutineScope {
            val recent = async { read("FEmusic_history") }
            val likes = async { read("VLLM").ifEmpty { read("FEmusic_liked_videos") } }
            HomeRecommendationPolicy.interleave(listOf(recent.await(), likes.await()))
        }
        if (identity != YouTubeMusicApiService.discoveryAccountIdentity()) return@withLock emptyList()
        result.also { tasteCache.put(key, cached(it, if (it.isEmpty()) 60_000L else HomeRecommendationPolicy.CONTEXT_TTL)) }
    }

    companion object {
        @Volatile private var instance: PersonalRecommendations? = null
        fun get(context: Context): PersonalRecommendations = instance ?: synchronized(this) {
            instance ?: PersonalRecommendations(context.applicationContext).also { instance = it }
        }
    }
}

internal suspend fun matchYouTubeRecording(track: MusicTrack, region: String, language: String): MusicTrack? {
    val page = YouTubeMusicApiService.searchSongsPage("${track.fullTitle} ${track.artist}", useInnerTubeX = true,
        countryCode = region, languageCode = language, transportTimeoutMs = 3_000L)
    return strictRecommendationMatch(track, page.tracks.filter {
        YouTubeAudioStreamService.isVideoId(it.id.removePrefix("yt_")) && it.id.startsWith("yt_")
    })
}

internal suspend fun <T> recoverMetadata(block: suspend () -> T): T? = try { block() }
catch (cancelled: CancellationException) { throw cancelled }
catch (_: Exception) { null }

internal fun parseTasteTracks(root: JSONObject, playlist: Boolean): List<MusicTrack> {
    fun normalize(track: MusicTrack): MusicTrack =
        if (track.album == "YouTube Playlist") track.copy(album = "Unknown") else track
    if (playlist) return connectedYouTubePage(root).tracks.map(::normalize).filter(HomeRecommendationPolicy::verified)
        .distinctBy { it.id }.take(40)
    val tracks = linkedMapOf<String, MusicTrack>()
    var visited = 0
    fun visit(node: Any?, depth: Int) {
        if (depth > 24 || ++visited > 10_000 || tracks.size >= 40) return
        when (node) {
            is JSONObject -> {
                if (node.has("musicCarouselShelfRenderer") || node.has("musicDescriptionShelfRenderer")) return
                if (node.has("musicResponsiveListItemRenderer") || node.has("playlistVideoRenderer")) {
                    val row = node.optJSONObject("musicResponsiveListItemRenderer") ?: node.optJSONObject("playlistVideoRenderer")
                    if (row?.optBoolean("isPlayable", true) == false ||
                        row?.optString("musicItemRendererDisplayPolicy") == "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT") return
                    YouTubeMusicApiService.parseAnyRenderer(node)?.let(::normalize)?.takeIf(HomeRecommendationPolicy::verified)
                        ?.let { tracks.putIfAbsent(it.id, it) }
                    return
                }
                node.keys().forEach { visit(node.opt(it), depth + 1) }
            }
            is JSONArray -> for (i in 0 until node.length()) visit(node.opt(i), depth + 1)
        }
    }
    visit(root.opt("contents"), 0)
    return tracks.values.toList()
}

internal fun assemblePersonalHome(familiar: List<MusicTrack>, related: List<MusicTrack>,
    profileDiscoveries: List<MusicTrack> = emptyList()): PersonalHomePicks {
    val known = HomeRecommendationPolicy.Recordings()
    familiar.forEach(known::add)
    val newTracks = related.filter(HomeRecommendationPolicy::verified).filterNot(known::contains)
    val quick = HomeRecommendationPolicy.diversify(HomeRecommendationPolicy.interleave(
        listOf(familiar.filter(HomeRecommendationPolicy::verified), newTracks)), 20)
    return PersonalHomePicks(quick, HomeRecommendationPolicy.diversify(
        newTracks + profileDiscoveries.filter(HomeRecommendationPolicy::verified), 15))
}
