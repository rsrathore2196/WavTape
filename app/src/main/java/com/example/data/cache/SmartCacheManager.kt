package com.example.data.cache

import com.example.performance.AppDispatchers
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.example.data.remote.LyricsProvider
import com.example.data.remote.OnlineMusicApiService
import com.example.data.repository.MusicRepository
import com.example.service.MusicCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CancellationException
import com.example.performance.BackgroundWorkCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import coil.imageLoader
import java.io.File
import java.text.DecimalFormat

data class CacheStats(
    val totalBytes: Long = 0L,
    val audioBytes: Long = 0L,
    val imageBytes: Long = 0L,
    val lyricsBytes: Long = 0L,
    val metadataBytes: Long = 0L,
    val audioTrackCount: Int = 0,
    val maxQuotaBytes: Long = SmartCacheManager.QUOTA_BALANCED,
    val autoTrimEnabled: Boolean = true,
    val autoPreCacheEnabled: Boolean = true,
    val cacheOnWifiOnly: Boolean = false,
    val freeDiskSpaceBytes: Long = 0L,
    /** Journal entries can be partial or alternate encodes; they are not song counts. */
    val completeAudioTrackCount: Int = 0,
    val httpBytes: Long = 0L,
    /** Explicit downloads are outside the disposable cache quota and clear actions. */
    val downloadBytes: Long = 0L,
    val downloadTrackCount: Int = 0,
    /** Approximate in-memory models, excluded from every disk total. */
    val memoryMetadataBytes: Long = 0L
) {
    internal val needsAutoTrim: Boolean
        get() = autoTrimEnabled && SmartCacheManager.isAtAutoTrimThreshold(maxQuotaBytes, audioBytes + imageBytes)

    val usagePercentage: Float
        get() = if (maxQuotaBytes > 0) {
            ((audioBytes + imageBytes).toFloat() / maxQuotaBytes.toFloat()).coerceIn(0f, 1f)
        } else 0f

    val formattedTotal: String get() = SmartCacheManager.formatBytes(totalBytes)
    val formattedAudio: String get() = SmartCacheManager.formatBytes(audioBytes)
    val formattedImage: String get() = SmartCacheManager.formatBytes(imageBytes)
    val formattedLyrics: String get() = SmartCacheManager.formatBytes(lyricsBytes)
    val formattedMetadata: String get() = SmartCacheManager.formatBytes(metadataBytes)
    val formattedHttp: String get() = SmartCacheManager.formatBytes(httpBytes)
    val formattedDownloads: String get() = SmartCacheManager.formatBytes(downloadBytes)
    val formattedMemoryMetadata: String get() = SmartCacheManager.formatBytes(memoryMetadataBytes)
    val formattedQuota: String get() = SmartCacheManager.formatBytes(maxQuotaBytes)
    val formattedFreeDisk: String get() = SmartCacheManager.formatBytes(freeDiskSpaceBytes)
}

