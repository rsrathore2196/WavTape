package com.example.ui.screens

import android.content.Intent
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.example.R
import com.example.assistant.*
import com.example.connections.ConnectionStore
import com.example.data.local.ListeningPeriod
import com.example.data.local.UserProfile
import com.example.data.model.MusicTrack
import com.example.data.repository.ListeningStatsRepository
import com.example.performance.AppDispatchers
import com.example.ui.components.CreatePlaylistDialog
import com.example.ui.theme.LocalAppColors
import com.example.ui.util.ListeningStatsImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AiPulseRoute(
    initialPeriod: ListeningPeriod,
    isVisible: Boolean,
    profileState: StateFlow<UserProfile>?,
    onPlay: (MusicTrack, List<MusicTrack>) -> Unit,
    onSavePlaylist: suspend (String, String, List<MusicTrack>) -> Long,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val connection = remember(app) { ConnectionStore.get(app) }
    val revision by remember(connection) { connection.aiToolAvailability() }
        .collectAsStateWithLifecycle(connection.state.value.assistant.takeIf { it.available }?.revision)
    val history = remember(app) { ListeningStatsRepository.get(app) }
    val profile = profileState?.collectAsStateWithLifecycle()?.value ?: UserProfile()
    val language = LocalConfiguration.current.locales[0].toLanguageTag()
    val catalogueLanguage = com.example.data.local.AppLanguage.catalogTag
    val preferences = remember(profile, catalogueLanguage) { AssistantMusicPreferences.from(profile, catalogueLanguage) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scroll = rememberLazyListState()
    var period by rememberSaveable { mutableStateOf(initialPeriod) }
    var mode by rememberSaveable { mutableStateOf(PulseMode.COMFORT) }
    var discover by rememberSaveable { mutableStateOf(false) }
    var localRetry by remember { mutableIntStateOf(0) }
    var insightRetry by remember(period) { mutableIntStateOf(0) }
    var discoveryRetry by remember(mode, preferences, language) { mutableIntStateOf(0) }
    val local = remember(period, localRetry) { mutableStateOf<PulseFacts?>(null) }
    var localFailed by remember(period, localRetry) { mutableStateOf(false) }
    LaunchedEffect(isVisible, lifecycle, revision, period, localRetry) {
        if (!isVisible || revision == null || local.value != null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (local.value == null) {
                try {
                    val snapshot = history.pulseHistory(period)
                    local.value = withContext(AppDispatchers.CpuBounded) { pulseFacts(snapshot) }
                    localFailed = false
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { localFailed = true }
            }
        }
    }
    val facts = local.value
    var insight by remember(revision, period, language, facts) { mutableStateOf<PulseResult<PulseInsight>?>(null) }
    var handledInsightRetry by remember(revision, period, language, facts) { mutableIntStateOf(-1) }
    LaunchedEffect(isVisible, lifecycle, revision, facts, language, insightRetry) {
        if (!isVisible || revision == null || facts == null || !facts.canInterpret) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (handledInsightRetry != insightRetry) {
                insight = null
                insight = AiPulse.insight(connection, facts, language, refresh = insightRetry > 0)
                handledInsightRetry = insightRetry
            }
        }
    }

    LaunchedEffect(isVisible, revision, scroll) {
        if (!isVisible || revision == null || discover) return@LaunchedEffect
        snapshotFlow { scroll.layoutInfo.visibleItemsInfo.any { it.key == "pulse_discovery_modes" } }.first { it }
        discover = true
    }
    val results = remember(revision, preferences, language) { mutableStateMapOf<PulseMode, PulseResult<List<PulseSuggestion>>>() }
    val savedResults = remember(revision, preferences, language) { mutableStateMapOf<PulseMode, List<PulseSuggestion>>() }
    val refreshes = remember(revision, preferences, language) { mutableStateMapOf<PulseMode, Int>() }
    LaunchedEffect(isVisible, lifecycle, revision, mode, preferences, language, discover, discoveryRetry) {
        if (!isVisible || revision == null || !discover) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val refresh = discoveryRetry > (refreshes[mode] ?: 0)
            if (results[mode] == null || refresh) {
                results.remove(mode)
                val others = savedResults.filterKeys { it != mode }.values.flatten().map(PulseSuggestion::track)
                val old = savedResults[mode].orEmpty().map(PulseSuggestion::track)
                val next = try {
                    AiPulse.discover(connection, history, mode, preferences, language, refresh, others, old)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { PulseResult.Unavailable }
                if (next is PulseResult.Ready) savedResults[mode] = next.value
                results[mode] = next
                refreshes[mode] = discoveryRetry
            }
        }
    }

    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val colors = LocalAppColors.current
    var playlistTracks by remember(revision) { mutableStateOf<List<MusicTrack>?>(null) }
    var saving by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    val activeDiscovery = results[mode]
    AiPulseScreen(
        available = revision != null, period = period, onPeriod = { period = it }, onClose = onClose, handleBack = isVisible,
        facts = facts, cachedSummary = history.peek(period), localFailed = localFailed, insight = insight,
        onRetryInsight = { if (localFailed) localRetry++ else insightRetry++ },
        mode = mode, onMode = { mode = it; discover = true },
        suggestions = savedResults[mode].orEmpty(), discovery = activeDiscovery,
        discoveryLoading = discover && activeDiscovery == null,
        onRefresh = { discover = true; discoveryRetry = (refreshes[mode] ?: 0) + 1 },
        onPlay = onPlay, saving = saving, sharing = sharing, snackbar = snackbar, scroll = scroll,
        onSave = { playlistTracks = it },
        onShare = { poster ->
            if (!sharing) {
                sharing = true
                scope.launch {
                    try {
                        val image = ListeningStatsImage.createPulse(app, poster, colors.isDark)
                        context.startActivity(Intent.createChooser(ListeningStatsImage.shareIntent(context, image, "WavTape AI Pulse"), null))
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { snackbar.showSnackbar(context.getString(R.string.pulse_share_failed)) }
                    finally { sharing = false }
                }
            }
        }
    )
    playlistTracks?.let { tracks ->
        CreatePlaylistDialog(isDarkMode = colors.isDark, onDismiss = { playlistTracks = null }, onConfirm = { name, description ->
            playlistTracks = null
            if (!saving && revision != null) {
                saving = true
                scope.launch {
                    try {
                        val id = onSavePlaylist(name, description, tracks)
                        check(id > 0)
                        snackbar.showSnackbar(context.getString(R.string.pulse_playlist_saved))
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { snackbar.showSnackbar(context.getString(R.string.pulse_playlist_failed)) }
                    finally { saving = false }
                }
            }
        })
    }
}
