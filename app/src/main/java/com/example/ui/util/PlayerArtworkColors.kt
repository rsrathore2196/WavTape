package com.example.ui.util

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.example.data.local.PlayerEffect
import kotlin.math.pow
import kotlin.math.roundToInt

/** Pure pixel analysis shared by prefetch and the visible player. */
internal fun extractPlayerArtworkColors(pixels: IntArray, w: Int, h: Int,
    effect: PlayerEffect = PlayerEffect.DEFAULT, includeBackdrop: Boolean = true): ExtractedTrackColors? {
    if (w <= 0 || h <= 0 || w.toLong() * h > pixels.size) return null
    // Spatial Multi-Region Analysis:
    // Partition into a 3x3 grid (9 zones):
    // 0: Top-Left (Corner)      1: Top-Center (Edge)       2: Top-Right (Corner)
    // 3: Mid-Left (Edge)        4: Mid-Center (Subject)    5: Mid-Right (Edge)
    // 6: Bottom-Left (Corner)   7: Bottom-Center (Edge)    8: Bottom-Right (Corner)
    val zoneWeights = floatArrayOf(
        2.2f, 1.8f, 2.2f,
        1.5f, 0.05f, 1.5f,
        1.8f, 1.2f, 1.8f
    )

    // A 120px palette sample usually occupies only a small fraction of the 5-bit
    // RGB cube. Keep its accumulators compact; retain bin order for identical ties.
    val slots = if (w * h < 32768) IntArray(32768) else null
    var binCount = if (slots == null) 32768 else 0
    if (slots != null) {
        for (i in 0 until w * h) {
            val pixel = pixels[i]
            if ((pixel ushr 24) < 128) continue
            val bin = (((pixel ushr 19) and 31) shl 10) or
                (((pixel ushr 11) and 31) shl 5) or ((pixel ushr 3) and 31)
            if (slots[bin] == 0) { slots[bin] = 1; binCount++ }
        }
        if (binCount == 0) return null
    }
    val activeBins = slots?.let {
        IntArray(binCount).also { bins ->
            var slot = 0
            for (bin in slots.indices) if (slots[bin] != 0) {
                bins[slot] = bin
                slots[bin] = ++slot
            }
        }
    }

    val binSumR = FloatArray(binCount)
    val binSumG = FloatArray(binCount)
    val binSumB = FloatArray(binCount)
    val binTotalW = FloatArray(binCount)
    val rawSumR = FloatArray(binCount)
    val rawSumG = FloatArray(binCount)
    val rawSumB = FloatArray(binCount)
    val binZoneMask = ShortArray(binCount)
    val populations = FloatArray(binCount)
    var opaquePopulation = 0f
    var chromaticPopulation = 0f

    val xDiv1 = w / 3
    val xDiv2 = (2 * w) / 3
    val yDiv1 = h / 3
    val yDiv2 = (2 * h) / 3

    for (y in 0 until h) {
        val rowZone = if (y < yDiv1) 0 else if (y < yDiv2) 3 else 6
        val rowOffset = y * w
        for (x in 0 until w) {
            val colZone = if (x < xDiv1) 0 else if (x < xDiv2) 1 else 2
            val zone = rowZone + colZone

            val pixel = pixels[rowOffset + x]
            val a = (pixel ushr 24) and 0xFF
            if (a < 128) continue

            val r = (pixel ushr 16) and 0xFF
            val g = (pixel ushr 8) and 0xFF
            val b = pixel and 0xFF

            val alpha = a / 255f
            val weight = zoneWeights[zone] * alpha
            val quantized = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
            val bin = slots?.get(quantized)?.minus(1) ?: quantized

            populations[bin] += alpha
            opaquePopulation += alpha
            if (isChromatic(r, g, b)) chromaticPopulation += alpha
            binSumR[bin] += r * weight
            binSumG[bin] += g * weight
            binSumB[bin] += b * weight
            binTotalW[bin] += weight
            rawSumR[bin] += r * alpha
            rawSumG[bin] += g * alpha
            rawSumB[bin] += b * alpha
            binZoneMask[bin] = (binZoneMask[bin].toInt() or (1 shl zone)).toShort()
        }
    }

    // Evaluate candidate bins:
    // Outer zone contiguity is paramount: true backgrounds occupy multiple outer zones.
    // Localized logos, watermarks, or text occupy only 1 or 2 outer zones.
    var bestBin = -1
    var bestScore = -1f

    for (i in 0 until binCount) {
        val totalW = binTotalW[i]
        if (totalW <= 0f) continue

        val mask = binZoneMask[i].toInt()
        val outerMask = mask and 0b111011111 // Exclude center zone 4
        val outerCount = Integer.bitCount(outerMask)
        if (outerCount == 0) continue

        // Spatial scale factor based on number of outer zones spanned:
        val spatialFactor = when (outerCount) {
            1 -> 0.25f
            2 -> 0.70f
            3 -> 1.40f
            4 -> 2.20f
            5 -> 3.00f
            else -> 4.00f
        }

        val score = totalW * spatialFactor
        if (score > bestScore) {
            bestScore = score
            bestBin = i
        }
    }

    if (opaquePopulation == 0f) return null
    if (bestBin < 0) bestBin = populations.indices.maxBy { populations[it] }
    fun binColor(bin: Int) = Color(
        (binSumR[bin] / binTotalW[bin]).roundToInt().coerceIn(0, 255),
        (binSumG[bin] / binTotalW[bin]).roundToInt().coerceIn(0, 255),
        (binSumB[bin] / binTotalW[bin]).roundToInt().coerceIn(0, 255))

    // White margins are often the largest "background" region. Look throughout
    // the actual cover, including its center, for a substantial colored subject.
    // A tiny logo alone must not turn otherwise monochrome art into that color.
    if (isLightNeutral(binColor(bestBin))) {
        val hasColor = chromaticPopulation >= opaquePopulation * 0.05f
        val candidate = populations.indices.filter { populations[it] > 0f }.filter { bin ->
            val c = binColor(bin)
            if (hasColor) isChromatic(c) else !isLightNeutral(c) || hasUsefulTint(c)
        }.maxByOrNull { bin ->
            val c = binColor(bin)
            val saturation = (maxOf(c.red, c.green, c.blue) - minOf(c.red, c.green, c.blue)) /
                maxOf(c.red, c.green, c.blue).coerceAtLeast(0.001f)
            populations[bin] * if (hasColor) 0.5f + saturation else 1f
        }
        if (candidate != null && (hasColor || populations[candidate] >= opaquePopulation * 0.05f)) bestBin = candidate
    }

    // Merge adjacent bins (Manhattan distance <= 1 in 5-bit space) to avoid quantization split
    val quantizedBest = activeBins?.get(bestBin) ?: bestBin
    val bestR5 = (quantizedBest shr 10) and 0x1F
    val bestG5 = (quantizedBest shr 5) and 0x1F
    val bestB5 = quantizedBest and 0x1F

    var mergedSumR = 0f
    var mergedSumG = 0f
    var mergedSumB = 0f
    var mergedTotalW = 0f

    for (dr in -1..1) {
        val r5 = bestR5 + dr
        if (r5 !in 0..31) continue
        for (dg in -1..1) {
            val g5 = bestG5 + dg
            if (g5 !in 0..31) continue
            for (db in -1..1) {
                if (kotlin.math.abs(dr) + kotlin.math.abs(dg) + kotlin.math.abs(db) > 1) continue
                val b5 = bestB5 + db
                if (b5 !in 0..31) continue
                val quantizedNeighbor = (r5 shl 10) or (g5 shl 5) or b5
                val neighborBin = slots?.get(quantizedNeighbor)?.minus(1) ?: quantizedNeighbor
                if (neighborBin >= 0 && binTotalW[neighborBin] > 0f) {
                    mergedSumR += binSumR[neighborBin]
                    mergedSumG += binSumG[neighborBin]
                    mergedSumB += binSumB[neighborBin]
                    mergedTotalW += binTotalW[neighborBin]
                }
            }
        }
    }

    val domR = if (mergedTotalW > 0f) (mergedSumR / mergedTotalW).roundToInt().coerceIn(0, 255)
        else (binSumR[bestBin] / binTotalW[bestBin]).roundToInt().coerceIn(0, 255)
    val domG = if (mergedTotalW > 0f) (mergedSumG / mergedTotalW).roundToInt().coerceIn(0, 255)
        else (binSumG[bestBin] / binTotalW[bestBin]).roundToInt().coerceIn(0, 255)
    val domB = if (mergedTotalW > 0f) (mergedSumB / mergedTotalW).roundToInt().coerceIn(0, 255)
        else (binSumB[bestBin] / binTotalW[bestBin]).roundToInt().coerceIn(0, 255)

    val dominant = playerBackdropTone(backgroundTone(Color(domR, domG, domB)))
    val scrubberColor = extractScrubberColor(
        rawSumR = rawSumR,
        rawSumG = rawSumG,
        rawSumB = rawSumB,
        populations = populations,
        activeBins = activeBins,
        slots = slots,
        opaquePopulation = opaquePopulation,
        chromaticPopulation = chromaticPopulation,
        fallbackColor = Color(domR, domG, domB)
    )
    // Scale RGB together: retain the selected hue without mixing in a white tint.
    fun scaled(factor: Float): Color {
        val scale = minOf(factor, 1f / maxOf(dominant.red, dominant.green, dominant.blue).coerceAtLeast(0.001f))
        return Color(dominant.red * scale, dominant.green * scale, dominant.blue * scale)
    }
    if (!includeBackdrop) return ExtractedTrackColors(
        dominantColor = dominant,
        accentColor = scaled(1.12f),
        vibrantColor = scaled(0.90f),
        scrubberColor = scrubberColor
    )
    val popupSample = samplePlayerArtwork(pixels, w, h)
    return ExtractedTrackColors(
        dominantColor = dominant,
        accentColor = scaled(1.12f),
        vibrantColor = scaled(0.90f),
        topEdgeColor = edgeColor(pixels, w, h, bottom = false, fallback = dominant),
        bottomEdgeColor = edgeColor(pixels, w, h, bottom = true, fallback = dominant),
        scrubberColor = scrubberColor,
        colorField = if (effect == PlayerEffect.DEFAULT) artworkColorField(popupSample) else null,
        legacyColorField = if (effect == PlayerEffect.LEGACY) legacyArtworkColorField(pixels, w, h, dominant) else null,
        popupSample = popupSample
    )
}

