package com.example.ui.screens

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

internal val PulseOcean = Color(0xFF298DEB)
internal val PulseTeal = Color(0xFF1DD1AB)
internal val PulseIce = Color(0xFF78CAFF)
internal val PulseMint = Color(0xFF82EAD3)
internal val PulseInk = Color(0xFF071B25)

internal fun pulseAccentGradient(alpha: Float = 1f) = Brush.horizontalGradient(
    listOf(PulseOcean.copy(alpha = alpha), PulseTeal.copy(alpha = alpha))
)

internal fun pulseReplayColors(tealMix: Float): List<Color> {
    val ocean = lerp(PulseInk, PulseOcean, .39f)
    val teal = lerp(PulseInk, PulseTeal, .31f)
    return listOf(
        lerp(ocean, teal, tealMix),
        lerp(ocean, teal, .63f).let { lerp(PulseInk, it, .63f) },
        lerp(PulseInk, teal, .23f)
    )
}
