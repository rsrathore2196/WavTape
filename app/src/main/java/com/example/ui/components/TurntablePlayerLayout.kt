package com.example.ui.components

import android.content.res.Configuration
import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.compose.ui.unit.Dp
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure geometry and angle/position conversion helpers for the turntable player.
 * All coordinates are expressed as fractions of the stage width so portrait,
 * landscape, tablet, and preview cards share exact mechanical proportions.
 */
internal object TurntableGeometry {
    const val RECORD_CENTER_X = 0.08f
    const val RECORD_CENTER_Y = 0.45f
    const val RECORD_DIAMETER = 1.56f
    const val RECORD_RADIUS = RECORD_DIAMETER / 2f
    const val LABEL_RATIO = 0.56f
    const val RUNOUT_RATIO = 0.625f
    const val GROOVE_OUTER_RATIO = 0.94f
    const val GROOVE_INNER_RATIO = LABEL_RATIO + 0.075f

    const val PIVOT_X = 0.895f
    const val PIVOT_Y = 0.115f
    const val ARM_LENGTH = 0.85f
    const val ARM_HEAD_BEND_DEG = 26f
    const val ARM_HEAD_LENGTH = 0.142f
    const val ARM_STYLUS_ALONG = 0.112f

    private const val BASE_CENTER_X = 0.885f
    private const val BASE_HALF_WIDTH = 0.098f
    private const val BASE_TOP = 0.02f
    private const val BASE_BOTTOM = 0.36f

    private val stylusReach = hypot(
        ARM_LENGTH + ARM_STYLUS_ALONG * cos(rad(ARM_HEAD_BEND_DEG)),
        ARM_STYLUS_ALONG * sin(rad(ARM_HEAD_BEND_DEG))
    )
    private val stylusOffsetDeg = deg(
        atan2(
            ARM_STYLUS_ALONG * sin(rad(ARM_HEAD_BEND_DEG)),
            ARM_LENGTH + ARM_STYLUS_ALONG * cos(rad(ARM_HEAD_BEND_DEG))
        )
    )

    val startDegrees: Float = tubeDegreesFor(GROOVE_OUTER_RATIO)
    val endDegrees: Float = tubeDegreesFor(GROOVE_INNER_RATIO)

    val baseLeft = BASE_CENTER_X - BASE_HALF_WIDTH
    val baseHalfWidth = BASE_HALF_WIDTH
    val baseTop = BASE_TOP
    val baseBottom = BASE_BOTTOM

    fun rad(degrees: Float): Float = Math.toRadians(degrees.toDouble()).toFloat()
    fun deg(radians: Float): Float = Math.toDegrees(radians.toDouble()).toFloat()

    /** Computes the arm tube angle (0° = right, 90° = down) placing the stylus at [radiusFraction]. */
    fun tubeDegreesFor(radiusFraction: Float): Float {
        val vx = RECORD_CENTER_X - PIVOT_X
        val vy = RECORD_CENTER_Y - PIVOT_Y
        val dist = hypot(vx, vy)
        val r = radiusFraction * RECORD_RADIUS
        val cosTurn = ((stylusReach * stylusReach + dist * dist - r * r) / (2f * stylusReach * dist))
            .coerceIn(-1f, 1f)
        val turn = acos(cosTurn)
        return deg(atan2(vy, vx)) - deg(turn) - stylusOffsetDeg
    }

    /** Maps playback position/duration into the valid tonearm sweep angle range. */
    fun angleFor(positionMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L) return startDegrees
        val fraction = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        return startDegrees + (endDegrees - startDegrees) * fraction
    }

    /** Maps a tonearm angle back into a playback timestamp in milliseconds. */
    fun positionMsFor(angleDegrees: Float, durationMs: Long): Long {
        if (durationMs <= 0L) return 0L
        val span = endDegrees - startDegrees
        if (abs(span) < 0.0001f) return 0L
        val fraction = ((angleDegrees - startDegrees) / span).coerceIn(0f, 1f)
        return (durationMs * fraction).toLong().coerceIn(0L, durationMs)
    }

    /** Stylus world coordinates inside a stage of width [unit]. */
    fun stylusOffset(pivot: Offset, tubeDegrees: Float, unit: Float): Offset {
        val totalRad = rad(tubeDegrees + stylusOffsetDeg)
        val reach = stylusReach * unit
        return Offset(pivot.x + cos(totalRad) * reach, pivot.y + sin(totalRad) * reach)
    }

    /** Degrees around [pivot] pointing toward [point] (screen space). */
    fun degreesOf(point: Offset, pivot: Offset): Float =
        deg(atan2(point.y - pivot.y, point.x - pivot.x))

    /** Checks whether [point] sits within [grabPx] of the tonearm shaft or headshell. */
    fun hitTestArm(point: Offset, pivot: Offset, tubeDegrees: Float, unit: Float, grabPx: Float): Boolean {
        val start = Offset(
            pivot.x + cos(rad(tubeDegrees)) * (0.06f * unit),
            pivot.y + sin(rad(tubeDegrees)) * (0.06f * unit)
        )
        val end = stylusOffset(pivot, tubeDegrees, unit)
        val ab = end - start
        val lenSq = ab.x * ab.x + ab.y * ab.y
        if (lenSq <= 0.0001f) return (point - pivot).getDistance() <= grabPx
        val t = (((point.x - start.x) * ab.x + (point.y - start.y) * ab.y) / lenSq).coerceIn(0f, 1f)
        val closest = Offset(start.x + ab.x * t, start.y + ab.y * t)
        return (point - closest).getDistance() <= grabPx
    }

    /** Checks whether [point] sits on the visible vinyl record face. */
    fun isOnDisc(point: Offset, unit: Float): Boolean {
        val center = Offset(RECORD_CENTER_X * unit, RECORD_CENTER_Y * unit)
        val r = RECORD_RADIUS * unit
        return (point - center).getDistance() <= r * 1.04f
    }

    fun stageWidth(maxWidth: Float, maxHeight: Float, isWide: Boolean): Float =
        if (isWide) minOf(maxWidth * 0.56f, maxHeight * 0.86f) else minOf(maxWidth, maxHeight * 0.72f)
}

