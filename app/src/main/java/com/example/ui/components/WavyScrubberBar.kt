package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.cos

/** Cache the stationary wave samples. Only phase and the end taper change as the track advances. */
private class WaveformDrawCache {
    private val path = Path()
    private var wavelength = Float.NaN
    private var startFade = Float.NaN
    private var samples = 0
    private var sine = DoubleArray(0)
    private var cosine = DoubleArray(0)
    private var damping = FloatArray(0)
    fun path(activeWidth: Float, phase: Float, amplitude: Float,
        waveLength: Float, startDistance: Float, endDistance: Float): Path {
        if (wavelength != waveLength || startFade != startDistance) {
            wavelength = waveLength
            startFade = startDistance
            samples = 0
        }
        val count = (activeWidth / 3f).toInt() + 1
        if (sine.size < count) {
            val capacity = maxOf(count, sine.size * 2)
            sine = sine.copyOf(capacity)
            cosine = cosine.copyOf(capacity)
            damping = damping.copyOf(capacity)
        }
        for (index in samples until count) {
            val x = index * 3f
            val angle = (x / waveLength) * 2 * PI
            sine[index] = sin(angle)
            cosine[index] = cos(angle)
            damping[index] = (x / startDistance).coerceAtMost(1f)
        }
        samples = maxOf(samples, count)
        val phaseSine = sin(phase.toDouble())
        val phaseCosine = cos(phase.toDouble())
        path.reset()
        path.moveTo(-activeWidth, 0f)
        for (index in 1 until count) {
            val x = index * 3f - activeWidth
            val value = (sine[index] * phaseCosine + cosine[index] * phaseSine).toFloat()
            path.lineTo(x, value * amplitude * damping[index] * (-x / endDistance).coerceAtMost(1f))
        }
        path.lineTo(0f, 0f)
        return path
    }
}

private class ScrubberGlow(tint: Color, neutral: Color, highlightWidth: Float, haloRadius: Float) {
    val fill = Brush.horizontalGradient(
        0f to lerp(tint, neutral, .48f),
        .64f to lerp(tint, neutral, .58f),
        1f to lerp(tint, neutral, .9f),
        startX = -highlightWidth, endX = 0f
    )
    val bloom = Brush.horizontalGradient(
        0f to tint.copy(alpha = .09f),
        1f to lerp(tint, neutral, .29f).copy(alpha = .33f),
        startX = -highlightWidth, endX = 0f
    )
    val halo = Brush.radialGradient(
        listOf(lerp(tint, neutral, .33f).copy(alpha = .60f), tint.copy(alpha = 0f)),
        center = Offset.Zero, radius = haloRadius
    )
}

private enum class ScrubberGesture { Press, Drag }

/**
 * Dynamic Wavy Scrubber Bar with Real-time Audio Visualizer Motion:
 * - Active progress renders as an animated traveling sine wave during playback.
 * - Gracefully flattens into a sleek smooth line when paused or scrubbing.
 * - Interactive thumb with tactile spring expansion and specular liquid glass glow.
 * - Full tap & drag seeking support with haptic feedback.
 */
