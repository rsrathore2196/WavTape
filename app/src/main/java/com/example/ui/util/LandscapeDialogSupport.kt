package com.example.ui.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.example.ui.theme.LocalAppColors

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

/**
 * Computes reliable safe insets for dialogs and overlays in landscape by merging Compose's
 * [WindowInsets.safeDrawing] with the host [Activity]'s root window insets (system bars +
 * display cutout). Some Android OEMs report 0dp bottom or cutout insets inside separate
 * Dialog windows unless merged with the Activity's decor view insets.
 */
@Composable
internal fun rememberLandscapeSafeInsets(): PaddingValues {
    val context = LocalContext.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val composeSafe = WindowInsets.safeDrawing.asPaddingValues()

    val hostInsets = remember(context, LocalConfiguration.current) {
        val decor = context.findHostActivity()?.window?.decorView ?: return@remember null
        ViewCompat.getRootWindowInsets(decor)
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
    }

    val composeLeft = composeSafe.calculateLeftPadding(layoutDirection)
    val composeRight = composeSafe.calculateRightPadding(layoutDirection)
    val composeTop = composeSafe.calculateTopPadding()
    val composeBottom = composeSafe.calculateBottomPadding()

    if (hostInsets == null) {
        return PaddingValues(
            start = composeLeft,
            top = composeTop,
            end = composeRight,
            bottom = composeBottom
        )
    }

    val hostLeft = with(density) { hostInsets.left.toDp() }
    val hostRight = with(density) { hostInsets.right.toDp() }
    val hostTop = with(density) { hostInsets.top.toDp() }
    val hostBottom = with(density) { hostInsets.bottom.toDp() }

    return PaddingValues(
        start = maxOf(composeLeft, hostLeft),
        top = maxOf(composeTop, hostTop),
        end = maxOf(composeRight, hostRight),
        bottom = maxOf(composeBottom, hostBottom)
    )
}

@Composable
internal fun Modifier.landscapeDialogSafePadding(
    minHorizontal: Dp = 16.dp,
    minVertical: Dp = 12.dp,
    symmetricHorizontal: Boolean = false,
    includeIme: Boolean = false
): Modifier {
    val safe = rememberLandscapeSafeInsets()
    val layoutDir = LocalLayoutDirection.current
    val left = safe.calculateLeftPadding(layoutDir)
    val right = safe.calculateRightPadding(layoutDir)
    val top = safe.calculateTopPadding()
    val bottom = safe.calculateBottomPadding()
    val startPad = maxOf(if (symmetricHorizontal) maxOf(left, right) else left, minHorizontal)
    val endPad = maxOf(if (symmetricHorizontal) maxOf(left, right) else right, minHorizontal)
    val topPad = maxOf(top, minVertical)
    val bottomPad = maxOf(bottom, minVertical)
    return this
        .then(if (includeIme) Modifier.imePadding() else Modifier)
        .padding(start = startPad, end = endPad, top = topPad, bottom = bottomPad)
}

private data class SavedViewZ(
    val view: View,
    val elevation: Float,
    val translationZ: Float
)

/**
 * Configures a Dialog window specifically for landscape mode (no-op in portrait):
 * - When [edgeToEdge] is true, extends the window edge-to-edge across display cutouts and
 *   system bars so scrims or transparent layers never clip into hard bands.
 * - When [clearElevation] is true (default), clears the platform window background and zeroes
 *   elevation and translationZ on the window, decor view, and ancestor hierarchy so rounded
 *   dialogs and bottom sheets never cast an unwanted rectangular window shadow in landscape.
 * - When [clearDim] is true (or [clearDimAndElevation] is true), also removes the platform dim
 *   backdrop for translucent pop-ups that manage their own backdrop or glass surface.
 *
 * Every mutated Window and View property (including elevation and translationZ) is restored on
 * dismissal or orientation change.
 */
