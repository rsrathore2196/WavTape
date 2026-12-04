package com.example.ui.screens

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.imageLoader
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
import com.example.ui.viewmodel.HomeViewModel
import com.example.ui.viewmodel.MostListenedArtist
import com.example.ui.util.buildOptimizedImageRequest
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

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
@Composable
internal fun HomeFeedRoute(
    player: PlayerUiState,
    listState: LazyListState,
    isVisible: Boolean,
    onOpenArtist: (CatalogArtist) -> Unit,
    onTrackClick: (MusicTrack, List<MusicTrack>) -> Unit,
    onShuffleQuickPicks: (MusicTrack, List<MusicTrack>) -> Unit,
    onToggleFavorite: (MusicTrack) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenEcho: (() -> Unit)?,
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
    val density = LocalDensity.current
    val mayFetchMoods by rememberUpdatedState(!player.isLoading && moodRequest.loading == null)
    LaunchedEffect(lifecycle, revision, preferences, isVisible, onWarmMoodRadio, density) {
        if (!isVisible || !showMoodRadio) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val imagePermits = Semaphore(3)
            val submitted = mutableSetOf<Pair<String, Int>>()
            fun publish(warmed: Map<MoodRadio, List<String>>) {
                val changed = warmed.filter { (mood, covers) -> covers.isNotEmpty() && moodArtwork[mood] != covers }
                if (changed.isNotEmpty()) moodArtwork = moodArtwork + changed
                for (covers in warmed.values) covers.forEachIndexed { index, url ->
                    val decodeSize = moodCoverDecodeSize(density, index == 0)
                    if (submitted.add(url to decodeSize.width)) launch(AppDispatchers.Io) {
                        imagePermits.withPermit {
                            context.imageLoader.execute(buildOptimizedImageRequest(context, url, 192, track = null,
                                preferStableArtwork = false, decodeSize = decodeSize, visibleThumbnail = true,
                                requireSquareSongArtwork = true))
                        }
                    }
                }
            }
            fun incompleteMoods() = MoodRadio.entries.filter { moodArtwork[it].orEmpty().size < 3 }
            suspend fun warmMissing() {
                if (incompleteMoods().isEmpty()) return
                // Wait before starting optional work. During verification the shared
                // discovery gate handles playback priority without discarding partial results.
                snapshotFlow { mayFetchMoods }.first { it }
                val warmed = onWarmMoodRadio(incompleteMoods(), true) { progress ->
                    withContext(AppDispatchers.Main) { publish(progress) }
                }
                publish(warmed)
            }
            publish(onWarmMoodRadio(MoodRadio.entries, false) {})
            warmMissing()
            if (incompleteMoods().isNotEmpty()) {
                delay(MOOD_STARTER_RETRY_MS)
                warmMissing()
            }
        }
    }
    LaunchedEffect(feed, lifecycle, isVisible) {
        if (isVisible) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            feed.setHomeVisible(true)
            try { awaitCancellation() } finally { feed.setHomeVisible(false) }
        }
    }
    HomeScreen(
        homeViewModel = feed,
        playerUiState = player,
        listState = listState,
        onOpenArtist = onOpenArtist,
        onOpenCatalog = onOpenCatalog,
        currentPlayingTrackId = player.currentTrack?.id,
        isPlaying = player.isPlaying,
        isAutoplayEnabled = player.isAutoplayEnabled,
        currentTrack = player.currentTrack,
        onTrackClick = onTrackClick,
        onShuffleQuickPicks = onShuffleQuickPicks,
        onToggleFavorite = onToggleFavorite,
        onOpenSettings = onOpenSettings,
        onOpenEcho = onOpenEcho,
        onPlayInfiniteRadio = onPlayInfiniteRadio,
        onAddToQueue = onAddToQueue,
        onPlayArtistRadio = onPlayArtistRadio,
        onPlayMoodRadio = onPlayMoodRadio.takeIf { showMoodRadio },
        startingMood = moodRequest.loading,
        moodRadioFailed = moodRequest.failed,
        moodArtwork = moodArtwork,
        isStartingRadio = isStartingRadio
    )
}
