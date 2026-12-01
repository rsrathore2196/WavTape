package com.example.ui.screens

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.assistant.PulseReplayAlbum
import com.example.assistant.PulseReplayArtist
import com.example.assistant.PulseReplayPeakDay
import com.example.assistant.PulseReplayPeakHour
import com.example.assistant.PulseReplaySnapshot
import com.example.assistant.PulseReplayTrack
import com.example.ui.util.rememberOptimizedImageRequest
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class PulseReplaySlide {
    COVER,
    MINUTES,
    BIGGEST_DAY,
    PEAK_HOUR,
    TOP_GENRES,
    TOP_ARTIST_REVEAL,
    TOP_ARTISTS,
    TOP_SONG_REVEAL,
    REST_OF_TOP_SONGS,
    TOP_ALBUMS,
    EXPLORED,
    SUMMARY
}

internal fun pulseReplayGradientFor(slide: PulseReplaySlide?): List<Color> = when (slide) {
    null -> listOf(Color(0xFF3E3B20), Color(0xFF282616), Color(0xFF17160F))
    PulseReplaySlide.COVER -> listOf(Color(0xFF474124), Color(0xFF2B2818), Color(0xFF171610))
    PulseReplaySlide.MINUTES -> listOf(Color(0xFF254723), Color(0xFF1A341B), Color(0xFF0E1D10))
    PulseReplaySlide.BIGGEST_DAY -> listOf(Color(0xFF3A1F5C), Color(0xFF271742), Color(0xFF140D26))
    PulseReplaySlide.PEAK_HOUR -> listOf(Color(0xFF1B4B4D), Color(0xFF13373C), Color(0xFF0B2025))
    PulseReplaySlide.TOP_GENRES -> listOf(Color(0xFF193C2C), Color(0xFF112A20), Color(0xFF0A1914))
    PulseReplaySlide.TOP_ARTIST_REVEAL -> listOf(Color(0xFF155C2B), Color(0xFF0E411E), Color(0xFF092512))
    PulseReplaySlide.TOP_ARTISTS -> listOf(Color(0xFF263B74), Color(0xFF1A2A56), Color(0xFF0F1936))
    PulseReplaySlide.TOP_SONG_REVEAL -> listOf(Color(0xFF6B1E4E), Color(0xFF461637), Color(0xFF250C20))
    PulseReplaySlide.REST_OF_TOP_SONGS -> listOf(Color(0xFF5A1D3D), Color(0xFF3B152C), Color(0xFF1E0D19))
    PulseReplaySlide.TOP_ALBUMS -> listOf(Color(0xFF124D3A), Color(0xFF0D362A), Color(0xFF082019))
    PulseReplaySlide.EXPLORED -> listOf(Color(0xFF1E3E33), Color(0xFF142B24), Color(0xFF0B1A16))
    PulseReplaySlide.SUMMARY -> listOf(Color(0xFF1B2B5C), Color(0xFF121F44), Color(0xFF0A132B))
}

/** Loading intro matching the concentric rotating arcs + "Building your replay..." */
@Composable
internal fun PulseReplayLoadingSlide(modifier: Modifier = Modifier) {
    val infinite = rememberInfiniteTransition(label = "replay_loading")
    val rot1 by infinite.animateFloat(0f, 360f, infiniteRepeatable(tween(2200, easing = LinearEasing)), label = "arc1")
    val rot2 by infinite.animateFloat(360f, 0f, infiniteRepeatable(tween(3000, easing = LinearEasing)), label = "arc2")
    val rot3 by infinite.animateFloat(0f, 360f, infiniteRepeatable(tween(1700, easing = LinearEasing)), label = "arc3")

    Column(
        modifier = modifier.fillMaxSize().testTag("pulse_replay_loading"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Canvas(modifier = Modifier.size(168.dp)) {
            val c = center
            fun arc(radius: Float, startAngle: Float, sweep: Float, strokeW: Float, alpha: Float) {
                drawArc(
                    color = Color.White.copy(alpha = alpha),
                    startAngle = startAngle,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(c.x - radius, c.y - radius),
                    size = Size(radius * 2, radius * 2),
                    style = Stroke(width = strokeW, cap = StrokeCap.Round)
                )
            }
            arc(size.minDimension * 0.46f, rot1, 215f, 2.2.dp.toPx(), 0.25f)
            arc(size.minDimension * 0.36f, rot2 + 40f, 240f, 2.5.dp.toPx(), 0.55f)
            arc(size.minDimension * 0.26f, rot3 + 120f, 190f, 2.8.dp.toPx(), 0.90f)
        }
        Spacer(Modifier.height(26.dp))
        Text(
            text = "Building your replay...",
            color = Color.White,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.3).sp
        )
    }
}

/** Concentric decorative background arcs used on Minutes, Top Artist, and Top Song slides. */
@Composable
private fun ConcentricPulseRings(
    tint: Color,
    modifier: Modifier = Modifier,
    paused: Boolean = false
) {
    val infinite = rememberInfiniteTransition(label = "concentric_rings")
    val spin by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(18_000, easing = LinearEasing)),
        label = "ring_spin"
    )
    val effectiveSpin = if (paused) 0f else spin
    Canvas(modifier = modifier) {
        val c = center
        val maxR = size.minDimension * 0.48f
        val rings = listOf(
            Triple(maxR, 0f, 220f),
            Triple(maxR * 0.78f, 110f, 240f),
            Triple(maxR * 0.58f, 230f, 195f)
        )
        rings.forEachIndexed { idx, (r, offset, sweep) ->
            val dir = if (idx % 2 == 0) 1f else -1f
            drawArc(
                color = tint.copy(alpha = 0.20f + idx * 0.08f),
                startAngle = offset + effectiveSpin * dir,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = Offset(c.x - r, c.y - r),
                size = Size(r * 2f, r * 2f),
                style = Stroke(width = (1.8f + idx * 0.4f).dp.toPx(), cap = StrokeCap.Round)
            )
        }
    }
}

