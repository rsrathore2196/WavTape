package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

@Immutable
data class PresetAccentGradient(val start: Color, val end: Color) {
    private val colors = listOf(start, end)

    private val luminances = run {
        val values = (0..32).map { step ->
            val t = step / 32f
            Color(start.red + (end.red - start.red) * t, start.green + (end.green - start.green) * t,
                start.blue + (end.blue - start.blue) * t).luminance()
        }
        values.min() to values.max()
    }
    internal val foreground: Color? = foregroundWithContrast(4.5f)
    internal val iconForeground: Color? = foreground ?: foregroundWithContrast(3f)
    internal val textFill: PresetAccentGradient by lazy {
        if (foreground != null) this else readableFill(4.5f)
    }
    internal val iconFill: PresetAccentGradient by lazy {
        if (iconForeground != null) this else readableFill(3f)
    }

    private fun foregroundWithContrast(contrast: Float): Color? = when {
        (luminances.first + .05f) / .05f >= contrast -> Color.Black
        1.05f / (luminances.second + .05f) >= contrast -> Color.White
        else -> null
    }

    private fun readableFill(contrast: Float): PresetAccentGradient {
        val ink = if (lerp(start, end, .5f).luminance() >= .179f) Color.Black else Color.White
        val against = listOf(ink)
        val first = LiquidGlass.contrastColor(start, against, contrast + .1f)
        val last = LiquidGlass.contrastColor(end, against, contrast + .1f)
        val neutral = if (ink == Color.Black) Color.White else Color.Black
        // An intermediate color may be darker than either endpoint.
        for (step in 0..20) {
            val amount = step / 20f
            val fill = PresetAccentGradient(lerp(first, neutral, amount), lerp(last, neutral, amount))
            if (fill.foregroundWithContrast(contrast) == ink) return fill
        }
        return PresetAccentGradient(neutral, neutral)
    }

    internal fun brush(alpha: Float = 1f, over: Color? = null): ShaderBrush = DiagonalPresetBrush(
        if (alpha == 1f) colors else colors.map { it.copy(alpha = alpha).let { color ->
            if (over == null) color else color.compositeOver(over)
        } }
    )
}

internal data class DiagonalPresetBrush(val colors: List<Color>) : ShaderBrush() {
    override fun createShader(size: Size): Shader {
        // Equal X/Y direction makes 135° on a screen. The opposite corner's
        // projection reaches the last stop even when the bounds are rectangular.
        val extent = (size.width + size.height) / 2f
        return LinearGradientShader(Offset.Zero, Offset(extent, extent), colors)
    }
}

/** Draw a gradient in the control's coordinates, even when the parent owns its moving bounds. */
internal inline fun DrawScope.inPresetBrushBounds(
    brush: Brush, origin: Offset, bounds: Size, draw: DrawScope.(Offset, Size) -> Unit
) {
    if (brush is DiagonalPresetBrush) {
        inset(origin.x, origin.y, size.width - origin.x - bounds.width, size.height - origin.y - bounds.height) {
            draw(Offset.Zero, bounds)
        }
    } else draw(origin, bounds)
}
