package com.example.ui.screens

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.ui.BiasAlignment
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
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
import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogArtist
import com.example.ui.util.LocalArtworkRequestsActive
import com.example.ui.util.loadListeningArtwork
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.example.assistant.PulseReplayAlbum
import com.example.assistant.PulseReplayArtist
import com.example.assistant.PulseReplayPeakDay
import com.example.assistant.PulseReplayPeakHour
import com.example.assistant.PulseReplaySnapshot
import com.example.assistant.PulseReplayTrack
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.format.TextStyle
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

private val ReplayVisualAlignment = BiasAlignment(horizontalBias = 0f, verticalBias = -.24f)

// A null height selects the original portrait layout or the narrow-window fallback.
internal val LocalReplayLandscapeHeight = staticCompositionLocalOf<Dp?> { null }

@Composable
private fun ReplayColumns(
    first: @Composable () -> Unit,
    second: @Composable () -> Unit,
    firstWeight: Float = 1f,
    secondWeight: Float = 1f
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(firstWeight), verticalArrangement = Arrangement.spacedBy(12.dp)) { first() }
        Column(Modifier.weight(secondWeight), horizontalAlignment = Alignment.CenterHorizontally) { second() }
    }
}


@Composable
private fun ReplayRankedLayout(
    modifier: Modifier,
    compact: Boolean,
    heading: @Composable () -> Unit,
    body: @Composable (Modifier) -> Unit
) {
    val layout = modifier.padding(horizontal = 24.dp, vertical = if (compact) 8.dp else 20.dp)
    if (LocalReplayLandscapeHeight.current != null) {
        Box(layout.fillMaxWidth(), contentAlignment = Alignment.Center) {
            ReplayColumns(heading, { body(Modifier) }, firstWeight = .85f, secondWeight = 1.15f)
        }
    } else {
        Column(modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = if (compact) 8.dp else 20.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 26.dp)) {
            heading()
            body(Modifier.weight(1f, fill = false))
        }
    }
}

internal fun pulseReplayGradientFor(slide: PulseReplaySlide?, palette: PulsePalette): List<Color> =
    palette.storyColors(
        when (slide) {
            null, PulseReplaySlide.COVER -> .14f
            PulseReplaySlide.MINUTES, PulseReplaySlide.TOP_GENRES -> .74f
            PulseReplaySlide.BIGGEST_DAY, PulseReplaySlide.TOP_ARTISTS -> .06f
            PulseReplaySlide.PEAK_HOUR, PulseReplaySlide.TOP_ALBUMS -> .89f
            PulseReplaySlide.TOP_ARTIST_REVEAL, PulseReplaySlide.EXPLORED -> .59f
            PulseReplaySlide.TOP_SONG_REVEAL -> .35f
            PulseReplaySlide.REST_OF_TOP_SONGS -> .45f
            PulseReplaySlide.SUMMARY -> .22f
        }
    )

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

