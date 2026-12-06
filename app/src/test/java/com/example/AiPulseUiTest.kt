package com.example

import android.app.Application
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.espresso.Espresso.pressBack
import com.example.assistant.*
import com.example.data.local.ListeningPeriod
import com.example.data.local.ThemePresets
import com.example.data.model.MusicTrack
import com.example.data.repository.ListeningSummary
import com.example.ui.screens.AiPulseScreen
import com.example.ui.screens.ListeningStatsContent
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.resolveAppThemeColors
import com.example.ui.util.LocalArtworkRequestsActive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-port")
class AiPulseUiTest {
    @get:Rule val compose = createComposeRule()
    private val history = ListeningSummary(600_000, 8, emptyList(), emptyList(), 5, 4)
    private val facts = PulseFacts(history, 3, listOf(PulseGenre("jazz", 220_000)), 4, 6, 83, 17, PulseIdentity.REPEAT, null)
    private val track = MusicTrack("yt_abcdefghijk", "Quiet Night", "The Artist", "Album", 180_000, "", "")
    private val second = track.copy(id = "yt_bcdefghijkl", title = "Second Song")
    private val picks = listOf(PulseSuggestion(track, "Similar acoustic guitar"), PulseSuggestion(second, "A nearby folk style"))

    @Test fun entrySitsBetweenPeriodsAndStatsAndSystemBackRestoresSelectedPeriod() {
        var connected by mutableStateOf(false)
        var showing by mutableStateOf(false)
        var period by mutableStateOf(ListeningPeriod.WEEKLY)
        var pulsePeriod by mutableStateOf(ListeningPeriod.WEEKLY)
        compose.setContent {
            MaterialTheme {
                val statsPosition = rememberLazyListState()
                if (!showing) ListeningStatsContent(history, period, { period = it }, {}, { _, _ -> }, {},
                    listState = statsPosition, onOpenPulse = if (connected) ({ pulsePeriod = period; showing = true }) else null)
                else AiPulseScreen(connected, pulsePeriod, { pulsePeriod = it }, { showing = false }, facts, history,
                    localFailed = false, insight = null, onRetryInsight = {}, mode = PulseMode.COMFORT, onMode = {},
                    suggestions = emptyList(), discovery = null, discoveryLoading = false, onRefresh = {},
                    onPlay = { _, _ -> }, onSave = {}, saving = false,
                    snackbar = remember { SnackbarHostState() }, scroll = rememberLazyListState())
            }
        }
        compose.onNodeWithTag("ai_pulse_entry").assertDoesNotExist()
        compose.runOnIdle { connected = true }
        val entry = compose.onNodeWithTag("ai_pulse_entry").assertIsDisplayed()
        val title = entry.fetchSemanticsNode().boundsInRoot
        val periodRow = compose.onNodeWithText("Weekly").fetchSemanticsNode().boundsInRoot
        val square = compose.onNodeWithTag("stats_card_Minutes Played").fetchSemanticsNode().boundsInRoot
        assertTrue(periodRow.bottom < title.top)
        assertTrue(title.bottom < square.top)
        entry.performClick()
        compose.onNodeWithTag("ai_pulse_page").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").assertDoesNotExist()
        val periodBounds = ListeningPeriod.entries.map { option ->
            compose.onNodeWithTag("pulse_period_${option.name}").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        assertTrue(periodBounds.all { it.top == periodBounds.first().top })
        assertTrue(periodBounds.zipWithNext().all { (left, right) -> left.right <= right.left })
        compose.onNodeWithTag("pulse_period_MONTHLY").performClick()
        compose.onNodeWithText("Your Month in Sound").assertIsDisplayed()
        pressBack()
        compose.onNodeWithTag("ai_pulse_page").assertDoesNotExist()
        compose.onNodeWithText("Weekly").assertIsSelected()
        compose.onNodeWithTag("ai_pulse_entry").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w320dp-h720dp-port")
    fun compactScreenKeepsLifetimeOnTheSameRowAndSelectable() {
        var period by mutableStateOf(ListeningPeriod.WEEKLY)
        compose.setContent { MaterialTheme {
            AiPulseScreen(true, period, { period = it }, {}, facts, history, localFailed = false, insight = null,
                onRetryInsight = {}, mode = PulseMode.COMFORT, onMode = {}, suggestions = emptyList(),
                discovery = null, discoveryLoading = false, onRefresh = {}, onPlay = { _, _ -> }, onSave = {},
                saving = false, snackbar = remember { SnackbarHostState() }, scroll = rememberLazyListState())
        } }
        val weekly = compose.onNodeWithTag("pulse_period_WEEKLY").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val lifetime = compose.onNodeWithTag("pulse_period_LIFETIME").assertIsDisplayed()
        assertEquals(weekly.top, lifetime.fetchSemanticsNode().boundsInRoot.top, 0f)
        lifetime.performClick().assertIsSelected()
        compose.onNodeWithText("Your Lifetime in Sound").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land")
    fun discoveryViewportExtendsBehindTheDockAndItsLastTrackClearsBothDockHeights() {
        val dock = mutableIntStateOf(60)
        lateinit var listState: LazyListState
        lateinit var scope: CoroutineScope
        compose.setContent { MaterialTheme {
            listState = rememberLazyListState()
            scope = rememberCoroutineScope()
            AiPulseScreen(true, ListeningPeriod.WEEKLY, {}, {}, facts, history, localFailed = false, insight = null,
                onRetryInsight = {}, mode = PulseMode.COMFORT, onMode = {}, suggestions = picks,
                discovery = PulseResult.Ready(picks), discoveryLoading = false, onRefresh = {},
                onPlay = { _, _ -> }, onSave = {}, saving = false,
                snackbar = remember { SnackbarHostState() }, scroll = listState, dockHeightPx = dock)
        } }
        fun scrollToEnd() {
            compose.runOnIdle { scope.launch { listState.scrollBy(10_000f) } }
            compose.runOnIdle { assertFalse(listState.canScrollForward) }
        }
        val scroll = compose.onNodeWithTag("ai_pulse_scroll")
        val before = scroll.fetchSemanticsNode().boundsInRoot.bottom
        scrollToEnd()
        val last = compose.onNodeWithTag("pulse_track_${second.id}").assertIsDisplayed()
        val collapsedBottom = last.fetchSemanticsNode().boundsInRoot.bottom
        assertTrue(collapsedBottom <= before - 60)
        compose.runOnIdle { dock.intValue = 116 }
        val resized = scroll.fetchSemanticsNode().boundsInRoot.bottom
        assertEquals(before, resized, 1.1f)
        scrollToEnd()
        val expandedBottom = last.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.bottom
        assertTrue("Last track bottom $expandedBottom must clear dock top ${resized - 116}", expandedBottom <= resized - 116)
        assertEquals(56f, collapsedBottom - expandedBottom, 1.1f)
    }

    @Test
    @Config(qualifiers = "w1000dp-h550dp-land")
    fun landscapeUsesInlinePeriodsAndSideBySideInsights() {
        var period by mutableStateOf(ListeningPeriod.WEEKLY)
        compose.setContent { MaterialTheme {
            AiPulseScreen(true, period, { period = it }, {}, facts, history, localFailed = false, insight = null,
                onRetryInsight = {}, mode = PulseMode.COMFORT, onMode = {}, suggestions = emptyList(),
                discovery = null, discoveryLoading = false, onRefresh = {},
                onPlay = { _, _ -> }, onSave = {}, saving = false,
                snackbar = remember { SnackbarHostState() }, scroll = rememberLazyListState())
        } }
        val close = compose.onNodeWithTag("ai_pulse_close").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val lifetime = compose.onNodeWithTag("pulse_period_LIFETIME").assertIsDisplayed()
        val bounds = lifetime.fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.top < close.center.y && bounds.bottom > close.center.y && bounds.right < close.left)
        lifetime.performClick().assertIsSelected()
        val highlight = compose.onNodeWithText("Your Lifetime in Sound").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val replay = compose.onNodeWithTag("pulse_replay_entry").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(highlight.right < replay.left)
        compose.onNodeWithText("Sonic DNA").assertIsDisplayed()
        compose.onNodeWithText("Taste Evolution").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-port")
    fun replayEntryShowsTheCompletedMonth() {
        var date by mutableStateOf(java.time.LocalDate.of(2026, 12, 6))
        compose.setContent { MaterialTheme {
            AiPulseScreen(true, ListeningPeriod.WEEKLY, {}, {}, facts, history, localFailed = false, insight = null,
                onRetryInsight = {}, mode = PulseMode.COMFORT, onMode = {}, suggestions = emptyList(),
                discovery = null, discoveryLoading = false, onRefresh = {}, onPlay = { _, _ -> }, onSave = {},
                saving = false, snackbar = remember { SnackbarHostState() }, scroll = rememberLazyListState(),
                replayMonth = completedReplayMonth(date))
        } }
        compose.onNodeWithText("REPLAY Nov").assertIsDisplayed()
        compose.runOnIdle { date = java.time.LocalDate.of(2026, 12, 31) }
        compose.onNodeWithText("REPLAY Nov").assertIsDisplayed()
        compose.runOnIdle { date = java.time.LocalDate.of(2027, 1, 1) }
        compose.onNodeWithText("REPLAY Dec").assertIsDisplayed()
    }

    @Test fun switchingAnUncachedPeriodRetainsOneCoherentSetOfInsights() {
        var period by mutableStateOf(ListeningPeriod.WEEKLY)
        var monthlyReady by mutableStateOf(false)
        compose.setContent { MaterialTheme {
            val selected = if (period == ListeningPeriod.WEEKLY) facts
                else if (period == ListeningPeriod.MONTHLY && monthlyReady) facts.copy(summary = history.copy(plays = 38))
                else null
            AiPulseScreen(true, period, { period = it }, {}, selected, null, localFailed = false, insight = null,
                onRetryInsight = {}, mode = PulseMode.COMFORT, onMode = {}, suggestions = emptyList(),
                discovery = null, discoveryLoading = false, onRefresh = {}, onPlay = { _, _ -> }, onSave = {},
                saving = false, snackbar = remember { SnackbarHostState() }, scroll = rememberLazyListState())
        } }
        compose.onNodeWithTag("pulse_period_YEARLY").performClick().assertIsSelected()
        compose.onNodeWithText("Your Week in Sound").assertIsDisplayed()
        compose.onNodeWithText("Your Year in Sound").assertDoesNotExist()
        compose.onNodeWithTag("pulse_period_MONTHLY").performClick().assertIsSelected()
        compose.onNodeWithText("Your Week in Sound").assertIsDisplayed()
        compose.runOnIdle { monthlyReady = true }
        compose.onNodeWithText("Your Month in Sound").assertIsDisplayed()
        compose.onNodeWithText("Your Week in Sound").assertDoesNotExist()
    }

    @Test fun discoveryPlaybackShuffleSaveAndRefreshUseVerifiedTracks() {
        var mode by mutableStateOf(PulseMode.COMFORT)
        var played: Pair<MusicTrack, List<MusicTrack>>? = null
        var saved = emptyList<MusicTrack>()
        var refreshed = 0
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalArtworkRequestsActive provides false) {
                AiPulseScreen(true, ListeningPeriod.WEEKLY, {}, {}, facts, history,
                    localFailed = false, insight = PulseResult.Ready(PulseInsight("A familiar sound", "A rotation led by jazz.", "Jazz leads.", null)),
                    onRetryInsight = {}, mode = mode, onMode = { mode = it }, suggestions = picks,
                    discovery = PulseResult.Ready(picks), discoveryLoading = false, onRefresh = { refreshed++ },
                    onPlay = { song, queue -> played = song to queue }, onSave = { saved = it },
                    saving = false, snackbar = remember { SnackbarHostState() }, scroll = rememberLazyListState())
            }
        } }
        val list = compose.onNodeWithTag("ai_pulse_scroll")
        compose.onNodeWithText("Share Highlights").assertDoesNotExist()
        list.performScrollToNode(hasText("Sonic DNA"))
        compose.onNodeWithText("Share Your Sonic DNA").assertDoesNotExist()
        list.performScrollToNode(hasTestTag("pulse_mode_BEYOND"))
        compose.onNodeWithTag("pulse_mode_BEYOND").performClick()
        assertEquals(PulseMode.BEYOND, mode)
        list.performScrollToNode(hasTestTag("pulse_play_all"))
        compose.onNodeWithTag("pulse_play_all").performClick()
        assertEquals(track to listOf(track, second), played)
        list.performScrollToNode(hasTestTag("pulse_shuffle"))
        compose.onNodeWithTag("pulse_shuffle").performClick()
        assertEquals(setOf(track, second), played?.second?.toSet())
        assertEquals(played?.second?.first(), played?.first)
        list.performScrollToNode(hasTestTag("pulse_save"))
        compose.onNodeWithTag("pulse_save").performClick()
        assertEquals(listOf(track, second), saved)
        list.performScrollToNode(hasTestTag("pulse_refresh"))
        compose.onNodeWithTag("pulse_refresh").performClick()
        assertEquals(1, refreshed)
        list.performScrollToNode(hasTestTag("pulse_track_${second.id}"))
        compose.onNodeWithTag("pulse_track_${second.id}").performClick()
        assertEquals(second to listOf(track, second), played)
    }

