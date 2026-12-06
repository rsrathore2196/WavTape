package com.example.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.example.data.local.ListeningPeriod

internal data class PeriodContent<T>(
    val period: ListeningPeriod,
    val value: T
)

internal data class PeriodTransition<T>(
    val content: PeriodContent<T>,
    val pending: Boolean,
    val animation: Modifier
)

/** Keep the label and its data together while an uncached period loads. */
@Composable
internal fun <T> rememberPeriodTransition(
    period: ListeningPeriod,
    value: T,
    ready: Boolean,
    onSwap: () -> Unit
): PeriodTransition<T> {
    val incoming = PeriodContent(period, value)
    var retained by remember { mutableStateOf(incoming) }
    val latest by rememberUpdatedState(incoming)
    val swap by rememberUpdatedState(onSwap)
    val opacity = remember { Animatable(1f) }
    val animation = remember(opacity) {
        Modifier.graphicsLayer {
            alpha = opacity.value
            translationY = (1f - opacity.value) * 8.dp.toPx()
        }
    }
    val pending = retained.period != period
    SideEffect {
        if (!pending && retained != incoming) retained = incoming
    }
    LaunchedEffect(period, ready) {
        if (retained.period != period && ready) {
            opacity.animateTo(.46f, tween(90))
            retained = latest
            swap()
        }
        if (opacity.value != 1f) opacity.animateTo(1f, tween(210))
    }
    return PeriodTransition(if (pending) retained else incoming, pending, animation)
}

@Composable
internal fun BoxScope.PeriodLoadingLine(pending: Boolean, color: Color) {
    if (pending) {
        LinearProgressIndicator(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp),
            color = color,
            trackColor = Color.Transparent
        )
    }
}
