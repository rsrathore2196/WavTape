package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.playback.EQ_MAX_GAIN_DB
import com.example.playback.EqPreset
import com.example.playback.MAX_EQ_PRESET_NAME_LENGTH
import com.example.playback.cleanEqPresetName
import com.example.playback.eqBandCategory
import com.example.playback.eqBandLabel
import com.example.playback.eqPresetNameProblem
import com.example.playback.nextEqPresetName
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.accentBrush
import com.example.ui.theme.accentIconTint
import com.example.ui.theme.accentTextStyle
import com.example.ui.theme.onAccentIconGradient
import com.example.ui.theme.rememberAccentLabel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private const val EQ_FADER_STEP_DB = 0.1f
private const val EQ_FADER_SNAP_DB = 0.2f

/**
 * Live dynamic cubic Bézier spline visualizer for the 15-band frequency response curve.
 */
@Composable
internal fun EqualizerCurveGraph(
    gains: FloatArray,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    graphHeight: Dp = 126.dp
) {
    val appColors = LocalAppColors.current
    val curveGradient = rememberAccentLabel(appColors.inputBackground)
    val curveBrush = remember(curveGradient) { curveGradient.brush() }
    val mutedPointBrush = remember(curveGradient) { curveGradient.brush(alpha = 0.65f) }
    val mutedColor = appColors.textMuted
    val disabledCurveBrush = remember(mutedColor) { SolidColor(mutedColor.copy(alpha = 0.45f)) }
    val disabledPointBrush = remember(mutedColor) { SolidColor(mutedColor.copy(alpha = 0.35f)) }
    val outlineColor = appColors.cardBorder.copy(alpha = 0.65f)
    val gridColor = appColors.dividerColor.copy(alpha = 0.55f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(graphHeight)
            .clip(RoundedCornerShape(18.dp))
            .background(appColors.inputBackground)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val paddingX = 12.dp.toPx()
            val rightInset = 32.dp.toPx()
            val availableW = (w - paddingX - rightInset).coerceAtLeast(1f)
            val baselineY = h / 2f
            val maxDbPx = (h - 20.dp.toPx()) / 2f
            val topY = baselineY - maxDbPx
            val bottomY = baselineY + maxDbPx

            // 0 dB center baseline
            drawLine(
                color = if (enabled) outlineColor else outlineColor.copy(alpha = 0.3f),
                start = Offset(paddingX, baselineY),
                end = Offset(paddingX + availableW, baselineY),
                strokeWidth = 1.4.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
            )
            // +8 dB guide
            drawLine(
                color = gridColor,
                start = Offset(paddingX, topY),
                end = Offset(paddingX + availableW, topY),
                strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f), 0f)
            )
            // -8 dB guide
            drawLine(
                color = gridColor,
                start = Offset(paddingX, bottomY),
                end = Offset(paddingX + availableW, bottomY),
                strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f), 0f)
            )

            if (gains.isEmpty()) return@Canvas

            val count = gains.size
            val stepX = availableW / (count - 1).coerceAtLeast(1)
            val points = List(count) { i ->
                val x = paddingX + i * stepX
                val gain = if (enabled) gains[i].coerceIn(-EQ_MAX_GAIN_DB, EQ_MAX_GAIN_DB) else 0f
                val y = baselineY - (gain / EQ_MAX_GAIN_DB) * maxDbPx
                Offset(x, y)
            }

            val path = Path()
            val fillPath = Path()
            path.moveTo(points.first().x, points.first().y)
            fillPath.moveTo(points.first().x, baselineY)
            fillPath.lineTo(points.first().x, points.first().y)

            for (i in 0 until points.lastIndex) {
                val p0 = points[i]
                val p1 = points[i + 1]
                val midX = p0.x + (p1.x - p0.x) * 0.5f
                path.cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
                fillPath.cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
            }
            fillPath.lineTo(points.last().x, baselineY)
            fillPath.close()

            if (enabled) {
                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            curveGradient.start.copy(alpha = 0.34f),
                            curveGradient.end.copy(alpha = 0.06f),
                            Color.Transparent
                        ),
                        startY = topY,
                        endY = bottomY
                    )
                )
            }

            drawPath(
                path = path,
                brush = if (enabled) curveBrush else disabledCurveBrush,
                style = Stroke(
                    width = 2.8.dp.toPx(),
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )

            for (p in points) {
                val moved = abs(p.y - baselineY) > 2f && enabled
                drawCircle(
                    brush = when {
                        moved -> curveBrush
                        enabled -> mutedPointBrush
                        else -> disabledPointBrush
                    },
                    radius = if (moved) 4.dp.toPx() else 2.6.dp.toPx(),
                    center = p
                )
                if (moved) {
                    drawCircle(
                        color = Color.White,
                        radius = 1.8.dp.toPx(),
                        center = p
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxHeight()
                .align(Alignment.CenterEnd)
                .padding(end = 2.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.End
        ) {
            Text("+8dB", fontSize = 9.sp, fontWeight = FontWeight.Bold, style = accentTextStyle(appColors.inputBackground))
            Text("0dB", fontSize = 9.sp, fontWeight = FontWeight.Medium, color = mutedColor.copy(alpha = 0.7f))
            Text("-8dB", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = mutedColor.copy(alpha = 0.7f))
        }
    }
}

/**
 * Tactile vertical hardware acoustic fader with continuous drag tracking,
 * 0.1 dB fine steps, 0 dB center detent haptics, and frequency/category readouts.
 */
@Composable
internal fun EqHardwareFader(
    gainDb: Float,
    hz: Int,
    enabled: Boolean,
    onGainChange: (Float) -> Unit,
    onChangeFinished: () -> Unit,
    modifier: Modifier = Modifier,
    trackHeight: Dp = 148.dp
) {
    val appColors = LocalAppColors.current
    val haptic = LocalHapticFeedback.current
    val normalized = ((gainDb + EQ_MAX_GAIN_DB) / (EQ_MAX_GAIN_DB * 2f)).coerceIn(0f, 1f)
    var isDragging by remember { mutableStateOf(false) }
    var dragGainDb by remember { mutableFloatStateOf(gainDb) }
    val currentGain by rememberUpdatedState(gainDb)
    val currentOnGainChange by rememberUpdatedState(onGainChange)
    val currentOnChangeFinished by rememberUpdatedState(onChangeFinished)

    val boostColor = appColors.accentStops.start
    val cutColor = appColors.accentStops.end
    val hasGain = enabled && gainDb != 0f
    val gainStyle = if (hasGain) accentTextStyle(appColors.inputBackground) else LocalTextStyle.current
    val thumbBrush = remember(appColors, enabled) {
        if (enabled) appColors.accentBrush(iconOnly = true) else SolidColor(appColors.cardBackgroundElevated)
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Numeric dB readout pill
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = when {
                !enabled -> appColors.cardBackgroundElevated.copy(alpha = 0.5f)
                gainDb > 0f -> boostColor.copy(alpha = 0.20f)
                gainDb < 0f -> cutColor.copy(alpha = 0.20f)
                else -> appColors.inputBackground
            }
        ) {
            val formatted = if (gainDb > 0f) {
                "+${String.format(Locale.ROOT, "%.1f", gainDb)}"
            } else {
                String.format(Locale.ROOT, "%.1f", gainDb)
            }
            Text(
                text = formatted,
                fontSize = 10.5.sp,
                fontWeight = if (gainDb != 0f) FontWeight.Bold else FontWeight.Medium,
                color = when {
                    !enabled -> appColors.textMuted.copy(alpha = 0.55f)
                    hasGain -> Color.Unspecified
                    else -> appColors.textSecondary
                },
                style = gainStyle,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }

        Spacer(Modifier.height(6.dp))

        val thumbHeight = 22.dp
        val thumbWidth = 36.dp

        Box(
            modifier = Modifier
                .width(44.dp)
                .height(trackHeight)
                .clip(RoundedCornerShape(22.dp))
                .background(appColors.inputBackground)
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    detectVerticalDragGestures(
                        onDragStart = {
                            isDragging = true
                            dragGainDb = currentGain
                        },
                        onDragEnd = {
                            isDragging = false
                            currentOnChangeFinished()
                        },
                        onDragCancel = {
                            isDragging = false
                            currentOnChangeFinished()
                        }
                    ) { change, dragAmount ->
                        change.consume()
                        val dbPerPixel = (EQ_MAX_GAIN_DB * 2f) / size.height.toFloat().coerceAtLeast(1f)
                        dragGainDb = (dragGainDb - dragAmount * dbPerPixel)
                            .coerceIn(-EQ_MAX_GAIN_DB, EQ_MAX_GAIN_DB)
                        val snapped = if (abs(dragGainDb) < EQ_FADER_SNAP_DB) {
                            0f
                        } else {
                            ((dragGainDb / EQ_FADER_STEP_DB).roundToInt() * EQ_FADER_STEP_DB)
                                .coerceIn(-EQ_MAX_GAIN_DB, EQ_MAX_GAIN_DB)
                        }
                        if (abs(snapped - currentGain) >= 0.001f) {
                            if (snapped == 0f && currentGain != 0f) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            currentOnGainChange(snapped)
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            // Center 0 dB baseline notch
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(appColors.cardBorder.copy(alpha = 0.65f))
            )

            // Active boost/cut gradient beam from baseline to thumb
            val baselineFraction = 0.5f
            val topFraction = if (normalized >= baselineFraction) 1f - normalized else 1f - baselineFraction
            val heightFraction = abs(normalized - baselineFraction)
            if (heightFraction > 0.01f && enabled) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.52f)
                        .fillMaxHeight(heightFraction)
                        .align(Alignment.TopCenter)
                        .graphicsLayer { translationY = size.height * topFraction }
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            if (gainDb > 0f) {
                                Brush.verticalGradient(listOf(boostColor, cutColor.copy(alpha = 0.25f)))
                            } else {
                                Brush.verticalGradient(listOf(boostColor.copy(alpha = 0.25f), cutColor))
                            }
                        )
                )
            }

            // Capsule thumb knob with grip ridges
            Box(
                modifier = Modifier
                    .size(width = thumbWidth, height = thumbHeight)
                    .align(Alignment.TopCenter)
                    .graphicsLayer {
                        val maxTravel = (trackHeight - thumbHeight).toPx()
                        translationY = maxTravel * (1f - normalized)
                    }
                    .shadow(if (isDragging) 8.dp else 3.dp, RoundedCornerShape(11.dp))
                    .clip(RoundedCornerShape(11.dp))
                    .background(thumbBrush)
                    .testTag("equalizer_fader_thumb_$hz"),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val ridgeColor = if (enabled) appColors.onAccentIconGradient else appColors.textMuted.copy(alpha = 0.55f)
                    Box(
                        modifier = Modifier
                            .size(width = 14.dp, height = 2.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(ridgeColor)
                    )
                    Box(
                        modifier = Modifier
                            .size(width = 14.dp, height = 2.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(ridgeColor)
                    )
                }
            }
        }

        Spacer(Modifier.height(7.dp))

        Text(
            text = eqBandLabel(hz),
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            color = if (hasGain) Color.Unspecified else appColors.textPrimary,
            style = gainStyle,
            maxLines = 1
        )
        Text(
            text = eqBandCategory(hz),
            fontSize = 8.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = appColors.textMuted.copy(alpha = 0.8f),
            maxLines = 1
        )
    }
}

