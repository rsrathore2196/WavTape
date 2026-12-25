package com.example.ui.components

import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.data.local.MusicDatabase
import com.example.data.model.CollectionPlaybackTarget
import com.example.data.model.MusicTrack
import com.example.downloads.DownloadStatus
import com.example.downloads.OfflineDownloads
import com.example.downloads.observeStatus
import com.example.performance.AppDispatchers
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.brandGradientMask
import com.example.ui.theme.popupOutline
import com.example.ui.util.ClearLandscapePopupElevation
import com.example.ui.util.ImageConfig
import com.example.ui.util.landscapeSafeHorizontalPadding
import com.example.ui.util.localizedCatalogText
import com.example.ui.util.rememberOptimizedImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** App-wide fallback for toggling favorite/like from card hold popups and quick-shelf menus. */
internal val LocalTrackFavoriteToggle = staticCompositionLocalOf<((MusicTrack) -> Unit)?> { null }

/**
 * Compact floating action popup with gradient accent outline and smooth spring open / ease-out
 * close choreography shared by card hold gestures and Home quick-shelf 3-dot buttons.
 */
@Composable
internal fun AnimatedActionPopupDialog(
    popupTag: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(TrackMenuIconPalette, dismissWith: ((() -> Unit)?) -> Unit) -> Unit
) {
    val appColors = LocalAppColors.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    val visible = remember { MutableTransitionState(false) }
    var closing by remember { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    val dismissWith: ((() -> Unit)?) -> Unit = remember {
        { afterClose ->
            if (!closing) {
                pendingAction = afterClose
                closing = true
                visible.targetState = false
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!closing) visible.targetState = true
    }

    val transition = rememberTransition(visible, label = "card_action_popup")
    val scale = transition.animateFloat(
        transitionSpec = {
            if (targetState) {
                spring(dampingRatio = 0.72f, stiffness = 420f)
            } else {
                tween(durationMillis = 150, easing = FastOutSlowInEasing)
            }
        },
        label = "card_action_popup_scale"
    ) { if (it) 1f else if (closing) 0.90f else 0.84f }
    val alpha = transition.animateFloat(
        transitionSpec = {
            if (targetState) {
                tween(durationMillis = 170, easing = FastOutSlowInEasing)
            } else {
                tween(durationMillis = 140, easing = FastOutSlowInEasing)
            }
        },
        label = "card_action_popup_alpha"
    ) { if (it) 1f else 0f }
    val offsetY = transition.animateFloat(
        transitionSpec = {
            if (targetState) {
                spring(dampingRatio = 0.78f, stiffness = 400f)
            } else {
                tween(durationMillis = 150, easing = FastOutSlowInEasing)
            }
        },
        label = "card_action_popup_offset"
    ) { if (it) 0f else if (closing) 10f else 18f }

    val moving = !visible.isIdle || visible.currentState != visible.targetState
    PrioritizePlayerPopupMotion(moving)

    LaunchedEffect(closing, visible.isIdle, visible.currentState, visible.targetState) {
        if (closing && visible.isIdle && !visible.currentState && !visible.targetState) {
            val action = pendingAction
            pendingAction = null
            latestOnDismiss()
            action?.invoke()
        }
    }

    val iconPalette = remember(appColors) { appColors.trackMenuIconPalette() }
    val shape = RoundedCornerShape(22.dp)

    Dialog(
        onDismissRequest = { dismissWith(null) },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        KeepPlayerPopupWindowClear(disableWindowAnimations = true)
        ClearLandscapePopupElevation()
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    drawRect(Color.Black.copy(alpha = 0.44f * alpha.value.coerceIn(0f, 1f)))
                }
                .pointerInput(Unit) {
                    detectTapGestures { dismissWith(null) }
                }
                .landscapeSafeHorizontalPadding(landscape)
                .padding(horizontal = 24.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = shape,
                color = appColors.scaffoldBackground,
                tonalElevation = 0.dp,
                shadowElevation = if (landscape) 0.dp else 14.dp,
                border = appColors.popupOutline(),
                modifier = Modifier
                    .widthIn(min = 244.dp, max = 304.dp)
                    .fillMaxWidth()
                    .graphicsLayer {
                        val a = alpha.value.coerceIn(0f, 1f)
                        scaleX = scale.value
                        scaleY = scale.value
                        translationY = offsetY.value.dp.toPx()
                        this.alpha = a
                        compositingStrategy = if (moving) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
                    .testTag(popupTag)
            ) {
                Column(
                    modifier = Modifier.padding(vertical = 10.dp)
                ) {
                    content(iconPalette, dismissWith)
                }
            }
        }
    }
}

@Composable
private fun ActionPopupHeader(
    title: String,
    subtitle: String,
    artwork: Any?,
    fallbackIcon: ImageVector
) {
    val appColors = LocalAppColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(appColors.cardBackgroundElevated),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = fallbackIcon,
                contentDescription = null,
                tint = appColors.textMuted,
                modifier = Modifier.size(20.dp)
            )
            if (artwork != null) {
                AsyncImage(
                    model = artwork,
                    contentDescription = title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = localizedCatalogText(title),
                color = appColors.textPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = localizedCatalogText(subtitle),
                    color = appColors.textMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        thickness = 0.75.dp,
        color = appColors.cardBorder.copy(alpha = 0.55f)
    )
}

@Composable
private fun ActionPopupRow(
    label: String,
    icon: ImageVector,
    iconPalette: TrackMenuIconPalette,
    tag: String,
    onClick: () -> Unit
) {
    val appColors = LocalAppColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(iconPalette.badge.brush()),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier
                    .size(18.dp)
                    .brandGradientMask(iconPalette.glyph)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = FontWeight.SemiBold,
                color = appColors.textPrimary
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Compact animated popup with the exact same options as TrackOverflowMenuButton:
 * Like/Unlike, Play Next, Add to Playlist, Download, and Track Info.
 */
@Composable
internal fun TrackActionMenuPopup(
    track: MusicTrack,
    onDismiss: () -> Unit,
    onToggleFavorite: ((MusicTrack) -> Unit)? = null,
    onTrackInfo: ((MusicTrack) -> Unit)? = null,
    sourcePlaylistTitle: String? = null,
    downloadStore: OfflineDownloads = OfflineDownloads.get(LocalContext.current)
) {
    val context = LocalContext.current
    val localTrackInfo = LocalOpenTrackInfo.current
    val localFavorite = LocalTrackFavoriteToggle.current
    val actions = LocalTrackMenuActions.current
    var resolvedLiked by remember(track.id, track.isLiked) { mutableStateOf(track.isLiked) }

    LaunchedEffect(track.id) {
        val dbLiked = try {
            withContext(AppDispatchers.Io) {
                MusicDatabase.getDatabase(context).musicDao().getTrackById(track.id)?.isLiked
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (dbLiked != null) resolvedLiked = dbLiked
    }

    val status by remember(downloadStore, track.id) { downloadStore.observeStatus(track.id) }
        .collectAsStateWithLifecycle(downloadStore.records.value[track.id]?.status)
    LaunchedEffect(downloadStore) {
        try { downloadStore.load() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* A download action can still be retried. */ }
    }

    val effectiveFavorite = onToggleFavorite ?: localFavorite
    val headerArt = rememberOptimizedImageRequest(track = track, targetSize = ImageConfig.LIST_ITEM_SIZE)

    AnimatedActionPopupDialog(
        popupTag = "track_menu_popup_${track.id}",
        onDismiss = onDismiss
    ) { iconPalette, dismissWith ->
        ActionPopupHeader(
            title = track.originalProviderTitle.ifBlank { track.title },
            subtitle = track.artist,
            artwork = headerArt,
            fallbackIcon = Icons.Default.PlayArrow
        )
        effectiveFavorite?.let { toggle ->
            ActionPopupRow(
                label = if (resolvedLiked) "Unlike" else "Like",
                icon = if (resolvedLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                iconPalette = iconPalette,
                tag = "track_menu_like",
                onClick = { dismissWith { toggle(track.copy(isLiked = resolvedLiked)) } }
            )
        }
        actions.playNext?.let { playNext ->
            ActionPopupRow(
                label = "Play Next",
                icon = Icons.AutoMirrored.Filled.QueueMusic,
                iconPalette = iconPalette,
                tag = "track_menu_play_next",
                onClick = { dismissWith { playNext(track) } }
            )
        }
        actions.addToPlaylist?.let { addToPlaylist ->
            ActionPopupRow(
                label = "Add to Playlist",
                icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                iconPalette = iconPalette,
                tag = "track_menu_add_to_playlist",
                onClick = { dismissWith { addToPlaylist(track) } }
            )
        }
        val (dlLabel, dlIcon) = when (status) {
            DownloadStatus.COMPLETE -> "Remove download" to Icons.Default.DeleteOutline
            DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING -> "Pause download" to Icons.Default.Pause
            DownloadStatus.PAUSED, DownloadStatus.FAILED -> "Resume download" to Icons.Default.Download
            else -> "Download" to Icons.Default.Download
        }
        ActionPopupRow(
            label = dlLabel,
            icon = dlIcon,
            iconPalette = iconPalette,
            tag = "track_menu_download",
            onClick = {
                val actionScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + AppDispatchers.Io)
                dismissWith {
                    actionScope.launch {
                        try {
                            when (status) {
                                DownloadStatus.COMPLETE -> downloadStore.remove(track.id)
                                DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING -> downloadStore.pause(track.id)
                                DownloadStatus.PAUSED, DownloadStatus.FAILED -> downloadStore.resume(track.id)
                                else -> downloadStore.enqueue(listOf(track))
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            withContext(AppDispatchers.Main) {
                                Toast.makeText(context, "Could not update download. Try again.", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
        )
        ActionPopupRow(
            label = "Track Info",
            icon = Icons.Default.Info,
            iconPalette = iconPalette,
            tag = "track_menu_info",
            onClick = {
                dismissWith {
                    if (onTrackInfo != null) onTrackInfo(track) else localTrackInfo?.invoke(track, sourcePlaylistTitle)
                }
            }
        )
    }
}

/**
 * Compact animated popup with the exact same options as CollectionOverflowMenuButton:
 * Play, Shuffle, and Download.
 */
@Composable
internal fun CollectionActionMenuPopup(
    title: String,
    subtitle: String,
    artwork: Any?,
    target: CollectionPlaybackTarget,
    onDismiss: () -> Unit
) {
    val playback = LocalCollectionPlayback.current
    val actions = LocalCollectionMenuActions.current

    AnimatedActionPopupDialog(
        popupTag = "collection_menu_popup_${target.key}",
        onDismiss = onDismiss
    ) { iconPalette, dismissWith ->
        ActionPopupHeader(
            title = title,
            subtitle = subtitle,
            artwork = artwork,
            fallbackIcon = Icons.Default.PlayArrow
        )
        ActionPopupRow(
            label = "Play",
            icon = Icons.Default.PlayArrow,
            iconPalette = iconPalette,
            tag = "collection_menu_play",
            onClick = { dismissWith { playback.play(target) } }
        )
        ActionPopupRow(
            label = "Shuffle",
            icon = Icons.Default.Shuffle,
            iconPalette = iconPalette,
            tag = "collection_menu_shuffle",
            onClick = { dismissWith { actions.shuffle(target) } }
        )
        ActionPopupRow(
            label = "Download",
            icon = Icons.Default.Download,
            iconPalette = iconPalette,
            tag = "collection_menu_download",
            onClick = { dismissWith { actions.download(target, title) } }
        )
    }
}
