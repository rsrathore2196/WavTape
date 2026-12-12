package com.example.playback

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Feature vectors only. No PCM, paths, or URLs are retained. */
internal class MixAnalysisCache(cache: File) {
    private val root = File(cache, "mix-analysis-v3")

    private fun file(key: String) = File(root, MessageDigest.getInstance("SHA-256")
        .digest(key.toByteArray()).joinToString("") { "%02x".format(it) } + ".json")

    @Synchronized
    fun read(key: String): MixFeatures? = runCatching {
        val entry = file(key)
        if (entry.length() !in 1..1024 || System.currentTimeMillis() - entry.lastModified() > 30L * 86_400_000L) return null
        val json = JSONObject(AtomicFile(entry).readFully().toString(Charsets.UTF_8))
        MixFeatures(json.getDouble("rms"), json.getDouble("peak"), json.optDouble("tempo").takeIf(Double::isFinite),
            json.getLong("phase"), json.getLong("audible"), json.optInt("key", -1).takeIf { it in 0..11 }, json.getLong("start"),
            json.optLong("downbeat", -1L).takeIf { it >= 0 }, json.getJSONArray("phrases").let { array ->
                List(array.length()) { array.getLong(it) }
            }, if (json.has("minor")) json.getBoolean("minor") else null, json.getDouble("tempoConfidence"))
    }.getOrNull()

    @Synchronized
    fun save(key: String, features: MixFeatures) {
        runCatching {
            root.mkdirs()
            val target = AtomicFile(file(key))
            val json = JSONObject().put("rms", features.rms).put("peak", features.peak).putOpt("tempo", features.tempo)
                .put("phase", features.beatPhaseMs).put("audible", features.firstAudibleMs)
                .putOpt("key", features.key).put("start", features.windowStartMs)
                .putOpt("downbeat", features.downbeatMs).put("phrases", JSONArray(features.phraseStartsMs))
                .putOpt("minor", features.minor).put("tempoConfidence", features.tempoConfidence)
            val output = target.startWrite()
            try { output.write(json.toString().toByteArray()); target.finishWrite(output) }
            catch (failure: Exception) { target.failWrite(output); throw failure }
            root.listFiles().orEmpty().filter { it.extension == "json" }.sortedByDescending(File::lastModified)
                .drop(128).forEach { AtomicFile(it).delete() }
        }
    }
}
