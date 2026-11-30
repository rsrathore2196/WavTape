package com.example.playback

import android.util.AtomicFile
import android.util.LruCache
import com.example.connections.ConnectionStore
import com.example.data.model.MusicTrack
import com.example.data.repository.RecordingIdentity
import org.json.JSONObject
import java.io.File
import java.io.IOException

internal data class AdaptiveStrategy(val curve: SmartEqProfile, val explanation: String) {
    fun json() = curve.json().put("explanation", explanation)

    companion object {
        private val unsafe = Regex("(?i)https?://|file:|content:|<|api[_ -]?key")
        fun decode(json: JSONObject): AdaptiveStrategy? {
            val note = (json.opt("explanation") as? String)?.trim()?.takeIf { it.length in 1..180 &&
                it.none(Char::isISOControl) && !unsafe.containsMatchIn(it) } ?: return null
            return SmartEqProfile.decode(json)?.let { AdaptiveStrategy(it, note) }
        }
    }
}

internal fun adaptiveCacheKey(revision: String, track: MusicTrack, preference: AdaptivePreference,
    format: SmartEqFeatures?): String {
    val recording = RecordingIdentity.isrc(track.isrc)?.let { "isrc:$it" } ?: "catalog:${track.id}"
    return ConnectionStore.digest(listOf("adaptive-v1", revision, recording, preference.name, format?.codec,
        format?.channelCount, format?.sampleRate).joinToString("|"))
}

internal fun adaptiveLocalKey(recordingAndFormat: String, preferences: AdaptivePreferences) =
    ConnectionStore.digest("$recordingAndFormat|pcm|${preferences.lessBass}|${preferences.lessBright}|${preferences.moreVocals}")

/** Bounded, no-backup cache. Only hashed keys, validated curves and short model explanations are stored.
 * IO calls are serialized off the renderer and never acquire a lock on playback threads. */
internal class AdaptiveStrategyCache(private val directory: File, private val now: () -> Long = System::currentTimeMillis) {
    private val memory = LruCache<String, Pair<Long, AdaptiveStrategy>>(32)

    @Synchronized fun read(key: String): AdaptiveStrategy? {
        memory.get(key)?.let { (saved, profile) -> if (fresh(saved)) return profile else memory.remove(key) }
        val file = entry(key)
        try {
            if (file.baseFile.length() > 8_192L) return null
            val root = JSONObject(String(file.readFully(), Charsets.UTF_8))
            val saved = root.optLong("time")
            if (!fresh(saved)) { file.delete(); return null }
            val strategy = AdaptiveStrategy.decode(root.optJSONObject("strategy") ?: return null) ?: return null
            memory.put(key, saved to strategy)
            return strategy
        } catch (_: Exception) { return null }
    }

    @Synchronized fun write(key: String, strategy: AdaptiveStrategy) {
        val saved = now()
        memory.put(key, saved to strategy)
        val file = entry(key)
        try {
            val output = file.startWrite()
            try {
                output.write(JSONObject().put("time", saved).put("strategy", strategy.json()).toString().toByteArray(Charsets.UTF_8))
                file.finishWrite(output)
            } catch (error: IOException) { file.failWrite(output); throw error }
            directory.listFiles { path -> path.extension == "json" && path != file.baseFile }.orEmpty()
                .sortedByDescending(File::lastModified).drop(63).forEach { AtomicFile(it).delete() }
        } catch (_: IOException) { /* Keep the verified profile in memory. */ }
    }

    private fun fresh(saved: Long) = now() - saved in 0 until 21L * 86_400_000L
    private fun entry(key: String) = AtomicFile(File(directory, "$key.json"))
}
