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
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

internal val AppThemeColors.activePresetGradient: PresetAccentGradient?
    get() = presetGradient?.takeIf { accentRoles != null && !albumArtAccentApplied }

/** Controls keep their existing shape and use both theme stops when the fill supports legible content. */
fun AppThemeColors.accentBrush(alpha: Float = 1f, over: Color? = null, iconOnly: Boolean = false): Brush {
    fun fill(color: Color): Color = color.copy(alpha = alpha).let { if (over == null) it else it.compositeOver(over) }
    val stops = when {
        alpha != 1f -> accentStops
        iconOnly -> accentStops.iconFill
        else -> accentStops.textFill
    }
    return if (activePresetGradient != null) stops.brush(alpha, over)
    else Brush.horizontalGradient(listOf(fill(stops.start), fill(stops.end)))
}

internal fun AppThemeColors.popupOutline(): BorderStroke = BorderStroke(1.2.dp, accentBrush(alpha = 0.44f))

val AppThemeColors.onAccentGradient: Color
    get() = accentStops.textFill.foreground ?: onPrimaryAccent

internal val AppThemeColors.onAccentIconGradient: Color
    get() = accentStops.iconFill.iconForeground ?: onAccentGradient

/** An accent label stays legible over the actual canvas or glass that supports it. */
@Composable
internal fun accentTextStyle(surface: Color? = null, style: TextStyle = LocalTextStyle.current): TextStyle {
    val gradient = rememberAccentLabel(surface)
    return remember(gradient, style) { style.copy(brush = gradient.brush()) }
}

@Composable
internal fun accentIconTint(surface: Color? = null): Color = rememberAccentLabel(surface).start

@Composable
internal fun Modifier.accentContentMask(
    surface: Color? = null, enabled: Boolean = true, colors: AppThemeColors = LocalAppColors.current
): Modifier = if (enabled) brandGradientMask(rememberAccentLabel(surface, colors)) else this

@Composable
internal fun rememberAccentLabel(surface: Color? = null, colors: AppThemeColors = LocalAppColors.current): PresetAccentGradient {
    return remember(colors, surface) {
        val surfaces = when {
            surface != null -> listOf(surface)
            colors.settingsSurface -> colors.clearGlassSurfaces() + colors.scaffoldBackground
            else -> listOf(colors.scaffoldBackground)
        }
        colors.brandGradient(surfaces)
    }
}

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
