package com.example.ui.screens

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.XtremeMusicApp
import com.example.BuildConfig
import com.example.assistant.AssistantDestination
import com.example.assistant.WavTapeAiDialog
import com.example.connections.ConnectionStore
import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogArtist
import com.example.playback.PlayerUiState
import com.example.ui.viewmodel.HomeViewModel
import com.example.ui.viewmodel.MostListenedArtist
import com.example.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.awaitCancellation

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
    isStartingRadio: Boolean,
    onOpenCatalog: (com.example.data.repository.CatalogDestination) -> Unit = {},
    prepareCoreTabs: suspend () -> Unit = {},
    assistantPlayer: PlayerViewModel? = null,
    onAssistantNavigate: (AssistantDestination) -> Unit = {}
) {
    val feed = retainedHomeFeed(prepareCoreTabs)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(feed, lifecycle, isVisible) {
        if (isVisible) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            feed.setHomeVisible(true)
            try { awaitCancellation() } finally { feed.setHomeVisible(false) }
        }
    }
    val context = LocalContext.current
    var openAssistant: (() -> Unit)? = null
    if (BuildConfig.WAVTAPE_AI_BETA && assistantPlayer != null) {
        val store = remember(context) { ConnectionStore.get(context) }
        val state by store.state.collectAsStateWithLifecycle()
        var requested by remember { mutableStateOf(false) }
        LaunchedEffect(isVisible, state.assistant.available, state.assistant.revision) {
            if (!isVisible || !state.assistant.available) requested = false
        }
        if (state.assistant.available) {
            openAssistant = { requested = true }
            if (isVisible && requested) WavTapeAiDialog(store, state.assistant, assistantPlayer, onAssistantNavigate) { requested = false }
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
        onOpenAssistant = openAssistant,
        onPlayInfiniteRadio = onPlayInfiniteRadio,
        onAddToQueue = onAddToQueue,
        onPlayArtistRadio = onPlayArtistRadio,
        isStartingRadio = isStartingRadio
    )
}
