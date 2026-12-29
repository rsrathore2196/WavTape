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
        val ws = RecordingJamWs()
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
        awaitUntil(testScheduler) { manager.uiState.value.inRoom }
        assertTrue(manager.uiState.value.inRoom)
        assertEquals(0, bridge.loadCount)
        assertFalse(JamMediaSessionGate.isActive)
        assertFalse(bridge.listener?.ownsJamPlayback() ?: true)
        bridge.listener?.onLocalPlayPause(false, bridge.currentPos)
        bridge.listener?.onLocalPlayPause(true, bridge.currentPos)
        assertTrue("Empty-room transport must not reach Jam", ws.sentFrames.isEmpty())
        assertTrue("Empty-room reconciliation must not pause local playback", bridge.playing)
        assertEquals(0, bridge.setPlayingCount)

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
                        200 to authPayload(
                            role = "participant",
                            mode = "host_only",
                            track = descriptorFor("yt_gate000001", "Shared Track"),
                            selfId = "p_guest"
                        )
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

    @Test
    fun guardingPlayerBlocksAllDirectExoPlayerMutationsInHostOnlyAndRoutesPermittedCommands() {
        val stateNotifications = mutableListOf<String>()
        JamMediaSessionGate.setStateChangeListener { stateNotifications += "changed:${JamMediaSessionGate.isActive}:${JamMediaSessionGate.canControlPlayback}" }
        try {
            val mutations = mutableListOf<String>()
            val volumeCalls = mutableListOf<String>()
            val rawPlayer = recordingPlayer(
                mutations = mutations,
                volumeCalls = volumeCalls,
                currentPositionMs = 20_000L,
                currentMediaItemIndex = 0,
                seekForwardIncrementMs = 10_000L,
                seekBackIncrementMs = 5_000L
            )
            val guarded = com.example.jam.JamGuardingPlayer(rawPlayer)
            val item = MediaItem.Builder().setMediaId("yt_sample1").build()

            // 1. Inactive Jam: all playback controls pass straight through to raw player.
            guarded.play()
            guarded.pause()
            guarded.setPlayWhenReady(true)
            guarded.stop()
            guarded.prepare()
            guarded.seekTo(12_000L)
            guarded.seekToNext()
            guarded.seekToPrevious()
            guarded.setRepeatMode(androidx.media3.common.Player.REPEAT_MODE_ALL)
            guarded.setShuffleModeEnabled(true)
            guarded.setPlaybackParameters(androidx.media3.common.PlaybackParameters(1.25f))
            guarded.setPlaybackSpeed(1.5f)
            guarded.setMediaItem(item)
            guarded.clearMediaItems()
            assertTrue("Inactive Jam should pass play/pause/seek/repeat/shuffle/speed/queue to player", mutations.size >= 14)
            mutations.clear()

            // 2. Active Jam, HOST_ONLY guest: 0 mutations reach ExoPlayer; all transport/queue/mode/speed commands blocked.
            val handlerCalls = mutableListOf<String>()
            val handler = object : JamMediaSessionCommandHandler {
                override fun onMediaPlay(positionMs: Long) { handlerCalls += "play:$positionMs" }
                override fun onMediaPause(positionMs: Long) { handlerCalls += "pause:$positionMs" }
                override fun onMediaTogglePlayPause(isCurrentlyPlaying: Boolean, positionMs: Long) { handlerCalls += "toggle:$isCurrentlyPlaying:$positionMs" }
                override fun onMediaSeekTo(positionMs: Long) { handlerCalls += "seek:$positionMs" }
                override fun onMediaSkipNext() { handlerCalls += "next" }
                override fun onMediaSkipPrevious(currentPositionMs: Long) { handlerCalls += "prev:$currentPositionMs" }
                override fun onMediaPermissionBlocked(actionLabel: String) { handlerCalls += "blocked:$actionLabel" }
                override fun onMediaUnsupportedInJam(actionLabel: String) { handlerCalls += "unsupported:$actionLabel" }
            }
            JamMediaSessionGate.updateState(active = true, canControl = false, handler = handler)
            assertEquals(listOf("changed:true:false"), stateNotifications)

            // Same state update must NOT emit duplicate notification.
            JamMediaSessionGate.updateState(active = true, canControl = false, handler = handler)
            assertEquals(1, stateNotifications.size)

            guarded.play()
            guarded.pause()
            guarded.setPlayWhenReady(true)
            guarded.setPlayWhenReady(false)
            guarded.stop()
            guarded.prepare()
            guarded.seekTo(30_000L)
            guarded.seekTo(1, 30_000L)
            guarded.seekToDefaultPosition()
            guarded.seekToDefaultPosition(1)
            guarded.seekForward()
            guarded.seekBack()
            guarded.seekToNext()
            guarded.seekToNextMediaItem()
            guarded.seekToPrevious()
            guarded.seekToPreviousMediaItem()
            guarded.setRepeatMode(androidx.media3.common.Player.REPEAT_MODE_ONE)
            guarded.setShuffleModeEnabled(true)
            guarded.setPlaybackParameters(androidx.media3.common.PlaybackParameters(1.5f))
            guarded.setPlaybackSpeed(1.5f)
            guarded.setMediaItem(item)
            guarded.setMediaItems(mutableListOf(item))
            guarded.addMediaItem(item)
            guarded.addMediaItems(mutableListOf(item))
            guarded.replaceMediaItem(0, item)
            guarded.removeMediaItem(0)
            guarded.moveMediaItem(0, 0)
            guarded.clearMediaItems()

            assertTrue("Unauthorized guest must never mutate ExoPlayer: $mutations", mutations.isEmpty())
            assertTrue("All blocked commands must notify handler", handlerCalls.all { it.startsWith("blocked:") })
            assertEquals(28, handlerCalls.size)

            // Volume controls remain fully functional in HOST_ONLY guest mode.
            guarded.volume = 0.5f
            @Suppress("DEPRECATION")
            guarded.increaseDeviceVolume()
            @Suppress("DEPRECATION")
            guarded.decreaseDeviceVolume()
            guarded.setDeviceVolume(5, 0)
            guarded.setDeviceMuted(true, 0)
            assertEquals(5, volumeCalls.size)

            // Session-level command evaluation & available command filtering.
            val allCommands = androidx.media3.session.MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
            val guestFiltered = JamMediaSessionGate.filterPlayerCommands(allCommands)
            assertFalse(guestFiltered.contains(androidx.media3.common.Player.COMMAND_PLAY_PAUSE))
            assertFalse(guestFiltered.contains(androidx.media3.common.Player.COMMAND_STOP))
            assertFalse(guestFiltered.contains(androidx.media3.common.Player.COMMAND_PREPARE))
            assertFalse(guestFiltered.contains(androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
            assertFalse(guestFiltered.contains(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT))
            assertFalse(guestFiltered.contains(androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS))
            assertFalse(guestFiltered.contains(androidx.media3.common.Player.COMMAND_SET_REPEAT_MODE))
            assertFalse(guestFiltered.contains(androidx.media3.common.Player.COMMAND_SET_SHUFFLE_MODE))
            assertFalse(guestFiltered.contains(androidx.media3.common.Player.COMMAND_SET_SPEED_AND_PITCH))
            assertFalse(guestFiltered.contains(androidx.media3.common.Player.COMMAND_SET_MEDIA_ITEM))
            assertFalse(guestFiltered.contains(androidx.media3.common.Player.COMMAND_CHANGE_MEDIA_ITEMS))
            assertTrue(guestFiltered.contains(androidx.media3.common.Player.COMMAND_GET_VOLUME))
            assertTrue(guestFiltered.contains(androidx.media3.common.Player.COMMAND_SET_VOLUME))
            assertTrue(guestFiltered.contains(androidx.media3.common.Player.COMMAND_ADJUST_DEVICE_VOLUME))
            assertTrue(guestFiltered.contains(androidx.media3.common.Player.COMMAND_GET_CURRENT_MEDIA_ITEM))

            assertEquals(
                JamPlayerCommandOutcome.DENY_PERMISSION,
                JamMediaSessionGate.evaluatePlayerCommand(androidx.media3.common.Player.COMMAND_PLAY_PAUSE)
            )
            assertEquals(
                JamPlayerCommandOutcome.DENY_PERMISSION,
                JamMediaSessionGate.evaluatePlayerCommand(androidx.media3.common.Player.COMMAND_SET_REPEAT_MODE)
            )
            assertEquals(
                JamPlayerCommandOutcome.ALLOW_DIRECT,
                JamMediaSessionGate.evaluatePlayerCommand(androidx.media3.common.Player.COMMAND_SET_VOLUME)
            )

            // 3. Authorized host/co-host/collaborator: transport routes to JamManager with 0 direct ExoPlayer mutations;
            //    direct repeat/shuffle/speed/queue mutations remain blocked with unsupported notice.
            handlerCalls.clear()
            JamMediaSessionGate.updateState(active = true, canControl = true, handler = handler)
            assertEquals(listOf("changed:true:false", "changed:true:true"), stateNotifications)

            val hostFiltered = JamMediaSessionGate.filterPlayerCommands(allCommands)
            assertTrue(hostFiltered.contains(androidx.media3.common.Player.COMMAND_PLAY_PAUSE))
            assertTrue(hostFiltered.contains(androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
            assertFalse(hostFiltered.contains(androidx.media3.common.Player.COMMAND_SET_REPEAT_MODE))
            assertFalse(hostFiltered.contains(androidx.media3.common.Player.COMMAND_SET_SHUFFLE_MODE))
            assertFalse(hostFiltered.contains(androidx.media3.common.Player.COMMAND_SET_SPEED_AND_PITCH))
            assertFalse(hostFiltered.contains(androidx.media3.common.Player.COMMAND_SET_MEDIA_ITEM))
            assertFalse(hostFiltered.contains(androidx.media3.common.Player.COMMAND_CHANGE_MEDIA_ITEMS))

            assertEquals(
                JamPlayerCommandOutcome.ROUTE_VIA_FORWARDING_PLAYER,
                JamMediaSessionGate.evaluatePlayerCommand(androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            )
            assertEquals(
                JamPlayerCommandOutcome.DENY_UNSUPPORTED_IN_JAM,
                JamMediaSessionGate.evaluatePlayerCommand(androidx.media3.common.Player.COMMAND_SET_SHUFFLE_MODE)
            )

            guarded.play()
            guarded.pause()
            guarded.seekTo(45_000L)
            guarded.seekForward()
            guarded.seekBack()
            guarded.seekToNext()
            guarded.seekToPrevious()
            guarded.prepare()
            guarded.setRepeatMode(androidx.media3.common.Player.REPEAT_MODE_ALL)
            guarded.setShuffleModeEnabled(true)
            guarded.setPlaybackSpeed(1.25f)
            guarded.setMediaItem(item)

            assertTrue("Authorized MediaSession commands must route via Jam, never mutate ExoPlayer: $mutations", mutations.isEmpty())
            assertEquals(
                listOf(
                    "play:20000",
                    "pause:20000",
                    "seek:45000",
                    "seek:30000",
                    "seek:15000",
                    "next",
                    "prev:20000",
                    "unsupported:change repeat mode",
                    "unsupported:change shuffle mode",
                    "unsupported:change playback speed",
                    "unsupported:change tracks or modify the queue"
                ),
                handlerCalls
            )

            // 4. Clearing Jam restores full direct commands and emits state change.
            JamMediaSessionGate.clear()
            assertEquals(listOf("changed:true:false", "changed:true:true", "changed:false:true"), stateNotifications)
            assertEquals(
                JamPlayerCommandOutcome.ALLOW_DIRECT,
                JamMediaSessionGate.evaluatePlayerCommand(androidx.media3.common.Player.COMMAND_SET_REPEAT_MODE)
            )
            assertEquals(allCommands, JamMediaSessionGate.filterPlayerCommands(allCommands))
        } finally {
            JamMediaSessionGate.setStateChangeListener(null)
        }
    }

    @Test
    fun coHostRoleRetainsPlaybackControlInHostOnlyAndLosesItWhenDemoted() = runTest {
        val api = JamApiClient(
            baseUrl = "https://wavtape-jam-backend.vercel.app",
            httpClient = fakeClient { req ->
                when {
                    req.method == "POST" && req.url.encodedPath == "/api/jam/rooms/AB7K9P/join" ->
                        200 to authPayload(
                            role = "co_host",
                            mode = "host_only",
                            track = descriptorFor("yt_gate000002", "Shared Track"),
                            selfId = "p_cohost"
                        )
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

        manager.joinRoomByCode("AB7K9P", "CoHost")
        awaitUntil(testScheduler) { manager.uiState.value.inRoom }

        assertTrue(JamMediaSessionGate.isActive)
        assertTrue(JamMediaSessionGate.canControlPlayback)
        assertEquals(
            JamPlayerCommandOutcome.ROUTE_VIA_FORWARDING_PLAYER,
            JamMediaSessionGate.evaluatePlayerCommand(androidx.media3.common.Player.COMMAND_PLAY_PAUSE)
        )

        // Co-host can issue authoritative playback commands via MediaSession gate.
        JamMediaSessionGate.dispatchSeekTo(33_000L)
        assertEquals("playback_seek", ws.sentFrames.last().getString("type"))
        assertEquals(33_000L, ws.sentFrames.last().getLong("positionMs"))
        val countBeforeDemotion = ws.sentFrames.size

        // Demoting co-host to participant immediately revokes MediaSession control in HOST_ONLY mode.
        manager.handleInbound(
            JamWsInbound.Event(
                JamEventEnvelope(
                    seq = 2,
                    version = 2,
                    type = "participant_role_changed",
                    roomCode = "AB7K9P",
                    serverTimeMs = 2_000L,
                    payload = JSONObject()
                        .put("targetParticipantId", "p_cohost")
                        .put("role", "participant")
                        .put("hostId", "p_host")
                )
            )
        )
        testScheduler.runCurrent()

        assertFalse(JamMediaSessionGate.canControlPlayback)
        assertEquals(
            JamPlayerCommandOutcome.DENY_PERMISSION,
            JamMediaSessionGate.evaluatePlayerCommand(androidx.media3.common.Player.COMMAND_PLAY_PAUSE)
        )
        JamMediaSessionGate.dispatchPlay(33_000L)
        assertEquals(countBeforeDemotion, ws.sentFrames.size)

        manager.handleInbound(JamWsInbound.Closed(JamWebSocketClient.CLOSE_ROOM_CLOSED, "closed", false))
    }

    private fun recordingPlayer(
        mutations: MutableList<String>,
        volumeCalls: MutableList<String>,
        currentPositionMs: Long,
        currentMediaItemIndex: Int,
        seekForwardIncrementMs: Long,
        seekBackIncrementMs: Long
    ): androidx.media3.common.Player {
        val playbackMutationMethods = setOf(
            "play", "pause", "setPlayWhenReady", "stop", "prepare",
            "seekTo", "seekToDefaultPosition", "seekForward", "seekBack",
            "seekToNext", "seekToNextMediaItem", "seekToPrevious", "seekToPreviousMediaItem",
            "setRepeatMode", "setShuffleModeEnabled", "setPlaybackParameters", "setPlaybackSpeed",
            "setMediaItem", "setMediaItems", "addMediaItem", "addMediaItems",
            "replaceMediaItem", "replaceMediaItems", "removeMediaItem", "removeMediaItems",
            "moveMediaItem", "moveMediaItems", "clearMediaItems"
        )
        val volumeMethods = setOf(
            "setVolume", "increaseDeviceVolume", "decreaseDeviceVolume", "setDeviceVolume", "setDeviceMuted"
        )
        return java.lang.reflect.Proxy.newProxyInstance(
            androidx.media3.common.Player::class.java.classLoader,
            arrayOf(androidx.media3.common.Player::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getCurrentPosition" -> currentPositionMs
                "getCurrentMediaItemIndex" -> currentMediaItemIndex
                "getSeekForwardIncrement" -> seekForwardIncrementMs
                "getSeekBackIncrement" -> seekBackIncrementMs
                "getAvailableCommands" -> androidx.media3.session.MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                "getPlaybackParameters" -> androidx.media3.common.PlaybackParameters.DEFAULT
                "getVolume" -> 1f
                "getDeviceVolume" -> 5
                "isPlaying" -> true
                "getPlayWhenReady" -> true
                "isCommandAvailable" -> true
                in playbackMutationMethods -> {
                    mutations += method.name
                    null
                }
                in volumeMethods -> {
                    volumeCalls += method.name
                    null
                }
                else -> when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 0f
                    Double::class.javaPrimitiveType -> 0.0
                    else -> if (method.name == "toString") "RecordingPlayer" else null
                }
            }
        } as androidx.media3.common.Player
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
        var restoreCallCount: Int = 0
        var setPlayingCount: Int = 0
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
            restoreCallCount++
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
            setPlayingCount++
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

    @Test
    fun ownershipMatchesMediaSessionGateAcrossActiveEmptyPausedAndClosedRoomStates() = runTest {
        val api = JamApiClient(
            baseUrl = "https://wavtape-jam-backend.vercel.app",
            httpClient = fakeClient { req ->
                when {
                    req.method == "POST" && req.url.encodedPath == "/api/jam/rooms" ->
                        201 to authPayload(role = "host", mode = "host_only", track = null)
                    else -> 404 to "{}"
                }
            }
        )
        val ws = RecordingJamWs()
        val bridge = SessionTrackingBridge(
            initialQueue = listOf(onlineTrack("yt_orig_own", "Original Track")),
            initialIndex = 0,
            initialPositionMs = 21_000L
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
        awaitUntil(testScheduler) { manager.uiState.value.inRoom }

        // Empty room: both ownership and media-session gate are inactive.
        assertFalse(manager.ownsJamPlayback())
        assertFalse(JamMediaSessionGate.isActive)

        // Active room with playing track: both become active.
        val jamDesc = descriptorFor("yt_own_1", "Jam Track")
        val playingPb = JSONObject()
            .put("status", "playing")
            .put("track", JamJson.encodeTrack(jamDesc))
            .put("positionMs", 5_000L)
            .put("positionAnchorServerMs", 2_000L)
            .put("scheduledStartServerMs", JSONObject.NULL)
            .put("playbackRate", 1.0)
            .put("revision", 2)
        manager.handleInbound(
            JamWsInbound.Event(
                JamEventEnvelope(seq = 2, version = 2, type = "playback_state", roomCode = "AB7K9P", serverTimeMs = 2_000L, payload = JSONObject().put("playback", playingPb))
            )
        )
        awaitUntil(testScheduler) { bridge.loadCount == 1 }
        assertTrue(manager.ownsJamPlayback())
        assertTrue(JamMediaSessionGate.isActive)

        // Paused Jam track: ownership and media-session gate MUST stay active.
        val pausedPb = JSONObject(playingPb.toString())
            .put("status", "paused")
            .put("revision", 3)
        manager.handleInbound(
            JamWsInbound.Event(
                JamEventEnvelope(seq = 3, version = 3, type = "playback_state", roomCode = "AB7K9P", serverTimeMs = 3_000L, payload = JSONObject().put("playback", pausedPb))
            )
        )
        testScheduler.runCurrent()
        assertEquals(JamPlaybackStatus.PAUSED, manager.uiState.value.room?.playback?.status)
        assertTrue(manager.ownsJamPlayback())
        assertTrue(JamMediaSessionGate.isActive)

        // Closed snapshot that still contains the previously selected track: both deactivate and restore once.
        val closedSnapshot = manager.uiState.value.room!!.copy(
            status = JamRoomStatus.CLOSED,
            seq = 4,
            version = 4
        )
        val wsFramesBeforeClose = ws.sentFrames.size
        manager.handleInbound(JamWsInbound.RoomSnapshot(closedSnapshot, replay = null, serverTimeMs = 4_000L))
        testScheduler.runCurrent()

        assertFalse(manager.ownsJamPlayback())
        assertFalse(manager.shouldRouteLocalTrackSelectionToJam())
        assertFalse(JamMediaSessionGate.isActive)
        assertNull(bridge.listener)
        assertEquals(1, bridge.restoreCount)
        assertEquals(1, bridge.restoreCallCount)
        assertEquals(wsFramesBeforeClose, ws.sentFrames.size)

        // Repeated closed snapshots / terminal events must NOT trigger duplicate restoration.
        manager.handleInbound(JamWsInbound.RoomSnapshot(closedSnapshot, replay = null, serverTimeMs = 5_000L))
        manager.handleInbound(
            JamWsInbound.Event(
                JamEventEnvelope(seq = 6, version = 6, type = "room_closed", roomCode = "AB7K9P", serverTimeMs = 6_000L, payload = JSONObject())
            )
        )
        manager.handleInbound(JamWsInbound.Closed(JamWebSocketClient.CLOSE_ROOM_CLOSED, "closed", false))
        testScheduler.runCurrent()

        assertFalse(manager.ownsJamPlayback())
        assertFalse(JamMediaSessionGate.isActive)
        assertEquals(1, bridge.restoreCount)
        assertEquals(1, bridge.restoreCallCount)
        assertEquals(wsFramesBeforeClose, ws.sentFrames.size)
    }

    @Test
    fun closingIdleRoomSnapshotDoesNotRestoreLocalSession() = runTest {
        val api = JamApiClient(
            baseUrl = "https://wavtape-jam-backend.vercel.app",
            httpClient = fakeClient { req ->
                when {
                    req.method == "POST" && req.url.encodedPath == "/api/jam/rooms" ->
                        201 to authPayload(role = "host", mode = "host_only", track = null)
                    else -> 404 to "{}"
                }
            }
        )
        val ws = RecordingJamWs()
        val bridge = SessionTrackingBridge(
            initialQueue = listOf(onlineTrack("yt_keep_idle", "Keep Playing")),
            initialIndex = 0,
            initialPositionMs = 33_000L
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
        awaitUntil(testScheduler) { manager.uiState.value.inRoom }

        val closedIdleSnapshot = manager.uiState.value.room!!.copy(
            status = JamRoomStatus.CLOSED,
            seq = 2,
            version = 2
        )
        manager.handleInbound(JamWsInbound.RoomSnapshot(closedIdleSnapshot, replay = null, serverTimeMs = 2_000L))
        testScheduler.runCurrent()

        assertFalse(manager.ownsJamPlayback())
        assertFalse(JamMediaSessionGate.isActive)
        assertNull(bridge.listener)
        assertEquals(0, bridge.restoreCount)
        assertEquals(0, bridge.restoreCallCount)
        assertEquals(33_000L, bridge.currentPos)
    }
}

