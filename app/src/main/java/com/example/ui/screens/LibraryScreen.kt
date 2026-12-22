package com.example.ui.screens

import com.example.R

import androidx.compose.ui.res.stringResource

import android.content.res.Configuration
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import com.example.ui.util.landscapeContentBounds
import com.example.ui.util.landscapePlaylistColumns
import com.example.ui.util.landscapePlaylistTileWidth
import com.example.ui.util.landscapeSafeHorizontalPadding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import com.example.ui.components.bouncyOverscroll
import com.example.ui.components.xtremeLiquidGlassBackground
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Download
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.LaunchedEffect
import com.example.downloads.OfflineDownloads
import com.example.downloads.observeSavedCount
import com.example.downloads.DownloadStatus
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import com.example.ui.components.TrackListItem
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.bouncyClickable
import com.example.ui.theme.liquidGlassButton
import com.example.ui.theme.liquidGlassCard
import com.example.ui.theme.liquidGlassPill
import com.example.ui.util.ImageConfig
import com.example.ui.util.rememberPlaylistCoverRequest
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.local.PlaylistEntity
import com.example.data.model.MusicTrack
import com.example.data.model.CollectionPlaybackTarget
import com.example.downloads.playableSavedTracks
import com.example.downloads.playableQueue
import com.example.ui.components.CollectionCardPlayButton
import com.example.ui.components.LocalCollectionPlayback
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import com.example.playback.PlayerUiState
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.accentBrush
import com.example.ui.theme.accentContentMask
import com.example.ui.theme.onAccentGradient
import com.example.ui.theme.clearGlassFrame
import com.example.ui.theme.clearGlassRim
import com.example.ui.theme.clearGlassLabelBrush
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.XtremeBorder
import com.example.ui.theme.XtremeCard
import com.example.ui.theme.XtremeCyan
import com.example.ui.theme.XtremeGradients
import com.example.ui.theme.XtremeGreen
import com.example.ui.theme.XtremeLightBlue
import com.example.ui.theme.XtremePurple
import com.example.ui.theme.XtremeRose