/** Lightweight celebratory confetti burst drawn on Canvas. */
@Composable
private fun ConfettiBurst(
    trigger: Boolean,
    palette: List<Color>,
    modifier: Modifier = Modifier
) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(trigger) {
        if (trigger) {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(1600, easing = FastOutSlowInEasing))
        }
    }
    val particles = remember {
        List(32) { i ->
            val angle = (i * 137.5f) * (PI / 180.0)
            val speed = 0.45f + (i % 7) * 0.12f
            val w = 5f + (i % 4) * 2.5f
            val h = 3f + (i % 3) * 2f
            ConfettiSpec(angle.toFloat(), speed, w, h, i % palette.size)
        }
    }
    if (progress.value > 0f && progress.value < 1f) {
        Canvas(modifier = modifier) {
            val p = progress.value
            val alpha = (1f - ((p - 0.55f) / 0.45f).coerceIn(0f, 1f))
            val spread = size.minDimension * 0.48f
            val c = center
            particles.forEach { spec ->
                val dist = spread * spec.speed * p
                val gravity = p * p * 54.dp.toPx()
                val x = c.x + cos(spec.angle) * dist
                val y = c.y + sin(spec.angle) * dist + gravity
                drawRoundRect(
                    color = palette[spec.colorIdx].copy(alpha = alpha),
                    topLeft = Offset(x, y),
                    size = Size(spec.w.dp.toPx(), spec.h.dp.toPx()),
                    cornerRadius = CornerRadius(1.5.dp.toPx())
                )
            }
        }
    }
}

private data class ConfettiSpec(val angle: Float, val speed: Float, val w: Float, val h: Float, val colorIdx: Int)

/** Slide 0: Cover ("Your 2026 in WavTape" + tilted drifting album collage + bold year pop). */
@Composable
internal fun CoverReplaySlide(
    snapshot: PulseReplaySnapshot,
    isCompactHeight: Boolean,
    modifier: Modifier = Modifier
) {
    val reveal = remember { Animatable(0f) }
    val yearScale = remember { Animatable(0.76f) }
    val subAlpha = remember { Animatable(0f) }
    val drift = rememberInfiniteTransition(label = "collage_drift")
    val shiftX by drift.animateFloat(
        initialValue = -18f,
        targetValue = 18f,
        animationSpec = infiniteRepeatable(tween(7000, easing = LinearEasing), RepeatMode.Reverse),
        label = "collage_shift"
    )

    LaunchedEffect(Unit) {
        reveal.animateTo(1f, tween(650, easing = FastOutSlowInEasing))
        delay(220)
        yearScale.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 260f))
        delay(180)
        subAlpha.animateTo(1f, tween(500))
    }

    val covers = remember(snapshot.collageArtworkUrls) {
        val base = snapshot.collageArtworkUrls
        if (base.isEmpty()) List(12) { "" } else List(15) { base[it % base.size] }
    }

    Box(modifier = modifier.fillMaxSize().testTag("pulse_replay_slide_cover")) {
        // Tilted drifting artwork mosaic in center background
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.Center)
                .height(if (isCompactHeight) 210.dp else 340.dp)
                .graphicsLayer {
                    rotationZ = -9f
                    scaleX = 1.18f
                    scaleY = 1.18f
                    alpha = 0.42f * reveal.value
                },
            contentAlignment = Alignment.Center
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                covers.chunked(5).take(3).forEachIndexed { rowIdx, rowUrls ->
                    val dir = if (rowIdx % 2 == 0) 1f else -1f
                    Row(
                        modifier = Modifier.graphicsLayer { translationX = shiftX * dir },
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowUrls.forEach { url ->
                            Box(
                                modifier = Modifier
                                    .size(if (isCompactHeight) 62.dp else 94.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color.White.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (url.isNotBlank()) {
                                    AsyncImage(
                                        model = rememberOptimizedImageRequest(url, targetSize = 240),
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Icon(Icons.Rounded.MusicNote, null, tint = Color.White.copy(alpha = 0.45f))
                                }
                            }
                        }
                    }
                }
            }
        }

        // Foreground typography
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 8.dp else 20.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.graphicsLayer {
                    alpha = reveal.value
                    translationY = (1f - reveal.value) * 24f
                }
            ) {
                Text(
                    text = "Your ${snapshot.year} in\nWavTape",
                    color = Color.White,
                    fontSize = if (isCompactHeight) 28.sp else 36.sp,
                    lineHeight = if (isCompactHeight) 32.sp else 42.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.6).sp
                )
            }

            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = snapshot.year.toString(),
                    color = Color.White,
                    fontSize = if (isCompactHeight) 72.sp else 104.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-3).sp,
                    modifier = Modifier
                        .scale(yearScale.value)
                        .alpha(reveal.value)
                )
            }

            Column(
                modifier = Modifier
                    .padding(bottom = if (isCompactHeight) 8.dp else 44.dp)
                    .alpha(subAlpha.value)
            ) {
                Text(
                    text = "Let's look back at what you played.",
                    color = Color.White.copy(alpha = 0.90f),
                    fontSize = if (isCompactHeight) 16.sp else 20.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "${snapshot.updatedOnLabel} • ${snapshot.nextUpdateLabel}",
                    color = Color.White.copy(alpha = 0.60f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

/** Slide 1: Total listening time with rolling animated counter, concentric arcs, and confetti burst. */
@Composable
internal fun MinutesReplaySlide(
    snapshot: PulseReplaySnapshot,
    isCompactHeight: Boolean,
    paused: Boolean,
    modifier: Modifier = Modifier
) {
    val target = snapshot.totalMinutes
    val countAnim = remember { Animatable(0f) }
    var burst by remember { mutableStateOf(false) }
    val bottomAlpha = remember { Animatable(0f) }

    LaunchedEffect(target) {
        delay(180)
        countAnim.animateTo(
            targetValue = target.toFloat(),
            animationSpec = tween(durationMillis = if (target > 50) 1200 else 850, easing = FastOutSlowInEasing)
        )
        burst = true
        bottomAlpha.animateTo(1f, tween(450))
    }

    val shownMinutes = countAnim.value.roundToInt()

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 8.dp else 20.dp)
            .testTag("pulse_replay_slide_minutes")
    ) {
        ConcentricPulseRings(
            tint = Color(0xFFA7E88B),
            paused = paused,
            modifier = Modifier
                .size(if (isCompactHeight) 220.dp else 310.dp)
                .align(Alignment.Center)
        )
        ConfettiBurst(
            trigger = burst,
            palette = listOf(Color(0xFFA7E88B), Color(0xFF7BE8FF), Color.White, Color(0xFFB39DFF)),
            modifier = Modifier
                .size(260.dp)
                .align(Alignment.Center)
        )

        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "This year you listened\nfor",
                color = Color.White,
                fontSize = if (isCompactHeight) 26.sp else 34.sp,
                lineHeight = if (isCompactHeight) 30.sp else 40.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.5).sp
            )

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.Start
            ) {
                Text(
                    text = String.format(Locale.getDefault(), "%,d", shownMinutes),
                    color = Color.White,
                    fontSize = if (isCompactHeight) 68.sp else 92.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-2).sp
                )
                Text(
                    text = if (shownMinutes == 1) "minute" else "minutes",
                    color = Color(0xFFA7E88B),
                    fontSize = if (isCompactHeight) 30.sp else 40.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.5).sp
                )
            }

            Row(
                modifier = Modifier
                    .padding(bottom = if (isCompactHeight) 8.dp else 44.dp)
                    .alpha(bottomAlpha.value),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "That's ",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = if (isCompactHeight) 18.sp else 22.sp,
                    fontWeight = FontWeight.Normal
                )
                Text(
                    text = "${snapshot.totalHours} ${if (snapshot.totalHours == 1) "hour" else "hours"}",
                    color = Color.White,
                    fontSize = if (isCompactHeight) 18.sp else 22.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = " of music.",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = if (isCompactHeight) 18.sp else 22.sp,
                    fontWeight = FontWeight.Normal
                )
            }
        }
    }
}

