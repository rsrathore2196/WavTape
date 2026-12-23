package com.example.jam

import androidx.compose.runtime.Immutable
import com.example.data.model.MusicTrack
import com.example.data.model.isLocalAudioFile
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import kotlin.math.roundToLong

object JamConfig {
    const val DEFAULT_BASE_URL = "https://wavtape-jam-backend.vercel.app"
    const val PROTOCOL_VERSION = 1
    const val MAX_PARTICIPANTS = 5
    const val MAX_QUEUE_ITEMS = 100
    const val MAX_CHAT_HISTORY = 50
    const val MAX_CHAT_LENGTH = 500
    const val MAX_DISPLAY_NAME_LENGTH = 32
    const val ROOM_CODE_LENGTH = 6
    const val DRIFT_TOLERANCE_MS = 350L
    const val DEFAULT_HEARTBEAT_INTERVAL_MS = 25_000L
    const val DEFAULT_SYNC_CHECK_INTERVAL_MS = 15_000L
    const val CLOCK_SYNC_INTERVAL_MS = 60_000L
    const val DEFAULT_SCHEDULE_LEAD_MS = 600
    const val RECONNECT_BASE_MS = 1_000L
    const val RECONNECT_MAX_MS = 20_000L
    const val TOKEN_REFRESH_MARGIN_MS = 120_000L
    const val ROOM_CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    const val WEBSOCKET_PATH = "/api/jam/websocket"
    const val INVITE_LINK_BASE = "https://wavtape-jam-backend.vercel.app/invite/"
    const val APP_INVITE_SCHEME = "wavtape"
    const val APP_INVITE_HOST = "jam"
}

enum class JamRoomMode(val wireValue: String) {
    HOST_ONLY("host_only"),
    COLLABORATIVE("collaborative");

    companion object {
        fun fromWire(value: String?): JamRoomMode =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: HOST_ONLY
    }
}

enum class JamRoomStatus(val wireValue: String) {
    ACTIVE("active"),
    CLOSED("closed");

    companion object {
        fun fromWire(value: String?): JamRoomStatus =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: ACTIVE
    }
}

enum class JamRole(val wireValue: String, val weight: Int) {
    PARTICIPANT("participant", 1),
    CO_HOST("co_host", 2),
    HOST("host", 3);

    companion object {
        fun fromWire(value: String?): JamRole =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: PARTICIPANT
    }
}

enum class JamConnectionState(val wireValue: String) {
    ONLINE("online"),
    RECONNECTING("reconnecting"),
    OFFLINE("offline");

    companion object {
        fun fromWire(value: String?): JamConnectionState =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: OFFLINE
    }
}

enum class JamPlaybackStatus(val wireValue: String) {
    IDLE("idle"),
    PLAYING("playing"),
    PAUSED("paused"),
    BUFFERING("buffering");

    companion object {
        fun fromWire(value: String?): JamPlaybackStatus =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: IDLE
    }
}

enum class JamTrackResolutionStatus(val wireValue: String) {
    RESOLVED("resolved"),
    UNAVAILABLE("unavailable"),
    REGION_RESTRICTED("region_restricted"),
    LOCAL_ONLY("local_only"),
    ERROR("error");

    companion object {
        fun fromWire(value: String?): JamTrackResolutionStatus =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: ERROR
    }
}

enum class JamAction {
    PLAYBACK_CONTROL,
    QUEUE_ADD,
    QUEUE_REORDER,
    QUEUE_REMOVE,
    QUEUE_CLEAR,
    QUEUE_SKIP,
    CHAT_SEND,
    INVITE_ROTATE,
    ROOM_SET_MODE,
    ROOM_CLOSE,
    PARTICIPANT_SET_ROLE,
    PARTICIPANT_KICK
}

