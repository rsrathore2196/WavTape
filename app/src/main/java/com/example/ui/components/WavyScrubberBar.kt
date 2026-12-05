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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.ceil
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
        val step = 2f
        val count = (activeWidth / step).toInt() + 1
        if (sine.size < count) {
            val capacity = maxOf(count, sine.size * 2)
            sine = sine.copyOf(capacity)
            cosine = cosine.copyOf(capacity)
            damping = damping.copyOf(capacity)
        }
        for (index in samples until count) {
            val x = index * step
            val angle = (x / waveLength) * 2 * PI
            sine[index] = sin(angle)
            cosine[index] = cos(angle)
            val t = (x / startDistance).coerceIn(0f, 1f)
            damping[index] = t * t * (3f - 2f * t)
        }
        samples = maxOf(samples, count)
        val phaseSine = sin(phase.toDouble())
        val phaseCosine = cos(phase.toDouble())
        path.reset()
        path.moveTo(-activeWidth, 0f)
        for (index in 1 until count) {
            val x = index * step - activeWidth
            val value = (sine[index] * phaseCosine + cosine[index] * phaseSine).toFloat()
            val endT = (-x / endDistance).coerceIn(0f, 1f)
            val endEnvelope = endT * endT * (3f - 2f * endT)
            path.lineTo(x, value * amplitude * damping[index] * endEnvelope)
        }
        path.lineTo(0f, 0f)
        return path
    }
}

private class ScrubberGlow(startTint: Color, tint: Color, isDarkBar: Boolean, highlightWidth: Float, haloRadius: Float) {
    private val baseLight = if (isDarkBar) 0.14f else 0.05f
    private val fillColors = listOf(
        lerp(startTint, Color.White, baseLight),
        lerp(tint, Color.White, baseLight),
        lerp(tint, Color.White, if (isDarkBar) 0.30f else 0.16f),
        lerp(tint, Color.White, if (isDarkBar) 0.56f else 0.36f),
        lerp(tint, Color.White, if (isDarkBar) 0.88f else 0.64f)
    )

    // The played interval carries both cover hues; the sheen stays within the
    // existing highlight distance of the thumb.
    val fill = object : ShaderBrush() {
        override fun createShader(size: Size): Shader {
            val highlightFraction = (highlightWidth / size.width).coerceAtMost(if (startTint == tint) 1f else 0.58f)
            return LinearGradientShader(
                from = Offset(-size.width, 0f),
                to = Offset.Zero,
                colors = fillColors,
                colorStops = listOf(0f, 1f - highlightFraction, 1f - 0.50f * highlightFraction,
                    1f - 0.18f * highlightFraction, 1f)
            )
        }
    }
    val bloom = Brush.horizontalGradient(
        0f to tint.copy(alpha = if (isDarkBar) 0.14f else 0.10f),
        0.58f to lerp(tint, Color.White, 0.22f).copy(alpha = if (isDarkBar) 0.24f else 0.18f),
        1f to lerp(tint, Color.White, 0.58f).copy(alpha = if (isDarkBar) 0.50f else 0.36f),
        startX = -highlightWidth * 1.4f, endX = 0f
    )
    val gloss = Brush.horizontalGradient(
        0f to Color.White.copy(alpha = if (isDarkBar) 0.20f else 0.24f),
        0.60f to Color.White.copy(alpha = if (isDarkBar) 0.36f else 0.36f),
        1f to Color.White.copy(alpha = if (isDarkBar) 0.78f else 0.66f),
        startX = -highlightWidth, endX = 0f
    )
    val halo = Brush.radialGradient(
        0f to Color.White.copy(alpha = if (isDarkBar) 0.64f else 0.46f),
        0.28f to lerp(tint, Color.White, 0.62f).copy(alpha = if (isDarkBar) 0.48f else 0.34f),
        0.62f to lerp(tint, Color.White, 0.28f).copy(alpha = if (isDarkBar) 0.18f else 0.12f),
        1f to tint.copy(alpha = 0f),
        center = Offset.Zero, radius = haloRadius
    )
    val tipFlare = Brush.radialGradient(
        0f to Color.White.copy(alpha = if (isDarkBar) 0.52f else 0.34f),
        0.34f to lerp(tint, Color.White, 0.68f).copy(alpha = if (isDarkBar) 0.32f else 0.20f),
        0.70f to lerp(tint, Color.White, 0.32f).copy(alpha = if (isDarkBar) 0.12f else 0.08f),
        1f to tint.copy(alpha = 0f),
        center = Offset.Zero, radius = haloRadius
    )
}

