package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.R
import com.example.data.model.MusicTrack
import com.example.jam.JamAction
import com.example.jam.JamChatMessage
import com.example.jam.JamConfig
import com.example.jam.JamConnectionState
import com.example.jam.JamInvitePreview
import com.example.jam.JamManager
import com.example.jam.JamParticipant
import com.example.jam.JamPermissions
import com.example.jam.JamPlaybackStatus
import com.example.jam.JamQueueItem
import com.example.jam.JamRole
import com.example.jam.JamRoomMode
import com.example.jam.JamRoomSnapshot
import com.example.jam.JamRoomStatus
import com.example.jam.JamSocketState
import com.example.jam.JamTrackMapper
import com.example.jam.JamTrackResolutionStatus
import com.example.jam.JamUiState
import com.example.ui.theme.AccentButton
import com.example.ui.theme.AccentSwitch
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.accentBrush
import com.example.ui.theme.bouncyClickable
import com.example.ui.theme.clearGlassFrame
import com.example.ui.theme.onAccentGradient
import com.example.ui.theme.popupOutline
import com.example.ui.util.rememberAdaptivePopupMetrics
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class JamTab(val label: String) {
    SESSION("Session"),
    QUEUE("Queue"),
    CHAT("Chat"),
    PEOPLE("People")
}

private val LocalJamFromPlayer = compositionLocalOf { false }
private val LocalJamUsesLiveGlass = compositionLocalOf { false }

@Composable
private fun Modifier.jamInsetSurface(
    shape: Shape,
    emphasized: Boolean = false,
    nonPlayerBorder: BorderStroke? = null
): Modifier {
    val appColors = LocalAppColors.current
    val fromPlayer = LocalJamFromPlayer.current
    val liveGlass = LocalJamUsesLiveGlass.current
    return when {
        fromPlayer && liveGlass -> this.playerPopupInsetGlass(shape, emphasized)
        fromPlayer -> {
            val fill = if (appColors.isDark) {
                Color.White.copy(alpha = if (emphasized) 0.11f else 0.07f)
            } else {
                Color.Black.copy(alpha = if (emphasized) 0.07f else 0.04f)
            }
            val rim = if (appColors.isDark) {
                Color.White.copy(alpha = if (emphasized) 0.24f else 0.14f)
            } else {
                Color.Black.copy(alpha = if (emphasized) 0.16f else 0.09f)
            }
            this.background(fill, shape).border(0.8.dp, rim, shape)
        }
        nonPlayerBorder != null -> this.background(appColors.cardBackground, shape).border(nonPlayerBorder, shape)
        else -> this.background(appColors.cardBackground, shape)
    }
}

