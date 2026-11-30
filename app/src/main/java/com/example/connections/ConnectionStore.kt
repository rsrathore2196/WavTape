package com.example.connections

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.example.data.remote.YouTubeAudioStreamService
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal enum class RecommendationProvider { YOUTUBE_MUSIC, SPOTIFY, WAVTAPE_AI }
internal enum class AssistantVoice { FEMALE, MALE }

internal data class AssistantConnection(
    val key: String = "",
    val revision: String = "",
    val enabled: Boolean = false,
    val voice: AssistantVoice = AssistantVoice.FEMALE,
    val verified: Boolean = false,
    val wakeWordEnabled: Boolean = false,
    val volumeShortcutEnabled: Boolean = false
) {
    val connected get() = key.isNotBlank() && verified && revision.isNotBlank()
    val available get() = enabled && connected
    val wakeWordRevision get() = revision.takeIf { available && wakeWordEnabled }
    val volumeShortcutAvailable get() = available && volumeShortcutEnabled
    override fun toString() = "AssistantConnection(connected=$connected, enabled=$enabled)"
}

internal data class YouTubeConnection(val id: String, val name: String, val cookie: String,
    val visitor: String = "", val dataSyncId: String = "", val authUser: String = "0",
    val historySyncEnabled: Boolean = false) {
    override fun toString() = "YouTubeConnection(connected)"
}
internal data class SpotifyConnection(val cookie: String, val bearer: String, val expiresAt: Long,
    val name: String = "Spotify", val clientToken: String = "", val connectionId: String = "") {
    override fun toString() = "SpotifyConnection(connected)"
}
internal data class LastFmConnection(val apiKey: String = "", val secret: String = "", val session: String = "",
    val username: String = "", val enabled: Boolean = true, val nowPlaying: Boolean = true,
    val primaryArtistOnly: Boolean = true, val minDurationSeconds: Int = 30,
    val thresholdPercent: Int = 50, val thresholdSeconds: Int = 240, val pendingToken: String = "") {
    val connected get() = session.isNotBlank()
    override fun toString() = "LastFmConnection(connected=$connected)"
}
internal data class ConnectionState(val youtube: List<YouTubeConnection> = emptyList(), val selectedYouTube: String = "",
    val spotify: SpotifyConnection? = null, val lastFm: LastFmConnection = LastFmConnection(),
    val recommendationProvider: RecommendationProvider = RecommendationProvider.YOUTUBE_MUSIC,
    val assistant: AssistantConnection = AssistantConnection()) {
    val activeYouTube get() = youtube.firstOrNull { it.id == selectedYouTube }

    fun withAvailableProvider(): ConnectionState {
        val available = when (recommendationProvider) {
            RecommendationProvider.YOUTUBE_MUSIC -> true
            RecommendationProvider.SPOTIFY -> spotify != null
            RecommendationProvider.WAVTAPE_AI -> assistant.available
        }
        return if (available) this else copy(recommendationProvider = RecommendationProvider.YOUTUBE_MUSIC)
    }
}

/** Authentication material is encrypted with the device Keystore and excluded from backups. */
internal class ConnectionStore internal constructor(context: Context) {
    private val context = context.applicationContext
    private val lock = Mutex()
    @Volatile private var loaded = false
    private var encrypted: android.content.SharedPreferences? = null
    private val _state = MutableStateFlow(ConnectionState())
    val state = _state.asStateFlow()
    private val profileScope by lazy { CoroutineScope(SupervisorJob() + AppDispatchers.Io) }

    /** Load existing preferences for a headless backup without creating a connection store. */
    internal suspend fun savedLastFmPreferences(): LastFmConnection = withContext(AppDispatchers.Io) {
        if (!loaded && context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.isNotEmpty()) load()
        _state.value.lastFm
    }

