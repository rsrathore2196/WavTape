package com.example

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.example.data.local.MaterialThemePresets
import com.example.data.local.SmartCondition
import com.example.data.local.SmartField
import com.example.data.local.SmartOperator
import com.example.data.local.SmartPreset
import com.example.data.local.SmartPreviewResult
import com.example.data.local.SmartRules
import com.example.data.local.SmartSort
import com.example.data.local.ThemePresets
import com.example.data.local.TrackEntity
import com.example.ui.components.SmartPlaylistEditor
import com.example.ui.theme.DiagonalPresetBrush
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.resolveAppThemeColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmartPlaylistEditorUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun portraitEditorAppliesGradientAccentSupportsPresetsConditionsAndSaving() {
        var savedName: String? = null
        var savedRules: SmartRules? = null
        val gradientColors = resolveAppThemeColors(
            darkTheme = true,
            custom = MaterialThemePresets.default(true).toCustomThemeState()
        )

        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides gradientColors) {
                    SmartPlaylistEditor(
                        name = "",
                        initial = null,
                        close = {},
                        save = { title, rules ->
                            savedName = title
                            savedRules = rules
                        }
                    )
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("smart_playlist_editor").assertIsDisplayed()
        compose.onNodeWithTag("smart_playlist_save").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("smart_playlist_save").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("smart_playlist_cancel_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("smart_playlist_close_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)

        // Verify accent text adopts the theme's diagonal gradient brush rather than flat accent
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Add rule").performScrollTo().performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
            it(layouts)
        }
        assertTrue(
            "Add rule text should use the theme's gradient accent brush",
            layouts.single().layoutInput.style.brush is DiagonalPresetBrush
        )

        compose.onNodeWithText(SmartPreset.MOST_PLAYED.label).performScrollTo().performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("smart_playlist_name_input").performScrollTo().performTextReplacement("  Heavy Rotation  ")
        compose.waitForIdle()

        compose.onNodeWithTag("smart_playlist_save").assertIsEnabled()
        compose.onNodeWithTag("smart_add_condition").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("smart_condition_value_1").performScrollTo().performTextReplacement("Ambient")
        compose.waitForIdle()

        compose.onNodeWithTag("smart_playlist_save").performClick()
        compose.waitForIdle()

        assertEquals("Heavy Rotation", savedName)
        assertEquals(2, savedRules?.conditions?.size)
        assertEquals(SmartField.PLAYS, savedRules?.conditions?.get(0)?.field)
        assertEquals(SmartField.ARTIST, savedRules?.conditions?.get(1)?.field)
        assertEquals("Ambient", savedRules?.conditions?.get(1)?.value)
    }

    @Test
    fun livePreviewShowsReadyEmptyAndErrorStates() {
        val colors = resolveAppThemeColors(
            darkTheme = true,
            custom = MaterialThemePresets.default(true).toCustomThemeState()
        )
        var mode = "ready"
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides colors) {
                    SmartPlaylistEditor(
                        name = "Live Test",
                        initial = SmartPreset.RECENT.rules,
                        loadPreview = {
                            when (mode) {
                                "ready" -> SmartPreviewResult(
                                    matchedCount = 1,
                                    totalMatches = 1,
                                    samples = listOf(TrackEntity("t1", "Echoes", "Aria", "Sky", 180_000, "", ""))
                                )
                                "empty" -> SmartPreviewResult(0, 0, emptyList())
                                else -> throw IllegalStateException("Preview unavailable")
                            }
                        },
                        close = {},
                        save = { _, _ -> }
                    )
                }
            }
        }
        compose.waitUntil(timeoutMillis = 3_000) {
            runCatching { compose.onNodeWithTag("smart_preview_count").assertExists(); true }.getOrDefault(false)
        }
        compose.onNodeWithTag("smart_preview_card").assertIsDisplayed()
        compose.onNodeWithText("Echoes").assertIsDisplayed()

        mode = "empty"
        compose.onNodeWithTag("smart_playlist_limit").performScrollTo().performTextReplacement("50")
        compose.waitUntil(timeoutMillis = 3_000) {
            runCatching { compose.onNodeWithTag("smart_preview_empty").assertExists(); true }.getOrDefault(false)
        }
        compose.onNodeWithTag("smart_preview_empty").assertIsDisplayed()

        mode = "error"
        compose.onNodeWithTag("smart_playlist_limit").performScrollTo().performTextReplacement("40")
        compose.waitUntil(timeoutMillis = 3_000) {
            runCatching { compose.onNodeWithText("Retry").assertExists(); true }.getOrDefault(false)
        }
        compose.onNodeWithText("Retry").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-port")
    fun compactViewportKeepsDialogAndStickyActionsWithinBounds() {
        var closed = false
        val lightColors = resolveAppThemeColors(
            darkTheme = false,
            custom = ThemePresets.forMode(ThemePresets.EmeraldNebula, false).toCustomThemeState()
        )
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides lightColors) {
                    SmartPlaylistEditor(
                        name = "Liked Mix",
                        initial = SmartRules(
                            conditions = listOf(
                                SmartCondition(SmartField.LIKED, SmartOperator.IS, "true"),
                                SmartCondition(SmartField.YEAR, SmartOperator.AT_LEAST, "2020"),
                                SmartCondition(SmartField.GENRE, SmartOperator.CONTAINS, "Jazz")
                            ),
                            sort = SmartSort.MOST_PLAYED,
                            limit = 75
                        ),
                        close = { closed = true },
                        save = { _, _ -> }
                    )
                }
            }
        }
        compose.waitForIdle()

        val dialogBounds = compose.onNodeWithTag("smart_playlist_editor").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val saveBounds = compose.onNodeWithTag("smart_playlist_save").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val cancelBounds = compose.onNodeWithTag("smart_playlist_cancel_button").assertIsDisplayed().fetchSemanticsNode().boundsInRoot

        assertTrue("Save button stays inside dialog bottom", saveBounds.bottom <= dialogBounds.bottom + 1f)
        assertTrue("Cancel button stays inside dialog bottom", cancelBounds.bottom <= dialogBounds.bottom + 1f)
        compose.onNodeWithTag("smart_playlist_cancel_button").performClick()
        compose.waitForIdle()
        assertTrue(closed)
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun landscapeViewportKeepsActionsVisible() {
        val cyberColors = resolveAppThemeColors(
            darkTheme = true,
            custom = ThemePresets.forMode(ThemePresets.CyberpunkNeon, true).toCustomThemeState()
        )
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides cyberColors) {
                    SmartPlaylistEditor(
                        name = "Night Drive",
                        initial = SmartPreset.FORGOTTEN.rules,
                        close = {},
                        save = { _, _ -> }
                    )
                }
            }
        }
        compose.waitForIdle()

        val dialogBounds = compose.onNodeWithTag("smart_playlist_editor").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val saveBounds = compose.onNodeWithTag("smart_playlist_save").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Save button remains visible below scroll area in landscape", saveBounds.bottom <= dialogBounds.bottom + 1f)
    }

    @Test
    @Config(qualifiers = "w960dp-h720dp-land")
    fun tabletViewportScalesDialogComfortablyWithoutOverstretching() {
        val cherryColors = resolveAppThemeColors(
            darkTheme = true,
            custom = ThemePresets.forMode(ThemePresets.CherryBlossom, true).toCustomThemeState()
        )
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides cherryColors) {
                    SmartPlaylistEditor(
                        name = "Hi-Res Studio",
                        initial = SmartPreset.LOSSLESS.rules,
                        close = {},
                        save = { _, _ -> }
                    )
                }
            }
        }
        compose.waitForIdle()

        val dialogBounds = compose.onNodeWithTag("smart_playlist_editor").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val maxExpectedWidthPx = with(compose.density) { 581.dp.toPx() }
        assertTrue("Tablet dialog width caps around 580dp", dialogBounds.width <= maxExpectedWidthPx)
        compose.onNodeWithTag("smart_playlist_save").assertIsDisplayed().assertIsEnabled()
    }
}

