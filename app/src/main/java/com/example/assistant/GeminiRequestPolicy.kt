package com.example.assistant

import android.os.SystemClock
import android.util.LruCache
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.ceil

internal enum class AiFailure { KEY, REGION, QUOTA, MODEL, NETWORK, RESPONSE }

internal class AssistantApiException(
    val reason: AiFailure,
    val httpStatus: Int? = null,
    val retryAfterSeconds: Long? = null,
    val modelScopedQuota: Boolean = false,
    val modelUnavailable: Boolean = false
) : IOException()

internal val GEMINI_MODELS = listOf("gemini-4-hydrogen", "gemini-3.8-flash", "gemini-3.5-flash-lite")

// All three models support these levels. The API defaults differ between models.
internal enum class GeminiThinking { LOW, MEDIUM }

internal enum class GeminiTask(val thinking: GeminiThinking, val attemptMs: Long, val deadlineMs: Long) {
    VALIDATION(GeminiThinking.LOW, 12_000L, 30_000L),
    QUICK_RECOMMENDATION(GeminiThinking.LOW, 9_000L, 18_000L),
    RECOMMENDATION(GeminiThinking.LOW, 16_000L, 34_000L),
    ADAPTIVE_SOUND(GeminiThinking.LOW, 12_000L, 25_000L),
    LYRICS(GeminiThinking.LOW, 24_000L, 48_000L),
    PULSE(GeminiThinking.MEDIUM, 23_000L, 47_000L),
    ECHO(GeminiThinking.MEDIUM, 30_000L, 62_000L)
}

internal class GeminiCooldowns(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private data class Scope(val credential: String, val model: String?)
    private data class Gate(val failure: AssistantApiException, val until: Long)

    private val gates = LruCache<Scope, Gate>(32)

    fun failure(credential: String, model: String? = null): AssistantApiException? =
        gates.get(Scope(credential, model))?.takeIf { now() < it.until }?.failure

    @Synchronized
    fun defer(credential: String, model: String?, failure: AssistantApiException, defaultSeconds: Long) {
        val scope = Scope(credential, model)
        val start = now()
        val seconds = (failure.retryAfterSeconds ?: defaultSeconds).coerceIn(1L, (Long.MAX_VALUE - start) / 1_000L)
        val until = start + seconds * 1_000L
        if (until >= (gates.get(scope)?.until ?: 0L)) gates.put(scope, Gate(failure, until))
    }
}

internal fun geminiHttpFailure(
    status: Int, envelope: JSONObject?, model: String, retryAfter: String?, now: Instant = Instant.now()
): AssistantApiException {
    val error = envelope?.optJSONObject("error")
    val details = error?.optJSONArray("details")
    val errorDetails = (0 until (details?.length() ?: 0)).mapNotNull { details?.optJSONObject(it) }
    val reasons = errorDetails.map { it.optString("reason") }
    val message = error?.optString("message").orEmpty()
    val reason = when {
        status == 429 -> AiFailure.QUOTA
        status == 401 || reasons.any { it.startsWith("API_KEY_") } ||
            (status == 403 && message.contains("API key was reported as leaked", ignoreCase = true)) -> AiFailure.KEY
        (status == 400 || status == 403) && (message.contains("location is not supported", ignoreCase = true) ||
            reasons.any { it == "LOCATION_NOT_SUPPORTED" || it == "REGION_NOT_SUPPORTED" }) -> AiFailure.REGION
        status in 400..499 -> AiFailure.MODEL
        else -> AiFailure.NETWORK
    }
    val modelUnavailable = reason == AiFailure.MODEL && (status == 404 ||
        ((status == 400 || status == 403) && reasons.any { it in MODEL_UNAVAILABLE_CODES }))

    val modelScopedQuota = reason == AiFailure.QUOTA && modelOnlyQuota(errorDetails, model)
    val retryDelay = errorDetails.asSequence().filter { it.optString("@type") == RETRY_INFO }
        .mapNotNull { it.optString("retryDelay").takeIf { value -> value.endsWith('s') }?.dropLast(1)?.toDoubleOrNull() }
        .filter { it.isFinite() && it >= 0 }.map { ceil(it).toLong() }.maxOrNull()
    val headerDelay = parseRetryAfter(retryAfter, now)
    val wait = listOfNotNull(retryDelay, headerDelay, dailyQuotaDelay(reason, errorDetails, now)).maxOrNull()
    return AssistantApiException(reason, status, wait, modelScopedQuota, modelUnavailable)
}

private const val QUOTA_FAILURE = "type.googleapis.com/google.rpc.QuotaFailure"
private const val RETRY_INFO = "type.googleapis.com/google.rpc.RetryInfo"
private val MODEL_UNAVAILABLE_CODES = setOf("MODEL_NOT_FOUND", "MODEL_NOT_SUPPORTED", "MODEL_NOT_AVAILABLE")

private fun modelOnlyQuota(details: List<JSONObject>, model: String): Boolean {
    val quotas = details.filter { it.optString("@type") == QUOTA_FAILURE }
    return quotas.isNotEmpty() && quotas.all { detail ->
        val violations = detail.optJSONArray("violations") ?: return@all false
        violations.length() > 0 && (0 until violations.length()).all { index ->
            violations.optJSONObject(index)?.optJSONObject("quotaDimensions")
                ?.optString("model")?.removePrefix("models/") == model
        }
    }
}

private fun parseRetryAfter(value: String?, now: Instant): Long? {
    val header = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
    header.toLongOrNull()?.let { return it.takeIf { seconds -> seconds >= 0 } }
    return runCatching {
        val until = ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
        (until.epochSecond - now.epochSecond).coerceAtLeast(0L)
    }.getOrNull()
}

private fun dailyQuotaDelay(reason: AiFailure, details: List<JSONObject>, now: Instant): Long? {
    if (reason != AiFailure.QUOTA || details.none { detail ->
            detail.optString("@type") == QUOTA_FAILURE && detail.optJSONArray("violations")?.let { violations ->
                (0 until violations.length()).any { index ->
                    val violation = violations.optJSONObject(index)
                    violation?.optString("quotaId")?.contains("PerDay", ignoreCase = true) == true ||
                        violation?.optString("quotaMetric")?.contains("per_day", ignoreCase = true) == true
                }
            } == true
        }) return null
    val pacific = ZoneId.of("America/Los_Angeles")
    val reset = now.atZone(pacific).toLocalDate().plusDays(1).atStartOfDay(pacific).toInstant()
    return reset.epochSecond - now.epochSecond
}

internal val AssistantApiException.transientServerFailure: Boolean
    get() = when (httpStatus) {
        500, 502, 503, 504 -> true
        else -> false
    }
