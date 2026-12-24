package com.example.jam

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal sealed interface JamWsInbound {
    data class Welcome(
        val serverTimeMs: Long,
        val participant: JamParticipant,
        val room: JamRoomSnapshot,
        val chatHistory: List<JamChatMessage>,
        val replay: JamReplayResult?,
        val recommendedHeartbeatIntervalMs: Long,
        val recommendedSyncCheckIntervalMs: Long,
        val reconnectBaseMs: Long,
        val reconnectMaxMs: Long,
        val connectionDeadlineMs: Long?
    ) : JamWsInbound

    data class Event(val envelope: JamEventEnvelope) : JamWsInbound

    data class RoomSnapshot(
        val room: JamRoomSnapshot,
        val replay: JamReplayResult?,
        val serverTimeMs: Long
    ) : JamWsInbound

    data class ClockPong(
        val clientSentMs: Long,
        val serverReceivedMs: Long,
        val serverSentMs: Long,
        val serverTimeMs: Long
    ) : JamWsInbound

    data class HeartbeatAck(val serverTimeMs: Long) : JamWsInbound

    data class SyncOk(val driftMs: Long, val serverTimeMs: Long) : JamWsInbound

    data class DriftCorrection(val evaluation: JamDriftEvaluation) : JamWsInbound

    data class SyncStatus(val status: String, val reason: String?, val serverTimeMs: Long) : JamWsInbound

    data class Ack(
        val action: String,
        val clientCommandId: String?,
        val deduplicated: Boolean,
        val version: Int?,
        val seq: Int?,
        val playback: JamPlaybackState?,
        val queue: JamQueueState?,
        val room: JamRoomSnapshot?,
        val crossInstanceDegraded: Boolean
    ) : JamWsInbound

    data class ReconnectRequired(val reason: String, val reconnectAfterMs: Long) : JamWsInbound

    data class Error(val error: JamError, val clientCommandId: String?) : JamWsInbound

    data class Closed(val code: Int, val reason: String, val failed: Boolean) : JamWsInbound
}

/**
 * Real-time WebSocket transport for WavTape-Jam-Backend.
 * Always authenticates using the first-frame `auth` message (never `?token=` in the URL),
 * enabling atomic `lastSeq` event replay on reconnect.
 */