@Composable
internal fun EqPresetNameDialog(
    userPresets: List<EqPreset>,
    renaming: String?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    val appColors = LocalAppColors.current
    var name by remember { mutableStateOf(renaming ?: nextEqPresetName(userPresets)) }
    val problem = eqPresetNameProblem(name, userPresets, renaming)

    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    if (landscape) {
        com.example.ui.util.LandscapeSettingsDialog(
            onDismissRequest = onDismiss,
            maxWidth = 500.dp,
            containerColor = appColors.scaffoldBackground,
            title = {
                Text(
                    text = if (renaming == null) "Save Preset" else "Rename Preset",
                    color = appColors.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
            },
            actions = {
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = appColors.textSecondary)
                }
                TextButton(
                    enabled = problem == null,
                    onClick = { onConfirm(cleanEqPresetName(name)) }
                ) {
                    Text(
                        text = if (renaming == null) "Save" else "Rename",
                        color = if (problem == null) Color.Unspecified else appColors.textMuted,
                        style = if (problem == null) accentTextStyle() else LocalTextStyle.current,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(MAX_EQ_PRESET_NAME_LENGTH + 5) },
                singleLine = true,
                label = { Text("Preset name") },
                isError = problem != null,
                supportingText = { problem?.let { Text(it) } },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = accentIconTint(appColors.scaffoldBackground),
                    unfocusedBorderColor = appColors.cardBorder,
                    focusedLabelColor = accentIconTint(appColors.scaffoldBackground),
                    unfocusedLabelColor = appColors.textSecondary,
                    focusedTextColor = appColors.textPrimary,
                    unfocusedTextColor = appColors.textPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = appColors.scaffoldBackground,
        tonalElevation = 0.dp,
        title = {
            Text(
                text = if (renaming == null) "Save Preset" else "Rename Preset",
                color = appColors.textPrimary,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(MAX_EQ_PRESET_NAME_LENGTH + 5) },
                singleLine = true,
                label = { Text("Preset name") },
                isError = problem != null,
                supportingText = { problem?.let { Text(it) } },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = accentIconTint(appColors.scaffoldBackground),
                    unfocusedBorderColor = appColors.cardBorder,
                    focusedLabelColor = accentIconTint(appColors.scaffoldBackground),
                    unfocusedLabelColor = appColors.textSecondary,
                    focusedTextColor = appColors.textPrimary,
                    unfocusedTextColor = appColors.textPrimary
                )
            )
        },
        confirmButton = {
            TextButton(
                enabled = problem == null,
                onClick = { onConfirm(cleanEqPresetName(name)) }
            ) {
                Text(
                    text = if (renaming == null) "Save" else "Rename",
                    color = if (problem == null) Color.Unspecified else appColors.textMuted,
                    style = if (problem == null) accentTextStyle() else LocalTextStyle.current,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = appColors.textSecondary)
            }
        }
    )
}

@Composable
internal fun EqDeletePresetDialog(
    presetName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val appColors = LocalAppColors.current
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    if (landscape) {
        com.example.ui.util.LandscapeSettingsDialog(
            onDismissRequest = onDismiss,
            maxWidth = 500.dp,
            containerColor = appColors.scaffoldBackground,
            title = {
                Text(
                    text = "Delete \"$presetName\"?",
                    color = appColors.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
            },
            actions = {
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = appColors.textSecondary)
                }
                TextButton(onClick = onConfirm) {
                    Text("Delete", color = Color(0xFFEF4444), fontWeight = FontWeight.Bold)
                }
            }
        ) {
            Text(
                text = "Your current EQ curve keeps playing as Custom until you choose another preset.",
                color = appColors.textSecondary,
                fontSize = 13.sp
            )
        }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = appColors.scaffoldBackground,
        tonalElevation = 0.dp,
        title = {
            Text(
                text = "Delete \"$presetName\"?",
                color = appColors.textPrimary,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Text(
                text = "Your current EQ curve keeps playing as Custom until you choose another preset.",
                color = appColors.textSecondary,
                fontSize = 13.sp
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Delete", color = Color(0xFFEF4444), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = appColors.textSecondary)
            }
        }
    )
}
