package com.example

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.example.data.model.LyricLine
import com.example.data.model.TrackLyrics
import com.example.ui.components.SyncedLyricsView
import com.example.ui.components.lyricRowVisualState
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h800dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LyricsLineTransitionTest {
    @get:Rule val compose = createComposeRule()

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
        var capturedLayout: TextLayoutResult? = null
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
                            currentPositionMs = 5_000L,
                            isPlaying = false,
                            onSeekTo = {}
                        )
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(600L)
        compose.waitForIdle()
        val node = compose.onNodeWithText(sampleLine).assertIsDisplayed().fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult]
            .action?.invoke(results)
        capturedLayout = results.firstOrNull()
        assertTrue("Expected non-null TextLayoutResult for active lyric line", capturedLayout != null)
        val layout = capturedLayout!!
        val visualLines = (0 until layout.lineCount).map { row ->
            sampleLine.substring(layout.getLineStart(row), layout.getLineEnd(row)).trim()
        }
        assertTrue(
            "Expected natural wrapping in <=3 lines on 411dp portrait width, got ${layout.lineCount}: $visualLines (width=${layout.size.width})",
            layout.lineCount <= 3
        )
        assertTrue(
            "Expected 'chalda' and 'champagne' on the same visual line, got $visualLines",
            visualLines.any { it.contains("chalda") && it.contains("champagne") }
        )
    }

    @Test
    fun compactPortraitWidthReclaimsDoubleHorizontalPadding() {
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
        val node = compose.onNodeWithText(sampleLine).assertIsDisplayed().fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult]
            .action?.invoke(results)
        val widthPx = results.first().size.width
        val minExpectedPx = with(compose.density) { 295.dp.toPx() }
        assertTrue("Expected reclaimed width >= 295dp on 360dp screen (no double padding), got ${widthPx}px", widthPx >= minExpectedPx)
    }
}