internal open class JamWebSocketClient(
    private val httpClient: OkHttpClient = defaultWebSocketHttpClient()
) {
    private val lock = Any()
    @Volatile
    private var socket: WebSocket? = null
    @Volatile
    private var connectionToken: Long = 0L

    open fun connect(
        url: String,
        token: String,
        lastSeq: Int?,
        onMessage: (JamWsInbound) -> Unit
    ) {
        disconnect()
        val myGeneration = synchronized(lock) {
            ++connectionToken
        }
        val request = Request.Builder()
            .url(url)
            .build()

        val ws = httpClient.newWebSocket(request, object : WebSocketListener() {
            private fun isCurrent(): Boolean = synchronized(lock) { connectionToken == myGeneration }

            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!isCurrent()) {
                    webSocket.close(1000, "superseded")
                    return
                }
                val authFrame = JSONObject().apply {
                    put("v", JamConfig.PROTOCOL_VERSION)
                    put("type", "auth")
                    put("token", token)
                    if (lastSeq != null && lastSeq >= 0) put("lastSeq", lastSeq)
                }
                webSocket.send(authFrame.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!isCurrent()) return
                val parsed = parseFrame(text) ?: return
                onMessage(parsed)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!isCurrent()) return
                synchronized(lock) {
                    if (socket === webSocket) socket = null
                }
                onMessage(JamWsInbound.Closed(code = code, reason = reason, failed = false))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!isCurrent()) return
                synchronized(lock) {
                    if (socket === webSocket) socket = null
                }
                val code = response?.code ?: 1006
                val reason = t.message.orEmpty().ifBlank { "connection_failed" }
                onMessage(JamWsInbound.Closed(code = code, reason = reason, failed = true))
            }
        })

        synchronized(lock) {
            if (connectionToken == myGeneration) {
                socket = ws
            } else {
                ws.close(1000, "superseded")
            }
        }
    }

    open fun send(frame: JSONObject): Boolean {
        val current = synchronized(lock) { socket } ?: return false
        if (!frame.has("v")) {
            frame.put("v", JamConfig.PROTOCOL_VERSION)
        }
        return runCatching { current.send(frame.toString()) }.getOrDefault(false)
    }

    open fun disconnect(code: Int = 1000, reason: String = "client_close") {
        val existing = synchronized(lock) {
            ++connectionToken
            val s = socket
            socket = null
            s
        }
        runCatching { existing?.close(code, reason) }
    }

    internal companion object {
        const val CLOSE_SERVER_SHUTDOWN = 1012
        const val CLOSE_SESSION_ROLLOVER = 4000
        const val CLOSE_UNAUTHORIZED = 4001
        const val CLOSE_ROOM_UNAVAILABLE = 4002
        const val CLOSE_REVOKED_OR_KICKED = 4003
        const val CLOSE_ROOM_CLOSED = 4004

        fun defaultWebSocketHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()

        fun parseFrame(raw: String): JamWsInbound? = runCatching {
            val obj = JSONObject(raw)
            when (obj.optString("type")) {
                "welcome" -> {
                    val reconnectPolicy = obj.optJSONObject("reconnectPolicy")
                    JamWsInbound.Welcome(
                        serverTimeMs = obj.optLong("serverTimeMs", System.currentTimeMillis()),
                        participant = JamJson.parseParticipant(obj.getJSONObject("participant")),
                        room = JamJson.parseRoomSnapshot(obj.getJSONObject("room")),
                        chatHistory = JamJson.parseChatHistory(obj.optJSONArray("chatHistory")),
                        replay = obj.optJSONObject("replay")?.let(JamJson::parseReplay),
                        recommendedHeartbeatIntervalMs = obj.optLong(
                            "recommendedHeartbeatIntervalMs",
                            JamConfig.DEFAULT_HEARTBEAT_INTERVAL_MS
                        ).coerceIn(5_000L, 60_000L),
                        recommendedSyncCheckIntervalMs = obj.optLong(
                            "recommendedSyncCheckIntervalMs",
                            JamConfig.DEFAULT_SYNC_CHECK_INTERVAL_MS
                        ).coerceIn(5_000L, 60_000L),
                        reconnectBaseMs = reconnectPolicy?.optLong("baseMs", JamConfig.RECONNECT_BASE_MS)
                            ?: JamConfig.RECONNECT_BASE_MS,
                        reconnectMaxMs = reconnectPolicy?.optLong("maxMs", JamConfig.RECONNECT_MAX_MS)
                            ?: JamConfig.RECONNECT_MAX_MS,
                        connectionDeadlineMs = if (obj.has("connectionDeadlineMs") && !obj.isNull("connectionDeadlineMs")) {
                            obj.optLong("connectionDeadlineMs")
                        } else null
                    )
                }

                "event" -> JamWsInbound.Event(JamJson.parseEventEnvelope(obj.getJSONObject("event")))

                "room_snapshot" -> JamWsInbound.RoomSnapshot(
                    room = JamJson.parseRoomSnapshot(obj.getJSONObject("room")),
                    replay = obj.optJSONObject("replay")?.let(JamJson::parseReplay),
                    serverTimeMs = obj.optLong("serverTimeMs", System.currentTimeMillis())
                )

                "clock_pong" -> JamWsInbound.ClockPong(
                    clientSentMs = obj.optLong("clientSentMs"),
                    serverReceivedMs = obj.optLong("serverReceivedMs"),
                    serverSentMs = obj.optLong("serverSentMs"),
                    serverTimeMs = obj.optLong("serverTimeMs")
                )

                "heartbeat_ack" -> JamWsInbound.HeartbeatAck(
                    serverTimeMs = obj.optLong("serverTimeMs", System.currentTimeMillis())
                )

                "sync_ok" -> JamWsInbound.SyncOk(
                    driftMs = obj.optLong("driftMs", 0L),
                    serverTimeMs = obj.optLong("serverTimeMs", System.currentTimeMillis())
                )

                "drift_correction" -> JamWsInbound.DriftCorrection(
                    JamJson.parseDriftEvaluation(obj)
                )

                "sync_status" -> JamWsInbound.SyncStatus(
                    status = obj.optString("status", "degraded"),
                    reason = obj.optString("reason").takeIf { it.isNotBlank() },
                    serverTimeMs = obj.optLong("serverTimeMs", System.currentTimeMillis())
                )

                "ack" -> {
                    val delivery = obj.optJSONObject("delivery")
                    JamWsInbound.Ack(
                        action = obj.optString("action"),
                        clientCommandId = obj.optString("clientCommandId").takeIf { it.isNotBlank() },
                        deduplicated = obj.optBoolean("deduplicated", false),
                        version = if (obj.has("version") && !obj.isNull("version")) obj.optInt("version") else null,
                        seq = if (obj.has("seq") && !obj.isNull("seq")) obj.optInt("seq") else null,
                        playback = obj.optJSONObject("playback")?.let(JamJson::parsePlayback),
                        queue = obj.optJSONObject("queue")?.let(JamJson::parseQueue),
                        room = obj.optJSONObject("room")?.let(JamJson::parseRoomSnapshot),
                        crossInstanceDegraded = delivery?.optString("crossInstance") == "degraded"
                    )
                }

                "reconnect_required" -> JamWsInbound.ReconnectRequired(
                    reason = obj.optString("reason", "reconnect"),
                    reconnectAfterMs = obj.optLong("reconnectAfterMs", 750L).coerceIn(100L, 15_000L)
                )

                "error" -> JamWsInbound.Error(
                    error = JamJson.parseError(obj),
                    clientCommandId = obj.optString("clientCommandId").takeIf { it.isNotBlank() }
                )

                else -> null
            }
        }.getOrNull()
    }
}
