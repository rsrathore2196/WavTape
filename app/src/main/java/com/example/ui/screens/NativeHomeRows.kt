package com.example.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import android.content.res.Configuration
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.model.MusicTrack
import com.example.data.model.ServerHomeItem
import com.example.data.repository.CatalogNames
import com.example.ui.components.TrackActionMenuPopup
import com.example.ui.theme.LocalAppColors
import com.example.ui.util.localizedCatalogText
import com.example.ui.util.rememberOptimizedImageRequest

/** Decode provider text without removing versions, credits or release qualifiers. */
@Composable
internal fun homeTrackTitle(track: MusicTrack): String = remember(track.title, track.originalProviderTitle) {
    CatalogNames.clean(track.originalProviderTitle.ifBlank { track.title })
}

internal const val QUICK_PICKS_TRACK_LIMIT = 20
internal const val QUICK_PICKS_ROWS = 4
internal val HomeShelfTrackHeight = 62.4.dp

/** Four stacked songs per swipe, in server order. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun QuickPicksRow(
    tracks: List<MusicTrack>,
    state: LazyListState,
    playing: String?,
    artworkPlaceholder: Color,
    foreground: Color,
    muted: Color,
    contentInset: Dp,
    play: (MusicTrack, List<MusicTrack>) -> Unit,
    playingId: (() -> String?)? = null,
    onToggleFavorite: ((MusicTrack) -> Unit)? = null
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val pages = remember(tracks) { tracks.take(QUICK_PICKS_TRACK_LIMIT).chunked(QUICK_PICKS_ROWS) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val nextPagePeek = if (pages.size > 1) 20.dp else 0.dp
        val baseWidth = (maxWidth - contentInset * 2 - nextPagePeek).coerceAtLeast(0.dp)
        val pageWidth = if (landscape) minOf(baseWidth, 420.dp) else baseWidth
        LazyRow(state = state, flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start),
            modifier = Modifier.testTag("native_quick_picks_grid"),
            contentPadding = PaddingValues(start = contentInset, end = contentInset + nextPagePeek),
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(pages, key = { _, page -> page.first().id }, contentType = { _, _ -> "quick_picks_page" }) { _, page ->
                VisibleItemArtwork(state, page.first().id) {
                    Column(Modifier.width(pageWidth), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        page.forEach { track ->
                            HomeShelfTrackRow(
                                track = track,
                                isPlaying = isHomeTrackSelected(track.id, playing, playingId),
                                artworkPlaceholder = artworkPlaceholder,
                                textPrimaryColor = foreground,
                                textMutedColor = muted,
                                modifier = Modifier.fillMaxWidth(),
                                quickPick = true,
                                showMenuButton = true,
                                onToggleFavorite = onToggleFavorite
                            ) { play(track, tracks) }
                        }
                        repeat(QUICK_PICKS_ROWS - page.size) { Spacer(Modifier.height(HomeShelfTrackHeight)) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NativeMusicVideoRow(
    items: List<ServerHomeItem.Song>,
    queue: List<MusicTrack>,
    state: LazyListState,
    playing: String?,
    background: Color,
    border: Color,
    foreground: Color,
    muted: Color,
    contentInset: Dp,
    play: (MusicTrack, List<MusicTrack>) -> Unit,
    playingId: (() -> String?)? = null,
    onToggleFavorite: ((MusicTrack) -> Unit)? = null
) {
    val accent = LocalAppColors.current.primaryAccent
    val haptic = LocalHapticFeedback.current
    var menuTrack by remember { mutableStateOf<MusicTrack?>(null) }
    val pixels = with(LocalDensity.current) { IntSize(224.dp.roundToPx(), 126.dp.roundToPx()) }
    LazyRow(state = state, contentPadding = PaddingValues(horizontal = contentInset),
        horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.testTag("native_music_video_row")) {
        itemsIndexed(items, key = { _, item -> item.key }, contentType = { _, _ -> "native_music_video" }) { _, item ->
            val selected = isHomeTrackSelected(item.track.id, playing, playingId)
            val title = localizedCatalogText(homeTrackTitle(item.track))
            VisibleItemArtwork(state, item.key) {
                Column(
                    Modifier
                        .width(224.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .combinedClickable(
                            onClick = { play(item.track, queue) },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                menuTrack = item.track
                            }
                        )
                ) {
                    Box(Modifier.size(224.dp, 126.dp).testTag("native_video_art_${item.track.id}").clip(RoundedCornerShape(14.dp)).background(background)
                        .border(BorderStroke(1.dp, if (selected) accent else border), RoundedCornerShape(14.dp))) {
                        AsyncImage(model = rememberOptimizedImageRequest(
                            item.landscapeThumbnail.ifBlank { item.track.coverUrl }, targetSize = pixels.width,
                            crossfadeEnabled = false, preferStableArtwork = true, decodeSize = pixels),
                            contentDescription = title, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                        if (selected) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .4f)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Equalizer, "Playing", tint = accent, modifier = Modifier.size(24.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(title, color = if (selected) accent else foreground, fontSize = 13.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(2.dp))
                    Text(localizedCatalogText(item.track.artist), color = muted, fontSize = 11.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    menuTrack?.let { track ->
        TrackActionMenuPopup(
            track = track,
            onDismiss = { menuTrack = null },
            onToggleFavorite = onToggleFavorite
        )
    }
}