private class ScrubberTipVisual(
    artworkColor: Color?,
    isDarkBar: Boolean,
    thumbRadius: Float,
    auraRadius: Float,
    isDragging: Boolean
) {
    val aura: Brush = if (artworkColor != null) {
        val coreAlpha = if (isDragging) 0.76f else 0.62f
        val midAlpha = if (isDragging) 0.38f else 0.26f
        Brush.radialGradient(
            0f to Color.White.copy(alpha = coreAlpha),
            0.34f to lerp(artworkColor, Color.White, 0.60f).copy(alpha = midAlpha + 0.14f),
            0.66f to lerp(artworkColor, Color.White, 0.26f).copy(alpha = midAlpha * 0.55f),
            1f to artworkColor.copy(alpha = 0f),
            center = Offset.Zero,
            radius = auraRadius
        )
    } else if (isDarkBar) {
        Brush.radialGradient(
            0f to Color.White.copy(alpha = if (isDragging) 0.44f else 0.26f),
            0.60f to Color.White.copy(alpha = if (isDragging) 0.16f else 0.08f),
            1f to Color.White.copy(alpha = 0f),
            center = Offset.Zero,
            radius = auraRadius
        )
    } else {
        Brush.radialGradient(
            0f to Color.Black.copy(alpha = if (isDragging) 0.28f else 0.14f),
            1f to Color.Black.copy(alpha = 0f),
            center = Offset.Zero,
            radius = auraRadius
        )
    }

    val orb: Brush = if (artworkColor != null) {
        Brush.radialGradient(
            0f to Color.White,
            0.44f to lerp(artworkColor, Color.White, if (isDarkBar) 0.86f else 0.64f),
            0.78f to lerp(artworkColor, Color.White, if (isDarkBar) 0.50f else 0.28f),
            1f to lerp(artworkColor, Color.White, if (isDarkBar) 0.20f else 0.08f),
            center = Offset(-thumbRadius * 0.18f, -thumbRadius * 0.20f),
            radius = thumbRadius * 1.25f
        )
    } else if (isDarkBar) {
        Brush.radialGradient(
            0f to Color.White,
            0.72f to Color(0xFFFAFAFC),
            1f to Color(0xFFEBEFF5),
            center = Offset(-thumbRadius * 0.18f, -thumbRadius * 0.20f),
            radius = thumbRadius * 1.25f
        )
    } else {
        Brush.radialGradient(
            0f to Color(0xFF475569),
            0.55f to Color(0xFF1E293B),
            1f to Color(0xFF0F172A),
            center = Offset(-thumbRadius * 0.20f, -thumbRadius * 0.22f),
            radius = thumbRadius * 1.25f
        )
    }

    val glintCenter = Offset(-thumbRadius * 0.26f, -thumbRadius * 0.28f)
    val glintRadius = thumbRadius * 0.38f
    val glint: Brush = Brush.radialGradient(
        0f to Color.White.copy(alpha = if (isDarkBar || artworkColor != null) 0.88f else 0.45f),
        1f to Color.White.copy(alpha = 0f),
        center = glintCenter,
        radius = glintRadius
    )

    val rimColor: Color = when {
        artworkColor != null -> lerp(artworkColor, Color.White, 0.84f).copy(alpha = 0.72f)
        isDarkBar -> Color.White.copy(alpha = 0.65f)
        else -> Color.White.copy(alpha = 0.28f)
    }
}

private enum class ScrubberGesture { Press, Drag }

