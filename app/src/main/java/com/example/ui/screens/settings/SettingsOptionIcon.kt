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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.LocalAppColors

internal val SettingsOptionIconSize = 32.dp
internal val SettingsPickerIconSize = 28.dp

@Composable
internal fun SettingsIconFrame(
    modifier: Modifier = Modifier,
    size: Dp = SettingsOptionIconSize,
    accent: Color = LocalAppColors.current.primaryAccent,
    fill: Color = accent.copy(alpha = .15f),
    content: @Composable () -> Unit
) {
    Box(modifier.size(size).background(fill, CircleShape).border(1.dp, accent.copy(alpha = .35f), CircleShape),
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
    accent: Color = LocalAppColors.current.primaryAccent,
    tint: Color = LiquidGlass.lightContentColor(LocalAppColors.current, accent),
    contentDescription: String? = null
) {
    SettingsIconFrame(modifier, size, accent) {
        Icon(icon, contentDescription, Modifier.size(glyphSize), tint = tint)
    }
}

@Composable
internal fun SettingsOptionCode(code: String) {
    val colors = LocalAppColors.current
    SettingsIconFrame(modifier = Modifier.clearAndSetSemantics { }, size = SettingsPickerIconSize) {
        Text(code, color = LiquidGlass.lightContentColor(colors, colors.primaryAccent),
            fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
