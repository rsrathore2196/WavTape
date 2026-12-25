package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.CollectionPlaybackTarget
import com.example.data.model.MusicTrack
import com.example.downloads.DownloadStatus
import com.example.downloads.OfflineDownloads
import com.example.downloads.observeStatus
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.popupOutline
import com.example.ui.theme.PresetAccentGradient
import com.example.ui.theme.activePresetGradient
import com.example.ui.theme.brandGradientMask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Controls which options appear in the compact 3-dot overflow popup next to each track row.
 */
enum class TrackRowMenuMode {
    /** Tracks with access to the download action. */
    STANDARD,
    /** Also offers removal of the selected playlist entry. */
    CUSTOM_PLAYLIST,
    /** Provides download removal through the Downloads page. */
    DOWNLOADS
}

/** App-wide callback to open the full-screen Track Info catalog page from any track menu. */
val LocalOpenTrackInfo = staticCompositionLocalOf<((MusicTrack, String?) -> Unit)?> { null }

internal data class TrackMenuIconPalette(val badge: PresetAccentGradient, val glyph: PresetAccentGradient)

internal fun AppThemeColors.trackMenuIconPalette(): TrackMenuIconPalette {
    val accents = activePresetGradient ?: PresetAccentGradient(primaryAccent, secondaryAccent)
    val opacity = if (isDark) .24f else .14f
    val surfaces = listOf(accents.start, accents.end).map { it.copy(alpha = opacity).compositeOver(scaffoldBackground) }
    val contrast = if (highContrastTypography) 7f else 4.5f
    return TrackMenuIconPalette(
        PresetAccentGradient(surfaces.first(), surfaces.last()),
        PresetAccentGradient(
            LiquidGlass.contrastColor(accents.start, surfaces, contrast),
            LiquidGlass.contrastColor(accents.end, surfaces, contrast)
        )
    )
}

internal data class ActionMenuOption(
    val label: String,
    val icon: ImageVector,
    val tag: String,
    val onClick: () -> Unit
)

internal fun trackDownloadMenuMeta(status: DownloadStatus?): Pair<String, ImageVector> = when (status) {
    DownloadStatus.COMPLETE -> "Remove download" to Icons.Default.DeleteOutline
    DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING -> "Pause download" to Icons.Default.Pause
    DownloadStatus.PAUSED, DownloadStatus.FAILED -> "Resume download" to Icons.Default.Download
    else -> "Download" to Icons.Default.Download
}

@Composable
internal fun rememberTrackDownloadStatus(downloadStore: OfflineDownloads, trackId: String): DownloadStatus? {
    val status by remember(downloadStore, trackId) { downloadStore.observeStatus(trackId) }
        .collectAsStateWithLifecycle(downloadStore.records.value[trackId]?.status)
    LaunchedEffect(downloadStore) {
        try { downloadStore.load() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* A download action can still be retried. */ }
    }
    return status
}

internal fun launchTrackDownloadAction(
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    downloadStore: OfflineDownloads,
    track: MusicTrack,
    status: DownloadStatus?
) {
    scope.launch {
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
            Toast.makeText(context, "Could not update download. Try again.", Toast.LENGTH_SHORT).show()
        }
    }
}

internal fun buildTrackActionOptions(
    track: MusicTrack,
    isLiked: Boolean,
    mode: TrackRowMenuMode,
    downloadStatus: DownloadStatus?,
    downloadStore: OfflineDownloads,
    actions: TrackMenuActions,
    onToggleFavorite: (() -> Unit)?,
    onPlayNext: ((MusicTrack) -> Unit)? = actions.playNext,
    onAddToPlaylist: ((MusicTrack) -> Unit)? = actions.addToPlaylist,
    onDownload: (() -> Unit)?,
    onRemove: (() -> Unit)? = null,
    onTrackInfo: (() -> Unit)?
): List<ActionMenuOption> = buildList {
    if (onToggleFavorite != null) {
        add(
            ActionMenuOption(
                label = if (isLiked) "Unlike" else "Like",
                icon = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                tag = "track_menu_like",
                onClick = onToggleFavorite
            )
        )
    }
    if (onPlayNext != null) {
        add(
            ActionMenuOption(
                label = "Play Next",
                icon = Icons.AutoMirrored.Filled.QueueMusic,
                tag = "track_menu_play_next",
                onClick = { onPlayNext(track) }
            )
        )
    }
    if (onAddToPlaylist != null) {
        add(
            ActionMenuOption(
                label = "Add to Playlist",
                icon = Icons.AutoMirrored.Filled.PlaylistAdd,
                tag = "track_menu_add_to_playlist",
                onClick = {
                    // Keep playlists tied to the recording when its download is removed.
                    onAddToPlaylist(
                        if (mode == TrackRowMenuMode.DOWNLOADS) downloadStore.records.value[track.id]?.track ?: track else track
                    )
                }
            )
        )
    }
    if (mode != TrackRowMenuMode.DOWNLOADS && onDownload != null) {
        val (label, icon) = trackDownloadMenuMeta(downloadStatus)
        add(ActionMenuOption(label = label, icon = icon, tag = "track_menu_download", onClick = onDownload))
    }
    if (mode != TrackRowMenuMode.STANDARD && onRemove != null) {
        add(ActionMenuOption(label = "Remove", icon = Icons.Default.DeleteOutline, tag = "track_menu_remove", onClick = onRemove))
    }
    if (onTrackInfo != null) {
        add(ActionMenuOption(label = "Track Info", icon = Icons.Default.Info, tag = "track_menu_info", onClick = onTrackInfo))
    }
}

