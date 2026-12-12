package com.example.assistant

import android.os.SystemClock
import android.util.LruCache
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal class GeminiModelDiscovery(
    private val now: () -> Long = SystemClock::elapsedRealtime
) {
    private data class Entry(val models: List<String>, val expiresAt: Long, val policyIds: List<String>)
    private data class Key(val keyDigest: String, val compatible: List<String>)
    private val cache = LruCache<Key, Entry>(24)
    private val locks = List(4) { Mutex() }

    fun invalidate(keyDigest: String) {
        cache.snapshot().keys.filter { it.keyDigest == keyDigest }.forEach(cache::remove)
    }

    fun cached(keyDigest: String): List<String>? =
        cache.snapshot().filter { (key, value) -> key.keyDigest == keyDigest && now() < value.expiresAt }
            .values.flatMap(Entry::models).distinct().takeIf(List<String>::isNotEmpty)

    suspend fun models(keyDigest: String, compatible: List<String>, listPage: suspend (String?) -> JSONObject): List<String> =
        locks[(keyDigest.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
            val key = Key(keyDigest, compatible)
            if (compatible.isEmpty()) return@withLock emptyList()
            cache.get(key)?.takeIf { now() < it.expiresAt && it.policyIds == compatible }?.let { return@withLock it.models }
            val discovered = mutableSetOf<String>()
            var next: String? = null
            val seen = mutableSetOf<String>()
            repeat(4) {
                val page = listPage(next)
                val models = page.optJSONArray("models")
                for (index in 0 until (models?.length() ?: 0)) {
                    val model = models?.optJSONObject(index) ?: continue
                    val name = model.optString("name").removePrefix("models/")
                    if (name !in compatible) continue
                    val methods = model.optJSONArray("supportedGenerationMethods") ?: continue
                    if ((0 until methods.length()).any { methods.optString(it) == "generateContent" }) discovered.add(name)
                }
                next = page.optString("nextPageToken").takeIf { it.isNotBlank() && it.length <= 4096 && seen.add(it) }
                if (next == null || discovered.containsAll(compatible)) {
                    return@withLock remember(key, compatible, discovered)
                }
            }
            remember(key, compatible, discovered)
        }

    private fun remember(key: Key, compatible: List<String>, discovered: Set<String>): List<String> {
        val models = compatible.filter(discovered::contains)
        val expiration = now() + (if (models.isEmpty()) 300_000L else 60 * 60_000L)
        cache.put(key, Entry(models, expiration, compatible))
        return models
    }
}
