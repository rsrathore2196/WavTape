package com.example.ui.screens

import com.example.ui.util.localizedCatalogText

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.widget.Toast
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.example.R
import com.example.ui.util.landscapeContentBounds
import com.example.ui.util.landscapeSafeHorizontalPadding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import com.example.data.model.MusicTrack
import com.example.data.model.CollectionPlaybackTarget
import com.example.ui.components.CollectionActionMenuPopup
import com.example.ui.components.CollectionTargetPlayButton
import com.example.data.repository.CatalogDestination
import com.example.data.repository.CatalogAlbum
import com.example.data.repository.CatalogArtist
import com.example.data.repository.CatalogPlaylist
import com.example.ui.util.rememberOptimizedImageRequest
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.example.playback.PlayerUiState
import com.example.ui.components.ArtistPortrait
import com.example.ui.components.playerArtworkEdgeBlend
import com.example.ui.components.headerArtworkEdgeBlend
import com.example.ui.components.TrackActionMenuPopup
import com.example.ui.components.TrackListItem
import com.example.ui.components.TrackOverflowMenuButton
import com.example.ui.components.TrackRowMenuMode
import com.example.ui.components.bouncyOverscroll
import com.example.ui.components.CollectionActionSize
import com.example.ui.components.CollectionActionSurfaceSize
import com.example.ui.components.CollectionTitleRow
import com.example.ui.components.rememberCollectionDownloadAction
import com.example.ui.util.CollectionPageMetadata
import com.example.ui.theme.accentTextStyle
import com.example.ui.theme.accentContentMask
import com.example.ui.theme.rememberAccentLabel
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.accentBrush
import com.example.ui.theme.liquidGlassButton
import com.example.ui.theme.onAccentGradient
import com.example.ui.theme.bouncyClickable
import com.example.data.remote.YouTubeArtistChannelResolver
import com.example.data.repository.CatalogArtistProfile
import com.example.ui.viewmodel.CatalogDetailState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Shared artist/album destination using the existing track rows, typography and theme. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CatalogDetailScreen(state: CatalogDetailState, player: PlayerUiState, onBack: () -> Unit,
    onMore: () -> Unit, onPlay: (MusicTrack, List<MusicTrack>) -> Unit, onFavorite: (MusicTrack) -> Unit,
    onScroll: (Int, Int) -> Unit, handleBack: Boolean = true,
    onOpenAlbum: (CatalogAlbum) -> Unit = {}, onOpenArtist: (CatalogArtist) -> Unit = {},
    onOpenAlbumByName: (String, String) -> Unit = { _, _ -> },
    onOpenGenre: (String) -> Unit = {},
    onOpenPlaylist: (CatalogPlaylist) -> Unit = {},
    onShuffleCollection: (() -> Unit)? = null,
    onPlayArtistRadio: ((CatalogArtist, List<MusicTrack>, Boolean) -> Unit)? = null,
    onOpenArtistYouTube: ((CatalogArtist) -> Unit)? = null,
    onShuffleGenre: ((String) -> Unit)? = null,
    isShufflingGenre: Boolean = false,
    downloadStore: com.example.downloads.OfflineDownloads = com.example.downloads.OfflineDownloads.get(androidx.compose.ui.platform.LocalContext.current)) {
    val colors = LocalAppColors.current
    val downloadContext = androidx.compose.ui.platform.LocalContext.current
    val downloadRepository by remember(downloadContext) {
        lazy { (downloadContext.applicationContext as com.example.XtremeMusicApp).repository.catalogBrowser }
    }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val list = rememberLazyListState(state.scrollIndex, state.scrollOffset)
    LaunchedEffect(list) { snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
        .distinctUntilChanged().collect { (index, offset) -> onScroll(index, offset) } }
    BackHandler(enabled = handleBack, onBack = onBack)
    if (state.destination is CatalogDestination.TrackInfo) {
        TrackInfoScreen(
            track = state.destination.track,
            sourcePlaylistTitle = state.destination.sourcePlaylistTitle,
            listState = list,
            onOpenArtist = onOpenArtist,
            onOpenAlbum = onOpenAlbum,
            onOpenAlbumByName = onOpenAlbumByName,
            onOpenGenre = onOpenGenre
        )
        return
    }
    if (state.destination is CatalogDestination.Genre) {
        GenreDetailScreen(
            genreName = state.destination.genre,
            state = state,
            player = player,
            listState = list,
            isShufflingGenre = isShufflingGenre,
            onShuffleGenre = {
                if (onShuffleGenre != null) {
                    onShuffleGenre(state.destination.genre)
                } else {
                    val shuffled = state.tracks.shuffled()
                    shuffled.firstOrNull()?.let { onPlay(it, shuffled) }
                }
            },
            onRetry = onMore,
            onPlay = onPlay,
            onFavorite = onFavorite,
            onOpenAlbum = onOpenAlbum,
            onOpenPlaylist = onOpenPlaylist
        )
        return
    }
    if (state.destination is CatalogDestination.Playlist) {
        val playlist = state.destination.playlist
        val content = state.playlistContent ?: remember(playlist) {
            com.example.data.local.PlaylistWithTracks(
                com.example.data.local.PlaylistEntity(playlistId = playlist.id.toLongOrNull() ?: 0,
                    title = playlist.title, coverUrl = playlist.image),
                emptyList())
        }
        PlaylistDetailScreen(playlistWithTracks = content, playerUiState = player, onBackClick = onBack,
            onPlayTrack = onPlay, onToggleFavorite = onFavorite, onDeletePlaylist = {}, onRemoveTrack = {},
            readOnly = true, listState = list,
            menuMode = TrackRowMenuMode.STANDARD,
            downloadCollectionComplete = !state.loading && state.nextPage == null && state.pending.isEmpty(),
            downloadCollectionKey = state.destination.key,
            downloadStore = downloadStore,
            loadDownloadTracks = { com.example.downloads.loadCollectionTracks(downloadRepository, state.destination) },
            footer = {
                if (state.loading) Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp).accentContentMask(), color = Color.White)
                }
                else if (state.error != null || state.nextPage != null || state.pending.isNotEmpty()) {
                    Text(state.error ?: "See More", style = accentTextStyle(),
                        modifier = Modifier.fillMaxWidth().clickable(onClick = onMore).padding(20.dp))
                }
            })
        return
    }
    val albumDownload = (state.destination as? CatalogDestination.Album)?.let { dest ->
        rememberCollectionDownloadAction(state.tracks, CollectionPageMetadata.title(dest.album.title, "Untitled album"),
            dest.key, !state.loading && state.nextPage == null && state.pending.isEmpty(),
            loadTracks = { com.example.downloads.loadCollectionTracks(downloadRepository, dest) },
            store = downloadStore)
    }
    val title = when (val target = state.destination) {
        is CatalogDestination.Artist -> target.artist.name
        is CatalogDestination.Album -> target.album.title
        is CatalogDestination.Playlist -> target.playlist.title
        is CatalogDestination.TrackInfo -> target.track.cleanTitle
        is CatalogDestination.Genre -> target.genre
    }
    if (landscape && state.destination is CatalogDestination.Album) {
        LandscapeAlbumDetailLayout(
            album = state.destination.album,
            state = state,
            player = player,
            list = list,
            albumDownload = albumDownload,
            onMore = onMore,
            onPlay = onPlay,
            onFavorite = onFavorite,
            onShuffleCollection = onShuffleCollection,
            downloadStore = downloadStore
        )
        return
    }
    if (state.destination is CatalogDestination.Artist && state.artistProfile == null && !state.loading && state.error != null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.scaffoldBackground)
                .statusBarsPadding()
                .padding(horizontal = 24.dp)
                .testTag("artist_profile_retry_state"),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = state.error,
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center
                )
                Button(
                    onClick = onMore,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.primaryAccent,
                        contentColor = colors.onAccentGradient
                    ),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("artist_profile_retry_button")
                ) {
                    Text("Retry", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        return
    }
    if (landscape && state.destination is CatalogDestination.Artist) {
        LandscapeArtistDetailLayout(
            destinationArtist = state.destination.artist,
            state = state,
            player = player,
            list = list,
            downloadContext = downloadContext,
            onMore = onMore,
            onPlay = onPlay,
            onFavorite = onFavorite,
            onOpenAlbum = onOpenAlbum,
            onOpenArtist = onOpenArtist,
            onPlayArtistRadio = onPlayArtistRadio,
            onOpenArtistYouTube = onOpenArtistYouTube
        )
        return
    }
    LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("catalog_detail_list").background(colors.scaffoldBackground)
        .then(if (state.destination is CatalogDestination.Artist) Modifier
            else if (state.destination is CatalogDestination.Album) Modifier.landscapeSafeHorizontalPadding(landscape)
            else Modifier.landscapeContentBounds(landscape).statusBarsPadding()).bouncyOverscroll(),
        contentPadding = PaddingValues(bottom = if (landscape) 140.dp else 180.dp)) {
        item("header") {
            when (val dest = state.destination) {
                is CatalogDestination.Artist -> {
                    ArtistProfileHeader(state.artistProfile?.artist ?: dest.artist)
                }
                is CatalogDestination.Album -> {
                    AlbumProfileHeader(dest.album, state.tracks,
                        !state.loading && state.nextPage == null && state.pending.isEmpty())
                }
                is CatalogDestination.Playlist, is CatalogDestination.TrackInfo, is CatalogDestination.Genre -> Unit
            }
        }
        if (state.destination is CatalogDestination.Artist) item("artist_playback_actions") {
            val resolvedArtist = state.artistProfile?.artist ?: state.destination.artist
            val artistTracks = remember(state.tracks, state.artistProfile) {
                (state.tracks + state.artistProfile?.songs.orEmpty()).distinctBy { it.id }
            }
            val actionScope = rememberCoroutineScope()
            var resolvingYouTube by remember(resolvedArtist.id, resolvedArtist.name) { mutableStateOf(false) }
            ArtistPlaybackButtons(
                artist = resolvedArtist,
                resolvingYouTube = resolvingYouTube,
                onShuffle = {
                    if (onPlayArtistRadio != null) {
                        onPlayArtistRadio(resolvedArtist, artistTracks, true)
                    } else {
                        val shuffled = artistTracks.shuffled()
                        shuffled.firstOrNull()?.let { onPlay(it, shuffled) }
                    }
                },
                onPlayRadio = {
                    if (onPlayArtistRadio != null) {
                        onPlayArtistRadio(resolvedArtist, artistTracks, false)
                    } else {
                        artistTracks.firstOrNull()?.let { onPlay(it, artistTracks) }
                    }
                },
                onOpenYouTube = {
                    if (onOpenArtistYouTube != null) {
                        onOpenArtistYouTube(resolvedArtist)
                    } else if (!resolvingYouTube) {
                        val cached = YouTubeArtistChannelResolver.cachedUrl(resolvedArtist, state.artistProfile)
                        if (cached != null) {
                            openYouTubeUrl(downloadContext, cached)
                        } else {
                            resolvingYouTube = true
                            actionScope.launch {
                                try {
                                    val url = withTimeoutOrNull(4_000L) {
                                        YouTubeArtistChannelResolver.resolveArtistYouTubeUrl(resolvedArtist, state.artistProfile)
                                    } ?: artistYouTubeUrl(resolvedArtist, state.artistProfile)
                                    openYouTubeUrl(downloadContext, url)
                                } finally {
                                    resolvingYouTube = false
                                }
                            }
                        }
                    }
                }
            )
        }
        if (state.destination is CatalogDestination.Album) item("album_playback_actions") {
            CollectionPlaybackButtons(state.tracks, onPlay, tagPrefix = "album", onShuffle = onShuffleCollection,
                download = albumDownload)
        }
        state.artistProfile?.let { profile ->
            item("artist_stats") {
                Row(Modifier.fillMaxWidth().landscapeSafeHorizontalPadding(landscape).padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ArtistStatistic("Subscribers", profile.subscriberCount, Modifier.weight(1f))
                    ArtistStatistic(if (profile.monthlyListeners.contains("audience", true)) "Monthly audience" else "Monthly listeners",
                        profile.monthlyListeners, Modifier.weight(1f))
                }
            }
            if (profile.description.isNotBlank()) item("artist_about") {
                var expanded by remember(profile.artist.id) { mutableStateOf(false) }
                Column(Modifier.fillMaxWidth().landscapeSafeHorizontalPadding(landscape).padding(20.dp)) {
                    Text("About", color = colors.textPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text(profile.description, color = colors.textSecondary, maxLines = if (expanded) Int.MAX_VALUE else 5,
                        overflow = TextOverflow.Ellipsis)
                    Text(if (expanded) "Show less" else "Read more", style = accentTextStyle(),
                        modifier = Modifier.clickable { expanded = !expanded }.padding(vertical = 8.dp))
                }
            }
            profile.releases.forEachIndexed { index, section -> item("artist_releases_$index") {
                Text(section.title, color = colors.textPrimary, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(section.albums, key = { it.id }, contentType = { "artist_release" }) { album ->
                        val haptic = LocalHapticFeedback.current
                        var menuOpen by remember(album.id) { mutableStateOf(false) }
                        val target = remember(album) { CollectionPlaybackTarget.Catalog(CatalogDestination.Album(album)) }
                        val artRequest = rememberOptimizedImageRequest(album.image, targetSize = 600)
                        Column(
                            Modifier
                                .width(136.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .combinedClickable(
                                    onClick = { onOpenAlbum(album) },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        menuOpen = true
                                    }
                                )
                                .testTag("artist_release_${album.id}")
                        ) {
                            Box(Modifier.size(136.dp).clip(RoundedCornerShape(18.dp))) {
                                AsyncImage(artRequest, album.title,
                                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                CollectionTargetPlayButton(album.title, target, Modifier.align(Alignment.BottomEnd))
                            }
                            Text(localizedCatalogText(album.title), color = colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 8.dp))
                        }
                        if (menuOpen) {
                            CollectionActionMenuPopup(
                                title = album.title,
                                subtitle = album.artists.joinToString { it.name }.ifBlank { album.year.ifBlank { "Album" } },
                                artwork = artRequest,
                                target = target,
                                onDismiss = { menuOpen = false }
                            )
                        }
                    }
                }
            } }
            if (profile.relatedArtists.isNotEmpty()) item("related_artists") {
                Text("Related Artists", color = colors.textPrimary, style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(profile.relatedArtists, key = { it.id }, contentType = { "related_artist" }) { artist ->
                        Column(Modifier.width(112.dp).clickable { onOpenArtist(artist) }, horizontalAlignment = Alignment.CenterHorizontally) {
                            RelatedArtistPortrait(artist, 112.dp)
                            Text(localizedCatalogText(artist.name), color = colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 8.dp))
                        }
                    }
                }
            }
        }
        val isAlbumPage = state.destination is CatalogDestination.Album
        items(state.tracks, key = { it.id }, contentType = { "track" }) { song ->
            val haptic = LocalHapticFeedback.current
            var menuOpen by remember(song.id) { mutableStateOf(false) }
            TrackListItem(
                track = song,
                gradientPlayingAccent = true,
                isPlaying = player.currentTrack?.id == song.id && player.isPlaying,
                isLoading = player.currentTrack?.id == song.id && player.isLoading,
                onClick = { onPlay(song, state.tracks) },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    menuOpen = true
                },
                onToggleFavorite = if (isAlbumPage) null else ({ onFavorite(song) }),
                trailingContent = if (isAlbumPage) {
                    {
                        TrackOverflowMenuButton(
                            track = song,
                            mode = TrackRowMenuMode.STANDARD,
                            onToggleFavorite = { onFavorite(song) },
                            downloadStore = downloadStore
                        )
                    }
                } else null,
                modifier = Modifier
                    .then(if (state.destination is CatalogDestination.Artist) Modifier.landscapeSafeHorizontalPadding(landscape) else Modifier)
                    .padding(horizontal = 20.dp, vertical = 4.dp)
            )
            if (menuOpen) {
                TrackActionMenuPopup(
                    track = song,
                    onDismiss = { menuOpen = false },
                    onToggleFavorite = onFavorite,
                    downloadStore = downloadStore
                )
            }
        }
        if (state.loading) item("loading") { Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(24.dp).accentContentMask(), color = Color.White)
        } }
        else if (state.error != null) item("error") {
            Text(state.error, color = colors.textMuted, modifier = Modifier.fillMaxWidth().clickable(onClick = onMore).padding(20.dp))
        }
        else {
            if (state.tracks.isEmpty()) item("empty") { Text("No songs available", color = colors.textMuted, modifier = Modifier.padding(20.dp)) }
            if (state.nextPage != null || state.pending.isNotEmpty()) item("more") {
                Text("See More", style = accentTextStyle(), modifier = Modifier.fillMaxWidth().clickable(onClick = onMore).padding(20.dp))
            }
        }
        state.warning?.let { warning -> item("warning") { Text(warning, color = colors.textMuted, modifier = Modifier.padding(20.dp)) } }
    }
}

