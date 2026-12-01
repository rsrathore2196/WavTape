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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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

    // Load or refresh the monthly snapshot (auto-updates on the 1st of every month).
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

    val targetGradient = pulseReplayGradientFor(if (loading) null else currentSlide)
    val bgTop by animateColorAsState(targetGradient[0], tween(650), label = "replay_bg_top")
    val bgMid by animateColorAsState(targetGradient[1], tween(650), label = "replay_bg_mid")
    val bgBot by animateColorAsState(targetGradient[2], tween(650), label = "replay_bg_bot")

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        BackHandler(onBack = onDismiss)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(bgTop, bgMid, bgBot)))
                .statusBarsPadding()
                .navigationBarsPadding()
                .testTag("pulse_replay_dialog")
        ) {
            val isCompactHeight = maxHeight < 520.dp
            val containerWidth = if (maxWidth > 600.dp) 520.dp else maxWidth

            // Tap left/right to navigate slides, hold anywhere to pause.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(slides.size, loading) {
                        if (loading || slides.isEmpty()) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val downTime = System.currentTimeMillis()
                            isPaused = true
                            val up = waitForUpOrCancellation()
                            isPaused = false
                            if (up != null) {
                                val heldMs = System.currentTimeMillis() - downTime
                                if (heldMs < 260L) {
                                    if (down.position.x < size.width * 0.32f) {
                                        if (activeIndex > 0) activeIndex-- else slideProgress = 0f
                                    } else {
                                        if (activeIndex < slides.lastIndex) activeIndex++ else onDismiss()
                                    }
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.TopCenter
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = containerWidth)
                        .fillMaxSize()
                ) {
                    // Top bar: Mute/Unmute & Close controls + Segmented story bar + Replay label & WavTape lockup
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = if (isCompactHeight) 4.dp else 8.dp),
                        verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 6.dp else 10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = { isMuted = !isMuted },
                                modifier = Modifier.size(40.dp).testTag("pulse_replay_mute")
                            ) {
                                Icon(
                                    imageVector = if (isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                                    contentDescription = if (isMuted) "Unmute replay audio" else "Mute replay audio",
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.size(40.dp).testTag("pulse_replay_close")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Close Pulse Replay",
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }

                        // Segmented progress bar
                        val segmentCount = slides.size.coerceAtLeast(10)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            for (i in 0 until segmentCount) {
                                val fill = when {
                                    loading -> 0f
                                    i < activeIndex -> 1f
                                    i == activeIndex -> slideProgress
                                    else -> 0f
                                }
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(3.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.24f))
                                ) {
                                    if (fill > 0f) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .fillMaxWidth(fill)
                                                .clip(CircleShape)
                                                .background(Color.White)
                                        )
                                    }
                                }
                            }
                        }

                        // Brand header row: "Pulse Replay '26" on left, WavTape logo lockup on right
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Pulse Replay '${snapshot?.shortYear ?: (java.time.LocalDate.now().year % 100)}",
                                color = Color.White.copy(alpha = 0.92f),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Image(
                                painter = painterResource(id = R.drawable.wavtape_lockup),
                                contentDescription = "WavTape",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.height(20.dp)
                            )
                        }
                    }

                    // Main Slide Stage
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        when {
                            loading -> PulseReplayLoadingSlide()
                            snapshot == null || !snapshot!!.hasData || slides.isEmpty() -> {
                                PulseReplayEmptyState(
                                    updatedLabel = snapshot?.nextUpdateLabel ?: "Updates on the 1st of every month"
                                )
                            }
                            else -> {
                                val data = snapshot!!
                                AnimatedContent(
                                    targetState = currentSlide,
                                    transitionSpec = {
                                        (fadeIn(tween(340, easing = LinearEasing)) + scaleIn(tween(380), initialScale = 0.97f)) togetherWith
                                            fadeOut(tween(220))
                                    },
                                    label = "pulse_replay_slide_content"
                                ) { slide ->
                                    when (slide) {
                                        PulseReplaySlide.COVER -> CoverReplaySlide(data, isCompactHeight)
                                        PulseReplaySlide.MINUTES -> MinutesReplaySlide(data, isCompactHeight, isPaused)
                                        PulseReplaySlide.BIGGEST_DAY -> data.peakDay?.let {
                                            BiggestDayReplaySlide(data, it, isCompactHeight)
                                        }
                                        PulseReplaySlide.PEAK_HOUR -> data.peakHour?.let {
                                            PeakHourReplaySlide(it, isCompactHeight)
                                        }
                                        PulseReplaySlide.TOP_GENRES -> TopGenresReplaySlide(data.topGenres, isCompactHeight)
                                        PulseReplaySlide.TOP_ARTIST_REVEAL -> TopArtistRevealSlide(data.topArtists, isCompactHeight, isPaused)
                                        PulseReplaySlide.TOP_ARTISTS -> TopArtistsListSlide(data.topArtists, isCompactHeight)
                                        PulseReplaySlide.TOP_SONG_REVEAL -> data.topSongs.firstOrNull()?.let {
                                            TopSongRevealSlide(it, isCompactHeight, isPaused)
                                        }
                                        PulseReplaySlide.REST_OF_TOP_SONGS -> RestOfTopSongsSlide(data.topSongs, isCompactHeight)
                                        PulseReplaySlide.TOP_ALBUMS -> TopAlbumsSlide(data.topAlbums, isCompactHeight)
                                        PulseReplaySlide.EXPLORED -> ExploredCountsSlide(data, isCompactHeight)
                                        PulseReplaySlide.SUMMARY -> SummaryReplaySlide(data, isCompactHeight)
                                        null -> Unit
                                    }
                                }
                            }
                        }
                    }
                }

                // Bottom-right floating circular Share button (matches video!)
                val shareableData = snapshot?.takeIf { !loading && it.hasData }
                if (shareableData != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 22.dp, bottom = if (isCompactHeight) 14.dp else 26.dp)
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.16f))
                            .border(1.dp, Color.White.copy(alpha = 0.24f), CircleShape)
                            .clickable(enabled = !isSharing) {
                                isSharing = true
                                scope.launch {
                                    try {
                                        val file = PulseReplayShareImage.create(app, shareableData)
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
                            .testTag("pulse_replay_share"),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSharing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = Color.White
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.IosShare,
                                contentDescription = "Share Pulse Replay",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PulseReplayEmptyState(updatedLabel: String) {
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
                tint = Color(0xFF78E8FF),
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
            text = "Play a few songs in WavTape to unlock your animated listening story. Pulse Replay updates automatically on the 1st of every month.",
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
                color = Color(0xFF78E8FF),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
