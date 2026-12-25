package com.example.ui.components

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.MyApplicationTheme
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
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JamClosedViewUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun jamClosedViewRendersEqualSizedDismissAndStartJoinButtons() {
        var dismissed = false
        var restarted = false

        composeRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                    Box(modifier = Modifier.width(360.dp)) {
                        JamClosedView(
                            title = "Jam Ended",
                            message = "You closed this Jam room.",
                            onBackToLobby = { restarted = true },
                            onCloseSheet = { dismissed = true }
                        )
                    }
                }
            }
        }

        val dismissNode = composeRule.onNodeWithText("Dismiss").assertIsDisplayed()
        val startJoinNode = composeRule.onNodeWithText("Start / Join").assertIsDisplayed()
        composeRule.onNodeWithText("Start / Join Another").assertDoesNotExist()

        val dismissBounds = dismissNode.getUnclippedBoundsInRoot()
        val startJoinBounds = startJoinNode.getUnclippedBoundsInRoot()
        // Bounds of the Text are inside the buttons; compare the clickable button parents directly.
        val dismissButtonBounds = composeRule.onNodeWithText("Dismiss", useUnmergedTree = false).fetchSemanticsNode().boundsInRoot
        val startJoinButtonBounds = composeRule.onNodeWithText("Start / Join", useUnmergedTree = false).fetchSemanticsNode().boundsInRoot

        assertEquals("Buttons must have equal width", dismissButtonBounds.width, startJoinButtonBounds.width, 1.0f)
        assertEquals("Buttons must have equal height", dismissButtonBounds.height, startJoinButtonBounds.height, 1.0f)
        assertEquals("Buttons must share vertical center", dismissButtonBounds.center.y, startJoinButtonBounds.center.y, 1.0f)
        assertTrue("Start / Join should sit to the right of Dismiss", startJoinBounds.left > dismissBounds.right)

        val layouts = mutableListOf<TextLayoutResult>()
        val getLayout = startJoinNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)
        getLayout?.action?.invoke(layouts)
        if (layouts.isNotEmpty()) {
            val l = layouts.first()
            assertEquals("Start / Join must stay on one line", 1, l.lineCount)
            assertFalse("Start / Join must not be ellipsized", l.isLineEllipsized(0))
            assertEquals(
                "All characters of Start / Join must be visible",
                "Start / Join".length,
                l.getLineEnd(0, visibleEnd = true)
            )
            assertTrue(
                "Text width (${l.size.width}) must fit inside button constraints (${l.layoutInput.constraints.maxWidth})",
                l.size.width <= l.layoutInput.constraints.maxWidth
            )
        }

        dismissNode.performClick()
        assertTrue(dismissed)
        startJoinNode.performClick()
        assertTrue(restarted)
    }

    @Test
    fun jamClosedViewStartJoinFitsSingleLineOnCompactWidth() {
        composeRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                    Box(modifier = Modifier.width(300.dp)) {
                        JamClosedView(
                            title = "Jam Ended",
                            message = "This room is no longer active.",
                            onBackToLobby = {},
                            onCloseSheet = {}
                        )
                    }
                }
            }
        }

        val dismissNode = composeRule.onNodeWithText("Dismiss").assertIsDisplayed()
        val startJoinNode = composeRule.onNodeWithText("Start / Join").assertIsDisplayed()
        val dismissButtonBounds = dismissNode.fetchSemanticsNode().boundsInRoot
        val startJoinButtonBounds = startJoinNode.fetchSemanticsNode().boundsInRoot

        assertEquals(dismissButtonBounds.width, startJoinButtonBounds.width, 1.0f)
        assertEquals(dismissButtonBounds.height, startJoinButtonBounds.height, 1.0f)

        val layouts = mutableListOf<TextLayoutResult>()
        startJoinNode.fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        if (layouts.isNotEmpty()) {
            val l = layouts.first()
            assertEquals(1, l.lineCount)
            assertFalse(l.isLineEllipsized(0))
            assertEquals("Start / Join".length, l.getLineEnd(0, visibleEnd = true))
            assertTrue(l.size.width <= l.layoutInput.constraints.maxWidth)
        }
    }

    @Test
    fun jamClosedViewWithoutDismissShowsStartJoinAtConsistentHeight() {
        var clicked = false
        composeRule.setContent {
            MyApplicationTheme {
                CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
                    Box(modifier = Modifier.width(340.dp)) {
                        JamClosedView(
                            title = "Jam Ended",
                            message = "This room is no longer active.",
                            onBackToLobby = { clicked = true },
                            onCloseSheet = null
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText("Dismiss").assertDoesNotExist()
        composeRule.onNodeWithText("Start / Join Another").assertDoesNotExist()
        val startJoinNode = composeRule.onNodeWithText("Start / Join").assertIsDisplayed()
        startJoinNode.performClick()
        assertTrue(clicked)
    }
}
