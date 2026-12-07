package com.example.ui.viewmodel

import android.content.Context
import com.example.data.local.AppLanguage
import com.example.data.model.MusicTrack
import com.example.data.remote.ArchiveFileKey
import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.repository.*
import com.example.performance.AppDispatchers
import com.example.playback.PlaybackSourceKind
import com.example.playback.AudioQuality
import com.example.playback.LosslessDiagnostics.Reason
import com.example.search.RecentSearchEntry
import com.example.search.RecentTrackProvider
import com.example.search.SearchCategories
import com.example.search.SearchAuthenticationExpired
import com.example.search.SearchDiscoverySession
import com.example.search.SearchRanking
import com.example.search.searchKey
import com.example.search.SearchContextKey
import com.example.search.SearchLiveMediaItem
import com.example.search.SearchMediaKind
import com.example.search.SearchPersonalizationProfile
import com.example.search.SearchSuggestionService
import com.example.search.SearchTextSuggestion
import com.example.search.SmartSearchCache
import com.example.search.TopResultPreparationPolicy
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal const val SEARCH_AUTOCOMPLETE_DEBOUNCE_MS = 180L
internal const val SEARCH_LIVE_MEDIA_DEBOUNCE_MS = 350L
internal const val SEARCH_TYPING_DEBOUNCE_MS = SEARCH_LIVE_MEDIA_DEBOUNCE_MS

enum class OptionalProviderStatus {
    DISABLED,
    SKIPPED,
    LOADING,
    SUCCESS,
    EMPTY,
    FAILED
}