private fun isLightNeutral(color: Color): Boolean =
    maxOf(color.red, color.green, color.blue) >= 0.82f &&
        maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue) < 0.14f

private fun hasUsefulTint(color: Color): Boolean =
    maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue) >= 0.04f

private fun isChromatic(r: Int, g: Int, b: Int): Boolean {
    val max = maxOf(r, g, b)
    val chroma = max - minOf(r, g, b)
    return max >= 40 && chroma >= 24 && chroma.toFloat() / max >= 0.18f
}

private fun isChromatic(color: Color): Boolean = isChromatic(
    (color.red * 255).roundToInt(), (color.green * 255).roundToInt(), (color.blue * 255).roundToInt())

/** Keep the artwork's hue, limiting glare from light colors without a theme/white overlay. */
private fun backgroundTone(color: Color): Color {
    if (isLightNeutral(color) && !hasUsefulTint(color)) return Color(0xff303030)
    val luminance = color.luminance()
    val scale = if (luminance > 0.40f) (0.34f / luminance).pow(1f / 2.2f) else 1f
    return Color((color.red * scale * 255).roundToInt(),
        (color.green * scale * 255).roundToInt(), (color.blue * scale * 255).roundToInt())
}

private fun edgeColor(pixels: IntArray, w: Int, h: Int, bottom: Boolean, fallback: Color): Color {
    val rows = (h * 0.06f).roundToInt().coerceIn(1, h)
    var red = 0.0; var green = 0.0; var blue = 0.0; var total = 0.0
    var coloredRed = 0.0; var coloredGreen = 0.0; var coloredBlue = 0.0; var colored = 0.0
    var white = 0.0
    for (row in 0 until rows) {
        val y = if (bottom) h - row - 1 else row
        for (x in 0 until w) {
            val pixel = pixels[y * w + x]
            val weight = ((pixel ushr 24) and 0xff) / 255.0 * (rows - row)
            val r = (pixel ushr 16) and 0xff
            val g = (pixel ushr 8) and 0xff
            val b = pixel and 0xff
            red += r * weight; green += g * weight; blue += b * weight; total += weight
            if (isLightNeutral(Color(r, g, b))) white += weight else {
                coloredRed += r * weight; coloredGreen += g * weight; coloredBlue += b * weight; colored += weight
            }
        }
    }
    if (total == 0.0) return fallback
    // White borders must not dilute colored edges to a pale tint. If an edge is
    // entirely white, extend the cover's selected subject/background tone instead.
    if (white >= total * 0.35) {
        if (colored < total * 0.10) return fallback
        red = coloredRed; green = coloredGreen; blue = coloredBlue; total = colored
    }
    return backgroundTone(Color((red / total).roundToInt(), (green / total).roundToInt(), (blue / total).roundToInt()))
}