/** Slide 0: Cover with a drifting artwork collage and the active month. */
@Composable
internal fun CoverReplaySlide(
    snapshot: PulseReplaySnapshot,
    isCompactHeight: Boolean,
    modifier: Modifier = Modifier
) {
    val reveal = remember { Animatable(0f) }
    val monthScale = remember { Animatable(0.76f) }
    val subAlpha = remember { Animatable(0f) }
    val drift = rememberInfiniteTransition(label = "collage_drift")
    val shiftX by drift.animateFloat(
        initialValue = -18f,
        targetValue = 18f,
        animationSpec = infiniteRepeatable(tween(7000, easing = LinearEasing), RepeatMode.Reverse),
        label = "collage_shift"
    )

    val beat = LocalReplayBeat.current
    LaunchedEffect(Unit) {
        reveal.animateTo(1f, tween(650, easing = FastOutSlowInEasing))
        delay(220)
        beat(true)
        monthScale.animateTo(1f, spring(dampingRatio = 0.62f, stiffness = 260f))
        delay(180)
        beat(false)
        subAlpha.animateTo(1f, tween(500))
    }

    val covers = remember(snapshot) { replayCollageRequests(snapshot) }
    val prepared = LocalPreparedReplayArtwork.current
    val preparedReady = LocalPreparedReplayArtworkReady.current
    val inFlight = LocalPreparedReplayArtworkInFlight.current
    val savePrepared = LocalPreparedReplayArtworkSaver.current
    val session = LocalReplayArtworkSession.current
    val context = LocalContext.current
    val artworkActive = LocalArtworkRequestsActive.current
    val visibleArtwork = LocalReplayArtworkVisible.current
    val collage = remember(covers, context) { mutableStateMapOf<ReplayArtworkKey, ImageBitmap>() }
    covers.forEach { (url, track) ->
        val itemKey = replayArtworkKey(url, track, null)
        val hasBitmap = prepared?.lookupReplayArtwork(url, track, null) != null || collage[itemKey] != null
        val waitingOnPrep = when {
            session != null -> false
            inFlight != null -> inFlight.isReplayArtworkInFlight(url, track, null)
            prepared != null -> !preparedReady
            else -> false
        }
        key(itemKey) {
            LaunchedEffect(context, artworkActive, visibleArtwork, hasBitmap, waitingOnPrep) {
                if (!artworkActive || hasBitmap || waitingOnPrep || (session != null && !visibleArtwork)) return@LaunchedEffect
                val bitmap = if (session != null) {
                    session.load(context, url, 240, track)
                } else {
                    loadListeningArtwork(context, url, 240, track)?.asImageBitmap()
                }
                if (bitmap != null) {
                    collage[itemKey] = bitmap
                    savePrepared?.invoke(itemKey, bitmap)
                }
            }
        }
    }
    val images = covers.mapNotNull { (url, track) ->
        prepared?.lookupReplayArtwork(url, track, null) ?: collage[replayArtworkKey(url, track, null)]
    }
    val tiles = if (images.isEmpty()) List(if (covers.isEmpty()) 12 else 15) { null }
        else List(15) { images[it % images.size] }

    val landscapeHeight = LocalReplayLandscapeHeight.current
    val heading: @Composable () -> Unit = {
        Column(
            modifier = Modifier.graphicsLayer {
                alpha = reveal.value
                translationY = (1f - reveal.value) * 24f
            }
        ) {
            Text(
                text = "Your month in\nWavTape",
                color = Color.White,
                fontSize = if (isCompactHeight) 28.sp else 36.sp,
                lineHeight = if (isCompactHeight) 32.sp else 42.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.6).sp
            )
        }
    }
    val highlight: @Composable () -> Unit = {
        Text(
            text = snapshot.monthLabel,
            color = Color.White,
            fontSize = if (isCompactHeight) 42.sp else 58.sp,
            lineHeight = if (isCompactHeight) 46.sp else 62.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = (-3).sp,
            modifier = Modifier
                .scale(monthScale.value)
                .alpha(reveal.value)
        )
    }
    val footer: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .padding(bottom = if (isCompactHeight) 8.dp else 24.dp)
                .alpha(subAlpha.value)
        ) {
            Text(
                text = "Let's look back at what you played.",
                color = Color.White.copy(alpha = 0.90f),
                fontSize = if (isCompactHeight) 16.sp else 20.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }

    Box(modifier = modifier.fillMaxSize().testTag("pulse_replay_slide_cover")) {
        // Tilted drifting artwork mosaic in center background
        Box(
            modifier = Modifier
                .fillMaxWidth(if (landscapeHeight == null) 1f else .52f)
                .align(if (landscapeHeight == null) ReplayVisualAlignment else Alignment.CenterEnd)
                .height(landscapeHeight?.coerceIn(130.dp, 340.dp) ?: if (isCompactHeight) 210.dp else 340.dp)
                .graphicsLayer {
                    rotationZ = -9f
                    scaleX = 1.18f
                    scaleY = 1.18f
                    alpha = 0.42f * reveal.value
                },
            contentAlignment = Alignment.Center
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                tiles.chunked(5).forEachIndexed { rowIdx, rowArtwork ->
                    val dir = if (rowIdx % 2 == 0) 1f else -1f
                    Row(
                        modifier = Modifier.graphicsLayer { translationX = shiftX * dir },
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowArtwork.forEach { cover ->
                            Box(
                                modifier = Modifier
                                    .size(if (isCompactHeight) 62.dp else 94.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color.White.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.MusicNote, null, tint = Color.White.copy(alpha = 0.45f))
                                ReplayLoadedArtwork(cover)
                            }
                        }
                    }
                }
            }
        }

        if (landscapeHeight != null) {
            Box(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center) {
                ReplayColumns(first = { heading(); footer() }, second = { highlight() })
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 8.dp else 20.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                heading()
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = ReplayVisualAlignment) {
                    highlight()
                }
                footer()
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
    val palette = currentReplayPalette()
    val target = snapshot.totalMinutes
    val countAnim = remember { Animatable(0f) }
    var burst by remember { mutableStateOf(false) }
    val bottomAlpha = remember { Animatable(0f) }

    val beat = LocalReplayBeat.current
    LaunchedEffect(target) {
        delay(180)
        beat(false)
        countAnim.animateTo(
            targetValue = target.toFloat(),
            animationSpec = tween(durationMillis = if (target > 50) 1200 else 850, easing = FastOutSlowInEasing)
        )
        beat(true)
        burst = true
        bottomAlpha.animateTo(1f, tween(450))
    }

    val shownMinutes = countAnim.value.roundToInt()

    val landscapeHeight = LocalReplayLandscapeHeight.current
    val heading: @Composable () -> Unit = {
        Text(
            text = "This month you listened\nfor",
            color = Color.White,
            fontSize = if (isCompactHeight) 26.sp else 34.sp,
            lineHeight = if (isCompactHeight) 30.sp else 40.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp
        )
    }
    val highlight: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth()) {
            Text(
                text = String.format(Locale.getDefault(), "%,d", shownMinutes),
                color = Color.White,
                fontSize = if (isCompactHeight) 68.sp else 92.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-2).sp
            )
            Text(
                text = if (shownMinutes == 1) "minute" else "minutes",
                color = palette.secondaryHighlight,
                fontSize = if (isCompactHeight) 30.sp else 40.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.5).sp
            )
        }
    }
    val footer: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .padding(bottom = if (isCompactHeight) 8.dp else 24.dp)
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

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 8.dp else 20.dp)
            .testTag("pulse_replay_slide_minutes")
    ) {
        ConcentricPulseRings(
            tint = palette.secondaryHighlight,
            paused = paused,
            modifier = Modifier
                .size(landscapeHeight?.let { (it - 16.dp).coerceIn(120.dp, 280.dp) } ?: if (isCompactHeight) 220.dp else 310.dp)
                .align(if (landscapeHeight == null) ReplayVisualAlignment else Alignment.CenterEnd)
        )
        ConfettiBurst(
            trigger = burst,
            palette = listOf(palette.secondaryHighlight, palette.primaryHighlight, Color.White, palette.primaryHighlight),
            modifier = Modifier
                .size(landscapeHeight?.let { (it - 16.dp).coerceIn(120.dp, 250.dp) } ?: 260.dp)
                .align(if (landscapeHeight == null) ReplayVisualAlignment else Alignment.CenterEnd)
        )

        if (landscapeHeight != null) {
            Box(Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center) {
                ReplayColumns(first = { heading(); footer() }, second = { highlight() })
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                heading()
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = ReplayVisualAlignment) {
                    highlight()
                }
                footer()
            }
        }
    }
}

