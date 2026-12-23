package com.example

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.view.FrameMetrics
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.content.ContextCompat
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.example.data.local.OtherSettingsPreferences
import com.example.data.local.PerformanceSettings
import com.example.data.local.ThemeLauncherIcon
import com.example.performance.AppDispatchers
import com.example.playback.dsd.DsdOpenRequest
import com.example.ui.components.MainNavigationScaffold
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.PlayerViewModel

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(com.example.data.local.AppLanguage.localizedContext(newBase))
    }

    private var mediaSearchIntentJob: Job? = null
    private var dsdIntentJob: Job? = null
    private var dsdIntentDispatched = false
    private var mediaSearchRequestId: String? = null
    private var mediaSearchDispatched = false
    private lateinit var updateLaunchId: String
    private var performanceSettingsJob: Job? = null
    private var performanceSettings: PerformanceSettings? = null
    private var initialContentReady = false
    private var firstDrawListener: android.view.ViewTreeObserver.OnDrawListener? = null
    private var frameThread: HandlerThread? = null
    private var frameListener: Window.OnFrameMetricsAvailableListener? = null
    @Volatile private var frameBudgetNanos = 16_666_667L
    private var uiResumed = false
    private var powerReceiverRegistered = false
    private var displayListenerRegistered = false
    private var lastAppliedLegacyRate = -1f
    private var lastAppliedCategory = -1f
    private var lastAppliedBoost: Boolean? = null
    private var lastAppliedPowerSavingsBalanced: Boolean? = null
    private val displayManager by lazy { getSystemService(DisplayManager::class.java) }
    private val refreshPolicyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { updateRefreshRate() }
    }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            val currentDisplay = window.decorView.display
            if (currentDisplay != null && currentDisplay.displayId == displayId) {
                updateRefreshRate()
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // Touch edges already notify admission. Moving a held finger cannot make
        // work eligible; avoid waking every parked startup task again on each move.
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> com.example.performance.BackgroundWorkCoordinator.touch(true)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> com.example.performance.BackgroundWorkCoordinator.touch(false)
        }
        return super.dispatchTouchEvent(event)
    }

    @android.annotation.SuppressLint("RestrictedApi") // The framework override must delegate to inherited key handling.
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        com.example.performance.BackgroundWorkCoordinator.interaction()
        if (hasWindowFocus() && event.action == android.view.KeyEvent.ACTION_DOWN &&
            event.flags and android.view.KeyEvent.FLAG_FROM_SYSTEM != 0 &&
            event.keyCode in android.view.KeyEvent.KEYCODE_VOLUME_UP..android.view.KeyEvent.KEYCODE_VOLUME_DOWN &&
            com.example.playback.nativeaudio.UsbVolumeIntent.stepHardware(event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStart() {
        super.onStart()
        if (!powerReceiverRegistered) {
            ContextCompat.registerReceiver(this, refreshPolicyReceiver,
                IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
            powerReceiverRegistered = true
        }
        performanceSettingsJob?.cancel()
        performanceSettingsJob = lifecycleScope.launch {
            OtherSettingsPreferences.observePerformanceSettings(applicationContext).collect { settings ->
                performanceSettings = settings
                updateRefreshRate()
            }
        }
        updateRefreshRate()
        // A 60Hz display can change modes or be replaced by an external display.
        // Its frame budget and supported-rate fallback still need notifications.
        displayManager?.let { manager ->
            if (!displayListenerRegistered) {
                manager.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
                displayListenerRegistered = true
            }
        }
    }

    override fun onStop() {
        performanceSettingsJob?.cancel()
        performanceSettingsJob = null
        if (powerReceiverRegistered) {
            try { unregisterReceiver(refreshPolicyReceiver) } catch (_: IllegalArgumentException) {}
            powerReceiverRegistered = false
        }
        if (displayListenerRegistered) {
            displayManager?.unregisterDisplayListener(displayListener)
            displayListenerRegistered = false
        }
        super.onStop()
    }

    private fun startFrameMetricsObserver() {
        if (frameListener != null) return
        val thread = HandlerThread("ui-frame-observer", android.os.Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        frameThread = thread
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            val deadline = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                metrics.getMetric(FrameMetrics.DEADLINE)
            } else 0L
            val budget = if (deadline > 0L) deadline else frameBudgetNanos
            com.example.performance.BackgroundWorkCoordinator.frame(duration, budget)
        }
        frameListener = listener
        window.addOnFrameMetricsAvailableListener(listener, Handler(thread.looper))
    }

    private fun stopFrameMetricsObserver() {
        frameListener?.let { listener ->
            try {
                window.removeOnFrameMetricsAvailableListener(listener)
            } catch (_: Exception) {}
            frameListener = null
        }
        frameThread?.quitSafely()
        frameThread = null
    }

    private val playerViewModel: PlayerViewModel by viewModels {
        val app = application as XtremeMusicApp
        PlayerViewModel.provideFactory(app.repository, app.playbackManager)
    }

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        updateLaunchId = savedInstanceState?.getString("update_launch_id") ?: java.util.UUID.randomUUID().toString()
        com.example.data.local.AppLanguage.refresh(this)
        if (android.os.Build.VERSION.SDK_INT < 33) lifecycleScope.launch {
            com.example.data.local.AppLanguage.legacyRestores.collect { recreate() }
        }
        enableEdgeToEdge()

        // Explicitly enforce hardware acceleration at the window surface level
        window.setFlags(
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        )

        // Leave resolution selection to Android; refresh hints follow foreground/focus below.
        window.attributes = window.attributes.apply {
            preferredDisplayModeId = 0
            preferredRefreshRate = 0f
        }

        val app = application as XtremeMusicApp
        app.prepareLaunchSettings()
        // Keep the Android launch window until local settings are ready, avoiding
        // a frame of onboarding/default colours for a returning user.
        window.decorView.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val ready = initialContentReady
                if (ready) window.decorView.viewTreeObserver.removeOnPreDrawListener(this)
                return ready
            }
        })
        setContent {
            // Only the tiny local appearance/profile snapshot belongs behind the
            // normal Android launch window. Player/network/tab data never gates it.
            val launchSettings by app.launchSettings.collectAsStateWithLifecycle()
            if (launchSettings == null) return@setContent
            androidx.compose.runtime.LaunchedEffect(launchSettings) {
                updateRefreshRate()
            }
            androidx.compose.runtime.SideEffect { initialContentReady = true }
            val themeSelection by playerViewModel.themeSelection.collectAsStateWithLifecycle()
            val themeMode = themeSelection.mode
            val textScale by playerViewModel.textScale.collectAsStateWithLifecycle()
            val uiScale by playerViewModel.uiScale.collectAsStateWithLifecycle()
            val appFontStyle by playerViewModel.appFontStyle.collectAsStateWithLifecycle()
            val isOnboardingCompleted by playerViewModel.isOnboardingCompleted.collectAsStateWithLifecycle()
            val onboardingRestore by playerViewModel.onboardingRestore.collectAsStateWithLifecycle()
            val isSystemDark = androidx.compose.foundation.isSystemInDarkTheme()
            val effectiveDark = when (themeMode) {
                com.example.data.local.AppThemeMode.SYSTEM -> isSystemDark
                com.example.data.local.AppThemeMode.DARK -> true
                com.example.data.local.AppThemeMode.LIGHT -> false
            }
            val effectivePalette = androidx.compose.runtime.remember(themeSelection, effectiveDark) {
                themeSelection.palette.takeIf { it.isPresetDark == effectiveDark }
                    ?: com.example.data.local.ThemePreferences.getThemeForDarkMode(this@MainActivity, effectiveDark)
            }

            androidx.compose.runtime.LaunchedEffect(effectiveDark) {
                playerViewModel.setResolvedDarkMode(effectiveDark)
            }
            val launcherPreset = ThemeLauncherIcon.presetId(effectivePalette.presetId)
            androidx.compose.runtime.LaunchedEffect(launcherPreset) {
                ThemeLauncherIcon.update(applicationContext, launcherPreset)
            }

            val adaptAlbumArtAccent by androidx.compose.runtime.remember(this@MainActivity) {
                com.example.data.local.OtherSettingsPreferences
                    .observePlayerExperience(this@MainActivity)
                    .map { it.adaptAlbumArtAccent }
                    .distinctUntilChanged()
            }.collectAsStateWithLifecycle(
                initialValue = com.example.data.local.OtherSettingsPreferences
                    .playerExperienceSettings(this@MainActivity).adaptAlbumArtAccent
            )
            val currentAccentTrack = if (adaptAlbumArtAccent) androidx.compose.runtime.remember(playerViewModel) {
                playerViewModel.navigationPlayerUiState
                    .map { it.currentTrack }
                    .distinctUntilChanged()
            }.collectAsStateWithLifecycle(
                initialValue = playerViewModel.navigationPlayerUiState.value.currentTrack
            ).value else null
            val adaptedAlbumArtAccent = com.example.ui.util.rememberAdaptedAlbumArtAccent(
                track = currentAccentTrack,
                enabled = adaptAlbumArtAccent
            )

            MyApplicationTheme(
                darkTheme = effectiveDark,
                customThemeState = effectivePalette,
                textScale = textScale,
                uiScale = uiScale,
                appFontStyle = appFontStyle,
                albumArtAccent = adaptedAlbumArtAccent
            ) {
                androidx.compose.animation.Crossfade(
                    targetState = isOnboardingCompleted,
                    // Export existing tags only in the profile-generation variant; release semantics stay unchanged.
                    modifier = if (BuildConfig.BUILD_TYPE.startsWith("nonMinified") || BuildConfig.BUILD_TYPE == "benchmark") Modifier.semantics {
                        testTagsAsResourceId = true
                    } else Modifier,
                    label = "onboarding_crossfade"
                ) { completed ->
                    if (completed) {
                        MainNavigationScaffold(viewModel = playerViewModel)
                    } else {
                        com.example.ui.screens.OnboardingScreen(
                            onComplete = { name, languages, country, countryCode, flag ->
                                playerViewModel.completeOnboarding(
                                    name = name,
                                    languages = languages,
                                    country = country,
                                    countryCode = countryCode,
                                    flag = flag
                                )
                            },
                            restoreState = onboardingRestore,
                            onRestoreBackup = playerViewModel::restoreOnboardingBackup
                        )
                    }
                }
            }
        }
        mediaSearchRequestId = savedInstanceState?.getString("media_search_request_id")
        mediaSearchDispatched = savedInstanceState?.getBoolean("media_search_dispatched", false) == true
        handleMediaSearchIntent(intent, mediaSearchRequestId, mediaSearchDispatched)
        if (savedInstanceState == null) {
            handleSharedTrack(intent)
            handlePortablePlaylist(intent)
            handleJamInvite(intent)
        }
        dsdIntentDispatched = savedInstanceState?.getBoolean("dsd_document_dispatched") == true
        if (!dsdIntentDispatched) handleDsdOpenIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dsdIntentJob?.cancel()
        dsdIntentDispatched = false
        handleMediaSearchIntent(intent)
        handleSharedTrack(intent)
        handlePortablePlaylist(intent)
        handleJamInvite(intent)
        handleDsdOpenIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("update_launch_id", updateLaunchId)
        mediaSearchRequestId?.let { outState.putString("media_search_request_id", it) }
        outState.putBoolean("media_search_dispatched", mediaSearchDispatched)
        outState.putBoolean("dsd_document_dispatched", dsdIntentDispatched)
        super.onSaveInstanceState(outState)
    }

    private fun handlePortablePlaylist(incoming: Intent?) {
        if (incoming == null || incoming.action !in setOf(Intent.ACTION_VIEW, Intent.ACTION_SEND)) return
        val mime = incoming.type
        val portableMime = com.example.data.importer.WAVTAPE_PLAYLIST_MIME
        if (mime !in setOf(null, portableMime, "application/octet-stream", "application/json", "*/*")) return
        @Suppress("DEPRECATION")
        val uri = (if (incoming.action == Intent.ACTION_VIEW) incoming.data
            else runCatching { incoming.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM) }.getOrNull()
                ?: incoming.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri)
            ?.takeIf { it.scheme == "content" && it.authority?.isNotBlank() == true } ?: return
        lifecycleScope.launch {
            val eligible = mime == portableMime || withContext(AppDispatchers.Io) {
                com.example.data.importer.hasPortablePlaylistName(contentResolver, uri)
            }
            if (!eligible) return@launch
            val app = application as XtremeMusicApp
            app.launchSettings.first { it != null }
            playerViewModel.settingsReady.first { it }
            playerViewModel.isOnboardingCompleted.first { it }
            playerViewModel.openPortablePlaylist(uri)
        }
    }

    private fun handleSharedTrack(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_VIEW) return
        val link = com.example.ui.util.PublicTrackLink.parse(incoming.dataString.orEmpty()) ?: return
        mediaSearchIntentJob?.cancel()
        mediaSearchIntentJob = lifecycleScope.launch {
            val app = application as XtremeMusicApp
            app.launchSettings.first { it != null }
            playerViewModel.settingsReady.first { it }
            playerViewModel.isOnboardingCompleted.first { it }
            playerViewModel.playSharedTrack(link)
        }
    }

    private fun handleJamInvite(incoming: Intent?) {
        if (incoming?.action != Intent.ACTION_VIEW) return
        val uri = incoming.data ?: return
        val isJamLink = (uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("wavtape-jam-backend.vercel.app", ignoreCase = true) &&
            uri.path?.startsWith("/invite/") == true) ||
            (uri.scheme.equals(com.example.jam.JamConfig.APP_INVITE_SCHEME, ignoreCase = true) &&
                uri.host.equals(com.example.jam.JamConfig.APP_INVITE_HOST, ignoreCase = true) &&
                uri.path?.startsWith("/invite/") == true)
        if (!isJamLink) return
        val inviteId = com.example.jam.JamTrackMapper.parseInviteIdFromInput(uri.toString()) ?: return
        lifecycleScope.launch {
            val app = application as XtremeMusicApp
            app.launchSettings.first { it != null }
            playerViewModel.settingsReady.first { it }
            playerViewModel.isOnboardingCompleted.first { it }
            app.jamManager.openInvite(inviteId)
        }
    }

    private fun handleDsdOpenIntent(incoming: Intent?) {
        val uri = DsdOpenRequest.uri(incoming) ?: return
        val persist = incoming != null && incoming.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0
        mediaSearchIntentJob?.cancel()
        dsdIntentJob = lifecycleScope.launch {
            val app = application as XtremeMusicApp
            app.launchSettings.first { it != null }
            playerViewModel.settingsReady.first { it }
            playerViewModel.isOnboardingCompleted.first { it }
            val track = withContext(AppDispatchers.Io) {
                DsdOpenRequest.track(this@MainActivity, uri, persist)?.also {
                    if (persist) com.example.data.local.LocalMusicCatalog.get(this@MainActivity).rememberDocument(uri)
                }
            }
            dsdIntentDispatched = true
            if (track != null) playerViewModel.playTrack(track, listOf(track), isExplicitPlaylist = true)
        }
    }

    private fun handleMediaSearchIntent(incoming: Intent?, restoredRequestId: String? = null,
        alreadyDispatched: Boolean = false) {
        val query = incoming?.mediaPlaybackSearchQuery(alreadyDispatched) ?: return
        val requestId = restoredRequestId ?: java.util.UUID.randomUUID().toString()
        mediaSearchRequestId = requestId
        mediaSearchDispatched = false
        mediaSearchIntentJob?.cancel()
        mediaSearchIntentJob = lifecycleScope.launch {
            val app = application as XtremeMusicApp
            app.launchSettings.first { it != null }
            playerViewModel.settingsReady.first { it }
            playerViewModel.isOnboardingCompleted.first { it }
            playerViewModel.playMediaSearch(query, requestId)
            mediaSearchDispatched = true
        }
    }
    override fun onResume() {
        super.onResume()
        uiResumed = true
        observeForegroundDraw()
        updateRefreshRate()
        com.example.performance.BackgroundWorkCoordinator.foreground(true)
        com.example.updater.AppUpdateManager.onForeground(this, updateLaunchId)
        (application as? XtremeMusicApp)?.jamManagerIfInitialized()?.onAppForegroundChanged(true)
    }

    override fun onPause() {
        uiResumed = false
        removeFirstDrawListener()
        updateRefreshRate()
        com.example.performance.BackgroundWorkCoordinator.foreground(false)
        com.example.updater.AppUpdateManager.onBackground()
        (application as? XtremeMusicApp)?.jamManagerIfInitialized()?.onAppForegroundChanged(false)
        super.onPause()
    }

    private fun observeForegroundDraw() {
        removeFirstDrawListener()
        com.example.performance.BackgroundWorkCoordinator.expectForegroundDraw()
        val decor = window.decorView
        val listener = object : android.view.ViewTreeObserver.OnDrawListener {
            private var firstPaintPosted = false
            private var fullyDrawnPosted = false
            override fun onDraw() {
                if (!initialContentReady || !uiResumed) return
                // Post after the actual traversal. Frame-clock callbacks can run
                // before content has been drawn and cannot establish this milestone.
                if (!firstPaintPosted) {
                    firstPaintPosted = true
                    decor.post {
                        if (firstDrawListener === this && uiResumed) {
                            com.example.performance.BackgroundWorkCoordinator.firstFrameRendered()
                            (application as? XtremeMusicApp)?.installRuntimeProfileAfterFirstDraw()
                        }
                    }
                }
                if (!fullyDrawnPosted) {
                    fullyDrawnPosted = true
                    decor.post {
                        if (firstDrawListener === this && uiResumed) {
                            removeFirstDrawListener()
                            reportFullyDrawn()
                        }
                    }
                }
            }
        }
        firstDrawListener = listener
        decor.viewTreeObserver.addOnDrawListener(listener)
        decor.invalidate()
    }

    private fun removeFirstDrawListener() {
        firstDrawListener?.let { listener ->
            window.decorView.viewTreeObserver.takeIf { it.isAlive }?.removeOnDrawListener(listener)
        }
        firstDrawListener = null
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        com.example.performance.BackgroundWorkCoordinator.windowFocus(hasFocus)
        updateRefreshRate()
    }

    override fun onConfigurationChanged(configuration: android.content.res.Configuration) {
        super.onConfigurationChanged(configuration)
        // Resolve modes after the decor has applied a window/resolution change.
        window.decorView.post { if (uiResumed) updateRefreshRate() }
    }

    private fun updateRefreshRate() {
        val decor = window.decorView
        val display = decor.display ?: return
        val actualRate = display.refreshRate.takeIf { it.isFinite() && it > 0f } ?: 60f
        frameBudgetNanos = (1_000_000_000L / actualRate).toLong()
        val settings = performanceSettings ?: return

        // High Performance opts out of Android's frame-rate power-saving
        // balancing on API 35+, while still allowing thermal/system safety throttling.
        val active = uiResumed && decor.hasWindowFocus()
        val request = com.example.performance.DisplayRefreshRatePolicy.resolveWindowRequest(
            settings.highPerformanceEnabled, settings.refreshRateHz, active,
            if (active && settings.highPerformanceEnabled)
                com.example.performance.DisplayRefreshRatePolicy.supportedPerformanceRefreshRates(display)
            else emptyList())
        val targetRate = request.rate

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            if (lastAppliedCategory != targetRate) {
                // Numeric request is important: CATEGORY_HIGH alone may resolve to 90Hz
                // even when the panel exposes a 120Hz mode.
                decor.requestedFrameRate = targetRate
                lastAppliedCategory = targetRate
            }
            if (lastAppliedBoost != request.touchBoost) {
                window.frameRateBoostOnTouchEnabled = request.touchBoost
                lastAppliedBoost = request.touchBoost
            }
            val powerSavingsBalanced = request.powerSavingsBalanced
            if (lastAppliedPowerSavingsBalanced != powerSavingsBalanced) {
                window.setFrameRatePowerSavingsBalanced(powerSavingsBalanced)
                lastAppliedPowerSavingsBalanced = powerSavingsBalanced
            }
        }

        // preferredRefreshRate is the platform window hint on supported Android versions.
        // API 35+ also receives the exact numeric View.requestedFrameRate hint above. Zero means Auto.
        if (lastAppliedLegacyRate != targetRate) {
            val attributes = window.attributes
            if (attributes.preferredDisplayModeId != 0 || attributes.preferredRefreshRate != targetRate) {
                attributes.preferredDisplayModeId = 0
                attributes.preferredRefreshRate = targetRate
                window.attributes = attributes
            }
            lastAppliedLegacyRate = targetRate
        }
    }

}

/** A blank voice request means resume; other launch intents are not playback commands. */
internal fun Intent.mediaPlaybackSearchQuery(alreadyDispatched: Boolean = false): String? {
    if (alreadyDispatched || action != android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return null
    val query = getStringExtra(android.app.SearchManager.QUERY).orEmpty().trim()
    return query.ifBlank {
        listOfNotNull(getStringExtra(android.provider.MediaStore.EXTRA_MEDIA_TITLE),
            getStringExtra(android.provider.MediaStore.EXTRA_MEDIA_ARTIST))
            .map(String::trim).filter(String::isNotEmpty).joinToString(" ")
    }.take(512)
}