/** Kotlin mirror of backend src/auth/permissions.ts (server remains authoritative). */
object JamPermissions {
    fun hasPermission(
        actorRole: JamRole,
        mode: JamRoomMode,
        action: JamAction,
        targetRole: JamRole? = null
    ): Boolean = when (action) {
        JamAction.CHAT_SEND -> true
        JamAction.PLAYBACK_CONTROL,
        JamAction.QUEUE_SKIP,
        JamAction.QUEUE_REORDER,
        JamAction.QUEUE_REMOVE,
        JamAction.QUEUE_ADD -> actorRole == JamRole.HOST || actorRole == JamRole.CO_HOST || mode == JamRoomMode.COLLABORATIVE
        JamAction.QUEUE_CLEAR,
        JamAction.INVITE_ROTATE -> actorRole == JamRole.HOST || actorRole == JamRole.CO_HOST
        JamAction.ROOM_SET_MODE,
        JamAction.ROOM_CLOSE,
        JamAction.PARTICIPANT_SET_ROLE -> actorRole == JamRole.HOST
        JamAction.PARTICIPANT_KICK -> when {
            targetRole == null -> actorRole == JamRole.HOST || actorRole == JamRole.CO_HOST
            actorRole == JamRole.HOST -> targetRole != JamRole.HOST
            actorRole == JamRole.CO_HOST -> targetRole.weight < JamRole.CO_HOST.weight
            else -> false
        }
    }
}

@Immutable
data class JamTrackDescriptor(
    val trackId: String,
    val provider: String,
    val providerTrackId: String? = null,
    val isrc: String? = null,
    val title: String,
    val artists: List<String>,
    val album: String? = null,
    val durationMs: Long? = null,
    val artworkUrl: String? = null,
    val explicit: Boolean? = null,
    val year: Int? = null,
    val localOnly: Boolean? = null,
    val externalIds: Map<String, String>? = null
) {
    val artistDisplay: String get() = artists.joinToString(", ")
}

@Immutable
data class JamParticipantTrackResolution(
    val trackId: String,
    val status: JamTrackResolutionStatus,
    val reason: String? = null,
    val updatedAt: Long = 0L
)

@Immutable
data class JamParticipant(
    val id: String,
    val displayName: String,
    val role: JamRole,
    val joinedAt: Long = 0L,
    val lastSeenAt: Long = 0L,
    val connectionState: JamConnectionState = JamConnectionState.ONLINE,
    val trackResolution: JamParticipantTrackResolution? = null
)

@Immutable
data class JamPlaybackState(
    val status: JamPlaybackStatus = JamPlaybackStatus.IDLE,
    val track: JamTrackDescriptor? = null,
    val positionMs: Long = 0L,
    val positionAnchorServerMs: Long = 0L,
    val scheduledStartServerMs: Long? = null,
    val playbackRate: Float = 1f,
    val revision: Int = 0,
    val updatedBy: String? = null,
    val lastCommandId: String? = null,
    val updatedAt: Long = 0L
)

@Immutable
data class JamQueueAddedBy(
    val participantId: String,
    val displayName: String
)

@Immutable
data class JamQueueItem(
    val itemId: String,
    val track: JamTrackDescriptor,
    val addedBy: JamQueueAddedBy,
    val addedAt: Long = 0L
)

@Immutable
data class JamQueueState(
    val revision: Int = 0,
    val items: List<JamQueueItem> = emptyList()
)

@Immutable
data class JamRoomSnapshot(
    val code: String,
    val status: JamRoomStatus,
    val mode: JamRoomMode,
    val requireInvite: Boolean,
    val inviteId: String,
    val hostId: String,
    val version: Int,
    val seq: Int,
    val createdAt: Long,
    val updatedAt: Long,
    val expiresAt: Long,
    val maxParticipants: Int = JamConfig.MAX_PARTICIPANTS,
    val participantCount: Int,
    val participants: List<JamParticipant>,
    val playback: JamPlaybackState,
    val queue: JamQueueState,
    val serverTimeMs: Long
)

@Immutable
data class JamInvitePreview(
    val inviteId: String,
    val mode: JamRoomMode,
    val participantCount: Int,
    val maxParticipants: Int,
    val isFull: Boolean,
    val status: JamRoomStatus,
    val hasCurrentTrack: Boolean,
    val currentTrackTitle: String? = null
)

@Immutable
data class JamChatMessage(
    val id: String,
    val roomCode: String,
    val participantId: String,
    val displayName: String,
    val role: JamRole,
    val text: String,
    val createdAt: Long
)

data class JamEventEnvelope(
    val seq: Int,
    val version: Int,
    val type: String,
    val roomCode: String,
    val serverTimeMs: Long,
    val actorId: String? = null,
    val clientCommandId: String? = null,
    val payload: JSONObject = JSONObject()
)

data class JamReplayResult(
    val events: List<JamEventEnvelope>,
    val gapDetected: Boolean,
    val latestSeq: Int
)

