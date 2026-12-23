package com.example

import com.example.performance.AppDispatchers

import android.app.Application
import android.content.Context
import android.os.StrictMode
import androidx.work.WorkManager
import androidx.work.await
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import com.example.config.SecurityConfig
import com.example.data.local.MusicDatabase
import com.example.data.repository.MusicRepository
import com.example.data.remote.OnlineMusicApiService
import com.example.playback.PlaybackManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.asStateFlow

class XtremeMusicApp : Application(), ImageLoaderFactory, androidx.work.Configuration.Provider {
    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder().setMinimumLoggingLevel(android.util.Log.WARN).build()
    private val startupScope = CoroutineScope(SupervisorJob() + AppDispatchers.Io)
    @Volatile internal var initializedImageDiskCache: DiskCache? = null
        private set

    val database: MusicDatabase by lazy { MusicDatabase.getDatabase(this) }
    val repository: MusicRepository by lazy {
        MusicRepository(this).also { com.example.data.cache.SmartCacheManager.configure(this, it) }
    }
    internal val settingsRepository by lazy { com.example.data.local.ReactiveSettingsRepository(this) }
    private val settingsCache = com.example.data.local.StartupSettingsCache(this)
    val startupSettings: com.example.data.local.StartupSettings? get() = settingsCache.peek()
    internal fun takeInitialStartupSettings(): com.example.data.local.StartupSettings? =
        settingsCache.peek()
    internal suspend fun loadStartupSettings() = settingsCache.load()
    private val _launchSettings = kotlinx.coroutines.flow.MutableStateFlow<com.example.data.local.StartupSettings?>(null)
    val launchSettings = _launchSettings.asStateFlow()
    private var launchSettingsJob: kotlinx.coroutines.Job? = null
    private val discoveryIdentityReady = kotlinx.coroutines.CompletableDeferred<Unit>()
    internal suspend fun awaitDiscoveryIdentity() = discoveryIdentityReady.await()

