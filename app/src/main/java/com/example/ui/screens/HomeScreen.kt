package com.example.ui.screens

import androidx.compose.material3.LocalTextStyle
import com.example.ui.theme.accentBrush
import com.example.ui.theme.brandGradientMask
import com.example.ui.theme.rememberAccentLabel
import com.example.recommendation.MoodRadio

import com.example.R

import androidx.compose.ui.res.stringResource

import com.example.ui.util.localizedCatalogText

import android.content.res.Configuration
import android.graphics.Typeface
import com.example.data.model.HomeShelfIdentity
import com.example.data.model.NativeShelfKind
import com.example.data.model.ServerHomeItem
import com.example.data.model.nativeKind
import com.example.data.model.requiresSongArtwork
import com.example.ui.components.awaitContentDraw
import com.example.ui.viewmodel.HomeShelfPresentation
import com.example.ui.viewmodel.RECENTLY_PLAYED_CARD_LIMIT
import com.example.ui.viewmodel.ShelfLoadStatus
import com.example.data.repository.CatalogArtist
import com.example.data.repository.CatalogDestination
import androidx.compose.ui.platform.LocalConfiguration
import com.example.ui.util.landscapeContentBounds
import com.example.ui.util.landscapeHeroDimensions

import com.example.ui.components.rememberVisibleInfiniteFloat

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.example.ui.components.CollectionActionMenuPopup
import com.example.ui.components.TrackActionMenuPopup
import com.example.ui.components.xtremeLiquidGlassBackground
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.data.local.UserProfile
import com.example.data.model.MusicTrack
import com.example.data.model.CollectionPlaybackTarget
import com.example.ui.components.CollectionTargetPlayButton
import com.example.playback.PlayerUiState
import com.example.ui.components.HomePullRefreshOverscrollLayout
import com.example.ui.components.HomeAppHeader
import com.example.ui.components.InfiniteRadioHeroCard
import com.example.ui.components.LocalVisualEffectsActive
import com.example.ui.theme.LocalAppColors
import com.example.ui.util.LocalArtworkRequestsActive
import com.example.ui.util.rememberOptimizedImageRequest
import com.example.ui.viewmodel.MostListenedArtist
import com.example.ui.viewmodel.HomeViewModel
import com.example.ui.viewmodel.HomePageDemand
import com.example.ui.viewmodel.SectionState
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import java.util.Calendar
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged

private val NoHomeScrollListener: (Any, Boolean) -> Unit = { _, _ -> }
private val LocalHomeScrollListener = androidx.compose.runtime.staticCompositionLocalOf { NoHomeScrollListener }

@Composable
private fun ObserveHomeScroll(state: androidx.compose.foundation.lazy.LazyListState) {
    val listener = LocalHomeScrollListener.current
    if (listener === NoHomeScrollListener) return
    androidx.compose.runtime.LaunchedEffect(state, listener) {
        androidx.compose.runtime.snapshotFlow { state.isScrollInProgress }
            .collect { listener(state, it) }
    }
    androidx.compose.runtime.DisposableEffect(state, listener) {
        onDispose { listener(state, false) }
    }
}

