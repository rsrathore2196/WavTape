package com.example.connections

import com.example.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal class LastFmException(val code: Int) : IOException("Last.fm request failed ($code)")
internal class LastFmConfigurationException : IllegalStateException("Last.fm sign-in is unavailable in this build")

internal data class LastFmAppCredentials(val apiKey: String, val secret: String) {
    val configured get() = apiKey.isNotBlank() && secret.isNotBlank() &&
        apiKey != "MY_LASTFM_API_KEY" && secret != "MY_LASTFM_SECRET"
    override fun toString() = "LastFmAppCredentials(configured=$configured)"
}

internal data class LastFmAuthRequest(
    val connection: LastFmConnection,
    val token: String,
    val authUrl: String
) {
    override fun toString() = "LastFmAuthRequest(ready=true)"
}

internal fun isValidLastFmToken(token: String): Boolean =
    token.length in 1..256 && token.none { it <= ' ' || it > '~' }

internal fun lastFmSignature(parameters: Map<String, String>, secret: String): String {
    val value = parameters.filterKeys { it !in setOf("format", "callback", "api_sig") }.toSortedMap()
        .entries.joinToString("") { it.key + it.value } + secret
    return MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

internal object LastFmClient {
    const val ERROR_TOKEN_UNAUTHORIZED = 14
    const val ERROR_TOKEN_EXPIRED = 15
    const val DEFAULT_POLL_MS = 2_500L
    const val DEFAULT_MAX_BACKOFF_MS = 30_000L
    const val DEFAULT_MAX_TRANSIENT_RETRIES = 6
    const val DEFAULT_AUTH_TIMEOUT_MS = 10 * 60_000L

    private val TRANSIENT_API_CODES = setOf(8, 11, 16)
    private const val API_ENDPOINT = "https://ws.audioscrobbler.com/2.0/"
    private const val AUTH_ENDPOINT = "https://www.last.fm/api/auth/"

    private val http by lazy {
        OkHttpClient.Builder()
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    internal fun appCredentials() = LastFmAppCredentials(BuildConfig.LASTFM_API_KEY, BuildConfig.LASTFM_SECRET)

    internal fun resolveCredentials(
        previous: LastFmConnection,
        credentials: LastFmAppCredentials = appCredentials()
    ): LastFmAppCredentials =
        credentials.takeIf { it.configured }
            ?: LastFmAppCredentials(previous.apiKey, previous.secret).takeIf { it.configured }
            ?: throw LastFmConfigurationException()

    internal fun authUrl(apiKey: String, token: String): String {
        require(apiKey.isNotBlank() && isValidLastFmToken(token)) { "Invalid Last.fm authorization parameters" }
        return AUTH_ENDPOINT.toHttpUrl().newBuilder()
            .addQueryParameter("api_key", apiKey)
            .addQueryParameter("token", token)
            .build()
            .toString()
    }

    /** Requests a temporary authorization token and builds the official Last.fm browser authorization URL. */
    suspend fun requestAuthToken(
        previous: LastFmConnection,
        credentials: LastFmAppCredentials = appCredentials(),
        client: OkHttpClient = http
    ): LastFmAuthRequest {
        val app = resolveCredentials(previous, credentials)
        val connection = previous.copy(apiKey = app.apiKey, secret = app.secret)
        val result = call(connection, "auth.getToken", client = client)
        val token = (result.opt("token") as? String)?.trim()?.takeIf(::isValidLastFmToken)
            ?: throw IOException("Missing Last.fm authorization token")
        return LastFmAuthRequest(connection, token, authUrl(app.apiKey, token))
    }

    /** Exchanges an approved authorization token for a persistent Last.fm session. */
    suspend fun getSession(
        token: String,
        previous: LastFmConnection,
        credentials: LastFmAppCredentials = appCredentials(),
        client: OkHttpClient = http
    ): LastFmConnection {
        val cleaned = token.trim()
        require(isValidLastFmToken(cleaned)) { "Invalid Last.fm authorization token" }
        val app = resolveCredentials(previous, credentials)
        val connection = previous.copy(apiKey = app.apiKey, secret = app.secret)
        val result = call(connection, "auth.getSession", mapOf("token" to cleaned), client)
        val session = result.optJSONObject("session") ?: throw IOException("Missing Last.fm session")
        val key = (session.opt("key") as? String)?.trim()
            ?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }
            ?: throw IOException("Missing Last.fm session")
        val name = (session.opt("name") as? String)?.trim()
            ?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }
            ?: throw IOException("Missing Last.fm account")
        return connection.copy(session = key, username = name, pendingToken = "")
    }

    /**
     * Polls Last.fm's `auth.getSession` until the user approves [token] on the authorization webpage.
     * Retries only on explicit authorization-pending (code 14) or bounded temporary network/server errors.
     * Expired tokens, permanent API/HTTP 4xx errors, TLS errors, and malformed responses stop immediately.
     */
    suspend fun awaitSession(
        token: String,
        previous: LastFmConnection,
        pollMs: Long = DEFAULT_POLL_MS,
        timeoutMs: Long = DEFAULT_AUTH_TIMEOUT_MS,
        maxTransientRetries: Int = DEFAULT_MAX_TRANSIENT_RETRIES,
        credentials: LastFmAppCredentials = appCredentials(),
        client: OkHttpClient = http,
        now: () -> Long = System::currentTimeMillis,
        ask: suspend (String) -> LastFmConnection = { getSession(it, previous, credentials, client) }
    ): LastFmConnection {
        val cleaned = token.trim()
        require(isValidLastFmToken(cleaned)) { "Invalid Last.fm authorization token" }
        require(pollMs >= 0L && timeoutMs >= 0L && maxTransientRetries >= 0) { "Invalid Last.fm polling parameters" }
        val deadline = now() + timeoutMs
        var consecutiveTransientFailures = 0
        while (true) {
            try {
                return ask(cleaned)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                if (!isAwaitingApproval(failure)) throw failure
                val waitMs = if (failure is LastFmException && failure.code == ERROR_TOKEN_UNAUTHORIZED) {
                    consecutiveTransientFailures = 0
                    pollMs
                } else {
                    consecutiveTransientFailures++
                    if (consecutiveTransientFailures > maxTransientRetries) throw failure
                    val factor = 1L shl (consecutiveTransientFailures - 1).coerceAtMost(4)
                    minOf(DEFAULT_MAX_BACKOFF_MS, pollMs * factor)
                }
                if (now() + waitMs > deadline) throw LastFmException(ERROR_TOKEN_EXPIRED)
                delay(waitMs)
            }
        }
    }

    /**
     * Returns true only when [failure] explicitly means authorization is still pending (code 14)
     * or represents a genuinely temporary, recoverable network or server error.
     * Generic [IOException] (such as malformed/empty responses), SSL failures, and permanent 4xx/API errors return false.
     */
    internal fun isAwaitingApproval(failure: Throwable?): Boolean {
        if (failure == null || failure is CancellationException) return false
        if (failure is LastFmException) {
            return failure.code == ERROR_TOKEN_UNAUTHORIZED ||
                failure.code in TRANSIENT_API_CODES ||
                failure.code in 500..599
        }
        return isRetryableNetworkFailure(failure)
    }

    private fun isRetryableNetworkFailure(failure: Throwable): Boolean = when (failure) {
        is SocketTimeoutException,
        is InterruptedIOException,
        is ConnectException,
        is SocketException,
        is UnknownHostException,
        is EOFException -> true
        else -> false
    }

    suspend fun call(
        connection: LastFmConnection,
        method: String,
        extra: Map<String, String> = emptyMap(),
        client: OkHttpClient = http
    ): JSONObject = withContext(Dispatchers.IO) {
        if (connection.apiKey.isBlank() || connection.secret.isBlank()) throw LastFmConfigurationException()
        val params = mutableMapOf("api_key" to connection.apiKey, "method" to method).apply {
            if (method.startsWith("track.")) put("sk", connection.session)
            putAll(extra)
        }
        val body = FormBody.Builder().apply {
            params.forEach { (key, value) -> add(key, value) }
            add("api_sig", lastFmSignature(params, connection.secret))
            add("format", "json")
        }.build()
        val request = Request.Builder()
            .url(API_ENDPOINT)
            .post(body)
            .header("User-Agent", "WavTape")
            .build()
        client.newCall(request).execute().use { response ->
            val payload = response.body.string()
            // Inspect Last.fm's JSON error body before HTTP status: refusals such as
            // unapproved tokens arrive with HTTP 403 and a numeric Last.fm error code.
            val root = try {
                if (payload.isNotBlank()) JSONObject(payload) else null
            } catch (_: JSONException) {
                null
            }
            if (root != null && root.has("error")) throw LastFmException(root.optInt("error"))
            if (!response.isSuccessful) throw LastFmException(response.code)
            root ?: throw IOException("Empty Last.fm response")
        }
    }
}

internal fun shouldScrobble(durationMs: Long, listenedMs: Long, minimumSeconds: Int, percent: Int, seconds: Int): Boolean {
    if (durationMs <= minimumSeconds.coerceAtLeast(30) * 1000L) return false
    val threshold = minOf(durationMs * percent.coerceIn(1, 100) / 100, seconds.coerceAtLeast(30) * 1000L)
    return listenedMs.coerceAtLeast(0) >= threshold
}
