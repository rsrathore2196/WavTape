package com.example

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import com.example.data.local.MaterialThemePresets
import com.example.data.local.ThemePresets
import com.example.ui.components.TabHeaderScaffold
import com.example.ui.screens.AiPulseEntryCard
import com.example.ui.screens.settings.*
import com.example.ui.theme.*
import com.example.ui.theme.colorutilities.hct.Hct
import com.github.takahirom.roborazzi.*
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
@Config(sdk = [32, 34], application = Application::class, qualifiers = "w411dp-h891dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemePresetUiTest {
    @get:Rule val compose = createComposeRule()

    private fun capture(tag: String, name: String): java.awt.image.BufferedImage {
        val file = File("build/reports/theme-review/$name.png").apply { parentFile?.mkdirs() }
        compose.onNodeWithTag(tag, useUnmergedTree = true).captureRoboImage(file.absolutePath,
            roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
        return ImageIO.read(file)
    }

    @Test
    @Config(sdk = [34])
    fun backupActionsAndFolderLabelRenderTheCurrentTheme() {
        val ocean = MaterialThemePresets.default(true)
        val aurora = checkNotNull(MaterialThemePresets.findById("material_mulberry_silk", dark = true))
        var preset by mutableStateOf(ocean)
        var dark by mutableStateOf(true)
        compose.setContent {
            val colors = resolveAppThemeColors(dark, ThemePresets.forMode(preset, dark).toCustomThemeState())
            MaterialTheme(colorScheme = resolveColorScheme(dark, colors)) {
                CompositionLocalProvider(LocalAppColors provides LiquidGlass.settingsColors(colors)) {
                    Box(Modifier.fillMaxSize().background(colors.scaffoldBackground)) { BackupRestorePage(dark) }
                }
            }
        }
        for ((choice, darkMode) in listOf(ocean to true, aurora to false)) {
            compose.runOnIdle { preset = choice; dark = darkMode }
            val colors = resolveAppThemeColors(darkMode, choice.toCustomThemeState())
            val brush = colors.accentBrush() as DiagonalPresetBrush
            for (tag in listOf("button_create_backup", "button_restore_file_picker")) {
                compose.onNodeWithTag(tag).performScrollTo().assertIsEnabled()
                val image = capture(tag, "${choice.id}-$tag")
                for (x in listOf(image.width / 10, image.width * 9 / 10)) {
                    val y = image.height / 3
                    val fraction = (x + y + 1f) / (image.width + image.height)
                    val expected = java.awt.Color(ColorUtils.blendARGB(brush.colors[0].toArgb(), brush.colors[1].toArgb(), fraction))
                    val actual = java.awt.Color(image.getRGB(x, y))
                    assertTrue("$tag: $expected, rendered $actual", listOf(
                        actual.red - expected.red, actual.green - expected.green, actual.blue - expected.blue
                    ).all { kotlin.math.abs(it) <= 4 })
                }
            }
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText("CHANGE", useUnmergedTree = true).performScrollTo()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue(layouts.single().layoutInput.style.brush is DiagonalPresetBrush)
        }
    }

    @Test
    @Config(sdk = [34])
    fun recapPulseAndSettingsOptionIconsFollowTheSelectedPalette() {
        val ocean = MaterialThemePresets.default(true)
        val silver = ThemePresets.AmoledPureBlack
        val cosmic = ThemePresets.CyberpunkNeon
        var preset by mutableStateOf(ocean)
        var dark by mutableStateOf(true)
        var opened = 0
        compose.setContent {
            val colors = resolveAppThemeColors(dark, ThemePresets.forMode(preset, dark).toCustomThemeState())
            MaterialTheme(colorScheme = resolveColorScheme(dark, colors)) {
                CompositionLocalProvider(LocalAppColors provides colors) {
                    Column(Modifier.fillMaxWidth().background(colors.scaffoldBackground)) {
                        AiPulseEntryCard { opened++ }
                        SettingsOptionIcon(Icons.Default.Palette, modifier = Modifier.testTag("preset_option_icon"))
                    }
                }
            }
        }
        fun surfaces(name: String): Pair<Int, Int> {
            val card = capture("ai_pulse_entry", "recap-pulse-$name")
            val icon = capture("preset_option_icon", "settings-option-$name")
            val left = card.getRGB(card.width / 5, 8)
            val right = card.getRGB(card.width * 4 / 5, 8)
            assertNotEquals("Visible pigment varies across the Pulse card", left, right)
            return left to icon.getRGB(icon.width / 4, icon.height / 4)
        }
        for (darkMode in listOf(true, false)) {
            compose.runOnIdle { dark = darkMode; preset = ocean }
            val (oceanCard, oceanIcon) = surfaces("ocean-$darkMode")
            compose.runOnIdle { preset = cosmic }
            val (cosmicCard, cosmicIcon) = surfaces("cosmic-$darkMode")
            assertNotEquals(oceanCard, cosmicCard)
            assertNotEquals(oceanIcon, cosmicIcon)
            compose.runOnIdle { preset = silver }
            val (silverCard, silverIcon) = surfaces("silver-$darkMode")
            for (sample in listOf(silverCard, silverIcon)) {
                val pixel = java.awt.Color(sample)
                assertEquals(pixel.red, pixel.green)
                assertEquals(pixel.green, pixel.blue)
            }
            compose.onNodeWithTag("ai_pulse_entry").performClick()
        }
        assertEquals(2, opened)
    }

    @Test fun presetSelectionUpdatesTheRenderedPreviewWithoutChangingTheGridNavigation() {
        val initial = ThemePresets.allPresets.first()
        val alternate = ThemePresets.CyberpunkNeon
        var selected by mutableStateOf(initial)
        var dark by mutableStateOf(false)
        compose.setContent {
            val active = ThemePresets.forMode(selected, dark)
            val colors = resolveAppThemeColors(dark, active.toCustomThemeState())
            MaterialTheme(colorScheme = resolveColorScheme(colors.isDark, colors)) {
                CompositionLocalProvider(LocalAppColors provides LiquidGlass.settingsColors(colors)) {
                    Box(Modifier.fillMaxSize().background(colors.scaffoldBackground)) {
                        ThemePresetsPage(selected.toCustomThemeState(), { selected = it })
                    }
                }
            }
        }
        compose.onNodeWithText("A palette for every mood").assertDoesNotExist()
        compose.onNodeWithText("Choose a preset to apply it. Your selection is saved automatically.").assertDoesNotExist()
        for (filter in listOf("All", "Dark", "Light")) {
            compose.onNodeWithText(filter, useUnmergedTree = true).assertDoesNotExist()
        }
        compose.onNodeWithText(alternate.name).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(ThemePresets.forMode(alternate, false), selected)
        val image = capture("theme_preview_${selected.id}", "light-preset")
        val lightColors = resolveAppThemeColors(false, selected.toCustomThemeState())
        assertEquals(lightColors.scaffoldBackground.toArgb(), image.getRGB(image.width / 2, 6))

        // Changing appearance mode retains the same selected tile and refreshes its palette.
        compose.runOnIdle { dark = true }
        compose.onNodeWithText(alternate.name).assertIsDisplayed()
        compose.onNodeWithContentDescription("Selected theme", useUnmergedTree = true).assertIsDisplayed()
        val darkImage = capture("theme_preview_${selected.id}", "dark-preset")
        val darkVariant = ThemePresets.forMode(alternate, true)
        val darkColors = resolveAppThemeColors(true, darkVariant.toCustomThemeState())
        assertEquals(darkColors.scaffoldBackground.toArgb(), darkImage.getRGB(darkImage.width / 2, 6))
        assertNotEquals(image.getRGB(image.width / 2, 6), darkImage.getRGB(darkImage.width / 2, 6))

        compose.onNodeWithText(initial.name).performScrollTo().performClick()
        assertEquals(ThemePresets.forMode(initial, true), selected)
    }

    @Test
    @Config(sdk = [34])
    fun captureEverySelectedPresetInLightAndDarkAndVerifyRenderedGradientStops() {
        var preset by mutableStateOf(MaterialThemePresets.default(false))
        var dark by mutableStateOf(false)
        compose.setContent {
            val active = ThemePresets.forMode(preset, dark)
            val colors = resolveAppThemeColors(dark, active.toCustomThemeState())
            MaterialTheme(colorScheme = resolveColorScheme(dark, colors)) {
                CompositionLocalProvider(LocalAppColors provides LiquidGlass.settingsColors(colors)) {
                    Box(Modifier.fillMaxSize().background(colors.scaffoldBackground).testTag("theme_capture_settings")) {
                        ThemePresetsPage(active.toCustomThemeState(), { preset = it })
                    }
                }
            }
        }
        for (darkMode in listOf(false, true)) {
            compose.runOnIdle { dark = darkMode }
            val mode = if (darkMode) "dark" else "light"
            for ((index, choice) in MaterialThemePresets.all(darkMode).withIndex()) {
                compose.onNodeWithTag("theme_presets_grid").performScrollToIndex(index)
                compose.onNodeWithText(choice.name).performClick()
                compose.runOnIdle { assertEquals(choice.id, preset.id) }
                val tile = compose.onNodeWithTag("theme_tile_${choice.id}")
                tile.assertIsDisplayed()
                val prefix = "${(index + 1).toString().padStart(2, '0')}-$mode"
                capture("theme_tile_${choice.id}", "$prefix-tile")
                val gradient = capture("theme_gradient_${choice.id}", "$prefix-gradient")
                val expected = checkNotNull(MaterialThemePresets.displayGradient(choice.id))
                fun assertPixel(x: Int, y: Int, target: Int, tolerance: Int) {
                    val actual = gradient.getRGB(x, y)
                    for (shift in listOf(0, 8, 16)) {
                        val difference = kotlin.math.abs((actual shr shift and 255) - (target shr shift and 255))
                        assertTrue("${choice.name} $mode ($x,$y): channel difference $difference", difference <= tolerance)
                    }
                }
                // The rounded swatch clips its extreme corners. The surviving pixels sample
                // the same 135° shader close to the start/end and at the two opposite corners.
                val padding = gradient.width / 9
                assertPixel(padding, padding, expected.start.toArgb(), 30)
                assertPixel(gradient.width - padding - 1, gradient.height - padding - 1, expected.end.toArgb(), 30)
                val midpoint = ColorUtils.blendARGB(expected.start.toArgb(), expected.end.toArgb(), .5f)
                assertPixel(gradient.width / 2 + padding, gradient.height / 2 - padding, midpoint, 4)
                assertPixel(gradient.width / 2 - padding, gradient.height / 2 + padding, midpoint, 4)
                if (darkMode && choice.isAmoled) {
                    val preview = capture("theme_capture_settings", "obsidian-amoled-settings")
                    assertEquals(Color.Black.toArgb(), preview.getRGB(preview.width / 2, 0))
                    val square = capture("theme_preview_${choice.id}", "obsidian-amoled-preview")
                    assertEquals(Color.Black.toArgb(), square.getRGB(square.width / 2, 6))
                }
            }
        }
    }

    @Test fun electricOceanKeepsTheMainTabCanvasSolidInBothModes() {
        var preset by mutableStateOf(ThemePresets.default(true))
        compose.setContent {
            val colors = resolveAppThemeColors(preset.isDark, preset.toCustomThemeState())
            CompositionLocalProvider(LocalAppColors provides colors) {
                TabHeaderScaffold(Modifier.size(260.dp, 340.dp).testTag("theme_tab_canvas"),
                    header = { Spacer(Modifier.height(56.dp)) }) {}
            }
        }
        for (dark in listOf(true, false)) {
            compose.runOnIdle { preset = ThemePresets.default(dark) }
            val image = capture("theme_tab_canvas", if (dark) "electric-ocean-dark-tab" else "electric-ocean-light-tab")
            val belowHeader = with(compose.density) { 56.dp.roundToPx() } + 8
            val base = resolveAppThemeColors(dark, preset.toCustomThemeState()).scaffoldBackground.toArgb()
            assertEquals(base, image.getRGB(image.width / 8, 8))
            assertEquals(base, image.getRGB(image.width / 8, belowHeader))
            assertEquals(base, image.getRGB(image.width * 7 / 8, belowHeader))
            assertEquals(base, image.getRGB(image.width / 8, image.height - 8))
        }
        val mosslight = ThemePresets.EmeraldNebula
        compose.runOnIdle { preset = mosslight }
        val image = capture("theme_tab_canvas", "mosslight-tab")
        assertEquals(resolveAppThemeColors(true, mosslight.toCustomThemeState()).scaffoldBackground.toArgb(),
            image.getRGB(image.width / 8, 8))
    }

    @Test fun coloredPresetsRenderDistinctTwoToneGlassInBothAppearances() {
        var dark by mutableStateOf(true)
        compose.setContent {
            Column(Modifier.testTag("preset_glass_samples")) {
                for (preset in MaterialThemePresets.all(dark)) {
                    val colors = resolveAppThemeColors(dark, preset.toCustomThemeState())
                    Spacer(Modifier.size(180.dp, 24.dp).background(colors.scaffoldBackground)
                        .background(LiquidGlass.glassBrush(colors)))
                }
            }
        }
        for (darkMode in listOf(true, false)) {
            compose.runOnIdle { dark = darkMode }
            val image = capture("preset_glass_samples", "preset-glass-$darkMode")
            val presets = MaterialThemePresets.all(darkMode)
            val samples = presets.mapIndexedNotNull { index, preset ->
                val y = image.height * (2 * index + 1) / (2 * presets.size)
                val first = image.getRGB(image.width / 8, y)
                val second = image.getRGB(image.width * 3 / 4, y)
                if (preset.id == MaterialThemePresets.AMOLED_ID) {
                    assertEquals("Obsidian Silver keeps neutral surfaces", first, second)
                    null
                } else {
                    assertNotEquals("${preset.name} renders a two-tone glass surface", first, second)
                    first to second
                }
            }
            assertEquals(9, samples.toSet().size)
        }
    }

    @Test fun settingsUsesTonalGlassWithReadableLabelsAndFunctionalAccentControls() {
        val themes = listOf(
            ThemePresets.EmeraldNebula,
            ThemePresets.CherryBlossom,
            ThemePresets.AmoledPureBlack
        )
        var preset by mutableStateOf(themes.first())
        var checked by mutableStateOf(true)
        var opens = 0
        compose.setContent {
            val colors = LiquidGlass.settingsColors(resolveAppThemeColors(preset.isDark, preset.toCustomThemeState()))
            MaterialTheme(colorScheme = resolveColorScheme(colors.isDark, colors)) {
                CompositionLocalProvider(LocalAppColors provides colors) {
                    Column(Modifier.fillMaxWidth().background(colors.scaffoldBackground)
                        .padding(16.dp).testTag("settings_theme_surface")) {
                        SettingsCategoryCardGroup(SettingsCategory.entries, colors.isDark, { opens++ })
                        Row(Modifier.fillMaxWidth().padding(top = 16.dp)
                            .liquidGlassCard(colors, tintAccent = true).padding(16.dp)) {
                            Text("Example control", color = colors.textPrimary, modifier = Modifier.weight(1f))
                            Switch(checked, { checked = it }, colors = liquidGlassSwitchColors(colors),
                                modifier = Modifier.testTag("example_theme_switch"))
                        }
                    }
                }
            }
        }
        for (theme in themes) {
            compose.runOnIdle { preset = theme }
            val colors = resolveAppThemeColors(theme.isDark, theme.toCustomThemeState())
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText("Example control").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(colors.textPrimary, layouts.single().layoutInput.style.color)
            val image = capture("settings_theme_surface", when {
                theme.isAmoled -> "settings-amoled"
                theme.isDark -> "settings-dark"
                else -> "settings-light"
            })
            // Material neutrals retain a subtle seed tint, without becoming accent-filled cards.
            val pixel = java.awt.Color(image.getRGB(image.width / 2, 12))
            assertTrue("${theme.name}: settings surface keeps low chroma", Hct.fromInt(pixel.rgb).chroma <= 12.0)
            assertTrue("${theme.name}: labels remain readable on rendered glass",
                ColorUtils.calculateContrast(colors.textPrimary.toArgb(), pixel.rgb) >= 4.5)
            SettingsCategory.entries.forEach { category ->
                val file = File.createTempFile("category-icon-", ".png")
                try {
                    val surface = compose.onNodeWithTag("${category.tag}_icon_surface", useUnmergedTree = true)
                    surface.assertWidthIsEqualTo(44.dp).assertHeightIsEqualTo(44.dp)
                    surface
                        .captureRoboImage(file.absolutePath, roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
                    val icon = ImageIO.read(file)
                    val palette = checkNotNull(colors.presetGradient)
                    val primary = palette.start
                    val secondary = palette.end
                    var primaryPixels = 0
                    var secondaryPixels = 0
                    var foregroundPixels = 0
                    fun close(value: java.awt.Color, expected: Color, tolerance: Int): Boolean =
                        value.alpha > 240 && kotlin.math.abs(value.red - expected.red * 255) <= tolerance &&
                            kotlin.math.abs(value.green - expected.green * 255) <= tolerance &&
                            kotlin.math.abs(value.blue - expected.blue * 255) <= tolerance
                    for (y in 0 until icon.height) for (x in 0 until icon.width) {
                        val value = java.awt.Color(icon.getRGB(x, y), true)
                        // A little tolerance allows the first/last gradient pixels and rounded border antialiasing.
                        if (close(value, primary, 28)) primaryPixels++
                        if (close(value, secondary, 28)) secondaryPixels++
                        if (x in icon.width / 4 until icon.width * 3 / 4 &&
                            y in icon.height / 4 until icon.height * 3 / 4 &&
                            close(value, colors.onAccentIconGradient, 4)) foregroundPixels++
                    }
                    assertTrue("${theme.name}: ${category.title} displays the selected primary accent", primaryPixels > 10)
                    assertTrue("${theme.name}: ${category.title} displays the selected secondary accent", secondaryPixels > 10)
                    assertTrue("${theme.name}: ${category.title} renders a contrasting glyph", foregroundPixels > 10)
                    for (accent in listOf(primary, secondary)) {
                        val light = maxOf(colors.onAccentIconGradient.luminance(), accent.luminance())
                        val dark = minOf(colors.onAccentIconGradient.luminance(), accent.luminance())
                        assertTrue("${theme.name}: icon must remain readable over its accent", (light + .05f) / (dark + .05f) >= 3f)
                    }
                } finally { file.delete() }
            }
        }
        compose.onNodeWithText("Appearance").performClick()
        assertEquals(1, opens)
        compose.onNodeWithTag("example_theme_switch").performClick()
        assertFalse(checked)
    }
}