private val VinylBaseBlack = Color(0xFF0A0A0B)
private val TrackGapFractions = floatArrayOf(0.695f, 0.775f, 0.855f, 0.92f)
private const val VINYL_SPIN_DEG_PER_SEC = 26f
private const val ARC_PEEK_DURATION_MS = 2_800L

private val BrushedAluminium = arrayOf(
    0.00f to Color(0xFF56595D),
    0.12f to Color(0xFF707378),
    0.32f to Color(0xFF8C8F94),
    0.52f to Color(0xFFA6A9AD),
    0.68f to Color(0xFFC4C7CB),
    0.78f to Color(0xFFDADCDF),
    0.88f to Color(0xFF9EA1A6),
    1.00f to Color(0xFF5E6166)
)
private val AnodisedDark = arrayOf(
    0.00f to Color(0xFF09090B),
    0.42f to Color(0xFF17181A),
    0.68f to Color(0xFF292B2E),
    0.80f to Color(0xFF3E4045),
    0.92f to Color(0xFF1E1F22),
    1.00f to Color(0xFF0D0D0F)
)
private val FingerLiftFinish = arrayOf(
    0.00f to Color(0xFF3C3E42),
    0.55f to Color(0xFF7D8085),
    0.78f to Color(0xFFAFB2B6),
    1.00f to Color(0xFF53565A)
)

private class MetalFinish(val lit: Color, val shade: Color, val edge: Color)
private val PivotMatte = MetalFinish(Color(0xFF2C2D31), Color(0xFF18191C), Color(0xFF0B0B0D))
private val CounterCap = MetalFinish(Color(0xFF33353A), Color(0xFF1B1C1F), Color(0xFF0C0C0F))
private val HeadshellFinish = MetalFinish(Color(0xFF37383E), Color(0xFF1F2024), Color(0xFF0E0E11))

private fun deterministicHash(index: Int): Float {
    val s = sin(index * 12.9898f + 78.233f) * 43758.547f
    return s - floor(s)
}

private fun vinylSheenBrush(center: Offset, peak: Float, power: Double, floorAlpha: Float = 0f): Brush {
    val steps = 120
    val stops = Array(steps + 1) { i ->
        val f = i / steps.toFloat()
        val c = abs(cos(f * 2.0 * PI)).let { Math.pow(it, power).toFloat() }
        f to Color.White.copy(alpha = floorAlpha + (peak - floorAlpha) * c)
    }
    return Brush.sweepGradient(*stops, center = center)
}

private fun vinylGrooveBands(center: Offset, radius: Float, from: Float, to: Float, bandPx: Float): Brush {
    val count = ((to - from) * radius / bandPx).toInt().coerceIn(12, 160)
    val stops = ArrayList<Pair<Float, Color>>(count + 3)
    stops += 0f to Color.Transparent
    for (i in 0..count) {
        val grain = deterministicHash(i)
        val wave = 0.5f + 0.5f * sin(i * 0.23f + 1.7f * sin(i * 0.043f))
        val dark = (0.04f + 0.16f * grain * grain + 0.13f * wave).coerceAtMost(0.38f)
        stops += (from + (to - from) * i / count) to Color.Black.copy(alpha = dark)
    }
    stops += 1f to Color.Transparent
    return Brush.radialGradient(*stops.toTypedArray(), center = center, radius = radius.coerceAtLeast(1f))
}

private fun vinylFineGrooves(center: Offset, periodPx: Float): Brush = Brush.radialGradient(
    0f to Color.Black.copy(alpha = 0f),
    0.5f to Color.Black.copy(alpha = 0.16f),
    1f to Color.Black.copy(alpha = 0f),
    center = center,
    radius = periodPx.coerceAtLeast(1f),
    tileMode = TileMode.Repeated
)

