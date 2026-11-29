package com.example.connections

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.data.cache.HomeCacheIdentity
import com.example.data.local.AppLanguage
import com.example.data.local.ListeningSnapshot
import com.example.data.local.UserProfilePreferences
import com.example.data.model.MusicTrack
import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.remote.catalogRequest
import com.example.performance.AppDispatchers
import com.example.recommendation.DiscoveryRequestCoordinator
import com.example.recommendation.matchYouTubeRecording
import com.example.recommendation.recoverMetadata
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** The service's listening clock owns eligibility. This worker only submits measured plays. */
internal class YouTubeHistorySync(
    context: Context,
    private val accounts: StateFlow<ConnectionState> = ConnectionStore.get(context).state,
    dispatcher: CoroutineDispatcher = AppDispatchers.Io,
    private val transport: (suspend (YouTubeConnection, MusicTrack) -> Unit)? = null
) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val revision = AtomicLong()
    private val pending = mutableSetOf<Job>()
    private val http by lazy { OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(8, TimeUnit.SECONDS).build() }
    private val random by lazy { SecureRandom() }
    private data class Consent(val occurrence: String, val account: YouTubeConnection, val revision: Long)
    private var consent: Consent? = null
    private var sent = false

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var active = enabledAccount()
            accounts.map { enabledAccount(it) }.distinctUntilChanged().collect { next ->
                if (active == next) return@collect
                active = next
                revision.incrementAndGet()
                synchronized(pending) { pending.toList().forEach(Job::cancel) }
            }
        }
    }

    private fun enabledAccount(state: ConnectionState = accounts.value): YouTubeConnection? =
        state.activeYouTube?.takeIf { it.historySyncEnabled }?.copy(name = "")

    fun onOccurrence(track: MusicTrack?, occurrence: String) {
        val account = enabledAccount()
        consent = if (track != null && account != null) Consent(occurrence, account, revision.get()) else null
        sent = false
    }

    fun accept(snapshot: ListeningSnapshot) {
        val accepted = consent ?: return
        if (sent || accepted.occurrence != snapshot.occurrence || !active(accepted) ||
            snapshot.listenedMs < historySyncThreshold(snapshot.track.durationMs)) return
        sent = true
        val job = scope.launch(start = CoroutineStart.LAZY) {
            recoverMetadata {
                withTimeoutOrNull(15_000L) {
                    if (!active(accepted)) return@withTimeoutOrNull
                    val sender = transport
                    if (sender != null) sender(accepted.account, snapshot.track)
                    else submit(accepted, snapshot.track)
                }
            }
        }
        synchronized(pending) {
            if (pending.size >= 2 || !active(accepted)) job.cancel()
            else {
                pending += job
                job.invokeOnCompletion { synchronized(pending) { pending.remove(job) } }
                job.start()
            }
        }
    }

    private fun active(accepted: Consent) = accepted.revision == revision.get() && enabledAccount() == accepted.account

    private fun online(): Boolean {
        val manager = app.getSystemService(ConnectivityManager::class.java) ?: return false
        return manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private suspend fun submit(accepted: Consent, track: MusicTrack) {
        if (!online() || !active(accepted) || track.genre.equals("Podcast", true)) return
        val region = HomeCacheIdentity.region(UserProfilePreferences.getUserProfile(app))
        val language = AppLanguage.catalogTag
        val video = YouTubeAudioStreamService.videoIdFromReference(track.id, track.audioUrl)
            ?: matchYouTubeRecording(track, region, language)?.id?.removePrefix("yt_")
            ?: return
        if (!active(accepted) || !online()) return
        val account = accepted.account
        val session = YouTubeAudioStreamService.discoveryConnection(account.cookie, account.visitor, account.dataSyncId, account.authUser)
        val tracking = DiscoveryRequestCoordinator.network {
            JSONObject(YouTubeAudioStreamService.connectedDiscoveryResponse(session, "historyTracking", video,
                countryCode = region, languageCode = language))
        }
        if (tracking.optJSONObject("videoDetails")?.optString("videoId") != video) return
        val base = tracking.optJSONObject("playbackTracking")?.optJSONObject("videostatsPlaybackUrl")?.optString("baseUrl")
        val url = youtubeHistoryTrackingUrl(base, newNonce()) ?: return

        DiscoveryRequestCoordinator.network {
            if (!active(accepted) || !online()) return@network
            val timestamp = System.currentTimeMillis() / 1000L
            val hash = MessageDigest.getInstance("SHA-1")
                .digest("$timestamp ${session.sapisid} https://music.youtube.com".toByteArray())
                .joinToString("") { "%02x".format(it) }
            val request = Request.Builder().url(url)
                .header("Cookie", account.cookie).header("Authorization", "SAPISIDHASH ${timestamp}_$hash")
                .header("Origin", "https://music.youtube.com").header("X-Origin", "https://music.youtube.com")
                .header("Referer", "https://music.youtube.com/").header("User-Agent", "Mozilla/5.0")
                .header("X-Goog-AuthUser", account.authUser)
                .apply {
                    account.dataSyncId.takeIf(String::isNotBlank)?.let { header("X-Goog-PageId", it) }
                    account.visitor.takeIf(String::isNotBlank)?.let { header("X-Goog-Visitor-Id", it) }
                }.build()
            // A response or timeout does not prove exactly-once delivery. Never retry a submitted ping.
            http.catalogRequest(request, 8_192L)
        }
    }

    private fun newNonce(): String = buildString(16) {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"
        repeat(16) { append(alphabet[random.nextInt(alphabet.length)]) }
    }

    fun close() { scope.cancel() }
}

internal fun historySyncThreshold(durationMs: Long) =
    if (durationMs <= 0L) 90_000L else (durationMs / 2).coerceIn(30_000L, 240_000L)

internal fun youtubeHistoryTrackingUrl(base: String?, nonce: String): HttpUrl? {
    val url = base?.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null ||
        url.host !in setOf("s.youtube.com", "www.youtube.com", "music.youtube.com") || url.encodedPath != "/api/stats/playback") return null
    return url.newBuilder().setQueryParameter("ver", "2").setQueryParameter("c", "WEB_REMIX")
        .setQueryParameter("cpn", nonce).build()
}
