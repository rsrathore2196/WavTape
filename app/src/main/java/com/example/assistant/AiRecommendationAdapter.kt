package com.example.assistant

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import android.util.LruCache
import com.example.connections.AssistantConnection
import com.example.connections.ConnectionStore
import com.example.connections.RecommendationProvider
import com.example.data.cache.RecommendationTrackCodec
import com.example.data.local.ListeningEventEntity
import com.example.data.local.MusicDatabase
import com.example.data.model.MusicTrack
import com.example.data.remote.hasYouTubeAlbumCredits
import com.example.data.repository.CatalogNames
import com.example.performance.AppDispatchers
import com.example.recommendation.HomeRecommendationPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal object AssistantMood {
    data class Selection(val mood: MusicMood, val genre: String?, val expiresAt: Long)
    private val mutable = MutableStateFlow<Selection?>(null)
    val changes = mutable.asStateFlow()

    fun choose(mood: MusicMood, genre: String? = null) {
        mutable.value = Selection(mood, genre, SystemClock.elapsedRealtime() + 30 * 60_000)
    }

    fun current(): Selection? = mutable.value?.takeIf { it.expiresAt > SystemClock.elapsedRealtime() }
    fun clear() { mutable.value = null }
}

internal fun verifiedAiCandidates(tracks: List<MusicTrack>, evidence: Set<String> = emptySet()): List<MusicTrack> =
    HomeRecommendationPolicy.originals(tracks.filter { HomeRecommendationPolicy.verified(it) &&
        (it.id in evidence || hasYouTubeAlbumCredits(it)) }).take(48)

internal data class AiShelf(val title: String, val tracks: List<MusicTrack>)
internal data class AiShelfPlan(val title: String, val queries: List<CatalogueQuery>)

internal const val AI_HOME_TTL_MS = 5 * 60 * 60_000L

internal fun decodeAiShelfPlans(rows: JSONArray?): List<AiShelfPlan> =
    if (rows == null) emptyList() else (0 until minOf(rows.length(), 2)).mapNotNull { index ->
        val row = rows.optJSONObject(index) ?: return@mapNotNull null
        val title = assistantSearchTerm(row.opt("title") as? String ?: return@mapNotNull null, 56) ?: return@mapNotNull null
        val tracks = decodeCatalogueQueries(row.optJSONArray("tracks"), 8)
        if (tracks.isEmpty()) null else AiShelfPlan(title, tracks)
    }.distinctBy { CatalogNames.normalize(it.title) }

internal data class AiListeningTaste(val genres: List<String>, val fewerGenres: List<String>, val skipIds: Set<String>) {
    fun putHints(input: JSONObject) {
        input.put("genres_to_favor", JSONArray(genres))
        input.put("genres_to_use_less", JSONArray(fewerGenres))
    }
}

/** Convert local listening events to non-identifying genres, keeping skipped recordings local. */
internal fun aiListeningTaste(events: List<ListeningEventEntity>): AiListeningTaste {
    val recent = events.take(48).distinctBy(ListeningEventEntity::trackId)
    fun genres(included: (ListeningEventEntity) -> Boolean): List<String> = recent.asSequence().filter(included)
        .map { CatalogNames.normalize(it.genre) }.filter { it in publicGenres }
        .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(3)
    val preferred = genres { !it.skipped && HomeRecommendationPolicy.meaningful(it) }
    val avoided = genres { it.skipped }.filterNot(preferred::contains)
    return AiListeningTaste(preferred, avoided, recent.filter { it.skippedToAvoid() }.mapTo(hashSetOf()) { it.trackId })
}

