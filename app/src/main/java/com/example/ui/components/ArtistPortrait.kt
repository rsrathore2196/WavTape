package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import com.example.data.repository.ArtistPhotoRepository
import com.example.data.repository.CatalogArtist
import com.example.ui.theme.PresetAccentGradient
import com.example.ui.theme.XtremeLightBlue
import com.example.ui.theme.brandGradientMask
import com.example.ui.util.ARTWORK_METADATA_PARAMETER
import com.example.ui.util.ArtworkRequestMetadata
import com.example.ui.util.LocalArtworkRequestsActive
import com.example.ui.util.rememberOptimizedImageRequest
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first

@Composable
fun ArtistPortrait(artist: CatalogArtist, modifier: Modifier = Modifier,
    deferEnrichment: Boolean = false, targetSize: Int = 400,
    backgroundColor: Color = Color(0xFF163255), enrichmentAllowed: Boolean = true,
    placeholderGradient: PresetAccentGradient? = null,
    beforeArtwork: (suspend (String) -> Unit)? = null,
    onArtwork: ((source: String, bitmap: Bitmap?) -> Unit)? = null) {
    val context = LocalContext.current.applicationContext
    val active = LocalArtworkRequestsActive.current
    val mayEnrich by rememberUpdatedState(enrichmentAllowed)
    val currentArtist by rememberUpdatedState(artist)
    val started = remember(artist.id, artist.name, artist.musicBrainzId) { android.os.SystemClock.elapsedRealtime() }
    var retries by remember(artist.name, artist.id, artist.musicBrainzId) { mutableIntStateOf(0) }
    var failedUrls by remember(artist.name, artist.id, artist.musicBrainzId) { mutableStateOf(emptySet<String>()) }
    var photo by remember(artist.id, artist.name, artist.musicBrainzId) {
        mutableStateOf(ArtistPhotoRepository.initialPhoto(artist))
    }
    LaunchedEffect(artist.id, artist.name, artist.musicBrainzId, artist.image, retries, active) {
        photo = ArtistPhotoRepository.initialPhoto(artist) ?: photo
        if (!active) return@LaunchedEffect
        coroutineScope {
            // An enriched detail identity can improve a Home portrait while Home
            // remains composed underneath the destination. Observe that same cache.
            launch { ArtistPhotoRepository.observePhoto(artist).collect { resolved ->
                photo = resolved ?: ArtistPhotoRepository.initialPhoto(currentArtist) ?: photo
            } }
            // The repository serves saved portraits first, resolves visible misses
            // with bounded IO, and schedules stale-image upgrades independently.
            // When enrichment is already allowed, photo() handles the disk lookup itself.
            if (photo == null && !mayEnrich) {
                ArtistPhotoRepository.restoreSaved(context, listOf(currentArtist))
                photo = ArtistPhotoRepository.initialPhoto(currentArtist) ?: photo
            }
            snapshotFlow { mayEnrich }.first { it }
            val resolved = try { ArtistPhotoRepository.photo(context, currentArtist, refreshInBackground = !deferEnrichment) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { ArtistPhotoRepository.cachedPhoto(artist) }
            photo = ArtistPhotoRepository.initialPhoto(currentArtist) ?: resolved ?: photo
            awaitCancellation()
        }
    }
    val displayed = photo?.takeUnless { it in failedUrls }
    val currentSource by rememberUpdatedState(displayed)
    var photoReady by remember(displayed) { mutableStateOf(false) }
    val request = rememberOptimizedImageRequest(url = displayed.orEmpty(), targetSize = targetSize,
        crossfadeEnabled = false, preferStableArtwork = deferEnrichment)
    val readPixels = onArtwork != null
    val prepare by rememberUpdatedState(beforeArtwork)
    var preparedSource by remember(artist.id, artist.name) { mutableStateOf<String?>(null) }
    LaunchedEffect(displayed, active) {
        if (active && displayed != null && preparedSource != displayed) {
            prepare?.invoke(displayed)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            preparedSource = displayed
        }
    }
    var retainedPainter by remember(artist.id, artist.name) {
        mutableStateOf<androidx.compose.ui.graphics.painter.Painter?>(null)
    }
    val portraitRequest = remember(request, readPixels) {
        // The shelf blurs the same decoded portrait. A software decode avoids a GPU readback.
        if (readPixels) request.newBuilder().allowHardware(false).bitmapConfig(Bitmap.Config.ARGB_8888).build()
        else request
    }
    Box(modifier.background(backgroundColor), contentAlignment = Alignment.Center) {
        if (placeholderGradient == null || !photoReady) {
            Icon(Icons.Default.Person, contentDescription = null,
                tint = if (placeholderGradient == null) XtremeLightBlue else Color.White,
                modifier = Modifier.fillMaxSize(0.55f).brandGradientMask(placeholderGradient))
        }
        if (beforeArtwork != null && displayed != preparedSource) {
            retainedPainter?.let { painter ->
                androidx.compose.foundation.Image(painter, artist.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        } else AsyncImage(model = portraitRequest,
            contentDescription = artist.name, contentScale = ContentScale.Crop,
            placeholder = retainedPainter, error = retainedPainter,
            onSuccess = { state ->
                val source = state.result.request.parameters.value<ArtworkRequestMetadata>(ARTWORK_METADATA_PARAMETER)?.providerUrl
                if (displayed == currentSource && (!readPixels || source == currentSource)) {
                    if (placeholderGradient != null) photoReady = true
                    if (readPixels && source != null) {
                        retainedPainter = state.painter
                        onArtwork.invoke(source, (state.result.drawable as? BitmapDrawable)?.bitmap)
                    }
                }
                android.util.Log.d("ArtistPortrait", "coil-ready key=${artist.name.hashCode()} elapsedMs=${android.os.SystemClock.elapsedRealtime() - started}")
            },
            onError = { state ->
                if (displayed != null && displayed == currentSource) {
                    onArtwork?.let { receive ->
                        val source = state.result.request.parameters.value<ArtworkRequestMetadata>(ARTWORK_METADATA_PARAMETER)?.providerUrl
                        if (source == displayed) receive(displayed, null)
                    }
                    failedUrls = failedUrls + displayed
                    if (displayed == ArtistPhotoRepository.cachedPhoto(artist)) {
                        ArtistPhotoRepository.rejectPhoto(displayed)
                        if (retries < 2) retries++
                    }
                }
            }, modifier = Modifier.fillMaxSize())
    }
}
