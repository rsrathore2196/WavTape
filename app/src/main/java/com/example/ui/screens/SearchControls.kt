package com.example.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.bouncyClickable
import com.example.ui.theme.clearGlassFrame

internal val SearchFieldShape = RoundedCornerShape(16.dp)

@Composable
internal fun Modifier.searchFieldFrame(colors: AppThemeColors): Modifier = clearGlassFrame(colors, SearchFieldShape)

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
    Box(
        modifier.clearGlassFrame(colors, RoundedCornerShape(20.dp), selected).bouncyClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (selected) colors.textPrimary else colors.textSecondary,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
            fontSize = 13.5.sp,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
        )
    }
}
