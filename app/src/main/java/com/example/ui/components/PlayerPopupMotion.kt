package com.example.ui.components

import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.view.WindowManager
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.example.performance.BackgroundWorkCoordinator
import com.example.ui.util.ClearLandscapePopupElevation
import com.example.ui.util.ConfigureLandscapeDialogWindow
import com.example.ui.util.landscapeDialogSafePadding
import com.example.ui.util.landscapeSafeHorizontalPadding

internal val LocalPlayerPopupMotion = compositionLocalOf<(() -> Unit)?> { null }

/** Defer optional process work until the popup has reached its resting frame. */
@Composable
internal fun PrioritizePlayerPopupMotion(moving: Boolean) {
    DisposableEffect(moving) {
        val lease = if (moving) BackgroundWorkCoordinator.navigationBusy() else null
        onDispose { lease?.close() }
    }
}

/** Capture the clicked pill once. Screen coordinates also work across the new dialog window. */
internal class PlayerPopupAnchor {
    private var coordinates: LayoutCoordinates? = null

    fun update(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
    }

    fun capture(): Rect? {
        val layout = coordinates?.takeIf { it.isAttached } ?: return null
        val topLeft = layout.localToScreen(Offset.Zero)
        val bottomRight = layout.localToScreen(Offset(layout.size.width.toFloat(), layout.size.height.toFloat()))
        if (!topLeft.isSpecified || !bottomRight.isSpecified) return null
        return Rect(topLeft, bottomRight).takeUnless { it.isEmpty }
    }
}

internal fun LayoutCoordinates.centerOnScreen(): Offset =
    localToScreen(Offset(size.width / 2f, size.height / 2f))

/** The card is laid out once at its final size. The layer travels and scales from the pill. */
internal fun Modifier.anchoredPlayerPopupMotion(
    origin: Rect?,
    dialogCenter: State<Offset>,
    expansion: State<Float>,
    opacity: State<Float>,
    fallbackScale: () -> Float,
    fallbackSlide: Dp = 0.dp
): Modifier = graphicsLayer {
    val remaining = 1f - expansion.value
    val center = dialogCenter.value
    val pill = origin?.takeIf { center.isSpecified && size.width > 0f && size.height > 0f }
    val initialX = pill?.let { (it.width / size.width).coerceAtMost(1f) } ?: fallbackScale()
    val initialY = pill?.let { (it.height / size.height).coerceAtMost(1f) } ?: initialX
    scaleX = 1f - (1f - initialX) * remaining
    scaleY = 1f - (1f - initialY) * remaining
    translationX = (pill?.let { it.center.x - center.x } ?: 0f) * remaining
    translationY = (pill?.let { it.center.y - center.y } ?: fallbackSlide.toPx()) * remaining
    alpha = opacity.value
}

