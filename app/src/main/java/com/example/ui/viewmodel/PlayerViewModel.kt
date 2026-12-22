package com.example.ui.viewmodel

import com.example.assistant.AssistantMusicPreferences
import com.example.connections.ConnectionStore
import com.example.data.local.AppLanguage
import com.example.recommendation.MoodRadio
import com.example.recommendation.MoodRadioRequest
import com.example.recommendation.PersonalRecommendations

import com.example.performance.AppDispatchers
import com.example.downloads.playableSavedTracks
import com.example.downloads.playableQueue
import kotlinx.coroutines.isActive

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.importer.ImportedTrackMeta
import com.example.data.importer.PlaylistImportEngine
import com.example.data.importer.PlaylistImportSummary
import com.example.data.importer.MatchResult
import com.example.data.importer.MatchStatus
import com.example.data.local.PlaylistEntity
import com.example.data.local.PlaylistWithTracks
import com.example.data.model.MusicTrack
import com.example.data.model.CollectionPlaybackTarget
import com.example.data.model.TrackLyrics
import com.example.data.model.SongIdentity
import com.example.data.remote.LyricsProvider
import com.example.data.remote.MusicDataSource
import com.example.data.repository.MusicRepository
import com.example.data.repository.SearchResultCategory
import com.example.data.repository.ExploreCategory
import com.example.playback.AudioQuality
import com.example.playback.PlaybackManager
import com.example.playback.PlayerUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.stateIn
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.ConcurrentHashMap

@Immutable
sealed interface PlaylistImportStep {
    object Idle : PlaylistImportStep
    data class Fetching(val platform: String, val message: String) : PlaylistImportStep
    data class Matching(
        val platform: String,
        val playlistTitle: String,
        val current: Int,
        val total: Int,
        val currentTrackName: String,
        val matchedCount: Int
    ) : PlaylistImportStep
    data class Summary(val summary: PlaylistImportSummary) : PlaylistImportStep
    data class Saving(val title: String) : PlaylistImportStep
    data class Success(val playlistId: Long, val playlistTitle: String, val trackCount: Int) : PlaylistImportStep
    data class Error(val message: String) : PlaylistImportStep
}

@Immutable
data class PlaylistImportUiState(
    val isDialogOpen: Boolean = false,
    val selectedPlatform: String = "Link", // "Link", "Spotify", "YouTube Music", "Apple Music", "CSV/Text"
    val inputUrlOrText: String = "",
    val directApiKeyOrToken: String = "",
    val step: PlaylistImportStep = PlaylistImportStep.Idle,
    val customTitle: String = "",
    val customDescription: String = "",
    val lastSummary: PlaylistImportSummary? = null,
    val retryingRows: Set<Int> = emptySet(),
    val retryMessages: Map<Int, String> = emptyMap()
)

@Immutable
data class SearchUiState(
    val query: String = "",
    val isSearching: Boolean = false,
    val selectedGenre: String = "All",
    val selectedSource: String = "All", // "All", "HD Stream", "Extended Stream"
    val result: SearchResultCategory = SearchResultCategory(),
    val recentSearches: List<String> = emptyList(),
    val recentSearchEntries: List<com.example.search.RecentSearchEntry> = emptyList(),
    val displayDirectTracks: List<MusicTrack>? = null,
    val matchingPlaylistGenres: List<String>? = null,
    internal val requestId: Long = 0L,
    val exploreCategories: List<ExploreCategory> = emptyList(),
    val exploreIndexReady: Boolean = false,
    val selectedExploreCategory: ExploreCategory? = null,
    val isExploreLoading: Boolean = false,
    val genreError: String? = null
)

/** Navigation has no dependency on queue enrichment, decoder details or progress. */
internal fun navigationPlayerSnapshot(state: PlayerUiState) = PlayerUiState(
    currentTrack = state.currentTrack, isPlaying = state.isPlaying, isLoading = state.isLoading,
    isAutoplayEnabled = state.isAutoplayEnabled, isInfiniteRadio = state.isInfiniteRadio)

internal fun playbackPresentationSnapshot(state: PlayerUiState) = state.copy(
    currentPositionMs = if (state.isPlaying) 0L else state.currentPositionMs,
    bufferedPositionMs = 0L, queue = emptyList(), currentIndex = 0,
    nextRecommendedTrack = null, infiniteAutoplayTracks = emptyList(), sessionMemoryCount = 0)

internal fun queuePlayerSnapshot(state: PlayerUiState) = PlayerUiState(
    queue = state.queue, currentIndex = state.currentIndex, currentTrack = state.currentTrack,
    isAutoplayEnabled = state.isAutoplayEnabled, nextRecommendedTrack = state.nextRecommendedTrack)