@Composable
internal fun ConfigureLandscapeDialogWindow(
    clearDimAndElevation: Boolean = false,
    edgeToEdge: Boolean = true,
    disableWindowAnimations: Boolean = false,
    clearDim: Boolean = clearDimAndElevation,
    clearElevation: Boolean = true
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    if (!landscape) return
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window
    DisposableEffect(view, window, clearDim, clearElevation, edgeToEdge, disableWindowAnimations) {
        val savedViewZ = mutableListOf<SavedViewZ>()
        var disposed = false
        var postZero: Runnable? = null

        val prevBackground = window?.decorView?.background
        val prevDecorElevation = window?.decorView?.elevation ?: 0f
        val prevDecorTranslationZ = window?.decorView?.translationZ ?: 0f
        val initialAttrs = window?.attributes
        val prevFlags = initialAttrs?.flags ?: 0
        val prevDimAmount = initialAttrs?.dimAmount ?: 0f
        val prevWindowAnimations = initialAttrs?.windowAnimations ?: 0
        val prevCutoutMode = if (initialAttrs != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            initialAttrs.layoutInDisplayCutoutMode
        } else {
            0
        }
        val prevWidth = initialAttrs?.width ?: WindowManager.LayoutParams.WRAP_CONTENT
        val prevHeight = initialAttrs?.height ?: WindowManager.LayoutParams.WRAP_CONTENT
        val prevFitsSystemWindows = window?.decorView?.fitsSystemWindows ?: true
        @Suppress("DEPRECATION")
        val prevStatusBarColor = if (window != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.statusBarColor
        } else {
            0
        }
        @Suppress("DEPRECATION")
        val prevNavigationBarColor = if (window != null && Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.navigationBarColor
        } else {
            0
        }

        var changedEdgeToEdge = false
        var changedBackground = false
        var changedWindowElevation = false
        var changedAttrs = false
        var changedBarColors = false

        if (window != null) {
            if (edgeToEdge) {
                WindowCompat.setDecorFitsSystemWindows(window, false)
                window.setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT
                )
                changedEdgeToEdge = true
                val attrs = window.attributes
                var cutoutChanged = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    if (attrs.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS) {
                        attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                        cutoutChanged = true
                    }
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    if (attrs.layoutInDisplayCutoutMode != WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES) {
                        attrs.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                        cutoutChanged = true
                    }
                }
                if (cutoutChanged) {
                    window.attributes = attrs
                    changedAttrs = true
                }
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    window.statusBarColor = android.graphics.Color.TRANSPARENT
                    window.navigationBarColor = android.graphics.Color.TRANSPARENT
                    changedBarColors = true
                }
            }
            if (clearElevation) {
                window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
                changedBackground = true
                window.setElevation(0f)
                changedWindowElevation = true
            }
            if (clearDim || disableWindowAnimations) {
                val attrs = window.attributes
                val targetFlags = if (clearDim) {
                    attrs.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
                } else {
                    attrs.flags
                }
                val targetDim = if (clearDim) 0f else attrs.dimAmount
                val targetAnimations = if (disableWindowAnimations) 0 else attrs.windowAnimations
                if (targetFlags != attrs.flags || targetDim != attrs.dimAmount || targetAnimations != attrs.windowAnimations) {
                    attrs.flags = targetFlags
                    attrs.dimAmount = targetDim
                    attrs.windowAnimations = targetAnimations
                    window.attributes = attrs
                    changedAttrs = true
                }
            }
        }
        if (clearElevation) {
            fun zeroHierarchy() {
                if (disposed) return
                window?.setElevation(0f)
                var current: View? = view
                while (current != null) {
                    if (savedViewZ.none { it.view === current }) {
                        savedViewZ += SavedViewZ(current, current.elevation, current.translationZ)
                    }
                    current.elevation = 0f
                    current.translationZ = 0f
                    current = current.parent as? View
                }
                window?.decorView?.let { decor ->
                    if (savedViewZ.none { it.view === decor }) {
                        savedViewZ += SavedViewZ(decor, decor.elevation, decor.translationZ)
                    }
                    decor.elevation = 0f
                    decor.translationZ = 0f
                }
            }
            zeroHierarchy()
            postZero = Runnable { zeroHierarchy() }.also { view.post(it) }
        }
        onDispose {
            disposed = true
            postZero?.let(view::removeCallbacks)
            savedViewZ.forEach { saved ->
                saved.view.elevation = saved.elevation
                saved.view.translationZ = saved.translationZ
            }
            if (window != null) {
                if (changedWindowElevation) {
                    window.setElevation(prevDecorElevation)
                    window.decorView.elevation = prevDecorElevation
                    window.decorView.translationZ = prevDecorTranslationZ
                }
                if (changedBackground) {
                    window.setBackgroundDrawable(prevBackground)
                }
                if (changedAttrs || changedEdgeToEdge) {
                    val restoreAttrs = window.attributes
                    if (changedAttrs) {
                        restoreAttrs.flags = prevFlags
                        restoreAttrs.dimAmount = prevDimAmount
                        restoreAttrs.windowAnimations = prevWindowAnimations
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            restoreAttrs.layoutInDisplayCutoutMode = prevCutoutMode
                        }
                    }
                    if (changedEdgeToEdge) {
                        restoreAttrs.width = prevWidth
                        restoreAttrs.height = prevHeight
                    }
                    window.attributes = restoreAttrs
                    if (changedEdgeToEdge) {
                        window.setLayout(prevWidth, prevHeight)
                        WindowCompat.setDecorFitsSystemWindows(window, prevFitsSystemWindows)
                    }
                }
                if (changedBarColors) {
                    @Suppress("DEPRECATION")
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                        window.statusBarColor = prevStatusBarColor
                        window.navigationBarColor = prevNavigationBarColor
                    }
                }
            }
        }
    }
}

