package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ui.util.LocalArtworkRequestsActive
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.example.R
import com.example.assistant.PulseReplaySnapshot
import com.example.assistant.PulseReplayStore
import com.example.assistant.schedulePulseReplay
import com.example.data.local.LocalMusicCatalog
import com.example.data.model.MusicTrack
import com.example.data.model.isLocalRecording
import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.remote.YouTubeMusicApiService
import com.example.playback.AudioQuality
import com.example.performance.AppDispatchers
import com.example.service.YouTubeMediaDataSource
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.brandGradientMask
import com.example.ui.theme.rememberBrandGradient
import com.example.ui.util.ListeningStatsImage
import com.example.ui.util.PulseReplayShareImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.YearMonth
import kotlin.math.roundToInt

internal val LocalReplayBeat = staticCompositionLocalOf<(Boolean) -> Unit> { {} }

internal fun PulseReplaySnapshot.soundtrackFor(slide: PulseReplaySlide?): MusicTrack? = when {
    slide == null -> null
    slide < PulseReplaySlide.TOP_SONG_REVEAL -> topArtistSoundtrack ?: monthSongSoundtrack
    else -> monthSongSoundtrack ?: topArtistSoundtrack
}

private suspend fun resolveReplayMediaItem(context: Context, track: MusicTrack): MediaItem? = withContext(AppDispatchers.Io) {
    val item = MediaItem.Builder().setMediaId(track.id)
    if (isLocalRecording(track.id)) {
        val local = LocalMusicCatalog.get(context).resolve(track) ?: return@withContext null
        return@withContext item.setUri(local.audioUrl).build()
    }
    val videoId = YouTubeMusicApiService.resolveSeedVideoId(track) ?: return@withContext null
    val stream = YouTubeAudioStreamService.resolve(videoId, AudioQuality.MEDIUM_96)
    item.setUri(stream.url).setMimeType(MimeTypes.APPLICATION_M3U8.takeIf { stream.isHls }).build()
}

/**
 * Full-screen interactive Pulse Replay story player powered by local Listening Stats.
 * Features segmented story progress, tap left/right & hold-to-pause gestures,
 * cross-fading slide-matched gradients, optional muted/unmuted soundtrack previews,
 * and one-tap Replay poster sharing.
 */
