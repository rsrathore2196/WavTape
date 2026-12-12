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
    private var localGrant: Pair<String, Long>? = null

    fun allowLocalMedia(receiver: String?) {
        localGrant = receiver?.let { it to android.os.SystemClock.elapsedRealtime() + 30_000L }
    }

    fun consumeLocalMediaGrant(receiver: String?): Boolean {
        val grant = localGrant.also { localGrant = null } ?: return false
        return grant.first == receiver && android.os.SystemClock.elapsedRealtime() < grant.second
    }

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

    internal var returnToPhone: (() -> Unit)? = null

    fun disconnect() { returnToPhone?.invoke() ?: endCastSession() }

    internal fun endCastSession() { _sdk.value?.sessionManager?.endCurrentSession(true) }
}

/** Default Cast receives only public, credential-free progressive files. */
internal fun publicCastItem(item: MediaItem, policy: PlaybackSourcePolicy? = null): MediaItem? {
    val url = item.localConfiguration?.uri.toString().toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null || item.localConfiguration?.drmConfiguration != null ||
        item.mediaId.isBlank() || com.example.data.model.isLocalRecording(item.mediaId)) return null
    if (policy?.online == false || policy?.ready == false) return null
    if (com.example.data.remote.StreamingAddons.hasRegisteredTransport(url.toString())) {
        val (mime, _) = policy?.let { com.example.data.remote.StreamingAddons.publicReceiverFormat(url.toString(), it) }
            ?: return null
        return receiverMediaItem(item, url.toString(), mime)
    }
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
    return receiverMediaItem(item, address.toString(), mime)
}

private fun receiverMediaItem(item: MediaItem, address: String, mime: String): MediaItem =
    MediaItem.Builder().setMediaId(item.mediaId).setUri(address).setMimeType(mime)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(item.mediaMetadata.title).setArtist(item.mediaMetadata.artist)
            .setAlbumTitle(item.mediaMetadata.albumTitle).setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setIsPlayable(true).setIsBrowsable(false).build()).build()

private const val CAST_OCCURRENCE = "wavtapeOccurrence"

private val MediaItem.castOccurrence: String? get() = mediaMetadata.extras?.getString(CAST_OCCURRENCE)

private fun MediaItem.withCastOccurrence(occurrence: String): MediaItem = buildUpon().setMediaMetadata(
    mediaMetadata.buildUpon().setExtras(android.os.Bundle().apply { putString(CAST_OCCURRENCE, occurrence) }).build()
).build()

internal data class ReconciledCastOrder(val queue: List<String>, val playback: List<String>, val selected: Int)

