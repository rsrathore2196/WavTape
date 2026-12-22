package com.example.assistant

import android.os.SystemClock
import android.util.LruCache
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.math.ceil

internal enum class AiFailure { KEY, REGION, QUOTA, MODEL, NETWORK, RESPONSE }

internal enum class AiErrorDetail {
    NONE,
    INVALID_KEY,
    UNSUPPORTED_REGION,
    PERMISSION,
    QUOTA_EXHAUSTED,
    MODEL_QUOTA_EXHAUSTED,
    BAD_MODEL,
    NO_ELIGIBLE_FREE_TIER_MODEL,
    UNSUPPORTED_CAPABILITY,
    INVALID_REQUEST,
    OVERLOADED,
    SERVER_ERROR,
    TIMEOUT,
    DNS,
    CONNECTION_RESET,
    TLS,
    NETWORK_IO
}

internal enum class GeminiModelSelectionMode {
    /** Only selects models explicitly verified as free-tier eligible; never falls back to unknown or paid-only models. */
    FREE_TIER_ONLY,
    /** Selects any live-discovered compatible text model; projects with billing enabled may incur charges. */
    UNRESTRICTED
}

internal enum class GeminiFreeTierEligibility {
    VERIFIED_ELIGIBLE,
    INELIGIBLE,
    UNKNOWN
}

internal enum class ModelCapabilityIssue {
    THINKING_UNSUPPORTED,
    RESPONSE_FORMAT_UNSUPPORTED,
    STRUCTURED_OUTPUT_UNSUPPORTED
}

internal enum class GeminiPriority { FOREGROUND, BACKGROUND }

internal class AssistantApiException(
    val reason: AiFailure,
    val httpStatus: Int? = null,
    val retryAfterSeconds: Long? = null,
    val modelScopedQuota: Boolean = false,
    val modelUnavailable: Boolean = false,
    val detail: AiErrorDetail = AiErrorDetail.NONE,
    val capabilityIssue: ModelCapabilityIssue? = null
) : IOException()

/** Initial known free-tier reference IDs; soft bootstrap/tie-break hints only, not a static allowlist. */
internal val GEMINI_MODELS = listOf("gemini-4-hydrogen", "gemini-3.8-flash", "gemini-3.5-flash-lite")

internal enum class GeminiThinking { LOW, MEDIUM }

internal enum class GeminiTask(
    val thinking: GeminiThinking,
    val attemptMs: Long,
    val deadlineMs: Long,
    val defaultPriority: GeminiPriority = GeminiPriority.FOREGROUND
) {
    VALIDATION(GeminiThinking.LOW, 12_000L, 30_000L, GeminiPriority.FOREGROUND),
    QUICK_RECOMMENDATION(GeminiThinking.LOW, 9_000L, 18_000L, GeminiPriority.FOREGROUND),
    RECOMMENDATION(GeminiThinking.LOW, 16_000L, 34_000L, GeminiPriority.BACKGROUND),
    ADAPTIVE_SOUND(GeminiThinking.LOW, 12_000L, 25_000L, GeminiPriority.BACKGROUND),
    LYRICS(GeminiThinking.LOW, 24_000L, 48_000L, GeminiPriority.FOREGROUND),
    PULSE(GeminiThinking.MEDIUM, 23_000L, 47_000L, GeminiPriority.FOREGROUND)
}

internal class GeminiCooldowns(private val now: () -> Long = SystemClock::elapsedRealtime) {
    private data class Scope(val credential: String, val model: String?)
    private data class Gate(val failure: AssistantApiException, val until: Long)

    private val gates = LruCache<Scope, Gate>(64)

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

    @Synchronized
    fun clear(credential: String, model: String?) {
        gates.remove(Scope(credential, model))
    }
}

/**
 * Concurrency limiter that reserves capacity for foreground user-facing AI calls
 * and always dispatches queued foreground requests ahead of background work.
 */