@Composable
internal fun LibraryScreen(
    favoriteTracks: List<MusicTrack>,
    playlists: List<PlaylistEntity>,
    playerUiState: PlayerUiState? = null,
    currentPlayingTrackId: String? = null,
    isDarkMode: Boolean = false,
    onTrackClick: (MusicTrack, List<MusicTrack>) -> Unit,
    onToggleFavorite: (MusicTrack) -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    onCreatePlaylistClick: () -> Unit,
    onImportPlaylistClick: () -> Unit = {},
    onOpenArtist: (com.example.data.repository.CatalogArtist) -> Unit = {},
    favoriteTracksState: kotlinx.coroutines.flow.StateFlow<List<MusicTrack>>? = null,
    favoriteCount: Int = favoriteTracks.size,
    onPlayLikedSongs: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    onPlayDownloadedTrack: suspend (OfflineDownloads, MusicTrack, List<MusicTrack>) -> Boolean = { store, selected, queue ->
        val offline = store.playableQueue(queue)
        val track = offline.firstOrNull { it.id == selected.id }
        if (track != null) onTrackClick(track, offline)
        track != null
    },
    downloadStore: OfflineDownloads = OfflineDownloads.get(LocalContext.current),
    onPrepareDownloads: (suspend (OfflineDownloads) -> Boolean)? = null,
    pulseProfile: kotlinx.coroutines.flow.StateFlow<com.example.data.local.UserProfile>? = null,
    pulseVisible: Boolean = true,
    pulseDockHeightPx: androidx.compose.runtime.State<Int>? = null,
    onPlayPulse: (MusicTrack, List<MusicTrack>) -> Unit = onTrackClick,
    onSavePulsePlaylist: (suspend (String, String, List<MusicTrack>) -> Long)? = null,
    onPlayLocal: (MusicTrack, List<MusicTrack>) -> Unit = onTrackClick,
    onQueueLocal: (MusicTrack, Boolean) -> Unit = { _, _ -> },
    onAddLocalToPlaylist: (Long, MusicTrack) -> Unit = { _, _ -> },
    onCreateSmartPlaylist: (() -> Unit)? = null,
    smartRules: Map<Long, com.example.data.local.SmartRules> = emptyMap(),
    playlistCounts: Map<Long, Int> = emptyMap()
) {
    val localLibraryState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var selectedTab by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("Playlists", stringResource(R.string.library_tab_recap), "Local files")
    var likedOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var downloadsOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val downloadsScroll = rememberLazyListState()
    var period by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(com.example.data.local.ListeningPeriod.WEEKLY) }
    val statsScroll = rememberLazyListState()
    var pulseOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val likedScroll = rememberLazyListState()
    val playScope = rememberCoroutineScope()
    val context = LocalContext.current
    var preparingDownloads by remember { mutableStateOf(false) }
    if (pulseOpen && onSavePulsePlaylist != null) {
        AiPulseRoute(period, pulseVisible, pulseProfile, onPlayPulse, onSavePulsePlaylist,
            onClose = { pulseOpen = false }, dockHeightPx = pulseDockHeightPx)
        return
    }
    if (downloadsOpen) {
        androidx.activity.compose.BackHandler { downloadsOpen = false }
        val openedFavorites = favoriteTracksState?.collectAsStateWithLifecycle()?.value ?: favoriteTracks
        val likedIds = remember(openedFavorites) { openedFavorites.mapTo(mutableSetOf()) { it.id } }
        LibraryDownloadsScreen(onBackClick = { downloadsOpen = false },
            onPlayTrack = { track, queue -> onPlayDownloadedTrack(downloadStore, track, queue) },
            onToggleFavorite = onToggleFavorite, currentPlayingTrackId = currentPlayingTrackId ?: playerUiState?.currentTrack?.id,
            store = downloadStore, listState = downloadsScroll, likedIds = likedIds)
        return
    }
    if (likedOpen) {
        androidx.activity.compose.BackHandler { likedOpen = false }
        val openedFavorites = favoriteTracksState?.collectAsStateWithLifecycle()?.value ?: favoriteTracks
        val likedTitle = stringResource(R.string.liked_songs)
        val liked by androidx.compose.runtime.produceState<com.example.data.local.PlaylistWithTracks?>(null, openedFavorites, likedTitle) {
            value = kotlinx.coroutines.withContext(com.example.performance.AppDispatchers.CpuBounded) {
                com.example.data.local.PlaylistWithTracks(com.example.data.local.PlaylistEntity(-1L, likedTitle, "Your favorite songs"),
                    openedFavorites.map(com.example.data.local.TrackEntity::fromMusicTrack)).also { it.musicTracks }
            }
        }
        liked?.let { PlaylistDetailScreen(it, currentPlayingTrackId = currentPlayingTrackId,
            onBackClick = { likedOpen = false }, onPlayTrack = onTrackClick, onToggleFavorite = onToggleFavorite,
            onDeletePlaylist = {}, onRemoveTrack = {}, readOnly = true, listState = likedScroll,
            artworkIcon = Icons.Default.Favorite, artworkBrush = likedSongsArtworkBrush(),
            blendTopArtworkEdge = false,
            downloadCollectionKey = "library:liked", downloadStore = downloadStore) }
        return
    }
    val playback = LocalCollectionPlayback.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val savedCount = remember(downloadStore, selectedTab == 0) {
        if (selectedTab == 0) downloadStore.observeSavedCount() else emptyFlow()
    }
    val downloadedCount by savedCount.collectAsStateWithLifecycle(0)
    LaunchedEffect(downloadStore, lifecycle) {
        lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.STARTED) }
        try { downloadStore.load() }
        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (error: Exception) { android.util.Log.w("LibraryScreen", "Could not load download count", error) }
    }
    val isDark = isDarkMode
    val appColors = LocalAppColors.current
    // Retain the selection motion when the two tab bodies replace their headers.
    val tabPosition = animateFloatAsState(selectedTab.toFloat(),
        animationSpec = spring(dampingRatio = 1f, stiffness = 220f), label = "library_tab_position")
    val tabLabelColors = tabs.indices.map { index ->
        animateColorAsState(if (selectedTab == index) appColors.onAccentGradient
            else appColors.textMuted, animationSpec = tween(220), label = "library_tab_label_$index")
    }
    val layoutDirection = LocalLayoutDirection.current

    val currentPlayingId = currentPlayingTrackId ?: playerUiState?.currentTrack?.id
    val configuration = LocalConfiguration.current
    val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val libraryModifier = modifier.fillMaxSize().background(appColors.scaffoldBackground)
    val topBar: @Composable (@Composable () -> Unit) -> Unit = { actions ->
        com.example.ui.components.AccentPageHeader(stringResource(R.string.library_title),
            stringResource(R.string.library_subtitle), "library_fixed_header") { actions() }
    }
    val libraryHeader: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 20.dp,
                    end = 20.dp,
                    top = if (landscape) 4.dp else 6.dp,
                    bottom = if (landscape) 8.dp else 10.dp
                ),
            contentAlignment = Alignment.Center
        ) {
            Box(
                Modifier
                    .then(if (landscape) Modifier.widthIn(max = 520.dp) else Modifier)
                    .fillMaxWidth()
                    .testTag("library_tabs")
            ) {
                Box(Modifier.matchParentSize().clearGlassFrame(appColors, RoundedCornerShape(16.dp)))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp)
                        .drawWithCache {
                            val gap = 4.dp.toPx()
                            val lastTab = tabs.lastIndex.toFloat()
                            val tabWidth = (size.width - gap * lastTab) / tabs.size
                            val fill = appColors.accentBrush()
                            val rim = clearGlassRim(appColors, selected = true)
                            onDrawBehind {
                                val progress = tabPosition.value.coerceIn(0f, lastTab)
                                val position = if (layoutDirection == LayoutDirection.Rtl) lastTab - progress else progress
                                val left = (tabWidth + gap) * position
                                inset(left, 0f, size.width - left - tabWidth, 0f) {
                                    val radius = CornerRadius(12.dp.toPx())
                                    drawRoundRect(fill, cornerRadius = radius)
                                    drawRoundRect(rim, cornerRadius = radius,
                                        style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
                                }
                            }
                        },
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    tabs.forEachIndexed { index, title ->
                        val isSelected = selectedTab == index
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .bouncyClickable { selectedTab = index }
                                .semantics { selected = isSelected; role = androidx.compose.ui.semantics.Role.Tab }
                                .testTag("library_tab_$index")
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(text = title,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = tabLabelColors[index].value, fontSize = 14.sp)
                        }
                    }
                }
            }
        }
    }
    if (selectedTab == 2) {
        val localFavorites = favoriteTracksState?.collectAsStateWithLifecycle()?.value ?: favoriteTracks
        val localLikes = remember(localFavorites) { localFavorites.mapTo(mutableSetOf()) { it.id } }
        localLibraryState.SaveableStateProvider("local_library") {
            LocalLibraryScreen(libraryModifier, landscape, topBar, libraryHeader, currentPlayingId, localLikes,
                playlists, onPlayLocal, onQueueLocal, onToggleFavorite, onAddLocalToPlaylist, onCreatePlaylistClick)
        }
        return
    }
    com.example.ui.components.TabHeaderScaffold(libraryModifier, header = {
        topBar {
            if (selectedTab == 0) {
                val foreground = androidx.compose.material3.LocalContentColor.current
                onCreateSmartPlaylist?.let { create ->
                    IconButton(onClick = create, modifier = Modifier.size(46.dp).clip(CircleShape)
                        .background(foreground.copy(alpha = .12f)).testTag("create_smart_playlist_button")) {
                        Icon(androidx.compose.material.icons.Icons.Default.AutoAwesome, "Create smart playlist",
                            tint = foreground, modifier = Modifier.size(22.dp))
                    }
                }
                IconButton(onClick = onCreatePlaylistClick, modifier = Modifier.size(46.dp).clip(CircleShape)
                    .background(foreground.copy(alpha = .12f)).testTag("create_playlist_button")) {
                    Icon(Icons.Default.Add, stringResource(R.string.create_playlist), tint = foreground, modifier = Modifier.size(26.dp))
                }
            }
        }
    }) { headerInsets ->
    BoxWithConstraints(
        Modifier.fillMaxSize().landscapeSafeHorizontalPadding(landscape).clipToBounds(),
        contentAlignment = Alignment.TopCenter
    ) {
        val availWidth = maxWidth
        val columns = if (landscape) landscapePlaylistColumns(availWidth.value) else 2
        val tileWidth = if (landscape) landscapePlaylistTileWidth(availWidth.value) else 0f
        val playlistRows = remember(playlists, columns) { playlists.chunked(columns) }
        val coverSize = if (landscape) with(LocalDensity.current) {
            tileWidth.dp.roundToPx().coerceIn(120, 1000)
        } else ImageConfig.PLAYLIST_HEADER_SIZE
        if (selectedTab == 1) {
            Column(
                (if (landscape) Modifier.fillMaxSize() else Modifier.fillMaxWidth().widthIn(max = 640.dp))
                    .padding(top = headerInsets.calculateTopPadding())
                    .testTag("library_screen")
            ) {
                libraryHeader()
                ListeningStatsScreen(period, { period = it }, { selectedTab = 0 }, onTrackClick, onOpenArtist,
                    statsScroll, embedded = true, modifier = Modifier.weight(1f),
                    onOpenPulse = if (onSavePulsePlaylist != null) ({ pulseOpen = true }) else null)
            }
        } else {
        LazyColumn(
            state = listState,
            modifier = (if (landscape) Modifier.fillMaxSize() else Modifier.fillMaxWidth().widthIn(max = 640.dp))
                .bouncyOverscroll()
                .testTag("library_screen"),
            contentPadding = PaddingValues(top = headerInsets.calculateTopPadding(), bottom = if (landscape) 140.dp else 150.dp)
        ) {
        item { libraryHeader() }

        when (selectedTab) {
            0 -> {
                // PLAYLISTS TAB
                val likedPlayAction: (() -> Unit)? = if (favoriteCount > 0) ({
                    if (onPlayLikedSongs != null) onPlayLikedSongs()
                    else (favoriteTracksState?.value ?: favoriteTracks).let { songs ->
                        songs.firstOrNull()?.let { onTrackClick(it, songs) }
                    }
                }) else null
                val downloadsPlayAction: (() -> Unit)? = if (downloadedCount > 0) ({
                    playScope.launch {
                        preparingDownloads = true
                        try {
                            val played = if (onPrepareDownloads != null) onPrepareDownloads(downloadStore) else {
                                val queue = downloadStore.playableSavedTracks()
                                val first = queue.firstOrNull()
                                if (first == null) false else { onTrackClick(first, queue); true }
                            }
                            if (!played) android.widget.Toast.makeText(context, "No saved audio is available. Download the tracks again.", android.widget.Toast.LENGTH_SHORT).show()
                        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (_: Exception) { android.widget.Toast.makeText(context, "Saved audio could not be played. Please try again.", android.widget.Toast.LENGTH_SHORT).show() }
                        finally { preparingDownloads = false }
                    }
                }) else null

                if (landscape) {
                    item("library_landscape_quick_access") {
                        val wideStrip = availWidth >= 620.dp
                        val tileHeight = if (availWidth >= 900.dp) 84.dp else 76.dp
                        if (wideStrip) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                LandscapeCollectionQuickTile(
                                    title = stringResource(R.string.liked_songs),
                                    subtitle = "$favoriteCount tracks liked",
                                    icon = Icons.Default.Favorite,
                                    iconBrush = likedSongsArtworkBrush(),
                                    iconTint = Color.White,
                                    height = tileHeight,
                                    cardTag = "open_liked_songs",
                                    onClick = { likedOpen = true },
                                    onPlayClick = likedPlayAction,
                                    playButtonTag = "play_liked_songs",
                                    modifier = Modifier.weight(1f)
                                )
                                LandscapeCollectionQuickTile(
                                    title = stringResource(R.string.downloads),
                                    subtitle = "$downloadedCount tracks saved",
                                    icon = Icons.Default.Download,
                                    iconBrush = downloadsArtworkBrush(),
                                    iconTint = Color.White,
                                    height = tileHeight,
                                    cardTag = "open_downloads",
                                    onClick = { downloadsOpen = true },
                                    onPlayClick = downloadsPlayAction,
                                    playButtonTag = "play_downloads",
                                    playLoading = preparingDownloads,
                                    modifier = Modifier.weight(1f)
                                )
                                LandscapeCollectionQuickTile(
                                    title = stringResource(R.string.import_playlists),
                                    subtitle = "Spotify, Apple Music, YouTube",
                                    icon = Icons.Default.CloudDownload,
                                    iconBrush = Brush.linearGradient(
                                        listOf(
                                            appColors.primaryAccent.copy(alpha = if (isDark) 0.30f else 0.22f),
                                            appColors.secondaryAccent.copy(alpha = if (isDark) 0.22f else 0.14f)
                                        )
                                    ),
                                    iconTint = Color.White,
                                    height = tileHeight,
                                    cardTag = "import_playlist_banner_card",
                                    isImport = true,
                                    onClick = onImportPlaylistClick,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                LandscapeCollectionQuickTile(
                                    title = stringResource(R.string.import_playlists),
                                    subtitle = "Spotify, Apple Music, YouTube",
                                    icon = Icons.Default.CloudDownload,
                                    iconBrush = Brush.linearGradient(
                                        listOf(
                                            appColors.primaryAccent.copy(alpha = if (isDark) 0.30f else 0.22f),
                                            appColors.secondaryAccent.copy(alpha = if (isDark) 0.22f else 0.14f)
                                        )
                                    ),
                                    iconTint = Color.White,
                                    height = 66.dp,
                                    cardTag = "import_playlist_banner_card",
                                    isImport = true,
                                    onClick = onImportPlaylistClick,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    LandscapeCollectionQuickTile(
                                        title = stringResource(R.string.liked_songs),
                                        subtitle = "$favoriteCount tracks liked",
                                        icon = Icons.Default.Favorite,
                                        iconBrush = likedSongsArtworkBrush(),
                                        iconTint = Color.White,
                                        height = 72.dp,
                                        cardTag = "open_liked_songs",
                                        onClick = { likedOpen = true },
                                        onPlayClick = likedPlayAction,
                                        playButtonTag = "play_liked_songs",
                                        modifier = Modifier.weight(1f)
                                    )
                                    LandscapeCollectionQuickTile(
                                        title = stringResource(R.string.downloads),
                                        subtitle = "$downloadedCount tracks saved",
                                        icon = Icons.Default.Download,
                                        iconBrush = downloadsArtworkBrush(),
                                        iconTint = Color.White,
                                        height = 72.dp,
                                        cardTag = "open_downloads",
                                        onClick = { downloadsOpen = true },
                                        onPlayClick = downloadsPlayAction,
                                        playButtonTag = "play_downloads",
                                        playLoading = preparingDownloads,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // 2. Import Third-Party Playlist Card
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 6.dp)
                                .clearGlassFrame(appColors, RoundedCornerShape(18.dp))
                                .clickable { onImportPlaylistClick() }
                                .testTag("import_playlist_banner_card")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(
                                            appColors.primaryAccent.copy(alpha = if (isDark) 0.20f else 0.14f)
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CloudDownload,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp).accentContentMask(appColors.cardBackground)
                                    )
                                }

                                Spacer(modifier = Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.import_playlists),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                        color = if (appColors.isDark) Color.White else appColors.textPrimary
                                    )

                                    Text(
                                        text = "Spotify, Apple Music, YouTube",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        style = LocalTextStyle.current.copy(brush = clearGlassLabelBrush(appColors))
                                    )
                                }
                            }
                        }
                    }

                    // The pinned collections use exactly the same grid/card geometry as playlists.
                    item("library_collections") {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            PlaylistGridCard(
                                playlist = PlaylistEntity(-1L, stringResource(R.string.liked_songs), "$favoriteCount tracks liked"),
                                onClick = { likedOpen = true },
                                modifier = Modifier.weight(1f),
                                cardTag = "open_liked_songs", artworkIcon = Icons.Default.Favorite,
                                artworkBrush = likedSongsArtworkBrush(),
                                artworkTint = Color.White,
                                onPlayClick = likedPlayAction,
                                playButtonTag = "play_liked_songs"
                            )
                            PlaylistGridCard(
                                playlist = PlaylistEntity(-2L, stringResource(R.string.downloads), "$downloadedCount tracks saved"),
                                onClick = { downloadsOpen = true },
                                modifier = Modifier.weight(1f),
                                cardTag = "open_downloads", artworkIcon = Icons.Default.Download,
                                artworkBrush = downloadsArtworkBrush(), artworkTint = Color.White,
                                onPlayClick = downloadsPlayAction,
                                playButtonTag = "play_downloads", playLoading = preparingDownloads
                            )
                        }
                    }
                }

                // Custom Playlists List
                if (playlists.isEmpty()) {
                    item {
                        if (landscape) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp, vertical = 12.dp)
                                    .liquidGlassCard(appColors, shape = RoundedCornerShape(20.dp), elevation = 3.dp, translucency = 0.85f)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 18.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(appColors.primaryAccent.copy(alpha = 0.14f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                            contentDescription = null,
                                            tint = appColors.primaryAccent,
                                            modifier = Modifier.size(26.dp)
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "No custom playlists yet",
                                            color = appColors.textPrimary,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp
                                        )
                                        Text(
                                            text = "Create custom collections or import from Spotify, YouTube & Apple Music.",
                                            color = appColors.textMuted,
                                            fontSize = 12.5.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = 2.dp)
                                        )
                                    }
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        com.example.ui.theme.AccentButton(
                                            onClick = onCreatePlaylistClick,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = appColors.primaryAccent,
                                                contentColor = if (isDark) Color(0xFF101014) else Color.White
                                            ),
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                                        ) {
                                            Text(
                                                text = stringResource(R.string.create_playlist),
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 12.5.sp,
                                                maxLines = 1
                                            )
                                        }
                                        androidx.compose.material3.OutlinedButton(
                                            onClick = onImportPlaylistClick,
                                            border = BorderStroke(1.dp, appColors.primaryAccent.copy(alpha = 0.6f)),
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = appColors.primaryAccent),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                                        ) {
                                            Icon(Icons.Default.CloudDownload, contentDescription = null, tint = Color.White,
                                                modifier = Modifier.size(15.dp).accentContentMask())
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Import", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 32.dp, start = 20.dp, end = 20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                    contentDescription = null,
                                    tint = appColors.textMuted,
                                    modifier = Modifier.size(48.dp)
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = "No custom playlists yet",
                                    color = appColors.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 16.sp
                                )
                                Text(
                                    text = "Create custom collections or import from Spotify, YouTube & Apple Music.",
                                    color = appColors.textMuted,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(top = 4.dp, bottom = 14.dp)
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    com.example.ui.theme.AccentButton(
                                        onClick = onCreatePlaylistClick,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = appColors.primaryAccent,
                                            contentColor = if (isDark) Color(0xFF101014) else Color.White
                                        ),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.create_playlist),
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.5.sp,
                                            maxLines = 1
                                        )
                                    }

                                    androidx.compose.material3.OutlinedButton(
                                        onClick = onImportPlaylistClick,
                                        border = BorderStroke(
                                            1.dp,
                                            appColors.primaryAccent.copy(alpha = 0.6f)
                                        ),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = appColors.primaryAccent
                                        ),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.CloudDownload,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(15.dp).accentContentMask()
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text(
                                            text = "Import External",
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 12.sp,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    item {
                        Text(
                            text = "Custom Playlists (${playlists.size})",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                fontSize = if (landscape) 17.sp else 18.sp,
                                color = appColors.textPrimary
                            ),
                            modifier = Modifier.padding(
                                start = 20.dp,
                                end = 20.dp,
                                top = if (landscape) 12.dp else 16.dp,
                                bottom = if (landscape) 4.dp else 6.dp
                            )
                        )
                    }

                    items(playlistRows, key = { row -> "pl_row_${row.joinToString("_") { it.playlistId.toString() }}" }) { rowItems ->
                        val rowKey = remember(rowItems) { "pl_row_${rowItems.joinToString("_") { it.playlistId.toString() }}" }
                        val rowVisible by remember(listState, rowKey) {
                            derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { it.key == rowKey } }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 7.dp),
                            horizontalArrangement = if (landscape) Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally)
                                else Arrangement.spacedBy(14.dp)
                        ) {
                            rowItems.forEach { playlist ->
                                key(playlist.playlistId) {
                                    val rule = smartRules[playlist.playlistId]
                                    val count = playlistCounts[playlist.playlistId]
                                    PlaylistGridCard(
                                        playlist = playlist,
                                        onClick = { onOpenPlaylist(playlist.playlistId) },
                                        coverRequestsActive = rowVisible,
                                        coverSize = coverSize,
                                        onPlayClick = { playback.play(CollectionPlaybackTarget.SavedPlaylist(playlist.playlistId)) },
                                        playLoading = playback.pendingKey == CollectionPlaybackTarget.SavedPlaylist(playlist.playlistId).key,
                                        isSmart = rule != null,
                                        subtitleOverride = rule?.describe(),
                                        trackCount = count,
                                        modifier = if (landscape) Modifier.width(tileWidth.dp) else Modifier.weight(1f)
                                    )
                                }
                            }
                            repeat(columns - rowItems.size) {
                                Spacer(modifier = if (landscape) Modifier.width(tileWidth.dp) else Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}
}
    }
}

