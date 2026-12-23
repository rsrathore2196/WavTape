package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.NorthWest
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogDestination
import com.example.search.RecentSearchEntry
import com.example.search.RecentSearchEntryType
import com.example.search.SearchCategories
import com.example.search.SearchLiveMediaItem
import com.example.search.SearchMediaKind
import com.example.search.SearchTextSuggestion
import com.example.ui.components.VisibleCircularProgressIndicator
import com.example.ui.theme.accentContentMask
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.XtremeLightBlue
import com.example.ui.viewmodel.CatalogSearchState

/**
 * Horizontally scrollable compact category filter pills preserving WavTape's Liquid Glass styling.
 * Categories: All, Tracks, Artists, Albums, Playlists, Versions.
 */
@Composable
internal fun SearchCategoryFilterBar(
    selectedType: String,
    colors: AppThemeColors,
    onSelectType: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .testTag("search_type_filters"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 2.dp)
    ) {
        items(SearchCategories.ORDERED, key = { "filter_$it" }) { filterName ->
            val label = when (filterName) {
                SearchCategories.TRACKS -> stringResource(R.string.filter_tracks)
                SearchCategories.ARTISTS -> stringResource(R.string.filter_artists)
                SearchCategories.ALBUMS -> stringResource(R.string.filter_albums)
                SearchCategories.PLAYLISTS -> stringResource(R.string.filter_playlists)
                SearchCategories.VERSIONS -> stringResource(R.string.filter_versions)
                else -> stringResource(R.string.filter_all)
            }
            SearchCategoryPill(
                text = label,
                selected = selectedType == filterName,
                colors = colors,
                modifier = Modifier
                    .heightIn(min = 38.dp)
                    .testTag("filter_pill_${filterName.lowercase()}")
            ) {
                onSelectType(filterName)
            }
        }
    }
}

@Composable
internal fun RecentSearchHeading(
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppColors.current
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            stringResource(R.string.search_recent),
            Modifier.weight(1f),
            color = colors.textPrimary,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            )
        )
        Text(
            stringResource(R.string.clear_all),
            color = colors.textMuted,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onClear)
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .testTag("clear_recent_searches_button")
        )
    }
}

