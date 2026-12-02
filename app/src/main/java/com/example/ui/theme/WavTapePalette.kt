package com.example.ui.theme

import androidx.compose.foundation.background
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

internal val WavTapeOcean = Color(0xFF298DEB)
internal val WavTapeTeal = Color(0xFF1DD1AB)

internal fun Modifier.wavTapeOceanGlow(dark: Boolean): Modifier = drawWithCache {
    val opacity = if (dark) .19f else .13f
    val ocean = Brush.radialGradient(listOf(WavTapeOcean.copy(alpha = opacity), Color.Transparent),
        center = Offset(size.width * .12f, 0f), radius = size.width.coerceAtLeast(1f) * .88f)
    val teal = Brush.radialGradient(listOf(WavTapeTeal.copy(alpha = opacity), Color.Transparent),
        center = Offset(size.width * .92f, 0f), radius = size.width.coerceAtLeast(1f) * .86f)
    onDrawBehind {
        drawRect(ocean)
        drawRect(teal)
    }
}

internal fun Modifier.appPageBackground(colors: AppThemeColors): Modifier =
    background(colors.scaffoldBackground).then(if (colors.tideglass) Modifier.wavTapeOceanGlow(colors.isDark) else Modifier)