internal class GeminiRequestScheduler(
    private val maxConcurrent: Int = 2,
    private val maxBackground: Int = 1
) {
    init {
        require(maxConcurrent >= 1)
        require(maxBackground in 0..maxConcurrent)
    }

    private data class Waiter(val priority: GeminiPriority, val continuation: CancellableContinuation<Unit>)

    private var activeTotal = 0
    private var activeBackground = 0
    private val foregroundWaiters = ArrayDeque<Waiter>()
    private val backgroundWaiters = ArrayDeque<Waiter>()

    suspend fun <T> withPermit(priority: GeminiPriority, block: suspend () -> T): T {
        acquire(priority)
        try {
            return block()
        } finally {
            release(priority)
        }
    }

    private suspend fun acquire(priority: GeminiPriority) {
        val immediate = synchronized(this) {
            if (canAcquireLocked(priority)) {
                activeTotal++
                if (priority == GeminiPriority.BACKGROUND) activeBackground++
                true
            } else {
                false
            }
        }
        if (immediate) return

        suspendCancellableCoroutine { continuation ->
            val waiter = Waiter(priority, continuation)
            continuation.invokeOnCancellation {
                synchronized(this) {
                    if (priority == GeminiPriority.FOREGROUND) foregroundWaiters.remove(waiter)
                    else backgroundWaiters.remove(waiter)
                }
            }
            val acquired = synchronized(this) {
                if (canAcquireLocked(priority)) {
                    activeTotal++
                    if (priority == GeminiPriority.BACKGROUND) activeBackground++
                    true
                } else {
                    val queue = if (priority == GeminiPriority.FOREGROUND) foregroundWaiters else backgroundWaiters
                    queue.addLast(waiter)
                    false
                }
            }
            if (acquired && continuation.isActive) {
                continuation.resume(Unit)
            } else if (acquired) {
                release(priority)
            }
        }
    }

    private fun canAcquireLocked(priority: GeminiPriority): Boolean =
        activeTotal < maxConcurrent &&
            (priority == GeminiPriority.FOREGROUND || (activeBackground < maxBackground && foregroundWaiters.isEmpty()))

    private fun release(priority: GeminiPriority) {
        val toResume = mutableListOf<Waiter>()
        synchronized(this) {
            activeTotal = (activeTotal - 1).coerceAtLeast(0)
            if (priority == GeminiPriority.BACKGROUND) {
                activeBackground = (activeBackground - 1).coerceAtLeast(0)
            }
            while (foregroundWaiters.isNotEmpty() && canAcquireLocked(GeminiPriority.FOREGROUND)) {
                val next = foregroundWaiters.removeFirst()
                if (!next.continuation.isActive) continue
                activeTotal++
                toResume.add(next)
            }
            while (backgroundWaiters.isNotEmpty() && canAcquireLocked(GeminiPriority.BACKGROUND)) {
                val next = backgroundWaiters.removeFirst()
                if (!next.continuation.isActive) continue
                activeTotal++
                activeBackground++
                toResume.add(next)
            }
        }
        toResume.forEach { waiter ->
            if (waiter.continuation.isActive) waiter.continuation.resume(Unit)
            else release(waiter.priority)
        }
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
    val apiStatus = error?.optString("status").orEmpty()

    val isKeyError = status == 401 || reasons.any { it.startsWith("API_KEY_") } ||
        (status == 403 && message.contains("API key was reported as leaked", ignoreCase = true))
    val isRegionError = (status == 400 || status == 403) &&
        (message.contains("location is not supported", ignoreCase = true) ||
            reasons.any { it == "LOCATION_NOT_SUPPORTED" || it == "REGION_NOT_SUPPORTED" })

    val reason = when {
        status == 429 -> AiFailure.QUOTA
        isKeyError -> AiFailure.KEY
        isRegionError -> AiFailure.REGION
        status in 400..499 -> AiFailure.MODEL
        else -> AiFailure.NETWORK
    }

    val modelScopedMessage = message.contains("not found for API version", ignoreCase = true) ||
        message.contains("is not supported for generateContent", ignoreCase = true) ||
        message.contains("model is deprecated", ignoreCase = true) ||
        message.contains("model has been retired", ignoreCase = true) ||
        message.contains("model is no longer available", ignoreCase = true) ||
        (status == 403 && message.contains("model", ignoreCase = true) &&
            (message.contains("not have access", ignoreCase = true) ||
                message.contains("permission denied for model", ignoreCase = true)))

    val modelUnavailable = reason == AiFailure.MODEL && (status == 404 ||
        ((status == 400 || status == 403) && (reasons.any { it in MODEL_UNAVAILABLE_CODES } || modelScopedMessage)))

    val capabilityIssue = if (reason == AiFailure.MODEL && !modelUnavailable && status == 400) {
        classifyCapabilityIssue(message)
    } else null

    val modelScopedQuota = reason == AiFailure.QUOTA && modelOnlyQuota(errorDetails, model)

    val detail = when (reason) {
        AiFailure.KEY -> AiErrorDetail.INVALID_KEY
        AiFailure.REGION -> AiErrorDetail.UNSUPPORTED_REGION
        AiFailure.QUOTA -> if (modelScopedQuota) AiErrorDetail.MODEL_QUOTA_EXHAUSTED else AiErrorDetail.QUOTA_EXHAUSTED
        AiFailure.MODEL -> when {
            modelUnavailable -> AiErrorDetail.BAD_MODEL
            capabilityIssue != null -> AiErrorDetail.UNSUPPORTED_CAPABILITY
            status == 403 || apiStatus == "PERMISSION_DENIED" -> AiErrorDetail.PERMISSION
            else -> AiErrorDetail.INVALID_REQUEST
        }
        AiFailure.NETWORK -> when (status) {
            503 -> AiErrorDetail.OVERLOADED
            500, 502, 504 -> AiErrorDetail.SERVER_ERROR
            else -> AiErrorDetail.NETWORK_IO
        }
        AiFailure.RESPONSE -> AiErrorDetail.NONE
    }

    val retryDelay = errorDetails.asSequence().filter { it.optString("@type") == RETRY_INFO }
        .mapNotNull { it.optString("retryDelay").takeIf { value -> value.endsWith('s') }?.dropLast(1)?.toDoubleOrNull() }
        .filter { it.isFinite() && it >= 0 }.map { ceil(it).toLong() }.maxOrNull()
    val headerDelay = parseRetryAfter(retryAfter, now)
    val wait = listOfNotNull(retryDelay, headerDelay, dailyQuotaDelay(reason, errorDetails, now)).maxOrNull()
    return AssistantApiException(reason, status, wait, modelScopedQuota, modelUnavailable, detail, capabilityIssue)
}

internal fun geminiTransportFailure(error: IOException): AssistantApiException {
    val detail = when (error) {
        is SocketTimeoutException, is InterruptedIOException -> AiErrorDetail.TIMEOUT
        is UnknownHostException -> AiErrorDetail.DNS
        is SSLException -> AiErrorDetail.TLS
        is ConnectException, is SocketException, is EOFException -> AiErrorDetail.CONNECTION_RESET
        else -> AiErrorDetail.NETWORK_IO
    }
    return AssistantApiException(AiFailure.NETWORK, detail = detail)
}

private fun classifyCapabilityIssue(message: String): ModelCapabilityIssue? {
    val normalized = message.lowercase()
    return when {
        "thinkingconfig" in normalized || "thinking_config" in normalized ||
            "thinkinglevel" in normalized || "thinking_level" in normalized ||
            ("thinking" in normalized && ("not supported" in normalized || "unknown name" in normalized ||
                "not enabled" in normalized || "invalid value" in normalized || "budget" in normalized)) ->
            ModelCapabilityIssue.THINKING_UNSUPPORTED
        "responseformat" in normalized || "response_format" in normalized ->
            ModelCapabilityIssue.RESPONSE_FORMAT_UNSUPPORTED
        "responseschema" in normalized || "response_schema" in normalized ||
            "responsemimetype" in normalized || "response_mime_type" in normalized ||
            "json mode is not enabled" in normalized || "structured output" in normalized ||
            "controlled generation" in normalized ->
            ModelCapabilityIssue.STRUCTURED_OUTPUT_UNSUPPORTED
        else -> null
    }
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

internal val AssistantApiException.retryableTransportFailure: Boolean
    get() = reason == AiFailure.NETWORK && httpStatus == null && when (detail) {
        AiErrorDetail.TIMEOUT, AiErrorDetail.CONNECTION_RESET, AiErrorDetail.DNS -> true
        else -> false
    }