data class JamDriftEvaluation(
    val inSync: Boolean,
    val reason: String,
    val driftMs: Long,
    val authoritativePositionMs: Long,
    val serverTimeMs: Long,
    val trackId: String?,
    val status: JamPlaybackStatus,
    val playbackRate: Float,
    val scheduledStartServerMs: Long?,
    val revision: Int
)

data class JamRoomAuthResponse(
    val room: JamRoomSnapshot,
    val participant: JamParticipant,
    val token: String,
    val tokenExpiresAt: Long,
    val websocketPath: String = JamConfig.WEBSOCKET_PATH
) {
    override fun toString(): String = "JamRoomAuthResponse(room=${room.code}, role=${participant.role})"
}

data class JamRoomStateResponse(
    val room: JamRoomSnapshot,
    val participant: JamParticipant,
    val replay: JamReplayResult? = null,
    val chatHistory: List<ChatMessageWrapper>? = null
) {
    data class ChatMessageWrapper(val message: JamChatMessage)
}

data class JamTokenRefreshResponse(
    val token: String,
    val tokenExpiresAt: Long,
    val role: JamRole
) {
    override fun toString(): String = "JamTokenRefreshResponse(role=$role, expiresAt=$tokenExpiresAt)"
}

data class JamRotateInviteResponse(
    val inviteId: String,
    val room: JamRoomSnapshot
)

data class JamLeaveResponse(
    val left: Boolean,
    val newHostId: String?,
    val room: JamRoomSnapshot
)

data class JamError(
    val code: String,
    val message: String,
    val retryAfterSeconds: Long? = null,
    val httpStatus: Int? = null
)

class JamApiException(val error: JamError, cause: Throwable? = null) : Exception(error.message, cause) {
    val code: String get() = error.code
    val httpStatus: Int? get() = error.httpStatus
    val retryAfterSeconds: Long? = error.retryAfterSeconds
}

data class JamSessionCredentials(
    val roomCode: String,
    val participantId: String,
    val displayName: String,
    val role: JamRole,
    val token: String,
    val tokenExpiresAt: Long,
    val deviceId: String,
    val inviteId: String = "",
    val lastSeq: Int = 0
) {
    override fun toString(): String = "JamSessionCredentials(room=$roomCode, role=$role, lastSeq=$lastSeq)"
}

enum class JamSocketState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    DEGRADED,
    CLOSED
}

@Immutable
data class JamUiState(
    val isSheetOpen: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val errorCode: String? = null,
    val socketState: JamSocketState = JamSocketState.DISCONNECTED,
    val room: JamRoomSnapshot? = null,
    val selfParticipant: JamParticipant? = null,
    val chatMessages: List<JamChatMessage> = emptyList(),
    val invitePreview: JamInvitePreview? = null,
    val pendingInviteId: String? = null,
    val isResolvingTrack: Boolean = false,
    val localResolutionStatus: JamTrackResolutionStatus? = null,
    val localResolutionReason: String? = null,
    val clockOffsetMs: Long = 0L,
    val lastRttMs: Long = 0L,
    val lastSyncedAtMs: Long = 0L,
    val isRoomClosed: Boolean = false,
    val roomClosedReason: String? = null,
    val isKicked: Boolean = false,
    val queueSearchQuery: String = "",
    val queueSearchResults: List<MusicTrack> = emptyList(),
    val isSearchingQueue: Boolean = false,
    val statusNotice: String? = null,
    val lastDisplayName: String = ""
) {
    val inRoom: Boolean get() = room != null && !isRoomClosed && !isKicked
    val selfRole: JamRole get() = selfParticipant?.role ?: JamRole.PARTICIPANT
    val canControlPlayback: Boolean
        get() = room?.let { JamPermissions.hasPermission(selfRole, it.mode, JamAction.PLAYBACK_CONTROL) } == true
    val canAddToQueue: Boolean
        get() = room?.let { JamPermissions.hasPermission(selfRole, it.mode, JamAction.QUEUE_ADD) } == true
    val canManageQueue: Boolean
        get() = room?.let { JamPermissions.hasPermission(selfRole, it.mode, JamAction.QUEUE_REMOVE) } == true
    val canClearQueue: Boolean
        get() = room?.let { JamPermissions.hasPermission(selfRole, it.mode, JamAction.QUEUE_CLEAR) } == true
    val canRotateInvite: Boolean
        get() = room?.let { JamPermissions.hasPermission(selfRole, it.mode, JamAction.INVITE_ROTATE) } == true
    val isHost: Boolean get() = selfRole == JamRole.HOST
}