    suspend fun load(): Unit = withContext(AppDispatchers.Io) {
        if (loaded) return@withContext
        lock.withLock {
            if (loaded) return@withLock
            val master = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            val prefs = EncryptedSharedPreferences.create(context, PREFS, master,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
            val root = JSONObject(prefs.getString("connections", "{}") ?: "{}")
            val youtube = root.optJSONArray("youtube") ?: JSONArray()
            val sessions = (0 until youtube.length()).map { index -> youtube.getJSONObject(index).let {
                YouTubeConnection(it.getString("id"), it.getString("name"), it.getString("cookie"),
                    it.optString("visitor"), it.optString("sync"), it.optString("user", "0"), it.optBoolean("historySync")) } }
            val spotify = root.optJSONObject("spotify")?.let { SpotifyConnection(it.getString("cookie"),
                it.optString("bearer"), it.optLong("expires"), it.optString("name", "Spotify"), it.optString("client"),
                it.optString("connectionId").ifBlank { digest(it.getString("cookie")) }) }
            val fm = root.optJSONObject("lastfm") ?: JSONObject()
            val lastFm = LastFmConnection(fm.optString("key"), fm.optString("secret"), fm.optString("session"),
                fm.optString("name"), fm.optBoolean("enabled", true), fm.optBoolean("now", true), fm.optBoolean("primary", true),
                fm.optInt("min", 30), fm.optInt("percent", 50), fm.optInt("seconds", 240), fm.optString("pending"))
            encrypted = prefs
            val provider = RecommendationProvider.entries.firstOrNull { it.name == root.optString("recommendationProvider") }
                ?: RecommendationProvider.YOUTUBE_MUSIC
            val ai = root.optJSONObject("assistant") ?: JSONObject()
            val voice = AssistantVoice.entries.firstOrNull { it.name == ai.optString("voice") } ?: AssistantVoice.FEMALE
            val assistant = AssistantConnection(ai.optString("key"), ai.optString("revision"), ai.optBoolean("enabled"),
                voice, ai.optBoolean("verified"), ai.optBoolean("wakeWordEnabled"), ai.optBoolean("volumeShortcutEnabled"))
            publish(ConnectionState(sessions, root.optString("active"), spotify, lastFm, provider, assistant).withAvailableProvider())
            loaded = true
        }
    }
    suspend fun change(transform: (ConnectionState) -> ConnectionState) = withContext(Dispatchers.IO) {
        load()
        lock.withLock {
            val next = transform(_state.value).withAvailableProvider()
            if (next == _state.value) return@withLock
            val fm = next.lastFm
            val root = JSONObject().put("active", next.selectedYouTube)
                .put("recommendationProvider", next.recommendationProvider.name)
                .put("youtube", JSONArray(next.youtube.map { JSONObject().put("id", it.id).put("name", it.name)
                    .put("cookie", it.cookie).put("visitor", it.visitor).put("sync", it.dataSyncId).put("user", it.authUser)
                    .put("historySync", it.historySyncEnabled) }))
                .put("lastfm", JSONObject().put("key", fm.apiKey).put("secret", fm.secret).put("session", fm.session)
                    .put("name", fm.username).put("enabled", fm.enabled).put("now", fm.nowPlaying).put("primary", fm.primaryArtistOnly)
                    .put("min", fm.minDurationSeconds).put("percent", fm.thresholdPercent).put("seconds", fm.thresholdSeconds)
                    .put("pending", fm.pendingToken))
            next.assistant.let { root.put("assistant", JSONObject().put("key", it.key).put("revision", it.revision)
                .put("enabled", it.enabled).put("verified", it.verified).put("voice", it.voice.name)
                .put("wakeWordEnabled", it.wakeWordEnabled).put("volumeShortcutEnabled", it.volumeShortcutEnabled)) }
            next.spotify?.let { root.put("spotify", JSONObject().put("cookie", it.cookie).put("bearer", it.bearer)
                .put("expires", it.expiresAt).put("name", it.name).put("client", it.clientToken).put("connectionId", it.connectionId)) }
            check(encrypted!!.edit().putString("connections", root.toString()).commit()) { "Could not save connection" }
            publish(next)
        }
    }
    private fun publish(next: ConnectionState) {
        val yt = next.activeYouTube
        YouTubeAudioStreamService.setDiscoveryConnection(yt?.cookie, yt?.visitor, yt?.dataSyncId, yt?.authUser)
        _state.value = next
    }
    suspend fun addYouTube(name: String, cookie: String, visitor: String, sync: String, user: String): YouTubeConnection {
        val signInCookie = youTubeSignInCookie(cookie)
        require(signInCookie.isNotBlank()) { "The sign-in session is not ready yet" }
        val identity = digest(sync.ifBlank { "$signInCookie|$user" })
        val session = YouTubeConnection(identity, name.ifBlank { "YouTube Music" }, cookie, visitor, sync, user)
        change { current ->
            val prior = current.youtube.firstOrNull { it.id == identity }
            current.copy(youtube = current.youtube.filterNot { it.id == identity } +
                session.copy(historySyncEnabled = prior?.historySyncEnabled == true), selectedYouTube = identity)
        }
        return state.value.youtube.firstOrNull { it.id == identity } ?: session
    }

    /** Account details are optional and must never hold the sign-in window open. */
    fun refreshYouTubeProfileName(session: YouTubeConnection) {
        profileScope.launch {
            try {
                val snapshot = YouTubeAudioStreamService.discoveryAccountSession()
                if (state.value.activeYouTube != session || snapshot?.cookie != session.cookie) return@launch
                val expected = YouTubeAudioStreamService.accountIdentity(snapshot)
                val name = withTimeoutOrNull(10_000L) {
                    val response = YouTubeAudioStreamService.discoveryResponseWithIdentity("accountMenu", "", "US", includeAccount = true)
                    if (response.accountIdentity == expected) youtubeProfileName(JSONObject(response.body)) else null
                }
                if (name.isNullOrBlank() || name == session.name) return@launch
                change { current ->
                    if (current.activeYouTube != session) current else current.copy(youtube = current.youtube.map {
                        if (it.id == session.id) it.copy(name = name) else it
                    })
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* The stored session remains usable. */ }
        }
    }
    companion object {
        const val PREFS = "account_connections_secure"
        @android.annotation.SuppressLint("StaticFieldLeak") // Constructor retains only applicationContext.
        @Volatile private var instance: ConnectionStore? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: ConnectionStore(context.applicationContext).also { instance = it }
        }
        fun cookieValue(cookie: String, name: String): String = cookie.split(';').firstOrNull {
            it.substringBefore('=').trim() == name }?.substringAfter('=', "")?.trim().orEmpty()
        fun youTubeSignInCookie(cookie: String): String =
            cookieValue(cookie, "SAPISID").ifBlank { cookieValue(cookie, "__Secure-3PAPISID") }
                .ifBlank { cookieValue(cookie, "__Secure-1PAPISID") }
        fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}
