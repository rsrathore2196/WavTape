package com.example.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.accentBrush
import com.example.ui.theme.brandGradient
import com.example.ui.theme.bouncyClickable
import com.example.ui.theme.clearGlassFrame
import com.example.ui.theme.clearGlassRim
import com.example.ui.theme.clearGlassSurfaces
import com.example.ui.theme.onAccentGradient

internal val SearchFieldShape = RoundedCornerShape(16.dp)

@Composable
internal fun Modifier.searchFieldFrame(colors: AppThemeColors, focused: Boolean): Modifier {
    val frame = clearGlassFrame(colors, SearchFieldShape)
    val focus = animateFloatAsState(if (focused) 1f else 0f, tween(150), label = "search_field_outline").value
    if (focus == 0f) return frame
    val outline = remember(colors) { colors.brandGradient(colors.clearGlassSurfaces()) }
    return frame.border((1f + focus).dp, outline.brush(alpha = focus), SearchFieldShape)
}

@Composable
internal fun searchPillContentColor(colors: AppThemeColors): Color = remember(colors) {
    val surfaces = if (colors.dynamicGlassEnabled) {
        listOf(
            Color.White.copy(alpha = if (colors.isDark) .08f else .35f).compositeOver(
                colors.primaryAccent.copy(alpha = if (colors.isDark) .35f else .25f).compositeOver(colors.scaffoldBackground)
            ),
            Color.White.copy(alpha = if (colors.isDark) .02f else .08f).compositeOver(
                colors.primaryAccent.copy(alpha = if (colors.isDark) .18f else .12f).compositeOver(colors.scaffoldBackground)
            )
        )
    } else listOf(colors.primaryAccent.copy(alpha = .16f).compositeOver(colors.cardBackground))
    val whiteContrast = surfaces.minOf { 1.05f / (it.luminance() + .05f) }
    val blackContrast = surfaces.minOf { (it.luminance() + .05f) / .05f }
    if (whiteContrast >= blackContrast) Color.White else Color.Black
}

@Composable
internal fun SearchCategoryPill(
    text: String,
    selected: Boolean,
    colors: AppThemeColors,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    val frame = if (selected) modifier.clip(shape).background(colors.accentBrush(), shape)
        .border(1.2.dp, clearGlassRim(colors, selected = true), shape)
    else modifier.clearGlassFrame(colors, shape)
    Box(
        frame.bouncyClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (selected) colors.onAccentGradient else colors.textSecondary,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            fontSize = 13.5.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}
