package com.example.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer

internal fun AppThemeColors.brandGradient(surface: Color): PresetAccentGradient {
    val selected = presetGradient ?: PresetAccentGradient(primaryAccent, secondaryAccent)
    val surfaces = listOf(surface)
    return PresetAccentGradient(
        LiquidGlass.contrastColor(selected.start, surfaces, 4.5f),
        LiquidGlass.contrastColor(selected.end, surfaces, 4.5f)
    )
}

@Composable
internal fun rememberBrandGradient(surface: Color = LocalAppColors.current.scaffoldBackground): PresetAccentGradient {
    val colors = LocalAppColors.current
    return remember(colors, surface) { colors.brandGradient(surface) }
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