/**
 * Removes Android PopupLayout's default elevation shadow on [androidx.compose.ui.window.Popup]
 * hosts in landscape mode only (no-op in portrait), preventing rounded menus from showing an
 * unwanted rectangular window shadow behind them. Restores both elevation and translationZ on
 * dismissal or orientation change.
 */
@Composable
internal fun ClearLandscapePopupElevation() {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    if (!landscape) return
    val view = LocalView.current
    DisposableEffect(view) {
        val saved = mutableListOf<SavedViewZ>()
        var disposed = false
        fun zeroHierarchy() {
            if (disposed) return
            var current: View? = view
            while (current != null) {
                if (saved.none { it.view === current }) {
                    saved += SavedViewZ(current, current.elevation, current.translationZ)
                }
                current.elevation = 0f
                current.translationZ = 0f
                current = current.parent as? View
            }
        }
        zeroHierarchy()
        val postZero = Runnable { zeroHierarchy() }
        view.post(postZero)
        onDispose {
            disposed = true
            view.removeCallbacks(postZero)
            saved.forEach { entry ->
                entry.view.elevation = entry.elevation
                entry.view.translationZ = entry.translationZ
            }
        }
    }
}

/**
 * Landscape-only responsive Dialog shell for Settings & sub-settings dialogs.
 * Guarantees full safe-area + display-cutout + IME protection, wider ergonomic proportions,
 * scrollable content, and always-accessible action buttons even on short landscape phones.
 */
@Composable
internal fun LandscapeSettingsDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    maxWidth: Dp = 540.dp,
    shape: Shape = RoundedCornerShape(24.dp),
    containerColor: Color = LocalAppColors.current.scaffoldBackground,
    border: BorderStroke? = BorderStroke(1.dp, LocalAppColors.current.cardBorder.copy(alpha = 0.7f)),
    scrollableBody: Boolean = true,
    title: (@Composable () -> Unit)? = null,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        ConfigureLandscapeDialogWindow(clearDimAndElevation = false, edgeToEdge = true)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(onDismissRequest) { detectTapGestures { onDismissRequest() } }
                .landscapeDialogSafePadding(minHorizontal = 20.dp, minVertical = 12.dp, includeIme = true),
            contentAlignment = Alignment.Center
        ) {
            val dialogMaxWidth = minOf(maxWidth, maxWidthConstraints(this.maxWidth))
            val dialogMaxHeight = this.maxHeight.coerceAtLeast(160.dp)
            Surface(
                shape = shape,
                color = containerColor,
                border = border,
                tonalElevation = 0.dp,
                modifier = modifier
                    .widthIn(max = dialogMaxWidth)
                    .fillMaxWidth()
                    .heightIn(max = dialogMaxHeight)
                    .pointerInput(Unit) { detectTapGestures { /* keep taps inside dialog */ } }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp)
                ) {
                    if (title != null) {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            title()
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .then(if (scrollableBody) Modifier.verticalScroll(rememberScrollState()) else Modifier),
                        content = content
                    )
                    if (actions != null) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                            content = actions
                        )
                    }
                }
            }
        }
    }
}

private fun maxWidthConstraints(availableWidth: Dp): Dp =
    (availableWidth * 0.92f).coerceAtLeast(280.dp).coerceAtMost(availableWidth)
