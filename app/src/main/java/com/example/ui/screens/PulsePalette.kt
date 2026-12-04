package com.example.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.PresetAccentGradient
import com.example.ui.theme.PresetGlassPalette
import com.example.ui.theme.WavTapeGlassPalette
import com.example.ui.theme.activePresetGradient

@Immutable
internal data class PulsePalette(
    val accents: PresetGlassPalette,
    val primaryHighlight: Color,
    val secondaryHighlight: Color,
    val replayInk: Color,
    val pageGlow: PresetGlassPalette?
) {
    fun accentGradient(alpha: Float = 1f) = Brush.horizontalGradient(
        listOf(accents.primary.copy(alpha = alpha), accents.secondary.copy(alpha = alpha))
    )

    fun replayColors(mix: Float): List<Color> {
        val primary = lerp(replayInk, accents.primary, .39f)
        val secondary = lerp(replayInk, accents.secondary, .31f)
        return listOf(
            lerp(primary, secondary, mix),
            lerp(replayInk, lerp(primary, secondary, .63f), .63f),
            lerp(replayInk, secondary, .23f)
        )
    }

    // Keep the story readable in either app appearance mode. Blend both hues
    // through the canvas so successive slides never switch between hard tints.
    fun storyColors(mix: Float): List<Color> {
        val opening = lerp(accents.primary, accents.secondary, .12f + mix * .48f)
        return listOf(
            lerp(replayInk, opening, .40f),
            lerp(replayInk, lerp(opening, accents.secondary, .42f), .30f),
            lerp(replayInk, accents.secondary, .21f)
        )
    }

    fun storyContrastSurfaces(): List<Color> = storyColors(0f) + storyColors(1f) + replayInk
}

internal val TideglassPulsePalette = PulsePalette(
    WavTapeGlassPalette, Color(0xFF78CAFF), Color(0xFF82EAD3), Color(0xFF071B25), WavTapeGlassPalette
)

internal val AppThemeColors.hasCustomPulseColors: Boolean
    get() = tonalPalette == null && !neutralSurfaces

internal fun resolvePulsePalette(colors: AppThemeColors, applyCustomTheme: Boolean = false): PulsePalette {
    val roles = colors.tonalPalette
    val custom = applyCustomTheme && colors.hasCustomPulseColors
    if (roles == null && !custom) return TideglassPulsePalette
    val accents = PresetGlassPalette(colors.primaryAccent, colors.secondaryAccent)
    val blend = if (colors.isDark) .16f else .60f
    val palette = PulsePalette(
        accents = accents,
        primaryHighlight = lerp(accents.primary, Color.White, blend),
        secondaryHighlight = lerp(accents.secondary, Color.White, blend),
        replayInk = lerp(Color.Black, accents.primary, if (colors.glassPalette != null || custom) .15f else 0f),
        pageGlow = if (custom) accents else colors.glassPalette
    )
    if (!custom) return palette
    val surfaces = palette.replayColors(.12f) + palette.replayInk
    val minimum = if (colors.highContrastTypography) 7f else 4.5f
    return palette.copy(
        primaryHighlight = LiquidGlass.contrastColor(palette.primaryHighlight, surfaces, minimum),
        secondaryHighlight = LiquidGlass.contrastColor(palette.secondaryHighlight, surfaces, minimum)
    )
}

internal fun resolveReplayPalette(colors: AppThemeColors): PulsePalette {
    val accents = colors.presetGradient?.let { PresetGlassPalette(it.start, it.end) }
        ?: resolvePulsePalette(colors, applyCustomTheme = true).accents
    val blend = if (colors.isDark) .16f else .60f
    val palette = PulsePalette(
        accents = accents,
        primaryHighlight = lerp(accents.primary, Color.White, blend),
        secondaryHighlight = lerp(accents.secondary, Color.White, blend),
        replayInk = lerp(Color(0xFF161A24), lerp(accents.primary, accents.secondary, .48f), .10f),
        pageGlow = null
    )
    // Every slide mixes between these two ends of the dark story gradient.
    val backgrounds = palette.storyContrastSurfaces()
    val minimum = if (colors.highContrastTypography) 7.1f else 4.65f
    return palette.copy(
        primaryHighlight = LiquidGlass.contrastColor(palette.primaryHighlight, backgrounds, minimum),
        secondaryHighlight = LiquidGlass.contrastColor(palette.secondaryHighlight, backgrounds, minimum)
    )
}

@Composable
internal fun currentReplayPalette(): PulsePalette {
    val colors = LocalAppColors.current
    return remember(colors) { resolveReplayPalette(colors) }
}

@Immutable
internal data class PulsePagePalette(
    val panel: PresetAccentGradient,
    val inset: PresetAccentGradient,
    val selected: PresetAccentGradient,
    val accent: PresetAccentGradient,
    val glow: Color,
    val title: Color,
    val detail: Color
)

internal fun resolvePulsePagePalette(colors: AppThemeColors): PulsePagePalette {
    val accents = colors.activePresetGradient ?: PresetAccentGradient(colors.primaryAccent, colors.secondaryAccent)
    val canvas = colors.scaffoldBackground.copy(alpha = 1f)
    val card = colors.cardBackground.copy(alpha = 1f)
    val recess = lerp(card, canvas, .37f)
    fun shade(base: Color, darkAmount: Float, lightAmount: Float): PresetAccentGradient {
        val amount = (if (colors.isDark) darkAmount else lightAmount) *
            if (colors.highContrastTypography) .62f else 1f
        return PresetAccentGradient(lerp(base, accents.start, amount), lerp(base, accents.end, amount))
    }
    val panel = shade(card, .31f, .17f)
    val inset = shade(recess, .26f, .13f)
    val selected = shade(card, .45f, .28f)
    val glow = accents.end.copy(alpha = when {
        !colors.dynamicGlassEnabled -> 0f
        colors.highContrastTypography -> .08f
        else -> .12f
    })
    // Include the brightest region of the featured-card sheen in the contrast calculation.
    val panelColors = listOf(panel.start, lerp(panel.start, panel.end, .5f), panel.end)
    val surfaces = listOf(canvas, inset.start, lerp(inset.start, inset.end, .5f), inset.end,
        selected.start, lerp(selected.start, selected.end, .5f), selected.end) + panelColors +
        panelColors.map { glow.compositeOver(it) }
    val minimum = if (colors.highContrastTypography) 7.1f else 4.6f
    val readableAccent = PresetAccentGradient(
        LiquidGlass.contrastColor(accents.start, surfaces, minimum),
        LiquidGlass.contrastColor(accents.end, surfaces, minimum)
    )
    return PulsePagePalette(panel, inset, selected, readableAccent, glow,
        LiquidGlass.contrastColor(colors.textPrimary, surfaces, minimum),
        LiquidGlass.contrastColor(colors.textSecondary, surfaces, minimum))
}
