package com.example.assistant

import android.util.AtomicFile
import android.util.LruCache
import com.example.connections.ConnectionStore
import com.example.data.cache.RecommendationTrackCodec
import com.example.data.model.MusicTrack
import com.example.recommendation.HomeRecommendationPolicy
import com.example.recommendation.MoodRadio
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File

internal class AiMoodStarterCache(private val directory: File, private val now: () -> Long = System::currentTimeMillis) {
    private data class Starter(val tracks: List<MusicTrack>, val savedAt: Long)
    private val memory = LruCache<String, Map<MoodRadio, Starter>>(4)
    private val lock = Mutex()

    suspend fun read(scope: String): Map<MoodRadio, List<MusicTrack>> = lock.withLock {
        load(scope).filterValues(::fresh).mapValues { it.value.tracks }
    }

    suspend fun remember(scope: String, mood: MoodRadio, candidates: List<MusicTrack>, stillCurrent: () -> Boolean): Boolean = lock.withLock {
        val tracks = moodArtworkStarters(candidates)
        if (!stillCurrent() || tracks.isEmpty()) return@withLock false
        val previous = load(scope).filterValues(::fresh)
        if (previous[mood]?.tracks == tracks) return@withLock false
        memory.put(scope, previous + (mood to Starter(tracks, now())))
        true
    }

    suspend fun persist(scope: String, stillCurrent: () -> Boolean) = lock.withLock {
        if (!stillCurrent()) return@withLock
        val updated = memory.get(scope)?.filterValues(::fresh).orEmpty()
        if (updated.isEmpty()) return@withLock
        val payload = JSONObject().apply {
            updated.forEach { (mood, starter) ->
                put(mood.name, JSONObject().put("savedAt", starter.savedAt)
                    .put("track", RecommendationTrackCodec.encodeArray(starter.tracks)))
            }
        }
        val file = file(scope)
        try {
            val output = file.startWrite()
            try { output.write(payload.toString().toByteArray(Charsets.UTF_8)); file.finishWrite(output) }
            catch (error: java.io.IOException) { file.failWrite(output); throw error }
            directory.listFiles { f -> f.extension == "json" }.orEmpty().sortedByDescending(File::lastModified)
                .drop(4).forEach { AtomicFile(it).delete() }
        } catch (_: java.io.IOException) { /* The verified recording is already available in memory. */ }
    }

    suspend fun clear() = lock.withLock { memory.evictAll(); directory.deleteRecursively() }

    private fun fresh(starter: Starter) = now() - starter.savedAt in 0 until AI_HOME_TTL_MS
    private fun file(scope: String) = AtomicFile(File(directory, "${ConnectionStore.digest(scope)}.json"))
    private fun load(scope: String): Map<MoodRadio, Starter> = memory.get(scope) ?: run {
        val file = file(scope)
        val starters = runCatching {
            if (file.baseFile.length() > 64 * 1024L) return@runCatching emptyMap()
            val payload = JSONObject(String(file.readFully(), Charsets.UTF_8))
            MoodRadio.entries.mapNotNull { mood ->
                val row = payload.optJSONObject(mood.name) ?: return@mapNotNull null
                val tracks = row.optJSONArray("track") ?: return@mapNotNull null
                val verified = RecommendationTrackCodec.decode(tracks, 3)
                    .filter(HomeRecommendationPolicy::verified).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                mood to Starter(verified, row.optLong("savedAt"))
            }.toMap()
        }.getOrDefault(emptyMap())
        starters.also { memory.put(scope, it) }
    }
}
