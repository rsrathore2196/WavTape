package com.example.ui.util

import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import com.example.ui.screens.listeningTime
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.PresetAccentGradient

internal fun statsShortTime(millis: Long): String = listeningTime(millis).let {
    it.first + if (millis >= 3_600_000L) " hr" else " min"
}

internal fun isLightStatsSurface(surface: Int): Boolean = ColorUtils.calculateLuminance(surface) >= 0.35

/** Moderates decorative accent chroma/tone so ribbons and borders stay balanced on light and dark cards. */
internal fun statsCardDecorAccent(accent: Color, surface: Color): Color {
    val accentHct = com.example.ui.theme.colorutilities.hct.Hct.fromInt(accent.toArgb())
    return if (isLightStatsSurface(surface.toArgb())) {
        val chroma = if (accentHct.chroma < 6.0) 0.0 else accentHct.chroma.coerceIn(24.0, 52.0)
        val tone = if (accentHct.chroma < 6.0) 48.0 else accentHct.tone.coerceIn(44.0, 62.0)
        Color(com.example.ui.theme.colorutilities.hct.Hct.from(accentHct.hue, chroma, tone).toInt())
    } else {
        if (accentHct.chroma < 6.0) accent
        else Color(com.example.ui.theme.colorutilities.hct.Hct.from(
            accentHct.hue, accentHct.chroma.coerceIn(28.0, 58.0), accentHct.tone.coerceIn(58.0, 78.0)
        ).toInt())
    }
}

/** Theme-adaptive tinted surface for stats cards: soft luminous pastel in light themes, rich velvet ink in dark themes. */
internal fun statsCardBase(accent: Color, surface: Color): Color {
    val surfaceArgb = surface.toArgb()
    val accentHct = com.example.ui.theme.colorutilities.hct.Hct.fromInt(accent.toArgb())
    val surfaceHct = com.example.ui.theme.colorutilities.hct.Hct.fromInt(surfaceArgb)
    val achromatic = accentHct.chroma < 6.0
    return if (isLightStatsSurface(surfaceArgb)) {
        val target = if (achromatic) {
            com.example.ui.theme.colorutilities.hct.Hct.from(
                surfaceHct.hue, surfaceHct.chroma.coerceAtMost(4.0), (surfaceHct.tone - 4.0).coerceIn(88.0, 93.0)
            ).toInt()
        } else {
            com.example.ui.theme.colorutilities.hct.Hct.from(
                accentHct.hue, (accentHct.chroma * 0.45).coerceIn(12.0, 24.0), 92.5
            ).toInt()
        }
        Color(ColorUtils.blendARGB(surfaceArgb, target, .86f))
    } else {
        val target = if (achromatic) {
            com.example.ui.theme.colorutilities.hct.Hct.from(
                surfaceHct.hue, surfaceHct.chroma.coerceAtMost(4.0), surfaceHct.tone.coerceIn(10.0, 15.0)
            ).toInt()
        } else {
            com.example.ui.theme.colorutilities.hct.Hct.from(
                accentHct.hue, (accentHct.chroma * 0.58).coerceIn(14.0, 32.0), (surfaceHct.tone * 0.45 + 9.0).coerceIn(12.0, 17.5)
            ).toInt()
        }
        Color(ColorUtils.blendARGB(surfaceArgb, target, .84f))
    }
}

internal fun statsCardHighlight(accent: Color, surface: Color): Color {
    val surfaceArgb = surface.toArgb()
    val light = isLightStatsSurface(surfaceArgb)
    val decor = statsCardDecorAccent(accent, surface).toArgb()
    val ink = if (light) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    var amount = if (light) .24f else .44f
    val floor = if (light) .08f else .14f
    while (amount > floor && ColorUtils.calculateContrast(ink,
            ColorUtils.blendARGB(surfaceArgb, decor, amount)) < 7.0) amount -= .04f
    return Color(ColorUtils.blendARGB(surfaceArgb, decor, amount))
}

private fun alpha(color: Int, amount: Float) = ColorUtils.setAlphaComponent(color, (amount * 255).toInt().coerceIn(0, 255))

