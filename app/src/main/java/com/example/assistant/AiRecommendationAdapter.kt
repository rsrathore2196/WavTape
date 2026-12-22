package com.example.assistant

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import android.util.LruCache
import com.example.connections.AssistantConnection
import com.example.connections.ConnectionStore
import com.example.data.cache.RecommendationTrackCodec
import com.example.data.local.ListeningEventEntity
import com.example.data.local.MusicDatabase
import com.example.data.model.MusicTrack
import com.example.data.remote.hasYouTubeAlbumCredits
import com.example.data.remote.YouTubeMusicApiService
import com.example.data.remote.YouTubePlayerArtworkResolver
import com.example.data.repository.CatalogNames
import com.example.performance.AppDispatchers
import com.example.recommendation.DiscoveryRequestCoordinator
import com.example.recommendation.HomeRecommendationPolicy
import com.example.recommendation.MoodRadio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal fun verifiedAiCandidates(tracks: List<MusicTrack>, evidence: Set<String> = emptySet()): List<MusicTrack> =
    HomeRecommendationPolicy.originals(tracks.filter { HomeRecommendationPolicy.verified(it) &&
        (it.id in evidence || hasYouTubeAlbumCredits(it)) }).take(80)

internal data class AiShelf(val title: String, val tracks: List<MusicTrack>)
internal data class AiShelfPlan(val title: String, val queries: List<CatalogueQuery>)

internal const val AI_HOME_TTL_MS = 5 * 60 * 60_000L
private const val AI_HOME_QUERY_COUNT = 16
private const val AI_HOME_POOL_SIZE = 32
internal const val AI_HOME_SHELF_SIZE = HomeRecommendationPolicy.MAX_SHELF_TRACKS
internal const val AI_RADIO_RETRY_MS = 20_000L
internal const val AI_RADIO_TTL_MS = 10 * 60_000L
internal const val MOOD_STARTER_RETRY_MS = 12_000L

internal data class AiRadioResult(val at: Long, val tracks: List<MusicTrack>) {
    fun shouldRefresh(now: Long, eligibleCount: Int, requested: Int) =
        now - at >= AI_RADIO_TTL_MS || (eligibleCount < requested && now - at >= AI_RADIO_RETRY_MS)
}

internal data class MoodRadioCacheEntry(val at: Long, val tracks: List<MusicTrack>, val failedRefillAt: Long?)

internal fun rememberMoodCandidates(previous: MoodRadioCacheEntry?, fresh: List<MusicTrack>, now: Long,
    emptyRefill: Boolean): MoodRadioCacheEntry {
    val tracks = newMoodRadioRecordings(previous?.tracks.orEmpty() + fresh, emptyList(), emptySet()).takeLast(24)
    return MoodRadioCacheEntry(if (fresh.isEmpty()) previous?.at ?: now else now, tracks, now.takeIf { emptyRefill })
}

internal fun aiCatalogueBudget(remainingMs: Long) = (remainingMs - 400L).coerceIn(0L, 7_000L)

internal fun decodeAiShelfPlans(rows: JSONArray?): List<AiShelfPlan> =
    if (rows == null) emptyList() else (0 until minOf(rows.length(), 2)).mapNotNull { index ->
        val row = rows.optJSONObject(index) ?: return@mapNotNull null
        val title = assistantSearchTerm(row.opt("title") as? String ?: return@mapNotNull null, 56) ?: return@mapNotNull null
        val tracks = decodeCatalogueQueries(row.optJSONArray("tracks"), AI_HOME_QUERY_COUNT)
        if (tracks.isEmpty()) null else AiShelfPlan(title, tracks)
    }.distinctBy { CatalogNames.normalize(it.title) }

internal data class AiListeningTaste(val genres: List<String>, val fewerGenres: List<String>, val skipIds: Set<String>) {
    fun putHints(input: JSONObject) {
        input.put("genres_to_favor", JSONArray(genres))
        input.put("genres_to_use_less", JSONArray(fewerGenres))
    }
}

private val publicGenres = setOf("punjabi pop", "hip hop", "classical", "jazz", "blues", "rock", "metal",
    "reggae", "folk", "bollywood", "country", "r b", "electronic", "disco", "dance", "ambient", "lo fi", "pop",
    "indie", "soul", "instrumental", "synthwave", "house", "ghazal", "qawwali")

internal fun publicMusicGenre(tag: String) = CatalogNames.normalize(tag).takeIf { it in publicGenres }

