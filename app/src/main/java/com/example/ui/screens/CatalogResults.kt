package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.model.CollectionPlaybackTarget
import com.example.data.model.MusicTrack
import com.example.data.repository.*
import com.example.search.searchKey
import com.example.search.SearchCategories
import com.example.ui.components.ArtistPortrait
import com.example.ui.components.CollectionOverflowMenuButton
import com.example.ui.components.CollectionTargetPlayButton
import com.example.ui.components.TrackListItem
import com.example.ui.components.TrackOverflowMenuButton
import com.example.ui.components.TrackRowMenuMode
import com.example.ui.components.VisibleCircularProgressIndicator
import com.example.ui.theme.accentContentMask
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.XtremeLightBlue
import com.example.ui.theme.accentTextStyle
import com.example.ui.viewmodel.isConfirmedEmpty
import com.example.ui.viewmodel.CatalogSearchState

/** Entity rows retain the artist/album row dimensions and styling already used by Search. */
@Composable
internal fun CatalogEntityRow(
    title: String,
    subtitle: String,
    image: String?,
    artist: CatalogArtist? = null,
    isPlaylist: Boolean = false,
    playTarget: CollectionPlaybackTarget? = null,
    onClick: () -> Unit
) {
    val colors = LocalAppColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (artist != null) ArtistPortrait(artist, Modifier.size(40.dp).clip(CircleShape))
        else Box(
            Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF163255)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isPlaylist) Icons.Default.QueueMusic else Icons.Default.Album,
                contentDescription = null,
                tint = XtremeLightBlue,
                modifier = Modifier.size(22.dp)
            )
            if (!image.isNullOrBlank()) {
                AsyncImage(image, title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            if (playTarget != null) {
                CollectionTargetPlayButton(title, playTarget, Modifier.align(Alignment.BottomEnd), small = true)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                color = colors.textPrimary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                subtitle,
                color = colors.textMuted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (playTarget != null) CollectionOverflowMenuButton(title, playTarget)
    }
}

@Composable
internal fun SearchResultTrack(
    track: MusicTrack,
    isPlaying: Boolean,
    isLoading: Boolean,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier
) {
    TrackListItem(
        track = track,
        isPlaying = isPlaying,
        isLoading = isLoading,
        onClick = onClick,
        modifier = modifier,
        trailingContent = { TrackOverflowMenuButton(track, TrackRowMenuMode.STANDARD, onToggleFavorite) }
    )
}

@Composable
internal fun CatalogSectionTitle(
    title: String,
    onViewAll: (() -> Unit)? = null,
    viewAllTag: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Bold,
                color = LocalAppColors.current.textPrimary,
                fontSize = 18.sp
            )
        )
        if (onViewAll != null) {
            Text(
                text = stringResource(R.string.search_view_all),
                style = accentTextStyle().copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onViewAll)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .let { mod -> if (viewAllTag != null) mod.testTag(viewAllTag) else mod }
            )
        }
    }
}