/** Slide 2: Biggest day + full 12-month calendar heatmap (J..D) with pulsing peak ripple + "Mostly <Track>". */
@Composable
internal fun BiggestDayReplaySlide(
    snapshot: PulseReplaySnapshot,
    peakDay: PulseReplayPeakDay,
    isCompactHeight: Boolean,
    modifier: Modifier = Modifier
) {
    val dateAnim = remember { Animatable(0f) }
    val gridAnim = remember { Animatable(0f) }
    val footerAnim = remember { Animatable(0f) }
    val infinite = rememberInfiniteTransition(label = "peak_ripple")
    val ripple by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1700, easing = FastOutSlowInEasing)),
        label = "peak_ripple_radius"
    )

    LaunchedEffect(Unit) {
        gridAnim.animateTo(1f, tween(550, easing = FastOutSlowInEasing))
        dateAnim.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 240f))
        delay(200)
        footerAnim.animateTo(1f, tween(450))
    }

    val peakDate = remember(peakDay.dateIso) { runCatching { LocalDate.parse(peakDay.dateIso) }.getOrNull() }
    val peakMonthIdx = (peakDate?.monthValue ?: 1) - 1
    val peakDayIdx = (peakDate?.dayOfMonth ?: 1) - 1
    val maxDayMs = remember(snapshot.dailyMillis) { (snapshot.dailyMillis.values.maxOrNull() ?: 1L).coerceAtLeast(1L) }
    val dayMinutes = (peakDay.listenedMs / 60_000.0).roundToInt().coerceAtLeast(1)
    val monthLetters = listOf("J", "F", "M", "A", "M", "J", "J", "A", "S", "O", "N", "D")

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 6.dp else 18.dp)
            .testTag("pulse_replay_slide_biggest_day"),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column {
            Text(
                text = "Your biggest day was",
                color = Color.White,
                fontSize = if (isCompactHeight) 24.sp else 30.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.4).sp
            )
            Spacer(Modifier.height(if (isCompactHeight) 4.dp else 12.dp))
            Column(
                modifier = Modifier.graphicsLayer {
                    alpha = dateAnim.value
                    translationY = (1f - dateAnim.value) * 20f
                }
            ) {
                Text(
                    text = peakDay.dayOfMonth.toString(),
                    color = Color(0xFFC9AEFF),
                    fontSize = if (isCompactHeight) 40.sp else 56.sp,
                    lineHeight = if (isCompactHeight) 42.sp else 58.sp,
                    fontWeight = FontWeight.Black
                )
                Text(
                    text = peakDay.monthName,
                    color = Color(0xFFC9AEFF),
                    fontSize = if (isCompactHeight) 32.sp else 44.sp,
                    lineHeight = if (isCompactHeight) 34.sp else 48.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.5).sp
                )
            }
        }

        // Full 12-month heatmap grid (J..D rows x 31 day cells)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isCompactHeight) 118.dp else 186.dp)
                .alpha(gridAnim.value),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.fillMaxHeight().width(16.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                monthLetters.forEach { letter ->
                    Text(
                        text = letter,
                        color = Color.White.copy(alpha = 0.50f),
                        fontSize = if (isCompactHeight) 8.sp else 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Canvas(modifier = Modifier.weight(1f).fillMaxHeight()) {
                val rows = 12
                val cols = 31
                val cellGapX = 3.dp.toPx()
                val cellGapY = 3.dp.toPx()
                val cellW = ((size.width - cellGapX * (cols - 1)) / cols).coerceAtLeast(2f)
                val cellH = ((size.height - cellGapY * (rows - 1)) / rows).coerceAtLeast(2f)
                val cellSize = minOf(cellW, cellH)
                val stepX = (size.width - cellSize) / (cols - 1).coerceAtLeast(1)
                val stepY = (size.height - cellSize) / (rows - 1).coerceAtLeast(1)
                val corner = CornerRadius(cellSize * 0.25f)

                var peakCenter = Offset.Zero
                for (m in 0 until rows) {
                    val daysInMonth = runCatching { YearMonth.of(snapshot.year, m + 1).lengthOfMonth() }.getOrDefault(31)
                    for (d in 0 until daysInMonth) {
                        val key = String.format(Locale.ROOT, "%04d-%02d-%02d", snapshot.year, m + 1, d + 1)
                        val ms = snapshot.dailyMillis[key] ?: 0L
                        val x = d * stepX
                        val y = m * stepY
                        val isPeak = m == peakMonthIdx && d == peakDayIdx
                        val cellColor = when {
                            isPeak -> Color.White
                            ms > 0L -> {
                                val intensity = (ms.toFloat() / maxDayMs.toFloat()).coerceIn(0.28f, 0.92f)
                                Color(0xFFC9AEFF).copy(alpha = intensity)
                            }
                            else -> Color.White.copy(alpha = 0.14f)
                        }
                        drawRoundRect(
                            color = cellColor,
                            topLeft = Offset(x, y),
                            size = Size(cellSize, cellSize),
                            cornerRadius = corner
                        )
                        if (isPeak) {
                            peakCenter = Offset(x + cellSize / 2f, y + cellSize / 2f)
                        }
                    }
                }
                if (peakCenter != Offset.Zero) {
                    val r1 = cellSize * 0.9f + ripple * 42.dp.toPx()
                    val r2 = cellSize * 0.9f + ((ripple + 0.45f) % 1f) * 42.dp.toPx()
                    drawCircle(
                        color = Color.White.copy(alpha = (1f - ripple) * 0.45f),
                        radius = r1,
                        center = peakCenter,
                        style = Stroke(width = 1.4.dp.toPx())
                    )
                    drawCircle(
                        color = Color(0xFFC9AEFF).copy(alpha = (1f - ((ripple + 0.45f) % 1f)) * 0.35f),
                        radius = r2,
                        center = peakCenter,
                        style = Stroke(width = 1.2.dp.toPx())
                    )
                }
            }
        }

        // Bottom callout: "X minutes of music in one day" + cover + "Mostly <Song>"
        Column(
            modifier = Modifier
                .padding(bottom = if (isCompactHeight) 6.dp else 44.dp)
                .alpha(footerAnim.value),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "$dayMinutes ${if (dayMinutes == 1) "minute" else "minutes"} of music in one day",
                color = Color.White,
                fontSize = if (isCompactHeight) 16.sp else 19.sp,
                fontWeight = FontWeight.Bold
            )
            if (peakDay.topTrackTitle.isNotBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    ReplayArtworkThumb(
                        url = peakDay.topTrackCoverUrl,
                        size = 44.dp,
                        circular = false
                    )
                    Text(
                        text = "Mostly ${peakDay.topTrackTitle}",
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = if (isCompactHeight) 15.sp else 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/** Slide 3: Peak listening hour with 24-hour animated radial sunburst dial & persona callout. */
@Composable
internal fun PeakHourReplaySlide(
    peakHour: PulseReplayPeakHour,
    isCompactHeight: Boolean,
    modifier: Modifier = Modifier
) {
    val sweep = remember { Animatable(0f) }
    val labelAlpha = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        sweep.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
        labelAlpha.animateTo(1f, tween(450))
    }

    val cyan = Color(0xFF7BF2E8)

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 6.dp else 20.dp)
            .testTag("pulse_replay_slide_peak_hour"),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "You came alive\naround",
            color = Color.White,
            fontSize = if (isCompactHeight) 26.sp else 34.sp,
            lineHeight = if (isCompactHeight) 30.sp else 40.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.size(if (isCompactHeight) 180.dp else 260.dp)) {
                val c = center
                val innerR = size.minDimension * 0.24f
                val baseTick = size.minDimension * 0.08f
                val maxExtra = size.minDimension * 0.16f
                val visibleTicks = (sweep.value * 24f).coerceIn(0f, 24f)

                for (h in 0 until 24) {
                    val tickAppear = (visibleTicks - h).coerceIn(0f, 1f)
                    if (tickAppear <= 0f) continue
                    // 0h at top (-90 deg), clockwise
                    val angleRad = ((h * 15f) - 90f) * (PI / 180.0)
                    val weight = peakHour.hourlyWeights.getOrElse(h) { 0f }
                    val isPeak = h == peakHour.hour24
                    val length = if (isPeak) {
                        size.minDimension * 0.26f * tickAppear
                    } else {
                        (baseTick + weight * maxExtra) * tickAppear
                    }
                    val start = Offset(
                        x = c.x + cos(angleRad).toFloat() * innerR,
                        y = c.y + sin(angleRad).toFloat() * innerR
                    )
                    val end = Offset(
                        x = c.x + cos(angleRad).toFloat() * (innerR + length),
                        y = c.y + sin(angleRad).toFloat() * (innerR + length)
                    )
                    if (isPeak) {
                        drawLine(
                            color = cyan.copy(alpha = 0.35f),
                            start = start,
                            end = end,
                            strokeWidth = 10.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                    drawLine(
                        color = if (isPeak) cyan else Color.White.copy(alpha = 0.28f + weight * 0.45f),
                        start = start,
                        end = end,
                        strokeWidth = (if (isPeak) 4.5f else 2.6f).dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }
            Text(
                text = peakHour.displayLabel,
                color = Color.White,
                fontSize = if (isCompactHeight) 28.sp else 36.sp,
                fontWeight = FontWeight.Black,
                modifier = Modifier.alpha(sweep.value.coerceIn(0f, 1f))
            )
        }

        Column(
            modifier = Modifier
                .padding(bottom = if (isCompactHeight) 6.dp else 44.dp)
                .alpha(labelAlpha.value),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = peakHour.title,
                color = cyan,
                fontSize = if (isCompactHeight) 28.sp else 38.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-0.5).sp
            )
            Text(
                text = peakHour.subtitle,
                color = Color.White.copy(alpha = 0.88f),
                fontSize = if (isCompactHeight) 15.sp else 19.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

/** Slide 4: Top 5 Genres with staggered horizontal slide-in & bold typographic hierarchy. */
@Composable
internal fun TopGenresReplaySlide(
    genres: List<String>,
    isCompactHeight: Boolean,
    modifier: Modifier = Modifier
) {
    val mint = Color(0xFF92EDB9)
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 8.dp else 20.dp)
            .testTag("pulse_replay_slide_genres"),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "Your sound this year",
            color = Color.White,
            fontSize = if (isCompactHeight) 26.sp else 32.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp
        )

        Column(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 6.dp else 12.dp, Alignment.CenterVertically)
        ) {
            genres.take(5).forEachIndexed { idx, genre ->
                val anim = remember(genre) { Animatable(0f) }
                LaunchedEffect(genre) {
                    delay(140L + idx * 160L)
                    anim.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 240f))
                }
                val isFirst = idx == 0
                val sizeSp = when (idx) {
                    0 -> if (isCompactHeight) 34.sp else 48.sp
                    1 -> if (isCompactHeight) 28.sp else 40.sp
                    2 -> if (isCompactHeight) 25.sp else 35.sp
                    else -> if (isCompactHeight) 23.sp else 32.sp
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            alpha = anim.value
                            translationX = (1f - anim.value) * 90f
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "${idx + 1}",
                        color = mint,
                        fontSize = if (isCompactHeight) 16.sp else 20.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.width(20.dp)
                    )
                    Text(
                        text = genre,
                        color = if (isFirst) mint else Color.White,
                        fontSize = sizeSp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-0.8).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Spacer(Modifier.height(if (isCompactHeight) 4.dp else 36.dp))
    }
}

/** Slide 5: Top Artist Reveal with rapid #5 -> #2 countdown flashes, circular avatar pop, rings, & confetti! */
@Composable
internal fun TopArtistRevealSlide(
    artists: List<PulseReplayArtist>,
    isCompactHeight: Boolean,
    paused: Boolean,
    modifier: Modifier = Modifier
) {
    val winner = artists.firstOrNull() ?: return
    val countdownList = remember(artists) {
        artists.drop(1).reversed().mapIndexed { i, artist ->
            val rank = artists.size - i
            rank to artist.name
        }
    }
    var countdownIndex by remember { mutableIntStateOf(if (countdownList.isNotEmpty()) 0 else -1) }
    var revealed by remember { mutableStateOf(countdownList.isEmpty()) }
    val avatarScale = remember { Animatable(0.65f) }
    val textAlpha = remember { Animatable(0f) }

    LaunchedEffect(winner.name) {
        if (countdownList.isNotEmpty()) {
            for (i in countdownList.indices) {
                countdownIndex = i
                delay(340)
            }
        }
        countdownIndex = -1
        revealed = true
        avatarScale.animateTo(1f, spring(dampingRatio = 0.58f, stiffness = 240f))
        textAlpha.animateTo(1f, tween(450))
    }

    val minutes = (winner.listenedMs / 60_000.0).roundToInt().coerceAtLeast(1)

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 8.dp else 20.dp)
            .testTag("pulse_replay_slide_top_artist")
    ) {
        if (revealed) {
            ConcentricPulseRings(
                tint = Color(0xFF9DF0B8),
                paused = paused,
                modifier = Modifier.size(if (isCompactHeight) 220.dp else 320.dp).align(Alignment.Center)
            )
            ConfettiBurst(
                trigger = revealed,
                palette = listOf(Color(0xFF9DF0B8), Color.White, Color(0xFF6EF0FF)),
                modifier = Modifier.size(280.dp).align(Alignment.Center)
            )
        }

        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Your top artist this\nyear was...",
                color = Color.White,
                fontSize = if (isCompactHeight) 26.sp else 34.sp,
                lineHeight = if (isCompactHeight) 30.sp else 40.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.5).sp
            )

            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                if (!revealed && countdownIndex in countdownList.indices) {
                    val (rank, name) = countdownList[countdownIndex]
                    Text(
                        text = "#$rank $name",
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = if (isCompactHeight) 24.sp else 30.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                } else if (revealed) {
                    ReplayArtworkThumb(
                        url = winner.imageUrl,
                        size = if (isCompactHeight) 142.dp else 212.dp,
                        circular = true,
                        modifier = Modifier
                            .scale(avatarScale.value)
                            .border(2.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .padding(bottom = if (isCompactHeight) 6.dp else 44.dp)
                    .alpha(textAlpha.value),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = winner.name,
                    color = Color.White,
                    fontSize = if (isCompactHeight) 30.sp else 40.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.8).sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "$minutes ${if (minutes == 1) "minute" else "minutes"} together • ${winner.plays} ${if (winner.plays == 1L) "play" else "plays"}",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = if (isCompactHeight) 15.sp else 18.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

/** Slide 6: Top 5 Artists ranked list with circular portraits and staggered slide-in. */
@Composable
internal fun TopArtistsListSlide(
    artists: List<PulseReplayArtist>,
    isCompactHeight: Boolean,
    modifier: Modifier = Modifier
) {
    val rankAccent = Color(0xFF9FB8FF)
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 8.dp else 20.dp)
            .testTag("pulse_replay_slide_top_artists"),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "Your top artists",
            color = Color.White,
            fontSize = if (isCompactHeight) 26.sp else 32.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp
        )

        Column(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 8.dp else 16.dp, Alignment.CenterVertically)
        ) {
            artists.take(5).forEachIndexed { idx, artist ->
                val anim = remember(artist.name) { Animatable(0f) }
                LaunchedEffect(artist.name) {
                    delay(120L + idx * 140L)
                    anim.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 250f))
                }
                val isFirst = idx == 0
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            alpha = anim.value
                            translationX = (1f - anim.value) * 70f
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "${idx + 1}",
                        color = if (isFirst) rankAccent else Color.White.copy(alpha = 0.78f),
                        fontSize = if (isFirst) (if (isCompactHeight) 28.sp else 36.sp) else (if (isCompactHeight) 18.sp else 22.sp),
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.width(28.dp),
                        textAlign = TextAlign.Center
                    )
                    ReplayArtworkThumb(
                        url = artist.imageUrl,
                        size = when {
                            isFirst && isCompactHeight -> 48.dp
                            isFirst -> 68.dp
                            isCompactHeight -> 38.dp
                            else -> 52.dp
                        },
                        circular = true,
                        modifier = if (isFirst) Modifier.border(2.dp, rankAccent.copy(alpha = 0.65f), CircleShape) else Modifier
                    )
                    Text(
                        text = artist.name,
                        color = Color.White,
                        fontSize = if (isFirst) (if (isCompactHeight) 20.sp else 25.sp) else (if (isCompactHeight) 16.sp else 20.sp),
                        fontWeight = if (isFirst) FontWeight.ExtraBold else FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        Spacer(Modifier.height(if (isCompactHeight) 4.dp else 36.dp))
    }
}

