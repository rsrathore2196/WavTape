package com.example.ui.util

import android.graphics.Canvas
import android.graphics.BlurMaskFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import com.example.ui.screens.listeningTime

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

/** Recorded once per size/palette, not rebuilt while scrolling or on every frame. */
internal fun Modifier.statsCardDecoration(accent: Color, surface: Color): Modifier = drawWithCache {
    val picture = Picture()
    val canvas = picture.beginRecording(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
    drawStatsCardFrame(canvas, RectF(0f, 0f, size.width, size.height), accent.toArgb(), surface.toArgb(), 24.dp.toPx())
    picture.endRecording()
    onDrawBehind { drawIntoCanvas { it.nativeCanvas.drawPicture(picture) } }
}

private fun alpha(color: Int, amount: Float) = ColorUtils.setAlphaComponent(color, (amount * 255).toInt().coerceIn(0, 255))

/** Same static edge lighting and glass ribbon detail for the cards and exported artwork, adapted for light and dark surfaces. */
internal fun drawStatsCardFrame(canvas: Canvas, bounds: RectF, accent: Int, surface: Int, radius: Float) {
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
        intArrayOf(
            highlight,
            surface,
            ColorUtils.blendARGB(surface, decor, if (light) .13f else .18f)
        ),
        floatArrayOf(0f, if (light) .48f else .46f, 1f),
        Shader.TileMode.CLAMP
    )
    canvas.drawRect(bounds, paint)

    // Soft top-right radial specular bloom & subtle lower-left ambient wash.
    paint.shader = RadialGradient(
        bounds.right * 0.96f, bounds.top + bounds.height() * 0.06f, bounds.width() * .68f,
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
        intArrayOf(alpha(decor, .02f), alpha(decor, if (light) .16f else .20f), alpha(decor, .06f)),
        null,
        Shader.TileMode.CLAMP
    )
    canvas.drawPath(wave, paint)

    // Refined twin silk-wave accent strokes.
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
            intArrayOf(alpha(decor, 0f), alpha(decor, if (light) .08f else .10f), alpha(decor, if (light) .20f else .24f), alpha(decor, .04f)),
            floatArrayOf(0f, .42f, .76f, 1f),
            Shader.TileMode.CLAMP
        )
        paint.strokeWidth = bounds.width() * .032f
        canvas.drawPath(ribbon, paint)
        paint.strokeWidth = (bounds.width() * .0035f).coerceAtLeast(1f)
        paint.shader = LinearGradient(
            bounds.left, bounds.bottom, bounds.right, bounds.top + bounds.height() * .7f,
            intArrayOf(alpha(decor, 0f), alpha(decor, if (light) .34f else .46f), alpha(decor, 0f)),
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

internal val STATS_LOGO_CYAN: Int = android.graphics.Color.rgb(0, 229, 255)
internal val STATS_LOGO_AZURE: Int = android.graphics.Color.rgb(0, 122, 255)
internal val STATS_LOGO_COBALT: Int = android.graphics.Color.rgb(0, 76, 255)

/** Balanced WavTape logo-matched gradient stops shared by the exported poster and the Listening Stats screen. */
internal fun statsPosterGradientStops(light: Boolean): IntArray = if (light) {
    intArrayOf(
        android.graphics.Color.rgb(162, 204, 232), // #A2CCE8 calm cerulean mist
        android.graphics.Color.rgb(181, 217, 240), // #B5D9F0 soft glacier sky
        android.graphics.Color.rgb(156, 200, 230), // #9CC8E6 serene coastal sky
        android.graphics.Color.rgb(135, 185, 223)  // #87B9DF cool azure mist
    )
} else {
    intArrayOf(
        android.graphics.Color.rgb(20, 64, 124),   // #14407C rich royal sapphire
        android.graphics.Color.rgb(15, 53, 106),   // #0F356A deep ocean cobalt
        android.graphics.Color.rgb(17, 70, 126),   // #11467E luminous cobalt blue
        android.graphics.Color.rgb(14, 90, 136)    // #0E5A88 ocean cyan-teal
    )
}

/** Applies the exact WavTape Listening Stats gradient atmosphere to the live screen in both portrait & landscape. */
internal fun Modifier.listeningStatsPageBackground(isDark: Boolean): Modifier = drawWithCache {
    val light = !isDark
    val w = size.width.coerceAtLeast(1f)
    val h = size.height.coerceAtLeast(1f)
    val maxDim = maxOf(w, h)
    val stops = statsPosterGradientStops(light)
    val picture = Picture()
    val canvas = picture.beginRecording(w.toInt(), h.toInt())
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    paint.shader = LinearGradient(
        0f, 0f, w, h,
        stops,
        floatArrayOf(0f, 0.35f, 0.70f, 1f),
        Shader.TileMode.CLAMP
    )
    canvas.drawRect(0f, 0f, w, h, paint)

    if (light) {
        paint.shader = RadialGradient(
            w * 0.12f, h * 0.10f, maxDim * 0.56f,
            intArrayOf(alpha(STATS_LOGO_CYAN, 0.14f), alpha(STATS_LOGO_AZURE, 0.05f), alpha(STATS_LOGO_CYAN, 0f)),
            floatArrayOf(0f, 0.54f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        paint.shader = RadialGradient(
            w * 0.84f, h * 0.88f, maxDim * 0.62f,
            intArrayOf(alpha(STATS_LOGO_AZURE, 0.18f), alpha(STATS_LOGO_CYAN, 0.08f), alpha(STATS_LOGO_AZURE, 0f)),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
    } else {
        paint.shader = RadialGradient(
            w * 0.12f, h * 0.10f, maxDim * 0.56f,
            intArrayOf(alpha(STATS_LOGO_COBALT, 0.34f), alpha(STATS_LOGO_AZURE, 0.14f), alpha(STATS_LOGO_COBALT, 0f)),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        paint.shader = RadialGradient(
            w * 0.14f, h * 0.56f, maxDim * 0.52f,
            intArrayOf(alpha(STATS_LOGO_CYAN, 0.18f), alpha(STATS_LOGO_AZURE, 0.06f), alpha(STATS_LOGO_CYAN, 0f)),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        paint.shader = RadialGradient(
            w * 0.82f, h * 0.88f, maxDim * 0.66f,
            intArrayOf(alpha(STATS_LOGO_CYAN, 0.28f), alpha(STATS_LOGO_AZURE, 0.14f), alpha(STATS_LOGO_COBALT, 0f)),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
    }

    // Subtle bottom flowing wave ribbon matching the exported stats image.
    val ribbon = Path().apply {
        moveTo(-w * 0.10f, h * 0.93f)
        cubicTo(w * 0.24f, h * 0.99f, w * 0.52f, h * 0.80f, w * 1.10f, h * 0.94f)
    }
    paint.style = Paint.Style.STROKE
    paint.shader = LinearGradient(
        0f, h * 0.80f, w, h,
        intArrayOf(
            alpha(STATS_LOGO_COBALT, if (light) 0.16f else 0.34f),
            alpha(STATS_LOGO_CYAN, if (light) 0.22f else 0.42f),
            alpha(STATS_LOGO_AZURE, if (light) 0.16f else 0.32f)
        ),
        floatArrayOf(0f, 0.52f, 1f),
        Shader.TileMode.CLAMP
    )
    paint.maskFilter = BlurMaskFilter(24f, BlurMaskFilter.Blur.NORMAL)
    paint.strokeWidth = 22f
    canvas.drawPath(ribbon, paint)

    picture.endRecording()
    onDrawBehind { drawIntoCanvas { it.nativeCanvas.drawPicture(picture) } }
}

internal fun drawStatsPosterBackground(canvas: Canvas, accent: Int, surface: Int = android.graphics.Color.rgb(2, 10, 24)) {
    val light = isLightStatsSurface(surface)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val height = (canvas.height / 1.5f).coerceAtLeast(1280f)
    val logoCyan = STATS_LOGO_CYAN
    val logoAzure = STATS_LOGO_AZURE
    val logoCobalt = STATS_LOGO_COBALT

    paint.shader = LinearGradient(
        0f, 0f, 720f, height,
        statsPosterGradientStops(light),
        floatArrayOf(0f, 0.35f, 0.70f, 1f),
        Shader.TileMode.CLAMP
    )
    canvas.drawRect(0f, 0f, 720f, height, paint)

    if (light) {
        // Soft top-left cyan wash & bottom-right azure aurora (keeps top-right logo clean and avoids harsh glare).
        paint.shader = RadialGradient(
            84f, 120f, 480f,
            intArrayOf(alpha(logoCyan, 0.14f), alpha(logoAzure, 0.05f), alpha(logoCyan, 0f)),
            floatArrayOf(0f, 0.54f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, 720f, height, paint)

        paint.shader = RadialGradient(
            100f, height * 0.56f, 480f,
            intArrayOf(alpha(logoAzure, 0.10f), alpha(logoAzure, 0f)),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, 720f, height, paint)

        paint.shader = RadialGradient(
            570f, height * 0.90f, 580f,
            intArrayOf(alpha(logoAzure, 0.20f), alpha(logoCyan, 0.08f), alpha(logoAzure, 0f)),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, 720f, height, paint)
    } else {
        // Balanced luminous cobalt & cyan depth (rich and vivid, never crushed to near-black).
        paint.shader = RadialGradient(
            76f, 110f, 460f,
            intArrayOf(alpha(logoCobalt, 0.34f), alpha(logoAzure, 0.14f), alpha(logoCobalt, 0f)),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, 720f, height, paint)

        paint.shader = RadialGradient(
            90f, height * 0.56f, 480f,
            intArrayOf(alpha(logoCyan, 0.22f), alpha(logoAzure, 0.08f), alpha(logoCyan, 0f)),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, 720f, height, paint)

        paint.shader = RadialGradient(
            560f, height * 0.90f, 620f,
            intArrayOf(alpha(logoCyan, 0.32f), alpha(logoAzure, 0.16f), alpha(logoCobalt, 0f)),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, 720f, height, paint)
    }

    // Bottom flowing wave ribbons only (upper top-right glowing lines removed for a clean brand lockup).
    val bottomBase = maxOf(1280f, height)
    val ribbons = listOf(
        Path().apply {
            moveTo(-80f, bottomBase - 86f)
            cubicTo(160f, bottomBase - 12f, 356f, bottomBase - 249f, 794f, bottomBase - 69f)
        },
        Path().apply {
            moveTo(-80f, bottomBase - 175f)
            cubicTo(196f, bottomBase - 90f, 395f, bottomBase - 32f, 788f, bottomBase - 62f)
        }
    )
    val ribbonBloom = LinearGradient(
        0f, bottomBase - 240f, 720f, bottomBase,
        intArrayOf(
            alpha(logoCobalt, if (light) 0.26f else 0.58f),
            alpha(logoAzure, if (light) 0.34f else 0.68f),
            alpha(logoCyan, if (light) 0.28f else 0.62f)
        ),
        floatArrayOf(0f, 0.52f, 1f),
        Shader.TileMode.CLAMP
    )
    val ribbonCore = LinearGradient(
        0f, bottomBase - 240f, 720f, bottomBase,
        intArrayOf(
            alpha(logoAzure, if (light) 0.40f else 0.80f),
            alpha(logoCyan, if (light) 0.48f else 0.90f),
            alpha(logoCobalt, if (light) 0.36f else 0.76f)
        ),
        floatArrayOf(0f, 0.55f, 1f),
        Shader.TileMode.CLAMP
    )
    val ribbonHighlight = LinearGradient(
        0f, bottomBase - 240f, 720f, bottomBase,
        intArrayOf(
            if (light) alpha(logoAzure, 0.66f) else ColorUtils.blendARGB(logoCyan, android.graphics.Color.WHITE, 0.48f),
            if (light) alpha(logoCyan, 0.74f) else ColorUtils.blendARGB(logoAzure, android.graphics.Color.WHITE, 0.52f),
            if (light) alpha(logoCobalt, 0.62f) else ColorUtils.blendARGB(logoCyan, android.graphics.Color.WHITE, 0.44f)
        ),
        floatArrayOf(0f, 0.5f, 1f),
        Shader.TileMode.CLAMP
    )
    for (path in ribbons) {
        paint.style = Paint.Style.STROKE
        paint.shader = ribbonBloom
        paint.maskFilter = BlurMaskFilter(22f, BlurMaskFilter.Blur.NORMAL)
        paint.strokeWidth = 28f
        canvas.drawPath(path, paint)

        paint.shader = ribbonCore
        paint.maskFilter = BlurMaskFilter(7f, BlurMaskFilter.Blur.NORMAL)
        paint.strokeWidth = 9f
        canvas.drawPath(path, paint)

        paint.shader = ribbonHighlight
        paint.maskFilter = null
        paint.strokeWidth = 1.5f
        canvas.drawPath(path, paint)
    }
}
