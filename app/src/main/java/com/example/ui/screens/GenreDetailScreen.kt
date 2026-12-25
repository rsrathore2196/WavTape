package com.example.ui.screens

import com.example.ui.util.localizedCatalogText

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.model.CollectionPlaybackTarget
import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogAlbum
import com.example.data.repository.CatalogDestination
import com.example.data.repository.CatalogPlaylist
import com.example.playback.PlayerUiState
import com.example.ui.components.CollectionActionMenuPopup
import com.example.ui.components.CollectionTargetPlayButton
import com.example.ui.components.TrackActionMenuPopup
import com.example.ui.components.TrackListItem
import com.example.ui.components.TrackOverflowMenuButton
import com.example.ui.components.TrackRowMenuMode
import com.example.ui.components.VisibleCircularProgressIndicator
import com.example.ui.components.bouncyOverscroll
import com.example.ui.theme.accentContentMask
import com.example.ui.theme.LocalAppColors
import com.example.ui.util.landscapeContentBounds
import com.example.ui.util.rememberOptimizedImageRequest
import com.example.ui.viewmodel.CatalogDetailState

/**
 * Full-screen catalog page for a specific music genre, opened from Track Info or player Credits.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GenreDetailScreen(
    genreName: String,
    state: CatalogDetailState,
    player: PlayerUiState,
    listState: LazyListState = rememberLazyListState(),
    isShufflingGenre: Boolean = false,
    onShuffleGenre: () -> Unit = {},
    onRetry: () -> Unit,
    onPlay: (MusicTrack, List<MusicTrack>) -> Unit,
    onFavorite: (MusicTrack) -> Unit,
    onOpenAlbum: (CatalogAlbum) -> Unit = {},
    onOpenPlaylist: (CatalogPlaylist) -> Unit = {}
) {
    val colors = LocalAppColors.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    if (landscape) {
        LandscapeGenreDetailLayout(
            genreName = genreName,
            state = state,
            player = player,
            listState = listState,
            isShufflingGenre = isShufflingGenre,
            onShuffleGenre = onShuffleGenre,
            onRetry = onRetry,
            onPlay = onPlay,
            onFavorite = onFavorite,
            onOpenAlbum = onOpenAlbum,
            onOpenPlaylist = onOpenPlaylist
        )
        return
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(colors.scaffoldBackground)
            .landscapeContentBounds(landscape)
            .statusBarsPadding()
            .testTag("genre_detail_screen")
            .bouncyOverscroll(),
        contentPadding = PaddingValues(bottom = if (landscape) 192.dp else 180.dp)
    ) {
        item("genre_header") {
            val genreTheme = remember(genreName) { getGenreVisualTheme(genreName) }
            val countSummary = remember(state.tracks.size, state.genrePlaylists.size, state.genreAlbums.size) {
                buildList {
                    if (state.tracks.isNotEmpty()) add("${state.tracks.size} songs")
                    if (state.genrePlaylists.isNotEmpty()) add("${state.genrePlaylists.size} playlists")
                    if (state.genreAlbums.isNotEmpty()) add("${state.genreAlbums.size} albums")
                }.joinToString(" • ")
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(
                        Brush.linearGradient(
                            colors = genreTheme.gradientColors,
                            start = Offset.Zero,
                            end = Offset.Infinite
                        )
                    )
                    .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)), RoundedCornerShape(22.dp))
            ) {
                Icon(
                    imageVector = genreTheme.icon,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.14f),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 12.dp, y = 14.dp)
                        .size(88.dp)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = genreTheme.icon,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "GENRE",
                            color = Color.White.copy(alpha = 0.82f),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp
                        )
                        Text(
                            text = genreName,
                            color = Color.White,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("genre_detail_title")
                        )
                        val subtitleLine = if (countSummary.isNotBlank()) "${genreTheme.subtitle} • $countSummary" else genreTheme.subtitle
                        Text(
                            text = subtitleLine,
                            color = Color.White.copy(alpha = 0.88f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.22f))
                            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.30f)), CircleShape)
                            .clickable(enabled = !isShufflingGenre, onClick = onShuffleGenre)
                            .testTag("reshuffle_genre_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isShufflingGenre) {
                            VisibleCircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = Color.White
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Shuffle,
                                contentDescription = "Shuffle genre",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }

        if (state.genrePlaylists.isNotEmpty()) {
            item("genre_playlists") {
                Text(
                    text = "Playlists",
                    color = colors.textPrimary,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(state.genrePlaylists, key = { "gp_${it.id}_${it.title}" }) { playlist ->
                        val haptic = LocalHapticFeedback.current
                        var menuOpen by remember(playlist.id) { mutableStateOf(false) }
                        val target = remember(playlist) { CollectionPlaybackTarget.Catalog(CatalogDestination.Playlist(playlist)) }
                        val artRequest = rememberOptimizedImageRequest(playlist.image, targetSize = 600)
                        Column(
                            Modifier
                                .width(136.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .combinedClickable(
                                    onClick = { onOpenPlaylist(playlist) },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        menuOpen = true
                                    }
                                )
                                .testTag("genre_playlist_${playlist.id}")
                        ) {
                            Box(Modifier.size(136.dp).clip(RoundedCornerShape(18.dp))) {
                                AsyncImage(
                                    model = artRequest,
                                    contentDescription = playlist.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                CollectionTargetPlayButton(
                                    playlist.title,
                                    target,
                                    Modifier.align(Alignment.BottomEnd)
                                )
                            }
                            Text(
                                text = localizedCatalogText(playlist.title),
                                color = colors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 8.dp)
                            )
                        }
                        if (menuOpen) {
                            CollectionActionMenuPopup(
                                title = playlist.title,
                                subtitle = "Playlist",
                                artwork = artRequest,
                                target = target,
                                onDismiss = { menuOpen = false }
                            )
                        }
                    }
                }
            }
        }

        if (state.genreAlbums.isNotEmpty()) {
            item("genre_albums") {
                Text(
                    text = "Albums",
                    color = colors.textPrimary,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(state.genreAlbums, key = { "ga_${it.id}_${it.title}" }) { album ->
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
                                .testTag("genre_album_${album.id}")
                        ) {
                            Box(Modifier.size(136.dp).clip(RoundedCornerShape(18.dp))) {
                                AsyncImage(
                                    model = artRequest,
                                    contentDescription = album.title,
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
                                subtitle = album.artists.joinToString { it.name }.ifBlank { "Album" },
                                artwork = artRequest,
                                target = target,
                                onDismiss = { menuOpen = false }
                            )
                        }
                    }
                }
            }
        }

        if (state.tracks.isNotEmpty()) {
            item("genre_songs_heading") {
                Text(
                    text = "Top Songs",
                    color = colors.textPrimary,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                )
            }
            items(state.tracks, key = { "gt_${it.id}" }) { song ->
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
                    trailingContent = {
                        TrackOverflowMenuButton(
                            track = song,
                            mode = TrackRowMenuMode.STANDARD,
                            onToggleFavorite = { onFavorite(song) }
                        )
                    },
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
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

        if (state.loading) {
            item("genre_loading") {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(Modifier.size(24.dp).accentContentMask(), color = Color.White)
                }
            }
        } else if (state.error != null) {
            item("genre_error") {
                Text(
                    text = state.error,
                    color = colors.textMuted,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onRetry)
                        .padding(20.dp)
                )
            }
        } else if (state.tracks.isEmpty() && state.genreAlbums.isEmpty() && state.genrePlaylists.isEmpty()) {
            item("genre_empty") {
                Text(
                    text = "No songs available for $genreName",
                    color = colors.textMuted,
                    modifier = Modifier.padding(20.dp)
                )
            }
        }
    }
}

/** Adaptive landscape-only Genre Detail layout: compact thematic banner, responsive shelves, and 2-column Top Songs grid. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LandscapeGenreDetailLayout(
    genreName: String,
    state: CatalogDetailState,
    player: PlayerUiState,
    listState: LazyListState,
    isShufflingGenre: Boolean,
    onShuffleGenre: () -> Unit,
    onRetry: () -> Unit,
    onPlay: (MusicTrack, List<MusicTrack>) -> Unit,
    onFavorite: (MusicTrack) -> Unit,
    onOpenAlbum: (CatalogAlbum) -> Unit,
    onOpenPlaylist: (CatalogPlaylist) -> Unit
) {
    val colors = LocalAppColors.current
    val genreTheme = remember(genreName) { getGenreVisualTheme(genreName) }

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
            val isLarge = maxWidth >= 960.dp
            val isWide = maxWidth >= 720.dp
            val isShort = maxHeight < 420.dp
            val horizontalPad = if (isLarge) 24.dp else 20.dp
            val shelfCardSize = if (isLarge) 152.dp else 136.dp

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("genre_detail_screen")
                    .bouncyOverscroll(),
                contentPadding = PaddingValues(bottom = 140.dp)
            ) {
                item("genre_header") {
                    val countSummary = remember(state.tracks.size, state.genrePlaylists.size, state.genreAlbums.size) {
                        buildList {
                            if (state.tracks.isNotEmpty()) add("${state.tracks.size} songs")
                            if (state.genrePlaylists.isNotEmpty()) add("${state.genrePlaylists.size} playlists")
                            if (state.genreAlbums.isNotEmpty()) add("${state.genreAlbums.size} albums")
                        }.joinToString(" • ")
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = horizontalPad, vertical = 12.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(
                                Brush.linearGradient(
                                    colors = genreTheme.gradientColors,
                                    start = Offset.Zero,
                                    end = Offset.Infinite
                                )
                            )
                            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)), RoundedCornerShape(22.dp))
                    ) {
                        Icon(
                            imageVector = genreTheme.icon,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.14f),
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .offset(x = 12.dp, y = 14.dp)
                                .size(92.dp)
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = if (isLarge) 24.dp else 18.dp,
                                    vertical = if (isShort) 14.dp else 18.dp
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(if (isShort) 46.dp else 54.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.22f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = genreTheme.icon,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(if (isShort) 24.dp else 28.dp)
                                )
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "GENRE",
                                    color = Color.White.copy(alpha = 0.82f),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 1.2.sp
                                )
                                Text(
                                    text = genreName,
                                    color = Color.White,
                                    style = if (isLarge) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("genre_detail_title")
                                )
                                val subtitleLine = if (countSummary.isNotBlank()) "${genreTheme.subtitle} • $countSummary" else genreTheme.subtitle
                                Text(
                                    text = subtitleLine,
                                    color = Color.White.copy(alpha = 0.88f),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(Color.White.copy(alpha = 0.22f))
                                    .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.30f)), RoundedCornerShape(20.dp))
                                    .clickable(enabled = !isShufflingGenre, onClick = onShuffleGenre)
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                                    .testTag("reshuffle_genre_button"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (isShufflingGenre) {
                                    VisibleCircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Shuffle,
                                        contentDescription = "Shuffle genre",
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Text(
                                    text = "Shuffle",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                if (state.genrePlaylists.isNotEmpty()) {
                    item("genre_playlists") {
                        Text(
                            text = "Playlists",
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = horizontalPad, vertical = 10.dp)
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = horizontalPad),
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            items(state.genrePlaylists, key = { "gp_${it.id}_${it.title}" }) { playlist ->
                                val haptic = LocalHapticFeedback.current
                                var menuOpen by remember(playlist.id) { mutableStateOf(false) }
                                val target = remember(playlist) { CollectionPlaybackTarget.Catalog(CatalogDestination.Playlist(playlist)) }
                                val artRequest = rememberOptimizedImageRequest(playlist.image, targetSize = 600)
                                Column(
                                    Modifier
                                        .width(shelfCardSize)
                                        .clip(RoundedCornerShape(18.dp))
                                        .combinedClickable(
                                            onClick = { onOpenPlaylist(playlist) },
                                            onLongClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                menuOpen = true
                                            }
                                        )
                                        .testTag("genre_playlist_${playlist.id}")
                                ) {
                                    Box(Modifier.size(shelfCardSize).clip(RoundedCornerShape(18.dp))) {
                                        AsyncImage(
                                            model = artRequest,
                                            contentDescription = playlist.title,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                        CollectionTargetPlayButton(
                                            playlist.title,
                                            target,
                                            Modifier.align(Alignment.BottomEnd)
                                        )
                                    }
                                    Text(
                                        text = localizedCatalogText(playlist.title),
                                        color = colors.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 8.dp)
                                    )
                                }
                                if (menuOpen) {
                                    CollectionActionMenuPopup(
                                        title = playlist.title,
                                        subtitle = "Playlist",
                                        artwork = artRequest,
                                        target = target,
                                        onDismiss = { menuOpen = false }
                                    )
                                }
                            }
                        }
                    }
                }

                if (state.genreAlbums.isNotEmpty()) {
                    item("genre_albums") {
                        Text(
                            text = "Albums",
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = horizontalPad, vertical = 10.dp)
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = horizontalPad),
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            items(state.genreAlbums, key = { "ga_${it.id}_${it.title}" }) { album ->
                                val haptic = LocalHapticFeedback.current
                                var menuOpen by remember(album.id) { mutableStateOf(false) }
                                val target = remember(album) { CollectionPlaybackTarget.Catalog(CatalogDestination.Album(album)) }
                                val artRequest = rememberOptimizedImageRequest(album.image, targetSize = 600)
                                Column(
                                    Modifier
                                        .width(shelfCardSize)
                                        .clip(RoundedCornerShape(18.dp))
                                        .combinedClickable(
                                            onClick = { onOpenAlbum(album) },
                                            onLongClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                menuOpen = true
                                            }
                                        )
                                        .testTag("genre_album_${album.id}")
                                ) {
                                    Box(Modifier.size(shelfCardSize).clip(RoundedCornerShape(18.dp))) {
                                        AsyncImage(
                                            model = artRequest,
                                            contentDescription = album.title,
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
                                        subtitle = album.artists.joinToString { it.name }.ifBlank { "Album" },
                                        artwork = artRequest,
                                        target = target,
                                        onDismiss = { menuOpen = false }
                                    )
                                }
                            }
                        }
                    }
                }

                if (state.tracks.isNotEmpty()) {
                    item("genre_songs_heading") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = horizontalPad, vertical = 10.dp),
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
                    if (isWide) {
                        val rows = state.tracks.chunked(2)
                        items(rows, key = { pair -> "gt_row_${pair.first().id}" }) { pair ->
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
                                        trailingContent = {
                                            TrackOverflowMenuButton(
                                                track = song,
                                                mode = TrackRowMenuMode.STANDARD,
                                                onToggleFavorite = { onFavorite(song) }
                                            )
                                        },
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
                    } else {
                        items(state.tracks, key = { "gt_${it.id}" }) { song ->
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
                                trailingContent = {
                                    TrackOverflowMenuButton(
                                        track = song,
                                        mode = TrackRowMenuMode.STANDARD,
                                        onToggleFavorite = { onFavorite(song) }
                                    )
                                },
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

                if (state.loading) {
                    item("genre_loading") {
                        Box(
                            Modifier.fillMaxWidth().padding(24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(Modifier.size(24.dp).accentContentMask(), color = Color.White)
                        }
                    }
                } else if (state.error != null) {
                    item("genre_error") {
                        Text(
                            text = state.error,
                            color = colors.textMuted,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onRetry)
                                .padding(horizontal = horizontalPad, vertical = 20.dp)
                        )
                    }
                } else if (state.tracks.isEmpty() && state.genreAlbums.isEmpty() && state.genrePlaylists.isEmpty()) {
                    item("genre_empty") {
                        Text(
                            text = "No songs available for $genreName",
                            color = colors.textMuted,
                            modifier = Modifier.padding(horizontal = horizontalPad, vertical = 20.dp)
                        )
                    }
                }
            }
        }
    }
}