@Composable
private fun RelatedArtistPortrait(artist: CatalogArtist, size: Dp) {
    val background = LocalAppColors.current.cardBackground
    ArtistPortrait(
        artist, Modifier.size(size).clip(CircleShape),
        backgroundColor = background,
        placeholderGradient = rememberAccentLabel(background)
    )
}

/** Full-bleed official artist photography; alpha edges reveal the same page canvas. */
@Composable
private fun ArtistProfileHeader(artist: CatalogArtist) {
    val colors = LocalAppColors.current
    val configuration = LocalConfiguration.current
    val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val height = if (landscape) (configuration.screenHeightDp * .72f).dp.coerceIn(220.dp, 360.dp)
        else (configuration.screenHeightDp * .54f).dp.coerceIn(320.dp, 520.dp)
    Box(Modifier.fillMaxWidth().height(height).testTag("artist_profile_header")) {
        ArtistPortrait(artist, Modifier.matchParentSize().playerArtworkEdgeBlend(true), targetSize = 1200,
            backgroundColor = colors.scaffoldBackground,
            placeholderGradient = rememberAccentLabel(colors.scaffoldBackground))
        Column(Modifier.align(Alignment.BottomStart).landscapeSafeHorizontalPadding(landscape).padding(horizontal = 24.dp, vertical = 12.dp)) {
            Text("ARTIST", color = colors.textMuted, style = MaterialTheme.typography.labelMedium)
            Text(localizedCatalogText(artist.name), color = colors.textPrimary, style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("artist_profile_name"))
        }
    }
}

