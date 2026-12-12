package com.example.assistant

import android.os.SystemClock
import com.example.data.remote.catalogRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal data class CompatibleGeminiModel(val id: String, val tasks: Set<GeminiTask>, val thinking: Set<GeminiThinking>)

internal data class GeminiCompatibilityPolicy(val models: List<CompatibleGeminiModel>) {
    fun forTask(task: GeminiTask): List<String> =
        models.filter { task in it.tasks && task.thinking in it.thinking }.map { it.id }

    companion object {
        private val modelId = Regex("gemini-[a-z0-9][a-z0-9.-]{1,94}")
        val safeDefaults = GeminiCompatibilityPolicy((GEMINI_MODELS + "gemini-3.6-flash").map {
            CompatibleGeminiModel(it, GeminiTask.entries.toSet(), GeminiThinking.entries.toSet())
        })

        fun parse(payload: JSONObject): GeminiCompatibilityPolicy {
            require(payload.getInt("version") == 1)
            val rows = payload.getJSONArray("models")
            require(rows.length() in 1..24)
            val definitions = List(rows.length()) { index ->
                val entry = rows.getJSONObject(index)
                val id = entry.getString("id")
                require(modelId.matches(id) && entry.getBoolean("freeTierTextInputOutput") && entry.getBoolean("structuredJson"))
                val tasks = entry.getJSONArray("tasks").let { values ->
                    List(values.length()) { GeminiTask.valueOf(values.getString(it)) }.toSet()
                }
                val levels = entry.getJSONArray("thinkingLevels").let { values ->
                    List(values.length()) { GeminiThinking.valueOf(values.getString(it)) }.toSet()
                }
                require(tasks.isNotEmpty() && levels.isNotEmpty())
                CompatibleGeminiModel(id, tasks, levels)
            }
            require(definitions.map(CompatibleGeminiModel::id).distinct().size == definitions.size)
            return GeminiCompatibilityPolicy(definitions.sortedWith(compareBy {
                GEMINI_MODELS.indexOf(it.id).takeIf { priority -> priority >= 0 } ?: Int.MAX_VALUE
            }))
        }
    }
}

/** Owned by the project release repository. This request never carries a Google key or user data. */
internal object GeminiPolicySource {
    private const val URL = "https://raw.githubusercontent.com/rsrathore2196/WavTape/main/docs/gemini-model-policy.json"
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(2, TimeUnit.SECONDS).build()
    private val lock = Mutex()
    @Volatile private var current = GeminiCompatibilityPolicy.safeDefaults
    private var nextCheck = 0L

    suspend fun policy(): GeminiCompatibilityPolicy = lock.withLock {
        val now = SystemClock.elapsedRealtime()
        if (now < nextCheck) return@withLock current
        try {
            current = GeminiCompatibilityPolicy.parse(JSONObject(client.catalogRequest(
                Request.Builder().url(URL).get().build(), maxResponseBytes = 24 * 1024)))
            nextCheck = now + 12 * 60 * 60_000L
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { nextCheck = now + 15 * 60_000L }
        current
    }
}
