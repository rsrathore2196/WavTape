package com.example.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

internal val AppThemeColors.activePresetGradient: PresetAccentGradient?
    get() = presetGradient?.takeIf { accentRoles != null }

/** Controls keep their existing shape and use both theme stops when the fill supports legible content. */
fun AppThemeColors.accentBrush(alpha: Float = 1f, over: Color? = null, iconOnly: Boolean = false): Brush {
    fun fill(color: Color): Color = color.copy(alpha = alpha).let { if (over == null) it else it.compositeOver(over) }
    val preset = activePresetGradient
    return when {
        preset == null -> Brush.horizontalGradient(listOf(fill(primaryAccent), fill(secondaryAccent)))
        alpha != 1f || (if (iconOnly) preset.iconForeground else preset.foreground) != null -> preset.brush(alpha, over)
        // Some hue pairs cross both readable ranges. Use the Material action role on those controls.
        else -> SolidColor(fill(primaryAccent))
    }
}

val AppThemeColors.onAccentGradient: Color
    get() = activePresetGradient?.let { it.foreground ?: onPrimaryAccent }
        ?: LiquidGlass.contrastColor(onPrimaryAccent,
            (0..4).map { lerp(primaryAccent, secondaryAccent, it / 4f) }, 4.5f)

internal val AppThemeColors.onAccentIconGradient: Color
    get() = activePresetGradient?.iconForeground ?: onAccentGradient

/** Retain the native radio interaction and apply the readable accent to its selected mark. */
@Composable
internal fun AccentRadioButton(
    selected: Boolean, onClick: (() -> Unit)?, modifier: Modifier = Modifier,
    colors: AppThemeColors = LocalAppColors.current, surface: Color = colors.scaffoldBackground
) {
    val gradient = if (selected) remember(colors, surface) { colors.brandGradient(surface) } else null
    RadioButton(
        selected = selected, onClick = onClick,
        modifier = modifier.brandGradientMask(gradient),
        colors = RadioButtonDefaults.colors(selectedColor = Color.White, unselectedColor = colors.textMuted)
    )
}

/** Retains Material interaction, shape, disabled appearance and accessibility semantics. */
@Composable
fun AccentButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
    shape: Shape = ButtonDefaults.shape, colors: ButtonColors = ButtonDefaults.buttonColors(),
    elevation: ButtonElevation? = ButtonDefaults.buttonElevation(), border: BorderStroke? = null,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding, interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit
) {
    val palette = LocalAppColors.current
    // Button's Surface uses Color.Transparent so the accent gradient shows through; passing
    // non-zero elevation causes Surface to cast a shadow inside the transparent layer.
    Button(onClick, modifier.then(if (enabled) Modifier.background(palette.accentBrush(), shape) else Modifier),
        enabled, shape, colors.copy(containerColor = Color.Transparent, contentColor = palette.onAccentGradient),
        elevation = null, border, contentPadding, interactionSource, content)
}

/** Material's 52 x 32dp switch track shares the same fill without changing its thumb animation. */
@Composable
fun AccentSwitch(
    checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier,
    thumbContent: (@Composable () -> Unit)? = null, enabled: Boolean = true,
    colors: SwitchColors = liquidGlassSwitchColors(LocalAppColors.current),
    interactionSource: MutableInteractionSource? = null
) {
    val palette = LocalAppColors.current
    Switch(checked, onCheckedChange, modifier.drawWithCache {
        val brush = palette.accentBrush()
        val track = Size(52.dp.toPx(), 32.dp.toPx())
        val origin = Offset((size.width - track.width) / 2f, (size.height - track.height) / 2f)
        onDrawBehind {
            if (enabled) inPresetBrushBounds(brush, origin, track) { offset, extent ->
                drawRoundRect(brush, offset, extent, CornerRadius(extent.height / 2f))
            }
        }
    }, thumbContent, enabled,
        // Material animates the opaque off color over the gradient. Its existing
        // track and thumb clocks remain the only animation owners.
        if (enabled) colors.copy(checkedTrackColor = Color.Transparent, checkedBorderColor = Color.Transparent,
            uncheckedTrackColor = colors.uncheckedTrackColor.compositeOver(palette.cardBackground),
            checkedThumbColor = palette.onAccentGradient) else colors,
        interactionSource)
}
