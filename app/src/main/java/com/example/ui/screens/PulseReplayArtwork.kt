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

internal fun replayArtworkKey(url: String, track: MusicTrack?, artistName: String?) =
    Triple(url, track?.id.orEmpty(), artistName.orEmpty())

internal fun replayTrack(song: PulseReplayTrack) =
    MusicTrack(song.trackId, song.title, song.artist, song.album, 0, song.coverUrl, "")

internal fun replayArtist(artist: PulseReplayArtist) = ArtistPhotoRepository.cachedArtist(artist.name).let {
    it.copy(id = artist.artistId.ifBlank { it.id }, name = artist.name)
}

internal fun replayArtistTrack(artist: PulseReplayArtist) =
    MusicTrack(artist.artworkTrackId, "", artist.name, "", 0, "", "").takeIf { it.id.isNotBlank() }

internal fun replayAlbumTrack(album: PulseReplayAlbum) =
    MusicTrack(album.trackId, "", album.artist, album.title, 0, album.coverUrl, "")

internal fun replayPeakDayTrack(day: PulseReplayPeakDay) =
    MusicTrack(day.topTrackId, day.topTrackTitle, "", "", 0, day.topTrackCoverUrl, "")

internal fun replayCollageRequests(snapshot: PulseReplaySnapshot): List<Pair<String, MusicTrack?>> =
    (snapshot.collageArtworkUrls.filter(String::isNotBlank).map { url ->
        url to (snapshot.topSongs.find { it.coverUrl == url }?.let(::replayTrack)
            ?: snapshot.topAlbums.find { it.coverUrl == url }?.let(::replayAlbumTrack))
    } + snapshot.topSongs.filter { it.coverUrl.isBlank() }.map { "" to replayTrack(it) })
        .distinctBy { (url, track) -> replayArtworkKey(url, track, null) }.take(15)

/** Prepare one bounded image per story item and keep it available while slides change. */
internal suspend fun prepareReplayArtwork(
    context: Context,
    snapshot: PulseReplaySnapshot,
    onImage: (ReplayArtworkKey, ImageBitmap) -> Unit
) = coroutineScope {
    val permits = Semaphore(4)
    val scheduled = mutableSetOf<ReplayArtworkKey>()
    val collage = replayCollageRequests(snapshot)
    fun enqueue(url: String, track: MusicTrack?, artist: CatalogArtist? = null) {
        if (url.isBlank() && track?.id.isNullOrBlank() && artist == null) return
        val key = replayArtworkKey(url, track, artist?.name)
        if (!scheduled.add(key)) return
        launch {
            permits.withPermit {
                withTimeoutOrNull(9_000L) {
                    loadListeningArtwork(context, url, 360, track, artist = artist)
                }?.let { onImage(key, it.asImageBitmap()) }
            }
        }
    }
    // Prioritize images on the opening/reveal slides before the remaining collage tiles.
    snapshot.topSongs.firstOrNull()?.let { enqueue(it.coverUrl, replayTrack(it)) }
    snapshot.topArtists.firstOrNull()?.let { enqueue(it.imageUrl, replayArtistTrack(it), replayArtist(it)) }
    snapshot.peakDay?.let { enqueue(it.topTrackCoverUrl, replayPeakDayTrack(it)) }
    for ((url, track) in collage.take(4)) enqueue(url, track)
    snapshot.topArtists.forEach { enqueue(it.imageUrl, replayArtistTrack(it), replayArtist(it)) }
    snapshot.topSongs.forEach { enqueue(it.coverUrl, replayTrack(it)) }
    snapshot.topAlbums.forEach { enqueue(it.coverUrl, replayAlbumTrack(it)) }
    for ((url, track) in collage) enqueue(url, track)
}
