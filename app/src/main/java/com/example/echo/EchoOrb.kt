package com.example.echo

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.components.rememberVisibleInfiniteFloat
import com.example.ui.theme.LocalAppColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

private const val SPOKES = 64
private val radialX = FloatArray(SPOKES) { cos(2 * PI * it / SPOKES).toFloat() }
private val radialY = FloatArray(SPOKES) { sin(2 * PI * it / SPOKES).toFloat() }

@Composable
internal fun EchoOrb(
    size: Dp,
    visual: State<EchoVisual>,
    phase: EchoPhase,
    label: String,
    onClick: () -> Unit
) {
    val listening = phase == EchoPhase.Listening
    val processing = phase == EchoPhase.Identifying
    val colors = LocalAppColors.current
    val cyan = if (colors.isDark) Color(0xFF77F2FF) else Color(0xFF117EAA)
    val indigo = if (colors.isDark) Color(0xFF8795FF) else Color(0xFF4944AE)
    val violet = if (colors.isDark) Color(0xFFCC97FF) else Color(0xFF8B3EBD)
    val accent = remember(colors.primaryAccent, indigo) { lerp(indigo, colors.primaryAccent, .20f) }
    val time = rememberVisibleInfiniteFloat(0f, (2 * PI).toFloat(),
        infiniteRepeatable(tween(if (processing) 1250 else 2900, easing = LinearEasing)), "Echo orb")
    val path = remember { Path() }
    val smoothed = remember { FloatArray(ECHO_BANDS) }
    val oldWave = remember { FloatArray(ECHO_WAVE_POINTS) }
    val levelAndPitch = remember { FloatArray(2) }
    val palette = remember(cyan, accent, violet) {
        List(33) { index ->
            if (index <= 16) lerp(cyan, accent, index / 16f) else lerp(accent, violet, (index - 16) / 16f)
        }
    }
    val core = remember(colors.isDark) {
        if (colors.isDark) listOf(Color(0x756471B4), Color(0xF21E234B), Color(0xDF261439))
        else listOf(Color(0xF9FFFFFF), Color(0xE2CCD8FD), Color(0xF4DBC6FF))
    }
    Box(Modifier.size(size).clip(CircleShape).clickable(enabled = !processing, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = label }.testTag("echo_orb").drawWithCache {
        val radius = this.size.minDimension * .5f
        val center = Offset(this.size.width * .5f, this.size.height * .5f)
        val body = radius * .69f
        val coreFill = Brush.radialGradient(core, center.copy(y = center.y - body * .53f), body * 1.6f)
        val highlight = Brush.radialGradient(listOf(Color.White.copy(alpha = .40f), Color.Transparent),
            center - Offset(body * .34f, body * .53f), body * .72f)
        onDrawBehind {
            val t = time.value
            val frame = if (listening) visual.value else EchoVisual.Quiet
            val motionOff = t >= (2 * PI).toFloat()
            val blend = if (motionOff) 1f else .32f
            levelAndPitch[0] += (frame.level - levelAndPitch[0]) * blend
            val pitch = if (frame.pitch > 0) (ln(frame.pitch / 125f) / ln(12f)).coerceIn(0f, 1f) else .35f
            levelAndPitch[1] += (pitch - levelAndPitch[1]) * blend
            val activity = if (listening) levelAndPitch[0] else 0f
            for (i in smoothed.indices) smoothed[i] += (frame.bands[i] - smoothed[i]) * blend
            for (i in oldWave.indices) oldWave[i] += (frame.wave[i] - oldWave[i]) * blend
            val breathing = if (listening || processing || motionOff) 0f else (1 + sin(t)) * .012f
            val hue = palette[(levelAndPitch[1] * 32).toInt().coerceIn(0, 32)]
            val glow = if (listening) activity * .3f else .12f + breathing
            drawCircle(hue.copy(alpha = .04f + glow * .25f), body * 1.30f, style = Stroke(9.dp.toPx()))
            drawCircle(hue.copy(alpha = .06f + glow * .35f), body * 1.18f, style = Stroke(10.dp.toPx()))
            scale(1f + activity * .10f + breathing, pivot = center) {
                drawCircle(coreFill, body)
                drawCircle(highlight, body)
                drawCircle(hue.copy(alpha = .45f), body, style = Stroke(1.dp.toPx()))
                drawCircle(hue.copy(alpha = .13f + glow * .36f), body + 5.dp.toPx(), style = Stroke(1.dp.toPx()))
            }
            if (processing) {
                for (i in 0..2) {
                    val orbit = body + radius * (.09f + i * .085f)
                    drawArc(palette[6 + i * 10].copy(alpha = .68f), t * (57.296f + i * 17f) + i * 120f,
                        100f - i * 14f, false, center - Offset(orbit, orbit),
                        androidx.compose.ui.geometry.Size(orbit * 2, orbit * 2), style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round))
                }
            } else {
                for (i in radialX.indices) {
                    val band = if (i < ECHO_BANDS) i else SPOKES - i - 1
                    val energy = if (listening) smoothed[band] else 0f
                    val direction = Offset(radialX[i], radialY[i])
                    val start = radius * .79f
                    val end = start + radius * (.018f + energy * .157f)
                    drawLine(palette[band].copy(alpha = .28f + energy * .71f),
                        center + direction * start, center + direction * end, 1.65.dp.toPx(), StrokeCap.Round)
                }
            }
            path.reset()
            val width = body * 1.53f
            for (i in oldWave.indices) {
                val position = i.toFloat() / (oldWave.size - 1)
                val envelope = sin(PI.toFloat() * position)
                val y = when {
                    listening -> oldWave[i] * activity * body * .66f
                    processing -> sin(position * 16 + t) * .11f * body
                    else -> sin(position * 16 - t) * (.11f + breathing) * body
                }
                val x = center.x + (position - .5f) * width
                if (i == 0) path.moveTo(x, center.y) else path.lineTo(x, center.y + y * envelope)
            }
            drawPath(path, hue.copy(alpha = .22f + glow), style = Stroke(5.dp.toPx(), cap = StrokeCap.Round))
            drawPath(path, if (colors.isDark) lerp(hue, Color.White, .35f) else hue,
                style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        }
    })
}
