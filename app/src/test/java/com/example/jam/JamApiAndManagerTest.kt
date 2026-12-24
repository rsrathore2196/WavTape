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

    @Test
    fun hostOnlyParticipantCannotTriggerPlaybackCommandsAndNoticeIsShown() = runTest {
        val fakeBridge = FakeJamPlaybackBridge()
        val ws = RecordingJamWebSocketClient()
        val resolver = object : JamTrackResolver {
            override suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult =
                JamTrackResolutionResult.Failed(JamTrackResolutionStatus.UNAVAILABLE, "unused")
        }
        val manager = JamManager(
            apiClient = JamApiClient("https://example.com", fakeClient { 404 to "{}" }),
            wsClient = ws,
            sessionStore = null,
            trackResolver = resolver,
            playbackBridge = fakeBridge,
            repository = null,
            scope = backgroundScope,
            clockSync = JamClockSync { 5_000L },
            nowMs = { 5_000L }
        )

        val listenerParticipant = JSONObject()
            .put("id", "p_listener").put("displayName", "Listener").put("role", "participant")
            .put("joinedAt", 2000L).put("lastSeenAt", 2000L).put("connectionState", "online")
        val room = roomJson(mode = "host_only", seq = 1).apply {
            getJSONArray("participants").put(listenerParticipant)
            put("participantCount", 2)
        }
        manager.handleInbound(
            JamWsInbound.Welcome(
                serverTimeMs = 5_000L,
                participant = JamJson.parseParticipant(listenerParticipant),
                room = JamJson.parseRoomSnapshot(room),
                chatHistory = emptyList(),
                replay = null,
                recommendedHeartbeatIntervalMs = 60_000L,
                recommendedSyncCheckIntervalMs = 60_000L,
                reconnectBaseMs = 1_000L,
                reconnectMaxMs = 5_000L,
                connectionDeadlineMs = null
            )
        )
        ws.sentFrames.clear()

        val track = MusicTrack("yt_abcdefghijk", "Blocked Song", "Artist", "Album", 180_000L, "", "https://stream")
        manager.onLocalPlayPause(true, 12_000L)
        assertTrue(ws.sentFrames.isEmpty())
        assertTrue(manager.uiState.value.statusNotice.orEmpty().contains("Host Only"))

        manager.dismissNotice()
        manager.onLocalSeek(45_000L)
        assertTrue(ws.sentFrames.isEmpty())
        assertTrue(manager.uiState.value.statusNotice.orEmpty().contains("Host Only"))

        manager.dismissNotice()
        manager.onLocalSkipNext()
        assertTrue(ws.sentFrames.isEmpty())
        assertTrue(manager.uiState.value.statusNotice.orEmpty().contains("Host Only"))

        manager.dismissNotice()
        manager.onLocalSkipPrevious(30_000L)
        assertTrue(ws.sentFrames.isEmpty())
        assertTrue(manager.uiState.value.statusNotice.orEmpty().contains("Host Only"))

        manager.dismissNotice()
        manager.onLocalTrackSelected(track)
        assertTrue(ws.sentFrames.isEmpty())
        assertTrue(manager.uiState.value.statusNotice.orEmpty().contains("Host Only"))

        // Close room cleanly
        manager.handleInbound(JamWsInbound.Closed(JamWebSocketClient.CLOSE_ROOM_CLOSED, "room_closed", false))
    }

    @Test
    fun failedWebSocketCommandsNotifyAndDoNotSilentlyVanishOrReplayDuplicates() = runTest {
        val fakeBridge = FakeJamPlaybackBridge()
        val ws = RecordingJamWebSocketClient(shouldSucceed = false)
        var now = 10_000L
        var reconcileRequests = 0
        val api = JamApiClient(
            baseUrl = "https://example.com",
            httpClient = fakeClient { req ->
                when {
                    req.method == "POST" && req.url.encodedPath == "/api/jam/rooms" -> {
                        201 to JSONObject()
                            .put("v", 1)
                            .put("room", roomJson(seq = 1))
                            .put("participant", roomJson().getJSONArray("participants").getJSONObject(0))
                            .put("token", "wtj1.test.token")
                            .put("tokenExpiresAt", now + 600_000L)
                            .put("websocketPath", "/api/jam/websocket")
                            .toString()
                    }
                    req.method == "GET" && req.url.encodedPath == "/api/jam/rooms/AB7K9P/state" -> {
                        reconcileRequests++
                        200 to JSONObject()
                            .put("v", 1)
                            .put("room", roomJson(seq = 2))
                            .put("participant", roomJson().getJSONArray("participants").getJSONObject(0))
                            .put("chatHistory", JSONArray())
                            .toString()
                    }
                    else -> 404 to "{}"
                }
            }
        )
        val resolver = object : JamTrackResolver {
            override suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult =
                JamTrackResolutionResult.Failed(JamTrackResolutionStatus.UNAVAILABLE, "unused")
        }
        val manager = JamManager(
            apiClient = api,
            wsClient = ws,
            sessionStore = null,
            trackResolver = resolver,
            playbackBridge = fakeBridge,
            repository = null,
            scope = backgroundScope,
            clockSync = JamClockSync { now },
            nowMs = { now }
        )

        manager.createRoom("Host User")
        testScheduler.runCurrent()
        val createDeadline = System.currentTimeMillis() + 3_000L
        while (!manager.uiState.value.inRoom && System.currentTimeMillis() < createDeadline) {
            Thread.sleep(10L)
            testScheduler.runCurrent()
        }
        assertTrue("Expected room creation to complete", manager.uiState.value.inRoom)
        val host = roomJson().getJSONArray("participants").getJSONObject(0)
        val track = MusicTrack("yt_abcdefghijk", "Test Song", "Artist", "Album", 180_000L, "", "https://stream")
        manager.handleInbound(
            JamWsInbound.Welcome(
                serverTimeMs = now,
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
        ws.sentFrames.clear()

        // Playback, queue, and chat commands must report failure instead of silently dropping.
        manager.pause(5_000L)
        assertTrue(manager.uiState.value.statusNotice.orEmpty().contains("pause command"))
        assertEquals(JamSocketState.RECONNECTING, manager.uiState.value.socketState)
        assertTrue(ws.sentFrames.last().optString("clientCommandId").startsWith("cmd_"))
        assertTrue(ws.sentFrames.last().has("expectedRevision"))

        manager.dismissNotice()
        manager.addTrackToQueue(track)
        assertTrue(manager.uiState.value.statusNotice.orEmpty().contains("queue update"))
        assertEquals("queue_add", ws.sentFrames.last().getString("type"))
        assertTrue(ws.sentFrames.last().has("expectedRevision"))

        manager.dismissNotice()
        manager.sendChatMessage("Hello offline")
        assertTrue(manager.uiState.value.statusNotice.orEmpty().contains("chat message"))
        assertEquals("chat_send", ws.sentFrames.last().getString("type"))

        // Failed onLocalTrackSelected must not throw or leave room silently altered.
        manager.dismissNotice()
        manager.onLocalTrackSelected(track)
        assertTrue(manager.uiState.value.statusNotice.orEmpty().contains("track change"))

        // REST reconciliation must have run to resync room state after WS send failure.
        val reconcileDeadline = System.currentTimeMillis() + 3_000L
        while (reconcileRequests < 1 && System.currentTimeMillis() < reconcileDeadline) {
            Thread.sleep(10L)
            testScheduler.runCurrent()
        }
        assertTrue("Expected debounced REST state reconciliation after WS failure", reconcileRequests >= 1)

        // Simulate reconnection: NO stale mutating commands are automatically replayed!
        val countBeforeReconnect = ws.sentFrames.size
        ws.shouldSucceed = true
        manager.handleInbound(
            JamWsInbound.Welcome(
                serverTimeMs = now + 1_000L,
                participant = JamJson.parseParticipant(host),
                room = JamJson.parseRoomSnapshot(roomJson(seq = 2)),
                chatHistory = emptyList(),
                replay = null,
                recommendedHeartbeatIntervalMs = 60_000L,
                recommendedSyncCheckIntervalMs = 60_000L,
                reconnectBaseMs = 1_000L,
                reconnectMaxMs = 5_000L,
                connectionDeadlineMs = null
            )
        )
        val replayedMutating = ws.sentFrames.drop(countBeforeReconnect).filter {
            it.optString("type") in setOf("playback_pause", "playback_change_track", "queue_add", "chat_send")
        }
        assertTrue("Stale failed commands must never auto-replay after reconnect", replayedMutating.isEmpty())

        manager.handleInbound(JamWsInbound.Closed(JamWebSocketClient.CLOSE_ROOM_CLOSED, "room_closed", false))
    }

    @Test
    fun previousTrackControlFollowsSharedHistoryAndPreservesHistoryOnSendFailure() = runTest {
        val fakeBridge = FakeJamPlaybackBridge()
        val ws = RecordingJamWebSocketClient(shouldSucceed = true)
        var now = 20_000L
        val trackA = JamTrackDescriptor("yt_trackA11111", "youtube_music", "trackA11111", title = "Song A", artists = listOf("Artist A"), durationMs = 180_000L)
        val trackB = JamTrackDescriptor("yt_trackB22222", "youtube_music", "trackB22222", title = "Song B", artists = listOf("Artist B"), durationMs = 200_000L)
        val resolver = object : JamTrackResolver {
            override suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult =
                JamTrackResolutionResult.Resolved(
                    MusicTrack(descriptor.trackId, descriptor.title, descriptor.artistDisplay, "", descriptor.durationMs ?: 0L, "", "https://stream")
                )
        }
        val manager = JamManager(
            apiClient = JamApiClient("https://example.com", fakeClient { 404 to "{}" }),
            wsClient = ws,
            sessionStore = null,
            trackResolver = resolver,
            playbackBridge = fakeBridge,
            repository = null,
            scope = backgroundScope,
            clockSync = JamClockSync { now },
            nowMs = { now }
        )

        val host = roomJson().getJSONArray("participants").getJSONObject(0)
        val roomWithA = roomJson(seq = 1).apply {
            put(
                "playback",
                JSONObject()
                    .put("status", "playing")
                    .put("track", JamJson.encodeTrack(trackA))
                    .put("positionMs", 0L)
                    .put("positionAnchorServerMs", now)
                    .put("scheduledStartServerMs", JSONObject.NULL)
                    .put("playbackRate", 1.0)
                    .put("revision", 1)
            )
        }
        manager.handleInbound(
            JamWsInbound.Welcome(
                serverTimeMs = now,
                participant = JamJson.parseParticipant(host),
                room = JamJson.parseRoomSnapshot(roomWithA),
                chatHistory = emptyList(),
                replay = null,
                recommendedHeartbeatIntervalMs = 60_000L,
                recommendedSyncCheckIntervalMs = 60_000L,
                reconnectBaseMs = 1_000L,
                reconnectMaxMs = 5_000L,
                connectionDeadlineMs = null
            )
        )
        // Transition A -> B so Song A enters roomTrackHistory
        val pbB = JSONObject()
            .put("status", "playing")
            .put("track", JamJson.encodeTrack(trackB))
            .put("positionMs", 0L)
            .put("positionAnchorServerMs", now)
            .put("scheduledStartServerMs", JSONObject.NULL)
            .put("playbackRate", 1.0)
            .put("revision", 2)
        manager.handleInbound(
            JamWsInbound.Event(
                JamEventEnvelope(seq = 2, version = 2, type = "playback_state", roomCode = "AB7K9P", serverTimeMs = now, payload = JSONObject().put("playback", pbB))
            )
        )
        testScheduler.runCurrent()
        ws.sentFrames.clear()

        // 1. First press mid-song restarts current track via playback_seek(0)
        manager.onLocalSkipPrevious(currentPositionMs = 15_000L)
        assertEquals("playback_seek", ws.sentFrames.last().getString("type"))
        assertEquals(0L, ws.sentFrames.last().getLong("positionMs"))
        assertEquals(2, ws.sentFrames.last().getInt("expectedRevision"))

        // 2. Quick second press when WS fails must NOT lose Song A from history
        now += 1_000L
        ws.shouldSucceed = false
        manager.onLocalSkipPrevious(currentPositionMs = 500L)
        assertEquals("playback_change_track", ws.sentFrames.last().getString("type"))
        assertEquals("yt_trackA11111", ws.sentFrames.last().getJSONObject("track").getString("trackId"))
        assertTrue(manager.uiState.value.statusNotice.orEmpty().contains("track change"))

        // 3. Retrying near start after WS recovers sends Song A again and echoes without ping-pong
        ws.shouldSucceed = true
        manager.onLocalSkipPrevious(currentPositionMs = 500L)
        val prevFrame = ws.sentFrames.last()
        assertEquals("playback_change_track", prevFrame.getString("type"))
        assertEquals("yt_trackA11111", prevFrame.getJSONObject("track").getString("trackId"))
        assertTrue(prevFrame.getBoolean("autoPlay"))
        assertEquals(0L, prevFrame.getLong("positionMs"))
        assertEquals(2, prevFrame.getInt("expectedRevision"))

        val pbBackToA = JSONObject()
            .put("status", "playing")
            .put("track", JamJson.encodeTrack(trackA))
            .put("positionMs", 0L)
            .put("positionAnchorServerMs", now)
            .put("scheduledStartServerMs", JSONObject.NULL)
            .put("playbackRate", 1.0)
            .put("revision", 3)
        manager.handleInbound(
            JamWsInbound.Event(
                JamEventEnvelope(seq = 3, version = 3, type = "playback_state", roomCode = "AB7K9P", serverTimeMs = now, payload = JSONObject().put("playback", pbBackToA))
            )
        )
        testScheduler.runCurrent()

        // 4. With history now empty (no ping-pong push of Song B), near-start previous seeks to 0
        now += 5_000L
        manager.onLocalSkipPrevious(currentPositionMs = 500L)
        assertEquals("playback_seek", ws.sentFrames.last().getString("type"))
        assertEquals(0L, ws.sentFrames.last().getLong("positionMs"))
        assertEquals(3, ws.sentFrames.last().getInt("expectedRevision"))

        manager.handleInbound(JamWsInbound.Closed(JamWebSocketClient.CLOSE_ROOM_CLOSED, "room_closed", false))
    }

    @Test
    fun playbackManagerRoutesAllLocalControlsToJamBeforeMutatingLocalState() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val pm = com.example.playback.PlaybackManager(context, repository = null)
        val events = mutableListOf<String>()
        pm.setLocalCommandListener(object : JamLocalCommandListener {
            override fun onLocalPlayPause(willPlay: Boolean, positionMs: Long) { events += "playPause:$willPlay" }
            override fun onLocalSeek(positionMs: Long) { events += "seek:$positionMs" }
            override fun onLocalSkipNext() { events += "next" }
            override fun onLocalSkipPrevious(currentPositionMs: Long) { events += "previous" }
            override fun onLocalTrackSelected(track: MusicTrack) { events += "track:${track.id}" }
            override fun onLocalTrackEnded(trackId: String) { events += "ended:$trackId" }
        })

        val track = MusicTrack("yt_abcdefghijk", "Local Tap", "Artist", "Album", 180_000L, "", "https://stream")
        pm.playPause()
        pm.seekTo(42_000L)
        pm.skipNext()
        pm.skipPrevious()
        pm.playTrack(track)

        assertEquals(
            listOf("playPause:true", "seek:42000", "next", "previous", "track:yt_abcdefghijk"),
            events
        )
        assertNull("Jam intercept must not mutate local currentTrack", pm.uiState.value.currentTrack)
        assertEquals(0L, pm.uiState.value.currentPositionMs)
        pm.setLocalCommandListener(null)
    }

    private class RecordingJamWebSocketClient(
        var shouldSucceed: Boolean = true
    ) : JamWebSocketClient() {
        val sentFrames = mutableListOf<JSONObject>()
        override fun connect(url: String, token: String, lastSeq: Int?, onMessage: (JamWsInbound) -> Unit) = Unit
        override fun send(frame: JSONObject): Boolean {
            sentFrames += JSONObject(frame.toString())
            return shouldSucceed
        }
        override fun disconnect(code: Int, reason: String) = Unit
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
