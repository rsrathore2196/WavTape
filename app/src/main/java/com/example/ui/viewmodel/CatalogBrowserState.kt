package com.example.ui.viewmodel

import android.content.Context
import com.example.data.local.AppLanguage
import com.example.data.model.MusicTrack
import com.example.data.remote.ArchiveFileKey
import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.repository.*
import com.example.performance.AppDispatchers
import com.example.playback.AudioQuality
import com.example.playback.LosslessDiagnostics.Reason
import com.example.search.RecentSearchEntry
import com.example.search.SearchCategories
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
    val isCachedResult: Boolean = false
)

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
internal fun CatalogSearchState.withPage(page: CatalogPage): CatalogSearchState {
    var remainingAlbums = page.albums.size
    var remainingArtists = page.artists.size
    var remainingSongs = page.tracks.size
    var remainingPlaylists = page.playlists.size

    val nativeTopTrackId = page.nativeTopTrack?.id
    val nativeTopDestKey = page.nativeTopDestination?.key

    val top = if (type != SearchCategories.ALL) emptyList() else {
        val trackCandidates = page.tracks.map { track ->
            val base = CatalogNames.score(query, track.title, listOf(track.artist))
            val nativeBoost = if (track.id == nativeTopTrackId && base > 0) 15 else 0
            CatalogTopResult("song:${track.id}", base + nativeBoost, track = track)
        }
        val albumCandidates = page.albums.map { album ->
            val dest = CatalogDestination.Album(album)
            val base = CatalogNames.score(query, album.title, album.artists.map { a -> a.name })
            val nativeBoost = if (dest.key == nativeTopDestKey && base > 0) 15 else 0
            CatalogTopResult("album:${album.id}", base + nativeBoost, destination = dest)
        }
        val artistCandidates = page.artists.map { artist ->
            val dest = CatalogDestination.Artist(artist)
            val base = CatalogNames.score(query, artist.name, artist.aliases)
            val nativeBoost = if (dest.key == nativeTopDestKey && base > 0) 15 else 0
            CatalogTopResult("artist:${artist.id}", base + nativeBoost, destination = dest)
        }
        val playlistCandidates = page.playlists.map { playlist ->
            val dest = CatalogDestination.Playlist(playlist)
            val base = CatalogNames.score(query, playlist.title)
            val nativeBoost = if (dest.key == nativeTopDestKey && base > 0) 15 else 0
            CatalogTopResult("playlist:${playlist.id}", base + nativeBoost, destination = dest)
        }
        (trackCandidates + albumCandidates + artistCandidates + playlistCandidates)
            .filter { it.score > 0 }
            .sortedByDescending { it.score }
            .asSequence()
            .filter {
                // Keep the category shelves populated after promoting matches to Top Results.
                when (it.destination) {
                    is CatalogDestination.Album -> remainingAlbums-- > 1
                    is CatalogDestination.Artist -> remainingArtists-- > 1
                    is CatalogDestination.Playlist -> remainingPlaylists-- > 1
                    else -> remainingSongs-- > if (page.tracks.size >= 10) 10 else 1
                }
            }
            .take(3)
            .toList()
    }
    val topKeys = top.mapTo(mutableSetOf()) { it.key }
    val songs = page.tracks.filterNot { "song:${it.id}" in topKeys }
    val albums = page.albums.filterNot { "album:${it.id}" in topKeys }
        .let { if (type == SearchCategories.ALL) it.take(5) else it }
    val artists = page.artists.filterNot { "artist:${it.id}" in topKeys }
        .let { if (type == SearchCategories.ALL) it.take(5) else it }
    val playlists = page.playlists.filterNot { "playlist:${it.id}" in topKeys }
        .let { if (type == SearchCategories.ALL) it.take(5) else it }
    return copy(page = page, display = CatalogSearchDisplay(top, songs, albums, artists, playlists))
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
    observeAccountChanges: Boolean = true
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
    private var suggestionJob: Job? = null
    private var liveMediaJob: Job? = null
    private var archiveSearchJob: Job? = null
    private var archivePaginationJob: Job? = null
    private var addonSearchJob: Job? = null
    @Volatile private var addonConfigurationKey = ""
    private var addonRequestKey: String? = null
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
    @Volatile private var lastObservedAccountId: String = accountIdentityProvider()

    init {
        if (observeAccountChanges) {
            scope.launch {
                YouTubeAudioStreamService.discoveryAccountChanges.drop(1).collect { snapshot ->
                    val newId = YouTubeAudioStreamService.accountIdentity(snapshot)
                    if (newId != lastObservedAccountId) {
                        lastObservedAccountId = newId
                        smartCache.invalidateAuthenticated()
                    }
                }
            }
        }
    }

    private var addonSettings = com.example.data.local.PlaybackIntegrationSettings()

    private fun addonEligible(track: MusicTrack, policy: com.example.playback.PlaybackSourcePolicy): Boolean =
        addonSettings.sourceList(policy.ceiling).any { source ->
            source.enabled && source.available(policy.ceiling) &&
                com.example.data.remote.StreamingAddons.ownsTrack(source, track.id)
        }

    private fun archiveTrack(track: MusicTrack) = com.example.data.remote.AudioRoutingService.isArchiveResult(track)

    private fun eligible(track: MusicTrack, policy: com.example.playback.PlaybackSourcePolicy): Boolean =
        if (track.id.startsWith("addon_")) addonEligible(track, policy)
        else if (archiveTrack(track)) archiveSearch != null && policy.allowsArchive
        else true

    private fun effectiveAccountIdentity(): String =
        if (allowAccountSearch()) accountIdentityProvider().ifBlank { "anonymous" } else "anonymous"

    private fun currentConfigKey(): String = "${sourcePolicy.key}|$addonConfigurationKey"

    private fun cacheKeyFor(query: String, type: String): SearchContextKey = SearchContextKey.of(
        query = query,
        category = type,
        language = languageProvider(),
        region = regionProvider(),
        accountIdentity = effectiveAccountIdentity(),
        configKey = currentConfigKey()
    )

    fun setStreamingAddon(settings: com.example.data.local.PlaybackIntegrationSettings) {
        addonSettings = settings
        val key = settings.sourceList(sourcePolicy.ceiling).filter {
            it.kind == com.example.playback.PlaybackSourceKind.ADDON && it.enabled && it.available(sourcePolicy.ceiling)
        }.joinToString(",") { it.id }
        val previousConfig = currentConfigKey()
        synchronized(searchPublicationLock) {
            if (addonConfigurationKey == key) return
            addonConfigurationKey = key
            addonSearchJob?.cancel()
            addonRequestKey = null
            addonCandidates = emptyList()
            candidateRevision++
        }
        smartCache.invalidateConfig(previousConfig)
        _search.update { state ->
            state.copy(
                page = state.page.copy(tracks = state.page.tracks.filter { !it.id.startsWith("addon_") || addonEligible(it, sourcePolicy) }),
                display = state.display.copy(
                    songs = state.display.songs.filter { !it.id.startsWith("addon_") || addonEligible(it, sourcePolicy) },
                    top = state.display.top.filter { row ->
                        row.track?.let { !it.id.startsWith("addon_") || addonEligible(it, sourcePolicy) } != false
                    }
                )
            )
        }
        dataScope.launch { publishEligibleSearch() }
        enrichSearch(_search.value.requestId, loadArchivePage = false)
    }

    fun setSourcePolicy(policy: com.example.playback.PlaybackSourcePolicy) =
        // Encoded-format selection affects playback, not catalog visibility or search flights.
        setCatalogPolicy(policy.copy(dolbyAtmos = false))

    private fun setCatalogPolicy(policy: com.example.playback.PlaybackSourcePolicy) {
        audioQuality = policy.ceiling.audioQuality
        val unchanged = sourcePolicy.key == policy.key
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
        }
        smartCache.invalidateConfig(previousConfig)
        setStreamingAddon(addonSettings)
        _search.update { state ->
            val trackBearing = SearchCategories.isTrackBearing(state.type)
            val page = state.page.copy(
                tracks = state.page.tracks.filter { eligible(it, policy) },
                albums = state.page.albums.filterNot { !policy.allowsArchive && it.id.startsWith("ia_") },
                artists = state.page.artists.filterNot { !policy.allowsArchive && it.id.startsWith("ia_") },
                playlists = state.page.playlists.filterNot { !policy.allowsArchive && it.id.startsWith("ia_") },
                nextPage = if (trackBearing) catalogNext ?: archiveNext.takeIf { archiveSearch != null && policy.allowsArchive }
                else state.page.nextPage
            )
            state.copy(
                page = page,
                sourcePolicyKey = policy.key,
                loadingMore = false,
                archiveLoading = false,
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
        dataScope.launch { publishEligibleSearch() }
        enrichSearch(_search.value.requestId, loadArchivePage = archiveCandidates.isEmpty())
    }

    private suspend fun publishEligibleSearch(
        page: CatalogPage? = null,
        loading: Boolean? = null,
        loadingMore: Boolean? = null,
        generation: Int = _search.value.requestId,
        isCachedResult: Boolean? = null
    ) {
        while (searchGeneration == generation && _search.value.requestId == generation) {
            currentCoroutineContext().ensureActive()
            val state = _search.value
            if (!SearchCategories.isTrackBearing(state.type)) return
            val version = candidateRevision
            val revision = policyRevision
            val policy = sourcePolicy
            val archive = archiveCandidates.takeIf { policy.allowsArchive }.orEmpty()
            val archiveLink = ArchiveFileKey.itemLink(state.query) != null
            val tracks = catalogCandidates.filter { !archiveTrack(it) && eligible(it, policy) } +
                archive.takeUnless { archiveLink }.orEmpty() + addonCandidates
            val versionsOnly = state.type == SearchCategories.VERSIONS
            val effectivePage = page ?: state.page
            val ranked = com.example.data.remote.AudioRoutingService.rankTracks(
                query = state.query,
                tracks = tracks,
                includeArchive = archiveSearch != null && policy.allowsArchive && !versionsOnly,
                deduplicateRecordings = false,
                versionsOnly = versionsOnly,
                personalization = personalizationProvider(),
                catalogueSongIds = effectivePage.catalogueSongIds
            ) + archive.takeIf { archiveLink }.orEmpty()
            val prepared = state.withPage(
                effectivePage.copy(
                    tracks = liked(ranked),
                    nextPage = catalogNext ?: archiveNext.takeIf { archiveSearch != null && policy.allowsArchive && !versionsOnly }
                )
            ).copy(
                sourcePolicyKey = policy.key,
                loading = loading ?: state.loading,
                loadingMore = loadingMore ?: state.loadingMore,
                isTypingPreview = false,
                isCachedResult = isCachedResult ?: state.isCachedResult,
                archiveOwnsContinuation = catalogNext == null && archiveSearch != null && policy.allowsArchive && !versionsOnly
            )
            val published = synchronized(searchPublicationLock) {
                if (searchGeneration != generation || _search.value.requestId != generation) return
                candidateRevision == version && policyRevision == revision &&
                    sourcePolicy.key == policy.key && _search.compareAndSet(state, prepared)
            }
            if (published) return
            yield()
        }
    }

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
        if (searchGeneration != generation || state.requestId != generation || typingGeneration == generation ||
            state.query.isBlank() || state.type !in setOf(SearchCategories.ALL, SearchCategories.TRACKS)
        ) return
        val policy = sourcePolicy
        val revision = policyRevision
        fun current() = searchGeneration == generation && _search.value.requestId == generation &&
            policyRevision == revision && sourcePolicy.key == policy.key
        val addonKey = "$generation|${policy.key}|$addonConfigurationKey"
        if (addonSearch != null && addonConfigurationKey.isNotBlank() && addonRequestKey != addonKey) {
            addonSearchJob?.cancel()
            addonRequestKey = addonKey
            addonCandidates = emptyList()
            candidateRevision++
            addonSearchJob = dataScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val tracks = withContext(AppDispatchers.Io) { addonSearch.invoke(state.query, policy) }
                    synchronized(searchPublicationLock) {
                        if (!current() || addonRequestKey != addonKey) return@launch
                        addonCandidates = tracks.distinctBy { it.id }
                        candidateRevision++
                    }
                    publishEligibleSearch(loading = false, generation = generation)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) { /* Optional server failure leaves normal search intact. */ }
            }
            addonSearchJob?.start()
        }
        if (!loadArchivePage || archiveSearch == null) return
        if (!policy.allowsArchive) {
            val message = archiveBlockedMessage(state.query, policy) ?: return
            _search.update { if (current()) it.copy(archiveMessage = message) else it }
            return
        }
        val anchors = catalogCandidates.take(2).filter {
            CatalogNames.score(state.query, it.title, listOf(it.artist, it.album)) >= 55
        }
        val withAnchors = !moreArchive && archiveStarted && !archiveTriedAnchors &&
            archiveCandidates.isEmpty() && anchors.isNotEmpty() && ArchiveFileKey.itemLink(state.query) == null
        if (archiveSearchJob?.isActive == true || archiveStarted && !moreArchive && !withAnchors) return
        val requestedPage = if (withAnchors) 1 else archiveNext ?: return
        archiveStarted = true
        if (anchors.isNotEmpty()) archiveTriedAnchors = true
        _search.update { if (current()) it.copy(archiveLoading = true, archiveMessage = null) else it }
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
                synchronized(searchPublicationLock) {
                    if (!current()) return@launch
                    archiveCandidates = (archiveCandidates + page.tracks).distinctBy { it.id }
                    archiveNext = page.nextPage ?: requestedPage.takeUnless { page.isSuccessful }
                    candidateRevision++
                    val message = when {
                        page.failure == Reason.NETWORK_TIMEOUT -> "Internet Archive timed out."
                        page.failure == Reason.UNAUTHORIZED && archiveCandidates.isEmpty() ->
                            "Internet Archive found no accessible files."
                        !page.isSuccessful -> "Internet Archive could only check part of the results."
                        archiveCandidates.isEmpty() && archiveNext == null -> "No eligible Internet Archive files found."
                        else -> null
                    }
                    _search.update { if (current()) it.copy(archiveMessage = message, archiveNextPage = archiveNext) else it }
                }
                publishEligibleSearch(generation = generation)
            } finally {
                val owner = currentCoroutineContext()[Job]
                synchronized(searchPublicationLock) {
                    if (current() && archiveSearchJob === owner) {
                        archiveSearchJob = null
                        _search.update {
                            it.copy(
                                archiveLoading = false,
                                loadingMore = it.loadingMore && archivePaginationJob?.isActive == true
                            )
                        }
                        if (!moreArchive) enrichSearchLocked(generation, loadArchivePage = true, moreArchive = false)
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
        startCommittedSearch(current.query, type, forceRefresh = false)
    }

    fun retrySearch() {
        val current = _search.value
        if (current.query.isBlank()) return
        startCommittedSearch(current.query, current.type, forceRefresh = true)
    }

    fun retryPagination() {
        val current = _search.value
        if (current.paginationError != null) {
            _search.update { it.copy(paginationError = null) }
            loadMoreSearch()
        }
    }

    fun setAudioQuality(quality: AudioQuality) {
        setSourcePolicy(
            sourcePolicy.copy(ceiling = com.example.playback.AudioQualityCeiling.entries.first { it.audioQuality == quality })
        )
    }

    private fun cancelActiveSearchJobs() {
        searchJob?.cancel()
        suggestionJob?.cancel()
        liveMediaJob?.cancel()
        archiveSearchJob?.cancel()
        archivePaginationJob?.cancel()
        addonSearchJob?.cancel()
    }

    private fun buildCachePreviewMedia(query: String, type: String): List<SearchLiveMediaItem> {
        val key = cacheKeyFor(query, type)
        val exact = smartCache.getFresh(key)
        val preview = if (exact != null) {
            SmartSearchCache.PrefixPreview(
                sourceQuery = key.normalizedQuery,
                tracks = exact.page.tracks.take(8),
                artists = exact.page.artists.take(3),
                albums = exact.page.albums.take(3),
                playlists = exact.page.playlists.take(2)
            )
        } else {
            smartCache.findPrefixPreview(key)
        } ?: return emptyList()

        val items = LinkedHashMap<String, SearchLiveMediaItem>()
        preview.artists.forEach { artist ->
            items.putIfAbsent(
                "artist:${artist.id}",
                SearchLiveMediaItem(
                    key = "artist:${artist.id}",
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
                "album:${album.id}",
                SearchLiveMediaItem(
                    key = "album:${album.id}",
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
                "song:${track.id}",
                SearchLiveMediaItem(
                    key = "song:${track.id}",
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

    private fun startTypingPipeline(query: String, type: String) {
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
            candidateRevision++
        }
        if (query.isBlank()) {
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
        val region = regionProvider()
        val language = languageProvider()

        // Stage 0 (0 ms): Immediately publish matching recent queries + cached preview items.
        val instantRecents = matchingRecentTextSuggestions(trimmed)
        val cachedPreview = buildCachePreviewMedia(trimmed, type)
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

        // Stage 1 (180 ms): Fetch lightweight anonymous text autocomplete suggestions (shared response).
        suggestionJob = dataScope.launch {
            try {
                delay(SEARCH_AUTOCOMPLETE_DEBOUNCE_MS)
                ensureActive()
                if (searchGeneration != generation) return@launch
                val snapshot = suggestionService.fetchSuggestions(trimmed, region, language)
                ensureActive()
                if (searchGeneration != generation) return@launch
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
                if (searchGeneration != generation) return@launch
                val snapshot = suggestionService.fetchLiveMediaSuggestions(trimmed, region, language)
                ensureActive()
                if (searchGeneration != generation) return@launch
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

    private fun startCommittedSearch(query: String, type: String, forceRefresh: Boolean) {
        val generation = ++searchGeneration
        cancelActiveSearchJobs()
        synchronized(searchPublicationLock) {
            typingGeneration = 0
            catalogCandidates = emptyList()
            archiveCandidates = emptyList()
            archiveSearchJob = null
            archiveStarted = false
            archiveTriedAnchors = false
            archiveNext = 1
            catalogNext = null
            addonCandidates = emptyList()
            addonRequestKey = null
            candidateRevision++
        }
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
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
        val cachedHit = if (!forceRefresh && catalogSearch == null) smartCache.getFresh(cacheKey) else null
        if (cachedHit != null) {
            val cachedPage = cachedHit.page
            synchronized(searchPublicationLock) {
                catalogCandidates = cachedPage.tracks
                catalogNext = cachedPage.nextPage
                candidateRevision++
            }
            _search.value = CatalogSearchState(
                query = query,
                type = type,
                loading = false,
                requestId = generation,
                sourcePolicyKey = sourcePolicy.key,
                isTypingPreview = false,
                isCachedResult = true
            ).withPage(cachedPage.copy(tracks = liked(cachedPage.tracks)))
            if (SearchCategories.isTrackBearing(type)) {
                dataScope.launch {
                    publishEligibleSearch(cachedPage, loading = false, generation = generation, isCachedResult = true)
                    enrichSearch(generation, loadArchivePage = true)
                    prepareSafeTopResult(_search.value)
                }
            }
            return
        }

        _search.value = CatalogSearchState(
            query = query,
            type = type,
            loading = true,
            requestId = generation,
            sourcePolicyKey = sourcePolicy.key,
            isTypingPreview = false,
            isCachedResult = false
        )

        val quality = audioQuality
        val region = regionProvider()
        val language = languageProvider()
        val useAccount = allowAccountSearch() && effectiveAccountIdentity() != "anonymous"
        val personalization = personalizationProvider()

        searchJob = dataScope.launch {
            try {
                enrichSearch(generation)
                suspend fun publishResult(result: CatalogPage, complete: Boolean) {
                    ensureActive()
                    if (_search.value.requestId != generation) return
                    val tracksChanged = synchronized(searchPublicationLock) {
                        if (_search.value.requestId != generation) return
                        val changed = catalogCandidates != result.tracks
                        catalogCandidates = result.tracks
                        catalogNext = result.nextPage
                        if (changed) candidateRevision++
                        changed
                    }
                    if (SearchCategories.isTrackBearing(type)) {
                        publishEligibleSearch(result, loading = !complete, generation = generation, isCachedResult = false)
                    } else {
                        _search.update {
                            if (it.requestId != generation) it
                            else it.withPage(result).copy(loading = !complete, isTypingPreview = false, isCachedResult = false)
                        }
                    }
                    if (complete || tracksChanged) enrichSearch(generation, loadArchivePage = complete)
                }
                val partial: suspend (CatalogPage) -> Unit = { publishResult(it, complete = false) }
                val result = if (catalogSearch != null) {
                    catalogSearch.invoke(trimmed, type, quality, partial)
                } else {
                    smartCache.getOrFetch(cacheKey, forceRefresh = forceRefresh) {
                        repository.search(
                            query = trimmed,
                            type = type,
                            quality = quality,
                            onPartial = partial,
                            personalization = personalization,
                            countryCode = region,
                            languageCode = language,
                            useAccountSession = useAccount
                        )
                    }
                }
                ensureActive()
                if (_search.value.requestId != generation) return@launch
                publishResult(result, complete = true)
                prepareSafeTopResult(_search.value)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _search.update {
                    if (it.requestId != generation) it
                    else it.copy(loading = false, error = "Couldn't load results. Tap to retry.")
                }
            }
        }
    }

    private fun prepareSafeTopResult(state: CatalogSearchState) {
        if (state.isTypingPreview || state.query.isBlank()) return
        val topTrackResult = state.display.top.firstOrNull { it.track != null }
        val candidateTrack = topTrackResult?.track ?: state.display.songs.firstOrNull() ?: return
        val confidence = topTrackResult?.score
            ?: CatalogNames.score(state.query, candidateTrack.title, listOf(candidateTrack.artist))
        TopResultPreparationPolicy.prepareTopResultArtworkIfAllowed(
            context = appContext,
            topTrack = candidateTrack,
            confidenceScore = confidence,
            policy = sourcePolicy,
            isPlaybackBuffering = isPlaybackBuffering
        )
    }

    fun loadMoreArchiveSearch() = loadMoreArchiveSearch(combined = false)

    private fun loadMoreArchiveSearch(combined: Boolean) = synchronized(searchPublicationLock) {
        val state = _search.value
        val revision = policyRevision
        if (archiveNext == null || archiveSearch == null || !sourcePolicy.allowsArchive ||
            archivePaginationJob?.isActive == true || state.type !in setOf(SearchCategories.ALL, SearchCategories.TRACKS)
        ) return@synchronized
        if (combined) _search.update { it.copy(loadingMore = true, paginationError = null) }
        val previous = archiveSearchJob
        archivePaginationJob = dataScope.launch(start = CoroutineStart.LAZY) {
            fun current() = searchGeneration == state.requestId && policyRevision == revision
            try {
                previous?.join()
                ensureActive()
                if (!current()) return@launch
                enrichSearch(state.requestId, moreArchive = true)
                archiveSearchJob?.join()
            } finally {
                if (combined) _search.update {
                    if (current() && it.requestId == state.requestId) it.copy(loadingMore = false) else it
                }
            }
        }
        archivePaginationJob?.start()
    }

    fun loadMoreSearch() {
        val state = _search.value
        if (state.isTypingPreview) return
        val page = state.page.nextPage ?: return
        if (state.loading || state.loadingMore || searchJob?.isActive == true || archivePaginationJob?.isActive == true) return
        if (state.type in setOf(SearchCategories.ALL, SearchCategories.TRACKS) &&
            catalogNext == null && archiveSearch != null && sourcePolicy.allowsArchive
        ) {
            loadMoreArchiveSearch(combined = true)
            return
        }
        val generation = searchGeneration
        val quality = audioQuality
        val region = regionProvider()
        val language = languageProvider()
        val useAccount = allowAccountSearch() && effectiveAccountIdentity() != "anonymous"
        val personalization = personalizationProvider()

        _search.update { it.copy(loadingMore = true, paginationError = null) }
        searchJob = dataScope.launch {
            try {
                val result = repository.search(
                    query = state.query.trim(),
                    type = state.type,
                    page = page,
                    quality = quality,
                    previousPage = state.page,
                    personalization = personalization,
                    countryCode = region,
                    languageCode = language,
                    useAccountSession = useAccount
                )
                if (generation != _search.value.requestId) return@launch
                val tracks = withContext(AppDispatchers.CpuBounded) {
                    com.example.data.remote.AudioRoutingService.mergeTracks(catalogCandidates + result.tracks)
                }
                if (generation != _search.value.requestId) return@launch
                val merged = CatalogPage(
                    tracks = liked(tracks),
                    albums = (state.page.albums + result.albums).distinctBy { "${it.provider}:${it.id}" },
                    artists = (state.page.artists + result.artists).distinctBy { it.id.ifBlank { CatalogNames.normalize(it.name) } },
                    playlists = (state.page.playlists + result.playlists).distinctBy { "${it.provider}:${it.id}" },
                    nextPage = result.nextPage,
                    warning = result.warning,
                    trackSearchContinuation = result.trackSearchContinuation,
                    nativeTopTrack = state.page.nativeTopTrack,
                    nativeTopDestination = state.page.nativeTopDestination,
                    catalogueSongIds = state.page.catalogueSongIds + result.catalogueSongIds
                )
                val repeated = result.tracks.isNotEmpty() && result.tracks.all { song -> state.page.tracks.any { it.id == song.id } } ||
                    result.albums.isNotEmpty() && result.albums.all { album -> state.page.albums.any { it.id == album.id } } ||
                    result.artists.isNotEmpty() && result.artists.all { artist -> state.page.artists.any { it.id == artist.id } } ||
                    result.playlists.isNotEmpty() && result.playlists.all { playlist -> state.page.playlists.any { it.id == playlist.id } }
                ensureActive()
                if (_search.value.requestId != generation) return@launch
                val finalNext = if (repeated && result.trackSearchContinuation == null) null else result.nextPage
                val finalPage = merged.copy(nextPage = finalNext)
                synchronized(searchPublicationLock) {
                    if (_search.value.requestId != generation) return@launch
                    catalogCandidates = tracks
                    catalogNext = finalNext
                    candidateRevision++
                }
                if (catalogSearch == null) {
                    smartCache.put(cacheKeyFor(state.query.trim(), state.type), finalPage, complete = true)
                }
                if (SearchCategories.isTrackBearing(state.type)) {
                    publishEligibleSearch(finalPage, loadingMore = false, generation = generation)
                } else {
                    _search.update {
                        if (it.requestId != generation) it
                        else it.withPage(finalPage).copy(loadingMore = false, paginationError = null)
                    }
                }
                enrichSearch(generation)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Preserve existing results on pagination failure and expose compact inline retry.
                _search.update {
                    if (it.requestId != generation) it
                    else it.copy(loadingMore = false, paginationError = "Couldn't load more. Tap to retry.")
                }
            }
        }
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
        _detail.value?.takeIf { it.destination.key != destination.key }?.let {
            if (detailBackStack.size == 20) detailBackStack.removeFirst()
            detailBackStack.addLast(it)
        }
        saveDetail()
        detailJob?.cancel(); detailGeneration++
        val key = detailAliases[destination.key] ?: destination.key
        val position = scrollPositions.get(key)
        _detail.value = details[key]?.let {
            it.copy(
                loading = false,
                scrollIndex = position?.first ?: it.scrollIndex,
                scrollOffset = position?.second ?: it.scrollOffset,
                requestId = detailGeneration
            )
        } ?: CatalogDetailState(destination, requestId = detailGeneration)
        if (_detail.value?.initialized != true || destination.isAppLikedSongs()) loadMoreDetail()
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
                        val profile = state.artistProfile ?: try {
                            withTimeoutOrNull(6_000L) { repository.artistProfile(selected.artist) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        if (profile != null) _detail.update { current ->
                            if (current?.requestId != generation) current else current.copy(
                                destination = CatalogDestination.Artist(profile.artist), artistProfile = profile
                            )
                        }
                        val artist = if (state.artistContinuation != null) selected.artist
                        else profile?.artist ?: repository.resolveArtist(selected.artist)
                        repository.artistSongs(
                            artist, state.nextPage ?: 0, state.artistContinuation, state.tracks,
                            state.browseContinuation
                        ).let { it.copy(artistProfile = profile ?: it.artistProfile) }.also {
                            destination = CatalogDestination.Artist(it.resolvedArtist ?: artist)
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
