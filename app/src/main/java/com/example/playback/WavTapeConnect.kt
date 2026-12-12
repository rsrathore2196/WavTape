package com.example.playback

import android.content.Context
import androidx.annotation.Keep
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.cast.CastPlayer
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

/**
 * The default receiver cannot honor sender-only DataSources, authentication, or SAF grants.
 * Send only public Archive download paths, rebuilt without extras, artwork or credentials.
 */
internal fun publicCastItem(item: MediaItem): MediaItem? {
    val url = item.localConfiguration?.uri.toString().toHttpUrlOrNull() ?: return null
    if (url.query != null || url.fragment != null || item.localConfiguration?.drmConfiguration != null) return null
    val file = com.example.data.remote.ArchiveFileKey.nativeTransport(url.toString()) ?: return null
    val mime = when (file.extension) {
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "aac" -> "audio/aac"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        else -> return null
    }
    // Cast's default converter carries the item's identity back in receiver metadata.
    // The source URL and public labels are the only information needed on the receiver.
    if (item.mediaId.isBlank() || com.example.data.model.isLocalRecording(item.mediaId)) return null
    return MediaItem.Builder().setMediaId(item.mediaId).setUri(file.url.toString()).setMimeType(mime)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(item.mediaMetadata.title).setArtist(item.mediaMetadata.artist)
            .setAlbumTitle(item.mediaMetadata.albumTitle).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setIsPlayable(true).setIsBrowsable(false).build()).build()
}

@androidx.annotation.OptIn(UnstableApi::class)
internal class CastPlaybackTransfer(
    private val context: Context,
    private val sdk: CastContext,
    private val session: MediaSession,
    private val local: androidx.media3.exoplayer.ExoPlayer,
    private val scope: CoroutineScope,
    private val sourceAuthorized: () -> Boolean,
    private val beforeHandoff: () -> Unit
) : AutoCloseable {
    private val remote = CastPlayer(sdk)
    private var job: Job? = null
    private var ticker: Job? = null
    private var saved: PlaybackSessionStore.Snapshot? = null
    private var originals = emptyMap<String, MediaItem>()
    private var localOrder = emptyList<MediaItem>()
    private var activeOrder = emptyList<Int>()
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
            if (!sourceAuthorized()) return@launch disconnect("Enable Internet Archive and Maximum quality for this queue")
            val timeline = local.currentTimeline
            val selected = local.currentMediaItem ?: return@launch disconnect("Play a compatible public track first")
            val items = PlaybackSessionStore.validatedTimelineItems(timeline)
            ensureActive()
            if (local.currentTimeline !== timeline || local.currentMediaItem !== selected)
                return@launch disconnect("The local queue changed during connection")
            if (items.isNullOrEmpty() || items.size > 250) return@launch disconnect("This queue can't be transferred")
            localShuffled = local.shuffleModeEnabled
            activeOrder = if (localShuffled) PlaybackSessionStore.captureShuffleOrder(timeline) else emptyList()
            val indices = activeOrder.ifEmpty { items.indices.toList() }
            val castItems = indices.map { index ->
                publicCastItem(items[index]) ?: return@launch disconnect("This queue contains audio the receiver can't access")
            }
            val index = indices.indexOf(local.currentMediaItemIndex)
            if (index !in castItems.indices) return@launch disconnect("The queue changed during connection")
            originals = items.associateBy { it.mediaId }
            localOrder = items
            remote.pause()
            remote.setMediaItems(castItems, index, local.currentPosition.coerceAtLeast(0))
            remote.repeatMode = local.repeatMode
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
            if (ready != true || local.currentMediaItem?.mediaId != selected.mediaId)
                return@launch disconnect("The receiver couldn't prepare this queue")
            heldPlaying = local.playWhenReady
            val position = local.currentPosition.coerceAtLeast(0)
            beforeHandoff()
            local.pause()
            local.stop()
            remote.seekTo(index, position)
            session.setPlayer(remote)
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
        if (!sourceAuthorized()) {
            disconnect("The current playback source settings no longer allow this queue")
            return
        }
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
        val unchanged = remoteItems.map(MediaItem::mediaId) == indices.map { localOrder[it].mediaId }
        heldPlaying = remote.playWhenReady
        saved = if (unchanged) PlaybackSessionStore.Snapshot(localOrder, indices[index],
            remote.currentPosition.coerceAtLeast(0), localShuffled, remote.repeatMode, activeOrder)
        else PlaybackSessionStore.Snapshot(tracks, index, remote.currentPosition.coerceAtLeast(0), repeatMode = remote.repeatMode)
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
        WavTapeConnect.state.value = ConnectState(device, "Connected", active = true)
        AudioSignalPath.update {
            SignalPathState(trackId = remote.currentMediaItem?.mediaId.orEmpty(), source = "Internet Archive",
                quality = StreamQualityBadge(codec = codec), outputDevice = device, outputType = "Google Cast",
                mode = "Remote", outputRouteVerified = cast?.castDevice != null, playbackStatus = when {
                    remote.isPlaying -> "Playing"
                    remote.playbackState == Player.STATE_BUFFERING -> "Buffering"
                    else -> "Paused"
                }, bitPerfectRequested = it.bitPerfectRequested)
        }
    }

    private fun disconnect(status: String) {
        returnToLocal()
        WavTapeConnect.state.value = ConnectState(status = status)
        WavTapeConnect.disconnect()
    }

    private fun returnToLocal() {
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
                    if (resume) local.play()
                }
            }
        }
        saved = null
        localOrder = emptyList()
        activeOrder = emptyList()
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
