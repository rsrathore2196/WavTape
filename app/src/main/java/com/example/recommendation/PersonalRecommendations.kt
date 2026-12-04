package com.example.recommendation

import android.content.Context
import android.os.SystemClock
import android.util.LruCache
import com.example.assistant.AiRecommendationAdapter
import com.example.assistant.AiShelf
import com.example.assistant.verifiedAiCandidates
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
import com.example.data.remote.hasYouTubeAlbumCredits
import com.example.data.remote.isYouTubeCatalogueSong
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
    if (state.usesAiRecommendations) {
        return "wavtape-ai|${state.assistant.revision}|${state.activeYouTube?.id.orEmpty()}"
    }
    val spotify = state.spotify?.connectionId.takeIf { state.recommendationProvider == RecommendationProvider.SPOTIFY }
    return "${state.activeYouTube?.id.orEmpty()}|${spotify.orEmpty()}"
}

internal fun isAiIdentity(key: String) = key.startsWith("wavtape-ai|")

internal data class PersonalHomePicks(val quickPicks: List<MusicTrack>, val forYou: List<MusicTrack>,
    val aiShelves: List<AiShelf> = emptyList(), val aiBackfill: List<MusicTrack> = emptyList()) {
    val aiOrder get() = aiShelves.flatMap(AiShelf::tracks)
}

