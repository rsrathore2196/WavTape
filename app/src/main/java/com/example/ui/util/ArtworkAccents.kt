package com.example.ui.util

import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import kotlin.math.abs

@Immutable
data class ArtworkAccents(val progress: Color, val primary: Color, val secondary: Color?)

internal fun extractArtworkAccents(bitmap: Bitmap): ArtworkAccents? {
    // Seek colors use the cover's vibrant swatch. The theme also needs accurate
    // population estimates, including the black, white and grey parts of the image.
    val seekPalette = Palette.from(bitmap).clearFilters().generate()
    val progress = seekPalette.vibrantSwatch ?: seekPalette.dominantSwatch ?: seekPalette.mutedSwatch ?: return null
    val themePalette = Palette.from(bitmap).clearFilters().maximumColorCount(24).generate()
    val dominant = themePalette.dominantSwatch ?: return null
    val pixels = themePalette.swatches.sumOf { it.population }.toFloat()
    val chromatic = themePalette.swatches.filter { it.hsl[1] >= 0.2f && it.hsl[2] in 0.12f..0.88f }
    val ranked = if (chromatic.sumOf { it.population } >= pixels * 0.10f) {
        chromatic.filter { it.population >= pixels * 0.03f }
            .sortedByDescending { it.population * (0.5f + it.hsl[1]) }
    } else emptyList()
    val primary = ranked.firstOrNull()
    if (primary == null) {
        val grey = ColorUtils.HSLToColor(floatArrayOf(0f, 0f, dominant.hsl[2]))
        return ArtworkAccents(Color(progress.rgb), Color(grey), null)
    }
    val secondary = ranked.drop(1).firstOrNull {
        val delta = abs(primary.hsl[0] - it.hsl[0])
        minOf(delta, 360f - delta) >= 30f
    }
    return ArtworkAccents(Color(progress.rgb), Color(primary.rgb), secondary?.let { Color(it.rgb) })
}

/** Lift dark seek swatches without changing their hue or the cached cover palette. */
internal fun readableArtworkProgressColor(color: Color): Color {
    val minimumLuminance = 0.38f
    if (color.luminance() >= minimumLuminance) return color

    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(color.toArgb(), hsl)
    if (hsl[1] < 0.12f) {
        hsl[2] = maxOf(hsl[2], 0.82f)
    } else {
        var dark = hsl[2]
        var light = 0.92f
        repeat(8) {
            hsl[2] = (dark + light) / 2f
            if (ColorUtils.calculateLuminance(ColorUtils.HSLToColor(hsl)) < minimumLuminance) dark = hsl[2]
            else light = hsl[2]
        }
        hsl[2] = light
    }
    return Color(ColorUtils.HSLToColor(hsl))
}