@Composable
internal fun JamDialogHost(
    state: JamUiState,
    defaultDisplayName: String,
    currentLocalTrack: MusicTrack?,
    manager: JamManager,
    fromPlayer: Boolean = false
) {
    if (!state.isSheetOpen) return
    val baseColors = LocalAppColors.current
    val hasLiveGlass = fromPlayer && LocalDynamicGlassEnabled.current &&
        (LocalPlayerPopupArtwork.current != null || LocalPlayerPopupBackdrop.current != null)
    val popupColors = remember(baseColors, fromPlayer, hasLiveGlass) {
        when {
            fromPlayer && hasLiveGlass -> baseColors.copy(
                scaffoldBackground = Color.Transparent,
                cardBackground = Color.Transparent,
                cardBackgroundElevated = Color.White.copy(alpha = 0.08f),
                textPrimary = Color.White,
                textSecondary = Color.White.copy(alpha = 0.88f),
                textMuted = Color.White.copy(alpha = 0.72f),
                cardBorder = Color.White.copy(alpha = 0.34f),
                isAmoled = false
            )
            fromPlayer -> {
                val frostedBase = if (baseColors.isDark) {
                    Color(0xFF1A1E2A).copy(alpha = 0.90f)
                } else {
                    Color(0xFFF6F7FB).copy(alpha = 0.94f)
                }
                baseColors.copy(
                    scaffoldBackground = frostedBase,
                    cardBackground = if (baseColors.isDark) {
                        Color.White.copy(alpha = 0.07f)
                    } else {
                        Color.Black.copy(alpha = 0.04f)
                    },
                    cardBackgroundElevated = if (baseColors.isDark) {
                        Color(0xFF232838).copy(alpha = 0.92f)
                    } else {
                        Color.White.copy(alpha = 0.90f)
                    },
                    isAmoled = false
                )
            }
            else -> baseColors
        }
    }
    val config = LocalConfiguration.current
    val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
    val context = LocalContext.current
    var showCloseConfirm by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = { manager.setSheetOpen(false) },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        if (fromPlayer) {
            KeepPlayerPopupWindowClear()
        }
        val dialogContent: @Composable () -> Unit = {
            val appColors = LocalAppColors.current
            val dialogShape = RoundedCornerShape(24.dp)
            val scrimColor = when {
                fromPlayer && hasLiveGlass -> Color.Transparent
                fromPlayer -> Color.Black.copy(alpha = if (baseColors.isDark) 0.38f else 0.24f)
                else -> Color.Black.copy(alpha = 0.56f)
            }
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrimColor)
                    .then(
                        if (fromPlayer) {
                            Modifier.pointerInput(Unit) {
                                detectTapGestures { manager.setSheetOpen(false) }
                            }
                        } else {
                            Modifier
                        }
                    )
                    .safeDrawingPadding()
                    .imePadding()
                    .padding(
                        horizontal = if (landscape) 20.dp else if (config.screenWidthDp < 360) 10.dp else 14.dp,
                        vertical = if (landscape || config.screenHeightDp < 620) 10.dp else 20.dp
                    ),
                contentAlignment = Alignment.Center
            ) {
                val metrics = rememberAdaptivePopupMetrics(maxWidth, maxHeight)
                val dialogMaxWidth = metrics.maxDialogWidth(if (landscape) 680.dp else 420.dp)
                val dialogMaxHeight = metrics.maxDialogHeight(
                    heightFraction = if (landscape) 0.94f else 0.88f,
                    preferredMax = if (landscape) 500.dp else 620.dp
                )
                val surfaceColor = when {
                    fromPlayer && hasLiveGlass -> playerPopupSurfaceColor()
                    fromPlayer -> popupColors.scaffoldBackground
                    appColors.isAmoled -> Color.Black
                    else -> appColors.scaffoldBackground
                }
                val surfaceBorder = when {
                    fromPlayer && hasLiveGlass -> null
                    fromPlayer -> BorderStroke(
                        1.dp,
                        if (baseColors.isDark) Color.White.copy(alpha = 0.26f)
                        else Color.Black.copy(alpha = 0.14f)
                    )
                    else -> appColors.popupOutline()
                }
                val fallbackSheen = remember(baseColors.isDark, baseColors.primaryAccent) {
                    if (baseColors.isDark) {
                        Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.10f),
                                baseColors.primaryAccent.copy(alpha = 0.05f),
                                Color.Transparent
                            )
                        )
                    } else {
                        Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.55f),
                                baseColors.primaryAccent.copy(alpha = 0.05f),
                                Color.Transparent
                            )
                        )
                    }
                }
                Surface(
                    modifier = Modifier
                        .widthIn(max = dialogMaxWidth)
                        .fillMaxWidth()
                        .heightIn(max = dialogMaxHeight)
                        .then(
                            if (fromPlayer) {
                                Modifier.pointerInput(Unit) { detectTapGestures { /* Keep taps inside */ } }
                            } else {
                                Modifier
                            }
                        )
                        .then(
                            when {
                                fromPlayer && hasLiveGlass -> Modifier.playerPopupGlass(dialogShape)
                                fromPlayer -> Modifier.clip(dialogShape)
                                else -> Modifier
                            }
                        )
                        .testTag("jam_dialog_surface"),
                    shape = dialogShape,
                    color = surfaceColor,
                    border = surfaceBorder,
                    shadowElevation = if (fromPlayer && hasLiveGlass) 0.dp else if (fromPlayer) 12.dp else 16.dp
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (fromPlayer && !hasLiveGlass) Modifier.background(fallbackSheen)
                                else Modifier
                            )
                    ) {
                        JamDialogTopChrome(
                            state = state,
                            compact = metrics.isCompact,
                            onDismiss = { manager.setSheetOpen(false) },
                            onCopyCode = { code -> copyToClipboard(context, "Jam code", code) },
                            onShareInvite = { room -> shareJamInvite(context, room) }
                        )

                        JamNoticeBanners(
                            statusNotice = state.statusNotice,
                            errorMessage = state.errorMessage,
                            onDismissNotice = manager::dismissNotice,
                            onDismissError = manager::clearError,
                            modifier = Modifier.padding(
                                horizontal = if (metrics.isCompact) 10.dp else 14.dp,
                                vertical = if (metrics.isCompact) 3.dp else 4.dp
                            )
                        )

                        when {
                            state.isRoomClosed || state.isKicked -> {
                                JamClosedView(
                                    title = if (state.isKicked) "Removed from Jam" else "Jam Ended",
                                    message = state.roomClosedReason ?: "This room is no longer active.",
                                    onBackToLobby = { manager.returnToLobby() },
                                    onCloseSheet = { manager.setSheetOpen(false) }
                                )
                            }

                            state.invitePreview != null && !state.inRoom -> {
                                JamInvitePreviewView(
                                    preview = state.invitePreview,
                                    initialName = state.lastDisplayName.ifBlank { defaultDisplayName },
                                    isLoading = state.isLoading,
                                    onJoin = { name -> manager.joinRoomByInvite(state.invitePreview.inviteId, name) },
                                    onCancel = { manager.dismissInvitePreview() }
                                )
                            }

                            !state.inRoom -> {
                                JamLobbyView(
                                    initialName = state.lastDisplayName.ifBlank { defaultDisplayName },
                                    isLoading = state.isLoading,
                                    onCreateRoom = { name, mode, requireInvite ->
                                        manager.createRoom(name, mode, requireInvite)
                                    },
                                    onJoinRoom = { codeOrInvite, name ->
                                        manager.joinRoomByCode(codeOrInvite, name)
                                    }
                                )
                            }

                            else -> {
                                JamActiveRoomView(
                                    state = state,
                                    room = state.room!!,
                                    currentLocalTrack = currentLocalTrack,
                                    manager = manager,
                                    maxBodyHeight = metrics.maxListHeight(
                                        heightFraction = if (metrics.isVeryShort) 0.56f else 0.62f,
                                        minHeight = 140.dp,
                                        maxHeight = 440.dp
                                    ),
                                    onRequestCloseRoom = { showCloseConfirm = true },
                                    onCopyCode = { copyToClipboard(context, "Jam code", state.room.code) },
                                    onShareInvite = { shareJamInvite(context, state.room) }
                                )
                            }
                        }
                    }
                }
            }

            if (showCloseConfirm) {
                JamCloseRoomConfirmDialog(
                    onDismiss = { showCloseConfirm = false },
                    onConfirmClose = {
                        showCloseConfirm = false
                        manager.closeRoom()
                    }
                )
            }
        }
        CompositionLocalProvider(
            LocalAppColors provides popupColors,
            LocalJamFromPlayer provides fromPlayer,
            LocalJamUsesLiveGlass provides hasLiveGlass
        ) {
            if (fromPlayer) {
                PlayerPopupTheme(popupColors, dialogContent)
            } else {
                dialogContent()
            }
        }
    }
}

@Composable
internal fun JamNoticeBanners(
    statusNotice: String?,
    errorMessage: String?,
    onDismissNotice: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = LocalAppColors.current
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        statusNotice?.let { notice ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(appColors.accentBrush(alpha = 0.14f, over = appColors.cardBackground))
                    .border(BorderStroke(1.dp, appColors.accentBrush(alpha = 0.35f)), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = notice,
                    color = appColors.textPrimary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss",
                    tint = appColors.textMuted,
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismissNotice)
                )
            }
        }
        errorMessage?.let { errMsg ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFFDC2626).copy(alpha = 0.14f))
                    .border(BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.45f)), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = Color(0xFFEF4444),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = errMsg,
                    color = appColors.textPrimary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Dismiss error",
                    tint = appColors.textMuted,
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismissError)
                )
            }
        }
    }
}

@Composable
internal fun JamCloseRoomConfirmDialog(
    onDismiss: () -> Unit,
    onConfirmClose: () -> Unit
) {
    val appColors = LocalAppColors.current
    val shape = RoundedCornerShape(22.dp)
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = shape,
        containerColor = when {
            LocalJamFromPlayer.current -> if (LocalJamUsesLiveGlass.current || appColors.isDark) {
                Color(0xFF1F2433).copy(alpha = 0.94f)
            } else {
                Color(0xFFF6F7FB).copy(alpha = 0.96f)
            }
            appColors.isAmoled -> Color.Black
            else -> appColors.cardBackground
        },
        modifier = Modifier.border(appColors.popupOutline(), shape),
        title = {
            Text(
                "Close Jam room?",
                color = appColors.textPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            )
        },
        text = {
            Text(
                "Everyone in this Jam will be disconnected and the room code will stop working.",
                color = appColors.textSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirmClose) {
                Text("Close Room", color = Color(0xFFEF4444), fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = appColors.textSecondary)
            }
        }
    )
}