@Composable
private fun ArtistPageButton(forward: Boolean, tint: Color, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(32.dp).clip(CircleShape)
            .xtremeLiquidGlassBackground(shape = CircleShape, elevation = 3.dp, backdrop = null)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (forward) Icons.AutoMirrored.Filled.ArrowForward else Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = if (forward) "See more artists" else "Previous artists",
            tint = tint,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun rememberShimmerBackground(): Modifier {
    // Keep the existing phase and gradient geometry; only drawing observes each frame.
    val translation = rememberVisibleInfiniteFloat(
        initialValue = -800f,
        targetValue = 1200f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1100, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_float"
    )
    val palette = LocalAppColors.current
    val colors = remember(palette.cardBackground, palette.textMuted) {
        val base = palette.textMuted.copy(alpha = .10f).compositeOver(palette.cardBackground)
        val highlight = palette.textMuted.copy(alpha = .18f).compositeOver(base)
        listOf(base, highlight, base)
    }
    return remember(translation, colors) {
        Modifier.drawWithCache {
            val shader = LinearGradientShader(Offset.Zero, Offset(400f, 400f), colors)
            val matrix = android.graphics.Matrix()
            val paint = Paint().apply { this.shader = shader }
            val bounds = Rect(Offset.Zero, size)
            onDrawBehind {
                matrix.setTranslate(translation.value, 0f)
                shader.setLocalMatrix(matrix)
                drawIntoCanvas { it.drawRect(bounds, paint) }
            }
        }
    }
}

/** Cache-first native shelves, local listening cards and the existing radio hero.
 * Missing content uses the same card geometry while requests complete independently. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    homeViewModel: HomeViewModel,
    playerUiState: PlayerUiState? = null,
    homePlayer: androidx.compose.runtime.State<PlayerUiState>? = null,
    currentPlayingTrackId: String? = null,
    isPlaying: Boolean = playerUiState?.isPlaying == true,
    isAutoplayEnabled: Boolean = playerUiState?.isAutoplayEnabled == true,
    currentTrack: MusicTrack? = playerUiState?.currentTrack,
    onTrackClick: (MusicTrack, List<MusicTrack>) -> Unit,
    onToggleFavorite: (MusicTrack) -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    onOpenJam: (() -> Unit)? = null,
    isJamActive: Boolean = false,
    onPlayInfiniteRadio: ((MusicTrack?) -> Unit)? = null,
    onAddToQueue: ((MusicTrack) -> Unit)? = null,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    onOpenArtist: (com.example.data.repository.CatalogArtist) -> Unit = {},
    onOpenCatalog: (CatalogDestination) -> Unit = {},
    onPlayArtistRadio: ((MostListenedArtist) -> Unit)? = null,
    isStartingRadio: Boolean = false,
    onShuffleQuickPicks: (MusicTrack, List<MusicTrack>) -> Unit = onTrackClick,
    onPlayMoodRadio: ((MoodRadio) -> Unit)? = null,
    startingMood: MoodRadio? = null,
    moodRadioFailed: Boolean = false,
    moodArtwork: Map<MoodRadio, List<String>> = emptyMap(),
    onMoodArtworkDemand: (List<MoodRadio>) -> Unit = {}
) {
    val isRefreshing by homeViewModel.isRefreshing.collectAsStateWithLifecycle()
    val scrollMonitor: (Any, Boolean) -> Unit = remember(homeViewModel) {
        val activeLists = mutableSetOf<Any>()
        return@remember { list, active ->
            if (active) activeLists.add(list) else activeLists.remove(list)
            homeViewModel.setHomeScrolling(activeLists.isNotEmpty())
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalHomeScrollListener provides scrollMonitor) {
        HomeScreenContent(
            homeViewModel = homeViewModel,
            homePlayer = homePlayer,
            startingHomeRadio = isStartingRadio,
            listState = listState,
            onOpenArtist = onOpenArtist,
            onOpenCatalog = onOpenCatalog,
            isRadioSession = isStartingRadio || playerUiState?.isInfiniteRadio == true,
            isRadioLoading = isStartingRadio || playerUiState?.isLoading == true,
            currentTrack = currentTrack ?: playerUiState?.currentTrack,
            isPlaying = isPlaying,
            isAutoplayEnabled = isAutoplayEnabled,
            currentPlayingTrackId = currentPlayingTrackId ?: currentTrack?.id ?: playerUiState?.currentTrack?.id,
            onTrackClick = onTrackClick,
            onShuffleQuickPicks = onShuffleQuickPicks,
            onToggleFavorite = onToggleFavorite,
            onOpenSettings = onOpenSettings,
            onOpenJam = onOpenJam,
            isJamActive = isJamActive,
            onPlayInfiniteRadio = onPlayInfiniteRadio,
            onPlayArtistRadio = onPlayArtistRadio,
            onPlayMoodRadio = onPlayMoodRadio,
            startingMood = startingMood,
            moodRadioFailed = moodRadioFailed,
            moodArtwork = moodArtwork,
            onMoodArtworkDemand = onMoodArtworkDemand,
            onAddToQueue = onAddToQueue,
            modifier = modifier,
            isRefreshing = isRefreshing,
            onRefresh = { homeViewModel.refreshHome(isExplicitPull = true) },
        )
    }
}

@Composable
fun HomeScreenContent(
    heroSeedTrack: MusicTrack? = null,
    pillsCardTracks: List<MusicTrack> = emptyList(),
    listeningHistoryCard: SectionState = SectionState(),
    userProfile: UserProfile? = null,
    currentTrack: MusicTrack? = null,
    isPlaying: Boolean = false,
    isAutoplayEnabled: Boolean = true,
    currentPlayingTrackId: String? = null,
    onTrackClick: (MusicTrack, List<MusicTrack>) -> Unit,
    onToggleFavorite: (MusicTrack) -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    onOpenJam: (() -> Unit)? = null,
    isJamActive: Boolean = false,
    onPlayInfiniteRadio: ((MusicTrack?) -> Unit)? = null,
    onAddToQueue: ((MusicTrack) -> Unit)? = null,
    mostListenedArtists: List<MostListenedArtist> = emptyList(),
    isRadioSession: Boolean = false,
    isRadioLoading: Boolean = false,
    boundaryOffset: () -> Float = { 0f },
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    onOpenArtist: (com.example.data.repository.CatalogArtist) -> Unit = {},
    homeViewModel: HomeViewModel? = null,
    homePlayer: androidx.compose.runtime.State<PlayerUiState>? = null,
    startingHomeRadio: Boolean = false,
    serverShelves: List<com.example.data.model.ServerHomeShelf> = emptyList(),
    profileShelf: com.example.data.model.ServerHomeShelf? = null,
    onOpenCatalog: (CatalogDestination) -> Unit = {},
    isRefreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    onPlayArtistRadio: ((MostListenedArtist) -> Unit)? = null,
    onShuffleQuickPicks: (MusicTrack, List<MusicTrack>) -> Unit = onTrackClick,
    onPlayMoodRadio: ((MoodRadio) -> Unit)? = null,
    startingMood: MoodRadio? = null,
    moodRadioFailed: Boolean = false,
    moodArtwork: Map<MoodRadio, List<String>> = emptyMap(),
    onMoodArtworkDemand: (List<MoodRadio>) -> Unit = {}
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Only structural visibility is observed by the lazy-list owner. Section
    // contents are collected inside the corresponding lazy item below.
    val hasRecent = homeViewModel?.hasRecentlyPlayedShelf?.collectAsStateWithLifecycle()?.value
        ?: (pillsCardTracks.size >= RECENTLY_PLAYED_CARD_LIMIT)
    val optionalShelvesVisible = homeViewModel?.artistPortraitsReady?.collectAsStateWithLifecycle()?.value ?: true
    val hasArtists = (homeViewModel?.hasListenedArtists?.collectAsStateWithLifecycle()?.value
        ?: mostListenedArtists.isNotEmpty()) && optionalShelvesVisible
    val greeting = rememberGreeting()
    val currentPlayingId = currentPlayingTrackId ?: currentTrack?.id
    val playerTrackId = remember(homePlayer) { androidx.compose.runtime.derivedStateOf { homePlayer?.value?.currentTrack?.id } }
    val playingId: (() -> String?)? = remember(homePlayer) { homePlayer?.let { { playerTrackId.value } } }
    val recentState = homeViewModel?.listeningHistoryCard?.collectAsStateWithLifecycle()
    val artistState = homeViewModel?.mostListenedArtists?.collectAsStateWithLifecycle()
    val appColors = LocalAppColors.current
    val isDark = appColors.isDark

    val screenBg = appColors.scaffoldBackground
    val cardBg = appColors.cardBackground
    val cardBorderColor = appColors.cardBorder
    val textPrimaryColor = appColors.textPrimary
    val textMutedColor = appColors.textMuted

    val presentation = homeViewModel?.homePresentation?.collectAsStateWithLifecycle()?.value
    val nativeCards = presentation?.cards ?: homeViewModel?.serverCards?.collectAsStateWithLifecycle()?.value
        ?: remember(serverShelves) { serverShelves.map { HomeShelfPresentation("server_shelf_${it.id}", it, ShelfLoadStatus.SUCCESS) } }
    val artworkActive = LocalArtworkRequestsActive.current
    val aiRadioSeed = homeViewModel?.aiRadioSeed?.collectAsStateWithLifecycle(initialValue = null)
    val fallbackRadioSeed = homeViewModel?.heroSeedTrack?.collectAsStateWithLifecycle()
    val heroSeed = remember(aiRadioSeed, homePlayer, currentTrack, fallbackRadioSeed, heroSeedTrack) {
        androidx.compose.runtime.derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
            aiRadioSeed?.value ?: homePlayer?.value?.currentTrack ?: currentTrack
                ?: fallbackRadioSeed?.value ?: heroSeedTrack
        }
    }
    val heroPlaying = remember(homePlayer, isPlaying) {
        androidx.compose.runtime.derivedStateOf { homePlayer?.value?.isPlaying ?: isPlaying }
    }
    val heroLoading = remember(homePlayer, isRadioLoading) {
        androidx.compose.runtime.derivedStateOf { homePlayer?.value?.isLoading ?: isRadioLoading }
    }
    val heroRadioSession = remember(homePlayer, isRadioSession) {
        androidx.compose.runtime.derivedStateOf { homePlayer?.value?.isInfiniteRadio ?: isRadioSession }
    }
    LaunchedEffect(homeViewModel, listState, artworkActive) {
        if (homeViewModel == null) return@LaunchedEffect
        if (!artworkActive) { homeViewModel.setArtistSectionRelevant(false); return@LaunchedEffect }
        try {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { item ->
                val key = item.key.toString()
                key == "most_listened_artists"
            } }.distinctUntilChanged().collect(homeViewModel::setArtistSectionRelevant)
        } finally { homeViewModel.setArtistSectionRelevant(false) }
    }
    val homeView = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(homeViewModel, artworkActive, homeView) {
        if (artworkActive && homeViewModel != null) {
            homeView.awaitContentDraw { homeViewModel.onHomeFrameDrawn() }
        }
    }
    val profileVisible = homeViewModel?.profileShelfVisible?.collectAsStateWithLifecycle()?.value ?: true
    val resolvedProfile = (if (presentation != null) presentation.profile
        else homeViewModel?.profileShelf?.collectAsStateWithLifecycle()?.value ?: profileShelf)
        ?.takeIf { profileVisible }
    val cardsToShow = nativeCards
    val quickPicksKey = remember(cardsToShow) {
        cardsToShow.firstOrNull { it.shelf?.nativeKind() == NativeShelfKind.QUICK_PICKS }?.key
    }
    val hasMood = onPlayMoodRadio != null
    val hasProfile = resolvedProfile?.tracks?.isNotEmpty() == true
    val indexKeys = remember(cardsToShow, quickPicksKey, hasMood, hasProfile, hasRecent, landscape, hasArtists) {
        buildList {
            add("header_bar")
            add("hero_infinite_radio_card")
            if (hasRecent && !landscape) add("card_1_recently_played_grid")
            if (hasProfile) add("profile_shelf")
            if (hasArtists) add("most_listened_artists")
            for (card in cardsToShow) {
                add(card.key)
                if (hasMood && card.key == quickPicksKey) add("mood_radio")
            }
            if (hasMood && quickPicksKey == null) add("mood_radio")
        }
    }
    val cardsByKey = remember(cardsToShow) { cardsToShow.associateBy { it.key } }
    val configuration = LocalConfiguration.current
    val homeWidth = configuration.screenWidthDp.toFloat()
    PrefetchHomeArtwork(listState, indexKeys.size) { index ->
        when (val key = indexKeys.getOrNull(index)) {
            "hero_infinite_radio_card" -> {
                val (width, height) = if (landscape) landscapeHeroDimensions(homeWidth - 40f, hasRecent)
                    else (homeWidth.coerceAtMost(640f) - 40f) to 240f
                val hero = heroSeed.value?.let { HomeArtwork.Hero(it, homeArtSize(width.dp, height.dp)) }
                val recent = if (landscape && hasRecent) (recentState?.value?.tracks ?: pillsCardTracks)
                    .take(RECENTLY_PLAYED_CARD_LIMIT).map { recentHomeArt(it, false) } else emptyList()
                listOfNotNull(hero) + recent
            }
            "card_1_recently_played_grid" -> (recentState?.value?.tracks ?: pillsCardTracks)
                .take(RECENTLY_PLAYED_CARD_LIMIT).map { recentHomeArt(it, false) }
            "profile_shelf" -> resolvedProfile?.let { homeShelfArt(it, 0) }.orEmpty()
            "most_listened_artists" -> (artistState?.value ?: mostListenedArtists).firstOrNull()?.let { listOf(artistHomeArt(it)) }.orEmpty()
            "mood_radio" -> moodHomeArt(moodArtwork[MoodRadio.entries.first()].orEmpty())
            else -> cardsByKey[key]?.shelf?.let { homeShelfArt(it, 0) }.orEmpty()
        }
    }
    var reportedMoods by remember { mutableStateOf<List<MoodRadio>>(emptyList()) }
    val currentMoodDemand by rememberUpdatedState(onMoodArtworkDemand)
    LaunchedEffect(listState, artworkActive, hasMood, indexKeys) {
        if (!artworkActive || !hasMood) return@LaunchedEffect
        try {
            snapshotFlow {
                val visible = listState.layoutInfo.visibleItemsInfo
                val next = visible.firstOrNull()?.let {
                    upcomingHomeArtworkIndex(it.index, visible.last().index, listState.lastScrolledBackward, indexKeys.size)
                }
                if (reportedMoods.isNotEmpty()) reportedMoods
                else if (next?.let(indexKeys::getOrNull) == "mood_radio") listOf(MoodRadio.entries.first())
                else emptyList()
            }.collect { currentMoodDemand(it) }
        } finally { currentMoodDemand(emptyList()) }
    }
    val pageDemand = rememberHomePageDemand(listState, artworkActive, homeViewModel)

    ObserveHomeScroll(listState)

    androidx.compose.runtime.CompositionLocalProvider(com.example.ui.util.LocalHomeThumbnailLoading provides true) {
    com.example.ui.components.TabHeaderScaffold(
        modifier = modifier.fillMaxSize().background(screenBg),
        header = { HomeAppHeader(onOpenSettings = onOpenSettings, onOpenJam = onOpenJam, isJamActive = isJamActive) }
    ) { headerInsets ->
        val headerInset = headerInsets.calculateTopPadding()
        HomePullRefreshOverscrollLayout(
            isRefreshing = isRefreshing, onRefresh = onRefresh,
            modifier = Modifier.fillMaxSize().clipToBounds(), indicatorTopInset = headerInset
        ) { contentOffset ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp)
                .landscapeContentBounds(landscape, maxWidthDp = null)
                .then(pageDemand)
                .graphicsLayer {
                    translationY = contentOffset() + boundaryOffset()
                }
                .testTag("home_screen"),
            contentPadding = PaddingValues(top = headerInset, bottom = if (landscape) 140.dp else 180.dp)
        ) {
            // Greeting belongs to the scrolling feed, below the fixed app header.
            item(key = "header_bar", contentType = "greeting") {
                val profile = homeViewModel?.userProfile?.collectAsStateWithLifecycle()?.value ?: userProfile
                val locale = LocalConfiguration.current.locales[0]
                val firstName = profile?.name.orEmpty().trim().takeWhile { !it.isWhitespace() }
                    .ifEmpty { stringResource(R.string.home_listener) }
                    .lowercase(locale).replaceFirstChar { it.titlecase(locale) }
                val activeFontStyle = com.example.ui.theme.LocalAppFontStyle.current
                val greetingFont = remember(activeFontStyle) {
                    if (activeFontStyle == com.example.ui.theme.AppFontStyle.SYSTEM) {
                        FontFamily(Typeface.create("sans-serif-condensed", Typeface.BOLD))
                    } else {
                        activeFontStyle.fontFamily
                    }
                }
                val glowRadius = with(LocalDensity.current) { 9.dp.toPx() }
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp,
                        top = if (landscape) 8.dp else 12.dp, bottom = if (landscape) 8.dp else 12.dp)
                        .testTag("home_greeting")
                ) {
                    Text(
                        text = stringResource(R.string.home_greeting_format, greeting, firstName),
                        modifier = Modifier.padding(start = 8.dp).testTag("home_greeting_text"),
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontFamily = greetingFont,
                            fontWeight = FontWeight.Bold,
                            fontSize = 21.sp * 1.05f,
                            lineHeight = 28.sp,
                            letterSpacing = (-0.35).sp,
                            color = textPrimaryColor,
                            shadow = Shadow(appColors.primaryAccent.copy(alpha = if (isDark) 0.55f else 0.35f),
                                blurRadius = glowRadius)
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }


            // =========================================================================
            // 1. RESTORED INFINITE RADIO HERO CARD
            // Placement: First content card, below the app header and greeting, above every other card.
            // Visually rendered with edge-to-edge lightly blurred artwork, a prominent title,
            // and a radio-only glass button reflecting the actual radio session.
            // Always visible even when user has no listening history.
            // =========================================================================
            artworkItem(state = listState, key = "hero_infinite_radio_card", contentType = "hero", defaultVisible = true) {
                val effectiveHeroSeed = heroSeed.value
                val playing = if (playingId != null) playingId() else currentPlayingId
                val radioPlaying = heroPlaying.value
                val radioLoading = startingHomeRadio || heroLoading.value
                val radioSession = startingHomeRadio || heroRadioSession.value
                if (landscape) {
                    val history = if (hasRecent) recentState?.value else null
                    LandscapeHomeOverview(
                        seed = effectiveHeroSeed, currentPlayingId = playing, isPlaying = radioPlaying,
                        isLoading = radioLoading, isRadioSession = radioSession,
                        recentTracks = if (hasRecent) (history?.tracks ?: pillsCardTracks)
                            .takeIf { it.size >= RECENTLY_PLAYED_CARD_LIMIT }?.take(RECENTLY_PLAYED_CARD_LIMIT).orEmpty() else emptyList(),
                        onPlayRadio = { onPlayInfiniteRadio?.invoke(it) }, onTrackClick = onTrackClick)
                } else {
                InfiniteRadioHeroCard(
                    seedTrack = effectiveHeroSeed,
                    currentPlayingTrackId = playing,
                    isPlaying = radioPlaying,
                    isLoading = radioLoading,
                    isRadioSession = radioSession,
                    onPlayInfiniteRadio = { track ->
                        onPlayInfiniteRadio?.invoke(track)
                    }
                )
                }
            }

            // Admit the portrait grid once there are four distinct recorded tracks to fill it.
            if (hasRecent && !landscape) {
                artworkItem(state = listState, key = "card_1_recently_played_grid", contentType = "recent_grid") {
                    val history = recentState?.value
                    val pillsTracks = remember(history?.tracks, pillsCardTracks) {
                        (history?.tracks ?: pillsCardTracks).take(RECENTLY_PLAYED_CARD_LIMIT)
                    }
                    if (pillsTracks.size < RECENTLY_PLAYED_CARD_LIMIT) return@artworkItem
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = HomeShelfInset, vertical = 10.dp)
                            .testTag("home_recently_played_grid")
                    ) {
                        Text(
                            text = stringResource(R.string.recently_played),
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                                color = textPrimaryColor
                            )
                        )
                        HomeShelfSubtitle(stringResource(R.string.home_recently_played_subtitle), textMutedColor)
                        Spacer(modifier = Modifier.height(10.dp))

                        RecentTrackGrid(pillsTracks, 2, currentPlayingId, cardBorderColor,
                            textPrimaryColor, textMutedColor, onTrackClick, playingId, onToggleFavorite)
                    }
                }
            }

            // Placement is independent of the ViewModel's native -> profile -> artist fetch stages.
            // Independent shelf slots keep successful content and scroll anchors stable.
            if (resolvedProfile != null && resolvedProfile.tracks.isNotEmpty()) {
                artworkItem(state = listState, key = "profile_shelf", contentType = "server_song_shelf") {
                    val title = if (resolvedProfile.title == "Music for You") stringResource(R.string.music_for_you)
                        else resolvedProfile.title
                    val subtitle = if (resolvedProfile.subtitle.isBlank() || resolvedProfile.subtitle == "Based on your music preferences")
                        stringResource(R.string.music_for_you_subtitle)
                        else resolvedProfile.subtitle
                    val section = remember(resolvedProfile, title, subtitle) {
                        SectionState(title = title, subtitle = subtitle,
                            tracks = resolvedProfile.tracks, isLoaded = true)
                    }
                    SectionCardLayout(state = section, tracksPrepared = true,
                        currentPlayingId = currentPlayingId, playingId = playingId, cardBg = cardBg, cardBorderColor = cardBorderColor,
                        textPrimaryColor = textPrimaryColor, textMutedColor = textMutedColor, onTrackClick = onTrackClick,
                        onToggleFavorite = onToggleFavorite)
                }
            }

            if (hasArtists) {
                artworkItem(state = listState, key = "most_listened_artists", contentType = "artist_shelf") {
                    val artists = artistState?.value ?: mostListenedArtists
                    val enrichArtists = optionalShelvesVisible
                    if (artists.isEmpty()) return@artworkItem
                    val visibleArtists = remember(artists) {
                        artists.take(15)
                    }
                    val artistListState = rememberLazyListState()
                    ObserveHomeScroll(artistListState)
                    PrefetchHomeArtwork(artistListState, visibleArtists.size) { index ->
                        visibleArtists.getOrNull(index)?.let { listOf(artistHomeArt(it)) }.orEmpty()
                    }
                    Column(Modifier.fillMaxWidth().padding(top = 22.dp).testTag("home_most_listened_artists")) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = HomeShelfInset)) {
                            Text(
                                stringResource(R.string.most_listened_artists),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = textPrimaryColor
                            )
                            HomeShelfSubtitle(stringResource(R.string.home_most_listened_artists_subtitle), textMutedColor)
                        }
                        Spacer(Modifier.height(12.dp))
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val cardWidth = (maxWidth - 56.dp).coerceIn(0.dp, 400.dp)
                            LazyRow(
                                modifier = Modifier.testTag("most_listened_artist_row"),
                                state = artistListState,
                                contentPadding = PaddingValues(horizontal = HomeShelfInset),
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                itemsIndexed(visibleArtists, key = { _, artist -> artist.browseId.ifBlank { artist.name } },
                                    contentType = { _, _ -> "artist_card" }) { _, artist ->
                                    VisibleItemArtwork(artistListState, artist.browseId.ifBlank { artist.name }) {
                                        MostListenedArtistCard(
                                            artist = artist,
                                            portraitsReady = enrichArtists,
                                            onPlayRadio = onPlayArtistRadio,
                                            onOpenArtist = onOpenArtist,
                                            modifier = Modifier.width(cardWidth)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            for (card in cardsToShow) {
                artworkItem(state = listState, key = card.key, contentType = "server_song_shelf") {
                    when (card.status) {
                        ShelfLoadStatus.LOADING, ShelfLoadStatus.SUCCESS -> {
                            val shelf = card.shelf
                            val section = remember(card) { SectionState(title = shelf?.title.orEmpty(), subtitle = shelf?.subtitle.orEmpty(),
                                tracks = shelf?.tracks.orEmpty(), isLoaded = card.status == ShelfLoadStatus.SUCCESS,
                                isLoading = card.status == ShelfLoadStatus.LOADING) }
                            val resolveSongCovers = remember(shelf) { shelf?.requiresSongArtwork() == true }
                            SectionCardLayout(state = section, tracksPrepared = true,
                                currentPlayingId = currentPlayingId, playingId = playingId, cardBg = cardBg, cardBorderColor = cardBorderColor,
                                textPrimaryColor = textPrimaryColor, textMutedColor = textMutedColor, onTrackClick = onTrackClick,
                                onShuffleQuickPicks = onShuffleQuickPicks,
                                onToggleFavorite = onToggleFavorite,
                                shelfItems = shelf?.items.orEmpty(), onOpenCatalog = onOpenCatalog,
                                nativeKind = remember(shelf) { shelf?.nativeKind() ?: NativeShelfKind.STANDARD },
                                resolveSongCovers = resolveSongCovers,
                                artworkContext = if (resolveSongCovers) remember(userProfile, shelf) {
                                    com.example.data.remote.songArtworkContext()
                                } else "")
                        }
                        ShelfLoadStatus.EMPTY, ShelfLoadStatus.ERROR -> Unit
                    }
                }
                if (card.key == quickPicksKey && onPlayMoodRadio != null) {
                    moodRadioItem(listState, startingMood, moodRadioFailed, moodArtwork,
                        textPrimaryColor, textMutedColor, onPlayMoodRadio) { reportedMoods = it }
                }
            }
            if (quickPicksKey == null && onPlayMoodRadio != null) {
                moodRadioItem(listState, startingMood, moodRadioFailed, moodArtwork,
                        textPrimaryColor, textMutedColor, onPlayMoodRadio) { reportedMoods = it }
            }

        }
        }
    }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.moodRadioItem(
    homeList: LazyListState, startingMood: MoodRadio?, failed: Boolean, artwork: Map<MoodRadio, List<String>>,
    titleColor: Color, secondaryColor: Color, onPlay: (MoodRadio) -> Unit, onDemand: (List<MoodRadio>) -> Unit
) {
    artworkItem(homeList, "mood_radio", "mood_radio") {
        val moodList = rememberLazyListState()
        ObserveHomeScroll(moodList)
        MoodRadioShelf(moodList, HomeShelfInset, startingMood, failed, titleColor, secondaryColor, onPlay, artwork, onDemand)
    }
}

/** Ask for one page near the tail and promote that flight when the tail is visible.
 * Layout changes alone never start a chain of requests. */
@Composable
private fun rememberHomePageDemand(state: LazyListState, active: Boolean, feed: HomeViewModel?): Modifier {
    val forward = remember(state) { mutableStateOf(false) }
    val connection = remember(state) { object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.UserInput) {
                val delta = if (consumed.y != 0f) consumed.y else available.y
                if (delta != 0f) forward.value = delta < 0f
            }
            return Offset.Zero
        }
        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            forward.value = false
            return Velocity.Zero
        }
    } }
    val shelfCount = feed?.revealedShelfCount?.collectAsStateWithLifecycle()
    LaunchedEffect(state, active, feed) {
        if (!active || feed == null) return@LaunchedEffect
        val demand = HomePageDemand()
        var retry: kotlinx.coroutines.Job? = null
        var retryCount: Int? = null
        data class Viewport(val forward: Boolean, val total: Int, val remaining: Int?, val position: Long)
        snapshotFlow {
            val layout = state.layoutInfo
            val remaining = layout.visibleItemsInfo.lastOrNull()?.let { layout.totalItemsCount - 1 - it.index }
            val position = (state.firstVisibleItemIndex.toLong() shl 32) + state.firstVisibleItemScrollOffset
            Viewport(forward.value, shelfCount?.value ?: 0, remaining, position)
        }.collect { (movingForward, total, remaining, position) ->
            // Leaving the tail or receiving a real shelf ends demand for the failed cursor.
            if (remaining == null || remaining > 1 || (retryCount?.let { total > it } == true)) {
                retry?.cancel()
                retry = null
            }
            val request = demand.update(movingForward, total, remaining, position) ?: return@collect
            val visibleTail = request.priority == HomePageDemand.Priority.VISIBLE
            val flight = feed.requestUpcomingHomePage(visibleTail, request.afterAppend)
            if (visibleTail && retry?.isActive != true) {
                retryCount = total
                retry = launch {
                    flight.join()
                    feed.retryVisibleHomePage()
                }
            }
        }
    }
    return Modifier.nestedScroll(connection)
}