    fun prepareLaunchSettings() {
        settingsCache.peek()?.let { _launchSettings.value = it; return }
        if (launchSettingsJob?.isActive == true) return
        _launchSettings.value = null
        launchSettingsJob = startupScope.launch {
            _launchSettings.value = try { loadStartupSettings() }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) {
                android.util.Log.w("XtremeMusicApp", "Launch preferences unavailable", error)
                com.example.data.local.StartupSettings(profile =
                    com.example.data.local.UserProfilePreferences.peekUserProfile() ?: com.example.data.local.UserProfile())
            }
        }
    }

    private val playbackManagerDelegate = lazy {
        PlaybackManager(this, repository).also {
            val player = it
            startupScope.launch {
                // Observe service-owned listening measurements without opening storage on Main.
                com.example.recommendation.RecommendationListeningObserver(this@XtremeMusicApp).start(player)
            }
        }
    }
    val playbackManager: PlaybackManager by playbackManagerDelegate
    private val jamManagerDelegate = lazy {
        com.example.jam.JamManager(this, repository, playbackManager)
    }
    val jamManager: com.example.jam.JamManager by jamManagerDelegate
    internal fun jamManagerIfInitialized(): com.example.jam.JamManager? =
        if (jamManagerDelegate.isInitialized()) jamManagerDelegate.value else null
    internal fun localDigestPlaybackActive(): Boolean = playbackManagerDelegate.isInitialized() &&
        playbackManager.uiState.value.let { it.isPlaying || it.isLoading }

    private val asynchronousImageLoader by lazy {
        com.example.ui.util.AsyncImageLoader(this, ::createImageLoader)
    }
    override fun newImageLoader(): ImageLoader = asynchronousImageLoader
    internal suspend fun awaitImageLoader(): ImageLoader = asynchronousImageLoader.await()

    internal fun installRuntimeProfileAfterFirstDraw() {
        com.example.performance.DeferredLibraryInitialization.installProfileAfterFirstDraw(
            context = this,
            scope = startupScope,
            awaitDraw = {
                com.example.performance.BackgroundWorkCoordinator.awaitFirstFrame()
                kotlinx.coroutines.delay(2_000L)
            }
        )
    }

    private fun createImageLoader(): ImageLoader {
        com.example.performance.MaintenanceScheduler.onCacheUsed(this)
        return ImageLoader.Builder(this)
            .components { add(com.example.ui.util.ArtworkResolutionInterceptor(
                renditionCache = com.example.ui.util.ArtworkRenditionCache.create(this@XtremeMusicApp),
                diskCache = { initializedImageDiskCache })) }
            .eventListenerFactory {
                if (androidx.tracing.Trace.isEnabled()) com.example.ui.util.ArtworkTraceEventListener()
                else coil.EventListener.NONE
            }
            // Bound actual decode work independently of Home/Room CPU transformations.
            .decoderDispatcher(AppDispatchers.Artwork)
            .transformationDispatcher(AppDispatchers.Artwork)
            .okHttpClient(okhttp3.OkHttpClient.Builder()
                .dispatcher(okhttp3.Dispatcher().apply { maxRequests = 8; maxRequestsPerHost = 4 })
                .build())
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.20)
                    .build()
            }
            .diskCache {
                val diskCache = DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(com.example.data.cache.SmartCacheManager.ARTWORK_CACHE_MAX_BYTES)
                    .build()
                com.example.data.cache.ManagedImageDiskCache(diskCache, cacheDir.resolve("artwork_cache_keys.json"))
                    .also { initializedImageDiskCache = it }
            }
            .bitmapConfig(if (android.os.Build.VERSION.SDK_INT >= 26) android.graphics.Bitmap.Config.HARDWARE else android.graphics.Bitmap.Config.ARGB_8888)
            .allowHardware(true)
            .allowRgb565(true)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .respectCacheHeaders(false)
            .crossfade(false)
            .build()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        com.example.data.local.AppLanguage.refresh(this)
    }

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            // Android logs each violation and its stack trace under the StrictMode tag.
            StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectNetwork()
                .penaltyLog()
                .build())
            StrictMode.setVmPolicy(StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects()
                .detectActivityLeaks()
                .penaltyLog()
                .build())
        }
        com.example.network.AppNetworkProxy.install(this)
        com.example.data.local.AppLanguage.refresh(this)
        _instance = this
        com.example.assistant.GeminiPolicySource.configure(this)
        startupScope.launch { com.example.assistant.GeminiPolicySource.prime() }
        startupScope.launch {
            // Clean up device-only state from the retired v23 playlist integration.
            val legacy = getSharedPreferences("collaboration_secure", MODE_PRIVATE)
            if (legacy.all.isNotEmpty()) {
                runCatching {
                    androidx.work.WorkManager.getInstance(this@XtremeMusicApp)
                        .cancelAllWorkByTag("com.example.data.local.CollaborationSyncWorker").result.get()
                    val keys = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                    keys.deleteEntry("wavtape.collaboration.master")
                    check(deleteSharedPreferences("collaboration_secure"))
                }.onFailure { android.util.Log.w("WavTape", "Retired playlist credential cleanup will retry") }
            }
        }
        com.example.performance.DisplayRefreshRatePolicy.applyAdaptiveRefreshRatePolicy()
        // Coil remains a lazy singleton; the first visible image owns cache creation.
        coil.Coil.setImageLoader(asynchronousImageLoader)
        // Registration only: the client is initialized by an actual request.
        OnlineMusicApiService.initialize(this)
        startupScope.launch {
            try {
                com.example.performance.BackgroundWorkCoordinator.traceWork("Account identity restore") {
                    com.example.connections.ConnectionStore.get(this@XtremeMusicApp).load()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) { android.util.Log.w("Connections", "Account restoration unavailable", error) }
            finally { discoveryIdentityReady.complete(Unit) }
            com.example.performance.BackgroundWorkCoordinator.maintenance {
                com.example.performance.BackgroundWorkCoordinator.awaitMaintenanceIdle()
                runCatching { com.example.connections.ScrobbleOutbox.get(this@XtremeMusicApp).resumeIfPending() }
                try {
                    com.example.data.local.LocalMusicCatalog.startIfIndexed(this@XtremeMusicApp, database)
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { android.util.Log.w("LocalMusicCatalog", "Could not start catalogue maintenance") }
                try {
                    removeRetiredRecognitionData(this@XtremeMusicApp)
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (error: Exception) { android.util.Log.w("XtremeMusicApp", "Deferred legacy data cleanup", error) }
                runCatching {
                    // Previous versions downloaded up to two large speech packs into this directory.
                    val legacySpeech = noBackupFilesDir.resolve("assistant_speech")
                    if (legacySpeech.exists() && legacySpeech.canonicalFile == noBackupFilesDir.canonicalFile.resolve("assistant_speech")) {
                        legacySpeech.deleteRecursively()
                    }
                }
            }
        }

    }

    override fun onTerminate() {
        settingsCache.close()
        settingsRepository.close()
        asynchronousImageLoader.shutdown()
        // Clean up sensitive data if needed
        try {
            SecurityConfig.clearStoredKeys(this)
        } catch (e: Exception) {
            android.util.Log.e("XtremeMusicApp", "Error clearing security config: ${e.message}")
        }
        super.onTerminate()
    }

    companion object {
        private var _instance: XtremeMusicApp? = null

        @JvmStatic
        fun getInstance(): XtremeMusicApp {
            return _instance ?: throw IllegalStateException("XtremeMusicApp instance not initialized")
        }

        val instance: XtremeMusicApp
            @JvmName("getAppInstance")
            get() = getInstance()
    }
}

/** Upgrade cleanup for the retired recognizer. All paths and job names belong to the old feature. */
internal suspend fun removeRetiredRecognitionData(context: Context) {
    val storage = context.noBackupFilesDir.canonicalFile
    val legacyDirs = setOf("echo-index", "echo-speech", "echo-melodies")
    val legacyFiles = setOf("echo-history.json", "echo-consent", "echo-handoff")
        .flatMap { listOf(it, "$it.new", "$it.bak") }.toSet()
    val legacyDatabase = setOf("echo-references.db", "echo-references.db-journal", "echo-references.db-wal", "echo-references.db-shm")
    val entries = storage.listFiles { file -> file.name in legacyDirs || file.name in legacyFiles || file.name in legacyDatabase }
    if (entries.isNullOrEmpty()) return

    val workManager = WorkManager.getInstance(context)
    for (name in listOf("wavtape-echo-reference-index-v2", "echo-melody-publisher")) {
        workManager.cancelUniqueWork(name).await()
        workManager.cancelUniqueWork("$name-periodic").await()
    }
    for (entry in entries) {
        if (entry.canonicalFile != entry) continue
        entry.walkBottomUp().onEnter { it.canonicalFile == it }.forEach { it.delete() }
    }
}
