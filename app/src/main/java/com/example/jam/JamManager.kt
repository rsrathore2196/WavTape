package com.example.jam

import android.content.Context
import com.example.data.model.MusicTrack
import com.example.data.model.isLocalAudioFile
import com.example.data.repository.MusicRepository
import com.example.performance.AppDispatchers
import com.example.playback.PlaybackMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.random.Random

/**
 * Coordinates the complete WavTape Jam lifecycle: REST room APIs, encrypted token storage,
 * WebSocket protocol v1, server-clock scheduled playback, drift correction, shared queue,
 * room chat, participants/roles, invites, and reconnection recovery.
 */
class JamManager internal constructor(
    private val apiClient: JamApiClient,
    private val wsClient: JamWebSocketClient,
    private val sessionStore: JamSessionStore?,
    private val trackResolver: JamTrackResolver,
    private val playbackBridge: JamPlaybackBridge,
    private val repository: MusicRepository?,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + AppDispatchers.Io),
    private val clockSync: JamClockSync = JamClockSync(),
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val searchTracks: (suspend (String) -> List<MusicTrack>)? = null
) : JamLocalCommandListener, JamMediaSessionCommandHandler {

    constructor(
        context: Context,
        repository: MusicRepository,
        playbackBridge: JamPlaybackBridge,
        baseUrl: String = JamConfig.DEFAULT_BASE_URL
    ) : this(
        apiClient = JamApiClient(baseUrl),
        wsClient = JamWebSocketClient(),
        sessionStore = JamSessionStore(context),
        trackResolver = DefaultJamTrackResolver(context, repository),
        playbackBridge = playbackBridge,
        repository = repository
    )

    private val _uiState = MutableStateFlow(JamUiState())
    val uiState: StateFlow<JamUiState> = _uiState.asStateFlow()

    @Volatile
    private var credentials: JamSessionCredentials? = null
    @Volatile
    private var lastAppliedSeq: Int = 0
    @Volatile
    private var lastResolvedTrackId: String? = null
    @Volatile
    private var lastResolvedDescriptorId: String? = null
    @Volatile
    private var resolvingDescriptorId: String? = null
    @Volatile
    private var pendingDescriptorId: String? = null
    @Volatile
    private var pendingTrackId: String? = null
    @Volatile
    private var pendingAppliedPlayback: JamPlaybackState? = null
    @Volatile
    private var lastLoadedDescriptorId: String? = null
    @Volatile
    private var lastAppliedPlayback: JamPlaybackState? = null
    @Volatile
    private var appInForeground: Boolean = true
    @Volatile
    private var intentionallyDisconnected: Boolean = false
    @Volatile
    private var reconnectAttempt: Int = 0
    @Volatile
    private var tokenRefreshAttemptedOnAuthError: Boolean = false
    @Volatile
    private var heartbeatIntervalMs: Long = JamConfig.DEFAULT_HEARTBEAT_INTERVAL_MS
    @Volatile
    private var syncCheckIntervalMs: Long = JamConfig.DEFAULT_SYNC_CHECK_INTERVAL_MS
    @Volatile
    private var reconnectBaseMs: Long = JamConfig.RECONNECT_BASE_MS
    @Volatile
    private var reconnectMaxMs: Long = JamConfig.RECONNECT_MAX_MS
    @Volatile
    private var lastSyncRequestAtMs: Long = 0L

    private val pendingCommandIds = ConcurrentHashMap.newKeySet<String>()
    private var heartbeatJob: Job? = null
    private var syncCheckJob: Job? = null
    private var clockSyncJob: Job? = null
    private var reconnectJob: Job? = null
    private var tokenRefreshJob: Job? = null
    private var scheduledPlaybackJob: Job? = null
    private var trackResolutionJob: Job? = null
    private var queueSearchJob: Job? = null
    private var restoredOnce = false

    @Volatile
    private var lastLoadedTrackId: String? = null
    private val roomTrackHistoryLock = Any()
    private val roomTrackHistory = ArrayDeque<JamTrackDescriptor>()
    @Volatile
    private var lastPreviousPressAtMs: Long = 0L
    @Volatile
    private var pendingBackwardTrackId: String? = null
    @Volatile
    private var lastFailureReconcileAtMs: Long = 0L

    fun setSheetOpen(open: Boolean) {
        _uiState.update {
            it.copy(
                isSheetOpen = open,
                errorMessage = if (open) it.errorMessage else null,
                errorCode = if (open) it.errorCode else null
            )
        }
        if (open) {
            ensureSessionRestored()
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null, errorCode = null) }
    }

    fun dismissNotice() {
        _uiState.update { it.copy(statusNotice = null) }
    }

    fun onAppForegroundChanged(foreground: Boolean) {
        appInForeground = foreground
        if (foreground && credentials != null && _uiState.value.inRoom) {
            val socketState = _uiState.value.socketState
            if (socketState == JamSocketState.DISCONNECTED || socketState == JamSocketState.RECONNECTING) {
                scheduleReconnect(immediate = true)
            } else if (socketState == JamSocketState.CONNECTED) {
                sendClockPing()
                requestSync()
            }
        }
    }

    fun reconnectNow() {
        if (credentials == null || !_uiState.value.inRoom) return
        intentionallyDisconnected = false
        val socketState = _uiState.value.socketState
        if (socketState == JamSocketState.CONNECTED) {
            sendClockPing()
            requestSync()
        } else {
            _uiState.update { it.copy(socketState = JamSocketState.RECONNECTING) }
            scheduleReconnect(immediate = true)
        }
    }

    fun resyncNow() {
        if (credentials == null || !_uiState.value.inRoom) return
        if (_uiState.value.socketState == JamSocketState.CONNECTED) {
            sendClockPing()
            requestSync()
        } else {
            reconnectNow()
        }
    }

    fun ensureSessionRestored() {
        if (restoredOnce) return
        restoredOnce = true
        val store = sessionStore ?: return
        scope.launch {
            val lastName = runCatching { store.loadLastDisplayName() }.getOrDefault("")
            if (lastName.isNotBlank()) {
                _uiState.update { if (it.lastDisplayName.isBlank()) it.copy(lastDisplayName = lastName) else it }
            }
            val saved = runCatching { store.loadSession() }.getOrNull() ?: return@launch
            if (credentials != null) return@launch
            _uiState.update { it.copy(isLoading = true) }
            try {
                val activeCreds = if (saved.tokenExpiresAt <= nowMs() + JamConfig.TOKEN_REFRESH_MARGIN_MS) {
                    val refreshed = apiClient.refreshToken(saved.roomCode, saved.token)
                    saved.copy(token = refreshed.token, tokenExpiresAt = refreshed.tokenExpiresAt, role = refreshed.role)
                } else {
                    saved
                }
                val (snapshot, self, replayAndChat) = apiClient.getRoomState(
                    roomCode = activeCreds.roomCode,
                    token = activeCreds.token,
                    sinceSeq = activeCreds.lastSeq,
                    includeChat = true
                )
                credentials = activeCreds.copy(role = self.role, inviteId = snapshot.inviteId, lastSeq = snapshot.seq)
                store.saveSession(credentials!!)
                lastAppliedSeq = snapshot.seq
                clockSync.seedServerTime(snapshot.serverTimeMs)
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        room = snapshot,
                        selfParticipant = self,
                        chatMessages = replayAndChat.second,
                        isRoomClosed = snapshot.status == JamRoomStatus.CLOSED,
                        isKicked = false,
                        errorMessage = null,
                        errorCode = null,
                        lastSyncedAtMs = nowMs()
                    )
                }
                if (snapshot.status == JamRoomStatus.ACTIVE) {
                    playbackBridge.setLocalCommandListener(this@JamManager)
                    syncMediaSessionGate()
                    connectWebSocket()
                    applyServerPlayback(snapshot.playback, forceTrackReload = true)
                } else {
                    credentials = null
                    playbackBridge.setLocalCommandListener(null)
                    syncMediaSessionGate()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (apiError: JamApiException) {
                if (apiError.code in TERMINAL_SESSION_ERRORS) {
                    store.clearSession()
                    _uiState.update { it.copy(isLoading = false) }
                } else {
                    // Keep saved credentials if network was temporarily unavailable.
                    _uiState.update { it.copy(isLoading = false) }
                }
            } catch (_: Exception) {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun openInvite(inviteIdRaw: String) {
        val inviteId = JamTrackMapper.parseInviteIdFromInput(inviteIdRaw)
        if (inviteId == null) {
            _uiState.update {
                it.copy(
                    isSheetOpen = true,
                    errorMessage = "That invitation link doesn't look valid.",
                    errorCode = "INVITE_INVALID"
                )
            }
            return
        }
        _uiState.update { it.copy(isSheetOpen = true, pendingInviteId = inviteId, isLoading = true, errorMessage = null, errorCode = null) }
        scope.launch {
            try {
                val preview = apiClient.getInvitePreview(inviteId)
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        invitePreview = preview,
                        pendingInviteId = inviteId
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: JamApiException) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        invitePreview = null,
                        pendingInviteId = null,
                        errorMessage = friendlyErrorMessage(err.error),
                        errorCode = err.code
                    )
                }
            }
        }
    }

    fun dismissInvitePreview() {
        _uiState.update { it.copy(invitePreview = null, pendingInviteId = null) }
    }

    fun createRoom(
        displayName: String,
        mode: JamRoomMode = JamRoomMode.HOST_ONLY,
        requireInvite: Boolean = false
    ) {
        val cleanName = JamTrackMapper.sanitizeDisplayName(displayName)
        if (cleanName.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Please enter a display name.", errorCode = "BAD_REQUEST") }
            return
        }
        _uiState.update { it.copy(isLoading = true, errorMessage = null, errorCode = null, isRoomClosed = false, isKicked = false) }
        scope.launch {
            try {
                val deviceId = sessionStore?.getOrCreateDeviceId()
                sessionStore?.saveLastDisplayName(cleanName)
                val response = apiClient.createRoom(cleanName, mode, requireInvite, deviceId)
                onSessionEstablished(response, cleanName, deviceId.orEmpty())
                // Seed room playback with the user's current track if one is already playing?
                // Keep room clean/idle on creation so host explicitly starts or shares their song.
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: JamApiException) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = friendlyErrorMessage(err.error),
                        errorCode = err.code
                    )
                }
            }
        }
    }

    fun joinRoomByCode(rawCodeOrInvite: String, displayName: String) {
        val parsedInvite = JamTrackMapper.parseInviteIdFromInput(rawCodeOrInvite)
        if (parsedInvite != null) {
            joinRoomByInvite(parsedInvite, displayName)
            return
        }
        val code = JamTrackMapper.normalizeRoomCode(rawCodeOrInvite)
        if (!JamTrackMapper.isValidRoomCode(code)) {
            _uiState.update {
                it.copy(errorMessage = "Enter a valid 6-character room code.", errorCode = "INVALID_ROOM_CODE")
            }
            return
        }
        val cleanName = JamTrackMapper.sanitizeDisplayName(displayName)
        if (cleanName.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Please enter a display name.", errorCode = "BAD_REQUEST") }
            return
        }
        _uiState.update { it.copy(isLoading = true, errorMessage = null, errorCode = null, isRoomClosed = false, isKicked = false) }
        scope.launch {
            try {
                val deviceId = sessionStore?.getOrCreateDeviceId()
                sessionStore?.saveLastDisplayName(cleanName)
                val response = apiClient.joinByCode(code, cleanName, _uiState.value.pendingInviteId, deviceId)
                onSessionEstablished(response, cleanName, deviceId.orEmpty())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: JamApiException) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = friendlyErrorMessage(err.error),
                        errorCode = err.code
                    )
                }
            }
        }
    }

    fun joinRoomByInvite(inviteId: String, displayName: String) {
        val cleanName = JamTrackMapper.sanitizeDisplayName(displayName)
        if (cleanName.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Please enter a display name.", errorCode = "BAD_REQUEST") }
            return
        }
        _uiState.update { it.copy(isLoading = true, errorMessage = null, errorCode = null, isRoomClosed = false, isKicked = false) }
        scope.launch {
            try {
                val deviceId = sessionStore?.getOrCreateDeviceId()
                sessionStore?.saveLastDisplayName(cleanName)
                val response = apiClient.joinByInvite(inviteId, cleanName, deviceId)
                onSessionEstablished(response, cleanName, deviceId.orEmpty())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: JamApiException) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = friendlyErrorMessage(err.error),
                        errorCode = err.code
                    )
                }
            }
        }
    }

    private suspend fun onSessionEstablished(
        response: JamRoomAuthResponse,
        displayName: String,
        deviceId: String
    ) {
        intentionallyDisconnected = false
        tokenRefreshAttemptedOnAuthError = false
        reconnectAttempt = 0
        lastAppliedSeq = response.room.seq
        lastPreviousPressAtMs = 0L
        pendingBackwardTrackId = null
        lastFailureReconcileAtMs = 0L
        lastLoadedTrackId = null
        lastLoadedDescriptorId = null
        pendingDescriptorId = null
        pendingTrackId = null
        pendingAppliedPlayback = null
        lastResolvedTrackId = null
        lastResolvedDescriptorId = null
        resolvingDescriptorId = null
        lastAppliedPlayback = null
        synchronized(roomTrackHistoryLock) { roomTrackHistory.clear() }
        clockSync.reset()
        clockSync.seedServerTime(response.room.serverTimeMs)
        val creds = JamSessionCredentials(
            roomCode = response.room.code,
            participantId = response.participant.id,
            displayName = displayName,
            role = response.participant.role,
            token = response.token,
            tokenExpiresAt = response.tokenExpiresAt,
            deviceId = deviceId.ifBlank { "wt_${UUID.randomUUID().toString().replace("-", "").take(16)}" },
            inviteId = response.room.inviteId,
            lastSeq = response.room.seq
        )
        credentials = creds
        sessionStore?.saveSession(creds)
        playbackBridge.setLocalCommandListener(this@JamManager)
        _uiState.update {
            it.copy(
                isLoading = false,
                room = response.room,
                selfParticipant = response.participant,
                chatMessages = emptyList(),
                invitePreview = null,
                pendingInviteId = null,
                isRoomClosed = false,
                roomClosedReason = null,
                isKicked = false,
                errorMessage = null,
                errorCode = null,
                lastDisplayName = displayName,
                lastSyncedAtMs = nowMs(),
                localResolutionStatus = null,
                localResolutionReason = null
            )
        }
        syncMediaSessionGate()
        connectWebSocket()
        if (response.room.playback.track != null) {
            applyServerPlayback(response.room.playback, forceTrackReload = true)
        }
    }

    fun leaveRoom() {
        val creds = credentials ?: run {
            resetToLobby()
            return
        }
        intentionallyDisconnected = true
        _uiState.update { it.copy(isLoading = true) }
        scope.launch {
            try {
                apiClient.leaveRoom(creds.roomCode, creds.token)
            } catch (_: Exception) {
                // Always complete local teardown cleanly even if offline.
            } finally {
                resetToLobby()
            }
        }
    }

    fun closeRoom() {
        val creds = credentials ?: return
        if (!_uiState.value.isHost) return
        intentionallyDisconnected = true
        _uiState.update { it.copy(isLoading = true) }
        scope.launch {
            try {
                apiClient.closeRoom(creds.roomCode, creds.token)
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRoomClosed = true,
                        roomClosedReason = "You closed this Jam room."
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: JamApiException) {
                intentionallyDisconnected = false
                _uiState.update {
                    it.copy(isLoading = false, errorMessage = friendlyErrorMessage(err.error), errorCode = err.code)
                }
                return@launch
            }
            teardownConnectionOnly(clearStored = true)
        }
    }

    fun returnToLobby() {
        resetToLobby()
    }

    private fun resetToLobby() {
        intentionallyDisconnected = true
        teardownConnectionOnly(clearStored = true)
        _uiState.update {
            JamUiState(
                isSheetOpen = it.isSheetOpen,
                lastDisplayName = it.lastDisplayName
            )
        }
    }

    private fun teardownConnectionOnly(clearStored: Boolean) {
        heartbeatJob?.cancel(); heartbeatJob = null
        syncCheckJob?.cancel(); syncCheckJob = null
        clockSyncJob?.cancel(); clockSyncJob = null
        reconnectJob?.cancel(); reconnectJob = null
        tokenRefreshJob?.cancel(); tokenRefreshJob = null
        scheduledPlaybackJob?.cancel(); scheduledPlaybackJob = null
        trackResolutionJob?.cancel(); trackResolutionJob = null
        queueSearchJob?.cancel(); queueSearchJob = null
        pendingCommandIds.clear()
        lastLoadedTrackId = null
        lastLoadedDescriptorId = null
        pendingDescriptorId = null
        pendingTrackId = null
        pendingAppliedPlayback = null
        lastResolvedTrackId = null
        lastResolvedDescriptorId = null
        resolvingDescriptorId = null
        lastAppliedPlayback = null
        wsClient.disconnect()
        if (clearStored) {
            val shouldRestore = JamMediaSessionGate.isActive || JamMediaSessionGate.hasTakenOverPlayback
            credentials = null
            lastAppliedSeq = 0
            lastPreviousPressAtMs = 0L
            pendingBackwardTrackId = null
            lastFailureReconcileAtMs = 0L
            synchronized(roomTrackHistoryLock) { roomTrackHistory.clear() }
            JamMediaSessionGate.clear()
            playbackBridge.setLocalCommandListener(null)
            if (shouldRestore) {
                playbackBridge.restoreOriginalSessionAfterJam()
            }
            scope.launch { sessionStore?.clearSession() }
        } else {
            syncMediaSessionGate()
        }
        clockSync.reset()
        _uiState.update { it.copy(socketState = JamSocketState.DISCONNECTED) }
    }

    // ---- Room Settings & Participants ----

    fun setRoomMode(mode: JamRoomMode, requireInvite: Boolean? = null) {
        val creds = credentials ?: return
        if (!_uiState.value.isHost) return
        val commandId = newCommandId()
        val frame = JSONObject().apply {
            put("type", "room_set_mode")
            put("mode", mode.wireValue)
            if (requireInvite != null) put("requireInvite", requireInvite)
            put("clientCommandId", commandId)
        }
        if (!wsClient.send(frame)) {
            pendingCommandIds.remove(commandId)
            scope.launch {
                try {
                    val room = apiClient.setRoomMode(creds.roomCode, creds.token, mode, requireInvite)
                    applyRoomSnapshot(room)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (err: JamApiException) {
                    handleRestCommandFailure(err, "room mode update")
                }
            }
        }
    }

    fun rotateInvite() {
        val creds = credentials ?: return
        if (!_uiState.value.canRotateInvite) return
        scope.launch {
            try {
                val res = apiClient.rotateInvite(creds.roomCode, creds.token)
                credentials = creds.copy(inviteId = res.inviteId)
                sessionStore?.saveSession(credentials!!)
                applyRoomSnapshot(res.room)
                postNotice("Invite link rotated. Previous links no longer work.")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: JamApiException) {
                handleRestCommandFailure(err, "invite rotation")
            }
        }
    }

    fun setParticipantRole(targetParticipantId: String, role: JamRole) {
        val creds = credentials ?: return
        if (!_uiState.value.isHost) return
        val commandId = newCommandId()
        val frame = JSONObject().apply {
            put("type", "participant_set_role")
            put("targetParticipantId", targetParticipantId)
            put("role", role.wireValue)
            put("clientCommandId", commandId)
        }
        if (!wsClient.send(frame)) {
            pendingCommandIds.remove(commandId)
            scope.launch {
                try {
                    val room = apiClient.setParticipantRole(creds.roomCode, creds.token, targetParticipantId, role)
                    applyRoomSnapshot(room)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (err: JamApiException) {
                    handleRestCommandFailure(err, "role update")
                }
            }
        }
    }

    fun kickParticipant(targetParticipantId: String) {
        val creds = credentials ?: return
        val commandId = newCommandId()
        val frame = JSONObject().apply {
            put("type", "participant_kick")
            put("targetParticipantId", targetParticipantId)
            put("clientCommandId", commandId)
        }
        if (!wsClient.send(frame)) {
            pendingCommandIds.remove(commandId)
            scope.launch {
                try {
                    val room = apiClient.kickParticipant(creds.roomCode, creds.token, targetParticipantId)
                    applyRoomSnapshot(room)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (err: JamApiException) {
                    handleRestCommandFailure(err, "participant removal")
                }
            }
        }
    }

    // ---- Playback Controls ----

    fun playOrResume(track: MusicTrack? = null, positionMs: Long? = null) {
        sendPlayOrResume(track, positionMs)
    }

    private fun rejectIfLocalOnlyTrack(track: MusicTrack): Boolean {
        if (!track.isLocalAudioFile()) return false
        val title = track.cleanTitle.ifBlank { track.title.ifBlank { "This track" } }
        postNotice("\"$title\" is a local file on your device and cannot be shared in a Jam session.")
        return true
    }

    private fun sendPlayOrResume(track: MusicTrack? = null, positionMs: Long? = null): Boolean {
        val room = _uiState.value.room ?: return false
        if (track != null && rejectIfLocalOnlyTrack(track)) return false
        if (!_uiState.value.canControlPlayback) {
            postNotice("Only the host or co-host can control playback in Host Only mode.")
            return false
        }
        val commandId = newCommandId()
        val frame = JSONObject().apply {
            put("type", "playback_play")
            if (track != null) put("track", JamJson.encodeTrack(JamTrackMapper.fromMusicTrack(track)))
            if (positionMs != null) put("positionMs", positionMs.coerceAtLeast(0L))
            put("scheduleLeadMs", JamConfig.DEFAULT_SCHEDULE_LEAD_MS)
            put("expectedRevision", room.playback.revision)
            put("clientCommandId", commandId)
        }
        return sendCommandOrFail(frame, commandId, "play command")
    }

    fun pause(positionMs: Long? = null) {
        sendPause(positionMs)
    }

    private fun sendPause(positionMs: Long? = null): Boolean {
        val room = _uiState.value.room ?: return false
        if (!_uiState.value.canControlPlayback) {
            postNotice("Only the host or co-host can control playback in Host Only mode.")
            return false
        }
        val pos = positionMs ?: playbackBridge.currentPositionMs()
        val commandId = newCommandId()
        val frame = JSONObject().apply {
            put("type", "playback_pause")
            put("positionMs", pos.coerceAtLeast(0L))
            put("expectedRevision", room.playback.revision)
            put("clientCommandId", commandId)
        }
        return sendCommandOrFail(frame, commandId, "pause command")
    }

    fun togglePlayPause() {
        val room = _uiState.value.room ?: return
        if (room.playback.status == JamPlaybackStatus.PLAYING) pause()
        else playOrResume()
    }

    fun seekTo(positionMs: Long) {
        sendSeek(positionMs)
    }

    private fun sendSeek(positionMs: Long): Boolean {
        val room = _uiState.value.room ?: return false
        if (!_uiState.value.canControlPlayback) {
            postNotice("Only the host or co-host can seek in Host Only mode.")
            return false
        }
        val commandId = newCommandId()
        val frame = JSONObject().apply {
            put("type", "playback_seek")
            put("positionMs", positionMs.coerceAtLeast(0L))
            put("scheduleLeadMs", JamConfig.DEFAULT_SCHEDULE_LEAD_MS)
            put("expectedRevision", room.playback.revision)
            put("clientCommandId", commandId)
        }
        return sendCommandOrFail(frame, commandId, "seek command")
    }

    fun playTrackInRoom(track: MusicTrack, autoPlay: Boolean = true, positionMs: Long = 0L) {
        if (rejectIfLocalOnlyTrack(track)) return
        sendChangeTrack(JamTrackMapper.fromMusicTrack(track), autoPlay, positionMs)
    }

    private fun sendChangeTrack(descriptor: JamTrackDescriptor, autoPlay: Boolean, positionMs: Long): Boolean {
        val room = _uiState.value.room ?: return false
        if (descriptor.localOnly == true) {
            postNotice("\"${descriptor.title}\" is a local file on your device and cannot be shared in a Jam session.")
            return false
        }
        if (!_uiState.value.canControlPlayback) {
            postNotice("Only the host or co-host can change tracks in Host Only mode.")
            return false
        }
        val commandId = newCommandId()
        val frame = JSONObject().apply {
            put("type", "playback_change_track")
            put("track", JamJson.encodeTrack(descriptor))
            put("autoPlay", autoPlay)
            put("positionMs", positionMs.coerceAtLeast(0L))
            put("scheduleLeadMs", JamConfig.DEFAULT_SCHEDULE_LEAD_MS)
            put("expectedRevision", room.playback.revision)
            put("clientCommandId", commandId)
        }
        return sendCommandOrFail(frame, commandId, "track change")
    }

    fun shareCurrentLocalTrack() {
        val current = playbackBridge.currentTrack() ?: run {
            postNotice("Play a track first to share it with the room.")
            return
        }
        if (rejectIfLocalOnlyTrack(current)) return
        playTrackInRoom(current, autoPlay = true, positionMs = playbackBridge.currentPositionMs())
    }

    fun skipNext() {
        val room = _uiState.value.room ?: return
        if (!_uiState.value.canControlPlayback) {
            postNotice("Only the host or co-host can skip in Host Only mode.")
            return
        }
        val commandId = newCommandId()
        val frame = JSONObject().apply {
            put("type", "playback_skip")
            put("expectedQueueRevision", room.queue.revision)
            put("expectedPlaybackRevision", room.playback.revision)
            put("clientCommandId", commandId)
        }
        sendCommandOrFail(frame, commandId, "skip command")
    }

    fun skipPrevious(currentPositionMs: Long = playbackBridge.currentPositionMs()) {
        val room = _uiState.value.room ?: return
        if (!_uiState.value.canControlPlayback) {
            postNotice("Only the host or co-host can control playback in Host Only mode.")
            return
        }
        val now = nowMs()
        val isQuickSecondPress = (now - lastPreviousPressAtMs) < 3_000L
        val isNearStart = currentPositionMs <= 2_500L

        if (!isQuickSecondPress && !isNearStart) {
            if (sendSeek(0L)) {
                lastPreviousPressAtMs = now
            }
            return
        }

        lastPreviousPressAtMs = 0L
        val previous = synchronized(roomTrackHistoryLock) { roomTrackHistory.lastOrNull() }
        if (previous != null) {
            val autoPlay = room.playback.status == JamPlaybackStatus.PLAYING
            pendingBackwardTrackId = previous.trackId
            if (sendChangeTrack(previous, autoPlay = autoPlay, positionMs = 0L)) {
                synchronized(roomTrackHistoryLock) {
                    if (roomTrackHistory.lastOrNull()?.trackId == previous.trackId) {
                        roomTrackHistory.removeLast()
                    }
                }
            } else {
                pendingBackwardTrackId = null
            }
        } else {
            sendSeek(0L)
        }
    }

    // ---- Shared Queue ----

    fun addTrackToQueue(track: MusicTrack, playNext: Boolean = false) {
        val room = _uiState.value.room ?: return
        if (rejectIfLocalOnlyTrack(track)) return
        if (!_uiState.value.canAddToQueue) {
            postNotice("Queue editing is restricted to host & co-hosts in Host Only mode.")
            return
        }
        if (room.queue.items.size >= JamConfig.MAX_QUEUE_ITEMS) {
            postNotice("Shared queue is full (max ${JamConfig.MAX_QUEUE_ITEMS} tracks).")
            return
        }
        val descriptor = JamTrackMapper.fromMusicTrack(track)
        // Friendly duplicate guard on client (server also permits explicit duplicates if needed).
        if (room.queue.items.any { it.track.trackId == descriptor.trackId }) {
            postNotice("'${descriptor.title}' is already in the shared queue.")
            return
        }
        val commandId = newCommandId()
        val frame = JSONObject().apply {
            put("type", if (playNext) "queue_play_next" else "queue_add")
            put("track", JamJson.encodeTrack(descriptor))
            put("expectedRevision", room.queue.revision)
            put("clientCommandId", commandId)
        }
        sendCommandOrFail(frame, commandId, "queue update")
    }

    fun addCurrentTrackToQueue(playNext: Boolean = false) {
        val track = playbackBridge.currentTrack() ?: run {
            postNotice("No track is currently playing.")
            return
        }
        if (rejectIfLocalOnlyTrack(track)) return
        addTrackToQueue(track, playNext)
    }

    fun removeQueueItem(itemId: String) {
        val room = _uiState.value.room ?: return
        if (!_uiState.value.canManageQueue) return
        val commandId = newCommandId()
        val frame = JSONObject().apply {
            put("type", "queue_remove")
            put("itemId", itemId)
            put("expectedRevision", room.queue.revision)
            put("clientCommandId", commandId)
        }
        sendCommandOrFail(frame, commandId, "queue removal")
    }

    fun reorderQueueItem(itemId: String, toIndex: Int) {
        val room = _uiState.value.room ?: return
        if (!_uiState.value.canManageQueue) return
        val clamped = toIndex.coerceIn(0, (room.queue.items.size - 1).coerceAtLeast(0))
        val commandId = newCommandId()
        val frame = JSONObject().apply {
            put("type", "queue_reorder")
            put("itemId", itemId)
            put("toIndex", clamped)
            put("expectedRevision", room.queue.revision)
            put("clientCommandId", commandId)
        }
        sendCommandOrFail(frame, commandId, "queue reorder")
    }

    fun clearQueue() {
        val room = _uiState.value.room ?: return
        if (!_uiState.value.canClearQueue) return
        val commandId = newCommandId()
        val frame = JSONObject().apply {
            put("type", "queue_clear")
            put("expectedRevision", room.queue.revision)
            put("clientCommandId", commandId)
        }
        sendCommandOrFail(frame, commandId, "queue clear")
    }

    fun updateQueueSearchQuery(query: String) {
        _uiState.update { it.copy(queueSearchQuery = query) }
        queueSearchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            _uiState.update { it.copy(queueSearchResults = emptyList(), isSearchingQueue = false) }
            return
        }
        queueSearchJob = scope.launch {
            delay(300L)
            _uiState.update { it.copy(isSearchingQueue = true) }
            try {
                val results = searchTracks?.invoke(trimmed)
                    ?: repository?.search(trimmed)?.songs.orEmpty()
                _uiState.update { it.copy(queueSearchResults = results.take(15), isSearchingQueue = false) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _uiState.update { it.copy(isSearchingQueue = false) }
            }
        }
    }

    // ---- Chat ----

    fun sendChatMessage(rawText: String) {
        val text = rawText.trim().take(JamConfig.MAX_CHAT_LENGTH)
        if (text.isEmpty() || credentials == null) return
        val commandId = newCommandId()
        val frame = JSONObject().apply {
            put("type", "chat_send")
            put("text", text)
            put("clientCommandId", commandId)
        }
        sendCommandOrFail(frame, commandId, "chat message")
    }

    // ---- Local Playback Listener Hooks (Echo-Suppressed) ----

    private fun isActiveJamRoom(state: JamUiState = _uiState.value): Boolean =
        state.inRoom &&
            credentials != null &&
            state.room?.status == JamRoomStatus.ACTIVE

    private fun isActiveJamPlayback(state: JamUiState = _uiState.value): Boolean =
        isActiveJamRoom(state) && state.room?.playback?.track != null

    override fun ownsJamPlayback(): Boolean = isActiveJamPlayback()

    override fun shouldRouteLocalTrackSelectionToJam(): Boolean {
        val state = _uiState.value
        if (!isActiveJamRoom(state)) return false
        return isActiveJamPlayback(state) || state.canControlPlayback
    }

    override fun onLocalPlayPause(willPlay: Boolean, positionMs: Long) {
        if (!ownsJamPlayback()) return
        if (!_uiState.value.canControlPlayback) {
            postNotice("Only the host or co-host can control playback in Host Only mode.")
            return
        }
        if (willPlay) sendPlayOrResume(positionMs = positionMs) else sendPause(positionMs = positionMs)
    }

    override fun onLocalSeek(positionMs: Long) {
        if (!ownsJamPlayback()) return
        if (!_uiState.value.canControlPlayback) {
            postNotice("Only the host or co-host can seek in Host Only mode.")
            return
        }
        sendSeek(positionMs)
    }

    override fun onLocalSkipNext() {
        if (!ownsJamPlayback()) return
        if (!_uiState.value.canControlPlayback) {
            postNotice("Only the host or co-host can skip in Host Only mode.")
            return
        }
        skipNext()
    }

    override fun onLocalSkipPrevious(currentPositionMs: Long) {
        if (!ownsJamPlayback()) return
        if (!_uiState.value.canControlPlayback) {
            postNotice("Only the host or co-host can control playback in Host Only mode.")
            return
        }
        skipPrevious(currentPositionMs)
    }

    override fun onLocalTrackSelected(track: MusicTrack) {
        val state = _uiState.value
        if (!isActiveJamRoom(state)) return
        if (rejectIfLocalOnlyTrack(track)) return
        if (!state.canControlPlayback) {
            postNotice("Only the host or co-host can change tracks in Host Only mode.")
            return
        }
        val descriptor = JamTrackMapper.fromMusicTrack(track)
        sendChangeTrack(descriptor, autoPlay = true, positionMs = 0L)
    }

    override fun onLocalPlaybackLoaded(trackId: String) {
        if (!_uiState.value.inRoom) return
        val currentDescriptorId = _uiState.value.room?.playback?.track?.trackId
        val matchesPending = pendingTrackId == trackId && pendingDescriptorId != null &&
            currentDescriptorId == pendingDescriptorId
        if (matchesPending) {
            val descriptorId = pendingDescriptorId!!
            lastLoadedTrackId = trackId
            lastLoadedDescriptorId = descriptorId
            pendingTrackId = null
            pendingDescriptorId = null
            lastAppliedPlayback = pendingAppliedPlayback ?: lastAppliedPlayback
            pendingAppliedPlayback = null
            _uiState.update {
                it.copy(
                    isResolvingTrack = false,
                    localResolutionStatus = JamTrackResolutionStatus.RESOLVED,
                    localResolutionReason = null
                )
            }
            reportResolution(descriptorId, JamTrackResolutionStatus.RESOLVED, null)
            return
        }
        // Idempotent confirmation for the currently loaded track; ignore stale callbacks.
        if (lastLoadedTrackId == trackId && lastLoadedDescriptorId != null &&
            currentDescriptorId == lastLoadedDescriptorId
        ) {
            return
        }
    }

    override fun onLocalPlaybackApplyFailed(trackId: String?, reason: String) {
        if (!_uiState.value.inRoom) return
        val activeTrack = _uiState.value.room?.playback?.track
        val matchesPending = trackId != null && pendingTrackId == trackId
        val matchesLoaded = trackId != null && lastLoadedTrackId == trackId
        val matchesUnconfirmedResolved = trackId != null &&
            pendingTrackId == null &&
            lastLoadedTrackId == null &&
            lastResolvedTrackId == trackId
        val isTrackLoadFailure = matchesPending || matchesLoaded || matchesUnconfirmedResolved
        val isStaleTrackFailure = trackId != null && !isTrackLoadFailure &&
            (pendingTrackId != null || lastLoadedTrackId != null)
        if (isStaleTrackFailure) return

        if (isTrackLoadFailure) {
            scheduledPlaybackJob?.cancel()
            scheduledPlaybackJob = null
            pendingTrackId = null
            pendingDescriptorId = null
            pendingAppliedPlayback = null
            lastLoadedTrackId = null
            lastLoadedDescriptorId = null
            lastResolvedTrackId = null
            lastResolvedDescriptorId = null
            lastAppliedPlayback = null
            resolvingDescriptorId = null
            _uiState.update {
                it.copy(
                    isResolvingTrack = false,
                    localResolutionStatus = JamTrackResolutionStatus.ERROR,
                    localResolutionReason = reason
                )
            }
            if (activeTrack != null) {
                reportResolution(activeTrack.trackId, JamTrackResolutionStatus.ERROR, reason)
            }
        } else {
            lastAppliedPlayback = null
        }
        postNotice(reason)
        reconcileRoomStateAfterSendFailure()
    }

    // ---- MediaSession Command Hooks (Notifications, Lock Screen, Headset, Android Auto) ----

    override fun onMediaPlay(positionMs: Long) {
        if (!_uiState.value.inRoom) return
        if (!_uiState.value.canControlPlayback) {
            onMediaPermissionBlocked("control playback")
            return
        }
        sendPlayOrResume(positionMs = positionMs)
    }

    override fun onMediaPause(positionMs: Long) {
        if (!_uiState.value.inRoom) return
        if (!_uiState.value.canControlPlayback) {
            onMediaPermissionBlocked("control playback")
            return
        }
        sendPause(positionMs = positionMs)
    }

    override fun onMediaTogglePlayPause(isCurrentlyPlaying: Boolean, positionMs: Long) {
        if (!_uiState.value.inRoom) return
        if (!_uiState.value.canControlPlayback) {
            onMediaPermissionBlocked("control playback")
            return
        }
        if (isCurrentlyPlaying) sendPause(positionMs = positionMs)
        else sendPlayOrResume(positionMs = positionMs)
    }

    override fun onMediaSeekTo(positionMs: Long) {
        if (!_uiState.value.inRoom) return
        if (!_uiState.value.canControlPlayback) {
            onMediaPermissionBlocked("seek")
            return
        }
        sendSeek(positionMs)
    }

    override fun onMediaSkipNext() {
        if (!_uiState.value.inRoom) return
        if (!_uiState.value.canControlPlayback) {
            onMediaPermissionBlocked("skip")
            return
        }
        skipNext()
    }

    override fun onMediaSkipPrevious(currentPositionMs: Long) {
        if (!_uiState.value.inRoom) return
        if (!_uiState.value.canControlPlayback) {
            onMediaPermissionBlocked("control playback")
            return
        }
        skipPrevious(currentPositionMs)
    }

    override fun onMediaPermissionBlocked(actionLabel: String) {
        if (!_uiState.value.inRoom) return
        postNotice("Only the host or co-host can $actionLabel in Host Only mode.")
    }

    override fun onMediaUnsupportedInJam(actionLabel: String) {
        if (!_uiState.value.inRoom) return
        val message = if (actionLabel.contains("track", ignoreCase = true) || actionLabel.contains("queue", ignoreCase = true)) {
            "Use WavTape Jam controls to $actionLabel during a Jam session."
        } else {
            "Cannot $actionLabel directly during an active Jam session."
        }
        postNotice(message)
    }

    private fun syncMediaSessionGate() {
        val state = _uiState.value
        val wasActive = JamMediaSessionGate.isActive
        val active = isActiveJamPlayback(state)
        JamMediaSessionGate.updateState(
            active = active,
            canControl = state.canControlPlayback,
            handler = if (active) this else null
        )
        if (wasActive && !active) playbackBridge.restoreOriginalSessionAfterJam()
    }

    override fun onLocalTrackEnded(trackId: String) {
        if (!ownsJamPlayback()) return
        val room = _uiState.value.room ?: return
        if (!_uiState.value.canControlPlayback) return
        val activeDescriptorId = room.playback.track?.trackId ?: return
        if (lastLoadedTrackId != null && trackId != lastLoadedTrackId && trackId != activeDescriptorId) return
        val commandId = newCommandId()
        val frame = JSONObject().apply {
            put("type", "playback_track_ended")
            put("trackId", activeDescriptorId)
            put("expectedRevision", room.playback.revision)
            put("clientCommandId", commandId)
        }
        sendCommandOrFail(frame, commandId, "track advance")
    }

    fun projectedPositionMs(): Long {
        val playback = _uiState.value.room?.playback ?: return 0L
        return JamClockSync.computeAuthoritativePositionMs(playback, clockSync.serverNowMs())
    }

    // ---- WebSocket Lifecycle & Message Handling ----

    private fun connectWebSocket() {
        val creds = credentials ?: return
        if (intentionallyDisconnected) return
        reconnectJob?.cancel()
        _uiState.update {
            it.copy(
                socketState = if (it.socketState == JamSocketState.DISCONNECTED) {
                    JamSocketState.CONNECTING
                } else {
                    JamSocketState.RECONNECTING
                }
            )
        }
        val wsUrl = apiClient.webSocketUrl()
        wsClient.connect(
            url = wsUrl,
            token = creds.token,
            lastSeq = lastAppliedSeq.takeIf { it > 0 }
        ) { inbound ->
            scope.launch { handleInbound(inbound) }
        }
    }

    internal suspend fun handleInbound(msg: JamWsInbound) {
        when (msg) {
            is JamWsInbound.Welcome -> {
                reconnectAttempt = 0
                tokenRefreshAttemptedOnAuthError = false
                heartbeatIntervalMs = msg.recommendedHeartbeatIntervalMs
                syncCheckIntervalMs = msg.recommendedSyncCheckIntervalMs
                reconnectBaseMs = msg.reconnectBaseMs
                reconnectMaxMs = msg.reconnectMaxMs
                clockSync.seedServerTime(msg.serverTimeMs)
                if (msg.room.status == JamRoomStatus.CLOSED) {
                    applyRoomSnapshot(msg.room)
                    return
                }
                val latestSeq = maxOf(lastAppliedSeq, msg.room.seq)
                lastAppliedSeq = latestSeq
                credentials = credentials?.copy(
                    role = msg.participant.role,
                    inviteId = msg.room.inviteId,
                    lastSeq = latestSeq
                )
                credentials?.let { sessionStore?.saveSession(it) }
                _uiState.update {
                    it.copy(
                        socketState = JamSocketState.CONNECTED,
                        room = msg.room,
                        selfParticipant = msg.participant,
                        chatMessages = mergeChatMessages(it.chatMessages, msg.chatHistory),
                        clockOffsetMs = clockSync.offsetMs,
                        lastRttMs = clockSync.rttMs,
                        lastSyncedAtMs = nowMs(),
                        errorMessage = null,
                        errorCode = null
                    )
                }
                syncMediaSessionGate()
                msg.replay?.let { replay ->
                    if (replay.gapDetected) {
                        requestSync()
                    } else {
                        replay.events.forEach { applyEvent(it, isReplay = true) }
                    }
                }
                startBackgroundLoops()
                scheduleTokenRefreshIfNeeded()
                sendClockPing()
                applyServerPlayback(msg.room.playback, forceTrackReload = false)
            }

            is JamWsInbound.Event -> {
                applyEvent(msg.envelope, isReplay = false)
            }

            is JamWsInbound.RoomSnapshot -> {
                clockSync.seedServerTime(msg.serverTimeMs)
                applyRoomSnapshot(msg.room)
                if (msg.room.status != JamRoomStatus.ACTIVE) return
                msg.replay?.let { replay ->
                    if (!replay.gapDetected) replay.events.forEach { applyEvent(it, isReplay = true) }
                }
                applyServerPlayback(msg.room.playback, forceTrackReload = false)
                _uiState.update { it.copy(lastSyncedAtMs = nowMs(), socketState = JamSocketState.CONNECTED) }
            }

            is JamWsInbound.ClockPong -> {
                clockSync.recordPong(msg.clientSentMs, msg.serverReceivedMs, msg.serverSentMs, nowMs())
                _uiState.update { it.copy(clockOffsetMs = clockSync.offsetMs, lastRttMs = clockSync.rttMs) }
            }

            is JamWsInbound.HeartbeatAck -> {
                _uiState.update { it.copy(lastSyncedAtMs = nowMs()) }
            }

            is JamWsInbound.SyncOk -> {
                _uiState.update {
                    it.copy(
                        lastSyncedAtMs = nowMs(),
                        socketState = if (it.socketState == JamSocketState.DEGRADED) JamSocketState.CONNECTED else it.socketState
                    )
                }
            }

            is JamWsInbound.DriftCorrection -> {
                applyDriftCorrection(msg.evaluation)
                _uiState.update { it.copy(lastSyncedAtMs = nowMs()) }
            }

            is JamWsInbound.SyncStatus -> {
                if (msg.status == "degraded") {
                    _uiState.update { it.copy(socketState = JamSocketState.DEGRADED) }
                    requestSync()
                }
            }

            is JamWsInbound.Ack -> {
                msg.clientCommandId?.let(pendingCommandIds::remove)
                msg.seq?.let { seq ->
                    if (seq > lastAppliedSeq) {
                        lastAppliedSeq = seq
                        sessionStore?.updateLastSeq(seq)
                    }
                }
                val previousRevision = _uiState.value.room?.playback?.revision ?: -1
                val authoritativePlayback = msg.room?.playback ?: msg.playback
                if (msg.room != null) {
                    applyRoomSnapshot(msg.room)
                    if (msg.room.status != JamRoomStatus.ACTIVE) return
                } else {
                    if (msg.playback != null) updateRoomPlayback(msg.playback)
                    if (msg.queue != null) updateRoomQueue(msg.queue)
                }
                if (authoritativePlayback != null && authoritativePlayback.revision >= previousRevision) {
                    applyServerPlayback(authoritativePlayback, forceTrackReload = false)
                }
                if (msg.crossInstanceDegraded) {
                    requestSync()
                }
            }

            is JamWsInbound.ReconnectRequired -> {
                if (!intentionallyDisconnected) {
                    _uiState.update { it.copy(socketState = JamSocketState.RECONNECTING) }
                    scheduleReconnect(customDelayMs = msg.reconnectAfterMs)
                }
            }

            is JamWsInbound.Error -> {
                msg.clientCommandId?.let(pendingCommandIds::remove)
                when (msg.error.code) {
                    "VERSION_CONFLICT", "QUEUE_CONFLICT" -> {
                        requestSync()
                    }
                    "TOKEN_EXPIRED", "UNAUTHORIZED" -> {
                        attemptTokenRefreshAndReconnect()
                    }
                    "TOKEN_REVOKED" -> {
                        intentionallyDisconnected = true
                        teardownConnectionOnly(clearStored = true)
                        _uiState.update {
                            it.copy(
                                isKicked = true,
                                roomClosedReason = msg.error.message,
                                errorMessage = friendlyErrorMessage(msg.error)
                            )
                        }
                    }
                    "ROOM_CLOSED" -> {
                        intentionallyDisconnected = true
                        teardownConnectionOnly(clearStored = true)
                        _uiState.update {
                            it.copy(
                                isRoomClosed = true,
                                roomClosedReason = "This Jam room has been closed."
                            )
                        }
                    }
                    else -> postError(msg.error)
                }
            }

            is JamWsInbound.Closed -> {
                stopBackgroundLoops()
                if (intentionallyDisconnected) return
                when (msg.code) {
                    JamWebSocketClient.CLOSE_ROOM_CLOSED -> {
                        intentionallyDisconnected = true
                        teardownConnectionOnly(clearStored = true)
                        _uiState.update {
                            it.copy(
                                isRoomClosed = true,
                                roomClosedReason = "The host closed this Jam room.",
                                socketState = JamSocketState.CLOSED
                            )
                        }
                    }
                    JamWebSocketClient.CLOSE_REVOKED_OR_KICKED -> {
                        intentionallyDisconnected = true
                        teardownConnectionOnly(clearStored = true)
                        _uiState.update {
                            it.copy(
                                isKicked = true,
                                roomClosedReason = if (msg.reason == "kicked") "You were removed from this Jam room."
                                else "Your access to this room was revoked.",
                                socketState = JamSocketState.CLOSED
                            )
                        }
                    }
                    JamWebSocketClient.CLOSE_ROOM_UNAVAILABLE -> {
                        intentionallyDisconnected = true
                        teardownConnectionOnly(clearStored = true)
                        _uiState.update {
                            it.copy(
                                isRoomClosed = true,
                                roomClosedReason = "This Jam room is no longer available.",
                                socketState = JamSocketState.CLOSED
                            )
                        }
                    }
                    JamWebSocketClient.CLOSE_UNAUTHORIZED -> {
                        attemptTokenRefreshAndReconnect()
                    }
                    JamWebSocketClient.CLOSE_SESSION_ROLLOVER,
                    JamWebSocketClient.CLOSE_SERVER_SHUTDOWN -> {
                        _uiState.update { it.copy(socketState = JamSocketState.RECONNECTING) }
                        scheduleReconnect(customDelayMs = 350L + Random.nextLong(900L))
                    }
                    else -> {
                        _uiState.update { it.copy(socketState = JamSocketState.RECONNECTING) }
                        scheduleReconnect()
                    }
                }
            }
        }
    }

    private fun applyEvent(event: JamEventEnvelope, isReplay: Boolean) {
        if (event.seq > 0) {
            if (event.seq <= lastAppliedSeq) return
            lastAppliedSeq = event.seq
            scope.launch { sessionStore?.updateLastSeq(event.seq) }
        }
        val payload = event.payload
        when (event.type) {
            "playback_state" -> {
                val playback = payload.optJSONObject("playback")?.let(JamJson::parsePlayback) ?: return
                updateRoomPlayback(playback)
                if (!isReplay) applyServerPlayback(playback, forceTrackReload = false)
            }

            "playback_skipped", "playback_transitioned" -> {
                payload.optJSONObject("playback")?.let(JamJson::parsePlayback)?.let { pb ->
                    updateRoomPlayback(pb)
                    if (!isReplay) applyServerPlayback(pb, forceTrackReload = false)
                }
                payload.optJSONObject("queue")?.let(JamJson::parseQueue)?.let(::updateRoomQueue)
            }

            "queue_updated" -> {
                payload.optJSONObject("queue")?.let(JamJson::parseQueue)?.let(::updateRoomQueue)
            }

            "chat_message" -> {
                val chatObj = payload.optJSONObject("message") ?: return
                val message = JamJson.parseChatMessage(chatObj)
                _uiState.update { state ->
                    state.copy(chatMessages = mergeChatMessages(state.chatMessages, listOf(message)))
                }
            }

            "participant_joined" -> {
                val pObj = payload.optJSONObject("participant") ?: return
                val participant = JamJson.parseParticipant(pObj)
                val newHostId = payload.optString("hostId").takeIf { it.isNotBlank() }
                _uiState.update { state ->
                    val room = state.room ?: return@update state
                    val updatedList = (room.participants.filterNot { it.id == participant.id } + participant)
                        .sortedBy { it.joinedAt }
                    val updatedRoom = room.copy(
                        participants = updatedList,
                        participantCount = updatedList.size,
                        hostId = newHostId ?: room.hostId
                    )
                    state.copy(
                        room = updatedRoom,
                        selfParticipant = updatedList.firstOrNull { it.id == state.selfParticipant?.id } ?: state.selfParticipant
                    )
                }
                if (!isReplay && participant.id != credentials?.participantId) {
                    postNotice("${participant.displayName} joined the Jam.")
                }
            }

            "participant_left" -> {
                val leftId = payload.optString("participantId")
                val leftName = payload.optString("displayName", "A listener")
                val newHostId = payload.optString("hostId").takeIf { it.isNotBlank() && !payload.isNull("hostId") }
                val hostTransferred = payload.optBoolean("hostTransferred", false)
                _uiState.update { state ->
                    val room = state.room ?: return@update state
                    val updatedList = room.participants.filterNot { it.id == leftId }.map { p ->
                        if (newHostId != null && p.id == newHostId) p.copy(role = JamRole.HOST) else p
                    }
                    val updatedRoom = room.copy(
                        participants = updatedList,
                        participantCount = updatedList.size,
                        hostId = newHostId ?: room.hostId
                    )
                    val self = updatedList.firstOrNull { it.id == state.selfParticipant?.id } ?: state.selfParticipant
                    state.copy(room = updatedRoom, selfParticipant = self)
                }
                syncMediaSessionGate()
                if (newHostId != null && newHostId == credentials?.participantId && hostTransferred) {
                    credentials = credentials?.copy(role = JamRole.HOST)
                    credentials?.let { creds -> scope.launch { sessionStore?.saveSession(creds) } }
                    postNotice("You are now the host.")
                } else if (!isReplay && leftId != credentials?.participantId) {
                    postNotice("$leftName left the Jam.")
                }
            }

            "participant_kicked" -> {
                val targetId = payload.optString("targetParticipantId")
                val targetName = payload.optString("displayName", "A listener")
                if (targetId == credentials?.participantId) {
                    intentionallyDisconnected = true
                    teardownConnectionOnly(clearStored = true)
                    _uiState.update {
                        it.copy(isKicked = true, roomClosedReason = "You were removed from this Jam room.")
                    }
                    return
                }
                _uiState.update { state ->
                    val room = state.room ?: return@update state
                    val updated = room.participants.filterNot { it.id == targetId }
                    state.copy(room = room.copy(participants = updated, participantCount = updated.size))
                }
                if (!isReplay) postNotice("$targetName was removed from the room.")
            }

            "participant_role_changed" -> {
                val targetId = payload.optString("targetParticipantId")
                val newRole = JamRole.fromWire(payload.optString("role"))
                val newHostId = payload.optString("hostId").takeIf { it.isNotBlank() }
                _uiState.update { state ->
                    val room = state.room ?: return@update state
                    val updated = room.participants.map { p ->
                        when {
                            p.id == targetId -> p.copy(role = newRole)
                            newRole == JamRole.HOST && p.id == room.hostId && p.id != targetId -> p.copy(role = JamRole.CO_HOST)
                            else -> p
                        }
                    }
                    val updatedRoom = room.copy(participants = updated, hostId = newHostId ?: room.hostId)
                    val self = updated.firstOrNull { it.id == state.selfParticipant?.id } ?: state.selfParticipant
                    state.copy(room = updatedRoom, selfParticipant = self)
                }
                syncMediaSessionGate()
                val selfRole = _uiState.value.selfParticipant?.role
                if (selfRole != null && credentials != null && credentials?.role != selfRole) {
                    credentials = credentials?.copy(role = selfRole)
                    credentials?.let { creds -> scope.launch { sessionStore?.saveSession(creds) } }
                }
                if (!isReplay && targetId == credentials?.participantId) {
                    val label = when (newRole) {
                        JamRole.HOST -> "host"
                        JamRole.CO_HOST -> "co-host"
                        JamRole.PARTICIPANT -> "participant"
                    }
                    postNotice("Your role was changed to $label.")
                }
            }

            "participant_presence" -> {
                val pid = payload.optString("participantId")
                val conn = JamConnectionState.fromWire(payload.optString("connectionState"))
                val lastSeen = payload.optLong("lastSeenAt", nowMs())
                _uiState.update { state ->
                    val room = state.room ?: return@update state
                    val updated = room.participants.map { p ->
                        if (p.id == pid) p.copy(connectionState = conn, lastSeenAt = lastSeen) else p
                    }
                    state.copy(room = room.copy(participants = updated))
                }
            }

            "room_mode_changed" -> {
                val mode = JamRoomMode.fromWire(payload.optString("mode"))
                val requireInvite = payload.optBoolean("requireInvite", false)
                _uiState.update { state ->
                    val room = state.room ?: return@update state
                    state.copy(room = room.copy(mode = mode, requireInvite = requireInvite))
                }
                syncMediaSessionGate()
                if (!isReplay) {
                    val label = if (mode == JamRoomMode.COLLABORATIVE) "Collaborative" else "Host Only"
                    postNotice("Room mode changed to $label.")
                }
            }

            "invite_rotated" -> {
                requestSync()
            }

            "room_closed" -> {
                intentionallyDisconnected = true
                teardownConnectionOnly(clearStored = true)
                _uiState.update {
                    it.copy(
                        isRoomClosed = true,
                        roomClosedReason = "The host closed this Jam room.",
                        socketState = JamSocketState.CLOSED
                    )
                }
            }

            "track_resolved", "track_unavailable" -> {
                val pid = payload.optString("participantId")
                val trackId = payload.optString("trackId")
                val status = JamTrackResolutionStatus.fromWire(payload.optString("status"))
                val reason = payload.optString("reason").takeIf { it.isNotBlank() }
                _uiState.update { state ->
                    val room = state.room ?: return@update state
                    val updated = room.participants.map { p ->
                        if (p.id == pid) {
                            p.copy(
                                trackResolution = JamParticipantTrackResolution(
                                    trackId = trackId,
                                    status = status,
                                    reason = reason,
                                    updatedAt = event.serverTimeMs
                                )
                            )
                        } else p
                    }
                    state.copy(room = room.copy(participants = updated))
                }
            }
        }
    }

    // ---- Server-Clock Scheduled Playback & Drift Correction ----

    private fun isSamePlaybackCommand(a: JamPlaybackState?, b: JamPlaybackState): Boolean {
        if (a == null) return false
        return a.revision == b.revision &&
            a.track?.trackId == b.track?.trackId &&
            a.status == b.status &&
            a.positionMs == b.positionMs &&
            a.positionAnchorServerMs == b.positionAnchorServerMs &&
            a.scheduledStartServerMs == b.scheduledStartServerMs &&
            a.playbackRate == b.playbackRate
    }

    private fun applyServerPlayback(playback: JamPlaybackState, forceTrackReload: Boolean) {
        if (!isActiveJamRoom()) {
            syncMediaSessionGate()
            return
        }
        val currentRevision = _uiState.value.room?.playback?.revision ?: -1
        if (playback.revision < currentRevision) return

        val track = playback.track
        if (track == null) {
            syncMediaSessionGate()
            scheduledPlaybackJob?.cancel()
            trackResolutionJob?.cancel()
            lastResolvedDescriptorId = null
            resolvingDescriptorId = null
            lastResolvedTrackId = null
            pendingDescriptorId = null
            pendingTrackId = null
            pendingAppliedPlayback = null
            lastLoadedDescriptorId = null
            lastLoadedTrackId = null
            lastAppliedPlayback = playback
            _uiState.update { it.copy(isResolvingTrack = false, localResolutionStatus = null, localResolutionReason = null) }
            return
        }

        val alreadyResolvingSame = trackResolutionJob?.isActive == true && resolvingDescriptorId == track.trackId
        if (!forceTrackReload && alreadyResolvingSame) {
            return
        }

        val alreadyLoadedSame = track.trackId == lastLoadedDescriptorId &&
            lastLoadedTrackId != null &&
            playbackBridge.confirmedLoadedTrackId() == lastLoadedTrackId

        val pendingId = pendingTrackId
        val alreadyPendingSame = track.trackId == pendingDescriptorId &&
            pendingId != null &&
            playbackBridge.isTrackPendingForJam(pendingId)

        if (!forceTrackReload && alreadyPendingSame) {
            pendingAppliedPlayback = playback
            if (playback.status == JamPlaybackStatus.PAUSED) {
                playbackBridge.setPlayingForJam(false, positionMs = null, playbackRate = playback.playbackRate)
            }
            return
        }

        val needsTrackLoad = forceTrackReload || !alreadyLoadedSame

        if (!needsTrackLoad) {
            if (isSamePlaybackCommand(lastAppliedPlayback, playback)) {
                return
            }
            applyTimingAndState(playback, trackLoadedNow = false)
            return
        }

        scheduledPlaybackJob?.cancel()
        trackResolutionJob?.cancel()
        lastResolvedDescriptorId = track.trackId
        resolvingDescriptorId = track.trackId
        _uiState.update { it.copy(isResolvingTrack = true, localResolutionStatus = null, localResolutionReason = null) }

        trackResolutionJob = scope.launch {
            val result = trackResolver.resolve(track)
            if (resolvingDescriptorId != track.trackId || lastResolvedDescriptorId != track.trackId) return@launch
            resolvingDescriptorId = null
            when (result) {
                is JamTrackResolutionResult.Resolved -> {
                    lastResolvedTrackId = result.track.id
                    pendingDescriptorId = track.trackId
                    pendingTrackId = result.track.id
                    lastLoadedDescriptorId = null
                    lastLoadedTrackId = null
                    lastAppliedPlayback = null
                    _uiState.update {
                        it.copy(
                            isResolvingTrack = false,
                            localResolutionStatus = null,
                            localResolutionReason = null
                        )
                    }
                    // Use the latest playback state in case play/pause/seek arrived while resolving!
                    val latestPlayback = _uiState.value.room?.playback?.takeIf { it.track?.trackId == track.trackId } ?: playback
                    pendingAppliedPlayback = latestPlayback
                    applyTimingAndState(
                        playback = latestPlayback,
                        trackLoadedNow = true,
                        resolvedTrack = result.track,
                        playbackMode = result.playbackMode
                    )
                }

                is JamTrackResolutionResult.Failed -> {
                    lastResolvedTrackId = null
                    pendingDescriptorId = null
                    pendingTrackId = null
                    pendingAppliedPlayback = null
                    lastLoadedDescriptorId = null
                    lastLoadedTrackId = null
                    lastAppliedPlayback = null
                    _uiState.update {
                        it.copy(
                            isResolvingTrack = false,
                            localResolutionStatus = result.status,
                            localResolutionReason = result.reason
                        )
                    }
                    reportResolution(track.trackId, result.status, result.reason)
                }
            }
        }
    }

    private fun applyTimingAndState(
        playback: JamPlaybackState,
        trackLoadedNow: Boolean,
        resolvedTrack: MusicTrack? = null,
        playbackMode: PlaybackMode = PlaybackMode.BEST_QUALITY
    ) {
        scheduledPlaybackJob?.cancel()
        val serverNow = clockSync.serverNowMs()
        val targetPos = JamClockSync.computeAuthoritativePositionMs(playback, serverNow)
        val scheduledServerMs = playback.scheduledStartServerMs
        val shouldPlay = playback.status == JamPlaybackStatus.PLAYING

        if (shouldPlay && scheduledServerMs != null && scheduledServerMs > serverNow + 25L) {
            val waitMs = (clockSync.localTimeForServerMs(scheduledServerMs) - nowMs()).coerceIn(0L, 5_000L)
            if (trackLoadedNow && resolvedTrack != null) {
                pendingAppliedPlayback = playback
                playbackBridge.captureOriginalSessionForJam()
                playbackBridge.playResolvedTrackForJam(
                    track = resolvedTrack,
                    positionMs = playback.positionMs,
                    playImmediately = false,
                    playbackRate = playback.playbackRate,
                    playbackMode = playbackMode
                )
            } else if (!playbackBridge.isBuffering()) {
                lastAppliedPlayback = playback
                playbackBridge.setPlayingForJam(false, positionMs = playback.positionMs, playbackRate = playback.playbackRate)
            } else {
                lastAppliedPlayback = playback
                playbackBridge.setPlayingForJam(false, positionMs = null, playbackRate = playback.playbackRate)
            }
            scheduledPlaybackJob = scope.launch {
                if (waitMs > 0L) delay(waitMs)
                playbackBridge.setPlayingForJam(true, positionMs = null, playbackRate = playback.playbackRate)
            }
            return
        }

        if (trackLoadedNow && resolvedTrack != null) {
            pendingAppliedPlayback = playback
            playbackBridge.captureOriginalSessionForJam()
            playbackBridge.playResolvedTrackForJam(
                track = resolvedTrack,
                positionMs = targetPos,
                playImmediately = shouldPlay,
                playbackRate = playback.playbackRate,
                playbackMode = playbackMode
            )
            return
        }

        if (_uiState.value.isResolvingTrack) return

        // While buffering/preparing locally, do not issue corrective seeks or speed changes.
        if (playbackBridge.isBuffering()) {
            if (!shouldPlay) {
                lastAppliedPlayback = playback
                playbackBridge.setPlayingForJam(false, positionMs = null, playbackRate = playback.playbackRate)
            }
            return
        }

        val localPos = playbackBridge.currentPositionMs()
        val needsSeek = abs(localPos - targetPos) > JamConfig.DRIFT_TOLERANCE_MS
        val playStateMatches = playbackBridge.isPlaying() == shouldPlay
        lastAppliedPlayback = playback
        if (playStateMatches && !needsSeek) {
            return
        }
        val posToApply = if (needsSeek) targetPos else null
        playbackBridge.setPlayingForJam(shouldPlay, positionMs = posToApply, playbackRate = playback.playbackRate)
    }

    private fun applyDriftCorrection(evaluation: JamDriftEvaluation) {
        if (_uiState.value.room == null) return
        if (evaluation.reason == "track_mismatch") {
            requestSync()
            return
        }
        if (_uiState.value.isResolvingTrack || playbackBridge.isBuffering()) {
            return
        }
        val expectedSpeed = evaluation.playbackRate
        val shouldPlay = evaluation.status == JamPlaybackStatus.PLAYING
        val serverNow = clockSync.serverNowMs()
        val scheduled = evaluation.scheduledStartServerMs
        if (shouldPlay && scheduled != null && scheduled > serverNow + 25L) {
            scheduledPlaybackJob?.cancel()
            val waitMs = (clockSync.localTimeForServerMs(scheduled) - nowMs()).coerceIn(0L, 5_000L)
            playbackBridge.setPlayingForJam(false, positionMs = evaluation.authoritativePositionMs, playbackRate = expectedSpeed)
            scheduledPlaybackJob = scope.launch {
                if (waitMs > 0L) delay(waitMs)
                playbackBridge.setPlayingForJam(true, playbackRate = expectedSpeed)
            }
            return
        }
        if (evaluation.reason == "play_state_mismatch") {
            playbackBridge.setPlayingForJam(shouldPlay, positionMs = evaluation.authoritativePositionMs, playbackRate = expectedSpeed)
        } else if (abs(evaluation.driftMs) > JamConfig.DRIFT_TOLERANCE_MS) {
            playbackBridge.setPlaybackSpeedForJam(expectedSpeed)
            playbackBridge.seekForJam(evaluation.authoritativePositionMs)
        }
    }

    private fun reportResolution(trackId: String, status: JamTrackResolutionStatus, reason: String?) {
        val frame = JSONObject().apply {
            put("type", "track_resolution")
            put("trackId", trackId)
            put("status", status.wireValue)
            if (!reason.isNullOrBlank()) put("reason", reason.take(160))
        }
        sendBackgroundFrame(frame)
    }

    // ---- Background Timers, Reconnect & Token Refresh ----

    private fun startBackgroundLoops() {
        stopBackgroundLoops()
        heartbeatJob = scope.launch {
            while (!intentionallyDisconnected) {
                delay(heartbeatIntervalMs)
                sendBackgroundFrame(JSONObject().put("type", "heartbeat"))
            }
        }
        clockSyncJob = scope.launch {
            while (!intentionallyDisconnected) {
                delay(JamConfig.CLOCK_SYNC_INTERVAL_MS)
                sendClockPing()
            }
        }
        syncCheckJob = scope.launch {
            while (!intentionallyDisconnected) {
                delay(syncCheckIntervalMs)
                val room = _uiState.value.room ?: continue
                if (room.playback.track == null || _uiState.value.isResolvingTrack || playbackBridge.isBuffering()) continue
                if (!appInForeground && room.playback.status != JamPlaybackStatus.PLAYING) continue
                val frame = JSONObject().apply {
                    put("type", "sync_check")
                    put(
                        "trackId",
                        room.playback.track.trackId.takeIf {
                            lastLoadedTrackId != null && lastLoadedDescriptorId == room.playback.track.trackId
                        }
                    )
                    put("positionMs", playbackBridge.currentPositionMs().coerceAtLeast(0L))
                    put("isPlaying", playbackBridge.isPlaying())
                    put("clientTimeMs", nowMs())
                    if (clockSync.rttMs > 0L) put("rttMs", clockSync.rttMs)
                }
                sendBackgroundFrame(frame)
            }
        }
    }

    private fun stopBackgroundLoops() {
        heartbeatJob?.cancel(); heartbeatJob = null
        syncCheckJob?.cancel(); syncCheckJob = null
        clockSyncJob?.cancel(); clockSyncJob = null
    }

    private fun sendClockPing() {
        sendBackgroundFrame(JSONObject().apply {
            put("type", "clock_ping")
            put("clientSentMs", nowMs())
        })
    }

    private fun requestSync() {
        val now = nowMs()
        if (now - lastSyncRequestAtMs < 1_000L) return
        lastSyncRequestAtMs = now
        val sent = sendBackgroundFrame(JSONObject().apply {
            put("type", "sync_request")
            if (lastAppliedSeq > 0) put("lastSeq", lastAppliedSeq)
        })
        if (!sent) {
            reconcileRoomStateAfterSendFailure()
        }
    }

    private fun sendCommandOrFail(
        frame: JSONObject,
        commandId: String,
        actionLabel: String,
        reconcileOnFailure: Boolean = true
    ): Boolean {
        val sent = wsClient.send(frame)
        if (!sent) {
            pendingCommandIds.remove(commandId)
            val currentSocketState = _uiState.value.socketState
            val message = when (currentSocketState) {
                JamSocketState.CONNECTING, JamSocketState.RECONNECTING ->
                    "Reconnecting to Jam — $actionLabel was not applied."
                else ->
                    "Not connected to Jam — $actionLabel was not sent."
            }
            postNotice(message)
            ensureReconnectIfDisconnected()
            if (reconcileOnFailure) {
                reconcileRoomStateAfterSendFailure()
            }
        }
        return sent
    }

    private fun sendBackgroundFrame(frame: JSONObject): Boolean {
        val sent = wsClient.send(frame)
        if (!sent) {
            ensureReconnectIfDisconnected()
        }
        return sent
    }

    private fun ensureReconnectIfDisconnected() {
        if (intentionallyDisconnected || credentials == null) return
        val currentState = _uiState.value.socketState
        if (currentState != JamSocketState.CONNECTING && currentState != JamSocketState.RECONNECTING) {
            _uiState.update { it.copy(socketState = JamSocketState.RECONNECTING) }
            scheduleReconnect()
        }
    }

    private fun reconcileRoomStateAfterSendFailure() {
        val creds = credentials ?: return
        if (intentionallyDisconnected) return
        val now = nowMs()
        if (now - lastFailureReconcileAtMs < 2_000L) return
        lastFailureReconcileAtMs = now
        scope.launch {
            try {
                val (snapshot, self, replayAndChat) = apiClient.getRoomState(
                    roomCode = creds.roomCode,
                    token = creds.token,
                    sinceSeq = lastAppliedSeq.takeIf { it > 0 },
                    includeChat = true
                )
                if (snapshot.seq < lastAppliedSeq) {
                    return@launch
                }
                applyRoomSnapshot(snapshot)
                if (snapshot.status != JamRoomStatus.ACTIVE) return@launch
                _uiState.update { state ->
                    state.copy(
                        selfParticipant = self,
                        chatMessages = mergeChatMessages(state.chatMessages, replayAndChat.second),
                        lastSyncedAtMs = nowMs()
                    )
                }
                applyServerPlayback(snapshot.playback, forceTrackReload = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: JamApiException) {
                when (err.code) {
                    "TOKEN_EXPIRED", "UNAUTHORIZED" -> attemptTokenRefreshAndReconnect()
                    "ROOM_CLOSED" -> {
                        intentionallyDisconnected = true
                        teardownConnectionOnly(clearStored = true)
                        _uiState.update {
                            it.copy(
                                isRoomClosed = true,
                                roomClosedReason = "This Jam room has been closed.",
                                socketState = JamSocketState.CLOSED
                            )
                        }
                    }
                    "TOKEN_REVOKED" -> {
                        intentionallyDisconnected = true
                        teardownConnectionOnly(clearStored = true)
                        _uiState.update {
                            it.copy(
                                isKicked = true,
                                roomClosedReason = "Your access to this room was revoked.",
                                socketState = JamSocketState.CLOSED
                            )
                        }
                    }
                }
            } catch (_: Exception) {
                // Transient offline failure while reconciling; WebSocket reconnect handles recovery.
            }
        }
    }

    private fun handleRestCommandFailure(err: JamApiException, actionLabel: String) {
        when (err.code) {
            "TOKEN_EXPIRED", "UNAUTHORIZED" -> attemptTokenRefreshAndReconnect()
            "ROOM_CLOSED" -> {
                intentionallyDisconnected = true
                teardownConnectionOnly(clearStored = true)
                _uiState.update {
                    it.copy(
                        isRoomClosed = true,
                        roomClosedReason = "This Jam room has been closed.",
                        socketState = JamSocketState.CLOSED
                    )
                }
            }
            "TOKEN_REVOKED" -> {
                intentionallyDisconnected = true
                teardownConnectionOnly(clearStored = true)
                _uiState.update {
                    it.copy(
                        isKicked = true,
                        roomClosedReason = "Your access to this room was revoked.",
                        socketState = JamSocketState.CLOSED
                    )
                }
            }
            "VERSION_CONFLICT", "QUEUE_CONFLICT" -> {
                postNotice("Room updated — refreshing state before retrying $actionLabel.")
                reconcileRoomStateAfterSendFailure()
            }
            else -> postError(err.error)
        }
    }

    private fun scheduleReconnect(immediate: Boolean = false, customDelayMs: Long? = null) {
        if (intentionallyDisconnected || credentials == null) return
        reconnectJob?.cancel()
        val delayMs = when {
            immediate -> 100L
            customDelayMs != null -> customDelayMs
            else -> {
                val exp = (reconnectBaseMs * (1L shl reconnectAttempt.coerceAtMost(5))).coerceAtMost(reconnectMaxMs)
                val jitter = (Random.nextDouble() * 0.35 * exp).toLong()
                (exp + jitter).coerceAtMost(reconnectMaxMs)
            }
        }
        reconnectAttempt++
        reconnectJob = scope.launch {
            delay(delayMs)
            if (!intentionallyDisconnected && credentials != null) {
                connectWebSocket()
            }
        }
    }

    private fun scheduleTokenRefreshIfNeeded() {
        tokenRefreshJob?.cancel()
        val creds = credentials ?: return
        val remaining = creds.tokenExpiresAt - nowMs() - JamConfig.TOKEN_REFRESH_MARGIN_MS
        val delayMs = remaining.coerceAtLeast(15_000L)
        tokenRefreshJob = scope.launch {
            delay(delayMs)
            refreshTokenNow()
        }
    }

    private fun attemptTokenRefreshAndReconnect() {
        if (tokenRefreshAttemptedOnAuthError) {
            intentionallyDisconnected = true
            teardownConnectionOnly(clearStored = true)
            _uiState.update {
                it.copy(
                    isRoomClosed = true,
                    roomClosedReason = "Your session expired. Please rejoin the Jam.",
                    socketState = JamSocketState.CLOSED
                )
            }
            return
        }
        tokenRefreshAttemptedOnAuthError = true
        scope.launch {
            val ok = refreshTokenNow()
            if (ok && !intentionallyDisconnected) {
                connectWebSocket()
            }
        }
    }

    private suspend fun refreshTokenNow(): Boolean {
        val creds = credentials ?: return false
        return try {
            val refreshed = apiClient.refreshToken(creds.roomCode, creds.token)
            val updated = creds.copy(token = refreshed.token, tokenExpiresAt = refreshed.tokenExpiresAt, role = refreshed.role)
            credentials = updated
            sessionStore?.updateToken(updated.token, updated.tokenExpiresAt, updated.role)
            scheduleTokenRefreshIfNeeded()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: JamApiException) {
            if (err.code in TERMINAL_SESSION_ERRORS) {
                intentionallyDisconnected = true
                teardownConnectionOnly(clearStored = true)
                _uiState.update {
                    it.copy(
                        isRoomClosed = true,
                        roomClosedReason = friendlyErrorMessage(err.error),
                        socketState = JamSocketState.CLOSED
                    )
                }
            }
            false
        }
    }

    // ---- State Helpers ----

    private fun applyRoomSnapshot(snapshot: JamRoomSnapshot) {
        val selfId = credentials?.participantId
        val self = selfId?.let { id -> snapshot.participants.firstOrNull { it.id == id } }
        if (snapshot.status == JamRoomStatus.CLOSED) {
            intentionallyDisconnected = true
            teardownConnectionOnly(clearStored = true)
            _uiState.update { state ->
                state.copy(
                    room = snapshot,
                    selfParticipant = self ?: state.selfParticipant,
                    isRoomClosed = true,
                    roomClosedReason = state.roomClosedReason ?: "This Jam room has been closed.",
                    socketState = JamSocketState.CLOSED
                )
            }
            return
        }
        if (snapshot.seq > lastAppliedSeq) {
            lastAppliedSeq = snapshot.seq
            scope.launch { sessionStore?.updateLastSeq(snapshot.seq) }
        }
        if (self != null && credentials != null && credentials?.role != self.role) {
            credentials = credentials?.copy(role = self.role, inviteId = snapshot.inviteId)
            credentials?.let { creds -> scope.launch { sessionStore?.saveSession(creds) } }
        }
        var previousTrack: JamTrackDescriptor? = null
        _uiState.update { state ->
            previousTrack = state.room?.playback?.track
            state.copy(
                room = snapshot,
                selfParticipant = self ?: state.selfParticipant
            )
        }
        syncMediaSessionGate()
        recordTrackTransition(previousTrack, snapshot.playback.track)
    }

    private fun recordTrackTransition(previous: JamTrackDescriptor?, next: JamTrackDescriptor?) {
        if (next == null || previous == null || previous.trackId == next.trackId) return
        if (pendingBackwardTrackId == next.trackId) {
            pendingBackwardTrackId = null
            return
        }
        synchronized(roomTrackHistoryLock) {
            if (roomTrackHistory.lastOrNull()?.trackId != previous.trackId) {
                roomTrackHistory.addLast(previous)
                while (roomTrackHistory.size > MAX_ROOM_TRACK_HISTORY) {
                    roomTrackHistory.removeFirst()
                }
            }
        }
    }

    private fun updateRoomPlayback(playback: JamPlaybackState) {
        var previousTrack: JamTrackDescriptor? = null
        var updated = false
        _uiState.update { state ->
            val room = state.room ?: return@update state
            if (playback.revision < room.playback.revision) return@update state
            previousTrack = room.playback.track
            updated = true
            state.copy(room = room.copy(playback = playback))
        }
        if (updated) {
            syncMediaSessionGate()
            recordTrackTransition(previousTrack, playback.track)
        }
    }

    private fun updateRoomQueue(queue: JamQueueState) {
        _uiState.update { state ->
            val room = state.room ?: return@update state
            if (queue.revision < room.queue.revision) return@update state
            state.copy(room = room.copy(queue = queue))
        }
    }

    private fun mergeChatMessages(existing: List<JamChatMessage>, incoming: List<JamChatMessage>): List<JamChatMessage> {
        if (incoming.isEmpty()) return existing
        val byId = LinkedHashMap<String, JamChatMessage>(existing.size + incoming.size)
        for (m in existing) byId[m.id] = m
        for (m in incoming) byId[m.id] = m
        return byId.values.sortedBy { it.createdAt }.takeLast(JamConfig.MAX_CHAT_HISTORY)
    }

    private fun newCommandId(): String {
        val id = "cmd_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        pendingCommandIds.add(id)
        if (pendingCommandIds.size > 60) pendingCommandIds.clear()
        return id
    }

    private fun postNotice(message: String) {
        _uiState.update { it.copy(statusNotice = message) }
    }

    private fun postError(error: JamError) {
        _uiState.update { it.copy(errorMessage = friendlyErrorMessage(error), errorCode = error.code) }
    }

    companion object {
        private const val MAX_ROOM_TRACK_HISTORY = 30
        private val TERMINAL_SESSION_ERRORS = setOf(
            "UNAUTHORIZED",
            "TOKEN_EXPIRED",
            "TOKEN_INVALID",
            "TOKEN_REVOKED",
            "ROOM_NOT_FOUND",
            "ROOM_CLOSED"
        )

        fun friendlyErrorMessage(error: JamError): String = when (error.code) {
            "INVALID_ROOM_CODE" -> "Room code must be 6 valid letters or numbers."
            "ROOM_NOT_FOUND" -> "Room not found or it may have expired."
            "ROOM_CLOSED" -> "This Jam room has been closed."
            "ROOM_FULL" -> "This Jam room is full (max ${JamConfig.MAX_PARTICIPANTS} listeners)."
            "INVITE_INVALID" -> "This invite link is invalid, expired, or was rotated."
            "FORBIDDEN" -> error.message.ifBlank { "You don't have permission for that action." }
            "ALREADY_IN_ROOM" -> "This device is already in the room."
            "QUEUE_FULL" -> "Shared queue limit reached (max ${JamConfig.MAX_QUEUE_ITEMS} tracks)."
            "RATE_LIMITED" -> error.retryAfterSeconds?.let { "Too many requests. Please wait ${it}s." }
                ?: "Too many requests. Please slow down."
            "REDIS_QUOTA_EXCEEDED" -> "Jam service quota reached temporarily. Please try again later."
            "REDIS_UNAVAILABLE", "CONFIGURATION_ERROR" -> "Jam service is temporarily unavailable."
            "NETWORK_ERROR" -> "Couldn't reach WavTape Jam. Check your internet connection."
            "TOKEN_EXPIRED", "UNAUTHORIZED" -> "Your room session expired. Please rejoin."
            "TOKEN_REVOKED" -> "Your access to this room was revoked."
            else -> error.message.ifBlank { "Something went wrong with WavTape Jam." }
        }
    }
}