/**
 * Big square playlist card showing high-resolution album art with title and details positioned below.
 * Displayed 2 side-by-side in a responsive grid.
 */
@Composable
fun PlaylistGridCard(
    playlist: PlaylistEntity,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    coverRequestsActive: Boolean = true,
    coverSize: Int = ImageConfig.PLAYLIST_HEADER_SIZE,
    cardTag: String = "playlist_card_${playlist.playlistId}",
    artworkIcon: ImageVector = Icons.AutoMirrored.Filled.QueueMusic,
    artworkBrush: Brush? = null,
    artworkTint: Color? = null,
    onPlayClick: (() -> Unit)? = null,
    playLoading: Boolean = false,
    playButtonTag: String = "play_playlist_${playlist.playlistId}",
    isSmart: Boolean = false,
    subtitleOverride: String? = null,
    trackCount: Int? = null
) {
    val appColors = LocalAppColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .bouncyClickable(onClick = onClick)
            .testTag(cardTag)
    ) {
        // Big square album art
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .shadow(
                    elevation = 4.dp,
                    shape = RoundedCornerShape(18.dp),
                    spotColor = if (appColors.isDark) Color.Black.copy(alpha = 0.45f) else appColors.primaryAccent.copy(alpha = 0.20f)
                )
                .clip(RoundedCornerShape(18.dp))
                .background(if (appColors.isDark) appColors.cardBackgroundElevated else Color(0xFFE2E8F0))
                .border(
                    BorderStroke(
                        1.dp,
                        if (appColors.dynamicGlassEnabled) LiquidGlass.specularBorderBrush(appColors, highlightAlpha = 0.45f)
                        else Brush.verticalGradient(listOf(appColors.cardBorder, appColors.cardBorder))
                    ),
                    RoundedCornerShape(18.dp)
                )
                .testTag("${cardTag}_artwork"),
            contentAlignment = Alignment.Center
        ) {
            if (playlist.coverUrl.isNotBlank()) {
                AsyncImage(
                    model = rememberPlaylistCoverRequest(playlist.coverUrl, coverSize,
                        loadAllowed = coverRequestsActive),
                    contentDescription = playlist.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                val fallbackBrush = artworkBrush ?: if (appColors.isAmoled) {
                    Brush.linearGradient(listOf(Color(0xFF282828), Color(0xFF141414)))
                } else {
                    Brush.linearGradient(
                        listOf(
                            appColors.primaryAccent.copy(alpha = 0.35f),
                            appColors.secondaryAccent.copy(alpha = 0.20f)
                        )
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(fallbackBrush),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isSmart) Icons.Default.AutoAwesome else artworkIcon,
                        contentDescription = null,
                        tint = artworkTint ?: appColors.primaryAccent,
                        modifier = Modifier.size(46.dp)
                    )
                }
            }
            if (isSmart) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .clip(CircleShape)
                        .background(appColors.accentBrush())
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .testTag("${cardTag}_smart_badge"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = appColors.onAccentGradient,
                        modifier = Modifier.size(11.dp)
                    )
                    Text(
                        text = "Smart",
                        color = appColors.onAccentGradient,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
            if (onPlayClick != null) {
                CollectionCardPlayButton(playlist.title, onPlayClick, Modifier.align(Alignment.BottomEnd),
                    loading = playLoading, tag = playButtonTag)
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Playlist name below the big square album art
        Text(
            text = playlist.title,
            color = appColors.textPrimary,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp)
        )

        // Description / subtitle below name
        val countLabel = trackCount?.let { "$it ${if (it == 1) "song" else "songs"}" }
        val baseSubtitle = subtitleOverride?.takeIf { it.isNotBlank() }
            ?: playlist.description.takeIf { it.isNotBlank() }
            ?: if (isSmart) "Auto-updating" else "Custom Playlist"
        val subtitleText = if (countLabel != null && !baseSubtitle.contains(countLabel)) {
            if (isSmart) "$countLabel · Auto-updating" else "$countLabel · $baseSubtitle"
        } else {
            baseSubtitle
        }
        Text(
            text = subtitleText,
            color = appColors.textSecondary,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 1.dp)
        )
        if (isSmart && subtitleOverride != null && subtitleOverride.isNotBlank()) {
            Text(
                text = subtitleOverride,
                color = appColors.textMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 2.dp)
            )
        }
    }
}

