package com.example.jam

import android.app.Application
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.MusicTrack
import com.example.playback.PlaybackManager
import com.example.playback.PlaybackMode
import com.example.playback.playbackMode
import com.example.service.MusicService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Field
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class JamColdStartAndSyncRegressionTest {

    private val mainDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        JamMediaSessionGate.clear()
    }

    @After
    fun tearDown() {
        JamMediaSessionGate.clear()
        Dispatchers.resetMain()
    }

    private fun track(id: String = "yt_abcdefghijk", title: String = "Fresh Track") = MusicTrack(
        id = id,
        title = title,
        artist = "Artist",
        album = "Album",
        durationMs = 180_000L,
        coverUrl = "",
        audioUrl = "https://stream.example/$id.mp3",
        source = "YOUTUBE"
    )

    private fun roomJson(
        seq: Int = 1,
        revision: Int = 0,
        status: String = "idle",
        playbackTrack: JSONObject? = null,
        positionMs: Long = 0L,
        mode: String = "host_only",
        anchorMs: Long = 10_000L
    ): JSONObject {
        val host = JSONObject()
            .put("id", "p_host")
            .put("displayName", "Host")
            .put("role", "host")
            .put("joinedAt", 1_000L)
            .put("lastSeenAt", 10_000L)
            .put("connectionState", "online")
        return JSONObject()
            .put("code", "AB7K9P")
            .put("status", "active")
            .put("mode", mode)
            .put("requireInvite", false)
            .put("inviteId", "AbCdEfGh12345678_-xy")
            .put("hostId", "p_host")
            .put("version", seq)
            .put("seq", seq)
            .put("createdAt", 1_000L)
            .put("updatedAt", anchorMs)
            .put("expiresAt", 999_999L)
            .put("maxParticipants", 5)
            .put("participantCount", 1)
            .put("participants", JSONArray().put(host))
            .put(
                "playback",
                JSONObject()
                    .put("status", status)
                    .put("track", playbackTrack ?: JSONObject.NULL)
                    .put("positionMs", positionMs)
                    .put("positionAnchorServerMs", anchorMs)
                    .put("scheduledStartServerMs", JSONObject.NULL)
                    .put("playbackRate", 1.0)
                    .put("revision", revision)
                    .put("updatedBy", if (playbackTrack != null) "p_host" else JSONObject.NULL)
                    .put("lastCommandId", JSONObject.NULL)
                    .put("updatedAt", anchorMs)
            )
            .put("queue", JSONObject().put("revision", 0).put("items", JSONArray()))
            .put("serverTimeMs", anchorMs)
    }

    private fun authClient(reconcileCount: AtomicInteger = AtomicInteger(0)): JamApiClient {
        val http = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val body = when {
                    req.method == "POST" && req.url.encodedPath == "/api/jam/rooms" -> {
                        val r = roomJson(seq = 1)
                        JSONObject()
                            .put("v", 1)
                            .put("room", r)
                            .put("participant", r.getJSONArray("participants").getJSONObject(0))
                            .put("token", "wtj1.test.token")
                            .put("tokenExpiresAt", System.currentTimeMillis() + 3_600_000L)
                            .put("websocketPath", "/api/jam/websocket")
                            .toString()
                    }
                    req.method == "GET" && req.url.encodedPath.endsWith("/state") -> {
                        reconcileCount.incrementAndGet()
                        val r = roomJson(seq = 2)
                        JSONObject()
                            .put("v", 1)
                            .put("room", r)
                            .put("participant", r.getJSONArray("participants").getJSONObject(0))
                            .put("chatHistory", JSONArray())
                            .toString()
                    }
                    else -> "{}"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        return JamApiClient("https://example.com", http)
    }

    private suspend fun awaitMain(condition: () -> Boolean) = withTimeout(5_000L) {
        while (!condition()) {
            mainDispatcher.scheduler.runCurrent()
            shadowOf(Looper.getMainLooper()).idle()
            delay(10L)
        }
    }

    private fun field(target: Any, name: String): Field =
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @Test
    fun onLocalTrackSelectedDoesNotPreMarkResolvedAndHostAckTriggersLocalPlayback() = runBlocking {
        val bridge = RecordingBridge()
        val resolveCalls = AtomicInteger(0)
        val ws = RecordingWs()
        val now = 10_000L
        val selected = track("yt_abcdefghijk", "Host Choice")
        val manager = JamManager(
            apiClient = authClient(),
            wsClient = ws,
            sessionStore = null,
            trackResolver = object : JamTrackResolver {
                override suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult {
                    resolveCalls.incrementAndGet()
                    return JamTrackResolutionResult.Resolved(selected, PlaybackMode.FAST_START)
                }
            },
            playbackBridge = bridge,
            repository = null,
            scope = kotlinx.coroutines.CoroutineScope(mainDispatcher),
            clockSync = JamClockSync { now },
            nowMs = { now }
        )

        manager.createRoom("Host")
        awaitMain { manager.uiState.value.inRoom }
        manager.handleInbound(
            JamWsInbound.Welcome(
                serverTimeMs = now,
                participant = manager.uiState.value.selfParticipant!!,
                room = manager.uiState.value.room!!,
                chatHistory = emptyList(),
                replay = null,
                recommendedHeartbeatIntervalMs = 60_000L,
                recommendedSyncCheckIntervalMs = 60_000L,
                reconnectBaseMs = 1_000L,
                reconnectMaxMs = 5_000L,
                connectionDeadlineMs = null
            )
        )

        // Host selects a track on fresh install: WS send alone must NOT mark resolved/loaded/playing.
        manager.onLocalTrackSelected(selected)
        val sentCmdId = ws.sentFrames.last { it.optString("type") == "playback_change_track" }.getString("clientCommandId")
        assertEquals(0, resolveCalls.get())
        assertEquals(0, bridge.loadCount)
        assertNull(manager.uiState.value.localResolutionStatus)

        // Server Ack with authoritative playback must trigger local resolution & playback on host.
        val pbJson = JamJson.encodeTrack(JamTrackMapper.fromMusicTrack(selected))
        val ackPlayback = JamJson.parsePlayback(
            roomJson(seq = 2, revision = 1, status = "playing", playbackTrack = pbJson, positionMs = 0L, anchorMs = now)
                .getJSONObject("playback")
        )
        manager.handleInbound(
            JamWsInbound.Ack(
                action = "playback_change_track",
                clientCommandId = sentCmdId,
                deduplicated = false,
                version = 2,
                seq = 2,
                room = null,
                playback = ackPlayback,
                queue = null,
                crossInstanceDegraded = false
            )
        )
        awaitMain { bridge.loadCount == 1 }
        assertEquals(1, resolveCalls.get())
        assertEquals(PlaybackMode.FAST_START, bridge.lastPlaybackMode)
        // Resolver success alone must NOT mark the track as locally loaded or report RESOLVED.
        assertNull("Pending track must not report RESOLVED before Media3 confirmation", manager.uiState.value.localResolutionStatus)
        assertNull("Pending track must not count as confirmed loaded", bridge.confirmedLoadedTrackId())
        assertTrue("Track must remain pending until confirmed", bridge.isTrackPendingForJam(selected.id))
        assertFalse(
            "Must not report track_resolution=resolved before player confirmation",
            ws.sentFrames.any { it.optString("type") == "track_resolution" && it.optString("status") == "resolved" }
        )

        // Duplicate Event while PENDING must NOT re-resolve, reload, or emit extra play/seek commands.
        bridge.setPlayingCalls = 0
        val dupEvent = JamWsInbound.Event(
            JamEventEnvelope(
                seq = 3,
                version = 3,
                type = "playback_state",
                roomCode = "AB7K9P",
                serverTimeMs = now,
                actorId = "p_host",
                clientCommandId = sentCmdId,
                payload = JSONObject().put(
                    "playback",
                    roomJson(seq = 3, revision = 1, status = "playing", playbackTrack = pbJson, positionMs = 0L, anchorMs = now)
                        .getJSONObject("playback")
                        .put("lastCommandId", sentCmdId)
                        .put("updatedAt", now + 25L)
                )
            )
        )
        manager.handleInbound(dupEvent)
        mainDispatcher.scheduler.runCurrent()
        assertEquals("Duplicate event while pending must not re-resolve", 1, resolveCalls.get())
        assertEquals("Duplicate event while pending must not reload track", 1, bridge.loadCount)
        assertEquals("Duplicate event while pending must not issue extra play/seek command", 0, bridge.setPlayingCalls)

        // Actual Media3 STATE_READY confirmation transitions Pending -> Loaded and reports RESOLVED.
        bridge.confirmLoaded(selected.id)
        assertEquals(JamTrackResolutionStatus.RESOLVED, manager.uiState.value.localResolutionStatus)
        assertEquals(selected.id, bridge.confirmedLoadedTrackId())
        assertFalse(bridge.isTrackPendingForJam(selected.id))
        assertTrue(
            "Confirmed load must report track_resolution=resolved",
            ws.sentFrames.any { it.optString("type") == "track_resolution" && it.optString("status") == "resolved" && it.optString("trackId") == selected.id }
        )

        // Duplicate Event after LOADED must NOT re-resolve, reload, or restart.
        bridge.setPlayingCalls = 0
        manager.handleInbound(
            JamWsInbound.Event(
                JamEventEnvelope(
                    seq = 4,
                    version = 4,
                    type = "playback_state",
                    roomCode = "AB7K9P",
                    serverTimeMs = now,
                    actorId = "p_host",
                    clientCommandId = sentCmdId,
                    payload = JSONObject().put(
                        "playback",
                        roomJson(seq = 4, revision = 1, status = "playing", playbackTrack = pbJson, positionMs = 0L, anchorMs = now)
                            .getJSONObject("playback")
                            .put("lastCommandId", sentCmdId)
                            .put("updatedAt", now + 50L)
                    )
                )
            )
        )
        mainDispatcher.scheduler.runCurrent()
        assertEquals("Duplicate event must not re-resolve", 1, resolveCalls.get())
        assertEquals("Duplicate event must not reload track", 1, bridge.loadCount)
        assertEquals("Duplicate event must not issue extra play/seek command", 0, bridge.setPlayingCalls)
    }

    @Test
    fun bufferingBlocksDriftCorrectionAndReconnectDoesNotRestartLoadedTrack() = runBlocking {
        val bridge = RecordingBridge()
        val resolveCalls = AtomicInteger(0)
        val ws = RecordingWs()
        var now = 10_000L
        val song = track("yt_syncsong01", "Sync Song")
        val pbJson = JamJson.encodeTrack(JamTrackMapper.fromMusicTrack(song))
        val initialRoom = JamJson.parseRoomSnapshot(
            roomJson(seq = 2, revision = 1, status = "playing", playbackTrack = pbJson, positionMs = 5_000L, anchorMs = now)
        )
        val manager = JamManager(
            apiClient = authClient(),
            wsClient = ws,
            sessionStore = null,
            trackResolver = object : JamTrackResolver {
                override suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult {
                    resolveCalls.incrementAndGet()
                    return JamTrackResolutionResult.Resolved(song, PlaybackMode.FAST_START)
                }
            },
            playbackBridge = bridge,
            repository = null,
            scope = kotlinx.coroutines.CoroutineScope(mainDispatcher),
            clockSync = JamClockSync { now },
            nowMs = { now }
        )

        manager.createRoom("Host")
        awaitMain { manager.uiState.value.inRoom }
        manager.handleInbound(
            JamWsInbound.Welcome(
                serverTimeMs = now,
                participant = initialRoom.participants.first(),
                room = initialRoom,
                chatHistory = emptyList(),
                replay = null,
                recommendedHeartbeatIntervalMs = 60_000L,
                recommendedSyncCheckIntervalMs = 60_000L,
                reconnectBaseMs = 1_000L,
                reconnectMaxMs = 5_000L,
                connectionDeadlineMs = null
            )
        )
        awaitMain { bridge.loadCount == 1 }
        assertEquals(PlaybackMode.FAST_START, bridge.lastPlaybackMode)
        bridge.confirmLoaded(song.id)

        // While buffering, DriftCorrection must NOT seek, change speed, or toggle play state.
        bridge.buffering = true
        bridge.seekCalls = 0
        bridge.speedCalls = 0
        bridge.setPlayingCalls = 0
        manager.handleInbound(
            JamWsInbound.DriftCorrection(
                JamDriftEvaluation(
                    inSync = false,
                    reason = "drift",
                    driftMs = 13_000L,
                    authoritativePositionMs = 18_000L,
                    serverTimeMs = now,
                    trackId = song.id,
                    status = JamPlaybackStatus.PLAYING,
                    playbackRate = 1.04f,
                    scheduledStartServerMs = null,
                    revision = 1
                )
            )
        )
        manager.handleInbound(
            JamWsInbound.DriftCorrection(
                JamDriftEvaluation(
                    inSync = false,
                    reason = "play_state_mismatch",
                    driftMs = 13_000L,
                    authoritativePositionMs = 18_000L,
                    serverTimeMs = now,
                    trackId = song.id,
                    status = JamPlaybackStatus.PLAYING,
                    playbackRate = 1.0f,
                    scheduledStartServerMs = null,
                    revision = 1
                )
            )
        )
        mainDispatcher.scheduler.runCurrent()
        assertEquals(0, bridge.seekCalls)
        assertEquals(0, bridge.speedCalls)
        assertEquals(0, bridge.setPlayingCalls)

        // Simulated reconnect / Vercel rollover with same track must NOT reload or interrupt audio.
        bridge.buffering = false
        bridge.playing = true
        bridge.currentPos = 5_100L
        now = 10_100L
        val rolloverRoom = JamJson.parseRoomSnapshot(
            roomJson(seq = 2, revision = 1, status = "playing", playbackTrack = pbJson, positionMs = 5_000L, anchorMs = 10_000L)
        )
        manager.handleInbound(JamWsInbound.Closed(JamWebSocketClient.CLOSE_SESSION_ROLLOVER, "rollover", true))
        manager.handleInbound(
            JamWsInbound.Welcome(
                serverTimeMs = now,
                participant = rolloverRoom.participants.first(),
                room = rolloverRoom,
                chatHistory = emptyList(),
                replay = null,
                recommendedHeartbeatIntervalMs = 60_000L,
                recommendedSyncCheckIntervalMs = 60_000L,
                reconnectBaseMs = 1_000L,
                reconnectMaxMs = 5_000L,
                connectionDeadlineMs = null
            )
        )
        mainDispatcher.scheduler.runCurrent()
        assertEquals("Reconnect/rollover must not reload current track", 1, bridge.loadCount)
        assertEquals("Reconnect/rollover must not re-resolve current track", 1, resolveCalls.get())
        assertEquals("Reconnect/rollover within tolerance must not interrupt playback", 0, bridge.setPlayingCalls)
    }

    @Test
    fun freshInstallPlayShowsMiniPlayerLoadingAndCommandFailureCleansBatchAndNotifies() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val native = ExoPlayer.Builder(app).build()
        val guarding = JamGuardingPlayer(native)
        var commandResultCode = SessionResult.RESULT_SUCCESS
        val appliedMode = mutableListOf<PlaybackMode?>()
        val appliedActions = mutableListOf<String>()

        val session = MediaSession.Builder(app, guarding)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                    val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                        .buildUpon()
                        .add(SessionCommand(MusicService.COMMAND_JAM_APPLY, Bundle.EMPTY))
                        .build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(cmds)
                        .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                        .build()
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle
                ): ListenableFuture<SessionResult> {
                    if (customCommand.customAction != MusicService.COMMAND_JAM_APPLY) {
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
                    }
                    appliedActions += args.getString("action").orEmpty()
                    if (commandResultCode != SessionResult.RESULT_SUCCESS) {
                        return Futures.immediateFuture(SessionResult(commandResultCode))
                    }
                    val batch = JamMediaSessionGate.takePendingBatch()
                        ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
                    appliedMode += batch.items.firstOrNull()?.playbackMode
                    native.setMediaItems(batch.items, batch.startIndex, batch.startPositionMs)
                    native.prepare()
                    if (batch.playImmediately) native.play() else native.pause()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            })
            .build()

        val controllerFuture = MediaController.Builder(app, session.token).buildAsync()
        val controller = awaitFuture(controllerFuture)
        val pm = PlaybackManager(app, repository = null)
        val failedCallbacks = mutableListOf<Pair<String?, String>>()

        try {
            pm.setLocalCommandListener(object : JamLocalCommandListener {
                override fun onLocalPlayPause(willPlay: Boolean, positionMs: Long) = Unit
                override fun onLocalSeek(positionMs: Long) = Unit
                override fun onLocalSkipNext() = Unit
                override fun onLocalSkipPrevious(currentPositionMs: Long) = Unit
                override fun onLocalTrackSelected(track: MusicTrack) = Unit
                override fun onLocalTrackEnded(trackId: String) = Unit
                override fun onLocalPlaybackApplyFailed(trackId: String?, reason: String) {
                    failedCallbacks += trackId to reason
                }
            })
            JamMediaSessionGate.updateState(active = true, canControl = true, handler = null)

            // Inject connected MediaController on fresh install (empty queue, no prior track).
            field(pm, "controller").set(pm, controller)
            val ready = CompletableDeferred<MediaController>().apply { complete(controller) }
            field(pm, "controllerReady").set(pm, ready)

            val song = track("yt_fresh00001", "First Ever Jam Track")
            commandResultCode = SessionError.ERROR_INVALID_STATE
            pm.playResolvedTrackForJam(song, positionMs = 0L, playImmediately = true, playbackRate = 1f, playbackMode = PlaybackMode.FAST_START)
            awaitMain { failedCallbacks.isNotEmpty() }

            // Failure must clear staged batch, clear loading/playing flags, and notify listener.
            assertNull("Failed apply_batch must clear staged batch", JamMediaSessionGate.takePendingBatch())
            assertEquals("yt_fresh00001", failedCallbacks.first().first)
            assertFalse(pm.uiState.value.isLoading)
            assertFalse(pm.uiState.value.isPlaying)
            assertNotNull(pm.uiState.value.errorMessage)

            // Now succeed: MiniPlayer track is published, isLoading stays true while preparing, FAST_START preserved.
            commandResultCode = SessionResult.RESULT_SUCCESS
            pm.playResolvedTrackForJam(song, positionMs = 0L, playImmediately = true, playbackRate = 1f, playbackMode = PlaybackMode.FAST_START)
            awaitMain { appliedActions.size >= 2 }
            assertEquals("Mini player track must be visible on fresh install", song.id, pm.uiState.value.currentTrack?.id)
            assertEquals(listOf(PlaybackMode.FAST_START), appliedMode)
            assertTrue("isLoading must remain true until Media3 STATE_READY", pm.uiState.value.isLoading || native.playbackState == Player.STATE_READY)

            // actualPlayerBuffering must drive isBuffering() even if UI isLoading were false.
            field(pm, "actualPlayerBuffering").set(pm, true)
            assertTrue(pm.isBuffering())
            field(pm, "actualPlayerBuffering").set(pm, false)
        } finally {
            JamMediaSessionGate.clear()
            pm.release()
            MediaController.releaseFuture(controllerFuture)
            session.release()
            native.release()
        }
    }

    @Test
    fun coldStartWithoutControllerShowsMiniPlayerLoadingAndSetsPendingJamPlayback() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = PlaybackManager(app, repository = null)
        val song = track("yt_cold000001", "Cold Start Jam")
        try {
            // Simulate a cold-start MediaController bind that is still pending (avoids Robolectric's
            // ShadowInstrumentation NPE on unbound MusicService while exercising the real wait path).
            val pendingFuture = com.google.common.util.concurrent.SettableFuture.create<MediaController>()
            field(pm, "controllerFuture").set(pm, pendingFuture)

            // Fresh install: controller is null, queue is empty, no previous track.
            pm.playResolvedTrackForJam(song, positionMs = 0L, playImmediately = true, playbackRate = 1f, playbackMode = PlaybackMode.FAST_START)
            mainDispatcher.scheduler.runCurrent()

            assertEquals("Mini player track must appear immediately during cold start", song.id, pm.uiState.value.currentTrack?.id)
            assertNull("Optimistic mini-player track must not count as confirmed loaded", pm.confirmedLoadedTrackId())
            assertNull("currentTrackId() must not expose optimistic track before Media3 confirmation", pm.currentTrackId())
            assertTrue("Cold-start request must remain pending while connecting", pm.isTrackPendingForJam(song.id))
            assertTrue("Mini player must show loading state while connecting", pm.uiState.value.isLoading)
            assertFalse("Must not report false playing state before Media3 starts", pm.uiState.value.isPlaying)
            assertTrue("isBuffering() must reflect pending Jam connect/prep", pm.isBuffering())
            assertNotNull("Pending Jam request must be preserved during connect", field(pm, "pendingJamPlayback").get(pm))

            // Tapping Play/Pause while a play-immediately Jam track is still connecting must request Pause, not Play.
            val localCommands = mutableListOf<String>()
            pm.setLocalCommandListener(object : JamLocalCommandListener {
                override fun onLocalPlayPause(willPlay: Boolean, positionMs: Long) {
                    localCommands += "playPause:$willPlay"
                }
                override fun onLocalSeek(positionMs: Long) = Unit
                override fun onLocalSkipNext() = Unit
                override fun onLocalSkipPrevious(currentPositionMs: Long) = Unit
                override fun onLocalTrackSelected(track: MusicTrack) = Unit
                override fun onLocalTrackEnded(trackId: String) = Unit
            })
            pm.playPause()
            assertEquals(listOf("playPause:false"), localCommands)

            pm.release()
            assertNull("release() must clear pendingJamPlayback", field(pm, "pendingJamPlayback").get(pm))
            assertFalse("release() must clear pending track flag", pm.isTrackPendingForJam(song.id))
            assertFalse("release() must clear buffering state", pm.isBuffering())
        } finally {
            pm.release()
        }
    }

    @Test
    fun failedPendingLoadClearsStateAllowsRetryAndIgnoresStaleCallbacks() = runBlocking {
        val bridge = RecordingBridge()
        val ws = RecordingWs()
        val now = 20_000L
        val t1 = track("yt_retry00001", "Retry Track")
        val t2 = track("yt_newer00002", "Newer Track")
        val pb1Json = JamJson.encodeTrack(JamTrackMapper.fromMusicTrack(t1))
        val pb2Json = JamJson.encodeTrack(JamTrackMapper.fromMusicTrack(t2))
        val tracksById = mapOf(t1.id to t1, t2.id to t2)
        val manager = JamManager(
            apiClient = authClient(),
            wsClient = ws,
            sessionStore = null,
            trackResolver = object : JamTrackResolver {
                override suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult {
                    val found = tracksById[descriptor.trackId]
                        ?: return JamTrackResolutionResult.Failed(JamTrackResolutionStatus.UNAVAILABLE, "Missing")
                    return JamTrackResolutionResult.Resolved(found, PlaybackMode.FAST_START)
                }
            },
            playbackBridge = bridge,
            repository = null,
            scope = kotlinx.coroutines.CoroutineScope(mainDispatcher),
            clockSync = JamClockSync { now },
            nowMs = { now }
        )

        manager.createRoom("Host")
        awaitMain { manager.uiState.value.inRoom }
        manager.handleInbound(
            JamWsInbound.Welcome(
                serverTimeMs = now,
                participant = manager.uiState.value.selfParticipant!!,
                room = manager.uiState.value.room!!,
                chatHistory = emptyList(),
                replay = null,
                recommendedHeartbeatIntervalMs = 60_000L,
                recommendedSyncCheckIntervalMs = 60_000L,
                reconnectBaseMs = 1_000L,
                reconnectMaxMs = 5_000L,
                connectionDeadlineMs = null
            )
        )

        // Start t1 -> pending, NOT loaded.
        manager.handleInbound(
            JamWsInbound.Event(
                JamEventEnvelope(
                    seq = 2,
                    version = 2,
                    type = "playback_state",
                    roomCode = "AB7K9P",
                    serverTimeMs = now,
                    actorId = "p_host",
                    payload = JSONObject().put(
                        "playback",
                        roomJson(seq = 2, revision = 1, status = "playing", playbackTrack = pb1Json, positionMs = 0L, anchorMs = now)
                            .getJSONObject("playback")
                    )
                )
            )
        )
        awaitMain { bridge.loadCount == 1 }
        assertNull(manager.uiState.value.localResolutionStatus)
        assertNull(bridge.confirmedLoadedTrackId())

        // Application fails -> clears pending/loaded state and reports ERROR.
        bridge.failApply(t1.id, "Couldn't apply batch")
        assertEquals(JamTrackResolutionStatus.ERROR, manager.uiState.value.localResolutionStatus)
        assertNull(bridge.confirmedLoadedTrackId())
        assertFalse(bridge.isTrackPendingForJam(t1.id))

        // Retrying the SAME track (same revision) must NOT be suppressed.
        manager.handleInbound(
            JamWsInbound.Event(
                JamEventEnvelope(
                    seq = 3,
                    version = 3,
                    type = "playback_state",
                    roomCode = "AB7K9P",
                    serverTimeMs = now,
                    actorId = "p_host",
                    payload = JSONObject().put(
                        "playback",
                        roomJson(seq = 3, revision = 1, status = "playing", playbackTrack = pb1Json, positionMs = 0L, anchorMs = now)
                            .getJSONObject("playback")
                    )
                )
            )
        )
        awaitMain { bridge.loadCount == 2 }
        assertNull("Retry must start fresh in pending state", manager.uiState.value.localResolutionStatus)
        assertTrue(bridge.isTrackPendingForJam(t1.id))

        // Switch to newer track t2 -> stale callbacks for t1 must NOT mark t2 loaded or clear t2.
        manager.handleInbound(
            JamWsInbound.Event(
                JamEventEnvelope(
                    seq = 4,
                    version = 4,
                    type = "playback_state",
                    roomCode = "AB7K9P",
                    serverTimeMs = now,
                    actorId = "p_host",
                    payload = JSONObject().put(
                        "playback",
                        roomJson(seq = 4, revision = 2, status = "playing", playbackTrack = pb2Json, positionMs = 0L, anchorMs = now)
                            .getJSONObject("playback")
                    )
                )
            )
        )
        awaitMain { bridge.loadCount == 3 }
        manager.onLocalPlaybackLoaded(t1.id)
        manager.onLocalPlaybackApplyFailed(t1.id, "stale failure")
        assertNull("Stale t1 callbacks must not change t2 pending status", manager.uiState.value.localResolutionStatus)
        assertTrue(bridge.isTrackPendingForJam(t2.id))

        // Confirming t2 transitions t2 cleanly to RESOLVED.
        bridge.confirmLoaded(t2.id)
        assertEquals(JamTrackResolutionStatus.RESOLVED, manager.uiState.value.localResolutionStatus)
        assertEquals(t2.id, bridge.confirmedLoadedTrackId())
    }

    @Test
    fun playbackManagerStaysPendingUntilStateReadyForMatchingItemAndDropsStaleBatchCallback() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val native = ExoPlayer.Builder(app).build()
        val guarding = JamGuardingPlayer(native)
        val pendingFutures = mutableListOf<com.google.common.util.concurrent.SettableFuture<SessionResult>>()

        val session = MediaSession.Builder(app, guarding)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                    val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                        .buildUpon()
                        .add(SessionCommand(MusicService.COMMAND_JAM_APPLY, Bundle.EMPTY))
                        .build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(cmds)
                        .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                        .build()
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle
                ): ListenableFuture<SessionResult> {
                    if (customCommand.customAction != MusicService.COMMAND_JAM_APPLY) {
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
                    }
                    JamMediaSessionGate.takePendingBatch()
                    val future = com.google.common.util.concurrent.SettableFuture.create<SessionResult>()
                    pendingFutures += future
                    return future
                }
            })
            .build()

        val controllerFuture = MediaController.Builder(app, session.token).buildAsync()
        val controller = awaitFuture(controllerFuture)
        val pm = PlaybackManager(app, repository = null)
        val loadedCallbacks = mutableListOf<String>()
        val failedCallbacks = mutableListOf<Pair<String?, String>>()

        try {
            pm.setLocalCommandListener(object : JamLocalCommandListener {
                override fun onLocalPlayPause(willPlay: Boolean, positionMs: Long) = Unit
                override fun onLocalSeek(positionMs: Long) = Unit
                override fun onLocalSkipNext() = Unit
                override fun onLocalSkipPrevious(currentPositionMs: Long) = Unit
                override fun onLocalTrackSelected(track: MusicTrack) = Unit
                override fun onLocalTrackEnded(trackId: String) = Unit
                override fun onLocalPlaybackLoaded(trackId: String) {
                    loadedCallbacks += trackId
                }
                override fun onLocalPlaybackApplyFailed(trackId: String?, reason: String) {
                    failedCallbacks += trackId to reason
                }
            })
            JamMediaSessionGate.updateState(active = true, canControl = true, handler = null)
            field(pm, "controller").set(pm, controller)
            val ready = CompletableDeferred<MediaController>().apply { complete(controller) }
            field(pm, "controllerReady").set(pm, ready)

            val t1 = track("yt_old000001", "Old Jam Track")
            val t2 = track("yt_new000002", "New Jam Track")

            pm.playResolvedTrackForJam(t1, positionMs = 0L, playImmediately = true, playbackRate = 1f, playbackMode = PlaybackMode.FAST_START)
            awaitMain { pendingFutures.size == 1 }
            assertTrue(pm.isTrackPendingForJam(t1.id))
            assertNull(pm.confirmedLoadedTrackId())

            // Supersede t1 with t2 before t1's apply_batch callback completes.
            pm.playResolvedTrackForJam(t2, positionMs = 0L, playImmediately = true, playbackRate = 1f, playbackMode = PlaybackMode.FAST_START)
            awaitMain { pendingFutures.size == 2 }
            assertTrue(pm.isTrackPendingForJam(t2.id))
            assertFalse(pm.isTrackPendingForJam(t1.id))

            // Stale t1 callback must be dropped completely (even on failure).
            pendingFutures[0].set(SessionResult(SessionError.ERROR_INVALID_STATE))
            mainDispatcher.scheduler.runCurrent()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Stale t1 failure must not invoke failure callback", failedCallbacks.isEmpty())
            assertTrue("t2 must remain pending after stale t1 callback", pm.isTrackPendingForJam(t2.id))
            assertEquals(t2.id, pm.uiState.value.currentTrack?.id)

            // RESULT_SUCCESS while Media3 is NOT STATE_READY for t2 must keep t2 pending (not loaded).
            pendingFutures[1].set(SessionResult(SessionResult.RESULT_SUCCESS))
            mainDispatcher.scheduler.runCurrent()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Must remain pending until Media3 reaches STATE_READY for t2", pm.isTrackPendingForJam(t2.id))
            assertNull("Must not confirm loaded without STATE_READY + matching item", pm.confirmedLoadedTrackId())
            assertNull(pm.currentTrackId())
            assertTrue(pm.uiState.value.isLoading)
            assertTrue(loadedCallbacks.isEmpty())
        } finally {
            JamMediaSessionGate.clear()
            pm.release()
            MediaController.releaseFuture(controllerFuture)
            session.release()
            native.release()
        }
    }

    private suspend fun <T> awaitFuture(future: ListenableFuture<T>): T = withTimeout(5_000L) {
        while (!future.isDone) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(10L)
        }
        future.get()
    }

    private class RecordingWs : JamWebSocketClient() {
        val sentFrames = mutableListOf<JSONObject>()
        override fun connect(url: String, token: String, lastSeq: Int?, onMessage: (JamWsInbound) -> Unit) = Unit
        override fun send(frame: JSONObject): Boolean {
            sentFrames += JSONObject(frame.toString())
            return true
        }
        override fun disconnect(code: Int, reason: String) = Unit
    }

    private class RecordingBridge : JamPlaybackBridge {
        var listener: JamLocalCommandListener? = null
        var loadCount = 0
        var setPlayingCalls = 0
        var seekCalls = 0
        var speedCalls = 0
        var buffering = false
        var playing = false
        var currentPos = 0L
        var loadedTrack: MusicTrack? = null
        var pendingTrackId: String? = null
        var confirmedTrackId: String? = null
        var lastPlaybackMode: PlaybackMode? = null

        override fun setLocalCommandListener(listener: JamLocalCommandListener?) {
            this.listener = listener
        }
        override fun playResolvedTrackForJam(track: MusicTrack, positionMs: Long, playImmediately: Boolean, playbackRate: Float) {
            playResolvedTrackForJam(track, positionMs, playImmediately, playbackRate, PlaybackMode.BEST_QUALITY)
        }
        override fun playResolvedTrackForJam(
            track: MusicTrack,
            positionMs: Long,
            playImmediately: Boolean,
            playbackRate: Float,
            playbackMode: PlaybackMode
        ) {
            loadCount++
            loadedTrack = track
            pendingTrackId = track.id
            confirmedTrackId = null
            currentPos = positionMs
            playing = playImmediately
            lastPlaybackMode = playbackMode
        }
        fun confirmLoaded(trackId: String) {
            if (pendingTrackId == trackId) pendingTrackId = null
            confirmedTrackId = trackId
            listener?.onLocalPlaybackLoaded(trackId)
        }
        fun failApply(trackId: String, reason: String) {
            if (pendingTrackId == trackId) pendingTrackId = null
            if (confirmedTrackId == trackId) confirmedTrackId = null
            listener?.onLocalPlaybackApplyFailed(trackId, reason)
        }
        override fun setPlayingForJam(playing: Boolean, positionMs: Long?, playbackRate: Float?) {
            setPlayingCalls++
            this.playing = playing
            if (positionMs != null) currentPos = positionMs
        }
        override fun seekForJam(positionMs: Long) {
            seekCalls++
            currentPos = positionMs
        }
        override fun setPlaybackSpeedForJam(speed: Float) {
            speedCalls++
        }
        override fun currentTrack(): MusicTrack? = loadedTrack
        override fun currentTrackId(): String? = confirmedTrackId
        override fun confirmedLoadedTrackId(): String? = confirmedTrackId
        override fun isTrackPendingForJam(trackId: String): Boolean = pendingTrackId == trackId
        override fun isPlaying(): Boolean = playing
        override fun isBuffering(): Boolean = buffering
        override fun currentPositionMs(): Long = currentPos
    }
}