@Composable
private fun LandscapeHomeOverview(seed: MusicTrack?, currentPlayingId: String?, isPlaying: Boolean,
    isLoading: Boolean, isRadioSession: Boolean, recentTracks: List<MusicTrack>,
    onPlayRadio: (MusicTrack?) -> Unit, onTrackClick: (MusicTrack, List<MusicTrack>) -> Unit) {
    val colors = LocalAppColors.current
    val visibleRecents = remember(recentTracks) { recentTracks.take(RECENTLY_PLAYED_CARD_LIMIT) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp)
        .testTag("landscape_home_overview")) {
        val (heroWidthDp, heroHeightDp) = landscapeHeroDimensions(maxWidth.value, hasRecents = visibleRecents.isNotEmpty())
        val heroWidth = heroWidthDp.dp
        val heroHeight = heroHeightDp.dp
        val radio: @Composable () -> Unit = {
            InfiniteRadioHeroCard(seed, currentPlayingId, isPlaying, isLoading, onPlayRadio,
                modifier = Modifier.width(heroWidth), isRadioSession = isRadioSession,
                contentPadding = PaddingValues(0.dp), compactLayout = true, cardHeight = heroHeight)
        }
        if (visibleRecents.isEmpty()) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) { radio() }
        else Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            radio()
            Column(Modifier.weight(1f).heightIn(min = heroHeight).testTag("landscape_recent_grid"),
                verticalArrangement = Arrangement.Center) {
                Text(stringResource(R.string.recently_played), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold,
                    fontSize = 18.sp, color = colors.textPrimary))
                HomeShelfSubtitle(stringResource(R.string.home_recently_played_subtitle), colors.textMuted)
                Spacer(Modifier.height(10.dp))
                RecentTrackGrid(visibleRecents, 2, currentPlayingId, colors.cardBorder,
                    colors.textPrimary, colors.textMuted, onTrackClick, onToggleFavorite = null)
            }
        }
    }
}

