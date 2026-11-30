package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.bouncyClickable
import com.example.ui.theme.onAccentGradient
import com.example.util.AppHaptics

@Composable
internal fun AccentGradientActionButton(
    label: String,
    icon: ImageVector,
    colors: AppThemeColors,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(16.dp)
    val outline = if (colors.isDark) Color.White.copy(alpha = .35f) else LiquidGlass.lightOutlineColor(colors, true)
    val foreground = colors.onAccentGradient
    Box(
        modifier = modifier.fillMaxWidth().height(52.dp)
            .shadow(
                elevation = if (colors.isAmoled) 6.dp else 4.dp,
                shape = shape,
                spotColor = colors.primaryAccent.copy(alpha = .35f),
                ambientColor = if (colors.isAmoled) colors.primaryAccent.copy(alpha = .15f) else Color.Transparent
            )
            .clip(shape)
            .background(colors.heroGradient)
            .border(BorderStroke(1.dp, outline), shape)
            .bouncyClickable {
                AppHaptics.performTap(context)
                onClick()
            },
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = foreground, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = foreground)
        }
    }
}
