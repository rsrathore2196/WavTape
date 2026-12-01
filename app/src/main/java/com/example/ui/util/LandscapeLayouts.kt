package com.example.ui.util

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal const val LANDSCAPE_CONTENT_WIDTH_DP = 1120

/** Protect landscape edges from display cutouts and side navigation bars; portrait is untouched. */
@Composable
internal fun Modifier.landscapeSafeHorizontalPadding(landscape: Boolean): Modifier =
    if (landscape) windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)) else this

/** Portrait is unchanged. A null maximum lets a landscape tab fill its actual window. */
@Composable
internal fun Modifier.landscapeContentBounds(landscape: Boolean, maxWidthDp: Int? = LANDSCAPE_CONTENT_WIDTH_DP): Modifier =
    if (landscape) windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .wrapContentSize(Alignment.TopCenter)
        .then(if (maxWidthDp == null) Modifier else Modifier.widthIn(max = maxWidthDp.dp))
        .fillMaxSize() else this

internal fun landscapeHeroArtworkWidthDp(widthDp: Float): Float =
    landscapeHeroDimensions((widthDp - 40f).coerceAtLeast(0f), hasRecents = true).first

/** Rectangular wide hero proportions for landscape phones, foldables, and tablets. */
internal fun landscapeHeroDimensions(availableWidthDp: Float, hasRecents: Boolean): Pair<Float, Float> {
    if (!hasRecents) {
        val width = minOf(availableWidthDp, 460f).coerceAtLeast(240f)
        val height = (width * 0.50f).coerceIn(184f, 220f)
        return width to height
    }
    val gap = 20f
    val maxHeroForRecents = ((availableWidthDp - gap) * 0.48f).coerceAtLeast(240f)
    val width = ((availableWidthDp - gap) * 0.46f).coerceIn(260f, 460f).coerceAtMost(maxHeroForRecents)
    val height = (width * 0.55f).coerceIn(184f, 214f)
    return width to height
}

internal fun landscapePlaylistColumns(widthDp: Float): Int {
    val contentWidth = (widthDp - 40f).coerceAtLeast(0f)
    val fittingColumns = ((contentWidth + 14f) / 134f).toInt().coerceAtLeast(2)
    // Keep the compact phone grid; add columns instead of enlarging tablet/desktop covers.
    val preferredColumns = kotlin.math.ceil((contentWidth + 14f) / 274f).toInt().coerceAtLeast(4)
    return preferredColumns.coerceAtMost(fittingColumns)
}

/** Covers remain between about 120 and 260 dp as the landscape window resizes. */
internal fun landscapePlaylistTileWidth(widthDp: Float): Float =
    ((widthDp - 40f -
        14f * (landscapePlaylistColumns(widthDp) - 1)) / landscapePlaylistColumns(widthDp)).coerceAtLeast(48f)
