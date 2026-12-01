package com.example.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.session.CacheBitmapLoader
import coil.Coil
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Scale
import com.example.performance.AppDispatchers
import com.example.data.model.MusicTrack
import com.example.data.remote.YouTubePlayerArtworkResolver
import com.example.data.remote.playerCoverLookupIdentity
import com.example.data.remote.resolveYouTubePlayerCoverOnDemand
import com.example.ui.util.cachedPlayerCover
import com.example.ui.util.isSquareArtworkDimensions
import com.example.ui.util.providerArtworkUrl
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** System media artwork uses the same recording's larger cover, independent of thumbnail sizes in the UI. */
@UnstableApi
internal class SessionArtworkLoader(
    private val context: Context,
    private val scope: CoroutineScope,
    private val trackForMetadata: (MediaMetadata) -> MusicTrack?,
    private val resolveCover: suspend (MusicTrack) -> String? = { resolveYouTubePlayerCoverOnDemand(it, sessionUrgency) },
    private val decodeCover: (suspend (Uri) -> Bitmap?)? = null
) : BitmapLoader {
    private val embedded = DataSourceBitmapLoader(DataSourceBitmapLoader.DEFAULT_EXECUTOR_SERVICE.get(),
        DefaultDataSource.Factory(context), BitmapFactory.Options(), MAX_SIZE)
    private val originals = CacheBitmapLoader(this)
    private data class SongRequest(val identity: String, val preferredCover: String?, val future: ListenableFuture<Bitmap>)
    private var lastSong: SongRequest? = null

    override fun supportsMimeType(mimeType: String): Boolean = embedded.supportsMimeType(mimeType)
    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = embedded.decodeBitmap(data)

    // Media3 uses this method for both the media notification and the platform session.
    @Synchronized
    override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap>? {
        val track = trackForMetadata(metadata) ?: return originals.loadBitmapFromMetadata(metadata)
        if (!YouTubePlayerArtworkResolver.needsSongCover(track)) {
            lastSong?.future?.cancel(false)
            lastSong = null
            return originals.loadBitmapFromMetadata(metadata)
        }
        val renderedCover = cachedPlayerCover(track)?.url
        val key = playerCoverLookupIdentity(track)
        lastSong?.takeIf { request ->
            request.identity == key && !request.future.isCancelled && (!request.future.isDone ||
                request.preferredCover == renderedCover && runCatching { Futures.getDone(request.future) }.isSuccess)
        }?.let { return it.future }
        lastSong?.future?.cancel(false)
        val future = loadAsync { result ->
            val cover = renderedCover ?: withTimeoutOrNull(12_000L) {
                try { resolveCover(track) } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            }
            val bitmap = cover?.takeIf(YouTubePlayerArtworkResolver::validSongImageUrl)
                ?.let { readBitmap(Uri.parse(it), requireSquare = true) }
            if (bitmap != null) result.set(bitmap)
            else {
                val original = metadata.artworkData?.let(::decodeBitmap) ?: metadata.artworkUri?.let(::loadBitmap)
                if (original != null) result.setFuture(original)
                else result.setException(IOException("Media artwork is unavailable"))
            }
        }
        lastSong = SongRequest(key, renderedCover, future)
        return future
    }

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = loadAsync { result ->
        val bitmap = readBitmap(uri, requireSquare = false) ?: throw IOException("Media artwork is unavailable")
        result.set(bitmap)
    }

    private suspend fun readBitmap(uri: Uri, requireSquare: Boolean): Bitmap? {
        for (candidate in artworkCandidates(uri)) {
            val bitmap = (if (decodeCover != null) decodeCover.invoke(candidate) else {
                val request = ImageRequest.Builder(context)
                    .data(candidate).size(MAX_SIZE, MAX_SIZE).scale(Scale.FIT).precision(Precision.INEXACT)
                    .allowHardware(false).build()
                val loaded = Coil.imageLoader(context).execute(request) as? SuccessResult
                (loaded?.drawable as? BitmapDrawable)?.bitmap
            }) ?: continue
            if (requireSquare && !isSquareArtworkDimensions(bitmap.width, bitmap.height)) continue
            val largest = maxOf(bitmap.width, bitmap.height)
            return if (largest <= MAX_SIZE) bitmap else Bitmap.createScaledBitmap(bitmap,
                (bitmap.width.toLong() * MAX_SIZE / largest).toInt().coerceAtLeast(1),
                (bitmap.height.toLong() * MAX_SIZE / largest).toInt().coerceAtLeast(1), true)
        }
        return null
    }

    private fun loadAsync(block: suspend (SettableFuture<Bitmap>) -> Unit): ListenableFuture<Bitmap> {
        val result = SettableFuture.create<Bitmap>()
        val load = scope.launch(AppDispatchers.Io) {
            try {
                block(result)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                result.setException(failure)
            }
        }
        load.invokeOnCompletion { error -> if (error != null) result.setException(error) }
        result.addListener({ if (result.isCancelled) load.cancel() }, MoreExecutors.directExecutor())
        return result
    }

    internal companion object {
        const val MAX_SIZE = 1024
        private val sessionUrgency = MutableStateFlow(false)
        fun artworkCandidates(uri: Uri): List<Uri> {
            val source = uri.toString()
            val larger = providerArtworkUrl(source, MAX_SIZE)
            return if (larger == source) listOf(uri) else listOf(Uri.parse(larger), uri)
        }
    }
}
