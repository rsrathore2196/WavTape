package com.example.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.PresetGlassPalette
import com.example.ui.theme.WavTapeGlassPalette
import com.example.ui.theme.isTideglass
import com.example.ui.theme.tideglassInsetBrush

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

    // Replay keeps white text over a dark story canvas in either appearance mode.
    fun replayColors(mix: Float): List<Color> {
        val primary = lerp(replayInk, accents.primary, .39f)
        val secondary = lerp(replayInk, accents.secondary, .31f)
        return listOf(
            lerp(primary, secondary, mix),
            lerp(replayInk, lerp(primary, secondary, .63f), .63f),
            lerp(replayInk, secondary, .23f)
        )
    }
}

internal val TideglassPulsePalette = PulsePalette(
    WavTapeGlassPalette, Color(0xFF78CAFF), Color(0xFF82EAD3), Color(0xFF071B25), WavTapeGlassPalette
)

internal fun resolvePulsePalette(colors: AppThemeColors): PulsePalette {
    val roles = colors.tonalPalette
    if (colors.isTideglass || roles == null) return TideglassPulsePalette
    val accents = colors.glassPalette ?: PresetGlassPalette(roles.primary, roles.secondary)
    val blend = if (colors.isDark) .16f else .60f
    return PulsePalette(
        accents = accents,
        primaryHighlight = lerp(accents.primary, Color.White, blend),
        secondaryHighlight = lerp(accents.secondary, Color.White, blend),
        replayInk = lerp(Color.Black, accents.primary, if (colors.glassPalette != null) .15f else 0f),
        pageGlow = colors.glassPalette
    )
}

@Composable
internal fun currentPulsePalette(): PulsePalette {
    val colors = LocalAppColors.current
    return remember(colors.glassPalette, colors.tonalPalette, colors.isDark) { resolvePulsePalette(colors) }
}

internal fun AppThemeColors.pulseInset(): Color = when {
    glassPalette != null -> lerp(cardBackgroundElevated, glassPalette.primary, if (isDark) .11f else .08f)
    else -> cardBackgroundElevated
}

internal fun AppThemeColors.pulseInsetBrush(alpha: Float = 1f): Brush =
    tideglassInsetBrush() ?: SolidColor(pulseInset().copy(alpha = alpha))