private fun DrawScope.drawVinylDisc(center: Offset, radius: Float, labelRatio: Float) {
    val runOut = (labelRatio + 0.048f).coerceAtMost(0.92f)
    val rimInner = 0.972f

    // Soft cast shadow behind the vinyl platter.
    for (i in 1..4) {
        val grow = radius * 0.015f * i
        drawCircle(
            color = Color.Black.copy(alpha = 0.12f),
            radius = radius + grow,
            center = center + Offset(radius * 0.018f, radius * 0.025f)
        )
    }

    drawCircle(VinylBaseBlack, radius, center)

    val bandRadius = (runOut + rimInner) / 2f * radius
    val bandStroke = Stroke(width = (rimInner - runOut) * radius)
    drawCircle(vinylSheenBrush(center, peak = 0.22f, power = 4.6, floorAlpha = 0.015f), bandRadius, center, style = bandStroke)
    drawCircle(vinylGrooveBands(center, radius, runOut, rimInner, bandPx = 2.4.dp.toPx()), bandRadius, center, style = bandStroke)
    drawCircle(vinylFineGrooves(center, maxOf(3f, 1.3.dp.toPx())), bandRadius, center, style = bandStroke)

    val gapStroke = maxOf(1.5f, radius * 0.005f)
    for (g in TrackGapFractions) {
        if (g < runOut + 0.02f || g > rimInner - 0.01f) continue
        drawCircle(Color.Black.copy(alpha = 0.45f), g * radius, center, style = Stroke(gapStroke))
        drawCircle(vinylSheenBrush(center, peak = 0.18f, power = 110.0), g * radius, center, style = Stroke(gapStroke * 0.55f))
    }

    drawCircle(
        vinylSheenBrush(center, peak = 0.07f, power = 80.0),
        (labelRatio + runOut) / 2f * radius,
        center,
        style = Stroke((runOut - labelRatio) * radius)
    )
    drawCircle(Color.Black.copy(alpha = 0.52f), runOut * radius, center, style = Stroke(maxOf(1f, radius * 0.003f)))

    // Outer lip catching subtle specular sheen.
    drawCircle(
        vinylSheenBrush(center, peak = 0.08f, power = 4.8),
        (rimInner + 1f) / 2f * radius,
        center,
        style = Stroke((1f - rimInner) * radius)
    )
    drawCircle(
        vinylSheenBrush(center, peak = 0.34f, power = 10.0, floorAlpha = 0.05f),
        radius * 0.991f,
        center,
        style = Stroke(maxOf(1f, radius * 0.0038f))
    )
    drawCircle(Color.Black.copy(alpha = 0.6f), radius - 0.8f, center, style = Stroke(1.6f))
}

private fun DrawScope.drawTonearmBase(unit: Float) {
    val left = TurntableGeometry.baseLeft * unit
    val top = TurntableGeometry.baseTop * unit
    val width = TurntableGeometry.baseHalfWidth * 2f * unit
    val height = (TurntableGeometry.baseBottom - TurntableGeometry.baseTop) * unit
    val corner = TurntableGeometry.baseHalfWidth * unit
    for (i in 1..4) {
        val grow = unit * 0.008f * i
        drawRoundRect(
            color = Color.Black.copy(alpha = 0.085f),
            topLeft = Offset(left - grow + unit * 0.008f, top - grow + unit * 0.018f),
            size = Size(width + grow * 2f, height + grow * 2f),
            cornerRadius = CornerRadius(corner + grow)
        )
    }
    drawRoundRect(
        brush = Brush.linearGradient(
            listOf(Color(0xFF1C1D20), Color(0xFF101113), Color(0xFF0A0B0D)),
            start = Offset(left, top),
            end = Offset(left + width, top + height)
        ),
        topLeft = Offset(left, top),
        size = Size(width, height),
        cornerRadius = CornerRadius(corner)
    )
    val hair = maxOf(1f, unit * 0.0018f)
    drawRoundRect(
        brush = Brush.linearGradient(
            listOf(Color.White.copy(alpha = 0.12f), Color.White.copy(alpha = 0.02f), Color.Transparent),
            start = Offset(left, top),
            end = Offset(left + width, top + height * 0.6f)
        ),
        topLeft = Offset(left + hair / 2f, top + hair / 2f),
        size = Size(width - hair, height - hair),
        cornerRadius = CornerRadius(corner),
        style = Stroke(hair)
    )
}

private fun DrawScope.drawCylinderPart(
    fromX: Float,
    toX: Float,
    halfHeight: Float,
    stops: Array<Pair<Float, Color>>,
    silhouette: Boolean,
    round: Float = 0f
) {
    val brush = if (silhouette) SolidColor(Color.Black)
    else Brush.verticalGradient(*stops, startY = -halfHeight, endY = halfHeight)
    drawRoundRect(
        brush = brush,
        topLeft = Offset(fromX, -halfHeight),
        size = Size((toX - fromX).coerceAtLeast(1f), halfHeight * 2f),
        cornerRadius = CornerRadius(round)
    )
}

private fun DrawScope.drawMachinedBlock(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    corner: Float,
    depth: Float,
    finish: MetalFinish,
    silhouette: Boolean,
    hair: Float
) {
    val w = (right - left).coerceAtLeast(1f)
    val h = (bottom - top).coerceAtLeast(1f)
    if (silhouette) {
        drawRoundRect(Color.Black, Offset(left, top), Size(w, h), CornerRadius(corner))
        return
    }
    drawRoundRect(finish.edge, Offset(left, top + depth * 0.45f), Size(w, h), CornerRadius(corner))
    drawRoundRect(
        brush = Brush.linearGradient(listOf(finish.lit, finish.shade), Offset(left, top), Offset(right, bottom)),
        topLeft = Offset(left, top),
        size = Size(w, h),
        cornerRadius = CornerRadius(corner)
    )
    drawRoundRect(
        brush = Brush.linearGradient(
            listOf(Color.White.copy(alpha = 0.14f), Color.Transparent),
            start = Offset(left, top),
            end = Offset(right, bottom)
        ),
        topLeft = Offset(left + hair * 0.5f, top + hair * 0.5f),
        size = Size((w - hair).coerceAtLeast(1f), (h - hair).coerceAtLeast(1f)),
        cornerRadius = CornerRadius(corner),
        style = Stroke(hair)
    )
}

