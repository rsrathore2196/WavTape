package com.example.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.accentBrush
import com.example.ui.theme.accentIconTint
import com.example.ui.theme.clearGlassBrush

/** Keeps Material's outlined field layout and label cutout while drawing the playlist dialog rim. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistDialogTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    glass: Boolean = false,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    singleLine: Boolean = true,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE
) {
    val colors = LocalAppColors.current
    val interaction = remember { MutableInteractionSource() }
    val cursor = accentIconTint()
    val fieldColors = OutlinedTextFieldDefaults.colors()
    val shape = OutlinedTextFieldDefaults.shape
    val fill = remember(colors, glass) { if (glass) clearGlassBrush(colors) else null }
    val labelInset = if (label != null) {
        Modifier.semantics(mergeDescendants = true) {}
            .padding(top = with(LocalDensity.current) { 8.sp.toDp() })
    } else Modifier

    CompositionLocalProvider(LocalTextSelectionColors provides fieldColors.textSelectionColors) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = modifier.then(labelInset).defaultMinSize(
                minWidth = OutlinedTextFieldDefaults.MinWidth,
                minHeight = OutlinedTextFieldDefaults.MinHeight
            ),
            textStyle = LocalTextStyle.current.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(cursor),
            singleLine = singleLine,
            maxLines = maxLines,
            interactionSource = interaction,
            decorationBox = { innerTextField ->
                OutlinedTextFieldDefaults.DecorationBox(
                    value = value,
                    innerTextField = innerTextField,
                    enabled = true,
                    singleLine = singleLine,
                    visualTransformation = VisualTransformation.None,
                    interactionSource = interaction,
                    label = label,
                    placeholder = placeholder,
                    trailingIcon = trailingIcon,
                    colors = fieldColors,
                    container = {
                        val focused by interaction.collectIsFocusedAsState()
                        val focus by animateFloatAsState(if (focused) 1f else 0f, tween(150), label = "playlist_field_focus")
                        val width = lerp(OutlinedTextFieldDefaults.UnfocusedBorderThickness,
                            OutlinedTextFieldDefaults.FocusedBorderThickness, focus)
                        val rim = if (glass) colors.accentBrush(alpha = 0.55f + 0.39f * focus)
                        else colors.accentBrush(alpha = 0.94f * focus, over = colors.cardBorder)
                        Box(Modifier.border(width, rim, shape).then(
                            if (fill != null) Modifier.background(fill, shape) else Modifier
                        ))
                    }
                )
            }
        )
    }
}
