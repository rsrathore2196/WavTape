package com.example.assistant

import android.os.SystemClock
import android.util.LruCache
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal enum class ModelSpeedTier { LIGHTWEIGHT, FAST, CAPABLE }

internal enum class SchemaFormat { RESPONSE_FORMAT, RESPONSE_MIME_TYPE }

internal data class DiscoveredGeminiModel(
    val id: String,
    val inputTokenLimit: Int? = null,
    val outputTokenLimit: Int? = null,
    val thinking: Boolean? = null,
    val supportedThinkingLevels: Set<GeminiThinking>? = null
)

internal data class ModelCapabilityState(
    val thinkingSupported: Boolean? = null,
    val unsupportedThinkingLevels: Set<GeminiThinking> = emptySet(),
    val structuredJsonSupported: Boolean? = null,
    val schemaFormat: SchemaFormat = SchemaFormat.RESPONSE_FORMAT
)

private val SAFE_MODEL_ID = Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,119}")
private val VERSION_PATTERN = Regex("(\\d+(?:\\.\\d+)?)")
private val TOKEN_SPLIT = Regex("[^a-z0-9]+")

/** Segment tokens identifying non-text-generation or modality-restricted models. */
private val INCOMPATIBLE_MODEL_TOKENS = setOf(
    "embedding", "embeddings", "embed",
    "aqa", "bisect", "moderation", "rerank",
    "imagen", "veo", "lyria", "chirp",
    "tts", "stt", "transcribe", "whisper", "speech", "voice", "audio",
    "image", "img",
    "video", "music",
    "realtime", "live", "bidi", "dialog",
    "robotics", "computer", "banana"
)

private val LIGHTWEIGHT_TOKENS = setOf("lite", "mini", "nano", "small", "tiny")
private val FAST_TOKENS = setOf("flash", "hydrogen", "turbo", "fast")
private val CAPABLE_TOKENS = setOf("pro", "ultra", "argon", "carbon", "thinking", "deep")
private val PREVIEW_TOKENS = setOf("preview", "exp", "experimental", "beta", "alpha")

internal fun parseDiscoveredModel(modelJson: JSONObject): DiscoveredGeminiModel? {
    val rawName = modelJson.optString("name").removePrefix("models/").trim()
    if (!SAFE_MODEL_ID.matches(rawName)) return null
    val methods = modelJson.optJSONArray("supportedGenerationMethods") ?: return null
    val supportsGenerateContent = (0 until methods.length()).any { methods.optString(it) == "generateContent" }
    if (!supportsGenerateContent) return null

    val tokens = rawName.lowercase().split(TOKEN_SPLIT).filter(String::isNotEmpty)
    if (tokens.any { it in INCOMPATIBLE_MODEL_TOKENS }) return null

    // Reject models whose explicit description marks them as non-text generation only.
    val description = modelJson.optString("description").lowercase()
    if ("embedding" in description && "generatecontent" !in description) return null

    val inputLimit = if (modelJson.has("inputTokenLimit") && !modelJson.isNull("inputTokenLimit")) {
        modelJson.optInt("inputTokenLimit", -1).takeIf { it >= 0 }
    } else null
    val outputLimit = if (modelJson.has("outputTokenLimit") && !modelJson.isNull("outputTokenLimit")) {
        modelJson.optInt("outputTokenLimit", -1).takeIf { it >= 0 }
    } else null
    if (inputLimit != null && inputLimit < 256) return null
    if (outputLimit != null && outputLimit < 64) return null

    val thinking = if (modelJson.has("thinking") && !modelJson.isNull("thinking")) {
        modelJson.optBoolean("thinking")
    } else null

    val supportedLevels = modelJson.optJSONArray("supportedThinkingLevels")?.let { arr ->
        (0 until arr.length()).mapNotNull { idx ->
            runCatching { GeminiThinking.valueOf(arr.optString(idx).uppercase()) }.getOrNull()
        }.toSet().takeIf { it.isNotEmpty() }
    }

    return DiscoveredGeminiModel(
        id = rawName,
        inputTokenLimit = inputLimit,
        outputTokenLimit = outputLimit,
        thinking = thinking,
        supportedThinkingLevels = supportedLevels
    )
}

internal fun classifyModelTier(modelId: String): ModelSpeedTier {
    val tokens = modelId.lowercase().split(TOKEN_SPLIT).filter(String::isNotEmpty).toSet()
    return when {
        tokens.any { it in LIGHTWEIGHT_TOKENS } -> ModelSpeedTier.LIGHTWEIGHT
        tokens.any { it in FAST_TOKENS } -> ModelSpeedTier.FAST
        tokens.any { it in CAPABLE_TOKENS } -> ModelSpeedTier.CAPABLE
        modelId.lowercase().startsWith("gemini-") -> ModelSpeedTier.FAST
        else -> ModelSpeedTier.CAPABLE
    }
}

internal fun parseModelVersion(modelId: String): Double =
    VERSION_PATTERN.find(modelId.lowercase().removePrefix("gemini-"))?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0

private fun isPreviewModel(modelId: String): Boolean =
    modelId.lowercase().split(TOKEN_SPLIT).any { it in PREVIEW_TOKENS }

