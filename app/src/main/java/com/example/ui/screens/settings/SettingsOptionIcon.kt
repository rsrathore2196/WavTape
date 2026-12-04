package com.example.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.accentBrush
import com.example.ui.theme.activePresetGradient
import com.example.ui.theme.onAccentGradient
import com.example.ui.theme.onAccentIconGradient

internal val SettingsOptionIconSize = 32.dp
internal val SettingsPickerIconSize = 28.dp

@Composable
internal fun SettingsIconFrame(
    modifier: Modifier = Modifier,
    size: Dp = SettingsOptionIconSize,
    accent: Color = LocalAppColors.current.primaryAccent,
    fill: Color = accent.copy(alpha = .15f),
    fillBrush: Brush? = null,
    content: @Composable () -> Unit
) {
    val background = if (fillBrush == null) Modifier.background(fill, CircleShape)
        else Modifier.background(fillBrush, CircleShape)
    Box(modifier.size(size).then(background).border(1.dp, accent.copy(alpha = .35f), CircleShape),
        contentAlignment = Alignment.Center) {
        content()
    }
}

@Composable
internal fun SettingsOptionIcon(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    size: Dp = SettingsOptionIconSize,
    glyphSize: Dp = size * .52f,
    accent: Color = Color.Unspecified,
    tint: Color = Color.Unspecified,
    contentDescription: String? = null,
    useAccentGradient: Boolean = false
) {
    val colors = LocalAppColors.current
    val themed = accent == Color.Unspecified && tint == Color.Unspecified &&
        (useAccentGradient || colors.activePresetGradient != null)
    val frameAccent = if (accent == Color.Unspecified) colors.primaryAccent else accent
    val foreground = when {
        themed -> colors.onAccentIconGradient
        tint != Color.Unspecified -> tint
        else -> LiquidGlass.lightContentColor(colors, frameAccent)
    }
    SettingsIconFrame(modifier, size, frameAccent, fillBrush = if (themed) colors.accentBrush(iconOnly = true) else null) {
        Icon(icon, contentDescription, Modifier.size(glyphSize), tint = foreground)
    }
}

@Composable
internal fun SettingsOptionCode(code: String) {
    val colors = LocalAppColors.current
    val themed = colors.activePresetGradient != null
    SettingsIconFrame(modifier = Modifier.clearAndSetSemantics { }, size = SettingsPickerIconSize,
        fillBrush = if (themed) colors.accentBrush() else null) {
        Text(code, color = if (themed) colors.onAccentGradient else LiquidGlass.lightContentColor(colors, colors.primaryAccent),
            fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