    @Test fun loadingFailureEmptyAndDisconnectAreVisibleAcrossThemes() {
        var active by mutableStateOf(true)
        var current by mutableStateOf<PulseFacts?>(null)
        var error by mutableStateOf(false)
        var dark by mutableStateOf(false)
        var amoled by mutableStateOf(false)
        var retries = 0
        compose.setContent { MaterialTheme {
            val theme = ThemePresets.default(dark).toCustomThemeState()
            val colors = resolveAppThemeColors(dark, theme).copy(isAmoled = amoled)
            CompositionLocalProvider(LocalAppColors provides colors) {
                AiPulseScreen(active, ListeningPeriod.WEEKLY, {}, {}, current, null, localFailed = error, insight = null,
                    onRetryInsight = { retries++ }, mode = PulseMode.REDISCOVER, onMode = {}, suggestions = emptyList(),
                    discovery = PulseResult.Empty, discoveryLoading = false, onRefresh = {}, onPlay = { _, _ -> },
                    onSave = {}, saving = false, snackbar = remember { SnackbarHostState() },
                    scroll = rememberLazyListState())
            }
        } }
        compose.onNodeWithText("Loading your listening figures…").assertIsDisplayed()
        compose.runOnIdle { dark = true; amoled = true; error = true }
        compose.onNodeWithTag("pulse_retry_insight").performClick()
        assertEquals(1, retries)
        compose.runOnIdle {
            error = false
            current = facts.copy(summary = ListeningSummary(0, 0, emptyList(), emptyList()), repeatPlays = 0)
        }
        compose.onNodeWithText("No listening activity in this period yet.").assertIsDisplayed()
        compose.onNodeWithText("Sonic DNA").assertDoesNotExist()
        compose.runOnIdle { active = false }
        compose.onNodeWithTag("ai_pulse_close").assertIsDisplayed()
        compose.onNodeWithText("Connect and enable WavTape Ai", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("ai_pulse_scroll").assertDoesNotExist()
    }
}