data class CatalogSearchState(
    val query: String = "",
    val type: String = SearchCategories.ALL,
    val page: CatalogPage = CatalogPage(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    internal val requestId: Int = 0,
    internal val sourcePolicyKey: String = "",
    val display: CatalogSearchDisplay = CatalogSearchDisplay(),
    val archiveMessage: String? = null,
    val archiveLoading: Boolean = false,
    val archiveNextPage: Int? = null,
    val archiveOwnsContinuation: Boolean = false,
    val isTypingPreview: Boolean = false,
    val textSuggestions: List<SearchTextSuggestion> = emptyList(),
    val liveMediaSuggestions: List<SearchLiveMediaItem> = emptyList(),
    val cachePreviewItems: List<SearchLiveMediaItem> = emptyList(),
    val suggestionsLoading: Boolean = false,
    val paginationError: String? = null,
    val isCachedResult: Boolean = false,
    internal val initialCompleted: Boolean = false,
    internal val addonLoading: Boolean = false,
    val addonStatus: OptionalProviderStatus = OptionalProviderStatus.DISABLED,
    val addonError: String? = null,
    val archiveStatus: OptionalProviderStatus = OptionalProviderStatus.DISABLED
)

internal fun CatalogSearchState.isConfirmedEmpty(): Boolean =
    initialCompleted && !loading && !loadingMore && !isTypingPreview && !archiveLoading && !addonLoading &&
        addonStatus != OptionalProviderStatus.LOADING && addonStatus != OptionalProviderStatus.FAILED &&
        archiveStatus != OptionalProviderStatus.LOADING && archiveStatus != OptionalProviderStatus.FAILED &&
        addonError == null && archiveMessage == null && error == null && paginationError == null &&
        page.warning == null && page.nextPage == null &&
        page.tracks.isEmpty() && page.albums.isEmpty() && page.artists.isEmpty() && page.playlists.isEmpty()

data class CatalogTopResult(
    val key: String,
    val score: Int,
    val track: MusicTrack? = null,
    val destination: CatalogDestination? = null
)

data class CatalogSearchDisplay(
    val top: List<CatalogTopResult> = emptyList(),
    val songs: List<MusicTrack> = emptyList(),
    val albums: List<CatalogAlbum> = emptyList(),
    val artists: List<CatalogArtist> = emptyList(),
    val playlists: List<CatalogPlaylist> = emptyList()
)

/** Calculated only when search data changes, on the browser's Default/CpuBounded dispatcher. */
internal fun CatalogSearchState.withPage(page: CatalogPage, keepTop: Boolean = false): CatalogSearchState {
    if (type != SearchCategories.ALL) {
        return copy(
            page = page,
            display = CatalogSearchDisplay(
                top = emptyList(),
                songs = page.tracks.take(SearchCategories.MAX_RESULTS_PER_CATEGORY),
                albums = page.albums.take(SearchCategories.MAX_RESULTS_PER_CATEGORY),
                artists = CanonicalArtistIdentity.consolidateArtists(page.artists)
                    .take(SearchCategories.MAX_RESULTS_PER_CATEGORY),
                playlists = page.playlists.take(SearchCategories.MAX_RESULTS_PER_CATEGORY)
            )
        )
    }

    val byTrackKey = page.tracks.associateBy(MusicTrack::searchKey)
    val topList = ArrayList<CatalogTopResult>(3)
    val seenTopKeys = LinkedHashSet<String>()
    fun pushTop(candidate: CatalogTopResult) {
        val candidateTrack = candidate.track
        if (candidateTrack != null) {
            val duplicateIdx = topList.indexOfFirst { row ->
                val existingTrack = row.track ?: return@indexOfFirst false
                existingTrack.searchKey() == candidateTrack.searchKey() ||
                    com.example.search.SearchTrackVersions.isSameRecording(
                        existingTrack,
                        candidateTrack,
                        page.searchVideoIds,
                        page.catalogueSongIds
                    )
            }
            if (duplicateIdx >= 0) {
                val existingRow = topList[duplicateIdx]
                val mergedTrack = TrackMetadataMerger.merge(existingRow.track!!, candidateTrack)
                topList[duplicateIdx] = existingRow.copy(track = mergedTrack)
                return
            }
            if (topList.size < 3 && seenTopKeys.add(candidate.key)) {
                topList.add(candidate)
            }
            return
        }
        if (topList.size < 3 && seenTopKeys.add(candidate.key)) {
            topList.add(candidate)
        }
    }

    if (keepTop && display.top.isNotEmpty()) {
        display.top.forEach { row ->
            val updated = when {
                row.track != null -> byTrackKey[row.track.searchKey()]?.let { row.copy(track = it) } ?: row
                row.destination is CatalogDestination.Artist -> {
                    val artist = row.destination.artist
                    if (artist.provider == CatalogProvider.YOUTUBE_MUSIC && artist.verified &&
                        CanonicalArtistIdentity.isVerifiedBrowseId(artist.id)
                    ) {
                        val canonical = CatalogDestination.Artist(CanonicalArtistIdentity.canonicalize(artist))
                        row.copy(key = canonical.searchKey(), destination = canonical)
                    } else null
                }
                else -> row
            }
            if (updated != null) pushTop(updated)
        }
    } else if (page.nativeTopResults.isNotEmpty()) {
        page.nativeTopResults.forEachIndexed { index, item ->
            val score = (100 - index).coerceAtLeast(1)
            when {
                item.track != null -> {
                    val resolved = byTrackKey[item.track.searchKey()] ?: item.track
                    pushTop(CatalogTopResult(resolved.searchKey(), score, track = resolved))
                }
                item.destination is CatalogDestination.Artist -> {
                    val artist = item.destination.artist
                    if (artist.provider == CatalogProvider.YOUTUBE_MUSIC && artist.verified &&
                        CanonicalArtistIdentity.isVerifiedBrowseId(artist.id)
                    ) {
                        val canonical = CatalogDestination.Artist(CanonicalArtistIdentity.canonicalize(artist))
                        pushTop(CatalogTopResult(canonical.searchKey(), score, destination = canonical))
                    }
                }
                item.destination != null -> {
                    pushTop(CatalogTopResult(item.destination.searchKey(), score, destination = item.destination))
                }
            }
        }
    } else {
        page.nativeTopDestination?.let { dest ->
            when (dest) {
                is CatalogDestination.Artist -> {
                    if (dest.artist.provider == CatalogProvider.YOUTUBE_MUSIC && dest.artist.verified &&
                        CanonicalArtistIdentity.isVerifiedBrowseId(dest.artist.id)
                    ) {
                        val canonical = CatalogDestination.Artist(CanonicalArtistIdentity.canonicalize(dest.artist))
                        pushTop(CatalogTopResult(canonical.searchKey(), 100, destination = canonical))
                    }
                }
                else -> pushTop(CatalogTopResult(dest.searchKey(), 100, destination = dest))
            }
        }
        page.nativeTopTrack?.let { track ->
            val resolved = byTrackKey[track.searchKey()] ?: track
            pushTop(CatalogTopResult(resolved.searchKey(), 99, track = resolved))
        }
        page.tracks.forEachIndexed { index, track ->
            pushTop(CatalogTopResult(track.searchKey(), (98 - index).coerceAtLeast(1), track = track))
        }
    }

    val top = topList.toList()
    val topKeys = top.mapTo(mutableSetOf()) { it.key }
    val topTracks = top.mapNotNull { it.track }
    val songs = page.tracks.asSequence()
        .filterNot { candidate ->
            candidate.searchKey() in topKeys || topTracks.any { topTrack ->
                com.example.search.SearchTrackVersions.isSameRecording(
                    topTrack,
                    candidate,
                    page.searchVideoIds,
                    page.catalogueSongIds
                )
            }
        }
        .take(10 - topTracks.size)
        .toList()
    val albums = page.albums.filterNot { CatalogDestination.Album(it).searchKey() in topKeys }.take(5)
    val playlists = page.playlists.filterNot { CatalogDestination.Playlist(it).searchKey() in topKeys }.take(5)

    // Derive All's Artists section exclusively from the original verified artist credits of Top Results,
    // deduplicated by reconciled canonical browse ID in order of relevance (no fallback, no artificial cap).
    val portraitsById = CanonicalArtistIdentity.consolidateArtists(page.artists)
        .associateBy { CanonicalArtistIdentity.canonicalBrowseId(it.id) }
    val derivedArtists = LinkedHashMap<String, CatalogArtist>()
    fun addDerivedArtist(raw: CatalogArtist) {
        if (raw.provider != CatalogProvider.YOUTUBE_MUSIC || !raw.verified ||
            !CanonicalArtistIdentity.isVerifiedBrowseId(raw.id)) return
        val canonical = CanonicalArtistIdentity.canonicalize(raw)
        val portrait = canonical.image.ifBlank { portraitsById[canonical.id]?.image.orEmpty() }
        val enriched = if (portrait != canonical.image) canonical.copy(image = portrait) else canonical
        val existing = derivedArtists[enriched.id]
        if (existing == null) derivedArtists[enriched.id] = enriched
        else if (existing.image.isBlank() && enriched.image.isNotBlank()) {
            derivedArtists[enriched.id] = existing.copy(image = enriched.image)
        }
    }
    top.forEach { item ->
        when (val dest = item.destination) {
            is CatalogDestination.Artist -> addDerivedArtist(dest.artist)
            is CatalogDestination.Album -> dest.album.artists.forEach(::addDerivedArtist)
            else -> Unit
        }
        item.track?.let { track ->
            val credits = track.artistCredits.ifEmpty { CanonicalArtistIdentity.creditsForTrack(track.id) }
            credits.forEach { credit ->
                if (credit.verified && CanonicalArtistIdentity.isVerifiedBrowseId(credit.browseId)) {
                    val canonicalCreditId = CanonicalArtistIdentity.canonicalBrowseId(credit.browseId)
                    val known = portraitsById[canonicalCreditId]
                    addDerivedArtist(
                        CatalogArtist(
                            id = canonicalCreditId,
                            name = known?.name?.ifBlank { credit.name } ?: credit.name,
                            aliases = known?.aliases.orEmpty(),
                            image = known?.image.orEmpty(),
                            provider = CatalogProvider.YOUTUBE_MUSIC,
                            verified = true,
                            sourceTrackId = track.id
                        )
                    )
                }
            }
        }
    }
    val artists = CanonicalArtistIdentity.consolidateArtists(derivedArtists.values.toList())

    return copy(page = page.copy(nextPage = null), display = CatalogSearchDisplay(top, songs, albums, artists, playlists))
}

data class CatalogDetailState(
    val destination: CatalogDestination,
    val tracks: List<MusicTrack> = emptyList(),
    val nextPage: Int? = null,
    val pending: List<MusicTrack> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val warning: String? = null,
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
    val initialized: Boolean = false,
    val artistContinuation: ArtistCatalogContinuation? = null,
    val browseContinuation: CatalogBrowseContinuation? = null,
    internal val requestId: Int = 0,
    val playlistContent: com.example.data.local.PlaylistWithTracks? = null,
    val artistProfile: com.example.data.repository.CatalogArtistProfile? = null,
    val genreAlbums: List<CatalogAlbum> = emptyList(),
    val genrePlaylists: List<CatalogPlaylist> = emptyList()
)

private fun CatalogDetailState.withTracks(tracks: List<MusicTrack>, pending: List<MusicTrack> = this.pending): CatalogDetailState {
    val playlist = (destination as? CatalogDestination.Playlist)?.playlist
    val content = playlist?.let {
        com.example.data.local.PlaylistWithTracks(
            com.example.data.local.PlaylistEntity(
                playlistId = it.id.toLongOrNull() ?: 0,
                title = it.title,
                coverUrl = it.image
            ),
            tracks.map { track -> com.example.data.local.TrackEntity.fromMusicTrack(track) }
        ).also { it.musicTracks }
    }
    return copy(tracks = tracks, pending = pending, playlistContent = content)
}

/** Preserve catalog ordering/first metadata, without deduplicating a large playlist on Main. */
internal suspend fun CatalogDetailState.preparePlaybackQueue(fallback: MusicTrack, shuffle: Boolean = false): List<MusicTrack> =
    withContext(AppDispatchers.CpuBounded) {
        (tracks + pending).distinctBy { it.id }.ifEmpty { listOf(fallback) }.let { if (shuffle) it.shuffled() else it }
    }

/** Each loader captures its cursor; retries cannot consume the next provider page. */
internal fun collectionPlaybackPages(
    page: Int,
    cursor: CatalogBrowseContinuation?,
    load: suspend (Int, CatalogBrowseContinuation?) -> CatalogPage
): com.example.playback.CollectionPlaybackContinuation =
    com.example.playback.CollectionPlaybackContinuation(
        page,
        continueWith = { result ->
            result.nextPage?.takeIf { it > page }?.let {
                collectionPlaybackPages(it, result.browseContinuation, load)
            }
        },
        fetch = { requestedPage -> load(requestedPage, cursor) }
    )

/** Owned by PlayerViewModel's scope; browsing never changes playback state. */
class CatalogBrowserState(
    private val repository: CatalogRepository,
    private val scope: CoroutineScope,
    initialQuality: AudioQuality = AudioQuality.ULTRA_HD_320,
    private val archiveSearch: (suspend (String, Int, com.example.playback.PlaybackSourcePolicy, List<MusicTrack>) ->
        com.example.data.remote.InternetArchiveApiService.LosslessSearchPage)? = null,
    private val addonSearch: (suspend (String, com.example.playback.PlaybackSourcePolicy) -> List<MusicTrack>)? = null,
    private val catalogSearch: (suspend (String, String, AudioQuality, suspend (CatalogPage) -> Unit) -> CatalogPage)? = null,
    preparationDispatcher: CoroutineDispatcher = AppDispatchers.CpuBounded,
    internal val smartCache: SmartSearchCache = SmartSearchCache(),
    internal val suggestionService: SearchSuggestionService = SearchSuggestionService(),
    private val personalizationProvider: () -> SearchPersonalizationProfile = { SearchPersonalizationProfile.EMPTY },
    private val regionProvider: () -> String = { "US" },
    private val languageProvider: () -> String = { AppLanguage.catalogTag },
    private val accountIdentityProvider: () -> String = {
        YouTubeAudioStreamService.accountIdentity(YouTubeAudioStreamService.discoveryAccountSession())
    },
    private val allowAccountSearch: () -> Boolean = { true },
    private val recentEntriesProvider: () -> List<RecentSearchEntry> = { emptyList() },
    private val appContext: Context? = null,
    private val isPlaybackBuffering: () -> Boolean = { false },
    observeAccountChanges: Boolean = true,
    private val allowSupplementalDiscovery: Boolean = true,
    private val addonSearchOutcome: (suspend (String, com.example.playback.PlaybackSourcePolicy) ->
        com.example.data.remote.StreamingAddons.AddonSearchOutcome)? = null,
    private val addonSelectiveSearchOutcome: (suspend (String, com.example.playback.PlaybackSourcePolicy, Set<String>?) ->
        com.example.data.remote.StreamingAddons.AddonSearchOutcome)? = null,
    private val deferredArtistRecoverer: (suspend (List<MusicTrack>, Set<String>, Int) ->
        com.example.data.remote.YouTubeMusicApiService.DeferredRecoveryBatch)? = null
) {
    // CPU preparation shares the process budget; generation checks and atomic state
    // updates protect publication. UI control stays on the caller's application scope.
    private val dataScope = scope + preparationDispatcher
    @Volatile private var typingGeneration = 0
    @Volatile private var audioQuality = initialQuality
    private val _search = MutableStateFlow(CatalogSearchState())
    val search = _search.asStateFlow()
    private val _detail = MutableStateFlow<CatalogDetailState?>(null)
    val detail = _detail.asStateFlow()
    private var searchJob: Job? = null
    private var paginationJob: Job? = null
    private var artworkJob: Job? = null
    private var deferredArtistRecoveryJob: Job? = null
    @Volatile private var deferredRecoveryGeneration = 0
    @Volatile private var deferredRecoveryRescan = false
    private val attemptedUnknownArtistIds = HashSet<String>()
    private var emptySearchPages = 0
    @Volatile private var searchActive = true
    private var prefixPreviewJob: Job? = null
    private var suggestionJob: Job? = null
    private var liveMediaJob: Job? = null
    private var archiveSearchJob: Job? = null
    private var archivePaginationJob: Job? = null
    private var addonSearchJob: Job? = null
    @Volatile private var addonConfigurationKey = ""
    private var addonRequestKey: String? = null
    private val addonServerOutcomes = LinkedHashMap<String, com.example.data.remote.StreamingAddons.AddonServerOutcome>()
    private var addonRetryTargetIds: Set<String>? = null
    private var addonAttemptNonce = 0L
    @Volatile private var addonCandidates = emptyList<MusicTrack>()
    @Volatile private var sourcePolicy = com.example.playback.PlaybackSourcePolicy(
        com.example.playback.AudioQualityCeiling.entries.first { it.audioQuality == initialQuality }
    )
    @Volatile private var policyRevision = 0L
    @Volatile private var candidateRevision = 0L
    @Volatile private var catalogCandidates = emptyList<MusicTrack>()
    @Volatile private var archiveCandidates = emptyList<MusicTrack>()
    @Volatile private var archiveNext: Int? = 1
    private var archiveStarted = false
    private var archiveTriedAnchors = false
    @Volatile private var catalogNext: Int? = null
    private val searchPublicationLock = Any()
    private data class RequestContext(
        val key: SearchContextKey, val session: SearchDiscoverySession, val standardEnabled: Boolean
    )

    @Volatile private var activeRequest: RequestContext? = null
    @Volatile private var observedAccount = YouTubeAudioStreamService.discoveryAccountChanges.value
    @Volatile private var observedAccountId = accountIdentityProvider()
    @Volatile private var rejectedAccountId: String? = null

    init {
        if (observeAccountChanges) {
            scope.launch {
                YouTubeAudioStreamService.discoveryAccountChanges.collect { snapshot ->
                    synchronized(searchPublicationLock) {
                        if (snapshot == observedAccount) return@collect
                        observedAccount = snapshot
                        observedAccountId = accountIdentityProvider()
                        rejectedAccountId = null
                        smartCache.invalidateAuthenticated()
                        restartContext()
                    }
                }
            }
        }
        if (appContext != null) {
            scope.launch { AppLanguage.changes.collect { refreshSearchLocale() } }
        }
    }

    fun refreshSearchLocale() {
        val state = _search.value
        if (state.query.isBlank()) return
        val old = activeRequest?.key ?: return
        val key = cacheKeyFor(state.query, state.type, state.isTypingPreview)
        if (old.region != key.region || old.language != key.language) restartContext()
    }

    private fun restartContext() {
        val state = _search.value
        if (state.query.isBlank()) return
        if (state.isTypingPreview) startTypingPipeline(state.query, state.type)
        else startCommittedSearch(state.query, state.type, forceRefresh = false)
    }

    fun setSearchActive(active: Boolean) {
        if (searchActive == active) return
        searchActive = active
        if (!active) {
            paginationJob?.cancel()
            archivePaginationJob?.cancel()
            artworkJob?.cancel()
            deferredArtistRecoveryJob?.cancel()
            prefixPreviewJob?.cancel()
            suggestionJob?.cancel()
            liveMediaJob?.cancel()
            _search.update { it.copy(loadingMore = false) }
        } else {
            val state = _search.value
            if (state.isTypingPreview && state.suggestionsLoading) startTypingPipeline(state.query, state.type)
        }
    }

    private fun expireSearchAccount(context: RequestContext, generation: Int) {
        synchronized(searchPublicationLock) {
            if (!isCurrent(generation, context) || context.key.accountIdentity == "anonymous") return
            rejectedAccountId = context.key.accountIdentity
            smartCache.invalidateAccount(context.key.accountIdentity)
            restartContext()
        }
    }

    private fun isCurrent(generation: Int, context: RequestContext? = activeRequest): Boolean =
        searchGeneration == generation && _search.value.requestId == generation && activeRequest === context &&
            (context == null || context.key.accountIdentity == "anonymous" ||
                YouTubeAudioStreamService.discoveryAccountChanges.value == observedAccount)

    private var addonSettings = com.example.data.local.PlaybackIntegrationSettings()

    private fun addonEligible(track: MusicTrack, policy: com.example.playback.PlaybackSourcePolicy): Boolean =
        addonSettings.sourceList(policy.ceiling).any { source ->
            source.enabled && source.available(policy.ceiling) &&
                com.example.data.remote.StreamingAddons.ownsTrack(source, track.id)
        }

    private fun archiveTrack(track: MusicTrack) = com.example.data.remote.AudioRoutingService.isArchiveResult(track)

    // Normal online search discovery is strictly YouTube Music catalogue-only (no JioSaavn fallback).
    private fun standardDiscoveryEnabled(@Suppress("UNUSED_PARAMETER") policy: com.example.playback.PlaybackSourcePolicy): Boolean =
        false

    private fun eligible(track: MusicTrack, policy: com.example.playback.PlaybackSourcePolicy): Boolean =
        if (track.id.startsWith("addon_")) addonEligible(track, policy)
        else if (archiveTrack(track)) archiveSearch != null && policy.allowsArchive
        else if (track.id.startsWith("online_") && track.source.equals("JIOSAAVN", true)) standardDiscoveryEnabled(policy)
        else true

    private fun effectiveAccountIdentity(): String =
        observedAccountId.takeIf { allowAccountSearch() && it != rejectedAccountId }?.ifBlank { "anonymous" } ?: "anonymous"

    private fun currentConfigKey(): String =
        "${sourcePolicy.key}|${standardDiscoveryEnabled(sourcePolicy)}|$addonConfigurationKey"

    private fun cacheKeyFor(query: String, type: String, anonymous: Boolean = false): SearchContextKey = SearchContextKey.of(
        query = query,
        category = type,
        language = languageProvider(),
        region = regionProvider(),
        accountIdentity = if (anonymous) "anonymous" else effectiveAccountIdentity(),
        configKey = currentConfigKey()
    )

    fun setStreamingAddon(settings: com.example.data.local.PlaybackIntegrationSettings) {
        synchronized(searchPublicationLock) { applyStreamingAddon(settings) }
    }

    private fun applyStreamingAddon(settings: com.example.data.local.PlaybackIntegrationSettings) {
        addonSettings = settings
        if (!allowSupplementalDiscovery) return
        val key = settings.sourceList(sourcePolicy.ceiling).filter {
            it.kind == com.example.playback.PlaybackSourceKind.ADDON && it.enabled && it.available(sourcePolicy.ceiling)
        }.joinToString(",") { it.id }
        val previousConfig = currentConfigKey()
        synchronized(searchPublicationLock) {
            if (addonConfigurationKey == key) return
            addonConfigurationKey = key
            addonSearchJob?.cancel()
            addonRequestKey = null
            addonServerOutcomes.clear()
            addonRetryTargetIds = null
            addonAttemptNonce++
            addonCandidates = emptyList()
            candidateRevision++
        }
        smartCache.invalidateConfig(previousConfig)
        if (configurationChanged()) return
        _search.update { state ->
            state.copy(
                addonLoading = false,
                addonError = null,
                addonStatus = if (key.isBlank()) OptionalProviderStatus.DISABLED else OptionalProviderStatus.SKIPPED,
                page = state.page.copy(tracks = state.page.tracks.filter { !it.id.startsWith("addon_") || addonEligible(it, sourcePolicy) }),
                display = state.display.copy(
                    songs = state.display.songs.filter { !it.id.startsWith("addon_") || addonEligible(it, sourcePolicy) },
                    top = state.display.top.filter { row ->
                        row.track?.let { !it.id.startsWith("addon_") || addonEligible(it, sourcePolicy) } != false
                    }
                )
            )
        }
        val generation = _search.value.requestId
        dataScope.launch { publishEligibleSearch(generation = generation) }
        enrichSearch(generation, loadArchivePage = false)
    }

    fun setSourcePolicy(policy: com.example.playback.PlaybackSourcePolicy) {
        // Playback-only format and track requests do not change discovery availability.
        synchronized(searchPublicationLock) {
            setCatalogPolicy(policy.copy(dolbyAtmos = false, returnToYouTube = false,
                requestRevision = 0L, requestTrackId = ""))
        }
    }

    private fun setCatalogPolicy(policy: com.example.playback.PlaybackSourcePolicy) {
        audioQuality = policy.ceiling.audioQuality
        val unchanged = sourcePolicy.key == policy.key &&
            standardDiscoveryEnabled(sourcePolicy) == standardDiscoveryEnabled(policy)
        if (unchanged) return
        val previousConfig = currentConfigKey()
        synchronized(searchPublicationLock) {
            sourcePolicy = policy
            policyRevision++
            candidateRevision++
            archiveSearchJob?.cancel()
            archiveSearchJob = null
            archivePaginationJob?.cancel()
            archiveStarted = archiveCandidates.isNotEmpty()
            if (!archiveStarted && archiveNext == null) archiveNext = 1
            archiveTriedAnchors = false
            addonSearchJob?.cancel()
            addonRequestKey = null
            addonServerOutcomes.clear()
            addonRetryTargetIds = null
            addonAttemptNonce++
        }
        smartCache.invalidateConfig(previousConfig)
        setStreamingAddon(addonSettings)
        if (configurationChanged()) return
        _search.update { state ->
            val trackBearing = SearchCategories.isTrackBearing(state.type)
            val page = state.page.copy(
                tracks = state.page.tracks.filter { eligible(it, policy) },
                albums = state.page.albums.filterNot { !policy.allowsArchive && it.id.startsWith("ia_") },
                artists = state.page.artists.filterNot { !policy.allowsArchive && it.id.startsWith("ia_") },
                playlists = state.page.playlists.filterNot { !policy.allowsArchive && it.id.startsWith("ia_") },
                nextPage = when {
                    state.type == SearchCategories.ALL -> null
                    trackBearing -> catalogNext ?: archiveNext.takeIf { archiveSearch != null && policy.allowsArchive }
                    else -> state.page.nextPage
                }
            )
            state.copy(
                page = page,
                sourcePolicyKey = policy.key,
                loadingMore = false,
                archiveLoading = false,
                archiveStatus = when {
                    !allowSupplementalDiscovery || !trackBearing -> OptionalProviderStatus.SKIPPED
                    archiveSearch == null || !policy.allowsArchive -> OptionalProviderStatus.DISABLED
                    archiveCandidates.isNotEmpty() -> OptionalProviderStatus.SUCCESS
                    else -> OptionalProviderStatus.SKIPPED
                },
                archiveMessage = if (policy.allowsArchive) null else archiveBlockedMessage(state.query, policy),
                archiveNextPage = archiveNext.takeIf { policy.allowsArchive && archiveCandidates.isNotEmpty() },
                display = state.display.copy(
                    top = state.display.top.filter { result ->
                        result.track?.let { eligible(it, policy) }
                            ?: !(!policy.allowsArchive && result.key.substringAfter(':').startsWith("ia_"))
                    },
                    songs = state.display.songs.filter { eligible(it, policy) },
                    albums = state.display.albums.filterNot { !policy.allowsArchive && it.id.startsWith("ia_") },
                    artists = state.display.artists.filterNot { !policy.allowsArchive && it.id.startsWith("ia_") },
                    playlists = state.display.playlists.filterNot { !policy.allowsArchive && it.id.startsWith("ia_") }
                )
            )
        }
        val generation = _search.value.requestId
        dataScope.launch { publishEligibleSearch(generation = generation) }
        enrichSearch(generation, loadArchivePage = archiveCandidates.isEmpty())
    }

    private fun configurationChanged(): Boolean {
        val state = _search.value
        val request = activeRequest ?: return false
        val key = cacheKeyFor(state.query, state.type, state.isTypingPreview)
        if (request.key == key) return false
        val standardEnabled = standardDiscoveryEnabled(sourcePolicy)
        if (state.isTypingPreview || state.loading || standardEnabled != request.standardEnabled) {
            restartContext()
            return true
        }
        // Core catalogue continuations are unaffected by Archive/add-on eligibility.
        // Optional provider jobs are invalidated separately, and an active page is cancelled.
        paginationJob?.cancel()
        _search.update { it.copy(loadingMore = false) }
        activeRequest = request.copy(key = key)
        return false
    }

    private suspend fun publishEligibleSearch(
        page: CatalogPage? = null,
        loading: Boolean? = null,
        loadingMore: Boolean? = null,
        generation: Int = _search.value.requestId,
        isCachedResult: Boolean? = null
    ) {
        while (isCurrent(generation)) {
            currentCoroutineContext().ensureActive()
            val state = _search.value
            if (state.isTypingPreview || !SearchCategories.isTrackBearing(state.type)) return
            val version = candidateRevision
            val revision = policyRevision
            val policy = sourcePolicy
            val archive = archiveCandidates.filter { eligible(it, policy) }
            val archiveLink = ArchiveFileKey.itemLink(state.query) != null
            val catalog = catalogCandidates.filter { !archiveTrack(it) && eligible(it, policy) }
            val versionsOnly = state.type == SearchCategories.VERSIONS
            val effectivePage = page ?: state.page
            val supplements = archive.takeUnless { archiveLink }.orEmpty() +
                addonCandidates.filter { eligible(it, policy) }
            val available = (catalog + supplements).associateBy(MusicTrack::searchKey)
            val settlingCatalog = !state.initialCompleted && page != null
            val retained = if (settlingCatalog) {
                // A progressive native response may refine native results. Keep recordings
                // already admitted from supplemental providers when they arrive first.
                val publishedSupplements = state.page.tracks.mapNotNull { row ->
                    if (archiveTrack(row) || row.id.startsWith("addon_")) {
                        available[row.searchKey()]?.let { TrackMetadataMerger.merge(row, it) }
                    } else null
                }
                val accepted = com.example.search.SearchTrackVersions.appendUniqueTracks(
                    publishedSupplements, catalog, effectivePage.searchVideoIds, effectivePage.catalogueSongIds
                )
                accepted + publishedSupplements
            } else {
                state.page.tracks.mapNotNull { row ->
                    available[row.searchKey()]?.let { TrackMetadataMerger.merge(row, it) }
                }
            }
            val ordered = retained + com.example.search.SearchTrackVersions.appendUniqueTracks(
                retained, available.values.toList(), effectivePage.searchVideoIds, effectivePage.catalogueSongIds
            ) + archive.takeIf { archiveLink }.orEmpty()
            val prepared = state.withPage(
                effectivePage.copy(
                    tracks = liked(ordered),
                    nextPage = if (state.type == SearchCategories.ALL) null
                    else catalogNext ?: archiveNext.takeIf { archiveSearch != null && policy.allowsArchive && !versionsOnly }
                ),
                keepTop = !settlingCatalog && (state.display.top.isNotEmpty() || state.page.tracks.isNotEmpty() ||
                    state.page.artists.isNotEmpty() || state.page.albums.isNotEmpty() || state.page.playlists.isNotEmpty())
            ).copy(
                sourcePolicyKey = policy.key,
                loading = loading ?: state.loading,
                loadingMore = loadingMore ?: state.loadingMore,
                isCachedResult = isCachedResult ?: state.isCachedResult,
                initialCompleted = state.initialCompleted || loading == false,
                archiveOwnsContinuation = state.type == SearchCategories.TRACKS && catalogNext == null &&
                    archiveSearch != null && policy.allowsArchive
            )
            val published = synchronized(searchPublicationLock) {
                if (!isCurrent(generation)) return
                candidateRevision == version && policyRevision == revision &&
                    sourcePolicy.key == policy.key && _search.compareAndSet(state, prepared)
            }
            if (published) return
            yield()
        }
    }

    private fun rankSupplement(query: String, tracks: List<MusicTrack>): List<MusicTrack> =
        com.example.data.remote.AudioRoutingService.rankDiscoveryTracks(
            query, tracks, includeArchive = true, personalization = personalizationProvider(),
            nativePositions = emptyMap()
        )

    private fun archiveBlockedMessage(query: String, policy: com.example.playback.PlaybackSourcePolicy): String? {
        if (archiveSearch == null || ArchiveFileKey.itemLink(query) == null) return null
        return when {
            !policy.online -> "Internet Archive needs an internet connection."
            !policy.maximum -> "Internet Archive requires Maximum/Lossless on the active network."
            else -> "Internet Archive is disabled in Playback Sources."
        }
    }

    private fun enrichSearch(generation: Int, loadArchivePage: Boolean = true, moreArchive: Boolean = false) {
        synchronized(searchPublicationLock) { enrichSearchLocked(generation, loadArchivePage, moreArchive) }
    }

    private fun enrichSearchLocked(generation: Int, loadArchivePage: Boolean, moreArchive: Boolean) {
        val state = _search.value
        if (!isCurrent(generation) || typingGeneration == generation || state.query.isBlank()) return
        if (!allowSupplementalDiscovery || state.type !in setOf(SearchCategories.ALL, SearchCategories.TRACKS)) {
            _search.update {
                if (it.requestId != generation) it else it.copy(
                    addonStatus = OptionalProviderStatus.SKIPPED,
                    addonLoading = false,
                    addonError = null,
                    archiveStatus = OptionalProviderStatus.SKIPPED,
                    archiveLoading = false
                )
            }
            return
        }
        val policy = sourcePolicy
        val revision = policyRevision
        fun current() = isCurrent(generation) && policyRevision == revision && sourcePolicy.key == policy.key &&
            (!moreArchive || searchActive)
        val hasAddonProvider = addonSelectiveSearchOutcome != null || addonSearchOutcome != null || addonSearch != null
        val addonBaseKey = "$generation|${policy.key}|$addonConfigurationKey"
        if (!hasAddonProvider || addonConfigurationKey.isBlank() || !policy.online) {
            _search.update {
                if (!current()) it else it.copy(
                    addonLoading = false,
                    addonStatus = OptionalProviderStatus.DISABLED,
                    addonError = null
                )
            }
        } else if (addonRequestKey != addonBaseKey) {
            addonSearchJob?.cancel()
            addonRequestKey = addonBaseKey
            val attemptId = ++addonAttemptNonce
            val targetIds = addonRetryTargetIds
            addonRetryTargetIds = null
            _search.update {
                if (current()) it.copy(
                    addonLoading = true,
                    addonStatus = OptionalProviderStatus.LOADING,
                    addonError = null
                ) else it
            }
            addonSearchJob = dataScope.launch(start = CoroutineStart.LAZY) {
                var finalStatus = OptionalProviderStatus.FAILED
                var finalError: String? = "Streaming add-on search failed. Tap to retry."
                fun isCurrentAttempt() =
                    current() && addonRequestKey == addonBaseKey && addonAttemptNonce == attemptId
                try {
                    val outcome = withContext(AppDispatchers.Io) {
                        when {
                            addonSelectiveSearchOutcome != null ->
                                addonSelectiveSearchOutcome.invoke(state.query, policy, targetIds)
                            addonSearchOutcome != null ->
                                addonSearchOutcome.invoke(state.query, policy)
                            else -> {
                                val tracks = addonSearch!!.invoke(state.query, policy)
                                com.example.data.remote.StreamingAddons.AddonSearchOutcome(
                                    tracks = tracks,
                                    eligibleCount = 1,
                                    succeededCount = 1,
                                    failedCount = 0
                                )
                            }
                        }
                    }
                    ensureActive()
                    val orderedConfiguredIds = addonSettings.sourceList(policy.ceiling)
                        .filter {
                            it.kind == com.example.playback.PlaybackSourceKind.ADDON &&
                                it.enabled && it.available(policy.ceiling)
                        }
                        .map { it.id }
                    val granularCombined: Pair<List<MusicTrack>, List<com.example.data.remote.StreamingAddons.AddonServerOutcome>>? =
                        synchronized(searchPublicationLock) {
                            if (!isCurrentAttempt()) return@launch
                            if (outcome.serverOutcomes.isNotEmpty()) {
                                if (targetIds == null) addonServerOutcomes.clear()
                                outcome.serverOutcomes.values.forEach { serverOutcome ->
                                    if (targetIds == null || serverOutcome.sourceId in targetIds) {
                                        addonServerOutcomes[serverOutcome.sourceId] = serverOutcome
                                    }
                                }
                                val orderedOutcomes = buildList {
                                    val seen = HashSet<String>()
                                    orderedConfiguredIds.forEach { id ->
                                        addonServerOutcomes[id]?.let {
                                            if (seen.add(id)) add(it)
                                        }
                                    }
                                    addonServerOutcomes.values.forEach {
                                        if (seen.add(it.sourceId)) add(it)
                                    }
                                }
                                orderedOutcomes.flatMap { it.tracks } to orderedOutcomes
                            } else {
                                null
                            }
                        }
                    if (granularCombined != null) {
                        val (rawTracks, serverList) = granularCombined
                        val ranked = rankSupplement(state.query, rawTracks.filter { eligible(it, policy) })
                        ensureActive()
                        val eligibleCount = serverList.size
                        val failedOutcomes = serverList.filter {
                            it.status == com.example.data.remote.StreamingAddons.AddonServerStatus.FAILED ||
                                it.status == com.example.data.remote.StreamingAddons.AddonServerStatus.TIMED_OUT
                        }
                        val failedCount = failedOutcomes.size
                        val succeededCount = eligibleCount - failedCount
                        val timedOut = failedOutcomes.any {
                            it.status == com.example.data.remote.StreamingAddons.AddonServerStatus.TIMED_OUT
                        }
                        if (ranked.isNotEmpty() || succeededCount > 0) {
                            synchronized(searchPublicationLock) {
                                if (!isCurrentAttempt()) return@launch
                                addonCandidates = ranked
                                candidateRevision++
                            }
                            if (ranked.isNotEmpty()) {
                                publishEligibleSearch(generation = generation)
                            }
                        }
                        when {
                            eligibleCount == 0 -> {
                                finalStatus = OptionalProviderStatus.DISABLED
                                finalError = null
                            }
                            succeededCount == 0 -> {
                                finalStatus = OptionalProviderStatus.FAILED
                                finalError = if (timedOut) {
                                    "Streaming add-on timed out. Tap to retry."
                                } else {
                                    "Streaming add-on search failed. Tap to retry."
                                }
                            }
                            failedCount > 0 -> {
                                finalStatus = OptionalProviderStatus.FAILED
                                finalError = "Some streaming add-on servers failed. Tap to retry."
                            }
                            ranked.isNotEmpty() -> {
                                finalStatus = OptionalProviderStatus.SUCCESS
                                finalError = null
                            }
                            else -> {
                                finalStatus = OptionalProviderStatus.EMPTY
                                finalError = null
                            }
                        }
                    } else {
                        val ranked = rankSupplement(state.query, outcome.tracks.filter { eligible(it, policy) })
                        ensureActive()
                        if (ranked.isNotEmpty() || (!outcome.allFailed && outcome.eligibleCount > 0)) {
                            synchronized(searchPublicationLock) {
                                if (!isCurrentAttempt()) return@launch
                                addonCandidates = ranked
                                candidateRevision++
                            }
                            if (ranked.isNotEmpty()) {
                                publishEligibleSearch(generation = generation)
                            }
                        }
                        when {
                            outcome.eligibleCount == 0 -> {
                                finalStatus = OptionalProviderStatus.DISABLED
                                finalError = null
                            }
                            outcome.allFailed -> {
                                finalStatus = OptionalProviderStatus.FAILED
                                finalError = if (outcome.timedOut) {
                                    "Streaming add-on timed out. Tap to retry."
                                } else {
                                    "Streaming add-on search failed. Tap to retry."
                                }
                            }
                            outcome.partialFailure -> {
                                finalStatus = OptionalProviderStatus.FAILED
                                finalError = "Some streaming add-on servers failed. Tap to retry."
                            }
                            ranked.isNotEmpty() -> {
                                finalStatus = OptionalProviderStatus.SUCCESS
                                finalError = null
                            }
                            else -> {
                                finalStatus = OptionalProviderStatus.EMPTY
                                finalError = null
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: TimeoutCancellationException) {
                    val hasOtherSuccess = synchronized(searchPublicationLock) {
                        if (isCurrentAttempt() && targetIds != null) {
                            targetIds.forEach { id ->
                                addonServerOutcomes[id] = com.example.data.remote.StreamingAddons.AddonServerOutcome(
                                    sourceId = id,
                                    status = com.example.data.remote.StreamingAddons.AddonServerStatus.TIMED_OUT
                                )
                            }
                            addonServerOutcomes.values.any {
                                it.status == com.example.data.remote.StreamingAddons.AddonServerStatus.SUCCESS ||
                                    it.status == com.example.data.remote.StreamingAddons.AddonServerStatus.EMPTY
                            }
                        } else false
                    }
                    finalStatus = OptionalProviderStatus.FAILED
                    finalError = if (hasOtherSuccess) {
                        "Some streaming add-on servers failed. Tap to retry."
                    } else {
                        "Streaming add-on timed out. Tap to retry."
                    }
                } catch (_: Exception) {
                    val hasOtherSuccess = synchronized(searchPublicationLock) {
                        if (isCurrentAttempt() && targetIds != null) {
                            targetIds.forEach { id ->
                                addonServerOutcomes[id] = com.example.data.remote.StreamingAddons.AddonServerOutcome(
                                    sourceId = id,
                                    status = com.example.data.remote.StreamingAddons.AddonServerStatus.FAILED
                                )
                            }
                            addonServerOutcomes.values.any {
                                it.status == com.example.data.remote.StreamingAddons.AddonServerStatus.SUCCESS ||
                                    it.status == com.example.data.remote.StreamingAddons.AddonServerStatus.EMPTY
                            }
                        } else false
                    }
                    finalStatus = OptionalProviderStatus.FAILED
                    finalError = if (hasOtherSuccess) {
                        "Some streaming add-on servers failed. Tap to retry."
                    } else {
                        "Streaming add-on search failed. Tap to retry."
                    }
                } finally {
                    _search.update {
                        if (isCurrentAttempt()) {
                            it.copy(
                                addonLoading = false,
                                addonStatus = finalStatus,
                                addonError = finalError
                            )
                        } else it
                    }
                }
            }
            addonSearchJob?.start()
        }
        if (archiveSearch == null) {
            _search.update {
                if (!current()) it else it.copy(
                    archiveLoading = false,
                    archiveStatus = OptionalProviderStatus.DISABLED
                )
            }
            return
        }
        if (!policy.allowsArchive) {
            val message = archiveBlockedMessage(state.query, policy)
            _search.update {
                if (current()) it.copy(
                    archiveLoading = false,
                    archiveStatus = OptionalProviderStatus.DISABLED,
                    archiveMessage = message ?: it.archiveMessage
                ) else it
            }
            return
        }
        if (!loadArchivePage) return
        val anchors = catalogCandidates.take(2).filter {
            CatalogNames.score(state.query, it.title, listOf(it.artist, it.album)) >= 55
        }
        val withAnchors = !moreArchive && archiveStarted && !archiveTriedAnchors &&
            archiveCandidates.isEmpty() && anchors.isNotEmpty() && ArchiveFileKey.itemLink(state.query) == null
        if (archiveSearchJob?.isActive == true || archiveStarted && !moreArchive && !withAnchors) return
        val requestedPage = if (withAnchors) 1 else archiveNext ?: return
        archiveStarted = true
        if (anchors.isNotEmpty()) archiveTriedAnchors = true
        _search.update {
            if (current()) it.copy(
                archiveLoading = true,
                archiveStatus = OptionalProviderStatus.LOADING,
                archiveMessage = null
            ) else it
        }
        archiveSearchJob = dataScope.launch(start = CoroutineStart.LAZY) {
            try {
                val page = try {
                    withTimeoutOrNull(45_000L) { archiveSearch.invoke(state.query.trim(), requestedPage, policy, anchors) }
                        ?: com.example.data.remote.InternetArchiveApiService.LosslessSearchPage(
                            isSuccessful = false, failure = Reason.NETWORK_TIMEOUT, exhaustive = false
                        )
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    com.example.data.remote.InternetArchiveApiService.LosslessSearchPage(
                        isSuccessful = false, failure = Reason.METADATA_INCOMPLETE, exhaustive = false
                    )
                }
                val existing = archiveCandidates
                val accepted = if (ArchiveFileKey.itemLink(state.query) != null) {
                    (existing + page.tracks).distinctBy(MusicTrack::searchKey)
                } else {
                    val ranked = rankSupplement(state.query, page.tracks)
                    existing + SearchRanking.appendUniqueTracks(existing, ranked)
                }
                ensureActive()
                synchronized(searchPublicationLock) {
                    if (!current()) return@launch
                    archiveCandidates = accepted
                    archiveNext = if (page.isSuccessful) page.nextPage?.takeIf { it > requestedPage } else requestedPage
                    candidateRevision++
                    val message = when {
                        page.failure == Reason.NETWORK_TIMEOUT -> "Internet Archive timed out."
                        page.failure == Reason.UNAUTHORIZED && archiveCandidates.isEmpty() ->
                            "Internet Archive found no accessible files."
                        !page.isSuccessful -> "Internet Archive could only check part of the results."
                        archiveCandidates.isEmpty() && archiveNext == null -> "No eligible Internet Archive files found."
                        else -> null
                    }
                    val status = when {
                        !page.isSuccessful -> OptionalProviderStatus.FAILED
                        archiveCandidates.isNotEmpty() -> OptionalProviderStatus.SUCCESS
                        else -> OptionalProviderStatus.EMPTY
                    }
                    _search.update {
                        if (current()) it.copy(
                            archiveMessage = message,
                            archiveNextPage = archiveNext,
                            archiveStatus = status
                        ) else it
                    }
                }
                publishEligibleSearch(generation = generation)
            } finally {
                val owner = currentCoroutineContext()[Job]
                synchronized(searchPublicationLock) {
                    if (current() && archiveSearchJob === owner) {
                        archiveSearchJob = null
                        _search.update { it.copy(archiveLoading = false) }
                        if (!moreArchive) enrichSearchLocked(generation, loadArchivePage = true, moreArchive = false)
                    } else if (moreArchive && archiveSearchJob === owner && isCurrent(generation)) {
                        archiveSearchJob = null
                        _search.update { it.copy(archiveLoading = false) }
                    }
                }
            }
        }
        archiveSearchJob?.start()
    }

    private var detailJob: Job? = null
    private var favoritesJob: Job? = null
    @Volatile private var favoriteIds: Set<String> = emptySet()

    private fun liked(tracks: List<MusicTrack>, ids: Set<String> = favoriteIds): List<MusicTrack> =
        if (tracks.none { it.isLiked != (it.id in ids) }) tracks else
            tracks.map { if (it.isLiked == (it.id in ids)) it else it.copy(isLiked = it.id in ids) }

    fun updateFavorites(ids: Set<String>) {
        if (ids == favoriteIds) return
        favoriteIds = ids
        favoritesJob?.cancel()
        favoritesJob = dataScope.launch {
            val retained = synchronized(details) { details.toMap() }
            ensureActive()
            if (favoriteIds !== ids) return@launch
            _search.update { state ->
                if (favoriteIds !== ids) return@update state
                val tracks = liked(state.page.tracks, ids)
                if (tracks === state.page.tracks) state else state.copy(
                    page = state.page.copy(tracks = tracks),
                    display = state.display.copy(
                        songs = liked(state.display.songs, ids),
                        top = state.display.top.map { result ->
                            result.track?.let { track ->
                                result.copy(track = track.copy(isLiked = track.id in ids))
                            } ?: result
                        }
                    )
                )
            }
            val refreshed = retained.mapValues { (_, state) ->
                if (state.destination.isAppLikedSongs()) return@mapValues state
                val tracks = liked(state.tracks, ids)
                val pending = liked(state.pending, ids)
                if (tracks === state.tracks && pending === state.pending) state else state.withTracks(tracks, pending)
            }
            synchronized(details) {
                if (favoriteIds === ids) refreshed.forEach { (key, state) ->
                    if (details[key] === retained[key]) details[key] = state
                }
            }
            ensureActive()
            if (favoriteIds === ids) _detail.update {
                it?.let { state ->
                    if (state.destination.isAppLikedSongs()) return@let state
                    val tracks = liked(state.tracks, ids)
                    val pending = liked(state.pending, ids)
                    if (tracks === state.tracks && pending === state.pending) state else state.withTracks(tracks, pending)
                }
            }
        }
    }

    @Volatile private var searchGeneration = 0
    @Volatile private var detailGeneration = 0
    private val scrollPositions = object : android.util.LruCache<String, Pair<Int, Int>>(20) {}
    private val detailAliases: MutableMap<String, String> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(40, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 40
        })
    private val details: MutableMap<String, CatalogDetailState> = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, CatalogDetailState>(12, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CatalogDetailState>?) = size > 10
        })

    /**
     * Three-stage live typing pipeline:
     * - 0 ms: Immediately show matching recent searches and cached prefix/exact matches.
     * - 180 ms: Fetch lightweight anonymous text autocomplete suggestions.
     * - 350 ms: Display live media suggestions (tracks, artists, albums, capped at 15),
     *           sharing the same suggestion response and falling back to anonymous media search if needed.
     * Direct Internet Archive URLs execute immediately so pasted archive links resolve without friction.
     */
    fun queryChanged(query: String) {
        if (query.isNotBlank() && ArchiveFileKey.itemLink(query) != null) {
            submitSearch(query, _search.value.type, forceRefresh = false)
            return
        }
        startTypingPipeline(query, _search.value.type)
    }

    /** Immediate full search with zero debounce (search button, IME submit, suggestion/recent tap, voice search). */
    fun submitSearch(query: String, type: String = _search.value.type, forceRefresh: Boolean = false) {
        startCommittedSearch(query, type, forceRefresh = forceRefresh)
    }

    fun selectType(type: String) {
        val current = _search.value
        if (type == current.type) return
        if (current.query.isBlank()) {
            _search.update { it.copy(type = type) }
            return
        }
        if (current.isTypingPreview) startTypingPipeline(current.query, type)
        else startCommittedSearch(current.query, type, forceRefresh = false)
    }

    fun retrySearch() = synchronized(searchPublicationLock) {
        val current = _search.value
        if (current.query.isBlank() || current.isTypingPreview) return@synchronized
        val hasCoreResults = current.page.tracks.isNotEmpty() || current.page.albums.isNotEmpty() ||
            current.page.artists.isNotEmpty() || current.page.playlists.isNotEmpty()
        val coreFailed = current.error != null || current.page.warning != null ||
            (!hasCoreResults && !current.initialCompleted && !current.loading)
        val addonFailed = current.addonStatus == OptionalProviderStatus.FAILED
        val archiveFailed = current.archiveStatus == OptionalProviderStatus.FAILED

        if (coreFailed && current.loading) return@synchronized
        if (!coreFailed && !addonFailed && !archiveFailed) {
            if (current.loading || current.addonLoading || current.archiveLoading) return@synchronized
            startCommittedLocked(current.query, current.type, forceRefresh = true, preserve = current)
            return@synchronized
        }

        // Core catalogue succeeded; retry ONLY the failed optional provider(s) without repeating core search.
        if (!coreFailed && (addonFailed || archiveFailed)) {
            val generation = current.requestId
            val retryAddon = addonFailed && !current.addonLoading
            val retryArchive = archiveFailed && !current.archiveLoading
            if (!retryAddon && !retryArchive) return@synchronized
            if (retryAddon) {
                val failedIds = addonServerOutcomes.values
                    .filter {
                        it.status == com.example.data.remote.StreamingAddons.AddonServerStatus.FAILED ||
                            it.status == com.example.data.remote.StreamingAddons.AddonServerStatus.TIMED_OUT
                    }
                    .mapTo(LinkedHashSet()) { it.sourceId }
                addonRetryTargetIds = failedIds.takeIf { it.isNotEmpty() }
                addonSearchJob?.cancel()
                addonRequestKey = null
            }
            if (retryArchive) {
                archiveSearchJob?.cancel()
                archiveSearchJob = null
                archiveStarted = false
                if (archiveNext == null) archiveNext = 1
            }
            _search.update { state ->
                if (state.requestId != generation) state else state.copy(
                    addonError = if (retryAddon) null else state.addonError,
                    archiveMessage = if (retryArchive) null else state.archiveMessage
                )
            }
            enrichSearchLocked(generation, loadArchivePage = retryArchive, moreArchive = false)
            return@synchronized
        }

        // Core failed fully or partially; retry ONLY failed core categories/providers and failed optional providers.
        startCommittedLocked(
            query = current.query,
            type = current.type,
            forceRefresh = true,
            preserve = current,
            retryPartialCore = hasCoreResults || current.page.warning != null,
            retryAddon = addonFailed,
            retryArchive = archiveFailed
        )
    }

    fun retryPagination() {
        if (_search.value.paginationError != null) loadMoreSearch(manual = true)
    }

    fun setAudioQuality(quality: AudioQuality) {
        setSourcePolicy(
            sourcePolicy.copy(ceiling = com.example.playback.AudioQualityCeiling.entries.first { it.audioQuality == quality })
        )
    }

    private fun cancelActiveSearchJobs() {
        searchJob?.cancel()
        paginationJob?.cancel()
        artworkJob?.cancel()
        deferredArtistRecoveryJob?.cancel()
        prefixPreviewJob?.cancel()
        suggestionJob?.cancel()
        liveMediaJob?.cancel()
        archiveSearchJob?.cancel()
        archivePaginationJob?.cancel()
        addonSearchJob?.cancel()
    }

    private fun buildCachePreviewMedia(key: SearchContextKey, includePrefix: Boolean): List<SearchLiveMediaItem> {
        val exact = smartCache.getFresh(key)
        val preview = if (exact != null) {
            SmartSearchCache.PrefixPreview(
                sourceQuery = key.normalizedQuery,
                tracks = exact.page.tracks.filter {
                    it.id.startsWith("yt_") &&
                        it.id in exact.page.catalogueSongIds &&
                        it.id !in exact.page.searchVideoIds
                }.take(8),
                artists = CanonicalArtistIdentity.consolidateArtists(exact.page.artists).take(3),
                albums = exact.page.albums.take(3),
                playlists = exact.page.playlists.take(2)
            )
        } else {
            if (includePrefix) smartCache.findPrefixPreview(key) else null
        } ?: return emptyList()

        val items = LinkedHashMap<String, SearchLiveMediaItem>()
        CanonicalArtistIdentity.consolidateArtists(preview.artists).forEach { artist ->
            items.putIfAbsent(
                CatalogDestination.Artist(artist).searchKey(),
                SearchLiveMediaItem(
                    key = CatalogDestination.Artist(artist).searchKey(),
                    kind = SearchMediaKind.ARTIST,
                    title = artist.name,
                    subtitle = "Artist • Cached",
                    artworkUrl = artist.image,
                    destination = CatalogDestination.Artist(artist)
                )
            )
        }
        preview.albums.forEach { album ->
            val artistLine = album.artists.joinToString(", ") { it.name }
            items.putIfAbsent(
                CatalogDestination.Album(album).searchKey(),
                SearchLiveMediaItem(
                    key = CatalogDestination.Album(album).searchKey(),
                    kind = SearchMediaKind.ALBUM,
                    title = album.title,
                    subtitle = listOfNotNull(artistLine.takeIf { it.isNotBlank() }, "Album").joinToString(" • "),
                    artworkUrl = album.image,
                    destination = CatalogDestination.Album(album)
                )
            )
        }
        preview.tracks.forEach { track ->
            items.putIfAbsent(
                track.searchKey(),
                SearchLiveMediaItem(
                    key = track.searchKey(),
                    kind = SearchMediaKind.TRACK,
                    title = track.title,
                    subtitle = listOfNotNull(
                        track.artist.takeIf { it.isNotBlank() && !it.equals("Unknown", true) },
                        "Song"
                    ).joinToString(" • "),
                    artworkUrl = track.coverUrl,
                    track = track
                )
            )
        }
        return items.values.take(SearchSuggestionService.MAX_LIVE_MEDIA_SUGGESTIONS)
    }

    private fun matchingRecentTextSuggestions(query: String): List<SearchTextSuggestion> {
        val norm = CatalogNames.normalize(query)
        if (norm.isBlank()) return emptyList()
        return recentEntriesProvider()
            .asSequence()
            .map { if (it.query.isNotBlank()) it.query else it.title }
            .filter { label ->
                val normLabel = CatalogNames.normalize(label)
                normLabel.contains(norm) || norm.split(' ').all { token ->
                    normLabel.split(' ').any { it.startsWith(token) }
                }
            }
            .distinctBy { CatalogNames.normalize(it) }
            .take(4)
            .map { SearchTextSuggestion(text = it, isRecent = true) }
            .toList()
    }

    private fun startTypingPipeline(query: String, type: String) = synchronized(searchPublicationLock) {
        startTypingLocked(query, type)
    }

    private fun startTypingLocked(query: String, type: String) {
        val generation = ++searchGeneration
        cancelActiveSearchJobs()
        synchronized(searchPublicationLock) {
            typingGeneration = if (query.isNotBlank()) generation else 0
            catalogCandidates = emptyList()
            archiveCandidates = emptyList()
            archiveSearchJob = null
            archiveStarted = false
            archiveTriedAnchors = false
            archiveNext = 1
            catalogNext = null
            addonCandidates = emptyList()
            addonRequestKey = null
            addonServerOutcomes.clear()
            addonRetryTargetIds = null
            addonAttemptNonce++
            attemptedUnknownArtistIds.clear()
            deferredRecoveryRescan = false
            candidateRevision++
        }
        if (query.isBlank()) {
            activeRequest = null
            _search.value = CatalogSearchState(
                query = "",
                type = type,
                loading = false,
                requestId = generation,
                sourcePolicyKey = sourcePolicy.key,
                isTypingPreview = false
            )
            return
        }

        val trimmed = query.trim()
        val context = RequestContext(cacheKeyFor(trimmed, type, anonymous = true), SearchDiscoverySession.Anonymous,
            standardDiscoveryEnabled(sourcePolicy))
        activeRequest = context
        val region = context.key.region
        val language = context.key.language

        // Stage 0 (0 ms): Immediately publish matching recent queries + cached preview items.
        val instantRecents = matchingRecentTextSuggestions(trimmed)
        val cachedPreview = buildCachePreviewMedia(context.key, includePrefix = false)
        val cachedSuggestions = suggestionService.getCached(trimmed, region, language)
        val initialTextSuggestions = mergeTextSuggestions(instantRecents, cachedSuggestions?.textSuggestions.orEmpty())
        val initialLiveMedia = cachedSuggestions?.mediaSuggestions.orEmpty().take(SearchSuggestionService.MAX_LIVE_MEDIA_SUGGESTIONS)

        _search.value = CatalogSearchState(
            query = query,
            type = type,
            loading = false,
            requestId = generation,
            sourcePolicyKey = sourcePolicy.key,
            isTypingPreview = true,
            textSuggestions = initialTextSuggestions,
            liveMediaSuggestions = initialLiveMedia,
            cachePreviewItems = cachedPreview,
            suggestionsLoading = cachedSuggestions == null
        )

        if (!searchActive) return

        // Exact hits are published synchronously; prefix matching can scan more metadata.
        if (cachedPreview.isEmpty()) prefixPreviewJob = dataScope.launch {
            val preview = buildCachePreviewMedia(context.key, includePrefix = true)
            if (preview.isNotEmpty() && isCurrent(generation, context) && searchActive) _search.update {
                if (it.requestId == generation && it.isTypingPreview) it.copy(cachePreviewItems = preview) else it
            }
        }

        // Stage 1 (180 ms): Fetch lightweight anonymous text autocomplete suggestions (shared response).
        suggestionJob = dataScope.launch {
            try {
                delay(SEARCH_AUTOCOMPLETE_DEBOUNCE_MS)
                ensureActive()
                if (!isCurrent(generation, context)) return@launch
                val snapshot = suggestionService.fetchSuggestions(trimmed, region, language)
                ensureActive()
                if (!isCurrent(generation, context)) return@launch
                val mergedText = mergeTextSuggestions(instantRecents, snapshot.textSuggestions)
                _search.update { state ->
                    if (state.requestId != generation || !state.isTypingPreview) state
                    else state.copy(textSuggestions = mergedText)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep instant recents and cache preview intact on suggestion error.
            }
        }

        // Stage 2 (350 ms): Publish live media suggestions (tracks, artists, albums, capped at 15),
        // reusing the Stage 1 response and falling back to anonymous media search if insufficient media.
        liveMediaJob = dataScope.launch {
            try {
                delay(SEARCH_LIVE_MEDIA_DEBOUNCE_MS)
                ensureActive()
                if (!isCurrent(generation, context)) return@launch
                val snapshot = suggestionService.fetchLiveMediaSuggestions(trimmed, region, language)
                ensureActive()
                if (!isCurrent(generation, context)) return@launch
                val mergedText = mergeTextSuggestions(instantRecents, snapshot.textSuggestions)
                val cappedMedia = snapshot.mediaSuggestions.take(SearchSuggestionService.MAX_LIVE_MEDIA_SUGGESTIONS)
                _search.update { state ->
                    if (state.requestId != generation || !state.isTypingPreview) state
                    else state.copy(
                        textSuggestions = mergedText,
                        liveMediaSuggestions = cappedMedia,
                        suggestionsLoading = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _search.update { state ->
                    if (state.requestId != generation) state else state.copy(suggestionsLoading = false)
                }
            }
        }
    }

    private fun mergeTextSuggestions(
        recents: List<SearchTextSuggestion>,
        remote: List<SearchTextSuggestion>
    ): List<SearchTextSuggestion> {
        val merged = LinkedHashMap<String, SearchTextSuggestion>()
        recents.forEach { merged.putIfAbsent(CatalogNames.normalize(it.text), it) }
        remote.forEach { merged.putIfAbsent(CatalogNames.normalize(it.text), it) }
        return merged.values.take(SearchSuggestionService.MAX_TEXT_SUGGESTIONS)
    }

    private fun startCommittedSearch(
        query: String,
        type: String,
        forceRefresh: Boolean,
        preserve: CatalogSearchState? = null,
        retryPartialCore: Boolean = false,
        retryAddon: Boolean = true,
        retryArchive: Boolean = true
    ) = synchronized(searchPublicationLock) {
        startCommittedLocked(query, type, forceRefresh, preserve, retryPartialCore, retryAddon, retryArchive)
    }

    private fun startCommittedLocked(
        query: String,
        type: String,
        forceRefresh: Boolean,
        preserve: CatalogSearchState?,
        retryPartialCore: Boolean = false,
        retryAddon: Boolean = true,
        retryArchive: Boolean = true
    ) {
        val generation = ++searchGeneration
        cancelActiveSearchJobs()
        val keepAddonResult = preserve != null && !retryAddon &&
            preserve.addonStatus in setOf(OptionalProviderStatus.SUCCESS, OptionalProviderStatus.EMPTY)
        val keepArchiveResult = preserve != null && !retryArchive &&
            preserve.archiveStatus in setOf(OptionalProviderStatus.SUCCESS, OptionalProviderStatus.EMPTY)
        synchronized(searchPublicationLock) {
            typingGeneration = 0
            emptySearchPages = 0
            if (preserve == null) {
                catalogCandidates = emptyList()
                archiveCandidates = emptyList()
                addonCandidates = emptyList()
                addonServerOutcomes.clear()
                addonRetryTargetIds = null
                attemptedUnknownArtistIds.clear()
                deferredRecoveryRescan = false
            } else if (retryAddon) {
                val failedIds = addonServerOutcomes.values
                    .filter {
                        it.status == com.example.data.remote.StreamingAddons.AddonServerStatus.FAILED ||
                            it.status == com.example.data.remote.StreamingAddons.AddonServerStatus.TIMED_OUT
                    }
                    .mapTo(LinkedHashSet()) { it.sourceId }
                addonRetryTargetIds = failedIds.takeIf { it.isNotEmpty() }
                if (failedIds.isEmpty()) addonServerOutcomes.clear()
            } else {
                addonRetryTargetIds = null
            }
            archiveSearchJob = null
            if (preserve == null) {
                archiveStarted = false
                archiveTriedAnchors = false
                archiveNext = 1
                catalogNext = null
            } else if (retryArchive) {
                archiveStarted = false
                if (archiveNext == null) archiveNext = 1
            } else if (keepArchiveResult) {
                archiveStarted = true
            }
            addonRequestKey = if (keepAddonResult) "$generation|${sourcePolicy.key}|$addonConfigurationKey" else null
            addonAttemptNonce++
            candidateRevision++
        }
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            activeRequest = null
            _search.value = CatalogSearchState(
                query = query,
                type = type,
                loading = false,
                requestId = generation,
                sourcePolicyKey = sourcePolicy.key,
                isTypingPreview = false
            )
            return
        }

        val cacheKey = cacheKeyFor(trimmed, type)
        val session = if (cacheKey.accountIdentity != "anonymous")
            YouTubeAudioStreamService.captureSearchSession(observedAccount) else SearchDiscoverySession.Anonymous
        val context = RequestContext(cacheKey, session, standardDiscoveryEnabled(sourcePolicy))
        activeRequest = context
        val cachedHit = if (!forceRefresh && catalogSearch == null) smartCache.getFresh(cacheKey) else null
        val seeds = if (cachedHit == null && !forceRefresh && catalogSearch == null && type != SearchCategories.ALL) {
            val categories = if (type == SearchCategories.VERSIONS) listOf(SearchCategories.ALL, SearchCategories.TRACKS)
                else listOf(SearchCategories.ALL)
            categories.mapNotNull { smartCache.getFresh(cacheKey.copy(category = it))?.page }
        } else emptyList()
        _search.value = (preserve ?: CatalogSearchState()).copy(
            query = query,
            type = type,
            loading = true,
            loadingMore = false,
            addonLoading = false,
            addonStatus = if (keepAddonResult) preserve!!.addonStatus else OptionalProviderStatus.SKIPPED,
            addonError = if (keepAddonResult) null else if (retryAddon) null else preserve?.addonError,
            archiveLoading = false,
            archiveStatus = if (keepArchiveResult) preserve!!.archiveStatus else OptionalProviderStatus.SKIPPED,
            archiveMessage = if (retryArchive) null else preserve?.archiveMessage,
            error = null,
            paginationError = null,
            requestId = generation,
            sourcePolicyKey = sourcePolicy.key,
            isTypingPreview = false,
            isCachedResult = false
        )

        val quality = audioQuality
        val previousForRetry = if (retryPartialCore) preserve?.page?.copy(tracks = catalogCandidates) else null
        searchJob = dataScope.launch {
            try {
                val personalization = personalizationProvider()
                enrichSearch(generation, loadArchivePage = !keepArchiveResult)
                suspend fun publishResult(result: CatalogPage, complete: Boolean) {
                    ensureActive()
                    if (complete && result.warning != null && result.tracks.isEmpty() &&
                        result.albums.isEmpty() && result.artists.isEmpty() && result.playlists.isEmpty() &&
                        preserve != null
                    ) {
                        _search.update { if (isCurrent(generation, context)) it.copy(error = result.warning, loading = false) else it }
                        return
                    }
                    if (!isCurrent(generation, context)) return
                    val tracksChanged = synchronized(searchPublicationLock) {
                        if (!isCurrent(generation, context)) return
                        val tracks = if (preserve == null) result.tracks else
                            com.example.search.SearchTrackVersions.mergeUniqueTracks(
                                catalogCandidates, result.tracks, result.searchVideoIds, result.catalogueSongIds
                            )
                        val changed = catalogCandidates != tracks
                        catalogCandidates = tracks
                        catalogNext = result.nextPage
                        if (changed) candidateRevision++
                        changed
                    }
                    if (complete && type != SearchCategories.ALL && result.warning != null && result.nextPage != null) {
                        _search.update {
                            if (isCurrent(generation, context)) it.copy(paginationError = result.warning) else it
                        }
                    }
                    if (SearchCategories.isTrackBearing(type)) {
                        publishEligibleSearch(result, loading = !complete, generation = generation, isCachedResult = false)
                    } else {
                        _search.update {
                            if (it.requestId != generation) it
                            else {
                                val page = if (preserve == null) result else result.copy(
                                    artists = CanonicalArtistIdentity.consolidateArtists(it.page.artists + result.artists),
                                    albums = (it.page.albums + result.albums).distinctBy { album -> CatalogDestination.Album(album).searchKey() },
                                    playlists = (it.page.playlists + result.playlists).distinctBy { playlist -> CatalogDestination.Playlist(playlist).searchKey() }
                                )
                                it.withPage(page, keepTop = it.initialCompleted).copy(
                                    loading = !complete, isTypingPreview = false, isCachedResult = false,
                                    initialCompleted = complete || it.initialCompleted)
                            }
                        }
                    }
                    if (complete || tracksChanged) enrichSearch(generation, loadArchivePage = complete && !keepArchiveResult)
                }
                val partial: suspend (CatalogPage) -> Unit = { publishResult(it, complete = false) }
                val cachedPage = cachedHit?.page ?: seeds.firstNotNullOfOrNull { it.forCategory(trimmed, type) }
                val result = if (cachedPage != null) {
                    cachedPage
                } else if (catalogSearch != null) {
                    catalogSearch.invoke(trimmed, type, quality, partial)
                } else {
                    smartCache.getOrFetch(cacheKey, forceRefresh = forceRefresh) {
                        repository.discover(
                            query = trimmed,
                            type = type,
                            previousPage = previousForRetry,
                            onPartial = partial,
                            personalization = personalization,
                            countryCode = cacheKey.region,
                            languageCode = cacheKey.language,
                            session = context.session,
                            standardEnabled = context.standardEnabled,
                            retryFailed = retryPartialCore
                        )
                    }
                }
                ensureActive()
                if (!isCurrent(generation, context)) return@launch
                publishResult(result, complete = true)
                if (cachedPage != null) _search.update {
                    if (isCurrent(generation, context)) it.copy(isCachedResult = true) else it
                }
                prepareSafeTopResult(generation, context)
                scheduleDeferredUnknownArtistRecovery(generation, context)
            } catch (_: SearchAuthenticationExpired) {
                expireSearchAccount(context, generation)
            } catch (_: TimeoutCancellationException) {
                ensureActive()
                _search.update { if (isCurrent(generation, context)) it.copy(error = "Search timed out. Tap to retry.") else it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _search.update {
                    if (!isCurrent(generation, context)) it
                    else it.copy(error = "Couldn't load results. Tap to retry.")
                }
            } finally {
                _search.update { if (isCurrent(generation, context)) it.copy(loading = false) else it }
            }
        }
    }

    private fun CatalogPage.forCategory(@Suppress("UNUSED_PARAMETER") query: String, type: String): CatalogPage? {
        val cursorContext = searchCursorContext?.copy(category = type) ?: return null
        if (type == SearchCategories.TRACKS || type == SearchCategories.VERSIONS) {
            val cursor = trackSearchContinuation ?: return null
            val versionsOnly = type == SearchCategories.VERSIONS
            fun filter(rows: List<MusicTrack>): List<MusicTrack> {
                val verified = rows.filter {
                    it.id.startsWith("yt_") &&
                        it.id in catalogueSongIds &&
                        it.id !in searchVideoIds
                }
                return if (!versionsOnly) verified else verified.filter {
                    com.example.search.SearchTrackVersions.isAlternativeVersion(it, catalogueSongIds, searchVideoIds)
                }
            }
            val matches = filter(tracks)
            if (matches.isEmpty()) return null
            val pending = filter(cursor.pendingTracks)
            return copy(tracks = matches, albums = emptyList(), artists = emptyList(), playlists = emptyList(),
                nextPage = 2.takeIf { pending.isNotEmpty() || cursor.youtubeHasMore },
                nativeTopDestination = null, entitySearchContinuations = emptyMap(), searchCursorContext = cursorContext,
                trackSearchContinuation = cursor.copy(
                    pendingTracks = pending,
                    standardPage = null,
                    youtubeVideoContinuation = null,
                    youtubeVideoHasMore = false,
                    standardState = SearchProviderState.EXHAUSTED,
                    videoState = SearchProviderState.EXHAUSTED
                ))
        }
        if (type == SearchCategories.ARTISTS) return null
        val entityCursor = entitySearchContinuations[type] ?: return null
        val page = when (type) {
            SearchCategories.ALBUMS -> CatalogPage(albums = albums)
            SearchCategories.PLAYLISTS -> CatalogPage(playlists = playlists)
            else -> return null
        }
        if (page.albums.isEmpty() && page.artists.isEmpty() && page.playlists.isEmpty()) return null
        return page.copy(
            nextPage = 2.takeIf { entityCursor.nativeHasMore },
            entitySearchContinuations = mapOf(type to entityCursor.copy(standardPage = null, standardState = SearchProviderState.EXHAUSTED)),
            searchCursorContext = cursorContext
        )
    }

    private fun prepareSafeTopResult(generation: Int, context: RequestContext) {
        if (!searchActive || !isCurrent(generation, context)) return
        val state = _search.value
        if (state.isTypingPreview || state.query.isBlank()) return
        val topTrackResult = state.display.top.firstOrNull { it.track != null }
        val candidateTrack = topTrackResult?.track ?: state.display.songs.firstOrNull() ?: return
        val confidence = topTrackResult?.score
            ?: CatalogNames.score(state.query, candidateTrack.title, listOf(candidateTrack.artist))
        artworkJob?.cancel()
        artworkJob = dataScope.launch(AppDispatchers.Io) {
            if (searchActive && isCurrent(generation, context)) TopResultPreparationPolicy.prepareTopResultArtworkIfAllowed(
                context = appContext, topTrack = candidateTrack, confidenceScore = confidence,
                policy = sourcePolicy, isPlaybackBuffering = isPlaybackBuffering
            )
        }
    }

    /**
     * Controlled, multi-batch bounded background recovery for YouTube tracks still showing
     * "Unknown" artist after initial parsing/budget. Prevents concurrent duplicate recovery,
     * skips already-attempted IDs, cancels on query/account changes, updates results in place
     * without rearranging Top Results or scroll position, and persists only already-saved Room rows.
     */
    private fun scheduleDeferredUnknownArtistRecovery(generation: Int, context: RequestContext) {
        if (!searchActive || !isCurrent(generation, context)) return
        val state = _search.value
        if (state.isTypingPreview || !SearchCategories.isTrackBearing(state.type)) return
        synchronized(searchPublicationLock) {
            if (!isCurrent(generation, context)) return
            val hasEligible = state.page.tracks.any {
                it.id.startsWith("yt_") &&
                    com.example.data.remote.YouTubeExploreParser.isUnknownArtist(it.artist) &&
                    it.id !in attemptedUnknownArtistIds
            }
            if (!hasEligible) return
            if (deferredArtistRecoveryJob?.isActive == true && deferredRecoveryGeneration == generation) {
                deferredRecoveryRescan = true
                return
            }
            deferredArtistRecoveryJob?.cancel()
            deferredRecoveryGeneration = generation
            deferredRecoveryRescan = false
            deferredArtistRecoveryJob = dataScope.launch(AppDispatchers.Io, start = CoroutineStart.LAZY) {
                try {
                    val maxBatches = 3
                    val batchSize = 8
                    var batchesRun = 0
                    while (batchesRun < maxBatches) {
                        ensureActive()
                        if (!searchActive || !isCurrent(generation, context)) return@launch
                        val (eligibleTracks, excludedSnapshot) = synchronized(searchPublicationLock) {
                            if (!isCurrent(generation, context)) return@launch
                            val excluded = attemptedUnknownArtistIds.toSet()
                            val eligible = _search.value.page.tracks.filter {
                                it.id.startsWith("yt_") &&
                                    com.example.data.remote.YouTubeExploreParser.isUnknownArtist(it.artist) &&
                                    it.id !in excluded
                            }
                            eligible to excluded
                        }
                        if (eligibleTracks.isEmpty()) break
                        val batch = if (deferredArtistRecoverer != null) {
                            deferredArtistRecoverer.invoke(eligibleTracks, excludedSnapshot, batchSize)
                        } else {
                            com.example.data.remote.YouTubeMusicApiService.recoverDeferredUnknownArtistsBatch(
                                tracks = eligibleTracks,
                                context = appContext,
                                maxNetworkCalls = batchSize,
                                excludeIds = excludedSnapshot
                            )
                        }
                        ensureActive()
                        if (!searchActive || !isCurrent(generation, context)) return@launch
                        synchronized(searchPublicationLock) {
                            if (!isCurrent(generation, context)) return@launch
                            attemptedUnknownArtistIds.addAll(batch.attemptedIds)
                        }
                        val recovered = batch.recovered
                        if (recovered.isNotEmpty()) {
                            fun applyRecovered(track: MusicTrack): MusicTrack =
                                recovered[track.id]?.let { TrackMetadataMerger.merge(track, it) } ?: track
                            var updatedPageForCache: CatalogPage? = null
                            synchronized(searchPublicationLock) {
                                if (!isCurrent(generation, context)) return@launch
                                catalogCandidates = catalogCandidates.map(::applyRecovered)
                                candidateRevision++
                                _search.update { current ->
                                    if (current.requestId != generation) current else {
                                        val updatedTracks = current.page.tracks.map(::applyRecovered)
                                        val updatedTopTrack = current.page.nativeTopTrack?.let(::applyRecovered)
                                        val updatedTopResults = current.page.nativeTopResults.map { row ->
                                            row.track?.let { row.copy(track = applyRecovered(it)) } ?: row
                                        }
                                        val updatedPage = current.page.copy(
                                            tracks = updatedTracks,
                                            nativeTopTrack = updatedTopTrack,
                                            nativeTopResults = updatedTopResults
                                        )
                                        updatedPageForCache = updatedPage
                                        current.withPage(updatedPage, keepTop = true)
                                    }
                                }
                            }
                            updatedPageForCache?.let { page ->
                                if (isCurrent(generation, context) && smartCache.getFresh(context.key) != null) {
                                    smartCache.put(context.key, page, complete = true)
                                }
                            }
                            appContext?.let { ctx ->
                                try {
                                    val dao = com.example.data.local.MusicDatabase.getDatabase(ctx).musicDao()
                                    val existingIds = dao.getTracksByIds(recovered.keys.toList()).mapTo(HashSet()) { it.id }
                                    val toUpdate = recovered.values.filter { it.id in existingIds }
                                        .map { com.example.data.local.TrackEntity.fromMusicTrack(it) }
                                    if (toUpdate.isNotEmpty()) {
                                        dao.mergeTracksMetadata(toUpdate)
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) { /* Ignore DB update failure during background search enrichment. */ }
                            }
                        }
                        batchesRun++
                        if (batch.attemptedIds.isEmpty()) break
                        val hasMore = synchronized(searchPublicationLock) {
                            if (!isCurrent(generation, context)) false else {
                                val more = _search.value.page.tracks.any {
                                    it.id.startsWith("yt_") &&
                                        com.example.data.remote.YouTubeExploreParser.isUnknownArtist(it.artist) &&
                                        it.id !in attemptedUnknownArtistIds
                                }
                                if (more) deferredRecoveryRescan = false
                                more || deferredRecoveryRescan
                            }
                        }
                        if (!hasMore) break
                        if (batchesRun < maxBatches) delay(100L)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) { /* Non-fatal background metadata recovery. */ }
            }
            deferredArtistRecoveryJob?.start()
        }
    }

    fun loadMoreArchiveSearch() = loadMoreArchiveSearch(combined = false)

    private fun loadMoreArchiveSearch(combined: Boolean) = synchronized(searchPublicationLock) {
        val state = _search.value
        val revision = policyRevision
        if (!searchActive || state.isTypingPreview || archiveNext == null || archiveSearch == null || !sourcePolicy.allowsArchive ||
            archivePaginationJob?.isActive == true || state.type != SearchCategories.TRACKS
        ) return@synchronized
        if (combined) _search.update { it.copy(loadingMore = true, paginationError = null) }
        val previous = archiveSearchJob
        val before = state.page.tracks.filter(::archiveTrack).mapTo(HashSet(), MusicTrack::searchKey)
        archivePaginationJob = dataScope.launch(start = CoroutineStart.LAZY) {
            fun current() = searchActive && isCurrent(state.requestId) && policyRevision == revision
            var pageJob: Job? = null
            try {
                previous?.join()
                ensureActive()
                if (!current()) return@launch
                pageJob = synchronized(searchPublicationLock) {
                    if (!current()) return@launch
                    enrichSearchLocked(state.requestId, loadArchivePage = true, moreArchive = true)
                    archiveSearchJob
                }
                pageJob?.join()
            } finally {
                if (!current() || !isActive) pageJob?.cancel()
                if (combined) _search.update { visible ->
                    if (!current() || visible.requestId != state.requestId) return@update visible
                    val progress = visible.page.tracks.any { row -> archiveTrack(row) && row.searchKey() !in before }
                    visible.copy(loadingMore = false, paginationError =
                        "No new results. Tap to retry.".takeIf { archiveNext != null && !progress })
                }
            }
        }
        archivePaginationJob?.start()
    }

    fun loadMoreSearch() = loadMoreSearch(manual = false)

    private fun loadMoreSearch(manual: Boolean) = synchronized(searchPublicationLock) {
        val state = _search.value
        if (state.type == SearchCategories.ALL) return@synchronized
        val page = state.page.nextPage ?: return@synchronized
        if (page > SearchCategories.MAX_RESULT_PAGES) return@synchronized
        val currentCategorySize = when (state.type) {
            SearchCategories.ALBUMS -> state.page.albums.size
            SearchCategories.ARTISTS -> state.page.artists.size
            SearchCategories.PLAYLISTS -> state.page.playlists.size
            else -> catalogCandidates.size
        }
        if (currentCategorySize >= SearchCategories.MAX_RESULTS_PER_CATEGORY) return@synchronized
        if (!searchActive || state.isTypingPreview || state.loading || state.loadingMore ||
            (!manual && (state.paginationError != null || state.page.warning != null || state.error != null)) ||
            paginationJob?.isActive == true || archivePaginationJob?.isActive == true
        ) return@synchronized
        if (state.type == SearchCategories.TRACKS &&
            catalogNext == null && archiveSearch != null && sourcePolicy.allowsArchive
        ) {
            loadMoreArchiveSearch(combined = true)
            return@synchronized
        }
        val generation = state.requestId
        val context = activeRequest ?: return@synchronized
        if (!isCurrent(generation, context)) return@synchronized
        val previous = state.page.copy(tracks = catalogCandidates)
        _search.update { it.copy(loadingMore = true, paginationError = null) }
        paginationJob = dataScope.launch(start = CoroutineStart.LAZY) {
            fun current() = searchActive && isCurrent(generation, context)
            fun retry() {
                _search.update {
                    if (current() && it.requestId == generation) it.copy(paginationError = "Couldn't load more. Tap to retry.") else it
                }
            }
            try {
                val result = repository.discover(
                    query = state.query.trim(), type = state.type, page = page, previousPage = previous,
                    personalization = personalizationProvider(), countryCode = context.key.region,
                    languageCode = context.key.language, session = context.session,
                    standardEnabled = false, retryFailed = manual
                )
                ensureActive()
                if (!current()) return@launch
                val videos = previous.searchVideoIds + result.searchVideoIds
                val mergedCatalogueIds = previous.catalogueSongIds + result.catalogueSongIds
                val added = result.tracks
                val tracks = com.example.search.SearchTrackVersions.mergeUniqueTracks(
                    previous.tracks, added, videos, mergedCatalogueIds
                ).take(SearchCategories.MAX_RESULTS_PER_CATEGORY)
                val albums = (previous.albums + result.albums)
                    .distinctBy { CatalogDestination.Album(it).searchKey() }
                    .take(SearchCategories.MAX_RESULTS_PER_CATEGORY)
                val artists = CanonicalArtistIdentity.consolidateArtists(previous.artists + result.artists)
                    .take(SearchCategories.MAX_RESULTS_PER_CATEGORY)
                val playlists = (previous.playlists + result.playlists)
                    .distinctBy { CatalogDestination.Playlist(it).searchKey() }
                    .take(SearchCategories.MAX_RESULTS_PER_CATEGORY)
                val progress = tracks.size > previous.tracks.size || tracks != previous.tracks ||
                    albums.size > previous.albums.size ||
                    artists.size > previous.artists.size || playlists.size > previous.playlists.size
                val categoryLimitReached = when (state.type) {
                    SearchCategories.ALBUMS -> albums.size >= SearchCategories.MAX_RESULTS_PER_CATEGORY
                    SearchCategories.ARTISTS -> artists.size >= SearchCategories.MAX_RESULTS_PER_CATEGORY
                    SearchCategories.PLAYLISTS -> playlists.size >= SearchCategories.MAX_RESULTS_PER_CATEGORY
                    else -> tracks.size >= SearchCategories.MAX_RESULTS_PER_CATEGORY
                }
                val stalled = if (progress) 0 else emptySearchPages + if (result.warning == null) 1 else 0
                val next = result.nextPage?.takeIf {
                    !categoryLimitReached && it <= SearchCategories.MAX_RESULT_PAGES && (stalled < 2 || result.warning != null)
                }
                val retryMessage = when {
                    result.warning != null -> result.warning
                    !progress && next != null -> "No new results. Tap to retry."
                    else -> null
                }
                val merged = previous.copy(
                    tracks = tracks, albums = albums, artists = artists, playlists = playlists,
                    nextPage = next,
                    warning = null,
                    trackSearchContinuation = result.trackSearchContinuation,
                    entitySearchContinuations = previous.entitySearchContinuations + result.entitySearchContinuations,
                    catalogueSongIds = mergedCatalogueIds,
                    searchVideoIds = videos,
                    searchCursorContext = result.searchCursorContext
                )
                synchronized(searchPublicationLock) {
                    if (!current()) return@launch
                    emptySearchPages = stalled
                    catalogCandidates = tracks
                    catalogNext = next
                    candidateRevision++
                    _search.update { if (it.requestId == generation) it.copy(paginationError = retryMessage) else it }
                }
                if (SearchCategories.isTrackBearing(state.type)) {
                    publishEligibleSearch(merged, generation = generation)
                    scheduleDeferredUnknownArtistRecovery(generation, context)
                } else {
                    _search.update { if (current() && it.requestId == generation) it.withPage(merged, keepTop = true) else it }
                }
            } catch (_: SearchAuthenticationExpired) {
                expireSearchAccount(context, generation)
            } catch (_: TimeoutCancellationException) {
                ensureActive()
                retry()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                retry()
            } finally {
                _search.update {
                    if (isCurrent(generation, context) && it.requestId == generation) it.copy(loadingMore = false) else it
                }
            }
        }
        paginationJob?.start()
        Unit
    }

    /** Recent rows must resolve the exact provider ID before reaching the existing playback action. */
    suspend fun restoreRecentTrack(entry: RecentSearchEntry): MusicTrack? = withContext(AppDispatchers.Io) {
        if (entry.entityId.isBlank()) return@withContext null
        val policy = sourcePolicy
        val config = currentConfigKey()
        val region = regionProvider()
        val language = languageProvider()
        val stored = entry.toTrackOrNull()
        val current = (_search.value.page.tracks.asSequence() + _search.value.liveMediaSuggestions.asSequence().mapNotNull { it.track })
            .firstOrNull(entry::acceptsRecording)
        suspend fun persisted(): MusicTrack? = appContext?.let {
            com.example.data.local.MusicDatabase.getDatabase(it).musicDao().getTrackById(entry.entityId)?.toMusicTrack()
        }?.takeIf(entry::acceptsRecording)
        val result = when (entry.trackProvider) {
            RecentTrackProvider.YOUTUBE_MUSIC -> {
                if (!YouTubeAudioStreamService.isVideoId(entry.entityId.removePrefix("yt_"))) return@withContext null
                current ?: stored ?: persisted() ?: withTimeoutOrNull(8_000L) {
                    try {
                        com.example.data.remote.YouTubeMusicApiService.searchMusicPage(
                            entry.title,
                            filter = com.example.data.remote.YouTubeMusicApiService.SearchFilter.SONGS,
                            countryCode = region,
                            languageCode = language,
                            transportTimeoutMs = 3_500L
                        ).tracks.firstOrNull(entry::acceptsRecording)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) { null }
                }
            }
            RecentTrackProvider.JIOSAAVN -> if (policy.configuredSources.none { it.kind == PlaybackSourceKind.JIOSAAVN && it.enabled }) null else
                current ?: stored ?: persisted()
                ?: withTimeoutOrNull(8_000L) {
                    com.example.data.remote.OnlineMusicApiService.fetchSongDetails(entry.entityId.removePrefix("online_"))
                }
            RecentTrackProvider.STREAMING_ADDON -> {
                val exact = current ?: stored ?: persisted() ?: withTimeoutOrNull(8_000L) {
                    addonSearch?.invoke(entry.title, policy)?.firstOrNull(entry::acceptsRecording)
                }
                exact?.takeIf { eligible(it, policy) }
            }
            RecentTrackProvider.INTERNET_ARCHIVE -> {
                if (!policy.allowsArchive || ArchiveFileKey.fromId(entry.entityId) == null) return@withContext null
                val track = current ?: stored ?: persisted()
                track?.takeIf {
                    ArchiveFileKey.fromUrl(it.audioUrl) == ArchiveFileKey.fromId(it.id)
                } ?: withTimeoutOrNull(12_000L) {
                    archiveSearch?.invoke(entry.title, 1, policy, emptyList())?.tracks?.firstOrNull(entry::acceptsRecording)
                }
            }
            RecentTrackProvider.OTHER -> current ?: persisted()
        }
        ensureActive()
        result?.takeIf { currentConfigKey() == config && searchActive && entry.acceptsRecording(it) }
    }

    private val detailBackStack = ArrayDeque<CatalogDetailState>()

    /** Card playback reads the collection without changing navigation, cached scroll or its back stack. */
    suspend fun prepareCollectionPlayback(destination: CatalogDestination): CatalogDetailState = withContext(AppDispatchers.CpuBounded) {
        val page = when (destination) {
            is CatalogDestination.Album -> repository.albumSongs(destination.album)
            is CatalogDestination.Playlist -> repository.playlistSongs(destination.playlist, 1)
            else -> error("Only albums and playlists can be played as collections")
        }
        CatalogDetailState(
            destination,
            tracks = if (destination.isAppLikedSongs()) page.tracks else liked(page.tracks),
            nextPage = page.nextPage,
            browseContinuation = page.browseContinuation,
            initialized = true
        )
    }

    fun open(destination: CatalogDestination) {
        val canonicalDestination = if (destination is CatalogDestination.Artist) {
            CatalogDestination.Artist(CanonicalArtistIdentity.canonicalize(destination.artist))
        } else destination
        _detail.value?.takeIf { it.destination.key != canonicalDestination.key }?.let {
            if (detailBackStack.size == 20) detailBackStack.removeFirst()
            detailBackStack.addLast(it)
        }
        saveDetail()
        detailJob?.cancel(); detailGeneration++
        val key = detailAliases[canonicalDestination.key] ?: canonicalDestination.key
        val position = scrollPositions.get(key)
        _detail.value = details[key]?.let {
            it.copy(
                loading = false,
                scrollIndex = position?.first ?: it.scrollIndex,
                scrollOffset = position?.second ?: it.scrollOffset,
                requestId = detailGeneration
            )
        } ?: CatalogDetailState(canonicalDestination, requestId = detailGeneration)
        if (_detail.value?.initialized != true || canonicalDestination.isAppLikedSongs()) loadMoreDetail()
    }

    /** Playback continuation captures catalog identity only; closing the page cannot cancel music. */
    fun playlistPlaybackContinuation(state: CatalogDetailState): com.example.playback.CollectionPlaybackContinuation? {
        val page = state.nextPage ?: return null
        val catalog = repository
        return when (val destination = state.destination) {
            is CatalogDestination.Playlist -> collectionPlaybackPages(page, state.browseContinuation) { number, cursor ->
                catalog.playlistSongs(destination.playlist, number, cursor)
            }
            is CatalogDestination.Album -> if (state.browseContinuation == null) null else
                collectionPlaybackPages(page, state.browseContinuation) { _, cursor ->
                    catalog.albumSongs(destination.album, cursor)
                }
            else -> null
        }
    }

    fun back() {
        val parent = detailBackStack.removeLastOrNull() ?: return close()
        saveDetail()
        detailJob?.cancel(); detailGeneration++
        val position = scrollPositions.get(parent.destination.key)
        _detail.value = parent.copy(
            loading = false,
            requestId = detailGeneration,
            scrollIndex = position?.first ?: parent.scrollIndex,
            scrollOffset = position?.second ?: parent.scrollOffset
        )
        if (!parent.initialized || parent.destination.isAppLikedSongs()) loadMoreDetail()
    }

    fun close() {
        saveDetail(); detailJob?.cancel(); detailGeneration++; _detail.value = null
        detailBackStack.clear()
    }

    private fun saveDetail() { _detail.value?.let { details[it.destination.key] = it.copy(loading = false) } }

    fun rememberScroll(index: Int, offset: Int) {
        _detail.value?.let { scrollPositions.put(it.destination.key, index to offset) }
    }

    fun loadMoreDetail() {
        val state = _detail.value ?: return
        if (state.destination is CatalogDestination.TrackInfo) {
            _detail.update { current ->
                if (current?.destination?.key != state.destination.key) current
                else current.copy(loading = false, initialized = true, error = null)
            }
            return
        }
        if (state.destination.isAppLikedSongs()) {
            if (detailJob?.isActive == true) return
            val generation = detailGeneration
            _detail.update { it?.copy(loading = true, error = null) }
            detailJob = dataScope.launch {
                try {
                    com.example.performance.BackgroundWorkCoordinator.uiForeground.flatMapLatest { active ->
                        if (active) repository.likedSongs() else emptyFlow()
                    }.collect { tracks ->
                        _detail.update { current ->
                            if (current?.requestId != generation) current else
                                current.copy(
                                    loading = false, initialized = true, error = null, nextPage = null,
                                    browseContinuation = null
                                ).withTracks(tracks, emptyList())
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    _detail.update { current ->
                        if (current?.requestId != generation) current else
                            current.copy(loading = false, error = "Couldn't load this catalog page. Tap to retry.")
                    }
                }
            }
            return
        }
        if (state.loading || (state.initialized && state.nextPage == null && state.browseContinuation == null && state.pending.isEmpty())) return
        val generation = detailGeneration
        _detail.update { it?.copy(loading = true, error = null) }
        detailJob = dataScope.launch {
            try {
                var destination = state.destination
                val page: CatalogPage = if (state.pending.isNotEmpty()) CatalogPage(
                    tracks = state.pending,
                    nextPage = state.nextPage,
                    warning = state.warning,
                    artistContinuation = state.artistContinuation,
                    browseContinuation = state.browseContinuation
                )
                else when (val selected = destination) {
                    is CatalogDestination.Artist -> {
                        val canonicalArtist = CanonicalArtistIdentity.canonicalize(selected.artist)
                        val profile = state.artistProfile ?: try {
                            withTimeoutOrNull(8_000L) { repository.artistProfile(canonicalArtist) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        } ?: throw java.io.IOException("Couldn't load artist profile. Tap to retry.")
                        _detail.update { current ->
                            if (current?.requestId != generation) current else current.copy(
                                destination = CatalogDestination.Artist(profile.artist), artistProfile = profile
                            )
                        }
                        repository.artistSongs(
                            profile.artist, state.nextPage ?: 0, null, state.tracks,
                            state.browseContinuation
                        ).let { it.copy(artistProfile = profile) }.also {
                            destination = CatalogDestination.Artist(it.resolvedArtist ?: profile.artist)
                        }
                    }
                    is CatalogDestination.Album -> repository.albumSongs(selected.album, state.browseContinuation)
                    is CatalogDestination.Playlist -> repository.playlistSongs(selected.playlist, state.nextPage ?: 1, state.browseContinuation)
                    is CatalogDestination.Genre -> TrackMetadataResolver.loadGenrePage(repository, selected.genre)
                    is CatalogDestination.TrackInfo -> CatalogPage()
                }
                if (generation != _detail.value?.requestId) return@launch
                val fresh = withContext(AppDispatchers.CpuBounded) {
                    if (destination is CatalogDestination.Album && state.tracks.isEmpty()) page.tracks
                    else repository.uniqueTracks(state.tracks + page.tracks).drop(state.tracks.size)
                }
                if (generation != _detail.value?.requestId) return@launch
                val album = destination is CatalogDestination.Album || destination is CatalogDestination.Genre
                val added = if (album) fresh else fresh.take(10)
                val pending = if (album) emptyList() else fresh.drop(10)
                val repeated = page.tracks.isNotEmpty() && fresh.isEmpty() && (page.nextPage ?: 0) >= 0 &&
                    page.artistContinuation == null && page.browseContinuation == null
                ensureActive()
                _detail.update { current ->
                    if (current?.requestId != generation) current else current.copy(
                        destination = destination,
                        nextPage = if (repeated) null else page.nextPage,
                        loading = false,
                        initialized = true,
                        error = null,
                        warning = page.warning,
                        artistContinuation = page.artistContinuation,
                        browseContinuation = page.browseContinuation,
                        artistProfile = page.artistProfile ?: current.artistProfile,
                        genreAlbums = if (page.albums.isNotEmpty()) page.albums else current.genreAlbums,
                        genrePlaylists = if (page.playlists.isNotEmpty()) page.playlists else current.genrePlaylists
                    ).withTracks(liked(state.tracks + added), liked(pending))
                }
                synchronized(details) {
                    if (generation == _detail.value?.requestId) {
                        detailAliases[state.destination.key] = destination.key
                        _detail.value?.let { details[destination.key] = it }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _detail.update {
                    if (it?.requestId != generation) it else
                        it.copy(loading = false, error = "Couldn't load this catalog page. Tap to retry.")
                }
            }
        }
    }
}