/** Slide 2: Biggest day and the month’s listening calendar. */
@Composable
internal fun BiggestDayReplaySlide(
    snapshot: PulseReplaySnapshot,
    peakDay: PulseReplayPeakDay,
    isCompactHeight: Boolean,
    extraHeight: Dp,
    modifier: Modifier = Modifier
) {
    val palette = currentReplayPalette()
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

    val beat = LocalReplayBeat.current
    LaunchedEffect(Unit) {
        gridAnim.animateTo(1f, tween(550, easing = FastOutSlowInEasing))
        beat(true)
        dateAnim.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 240f))
        delay(200)
        beat(false)
        footerAnim.animateTo(1f, tween(450))
    }

    val weeks = remember(snapshot.snapshotMonth) { com.example.assistant.replayMonthWeeks(snapshot.month) }
    val maxDayMs = remember(snapshot.dailyMillis) { (snapshot.dailyMillis.values.maxOrNull() ?: 1L).coerceAtLeast(1L) }
    val dayMinutes = (peakDay.listenedMs / 60_000.0).roundToInt().coerceAtLeast(1)

    val sectionSpacing = (if (isCompactHeight) 12.dp else 22.dp) + extraHeight * .11f
    val dayHeight = (if (isCompactHeight) 19.dp else 23.dp) + extraHeight * .045f

    val heading: @Composable () -> Unit = {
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
                    color = palette.primaryHighlight,
                    fontSize = if (isCompactHeight) 40.sp else 56.sp,
                    lineHeight = if (isCompactHeight) 42.sp else 58.sp,
                    fontWeight = FontWeight.Black
                )
                Text(
                    text = peakDay.monthName,
                    color = palette.primaryHighlight,
                    fontSize = if (isCompactHeight) 32.sp else 44.sp,
                    lineHeight = if (isCompactHeight) 34.sp else 48.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.5).sp
                )
            }
        }
    }
    val calendar: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().alpha(gridAnim.value), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(58.dp))
                DayOfWeek.entries.forEach { weekday ->
                    Text(weekday.getDisplayName(TextStyle.NARROW, Locale.getDefault()),
                        modifier = Modifier.weight(1f), color = Color.White.copy(alpha = .68f),
                        fontSize = 11.sp, textAlign = TextAlign.Center)
                }
            }
            weeks.forEachIndexed { index, week ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Week ${index + 1}", modifier = Modifier.width(58.dp), color = Color.White.copy(alpha = .68f),
                        fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    week.forEach { date ->
                        val ms = date?.let { snapshot.dailyMillis[it.toString()] } ?: 0L
                        val peak = date?.toString() == peakDay.dateIso
                        Box(Modifier.weight(1f).height(dayHeight),
                            contentAlignment = Alignment.Center) {
                            if (date != null) Canvas(Modifier.size(if (isCompactHeight) 12.dp else 15.dp).semantics {
                                val minutes = (ms / 60_000.0).roundToInt()
                                val day = date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
                                contentDescription = "$day ${date.dayOfMonth}, $minutes minutes listened" +
                                    if (peak) ", most listened day" else ""
                            }) {
                                val fill = when {
                                    peak -> Color.White
                                    ms > 0 -> palette.primaryHighlight.copy(alpha = (ms.toFloat() / maxDayMs).coerceIn(.28f, .92f))
                                    else -> Color.White.copy(alpha = .14f)
                                }
                                drawRoundRect(fill, cornerRadius = CornerRadius(size.minDimension * .25f))
                                if (peak) drawCircle(
                                    Color.White.copy(alpha = (1f - ripple) * .45f),
                                    radius = size.minDimension * (.6f + ripple),
                                    style = Stroke(width = 1.4.dp.toPx())
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    val footer: @Composable () -> Unit = {
        // Bottom callout: "X minutes of music in one day" + cover + "Mostly <Song>"
        Column(
            modifier = Modifier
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
                val isLandscape = LocalReplayLandscapeHeight.current != null
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    ReplayArtworkThumb(
                        url = peakDay.topTrackCoverUrl,
                        track = replayPeakDayTrack(peakDay, snapshot),
                        size = 44.dp,
                        circular = false
                    )
                    Text(
                        text = "Mostly ${peakDay.topTrackTitle}",
                        color = Color.White.copy(alpha = 0.92f),
                        fontSize = if (isCompactHeight) 15.sp else 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (isLandscape) Modifier.weight(1f, fill = false) else Modifier
                    )
                }
            }
        }
    }
    val layout = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 6.dp else 18.dp)
            .testTag("pulse_replay_slide_biggest_day")
    if (LocalReplayLandscapeHeight.current != null) {
        Box(layout) { ReplayColumns({ heading(); footer() }, calendar, .85f, 1.15f) }
    } else {
        Column(layout, verticalArrangement = Arrangement.spacedBy(sectionSpacing)) {
            heading()
            calendar()
            footer()
        }
    }
}

/** Keep each reveal caption directly below its visual in the story's center region. */
@Composable
private fun ColumnScope.ReplayRevealBody(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = ReplayVisualAlignment) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, content = content)
    }
}

/** Slide 3: Peak listening hour with 24-hour animated radial sunburst dial & persona callout. */
@Composable
internal fun PeakHourReplaySlide(
    peakHour: PulseReplayPeakHour,
    isCompactHeight: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = currentReplayPalette()
    val sweep = remember { Animatable(0f) }
    val labelAlpha = remember { Animatable(0f) }

    val beat = LocalReplayBeat.current
    LaunchedEffect(Unit) {
        sweep.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
        beat(true)
        labelAlpha.animateTo(1f, tween(450))
    }

    val cyan = palette.secondaryHighlight

    val landscapeHeight = LocalReplayLandscapeHeight.current
    val heading: @Composable () -> Unit = {
        Text(
            text = "You came alive\naround",
            color = Color.White,
            fontSize = if (isCompactHeight) 26.sp else 34.sp,
            lineHeight = if (isCompactHeight) 30.sp else 40.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp
        )
    }
    val visual: @Composable (Modifier) -> Unit = { bounds ->
        Box(
            modifier = bounds
                .size(landscapeHeight?.let { (it - 16.dp).coerceIn(116.dp, 240.dp) } ?: if (isCompactHeight) 180.dp else 260.dp)
                .testTag("pulse_replay_reveal_visual"),
            contentAlignment = ReplayVisualAlignment
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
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
    }
    val caption: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .padding(top = if (landscapeHeight != null) 0.dp else if (isCompactHeight) 12.dp else 32.dp)
                .alpha(labelAlpha.value),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = peakHour.title,
                textAlign = TextAlign.Center,
                color = cyan,
                fontSize = if (isCompactHeight) 28.sp else 38.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-0.5).sp
            )
            Text(
                text = peakHour.subtitle,
                textAlign = TextAlign.Center,
                color = Color.White.copy(alpha = 0.88f),
                fontSize = if (isCompactHeight) 15.sp else 19.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
    val layout = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 6.dp else 20.dp)
            .testTag("pulse_replay_slide_peak_hour")
    if (landscapeHeight != null) {
        Box(layout, contentAlignment = Alignment.Center) {
            ReplayColumns({ heading(); caption() }, { visual(Modifier) })
        }
    } else {
        Column(layout) {
            heading()
            ReplayRevealBody {
                visual(Modifier.weight(1f, fill = false))
                caption()
            }
        }
    }
}

