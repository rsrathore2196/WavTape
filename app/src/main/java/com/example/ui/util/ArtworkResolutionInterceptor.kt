package com.example.ui.util

import android.graphics.drawable.BitmapDrawable
import coil.intercept.Interceptor
import coil.request.CachePolicy
import coil.request.ImageResult
import coil.request.SuccessResult
import coil.request.ErrorResult
import java.io.IOException
import coil.size.Dimension
import coil.size.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.selects.select
import java.net.URI
import com.example.performance.BackgroundWorkCoordinator

const val ARTWORK_METADATA_PARAMETER = "com.example.artwork.metadata"

/** Visibility controls unfinished work, not the content/painter/cache identity. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ArtworkVisibility internal constructor(active: Boolean) {
    internal val active = MutableStateFlow(active)
    internal val upcoming = MutableStateFlow(false)
    internal var homePrefetch = false
    internal val permitted = this.active

}

/** Provider identity and viewport ownership; no metadata search or cross-provider matching. */
data class ArtworkRequestMetadata(
    val providerUrl: String,
    val sourceDimension: Int,
    val trackId: String? = null,
    val preferStableArtwork: Boolean = false,
    val targetSize: Int = sourceDimension,
    val visibleContent: Boolean = true,
    val visibility: ArtworkVisibility? = null,
    val currentTrack: Boolean = false,
    val visibleThumbnail: Boolean = false,
    val allowVideoFallback: Boolean = true,
    val landscapeArtwork: Boolean = false,
    val requireSquareSongArtwork: Boolean = false,
    val preserveAspectRatio: Boolean = false
)

/** Real square covers may differ by a few pixels after CDN scaling; reject 4:3 / 16:9 video frames. */
internal fun isSquareArtworkDimensions(width: Int, height: Int): Boolean {
    if (width <= 0 || height <= 0) return false
    val maxSide = maxOf(width, height)
    return kotlin.math.abs(width - height) <= maxOf(4, (maxSide * 0.04f).toInt())
}

/** Small visible Home cards need a native thumbnail, not a full-player rendition. */
internal fun providerThumbnailUrl(url: String, dimension: Int): String {
    val host = try { URI(url).host?.lowercase(java.util.Locale.ROOT) } catch (_: Exception) { null }
    if (host?.endsWith(".ytimg.com") != true && host != "img.youtube.com") return providerArtworkUrl(url, dimension)
    val tier = when { dimension <= 180 -> "mqdefault"; dimension <= 360 -> "hqdefault"; dimension <= 480 -> "sddefault"; else -> "maxresdefault" }
    val sized = youtubeArtworkSize.replace(url) { "/$tier.${it.groupValues[1]}" }
    if (sized == url) return url
    val fragment = sized.indexOf('#').let { if (it < 0) sized.length else it }
    val query = sized.indexOf('?').takeIf { it in 0 until fragment } ?: return sized
    val kept = sized.substring(query + 1, fragment).split('&').filterNot { it.substringBefore('=') in setOf("sqp", "rs") }
    return sized.substring(0, query) + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + sized.substring(fragment)
}

/** Request a larger rendition of the same provider image, never a different recording. */
internal fun providerArtworkUrl(url: String, minimumDimension: Int): String {
    val host = try { URI(url).host?.lowercase(java.util.Locale.ROOT) } catch (_: Exception) { null }
        ?: return url
    val dimension = minimumDimension.coerceIn(1, 3_000)
    if (host.endsWith(".googleusercontent.com") || host.endsWith(".ggpht.com")) {
        // Music thumbnails commonly carry =w60-h60-l90-rj or =s120. Keep
        // cropping/format flags, query tokens and already larger renditions.
        val pathEnd = listOf(url.indexOf('?'), url.indexOf('#')).filter { it >= 0 }.minOrNull() ?: url.length
        val equals = url.lastIndexOf('=', pathEnd - 1)
        if (equals <= url.lastIndexOf('/', pathEnd - 1)) return url
        val suffix = url.substring(equals + 1, pathEnd)
        val resized = googleArtworkSize.replace(suffix) { match ->
            match.groupValues[1] + match.groupValues[2] +
                maxOf(match.groupValues[3].toIntOrNull() ?: dimension, dimension)
        }
        return url.substring(0, equals + 1) + resized + url.substring(pathEnd)
    }
    if (host.endsWith(".ytimg.com") || host == "img.youtube.com") {
        val resized = youtubeArtworkSize.replace(url) { "/maxresdefault.${it.groupValues[1]}" }
        // Catalog video thumbnails carry a signed resize recipe (sqp/rs). Keeping
        // that recipe on maxresdefault can still return the tiny list thumbnail.
        // Strip only those image-transform fields on recognized public thumbnails.
        if (resized != url || youtubeMaxArtworkSize.containsMatchIn(url)) {
            val fragment = resized.indexOf('#').let { if (it < 0) resized.length else it }
            val query = resized.indexOf('?').takeIf { it in 0 until fragment } ?: return resized
            val kept = resized.substring(query + 1, fragment).split('&').filterNot {
                val name = it.substringBefore('=')
                name == "sqp" || name == "rs"
            }
            return resized.substring(0, query) + (if (kept.isEmpty()) "" else "?" + kept.joinToString("&")) + resized.substring(fragment)
        }
        return resized
    }
    if (host == "saavncdn.com" || host.endsWith(".saavncdn.com")) {
        // This provider supplies covers up to 500px; never invent a larger tier.
        return providerCoverSize.replace(url) { match ->
            val requested = dimension.coerceAtMost(500)
            "${maxOf(match.groupValues[1].toInt(), requested)}x${maxOf(match.groupValues[2].toInt(), requested)}"
        }
    }
    return url
}

