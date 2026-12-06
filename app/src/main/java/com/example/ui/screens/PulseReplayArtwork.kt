package com.example.ui.screens

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.example.assistant.PulseReplayAlbum
import com.example.assistant.PulseReplayArtist
import com.example.assistant.PulseReplayPeakDay
import com.example.assistant.PulseReplaySnapshot
import com.example.assistant.PulseReplayTrack
import com.example.assistant.matchesReplayRecording
import com.example.data.model.MusicTrack
import com.example.data.repository.ArtistPhotoRepository
import com.example.data.repository.CatalogArtist
import com.example.data.repository.CatalogNames
import com.example.ui.util.loadListeningArtwork
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal typealias ReplayArtworkKey = Triple<String, String, String>
internal val LocalPreparedReplayArtwork = staticCompositionLocalOf<Map<ReplayArtworkKey, ImageBitmap>?> { null }
internal val LocalPreparedReplayArtworkReady = staticCompositionLocalOf { false }
internal val LocalPreparedReplayArtworkInFlight = staticCompositionLocalOf<Map<ReplayArtworkKey, Boolean>?> { null }
internal val LocalPreparedReplayArtworkSaver = staticCompositionLocalOf<((ReplayArtworkKey, ImageBitmap) -> Unit)?> { null }
internal val LocalReplayArtworkSession = staticCompositionLocalOf<ReplayArtworkSession?> { null }
internal val LocalReplayArtworkVisible = staticCompositionLocalOf { true }

private fun verifiedTrackIdentity(track: MusicTrack?): String {
    if (track == null) return ""
    val id = track.id.trim()
    if (id.isNotBlank()) return id
    val normTitle = CatalogNames.normalize(track.title)
    val normArtist = CatalogNames.normalize(track.artist)
    if (normTitle.isNotBlank() && normArtist.isNotBlank()) {
        return "ta:$normTitle|$normArtist"
    }
    return ""
}

internal fun replayArtworkKey(url: String, track: MusicTrack?, artistName: String?) =
    Triple(url, if (artistName.isNullOrBlank()) verifiedTrackIdentity(track) else track?.id.orEmpty(), artistName.orEmpty())

private fun canonicalRequestId(url: String, track: MusicTrack?, artistName: String?): String {
    if (!artistName.isNullOrBlank()) {
        val normArtist = CatalogNames.normalize(artistName)
        return "artist:${normArtist.ifBlank { artistName.trim().lowercase() }}"
    }
    val trackIdentity = verifiedTrackIdentity(track)
    if (trackIdentity.isNotBlank()) return "track:$trackIdentity"
    if (url.isNotBlank()) return "url:$url"
    return ""
}

internal fun Map<ReplayArtworkKey, ImageBitmap>.lookupReplayArtwork(
    url: String,
    track: MusicTrack?,
    artistName: String?
): ImageBitmap? {
    val key = replayArtworkKey(url, track, artistName)
    this[key]?.let { return it }
    if (!artistName.isNullOrBlank()) {
        val normArtist = CatalogNames.normalize(artistName)
        if (normArtist.isNotBlank()) {
            entries.firstOrNull { (k, _) ->
                k.third.isNotBlank() && CatalogNames.normalize(k.third) == normArtist
            }?.value?.let { return it }
        }
        return null
    }
    val trackIdentity = key.second
    if (trackIdentity.isNotBlank()) {
        entries.firstOrNull { (k, _) -> k.third.isEmpty() && k.second == trackIdentity }?.value?.let { return it }
    }
    if (url.isNotBlank()) {
        entries.firstOrNull { (k, _) -> k.third.isEmpty() && k.first == url }?.value?.let { return it }
    }
    return null
}

internal fun Map<ReplayArtworkKey, Boolean>.isReplayArtworkInFlight(
    url: String,
    track: MusicTrack?,
    artistName: String?
): Boolean {
    val key = replayArtworkKey(url, track, artistName)
    if (this[key] == true) return true
    if (!artistName.isNullOrBlank()) {
        val normArtist = CatalogNames.normalize(artistName)
        if (normArtist.isNotBlank()) {
            return entries.any { (k, active) ->
                active && k.third.isNotBlank() && CatalogNames.normalize(k.third) == normArtist
            }
        }
        return false
    }
    val trackIdentity = key.second
    if (trackIdentity.isNotBlank()) {
        if (entries.any { (k, active) -> active && k.third.isEmpty() && k.second == trackIdentity }) return true
    }
    if (url.isNotBlank()) {
        if (entries.any { (k, active) -> active && k.third.isEmpty() && k.first == url }) return true
    }
    return false
}

/**
 * Coalesces concurrent artwork loads for the same track/artist/URL within one Replay session so
 * slides and background preparation reuse the same in-flight request without duplicate network work,
 * while still allowing failed items to retry independently.
 */