/**
 * Dynamic Wavy Scrubber Bar with Real-time Audio Visualizer Motion:
 * - Active progress renders as an animated traveling sine wave during playback.
 * - Gracefully flattens into a sleek smooth line when paused or scrubbing.
 * - Adapts to the album artwork's dominant vibrant color with a glossy glow and brighter luminous tip.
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
    artworkColor: Color? = null,
    artworkEndColor: Color? = artworkColor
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
        animationSpec = tween(280, easing = FastOutSlowInEasing),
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
        targetValue = if (isDragging) 1.32f else 1.0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 450f),
        label = "thumb_scale"
    )

    val resolvedActiveColor = barColor ?: if (isDark) Color.White else Color.Black
    val resolvedInactiveColor = inactiveBarColor ?: if (isDark) {
        Color.White.copy(alpha = 0.22f)
    } else {
        Color.Black.copy(alpha = 0.16f)
    }
    val isDarkBar = (0.299 * resolvedActiveColor.red + 0.587 * resolvedActiveColor.green + 0.114 * resolvedActiveColor.blue) > 0.50f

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
    val highlightWidth = with(density) { 88.dp.toPx() }
    val bloomWidth = trackStrokeWidth + with(density) { 5.5.dp.toPx() }
    val bloomStroke = remember(bloomWidth) { Stroke(width = bloomWidth, cap = StrokeCap.Round) }
    val glossWidth = with(density) { 1.8.dp.toPx() }
    val glossOffsetY = with(density) { -1.15.dp.toPx() }
    val glossStroke = remember(glossWidth) { Stroke(width = glossWidth, cap = StrokeCap.Round) }
    val tipColor = artworkEndColor ?: artworkColor
    val albumGlow = remember(artworkColor, tipColor, isDarkBar, highlightWidth, haloRadius) {
        if (artworkColor != null && tipColor != null) ScrubberGlow(artworkColor, tipColor, isDarkBar, highlightWidth, haloRadius)
        else null
    }
    val thumbRadius = with(density) { 7.dp.toPx() } * thumbScale
    val auraRadius = (thumbRadius + with(density) { if (artworkColor != null) 6.5.dp.toPx() else 5.dp.toPx() })
        .coerceAtMost(edgeInset - with(density) { 1.5.dp.toPx() })
    val tipVisual = remember(tipColor, isDarkBar, thumbRadius, auraRadius, isDragging) {
        ScrubberTipVisual(tipColor, isDarkBar, thumbRadius, auraRadius, isDragging)
    }
    val rimWidth = with(density) { 1.25.dp.toPx() }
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
            val trackStart = edgeInset.coerceAtMost(width / 2f)
            val trackWidth = (width - 2f * trackStart).coerceAtLeast(0f)
            // The existing wave frame redraws the clock and thumb together.
            val phase = wavePhase
            val currentFraction = if (isDragging) dragFraction else progress().coerceIn(0f, 1f)
            val activeWidth = trackWidth * currentFraction
            val thumbX = trackStart + activeWidth

            val waveAmplitudePx = animatedAmplitude.dp.toPx()
            val tipPulse = if (isPlaying && !isDragging) {
                0.94f + 0.06f * ((sin(phase) + 1f) * 0.5f)
            } else {
                1f
            }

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
                    // Reuse the shader until the played interval grows by a pixel.
                    val fillInset = size.width - ceil(activeWidth)
                    // Soft wide radiant light plume coming from the bright tip, safely bounded inside the canvas.
                    val clearance = minOf(thumbX - 2.dp.toPx(), width - thumbX - 2.dp.toPx()).coerceAtLeast(0f)
                    val flareScaleX = (clearance / haloRadius).coerceIn(1f, 1.75f)
                    scale(scaleX = flareScaleX, scaleY = 1.05f, pivot = Offset.Zero) {
                        drawCircle(albumGlow.tipFlare, radius = haloRadius * tipPulse, center = Offset.Zero)
                    }
                    drawCircle(albumGlow.halo, radius = haloRadius * tipPulse, center = Offset.Zero)
                    if (wave != null) {
                        drawPath(wave, albumGlow.bloom, style = bloomStroke)
                        inset(left = 0f, top = 0f, right = fillInset, bottom = 0f) {
                            drawPath(wave, albumGlow.fill, style = waveStroke)
                        }
                        translate(top = glossOffsetY) {
                            drawPath(wave, albumGlow.gloss, style = glossStroke)
                        }
                    } else {
                        drawLine(albumGlow.bloom, start, Offset.Zero, bloomWidth, StrokeCap.Round)
                        inset(left = 0f, top = 0f, right = fillInset, bottom = 0f) {
                            drawLine(albumGlow.fill, start, Offset.Zero, trackStrokeWidth, StrokeCap.Round)
                        }
                        drawLine(
                            brush = albumGlow.gloss,
                            start = Offset(-activeWidth, glossOffsetY),
                            end = Offset(0f, glossOffsetY),
                            strokeWidth = glossWidth,
                            cap = StrokeCap.Round
                        )
                    }
                } else if (wave != null) {
                    drawPath(wave, resolvedActiveColor, style = waveStroke)
                } else {
                    drawLine(resolvedActiveColor, start, Offset.Zero, trackStrokeWidth, StrokeCap.Round)
                }
            }

            // 3. Draw Glowy & Glossy Brighter Tip (no dark center dot)
            val rippleProgress = pressRipple.value
            val rippleTint = tipColor ?: resolvedActiveColor
            if (rippleProgress < 1f) drawCircle(
                color = rippleTint.copy(alpha = .24f * (1f - rippleProgress)),
                radius = (8f + 6f * rippleProgress).dp.toPx(),
                center = Offset(thumbX, thumbCenterY)
            )

            translate(left = thumbX, top = thumbCenterY) {
                // Outer ambient glow halo in vibrant album color
                if (glassEnabled || artworkColor != null) drawCircle(
                    brush = tipVisual.aura,
                    radius = auraRadius * tipPulse,
                    center = Offset.Zero
                )

                // Glossy luminous tip sphere (brighter white-hot center blending to vibrant album color)
                drawCircle(
                    brush = tipVisual.orb,
                    radius = thumbRadius,
                    center = Offset.Zero
                )

                // Crisp liquid-glass top-left specular sheen
                drawCircle(
                    brush = tipVisual.glint,
                    radius = tipVisual.glintRadius,
                    center = tipVisual.glintCenter
                )

                // Delicate luminous rim reflection
                if (glassEnabled) drawCircle(
                    color = tipVisual.rimColor,
                    radius = thumbRadius,
                    center = Offset.Zero,
                    style = rimStroke
                )
            }
        }
    }
}

/** Seeking and painting share the same inset track, including touches beyond its endpoints. */
internal fun scrubberFractionAt(x: Float, width: Float, inset: Float): Float {
    val start = inset.coerceAtMost(width / 2f)
    val span = width - 2f * start
    return if (span > 0f) ((x - start) / span).coerceIn(0f, 1f) else 0f
}
