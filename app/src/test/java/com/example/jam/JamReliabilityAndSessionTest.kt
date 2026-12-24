package com.example.jam

import android.app.Application
import android.view.KeyEvent
import androidx.media3.common.MediaItem
import com.example.data.model.MusicTrack
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class JamReliabilityAndSessionTest {

    @After
    fun tearDown() {
        JamMediaSessionGate.clear()
    }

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

    private fun participantJson(id: String, name: String, role: String): JSONObject =
        JSONObject()
            .put("id", id)
            .put("displayName", name)
            .put("role", role)
            .put("joinedAt", 1_000L)
            .put("lastSeenAt", 1_000L)
            .put("connectionState", "online")

    private fun roomJson(
        code: String = "AB7K9P",
        mode: String = "host_only",
        seq: Int = 1,
        participants: JSONArray = JSONArray().put(participantJson("p_host", "Host", "host")),
        track: JamTrackDescriptor? = null,
        playbackStatus: String = "idle",
        revision: Int = 0
    ): JSONObject =
        JSONObject()
            .put("code", code)
            .put("status", "active")
            .put("mode", mode)
            .put("requireInvite", false)
            .put("inviteId", "AbCdEfGh12345678_-xy")
            .put("hostId", "p_host")
            .put("version", seq)
            .put("seq", seq)
            .put("createdAt", 1_000L)
            .put("updatedAt", 1_000L)
            .put("expiresAt", 999_999L)
            .put("maxParticipants", 5)
            .put("participantCount", participants.length())
            .put("participants", participants)
            .put(
                "playback",
                JSONObject()
                    .put("status", playbackStatus)
                    .put("track", if (track != null) JamJson.encodeTrack(track) else JSONObject.NULL)
                    .put("positionMs", 0L)
                    .put("positionAnchorServerMs", 1_000L)
                    .put("scheduledStartServerMs", JSONObject.NULL)
                    .put("playbackRate", 1.0)
                    .put("revision", revision)
                    .put("updatedBy", JSONObject.NULL)
                    .put("lastCommandId", JSONObject.NULL)
                    .put("updatedAt", 1_000L)
            )
            .put(
                "queue",
                JSONObject()
                    .put("revision", 0)
                    .put("items", JSONArray())
            )
            .put("serverTimeMs", 1_000L)

    private fun authPayload(
        role: String = "host",
        mode: String = "host_only",
        track: JamTrackDescriptor? = null,
        selfId: String = if (role == "host") "p_host" else "p_guest"
    ): String {
        val participants = if (selfId == "p_host") {
            JSONArray().put(participantJson("p_host", "Host", role))
        } else {
            JSONArray()
                .put(participantJson("p_host", "Host", "host"))
                .put(participantJson(selfId, "Guest", role))
        }
        val self = participantJson(selfId, if (selfId == "p_host") "Host" else "Guest", role)
        return JSONObject()
            .put("v", 1)
            .put("room", roomJson(mode = mode, participants = participants, track = track, playbackStatus = if (track != null) "playing" else "idle", revision = if (track != null) 1 else 0))
            .put("participant", self)
            .put("token", "wtj1.test.token")
            .put("tokenExpiresAt", System.currentTimeMillis() + 3_600_000L)
            .put("websocketPath", "/api/jam/websocket")
            .toString()
    }

    private fun onlineTrack(id: String, title: String): MusicTrack = MusicTrack(
        id = id,
        title = title,
        artist = "Artist",
        album = "Album",
        durationMs = 180_000L,
        coverUrl = "https://example.com/art.jpg",
        audioUrl = "https://example.com/audio.mp3",
        source = "YOUTUBE"
    )

    private fun descriptorFor(id: String, title: String): JamTrackDescriptor =
        JamTrackMapper.fromMusicTrack(onlineTrack(id, title))

    private fun awaitUntil(
        scheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
        timeoutMs: Long = 3_000L,
        condition: () -> Boolean
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
            scheduler.runCurrent()
        }
        scheduler.runCurrent()
    }

    @Test
    fun preJamQueueIsCapturedBeforeTakeoverNotOverwrittenAndRestoredOnAllExitPaths() = runTest {
        val exits: List<suspend (JamManager, RecordingJamWs) -> Unit> = listOf(
            { mgr, _ -> mgr.leaveRoom() },
            { mgr, _ -> mgr.closeRoom() },
            { mgr, _ -> mgr.handleInbound(JamWsInbound.Closed(JamWebSocketClient.CLOSE_ROOM_CLOSED, "closed", false)) },
            { mgr, _ -> mgr.handleInbound(JamWsInbound.Closed(JamWebSocketClient.CLOSE_REVOKED_OR_KICKED, "kicked", false)) },
            { mgr, _ -> mgr.handleInbound(JamWsInbound.Closed(JamWebSocketClient.CLOSE_ROOM_UNAVAILABLE, "expired", false)) },
            { mgr, _ -> mgr.handleInbound(JamWsInbound.Error(JamError("TOKEN_REVOKED", "Revoked"), null)) },
            { mgr, _ -> mgr.handleInbound(JamWsInbound.Error(JamError("ROOM_CLOSED", "Closed"), null)) },
            { mgr, _ ->
                mgr.handleInbound(
                    JamWsInbound.Event(
                        JamEventEnvelope(seq = 9, version = 9, type = "room_closed", roomCode = "AB7K9P", serverTimeMs = 9_000L, payload = JSONObject())
                    )
                )
            },
            { mgr, _ ->
                mgr.handleInbound(
                    JamWsInbound.Event(
                        JamEventEnvelope(
                            seq = 10,
                            version = 10,
                            type = "participant_kicked",
                            roomCode = "AB7K9P",
                            serverTimeMs = 10_000L,
                            payload = JSONObject().put("targetParticipantId", "p_host").put("displayName", "Host")
                        )
                    )
                )
            }
        )

        for ((index, triggerExit) in exits.withIndex()) {
            val api = JamApiClient(
                baseUrl = "https://wavtape-jam-backend.vercel.app",
                httpClient = fakeClient { req ->
                    when {
                        req.method == "POST" && req.url.encodedPath == "/api/jam/rooms" ->
                            201 to authPayload(role = "host", mode = "host_only", track = descriptorFor("yt_jam1111111", "Jam Song 1"))
                        req.url.encodedPath.endsWith("/leave") ->
                            200 to JSONObject().put("left", true).put("room", roomJson()).toString()
                        req.url.encodedPath.endsWith("/close") ->
                            200 to JSONObject().put("room", roomJson().put("status", "closed")).toString()
                        else -> 404 to "{}"
                    }
                }
            )
            val ws = RecordingJamWs()
            val bridge = SessionTrackingBridge(
                initialQueue = listOf(onlineTrack("yt_orig1", "Original 1"), onlineTrack("yt_orig2", "Original 2")),
                initialIndex = 1,
                initialPositionMs = 42_000L
            )
            val resolver = object : JamTrackResolver {
                override suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult =
                    JamTrackResolutionResult.Resolved(onlineTrack(descriptor.trackId, descriptor.title))
            }
            val manager = JamManager(
                apiClient = api,
                wsClient = ws,
                sessionStore = null,
                trackResolver = resolver,
                playbackBridge = bridge,
                repository = null,
                scope = backgroundScope,
                clockSync = JamClockSync { 1_000L },
                nowMs = { 1_000L }
            )

            manager.createRoom("Host", JamRoomMode.HOST_ONLY)
            awaitUntil(testScheduler) { bridge.loadCount >= 1 }

            // First Jam track captured original session before takeover.
            assertEquals("exit#$index capture count", 1, bridge.captureCount)
            assertEquals("exit#$index jam track loaded", "yt_jam1111111", bridge.currentTrackId())
            assertEquals("exit#$index order", listOf("capture", "load:yt_jam1111111"), bridge.events.take(2))

            // Second Jam track must NOT overwrite the saved original session.
            val pb2 = JSONObject()
                .put("status", "playing")
                .put("track", JamJson.encodeTrack(descriptorFor("yt_jam2222222", "Jam Song 2")))
                .put("positionMs", 12_000L)
                .put("positionAnchorServerMs", 2_000L)
                .put("scheduledStartServerMs", JSONObject.NULL)
                .put("playbackRate", 1.0)
                .put("revision", 2)
            manager.handleInbound(
                JamWsInbound.Event(
                    JamEventEnvelope(seq = 2, version = 2, type = "playback_state", roomCode = "AB7K9P", serverTimeMs = 2_000L, payload = JSONObject().put("playback", pb2))
                )
            )
            awaitUntil(testScheduler) { bridge.loadCount >= 2 }
            assertEquals("exit#$index original snapshot preserved", listOf("yt_orig1", "yt_orig2"), bridge.savedSnapshot?.map { it.id })
            assertEquals("exit#$index restore not yet called", 0, bridge.restoreCount)

            // Temporary rollover / disconnect must NOT restore the original queue or clear MediaSession gate.
            manager.handleInbound(JamWsInbound.Closed(JamWebSocketClient.CLOSE_SESSION_ROLLOVER, "rollover", false))
            testScheduler.runCurrent()
            assertEquals("exit#$index no restore on rollover", 0, bridge.restoreCount)
            assertTrue("exit#$index gate stays active on rollover", JamMediaSessionGate.isActive)

            // Trigger terminal exit.
            val sentBeforeExit = ws.sentFrames.size
            triggerExit(manager, ws)
            awaitUntil(testScheduler) { bridge.restoreCount >= 1 }

            assertEquals("exit#$index restore count", 1, bridge.restoreCount)
            assertEquals("exit#$index restored queue", listOf("yt_orig1", "yt_orig2"), bridge.activeQueue.map { it.id })
            assertEquals("exit#$index restored index", 1, bridge.activeIndex)
            assertEquals("exit#$index restored position", 42_000L, bridge.currentPos)
            assertEquals("exit#$index no duplicate WS commands on restore", sentBeforeExit, ws.sentFrames.size)
            assertFalse("exit#$index gate cleared on exit", JamMediaSessionGate.isActive)
            assertNull("exit#$index listener detached on exit", bridge.listener)
        }
    }

    @Test
    fun leavingIdleRoomDoesNotDisruptUntouchedLocalPlayback() = runTest {
        val api = JamApiClient(
            baseUrl = "https://wavtape-jam-backend.vercel.app",
            httpClient = fakeClient { req ->
                when {
                    req.method == "POST" && req.url.encodedPath == "/api/jam/rooms" ->
                        201 to authPayload(role = "host", mode = "host_only", track = null)
                    req.url.encodedPath.endsWith("/leave") ->
                        200 to JSONObject().put("left", true).put("room", roomJson()).toString()
                    else -> 404 to "{}"
                }
            }
        )
        val bridge = SessionTrackingBridge(
            initialQueue = listOf(onlineTrack("yt_keep1", "Keep Playing")),
            initialIndex = 0,
            initialPositionMs = 99_000L
        )
        val resolver = object : JamTrackResolver {
            override suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult =
                JamTrackResolutionResult.Resolved(onlineTrack(descriptor.trackId, descriptor.title))
        }
        val manager = JamManager(
            apiClient = api,
            wsClient = RecordingJamWs(),
            sessionStore = null,
            trackResolver = resolver,
            playbackBridge = bridge,
            repository = null,
            scope = backgroundScope,
            clockSync = JamClockSync { 1_000L },
            nowMs = { 1_000L }
        )

        manager.createRoom("Host", JamRoomMode.HOST_ONLY)
        awaitUntil(testScheduler) { manager.uiState.value.inRoom }
        assertTrue(manager.uiState.value.inRoom)
        assertEquals(0, bridge.loadCount)

        manager.leaveRoom()
        awaitUntil(testScheduler) { !manager.uiState.value.inRoom }

        // No Jam track took over, so active local playback stayed untouched at 99s.
        assertEquals(listOf("yt_keep1"), bridge.activeQueue.map { it.id })
        assertEquals(99_000L, bridge.currentPos)
        assertFalse(JamMediaSessionGate.isActive)
    }

    @Test
    fun mediaSessionGateEnforcesHostOnlyRoutesPermittedAndPassesThroughWhenInactive() = runTest {
        // Inactive: full passthrough.
        assertEquals(JamSessionDecision.ALLOW, JamMediaSessionGate.evaluateTransportCommand())
        assertEquals(JamSessionDecision.ALLOW, JamMediaSessionGate.evaluateMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertFalse(
            JamMediaSessionGate.handleMediaKeyEvent(
                keyCode = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                isActionDown = true,
                isCurrentlyPlaying = false,
                currentPositionMs = 1_000L
            )
        )

        // Join as guest in HOST_ONLY room.
        val api = JamApiClient(
            baseUrl = "https://wavtape-jam-backend.vercel.app",
            httpClient = fakeClient { req ->
                when {
                    req.method == "POST" && req.url.encodedPath == "/api/jam/rooms/AB7K9P/join" ->
                        200 to authPayload(role = "participant", mode = "host_only", selfId = "p_guest")
                    else -> 404 to "{}"
                }
            }
        )
        val ws = RecordingJamWs()
        val bridge = SessionTrackingBridge(emptyList(), 0, 0L)
        val resolver = object : JamTrackResolver {
            override suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult =
                JamTrackResolutionResult.Resolved(onlineTrack(descriptor.trackId, descriptor.title))
        }
        val manager = JamManager(
            apiClient = api,
            wsClient = ws,
            sessionStore = null,
            trackResolver = resolver,
            playbackBridge = bridge,
            repository = null,
            scope = backgroundScope,
            clockSync = JamClockSync { 1_000L },
            nowMs = { 1_000L }
        )

        manager.joinRoomByCode("AB7K9P", "Guest")
        awaitUntil(testScheduler) { manager.uiState.value.inRoom }

        assertTrue(JamMediaSessionGate.isActive)
        assertFalse(JamMediaSessionGate.canControlPlayback)
        assertEquals(JamSessionDecision.DENY_HOST_ONLY, JamMediaSessionGate.evaluateTransportCommand())

        // Every media transport key is blocked & consumed (DOWN + UP) with 0 WS commands sent.
        val keys = listOf(
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_STOP
        )
        for (key in keys) {
            assertTrue(
                JamMediaSessionGate.handleMediaKeyEvent(key, isActionDown = true, isCurrentlyPlaying = true, currentPositionMs = 15_000L)
            )
            assertTrue(
                JamMediaSessionGate.handleMediaKeyEvent(key, isActionDown = false, isCurrentlyPlaying = true, currentPositionMs = 15_000L)
            )
        }
        JamMediaSessionGate.dispatchPlay(10_000L)
        JamMediaSessionGate.dispatchPause(10_000L)
        JamMediaSessionGate.dispatchSeekTo(20_000L)
        JamMediaSessionGate.dispatchSkipNext()
        JamMediaSessionGate.dispatchSkipPrevious(5_000L)

        assertTrue("Unauthorized guest MediaSession commands must send 0 WS frames", ws.sentFrames.isEmpty())
        assertTrue(manager.uiState.value.statusNotice.orEmpty().contains("Host Only"))

        // Switch room to COLLABORATIVE -> gate updates immediately and routes MediaSession commands to WS.
        manager.handleInbound(
            JamWsInbound.Event(
                JamEventEnvelope(
                    seq = 2,
                    version = 2,
                    type = "room_mode_changed",
                    roomCode = "AB7K9P",
                    serverTimeMs = 2_000L,
                    payload = JSONObject().put("mode", "collaborative").put("requireInvite", false)
                )
            )
        )
        testScheduler.runCurrent()

        assertTrue(JamMediaSessionGate.canControlPlayback)
        assertEquals(JamSessionDecision.ROUTED_TO_JAM, JamMediaSessionGate.evaluateTransportCommand())

        assertTrue(
            JamMediaSessionGate.handleMediaKeyEvent(
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                isActionDown = true,
                isCurrentlyPlaying = true,
                currentPositionMs = 10_000L,
                seekForwardIncrementMs = 15_000L
            )
        )
        assertEquals("playback_seek", ws.sentFrames.last().getString("type"))
        assertEquals(25_000L, ws.sentFrames.last().getLong("positionMs"))

        assertTrue(
            JamMediaSessionGate.handleMediaKeyEvent(
                KeyEvent.KEYCODE_MEDIA_NEXT,
                isActionDown = true,
                isCurrentlyPlaying = true,
                currentPositionMs = 25_000L
            )
        )
        assertEquals("playback_skip", ws.sentFrames.last().getString("type"))

        assertTrue(
            JamMediaSessionGate.handleMediaKeyEvent(
                KeyEvent.KEYCODE_MEDIA_PAUSE,
                isActionDown = true,
                isCurrentlyPlaying = true,
                currentPositionMs = 25_000L
            )
        )
        assertEquals("playback_pause", ws.sentFrames.last().getString("type"))

        // Demoted or back to HOST_ONLY -> gate locks again immediately.
        manager.handleInbound(
            JamWsInbound.Event(
                JamEventEnvelope(
                    seq = 3,
                    version = 3,
                    type = "room_mode_changed",
                    roomCode = "AB7K9P",
                    serverTimeMs = 3_000L,
                    payload = JSONObject().put("mode", "host_only").put("requireInvite", false)
                )
            )
        )
        testScheduler.runCurrent()
        assertFalse(JamMediaSessionGate.canControlPlayback)
        assertEquals(JamSessionDecision.DENY_HOST_ONLY, JamMediaSessionGate.evaluateTransportCommand())

        // Non-media keys stay untouched even in Jam.
        assertEquals(JamSessionDecision.ALLOW, JamMediaSessionGate.evaluateMediaKey(KeyEvent.KEYCODE_VOLUME_UP))
        assertFalse(JamMediaSessionGate.handleMediaKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, true, true, 0L))

        manager.handleInbound(JamWsInbound.Closed(JamWebSocketClient.CLOSE_ROOM_CLOSED, "closed", false))
    }

    @Test
    fun localOnlyTracksAreBlockedWithoutSendingPathsOrDivergingPlayback() = runTest {
        val api = JamApiClient(
            baseUrl = "https://wavtape-jam-backend.vercel.app",
            httpClient = fakeClient { req ->
                if (req.method == "POST" && req.url.encodedPath == "/api/jam/rooms") {
                    201 to authPayload(role = "host", mode = "host_only", track = descriptorFor("yt_shared1111", "Shared Track"))
                } else 404 to "{}"
            }
        )
        val ws = RecordingJamWs()
        val bridge = SessionTrackingBridge(emptyList(), 0, 0L)
        val resolver = object : JamTrackResolver {
            override suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult =
                JamTrackResolutionResult.Resolved(onlineTrack(descriptor.trackId, descriptor.title))
        }
        val manager = JamManager(
            apiClient = api,
            wsClient = ws,
            sessionStore = null,
            trackResolver = resolver,
            playbackBridge = bridge,
            repository = null,
            scope = backgroundScope,
            clockSync = JamClockSync { 1_000L },
            nowMs = { 1_000L }
        )

        manager.createRoom("Host", JamRoomMode.HOST_ONLY)
        awaitUntil(testScheduler) { bridge.loadCount >= 1 }
        val framesAfterJoin = ws.sentFrames.size

        val localTracks = listOf(
            MusicTrack("local-audio-42", "Private Voice Memo", "Me", "Phone", 60_000L, "content://media/private/1", "file:///storage/emulated/0/Music/secret.flac", source = "LOCAL"),
            MusicTrack("local-dsd-9", "My DSD File", "Band", "Tape", 180_000L, "", "/sdcard/dsd/album.dsf", source = "LOCAL"),
            MusicTrack("custom_id_1", "Local Source Track", "Artist", "Album", 120_000L, "", "content://com.android.providers/audio/99", source = "LOCAL")
        )

        for (local in localTracks) {
            manager.onLocalTrackSelected(local)
            assertTrue(manager.uiState.value.statusNotice.orEmpty().contains("local file", ignoreCase = true))
            assertFalse(manager.uiState.value.statusNotice.orEmpty().contains("file://"))
            assertFalse(manager.uiState.value.statusNotice.orEmpty().contains("content://"))
            assertFalse(manager.uiState.value.statusNotice.orEmpty().contains("/sdcard/"))

            manager.playTrackInRoom(local)
            manager.addTrackToQueue(local)
            manager.playOrResume(track = local)

            bridge.activeTrackOverride = local
            manager.shareCurrentLocalTrack()
            manager.addCurrentTrackToQueue()
            bridge.activeTrackOverride = null
        }

        // Zero frames sent to backend, active Jam track stays intact.
        assertEquals(framesAfterJoin, ws.sentFrames.size)
        assertEquals("yt_shared1111", bridge.currentTrackId())
        assertTrue(manager.uiState.value.room?.queue?.items.isNullOrEmpty())

        // Verify pending batch is single-consumption and cleared on JamMediaSessionGate.clear().
        val batch = JamPendingPlayerBatch(
            items = listOf(MediaItem.Builder().setMediaId("yt_shared1111").build()),
            startIndex = 0,
            startPositionMs = 5_000L,
            playImmediately = true,
            isRestore = true
        )
        JamMediaSessionGate.stageBatch(batch)
        assertNotNull(JamMediaSessionGate.takePendingBatch())
        assertNull(JamMediaSessionGate.takePendingBatch())

        JamMediaSessionGate.stageBatch(batch)
        JamMediaSessionGate.clear()
        assertNull(JamMediaSessionGate.takePendingBatch())
    }

    private class RecordingJamWs : JamWebSocketClient() {
        val sentFrames = mutableListOf<JSONObject>()
        override fun connect(url: String, token: String, lastSeq: Int?, onMessage: (JamWsInbound) -> Unit) = Unit
        override fun send(frame: JSONObject): Boolean {
            sentFrames += JSONObject(frame.toString())
            return true
        }
        override fun disconnect(code: Int, reason: String) = Unit
    }

    private class SessionTrackingBridge(
        initialQueue: List<MusicTrack>,
        initialIndex: Int,
        initialPositionMs: Long
    ) : JamPlaybackBridge {
        var listener: JamLocalCommandListener? = null
        var activeQueue: List<MusicTrack> = initialQueue
        var activeIndex: Int = initialIndex
        var currentPos: Long = initialPositionMs
        var playing: Boolean = initialQueue.isNotEmpty()
        var activeTrackOverride: MusicTrack? = null

        var savedSnapshot: List<MusicTrack>? = null
        var savedIndex: Int = 0
        var savedPos: Long = 0L
        var savedPlaying: Boolean = false
        var tookOver: Boolean = false

        var captureCount: Int = 0
        var loadCount: Int = 0
        var restoreCount: Int = 0
        val events = mutableListOf<String>()

        override fun setLocalCommandListener(listener: JamLocalCommandListener?) {
            this.listener = listener
        }

        override fun captureOriginalSessionForJam() {
            if (savedSnapshot != null) return
            captureCount++
            savedSnapshot = activeQueue.toList()
            savedIndex = activeIndex
            savedPos = currentPos
            savedPlaying = playing
            events += "capture"
        }

        override fun restoreOriginalSessionAfterJam() {
            val snapshot = savedSnapshot
            savedSnapshot = null
            val wasTakenOver = tookOver
            tookOver = false
            JamMediaSessionGate.setTakenOverPlayback(false)
            if (wasTakenOver && snapshot != null) {
                restoreCount++
                activeQueue = snapshot
                activeIndex = savedIndex
                currentPos = savedPos
                playing = savedPlaying
                events += "restore"
            }
        }

        override fun playResolvedTrackForJam(
            track: MusicTrack,
            positionMs: Long,
            playImmediately: Boolean,
            playbackRate: Float
        ) {
            captureOriginalSessionForJam()
            tookOver = true
            loadCount++
            JamMediaSessionGate.setTakenOverPlayback(true)
            activeQueue = listOf(track)
            activeIndex = 0
            currentPos = positionMs
            playing = playImmediately
            events += "load:${track.id}"
        }

        override fun setPlayingForJam(playing: Boolean, positionMs: Long?, playbackRate: Float?) {
            this.playing = playing
            if (positionMs != null) currentPos = positionMs
        }

        override fun seekForJam(positionMs: Long) {
            currentPos = positionMs
        }

        override fun setPlaybackSpeedForJam(speed: Float) = Unit
        override fun currentTrack(): MusicTrack? = activeTrackOverride ?: activeQueue.getOrNull(activeIndex)
        override fun currentTrackId(): String? = currentTrack()?.id
        override fun isPlaying(): Boolean = playing
        override fun isBuffering(): Boolean = false
        override fun currentPositionMs(): Long = currentPos
    }
}