/** Slide 7: Song of the year mystery "?" card wobble -> 3D flip reveal! */
@Composable
internal fun TopSongRevealSlide(
    song: PulseReplayTrack,
    isCompactHeight: Boolean,
    paused: Boolean,
    modifier: Modifier = Modifier
) {
    var revealed by remember { mutableStateOf(false) }
    val wobble = remember { Animatable(0f) }
    val flip = remember { Animatable(0f) }
    val textAlpha = remember { Animatable(0f) }

    LaunchedEffect(song.trackId) {
        wobble.animateTo(-6f, tween(220))
        wobble.animateTo(6f, tween(260))
        wobble.animateTo(-4f, tween(220))
        wobble.animateTo(0f, tween(180))
        flip.animateTo(90f, tween(240, easing = FastOutLinearInEasing))
        revealed = true
        flip.snapTo(-90f)
        flip.animateTo(0f, spring(dampingRatio = 0.68f, stiffness = 240f))
        textAlpha.animateTo(1f, tween(450))
    }

    val cardSize = if (isCompactHeight) 144.dp else 212.dp

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 8.dp else 20.dp)
            .testTag("pulse_replay_slide_top_song")
    ) {
        if (revealed) {
            ConcentricPulseRings(
                tint = Color(0xFFFF8EC6),
                paused = paused,
                modifier = Modifier.size(if (isCompactHeight) 220.dp else 320.dp).align(Alignment.Center)
            )
            ConfettiBurst(
                trigger = revealed,
                palette = listOf(Color(0xFFFF8EC6), Color.White, Color(0xFFFFC178)),
                modifier = Modifier.size(280.dp).align(Alignment.Center)
            )
        }

        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "And your song of the\nyear...",
                color = Color.White,
                fontSize = if (isCompactHeight) 26.sp else 34.sp,
                lineHeight = if (isCompactHeight) 30.sp else 40.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.5).sp
            )

            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(cardSize)
                        .graphicsLayer {
                            rotationZ = wobble.value
                            rotationY = flip.value
                            cameraDistance = 14f * density
                        }
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color.White.copy(alpha = 0.14f))
                        .border(1.5.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(24.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (!revealed) {
                        Text(
                            text = "?",
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = if (isCompactHeight) 64.sp else 86.sp,
                            fontWeight = FontWeight.Black
                        )
                    } else {
                        ReplayArtworkThumb(
                            url = song.coverUrl,
                            size = cardSize,
                            circular = false
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .padding(bottom = if (isCompactHeight) 6.dp else 44.dp)
                    .alpha(textAlpha.value),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = song.title,
                    color = Color.White,
                    fontSize = if (isCompactHeight) 28.sp else 36.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.6).sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = song.artist,
                    color = Color(0xFFFFA5D4),
                    fontSize = if (isCompactHeight) 16.sp else 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Played ${song.plays} ${if (song.plays == 1L) "time" else "times"}",
                    color = Color.White.copy(alpha = 0.80f),
                    fontSize = if (isCompactHeight) 14.sp else 16.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

/** Slide 8: Rest of your top songs (#2 to #5) with album covers and staggered slide-in. */
@Composable
internal fun RestOfTopSongsSlide(
    songs: List<PulseReplayTrack>,
    isCompactHeight: Boolean,
    modifier: Modifier = Modifier
) {
    val rest = songs.drop(1).take(4)
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 8.dp else 20.dp)
            .testTag("pulse_replay_slide_rest_songs"),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "The rest of your top\nsongs",
            color = Color.White,
            fontSize = if (isCompactHeight) 26.sp else 32.sp,
            lineHeight = if (isCompactHeight) 30.sp else 38.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp
        )

        Column(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 8.dp else 18.dp, Alignment.CenterVertically)
        ) {
            rest.forEachIndexed { i, song ->
                val rank = i + 2
                val anim = remember(song.trackId) { Animatable(0f) }
                LaunchedEffect(song.trackId) {
                    delay(120L + i * 150L)
                    anim.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 250f))
                }
                val isLead = i == 0
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            alpha = anim.value
                            translationX = (1f - anim.value) * 70f
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "$rank",
                        color = if (isLead) Color(0xFFFFA5D4) else Color.White.copy(alpha = 0.78f),
                        fontSize = if (isLead) (if (isCompactHeight) 24.sp else 30.sp) else (if (isCompactHeight) 18.sp else 22.sp),
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.width(24.dp),
                        textAlign = TextAlign.Center
                    )
                    ReplayArtworkThumb(
                        url = song.coverUrl,
                        size = when {
                            isLead && isCompactHeight -> 48.dp
                            isLead -> 66.dp
                            isCompactHeight -> 40.dp
                            else -> 54.dp
                        },
                        circular = false
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = song.title,
                            color = Color.White,
                            fontSize = if (isLead) (if (isCompactHeight) 17.sp else 21.sp) else (if (isCompactHeight) 15.sp else 18.sp),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = song.artist,
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = if (isCompactHeight) 12.sp else 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(if (isCompactHeight) 4.dp else 36.dp))
    }
}

