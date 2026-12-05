package com.example.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils

internal fun AppThemeColors.brandingStops(): PresetAccentGradient = brandingGradient ?: accentStops

internal fun vibrantBrandingGradient(primary: Color, secondary: Color): PresetAccentGradient {
    fun vibrant(color: Color): Color {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color.toArgb(), hsl)
        if (hsl[1] < .01f) return color
        hsl[1] += (1f - hsl[1]) * .40f
        hsl[2] = .38f + hsl[2] * .30f
        return Color(ColorUtils.HSLToColor(hsl))
    }
    return PresetAccentGradient(vibrant(primary), vibrant(secondary))
}

internal fun AppThemeColors.brandGradient(surface: Color): PresetAccentGradient = brandGradient(listOf(surface))

internal fun AppThemeColors.brandGradient(surfaces: List<Color>): PresetAccentGradient =
    readableGradient(accentStops, surfaces)

internal fun AppThemeColors.brandArtworkGradient(surface: Color): PresetAccentGradient =
    readableGradient(brandingStops(), listOf(surface))

private fun AppThemeColors.readableGradient(stops: PresetAccentGradient, surfaces: List<Color>): PresetAccentGradient {
    val contrast = if (highContrastTypography) 7f else 4.5f
    return PresetAccentGradient(
        LiquidGlass.contrastColor(stops.start, surfaces, contrast),
        LiquidGlass.contrastColor(stops.end, surfaces, contrast)
    )
}

@Composable
internal fun rememberBrandGradient(surface: Color = LocalAppColors.current.scaffoldBackground): PresetAccentGradient {
    val colors = LocalAppColors.current
    return remember(colors, surface) { colors.brandArtworkGradient(surface) }
}

/** Tint the existing artwork using its alpha channel, including its transparent cutouts. */
internal fun Modifier.brandGradientMask(gradient: PresetAccentGradient?): Modifier =
    if (gradient == null) this else graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val brush = gradient.brush()
            onDrawWithContent {
                drawContent()
                drawRect(brush, blendMode = BlendMode.SrcIn)
            }
        }
