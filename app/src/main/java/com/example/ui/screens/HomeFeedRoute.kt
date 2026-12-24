package com.example.ui.screens

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.XtremeMusicApp
import com.example.assistant.AssistantMusicPreferences
import com.example.assistant.MOOD_STARTER_RETRY_MS
import com.example.connections.ConnectionStore
import com.example.data.local.AppLanguage
import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogArtist
import com.example.performance.AppDispatchers
import com.example.playback.PlayerUiState
import com.example.recommendation.MoodRadio
import com.example.recommendation.MoodRadioRequest
import com.example.ui.util.LocalArtworkRequestsActive
import com.example.ui.viewmodel.HomeViewModel
import com.example.ui.viewmodel.MostListenedArtist
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

@Composable
private fun retainedHomeFeed(prepareCoreTabs: suspend () -> Unit): HomeViewModel {
    val app = LocalContext.current.applicationContext as XtremeMusicApp
    val factory = remember(app) { HomeViewModel.provideFactory(app.repository, app.playbackManager, app, prepareCoreTabs) }
    return viewModel(factory = factory)
}

/**
 * Feed ownership stays inside the Home destination. The pager and dock have no
 * dependency on feed loading, cache restoration, or recommendation publication.
 * The Activity's ViewModelStore retains prepared feed data when this page leaves composition.
 */
@OptIn(kotlinx.coroutines.FlowPreview::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@Composable
internal fun HomeFeedRoute(
    player: androidx.compose.runtime.State<PlayerUiState>,
    listState: LazyListState,
    isVisible: Boolean,
    onOpenArtist: (CatalogArtist) -> Unit,
    onTrackClick: (MusicTrack, List<MusicTrack>) -> Unit,
    onShuffleQuickPicks: (MusicTrack, List<MusicTrack>) -> Unit,
    onToggleFavorite: (MusicTrack) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenJam: (() -> Unit)? = null,
    isJamActive: Boolean = false,
    onPlayInfiniteRadio: (MusicTrack?) -> Unit,
    onAddToQueue: (MusicTrack) -> Unit,
    onPlayArtistRadio: (MostListenedArtist) -> Unit,
    onPlayMoodRadio: (MoodRadio) -> Unit,
    onWarmMoodRadio: suspend (List<MoodRadio>, Boolean, suspend (Map<MoodRadio, List<String>>) -> Unit) -> Map<MoodRadio, List<String>>,
    moodRadioRequest: StateFlow<MoodRadioRequest>,
    isStartingRadio: Boolean,
    onOpenCatalog: (com.example.data.repository.CatalogDestination) -> Unit = {},
    prepareCoreTabs: suspend () -> Unit = {}
) {
    val feed = retainedHomeFeed(prepareCoreTabs)
    val context = LocalContext.current
    val connections = remember(context) { ConnectionStore.get(context) }
    val aiScope = remember(connections) {
        connections.state.map { if (it.usesAiRecommendations) it.assistant.revision else null }.distinctUntilChanged()
    }
    val revision by aiScope.collectAsStateWithLifecycle(connections.state.value.let {
        if (it.usesAiRecommendations) it.assistant.revision else null
    })
    val showMoodRadio = revision != null
    val moodRequest by moodRadioRequest.collectAsStateWithLifecycle()
    val profile by feed.userProfile.collectAsStateWithLifecycle()
    val language = AppLanguage.catalogTag
    val preferences = remember(profile, language) { AssistantMusicPreferences.from(profile, language) }
    var moodArtwork by remember(revision, preferences) { mutableStateOf(emptyMap<MoodRadio, List<String>>()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val artworkActive = LocalArtworkRequestsActive.current && isVisible && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val demand = remember(revision, preferences) { kotlinx.coroutines.flow.MutableStateFlow<List<MoodRadio>>(emptyList()) }
    val loadingMood by rememberUpdatedState(moodRequest.loading != null)
    val warmMoods by rememberUpdatedState(onWarmMoodRadio)
    LaunchedEffect(lifecycle, revision, preferences, isVisible) {
        if (!isVisible || !showMoodRadio) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            fun publish(warmed: Map<MoodRadio, List<String>>) {
                val changed = warmed.filter { (mood, covers) -> covers.isNotEmpty() && moodArtwork[mood] != covers }
                if (changed.isNotEmpty()) moodArtwork = moodArtwork + changed
            }
            publish(warmMoods(MoodRadio.entries, false) {})
            demand.map { it.isNotEmpty() }.distinctUntilChanged().collectLatest { nearby ->
                if (!nearby) return@collectLatest
                demand.debounce(150L).transformLatest { moods ->
                    if (moods.isNotEmpty()) {
                        emit(moods)
                        // One retry while those cards remain near the viewport.
                        delay(MOOD_STARTER_RETRY_MS)
                        emit(moods)
                    }
                }.conflate().collect {
                    snapshotFlow { (!player.value.isLoading && !loadingMood) || demand.value.isEmpty() }.first { it }
                    val needed = demand.value.filter { moodArtwork[it].orEmpty().size < 3 }
                    if (needed.isNotEmpty()) {
                        publish(warmMoods(needed, true) { progress -> withContext(AppDispatchers.Main) { publish(progress) } })
                    }
                }
            }
        }
    }
    LaunchedEffect(feed, lifecycle, isVisible) {
        if (isVisible) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            feed.setHomeVisible(true)
            try { awaitCancellation() } finally { feed.setHomeVisible(false) }
        }
    }
    CompositionLocalProvider(LocalArtworkRequestsActive provides artworkActive) {
        HomeScreen(
            homeViewModel = feed,
            homePlayer = player,
            listState = listState,
            onOpenArtist = onOpenArtist,
            onOpenCatalog = onOpenCatalog,
            onTrackClick = onTrackClick,
            onShuffleQuickPicks = onShuffleQuickPicks,
            onToggleFavorite = onToggleFavorite,
            onOpenSettings = onOpenSettings,
            onOpenJam = onOpenJam,
            isJamActive = isJamActive,
            onPlayInfiniteRadio = onPlayInfiniteRadio,
            onAddToQueue = onAddToQueue,
            onPlayArtistRadio = onPlayArtistRadio,
            onPlayMoodRadio = onPlayMoodRadio.takeIf { showMoodRadio },
            startingMood = moodRequest.loading,
            moodRadioFailed = moodRequest.failed,
            moodArtwork = moodArtwork,
            onMoodArtworkDemand = { demand.value = it },
            isStartingRadio = isStartingRadio
        )
    }
}
