package com.example.data.repository

import com.example.performance.AppDispatchers

import android.net.Uri
import com.example.data.model.MusicTrack
import com.example.data.remote.OnlineMusicApiService
import com.example.data.remote.InternetArchiveApiService
import com.example.data.remote.ArchiveFileEvidence
import com.example.data.remote.ArchiveFileKey
import com.example.data.remote.ArchiveRecordingIdentity
import com.example.data.remote.ArchivePlaybackEvents
import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.remote.YouTubeMusicApiService
import com.example.playback.AudioQuality
import com.example.playback.PlaybackSource
import com.example.playback.PlaybackSourceKind
import com.example.playback.PlaybackSourcePolicy
import com.example.playback.AudioQualityCeiling
import com.example.playback.PlaybackDiagnostics
import com.example.playback.SourceTransitionOrigin
import com.example.playback.startupSourcesFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.selects.select
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import java.io.IOException
import kotlin.coroutines.coroutineContext

class TrackUnavailableException(title: String, details: String? = null, val temporary: Boolean = true) :
    IOException(details ?: "No matching playable stream is available for '$title'.")

/** Quality-tier routing; every remote substitution must verify the same recording. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class StreamResolver(
    private val searchStandard: suspend (String, Boolean) -> List<MusicTrack> = { query, refresh ->
        OnlineMusicApiService.searchSongs(query, limit = 20, forceRefresh = refresh)
    },
    private val searchLossless: (suspend (String) -> List<MusicTrack>)? = null,
    private val fetchById: suspend (String, Boolean) -> MusicTrack? = { id, refresh ->
        OnlineMusicApiService.fetchSongDetails(id, refresh)
    },
    private val resolveYouTube: suspend (MusicTrack, AudioQuality, Boolean, Int) -> MusicTrack? = { track, quality, refresh, cap ->
        YouTubeMusicApiService.resolveAudio(track, quality, refresh, maxBitrateBps = cap)
    },
    private val searchYouTube: suspend (String) -> List<MusicTrack> = { query ->
        YouTubeMusicApiService.searchSongsPage(query, useInnerTubeX = true).tracks
    },
    private val supportsLossless: suspend (MusicTrack) -> Boolean = { track ->
        withContext(AppDispatchers.Io) {
            val path = Uri.parse(track.audioUrl).path.orEmpty().lowercase(java.util.Locale.ROOT)
            val mime = when {
                path.endsWith(".flac") -> androidx.media3.common.MimeTypes.AUDIO_FLAC
                path.endsWith(".m4a") -> androidx.media3.common.MimeTypes.AUDIO_ALAC
                else -> null
            }
            path.endsWith(".wav") || mime != null && runCatching {
                androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfos(mime, false, false).isNotEmpty()
            }.getOrDefault(false)
        }
    },
    private val verifyArchive: (suspend (MusicTrack) -> MusicTrack?)? = null,
    private val resolveAddon: suspend (PlaybackSource, MusicTrack, PlaybackSourcePolicy, Set<String>) -> MusicTrack? = { _, _, _, _ -> null },
    private val resolveBestQualityAddon: suspend (PlaybackSource, MusicTrack, PlaybackSourcePolicy, Set<String>) -> MusicTrack? = resolveAddon,
    private val ioDispatcher: CoroutineDispatcher = AppDispatchers.Io,
    private val findLossless: suspend (MusicTrack, Set<String>, () -> Boolean) -> InternetArchiveApiService.LosslessSearchPage =
        { request, excluded, allowed -> InternetArchiveApiService.findLosslessRecording(request, excluded, allowed) },
    private val lookupScope: CoroutineScope? = null,
    private val archiveAllowed: (PlaybackSourcePolicy) -> Boolean = { true },
    private val elapsedRealtime: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val cpuDispatcher: CoroutineDispatcher = AppDispatchers.CpuBounded
) {
    private class AttemptState : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<AttemptState>
        var reason: PlaybackDiagnostics.Reason? = null
        var stage = PlaybackDiagnostics.Stage.RESOLUTION
    }
    private data class CachedStream(val track: MusicTrack, val expiresAt: Long)
    private data class StreamKey(val id: String, val quality: AudioQuality, val recommendation: Boolean, val cap: Int,
        val recording: String, val policy: String?, val selectedArchiveUrl: String? = null,
        val preferredSource: String? = null, val currentOnly: Boolean = false, val manualUpgrade: Boolean = false,
        val bestQualityFirst: Boolean = false)
    private val archiveAttempts = LinkedHashMap<String, Long>()
    // Catalog identities outlive signed URLs. Playback re-extracts the transport
    // for these exact, previously verified cross-provider matches.
    private val providerMatches = android.util.LruCache<String, Pair<Long, MusicTrack>>(256)
    suspend fun hasRecentLosslessAttempt(track: MusicTrack): Boolean = withContext(cpuDispatcher) {
        val key = ArchiveRecordingIdentity.key(track)
        synchronized(archiveAttempts) { (archiveAttempts[key] ?: 0L) > android.os.SystemClock.elapsedRealtime() }
    }
    private val archiveMisses = LinkedHashMap<String, Long>()
    private class ArchiveReader(val allowed: () -> Boolean, val urgent: () -> Boolean)
    private class ArchiveFlight(val trackId: String, val policyKey: String,
        val result: Deferred<InternetArchiveApiService.LosslessSearchPage>) {
        val readers = mutableSetOf<ArchiveReader>()
        var retainedOwner: (() -> Boolean)? = null
    }
    private val archiveFlights = mutableMapOf<String, ArchiveFlight>()
    private val archiveVersions = LinkedHashMap<String, Long>(256, .75f, true)
    private var archiveVersion = 0L
    fun losslessDiscoveryVersion(trackId: String): Long = synchronized(archiveFlights) {
        archiveVersions.getOrPut(trackId) { ++archiveVersion }.also {
            while (archiveVersions.size > 256) archiveVersions.remove(archiveVersions.keys.first())
        }
    }
    fun isLosslessDiscoveryCurrent(trackId: String, version: Long): Boolean = synchronized(archiveFlights) {
        archiveVersions[trackId] == version
    }
    fun hasPendingLosslessDiscovery(trackId: String, policyKey: String): Boolean = synchronized(archiveFlights) {
        archiveFlights.values.any { it.trackId == trackId && it.policyKey == policyKey && it.result.isActive }
    }
    fun cancelLosslessDiscovery(trackId: String? = null, expectedVersion: Long? = null) {
        synchronized(archiveFlights) {
            if (trackId != null && expectedVersion != null && archiveVersions[trackId] != expectedVersion) return
            if (trackId == null) archiveVersions.clear()
            else {
                archiveVersions[trackId] = ++archiveVersion
                while (archiveVersions.size > 256) archiveVersions.remove(archiveVersions.keys.first())
            }
            val stale = archiveFlights.filterValues { trackId == null || it.trackId == trackId }
            stale.forEach { (key, flight) ->
                archiveFlights.remove(key)
                com.example.playback.LosslessDiagnostics.record(flight.trackId,
                    com.example.playback.LosslessDiagnostics.Reason.CANCELLED, "archive-selection-ended")
                flight.result.cancel()
            }
        }
    }
    fun cancelObsoleteLosslessDiscovery(trackId: String, activePolicyKey: String) = synchronized(archiveFlights) {
        // Policy changes cannot invalidate a newer request for the same track.
        val stale = archiveFlights.filterValues { it.trackId == trackId && it.policyKey != activePolicyKey }
        stale.forEach { (key, flight) ->
            archiveFlights.remove(key)
            com.example.playback.LosslessDiagnostics.record(flight.trackId,
                com.example.playback.LosslessDiagnostics.Reason.CANCELLED, "archive-policy-superseded")
            flight.result.cancel()
        }
    }
    private val cache = LinkedHashMap<StreamKey, CachedStream>(128, 0.75f, true)
    val cacheSize: Int get() = synchronized(cache) { cache.size }
    fun clear() {
        cancelLosslessDiscovery()
        synchronized(cache) { cache.clear() }
        synchronized(archiveMisses) { archiveMisses.clear() }
        synchronized(archiveAttempts) { archiveAttempts.clear() }
        providerMatches.evictAll()
        clearVerifiedLosslessCache()
    }

    /** All readers share the bounded lookup. Only a retained audible owner may
     * keep it alive after the final reader leaves; track/policy changes still win. */
    private suspend fun losslessPage(track: MusicTrack, excluded: Set<String>, policyKey: String,
        requestAllowed: () -> Boolean, retain: Boolean = true, urgent: Boolean = false,
        requestedVersion: Long? = null, retainOnDetach: Boolean = false): InternetArchiveApiService.LosslessSearchPage {
        val version = requestedVersion ?: losslessDiscoveryVersion(track.id)
        val allowed = { requestAllowed() && isLosslessDiscoveryCurrent(track.id, version) }
        val excludedArchive = excluded.filterTo(sortedSetOf(), ::archiveTransport)
        val identity = withContext(cpuDispatcher) { ArchiveRecordingIdentity.key(track) }
        suspend fun lookup(isAllowed: () -> Boolean = allowed): InternetArchiveApiService.LosslessSearchPage {
            if (!isAllowed()) return InternetArchiveApiService.LosslessSearchPage(isSuccessful = false,
                exhaustive = false, failure = com.example.playback.LosslessDiagnostics.Reason.NETWORK_POLICY_BLOCKED)
            // The previous flight can commit between the caller's cache probe
            // and admission here. Recheck before starting another HTTP lookup.
            val cached = getCachedLosslessMatch(track)
            if (cached != null && cached.audioUrl !in excludedArchive && supportsLossless(cached) && isAllowed())
                return InternetArchiveApiService.LosslessSearchPage(listOf(cached))
            if (synchronized(archiveMisses) { (archiveMisses[identity] ?: 0L) > android.os.SystemClock.elapsedRealtime() })
                return InternetArchiveApiService.LosslessSearchPage(failure = com.example.playback.LosslessDiagnostics.Reason.NO_RESULTS)
            val page = if (searchLossless != null) InternetArchiveApiService.LosslessSearchPage(
                searchLossless.invoke("${track.fullTitle} ${extractCleanArtist(track.artist)}".trim()))
                else findLossless(track, excludedArchive, isAllowed)
            currentCoroutineContext().ensureActive()
            if (!isAllowed()) return page.copy(tracks = emptyList(), isSuccessful = false, exhaustive = false,
                failure = com.example.playback.LosslessDiagnostics.Reason.NETWORK_POLICY_BLOCKED)
            val verified = withContext(cpuDispatcher) {
                page.tracks.firstOrNull { it.audioUrl !in excludedArchive && !isLosslessUrlRejected(it.audioUrl) &&
                    matchesLosslessUpgrade(track, it) && supportsLossless(it) }
            }
            currentCoroutineContext().ensureActive()
            if (!isAllowed()) return page.copy(tracks = emptyList(), isSuccessful = false, exhaustive = false,
                failure = com.example.playback.LosslessDiagnostics.Reason.NETWORK_POLICY_BLOCKED)
            if (verified != null) cacheVerifiedLosslessMatch(track, verified)
            else if (excludedArchive.isEmpty() && page.isSuccessful && page.exhaustive && page.nextPage == null &&
                page.tracks.isEmpty() && page.failure in setOf(null, com.example.playback.LosslessDiagnostics.Reason.NO_RESULTS,
                    com.example.playback.LosslessDiagnostics.Reason.RECORDING_MISMATCH)) {
                synchronized(archiveMisses) {
                    archiveMisses[identity] = android.os.SystemClock.elapsedRealtime() + 90_000L
                    while (archiveMisses.size > 128) archiveMisses.remove(archiveMisses.keys.first())
                }
            }
            return page
        }
        val owner = lookupScope ?: return lookup()
        val key = "$identity|$policyKey|$version|${excludedArchive.joinToString()}"
        val urgency = com.example.recommendation.DiscoveryRequestCoordinator.requestUrgency()
        val reader = ArchiveReader(requestAllowed) { urgent || urgency?.value == true }
        val flight = synchronized(archiveFlights) {
            (archiveFlights[key]?.takeIf { !it.result.isCancelled } ?: run {
                lateinit var created: ArchiveFlight
                val result = owner.async(start = CoroutineStart.LAZY) {
                    com.example.performance.BackgroundWorkCoordinator.localDataPreparation(urgent = {
                        synchronized(archiveFlights) { created.readers.any { it.urgent() } }
                    }) {
                        // The API bounds HTTP, metadata and header requests.
                        // A whole-recording permit would stay held while optional
                        // batches yield to UI, starving a different manual request.
                        lookup {
                            val owners = synchronized(archiveFlights) {
                                created.readers.map { it.allowed } + listOfNotNull(created.retainedOwner)
                            }
                            // Policy snapshots can touch connectivity/preferences.
                            // Never hold a lock needed by the player's Looper while reading them.
                            isLosslessDiscoveryCurrent(track.id, version) && owners.any { it() }
                        }
                    }
                }
                created = ArchiveFlight(track.id, policyKey, result)
                archiveFlights[key] = created
                result.invokeOnCompletion {
                    synchronized(archiveFlights) { if (archiveFlights[key] === created) archiveFlights.remove(key) }
                }
                created
            }).also {
                it.readers.add(reader)
                // Only initial playback may leave an explicitly retained lookup
                // behind for the already audible fallback's guarded upgrade.
                if (retainOnDetach) it.retainedOwner = requestAllowed
            }
        }
        try { return flight.result.await() }
        catch (timeout: TimeoutCancellationException) {
            // Timing out is not a negative result. Speculative readers still
            // detach normally; only an audible/background owner retains work.
            if (retain) synchronized(archiveFlights) { flight.retainedOwner = requestAllowed }
            throw timeout
        }
        finally { synchronized(archiveFlights) {
            flight.readers.remove(reader)
            if (flight.readers.isEmpty() && flight.retainedOwner == null && !flight.result.isCompleted) {
                if (archiveFlights[key] === flight) archiveFlights.remove(key)
                flight.result.cancel()
            }
        } }

    }

    suspend fun resolve(track: MusicTrack, preference: com.example.playback.AudioQualityPreference): MusicTrack =
        resolve(track, preference.legacy)

    suspend fun resolve(track: MusicTrack, quality: AudioQuality, forceRefresh: Boolean = false,
        failedUrl: String? = null, @Suppress("UNUSED_PARAMETER") deferLossless: Boolean = true,
        preferYouTube: Boolean = false, @Suppress("UNUSED_PARAMETER") jioDeadlineMs: Long = 0L, maxBitrateBps: Int = Int.MAX_VALUE,
        currentSourceOnly: Boolean = false, rejectedUrls: Set<String> = emptySet(),
        sourcePolicy: com.example.playback.PlaybackSourcePolicy? = null,
        preferredSourceId: String? = null, manualUpgrade: Boolean = false,
        retainLosslessLookup: Boolean = true, losslessVersion: Long? = null, bestQualityFirst: Boolean = false,
        cachedFallback: MusicTrack? = null,
        archiveDownloadAllowed: (() -> Boolean)? = null
    ): MusicTrack = withContext(ioDispatcher) {
        if (com.example.data.model.isLocalRecording(track.id)) {
            if (uriScheme(track.audioUrl) in setOf("file", "content") && isValidStreamUrl(track.audioUrl)) return@withContext track
            throw TrackUnavailableException(track.title, "This local file is unavailable. Check storage access or rescan your library.")
        }
        // Older saved tracks may have a shortened display title alongside the full provider title.
        val track = if (track.title == track.fullTitle) track else track.copy(title = track.fullTitle)
        val ceilingBps = minOf(maxBitrateBps, if (quality == AudioQuality.HI_RES_LOSSLESS) Int.MAX_VALUE else quality.kbps * 1000)
        val policy = sourcePolicy ?: PlaybackSourcePolicy(AudioQualityCeiling.entries.lastOrNull { it.maxBitrateBps <= ceilingBps } ?: AudioQualityCeiling.DATA_SAVER)
        val cachedFallbackSource = cachedFallback?.let {
            SourceTransitionOrigin.sourceId(track.id, Uri.parse(it.audioUrl), policy)
        }
        val archiveGeneration = if (policy.allowsArchive && archiveDownloadAllowed == null)
            losslessVersion ?: losslessDiscoveryVersion(track.id) else null
        fun archiveCurrent() = policy.allowsArchive && (archiveDownloadAllowed?.invoke() ?: (archiveAllowed(policy) &&
            archiveGeneration?.let { isLosslessDiscoveryCurrent(track.id, it) } == true))
        val defaultAttempt = AttemptState()
        suspend fun failure() = coroutineContext[AttemptState] ?: defaultAttempt
        val attemptFailures = java.util.Collections.synchronizedList(mutableListOf<PlaybackDiagnostics.Reason>())
        fun unavailable() = TrackUnavailableException(track.title, PlaybackDiagnostics.unavailable(track.id, track.title, policy),
            temporary = attemptFailures.isEmpty() || attemptFailures.any { it in setOf(PlaybackDiagnostics.Reason.NETWORK,
                PlaybackDiagnostics.Reason.TIMEOUT, PlaybackDiagnostics.Reason.INVALID_URL, PlaybackDiagnostics.Reason.POLICY,
                PlaybackDiagnostics.Reason.INCOMPLETE_METADATA) })
        val recordingKey = withContext(cpuDispatcher) { RecordingIdentity.key(track) }
        if (manualUpgrade && policy.allowsArchive) {
            val archiveIdentity = withContext(cpuDispatcher) { ArchiveRecordingIdentity.key(track) }
            synchronized(archiveMisses) { archiveMisses.remove(archiveIdentity) }
        }
        val archiveFile = ArchiveFileKey.fromId(track.id) ?: ArchiveFileKey.nativeTransport(track.audioUrl)
        val archiveUrl = archiveFile?.url?.toString() ?: track.audioUrl.takeIf { archiveTransport(it) }
        val selectedArchive = archiveUrl != null
        val literalArchive = ArchiveFileEvidence.isLiteralSelection(track)
        // Cross-provider playback retains its catalog ID. Revalidate a known
        // Archive file before reusing that identity's cached lossy fallback.
        val key = StreamKey(track.id, quality, track.recommendationOnly, ceilingBps, recordingKey, policy.key,
            archiveUrl.takeIf { selectedArchive }, preferredSourceId, currentSourceOnly, manualUpgrade, bestQualityFirst)
        fun capped(candidate: MusicTrack): MusicTrack {
            val host = uriHost(candidate.audioUrl).orEmpty()
            if (candidate.source.startsWith("Streaming Addon:")) return candidate
            if (host != "saavncdn.com" && !host.endsWith(".saavncdn.com")) return candidate
            val bitrate = com.example.playback.AudioQualityCeiling.saavnKbps(quality.kbps,
                candidate.bitrateKbps.takeIf { it in 1..320 } ?: 320, ceilingBps)
            return candidate.copy(audioUrl = OnlineMusicApiService.formatUrlForQuality(candidate.audioUrl, bitrate.toString()),
                bitrateKbps = bitrate, qualityBadge = YouTubeAudioStreamService.displayQuality("AAC", bitrate), source = "JIOSAAVN", isLossless = false)
        }
        val youtubeSelection = YouTubeAudioStreamService.isYouTubeAudio(track.id, track.audioUrl)
        fun providerAllowed(candidate: MusicTrack): Boolean {
            if (!isValidStreamUrl(candidate.audioUrl)) return false
            // Custom transports are admitted only by the opt-in add-on resolver.
            // A saved URL must not bypass a subsequently disabled add-on.
            if (candidate.source.startsWith("Streaming Addon:")) return false
            if (archiveTransport(candidate.audioUrl)) return policy.maximum && policy.allows(PlaybackSourceKind.INTERNET_ARCHIVE)
            if (candidate.isLossless) return false
            if (YouTubeAudioStreamService.isYouTubeAudio(candidate.id, candidate.audioUrl))
                return !candidate.isLossless && (candidate.bitrateKbps <= 0 ||
                    candidate.bitrateKbps.toLong() * 1000 <= ceilingBps) && policy.acceptsRemoteTrack(candidate)
            val host = uriHost(candidate.audioUrl).orEmpty()
            return policy.allows(PlaybackSourceKind.JIOSAAVN) &&
                (host == "saavncdn.com" || host.endsWith(".saavncdn.com"))
        }
        // Local/downloaded audio remains usable offline and never needs provider substitution.
        if (uriScheme(track.audioUrl) in setOf("file", "content")) return@withContext track
        if (sourcePolicy != null && !sourcePolicy.online) {
            // Let the existing Media3 cache serve the original transport offline;
            // never turn offline policy into provider discovery/extraction requests.
            if (providerAllowed(track)) return@withContext capped(track)
            PlaybackDiagnostics.record(track.id, policy, null, PlaybackDiagnostics.Stage.VALIDATION, PlaybackDiagnostics.Reason.POLICY)
            throw unavailable()
        }
        if (policy.playbackSources.isEmpty()) {
            PlaybackDiagnostics.record(track.id, policy, null, PlaybackDiagnostics.Stage.VALIDATION, PlaybackDiagnostics.Reason.POLICY)
            throw unavailable()
        }
        synchronized(cache) { cache.entries.removeAll { it.key.policy != policy.key && !providerAllowed(it.value.track) } }
        if (forceRefresh || preferYouTube) synchronized(cache) { cache.keys.removeAll { it.id == track.id } }
        val cached = if (forceRefresh || preferYouTube) null else synchronized(cache) { cache[key] }
        val cachedSourceId = cached?.track?.let {
            com.example.playback.SourceTransitionOrigin.sourceId(it.id, Uri.parse(it.audioUrl), policy)
        }
        fun cachedFor(sourceId: String?): MusicTrack? {
            if (sourceId == null || sourceId != cachedSourceId || cached == null || cached.expiresAt <= System.currentTimeMillis()) return null
            if (selectedArchive && sourceId == policy.sourceId(PlaybackSourceKind.INTERNET_ARCHIVE) &&
                verifyArchive == null) return null
            val candidate = capped(cached.track)
            val addon = candidate.source.startsWith("Streaming Addon:") &&
                com.example.data.remote.StreamingAddons.isVerified(candidate.audioUrl, policy)
            if ((!providerAllowed(candidate) && !addon) || !policy.acceptsRemoteTrack(candidate) ||
                candidate.audioUrl == failedUrl || candidate.audioUrl in rejectedUrls || isLosslessUrlRejected(candidate.audioUrl) ||
                selectedArchive && (candidate.audioUrl != archiveUrl || !candidate.isLossless)) return null
            if (YouTubeAudioStreamService.isYouTubeAudio(candidate.id, candidate.audioUrl) &&
                !YouTubeAudioStreamService.canReuseStream(candidate.audioUrl, ceilingBps)) return null
            return candidate
        }
        if (!manualUpgrade) {
            val target = if (currentSourceOnly) com.example.playback.SourceTransitionOrigin.sourceId(track.id, Uri.parse(track.audioUrl), policy)
                else preferredSourceId ?: (if (bestQualityFirst) policy.startupSourcesFor(track.id) else policy.resolutionSourcesFor(track.id))
                    .firstOrNull()?.id
            cachedFor(target)?.let { return@withContext withStream(track, it) }
        }
        // Download metadata is refreshed even on a first attempt. That refresh
        // can legitimately confirm the same stable provider URL.
        val rejected = failedUrl ?: track.audioUrl.takeIf { forceRefresh && archiveDownloadAllowed == null }
        if (forceRefresh && failedUrl != null && youtubeSelection) selectedVideoId(track)?.let {
            // A quality change/timeout is not a CDN client refusal. The loader
            // records actual 401/403/410 refusals; only renew this representation.
            YouTubeAudioStreamService.invalidate(it)
        }
        suspend fun <T> attempt(timeoutMs: Long, block: suspend () -> T): T? = try {
            val completed = withTimeoutOrNull(timeoutMs) { Result.success(block()) }
            if (completed == null) { failure().reason = PlaybackDiagnostics.Reason.TIMEOUT; null } else completed.getOrThrow()
        } catch (e: TimeoutCancellationException) { coroutineContext.ensureActive(); failure().reason = PlaybackDiagnostics.Reason.TIMEOUT; null }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            failure().reason = PlaybackDiagnostics.reason(e)
            failure().stage = (e as? PlaybackDiagnostics.Failure)?.stage ?: failure().stage
            null
        }
        fun usable(candidate: MusicTrack): Boolean = providerAllowed(candidate) && isValidStreamUrl(candidate.audioUrl) &&
            candidate.audioUrl != rejected && candidate.audioUrl != failedUrl &&
            capped(candidate).audioUrl != failedUrl && capped(candidate).audioUrl != rejected &&
            candidate.audioUrl !in rejectedUrls && capped(candidate).audioUrl !in rejectedUrls &&
            !isLosslessUrlRejected(candidate.audioUrl)

        suspend fun addon(source: PlaybackSource, timeoutMs: Long, bestQuality: Boolean = false): MusicTrack? = attempt(timeoutMs) {
            // A failed add-on URL can still be in the provider's own resolution cache.
            // Include the active lossless quarantine when asking for another representation.
            val excluded = rejectedUrls + listOfNotNull(rejected) + getActiveRejectedUrls()
            val resolve = if (bestQuality) resolveBestQualityAddon else resolveAddon
            resolve(source, track, policy, excluded)?.takeUnless {
                it.audioUrl in excluded || isLosslessUrlRejected(it.audioUrl)
            }
        }

        fun matchedProvider(name: String): MusicTrack? = providerMatches.get("$name:$recordingKey")
            ?.takeIf { it.first > System.currentTimeMillis() }?.second
        fun retainProvider(name: String, match: MusicTrack) {
            val identity = if (name == "youtube") match.copy(id = "yt_${selectedVideoId(match) ?: return}") else match
            providerMatches.put("$name:$recordingKey", (System.currentTimeMillis() + 24 * 60 * 60_000L) to
                identity.copy(audioUrl = "", bitrateKbps = 0))
        }
        val triedVideos = mutableSetOf<String>()
        suspend fun youtubeExact(request: MusicTrack): MusicTrack? {
            val id = selectedVideoId(request) ?: return null
            if (!triedVideos.add(id)) return null
            // Native AUTO already prefers WebM/Opus. A separate forced-Opus
            // extraction used to consume the fallback's entire time budget.
            failure().stage = PlaybackDiagnostics.Stage.EXTRACTION
            failure().reason = PlaybackDiagnostics.Reason.NO_FORMAT
            val resolved = attempt(YouTubeAudioStreamService.RESOLUTION_TIMEOUT_MS + 5_000L) {
                resolveYouTube(request, quality, forceRefresh, ceilingBps)
            } ?: return null
            if (resolved.id != request.id || safeVideoIdFromUri(resolved.audioUrl) != id) {
                failure().reason = PlaybackDiagnostics.Reason.NO_MATCH; failure().stage = PlaybackDiagnostics.Stage.VALIDATION; return null
            }
            if (!isValidStreamUrl(resolved.audioUrl)) {
                failure().reason = PlaybackDiagnostics.Reason.INVALID_URL; failure().stage = PlaybackDiagnostics.Stage.VALIDATION; return null
            }
            // A virtual reference can stay stable after client/signed-URL refresh.
            // Literal failed HTTP URLs must never be replayed as a fresh candidate.
            if (!YouTubeAudioStreamService.isPlaybackUri(resolved.audioUrl) && resolved.audioUrl in rejectedUrls) return null
            // The stable reference can stay identical after its underlying signed URL is refreshed.
            return resolved.copy(isLossless = false, source = "YouTube Music").takeIf {
                providerAllowed(it).also { allowed -> if (!allowed) {
                    failure().reason = PlaybackDiagnostics.Reason.POLICY; failure().stage = PlaybackDiagnostics.Stage.VALIDATION
                } }
            }
                ?.also { retainProvider("youtube", request) }
        }
        val detailLookups = mutableMapOf<String, MusicTrack?>()
        suspend fun detail(id: String, timeoutMs: Long): MusicTrack? {
            if (detailLookups.containsKey(id)) return detailLookups[id]
            val result = attempt(timeoutMs) { fetchById(id, forceRefresh) }
            detailLookups[id] = result
            return result
        }
        suspend fun jioExact(): MusicTrack? {
            val already = track.takeIf { !forceRefresh && !YouTubeAudioStreamService.isYouTubeAudio(it.id, it.audioUrl) && !archiveTransport(it.audioUrl) && usable(it) }
            if (already != null) return already
            val catalogId = track.id.takeIf { it.startsWith("online_") }
                ?: matchedProvider("jio")?.id?.takeIf { it.startsWith("online_") } ?: return null
            val detailed = detail(catalogId.removePrefix("online_"), 8_000L) ?: return null
            if (!isValidStreamUrl(detailed.audioUrl) && detailed.audioUrl.isNotBlank()) {
                failure().reason = PlaybackDiagnostics.Reason.INVALID_URL
                failure().stage = PlaybackDiagnostics.Stage.VALIDATION
            }
            return detailed.takeIf { it.id == catalogId && usable(it) && withContext(cpuDispatcher) { matches(track, it) } }
        }
        val title = track.fullTitle
        val artist = extractCleanArtist(track.artist)
        val primary = RecordingIdentity.artistNames(track).firstOrNull().orEmpty()
        val queries = listOf("$title $artist".trim(), "$title $primary".trim(), title)
            .filter(String::isNotBlank).distinctBy(CatalogNames::normalize).take(3)
        suspend fun standardFallback(): MusicTrack? = attempt(6_000L) {
            matchedProvider("jio")?.let { previous ->
                if (!forceRefresh && usable(previous)) return@attempt previous
                val updated = detail(previous.id.removePrefix("online_"), 3_000L)
                if (updated != null && matches(track, updated) && usable(updated)) return@attempt updated
            }
            for (query in queries) {
                val candidates = attempt(5_000L) { searchStandard(query, forceRefresh) }.orEmpty()
                val ranked = withContext(cpuDispatcher) { candidates.mapNotNull { candidate ->
                    RecordingIdentity.providerConfidence(track, candidate)?.let { candidate to it }
                }.sortedByDescending { it.second }.take(8).map { it.first } }
                for (candidate in ranked) {
                    if (usable(candidate)) { retainProvider("jio", candidate); return@attempt candidate }
                    if (!candidate.id.startsWith("online_") || candidate.audioUrl.isNotBlank()) continue
                    val detailed = detail(candidate.id.removePrefix("online_"), 3_000L)
                    if (detailed != null && usable(detailed) && withContext(cpuDispatcher) { matches(track, detailed) }) { retainProvider("jio", detailed); return@attempt detailed }
                }
            }
            null
        }
        // All metadata queries/candidates share one provider window, rather than
        // granting every candidate a new extraction-length timeout.
        suspend fun youtubeFallback(): MusicTrack? = attempt(YouTubeAudioStreamService.RESOLUTION_TIMEOUT_MS + 11_000L) {
            matchedProvider("youtube")?.let { youtubeExact(it)?.let { resolved -> return@attempt resolved } }
            var extractions = 0
            for (query in queries.take(2)) {
                val candidates = attempt(6_000L) {
                    searchYouTube(query)
                }.orEmpty()
                val ranked = withContext(cpuDispatcher) { candidates.mapNotNull { candidate ->
                    RecordingIdentity.providerConfidence(track, candidate)?.let { candidate to it }
                }.sortedByDescending { it.second }.take(8).map { it.first } }
                for (candidate in ranked) {
                    if (selectedVideoId(candidate) in triedVideos) continue
                    if (extractions++ >= 3) return@attempt null
                    youtubeExact(candidate)?.let { return@attempt it }
                }
            }
            null
        }
        suspend fun archive(): MusicTrack? {
            if (quality != AudioQuality.HI_RES_LOSSLESS || ceilingBps != Int.MAX_VALUE ||
                !archiveCurrent() || currentSourceOnly || !ArchiveRecordingIdentity.hasCredits(track)) return null
            val identity = withContext(cpuDispatcher) { ArchiveRecordingIdentity.key(track) }
            // Fast cache check: return verified lossless match if already discovered
            val cachedLossless = getCachedLosslessMatch(track)
            if (cachedLossless != null && usable(cachedLossless) && supportsLossless(cachedLossless) && !isLosslessUrlRejected(cachedLossless.audioUrl)) {
                return cachedLossless
            }
            if (synchronized(archiveMisses) { (archiveMisses[identity] ?: 0L) > android.os.SystemClock.elapsedRealtime() }) return null
            var completed = false
            var page: InternetArchiveApiService.LosslessSearchPage? = null
            failure().stage = PlaybackDiagnostics.Stage.DISCOVERY
            // Initial playback keeps its short deadline. An explicit enhancement
            // can finish the same bounded lookup while the existing stream plays.
            val lookupBudget = when {
                manualUpgrade -> MANUAL_LOSSLESS_LOOKUP_TIMEOUT_MS
                bestQualityFirst -> ARCHIVE_BEST_QUALITY_WAIT_MS
                retainLosslessLookup -> LOSSLESS_LOOKUP_TIMEOUT_MS
                // An unretained queue reader must stay attached while it is
                // the only usable provider. The deferred race still cancels it
                // immediately when an audible fallback wins or its source releases.
                else -> InternetArchiveApiService.BACKGROUND_TIMEOUT_MS
            }
            val found = attempt(lookupBudget) {
                val excluded = rejectedUrls + listOfNotNull(failedUrl)
                val candidates = when {
                    searchLossless != null -> searchLossless.invoke("$title ${primary.ifBlank { artist }}".trim())
                    // A durable transfer belongs to its worker, so changing the playing song
                    // must not cancel its Archive lookup or substitute a lower-quality stream.
                    archiveDownloadAllowed != null -> findLossless(track, excluded, ::archiveCurrent).also { page = it }.tracks
                    else -> losslessPage(track, excluded, policy.key, ::archiveCurrent, retain = retainLosslessLookup,
                        urgent = true, requestedVersion = archiveGeneration, retainOnDetach = retainLosslessLookup)
                        .also { page = it }.tracks
                }
                if (archiveDownloadAllowed != null && !archiveCurrent()) return@attempt null
                withContext(cpuDispatcher) { candidates.firstOrNull { usable(it) && matchesInitialLossless(track, it) && supportsLossless(it) && !isLosslessUrlRejected(it.audioUrl) } }
                    .also { completed = page?.let { it.isSuccessful && it.exhaustive } ?: true }
            }
            if (found == null) page?.failure?.let { reason ->
                com.example.playback.LosslessDiagnostics.record(track.id, reason, "initial-discovery")
                failure().reason = when (reason) {
                    com.example.playback.LosslessDiagnostics.Reason.NETWORK_TIMEOUT,
                    com.example.playback.LosslessDiagnostics.Reason.LOOKUP_TIMEOUT -> PlaybackDiagnostics.Reason.TIMEOUT
                    com.example.playback.LosslessDiagnostics.Reason.METADATA_INCOMPLETE -> PlaybackDiagnostics.Reason.INCOMPLETE_METADATA
                    com.example.playback.LosslessDiagnostics.Reason.NETWORK_POLICY_BLOCKED,
                    com.example.playback.LosslessDiagnostics.Reason.UNAUTHORIZED -> PlaybackDiagnostics.Reason.POLICY
                    com.example.playback.LosslessDiagnostics.Reason.DECODER_UNSUPPORTED -> PlaybackDiagnostics.Reason.DECODER
                    else -> PlaybackDiagnostics.Reason.NO_MATCH
                }
            }
            // A timeout/partial response is not proof of absence. Only verified
            // results are retained for later selections or explicit enhancements.
            if (found != null) {
                cacheVerifiedLosslessMatch(track, found)
                synchronized(archiveAttempts) {
                    archiveAttempts[identity] = android.os.SystemClock.elapsedRealtime() + 180_000L
                    while (archiveAttempts.size > 128) archiveAttempts.remove(archiveAttempts.keys.first())
                }
            }
            if (completed && found == null) synchronized(archiveMisses) {
                // A first-page startup probe is not an exhaustive recording search.
                // Keep brief TTL so a later explicit enhancement can retry.
                archiveMisses[identity] = maxOf(archiveMisses[identity] ?: 0L, android.os.SystemClock.elapsedRealtime() + 10_000L)
                while (archiveMisses.size > 128) archiveMisses.remove(archiveMisses.keys.first())
            }
            return found
        }
        val resolutionStarted = elapsedRealtime()
        val resolved = withTimeoutOrNull(PLAYBACK_RESOLUTION_TIMEOUT_MS) {
            suspend fun boundedJio(): MusicTrack? {
                if (preferYouTube && sourcePolicy == null) return null
                cachedFor(policy.sourceId(PlaybackSourceKind.JIOSAAVN))?.let { return it }
                // Each provider owns its bounded budget. Earlier Archive/YouTube
                // work cannot spend the fallback provider's resolution window.
                return attempt(6_000L) { jioExact() ?: standardFallback() }
            }
            if (currentSourceOnly) {
                if (literalArchive) null
                else if (track.source.startsWith("Streaming Addon:")) policy.playbackSources
                    .filter { it.kind == PlaybackSourceKind.ADDON &&
                        com.example.data.remote.StreamingAddons.fromSource(track.audioUrl, it.id) }.firstNotNullOfOrNull { source ->
                        addon(source, ADDON_STARTUP_TIMEOUT_MS)
                    }
                else if (archiveTransport(track.audioUrl) && archiveCurrent()) {
                    val excluded = rejectedUrls + listOfNotNull(failedUrl, rejected)
                    // A rejected file cannot be replayed merely because its metadata
                    // still matches. Verify another authorized copy of the recording.
                    attempt(MANUAL_LOSSLESS_LOOKUP_TIMEOUT_MS) {
                        discoverLosslessBackground(track, excluded, ::archiveCurrent, policy.key, urgent = true, requestedVersion = archiveGeneration)
                    }?.takeIf { usable(it) && supportsLossless(it) }
                }
                else if (youtubeSelection && policy.allows(PlaybackSourceKind.YOUTUBE)) {
                    val exact = youtubeExact(track)
                    exact ?: if (selectedVideoId(track) == null) youtubeFallback() else null
                }
                else if (!youtubeSelection && policy.allows(PlaybackSourceKind.JIOSAAVN)) attempt(6_000L) { jioExact() ?: standardFallback() }
                else null
            } else {
                val currentProvider = com.example.playback.SourceTransitionOrigin.sourceId(track.id,
                    android.net.Uri.parse(track.audioUrl), policy)
                val providers = (if (preferredSourceId != null) policy.playbackSources.filter { it.id == preferredSourceId }
                    else if (manualUpgrade && currentProvider != null)
                        policy.upgradeSources.takeWhile { it.id != currentProvider }
                    else (if (bestQualityFirst) policy.startupSourcesFor(track.id) else policy.resolutionSourcesFor(track.id)).let { ordered ->
                        if (selectedArchive) ordered.filter { it.kind == PlaybackSourceKind.INTERNET_ARCHIVE } +
                            ordered.filterNot { it.kind == PlaybackSourceKind.INTERNET_ARCHIVE } else ordered
                    }).filter { !literalArchive || it.kind == PlaybackSourceKind.INTERNET_ARCHIVE }
                val pinned = preferredSourceId != null || manualUpgrade || selectedArchive ||
                    track.isLossless && track.audioUrl.isNotBlank()
                suspend fun resolveProvider(provider: PlaybackSource): MusicTrack? = withContext(AttemptState()) {
                    val started = android.os.SystemClock.elapsedRealtime()
                    val state = failure()
                    val answer = try {
                        cachedFallback?.takeIf { cachedFallbackSource == provider.id } ?: cachedFor(provider.id) ?: when (provider.kind) {
                            PlaybackSourceKind.YOUTUBE -> {
                                val videoId = selectedVideoId(track)
                                if (videoId != null) {
                                    youtubeExact(track) ?: youtubeFallback()
                                } else {
                                    youtubeFallback()
                                }
                            }
                            PlaybackSourceKind.JIOSAAVN -> boundedJio()
                            PlaybackSourceKind.INTERNET_ARCHIVE -> if (!archiveCurrent()) null else if (selectedArchive) {
                                val refused = (rejectedUrls + listOfNotNull(failedUrl)).any {
                                    it == archiveUrl || archiveFile != null && ArchiveFileKey.fromUrl(it) == archiveFile
                                }
                                val direct = if (refused || isLosslessUrlRejected(archiveUrl)) null
                                    else attempt(MANUAL_LOSSLESS_LOOKUP_TIMEOUT_MS) {
                                        val exact = track.copy(audioUrl = archiveUrl, isLossless = true, source = "INTERNET_ARCHIVE")
                                        if (verifyArchive != null) verifyArchive.invoke(exact)
                                        else InternetArchiveApiService.verifyDirectRecording(exact, policy.key, forceRefresh, ::archiveCurrent)
                                    }
                                ArchivePlaybackEvents.record("exact_file", if (direct != null) "verified" else "exact_unavailable",
                                    archiveFile, android.os.SystemClock.elapsedRealtime() - started)
                                direct?.takeIf { it.audioUrl == archiveUrl && archiveCurrent() &&
                                    (if (forceRefresh && failedUrl == null) providerAllowed(it) else usable(it)) &&
                                    supportsLossless(it) }
                            } else archive()
                            PlaybackSourceKind.ADDON -> addon(provider,
                                if (bestQualityFirst) BEST_QUALITY_SOURCE_WAIT_MS else ADDON_STARTUP_TIMEOUT_MS,
                                bestQuality = bestQualityFirst && !manualUpgrade)
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) {
                        state.reason = PlaybackDiagnostics.reason(error)
                        state.stage = (error as? PlaybackDiagnostics.Failure)?.stage ?: state.stage
                        null
                    }
                    PlaybackDiagnostics.record(track.id, policy, provider.kind, state.stage,
                        if (answer != null) PlaybackDiagnostics.Reason.SUCCESS else state.reason ?: PlaybackDiagnostics.Reason.NO_MATCH,
                        provider.id, android.os.SystemClock.elapsedRealtime() - started)
                    if (answer == null) attemptFailures.add(state.reason ?: PlaybackDiagnostics.Reason.NO_MATCH)
                    answer
                }
                if (pinned) {
                    // An explicit source/file or manual upgrade keeps its exact order.
                    suspend fun walk(ordered: List<PlaybackSource>): MusicTrack? {
                        for (provider in ordered) resolveProvider(provider)?.let { return it }
                        return null
                    }
                    val custom = providers.takeWhile { it.kind == PlaybackSourceKind.ADDON }
                    withTimeoutOrNull(if (manualUpgrade) 30_000L else ADDON_STARTUP_TIMEOUT_MS) { walk(custom) }
                        ?: walk(providers.drop(custom.size))
                } else {
                    // Only Archive has an existing guarded background upgrade path.
                    // User add-on order and Jio/YouTube fallback order stay strict.
                    resolveProviderCandidates(providers, defer = {
                        archiveDownloadAllowed == null && !bestQualityFirst && policy.allowsArchive &&
                            it.kind == PlaybackSourceKind.INTERNET_ARCHIVE
                    }, priorityGraceMs = {
                        if (!bestQualityFirst && !policy.maximum && providers.size > 1 && it.kind == PlaybackSourceKind.YOUTUBE)
                            PROVIDER_PRIORITY_GRACE_MS else null
                    }, resolve = ::resolveProvider)
                }

            }
        } ?: track.takeIf { manualUpgrade && preferredSourceId == null && providerAllowed(it) &&
            policy.acceptsRemoteTrack(it) } ?: (if (archiveDownloadAllowed == null && !currentSourceOnly && !selectedArchive && archiveCurrent() &&
            !policy.returnsToYouTube(track.id) && (preferredSourceId == null || preferredSourceId == policy.sourceId(PlaybackSourceKind.INTERNET_ARCHIVE)) &&
            (hasPendingLosslessDiscovery(track.id, policy.key) || getCachedLosslessMatch(track) != null)) {
            // No audible fallback exists. Let this same bounded verification finish
            // instead of reporting failure and orphaning the only eligible stream.
            val remaining = (PLAYBACK_RESOLUTION_TIMEOUT_MS -
                (elapsedRealtime() - resolutionStarted)).coerceAtLeast(0L)
            attempt(minOf(InternetArchiveApiService.BACKGROUND_TIMEOUT_MS, remaining)) {
                discoverLosslessBackground(track, rejectedUrls + listOfNotNull(failedUrl),
                    ::archiveCurrent, policy.key, urgent = true, requestedVersion = archiveGeneration)
                    ?.takeIf { usable(it) && supportsLossless(it) }
            }
        } else null) ?: run {
                if (currentSourceOnly || preferredSourceId != null && policy.playbackSources.none { it.id == preferredSourceId })
                    PlaybackDiagnostics.record(track.id, policy, null, failure().stage, failure().reason ?: PlaybackDiagnostics.Reason.POLICY)
                throw unavailable()
            }
        coroutineContext.ensureActive()
        val result = withStream(track, capped(resolved)).let { selected ->
            if (archiveDownloadAllowed != null && selected.coverUrl.isBlank()) selected.copy(coverUrl = resolved.coverUrl)
            else selected
        }
        if (resolved !== cachedFallback) synchronized(cache) {
            val youtube = YouTubeAudioStreamService.isYouTubeAudio(result.id, result.audioUrl)
            cache[key] = CachedStream(result, System.currentTimeMillis() + if (youtube) 24 * 60 * 60_000L else 300_000L)
            while (cache.size > 128) cache.remove(cache.keys.first())
        }
        result
    }

    suspend fun resolveYouTubeFallback(track: MusicTrack, quality: AudioQuality = AudioQuality.ULTRA_HD_320): MusicTrack? = try {
        resolve(track, quality, forceRefresh = true, failedUrl = track.audioUrl, preferYouTube = true)
    } catch (e: CancellationException) { throw e }
    catch (_: TrackUnavailableException) { null }

    suspend fun discoverLosslessBackground(
        track: MusicTrack,
        excludedUrls: Set<String> = emptySet(),
        allowed: () -> Boolean = { true },
        policyKey: String = "",
        urgent: Boolean = false,
        requestedVersion: Long? = null
    ): MusicTrack? = withContext(ioDispatcher) {
        if (!allowed()) return@withContext null
        val cached = getCachedLosslessMatch(track)
        if (cached != null && cached.audioUrl !in excludedUrls && !isLosslessUrlRejected(cached.audioUrl) && supportsLossless(cached)) {
            return@withContext cached
        }
        val allExcluded = (excludedUrls + getActiveRejectedUrls()).toSet()
        val identity = withContext(cpuDispatcher) { ArchiveRecordingIdentity.key(track) }
        if (synchronized(archiveMisses) { (archiveMisses[identity] ?: 0L) > android.os.SystemClock.elapsedRealtime() }) {
            com.example.playback.LosslessDiagnostics.record(track.id, com.example.playback.LosslessDiagnostics.Reason.NO_RESULTS, "discovery")
            return@withContext null
        }
        val result = losslessPage(track, allExcluded, policyKey, allowed, urgent = urgent, requestedVersion = requestedVersion)
        currentCoroutineContext().ensureActive()
        if (!allowed()) return@withContext null
        val matches = withContext(cpuDispatcher) {
            result.tracks.mapNotNull { candidate ->
                if (candidate.audioUrl in allExcluded ||
                    isLosslessUrlRejected(candidate.audioUrl) ||
                    !matchesLosslessUpgrade(track, candidate) ||
                    !supportsLossless(candidate)) {
                    if (candidate.audioUrl !in allExcluded && !matchesLosslessUpgrade(track, candidate)) {
                        com.example.playback.LosslessDiagnostics.record(track.id,
                            com.example.playback.LosslessDiagnostics.Reason.SOURCE_VERIFICATION_FAILED, "candidate-verification")
                    } else if (candidate.audioUrl !in allExcluded && !isLosslessUrlRejected(candidate.audioUrl)) {
                        com.example.playback.LosslessDiagnostics.record(track.id,
                            com.example.playback.LosslessDiagnostics.Reason.DECODER_UNSUPPORTED, "candidate-decoder",
                            "file=${Uri.parse(candidate.audioUrl).lastPathSegment}")
                    }
                    null
                } else ArchiveRecordingIdentity.confidence(track, candidate)?.let { candidate to it }
            }.sortedByDescending { it.second }.map { it.first }
        }
        val match = matches.firstOrNull()
        if (match != null) {
            cacheVerifiedLosslessMatch(track, match)
        } else {
            val complete = result.isSuccessful && result.exhaustive && result.nextPage == null
            val reason = when {
                !complete && result.failure in setOf(null, com.example.playback.LosslessDiagnostics.Reason.NO_RESULTS,
                    com.example.playback.LosslessDiagnostics.Reason.RECORDING_MISMATCH) -> com.example.playback.LosslessDiagnostics.Reason.METADATA_INCOMPLETE
                result.failure != null -> result.failure
                result.tracks.isNotEmpty() -> com.example.playback.LosslessDiagnostics.Reason.NO_MATCH
                else -> com.example.playback.LosslessDiagnostics.Reason.NO_RESULTS
            }
            com.example.playback.LosslessDiagnostics.record(track.id, reason, "discovery")
        }
        match
    }

    private fun withStream(track: MusicTrack, stream: MusicTrack) = track.copy(audioUrl = stream.audioUrl,
        durationMs = if (stream.isLossless && ArchiveFileKey.nativeTransport(stream.audioUrl) != null)
            stream.durationMs else track.durationMs,
        bitrateKbps = stream.bitrateKbps, qualityBadge = stream.qualityBadge,
        isLossless = stream.isLossless, source = stream.source,
        primaryArtists = track.primaryArtists.ifEmpty { stream.primaryArtists })

    companion object {
        // Final safety net, including explicit source requests and cold native
        // extraction. Ordinary candidates use overlapping provider budgets.
        const val PLAYBACK_RESOLUTION_TIMEOUT_MS = 70_000L
        const val ADDON_STARTUP_TIMEOUT_MS = 16_000L
        const val PROVIDER_PRIORITY_GRACE_MS = 6_000L
        const val LOSSLESS_LOOKUP_TIMEOUT_MS = 2_500L
        private const val BEST_QUALITY_SOURCE_WAIT_MS = 8_000L
        private const val ARCHIVE_BEST_QUALITY_WAIT_MS = 24_000L
        private const val MANUAL_LOSSLESS_LOOKUP_TIMEOUT_MS = 20_000L
        private val verifiedLosslessCache = LinkedHashMap<String, Pair<MusicTrack, Long>>(128, 0.75f, true)
        private val rejectedLosslessUrls = LinkedHashMap<String, Long>(256, 0.75f, true)

        fun isLosslessUrlRejected(url: String): Boolean = synchronized(rejectedLosslessUrls) {
            val expiresAt = rejectedLosslessUrls[url] ?: return false
            if (expiresAt <= android.os.SystemClock.elapsedRealtime()) {
                rejectedLosslessUrls.remove(url)
                false
            } else {
                true
            }
        }

        fun rejectLosslessUrl(url: String, ttlMs: Long) = synchronized(rejectedLosslessUrls) {
            rejectedLosslessUrls[url] = android.os.SystemClock.elapsedRealtime() + ttlMs
            while (rejectedLosslessUrls.size > 256) rejectedLosslessUrls.remove(rejectedLosslessUrls.keys.first())
        }

        fun getActiveRejectedUrls(): Set<String> = synchronized(rejectedLosslessUrls) {
            val now = android.os.SystemClock.elapsedRealtime()
            rejectedLosslessUrls.entries.filter { it.value > now }.map { it.key }.toSet()
        }

        fun invalidateLosslessMatch(track: MusicTrack, candidateUrl: String? = null) = synchronized(verifiedLosslessCache) {
            val key = ArchiveRecordingIdentity.key(track)
            val entry = verifiedLosslessCache[key]
            if (entry != null && (candidateUrl == null || entry.first.audioUrl == candidateUrl)) {
                verifiedLosslessCache.remove(key)
            }
        }

        fun getCachedLosslessMatch(track: MusicTrack): MusicTrack? = synchronized(verifiedLosslessCache) {
            val key = ArchiveRecordingIdentity.key(track)
            val entry = verifiedLosslessCache[key] ?: return null
            if (entry.second < android.os.SystemClock.elapsedRealtime()) {
                verifiedLosslessCache.remove(key)
                null
            } else if (isLosslessUrlRejected(entry.first.audioUrl) || !matchesLosslessUpgrade(track, entry.first)) {
                verifiedLosslessCache.remove(key)
                null
            } else {
                entry.first
            }
        }

        fun cacheVerifiedLosslessMatch(track: MusicTrack, lossless: MusicTrack) = synchronized(verifiedLosslessCache) {
            if (!matchesLosslessUpgrade(track, lossless)) return@synchronized
            val key = ArchiveRecordingIdentity.key(track)
            verifiedLosslessCache[key] = Pair(lossless, android.os.SystemClock.elapsedRealtime() + 600_000L)
            while (verifiedLosslessCache.size > 128) verifiedLosslessCache.remove(verifiedLosslessCache.keys.first())
        }

        fun clearVerifiedLosslessCache() = synchronized(verifiedLosslessCache) {
            verifiedLosslessCache.clear()
            synchronized(rejectedLosslessUrls) {
                rejectedLosslessUrls.clear()
            }
        }

        private val presentation = Regex("(?i)\\s*[\\[(](?:official\\s+)?(?:music\\s+)?(?:video|audio|lyric\\s+video|lyrics|visualizer|hd|4k|full\\s+song|from\\s+\"[^\"]+\")[)\\]]")
        private val presentationSuffix = Regex("(?i)\\s*[-|•]\\s*(?:official\\s+)?(?:music\\s+)?(?:video|audio|lyric\\s+video|lyrics|visualizer|hd|4k)\\b(?=\\s*(?:$|[-|•\\[(]))")
        private val officialSuffix = Regex("(?i)\\s+(?:official\\s+(?:music\\s+)?(?:audio|video)|lyric\\s+video)\\b(?:\\s+(?:hd|4k)\\b)?")
        private val topicSuffix = Regex("(?i)\\s*-\\s*topic\\b")
        private val unknownArtists = Regex("(?i)\\b(?:various\\s+artists|online\\s+artist)\\b")
        private val unknownArtistNames = setOf("", "unknown", "unknown artist", "various", "various artists", "internet archive")

        internal fun matchesInitialLossless(requested: MusicTrack, candidate: MusicTrack): Boolean =
            matchesLosslessUpgrade(requested, candidate)

        internal fun matchesLosslessUpgrade(requested: MusicTrack, candidate: MusicTrack): Boolean =
            archiveMatchConfidence(requested, candidate) != null

        internal fun archiveMatchConfidence(requested: MusicTrack, candidate: MusicTrack): Int? =
            if (candidate.isLossless && ArchiveFileKey.nativeTransport(candidate.audioUrl)?.playableContainer == true)
                ArchiveRecordingIdentity.confidence(requested, candidate) else null

        private fun uriHost(url: String?): String? {
            if (url.isNullOrBlank()) return null
            return runCatching { Uri.parse(url)?.host }.getOrNull() ?: run {
                val withoutScheme = url.substringAfter("://", "")
                if (withoutScheme.isEmpty()) null
                else withoutScheme.substringBefore('/').substringBefore('?').substringBefore(':')
            }
        }

        private fun uriScheme(url: String?): String? {
            if (url.isNullOrBlank()) return null
            return runCatching { Uri.parse(url)?.scheme }.getOrNull() ?: run {
                val idx = url.indexOf("://")
                if (idx != -1) url.substring(0, idx).lowercase() else null
            }
        }

        private fun safeVideoIdFromUri(url: String?): String? = url?.let { YouTubeAudioStreamService.videoIdFromReference("", it) }

        private fun selectedVideoId(track: MusicTrack): String? =
            YouTubeAudioStreamService.videoIdFromReference(track.id, track.audioUrl)

        private fun archiveTransport(url: String): Boolean = uriHost(url)?.let {
            it == "archive.org" || it.endsWith(".archive.org")
        } == true

        internal fun needsResolution(track: MusicTrack): Boolean {
            if (com.example.data.model.isLocalRecording(track.id)) return false
            if (!isValidStreamUrl(track.audioUrl)) return true
            // Downloaded files must continue to work offline. Persisted optional upgrades,
            // however, must not become the initial source on a later catalog selection.
            val scheme = uriScheme(track.audioUrl)
            if (scheme in setOf("file", "content")) return false
            return true // Every remote entry point must apply the currently active quality tier.
        }

        internal fun isValidStreamUrl(url: String?): Boolean {
            if (url.isNullOrBlank() || url.contains("placeholder", true) || url.startsWith("yt_")) return false
            val scheme = uriScheme(url)
            val host = uriHost(url)
            val uri = runCatching { Uri.parse(url) }.getOrNull()
            return when (scheme) {
                "xtreme-youtube", "xtreme-sabr" -> (uri?.let { YouTubeAudioStreamService.videoIdFromUri(it) != null } ?: false)
                    || safeVideoIdFromUri(url) != null
                "https", "http" -> !host.isNullOrBlank() &&
                    (!(host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be") ||
                        YouTubeAudioStreamService.isMediaUrl(url))
                "file", "content" -> (uri?.path?.isNotBlank() == true) || !url.substringAfter("://", "").isBlank()
                else -> false
            }
        }

        internal fun extractCleanTitle(title: String, artist: String = ""): String {
            var cleaned = CatalogNames.clean(title)
            if (cleaned.contains(" - ")) {
                val artistKey = CatalogNames.normalize(extractCleanArtist(artist))
                val prefix = cleaned.substringBefore(" - ")
                if (artistKey !in unknownArtistNames && CatalogNames.normalize(extractCleanArtist(prefix)) == artistKey)
                    cleaned = cleaned.substringAfter(" - ")
            }
            // Live, remix, acoustic, edits, featured credits and remaster years remain identity.
            return cleaned.replace(presentation, "").replace(presentationSuffix, "")
                .replace(officialSuffix, "").trim()
        }
        internal fun extractCleanArtist(artist: String): String = artist.replace(topicSuffix, "")
            .replace(unknownArtists, "").trim()
        internal fun matches(requested: MusicTrack, candidate: MusicTrack): Boolean =
            RecordingIdentity.providerConfidence(requested, candidate) != null
    }
}

