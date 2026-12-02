package com.example.ui.screens

import android.content.Intent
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ui.util.LocalArtworkRequestsActive
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.example.R
import com.example.assistant.PulseReplaySnapshot
import com.example.assistant.PulseReplayStore
import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.repository.ListeningStatsRepository
import com.example.playback.AudioQuality
import com.example.ui.util.ListeningStatsImage
import com.example.ui.util.PulseReplayShareImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Full-screen interactive Pulse Replay story player powered by local Listening Stats.
 * Features segmented story progress, tap left/right & hold-to-pause gestures,
 * cross-fading slide-matched gradients, optional muted/unmuted soundtrack previews,
 * and one-tap Replay poster sharing.
 */
@Composable
internal fun PulseReplayDialog(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val repository = remember(app) { ListeningStatsRepository.get(app) }
    val scope = rememberCoroutineScope()

    var snapshot by remember { mutableStateOf<PulseReplaySnapshot?>(null) }
    var loading by remember { mutableStateOf(true) }
    var activeIndex by remember { mutableIntStateOf(0) }
    var slideProgress by remember { mutableFloatStateOf(0f) }
    var isPaused by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var isSharing by remember { mutableStateOf(false) }

    // Load the current calendar month’s listening history.
    LaunchedEffect(repository) {
        loading = true
        val startMs = System.currentTimeMillis()
        val loaded = runCatching { PulseReplayStore.loadOrRefresh(app, repository) }.getOrNull()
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

    // Dedicated lightweight preview player so Replay soundtrack never overwrites the user's main queue.
    val previewPlayer = remember(app) {
        ExoPlayer.Builder(app)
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
    DisposableEffect(previewPlayer) {
        onDispose {
            runCatching {
                previewPlayer.stop()
                previewPlayer.release()
            }
        }
    }

    // Apply mute and hold-to-pause states immediately to preview audio.
    LaunchedEffect(isMuted, isPaused) {
        previewPlayer.volume = if (isMuted) 0f else 0.85f
        if (isPaused) {
            if (previewPlayer.isPlaying) previewPlayer.pause()
        } else if (!isMuted && previewPlayer.mediaItemCount > 0) {
            previewPlayer.play()
        }
    }

    // Switch preview soundtrack snippet smoothly per slide when unmuted.
    var activeTrackId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(currentSlide, snapshot, isMuted) {
        val data = snapshot ?: return@LaunchedEffect
        val slide = currentSlide ?: return@LaunchedEffect
        if (isMuted || slide == PulseReplaySlide.COVER || slide == PulseReplaySlide.MINUTES) {
            if (isMuted && previewPlayer.isPlaying) previewPlayer.pause()
            return@LaunchedEffect
        }
        val desiredTrackId = when (slide) {
            PulseReplaySlide.BIGGEST_DAY -> data.peakDay?.topTrackId?.takeIf { it.isNotBlank() }
                ?: data.topSongs.firstOrNull()?.trackId
            PulseReplaySlide.TOP_SONG_REVEAL, PulseReplaySlide.SUMMARY -> data.topSongs.firstOrNull()?.trackId
            PulseReplaySlide.REST_OF_TOP_SONGS -> data.topSongs.getOrNull(1)?.trackId ?: data.topSongs.firstOrNull()?.trackId
            PulseReplaySlide.TOP_ARTIST_REVEAL -> data.topSongs.firstOrNull()?.trackId
            PulseReplaySlide.TOP_ARTISTS -> data.topSongs.getOrNull(2)?.trackId ?: data.topSongs.firstOrNull()?.trackId
            PulseReplaySlide.TOP_ALBUMS -> data.topSongs.getOrNull(3)?.trackId ?: data.topSongs.firstOrNull()?.trackId
            else -> data.topSongs.getOrNull(activeIndex % data.topSongs.size.coerceAtLeast(1))?.trackId
        }
        if (desiredTrackId.isNullOrBlank() || desiredTrackId == activeTrackId) return@LaunchedEffect
        val videoId = YouTubeAudioStreamService.videoIdFromReference(desiredTrackId, "") ?: return@LaunchedEffect
        try {
            val stream = YouTubeAudioStreamService.resolve(videoId, AudioQuality.MEDIUM_96)
            if (!isActive || isMuted) return@LaunchedEffect
            activeTrackId = desiredTrackId
            previewPlayer.setMediaItem(MediaItem.fromUri(stream.url))
            previewPlayer.prepare()
            previewPlayer.seekTo(35_000L)
            previewPlayer.volume = 0.85f
            if (!isPaused) previewPlayer.play()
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

    val palette = currentPulsePalette()
    val targetGradient = pulseReplayGradientFor(if (loading) null else currentSlide, palette)
    val bgTop by animateColorAsState(targetGradient[0], tween(650), label = "replay_bg_top")
    val bgMid by animateColorAsState(targetGradient[1], tween(650), label = "replay_bg_mid")
    val bgBot by animateColorAsState(targetGradient[2], tween(650), label = "replay_bg_bot")

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = true
        )
    ) {
        BackHandler(onBack = onDismiss)
        val shareableData = snapshot?.takeIf { !loading && it.hasData }
        val share: (() -> Unit)? = shareableData?.let { data ->
            {
                isSharing = true
                scope.launch {
                    try {
                        val file = PulseReplayShareImage.create(app, data)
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
            progress = slideProgress,
            loading = loading,
            paused = isPaused,
            muted = isMuted,
            sharing = isSharing,
            background = Brush.verticalGradient(listOf(bgTop, bgMid, bgBot)),
            onMute = { isMuted = !isMuted },
            onClose = onDismiss,
            onShare = share,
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
    progress: Float,
    loading: Boolean,
    paused: Boolean,
    muted: Boolean,
    sharing: Boolean,
    background: Brush,
    onMute: () -> Unit,
    onClose: () -> Unit,
    onShare: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(
        modifier.fillMaxSize().background(background).safeDrawingPadding().testTag("pulse_replay_dialog"),
        contentAlignment = Alignment.TopCenter
    ) {
        val shortScreen = maxHeight < 520.dp
        val inlineControls = shortScreen && maxWidth >= 460.dp
        val sideInset = if (shortScreen) 12.dp else 16.dp
        Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = sideInset, vertical = if (shortScreen) 4.dp else 8.dp),
                verticalArrangement = Arrangement.spacedBy(if (shortScreen) 5.dp else 10.dp)) {
                if (!inlineControls) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        ReplayHeaderControls(muted, onMute, onClose)
                    }
                }
                if (!inlineControls) ReplayProgress(slides.size, loading, activeIndex, progress)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(snapshot?.let { "Pulse Replay · ${it.periodLabel}" } ?: "Pulse Replay",
                        color = Color.White.copy(alpha = .92f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Image(painterResource(R.drawable.wavtape_lockup), "WavTape", contentScale = ContentScale.Fit,
                        modifier = Modifier.widthIn(max = 135.dp).height(20.dp))
                    if (inlineControls) ReplayHeaderControls(muted, onMute, onClose)
                }
                if (inlineControls) ReplayProgress(slides.size, loading, activeIndex, progress)
            }

            Box(Modifier.weight(1f).fillMaxWidth().testTag("pulse_replay_stage")) {
                when {
                    loading -> PulseReplayLoadingSlide()
                    snapshot == null || !snapshot.hasData || slides.isEmpty() ->
                        PulseReplayEmptyState(snapshot?.nextUpdateLabel ?: "For this month")
                    else -> {
                        AnimatedContent(
                            targetState = slides.getOrNull(activeIndex),
                            modifier = Modifier.fillMaxSize(),
                            transitionSpec = {
                                (fadeIn(tween(340, easing = LinearEasing)) + scaleIn(tween(380), initialScale = 0.97f)) togetherWith
                                    fadeOut(tween(220))
                            },
                            label = "pulse_replay_slide_content"
                        ) { slide ->
                            CompositionLocalProvider(LocalArtworkRequestsActive provides true) {
                                ReplayStoryViewport(slide, snapshot, paused)
                            }
                        }
                    }
                }
            }

            if (onShare != null) {
                val palette = currentPulsePalette()
                val shareBrush = remember(palette) { palette.accentGradient(.28f) }
                Box(Modifier.align(Alignment.End).padding(end = sideInset, top = 4.dp, bottom = 6.dp)
                    .size(48.dp).clip(CircleShape).background(shareBrush)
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
        }
    }
}

@Composable
private fun ReplayProgress(slideCount: Int, loading: Boolean, activeIndex: Int, progress: Float) {
    val palette = currentPulsePalette()
    val progressBrush = remember(palette) { palette.accentGradient() }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(slideCount.coerceAtLeast(10)) { index ->
            val fill = when {
                loading -> 0f
                index < activeIndex -> 1f
                index == activeIndex -> progress
                else -> 0f
            }
            Box(Modifier.weight(1f).height(3.dp).clip(CircleShape)
                .background(Color.White.copy(alpha = .24f))) {
                if (fill > 0f) Box(Modifier.fillMaxHeight().fillMaxWidth(fill).clip(CircleShape).background(progressBrush))
            }
        }
    }
}

@Composable
private fun ReplayHeaderControls(muted: Boolean, onMute: () -> Unit, onClose: () -> Unit) {
    val palette = currentPulsePalette()
    IconButton(onClick = onMute, modifier = Modifier.size(44.dp).testTag("pulse_replay_mute")) {
        Icon(if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
            if (muted) "Unmute replay audio" else "Mute replay audio", tint = palette.primaryHighlight, modifier = Modifier.size(22.dp))
    }
    IconButton(onClick = onClose, modifier = Modifier.size(44.dp).testTag("pulse_replay_close")) {
        Icon(Icons.Rounded.Close, "Close Pulse Replay", tint = Color.White, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun ReplayStoryViewport(slide: PulseReplaySlide?, snapshot: PulseReplaySnapshot, paused: Boolean) {
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val compact = maxHeight < 510.dp || maxWidth < 360.dp
        if (slide == PulseReplaySlide.SUMMARY) {
            val viewportHeight = maxHeight
            val wide = maxWidth >= 460.dp && compact
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("pulse_replay_story_scroll")) {
                SummaryReplaySlide(snapshot, compact, wide, Modifier.heightIn(min = viewportHeight))
            }
        } else if (slide == PulseReplaySlide.BIGGEST_DAY && snapshot.peakDay != null) {
            val viewportHeight = maxHeight
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("pulse_replay_story_scroll")) {
                BiggestDayReplaySlide(snapshot, snapshot.peakDay, compact, Modifier.heightIn(min = viewportHeight))
            }
        } else {
            val textAllowance = ((LocalDensity.current.fontScale - 1f).coerceAtLeast(0f) * 190).dp
            val minHeight = 388.dp + textAllowance
            if (maxHeight < minHeight) {
                Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("pulse_replay_story_scroll")) {
                    Box(Modifier.fillMaxWidth().height(minHeight)) { ReplaySlide(slide, snapshot, true, paused) }
                }
            } else {
                ReplaySlide(slide, snapshot, compact, paused)
            }
        }
    }
}

@Composable
private fun ReplaySlide(slide: PulseReplaySlide?, snapshot: PulseReplaySnapshot, compact: Boolean, paused: Boolean) {
    when (slide) {
        PulseReplaySlide.COVER -> CoverReplaySlide(snapshot, compact)
        PulseReplaySlide.MINUTES -> MinutesReplaySlide(snapshot, compact, paused)
        PulseReplaySlide.BIGGEST_DAY -> snapshot.peakDay?.let { BiggestDayReplaySlide(snapshot, it, compact) }
        PulseReplaySlide.PEAK_HOUR -> snapshot.peakHour?.let { PeakHourReplaySlide(it, compact) }
        PulseReplaySlide.TOP_GENRES -> TopGenresReplaySlide(snapshot.topGenres, compact)
        PulseReplaySlide.TOP_ARTIST_REVEAL -> TopArtistRevealSlide(snapshot.topArtists, compact, paused)
        PulseReplaySlide.TOP_ARTISTS -> TopArtistsListSlide(snapshot.topArtists, compact)
        PulseReplaySlide.TOP_SONG_REVEAL -> snapshot.topSongs.firstOrNull()?.let { TopSongRevealSlide(it, compact, paused) }
        PulseReplaySlide.REST_OF_TOP_SONGS -> RestOfTopSongsSlide(snapshot.topSongs, compact)
        PulseReplaySlide.TOP_ALBUMS -> TopAlbumsSlide(snapshot.topAlbums, compact)
        PulseReplaySlide.EXPLORED -> ExploredCountsSlide(snapshot, compact)
        PulseReplaySlide.SUMMARY, null -> Unit
    }
}

@Composable
private fun PulseReplayEmptyState(updatedLabel: String) {
    val palette = currentPulsePalette()
    Column(
        modifier = Modifier
            .fillMaxSize()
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
            text = "Your Pulse Replay is warming up",
            color = Color.White,
            fontSize = 24.sp,
            fontWeight = FontWeight.ExtraBold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "Play a few songs in WavTape to unlock your animated listening story. Start listening to build this month’s Replay.",
            color = Color.White.copy(alpha = 0.80f),
            fontSize = 15.sp,
            lineHeight = 22.sp,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(14.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White.copy(alpha = 0.12f))
                .padding(horizontal = 14.dp, vertical = 7.dp)
        ) {
            Text(
                text = updatedLabel,
                color = palette.secondaryHighlight,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