/** Full-window host gives the card room to travel between the pill and the center. */
@Composable
internal fun AnchoredPlayerPopupDialog(
    origin: Rect?,
    onDismiss: () -> Unit,
    decorFitsSystemWindows: Boolean = false,
    animated: Boolean = origin != null,
    landscapeScrimAlpha: Float = 0f,
    symmetricLandscapeSafeInsets: Boolean = false,
    content: @Composable (Modifier, () -> Unit) -> Unit
) {
    val dismissAction = rememberUpdatedState(onDismiss)
    val visible = remember { MutableTransitionState(false) }
    var closing by remember { mutableStateOf(false) }
    val dismiss = remember(animated) {
        { if (animated) closing = true else dismissAction.value() }
    }
    val motion = if (animated) rememberTransition(visible, label = "pill_popup_presentation") else null
    val expansion = motion?.animateFloat(transitionSpec = {
        tween(if (targetState) 220 else 140, easing = FastOutSlowInEasing)
    }, label = "pill_popup_expansion") { if (it) 1f else 0f }
    val opacity = motion?.animateFloat(transitionSpec = {
        tween(if (targetState) 180 else 120)
    }, label = "pill_popup_opacity") { if (it) 1f else 0f }
    val center = remember { mutableStateOf(Offset.Unspecified) }
    val positioned by remember { derivedStateOf { center.value.isSpecified } }
    val readMotion: () -> Unit = remember(expansion, center) { { expansion?.value; center.value } }
    if (animated) {
        PrioritizePlayerPopupMotion(visible.currentState != !closing || !visible.isIdle)
        LaunchedEffect(positioned, closing) { visible.targetState = positioned && !closing }
        LaunchedEffect(closing, visible.currentState, visible.targetState, visible.isIdle) {
            if (closing && visible.isIdle && !visible.currentState && !visible.targetState) dismissAction.value()
        }
    }
    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = decorFitsSystemWindows)
    ) {
        val view = LocalView.current
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        KeepPlayerPopupWindowClear(disableWindowAnimations = animated)
        if (!landscape) {
            DisposableEffect(view, decorFitsSystemWindows) {
                val root = view.rootView
                val elevation = root.elevation
                val translationZ = root.translationZ
                if (decorFitsSystemWindows) {
                    root.elevation = 0f
                    root.translationZ = 0f
                }
                onDispose {
                    if (decorFitsSystemWindows) {
                        root.elevation = elevation
                        root.translationZ = translationZ
                    }
                }
            }
        }
        val scrimModifier = if (landscape && landscapeScrimAlpha > 0f) {
            Modifier.background(Color.Black.copy(alpha = landscapeScrimAlpha * (opacity?.value ?: 1f)))
        } else Modifier
        val safePaddingModifier = if (landscape) {
            Modifier.landscapeDialogSafePadding(
                minHorizontal = 12.dp,
                minVertical = 12.dp,
                symmetricHorizontal = symmetricLandscapeSafeInsets
            )
        } else {
            Modifier.landscapeSafeHorizontalPadding(false)
        }
        Box(
            Modifier.fillMaxSize()
                .then(scrimModifier)
                .then(safePaddingModifier)
                .onGloballyPositioned { center.value = it.centerOnScreen() }
                .pointerInput(dismiss) { detectTapGestures { dismiss() } },
            contentAlignment = Alignment.Center
        ) {
            val cardMotion = if (expansion != null && opacity != null) Modifier.anchoredPlayerPopupMotion(origin, center, expansion, opacity,
                fallbackScale = { if (visible.targetState) .95f else .97f }) else Modifier
            CompositionLocalProvider(LocalPlayerPopupMotion provides readMotion) {
                content(cardMotion.pointerInput(Unit) { detectTapGestures { /* Keep taps inside the card. */ } }, dismiss)
            }
        }
    }
}

@Composable
internal fun KeepPlayerPopupWindowClear(disableWindowAnimations: Boolean = false) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    if (landscape) {
        ConfigureLandscapeDialogWindow(
            clearDimAndElevation = true,
            edgeToEdge = true,
            disableWindowAnimations = disableWindowAnimations
        )
        return
    }
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    DisposableEffect(window, disableWindowAnimations) {
        val prevBackground = window?.decorView?.background
        val initialAttrs = window?.attributes
        val prevFlags = initialAttrs?.flags ?: 0
        val prevDimAmount = initialAttrs?.dimAmount ?: 0f
        val prevAnimations = initialAttrs?.windowAnimations ?: 0
        var changedAttrs = false
        if (window != null) {
            window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
            val attributes = window.attributes
            val clearFlags = attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
            val animations = if (disableWindowAnimations) 0 else attributes.windowAnimations
            if (clearFlags != attributes.flags || attributes.dimAmount != 0f || attributes.windowAnimations != animations) {
                // The composed panel owns the animation. Apply window changes together before it travels.
                attributes.flags = clearFlags
                attributes.dimAmount = 0f
                attributes.windowAnimations = animations
                window.attributes = attributes
                changedAttrs = true
            }
        }
        onDispose {
            if (window != null) {
                window.setBackgroundDrawable(prevBackground)
                if (changedAttrs) {
                    val restoreAttrs = window.attributes
                    restoreAttrs.flags = prevFlags
                    restoreAttrs.dimAmount = prevDimAmount
                    restoreAttrs.windowAnimations = prevAnimations
                    window.attributes = restoreAttrs
                }
            }
        }
    }
}