internal class ReplayArtworkSession(
    private val scope: CoroutineScope,
    private val onResolvedUrl: (suspend (MusicTrack?, CatalogArtist?, String, String) -> Unit)? = null
) {
    private class Request(
        parent: Job?, val id: String, val sharedUrl: String?, val load: suspend () -> ImageBitmap?
    ) {
        val result = CompletableDeferred<ImageBitmap?>(parent)
        var readers = 0
        var visibleReaders = 0
        var started = false
    }

    private val lock = Any()
    private val requests = linkedMapOf<String, Request>()
    private var running = 0

    suspend fun load(
        context: Context,
        url: String,
        size: Int,
        track: MusicTrack? = null,
        artist: CatalogArtist? = null,
        visible: Boolean = true
    ): ImageBitmap? {
        val requestId = canonicalRequestId(url, track, artist?.name)
        if (requestId.isBlank()) return null
        return loadRequest(requestId, visible, url.takeIf { it.isNotBlank() && artist == null }) {
            var replacement: String? = null
            val bitmap = loadListeningArtwork(
                context = context, url = url, size = size, track = track, artist = artist,
                onResolvedUrl = onResolvedUrl?.let { { resolved -> replacement = resolved } }
            )?.asImageBitmap()
            replacement?.let { onResolvedUrl?.invoke(track, artist, url, it) }
            bitmap
        }
    }

    internal suspend fun loadRequest(
        id: String, visible: Boolean, sharedUrl: String? = null, load: suspend () -> ImageBitmap?
    ): ImageBitmap? {
        val request = synchronized(lock) {
            val shared = sharedUrl?.let { url -> requests.values.firstOrNull { it.sharedUrl == url } }
            val current = requests[id] ?: shared ?: Request(scope.coroutineContext[Job], id, sharedUrl, load)
                .also { requests[id] = it }
            current.readers++
            if (visible) current.visibleReaders++
            startPending()
            current
        }
        val image = try {
            request.result.await()
        } finally {
            synchronized(lock) {
                if (visible) request.visibleReaders--
                request.readers--
                if (request.readers == 0 && !request.started) {
                    requests.remove(request.id, request)
                    request.result.cancel()
                }
            }
        }
        // One shared cover can have multiple recording fallback paths. Only retry
        // those individually when the shared request could not decode artwork.
        return if (image == null && request.id != id) loadRequest(id, visible, load = load) else image
    }

    private fun startPending() {
        while (running < 2 && scope.isActive) {
            val pending = requests.entries.firstOrNull { !it.value.started && it.value.visibleReaders > 0 }
                ?: requests.entries.firstOrNull { !it.value.started }
                ?: return
            val (id, request) = pending
            request.started = true
            running++
            scope.launch {
                try {
                    request.result.complete(request.load())
                } catch (cancelled: CancellationException) {
                    request.result.cancel(cancelled)
                    throw cancelled
                } catch (_: Exception) {
                    request.result.complete(null)
                } finally {
                    synchronized(lock) {
                        requests.remove(id)
                        running--
                        startPending()
                    }
                }
            }
        }
    }
}

internal fun replayTrack(song: PulseReplayTrack) =
    MusicTrack(song.trackId, song.title, song.artist, song.album, 0, song.coverUrl, "")

internal fun replayArtist(artist: PulseReplayArtist) = ArtistPhotoRepository.cachedArtist(artist.name).let {
    it.copy(id = artist.artistId.ifBlank { it.id }, name = artist.name)
}

internal fun replayArtistTrack(artist: PulseReplayArtist) =
    MusicTrack(artist.artworkTrackId, "", artist.name, "", 0, "", "").takeIf { it.id.isNotBlank() }

internal fun replayAlbumTrack(
    album: PulseReplayAlbum,
    snapshot: PulseReplaySnapshot? = null,
    topSongs: List<PulseReplayTrack> = snapshot?.topSongs.orEmpty()
): MusicTrack {
    val normAlbum = CatalogNames.normalize(album.title)
    val normArtist = CatalogNames.normalize(album.artist)
    val matched = topSongs.firstOrNull { song ->
        (album.trackId.isNotBlank() && song.trackId == album.trackId) ||
            (album.trackId.isBlank() && normAlbum.isNotBlank() && normArtist.isNotBlank() &&
                CatalogNames.normalize(song.album) == normAlbum &&
                CatalogNames.normalize(song.artist) == normArtist)
    }
    return MusicTrack(
        id = album.trackId.ifBlank { matched?.trackId.orEmpty() },
        title = matched?.title.orEmpty(),
        artist = album.artist.ifBlank { matched?.artist.orEmpty() },
        album = album.title,
        durationMs = 0,
        coverUrl = album.coverUrl.ifBlank { matched?.coverUrl.orEmpty() },
        audioUrl = ""
    )
}

