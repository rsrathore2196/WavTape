package com.example

import android.app.Application
import android.content.Context
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppThemeMode
import com.example.data.local.ThemePresets
import com.example.playback.AudioEffectsState
import com.example.ui.components.*
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.settings.SettingsCategory
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.applyAlbumArtAccent
import com.example.ui.theme.resolveAppThemeColors
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import javax.imageio.ImageIO

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h850dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsScrollingUiTest {
    @get:Rule val compose = createComposeRule()

    private fun showSettings(colors: () -> AppThemeColors = { DarkAppColors.copy(dynamicGlassEnabled = false) }) {
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalAppColors provides colors(),
                LocalDynamicGlassEnabled provides false, LocalVisualEffectsActive provides false) {
                val pager = rememberPagerState(pageCount = { 3 })
                val transition = updateTransition(3, label = "settings_scroll_test")
                Box(Modifier.fillMaxSize()) {
                    // Exercise real Settings touch input above the retained feed's input blocker.
                    RetainedPrimaryTabHost(pager, transition, covered = false, inputBlocked = true) { Text("Feed $it") }
                    SettingsNavigationOverlay(transition) {
                        SettingsScreen(AudioEffectsState(), true, AppThemeMode.DARK, null,
                            onSelectThemeMode = {}, onToggleDarkMode = {}, onCrystalClarityToggle = {},
                            onToggleEqualizer = {}, onOpenEqualizer = {}, onSelectPreset = {})
                    }
                }
            }
        } }
        compose.waitForIdle()
    }

    @OptIn(ExperimentalRoborazziApi::class)
    @Test fun settingsPagesAndStreamingAddonsShareTheLiveCanvasAccent() {
        val custom = resolveAppThemeColors(true, ThemePresets.StudioNight.toCustomThemeState().copy(
            presetId = "", currentThemeName = "Custom",
            accentColorHex = "#EF7438", secondaryAccentHex = "#28BAC8"
        )).copy(dynamicGlassEnabled = false)
        val palette = mutableStateOf(custom)
        showSettings { palette.value }
        val file = File.createTempFile("settings-accent-canvas-", ".png")
        fun canvasStops(): Pair<Color, Color> {
            compose.onNodeWithTag("settings_screen").captureRoboImage(
                file.absolutePath, roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record)
            )
            val image = ImageIO.read(file)
            val y = with(compose.density) { 108.dp.roundToPx() }
            return Color(image.getRGB(5, y)) to Color(image.getRGB(image.width - 6, y))
        }
        fun assertWarmAndCool(stops: Pair<Color, Color>) {
            val (left, right) = stops
            assertTrue("The canvas uses warm and cool accents: $stops",
                left.red > right.red + .025f && right.blue > left.blue + .025f)
        }
        try {
            val overview = canvasStops()
            assertWarmAndCool(overview)
            for (category in SettingsCategory.entries) {
                compose.onNodeWithTag(category.tag).performScrollTo().performClick()
                compose.onNodeWithTag("settings_page_${category.name}").assertIsDisplayed()
                assertEquals("Same canvas on ${category.name}", overview, canvasStops())
                androidx.test.espresso.Espresso.pressBack()
            }
            compose.onNodeWithTag("main_profile_preview_bar").performScrollTo().performClick()
            compose.onNodeWithText("Account attributes & languages").assertIsDisplayed()
            assertEquals(overview, canvasStops())
            androidx.test.espresso.Espresso.pressBack()

            compose.onNodeWithTag("settings_cat_others").performScrollTo().performClick()
            compose.onNodeWithTag("row_streaming_addons").performScrollTo().performClick()
            compose.onNodeWithTag("streaming_sources_page").assertIsDisplayed()
            assertEquals(overview, canvasStops())
            compose.runOnIdle {
                palette.value = applyAlbumArtAccent(DarkAppColors.copy(dynamicGlassEnabled = false),
                    Color(0xffe85844), Color(0xff418cca))
            }
            val artwork = canvasStops()
            assertWarmAndCool(artwork)
            assertNotEquals(overview, artwork)
            androidx.test.espresso.Espresso.pressBack()
            compose.onNodeWithTag("settings_page_OTHER_SETTINGS").assertIsDisplayed()
            assertEquals(artwork, canvasStops())
        } finally { file.delete() }
    }

    private fun SemanticsNodeInteraction.scrollOffset() = fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
    private fun SemanticsNodeInteraction.swipe() {
        performTouchInput { swipeUp(startY = height * .7f, endY = height * .2f, durationMillis = 400) }
        compose.waitForIdle()
    }

    @Test fun overviewAndSubpagesScrollIndependentlyAndRestoreTheirOwnPosition() {
        showSettings()
        val overview = compose.onNodeWithTag("settings_overview")
        repeat(3) { overview.swipe() }
        assertTrue("Touch gestures scroll Settings", overview.scrollOffset() > 0f)
        assertLastRowClearsDock()
        val overviewOffset = overview.scrollOffset()
        compose.onNodeWithTag("settings_cat_about").performClick()
        compose.waitForIdle()
        overview.assertDoesNotExist()
        val about = compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("settings_page_ABOUT")))
        assertEquals(0f, about.scrollOffset(), .5f)
        about.swipe()
        val aboutOffset = about.scrollOffset()
        assertTrue("The About page has its own working touch scroll", aboutOffset > 0f)
        compose.onNodeWithTag("settings_back_button").assertDoesNotExist()
        androidx.test.espresso.Espresso.pressBack()
        compose.waitForIdle()
        assertEquals("Returning must not reset or reuse the child scroll position", overviewOffset, overview.scrollOffset(), .5f)
        compose.onNodeWithTag("settings_cat_about").performClick()
        compose.waitForIdle()
        assertEquals(aboutOffset, about.scrollOffset(), 1f)
        compose.onNodeWithTag("settings_back_button").assertDoesNotExist()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithTag("settings_cat_music").performScrollTo().performClick()
        compose.waitForIdle()
        val music = compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("settings_page_MUSIC_PLAYBACK")))
        assertEquals("A different subpage starts at its own position", 0f, music.scrollOffset(), .5f)
        music.swipe()
        assertTrue(music.scrollOffset() > 0f)
        compose.onNodeWithText("Output Precision").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Local Stutter-Free LRU Cache").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w740dp-h400dp-land")
    fun shortLandscapeViewportCanScrollPastEveryCategory() {
        showSettings()
        val overview = compose.onNodeWithTag("settings_overview")
        repeat(8) { overview.swipe() }
        assertLastRowClearsDock()
        compose.onNodeWithTag("settings_cat_about").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("settings_page_ABOUT").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1100dp-h540dp-land")
    fun landscapeUsesColumnsAndCentersAllCategoryDetails() {
        showSettings()
        val profile = compose.onNodeWithTag("main_profile_preview_bar").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val accounts = compose.onNodeWithTag(SettingsCategory.ACCOUNTS_CONNECTIONS.tag)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val downloads = compose.onNodeWithTag(SettingsCategory.DOWNLOADS.tag)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(profile.bottom <= accounts.top && profile.bottom <= downloads.top)
        assertEquals(accounts.top, downloads.top, 1f)
        assertTrue(accounts.right < downloads.left)
        assertEquals(accounts.width, downloads.width, 1f)
        val screen = compose.onNodeWithTag("settings_screen").fetchSemanticsNode().boundsInRoot
        for (category in SettingsCategory.entries) {
            compose.onNodeWithTag(category.tag).performScrollTo().performClick()
            val panel = compose.onNodeWithTag("settings_page_${category.name}")
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertEquals(screen.center.x, panel.center.x, 2f)
            assertTrue("$category detail width should be bounded: $panel",
                panel.width <= with(compose.density) { 800.dp.toPx() } + 1f)
            androidx.test.espresso.Espresso.pressBack()
        }
    }

    @Test fun sourcesSlidesBothWaysAndReturnsToTheSameSettingsScrollPosition() {
        showSettings()
        compose.onNodeWithTag("settings_cat_others").performScrollTo().performClick()
        val other = compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("settings_page_OTHER_SETTINGS")))
        val openSources = compose.onNodeWithTag("row_streaming_addons").performScrollTo()
        val originalScroll = other.scrollOffset()
        val sources = compose.onNodeWithTag("streaming_sources_page")
        compose.mainClock.autoAdvance = false
        openSources.performClick()
        compose.mainClock.advanceTimeBy(100)
        val entering = sources.getUnclippedBoundsInRoot().left
        compose.mainClock.advanceTimeBy(400)
        val settled = sources.assertIsDisplayed().getUnclippedBoundsInRoot().left
        assertTrue("Sources should slide in from the right", entering > settled)

        androidx.test.espresso.Espresso.pressBack()
        compose.mainClock.advanceTimeBy(100)
        assertTrue("The outgoing page stays mounted for its slide", sources.getUnclippedBoundsInRoot().left > settled)
        compose.mainClock.advanceTimeBy(400)
        sources.assertDoesNotExist()
        assertEquals(originalScroll, other.scrollOffset(), .5f)
    }

    @Test fun subSettingsHeaderTitleAndDescriptionAreScaledUpByTwentyFivePercent() {
        showSettings()
        compose.onNodeWithTag("settings_cat_about").performScrollTo().performClick()
        compose.waitForIdle()
        val titleLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("settings_subpage_title")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(titleLayouts) }
        val subtitleLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("settings_subpage_subtitle")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(subtitleLayouts) }
        assertEquals(27.5.sp, titleLayouts.single().layoutInput.style.fontSize)
        assertEquals(14.375.sp, subtitleLayouts.single().layoutInput.style.fontSize)
    }

    @Test fun settingsOverviewKeepsItsIconSizeAndAppearanceUsesCompactGlyphs() {
        showSettings()
        val appearance = compose.onNodeWithTag("settings_cat_themes")
        appearance.performScrollTo()
        compose.onNodeWithTag("settings_cat_themes_icon_surface", useUnmergedTree = true)
            .assertWidthIsEqualTo(44.dp)
        appearance.performClick()
        val presetGlyph = compose.onNodeWithContentDescription("Theme Presets", useUnmergedTree = true)
            .performScrollTo().getUnclippedBoundsInRoot()
        assertTrue(presetGlyph.right - presetGlyph.left < 18.dp)
    }

    private fun assertLastRowClearsDock() {
        val bottom = compose.onNodeWithTag("settings_cat_about").fetchSemanticsNode().boundsInRoot.bottom
        val viewport = compose.onNodeWithTag("settings_overview").fetchSemanticsNode().boundsInRoot
        val density = ApplicationProvider.getApplicationContext<Context>().resources.displayMetrics.density
        assertTrue("The final category must be reachable above the floating controls", bottom <= viewport.bottom - 150f * density)
    }
}
