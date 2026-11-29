package com.example.ui.util

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.size.Precision
import com.example.data.model.MusicTrack
import com.example.data.remote.YouTubeHeroArtworkResolver
import com.example.data.remote.heroArtworkIdentity
import com.example.performance.AppDispatchers
import com.example.recommendation.DiscoveryRequestCoordinator
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException

/** Only the visible Hero requests its video artwork; no playback metadata is rewritten. */
@Composable
internal fun rememberHeroArtworkRequest(track: MusicTrack, size: IntSize,
    resolve: suspend (MusicTrack) -> String?, resolveMetadata: Boolean = true): ImageRequest {
    val context = LocalContext.current
    val active = LocalArtworkRequestsActive.current
    val identity = heroArtworkIdentity(track)
    val fallback = YouTubeHeroArtworkResolver.initial(track).orEmpty()
    // LazyColumn disposes offscreen content. Retain the chosen URL, not a bitmap,
    // so returning to the Hero goes directly to the same Coil cache entry.
    var resolvedSource by rememberSaveable(identity) { mutableStateOf<String?>(null) }
    var resolved by rememberSaveable(identity) { mutableStateOf(false) }
    var refreshAfter by rememberSaveable(identity) { mutableLongStateOf(0L) }
    var retainedIdentity by rememberSaveable { mutableStateOf(identity) }
    var fallbackRetryAttempt by remember(identity, fallback) { mutableIntStateOf(0) }
    var pendingFallbackRetry by remember(identity, fallback) { mutableStateOf(false) }
    var fallbackFailed by remember(identity, fallback) { mutableStateOf(false) }
    val needsMetadata = resolveMetadata || fallback.isBlank() || fallbackFailed
    val currentResolver by rememberUpdatedState(resolve)
    LaunchedEffect(identity, active, pendingFallbackRetry) {
        if (active && pendingFallbackRetry && fallbackRetryAttempt < 2) {
            delay(450L * (fallbackRetryAttempt + 1))
            pendingFallbackRetry = false
            fallbackRetryAttempt += 1
        }
    }
    LaunchedEffect(identity, active, needsMetadata) {
        // Saveable inputs are not validated when an offscreen item is restored.
        // A track change while scrolled away must never restore the previous art.
        if (retainedIdentity != identity) {
            retainedIdentity = identity
            resolvedSource = null
            resolved = false
            refreshAfter = 0L
        }
        if (active && needsMetadata && (!resolved || System.currentTimeMillis() >= refreshAfter)) {
            val image = try { loadVisibleHeroArtwork { currentResolver(track) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            if (!image.isNullOrBlank() && image != fallback) {
                pendingFallbackRetry = false
                resolvedSource = image
            }
            resolved = true
            refreshAfter = System.currentTimeMillis() + if (image.isNullOrBlank()) 60_000L else 24 * 60 * 60_000L
        }
    }
    val displayedSource = resolvedSource.takeIf { retainedIdentity == identity } ?: fallback
    val visibility = remember(identity, displayedSource) { ArtworkVisibility(active) }
    SideEffect { visibility.active.value = active }
    return remember(context, displayedSource, fallback, size, visibility, fallbackRetryAttempt) {
        val requestedSource = displayedSource
        val fallbackPlaceholder = if (requestedSource != fallback && fallback.isNotBlank()) {
            "hero-landscape:${aspectPreservingArtworkUrl(fallback, size)}"
        } else null
        buildHeroArtworkRequest(context, requestedSource, size, visibility, fallbackPlaceholder).newBuilder()
            .apply {
                if (fallbackRetryAttempt > 0) setParameter("com.example.artwork.hero_retry", fallbackRetryAttempt, null)
            }
            .listener(
                onSuccess = { _, _ -> pendingFallbackRetry = false },
                onError = { _, _ ->
                    // A removed/unavailable video image must leave the supplied cover
                    // filling the card, rather than a failed image or a fabricated frame.
                    if (requestedSource != fallback && resolvedSource == requestedSource) {
                        resolvedSource = null
                    } else if (requestedSource == fallback) {
                        fallbackFailed = true
                        if (fallbackRetryAttempt < 2) pendingFallbackRetry = true
                    }
                }
            ).build()
    }
}

/** Optional Hero metadata shares discovery admission; audio resolution keeps priority.
 * Admission precedes the resolver's timeout, so waiting for input/playback is not
 * cached as a missing cover. The visible composition owns cancellation. */
internal suspend fun loadVisibleHeroArtwork(resolve: suspend () -> String?): String? = withContext(AppDispatchers.Io) {
    DiscoveryRequestCoordinator.withPriority(MutableStateFlow(false), awaitFrameQuiet = false) {
        DiscoveryRequestCoordinator.network { resolve() }
    }
}

/** Keep the native frame's aspect ratio when requesting a larger Google thumbnail. */
internal fun aspectPreservingArtworkUrl(source: String, size: IntSize): String {
    val host = try { java.net.URI(source).host.orEmpty().lowercase(java.util.Locale.ROOT) } catch (_: Exception) { return source }
    if (!host.endsWith(".googleusercontent.com") && !host.endsWith(".ggpht.com"))
        return providerArtworkUrl(source, maxOf(size.width, size.height))
    val width = Regex("(?:=|-)w(\\d+)").find(source)?.groupValues?.get(1)?.toIntOrNull() ?: return source
    val height = Regex("(?:=|-)h(\\d+)").find(source)?.groupValues?.get(1)?.toIntOrNull() ?: return source
    if (width <= 0 || height <= 0) return source
    // Keep established square rendition/cache identities byte-for-byte. Floating
    // point scaling followed by ceil can turn an exact 2000 tier into 2001.
    if (width == height) return providerArtworkUrl(source, maxOf(size.width, size.height))
    val factor = maxOf(1.0, size.width.toDouble() / width, size.height.toDouble() / height)
        .coerceAtMost(3000.0 / maxOf(width, height))
    val targetWidth = kotlin.math.ceil(width * factor).toInt().coerceAtLeast(width)
    val targetHeight = kotlin.math.ceil(height * factor).toInt().coerceAtLeast(height)
    return source.replace(Regex("(=|-)w\\d+")) { "${it.groupValues[1]}w$targetWidth" }
        .replace(Regex("(=|-)h\\d+")) { "${it.groupValues[1]}h$targetHeight" }
}

internal fun buildHeroArtworkRequest(context: Context, source: String, size: IntSize,
    visibility: ArtworkVisibility = ArtworkVisibility(true),
    fallbackPlaceholderKey: String? = null): ImageRequest {
    val nativeSource = aspectPreservingArtworkUrl(source, size)
    val base = buildOptimizedImageRequest(context, nativeSource, ImageConfig.HERO_BANNER_SIZE, null,
        decodeSize = size, visibility = visibility, crossfadeEnabled = true)
    val metadata = base.parameters.value<ArtworkRequestMetadata>(ARTWORK_METADATA_PARAMETER)!!
    val memory = context.imageLoader.memoryCache
    val heroKey = "hero-landscape:$nativeSource"
    val placeholderKey = listOfNotNull(
        heroKey,
        fallbackPlaceholderKey,
        nativeSource,
        source,
        providerArtworkUrl(source, 600)
    ).distinct().firstOrNull { key -> key.isNotBlank() && memory?.get(MemoryCache.Key(key)) != null }
    return base.newBuilder()
        .data(nativeSource)
        .setParameter(ARTWORK_METADATA_PARAMETER, metadata.copy(providerUrl = source, landscapeArtwork = true,
            // Use only the native source selected above. Generic video-frame
            // alternatives can reintroduce an audio upload's blurred side panels.
            allowVideoFallback = false), null)
        .memoryCacheKey(heroKey)
        .diskCacheKey(nativeSource)
        .placeholderMemoryCacheKey(placeholderKey)
        .precision(Precision.INEXACT)
        .allowRgb565(false)
        .build()
}