private fun DrawScope.drawTonearmAssembly(pivot: Offset, degrees: Float, unit: Float, silhouette: Boolean) {
    val hair = maxOf(1f, unit * 0.0014f)
    val armLen = TurntableGeometry.ARM_LENGTH
    val headLen = TurntableGeometry.ARM_HEAD_LENGTH
    withTransform({
        translate(pivot.x, pivot.y)
        rotate(degrees, Offset.Zero)
    }) {
        val tubeHalf = 0.015f * unit
        val tubeFrom = 0.088f * unit
        val tubeTo = (armLen - 0.05f) * unit
        drawCylinderPart(tubeFrom, tubeTo, tubeHalf, BrushedAluminium, silhouette)
        if (!silhouette) {
            val ao = 0.024f * unit
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Black.copy(alpha = 0.52f),
                    1f to Color.Transparent,
                    startX = tubeFrom,
                    endX = tubeFrom + ao
                ),
                topLeft = Offset(tubeFrom, -tubeHalf),
                size = Size(ao, tubeHalf * 2f)
            )
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.Transparent,
                    1f to Color.Black.copy(alpha = 0.48f),
                    startX = tubeTo - ao,
                    endX = tubeTo
                ),
                topLeft = Offset(tubeTo - ao, -tubeHalf),
                size = Size(ao, tubeHalf * 2f)
            )
        }
        drawCylinderPart((armLen - 0.055f) * unit, (armLen + 0.004f) * unit, 0.0185f * unit, AnodisedDark, silhouette, 0.003f * unit)
        drawCylinderPart(0.032f * unit, 0.098f * unit, 0.0195f * unit, AnodisedDark, silhouette, 0.003f * unit)
        if (!silhouette) {
            for (x in floatArrayOf((armLen - 0.055f) * unit, 0.098f * unit)) {
                drawLine(Color.White.copy(alpha = 0.16f), Offset(x, -0.016f * unit), Offset(x, 0.016f * unit), strokeWidth = hair)
            }
        }
        drawMachinedBlock(-0.052f * unit, -0.058f * unit, 0.042f * unit, 0.088f * unit, 0.012f * unit, 0.011f * unit, PivotMatte, silhouette, hair)
        if (!silhouette) {
            drawLine(Color.Black.copy(alpha = 0.55f), Offset(-0.006f * unit, -0.046f * unit), Offset(-0.006f * unit, 0.085f * unit), strokeWidth = hair * 1.4f)
            drawLine(Color.White.copy(alpha = 0.08f), Offset(-0.009f * unit, -0.046f * unit), Offset(-0.009f * unit, 0.085f * unit), strokeWidth = hair)
        }
        drawMachinedBlock(-0.098f * unit, -0.026f * unit, -0.04f * unit, 0.058f * unit, 0.01f * unit, 0.008f * unit, CounterCap, silhouette, hair)
        if (!silhouette) {
            for (k in 1..3) {
                val x = (-0.09f + k * 0.012f) * unit
                drawLine(Color.Black.copy(alpha = 0.35f), Offset(x, -0.016f * unit), Offset(x, 0.054f * unit), strokeWidth = hair)
            }
        }
        withTransform({
            translate(armLen * unit, 0f)
            rotate(TurntableGeometry.ARM_HEAD_BEND_DEG, Offset.Zero)
        }) {
            drawLine(
                brush = if (silhouette) SolidColor(Color.Black) else Brush.linearGradient(
                    *FingerLiftFinish,
                    start = Offset(0.104f * unit, 0f),
                    end = Offset(0.130f * unit, 0f)
                ),
                start = Offset(0.110f * unit, -0.024f * unit),
                end = Offset(0.125f * unit, -0.066f * unit),
                strokeWidth = 0.0105f * unit,
                cap = StrokeCap.Round
            )
            drawMachinedBlock(-0.014f * unit, -0.032f * unit, headLen * unit, 0.032f * unit, 0.009f * unit, 0.008f * unit, HeadshellFinish, silhouette, hair)
            if (!silhouette) {
                drawLine(Color.Black.copy(alpha = 0.5f), Offset(0.014f * unit, -0.022f * unit), Offset(0.014f * unit, 0.03f * unit), strokeWidth = hair)
            }
        }
    }
}

/** Vertical stack of translucent pill buttons shared by Turntable and Poster layouts. */
@Composable
internal fun TranslucentTransportPillStack(
    isFavorite: Boolean,
    isPlaying: Boolean,
    isLoading: Boolean,
    onToggleFavorite: () -> Unit,
    onSkipPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    modifier: Modifier = Modifier,
    preview: Boolean = false
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(11.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        TransportPillButton(
            onClick = onToggleFavorite,
            enabled = !preview,
            modifier = Modifier.testTag("alt_player_favorite_button")
        ) {
            Icon(
                imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = if (isFavorite) "Remove favorite" else "Favorite",
                tint = Color.White.copy(alpha = if (isFavorite) 1f else 0.88f),
                modifier = Modifier.size(21.dp)
            )
        }
        TransportPillButton(
            onClick = onSkipPrevious,
            enabled = !preview,
            modifier = Modifier.testTag("alt_player_previous_button")
        ) {
            Icon(
                imageVector = Icons.Rounded.FastRewind,
                contentDescription = "Previous",
                tint = Color.White,
                modifier = Modifier.size(23.dp)
            )
        }
        TransportPillButton(
            onClick = onPlayPause,
            enabled = !preview,
            modifier = Modifier.testTag("alt_player_play_pause_button")
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    color = Color.White,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp)
                )
            } else {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = Color.White,
                    modifier = Modifier.size(25.dp)
                )
            }
        }
        TransportPillButton(
            onClick = onSkipNext,
            enabled = !preview,
            modifier = Modifier.testTag("alt_player_next_button")
        ) {
            Icon(
                imageVector = Icons.Rounded.FastForward,
                contentDescription = "Next",
                tint = Color.White,
                modifier = Modifier.size(23.dp)
            )
        }
    }
}

