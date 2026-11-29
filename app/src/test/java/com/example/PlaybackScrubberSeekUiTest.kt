package com.example

import android.app.Application
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.OtherSettingsPreferences
import com.example.data.model.MusicTrack
import com.example.playback.PlayerUiState
import com.example.ui.components.ExpandedPlayerScreen
import com.example.ui.components.LocalDynamicGlassEnabled
import com.example.ui.components.WavyScrubberBar
import com.example.ui.util.LocalArtworkRequestsActive
import com.example.util.ProvideAppHaptics
import com.github.takahirom.roborazzi.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaybackScrubberSeekUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun playerGesturesUseTheCurrentHapticPreference() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val initialSetting = OtherSettingsPreferences.isHapticsEnabled(context)
        val vibrations = mutableListOf<HapticFeedbackType>()
        val platform = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                vibrations += hapticFeedbackType
            }
        }
        val track = MusicTrack("haptics", "Haptics test", "Artist", "Album", 35_000L, "", "")
        try {
            OtherSettingsPreferences.setHapticsEnabled(context, false)
            compose.setContent { MaterialTheme {
                CompositionLocalProvider(LocalHapticFeedback provides platform, LocalArtworkRequestsActive provides false,
                    LocalDynamicGlassEnabled provides false) {
                    ProvideAppHaptics {
                        ExpandedPlayerScreen(PlayerUiState(currentTrack = track), {}, {}, {}, {}, {}, {}, {}, {}, {},
                            onAddToPlaylist = {})
                    }
                }
            } }
            val playPause = compose.onNodeWithTag("expanded_player_play_pause")
            val seek = compose.onNodeWithTag("player_scrub_slider", useUnmergedTree = true)
            fun useControls() {
                playPause.performClick()
                seek.performTouchInput { click() }
            }
            useControls()
            compose.runOnIdle {
                assertTrue(vibrations.isEmpty())
                OtherSettingsPreferences.setHapticsEnabled(context, true)
            }
            useControls()
            compose.runOnIdle {
                assertEquals(listOf(HapticFeedbackType.LongPress, HapticFeedbackType.TextHandleMove), vibrations)
                OtherSettingsPreferences.setHapticsEnabled(context, false)
            }
            useControls()
            compose.runOnIdle { assertEquals(2, vibrations.size) }
        } finally {
            OtherSettingsPreferences.setHapticsEnabled(context, initialSetting)
        }
    }

    @Test fun rapidTapsOnlyChangeTracksInPortrait() = verifyTransportTaps()

    @Test @Config(qualifiers = "w891dp-h411dp-land")
    fun rapidTapsOnlyChangeTracksInLandscape() = verifyTransportTaps()

    private fun verifyTransportTaps() {
        val track = MusicTrack("skip", "Skip test", "Artist", "Album", 35_000L, "", "")
        var nextTracks = 0
        var previousTracks = 0
        val seeks = mutableListOf<Long>()
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalArtworkRequestsActive provides false, LocalDynamicGlassEnabled provides false) {
                ExpandedPlayerScreen(PlayerUiState(currentTrack = track), onMinimize = {}, onPlayPause = {},
                    onSeekTo = { seeks += it }, onSkipNext = { nextTracks++ },
                    onSkipPrevious = { previousTracks++ }, onToggleShuffle = {}, onToggleRepeat = {},
                    onToggleFavorite = {}, onOpenQueue = {}, onAddToPlaylist = {},
                    currentPositionProvider = { 15_000L })
            }
        } }
        val next = compose.onNodeWithTag("expanded_player_next")
        val previous = compose.onNodeWithTag("expanded_player_previous")
        next.performTouchInput { doubleClick(delayMillis = 80L) }
        compose.runOnIdle {
            assertEquals(2, nextTracks)
            assertEquals(0, previousTracks)
        }
        previous.performTouchInput { doubleClick(delayMillis = 80L) }
        next.performTouchInput { click() }
        previous.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(3, nextTracks)
            assertEquals(3, previousTracks)
            assertTrue(seeks.isEmpty())
        }
    }

    @Test fun audioQualityPillStaysCenteredAsElapsedTimeGetsWider() {
        val track = MusicTrack("timer", "Timer test", "Artist", "Album", 720_000L, "", "")
        val elapsed = MutableStateFlow(539_000L)
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalArtworkRequestsActive provides false, LocalDynamicGlassEnabled provides false) {
                ExpandedPlayerScreen(PlayerUiState(currentTrack = track), {}, {}, {}, {}, {}, {}, {}, {}, {},
                    onAddToPlaylist = {}, playbackPositionFlow = elapsed, currentPositionProvider = { elapsed.value })
            }
        } }
        val pill = compose.onNode(hasClickAction() and hasText("Resolving audio"))
        val timeline = compose.onNodeWithTag("player_timeline_section", useUnmergedTree = true)
        compose.onNodeWithText("8:59").assertExists()
        val center = pill.fetchSemanticsNode().boundsInRoot.center.x
        assertEquals(timeline.fetchSemanticsNode().boundsInRoot.center.x, center, 1f)
        compose.runOnIdle { elapsed.value = 600_000L }
        compose.onNodeWithText("10:00").assertExists()
        assertEquals(center, pill.fetchSemanticsNode().boundsInRoot.center.x, 1f)
    }

    @OptIn(ExperimentalRoborazziApi::class)
    @Test fun bothEndpointsKeepTheWholeThumbAndRoundTrackCapsInsideTheCanvas() {
        var progress by mutableFloatStateOf(0f)
        val seeks = mutableListOf<Float>()
        compose.setContent { MaterialTheme {
            WavyScrubberBar({ progress }, false, {}, {}, seeks::add, isDark = true,
                modifier = Modifier.width(300.dp).background(Color.Black))
        } }
        val scrubber = compose.onNodeWithTag("wavy_scrubber_bar")
        for (fraction in listOf(0f, 1f)) {
            compose.runOnIdle { progress = fraction }
            val file = java.io.File.createTempFile("scrubber-endpoint-", ".png")
            try {
                scrubber.captureRoboImage(file.absolutePath, roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
                val image = javax.imageio.ImageIO.read(file)
                var left = image.width
                var right = -1
                var bright = 0
                for (y in 0 until image.height) for (x in 0 until image.width) {
                    val pixel = image.getRGB(x, y)
                    val ink = ((pixel ushr 16) and 255) * ((pixel ushr 24) and 255) / 255
                    if (ink > 5) { left = minOf(left, x); right = maxOf(right, x) }
                    if (ink > 230) bright++
                }
                assertTrue("The thumb is visible even at zero progress", bright > 30)
                assertTrue("The left cap/halo must not be cut off", left > 1)
                assertTrue("The right cap/halo must not be cut off", right < image.width - 2)
                if (fraction == 1f) {
                    val strokeRows = (0 until image.height).filter { y ->
                        ((image.getRGB(image.width / 2, y) ushr 16) and 255) > 127
                    }
                    val (stroke, lift) = with(compose.density) { 6.075.dp.toPx() to 3.5375.dp.toPx() }
                    assertEquals(stroke, strokeRows.size.toFloat(), 1f)
                    assertEquals(image.height / 2f - lift, strokeRows.average().toFloat() + .5f, 1f)
                }
            } finally { file.delete() }
        }
        scrubber.performTouchInput { click(Offset(0f, centerY)) }
        scrubber.performTouchInput { click(Offset(width.toFloat(), centerY)) }
        compose.runOnIdle { assertEquals(listOf(0f, 1f), seeks) }
    }

    @Test fun tapAndDragUseTheLoadedDurationAndNewTrackCallbacksWithoutRecreatingTheScrubber() {
        var duration by mutableLongStateOf(0L)
        var track by mutableStateOf("first")
        val seeks = mutableListOf<Pair<String, Long>>()
        val started = mutableListOf<String>()
        val moved = mutableListOf<String>()
        compose.setContent { MaterialTheme {
            val loadedDuration = duration
            val currentTrack = track
            WavyScrubberBar({ 0f }, false, onSeekStarted = { started.add(currentTrack) },
                onSeekProgress = { moved.add(currentTrack) }, onSeekFinished = { fraction -> seeks.add(currentTrack to (fraction * loadedDuration).toLong()) },
                isDark = true, modifier = Modifier.width(300.dp))
        } }
        compose.runOnIdle { duration = 180_000L }
        val scrubber = compose.onNodeWithTag("wavy_scrubber_bar")
        scrubber.performTouchInput { click(Offset(width * .5f, centerY)) }
        compose.runOnIdle {
            assertEquals("first", seeks.single().first)
            assertTrue("Loaded duration must replace zero-duration callbacks", seeks.single().second in 89_500..90_500)
            track = "second"; duration = 240_000L
        }
        val inset = with(compose.density) { 16.dp.toPx() }
        scrubber.performTouchInput { swipe(Offset(inset + (width - inset * 2) * .2f, centerY),
            Offset(inset + (width - inset * 2) * .75f, centerY), 400L) }
        compose.runOnIdle {
            assertEquals("second", seeks.last().first)
            assertTrue(seeks.last().second in 179_000..181_000)
            assertEquals("second", started.last())
            assertEquals("second", moved.last())
        }
    }

    @Test fun cancellingEitherAPressOrADragDiscardsThePreviewWithoutSeeking() {
        var cancelled = 0
        val seeks = mutableListOf<Float>()
        compose.setContent { MaterialTheme {
            WavyScrubberBar({ 0f }, false, {}, {}, seeks::add, isDark = true,
                modifier = Modifier.width(300.dp), onSeekCancelled = { cancelled++ })
        } }
        val scrubber = compose.onNodeWithTag("wavy_scrubber_bar")
        scrubber.performTouchInput { down(center); cancel() }
        compose.runOnIdle { assertEquals(1, cancelled) }
        scrubber.performTouchInput {
            down(center)
            moveBy(Offset(50f, 0f))
            cancel()
        }
        compose.runOnIdle {
            assertEquals(2, cancelled)
            assertTrue(seeks.isEmpty())
        }
    }

    @Test fun releasingAnOldDragCannotSeekTheNextTrack() {
        var track by mutableStateOf("first")
        val seeks = mutableListOf<String>()
        compose.setContent { MaterialTheme {
            val currentTrack = track
            WavyScrubberBar({ 0f }, false, {}, {}, { seeks += currentTrack }, isDark = true,
                modifier = Modifier.width(300.dp), gestureKey = currentTrack)
        } }
        val scrubber = compose.onNodeWithTag("wavy_scrubber_bar")
        scrubber.performTouchInput { down(center); moveBy(Offset(50f, 0f)) }
        compose.runOnIdle { track = "second" }
        compose.waitForIdle()
        scrubber.performTouchInput { up() }
        compose.runOnIdle { assertTrue(seeks.isEmpty()) }

        scrubber.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(listOf("second"), seeks) }
    }

    @Test fun waveFramesMoveTheThumbBetweenPositionPublications() {
        val position = java.util.concurrent.atomic.AtomicReference(.25f)
        compose.mainClock.autoAdvance = false
        compose.setContent { MaterialTheme {
            WavyScrubberBar(position::get, true, {}, {}, {}, isDark = true,
                modifier = Modifier.width(300.dp).background(Color.Black))
        } }
        compose.mainClock.advanceTimeBy(300)
        val before = captureScrubber()
        position.set(.65f)
        compose.mainClock.advanceTimeByFrame()
        val after = captureScrubber()
        fun thumbEdge(image: java.awt.image.BufferedImage): Int {
            val y = image.height / 2
            return (image.width - 1 downTo 0).first { (image.getRGB(it, y) and 0xff) >= 240 }
        }
        assertTrue("A wave frame should repaint the thumb without a new Compose position value",
            thumbEdge(after) - thumbEdge(before) > before.width * .30f)
        val waveTops = (before.width / 8..before.width / 5).map { x ->
            (0 until before.height).first { y -> (before.getRGB(x, y) and 0xff) >= 240 }
        }
        assertTrue("The active stroke should still follow a wave during playback", waveTops.distinct().size > 1)
    }

    @Test fun albumColorTintsThePlayedStrokeAndAddsAGlowNearItsTip() {
        var coverColor by mutableStateOf(Color(0xffbc2830))
        compose.setContent { MaterialTheme {
            WavyScrubberBar({ .65f }, false, {}, {}, {}, isDark = true, artworkColor = coverColor,
                modifier = Modifier.width(300.dp).background(Color.Black))
        } }
        val redImage = captureScrubber()
        compose.runOnIdle { coverColor = Color(0xff9e38b6) }
        val purpleImage = captureScrubber()
        val center = (redImage.height / 2f - with(compose.density) { 3.5375.dp.toPx() }).toInt()
        fun blue(image: java.awt.image.BufferedImage, x: Int, y: Int) = image.getRGB(x, y) and 0xff
        fun red(image: java.awt.image.BufferedImage, x: Int, y: Int) = (image.getRGB(x, y) ushr 16) and 0xff
        val x = redImage.width / 4
        assertTrue(red(redImage, x, center) > blue(redImage, x, center) + 35)
        assertTrue(blue(purpleImage, x, center) > blue(redImage, x, center) + 20)
        val inset = with(compose.density) { 16.dp.toPx() }
        val tip = (inset + (redImage.width - 2 * inset) * .65f).toInt()
        val glowRow = center - with(compose.density) { 8.dp.toPx() }.toInt()
        assertTrue("The glow should be visible beyond the solid stroke", red(redImage, tip, glowRow) > 15)
        val unplayed = redImage.width * 4 / 5
        assertEquals("The glow should not tint the unplayed portion", red(redImage, unplayed, center), blue(redImage, unplayed, center))

        // Tip center must be a brighter glowing glossy highlight with NO round black dot.
        val thumbCenterY = (redImage.height / 2f - with(compose.density) { 2.75.dp.toPx() }).toInt()
        val tipRed = red(redImage, tip, thumbCenterY)
        val tipGreen = (redImage.getRGB(tip, thumbCenterY) ushr 8) and 0xff
        val tipBlue = blue(redImage, tip, thumbCenterY)
        assertTrue("Tip center must be bright with no black dot (r=$tipRed, g=$tipGreen, b=$tipBlue)",
            tipRed > 220 && tipGreen > 170 && tipBlue > 170)
        assertTrue("Tip should be brighter than the mid-track played stroke",
            tipRed + tipGreen + tipBlue > red(redImage, x, center) + ((redImage.getRGB(x, center) ushr 8) and 0xff) + blue(redImage, x, center) + 80)
    }

    @Test fun neutralScrubberTipIsBrightAndGlossyWithoutABlackCenterDot() {
        compose.setContent { MaterialTheme {
            WavyScrubberBar({ .50f }, false, {}, {}, {}, isDark = true, artworkColor = null,
                modifier = Modifier.width(300.dp).background(Color.Black))
        } }
        val image = captureScrubber()
        val inset = with(compose.density) { 16.dp.toPx() }
        val tip = (inset + (image.width - 2 * inset) * .50f).toInt()
        val thumbCenterY = (image.height / 2f - with(compose.density) { 2.75.dp.toPx() }).toInt()
        val rgb = image.getRGB(tip, thumbCenterY)
        val r = (rgb ushr 16) and 0xff
        val g = (rgb ushr 8) and 0xff
        val b = rgb and 0xff
        assertTrue("Neutral tip center must not render a dark dot (r=$r, g=$g, b=$b)",
            r > 235 && g > 235 && b > 235)
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun captureScrubber(): java.awt.image.BufferedImage {
        val file = java.io.File.createTempFile("player-scrubber-", ".png")
        try {
            compose.onNodeWithTag("wavy_scrubber_bar").captureRoboImage(file.absolutePath,
                roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
            return javax.imageio.ImageIO.read(file)
        } finally { file.delete() }
    }
}
