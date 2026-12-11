package com.example.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil.imageLoader
import coil.request.SuccessResult
import com.example.data.cache.ArtistArtwork
import com.example.data.cache.ArtistBackdropCache
import com.example.data.model.MusicTrack
import com.example.data.model.NativeShelfKind
import com.example.data.model.ServerHomeItem
import com.example.data.model.ServerHomeShelf
import com.example.data.model.nativeKind
import com.example.data.model.requiresSongArtwork
import com.example.data.remote.YouTubeHeroArtworkResolver
import com.example.data.remote.YouTubePlayerArtworkResolver
import com.example.data.remote.cachedNativeSongCover
import com.example.data.repository.ArtistPhotoRepository
import com.example.data.repository.CatalogArtist
import com.example.performance.ArtworkWork
import com.example.performance.BackgroundWorkCoordinator
import com.example.ui.util.ArtworkVisibility
import com.example.ui.util.ImageConfig
import com.example.ui.util.LocalArtworkRequestsActive
import com.example.ui.util.buildHeroArtworkRequest
import com.example.ui.util.buildOptimizedImageRequest
import com.example.ui.util.nativeSongArtworkFallbacks
import com.example.ui.viewmodel.MostListenedArtist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface HomeArtwork {
    suspend fun load(context: Context, visibility: ArtworkVisibility): Boolean

    data class Cover(val url: String, val bounds: IntSize, val target: Int, val track: MusicTrack? = null,
        val square: Boolean = false, val nativeFrame: Boolean = false) : HomeArtwork {
        override suspend fun load(context: Context, visibility: ArtworkVisibility): Boolean {
            if (url.isBlank() && track == null) return false
            return context.imageLoader.execute(buildOptimizedImageRequest(context, url, target, track,
                decodeSize = bounds, visibility = visibility, visibleThumbnail = true,
                requireSquareSongArtwork = square, preserveAspectRatio = nativeFrame,
                allowVideoFallback = if (nativeFrame || square) false else null)) is SuccessResult
        }
    }

    data class Portrait(val artist: CatalogArtist, val pixels: Int, val target: Int) : HomeArtwork {
        override suspend fun load(context: Context, visibility: ArtworkVisibility): Boolean {
            val source = ArtistPhotoRepository.initialPhoto(artist)
                ?: ArtistPhotoRepository.photo(context, artist, refreshInBackground = false) ?: return false
            ArtistBackdropCache.restore(context, source)
            val request = buildOptimizedImageRequest(context, source, target, track = null,
                decodeSize = IntSize(pixels, pixels), visibility = visibility, visibleThumbnail = true)
                .newBuilder().allowHardware(false).bitmapConfig(Bitmap.Config.ARGB_8888).build()
            val result = context.imageLoader.execute(request) as? SuccessResult ?: return false
            (result.drawable as? BitmapDrawable)?.bitmap?.let {
                ArtistBackdropCache.prepare(context, ArtistArtwork(source, it))
            }
            return true
        }
    }

    data class Hero(val track: MusicTrack, val bounds: IntSize) : HomeArtwork {
        override suspend fun load(context: Context, visibility: ArtworkVisibility): Boolean {
            val source = YouTubeHeroArtworkResolver.initial(track) ?: com.example.ui.util.loadVisibleHeroArtwork {
                com.example.data.remote.resolveYouTubeHeroArtwork(track)
            } ?: return false
            return context.imageLoader.execute(buildHeroArtworkRequest(context, source, bounds, visibility)) is SuccessResult
        }
    }
}

internal fun Density.homeArtSize(width: Dp, height: Dp = width) =
    IntSize(width.roundToPx().coerceIn(1, 1500), height.roundToPx().coerceIn(1, 1500))

internal fun Density.recentHomeArt(track: MusicTrack, quickPick: Boolean) =
    HomeArtwork.Cover(track.coverUrl, homeArtSize(52.dp, if (quickPick) 52.dp else HomeShelfTrackHeight), 100, track)

internal fun Density.artistHomeArt(artist: MostListenedArtist) =
    HomeArtwork.Portrait(homeCatalogArtist(artist), 88.dp.roundToPx().coerceAtLeast(1), 176.dp.roundToPx().coerceAtLeast(1))

internal fun Density.moodHomeArt(urls: List<String>): List<HomeArtwork> =
    urls.take(3).mapIndexed { index, url -> HomeArtwork.Cover(url, moodCoverDecodeSize(this, index == 0), 192, square = true) }