internal fun LazyListScope.catalogSearchResults(
    state: CatalogSearchState,
    playingId: String?,
    isPlaying: Boolean,
    isLoading: Boolean,
    onPlay: (MusicTrack, List<MusicTrack>) -> Unit,
    onFavorite: (MusicTrack) -> Unit,
    onOpen: (CatalogDestination) -> Unit,
    onMore: () -> Unit,
    onRetry: () -> Unit,
    onArchiveMore: () -> Unit = {},
    onSelectCategory: (String) -> Unit = {},
    onRetryMore: () -> Unit = onMore
) {
    val result = state.page
    val display = state.display
    val isAll = state.type == SearchCategories.ALL

    fun song(key: String, track: MusicTrack) {
        item(key, contentType = "track") {
            SearchResultTrack(
                track = track,
                isPlaying = track.id == playingId && isPlaying,
                isLoading = track.id == playingId && isLoading,
                onClick = { onPlay(track, result.tracks) },
                onToggleFavorite = { onFavorite(track) },
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
            )
        }
    }

    fun entity(key: String, destination: CatalogDestination) {
        item(key, contentType = "catalog_entity") {
            Box(Modifier.padding(horizontal = 20.dp)) {
                when (destination) {
                    is CatalogDestination.Artist -> CatalogEntityRow(
                        destination.artist.name,
                        "Artist • Tap to view songs",
                        null,
                        destination.artist
                    ) { onOpen(destination) }
                    is CatalogDestination.Album -> {
                        val subtitle = listOfNotNull(
                            destination.album.artists.joinToString { it.name }.takeIf { it.isNotBlank() },
                            destination.album.year.takeIf { it.isNotBlank() }
                        ).joinToString(" • ").ifBlank { "Album" }
                        CatalogEntityRow(
                            destination.album.title,
                            subtitle,
                            destination.album.image,
                            playTarget = CollectionPlaybackTarget.Catalog(destination)
                        ) { onOpen(destination) }
                    }
                    is CatalogDestination.Playlist -> CatalogEntityRow(
                        destination.playlist.title,
                        "Playlist",
                        destination.playlist.image,
                        isPlaylist = true,
                        playTarget = CollectionPlaybackTarget.Catalog(destination)
                    ) { onOpen(destination) }
                    is CatalogDestination.Genre -> CatalogEntityRow(
                        destination.genre,
                        "Genre",
                        null
                    ) { onOpen(destination) }
                    is CatalogDestination.TrackInfo -> CatalogEntityRow(
                        destination.track.cleanTitle,
                        "Track Info",
                        destination.track.coverUrl
                    ) { onOpen(destination) }
                }
            }
        }
    }

    if (isAll) {
        val top = display.top
        if (top.isNotEmpty()) item("top_header", contentType = "header") { CatalogSectionTitle("Top Results") }
        top.forEach { entry ->
            entry.track?.let { song("top:${entry.key}", it) }
                ?: entry.destination?.let { entity("top:${entry.key}", it) }
        }
    }

    val songs = display.songs
    val albums = display.albums
    val artists = display.artists
    val playlists = display.playlists

    if (songs.isNotEmpty()) {
        val heading = if (state.type == SearchCategories.VERSIONS) "Versions" else "Songs"
        item("songs_header", contentType = "header") {
            CatalogSectionTitle(
                title = heading,
                onViewAll = if (isAll) ({ onSelectCategory(SearchCategories.TRACKS) }) else null,
                viewAllTag = "view_all_tracks"
            )
        }
        songs.forEach { song(it.searchKey(), it) }
    }
    if (albums.isNotEmpty()) {
        item("albums_header", contentType = "header") {
            CatalogSectionTitle(
                title = "Albums",
                onViewAll = if (isAll) ({ onSelectCategory(SearchCategories.ALBUMS) }) else null,
                viewAllTag = "view_all_albums"
            )
        }
        albums.forEach {
            val destination = CatalogDestination.Album(it)
            entity(destination.searchKey(), destination)
        }
    }
    if (artists.isNotEmpty()) {
        item("artists_header", contentType = "header") {
            CatalogSectionTitle(
                title = "Artists",
                onViewAll = if (isAll) ({ onSelectCategory(SearchCategories.ARTISTS) }) else null,
                viewAllTag = "view_all_artists"
            )
        }
        artists.forEach {
            val destination = CatalogDestination.Artist(it)
            entity(destination.searchKey(), destination)
        }
    }
    if (playlists.isNotEmpty()) {
        item("playlists_header", contentType = "header") {
            CatalogSectionTitle(
                title = "Playlists",
                onViewAll = if (isAll) ({ onSelectCategory(SearchCategories.PLAYLISTS) }) else null,
                viewAllTag = "view_all_playlists"
            )
        }
        playlists.forEach {
            val destination = CatalogDestination.Playlist(it)
            entity(destination.searchKey(), destination)
        }
    }

    val hasAnyContent = result.tracks.isNotEmpty() || result.albums.isNotEmpty() ||
        result.artists.isNotEmpty() || result.playlists.isNotEmpty()
    if (state.isConfirmedEmpty()) {
        item("empty", contentType = "empty") {
            Text(
                text = if (state.type == SearchCategories.VERSIONS) "No alternate versions found" else "No results found",
                color = LocalAppColors.current.textMuted,
                modifier = Modifier.padding(20.dp)
            )
        }
    }

    val message = if (state.paginationError == null) state.error ?: result.warning ?: state.addonError else null
    if (message != null) {
        item("error", contentType = "error") {
            Text(
                message,
                color = LocalAppColors.current.textMuted,
                modifier = Modifier
                    .clickable(onClick = onRetry)
                    .padding(20.dp)
            )
        }
    }

    // Automatic pagination footer: lightweight spinner while loading, compact retry pill on pagination error.
    if (state.loading || state.loadingMore || (state.addonLoading && !hasAnyContent)) {
        item("loading", contentType = "loading") {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                contentAlignment = Alignment.Center
            ) {
                VisibleCircularProgressIndicator(
                    Modifier.size(22.dp).accentContentMask(),
                    strokeWidth = 2.dp,
                    color = Color.White
                )
            }
        }
    } else if (state.paginationError != null) {
        item("pagination_error", contentType = "error") {
            val colors = LocalAppColors.current
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.chipBackground)
                    .border(BorderStroke(1.dp, colors.chipBorder), RoundedCornerShape(14.dp))
                    .clickable(onClick = onRetryMore)
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .testTag("pagination_retry_button"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = state.paginationError,
                    color = colors.textMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.search_retry_more),
                    style = accentTextStyle().copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                )
            }
        }
    }

    if (state.archiveLoading) {
        item("archive_loading", contentType = "loading") {
            Text("Searching Internet Archive…", color = LocalAppColors.current.textMuted, modifier = Modifier.padding(20.dp))
        }
    }
    if (state.archiveMessage != null) {
        item("archive_status", contentType = "status") {
            Text(state.archiveMessage, color = LocalAppColors.current.textMuted, modifier = Modifier.padding(20.dp))
        }
    }
    if (!isAll && !state.archiveLoading && state.archiveNextPage != null) {
        item("archive_more", contentType = "action") {
            Text(
                if (state.archiveMessage != null) "Retry Internet Archive" else "More from Internet Archive",
                color = LocalAppColors.current.textPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onArchiveMore)
                    .padding(20.dp)
            )
        }
    }
}
