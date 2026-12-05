package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.example.performance.BackgroundWorkCoordinator

internal val Transition<Boolean>.coversSettingsDetail: Boolean
    get() = currentState || targetState || isRunning

/** Move the measured page as one layer and keep it mounted through the return slide. */
@Composable
internal fun SettingsDetailOverlay(transition: Transition<Boolean>, content: @Composable () -> Unit) {
    val progress = transition.animateFloat(transitionSpec = {
        tween(if (targetState) 280 else 240, easing = FastOutSlowInEasing)
    }, label = "settings_detail_slide") { if (it) 1f else 0f }
    val moving = transition.currentState != transition.targetState || transition.isRunning
    DisposableEffect(moving) {
        val lease = if (moving) BackgroundWorkCoordinator.navigationBusy() else null
        onDispose { lease?.close() }
    }
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    if (transition.coversSettingsDetail) {
        Box(Modifier.fillMaxSize().clipToBounds().pointerInput(Unit) {
            // The revealed strip belongs to the transition until the page settles.
            awaitPointerEventScope { while (true) awaitPointerEvent() }
        }) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                translationX = size.width * (1f - progress.value.coerceIn(0f, 1f)) * direction
            }) { content() }
        }
    }
}
