package com.example.ui.components

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.MusicTrack
import com.example.jam.JamApiClient
import com.example.jam.JamClockSync
import com.example.jam.JamManager
import com.example.jam.JamPlaybackBridge
import com.example.jam.JamTrackDescriptor
import com.example.jam.JamTrackResolutionResult
import com.example.jam.JamTrackResolver
import com.example.jam.JamWebSocketClient
import com.example.jam.JamWsInbound
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LightAppColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.util.LocalArtworkRequestsActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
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
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h915dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerJamPopupUiTest {

    @get:Rule
    val compose = createComposeRule()

    private fun testArtwork(color: Int = 0xFF1F6E8C.toInt()): PlayerPopupArtwork {
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return PlayerPopupArtwork(bmp.asImageBitmap(), needsForegroundContrast = false)
    }

    private fun captureNodeBitmap(tag: String): Bitmap {
        val node = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()
        lateinit var bitmap: Bitmap
        compose.runOnIdle {
            val view = (node.root as ViewRootForTest).view
            val rootView = view.rootView
            val full = Bitmap.createBitmap(rootView.width, rootView.height, Bitmap.Config.ARGB_8888)
            rootView.draw(Canvas(full))
            val bounds = node.boundsInRoot
            val location = IntArray(2).also(view::getLocationInWindow)
            val origin = IntArray(2).also(rootView::getLocationInWindow)
            bitmap = Bitmap.createBitmap(
                full,
                (bounds.left.roundToInt() + location[0] - origin[0]).coerceIn(0, full.width - 1),
                (bounds.top.roundToInt() + location[1] - origin[1]).coerceIn(0, full.height - 1),
                bounds.width.roundToInt().coerceAtLeast(1),
                bounds.height.roundToInt().coerceAtLeast(1)
            )
        }
        return bitmap
    }

    private fun createManager(): Pair<CoroutineScope, JamManager> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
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
            apiClient = JamApiClient("https://wavtape-jam-backend.vercel.app", OkHttpClient()),
            wsClient = ws,
            sessionStore = null,
            trackResolver = resolver,
            playbackBridge = bridge,
            repository = null,
            scope = scope,
            clockSync = JamClockSync { 1_000L },
            nowMs = { 1_000L }
        )
        return scope to manager
    }

    @Test
    fun musicPlayerJamWithLiveGlassUsesLiquidGlassAndNotSolidBlack() {
        val (scope, manager) = createManager()
        try {
            manager.setSheetOpen(true)
            val tealArtwork = testArtwork(0xFF2B6F8E.toInt())
            compose.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(
                        LocalAppColors provides DarkAppColors.copy(isAmoled = true),
                        LocalDynamicGlassEnabled provides true,
                        LocalPlayerPopupArtwork provides tealArtwork,
                        LocalPlayerPopupBackdrop provides null,
                        LocalVisualEffectsActive provides false,
                        LocalArtworkRequestsActive provides false
                    ) {
                        val state by manager.uiState.collectAsStateWithLifecycle()
                        JamDialogHost(
                            state = state,
                            defaultDisplayName = "Raja",
                            currentLocalTrack = null,
                            manager = manager,
                            fromPlayer = true
                        )
                    }
                }
            }
            compose.waitForIdle()
            compose.onNodeWithTag("jam_create_room_button").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("jam_join_room_button").performScrollTo().assertIsDisplayed()

            val bitmap = captureNodeBitmap("jam_dialog_surface")
            val pixel = Color(bitmap.getPixel(8.coerceAtMost(bitmap.width - 1), bitmap.height / 2))
            assertFalse("Music Player Jam popup must not render solid black under live glass: $pixel",
                pixel.red < 0.05f && pixel.green < 0.05f && pixel.blue < 0.05f)
            assertTrue("Music Player Jam popup should show translucent artwork tint: $pixel", pixel.blue > pixel.red)

            // Dismiss button still closes Jam cleanly
            compose.onNodeWithTag("jam_close_dialog_button").performClick()
            compose.waitForIdle()
            assertFalse(manager.uiState.value.isSheetOpen)
        } finally {
            scope.cancel()
        }
    }

    private fun verifyFallbackTheme(themeColors: com.example.ui.theme.AppThemeColors) {
        val (scope, manager) = createManager()
        try {
            manager.setSheetOpen(true)
            compose.setContent {
                MyApplicationTheme(darkTheme = themeColors.isDark) {
                    CompositionLocalProvider(
                        LocalAppColors provides themeColors,
                        LocalDynamicGlassEnabled provides false,
                        LocalPlayerPopupArtwork provides null,
                        LocalPlayerPopupBackdrop provides null,
                        LocalVisualEffectsActive provides false,
                        LocalArtworkRequestsActive provides false
                    ) {
                        val state by manager.uiState.collectAsStateWithLifecycle()
                        JamDialogHost(
                            state = state,
                            defaultDisplayName = "Raja",
                            currentLocalTrack = null,
                            manager = manager,
                            fromPlayer = true
                        )
                    }
                }
            }
            compose.waitForIdle()
            compose.onNodeWithText("Start a new Jam").assertIsDisplayed()
            val bitmap = captureNodeBitmap("jam_dialog_surface")
            val surfacePixel = Color(bitmap.getPixel(8.coerceAtMost(bitmap.width - 1), bitmap.height / 2))
            assertFalse(
                "Fallback Music Player Jam popup must not be solid black for isDark=${themeColors.isDark}: $surfacePixel",
                surfacePixel.red < 0.03f && surfacePixel.green < 0.03f && surfacePixel.blue < 0.03f
            )
            if (!themeColors.isDark) {
                assertTrue(
                    "Light theme fallback Jam popup should remain light-toned: $surfacePixel",
                    surfacePixel.red > 0.7f && surfacePixel.green > 0.7f && surfacePixel.blue > 0.7f
                )
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun musicPlayerJamFallbackRendersWithoutSolidBlackInDarkTheme() =
        verifyFallbackTheme(DarkAppColors.copy(isAmoled = true))

    @Test
    fun musicPlayerJamFallbackRendersWithoutSolidBlackInLightTheme() =
        verifyFallbackTheme(LightAppColors)

    @Test
    fun homeJamDialogRemainsUnchangedWithDefaultAmoledSurface() {
        val (scope, manager) = createManager()
        try {
            manager.setSheetOpen(true)
            val tealArtwork = testArtwork(0xFF2B6F8E.toInt())
            compose.setContent {
                MyApplicationTheme {
                    CompositionLocalProvider(
                        LocalAppColors provides DarkAppColors.copy(isAmoled = true),
                        LocalDynamicGlassEnabled provides true,
                        LocalPlayerPopupArtwork provides tealArtwork,
                        LocalPlayerPopupBackdrop provides null,
                        LocalVisualEffectsActive provides false,
                        LocalArtworkRequestsActive provides false
                    ) {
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
            val bitmap = captureNodeBitmap("jam_dialog_surface")
            val sampleArgb = bitmap.getPixel(8.coerceAtMost(bitmap.width - 1), bitmap.height / 2)
            assertEquals("Home Jam popup must keep its exact AMOLED Color.Black surface", Color.Black.toArgb(), sampleArgb)
        } finally {
            scope.cancel()
        }
    }
}