private fun isYouTubeArtworkUrl(url: String): Boolean {
    val host = try { URI(url).host?.lowercase(java.util.Locale.ROOT) } catch (_: Exception) { null } ?: return false
    return host.endsWith(".googleusercontent.com") || host.endsWith(".ggpht.com") ||
        host.endsWith(".ytimg.com") || host == "img.youtube.com"
}

private val googleArtworkSize = Regex("(^|-)([whs])(\\d+)(?=-|$)")
private val youtubeArtworkSize = Regex("/(?:default|mqdefault|hqdefault|sddefault)\\.(jpg|webp)(?=[?#]|$)")
private val youtubeMaxArtworkSize = Regex("/maxresdefault\\.(jpg|webp)(?=[?#]|$)")

/** Known catalog identity supplies safe alternatives when a thumbnail URL is absent or expires. */
internal fun youtubeArtworkAlternatives(trackId: String?, urls: List<String>): List<String> {
    val videoId = trackId?.takeIf { it.startsWith("yt_") }?.removePrefix("yt_")
        ?.takeIf { artworkVideoId.matches(it) } ?: urls.firstNotNullOfOrNull { url ->
            if (!isYouTubeArtworkUrl(url)) null else youtubeArtworkId.find(url)?.groupValues?.get(1)
        } ?: return emptyList()
    return listOf("maxresdefault", "sddefault", "hqdefault").map {
        "https://i.ytimg.com/vi/$videoId/$it.jpg"
    }
}
private val providerCoverSize = Regex("(\\d+)x(\\d+)(?=\\.(?:jpg|png|webp)(?:[?#]|$))", RegexOption.IGNORE_CASE)
private val artworkVideoId = Regex("[A-Za-z0-9_-]{11}")
private val youtubeArtworkId = Regex("/(?:vi|vi_webp)/([A-Za-z0-9_-]{11})/")

