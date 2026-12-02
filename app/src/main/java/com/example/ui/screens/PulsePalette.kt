package com.example.ui.screens

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.example.ui.theme.WavTapeOcean
import com.example.ui.theme.WavTapeTeal

internal val PulseIce = Color(0xFF78CAFF)
internal val PulseMint = Color(0xFF82EAD3)
internal val PulseInk = Color(0xFF071B25)

internal fun pulseAccentGradient(alpha: Float = 1f) = Brush.horizontalGradient(
    listOf(WavTapeOcean.copy(alpha = alpha), WavTapeTeal.copy(alpha = alpha))
)

internal fun pulseReplayColors(tealMix: Float): List<Color> {
    val ocean = lerp(PulseInk, WavTapeOcean, .39f)
    val teal = lerp(PulseInk, WavTapeTeal, .31f)
    return listOf(
        lerp(ocean, teal, tealMix),
        lerp(ocean, teal, .63f).let { lerp(PulseInk, it, .63f) },
        lerp(PulseInk, teal, .23f)
    )
}
