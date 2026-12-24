package com.example.ui.screens.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.XtremeMusicApp
import com.example.data.model.MusicTrack
import com.example.jam.JamConfig
import com.example.jam.JamManager
import com.example.jam.JamRole
import com.example.jam.JamRoomMode
import com.example.jam.JamSocketState
import com.example.ui.components.JamChatTab
import com.example.ui.components.JamCloseRoomConfirmDialog
import com.example.ui.components.JamClosedView
import com.example.ui.components.JamConnectionBadge
import com.example.ui.components.JamInvitePreviewView
import com.example.ui.components.JamLobbyView
import com.example.ui.components.JamModeChip
import com.example.ui.components.JamNoticeBanners
import com.example.ui.components.JamParticipantRow
import com.example.ui.components.JamQueueTab
import com.example.ui.components.JamSessionTab
import com.example.ui.components.copyToClipboard
import com.example.ui.components.shareJamInvite
import com.example.ui.theme.AccentSwitch
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.accentBrush
import com.example.ui.theme.liquidGlassCard

/**
 * Dedicated WavTape Jam sub-settings page. Shares the exact same [JamManager] singleton and
 * [JamUiState] flow as the Home header popup so both stay continuously synchronized.
 */
@Composable
internal fun WavTapeJamPage(
    defaultDisplayName: String,
    currentLocalTrack: MusicTrack?,
    modifier: Modifier = Modifier,
    jamManager: JamManager? = (LocalContext.current.applicationContext as? XtremeMusicApp)?.jamManager
) {
    val appColors = LocalAppColors.current
    val context = LocalContext.current

    if (jamManager == null) {
        Box(
            modifier = modifier.fillMaxSize().padding(24.dp).testTag("wavtape_jam_page"),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "WavTape Jam is unavailable in this environment.",
                color = appColors.textSecondary,
                style = MaterialTheme.typography.bodyMedium
            )
        }
        return
    }

    val state by jamManager.uiState.collectAsStateWithLifecycle()
    val room = state.room?.takeIf { state.inRoom }
    var showCloseConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(jamManager) {
        jamManager.ensureSessionRestored()
    }

    if (showCloseConfirm) {
        JamCloseRoomConfirmDialog(
            onDismiss = { showCloseConfirm = false },
            onConfirmClose = {
                showCloseConfirm = false
                jamManager.closeRoom()
            }
        )
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("wavtape_jam_page"),
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 160.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Overview header text matching sub-settings pages
        item("intro") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Listen Together",
                    color = appColors.textPrimary,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Manage your Jam room, synchronized playback, shared queue, participants, and chat from one place.",
                    color = appColors.textSecondary,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        if (state.statusNotice != null || state.errorMessage != null) {
            item("banners") {
                JamNoticeBanners(
                    statusNotice = state.statusNotice,
                    errorMessage = state.errorMessage,
                    onDismissNotice = jamManager::dismissNotice,
                    onDismissError = jamManager::clearError
                )
            }
        }

        // 1. Status & Connection Card
        item("connection_status") {
            JamSettingsCard(
                title = "Status & Connection",
                subtitle = if (room != null) "Live session details and recovery" else "Not currently in a room"
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(appColors.accentBrush(alpha = if (room != null) 0.24f else 0.14f, over = appColors.scaffoldBackground)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Groups,
                            contentDescription = null,
                            tint = appColors.primaryAccent,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = when {
                                room != null -> "Active Room • ${room.code}"
                                state.isKicked -> "Removed from Jam"
                                state.isRoomClosed -> "Room Closed"
                                else -> "Ready to Jam"
                            },
                            color = appColors.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (room != null) {
                                JamConnectionBadge(state.socketState)
                                Text(
                                    text = "${room.participantCount}/${room.maxParticipants} listeners",
                                    color = appColors.textMuted,
                                    fontSize = 11.sp
                                )
                                if (state.lastRttMs > 0L) {
                                    Text(
                                        text = "RTT ${state.lastRttMs}ms",
                                        color = appColors.textMuted,
                                        fontSize = 11.sp
                                    )
                                }
                            } else {
                                Text(
                                    text = "Up to ${JamConfig.MAX_PARTICIPANTS} listeners synced in real time",
                                    color = appColors.textMuted,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }

                if (room != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { copyToClipboard(context, "Jam code", room.code) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, appColors.accentBrush(alpha = 0.5f)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = appColors.primaryAccent, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(room.code, color = appColors.textPrimary, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { shareJamInvite(context, room) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, appColors.cardBorder),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Share, contentDescription = null, tint = appColors.textPrimary, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share Invite", color = appColors.textPrimary, fontSize = 12.sp)
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            if (state.socketState == JamSocketState.CONNECTED) jamManager.resyncNow()
                            else jamManager.reconnectNow()
                        },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, appColors.cardBorder),
                        modifier = Modifier.fillMaxWidth().testTag("jam_settings_resync_button")
                    ) {
                        Icon(Icons.Rounded.Sync, contentDescription = null, tint = appColors.primaryAccent, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (state.socketState == JamSocketState.CONNECTED) "Resync Playback" else "Reconnect",
                            color = appColors.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = jamManager::leaveRoom,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, appColors.cardBorder),
                            modifier = Modifier.weight(1f).testTag("jam_settings_leave_button")
                        ) {
                            Text("Leave Jam", color = appColors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                        if (state.isHost) {
                            OutlinedButton(
                                onClick = { showCloseConfirm = true },
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.6f)),
                                modifier = Modifier.weight(1f).testTag("jam_settings_close_button")
                            ) {
                                Text("Close Room", color = Color(0xFFEF4444), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        // Inactive / Invite Preview / Closed States
        if (room == null) {
            item("lobby_or_state") {
                JamSettingsCard(
                    title = when {
                        state.isRoomClosed || state.isKicked -> "Session Ended"
                        state.invitePreview != null -> "Room Invitation"
                        else -> "Create or Join a Jam"
                    },
                    subtitle = when {
                        state.isRoomClosed || state.isKicked -> "Start a new room or join another session"
                        state.invitePreview != null -> "Review room details before joining"
                        else -> "Host a synced room or join with a 6-character code or invite link"
                    }
                ) {
                    when {
                        state.isRoomClosed || state.isKicked -> {
                            JamClosedView(
                                title = if (state.isKicked) "Removed from Jam" else "Jam Ended",
                                message = state.roomClosedReason ?: "This room is no longer active.",
                                onBackToLobby = jamManager::returnToLobby,
                                onCloseSheet = null
                            )
                        }
                        state.invitePreview != null -> {
                            JamInvitePreviewView(
                                preview = state.invitePreview!!,
                                initialName = state.lastDisplayName.ifBlank { defaultDisplayName },
                                isLoading = state.isLoading,
                                onJoin = { name -> jamManager.joinRoomByInvite(state.invitePreview!!.inviteId, name) },
                                onCancel = jamManager::dismissInvitePreview
                            )
                        }
                        else -> {
                            JamLobbyView(
                                initialName = state.lastDisplayName.ifBlank { defaultDisplayName },
                                isLoading = state.isLoading,
                                onCreateRoom = jamManager::createRoom,
                                onJoinRoom = jamManager::joinRoomByCode,
                                scrollable = false
                            )
                        }
                    }
                }
            }
        } else {
            // 2. Synchronized Playback Card
            item("playback") {
                JamSettingsCard(
                    title = "Synchronized Playback",
                    subtitle = if (state.canControlPlayback) "Control playback for everyone in this room"
                    else "Playback is currently managed by the host & co-hosts"
                ) {
                    JamSessionTab(
                        state = state,
                        room = room,
                        currentLocalTrack = currentLocalTrack,
                        manager = jamManager,
                        scrollable = false
                    )
                }
            }

            // 3. Room Mode & Permissions Card
            item("room_mode") {
                val roleLabel = when (state.selfRole) {
                    JamRole.HOST -> "Host"
                    JamRole.CO_HOST -> "Co-host"
                    JamRole.PARTICIPANT -> "Listener"
                }
                JamSettingsCard(
                    title = "Room Mode & Permissions",
                    subtitle = "Your role: $roleLabel"
                ) {
                    if (state.isHost) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            JamModeChip(
                                label = "Host Only",
                                selected = room.mode == JamRoomMode.HOST_ONLY,
                                onClick = { jamManager.setRoomMode(JamRoomMode.HOST_ONLY) },
                                modifier = Modifier.weight(1f)
                            )
                            JamModeChip(
                                label = "Collaborative",
                                selected = room.mode == JamRoomMode.COLLABORATIVE,
                                onClick = { jamManager.setRoomMode(JamRoomMode.COLLABORATIVE) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            text = if (room.mode == JamRoomMode.COLLABORATIVE) {
                                "Everyone in the room can control playback and add tracks to the shared queue."
                            } else {
                                "Only the host and promoted co-hosts can control playback and modify the shared queue."
                            },
                            color = appColors.textMuted,
                            fontSize = 12.sp
                        )
                        HorizontalDivider(color = appColors.cardBorder.copy(alpha = 0.55f))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Require invite link", color = appColors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text("Only invite link holders can join", color = appColors.textMuted, fontSize = 11.sp)
                            }
                            AccentSwitch(
                                checked = room.requireInvite,
                                onCheckedChange = { jamManager.setRoomMode(room.mode, requireInvite = it) }
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(appColors.scaffoldBackground.copy(alpha = 0.55f))
                                .border(BorderStroke(1.dp, appColors.cardBorder.copy(alpha = 0.6f)), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (room.mode == JamRoomMode.HOST_ONLY) Icons.Rounded.Lock else Icons.Rounded.Groups,
                                contentDescription = null,
                                tint = appColors.primaryAccent,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (room.mode == JamRoomMode.COLLABORATIVE) {
                                    "Collaborative mode: all listeners can control playback and add songs to the queue."
                                } else {
                                    "Host Only mode: only the host and co-hosts can control playback and edit the queue."
                                },
                                color = appColors.textSecondary,
                                fontSize = 12.sp,
                                lineHeight = 17.sp
                            )
                        }
                    }

                    if (state.canRotateInvite) {
                        OutlinedButton(
                            onClick = jamManager::rotateInvite,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, appColors.accentBrush(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth().testTag("jam_settings_rotate_invite_button")
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = appColors.primaryAccent, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Rotate Invite Link", color = appColors.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            // 4. Participants & Roles Card
            item("participants") {
                JamSettingsCard(
                    title = "Participants (${room.participantCount}/${room.maxParticipants})",
                    subtitle = if (state.isHost) "Promote co-hosts, transfer host, or remove listeners" else "Everyone currently connected"
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        room.participants.forEach { participant ->
                            JamParticipantRow(
                                participant = participant,
                                isSelf = participant.id == state.selfParticipant?.id,
                                actorRole = state.selfRole,
                                roomMode = room.mode,
                                onSetRole = { newRole -> jamManager.setParticipantRole(participant.id, newRole) },
                                onKick = { jamManager.kickParticipant(participant.id) }
                            )
                        }
                    }
                }
            }

            // 5. Shared Queue Card
            item("queue") {
                JamSettingsCard(
                    title = if (room.queue.items.isNotEmpty()) "Shared Queue (${room.queue.items.size})" else "Shared Queue",
                    subtitle = if (state.canAddToQueue) "Search and manage upcoming tracks for the room" else "View upcoming tracks in this room"
                ) {
                    JamQueueTab(
                        state = state,
                        room = room,
                        currentLocalTrack = currentLocalTrack,
                        manager = jamManager,
                        horizontalPaddingDp = 0.dp,
                        listModifier = Modifier.heightIn(max = 320.dp)
                    )
                }
            }

            // 6. Room Chat Card
            item("chat") {
                JamSettingsCard(
                    title = if (state.chatMessages.isNotEmpty()) "Room Chat (${state.chatMessages.size})" else "Room Chat",
                    subtitle = "Real-time messages with everyone in this Jam"
                ) {
                    JamChatTab(
                        messages = state.chatMessages,
                        selfParticipantId = state.selfParticipant?.id,
                        onSendMessage = jamManager::sendChatMessage,
                        horizontalPaddingDp = 0.dp,
                        listModifier = Modifier.heightIn(min = 140.dp, max = 260.dp)
                    )
                }
            }
        }

        // Info note matching WavTape privacy clarity
        item("jam_privacy_note") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlassCard(appColors, shape = RoundedCornerShape(18.dp), elevation = 2.dp, translucency = 0.84f, tintAccent = false)
                    .padding(14.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = appColors.primaryAccent,
                    modifier = Modifier.size(18.dp).padding(top = 1.dp)
                )
                Text(
                    text = "Only sanitized track metadata is shared. Audio files stored locally on your device cannot be shared in a Jam session, and your previous queue is restored when a session ends.",
                    color = appColors.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }
        }
    }
}

@Composable
private fun JamSettingsCard(
    title: String,
    subtitle: String,
    content: @Composable ColumnScope.() -> Unit
) {
    val appColors = LocalAppColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 4.dp, translucency = 0.84f, tintAccent = false)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                color = appColors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = subtitle,
                color = appColors.textMuted,
                fontSize = 12.sp
            )
        }
        content()
    }
}