/** Resolve only larger renditions of the supplied provider image and same-video fallbacks. */
@OptIn(coil.annotation.ExperimentalCoilApi::class)
internal class ArtworkResolutionInterceptor(
    private val renditionCache: ArtworkRenditionCache? = null,
    private val diskCache: () -> coil.disk.DiskCache? = { null }
) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val playlist = chain.request.parameters.value<Boolean>(PLAYLIST_COVER_PARAMETER) == true
        val metadata = chain.request.parameters.value<ArtworkRequestMetadata>(ARTWORK_METADATA_PARAMETER)
        if (!playlist && metadata == null) return chain.proceed(chain.request)
        suspend fun load(): ImageResult = if (playlist) playlistCover(chain) else resolve(chain, checkNotNull(metadata))
        val visibility = metadata?.visibility ?: chain.request.parameters.value<ArtworkVisibility>(ARTWORK_VISIBILITY_PARAMETER)
        visibility?.let { visibility ->
            while (true) {
                visibility.permitted.first { it }
                val result = coroutineScope {
                    val hidden = async(start = CoroutineStart.UNDISPATCHED) { visibility.permitted.first { !it } }
                    val loading = async(com.example.performance.AppDispatchers.Io) { load() }
                    try {
                        select<ImageResult?> {
                            loading.onAwait { it }
                            hidden.onAwait { null }
                        }
                    } finally { hidden.cancel(); loading.cancel() }
                }
                // Successful requests finish once. Hiding a retained tab then
                // leaves its painter intact; only unfinished work resumes later.
                if (result != null) return result
            }
        }
        if (metadata?.visibleContent == false) {
            // Coil can use its memory placeholder. Do not report a fake failure
            // or decode an unseen file/content URI. Visibility changes the
            // remembered request and cancels this suspended painter operation.
            awaitCancellation()
        }
        return withContext(com.example.performance.AppDispatchers.Io) { load() }
    }

    /** Raw playlist cover URLs never need song matching or provider URL upgrades. */
    private suspend fun playlistCover(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val cachedRequest = request.newBuilder().networkCachePolicy(CachePolicy.DISABLED).build()
        val memory = chain.proceed(cachedRequest.newBuilder().diskCachePolicy(CachePolicy.DISABLED).build())
        if (memory is SuccessResult) return memory
        val url = request.data.toString()
        if (isLocalArtwork(url)) return cachedArtwork(url) { chain.proceed(request) }
        if (request.diskCachePolicy.readEnabled && mayHaveCachedArtwork(diskCache(), request.diskCacheKey ?: url)) {
            val prepared = cachedArtwork(url) { chain.proceed(cachedRequest) }
            if (prepared is SuccessResult) return prepared
        }
        // Coil rechecks its caches after this wait, including a previous job's download.
        return fetchArtwork(url) { chain.proceed(request) }
    }

    /** Keep locks only for active URLs. Unrelated URLs may have identical hashes. */
    private suspend fun <T> withArtworkFlight(url: String, block: suspend (ArtworkFlight) -> T): T {
        val flight = synchronized(artworkFlights) { artworkFlights.getOrPut(url, ::ArtworkFlight).also { it.users++ } }
        try {
            return block(flight)
        } finally {
            synchronized(artworkFlights) {
                flight.users -= 1
                if (flight.users == 0) artworkFlights.remove(url)
            }
        }
    }

    private suspend fun <T> cachedArtwork(url: String, block: suspend () -> T): T = withArtworkFlight(url) { flight ->
        flight.cached.withLock {
            cachedArtworkRequests.withPermit {
                BackgroundWorkCoordinator.finishBoundedBatch {
                    BackgroundWorkCoordinator.traceWork("Artwork cache decode", block)
                }
            }
        }
    }

    /** Only a network miss waits for gestures or a download slot. */
    private suspend fun <T> fetchArtwork(url: String, priority: Boolean = false,
        homeVisibility: ArtworkVisibility? = null, block: suspend () -> T): T {
        val coordinator = BackgroundWorkCoordinator
        return withArtworkFlight(url) { flight ->
            if (homeVisibility != null) {
                val visibleReader = !homeVisibility.upcoming.value
                if (visibleReader) {
                    flight.foreground.update { it + 1 }
                    coordinator.admissionChanged()
                }
                return@withArtworkFlight try {
                    if (priority) return@withArtworkFlight flight.fetching.withLock { block() }
                    coordinator.homeContent({ !homeVisibility.upcoming.value || flight.foreground.value > 0 }) {
                        coordinator.awaitOptionalBatch()
                        var speculative = false
                        try {
                            combine(homePrefetchRevision, homeVisibility.upcoming, flight.foreground) { _, upcoming, visible ->
                                upcoming && visible == 0
                            }.first { upcoming ->
                                if (!upcoming) true
                                else homeArtworkPrefetch.tryAcquire().also { speculative = it }
                            }
                            // No URL lock is held while waiting for prefetch admission.
                            flight.fetching.withLock {
                                coldArtworkRequests.withPermit {
                                    withContext(com.example.performance.ArtworkWork {
                                        !homeVisibility.upcoming.value || flight.foreground.value > 0
                                    }) { coordinator.finishBoundedBatch(block) }
                                }
                            }
                        } finally {
                            if (speculative) {
                                homeArtworkPrefetch.release()
                                homePrefetchRevision.update { it + 1 }
                            }
                        }
                    }
                } finally {
                    if (visibleReader) {
                        flight.foreground.update { (it - 1).coerceAtLeast(0) }
                        coordinator.admissionChanged()
                    }
                }
            }
            if (priority) return@withArtworkFlight flight.fetching.withLock { block() }
            while (true) {
                if (!coordinator.isInteractionIdle(awaitFrameQuiet = false)) {
                    coordinator.yieldToInteraction(awaitFrameQuiet = false)
                }
                val alreadyFetching = flight.waiting.withLock {
                    coldArtworkRequests.withPermit {
                        if (!flight.fetching.tryLock()) return@withPermit true
                        try {
                            if (coordinator.isInteractionIdle(awaitFrameQuiet = false)) {
                                return@withArtworkFlight coordinator.finishBoundedBatch {
                                    coordinator.traceWork("Artwork decode or fetch", block)
                                }
                            }
                        } finally { flight.fetching.unlock() }
                        false
                    }
                }
                // A priority request can already be fetching this URL. Wait for
                // it outside the shared network limit so other artwork can load.
                if (alreadyFetching) flight.fetching.withLock { }
            }
            @Suppress("UNREACHABLE_CODE")
            error("Artwork admission loop terminated")
        }
    }

    private fun mayHaveCachedArtwork(cache: coil.disk.DiskCache?, key: String): Boolean {
        if (cache == null) return true
        return try {
            cache.openSnapshot(key)?.use { true } ?: false
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            true // Let Coil handle cache errors on its ordinary path.
        }
    }

    private suspend fun resolve(originalChain: Interceptor.Chain, metadata: ArtworkRequestMetadata): ImageResult {
        // A downloaded cover is ready to decode at the requested size. The remote
        // rendition walk can otherwise prefer a cached video thumbnail over it.
        if (metadata.currentTrack && isLocalArtwork(metadata.providerUrl)) return originalChain.proceed(originalChain.request)
        val chain = if (originalChain.size.width !is Dimension.Pixels && originalChain.size.height !is Dimension.Pixels) {
            originalChain.withSize(Size(metadata.sourceDimension, metadata.sourceDimension))
        } else originalChain
        val request = chain.request
        val width = (chain.size.width as? Dimension.Pixels)?.px ?: 0
        val height = (chain.size.height as? Dimension.Pixels)?.px ?: 0
        val sourceDimension = if (metadata.targetSize == ImageConfig.HERO_BANNER_SIZE ||
            metadata.targetSize == ImageConfig.PLAYER_SCREEN_SIZE) {
            mapTargetSizeToArtworkDimension(metadata.targetSize, androidx.compose.ui.unit.IntSize(width, height))
        } else if (metadata.visibleThumbnail) maxOf(width, height).takeIf { it > 0 } ?: metadata.sourceDimension
        else maxOf(metadata.sourceDimension, width, height)
        val originals = listOf(metadata.providerUrl).filter(String::isNotBlank)
        val urls = (originals.map {
            when {
                metadata.landscapeArtwork -> aspectPreservingArtworkUrl(it, androidx.compose.ui.unit.IntSize(width, height))
                metadata.preserveAspectRatio -> it
                metadata.currentTrack || metadata.requireSquareSongArtwork -> aspectPreservingArtworkUrl(it, androidx.compose.ui.unit.IntSize(sourceDimension, sourceDimension))
                metadata.visibleThumbnail -> providerThumbnailUrl(it, sourceDimension)
                else -> providerArtworkUrl(it, sourceDimension)
            }
        } +
            (if (metadata.visibleThumbnail) originals else emptyList()) +
            (if (metadata.allowVideoFallback) youtubeArtworkAlternatives(metadata.trackId, originals) else emptyList()) + originals).distinct()
        // A smaller view can reuse a larger rendition already fetched by Home or
        // the player. Probe high-probability tiers (600, 1200) without generating redundant disk/RAM probes.
        val probeTiers = if (metadata.visibleThumbnail) listOf(600) else listOf(600, 1200)
        val cacheUrls = if (metadata.landscapeArtwork || metadata.preserveAspectRatio) urls else (urls.take(1) + originals.flatMap { source ->
            probeTiers.map {
                if (metadata.currentTrack || metadata.requireSquareSongArtwork) aspectPreservingArtworkUrl(source, androidx.compose.ui.unit.IntSize(it, it))
                else providerArtworkUrl(source, it)
            }
        } + urls.drop(1)).distinct()
        val attempted = mutableSetOf<String>()
        val cachedImages = mutableMapOf<String, SuccessResult?>()
        val priorityArtwork = metadata.currentTrack || metadata.landscapeArtwork || metadata.targetSize == ImageConfig.HERO_BANNER_SIZE
        var lastError: ImageResult? = null
        var networkBudgetMs = if (priorityArtwork) 12_000L else 4_500L
        // A native, unsampled image can still be much smaller than this viewport.
        // Only actual bitmap pixels can finish resolution; provider caps are fallbacks.
        fun sufficient(result: SuccessResult) = sufficientSize(result, chain.size)
        fun better(first: SuccessResult?, second: SuccessResult?): SuccessResult? = when {
            first == null -> second
            second == null -> first
            coverage(second, chain.size) > coverage(first, chain.size) -> second
            coverage(second, chain.size) == coverage(first, chain.size) && pixelArea(second) > pixelArea(first) -> second
            else -> first
        }
        suspend fun load(url: String, cacheOnly: Boolean = false, memoryOnly: Boolean = false): SuccessResult? {
            if (url.isBlank()) return null
            if (cacheOnly && !memoryOnly && cachedImages.containsKey(url)) return cachedImages[url]
            val candidate = request.newBuilder().data(url).apply {
                if (metadata.landscapeArtwork) { memoryCacheKey("hero-landscape:$url"); diskCacheKey(url) }
                if (cacheOnly || memoryOnly) networkCachePolicy(CachePolicy.DISABLED)
                if (memoryOnly) diskCachePolicy(CachePolicy.DISABLED)
            }.build()
            val result = when {
                memoryOnly -> chain.proceed(candidate)
                cacheOnly -> cachedArtwork(url) { chain.proceed(candidate) }
                else -> fetchArtwork(url, priorityArtwork && metadata.visibility?.homePrefetch != true,
                    metadata.visibility.takeIf { metadata.visibleThumbnail || metadata.landscapeArtwork || it?.homePrefetch == true }) {
                    // Recheck after resource waits so duplicate cards share Coil's file.
                    val hit = chain.proceed(candidate.newBuilder().networkCachePolicy(CachePolicy.DISABLED).build())
                    val budgetMs = networkBudgetMs
                    // Re-fetching an already decoded native file cannot sharpen that
                    // rendition. Return it to the candidate walk, which keeps looking.
                    if (hit is SuccessResult && (sufficient(hit) || !hit.isSampled)) hit
                    else if (!attempted.add(url) || budgetMs <= 0L) hit
                    else {
                        val started = android.os.SystemClock.elapsedRealtime()
                        try { withTimeoutOrNull(budgetMs) { chain.proceed(candidate) } ?: hit }
                        finally {
                            val elapsed = (android.os.SystemClock.elapsedRealtime() - started).coerceAtLeast(0L)
                            networkBudgetMs -= elapsed
                        }
                    }
                }
            }
            val decoded = (result as? SuccessResult)?.takeIf { success ->
                if (!metadata.requireSquareSongArtwork) true else {
                    val bitmap = (success.drawable as? BitmapDrawable)?.bitmap
                    val w = bitmap?.width ?: success.drawable.intrinsicWidth
                    val h = bitmap?.height ?: success.drawable.intrinsicHeight
                    isSquareArtworkDimensions(w, h)
                }
            }
            val loaded = decoded?.let { success ->
                // Probe restrictions are internal to this attempt. The selected
                // source feeds header/palette requests, which need the caller's
                // real cache policy rather than a memory-only probe's flags.
                success.copy(request = success.request.newBuilder()
                    .networkCachePolicy(request.networkCachePolicy)
                    .diskCachePolicy(request.diskCachePolicy).build())
            }.also { if (it == null && !cacheOnly && !memoryOnly) lastError =
                if (metadata.requireSquareSongArtwork && result is SuccessResult)
                    ErrorResult(null, request, IOException("Native song artwork decoded with incompatible dimensions")) else result }
            if (cacheOnly && !memoryOnly) cachedImages[url] = loaded
            return loaded
        }
        suspend fun best(urls: List<String>, cacheOnly: Boolean = false, memoryOnly: Boolean = false): SuccessResult? {
            var small: SuccessResult? = null
            for (url in urls.distinct()) {
                if (!cacheOnly && !memoryOnly && small != null && url in originals &&
                    providerArtworkUrl(url, sourceDimension) != url) continue
                // Never redownload a cached low-resolution rendition: only the
                // larger rendition can improve it. Keep the small file as fallback.
                val cachedFallback = cachedImages[url]?.takeIf {
                    !cacheOnly && !memoryOnly &&
                        (!it.isSampled || providerArtworkUrl(url, sourceDimension) != url)
                }
                val result = cachedFallback ?: load(url, cacheOnly, memoryOnly) ?: continue
                if (sufficient(result)) return result
                small = better(small, result)
            }
            return small
        }
        suspend fun present(result: SuccessResult?) {
            if (request.target == null || result == null) return
            withContext(Dispatchers.Main.immediate) {
                currentCoroutineContext().ensureActive()
                request.target?.onStart(result.drawable)
            }
        }
        // Memory is usable during gestures. Completed requests keep their painter
        // and identity across retained-tab visibility changes.
        val renditionKey = renditionCache?.let { ArtworkRenditionCache.key(metadata, width, height) }
        suspend fun remember(result: SuccessResult): SuccessResult {
            if (sufficient(result) && renditionKey != null)
                renditionCache.remember(renditionKey, result.request.data.toString())
            return result
        }
        val known = renditionKey?.let { renditionCache.peek(it) }?.takeIf { it in cacheUrls }
        val memory = best(listOfNotNull(known) + cacheUrls, memoryOnly = true)
        if (memory != null && sufficient(memory)) return remember(memory)
        present(memory)
        // Check the existing Coil index before spending time on a rendition hint
        // or dispatching speculative disk decodes. Memory was checked separately.
        val savedImages = diskCache()
        val diskUrls = cacheUrls.filter { url ->
            isLocalArtwork(url) || request.diskCachePolicy.readEnabled &&
                mayHaveCachedArtwork(savedImages, if (metadata.landscapeArtwork) url else request.diskCacheKey ?: url)
        }
        val preferred = if (diskUrls.size > 1) renditionKey?.let { renditionCache.get(it) }?.takeIf { it in diskUrls } else null
        val persisted = better(memory, best(listOfNotNull(preferred) + diskUrls, cacheOnly = true))
        if (persisted != null && sufficient(persisted)) return remember(persisted)
        if (persisted !== memory) present(persisted)
        val loaded = better(persisted, best(urls))
        return loaded?.let { remember(it) } ?: lastError ?: ErrorResult(null, request, IOException("Provider artwork unavailable"))
    }

    private fun sufficientSize(result: SuccessResult, size: Size): Boolean {
        // BitmapDrawable intrinsic dimensions are density-scaled dp equivalents,
        // not source pixels. A 120px cover must not pass as 360px on a 3x device.
        val bitmap = (result.drawable as? BitmapDrawable)?.bitmap
        val width = bitmap?.width ?: result.drawable.intrinsicWidth
        val height = bitmap?.height ?: result.drawable.intrinsicHeight
        val targetWidth = (size.width as? Dimension.Pixels)?.px ?: 0
        val targetHeight = (size.height as? Dimension.Pixels)?.px ?: 0
        return width >= targetWidth && height >= targetHeight
    }

    private fun pixelArea(result: SuccessResult): Long {
        val bitmap = (result.drawable as? BitmapDrawable)?.bitmap
        return (bitmap?.width ?: result.drawable.intrinsicWidth).toLong() *
            (bitmap?.height ?: result.drawable.intrinsicHeight)
    }

    private fun coverage(result: SuccessResult, size: Size): Double {
        val bitmap = (result.drawable as? BitmapDrawable)?.bitmap
        val width = bitmap?.width ?: result.drawable.intrinsicWidth
        val height = bitmap?.height ?: result.drawable.intrinsicHeight
        val requiredWidth = (size.width as? Dimension.Pixels)?.px ?: 0
        val requiredHeight = (size.height as? Dimension.Pixels)?.px ?: 0
        return minOf(if (requiredWidth > 0) width.toDouble() / requiredWidth else Double.POSITIVE_INFINITY,
            if (requiredHeight > 0) height.toDouble() / requiredHeight else Double.POSITIVE_INFINITY)
    }

    private companion object {
        class ArtworkFlight {
            val cached = Mutex()
            val waiting = Mutex()
            val foreground = MutableStateFlow(0)
            val fetching = Mutex()
            var users = 0
        }
        val coldArtworkRequests = Semaphore(2)
        val homeArtworkPrefetch = Semaphore(1)
        val homePrefetchRevision = MutableStateFlow(0L)
        val cachedArtworkRequests = Semaphore(2)
        val artworkFlights = mutableMapOf<String, ArtworkFlight>()
    }
}