/** Two-tone glass surface and edge lighting for either featured box on the exported image. */
internal fun drawStatsCardFrame(
    canvas: Canvas, bounds: RectF, accent: Int, surface: Int, endSurface: Int, radius: Float
) {
    val light = isLightStatsSurface(surface)
    val decor = statsCardDecorAccent(Color(accent), Color(surface)).toArgb()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val outline = Path().apply { addRoundRect(bounds, radius, radius, Path.Direction.CW) }
    canvas.save()
    canvas.clipPath(outline)
    paint.color = surface
    canvas.drawRect(bounds, paint)

    // Smooth diagonal frosted-glass gradient interior.
    val highlight = statsCardHighlight(Color(accent), Color(surface)).toArgb()
    paint.shader = LinearGradient(
        bounds.left, bounds.top, bounds.right, bounds.bottom,
        intArrayOf(highlight, surface, endSurface),
        floatArrayOf(0f, .24f, 1f),
        Shader.TileMode.CLAMP
    )
    canvas.drawRect(bounds, paint)

    // Soft top-right radial specular bloom & subtle lower-left ambient wash.
    paint.shader = RadialGradient(
        bounds.left + bounds.width() * .96f, bounds.top + bounds.height() * .06f, bounds.width() * .68f,
        intArrayOf(alpha(decor, if (light) .18f else .24f), alpha(decor, 0f)),
        null,
        Shader.TileMode.CLAMP
    )
    canvas.drawRect(bounds, paint)

    paint.shader = RadialGradient(
        bounds.left + bounds.width() * 0.14f, bounds.bottom, bounds.width() * .62f,
        intArrayOf(alpha(decor, if (light) .10f else .14f), alpha(decor, 0f)),
        null,
        Shader.TileMode.CLAMP
    )
    canvas.drawRect(bounds, paint)

    // Delicate top-edge inner glass sheen for modern sculpted depth.
    paint.shader = LinearGradient(
        bounds.left, bounds.top, bounds.left, bounds.top + bounds.height() * .24f,
        intArrayOf(
            alpha(if (light) android.graphics.Color.WHITE else decor, if (light) .30f else .11f),
            alpha(if (light) android.graphics.Color.WHITE else decor, 0f)
        ),
        null,
        Shader.TileMode.CLAMP
    )
    canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.top + bounds.height() * .24f, paint)

    // Subtle lower-right sculpted wave veil.
    val wave = Path().apply {
        moveTo(bounds.left - bounds.width() * .08f, bounds.bottom)
        cubicTo(
            bounds.left + bounds.width() * .24f, bounds.bottom + bounds.height() * .06f,
            bounds.left + bounds.width() * .56f, bounds.top + bounds.height() * .62f,
            bounds.right + bounds.width() * .08f, bounds.top + bounds.height() * .74f
        )
        lineTo(bounds.right, bounds.bottom)
        close()
    }
    paint.shader = LinearGradient(
        bounds.left, bounds.bottom, bounds.right, bounds.top + bounds.height() * .66f,
        intArrayOf(alpha(decor, .02f), alpha(decor, if (light) .16f else .07f), alpha(decor, .03f)),
        null,
        Shader.TileMode.CLAMP
    )
    canvas.drawPath(wave, paint)

    // Keep the lower highlights subdued beneath names and artist credits.
    paint.style = Paint.Style.STROKE
    for (offset in listOf(-.015f, .055f)) {
        val ribbon = Path().apply {
            moveTo(bounds.left - bounds.width() * .08f, bounds.bottom + bounds.height() * offset)
            cubicTo(
                bounds.left + bounds.width() * .28f, bounds.bottom + bounds.height() * (.05f + offset),
                bounds.left + bounds.width() * .64f, bounds.top + bounds.height() * (.64f + offset),
                bounds.right + bounds.width() * .08f, bounds.top + bounds.height() * (.70f + offset)
            )
        }
        paint.shader = LinearGradient(
            bounds.left, bounds.bottom, bounds.right, bounds.top + bounds.height() * .7f,
            intArrayOf(alpha(decor, 0f), alpha(decor, if (light) .08f else .035f), alpha(decor, if (light) .20f else .08f), alpha(decor, .04f)),
            floatArrayOf(0f, .42f, .76f, 1f),
            Shader.TileMode.CLAMP
        )
        paint.strokeWidth = bounds.width() * .032f
        canvas.drawPath(ribbon, paint)
        paint.strokeWidth = (bounds.width() * .0035f).coerceAtLeast(1f)
        paint.shader = LinearGradient(
            bounds.left, bounds.bottom, bounds.right, bounds.top + bounds.height() * .7f,
            intArrayOf(alpha(decor, 0f), alpha(decor, if (light) .34f else .12f), alpha(decor, 0f)),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(ribbon, paint)
    }
    canvas.restore()

    // Crisp dual-layer glass rim border.
    paint.shader = null
    paint.style = Paint.Style.STROKE
    val inset = bounds.width() * .004f
    val rim = RectF(bounds).apply { inset(inset, inset) }
    paint.strokeWidth = (bounds.width() * .012f).coerceAtLeast(2f)
    paint.color = alpha(decor, if (light) .08f else .11f)
    canvas.drawRoundRect(rim, radius, radius, paint)
    paint.strokeWidth = (bounds.width() * .0045f).coerceIn(1.1f, 1.8f)
    paint.shader = LinearGradient(
        bounds.left, bounds.top, bounds.right, bounds.bottom,
        if (light) intArrayOf(alpha(android.graphics.Color.WHITE, .75f), alpha(decor, .26f), alpha(decor, .54f))
        else intArrayOf(alpha(decor, .76f), alpha(decor, .26f), alpha(decor, .68f)),
        null,
        Shader.TileMode.CLAMP
    )
    canvas.drawRoundRect(rim, radius, radius, paint)
}