@OptIn(coil.annotation.ExperimentalCoilApi::class, kotlinx.coroutines.FlowPreview::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object SmartCacheManager {
    private const val TAG = "SmartCacheManager"
    private const val PREFS_NAME = "xtreme_smart_cache_preferences"
    private const val KEY_MAX_QUOTA = "key_max_quota_bytes"
    private const val KEY_SMART_AUTO_TRIM = "key_smart_auto_trim"
    private const val KEY_AUTO_PRECACHE = "key_auto_precache"
    private const val KEY_WIFI_ONLY = "key_wifi_only"
    private const val STATS_MAX_AGE_MS = 12 * 60 * 60_000L
    private val initialized = java.util.concurrent.atomic.AtomicBoolean(false)
    private val lastReconciliation = java.util.concurrent.atomic.AtomicLong(0L)
    private val legacyImageBytes = java.util.concurrent.atomic.AtomicLong(0L)
    private val jobLock = Any()
    private var statisticsRequestedByUser = false

    const val MIN_CACHE_BYTES = 512L * 1024L * 1024L
    const val MAX_CACHE_BYTES = 8L * 1024L * 1024L * 1024L
    const val QUOTA_LEAN = MIN_CACHE_BYTES
    const val QUOTA_BALANCED = MIN_CACHE_BYTES
    const val QUOTA_GENEROUS = MAX_CACHE_BYTES
    const val SMART_OPTIMIZE_PERCENT = 80
    const val AUTO_TRIM_PERCENT = 95
    private const val AUTO_TRIM_TARGET_PERCENT = 90L
    // Coil still owns one bounded persistent cache. Within the shared quota,
    // reserve up to one third for artwork before trimming audio under pressure.
    const val ARTWORK_CACHE_MAX_BYTES = 60L * 1024L * 1024L

    fun normalizeQuota(bytes: Long): Long = bytes.coerceIn(MIN_CACHE_BYTES, MAX_CACHE_BYTES)

    fun configuredQuota(context: Context): Long = normalizeQuota(
        com.example.data.local.ReactiveSettingsRepository.preferences(context, PREFS_NAME)
            .getLong(KEY_MAX_QUOTA, QUOTA_BALANCED))

    internal fun audioBudget(quota: Long): Long = normalizeQuota(quota) - ARTWORK_CACHE_MAX_BYTES

    internal fun isAtAutoTrimThreshold(quota: Long, mediaBytes: Long): Boolean =
        mediaBytes >= (quota * AUTO_TRIM_PERCENT + 99L) / 100L

    internal fun optimizationMediaLimit(quota: Long, mediaBytes: Long, totalSpace: Long, usableSpace: Long): Long {
        // Leave headroom below the warning threshold, even when automatic quota eviction has not started.
        val quotaTarget = if (mediaBytes >= (quota * SMART_OPTIMIZE_PERCENT + 99L) / 100L) quota * 3L / 4L else quota
        if (totalSpace <= 0L || usableSpace > totalSpace / 10L) return quotaTarget
        // This only trims WavTape's disposable media cache. Reclaim a quarter at most per pass
        // unless the device also needs a small absolute reserve for ordinary app writes.
        val shortfall = (totalSpace / 8L - usableSpace).coerceAtLeast(0L)
        val minimumReserve = (256L * 1024 * 1024 - usableSpace).coerceAtLeast(0L)
        val reclaim = minOf(shortfall, maxOf(mediaBytes / 4L, minimumReserve))
        return minOf(quotaTarget, (mediaBytes - reclaim).coerceAtLeast(0L))
    }

    private val scope = CoroutineScope(SupervisorJob() + AppDispatchers.Io)
    private val maintenanceMutex = Mutex()
    private suspend fun <T> maintainCache(action: suspend () -> T): T = withContext(AppDispatchers.Io) {
        // Explicit storage actions preempt optional reconciliation, not playback.
        val pending = synchronized(jobLock) { listOfNotNull(maintenanceJob, statisticsJob) }
        pending.forEach { it.cancelAndJoin() }
        BackgroundWorkCoordinator.startup(BackgroundWorkCoordinator.StartupPriority.CRITICAL) {
            maintenanceMutex.withLock { action() }
        }
    }
    private var appContext: Context? = null
    private var repositoryRef: MusicRepository? = null
    private var maintenanceJob: Job? = null
    private var statisticsJob: Job? = null

    private val _stats = MutableStateFlow(CacheStats())
    val stats: StateFlow<CacheStats> = _stats.asStateFlow()

    fun configure(context: Context, repository: MusicRepository? = null) {
        appContext = context.applicationContext
        // Headless maintenance must not detach an already configured live repository.
        if (repository != null) repositoryRef = repository
    }

    fun initialize(context: Context, repository: MusicRepository? = null, scheduleMaintenance: Boolean = true) {
        configure(context, repository)
        if (!initialized.compareAndSet(false, true)) return
        try {
            val prefs = getPrefs()
            val quota = configuredQuota(context)
            if (prefs?.getLong(KEY_MAX_QUOTA, QUOTA_BALANCED) != quota)
                prefs?.edit()?.putLong(KEY_MAX_QUOTA, quota)?.apply()
            lastReconciliation.set(prefs?.getLong("stats_checked_at", 0L) ?: 0L)
            legacyImageBytes.set(prefs?.getLong("stats_legacy_images", 0L) ?: 0L)
            val audio = MusicCache.peekCacheUsage()
            val image = (context.applicationContext as? com.example.XtremeMusicApp)?.initializedImageDiskCache?.size
            val audioBytes = audio?.first ?: prefs?.getLong("stats_audio", 0L) ?: 0L
            val imageBytes = (image?.plus(legacyImageBytes.get())) ?: prefs?.getLong("stats_images", 0L) ?: 0L
            val lyrics = prefs?.getLong("stats_lyrics", 0L) ?: 0L
            val metadata = prefs?.getLong("stats_metadata", 0L) ?: 0L
            val http = prefs?.getLong("stats_http", 0L) ?: 0L
            _stats.value = CacheStats(totalBytes = audioBytes + imageBytes + lyrics + metadata + http,
                audioBytes = audioBytes, imageBytes = imageBytes, lyricsBytes = lyrics, metadataBytes = metadata,
                audioTrackCount = audio?.second ?: prefs?.getInt("stats_audio_count", 0) ?: 0,
                maxQuotaBytes = quota, autoTrimEnabled = prefs?.getBoolean(KEY_SMART_AUTO_TRIM, true) ?: true,
                autoPreCacheEnabled = prefs?.getBoolean(KEY_AUTO_PRECACHE, true) ?: true,
                cacheOnWifiOnly = prefs?.getBoolean(KEY_WIFI_ONLY, false) ?: false,
                freeDiskSpaceBytes = context.noBackupFilesDir.freeSpace,
                completeAudioTrackCount = prefs?.getInt("stats_complete_audio_count", 0) ?: 0,
                httpBytes = http, downloadBytes = prefs?.getLong("stats_downloads", 0L) ?: 0L,
                downloadTrackCount = prefs?.getInt("stats_download_count", 0) ?: 0)
            // No directory traversal and no forced Media3/Coil cache construction.
            if (scheduleMaintenance && System.currentTimeMillis() - lastReconciliation.get() !in 0 until STATS_MAX_AGE_MS)
                refreshStats(userRequested = false)
            if (scheduleMaintenance) smartAutoTrim(context)
        } catch (error: Exception) {
            initialized.set(false)
            throw error
        }
    }

    private fun getPrefs(): SharedPreferences? {
        return appContext?.let { com.example.data.local.ReactiveSettingsRepository.preferences(it, PREFS_NAME) }
    }

    private val checkpoints = Channel<Unit>(Channel.CONFLATED)
    private val checkpointWriter = scope.launch {
        checkpoints.receiveAsFlow().debounce(2_000L).collect {
            // Small owner-counter checkpoint, not a scan/trim maintenance job.
            run {
                val value = _stats.value
                getPrefs()?.edit()?.putLong("stats_audio", value.audioBytes)?.putLong("stats_images", value.imageBytes)
                    ?.putLong("stats_lyrics", value.lyricsBytes)?.putLong("stats_metadata", value.metadataBytes)
                    ?.putInt("stats_audio_count", value.audioTrackCount)?.putLong("stats_checked_at", lastReconciliation.get())
                    ?.putLong("stats_legacy_images", legacyImageBytes.get())
                    ?.putLong("stats_http", value.httpBytes)?.putLong("stats_downloads", value.downloadBytes)
                    ?.putInt("stats_download_count", value.downloadTrackCount)
                    ?.putInt("stats_complete_audio_count", value.completeAudioTrackCount)?.apply()
            }
        }
    }

    /** Owner-reported committed sizes; no filesystem walks, decoding or disk writes here. */
    fun cacheUsageChanged(audioBytes: Long? = null, audioTrackCount: Int? = null, imageBytes: Long? = null,
        completeAudioTrackCount: Int? = null) {
        val before = _stats.value
        _stats.update { value ->
            val audio = audioBytes ?: value.audioBytes
            val image = imageBytes?.plus(legacyImageBytes.get()) ?: value.imageBytes
            if (audio == value.audioBytes && image == value.imageBytes &&
                (audioTrackCount == null || audioTrackCount == value.audioTrackCount) &&
                (completeAudioTrackCount == null || completeAudioTrackCount == value.completeAudioTrackCount)) value else
                value.copy(audioBytes = audio, imageBytes = image, audioTrackCount = audioTrackCount ?: value.audioTrackCount,
                    completeAudioTrackCount = completeAudioTrackCount ?: value.completeAudioTrackCount,
                    totalBytes = audio + image + value.lyricsBytes + value.metadataBytes + value.httpBytes)
        }
        val after = _stats.value
        if (after != before) {
            checkpoints.trySend(Unit)
            if (initialized.get() && !before.needsAutoTrim && after.needsAutoTrim)
                smartAutoTrim()
        }
    }

    /** Download ledger/owner counters, independent from streamed-media quota accounting. */
    internal fun downloadUsageChanged(bytes: Long, completeTracks: Int) {
        _stats.update { it.copy(downloadBytes = bytes.coerceAtLeast(0L), downloadTrackCount = completeTracks.coerceAtLeast(0)) }
        checkpoints.trySend(Unit)
    }

    fun refreshStats(userRequested: Boolean = true) {
        val ctx = appContext ?: return
        if (!userRequested) {
            scope.launch { com.example.performance.MaintenanceScheduler.requestCacheMaintenance(ctx) }
            return
        }
        synchronized(jobLock) {
            if (statisticsJob?.isActive == true) {
                if (!userRequested || statisticsRequestedByUser) return
                statisticsJob?.cancel()
            }
            statisticsRequestedByUser = userRequested
            statisticsJob = scope.launch {
              try {
                BackgroundWorkCoordinator.startup(if (userRequested) BackgroundWorkCoordinator.StartupPriority.CRITICAL
                    else BackgroundWorkCoordinator.StartupPriority.MAINTENANCE, requireForeground = false) {
                    maintenanceMutex.withLock { reconcileStats(ctx) }
                }
                smartAutoTrim()
              } catch (e: CancellationException) { throw e }
              catch (e: Exception) { Log.w(TAG, "Cache statistics unavailable: ${e.message}") }
            }
        }
    }

    private suspend fun reconcileStats(ctx: Context) {
        val prefs = getPrefs()
        val audioOwner = MusicCache.getSimpleCache(ctx)
        val audio = audioOwner.cacheSpace
        val count = audioOwner.keys.size
        val images = calculateImageCacheBytes(ctx)
        val lyrics = getFolderSize(File(ctx.cacheDir, "lyrics_cache"))
        val metadata = calculateMetadataCacheBytes(ctx)
        val http = calculateHttpCacheBytes(ctx)
        val downloads = com.example.downloads.OfflineDownloads.get(ctx).storageUsage()
        _stats.value = CacheStats(totalBytes = audio + images + lyrics + metadata + http,
            audioBytes = audio, imageBytes = images, lyricsBytes = lyrics, metadataBytes = metadata,
            audioTrackCount = count, maxQuotaBytes = configuredQuota(ctx),
            autoTrimEnabled = prefs?.getBoolean(KEY_SMART_AUTO_TRIM, true) ?: true,
            autoPreCacheEnabled = prefs?.getBoolean(KEY_AUTO_PRECACHE, true) ?: true,
            cacheOnWifiOnly = prefs?.getBoolean(KEY_WIFI_ONLY, false) ?: false,
            freeDiskSpaceBytes = ctx.noBackupFilesDir.freeSpace,
            completeAudioTrackCount = MusicCache.getCompleteCachedTrackCount(ctx), httpBytes = http,
            downloadBytes = downloads.first, downloadTrackCount = downloads.second,
            memoryMetadataBytes = (repositoryRef?.getSearchCacheEntryCount() ?: 0).toLong() * 1024L)
        lastReconciliation.set(System.currentTimeMillis())
        checkpoints.trySend(Unit)
    }

    /** Quota decisions always re-read cache owners; persisted estimates never authorize deletion. */
    fun smartAutoTrim(context: Context? = appContext) {
        val ctx = context ?: appContext ?: return
        if (!_stats.value.needsAutoTrim) return
        scope.launch {
            try {
                com.example.performance.MaintenanceScheduler.requestCachePressureMaintenance(ctx)
            } catch (error: Exception) {
                Log.w(TAG, "Cache pressure scheduling unavailable", error)
            }
        }
    }

    /** WorkManager entry point; also works with no Activity/Home lifecycle in the process. */
    internal suspend fun performScheduledMaintenance(context: Context, pressureOnly: Boolean = false): Unit = withContext(AppDispatchers.Io) {
        initialize(context, scheduleMaintenance = false)
        maintenanceMutex.withLock {
            val freed = if (getPrefs()?.getBoolean(KEY_SMART_AUTO_TRIM, true) != false)
                enforceMediaQuota(context, configuredQuota(context)) else 0L
            if (!pressureOnly || freed > 0L) reconcileStats(context)
        }
    }

    /** Reclaim a share from each cache using its own least-recently-used entries. */
    private suspend fun enforceMediaQuota(context: Context, configuredQuota: Long, optimize: Boolean = false): Long {
        val audioOwner = MusicCache.getSimpleCache(context)
        val images = calculateImageCacheBytes(context)
        val mediaBytes = audioOwner.cacheSpace + images
        val target = if (optimize) {
            val volume = context.noBackupFilesDir
            optimizationMediaLimit(configuredQuota, mediaBytes, volume.totalSpace, volume.usableSpace)
        } else {
            if (!isAtAutoTrimThreshold(configuredQuota, mediaBytes)) return 0L
            configuredQuota * AUTO_TRIM_TARGET_PERCENT / 100L
        }
        if (mediaBytes <= target) return 0L
        val managedImages = (images - legacyImageBytes.get()).coerceAtLeast(0L)
        val artworkTarget = (managedImages * (target.toDouble() / mediaBytes)).toLong()
        var freed = 0L
        if (managedImages > artworkTarget) freed += trimImageCache(context, artworkTarget)
        val audioTarget = (target - (images - freed)).coerceAtLeast(0L)
        if (audioOwner.cacheSpace > audioTarget) freed += MusicCache.trimAudioCache(context, audioTarget)
        return freed
    }

    suspend fun clearAudioCache(): Long = maintainCache {
        val ctx = appContext ?: return@maintainCache 0L
        val freed = MusicCache.clearAudioCache(ctx)
        refreshStats()
        freed
    }

    suspend fun clearImageCache(): Long = maintainCache {
        val ctx = appContext ?: return@maintainCache 0L
        val diskCache = ctx.imageLoader.diskCache
        val before = diskCache?.size ?: 0L
        ArtistBackdropCache.clearMemory()
        diskCache?.clear()
        val freed = (before - (diskCache?.size ?: 0L)).coerceAtLeast(0L)
        refreshStats()
        freed
    }

    suspend fun clearLyricsCache(): Long = maintainCache {
        val ctx = appContext ?: return@maintainCache 0L
        val freed = getFolderSize(File(ctx.cacheDir, "lyrics_cache"))
        LyricsProvider.clearCache()
        refreshStats()
        freed
    }

    suspend fun clearMetadataCache(): Long = maintainCache {
        if (appContext == null) return@maintainCache 0L
        repositoryRef?.clearSearchCache()
        val freed = OnlineMusicApiService.trimNetworkCache(0L)
        refreshStats()
        freed
    }

    suspend fun clearAllCache(): Long = maintainCache {
        val ctx = appContext ?: return@maintainCache 0L
        var freed = 0L
        freed += MusicCache.clearAudioCache(ctx)
        val diskCache = ctx.imageLoader.diskCache
        val imageBytes = diskCache?.size ?: 0L
        ArtistBackdropCache.clearMemory()
        diskCache?.clear()
        freed += (imageBytes - (diskCache?.size ?: 0L)).coerceAtLeast(0L)
        freed += getFolderSize(File(ctx.cacheDir, "lyrics_cache"))
        LyricsProvider.clearCache()
        repositoryRef?.clearSearchCache()
        freed += OnlineMusicApiService.trimNetworkCache(0L)
        refreshStats()
        freed
    }

    suspend fun smartOptimize(context: Context? = null): Pair<Long, String> = maintainCache {
        val ctx = context?.applicationContext ?: appContext ?: return@maintainCache Pair(0L, "Storage already optimized")
        if (appContext == null) {
            appContext = ctx
        }
        var freed = 0L
        try {
            // 1. Clean temporary and buffer files in cache root
            val rootCache = ctx.cacheDir
            rootCache.listFiles()?.forEach { file ->
                if (file.isFile && file.lastModified() < System.currentTimeMillis() - 24 * 60 * 60_000L &&
                    (file.name.endsWith(".tmp") || file.name.startsWith("temp_") || file.name.startsWith("cache_") || file.name.endsWith(".exo"))) {
                    val bytes = file.length()
                    if (file.delete()) freed += bytes
                }
            }

            // Open the existing HTTP cache through its owner, including before the first provider request.
            freed += OnlineMusicApiService.optimizeExistingNetworkCache(ctx)

            freed += enforceMediaQuota(ctx, configuredQuota(ctx), optimize = true)

            // 5. Clear stale metadata cache & in-memory search tokens
            repositoryRef?.clearSearchCache()

            // Publish the actual owner sizes before reporting completion to Settings.
            reconcileStats(ctx)
            Pair(freed, if (freed > 0L) "Cache optimized. Freed ${formatBytes(freed)}." else "Storage already optimized. No files needed removal.")
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            Log.e(TAG, "smartOptimize error: ${e.message}")
            refreshStats()
            Pair(freed, "Storage optimization could not complete. Please try again.")
        }
    }

    private suspend fun trimImageCache(ctx: Context, targetBytes: Long): Long =
        (ctx.imageLoader.diskCache as? ManagedImageDiskCache)?.trimToSize(targetBytes) ?: 0L

    fun setQuota(quotaBytes: Long) {
        val quota = normalizeQuota(quotaBytes)
        getPrefs()?.edit()?.putLong(KEY_MAX_QUOTA, quota)?.apply()
        _stats.update { it.copy(maxQuotaBytes = quota) }
        appContext?.let { ctx -> scope.launch {
            MusicCache.applyConfiguredLimit(ctx)
            smartAutoTrim()
        } }
    }

    /** Publish restored preferences without constructing or rescanning a cache. Called on IO. */
    internal fun applyRestoredPreferences(context: Context) {
        val prefs = com.example.data.local.ReactiveSettingsRepository.preferences(context, PREFS_NAME)
        _stats.update { it.copy(maxQuotaBytes = configuredQuota(context),
            autoTrimEnabled = prefs.getBoolean(KEY_SMART_AUTO_TRIM, true),
            autoPreCacheEnabled = prefs.getBoolean(KEY_AUTO_PRECACHE, true),
            cacheOnWifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, false)) }
        MusicCache.applyConfiguredLimit(context)
    }

    fun setSmartAutoTrim(enabled: Boolean) {
        getPrefs()?.edit()?.putBoolean(KEY_SMART_AUTO_TRIM, enabled)?.apply()
        _stats.update { it.copy(autoTrimEnabled = enabled) }
        if (enabled) smartAutoTrim()
    }

    fun setAutoPreCache(enabled: Boolean) {
        getPrefs()?.edit()?.putBoolean(KEY_AUTO_PRECACHE, enabled)?.apply()
        _stats.value = _stats.value.copy(autoPreCacheEnabled = enabled)
    }

    fun setCacheOnWifiOnly(enabled: Boolean) {
        getPrefs()?.edit()?.putBoolean(KEY_WIFI_ONLY, enabled)?.apply()
        _stats.value = _stats.value.copy(cacheOnWifiOnly = enabled)
    }

    private suspend fun calculateImageCacheBytes(ctx: Context): Long {
        var size = ctx.imageLoader.diskCache?.size ?: 0L
        val coilDir = File(ctx.cacheDir, "image_manager_disk_cache")
        if (coilDir.exists()) size += getFolderSize(coilDir)
        val coilDefault = File(ctx.cacheDir, "image_cache_default")
        if (coilDefault.exists()) size += getFolderSize(coilDefault)
        legacyImageBytes.set((size - (ctx.imageLoader.diskCache?.size ?: 0L)).coerceAtLeast(0L))
        return size
    }

    private suspend fun calculateHttpCacheBytes(ctx: Context): Long {
        var size = OnlineMusicApiService.peekNetworkCacheSize()
            ?: getFolderSize(File(ctx.cacheDir, "http_music_cache"))
        for (name in listOf("http_cache", "okhttp_cache")) size += getFolderSize(File(ctx.cacheDir, name))
        return size
    }

    /** Separate owners are deliberately excluded, including lyrics and retained legacy audio. */
    internal suspend fun calculateMetadataCacheBytes(ctx: Context): Long {
        val ownedNames = setOf("xtreme_audio_cache", "xtreme_streamed_audio_cache", "image_cache",
            "image_manager_disk_cache", "image_cache_default", "lyrics_cache", "http_cache",
            "okhttp_cache", "http_music_cache")
        var size = 0L
        for (root in listOfNotNull(ctx.cacheDir, ctx.externalCacheDir).distinctBy { it.canonicalPath }) {
            root.listFiles()?.forEach { file ->
                if (file.name !in ownedNames) size += if (file.isDirectory) getFolderSize(file) else file.length()
            }
        }
        return size
    }

    private suspend fun scanCheckpoint() {
        currentCoroutineContext().ensureActive()
        yield()
        if (currentCoroutineContext()[com.example.performance.CriticalWork] != null) return
        BackgroundWorkCoordinator.yieldToInteraction(bypass = { !BackgroundWorkCoordinator.uiForeground.value })
    }

    private suspend fun getFolderSize(file: File): Long {
        // Iterative and cancellable; never recurse through symlink cycles or
        // leave another scan running when the user requests storage maintenance.
        val directories = java.util.ArrayDeque<File>()
        val visited = mutableSetOf<String>()
        val root = file.canonicalPath
        directories.add(file)
        var size = 0L
        var entries = 0
        while (directories.isNotEmpty()) {
            val directory = directories.removeFirst()
            val path = directory.canonicalPath
            if (path != root && !path.startsWith(root + File.separator) || !visited.add(path)) continue
            val children = directory.listFiles() ?: continue
            for (child in children) {
                if (++entries % 64 == 0) scanCheckpoint()
                if (child.isDirectory) directories.add(child) else size += child.length()
            }
        }
        return size
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0.0 MB"
        val df = DecimalFormat("#,##0.0")
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> "${df.format(gb)} GB"
            mb >= 0.1 -> "${df.format(mb)} MB"
            kb >= 1.0 -> "${df.format(kb)} KB"
            else -> "$bytes B"
        }
    }
}