/** Preserve item keys/geometry while admitting image work only for the visible viewport. */
private fun androidx.compose.foundation.lazy.LazyListScope.artworkItem(
    state: LazyListState, key: String, contentType: String, defaultVisible: Boolean = false,
    itemContent: @Composable androidx.compose.foundation.lazy.LazyItemScope.() -> Unit
) {
    item(key = key, contentType = contentType) {
        VisibleItemArtwork(state, key, defaultVisible) {
            com.example.performance.BackgroundWorkCoordinator.traceSection("Home row composition") { itemContent() }
        }
    }
}

/** Tracks visibility without observing pixel scroll offsets in descendant composition. */
@Composable
internal fun VisibleItemArtwork(state: LazyListState, key: String,
    defaultVisible: Boolean = false, content: @Composable () -> Unit) {
    val parentActive = LocalArtworkRequestsActive.current
    val parentEffects = com.example.ui.components.LocalVisualEffectsActive.current
    val inViewport by remember(state, key, defaultVisible) {
        androidx.compose.runtime.derivedStateOf {
            val layout = state.layoutInfo
            (defaultVisible && layout.visibleItemsInfo.isEmpty()) || layout.visibleItemsInfo.any { item ->
                item.key == key && item.offset + item.size > layout.viewportStartOffset && item.offset < layout.viewportEndOffset
            }
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalArtworkRequestsActive provides (parentActive && inViewport),
        com.example.ui.components.LocalVisualEffectsActive provides (parentEffects && inViewport), content = content)
}

@Composable
internal fun isHomeTrackSelected(id: String, fallback: String?, playingId: (() -> String?)?): Boolean {
    if (playingId == null) return fallback == id
    val selected by remember(id, playingId) { androidx.compose.runtime.derivedStateOf { playingId() == id } }
    return selected
}

@Composable
private fun HomeShelfSubtitle(text: String, color: Color) {
    Text(text, modifier = Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall,
        color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

private val HomeShelfInset = 20.dp
internal val HomeSquareCardSize = 163.2.dp

@Composable
private fun RecentTrackGrid(
    tracks: List<MusicTrack>,
    columns: Int,
    playing: String?,
    artworkPlaceholder: Color,
    foreground: Color,
    muted: Color,
    play: (MusicTrack, List<MusicTrack>) -> Unit,
    playingId: (() -> String?)? = null,
    onToggleFavorite: ((MusicTrack) -> Unit)? = null
) {
    val columnsGap = Arrangement.spacedBy(8.dp)
    val rowCount = (tracks.size + columns - 1) / columns
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        repeat(rowCount) { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = columnsGap) {
                repeat(columns) { column ->
                    val track = tracks.getOrNull(row * columns + column)
                    if (track == null) Spacer(Modifier.weight(1f)) else HomeShelfTrackRow(
                        track = track,
                        isPlaying = isHomeTrackSelected(track.id, playing, playingId),
                        artworkPlaceholder = artworkPlaceholder,
                        textPrimaryColor = foreground,
                        textMutedColor = muted,
                        modifier = Modifier.weight(1f),
                        showMenuButton = true,
                        onToggleFavorite = onToggleFavorite
                    ) { play(track, tracks) }
                }
            }
        }
    }
}

private fun homeShelfSubtitleResource(title: String, kind: NativeShelfKind, items: List<ServerHomeItem>): Int {
    val heading = HomeShelfIdentity.title(title)
    return when {
        kind == NativeShelfKind.QUICK_PICKS -> R.string.home_quick_picks_subtitle
        kind == NativeShelfKind.MUSIC_VIDEOS || heading == "music videos" || heading == "new music videos" ->
            R.string.home_music_videos_subtitle
        heading == "trending" || heading.startsWith("trending ") -> R.string.home_trending_subtitle
        items.isNotEmpty() && items.all { it is ServerHomeItem.Album } -> R.string.home_albums_subtitle
        items.isNotEmpty() && items.all { it is ServerHomeItem.Playlist } -> R.string.home_playlists_subtitle
        else -> R.string.home_catalog_shelf_subtitle
    }
}

/**
 * Standard horizontal shelf layout for home cards with skeleton placeholder loader support.
 */
@Composable
fun SectionCardLayout(
    state: SectionState,
    currentPlayingId: String?,
    cardBg: Color,
    cardBorderColor: Color,
    textPrimaryColor: Color,
    textMutedColor: Color,
    onTrackClick: (MusicTrack, List<MusicTrack>) -> Unit,
    tracksPrepared: Boolean = false,
    shelfItems: List<ServerHomeItem> = emptyList(),
    onOpenCatalog: (CatalogDestination) -> Unit = {},
    nativeKind: NativeShelfKind = NativeShelfKind.STANDARD,
    resolveSongCovers: Boolean = false,
    artworkContext: String = "",
    playingId: (() -> String?)? = null,
    onShuffleQuickPicks: (MusicTrack, List<MusicTrack>) -> Unit = onTrackClick,
    onToggleFavorite: ((MusicTrack) -> Unit)? = null
) {
    // If no verified tracks and not loading, completely hide the entire shelf
    if (!state.isLoading && state.tracks.isEmpty() && shelfItems.isEmpty()) {
        return
    }

    val quickPicks = nativeKind == NativeShelfKind.QUICK_PICKS
    val safeTracks = remember(state.tracks, tracksPrepared, quickPicks) {
        if (tracksPrepared) state.tracks else
            state.tracks.distinctBy { it.id }.take(
                if (quickPicks) QUICK_PICKS_TRACK_LIMIT else com.example.recommendation.HomeRecommendationPolicy.MAX_SHELF_TRACKS
            )
    }
    val shelfListState = rememberLazyListState()
    ObserveHomeScroll(shelfListState)
    val prefetchCount = when (nativeKind) {
        NativeShelfKind.QUICK_PICKS -> (safeTracks.size.coerceAtMost(QUICK_PICKS_TRACK_LIMIT) + QUICK_PICKS_ROWS - 1) / QUICK_PICKS_ROWS
        NativeShelfKind.MUSIC_VIDEOS -> shelfItems.count { it is ServerHomeItem.Song }
        else -> shelfItems.size.takeIf { it > 0 } ?: safeTracks.size
    }
    PrefetchHomeArtwork(shelfListState, prefetchCount) { index ->
        when (nativeKind) {
            NativeShelfKind.QUICK_PICKS -> safeTracks.drop(index * QUICK_PICKS_ROWS).take(QUICK_PICKS_ROWS)
                .map { recentHomeArt(it, true) }
            NativeShelfKind.MUSIC_VIDEOS -> shelfItems.asSequence().filterIsInstance<ServerHomeItem.Song>().drop(index).firstOrNull()?.let {
                val size = homeArtSize(224.dp, 126.dp)
                listOf(HomeArtwork.Cover(it.landscapeThumbnail.ifBlank { it.track.coverUrl }, size, size.width))
            }.orEmpty()
            else -> homeCardArt(safeTracks, shelfItems, resolveSongCovers, index)
        }
    }
    val showShuffle = quickPicks && safeTracks.isNotEmpty()
    val contentInset = HomeShelfInset
    Column(modifier = Modifier.fillMaxWidth().padding(top = 22.dp)
        .testTag(if (quickPicks) "native_quick_picks_shelf" else "home_shelf")) {
        Row(
            modifier = Modifier.padding(horizontal = contentInset),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(if (showShuffle) Modifier.weight(1f) else Modifier) {
                if (state.isLoading && state.title.isBlank()) {
                    Box(Modifier.width(148.dp).height(22.dp)
                        .clip(RoundedCornerShape(4.dp)).then(rememberShimmerBackground()).testTag("home_shelf_heading_loading"))
                } else {
                    Text(
                        text = localizedCatalogText(state.title),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            color = textPrimaryColor
                        )
                    )
                    val subtitle = localizedCatalogText(state.subtitle).ifBlank {
                        stringResource(remember(state.title, nativeKind, shelfItems) {
                            homeShelfSubtitleResource(state.title, nativeKind, shelfItems)
                        })
                    }
                    HomeShelfSubtitle(subtitle, textMutedColor)
                }
            }
            if (showShuffle) {
                IconButton(
                    onClick = {
                        val queue = safeTracks.take(QUICK_PICKS_TRACK_LIMIT).shuffled()
                        onShuffleQuickPicks(queue.first(), queue)
                    },
                    modifier = Modifier.testTag("native_quick_picks_shuffle")
                ) {
                    Icon(
                        Icons.Default.Shuffle,
                        contentDescription = stringResource(R.string.home_quick_picks_shuffle),
                        modifier = Modifier.size(20.dp),
                        tint = textPrimaryColor
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        if (state.isLoading && state.tracks.isEmpty() && shelfItems.isEmpty()) {
            SectionShimmerRow(contentInset = contentInset)
        } else if (quickPicks) {
            QuickPicksRow(safeTracks, shelfListState, currentPlayingId, cardBorderColor,
                textPrimaryColor, textMutedColor, contentInset, onTrackClick, playingId, onToggleFavorite)
        } else if (nativeKind == NativeShelfKind.MUSIC_VIDEOS) {
            NativeMusicVideoRow(remember(shelfItems) { shelfItems.filterIsInstance<ServerHomeItem.Song>() }, safeTracks, shelfListState, currentPlayingId,
                cardBg, cardBorderColor, textPrimaryColor, textMutedColor, contentInset, onTrackClick, playingId, onToggleFavorite)
        } else if (state.tracks.isNotEmpty() || shelfItems.isNotEmpty()) {
            LazyRow(
                state = shelfListState,
                contentPadding = PaddingValues(horizontal = contentInset),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (shelfItems.isNotEmpty()) itemsIndexed(shelfItems, key = { _, item -> item.key }, contentType = { _, _ -> "home_item" }) { _, item ->
                    VisibleItemArtwork(shelfListState, item.key) {
                        when (item) {
                            is ServerHomeItem.Song -> {
                                val cover = if (resolveSongCovers) com.example.ui.util.rememberNativeSongArtworkRequest(
                                    item.track, item.squareSongThumbnail, artworkContext, landscapeThumbnail = item.landscapeThumbnail) else null
                                ShelfTrackCard(item.track, isHomeTrackSelected(item.track.id, currentPlayingId, playingId),
                                    cardBg, cardBorderColor, textPrimaryColor, textMutedColor, cover,
                                    landscapeCard = resolveSongCovers, onToggleFavorite = onToggleFavorite) { onTrackClick(item.track, safeTracks) }
                            }
                            is ServerHomeItem.Album -> ShelfContentCard(item.album.title,
                                item.subtitle.ifBlank { item.album.artists.joinToString { it.name } },
                                rememberOptimizedImageRequest(item.album.image, com.example.ui.util.ImageConfig.RECOMMENDATION_CARD_SIZE,
                                    crossfadeEnabled = false, preferStableArtwork = true), false,
                                cardBg, cardBorderColor, textPrimaryColor, textMutedColor,
                                playTarget = CollectionPlaybackTarget.Catalog(CatalogDestination.Album(item.album))) { onOpenCatalog(CatalogDestination.Album(item.album)) }
                            is ServerHomeItem.Playlist -> ShelfContentCard(item.playlist.title, item.subtitle,
                                rememberOptimizedImageRequest(item.playlist.image, com.example.ui.util.ImageConfig.RECOMMENDATION_CARD_SIZE,
                                    crossfadeEnabled = false, preferStableArtwork = true), false,
                                cardBg, cardBorderColor, textPrimaryColor, textMutedColor,
                                playTarget = CollectionPlaybackTarget.Catalog(CatalogDestination.Playlist(item.playlist))) { onOpenCatalog(CatalogDestination.Playlist(item.playlist)) }
                        }
                    }
                }
                else
                itemsIndexed(safeTracks, key = { _, track -> track.id }, contentType = { _, _ -> "home_track" }) { _, track ->
                    VisibleItemArtwork(shelfListState, track.id) {
                        ShelfTrackCard(
                            track = track,
                            isPlaying = isHomeTrackSelected(track.id, currentPlayingId, playingId),
                            cardBg = cardBg,
                            cardBorderColor = cardBorderColor,
                            textPrimaryColor = textPrimaryColor,
                            textMutedColor = textMutedColor,
                            artworkRequest = if (resolveSongCovers) com.example.ui.util.rememberNativeSongArtworkRequest(track, "", artworkContext) else null,
                            landscapeCard = resolveSongCovers,
                            onToggleFavorite = onToggleFavorite,
                            onClick = { onTrackClick(track, safeTracks) }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomeShelfTrackRow(
    track: MusicTrack,
    isPlaying: Boolean,
    artworkPlaceholder: Color,
    textPrimaryColor: Color,
    textMutedColor: Color,
    modifier: Modifier = Modifier,
    quickPick: Boolean = false,
    showMenuButton: Boolean = false,
    onToggleFavorite: ((MusicTrack) -> Unit)? = null,
    onClick: () -> Unit
) {
    val playingAccent = if (isPlaying) rememberAccentLabel() else null
    val scrollTitle = !quickPick && LocalVisualEffectsActive.current
    val haptic = LocalHapticFeedback.current
    var menuOpen by remember(track.id) { mutableStateOf(false) }

    Row(
        modifier = modifier
            .height(HomeShelfTrackHeight)
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    menuOpen = true
                }
            )
            .padding(end = if (showMenuButton && !quickPick) 0.dp else 8.dp)
            .testTag("habit_pill_${track.id}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(52.dp)
                .height(if (quickPick) 52.dp else HomeShelfTrackHeight)
                .clip(if (quickPick) RoundedCornerShape(8.dp)
                    else RoundedCornerShape(topStart = 10.dp, bottomStart = 10.dp))
                .background(artworkPlaceholder.copy(alpha = 0.25f))
        ) {
            AsyncImage(
                model = rememberOptimizedImageRequest(track = track, targetSize = 100,
                    crossfadeEnabled = false, preferStableArtwork = true),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            if (isPlaying) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.40f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Equalizer,
                        contentDescription = "Playing",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp).brandGradientMask(playingAccent)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(if (quickPick) 12.dp else 10.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = localizedCatalogText(homeTrackTitle(track)),
                modifier = if (scrollTitle) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier,
                fontWeight = if (quickPick) FontWeight.SemiBold else FontWeight.Bold,
                fontSize = if (quickPick) 16.sp else 13.sp,
                color = if (playingAccent == null) textPrimaryColor else Color.Unspecified,
                style = if (playingAccent == null) LocalTextStyle.current else LocalTextStyle.current.copy(brush = playingAccent.brush()),
                maxLines = 1,
                softWrap = false,
                overflow = if (scrollTitle) TextOverflow.Clip else TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = localizedCatalogText(track.artist),
                fontSize = if (quickPick) 14.sp else 11.sp,
                color = textMutedColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (showMenuButton) {
            IconButton(
                onClick = { menuOpen = true },
                modifier = Modifier
                    .size(if (quickPick) 32.dp else 28.dp)
                    .testTag("home_track_menu_${track.id}")
            ) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "Track options for ${track.title}",
                    tint = textMutedColor,
                    modifier = Modifier.size(if (quickPick) 18.dp else 16.dp)
                )
            }
        }
    }

    if (menuOpen) {
        TrackActionMenuPopup(
            track = track,
            onDismiss = { menuOpen = false },
            onToggleFavorite = onToggleFavorite
        )
    }
}

@Composable
fun SectionShimmerRow(shimmerBrush: Brush? = null, contentInset: Dp = HomeShelfInset) {
    val background = if (shimmerBrush != null) Modifier.background(shimmerBrush) else rememberShimmerBackground()
    LazyRow(
        contentPadding = PaddingValues(horizontal = contentInset),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        userScrollEnabled = false
    ) {
        items(4, key = { index -> "shimmer_col_$index" }) {
            Column(modifier = Modifier.width(163.2.dp)) {
                Box(
                    modifier = Modifier
                        .size(HomeSquareCardSize)
                        .clip(RoundedCornerShape(14.dp))
                        .then(background)
                )
                Spacer(modifier = Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .width(100.dp)
                        .height(14.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .then(background)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .width(70.dp)
                        .height(10.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .then(background)
                )
            }
        }
    }
}

@Composable
fun ShelfTrackCard(
    track: MusicTrack,
    isPlaying: Boolean,
    cardBg: Color = if (LocalAppColors.current.isDark) Color(0xFF18181B) else Color(0xFFFFFFFF),
    cardBorderColor: Color = if (LocalAppColors.current.isDark) Color(0xFF27272A) else Color(0xFFE4E4E7),
    textPrimaryColor: Color = if (LocalAppColors.current.isDark) Color(0xFFFFFFFF) else Color(0xFF09090B),
    textMutedColor: Color = if (LocalAppColors.current.isDark) Color(0xFFA1A1AA) else Color(0xFF71717A),
    artworkRequest: coil.request.ImageRequest? = null,
    landscapeCard: Boolean = false,
    modifier: Modifier = Modifier,
    onToggleFavorite: ((MusicTrack) -> Unit)? = null,
    onClick: () -> Unit
) {
    val title = homeTrackTitle(track)
    ShelfContentCard(title, track.artist,
        artworkRequest ?: rememberOptimizedImageRequest(track = track, targetSize = com.example.ui.util.ImageConfig.RECOMMENDATION_CARD_SIZE,
            crossfadeEnabled = false, preferStableArtwork = true), isPlaying,
        cardBg, cardBorderColor, textPrimaryColor, textMutedColor, artworkDescription = title,
        artworkContentScale = artworkRequest?.let { com.example.ui.util.nativeSongArtworkContentScale(it) } ?: ContentScale.Crop,
        landscapeCard = landscapeCard,
        modifier = modifier,
        track = track,
        onToggleFavorite = onToggleFavorite,
        onClick = onClick)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ShelfContentCard(title: String, subtitle: String, artwork: coil.request.ImageRequest, isPlaying: Boolean,
    cardBg: Color, cardBorderColor: Color, textPrimaryColor: Color, textMutedColor: Color,
    artworkDescription: String = title, artworkContentScale: ContentScale = ContentScale.Crop,
    landscapeCard: Boolean = false, modifier: Modifier = Modifier,
    playTarget: CollectionPlaybackTarget? = null,
    track: MusicTrack? = null,
    onToggleFavorite: ((MusicTrack) -> Unit)? = null,
    onClick: () -> Unit) {
    val appColors = LocalAppColors.current
    val playingAccent = if (isPlaying) rememberAccentLabel() else null
    val artworkWidth = if (landscapeCard) 224.dp else HomeSquareCardSize
    val artworkHeight = if (landscapeCard) 126.dp else HomeSquareCardSize
    val displayTitle = localizedCatalogText(title)
    val displayArtworkDescription = if (artworkDescription == title) displayTitle else localizedCatalogText(artworkDescription)
    val haptic = LocalHapticFeedback.current
    val supportsMenu = track != null || playTarget != null
    var menuOpen by remember(track?.id, playTarget?.key, title) { mutableStateOf(false) }
    val openMenu: (() -> Unit)? = if (supportsMenu) {
        {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            menuOpen = true
        }
    } else null

    Column(
        modifier = modifier
            .width(artworkWidth)
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(onClick = onClick, onLongClick = openMenu)
    ) {
        Box(
            modifier = Modifier
                .size(artworkWidth, artworkHeight)
                .clip(RoundedCornerShape(14.dp))
                .background(cardBg)
                .border(
                    if (isPlaying) BorderStroke(1.dp, appColors.accentBrush(alpha = .94f))
                    else BorderStroke(1.dp, cardBorderColor),
                    RoundedCornerShape(14.dp)
                )
        ) {
            AsyncImage(
                model = artwork,
                contentDescription = displayArtworkDescription,
                contentScale = artworkContentScale,
                modifier = Modifier.fillMaxSize()
            )

            if (isPlaying) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.40f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Equalizer,
                        contentDescription = "Playing",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp).brandGradientMask(playingAccent)
                    )
                }
            }
            if (playTarget != null) CollectionTargetPlayButton(displayTitle, playTarget, Modifier.align(Alignment.BottomEnd))
        }

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = displayTitle,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = if (playingAccent == null) textPrimaryColor else Color.Unspecified,
            style = if (playingAccent == null) LocalTextStyle.current else LocalTextStyle.current.copy(brush = playingAccent.brush()),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.combinedClickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
                onClick = onClick,
                onLongClick = openMenu
            )
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = localizedCatalogText(subtitle),
            fontSize = 11.sp,
            color = textMutedColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }

    if (menuOpen) {
        if (track != null) {
            TrackActionMenuPopup(
                track = track,
                onDismiss = { menuOpen = false },
                onToggleFavorite = onToggleFavorite
            )
        } else if (playTarget != null) {
            CollectionActionMenuPopup(
                title = title,
                subtitle = subtitle,
                artwork = artwork,
                target = playTarget,
                onDismiss = { menuOpen = false }
            )
        }
    }
}

@Composable
private fun rememberGreeting(): String {
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    return when (hour) {
        in 5..11 -> stringResource(R.string.home_good_morning)
        in 12..16 -> stringResource(R.string.home_good_afternoon)
        in 17..22 -> stringResource(R.string.home_good_evening)
        else -> stringResource(R.string.home_late_night)
    }
}

/**
 * Backward-compatible wrapper for test suites and shelf previews.
 */
@Composable
fun QuickPickCard(
    track: MusicTrack,
    isPlaying: Boolean = false,
    onClick: () -> Unit = {}
) {
    ShelfTrackCard(
        track = track,
        isPlaying = isPlaying,
        onClick = onClick
    )
}