/**
 * Pure cross-source track mapping & strict privacy sanitization matching backend
 * src/security/sanitize.ts and src/protocol/schemas.ts.
 *
 * NEVER transmits audio/stream URLs, cookies, auth headers, tokens, or local file paths.
 */
object JamTrackMapper {
    private val VALID_ROOM_CODE = Regex("^[ABCDEFGHJKMNPQRSTUVWXYZ23456789]{${JamConfig.ROOM_CODE_LENGTH}}$")
    private val VALID_INVITE_ID = Regex("^[A-Za-z0-9_-]{16,64}$")
    private val VALID_ISRC = Regex("^[A-Z]{2}[A-Z0-9]{3}\\d{7}$")
    private val VALID_PROVIDER = Regex("^[a-z0-9_-]{2,32}$")
    private val CONTROL_CHARS = Regex("[\\u0000-\\u001F\\u007F]")
    private val ZERO_WIDTH_CHARS = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]")
    private val MULTI_SPACE = Regex("\\s+")
    private val LOCAL_OR_PRIVATE_SCHEME = Regex("^(file|content|data|blob|javascript|ftp):", RegexOption.IGNORE_CASE)
    private val FILESYSTEM_PATH = Regex("^(/storage/|/sdcard/|/data/|/mnt/|/home/|/Users/|[a-zA-Z]:\\\\)")
    private val SIGNED_QUERY_PARAM = Regex(
        "[?&](signature|sig|expires|expire|x-amz-signature|x-goog-signature|token|access_token|auth|policy|key-pair-id|cookie|lsig|pot|n)=",
        RegexOption.IGNORE_CASE
    )
    private val PRIVATE_HOST_10 = Regex("^10\\.")
    private val PRIVATE_HOST_192 = Regex("^192\\.168\\.")
    private val PRIVATE_HOST_172 = Regex("^172\\.(1[6-9]|2\\d|3[01])\\.")
    private val YEAR_REGEX = Regex("\\b(19\\d{2}|20\\d{2}|2100)\\b")

    fun normalizeRoomCode(raw: String): String =
        raw.trim().uppercase().filter { it in JamConfig.ROOM_CODE_ALPHABET }.take(JamConfig.ROOM_CODE_LENGTH)

    fun isValidRoomCode(raw: String): Boolean =
        VALID_ROOM_CODE.matches(raw.trim().uppercase())

    fun isValidInviteId(raw: String): Boolean =
        VALID_INVITE_ID.matches(raw.trim())

    fun parseInviteIdFromInput(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (VALID_INVITE_ID.matches(trimmed)) return trimmed
        return runCatching {
            val uri = URI(trimmed)
            val segments = uri.path.orEmpty().split('/').filter { it.isNotBlank() }
            val inviteIndex = segments.indexOfFirst { it.equals("invite", ignoreCase = true) }
            val candidate = if (inviteIndex >= 0) segments.getOrNull(inviteIndex + 1) else null
            candidate?.takeIf { VALID_INVITE_ID.matches(it) }
        }.getOrNull()
    }

    fun buildInviteShareUrl(inviteId: String): String = "${JamConfig.INVITE_LINK_BASE}$inviteId"

    fun sanitizeShortText(raw: String, maxLen: Int): String =
        raw.replace(CONTROL_CHARS, "")
            .replace(ZERO_WIDTH_CHARS, "")
            .replace(MULTI_SPACE, " ")
            .trim()
            .take(maxLen)

    fun sanitizeDisplayName(raw: String): String =
        sanitizeShortText(raw, JamConfig.MAX_DISPLAY_NAME_LENGTH)

    fun looksLikePrivateOrSignedValue(value: String): Boolean {
        val trimmed = value.trim()
        return LOCAL_OR_PRIVATE_SCHEME.containsMatchIn(trimmed) ||
            FILESYSTEM_PATH.containsMatchIn(trimmed) ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("bearer ", ignoreCase = true)
    }

    fun safePublicArtworkUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= 512 } ?: return null
        if (LOCAL_OR_PRIVATE_SCHEME.containsMatchIn(trimmed) || FILESYSTEM_PATH.containsMatchIn(trimmed)) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.userInfo != null) return null
        val query = uri.rawQuery
        if (!query.isNullOrEmpty() && SIGNED_QUERY_PARAM.containsMatchIn("?$query")) return null
        val host = uri.host?.lowercase() ?: return null
        if (host == "localhost" || host == "127.0.0.1" || host == "0.0.0.0" || host == "::1" ||
            host.endsWith(".local") || PRIVATE_HOST_10.containsMatchIn(host) ||
            PRIVATE_HOST_192.containsMatchIn(host) || PRIVATE_HOST_172.containsMatchIn(host)
        ) return null
        return trimmed
    }

    fun fromMusicTrack(track: MusicTrack): JamTrackDescriptor {
        val isLocal = track.isLocalAudioFile()
        val providerRaw = when {
            isLocal -> "local"
            track.id.startsWith("yt_") -> "youtube_music"
            track.id.startsWith("online_") -> "jiosaavn"
            track.source.equals("YOUTUBE", ignoreCase = true) ||
                track.source.equals("YOUTUBE_MUSIC", ignoreCase = true) -> "youtube_music"
            track.source.equals("JIOSAAVN", ignoreCase = true) -> "jiosaavn"
            else -> track.source.lowercase().replace(Regex("[^a-z0-9_-]"), "_").take(32)
        }
        val provider = providerRaw.takeIf { VALID_PROVIDER.matches(it) } ?: "wavtape"
        val rawProviderTrackId = when {
            isLocal -> null
            track.id.startsWith("yt_") -> track.id.removePrefix("yt_")
            track.id.startsWith("online_") -> track.id.removePrefix("online_")
            else -> track.id
        }?.trim()?.takeIf { it.isNotEmpty() && it.length <= 128 && !looksLikePrivateOrSignedValue(it) }

        val safeTrackId = if (isLocal) {
            "local_${kotlin.math.abs(track.id.hashCode()).toString(36)}"
        } else {
            track.id.trim().take(128).takeUnless { it.isEmpty() || looksLikePrivateOrSignedValue(it) }
                ?: rawProviderTrackId
                ?: "track_${kotlin.math.abs((track.title + track.artist).hashCode()).toString(36)}"
        }

        val artists = track.primaryArtists
            .map { sanitizeShortText(it, 120) }
            .filter { it.isNotEmpty() }
            .ifEmpty {
                track.artist.split(",", "&", "•")
                    .map { sanitizeShortText(it, 120) }
                    .filter { it.isNotEmpty() }
            }
            .ifEmpty { listOf("Unknown Artist") }
            .take(12)

        val isrc = track.isrc.trim().uppercase().takeIf { VALID_ISRC.matches(it) }
        val album = sanitizeShortText(track.album, 180).takeIf {
            it.isNotEmpty() && !it.equals("Unknown", ignoreCase = true)
        }
        val durationMs = track.durationMs.takeIf { it in 1L..86_400_000L }
        val year = YEAR_REGEX.find(track.year)?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1900..2100 }
        val title = sanitizeShortText(track.fullTitle.ifBlank { track.title }, 180).ifBlank { "Untitled Track" }

        return JamTrackDescriptor(
            trackId = safeTrackId,
            provider = provider,
            providerTrackId = rawProviderTrackId,
            isrc = isrc,
            title = title,
            artists = artists,
            album = album,
            durationMs = durationMs,
            artworkUrl = if (isLocal) null else safePublicArtworkUrl(track.coverUrl),
            year = year,
            localOnly = if (isLocal) true else null
        )
    }
}

