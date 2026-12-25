package com.example.ui.components

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.example.data.local.PlaylistEntity
import com.example.data.model.MusicTrack
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LightAppColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.util.LocalArtworkRequestsActive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h915dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AddToPlaylistDialogStylingUiTest {

    @get:Rule
    val compose = createComposeRule()

    private val track = MusicTrack(
        id = "track_1",
        title = "Midnight Echoes",
        artist = "Test Artist",
        album = "Test Album",
        durationMs = 195_000L,
        coverUrl = "",
        audioUrl = "https://stream.example/track_1.mp3",
        source = "JIOSAAVN"
    )

    private val playlists = listOf(
        PlaylistEntity(playlistId = 1L, title = "Road Trip", description = "Highway vibes")
    )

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

    private fun colorDistance(a: Color, b: Color): Float =
        abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue)

    private fun assertHasAccentBorder(themeColors: com.example.ui.theme.AppThemeColors) {
        compose.setContent {
            MyApplicationTheme(darkTheme = themeColors.isDark) {
                CompositionLocalProvider(
                    LocalAppColors provides themeColors,
                    LocalDynamicGlassEnabled provides false,
                    LocalVisualEffectsActive provides false,
                    LocalArtworkRequestsActive provides false
                ) {
                    AddToPlaylistDialog(
                        track = track,
                        playlists = playlists,
                        onPlaylistSelected = {},
                        onCreateNewPlaylist = {},
                        onDismiss = {},
                        fromPlayer = false
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Add to Playlist").assertIsDisplayed()
        compose.onNodeWithText("Create New Playlist").assertIsDisplayed()
        compose.onNodeWithText("Road Trip").assertIsDisplayed()

        val bitmap = captureNodeBitmap("add_to_playlist_popup")
        val midY = bitmap.height / 2
        val leftBorderPixel = Color(bitmap.getPixel(1.coerceAtMost(bitmap.width - 1), midY))
        val interiorPixel = Color(bitmap.getPixel(10.coerceAtMost(bitmap.width - 1), midY))
        val diff = colorDistance(leftBorderPixel, interiorPixel)
        assertTrue(
            "Normal AddToPlaylistDialog must draw themed gradient outline around popup (isDark=${themeColors.isDark}, border=$leftBorderPixel, interior=$interiorPixel, diff=$diff)",
            diff > 0.08f
        )

        val createBitmap = captureNodeBitmap("create_new_playlist_button")
        val createLeft = Color(createBitmap.getPixel(4.coerceAtMost(createBitmap.width - 1), createBitmap.height / 2))
        val createRight = Color(createBitmap.getPixel((createBitmap.width - 5).coerceAtLeast(0), createBitmap.height / 2))
        val createDiff = colorDistance(createLeft, createRight)
        assertTrue(
            "Create New Playlist button must use gradient accent fill (isDark=${themeColors.isDark}, left=$createLeft, right=$createRight, diff=$createDiff)",
            createDiff > 0.15f
        )

        val tileBitmap = captureNodeBitmap("playlist_picker_tile_1")
        val tileLeftBorder = Color(tileBitmap.getPixel(1.coerceAtMost(tileBitmap.width - 1), tileBitmap.height / 2))
        val tileRightBorder = Color(tileBitmap.getPixel((tileBitmap.width - 2).coerceAtLeast(0), tileBitmap.height / 2))
        val tileBorderDiff = colorDistance(tileLeftBorder, tileRightBorder)
        assertTrue(
            "Normal playlist tile must use themed gradient accent border, not neutral white glass (isDark=${themeColors.isDark}, left=$tileLeftBorder, right=$tileRightBorder, diff=$tileBorderDiff)",
            tileBorderDiff > 0.06f
        )
    }

    @Test
    fun normalAddToPlaylistDialogDrawsGradientOutlineInDarkTheme() {
        val accentTheme = DarkAppColors.copy(
            primaryAccent = Color(0xFFFF4D6D),
            secondaryAccent = Color(0xFF6C63FF)
        )
        assertHasAccentBorder(accentTheme)
    }

    @Test
    fun normalAddToPlaylistDialogDrawsGradientOutlineInLightTheme() {
        val accentTheme = LightAppColors.copy(
            primaryAccent = Color(0xFF0066FF),
            secondaryAccent = Color(0xFF00B894)
        )
        assertHasAccentBorder(accentTheme)
    }

    @Test
    fun playerAddToPlaylistDialogPreservesLiquidGlassSurface() {
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF2B6F8E.toInt()) }
        val artwork = PlayerPopupArtwork(bmp.asImageBitmap(), needsForegroundContrast = false)
        compose.setContent {
            MyApplicationTheme(darkTheme = true) {
                CompositionLocalProvider(
                    LocalAppColors provides DarkAppColors,
                    LocalDynamicGlassEnabled provides true,
                    LocalPlayerPopupArtwork provides artwork,
                    LocalPlayerPopupBackdrop provides null,
                    LocalVisualEffectsActive provides false,
                    LocalArtworkRequestsActive provides false
                ) {
                    AddToPlaylistDialog(
                        track = track,
                        playlists = playlists,
                        onPlaylistSelected = {},
                        onCreateNewPlaylist = {},
                        onDismiss = {},
                        fromPlayer = true
                    )
                }
            }
        }
        compose.waitForIdle()
        val captured = captureNodeBitmap("add_to_playlist_popup")
        val marginPixel = Color(captured.getPixel(8.coerceAtMost(captured.width - 1), captured.height / 2))
        assertFalse("Player AddToPlaylistDialog must remain glass, not solid black: $marginPixel",
            marginPixel.red < 0.05f && marginPixel.green < 0.05f && marginPixel.blue < 0.05f)
        assertTrue("Player AddToPlaylistDialog must preserve artwork liquid-glass tint: $marginPixel",
            marginPixel.blue > marginPixel.red)
    }
}
