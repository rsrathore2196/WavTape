package com.example.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp

/** Neutral glass lets the canvas show through, while the rim marks the control boundary. */
internal fun clearGlassBrush(colors: AppThemeColors, selected: Boolean = false, opacity: Float = 1f): Brush {
    val base = clearGlassStops(colors.isDark, selected)
    val stops = if (opacity == 1f) base else base.map { it.copy(alpha = it.alpha * opacity) }
    return if (colors.dynamicGlassEnabled) Brush.verticalGradient(stops)
    else SolidColor(stops.first().compositeOver(colors.scaffoldBackground))
}

private fun clearGlassStops(dark: Boolean, selected: Boolean): List<Color> = when {
    dark && selected -> listOf(Color.White.copy(alpha = .23f), Color.White.copy(alpha = .13f))
    dark -> listOf(Color.White.copy(alpha = .12f), Color.White.copy(alpha = .055f))
    selected -> listOf(Color.Black.copy(alpha = .055f), Color.Black.copy(alpha = .09f))
    else -> listOf(Color.White.copy(alpha = .58f), Color.White.copy(alpha = .24f))
}

internal fun AppThemeColors.clearGlassSurfaces(): List<Color> {
    val stops = clearGlassStops(isDark, selected = false)
    return (if (dynamicGlassEnabled) stops else stops.take(1)).map { it.compositeOver(scaffoldBackground) }
}

internal fun clearGlassRim(colors: AppThemeColors, selected: Boolean = false): Brush {
    val edge = if (colors.isDark) Color.White else Color.Black
    return Brush.linearGradient(listOf(
        edge.copy(alpha = if (selected) .56f else if (colors.isDark) .27f else .20f),
        edge.copy(alpha = if (selected) .35f else if (colors.isDark) .10f else .11f)
    ))
}

@Composable
internal fun Modifier.clearGlassFrame(
    colors: AppThemeColors, shape: Shape, selected: Boolean = false
): Modifier {
    val finish = remember(colors, shape, selected) {
        Modifier.clip(shape).background(clearGlassBrush(colors, selected))
            .border(if (selected) 1.2.dp else .8.dp, clearGlassRim(colors, selected), shape)
    }
    return then(finish)
}

@Composable
internal fun SettingsGlassInset(
    shape: Shape, modifier: Modifier = Modifier, selected: Boolean = false, content: @Composable () -> Unit
) {
    val colors = LocalAppColors.current
    Surface(modifier.clearGlassFrame(colors, shape, selected), shape = shape,
        color = Color.Transparent, contentColor = colors.textPrimary, content = content)
}

@Composable
internal fun CanvasDialogSurface(
    shape: Shape,
    modifier: Modifier = Modifier,
    border: BorderStroke? = null,
    color: Color = LocalAppColors.current.scaffoldBackground,
    content: @Composable () -> Unit
) {
    Surface(modifier, shape, color, tonalElevation = 0.dp, border = border, content = content)
}

/** Keep accent labels readable across the glass fill. */
@Composable
internal fun clearGlassLabelBrush(colors: AppThemeColors): Brush = remember(colors) {
    colors.brandGradient(colors.clearGlassSurfaces()).brush()
}

/** Keep the period controls' color transition between glass and the selected theme fill. */
@Composable
internal fun Modifier.animatedAccentGlassFrame(colors: AppThemeColors, shape: Shape, selected: Boolean): Modifier {
    val stops = remember(colors, selected) {
        if (selected) colors.accentStops.textFill.let { listOf(it.start, it.end) }
        else clearGlassStops(colors.isDark, false)
    }
    val start = animateColorAsState(stops.first(), label = "period_glass_start")
    val end = animateColorAsState(stops.last(), label = "period_glass_end")
    val rim = remember(colors, selected) { clearGlassRim(colors, selected) }
    val fill = when {
        selected && colors.activePresetGradient != null -> DiagonalPresetBrush(listOf(start.value, end.value))
        selected -> Brush.horizontalGradient(listOf(start.value, end.value))
        colors.dynamicGlassEnabled -> Brush.verticalGradient(listOf(start.value, end.value))
        else -> SolidColor(start.value.compositeOver(colors.scaffoldBackground))
    }
    return clip(shape).background(fill).border(if (selected) 1.2.dp else .8.dp, rim, shape)
}