/** Slide 4: Top 5 Genres with staggered horizontal slide-in & bold typographic hierarchy. */
@Composable
internal fun TopGenresReplaySlide(
    genres: List<String>,
    isCompactHeight: Boolean,
    extraRowSpacing: Dp,
    modifier: Modifier = Modifier
) {
    val palette = currentReplayPalette()
    val mint = palette.secondaryHighlight
    val landscapeHeight = LocalReplayLandscapeHeight.current
    val tightLandscape = landscapeHeight != null && landscapeHeight < 270.dp
    val heading: @Composable () -> Unit = {
        Text(
            text = "Your sound this month",
            color = Color.White,
            fontSize = if (isCompactHeight) 26.sp else 32.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp
        )
    }
    val body: @Composable (Modifier) -> Unit = { bounds ->
        val rowSpacing = if (landscapeHeight != null) {
            if (tightLandscape) 4.dp else 6.dp
        } else {
            (if (isCompactHeight) 6.dp else 12.dp) + extraRowSpacing
        }
        Column(
            modifier = bounds.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(rowSpacing)
        ) {
            genres.take(5).forEachIndexed { idx, genre ->
                val anim = remember(genre) { Animatable(0f) }
                val beat = LocalReplayBeat.current
                LaunchedEffect(genre) {
                    delay(140L + idx * 160L)
                    beat(idx == 0)
                    anim.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 240f))
                }
                val isFirst = idx == 0
                val sizeSp = when (idx) {
                    0 -> when {
                        tightLandscape -> 28.sp
                        isCompactHeight -> 34.sp
                        else -> 48.sp
                    }
                    1 -> when {
                        tightLandscape -> 24.sp
                        isCompactHeight -> 28.sp
                        else -> 40.sp
                    }
                    2 -> when {
                        tightLandscape -> 21.sp
                        isCompactHeight -> 25.sp
                        else -> 35.sp
                    }
                    else -> when {
                        tightLandscape -> 19.sp
                        isCompactHeight -> 23.sp
                        else -> 32.sp
                    }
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
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (landscapeHeight != null) Modifier.weight(1f) else Modifier
                    )
                }
            }
        }
    }
    ReplayRankedLayout(modifier.testTag("pulse_replay_slide_genres"), isCompactHeight, heading, body)
}

/** Slide 5: Top Artist Reveal with rapid #5 -> #2 countdown flashes, circular avatar pop, rings, & confetti! */
@Composable
internal fun TopArtistRevealSlide(
    artists: List<PulseReplayArtist>,
    isCompactHeight: Boolean,
    paused: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = currentReplayPalette()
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

    val beat = LocalReplayBeat.current
    LaunchedEffect(winner.name) {
        if (countdownList.isNotEmpty()) {
            for (i in countdownList.indices) {
                beat(false)
                countdownIndex = i
                delay(340)
            }
        }
        beat(true)
        countdownIndex = -1
        revealed = true
        avatarScale.animateTo(1f, spring(dampingRatio = 0.58f, stiffness = 240f))
        beat(false)
        textAlpha.animateTo(1f, tween(450))
    }

    val minutes = (winner.listenedMs / 60_000.0).roundToInt().coerceAtLeast(1)

    val landscapeHeight = LocalReplayLandscapeHeight.current
    val heading: @Composable () -> Unit = {
            Text(
                text = "Your top artist this\nmonth was...",
                color = Color.White,
                fontSize = if (isCompactHeight) 26.sp else 34.sp,
                lineHeight = if (isCompactHeight) 30.sp else 40.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.5).sp
            )
    }
    val visual: @Composable (Modifier) -> Unit = { bounds ->
        Box(
            modifier = bounds.fillMaxWidth()
                .testTag("pulse_replay_reveal_visual"),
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
                    artist = replayArtist(winner),
                    track = replayArtistTrack(winner),
                    size = landscapeHeight?.times(.74f)?.coerceIn(98.dp, 212.dp) ?: if (isCompactHeight) 142.dp else 212.dp,
                    circular = true,
                    modifier = Modifier
                        .scale(avatarScale.value)
                        .border(2.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                )
            }
        }
    }
    val caption: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .padding(top = if (landscapeHeight != null) 0.dp else if (isCompactHeight) 12.dp else 32.dp)
                .alpha(textAlpha.value),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = winner.name,
                textAlign = TextAlign.Center,
                color = Color.White,
                fontSize = if (isCompactHeight) 30.sp else 40.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-0.8).sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "$minutes ${if (minutes == 1) "minute" else "minutes"} together • ${winner.plays} ${if (winner.plays == 1L) "play" else "plays"}",
                textAlign = TextAlign.Center,
                color = Color.White.copy(alpha = 0.85f),
                fontSize = if (isCompactHeight) 15.sp else 18.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
    val layout = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 8.dp else 20.dp)
            .testTag("pulse_replay_slide_top_artist")
    val effects: @Composable BoxScope.(Alignment) -> Unit = { alignment ->
        if (revealed) {
            ConcentricPulseRings(
                tint = palette.secondaryHighlight,
                paused = paused,
                modifier = Modifier.size(landscapeHeight?.let { (it - 16.dp).coerceIn(116.dp, 280.dp) } ?: if (isCompactHeight) 220.dp else 320.dp).align(alignment)
            )
            ConfettiBurst(
                trigger = revealed,
                palette = listOf(palette.secondaryHighlight, Color.White, palette.primaryHighlight),
                modifier = Modifier.size(landscapeHeight?.let { (it - 16.dp).coerceIn(116.dp, 250.dp) } ?: 280.dp).align(alignment)
            )
        }
    }
    Box(layout, contentAlignment = if (landscapeHeight != null) Alignment.Center else Alignment.TopStart) {
        if (landscapeHeight != null) {
            ReplayColumns({ heading(); caption() }, {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    effects(Alignment.Center)
                    visual(Modifier)
                }
            })
        } else {
            effects(ReplayVisualAlignment)
            Column(Modifier.fillMaxSize()) {
                heading()
                ReplayRevealBody {
                    visual(Modifier.weight(1f, fill = false))
                    caption()
                }
            }
        }
    }
}