/** Convert local listening events to non-identifying genres, keeping skipped recordings local. */
internal fun aiListeningTaste(events: List<ListeningEventEntity>): AiListeningTaste {
    val recent = events.take(48).distinctBy(ListeningEventEntity::trackId)
    fun genres(included: (ListeningEventEntity) -> Boolean): List<String> = recent.asSequence().filter(included)
        .mapNotNull { publicMusicGenre(it.genre) }
        .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(3)
    val preferred = genres { !it.skipped && HomeRecommendationPolicy.meaningful(it) }
    val avoided = genres { it.skipped }.filterNot(preferred::contains)
    return AiListeningTaste(preferred, avoided, recent.filter { it.skippedToAvoid() }.mapTo(hashSetOf()) { it.trackId })
}

private fun ListeningEventEntity.skippedToAvoid() = skipped && !completed && !liked

internal fun moodRadioInput(mood: MoodRadio, preferences: AssistantMusicPreferences, taste: AiListeningTaste,
    queued: List<MusicTrack>) = JSONObject().put("mood", mood.musicBrief).apply {
    preferences.putHints(this)
    taste.putHints(this)
    // Send only public catalogue references from this station so the next batch can avoid repeats.
    val known = queued.takeLast(12).filter(::publicAssistantRecording).map(::publicRecording)
    if (known.isNotEmpty()) put("already_in_station", JSONArray(known))
}

internal fun newMoodRadioRecordings(candidates: List<MusicTrack>, queued: List<MusicTrack>, excluded: Set<String>): List<MusicTrack> {
    val seen = HomeRecommendationPolicy.Recordings().apply { queued.forEach(::add) }
    return candidates.filter { it.id !in excluded && HomeRecommendationPolicy.verified(it) && seen.add(it) }
}

private val moodCoverWidth = Regex("(?:^|-)w([1-9]\\d*)(?=-|$)")
private val moodCoverHeight = Regex("(?:^|-)h([1-9]\\d*)(?=-|$)")

private fun moodCoverKey(url: String): String? {
    if (!YouTubePlayerArtworkResolver.validSongImageUrl(url)) return null
    val path = url.substringBefore('?').substringBefore('#')
    val rendition = path.substringAfterLast('/')
    val options = rendition.substringAfter('=', "")
    val width = moodCoverWidth.find(options)?.groupValues?.get(1)
    val height = moodCoverHeight.find(options)?.groupValues?.get(1)
    if (width != null && height != null && width != height) return null
    // Different thumbnail sizes of the same cover must not fill two slots.
    return path.substringBeforeLast('/', "") + "/" + rendition.substringBefore('=')
}

internal fun moodAlbumCoverUrls(tracks: List<MusicTrack>): List<String> {
    val seen = hashSetOf<String>()
    return tracks.asSequence().map(MusicTrack::coverUrl)
        .filter { url -> moodCoverKey(url)?.let(seen::add) == true }.take(3).toList()
}

internal fun moodArtworkStarters(candidates: List<MusicTrack>): List<MusicTrack> {
    val tracks = newMoodRadioRecordings(candidates, emptyList(), emptySet())
    val covers = moodAlbumCoverUrls(tracks).map { cover -> tracks.first { it.coverUrl == cover } }
    return (covers + tracks).distinctBy(MusicTrack::id).take(3)
}

private class AiHomeShelfCache(context: Context) {
    private val folder = File(context.noBackupFilesDir, "assistant_home_shelves")
    private val lock = Mutex()
    private fun file(key: String) = AtomicFile(File(folder, "$key.json"))