@Composable
private fun JamDialogTopChrome(
    state: JamUiState,
    compact: Boolean = false,
    onDismiss: () -> Unit,
    onCopyCode: (String) -> Unit,
    onShareInvite: (JamRoomSnapshot) -> Unit
) {
    val appColors = LocalAppColors.current
    val room = state.room?.takeIf { state.inRoom }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = if (compact) 12.dp else 16.dp,
                end = if (compact) 6.dp else 8.dp,
                top = if (compact) 8.dp else 12.dp,
                bottom = if (compact) 8.dp else 10.dp
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(if (compact) 30.dp else 34.dp)
                .clip(CircleShape)
                .background(appColors.accentBrush()),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Groups,
                contentDescription = null,
                tint = appColors.onAccentGradient,
                modifier = Modifier.size(if (compact) 17.dp else 19.dp)
            )
        }
        Spacer(Modifier.width(if (compact) 8.dp else 10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (room != null) stringResource(R.string.jam_title) else stringResource(R.string.jam_listen_together),
                color = appColors.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (room != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    JamConnectionBadge(state.socketState)
                    Text(
                        text = "• ${room.participantCount}/${room.maxParticipants}",
                        color = appColors.textMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                    Text(
                        text = if (room.mode == JamRoomMode.COLLABORATIVE) "• Collab" else "• Host Only",
                        color = appColors.textMuted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Text(
                    text = stringResource(R.string.jam_subtitle),
                    color = appColors.textMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (room != null) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .jamInsetSurface(RoundedCornerShape(10.dp), emphasized = true)
                    .border(BorderStroke(1.dp, appColors.accentBrush(alpha = 0.45f)), RoundedCornerShape(10.dp))
                    .bouncyClickable { onCopyCode(room.code) }
                    .padding(horizontal = 8.dp, vertical = 5.dp)
                    .testTag("jam_room_code_badge"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = room.code,
                    color = appColors.textPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = "Copy room code",
                    tint = appColors.primaryAccent,
                    modifier = Modifier.size(12.dp)
                )
            }
            IconButton(
                onClick = { onShareInvite(room) },
                modifier = Modifier.size(34.dp).testTag("jam_share_button")
            ) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = "Share invite",
                    tint = appColors.textPrimary,
                    modifier = Modifier.size(17.dp)
                )
            }
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.size(34.dp).testTag("jam_close_dialog_button")
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Close",
                tint = appColors.textMuted,
                modifier = Modifier.size(19.dp)
            )
        }
    }
    HorizontalDivider(color = appColors.cardBorder.copy(alpha = 0.55f))
}

@Composable
internal fun JamConnectionBadge(socketState: JamSocketState) {
    val (label, dotColor) = when (socketState) {
        JamSocketState.CONNECTED -> "Synced" to Color(0xFF22C55E)
        JamSocketState.CONNECTING -> "Connecting…" to Color(0xFFF59E0B)
        JamSocketState.RECONNECTING -> "Reconnecting…" to Color(0xFFF59E0B)
        JamSocketState.DEGRADED -> "Resyncing…" to Color(0xFFF97316)
        JamSocketState.CLOSED -> "Closed" to Color(0xFFEF4444)
        JamSocketState.DISCONNECTED -> "Offline" to Color(0xFF94A3B8)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(dotColor))
        Text(text = label, color = dotColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
internal fun JamLobbyView(
    initialName: String,
    isLoading: Boolean,
    onCreateRoom: (String, JamRoomMode, Boolean) -> Unit,
    onJoinRoom: (String, String) -> Unit,
    scrollable: Boolean = true
) {
    val appColors = LocalAppColors.current
    val compact = rememberAdaptivePopupMetrics().isCompact
    val outerPad = if (compact) 12.dp else 16.dp
    val cardPad = if (compact) 11.dp else 14.dp
    val gap = if (compact) 8.dp else 10.dp
    var displayName by remember(initialName) { mutableStateOf(initialName.ifBlank { "" }) }
    var roomCode by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(JamRoomMode.HOST_ONLY) }
    var requireInvite by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()).padding(outerPad) else Modifier)
            .testTag("jam_lobby_view"),
        verticalArrangement = Arrangement.spacedBy(if (compact) 9.dp else 12.dp)
    ) {
        OutlinedTextField(
            value = displayName,
            onValueChange = { displayName = it.take(JamConfig.MAX_DISPLAY_NAME_LENGTH) },
            label = { Text("Your name") },
            placeholder = { Text("How friends see you") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("jam_display_name_input"),
            shape = RoundedCornerShape(14.dp),
            colors = jamTextFieldColors()
        )

        // Create Room Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .jamInsetSurface(RoundedCornerShape(18.dp), emphasized = true)
                .border(BorderStroke(1.dp, appColors.accentBrush(alpha = 0.28f)), RoundedCornerShape(18.dp))
                .padding(cardPad),
            verticalArrangement = Arrangement.spacedBy(gap)
        ) {
            Text(
                text = "Start a new Jam",
                color = appColors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Up to ${JamConfig.MAX_PARTICIPANTS} listeners synced in real time across devices.",
                color = appColors.textMuted,
                fontSize = 12.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                JamModeChip(
                    label = "Host Only",
                    selected = mode == JamRoomMode.HOST_ONLY,
                    onClick = { mode = JamRoomMode.HOST_ONLY },
                    modifier = Modifier.weight(1f)
                )
                JamModeChip(
                    label = "Collaborative",
                    selected = mode == JamRoomMode.COLLABORATIVE,
                    onClick = { mode = JamRoomMode.COLLABORATIVE },
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Require invite link", color = appColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text("Block joining by room code alone", color = appColors.textMuted, fontSize = 11.sp)
                }
                AccentSwitch(checked = requireInvite, onCheckedChange = { requireInvite = it })
            }
            AccentButton(
                onClick = { onCreateRoom(displayName, mode, requireInvite) },
                enabled = !isLoading && displayName.isNotBlank(),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(44.dp).testTag("jam_create_room_button")
            ) {
                if (isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = appColors.onAccentGradient)
                } else {
                    Text("Create Jam", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
        }

        // Join Room Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .jamInsetSurface(
                    RoundedCornerShape(18.dp),
                    nonPlayerBorder = BorderStroke(1.dp, appColors.cardBorder.copy(alpha = 0.75f))
                )
                .padding(cardPad),
            verticalArrangement = Arrangement.spacedBy(gap)
        ) {
            Text(
                text = "Join a Jam",
                color = appColors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
            OutlinedTextField(
                value = roomCode,
                onValueChange = { input ->
                    // Allow pasting full invite links or typing 6-char room code.
                    roomCode = if (input.contains("invite", ignoreCase = true) || input.length > JamConfig.ROOM_CODE_LENGTH) {
                        input.trim()
                    } else {
                        JamTrackMapper.normalizeRoomCode(input)
                    }
                },
                label = { Text("Room code or invite link") },
                placeholder = { Text("e.g. AB7K9P") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    imeAction = ImeAction.Go
                ),
                keyboardActions = KeyboardActions(
                    onGo = { if (!isLoading && roomCode.isNotBlank() && displayName.isNotBlank()) onJoinRoom(roomCode, displayName) }
                ),
                modifier = Modifier.fillMaxWidth().testTag("jam_join_code_input"),
                shape = RoundedCornerShape(14.dp),
                colors = jamTextFieldColors()
            )
            val canJoin = !isLoading && displayName.isNotBlank() &&
                (JamTrackMapper.isValidRoomCode(roomCode) || JamTrackMapper.parseInviteIdFromInput(roomCode) != null)
            OutlinedButton(
                onClick = { onJoinRoom(roomCode, displayName) },
                enabled = canJoin,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.2.dp, appColors.accentBrush(alpha = if (canJoin) 0.75f else 0.25f)),
                modifier = Modifier.fillMaxWidth().height(44.dp).testTag("jam_join_room_button")
            ) {
                Text(
                    "Join Jam",
                    color = if (canJoin) appColors.textPrimary else appColors.textMuted,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp
                )
            }
        }
    }
}

