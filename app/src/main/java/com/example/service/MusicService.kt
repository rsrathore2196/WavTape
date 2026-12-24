package com.example.service

import com.example.playback.isAudioPipelineFailure
import com.example.playback.isUnreadableLocalFile
import com.example.playback.LocalFileSkipGuard
import com.example.playback.canRetryAudioOutput
import com.example.playback.restartAudioOutput
import com.example.playback.PlaybackRecoveryGuard
import com.example.playback.BitPerfectAudioSink
import com.example.playback.dsd.DsdAudioSink
import com.example.playback.dsd.DsdExtractorsFactory
import com.example.playback.keepResolvedSource
import com.example.playback.PlaybackDiagnostics
import com.example.playback.PlaybackDiagnostics.StartupStage
import com.example.playback.PlaybackMode
import com.example.playback.FastStartUpgrade
import com.example.playback.canSwitchStartupStream
import com.example.playback.canLookUpFastStartQuality
import com.example.playback.prepareFastStartReplacement
import com.example.playback.FastStartBuffer
import com.example.playback.playbackMode
import com.example.playback.putPlaybackMode

import com.example.performance.AppDispatchers

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.common.Format
import androidx.media3.exoplayer.DecoderReuseEvaluation
import com.example.MainActivity
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.example.XtremeMusicApp
import com.example.data.model.MusicTrack
import com.example.data.local.TrackEntity
import com.example.data.repository.CatalogNames
import com.example.data.remote.YouTubeAudioStreamService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

@androidx.annotation.OptIn(UnstableApi::class)
class MusicService : MediaLibraryService() {
    private var spatialRequested = false

    private var mediaLibrarySession: MediaLibrarySession? = null
    private var exoPlayer: ExoPlayer? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var checkpointJob: Job? = null
    private var queueGeneration = 0L
    private data class LibrarySelection(val item: MediaItem, val fromApp: Boolean)
    private var sabrRecoveryTrackId: String? = null
    private val sourceRecoveryGuard = PlaybackRecoveryGuard()
    private val outputRecoveryGuard = PlaybackRecoveryGuard()
    private var outputRecoveryJob: Job? = null
    private var sourceRecoveryJob: Job? = null
    private var losslessDiscoveryJob: Job? = null
    private var losslessDiscoveryKey: String? = null
    private val fastStartUpgrade = FastStartUpgrade()
    private var archiveSelectionVersion: Long? = null
    private var jioFallback: JioSaavnPlaybackFallback? = null
    private val networkQuality by lazy { com.example.playback.NetworkQualityMonitor.getInstance(this) }
    private var networkQueueJob: Job? = null
    private var applyingNetworkPolicy = false
    private var policyRevision = 0L
    private var currentOccurrenceKey: String? = null
    private var headlessPolicyOwner: String? = null
    private var headlessTransition: Pair<String, Long>? = null
    private var volumeObserver: android.database.ContentObserver? = null
    private var volumeJob: Job? = null
    private var crossfade: com.example.playback.CrossfadeController? = null
    private var castTransfer: com.example.playback.CastPlaybackTransfer? = null
    private var nextAudioPrefetcher: NextAudioPrefetcher? = null
    private val outputPrecision = java.util.concurrent.atomic.AtomicReference(com.example.playback.OutputPrecision.PCM_16)
    private val bitPerfect = java.util.concurrent.atomic.AtomicBoolean(false)
    private var verifiedSignalUri: Uri? = null
    private var verifiedSignalId: String? = null
    private var verifiedSignalFormat: Format? = null
    private var verifiedSignalBitrate = 0
    private var verifiedDecoderId: String? = null
    private var verifiedDecoderUri: Uri? = null
    private var verifiedDecoderName: String? = null
    private var audioStartupTrace = 0L
    private val app: XtremeMusicApp get() = application as XtremeMusicApp

