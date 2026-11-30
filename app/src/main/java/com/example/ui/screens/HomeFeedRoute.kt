package com.example.ui.screens

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.XtremeMusicApp
import com.example.connections.ConnectionStore
import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogArtist
import com.example.playback.PlayerUiState
import com.example.recommendation.MoodRadio
import com.example.recommendation.MoodRadioRequest
import com.example.ui.viewmodel.HomeViewModel
import com.example.ui.viewmodel.MostListenedArtist
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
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
    onPlayInfiniteRadio: (MusicTrack?) -> Unit,
    onAddToQueue: (MusicTrack) -> Unit,
    onPlayArtistRadio: (MostListenedArtist) -> Unit,
    onPlayMoodRadio: (MoodRadio) -> Unit,
    onWarmMoodRadio: suspend (List<MoodRadio>) -> Unit,
    moodRadioRequest: StateFlow<MoodRadioRequest>,
    isStartingRadio: Boolean,
    onOpenCatalog: (com.example.data.repository.CatalogDestination) -> Unit = {},
    prepareCoreTabs: suspend () -> Unit = {}
) {
    val feed = retainedHomeFeed(prepareCoreTabs)
    val context = LocalContext.current
    val connections = remember(context) { ConnectionStore.get(context) }
    val aiAvailability = remember(connections) { connections.state.map { it.usesAiRecommendations }.distinctUntilChanged() }
    val showMoodRadio by aiAvailability.collectAsStateWithLifecycle(connections.state.value.usesAiRecommendations)
    val moodRequest by moodRadioRequest.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val warmVisibleMoods: suspend (List<MoodRadio>) -> Unit = remember(lifecycle, onWarmMoodRadio) {
        { moods -> lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { onWarmMoodRadio(moods) } }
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
        onPlayInfiniteRadio = onPlayInfiniteRadio,
        onAddToQueue = onAddToQueue,
        onPlayArtistRadio = onPlayArtistRadio,
        onPlayMoodRadio = onPlayMoodRadio.takeIf { showMoodRadio },
        startingMood = moodRequest.loading,
        moodRadioFailed = moodRequest.failed,
        onWarmMoodRadio = warmVisibleMoods.takeIf { isVisible && showMoodRadio },
        isStartingRadio = isStartingRadio
    )
}
