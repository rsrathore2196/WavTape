package com.example.ui.components

import android.content.res.Configuration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.data.model.MusicTrack
import com.example.data.model.TrackLyrics
import com.example.playback.PlayerUiState
import com.example.ui.util.localizedCatalogText
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure geometry helpers for the circular progress/seek arc hugging the oversized
 * Poster artwork rim in both portrait and landscape layouts.
 */
internal object PosterRingGeometry {
    // Portrait: oversized circle anchored off the top-left corner sweeping across the upper screen.
    const val PORTRAIT_CENTER_X = 0.13f
    const val PORTRAIT_CENTER_Y = 0.06f
    const val PORTRAIT_RADIUS = 1.14f

    // Landscape: oversized circle anchored off the left edge.
    const val LANDSCAPE_CENTER_X = 0.04f
    const val LANDSCAPE_CENTER_Y = 0.30f
    const val LANDSCAPE_RADIUS = 0.953f

    /** Screen-space arc span along the visible lower-right rim (portrait) or right rim (landscape). */
    fun arcSpanDegrees(landscape: Boolean): Pair<Float, Float> =
        if (landscape) 50f to -100f else 100f to -64f

    /** Distance from [point] to the circular rim of [center]/[radius]. */
    fun distanceToRim(point: Offset, center: Offset, radius: Float): Float =
        abs(hypot(point.x - center.x, point.y - center.y) - radius)

    /** Returns true if [point] lies inside the interactive seek band around the visible arc. */
    fun isOnSeekBand(point: Offset, center: Offset, radius: Float, bandPx: Float, landscape: Boolean): Boolean {
        if (distanceToRim(point, center, radius) > bandPx) return false
        val fraction = rawFractionAt(point, center, landscape)
        return fraction in -0.06f..1.06f
    }

    /** Normalized [0..1] playback progress at [point] along the arc. */
    fun fractionAt(point: Offset, center: Offset, landscape: Boolean): Float =
        rawFractionAt(point, center, landscape).coerceIn(0f, 1f)

    private fun rawFractionAt(point: Offset, center: Offset, landscape: Boolean): Float {
        val (startDeg, sweepDeg) = arcSpanDegrees(landscape)
        val angleDeg = Math.toDegrees(atan2((point.y - center.y).toDouble(), (point.x - center.x).toDouble())).toFloat()
        var delta = angleDeg - startDeg
        while (delta > 180f) delta -= 360f
        while (delta < -180f) delta += 360f
        return delta / sweepDeg
    }

    /**
     * How closely [dragDelta] moves tangent to the ring at [point] (1 = pure arc scrub, 0 = radial drag).
     * Lets vertical swipe-down-to-minimize pass through cleanly when dragging across the ring.
     */
    fun alongness(point: Offset, center: Offset, dragDelta: Offset): Float {
        val dist = dragDelta.getDistance()
        if (dist <= 0.001f) return 0f
        val rx = point.x - center.x
        val ry = point.y - center.y
        val rLen = hypot(rx, ry)
        if (rLen <= 0.001f) return 0f
        val tx = -ry / rLen
        val ty = rx / rLen
        return abs((dragDelta.x * tx + dragDelta.y * ty) / dist)
    }
}

private val RingExpandSpring = spring<Float>(dampingRatio = 0.7f, stiffness = 340f)
private val RingCollapseSpring = spring<Float>(dampingRatio = 0.9f, stiffness = 170f)
private const val RING_START_PEEK_MS = 2_800L
private const val RING_RELEASE_PEEK_MS = 1_300L

/**
 * Full-screen Poster player presentation with oversized circular artwork extending beyond
 * upper/side edges, an interactive circular seek ring, dark artwork-adaptive backdrop,
 * WavTape's existing [SyncedLyricsView] (word-level sync, translation, romanization, offset),
 * and translucent vertical transport pill buttons.
 */
