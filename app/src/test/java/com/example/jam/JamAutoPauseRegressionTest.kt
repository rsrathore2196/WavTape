package com.example.jam

import android.app.Application
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.MusicTrack
import com.example.playback.PlaybackManager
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class JamAutoPauseRegressionTest {

    @After
    fun tearDown() {
        JamMediaSessionGate.clear()
    }

    private fun track(id: String, title: String) = MusicTrack(
        id = id,
        title = title,
        artist = "Artist",
        album = "Album",
        durationMs = 180_000L,
        coverUrl = "",
        audioUrl = "https://audio.example/$id.mp3",
        source = "JioSaavn"
    )

    private fun descriptor(id: String, title: String) = JamTrackDescriptor(
        trackId = id,
        provider = "jiosaavn",
        title = title,
        artists = listOf("Artist"),
        album = "Album",
        durationMs = 180_000L
    )

    private fun fakeClient(handler: (okhttp3.Request) -> Pair<Int, String>): OkHttpClient =
        OkHttpClient.Builder()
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

    private fun participantJson(id: String, name: String, role: String): JSONObject =
        JSONObject()
            .put("id", id)
            .put("displayName", name)
            .put("role", role)
            .put("joinedAt", 1_000L)
            .put("lastSeenAt", 1_000L)
            .put("connectionState", "online")

    private fun authPayload(
        role: String,
        mode: String,
        selfId: String = if (role == "host") "p_host" else "p_guest",
        initialTrack: JamTrackDescriptor? = null,
        playbackStatus: String = "idle"
    ): String {
        val participants = if (selfId == "p_host") {
            JSONArray().put(participantJson("p_host", "Host", role))
        } else {
            JSONArray()
                .put(participantJson("p_host", "Host", "host"))
                .put(participantJson(selfId, "Guest", role))
        }
        val self = participantJson(selfId, if (selfId == "p_host") "Host" else "Guest", role)
        val room = JSONObject()
            .put("code", "AB7K9P")
            .put("status", "active")
            .put("mode", mode)
            .put("requireInvite", false)
            .put("inviteId", "AbCdEfGh12345678_-xy")
            .put("hostId", "p_host")
            .put("version", 1)
            .put("seq", 1)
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
                    .put("track", if (initialTrack != null) JamJson.encodeTrack(initialTrack) else JSONObject.NULL)
                    .put("positionMs", 0L)
                    .put("positionAnchorServerMs", 1_000L)
                    .put("scheduledStartServerMs", JSONObject.NULL)
                    .put("playbackRate", 1.0)
                    .put("revision", 1)
                    .put("updatedBy", JSONObject.NULL)
                    .put("lastCommandId", JSONObject.NULL)
                    .put("updatedAt", 1_000L)
            )
            .put("queue", JSONObject().put("revision", 0).put("items", JSONArray()))
            .put("serverTimeMs", 1_000L)
        return JSONObject()
            .put("room", room)
            .put("participant", self)
            .put("token", "tok_test")
            .put("tokenExpiresAt", Long.MAX_VALUE / 2)
            .toString()
    }

    private fun playbackEvent(seq: Int, revision: Int, status: String, desc: JamTrackDescriptor): JamWsInbound.Event =
        JamWsInbound.Event(
            JamEventEnvelope(
                seq = seq,
                version = seq,
                type = "playback_state",
                roomCode = "AB7K9P",
                serverTimeMs = 1_000L + seq,
                payload = JSONObject().put(
                    "playback",
                    JSONObject()
                        .put("status", status)
                        .put("track", JamJson.encodeTrack(desc))
                        .put("positionMs", 0L)
                        .put("positionAnchorServerMs", 1_000L + seq)
                        .put("scheduledStartServerMs", JSONObject.NULL)
                        .put("playbackRate", 1.0)
                        .put("revision", revision)
                        .put("updatedBy", "p_host")
                        .put("lastCommandId", "cmd_$seq")
                        .put("updatedAt", 1_000L + seq)
                )
            )
        )

    private class RecordingJamWs : JamWebSocketClient() {
        val sentFrames = mutableListOf<JSONObject>()
        override fun connect(url: String, token: String, lastSeq: Int?, onMessage: (JamWsInbound) -> Unit) = Unit
        override fun send(frame: JSONObject): Boolean {
            synchronized(sentFrames) { sentFrames += JSONObject(frame.toString()) }
            return true
        }
        override fun disconnect(code: Int, reason: String) = Unit
        fun types(): List<String> = synchronized(sentFrames) { sentFrames.map { it.getString("type") } }
        fun clear() = synchronized(sentFrames) { sentFrames.clear() }
    }

    private class JamTestHarness(
        val app: Application,
        val native: ExoPlayer,
        val session: MediaSession,
        val controllerFuture: ListenableFuture<MediaController>,
        val controller: MediaController,
        val playbackManager: PlaybackManager,
        val appliedActions: MutableList<String>,
        val externalCommands: MutableList<Int>
    ) {
        fun close() {
            JamMediaSessionGate.clear()
            playbackManager.release()
            MediaController.releaseFuture(controllerFuture)
            session.release()
            native.release()
        }
    }

    private var mainDispatcher = StandardTestDispatcher()

    private suspend fun awaitIdle(condition: () -> Boolean) = withTimeout(5_000L) {
        while (!condition()) {
            mainDispatcher.scheduler.runCurrent()
            shadowOf(Looper.getMainLooper()).idle()
            delay(10L)
        }
    }

    private suspend fun buildHarness(): JamTestHarness {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val native = ExoPlayer.Builder(app).build()
        val guardingPlayer = JamGuardingPlayer(native)
        val appliedActions = mutableListOf<String>()
        val externalCommands = mutableListOf<Int>()

        val session = MediaSession.Builder(app, guardingPlayer)
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): MediaSession.ConnectionResult {
                    val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                        .buildUpon()
                        .add(SessionCommand(MusicService.COMMAND_JAM_APPLY, Bundle.EMPTY))
                        .build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(sessionCommands)
                        .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                        .build()
                }

                @Suppress("OVERRIDE_DEPRECATION")
                override fun onPlayerCommandRequest(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    playerCommand: Int
                ): Int {
                    externalCommands += playerCommand
                    return when (JamMediaSessionGate.evaluatePlayerCommand(playerCommand)) {
                        JamPlayerCommandOutcome.ALLOW_DIRECT,
                        JamPlayerCommandOutcome.ROUTE_VIA_FORWARDING_PLAYER -> SessionResult.RESULT_SUCCESS
                        JamPlayerCommandOutcome.DENY_PERMISSION -> {
                            JamMediaSessionGate.notifyPermissionBlocked(
                                JamMediaSessionGate.playerCommandActionLabel(playerCommand)
                            )
                            SessionError.ERROR_PERMISSION_DENIED
                        }
                        JamPlayerCommandOutcome.DENY_UNSUPPORTED_IN_JAM -> {
                            JamMediaSessionGate.notifyUnsupportedInJam(
                                JamMediaSessionGate.playerCommandActionLabel(playerCommand)
                            )
                            SessionError.ERROR_PERMISSION_DENIED
                        }
                    }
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
                    val action = args.getString("action").orEmpty()
                    appliedActions += action
                    when (action) {
                        "apply_batch" -> {
                            val batch = JamMediaSessionGate.takePendingBatch()
                            if (batch != null) {
                                if (batch.items.isEmpty()) {
                                    native.stop()
                                    native.clearMediaItems()
                                } else {
                                    native.setMediaItems(
                                        batch.items,
                                        batch.startIndex.coerceIn(0, batch.items.lastIndex),
                                        batch.startPositionMs.coerceAtLeast(0L)
                                    )
                                    native.prepare()
                                    if (batch.playImmediately) native.play() else native.pause()
                                }
                            }
                        }
                        "clear_jam", "clear_internal" -> {
                            native.pause()
                            native.stop()
                            native.clearMediaItems()
                        }
                        "pause_internal" -> native.pause()
                        "stop_internal" -> {
                            native.pause()
                            native.stop()
                        }
                        "set_playing" -> {
                            if (args.containsKey("playback_rate")) {
                                native.playbackParameters = PlaybackParameters(args.getFloat("playback_rate", 1f))
                            }
                            if (args.containsKey("position_ms")) {
                                native.seekTo(args.getLong("position_ms", 0L).coerceAtLeast(0L))
                            }
                            if (args.getBoolean("playing", false)) native.play() else native.pause()
                        }
                        "seek" -> native.seekTo(args.getLong("position_ms", 0L).coerceAtLeast(0L))
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            })
            .build()

        val future = MediaController.Builder(app, session.token).buildAsync()
        awaitIdle { future.isDone }
        val controller = future.get()
        val playbackManager = PlaybackManager(app)
        PlaybackManager::class.java.getDeclaredMethod("setController", MediaController::class.java)
            .apply { isAccessible = true }.invoke(playbackManager, controller)
        @Suppress("UNCHECKED_CAST")
        val ready = PlaybackManager::class.java.getDeclaredField("controllerReady")
            .apply { isAccessible = true }.get(playbackManager) as CompletableDeferred<MediaController>
        ready.complete(controller)

        return JamTestHarness(app, native, session, future, controller, playbackManager, appliedActions, externalCommands)
    }

    private fun createJamManager(
        role: String,
        mode: String,
        ws: RecordingJamWs,
        playbackManager: PlaybackManager
    ): JamManager {
        val api = JamApiClient(
            baseUrl = "https://wavtape-jam-backend.vercel.app",
            httpClient = fakeClient { req ->
                when {
                    req.method == "POST" && req.url.encodedPath == "/api/jam/rooms" ->
                        200 to authPayload(role = role, mode = mode)
                    req.method == "POST" && req.url.encodedPath == "/api/jam/rooms/AB7K9P/join" ->
                        200 to authPayload(role = role, mode = mode)
                    else -> 404 to "{}"
                }
            }
        )
        val resolver = object : JamTrackResolver {
            override suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult =
                JamTrackResolutionResult.Resolved(track(descriptor.trackId, descriptor.title))
        }
        return JamManager(
            apiClient = api,
            wsClient = ws,
            sessionStore = null,
            trackResolver = resolver,
            playbackBridge = playbackManager,
            repository = null,
            clockSync = JamClockSync { 1_000L },
            nowMs = { 1_000L }
        )
    }

    @Test
    fun creatingEmptyRoomKeepsExistingLocalPlaybackAndPlayPauseLocal() = runBlocking {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val harness = buildHarness()
        val ws = RecordingJamWs()
        try {
            val localItem = MediaItem.Builder()
                .setMediaId("local-existing")
                .setUri("file:///local-existing.mp3")
                .build()
            harness.controller.setMediaItem(localItem)
            harness.controller.play()
            awaitIdle { harness.native.currentMediaItem?.mediaId == "local-existing" && harness.native.playWhenReady }

            val manager = createJamManager("host", "host_only", ws, harness.playbackManager)
            manager.createRoom("Host")
            awaitIdle { manager.uiState.value.inRoom }

            assertFalse("An empty room must not own playback", JamMediaSessionGate.isActive)
            assertEquals("local-existing", harness.native.currentMediaItem?.mediaId)
            assertTrue("Joining Jam must not pause the local track", harness.native.playWhenReady)

            harness.playbackManager.playPause()
            awaitIdle { !harness.native.playWhenReady }
            assertTrue("Pause must remain local while the room has no track", ws.types().isEmpty())

            harness.playbackManager.playPause()
            awaitIdle { harness.native.playWhenReady }
            assertEquals("local-existing", harness.native.currentMediaItem?.mediaId)
            assertTrue("Play must resume the original local track", ws.types().isEmpty())
        } finally {
            harness.close()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun joiningEmptyRoomKeepsPausedLocalPlaybackAndPlayLocal() = runBlocking {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val harness = buildHarness()
        val ws = RecordingJamWs()
        try {
            val localItem = MediaItem.Builder()
                .setMediaId("local-paused")
                .setUri("file:///local-paused.mp3")
                .build()
            harness.controller.setMediaItem(localItem)
            harness.controller.pause()
            awaitIdle { harness.native.currentMediaItem?.mediaId == "local-paused" }

            val manager = createJamManager("participant", "collaborative", ws, harness.playbackManager)
            manager.joinRoomByCode("AB7K9P", "Guest")
            awaitIdle { manager.uiState.value.inRoom }

            assertFalse("An empty room must not own playback", JamMediaSessionGate.isActive)
            assertFalse(harness.native.playWhenReady)
            harness.playbackManager.playPause()
            awaitIdle { harness.native.playWhenReady }

            assertEquals("local-paused", harness.native.currentMediaItem?.mediaId)
            assertTrue("Play must stay local for a participant in an empty room", ws.types().isEmpty())
        } finally {
            harness.close()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun hostStartingAndChangingJamTracksNeverEmitsPlaybackPause() = runBlocking {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val harness = buildHarness()
        val ws = RecordingJamWs()
        try {
            val manager = createJamManager("host", "host_only", ws, harness.playbackManager)
            manager.createRoom("Host")
            awaitIdle { manager.uiState.value.inRoom }
            ws.clear()
            harness.appliedActions.clear()

            // Initial Jam track load with status PLAYING
            val t1 = descriptor("t1", "First Jam Song")
            manager.handleInbound(playbackEvent(seq = 2, revision = 2, status = "playing", desc = t1))
            awaitIdle { harness.native.currentMediaItem?.mediaId == "t1" && harness.native.playWhenReady }

            assertEquals(JamPlaybackStatus.PLAYING, manager.uiState.value.room?.playback?.status)
            assertFalse(
                "Initial Jam track load must never emit playback_pause: ${ws.types()}",
                ws.types().contains("playback_pause")
            )
            assertTrue("Expected atomic apply_batch", harness.appliedActions.contains("apply_batch"))
            assertTrue("Expected no statusNotice from clearMediaItems()", manager.uiState.value.statusNotice == null)

            // Changing track while already PLAYING
            ws.clear()
            harness.appliedActions.clear()
            val t2 = descriptor("t2", "Second Jam Song")
            manager.handleInbound(playbackEvent(seq = 3, revision = 3, status = "playing", desc = t2))
            awaitIdle { harness.native.currentMediaItem?.mediaId == "t2" && harness.native.playWhenReady }

            assertEquals(JamPlaybackStatus.PLAYING, manager.uiState.value.room?.playback?.status)
            assertFalse(
                "Track change while playing must never emit playback_pause: ${ws.types()}",
                ws.types().contains("playback_pause")
            )

            // Calling beginSelection directly during active Jam must use clear_internal, never playback_pause
            ws.clear()
            harness.appliedActions.clear()
            PlaybackManager::class.java.getDeclaredMethod("beginSelection", MusicTrack::class.java)
                .apply { isAccessible = true }.invoke(harness.playbackManager, track("t3", "Direct Selection"))
            awaitIdle { harness.appliedActions.contains("clear_internal") }

            assertFalse(
                "Internal beginSelection() must never emit playback_pause: ${ws.types()}",
                ws.types().contains("playback_pause")
            )
            assertTrue(harness.appliedActions.contains("clear_internal"))
        } finally {
            harness.close()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun collaborativeParticipantStartsTrackWithoutAutoPauseAndUserPauseStillWorks() = runBlocking {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val harness = buildHarness()
        val ws = RecordingJamWs()
        try {
            val manager = createJamManager("participant", "collaborative", ws, harness.playbackManager)
            manager.joinRoomByCode("AB7K9P", "Guest")
            awaitIdle { manager.uiState.value.inRoom }
            ws.clear()
            harness.appliedActions.clear()

            val t1 = descriptor("t1", "Collab Track")
            manager.handleInbound(playbackEvent(seq = 2, revision = 2, status = "playing", desc = t1))
            awaitIdle { harness.native.currentMediaItem?.mediaId == "t1" && harness.native.playWhenReady }

            assertEquals(JamPlaybackStatus.PLAYING, manager.uiState.value.room?.playback?.status)
            assertFalse(
                "Collaborative load must never emit playback_pause: ${ws.types()}",
                ws.types().contains("playback_pause")
            )

            // Genuine user pause through PlaybackManager still routes playback_pause to JamManager
            ws.clear()
            harness.playbackManager.playPause()
            awaitIdle { ws.types().contains("playback_pause") }
            assertEquals(listOf("playback_pause"), ws.types())

            // External MediaController pause while permitted also routes playback_pause to JamManager
            ws.clear()
            harness.controller.pause()
            awaitIdle { ws.types().contains("playback_pause") }
            assertEquals(listOf("playback_pause"), ws.types())
        } finally {
            harness.close()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun hostOnlyGuestPauseIsBlockedWhileNonJamPlaybackRemainsDirect() = runBlocking {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val harness = buildHarness()
        val ws = RecordingJamWs()
        try {
            val manager = createJamManager("participant", "host_only", ws, harness.playbackManager)
            manager.joinRoomByCode("AB7K9P", "Guest")
            awaitIdle { manager.uiState.value.inRoom }
            ws.clear()

            val t1 = descriptor("t1", "Host Song")
            manager.handleInbound(playbackEvent(seq = 2, revision = 2, status = "playing", desc = t1))
            awaitIdle { harness.native.currentMediaItem?.mediaId == "t1" && harness.native.playWhenReady }

            // Guest attempting genuine user pause in Host Only mode is blocked
            harness.playbackManager.playPause()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(ws.types().contains("playback_pause"))
            assertTrue(harness.native.playWhenReady)
            assertTrue(manager.uiState.value.statusNotice?.contains("Host Only") == true)

            // Leave Jam -> normal non-Jam playback controls work directly on ExoPlayer
            manager.handleInbound(JamWsInbound.Closed(JamWebSocketClient.CLOSE_ROOM_CLOSED, "closed", false))
            awaitIdle { !JamMediaSessionGate.isActive }
            harness.appliedActions.clear()

            val localTrack = track("local1", "Local Song")
            PlaybackManager::class.java.getDeclaredMethod("beginSelection", MusicTrack::class.java)
                .apply { isAccessible = true }.invoke(harness.playbackManager, localTrack)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(
                "Outside Jam, beginSelection should clear directly without COMMAND_JAM_APPLY",
                harness.appliedActions.isEmpty()
            )
            assertEquals(0, harness.native.mediaItemCount)
        } finally {
            harness.close()
            Dispatchers.resetMain()
        }
    }

    private fun closedRoomSnapshot(seq: Int, track: JamTrackDescriptor?): JamWsInbound.RoomSnapshot {
        val room = JamRoomSnapshot(
            code = "AB7K9P",
            status = JamRoomStatus.CLOSED,
            mode = JamRoomMode.HOST_ONLY,
            requireInvite = false,
            inviteId = "AbCdEfGh12345678_-xy",
            hostId = "p_host",
            version = seq,
            seq = seq,
            createdAt = 1_000L,
            updatedAt = 1_000L + seq,
            expiresAt = 999_999L,
            maxParticipants = 5,
            participantCount = 2,
            participants = listOf(
                JamParticipant(id = "p_host", displayName = "Host", role = JamRole.HOST, joinedAt = 1_000L, lastSeenAt = 1_000L, connectionState = JamConnectionState.ONLINE),
                JamParticipant(id = "p_guest", displayName = "Guest", role = JamRole.PARTICIPANT, joinedAt = 1_000L, lastSeenAt = 1_000L, connectionState = JamConnectionState.ONLINE)
            ),
            playback = JamPlaybackState(
                status = JamPlaybackStatus.PLAYING,
                track = track,
                positionMs = 15_000L,
                positionAnchorServerMs = 1_000L + seq,
                scheduledStartServerMs = null,
                playbackRate = 1f,
                revision = seq,
                updatedBy = "p_host",
                lastCommandId = "cmd_$seq",
                updatedAt = 1_000L + seq
            ),
            queue = JamQueueState(revision = 0, items = emptyList()),
            serverTimeMs = 1_000L + seq
        )
        return JamWsInbound.RoomSnapshot(room = room, replay = null, serverTimeMs = 1_000L + seq)
    }

    private fun localTrack(id: String, title: String) = MusicTrack(
        id = id,
        title = title,
        artist = "Local Artist",
        album = "Local Album",
        durationMs = 180_000L,
        coverUrl = "",
        audioUrl = "file:///$id.mp3",
        source = "LOCAL"
    )

    @Test
    fun hostOnlyParticipantInEmptyRoomCanSelectAndPlayLocalTrackWithoutJamCommand() = runBlocking {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val harness = buildHarness()
        val ws = RecordingJamWs()
        try {
            val initialLocal = MediaItem.Builder()
                .setMediaId("local-initial")
                .setUri("file:///local-initial.mp3")
                .build()
            harness.controller.setMediaItem(initialLocal)
            harness.controller.play()
            awaitIdle { harness.native.currentMediaItem?.mediaId == "local-initial" && harness.native.playWhenReady }

            val manager = createJamManager("participant", "host_only", ws, harness.playbackManager)
            manager.joinRoomByCode("AB7K9P", "Guest")
            awaitIdle { manager.uiState.value.inRoom }
            ws.clear()

            assertFalse(manager.ownsJamPlayback())
            assertFalse(manager.shouldRouteLocalTrackSelectionToJam())
            assertFalse(JamMediaSessionGate.isActive)

            val replacement = localTrack("local-next", "My Local Song")
            harness.playbackManager.playTrack(replacement)
            awaitIdle { harness.playbackManager.uiState.value.currentTrack?.id == "local-next" }

            assertTrue("No Jam track-change command may be emitted in empty room: ${ws.types()}", ws.types().isEmpty())
            assertEquals(null, manager.uiState.value.statusNotice)
            assertEquals("local-next", harness.playbackManager.uiState.value.currentTrack?.id)
        } finally {
            harness.close()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun hostInEmptyRoomStartsSharedJamPlaybackOnTrackSelection() = runBlocking {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val harness = buildHarness()
        val ws = RecordingJamWs()
        try {
            val manager = createJamManager("host", "host_only", ws, harness.playbackManager)
            manager.createRoom("Host")
            awaitIdle { manager.uiState.value.inRoom }
            ws.clear()

            assertFalse(manager.ownsJamPlayback())
            assertTrue(manager.shouldRouteLocalTrackSelectionToJam())

            val chosen = track("yt_hoststart1", "Host Start Song")
            harness.playbackManager.playTrack(chosen)
            awaitIdle { ws.types().contains("playback_change_track") }

            assertEquals(listOf("playback_change_track"), ws.types())
            assertEquals(null, harness.playbackManager.uiState.value.currentTrack)
        } finally {
            harness.close()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun collaborativeParticipantInEmptyRoomStartsSharedJamPlaybackOnTrackSelection() = runBlocking {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val harness = buildHarness()
        val ws = RecordingJamWs()
        try {
            val manager = createJamManager("participant", "collaborative", ws, harness.playbackManager)
            manager.joinRoomByCode("AB7K9P", "Guest")
            awaitIdle { manager.uiState.value.inRoom }
            ws.clear()

            assertFalse(manager.ownsJamPlayback())
            assertTrue(manager.shouldRouteLocalTrackSelectionToJam())

            val chosen = track("yt_collabstart", "Collab Start Song")
            harness.playbackManager.playTrack(chosen)
            awaitIdle { ws.types().contains("playback_change_track") }

            assertEquals(listOf("playback_change_track"), ws.types())
            assertEquals(null, harness.playbackManager.uiState.value.currentTrack)
        } finally {
            harness.close()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun hostOnlyParticipantCannotBypassJamTrackSelectionDuringActivePlayback() = runBlocking {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val harness = buildHarness()
        val ws = RecordingJamWs()
        try {
            val manager = createJamManager("participant", "host_only", ws, harness.playbackManager)
            manager.joinRoomByCode("AB7K9P", "Guest")
            awaitIdle { manager.uiState.value.inRoom }

            val activeTrack = descriptor("t1", "Shared Active Song")
            manager.handleInbound(playbackEvent(seq = 2, revision = 2, status = "playing", desc = activeTrack))
            awaitIdle { harness.native.currentMediaItem?.mediaId == "t1" && harness.native.playWhenReady }
            ws.clear()

            assertTrue(manager.ownsJamPlayback())
            assertTrue(manager.shouldRouteLocalTrackSelectionToJam())
            assertTrue(JamMediaSessionGate.isActive)

            harness.playbackManager.playTrack(track("other_track", "Unauthorized Choice"))
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue("Unauthorized track change must emit 0 WS frames: ${ws.types()}", ws.types().isEmpty())
            assertEquals("t1", harness.native.currentMediaItem?.mediaId)
            assertTrue(manager.uiState.value.statusNotice?.contains("Host Only") == true)
        } finally {
            harness.close()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun closedRoomSnapshotRestoresLocalControlForTransportAndTrackSelection() = runBlocking {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
        val harness = buildHarness()
        val ws = RecordingJamWs()
        try {
            // Normal track selection outside Jam works directly.
            val preJam = localTrack("local-pre", "Pre-Jam Song")
            harness.playbackManager.playTrack(preJam)
            awaitIdle { harness.playbackManager.uiState.value.currentTrack?.id == "local-pre" }

            val manager = createJamManager("participant", "host_only", ws, harness.playbackManager)
            manager.joinRoomByCode("AB7K9P", "Guest")
            awaitIdle { manager.uiState.value.inRoom }

            val jamTrack = descriptor("t1", "Active Jam Song")
            manager.handleInbound(playbackEvent(seq = 2, revision = 2, status = "playing", desc = jamTrack))
            awaitIdle { harness.native.currentMediaItem?.mediaId == "t1" && JamMediaSessionGate.isActive }
            assertTrue(manager.ownsJamPlayback())
            ws.clear()

            // Closed snapshot that still includes the previously selected track must deactivate Jam.
            manager.handleInbound(closedRoomSnapshot(seq = 3, track = jamTrack))
            awaitIdle { !JamMediaSessionGate.isActive && !manager.ownsJamPlayback() }

            assertFalse(manager.ownsJamPlayback())
            assertFalse(manager.shouldRouteLocalTrackSelectionToJam())
            assertFalse(JamMediaSessionGate.isActive)

            // Post-close local transport and track selection operate locally with zero Jam commands.
            harness.playbackManager.seekTo(5_000L)
            harness.playbackManager.playPause()
            harness.playbackManager.skipNext()
            val postClose = localTrack("local-post", "Post-Close Local Song")
            harness.playbackManager.playTrack(postClose)
            awaitIdle { harness.playbackManager.uiState.value.currentTrack?.id == "local-post" }

            assertTrue("No Jam commands may be emitted after room closure: ${ws.types()}", ws.types().isEmpty())
            assertEquals("local-post", harness.playbackManager.uiState.value.currentTrack?.id)
        } finally {
            harness.close()
            Dispatchers.resetMain()
        }
    }
}

