package com.example.assistant

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import com.example.data.remote.catalogRequest
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal data class CompatibleGeminiModel(
    val id: String,
    val tasks: Set<GeminiTask>,
    val thinking: Set<GeminiThinking>
)

internal data class GeminiCompatibilityPolicy(
    val models: List<CompatibleGeminiModel>,
    val retiredModels: Set<String> = emptySet(),
    val paidOnlyModels: Set<String> = emptySet(),
    /** When true, policy is retained from an older refresh as advisory guidance rather than fresh verification. */
    val advisory: Boolean = false
) {
    private val byId = models.associateBy(CompatibleGeminiModel::id)

    fun profile(id: String): CompatibleGeminiModel? = byId[id]

    fun isRetired(id: String): Boolean = id in retiredModels

    /**
     * Classifies free-tier eligibility strictly from verified policy metadata.
     * Unlisted or unavailable models are always treated as [GeminiFreeTierEligibility.UNKNOWN], never as free.
     */
    fun freeTierEligibility(id: String): GeminiFreeTierEligibility = when {
        id in paidOnlyModels || id in retiredModels -> GeminiFreeTierEligibility.INELIGIBLE
        id in byId -> GeminiFreeTierEligibility.VERIFIED_ELIGIBLE
        else -> GeminiFreeTierEligibility.UNKNOWN
    }

    /**
     * Returns models explicitly verified by this policy for the given task.
     * Excludes retired and paid-only models.
     */
    fun forTask(task: GeminiTask): List<String> =
        models.filter {
            it.id !in retiredModels &&
                it.id !in paidOnlyModels &&
                task in it.tasks &&
                task.thinking in it.thinking
        }.map { it.id }

    /**
     * Checks task compatibility under the requested [GeminiModelSelectionMode].
     * - [GeminiModelSelectionMode.FREE_TIER_ONLY]: admits only [GeminiFreeTierEligibility.VERIFIED_ELIGIBLE] models.
     * - [GeminiModelSelectionMode.UNRESTRICTED]: admits live-discovered unlisted models while still excluding retired models.
     */
    fun allows(
        id: String,
        task: GeminiTask,
        mode: GeminiModelSelectionMode = GeminiModelSelectionMode.FREE_TIER_ONLY
    ): Boolean {
        if (id in retiredModels) return false
        if (mode == GeminiModelSelectionMode.FREE_TIER_ONLY) {
            if (freeTierEligibility(id) != GeminiFreeTierEligibility.VERIFIED_ELIGIBLE) return false
            val known = byId[id] ?: return false
            return task in known.tasks && (advisory || task.thinking in known.thinking)
        }
        val known = byId[id] ?: return true
        return task in known.tasks && (advisory || task.thinking in known.thinking)
    }

    /** Checks whether explicit policy metadata restricts the requested thinking level for this model. */
    fun supportsThinking(id: String, thinking: GeminiThinking): Boolean {
        val known = byId[id] ?: return true
        return thinking in known.thinking
    }

    companion object {
        private val modelId = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{1,119}")

        val empty = GeminiCompatibilityPolicy(emptyList())

        /**
         * Initial verified snapshot mirroring docs/gemini-model-policy.json (verified Dec 2026 against
         * Google's official pricing docs). Paid-only and deprecated models are explicitly excluded.
         */
        val safeDefaults = GeminiCompatibilityPolicy(
            models = (GEMINI_MODELS + "gemini-3.6-flash").map {
                CompatibleGeminiModel(it, GeminiTask.entries.toSet(), GeminiThinking.entries.toSet())
            },
            retiredModels = setOf("gemini-4-argon"),
            paidOnlyModels = setOf("gemini-4-carbon", "gemini-4-neon", "gemini-omni-flash")
        )

        fun parse(payload: JSONObject): GeminiCompatibilityPolicy {
            require(payload.getInt("version") == 1)
            val rows = payload.getJSONArray("models")
            require(rows.length() in 1..64)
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
            val retired = parseModelIdSet(payload, "retiredModels")
            val paidOnly = parseModelIdSet(payload, "paidOnlyModels")
            require(definitions.none { it.id in paidOnly }) { "Model cannot be both free-tier eligible and paid-only" }
            return GeminiCompatibilityPolicy(
                models = definitions.sortedWith(compareBy {
                    GEMINI_MODELS.indexOf(it.id).takeIf { priority -> priority >= 0 } ?: Int.MAX_VALUE
                }),
                retiredModels = retired,
                paidOnlyModels = paidOnly
            )
        }

        private fun parseModelIdSet(payload: JSONObject, key: String): Set<String> =
            payload.optJSONArray(key)?.let { values ->
                require(values.length() <= 128)
                List(values.length()) { index ->
                    val id = values.getString(index)
                    require(modelId.matches(id))
                    id
                }.toSet()
            }.orEmpty()
    }
}