@Composable
internal fun PosterPlayerLayout(
    track: MusicTrack,
    uiState: PlayerUiState,
    artworkRequest: ImageRequest,
    artistLabel: String,
    topColor: State<Color>,
    bottomColor: State<Color>,
    accentColor: State<Color>,
    lyrics: TrackLyrics?,
    lyricsOffsetMs: Int,
    playbackPositionFlow: StateFlow<Long>?,
    currentPositionProvider: () -> Long,
    trackDurationProvider: () -> Long,
    showRomanization: Boolean,
    showTranslation: Boolean,
    onRetryLyrics: () -> Unit,
    onPlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onToggleFavorite: (MusicTrack) -> Unit,
    onOpenMenu: () -> Unit,
    menuContent: @Composable () -> Unit,
    isScreenVisible: Boolean,
    modifier: Modifier = Modifier,
    preview: Boolean = false,
    displayedQuality: String = "",
    lyricsProviderName: String = "",
    isRomanizeLoading: Boolean = false,
    isTranslateLoading: Boolean = false,
    onToggleRomanize: (() -> Unit)? = null,
    onToggleTranslate: (() -> Unit)? = null,
    onOpenLyricsSize: ((Rect?) -> Unit)? = null,
    onOpenLyricsProvider: ((Rect?) -> Unit)? = null
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val isTablet = configuration.smallestScreenWidthDp >= 600
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val holdGuard = LocalPlayerHoldGuard.current
    val scope = rememberCoroutineScope()
    val measurer = rememberTextMeasurer(cacheSize = 16)

    val ringExpand = remember { Animatable(0f) }
    val ringHeld = remember { booleanArrayOf(false) }
    val scrubMs = remember { mutableLongStateOf(-1L) }
    val currentPosMs = remember { mutableLongStateOf(currentPositionProvider().coerceAtLeast(0L)) }
    val currentDurMs = remember { mutableLongStateOf(trackDurationProvider().coerceAtLeast(0L)) }

    val latestOnSeek by rememberUpdatedState(onSeekTo)
    val latestDurationProvider by rememberUpdatedState(trackDurationProvider)

    LaunchedEffect(track.id, uiState.isPlaying, isScreenVisible, preview) {
        if (preview) {
            currentPosMs.longValue = currentPositionProvider().coerceAtLeast(0L)
            currentDurMs.longValue = trackDurationProvider().coerceAtLeast(0L)
            return@LaunchedEffect
        }
        if (!isScreenVisible) return@LaunchedEffect
        if (uiState.isPlaying && !ringHeld[0]) {
            launch {
                ringExpand.animateTo(1f, RingExpandSpring)
                delay(RING_START_PEEK_MS)
                if (!ringHeld[0]) ringExpand.animateTo(0f, RingCollapseSpring)
            }
        }
        while (isActive) {
            currentDurMs.longValue = trackDurationProvider().coerceAtLeast(0L)
            if (!ringHeld[0]) {
                currentPosMs.longValue = currentPositionProvider().coerceAtLeast(0L)
            }
            delay(if (uiState.isPlaying) 120L else 350L)
        }
    }

    val labelStyle = remember {
        TextStyle(color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp)
    }
    val hasLyrics = !lyrics?.lines.isNullOrEmpty()

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val top = topColor.value
                val bottom = bottomColor.value
                drawRect(
                    brush = Brush.verticalGradient(
                        listOf(
                            Color(
                                red = (top.red * 0.28f + 0.03f).coerceIn(0f, 1f),
                                green = (top.green * 0.22f + 0.025f).coerceIn(0f, 1f),
                                blue = (top.blue * 0.18f + 0.02f).coerceIn(0f, 1f),
                                alpha = 1f
                            ),
                            Color(
                                red = (bottom.red * 0.22f + 0.04f).coerceIn(0f, 1f),
                                green = (bottom.green * 0.17f + 0.03f).coerceIn(0f, 1f),
                                blue = (bottom.blue * 0.14f + 0.025f).coerceIn(0f, 1f),
                                alpha = 1f
                            ),
                            Color(0xFF0A0908)
                        )
                    )
                )
            }
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val wPx = constraints.maxWidth.toFloat()
            val hPx = constraints.maxHeight.toFloat()
            val posterUnit = if (isLandscape) {
                if (isTablet) minOf(hPx, wPx * 0.45f) else hPx
            } else {
                if (isTablet) minOf(wPx, hPx * 0.48f) else wPx
            }
            val circleCenter = if (isLandscape) {
                Offset(PosterRingGeometry.LANDSCAPE_CENTER_X * posterUnit, PosterRingGeometry.LANDSCAPE_CENTER_Y * posterUnit)
            } else {
                Offset(PosterRingGeometry.PORTRAIT_CENTER_X * posterUnit, PosterRingGeometry.PORTRAIT_CENTER_Y * posterUnit)
            }
            val circleRadius = (if (isLandscape) PosterRingGeometry.LANDSCAPE_RADIUS else PosterRingGeometry.PORTRAIT_RADIUS) * posterUnit
            val coverDiameterDp = with(density) { (circleRadius * 2f).toDp() }
            val ringPushDp = with(density) { (ringExpand.value * 26.dp.toPx()).roundToInt() }

            // Oversized circular album artwork extending beyond the top/left edges.
            Box(
                modifier = Modifier
                    .size(coverDiameterDp)
                    .offset {
                        IntOffset(
                            (circleCenter.x - circleRadius).roundToInt(),
                            (circleCenter.y - circleRadius).roundToInt()
                        )
                    }
                    .clip(CircleShape)
                    .background(Color(0xFF1A1817), CircleShape)
                    .testTag("poster_circular_artwork"),
                contentAlignment = Alignment.Center
            ) {
                if (track.coverUrl.isNotBlank()) {
                    AsyncImage(
                        model = artworkRequest,
                        contentDescription = "Album artwork",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.40f),
                        modifier = Modifier.size(64.dp)
                    )
                }
                // Subtle darkening along the lower rim so the seek arc stays legible.
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.radialGradient(
                                0.72f to Color.Transparent,
                                1.0f to Color.Black.copy(alpha = 0.30f)
                            )
                        )
                )
            }

            // Interactive circular seek indicator hugging the artwork rim.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("poster_seek_ring")
                    .then(
                        if (preview) Modifier
                        else Modifier.pointerInput(track.id, isLandscape, circleCenter, circleRadius, holdGuard) {
                            val bandPx = 28.dp.toPx()
                            val slop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = true, pass = PointerEventPass.Main)
                                if (!PosterRingGeometry.isOnSeekBand(down.position, circleCenter, circleRadius, bandPx, isLandscape)) {
                                    return@awaitEachGesture
                                }
                                val claim = holdGuard
                                var claimed = false
                                var ringStarted = false
                                var scrubbing = false
                                try {
                                    if (claim != null) {
                                        claim.acquire()
                                        claimed = true
                                    }
                                    val dur = latestDurationProvider()
                                    if (dur <= 0L) {
                                        // Keep the hold guard active while the pointer remains stationary on the ring
                                        // without consuming so radial/vertical swipe-down-to-minimize still works.
                                        while (true) {
                                            val event = awaitPointerEvent(PointerEventPass.Main)
                                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                            if (!change.pressed || change.isConsumed) break
                                        }
                                        return@awaitEachGesture
                                    }
                                    ringStarted = true
                                    ringHeld[0] = true
                                    scope.launch { ringExpand.animateTo(1f, RingExpandSpring) }
                                    var travel = Offset.Zero
                                    var lastTick = -1L
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Main)
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) break
                                        if (!scrubbing) {
                                            if (change.isConsumed) break
                                            travel += change.positionChange()
                                            if (travel.getDistance() < slop) continue
                                            if (PosterRingGeometry.alongness(change.position, circleCenter, travel) < 0.50f) {
                                                return@awaitEachGesture
                                            }
                                            scrubbing = true
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                        change.consume()
                                        val targetMs = (dur * PosterRingGeometry.fractionAt(change.position, circleCenter, isLandscape)).toLong()
                                        scrubMs.longValue = targetMs
                                        currentPosMs.longValue = targetMs
                                        val tick = targetMs / 10_000L
                                        if (tick != lastTick) {
                                            if (lastTick >= 0L) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            lastTick = tick
                                        }
                                    }
                                    if (scrubbing && scrubMs.longValue >= 0L) {
                                        latestOnSeek(scrubMs.longValue.coerceIn(0L, dur))
                                    }
                                } finally {
                                    if (claimed) claim?.release()
                                    if (ringStarted) {
                                        ringHeld[0] = false
                                        val collapseDelay = if (scrubbing) RING_RELEASE_PEEK_MS else 220L
                                        scope.launch {
                                            delay(collapseDelay)
                                            if (!ringHeld[0]) ringExpand.animateTo(0f, RingCollapseSpring)
                                        }
                                        scope.launch {
                                            delay(420L)
                                            if (!ringHeld[0]) scrubMs.longValue = -1L
                                        }
                                    }
                                }
                            }
                        }
                    )
                    .drawBehind {
                        val e = ringExpand.value.coerceIn(0f, 1f)
                        val dur = currentDurMs.longValue
                        val pos = if (scrubMs.longValue >= 0L) scrubMs.longValue else currentPosMs.longValue
                        val frac = if (dur > 0L) (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
                        val (startDeg, sweepDeg) = PosterRingGeometry.arcSpanDegrees(isLandscape)
                        val arcR = circleRadius + (2.dp.toPx() + e * 10.dp.toPx())
                        val strokeW = (2.2f + e * 2.8f).dp.toPx()
                        val topLeft = Offset(circleCenter.x - arcR, circleCenter.y - arcR)
                        val arcSize = Size(arcR * 2f, arcR * 2f)

                        drawArc(
                            color = Color.White.copy(alpha = 0.22f + e * 0.16f),
                            startAngle = startDeg,
                            sweepAngle = sweepDeg,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round)
                        )
                        if (frac > 0.002f) {
                            drawArc(
                                color = Color.White.copy(alpha = 0.85f + e * 0.15f),
                                startAngle = startDeg,
                                sweepAngle = sweepDeg * frac,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = Stroke(width = strokeW, cap = StrokeCap.Round)
                            )
                        }
                        val thumbRad = ((startDeg + sweepDeg * frac) * PI / 180.0).toFloat()
                        val thumbPt = Offset(circleCenter.x + cos(thumbRad) * arcR, circleCenter.y + sin(thumbRad) * arcR)
                        drawCircle(Color.White, (3f + e * 3f).dp.toPx(), thumbPt)

                        if (!preview && dur > 0L && e > 0.25f) {
                            val labelAlpha = ((e - 0.25f) / 0.75f).coerceIn(0f, 1f)
                            val posLayout = measurer.measure(formatTime(pos), labelStyle)
                            val durLayout = measurer.measure(formatTime(dur), labelStyle)
                            val startRad = ((startDeg - 2f) * PI / 180.0).toFloat()
                            val endRad = ((startDeg + sweepDeg + 2f) * PI / 180.0).toFloat()
                            val labelR = arcR + 18.dp.toPx()
                            val sPt = Offset(circleCenter.x + cos(startRad) * labelR, circleCenter.y + sin(startRad) * labelR)
                            val ePt = Offset(circleCenter.x + cos(endRad) * labelR, circleCenter.y + sin(endRad) * labelR)
                            drawText(
                                posLayout,
                                topLeft = Offset(
                                    (sPt.x - posLayout.size.width / 2f).coerceIn(8.dp.toPx(), size.width - posLayout.size.width - 8.dp.toPx()),
                                    (sPt.y - posLayout.size.height / 2f).coerceIn(8.dp.toPx(), size.height - posLayout.size.height - 8.dp.toPx())
                                ),
                                alpha = labelAlpha
                            )
                            drawText(
                                durLayout,
                                topLeft = Offset(
                                    (ePt.x - durLayout.size.width / 2f).coerceIn(8.dp.toPx(), size.width - durLayout.size.width - 8.dp.toPx()),
                                    (ePt.y - durLayout.size.height / 2f).coerceIn(8.dp.toPx(), size.height - durLayout.size.height - 8.dp.toPx())
                                ),
                                alpha = labelAlpha
                            )
                        }
                    }
            )

            // Top drag handle pill.
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 12.dp)
                    .size(width = 88.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.65f))
            )

            // Top-right lyrics transform controls & translucent options button.
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 13.dp, end = 22.dp)
                    .then(
                        if (isLandscape) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.End))
                        else Modifier
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (!preview && onToggleRomanize != null) {
                    LyricsTextTransformButton(
                        romanize = true,
                        active = showRomanization,
                        loading = isRomanizeLoading,
                        enabled = hasLyrics,
                        onClick = onToggleRomanize
                    )
                }
                if (!preview && onToggleTranslate != null) {
                    LyricsTextTransformButton(
                        romanize = false,
                        active = showTranslation,
                        loading = isTranslateLoading,
                        enabled = hasLyrics,
                        onClick = onToggleTranslate
                    )
                }
                Box {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.28f))
                            .border(0.7.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                            .testTag("poster_options_button")
                            .then(if (!preview) Modifier.clickable(onClick = onOpenMenu) else Modifier),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "Player options",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    if (!preview) menuContent()
                }
            }

            if (isLandscape) {
                // Landscape: lyrics & metadata occupy the right side clear of the circular artwork.
                val startPad = with(density) {
                    maxOf(posterUnit * 1.04f, wPx * (if (isTablet) 0.46f else 0.48f)).toDp()
                }
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.End))
                        .padding(start = startPad, end = 24.dp, top = 58.dp, bottom = 20.dp)
                ) {
                    if (!preview && (onOpenLyricsSize != null || onOpenLyricsProvider != null)) {
                        PosterLyricsManagementBar(
                            lyricsProviderName = lyricsProviderName,
                            onOpenLyricsSize = onOpenLyricsSize,
                            onOpenLyricsProvider = onOpenLyricsProvider,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        PosterLyricsOrFallback(
                            track = track,
                            artistLabel = artistLabel,
                            lyrics = lyrics,
                            hasLyrics = hasLyrics,
                            uiState = uiState,
                            accentColor = accentColor,
                            lyricsOffsetMs = lyricsOffsetMs,
                            playbackPositionFlow = playbackPositionFlow,
                            currentPositionProvider = currentPositionProvider,
                            showRomanization = showRomanization,
                            showTranslation = showTranslation,
                            onSeekTo = onSeekTo,
                            onRetryLyrics = onRetryLyrics,
                            isScreenVisible = isScreenVisible,
                            preview = preview
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(Modifier.weight(1f)) {
                            if (displayedQuality.isNotBlank()) {
                                PosterQualityBadge(
                                    displayedQuality = displayedQuality,
                                    modifier = Modifier.padding(bottom = 4.dp)
                                )
                            }
                            Text(
                                text = localizedCatalogText(artistLabel),
                                color = Color.White.copy(alpha = 0.62f),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = localizedCatalogText(track.cleanTitle),
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.basicMarquee(iterations = if (preview) 0 else Int.MAX_VALUE)
                            )
                        }
                        TranslucentTransportPillStack(
                            isFavorite = uiState.isFavorite,
                            isPlaying = uiState.isPlaying,
                            isLoading = uiState.isLoading,
                            onToggleFavorite = { onToggleFavorite(track) },
                            onSkipPrevious = onSkipPrevious,
                            onPlayPause = onPlayPause,
                            onSkipNext = onSkipNext,
                            preview = preview
                        )
                    }
                }
            } else {
                // Portrait: lyrics & bottom metadata sit beneath the sweeping circular cover.
                val lyricsTopDp = with(density) {
                    ((posterUnit * 1.19f).coerceAtMost(hPx * 0.57f)).toDp()
                }
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .padding(
                            top = lyricsTopDp,
                            start = 24.dp,
                            end = 96.dp,
                            bottom = 86.dp
                        )
                        .graphicsLayer { translationY = ringPushDp.toFloat() }
                ) {
                    if (!preview && (onOpenLyricsSize != null || onOpenLyricsProvider != null)) {
                        PosterLyricsManagementBar(
                            lyricsProviderName = lyricsProviderName,
                            onOpenLyricsSize = onOpenLyricsSize,
                            onOpenLyricsProvider = onOpenLyricsProvider,
                            modifier = Modifier.padding(bottom = 2.dp)
                        )
                    }
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        PosterLyricsOrFallback(
                            track = track,
                            artistLabel = artistLabel,
                            lyrics = lyrics,
                            hasLyrics = hasLyrics,
                            uiState = uiState,
                            accentColor = accentColor,
                            lyricsOffsetMs = lyricsOffsetMs,
                            playbackPositionFlow = playbackPositionFlow,
                            currentPositionProvider = currentPositionProvider,
                            showRomanization = showRomanization,
                            showTranslation = showTranslation,
                            onSeekTo = onSeekTo,
                            onRetryLyrics = onRetryLyrics,
                            isScreenVisible = isScreenVisible,
                            preview = preview
                        )
                    }
                }

                // Vertical transport pill stack anchored on bottom right.
                TranslucentTransportPillStack(
                    isFavorite = uiState.isFavorite,
                    isPlaying = uiState.isPlaying,
                    isLoading = uiState.isLoading,
                    onToggleFavorite = { onToggleFavorite(track) },
                    onSkipPrevious = onSkipPrevious,
                    onPlayPause = onPlayPause,
                    onSkipNext = onSkipNext,
                    preview = preview,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .navigationBarsPadding()
                        .padding(end = 22.dp, bottom = 24.dp)
                )

                // Bottom-left verified quality badge + muted artist above track title, clearing the right pill stack.
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .navigationBarsPadding()
                        .padding(start = 24.dp, end = 96.dp, bottom = 24.dp)
                ) {
                    if (displayedQuality.isNotBlank()) {
                        PosterQualityBadge(
                            displayedQuality = displayedQuality,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                    }
                    Text(
                        text = localizedCatalogText(artistLabel),
                        color = Color.White.copy(alpha = 0.62f),
                        fontSize = 13.sp,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.basicMarquee(iterations = if (preview) 0 else Int.MAX_VALUE, initialDelayMillis = 1200)
                    )
                    Text(
                        text = localizedCatalogText(track.cleanTitle),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun PosterQualityBadge(
    displayedQuality: String,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.24f), shape)
            .border(0.8.dp, Color.White.copy(alpha = 0.28f), shape)
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .testTag("poster_quality_badge")
    ) {
        Text(
            text = displayedQuality,
            color = Color.White.copy(alpha = 0.88f),
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PosterLyricsManagementBar(
    lyricsProviderName: String,
    onOpenLyricsSize: ((Rect?) -> Unit)?,
    onOpenLyricsProvider: ((Rect?) -> Unit)?,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("poster_lyrics_controls"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (onOpenLyricsSize != null) {
            LyricsTextSizeButton(onClick = onOpenLyricsSize)
        }
        if (onOpenLyricsProvider != null) {
            LyricsProviderPill(
                providerName = lyricsProviderName,
                onClick = onOpenLyricsProvider,
                isEffectivelyDark = true,
                modifier = Modifier.weight(1f, fill = false)
            )
        }
    }
}

@Composable
private fun PosterLyricsOrFallback(
    track: MusicTrack,
    artistLabel: String,
    lyrics: TrackLyrics?,
    hasLyrics: Boolean,
    uiState: PlayerUiState,
    accentColor: State<Color>,
    lyricsOffsetMs: Int,
    playbackPositionFlow: StateFlow<Long>?,
    currentPositionProvider: () -> Long,
    showRomanization: Boolean,
    showTranslation: Boolean,
    onSeekTo: (Long) -> Unit,
    onRetryLyrics: () -> Unit,
    isScreenVisible: Boolean,
    preview: Boolean
) {
    if (hasLyrics) {
        SyncedLyricsView(
            lyrics = lyrics,
            currentPositionMs = currentPositionProvider(),
            playbackPositionFlow = playbackPositionFlow,
            isPlaying = uiState.isPlaying && !preview,
            currentPositionProvider = currentPositionProvider,
            onSeekTo = onSeekTo,
            accentColorState = accentColor,
            isDark = true,
            onRetry = onRetryLyrics,
            showRomanization = showRomanization,
            showTranslation = showTranslation,
            lyricsOffsetMs = lyricsOffsetMs,
            active = isScreenVisible && !preview,
            playerGlassRetry = true,
            modifier = Modifier.fillMaxSize().testTag("poster_synced_lyrics")
        )
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 18.dp)
                .testTag("poster_lyrics_fallback"),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.Start
        ) {
            Text(
                text = localizedCatalogText(track.cleanTitle),
                color = Color.White,
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.ExtraBold,
                    lineHeight = 36.sp
                ),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = localizedCatalogText(artistLabel),
                color = Color.White.copy(alpha = 0.68f),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!preview) {
                Spacer(Modifier.height(16.dp))
                OutlinedButton(
                    onClick = onRetryLyrics,
                    shape = RoundedCornerShape(50),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.28f))
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Load lyrics", color = Color.White, fontSize = 12.sp)
                }
            }
        }
    }
}