internal fun replayPeakDayTrack(day: PulseReplayPeakDay, snapshot: PulseReplaySnapshot? = null): MusicTrack {
    val matched = snapshot?.topSongs?.firstOrNull { song ->
        matchesReplayRecording(day.topTrackId, day.topTrackTitle, day.topTrackArtist,
            song.trackId, song.title, song.artist)
    }
    return MusicTrack(
        id = day.topTrackId.ifBlank { matched?.trackId.orEmpty() },
        title = day.topTrackTitle.ifBlank { matched?.title.orEmpty() },
        artist = day.topTrackArtist.ifBlank { matched?.artist.orEmpty() },
        album = matched?.album.orEmpty(),
        durationMs = 0,
        coverUrl = day.topTrackCoverUrl.ifBlank { matched?.coverUrl.orEmpty() },
        audioUrl = ""
    )
}

internal fun replayCollageRequests(snapshot: PulseReplaySnapshot): List<Pair<String, MusicTrack?>> =
    (snapshot.collageArtworkUrls.filter(String::isNotBlank).map { url ->
        url to (snapshot.topSongs.find { it.coverUrl == url }?.let(::replayTrack)
            ?: snapshot.topAlbums.find { it.coverUrl == url }?.let { replayAlbumTrack(it, snapshot) }
            ?: snapshot.peakDay?.takeIf { it.topTrackCoverUrl == url }?.let { replayPeakDayTrack(it, snapshot) })
    } + snapshot.topSongs.filter { it.coverUrl.isBlank() }.map { "" to replayTrack(it) }
      + snapshot.topAlbums.filter { it.coverUrl.isBlank() && it.trackId.isNotBlank() }.map { "" to replayAlbumTrack(it, snapshot) })
        .distinctBy { (url, track) ->
            canonicalRequestId(url, track, null).ifBlank { replayArtworkKey(url, track, null).toString() }
        }.take(15)

/** Prepare one bounded image per story item and keep it available while slides change. */
internal suspend fun prepareReplayArtwork(
    context: Context,
    snapshot: PulseReplaySnapshot,
    session: ReplayArtworkSession? = null,
    onItemStateChanged: ((ReplayArtworkKey, Boolean) -> Unit)? = null,
    onImage: (ReplayArtworkKey, ImageBitmap) -> Unit
) = coroutineScope {
    // Match Coil's coldArtworkRequests concurrency so queued jobs don't contend on downloads.
    val permits = Semaphore(2)
    val scheduledKeys = mutableSetOf<ReplayArtworkKey>()
    val scheduledCanonical = mutableSetOf<String>()
    val scheduledUrls = mutableSetOf<String>()
    val collage = replayCollageRequests(snapshot)

    data class QueuedItem(
        val key: ReplayArtworkKey,
        val url: String,
        val track: MusicTrack?,
        val artist: CatalogArtist?
    )
    val queue = mutableListOf<QueuedItem>()

    fun enqueue(url: String, track: MusicTrack?, artist: CatalogArtist? = null) {
        if (url.isBlank() && track?.id.isNullOrBlank() && artist == null) return
        val key = replayArtworkKey(url, track, artist?.name)
        val canonical = canonicalRequestId(url, track, artist?.name)
        // Prevent duplicate requests for the same artist, track ID, or non-blank cover URL.
        if (!scheduledKeys.add(key)) return
        if (canonical.isNotBlank() && !scheduledCanonical.add(canonical)) return
        if (artist == null && url.isNotBlank() && !scheduledUrls.add(url)) return
        queue += QueuedItem(key, url, track, artist)
    }

    // Prioritize images on the opening/reveal slides before the remaining collage tiles.
    for ((url, track) in collage.take(4)) enqueue(url, track)
    snapshot.peakDay?.let { enqueue(it.topTrackCoverUrl, replayPeakDayTrack(it, snapshot)) }
    snapshot.topArtists.firstOrNull()?.let { enqueue(it.imageUrl, replayArtistTrack(it), replayArtist(it)) }
    snapshot.topSongs.firstOrNull()?.let { enqueue(it.coverUrl, replayTrack(it)) }
    snapshot.topArtists.forEach { enqueue(it.imageUrl, replayArtistTrack(it), replayArtist(it)) }
    snapshot.topSongs.forEach { enqueue(it.coverUrl, replayTrack(it)) }
    snapshot.topAlbums.forEach { enqueue(it.coverUrl, replayAlbumTrack(it, snapshot)) }
    for ((url, track) in collage) enqueue(url, track)

    // Register every queued item as in-flight synchronously before launching, and release each
    // item independently on completion so failed items can retry without waiting for the rest.
    queue.forEach { item -> onItemStateChanged?.invoke(item.key, true) }
    queue.forEach { item ->
        launch {
            try {
                permits.withPermit {
                    val bitmap = if (session != null) {
                        session.load(context, item.url, 360, item.track, item.artist, visible = false)
                    } else {
                        loadListeningArtwork(context, item.url, 360, item.track, artist = item.artist)?.asImageBitmap()
                    }
                    if (bitmap != null) {
                        onImage(item.key, bitmap)
                    }
                }
            } finally {
                onItemStateChanged?.invoke(item.key, false)
            }
        }
    }
}
