package com.example.assistant

import android.icu.lang.UScript
import android.icu.util.ULocale
import com.example.connections.ConnectionStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_BATCH_LINES = 50
private const val MAX_BATCH_CHARS = 3_500
private const val CONTEXT_LINES = 2
private const val TRANSLATION_INSTRUCTION =
    "Translate the meaning of each song lyric line into the requested target language and writing system. " +
        "Identify the actual source language from the lyrics, using the source language hint only when it fits. " +
        "Lyrics can mix languages or spell words from another language with Latin letters. Translate those words' meaning. " +
        "Use natural phrasing that fits the continued sentences, tone, and idioms. Keep proper names when appropriate. " +
        "Return one line per entry in lines, including repeats, with its zero-based index in this batch. " +
        "Use nearby lines as context only. Keep lines already written in the requested language and script. " +
        "Do not combine, omit, or add lines, verse labels, explanations, or alternatives."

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

    suspend fun translate(lines: List<String>, languageTag: String, sourceTag: String?): List<String>? =
        store.withAiTool(2 * GeminiTask.LYRICS.deadlineMs + 2_000L) { connection ->
            translateAiLyrics(lines, languageTag, sourceTag) { input, schema ->
                GeminiAssistant.structured(connection, TRANSLATION_INSTRUCTION, input, schema,
                    task = GeminiTask.LYRICS)
            }
        }
}

internal suspend fun translateAiLyrics(
    lines: List<String>, languageTag: String, sourceTag: String?,
    translateBatch: suspend (JSONObject, JSONObject) -> JSONObject
): List<String>? = coroutineScope {
    val locale = ULocale.forLanguageTag(languageTag)
    val target = ULocale.addLikelySubtags(locale)
    val source = sourceTag?.let { ULocale.forLanguageTag(it.replace('_', '-')) }?.takeIf { it.language.isNotBlank() }
    val translated = ArrayList<String>(lines.size)
    for (pair in lyricBatches(lines).chunked(2)) {
        val results = pair.map { range -> async {
            val start = range.first
            val end = range.last + 1
            val input = JSONObject()
                .put("target_language_tag", locale.toLanguageTag())
                .put("target_language", locale.getDisplayName(ULocale.ENGLISH))
                .put("target_script", target.getDisplayScript(ULocale.ENGLISH))
                .put("target_script_code", target.script)
                .put("source_language_hint", source?.getDisplayName(ULocale.ENGLISH))
                .put("preceding_context", lyricContext(lines, (start - CONTEXT_LINES).coerceAtLeast(0), start))
                .put("lines", JSONArray(lines.subList(start, end)))
                .put("following_context", lyricContext(lines, end, (end + CONTEXT_LINES).coerceAtMost(lines.size)))
            val rows = jsonArray(jsonObject("index" to JSONObject().put("type", "integer"), "text" to jsonString()),
                range.count()).put("minItems", range.count())
            decodeAiLyricLines(translateBatch(input, jsonObject("lines" to rows)), range.count())
        } }.awaitAll()
        for (result in results) translated += result ?: return@coroutineScope null
    }
    translated.takeIf { hasTargetScript(lines, it, target.script) }
}

private fun lyricBatches(lines: List<String>): List<IntRange> = buildList {
    var start = 0
    var chars = 0
    for ((index, text) in lines.withIndex()) {
        if (index > start && (index - start == MAX_BATCH_LINES || chars + text.length > MAX_BATCH_CHARS)) {
            add(start until index)
            start = index
            chars = 0
        }
        chars += text.length
    }
    if (start < lines.size) add(start until lines.size)
}

private fun lyricContext(lines: List<String>, from: Int, to: Int) =
    JSONArray(lines.subList(from, to).map { it.take(240) })

/** Reject a wholly different writing system while allowing names and mixed-script lyrics. */
private fun hasTargetScript(original: List<String>, translated: List<String>, script: String): Boolean {
    val scripts = when (script) {
        "Hans", "Hant" -> intArrayOf(UScript.HAN)
        "Jpan" -> intArrayOf(UScript.HAN, UScript.HIRAGANA, UScript.KATAKANA)
        "Kore" -> intArrayOf(UScript.HANGUL, UScript.HAN)
        else -> UScript.getCodeFromName(script).takeUnless { it == UScript.INVALID_CODE }
            ?.let { intArrayOf(it) } ?: return true
    }
    return translated.indices.any { index ->
        translated[index].equals(original[index], ignoreCase = true).not() &&
            translated[index].codePoints().anyMatch { Character.isLetter(it) && UScript.getScript(it) in scripts }
    }
}