@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun PulseReplayDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val colors = LocalAppColors.current
    val scope = rememberCoroutineScope()

    var snapshot by remember { mutableStateOf<PulseReplaySnapshot?>(null) }
    var activeMonth by remember { mutableStateOf<YearMonth?>(null) }
    val preparedArtwork = remember { mutableStateMapOf<ReplayArtworkKey, ImageBitmap>() }
    val inFlightArtwork = remember { mutableStateMapOf<ReplayArtworkKey, Boolean>() }
    var artworkPreparationDone by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var activeIndex by remember { mutableIntStateOf(0) }
    var slideProgress by remember { mutableFloatStateOf(0f) }
    var isPaused by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var isSharing by remember { mutableStateOf(false) }

    val artworkSession = remember(app, scope) {
        ReplayArtworkSession(scope) { track, artist, requestedUrl, resolvedUrl ->
            val month = activeMonth ?: return@ReplayArtworkSession
            PulseReplayStore.persistRecoveredArtwork(
                context = app, month = month, track = track, artistName = artist?.name,
                requestedUrl = requestedUrl, resolvedUrl = resolvedUrl
            )
        }
    }

    LaunchedEffect(app) {
        try {
            schedulePulseReplay(app)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("PulseReplay", "Could not schedule monthly Replay", error)
        }
    }

    LaunchedEffect(app) {
        loading = true
        artworkPreparationDone = false
        inFlightArtwork.clear()
        val startMs = System.currentTimeMillis()
        val loaded = try {
            PulseReplayStore.load(app)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (loaded?.hasData == true) {
            activeMonth = loaded.month
            val preparation = launch {
                try {
                    prepareReplayArtwork(
                        context = app,
                        snapshot = loaded,
                        session = artworkSession,
                        onItemStateChanged = { key, active ->
                            if (active) inFlightArtwork[key] = true else inFlightArtwork.remove(key)
                        }
                    ) { key, image ->
                        preparedArtwork[key] = image
                    }
                } finally {
                    inFlightArtwork.clear()
                    artworkPreparationDone = true
                }
            }
            // Keep the build screen bounded. Slow images can finish into the same
            // retained map without restarting requests when their slides open.
            withTimeoutOrNull(7_000L) { preparation.join() }
        } else {
            activeMonth = null
            artworkPreparationDone = true
        }
        val elapsed = System.currentTimeMillis() - startMs
        if (elapsed < 950L) delay(950L - elapsed)
        snapshot = loaded
        loading = false
    }

    val slides = remember(snapshot) {
        val data = snapshot ?: return@remember emptyList<PulseReplaySlide>()
        if (!data.hasData) return@remember emptyList<PulseReplaySlide>()
        buildList {
            add(PulseReplaySlide.COVER)
            add(PulseReplaySlide.MINUTES)
            if (data.peakDay != null) add(PulseReplaySlide.BIGGEST_DAY)
            if (data.peakHour != null) add(PulseReplaySlide.PEAK_HOUR)
            if (data.topGenres.isNotEmpty()) add(PulseReplaySlide.TOP_GENRES)
            if (data.topArtists.isNotEmpty()) {
                add(PulseReplaySlide.TOP_ARTIST_REVEAL)
                if (data.topArtists.size >= 2) add(PulseReplaySlide.TOP_ARTISTS)
            }
            if (data.topSongs.isNotEmpty()) {
                add(PulseReplaySlide.TOP_SONG_REVEAL)
                if (data.topSongs.size >= 2) add(PulseReplaySlide.REST_OF_TOP_SONGS)
            }
            if (data.topAlbums.isNotEmpty()) add(PulseReplaySlide.TOP_ALBUMS)
            add(PulseReplaySlide.EXPLORED)
            add(PulseReplaySlide.SUMMARY)
        }
    }

    val currentSlide = slides.getOrNull(activeIndex)
    val soundtrack = snapshot?.soundtrackFor(currentSlide)

    // Dedicated lightweight preview player so Replay soundtrack never overwrites the user's main queue.
    val previewPlayer = remember(app) {
        lazy {
            val http = DefaultHttpDataSource.Factory()
            val upstream = DefaultDataSource.Factory(app, http)
            val sources = DataSource.Factory { YouTubeMediaDataSource(app, upstream, http) }
            ExoPlayer.Builder(app)
                .setMediaSourceFactory(DefaultMediaSourceFactory(sources))
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .setUsage(C.USAGE_MEDIA)
                        .build(),
                    true
                )
                .build()
                .apply {
                    repeatMode = Player.REPEAT_MODE_ONE
                    volume = 0.85f
                }
        }
    }
    DisposableEffect(previewPlayer) {
        onDispose {
            if (previewPlayer.isInitialized()) {
                runCatching {
                    previewPlayer.value.stop()
                    previewPlayer.value.release()
                }
            }
        }
    }

    LaunchedEffect(soundtrack?.id, isMuted, isPaused) {
        if (!previewPlayer.isInitialized()) return@LaunchedEffect
        val player = previewPlayer.value
        player.volume = if (isMuted) 0f else 0.85f
        player.playWhenReady = !isMuted && !isPaused && soundtrack != null &&
            player.currentMediaItem?.mediaId == soundtrack.id
    }

    // The effect survives slide changes within each soundtrack segment.
    LaunchedEffect(soundtrack, isMuted) {
        val current = previewPlayer.takeIf { it.isInitialized() }?.value
        if (current?.currentMediaItem?.mediaId != soundtrack?.id) {
            current?.pause()
            current?.clearMediaItems()
        }
        if (isMuted || soundtrack == null || current?.currentMediaItem != null) return@LaunchedEffect
        try {
            val item = resolveReplayMediaItem(app, soundtrack) ?: return@LaunchedEffect
            ensureActive()
            if (isMuted || snapshot?.soundtrackFor(slides.getOrNull(activeIndex))?.id != soundtrack.id) return@LaunchedEffect
            val startMs = if (soundtrack.durationMs in 1L..35_000L) 0L else 35_000L
            val player = previewPlayer.value
            player.setMediaItem(item, startMs)
            player.playWhenReady = !isPaused
            player.prepare()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Silent fallback if offline or stream unavailable.
        }
    }

    // Auto-advance timer per slide with smooth segmented progress bar animation.
    LaunchedEffect(activeIndex, slides.size, loading) {
        if (loading || slides.isEmpty()) return@LaunchedEffect
        slideProgress = 0f
        val durationMs = when (slides.getOrNull(activeIndex)) {
            PulseReplaySlide.COVER -> 5200L
            PulseReplaySlide.TOP_ARTIST_REVEAL, PulseReplaySlide.TOP_SONG_REVEAL -> 6000L
            PulseReplaySlide.SUMMARY -> 8000L
            else -> 5400L
        }
        val tickMs = 25L
        var elapsed = 0L
        while (elapsed < durationMs && isActive) {
            delay(tickMs)
            if (!isPaused && !isSharing) {
                elapsed += tickMs
                slideProgress = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            }
        }
        if (isActive && elapsed >= durationMs) {
            if (activeIndex < slides.lastIndex) {
                activeIndex++
            }
        }
    }

    val targetGradient = pulseReplayGradientFor(if (loading) null else currentSlide, currentReplayPalette())
    val bgTop by animateColorAsState(targetGradient[0], tween(650), label = "replay_bg_top")
    val bgMid by animateColorAsState(targetGradient[1], tween(650), label = "replay_bg_mid")
    val bgBot by animateColorAsState(targetGradient[2], tween(650), label = "replay_bg_bot")

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val hostWindow = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()?.window
    }
    val hostSafePadding = if (landscape) WindowInsets.safeDrawing.asPaddingValues() else null

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = !landscape
        )
    ) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(dialogWindow, landscape) {
            if (landscape && dialogWindow != null) {
                WindowCompat.setDecorFitsSystemWindows(dialogWindow, false)
                dialogWindow.setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT
                )
                dialogWindow.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
                @Suppress("DEPRECATION")
                run {
                    dialogWindow.statusBarColor = android.graphics.Color.TRANSPARENT
                    dialogWindow.navigationBarColor = android.graphics.Color.TRANSPARENT
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    dialogWindow.isNavigationBarContrastEnforced = false
                }
                WindowCompat.getInsetsController(dialogWindow, dialogWindow.decorView).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    dialogWindow.attributes = dialogWindow.attributes.apply {
                        layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                        } else {
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                        }
                    }
                }
                ViewCompat.requestApplyInsets(dialogWindow.decorView)
            }
            onDispose { }
        }
        val landscapeSafePadding = if (landscape) {
            val density = LocalDensity.current
            val layoutDirection = LocalLayoutDirection.current
            val dialogSafe = WindowInsets.safeDrawing.asPaddingValues()
            val activityInsets = hostWindow?.decorView?.let { decor ->
                ViewCompat.getRootWindowInsets(decor)?.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
            }
            val activityStart = with(density) {
                (if (layoutDirection == LayoutDirection.Rtl) activityInsets?.right else activityInsets?.left)?.toDp() ?: 0.dp
            }
            val activityEnd = with(density) {
                (if (layoutDirection == LayoutDirection.Rtl) activityInsets?.left else activityInsets?.right)?.toDp() ?: 0.dp
            }
            val activityTop = with(density) { (activityInsets?.top ?: 0).toDp() }
            val activityBottom = with(density) { (activityInsets?.bottom ?: 0).toDp() }
            PaddingValues(
                start = maxOf(
                    dialogSafe.calculateStartPadding(layoutDirection),
                    hostSafePadding?.calculateStartPadding(layoutDirection) ?: 0.dp,
                    activityStart
                ),
                top = maxOf(
                    dialogSafe.calculateTopPadding(),
                    hostSafePadding?.calculateTopPadding() ?: 0.dp,
                    activityTop
                ),
                end = maxOf(
                    dialogSafe.calculateEndPadding(layoutDirection),
                    hostSafePadding?.calculateEndPadding(layoutDirection) ?: 0.dp,
                    activityEnd
                ),
                bottom = maxOf(
                    dialogSafe.calculateBottomPadding(),
                    hostSafePadding?.calculateBottomPadding() ?: 0.dp,
                    activityBottom
                )
            )
        } else null
        BackHandler(onBack = onDismiss)
        val shareableData = snapshot?.takeIf { !loading && it.hasData }
        val share: (() -> Unit)? = shareableData?.let { data ->
            {
                isSharing = true
                scope.launch {
                    try {
                        val preloadedHero = data.topArtists.firstOrNull()?.let { topArtist ->
                            preparedArtwork.lookupReplayArtwork(
                                url = topArtist.imageUrl,
                                track = replayArtistTrack(topArtist),
                                artistName = topArtist.name
                            )
                        } ?: data.topSongs.firstOrNull()?.let { topSong ->
                            preparedArtwork.lookupReplayArtwork(
                                url = topSong.coverUrl,
                                track = replayTrack(topSong),
                                artistName = null
                            )
                        }
                        val file = PulseReplayShareImage.create(
                            context = app,
                            snapshot = data,
                            colors = colors,
                            preloadedArtistBitmap = preloadedHero?.asAndroidBitmap()
                        )
                        val intent = ListeningStatsImage.shareIntent(app, file, "Pulse Replay")
                        context.startActivity(Intent.createChooser(intent, "Share Pulse Replay"))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        Toast.makeText(context, "Could not share Pulse Replay right now.", Toast.LENGTH_SHORT).show()
                    } finally {
                        isSharing = false
                    }
                }
            }
        }
        PulseReplayStory(
            snapshot = snapshot,
            slides = slides,
            activeIndex = activeIndex,
            progress = { slideProgress },
            loading = loading,
            paused = isPaused,
            muted = isMuted,
            sharing = isSharing,
            background = { Brush.linearGradient(listOf(bgTop, bgMid, bgBot)) },
            onMute = { isMuted = !isMuted },
            onClose = onDismiss,
            onShare = share,
            preparedArtwork = preparedArtwork,
            artworkPreparationDone = artworkPreparationDone,
            inFlightArtwork = inFlightArtwork,
            artworkSession = artworkSession,
            onPreparedArtworkLoaded = { key, image -> preparedArtwork[key] = image },
            landscapeSafePadding = landscapeSafePadding,
            modifier = Modifier.pointerInput(slides.size, loading) {
                if (loading || slides.isEmpty()) return@pointerInput
                // Tap left/right to navigate, or hold the current story to pause.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val downTime = System.currentTimeMillis()
                    isPaused = true
                    val up = try {
                        val tap = waitForUpOrCancellation()
                        // A short viewport may consume the drag to scroll the story.
                        // Keep the timer paused until the touch is released.
                        if (tap == null) {
                            while (currentEvent.changes.any { it.pressed }) awaitPointerEvent(PointerEventPass.Final)
                        }
                        tap
                    } finally {
                        isPaused = false
                    }
                    if (up != null && !up.isConsumed && System.currentTimeMillis() - downTime < 260L) {
                        if (down.position.x < size.width * 0.32f) {
                            if (activeIndex > 0) activeIndex-- else slideProgress = 0f
                        } else {
                            if (activeIndex < slides.lastIndex) activeIndex++ else onDismiss()
                        }
                    }
                }
            }
        )
    }
}