/**
 * Selects the dominant vibrant color across the entire album cover (including the center subject)
 * and calibrates its saturation/lightness while preserving exact hue so the track progress bar
 * glows vividly against both dark and bright backdrops.
 */
private fun extractScrubberColor(
    rawSumR: FloatArray,
    rawSumG: FloatArray,
    rawSumB: FloatArray,
    populations: FloatArray,
    activeBins: IntArray?,
    slots: IntArray?,
    opaquePopulation: Float,
    chromaticPopulation: Float,
    fallbackColor: Color
): Color {
    val hasSubstantialColor = chromaticPopulation >= opaquePopulation * 0.025f
    var bestBin = -1
    var bestScore = -1f

    if (hasSubstantialColor) {
        for (i in populations.indices) {
            val pop = populations[i]
            if (pop <= 0f) continue
            val r = (rawSumR[i] / pop / 255f).coerceIn(0f, 1f)
            val g = (rawSumG[i] / pop / 255f).coerceIn(0f, 1f)
            val b = (rawSumB[i] / pop / 255f).coerceIn(0f, 1f)

            val maxC = maxOf(r, g, b)
            val minC = minOf(r, g, b)
            val delta = maxC - minC
            if (maxC < 0.14f || delta < 0.08f) continue
            val hsvSat = delta / maxC
            if (hsvSat < 0.18f) continue

            val light = (maxC + minC) * 0.5f
            if (light !in 0.08f..0.94f) continue
            val hslSat = delta / (1f - kotlin.math.abs(2f * light - 1f)).coerceAtLeast(1e-4f)

            val share = pop / opaquePopulation
            val dominance = share.pow(0.58f) * if (share < 0.015f) 0.20f else 1f
            val vibrancy = (0.30f + 1.50f * hslSat) * (0.35f + 0.65f * hsvSat)
            val lightnessWeight = 1f - (kotlin.math.abs(light - 0.50f) * 1.10f).coerceIn(0f, 0.72f)
            val score = dominance * vibrancy * lightnessWeight
            if (score > bestScore) {
                bestScore = score
                bestBin = i
            }
        }
    }

    if (bestBin < 0) {
        return if (hasUsefulTint(fallbackColor)) {
            calibrateScrubberColor(fallbackColor.red, fallbackColor.green, fallbackColor.blue, tintedNeutral = true)
        } else {
            Color(0xFFDCDCDC)
        }
    }

    // Merge immediate 5-bit chromatic neighbors to eliminate quantization bias while keeping vibrancy pure.
    val quantizedBest = activeBins?.get(bestBin) ?: bestBin
    val bestR5 = (quantizedBest shr 10) and 0x1F
    val bestG5 = (quantizedBest shr 5) and 0x1F
    val bestB5 = quantizedBest and 0x1F

    var mergedR = 0f
    var mergedG = 0f
    var mergedB = 0f
    var mergedPop = 0f

    for (dr in -1..1) {
        val r5 = bestR5 + dr
        if (r5 !in 0..31) continue
        for (dg in -1..1) {
            val g5 = bestG5 + dg
            if (g5 !in 0..31) continue
            for (db in -1..1) {
                if (kotlin.math.abs(dr) + kotlin.math.abs(dg) + kotlin.math.abs(db) > 1) continue
                val b5 = bestB5 + db
                if (b5 !in 0..31) continue
                val neighborQuantized = (r5 shl 10) or (g5 shl 5) or b5
                val neighborBin = slots?.get(neighborQuantized)?.minus(1) ?: neighborQuantized
                if (neighborBin >= 0 && populations[neighborBin] > 0f) {
                    val np = populations[neighborBin]
                    val nr = (rawSumR[neighborBin] / np).roundToInt().coerceIn(0, 255)
                    val ng = (rawSumG[neighborBin] / np).roundToInt().coerceIn(0, 255)
                    val nb = (rawSumB[neighborBin] / np).roundToInt().coerceIn(0, 255)
                    if (neighborBin == bestBin || isChromatic(nr, ng, nb)) {
                        mergedR += rawSumR[neighborBin]
                        mergedG += rawSumG[neighborBin]
                        mergedB += rawSumB[neighborBin]
                        mergedPop += np
                    }
                }
            }
        }
    }

    val denom = if (mergedPop > 0f) mergedPop else populations[bestBin]
    val finalR = ((if (mergedPop > 0f) mergedR else rawSumR[bestBin]) / denom / 255f).coerceIn(0f, 1f)
    val finalG = ((if (mergedPop > 0f) mergedG else rawSumG[bestBin]) / denom / 255f).coerceIn(0f, 1f)
    val finalB = ((if (mergedPop > 0f) mergedB else rawSumB[bestBin]) / denom / 255f).coerceIn(0f, 1f)
    return calibrateScrubberColor(finalR, finalG, finalB, tintedNeutral = false)
}