/** Slide 9: Albums you lived in (#1 to #5). */
@Composable
internal fun TopAlbumsSlide(
    albums: List<PulseReplayAlbum>,
    isCompactHeight: Boolean,
    modifier: Modifier = Modifier
) {
    val mint = Color(0xFF7FF0C8)
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 8.dp else 20.dp)
            .testTag("pulse_replay_slide_albums"),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "Albums you lived in",
            color = Color.White,
            fontSize = if (isCompactHeight) 26.sp else 32.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp
        )

        Column(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 7.dp else 16.dp, Alignment.CenterVertically)
        ) {
            albums.take(5).forEachIndexed { idx, album ->
                val anim = remember(album.title) { Animatable(0f) }
                LaunchedEffect(album.title) {
                    delay(120L + idx * 140L)
                    anim.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 250f))
                }
                val isFirst = idx == 0
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            alpha = anim.value
                            translationX = (1f - anim.value) * 70f
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "${idx + 1}",
                        color = if (isFirst) mint else Color.White.copy(alpha = 0.78f),
                        fontSize = if (isFirst) (if (isCompactHeight) 26.sp else 32.sp) else (if (isCompactHeight) 18.sp else 22.sp),
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.width(24.dp),
                        textAlign = TextAlign.Center
                    )
                    ReplayArtworkThumb(
                        url = album.coverUrl,
                        size = when {
                            isFirst && isCompactHeight -> 48.dp
                            isFirst -> 66.dp
                            isCompactHeight -> 38.dp
                            else -> 52.dp
                        },
                        circular = false
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = album.title,
                            color = Color.White,
                            fontSize = if (isFirst) (if (isCompactHeight) 18.sp else 22.sp) else (if (isCompactHeight) 15.sp else 18.sp),
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = album.artist,
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = if (isCompactHeight) 12.sp else 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(if (isCompactHeight) 4.dp else 36.dp))
    }
}