private fun ListeningEventEntity.skippedToAvoid() = skipped && !completed && !liked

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
                    val tracks = RecommendationTrackCodec.decode(row.getJSONArray("tracks"), 8).filter(HomeRecommendationPolicy::verified)
                    if (tracks.size < 2) null else AiShelf(title, tracks)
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
    private val homeSlot = Mutex()
    private val radioSlot = Mutex()
    private val recentSlot = Mutex()
    private var taste: Pair<Long, AiListeningTaste>? = null
    private var lastHomeAttempt: Pair<String, Long>? = null
    @Volatile private var quotaUntil = 0L
    private data class RadioResult(val at: Long, val tracks: List<MusicTrack>)
    private val radioCache = LruCache<String, RadioResult>(24)

    private fun isCurrent(snapshot: AssistantConnection): Boolean = store.state.value.let {
        it.assistant.available && it.assistant.revision == snapshot.revision &&
            it.recommendationProvider == RecommendationProvider.WAVTAPE_AI
    }

    private suspend fun readTaste(): AiListeningTaste = recentSlot.withLock {
        val now = SystemClock.elapsedRealtime()
        taste?.takeIf { now - it.first < 15_000 }?.let { return@withLock it.second }
        val events = withContext(AppDispatchers.Database) { MusicDatabase.getDatabase(app).listeningEventDao().getActualPlays(48) }
        aiListeningTaste(events).also { taste = now to it }
    }

    private fun nowPlaying(track: MusicTrack?) = track?.takeIf(::publicAssistantRecording)?.let(::publicRecording)

    private fun recommendationInput(taste: AiListeningTaste, seed: MusicTrack?, region: String, language: String): JSONObject {
        val mood = AssistantMood.current()
        return JSONObject().put("region", region).put("language", language)
            .put("mood", mood?.mood?.prompt ?: MusicMood.DISCOVER.prompt)
            .apply {
                mood?.genre?.let { put("requested_genre", it) }
                nowPlaying(seed)?.let { put("reference_recording", it) }
                taste.putHints(this)
            }
    }

    suspend fun home(region: String, language: String, seed: MusicTrack?): List<AiShelf> {
        val connection = store.state.value.assistant
        if (!isCurrent(connection)) return emptyList()
        return recover(connection) {
            val taste = readTaste()
            val mood = AssistantMood.current()
            val key = ConnectionStore.digest("v2|${connection.revision}|$region|$language|${mood?.mood}|${mood?.genre}")
            fun withoutSkips(shelves: List<AiShelf>) = shelves.mapNotNull { shelf ->
                val tracks = shelf.tracks.filterNot { it.id in taste.skipIds }
                shelf.copy(tracks = tracks).takeIf { tracks.size >= 2 }
            }
            val cached = withoutSkips(homeCache.read(key))
            if (cached.isNotEmpty()) return@recover cached
            if (SystemClock.elapsedRealtime() < quotaUntil) return@recover emptyList()
            if (!homeSlot.tryLock()) return@recover emptyList()
            try {
                val now = SystemClock.elapsedRealtime()
                if (lastHomeAttempt?.let { it.first == key && now - it.second < 60_000 } == true) return@recover emptyList()
                lastHomeAttempt = key to now
                currentRequest(connection, 15_000L) {
                    val result = GeminiAssistant.structured(connection,
                        "Design two distinct themed music shelves, each with its own short title and up to eight exact " +
                            "song and performing artist pairs. Include only real public recordings appropriate to this context.",
                        recommendationInput(taste, seed, region, language),
                        jsonObject("shelves" to jsonArray(jsonObject("title" to jsonString(),
                            "tracks" to jsonArray(catalogueQuerySchema(), 8)), 2)), 1024)
                    val plans = decodeAiShelfPlans(result.optJSONArray("shelves"))
                    val shelves = coroutineScope {
                        plans.map { plan -> async {
                            AiShelf(plan.title, AssistantCatalogue.recommendations(plan.queries, region, language))
                        } }.awaitAll()
                    }
                    val usable = withoutSkips(shelves)
                    if (usable.isNotEmpty()) homeCache.save(key, usable) { isCurrent(connection) }
                    usable
                }.orEmpty()
            } finally { homeSlot.unlock() }
        }
    }

    suspend fun radio(seed: MusicTrack, excluded: Set<String>, limit: Int, region: String, language: String): List<MusicTrack> {
        val connection = store.state.value.assistant
        if (!isCurrent(connection)) return emptyList()
        return recover(connection) {
            val taste = readTaste()
            val avoid = excluded + taste.skipIds + seed.id
            val seen = HomeRecommendationPolicy.Recordings().apply { add(seed) }
            fun eligible(found: List<MusicTrack>) = found.filterNot { it.id in avoid || seen.contains(it) }.take(limit)
            val mood = AssistantMood.current()
            val key = "${connection.revision}|$region|$language|${seed.id}|${mood?.mood}|${mood?.genre}"
            val now = SystemClock.elapsedRealtime()
            radioCache.get(key)?.takeIf { now - it.at < 10 * 60_000L }
                ?.let { return@recover eligible(it.tracks) }
            if (now < quotaUntil) return@recover emptyList()
            if (!radioSlot.tryLock()) return@recover emptyList()
            try {
                currentRequest(connection, 8_500L) {
                    val count = (limit + 3).coerceIn(4, 12)
                    val response = GeminiAssistant.structured(connection,
                        "Recommend up to $count distinct real public tracks in next-play order. Return exact titles " +
                            "and their performing artists. Keep a related mix and omit the reference recording.",
                        recommendationInput(taste, seed, region, language),
                        jsonObject("tracks" to jsonArray(catalogueQuerySchema(), count)), 768)
                    val next = AssistantCatalogue.recommendations(decodeCatalogueQueries(response.optJSONArray("tracks"), count), region, language)
                    if (isCurrent(connection)) radioCache.put(key, RadioResult(SystemClock.elapsedRealtime(), next))
                    eligible(next)
                }.orEmpty()
            } finally { radioSlot.unlock() }
        }
    }

    suspend fun clear() {
        radioCache.evictAll()
        homeCache.clear()
        recentSlot.withLock { taste = null }
        AssistantMood.clear()
    }

    private suspend fun <T> currentRequest(connection: AssistantConnection, timeout: Long, block: suspend () -> T): T? =
        withTimeoutOrNull(timeout) {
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
        }

    private suspend fun <T> recover(connection: AssistantConnection, block: suspend () -> List<T>): List<T> = try {
        block()
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (failure: AssistantApiException) {
        store.noteAssistantFailure(connection, failure)
        if (failure.reason == AiFailure.QUOTA) quotaUntil = SystemClock.elapsedRealtime() + 60_000L
        emptyList()
    } catch (_: Exception) { emptyList() }

}