/**
 * Dynamically discovers all text-generation models accessible to an API key via Google's models.list endpoint.
 * Results are cached per credential digest without restricting selection to a static allowlist.
 */
internal class GeminiModelDiscovery(
    private val now: () -> Long = SystemClock::elapsedRealtime
) {
    private data class Entry(val models: List<DiscoveredGeminiModel>, val expiresAt: Long)

    private val cache = LruCache<String, Entry>(24)
    private val locks = List(4) { Mutex() }

    fun invalidate(keyDigest: String) {
        cache.remove(keyDigest)
    }

    fun markUnavailable(keyDigest: String, modelId: String) {
        val current = cache.get(keyDigest) ?: return
        val remaining = current.models.filterNot { it.id == modelId }
        val expiry = if (remaining.isEmpty()) minOf(current.expiresAt, now() + EMPTY_TTL_MS) else current.expiresAt
        cache.put(keyDigest, Entry(remaining, expiry))
    }

    fun cached(keyDigest: String): List<DiscoveredGeminiModel>? =
        cache.get(keyDigest)?.takeIf { now() < it.expiresAt }?.models

    fun staleCached(keyDigest: String): List<DiscoveredGeminiModel>? =
        cache.get(keyDigest)?.models?.takeIf(List<DiscoveredGeminiModel>::isNotEmpty)

    suspend fun models(
        keyDigest: String,
        forceRefresh: Boolean = false,
        listPage: suspend (String?) -> JSONObject
    ): List<DiscoveredGeminiModel> = locks[(keyDigest.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
        if (!forceRefresh) {
            cache.get(keyDigest)?.takeIf { now() < it.expiresAt }?.let { return@withLock it.models }
        }
        val discovered = linkedMapOf<String, DiscoveredGeminiModel>()
        var next: String? = null
        val seenTokens = mutableSetOf<String>()
        repeat(MAX_PAGES) {
            val page = listPage(next)
            val rows = page.optJSONArray("models")
            for (index in 0 until (rows?.length() ?: 0)) {
                val modelJson = rows?.optJSONObject(index) ?: continue
                val parsed = parseDiscoveredModel(modelJson) ?: continue
                discovered.putIfAbsent(parsed.id, parsed)
            }
            next = page.optString("nextPageToken")
                .takeIf { it.isNotBlank() && it.length <= 4096 && seenTokens.add(it) }
            if (next == null) {
                return@withLock remember(keyDigest, discovered.values.toList())
            }
        }
        remember(keyDigest, discovered.values.toList())
    }

    private fun remember(keyDigest: String, models: List<DiscoveredGeminiModel>): List<DiscoveredGeminiModel> {
        val ttl = if (models.isEmpty()) EMPTY_TTL_MS else DISCOVERY_TTL_MS
        cache.put(keyDigest, Entry(models, now() + ttl))
        return models
    }

    companion object {
        private const val MAX_PAGES = 10
        private const val DISCOVERY_TTL_MS = 60 * 60_000L
        private const val EMPTY_TTL_MS = 5 * 60_000L
    }
}

/**
 * Tracks runtime model latency, reliability, and learned capability support per credential
 * so model selection adapts automatically to real performance and newly released models.
 */
internal class GeminiModelHealth(
    private val now: () -> Long = SystemClock::elapsedRealtime
) {
    private data class Scope(val credential: String, val modelId: String)
    private data class Stats(
        val avgLatencyMs: Double? = null,
        val successCount: Int = 0,
        val failureCount: Int = 0,
        val consecutiveFailures: Int = 0,
        val lastUpdatedAt: Long = 0L,
        val capabilities: ModelCapabilityState = ModelCapabilityState()
    )

    private val entries = LruCache<Scope, Stats>(128)

    @Synchronized
    fun capabilities(credential: String, modelId: String): ModelCapabilityState =
        entries.get(Scope(credential, modelId))?.capabilities ?: ModelCapabilityState()

    @Synchronized
    fun recordSuccess(credential: String, modelId: String, latencyMs: Long) {
        val scope = Scope(credential, modelId)
        val prev = entries.get(scope) ?: Stats()
        val sample = latencyMs.coerceAtLeast(1L).toDouble()
        val ema = prev.avgLatencyMs?.let { it * 0.6 + sample * 0.4 } ?: sample
        entries.put(
            scope,
            prev.copy(
                avgLatencyMs = ema,
                successCount = prev.successCount + 1,
                consecutiveFailures = 0,
                lastUpdatedAt = now(),
                capabilities = prev.capabilities.copy(structuredJsonSupported = true)
            )
        )
    }

    @Synchronized
    fun recordFailure(credential: String, modelId: String, failure: AssistantApiException) {
        val scope = Scope(credential, modelId)
        val prev = entries.get(scope) ?: Stats()
        val updatedCaps = when (failure.capabilityIssue) {
            ModelCapabilityIssue.THINKING_UNSUPPORTED ->
                prev.capabilities.copy(thinkingSupported = false)
            ModelCapabilityIssue.RESPONSE_FORMAT_UNSUPPORTED ->
                prev.capabilities.copy(schemaFormat = SchemaFormat.RESPONSE_MIME_TYPE)
            ModelCapabilityIssue.STRUCTURED_OUTPUT_UNSUPPORTED ->
                prev.capabilities.copy(structuredJsonSupported = false)
            null -> prev.capabilities
        }
        val countAsReliabilityFailure = failure.capabilityIssue == null &&
            (failure.transientServerFailure || failure.retryableTransportFailure || failure.modelUnavailable)
        entries.put(
            scope,
            prev.copy(
                failureCount = if (countAsReliabilityFailure) prev.failureCount + 1 else prev.failureCount,
                consecutiveFailures = if (countAsReliabilityFailure) prev.consecutiveFailures + 1 else prev.consecutiveFailures,
                lastUpdatedAt = now(),
                capabilities = updatedCaps
            )
        )
    }

    @Synchronized
    fun recordThinkingLevelUnsupported(credential: String, modelId: String, level: GeminiThinking) {
        val scope = Scope(credential, modelId)
        val prev = entries.get(scope) ?: Stats()
        entries.put(
            scope,
            prev.copy(
                capabilities = prev.capabilities.copy(
                    unsupportedThinkingLevels = prev.capabilities.unsupportedThinkingLevels + level
                )
            )
        )
    }

    fun rank(
        credential: String,
        discovered: List<DiscoveredGeminiModel>,
        task: GeminiTask,
        policy: GeminiCompatibilityPolicy,
        mode: GeminiModelSelectionMode = GeminiModelSelectionMode.FREE_TIER_ONLY
    ): List<DiscoveredGeminiModel> {
        val snapshot = discovered.mapNotNull { model ->
            if (policy.isRetired(model.id)) return@mapNotNull null
            if (!policy.allows(model.id, task, mode)) return@mapNotNull null
            val stats = synchronized(this) { entries.get(Scope(credential, model.id)) ?: Stats() }
            if (stats.capabilities.structuredJsonSupported == false) return@mapNotNull null
            model to stats
        }

        val comparator = compareBy<Pair<DiscoveredGeminiModel, Stats>>(
            // 1. Prefer Gemini family models ahead of generic third-party text models while keeping them usable.
            { (model, _) -> if (model.id.lowercase().startsWith("gemini-")) 0 else 1 },
            // 2. Reliability band: healthy/untested before models with recent consecutive failures.
            { (_, stats) -> stats.consecutiveFailures.coerceAtMost(3) },
            // 3. Task-matched capability/speed tier.
            { (model, _) -> tierRankForTask(classifyModelTier(model.id), task) },
            // 4. For tasks needing thinking, prefer models that explicitly support it over non-thinking models.
            { (model, stats) ->
                if (task == GeminiTask.PULSE) {
                    val supportsMedium = model.thinking != false &&
                        (model.supportedThinkingLevels == null || GeminiThinking.MEDIUM in model.supportedThinkingLevels) &&
                        policy.supportsThinking(model.id, GeminiThinking.MEDIUM) &&
                        stats.capabilities.thinkingSupported != false &&
                        GeminiThinking.MEDIUM !in stats.capabilities.unsupportedThinkingLevels
                    if (supportsMedium) 0 else 1
                } else 0
            },
            // 5. Observed latency band (rounded to 250ms buckets so small jitter doesn't cause thrashing).
            { (_, stats) -> stats.avgLatencyMs?.let { (it / 250.0).toInt() } ?: 4 },
            // 6. Newer model generation first (parsed generically from model ID).
            { (model, _) -> -parseModelVersion(model.id) },
            // 7. Prefer GA/stable releases over preview/experimental builds of the same version.
            { (model, _) -> if (isPreviewModel(model.id)) 1 else 0 },
            // 8. Soft tie-breaker favoring policy-verified profiles when all else is equal.
            { (model, _) -> if (policy.profile(model.id) != null && !policy.advisory) 0 else 1 },
            // 9. Deterministic alphabetical fallback.
            { (model, _) -> model.id }
        )

        return snapshot.sortedWith(comparator).map { it.first }
    }

    private fun tierRankForTask(tier: ModelSpeedTier, task: GeminiTask): Int = when (task) {
        GeminiTask.VALIDATION,
        GeminiTask.QUICK_RECOMMENDATION,
        GeminiTask.ADAPTIVE_SOUND -> when (tier) {
            ModelSpeedTier.LIGHTWEIGHT -> 0
            ModelSpeedTier.FAST -> 1
            ModelSpeedTier.CAPABLE -> 2
        }
        GeminiTask.RECOMMENDATION,
        GeminiTask.LYRICS -> when (tier) {
            ModelSpeedTier.FAST -> 0
            ModelSpeedTier.LIGHTWEIGHT -> 1
            ModelSpeedTier.CAPABLE -> 2
        }
        GeminiTask.PULSE -> when (tier) {
            ModelSpeedTier.CAPABLE -> 0
            ModelSpeedTier.FAST -> 1
            ModelSpeedTier.LIGHTWEIGHT -> 2
        }
    }
}
