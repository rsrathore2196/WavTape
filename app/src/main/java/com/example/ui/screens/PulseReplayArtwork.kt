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
import com.example.data.model.MusicTrack
import com.example.data.repository.ArtistPhotoRepository
import com.example.data.repository.CatalogArtist
import com.example.ui.util.loadListeningArtwork
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal typealias ReplayArtworkKey = Triple<String, String, String>
internal val LocalPreparedReplayArtwork = staticCompositionLocalOf<Map<ReplayArtworkKey, ImageBitmap>?> { null }
internal val LocalPreparedReplayArtworkReady = staticCompositionLocalOf { false }
internal val LocalPreparedReplayArtworkSaver = staticCompositionLocalOf<((ReplayArtworkKey, ImageBitmap) -> Unit)?> { null }

internal fun replayArtworkKey(url: String, track: MusicTrack?, artistName: String?) =
    Triple(url, track?.id.orEmpty(), artistName.orEmpty())

internal fun Map<ReplayArtworkKey, ImageBitmap>.lookupReplayArtwork(
    url: String,
    track: MusicTrack?,
    artistName: String?
): ImageBitmap? {
    val exact = this[replayArtworkKey(url, track, artistName)]
    if (exact != null) return exact
    if (!artistName.isNullOrBlank()) return null
    val trackId = track?.id.orEmpty()
    if (trackId.isNotBlank()) {
        entries.firstOrNull { (key, _) -> key.third.isEmpty() && key.second == trackId }?.value?.let { return it }
    }
    if (url.isNotBlank()) {
        entries.firstOrNull { (key, _) -> key.third.isEmpty() && key.first == url }?.value?.let { return it }
    }
    return null
}

internal fun replayTrack(song: PulseReplayTrack) =
    MusicTrack(song.trackId, song.title, song.artist, song.album, 0, song.coverUrl, "")

internal fun replayArtist(artist: PulseReplayArtist) = ArtistPhotoRepository.cachedArtist(artist.name).let {
    it.copy(id = artist.artistId.ifBlank { it.id }, name = artist.name)
}

internal fun replayArtistTrack(artist: PulseReplayArtist) =
    MusicTrack(artist.artworkTrackId, "", artist.name, "", 0, "", "").takeIf { it.id.isNotBlank() }

internal fun replayAlbumTrack(album: PulseReplayAlbum, snapshot: PulseReplaySnapshot? = null): MusicTrack {
    val matched = snapshot?.topSongs?.firstOrNull { album.trackId.isNotBlank() && it.trackId == album.trackId }
    return MusicTrack(
        id = album.trackId,
        title = matched?.title.orEmpty(),
        artist = album.artist.ifBlank { matched?.artist.orEmpty() },
        album = album.title,
        durationMs = 0,
        coverUrl = album.coverUrl.ifBlank { matched?.coverUrl.orEmpty() },
        audioUrl = ""
    )
}

internal fun replayPeakDayTrack(day: PulseReplayPeakDay, snapshot: PulseReplaySnapshot? = null): MusicTrack {
    val matched = snapshot?.topSongs?.firstOrNull {
        (day.topTrackId.isNotBlank() && it.trackId == day.topTrackId) ||
            (day.topTrackTitle.isNotBlank() && it.title.equals(day.topTrackTitle, ignoreCase = true))
    }
    return MusicTrack(
        id = day.topTrackId.ifBlank { matched?.trackId.orEmpty() },
        title = day.topTrackTitle.ifBlank { matched?.title.orEmpty() },
        artist = matched?.artist.orEmpty(),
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
        .distinctBy { (url, track) -> replayArtworkKey(url, track, null) }.take(15)

/** Prepare one bounded image per story item and keep it available while slides change. */
internal suspend fun prepareReplayArtwork(
    context: Context,
    snapshot: PulseReplaySnapshot,
    onImage: (ReplayArtworkKey, ImageBitmap) -> Unit
) = coroutineScope {
    // Match Coil's coldArtworkRequests concurrency so queued jobs don't burn per-item timeouts waiting.
    val permits = Semaphore(2)
    val scheduled = mutableSetOf<ReplayArtworkKey>()
    val collage = replayCollageRequests(snapshot)
    fun enqueue(url: String, track: MusicTrack?, artist: CatalogArtist? = null) {
        if (url.isBlank() && track?.id.isNullOrBlank() && artist == null) return
        val key = replayArtworkKey(url, track, artist?.name)
        if (!scheduled.add(key)) return
        launch {
            permits.withPermit {
                withTimeoutOrNull(15_000L) {
                    loadListeningArtwork(context, url, 360, track, artist = artist)
                }?.let { onImage(key, it.asImageBitmap()) }
            }
        }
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
}