/**
 * Authoritative server-clock offset & scheduled playback math mirroring backend src/playback/sync.ts.
 */
class JamClockSync(private val localNowMs: () -> Long = System::currentTimeMillis) {
    private data class Sample(val offsetMs: Long, val rttMs: Long, val atLocalMs: Long)

    private val lock = Any()
    private val samples = ArrayDeque<Sample>()

    @Volatile
    var offsetMs: Long = 0L
        private set

    @Volatile
    var rttMs: Long = 0L
        private set

    fun seedServerTime(serverTimeMs: Long) {
        val localNow = localNowMs()
        synchronized(lock) {
            if (samples.isEmpty()) {
                offsetMs = serverTimeMs - localNow
            }
        }
    }

    fun recordPong(clientSentMs: Long, serverReceivedMs: Long, serverSentMs: Long, clientReceivedMs: Long = localNowMs()) {
        val rawRtt = (clientReceivedMs - clientSentMs) - (serverSentMs - serverReceivedMs)
        val safeRtt = rawRtt.coerceIn(0L, 15_000L)
        val sampleOffset = ((serverReceivedMs - clientSentMs) + (serverSentMs - clientReceivedMs)) / 2L
        synchronized(lock) {
            samples.addLast(Sample(sampleOffset, safeRtt, clientReceivedMs))
            while (samples.size > 6) samples.removeFirst()
            // Pick lowest-RTT sample among recent measurements for tightest offset accuracy.
            val best = samples.minByOrNull { it.rttMs } ?: return
            offsetMs = best.offsetMs
            rttMs = best.rttMs
        }
    }