/** Catalog annotations observe local favorites only while a foreground destination uses them. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun visibleCatalogFavoriteIds(
    visible: kotlinx.coroutines.flow.Flow<Boolean>,
    foreground: kotlinx.coroutines.flow.Flow<Boolean>,
    source: () -> kotlinx.coroutines.flow.Flow<List<MusicTrack>>,
    awaitNavigation: suspend () -> Unit = {
        com.example.performance.BackgroundWorkCoordinator.awaitNavigationIdle(requireForeground = true)
    }
): kotlinx.coroutines.flow.Flow<Set<String>> = combine(visible, foreground) { shown, active -> shown && active }
    .distinctUntilChanged().flatMapLatest { active ->
        if (active) kotlinx.coroutines.flow.flow {
            awaitNavigation()
            emitAll(source())
        } else emptyFlow()
    }.map { tracks -> tracks.mapTo(hashSetOf()) { it.id } }.distinctUntilChanged()
    .flowOn(AppDispatchers.CpuBounded)

data class OnboardingRestoreState(
    val restoring: Boolean = false,
    val error: String? = null,
    val profileForDetails: com.example.data.local.UserProfile? = null
)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PlayerViewModel(
    private val repository: MusicRepository,
    private val playbackManager: PlaybackManager,
    private val application: android.app.Application = com.example.XtremeMusicApp.getInstance()
) : ViewModel() {
    private val playbackLaunches = PlaybackLaunchOwner()


    private val derivedStateDispatcher = AppDispatchers.CpuBounded
    private val derivedStateScope = viewModelScope + derivedStateDispatcher
    val playerUiState: StateFlow<PlayerUiState> = playbackManager.uiState
    private val playerCover = com.example.ui.util.selectedPlayerCover
    private val fullPlayerArtworkDemand = MutableStateFlow(false)
    private val coverArtworkDemand = combine(fullPlayerArtworkDemand,
        playerUiState.map { it.isLoading }.distinctUntilChanged()) { full, selecting -> full || selecting }
        .stateIn(viewModelScope + AppDispatchers.Presentation, SharingStarted.WhileSubscribed(5_000L), false)
    internal fun setFullPlayerArtworkDemand(visible: Boolean) {
        if (fullPlayerArtworkDemand.value != visible) {
            fullPlayerArtworkDemand.value = visible
            com.example.performance.BackgroundWorkCoordinator.admissionChanged()
        }
    }
    private val playerArtworkPrefetch = com.example.ui.util.prepareCurrentPlayerArtwork(
        application, playerUiState.map { it.currentTrack },
        com.example.performance.BackgroundWorkCoordinator.uiForeground, viewModelScope,
        fullPlayerVisible = fullPlayerArtworkDemand, coverUrgency = coverArtworkDemand)
    private val upcomingArtworkPrefetch = com.example.ui.util.prepareUpcomingPlayerArtwork(
        application,
        playerUiState.map { state ->
            state.queue.getOrNull(state.currentIndex + 1)?.takeIf { it.id != state.currentTrack?.id }
                ?: state.nextRecommendedTrack?.takeIf { it.id != state.currentTrack?.id }
        },
        com.example.performance.BackgroundWorkCoordinator.uiForeground,
        viewModelScope
    )
    // Progress has dedicated flows/providers. It must not invalidate the entire navigation tree.
    // Paused positions remain observable so external seeks still update the stationary player.
    val playbackPresentationState = kotlinx.coroutines.flow.combine(
        playerUiState.map(::playbackPresentationSnapshot).distinctUntilChanged(), playerCover
    ) { state, cover -> com.example.ui.util.playerCoverState(state, cover) }
        .distinctUntilChanged().flowOn(AppDispatchers.Presentation)
        .stateIn(viewModelScope + AppDispatchers.Presentation, SharingStarted.WhileSubscribed(5_000L),
            com.example.ui.util.playerCoverState(playbackPresentationSnapshot(playerUiState.value), playerCover.value))
    internal val queuePresentation = combine(
        playerUiState.map(::queuePlayerSnapshot).distinctUntilChanged(), playerCover
    ) { state, cover -> com.example.ui.util.playerCoverState(state, cover) }
        .distinctUntilChanged().flowOn(AppDispatchers.Presentation)
    internal fun currentQueuePresentation() = com.example.ui.util.playerCoverState(
        queuePlayerSnapshot(playerUiState.value), playerCover.value)
    val navigationPlayerUiState = kotlinx.coroutines.flow.combine(
        playerUiState.map(::navigationPlayerSnapshot).distinctUntilChanged(), playerCover
    ) { state, cover -> com.example.ui.util.playerCoverState(state, cover) }
        .distinctUntilChanged().flowOn(AppDispatchers.Presentation)
        .stateIn(viewModelScope + AppDispatchers.Presentation, SharingStarted.WhileSubscribed(5_000L),
            com.example.ui.util.playerCoverState(navigationPlayerSnapshot(playerUiState.value), playerCover.value))

    val playbackPosition: StateFlow<Long> = playbackManager.playbackPosition
    val bufferedPosition: StateFlow<Long> = playbackManager.bufferedPosition
    val trackDuration: StateFlow<Long> = playbackManager.trackDuration
    val currentPosition: Long get() = playbackManager.currentPlaybackPositionMs

    val selectedQuality: StateFlow<AudioQuality> = playbackManager.uiState
        .map { it.selectedQuality }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), playbackManager.uiState.value.selectedQuality)

    val currentPlayingTrackId: StateFlow<String?> = playbackManager.uiState
        .map { it.currentTrack?.id }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), null)

    private val _currentLyrics = MutableStateFlow<TrackLyrics?>(null)
    val currentLyrics: StateFlow<TrackLyrics?> = _currentLyrics.asStateFlow()
    private var lyricsJob: Job? = null
    private var lastObservedLyricsIdentity: SongIdentity? = null
    private val lyricsRequestGeneration = AtomicLong()
    private var lyricsPrefetchStarted = false
    private var lyricsPrefetchAdmission: Job? = null
    @Volatile private var lyricsLookupComplete = false
    @Volatile private var lyricsVisible = false

    private val _catalogTracks = MutableStateFlow<List<MusicTrack>>(emptyList())
    val catalogTracks: StateFlow<List<MusicTrack>> = _catalogTracks.asStateFlow()

    val catalogBrowser = CatalogBrowserState(
        repository = repository.catalogBrowser,
        scope = viewModelScope,
        initialQuality = playbackManager.uiState.value.selectedQuality,
        addonSearch = { query, policy -> com.example.data.remote.StreamingAddons.search(application, query, policy) },
        addonSearchOutcome = { query, policy -> com.example.data.remote.StreamingAddons.searchDiscovery(application, query, policy) },
        addonSelectiveSearchOutcome = { query, policy, onlySourceIds ->
            com.example.data.remote.StreamingAddons.searchDiscovery(application, query, policy, onlySourceIds)
        },
        regionProvider = { userProfile.value.countryCode.ifBlank { "US" } },
        languageProvider = { com.example.data.local.AppLanguage.catalogTag },
        recentEntriesProvider = { _searchState.value.recentSearchEntries },
        appContext = application,
        isPlaybackBuffering = { playbackManager.uiState.value.isLoading },
        allowSupplementalDiscovery = false
    )

    private val _searchState = MutableStateFlow(SearchUiState())
    fun hasActiveSearch(): Boolean = _searchState.value.let {
        it.query.isNotBlank() || it.selectedGenre != "All" || it.selectedExploreCategory != null
    }
    fun resetSearchNavigation() {
        selectGenre("All")
        if (_searchState.value.query.isNotBlank()) onSearchQueryChange("")
    }
    val searchState: StateFlow<SearchUiState> = _searchState.map { state ->
        val results = state.result
        val raw = results.exactMatches.ifEmpty { results.songs }
        val direct = when (state.selectedSource) {
            "HD Stream" -> results.jioMatches.ifEmpty { raw.filter { it.source != "Extended Stream" && !it.id.startsWith("yt_") } }
            "Extended Stream" -> results.ytMatches.ifEmpty { raw.filter { it.source == "Extended Stream" || it.id.startsWith("yt_") } }
            else -> raw
        }
        state.copy(displayDirectTracks = if (state.query.isNotBlank()) direct.take(5) else direct,
            matchingPlaylistGenres = state.exploreCategories.map { it.title }.distinct()
                .let { names ->
                    names.filter { it.contains(state.query, ignoreCase = true) }.ifEmpty { names.take(6) }
                })
    }.flowOn(derivedStateDispatcher)
        .stateIn(derivedStateScope, SharingStarted.WhileSubscribed(5_000L), _searchState.value)

    private val _selectedPlaylistTracks = MutableStateFlow<PlaylistWithTracks?>(null)
    val selectedPlaylistTracks: StateFlow<PlaylistWithTracks?> = _selectedPlaylistTracks.asStateFlow()

    private var searchJob: Job? = null
    private var exploreIndexJob: Job? = null
    @Volatile private var exploreVisible = false
    private val exploreIndexGeneration = AtomicLong()
    private var exploreIndexContext = ""
    private var exploreIndexLoadedAt = 0L
    private var exploreIndexFailedAt = 0L
    private val legacySearchGeneration = AtomicLong()
    private val recentSearchDispatcher = AppDispatchers.Io
    private val recentSearchMutex = Mutex()
    private var restoredRecentSearchRevision: Long? = null
    private val recentSearchRevision = AtomicLong()
    private val favoriteUpdateMutex = Mutex()
    private var playlistTracksJob: Job? = null

    // Reuse the ViewModel's lifecycle job while keeping large-list publication off Main.
    private val libraryDataScope = viewModelScope + derivedStateDispatcher

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun <T> retainedLibraryData(initial: T, source: () -> kotlinx.coroutines.flow.Flow<T>): StateFlow<T> =
        com.example.performance.BackgroundWorkCoordinator.uiForeground.flatMapLatest { foreground ->
            if (foreground) kotlinx.coroutines.flow.flow {
                com.example.performance.BackgroundWorkCoordinator.awaitNavigationIdle(requireForeground = true)
                try {
                    source().collect {
                        emit(it)
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (error: Exception) {
                    android.util.Log.w("PlayerViewModel", "Local library snapshot unavailable", error)
                }
            } else emptyFlow()
        // Keep local library flows warm across short tab switches while still releasing immediately on background.
        }.stateIn(libraryDataScope, SharingStarted.WhileSubscribed(30_000L), initial)

    private val _libraryMessages = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)
    val libraryMessages = _libraryMessages.asSharedFlow()
    val libraryFailures = repository.libraryFailures
    fun retryLocalLibrary() = repository.retryLocalLibrary()

    private fun libraryCommand(operation: String, block: suspend () -> Unit) = viewModelScope.launch {
        try { block() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            android.util.Log.w("PlayerViewModel", "Library operation failed: $operation", error)
            _libraryMessages.emit("Couldn't $operation. Please try again.")
        }
    }

    val favoriteTracks: StateFlow<List<MusicTrack>> = retainedLibraryData(repository.retainedFavoriteTracks) {
        repository.getFavoriteTracks()
    }
    val favoriteTrackCount: StateFlow<Int> = retainedLibraryData(repository.retainedFavoriteTracks.size) { repository.observeFavoriteCount() }
    fun playLikedSongs() {
        activePlaybackLaunchJob?.cancel()
        activePlaybackLaunchJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            val songs = withContext(AppDispatchers.Io) { repository.getFavoriteTracks().first() }
            ensureActive()
            songs.firstOrNull()?.let { playbackManager.playTrack(it, songs) }
        }
    }

    val recentlyPlayed: StateFlow<List<MusicTrack>> = retainedLibraryData(repository.retainedRecentlyPlayed) {
        repository.getRecentlyPlayedTracks()
    }

    // Foreground collectors replay the repository's one shared Room snapshot.
    // Hidden screens retain the last value and stop observing when no consumer remains.
    private val _preparedPlaylists = MutableStateFlow(repository.retainedPlaylists)
    val playlists: StateFlow<List<PlaylistEntity>> = _preparedPlaylists.asStateFlow()
    private val corePreparationMutex = Mutex()
    private var corePreparation: Pair<String, Deferred<Unit>>? = null

    /** Data-only prewarm; early tab actions retain their own foreground request paths. */
    suspend fun prepareStartupTabs() {
        val profile = userProfile.value
        val key = "${profile.countryCode}|${com.example.data.local.AppLanguage.catalogTag}"
        val pending = corePreparationMutex.withLock {
            corePreparation?.takeIf { it.first == key }?.second ?: run {
              corePreparation?.second?.cancel()
              viewModelScope.async<Unit>(AppDispatchers.Io + com.example.performance.WorkClassification(
                  com.example.performance.WorkClass.VISIBLE_CONTENT)) {
                com.example.performance.SequentialBackgroundConductor.prepareTab("Startup Search cache") {
                    com.example.performance.BackgroundWorkCoordinator.traceWork("Startup Search cache") {
                        try {
                            val categories = withTimeoutOrNull(3_000L) { repository.cachedExploreCategories(profile) }.orEmpty()
                            ensureActive()
                            if (categories.isNotEmpty() && userProfile.value.countryCode == profile.countryCode &&
                                !_searchState.value.exploreIndexReady) _searchState.update { it.copy(exploreCategories = categories) }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* A missing category cache is a settled stage. */ }
                        // Saved local queries do not depend on the optional category cache being readable.
                        try { restoreRecentSearches() }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Search can retry restoring its local history on first access. */ }
                    }
                }
                com.example.performance.SequentialBackgroundConductor.prepareTab("Startup Library playlists") {
                    com.example.performance.BackgroundWorkCoordinator.traceWork("Startup Library playlists") {
                        try {
                            withTimeoutOrNull(3_000L) { repository.getAllPlaylists().first() }?.let { _preparedPlaylists.value = it }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Retain the last valid lightweight playlist snapshot. */ }
                    }
                }
              }.also { corePreparation = key to it }
            }
        }
        pending.await()
    }

    private val preparedSettings = (application as? com.example.XtremeMusicApp)?.takeInitialStartupSettings()
    private val initialSettings = preparedSettings ?: com.example.data.local.StartupSettings()
    private val _settingsReady = MutableStateFlow(preparedSettings != null)
    val settingsReady: StateFlow<Boolean> = _settingsReady.asStateFlow()
    private val initialThemeMode = initialSettings.themeMode
    private val _themeSelection = MutableStateFlow(com.example.data.local.ThemeSelection(initialThemeMode, initialSettings.customTheme))
    val themeSelection: StateFlow<com.example.data.local.ThemeSelection> = _themeSelection.asStateFlow()

    private val _textScale = MutableStateFlow(initialSettings.textScale)
    val textScale: StateFlow<Float> = _textScale.asStateFlow()

    private val _textScaleIndex = MutableStateFlow(initialSettings.textSizeIndex)
    val textScaleIndex: StateFlow<Int> = _textScaleIndex.asStateFlow()

    private val _uiScale = MutableStateFlow(initialSettings.uiScale)
    val uiScale: StateFlow<Float> = _uiScale.asStateFlow()

    private val _uiScaleIndex = MutableStateFlow(initialSettings.uiSizeIndex)
    val uiScaleIndex: StateFlow<Int> = _uiScaleIndex.asStateFlow()

    private val _isDynamicGlassEnabled = MutableStateFlow(initialSettings.dynamicGlass)
    val isDynamicGlassEnabled: StateFlow<Boolean> = _isDynamicGlassEnabled.asStateFlow()

    private val _liquidGlassProfile = MutableStateFlow(initialSettings.liquidGlassProfile)
    val liquidGlassProfile: StateFlow<com.example.performance.LiquidGlassProfileSetting> = _liquidGlassProfile.asStateFlow()

    private val _appFontStyle = MutableStateFlow(initialSettings.appFontStyle)
    val appFontStyle: StateFlow<com.example.ui.theme.AppFontStyle> = _appFontStyle.asStateFlow()

    private var searchDataStarted = false
    private var libraryUiSeen = false
    private var catalogFavoritesStarted = false
    private val catalogUiVisible = MutableStateFlow(false)
    private var textSupportRequested = false
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun prepareCatalogUi(searchVisible: Boolean, detailVisible: Boolean, libraryVisible: Boolean = false) {
        catalogUiVisible.value = searchVisible || detailVisible
        if (libraryVisible && !libraryUiSeen) {
            libraryUiSeen = true
            com.example.performance.BackgroundWorkCoordinator.trace("Library first access").close()
        }
        if ((searchVisible || detailVisible || libraryVisible) && !textSupportRequested) {
            textSupportRequested = true
            viewModelScope.launch(AppDispatchers.Io) {
                com.example.performance.DeferredLibraryInitialization.initializeTextSupport(application)
            }
        }
        if (searchVisible && !searchDataStarted) {
            searchDataStarted = true
            com.example.performance.BackgroundWorkCoordinator.trace("Search first access").close()
            viewModelScope.launch(recentSearchDispatcher) {
                com.example.performance.BackgroundWorkCoordinator.awaitNavigationIdle(requireForeground = true)
                restoreRecentSearches()
            }
        }
        if ((searchVisible || detailVisible) && !catalogFavoritesStarted) {
            catalogFavoritesStarted = true
            derivedStateScope.launch {
                visibleCatalogFavoriteIds(catalogUiVisible,
                    com.example.performance.BackgroundWorkCoordinator.uiForeground,
                    repository::getFavoriteTracks).collect { catalogBrowser.updateFavorites(it) }
            }
        }
    }

    private suspend fun restoreRecentSearches() = recentSearchMutex.withLock {
        val revision = recentSearchRevision.get()
        if (restoredRecentSearchRevision == revision) return@withLock
        val entries = com.example.data.local.RecentSearchPreferences.getRecentSearchEntries(application)
        val recent = com.example.data.local.RecentSearchPreferences.getRecentSearches(application)
        if (recentSearchRevision.get() == revision) {
            _searchState.update { it.copy(recentSearches = recent, recentSearchEntries = entries) }
            restoredRecentSearchRevision = revision
        }
    }

    // Activity-retained startup requests survive navigation and configuration changes.
    private var notificationPermissionRequested = false
    private val notificationPermissionPending = MutableStateFlow(false)
    val canRequestNotificationPermission: Boolean get() = !notificationPermissionRequested
    fun beginNotificationPermissionRequest(): Boolean {
        if (notificationPermissionRequested) return false
        notificationPermissionRequested = true
        notificationPermissionPending.value = true
        return true
    }
    fun finishNotificationPermissionRequest() { notificationPermissionPending.value = false }
    suspend fun awaitNotificationPermissionResult() { notificationPermissionPending.first { !it } }

    fun setDynamicGlassEnabled(enabled: Boolean) {
        com.example.data.local.OtherSettingsPreferences.setDynamicGlassEnabled(application, enabled)
        _isDynamicGlassEnabled.value = enabled
    }

    fun setLiquidGlassProfile(profile: com.example.performance.LiquidGlassProfileSetting) {
        com.example.data.local.OtherSettingsPreferences.setLiquidGlassProfile(application, profile)
        _liquidGlassProfile.value = profile
    }

    fun setAppFontStyle(fontStyle: com.example.ui.theme.AppFontStyle) {
        com.example.data.local.OtherSettingsPreferences.setAppFontStyle(application, fontStyle)
        _appFontStyle.value = fontStyle
    }

    fun setTextScaleIndex(index: Int) {
        com.example.data.local.OtherSettingsPreferences.setTextSizeIndex(application, index)
        _textScaleIndex.value = index
        _textScale.value = com.example.data.local.OtherSettingsPreferences.getTextScale(application)
    }

    fun setUiScaleIndex(index: Int) {
        com.example.data.local.OtherSettingsPreferences.setUiSizeIndex(application, index)
        _uiScaleIndex.value = index
        _uiScale.value = com.example.data.local.OtherSettingsPreferences.getUiScale(application)
    }

    private val _userProfile = MutableStateFlow(initialSettings.profile)
    val userProfile: StateFlow<com.example.data.local.UserProfile> = _userProfile.asStateFlow()

    init {
        viewModelScope.launch {
            userProfile.map { it.countryCode }.distinctUntilChanged().collect { catalogBrowser.refreshSearchLocale() }
        }
    }


    private val _isOnboardingCompleted = MutableStateFlow(initialSettings.profile.isOnboardingCompleted)
    val isOnboardingCompleted: StateFlow<Boolean> = _isOnboardingCompleted.asStateFlow()

    private val _onboardingRestore = MutableStateFlow(OnboardingRestoreState())
    val onboardingRestore: StateFlow<OnboardingRestoreState> = _onboardingRestore.asStateFlow()

    private fun applyRestoredSettings(settings: com.example.data.local.StartupSettings) {
        _themeSelection.value = com.example.data.local.ThemeSelection(settings.themeMode, settings.customTheme)
        _textScaleIndex.value = settings.textSizeIndex
        _textScale.value = settings.textScale
        _uiScaleIndex.value = settings.uiSizeIndex
        _uiScale.value = settings.uiScale
        _isDynamicGlassEnabled.value = settings.dynamicGlass
        _liquidGlassProfile.value = settings.liquidGlassProfile
        _appFontStyle.value = settings.appFontStyle
        _isDarkMode.value = com.example.data.local.ThemePreferences.isDark(application, settings.themeMode)
        _userProfile.value = settings.profile
    }

    /** ViewModel ownership keeps the import alive across picker returns and Activity recreation. */
    fun restoreOnboardingBackup(uri: android.net.Uri) {
        if (_onboardingRestore.value.restoring || _isOnboardingCompleted.value) return
        _onboardingRestore.value = OnboardingRestoreState(restoring = true)
        viewModelScope.launch {
            try {
                val settings = withContext(AppDispatchers.Io) {
                    val database = com.example.data.local.MusicDatabase.getDatabase(application)
                    val result = com.example.data.local.BackupRestoreManager.restoreFromUri(
                        application, database, uri, finishOnboarding = true)
                    check(result.success) { result.message }
                    // Read the imported snapshot, not the original first-launch settings.
                    com.example.data.local.StartupSettings.read(application)
                }
                applyRestoredSettings(settings)
                _onboardingRestore.value = OnboardingRestoreState(
                    profileForDetails = settings.profile.takeUnless { it.isOnboardingCompleted })
                // Publish last so the app's first screen uses the restored profile and appearance.
                _isOnboardingCompleted.value = settings.profile.isOnboardingCompleted
                if (settings.profile.isOnboardingCompleted) loadCatalog()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                _onboardingRestore.value = OnboardingRestoreState(error = error.localizedMessage ?: "Could not restore this backup")
            }
        }
    }

    fun completeOnboarding(
        name: String,
        languages: List<String>,
        country: String,
        countryCode: String,
        flag: String
    ) {
        val profile = _userProfile.value.copy(
            name = name.trim().ifBlank { "User" },
            languages = if (languages.isNotEmpty()) languages else listOf("English", "Hindi", "Punjabi"),
            country = country.trim().ifBlank { "India" },
            countryCode = countryCode.trim().ifBlank { "IN" },
            flag = flag.trim().ifBlank { "🇮🇳" },
            isOnboardingCompleted = true
        )
        _userProfile.value = profile
        try {
            com.example.data.local.UserProfilePreferences.saveUserProfile(application, profile)
        } catch (e: Exception) {
            android.util.Log.e("PlayerViewModel", "Failed to save user profile: ${e.message}")
        }
        _isOnboardingCompleted.value = true
        try {
            loadCatalog()
        } catch (e: Exception) {
            android.util.Log.e("PlayerViewModel", "Failed to load catalog after onboarding: ${e.message}")
        }
    }

    fun updateUserProfile(profile: com.example.data.local.UserProfile) {
        val updated = profile.copy(isOnboardingCompleted = true)
        _userProfile.value = updated
        _isOnboardingCompleted.value = true
        com.example.data.local.UserProfilePreferences.saveUserProfile(application, updated)
        loadCatalog()
    }

    private val _isDarkMode = MutableStateFlow(
        when (initialThemeMode) {
            com.example.data.local.AppThemeMode.SYSTEM -> {
                val nightModeFlags = application.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
                nightModeFlags == android.content.res.Configuration.UI_MODE_NIGHT_YES
            }
            com.example.data.local.AppThemeMode.DARK -> true
            com.example.data.local.AppThemeMode.LIGHT -> false
        }
    )
    val isDarkMode: StateFlow<Boolean> = _isDarkMode.asStateFlow()

    fun setThemeMode(mode: com.example.data.local.AppThemeMode) {
        val palette = com.example.data.local.ThemePreferences.setThemeMode(application, mode)
        _isDarkMode.value = com.example.data.local.ThemePreferences.isDark(application, mode)
        _themeSelection.value = com.example.data.local.ThemeSelection(mode, palette)
    }

    fun setResolvedDarkMode(isDark: Boolean) {
        _isDarkMode.value = isDark
        if (_themeSelection.value.mode == com.example.data.local.AppThemeMode.SYSTEM) {
            val palette = com.example.data.local.ThemePreferences.getThemeForDarkMode(application, isDark)
            _themeSelection.value = _themeSelection.value.copy(palette = palette)
        }
    }

    fun setDarkMode(enabled: Boolean) {
        setThemeMode(if (enabled) com.example.data.local.AppThemeMode.DARK else com.example.data.local.AppThemeMode.LIGHT)
    }

    fun toggleDarkMode() {
        when (_themeSelection.value.mode) {
            com.example.data.local.AppThemeMode.SYSTEM -> {
                setThemeMode(if (_isDarkMode.value) com.example.data.local.AppThemeMode.LIGHT else com.example.data.local.AppThemeMode.DARK)
            }
            com.example.data.local.AppThemeMode.DARK -> setThemeMode(com.example.data.local.AppThemeMode.LIGHT)
            com.example.data.local.AppThemeMode.LIGHT -> setThemeMode(com.example.data.local.AppThemeMode.DARK)
        }
    }

    fun updateCustomThemeState(newState: com.example.data.local.CustomThemeState) {
        com.example.data.local.ThemePreferences.saveCustomThemeState(application, newState)
        _themeSelection.value = _themeSelection.value.copy(palette = newState)
    }

    fun applyThemePreset(preset: com.example.data.local.AppThemePreset) {
        val mode = _themeSelection.value.mode
        val palette = com.example.data.local.ThemePresets.forMode(preset, _isDarkMode.value).toCustomThemeState()
        com.example.data.local.ThemePreferences.saveThemeSelection(application, mode, palette)
        _themeSelection.value = com.example.data.local.ThemeSelection(mode, palette)
    }

    private val currentPlayingTrackFlow = playbackManager.uiState
        .map { it.currentTrack?.id to it.currentTrack }
        .distinctUntilChanged { old, new -> old.first == new.first }
        .map { it.second }

    // Compatibility API: HomeViewModel owns Home. Construct the older engine only
    // if a caller actually requests it, and collect it only while subscribed.
    val homeShelves: StateFlow<List<com.example.ui.ai.HomeShelf>> by lazy { kotlinx.coroutines.flow.combine(
        currentPlayingTrackFlow,
        recentlyPlayed,
        favoriteTracks,
        _catalogTracks,
        _userProfile
    ) { currentTrack, recent, favs, catalog, profile ->
        withContext(AppDispatchers.CpuBounded) {
            com.example.ui.ai.AiMoodEngine.generatePersonalizedShelves(
                lastPlayedTrack = currentTrack,
                recentlyPlayed = recent,
                favoriteTracks = favs,
                catalogTracks = catalog,
                userProfile = profile
            )
        }
    }.flowOn(AppDispatchers.CpuBounded).stateIn(
        viewModelScope + AppDispatchers.CpuBounded,
        SharingStarted.WhileSubscribed(5000L),
        emptyList()
    ) }

    init {
        viewModelScope.launch {
            com.example.data.local.BackupRestoreManager.restoredSettings.collect {
                val settings = withContext(AppDispatchers.Io) { com.example.data.local.StartupSettings.read(application) }
                applyRestoredSettings(settings)
            }
        }
        libraryDataScope.launch {
            combine(_preparedPlaylists.subscriptionCount, com.example.performance.BackgroundWorkCoordinator.uiForeground) { count, foreground -> count > 0 && foreground }
                .distinctUntilChanged().flatMapLatest { active -> if (active) repository.getAllPlaylists() else emptyFlow() }
                .catch { if (it is CancellationException) throw it }
                .collect { _preparedPlaylists.value = it }
        }
        viewModelScope.launch(AppDispatchers.Io) {
            if (preparedSettings != null) return@launch
            try {
                val settings = (application as? com.example.XtremeMusicApp)?.loadStartupSettings()
                    ?: com.example.data.local.StartupSettings.read(application)
                _themeSelection.value = com.example.data.local.ThemeSelection(settings.themeMode, settings.customTheme)
                _isDarkMode.value = when (settings.themeMode) {
                    com.example.data.local.AppThemeMode.DARK -> true
                    com.example.data.local.AppThemeMode.LIGHT -> false
                    com.example.data.local.AppThemeMode.SYSTEM -> application.resources.configuration.uiMode and
                        android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
                }
                _textScaleIndex.value = settings.textSizeIndex
                _textScale.value = settings.textScale
                _uiScaleIndex.value = settings.uiSizeIndex
                _uiScale.value = settings.uiScale
                _isDynamicGlassEnabled.value = settings.dynamicGlass
                _liquidGlassProfile.value = settings.liquidGlassProfile
                _appFontStyle.value = settings.appFontStyle
                _userProfile.value = settings.profile
                _isOnboardingCompleted.value = settings.profile.isOnboardingCompleted
            } finally { _settingsReady.value = true }
        }
        viewModelScope.launch(AppDispatchers.Presentation) {
            withTimeoutOrNull(300L) { com.example.performance.BackgroundWorkCoordinator.awaitFirstFrame() }
            com.example.updater.AppUpdateManager.updateStatus.map { status ->
                status is com.example.updater.UpdateStatus.Checking ||
                    status is com.example.updater.UpdateStatus.Downloading &&
                    !status.message.contains("waiting", ignoreCase = true)
            }.distinctUntilChanged().collectLatest { busy ->
                if (busy) {
                    val work = com.example.performance.BackgroundWorkCoordinator.busy()
                    try { kotlinx.coroutines.awaitCancellation() } finally { work.close() }
                }
            }
        }
        viewModelScope.launch(AppDispatchers.Presentation) {
            playbackManager.uiState.map { it.isLoading }.distinctUntilChanged().collectLatest { loading ->
                if (loading) {
                    val work = com.example.performance.BackgroundWorkCoordinator.busy()
                    try { kotlinx.coroutines.awaitCancellation() } finally { work.close() }
                }
            }
        }
        viewModelScope.launch(AppDispatchers.Io) {
            withTimeoutOrNull(300L) { com.example.performance.BackgroundWorkCoordinator.awaitFirstFrame() }
            com.example.playback.NetworkQualityMonitor.getInstance(application).sourcePolicy
                .collect(catalogBrowser::setSourcePolicy)
        }
        viewModelScope.launch(AppDispatchers.Io) {
            withTimeoutOrNull(300L) { com.example.performance.BackgroundWorkCoordinator.awaitFirstFrame() }
            com.example.data.local.OtherSettingsPreferences.observePlaybackIntegrations(application)
                .collect(catalogBrowser::setStreamingAddon)
        }
        observeCurrentTrackForLyrics()
        viewModelScope.launch(AppDispatchers.Io) {
            withTimeoutOrNull(300L) { com.example.performance.BackgroundWorkCoordinator.awaitFirstFrame() }
            var previousProvider: String? = null
            com.example.data.local.OtherSettingsPreferences.observeLyricsSettings(application).collect { settings ->
                if (!settings.ready) return@collect
                val changed = previousProvider != null && previousProvider != settings.provider
                previousProvider = settings.provider
                if (changed) {
                    lyricsRequestGeneration.incrementAndGet()
                    lyricsJob?.cancel()
                    _currentLyrics.value = null
                    lyricsLookupComplete = false
                    lyricsPrefetchStarted = false
                    val track = playbackManager.uiState.value.currentTrack
                    if (track != null && lyricsVisible)
                        fetchLyricsForTrack(track, forceRefresh = false)
                }
            }
        }
    }

    private fun observeCurrentTrackForLyrics() {
        viewModelScope.launch {
            withTimeoutOrNull(300L) { com.example.performance.BackgroundWorkCoordinator.awaitFirstFrame() }
            combine(playbackManager.uiState, com.example.performance.BackgroundWorkCoordinator.uiForeground) { state, foreground ->
                Triple(state.currentTrack, state.isPlaying && !state.isLoading, foreground)
            }.distinctUntilChanged().flowOn(AppDispatchers.Presentation).collect { (track, ready, foreground) ->
                val identity = track?.let(SongIdentity::from)
                if (identity != lastObservedLyricsIdentity) {
                    lastObservedLyricsIdentity = identity
                    lyricsPrefetchAdmission?.cancel()
                    lyricsPrefetchAdmission = null
                    lyricsRequestGeneration.incrementAndGet()
                    lyricsJob?.cancel()
                    _currentLyrics.value = null
                    lyricsLookupComplete = false
                    lyricsPrefetchStarted = false
                    if (track != null && lyricsVisible) fetchLyricsForTrack(track, forceRefresh = false)
                }
                // Hidden lyrics are optional work. Stability is tied to this recording,
                // playback readiness and foreground state, never process uptime.
                if (track == null || !ready || !foreground || lyricsVisible) {
                    lyricsPrefetchAdmission?.cancel()
                    lyricsPrefetchAdmission = null
                } else if (!lyricsLookupComplete && !lyricsPrefetchStarted &&
                    lyricsJob?.isActive != true && lyricsPrefetchAdmission?.isActive != true) {
                    lyricsPrefetchAdmission = viewModelScope.launch(AppDispatchers.Io) {
                        kotlinx.coroutines.delay(10_000L)
                        com.example.performance.BackgroundWorkCoordinator.startup(
                            com.example.performance.BackgroundWorkCoordinator.StartupPriority.DEFERRED,
                            label = "Idle lyrics prefetch") {
                            val prefetch = withContext(Dispatchers.Main.immediate) {
                                val state = playbackManager.uiState.value
                                if (!lyricsVisible && state.isPlaying && !state.isLoading &&
                                    state.currentTrack?.let(SongIdentity::from) == identity &&
                                    !lyricsLookupComplete && lyricsJob?.isActive != true) {
                                    lyricsPrefetchStarted = true
                                    fetchLyricsForTrack(track, forceRefresh = false)
                                    lyricsJob
                                } else null
                            }
                            prefetch?.join()
                        }
                    }
                }
            }
        }
    }

    fun setLyricsVisible(visible: Boolean) {
        if (lyricsVisible == visible) return
        lyricsVisible = visible
        lyricsPrefetchAdmission?.cancel()
        lyricsPrefetchAdmission = null
        if (visible) {
            if (lyricsJob?.isActive != true && !lyricsLookupComplete) {
                playbackManager.uiState.value.currentTrack?.let { fetchLyricsForTrack(it, forceRefresh = false) }
            }
        } else if (!playbackManager.uiState.value.isPlaying) {
            lyricsRequestGeneration.incrementAndGet()
            lyricsJob?.cancel()
            lyricsPrefetchStarted = false
        }
    }

    fun retryLyrics() {
        val track = playbackManager.uiState.value.currentTrack ?: return
        fetchLyricsForTrack(track, forceRefresh = true)
    }

    private fun fetchLyricsForTrack(track: MusicTrack, forceRefresh: Boolean) {
        lyricsJob?.cancel()
        val generation = lyricsRequestGeneration.incrementAndGet()
        val identity = SongIdentity.from(track)
        lyricsLookupComplete = false
        if (_currentLyrics.value?.trackId != track.id || forceRefresh) _currentLyrics.value = null

        lyricsJob = viewModelScope.launch(AppDispatchers.Io) {
            fun stillSelected(): Boolean = lyricsRequestGeneration.get() == generation &&
                playbackManager.uiState.value.currentTrack?.let(SongIdentity::from) == identity
            try {
                if (com.example.data.local.CustomLyricsManager.isCustomLyricsActive(application, track)) {
                    val custom = com.example.data.local.CustomLyricsManager.getCustomLyrics(application, track)
                    ensureActive()
                    if (custom != null && stillSelected()) {
                        _currentLyrics.value = custom
                        lyricsLookupComplete = true
                        return@launch
                    }
                }
                if (forceRefresh) LyricsProvider.clearCacheForTrack(track.id)
                val lyrics = LyricsProvider.getLyricsForTrack(track, forceRefresh = forceRefresh,
                    foreground = { forceRefresh || lyricsVisible }) { improved ->
                    if (stillSelected() && coroutineContext[kotlinx.coroutines.Job]?.isActive == true) {
                        _currentLyrics.value = improved
                    }
                }
                ensureActive()
                if (stillSelected()) {
                    _currentLyrics.value = lyrics
                    lyricsLookupComplete = true
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (stillSelected()) {
                    if (_currentLyrics.value == null) _currentLyrics.value = TrackLyrics(
                        trackId = track.id,
                        title = track.title,
                        artist = track.artist,
                        isSynced = false,
                        lines = emptyList()
                    )
                    lyricsLookupComplete = true
                }
            }
        }
    }

    private fun loadCatalog(priority: com.example.performance.BackgroundWorkCoordinator.StartupPriority =
        com.example.performance.BackgroundWorkCoordinator.StartupPriority.CRITICAL) {
        viewModelScope.launch(AppDispatchers.Io) {
            val initial = repository.getInitialCatalog(_userProfile.value, priority)
            _catalogTracks.value = initial
        }
    }

    fun renamePlaylist(playlistId: Long, newTitle: String) {
        libraryCommand("rename playlist") {
            withContext(AppDispatchers.Io) { repository.renamePlaylist(playlistId, newTitle) }
            val current = _selectedPlaylistTracks.value
            if (current != null && current.playlist.playlistId == playlistId) {
                val renamed = withContext(AppDispatchers.CpuBounded) { current.copy(
                    playlist = current.playlist.copy(title = newTitle.trim())
                ).also { it.musicTracks } }
                _selectedPlaylistTracks.update { if (it === current) renamed else it }
            }
        }
    }

    fun reloadAfterRestore() {
        viewModelScope.launch(AppDispatchers.Io) {
            _userProfile.value = com.example.data.local.UserProfilePreferences.getUserProfile(application)
            loadCatalog()
            val currentId = _selectedPlaylistTracks.value?.playlist?.playlistId
            if (currentId != null) {
                withContext(Dispatchers.Main.immediate) { openPlaylist(currentId) }
            }
        }
    }

    fun toggleAutoplay() {
        playbackManager.toggleAutoplay()
    }

    fun addToQueue(track: MusicTrack) {
        playbackManager.addToQueue(track)
    }

    fun addLocalAudioToQueue(track: MusicTrack, next: Boolean) {
        if (track.source == "LOCAL") playbackManager.addToQueue(track, insertNext = next)
    }

    private var activePlaybackLaunchJob: Job?
        get() = playbackLaunches.current
        set(value) { playbackLaunches.current = value }

    suspend fun playDownloads(
        store: com.example.downloads.OfflineDownloads,
        selected: MusicTrack? = null,
        tracks: List<MusicTrack>? = null
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        val request = playbackLaunches.prepare(viewModelScope, load = {
            if (tracks == null) store.playableSavedTracks() else store.playableQueue(tracks)
        }) { songs ->
            val first = if (selected == null) songs.firstOrNull() else songs.firstOrNull { it.id == selected.id }
            if (first == null) false else {
                playbackManager.playTrack(first, songs, isExplicitPlaylist = true)
                true
            }
        }
        try { request.await() }
        finally { if (!kotlinx.coroutines.currentCoroutineContext().isActive) request.cancel() }
    }
    private var lastMediaSearchRequestId: String? = null

    internal fun playSharedTrack(link: com.example.ui.util.PublicTrackLink) {
        activePlaybackLaunchJob?.cancel()
        activePlaybackLaunchJob = viewModelScope.launch {
            val revision = playbackManager.currentSelectionRevision
            val track = try { kotlinx.coroutines.withTimeoutOrNull(8_000L) { link.resolve(application) } }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            ensureActive()
            if (revision != playbackManager.currentSelectionRevision) return@launch
            if (track != null) playbackManager.playFromSearch(track, listOf(track))
            else playbackManager.reportPlaybackLookupFailure("This shared recording is unavailable.")
        }
    }

    /** Explicit voice requests share cancellation and source policy with ordinary playback. */
    internal fun playMediaSearch(query: String, requestId: String) {
        if (lastMediaSearchRequestId == requestId) return
        lastMediaSearchRequestId = requestId
        activePlaybackLaunchJob?.cancel()
        activePlaybackLaunchJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            if (query.isBlank()) {
                playbackManager.resumeFromMediaSearch()
                return@launch
            }
            val revision = playbackManager.currentSelectionRevision
            val originalId = playbackManager.uiState.value.currentTrack?.id
            fun current() = revision == playbackManager.currentSelectionRevision &&
                originalId == playbackManager.uiState.value.currentTrack?.id
            try {
                val tracks = withContext(AppDispatchers.Io) { repository.search(query, application).songs }
                ensureActive()
                if (!current()) return@launch
                val first = tracks.firstOrNull()
                if (first == null) playbackManager.reportPlaybackLookupFailure("No matching recording was found for this search.")
                else playbackManager.playFromSearch(first, tracks)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (current()) playbackManager.reportPlaybackLookupFailure("Music search is temporarily unavailable. Please try again.")
            }
        }
    }

    fun playTrack(track: MusicTrack, queue: List<MusicTrack> = _catalogTracks.value, isExplicitPlaylist: Boolean = false) {
        activePlaybackLaunchJob?.cancel()
        activePlaybackLaunchJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            val safeQueue = if (queue.isNotEmpty()) queue else _catalogTracks.value.ifEmpty { listOf(track) }
            playbackManager.playTrack(track, safeQueue, isExplicitPlaylist)
        }
    }

    fun playQueuedTrack(track: MusicTrack) {
        activePlaybackLaunchJob?.cancel()
        playbackManager.playQueuedTrack(track)
    }

    fun playPlaylistTrack(track: MusicTrack, tracks: List<MusicTrack>) {
        activePlaybackLaunchJob?.cancel()
        activePlaybackLaunchJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            val safeQueue = if (tracks.isNotEmpty()) tracks else listOf(track)
            playbackManager.playTrack(track, safeQueue, isExplicitPlaylist = true)
        }
    }

    private val _pendingCollectionPlayback = MutableStateFlow<String?>(null)
    val pendingCollectionPlayback = _pendingCollectionPlayback.asStateFlow()
    private val collectionPlaybackGeneration = AtomicLong()

    fun playCollectionFromCard(target: CollectionPlaybackTarget) = launchCollectionPlayback(target, shuffle = false)

    internal fun shuffleCollectionFromSearch(target: CollectionPlaybackTarget) = launchCollectionPlayback(target, shuffle = true)

    private suspend fun collectionDestination(target: CollectionPlaybackTarget): com.example.data.repository.CatalogDestination? =
        when (target) {
            is CollectionPlaybackTarget.Catalog -> target.destination
            is CollectionPlaybackTarget.AlbumName -> {
                val result = repository.catalogBrowser.search(target.name, "Albums", 1).albums
                val album = result.firstOrNull { com.example.data.repository.CatalogNames.same(it.title, target.name) }
                    ?: throw java.io.IOException("Album could not be found")
                com.example.data.repository.CatalogDestination.Album(album)
            }
            is CollectionPlaybackTarget.SavedPlaylist -> null
        }

    private val pendingCollectionDownloads = mutableSetOf<String>()

    internal fun downloadCollectionFromSearch(target: CollectionPlaybackTarget, title: String) {
        libraryCommand("download this collection") {
            if (!pendingCollectionDownloads.add(target.key)) return@libraryCommand
            try {
                val destination = collectionDestination(target) ?: return@libraryCommand
                val tracks = com.example.downloads.loadCollectionTracks(repository.catalogBrowser, destination)
                com.example.downloads.OfflineDownloads.get(application).enqueue(tracks, title, destination.key)
            } finally {
                pendingCollectionDownloads.remove(target.key)
            }
        }
    }

    private fun launchCollectionPlayback(target: CollectionPlaybackTarget, shuffle: Boolean) {
        val generation = collectionPlaybackGeneration.incrementAndGet()
        activePlaybackLaunchJob?.cancel()
        activePlaybackLaunchJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            _pendingCollectionPlayback.value = target.key
            try {
                val state = collectionDestination(target)?.let { catalogBrowser.prepareCollectionPlayback(it) }
                val songs = if (target is CollectionPlaybackTarget.SavedPlaylist) {
                    withContext(AppDispatchers.Io) { repository.getPlaylistWithTracks(target.id).first()?.musicTracks.orEmpty() }
                } else state?.tracks.orEmpty()
                ensureActive()
                val first = songs.firstOrNull()
                if (first == null) {
                    _libraryMessages.emit("This collection has no playable tracks.")
                    return@launch
                }
                val queue = state?.preparePlaybackQueue(first, shuffle) ?: if (shuffle) songs.shuffled() else songs
                ensureActive()
                playbackManager.playTrack(queue.first(), queue, isExplicitPlaylist = true,
                    collectionLoader = state?.let(catalogBrowser::playlistPlaybackContinuation))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { _libraryMessages.emit("Couldn't play this collection. Please try again.") }
            finally { if (collectionPlaybackGeneration.get() == generation) _pendingCollectionPlayback.value = null }
        }
    }

    fun playCatalogCollection(track: MusicTrack, state: CatalogDetailState, shuffle: Boolean = false) {
        val more = catalogBrowser.playlistPlaybackContinuation(state)
        activePlaybackLaunchJob?.cancel()
        activePlaybackLaunchJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            val queue = state.preparePlaybackQueue(track, shuffle)
            ensureActive()
            playbackManager.playTrack(if (shuffle) queue.first() else track, queue, isExplicitPlaylist = true, collectionLoader = more)
        }
    }

    /**
     * Plays a track selected from search results.
     * Prioritizes the same singer/artist's other songs and matching genre/type
     * rather than blindly following the raw search list.
     */
    fun playFromSearch(track: MusicTrack, searchPool: List<MusicTrack>) {
        activePlaybackLaunchJob?.cancel()
        activePlaybackLaunchJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            playbackManager.playFromSearch(track, searchPool)
        }
    }

    fun retryPlayback() {
        playbackManager.retryPlayback()
    }

    private val _startingHomeRadio = MutableStateFlow(false)
    internal val startingHomeRadio = _startingHomeRadio.asStateFlow()
    private var homeRadioRequest: Any? = null
    private val _moodRadioRequest = MutableStateFlow(MoodRadioRequest())
    internal val moodRadioRequest = _moodRadioRequest.asStateFlow()

    internal suspend fun warmMoodRadio(moods: List<MoodRadio>, fetchMissing: Boolean,
        onProgress: suspend (Map<MoodRadio, List<String>>) -> Unit): Map<MoodRadio, List<String>> {
        if (fetchMissing && (_moodRadioRequest.value.loading != null || playbackManager.uiState.value.isLoading)) return emptyMap()
        val profile = _userProfile.value
        val artwork = PersonalRecommendations.get(application).warmMoodStarters(moods, profile, fetchMissing) {
            if (profile == _userProfile.value) onProgress(it)
        }
        return if (profile == _userProfile.value) artwork else emptyMap()
    }

    internal fun playMoodRadio(mood: MoodRadio) {
        val store = ConnectionStore.get(application)
        val connection = store.state.value
        if (!connection.usesAiRecommendations || _moodRadioRequest.value.loading == mood) return
        activePlaybackLaunchJob?.cancel()
        val request = MoodRadioRequest(loading = mood)
        _moodRadioRequest.value = request
        activePlaybackLaunchJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            val profile = _userProfile.value
            val preferences = AssistantMusicPreferences.from(profile, AppLanguage.catalogTag)
            fun current(): Boolean = store.state.value.let {
                _moodRadioRequest.value === request && it.usesAiRecommendations &&
                    it.assistant.revision == connection.assistant.revision &&
                    preferences == AssistantMusicPreferences.from(_userProfile.value, AppLanguage.catalogTag)
            }
            try {
                val queue = PersonalRecommendations.get(application)
                    .moodStarter(mood, profile)
                ensureActive()
                if (!current()) return@launch
                if (queue.isEmpty()) _moodRadioRequest.value = MoodRadioRequest(failed = true)
                else playbackManager.playMoodRadio(mood, queue)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current()) _moodRadioRequest.value = MoodRadioRequest(failed = true)
            } finally {
                if (_moodRadioRequest.value === request) _moodRadioRequest.value = MoodRadioRequest()
            }
        }
    }

    fun playInfiniteRadio(seedTrack: MusicTrack? = null) {
        val state = playbackManager.uiState.value
        if (state.isInfiniteRadio && (state.isPlaying || state.isLoading)) return
        if (_startingHomeRadio.value) return
        startHomeRadio(
            seedTrack?.takeUnless { com.example.data.model.isLocalTrackIdOrSource(it.id, it.source) }
                ?: state.currentTrack?.takeUnless { com.example.data.model.isLocalTrackIdOrSource(it.id, it.source) }
                ?: recentlyPlayed.value.firstOrNull { !com.example.data.model.isLocalTrackIdOrSource(it.id, it.source) }
        )
    }

    fun playArtistRadio(artist: MostListenedArtist) = startHomeRadio(seedTrack = null, artist = artist)

    fun playArtistCatalogRadio(
        artist: com.example.data.repository.CatalogArtist,
        tracks: List<MusicTrack>,
        shuffle: Boolean = false
    ) {
        if (artist.name.isBlank()) return
        activePlaybackLaunchJob?.cancel()
        val request = Any().also { homeRadioRequest = it }
        activePlaybackLaunchJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            _startingHomeRadio.value = true
            try {
                val profile = _userProfile.value
                val requestKey = com.example.data.cache.HomeCacheIdentity.home(profile)
                val region = com.example.data.cache.HomeCacheIdentity.region(profile)
                val queue = withContext(AppDispatchers.Io) {
                    prepareArtistRadioQueue(artist.name, tracks, shuffle) { name ->
                        com.example.data.remote.YouTubeMusicApiService.searchSongsPage(
                            name,
                            useInnerTubeX = true,
                            countryCode = region,
                            transportTimeoutMs = 4_000L
                        )
                    }
                }
                ensureActive()
                if (requestKey != com.example.data.cache.HomeCacheIdentity.home(_userProfile.value)) return@launch
                val pivot = queue.firstOrNull()
                if (pivot == null) {
                    playbackManager.reportPlaybackLookupFailure("No songs available for ${artist.name}. Please try again.")
                    return@launch
                }
                playbackManager.playArtistRadio(pivot, artist.name, queue = queue, shuffle = shuffle)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                playbackManager.reportPlaybackLookupFailure("Artist radio couldn't load. Please try again.")
            } finally {
                if (homeRadioRequest === request) {
                    homeRadioRequest = null
                    _startingHomeRadio.value = false
                }
            }
        }
    }

    private fun startHomeRadio(seedTrack: MusicTrack?, artist: MostListenedArtist? = null) {
        activePlaybackLaunchJob?.cancel()
        val request = Any().also { homeRadioRequest = it }
        activePlaybackLaunchJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            _startingHomeRadio.value = true
            try {
                val profile = _userProfile.value
                val requestKey = com.example.data.cache.HomeCacheIdentity.home(profile)
                val region = com.example.data.cache.HomeCacheIdentity.region(profile)
                val pivot = seedTrack ?: withContext(AppDispatchers.Io) {
                    if (artist != null) return@withContext findArtistRadioSeed(artist) { name ->
                        com.example.data.remote.YouTubeMusicApiService.searchSongsPage(name, useInnerTubeX = true,
                            countryCode = region, transportTimeoutMs = 4_000L)
                    }
                    findColdRadioSeed(
                        cached = {
                            com.example.data.cache.HomeCardCache(application).readInitialServer(requestKey)
                                ?.serverShelves.orEmpty().flatMap { it.tracks }
                        },
                        home = {
                            com.example.data.remote.YouTubeMusicApiService.getHomeRecommendations(region, essential = true)
                                .shelves.flatMap { it.tracks }
                        },
                        search = {
                            val query = profile.languages.firstOrNull()?.takeIf(String::isNotBlank)
                                ?.let { "$it Hits" } ?: "Top Hits"
                            com.example.data.remote.YouTubeMusicApiService.searchSongsPage(query, useInnerTubeX = true,
                                countryCode = region, transportTimeoutMs = 4_000L).tracks
                        }
                    )
                }
                ensureActive()
                if (requestKey != com.example.data.cache.HomeCacheIdentity.home(_userProfile.value)) return@launch
                if (pivot == null) {
                    playbackManager.reportPlaybackLookupFailure("No music is available for radio. Please try again.")
                    return@launch
                }
                // The player already replenishes an active queue from native radio.
                // First audio should never wait for that recommendation request.
                if (artist == null) {
                    playbackManager.setAutoplayEnabled(true)
                    playbackManager.playTrack(pivot, listOf(pivot), isExplicitPlaylist = false,
                        isInfiniteRadio = true, preserveQueue = true)
                } else playbackManager.playArtistRadio(pivot, artist.name)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                playbackManager.reportPlaybackLookupFailure("Radio couldn't load. Please try again.")
            } finally {
                if (homeRadioRequest === request) {
                    homeRadioRequest = null
                    _startingHomeRadio.value = false
                }
            }
        }
    }

    fun togglePlayPause() {
        activePlaybackLaunchJob?.cancel()
        if (playbackManager.uiState.value.currentTrack == null && _catalogTracks.value.isNotEmpty()) {
            playTrack(_catalogTracks.value.first(), _catalogTracks.value)
        } else {
            playbackManager.playPause()
        }
    }

    fun seekTo(positionMs: Long) {
        playbackManager.seekTo(positionMs)
    }

    fun skipNext() {
        activePlaybackLaunchJob?.cancel()
        playbackManager.skipNext()
    }

    fun skipPrevious() {
        activePlaybackLaunchJob?.cancel()
        playbackManager.skipPrevious()
    }

    fun toggleShuffle() {
        playbackManager.toggleShuffle()
    }

    fun toggleRepeat() {
        playbackManager.toggleRepeat()
    }

    fun toggleLike(track: MusicTrack) {
        libraryCommand("update favorite") {
            favoriteUpdateMutex.withLock {
                val newLikedStatus = withContext(AppDispatchers.Database) { repository.toggleFavorite(track) }
                playbackManager.updateFavoriteStatus(track.id, newLikedStatus)
                withContext(AppDispatchers.CpuBounded) {
                    _catalogTracks.update { list -> list.map { if (it.id == track.id) it.copy(isLiked = newLikedStatus) else it } }
                }
            }
        }
    }

    fun onSearchQueryChange(newQuery: String) {
        val generation = legacySearchGeneration.incrementAndGet()
        searchJob?.cancel()
        if (newQuery.isNotBlank()) setExploreVisible(false)
        _searchState.update { it.copy(query = newQuery, isSearching = false, requestId = generation) }
        catalogBrowser.queryChanged(newQuery)
        if (newQuery.isBlank()) selectGenre(_searchState.value.selectedGenre)
    }

    /** Immediate full search with zero additional debounce (button, IME submit, suggestion/recent click, voice search). */
    fun onSubmitSearch(query: String, recordRawQuery: Boolean = true) {
        val trimmed = query.trim()
        val generation = legacySearchGeneration.incrementAndGet()
        searchJob?.cancel()
        if (trimmed.isNotBlank()) setExploreVisible(false)
        _searchState.update { it.copy(query = trimmed, isSearching = false, requestId = generation) }
        if (trimmed.isBlank()) {
            catalogBrowser.queryChanged("")
            selectGenre(_searchState.value.selectedGenre)
            return
        }
        if (recordRawQuery) rememberSearch(trimmed)
        catalogBrowser.submitSearch(trimmed)
    }

    /** Hidden tabs reuse initial preparation; subsequent requests belong to visible Explore. */
    fun setExploreVisible(visible: Boolean) {
        exploreVisible = visible
        if (!visible) {
            exploreIndexGeneration.incrementAndGet()
            exploreIndexJob?.cancel()
            exploreIndexJob = null
            _searchState.update { if (it.isExploreLoading) it.copy(isExploreLoading = false) else it }
            return
        }
        if (exploreIndexJob?.isActive == true) return
        val generation = exploreIndexGeneration.incrementAndGet()
        exploreIndexJob = viewModelScope.launch(AppDispatchers.Io) {
            // Retained Search becomes visible at the start of its slide. Keep
            // optional category discovery out of that navigation interval.
            com.example.performance.BackgroundWorkCoordinator.awaitNavigationIdle(requireForeground = true)
            loadExploreIndex(generation)
        }
    }

    private suspend fun loadExploreIndex(generation: Long) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (generation != exploreIndexGeneration.get()) return
        val profile = com.example.data.local.UserProfilePreferences.getUserProfile(application)
        val context = "${profile.countryCode}|${com.example.data.local.AppLanguage.catalogTag}"
        val now = android.os.SystemClock.elapsedRealtime()
        if (context != exploreIndexContext) {
            exploreIndexContext = context
            exploreIndexLoadedAt = 0L
            exploreIndexFailedAt = 0L
        }
        if (exploreIndexLoadedAt > 0L && now - exploreIndexLoadedAt in 0 until 24 * 60 * 60_000L &&
            _searchState.value.exploreCategories.isNotEmpty()) return
        if (exploreIndexFailedAt > 0L && now - exploreIndexFailedAt in 0 until 60_000L) return
        if (!exploreVisible || generation != exploreIndexGeneration.get()) return
        _searchState.update { it.copy(isExploreLoading = true) }
        try {
            val categories = repository.getExploreCategories(profile)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            // A response may arrive during a later navigation gesture.
            com.example.performance.BackgroundWorkCoordinator.awaitNavigationIdle(requireForeground = true)
            if (!exploreVisible || generation != exploreIndexGeneration.get()) return
            if (categories.isNotEmpty()) {
                exploreIndexLoadedAt = android.os.SystemClock.elapsedRealtime()
                exploreIndexFailedAt = 0L
                _searchState.update { it.copy(exploreCategories = categories, exploreIndexReady = true, isExploreLoading = false) }
            } else {
                exploreIndexFailedAt = android.os.SystemClock.elapsedRealtime()
                _searchState.update { it.copy(exploreIndexReady = true) }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (generation == exploreIndexGeneration.get() && exploreVisible) {
                exploreIndexFailedAt = android.os.SystemClock.elapsedRealtime()
                _searchState.update { it.copy(exploreIndexReady = true) }
            }
        } finally {
            if (generation == exploreIndexGeneration.get())
                _searchState.update { if (it.isExploreLoading) it.copy(isExploreLoading = false) else it }
        }
    }

    private val _isShufflingExploreGenre = MutableStateFlow(false)
    val isShufflingExploreGenre: StateFlow<Boolean> = _isShufflingExploreGenre.asStateFlow()
    private val genreShuffleGeneration = AtomicLong()

    fun shufflePlayExploreGenre() {
        val currentSearch = _searchState.value
        val category = currentSearch.selectedExploreCategory
        val genreTitle = currentSearch.selectedGenre.takeUnless { it.equals("All", ignoreCase = true) }.orEmpty()
        if (category == null && genreTitle.isBlank()) return

        val generation = genreShuffleGeneration.incrementAndGet()
        activePlaybackLaunchJob?.cancel()
        activePlaybackLaunchJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            _isShufflingExploreGenre.value = true
            val selectionRevision = playbackManager.currentSelectionRevision
            val selectedTrackId = playbackManager.uiState.value.currentTrack?.id
            fun current() = selectionRevision == playbackManager.currentSelectionRevision &&
                selectedTrackId == playbackManager.uiState.value.currentTrack?.id
            try {
                var results = currentSearch.result
                if (results.songs.isEmpty() && results.catalogPlaylists.isEmpty() && results.catalogAlbums.isEmpty() && category != null) {
                    results = withContext(AppDispatchers.Io) {
                        repository.getExploreCategoryResults(category, forceRefresh = false)
                    }
                    ensureActive()
                    if (!current()) return@launch
                    _searchState.update { state ->
                        if (state.selectedExploreCategory?.key == category.key) {
                            state.copy(result = results, isSearching = false, genreError = null)
                        } else state
                    }
                }

                val collected = collectExploreGenreShuffleTracks(
                    results = results,
                    currentTrackId = playbackManager.uiState.value.currentTrack?.id,
                    isSelectionCurrent = ::current,
                    loadCollection = { destination -> catalogBrowser.prepareCollectionPlayback(destination) }
                )
                ensureActive()

                val first = collected.tracks.firstOrNull()
                if (first == null) {
                    val label = genreTitle.ifBlank { category?.title.orEmpty() }.ifBlank { "this genre" }
                    _libraryMessages.emit("No playable tracks found in $label.")
                    return@launch
                }

                val continuation = collected.continuationSource?.let(catalogBrowser::playlistPlaybackContinuation)
                playbackManager.playTrack(
                    track = first,
                    queue = collected.tracks,
                    isExplicitPlaylist = true,
                    collectionLoader = continuation
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val label = genreTitle.ifBlank { category?.title.orEmpty() }.ifBlank { "genre" }
                if (current()) _libraryMessages.emit("Couldn't shuffle $label right now. Please try again.")
            } finally {
                if (genreShuffleGeneration.get() == generation) {
                    _isShufflingExploreGenre.value = false
                }
            }
        }
    }

    private val _isShufflingCatalogGenre = MutableStateFlow(false)
    val isShufflingCatalogGenre: StateFlow<Boolean> = _isShufflingCatalogGenre.asStateFlow()
    private val catalogGenreShuffleGeneration = AtomicLong()

    fun shufflePlayCatalogGenre(genreName: String, detail: CatalogDetailState) {
        val label = genreName.ifBlank { "this genre" }
        val generation = catalogGenreShuffleGeneration.incrementAndGet()
        activePlaybackLaunchJob?.cancel()
        activePlaybackLaunchJob = viewModelScope.launch(Dispatchers.Main.immediate) {
            _isShufflingCatalogGenre.value = true
            val selectionRevision = playbackManager.currentSelectionRevision
            val selectedTrackId = playbackManager.uiState.value.currentTrack?.id
            fun current() = selectionRevision == playbackManager.currentSelectionRevision &&
                selectedTrackId == playbackManager.uiState.value.currentTrack?.id
            try {
                val results = SearchResultCategory(
                    songs = detail.tracks,
                    catalogAlbums = detail.genreAlbums,
                    catalogPlaylists = detail.genrePlaylists
                )
                val collected = collectExploreGenreShuffleTracks(
                    results = results,
                    currentTrackId = playbackManager.uiState.value.currentTrack?.id,
                    isSelectionCurrent = ::current,
                    loadCollection = { destination -> catalogBrowser.prepareCollectionPlayback(destination) }
                )
                ensureActive()

                val first = collected.tracks.firstOrNull()
                if (first == null) {
                    _libraryMessages.emit("No playable tracks found in $label.")
                    return@launch
                }

                val continuation = collected.continuationSource?.let(catalogBrowser::playlistPlaybackContinuation)
                playbackManager.playTrack(
                    track = first,
                    queue = collected.tracks,
                    isExplicitPlaylist = true,
                    collectionLoader = continuation
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (current()) _libraryMessages.emit("Couldn't shuffle $label right now. Please try again.")
            } finally {
                if (catalogGenreShuffleGeneration.get() == generation) {
                    _isShufflingCatalogGenre.value = false
                }
            }
        }
    }

    fun selectExploreCategory(category: ExploreCategory, forceRefresh: Boolean = false) {
        val generation = legacySearchGeneration.incrementAndGet()
        val query = _searchState.value.query
        _searchState.update { it.copy(selectedGenre = category.title, selectedExploreCategory = category,
            isSearching = true, genreError = null, requestId = generation,
            result = if (it.selectedExploreCategory?.key == category.key) it.result else SearchResultCategory(),
            displayDirectTracks = null) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch(AppDispatchers.CpuBounded) {
            try {
                val results = repository.getExploreCategoryResults(category, forceRefresh = forceRefresh)
                ensureActive()
                _searchState.update { if (generation != it.requestId || it.query != query ||
                    it.selectedExploreCategory?.key != category.key) it else
                    it.copy(result = results, isSearching = false) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                _searchState.update { if (generation != it.requestId || it.selectedExploreCategory?.key != category.key) it else
                    it.copy(isSearching = false, genreError = "This category couldn't load. Tap refresh to try again.") }
            }
        }
    }

    fun selectGenre(genre: String) {
        val category = _searchState.value.selectedExploreCategory?.takeIf { it.title == genre }
            ?: _searchState.value.exploreCategories.firstOrNull { it.title == genre }
        if (!genre.equals("All", ignoreCase = true) && category != null) {
            selectExploreCategory(category)
            return
        }
        // Retired local genre names cannot launch synthetic search/album fan-out.
        val generation = legacySearchGeneration.incrementAndGet()
        val query = _searchState.value.query
        _searchState.update { it.copy(selectedGenre = "All", selectedExploreCategory = null,
            isSearching = query.isNotBlank(), genreError = null, requestId = generation,
            result = if (it.selectedGenre == "All") it.result else SearchResultCategory(), displayDirectTracks = null) }
        searchJob?.cancel()
        if (query.isBlank()) return
        searchJob = viewModelScope.launch(AppDispatchers.CpuBounded) {
            try {
                val result = repository.search(query, application)
                ensureActive()
                _searchState.update { if (it.requestId != generation || it.query != query) it
                    else it.copy(result = result, isSearching = false) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { _searchState.update { if (it.requestId != generation) it else it.copy(isSearching = false) } }
        }
    }

    fun openAlbumByName(albumName: String) {
        openAlbumByName(albumName, "")
    }

    fun openAlbumByName(albumName: String, artistName: String) {
        val cleanAlbum = com.example.data.repository.TrackMetadataResolver.sanitizeAlbumName(albumName) ?: return
        viewModelScope.launch(AppDispatchers.Io) {
            val found = com.example.data.repository.TrackMetadataResolver.resolveAlbum(
                catalogRepository = repository.catalogBrowser,
                albumName = cleanAlbum,
                artistName = artistName
            )
            withContext(AppDispatchers.Main) {
                catalogBrowser.open(com.example.data.repository.CatalogDestination.Album(found))
            }
        }
    }

    fun openGenre(genre: String) {
        val clean = com.example.data.repository.TrackMetadataResolver.sanitizeField(genre) ?: return
        catalogBrowser.open(com.example.data.repository.CatalogDestination.Genre(clean))
    }

    fun openTrackInfo(track: MusicTrack, sourcePlaylistTitle: String? = null) {
        catalogBrowser.open(com.example.data.repository.CatalogDestination.TrackInfo(track, sourcePlaylistTitle))
    }

    // Serial IO operations preserve history order and survive Search tab disposal.
    fun rememberSearch(query: String) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return
        recentSearchRevision.incrementAndGet()
        viewModelScope.launch(recentSearchDispatcher) {
            recentSearchMutex.withLock {
                val entries = com.example.data.local.RecentSearchPreferences.addRecentEntry(
                    application,
                    com.example.search.RecentSearchEntry.rawQuery(trimmed)
                )
                val recent = com.example.data.local.RecentSearchPreferences.getRecentSearches(application)
                _searchState.update { it.copy(recentSearches = recent, recentSearchEntries = entries) }
            }
        }
    }

    fun rememberRecentEntry(entry: com.example.search.RecentSearchEntry) {
        recentSearchRevision.incrementAndGet()
        viewModelScope.launch(recentSearchDispatcher) {
            recentSearchMutex.withLock {
                val entries = com.example.data.local.RecentSearchPreferences.addRecentEntry(application, entry)
                val recent = com.example.data.local.RecentSearchPreferences.getRecentSearches(application)
                _searchState.update { it.copy(recentSearches = recent, recentSearchEntries = entries) }
            }
        }
    }

    fun removeRecentSearch(query: String) {
        recentSearchRevision.incrementAndGet()
        viewModelScope.launch(recentSearchDispatcher) {
            recentSearchMutex.withLock {
                val recent = com.example.data.local.RecentSearchPreferences.removeRecentSearch(application, query)
                val entries = com.example.data.local.RecentSearchPreferences.getRecentSearchEntries(application)
                _searchState.update { it.copy(recentSearches = recent, recentSearchEntries = entries) }
            }
        }
    }

    fun removeRecentEntry(entry: com.example.search.RecentSearchEntry) {
        recentSearchRevision.incrementAndGet()
        viewModelScope.launch(recentSearchDispatcher) {
            recentSearchMutex.withLock {
                val entries = com.example.data.local.RecentSearchPreferences.removeRecentEntry(application, entry)
                val recent = com.example.data.local.RecentSearchPreferences.getRecentSearches(application)
                _searchState.update { it.copy(recentSearches = recent, recentSearchEntries = entries) }
            }
        }
    }

    fun clearRecentSearches() {
        recentSearchRevision.incrementAndGet()
        viewModelScope.launch(recentSearchDispatcher) {
            recentSearchMutex.withLock {
                com.example.data.local.RecentSearchPreferences.clearRecentSearches(application)
                _searchState.update { it.copy(recentSearches = emptyList(), recentSearchEntries = emptyList()) }
            }
        }
    }

    fun selectSource(source: String) {
        _searchState.update { it.copy(selectedSource = source) }
    }

    fun refreshCatalog() {
        viewModelScope.launch(AppDispatchers.CpuBounded) {
            val freshCatalog = repository.getInitialCatalog()
            _catalogTracks.value = freshCatalog
        }
    }

    internal suspend fun savePulsePlaylist(title: String, description: String, tracks: List<MusicTrack>): Long =
        repository.createPlaylistWithTracks(title.trim(), description, tracks.first().coverUrl, tracks)

    fun createPlaylist(title: String, description: String, onCreated: ((Long) -> Unit)? = null) {
        libraryCommand("create playlist") {
            val id = withContext(AppDispatchers.Io) { repository.createPlaylist(title, description) }
            onCreated?.invoke(id)
        }
    }

    internal fun createPlaylistForTrack(title: String, description: String, track: MusicTrack) {
        libraryCommand("create playlist") {
            repository.createPlaylistWithTracks(title, description, track.coverUrl, listOf(track))
        }
    }

    internal fun observeSmartRules(id: Long) = repository.observeSmartRules(id)

    internal fun observeAllSmartRules() = repository.observeAllSmartRules()

    internal fun observePlaylistTrackCounts() = repository.observePlaylistTrackCounts()

    internal val smartRefreshStatus get() = repository.smartRefreshStatus()

    internal suspend fun previewSmartPlaylist(rules: com.example.data.local.SmartRules) =
        repository.previewSmartPlaylist(rules)

    internal fun saveSmartPlaylist(id: Long?, title: String, rules: com.example.data.local.SmartRules) {
        libraryCommand("save smart playlist") { repository.smartPlaylists?.save(id, title, rules) }
    }

    internal fun refreshSmartPlaylist(id: Long, reshuffle: Boolean = false) {
        libraryCommand("refresh smart playlist") { repository.smartPlaylists?.refreshPlaylist(id, reshuffle) }
    }

    internal fun refreshSmartPlaylists() { repository.smartPlaylists?.requestRefresh() }

    fun deletePlaylist(playlistId: Long) {
        libraryCommand("delete playlist") {
            withContext(AppDispatchers.Io) { repository.deletePlaylist(playlistId) }
            if (_selectedPlaylistTracks.value?.playlist?.playlistId == playlistId) {
                _selectedPlaylistTracks.value = null
            }
        }
    }

    fun addTrackToPlaylist(playlistId: Long, track: MusicTrack) {
        libraryCommand("add song to playlist") {
            withContext(AppDispatchers.Io) { repository.addTrackToPlaylist(playlistId, track) }
        }
    }

    fun removeTrackFromPlaylist(playlistId: Long, trackId: String) {
        libraryCommand("remove song from playlist") {
            withContext(AppDispatchers.Io) { repository.removeTrackFromPlaylist(playlistId, trackId) }
        }
    }

    fun removePlaylistEntry(playlistId: Long, track: MusicTrack) {
        libraryCommand("remove song from playlist") {
            withContext(AppDispatchers.Database) {
                if (track.playlistEntryId > 0L) repository.removePlaylistEntry(playlistId, track.playlistEntryId)
                else repository.removeTrackFromPlaylist(playlistId, track.id)
            }
        }
    }

    fun openPlaylist(playlistId: Long) {
        playlistTracksJob?.cancel()
        playlistTracksJob = libraryCommand("open playlist") {
            repository.getPlaylistWithTracks(playlistId).collect {
                // Publication belongs to the selected-page state machine; all row preparation
                // has already completed on the repository's Default dispatcher.
                _selectedPlaylistTracks.value = it
            }
        }
    }

    fun closePlaylist() {
        playlistTracksJob?.cancel()
        _selectedPlaylistTracks.value = null
    }

    val effectsState: StateFlow<com.example.playback.AudioEffectsState> =
        com.example.playback.AudioEffectsManager.effectsState
    internal val smartEqualizer get() = playbackManager.smartEqualizer

    fun setEqualizerEnabled(enabled: Boolean) {
        com.example.playback.AudioEffectsManager.setEnabled(enabled)
    }

    fun setBandLevel(bandIndex: Short, levelMb: Short) {
        com.example.playback.AudioEffectsManager.setBandLevel(bandIndex, levelMb)
    }

    fun previewBandGainDb(bandIndex: Int, gainDb: Float) {
        com.example.playback.AudioEffectsManager.previewBandGainDb(bandIndex, gainDb)
    }

    fun commitBandGainDb(bandIndex: Int, gainDb: Float) {
        com.example.playback.AudioEffectsManager.setBandGainDb(bandIndex, gainDb)
    }

    fun saveUserEqualizerPreset(name: String) {
        com.example.playback.AudioEffectsManager.saveUserPreset(name)
    }

    fun renameUserEqualizerPreset(oldName: String, newName: String) {
        com.example.playback.AudioEffectsManager.renameUserPreset(oldName, newName)
    }

    fun deleteUserEqualizerPreset(name: String) {
        com.example.playback.AudioEffectsManager.deleteUserPreset(name)
    }

    fun setBassBoost(strength: Int) {
        com.example.playback.AudioEffectsManager.setBassBoost(strength)
    }

    fun setVirtualizer(strength: Int) {
        com.example.playback.AudioEffectsManager.setVirtualizer(strength)
    }

    fun setLoudnessGain(gainMb: Int) {
        com.example.playback.AudioEffectsManager.setLoudnessGain(gainMb)
    }

    fun setEqualizerPreset(preset: String) {
        if (effectsState.value.smartAdjustActive) return
        playbackManager.setEqualizerPreset(preset)
        com.example.playback.AudioEffectsManager.applyPreset(preset)
    }

    fun setAudioQuality(quality: com.example.playback.AudioQuality) {
        playbackManager.setAudioQuality(quality)
        catalogBrowser.setAudioQuality(quality)
    }

    fun setCrystalClarityEnabled(enabled: Boolean) {
        com.example.playback.AudioEffectsManager.setCrystalClarityEnabled(enabled)
    }

    fun resetEqualizer() {
        com.example.playback.AudioEffectsManager.resetAll()
    }

    val availableAudioDevices: StateFlow<List<com.example.playback.SoundOutputDevice>> =
        playbackManager.availableAudioDevices

    val selectedAudioDeviceId: StateFlow<Int> =
        playbackManager.selectedAudioDeviceId

    fun selectAudioOutputDevice(deviceId: Int) {
        playbackManager.selectAudioOutputDevice(deviceId)
    }

    fun reorderQueue(fromIndex: Int, toIndex: Int) {
        playbackManager.reorderQueue(fromIndex, toIndex)
    }

    // ==========================================
    // THIRD-PARTY PLAYLIST IMPORT PIPELINE
    // ==========================================
    private val _importState = MutableStateFlow(PlaylistImportUiState())
    val importState: StateFlow<PlaylistImportUiState> = _importState.asStateFlow()
    internal data class PortableImport(val playlist: com.example.data.importer.PortablePlaylist,
        val progress: Int? = null, val error: String? = null)

    private val _portableImport = MutableStateFlow<PortableImport?>(null)
    internal val portableImport = _portableImport.asStateFlow()
    private var portableImportJob: Job? = null

    internal fun openPortablePlaylist(uri: android.net.Uri) {
        portableImportJob?.cancel()
        _portableImport.value = null
        portableImportJob = viewModelScope.launch {
            try {
                val playlist = com.example.data.importer.readPortablePlaylist(application, uri)
                ensureActive()
                closeImportDialog()
                _portableImport.value = PortableImport(playlist)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { _libraryMessages.emit("This WavTape playlist file could not be opened.") }
        }
    }

    internal fun closePortablePlaylist() {
        portableImportJob?.cancel()
        portableImportJob = null
        _portableImport.value = null
    }

    internal fun importPortablePlaylist(dynamic: Boolean) {
        val preview = _portableImport.value ?: return
        if (preview.progress != null) return
        val playlist = preview.playlist
        _portableImport.value = preview.copy(progress = 0, error = null)
        portableImportJob = viewModelScope.launch {
            try {
                val matched = if (dynamic) emptyList() else playlist.resolve(application) { progress ->
                    _portableImport.value = preview.copy(progress = progress)
                }
                ensureActive()
                val id = repository.savePortablePlaylist(playlist, matched, dynamic)
                _portableImport.value = null
                openPlaylist(id)
                val available = matched.count { it != null }
                val missing = playlist.tracks.size - available
                _libraryMessages.emit(if (dynamic) "Smart playlist imported."
                    else if (missing == 0) "Imported $available tracks."
                    else "Imported $available tracks. $missing pending.")
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { _portableImport.value = preview.copy(error = "The playlist could not be saved.") }
        }
    }

    internal fun retryPortableEntries(playlistId: Long, tracks: List<MusicTrack>) {
        if (portableRetry?.isActive == true) return
        portableRetry = viewModelScope.launch {
            try {
                val recovered = repository.retryPortableEntries(playlistId, tracks)
                _libraryMessages.emit(if (recovered == 0) "These recordings are still unavailable."
                    else "$recovered pending tracks recovered.")
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { _libraryMessages.emit("Pending tracks could not be checked.") }
        }
    }
    private var portableRetry: Job? = null

    val isImportDialogOpen = importState.map { it.isDialogOpen }.distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), false)
    private var importJob: Job? = null
    private val importGeneration = AtomicLong(0)
    private val importRetryJobs = ConcurrentHashMap<Int, Job>()

    private fun cancelImportRetries() {
        importGeneration.incrementAndGet()
        importRetryJobs.values.forEach { it.cancel() }
        importRetryJobs.clear()
        _importState.update { it.copy(retryingRows = emptySet(), retryMessages = emptyMap()) }
    }

    fun openImportDialog() {
        _importState.update { it.copy(isDialogOpen = true) }
    }

    fun closeImportDialog() {
        importJob?.cancel()
        cancelImportRetries()
        _importState.update { it.copy(isDialogOpen = false, step = PlaylistImportStep.Idle) }
    }

    fun onImportInputChanged(input: String) {
        val detected = if (input.isNotBlank()) PlaylistImportEngine.detectPlatform(input) else _importState.value.selectedPlatform
        _importState.update {
            it.copy(
                inputUrlOrText = input,
                selectedPlatform = detected,
                // Always clear custom title and description when pasting or changing input so new fetch gets its real title
                customTitle = "",
                customDescription = ""
            )
        }
    }

    fun onImportPlatformChanged(platform: String) {
        _importState.update { it.copy(selectedPlatform = platform) }
    }

    fun onImportTokenChanged(token: String) {
        _importState.update { it.copy(directApiKeyOrToken = token) }
    }

    fun onCustomTitleChanged(title: String) {
        _importState.update { it.copy(customTitle = title) }
    }

    fun onCustomDescriptionChanged(desc: String) {
        _importState.update { it.copy(customDescription = desc) }
    }

    fun loadSamplePlaylist(platform: String) {
        val sample = PlaylistImportEngine.getSamplePlaylist(platform)
        val sampleText = when (platform) {
            "Spotify" -> "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"
            "YouTube Music" -> "https://music.youtube.com/playlist?list=RDCLAK5uy_kmPRjHDECIcuVwnKusctNuObj8abgoT88"
            "Apple Music" -> "https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd45149ea88e301da16328"
            else -> sample.second.joinToString("\n") { "${it.originalTitle}, ${it.originalArtist}" }
        }
        _importState.update {
            it.copy(
                selectedPlatform = platform,
                inputUrlOrText = sampleText,
                customTitle = sample.first.title,
                customDescription = sample.first.description
            )
        }
    }

    fun startPlaylistImport() {
        val currentState = _importState.value
        val input = currentState.inputUrlOrText.trim()
        if (input.isBlank()) {
            _importState.update { it.copy(step = PlaylistImportStep.Error("Please paste a playlist URL or track list.")) }
            return
        }

        importJob?.cancel()
        cancelImportRetries()
        importJob = viewModelScope.launch(AppDispatchers.Imports) {
            val work = com.example.performance.BackgroundWorkCoordinator.busy()
            try {
                val platform = currentState.selectedPlatform
                _importState.update {
                    it.copy(step = PlaylistImportStep.Fetching(platform, "Connecting to $platform & parsing tracklist..."))
                }

                val (header, importedTracks) = PlaylistImportEngine.fetchPlaylistMetadata(
                    input = input,
                    platformHint = platform,
                    accessToken = currentState.directApiKeyOrToken
                )

                if (importedTracks.isEmpty()) {
                    _importState.update {
                        it.copy(step = PlaylistImportStep.Error("No tracks found in the provided playlist."))
                    }
                    return@launch
                }

                // Always prioritize the real fetched playlist title from the source link
                val finalTitle = header.title.ifBlank { "Imported Playlist" }
                val finalDesc = header.description.ifBlank { "Imported from ${header.platform}" }
                val updatedHeader = header.copy(title = finalTitle, description = finalDesc)

                _importState.update {
                    it.copy(
                        customTitle = finalTitle,
                        customDescription = finalDesc,
                        step = PlaylistImportStep.Matching(
                            platform = header.platform,
                            playlistTitle = finalTitle,
                            current = 0,
                            total = importedTracks.size,
                            currentTrackName = "Initializing Sound-Matching Engine...",
                            matchedCount = 0
                        )
                    )
                }

                val summary = PlaylistImportEngine.matchTracks(
                    importedTracks = importedTracks,
                    header = updatedHeader
                ) { current, total, trackName, matchedCount ->
                    _importState.update { state ->
                        state.copy(
                            step = PlaylistImportStep.Matching(
                                platform = header.platform,
                                playlistTitle = finalTitle,
                                current = current,
                                total = total,
                                currentTrackName = trackName,
                                matchedCount = matchedCount
                            )
                        )
                    }
                }

                _importState.update {
                    it.copy(
                        step = PlaylistImportStep.Summary(summary),
                        lastSummary = summary
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                _importState.update {
                    it.copy(step = PlaylistImportStep.Error(e.message ?: "Failed to import playlist."))
                }
            } finally { work.close() }
        }
    }

    fun retryUnmatchedOnYouTube(item: MatchResult) {
        val snapshot = _importState.value
        val summary = (snapshot.step as? PlaylistImportStep.Summary)?.summary ?: return
        val index = item.originalIndex
        if (!snapshot.isDialogOpen || index < 0 || summary.unmatchedItems.none {
                it.originalIndex == index && it.original == item.original
            }) return
        val generation = importGeneration.get()
        val job = viewModelScope.launch(AppDispatchers.CpuBounded, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val work = com.example.performance.BackgroundWorkCoordinator.busy()
            try {
                val result = PlaylistImportEngine.retryOnYouTube(item.original).copy(originalIndex = index)
                ensureActive()
                _importState.update { current ->
                    val currentSummary = (current.step as? PlaylistImportStep.Summary)?.summary
                    if (generation != importGeneration.get() || !current.isDialogOpen || currentSummary == null ||
                        currentSummary.unmatchedItems.none { it.originalIndex == index && it.original == item.original }) current
                    else if (result.matchStatus == MatchStatus.NOT_FOUND || result.matchedTrack == null) {
                        current.copy(retryMessages = current.retryMessages + (index to "No verified YouTube Music match found."))
                    } else {
                        val updated = currentSummary.copy(
                            matchedItems = (currentSummary.matchedItems + result).sortedBy { it.originalIndex },
                            unmatchedItems = currentSummary.unmatchedItems.filterNot { it.originalIndex == index })
                        current.copy(step = PlaylistImportStep.Summary(updated), lastSummary = updated,
                            retryMessages = current.retryMessages - index)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                _importState.update { current -> if (generation != importGeneration.get()) current else
                    current.copy(retryMessages = current.retryMessages +
                        (index to (e.message ?: "Couldn't search YouTube Music. Tap to retry."))) }
            } finally {
                importRetryJobs.remove(index, kotlin.coroutines.coroutineContext[Job])
                _importState.update { current -> if (generation != importGeneration.get()) current else
                    current.copy(retryingRows = current.retryingRows - index) }
                work.close()
            }
        }
        if (importRetryJobs.putIfAbsent(index, job) != null) { job.cancel(); return }
        _importState.update { current -> if (generation != importGeneration.get()) current else
            current.copy(retryingRows = current.retryingRows + index, retryMessages = current.retryMessages - index) }
        if (generation == importGeneration.get()) job.start() else {
            importRetryJobs.remove(index, job)
            job.cancel()
        }
    }

    fun saveImportedPlaylist(onSaved: ((Long) -> Unit)? = null) {
        val snapshot = _importState.value
        if (snapshot.retryingRows.isNotEmpty()) return
        val summary = (snapshot.step as? PlaylistImportStep.Summary)?.summary ?: return
        val generation = importGeneration.get()
        _importState.update { it.copy(step = PlaylistImportStep.Saving(summary.playlistTitle)) }

        importJob = viewModelScope.launch(AppDispatchers.CpuBounded) {
            val work = com.example.performance.BackgroundWorkCoordinator.busy()
            try {
                val matchedTracks = summary.matchedItems.mapNotNull { it.matchedTrack }
                if (matchedTracks.isEmpty()) {
                    _importState.update { it.copy(step = PlaylistImportStep.Error("Cannot save empty playlist. No tracks were matched.")) }
                    return@launch
                }
                val title = snapshot.customTitle.trim().ifBlank { summary.playlistTitle }
                val desc = snapshot.customDescription.ifBlank { summary.playlistDescription }
                val cover = summary.coverUrl.ifBlank { matchedTracks.firstOrNull()?.coverUrl.orEmpty() }

                val (playlistId, added) = repository.savePlaylistImport(
                    title = title,
                    description = desc,
                    coverUrl = cover,
                    tracks = matchedTracks
                )

                ensureActive()
                _importState.update {
                    if (generation != importGeneration.get()) it else it.copy(
                        step = PlaylistImportStep.Success(
                            playlistId = playlistId,
                            playlistTitle = title,
                            trackCount = added
                        )
                    )
                }
                withContext(Dispatchers.Main.immediate) {
                    if (generation == importGeneration.get()) onSaved?.invoke(playlistId)
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                _importState.update {
                    it.copy(step = PlaylistImportStep.Error("Error saving playlist to library: ${e.message}"))
                }
            } finally { work.close() }
        }
    }

    fun resetImportStep() {
        importJob?.cancel()
        cancelImportRetries()
        _importState.update { it.copy(step = PlaylistImportStep.Idle, customTitle = "", customDescription = "") }
    }

    override fun onCleared() {
        super.onCleared()
        lyricsJob?.cancel()
        searchJob?.cancel()
        exploreIndexJob?.cancel()
        playlistTracksJob?.cancel()
        importJob?.cancel()
        cancelImportRetries()
    }

    companion object {
        fun provideFactory(
            repository: MusicRepository,
            playbackManager: PlaybackManager,
            application: android.app.Application = com.example.XtremeMusicApp.getInstance()
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return PlayerViewModel(repository, playbackManager, application) as T
            }
        }
    }
}
