package com.example.assistant

import android.os.SystemClock
import android.util.LruCache
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * models.list describes account access, not billing or JSON/think-level support.
 * Admit only exact IDs documented for free-tier input/output and the JSON
 * generation configuration this client sends. Keep this policy independent
 * of Gemini's discovery response and of the user's project billing settings.
 */
private val freeStructuredModels = GEMINI_MODELS + "gemini-3.6-flash"

internal class GeminiModelDiscovery(
    private val now: () -> Long = SystemClock::elapsedRealtime
) {
    private data class Entry(val models: List<String>, val expiresAt: Long)
    private val cache = LruCache<String, Entry>(4)
    private val locks = List(4) { Mutex() }

    fun invalidate(keyDigest: String) { cache.remove(keyDigest) }

    fun cached(keyDigest: String): List<String>? = cache.get(keyDigest)?.takeIf { now() < it.expiresAt }?.models

    suspend fun models(keyDigest: String, listPage: suspend (String?) -> JSONObject): List<String> =
        locks[(keyDigest.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
            cached(keyDigest)?.let { return@withLock it }
            val discovered = mutableSetOf<String>()
            var next: String? = null
            val seen = mutableSetOf<String>()
            repeat(4) {
                val page = listPage(next)
                val models = page.optJSONArray("models")
                for (index in 0 until (models?.length() ?: 0)) {
                    val model = models?.optJSONObject(index) ?: continue
                    val name = model.optString("name").removePrefix("models/")
                    if (name !in freeStructuredModels) continue
                    val methods = model.optJSONArray("supportedGenerationMethods") ?: continue
                    if ((0 until methods.length()).any { methods.optString(it) == "generateContent" }) discovered.add(name)
                }
                next = page.optString("nextPageToken").takeIf { it.isNotBlank() && it.length <= 4096 && seen.add(it) }
                if (next == null || discovered.containsAll(freeStructuredModels)) {
                    return@withLock remember(keyDigest, discovered)
                }
            }
            remember(keyDigest, discovered)
        }

    private fun remember(keyDigest: String, discovered: Set<String>): List<String> {
        val models = freeStructuredModels.filter(discovered::contains)
        cache.put(keyDigest, Entry(models, now() + if (models.isEmpty()) 300_000L else 60 * 60_000L))
        return models
    }
}