@Composable
internal fun PulseReplayStory(
    snapshot: PulseReplaySnapshot?,
    slides: List<PulseReplaySlide>,
    activeIndex: Int,
    progress: () -> Float,
    loading: Boolean,
    paused: Boolean,
    muted: Boolean,
    sharing: Boolean,
    background: () -> Brush,
    onMute: () -> Unit,
    onClose: () -> Unit,
    onShare: (() -> Unit)?,
    modifier: Modifier = Modifier,
    preparedArtwork: Map<ReplayArtworkKey, ImageBitmap>? = null,
    artworkPreparationDone: Boolean = false,
    inFlightArtwork: Map<ReplayArtworkKey, Boolean>? = null,
    artworkSession: ReplayArtworkSession? = null,
    onPreparedArtworkLoaded: ((ReplayArtworkKey, ImageBitmap) -> Unit)? = null,
    landscapeSafePadding: PaddingValues? = null
) {
    val slide = slides.getOrNull(activeIndex)
    val activeSlide = rememberUpdatedState(slide)
    val platformHaptics = rememberUpdatedState(LocalHapticFeedback.current)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val beat: (Boolean) -> Unit = remember(lifecycle) {
        var lastBeat = -100L
        { accent ->
            val now = SystemClock.uptimeMillis()
            // Share a pulse when a slide transition and its opening motion coincide.
            if (now - lastBeat >= 75L && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                lastBeat = now
                platformHaptics.value.performHapticFeedback(
                    if (accent) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove
                )
            }
        }
    }
    LaunchedEffect(loading, slide) {
        beat(!loading)
    }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val palette = currentReplayPalette()
    val logoSurface = remember(palette) {
        palette.storyContrastSurfaces().maxBy { it.luminance() }
    }
    val logoGradient = rememberBrandGradient(logoSurface)
    val safeInsetModifier = if (landscape && landscapeSafePadding != null) {
        Modifier.padding(landscapeSafePadding)
    } else {
        Modifier.safeDrawingPadding()
    }
    BoxWithConstraints(
        modifier.fillMaxSize().drawWithCache {
            val brush = background()
            onDrawBehind { drawRect(brush) }
        }.then(safeInsetModifier).testTag("pulse_replay_dialog"),
        contentAlignment = Alignment.TopCenter
    ) {
        val shortScreen = maxHeight < 520.dp
        val inlineControls = (landscape || shortScreen) && maxWidth >= 460.dp
        val sideInset = if (shortScreen) 12.dp else 16.dp
        Column(Modifier.widthIn(max = if (landscape) 1000.dp else 560.dp).fillMaxSize()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = sideInset, vertical = if (shortScreen) 4.dp else 8.dp),
                verticalArrangement = Arrangement.spacedBy(if (shortScreen) 5.dp else 10.dp)) {
                if (!inlineControls) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (onShare != null) ReplayShareControl(sharing, onShare)
                        Spacer(Modifier.weight(1f))
                        ReplayHeaderControls(muted, onMute, onClose)
                    }
                }
                if (!inlineControls) ReplayProgress(slides.size, loading, activeIndex, progress)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (inlineControls && onShare != null) ReplayShareControl(sharing, onShare)
                    Text(snapshot?.let { "Pulse Replay · ${it.periodLabel}" } ?: "Pulse Replay",
                        color = Color.White.copy(alpha = .92f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Image(painterResource(R.drawable.wavtape_lockup), "WavTape", contentScale = ContentScale.Fit,
                        modifier = Modifier.widthIn(max = 135.dp).height(20.dp).brandGradientMask(logoGradient))
                    if (inlineControls) ReplayHeaderControls(muted, onMute, onClose)
                }
                if (inlineControls) ReplayProgress(slides.size, loading, activeIndex, progress)
            }

            Box(Modifier.weight(1f).fillMaxWidth().testTag("pulse_replay_stage")) {
                when {
                    loading -> PulseReplayLoadingSlide()
                    snapshot == null || !snapshot.hasData || slides.isEmpty() ->
                        PulseReplayEmptyState(loadFailed = snapshot == null, landscape = landscape)
                    else -> {
                        AnimatedContent(
                            targetState = slide,
                            modifier = Modifier.fillMaxSize(),
                            transitionSpec = {
                                (fadeIn(tween(340, easing = LinearEasing)) + scaleIn(tween(380), initialScale = 0.97f)) togetherWith
                                    fadeOut(tween(220))
                            },
                            label = "pulse_replay_slide_content"
                        ) { displayedSlide ->
                            val slideBeat: (Boolean) -> Unit = remember(displayedSlide, beat) {
                                { accent -> if (displayedSlide == activeSlide.value) beat(accent) }
                            }
                            CompositionLocalProvider(LocalArtworkRequestsActive provides true,
                                LocalPreparedReplayArtwork provides preparedArtwork,
                                LocalPreparedReplayArtworkReady provides artworkPreparationDone,
                                LocalPreparedReplayArtworkInFlight provides inFlightArtwork,
                                LocalPreparedReplayArtworkSaver provides onPreparedArtworkLoaded,
                                LocalReplayArtworkSession provides artworkSession,
                                LocalReplayArtworkVisible provides (displayedSlide == slide),
                                LocalReplayBeat provides slideBeat) {
                                ReplayStoryViewport(displayedSlide, snapshot, paused, landscape)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplayShareControl(sharing: Boolean, onShare: () -> Unit) {
    val palette = currentReplayPalette()
    val shareBrush = remember(palette) { palette.accentGradient(.28f) }
    Box(Modifier.size(44.dp).clip(CircleShape).background(shareBrush)
        .border(1.dp, palette.primaryHighlight.copy(alpha = .48f), CircleShape)
        .clickable(enabled = !sharing, onClick = onShare).testTag("pulse_replay_share"),
        contentAlignment = Alignment.Center) {
        if (sharing) {
            CircularProgressIndicator(Modifier.size(18.dp), color = palette.secondaryHighlight, strokeWidth = 2.dp)
        } else {
            Icon(Icons.Rounded.IosShare, "Share Pulse Replay", tint = Color.White, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun ReplayProgress(slideCount: Int, loading: Boolean, activeIndex: Int, progress: () -> Float) {
    val palette = currentReplayPalette()
    val progressBrush = remember(palette) { palette.accentGradient() }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(slideCount.coerceAtLeast(10)) { index ->
            Box(Modifier.weight(1f).height(3.dp).clip(CircleShape)
                .background(Color.White.copy(alpha = .24f))) {
                if (!loading && index <= activeIndex) {
                    val bounds = if (index < activeIndex) Modifier.fillMaxSize() else
                        Modifier.fillMaxHeight().layout { measurable, constraints ->
                            // Keep per-tick progress reads in measurement, outside composition.
                            val width = (constraints.maxWidth * progress().coerceIn(0f, 1f)).roundToInt()
                            val fill = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                            layout(fill.width, fill.height) { fill.placeRelative(0, 0) }
                        }
                    Box(bounds.clip(CircleShape).background(progressBrush))
                }
            }
        }
    }
}

@Composable
private fun ReplayHeaderControls(muted: Boolean, onMute: () -> Unit, onClose: () -> Unit) {
    val palette = currentReplayPalette()
    IconButton(onClick = onMute, modifier = Modifier.size(44.dp).testTag("pulse_replay_mute")) {
        Icon(if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
            if (muted) "Unmute replay audio" else "Mute replay audio", tint = palette.primaryHighlight, modifier = Modifier.size(22.dp))
    }
    IconButton(onClick = onClose, modifier = Modifier.size(44.dp).testTag("pulse_replay_close")) {
        Icon(Icons.Rounded.Close, "Close Pulse Replay", tint = Color.White, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun ReplayStoryViewport(
    slide: PulseReplaySlide?,
    snapshot: PulseReplaySnapshot,
    paused: Boolean,
    landscape: Boolean
) {
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val compact = maxHeight < 510.dp || maxWidth < 360.dp
        val extraHeight = (maxHeight - 500.dp).coerceIn(0.dp, 240.dp)
        if (landscape && maxWidth >= 460.dp) {
            val height = maxHeight
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("pulse_replay_story_scroll")) {
                Box(Modifier.fillMaxWidth().heightIn(min = height), contentAlignment = Alignment.Center) {
                    CompositionLocalProvider(LocalReplayLandscapeHeight provides height) {
                        when (slide) {
                            PulseReplaySlide.SUMMARY -> SummaryReplaySlide(snapshot, compact, true, extraHeight)
                            PulseReplaySlide.BIGGEST_DAY -> snapshot.peakDay?.let {
                                BiggestDayReplaySlide(snapshot, it, compact, extraHeight)
                            }
                            else -> ReplaySlide(slide, snapshot, compact, paused, extraHeight)
                        }
                    }
                }
            }
        } else if (slide == PulseReplaySlide.SUMMARY) {
            val wide = maxWidth >= 460.dp && compact
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("pulse_replay_story_scroll")) {
                SummaryReplaySlide(snapshot, compact, wide, extraHeight)
            }
        } else if (slide == PulseReplaySlide.BIGGEST_DAY && snapshot.peakDay != null) {
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("pulse_replay_story_scroll")) {
                BiggestDayReplaySlide(snapshot, snapshot.peakDay, compact, extraHeight)
            }
        } else {
            val textAllowance = ((LocalDensity.current.fontScale - 1f).coerceAtLeast(0f) * 190).dp
            val minHeight = 388.dp + textAllowance
            if (maxHeight < minHeight) {
                Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("pulse_replay_story_scroll")) {
                    Box(Modifier.fillMaxWidth().height(minHeight)) { ReplaySlide(slide, snapshot, true, paused, 0.dp) }
                }
            } else {
                ReplaySlide(slide, snapshot, compact, paused, extraHeight)
            }
        }
    }
}

@Composable
private fun ReplaySlide(slide: PulseReplaySlide?, snapshot: PulseReplaySnapshot, compact: Boolean, paused: Boolean,
    extraHeight: Dp) {
    val rowSpacing = extraHeight * .045f
    when (slide) {
        PulseReplaySlide.COVER -> CoverReplaySlide(snapshot, compact)
        PulseReplaySlide.MINUTES -> MinutesReplaySlide(snapshot, compact, paused)
        PulseReplaySlide.PEAK_HOUR -> snapshot.peakHour?.let { PeakHourReplaySlide(it, compact) }
        PulseReplaySlide.TOP_GENRES -> TopGenresReplaySlide(snapshot.topGenres, compact, rowSpacing)
        PulseReplaySlide.TOP_ARTIST_REVEAL -> TopArtistRevealSlide(snapshot.topArtists, compact, paused)
        PulseReplaySlide.TOP_ARTISTS -> TopArtistsListSlide(snapshot.topArtists, compact, rowSpacing)
        PulseReplaySlide.TOP_SONG_REVEAL -> snapshot.topSongs.firstOrNull()?.let { TopSongRevealSlide(it, compact, paused) }
        PulseReplaySlide.REST_OF_TOP_SONGS -> RestOfTopSongsSlide(snapshot.topSongs, compact, rowSpacing)
        PulseReplaySlide.TOP_ALBUMS -> TopAlbumsSlide(snapshot.topAlbums, compact, rowSpacing, topSongs = snapshot.topSongs)
        PulseReplaySlide.EXPLORED -> ExploredCountsSlide(snapshot, compact, rowSpacing)
        PulseReplaySlide.BIGGEST_DAY, PulseReplaySlide.SUMMARY, null -> Unit
    }
}

@Composable
private fun PulseReplayEmptyState(loadFailed: Boolean, landscape: Boolean) {
    val palette = currentReplayPalette()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .then(if (landscape) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(horizontal = 32.dp)
            .testTag("pulse_replay_empty"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.GraphicEq,
                contentDescription = null,
                tint = palette.secondaryHighlight,
                modifier = Modifier.size(34.dp)
            )
        }
        Spacer(Modifier.height(20.dp))
        Text(
            text = if (loadFailed) "Couldn’t load Pulse Replay" else "No listening last month",
            color = Color.White,
            fontSize = 24.sp,
            fontWeight = FontWeight.ExtraBold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = if (loadFailed) "Close Replay and try again." else "Your next Replay will be ready at month-end.",
            color = Color.White.copy(alpha = 0.80f),
            fontSize = 15.sp,
            lineHeight = 22.sp,
            textAlign = TextAlign.Center
        )
    }
}