/** Slide 6: Top 5 Artists ranked list with circular portraits and staggered slide-in. */
@Composable
internal fun TopArtistsListSlide(
    artists: List<PulseReplayArtist>,
    isCompactHeight: Boolean,
    extraRowSpacing: Dp,
    modifier: Modifier = Modifier
) {
    val palette = currentReplayPalette()
    val rankAccent = palette.primaryHighlight
    val landscapeHeight = LocalReplayLandscapeHeight.current
    val shownArtists = artists.take(5)
    val heading: @Composable () -> Unit = {
        Text(
            text = "Your top artists",
            color = Color.White,
            fontSize = if (isCompactHeight) 26.sp else 32.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp
        )
    }
    val body: @Composable (Modifier) -> Unit = { bounds ->
        val landscapeRowGap: Dp
        val landscapeFirstThumb: Dp
        val landscapeOtherThumb: Dp
        val tightLandscape: Boolean
        if (landscapeHeight != null) {
            val count = shownArtists.size.coerceAtLeast(1)
            val verticalPad = if (isCompactHeight) 16.dp else 40.dp
            val available = (landscapeHeight - verticalPad - 8.dp).coerceAtLeast(150.dp)
            landscapeRowGap = if (available < 245.dp) 5.dp else 8.dp
            val maxOther = if (isCompactHeight) 38.dp else 52.dp
            val maxFirst = if (isCompactHeight) 46.dp else 68.dp
            landscapeOtherThumb = ((available - landscapeRowGap * (count - 1) - 8.dp) / count).coerceIn(28.dp, maxOther)
            landscapeFirstThumb = (landscapeOtherThumb + 8.dp).coerceIn(34.dp, maxFirst)
            tightLandscape = landscapeHeight < 260.dp
        } else {
            landscapeRowGap = 0.dp
            landscapeFirstThumb = 0.dp
            landscapeOtherThumb = 0.dp
            tightLandscape = false
        }
        Column(
            modifier = bounds.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(
                if (landscapeHeight != null) landscapeRowGap
                else (if (isCompactHeight) 8.dp else 16.dp) + extraRowSpacing
            )
        ) {
            shownArtists.forEachIndexed { idx, artist ->
                val anim = remember(artist.name) { Animatable(0f) }
                val beat = LocalReplayBeat.current
                LaunchedEffect(artist.name) {
                    delay(120L + idx * 140L)
                    beat(idx == 0)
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
                        fontSize = if (isFirst) {
                            when {
                                tightLandscape -> 24.sp
                                isCompactHeight -> 28.sp
                                else -> 36.sp
                            }
                        } else {
                            when {
                                tightLandscape -> 16.sp
                                isCompactHeight -> 18.sp
                                else -> 22.sp
                            }
                        },
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.width(28.dp),
                        textAlign = TextAlign.Center
                    )
                    ReplayArtworkThumb(
                        url = artist.imageUrl,
                        artist = replayArtist(artist),
                        track = replayArtistTrack(artist),
                        size = when {
                            landscapeHeight != null && isFirst -> landscapeFirstThumb
                            landscapeHeight != null -> landscapeOtherThumb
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
                        fontSize = if (isFirst) {
                            when {
                                tightLandscape -> 18.sp
                                isCompactHeight -> 20.sp
                                else -> 25.sp
                            }
                        } else {
                            when {
                                tightLandscape -> 15.sp
                                isCompactHeight -> 16.sp
                                else -> 20.sp
                            }
                        },
                        fontWeight = if (isFirst) FontWeight.ExtraBold else FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
    ReplayRankedLayout(modifier.testTag("pulse_replay_slide_top_artists"), isCompactHeight, heading, body)
}

/** Slide 7: Song of the month mystery "?" card wobble -> 3D flip reveal! */
@Composable
internal fun TopSongRevealSlide(
    song: PulseReplayTrack,
    isCompactHeight: Boolean,
    paused: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = currentReplayPalette()
    var revealed by remember { mutableStateOf(false) }
    val wobble = remember { Animatable(0f) }
    val flip = remember { Animatable(0f) }
    val textAlpha = remember { Animatable(0f) }

    val beat = LocalReplayBeat.current
    LaunchedEffect(song.trackId) {
        wobble.animateTo(-6f, tween(220))
        beat(false)
        wobble.animateTo(6f, tween(260))
        beat(false)
        wobble.animateTo(-4f, tween(220))
        beat(false)
        wobble.animateTo(0f, tween(180))
        beat(false)
        flip.animateTo(90f, tween(240, easing = FastOutLinearInEasing))
        beat(true)
        revealed = true
        flip.snapTo(-90f)
        flip.animateTo(0f, spring(dampingRatio = 0.68f, stiffness = 240f))
        beat(false)
        textAlpha.animateTo(1f, tween(450))
    }

    val landscapeHeight = LocalReplayLandscapeHeight.current
    val cardSize = landscapeHeight?.times(.74f)?.coerceIn(98.dp, 220.dp) ?: if (isCompactHeight) 144.dp else 212.dp

    val heading: @Composable () -> Unit = {
            Text(
                text = "And your song of the\nmonth...",
                color = Color.White,
                fontSize = if (isCompactHeight) 26.sp else 34.sp,
                lineHeight = if (isCompactHeight) 30.sp else 40.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.5).sp
            )
    }
    val visual: @Composable (Modifier) -> Unit = { bounds ->
        Box(
            modifier = bounds.fillMaxWidth()
                .testTag("pulse_replay_reveal_visual"),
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
                        track = replayTrack(song),
                        size = cardSize,
                        circular = false
                    )
                }
            }
        }
    }
    val caption: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .padding(top = if (landscapeHeight != null) 0.dp else if (isCompactHeight) 12.dp else 32.dp)
                .alpha(textAlpha.value),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = song.title,
                textAlign = TextAlign.Center,
                color = Color.White,
                fontSize = if (isCompactHeight) 28.sp else 36.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-0.6).sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = song.artist,
                textAlign = TextAlign.Center,
                color = palette.primaryHighlight,
                fontSize = if (isCompactHeight) 16.sp else 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Played ${song.plays} ${if (song.plays == 1L) "time" else "times"}",
                textAlign = TextAlign.Center,
                color = Color.White.copy(alpha = 0.80f),
                fontSize = if (isCompactHeight) 14.sp else 16.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
    val layout = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = if (isCompactHeight) 8.dp else 20.dp)
            .testTag("pulse_replay_slide_top_song")
    val effects: @Composable BoxScope.(Alignment) -> Unit = { alignment ->
        if (revealed) {
            ConcentricPulseRings(
                tint = palette.primaryHighlight,
                paused = paused,
                modifier = Modifier.size(landscapeHeight?.let { (it - 16.dp).coerceIn(116.dp, 280.dp) } ?: if (isCompactHeight) 220.dp else 320.dp).align(alignment)
            )
            ConfettiBurst(
                trigger = revealed,
                palette = listOf(palette.primaryHighlight, Color.White, palette.secondaryHighlight),
                modifier = Modifier.size(landscapeHeight?.let { (it - 16.dp).coerceIn(116.dp, 250.dp) } ?: 280.dp).align(alignment)
            )
        }
    }
    Box(layout, contentAlignment = if (landscapeHeight != null) Alignment.Center else Alignment.TopStart) {
        if (landscapeHeight != null) {
            ReplayColumns({ heading(); caption() }, {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    effects(Alignment.Center)
                    visual(Modifier)
                }
            })
        } else {
            effects(ReplayVisualAlignment)
            Column(Modifier.fillMaxSize()) {
                heading()
                ReplayRevealBody {
                    visual(Modifier.weight(1f, fill = false))
                    caption()
                }
            }
        }
    }
}