@Composable
private fun TransportPillButton(
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    width: Dp = 58.dp,
    height: Dp = 42.dp,
    content: @Composable () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.91f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 500f),
        label = "pill_press_scale"
    )
    Box(
        modifier = modifier
            .size(width = width, height = height)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(percent = 50))
            .background(Color.White.copy(alpha = if (pressed && enabled) 0.19f else 0.11f))
            .border(0.7.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(percent = 50))
            .then(
                if (enabled) Modifier.clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick
                ) else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

/**
 * Full-screen Turntable player presentation powered by WavTape's existing playback state,
 * palette colors, artwork request, and options menu.
 */
@Composable
internal fun TurntablePlayerLayout(
    track: MusicTrack,
    uiState: PlayerUiState,
    artworkRequest: ImageRequest,
    displayedQuality: String,
    artistLabel: String,
    topColor: State<Color>,
    bottomColor: State<Color>,
    lyrics: TrackLyrics?,
    lyricsOffsetMs: Int,
    currentPositionProvider: () -> Long,
    trackDurationProvider: () -> Long,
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
    onOpenLyricsPreview: (() -> Unit)? = null
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val isWide = configuration.screenWidthDp >= 560 || isLandscape
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 16)

    // Smooth vinyl rotation — pauses cleanly at the current angle and resumes seamlessly.
    val rotationDeg = remember { mutableFloatStateOf(0f) }
    val lastFrameNanos = remember { mutableLongStateOf(0L) }
    val spinning = uiState.isPlaying && isScreenVisible && !preview
    LaunchedEffect(spinning) {
        if (!spinning) {
            lastFrameNanos.longValue = 0L
            return@LaunchedEffect
        }
        while (isActive) {
            withInfiniteAnimationFrameNanos { frameNanos ->
                val prev = lastFrameNanos.longValue
                lastFrameNanos.longValue = frameNanos
                if (prev != 0L) {
                    val dtSec = ((frameNanos - prev) / 1e9f).coerceIn(0f, 0.05f)
                    rotationDeg.floatValue = (rotationDeg.floatValue + dtSec * VINYL_SPIN_DEG_PER_SEC) % 360f
                }
            }
        }
    }

    // Tonearm position synchronized with real playback progress.
    val armAngle = remember { Animatable(TurntableGeometry.startDegrees) }
    val armHeld = remember { Animatable(0f) }
    val arcPeek = remember { Animatable(0f) }
    val arcGrow = remember { Animatable(0f) }
    val dragging = remember { booleanArrayOf(false) }
    val scrubMs = remember { mutableLongStateOf(-1L) }
    val currentPositionMs = remember { mutableLongStateOf(currentPositionProvider().coerceAtLeast(0L)) }
    val currentDurationMs = remember { mutableLongStateOf(trackDurationProvider().coerceAtLeast(0L)) }

    LaunchedEffect(track.id, uiState.isPlaying, isScreenVisible, preview) {
        if (preview) {
            val dur = trackDurationProvider().coerceAtLeast(0L)
            val pos = currentPositionProvider().coerceAtLeast(0L)
            currentPositionMs.longValue = pos
            currentDurationMs.longValue = dur
            armAngle.snapTo(TurntableGeometry.angleFor(pos, dur))
            return@LaunchedEffect
        }
        if (!isScreenVisible) return@LaunchedEffect
        if (uiState.isPlaying) {
            launch {
                if (arcPeek.value < 0.05f) arcGrow.snapTo(0f)
                launch { arcPeek.animateTo(1f, tween(220)) }
                arcGrow.animateTo(1f, tween(680, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)))
                delay(ARC_PEEK_DURATION_MS)
                arcPeek.animateTo(0f, tween(420))
            }
        }
        while (isActive) {
            val dur = trackDurationProvider().coerceAtLeast(0L)
            val pos = currentPositionProvider().coerceAtLeast(0L)
            currentDurationMs.longValue = dur
            if (!dragging[0]) {
                currentPositionMs.longValue = pos
                val target = TurntableGeometry.angleFor(pos, dur)
                if (abs(target - armAngle.value) > 1.5f) {
                    launch { armAngle.animateTo(target, spring(dampingRatio = 0.88f, stiffness = 120f)) }
                } else if (!armAngle.isRunning) {
                    armAngle.snapTo(target)
                }
            }
            delay(if (uiState.isPlaying) 120L else 350L)
        }
    }

    val currentLyricLine by remember(lyrics, lyricsOffsetMs) {
        derivedStateOf {
            val lines = lyrics?.lines.orEmpty()
            if (lines.isEmpty()) ""
            else if (lyrics?.isSynced == true) {
                val eff = (currentPositionMs.longValue - lyricsOffsetMs).coerceAtLeast(0L)
                lines.lastOrNull { eff >= it.timestampMs }?.text.orEmpty()
            } else {
                lines.first().text
            }
        }
    }

    val softShadow = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val shadowBlur = remember(density, softShadow) {
        if (softShadow) with(density) { BlurEffect(5.dp.toPx(), 5.dp.toPx(), TileMode.Clamp) } else null
    }
    val labelStyle = remember {
        TextStyle(color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
    }
    val latestOnSeek by rememberUpdatedState(onSeekTo)
    val latestDurationProvider by rememberUpdatedState(trackDurationProvider)

    // Dark warm artwork-adaptive background matching the Turntable presentation.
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
                                red = (top.red * 0.24f + 0.04f).coerceIn(0f, 1f),
                                green = (top.green * 0.20f + 0.03f).coerceIn(0f, 1f),
                                blue = (top.blue * 0.18f + 0.03f).coerceIn(0f, 1f),
                                alpha = 1f
                            ),
                            Color(
                                red = (bottom.red * 0.18f + 0.05f).coerceIn(0f, 1f),
                                green = (bottom.green * 0.14f + 0.04f).coerceIn(0f, 1f),
                                blue = (bottom.blue * 0.12f + 0.03f).coerceIn(0f, 1f),
                                alpha = 1f
                            ),
                            Color(0xFF0A0908)
                        )
                    )
                )
            }
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .then(
                    if (isLandscape) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    else Modifier
                )
        ) {
            val stageW = TurntableGeometry.stageWidth(
                maxWidth = constraints.maxWidth.toFloat(),
                maxHeight = constraints.maxHeight.toFloat(),
                isWide = isWide
            )
            val stageWDp = with(density) { stageW.toDp() }
            val recordCenter = Offset(TurntableGeometry.RECORD_CENTER_X * stageW, TurntableGeometry.RECORD_CENTER_Y * stageW)
            val recordRadius = TurntableGeometry.RECORD_RADIUS * stageW
            val labelDiameterDp = with(density) { (recordRadius * TurntableGeometry.LABEL_RATIO * 2f).toDp() }
            val pivot = Offset(TurntableGeometry.PIVOT_X * stageW, TurntableGeometry.PIVOT_Y * stageW)
            val stageHeightPx = (stageW * 1.12f).coerceAtMost(constraints.maxHeight.toFloat() * if (isWide) 0.96f else 0.72f)
            val stageHeightDp = with(density) { stageHeightPx.toDp() }

            val holdGuard = LocalPlayerHoldGuard.current

            // Interactive turntable stage (vinyl platter + rotating artwork label + tonearm + seek arc).
            Box(
                modifier = Modifier
                    .width(stageWDp)
                    .height(stageHeightDp)
                    .offset(y = if (isWide) 8.dp else 20.dp)
                    .align(if (isWide) Alignment.CenterStart else Alignment.TopStart)
                    .testTag("turntable_stage")
                    .then(
                        if (preview) Modifier
                        else Modifier.pointerInput(track.id, holdGuard) {
                            val grabPx = 28.dp.toPx()
                            val slop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val w = size.width.toFloat()
                                val localPivot = Offset(TurntableGeometry.PIVOT_X * w, TurntableGeometry.PIVOT_Y * w)
                                val hitArm = TurntableGeometry.hitTestArm(down.position, localPivot, armAngle.value, w, grabPx)
                                val hitDisc = TurntableGeometry.isOnDisc(down.position, w)
                                if (!hitArm && !hitDisc) return@awaitEachGesture

                                val claim = holdGuard
                                var claimed = false
                                var startedDrag = false
                                try {
                                    if (claim != null) {
                                        claim.acquire()
                                        claimed = true
                                    }
                                    if (hitArm) {
                                        // Consume immediately so holding the tonearm never opens the style selector or minimizes.
                                        down.consume()
                                    }
                                    val dur = latestDurationProvider()
                                    if (dur <= 0L) {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                            if (!change.pressed) break
                                            if (hitArm) change.consume()
                                        }
                                        return@awaitEachGesture
                                    }
                                    val startAngle = armAngle.value
                                    if (!hitArm) {
                                        // Preserve taps and vertical swipe-down-to-minimize over the vinyl face
                                        // while holding the guard against stationary long-press selector triggers.
                                        while (true) {
                                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                                            if (!change.pressed || change.isConsumed) return@awaitEachGesture
                                            val delta = change.position - down.position
                                            if (delta.getDistance() < slop) continue
                                            if (abs(delta.x) <= abs(delta.y)) return@awaitEachGesture
                                            change.consume()
                                            break
                                        }
                                    }
                                    startedDrag = true
                                    dragging[0] = true
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    scope.launch { armAngle.stop() }
                                    scope.launch { armHeld.animateTo(1f, tween(160)) }
                                    val grabOffset = armAngle.value - TurntableGeometry.degreesOf(down.position, localPivot)
                                    var lastTick = -1L
                                    scrubMs.longValue = TurntableGeometry.positionMsFor(armAngle.value, dur)
                                    currentPositionMs.longValue = scrubMs.longValue

                                    val completed = drag(down.id) { change ->
                                        change.consume()
                                        val raw = if (hitArm) {
                                            TurntableGeometry.degreesOf(change.position, localPivot) + grabOffset
                                        } else {
                                            startAngle + (change.position.x - down.position.x) / w *
                                                (TurntableGeometry.endDegrees - TurntableGeometry.startDegrees)
                                        }
                                        val minA = minOf(TurntableGeometry.startDegrees, TurntableGeometry.endDegrees)
                                        val maxA = maxOf(TurntableGeometry.startDegrees, TurntableGeometry.endDegrees)
                                        val clamped = raw.coerceIn(minA, maxA)
                                        scope.launch { armAngle.snapTo(clamped) }
                                        val targetMs = TurntableGeometry.positionMsFor(clamped, dur)
                                        scrubMs.longValue = targetMs
                                        currentPositionMs.longValue = targetMs
                                        val tick = targetMs / 10_000L
                                        if (tick != lastTick) {
                                            if (lastTick >= 0L) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            lastTick = tick
                                        }
                                    }

                                    if (completed && scrubMs.longValue >= 0L) {
                                        latestOnSeek(scrubMs.longValue.coerceIn(0L, (dur - 1L).coerceAtLeast(0L)))
                                    }
                                } finally {
                                    if (claimed) claim?.release()
                                    if (startedDrag) {
                                        dragging[0] = false
                                        scope.launch {
                                            delay(420L)
                                            armHeld.animateTo(0f, tween(300))
                                            if (!dragging[0]) scrubMs.longValue = -1L
                                        }
                                    }
                                }
                            }
                        }
                    )
            ) {
                // Stationary vinyl disc with realistic grooves & overhead sheen.
                Canvas(Modifier.fillMaxSize()) {
                    drawVinylDisc(recordCenter, recordRadius, TurntableGeometry.LABEL_RATIO)
                }

                // Rotating circular album artwork inside the vinyl center label.
                Box(
                    modifier = Modifier
                        .size(labelDiameterDp)
                        .offset {
                            val half = labelDiameterDp.toPx() / 2f
                            IntOffset((recordCenter.x - half).roundToInt(), (recordCenter.y - half).roundToInt())
                        }
                        .graphicsLayer {
                            rotationZ = rotationDeg.floatValue
                            clip = true
                            shape = CircleShape
                        }
                        .background(Color(0xFF1A1A1D), CircleShape),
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
                            tint = Color.White.copy(alpha = 0.45f),
                            modifier = Modifier.size(48.dp)
                        )
                    }
                    // Center spindle hole detail.
                    Canvas(Modifier.fillMaxSize()) {
                        val c = Offset(size.width / 2f, size.height / 2f)
                        drawCircle(Color.Black.copy(alpha = 0.45f), size.minDimension * 0.042f, c)
                        drawCircle(Color(0xFF18181B), size.minDimension * 0.032f, c)
                        drawCircle(Color.White.copy(alpha = 0.16f), size.minDimension * 0.032f, c, style = Stroke(1.dp.toPx()))
                    }
                }

                // Tonearm mounting base.
                Canvas(Modifier.fillMaxSize()) {
                    drawTonearmBase(stageW)
                }

                // Tonearm soft shadow (lifts & softens while dragged).
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(
                                TurntableGeometry.PIVOT_X,
                                if (size.height > 0f) pivot.y / size.height else 0.1f
                            )
                            rotationZ = armAngle.value - TurntableGeometry.startDegrees
                            val shift = stageW * (0.012f + 0.024f * armHeld.value)
                            translationX = shift * 0.55f
                            translationY = shift * 1.1f
                            alpha = (if (softShadow) 0.78f else 0.40f) - 0.18f * armHeld.value
                            renderEffect = shadowBlur
                        }
                        .drawBehind {
                            drawTonearmAssembly(pivot, TurntableGeometry.startDegrees, stageW, silhouette = true)
                        }
                )

                // Tonearm assembly rotating cleanly around the pivot.
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(
                                TurntableGeometry.PIVOT_X,
                                if (size.height > 0f) pivot.y / size.height else 0.1f
                            )
                            rotationZ = armAngle.value - TurntableGeometry.startDegrees
                            val s = 1f + 0.012f * armHeld.value
                            scaleX = s
                            scaleY = s
                        }
                        .drawBehind {
                            drawTonearmAssembly(pivot, TurntableGeometry.startDegrees, stageW, silhouette = false)
                        }
                )

                // Curved playback progress arc hugging the stylus sweep path.
                Canvas(
                    Modifier
                        .fillMaxSize()
                        .testTag("turntable_progress_arc")
                ) {
                    val dur = currentDurationMs.longValue
                    val pos = if (scrubMs.longValue >= 0L) scrubMs.longValue else currentPositionMs.longValue
                    val frac = if (dur > 0L) (pos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
                    val arcVisibility = maxOf(0.55f, maxOf(armHeld.value, arcPeek.value))
                    val arcRadius = hypot(
                        TurntableGeometry.stylusOffset(pivot, TurntableGeometry.startDegrees, stageW).x - pivot.x,
                        TurntableGeometry.stylusOffset(pivot, TurntableGeometry.startDegrees, stageW).y - pivot.y
                    ) * 1.015f
                    val stylusStart = TurntableGeometry.stylusOffset(pivot, TurntableGeometry.startDegrees, stageW)
                    val stylusEnd = TurntableGeometry.stylusOffset(pivot, TurntableGeometry.endDegrees, stageW)
                    val aStart = TurntableGeometry.degreesOf(stylusStart, pivot)
                    val aEnd = TurntableGeometry.degreesOf(stylusEnd, pivot)
                    val sweep = aEnd - aStart
                    val grow = if (armHeld.value > 0.05f) 1f else arcGrow.value.coerceIn(0.35f, 1f)
                    val strokeW = (2.5f + armHeld.value * 1.5f).dp.toPx()

                    val arcTopLeft = Offset(pivot.x - arcRadius, pivot.y - arcRadius)
                    val arcSize = Size(arcRadius * 2f, arcRadius * 2f)
                    drawArc(
                        color = Color.White.copy(alpha = 0.28f * arcVisibility),
                        startAngle = aStart,
                        sweepAngle = sweep * grow,
                        useCenter = false,
                        topLeft = arcTopLeft,
                        size = arcSize,
                        style = Stroke(width = strokeW, cap = StrokeCap.Round)
                    )
                    if (frac > 0.002f) {
                        drawArc(
                            color = Color.White.copy(alpha = 0.94f * arcVisibility),
                            startAngle = aStart,
                            sweepAngle = sweep * frac,
                            useCenter = false,
                            topLeft = arcTopLeft,
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round)
                        )
                    }
                    // Glowing stylus thumb dot on the arc.
                    val thumbDeg = aStart + sweep * frac
                    val thumbRad = TurntableGeometry.rad(thumbDeg)
                    val thumbPos = Offset(pivot.x + cos(thumbRad) * arcRadius, pivot.y + sin(thumbRad) * arcRadius)
                    drawCircle(Color.White.copy(alpha = arcVisibility), (3.6f + armHeld.value * 1.5f).dp.toPx(), thumbPos)

                    // Time labels positioned cleanly at both ends of the arc.
                    if (!preview && dur > 0L) {
                        val posText = measurer.measure(formatTime(pos), style = labelStyle)
                        val durText = measurer.measure(formatTime(dur), style = labelStyle)
                        val startPt = Offset(pivot.x + cos(TurntableGeometry.rad(aStart - 2.5f)) * (arcRadius + 18.dp.toPx()), pivot.y + sin(TurntableGeometry.rad(aStart - 2.5f)) * (arcRadius + 18.dp.toPx()))
                        val endPt = Offset(pivot.x + cos(TurntableGeometry.rad(aEnd + 4.5f)) * (arcRadius + 14.dp.toPx()), pivot.y + sin(TurntableGeometry.rad(aEnd + 4.5f)) * (arcRadius + 14.dp.toPx()))
                        drawText(
                            posText,
                            topLeft = Offset(
                                (startPt.x - posText.size.width / 2f).coerceIn(4.dp.toPx(), size.width - posText.size.width - 4.dp.toPx()),
                                (startPt.y - posText.size.height / 2f).coerceIn(4.dp.toPx(), size.height - posText.size.height - 4.dp.toPx())
                            ),
                            alpha = arcVisibility
                        )
                        drawText(
                            durText,
                            topLeft = Offset(
                                (endPt.x - durText.size.width / 2f).coerceIn(4.dp.toPx(), size.width - durText.size.width - 4.dp.toPx()),
                                (endPt.y - durText.size.height / 2f).coerceIn(4.dp.toPx(), size.height - durText.size.height - 4.dp.toPx())
                            ),
                            alpha = arcVisibility
                        )
                    }
                }
            }

            // Subtle top drag pill handle.
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .size(width = 88.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.55f))
            )

            // Controls, title/quality metadata & lyric peek.
            if (isWide) {
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width((maxWidth - stageWDp * 0.72f).coerceAtLeast(240.dp))
                        .padding(end = 28.dp, top = 24.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.Bottom,
                    horizontalAlignment = Alignment.End
                ) {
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
                    Spacer(Modifier.height(22.dp))
                    TurntableTrackMetadataRow(
                        track = track,
                        artistLabel = artistLabel,
                        displayedQuality = displayedQuality,
                        preview = preview,
                        onOpenMenu = onOpenMenu,
                        menuContent = menuContent
                    )
                    if (currentLyricLine.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        TurntableLyricPeekCard(currentLyricLine, onOpenLyricsPreview, preview)
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TranslucentTransportPillStack(
                        isFavorite = uiState.isFavorite,
                        isPlaying = uiState.isPlaying,
                        isLoading = uiState.isLoading,
                        onToggleFavorite = { onToggleFavorite(track) },
                        onSkipPrevious = onSkipPrevious,
                        onPlayPause = onPlayPause,
                        onSkipNext = onSkipNext,
                        preview = preview,
                        modifier = Modifier.align(Alignment.End)
                    )
                    TurntableTrackMetadataRow(
                        track = track,
                        artistLabel = artistLabel,
                        displayedQuality = displayedQuality,
                        preview = preview,
                        onOpenMenu = onOpenMenu,
                        menuContent = menuContent
                    )
                    if (currentLyricLine.isNotBlank()) {
                        TurntableLyricPeekCard(currentLyricLine, onOpenLyricsPreview, preview)
                    }
                }
            }
        }
    }
}

