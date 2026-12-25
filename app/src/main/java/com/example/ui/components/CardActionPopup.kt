package com.example.ui.components

import android.content.res.Configuration
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import coil.compose.AsyncImage
import com.example.data.local.MusicDatabase
import com.example.data.model.CollectionPlaybackTarget
import com.example.data.model.MusicTrack
import com.example.downloads.OfflineDownloads
import com.example.performance.AppDispatchers
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.popupOutline
import com.example.ui.util.ClearLandscapePopupElevation
import com.example.ui.util.ImageConfig
import com.example.ui.util.landscapeSafeHorizontalPadding
import com.example.ui.util.localizedCatalogText
import com.example.ui.util.rememberAdaptivePopupMetrics
import com.example.ui.util.rememberOptimizedImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/** App-wide fallback for toggling favorite/like from card hold popups and quick-shelf menus. */
internal val LocalTrackFavoriteToggle = staticCompositionLocalOf<((MusicTrack) -> Unit)?> { null }

/**
 * Compact floating action popup with gradient accent outline and smooth spring open / ease-out
 * close choreography shared by card hold gestures and Home Quick Picks 3-dot buttons.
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
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    drawRect(Color.Black.copy(alpha = 0.44f * alpha.value.coerceIn(0f, 1f)))
                }
                .pointerInput(Unit) {
                    detectTapGestures { dismissWith(null) }
                }
                .safeDrawingPadding()
                .imePadding()
                .landscapeSafeHorizontalPadding(landscape)
                .padding(
                    horizontal = if (landscape) 20.dp else 16.dp,
                    vertical = if (landscape) 12.dp else 16.dp
                ),
            contentAlignment = Alignment.Center
        ) {
            val metrics = rememberAdaptivePopupMetrics(maxWidth, maxHeight)
            val popupMaxWidth = metrics.maxDialogWidth(if (metrics.isCompactWidth) 268.dp else 292.dp)
            val popupMaxHeight = metrics.maxDialogHeight(heightFraction = 0.84f, preferredMax = 480.dp)
            Surface(
                shape = shape,
                color = appColors.scaffoldBackground,
                tonalElevation = 0.dp,
                shadowElevation = if (landscape) 0.dp else 14.dp,
                border = appColors.popupOutline(),
                modifier = Modifier
                    .widthIn(max = popupMaxWidth)
                    .fillMaxWidth(if (metrics.isCompactWidth) 0.90f else 0.84f)
                    .heightIn(max = popupMaxHeight)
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
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = if (metrics.isCompact) 6.dp else 8.dp)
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
    val compact = rememberAdaptivePopupMetrics().isCompact
    val artSize = if (compact) 38.dp else 42.dp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = if (compact) 12.dp else 14.dp, vertical = if (compact) 4.dp else 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(artSize)
                .clip(RoundedCornerShape(9.dp))
                .background(appColors.cardBackgroundElevated),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = fallbackIcon,
                contentDescription = null,
                tint = appColors.textMuted,
                modifier = Modifier.size(if (compact) 18.dp else 20.dp)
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
        Spacer(modifier = Modifier.width(if (compact) 10.dp else 12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = localizedCatalogText(title),
                color = appColors.textPrimary,
                fontSize = if (compact) 13.5.sp else 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = localizedCatalogText(subtitle),
                    color = appColors.textMuted,
                    fontSize = if (compact) 11.5.sp else 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = if (compact) 12.dp else 14.dp, vertical = if (compact) 4.dp else 5.dp),
        thickness = 0.75.dp,
        color = appColors.cardBorder.copy(alpha = 0.55f)
    )
}

@Composable
private fun ActionPopupRow(
    option: ActionMenuOption,
    iconPalette: TrackMenuIconPalette,
    onClick: () -> Unit
) {
    val appColors = LocalAppColors.current
    val compact = rememberAdaptivePopupMetrics().isCompact
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 40.dp else 44.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = if (compact) 12.dp else 14.dp, vertical = if (compact) 6.dp else 8.dp)
            .testTag(option.tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp)
    ) {
        MenuOptionIconBadge(icon = option.icon, iconPalette = iconPalette)
        Text(
            text = option.label,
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
 * Compact animated popup sharing action logic with TrackOverflowMenuButton:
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
    // Capture the host screen/tab lifecycle scope outside Dialog so download mutations outlive popup exit.
    val hostScope = LocalLifecycleOwner.current.lifecycleScope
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

    val status = rememberTrackDownloadStatus(downloadStore, track.id)
    val effectiveFavorite = onToggleFavorite ?: localFavorite
    val infoCallback: (() -> Unit)? = when {
        onTrackInfo != null -> ({ onTrackInfo(track) })
        localTrackInfo != null -> ({ localTrackInfo(track, sourcePlaylistTitle) })
        else -> null
    }
    val options = buildTrackActionOptions(
        track = track,
        isLiked = resolvedLiked,
        mode = TrackRowMenuMode.STANDARD,
        downloadStatus = status,
        downloadStore = downloadStore,
        actions = actions,
        onToggleFavorite = effectiveFavorite?.let { toggle -> { toggle(track.copy(isLiked = resolvedLiked)) } },
        onDownload = { launchTrackDownloadAction(context, hostScope, downloadStore, track, status) },
        onTrackInfo = infoCallback
    )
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
        options.forEach { option ->
            ActionPopupRow(option, iconPalette) { dismissWith(option.onClick) }
        }
    }
}

/**
 * Compact animated popup sharing action logic with CollectionOverflowMenuButton:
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
    val options = buildCollectionActionOptions(title, target, playback, actions)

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
        options.forEach { option ->
            ActionPopupRow(option, iconPalette) { dismissWith(option.onClick) }
        }
    }
}