@Composable
private fun LandscapeCollectionQuickTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    iconBrush: Brush,
    iconTint: Color,
    height: androidx.compose.ui.unit.Dp,
    cardTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isImport: Boolean = false,
    onPlayClick: (() -> Unit)? = null,
    playButtonTag: String = "",
    playLoading: Boolean = false
) {
    val appColors = LocalAppColors.current
    Box(
        modifier = modifier
            .height(height)
            .then(if (isImport) Modifier.clearGlassFrame(appColors, RoundedCornerShape(18.dp))
                else Modifier.liquidGlassCard(appColors, shape = RoundedCornerShape(18.dp),
                    elevation = 4.dp, translucency = 0.88f))
            .bouncyClickable(onClick = onClick)
            .testTag(cardTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(if (height >= 80.dp) 54.dp else 48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(iconBrush)
                    .testTag("${cardTag}_artwork"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(24.dp).accentContentMask(appColors.cardBackground, enabled = isImport)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = if (appColors.isDark) Color.White else appColors.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    color = if (isImport) Color.Unspecified else appColors.textSecondary,
                    style = if (isImport) LocalTextStyle.current.copy(brush = clearGlassLabelBrush(appColors))
                        else LocalTextStyle.current,
                    fontWeight = if (isImport) FontWeight.SemiBold else FontWeight.Normal,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (onPlayClick != null) {
                CollectionCardPlayButton(
                    title = title,
                    onPlay = onPlayClick,
                    modifier = Modifier,
                    loading = playLoading,
                    tag = playButtonTag
                )
            }
        }
    }
}

@Composable
fun PlaylistRowItem(
    playlist: PlaylistEntity,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    PlaylistGridCard(playlist = playlist, onClick = onClick, modifier = modifier)
}
