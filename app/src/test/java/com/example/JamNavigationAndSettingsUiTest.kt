package com.example

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.AppThemeMode
import com.example.data.local.UserProfile
import com.example.data.model.MusicTrack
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
import com.example.playback.AudioEffectsState
import com.example.ui.components.HomeAppHeader
import com.example.ui.components.JamDialogHost
import com.example.ui.components.LocalDynamicGlassEnabled
import com.example.ui.components.LocalVisualEffectsActive
import com.example.ui.util.LocalArtworkRequestsActive
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.settings.SettingsCategory
import com.example.ui.screens.settings.WavTapeJamPage
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LocalAppColors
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-port")
class JamNavigationAndSettingsUiTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun homeHeaderPairsJamButtonImmediatelyNextToSettingsAndLibraryRemovesOldButton() {
        var jamClicks = 0
        var settingsClicks = 0
        var jamActive by mutableStateOf(false)

        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalAppColors provides DarkAppColors,
                    LocalDynamicGlassEnabled provides false,
                    LocalVisualEffectsActive provides false,
                    LocalArtworkRequestsActive provides false
                ) {
                    Box(Modifier.fillMaxSize()) {
                        HomeAppHeader(
                            onOpenSettings = { settingsClicks++ },
                            onOpenJam = { jamClicks++ },
                            isJamActive = jamActive
                        )
                    }
                }
            }
        }

        val jamBtn = compose.onNodeWithTag("top_jam_button")
            .assertIsDisplayed()
            .assertWidthIsEqualTo(48.dp)
            .assertHeightIsEqualTo(48.dp)
        val settingsBtn = compose.onNodeWithTag("top_settings_button")
            .assertIsDisplayed()
            .assertWidthIsEqualTo(48.dp)
            .assertHeightIsEqualTo(48.dp)

        compose.onNodeWithTag("top_jam_button_surface", useUnmergedTree = true)
            .assertWidthIsEqualTo(40.dp).assertHeightIsEqualTo(40.dp)
        compose.onNodeWithTag("top_settings_button_surface", useUnmergedTree = true)
            .assertWidthIsEqualTo(40.dp).assertHeightIsEqualTo(40.dp)

        val jamBounds = jamBtn.fetchSemanticsNode().boundsInRoot
        val settingsBounds = settingsBtn.fetchSemanticsNode().boundsInRoot
        assertTrue("Jam button must sit directly left of Settings button", jamBounds.right <= settingsBounds.left + 1f)
        assertEquals("Jam and Settings must share vertical alignment", settingsBounds.center.y, jamBounds.center.y, 1f)

        compose.onNodeWithTag("top_jam_button_active_dot", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle { jamActive = true }
        compose.onNodeWithTag("top_jam_button_active_dot", useUnmergedTree = true).assertIsDisplayed()

        jamBtn.performClick()
        settingsBtn.performClick()
        assertEquals(1, jamClicks)
        assertEquals(1, settingsClicks)
    }

    @Test
    fun libraryHeaderNoLongerShowsOldJamButton() {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalAppColors provides DarkAppColors,
                    LocalDynamicGlassEnabled provides false,
                    LocalVisualEffectsActive provides false,
                    LocalArtworkRequestsActive provides false
                ) {
                    LibraryScreen(
                        favoriteTracks = emptyList(),
                        playlists = emptyList(),
                        currentPlayingTrackId = null,
                        isDarkMode = true,
                        onTrackClick = { _, _ -> },
                        onToggleFavorite = {},
                        onOpenPlaylist = {},
                        onCreatePlaylistClick = {}
                    )
                }
            }
        }

        compose.onNodeWithTag("open_jam_button").assertDoesNotExist()
        compose.onNodeWithTag("create_playlist_button").assertIsDisplayed()
    }

    @Test
    fun settingsPlacesWavTapeJamBetweenProfileAndAccountsAndOpensWithoutBackArrow() {
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalAppColors provides DarkAppColors,
                    LocalDynamicGlassEnabled provides false,
                    LocalVisualEffectsActive provides false,
                    LocalArtworkRequestsActive provides false
                ) {
                    SettingsScreen(
                        effectsState = AudioEffectsState(),
                        isDarkMode = true,
                        themeMode = AppThemeMode.DARK,
                        userProfile = UserProfile(name = "Raja"),
                        onSelectThemeMode = {},
                        onToggleDarkMode = {},
                        onCrystalClarityToggle = {},
                        onToggleEqualizer = {},
                        onOpenEqualizer = {},
                        onSelectPreset = {}
                    )
                }
            }
        }

        val profileBounds = compose.onNodeWithTag("main_profile_preview_bar")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val jamBounds = compose.onNodeWithTag(SettingsCategory.WAVTAPE_JAM.tag)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val accountsBounds = compose.onNodeWithTag(SettingsCategory.ACCOUNTS_CONNECTIONS.tag)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot

        assertTrue("WavTape Jam must sit below Profile", jamBounds.top >= profileBounds.bottom)
        assertTrue("WavTape Jam must sit above Accounts & Connections", jamBounds.bottom <= accountsBounds.top)

        // Open dedicated WavTape Jam settings page
        compose.onNodeWithTag(SettingsCategory.WAVTAPE_JAM.tag).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("settings_page_WAVTAPE_JAM").assertIsDisplayed()
        compose.onNodeWithTag("settings_subpage_title").assertIsDisplayed()
        compose.onNodeWithText("WavTape Jam").assertIsDisplayed()
        compose.onNodeWithTag("wavtape_jam_page").assertIsDisplayed()

        // Confirm no back arrow appears in the header
        compose.onAllNodes(
            hasContentDescription("Back") and hasAnyAncestor(hasTestTag("settings_subpage_title"))
        ).assertCountEquals(0)
        compose.onNode(hasContentDescription("Back")).assertDoesNotExist()
        compose.onNode(hasContentDescription("Navigate up")).assertDoesNotExist()

        // Existing system back handling still returns cleanly to Settings overview
        androidx.test.espresso.Espresso.pressBack()
        compose.waitForIdle()
        compose.onNodeWithTag("settings_overview").assertIsDisplayed()
    }

    @Test
    fun jamSettingsPageAndPopupShareSameManagerState() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val body = if (req.url.encodedPath == "/api/jam/rooms") {
                    authResponseJson()
                } else {
                    JSONObject().put("left", true).put("room", roomJson()).toString()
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
            override fun connect(url: String, token: String, lastSeq: Int?, onMessage: (JamWsInbound) -> Unit) = Unit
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

        try {
            compose.setContent {
                MaterialTheme {
                    CompositionLocalProvider(
                        LocalAppColors provides DarkAppColors,
                        LocalDynamicGlassEnabled provides false,
                        LocalVisualEffectsActive provides false,
                        LocalArtworkRequestsActive provides false
                    ) {
                        val state by manager.uiState.collectAsStateWithLifecycle()
                        WavTapeJamPage(
                            defaultDisplayName = "Raja",
                            currentLocalTrack = null,
                            jamManager = manager
                        )
                        JamDialogHost(
                            state = state,
                            defaultDisplayName = "Raja",
                            currentLocalTrack = null,
                            manager = manager
                        )
                    }
                }
            }

            // Initially both show inactive state
            compose.onNodeWithText("Ready to Jam").assertIsDisplayed()
            compose.onNodeWithTag("jam_dialog_surface").assertDoesNotExist()

            // Create room via shared manager -> settings page reflects active room immediately
            compose.runOnIdle { manager.createRoom("Raja", JamRoomMode.HOST_ONLY) }
            compose.waitUntil(3_000L) { manager.uiState.value.inRoom }
            compose.waitForIdle()
            compose.onNodeWithText("Active Room • AB7K9P").assertIsDisplayed()

            // Open popup using same manager -> popup immediately shows same room code
            compose.runOnIdle { manager.setSheetOpen(true) }
            compose.waitForIdle()
            compose.onNodeWithTag("jam_dialog_surface").assertIsDisplayed()
            compose.onNodeWithTag("jam_room_code_badge").assertIsDisplayed()

            // Leave room from popup -> settings page immediately drops back to Ready to Jam
            compose.runOnIdle { manager.leaveRoom() }
            compose.waitUntil(3_000L) { !manager.uiState.value.inRoom }
            compose.waitForIdle()
            compose.onNodeWithText("Ready to Jam").assertIsDisplayed()
        } finally {
            scope.cancel()
        }
    }

    private fun roomJson(): JSONObject = JSONObject()
        .put("code", "AB7K9P")
        .put("status", "active")
        .put("mode", "host_only")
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
                .put("status", "idle")
                .put("track", JSONObject.NULL)
                .put("positionMs", 0L)
                .put("positionAnchorServerMs", 1_000L)
                .put("scheduledStartServerMs", JSONObject.NULL)
                .put("playbackRate", 1.0)
                .put("revision", 0)
                .put("updatedBy", JSONObject.NULL)
                .put("lastCommandId", JSONObject.NULL)
                .put("updatedAt", 1_000L)
        )
        .put("queue", JSONObject().put("revision", 0).put("items", JSONArray()))
        .put("serverTimeMs", 1_000L)

    private fun authResponseJson(): String = JSONObject()
        .put("v", 1)
        .put("room", roomJson())
        .put("participant", roomJson().getJSONArray("participants").getJSONObject(0))
        .put("token", "wtj1.test.token")
        .put("tokenExpiresAt", System.currentTimeMillis() + 3_600_000L)
        .put("websocketPath", "/api/jam/websocket")
        .toString()
}