internal fun artistYouTubeUrl(artist: CatalogArtist, profile: CatalogArtistProfile? = null): String =
    YouTubeArtistChannelResolver.fallbackYouTubeUrl(artist, profile)

internal fun openYouTubeUrl(context: Context, url: String) {
    val uri = Uri.parse(url)
    val youtubeIntent = Intent(Intent.ACTION_VIEW, uri)
        .setPackage("com.google.android.youtube")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(youtubeIntent)
    } catch (_: ActivityNotFoundException) {
        val fallbackIntent = Intent(Intent.ACTION_VIEW, uri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(fallbackIntent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "Could not open YouTube", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun openArtistOnYouTube(context: Context, artist: CatalogArtist, profile: CatalogArtistProfile? = null) {
    openYouTubeUrl(context, artistYouTubeUrl(artist, profile))
}

/** Catalog-matched circular action cluster for Artist pages: Shuffle, Play Radio, and Open on YouTube. */
@Composable
private fun ArtistPlaybackButtons(
    artist: CatalogArtist,
    resolvingYouTube: Boolean = false,
    onShuffle: () -> Unit,
    onPlayRadio: () -> Unit,
    onOpenYouTube: () -> Unit,
    compactInline: Boolean = false
) {
    val colors = LocalAppColors.current
    val canPlay = artist.name.isNotBlank()
    val canOpenYouTube = artist.id.isNotBlank() || artist.name.isNotBlank()
    val playButtonScale = 1.15f * 1.08f
    Row(
        modifier = Modifier
            .then(
                if (compactInline) Modifier.padding(vertical = 4.dp)
                else Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)
            )
            .testTag("artist_actions"),
        horizontalArrangement = Arrangement.spacedBy(if (compactInline) 10.dp else 12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = onShuffle,
            enabled = canPlay,
            modifier = Modifier
                .size(CollectionActionSize)
                .testTag("artist_shuffle")
        ) {
            Box(
                modifier = Modifier
                    .size(CollectionActionSurfaceSize)
                    .liquidGlassButton(colors, shape = CircleShape, elevation = 3.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Shuffle,
                    contentDescription = stringResource(R.string.artist_shuffle),
                    tint = if (canPlay) Color.White else colors.textMuted,
                    modifier = Modifier.size(24.dp).accentContentMask(colors.cardBackground, enabled = canPlay)
                )
            }
        }
        IconButton(
            onClick = onPlayRadio,
            enabled = canPlay,
            modifier = Modifier
                .size(CollectionActionSize * playButtonScale)
                .testTag("artist_play")
        ) {
            val fill = if (canPlay) colors.accentBrush()
                else Brush.linearGradient(listOf(colors.cardBackgroundElevated, colors.cardBackgroundElevated))
            Box(
                modifier = Modifier
                    .size(CollectionActionSurfaceSize * playButtonScale)
                    .clip(CircleShape)
                    .background(fill)
                    .border(BorderStroke(1.dp, colors.primaryAccent.copy(alpha = .2f)), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = stringResource(R.string.play_radio),
                    tint = if (canPlay) colors.onAccentGradient else colors.textMuted,
                    modifier = Modifier.size(30.dp * 1.08f)
                )
            }
        }
        IconButton(
            onClick = onOpenYouTube,
            enabled = canOpenYouTube && !resolvingYouTube,
            modifier = Modifier
                .size(CollectionActionSize)
                .testTag("artist_youtube")
        ) {
            Box(
                modifier = Modifier
                    .size(CollectionActionSurfaceSize)
                    .liquidGlassButton(colors, shape = CircleShape, elevation = 3.dp),
                contentAlignment = Alignment.Center
            ) {
                if (resolvingYouTube) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp).accentContentMask(colors.cardBackground)
                    )
                } else {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_youtube_logo),
                        contentDescription = stringResource(R.string.artist_open_youtube),
                        tint = if (canOpenYouTube) Color.White else colors.textMuted,
                        modifier = Modifier.size(24.dp).accentContentMask(colors.cardBackground, enabled = canOpenYouTube)
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtistStatistic(label: String, rawValue: String, modifier: Modifier) {
    val colors = LocalAppColors.current
    // Some API variants return bare counts; others include the unit. The heading
    // always identifies it, and a missing provider value is never invented as zero.
    val value = remember(rawValue) { rawValue.replace(Regex("(?i)\\s*(?:subscribers?|monthly (?:listeners?|audience))\\s*$"), "").trim() }
    Column(modifier.clip(RoundedCornerShape(20.dp)).background(colors.cardBackgroundElevated)
        .border(BorderStroke(1.dp, colors.cardBorder), RoundedCornerShape(20.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = colors.textMuted, style = MaterialTheme.typography.labelMedium)
        Text(value.ifBlank { "Not provided" }, color = colors.textPrimary,
            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    }
}

/** Full-bleed official album artwork in portrait; compact horizontal banner in landscape. */
@Composable
private fun AlbumProfileHeader(album: CatalogAlbum,
    tracks: List<MusicTrack>, collectionComplete: Boolean) {
    val colors = LocalAppColors.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val title = remember(album.title) { CollectionPageMetadata.title(album.title, "Untitled album") }
    val subtitle = remember(album) { CollectionPageMetadata.albumSubtitle(album) }
    val summary = remember(tracks, collectionComplete) { CollectionPageMetadata.trackSummary(tracks, collectionComplete) }
    if (landscape) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 24.dp, vertical = 14.dp)
                .testTag("album_profile_header"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AsyncImage(
                model = rememberOptimizedImageRequest(album.image, targetSize = 600),
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(132.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(colors.cardBackgroundElevated)
                    .testTag("album_profile_artwork")
            )
            Spacer(Modifier.width(20.dp))
            Column(Modifier.weight(1f)) {
                Text("ALBUM", color = colors.textMuted, style = MaterialTheme.typography.labelMedium)
                CollectionTitleRow(title, MaterialTheme.typography.headlineMedium, "album_profile_name")
                if (subtitle.isNotBlank()) {
                    Text(
                        subtitle,
                        color = colors.textSecondary,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    summary,
                    style = accentTextStyle(style = MaterialTheme.typography.bodySmall),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
        return
    }
    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .background(colors.scaffoldBackground)
                .testTag("album_profile_header")
        ) {
            AsyncImage(
                model = rememberOptimizedImageRequest(album.image, targetSize = 1200),
                contentDescription = title,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .testTag("album_profile_artwork")
                    .headerArtworkEdgeBlend(topFade = 0.10f, bottomFade = 0.10f, topMargin = 0.01f, bottomMargin = 0.02f)
            )

        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp)) {
            Text("ALBUM", color = colors.textMuted, style = MaterialTheme.typography.labelMedium)
            CollectionTitleRow(title, MaterialTheme.typography.headlineLarge, "album_profile_name")
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(summary, style = accentTextStyle(style = MaterialTheme.typography.bodySmall),
                fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** Adaptive landscape-only Album page: sticky elevated summary card + scrollable tracks pane. */
@Composable
private fun LandscapeAlbumDetailLayout(
    album: CatalogAlbum,
    state: CatalogDetailState,
    player: PlayerUiState,
    list: androidx.compose.foundation.lazy.LazyListState,
    albumDownload: com.example.ui.components.CollectionDownloadAction?,
    onMore: () -> Unit,
    onPlay: (MusicTrack, List<MusicTrack>) -> Unit,
    onFavorite: (MusicTrack) -> Unit,
    onShuffleCollection: (() -> Unit)?,
    downloadStore: com.example.downloads.OfflineDownloads
) {
    val colors = LocalAppColors.current
    val collectionComplete = !state.loading && state.nextPage == null && state.pending.isEmpty()
    val title = remember(album.title) { CollectionPageMetadata.title(album.title, "Untitled album") }
    val subtitle = remember(album) { CollectionPageMetadata.albumSubtitle(album) }
    val summary = remember(state.tracks, collectionComplete) { CollectionPageMetadata.trackSummary(state.tracks, collectionComplete) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.scaffoldBackground),
        contentAlignment = Alignment.TopCenter
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .landscapeContentBounds(true, maxWidthDp = 1280)
                .statusBarsPadding()
        ) {
            val twoPane = maxWidth >= 640.dp
            val isLarge = maxWidth >= 960.dp
            val isShort = maxHeight < 420.dp
            val horizontalPad = if (isLarge) 24.dp else 16.dp

            if (twoPane) {
                val leftPaneWidth = when {
                    maxWidth >= 1100.dp -> 340.dp
                    isLarge -> 312.dp
                    maxWidth >= 780.dp -> 276.dp
                    else -> 248.dp
                }
                val artworkSize = when {
                    isLarge -> 168.dp
                    isShort -> 104.dp
                    else -> 132.dp
                }
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = horizontalPad),
                    horizontalArrangement = Arrangement.spacedBy(if (isLarge) 24.dp else 16.dp)
                ) {
                    // Left sticky album summary & controls card
                    Column(
                        modifier = Modifier
                            .width(leftPaneWidth)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(top = 10.dp, bottom = 140.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(24.dp))
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            colors.primaryAccent.copy(alpha = 0.14f),
                                            colors.cardBackgroundElevated,
                                            colors.cardBackgroundElevated
                                        )
                                    )
                                )
                                .border(BorderStroke(1.dp, colors.cardBorder), RoundedCornerShape(24.dp))
                                .padding(
                                    horizontal = if (isLarge) 20.dp else 14.dp,
                                    vertical = if (isShort) 12.dp else 18.dp
                                )
                                .testTag("album_profile_header"),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            AsyncImage(
                                model = rememberOptimizedImageRequest(album.image, targetSize = 600),
                                contentDescription = title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(artworkSize)
                                    .shadow(
                                        elevation = 10.dp,
                                        shape = RoundedCornerShape(20.dp),
                                        spotColor = Color.Black.copy(alpha = 0.35f)
                                    )
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(colors.cardBackground)
                                    .testTag("album_profile_artwork")
                            )
                            Spacer(Modifier.height(if (isShort) 10.dp else 14.dp))
                            Column(Modifier.fillMaxWidth()) {
                                Text(
                                    text = "ALBUM",
                                    color = colors.textMuted,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.2.sp
                                )
                                Spacer(Modifier.height(3.dp))
                                CollectionTitleRow(
                                    title = title,
                                    style = if (isLarge) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
                                    tag = "album_profile_name"
                                )
                                if (subtitle.isNotBlank()) {
                                    Text(
                                        text = subtitle,
                                        color = colors.textSecondary,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 3.dp)
                                    )
                                }
                                Text(
                                    text = summary,
                                    style = accentTextStyle(colors.cardBackgroundElevated, MaterialTheme.typography.labelMedium),
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(top = 4.dp, bottom = 6.dp)
                                )
                            }
                            CollectionPlaybackButtons(
                                tracks = state.tracks,
                                onPlay = onPlay,
                                tagPrefix = "album",
                                onShuffle = onShuffleCollection,
                                download = albumDownload,
                                horizontalPadding = 4.dp
                            )
                        }
                    }

                    // Right scrollable tracklist pane
                    LazyColumn(
                        state = list,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .testTag("catalog_detail_list")
                            .bouncyOverscroll(),
                        contentPadding = PaddingValues(top = 8.dp, bottom = 140.dp)
                    ) {
                        if (state.tracks.isNotEmpty()) {
                            item("landscape_album_tracks_header") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 6.dp, end = 6.dp, bottom = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Tracks",
                                        color = colors.textPrimary,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "${state.tracks.size} ${if (state.tracks.size == 1) "song" else "songs"}",
                                        color = colors.textMuted,
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                        }
                        items(state.tracks, key = { it.id }, contentType = { "track" }) { song ->
                            TrackListItem(
                                track = song,
                                gradientPlayingAccent = true,
                                isPlaying = player.currentTrack?.id == song.id && player.isPlaying,
                                isLoading = player.currentTrack?.id == song.id && player.isLoading,
                                onClick = { onPlay(song, state.tracks) },
                                onToggleFavorite = null,
                                trailingContent = {
                                    TrackOverflowMenuButton(
                                        track = song,
                                        mode = TrackRowMenuMode.STANDARD,
                                        onToggleFavorite = { onFavorite(song) },
                                        downloadStore = downloadStore
                                    )
                                },
                                modifier = Modifier.padding(vertical = 3.dp)
                            )
                        }
                        if (state.loading) item("loading") {
                            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.size(24.dp).accentContentMask(), color = Color.White)
                            }
                        } else if (state.error != null) item("error") {
                            Text(state.error, color = colors.textMuted,
                                modifier = Modifier.fillMaxWidth().clickable(onClick = onMore).padding(20.dp))
                        } else {
                            if (state.tracks.isEmpty()) item("empty") {
                                Text("No songs available", color = colors.textMuted, modifier = Modifier.padding(20.dp))
                            }
                            if (state.nextPage != null || state.pending.isNotEmpty()) item("more") {
                                Text("See More", style = accentTextStyle(),
                                    modifier = Modifier.fillMaxWidth().clickable(onClick = onMore).padding(20.dp))
                            }
                        }
                        state.warning?.let { warning ->
                            item("warning") { Text(warning, color = colors.textMuted, modifier = Modifier.padding(20.dp)) }
                        }
                    }
                }
            } else {
                // Compact narrow landscape (< 640dp)
                LazyColumn(
                    state = list,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("catalog_detail_list")
                        .bouncyOverscroll(),
                    contentPadding = PaddingValues(bottom = 140.dp)
                ) {
                    item("header") {
                        AlbumProfileHeader(album, state.tracks, collectionComplete)
                    }
                    item("album_playback_actions") {
                        CollectionPlaybackButtons(state.tracks, onPlay, tagPrefix = "album", onShuffle = onShuffleCollection,
                            download = albumDownload)
                    }
                    items(state.tracks, key = { it.id }, contentType = { "track" }) { song ->
                        TrackListItem(
                            track = song,
                            gradientPlayingAccent = true,
                            isPlaying = player.currentTrack?.id == song.id && player.isPlaying,
                            isLoading = player.currentTrack?.id == song.id && player.isLoading,
                            onClick = { onPlay(song, state.tracks) },
                            onToggleFavorite = null,
                            trailingContent = {
                                TrackOverflowMenuButton(
                                    track = song,
                                    mode = TrackRowMenuMode.STANDARD,
                                    onToggleFavorite = { onFavorite(song) },
                                    downloadStore = downloadStore
                                )
                            },
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                        )
                    }
                    if (state.loading) item("loading") {
                        Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(24.dp).accentContentMask(), color = Color.White)
                        }
                    } else if (state.error != null) item("error") {
                        Text(state.error, color = colors.textMuted,
                            modifier = Modifier.fillMaxWidth().clickable(onClick = onMore).padding(20.dp))
                    } else {
                        if (state.tracks.isEmpty()) item("empty") {
                            Text("No songs available", color = colors.textMuted, modifier = Modifier.padding(20.dp))
                        }
                        if (state.nextPage != null || state.pending.isNotEmpty()) item("more") {
                            Text("See More", style = accentTextStyle(),
                                modifier = Modifier.fillMaxWidth().clickable(onClick = onMore).padding(20.dp))
                        }
                    }
                    state.warning?.let { warning ->
                        item("warning") { Text(warning, color = colors.textMuted, modifier = Modifier.padding(20.dp)) }
                    }
                }
            }
        }
    }
}