@Composable
fun WavyScrubberBar(
    progress: () -> Float, // Read during draw, 0.0f .. 1.0f.
    isPlaying: Boolean,
    onSeekStarted: () -> Unit,
    onSeekProgress: (Float) -> Unit,
    onSeekFinished: (Float) -> Unit,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    barColor: Color? = null,
    inactiveBarColor: Color? = null,
    gestureKey: Any? = null,
    onSeekCancelled: () -> Unit = {},
    artworkColor: Color? = null
) {
    val haptic = LocalHapticFeedback.current
    val glassEnabled = LocalDynamicGlassEnabled.current
    // Gesture detectors live across recompositions. Duration, track identity and
    // seek ownership can change while a detector is still waiting for input.
    val seekStarted by rememberUpdatedState(onSeekStarted)
    val seekProgress by rememberUpdatedState(onSeekProgress)
    val seekFinished by rememberUpdatedState(onSeekFinished)
    val seekCancelled by rememberUpdatedState(onSeekCancelled)

    var gesture by remember(gestureKey) { mutableStateOf<ScrubberGesture?>(null) }
    var dragFraction by remember(gestureKey) { mutableFloatStateOf(0f) }
    val isDragging = gesture != null
    val pressRipple = remember(gestureKey) { Animatable(1f) }
    val rippleScope = rememberCoroutineScope()

    // Wave amplitude: Flattens gracefully to 0 when paused or scrubbing
    val targetWaveAmplitude = if (isPlaying && !isDragging) 4.2f else 0f
    val animatedAmplitude by animateFloatAsState(
        targetValue = targetWaveAmplitude,
        animationSpec = tween(260, easing = FastOutSlowInEasing),
        label = "wave_amplitude"
    )

    // Dynamic wave phase running infinitely during playback
    val wavePhase by rememberVisibleInfiniteFloat(
        initialValue = 0f,
        targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "wave_phase",
        active = isPlaying && !isDragging
    )

    // Thumb bounce & expansion on touch/scrub
    val thumbScale by animateFloatAsState(
        targetValue = if (isDragging) 1.35f else 1.0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 450f),
        label = "thumb_scale"
    )

    val resolvedActiveColor = barColor ?: if (isDark) Color.White else Color.Black
    val resolvedInactiveColor = inactiveBarColor ?: if (isDark) {
        Color.White.copy(alpha = 0.22f)
    } else {
        Color.Black.copy(alpha = 0.16f)
    }

    val drawCache = remember { WaveformDrawCache() }
    val density = LocalDensity.current
    // Reserve room for the expanded thumb, its rim and ambient ring at both endpoints.
    val edgeInset = with(density) { 16.dp.toPx() }
    val trackStrokeWidth = with(density) { 6.075.dp.toPx() }
    val waveLengthPx = with(density) { 22.dp.toPx() }
    val startFadePx = with(density) { 24.dp.toPx() }
    val endFadePx = with(density) { 20.dp.toPx() }
    val waveStroke = remember(trackStrokeWidth) { Stroke(width = trackStrokeWidth, cap = StrokeCap.Round) }
    val haloRadius = with(density) { 14.dp.toPx() }
    val highlightWidth = with(density) { 72.dp.toPx() }
    val bloomWidth = trackStrokeWidth + with(density) { 4.dp.toPx() }
    val bloomStroke = remember(bloomWidth) { Stroke(width = bloomWidth, cap = StrokeCap.Round) }
    val albumGlow = remember(artworkColor, resolvedActiveColor, highlightWidth, haloRadius) {
        artworkColor?.let { ScrubberGlow(it, resolvedActiveColor, highlightWidth, haloRadius) }
    }
    val rimWidth = with(density) { 1.5.dp.toPx() }
    val rimStroke = remember(rimWidth) { Stroke(width = rimWidth) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(36.dp)
            .pointerInput(edgeInset, gestureKey) {
                detectTapGestures(
                    onPress = { offset ->
                        rippleScope.launch {
                            pressRipple.snapTo(0f)
                            pressRipple.animateTo(1f, tween(300, easing = LinearOutSlowInEasing))
                        }
                        gesture = ScrubberGesture.Press
                        seekStarted()
                        val fraction = scrubberFractionAt(offset.x, size.width.toFloat(), edgeInset)
                        dragFraction = fraction
                        seekProgress(fraction)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)

                        val released = tryAwaitRelease()
                        // Losing the press to the drag detector is a handoff.
                        // Only cancel the seek if neither detector owns it.
                        if (gesture == ScrubberGesture.Press) {
                            gesture = null
                            if (released) seekFinished(dragFraction) else seekCancelled()
                        }
                    }
                )
            }
            .pointerInput(edgeInset, gestureKey) {
                detectDragGestures(
                    onDragStart = { offset ->
                        gesture = ScrubberGesture.Drag
                        seekStarted()
                        val fraction = scrubberFractionAt(offset.x, size.width.toFloat(), edgeInset)
                        dragFraction = fraction
                        seekProgress(fraction)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    },
                    onDragEnd = {
                        gesture = null
                        seekFinished(dragFraction)
                    },
                    onDragCancel = {
                        gesture = null
                        seekCancelled()
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val fraction = scrubberFractionAt(change.position.x, size.width.toFloat(), edgeInset)
                        dragFraction = fraction
                        seekProgress(fraction)
                    }
                )
            }
            .testTag("wavy_scrubber_bar")
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val width = size.width
            val height = size.height
            // Grow the stroke toward the top while keeping its lower edge fixed.
            val centerY = height / 2f - .5.dp.toPx() - trackStrokeWidth / 2f
            val thumbCenterY = height / 2f - 2.75.dp.toPx()
            val thumbRadius = 7.dp.toPx() * thumbScale
            val trackStart = edgeInset.coerceAtMost(width / 2f)
            val trackWidth = (width - 2f * trackStart).coerceAtLeast(0f)
            // The existing wave frame redraws the clock and thumb together.
            val phase = wavePhase
            val currentFraction = if (isDragging) dragFraction else progress().coerceIn(0f, 1f)
            val activeWidth = trackWidth * currentFraction
            val thumbX = trackStart + activeWidth

            val waveAmplitudePx = animatedAmplitude.dp.toPx()

            // 1. Draw inactive / remaining track (flat background line)
            if (activeWidth < trackWidth) {
                val thumbGap = thumbRadius * (1f - (animatedAmplitude / .5f).coerceIn(0f, 1f))
                val inactiveStart = (thumbX + thumbGap).coerceAtMost(trackStart + trackWidth)
                drawLine(
                    color = resolvedInactiveColor,
                    start = Offset(inactiveStart, centerY),
                    end = Offset(trackStart + trackWidth, centerY),
                    strokeWidth = trackStrokeWidth,
                    cap = StrokeCap.Round
                )
            }

            // 2. Draw active track (Animated Wavy Path or Smooth Line)
            if (activeWidth > 0f) translate(left = thumbX, top = centerY) {
                val start = Offset(-activeWidth, 0f)
                val wave = if (waveAmplitudePx > 0f) drawCache.path(activeWidth, phase, waveAmplitudePx,
                    waveLengthPx, startFadePx, endFadePx) else null
                if (albumGlow != null) {
                    drawCircle(albumGlow.halo, radius = haloRadius, center = Offset.Zero)
                    if (wave != null) {
                        drawPath(wave, albumGlow.bloom, style = bloomStroke)
                        drawPath(wave, albumGlow.fill, style = waveStroke)
                    } else {
                        drawLine(albumGlow.bloom, start, Offset.Zero, bloomWidth, StrokeCap.Round)
                        drawLine(albumGlow.fill, start, Offset.Zero, trackStrokeWidth, StrokeCap.Round)
                    }
                } else if (wave != null) {
                    drawPath(wave, resolvedActiveColor, style = waveStroke)
                } else {
                    drawLine(resolvedActiveColor, start, Offset.Zero, trackStrokeWidth, StrokeCap.Round)
                }
            }

            // 3. Draw Scrubber Thumb with specular liquid glass glow
            val isDarkBar = (0.299 * resolvedActiveColor.red + 0.587 * resolvedActiveColor.green + 0.114 * resolvedActiveColor.blue) > 0.50f
            val rippleProgress = pressRipple.value
            if (rippleProgress < 1f) drawCircle(
                color = resolvedActiveColor.copy(alpha = .20f * (1f - rippleProgress)),
                radius = (8f + 6f * rippleProgress).dp.toPx(),
                center = Offset(thumbX, thumbCenterY)
            )

            // Outer ambient glow ring
            val glowColor = if (isDarkBar) {
                Color.White.copy(alpha = if (isDragging) 0.35f else 0.18f)
            } else {
                Color.Black.copy(alpha = if (isDragging) 0.25f else 0.12f)
            }
            if (glassEnabled) drawCircle(
                color = glowColor,
                radius = thumbRadius + 5.dp.toPx(),
                center = Offset(thumbX, thumbCenterY)
            )

            // Main thumb circle
            val thumbCircleColor = if (isDarkBar) Color.White else Color(0xFF0F172A)
            drawCircle(
                color = thumbCircleColor,
                radius = thumbRadius,
                center = Offset(thumbX, thumbCenterY)
            )

            // Contrasting core dot
            val coreDotColor = if (isDarkBar) Color(0xFF18181B) else Color.White
            drawCircle(
                color = coreDotColor,
                radius = thumbRadius * 0.50f,
                center = Offset(thumbX, thumbCenterY)
            )

            // Specular rim reflection
            val rimColor = if (isDarkBar) Color.White.copy(alpha = 0.50f) else Color.Black.copy(alpha = 0.35f)
            if (glassEnabled) drawCircle(
                color = rimColor,
                radius = thumbRadius,
                center = Offset(thumbX, thumbCenterY),
                style = rimStroke
            )
        }
    }
}

/** Seeking and painting share the same inset track, including touches beyond its endpoints. */
internal fun scrubberFractionAt(x: Float, width: Float, inset: Float): Float {
    val start = inset.coerceAtMost(width / 2f)
    val span = width - 2f * start
    return if (span > 0f) ((x - start) / span).coerceIn(0f, 1f) else 0f
}