    fun serverNowMs(): Long = localNowMs() + offsetMs

    fun localTimeForServerMs(serverTimeMs: Long): Long = serverTimeMs - offsetMs

    fun reset() {
        synchronized(lock) {
            samples.clear()
            offsetMs = 0L
            rttMs = 0L
        }
    }

    companion object {
        fun computeAuthoritativePositionMs(playback: JamPlaybackState, atServerMs: Long): Long {
            val track = playback.track ?: return 0L
            val duration = track.durationMs ?: 0L
            fun clamp(pos: Long): Long {
                val safe = pos.coerceAtLeast(0L)
                return if (duration > 0L) safe.coerceAtMost(duration) else safe
            }
            if (playback.status != JamPlaybackStatus.PLAYING) {
                return clamp(playback.positionMs)
            }
            val effectiveAnchor = playback.scheduledStartServerMs ?: playback.positionAnchorServerMs
            if (atServerMs < effectiveAnchor) {
                return clamp(playback.positionMs)
            }
            val elapsedMs = atServerMs - effectiveAnchor
            val projected = playback.positionMs + (elapsedMs * playback.playbackRate).roundToLong()
            return clamp(projected)
        }
    }
}

/** Strict JSON encoders/decoders matching backend contracts verbatim. */
object JamJson {
    fun encodeTrack(track: JamTrackDescriptor): JSONObject = JSONObject().apply {
        put("trackId", track.trackId)
        put("provider", track.provider)
        track.providerTrackId?.let { put("providerTrackId", it) }
        track.isrc?.let { put("isrc", it) }
        put("title", track.title)
        put("artists", JSONArray().apply { track.artists.forEach { put(it) } })
        track.album?.let { put("album", it) }
        track.durationMs?.let { put("durationMs", it) }
        track.artworkUrl?.let { put("artworkUrl", it) }
        track.explicit?.let { put("explicit", it) }
        track.year?.let { put("year", it) }
        track.localOnly?.let { put("localOnly", it) }
        track.externalIds?.takeIf { it.isNotEmpty() }?.let { ids ->
            put("externalIds", JSONObject().apply { ids.forEach { (k, v) -> put(k, v) } })
        }
    }