internal fun Density.homeShelfArt(shelf: ServerHomeShelf, index: Int): List<HomeArtwork> {
    return when (shelf.nativeKind()) {
        NativeShelfKind.QUICK_PICKS -> shelf.tracks.drop(index * QUICK_PICKS_ROWS).take(QUICK_PICKS_ROWS).map { recentHomeArt(it, true) }
        NativeShelfKind.MUSIC_VIDEOS -> shelf.items.asSequence().filterIsInstance<ServerHomeItem.Song>().drop(index).firstOrNull()?.let {
            val size = homeArtSize(224.dp, 126.dp)
            listOf(HomeArtwork.Cover(it.landscapeThumbnail.ifBlank { it.track.coverUrl }, size, size.width))
        }.orEmpty()
        else -> homeCardArt(shelf.tracks, shelf.items, shelf.requiresSongArtwork(), index)
    }
}

internal fun Density.homeCardArt(tracks: List<MusicTrack>, items: List<ServerHomeItem>, nativeSong: Boolean, index: Int): List<HomeArtwork> {
    val item = items.getOrNull(index)
    val track = (item as? ServerHomeItem.Song)?.track ?: tracks.getOrNull(index).takeIf { items.isEmpty() }
    val landscape = nativeSong && track != null
    val bounds = if (landscape) homeArtSize(224.dp, 126.dp) else homeArtSize(HomeSquareCardSize)
    val square = if (landscape) cachedNativeSongCover(track)
        ?: (item as? ServerHomeItem.Song)?.squareSongThumbnail?.takeIf(YouTubePlayerArtworkResolver::validSongImageUrl)
        else null
    val url = when (item) {
        is ServerHomeItem.Album -> item.album.image
        is ServerHomeItem.Playlist -> item.playlist.image
        else -> if (landscape) square ?: nativeSongArtworkFallbacks(track,
            (item as? ServerHomeItem.Song)?.landscapeThumbnail.orEmpty()).firstOrNull().orEmpty()
        else track?.coverUrl.orEmpty()
    }
    return if (url.isBlank() && track == null) emptyList()
    else listOf(HomeArtwork.Cover(url, bounds, ImageConfig.RECOMMENDATION_CARD_SIZE, track,
        square = square != null, nativeFrame = landscape && square == null))
}

internal fun upcomingHomeArtworkIndex(first: Int, last: Int, backward: Boolean, itemCount: Int): Int? =
    (if (backward) first - 1 else last + 1).takeIf { it in 0 until itemCount }

/** Uses the data of the adjacent item even if Compose never precomposes it. */
@Composable
internal fun PrefetchHomeArtwork(state: LazyListState, count: Int, active: Boolean = LocalArtworkRequestsActive.current,
    targets: Density.(Int) -> List<HomeArtwork>) {
    val context = LocalContext.current.applicationContext
    val density = LocalDensity.current
    val read = rememberUpdatedState(targets)
    val itemCount = rememberUpdatedState(count)
    LaunchedEffect(state, context, density, active) {
        if (!active) return@LaunchedEffect
        data class Flight(val visibility: ArtworkVisibility, val job: Job)
        val flights = mutableMapOf<HomeArtwork, Flight>()
        val completed = LruCache<HomeArtwork, Boolean>(32)
        snapshotFlow {
            val visible = state.layoutInfo.visibleItemsInfo
            val resolve = read.value
            val next = visible.firstOrNull()?.let {
                upcomingHomeArtworkIndex(it.index, visible.last().index, state.lastScrolledBackward, itemCount.value)
            }
            val upcoming = next?.let { resolve(density, it) }.orEmpty().take(4)
            val visibleIndices = visible.map { it.index }
            Triple(upcoming, visibleIndices, resolve)
        }.collect { (upcoming, indices, resolve) ->
            val visible = if (flights.isEmpty()) emptySet() else indices.flatMap { resolve(density, it) }.toSet()
            flights.entries.removeAll { (target, flight) ->
                when {
                    flight.job.isCompleted -> true
                    target in visible -> {
                        if (flight.visibility.upcoming.compareAndSet(true, false)) BackgroundWorkCoordinator.admissionChanged()
                        false
                    }
                    target in upcoming -> {
                        flight.visibility.upcoming.value = true
                        false
                    }
                    else -> {
                        flight.job.cancel()
                        true
                    }
                }
            }
            for (target in upcoming) {
                if (target in visible || target in flights || completed.get(target) == true || flights.size >= 4) continue
                val visibility = ArtworkVisibility(true).apply { this.upcoming.value = true; homePrefetch = true }
                val job = launch(start = CoroutineStart.LAZY) {
                    try {
                        withContext(ArtworkWork { !visibility.upcoming.value }) {
                            if (target.load(context, visibility)) completed.put(target, true)
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { /* A visible request can retry without inheriting a failed prefetch. */ }
                }
                flights[target] = Flight(visibility, job)
                job.start()
            }
        }
    }
}
