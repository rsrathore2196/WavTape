package com.example

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.example.data.local.UserProfile
import com.example.ui.screens.settings.OtherSettingsPage
import com.example.ui.screens.settings.ProfileDetailPage
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LightAppColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.DiagonalPresetBrush
import com.example.ui.theme.applyAlbumArtAccent
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import javax.imageio.ImageIO

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "en-rUS-w320dp-h850dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsLayoutRegressionTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun cacheActionsStayMatchedAndKeepTheirFullLabelsOnOneLine() {
        val fontScale = mutableFloatStateOf(1f)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale.floatValue)) {
                MaterialTheme { OtherSettingsPage(isDarkMode = true) }
            }
        }

        val optimize = compose.onNodeWithTag("button_smart_optimize")
        val clear = compose.onNodeWithTag("button_clear_cache")
        clear.performScrollTo().assertIsDisplayed()
        assertEquals(optimize.fetchSemanticsNode().boundsInRoot.top, clear.fetchSemanticsNode().boundsInRoot.top, 1f)
        assertMatchingSize(optimize, clear)
        assertSingleLine("Smart Optimize")
        assertSingleLine("Clear Cache")

        compose.runOnIdle { fontScale.floatValue = 2f }
        clear.performScrollTo().assertIsDisplayed()
        optimize.assertIsDisplayed()
        assertTrue(clear.fetchSemanticsNode().boundsInRoot.top > optimize.fetchSemanticsNode().boundsInRoot.top)
        assertMatchingSize(optimize, clear)
        assertSingleLine("Smart Optimize")
        assertSingleLine("Clear Cache")
    }

    @Test fun profileAvatarBackgroundHasNoCornerHighlightAndEditStillOpens() {
        var edits = 0
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides DarkAppColors.copy(
                    cardBackground = Color.Black, primaryAccent = Color.Black, secondaryAccent = Color.Black
                )) {
                    ProfileDetailPage(UserProfile(name = "Listener"), isDarkMode = true, onEditDetailsClick = { edits++ })
                }
            }
        }

        val file = temporaryFolder.newFile("profile-avatar.png")
        compose.onNodeWithTag("profile_avatar").captureRoboImage(file.absolutePath,
            roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
        val avatar = ImageIO.read(file)
        assertEquals(android.graphics.Color.BLACK, avatar.getRGB(avatar.width / 5, avatar.height / 3))
        compose.onNodeWithTag("button_edit_profile_details").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, edits) }
    }

    @Test fun profileListenerLabelFollowsThePresetAndAlbumArtAccentInBothModes() {
        val colors = mutableStateOf(DarkAppColors)
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalAppColors provides colors.value) {
                ProfileDetailPage(UserProfile(name = "Listener"), isDarkMode = colors.value.isDark, onEditDetailsClick = {})
            }
        } }
        fun labelStops(): List<Color> {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText("High-Res Hi-Fi Listener", useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            return (layouts.single().layoutInput.style.brush as DiagonalPresetBrush).colors
        }
        for (base in listOf(DarkAppColors, LightAppColors)) {
            compose.runOnIdle { colors.value = base }
            val preset = labelStops()
            assertNotEquals(preset.first(), preset.last())
            compose.runOnIdle { colors.value = applyAlbumArtAccent(base, Color(0xFFCF417A)) }
            val adapted = labelStops()
            assertNotEquals(adapted.first(), adapted.last())
            assertNotEquals(preset, adapted)
        }
    }

    private fun assertMatchingSize(first: SemanticsNodeInteraction, second: SemanticsNodeInteraction) {
        val a = first.fetchSemanticsNode().boundsInRoot
        val b = second.fetchSemanticsNode().boundsInRoot
        assertEquals(a.width, b.width, 1f)
        assertEquals(a.height, b.height, 1f)
    }

    private fun assertSingleLine(text: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        val details = "'$text' at ${layout.layoutInput.density.fontScale}x in ${layout.layoutInput.constraints} " +
            "was ${layout.size}, with text width ${layout.multiParagraph.width} and height ${layout.multiParagraph.height}"
        assertEquals(details, 1, layout.lineCount)
        assertFalse(details, layout.didOverflowHeight)
        assertFalse(details, layout.isLineEllipsized(0))
        assertEquals(details, text.length, layout.getLineEnd(0, visibleEnd = true))
        assertTrue(details, layout.getLineRight(0) - layout.getLineLeft(0) <= layout.size.width + 1f)
    }
}