/** Prepare at most four eligible providers. Priority wins whenever ordering is strict. */
internal suspend fun <T : Any> resolveProviderCandidates(sources: List<PlaybackSource>,
    defer: (PlaybackSource) -> Boolean = { false },
    priorityGraceMs: (PlaybackSource) -> Long? = { null },
    resolve: suspend (PlaybackSource) -> T?): T? = coroutineScope {
    if (sources.isEmpty()) return@coroutineScope null
    val slots = Semaphore(4)
    val addonSlots = Semaphore(2)
    suspend fun limited(source: PlaybackSource): T? = if (source.kind == PlaybackSourceKind.ADDON)
        addonSlots.withPermit { slots.withPermit { resolve(source) } }
    else slots.withPermit { resolve(source) }
    val primary = async { limited(sources.first()) }
    val requests = listOf(primary) + sources.drop(1).map { source -> async(start = CoroutineStart.LAZY) {
        suspend fun lookup(): T? {
            // A fast primary needs no speculative network work. Failure releases
            // fallbacks immediately; a slow primary gets only a short head start.
            val primaryReady = try { withTimeoutOrNull(250L) { primary.await() != null } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { false }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (primaryReady == true) return null
            return limited(source)
        }
        // Queueing behind other custom servers cannot multiply the group's
        // existing startup budget. Native fallbacks keep their own deadlines.
        if (source.kind == PlaybackSourceKind.ADDON)
            withTimeoutOrNull(StreamResolver.ADDON_STARTUP_TIMEOUT_MS) { lookup() }
        else lookup()
    } }
    val priorityWindows = sources.map { source -> priorityGraceMs(source)?.let { duration ->
        async { kotlinx.coroutines.delay(duration) }
    } }
    // Reserve admission for the native fallbacks instead of parking all of
    // them behind slow custom servers. Result selection still uses source order.
    val startOrder = (sources.indices.take(1) + sources.indices.filter {
        sources[it].kind != PlaybackSourceKind.ADDON
    } + sources.indices).distinct()
    startOrder.forEach { requests[it].start() }
    try {
        while (true) {
            // A completed fallback can win only after all mandatory predecessors
            // fail. Pending optional discovery may continue via the existing upgrade path.
            for (index in requests.indices) {
                val request = requests[index]
                if (request.isCompleted) request.await()?.let { return@coroutineScope it }
                else if (!defer(sources[index]) && priorityWindows[index]?.isCompleted != true) break
            }
            val pending = requests.filterNot { it.isCompleted }
            if (pending.isEmpty()) {
                // A child may finish after the selection check above. Inspect
                // those final results in source order before declaring failure.
                for (request in requests) request.await()?.let { return@coroutineScope it }
                break
            }
            select<Unit> {
                pending.forEach { request -> request.onAwait { } }
                priorityWindows.filterNotNull().filterNot { it.isCompleted }.forEach { it.onAwait { } }
            }
        }
        null
    } finally {
        requests.forEach { it.cancel() }
        priorityWindows.filterNotNull().forEach { it.cancel() }
    }
}
