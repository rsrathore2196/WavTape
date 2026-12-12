package com.example.playback

import android.content.Context
import androidx.annotation.Keep
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import com.google.android.gms.cast.MediaQueueItem
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.session.MediaSession
import com.example.service.PlaybackSessionStore
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Keep
class WavTapeCastOptions : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions = CastOptions.Builder()
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        .setEnableReconnectionService(true).build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider> = emptyList()
}

internal data class ConnectState(val device: String? = null, val status: String = "Find a Cast device",
    val transferring: Boolean = false, val active: Boolean = false)

internal object WavTapeConnect {
    private val _sdk = MutableStateFlow<CastContext?>(null)
    val sdk = _sdk.asStateFlow()
    val state = MutableStateFlow(ConnectState())
    private var loading = false

    fun discover(context: Context) {
        if (loading || _sdk.value != null) return
        loading = true
        val app = context.applicationContext
        try {
            CastContext.getSharedInstance(app, ContextCompat.getMainExecutor(app))
                .addOnSuccessListener { cast -> loading = false; _sdk.value = cast }
                .addOnFailureListener { loading = false; state.value = ConnectState(status = "Google Cast is unavailable") }
        } catch (_: RuntimeException) {
            loading = false
            state.value = ConnectState(status = "Google Cast is unavailable")
        }
    }

    fun disconnect() { _sdk.value?.sessionManager?.endCurrentSession(true) }
}

/** Default Cast receives only public, credential-free progressive files. */
internal fun publicCastItem(item: MediaItem, policy: PlaybackSourcePolicy? = null): MediaItem? {
    val url = item.localConfiguration?.uri.toString().toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null || item.localConfiguration?.drmConfiguration != null ||
        item.mediaId.isBlank() || com.example.data.model.isLocalRecording(item.mediaId) ||
        com.example.data.remote.StreamingAddons.hasRegisteredTransport(url.toString())) return null
    if (policy?.online == false || policy?.ready == false) return null
    val file = com.example.data.remote.ArchiveFileKey.nativeTransport(url.toString())
    val saavn = file == null && (url.host == "saavncdn.com" || url.host.endsWith(".saavncdn.com")) &&
        url.pathSegments.last().matches(Regex("[A-Za-z0-9_.-]+\\.(?:mp4|m4a|aac)"))
    val address = when {
        file != null && policy?.allowsArchive != false -> file.url
        saavn && policy?.allows(PlaybackSourceKind.JIOSAAVN) != false &&
            policy?.acceptsStreamBitrate(item.mediaMetadata.extras?.getInt("bitrate") ?: 0,
                android.net.Uri.parse(url.toString())) != false -> url
        else -> return null
    }
    val mime = when (address.pathSegments.last().substringAfterLast('.').lowercase(java.util.Locale.ROOT)) {
        "mp3" -> "audio/mpeg"
        "m4a", "mp4" -> "audio/mp4"
        "aac" -> "audio/aac"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        else -> return null
    }
    return MediaItem.Builder().setMediaId(item.mediaId).setUri(address.toString()).setMimeType(mime)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(item.mediaMetadata.title).setArtist(item.mediaMetadata.artist)
            .setAlbumTitle(item.mediaMetadata.albumTitle).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setIsPlayable(true).setIsBrowsable(false).build()).build()
}

internal data class CastQueueWindow(val indices: List<Int>, val start: Int)

