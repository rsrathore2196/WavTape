package com.example

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.example.ui.components.CollectionCardPlayButton
import com.example.ui.components.EqHardwareFader
import com.example.ui.components.LocalDynamicGlassEnabled
import com.example.ui.screens.SearchCategoryPill
import com.example.ui.screens.searchFieldFrame
import com.example.ui.theme.CanvasDialogSurface
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LightAppColors
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.PresetGlassPalette
import com.example.ui.theme.SettingsGlassInset
import com.example.ui.theme.liquidGlassCard
import com.example.ui.theme.resolveColorScheme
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

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], application = Application::class, qualifiers = "w411dp-h891dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClearGlassUiTest {
    @get:Rule val compose = createComposeRule()

    private fun topPixel(tag: String, offset: Int = 5): Int {
        val file = File.createTempFile("clear-glass-", ".png")
        return try {
            compose.onNodeWithTag(tag, useUnmergedTree = true).captureRoboImage(
                file.absolutePath, roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record)
            )
            val image = ImageIO.read(file)
            image.getRGB(image.width / 2, offset)
        } finally {
            file.delete()
        }
    }

    @Test fun selectedSearchControlsUseBothAccentsWhileInactiveGlassStaysNeutral() {
        var colors by mutableStateOf(DarkAppColors)
        var selected by mutableStateOf(false)
        var plays = 0
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalAppColors provides colors, LocalDynamicGlassEnabled provides true) {
                Column(Modifier.background(colors.scaffoldBackground)) {
                    Box(Modifier.size(180.dp, 80.dp).liquidGlassCard(LiquidGlass.settingsColors(colors),
                        shape = RoundedCornerShape(16.dp), tintAccent = true).testTag("clear_settings_card"))
                    SettingsGlassInset(RoundedCornerShape(12.dp), Modifier.size(180.dp, 50.dp).testTag("clear_settings_inset")) {}
                    SearchCategoryPill("Tracks", selected, colors, Modifier.size(180.dp, 48.dp).testTag("clear_search_pill")) {
                        selected = !selected
                    }
                    Box(Modifier.size(180.dp, 56.dp).searchFieldFrame(colors, focused = selected).testTag("clear_search_field"))
                    CollectionCardPlayButton("Album", { plays++ }, tag = "clear_collection_play")
                }
            }
        } }
        for (appearance in listOf(DarkAppColors, LightAppColors)) {
            val canvas = if (appearance.isDark) Color(0xFF363636) else Color(0xFFCCCCCC)
            compose.runOnIdle { colors = appearance.copy(scaffoldBackground = canvas); selected = false }
            val tags = listOf("clear_settings_card", "clear_settings_inset", "clear_search_pill",
                "clear_collection_play_circle", "clear_search_field")
            val before = tags.map { topPixel(it, offset = 9) }

            compose.runOnIdle {
                colors = colors.copy(primaryAccent = Color.Red, secondaryAccent = Color.Green,
                    glassPalette = PresetGlassPalette(Color.Magenta, Color.Green))
            }
            assertEquals("Glass paint is independent of accent changes", before, tags.map { topPixel(it, offset = 9) })

            val inactive = topPixel("clear_search_pill", offset = 9)
            val unfocusedBorder = topPixel("clear_search_field", offset = 1)
            compose.onNodeWithTag("clear_search_pill").performClick()
            val selectedFill = topPixel("clear_search_pill", offset = 9)
            val focusedBorder = topPixel("clear_search_field", offset = 1)
            assertNotEquals(inactive, selectedFill)
            assertNotEquals(unfocusedBorder, focusedBorder)

            compose.runOnIdle { colors = colors.copy(secondaryAccent = Color.Blue) }
            assertNotEquals("The selected fill uses the second accent", selectedFill, topPixel("clear_search_pill", offset = 9))
            assertNotEquals("The focused outline uses the second accent", focusedBorder, topPixel("clear_search_field", offset = 1))

            compose.onNodeWithTag("clear_collection_play").performClick()
            compose.runOnIdle {
                colors = colors.copy(scaffoldBackground = if (appearance.isDark) Color.Black else Color.White)
            }
            assertNotEquals("The outer glass still shows the canvas", before.first(), topPixel("clear_settings_card", offset = 9))
        }
        assertEquals(2, plays)
    }

    @Test fun playlistDialogSurfaceUsesTheCurrentCanvasInBothModes() {
        var colors by mutableStateOf(DarkAppColors)
        compose.setContent {
            MaterialTheme(colorScheme = resolveColorScheme(colors.isDark, colors)) {
                CompositionLocalProvider(LocalAppColors provides colors) {
                    Box(Modifier.background(Color.Magenta)) {
                        CanvasDialogSurface(RoundedCornerShape(22.dp),
                            Modifier.size(180.dp, 80.dp).testTag("playlist_canvas")) {}
                    }
                }
            }
        }
        for (appearance in listOf(DarkAppColors, LightAppColors)) {
            compose.runOnIdle { colors = appearance }
            assertEquals(appearance.scaffoldBackground.toArgb(), topPixel("playlist_canvas"))
        }
    }

    @Test fun equalizerThumbFollowsTheSecondAccentAndKeepsItsDisabledColor() {
        var colors by mutableStateOf(DarkAppColors.copy(primaryAccent = Color(0xFF8064D0),
            secondaryAccent = Color(0xFFB553AE)))
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalAppColors provides colors) {
                Column {
                    EqHardwareFader(0f, 60, true, {}, {})
                    EqHardwareFader(0f, 120, false, {}, {})
                }
            }
        } }
        val active = topPixel("equalizer_fader_thumb_60", offset = 5)
        val disabled = topPixel("equalizer_fader_thumb_120", offset = 5)
        compose.runOnIdle { colors = colors.copy(secondaryAccent = Color(0xFF17AD75)) }
        assertNotEquals(active, topPixel("equalizer_fader_thumb_60", offset = 5))
        assertEquals(disabled, topPixel("equalizer_fader_thumb_120", offset = 5))
    }
}