internal fun buildCollectionActionOptions(
    title: String,
    target: CollectionPlaybackTarget,
    playback: CollectionPlaybackActions,
    actions: CollectionMenuActions
): List<ActionMenuOption> = listOf(
    ActionMenuOption("Play", Icons.Default.PlayArrow, "collection_menu_play") { playback.play(target) },
    ActionMenuOption("Shuffle", Icons.Default.Shuffle, "collection_menu_shuffle") { actions.shuffle(target) },
    ActionMenuOption("Download", Icons.Default.Download, "collection_menu_download") { actions.download(target, title) }
)

@Composable
internal fun MenuOptionIconBadge(icon: ImageVector, iconPalette: TrackMenuIconPalette) {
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
            modifier = Modifier.size(18.dp).brandGradientMask(iconPalette.glyph)
        )
    }
}

/**
 * Compact 3-dot menu button and popup for track rows across albums, playlists,
 * custom playlists, offline downloads, and liked songs.
 */
@Composable
fun TrackOverflowMenuButton(
    track: MusicTrack,
    mode: TrackRowMenuMode,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
    onRemove: (() -> Unit)? = null,
    onTrackInfo: ((MusicTrack) -> Unit)? = null,
    sourcePlaylistTitle: String? = null,
    downloadStore: OfflineDownloads = OfflineDownloads.get(LocalContext.current)
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val localTrackInfo = LocalOpenTrackInfo.current
    val actions = LocalTrackMenuActions.current
    CompactOverflowMenuButton(
        description = "Track options for ${track.title}",
        buttonTag = "track_menu_${track.id}",
        popupTag = "track_menu_popup_${track.id}",
        modifier = modifier
    ) { iconPalette, dismiss ->
        val status = if (mode != TrackRowMenuMode.DOWNLOADS) rememberTrackDownloadStatus(downloadStore, track.id) else null
        val options = buildTrackActionOptions(
            track = track,
            isLiked = track.isLiked,
            mode = mode,
            downloadStatus = status,
            downloadStore = downloadStore,
            actions = actions,
            onToggleFavorite = onToggleFavorite,
            onDownload = if (mode != TrackRowMenuMode.DOWNLOADS) {
                { launchTrackDownloadAction(context, scope, downloadStore, track, status) }
            } else null,
            onRemove = onRemove,
            onTrackInfo = {
                if (onTrackInfo != null) onTrackInfo(track) else localTrackInfo?.invoke(track, sourcePlaylistTitle)
            }
        )
        options.forEach { option ->
            CompactTrackMenuItem(option.label, option.icon, iconPalette, option.tag) {
                dismiss()
                option.onClick()
            }
        }
    }
}

internal data class TrackMenuActions(
    val playNext: ((MusicTrack) -> Unit)? = null,
    val addToPlaylist: ((MusicTrack) -> Unit)? = null
)

internal val LocalTrackMenuActions = staticCompositionLocalOf { TrackMenuActions() }

internal data class CollectionMenuActions(
    val shuffle: (CollectionPlaybackTarget) -> Unit = {},
    val download: (CollectionPlaybackTarget, String) -> Unit = { _, _ -> }
)

internal val LocalCollectionMenuActions = staticCompositionLocalOf { CollectionMenuActions() }

@Composable
internal fun CollectionOverflowMenuButton(title: String, target: CollectionPlaybackTarget) {
    val playback = LocalCollectionPlayback.current
    val actions = LocalCollectionMenuActions.current
    CompactOverflowMenuButton("Collection options for $title", "collection_menu_${target.key}", "collection_menu_popup_${target.key}") { palette, dismiss ->
        buildCollectionActionOptions(title, target, playback, actions).forEach { option ->
            CompactTrackMenuItem(option.label, option.icon, palette, option.tag) {
                dismiss()
                option.onClick()
            }
        }
    }
}

@Composable
private fun CompactOverflowMenuButton(
    description: String,
    buttonTag: String,
    popupTag: String,
    modifier: Modifier = Modifier,
    content: @Composable (TrackMenuIconPalette, () -> Unit) -> Unit
) {
    val appColors = LocalAppColors.current
    var expanded by remember(buttonTag) { mutableStateOf(false) }
    val dismiss = { expanded = false }
    Box(modifier) {
        IconButton(onClick = { expanded = true }, modifier = Modifier.size(40.dp).testTag(buttonTag)) {
            Icon(Icons.Default.MoreVert, description, tint = appColors.textMuted, modifier = Modifier.size(20.dp))
        }
        val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = dismiss,
            shape = RoundedCornerShape(18.dp),
            containerColor = appColors.scaffoldBackground,
            tonalElevation = 0.dp,
            shadowElevation = if (landscape) 0.dp else 6.dp,
            border = appColors.popupOutline(),
            modifier = Modifier.widthIn(min = 196.dp).testTag(popupTag)
        ) {
            com.example.ui.util.ClearLandscapePopupElevation()
            content(remember(appColors) { appColors.trackMenuIconPalette() }, dismiss)
        }
    }
}

@Composable
private fun CompactTrackMenuItem(
    label: String,
    icon: ImageVector,
    iconPalette: TrackMenuIconPalette,
    tag: String,
    onClick: () -> Unit
) {
    val appColors = LocalAppColors.current
    DropdownMenuItem(
        text = {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    color = appColors.textPrimary
                )
            )
        },
        leadingIcon = { MenuOptionIconBadge(icon = icon, iconPalette = iconPalette) },
        onClick = onClick,
        modifier = Modifier
            .padding(horizontal = 4.dp)
            .testTag(tag)
    )
}
