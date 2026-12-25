package com.example.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared window-space metrics for adaptive popup, dialog, and bottom-sheet sizing.
 * Calculated strictly from actual available dp space rather than device names or rigid
 * orientation-only rules so compact phones, split-screen, and resized windows all stay balanced.
 */
@Immutable
internal data class AdaptivePopupMetrics(
    val availableWidth: Dp,
    val availableHeight: Dp,
    val isLandscape: Boolean
) {
    /** Narrow portrait or split-screen width where margins, artwork, and padding should tighten. */
    val isCompactWidth: Boolean get() = availableWidth < 360.dp

    /** Short viewport (compact portrait phones, landscape, split-screen, or keyboard-reduced window). */
    val isCompactHeight: Boolean get() = availableHeight < 620.dp

    /** True when either dimension benefits from compact popup spacing and proportions. */
    val isCompact: Boolean get() = isCompactWidth || isCompactHeight

    /** Very short viewport (e.g. 320x480 portrait, short landscape, or IME open). */
    val isVeryShort: Boolean get() = availableHeight < 520.dp

    /** Outer horizontal scrim/margin padding around floating dialogs. */
    val outerHorizontalPadding: Dp
        get() = when {
            isLandscape -> 20.dp
            isCompactWidth -> 12.dp
            else -> 20.dp
        }

    /** Outer vertical scrim/margin padding around floating dialogs. */
    val outerVerticalPadding: Dp
        get() = when {
            isVeryShort -> 10.dp
            isCompactHeight -> 14.dp
            else -> 22.dp
        }

    /** Inner card padding for standard floating dialogs and popups. */
    val contentPadding: Dp
        get() = when {
            isVeryShort -> 12.dp
            isCompact -> 14.dp
            else -> 18.dp
        }

    /** Standard vertical spacing between sections inside dialogs and sheets. */
    val sectionSpacing: Dp
        get() = when {
            isVeryShort -> 8.dp
            isCompact -> 10.dp
            else -> 14.dp
        }

    /** Computes a safe maximum dialog width bounded by available space and [preferredMax]. */
    fun maxDialogWidth(preferredMax: Dp): Dp {
        val safeAvailable = availableWidth.coerceAtLeast(0.dp)
        val safePreferred = preferredMax.coerceAtLeast(0.dp)
        val insetCap = (safeAvailable - outerHorizontalPadding * 2).coerceAtLeast(0.dp)
        val minTarget = minOf(220.dp, safeAvailable)
        return insetCap.coerceAtLeast(minTarget).coerceAtMost(safePreferred).coerceAtMost(safeAvailable)
    }

    /**
     * Computes a safe maximum dialog height bounded by a fraction of available height and
     * outer vertical padding, optionally capped by [preferredMax].
     */
    fun maxDialogHeight(
        heightFraction: Float = 0.88f,
        preferredMax: Dp = Dp.Unspecified,
        minHeight: Dp = 120.dp
    ): Dp {
        val safeAvailable = availableHeight.coerceAtLeast(0.dp)
        val safeFraction = heightFraction.coerceIn(0f, 1f)
        val effectiveMin = minOf(minHeight.coerceAtLeast(0.dp), safeAvailable)
        val insetCap = (safeAvailable - outerVerticalPadding * 2).coerceAtLeast(effectiveMin)
        val fractionalCap = (safeAvailable * safeFraction).coerceAtLeast(effectiveMin)
        val bounded = minOf(insetCap, fractionalCap).coerceAtMost(safeAvailable)
        return if (preferredMax != Dp.Unspecified) {
            bounded.coerceAtMost(preferredMax.coerceAtLeast(0.dp)).coerceAtMost(safeAvailable)
        } else {
            bounded
        }
    }

    /** Computes a responsive maximum viewport height for scrolling lists inside sheets/dialogs. */
    fun maxListHeight(
        heightFraction: Float,
        minHeight: Dp = 110.dp,
        maxHeight: Dp = 420.dp
    ): Dp {
        val safeAvailable = availableHeight.coerceAtLeast(0.dp)
        val safeFraction = heightFraction.coerceIn(0f, 1f)
        val upperBound = minOf(maxHeight.coerceAtLeast(0.dp), safeAvailable)
        val lowerBound = minOf(minHeight.coerceAtLeast(0.dp), upperBound)
        return (safeAvailable * safeFraction).coerceIn(lowerBound, upperBound)
    }
}

@Composable
internal fun rememberAdaptivePopupMetrics(
    availableWidth: Dp = LocalConfiguration.current.screenWidthDp.dp,
    availableHeight: Dp = LocalConfiguration.current.screenHeightDp.dp
): AdaptivePopupMetrics {
    val safeWidth = availableWidth.coerceAtLeast(0.dp)
    val safeHeight = availableHeight.coerceAtLeast(0.dp)
    return AdaptivePopupMetrics(
        availableWidth = safeWidth,
        availableHeight = safeHeight,
        isLandscape = safeWidth > safeHeight
    )
}