/** Replace only the projected segment. Remote edits never drop the rest of a mixed queue. */
internal fun reconcileCastOrder(queue: List<String>, playback: List<String>, projected: List<String>,
    received: List<String>, selected: Int, shuffle: Boolean): ReconciledCastOrder? {
    if (projected.isEmpty() || received.isEmpty() || selected !in received.indices || received.distinct().size != received.size) return null
    val start = playback.indexOf(projected.first())
    if (start < 0 || playback.subList(start, minOf(start + projected.size, playback.size)) != projected) return null
    val unaffected = playback.take(start) + playback.drop(start + projected.size)
    if (received.any(unaffected.toHashSet()::contains)) return null
    val traversal = playback.take(start) + received + playback.drop(start + projected.size)
    val retained = traversal.toHashSet()
    val natural = if (shuffle) queue.filter(retained::contains) + received.filterNot(queue.toHashSet()::contains) else traversal
    val index = natural.indexOf(received[selected])
    return ReconciledCastOrder(natural, traversal, index).takeIf { index >= 0 }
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
    private val resolve: suspend (MediaItem) -> MediaItem,
    private val beforeHandoff: () -> Unit
) : AutoCloseable {
    private var preloadItem: MediaItem? = null
    private val remote = CastPlayer(sdk, object : MediaItemConverter {
        private val converter = DefaultMediaItemConverter()
        override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
            val item = converter.toMediaQueueItem(mediaItem)
            val custom = item.customData ?: org.json.JSONObject()
            mediaItem.castOccurrence?.let { custom.put(CAST_OCCURRENCE, it) }
            return MediaQueueItem.Builder(item).setCustomData(custom).apply {
                if (mediaItem === preloadItem) setAutoplay(false)
            }.build()
        }
        override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem {
            val item = converter.toMediaItem(mediaQueueItem)
            return mediaQueueItem.customData?.optString(CAST_OCCURRENCE)?.takeIf(String::isNotEmpty)
                ?.let(item::withCastOccurrence) ?: item
        }
    })
    private var pausedForHandoff = false
    private var handoffSelection: MediaItem? = null
    private var job: Job? = null
    private var ticker: Job? = null
    private var saved: PlaybackSessionStore.Snapshot? = null
    private data class Binding(val original: MediaItem, val receiver: MediaItem?, val source: String,
        val authorizedTransport: MediaItem = original)
    private val bindings = mutableMapOf<String, Binding>()
    private var natural = emptyList<String>()
    private var traversal = emptyList<String>()
    private var projected = emptyList<String>()
    private var positions = emptyMap<String, Int>()
    private var lan: CastLanMedia? = null

    fun addedItems(items: List<MediaItem>): List<MediaItem>? {
        if (items.size > 250 || bindings.size + items.size > 10_250) return null
        val prepared = items.map { item -> preparePublic(item, policy()) ?: return null }
        return prepared.map { binding ->
            val occurrence = java.util.UUID.randomUUID().toString()
            bindings[occurrence] = binding
            requireNotNull(binding.receiver).withCastOccurrence(occurrence)
        }
    }

    private fun preparePublic(item: MediaItem, policy: PlaybackSourcePolicy, transport: MediaItem = item): Binding? =
        transport.takeIf { it.mediaId == item.mediaId }?.let { publicCastItem(it, policy) }?.let { target ->
            val address = target.localConfiguration?.uri.toString()
            val source = com.example.data.remote.StreamingAddons.publicReceiverFormat(address, policy)?.second
                ?: if (com.example.data.remote.ArchiveFileKey.fromUrl(address) != null) "Internet Archive" else "JioSaavn"
            Binding(item, target, source, transport)
        }
    private var localRepeat = Player.REPEAT_MODE_OFF
    private var localShuffled = false
    private var heldPlaying = false
    private var returning: Job? = null
    private var transferEpoch = 0L
    private val returnAction: () -> Unit = ::requestReturnToPhone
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
        WavTapeConnect.returnToPhone = returnAction
        remote.addListener(listener)
        remote.setSessionAvailabilityListener(object : SessionAvailabilityListener {
            override fun onCastSessionAvailable() = connect()
            override fun onCastSessionUnavailable() = returnToLocal()
        })
        if (remote.isCastSessionAvailable) connect()
    }

    private fun connect() {
        if (closed || active || job?.isActive == true) return
        ++transferEpoch
        val device = sdk.sessionManager.currentCastSession?.castDevice
        val deviceName = device?.friendlyName ?: "Cast device"
        val localGrant = WavTapeConnect.consumeLocalMediaGrant(device?.deviceId)
        WavTapeConnect.state.value = ConnectState(deviceName, "Connecting…", transferring = true)
        job = scope.launch {
            try {
                val timeline = local.currentTimeline
                val selected = local.currentMediaItem ?: return@launch disconnect("Play a compatible track first")
                val items = PlaybackSessionStore.validatedTimelineItems(timeline)
                ensureActive()
                if (local.currentTimeline !== timeline || local.currentMediaItem !== selected)
                    return@launch disconnect("The local queue changed during connection")
                if (items.isNullOrEmpty()) return@launch disconnect("This queue can't be transferred")
                localShuffled = local.shuffleModeEnabled
                val selectedIndex = local.currentMediaItemIndex
                val initialPolicy = policy()
                val (order, candidates) = withContext(com.example.performance.AppDispatchers.CpuBounded) {
                    val order = if (localShuffled) PlaybackSessionStore.captureShuffleOrder(timeline) else emptyList()
                    val indices = order.ifEmpty { items.indices.toList() }
                    val selectedPosition = indices.indexOf(selectedIndex)
                    val candidates = if (selectedPosition < 0) emptyList() else indices.subList(
                        (selectedPosition - 125).coerceAtLeast(0), (selectedPosition + 250).coerceAtMost(indices.size))
                    order to candidates
                }
                val prepared = withContext(com.example.performance.AppDispatchers.CpuBounded) {
                    candidates.mapNotNull { index ->
                        preparePublic(items[index], initialPolicy)?.let { index to it }
                    }.toMap().toMutableMap()
                }
                val selectedUri = items[selectedIndex].localConfiguration?.uri
                if (selectedIndex !in prepared && selectedUri?.scheme !in setOf("file", "content", "wavtape-local", "xtreme-offline") &&
                    !com.example.data.model.isLocalRecording(selected.mediaId)) {
                    try {
                        withTimeoutOrNull(3_500L) { resolve(items[selectedIndex]) }?.let { transport ->
                            preparePublic(items[selectedIndex], initialPolicy, transport)?.let { prepared[selectedIndex] = it }
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { }
                }
                if (localGrant) {
                    var attemptedEndpoint = false
                    suspend fun load(index: Int) {
                        if (index in prepared) return
                        val media = try { prepareCastMedia(context, items[index]) }
                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (_: Exception) { null } ?: return
                        if (!attemptedEndpoint) {
                            attemptedEndpoint = true
                            lan = device?.inetAddress?.let { peer ->
                                runCatching { localCastEndpoint(context, peer) }.getOrNull()
                            }
                        }
                        val url = lan?.publish(media) ?: return
                        prepared[index] = Binding(items[index], receiverMediaItem(items[index], url, media.mime), media.source)
                    }
                    withTimeoutOrNull(3_500L) { load(selectedIndex) }
                    withTimeoutOrNull(2_000L) {
                        val position = candidates.indexOf(selectedIndex)
                        if (position >= 0) for (index in candidates.drop(position + 1).take(30)) {
                            load(index)
                            if (index !in prepared) break
                        }
                    }
                }
                ensureActive()
                if (local.currentTimeline !== timeline || local.currentMediaItem !== selected || local.currentMediaItemIndex != selectedIndex ||
                    local.shuffleModeEnabled != localShuffled || policy().key != initialPolicy.key)
                    return@launch disconnect("The local queue changed during connection")
                val indices = order.ifEmpty { items.indices.toList() }
                val window = castQueueWindow(indices, selectedIndex, prepared.keys)
                    ?: return@launch disconnect("This recording needs a source the receiver can access")
                val ids = withContext(com.example.performance.AppDispatchers.CpuBounded) {
                    // One transfer nonce, distinct occurrence IDs even when the catalogue or entry ID repeats.
                    val nonce = java.util.UUID.randomUUID().toString()
                    items.indices.map { "$nonce-$it" }
                }
                if (local.currentTimeline !== timeline || local.currentMediaItem !== selected ||
                    local.currentMediaItemIndex != selectedIndex || local.shuffleModeEnabled != localShuffled ||
                    policy().key != initialPolicy.key) return@launch disconnect("The local queue changed during connection")
                natural = ids
                positions = ids.withIndex().associate { (index, id) -> id to index }
                traversal = indices.map(ids::get)
                projected = window.indices.map(ids::get)
                items.forEachIndexed { i, item -> bindings[ids[i]] = prepared[i] ?: Binding(item, null, "") }
                val castItems = window.indices.map { i -> requireNotNull(prepared.getValue(i).receiver).withCastOccurrence(ids[i]) }
                val index = window.start
                localRepeat = local.repeatMode
                preloadItem = castItems[index]
                remote.pause()
                try { remote.setMediaItems(castItems, index, local.currentPosition.coerceAtLeast(0)) }
                finally { preloadItem = null }
                remote.repeatMode = if (projected.size == items.size || localRepeat == Player.REPEAT_MODE_ONE)
                    localRepeat else Player.REPEAT_MODE_OFF
                remote.prepare()
                val ready = withTimeoutOrNull(10_000L) {
                    while (remote.isCastSessionAvailable && remote.playerError == null && local.currentTimeline === timeline) {
                        if (remote.playbackState == Player.STATE_READY && remote.currentMediaItem?.castOccurrence == ids[selectedIndex]) {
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
                saved = PlaybackSessionStore.Snapshot(items, selectedIndex, position, localShuffled, localRepeat, order)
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
                if (!active) return@launch
                ticker = scope.launch { while (active) { delay(5_000L); capture() } }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { disconnect("Cast could not prepare the queue") }
        }
    }

    private fun capture() {
        if (returning?.isActive == true) return
        val index = remote.currentMediaItemIndex
        if (remote.mediaItemCount == 0) {
            disconnect("Receiver queue is unavailable")
            return
        }
        if (index !in 0 until remote.mediaItemCount) return
        val remoteItems = List(remote.mediaItemCount) { remote.getMediaItemAt(it) }
        val received = remoteItems.mapNotNull { item ->
            item.castOccurrence?.takeIf { occurrence ->
                val expected = bindings[occurrence]?.receiver
                expected != null && expected.mediaId == item.mediaId && expected.localConfiguration?.uri == item.localConfiguration?.uri
            }
        }
        val unchanged = received == projected && received.size == remoteItems.size
        val merged = when {
            unchanged -> positions[received[index]]?.let { ReconciledCastOrder(natural, traversal, it) }
            received.size == remoteItems.size -> reconcileCastOrder(natural, traversal, projected, received, index, localShuffled)
            else -> null
        }
        if (merged == null) {
            disconnect("The receiver changed the queue outside this session")
            return
        }
        val binding = bindings.getValue(received[index])
        val allowed = if (binding.source in setOf("Local file", "Offline download")) lan?.active == true
            else publicCastItem(binding.authorizedTransport, policy()) != null
        if (!allowed) {
            disconnect("This source is no longer available to the receiver")
            return
        }
        lan?.renew()
        natural = merged.queue
        traversal = merged.playback
        projected = received
        heldPlaying = remote.playWhenReady
        val partial = projected.size < natural.size
        if (!unchanged) positions = natural.withIndex().associate { (position, id) -> id to position }
        val items = saved?.items?.takeIf { unchanged } ?: natural.map { bindings.getValue(it).original }
        val shuffleOrder = if (!localShuffled) emptyList()
            else saved?.shuffleOrder?.takeIf { unchanged } ?: traversal.map(positions::getValue)
        saved = PlaybackSessionStore.Snapshot(items, merged.selected, remote.currentPosition.coerceAtLeast(0),
            localShuffled, if (partial) localRepeat else remote.repeatMode, shuffleOrder)
        if (partial && remote.playbackState == Player.STATE_ENDED) {
            val next = traversal.getOrNull(traversal.indexOf(received[index]) + 1)
                ?: traversal.firstOrNull().takeIf { localRepeat == Player.REPEAT_MODE_ALL }
            if (next != null && heldPlaying) {
                saved = saved?.copy(index = positions.getValue(next), positionMs = 0)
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
            "audio/ogg" -> "Ogg"
            "audio/webm" -> "WebM audio"
            androidx.media3.common.MimeTypes.APPLICATION_MPD -> "DASH"
            androidx.media3.common.MimeTypes.APPLICATION_M3U8 -> "HLS"
            else -> ""
        }
        val reportedSource = binding.source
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

    private fun requestReturnToPhone() {
        if (!active) { disconnect("Cast disconnected"); return }
        if (returning?.isActive == true) return
        capture()
        if (!active) return
        val client = sdk.sessionManager.currentCastSession?.remoteMediaClient
        if (client == null) { disconnect("Cast disconnected"); return }
        val owner = transferEpoch
        returning = scope.launch {
            val result = kotlinx.coroutines.CompletableDeferred<Boolean>()
            try { client.stop().setResultCallback { result.complete(it.status.isSuccess) } }
            catch (_: RuntimeException) { result.complete(false) }
            val stopped = withTimeoutOrNull(3_000L) { result.await() } == true
            if (owner == transferEpoch && active) disconnect("Cast disconnected", receiverEnded = stopped)
        }
    }

    private fun disconnect(status: String, receiverEnded: Boolean = false) {
        returnToLocal(receiverEnded)
        WavTapeConnect.state.value = ConnectState(status = status)
        WavTapeConnect.endCastSession()
    }

    private fun returnToLocal(receiverEnded: Boolean = false) {
        val wasConnected = active || WavTapeConnect.state.value.transferring
        ++transferEpoch
        returning?.cancel()
        returning = null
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
        natural = emptyList()
        traversal = emptyList()
        projected = emptyList()
        positions = emptyMap()
        bindings.clear()
        lan?.close()
        lan = null
        if (wasConnected) WavTapeConnect.state.value = ConnectState()
    }

    override fun close() {
        closed = true
        if (WavTapeConnect.returnToPhone === returnAction) WavTapeConnect.returnToPhone = null
        returnToLocal()
        remote.removeListener(listener)
        remote.setSessionAvailabilityListener(null)
        remote.release()
    }
}