    /** Event evidence only; Media3 getters stay on the application's Looper. */
    private fun recordQueueState(event: String, error: Throwable? = null) {
        val player = exoPlayer ?: return
        val item = player.currentMediaItem ?: return
        val uri = item.localConfiguration?.uri
        val audio = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }.take(4).flatMap { group ->
            (0 until group.length).filter(group::isTrackSelected).take(4).map { index ->
                val format = group.getTrackFormat(index)
                "${format.sampleMimeType}/${format.sampleRate}/${format.channelCount}"
            }
        }
        PlaybackDiagnostics.queueState(item.mediaId, PlaybackDiagnostics.QueueSnapshot(event, player.playbackState,
            player.playWhenReady, player.playbackSuppressionReason, player.currentTimeline.windowCount,
            player.currentMediaItemIndex, player.currentPosition, player.bufferedPosition,
            uri?.buildUpon()?.clearQuery()?.fragment(null)?.build()?.toString().orEmpty(), audio,
            error?.let { "${it.javaClass.simpleName}: ${it.message.orEmpty().take(160)}" }.orEmpty()))
    }

    private fun applyAudioCeiling(selector: DefaultTrackSelector, player: Player) {
        val item = player.currentMediaItem
        val youtube = item?.let { YouTubeAudioStreamService.isYouTubeAudio(it.mediaId, it.localConfiguration?.uri.toString()) } == true
        val lossless = item?.mediaMetadata?.extras?.getBoolean("isLossless") == true
        selector.parameters = selector.buildUponParameters()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, youtube)
            .setPreferredAudioMimeTypes(*(if (lossless) arrayOf(MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_ALAC, MimeTypes.AUDIO_RAW) else emptyArray()))
            .setMaxAudioBitrate(minOf(networkQuality.currentMaxBitrateBps, if (youtube) 320_000 else Int.MAX_VALUE))
            .setExceedAudioConstraintsIfNecessary(true).build()
    }

    /** Reconfigure only a small upcoming window. Never touch the current MediaItem. */
    private fun scheduleUpcomingCeilings() {
        if (applyingNetworkPolicy) return
        networkQueueJob?.cancel()
        networkQueueJob = serviceScope.launch {
            yield() // Coalesce a burst of queue/metadata callbacks.
            val player = exoPlayer ?: return@launch
            val policy = networkQuality.sourcePolicy.value
            val ceiling = policy.ceiling.maxBitrateBps
            var changed = false
            val start = (player.currentMediaItemIndex + 1).coerceAtLeast(0)
            for (index in start until minOf(player.mediaItemCount, start + 3)) {
                if (index >= player.mediaItemCount) break
                if (index <= player.currentMediaItemIndex) continue
                val before = player.getMediaItemAt(index)
                val after = NetworkAudioQualityPolicy.constrain(before, ceiling)
                // Media3's lazy next-period preparation is the sole provider
                // resolver. Only apply cheap ceilings here; replacing its in-flight
                // MediaItem would release and restart the preparing source.
                if (after === before) continue
                ensureActive()
                // Navigation/advance or another policy update always wins over this result.
                if (policy.key != networkQuality.sourcePolicy.value.key || index <= player.currentMediaItemIndex ||
                    index >= player.mediaItemCount) continue
                val current = player.getMediaItemAt(index)
                if (current.mediaId != before.mediaId || current.localConfiguration?.uri != before.localConfiguration?.uri) continue
                applyingNetworkPolicy = true
                try { player.replaceMediaItem(index, after); changed = true }
                finally { applyingNetworkPolicy = false }
            }
            if (changed) checkpoint()
        }
    }

    /** Used by lazy Media3 sources for shuffle, restored queues and external controllers. */
    private suspend fun resolveQueuedSource(item: MediaItem): MediaItem {
        if (com.example.data.model.isLocalRecording(item.mediaId)) {
            val local = com.example.data.local.LocalMusicCatalog.get(this).resolve(item.localRecordingTrack())
            return withLocalRecording(item, local ?: throw LocalRecordingUnavailable())
        }
        val metadata = item.mediaMetadata
        val previous = metadata.extras
        val selected = MusicTrack(item.mediaId, metadata.title?.toString().orEmpty(),
            metadata.artist?.toString().orEmpty(), metadata.albumTitle?.toString().orEmpty(),
            previous?.getLong("duration", 0L) ?: 0L, metadata.artworkUri?.toString().orEmpty(),
            item.localConfiguration?.uri?.toString().orEmpty(),
            bitrateKbps = previous?.getInt("bitrate", 0) ?: 0, source = previous?.getString("media_source").orEmpty(),
            isrc = previous?.getString("isrc").orEmpty(),
            originalProviderTitle = previous?.getString("originalProviderTitle").orEmpty(),
            primaryArtists = previous?.getStringArrayList("primaryArtists")?.toList().orEmpty(),
            artistCredits = com.example.data.repository.CanonicalArtistIdentity.decodeTrackCredits(
                previous?.getString("artistCredits"),
                item.mediaId
            ),
            recommendationOnly = previous?.getBoolean("recommendation_only") == true)
        repeat(3) {
            val policy = networkQuality.sourcePolicySnapshot()
            val origin = com.example.playback.SourceTransitionOrigin.read(item, selected)
            val returnToYouTube = policy.shouldReturnToYouTube(selected, origin?.sourceId)
            // An automatic upgrade's bookmark tracks its prior transport. Only a
            // manual bookmark can pin that provider when resolving a fresh start.
            val restoring = !policy.enhancer && (origin?.automaticFastStart == false || returnToYouTube)
            val start = app.repository.resolvePlaybackStart(if (restoring && !returnToYouTube) origin!!.track else selected,
                preferredSourceId = if (returnToYouTube) policy.sourceId(com.example.playback.PlaybackSourceKind.YOUTUBE) else origin?.sourceId.takeIf { restoring },
                playbackMode = item.playbackMode.takeIf { previous?.getBoolean("restored_queue_item") == true })
            val resolved = start.track
            currentCoroutineContext().ensureActive()
            if (policy.key != networkQuality.sourcePolicySnapshot().key) return@repeat
            val address = Uri.parse(YouTubeAudioStreamService.playbackUri(resolved.id, resolved.audioUrl))
            val extras = Bundle(previous ?: Bundle()).apply {
                ACTUAL_AUDIO_KEYS.forEach(::remove)
                putPlaybackMode(start.mode)
                com.example.playback.SourceTransitionOrigin.write(this, origin.takeIf { policy.enhancer })
                val host = address.host.orEmpty()
                putLong("jio_start_deadline", if (host == "saavncdn.com" || host.endsWith(".saavncdn.com"))
                    android.os.SystemClock.elapsedRealtime() + 6_000L else 0L)
                remove("jio_youtube_fallback"); remove("source_transition_pending"); remove("lossless_upgrade_pending")
                putInt("bitrate", resolved.bitrateKbps); putString("qualityBadge", resolved.qualityBadge)
                putString("media_source", resolved.source); putBoolean("isLossless", resolved.isLossless)
                putBoolean("audio_actual", false)
                putString("source_policy_key", policy.key)
                putString("audio_policy_tier", policy.ceiling.audioQuality.name)
                putLong("audio_policy_checked_at", System.currentTimeMillis())
            }
            return item.buildUpon().setUri(address).setCustomCacheKey(null)
                .setMimeType(com.example.data.remote.StreamingAddons.mime(resolved.audioUrl))
                .setRequestMetadata(item.requestMetadata.buildUpon().setMediaUri(address).build())
                .setMediaMetadata(metadata.buildUpon().setExtras(extras).build()).build()
        }
        throw java.io.IOException("Streaming quality changed while resolving the queue")
    }

    /** Confirm the chosen representation, not a codec inferred from its provider. */
    private fun resolvedFormatMatches(track: MusicTrack, format: Format): Boolean {
        if (track.isLossless) return com.example.playback.LosslessStreamPrebuffer.audioInfo(format,
            allowDrm = com.example.data.remote.StreamingAddons.hasLicensedDrm(track.audioUrl)) != null
        val codec = YouTubeAudioStreamService.displayCodec(format.sampleMimeType, format.codecs)
        if (com.example.data.remote.StreamingAddons.hasRegisteredTransport(track.audioUrl))
            return if (com.example.playback.StreamQualityBadge.from(format).lossless)
                com.example.playback.LosslessStreamPrebuffer.audioInfo(format) != null
            else format.sampleMimeType?.startsWith("audio/") == true && codec.isNotBlank()
        if (!YouTubeAudioStreamService.isYouTubeAudio(track.id, track.audioUrl)) return codec == "AAC"
        return if (track.qualityBadge.contains("Opus", true)) codec == "Opus"
            else codec in setOf("AAC", "Opus", "Vorbis")
    }

    private val connectionScrobbler by lazy { com.example.connections.LastFmScrobbler(this) }
    private val youtubeHistorySync = lazy { com.example.connections.YouTubeHistorySync(this) }
    private val listeningClock = com.example.data.local.ListeningClock(
        emit = { snapshot ->
            com.example.data.repository.ListeningStatsRepository.get(this).record(snapshot)
            if (!com.example.data.model.isLocalTrackIdOrSource(snapshot.track.id, snapshot.track.source)) {
                connectionScrobbler.accept(snapshot)
                if (youtubeHistorySync.isInitialized()) youtubeHistorySync.value.accept(snapshot)
            }
        },
        onOccurrence = { track, occurrence ->
            val tracked = track?.takeUnless { com.example.data.model.isLocalTrackIdOrSource(it.id, it.source) }
            com.example.data.local.ListeningSessions.publish(tracked, occurrence)
            if (youtubeHistorySync.isInitialized() || tracked != null &&
                com.example.connections.ConnectionStore.get(this).state.value.activeYouTube?.historySyncEnabled == true)
                youtubeHistorySync.value.onOccurrence(tracked, occurrence)
        })
    private var listeningPosition = 0L
    private var listeningSpeed = 1f
    private var listeningTrackId: String? = null
    private var listeningIndex = C.INDEX_UNSET
    private var listeningRestart = false
    private var listeningBeforeDiscontinuity: Player.PositionInfo? = null
    private fun sampleListening(newOccurrence: Boolean = false, before: Player.PositionInfo? = null) {
        val player = exoPlayer ?: return
        val track = player.currentMediaItem?.let { currentPolicyTrack(player, it) }
            ?.takeUnless { com.example.data.model.isLocalTrackIdOrSource(it.id, it.source) }
        val position = player.currentPosition
        val changed = track?.id != listeningTrackId || newOccurrence
        val advanced = if (before != null && before.mediaItem?.mediaId == listeningTrackId)
            (before.positionMs - listeningPosition).coerceAtLeast(0L)
            else if (!changed) (position - listeningPosition).coerceAtLeast(0L) else null
        val advancingLimit = advanced?.let { kotlin.math.ceil(it.toDouble() / listeningSpeed).toLong() } ?: Long.MAX_VALUE
        listeningClock.update(track, player.isPlaying, android.os.SystemClock.elapsedRealtime(),
            System.currentTimeMillis(), newOccurrence = newOccurrence,
            advancing = advanced == null || advanced > 0L, advancingLimitMs = advancingLimit)
        listeningPosition = position
        listeningSpeed = player.playbackParameters.speed.takeIf { it.isFinite() && it > 0f } ?: 1f
        listeningTrackId = track?.id
        listeningIndex = player.currentMediaItemIndex
    }

    private fun checkpoint(sampleListeningTime: Boolean = true) {
        if (castTransfer?.active == true || com.example.jam.JamMediaSessionGate.hasTakenOverPlayback) return
        if (sampleListeningTime) sampleListening()
        val player = exoPlayer ?: return
        if (player.mediaItemCount == 0) return
        // Immutable timeline capture is O(1). Building/validating its item list is
        // cached by timeline identity on the persistence CPU lane, never in callbacks.
        PlaybackSessionStore.checkpoint(this, player.currentTimeline,
            player.currentMediaItemIndex.coerceIn(0, player.mediaItemCount - 1), player.currentPosition.coerceAtLeast(0L),
            player.shuffleModeEnabled, player.repeatMode)
    }

    private suspend fun currentQueueForResumption(): MediaSession.MediaItemsWithStartPosition? {
        repeat(3) {
            val player = mediaLibrarySession?.player ?: exoPlayer ?: return null
            val generation = queueGeneration
            val timeline = player.currentTimeline
            if (timeline.isEmpty) return null
            val items = PlaybackSessionStore.validatedTimelineItems(timeline)
            currentCoroutineContext().ensureActive()
            if ((mediaLibrarySession?.player ?: exoPlayer) !== player || generation != queueGeneration || timeline !== player.currentTimeline) return@repeat
            if (items == null) return null
            return MediaSession.MediaItemsWithStartPosition(items,
                player.currentMediaItemIndex.coerceIn(items.indices), player.currentPosition)
        }
        throw IllegalStateException("Playback queue changed while restoring the session")
    }

    /** MediaMetadata.equals compares only whether extras exist, not their values.
     * Session extras reliably notify connected controllers when actual decoder data changes. */
    private fun publishAudioProperties(item: MediaItem, audio: Bundle) {
        val session = mediaLibrarySession ?: return
        session.setSessionExtras(Bundle(session.sessionExtras).apply {
            // Do not publish upstream addresses or copy private MediaItem extras.
            putBundle("active_audio", Bundle(audio).apply {
                (keySet() - ACTUAL_AUDIO_KEYS).forEach(::remove)
                putString("track_id", item.mediaId)
                putString("active_audio_id", com.example.playback.ActiveAudioAddress.publish(item.localConfiguration?.uri))
            })
        })
    }

    /** Reject old sources and read-ahead periods before touching this track's metadata. */
    private fun currentAudioEventItem(player: ExoPlayer,
        event: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime): MediaItem? {
        val item = player.currentMediaItem ?: return null
        val uri = item.localConfiguration?.uri ?: return null
        val timeline = player.currentTimeline
        if (event.timeline.isEmpty || event.windowIndex !in 0 until event.timeline.windowCount ||
            timeline.isEmpty || player.currentMediaItemIndex !in 0 until timeline.windowCount) return null
        val window = event.timeline.getWindow(event.windowIndex, androidx.media3.common.Timeline.Window())
        val currentWindow = timeline.getWindow(player.currentMediaItemIndex, androidx.media3.common.Timeline.Window())
        if (window.mediaItem.mediaId != item.mediaId || window.mediaItem.localConfiguration?.uri != uri ||
            window.uid != currentWindow.uid) return null
        event.mediaPeriodId?.let { period ->
            val index = timeline.getIndexOfPeriod(period.periodUid)
            if (index == C.INDEX_UNSET || index != player.currentPeriodIndex) return null
            val current = event.currentMediaPeriodId
            if (current != null && period.windowSequenceNumber != current.windowSequenceNumber) return null
        }
        return item
    }

    private fun markAudioStartup(item: MediaItem, stage: StartupStage) {
        PlaybackDiagnostics.markStartup(audioStartupTrace, stage, item.mediaId)
    }

    private fun audioInputQuality(item: MediaItem, format: Format): com.example.playback.StreamQualityBadge {
        val decoded = com.example.playback.StreamQualityBadge.from(format)
        if (decoded.bitrateKbps > 0 || decoded.codec.isBlank()) return decoded
        val uri = item.localConfiguration?.uri ?: return decoded
        val host = uri.host.orEmpty().lowercase(java.util.Locale.ROOT)
        // Containers may omit compressed bitrate. Only an exact resolved URL
        // and matching actual decoder codec can supply representation metadata;
        // never use catalog estimates, the quality ceiling or a prior source's rate.
        val declaredRate = when {
            uri.scheme == MusicCache.OFFLINE_SCHEME && uri.getQueryParameter("track") == item.mediaId &&
                uri.getQueryParameter("codec").equals(decoded.codec, true) -> uri.getQueryParameter("bitrate")?.toIntOrNull() ?: 0
            com.example.data.remote.StreamingAddons.hasRegisteredTransport(uri.toString()) ->
                com.example.data.remote.StreamingAddons.bitrateForStream(uri.toString(), decoded.codec)
            host == "archive.org" || host.endsWith(".archive.org") ->
                com.example.data.remote.InternetArchiveApiService.bitrateForStream(uri.toString(), decoded.codec)
            YouTubeAudioStreamService.isYouTubeAudio(item.mediaId, uri.toString()) ->
                YouTubeAudioStreamService.bitrateForPlaybackUri(uri, decoded.codec)
            decoded.codec == "AAC" && (host == "saavncdn.com" || host.endsWith(".saavncdn.com")) ->
                SAAVN_AUDIO_RATE.find(uri.path.orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: 0
            else -> 0
        }
        return if (declaredRate > 0) decoded.copy(bitrateKbps = declaredRate) else decoded
    }

    private fun actualAudioProperties(item: MediaItem, format: Format,
        quality: com.example.playback.StreamQualityBadge, source: String, invalidLossless: Boolean = false): Bundle =
        Bundle(item.mediaMetadata.extras ?: Bundle()).apply {
            fun positive(key: String, value: Int) { if (value > 0) putInt(key, value) else remove(key) }
            fun known(key: String, value: String?) { if (!value.isNullOrBlank()) putString(key, value) else remove(key) }
            positive("bitrate", quality.bitrateKbps)
            positive("sample_rate", quality.sampleRateHz)
            positive("bit_depth", if (quality.lossless && !invalidLossless) quality.bitDepth else 0)
            known("audio_codec", quality.codec)
            known("audio_codecs", format.codecs)
            known("audio_mime_type", format.sampleMimeType)
            putString("qualityBadge", quality.label)
            putString("media_source", source)
            if (quality.codec.isNotBlank() || invalidLossless) putBoolean("isLossless", quality.lossless && !invalidLossless)
            else remove("isLossless")
            putBoolean("audio_actual", true)
            if (invalidLossless) putBoolean("lossless_invalid", true) else remove("lossless_invalid")
        }

    @Suppress("DEPRECATION") // Fixed primitive/String extras; presence also distinguishes unknown from zero.
    private fun sameAudioProperties(before: Bundle?, after: Bundle): Boolean = before != null &&
        ACTUAL_AUDIO_KEYS.all { key -> before.containsKey(key) == after.containsKey(key) && before.get(key) == after.get(key) }

    private fun updateActualAudioProperties(player: ExoPlayer, item: MediaItem, audio: Bundle, replaceItem: Boolean = true) {
        val current = player.currentMediaItem ?: return
        if (current.mediaId != item.mediaId || current.localConfiguration?.uri != item.localConfiguration?.uri) return
        val published = mediaLibrarySession?.sessionExtras?.getBundle("active_audio")
        // Session extras are the controller-facing truth: MediaMetadata equality
        // ignores extras values, so comparing only the timeline item can repeat
        // identical replacements after seeks or repeated format callbacks.
        if (published?.getString("track_id") == item.mediaId &&
            com.example.playback.ActiveAudioAddress.matches(item.localConfiguration?.uri, published.getString("active_audio_id")) &&
            sameAudioProperties(published, audio)) return
        // A saved source owns a cache reader for the current period. Publish its
        // actual codec through session extras without recreating that period.
        val changed = replaceItem && current.localConfiguration?.uri?.scheme != com.example.downloads.OfflineDownloads.SCHEME &&
            !sameAudioProperties(current.mediaMetadata.extras, audio)
        if (changed) player.replaceMediaItem(player.currentMediaItemIndex, current.buildUpon()
            .setMediaMetadata(current.mediaMetadata.buildUpon().setExtras(audio).build()).build())
        publishAudioProperties(current, audio)
        if (changed) checkpoint()
    }

    private fun <T> future(block: suspend () -> T): ListenableFuture<T> {
        val result = SettableFuture.create<T>()
        val job = serviceScope.launch {
            try { result.set(block()) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { result.setException(e) }
        }
        // A stopped service can cancel the coroutine before its body starts.
        job.invokeOnCompletion { error -> if (error is CancellationException) result.cancel(false) }
        result.addListener({ if (result.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
        return result
    }

    private fun realTrack(track: MusicTrack): Boolean {
        if (com.example.data.model.isLocalRecording(track.id)) return true
        val host = Uri.parse(track.audioUrl).host.orEmpty().lowercase(java.util.Locale.ROOT)
        return host != "soundhelix.com" && !host.endsWith(".soundhelix.com") && track.id.isNotBlank() &&
            (track.audioUrl.isNotBlank() || track.id.startsWith("online_") ||
                (track.id.startsWith("yt_") && YouTubeAudioStreamService.isVideoId(track.id.removePrefix("yt_"))))
    }

    private fun paginate(items: List<MusicTrack>, index: Int, size: Int): List<MusicTrack> {
        if (index < 0 || size <= 0) return emptyList()
        val offset = index.toLong() * size
        if (offset >= items.size) return emptyList()
        return items.drop(offset.toInt()).take(size.coerceAtMost(100))
    }

    @OptIn(UnstableApi::class)
    private fun currentPolicyTrack(player: ExoPlayer, item: MediaItem): MusicTrack {
        val metadata = item.mediaMetadata
        val extras = metadata.extras
        return MusicTrack(item.mediaId, metadata.title?.toString().orEmpty(), metadata.artist?.toString().orEmpty(),
            metadata.albumTitle?.toString().orEmpty(), player.duration.takeIf { it > 0 } ?: extras?.getLong("duration", 0L) ?: 0L,
            metadata.artworkUri?.toString().orEmpty(), item.localConfiguration?.uri?.toString().orEmpty(),
            bitrateKbps = extras?.getInt("bitrate") ?: 0, qualityBadge = extras?.getString("qualityBadge").orEmpty(),
            source = extras?.getString("media_source").orEmpty(), isLossless = extras?.getBoolean("isLossless") == true,
            playlistEntryId = extras?.getLong("playlist_entry_id", 0L) ?: 0L,
            singers = extras?.getString("singers").orEmpty(), writer = extras?.getString("writer").orEmpty(),
            primaryArtists = extras?.getStringArrayList("primaryArtists")?.toList().orEmpty(), isrc = extras?.getString("isrc").orEmpty(),
            originalProviderTitle = extras?.getString("originalProviderTitle").orEmpty(),
            artistCredits = com.example.data.repository.CanonicalArtistIdentity.decodeTrackCredits(
                extras?.getString("artistCredits"),
                item.mediaId
            ))
    }

    /** Headless discovery hands its result to the same source replacement/recovery owner. */
    private fun scheduleHeadlessLossless(policy: com.example.playback.PlaybackSourcePolicy) {
        val player = exoPlayer ?: return
        val item = player.currentMediaItem ?: return
        val uri = item.localConfiguration?.uri ?: return
        if (SabrSessionRegistry.controllerHandlesRecovery?.invoke() == true || !player.isPlaying ||
            sourceRecoveryJob?.isActive == true || uri.scheme in setOf("file", "content", "xtreme-offline")) return
        val key = "${item.mediaId}:$uri:${policy.key}"
        val track = currentPolicyTrack(player, item)
        val revision = policyRevision
        when (item.playbackMode) {
            PlaybackMode.FAST_START -> {
                if (player.canSwitchStartupStream() && policy.canLookUpFastStartQuality(track.id) &&
                    fastStartUpgrade.claim(track.id, policy)) reconcileHeadlessPolicy(policy, automatic = true)
                return
            }
            PlaybackMode.BEST_QUALITY -> return
            null -> Unit
        }
        if (!policy.allowsArchive || policy.returnsToYouTube(item.mediaId) ||
            item.mediaMetadata.extras?.getBoolean("isLossless") == true ||
            losslessDiscoveryKey == key && losslessDiscoveryJob?.isActive == true) return
        losslessDiscoveryKey = key
        losslessDiscoveryJob?.cancel()
        losslessDiscoveryJob = serviceScope.launch {
            try {
                val candidate = com.example.performance.BackgroundWorkCoordinator.localDataPreparation {
                    app.repository.findLosslessUpgrade(track, automatic = true)
                }
                if (candidate == null || revision != policyRevision || networkQuality.sourcePolicy.value.key != policy.key ||
                    !player.isPlaying || sourceRecoveryJob?.isActive == true ||
                    player.currentMediaItem?.mediaId != item.mediaId || player.currentMediaItem?.localConfiguration?.uri != uri ||
                    SabrSessionRegistry.controllerHandlesRecovery?.invoke() == true) return@launch
                losslessDiscoveryJob = null
                losslessDiscoveryKey = null
                val replacement = candidate.copy(id = track.id)
                if (policy.allowsAutomaticReplacement(track, replacement))
                    reconcileHeadlessPolicy(policy, preparedSource = replacement, automatic = true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                com.example.playback.LosslessDiagnostics.record(track.id,
                    if (error is java.net.SocketTimeoutException) com.example.playback.LosslessDiagnostics.Reason.NETWORK_TIMEOUT
                    else com.example.playback.LosslessDiagnostics.Reason.METADATA_INCOMPLETE, "headless-discovery")
            } finally {
                if (losslessDiscoveryJob === kotlinx.coroutines.currentCoroutineContext()[Job]) {
                    losslessDiscoveryJob = null
                    losslessDiscoveryKey = null
                }
            }
        }
    }

    @OptIn(UnstableApi::class)
    /** One transition owner: the connected controller, or this foreground session when headless. */
    private fun reconcileHeadlessPolicy(policy: com.example.playback.PlaybackSourcePolicy, failedUrl: String? = null,
        preparedSource: MusicTrack? = null, automatic: Boolean = false) {
        if (!policy.ready) return
        val preparing = exoPlayer
        if (preparedSource == null && failedUrl == null && preparing != null &&
            NetworkAudioQualityPolicy.awaitingResolution(preparing.currentMediaItem, policy, preparing.playbackState)) return
        losslessDiscoveryJob?.cancel()
        losslessDiscoveryJob = null
        losslessDiscoveryKey = null
        if (SabrSessionRegistry.controllerHandlesRecovery?.invoke() == true) {
            sourceRecoveryJob?.cancel()
            headlessPolicyOwner = null
            ++policyRevision
            return
        }
        val player = exoPlayer ?: return
        val item = player.currentMediaItem ?: return
        val uri = item.localConfiguration?.uri ?: return
        val owner = "${item.mediaId}:$uri:${policy.key}:$failedUrl"
        if (preparedSource == null && !automatic && headlessPolicyOwner == owner) return
        sourceRecoveryJob?.cancel()
        val revision = ++policyRevision
        headlessTransition = null
        headlessPolicyOwner = owner
        if (uri.scheme in setOf("file", "content", "xtreme-offline")) return
        val metadata = item.mediaMetadata
        val extras = metadata.extras
        val track = currentPolicyTrack(player, item)
        val checkedPolicy = extras?.getString("source_policy_key") == policy.key
        val onlyAtmosChanged = policy.onlyAtmosChanged(extras?.getString("source_policy_key"))
        if (preparedSource == null && !automatic && failedUrl == null && checkedPolicy && policy.acceptsRemoteTrack(track)) {
            scheduleHeadlessLossless(policy)
            return
        }
        val savedOrigin = com.example.playback.SourceTransitionOrigin.read(item, track)
        val manualUpgrade = policy.enhancer && failedUrl == null &&
            (policy.requestTrackId.isBlank() || policy.requestTrackId == track.id)
        val origin = savedOrigin ?: if (manualUpgrade) com.example.playback.SourceTransitionOrigin.capture(track, policy) else null
        val returnToYouTube = policy.shouldReturnToYouTube(track, origin?.sourceId)
        val restoring = !policy.enhancer && (returnToYouTube ||
            item.playbackMode != PlaybackMode.FAST_START && !onlyAtmosChanged && origin?.automaticFastStart == false)
        val automaticFastStart = automatic && preparedSource == null && item.playbackMode == PlaybackMode.FAST_START
        val fastSwitch = item.playbackMode == PlaybackMode.FAST_START && !restoring && !returnToYouTube &&
            failedUrl == null && (automaticFastStart || manualUpgrade)
        val sameSource = if (onlyAtmosChanged && !returnToYouTube)
            com.example.playback.SourceTransitionOrigin.sourceId(track.id, uri, policy)
                ?.takeIf { id -> policy.playbackSources.any { it.id == id } } else null
        if (restoring && !returnToYouTube && origin?.track?.audioUrl == uri.toString() && policy.acceptsRemoteTrack(track)) {
            val unchanged = Bundle(extras ?: Bundle()).apply {
                putString("source_policy_key", policy.key)
                com.example.playback.SourceTransitionOrigin.write(this, null)
            }
            player.replaceMediaItem(player.currentMediaItemIndex, item.buildUpon().setMediaMetadata(
                metadata.buildUpon().setExtras(unchanged).build()).build())
            com.example.playback.AudioSignalPath.sourceBookmark(track.id, uri.toString(), null)
            return
        }
        fun owns(expected: Uri = uri) = revision == policyRevision && networkQuality.sourcePolicy.value.key == policy.key &&
            player.currentMediaItem?.mediaId == item.mediaId && player.currentMediaItem?.localConfiguration?.uri == expected &&
            SabrSessionRegistry.controllerHandlesRecovery?.invoke() != true
        fun ownsFastStart() = owns() && player.canSwitchStartupStream(automaticFastStart)
        sourceRecoveryJob = serviceScope.launch {
            var fastStartInstalled = false
            com.example.playback.AudioSignalPath.sourceRequest(track.id, true, "service:$revision",
                upgrading = !restoring && (fastSwitch || manualUpgrade || preparedSource != null))
            var activatedUri: Uri? = null
            fun restorePreviousSource() {
                val target = activatedUri ?: return
                if (!owns(target)) return
                if (failedUrl != null || !policy.acceptsRemoteTrack(track)) {
                    player.pause(); player.stop()
                    return
                }
                val position = com.example.playback.losslessRecoveryPosition(
                    headlessTransition?.second ?: player.currentPosition, player.currentPosition, false)
                val resume = player.playWhenReady
                val restored = item.buildUpon().setMediaMetadata(metadata.buildUpon().setExtras(
                    Bundle(extras ?: Bundle()).apply {
                        putLong("jio_start_deadline", 0L); remove("jio_youtube_fallback")
                    }).build()).build()
                val index = player.currentMediaItemIndex
                try {
                    player.replaceMediaItem(index, restored); player.seekTo(index, position)
                    player.prepare(); player.playWhenReady = resume
                } catch (error: RuntimeException) {
                    android.util.Log.w("MusicService", "Previous source recovery failed: ${error.javaClass.simpleName}")
                    player.pause(); player.stop()
                }
            }
            try {
                if (!automatic) delay(180L)
                fun targetOrigin(candidate: MusicTrack) = (origin ?: if (automaticFastStart)
                    com.example.playback.SourceTransitionOrigin.capture(track, policy, automaticFastStart = true) else null).takeUnless { restoring ||
                    YouTubeAudioStreamService.isYouTubeAudio(candidate.id, candidate.audioUrl) }?.copy(policyKey = policy.upgradePolicyKey)
                fun transitionMedia(candidate: MusicTrack): MediaItem {
                    val replacementExtras = Bundle(extras ?: Bundle()).apply {
                        putLong("jio_start_deadline", 0L); remove("jio_youtube_fallback")
                        putBoolean("audio_actual", false); putBoolean("isLossless", candidate.isLossless)
                        putBoolean("source_transition_pending", true)
                        putBoolean("lossless_upgrade_pending", candidate.isLossless)
                        putString("media_source", candidate.source); putInt("bitrate", candidate.bitrateKbps)
                        putString("qualityBadge", candidate.qualityBadge); putString("source_policy_key", policy.key)
                        com.example.playback.SourceTransitionOrigin.write(this, targetOrigin(candidate))
                        putStringArrayList("primaryArtists", ArrayList(candidate.primaryArtists))
                        val existingCredits = com.example.data.repository.CanonicalArtistIdentity.decodeTrackCredits(
                            extras?.getString("artistCredits"),
                            candidate.id
                        )
                        val mergedCredits = com.example.data.repository.CanonicalArtistIdentity.mergeTrackArtistCredits(
                            candidate.artistCredits,
                            existingCredits
                        )
                        val encodedCredits = com.example.data.repository.CanonicalArtistIdentity.encodeTrackCredits(
                            mergedCredits,
                            candidate.id
                        )
                        if (encodedCredits.isNotBlank() && encodedCredits != "[]") {
                            putString("artistCredits", encodedCredits)
                        }
                    }
                    return item.buildUpon().setUri(candidate.audioUrl).apply { if (fastSwitch) setCustomCacheKey(null) }
                        .setMimeType(com.example.data.remote.StreamingAddons.mime(candidate.audioUrl))
                        .setRequestMetadata(item.requestMetadata.buildUpon().setMediaUri(Uri.parse(candidate.audioUrl)).build())
                        .setMediaMetadata(metadata.buildUpon().setExtras(replacementExtras).build()).build()
                }
                var preparedFastMedia: MediaItem? = null
                var fastStartBuffer: FastStartBuffer? = null
                val resolved = if (fastSwitch) {
                    app.repository.resolveFastStartUpgrade(track, policy, manual = !automaticFastStart, stillCurrent = ::ownsFastStart) { candidate ->
                        val media = transitionMedia(candidate)
                        prepareFastStartReplacement(this@MusicService, media, track, candidate,
                            position = { player.currentPosition.coerceAtLeast(0L) }, stillCurrent = ::ownsFastStart,
                            automatic = automaticFastStart)?.let {
                            preparedFastMedia = media
                            fastStartBuffer = it
                        } != null
                    } ?: return@launch
                } else preparedSource ?: withContext(AppDispatchers.Io) { app.repository.resolvePlayableTrack(if (restoring && !returnToYouTube) origin!!.track else track,
                    forceRefresh = failedUrl != null, failedUrl = failedUrl,
                    preferredSourceId = sameSource ?: if (returnToYouTube) policy.sourceId(com.example.playback.PlaybackSourceKind.YOUTUBE) else origin?.sourceId.takeIf { restoring }, manualUpgrade = manualUpgrade) }
                if (!owns()) return@launch
                if (keepResolvedSource(track.audioUrl, resolved.audioUrl, failedUrl)) {
                    if (manualUpgrade) com.example.playback.LosslessDiagnostics.record(track.id,
                        com.example.playback.LosslessDiagnostics.Reason.NO_RESULTS, "manual-source-upgrade")
                    val unchanged = Bundle(extras ?: Bundle()).apply {
                        putString("source_policy_key", policy.key)
                        com.example.playback.SourceTransitionOrigin.write(this, savedOrigin.takeUnless { restoring })
                    }
                    player.replaceMediaItem(player.currentMediaItemIndex, item.buildUpon().setMediaMetadata(
                        metadata.buildUpon().setExtras(unchanged).build()).build())
                    com.example.playback.AudioSignalPath.sourceBookmark(track.id, uri.toString(), savedOrigin.takeUnless { restoring })
                    return@launch
                }
                var replacement = preparedFastMedia ?: transitionMedia(resolved)
                val cached = replacement.localConfiguration?.uri?.scheme == MusicCache.OFFLINE_SCHEME
                if (!fastSwitch && !cached && resolved.isLossless) {
                    val sameCode = withContext(AppDispatchers.CpuBounded) {
                        com.example.data.repository.RecordingIdentity.isrc(track.isrc)?.let {
                            it == com.example.data.remote.ArchiveFileEvidence.verifiedReplacementIsrc(resolved)
                        } == true
                    }
                    val adaptive = com.example.playback.LosslessStreamPrebuffer.isAdaptiveSource(replacement)
                    val prepared = if (!adaptive) com.example.playback.LosslessStreamPrebuffer.prepare(this@MusicService, replacement,
                        track.durationMs, currentPosition = { player.currentPosition }, stillCurrent = { owns() },
                        durationToleranceMs = if (sameCode) 8_000L else 5_000L, allowUnknownDuration = sameCode,
                        automatic = automatic, requireLossless = resolved.isLossless) else null
                    prepared?.archiveCacheKey?.let { key -> replacement = replacement.buildUpon().setCustomCacheKey(key).build() }
                    val ready = if (adaptive) com.example.playback.LosslessStreamPrebuffer.prepareAdaptiveSource(
                        this@MusicService, replacement, track.durationMs, stillCurrent = { owns() },
                        durationToleranceMs = if (sameCode) 8_000L else 5_000L, automatic = automatic,
                        currentPosition = { player.currentPosition }, requireLossless = resolved.isLossless)
                        else prepared?.covers(player.currentPosition) == true
                    if (!owns()) return@launch
                    if (!ready) {
                        com.example.playback.LosslessDiagnostics.prebufferRejected(track.id, prepared != null)
                        if (resolved.isLossless) app.repository.rejectLosslessUpgrade(track, resolved.audioUrl)
                        return@launch
                    }
                } else if (!fastSwitch && !cached && !com.example.playback.LosslessStreamPrebuffer.warmSource(this@MusicService, replacement))
                    throw java.io.IOException("Source preparation failed")
                if (!owns() || fastSwitch && !ownsFastStart()) return@launch
                val index = player.currentMediaItemIndex
                val position = player.currentPosition.coerceAtLeast(0L)
                if (fastSwitch && fastStartBuffer?.covers(position) != true) return@launch
                val resume = player.playWhenReady
                val targetUri = Uri.parse(resolved.audioUrl)
                activatedUri = targetUri
                headlessTransition = resolved.audioUrl to position
                fastStartInstalled = fastSwitch
                player.replaceMediaItem(index, fastStartBuffer?.forHandoff(replacement) ?: replacement)
                player.seekTo(index, position)
                player.prepare(); player.playWhenReady = resume
                val ready = withTimeoutOrNull(8_000L) {
                    while (owns(targetUri)) {
                        val format = verifiedSignalFormat
                        if (player.playbackState == Player.STATE_READY && verifiedSignalUri == targetUri && format != null) {
                            val expected = resolvedFormatMatches(resolved, format)
                            val rate = verifiedSignalBitrate
                            if (expected && policy.acceptsStreamBitrate(rate, targetUri))
                                return@withTimeoutOrNull true
                        }
                        if (player.playerError != null) break
                        delay(100L)
                    }
                    false
                } == true
                if (!ready && owns(targetUri) && player.playbackState == Player.STATE_READY &&
                    !player.playWhenReady && player.playerError == null) return@launch
                if (!ready && owns(targetUri)) {
                    com.example.playback.LosslessDiagnostics.record(track.id,
                        com.example.playback.LosslessDiagnostics.Reason.ACTIVATION_FAILED, "headless-policy")
                    if (resolved.isLossless) app.repository.rejectLosslessUpgrade(track, resolved.audioUrl)
                    restorePreviousSource()
                }
                if (ready && owns(targetUri) && targetOrigin(resolved) == null && origin != null) {
                    val active = player.currentMediaItem ?: return@launch
                    val cleared = Bundle(active.mediaMetadata.extras ?: Bundle()).apply {
                        com.example.playback.SourceTransitionOrigin.write(this, null)
                    }
                    player.replaceMediaItem(player.currentMediaItemIndex, active.buildUpon().setMediaMetadata(
                        active.mediaMetadata.buildUpon().setExtras(cleared).build()).build())
                    com.example.playback.AudioSignalPath.sourceBookmark(track.id, targetUri.toString(), null)
                }
                if (ready) com.example.playback.LosslessDiagnostics.clear(track.id)
                checkpoint()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (owns(activatedUri ?: uri)) {
                    if (com.example.playback.LosslessDiagnostics.last(track.id)?.stage != "prebuffer")
                        com.example.playback.LosslessDiagnostics.record(track.id,
                            com.example.playback.LosslessDiagnostics.Reason.POLICY_SOURCE_UNAVAILABLE, "headless-policy")
                    if (activatedUri != null) restorePreviousSource()
                    else if (failedUrl != null || !policy.acceptsRemoteTrack(track)) { player.pause(); player.stop() }
                }
            } finally {
                if (revision == policyRevision) {
                    headlessTransition = null
                }
                com.example.playback.AudioSignalPath.sourceRequest(track.id, false, "service:$revision")
                if (revision == policyRevision && preparedSource == null) {
                    if (automaticFastStart && !fastStartInstalled && !player.isPlaying) fastStartUpgrade.reset()
                    sourceRecoveryJob = null
                    scheduleHeadlessLossless(policy)
                }
            }
        }
    }

    /** Same exact-recording recovery for notification/Auto, regardless of catalog ID. */
    private fun recoverHeadlessSource(item: MediaItem, failedUri: Uri) {
        if (sourceRecoveryJob?.isActive == true || SabrSessionRegistry.controllerHandlesRecovery?.invoke() == true) return
        val player = exoPlayer ?: return
        sourceRecoveryGuard.select(item.mediaId)
        val token = sourceRecoveryGuard.claim(item.mediaId) ?: run {
            android.util.Log.w("MusicService", "Recording recovery budget exhausted")
            player.pause(); player.stop()
            return
        }
        val selected = currentPolicyTrack(player, item)
        val recoveryPolicy = networkQuality.sourcePolicy.value
        sourceRecoveryGuard.reject(item.mediaId, token, failedUri.toString())
        sourceRecoveryJob = serviceScope.launch {
            var activeToken = token
            fun owns() = sourceRecoveryGuard.isCurrent(item.mediaId, activeToken) &&
                player.currentMediaItem?.mediaId == item.mediaId &&
                player.currentMediaItem?.localConfiguration?.uri == failedUri &&
                networkQuality.sourcePolicy.value.key == recoveryPolicy.key &&
                SabrSessionRegistry.controllerHandlesRecovery?.invoke() != true
            while (owns()) {
                try {
                    val currentOnly = sourceRecoveryGuard.stage(item.mediaId, activeToken) < 2
                    val rejected = sourceRecoveryGuard.rejectedUrls(item.mediaId, activeToken)
                    val resolved = withContext(AppDispatchers.Io) {
                        app.repository.resolvePlayableTrack(selected, forceRefresh = true, failedUrl = failedUri.toString(),
                            currentSourceOnly = currentOnly, rejectedUrls = rejected)
                    }
                    if (!owns() || !recoveryPolicy.acceptsRemoteTrack(resolved)) return@launch
                    val index = player.currentMediaItemIndex
                    val position = player.currentPosition.coerceAtLeast(0L)
                    val resume = player.playWhenReady
                    val extras = Bundle(item.mediaMetadata.extras ?: Bundle()).apply {
                        ACTUAL_AUDIO_KEYS.forEach(::remove)
                        putInt("bitrate", resolved.bitrateKbps); putString("qualityBadge", resolved.qualityBadge)
                        putString("media_source", resolved.source); putBoolean("isLossless", resolved.isLossless)
                        putBoolean("audio_actual", false); putString("source_policy_key", recoveryPolicy.key)
                        putLong("jio_start_deadline", 0L)
                    }
                    val replacement = item.buildUpon().setUri(resolved.audioUrl)
                        .setRequestMetadata(item.requestMetadata.buildUpon().setMediaUri(Uri.parse(resolved.audioUrl)).build())
                        .setMimeType(com.example.data.remote.StreamingAddons.mime(resolved.audioUrl) ?:
                            if (Uri.parse(resolved.audioUrl).lastPathSegment?.endsWith(".m3u8") == true) MimeTypes.APPLICATION_M3U8 else null)
                        .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build()
                    player.replaceMediaItem(index, replacement)
                    player.seekTo(index, position); player.prepare(); player.playWhenReady = resume
                    checkpoint()
                    return@launch
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) {
                    if (!owns()) return@launch
                    activeToken = sourceRecoveryGuard.claim(item.mediaId) ?: run {
                        android.util.Log.w("MusicService", "Recording recovery exhausted: ${error.javaClass.simpleName}")
                        return@launch
                    }
                }
            }
        }
    }

    private fun recoverAudioOutput(player: ExoPlayer, error: androidx.media3.common.PlaybackException): Boolean {
        if (!error.canRetryAudioOutput()) return false
        val item = player.currentMediaItem ?: return false
        if (outputRecoveryJob?.isActive == true) return true
        outputRecoveryGuard.select(item.mediaId)
        val token = outputRecoveryGuard.claim(item.mediaId) ?: return false
        if (outputRecoveryGuard.stage(item.mediaId, token) != 1) return false
        val uri = item.localConfiguration?.uri ?: return false
        recoveringAudioTrackId = item.mediaId
        outputRecoveryJob = serviceScope.launch {
            yield() // Leave the error callback before resetting Media3's renderer/output.
            if (!outputRecoveryGuard.isCurrent(item.mediaId, token) || player.currentMediaItem?.mediaId != item.mediaId ||
                player.currentMediaItem?.localConfiguration?.uri != uri) return@launch
            val policy = networkQuality.sourcePolicy.value
            if (uri.scheme !in setOf("file", "content", "xtreme-offline") && !policy.acceptsRemoteTrack(currentPolicyTrack(player, item))) {
                recoveringAudioTrackId = null
                reconcileHeadlessPolicy(policy, failedUrl = uri.toString())
                return@launch
            }
            try {
                crossfade?.cancelTransition()
                restartAudioOutput(player)
                checkpoint()
            } catch (error: RuntimeException) {
                recoveringAudioTrackId = null
                android.util.Log.w("MusicService", "Audio output restart failed: ${error.javaClass.simpleName}")
            }
        }
        return true
    }

    override fun onCreate() {
        super.onCreate()
        serviceScope.launch(AppDispatchers.Io) {
            com.example.playback.AudioEffectsManager.initializePreferences(this@MusicService)
            com.example.playback.nativeaudio.PhysicalPcmEvidenceStore.preload(this@MusicService)
            com.example.playback.AudioDeviceManager.init(this@MusicService)
        }

        // 1. Audio Focus & Interruption Handling
        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        // 2. Software-Prioritized MediaCodec Selector for Audio
        // Audio decoding needs minimal CPU. Using pure OpenMAX software decoders (OMX.google.*)
        // bypasses CCodec C2 component interface resource queries completely, while
        // excluding hardware-accelerated vendor codecs prevents ResourceManagerService evictions.
        val softwarePrioritizedCodecSelector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val defaultDecoders = MediaCodecSelector.DEFAULT.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder
            )
            val softwareDecoders = defaultDecoders.filter {
                it.softwareOnly ||
                it.name.startsWith("OMX.google.", ignoreCase = true) ||
                it.name.startsWith("c2.android.", ignoreCase = true) ||
                !it.hardwareAccelerated
            }.sortedWith(
                compareByDescending<androidx.media3.exoplayer.mediacodec.MediaCodecInfo> {
                    if (it.name.startsWith("OMX.google.", ignoreCase = true)) 3
                    else if (it.softwareOnly || it.name.startsWith("c2.android.", ignoreCase = true)) 2
                    else 1
                }
            )
            if (softwareDecoders.isNotEmpty()) {
                softwareDecoders
            } else {
                defaultDecoders
            }
        }

        // Memory-backed preferences are preloaded by the app; no disk access here.
        val audioSettings = com.example.data.local.OtherSettingsPreferences.playerExperienceSettings(this)
        outputPrecision.set(audioSettings.outputPrecision)
        bitPerfect.set(audioSettings.bitPerfect)
        val dsdMode = java.util.concurrent.atomic.AtomicReference(audioSettings.dsdOutputMode)
        val fixedAuthorization = com.example.playback.nativeaudio.FixedUsbVolumeAuthorization
        if (audioSettings.allowFixedVolumeUsbDacs && fixedAuthorization.authorization.value == null) {
            com.example.data.local.OtherSettingsPreferences.setAllowFixedVolumeUsbDacs(this, false)
        }
        val fixedUsb = java.util.concurrent.atomic.AtomicBoolean(
            audioSettings.allowFixedVolumeUsbDacs && fixedAuthorization.authorization.value != null)
        val compatibilityConversion = java.util.concurrent.atomic.AtomicBoolean(audioSettings.dacCompatibilityConversion)
        serviceScope.launch(AppDispatchers.Io) { com.example.playback.nativeaudio.UsbVolumeMemory.preload(this@MusicService) }

        com.example.playback.AudioSignalPath.update { it.copy(bitPerfectRequested = audioSettings.bitPerfect) }
        val intelligentMix = com.example.playback.IntelligentAutoMix(this, serviceScope)
        // 3. Audio-only Renderers Factory: suppresses video codecs and uses software-prioritized selector
        fun audioRenderersFactory(reportSignalPath: Boolean) = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink {
                val pauseForRouteLoss: (() -> Unit)? = if (reportSignalPath) {
                    { serviceScope.launch { exoPlayer?.pause() } }
                } else null
                val pcm = BitPerfectAudioSink(context, reportSignalPath = reportSignalPath,
                    allowDirect = { reportSignalPath && (bitPerfect.get() || crossfade?.enabled != true) },
                    outputPrecision = { outputPrecision.get() },
                    bitPerfectRequested = { reportSignalPath && bitPerfect.get() },
                    pauseForLostRoute = pauseForRouteLoss,
                    allowFixedUsbOutput = fixedUsb::get, allowDacConversion = compatibilityConversion::get)
                return if (reportSignalPath) DsdAudioSink(context, pcm, bitPerfect::get, dsdMode::get,
                    fixedUsb::get, pauseForRouteLoss) else pcm
            }
            override fun buildAudioRenderers(context: android.content.Context, extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
                audioSink: androidx.media3.exoplayer.audio.AudioSink, eventHandler: android.os.Handler,
                eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener, out: java.util.ArrayList<Renderer>) {
                out.add(com.example.playback.WavTapeLosslessRenderer(context, codecAdapterFactory, mediaCodecSelector,
                    enableDecoderFallback, eventHandler, eventListener, audioSink, reportSignalPath, bitPerfect::get,
                    if (reportSignalPath) intelligentMix::observeDecoded else null))
            }

            override fun buildVideoRenderers(
                context: android.content.Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: android.os.Handler,
                eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: java.util.ArrayList<Renderer>
            ) {
                // Audio player only: do not build video renderers or query video C2 component interfaces
            }
        }
            .setMediaCodecSelector(softwarePrioritizedCodecSelector)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            .setEnableDecoderFallback(true)
            .setEnableAudioFloatOutput(true)
            .setEnableAudioTrackPlaybackParams(true)
        val audioOnlyRenderersFactory = audioRenderersFactory(reportSignalPath = true)

        // 4. High-Fidelity 320kbps Audio Pipeline with Caching
        val cacheDataSourceFactory = MusicCache.createCacheDataSourceFactory(this)
        val transportSources = DefaultMediaSourceFactory(cacheDataSourceFactory, DsdExtractorsFactory())
            .setLoadErrorHandlingPolicy(PlaybackLoadErrorPolicy())
        val addonCache by lazy { MusicCache.createCacheDataSourceFactory(this, addonOnly = true) }
        val addonDrm by lazy { androidx.media3.exoplayer.drm.DefaultDrmSessionManagerProvider().apply {
            setDrmHttpDataSourceFactory(com.example.data.remote.AddonHttps.mediaFactory(15_000, 15_000))
        } }
        val mediaSourceFactory = object : androidx.media3.exoplayer.source.MediaSource.Factory by transportSources {
            override fun createMediaSource(item: MediaItem): androidx.media3.exoplayer.source.MediaSource {
                if (com.example.data.model.isLocalRecording(item.mediaId))
                    return PolicyResolvingMediaSource(item, transportSources, serviceScope,
                        resolutionTimeoutMs = 5_000L, resolve = ::resolveQueuedSource)
                val address = item.localConfiguration?.uri
                if (address?.scheme == com.example.downloads.OfflineDownloads.SCHEME)
                    return com.example.downloads.OfflineDownloads.get(this@MusicService).source(item, serviceScope)
                if (address?.scheme == MusicCache.OFFLINE_SCHEME &&
                    item.mediaMetadata.extras?.getString("source_policy_key") == networkQuality.sourcePolicy.value.key)
                    return MusicCache.cachedSource(this@MusicService, item)
                if (address?.scheme in setOf("file", "content", "xtreme-offline") ||
                    item.mediaMetadata.extras?.getString("source_policy_key") == networkQuality.sourcePolicy.value.key) {
                    val archive = com.example.data.remote.ArchiveFileKey.nativeTransport(address?.toString().orEmpty())
                    if (archive != null) {
                        val transport = com.example.data.remote.ArchiveFileTransport
                        val uri = requireNotNull(address)
                        val key = item.localConfiguration?.customCacheKey ?: StreamedAudioRepresentations.keyFor(uri)
                            ?: MusicCache.safeTransportKey(uri)
                        val seek = com.example.data.remote.ArchiveSeekSupport(
                            { transport.supportsRanges(archive) },
                            { MusicCache.fullyCached(this@MusicService, key) })
                        val pinnedItem = item.buildUpon().setCustomCacheKey(key).build()
                        return androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(
                            seek.dataSources(cacheDataSourceFactory), seek.extractors())
                            .setLoadErrorHandlingPolicy(transport.loadPolicy()).createMediaSource(pinnedItem)
                    }
                    val manifests = FastStartManifests.takeFor(item)
                    if (com.example.data.remote.StreamingAddons.registeredSourceId(address?.toString().orEmpty()) != null) {
                        val addonSources = DefaultMediaSourceFactory(manifests?.replaying(addonCache) ?: addonCache, DsdExtractorsFactory())
                            .setDrmSessionManagerProvider(addonDrm)
                            .setLoadErrorHandlingPolicy(PlaybackLoadErrorPolicy())
                        return addonSources.createMediaSource(com.example.data.remote.StreamingAddons.prepareMediaItem(item))
                    }
                    val sources = if (manifests == null) transportSources else DefaultMediaSourceFactory(manifests.replaying(cacheDataSourceFactory), DsdExtractorsFactory())
                        .setLoadErrorHandlingPolicy(PlaybackLoadErrorPolicy())
                    return sources.createMediaSource(com.example.data.remote.StreamingAddons.prepareMediaItem(item))
                }
                return PolicyResolvingMediaSource(item, this, serviceScope,
                    resolvedIsCurrent = { it.mediaMetadata.extras?.getString("source_policy_key") == networkQuality.sourcePolicy.value.key }) { requested ->
                    resolveQueuedSource(requested)
                }
            }
        }

        val trackSelector = DefaultTrackSelector(this)
        // Required application-looper work. Trace it rather than moving Media3
        // construction onto IO; paused UI restoration no longer cold-binds us.
        val playerInitialization = com.example.performance.BackgroundWorkCoordinator.trace("MusicService ExoPlayer initialization")
        val player = try {
            ExoPlayer.Builder(this, audioOnlyRenderersFactory)
                .setTrackSelector(trackSelector)
                .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .setMediaSourceFactory(mediaSourceFactory)
                .setSeekBackIncrementMs(10000L)
                .setSeekForwardIncrementMs(10000L)
                .build()
        } finally { playerInitialization.close() }

        exoPlayer = player
        nextAudioPrefetcher = NextAudioPrefetcher(this, player, serviceScope, networkQuality,
            resolve = ::resolveQueuedSource)
        fun selectMixWindow(format: Format? = null) {
            val item = player.currentMediaItem
            val period = player.currentPeriodIndex
            val timeline = player.currentTimeline
            val uid = if (period in 0 until timeline.periodCount) timeline.getUidOfPeriod(period) else null
            val actualFormat = format ?: verifiedSignalFormat?.takeIf {
                verifiedSignalId == item?.mediaId && verifiedSignalUri == item?.localConfiguration?.uri
            }
            intelligentMix.selectDecoded(item, uid, actualFormat, player.duration, networkQuality.sourcePolicy.value.key,
                crossfade?.intelligentEnabled == true && !bitPerfect.get() && castTransfer?.active != true &&
                    !com.example.playback.AudioSignalPath.state.value.directApproved, player.currentPosition)
        }
        crossfade = com.example.playback.CrossfadeController(player, serviceScope,
            canMix = { !com.example.playback.AudioSignalPath.state.value.directApproved },
            sourcePolicy = { networkQuality.sourcePolicy.value.key },
            onAnalysisTick = { selectMixWindow() },
            analyze = { outgoing, next, duration ->
                intelligentMix.plan(outgoing, next, duration, networkQuality.sourcePolicy.value.key)
            },
            createTail = {
                // The muted tail preloads the next period through the shared
                // source/cache path, without a second MediaSession or focus owner.
                ExoPlayer.Builder(this, audioRenderersFactory(reportSignalPath = false))
                    .setMediaSourceFactory(mediaSourceFactory)
                    .setTrackSelector(DefaultTrackSelector(this).apply { parameters = trackSelector.parameters })
                    .setAudioAttributes(audioAttributes, false)
                    .setHandleAudioBecomingNoisy(false)
                    .setPauseAtEndOfMediaItems(true)
                    .setLoadControl(com.example.playback.CrossfadeController.tailLoadControl())
                    .setWakeMode(C.WAKE_MODE_NETWORK)
                    .build().apply {
                        skipSilenceEnabled = player.skipSilenceEnabled
                        val selected = com.example.playback.AudioDeviceManager.availableDevices.value.firstOrNull { it.isSelected }
                        if (selected != null) {
                            val manager = getSystemService(android.media.AudioManager::class.java)
                            val output = manager?.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)?.firstOrNull { it.id == selected.id }
                            if (output != null) setPreferredAudioDevice(output)
                        }
                    }
            })
        serviceScope.launch {
            var previousParameters: PlaybackParameters? = null
            com.example.data.local.OtherSettingsPreferences.observePlayerExperience(this@MusicService).collect {
                val modeChanged = bitPerfect.get() != it.bitPerfect
                spatialRequested = it.spatialAudio && !it.bitPerfect
                val spatial = spatialRequested && !com.example.playback.DolbyAtmosSupport.isAtmosMime(player.audioFormat?.sampleMimeType)
                val skipSilence = it.skipSilence && !it.bitPerfect
                if (modeChanged || outputPrecision.get() != it.outputPrecision ||
                    com.example.playback.PsychoacousticAudioProcessor.spatialEnabled != spatial ||
                    player.skipSilenceEnabled != skipSilence) crossfade?.cancelTransition()
                bitPerfect.set(it.bitPerfect)
                dsdMode.set(it.dsdOutputMode)
                fixedUsb.set(it.allowFixedVolumeUsbDacs)
                compatibilityConversion.set(it.dacCompatibilityConversion)
                outputPrecision.set(it.outputPrecision)
                com.example.playback.PsychoacousticAudioProcessor.spatialEnabled = spatial
                player.skipSilenceEnabled = skipSilence
                crossfade?.setEnabled((it.crossfade || it.intelligentAutoMix) && !it.bitPerfect, it.intelligentAutoMix)
                if (modeChanged) {
                    com.example.playback.AudioSignalPath.update { state -> state.copy(bitPerfectRequested = it.bitPerfect) }
                    if (it.bitPerfect) {
                        previousParameters = player.playbackParameters
                        player.playbackParameters = PlaybackParameters.DEFAULT
                    } else {
                        previousParameters?.let { saved -> player.playbackParameters = saved }
                        previousParameters = null
                    }
                }
            }
        }
        val audioManager = getSystemService(android.media.AudioManager::class.java)
        fun publishVolume() {
            volumeJob?.cancel()
            volumeJob = serviceScope.launch(AppDispatchers.Io) {
                val current = audioManager?.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) ?: 0
                val max = audioManager?.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC) ?: 0
                ensureActive()
                com.example.playback.AudioSignalPath.update { it.copy(systemVolume = current, systemVolumeMax = max) }
            }
        }
        volumeObserver = object : android.database.ContentObserver(android.os.Handler(mainLooper)) {
            override fun onChange(selfChange: Boolean) { publishVolume() }
        }.also { contentResolver.registerContentObserver(android.provider.Settings.System.CONTENT_URI, true, it) }
        publishVolume()
        serviceScope.launch {
            networkQuality.sourcePolicy.collect { policy ->
                if (!policy.ready) return@collect
                player.currentMediaItem?.mediaId?.let { app.repository.cancelObsoleteLosslessDiscovery(it, policy.key) }
                // Updating ABR constraints cannot re-prepare a progressive source.
                applyAudioCeiling(trackSelector, player)
                reconcileHeadlessPolicy(policy)
                scheduleUpcomingCeilings()
            }
        }
        com.example.playback.SleepTimerManager.attach(this, player)

        // 4. Audio Effects & Equalizer real-time pipeline (attached on active playback session)
        fun selectAdaptiveInput(discontinuity: Boolean = false) {
            if (discontinuity) intelligentMix.cancelDecoded()
            val period = player.currentPeriodIndex
            val timeline = player.currentTimeline
            val uid = if (period in 0 until timeline.periodCount) timeline.getUidOfPeriod(period) else null
            com.example.playback.AudioSignalPath.selectOutputPeriod(uid, discontinuity)
            com.example.playback.AdaptiveAudioInput.select(player.currentMediaItem?.mediaId, uid, discontinuity)
        }
        val failedLocalFiles = LocalFileSkipGuard()
        player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onLoadStarted(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData
            ) {
                val item = currentAudioEventItem(player, eventTime) ?: return
                markAudioStartup(item, StartupStage.STREAM_LOADING)
            }
            override fun onAudioInputFormatChanged(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?
            ) {
                val item = currentAudioEventItem(player, eventTime) ?: return
                markAudioStartup(item, StartupStage.FORMAT_READY)
                selectAdaptiveInput()
                selectMixWindow(format)
                com.example.playback.SmartEqMetadata.accept(item.mediaId, format.metadata, format.channelCount, format.sampleRate,
                    format.sampleMimeType)
                com.example.playback.PsychoacousticAudioProcessor.spatialEnabled = spatialRequested &&
                    !com.example.playback.DolbyAtmosSupport.isAtmosMime(format.sampleMimeType)
                val uri = item.localConfiguration?.uri ?: return
                val quality = audioInputQuality(item, format)
                val host = uri.host.orEmpty().lowercase(java.util.Locale.ROOT)
                val archive = host == "archive.org" || host.endsWith(".archive.org")
                val addonSource = com.example.data.remote.StreamingAddons.providerName(uri.toString())
                if (archive && item.mediaMetadata.extras?.getBoolean("isLossless") == true) {
                    val before = item.mediaMetadata.extras
                    val audio = com.example.playback.LosslessStreamPrebuffer.audioInfo(format, quality.bitrateKbps)
                    if (audio == null) {
                        if (format.sampleMimeType.isNullOrBlank() ||
                            (format.sampleMimeType in setOf(MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_ALAC, MimeTypes.AUDIO_RAW) &&
                                (format.sampleRate <= 0 || format.channelCount <= 0))) {
                            com.example.playback.LosslessDiagnostics.record(item.mediaId,
                                com.example.playback.LosslessDiagnostics.Reason.METADATA_INCOMPLETE, "active-format")
                            return
                        }
                        com.example.playback.LosslessDiagnostics.record(item.mediaId,
                            com.example.playback.LosslessDiagnostics.Reason.DECODER_UNSUPPORTED, "active-format")
                        updateActualAudioProperties(player, item,
                            actualAudioProperties(item, format, quality, "INTERNET_ARCHIVE", invalidLossless = true),
                            replaceItem = false)
                        if (SabrSessionRegistry.controllerHandlesRecovery?.invoke() != true && sourceRecoveryJob?.isActive != true)
                            reconcileHeadlessPolicy(networkQuality.sourcePolicy.value, failedUrl = uri.toString())
                        if (before?.getBoolean("lossless_upgrade_pending") != true) {
                            verifiedSignalUri = uri; verifiedSignalId = item.mediaId
                            verifiedSignalFormat = format; verifiedSignalBitrate = 0
                            publishVerifiedSignal()
                        }
                        return
                    }
                    verifiedSignalUri = uri; verifiedSignalId = item.mediaId
                    verifiedSignalFormat = format; verifiedSignalBitrate = audio.bitrateKbps
                    publishVerifiedSignal()
                    updateActualAudioProperties(player, item,
                        actualAudioProperties(item, format, quality, "INTERNET_ARCHIVE"))
                    return
                }
                val mediaSource = when {
                    addonSource != null -> addonSource
                    archive -> "INTERNET_ARCHIVE"
                    YouTubeAudioStreamService.isYouTubeAudio(item.mediaId, uri.toString()) -> "YOUTUBE"
                    uri.scheme in setOf("file", "content", "xtreme-offline") -> "LOCAL"
                    host == "saavncdn.com" || host.endsWith(".saavncdn.com") -> "JIOSAAVN"
                    else -> item.mediaMetadata.extras?.getString("media_source").orEmpty().ifBlank { "STREAM" }
                }
                verifiedSignalUri = uri; verifiedSignalId = item.mediaId
                verifiedSignalFormat = format; verifiedSignalBitrate = quality.bitrateKbps
                publishVerifiedSignal()
                updateActualAudioProperties(player, item, actualAudioProperties(item, format, quality, mediaSource))
                val policy = networkQuality.sourcePolicy.value
                val invalidRate = !policy.acceptsStreamBitrate(quality.bitrateKbps, uri)
                if (!policy.maximum && invalidRate &&
                    SabrSessionRegistry.controllerHandlesRecovery?.invoke() != true && sourceRecoveryJob?.isActive != true)
                    reconcileHeadlessPolicy(policy, failedUrl = uri.toString())
            }
            override fun onAudioDecoderInitialized(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long
            ) {
                val item = currentAudioEventItem(player, eventTime) ?: return
                markAudioStartup(item, StartupStage.DECODER_READY)
                verifiedDecoderId = item.mediaId
                verifiedDecoderUri = item.localConfiguration?.uri
                verifiedDecoderName = decoderName
                publishSignalSource(item)
                com.example.playback.AudioSignalPath.decoder(item.mediaId,
                    item.localConfiguration?.uri?.toString().orEmpty(), decoderName)
            }
            override fun onAudioSessionIdChanged(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                audioSessionId: Int
            ) {
                if (audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0) {
                    com.example.playback.AudioEffectsManager.attachAudioSession(audioSessionId)
                }
            }
            override fun onAudioPositionAdvancing(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                playoutStartSystemTimeMs: Long
            ) {
                val item = currentAudioEventItem(player, eventTime) ?: return
                markAudioStartup(item, StartupStage.FIRST_AUDIO)
                failedLocalFiles.reset()
                com.example.data.remote.ArchiveFileKey.nativeTransport(item.localConfiguration?.uri?.toString().orEmpty())?.let {
                    com.example.data.remote.ArchivePlaybackEvents.record("activation", "first_audio", it)
                }
                jioFallback?.onAudioPositionAdvancing()
            }
        })

        jioFallback = JioSaavnPlaybackFallback(player, serviceScope,
            requestRecovery = { id, failedUrl ->
                if (SabrSessionRegistry.requestSourceRecovery?.invoke(id, failedUrl) != true)
                    player.currentMediaItem?.takeIf { it.mediaId == id }?.let { recoverHeadlessSource(it, Uri.parse(failedUrl)) }
            },
            status = { status -> mediaLibrarySession?.let { session ->
                session.setSessionExtras(Bundle(session.sessionExtras).apply { putBundle("jio_fallback_status", status) })
            } }, requestOutputRecovery = { id, uri ->
                player.currentMediaItem?.takeIf { it.mediaId == id && it.localConfiguration?.uri.toString() == uri }
                    ?.let { recoverAudioOutput(player, androidx.media3.common.PlaybackException("Audio output did not start", null,
                        androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED)) } ?: false
            }, awaitingSource = {
                NetworkAudioQualityPolicy.awaitingResolution(player.currentMediaItem, networkQuality.sourcePolicy.value, player.playbackState)
            })
        nativePlaybackProgress = {
            if (android.os.Looper.myLooper() != player.applicationLooper) null
            else player.currentMediaItem?.let { item ->
                com.example.playback.PlaybackPositionClock.ServiceSample(item.mediaId,
                    item.localConfiguration?.uri.toString(), player.currentPosition.coerceAtLeast(0L),
                    player.isPlaying && (!JioSaavnPlaybackFallback.handles(item) || jioFallback?.audioStarted == true))
            }
        }
        var localRecovery: Job? = null
        var installingLocalRecovery = false
        var restoredQueueToken: String? = null
        player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                    queueGeneration++
                    if (timeline.isEmpty) PlaybackSessionStore.clear(this@MusicService)
                    val restore = player.currentMediaItem?.mediaMetadata?.extras
                    val token = restore?.getString("session_restore_token")
                    if (token != null && token != restoredQueueToken) {
                        restoredQueueToken = token
                        restore.getIntArray("session_order")?.takeIf {
                            PlaybackSessionStore.isQueueOrder(it.asList(), timeline.windowCount)
                        }?.let { order ->
                            player.setShuffleOrder(androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(order, 0L))
                        }
                        player.shuffleModeEnabled = restore.getBoolean("session_shuffle")
                        player.repeatMode = restore.getInt("session_repeat").coerceIn(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ALL)
                    }
                    if (!installingLocalRecovery) {
                        localRecovery?.cancel()
                        failedLocalFiles.reset()
                    }
                    scheduleUpcomingCeilings()
                }
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                selectAdaptiveInput()
                com.example.playback.SmartEqMetadata.select(mediaItem?.mediaId)
                val entry = mediaItem?.mediaMetadata?.extras?.getLong("playlist_entry_id", 0L) ?: 0L
                val occurrence = mediaItem?.let { "${it.mediaId}:${if (entry > 0L) "entry:$entry" else "index:${player.currentMediaItemIndex}"}" }
                if (occurrence != currentOccurrenceKey || reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                    // Same-song repeats are new occurrences too. A late source
                    // upgrade for the old occurrence must not replace the new one.
                    ++policyRevision
                    sourceRecoveryGuard.select(mediaItem?.mediaId, newRequest = true)
                    outputRecoveryGuard.select(mediaItem?.mediaId, newRequest = true)
                    headlessPolicyOwner = null; headlessTransition = null
                    losslessDiscoveryJob?.cancel(); losslessDiscoveryJob = null; losslessDiscoveryKey = null
                    fastStartUpgrade.reset()
                    sourceRecoveryJob?.cancel(); sourceRecoveryJob = null
                }
                currentOccurrenceKey = occurrence
                val taggedTrace = mediaItem?.mediaMetadata?.extras?.getLong(PlaybackDiagnostics.STARTUP_TRACE_EXTRA) ?: 0L
                if (audioStartupTrace != taggedTrace)
                    PlaybackDiagnostics.markStartup(audioStartupTrace, StartupStage.CANCELLED)
                audioStartupTrace = if (mediaItem == null) 0L
                    else if (PlaybackDiagnostics.startupPending(taggedTrace, mediaItem.mediaId)) taggedTrace
                    else PlaybackDiagnostics.beginStartup(mediaItem.mediaId, "transition")
                listeningRestart = listeningRestart || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK && player.currentMediaItemIndex != listeningIndex
                if (mediaItem?.mediaId != verifiedSignalId) {
                    verifiedSignalUri = null
                    verifiedSignalId = null
                    verifiedSignalFormat = null
                    verifiedSignalBitrate = 0
                }
                publishSignalSource(mediaItem)
                if (sabrRecoveryTrackId != mediaItem?.mediaId) {
                    sabrRecoveryTrackId?.let { app.repository.cancelLosslessDiscovery(it, archiveSelectionVersion) }
                    archiveSelectionVersion = mediaItem?.mediaId?.let(app.repository::losslessDiscoveryVersion)
                    sabrRecoveryTrackId = mediaItem?.mediaId
                    sourceRecoveryGuard.select(mediaItem?.mediaId)
                    outputRecoveryGuard.select(mediaItem?.mediaId)
                    outputRecoveryJob?.cancel()
                    recoveringAudioTrackId = null
                }
                applyAudioCeiling(trackSelector, player)
                scheduleUpcomingCeilings()
                val policy = networkQuality.sourcePolicy.value
                if (mediaItem != null && mediaItem.mediaMetadata.extras?.getString("source_policy_key") != policy.key)
                    reconcileHeadlessPolicy(policy)
            }
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                applyAudioCeiling(trackSelector, player)
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // Buffering during a natural transition is not a user stop. The
                // lazy MediaSource retains ownership of the required next item.
                if (isPlaying) scheduleUpcomingCeilings()
                checkpointJob?.cancel()
                checkpoint(sampleListeningTime = false)
                if (isPlaying) checkpointJob = serviceScope.launch {
                    while (isActive) {
                        delay(15_000L); checkpoint()
                        try { com.example.data.repository.ListeningStatsRepository.flushJournalExisting() }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: java.io.IOException) { /* The next existing checkpoint retries pending data. */ }
                    }
                }
                if (isPlaying) scheduleHeadlessLossless(networkQuality.sourcePolicy.value)
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) ||
                    events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) || events.contains(Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED) ||
                    events.contains(Player.EVENT_TRACKS_CHANGED) || events.contains(Player.EVENT_PLAYER_ERROR))
                    recordQueueState("events", player.playerError)
                // Measure once per Media3 event batch, using the position BEFORE
                // a seek as liveness evidence. A jump cannot turn stalled time into listening.
                if (events.contains(Player.EVENT_IS_PLAYING_CHANGED) || events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) ||
                    events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
                    events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)) {
                    sampleListening(listeningRestart, listeningBeforeDiscontinuity)
                    listeningRestart = false
                    listeningBeforeDiscontinuity = null
                }
                publishSignalSource(player.currentMediaItem)
                com.example.playback.AudioSignalPath.update { it.copy(buffering = player.playbackState == Player.STATE_BUFFERING,
                    playbackStatus = when {
                        player.playbackState == Player.STATE_BUFFERING -> "Buffering"
                        player.playbackState == Player.STATE_ENDED -> "Ended"
                        player.isPlaying -> "Playing"
                        player.playbackState == Player.STATE_READY -> "Paused"
                        else -> "Idle"
                    }) }
                jioFallback?.update()
                val queueChanged = events.contains(Player.EVENT_TIMELINE_CHANGED)
                if (player.currentMediaItem?.playbackMode == PlaybackMode.FAST_START &&
                    (queueChanged || events.contains(Player.EVENT_TRACKS_CHANGED))) {
                    scheduleHeadlessLossless(networkQuality.sourcePolicy.value)
                }
                if (queueChanged || events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                    events.contains(Player.EVENT_POSITION_DISCONTINUITY) || events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
                    events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED) || events.contains(Player.EVENT_REPEAT_MODE_CHANGED)) {
                    checkpoint(sampleListeningTime = false)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    publishVerifiedSignal()
                    val sessionId = player.audioSessionId
                    if (sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0) {
                        com.example.playback.AudioEffectsManager.attachAudioSession(sessionId)
                    }
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                publishVerifiedSignal()
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                selectAdaptiveInput(reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT ||
                    reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
                if (listeningBeforeDiscontinuity == null) listeningBeforeDiscontinuity = oldPosition
                if (reason == Player.DISCONTINUITY_REASON_SEEK && headlessTransition == null &&
                    oldPosition.mediaItem?.mediaId == newPosition.mediaItem?.mediaId &&
                    oldPosition.mediaItem?.localConfiguration?.uri == newPosition.mediaItem?.localConfiguration?.uri &&
                    oldPosition.positionMs > 10_000L && newPosition.positionMs < 1_000L) listeningRestart = true
                val pending = headlessTransition
                if (pending != null && reason == Player.DISCONTINUITY_REASON_SEEK &&
                    newPosition.mediaItem?.localConfiguration?.uri?.toString() == pending.first)
                    headlessTransition = pending.first to newPosition.positionMs.coerceAtLeast(0L)
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val failedItem = player.currentMediaItem
                val failedUri = failedItem?.localConfiguration?.uri
                if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED) {
                    if (failedUri?.scheme == MusicCache.OFFLINE_SCHEME) {
                        serviceScope.launch(AppDispatchers.Io) { MusicCache.invalidateCorruptRepresentation(this@MusicService, failedUri) }
                    }
                }
                if (failedUri?.scheme == com.example.downloads.OfflineDownloads.SCHEME &&
                    (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                        error.cause is androidx.media3.exoplayer.source.UnrecognizedInputFormatException)) {
                    val store = com.example.downloads.OfflineDownloads.get(this@MusicService)
                    store.records.value[failedItem.mediaId]?.let { saved ->
                        serviceScope.launch(AppDispatchers.Io) {
                            try { store.invalidateAudio(saved, "Saved audio is unreadable. Download again.") }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { android.util.Log.w("MusicService", "Could not update the download index") }
                        }
                    }
                }
                losslessDiscoveryJob?.cancel()
                losslessDiscoveryJob = null
                losslessDiscoveryKey = null
                val failedAddress = failedUri?.toString().orEmpty()
                val failedPolicy = networkQuality.sourcePolicy.value
                com.example.data.remote.ArchiveFileKey.nativeTransport(failedAddress)?.let {
                    val transportFailure = com.example.data.remote.ArchiveFileTransport.failureOf(error)
                    com.example.data.remote.ArchivePlaybackEvents.record("activation",
                        transportFailure?.outcome ?: when (error.errorCode) {
                            androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "decoder_unsupported"
                            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "network_timeout"
                            else -> "activation_failed"
                        }, it, status = transportFailure?.status)
                }
                if (failedItem != null) serviceScope.launch(AppDispatchers.Io) {
                    com.example.playback.PlaybackDiagnostics.playerFailure(failedItem.mediaId, failedPolicy, failedAddress, error)
                }
                if (error.isAudioPipelineFailure()) {
                    jioFallback?.cancel()
                    sourceRecoveryJob?.cancel()
                    sourceRecoveryJob = null
                    if (recoverAudioOutput(player, error)) return
                    recoveringAudioTrackId = null
                    android.util.Log.w("MusicService", "Audio pipeline recovery unavailable; keeping the selected source: ${error.errorCodeName}")
                    return
                }
                if (failedItem != null && com.example.data.model.isLocalRecording(failedItem.mediaId)) {
                    if (!error.isUnreadableLocalFile() || localRecovery?.isActive == true) return
                    val failedIndex = player.currentMediaItemIndex
                    val generation = queueGeneration
                    val position = player.currentPosition.coerceAtLeast(0L)
                    val resume = player.playWhenReady
                    localRecovery = serviceScope.launch {
                        // Let the controller observe the failed occurrence before changing the timeline.
                        kotlinx.coroutines.yield()
                        val replacement = if (failedUri?.scheme in setOf("content", "file") &&
                            failedLocalFiles.claimRepair(failedIndex)) {
                            val catalog = com.example.data.local.LocalMusicCatalog.get(this@MusicService)
                            val state = when (error.errorCode) {
                                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> com.example.data.local.LocalFileState.CORRUPT
                                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> com.example.data.local.LocalFileState.UNSUPPORTED
                                else -> com.example.data.local.LocalFileState.INACCESSIBLE
                            }
                            catalog.reportReadFailure(failedItem.mediaId, failedUri.toString(), state)
                            catalog.resolve(failedItem.localRecordingTrack(), rejectedUri = failedUri.toString())
                        } else null
                        if (exoPlayer !== player || generation != queueGeneration ||
                            player.currentMediaItemIndex != failedIndex || player.playerError !== error) return@launch
                        if (replacement != null) {
                            installingLocalRecovery = true
                            try {
                                player.replaceMediaItem(failedIndex, withLocalRecording(failedItem, replacement))
                                player.seekTo(failedIndex, position)
                                player.prepare()
                                player.playWhenReady = resume
                            } finally { installingLocalRecovery = false }
                        } else {
                            val repeat = if (player.repeatMode == Player.REPEAT_MODE_ALL) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
                            val next = failedLocalFiles.next(failedIndex,
                                player.currentTimeline.getNextWindowIndex(failedIndex, repeat, player.shuffleModeEnabled)) ?: return@launch
                            player.seekToDefaultPosition(next)
                            player.prepare()
                            player.playWhenReady = resume
                        }
                    }
                    return
                }
                if (jioFallback?.onError() == true) return
                // Notification/Android Auto resumption can run without the app's
                // MediaController. Keep representation recovery on the same player,
                // on its owning looper, and leave connected-controller recovery alone.
                if (SabrSessionRegistry.controllerHandlesRecovery?.invoke() != true) {
                    if (sourceRecoveryJob?.isActive == true) return
                    val item = player.currentMediaItem
                    val failedUri = item?.localConfiguration?.uri
                    val next = failedUri?.toString()?.let(SabrSessionRegistry::takeReplacement)
                    val initialTransportSelection = failedUri?.scheme == "xtreme-youtube" &&
                        failedUri.getQueryParameter("itag") == null
                    if (item != null && next != null && sourceRecoveryGuard.claim(item.mediaId, initialSelection = initialTransportSelection) != null) {
                        val policy = networkQuality.sourcePolicy.value
                        val targetUri = YouTubeAudioStreamService.playbackUri("yt_${next.videoId}", next.url)
                        val resolved = currentPolicyTrack(player, item).copy(audioUrl = targetUri,
                            bitrateKbps = next.bitrateKbps, isLossless = false, source = "YouTube Music")
                        if (YouTubeAudioStreamService.videoIdFromReference(item.mediaId, failedUri.toString()) != next.videoId ||
                            !policy.acceptsRemoteTrack(resolved)) {
                            reconcileHeadlessPolicy(policy, failedUrl = failedUri.toString())
                            return
                        }
                        val index = player.currentMediaItemIndex
                        val position = player.currentPosition.coerceAtLeast(0L)
                        val resume = player.playWhenReady
                        val extras = Bundle(item.mediaMetadata.extras ?: Bundle()).apply {
                            ACTUAL_AUDIO_KEYS.forEach(::remove)
                            putInt("bitrate", next.bitrateKbps)
                            putString("qualityBadge", next.qualityBadge)
                            putBoolean("isLossless", false)
                            putBoolean("audio_actual", false)
                            putString("media_source", "YouTube Music")
                            putString("source_policy_key", policy.key)
                        }
                        val replacement = item.buildUpon()
                            .setUri(targetUri)
                            .setRequestMetadata(item.requestMetadata.buildUpon().setMediaUri(Uri.parse(targetUri)).build())
                            .setMimeType(if (next.isHls) androidx.media3.common.MimeTypes.APPLICATION_M3U8 else null)
                            .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build()
                        player.replaceMediaItem(index, replacement)
                        player.seekTo(index, position)
                        player.prepare()
                        player.playWhenReady = resume
                        checkpoint()
                        return
                    }
                    if (item != null && failedUri != null && next == null &&
                        failedUri.scheme !in setOf("file", "content", "xtreme-offline", "asset", "android.resource")) {
                        recoverHeadlessSource(item, failedUri)
                        return
                    }
                }
                android.util.Log.w("MusicService", "Player error encountered: ${error.errorCodeName}")
                // Other errors keep the controller's existing bounded recovery; no service retry loop.
            }
        })

        // 4. PendingIntent to reopen WavTape UI on notification click
        val activityIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            activityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 5. MediaLibrarySession Setup for Phone, Tablet, and Android Auto Head Units
        mediaLibrarySession = MediaLibrarySession.Builder(this, JamGuardingForwardingPlayer(player), CustomMediaLibrarySessionCallback())
            .setSessionActivity(pendingIntent)
            .setBitmapLoader(SessionArtworkLoader(this, serviceScope, trackForMetadata = { metadata ->
                if (android.os.Looper.myLooper() == player.applicationLooper && metadata == player.mediaMetadata)
                    player.currentMediaItem?.let { currentPolicyTrack(player, it) }
                else null
            }))
            .build()
        val library = requireNotNull(mediaLibrarySession)
        serviceScope.launch {
            com.example.playback.WavTapeConnect.sdk.collect { sdk ->
                if (sdk != null && castTransfer == null) {
                    castTransfer = com.example.playback.CastPlaybackTransfer(this@MusicService, sdk, library, player, serviceScope,
                        policy = { networkQuality.sourcePolicy.value }, resolve = ::resolveQueuedSource) {
                        crossfade?.cancelTransition()
                    }
                }
            }
        }
        _liveSession.value = true
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        return mediaLibrarySession
    }

    private fun publishSignalSource(item: MediaItem?) {
        if (castTransfer?.active == true) return
        if (item == null) return
        val uri = item.localConfiguration?.uri ?: return
        if (item.mediaMetadata.extras?.getBoolean("lossless_upgrade_pending") == true ||
            item.mediaMetadata.extras?.getBoolean("source_transition_pending") == true) return
        val host = uri.host.orEmpty()
        if (host == "archive.org" || host.endsWith(".archive.org")) {
            val signal = com.example.playback.AudioSignalPath.state.value
            if (signal.trackId != item.mediaId || signal.streamUri != uri.toString() || !signal.quality.verified) {
                // An installed/authorized URL is not an active decoded source yet.
                // READY plus the matching native audio Format publishes the provider.
                com.example.playback.AudioSignalPath.source(item.mediaId, "Unknown", uri = uri.toString())
                return
            }
        }
        publishSignalSource(item, uri)
    }

    private fun publishSignalSource(item: MediaItem, uri: Uri, format: Format? = null, bitrate: Int = 0) {
        val host = uri.host.orEmpty()
        val provider = when {
            com.example.data.remote.StreamingAddons.providerName(uri.toString()) != null ->
                com.example.data.remote.StreamingAddons.providerName(uri.toString()).orEmpty()
            YouTubeAudioStreamService.isYouTubeAudio(item.mediaId, uri.toString()) -> "YouTube Music"
            host == "archive.org" || host.endsWith(".archive.org") -> "Internet Archive"
            host == "saavncdn.com" || host.endsWith(".saavncdn.com") -> "JioSaavn"
            uri.scheme in setOf("file", "content", "xtreme-offline") -> "Local audio"
            else -> item.mediaMetadata.extras?.getString("media_source").orEmpty().ifBlank { "Audio stream" }
        }
        val sourceId = com.example.playback.SourceTransitionOrigin.sourceId(item.mediaId, uri, networkQuality.sourcePolicy.value).orEmpty()
        val bookmark = item.mediaMetadata.extras?.takeIf { it.getString("enhancer_origin_track") == item.mediaId }
        val originalSourceId = bookmark?.getString("enhancer_origin_id").orEmpty()
        val originalUri = bookmark?.getString("enhancer_origin_uri").orEmpty()
        val originalPolicyKey = bookmark?.getString("enhancer_origin_policy").orEmpty()
        if (format == null) com.example.playback.AudioSignalPath.source(item.mediaId, provider, sourceId, originalSourceId, uri.toString(), originalUri, originalPolicyKey)
        else com.example.playback.AudioSignalPath.verifiedSource(item.mediaId, provider, format, bitrate, sourceId, originalSourceId, uri.toString(),
            verifiedDecoderName.takeIf { verifiedDecoderId == item.mediaId && verifiedDecoderUri == uri }, originalUri, originalPolicyKey)
    }

    private fun publishVerifiedSignal() {
        val player = exoPlayer ?: return
        val item = player.currentMediaItem ?: return
        val uri = item.localConfiguration?.uri ?: return
        if (player.playbackState != Player.STATE_READY) return
        // The early input-format event may belong to a read-ahead period and
        // correctly be rejected. READY/current selected audio is a second, native
        // confirmation point, including decoder reuse and lazily resolved queues.
        val recovered = verifiedSignalFormat == null || item.mediaId != verifiedSignalId || uri != verifiedSignalUri
        if (recovered) {
            val active = player.audioFormat?.takeIf { it.sampleMimeType?.startsWith("audio/") == true } ?: return
            if (!player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) return
            verifiedSignalId = item.mediaId; verifiedSignalUri = uri; verifiedSignalFormat = active
            verifiedSignalBitrate = audioInputQuality(item, active).bitrateKbps
        }
        val format = verifiedSignalFormat ?: return
        publishSignalSource(item, uri, format, verifiedSignalBitrate)
        if (recovered) updateActualAudioProperties(player, item,
            actualAudioProperties(item, format, audioInputQuality(item, format), com.example.playback.AudioSignalPath.state.value.source,
                invalidLossless = item.mediaMetadata.extras?.getBoolean("isLossless") == true &&
                    com.example.playback.StreamQualityBadge.from(format).let { it.codec.isNotBlank() && !it.lossless }), replaceItem = false)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        checkpoint()
        serviceScope.launch {
            try { com.example.data.repository.ListeningStatsRepository.flushJournalExisting() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: java.io.IOException) { android.util.Log.w("MusicService", "Listening checkpoint could not be made durable", error) }
            finally {
                try { PlaybackSessionStore.awaitCheckpoint() }
                finally { super@MusicService.onTaskRemoved(rootIntent) }
            }
        }
    }

    override fun onDestroy() {
        com.example.playback.AdaptiveAudioInput.select(null, null)
        exoPlayer?.currentMediaItem?.mediaId?.let { app.repository.cancelLosslessDiscovery(it, archiveSelectionVersion) }
        PlaybackDiagnostics.markStartup(audioStartupTrace, StartupStage.CANCELLED)
        volumeObserver?.let(contentResolver::unregisterContentObserver)
        volumeObserver = null
        _liveSession.value = false
        nativePlaybackProgress = null
        recoveringAudioTrackId = null
        checkpoint()
        listeningClock.update(null, false, android.os.SystemClock.elapsedRealtime(), System.currentTimeMillis(), advancing = false)
        checkpointJob?.cancel()
        connectionScrobbler.close()
        if (youtubeHistorySync.isInitialized()) youtubeHistorySync.value.close()
        nextAudioPrefetcher?.close(); nextAudioPrefetcher = null
        castTransfer?.close(); castTransfer = null
        crossfade?.close(); crossfade = null
        jioFallback?.cancel(); jioFallback = null
        serviceScope.cancel()
        exoPlayer?.let(com.example.playback.SleepTimerManager::detach)
        com.example.playback.AudioEffectsManager.detachAudioSession()
        mediaLibrarySession?.run {
            player.release()
            release()
            mediaLibrarySession = null
        }
        exoPlayer = null
        com.example.playback.ActiveAudioAddress.publish(null)
        com.example.playback.AudioSignalPath.reset()
        YouTubeAudioStreamService.releaseResources()
        super.onDestroy()
    }

    private inner class JamGuardingForwardingPlayer(delegate: Player) :
        androidx.media3.common.ForwardingPlayer(delegate) {

        private fun gateOrRun(actionLabel: String, onAllowed: () -> Unit, onInactive: () -> Unit) {
            when (com.example.jam.JamMediaSessionGate.evaluateTransportCommand()) {
                com.example.jam.JamSessionDecision.ALLOW -> onInactive()
                com.example.jam.JamSessionDecision.DENY_HOST_ONLY ->
                    com.example.jam.JamMediaSessionGate.notifyPermissionBlocked(actionLabel)
                com.example.jam.JamSessionDecision.ROUTED_TO_JAM -> onAllowed()
            }
        }

        private fun blockQueueMutationDuringJam(onInactive: () -> Unit) {
            when (com.example.jam.JamMediaSessionGate.evaluateTransportCommand()) {
                com.example.jam.JamSessionDecision.ALLOW -> onInactive()
                com.example.jam.JamSessionDecision.DENY_HOST_ONLY ->
                    com.example.jam.JamMediaSessionGate.notifyPermissionBlocked("change tracks")
                com.example.jam.JamSessionDecision.ROUTED_TO_JAM ->
                    com.example.jam.JamMediaSessionGate.notifyPermissionBlocked("replace the queue directly")
            }
        }

        override fun play() = gateOrRun(
            "control playback",
            onAllowed = { com.example.jam.JamMediaSessionGate.dispatchPlay(wrappedPlayer.currentPosition) },
            onInactive = { super.play() }
        )

        override fun pause() = gateOrRun(
            "control playback",
            onAllowed = { com.example.jam.JamMediaSessionGate.dispatchPause(wrappedPlayer.currentPosition) },
            onInactive = { super.pause() }
        )

        override fun setPlayWhenReady(playWhenReady: Boolean) = gateOrRun(
            "control playback",
            onAllowed = {
                if (playWhenReady) com.example.jam.JamMediaSessionGate.dispatchPlay(wrappedPlayer.currentPosition)
                else com.example.jam.JamMediaSessionGate.dispatchPause(wrappedPlayer.currentPosition)
            },
            onInactive = { super.setPlayWhenReady(playWhenReady) }
        )

        override fun stop() = gateOrRun(
            "control playback",
            onAllowed = { com.example.jam.JamMediaSessionGate.dispatchPause(wrappedPlayer.currentPosition) },
            onInactive = { super.stop() }
        )

        override fun seekTo(positionMs: Long) = gateOrRun(
            "seek",
            onAllowed = { com.example.jam.JamMediaSessionGate.dispatchSeekTo(positionMs) },
            onInactive = { super.seekTo(positionMs) }
        )

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) = gateOrRun(
            "seek",
            onAllowed = {
                if (mediaItemIndex == wrappedPlayer.currentMediaItemIndex) {
                    com.example.jam.JamMediaSessionGate.dispatchSeekTo(positionMs)
                } else {
                    com.example.jam.JamMediaSessionGate.notifyPermissionBlocked("change tracks")
                }
            },
            onInactive = { super.seekTo(mediaItemIndex, positionMs) }
        )

        override fun seekToDefaultPosition() = gateOrRun(
            "seek",
            onAllowed = { com.example.jam.JamMediaSessionGate.dispatchSeekTo(0L) },
            onInactive = { super.seekToDefaultPosition() }
        )

        override fun seekToDefaultPosition(mediaItemIndex: Int) = gateOrRun(
            "seek",
            onAllowed = {
                if (mediaItemIndex == wrappedPlayer.currentMediaItemIndex) {
                    com.example.jam.JamMediaSessionGate.dispatchSeekTo(0L)
                } else {
                    com.example.jam.JamMediaSessionGate.notifyPermissionBlocked("change tracks")
                }
            },
            onInactive = { super.seekToDefaultPosition(mediaItemIndex) }
        )

        override fun seekForward() = gateOrRun(
            "seek",
            onAllowed = {
                val target = (wrappedPlayer.currentPosition + wrappedPlayer.seekForwardIncrement).coerceAtLeast(0L)
                com.example.jam.JamMediaSessionGate.dispatchSeekTo(target)
            },
            onInactive = { super.seekForward() }
        )

        override fun seekBack() = gateOrRun(
            "seek",
            onAllowed = {
                val target = (wrappedPlayer.currentPosition - wrappedPlayer.seekBackIncrement).coerceAtLeast(0L)
                com.example.jam.JamMediaSessionGate.dispatchSeekTo(target)
            },
            onInactive = { super.seekBack() }
        )

        override fun seekToNext() = gateOrRun(
            "skip",
            onAllowed = { com.example.jam.JamMediaSessionGate.dispatchSkipNext() },
            onInactive = { super.seekToNext() }
        )

        override fun seekToNextMediaItem() = gateOrRun(
            "skip",
            onAllowed = { com.example.jam.JamMediaSessionGate.dispatchSkipNext() },
            onInactive = { super.seekToNextMediaItem() }
        )

        override fun seekToPrevious() = gateOrRun(
            "control playback",
            onAllowed = { com.example.jam.JamMediaSessionGate.dispatchSkipPrevious(wrappedPlayer.currentPosition) },
            onInactive = { super.seekToPrevious() }
        )

        override fun seekToPreviousMediaItem() = gateOrRun(
            "control playback",
            onAllowed = { com.example.jam.JamMediaSessionGate.dispatchSkipPrevious(wrappedPlayer.currentPosition) },
            onInactive = { super.seekToPreviousMediaItem() }
        )

        override fun setMediaItem(mediaItem: MediaItem) = blockQueueMutationDuringJam { super.setMediaItem(mediaItem) }
        override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) =
            blockQueueMutationDuringJam { super.setMediaItem(mediaItem, startPositionMs) }
        override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) =
            blockQueueMutationDuringJam { super.setMediaItem(mediaItem, resetPosition) }
        override fun setMediaItems(mediaItems: MutableList<MediaItem>) =
            blockQueueMutationDuringJam { super.setMediaItems(mediaItems) }
        override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) =
            blockQueueMutationDuringJam { super.setMediaItems(mediaItems, resetPosition) }
        override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) =
            blockQueueMutationDuringJam { super.setMediaItems(mediaItems, startIndex, startPositionMs) }
        override fun addMediaItem(mediaItem: MediaItem) = blockQueueMutationDuringJam { super.addMediaItem(mediaItem) }
        override fun addMediaItem(index: Int, mediaItem: MediaItem) =
            blockQueueMutationDuringJam { super.addMediaItem(index, mediaItem) }
        override fun addMediaItems(mediaItems: MutableList<MediaItem>) =
            blockQueueMutationDuringJam { super.addMediaItems(mediaItems) }
        override fun addMediaItems(index: Int, mediaItems: MutableList<MediaItem>) =
            blockQueueMutationDuringJam { super.addMediaItems(index, mediaItems) }
        override fun replaceMediaItem(index: Int, mediaItem: MediaItem) =
            blockQueueMutationDuringJam { super.replaceMediaItem(index, mediaItem) }
        override fun replaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: MutableList<MediaItem>) =
            blockQueueMutationDuringJam { super.replaceMediaItems(fromIndex, toIndex, mediaItems) }
        override fun removeMediaItem(index: Int) = blockQueueMutationDuringJam { super.removeMediaItem(index) }
        override fun removeMediaItems(fromIndex: Int, toIndex: Int) =
            blockQueueMutationDuringJam { super.removeMediaItems(fromIndex, toIndex) }
        override fun moveMediaItem(currentIndex: Int, newIndex: Int) =
            blockQueueMutationDuringJam { super.moveMediaItem(currentIndex, newIndex) }
        override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) =
            blockQueueMutationDuringJam { super.moveMediaItems(fromIndex, toIndex, newIndex) }
        override fun clearMediaItems() = blockQueueMutationDuringJam { super.clearMediaItems() }
    }

    private inner class CustomMediaLibrarySessionCallback : MediaLibrarySession.Callback {
        override fun onMediaButtonEvent(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: Intent): Boolean {
            val key = androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT,
                android.view.KeyEvent::class.java)
            if (controllerInfo.uid == android.os.Process.SYSTEM_UID && controllerInfo.isTrusted && session.player.isPlaying &&
                key?.action == android.view.KeyEvent.ACTION_DOWN && key.flags and android.view.KeyEvent.FLAG_FROM_SYSTEM != 0 &&
                key.keyCode in android.view.KeyEvent.KEYCODE_VOLUME_UP..android.view.KeyEvent.KEYCODE_VOLUME_DOWN) {
                return com.example.playback.nativeaudio.UsbVolumeIntent.stepHardware(key.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP)
            }
            if (key != null && com.example.jam.JamMediaSessionGate.isActive) {
                val player = exoPlayer ?: session.player
                val consumed = com.example.jam.JamMediaSessionGate.handleMediaKeyEvent(
                    keyCode = key.keyCode,
                    isActionDown = key.action == android.view.KeyEvent.ACTION_DOWN,
                    isCurrentlyPlaying = player.isPlaying || player.playWhenReady,
                    currentPositionMs = player.currentPosition.coerceAtLeast(0L),
                    seekForwardIncrementMs = player.seekForwardIncrement,
                    seekBackIncrementMs = player.seekBackIncrement
                )
                if (consumed) return true
            }
            return false
        }

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val fromApp = controller.uid == applicationInfo.uid
            val trusted = controller.isTrusted
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(librarySessionCommands(fromApp, trusted))
                .setAvailablePlayerCommands(if (fromApp || trusted) MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                    else externalPlaybackCommands)
                .build()
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            if (com.example.jam.JamMediaSessionGate.isActive) {
                return future {
                    if (!com.example.jam.JamMediaSessionGate.canControlPlayback) {
                        com.example.jam.JamMediaSessionGate.notifyPermissionBlocked("control playback")
                        return@future MediaSession.MediaItemsWithStartPosition(
                            emptyList(), C.INDEX_UNSET, C.TIME_UNSET
                        )
                    }
                    // Never replace an active Jam session with the persisted offline queue.
                    currentQueueForResumption() ?: MediaSession.MediaItemsWithStartPosition(
                        emptyList(), C.INDEX_UNSET, C.TIME_UNSET
                    )
                }
            }
            val resumingGeneration = queueGeneration
            return future {
                currentQueueForResumption()?.let { return@future it }
                val saved = PlaybackSessionStore.restore(this@MusicService, userRequested = true)
                val ceiling = withContext(AppDispatchers.Io) { networkQuality.snapshot().effectiveCeiling.maxBitrateBps }
                val restoredItems = withContext(AppDispatchers.CpuBounded) {
                    saved?.queueForRestore().orEmpty().map { NetworkAudioQualityPolicy.constrain(it, ceiling) }
                }
                // A new local selection or queue mutation supersedes this disk restore.
                // Return the current queue instead of installing an older saved song.
                if (queueGeneration != resumingGeneration) {
                    currentQueueForResumption() ?: MediaSession.MediaItemsWithStartPosition(
                        emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
                } else MediaSession.MediaItemsWithStartPosition(restoredItems,
                    saved?.index ?: C.INDEX_UNSET, saved?.positionMs ?: C.TIME_UNSET)
            }
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val rootExtras = Bundle().apply {
                putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
                putBoolean("androidx.media.contentstyle.SUPPORTED", true)
                putInt("androidx.media.contentstyle.CONTENT_STYLE_BROWSABLE_HINT", 1) // Grid
                putInt("androidx.media.contentstyle.CONTENT_STYLE_PLAYABLE_HINT", 2) // List
                putInt("androidx.media.contentstyle.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_BROWSABLE", 1)
                putInt("androidx.media.contentstyle.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_PLAYABLE", 2)
            }
            val libraryParams = LibraryParams.Builder()
                .setExtras(rootExtras)
                .setOffline(false)
                .setRecent(false)
                .setSuggested(false)
                .build()

            val rootItem = MediaItem.Builder()
                .setMediaId(ROOT_MEDIA_ID)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setTitle("WavTape Library")
                        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                        .setExtras(rootExtras)
                        .build()
                )
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(rootItem, libraryParams))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            return when (parentId) {
                ROOT_MEDIA_ID -> {
                    // Android Auto Root Browsable Menu Categories
                    val categories = listOf(
                        createBrowsableCategory("category_driving", "Highway Driving Beats", "Optimized acoustic mixes for car cabins"),
                        createBrowsableCategory("category_recommended", "Recommended For You", "Top smart autoplay picks"),
                        createBrowsableCategory("category_punjabi", "Punjabi Hits", "Sidhu, Karan Aujla, Diljit, AP Dhillon"),
                        createBrowsableCategory("category_bollywood", "Bollywood & Hindi", "Arijit Singh, Shreya Ghoshal, Atif Aslam"),
                        createBrowsableCategory("category_pop", "English & Global Pop", "The Weeknd, Dua Lipa, Ed Sheeran"),
                        createBrowsableCategory("category_synthwave", "Synthwave & Electronic", "320kbps High Octane Driving Beats"),
                        createBrowsableCategory("category_chill", "Chillhop & Lo-Fi", "Relaxing driving sounds & lo-fi grooves"),
                        createBrowsableCategory("category_all", "All Songs", "Full catalog of tracks")
                    )
                    Futures.immediateFuture(LibraryResult.ofItemList(categories, params))
                }

                else -> future {
                    val tracks = getTracksForCategory(parentId)
                    withContext(AppDispatchers.CpuBounded) {
                        LibraryResult.ofItemList(paginate(tracks, page, pageSize).map { it.toMediaItem() }, params)
                    }
                }
            }
        }

        private suspend fun getTracksForCategory(categoryId: String): List<MusicTrack> = withContext(AppDispatchers.CpuBounded) {
            val records = withContext(AppDispatchers.Database) { app.database.musicDao().getAllTracksSync() }
                .filter { realTrack(it.toMusicTrack()) }
                .sortedWith(compareByDescending<TrackEntity> { it.isLiked }.thenByDescending { it.lastPlayedAt }.thenByDescending { it.addedAt })
            val tracks = records.map { it.toMusicTrack() }
            fun has(track: MusicTrack, vararg words: String) = words.any { word ->
                (word.length > 2 && track.genre.contains(word, true)) || track.language.equals(word, true)
            }
            when (categoryId) {
                "category_all" -> tracks
                "category_driving" -> tracks.filter { has(it, "synth", "electronic", "rock", "punjabi") }
                "category_punjabi" -> tracks.filter { has(it, "punjabi", "pa") }
                "category_bollywood" -> tracks.filter { has(it, "bollywood", "hindi", "hi") }
                "category_pop" -> tracks.filter { has(it, "pop", "rock", "english", "en") }
                "category_synthwave" -> tracks.filter { has(it, "synth", "electronic") }
                "category_chill" -> tracks.filter { has(it, "chill", "ambient", "jazz", "lo-fi") }
                "category_recommended" -> {
                    val discoveries = try { app.repository.getYtmQuickPicks(30) }
                        catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
                    (discoveries + records.filter { it.isLiked || it.lastPlayedAt > 0L }.map { it.toMusicTrack() })
                        .filter(::realTrack).distinctBy { it.id }
                }
                else -> emptyList()
            }
        }

        private suspend fun searchTracks(query: String, requestedPage: Int = 1): List<MusicTrack> = withContext(AppDispatchers.Io) {
            if (query.isBlank()) return@withContext emptyList()
            val records = withContext(AppDispatchers.Database) { app.database.musicDao().getAllTracksSync() }
            val local = withContext(AppDispatchers.CpuBounded) { records.map { it.toMusicTrack() }.filter {
                realTrack(it) && CatalogNames.score(query, it.title, listOf(it.artist, it.album, it.genre, it.language)) > 0
            }
            }
            val remote = mutableListOf<MusicTrack>()
            for (providerPage in 1..requestedPage.coerceIn(1, 10)) {
                val result = try { app.repository.catalogBrowser.search(query, "Tracks", providerPage) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { break }
                remote.addAll(result.tracks)
                if (result.nextPage == null) break
            }
            for (track in remote) {
                if (app.database.musicDao().getTrackById(track.id) == null)
                    app.database.musicDao().mergeTrackMetadata(TrackEntity.fromMusicTrack(track))
            }
            withContext(AppDispatchers.CpuBounded) { (local + remote).filter(::realTrack).distinctBy { it.id }
                .sortedByDescending { CatalogNames.score(query, it.title, listOf(it.artist, it.album)) } }
        }

        private fun createBrowsableCategory(id: String, title: String, subtitle: String): MediaItem {
            val extras = Bundle().apply {
                putInt("androidx.media.contentstyle.CONTENT_STYLE_BROWSABLE_HINT", 1)
                putInt("androidx.media.contentstyle.CONTENT_STYLE_PLAYABLE_HINT", 2)
            }
            return MediaItem.Builder()
                .setMediaId(id)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setTitle(title)
                        .setSubtitle(subtitle)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                        .setExtras(extras)
                        .build()
                )
                .build()
        }

        private fun com.example.data.model.MusicTrack.toMediaItem(): MediaItem {
            val local = com.example.data.model.isLocalRecording(id)
            val uri = if (local) localRecordingReference(id) else Uri.parse(YouTubeAudioStreamService.playbackUri(id, audioUrl))
            val extras = Bundle().apply {
                putInt("androidx.media.contentstyle.CONTENT_STYLE_PLAYABLE_HINT", 2)
                putString("media_source", source)
                putBoolean("recommendation_only", recommendationOnly)
                putInt("bitrate", bitrateKbps)
                putString("qualityBadge", qualityBadge)
                putString("genre", genre)
                putLong("duration", durationMs)
                putBoolean("isLiked", isLiked); putBoolean("isLossless", isLossless)
                putString("singers", singers); putString("writer", writer)
                putStringArrayList("primaryArtists", ArrayList(primaryArtists))
                putString(
                    "artistCredits",
                    com.example.data.repository.CanonicalArtistIdentity.encodeTrackCredits(artistCredits, id)
                )
                putString("language", language); putString("year", year); putString("isrc", isrc)
            }
            return MediaItem.Builder()
                .setMediaId(id)
                .setUri(uri)
                .setMimeType(if (local) null else com.example.data.remote.StreamingAddons.mime(audioUrl))
                .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(title)
                        .setArtist(artist)
                        .setAlbumTitle(album)
                        .setGenre(genre)
                        .setArtworkUri(if (local) null else Uri.parse(coverUrl))
                        .setIsBrowsable(false)
                        .setIsPlayable(true)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                        .setExtras(extras)
                        .build()
                )
                .build()
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> {
            return future {
                val tracks = searchTracks(query.trim())
                session.notifySearchResultChanged(browser, query, tracks.size, params)
                LibraryResult.ofVoid(params)
            }
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = future {
            val needed = ((page.coerceAtLeast(0).toLong() + 1L) * pageSize.coerceIn(1, 100)).coerceAtMost(100L)
            val tracks = searchTracks(query.trim(), ((needed + 9L) / 10L).toInt())
            withContext(AppDispatchers.CpuBounded) {
                LibraryResult.ofItemList(paginate(tracks, page, pageSize).map { it.toMediaItem() }, params)
            }
        }

        private fun getCategoryById(id: String): MediaItem? {
            return when (id) {
                "category_driving" -> createBrowsableCategory("category_driving", "Highway Driving Beats", "Optimized acoustic mixes for car cabins")
                "category_recommended" -> createBrowsableCategory("category_recommended", "Recommended For You", "Top smart autoplay picks")
                "category_punjabi" -> createBrowsableCategory("category_punjabi", "Punjabi Hits", "Sidhu, Karan Aujla, Diljit, AP Dhillon")
                "category_bollywood" -> createBrowsableCategory("category_bollywood", "Bollywood & Hindi", "Arijit Singh, Shreya Ghoshal, Atif Aslam")
                "category_pop" -> createBrowsableCategory("category_pop", "English & Global Pop", "The Weeknd, Dua Lipa, Ed Sheeran")
                "category_synthwave" -> createBrowsableCategory("category_synthwave", "Synthwave & Electronic", "320kbps High Octane Driving Beats")
                "category_chill" -> createBrowsableCategory("category_chill", "Chillhop & Lo-Fi", "Relaxing driving sounds & lo-fi grooves")
                "category_all" -> createBrowsableCategory("category_all", "All Songs", "Full catalog of tracks")
                else -> null
            }
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (mediaId == ROOT_MEDIA_ID) {
                return onGetLibraryRoot(session, browser, null)
            }
            val category = getCategoryById(mediaId)
            if (category != null) {
                return Futures.immediateFuture(LibraryResult.ofItem(category, null))
            }
            return future {
                val record = withContext(AppDispatchers.Database) { app.database.musicDao().getTrackById(mediaId) }
                withContext(AppDispatchers.CpuBounded) {
                    val track = record?.toMusicTrack()
                    if (track != null && realTrack(track)) LibraryResult.ofItem(track.toMediaItem(), null)
                    else LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                }
            }
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            if (controller.uid != applicationInfo.uid) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
            }
            if (customCommand.customAction == COMMAND_SET_EQUALIZER) {
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand.customAction == COMMAND_SET_OUTPUT_DEVICE) {
                val deviceId = args.getInt("device_id", -1)
                return future {
                    if (castTransfer?.active == true) com.example.playback.WavTapeConnect.disconnect()
                    crossfade?.outputRouteChanging()
                    com.example.playback.AudioDeviceManager.routeDevice(this@MusicService, deviceId, exoPlayer)
                    SessionResult(SessionResult.RESULT_SUCCESS)
                }
            }
            if (customCommand.customAction == COMMAND_JAM_APPLY) {
                val player = exoPlayer
                    ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
                return Futures.immediateFuture(applyJamCommandOnPlayer(player, args))
            }
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        }

        private fun applyJamCommandOnPlayer(player: ExoPlayer, args: Bundle): SessionResult {
            return try {
                when (args.getString("action")) {
                    "apply_batch" -> {
                        val batch = com.example.jam.JamMediaSessionGate.takePendingBatch()
                            ?: return SessionResult(SessionResult.RESULT_SUCCESS)
                        queueGeneration++
                        batch.repeatMode?.let { player.repeatMode = it }
                        batch.shuffleModeEnabled?.let { player.shuffleModeEnabled = it }
                        batch.playbackRate?.let { rate ->
                            val safeRate = rate.coerceIn(0.5f, 2.0f)
                            if (kotlin.math.abs(player.playbackParameters.speed - safeRate) > 0.01f) {
                                player.playbackParameters = PlaybackParameters(safeRate)
                            }
                        }
                        if (batch.items.isEmpty()) {
                            player.stop()
                            player.clearMediaItems()
                        } else {
                            val safeIndex = batch.startIndex.coerceIn(0, batch.items.lastIndex)
                            val safePos = batch.startPositionMs.coerceAtLeast(0L)
                            player.setMediaItems(batch.items, safeIndex, safePos)
                            player.prepare()
                            if (batch.playImmediately) player.play() else player.pause()
                        }
                    }

                    "clear_jam" -> {
                        queueGeneration++
                        player.stop()
                        player.clearMediaItems()
                    }

                    "set_playing" -> {
                        if (args.containsKey("playback_rate")) {
                            val safeRate = args.getFloat("playback_rate", 1f).coerceIn(0.5f, 2.0f)
                            if (kotlin.math.abs(player.playbackParameters.speed - safeRate) > 0.01f) {
                                player.playbackParameters = PlaybackParameters(safeRate)
                            }
                        }
                        if (args.containsKey("position_ms")) {
                            player.seekTo(args.getLong("position_ms", 0L).coerceAtLeast(0L))
                        }
                        val playing = args.getBoolean("playing", false)
                        if (playing) {
                            com.example.playback.resumeCurrentPlayback(player)
                        } else if (player.isPlaying || player.playWhenReady) {
                            player.pause()
                        }
                    }

                    "seek" -> {
                        player.seekTo(args.getLong("position_ms", 0L).coerceAtLeast(0L))
                    }

                    "set_speed" -> {
                        val safeRate = args.getFloat("playback_rate", 1f).coerceIn(0.5f, 2.0f)
                        if (kotlin.math.abs(player.playbackParameters.speed - safeRate) > 0.01f) {
                            player.playbackParameters = PlaybackParameters(safeRate)
                        }
                    }

                    else -> return SessionResult(SessionError.ERROR_BAD_VALUE)
                }
                SessionResult(SessionResult.RESULT_SUCCESS)
            } catch (e: Exception) {
                android.util.Log.w("MusicService", "Jam command apply failed: ${e.message}")
                SessionResult(SessionError.ERROR_UNKNOWN)
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            // In-app selections already carry their resolved URI and exact metadata.
            // Install them immediately so prepare/play cannot race a deferred set
            // against playback resumption of the previous saved session.
            val fromApp = controller.uid == applicationInfo.uid
            val trustedController = controller.isTrusted
            if (!fromApp && !trustedController) {
                return Futures.immediateFailedFuture(SecurityException("Controller cannot replace the playback queue"))
            }
            if (com.example.jam.JamMediaSessionGate.isActive) {
                val message = if (!com.example.jam.JamMediaSessionGate.canControlPlayback) {
                    com.example.jam.JamMediaSessionGate.notifyPermissionBlocked("change tracks")
                    "Only the host or co-host can change tracks in Host Only mode."
                } else {
                    com.example.jam.JamMediaSessionGate.notifyPermissionBlocked("replace the queue directly")
                    "Use WavTape Jam controls to change or queue tracks during a Jam session."
                }
                return Futures.immediateFailedFuture(IllegalStateException(message))
            }
            if (castTransfer?.active == true) {
                val castItems = castTransfer?.addedItems(mediaItems) ?: return Futures.immediateFailedFuture(
                    IllegalArgumentException("This track isn't available on the Cast receiver"))
                return Futures.immediateFuture(castItems.toMutableList())
            }
            val policy = networkQuality.sourcePolicy.value
            if (fromApp && mediaItems.all {
                    !it.mediaId.startsWith("category_") && acceptsPreparedAppItem(it, policy)
                }) {
                queueGeneration++
                return Futures.immediateFuture(mediaItems)
            }
            val searchGeneration = if (mediaItems.any { it.requestMetadata.searchQuery != null }) ++queueGeneration else null
            return future {
                val prepared = withContext(AppDispatchers.CpuBounded) {
                    val items = mutableListOf<LibrarySelection>()
                    for (item in mediaItems) {
                        val query = item.requestMetadata.searchQuery
                        if (query != null) {
                            val selected = searchTracks(query.trim().take(512)).firstOrNull()
                                ?: throw IllegalArgumentException("No matching recording was found for this search")
                            items.add(LibrarySelection(selected.toMediaItem(), fromApp = true))
                        } else if (item.mediaId.startsWith("category_")) {
                            val tracks = getTracksForCategory(item.mediaId)
                            items.addAll(withContext(AppDispatchers.CpuBounded) {
                                tracks.take(100).map { LibrarySelection(it.toMediaItem(), fromApp = true) }
                            })
                        } else if (!fromApp && item.mediaMetadata.extras?.let {
                            it.containsKey("session_restore_token") || it.containsKey("restored_queue_item")
                        } == true) {
                            val extras = Bundle(item.mediaMetadata.extras ?: Bundle()).apply {
                                listOf("session_restore_token", "session_order", "session_shuffle", "session_repeat",
                                    "restored_queue_item").forEach(::remove)
                            }
                            items.add(LibrarySelection(item.buildUpon().setMediaMetadata(
                                item.mediaMetadata.buildUpon().setExtras(extras).build()).build(), false))
                        } else items.add(LibrarySelection(item, fromApp))
                    }
                    val expandingCategory = mediaItems.any { it.mediaId.startsWith("category_") }
                    coroutineScope {
                        val slots = kotlinx.coroutines.sync.Semaphore(3)
                        items.map { selection -> async(AppDispatchers.Io) {
                            slots.acquire()
                            try {
                                val item = selection.item
                                if (fromApp && acceptsPreparedAppItem(item, networkQuality.sourcePolicy.value)) return@async item
                                val known = app.database.musicDao().getTrackById(item.mediaId)?.toMusicTrack()
                                if (known != null && com.example.data.model.isLocalRecording(known.id)) known.toMediaItem()
                                else if (known != null && realTrack(known)) {
                                    resolveQueuedSource(known.copy(recommendationOnly =
                                        item.mediaMetadata.extras?.getBoolean("recommendation_only", false) == true).toMediaItem())
                                } else if (permitsControllerSource(item, selection.fromApp, trustedController)) item
                                else throw IllegalArgumentException("No real track found for this media ID")
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { if (expandingCategory) null else throw e }
                            finally { slots.release() }
                        } }.awaitAll().filterNotNull().toMutableList().also {
                            if (it.isEmpty() && items.isNotEmpty()) throw IllegalArgumentException("No playable tracks are available in this category")
                        }
                    }
                }
                // Resume on the application looper and complete the future in this
                // same turn so a stale search cannot win between dispatcher hops.
                if (searchGeneration != null && searchGeneration != queueGeneration)
                    throw CancellationException("Superseded media search")
                prepared
            }
        }

    }

    companion object {
        private val SAAVN_AUDIO_RATE = Regex("_(320|160|96|48)\\.(?:mp4|m4a)$", RegexOption.IGNORE_CASE)
        private val ACTUAL_AUDIO_KEYS = setOf("audio_codec", "audio_codecs", "audio_mime_type", "bitrate", "sample_rate",
            "bit_depth", "isLossless", "media_source", "audio_actual", "qualityBadge", "lossless_invalid")
        @Volatile internal var recoveringAudioTrackId: String? = null
            private set
        private val _liveSession = kotlinx.coroutines.flow.MutableStateFlow(false)
        internal val liveSession: kotlinx.coroutines.flow.StateFlow<Boolean> = _liveSession
        // Read only on the player's application looper by the existing foreground
        // ticker. MediaController extrapolates up to three seconds between IPC samples.
        @Volatile internal var nativePlaybackProgress: (() -> com.example.playback.PlaybackPositionClock.ServiceSample?)? = null
            private set
        const val COMMAND_SET_EQUALIZER = "com.example.COMMAND_SET_EQUALIZER"
        const val COMMAND_SET_OUTPUT_DEVICE = "com.example.COMMAND_SET_OUTPUT_DEVICE"
        const val COMMAND_JAM_APPLY = "com.example.COMMAND_JAM_APPLY"
        const val ROOT_MEDIA_ID = "xtreme_media_root"
        private val externalStreamSchemes = setOf("http", "https", "xtreme-youtube")
        private val libraryCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
        private val appLibraryCommands = libraryCommands.buildUpon()
            .add(SessionCommand(COMMAND_SET_EQUALIZER, Bundle.EMPTY))
            .add(SessionCommand(COMMAND_SET_OUTPUT_DEVICE, Bundle.EMPTY))
            .add(SessionCommand(COMMAND_JAM_APPLY, Bundle.EMPTY))
            .build()
        private val externalPlaybackCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
            .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
            .remove(Player.COMMAND_SET_MEDIA_ITEM)
            .build()

        internal fun librarySessionCommands(fromApp: Boolean, trustedController: Boolean) = when {
            fromApp -> appLibraryCommands
            trustedController -> libraryCommands
            else -> MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
        }

        // Remote controllers browse our catalog. Only an app-owned item may
        // reference storage, downloads, or an internal signed stream.
        internal fun permitsControllerSource(item: MediaItem, fromApp: Boolean, trustedController: Boolean): Boolean {
            val scheme = item.localConfiguration?.uri?.scheme
            return (fromApp || trustedController && scheme in externalStreamSchemes) &&
                PlaybackSessionStore.isReal(item)
        }

        /** Inline add-on manifests are session transports, never durable queue URIs. */
        internal fun acceptsPreparedAppItem(item: MediaItem, policy: com.example.playback.PlaybackSourcePolicy): Boolean {
            if (PlaybackSessionStore.isReal(item)) return true
            val address = item.localConfiguration?.uri?.toString() ?: return false
            return item.mediaId.isNotBlank() && address.startsWith("data:application/dash+xml;base64,") &&
                item.mediaMetadata.extras?.getString("source_policy_key") == policy.key &&
                com.example.data.remote.StreamingAddons.isVerified(address, policy)
        }
    }
}
