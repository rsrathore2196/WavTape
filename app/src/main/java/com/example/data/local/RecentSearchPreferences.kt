package com.example.data.local

import android.content.Context
import com.example.data.repository.CatalogProvider
import com.example.search.RecentSearchEntry
import com.example.search.RecentSearchEntryType
import com.example.search.RecentTrackProvider
import com.example.data.cache.RecommendationTrackCodec
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lightweight, bounded (max 20 entries) recent search history supporting both
 * rich selected catalog entities (tracks, albums, artists, playlists) and raw
 * text queries, with lossless migration from legacy plain-string history.
 */
object RecentSearchPreferences {
    private const val PREFS_NAME = "xtreme_recent_searches_prefs"
    private const val KEY_RECENT_SEARCHES = "recent_search_queries"
    private const val KEY_RECENT_ENTRIES = "recent_search_entries_v2"
    const val MAX_RECENT_SEARCHES = 20

    fun getRecentSearchEntries(context: Context): List<RecentSearchEntry> {
        val prefs = ReactiveSettingsRepository.preferences(context, PREFS_NAME)
        val v2Json = prefs.getString(KEY_RECENT_ENTRIES, null)
        if (!v2Json.isNullOrBlank()) {
            return parseEntriesJson(v2Json)
        }
        // Seamless lossless migration from legacy plain-string array.
        val legacyJson = prefs.getString(KEY_RECENT_SEARCHES, null) ?: return emptyList()
        val migrated = parseLegacyStrings(legacyJson).map { RecentSearchEntry.rawQuery(it) }
        if (migrated.isNotEmpty()) {
            saveEntries(context, migrated)
        }
        return migrated
    }

    fun addRecentEntry(context: Context, entry: RecentSearchEntry): List<RecentSearchEntry> {
        val cleanTitle = entry.title.trim()
        val cleanQuery = entry.query.trim().ifBlank { cleanTitle }
        if (cleanTitle.isBlank() && cleanQuery.isBlank()) return getRecentSearchEntries(context)

        val normalized = entry.copy(
            title = cleanTitle.ifBlank { cleanQuery },
            query = cleanQuery,
            timestampMs = if (entry.timestampMs > 0L) entry.timestampMs else System.currentTimeMillis()
        )
        val current = getRecentSearchEntries(context).toMutableList()
        val key = normalized.dedupKey()
        val exactMatch = current.firstOrNull { it.dedupKey() == key }
        val semanticMatches = if (exactMatch == null) current.filter { it.isSameRecentEntity(normalized) } else emptyList()
        val targetMatch = exactMatch ?: semanticMatches.singleOrNull()
        val merged = if (targetMatch != null) normalized.mergeWithPrevious(targetMatch) else normalized
        if (exactMatch != null) {
            current.removeAll { it.dedupKey() == key }
        } else if (semanticMatches.size == 1) {
            current.remove(semanticMatches.single())
        }
        current.add(0, merged)
        val bounded = current.take(MAX_RECENT_SEARCHES)
        saveEntries(context, bounded)
        return bounded
    }

    fun removeRecentEntry(context: Context, entry: RecentSearchEntry): List<RecentSearchEntry> {
        val current = getRecentSearchEntries(context).toMutableList()
        val key = entry.dedupKey()
        val removedExact = current.removeAll { it.dedupKey() == key }
        if (!removedExact) {
            val semanticMatches = current.filter { it.isSameRecentEntity(entry) }
            if (semanticMatches.size == 1) {
                current.remove(semanticMatches.single())
            }
        }
        saveEntries(context, current)
        return current
    }

    fun getRecentSearches(context: Context): List<String> {
        val entries = getRecentSearchEntries(context)
        val result = mutableListOf<String>()
        for (entry in entries) {
            val label = if (entry.type == RecentSearchEntryType.QUERY) entry.query else entry.title
            if (label.isNotBlank() && result.none { it.equals(label, ignoreCase = true) }) {
                result.add(label)
            }
        }
        return result.take(MAX_RECENT_SEARCHES)
    }