@Composable
internal fun PlayerOptionsDropdown(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    shape: Shape,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val visibility = remember { MutableTransitionState(false) }
    val scroll = rememberScrollState()
    if (!expanded && !visibility.currentState && !visibility.targetState && visibility.isIdle) return

    PrioritizePlayerPopupMotion(visibility.currentState != expanded || !visibility.isIdle)
    val motion = rememberTransition(visibility, label = "player_options_menu")
    val scale = motion.animateFloat(transitionSpec = {
        tween(if (targetState) 220 else 160, easing = FastOutSlowInEasing)
    }, label = "menu_scale") { if (it) 1f else .91f }
    val opacity = motion.animateFloat(transitionSpec = {
        tween(if (targetState) 160 else 140, easing = LinearOutSlowInEasing)
    }, label = "menu_alpha") { if (it) 1f else 0f }
    val pivot = remember { mutableStateOf<TransformOrigin?>(null) }
    val positioned by remember { derivedStateOf { pivot.value != null } }
    LaunchedEffect(expanded, positioned) { visibility.targetState = expanded && positioned }
    val config = LocalConfiguration.current
    val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
    val margin = with(LocalDensity.current) { (if (landscape) 10.dp else 48.dp).roundToPx() }
    val horizontalMargin = with(LocalDensity.current) { (if (landscape) 16.dp else 0.dp).roundToPx() }
    val maxPopupHeight = (config.screenHeightDp - if (landscape) 20 else 72).coerceAtLeast(160).dp
    val maxPopupWidth = (config.screenWidthDp - 24).coerceAtLeast(180).dp
    val position = remember(margin, horizontalMargin) {
        PlayerOptionsPosition(margin, horizontalMargin) { pivot.value = it }
    }

    Popup(
        popupPositionProvider = position,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true)
    ) {
        ClearLandscapePopupElevation()
        Surface(
            modifier = Modifier
                .widthIn(max = maxPopupWidth)
                .heightIn(max = maxPopupHeight)
                .graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                    alpha = opacity.value
                    transformOrigin = pivot.value ?: TransformOrigin.Center
                }.playerPopupGlass(shape, onMotion = { scale.value; pivot.value }),
            shape = shape,
            color = playerPopupSurfaceColor()
        ) {
            Column(
                modifier = modifier
                    .padding(vertical = if (landscape || config.screenHeightDp < 620) 4.dp else 8.dp)
                    .width(IntrinsicSize.Max)
                    .verticalScroll(scroll),
                content = content
            )
        }
    }
}

private class PlayerOptionsPosition(
    private val margin: Int,
    private val horizontalMargin: Int = 0,
    private val onPivotChanged: (TransformOrigin) -> Unit
) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection,
        popupContentSize: IntSize): IntOffset {
        val width = popupContentSize.width
        val height = popupContentSize.height
        val maxX = (windowSize.width - width).coerceAtLeast(0)
        val maxY = (windowSize.height - height).coerceAtLeast(0)
        val hInset = horizontalMargin.coerceAtMost(maxX / 2)
        val minX = hInset
        val clampedMaxX = (maxX - hInset).coerceAtLeast(minX)
        val left = anchorBounds.left
        val right = anchorBounds.right - width
        val x = (if (layoutDirection == LayoutDirection.Ltr) listOf(left, right) else listOf(right, left))
            .firstOrNull { it in minX..clampedMaxX }
            ?: if (anchorBounds.center.x < windowSize.width / 2) minX else clampedMaxX
        val inset = margin.coerceAtMost(maxY / 2)
        val y = listOf(anchorBounds.bottom, anchorBounds.top - height, anchorBounds.top - height / 2)
            .firstOrNull { it in inset..(maxY - inset) }
            ?: if (anchorBounds.center.y < windowSize.height / 2) inset else maxY - inset

        fun pivot(coordinate: Int, offset: Int, length: Int) =
            ((coordinate - offset).toFloat() / length.coerceAtLeast(1)).coerceIn(0f, 1f)
        onPivotChanged(TransformOrigin(pivot(anchorBounds.center.x, x, width), pivot(anchorBounds.center.y, y, height)))
        return IntOffset(x, y)
    }
}