private const val STATS_ARTWORK_WIDTH = 720f

internal data class StatsPosterPalette(
    val isDark: Boolean,
    val background: List<Color>,
    val upperGlow: Color,
    val lowerGlow: Color,
    val featureStart: Color,
    val featureEnd: Color,
    val readableAccent: PresetAccentGradient,
    val brandGradient: PresetAccentGradient
)

internal fun statsPosterPalette(
    isDark: Boolean, accents: PresetAccentGradient, brandAccents: PresetAccentGradient = accents
): StatsPosterPalette {
    val base = if (isDark) Color(0xFF23262F) else Color(0xFFF7F7FA)
    val midpoint = lerp(accents.start, accents.end, .5f)
    val background = listOf(
        lerp(base, accents.start, if (isDark) .48f else .29f),
        lerp(base, midpoint, if (isDark) .35f else .20f),
        lerp(base, accents.end, if (isDark) .43f else .30f)
    )
    val upperGlow = lerp(accents.start, Color.White, .68f).copy(alpha = if (isDark) .11f else .20f)
    val lowerGlow = lerp(accents.end, Color.White, .49f).copy(alpha = if (isDark) .09f else .13f)
    val featureBase = if (isDark) Color(0xFF2C303A) else Color(0xFFFDFDFE)
    val featureTint = if (isDark) .42f else .34f
    // Account for both fades when selecting legible artwork and rank colours.
    val contrastSurfaces = background.flatMap { listOf(it, upperGlow.compositeOver(lowerGlow.compositeOver(it))) }
    // The upper-right lockup only crosses the opening tones and the edge of the upper glow.
    val brandSurfaces = background.take(2).map { upperGlow.copy(alpha = upperGlow.alpha / 2).compositeOver(it) }
    fun readableGradient(gradient: PresetAccentGradient, surfaces: List<Color>) = PresetAccentGradient(
        LiquidGlass.contrastColor(gradient.start, surfaces, 4.6f),
        LiquidGlass.contrastColor(gradient.end, surfaces, 4.6f)
    )
    return StatsPosterPalette(
        isDark, background, upperGlow, lowerGlow,
        lerp(featureBase, accents.start, featureTint),
        lerp(featureBase, accents.end, featureTint),
        readableGradient(accents, contrastSurfaces),
        readableGradient(brandAccents, brandSurfaces)
    )
}

internal fun Canvas.drawBrandBitmap(bitmap: Bitmap, bounds: RectF, gradient: PresetAccentGradient?) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    if (gradient == null) {
        drawBitmap(bitmap, null, bounds, paint)
        return
    }
    val layer = saveLayer(bounds, null)
    drawBitmap(bitmap, null, bounds, paint)
    val extent = (bounds.width() + bounds.height()) / 2f
    paint.shader = LinearGradient(bounds.left, bounds.top, bounds.left + extent, bounds.top + extent,
        gradient.start.toArgb(), gradient.end.toArgb(), Shader.TileMode.CLAMP)
    paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
    drawRect(bounds, paint)
    restoreToCount(layer)
}

internal fun drawStatsPosterBackground(canvas: Canvas, palette: StatsPosterPalette, height: Float) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            0f, 0f, STATS_ARTWORK_WIDTH, height, palette.background.map(Color::toArgb).toIntArray(),
            null, Shader.TileMode.CLAMP
        )
    }
    canvas.drawRect(0f, 0f, STATS_ARTWORK_WIDTH, height, paint)

    paint.shader = RadialGradient(
        92f, height * .14f, 620f,
        intArrayOf(palette.upperGlow.toArgb(), palette.upperGlow.copy(alpha = 0f).toArgb()),
        null, Shader.TileMode.CLAMP
    )
    canvas.drawRect(0f, 0f, STATS_ARTWORK_WIDTH, height, paint)

    paint.shader = RadialGradient(
        575f, height * .89f, 690f,
        intArrayOf(palette.lowerGlow.toArgb(), palette.lowerGlow.copy(alpha = 0f).toArgb()),
        null, Shader.TileMode.CLAMP
    )
    canvas.drawRect(0f, 0f, STATS_ARTWORK_WIDTH, height, paint)
}
