package com.example

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.data.model.LyricLine
import com.example.data.model.TrackLyrics
import com.example.ui.components.SyncedLyricsView
import com.example.ui.components.estimateScrollDistanceToTarget
import com.example.ui.components.isRtlLyricLine
import com.example.ui.components.lyricRowVisualState
import com.example.ui.components.lyricsRowTransformOrigin
import com.example.ui.components.resolveLyricsFontMetrics
import com.example.ui.theme.AppFontStyle
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.LocalAppFontStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricsLineTransitionTest {
    @get:Rule val compose = createComposeRule()

    private fun layoutOf(text: String): TextLayoutResult {
        val node = compose.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    private fun visualLinesOf(text: String, layout: TextLayoutResult): List<String> =
        (0 until layout.lineCount).map { row ->
            text.substring(layout.getLineStart(row), layout.getLineEnd(row)).trim()
        }

    @Test
    fun visualStateHierarchySubduesPastAndUpcomingLinesByDistance() {
        val active = lyricRowVisualState(index = 4, activeLineIndex = 4, isSynced = true, highContrast = false)
        val past1 = lyricRowVisualState(index = 3, activeLineIndex = 4, isSynced = true, highContrast = false)
        val past2 = lyricRowVisualState(index = 2, activeLineIndex = 4, isSynced = true, highContrast = false)
        val past3 = lyricRowVisualState(index = 1, activeLineIndex = 4, isSynced = true, highContrast = false)
        val next1 = lyricRowVisualState(index = 5, activeLineIndex = 4, isSynced = true, highContrast = false)
        val next2 = lyricRowVisualState(index = 6, activeLineIndex = 4, isSynced = true, highContrast = false)
        val next3 = lyricRowVisualState(index = 7, activeLineIndex = 4, isSynced = true, highContrast = false)

        assertTrue(active.isActive)
        assertEquals(1f, active.alpha, 0.001f)
        assertEquals(0f, active.blurRadius, 0.001f)
        assertTrue(active.scale > next1.scale)

        assertTrue(past1.isPast)
        assertTrue(past1.alpha > past2.alpha && past2.alpha > past3.alpha)
        assertTrue(past1.scale >= past2.scale)
        assertTrue(past1.blurRadius < past2.blurRadius)

        assertFalse(next1.isPast)
        assertTrue(next1.alpha > next2.alpha && next2.alpha > next3.alpha)
        assertTrue(next1.scale > next2.scale && next2.scale > next3.scale)
        assertTrue(next1.blurRadius < next2.blurRadius && next2.blurRadius < next3.blurRadius)
    }

    @Test
    fun visualStateRespectsUnsyncedIntroAndHighContrast() {
        val unsynced = lyricRowVisualState(index = 2, activeLineIndex = -1, isSynced = false, highContrast = false)
        assertEquals(1f, unsynced.alpha, 0.001f)
        assertEquals(1f, unsynced.scale, 0.001f)
        assertEquals(0f, unsynced.blurRadius, 0.001f)

        val intro0 = lyricRowVisualState(index = 0, activeLineIndex = -1, isSynced = true, highContrast = false)
        val intro1 = lyricRowVisualState(index = 1, activeLineIndex = -1, isSynced = true, highContrast = false)
        assertEquals(1f, intro0.alpha, 0.001f)
        assertTrue(intro1.alpha in 0.7f..0.9f)

        val hcPast = lyricRowVisualState(index = 1, activeLineIndex = 4, isSynced = true, highContrast = true)
        val hcNext = lyricRowVisualState(index = 7, activeLineIndex = 4, isSynced = true, highContrast = true)
        assertEquals(0f, hcPast.blurRadius, 0.001f)
        assertEquals(0f, hcNext.blurRadius, 0.001f)
        assertTrue(hcPast.alpha >= 0.58f)
        assertTrue(hcNext.alpha >= 0.72f)
    }

    @Test
    fun fontMetricsApplyOpticalScaleAndCompactIntraLineHeight() {
        val system = resolveLyricsFontMetrics(32, AppFontStyle.SYSTEM)
        val poppins = resolveLyricsFontMetrics(32, AppFontStyle.POPPINS)
        val montserrat = resolveLyricsFontMetrics(32, AppFontStyle.MONTSERRAT)

        assertEquals(32f, system.fontSizeSp, 0.01f)
        assertEquals(32f * 1.24f, system.lineHeightSp, 0.05f)
        assertTrue("Wide geometric font must optically scale down", poppins.fontSizeSp < system.fontSizeSp)
        assertTrue("Montserrat must optically scale down", montserrat.fontSizeSp < system.fontSizeSp)
        assertTrue("Line height stays compact (<42sp at 32sp)", poppins.lineHeightSp < 42f)
    }

    @Test
    fun rtlDetectionAndTransformOriginAnchorToReadingEdge() {
        assertFalse(isRtlLyricLine("Kholi ace pool te", LayoutDirection.Ltr))
        assertTrue(isRtlLyricLine("مرحبا بالعالم", LayoutDirection.Ltr))
        assertTrue(isRtlLyricLine("שלום עולם", LayoutDirection.Ltr))
        assertTrue(isRtlLyricLine("12345", LayoutDirection.Rtl))
        assertFalse(isRtlLyricLine("12345", LayoutDirection.Ltr))

        assertEquals(0f, lyricsRowTransformOrigin(isRtl = false).pivotFractionX, 0.001f)
        assertEquals(1f, lyricsRowTransformOrigin(isRtl = true).pivotFractionX, 0.001f)
        assertEquals(0.5f, lyricsRowTransformOrigin(isRtl = false).pivotFractionY, 0.001f)
        assertEquals(0.5f, lyricsRowTransformOrigin(isRtl = true).pivotFractionY, 0.001f)
    }

    @Test
    fun estimateScrollDistanceHandlesForwardBackwardAndKnownHeights() {
        val forward = estimateScrollDistanceToTarget(
            targetIndex = 10,
            targetHeightPx = 100f,
            viewportCenterPx = 400f,
            spacingPx = 60f,
            anchorIndex = 6,
            anchorOffsetPx = 960f,
            anchorSizePx = 100f,
            knownHeights = mapOf(7 to 120, 8 to 100, 9 to 100),
            averageItemSizePx = 100f
        )
        // anchor end = 1060; + (60+120) + (60+100) + (60+100) + (60+50) = 1670; - 400 = 1270
        assertEquals(1270f, forward, 0.5f)

        val backward = estimateScrollDistanceToTarget(
            targetIndex = 2,
            targetHeightPx = 100f,
            viewportCenterPx = 400f,
            spacingPx = 60f,
            anchorIndex = 5,
            anchorOffsetPx = 200f,
            anchorSizePx = 100f,
            knownHeights = emptyMap(),
            averageItemSizePx = 100f
        )
        // target center = 200 - 160 - 160 - 60 - 50 = -230; - 400 = -630
        assertEquals(-630f, backward, 0.5f)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port")
    fun playbackAdvancingSmoothlyRecentersWithoutSnapping() {
        val lyrics = TrackLyrics(
            trackId = "playback-motion",
            title = "Motion Track",
            artist = "Artist",
            isSynced = true,
            lines = List(28) { idx -> LyricLine(idx * 4_000L, "Lyric entry number $idx", 3_500L) }
        )
        val positionMs = mutableLongStateOf(4_500L) // active index = 1
        var isPlaying by mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                    Box(Modifier.size(411.dp, 800.dp)) {
                        SyncedLyricsView(
                            lyrics = lyrics,
                            currentPositionMs = positionMs.longValue,
                            isPlaying = isPlaying,
                            currentPositionProvider = { positionMs.longValue },
                            onSeekTo = {}
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(300L)
        compose.waitForIdle()
        val viewportCenterY = compose.onNodeWithTag("synced_lyrics_view").fetchSemanticsNode().boundsInRoot.center.y
        val initialLine1Y = compose.onNodeWithText("Lyric entry number 1").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center.y
        assertEquals(viewportCenterY, initialLine1Y, with(compose.density) { 4.dp.toPx() })

        // Advance playback to line 2 and verify smooth intermediate frame motion (not an instant snap).
        compose.runOnIdle { positionMs.longValue = 8_500L }
        compose.mainClock.advanceTimeBy(180L)
        compose.waitForIdle()
        val midLine2Y = compose.onNodeWithText("Lyric entry number 2").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center.y
        assertTrue("Line 2 should still be gliding toward center at 180ms (mid=$midLine2Y, center=$viewportCenterY)", midLine2Y > viewportCenterY + 2f)

        // Advance past recenter & fade durations and confirm settled center.
        compose.mainClock.advanceTimeBy(1_000L)
        compose.waitForIdle()
        val settledLine2Y = compose.onNodeWithText("Lyric entry number 2").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center.y
        assertEquals(viewportCenterY, settledLine2Y, with(compose.density) { 4.dp.toPx() })

        // Pause and resume retains the active centered line.
        compose.runOnIdle { isPlaying = false }
        compose.mainClock.advanceTimeBy(400L)
        compose.waitForIdle()
        assertEquals(viewportCenterY, compose.onNodeWithText("Lyric entry number 2").fetchSemanticsNode().boundsInRoot.center.y, with(compose.density) { 4.dp.toPx() })
        compose.runOnIdle { isPlaying = true }
        compose.mainClock.advanceTimeBy(400L)
        compose.waitForIdle()
        assertEquals(viewportCenterY, compose.onNodeWithText("Lyric entry number 2").fetchSemanticsNode().boundsInRoot.center.y, with(compose.density) { 4.dp.toPx() })
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port")
    fun rapidLineChangesAndDistantForwardBackwardSeeksScrollContinuously() {
        val lyrics = TrackLyrics(
            trackId = "distant-seek",
            title = "Long Song",
            artist = "Artist",
            isSynced = true,
            lines = List(30) { idx -> LyricLine(idx * 4_000L, "Long song line $idx", 3_500L) }
        )
        val positionMs = mutableLongStateOf(8_500L) // line 2
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                    Box(Modifier.size(411.dp, 800.dp)) {
                        SyncedLyricsView(
                            lyrics = lyrics,
                            currentPositionMs = positionMs.longValue,
                            isPlaying = true,
                            currentPositionProvider = { positionMs.longValue },
                            onSeekTo = {}
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(300L)
        compose.waitForIdle()
        val viewportCenterY = compose.onNodeWithTag("synced_lyrics_view").fetchSemanticsNode().boundsInRoot.center.y

        // Rapid consecutive line changes: line 2 -> line 3 -> line 4 quickly.
        compose.runOnIdle { positionMs.longValue = 12_500L }
        compose.mainClock.advanceTimeBy(120L)
        compose.runOnIdle { positionMs.longValue = 16_500L }
        compose.mainClock.advanceTimeBy(1_200L)
        compose.waitForIdle()
        assertEquals(viewportCenterY, compose.onNodeWithText("Long song line 4").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center.y, with(compose.density) { 5.dp.toPx() })

        // Distant forward seek: line 4 -> line 22 must NOT immediately snap to line 22 on the first frame.
        compose.runOnIdle { positionMs.longValue = 88_500L }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val earlyMatches = compose.onAllNodesWithText("Long song line 22").fetchSemanticsNodes()
        assertTrue("Distant forward seek should not teleport straight to target on frame 1", earlyMatches.isEmpty())

        compose.mainClock.advanceTimeBy(1_500L)
        compose.waitForIdle()
        val settledForwardY = compose.onNodeWithText("Long song line 22").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center.y
        assertEquals(viewportCenterY, settledForwardY, with(compose.density) { 5.dp.toPx() })

        // Distant backward seek: line 22 -> line 1 must smoothly glide and settle centered on line 1.
        compose.runOnIdle { positionMs.longValue = 4_500L }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        val earlyBackMatches = compose.onAllNodesWithText("Long song line 1").fetchSemanticsNodes()
        assertTrue("Distant backward seek should not teleport straight to target on frame 1", earlyBackMatches.isEmpty())

        compose.mainClock.advanceTimeBy(1_500L)
        compose.waitForIdle()
        val settledBackY = compose.onNodeWithText("Long song line 1").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.center.y
        assertEquals(viewportCenterY, settledBackY, with(compose.density) { 5.dp.toPx() })
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port")
    fun longEntryWrapsNaturallyWithinPortraitContainerWithoutDoublePadding() {
        val sampleLine = "Kholi ace pool te chalda champagne shower jaane"
        val lyrics = TrackLyrics(
            trackId = "wrap-check",
            title = "On Top",
            artist = "Sample Artist",
            isSynced = true,
            lines = listOf(
                LyricLine(0L, "Suneya nakhra tera edda ae jivein sour candy", 4_000L),
                LyricLine(4_000L, sampleLine, 4_000L),
                LyricLine(8_000L, "Body te LV", 3_000L)
            )
        )
        val positionMs = mutableLongStateOf(5_000L)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalAppColors provides DarkAppColors,
                    LocalAppFontStyle provides AppFontStyle.POPPINS
                ) {
                    Box(Modifier.size(411.dp, 891.dp).padding(horizontal = 24.dp).testTag("lyrics_host")) {
                        SyncedLyricsView(
                            lyrics = lyrics,
                            currentPositionMs = positionMs.longValue,
                            isPlaying = false,
                            currentPositionProvider = { positionMs.longValue },
                            onSeekTo = {}
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(600L)
        compose.waitForIdle()
        val activeLayout = layoutOf(sampleLine)
        val visualLines = visualLinesOf(sampleLine, activeLayout)
        assertTrue(
            "Expected natural wrapping in <=3 lines on 411dp portrait width, got ${activeLayout.lineCount}: $visualLines",
            activeLayout.lineCount <= 3
        )
        assertTrue(
            "Expected 'chalda' and 'champagne' on the same visual line, got $visualLines",
            visualLines.any { it.contains("chalda") && it.contains("champagne") }
        )
        assertEquals(
            "Original word order must be preserved",
            sampleLine.split(" "),
            visualLines.joinToString(" ").split(Regex("\\s+"))
        )

        // Switching the line from active to inactive must NOT reflow wrapped text.
        compose.runOnIdle { positionMs.longValue = 9_000L }
        compose.mainClock.advanceTimeBy(700L)
        compose.waitForIdle()
        val inactiveLayout = layoutOf(sampleLine)
        assertEquals(activeLayout.lineCount, inactiveLayout.lineCount)
        assertEquals(activeLayout.size.width, inactiveLayout.size.width)
    }

    @Test
    fun compactPortraitWidthReclaimsDoubleHorizontalPaddingAndPreservesOrder() {
        val sampleLine = "Kholi ace pool te chalda champagne shower jaane"
        val lyrics = TrackLyrics(
            trackId = "compact-width-check",
            title = "On Top",
            artist = "Sample Artist",
            isSynced = true,
            lines = listOf(LyricLine(0L, sampleLine, 4_000L))
        )
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalAppColors provides DarkAppColors,
                    LocalAppFontStyle provides AppFontStyle.POPPINS
                ) {
                    Box(Modifier.size(360.dp, 640.dp).padding(horizontal = 24.dp)) {
                        SyncedLyricsView(
                            lyrics = lyrics,
                            currentPositionMs = 1_000L,
                            isPlaying = false,
                            onSeekTo = {}
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(600L)
        compose.waitForIdle()
        val layout = layoutOf(sampleLine)
        val visualLines = visualLinesOf(sampleLine, layout)
        val minExpectedPx = with(compose.density) { 295.dp.toPx() }
        assertTrue("Expected reclaimed width >= 295dp on 360dp screen (no double padding), got ${layout.size.width}px", layout.size.width >= minExpectedPx)
        assertFalse("No empty wrapped lines allowed", visualLines.any { it.isBlank() })
        assertEquals(sampleLine.split(" "), visualLines.joinToString(" ").split(Regex("\\s+")))
    }

    @Test
    @Config(qualifiers = "w480dp-h960dp-port")
    fun largePortraitWithIncreasedFontScaleWrapsCleanlyWithoutClipping() {
        val sampleLine = "Kholi ace pool te chalda champagne shower jaane"
        val lyrics = TrackLyrics(
            trackId = "large-font-check",
            title = "On Top",
            artist = "Sample Artist",
            isSynced = true,
            lines = listOf(LyricLine(0L, sampleLine, 4_000L))
        )
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalAppColors provides DarkAppColors,
                    LocalAppFontStyle provides AppFontStyle.POPPINS,
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f)
                ) {
                    Box(Modifier.size(480.dp, 960.dp).padding(horizontal = 24.dp)) {
                        SyncedLyricsView(
                            lyrics = lyrics,
                            currentPositionMs = 1_000L,
                            isPlaying = false,
                            onSeekTo = {}
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(600L)
        compose.waitForIdle()
        val layout = layoutOf(sampleLine)
        val visualLines = visualLinesOf(sampleLine, layout)
        assertEquals(sampleLine.split(" "), visualLines.joinToString(" ").split(Regex("\\s+")))
        assertFalse("Increased font scale should not clip horizontally", layout.didOverflowWidth)
        assertTrue("Wrapped line height should remain consistent", layout.lineCount >= 2 && layout.size.height > 0)
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-port")
    fun rtlArabicAndHebrewLinesAlignToRightReadingEdgeWithoutOverflow() {
        val arabic = "مرحبا بالعالم الجميل اليوم"
        val hebrew = "שלום עולם יפה מאוד היום"
        val lyrics = TrackLyrics(
            trackId = "rtl-check",
            title = "RTL Song",
            artist = "Artist",
            isSynced = true,
            lines = listOf(
                LyricLine(0L, arabic, 4_000L),
                LyricLine(4_000L, hebrew, 4_000L)
            )
        )
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalAppColors provides DarkAppColors,
                    LocalLayoutDirection provides LayoutDirection.Rtl
                ) {
                    Box(Modifier.size(411.dp, 800.dp).padding(horizontal = 24.dp)) {
                        SyncedLyricsView(
                            lyrics = lyrics,
                            currentPositionMs = 1_000L,
                            isPlaying = false,
                            onSeekTo = {}
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(600L)
        compose.waitForIdle()
        val arLayout = layoutOf(arabic)
        val heLayout = layoutOf(hebrew)
        assertFalse(arLayout.didOverflowWidth)
        assertFalse(heLayout.didOverflowWidth)
        // Right-aligned text keeps its right edge flush against the container width.
        assertTrue(
            "Arabic line should align to right edge (right=${arLayout.getLineRight(0)}, width=${arLayout.size.width})",
            abs(arLayout.size.width - arLayout.getLineRight(0)) < 12f
        )
        assertTrue(
            "Hebrew line should align to right edge (right=${heLayout.getLineRight(0)}, width=${heLayout.size.width})",
            abs(heLayout.size.width - heLayout.getLineRight(0)) < 12f
        )
    }
}