private fun calibrateScrubberColor(r: Float, g: Float, b: Float, tintedNeutral: Boolean): Color {
    val maxC = maxOf(r, g, b)
    val minC = minOf(r, g, b)
    val delta = maxC - minC
    val l = (maxC + minC) * 0.5f
    if (delta < 1e-4f) return Color(0xFFDCDCDC)

    val h = when (maxC) {
        r -> ((g - b) / delta + if (g < b) 6f else 0f) * 60f
        g -> ((b - r) / delta + 2f) * 60f
        else -> ((r - g) / delta + 4f) * 60f
    }
    val s = delta / (1f - kotlin.math.abs(2f * l - 1f)).coerceAtLeast(1e-4f)

    // Keep the authentic album art hue while softening harsh neon saturation into a refined luminous tone.
    val sOut = if (tintedNeutral) {
        s.coerceIn(0.14f, 0.32f)
    } else {
        (s * 0.68f).coerceIn(0.30f, 0.64f)
    }
    val isDeepBlueHue = h in 210f..275f
    val minL = if (isDeepBlueHue) 0.62f else 0.58f
    val maxL = if (isDeepBlueHue) 0.74f else 0.72f
    val lOut = (l * 0.45f + 0.36f).coerceIn(minL, maxL)
    return hslToColor(h, sOut, lOut)
}