    fun parseTrack(obj: JSONObject): JamTrackDescriptor {
        val artistsArr = obj.optJSONArray("artists")
        val artists = buildList {
            if (artistsArr != null) {
                for (i in 0 until artistsArr.length()) {
                    artistsArr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }.ifEmpty { listOf("Unknown Artist") }
        val extObj = obj.optJSONObject("externalIds")
        val externalIds = extObj?.let { ext ->
            buildMap {
                val keys = ext.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    ext.optString(k).takeIf { it.isNotBlank() }?.let { put(k, it) }
                }
            }.takeIf { it.isNotEmpty() }
        }
        return JamTrackDescriptor(
            trackId = obj.getString("trackId"),
            provider = obj.optString("provider", "wavtape"),
            providerTrackId = obj.optString("providerTrackId").takeIf { it.isNotBlank() },
            isrc = obj.optString("isrc").takeIf { it.isNotBlank() },
            title = obj.optString("title", "Untitled Track"),
            artists = artists,
            album = obj.optString("album").takeIf { it.isNotBlank() },
            durationMs = if (obj.has("durationMs") && !obj.isNull("durationMs")) obj.optLong("durationMs") else null,
            artworkUrl = obj.optString("artworkUrl").takeIf { it.isNotBlank() },
            explicit = if (obj.has("explicit") && !obj.isNull("explicit")) obj.optBoolean("explicit") else null,
            year = if (obj.has("year") && !obj.isNull("year")) obj.optInt("year") else null,
            localOnly = if (obj.has("localOnly") && !obj.isNull("localOnly")) obj.optBoolean("localOnly") else null,
            externalIds = externalIds
        )
    }

    fun parseParticipant(obj: JSONObject): JamParticipant {
        val resObj = obj.optJSONObject("trackResolution")
        val resolution = resObj?.let {
            JamParticipantTrackResolution(
                trackId = it.optString("trackId"),
                status = JamTrackResolutionStatus.fromWire(it.optString("status")),
                reason = it.optString("reason").takeIf { r -> r.isNotBlank() },
                updatedAt = it.optLong("updatedAt", 0L)
            )
        }
        return JamParticipant(
            id = obj.getString("id"),
            displayName = obj.optString("displayName", "Listener"),
            role = JamRole.fromWire(obj.optString("role")),
            joinedAt = obj.optLong("joinedAt", 0L),
            lastSeenAt = obj.optLong("lastSeenAt", 0L),
            connectionState = JamConnectionState.fromWire(obj.optString("connectionState")),
            trackResolution = resolution
        )
    }

    fun parsePlayback(obj: JSONObject): JamPlaybackState {
        val trackObj = obj.optJSONObject("track")
        return JamPlaybackState(
            status = JamPlaybackStatus.fromWire(obj.optString("status")),
            track = trackObj?.let(::parseTrack),
            positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
            positionAnchorServerMs = obj.optLong("positionAnchorServerMs", 0L),
            scheduledStartServerMs = if (obj.has("scheduledStartServerMs") && !obj.isNull("scheduledStartServerMs")) {
                obj.optLong("scheduledStartServerMs")
            } else null,
            playbackRate = obj.optDouble("playbackRate", 1.0).toFloat().coerceIn(0.5f, 2.0f),
            revision = obj.optInt("revision", 0),
            updatedBy = obj.optString("updatedBy").takeIf { it.isNotBlank() },
            lastCommandId = obj.optString("lastCommandId").takeIf { it.isNotBlank() },
            updatedAt = obj.optLong("updatedAt", 0L)
        )
    }

    fun parseQueueItem(obj: JSONObject): JamQueueItem {
        val addedByObj = obj.optJSONObject("addedBy")
        return JamQueueItem(
            itemId = obj.getString("itemId"),
            track = parseTrack(obj.getJSONObject("track")),
            addedBy = JamQueueAddedBy(
                participantId = addedByObj?.optString("participantId").orEmpty(),
                displayName = addedByObj?.optString("displayName", "Listener").orEmpty()
            ),
            addedAt = obj.optLong("addedAt", 0L)
        )
    }

    fun parseQueue(obj: JSONObject): JamQueueState {
        val arr = obj.optJSONArray("items")
        val items = buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(parseQueueItem(it)) }
                }
            }
        }
        return JamQueueState(
            revision = obj.optInt("revision", 0),
            items = items
        )
    }

    fun parseRoomSnapshot(obj: JSONObject): JamRoomSnapshot {
        val participantsArr = obj.optJSONArray("participants")
        val participants = buildList {
            if (participantsArr != null) {
                for (i in 0 until participantsArr.length()) {
                    participantsArr.optJSONObject(i)?.let { add(parseParticipant(it)) }
                }
            }
        }
        val playbackObj = obj.optJSONObject("playback") ?: JSONObject()
        val queueObj = obj.optJSONObject("queue") ?: JSONObject()
        return JamRoomSnapshot(
            code = obj.getString("code"),
            status = JamRoomStatus.fromWire(obj.optString("status")),
            mode = JamRoomMode.fromWire(obj.optString("mode")),
            requireInvite = obj.optBoolean("requireInvite", false),
            inviteId = obj.optString("inviteId"),
            hostId = obj.optString("hostId"),
            version = obj.optInt("version", 0),
            seq = obj.optInt("seq", 0),
            createdAt = obj.optLong("createdAt", 0L),
            updatedAt = obj.optLong("updatedAt", 0L),
            expiresAt = obj.optLong("expiresAt", 0L),
            maxParticipants = obj.optInt("maxParticipants", JamConfig.MAX_PARTICIPANTS),
            participantCount = obj.optInt("participantCount", participants.size),
            participants = participants,
            playback = parsePlayback(playbackObj),
            queue = parseQueue(queueObj),
            serverTimeMs = obj.optLong("serverTimeMs", System.currentTimeMillis())
        )
    }

    fun parseInvitePreview(obj: JSONObject): JamInvitePreview = JamInvitePreview(
        inviteId = obj.getString("inviteId"),
        mode = JamRoomMode.fromWire(obj.optString("mode")),
        participantCount = obj.optInt("participantCount", 0),
        maxParticipants = obj.optInt("maxParticipants", JamConfig.MAX_PARTICIPANTS),
        isFull = obj.optBoolean("isFull", false),
        status = JamRoomStatus.fromWire(obj.optString("status")),
        hasCurrentTrack = obj.optBoolean("hasCurrentTrack", false),
        currentTrackTitle = obj.optString("currentTrackTitle").takeIf { it.isNotBlank() }
    )

    fun parseChatMessage(obj: JSONObject): JamChatMessage = JamChatMessage(
        id = obj.getString("id"),
        roomCode = obj.optString("roomCode"),
        participantId = obj.optString("participantId"),
        displayName = obj.optString("displayName", "Listener"),
        role = JamRole.fromWire(obj.optString("role")),
        text = obj.optString("text"),
        createdAt = obj.optLong("createdAt", 0L)
    )

    fun parseChatHistory(arr: JSONArray?): List<JamChatMessage> = buildList {
        if (arr != null) {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { add(parseChatMessage(it)) }
            }
        }
    }

    fun parseEventEnvelope(obj: JSONObject): JamEventEnvelope = JamEventEnvelope(
        seq = obj.optInt("seq", 0),
        version = obj.optInt("version", 0),
        type = obj.getString("type"),
        roomCode = obj.optString("roomCode"),
        serverTimeMs = obj.optLong("serverTimeMs", 0L),
        actorId = obj.optString("actorId").takeIf { it.isNotBlank() },
        clientCommandId = obj.optString("clientCommandId").takeIf { it.isNotBlank() },
        payload = obj.optJSONObject("payload") ?: JSONObject()
    )

    fun parseReplay(obj: JSONObject): JamReplayResult {
        val arr = obj.optJSONArray("events")
        val events = buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(parseEventEnvelope(it)) }
                }
            }
        }
        return JamReplayResult(
            events = events,
            gapDetected = obj.optBoolean("gapDetected", false),
            latestSeq = obj.optInt("latestSeq", 0)
        )
    }

    fun parseDriftEvaluation(obj: JSONObject): JamDriftEvaluation = JamDriftEvaluation(
        inSync = obj.optBoolean("inSync", false),
        reason = obj.optString("reason", "drift_exceeded"),
        driftMs = obj.optLong("driftMs", 0L),
        authoritativePositionMs = obj.optLong("authoritativePositionMs", 0L),
        serverTimeMs = obj.optLong("serverTimeMs", 0L),
        trackId = obj.optString("trackId").takeIf { it.isNotBlank() && !obj.isNull("trackId") },
        status = JamPlaybackStatus.fromWire(obj.optString("status")),
        playbackRate = obj.optDouble("playbackRate", 1.0).toFloat().coerceIn(0.5f, 2.0f),
        scheduledStartServerMs = if (obj.has("scheduledStartServerMs") && !obj.isNull("scheduledStartServerMs")) {
            obj.optLong("scheduledStartServerMs")
        } else null,
        revision = obj.optInt("revision", 0)
    )

    fun parseError(obj: JSONObject, httpStatus: Int? = null, retryAfterHeader: Long? = null): JamError {
        val errObj = obj.optJSONObject("error") ?: obj
        val retryAfterBody = if (errObj.has("retryAfterSeconds") && !errObj.isNull("retryAfterSeconds")) {
            errObj.optLong("retryAfterSeconds")
        } else null
        return JamError(
            code = errObj.optString("code", "INTERNAL_ERROR"),
            message = errObj.optString("message", "Unable to reach WavTape Jam right now."),
            retryAfterSeconds = retryAfterBody ?: retryAfterHeader,
            httpStatus = httpStatus
        )
    }
}