/** Slide 10: Discovery counters ("This year you explored" -> X songs, Y artists, Z albums). */
@Composable
internal fun ExploredCountsSlide(
    snapshot: PulseReplaySnapshot,
    isCompactHeight: Boolean,
    modifier: Modifier = Modifier
) {
    val songsAnim = remember { Animatable(0f) }
    val artistsAnim = remember { Animatable(0f) }
    val albumsAnim = remember { Animatable(0f) }
    var showArtists by remember { mutableStateOf(false) }
    var showAlbums by remember { mutableStateOf(false) }

    LaunchedEffect(snapshot.distinctSongs, snapshot.distinctArtists, snapshot.distinctAlbums) {
        delay(160)
        songsAnim.animateTo(snapshot.distinctSongs.toFloat(), tween(650, easing = FastOutSlowInEasing))
        showArtists = true
        artistsAnim.animateTo(snapshot.distinctArtists.toFloat(), tween(650, easing = FastOutSlowInEasing))
        showAlbums = true
        albumsAnim.animateTo(snapshot.distinctAlbums.toFloat(), tween(650, easing = FastOutSlowInEasing))
    }

    val mint = Color(0xFF92EDB9)
    val numSize = if (isCompactHeight) 48.sp else 68.sp
    val labelSize = if (isCompactHeight) 22.sp else 28.sp

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 8.dp else 20.dp)
            .testTag("pulse_replay_slide_explored"),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "This year you\nexplored",
            color = Color.White,
            fontSize = if (isCompactHeight) 26.sp else 34.sp,
            lineHeight = if (isCompactHeight) 30.sp else 40.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp
        )

        Column(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 10.dp else 24.dp, Alignment.CenterVertically)
        ) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    text = String.format(Locale.getDefault(), "%,d", songsAnim.value.roundToInt()),
                    color = mint,
                    fontSize = numSize,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-1.5).sp
                )
                Text(
                    text = if (snapshot.distinctSongs == 1) "song" else "songs",
                    color = Color.White,
                    fontSize = labelSize,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = if (isCompactHeight) 6.dp else 10.dp)
                )
            }
            if (showArtists) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(
                        text = String.format(Locale.getDefault(), "%,d", artistsAnim.value.roundToInt()),
                        color = Color.White,
                        fontSize = numSize,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-1.5).sp
                    )
                    Text(
                        text = if (snapshot.distinctArtists == 1) "artist" else "artists",
                        color = Color.White,
                        fontSize = labelSize,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(bottom = if (isCompactHeight) 6.dp else 10.dp)
                    )
                }
            }
            if (showAlbums) {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(
                        text = String.format(Locale.getDefault(), "%,d", albumsAnim.value.roundToInt()),
                        color = Color.White,
                        fontSize = numSize,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-1.5).sp
                    )
                    Text(
                        text = if (snapshot.distinctAlbums == 1) "album" else "albums",
                        color = Color.White,
                        fontSize = labelSize,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(bottom = if (isCompactHeight) 6.dp else 10.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(if (isCompactHeight) 4.dp else 36.dp))
    }
}

