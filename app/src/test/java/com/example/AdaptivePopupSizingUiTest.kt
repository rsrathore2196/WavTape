package com.example

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.ListeningPeriod
import com.example.data.local.ListeningTotal
import com.example.data.local.PlaylistEntity
import com.example.data.model.CollectionPlaybackTarget
import com.example.data.model.MusicTrack
import com.example.data.repository.ListeningSummary
import com.example.jam.JamApiClient
import com.example.jam.JamClockSync
import com.example.jam.JamManager
import com.example.jam.JamPlaybackBridge
import com.example.jam.JamRoomMode
import com.example.jam.JamTrackDescriptor
import com.example.jam.JamTrackResolutionResult
import com.example.jam.JamTrackResolver
import com.example.jam.JamWebSocketClient
import com.example.jam.JamWsInbound
import com.example.ui.components.AddToPlaylistDialog
import com.example.ui.components.CollectionActionMenuPopup
import com.example.ui.components.JamDialogHost
import com.example.ui.components.LocalDynamicGlassEnabled
import com.example.ui.components.LocalVisualEffectsActive
import com.example.ui.components.LyricsOffsetBottomSheet
import com.example.ui.components.QueueBottomSheet
import com.example.ui.components.SleepTimerDialog
import com.example.ui.components.TrackActionMenuPopup
import com.example.ui.screens.ListeningStatsShareDialog
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.util.AdaptivePopupMetrics
import com.example.ui.util.ListeningStatsImageRequest
import com.example.ui.util.LocalArtworkRequestsActive
import com.example.ui.util.statsPosterPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w320dp-h480dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AdaptivePopupSizingUiTest {

    @get:Rule
    val compose = createComposeRule()

    private fun track(index: Int = 1) = MusicTrack(
        id = "t_$index",
        title = "Track Title $index",
        artist = "Artist $index",
        album = "Album $index",
        durationMs = 180_000L,
        coverUrl = "",
        audioUrl = "https://audio.example/t_$index.mp3",
        source = "JioSaavn"
    )

    @Test
    fun adaptivePopupMetricsClassifiesRepresentativeViewports() {
        val compactPortrait = AdaptivePopupMetrics(320.dp, 480.dp, isLandscape = false)
        assertTrue(compactPortrait.isCompactWidth)
        assertTrue(compactPortrait.isCompactHeight)
        assertTrue(compactPortrait.isCompact)
        assertTrue(compactPortrait.isVeryShort)
        assertTrue(compactPortrait.maxDialogWidth(360.dp) <= 296.dp)
        assertTrue(compactPortrait.maxDialogHeight(0.86f) <= 460.dp)

        val regularPortrait = AdaptivePopupMetrics(360.dp, 640.dp, isLandscape = false)
        assertFalse(regularPortrait.isCompactWidth)
        assertFalse(regularPortrait.isCompactHeight)
        assertFalse(regularPortrait.isCompact)

        val largePortrait = AdaptivePopupMetrics(430.dp, 932.dp, isLandscape = false)
        assertFalse(largePortrait.isCompact)
        assertEquals(380.dp, largePortrait.maxDialogWidth(380.dp))

        val shortLandscape = AdaptivePopupMetrics(891.dp, 411.dp, isLandscape = true)
        assertTrue(shortLandscape.isCompactHeight)
        assertTrue(shortLandscape.isVeryShort)
        assertEquals(680.dp, shortLandscape.maxDialogWidth(680.dp))
        assertTrue(shortLandscape.maxDialogHeight(0.90f) <= 391.dp)
    }

    @Test
    fun cardActionPopupFitsCompactPortraitAndLargeFontScale() {
        var dismissed = false
        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 1.3f),
                LocalAppColors provides DarkAppColors
            ) {
                MyApplicationTheme {
                    TrackActionMenuPopup(
                        track = track(1),
                        onDismiss = { dismissed = true },
                        onToggleFavorite = {},
                        onTrackInfo = {}
                    )
                }
            }
        }
        compose.waitForIdle()
        val popup = compose.onNodeWithTag("track_menu_popup_t_1").assertIsDisplayed()
        val bounds = popup.getUnclippedBoundsInRoot()
        assertTrue("Popup width ${bounds.width} must stay inside 320dp", bounds.width <= 300.dp)
        assertTrue("Popup height ${bounds.height} must stay bounded inside 480dp", bounds.height <= 420.dp)
        compose.onNodeWithText("Track Info").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Track Info").performClick()
        compose.mainClock.advanceTimeBy(400L)
        compose.waitForIdle()
        assertTrue(dismissed)
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun collectionActionPopupStaysCompactInShortLandscape() {
        compose.setContent {
            CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                MyApplicationTheme {
                    CollectionActionMenuPopup(
                        title = "Chill Beats",
                        subtitle = "Playlist",
                        artwork = null,
                        target = CollectionPlaybackTarget.SavedPlaylist(1L),
                        onDismiss = {}
                    )
                }
            }
        }
        compose.waitForIdle()
        val bounds = compose.onNodeWithTag("collection_menu_popup_saved-playlist:1")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Width ${bounds.width} must not stretch across landscape", bounds.width <= 300.dp)
        assertTrue("Height ${bounds.height} must stay inside 411dp", bounds.height <= 360.dp)
    }

    @Test
    fun queueBottomSheetAdaptsToEmptyAndLongListsOnCompactPortrait() {
        val longQueue = (1..20).map { track(it) }
        compose.setContent {
            CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                MyApplicationTheme {
                    QueueBottomSheet(
                        queue = longQueue,
                        currentTrack = longQueue.first(),
                        onTrackClick = {},
                        onMoveTrack = { _, _ -> },
                        onDismiss = {}
                    )
                }
            }
        }
        compose.waitForIdle()
        val sheetBounds = compose.onNodeWithTag("queue_bottom_sheet")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Queue sheet height ${sheetBounds.height} must stay within 480dp screen", sheetBounds.height <= 480.dp)
        compose.onNodeWithTag("queue_track_0").assertIsDisplayed()
    }

    @Test
    fun lyricsOffsetSheetFitsAndScrollsOnCompactPortrait() {
        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 1.25f),
                LocalAppColors provides DarkAppColors
            ) {
                MyApplicationTheme {
                    LyricsOffsetBottomSheet(track = track(1), onDismiss = {})
                }
            }
        }
        compose.waitForIdle()
        val sheetBounds = compose.onNodeWithTag("lyrics_offset_sheet")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Offset sheet height ${sheetBounds.height} must stay inside 480dp", sheetBounds.height <= 480.dp)
        compose.onNodeWithTag("lyrics_offset_done_button").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun sleepTimerAndAddToPlaylistDialogsStayCompactOnSmallPortrait() {
        val playlists = (1..12).map { idx ->
            PlaylistEntity(playlistId = idx.toLong(), title = "Playlist $idx", description = "Desc $idx")
        }
        var closed = false
        compose.setContent {
            CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                MyApplicationTheme {
                    AddToPlaylistDialog(
                        track = track(1),
                        playlists = playlists,
                        onPlaylistSelected = {},
                        onCreateNewPlaylist = {},
                        onDismiss = { closed = true }
                    )
                }
            }
        }
        compose.waitForIdle()
        val dialogBounds = compose.onNodeWithTag("add_to_playlist_popup")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Dialog width ${dialogBounds.width} must stay inside 320dp", dialogBounds.width <= 320.dp)
        assertTrue("Dialog height ${dialogBounds.height} must stay inside 480dp", dialogBounds.height <= 440.dp)
        compose.onNodeWithText("CLOSE").assertIsDisplayed().performClick()
        assertTrue(closed)
    }

    @Test
    fun sleepTimerFitsCompactPortraitViewport() {
        compose.setContent {
            CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                MyApplicationTheme {
                    SleepTimerDialog(onDismiss = {})
                }
            }
        }
        compose.waitForIdle()
        val bounds = compose.onNodeWithTag("sleep_timer_popup")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Sleep timer width ${bounds.width} must fit 320dp", bounds.width <= 300.dp)
        assertTrue("Sleep timer height ${bounds.height} must fit 480dp", bounds.height <= 440.dp)
        compose.onNodeWithTag("sleep_timer_duration_30").assertIsDisplayed()
    }

    @Test
    fun adaptivePopupMetricsNeverExceedsAvailableDimensionsInTinyWindows() {
        val tinyViewports = listOf(
            0.dp to 0.dp,
            80.dp to 90.dp,
            100.dp to 100.dp,
            180.dp to 300.dp,
            240.dp to 160.dp,
            (-20).dp to (-10).dp
        )
        for ((w, h) in tinyViewports) {
            val metrics = AdaptivePopupMetrics(w, h, isLandscape = w > h)
            val safeW = w.coerceAtLeast(0.dp)
            val safeH = h.coerceAtLeast(0.dp)
            assertTrue("maxDialogWidth exceeded $safeW for ($w, $h)", metrics.maxDialogWidth(420.dp) <= safeW)
            assertTrue("maxDialogHeight exceeded $safeH for ($w, $h)", metrics.maxDialogHeight(0.88f) <= safeH)
            assertTrue(
                "maxDialogHeight with preferredMax exceeded $safeH for ($w, $h)",
                metrics.maxDialogHeight(0.88f, preferredMax = 620.dp, minHeight = 140.dp) <= safeH
            )
            assertTrue(
                "maxListHeight exceeded $safeH for ($w, $h)",
                metrics.maxListHeight(0.55f, minHeight = 140.dp, maxHeight = 420.dp) <= safeH
            )
            assertTrue(
                "maxListHeight with inverted min/max exceeded $safeH for ($w, $h)",
                metrics.maxListHeight(0.50f, minHeight = 320.dp, maxHeight = 180.dp) <= safeH
            )
        }
    }

    @Test
    fun queueBottomSheetStaysBoundedAtLargeFontScaleAndCompactEmptyState() {
        compose.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = 1.3f),
                LocalAppColors provides DarkAppColors
            ) {
                MyApplicationTheme {
                    QueueBottomSheet(
                        queue = emptyList(),
                        currentTrack = null,
                        onTrackClick = {},
                        onMoveTrack = { _, _ -> },
                        onDismiss = {}
                    )
                }
            }
        }
        compose.waitForIdle()
        val sheetBounds = compose.onNodeWithTag("queue_bottom_sheet")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Empty queue sheet height ${sheetBounds.height} must stay compact within 415dp", sheetBounds.height <= 415.dp)
        compose.onNodeWithText("Queue is empty").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun jamDialogLobbyFitsCompactPortraitAndLargeFontScale() {
        val (scope, manager, _) = createTestJamManager()
        try {
            manager.setSheetOpen(true)
            compose.setContent {
                val baseDensity = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(baseDensity.density, fontScale = 1.3f),
                    LocalAppColors provides DarkAppColors,
                    LocalDynamicGlassEnabled provides false,
                    LocalVisualEffectsActive provides false,
                    LocalArtworkRequestsActive provides false
                ) {
                    MyApplicationTheme {
                        val state by manager.uiState.collectAsStateWithLifecycle()
                        JamDialogHost(
                            state = state,
                            defaultDisplayName = "Raja",
                            currentLocalTrack = null,
                            manager = manager
                        )
                    }
                }
            }
            compose.waitForIdle()
            val bounds = compose.onNodeWithTag("jam_dialog_surface")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue("Jam lobby width ${bounds.width} must fit inside 320dp", bounds.width <= 320.dp)
            assertTrue("Jam lobby height ${bounds.height} must stay bounded inside 480dp", bounds.height <= 460.dp)
            compose.onNodeWithTag("jam_display_name_input").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("jam_create_room_button").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("jam_join_code_input").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("jam_join_room_button").performScrollTo().assertIsDisplayed()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun jamDialogInvitePreviewFitsCompactPortrait() {
        val (scope, manager, _) = createTestJamManager()
        try {
            manager.openInvite("AbCdEfGh12345678_-xy")
            compose.setContent {
                CompositionLocalProvider(
                    LocalAppColors provides DarkAppColors,
                    LocalDynamicGlassEnabled provides false,
                    LocalVisualEffectsActive provides false,
                    LocalArtworkRequestsActive provides false
                ) {
                    MyApplicationTheme {
                        val state by manager.uiState.collectAsStateWithLifecycle()
                        JamDialogHost(
                            state = state,
                            defaultDisplayName = "Raja",
                            currentLocalTrack = null,
                            manager = manager
                        )
                    }
                }
            }
            compose.waitUntil(3_000L) { manager.uiState.value.invitePreview != null }
            compose.waitForIdle()
            val bounds = compose.onNodeWithTag("jam_dialog_surface")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue("Invite preview width ${bounds.width} must fit inside 320dp", bounds.width <= 320.dp)
            assertTrue("Invite preview height ${bounds.height} must stay bounded inside 480dp", bounds.height <= 460.dp)
            compose.onNodeWithText("You're invited to a Jam").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Back").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Join").performScrollTo().assertIsDisplayed()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun jamDialogActiveRoomFitsCompactPortraitAndScrollsLongContent() {
        val (scope, manager, wsHolder) = createTestJamManager(queueCount = 12, chatCount = 12)
        try {
            compose.setContent {
                val baseDensity = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(baseDensity.density, fontScale = 1.3f),
                    LocalAppColors provides DarkAppColors,
                    LocalDynamicGlassEnabled provides false,
                    LocalVisualEffectsActive provides false,
                    LocalArtworkRequestsActive provides false
                ) {
                    MyApplicationTheme {
                        val state by manager.uiState.collectAsStateWithLifecycle()
                        JamDialogHost(
                            state = state,
                            defaultDisplayName = "Raja",
                            currentLocalTrack = null,
                            manager = manager
                        )
                    }
                }
            }
            compose.runOnIdle {
                manager.setSheetOpen(true)
                manager.createRoom("Raja", JamRoomMode.COLLABORATIVE)
            }
            compose.waitUntil(3_000L) { manager.uiState.value.inRoom }
            compose.waitForIdle()

            // Verify Session tab fits compact viewport
            val sessionBounds = compose.onNodeWithTag("jam_dialog_surface")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertTrue("Active Jam width ${sessionBounds.width} must fit inside 320dp", sessionBounds.width <= 320.dp)
            assertTrue("Active Jam height ${sessionBounds.height} must fit inside 480dp", sessionBounds.height <= 460.dp)
            compose.onNodeWithTag("jam_play_pause_button").performScrollTo().assertIsDisplayed()

            // Verify Queue tab remains bounded and long list scrolls to final track
            compose.onNodeWithTag("jam_tab_queue").performClick()
            compose.waitForIdle()
            val queueBounds = compose.onNodeWithTag("jam_dialog_surface").getUnclippedBoundsInRoot()
            assertTrue("Queue tab height ${queueBounds.height} must fit inside 480dp", queueBounds.height <= 460.dp)
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Queue Track 12"))
            compose.onNodeWithText("Queue Track 12").assertIsDisplayed()

            // Verify Chat tab remains bounded and long history scrolls cleanly
            compose.onNodeWithTag("jam_tab_chat").performClick()
            compose.waitForIdle()
            val chatBounds = compose.onNodeWithTag("jam_dialog_surface").getUnclippedBoundsInRoot()
            assertTrue("Chat tab height ${chatBounds.height} must fit inside 480dp", chatBounds.height <= 460.dp)
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Hello Jam 12"))
            compose.onNodeWithText("Hello Jam 12").assertIsDisplayed()
            compose.onNodeWithTag("jam_chat_input").assertIsDisplayed()

            // Verify People tab stays bounded and controls are reachable
            compose.onNodeWithTag("jam_tab_people").performClick()
            compose.waitForIdle()
            val peopleBounds = compose.onNodeWithTag("jam_dialog_surface").getUnclippedBoundsInRoot()
            assertTrue("People tab height ${peopleBounds.height} must fit inside 480dp", peopleBounds.height <= 460.dp)
            compose.onNodeWithTag("jam_leave_room_button").performScrollTo().assertIsDisplayed()
            assertTrue("Expected Welcome message to populate active Jam state", wsHolder.isNotEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    @Config(qualifiers = "w891dp-h360dp-land")
    fun listeningStatsShareDialogFitsShortLandscape() {
        val song = ListeningTotal("o", "2026-10", "song", "song", "one", "Favorite Song", "Main Artist",
            "UC_exact", "", 120_000, "", 90_000, 2)
        val summary = ListeningSummary(90_000, 2, listOf(song), listOf(song.copy(kind = "artist")))
        val request = ListeningStatsImageRequest(
            summary,
            ListeningPeriod.WEEKLY,
            statsPosterPalette(
                isDark = true,
                accents = com.example.ui.theme.PresetAccentGradient(DarkAppColors.primaryAccent, DarkAppColors.secondaryAccent)
            )
        )
        compose.setContent {
            CompositionLocalProvider(
                LocalAppColors provides DarkAppColors,
                LocalDynamicGlassEnabled provides false,
                LocalVisualEffectsActive provides false,
                LocalArtworkRequestsActive provides false
            ) {
                MyApplicationTheme {
                    ListeningStatsShareDialog(request = request, onDismiss = {})
                }
            }
        }
        compose.waitForIdle()
        val bounds = compose.onNodeWithTag("listening_stats_share_popup")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("Stats landscape width ${bounds.width} must fit inside 891dp", bounds.width <= 891.dp)
        assertTrue("Stats landscape height ${bounds.height} must fit inside 360dp", bounds.height <= 340.dp)
        compose.onNodeWithTag("save_stats_image").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("share_stats_image").performScrollTo().assertIsDisplayed()
    }

    private fun createTestJamManager(
        queueCount: Int = 0,
        chatCount: Int = 0
    ): Triple<CoroutineScope, JamManager, MutableList<JamWsInbound>> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val delivered = mutableListOf<JamWsInbound>()
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val body = when {
                    req.url.encodedPath == "/api/jam/rooms" -> jamAuthResponseJson(queueCount)
                    req.url.encodedPath.startsWith("/api/jam/invite/") -> JSONObject()
                        .put(
                            "invite",
                            JSONObject()
                                .put("inviteId", "AbCdEfGh12345678_-xy")
                                .put("mode", "collaborative")
                                .put("participantCount", 2)
                                .put("maxParticipants", 5)
                                .put("isFull", false)
                                .put("status", "active")
                                .put("hasCurrentTrack", true)
                                .put("currentTrackTitle", "Midnight Drive")
                        ).toString()
                    else -> JSONObject().put("left", true).put("room", jamRoomJson(queueCount)).toString()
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

        val ws = object : JamWebSocketClient() {
            override fun connect(url: String, token: String, lastSeq: Int?, onMessage: (JamWsInbound) -> Unit) {
                if (chatCount > 0 || queueCount > 0) {
                    val room = com.example.jam.JamJson.parseRoomSnapshot(jamRoomJson(queueCount))
                    val participant = room.participants.first()
                    val history = (1..chatCount).map { idx ->
                        com.example.jam.JamChatMessage(
                            id = "msg_$idx",
                            roomCode = room.code,
                            participantId = participant.id,
                            displayName = participant.displayName,
                            role = participant.role,
                            text = "Hello Jam $idx",
                            createdAt = 1_000L + idx
                        )
                    }
                    val welcome = JamWsInbound.Welcome(
                        serverTimeMs = 1_000L,
                        participant = participant,
                        room = room,
                        chatHistory = history,
                        replay = null,
                        recommendedHeartbeatIntervalMs = 20_000L,
                        recommendedSyncCheckIntervalMs = 15_000L,
                        reconnectBaseMs = 1_000L,
                        reconnectMaxMs = 10_000L,
                        connectionDeadlineMs = null
                    )
                    delivered.add(welcome)
                    onMessage(welcome)
                }
            }
            override fun send(frame: JSONObject): Boolean = true
            override fun disconnect(code: Int, reason: String) = Unit
        }
        val bridge = object : JamPlaybackBridge {
            override fun setLocalCommandListener(listener: com.example.jam.JamLocalCommandListener?) = Unit
            override fun playResolvedTrackForJam(track: MusicTrack, positionMs: Long, playImmediately: Boolean, playbackRate: Float) = Unit
            override fun setPlayingForJam(playing: Boolean, positionMs: Long?, playbackRate: Float?) = Unit
            override fun seekForJam(positionMs: Long) = Unit
            override fun setPlaybackSpeedForJam(speed: Float) = Unit
            override fun currentTrack(): MusicTrack? = null
            override fun currentTrackId(): String? = null
            override fun isPlaying(): Boolean = false
            override fun isBuffering(): Boolean = false
            override fun currentPositionMs(): Long = 0L
        }
        val resolver = object : JamTrackResolver {
            override suspend fun resolve(descriptor: JamTrackDescriptor): JamTrackResolutionResult =
                JamTrackResolutionResult.Failed(com.example.jam.JamTrackResolutionStatus.UNAVAILABLE, "test")
        }
        val manager = JamManager(
            apiClient = JamApiClient("https://wavtape-jam-backend.vercel.app", client),
            wsClient = ws,
            sessionStore = null,
            trackResolver = resolver,
            playbackBridge = bridge,
            repository = null,
            scope = scope,
            clockSync = JamClockSync { 1_000L },
            nowMs = { 1_000L }
        )
        return Triple(scope, manager, delivered)
    }

    private fun jamRoomJson(queueCount: Int): JSONObject {
        val queueItems = JSONArray()
        for (i in 1..queueCount) {
            queueItems.put(
                JSONObject()
                    .put("itemId", "q_$i")
                    .put("addedBy", "p_host")
                    .put("addedAt", 1_000L + i)
                    .put(
                        "track",
                        JSONObject()
                            .put("provider", "jiosaavn")
                            .put("trackId", "track_$i")
                            .put("title", "Queue Track $i")
                            .put("artist", "Artist $i")
                            .put("album", "Album $i")
                            .put("durationMs", 180_000L)
                            .put("artworkUrl", "")
                    )
            )
        }
        return JSONObject()
            .put("code", "AB7K9P")
            .put("status", "active")
            .put("mode", "collaborative")
            .put("requireInvite", false)
            .put("inviteId", "AbCdEfGh12345678_-xy")
            .put("hostId", "p_host")
            .put("version", 1)
            .put("seq", 1)
            .put("createdAt", 1_000L)
            .put("updatedAt", 1_000L)
            .put("expiresAt", 999_999L)
            .put("maxParticipants", 5)
            .put("participantCount", 1)
            .put(
                "participants",
                JSONArray().put(
                    JSONObject()
                        .put("id", "p_host")
                        .put("displayName", "Raja")
                        .put("role", "host")
                        .put("joinedAt", 1_000L)
                        .put("lastSeenAt", 1_000L)
                        .put("connectionState", "online")
                )
            )
            .put(
                "playback",
                JSONObject()
                    .put("status", if (queueCount > 0) "playing" else "idle")
                    .put(
                        "track",
                        if (queueCount > 0) {
                            JSONObject()
                                .put("provider", "jiosaavn")
                                .put("trackId", "track_now")
                                .put("title", "Now Playing Jam Track")
                                .put("artist", "Host Artist")
                                .put("album", "Live Session")
                                .put("durationMs", 210_000L)
                                .put("artworkUrl", "")
                        } else {
                            JSONObject.NULL
                        }
                    )
                    .put("positionMs", if (queueCount > 0) 15_000L else 0L)
                    .put("positionAnchorServerMs", 1_000L)
                    .put("scheduledStartServerMs", JSONObject.NULL)
                    .put("playbackRate", 1.0)
                    .put("revision", if (queueCount > 0) 1 else 0)
                    .put("updatedBy", if (queueCount > 0) "p_host" else JSONObject.NULL)
                    .put("lastCommandId", JSONObject.NULL)
                    .put("updatedAt", 1_000L)
            )
            .put("queue", JSONObject().put("revision", queueCount).put("items", queueItems))
            .put("serverTimeMs", 1_000L)
    }

    private fun jamAuthResponseJson(queueCount: Int): String {
        val room = jamRoomJson(queueCount)
        return JSONObject()
            .put("v", 1)
            .put("room", room)
            .put("participant", room.getJSONArray("participants").getJSONObject(0))
            .put("token", "wtj1.test.token")
            .put("tokenExpiresAt", System.currentTimeMillis() + 3_600_000L)
            .put("websocketPath", "/api/jam/websocket")
            .toString()
    }
}