internal class PersonalRecommendations private constructor(context: Context) {
    private val store = ConnectionStore.get(context)
    private val ai by lazy { AiRecommendationAdapter(context, store) }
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
        force: Boolean = false, liveTrack: MusicTrack? = null, fetchAi: Boolean = true,
        onFamiliar: (PersonalHomePicks) -> Unit = {}): PersonalHomePicks = withContext(AppDispatchers.Io) {
        val key = identity()
        val region = HomeCacheIdentity.region(profile)
        val language = AppLanguage.catalogTag
        if (isAiIdentity(key)) {
            val preferences = com.example.assistant.AssistantMusicPreferences.from(profile, language)
            val skips = ai.skipIds()
            val seed = liveTrack?.takeIf { hasYouTubeAlbumCredits(it) && HomeRecommendationPolicy.verified(it) }
            val rankedNative = verifiedAiCandidates(
                rankFamiliarSongs(native, listOfNotNull(seed) + recent, favorites, emptyList(), nativeLimit = 80)
                    .filterNot { it.id in skips }, native.mapTo(hashSetOf(), MusicTrack::id))
            val familiar = assemblePersonalHome(rankedNative, emptyList(), rankedNative).copy(aiBackfill = rankedNative)
            onFamiliar(familiar)
            val shelves = ai.home(preferences, seed, fetchMissing = fetchAi)
            if (identity() != key || AppLanguage.catalogTag != language) return@withContext PersonalHomePicks(emptyList(), emptyList())
            val ranked = HomeRecommendationPolicy.originals(shelves.flatMap(AiShelf::tracks))
            if (ranked.isEmpty()) return@withContext familiar
            val heard = HomeRecommendationPolicy.Recordings().apply { (recent + favorites).forEach(::add) }
            val discovered = ranked.filterNot(heard::contains)
            val result = PersonalHomePicks(HomeRecommendationPolicy.diversify(ranked, 20),
                HomeRecommendationPolicy.diversify(discovered.ifEmpty { ranked }, 15), shelves, aiBackfill = rankedNative)
            homeCache.put(homeKey(key, profile), cached(result, 10 * 60_000L))
            return@withContext result
        }
        val signals = if (store.state.value.activeYouTube != null) taste(region, language, force) else emptyList()
        val evidence = (signals + native).associateBy(MusicTrack::id)
        fun qualified(tracks: List<MusicTrack>) = tracks.mapNotNull { track ->
            val video = YouTubeAudioStreamService.videoIdFromReference(track.id, track.audioUrl)
            if (video == null) track else evidence["yt_$video"] ?: track.takeIf(::hasYouTubeAlbumCredits)
        }
        val local = qualified(recent)
        val liked = qualified(favorites)
        suspend fun discoveries(tastes: List<MusicTrack>): List<MusicTrack> = withContext(AppDispatchers.CpuBounded) {
            if (tastes.isEmpty()) emptyList() else {
                val listened = HomeRecommendationPolicy.Recordings()
                tastes.forEach(listened::add)
                native.filterNot(listened::contains)
            }
        }
        if (key == identity() && language == AppLanguage.catalogTag) {
            val initialDiscoveries = discoveries(local + liked + signals)
            onFamiliar(withContext(AppDispatchers.CpuBounded) {
                assemblePersonalHome(rankFamiliarSongs(native, local, liked, signals), emptyList(), initialDiscoveries)
            })
        }
        val knownVideos = (local + liked).mapNotNull { YouTubeAudioStreamService.videoIdFromReference(it.id, it.audioUrl) }.toSet()
        val unresolved = withContext(AppDispatchers.CpuBounded) {
            HomeRecommendationPolicy.originals(recent + favorites).filter { track ->
                YouTubeAudioStreamService.videoIdFromReference(track.id, track.audioUrl)?.let { it !in knownVideos } == true
            }.take(3)
        }
        val confirmed = coroutineScope {
            unresolved.map { track -> async {
                val matchKey = "history|${HomeRecommendationPolicy.seedKey(track)}|${track.album}|${track.durationMs}|$region|$language"
                rememberedMatch(matchKey, track, region, language)
            } }.awaitAll().filterNotNull()
        }
        val tastes = HomeRecommendationPolicy.interleave(listOf(local + confirmed, signals, liked))
        val familiar = withContext(AppDispatchers.CpuBounded) { rankFamiliarSongs(native, local + confirmed, liked, signals) }
        val profileDiscoveries = discoveries(tastes)
        val spotifyConnection = store.state.value.let { state ->
            state.spotify?.takeIf { state.recommendationProvider == RecommendationProvider.SPOTIFY }
        }
        val seeds = withContext(AppDispatchers.CpuBounded) {
            HomeRecommendationPolicy.originals(tastes + familiar)
                .distinctBy { HomeRecommendationPolicy.artists(it).firstOrNull() }
                .take(if (spotifyConnection != null) 1 else 2)
        }
        // Renew an expired browser session after publishing familiar songs, before
        // starting the much shorter recommendation and matching budget.
        val spotifyReady = if (spotifyConnection == null || seeds.isEmpty()) false else
            withTimeoutOrNull(45_000L) {
                recoverMetadata { spotify.prepareSession(spotifyConnection.connectionId); true }
            } == true
        val related = HomeRecommendationPolicy.interleave(coroutineScope {
            seeds.map { seed ->
                async {
                    // Optional enrichment cannot delay publishing the native or cached rows.
                    withTimeoutOrNull(14_000L) {
                        related(seed, emptySet(), 20, profile, allowSpotify = spotifyReady) {
                            val video = videoIdFromVerifiedRecommendation(seed, region, language)
                                ?: return@related emptyList()
                            DiscoveryRequestCoordinator.network {
                                YouTubeMusicApiService.getRadioRecommendations(video, 20, region, catalogueOnly = true)
                            }
                        }
                    }.orEmpty()
                }
            }.awaitAll()
        })
        if (key != identity() || language != AppLanguage.catalogTag) return@withContext PersonalHomePicks(emptyList(), emptyList())
        withContext(AppDispatchers.CpuBounded) { assemblePersonalHome(familiar, related, profileDiscoveries) }.also {
            if (key == identity() && language == AppLanguage.catalogTag)
                homeCache.put(homeKey(key, profile), cached(it, 10 * 60_000L))
        }
    }

    suspend fun related(seed: MusicTrack, excluded: Set<String>, limit: Int, profile: UserProfile, allowSpotify: Boolean = true,
        youtube: suspend () -> List<MusicTrack>): List<MusicTrack> {
        if (limit <= 0) return emptyList()
        val region = HomeCacheIdentity.region(profile)
        val before = store.state.value
        val identity = recommendationIdentity(before)
        val connection = before.spotify.takeIf { allowSpotify && before.recommendationProvider == RecommendationProvider.SPOTIFY }
        val seedIdentity = HomeRecommendationPolicy.Recordings().apply { add(seed) }
        fun eligible(track: MusicTrack) = track.id !in excluded && track.id != seed.id && !seedIdentity.contains(track)
        if (isAiIdentity(identity)) {
            return coroutineScope {
                val skips = ai.skipIds()
                val native = async { recoverMetadata(youtube).orEmpty().filter { eligible(it) && it.id !in skips } }
                val preferences = com.example.assistant.AssistantMusicPreferences.from(profile, AppLanguage.catalogTag)
                val recommended = ai.radio(seed, excluded, limit, preferences).filter(::eligible)
                if (identity != identity()) {
                    native.cancel()
                    return@coroutineScope emptyList()
                }
                if (recommended.size >= limit) {
                    native.cancel()
                    return@coroutineScope recommended.take(limit)
                }
                val fallback = native.await()
                if (identity != identity()) emptyList() else HomeRecommendationPolicy.originals(recommended + fallback).take(limit)
            }
        }
        val found = connection?.let { session ->
            recoverMetadata { spotifyMatches(session.connectionId, seed, region, limit) }
        }.orEmpty().filter(::eligible)
        if (identity != identity()) return emptyList()
        if (found.size >= limit) return found.take(limit)
        val fallback = if (found.isEmpty()) recoverMetadata(youtube).orEmpty()
            else withTimeoutOrNull(3_000L) { recoverMetadata(youtube) }.orEmpty()
        if (identity != identity()) return emptyList()
        return HomeRecommendationPolicy.originals(found + fallback.filter(::eligible)).take(limit)
    }

    suspend fun moodStarter(mood: MoodRadio, profile: UserProfile): List<MusicTrack> = withContext(AppDispatchers.Io) {
        val identity = identity()
        if (!isAiIdentity(identity)) return@withContext emptyList()
        val language = AppLanguage.catalogTag
        val tracks = ai.moodStarter(mood, com.example.assistant.AssistantMusicPreferences.from(profile, language))
        if (identity == identity() && language == AppLanguage.catalogTag) tracks else emptyList()
    }

    suspend fun warmMoodStarters(moods: List<MoodRadio>, profile: UserProfile, fetchMissing: Boolean,
        onProgress: suspend (Map<MoodRadio, List<String>>) -> Unit) = withContext(AppDispatchers.Io) {
        val identity = identity()
        if (!isAiIdentity(identity)) return@withContext emptyMap()
        val language = AppLanguage.catalogTag
        val preferences = com.example.assistant.AssistantMusicPreferences.from(profile, language)
        fun current() = identity == identity() && language == AppLanguage.catalogTag
        val artwork = if (fetchMissing) DiscoveryRequestCoordinator.withPriority(
            kotlinx.coroutines.flow.MutableStateFlow(false), awaitFrameQuiet = false
        ) {
            ai.warmMoodStarters(moods, preferences, fetchMissing = true) { if (current()) onProgress(it) }
        } else ai.warmMoodStarters(moods, preferences, fetchMissing = false, onProgress = onProgress)
        if (current()) artwork else emptyMap()
    }

    suspend fun moodRadio(mood: MoodRadio, queued: List<MusicTrack>, excluded: Set<String>, limit: Int,
        profile: UserProfile): List<MusicTrack> = withContext(AppDispatchers.Io) {
        val identity = identity()
        if (!isAiIdentity(identity)) return@withContext emptyList()
        val language = AppLanguage.catalogTag
        val preferences = com.example.assistant.AssistantMusicPreferences.from(profile, language)
        val tracks = ai.moodRadio(mood, queued, excluded, limit, preferences)
        if (identity == identity() && language == AppLanguage.catalogTag) tracks else emptyList()
    }

    suspend fun clearAssistantRecommendations() {
        ai.clear()
        homeCache.snapshot().keys.filter(::isAiIdentity).forEach(homeCache::remove)
    }

    private suspend fun spotifyMatches(connection: String, seed: MusicTrack, region: String, limit: Int): List<MusicTrack> {
        val language = AppLanguage.catalogTag
        val cacheKey = "$connection|${HomeRecommendationPolicy.seedKey(seed)}|$region|$language|$limit"
        radioCache.get(cacheKey)?.takeIf { it.current() }?.let { return it.value }
        // Small waves allow the prefix to become useful without fanning out all searches.
        val matched = mutableListOf<MusicTrack>()
        withTimeoutOrNull(9_000L) {
            val candidates = spotify.related(connection, seed, 24)
            for (wave in candidates.chunked(2)) {
                matched += coroutineScope { wave.map { candidate -> async {
                    rememberedMatch("spotify|${candidate.id}|$region|$language", candidate, region, language)
                } }.awaitAll().filterNotNull() }
                if (matched.distinctBy(MusicTrack::id).size >= limit.coerceIn(1, 24)) break
            }
        }
        return HomeRecommendationPolicy.originals(matched).filter(HomeRecommendationPolicy::verified).also { result ->
            radioCache.put(cacheKey, cached(result, if (result.isEmpty()) 60_000L else 10 * 60_000L))
        }
    }

    private suspend fun rememberedMatch(key: String, track: MusicTrack, region: String, language: String): MusicTrack? {
        matches.get(key)?.takeIf { it.current() }?.let { return it.value }
        return recoverMetadata {
            val found = matchSlots.withPermit { matchYouTubeRecording(track, region, language) }
            matches.put(key, cached(found, if (found == null) 60_000L else 30 * 60_000L))
            found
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
    val primary = track.primaryArtists.firstOrNull() ?: track.artist
    val page = YouTubeMusicApiService.searchSongsPage("${track.fullTitle} $primary", useInnerTubeX = true,
        countryCode = region, languageCode = language, transportTimeoutMs = 3_000L)
    return strictRecommendationMatch(track, page.tracks.filter { it.id in page.catalogueSongIds })
}

private suspend fun videoIdFromVerifiedRecommendation(track: MusicTrack,
    region: String, language: String): String? =
    YouTubeAudioStreamService.videoIdFromReference(track.id, track.audioUrl)
        ?: recoverMetadata { matchYouTubeRecording(track, region, language) }?.id?.removePrefix("yt_")

internal suspend fun <T> recoverMetadata(block: suspend () -> T): T? = try { block() }
catch (cancelled: CancellationException) { throw cancelled }
catch (_: Exception) { null }

internal fun parseTasteTracks(root: JSONObject, playlist: Boolean): List<MusicTrack> {
    fun normalize(track: MusicTrack): MusicTrack =
        if (track.album == "YouTube Playlist") track.copy(album = "Unknown") else track
    if (playlist) return connectedYouTubePage(root) { row, track -> row != null && isYouTubeCatalogueSong(row, track) }
        .tracks.map(::normalize).filter(HomeRecommendationPolicy::verified)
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
                    if (row == null || !row.optBoolean("isPlayable", true) ||
                        row.optString("musicItemRendererDisplayPolicy") == "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT") return
                    YouTubeMusicApiService.parseAnyRenderer(node)?.takeIf { isYouTubeCatalogueSong(row, it) }
                        ?.let(::normalize)?.takeIf(HomeRecommendationPolicy::verified)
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

internal fun rankFamiliarSongs(native: List<MusicTrack>, recent: List<MusicTrack>, liked: List<MusicTrack>,
    account: List<MusicTrack>, nativeLimit: Int = 40): List<MusicTrack> {
    val affinity = mutableMapOf<String, Int>()
    listOf(recent to 10, liked to 7, account to 6).forEach { (tracks, weight) ->
        tracks.take(20).forEachIndexed { index, track ->
            HomeRecommendationPolicy.artists(track).forEach { affinity.merge(it, weight * (20 - index), Int::plus) }
        }
    }
    val candidates = HomeRecommendationPolicy.interleave(listOf(native.take(nativeLimit), recent.take(20), liked.take(20), account))
    return HomeRecommendationPolicy.originals(candidates)
        .filter(HomeRecommendationPolicy::verified)
        .mapIndexed { position, track ->
            val taste = HomeRecommendationPolicy.artists(track).maxOfOrNull { affinity[it] ?: 0 } ?: 0
            track to (taste.coerceAtMost(700) / 20 - position)
        }
        .sortedByDescending { it.second }.map { it.first }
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