    suspend fun read(key: String): List<AiShelf> = lock.withLock {
        withContext(AppDispatchers.Io) {
            try {
                val file = file(key)
                if (file.baseFile.length() > 128 * 1024L) return@withContext emptyList()
                val root = JSONObject(String(file.readFully(), Charsets.UTF_8))
                val age = System.currentTimeMillis() - root.getLong("savedAt")
                if (root.optString("key") != key || age !in 0 until AI_HOME_TTL_MS) return@withContext emptyList()
                val shelves = root.getJSONArray("shelves")
                (0 until minOf(shelves.length(), 2)).mapNotNull { index ->
                    val row = shelves.optJSONObject(index) ?: return@mapNotNull null
                    val title = assistantSearchTerm(row.optString("title"), 56) ?: return@mapNotNull null
                    val tracks = RecommendationTrackCodec.decode(row.getJSONArray("tracks"), AI_HOME_POOL_SIZE)
                        .filter(HomeRecommendationPolicy::verified)
                    if (tracks.size < AI_HOME_SHELF_SIZE) null else AiShelf(title, tracks)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { emptyList() }
        }
    }

    suspend fun save(key: String, shelves: List<AiShelf>, stillCurrent: () -> Boolean) = lock.withLock {
        withContext(AppDispatchers.Io) {
            if (!stillCurrent()) return@withContext
            val rows = shelves.map { JSONObject().put("title", it.title)
                .put("tracks", RecommendationTrackCodec.encodeArray(it.tracks)) }
            val data = JSONObject().put("key", key).put("savedAt", System.currentTimeMillis()).put("shelves", JSONArray(rows))
            try {
                val file = file(key)
                val output = file.startWrite()
                try {
                    output.write(data.toString().toByteArray(Charsets.UTF_8))
                    file.finishWrite(output)
                    folder.listFiles().orEmpty().filter { it.extension == "json" }
                        .sortedByDescending(File::lastModified).drop(4).forEach { AtomicFile(it).delete() }
                } catch (exception: Exception) {
                    file.failWrite(output)
                    throw exception
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Resolved shelves still work in memory for this refresh. */ }
        }
    }

    suspend fun clear() = lock.withLock { withContext(AppDispatchers.Io) { folder.deleteRecursively() } }
}

internal class AiRecommendationAdapter(context: Context, private val store: ConnectionStore) {
    private val app = context.applicationContext
    private val homeCache = AiHomeShelfCache(app)
    private val moodStarters = AiMoodStarterCache(File(app.cacheDir, "assistant_mood_starters"))
    private val homeSlot = Mutex()
    private val radioSlot = Mutex()
    private val moodSlots = MoodRadio.entries.associateWith { Mutex() }
    private val moodWarmSlot = Mutex()
    private val warmAttempts = LruCache<String, Long>(36)
    private val recentSlot = Mutex()
    @Volatile private var taste: Pair<Long, AiListeningTaste>? = null
    @Volatile private var lastHomeAttempt: Pair<String, Long>? = null
    private val radioCache = LruCache<String, AiRadioResult>(24)
    private val moodCache = LruCache<String, MoodRadioCacheEntry>(12)

    private fun isCurrent(snapshot: AssistantConnection): Boolean = store.state.value.let {
        it.usesAiRecommendations && it.assistant.revision == snapshot.revision
    }

    private suspend fun readTaste(): AiListeningTaste = recentSlot.withLock {
        val now = SystemClock.elapsedRealtime()
        taste?.takeIf { now - it.first < 15_000 }?.let { return@withLock it.second }
        val events = try {
            withContext(AppDispatchers.Database) { MusicDatabase.getDatabase(app).listeningEventDao().getActualPlays(48) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withLock AiListeningTaste(emptyList(), emptyList(), emptySet())
        }
        aiListeningTaste(events).also { taste = now to it }
    }

    suspend fun skipIds(): Set<String> = readTaste().skipIds

    private fun nowPlaying(track: MusicTrack?) = track?.takeIf(::publicAssistantRecording)?.let(::publicRecording)

    private fun recommendationInput(taste: AiListeningTaste, seed: MusicTrack?, preferences: AssistantMusicPreferences): JSONObject = JSONObject()
            .put("mood", "varied and discovering related music")
            .apply {
                preferences.putHints(this)
                nowPlaying(seed)?.let { put("reference_recording", it) }
                taste.putHints(this)
            }

    suspend fun home(preferences: AssistantMusicPreferences, seed: MusicTrack?, fetchMissing: Boolean): List<AiShelf> {
        val connection = store.state.value.assistant
        if (!isCurrent(connection)) return emptyList()
        return recover(connection) {
            val taste = readTaste()
            val key = ConnectionStore.digest("v4|${connection.revision}|${preferences.cacheKey}")
            fun withoutSkips(shelves: List<AiShelf>) = shelves.mapNotNull { shelf ->
                val tracks = shelf.tracks.filterNot { it.id in taste.skipIds }
                shelf.copy(tracks = tracks).takeIf { tracks.isNotEmpty() }
            }
            val cached = withoutSkips(homeCache.read(key))
            if (cached.isNotEmpty() && cached.all { it.tracks.size >= AI_HOME_SHELF_SIZE } && isCurrent(connection)) return@recover cached
            if (!fetchMissing || GeminiAssistant.isCoolingDown(connection) || !homeSlot.tryLock()) return@recover cached
            try {
                val now = SystemClock.elapsedRealtime()
                if (lastHomeAttempt?.let { it.first == key && now - it.second < 60_000 } == true) return@recover cached
                val timeout = GeminiTask.RECOMMENDATION.deadlineMs + 19_000L
                val fresh = currentRequest(connection, timeout) {
                    val result = GeminiAssistant.structured(connection,
                        "Design two distinct themed music shelves. Give each a short title and $AI_HOME_QUERY_COUNT exact " +
                            "song and performing artist pairs. Use distinct real public recordings across both shelves, " +
                            "including their catalogue titles. Reflect the preferred music languages when provided.",
                        recommendationInput(taste, seed, preferences),
                        jsonObject("shelves" to jsonArray(jsonObject("title" to jsonString(),
                            "tracks" to jsonArray(catalogueQuerySchema(), AI_HOME_QUERY_COUNT)), 2)))
                    val plans = decodeAiShelfPlans(result.optJSONArray("shelves"))
                    val budget = (now + timeout - SystemClock.elapsedRealtime() - 7_000L).coerceIn(0L, 12_000L)
                    val matches = AssistantCatalogue.homeRecommendations(plans.map(AiShelfPlan::queries),
                        preferences.region, preferences.catalogueLanguage, budget)
                    val shelves = coroutineScope {
                        plans.zip(matches).map { (plan, tracks) -> async {
                            val exact = tracks.filterNot { it.id in taste.skipIds }
                            val related = if (exact.size < AI_HOME_SHELF_SIZE + 4) exact.firstOrNull()?.let { anchor ->
                                withTimeoutOrNull(6_000L) {
                                    recover(connection) {
                                        DiscoveryRequestCoordinator.network {
                                            YouTubeMusicApiService.getRadioRecommendations(anchor.id.removePrefix("yt_"),
                                                AI_HOME_POOL_SIZE, preferences.region, catalogueOnly = true)
                                        }
                                    }
                                }
                            }.orEmpty() else emptyList()
                            AiShelf(plan.title, HomeRecommendationPolicy.originals(exact + related.filter { track ->
                                HomeRecommendationPolicy.verified(track) && track.id !in taste.skipIds
                            }).take(AI_HOME_POOL_SIZE))
                        } }.awaitAll()
                    }
                    val usable = withoutSkips(shelves)
                    if (usable.isNotEmpty() && usable.size == plans.size && usable.all { it.tracks.size >= AI_HOME_SHELF_SIZE }) {
                        homeCache.save(key, usable) { isCurrent(connection) }
                    }
                    usable
                }.orEmpty()
                lastHomeAttempt = key to SystemClock.elapsedRealtime()
                fresh.ifEmpty { cached }
            } catch (failure: AssistantApiException) {
                lastHomeAttempt = key to SystemClock.elapsedRealtime()
                throw failure
            } finally { homeSlot.unlock() }
        }
    }

    suspend fun radio(seed: MusicTrack, excluded: Set<String>, limit: Int, preferences: AssistantMusicPreferences): List<MusicTrack> {
        val connection = store.state.value.assistant
        if (!isCurrent(connection)) return emptyList()
        return recover(connection) {
            val taste = readTaste()
            val avoid = excluded + taste.skipIds + seed.id
            val seen = HomeRecommendationPolicy.Recordings().apply { add(seed) }
            fun eligible(found: List<MusicTrack>) = found.filterNot { it.id in avoid || seen.contains(it) }.take(limit)
            val key = "${connection.revision}|${preferences.cacheKey}|${seed.id}"
            val now = SystemClock.elapsedRealtime()
            val previous = radioCache.get(key)?.takeIf { now - it.at < AI_RADIO_TTL_MS }
            val available = eligible(previous?.tracks.orEmpty())
            if (previous?.shouldRefresh(now, available.size, limit) == false || GeminiAssistant.isCoolingDown(connection)) return@recover available
            if (!radioSlot.tryLock()) return@recover available
            try {
                radioCache.put(key, AiRadioResult(now, previous?.tracks.orEmpty()))
                val fresh = recover(connection) {
                    val timeout = GeminiTask.QUICK_RECOMMENDATION.deadlineMs + 7_500L
                    currentRequest(connection, timeout) {
                        val count = (limit + 3).coerceIn(4, 12)
                        val response = GeminiAssistant.structured(connection,
                            "Recommend up to $count distinct real public tracks in next-play order. Return exact titles " +
                                "and their performing artists. Reflect the preferred music languages when provided and omit the reference recording.",
                            recommendationInput(taste, seed, preferences),
                            jsonObject("tracks" to jsonArray(catalogueQuerySchema(), count)), GeminiTask.QUICK_RECOMMENDATION)
                        AssistantCatalogue.recommendations(decodeCatalogueQueries(response.optJSONArray("tracks"), count),
                            preferences.region, preferences.catalogueLanguage,
                            searchBudgetMs = aiCatalogueBudget(now + timeout - SystemClock.elapsedRealtime()))
                    }.orEmpty()
                }
                if (!isCurrent(connection)) return@recover emptyList()
                val merged = HomeRecommendationPolicy.originals(previous?.tracks.orEmpty() + fresh).takeLast(24)
                radioCache.put(key, AiRadioResult(SystemClock.elapsedRealtime(), merged))
                eligible(merged)
            } finally { radioSlot.unlock() }
        }
    }

    private fun moodScope(connection: AssistantConnection, preferences: AssistantMusicPreferences) =
        "${connection.revision}|${preferences.cacheKey}"

    suspend fun moodStarter(mood: MoodRadio, preferences: AssistantMusicPreferences): List<MusicTrack> {
        val connection = store.state.value.assistant
        if (!isCurrent(connection)) return emptyList()
        return recover(connection) {
            val scope = moodScope(connection, preferences)
            val skips = taste?.second?.skipIds.orEmpty()
            val recent = moodCache.get("$scope|${mood.name}")
                ?.takeIf { SystemClock.elapsedRealtime() - it.at < AI_RADIO_TTL_MS }?.tracks.orEmpty()
            val warm = moodStarters.read(scope)[mood].orEmpty()
            val ready = newMoodRadioRecordings(warm + recent, emptyList(), skips).take(8)
            if (!isCurrent(connection)) return@recover emptyList()
            if (ready.isNotEmpty() || GeminiAssistant.isCoolingDown(connection)) return@recover ready
            val track = currentRequest(connection, GeminiTask.QUICK_RECOMMENDATION.deadlineMs + 8_000L) {
                val input = moodRadioInput(taste = taste?.second ?: AiListeningTaste(emptyList(), emptyList(), emptySet()),
                    mood = mood, preferences = preferences, queued = emptyList())
                val result = GeminiAssistant.structured(connection,
                    "Pick three well-known original songs that clearly fit this exact mood and preferred languages. " +
                        "Give exact recording titles and performing artists that can be found in the music catalogue.",
                    input, jsonObject("tracks" to jsonArray(catalogueQuerySchema(), 3)), GeminiTask.QUICK_RECOMMENDATION)
                DiscoveryRequestCoordinator.withPriority(MutableStateFlow(true), awaitFrameQuiet = false) {
                    AssistantCatalogue.firstRecommendation(decodeCatalogueQueries(result.optJSONArray("tracks"), 3),
                        preferences.region, preferences.catalogueLanguage, eligible = { it.id !in skips })
                }
            } ?: return@recover emptyList()
            if (!isCurrent(connection)) return@recover emptyList()
            val key = "$scope|${mood.name}"
            moodCache.put(key, rememberMoodCandidates(moodCache.get(key), listOf(track), SystemClock.elapsedRealtime(), false))
            listOf(track)
        }
    }

    /** Warm playable starters and collect the covers from the same verified mood picks. */
    suspend fun warmMoodStarters(moods: List<MoodRadio>, preferences: AssistantMusicPreferences,
        fetchMissing: Boolean, onProgress: suspend (Map<MoodRadio, List<String>>) -> Unit): Map<MoodRadio, List<String>> {
        val connection = store.state.value.assistant
        if (!isCurrent(connection)) return emptyMap()
        val requested = moods.distinct()
        val scope = moodScope(connection, preferences)
        suspend fun availableTracks(): Map<MoodRadio, List<MusicTrack>> {
            val cached = moodStarters.read(scope)
            val skips = taste?.second?.skipIds.orEmpty()
            return requested.associateWith { mood ->
                val recent = moodCache.get("$scope|${mood.name}")
                    ?.takeIf { SystemClock.elapsedRealtime() - it.at < AI_RADIO_TTL_MS }?.tracks.orEmpty()
                newMoodRadioRecordings(cached[mood].orEmpty() + recent, emptyList(), skips)
            }
        }
        if (fetchMissing) moodWarmSlot.withLock {
            if (!isCurrent(connection) || GeminiAssistant.isCoolingDown(connection)) return@withLock
            val available = availableTracks()
            val now = SystemClock.elapsedRealtime()
            val missing = requested.filter { mood ->
                moodAlbumCoverUrls(available.getValue(mood)).size < 3 &&
                    warmAttempts.get("$scope|${mood.name}")?.let { now - it < MOOD_STARTER_RETRY_MS } != true
            }
            var changed = false
            suspend fun remember(mood: MoodRadio, tracks: List<MusicTrack>) {
                if (moodStarters.remember(scope, mood, tracks) { isCurrent(connection) }) changed = true
            }
            try {
                coroutineScope {
                    // Generate the next set while the first set is being verified. Catalogue
                    // searches still use the existing discovery admission and its playback lane.
                    val plans = missing.chunked(6).map { batch ->
                        batch to async { moodStarterQueries(connection, preferences, batch, available) }
                    }
                    for ((batch, plan) in plans) {
                        val queries = plan.await().toMap()
                        val groups = batch.filter { queries[it].orEmpty().isNotEmpty() }
                        if (groups.isNotEmpty()) currentRequest(connection, 30_000L) {
                            val resolved = AssistantCatalogue.moodRecommendations(groups.map(queries::getValue),
                                groups.map(available::getValue), preferences.region, preferences.catalogueLanguage,
                                searchBudgetMs = 28_000L, eligible = { it.id !in taste?.second?.skipIds.orEmpty() },
                                onReady = { index, tracks ->
                                    val mood = groups[index]
                                    remember(mood, tracks)
                                    if (isCurrent(connection)) onProgress(mapOf(mood to moodAlbumCoverUrls(tracks)))
                                })
                            groups.zip(resolved).forEach { (mood, tracks) -> remember(mood, tracks) }
                        }
                        val completedAt = SystemClock.elapsedRealtime()
                        batch.forEach { warmAttempts.put("$scope|${it.name}", completedAt) }
                    }
                }
                val cached = moodStarters.read(scope)
                available.forEach { (mood, tracks) -> if (mood !in cached) remember(mood, tracks) }
            } finally {
                // Make warm tracks usable immediately and persist once, including on navigation away.
                if (changed) withContext(NonCancellable) { moodStarters.persist(scope) { isCurrent(connection) } }
            }
        }
        if (!isCurrent(connection)) return emptyMap()
        return availableTracks().mapValues { (_, tracks) -> moodAlbumCoverUrls(tracks) }
    }

    private suspend fun moodStarterQueries(connection: AssistantConnection, preferences: AssistantMusicPreferences,
        moods: List<MoodRadio>, available: Map<MoodRadio, List<MusicTrack>>): List<Pair<MoodRadio, List<CatalogueQuery>>> =
        recover(connection) {
            untilDisconnected(connection) {
                val input = JSONObject().put("moods", JSONArray(moods.map { mood ->
                    JSONObject().put("mood_id", mood.name).put("brief", mood.musicBrief)
                        .put("existing", JSONArray(available.getValue(mood).filter(::publicAssistantRecording)
                            .take(3).map(::publicRecording)))
                })).also(preferences::putHints)
                val answer = DiscoveryRequestCoordinator.network(timeoutMillis = null) {
                    GeminiAssistant.structured(connection,
                        "Choose five widely available original songs per mood, each from a different release with an album cover. " +
                            "Match the mood closely, avoid the existing picks and their albums, use the preferred music languages where suitable, " +
                            "and return the exact mood ID with recording titles and performing artists.",
                        input, jsonObject("starters" to jsonArray(jsonObject("mood_id" to jsonString(),
                            "tracks" to jsonArray(catalogueQuerySchema(), 5)), moods.size)),
                        task = GeminiTask.RECOMMENDATION, priority = GeminiPriority.BACKGROUND)
                }
                val rows = answer.optJSONArray("starters") ?: return@untilDisconnected emptyList()
                (0 until minOf(rows.length(), moods.size)).mapNotNull { index ->
                    val row = rows.optJSONObject(index) ?: return@mapNotNull null
                    val mood = MoodRadio.fromId(row.optString("mood_id"))?.takeIf(moods::contains) ?: return@mapNotNull null
                    mood to decodeCatalogueQueries(row.optJSONArray("tracks"), 5)
                }.distinctBy { it.first }
            }.orEmpty()
        }

    suspend fun moodRadio(mood: MoodRadio, queued: List<MusicTrack>, excluded: Set<String>, limit: Int,
        preferences: AssistantMusicPreferences): List<MusicTrack> {
        val connection = store.state.value.assistant
        if (limit <= 0 || !isCurrent(connection)) return emptyList()
        return recover(connection) {
            val taste = readTaste()
            val avoid = excluded + taste.skipIds + queued.map(MusicTrack::id)
            val key = "${moodScope(connection, preferences)}|${mood.name}"
            moodSlots.getValue(mood).withLock {
                if (!isCurrent(connection)) return@withLock emptyList()
                val now = SystemClock.elapsedRealtime()
                val previous = moodCache.get(key)?.takeIf { now - it.at < AI_RADIO_TTL_MS }
                val available = newMoodRadioRecordings(previous?.tracks.orEmpty(), queued, avoid)
                val coolingDown = queued.isNotEmpty() && previous?.failedRefillAt?.let { now - it < AI_RADIO_RETRY_MS } == true
                if (available.size >= limit || GeminiAssistant.isCoolingDown(connection) || coolingDown) {
                    return@withLock available.take(limit)
                }

                val fresh = recover(connection) {
                    val timeout = GeminiTask.RECOMMENDATION.deadlineMs + 7_500L
                    currentRequest(connection, timeout) {
                        val count = (limit - available.size + 5).coerceIn(6, 12)
                        val response = GeminiAssistant.structured(connection,
                            "Program a radio station for the requested mood. Choose up to $count distinct real tracks. " +
                                "Every track must clearly fit the mood, which takes precedence over genre preferences. " +
                                "Prefer the requested music languages when suitable. Exclude recordings already in the station. " +
                                "Choose standalone original recordings. Return exact recording titles and performing artists in playback order.",
                            moodRadioInput(mood, preferences, taste, queued + available),
                            jsonObject("tracks" to jsonArray(catalogueQuerySchema(), count)),
                            priority = if (queued.isEmpty()) GeminiPriority.FOREGROUND else GeminiPriority.BACKGROUND)
                        AssistantCatalogue.recommendations(decodeCatalogueQueries(response.optJSONArray("tracks"), count),
                            preferences.region, preferences.catalogueLanguage,
                            searchBudgetMs = aiCatalogueBudget(now + timeout - SystemClock.elapsedRealtime()))
                    }.orEmpty()
                }
                if (!isCurrent(connection)) return@withLock emptyList()
                val tracks = newMoodRadioRecordings(available + fresh, queued, avoid)
                moodCache.put(key, rememberMoodCandidates(previous, fresh, SystemClock.elapsedRealtime(),
                    emptyRefill = queued.isNotEmpty() && tracks.isEmpty()))
                tracks.take(limit)
            }
        }
    }

    suspend fun clear() {
        lastHomeAttempt = null
        radioCache.evictAll()
        moodCache.evictAll()
        warmAttempts.evictAll()
        withContext(AppDispatchers.Io) { moodStarters.clear() }
        homeCache.clear()
        recentSlot.withLock { taste = null }
    }

    private suspend fun <T> currentRequest(connection: AssistantConnection, timeout: Long, block: suspend () -> T): T? =
        withTimeoutOrNull(timeout) { untilDisconnected(connection, block) }

    private suspend fun <T> untilDisconnected(connection: AssistantConnection, block: suspend () -> T): T? =
        coroutineScope {
            val request = async { if (isCurrent(connection)) block() else null }
            val disconnected = async { store.state.first { !isCurrent(connection) } }
            try {
                select<T?> {
                    request.onAwait { it.takeIf { isCurrent(connection) } }
                    disconnected.onAwait { null }
                }
            } finally {
                request.cancel()
                disconnected.cancel()
            }
        }

    private suspend fun <T> recover(connection: AssistantConnection, block: suspend () -> List<T>): List<T> = try {
        block()
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (failure: AssistantApiException) {
        store.noteAssistantFailure(connection, failure)
        emptyList()
    } catch (_: Exception) { emptyList() }

}