    fun addRecentSearch(context: Context, query: String): List<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return getRecentSearches(context)
        addRecentEntry(context, RecentSearchEntry.rawQuery(trimmed))
        return getRecentSearches(context)
    }

    fun removeRecentSearch(context: Context, query: String): List<String> {
        val trimmed = query.trim()
        val current = getRecentSearchEntries(context).toMutableList()
        current.removeAll {
            (it.type == RecentSearchEntryType.QUERY && it.query.equals(trimmed, ignoreCase = true)) ||
                it.title.equals(trimmed, ignoreCase = true)
        }
        saveEntries(context, current)
        return getRecentSearches(context)
    }

    fun clearRecentSearches(context: Context) {
        val prefs = ReactiveSettingsRepository.preferences(context, PREFS_NAME)
        prefs.edit()
            .remove(KEY_RECENT_SEARCHES)
            .remove(KEY_RECENT_ENTRIES)
            .apply()
    }

    internal fun parseEntriesJson(raw: String): List<RecentSearchEntry> = try {
        val array = JSONArray(raw)
        val exactDeduped = mutableListOf<RecentSearchEntry>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val type = runCatching {
                RecentSearchEntryType.valueOf(obj.optString("type", RecentSearchEntryType.QUERY.name))
            }.getOrDefault(RecentSearchEntryType.QUERY)
            val title = obj.optString("title").trim()
            val query = obj.optString("query").trim().ifBlank { title }
            if (title.isBlank() && query.isBlank()) continue
            val id = obj.optString("entityId")
            val source = obj.optString("source").ifBlank {
                if (id.startsWith("online_")) "JIOSAAVN" else "YouTube Music"
            }
            val provider = if (type == RecentSearchEntryType.TRACK) {
                when (RecentTrackProvider.of(id, source)) {
                    RecentTrackProvider.YOUTUBE_MUSIC -> CatalogProvider.YOUTUBE_MUSIC
                    RecentTrackProvider.JIOSAAVN -> CatalogProvider.JIOSAAVN
                    else -> null
                }
            } else runCatching {
                CatalogProvider.valueOf(obj.optString("provider", CatalogProvider.YOUTUBE_MUSIC.name))
            }.getOrDefault(CatalogProvider.YOUTUBE_MUSIC)
            val entry = RecentSearchEntry(
                id = obj.optString("id").ifBlank { "${type.name.lowercase()}:${obj.optString("entityId").ifBlank { query }}" },
                type = type,
                query = query,
                title = title.ifBlank { query },
                subtitle = obj.optString("subtitle"),
                artworkUrl = obj.optString("artworkUrl"),
                entityId = obj.optString("entityId"),
                provider = provider,
                browseParams = obj.optString("browseParams").takeIf { it.isNotBlank() && it != "null" },
                countryCode = obj.optString("countryCode", "US").ifBlank { "US" },
                languageCode = obj.optString("languageCode", "en").ifBlank { "en" },
                artistName = obj.optString("artistName"),
                albumName = obj.optString("albumName"),
                durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
                source = source,
                timestampMs = obj.optLong("timestampMs", 0L),
                recording = obj.optJSONArray("recording")?.let { RecommendationTrackCodec.decode(it, 1).singleOrNull() },
                year = obj.optString("year").trim()
            )
            val key = entry.dedupKey()
            val exactIndex = exactDeduped.indexOfFirst { it.dedupKey() == key }
            if (exactIndex >= 0) {
                exactDeduped[exactIndex] = exactDeduped[exactIndex].mergeWithPrevious(entry)
            } else {
                exactDeduped.add(entry)
            }
        }
        val entries = mutableListOf<RecentSearchEntry>()
        for (entry in exactDeduped) {
            val forward = exactDeduped.filter { it.dedupKey() != entry.dedupKey() && entry.isSameRecentEntity(it) }
            val matchKey = forward.singleOrNull()?.dedupKey()
            val isUniquePair = matchKey != null &&
                exactDeduped.count { it.dedupKey() != matchKey && forward.single().isSameRecentEntity(it) } == 1
            val idx = if (isUniquePair) entries.indexOfFirst { it.dedupKey() == matchKey } else -1
            if (idx >= 0) {
                entries[idx] = entries[idx].mergeWithPrevious(entry)
                continue
            }
            entries.add(entry)
            if (entries.size >= MAX_RECENT_SEARCHES) break
        }
        entries
    } catch (_: Exception) {
        emptyList()
    }

    private fun parseLegacyStrings(jsonString: String): List<String> = try {
        val jsonArray = JSONArray(jsonString)
        val list = mutableListOf<String>()
        for (i in 0 until jsonArray.length()) {
            val item = jsonArray.optString(i)?.trim()
            if (!item.isNullOrEmpty() && list.none { it.equals(item, ignoreCase = true) }) {
                list.add(item)
            }
        }
        list.take(MAX_RECENT_SEARCHES)
    } catch (_: Exception) {
        emptyList()
    }

    private fun saveEntries(context: Context, entries: List<RecentSearchEntry>) {
        val prefs = ReactiveSettingsRepository.preferences(context, PREFS_NAME)
        val bounded = entries.take(MAX_RECENT_SEARCHES)
        val v2Array = JSONArray()
        val legacyArray = JSONArray()
        for (entry in bounded) {
            val obj = JSONObject()
                .put("id", entry.id)
                .put("type", entry.type.name)
                .put("query", entry.query)
                .put("title", entry.title)
                .put("subtitle", entry.subtitle)
                .put("artworkUrl", entry.artworkUrl)
                .put("entityId", entry.entityId)
                .put("provider", entry.provider?.name)
                .put("countryCode", entry.countryCode)
                .put("languageCode", entry.languageCode)
                .put("artistName", entry.artistName)
                .put("albumName", entry.albumName)
                .put("durationMs", entry.durationMs)
                .put("source", entry.source)
                .put("timestampMs", entry.timestampMs)
                .put("year", entry.year)
            entry.toTrackOrNull()?.let { obj.put("recording", RecommendationTrackCodec.encodeArray(listOf(it))) }
            entry.browseParams?.let { obj.put("browseParams", it) }
            v2Array.put(obj)
            val legacyLabel = if (entry.type == RecentSearchEntryType.QUERY) entry.query else entry.title
            if (legacyLabel.isNotBlank()) legacyArray.put(legacyLabel)
        }
        prefs.edit()
            .putString(KEY_RECENT_ENTRIES, v2Array.toString())
            .putString(KEY_RECENT_SEARCHES, legacyArray.toString())
            .apply()
    }
}
