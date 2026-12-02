package com.example.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.material3.Surface
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import com.example.ui.theme.colorutilities.hct.Hct

internal val WavTapeOcean = Color(0xFF298DEB)
internal val WavTapeTeal = Color(0xFF1DD1AB)

internal val WavTapeGlassPalette = PresetGlassPalette(WavTapeOcean, WavTapeTeal)

internal val AppThemeColors.isTideglass: Boolean get() = glassPalette == WavTapeGlassPalette

internal fun AppThemeColors.presetGlassTints(palette: PresetGlassPalette) = PresetGlassPalette(
    lerp(cardBackground, palette.primary, if (isDark) .17f else .11f),
    lerp(cardBackground, palette.secondary, if (isDark) .06f else .035f)
)

/** Lower the two parent-glass tones while retaining the blue and teal hues in the recess. */
internal fun AppThemeColors.tideglassInsetColors(): List<Color>? {
    if (!isTideglass) return null
    val outer = presetGlassTints(WavTapeGlassPalette)
    val depth = if (isDark) 3.25 else 1.5
    val opacity = if (dynamicGlassEnabled) .97f else 1f
    fun shade(hue: Color, parent: Color, chroma: Double): Color {
        val tone = Hct.fromInt(parent.toArgb()).tone - depth
        return Color(Hct.from(Hct.fromInt(hue.toArgb()).hue, chroma, tone).toInt()).copy(alpha = opacity)
    }
    return listOf(
        shade(WavTapeOcean, outer.primary, if (isDark) 26.0 else 21.0),
        shade(WavTapeTeal, outer.secondary, if (isDark) 20.0 else 16.0)
    )
}

internal fun AppThemeColors.tideglassInsetBrush(): Brush? = tideglassInsetColors()?.let {
    Brush.linearGradient(0f to it[0], .47f to lerp(it[0], it[1], .29f), 1f to it[1])
}

@Composable
internal fun TideglassInsetSurface(
    shape: Shape,
    modifier: Modifier = Modifier,
    color: Color = LocalAppColors.current.cardBackgroundElevated,
    border: BorderStroke? = null,
    useInset: Boolean = true,
    content: @Composable () -> Unit
) {
    val colors = LocalAppColors.current
    val brush = remember(colors, useInset) { if (useInset) colors.tideglassInsetBrush() else null }
    Surface(
        modifier = if (brush == null) modifier else modifier.background(brush, shape),
        shape = shape,
        color = if (brush == null) color else Color.Transparent,
        contentColor = contentColorFor(color),
        border = border,
        content = content
    )
}

internal fun Modifier.presetGlassGlow(dark: Boolean, palette: PresetGlassPalette): Modifier = drawWithCache {
    val opacity = if (dark) .19f else .13f
    val primaryGlow = Brush.radialGradient(listOf(palette.primary.copy(alpha = opacity), Color.Transparent),
        center = Offset(size.width * .12f, 0f), radius = size.width.coerceAtLeast(1f) * .88f)
    val secondaryGlow = Brush.radialGradient(listOf(palette.secondary.copy(alpha = opacity), Color.Transparent),
        center = Offset(size.width * .92f, 0f), radius = size.width.coerceAtLeast(1f) * .86f)
    onDrawBehind {
        drawRect(primaryGlow)
        drawRect(secondaryGlow)
    }
}