/** Slide 11: Final Summary Card ("Your 2026" + circular avatar + Top Artists | Top Songs + Minutes & Top Genre). */
@Composable
internal fun SummaryReplaySlide(
    snapshot: PulseReplaySnapshot,
    isCompactHeight: Boolean,
    modifier: Modifier = Modifier
) {
    val headerAnim = remember { Animatable(0f) }
    val listsAnim = remember { Animatable(0f) }
    val footerAnim = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        headerAnim.animateTo(1f, tween(500, easing = FastOutSlowInEasing))
        listsAnim.animateTo(1f, tween(550, easing = FastOutSlowInEasing))
        footerAnim.animateTo(1f, tween(450, easing = FastOutSlowInEasing))
    }

    val topArtistPhoto = snapshot.topArtists.firstOrNull()?.imageUrl
        ?.takeIf { it.isNotBlank() }
        ?: snapshot.topSongs.firstOrNull()?.coverUrl.orEmpty()
    val cyan = Color(0xFF78E8FF)

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 6.dp else 18.dp)
            .testTag("pulse_replay_slide_summary"),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Top hero: circular top artist avatar + "Your 2026"
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    alpha = headerAnim.value
                    translationY = (1f - headerAnim.value) * 18f
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            ReplayArtworkThumb(
                url = topArtistPhoto,
                size = if (isCompactHeight) 74.dp else 112.dp,
                circular = true,
                modifier = Modifier.border(2.dp, cyan.copy(alpha = 0.55f), CircleShape)
            )
            Column {
                Text(
                    text = "Your",
                    color = Color.White,
                    fontSize = if (isCompactHeight) 30.sp else 42.sp,
                    lineHeight = if (isCompactHeight) 32.sp else 44.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-1).sp
                )
                Text(
                    text = snapshot.year.toString(),
                    color = cyan,
                    fontSize = if (isCompactHeight) 34.sp else 48.sp,
                    lineHeight = if (isCompactHeight) 36.sp else 50.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-1.5).sp
                )
            }
        }

        // Two-column Top Artists | Top Songs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(listsAnim.value),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.Top
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 5.dp else 10.dp)
            ) {
                Text(
                    text = "Top artists",
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                snapshot.topArtists.take(5).forEachIndexed { idx, artist ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${idx + 1}", color = cyan, fontSize = if (isCompactHeight) 13.sp else 16.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = artist.name,
                            color = Color.White,
                            fontSize = if (isCompactHeight) 14.sp else 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(if (isCompactHeight) 5.dp else 10.dp)
            ) {
                Text(
                    text = "Top songs",
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                snapshot.topSongs.take(5).forEachIndexed { idx, song ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${idx + 1}", color = cyan, fontSize = if (isCompactHeight) 13.sp else 16.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = song.title,
                            color = Color.White,
                            fontSize = if (isCompactHeight) 14.sp else 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Bottom metrics: Minutes listened | Top genre
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = if (isCompactHeight) 8.dp else 48.dp)
                .alpha(footerAnim.value),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Minutes listened",
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = String.format(Locale.getDefault(), "%,d", snapshot.totalMinutes),
                    color = Color.White,
                    fontSize = if (isCompactHeight) 28.sp else 36.sp,
                    fontWeight = FontWeight.Black
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Top genre",
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = snapshot.topGenres.firstOrNull() ?: "Eclectic",
                    color = cyan,
                    fontSize = if (isCompactHeight) 24.sp else 32.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ReplayArtworkThumb(
    url: String,
    size: Dp,
    circular: Boolean,
    modifier: Modifier = Modifier
) {
    val shape = if (circular) CircleShape else RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(Color.White.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (circular) Icons.Rounded.Person else Icons.Rounded.Album,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.55f),
            modifier = Modifier.size(size * 0.45f)
        )
        if (url.isNotBlank()) {
            AsyncImage(
                model = rememberOptimizedImageRequest(url, targetSize = 360),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