internal data class CachedGeminiPolicy(val payload: String, val receivedAt: Long) {
    private val json = JSONObject(payload)
    val revision = json.optLong("revision", 0L).also { require(it >= 0) }
    val policy = GeminiCompatibilityPolicy.parse(json)

    fun fresh(now: Long): Boolean = now - receivedAt in 0 until 7 * 24 * 60 * 60_000L
}

internal class GeminiPolicyFile(file: File) {
    private val file = AtomicFile(file)

    fun read(): CachedGeminiPolicy? = runCatching {
        val raw = file.openRead().buffered().use { input ->
            val bytes = ByteArray(32 * 1024 + 1)
            var count = 0
            while (count < bytes.size) {
                val read = input.read(bytes, count, bytes.size - count)
                if (read <= 0) break
                count += read
            }
            require(count in 1 until bytes.size)
            String(bytes, 0, count, Charsets.UTF_8)
        }
        val json = JSONObject(raw)
        require(json.getInt("version") == 1)
        val payload = json.getString("policy")
        val receivedAt = json.getLong("receivedAt")
        require(receivedAt > 0 && json.getString("digest") == digest(payload, receivedAt))
        CachedGeminiPolicy(payload, receivedAt)
    }.getOrNull()

    fun write(policy: CachedGeminiPolicy) {
        val data = JSONObject().put("version", 1).put("policy", policy.payload)
            .put("receivedAt", policy.receivedAt).put("digest", digest(policy.payload, policy.receivedAt))
            .toString().toByteArray()
        require(data.size <= 32 * 1024)
        val stream = file.startWrite()
        try {
            stream.write(data)
            file.finishWrite(stream)
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
    }

    private fun digest(payload: String, receivedAt: Long) = MessageDigest.getInstance("SHA-256")
        .digest("$receivedAt\n$payload".toByteArray()).joinToString("") { "%02x".format(it) }
}

/**
 * HTTPS repository policy supplying verified free-tier eligibility, paid-only exclusions,
 * retired model exclusions, and task/thinking metadata. This request never carries a Google key or user data.
 */
internal object GeminiPolicySource {
    private const val URL = "https://raw.githubusercontent.com/rsrathore2196/WavTape/main/docs/gemini-model-policy.json"
    private const val REFRESH = 12 * 60 * 60_000L
    private const val FAILURE_RETRY = 15 * 60_000L
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(2, TimeUnit.SECONDS).build()
    private val lock = Mutex()
    @Volatile private var file: GeminiPolicyFile? = null
    private var loaded = false
    private var current: CachedGeminiPolicy? = null
    private var nextCheck = 0L

    fun configure(context: Context) {
        file = GeminiPolicyFile(File(context.noBackupFilesDir, "gemini-compatibility-v1.json"))
    }

    private suspend fun load() {
        val store = file ?: return
        if (loaded) return
        current = withContext(AppDispatchers.Io) { store.read() }
        loaded = true
        val age = current?.let { System.currentTimeMillis() - it.receivedAt }
        if (age != null && age in 0 until REFRESH) nextCheck = SystemClock.elapsedRealtime() + REFRESH - age
    }

    suspend fun prime() = lock.withLock { load() }

    suspend fun policy(): GeminiCompatibilityPolicy = lock.withLock {
        load()
        val elapsed = SystemClock.elapsedRealtime()
        if (elapsed >= nextCheck) {
            try {
                val updated = CachedGeminiPolicy(
                    client.catalogRequest(Request.Builder().url(URL).get().build(), maxResponseBytes = 24 * 1024),
                    System.currentTimeMillis()
                )
                require(acceptGeminiPolicyUpdate(current, updated))
                file?.let { store -> withContext(AppDispatchers.Io) { store.write(updated) } }
                current = updated
                nextCheck = elapsed + REFRESH
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                nextCheck = elapsed + FAILURE_RETRY
            }
        }
        resolveActivePolicy(current, System.currentTimeMillis())
    }
}

internal fun resolveActivePolicy(saved: CachedGeminiPolicy?, nowMs: Long): GeminiCompatibilityPolicy = when {
    // Before the first remote policy download, use the shipped verified snapshot (never treat unlisted models as free).
    saved == null -> GeminiCompatibilityPolicy.safeDefaults
    saved.fresh(nowMs) -> saved.policy
    // Retain previously verified entries, paid-only exclusions, and retired exclusions when refresh fails.
    else -> saved.policy.copy(advisory = true)
}

internal fun acceptGeminiPolicyUpdate(previous: CachedGeminiPolicy?, updated: CachedGeminiPolicy): Boolean =
    previous == null || updated.revision > previous.revision ||
        updated.revision == previous.revision && updated.policy == previous.policy
