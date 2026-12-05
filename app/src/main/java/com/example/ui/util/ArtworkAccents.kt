package com.example.ui.util

import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette

@Immutable
data class ArtworkAccents(val primary: Color, val secondary: Color?)

internal fun extractArtworkAccents(
    bitmap: Bitmap,
    pixels: IntArray = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }
): ArtworkAccents? {
    val visibleCount = pixels.count { (it ushr 24) >= 128 }
    if (visibleCount == 0) return null
    // Palette quantizes RGB only. Use the same visible-pixel cutoff as the backdrop.
    val sample = if (visibleCount == pixels.size) bitmap else {
        val visible = IntArray(visibleCount)
        var index = 0
        for (pixel in pixels) {
            if ((pixel ushr 24) >= 128) visible[index++] = pixel
        }
        Bitmap.createBitmap(visible, visibleCount, 1, Bitmap.Config.ARGB_8888)
    }
    // The caller already bounds the sample. Count all its visible pixels, including
    // neutrals and similar hues, then rank the quantized colors by coverage.
    val ranked = try {
        Palette.from(sample).clearFilters().maximumColorCount(24).resizeBitmapArea(pixels.size)
            .generate().swatches
            .sortedWith(compareByDescending<Palette.Swatch> { it.population }.thenBy { it.rgb })
    } finally {
        if (sample !== bitmap) sample.recycle()
    }
    val primary = ranked.firstOrNull() ?: return null
    val secondary = ranked.getOrNull(1)
    return ArtworkAccents(Color(primary.rgb), secondary?.let { Color(it.rgb) })
}

/** Lift dark seek swatches without changing their hue or the cached cover palette. */
internal fun readableArtworkProgressColor(color: Color): Color {
    val minimumLuminance = 0.38f
    val liftCutoff = 0.46f
    val luminance = color.luminance()
    if (luminance >= liftCutoff) return color

    // Compress the dark range so two shades of a hue can both remain visible.
    val target = minimumLuminance + (liftCutoff - minimumLuminance) * (luminance / liftCutoff)
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(color.toArgb(), hsl)
    var dark = hsl[2]
    var light = 0.92f
    repeat(8) {
        hsl[2] = (dark + light) / 2f
        if (ColorUtils.calculateLuminance(ColorUtils.HSLToColor(hsl)) < target) dark = hsl[2]
        else light = hsl[2]
    }
    hsl[2] = light
    return Color(ColorUtils.HSLToColor(hsl))
}