@Composable
internal fun JamInvitePreviewView(
    preview: JamInvitePreview,
    initialName: String,
    isLoading: Boolean,
    onJoin: (String) -> Unit,
    onCancel: () -> Unit
) {
    val appColors = LocalAppColors.current
    val compact = rememberAdaptivePopupMetrics().isCompact
    var displayName by remember(initialName) { mutableStateOf(initialName) }
    val blocked = preview.status == JamRoomStatus.CLOSED || preview.isFull

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(if (compact) 14.dp else 18.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 9.dp else 12.dp)
    ) {
        Text("You're invited to a Jam", color = appColors.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .jamInsetSurface(RoundedCornerShape(16.dp), emphasized = true)
                .border(BorderStroke(1.dp, appColors.accentBrush(alpha = 0.35f)), RoundedCornerShape(16.dp))
                .padding(if (compact) 12.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = if (preview.mode == JamRoomMode.COLLABORATIVE) "Collaborative Jam" else "Host Only Jam",
                color = appColors.textPrimary,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "${preview.participantCount}/${preview.maxParticipants} listeners connected",
                color = appColors.textMuted,
                fontSize = 12.sp
            )
            preview.currentTrackTitle?.let {
                Text("Now playing: $it", color = appColors.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (preview.status == JamRoomStatus.CLOSED) {
                Text("This room has already closed.", color = Color(0xFFEF4444), fontSize = 12.sp, fontWeight = FontWeight.Medium)
            } else if (preview.isFull) {
                Text("This room is currently full.", color = Color(0xFFF59E0B), fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
        if (!blocked) {
            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it.take(JamConfig.MAX_DISPLAY_NAME_LENGTH) },
                label = { Text("Your name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = jamTextFieldColors()
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = onCancel,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, appColors.cardBorder),
                modifier = Modifier.weight(1f).height(44.dp)
            ) { Text("Back", color = appColors.textSecondary) }
            if (!blocked) {
                AccentButton(
                    onClick = { onJoin(displayName) },
                    enabled = !isLoading && displayName.isNotBlank(),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f).height(44.dp)
                ) {
                    if (isLoading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = appColors.onAccentGradient)
                    else Text("Join", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
internal fun JamClosedView(
    title: String,
    message: String,
    onBackToLobby: () -> Unit,
    onCloseSheet: (() -> Unit)? = null
) {
    val appColors = LocalAppColors.current
    val compact = rememberAdaptivePopupMetrics().isCompact
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(if (compact) 16.dp else 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp)
    ) {
        Icon(
            Icons.Rounded.Groups,
            contentDescription = null,
            tint = appColors.primaryAccent.copy(alpha = 0.75f),
            modifier = Modifier.size(if (compact) 36.dp else 42.dp)
        )
        Text(title, color = appColors.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(message, color = appColors.textSecondary, fontSize = 13.sp)
        Spacer(Modifier.height(if (compact) 2.dp else 4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onCloseSheet != null) {
                OutlinedButton(
                    onClick = onCloseSheet,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, appColors.cardBorder),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.weight(1f).height(44.dp)
                ) {
                    Text(
                        text = "Dismiss",
                        color = appColors.textSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            AccentButton(
                onClick = onBackToLobby,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.weight(1f).height(44.dp)
            ) {
                Text(
                    text = "Start / Join",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun JamActiveRoomView(
    state: JamUiState,
    room: JamRoomSnapshot,
    currentLocalTrack: MusicTrack?,
    manager: JamManager,
    maxBodyHeight: androidx.compose.ui.unit.Dp,
    onRequestCloseRoom: () -> Unit,
    onCopyCode: () -> Unit,
    onShareInvite: () -> Unit
) {
    val appColors = LocalAppColors.current
    val compact = rememberAdaptivePopupMetrics().isCompact
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = JamTab.entries
    val tabHorizontalPad = if (compact) 12.dp else 16.dp
    val listMaxHeight = (maxBodyHeight - 72.dp).coerceAtLeast(110.dp)

    Column(modifier = Modifier.fillMaxWidth()) {
        // Segmented pill tabs
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = tabHorizontalPad, vertical = if (compact) 6.dp else 10.dp)
                .then(
                    if (LocalJamFromPlayer.current) Modifier.jamInsetSurface(RoundedCornerShape(14.dp))
                    else Modifier.clearGlassFrame(appColors, RoundedCornerShape(14.dp))
                )
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                tabs.forEachIndexed { index, tab ->
                    val selected = selectedTab == index
                    val textColor by animateColorAsState(
                        if (selected) appColors.onAccentGradient else appColors.textMuted,
                        animationSpec = tween(180),
                        label = "jam_tab_color_$index"
                    )
                    val label = when (tab) {
                        JamTab.QUEUE -> if (room.queue.items.isNotEmpty()) "Queue (${room.queue.items.size})" else "Queue"
                        JamTab.CHAT -> if (state.chatMessages.isNotEmpty()) "Chat (${state.chatMessages.size})" else "Chat"
                        JamTab.PEOPLE -> "People (${room.participantCount})"
                        else -> tab.label
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .then(
                                if (selected) Modifier.background(appColors.accentBrush())
                                else Modifier
                            )
                            .bouncyClickable { selectedTab = index }
                            .padding(vertical = if (compact) 6.dp else 8.dp)
                            .testTag("jam_tab_${tab.name.lowercase()}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = textColor,
                            fontSize = if (compact) 11.sp else 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Box(modifier = Modifier.fillMaxWidth().heightIn(max = maxBodyHeight)) {
            when (tabs[selectedTab]) {
                JamTab.SESSION -> JamSessionTab(
                    state = state,
                    room = room,
                    currentLocalTrack = currentLocalTrack,
                    manager = manager
                )

                JamTab.QUEUE -> JamQueueTab(
                    state = state,
                    room = room,
                    currentLocalTrack = currentLocalTrack,
                    manager = manager,
                    horizontalPaddingDp = tabHorizontalPad,
                    listModifier = Modifier.heightIn(max = listMaxHeight)
                )

                JamTab.CHAT -> JamChatTab(
                    messages = state.chatMessages,
                    selfParticipantId = state.selfParticipant?.id,
                    onSendMessage = manager::sendChatMessage,
                    horizontalPaddingDp = tabHorizontalPad,
                    listModifier = Modifier.heightIn(max = listMaxHeight)
                )

                JamTab.PEOPLE -> JamPeopleAndSettingsTab(
                    state = state,
                    room = room,
                    manager = manager,
                    onCopyCode = onCopyCode,
                    onShareInvite = onShareInvite,
                    onRequestCloseRoom = onRequestCloseRoom
                )
            }
        }
    }
}

@Composable
internal fun JamSessionTab(
    state: JamUiState,
    room: JamRoomSnapshot,
    currentLocalTrack: MusicTrack?,
    manager: JamManager,
    scrollable: Boolean = true
) {
    val appColors = LocalAppColors.current
    val playback = room.playback
    val track = playback.track
    var livePosMs by remember(playback.revision, playback.track?.trackId) {
        mutableLongStateOf(manager.projectedPositionMs())
    }
    var isDragging by remember { mutableStateOf(false) }
    var dragPosMs by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(playback.revision, playback.status, playback.track?.trackId) {
        while (playback.status == JamPlaybackStatus.PLAYING && track != null) {
            if (!isDragging) {
                livePosMs = manager.projectedPositionMs()
            }
            delay(250L)
        }
        if (!isDragging) {
            livePosMs = manager.projectedPositionMs()
        }
    }

    val metrics = rememberAdaptivePopupMetrics()
    val compact = metrics.isCompact
    val veryShort = metrics.isVeryShort
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (scrollable) {
                    Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = if (compact) 12.dp else 16.dp, vertical = if (compact) 6.dp else 8.dp)
                } else Modifier
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (veryShort) 8.dp else if (compact) 10.dp else 12.dp)
    ) {
        // Artwork + track info
        if (track == null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .jamInsetSurface(
                        RoundedCornerShape(18.dp),
                        nonPlayerBorder = BorderStroke(1.dp, appColors.cardBorder.copy(alpha = 0.65f))
                    )
                    .padding(vertical = if (compact) 16.dp else 24.dp, horizontal = if (compact) 14.dp else 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp)
            ) {
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = appColors.primaryAccent.copy(alpha = 0.7f), modifier = Modifier.size(if (compact) 30.dp else 36.dp))
                Text("Nothing playing in this Jam yet", color = appColors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = if (compact) 14.sp else 15.sp)
                Text(
                    if (state.canControlPlayback) "Share your current song or add tracks from Queue."
                    else "Waiting for the host to start playback.",
                    color = appColors.textMuted,
                    fontSize = 12.sp
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .jamInsetSurface(RoundedCornerShape(18.dp), emphasized = true)
                    .border(BorderStroke(1.dp, appColors.accentBrush(alpha = 0.25f)), RoundedCornerShape(18.dp))
                    .padding(if (compact) 10.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(if (veryShort) 52.dp else if (compact) 58.dp else 68.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(appColors.accentBrush(alpha = 0.2f, over = appColors.scaffoldBackground)),
                    contentAlignment = Alignment.Center
                ) {
                    if (!track.artworkUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = track.artworkUrl,
                            contentDescription = track.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = appColors.textMuted, modifier = Modifier.size(28.dp))
                    }
                }
                Spacer(Modifier.width(if (compact) 10.dp else 12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = track.title,
                        color = appColors.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = if (compact) 14.sp else 15.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = track.artistDisplay,
                        color = appColors.textSecondary,
                        fontSize = if (compact) 12.sp else 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    track.album?.let {
                        Text(it, color = appColors.textMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            // Local resolution indicator
            if (state.isResolvingTrack) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = appColors.primaryAccent)
                    Text("Resolving track on your device…", color = appColors.textMuted, fontSize = 12.sp)
                }
            } else if (state.localResolutionStatus != null && state.localResolutionStatus != JamTrackResolutionStatus.RESOLVED) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFF59E0B).copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(16.dp))
                    Text(
                        text = state.localResolutionReason ?: "Unable to play this track on your device.",
                        color = appColors.textPrimary,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Scrubber
            val durationMs = (track.durationMs ?: 0L).coerceAtLeast(1_000L)
            val sliderValue = if (isDragging) dragPosMs else livePosMs.coerceIn(0L, durationMs).toFloat()
            Column(modifier = Modifier.fillMaxWidth()) {
                Slider(
                    value = sliderValue,
                    onValueChange = {
                        if (state.canControlPlayback) {
                            isDragging = true
                            dragPosMs = it
                        }
                    },
                    onValueChangeFinished = {
                        if (state.canControlPlayback && isDragging) {
                            val target = dragPosMs.toLong()
                            isDragging = false
                            livePosMs = target
                            manager.seekTo(target)
                        }
                    },
                    valueRange = 0f..durationMs.toFloat(),
                    enabled = state.canControlPlayback,
                    colors = SliderDefaults.colors(
                        thumbColor = appColors.primaryAccent,
                        activeTrackColor = appColors.primaryAccent,
                        inactiveTrackColor = appColors.cardBorder
                    )
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(formatJamDuration(sliderValue.toLong()), color = appColors.textMuted, fontSize = 11.sp)
                    Text(
                        text = if (state.lastRttMs > 0L) "RTT ${state.lastRttMs}ms" else "Synced clock",
                        color = appColors.textMuted,
                        fontSize = 11.sp
                    )
                    Text(formatJamDuration(track.durationMs ?: 0L), color = appColors.textMuted, fontSize = 11.sp)
                }
            }

            // Transport Controls
            val secondaryBtnSize = if (veryShort) 40.dp else 44.dp
            val playBtnSize = if (veryShort) 50.dp else 56.dp
            Row(
                horizontalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(secondaryBtnSize)
                        .clip(CircleShape)
                        .jamInsetSurface(
                            CircleShape,
                            emphasized = true,
                            nonPlayerBorder = BorderStroke(1.dp, appColors.cardBorder)
                        )
                        .bouncyClickable(enabled = state.canControlPlayback) { manager.skipPrevious(livePosMs) }
                        .testTag("jam_previous_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "Previous track",
                        tint = if (state.canControlPlayback) appColors.textPrimary else appColors.textMuted,
                        modifier = Modifier.size(if (veryShort) 21.dp else 23.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(playBtnSize)
                        .clip(CircleShape)
                        .background(
                            if (state.canControlPlayback) appColors.accentBrush()
                            else appColors.accentBrush(alpha = 0.25f, over = appColors.cardBackground)
                        )
                        .bouncyClickable(enabled = state.canControlPlayback) { manager.togglePlayPause() }
                        .testTag("jam_play_pause_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (playback.status == JamPlaybackStatus.PLAYING) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playback.status == JamPlaybackStatus.PLAYING) "Pause" else "Play",
                        tint = if (state.canControlPlayback) appColors.onAccentGradient else appColors.textMuted,
                        modifier = Modifier.size(if (veryShort) 26.dp else 30.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(secondaryBtnSize)
                        .clip(CircleShape)
                        .jamInsetSurface(
                            CircleShape,
                            emphasized = true,
                            nonPlayerBorder = BorderStroke(1.dp, appColors.cardBorder)
                        )
                        .bouncyClickable(enabled = state.canControlPlayback) { manager.skipNext() }
                        .testTag("jam_skip_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Skip next",
                        tint = if (state.canControlPlayback) appColors.textPrimary else appColors.textMuted,
                        modifier = Modifier.size(if (veryShort) 21.dp else 23.dp)
                    )
                }
            }

            if (!state.canControlPlayback) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.Lock, contentDescription = null, tint = appColors.textMuted, modifier = Modifier.size(13.dp))
                    Text("Host controls playback in Host Only mode", color = appColors.textMuted, fontSize = 11.sp)
                }
            }
        }

        if (currentLocalTrack != null && state.canControlPlayback) {
            OutlinedButton(
                onClick = { manager.shareCurrentLocalTrack() },
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, appColors.accentBrush(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth().testTag("jam_share_current_track_button")
            ) {
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = appColors.primaryAccent, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "Play \"${currentLocalTrack.cleanTitle}\" in Jam",
                    color = appColors.textPrimary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (scrollable) Spacer(Modifier.height(6.dp))
    }
}

@Composable
internal fun JamQueueTab(
    state: JamUiState,
    room: JamRoomSnapshot,
    currentLocalTrack: MusicTrack?,
    manager: JamManager,
    horizontalPaddingDp: androidx.compose.ui.unit.Dp = 16.dp,
    listModifier: Modifier = Modifier.heightIn(max = 360.dp)
) {
    val appColors = LocalAppColors.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPaddingDp)
    ) {
        if (state.canAddToQueue) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = state.queueSearchQuery,
                    onValueChange = manager::updateQueueSearchQuery,
                    placeholder = { Text("Search songs to add…", fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (state.queueSearchQuery.isNotEmpty()) {
                            IconButton(onClick = { manager.updateQueueSearchQuery("") }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear", modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = jamTextFieldColors(),
                    modifier = Modifier.weight(1f).testTag("jam_queue_search_input")
                )
                if (currentLocalTrack != null) {
                    IconButton(
                        onClick = { manager.addCurrentTrackToQueue(playNext = false) },
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(appColors.accentBrush(alpha = 0.16f, over = appColors.cardBackground))
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = "Add current track", tint = appColors.textPrimary)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        LazyColumn(
            modifier = Modifier.fillMaxWidth().then(listModifier),
            contentPadding = PaddingValues(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (state.isSearchingQueue) {
                item("searching") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = appColors.primaryAccent)
                        Spacer(Modifier.width(8.dp))
                        Text("Searching…", color = appColors.textMuted, fontSize = 12.sp)
                    }
                }
            } else if (state.queueSearchQuery.trim().length >= 2) {
                items(state.queueSearchResults, key = { "search_${it.id}" }) { track ->
                    JamSearchQueueResultRow(
                        track = track,
                        onAdd = {
                            manager.addTrackToQueue(track, playNext = false)
                            manager.updateQueueSearchQuery("")
                        },
                        onPlayNext = {
                            manager.addTrackToQueue(track, playNext = true)
                            manager.updateQueueSearchQuery("")
                        }
                    )
                }
            } else {
                if (room.queue.items.isNotEmpty() && state.canClearQueue) {
                    item("queue_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Up next (${room.queue.items.size})", color = appColors.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            TextButton(onClick = manager::clearQueue) {
                                Text("Clear", color = Color(0xFFEF4444), fontSize = 12.sp)
                            }
                        }
                    }
                }
                if (room.queue.items.isEmpty()) {
                    item("queue_empty") {
                        val compactEmpty = rememberAdaptivePopupMetrics().isCompact
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = if (compactEmpty) 18.dp else 30.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Shared queue is empty", color = appColors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(
                                if (state.canAddToQueue) "Search above to queue songs for everyone."
                                else "Ask the host to enable Collaborative mode to add songs.",
                                color = appColors.textMuted,
                                fontSize = 12.sp
                            )
                        }
                    }
                } else {
                    itemsIndexed(room.queue.items, key = { _, item -> item.itemId }) { index, item ->
                        JamQueueRow(
                            item = item,
                            canManage = state.canManageQueue,
                            canMoveUp = index > 0,
                            canMoveDown = index < room.queue.items.lastIndex,
                            onMoveUp = { manager.reorderQueueItem(item.itemId, index - 1) },
                            onMoveDown = { manager.reorderQueueItem(item.itemId, index + 1) },
                            onRemove = { manager.removeQueueItem(item.itemId) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun JamSearchQueueResultRow(
    track: MusicTrack,
    onAdd: () -> Unit,
    onPlayNext: () -> Unit
) {
    val appColors = LocalAppColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .jamInsetSurface(RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = track.coverUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(appColors.scaffoldBackground)
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(track.cleanTitle, color = appColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, color = appColors.textMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = onPlayNext, contentPadding = PaddingValues(horizontal = 8.dp)) {
            Text("Next", fontSize = 11.sp, color = appColors.textSecondary)
        }
        IconButton(onClick = onAdd, modifier = Modifier.size(32.dp)) {
            Icon(Icons.Rounded.Add, contentDescription = "Add to queue", tint = appColors.primaryAccent, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun JamQueueRow(
    item: JamQueueItem,
    canManage: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit
) {
    val appColors = LocalAppColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .jamInsetSurface(RoundedCornerShape(14.dp))
            .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(appColors.scaffoldBackground),
            contentAlignment = Alignment.Center
        ) {
            if (!item.track.artworkUrl.isNullOrBlank()) {
                AsyncImage(model = item.track.artworkUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = appColors.textMuted, modifier = Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(item.track.title, color = appColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${item.track.artistDisplay} • Added by ${item.addedBy.displayName}",
                color = appColors.textMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (canManage) {
            IconButton(onClick = onMoveUp, enabled = canMoveUp, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move up", tint = if (canMoveUp) appColors.textSecondary else appColors.textMuted.copy(alpha = 0.35f), modifier = Modifier.size(16.dp))
            }
            IconButton(onClick = onMoveDown, enabled = canMoveDown, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move down", tint = if (canMoveDown) appColors.textSecondary else appColors.textMuted.copy(alpha = 0.35f), modifier = Modifier.size(16.dp))
            }
            IconButton(onClick = onRemove, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove", tint = appColors.textMuted, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
internal fun JamChatTab(
    messages: List<JamChatMessage>,
    selfParticipantId: String?,
    onSendMessage: (String) -> Unit,
    horizontalPaddingDp: androidx.compose.ui.unit.Dp = 16.dp,
    listModifier: Modifier = Modifier.heightIn(max = 310.dp)
) {
    val appColors = LocalAppColors.current
    val compact = rememberAdaptivePopupMetrics().isCompact
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = horizontalPaddingDp)) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().then(listModifier),
            contentPadding = PaddingValues(vertical = if (compact) 6.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp)
        ) {
            if (messages.isEmpty()) {
                item("chat_empty") {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = if (compact) 20.dp else 36.dp), contentAlignment = Alignment.Center) {
                        Text("No messages yet. Say hi to your Jam!", color = appColors.textMuted, fontSize = 13.sp)
                    }
                }
            } else {
                items(messages, key = { it.id }) { message ->
                    JamChatBubble(message = message, isSelf = message.participantId == selfParticipantId)
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = if (compact) 10.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(JamConfig.MAX_CHAT_LENGTH) },
                placeholder = { Text("Message the room…", fontSize = 13.sp) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    if (draft.isNotBlank()) {
                        onSendMessage(draft)
                        draft = ""
                    }
                }),
                shape = RoundedCornerShape(16.dp),
                colors = jamTextFieldColors(),
                modifier = Modifier.weight(1f).testTag("jam_chat_input")
            )
            val canSend = draft.isNotBlank()
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .then(
                        if (canSend) Modifier.background(appColors.accentBrush())
                        else Modifier.jamInsetSurface(CircleShape)
                    )
                    .bouncyClickable(enabled = canSend) {
                        onSendMessage(draft)
                        draft = ""
                    }
                    .testTag("jam_chat_send_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = "Send message",
                    tint = if (canSend) appColors.onAccentGradient else appColors.textMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun JamChatBubble(message: JamChatMessage, isSelf: Boolean) {
    val appColors = LocalAppColors.current
    val timeText = remember(message.createdAt) {
        if (message.createdAt > 0L) SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.createdAt)) else ""
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isSelf) Alignment.End else Alignment.Start
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
        ) {
            Text(
                text = if (isSelf) "You" else message.displayName,
                color = appColors.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            if (message.role != JamRole.PARTICIPANT) {
                Text(
                    text = if (message.role == JamRole.HOST) "HOST" else "CO-HOST",
                    color = appColors.primaryAccent,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            if (timeText.isNotEmpty()) {
                Text(timeText, color = appColors.textMuted.copy(alpha = 0.7f), fontSize = 10.sp)
            }
        }
        Box(
            modifier = Modifier
                .widthIn(max = 280.dp)
                .clip(RoundedCornerShape(14.dp))
                .then(
                    if (isSelf) Modifier.background(appColors.accentBrush())
                    else Modifier.jamInsetSurface(RoundedCornerShape(14.dp))
                )
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Text(
                text = message.text,
                color = if (isSelf) appColors.onAccentGradient else appColors.textPrimary,
                fontSize = 13.sp
            )
        }
    }
}

@Composable
internal fun JamPeopleAndSettingsTab(
    state: JamUiState,
    room: JamRoomSnapshot,
    manager: JamManager,
    onCopyCode: () -> Unit,
    onShareInvite: () -> Unit,
    onRequestCloseRoom: () -> Unit
) {
    val appColors = LocalAppColors.current
    val compact = rememberAdaptivePopupMetrics().isCompact

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = if (compact) 12.dp else 16.dp, vertical = if (compact) 6.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp)
    ) {
        Text(
            text = "Listeners (${room.participantCount}/${room.maxParticipants})",
            color = appColors.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
        room.participants.forEach { participant ->
            JamParticipantRow(
                participant = participant,
                isSelf = participant.id == state.selfParticipant?.id,
                actorRole = state.selfRole,
                roomMode = room.mode,
                onSetRole = { newRole -> manager.setParticipantRole(participant.id, newRole) },
                onKick = { manager.kickParticipant(participant.id) }
            )
        }

        HorizontalDivider(color = appColors.cardBorder.copy(alpha = 0.6f), modifier = Modifier.padding(vertical = 4.dp))

        // Room Controls / Settings
        Text("Room Settings", color = appColors.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)

        if (state.isHost) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                JamModeChip(
                    label = "Host Only",
                    selected = room.mode == JamRoomMode.HOST_ONLY,
                    onClick = { manager.setRoomMode(JamRoomMode.HOST_ONLY) },
                    modifier = Modifier.weight(1f)
                )
                JamModeChip(
                    label = "Collaborative",
                    selected = room.mode == JamRoomMode.COLLABORATIVE,
                    onClick = { manager.setRoomMode(JamRoomMode.COLLABORATIVE) },
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Require invite link", color = appColors.textPrimary, fontSize = 13.sp)
                    Text("Only invite link holders can join", color = appColors.textMuted, fontSize = 11.sp)
                }
                AccentSwitch(
                    checked = room.requireInvite,
                    onCheckedChange = { manager.setRoomMode(room.mode, requireInvite = it) }
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onCopyCode,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, appColors.accentBrush(alpha = 0.45f)),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = appColors.primaryAccent, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text(room.code, color = appColors.textPrimary, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = onShareInvite,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, appColors.cardBorder),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.Share, contentDescription = null, tint = appColors.textPrimary, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text("Invite", color = appColors.textPrimary, fontSize = 12.sp)
            }
        }

        OutlinedButton(
            onClick = {
                if (state.socketState == JamSocketState.CONNECTED) manager.resyncNow()
                else manager.reconnectNow()
            },
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, appColors.cardBorder),
            modifier = Modifier.fillMaxWidth().testTag("jam_resync_button")
        ) {
            Icon(Icons.Rounded.Sync, contentDescription = null, tint = appColors.primaryAccent, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                if (state.socketState == JamSocketState.CONNECTED) "Resync Playback" else "Reconnect",
                color = appColors.textPrimary,
                fontSize = 12.sp
            )
        }

        if (state.canRotateInvite) {
            OutlinedButton(
                onClick = manager::rotateInvite,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, appColors.cardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, tint = appColors.textPrimary, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text("Rotate Invite Link", color = appColors.textPrimary, fontSize = 12.sp)
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = manager::leaveRoom,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, appColors.cardBorder),
                modifier = Modifier.weight(1f).testTag("jam_leave_room_button")
            ) {
                Text("Leave Jam", color = appColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            if (state.isHost) {
                OutlinedButton(
                    onClick = onRequestCloseRoom,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.6f)),
                    modifier = Modifier.weight(1f).testTag("jam_close_room_button")
                ) {
                    Text("Close Room", color = Color(0xFFEF4444), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
internal fun JamParticipantRow(
    participant: JamParticipant,
    isSelf: Boolean,
    actorRole: JamRole,
    roomMode: JamRoomMode,
    onSetRole: (JamRole) -> Unit,
    onKick: () -> Unit
) {
    val appColors = LocalAppColors.current
    var menuExpanded by remember { mutableStateOf(false) }
    val canSetRole = !isSelf && JamPermissions.hasPermission(actorRole, roomMode, JamAction.PARTICIPANT_SET_ROLE, participant.role)
    val canKick = !isSelf && JamPermissions.hasPermission(actorRole, roomMode, JamAction.PARTICIPANT_KICK, participant.role)
    val dotColor = when (participant.connectionState) {
        JamConnectionState.ONLINE -> Color(0xFF22C55E)
        JamConnectionState.RECONNECTING -> Color(0xFFF59E0B)
        JamConnectionState.OFFLINE -> Color(0xFF94A3B8)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .jamInsetSurface(RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(appColors.accentBrush(alpha = 0.2f, over = appColors.scaffoldBackground)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = participant.displayName.take(2).uppercase(),
                    color = appColors.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .align(Alignment.BottomEnd)
                    .clip(CircleShape)
                    .background(dotColor)
                    .border(BorderStroke(1.5.dp, appColors.cardBackground), CircleShape)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (isSelf) "${participant.displayName} (You)" else participant.displayName,
                    color = appColors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val roleLabel = when (participant.role) {
                    JamRole.HOST -> "HOST"
                    JamRole.CO_HOST -> "CO-HOST"
                    JamRole.PARTICIPANT -> null
                }
                if (roleLabel != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(appColors.accentBrush(alpha = 0.18f, over = appColors.cardBackground))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(roleLabel, color = appColors.primaryAccent, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            participant.trackResolution?.let { res ->
                val statusText = when (res.status) {
                    JamTrackResolutionStatus.RESOLVED -> "Track ready"
                    JamTrackResolutionStatus.UNAVAILABLE -> "Track unavailable"
                    JamTrackResolutionStatus.REGION_RESTRICTED -> "Region restricted"
                    JamTrackResolutionStatus.LOCAL_ONLY -> "Local-only track"
                    JamTrackResolutionStatus.ERROR -> "Track load error"
                }
                Text(
                    text = statusText,
                    color = if (res.status == JamTrackResolutionStatus.RESOLVED) Color(0xFF22C55E) else Color(0xFFF59E0B),
                    fontSize = 11.sp
                )
            }
        }
        if (canSetRole || canKick) {
            Box {
                IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "Participant options", tint = appColors.textMuted, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = when {
                        LocalJamFromPlayer.current -> if (LocalJamUsesLiveGlass.current || appColors.isDark) {
                            Color(0xFF1F2433).copy(alpha = 0.94f)
                        } else {
                            Color(0xFFF6F7FB).copy(alpha = 0.96f)
                        }
                        appColors.isAmoled -> Color.Black
                        else -> appColors.cardBackground
                    }
                ) {
                    if (canSetRole) {
                        if (participant.role == JamRole.PARTICIPANT) {
                            DropdownMenuItem(
                                text = { Text("Promote to Co-host", color = appColors.textPrimary) },
                                onClick = { menuExpanded = false; onSetRole(JamRole.CO_HOST) }
                            )
                        } else if (participant.role == JamRole.CO_HOST) {
                            DropdownMenuItem(
                                text = { Text("Demote to Listener", color = appColors.textPrimary) },
                                onClick = { menuExpanded = false; onSetRole(JamRole.PARTICIPANT) }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Transfer Host", color = appColors.textPrimary) },
                            leadingIcon = { Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            onClick = { menuExpanded = false; onSetRole(JamRole.HOST) }
                        )
                    }
                    if (canKick) {
                        DropdownMenuItem(
                            text = { Text("Remove from room", color = Color(0xFFEF4444)) },
                            onClick = { menuExpanded = false; onKick() }
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun JamModeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = LocalAppColors.current
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .then(
                if (selected) Modifier.background(appColors.accentBrush())
                else if (LocalJamFromPlayer.current) Modifier.jamInsetSurface(RoundedCornerShape(12.dp))
                else Modifier
                    .background(appColors.scaffoldBackground.copy(alpha = 0.6f))
                    .border(BorderStroke(1.dp, appColors.cardBorder), RoundedCornerShape(12.dp))
            )
            .bouncyClickable(onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) appColors.onAccentGradient else appColors.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
internal fun jamTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = LocalAppColors.current.primaryAccent,
    unfocusedBorderColor = LocalAppColors.current.cardBorder,
    focusedTextColor = LocalAppColors.current.textPrimary,
    unfocusedTextColor = LocalAppColors.current.textPrimary,
    focusedLabelColor = LocalAppColors.current.primaryAccent,
    unfocusedLabelColor = LocalAppColors.current.textMuted,
    cursorColor = LocalAppColors.current.primaryAccent
)

internal fun formatJamDuration(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%d:%02d", minutes, seconds)
}

internal fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "Copied $text", Toast.LENGTH_SHORT).show()
}

internal fun shareJamInvite(context: Context, room: JamRoomSnapshot) {
    val inviteUrl = JamTrackMapper.buildInviteShareUrl(room.inviteId)
    val message = "Join my WavTape Jam!\nRoom code: ${room.code}\nInvite link: $inviteUrl"
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, message)
    }
    context.startActivity(Intent.createChooser(intent, "Share WavTape Jam"))
}
