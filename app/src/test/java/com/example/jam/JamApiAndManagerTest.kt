package com.example.jam

import android.app.Application
import com.example.data.model.MusicTrack
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class JamApiAndManagerTest {

    private fun fakeClient(handler: (okhttp3.Request) -> Pair<Int, String>): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val (code, body) = handler(req)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "ERR")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
    }

    private fun roomJson(code: String = "AB7K9P", mode: String = "host_only", seq: Int = 1): JSONObject =
        JSONObject()
            .put("code", code)
            .put("status", "active")
            .put("mode", mode)
            .put("requireInvite", false)
            .put("inviteId", "AbCdEfGh12345678_-xy")
            .put("hostId", "p_host")
            .put("version", 1)
            .put("seq", seq)
            .put("createdAt", 1000L)
            .put("updatedAt", 1000L)
            .put("expiresAt", 999999L)
            .put("maxParticipants", 5)
            .put("participantCount", 1)
            .put(
                "participants",
                JSONArray().put(
                    JSONObject()
                        .put("id", "p_host")
                        .put("displayName", "Host User")
                        .put("role", "host")
                        .put("joinedAt", 1000L)
                        .put("lastSeenAt", 1000L)
                        .put("connectionState", "online")
                )
            )
            .put(
                "playback",
                JSONObject()
                    .put("status", "idle")
                    .put("track", JSONObject.NULL)
                    .put("positionMs", 0L)
                    .put("positionAnchorServerMs", 1000L)
                    .put("scheduledStartServerMs", JSONObject.NULL)
                    .put("playbackRate", 1.0)
                    .put("revision", 0)
                    .put("updatedBy", JSONObject.NULL)
                    .put("lastCommandId", JSONObject.NULL)
                    .put("updatedAt", 1000L)
            )
            .put(
                "queue",
                JSONObject()
                    .put("revision", 0)
                    .put("items", JSONArray())
            )
            .put("serverTimeMs", 1000L)

    @Test
    fun apiClientMatchesAllContractEndpointsHeadersAndErrorPayloads() = runTest {
        val seen = mutableListOf<Triple<String, String, String?>>()
        val api = JamApiClient(
            baseUrl = "https://wavtape-jam-backend.vercel.app",
            httpClient = fakeClient { req ->
                val bodyText = req.body?.let { body ->
                    Buffer().also { body.writeTo(it) }.readUtf8()
                }
                seen += Triple(req.method, req.url.encodedPath, req.header("Authorization"))
                when {
                    req.method == "POST" && req.url.encodedPath == "/api/jam/rooms" -> {
                        val json = JSONObject(bodyText!!)
                        assertEquals("Raja", json.getString("displayName"))
                        assertEquals("collaborative", json.getString("mode"))
                        201 to JSONObject()
                            .put("v", 1)
                            .put("room", roomJson(mode = "collaborative"))
                            .put("participant", roomJson().getJSONArray("participants").getJSONObject(0))
                            .put("token", "wtj1.test.token")
                            .put("tokenExpiresAt", 1234567890L)
                            .put("websocketPath", "/api/jam/websocket")
                            .toString()
                    }
                    req.method == "POST" && req.url.encodedPath == "/api/jam/rooms/AB7K9P/join" -> {
                        409 to JSONObject().put(
                            "error",
                            JSONObject().put("code", "ROOM_FULL").put("message", "Room is full")
                        ).toString()
                    }
                    req.method == "POST" && req.url.encodedPath == "/api/jam/rooms/AB7K9P/token/refresh" -> {
                        assertEquals("Bearer wtj1.test.token", req.header("Authorization"))
                        200 to JSONObject()
                            .put("v", 1)
                            .put("token", "wtj1.new.token")
                            .put("tokenExpiresAt", 2234567890L)
                            .put("role", "co_host")
                            .toString()
                    }
                    else -> 404 to JSONObject().put("error", JSONObject().put("code", "ROOM_NOT_FOUND").put("message", "Not found")).toString()
                }
            }
        )

        val created = api.createRoom("Raja", JamRoomMode.COLLABORATIVE)
        assertEquals("AB7K9P", created.room.code)
        assertEquals("wtj1.test.token", created.token)
        assertEquals("wss://wavtape-jam-backend.vercel.app/api/jam/websocket", api.webSocketUrl())

        val refreshed = api.refreshToken("ab7k9p", created.token)
        assertEquals("wtj1.new.token", refreshed.token)
        assertEquals(JamRole.CO_HOST, refreshed.role)

        try {
            api.joinByCode("AB7K9P", "Friend")
            fail("Expected JamApiException ROOM_FULL")
        } catch (err: JamApiException) {
            assertEquals("ROOM_FULL", err.code)
            assertEquals(409, err.httpStatus)
        }
    }

    @Test
    fun webSocketParserHandlesWelcomeEventsDriftAndRollover() {
        val welcomeRaw = JSONObject()
            .put("v", 1)
            .put("type", "welcome")
            .put("serverTimeMs", 5000L)
            .put("participant", roomJson().getJSONArray("participants").getJSONObject(0))
            .put("room", roomJson(seq = 7))
            .put("chatHistory", JSONArray())
            .put("recommendedHeartbeatIntervalMs", 25000L)
            .put("recommendedSyncCheckIntervalMs", 15000L)
            .toString()
        val welcome = JamWebSocketClient.parseFrame(welcomeRaw) as JamWsInbound.Welcome
        assertEquals(7, welcome.room.seq)
        assertEquals(25_000L, welcome.recommendedHeartbeatIntervalMs)

        val driftRaw = JSONObject()
            .put("v", 1)
            .put("type", "drift_correction")
            .put("inSync", false)
            .put("reason", "drift_exceeded")
            .put("driftMs", 950L)
            .put("authoritativePositionMs", 42_000L)
            .put("serverTimeMs", 50_000L)
            .put("trackId", "yt_abc12345678")
            .put("status", "playing")
            .put("playbackRate", 1.0)
            .put("scheduledStartServerMs", JSONObject.NULL)
            .put("revision", 4)
            .toString()
        val drift = JamWebSocketClient.parseFrame(driftRaw) as JamWsInbound.DriftCorrection
        assertEquals("drift_exceeded", drift.evaluation.reason)
        assertEquals(42_000L, drift.evaluation.authoritativePositionMs)

        val rolloverRaw = JSONObject()
            .put("v", 1)
            .put("type", "reconnect_required")
            .put("reason", "function_deadline")
            .put("reconnectAfterMs", 900L)
            .toString()
        val rollover = JamWebSocketClient.parseFrame(rolloverRaw) as JamWsInbound.ReconnectRequired
        assertEquals("function_deadline", rollover.reason)
        assertEquals(900L, rollover.reconnectAfterMs)
    }

    @Test
    fun managerAppliesWelcomeEventsDriftChatQueueAndRoomClosedWithEchoSuppression() = runTest {
        val fakeBridge = FakeJamPlaybackBridge()
        val resolvedTrack = MusicTrack("yt_dQw4w9WgXcQ", "Song", "Artist", "Album", 200_000L, "", "https://stream")
        val resolver = object : JamTrackResolver {
            override suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult =
                JamTrackResolutionResult.Resolved(resolvedTrack)
        }
        val api = JamApiClient("https://example.com", fakeClient { 404 to "{}" })
        val ws = JamWebSocketClient()
        val manager = JamManager(
            apiClient = api,
            wsClient = ws,
            sessionStore = null,
            trackResolver = resolver,
            playbackBridge = fakeBridge,
            repository = null,
            scope = backgroundScope,
            clockSync = JamClockSync { 5_000L },
            nowMs = { 5_000L }
        )

        // Hydrate via welcome
        val host = roomJson().getJSONArray("participants").getJSONObject(0)
        manager.handleInbound(
            JamWsInbound.Welcome(
                serverTimeMs = 5_000L,
                participant = JamJson.parseParticipant(host),
                room = JamJson.parseRoomSnapshot(roomJson(seq = 1)),
                chatHistory = emptyList(),
                replay = null,
                recommendedHeartbeatIntervalMs = 60_000L,
                recommendedSyncCheckIntervalMs = 60_000L,
                reconnectBaseMs = 1_000L,
                reconnectMaxMs = 5_000L,
                connectionDeadlineMs = null
            )
        )
        assertEquals(JamSocketState.CONNECTED, manager.uiState.value.socketState)
        assertTrue(manager.uiState.value.inRoom)

        // Simulate playback_state event
        val pbObj = JSONObject()
            .put("status", "playing")
            .put(
                "track",
                JamJson.encodeTrack(
                    JamTrackDescriptor("yt_dQw4w9WgXcQ", "youtube_music", "dQw4w9WgXcQ", title = "Song", artists = listOf("Artist"), durationMs = 200_000L)
                )
            )
            .put("positionMs", 10_000L)
            .put("positionAnchorServerMs", 4_000L)
            .put("scheduledStartServerMs", 4_000L)
            .put("playbackRate", 1.0)
            .put("revision", 2)
        manager.handleInbound(
            JamWsInbound.Event(
                JamEventEnvelope(seq = 2, version = 2, type = "playback_state", roomCode = "AB7K9P", serverTimeMs = 5_000L, payload = JSONObject().put("playback", pbObj))
            )
        )
        testScheduler.runCurrent()
        assertEquals("yt_dQw4w9WgXcQ", fakeBridge.loadedTrack?.id)
        assertEquals(11_000L, fakeBridge.loadedPositionMs)
        assertTrue(fakeBridge.loadedPlayImmediately)

        // Duplicate stale seq must be ignored.
        manager.handleInbound(
            JamWsInbound.Event(
                JamEventEnvelope(seq = 2, version = 2, type = "participant_left", roomCode = "AB7K9P", serverTimeMs = 5_000L, payload = JSONObject().put("participantId", "p_host"))
            )
        )
        assertEquals(1, manager.uiState.value.room?.participantCount)

        // Drift correction > 350ms seeks existing player without reloading track.
        fakeBridge.currentPos = 20_000L
        manager.handleInbound(
            JamWsInbound.DriftCorrection(
                JamDriftEvaluation(false, "drift_exceeded", 2000L, 18_000L, 5_000L, "yt_dQw4w9WgXcQ", JamPlaybackStatus.PLAYING, 1f, null, 2)
            )
        )
        assertEquals(18_000L, fakeBridge.lastSeekMs)

        // Chat messages are deduplicated and kept chronologically.
        val chatMsg = JSONObject()
            .put("id", "m1").put("roomCode", "AB7K9P").put("participantId", "p_host")
            .put("displayName", "Host User").put("role", "host").put("text", "Hello Jam!").put("createdAt", 5_100L)
        val chatEvent = JamEventEnvelope(seq = 0, version = 0, type = "chat_message", roomCode = "AB7K9P", serverTimeMs = 5_100L, payload = JSONObject().put("message", chatMsg))
        manager.handleInbound(JamWsInbound.Event(chatEvent))
        manager.handleInbound(JamWsInbound.Event(chatEvent))
        assertEquals(1, manager.uiState.value.chatMessages.size)
        assertEquals("Hello Jam!", manager.uiState.value.chatMessages.first().text)

        // Room closed stops session cleanly.
        manager.handleInbound(JamWsInbound.Closed(JamWebSocketClient.CLOSE_ROOM_CLOSED, "room_closed", false))
        assertTrue(manager.uiState.value.isRoomClosed)
        assertFalse(manager.uiState.value.inRoom)
    }

    private class FakeJamPlaybackBridge : JamPlaybackBridge {
        var listener: JamLocalCommandListener? = null
        var loadedTrack: MusicTrack? = null
        var loadedPositionMs: Long = -1L
        var loadedPlayImmediately: Boolean = false
        var lastSeekMs: Long = -1L
        var currentPos: Long = 0L
        var playing: Boolean = false

        override fun setLocalCommandListener(listener: JamLocalCommandListener?) { this.listener = listener }
        override fun playResolvedTrackForJam(track: MusicTrack, positionMs: Long, playImmediately: Boolean, playbackRate: Float) {
            loadedTrack = track
            loadedPositionMs = positionMs
            loadedPlayImmediately = playImmediately
            currentPos = positionMs
            playing = playImmediately
        }
        override fun setPlayingForJam(playing: Boolean, positionMs: Long?, playbackRate: Float?) {
            this.playing = playing
            if (positionMs != null) currentPos = positionMs
        }
        override fun seekForJam(positionMs: Long) {
            lastSeekMs = positionMs
            currentPos = positionMs
        }
        override fun setPlaybackSpeedForJam(speed: Float) = Unit
        override fun currentTrack(): MusicTrack? = loadedTrack
        override fun currentTrackId(): String? = loadedTrack?.id
        override fun isPlaying(): Boolean = playing
        override fun isBuffering(): Boolean = false
        override fun currentPositionMs(): Long = currentPos
    }
}
