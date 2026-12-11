package com.example.ui.viewmodel

import android.app.Application
import androidx.lifecycle.*
import com.example.data.cache.*
import com.example.data.local.*
import com.example.data.model.*
import com.example.data.remote.YouTubeMusicApiService
import com.example.data.repository.*
import com.example.performance.*
import com.example.playback.PlaybackManager
import com.example.recommendation.HomeRecommendationPolicy
import com.example.recommendation.HomeUserMode
import com.example.recommendation.PersonalHomePicks
import com.example.recommendation.PersonalRecommendations
import com.example.assistant.AssistantMusicPreferences
import com.example.data.local.AppLanguage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Calendar
import android.os.SystemClock

/** The native feed and its cursors stay independent from locally composed recommendations. */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class HomeViewModel(private val repository: MusicRepository, private val playbackManager: PlaybackManager,
    application: Application, private val suppliedDatabase: MusicDatabase? = null,
    private val homeLoader: suspend (String, String?, Boolean) -> com.example.data.remote.YouTubeHomeParser.ParsedHomeFeed = { region, token, authenticated ->
        YouTubeMusicApiService.getHomeRecommendations(region, continuation = token, includeAccount = authenticated) },
    private val profileLoader: suspend (UserProfile, Int, Boolean) -> YouTubeMusicApiService.ProfileShelfResult = { profile, rotation, force ->
        YouTubeMusicApiService.getProfileShelfResult(HomeCacheIdentity.region(profile), profile.languages, rotation, force) },
    private val accountIdentity: () -> String = YouTubeMusicApiService::discoveryAccountIdentity,
    private val accountUpdates: Flow<*> = com.example.data.remote.YouTubeAudioStreamService.discoveryAccountChanges,
    private val elapsedTime: () -> Long = SystemClock::elapsedRealtime,
    private val supplementalLoader: suspend (String, String, Boolean) -> com.example.data.remote.YouTubeHomeParser.ParsedHomeFeed = { region, browseId, authenticated ->
        YouTubeMusicApiService.getHomeRecommendations(region, includeAccount = authenticated, browseId = browseId) },
    private val supplementContinuationLoader: suspend (String, String, String, Boolean) -> com.example.data.remote.YouTubeHomeParser.ParsedHomeFeed = { region, browse, token, authenticated ->
        YouTubeMusicApiService.getHomeRecommendations(region, continuation = token, includeAccount = authenticated, browseId = browse) },
    private val prepareCoreTabs: suspend () -> Unit = { repository.prepareStartupTabs() },
    private val connectivityUpdates: Flow<Boolean> = flow {
        val monitor = withContext(AppDispatchers.Io) { com.example.playback.NetworkQualityMonitor.getInstance(application) }
        emitAll(monitor.connectionType.map { it != com.example.playback.NetworkConnectionType.OFFLINE }.distinctUntilChanged())
    },
    private val awaitAccountIdentity: suspend () -> Unit = {
        (application as? com.example.XtremeMusicApp)?.awaitDiscoveryIdentity()
    }
) : AndroidViewModel(application) {
    private val owner = viewModelScope + AppDispatchers.HomeBookkeeping + WorkClassification(WorkClass.VISIBLE_CONTENT)
    private val cache = HomeCardCache(application)
    private val shelfIndex = HomeShelfIdentity.Index()
    private val projectionMutex = Mutex()
    private val database by lazy { suppliedDatabase ?: MusicDatabase.getDatabase(application) }
    private val artistHistory by lazy { LocalArtistHistory.StatsReader(database) }
    private val _userProfile = MutableStateFlow(UserProfilePreferences.peekUserProfile()
        ?: (application as? com.example.XtremeMusicApp)?.startupSettings?.profile ?: UserProfile())
    val userProfile = _userProfile.asStateFlow()
    private fun currentHomeKey(profile: UserProfile) = HomeCacheIdentity.home(profile, accountIdentity())
    private fun currentProfileKey(profile: UserProfile) = HomeCacheIdentity.profile(profile, accountIdentity())
    private var homeKey = currentHomeKey(_userProfile.value)
    private var serverCacheKey = homeKey
    private var profileKey = currentProfileKey(_userProfile.value)
    private val _serverShelves = MutableStateFlow<List<ServerHomeShelf>>(emptyList())
    val serverShelves = _serverShelves.asStateFlow()
    private val _serverCards = MutableStateFlow(initialHomeSkeletons())
    private val _profileShelf = MutableStateFlow<ServerHomeShelf?>(null)
    private val personal = (application as? com.example.XtremeMusicApp)?.let(PersonalRecommendations::get)
    private val personalPicks = MutableStateFlow<Pair<String, PersonalHomePicks>?>(null)
    private val personalRecent = MutableStateFlow<List<MusicTrack>>(emptyList())
    private val personalRefresh = MutableStateFlow(0)
    internal val homePresentation = personal?.let { service ->
        combine(_serverCards, _profileShelf, personalPicks, service.changes) { cards, nativeProfile, picks, identity ->
            val current = picks?.takeIf { it.first == identity }?.second
            if (current == null) HomeRecommendationsPresentation(cards, nativeProfile)
            else withContext(AppDispatchers.CpuBounded) {
                if (com.example.recommendation.isAiIdentity(identity)) presentAiHome(cards, nativeProfile, current)
                else HomeRecommendationsPresentation(applyPersonalQuickPicks(cards, current.quickPicks),
                    applyPersonalForYou(nativeProfile, current.forYou))
            }
        }
    }?.stateIn(owner, SharingStarted.Eagerly, HomeRecommendationsPresentation(_serverCards.value, null))
    val serverCards = homePresentation?.map { it.cards }?.stateIn(owner, SharingStarted.Eagerly, _serverCards.value)
        ?: _serverCards.asStateFlow()
    private val _profileStatus = MutableStateFlow(ShelfLoadStatus.EMPTY)
    val profileStatus = _profileStatus.asStateFlow()
    private val _continuationStatus = MutableStateFlow(ShelfLoadStatus.EMPTY)
    val continuationStatus = _continuationStatus.asStateFlow()
    private val _artistStatus = MutableStateFlow(ShelfLoadStatus.LOADING)
    val artistStatus = _artistStatus.asStateFlow()
    val profileShelf = homePresentation?.map { it.profile }?.stateIn(owner, SharingStarted.Eagerly, null)
        ?: _profileShelf.asStateFlow()
    private val _revealedShelfCount = MutableStateFlow(3)
    val revealedShelfCount = _revealedShelfCount.asStateFlow()
    private val _listeningHistoryCard = MutableStateFlow(SectionState(title = "Jump Back In", subtitle = "Based on your recent listening history & frequency"))
    val listeningHistoryCard = _listeningHistoryCard.asStateFlow()
    val recentlyPlayed = _listeningHistoryCard.map { it.tracks }.stateIn(owner, SharingStarted.Eagerly, emptyList())
    val pillsCardTracks = recentlyPlayed.map { it.take(RECENTLY_PLAYED_CARD_LIMIT) }.stateIn(owner, SharingStarted.Eagerly, emptyList())
    private val _mostListenedArtists = MutableStateFlow<List<MostListenedArtist>>(emptyList())
    val mostListenedArtists = _mostListenedArtists.asStateFlow()
    private val _hasListenedArtists = MutableStateFlow(false)
    val hasListenedArtists = _hasListenedArtists.asStateFlow()
    val hasRecentlyPlayedShelf = _listeningHistoryCard.map { it.tracks.size >= RECENTLY_PLAYED_CARD_LIMIT }
        .stateIn(owner, SharingStarted.Eagerly, false)
    private val _userMode = MutableStateFlow(HomeUserMode.LOADING)
    val userMode = _userMode.asStateFlow()
    internal val aiRadioSeed = personal?.let { service ->
        combine(personalPicks, service.changes) { picks, identity ->
            picks?.takeIf { it.first == identity }?.second?.aiOrder?.firstOrNull(::isNativeRadioSeed)
        }.stateIn(owner, SharingStarted.Eagerly, null)
    } ?: flowOf(null)
    val heroSeedTrack = combine(playbackManager.uiState.map { it.currentTrack }.distinctUntilChanged(),
        recentlyPlayed, _serverShelves, _profileShelf, personalPicks) { playing, recent, server, profile, picks ->
        playing?.takeUnless(MusicTrack::isLocalAudioFile)
            ?: recent.firstOrNull { !it.isLocalAudioFile() }
            ?: picks?.takeIf { it.first == personal?.identity() }
                ?.second?.quickPicks?.firstOrNull(::isNativeRadioSeed)
            ?: server.firstNotNullOfOrNull { it.tracks.firstOrNull(::isNativeRadioSeed) }
            ?: profile?.tracks?.firstOrNull(::isNativeRadioSeed)
    }.stateIn(owner, SharingStarted.Eagerly, null)
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing = _isRefreshing.asStateFlow()
    private val _refreshErrorMessage = MutableStateFlow<String?>(null)
    val refreshErrorMessage = _refreshErrorMessage.asStateFlow()
    private val restored = CompletableDeferred<Unit>()
    private var homeCacheRestore = CompletableDeferred<Unit>().apply { complete(Unit) }
    private var profileCacheRestore = CompletableDeferred<Unit>().apply { complete(Unit) }
    private var visible = false
    private val homeVisible = MutableStateFlow(false)
    private val accountReady = CompletableDeferred<Unit>()
    private val homeActive = combine(homeVisible, BackgroundWorkCoordinator.uiForeground) { visible, foreground ->
        visible && foreground
    }.distinctUntilChanged().stateIn(owner, SharingStarted.Eagerly, false)
    private val localRestored = CompletableDeferred<Unit>()
    private val profileRestored = CompletableDeferred<Unit>()
    private val homeDrawAt = MutableStateFlow<Long?>(null)
    private val initialNativeReadyAt = MutableStateFlow<Long?>(null)
    val initialHomePreparedAt = initialNativeReadyAt.asStateFlow()
    private val startupRevision = MutableStateFlow(0L)
    private val _coreTabsReady = MutableStateFlow(false)
    val coreTabsReady = _coreTabsReady.asStateFlow()
    private var deferredServerCache = false
    private val _optionalWorkReady = MutableStateFlow(false)
    val optionalWorkReady = _optionalWorkReady.asStateFlow()
    private val _artistPortraitsReady = MutableStateFlow(false)
    val artistPortraitsReady = _artistPortraitsReady.asStateFlow()
    private val profileWorkReady = MutableStateFlow(false)
    private val _profileShelfVisible = MutableStateFlow(false)
    val profileShelfVisible = _profileShelfVisible.asStateFlow()
    private val _additionalShelvesUnlocked = MutableStateFlow(false)
    val additionalShelvesUnlocked = _additionalShelvesUnlocked.asStateFlow()
    private var nativePageJob: Job? = null
    private val primarySettled = MutableStateFlow(false)
    fun onHomeFrameDrawn() {
        if (homeDrawAt.compareAndSet(null, elapsedTime())) {
            android.util.Log.d("HomeWork", "first-draw at=${homeDrawAt.value}")
        }
    }
    private val artistSectionRelevant = MutableStateFlow(false)
    fun setArtistSectionRelevant(active: Boolean) {
        artistSectionRelevant.value = active
        if (active) owner.launch {
            if (artistIdentityDirty) { artistIdentityDirty = false; artistRequests.update { it + 1 } }
        }
    }
    private var artistIdentityDirty = false
    private var serverGeneration = 0L
    private var profileGeneration = 0L
    private var serverFetchedAt = 0L
    private var profileFetchedAt = 0L
    private var serverSuccess = false
    private var profileSuccess = false
    private var serverAttemptAt: Long? = null
    private var profileAttemptAt: Long? = null
    private var profileRotation = 0
    private val supplementalBrowseIds = listOf("FEmusic_new_releases", "FEmusic_explore")
    private var homeContinuationToken: String? = null
    private var serverJob: Deferred<Boolean>? = null
    private var serverUrgent = MutableStateFlow(false)
    private var profileJob: Deferred<Boolean>? = null
    private val profileRequests = MutableStateFlow(0L)
    private var profileForcePending = false
    private val sources = linkedMapOf<String, HomeBrowseSnapshot>()
    // Request-status changes reuse the projection of these immutable source lists.
    private var projectedKey: String? = null
    private var projectedGeneration = -1L
    private var projectedInputs: List<List<ServerHomeShelf>>? = null
    private var projectedShelves: List<ServerHomeShelf> = emptyList()
    private val sourceJobs = mutableMapOf<String, Job>()
    private val sourceUrgency = mutableMapOf<String, MutableStateFlow<Boolean>>()
    // Two primary turns per cycle keep native Home preferred without starving supplements.
    private val paginationOrder = listOf("FEmusic_home", "FEmusic_new_releases", "FEmusic_home", "FEmusic_explore")
    private var paginationTurn = 0
    private var lastConnectivityRetryAt: Long? = null
    private val sourceGenerations = mutableMapOf<String, Long>()
    private val sourceFailures = mutableMapOf<String, ContinuationFailure>()
    private val loadingSources = mutableSetOf<String>()
    private val _paginationRevision = MutableStateFlow(0L)
    val paginationRevision = _paginationRevision.asStateFlow()
    private var refreshJob: Job? = null
    private var refreshIsExplicit = false
    private val artistRequests = MutableStateFlow(0L)
    private val artistRetries = MutableStateFlow(0L)
    private var historyUnavailable = false
    private var artistFailed = false
    private val historyRetry = MutableStateFlow(0L)
    private var recentMetadataRevision: String? = null
    private var artistMetadataRevision: String? = null
    private var recentTrackIds: List<String> = emptyList()
    private var recentPlayedIds: List<String> = emptyList()
    private var recentMetadata: List<MusicTrack> = emptyList()

    init {
        personal?.let { service ->
            owner.launch {
                val visible = combine(homeActive, profileWorkReady) { active, admitted -> active && admitted }
                    .distinctUntilChanged()
                visible.collectLatest { active ->
                    if (!active) return@collectLatest
                    val favorites = database.musicDao().observeRecommendationFavorites()
                        .map { rows -> rows.map(TrackEntity::toMusicTrack) }
                        .catch { if (it is CancellationException) throw it else emit(emptyList()) }
                        .distinctUntilChanged().flowOn(AppDispatchers.Database)
                    var lastRefresh = personalRefresh.value
                    service.changes.collectLatest { identity ->
                        if (personalPicks.value?.first != identity) personalPicks.value = null
                        val aiSelected = com.example.recommendation.isAiIdentity(identity)
                        val native = _serverShelves.map { shelves ->
                            shelves.asSequence().filter { it.nativeKind() != NativeShelfKind.MUSIC_VIDEOS }
                                .flatMap { it.tracks.asSequence() }.distinctBy(MusicTrack::id)
                                .take(if (aiSelected) 80 else 40).toList()
                        }.distinctUntilChanged().flowOn(AppDispatchers.CpuBounded)
                        val liveTracks = if (aiSelected)
                            playbackManager.uiState.map { it.currentTrack?.takeUnless(MusicTrack::isLocalAudioFile) }.distinctUntilChanged() else flowOf(null)
                        val liveAndNative = combine(native, liveTracks, ::Pair)
                        combine(liveAndNative, personalRecent, favorites, personalRefresh, _userProfile) { (tracks, live), recent, liked, refresh, profile ->
                            val preferences = AssistantMusicPreferences.from(profile, AppLanguage.catalogTag)
                            fun current() = service.identity() == identity &&
                                preferences == AssistantMusicPreferences.from(_userProfile.value, AppLanguage.catalogTag)
                            suspend {
                                if (!current()) Unit
                                else if (identity != "|" || recent.isNotEmpty() || liked.isNotEmpty()) {
                                    val force = refresh != lastRefresh
                                    lastRefresh = refresh
                                    val picks = com.example.recommendation.DiscoveryRequestCoordinator.withPriority(
                                        MutableStateFlow(false), awaitFrameQuiet = false
                                    ) {
                                        service.home(profile, tracks, recent, liked, force, liveTrack = live) { familiar ->
                                            if (current() && personalPicks.value == null)
                                                personalPicks.value = identity to familiar
                                        }
                                    }
                                    if (current()) personalPicks.value = identity to picks
                                } else personalPicks.value = null
                            }
                        }.debounce(1_500L).conflate().collect { update ->
                            try { update() } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { /* Keep the usable Home rows. */ }
                        }
                    }
                }
            }
        }
        owner.launch {
            combine(homeActive, startupRevision) { active, revision -> revision.takeIf { active } }
                .distinctUntilChanged().collectLatest { revision ->
                    if (revision != null) {
                        homeDrawAt.first { it != null }
                        prepareCoreCaches()
                    }
                }
        }
        owner.launch { restoreLocalCache() }
        owner.launch {
            accountReady.await()
            restoreProfileCache(profileKey, profileGeneration)
            combine(homeActive, profileRequests) { active, request -> request.takeIf { active } }
                .collectLatest { request ->
                    if (request == null) return@collectLatest
                    try {
                        val key = profileKey
                        val generation = profileGeneration
                        restoreProfileCache(key, generation)
                        profileWorkReady.value = true
                        if (loadProfileShelf(profileForcePending)) profileForcePending = false
                    } finally {
                        if (!homeActive.value) profileJob?.cancelAndJoin()
                    }
                }
        }
        owner.launch {
            var previous: Boolean? = null
            combine(homeVisible, BackgroundWorkCoordinator.uiForeground) { active, foreground -> active && foreground }
                .distinctUntilChanged().flatMapLatest { active -> if (active) connectivityUpdates else emptyFlow() }
                .distinctUntilChanged().collect { online ->
                    val recovered = online && previous == false
                    previous = online
                    val now = elapsedTime()
                    if (recovered && (lastConnectivityRetryAt == null || now - lastConnectivityRetryAt!! >= 15_000L)) {
                        lastConnectivityRetryAt = now
                        supplementalBrowseIds.forEach { browse -> sourceFailures[browse]?.takeIf { it.token == "initial" }?.let {
                            sourceFailures[browse] = it.copy(retryAt = now)
                        } }
                        scheduleSupplements(false)
                        if (_profileStatus.value == ShelfLoadStatus.ERROR) {
                            profileAttemptAt = null
                            requestProfileShelf(false)
                        }
                        if (serverJob?.isActive != true && _refreshErrorMessage.value != null) {
                            serverAttemptAt = null
                            owner.launch { loadServerHome(false) }
                        }
                    }
                }
        }
        owner.launch {
            try {
                awaitAccountIdentity()
                // An unopened encrypted store is not an anonymous account. Settle the
                // identity before either cache selection or the first browse flight.
                homeKey = currentHomeKey(_userProfile.value)
                serverCacheKey = homeKey
                profileKey = currentProfileKey(_userProfile.value)
                accountReady.complete(Unit)
                BackgroundWorkCoordinator.traceWork("Home native cache restore") { restoreCachedHome() }
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* A missing cache never blocks the native request. */ }
            finally { accountReady.complete(Unit); restored.complete(Unit) }
        }
        owner.launch {
            restored.await()
            UserProfilePreferences.getUserProfileFlow(application).collect { applyUserProfile(it) }
        }
        owner.launch {
            restored.await()
            merge(accountUpdates.map { Unit }, AppLanguage.changes.map { Unit }).collect {
                applyUserProfile(_userProfile.value)
            }
        }
        owner.launch {
            localRestored.await()
            combine(historyRetry, homeActive) { retry, active -> retry.takeIf { active } }
                .distinctUntilChanged().flatMapLatest { retry -> if (retry == null) emptyFlow() else flow {
                    emitAll(database.listeningEventDao().observeActualPlaySnapshot(countLifetime = false)
                        .distinctUntilChanged(::sameLocalHomeSnapshot).flowOn(AppDispatchers.CpuBounded))
                }.catch { error ->
                    if (error is CancellationException) throw error
                    android.util.Log.w("HomeFeed", "Listening snapshot unavailable: ${error.javaClass.simpleName}")
                    historyUnavailable = true
                    _userMode.value = HomeUserMode.UNAVAILABLE
                } }.collectLatest { rowsSnapshot -> BackgroundWorkCoordinator.traceWork("Home listening history") {
                    try {
                        val metadataRevision = rowsSnapshot.firstOrNull()?.trackMetadataRevision
                        val metadataChanged = metadataRevision == null || metadataRevision != recentMetadataRevision
                        val representativeRevision = rowsSnapshot.firstOrNull()?.artistMetadataRevision
                        val representativesChanged = representativeRevision == null || representativeRevision != artistMetadataRevision
                        val previousIds = recentTrackIds
                        val (ids, playedIds, missingIds) = withContext(AppDispatchers.CpuBounded) {
                            val events = rowsSnapshot.mapNotNull { it.event }
                                .filterNot { isLocalTrackIdOrSource(it.trackId, it.source) }
                            val ids = events.map { it.trackId }.distinct()
                            val missing = if (metadataChanged) ids else if (ids == previousIds) emptyList()
                                else previousIds.toHashSet().let { known -> ids.filterNot(known::contains) }
                            Triple(ids, events.asSequence().filter(HomeRecommendationPolicy::played)
                                .map { it.trackId }.distinct().toList(), missing)
                        }
                        val reuseMetadata = !metadataChanged && missingIds.isEmpty()
                        val tracks = if (reuseMetadata && ids.size == previousIds.size) recentMetadata else {
                            val records = if (missingIds.isEmpty()) emptyList() else withContext(AppDispatchers.Database) {
                                missingIds.chunked(900).flatMap { database.musicDao().getTracksByIds(it) }
                            }
                            withContext(AppDispatchers.CpuBounded) {
                                val existing = if (metadataChanged) emptyList() else ids.toHashSet().let { wanted -> recentMetadata.filter { it.id in wanted } }
                                existing + records.map { it.toMusicTrack() }
                            }
                        }
                        // The order/actual-audio predicate can change without track metadata
                        // changing (for example a zero-time occurrence starts playing).
                        val recent = if (reuseMetadata && playedIds == recentPlayedIds) _listeningHistoryCard.value.tracks
                        else withContext(AppDispatchers.CpuBounded) {
                            val byId = tracks.associateBy { it.id }; val seen = HomeRecommendationPolicy.Recordings()
                            playedIds.asSequence().mapNotNull { byId[it] }
                                .filterNot(MusicTrack::isLocalAudioFile)
                                .filter(seen::add).take(30).toList()
                        }
                        recentMetadataRevision = metadataRevision; recentTrackIds = ids; recentPlayedIds = playedIds; recentMetadata = tracks
                        if (personal != null) {
                            personalRecent.value = withContext(AppDispatchers.CpuBounded) {
                                val byId = tracks.associateBy { it.id }
                                rowsSnapshot.asSequence().mapNotNull { it.event }.filter(HomeRecommendationPolicy::meaningful)
                                    .map { it.trackId }.distinct().mapNotNull(byId::get)
                                    .filterNot(MusicTrack::isLocalAudioFile).take(20).toList()
                            }
                        }
                        historyUnavailable = false
                        _userMode.value = HomeUserMode.confirmed(rowsSnapshot.firstOrNull()?.total ?: 0, false)
                        val historyChanged = _listeningHistoryCard.value.tracks != recent
                        _listeningHistoryCard.update { it.copy(tracks = recent, isLoaded = recent.isNotEmpty(), isLoading = false) }
                        artistMetadataRevision = representativeRevision
                        if (historyChanged) cache.saveLocal(snapshot())
                        if (representativesChanged) artistRequests.update { it + 1 }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        historyUnavailable = true
                        _userMode.value = HomeUserMode.UNAVAILABLE
                    }
                } }
        }
        owner.launch {
            localRestored.await()
            combine(artistRetries, homeActive) { retry, active -> retry.takeIf { active } }.distinctUntilChanged().flatMapLatest { retry ->
                if (retry == null) emptyFlow()
                else {
                    val totals = database.listeningStatsDao().observeLifetimeArtists()
                        .distinctUntilChanged().flowOn(AppDispatchers.Database)
                    // New credits or artwork identities can re-rank totals already in memory.
                    combine(totals, artistRequests) { rows, _ -> rows }.catch { error ->
                        if (error is CancellationException) throw error
                        artistPreparationFailed()
                    }
                }
            }.collectLatest { totals ->
                try {
                    val artists = BackgroundWorkCoordinator.traceWork("Home artist summaries") {
                        artistHistory.read(totals, artistMetadataRevision)
                    }
                    android.util.Log.d("ArtistPortrait", "shelf-ready count=${artists.size} at=${elapsedTime()}")
                    val changed = artists != _mostListenedArtists.value
                    _hasListenedArtists.value = artists.isNotEmpty()
                    _mostListenedArtists.value = artists
                    artistFailed = false
                    if (changed) cache.saveLocal(snapshot())
                    _artistStatus.value = if (artists.isEmpty()) ShelfLoadStatus.EMPTY else ShelfLoadStatus.SUCCESS
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    artistPreparationFailed()
                }
            }
        }
        owner.launch {
            restored.await()
            var revision = ArtistPhotoRepository.identities.value
            ArtistPhotoRepository.identities.collect { next ->
                if (next != revision) {
                    revision = next
                    if (visible && artistSectionRelevant.value) artistRequests.update { it + 1 }
                    else artistIdentityDirty = true
                }
            }
        }
        owner.launch {
            restored.await()
            var canonicalRevision = com.example.data.repository.CanonicalArtistIdentity.updates.value
            com.example.data.repository.CanonicalArtistIdentity.updates.collect { next ->
                if (next != canonicalRevision) {
                    canonicalRevision = next
                    if (visible && artistSectionRelevant.value) artistRequests.update { it + 1 }
                    else artistIdentityDirty = true
                }
            }
        }
    }
    private suspend fun restoreLocalCache() {
        try {
            val saved = BackgroundWorkCoordinator.traceWork("Home listening and artist cache") { cache.readLocal(homeKey) }
            saved?.let {
                val recent = it.history.tracks.filterNot(MusicTrack::isLocalAudioFile)
                _listeningHistoryCard.update { card -> card.copy(tracks = recent, isLoaded = recent.isNotEmpty()) }
                if (it.artistDataVersion == 4) {
                    val artists = it.artists.filterNot { artist ->
                        (artist.tracks.isNotEmpty() && artist.tracks.all(MusicTrack::isLocalAudioFile)) ||
                            (artist.browseId.isBlank() &&
                                CanonicalArtistIdentity.isMalformedCombinedArtistName(artist.name))
                    }.take(15)
                    _mostListenedArtists.value = artists
                    _hasListenedArtists.value = artists.isNotEmpty()
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Room remains authoritative. */ }
        finally {
            _optionalWorkReady.value = true
            _artistPortraitsReady.value = true
            localRestored.complete(Unit)
        }
    }

    private suspend fun restoreProfileCache(key: String, generation: Long) {
        val restoring = profileCacheRestore
        if (restoring.isCompleted && profileRestored.isCompleted) return
        try {
            val saved = BackgroundWorkCoordinator.traceWork("Home profile cache restore") { cache.readProfile(key) }
            if (generation == profileGeneration && key == profileKey) saved?.let(::restoreProfile)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Retain the shelf while refreshing. */ }
        if (generation == profileGeneration && key == profileKey) {
            _profileShelfVisible.value = true
            restoring.complete(Unit)
            profileRestored.complete(Unit)
        }
    }

    private suspend fun prepareCoreCaches() {
        if (_coreTabsReady.value) return
        try {
            BackgroundWorkCoordinator.coreTabsPreparation().use {
                BackgroundWorkCoordinator.traceWork("Startup core tabs") { prepareCoreTabs() }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { android.util.Log.w("HomeStartup", "Core caches settled: ${error.javaClass.simpleName}") }
        _coreTabsReady.value = true
    }

    private suspend fun persistServerCache() = cache.saveCanonicalHome(snapshot())

    private suspend fun restoreRemainingNativeCache() {
        if (!deferredServerCache) return
        val key = homeKey; val generation = serverGeneration
        val saved = cache.readServer(serverCacheKey)
        if (key != homeKey || generation != serverGeneration) return
        deferredServerCache = false
        if (saved != null) {
            val prior = saved.browseSources.ifEmpty { listOf(HomeBrowseSnapshot("FEmusic_home", saved.profileKey.substringAfter('|'),
                saved.serverShelves, saved.continuationToken, saved.consumedContinuations, saved.refreshedAt, saved.serverFetchSucceeded)) }
            for (cached in prior) {
                if (cached.accountIdentity != serverCacheKey.substringAfter('|')) continue
                val retained = sources[cached.browseId]
                // Equal timestamps identify the initial three-shelf projection of
                // this exact checkpoint. Restore its full source, not a refresh
                // from the deliberately incomplete startup projection.
                sources[cached.browseId] = if (retained == null || retained.fetchedAt <= cached.fetchedAt) cached else retained.copy(
                    shelves = withContext(AppDispatchers.CpuBounded) { shelfIndex.refresh(cached.shelves, retained.shelves) })
            }
            projectedInputs = null
        }
        publishSources()
    }

    private fun artistPreparationFailed() {
        artistFailed = true // Preserve the last valid saved-duration ranking.
        android.util.Log.w("HomeFeed", "Artist preparation failed; cached artists=${_mostListenedArtists.value.size}")
        _artistStatus.value = ShelfLoadStatus.ERROR
    }
    private suspend fun publishServer(shelves: List<ServerHomeShelf>, status: ShelfLoadStatus = ShelfLoadStatus.SUCCESS,
        message: String = "") {
        val key = homeKey; val generation = serverGeneration
        val unique = if (shelves.isEmpty() || shelves === _serverShelves.value) shelves else withContext(AppDispatchers.CpuBounded) {
            shelfIndex.deduplicate(shelves.mapNotNull(::songRecommendations))
        }
        val presented = orderedShelves(unique)
        if (key != homeKey || generation != serverGeneration) return
        _revealedShelfCount.value = presented.size
        _serverCards.value = presentNativeShelves(_serverCards.value, presented, status, message)
        _serverShelves.value = unique
        markInitialNativeReady()
    }
    private fun orderedShelves(shelves: List<ServerHomeShelf>): List<ServerHomeShelf> {
        val initial = initialHomeShelves(shelves)
        return initial + shelves.filterNot { shelf -> initial.any { it.id == shelf.id } }
    }

    private fun markInitialNativeReady() {
        // Wait for the initial native window, not just the scaffold's first draw.
        // A genuinely short/failed response must still let the local stages progress.
        if (initialHomeShelves(_serverShelves.value).size == 3 || primarySettled.value)
            initialNativeReadyAt.compareAndSet(null, elapsedTime())
    }
    private fun snapshot() = SavedHomeCards(serverCacheKey, serverFetchedAt, _listeningHistoryCard.value,
        _mostListenedArtists.value.take(15), null, _serverShelves.value, _profileShelf.value, homeContinuationToken,
        profileKey, profileFetchedAt, serverSuccess, profileSuccess, sources["FEmusic_home"]?.consumed.orEmpty(),
        sourceBrowseId = "FEmusic_home", completedBrowseIds = supplementalBrowseIds.filterTo(linkedSetOf()) { sources[it]?.succeeded == true },
        browseSources = sources.values.toList())
    private suspend fun restoreHome(saved: SavedHomeCards) {
        if (homeKey != currentHomeKey(_userProfile.value) || saved.profileKey !in setOf(homeKey, HomeCacheIdentity.home(_userProfile.value, "anonymous"))) return
        // Freshness and cursor ownership must be coherent before cache-first UI
        // publication can wake another retained Home request.
        deferredServerCache = saved.initialProjection
        serverCacheKey = saved.profileKey
        serverFetchedAt = saved.refreshedAt
        serverSuccess = saved.serverFetchSucceeded && saved.serverContentVersion == SERVER_HOME_CONTENT_VERSION
        sources.clear()
        saved.browseSources.filter { it.browseId in listOf("FEmusic_home") + supplementalBrowseIds &&
            it.accountIdentity == saved.profileKey.substringAfter('|') }.forEach { sources[it.browseId] = it }
        if (sources.isEmpty()) {
            // Older caches contain one combined feed. Keep it visible, but do not
            // pretend that a single old cursor owns all supplemental responses.
            sources["FEmusic_home"] = HomeBrowseSnapshot("FEmusic_home", saved.profileKey.substringAfter('|'),
                saved.serverShelves, saved.continuationToken.takeIf { saved.sourceBrowseId == "FEmusic_home" },
                saved.consumedContinuations.map { it.substringAfter('|', it) }.toSet(), saved.refreshedAt, serverSuccess)
        }
        homeContinuationToken = sources["FEmusic_home"]?.continuation
        publishServer(saved.serverShelves, when {
            saved.serverShelves.isNotEmpty() -> ShelfLoadStatus.SUCCESS
            saved.serverFetchSucceeded -> ShelfLoadStatus.EMPTY
            else -> ShelfLoadStatus.LOADING
        })
    }
    private suspend fun restoreCachedHome() {
        val requested = cache.readInitialServer(homeKey)
        requested?.let { restoreHome(it) }
        if (homeKey != HomeCacheIdentity.home(_userProfile.value, "anonymous") &&
            requested?.serverFetchSucceeded != true && requested?.serverShelves.isNullOrEmpty()) {
            cache.readInitialServer(HomeCacheIdentity.home(_userProfile.value, "anonymous"))?.let { restoreHome(it) }
        }
        restoreRemainingNativeCache()
        _additionalShelvesUnlocked.value = true
    }
    private fun restoreProfile(saved: SavedHomeCards) {
        if (saved.profileShelfKey != profileKey || profileKey != currentProfileKey(_userProfile.value)) return
        _profileShelf.value = saved.profileShelf?.let(::songRecommendations)
        profileFetchedAt = saved.profileFetchedAt
        profileSuccess = saved.profileFetchSucceeded && (saved.profileShelf == null || _profileShelf.value != null)
        _profileStatus.value = if (_profileShelf.value == null) ShelfLoadStatus.EMPTY else ShelfLoadStatus.SUCCESS
    }
    private fun fresh(success: Boolean, fetchedAt: Long, empty: Boolean = false) = success &&
        System.currentTimeMillis() - fetchedAt in 0 until (if (empty) 60_000L else 10 * 60_000L)

    suspend fun loadServerHome(force: Boolean = false): Boolean = withContext(AppDispatchers.HomeBookkeeping) {
        restored.await()
        while (true) {
            val restoring = homeCacheRestore
            restoring.await()
            if (restoring === homeCacheRestore) break
        }
        if (!force && serverCacheKey == homeKey &&
            fresh(serverSuccess, serverFetchedAt, _serverShelves.value.isEmpty()) &&
            sourceFailures["FEmusic_home"] == null) {
            primarySettled.value = true
            markInitialNativeReady()
            return@withContext true
        }
        serverJob?.takeIf { it.isActive }?.let { if (force || initialHomeShelves(_serverShelves.value).size < 3) serverUrgent.value = true; return@withContext it.await() }
        val now = System.currentTimeMillis()
        if (!force && serverAttemptAt?.let { now - it in 0 until 60_000L } == true) return@withContext false
        serverAttemptAt = now
        val key = homeKey; val generation = serverGeneration; val region = HomeCacheIdentity.region(_userProfile.value)
        sourceJobs.remove("FEmusic_home")?.cancel(); sourceUrgency.remove("FEmusic_home")
        val sourceGeneration = (sourceGenerations["FEmusic_home"] ?: 0L) + 1
        sourceGenerations["FEmusic_home"] = sourceGeneration
        sourceFailures.remove("FEmusic_home")
        _continuationStatus.value = ShelfLoadStatus.EMPTY
        if (_serverShelves.value.isEmpty()) publishServer(emptyList(), ShelfLoadStatus.LOADING)
        val urgent = MutableStateFlow(force || serverCacheKey != key || initialHomeShelves(_serverShelves.value).size < 3)
            .also { serverUrgent = it }
        val job = owner.async {
            try {
                val response = com.example.recommendation.DiscoveryRequestCoordinator.withPriority(urgent, awaitFrameQuiet = false, homeContent = true) {
                    BackgroundWorkCoordinator.traceWork("Native Home response") {
                        withContext(AppDispatchers.Io) { homeLoader(region, null, key.substringAfter('|') != "anonymous") }
                    }
                }
                if (generation != serverGeneration || key != homeKey || key != currentHomeKey(_userProfile.value)) return@async false
                if (response.isError) {
                    val message = response.errorMessage ?: "Recommendations are temporarily unavailable. Tap to retry."
                    _refreshErrorMessage.value = message
                    publishSources()
                    return@async false
                }
                val responseAccount = response.accountIdentity ?: key.substringAfter('|')
                if (responseAccount != "anonymous" && responseAccount != key.substringAfter('|')) {
                    _refreshErrorMessage.value = "Home response account did not match the request"
                    if (_serverShelves.value.isEmpty()) publishServer(emptyList(), ShelfLoadStatus.ERROR)
                    return@async false
                }
                if (responseAccount == "anonymous" && key.substringAfter('|') != "anonymous" &&
                    serverCacheKey == key && sources["FEmusic_home"]?.shelves?.isNotEmpty() == true) {
                    // A transient sign-in failure cannot erase a usable personalized feed.
                    publishSources()
                    return@async false
                }
                if (!force && response.shelves.isEmpty() && sources["FEmusic_home"]?.shelves?.isNotEmpty() == true)
                    return@async false
                val responseKey = HomeCacheIdentity.home(_userProfile.value, responseAccount)
                if (sourceGenerations["FEmusic_home"] != sourceGeneration) return@async false
                val previous = sources["FEmusic_home"]?.shelves.orEmpty().takeIf { serverCacheKey == responseKey }.orEmpty()
                val shelves = withContext(AppDispatchers.CpuBounded) { shelfIndex.refresh(previous, response.shelves) }
                if (generation != serverGeneration || key != homeKey || key != currentHomeKey(_userProfile.value)) return@async false
                if (serverCacheKey != responseKey) sources.clear()
                serverCacheKey = responseKey
                serverFetchedAt = System.currentTimeMillis(); serverSuccess = true
                homeContinuationToken = response.continuationToken
                sources["FEmusic_home"] = HomeBrowseSnapshot("FEmusic_home", responseAccount, shelves,
                    response.continuationToken, fetchedAt = serverFetchedAt, succeeded = true)
                _refreshErrorMessage.value = null
                publishSources()
                if (generation != serverGeneration || key != homeKey) return@async false
                if (response.shelves.isEmpty()) _refreshErrorMessage.value = "No recommendations are available. Tap to retry."
                persistServerCache(); true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                _refreshErrorMessage.value = "Recommendations are temporarily unavailable. Tap to retry."
                publishSources()
                false
            }
        }
        serverJob = job
        val loaded = try { job.await() } finally { if (serverJob === job && job.isCompleted) {
            serverJob = null; primarySettled.value = true; publishSources(); _paginationRevision.update { it + 1 }
        } }
        loaded
    }
    suspend fun loadProfileShelf(force: Boolean = false): Boolean = withContext(AppDispatchers.HomeBookkeeping) {
        profileRestored.await()
        while (true) {
            val restoring = profileCacheRestore
            restoring.await()
            if (restoring === profileCacheRestore) break
        }
        if (!force && fresh(profileSuccess, profileFetchedAt, _profileShelf.value == null)) return@withContext true
        profileWorkReady.first { it }
        profileJob?.takeIf { it.isActive }?.let { return@withContext it.await() }
        val now = System.currentTimeMillis()
        if (!force && profileAttemptAt?.let { now - it in 0 until 60_000L } == true) return@withContext false
        profileAttemptAt = now
        val key = profileKey; val generation = profileGeneration; val profile = _userProfile.value; val rotation = profileRotation++
        val job = owner.async {
            try {
                val urgent = MutableStateFlow(force || _profileShelf.value == null)
                val result = com.example.recommendation.DiscoveryRequestCoordinator.withPriority(urgent, awaitFrameQuiet = false, homeContent = true) {
                    BackgroundWorkCoordinator.traceWork("Home profile discovery") {
                        withContext(AppDispatchers.Io) { profileLoader(profile, rotation, force) }
                    }
                }
                if (generation != profileGeneration || key != profileKey || key != currentProfileKey(_userProfile.value)) return@async false
                if (result.isError) { if (_profileShelf.value == null) _profileStatus.value = ShelfLoadStatus.ERROR; return@async false }
                if (!force && result.shelf == null && _profileShelf.value != null) return@async false
                _profileShelf.value = result.shelf; _profileStatus.value = if (result.shelf == null) ShelfLoadStatus.EMPTY else ShelfLoadStatus.SUCCESS; profileFetchedAt = System.currentTimeMillis(); profileSuccess = true
                cache.saveProfile(snapshot()); true
            } catch (cancelled: CancellationException) {
                if (generation == profileGeneration && key == profileKey) profileAttemptAt = null
                throw cancelled
            } catch (_: Exception) { if (_profileShelf.value == null) _profileStatus.value = ShelfLoadStatus.ERROR; false }
        }
        profileJob = job
        try { job.await() } finally { if (profileJob === job && job.isCompleted) profileJob = null }
    }
    private data class ContinuationFailure(val token: String, val attempts: Int, val retryAt: Long)
    private suspend fun publishSources(): Unit = projectionMutex.withLock {
        val key = homeKey; val generation = serverGeneration
        val browseIds = listOf("FEmusic_home") + supplementalBrowseIds
        fun currentInputs() = browseIds.map { sources[it]?.shelves.orEmpty() }
        fun sameShelves(first: List<List<ServerHomeShelf>>, second: List<List<ServerHomeShelf>>) =
            first.size == second.size && first.indices.all { index ->
                first[index] === second[index] || first[index].isEmpty() && second[index].isEmpty()
            }
        var inputs = currentInputs()
        val lastInputs = projectedInputs
        var allShelves = projectedShelves
        var reuse = projectedKey == key && projectedGeneration == generation && lastInputs != null && sameShelves(inputs, lastInputs)
        while (!reuse) {
            val observed = inputs
            val previous = _serverShelves.value
            allShelves = withContext(AppDispatchers.CpuBounded) {
                BackgroundWorkCoordinator.traceWork("Home shelf projection") {
                    shelfIndex.refresh(previous, observed.flatten().mapNotNull(::songRecommendations))
                }
            }
            if (key != homeKey || generation != serverGeneration) return
            val latest = currentInputs()
            // An empty/status-only sibling response can update source bookkeeping
            // during projection. It cannot invalidate the prepared shelf data.
            if (sameShelves(inputs, latest)) break
            inputs = latest
            reuse = projectedKey == key && projectedGeneration == generation && lastInputs != null && sameShelves(inputs, lastInputs)
            if (reuse) allShelves = projectedShelves
        }
        if (key != homeKey || generation != serverGeneration) return
        if (!reuse) {
            projectedKey = key; projectedGeneration = generation; projectedInputs = inputs; projectedShelves = allShelves
            android.util.Log.d("NativeHome", "project shelves=${allShelves.size} at=${elapsedTime()}")
        }
        val shelves = orderedShelves(allShelves)
        _revealedShelfCount.value = shelves.size
        val pending = loadingSources.any { sourceUrgency[it]?.value == true } ||
            !serverSuccess && serverJob?.isActive == true
        _serverCards.value = presentNativeShelves(_serverCards.value, shelves,
            if (pending) ShelfLoadStatus.LOADING else ShelfLoadStatus.SUCCESS)
        _serverShelves.value = allShelves
        markInitialNativeReady()
        android.util.Log.d("NativeHome", "publish shelves=${shelves.size} revealed=${_revealedShelfCount.value} suppressed=${inputs.sumOf { it.size } - shelves.size} pending=$pending auth=${serverCacheKey.substringAfter('|') != "anonymous"} at=${elapsedTime()}")
    }
    private fun sourceFailed(browse: String, token: String, category: String = "response_or_transport") {
        val old = sourceFailures[browse]?.takeIf { it.token == token }
        val attempts = ((old?.attempts ?: 0) + 1).coerceAtMost(6)
        val backoff = (15_000L shl (attempts - 1)).coerceAtMost(300_000L)
        sourceFailures[browse] = ContinuationFailure(token, attempts, elapsedTime() + backoff)
        android.util.Log.d("NativeHome", "failure browse=$browse category=$category attempts=$attempts initial=${token == "initial"}")
    }
    private fun retryAllowed(browse: String, token: String): Boolean = sourceFailures[browse]?.takeIf { it.token == token }
        ?.let { elapsedTime() >= it.retryAt } ?: true

    private fun scheduleSupplements(force: Boolean): List<Job> {
        val requested = mutableListOf<Job>()
        supplementalBrowseIds.forEach { browse ->
            sourceJobs[browse]?.takeIf { it.isActive }?.let { running ->
                if (force) {
                    sourceUrgency[browse]?.value = true
                    BackgroundWorkCoordinator.admissionChanged()
                }
                requested.add(running)
                return@forEach
            }
            val state = sources[browse]
            if (!force && state != null && sourceFailures[browse]?.token != "initial" && fresh(state.succeeded, state.fetchedAt, state.shelves.isEmpty())) return@forEach
            if (!force && !retryAllowed(browse, "initial")) return@forEach
            val key = homeKey; val generation = serverGeneration
            val sourceGeneration = (sourceGenerations[browse] ?: 0L) + 1
            sourceGenerations[browse] = sourceGeneration
            val urgent = MutableStateFlow(force)
            sourceUrgency[browse] = urgent
            val job = owner.launch {
                try {
                    restored.await()
                    if ((!visible && !_isRefreshing.value) || key != homeKey || generation != serverGeneration) return@launch
                    if (!force) combine(homeDrawAt, urgent) { draw, priority -> draw != null || priority }.first { it }
                    if (key != homeKey || generation != serverGeneration || (!visible && !_isRefreshing.value)) return@launch
                    val result = com.example.recommendation.DiscoveryRequestCoordinator.withPriority(urgent, awaitFrameQuiet = false, homeContent = true) {
                        withContext(AppDispatchers.HomeBookkeeping) {
                            loadingSources.add(browse)
                        }
                        withContext(AppDispatchers.Io) { supplementalLoader(HomeCacheIdentity.region(_userProfile.value), browse,
                            key.substringAfter('|') != "anonymous") }
                    }
                    ensureActive()
                    if (key != homeKey || generation != serverGeneration || sourceGenerations[browse] != sourceGeneration) return@launch
                    val account = result.accountIdentity ?: key.substringAfter('|')
                    if (result.isError) { sourceFailed(browse, "initial"); return@launch }
                    if (account != serverCacheKey.substringAfter('|')) {
                        if (account == "anonymous" && !serverSuccess && sources.values.none { it.shelves.isNotEmpty() }) {
                            sources.clear(); serverCacheKey = HomeCacheIdentity.home(_userProfile.value, "anonymous")
                        } else { sourceFailed(browse, "initial", "account_mismatch"); return@launch }
                    }
                    val previousSource = sources[browse]
                    if (!urgent.value && result.shelves.isEmpty() && previousSource?.shelves?.isNotEmpty() == true) return@launch
                    val shelves = withContext(AppDispatchers.CpuBounded) { shelfIndex.refresh(previousSource?.shelves.orEmpty(), result.shelves) }
                    if (key != homeKey || generation != serverGeneration || sourceGenerations[browse] != sourceGeneration || account != serverCacheKey.substringAfter('|')) return@launch
                    sources[browse] = HomeBrowseSnapshot(browse, account, shelves, result.continuationToken,
                        fetchedAt = System.currentTimeMillis(), succeeded = true)
                    sourceFailures.remove(browse)
                    loadingSources.remove(browse)
                    publishSources()
                    persistServerCache()
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { if (key == homeKey && generation == serverGeneration) sourceFailed(browse, "initial") }
                finally { if (sourceGenerations[browse] == sourceGeneration && generation == serverGeneration) {
                    sourceJobs.remove(browse); sourceUrgency.remove(browse); loadingSources.remove(browse)
                    withContext(NonCancellable) { publishSources() }
                    _paginationRevision.update { it + 1 }
                } }
            }
            sourceJobs[browse] = job
            requested.add(job)
        }
        return requested
    }
    fun requestUpcomingHomePage(visibleTail: Boolean, afterAppend: Boolean = false): Job = owner.launch {
        restored.await()
        val generation = serverGeneration
        if (afterAppend) nativePageJob?.join()
        if (generation != serverGeneration || !canPageHome()) return@launch
        if (!requestMoreHome(urgent = visibleTail) && visibleTail) scheduleSupplements(false)
    }

    private fun canPageHome() = visible && BackgroundWorkCoordinator.uiForeground.value && !_isRefreshing.value

    /** The viewport owns this one retry. Changing tab or leaving the tail cancels
     * the timer. The failed token remains unconsumed until a successful append. */
    internal suspend fun retryVisibleHomePage(): Unit = withContext(AppDispatchers.HomeBookkeeping) {
        val generation = serverGeneration
        nativePageJob?.join()
        if (generation != serverGeneration || !canPageHome()) return@withContext
        val next = sourceFailures.entries.filter { (browse, failure) ->
            sources[browse]?.let { it.continuation == failure.token && it.emptyPages < 2 } == true
        }.minByOrNull { it.value.retryAt }
        if (next == null) {
            // A cancelled page can leave its cursor intact without a failure entry.
            if (_continuationStatus.value == ShelfLoadStatus.EMPTY) requestMoreHome()
            return@withContext
        }
        val browse = next.key
        val failure = next.value
        delay((failure.retryAt - elapsedTime()).coerceAtLeast(0))
        if (generation == serverGeneration && canPageHome() && sourceFailures[browse] == failure &&
            sources[browse]?.continuation == failure.token && nativePageJob?.isActive != true &&
            retryAllowed(browse, failure.token)) requestMoreHome()
    }

    private fun requestMoreHome(urgent: Boolean = true): Boolean {
        if (!_additionalShelvesUnlocked.value) return false
        nativePageJob?.takeIf { it.isActive }?.let { running ->
            if (urgent) {
                sourceJobs.entries.firstOrNull { it.value === running }?.key?.let { browse ->
                    if (sourceUrgency[browse]?.compareAndSet(false, true) == true) {
                        BackgroundWorkCoordinator.admissionChanged()
                        owner.launch { publishSources() }
                    }
                }
            }
            return true
        }
        val selected = (paginationOrder.indices).firstOrNull { offset ->
            val id = paginationOrder[(paginationTurn + offset) % paginationOrder.size]
            val state = sources[id]
            val token = state?.continuation
            state != null && token != null && state.emptyPages < 2 && token !in state.consumed &&
                sourceJobs[id]?.isActive != true && (id != "FEmusic_home" || serverJob?.isActive != true) && retryAllowed(id, token)
        } ?: return false
        val index = (paginationTurn + selected) % paginationOrder.size
        val browse = paginationOrder[index]
        paginationTurn = (index + 1) % paginationOrder.size
        val sourceGeneration = (sourceGenerations[browse] ?: 0L) + 1
        sourceGenerations[browse] = sourceGeneration
        sourceUrgency[browse] = MutableStateFlow(urgent)
        val job = owner.launch { loadContinuation(browse, sourceGeneration) }
        nativePageJob = job
        sourceJobs[browse] = job
        return true
    }
    private suspend fun loadContinuation(browse: String, sourceGeneration: Long) {
        val key = homeKey; val generation = serverGeneration
        val requestOwner = currentCoroutineContext()[Job]
        try {
            repeat(2) {
                val state = sources[browse] ?: return
                val token = state.continuation?.takeUnless { it in state.consumed } ?: return
                if (state.emptyPages >= 2 || !retryAllowed(browse, token)) return
                _continuationStatus.value = ShelfLoadStatus.LOADING
                loadingSources.add(browse)
                if (sourceUrgency[browse]?.value == true) publishSources()
                val result = com.example.recommendation.DiscoveryRequestCoordinator.withPriority(sourceUrgency[browse] ?: MutableStateFlow(false), awaitFrameQuiet = false, homeContent = true) {
                    withContext(AppDispatchers.Io) {
                        val region = HomeCacheIdentity.region(_userProfile.value)
                        if (browse == "FEmusic_home") homeLoader(region, token, state.accountIdentity != "anonymous")
                        else supplementContinuationLoader(region, browse, token, state.accountIdentity != "anonymous")
                    }
                }
                currentCoroutineContext().ensureActive()
                if (generation != serverGeneration || key != homeKey || sourceGenerations[browse] != sourceGeneration || sources[browse] !== state) return
                if (result.isError || result.accountIdentity != null && result.accountIdentity != state.accountIdentity) {
                    sourceFailed(browse, token); _continuationStatus.value = ShelfLoadStatus.ERROR; return
                }
                val previousUniqueCount = _serverShelves.value.size
                val appended = withContext(AppDispatchers.CpuBounded) { shelfIndex.deduplicate(state.shelves + result.shelves) }
                if (generation != serverGeneration || key != homeKey || sourceGenerations[browse] != sourceGeneration) return
                val consumed = state.consumed + token
                val changed = appended != state.shelves
                sources[browse] = state.copy(shelves = appended, consumed = consumed,
                    continuation = result.continuationToken?.takeUnless { it in consumed }, emptyPages = if (changed) 0 else state.emptyPages + 1)
                if (browse == "FEmusic_home") homeContinuationToken = sources[browse]?.continuation
                sourceFailures.remove(browse)
                loadingSources.remove(browse)
                publishSources()
                val newShelf = _serverShelves.value.size > previousUniqueCount
                val finished = newShelf || sources[browse]?.continuation == null
                if (finished) {
                    _continuationStatus.value = ShelfLoadStatus.SUCCESS
                    sourceJobs.remove(browse); loadingSources.remove(browse)
                } else sources[browse] = sources.getValue(browse).copy(emptyPages = state.emptyPages + 1)
                persistServerCache()
                if (finished) return
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (key == homeKey && generation == serverGeneration) {
            sources[browse]?.continuation?.let { sourceFailed(browse, it) }; _continuationStatus.value = ShelfLoadStatus.ERROR
        } }
        finally {
            if (generation == serverGeneration && sourceGenerations[browse] == sourceGeneration) {
                sourceJobs.remove(browse); sourceUrgency.remove(browse); loadingSources.remove(browse)
                if (nativePageJob === requestOwner) nativePageJob = null
                if (_continuationStatus.value == ShelfLoadStatus.LOADING) _continuationStatus.value = ShelfLoadStatus.EMPTY
                withContext(NonCancellable) { publishSources() }
                _paginationRevision.update { it + 1 }
            }
        }
    }
    private suspend fun applyUserProfile(profile: UserProfile) {
        val nextHome = currentHomeKey(profile); val nextProfile = currentProfileKey(profile)
        _userProfile.value = profile
        if (nextHome != homeKey || nextProfile != profileKey) {
            profileWorkReady.value = false
            if (nextProfile != profileKey) _profileShelfVisible.value = false
            _coreTabsReady.value = false
            if (nextHome != homeKey) {
                initialNativeReadyAt.value = null; _additionalShelvesUnlocked.value = false
            }
            startupRevision.update { it + 1 }
        }
        // Invalidate both owners before either restoration can suspend.
        val homeChanged = nextHome != homeKey
        val profileChanged = nextProfile != profileKey
        if (profileChanged) {
            personalPicks.value = null
            profileCacheRestore.complete(Unit)
            profileCacheRestore = CompletableDeferred()
            profileGeneration++
            profileJob?.cancel()
            profileKey = nextProfile
            _profileShelf.value = null
            profileFetchedAt = 0; profileSuccess = false; profileAttemptAt = null
            if (visible) requestProfileShelf(false)
            else owner.launch { restoreProfileCache(nextProfile, profileGeneration) }
        }
        if (homeChanged) {
            val restoring = CompletableDeferred<Unit>().also { homeCacheRestore = it }
            serverGeneration++
            serverJob?.cancel()
            sourceJobs.values.toList().forEach { it.cancel() }
            sourceJobs.clear(); sourceUrgency.clear(); sourceFailures.clear(); sources.clear()
            paginationTurn = 0; lastConnectivityRetryAt = null; primarySettled.value = false
            homeKey = nextHome
            projectedInputs = null; projectedShelves = emptyList(); projectedKey = null
            serverCacheKey = nextHome
            homeContinuationToken = null; loadingSources.clear()
            serverFetchedAt = 0; serverSuccess = false; serverAttemptAt = null
            _refreshErrorMessage.value = null
            try {
                publishServer(emptyList(), ShelfLoadStatus.LOADING)
                restoreCachedHome()
            } finally { restoring.complete(Unit) }
            if (visible) { owner.launch { loadServerHome(false) }; scheduleSupplements(false) }
        }
        // Music preference changes keep the native feed; an app locale change gets its own cache key.
        markInitialNativeReady()
    }
    fun setHomeVisible(active: Boolean) {
        if (!active) setHomeScrolling(false)
        owner.launch {
            if (visible == active) return@launch
            visible = active; homeVisible.value = active
            if (active) BackgroundWorkCoordinator.interaction()
            restored.await()
            if (visible != active) return@launch
            if (active) {
                if (homeKey != currentHomeKey(_userProfile.value) || profileKey != currentProfileKey(_userProfile.value)) {
                    applyUserProfile(_userProfile.value)
                }
                if (artistIdentityDirty) { artistIdentityDirty = false; artistRequests.update { it + 1 } }
                val primaryFresh = fresh(serverSuccess, serverFetchedAt, sources.values.none { it.shelves.isNotEmpty() })
                val supplementsFresh = supplementalBrowseIds.all { browse ->
                    val state = sources[browse]
                    state != null && sourceFailures[browse]?.token != "initial" && fresh(state.succeeded, state.fetchedAt, state.shelves.isEmpty())
                }
                if (!primaryFresh || !supplementsFresh || historyUnavailable || artistFailed) {
                    refreshHome(false)
                }
            }
            else {
                if (!serverUrgent.value && !_isRefreshing.value && serverJob?.isActive == true) {
                    serverAttemptAt = null
                    serverJob?.cancel()
                }
                serverUrgent.value = false
                sourceJobs.values.toList().forEach { it.cancel() }; sourceJobs.clear(); sourceUrgency.clear(); loadingSources.clear()
                artistSectionRelevant.value = false
                profileGeneration++;  profileJob?.cancel(); profileAttemptAt = null
                _profileStatus.value = if (_profileShelf.value == null) ShelfLoadStatus.EMPTY else ShelfLoadStatus.SUCCESS
            }
        }
    }
    fun setHomeScrolling(active: Boolean) {
        BackgroundWorkCoordinator.scrolling(this, active)
        com.example.recommendation.DiscoveryRequestCoordinator.homeScrolling(active)
    }
    fun refreshHome(isExplicitPull: Boolean = true): Job = owner.launch {
        restored.await()
        if (isExplicitPull) personalRefresh.update { it + 1 }
        if (isExplicitPull) restoreRemainingNativeCache()
        while (true) {
            val running = refreshJob?.takeIf { it.isActive } ?: break
            if (!isExplicitPull || refreshIsExplicit) { running.join(); return@launch }
            // A cache-only automatic refresh must not swallow an explicit pull. The
            // underlying request jobs are shared, so an actual in-flight fetch is reused.
            running.cancelAndJoin()
        }
        refreshIsExplicit = isExplicitPull
        refreshJob = owner.launch {
            _isRefreshing.value = isExplicitPull
            try {
                if (historyUnavailable) historyRetry.update { it + 1 }
                if (artistFailed) artistRetries.update { it + 1 }
                if (isExplicitPull) {
                    val supplements = scheduleSupplements(true)
                    val primaryLoaded = loadServerHome(true)
                    supplements.joinAll()
                    if (primaryLoaded) requestMoreHome()
                } else {
                    scheduleSupplements(false)
                    loadServerHome(false)
                }
            } finally { _isRefreshing.value = false }
        }
        refreshJob?.join()
    }
    private fun requestProfileShelf(force: Boolean) {
        profileForcePending = profileForcePending || force
        profileRequests.update { it + 1 }
    }
    fun refreshAll() = owner.launch {
        requestProfileShelf(true)
        refreshHome(true).join()
    }
    fun clearRefreshError() { _refreshErrorMessage.value = null }
    fun updateUserProfile(profile: UserProfile) { owner.launch {
        withContext(AppDispatchers.Io) { UserProfilePreferences.saveUserProfile(getApplication(), profile) }; applyUserProfile(profile)
    } }
    fun playTrack(track: MusicTrack, queue: List<MusicTrack>) = playbackManager.playTrack(track, queue)
    fun toggleFavorite(track: MusicTrack) { owner.launch { repository.toggleFavorite(track) } }
    fun computeGreeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
        in 5..11 -> "Good morning"; in 12..16 -> "Good afternoon"; in 17..22 -> "Good evening"; else -> "Late Night Sessions"
    }
    override fun onCleared() {
        restored.cancel(); accountReady.cancel(); localRestored.cancel(); profileRestored.cancel()
        homeCacheRestore.cancel(); profileCacheRestore.cancel()
        setHomeScrolling(false); cache.close(); super.onCleared()
    }
    companion object {
        fun provideFactory(repository: MusicRepository, playbackManager: PlaybackManager, application: Application, prepareCoreTabs: suspend () -> Unit = { repository.prepareStartupTabs() }): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory { @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>) =
                HomeViewModel(repository, playbackManager, application, prepareCoreTabs = prepareCoreTabs) as T }
    }
}