@Composable
private fun TurntableTrackMetadataRow(
    track: MusicTrack,
    artistLabel: String,
    displayedQuality: String,
    preview: Boolean,
    onOpenMenu: () -> Unit,
    menuContent: @Composable () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.11f))
                    .border(0.7.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                    .testTag("turntable_options_button")
                    .then(if (!preview) Modifier.clickable(onClick = onOpenMenu) else Modifier),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = "Player options",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
            if (!preview) menuContent()
        }
        Column(Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = localizedCatalogText(track.cleanTitle),
                    color = Color.White,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 23.sp
                    ),
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .basicMarquee(iterations = if (preview) 0 else Int.MAX_VALUE, initialDelayMillis = 1000)
                )
                if (displayedQuality.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .border(0.8.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = displayedQuality,
                            color = Color.White.copy(alpha = 0.86f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
            Text(
                text = localizedCatalogText(artistLabel),
                color = Color.White.copy(alpha = 0.65f),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TurntableLyricPeekCard(
    line: String,
    onClick: (() -> Unit)?,
    preview: Boolean
) {
    val interactive = !preview && onClick != null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .border(0.7.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
            .testTag("turntable_lyric_peek")
            .then(if (interactive) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = line,
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (interactive) {
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowUp,
                contentDescription = "Open lyrics",
                tint = Color.White.copy(alpha = 0.58f),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