/**
 * Derives the primary and brighter gradient secondary accent pair from the extracted album art
 * scrubber color so theme-accented UI elements match the progress bar's soft luminous gradient.
 */
internal fun adaptAlbumArtAccentForTheme(scrubberColor: Color, isDark: Boolean): Pair<Color, Color> {
    val maxC = maxOf(scrubberColor.red, scrubberColor.green, scrubberColor.blue)
    val minC = minOf(scrubberColor.red, scrubberColor.green, scrubberColor.blue)
    val delta = maxC - minC
    if (delta < 1e-3f) {
        return if (isDark) {
            Color(0xFFD8D8DC) to Color(0xFFF5F5F8)
        } else {
            Color(0xFF475569) to Color(0xFF64748B)
        }
    }
    if (isDark) {
        val brighter = androidx.compose.ui.graphics.lerp(scrubberColor, Color.White, 0.46f)
        return scrubberColor to brighter
    }
    val l = (maxC + minC) * 0.5f
    val h = when (maxC) {
        scrubberColor.red -> ((scrubberColor.green - scrubberColor.blue) / delta + if (scrubberColor.green < scrubberColor.blue) 6f else 0f) * 60f
        scrubberColor.green -> ((scrubberColor.blue - scrubberColor.red) / delta + 2f) * 60f
        else -> ((scrubberColor.red - scrubberColor.green) / delta + 4f) * 60f
    }
    val s = delta / (1f - kotlin.math.abs(2f * l - 1f)).coerceAtLeast(1e-4f)
    val lightPrimary = hslToColor(h, s.coerceIn(0.36f, 0.66f), l.coerceIn(0.40f, 0.46f))
    val lightSecondary = androidx.compose.ui.graphics.lerp(lightPrimary, Color.White, 0.32f)
    return lightPrimary to lightSecondary
}

private fun hslToColor(hue: Float, saturation: Float, lightness: Float): Color {
    val h = ((hue % 360f) + 360f) % 360f
    val c = (1f - kotlin.math.abs(2f * lightness - 1f)) * saturation
    val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
    val m = lightness - c * 0.5f
    val (r1, g1, b1) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(
        ((r1 + m) * 255f).roundToInt().coerceIn(0, 255),
        ((g1 + m) * 255f).roundToInt().coerceIn(0, 255),
        ((b1 + m) * 255f).roundToInt().coerceIn(0, 255)
    )
}