@Composable
internal fun RecentSearchRow(
    entry: RecentSearchEntry,
    onSelectQuery: (String) -> Unit,
    onSelectTrack: (RecentSearchEntry) -> Unit,
    onSelectDestination: (CatalogDestination, RecentSearchEntry) -> Unit,
    onRemove: (RecentSearchEntry) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppColors.current
    val labelForTag = entry.title
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable {
                if (entry.type == RecentSearchEntryType.TRACK) {
                    onSelectTrack(entry)
                } else {
                    val destination = entry.toDestinationOrNull()
                    if (destination != null) onSelectDestination(destination, entry) else onSelectQuery(entry.title)
                }
            }
            .padding(start = 20.dp, end = 10.dp, top = 6.dp, bottom = 6.dp)
            .testTag("recent_search_item_$labelForTag"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val thumbShape = if (entry.type == RecentSearchEntryType.ARTIST) CircleShape else RoundedCornerShape(10.dp)
        val fallbackIcon = when (entry.type) {
            RecentSearchEntryType.ARTIST -> Icons.Default.Person
            RecentSearchEntryType.ALBUM -> Icons.Default.Album
            RecentSearchEntryType.PLAYLIST -> Icons.Default.QueueMusic
            else -> Icons.Default.MusicNote
        }
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(thumbShape)
                .background(colors.chipBackground),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = fallbackIcon,
                contentDescription = null,
                tint = colors.textMuted,
                modifier = Modifier.size(20.dp)
            )
            if (entry.artworkUrl.isNotBlank()) {
                AsyncImage(
                    model = entry.artworkUrl,
                    contentDescription = entry.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp)
        ) {
            Text(
                text = entry.title,
                color = colors.textPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (entry.subtitle.isNotBlank()) {
                Text(
                    text = entry.subtitle,
                    color = colors.textMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable { onRemove(entry) }
                .testTag("remove_recent_search_$labelForTag"),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Clear,
                contentDescription = "Remove $labelForTag",
                tint = colors.textMuted,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/**
 * Emits recent search history directly onto the Search page's LazyColumn (no popup or nested scroll).
 */
internal fun LazyListScope.inlineRecentSearchItems(
    entries: List<RecentSearchEntry>,
    onSelectQuery: (String) -> Unit,
    onSelectTrack: (RecentSearchEntry) -> Unit,
    onSelectDestination: (CatalogDestination, RecentSearchEntry) -> Unit,
    onRemove: (RecentSearchEntry) -> Unit,
    onClear: () -> Unit
) {
    if (entries.isEmpty()) {
        item(key = "recent_searches_empty", contentType = "empty") {
            val colors = LocalAppColors.current
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 48.dp)
                    .testTag("recent_searches_empty"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.History,
                    contentDescription = null,
                    tint = colors.textMuted.copy(alpha = 0.65f),
                    modifier = Modifier.size(34.dp)
                )
                Text(
                    text = stringResource(R.string.search_recent),
                    color = colors.textPrimary,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Songs, artists, albums, and playlists you open will appear here.",
                    color = colors.textMuted,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        return
    }
    item(key = "history_heading", contentType = "header") {
        RecentSearchHeading(onClear = onClear)
    }
    items(
        items = entries,
        key = { "recent:${it.dedupKey()}" },
        contentType = { "recent_search_row" }
    ) { entry ->
        RecentSearchRow(
            entry = entry,
            onSelectQuery = onSelectQuery,
            onSelectTrack = onSelectTrack,
            onSelectDestination = onSelectDestination,
            onRemove = onRemove
        )
    }
}

/**
 * Rich recent search history list supporting both raw search queries and selected catalog entities
 * (tracks, albums, artists, playlists) with lightweight Coil thumbnail rendering, direct entity
 * navigation, individual removal, and Clear All.
 */
@Composable
internal fun RichRecentSearchList(
    entries: List<RecentSearchEntry>,
    onSelectQuery: (String) -> Unit,
    onSelectTrack: (RecentSearchEntry) -> Unit,
    onSelectDestination: (CatalogDestination, RecentSearchEntry) -> Unit,
    onRemove: (RecentSearchEntry) -> Unit,
    onClear: () -> Unit,
    listState: LazyListState = rememberLazyListState()
) {
    val colors = LocalAppColors.current
    val maxHeight = minOf(320.dp, LocalConfiguration.current.screenHeightDp.dp * 0.42f)
    val keepScrollInsideHistory = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset = Offset(0f, available.y)

            override suspend fun onPostFling(
                consumed: Velocity,
                available: Velocity
            ): Velocity = Velocity(0f, available.y)
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .heightIn(max = maxHeight)
            .clip(RoundedCornerShape(14.dp))
            .background(colors.inputBackground)
            .border(BorderStroke(1.dp, colors.cardBorder.copy(alpha = 0.6f)), RoundedCornerShape(14.dp))
            .nestedScroll(keepScrollInsideHistory)
            .testTag("recent_searches_list")
    ) {
        item(key = "history_heading") {
            RecentSearchHeading(onClear = onClear)
        }
        items(entries, key = { "recent:${it.dedupKey()}" }) { entry ->
            RecentSearchRow(
                entry = entry,
                onSelectQuery = onSelectQuery,
                onSelectTrack = onSelectTrack,
                onSelectDestination = onSelectDestination,
                onRemove = onRemove
            )
        }
    }
}

/**
 * Three-stage typing preview section inside SearchScreen's LazyColumn:
 * - Stage 0 (0 ms): Matching recent queries + instant prefix/exact cached previews
 * - Stage 1 (180 ms): Lightweight anonymous text autocomplete suggestions
 * - Stage 2 (350 ms): Live media suggestions (tracks, artists, albums, capped at 15)
 */
internal fun LazyListScope.smartTypingPreviewItems(
    state: CatalogSearchState,
    onSubmitSuggestion: (String) -> Unit,
    onFillSuggestion: (String) -> Unit,
    onSelectLiveTrack: (MusicTrack, List<MusicTrack>) -> Unit,
    onSelectLiveDestination: (CatalogDestination) -> Unit
) {
    val textSuggestions = state.textSuggestions
    val liveMedia = state.liveMediaSuggestions
    val cachePreview = state.cachePreviewItems
    val mediaToDisplay = if (liveMedia.isNotEmpty()) liveMedia else cachePreview
    val showingCachePreview = liveMedia.isEmpty() && cachePreview.isNotEmpty()
    val liveTracks = mediaToDisplay.mapNotNull { it.track }

    if (textSuggestions.isNotEmpty()) {
        item(key = "typing_suggestions_header", contentType = "header") {
            Text(
                text = stringResource(R.string.search_suggestions),
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    color = LocalAppColors.current.textMuted
                ),
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 4.dp)
            )
        }
        items(
            items = textSuggestions,
            key = { "suggestion:${it.isRecent}:${it.text.lowercase()}" },
            contentType = { "text_suggestion" }
        ) { suggestion ->
            TextSuggestionRow(
                suggestion = suggestion,
                onSubmit = { onSubmitSuggestion(suggestion.text) },
                onFill = { onFillSuggestion(suggestion.text) }
            )
        }
    }

    if (mediaToDisplay.isNotEmpty()) {
        item(key = "typing_media_header", contentType = "header") {
            Text(
                text = stringResource(
                    if (showingCachePreview) R.string.search_cached_matches else R.string.search_live_matches
                ),
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    color = LocalAppColors.current.textMuted
                ),
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp)
            )
        }
        items(
            items = mediaToDisplay,
            key = { "live_media:${it.key}" },
            contentType = { "live_media_item" }
        ) { media ->
            LiveMediaSuggestionRow(
                item = media,
                onClick = {
                    val track = media.track
                    val dest = media.destination
                    if (track != null) {
                        onSelectLiveTrack(track, liveTracks.ifEmpty { listOf(track) })
                    } else if (dest != null) {
                        onSelectLiveDestination(dest)
                    } else {
                        onSubmitSuggestion(media.title)
                    }
                }
            )
        }
    }

    if (state.suggestionsLoading && mediaToDisplay.isEmpty()) {
        item(key = "typing_suggestions_loading", contentType = "loading") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 18.dp),
                contentAlignment = Alignment.Center
            ) {
                VisibleCircularProgressIndicator(
                    modifier = Modifier.size(20.dp).accentContentMask(),
                    strokeWidth = 2.dp,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
private fun TextSuggestionRow(
    suggestion: SearchTextSuggestion,
    onSubmit: () -> Unit,
    onFill: () -> Unit
) {
    val colors = LocalAppColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onSubmit)
            .padding(start = 20.dp, end = 10.dp)
            .testTag("search_suggestion_${suggestion.text}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (suggestion.isRecent) Icons.Default.History else Icons.Default.Search,
            contentDescription = null,
            tint = colors.textMuted,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = suggestion.text,
            color = colors.textPrimary,
            fontSize = 14.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp)
        )
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(onClick = onFill)
                .testTag("fill_suggestion_${suggestion.text}"),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.NorthWest,
                contentDescription = "Use suggestion ${suggestion.text}",
                tint = colors.textMuted,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun LiveMediaSuggestionRow(
    item: SearchLiveMediaItem,
    onClick: () -> Unit
) {
    val colors = LocalAppColors.current
    val isArtist = item.kind == SearchMediaKind.ARTIST
    val thumbShape = if (isArtist) CircleShape else RoundedCornerShape(8.dp)
    val fallbackIcon = when (item.kind) {
        SearchMediaKind.ARTIST -> Icons.Default.Person
        SearchMediaKind.ALBUM -> Icons.Default.Album
        SearchMediaKind.PLAYLIST -> Icons.Default.QueueMusic
        SearchMediaKind.TRACK -> Icons.Default.MusicNote
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 6.dp)
            .testTag("live_media_item_${item.key}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(thumbShape)
                .background(if (colors.isDark) Color(0xFF163255) else colors.chipBackground),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = fallbackIcon,
                contentDescription = null,
                tint = if (colors.isDark) XtremeLightBlue else colors.textMuted,
                modifier = Modifier.size(20.dp)
            )
            if (item.artworkUrl.isNotBlank()) {
                AsyncImage(
                    model = item.artworkUrl,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                color = colors.textPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (item.subtitle.isNotBlank()) {
                Text(
                    text = item.subtitle,
                    color = colors.textMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