/** Slide 8: Rest of your top songs (#2 to #5) with album covers and staggered slide-in. */
@Composable
internal fun RestOfTopSongsSlide(
    songs: List<PulseReplayTrack>,
    isCompactHeight: Boolean,
    extraRowSpacing: Dp,
    modifier: Modifier = Modifier
) {
    val palette = currentReplayPalette()
    val rest = songs.drop(1).take(4)
    val landscapeHeight = LocalReplayLandscapeHeight.current
    val heading: @Composable () -> Unit = {
        Text(
            text = "The rest of your top\nsongs",
            color = Color.White,
            fontSize = if (isCompactHeight) 26.sp else 32.sp,
            lineHeight = if (isCompactHeight) 30.sp else 38.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp
        )
    }
    val body: @Composable (Modifier) -> Unit = { bounds ->
        val landscapeRowGap: Dp
        val landscapeLeadThumb: Dp
        val landscapeOtherThumb: Dp
        val tightLandscape: Boolean
        if (landscapeHeight != null) {
            val count = rest.size.coerceAtLeast(1)
            val verticalPad = if (isCompactHeight) 16.dp else 40.dp
            val available = (landscapeHeight - verticalPad - 8.dp).coerceAtLeast(150.dp)
            landscapeRowGap = if (available < 225.dp) 5.dp else 8.dp
            val maxOther = if (isCompactHeight) 40.dp else 54.dp
            val maxLead = if (isCompactHeight) 46.dp else 66.dp
            landscapeOtherThumb = ((available - landscapeRowGap * (count - 1) - 6.dp) / count).coerceIn(32.dp, maxOther)
            landscapeLeadThumb = (landscapeOtherThumb + 6.dp).coerceIn(38.dp, maxLead)
            tightLandscape = landscapeHeight < 250.dp
        } else {
            landscapeRowGap = 0.dp
            landscapeLeadThumb = 0.dp
            landscapeOtherThumb = 0.dp
            tightLandscape = false
        }
        Column(
            modifier = bounds.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(
                if (landscapeHeight != null) landscapeRowGap
                else (if (isCompactHeight) 8.dp else 18.dp) + extraRowSpacing
            )
        ) {
            rest.forEachIndexed { i, song ->
                val rank = i + 2
                val anim = remember(song.trackId) { Animatable(0f) }
                val beat = LocalReplayBeat.current
                LaunchedEffect(song.trackId) {
                    delay(120L + i * 150L)
                    beat(i == 0)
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
                        color = if (isLead) palette.primaryHighlight else Color.White.copy(alpha = 0.78f),
                        fontSize = if (isLead) {
                            when {
                                tightLandscape -> 20.sp
                                isCompactHeight -> 24.sp
                                else -> 30.sp
                            }
                        } else {
                            when {
                                tightLandscape -> 16.sp
                                isCompactHeight -> 18.sp
                                else -> 22.sp
                            }
                        },
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.width(24.dp),
                        textAlign = TextAlign.Center
                    )
                    ReplayArtworkThumb(
                        url = song.coverUrl,
                        track = replayTrack(song),
                        size = when {
                            landscapeHeight != null && isLead -> landscapeLeadThumb
                            landscapeHeight != null -> landscapeOtherThumb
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
                            fontSize = if (isLead) {
                                when {
                                    tightLandscape -> 15.sp
                                    isCompactHeight -> 17.sp
                                    else -> 21.sp
                                }
                            } else {
                                when {
                                    tightLandscape -> 14.sp
                                    isCompactHeight -> 15.sp
                                    else -> 18.sp
                                }
                            },
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = song.artist,
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = if (tightLandscape) 11.sp else if (isCompactHeight) 12.sp else 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
    ReplayRankedLayout(modifier.testTag("pulse_replay_slide_rest_songs"), isCompactHeight, heading, body)
}

/** Slide 9: Albums you lived in (#1 to #5). */
@Composable
internal fun TopAlbumsSlide(
    albums: List<PulseReplayAlbum>,
    isCompactHeight: Boolean,
    extraRowSpacing: Dp,
    modifier: Modifier = Modifier,
    topSongs: List<PulseReplayTrack> = emptyList()
) {
    val palette = currentReplayPalette()
    val mint = palette.secondaryHighlight
    val landscapeHeight = LocalReplayLandscapeHeight.current
    val shownAlbums = albums.take(5)
    val heading: @Composable () -> Unit = {
        Text(
            text = "Albums you lived in",
            color = Color.White,
            fontSize = if (isCompactHeight) 26.sp else 32.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp
        )
    }
    val body: @Composable (Modifier) -> Unit = { bounds ->
        val landscapeRowGap: Dp
        val landscapeFirstThumb: Dp
        val landscapeOtherThumb: Dp
        val tightLandscape: Boolean
        if (landscapeHeight != null) {
            val count = shownAlbums.size.coerceAtLeast(1)
            val verticalPad = if (isCompactHeight) 16.dp else 40.dp
            val available = (landscapeHeight - verticalPad - 8.dp).coerceAtLeast(160.dp)
            landscapeRowGap = if (available < 255.dp) 4.dp else 7.dp
            val maxOther = if (isCompactHeight) 38.dp else 52.dp
            val maxFirst = if (isCompactHeight) 46.dp else 66.dp
            landscapeOtherThumb = ((available - landscapeRowGap * (count - 1) - 6.dp) / count).coerceIn(30.dp, maxOther)
            landscapeFirstThumb = (landscapeOtherThumb + 6.dp).coerceIn(36.dp, maxFirst)
            tightLandscape = landscapeHeight < 265.dp
        } else {
            landscapeRowGap = 0.dp
            landscapeFirstThumb = 0.dp
            landscapeOtherThumb = 0.dp
            tightLandscape = false
        }
        Column(
            modifier = bounds.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(
                if (landscapeHeight != null) landscapeRowGap
                else (if (isCompactHeight) 7.dp else 16.dp) + extraRowSpacing
            )
        ) {
            shownAlbums.forEachIndexed { idx, album ->
                val anim = remember(album.title) { Animatable(0f) }
                val beat = LocalReplayBeat.current
                LaunchedEffect(album.title) {
                    delay(120L + idx * 140L)
                    beat(idx == 0)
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
                        fontSize = if (isFirst) {
                            when {
                                tightLandscape -> 22.sp
                                isCompactHeight -> 26.sp
                                else -> 32.sp
                            }
                        } else {
                            when {
                                tightLandscape -> 16.sp
                                isCompactHeight -> 18.sp
                                else -> 22.sp
                            }
                        },
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.width(24.dp),
                        textAlign = TextAlign.Center
                    )
                    ReplayArtworkThumb(
                        url = album.coverUrl,
                        track = replayAlbumTrack(album, topSongs = topSongs),
                        size = when {
                            landscapeHeight != null && isFirst -> landscapeFirstThumb
                            landscapeHeight != null -> landscapeOtherThumb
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
                            fontSize = if (isFirst) {
                                when {
                                    tightLandscape -> 16.sp
                                    isCompactHeight -> 18.sp
                                    else -> 22.sp
                                }
                            } else {
                                when {
                                    tightLandscape -> 14.sp
                                    isCompactHeight -> 15.sp
                                    else -> 18.sp
                                }
                            },
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = album.artist,
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = if (tightLandscape) 11.sp else if (isCompactHeight) 12.sp else 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
    ReplayRankedLayout(modifier.testTag("pulse_replay_slide_albums"), isCompactHeight, heading, body)
}

/** Slide 10: Discovery counters ("This month you explored" -> X songs, Y artists, Z albums). */
@Composable
internal fun ExploredCountsSlide(
    snapshot: PulseReplaySnapshot,
    isCompactHeight: Boolean,
    extraRowSpacing: Dp,
    modifier: Modifier = Modifier
) {
    val palette = currentReplayPalette()
    val songsAnim = remember { Animatable(0f) }
    val artistsAnim = remember { Animatable(0f) }
    val albumsAnim = remember { Animatable(0f) }
    var showArtists by remember { mutableStateOf(false) }
    var showAlbums by remember { mutableStateOf(false) }

    val beat = LocalReplayBeat.current
    LaunchedEffect(snapshot.distinctSongs, snapshot.distinctArtists, snapshot.distinctAlbums) {
        delay(160)
        beat(false)
        songsAnim.animateTo(snapshot.distinctSongs.toFloat(), tween(650, easing = FastOutSlowInEasing))
        beat(false)
        showArtists = true
        artistsAnim.animateTo(snapshot.distinctArtists.toFloat(), tween(650, easing = FastOutSlowInEasing))
        beat(true)
        showAlbums = true
        albumsAnim.animateTo(snapshot.distinctAlbums.toFloat(), tween(650, easing = FastOutSlowInEasing))
    }

    val mint = palette.secondaryHighlight
    val landscapeHeight = LocalReplayLandscapeHeight.current
    val tightLandscape = landscapeHeight != null && landscapeHeight < 250.dp
    val numSize = when {
        tightLandscape -> 38.sp
        isCompactHeight -> 48.sp
        else -> 68.sp
    }
    val labelSize = when {
        tightLandscape -> 18.sp
        isCompactHeight -> 22.sp
        else -> 28.sp
    }

    val heading: @Composable () -> Unit = {
        Text(
            text = "This month you\nexplored",
            color = Color.White,
            fontSize = if (isCompactHeight) 26.sp else 34.sp,
            lineHeight = if (isCompactHeight) 30.sp else 40.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-0.5).sp
        )
    }
    val body: @Composable (Modifier) -> Unit = { bounds ->
        Column(
            modifier = bounds.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(
                if (tightLandscape) 6.dp else (if (isCompactHeight) 10.dp else 24.dp) + extraRowSpacing
            )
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
    }
    ReplayRankedLayout(modifier.testTag("pulse_replay_slide_explored"), isCompactHeight, heading, body)
}

/** Final summary, with a side-by-side layout when the story has width but little height. */
@Composable
internal fun SummaryReplaySlide(
    snapshot: PulseReplaySnapshot,
    compact: Boolean,
    wide: Boolean,
    extraHeight: Dp,
    modifier: Modifier = Modifier
) {
    val palette = currentReplayPalette()
    val headerAnim = remember { Animatable(0f) }
    val listsAnim = remember { Animatable(0f) }
    val footerAnim = remember { Animatable(0f) }

    val beat = LocalReplayBeat.current
    LaunchedEffect(Unit) {
        headerAnim.animateTo(1f, tween(500, easing = FastOutSlowInEasing))
        beat(false)
        listsAnim.animateTo(1f, tween(550, easing = FastOutSlowInEasing))
        beat(true)
        footerAnim.animateTo(1f, tween(450, easing = FastOutSlowInEasing))
    }

    val topArtist = snapshot.topArtists.firstOrNull()
    val topSong = snapshot.topSongs.firstOrNull()
    val spacing = (if (compact) 16.dp else 28.dp) + extraHeight * .13f
    val rankSpacing = (if (compact) 4.dp else 8.dp) + extraHeight * .04f
    val artworkSize = if (wide) 56.dp else (if (compact) 74.dp else 112.dp) + extraHeight * .075f
    val layout = modifier.fillMaxWidth()
        .padding(horizontal = if (compact) 16.dp else 24.dp, vertical = if (wide) 8.dp else 16.dp)
        .testTag("pulse_replay_slide_summary")
    val hero: @Composable () -> Unit = {
        ReplaySummaryHero(snapshot.monthLabel, topArtist, topSong, compact, artworkSize, Modifier.graphicsLayer {
            alpha = headerAnim.value
            translationY = (1f - headerAnim.value) * 18f
        })
    }
    val rankings: @Composable (Modifier) -> Unit = { bounds ->
        Row(bounds.fillMaxWidth().alpha(listsAnim.value).testTag("pulse_replay_rankings"),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 16.dp)) {
            ReplaySummaryRankings("Top artists", snapshot.topArtists.map(PulseReplayArtist::name), compact, rankSpacing, Modifier.weight(1f))
            ReplaySummaryRankings("Top songs", snapshot.topSongs.map(PulseReplayTrack::title), compact, rankSpacing, Modifier.weight(1f))
        }
    }
    val metrics: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().alpha(footerAnim.value).testTag("pulse_replay_metrics"),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 16.dp)) {
            ReplaySummaryMetric("Minutes listened", String.format(Locale.getDefault(), "%,d", snapshot.totalMinutes),
                Color.White, compact, Modifier.weight(1f))
            snapshot.topGenres.firstOrNull()?.let { genre ->
                ReplaySummaryMetric("Top genre", genre, palette.secondaryHighlight, compact, Modifier.weight(1f))
            }
        }
    }
    if (wide) {
        Row(layout, horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(.85f), verticalArrangement = Arrangement.spacedBy(spacing)) {
                hero()
                metrics()
            }
            rankings(Modifier.weight(1.15f))
        }
    } else {
        Column(layout, verticalArrangement = Arrangement.spacedBy(spacing)) {
            hero()
            rankings(Modifier)
            metrics()
        }
    }
}

@Composable
private fun ReplaySummaryHero(month: String, artist: PulseReplayArtist?, song: PulseReplayTrack?,
    compact: Boolean, artworkSize: Dp, modifier: Modifier) {
    val palette = currentReplayPalette()
    val portrait = artist?.let(::replayArtist)
    val artistTrack = artist?.let(::replayArtistTrack)
    val portraitUrl = artist?.imageUrl.orEmpty()
    val prepared = LocalPreparedReplayArtwork.current
    val preparedReady = LocalPreparedReplayArtworkReady.current
    val inFlight = LocalPreparedReplayArtworkInFlight.current
    val hasPortrait = prepared?.lookupReplayArtwork(portraitUrl, artistTrack, portrait?.name) != null
    val portraitInFlight = if (inFlight != null) {
        inFlight.isReplayArtworkInFlight(portraitUrl, artistTrack, portrait?.name)
    } else {
        prepared != null && !preparedReady
    }
    val useSong = artist == null || (prepared != null && song != null && !hasPortrait && !portraitInFlight)
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 18.dp)) {
        ReplayArtworkThumb(if (useSong) song?.coverUrl.orEmpty() else portraitUrl, artworkSize, circular = true,
            track = if (useSong) song?.let(::replayTrack) else artistTrack, artist = portrait.takeUnless { useSong },
            modifier = Modifier.border(2.dp, palette.primaryHighlight.copy(alpha = .55f), CircleShape))
        Column(Modifier.weight(1f)) {
            Text("Your", color = Color.White, fontSize = if (compact) 27.sp else 42.sp,
                lineHeight = if (compact) 29.sp else 44.sp, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(month, color = palette.secondaryHighlight, fontSize = if (compact) 27.sp else 40.sp,
                lineHeight = if (compact) 29.sp else 43.sp, fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ReplaySummaryRankings(title: String, names: List<String>, compact: Boolean, spacing: Dp, modifier: Modifier) {
    val palette = currentReplayPalette()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing)) {
        Text(title, color = Color.White.copy(alpha = .70f), fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        names.take(5).forEachIndexed { index, name ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${index + 1}", color = palette.primaryHighlight, fontSize = if (compact) 13.sp else 16.sp,
                    lineHeight = if (compact) 17.sp else 22.sp, fontWeight = FontWeight.Bold)
                Text(name, color = Color.White, fontSize = if (compact) 14.sp else 17.sp,
                    lineHeight = if (compact) 18.sp else 22.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ReplaySummaryMetric(title: String, value: String, color: Color, compact: Boolean, modifier: Modifier) {
    Column(modifier) {
        Text(title, color = Color.White.copy(alpha = .70f), fontSize = if (compact) 12.sp else 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
        Text(value, color = color, fontSize = if (compact) 23.sp else 34.sp,
            lineHeight = if (compact) 27.sp else 40.sp, fontWeight = FontWeight.Black,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ReplayArtworkThumb(
    url: String,
    size: Dp,
    circular: Boolean,
    modifier: Modifier = Modifier,
    track: MusicTrack? = null,
    artist: CatalogArtist? = null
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
        ReplayArtworkImage(url, 360, track, artist)
    }
}

@Composable
internal fun ReplayArtworkImage(url: String, targetSize: Int, track: MusicTrack? = null, artist: CatalogArtist? = null) {
    val prepared = LocalPreparedReplayArtwork.current
    val preparedReady = LocalPreparedReplayArtworkReady.current
    val inFlight = LocalPreparedReplayArtworkInFlight.current
    val savePrepared = LocalPreparedReplayArtworkSaver.current
    val session = LocalReplayArtworkSession.current
    val key = replayArtworkKey(url, track, artist?.name)
    if (prepared != null) {
        val readyBitmap = prepared.lookupReplayArtwork(url, track, artist?.name)
        if (readyBitmap != null) {
            ReplayLoadedArtwork(readyBitmap)
            return
        }
        val itemInFlight = if (inFlight != null) {
            inFlight.isReplayArtworkInFlight(url, track, artist?.name)
        } else {
            !preparedReady
        }
        if (itemInFlight && session == null) {
            ReplayLoadedArtwork(null)
            return
        }
    }
    val context = LocalContext.current
    val active = LocalArtworkRequestsActive.current
    val visibleArtwork = LocalReplayArtworkVisible.current
    key(url, targetSize, track, artist, active) {
        val image by produceState<ImageBitmap?>(null, context, visibleArtwork) {
            if (active && (session == null || visibleArtwork)) {
                val loaded = if (session != null) {
                    session.load(context, url, targetSize, track, artist)
                } else {
                    loadListeningArtwork(context, url, targetSize, track, artist = artist)?.asImageBitmap()
                }
                if (loaded != null) {
                    savePrepared?.invoke(key, loaded)
                }
                value = loaded
            }
        }
        ReplayLoadedArtwork(image)
    }
}

@Composable
private fun ReplayLoadedArtwork(artwork: ImageBitmap?) {
    if (artwork != null) {
        Image(artwork, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize().testTag("pulse_replay_loaded_artwork"))
    }
}
