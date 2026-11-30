package com.example.assistant

import com.example.connections.ConnectionStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal fun decodeAiLyricLines(response: JSONObject, count: Int): List<String>? {
    val lines = response.optJSONArray("lines") ?: return null
    if (lines.length() != count) return null
    val mapped = arrayOfNulls<String>(count)
    for (i in 0 until count) {
        val row = lines.optJSONObject(i) ?: return null
        val number = row.opt("index") as? Number ?: return null
        val index = number.toInt()
        val text = (row.opt("text") as? String)?.trim() ?: return null
        if (number.toDouble() != index.toDouble() || index !in mapped.indices || mapped[index] != null ||
            text.isBlank() || text.length > 3_500 || text.any { it.isISOControl() }) return null
        mapped[index] = text
    }
    return mapped.filterNotNull()
}

internal class AiLyricsTranslation(private val store: ConnectionStore) {
    val available get() = store.state.value.assistant.available

    suspend fun translate(batches: List<List<String>>, languageTag: String): List<String>? {
        if (batches.size !in 1..5) return null
        val language = Locale.forLanguageTag(languageTag.replace('_', '-'))
        return store.withAiTool(22_000L) { connection ->
            coroutineScope {
                val translated = mutableListOf<String>()
                for (pair in batches.chunked(2)) {
                    val results = pair.map { lines -> async {
                        val values = lines.mapIndexed { index, text -> JSONObject().put("index", index).put("text", text) }
                        val input = JSONObject().put("target_language_tag", languageTag)
                            .put("target_language", language.getDisplayName(Locale.ENGLISH)).put("lines", JSONArray(values))
                        val answer = GeminiAssistant.structured(connection,
                            "Translate these song lyrics into the requested language and script. Read the lines together for context. " +
                                "Preserve the meaning, idioms and tone. Interpret transliterated lyrics in their source language. " +
                                "Return one translation for every index, retaining names and already translated lines when appropriate. " +
                                "Keep each translation on one line and give no commentary.", input,
                            jsonObject("lines" to jsonArray(jsonObject("index" to JSONObject().put("type", "integer"),
                                "text" to jsonString()), lines.size)), 4_096)
                        decodeAiLyricLines(answer, lines.size)
                    } }.awaitAll()
                    for (result in results) translated += result ?: return@coroutineScope null
                }
                translated
            }
        }
    }
}