/** Keep the full queue locally. Stop at the next occurrence the receiver cannot play. */
internal fun castQueueWindow(order: List<Int>, selected: Int, supported: Set<Int>, capacity: Int = 250): CastQueueWindow? {
    val current = order.indexOf(selected)
    if (current < 0 || selected !in supported || capacity < 1) return null
    var start = current
    while (start > 0 && current - start < capacity / 2 && order[start - 1] in supported) start--
    var end = current + 1
    while (end < order.size && end - start < capacity && order[end] in supported) end++
    return CastQueueWindow(order.subList(start, end), current - start)
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class CastPlaybackTransfer(
    private val context: Context,
    private val sdk: CastContext,
    private val session: MediaSession,
    private val local: androidx.media3.exoplayer.ExoPlayer,
    private val scope: CoroutineScope,
    private val policy: () -> PlaybackSourcePolicy,
    private val beforeHandoff: () -> Unit
) : AutoCloseable {
    private var preloadItem: MediaItem? = null
    private val remote = CastPlayer(sdk, object : MediaItemConverter {
        private val converter = DefaultMediaItemConverter()
        override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
            val item = converter.toMediaQueueItem(mediaItem)
            return if (mediaItem === preloadItem) MediaQueueItem.Builder(item).setAutoplay(false).build() else item
        }
        override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem = converter.toMediaItem(mediaQueueItem)
    })
    private var pausedForHandoff = false
    private var handoffSelection: MediaItem? = null
    private var job: Job? = null
    private var ticker: Job? = null
    private var saved: PlaybackSessionStore.Snapshot? = null
    private var originals = emptyMap<String, MediaItem>()
    private var localOrder = emptyList<MediaItem>()
    private var activeOrder = emptyList<Int>()
    private var remoteIndices = emptyList<Int>()
    private var localRepeat = Player.REPEAT_MODE_OFF
    private var localShuffled = false
    private var heldPlaying = false
    private var closed = false
    val active: Boolean get() = session.player === remote

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (!active) return
            capture()
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            if (active) disconnect("The receiver couldn't play this audio")
        }
    }

    init {
        remote.addListener(listener)
        remote.setSessionAvailabilityListener(object : SessionAvailabilityListener {
            override fun onCastSessionAvailable() = connect()
            override fun onCastSessionUnavailable() = returnToLocal()
        })
        if (remote.isCastSessionAvailable) connect()
    }

    private fun connect() {
        if (closed || active || job?.isActive == true) return
        val deviceName = sdk.sessionManager.currentCastSession?.castDevice?.friendlyName ?: "Cast device"
        WavTapeConnect.state.value = ConnectState(deviceName, "Connecting…", transferring = true)
        job = scope.launch {
            val timeline = local.currentTimeline
            val selected = local.currentMediaItem ?: return@launch disconnect("Play a compatible public track first")
            val items = PlaybackSessionStore.validatedTimelineItems(timeline)
            ensureActive()
            if (local.currentTimeline !== timeline || local.currentMediaItem !== selected)
                return@launch disconnect("The local queue changed during connection")
            if (items.isNullOrEmpty()) return@launch disconnect("This queue can't be transferred")
            localShuffled = local.shuffleModeEnabled
            val selectedIndex = local.currentMediaItemIndex
            val initialPolicy = policy()
            val (order, prepared) = withContext(com.example.performance.AppDispatchers.CpuBounded) {
                val order = if (localShuffled) PlaybackSessionStore.captureShuffleOrder(timeline) else emptyList()
                val indices = order.ifEmpty { items.indices.toList() }
                val selectedPosition = indices.indexOf(selectedIndex)
                val candidates = if (selectedPosition < 0) emptyList() else indices.subList(
                    (selectedPosition - 125).coerceAtLeast(0), (selectedPosition + 250).coerceAtMost(indices.size))
                order to candidates.mapNotNull { index -> publicCastItem(items[index], initialPolicy)?.let { index to it } }.toMap()
            }
            ensureActive()
            if (local.currentTimeline !== timeline || local.currentMediaItem !== selected || local.currentMediaItemIndex != selectedIndex ||
                local.shuffleModeEnabled != localShuffled || policy().key != initialPolicy.key)
                return@launch disconnect("The local queue changed during connection")
            activeOrder = order
            val indices = order.ifEmpty { items.indices.toList() }
            val window = castQueueWindow(indices, selectedIndex, prepared.keys)
                ?: return@launch disconnect("This recording needs a source the receiver can access directly")
            val castItems = window.indices.map(prepared::getValue)
            val index = window.start
            remoteIndices = window.indices
            localRepeat = local.repeatMode
            originals = window.indices.map(items::get).associateBy { it.mediaId }
            localOrder = items
            preloadItem = castItems[index]
            remote.pause()
            try { remote.setMediaItems(castItems, index, local.currentPosition.coerceAtLeast(0)) }
            finally { preloadItem = null }
            remote.repeatMode = if (remoteIndices.size == items.size || localRepeat == Player.REPEAT_MODE_ONE)
                localRepeat else Player.REPEAT_MODE_OFF
            remote.prepare()
            val ready = withTimeoutOrNull(10_000L) {
                while (remote.isCastSessionAvailable && remote.playerError == null && local.currentTimeline === timeline) {
                    if (remote.playbackState == Player.STATE_READY && remote.currentMediaItem?.mediaId == selected.mediaId) {
                        return@withTimeoutOrNull true
                    }
                    delay(100)
                }
                false
            }
            if (ready != true || local.currentMediaItem !== selected || local.currentTimeline !== timeline ||
                local.currentMediaItemIndex != selectedIndex || local.shuffleModeEnabled != localShuffled ||
                local.repeatMode != localRepeat || policy().key != initialPolicy.key)
                return@launch disconnect("The receiver couldn't prepare this queue")
            heldPlaying = local.playWhenReady
            val position = local.currentPosition.coerceAtLeast(0)
            handoffSelection = selected
            beforeHandoff()
            local.pause()
            pausedForHandoff = heldPlaying
            local.stop()
            remote.pause()
            remote.seekTo(index, position)
            session.setPlayer(remote)
            pausedForHandoff = false
            handoffSelection = null
            if (index in 0 until remote.mediaItemCount) {
                val uid = remote.currentTimeline.getWindow(index, androidx.media3.common.Timeline.Window()).uid
                (uid as? Int)?.let(remote::getItem)?.let { row ->
                    sdk.sessionManager.currentCastSession?.remoteMediaClient?.queueUpdateItems(
                        arrayOf(MediaQueueItem.Builder(row).setAutoplay(true).build()), null)
                }
            }
            session.setSessionExtras(android.os.Bundle(session.sessionExtras).apply {
                remove("active_audio")
                remove("jio_fallback_status")
            })
            if (heldPlaying) remote.play()
            capture()
            ticker = scope.launch { while (active) { delay(5_000L); capture() } }
        }
    }

    private fun capture() {
        val index = remote.currentMediaItemIndex
        if (remote.mediaItemCount == 0) {
            if (saved != null) {
                saved = null
                PlaybackSessionStore.clear(context)
            }
            return
        }
        if (index !in 0 until remote.mediaItemCount) return
        val remoteItems = List(remote.mediaItemCount) { remote.getMediaItemAt(it) }
        val tracks = remoteItems.map { originals[it.mediaId] ?: it }
        val indices = activeOrder.ifEmpty { localOrder.indices.toList() }
        val unchanged = remoteItems.map(MediaItem::mediaId) == remoteIndices.map { localOrder[it].mediaId }
        val originalIndex = remoteIndices.getOrNull(index)?.takeIf { unchanged }
        val authorizedItem = originalIndex?.let(localOrder::get) ?: tracks[index]
        if (publicCastItem(authorizedItem, policy()) == null) {
            disconnect("Current playback source settings no longer allow this receiver")
            return
        }
        heldPlaying = remote.playWhenReady
        val partial = remoteIndices.size < localOrder.size
        saved = if (originalIndex != null) PlaybackSessionStore.Snapshot(localOrder, originalIndex,
            remote.currentPosition.coerceAtLeast(0), localShuffled, if (partial) localRepeat else remote.repeatMode, activeOrder)
        else PlaybackSessionStore.Snapshot(tracks, index, remote.currentPosition.coerceAtLeast(0), repeatMode = remote.repeatMode)
        if (partial && originalIndex != null && remote.playbackState == Player.STATE_ENDED) {
            val next = indices.getOrNull(indices.indexOf(originalIndex) + 1)
                ?: indices.firstOrNull().takeIf { localRepeat == Player.REPEAT_MODE_ALL }
            if (next != null && heldPlaying) {
                saved = saved?.copy(index = next, positionMs = 0)
                disconnect("Next track needs phone playback", receiverEnded = true)
                return
            }
        }
        saved?.let { PlaybackSessionStore.checkpoint(context, it) }

        val cast = sdk.sessionManager.currentCastSession
        val device = cast?.castDevice?.friendlyName ?: "Cast device"
        val mime = cast?.remoteMediaClient?.mediaInfo?.contentType.orEmpty()
        val codec = when (mime) {
            "audio/mpeg" -> "MP3"
            "audio/aac" -> "AAC"
            "audio/mp4" -> "MP4 audio"
            "audio/flac" -> "FLAC"
            "audio/wav" -> "WAV"
            else -> ""
        }
        val reportedSource = if (com.example.data.remote.ArchiveFileKey.nativeTransport(
                authorizedItem.localConfiguration?.uri.toString()) != null) "Internet Archive" else "JioSaavn"
        WavTapeConnect.state.value = ConnectState(device, if (partial) "Connected · compatible tracks" else "Connected", active = true)
        AudioSignalPath.update {
            SignalPathState(trackId = remote.currentMediaItem?.mediaId.orEmpty(), source = reportedSource,
                quality = StreamQualityBadge(codec = codec), outputDevice = device, outputType = "Google Cast",
                mode = "Remote", outputRouteVerified = cast?.castDevice != null, playbackStatus = when {
                    remote.isPlaying -> "Playing"
                    remote.playbackState == Player.STATE_BUFFERING -> "Buffering"
                    else -> "Paused"
                }, bitPerfectRequested = it.bitPerfectRequested)
        }
    }

    private fun disconnect(status: String, receiverEnded: Boolean = false) {
        returnToLocal(receiverEnded)
        WavTapeConnect.state.value = ConnectState(status = status)
        WavTapeConnect.disconnect()
    }

    private fun returnToLocal(receiverEnded: Boolean = false) {
        val wasConnected = active || WavTapeConnect.state.value.transferring
        job?.cancel(); job = null
        ticker?.cancel(); ticker = null
        if (active) {
            val snapshot = saved
            val resume = heldPlaying
            session.setPlayer(local)
            remote.pause()
            AudioSignalPath.reset()
            if (snapshot == null) {
                local.clearMediaItems()
            } else {
                local.setMediaItems(snapshot.queueForRestore(), snapshot.index, snapshot.positionMs)
                if (!closed) {
                    local.prepare()
                    // A lost route doesn't prove that the receiver stopped.
                    if (resume && receiverEnded) local.play()
                }
            }
        }
        if (!closed && pausedForHandoff && handoffSelection === local.currentMediaItem) {
            local.prepare()
            local.play()
        }
        pausedForHandoff = false
        handoffSelection = null
        saved = null
        localOrder = emptyList()
        activeOrder = emptyList()
        remoteIndices = emptyList()
        originals = emptyMap()
        if (wasConnected) WavTapeConnect.state.value = ConnectState()
    }

    override fun close() {
        closed = true
        returnToLocal()
        remote.removeListener(listener)
        remote.setSessionAvailabilityListener(null)
        remote.release()
    }
}
