package com.example.ui.theme

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.example.ui.theme.colorutilities.hct.Hct

internal val WavTapeOcean = Color(0xFF298DEB)
internal val WavTapeTeal = Color(0xFF1DD1AB)

internal val WavTapeGlassPalette = PresetGlassPalette(WavTapeOcean, WavTapeTeal)

internal val AppThemeColors.isTideglass: Boolean get() = glassPalette == WavTapeGlassPalette

/** Give recessed Tideglass surfaces an ocean hue at the original surface tone. */
internal fun AppThemeColors.tideglassInset(fallback: Color = cardBackgroundElevated): Color {
    if (!isTideglass) return fallback
    val ocean = Hct.fromInt(WavTapeOcean.toArgb())
    val tone = Hct.fromInt(fallback.toArgb()).tone
    return Color(Hct.from(ocean.hue, if (isDark) 22.0 else 16.0, tone).toInt())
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