/** Adaptive landscape-only Artist page: sleek hero banner with inline actions, split stats/about, safe shelves, and 2-column tracks on wide displays. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LandscapeArtistDetailLayout(
    destinationArtist: CatalogArtist,
    state: CatalogDetailState,
    player: PlayerUiState,
    list: androidx.compose.foundation.lazy.LazyListState,
    downloadContext: Context,
    onMore: () -> Unit,
    onPlay: (MusicTrack, List<MusicTrack>) -> Unit,
    onFavorite: (MusicTrack) -> Unit,
    onOpenAlbum: (CatalogAlbum) -> Unit,
    onOpenArtist: (CatalogArtist) -> Unit,
    onPlayArtistRadio: ((CatalogArtist, List<MusicTrack>, Boolean) -> Unit)?,
    onOpenArtistYouTube: ((CatalogArtist) -> Unit)?
) {
    val colors = LocalAppColors.current
    val resolvedArtist = state.artistProfile?.artist ?: destinationArtist
    val artistTracks = remember(state.tracks, state.artistProfile) {
        (state.tracks + state.artistProfile?.songs.orEmpty()).distinctBy { it.id }
    }
    val actionScope = rememberCoroutineScope()
    var resolvingYouTube by remember(resolvedArtist.id, resolvedArtist.name) { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.scaffoldBackground)
    ) {
        val isLarge = maxWidth >= 960.dp
        val isWide = maxWidth >= 720.dp
        val isShort = maxHeight < 420.dp
        val heroHeight = when {
            isLarge -> 236.dp
            isShort -> 176.dp
            else -> 204.dp
        }
        val horizontalPad = if (isLarge) 28.dp else 20.dp
        val releaseCardSize = if (isLarge) 152.dp else 132.dp
        val relatedAvatarSize = if (isLarge) 118.dp else 100.dp

        @Composable
        fun BoundedRow(content: @Composable () -> Unit) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                Box(
                    Modifier
                        .landscapeSafeHorizontalPadding(true)
                        .widthIn(max = 1280.dp)
                        .fillMaxWidth()
                ) {
                    content()
                }
            }
        }

        LazyColumn(
            state = list,
            modifier = Modifier
                .fillMaxSize()
                .testTag("catalog_detail_list")
                .bouncyOverscroll(),
            contentPadding = PaddingValues(bottom = 140.dp)
        ) {
            item("header") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(heroHeight)
                        .testTag("artist_profile_header")
                ) {
                    ArtistPortrait(
                        artist = resolvedArtist,
                        modifier = Modifier
                            .matchParentSize()
                            .playerArtworkEdgeBlend(true),
                        targetSize = 1200,
                        backgroundColor = colors.scaffoldBackground,
                        placeholderGradient = rememberAccentLabel(colors.scaffoldBackground)
                    )
                    // Scrim so artist name and action cluster remain crisp over bright imagery
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to colors.scaffoldBackground.copy(alpha = 0.25f),
                                        0.45f to colors.scaffoldBackground.copy(alpha = 0.35f),
                                        1.0f to colors.scaffoldBackground
                                    )
                                )
                            )
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .landscapeSafeHorizontalPadding(true)
                            .widthIn(max = 1280.dp)
                            .fillMaxWidth()
                            .padding(horizontal = horizontalPad, vertical = 14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                ArtistPortrait(
                                    artist = resolvedArtist,
                                    modifier = Modifier
                                        .size(if (isLarge) 76.dp else if (isShort) 56.dp else 64.dp)
                                        .clip(CircleShape)
                                        .border(1.5.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = "ARTIST",
                                        color = colors.textMuted,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.2.sp
                                    )
                                    Text(
                                        text = localizedCatalogText(resolvedArtist.name),
                                        color = colors.textPrimary,
                                        style = if (isLarge) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineMedium,
                                        fontWeight = FontWeight.ExtraBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("artist_profile_name")
                                    )
                                }
                            }
                            ArtistPlaybackButtons(
                                artist = resolvedArtist,
                                resolvingYouTube = resolvingYouTube,
                                compactInline = true,
                                onShuffle = {
                                    if (onPlayArtistRadio != null) {
                                        onPlayArtistRadio(resolvedArtist, artistTracks, true)
                                    } else {
                                        val shuffled = artistTracks.shuffled()
                                        shuffled.firstOrNull()?.let { onPlay(it, shuffled) }
                                    }
                                },
                                onPlayRadio = {
                                    if (onPlayArtistRadio != null) {
                                        onPlayArtistRadio(resolvedArtist, artistTracks, false)
                                    } else {
                                        artistTracks.firstOrNull()?.let { onPlay(it, artistTracks) }
                                    }
                                },
                                onOpenYouTube = {
                                    if (onOpenArtistYouTube != null) {
                                        onOpenArtistYouTube(resolvedArtist)
                                    } else if (!resolvingYouTube) {
                                        val cached = YouTubeArtistChannelResolver.cachedUrl(resolvedArtist, state.artistProfile)
                                        if (cached != null) {
                                            openYouTubeUrl(downloadContext, cached)
                                        } else {
                                            resolvingYouTube = true
                                            actionScope.launch {
                                                try {
                                                    val url = withTimeoutOrNull(4_000L) {
                                                        YouTubeArtistChannelResolver.resolveArtistYouTubeUrl(resolvedArtist, state.artistProfile)
                                                    } ?: artistYouTubeUrl(resolvedArtist, state.artistProfile)
                                                    openYouTubeUrl(downloadContext, url)
                                                } finally {
                                                    resolvingYouTube = false
                                                }
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }

            state.artistProfile?.let { profile ->
                val monthlyLabel = if (profile.monthlyListeners.contains("audience", true)) "Monthly audience" else "Monthly listeners"
                if (isWide && profile.description.isNotBlank()) {
                    item("artist_stats_and_about") {
                        var expanded by remember(profile.artist.id) { mutableStateOf(false) }
                        BoundedRow {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = horizontalPad, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Column(
                                    modifier = Modifier.weight(0.42f),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    ArtistStatistic("Subscribers", profile.subscriberCount, Modifier.fillMaxWidth())
                                    ArtistStatistic(monthlyLabel, profile.monthlyListeners, Modifier.fillMaxWidth())
                                }
                                Column(
                                    modifier = Modifier
                                        .weight(0.58f)
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(colors.cardBackgroundElevated)
                                        .border(BorderStroke(1.dp, colors.cardBorder), RoundedCornerShape(20.dp))
                                        .padding(16.dp)
                                ) {
                                    Text("About", color = colors.textPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        text = profile.description,
                                        color = colors.textSecondary,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = if (expanded) Int.MAX_VALUE else 4,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (expanded) "Show less" else "Read more",
                                        style = accentTextStyle(style = MaterialTheme.typography.labelLarge),
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clickable { expanded = !expanded }
                                            .padding(top = 8.dp)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    item("artist_stats") {
                        BoundedRow {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = horizontalPad, vertical = 10.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                ArtistStatistic("Subscribers", profile.subscriberCount, Modifier.weight(1f))
                                ArtistStatistic(monthlyLabel, profile.monthlyListeners, Modifier.weight(1f))
                            }
                        }
                    }
                    if (profile.description.isNotBlank()) item("artist_about") {
                        var expanded by remember(profile.artist.id) { mutableStateOf(false) }
                        BoundedRow {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = horizontalPad, vertical = 8.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(colors.cardBackgroundElevated)
                                    .border(BorderStroke(1.dp, colors.cardBorder), RoundedCornerShape(20.dp))
                                    .padding(16.dp)
                            ) {
                                Text("About", color = colors.textPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = profile.description,
                                    color = colors.textSecondary,
                                    maxLines = if (expanded) Int.MAX_VALUE else 4,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (expanded) "Show less" else "Read more",
                                    style = accentTextStyle(),
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.clickable { expanded = !expanded }.padding(top = 8.dp)
                                )
                            }
                        }
                    }
                }

                profile.releases.forEachIndexed { index, section ->
                    item("artist_releases_$index") {
                        BoundedRow {
                            Column(Modifier.fillMaxWidth()) {
                                Text(
                                    text = section.title,
                                    color = colors.textPrimary,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = horizontalPad, vertical = 10.dp)
                                )
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = horizontalPad),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    items(section.albums, key = { it.id }, contentType = { "artist_release" }) { album ->
                                        val haptic = LocalHapticFeedback.current
                                        var menuOpen by remember(album.id) { mutableStateOf(false) }
                                        val target = remember(album) { CollectionPlaybackTarget.Catalog(CatalogDestination.Album(album)) }
                                        val artRequest = rememberOptimizedImageRequest(album.image, targetSize = 600)
                                        Column(
                                            Modifier
                                                .width(releaseCardSize)
                                                .clip(RoundedCornerShape(18.dp))
                                                .combinedClickable(
                                                    onClick = { onOpenAlbum(album) },
                                                    onLongClick = {
                                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                        menuOpen = true
                                                    }
                                                )
                                                .testTag("artist_release_${album.id}")
                                        ) {
                                            Box(Modifier.size(releaseCardSize).clip(RoundedCornerShape(18.dp))) {
                                                AsyncImage(
                                                    artRequest,
                                                    album.title,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                                CollectionTargetPlayButton(
                                                    album.title,
                                                    target,
                                                    Modifier.align(Alignment.BottomEnd)
                                                )
                                            }
                                            Text(
                                                text = localizedCatalogText(album.title),
                                                color = colors.textPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(top = 8.dp)
                                            )
                                        }
                                        if (menuOpen) {
                                            CollectionActionMenuPopup(
                                                title = album.title,
                                                subtitle = album.artists.joinToString { it.name }.ifBlank { album.year.ifBlank { "Album" } },
                                                artwork = artRequest,
                                                target = target,
                                                onDismiss = { menuOpen = false }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (profile.relatedArtists.isNotEmpty()) {
                    item("related_artists") {
                        BoundedRow {
                            Column(Modifier.fillMaxWidth()) {
                                Text(
                                    text = "Related Artists",
                                    color = colors.textPrimary,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = horizontalPad, vertical = 10.dp)
                                )
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = horizontalPad),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    items(profile.relatedArtists, key = { it.id }, contentType = { "related_artist" }) { artist ->
                                        Column(
                                            Modifier
                                                .width(relatedAvatarSize)
                                                .clickable { onOpenArtist(artist) },
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            RelatedArtistPortrait(artist, relatedAvatarSize)
                                            Text(
                                                text = localizedCatalogText(artist.name),
                                                color = colors.textPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(top = 8.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (state.tracks.isNotEmpty()) {
                item("artist_tracks_heading") {
                    BoundedRow {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = horizontalPad, end = horizontalPad, top = 14.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Top Songs",
                                color = colors.textPrimary,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${state.tracks.size} ${if (state.tracks.size == 1) "song" else "songs"}",
                                color = colors.textMuted,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }
                if (isWide) {
                    val trackRows = state.tracks.chunked(2)
                    items(
                        items = trackRows,
                        key = { pair -> "artist_row_${pair.first().id}" },
                        contentType = { "track_row_pair" }
                    ) { pair ->
                        BoundedRow {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = horizontalPad, vertical = 3.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                pair.forEach { song ->
                                    val haptic = LocalHapticFeedback.current
                                    var menuOpen by remember(song.id) { mutableStateOf(false) }
                                    TrackListItem(
                                        track = song,
                                        gradientPlayingAccent = true,
                                        isPlaying = player.currentTrack?.id == song.id && player.isPlaying,
                                        isLoading = player.currentTrack?.id == song.id && player.isLoading,
                                        onClick = { onPlay(song, state.tracks) },
                                        onLongClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            menuOpen = true
                                        },
                                        onToggleFavorite = { onFavorite(song) },
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (menuOpen) {
                                        TrackActionMenuPopup(
                                            track = song,
                                            onDismiss = { menuOpen = false },
                                            onToggleFavorite = onFavorite
                                        )
                                    }
                                }
                                if (pair.size == 1) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                } else {
                    items(state.tracks, key = { it.id }, contentType = { "track" }) { song ->
                        BoundedRow {
                            val haptic = LocalHapticFeedback.current
                            var menuOpen by remember(song.id) { mutableStateOf(false) }
                            TrackListItem(
                                track = song,
                                gradientPlayingAccent = true,
                                isPlaying = player.currentTrack?.id == song.id && player.isPlaying,
                                isLoading = player.currentTrack?.id == song.id && player.isLoading,
                                onClick = { onPlay(song, state.tracks) },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    menuOpen = true
                                },
                                onToggleFavorite = { onFavorite(song) },
                                modifier = Modifier.padding(horizontal = horizontalPad, vertical = 4.dp)
                            )
                            if (menuOpen) {
                                TrackActionMenuPopup(
                                    track = song,
                                    onDismiss = { menuOpen = false },
                                    onToggleFavorite = onFavorite
                                )
                            }
                        }
                    }
                }
            }

            if (state.loading) item("loading") {
                BoundedRow {
                    Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(24.dp).accentContentMask(), color = Color.White)
                    }
                }
            } else if (state.error != null) item("error") {
                BoundedRow {
                    Text(
                        text = state.error,
                        color = colors.textMuted,
                        modifier = Modifier.fillMaxWidth().clickable(onClick = onMore).padding(horizontal = horizontalPad, vertical = 20.dp)
                    )
                }
            } else {
                if (state.tracks.isEmpty()) item("empty") {
                    BoundedRow {
                        Text("No songs available", color = colors.textMuted,
                            modifier = Modifier.padding(horizontal = horizontalPad, vertical = 20.dp))
                    }
                }
                if (state.nextPage != null || state.pending.isNotEmpty()) item("more") {
                    BoundedRow {
                        Text(
                            text = "See More",
                            color = colors.primaryAccent,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.fillMaxWidth().clickable(onClick = onMore).padding(horizontal = horizontalPad, vertical = 20.dp)
                        )
                    }
                }
            }
            state.warning?.let { warning ->
                item("warning") {
                    BoundedRow {
                        Text(warning, color = colors.textMuted,
                            modifier = Modifier.padding(horizontal = horizontalPad, vertical = 16.dp))
                    }
                }
            }
        }
    }
}
