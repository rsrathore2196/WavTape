package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Size
import com.example.data.model.MusicTrack
import com.example.performance.AppDispatchers
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LightAppColors
import com.example.ui.theme.applyAlbumArtAccent
import com.example.ui.util.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerArtworkColorsTest {
    private fun hsl(color: Color) = FloatArray(3).also { ColorUtils.colorToHSL(color.toArgb(), it) }
    private inline fun sample(fill: Int, body: (Bitmap) -> Unit) {
        val bitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        try { bitmap.eraseColor(fill); body(bitmap) } finally { bitmap.recycle() }
    }

    @Test fun largeCoverAreasWinOverASmallBrightLogo() = sample(0xff1838bc.toInt()) { bitmap ->
        for (y in 0 until 4) for (x in 0 until bitmap.width) bitmap.setPixel(x, y, 0xffff2040.toInt())
        val expectedHue = hsl(Color(0xff1838bc))[0]
        val colors = extractPlayerArtworkColors(bitmap, dark = true)!!
        for (color in listOf(colors.dominantColor, colors.accentColor, colors.vibrantColor)) {
            assertEquals("A small red logo must not recolor the blue cover", expectedHue, hsl(color)[0], 5f)
        }
    }

    @Test fun sharedAccentRanksTheNeutralBackgroundAheadOfTheVibrantSubject() = sample(0xff101010.toInt()) { bitmap ->
        for (y in 30 until 90) for (x in 30 until 90) bitmap.setPixel(x, y, 0xff00b8e0.toInt())
        val full = extractPlayerArtworkColors(bitmap, dark = true)!!
        val simple = extractPlayerArtworkColors(bitmap, dark = true, includeBackdrop = false)!!
        assertEquals(full.artworkAccents, simple.artworkAccents)
        assertEquals(ArtworkAccents(Color(0xff101010), Color(0xff00b8e0)), full.artworkAccents)
        assertTrue(full.dominantColor.luminance() < 0.05f)
    }

    @Test fun themeAccentUsesCoverPopulationAndASecondDistinctHue() = sample(0xff2850b8.toInt()) { bitmap ->
        for (y in 95 until 120) for (x in 0 until 120) bitmap.setPixel(x, y, 0xffd86818.toInt())
        for (x in 0 until 120) bitmap.setPixel(x, 0, 0xffe00050.toInt())
        val accents = extractArtworkAccents(bitmap)!!
        assertEquals(Color(0xff2850b8), accents.primary)
        assertEquals(Color(0xffd86818), accents.secondary)
        val theme = applyAlbumArtAccent(DarkAppColors, accents.primary, accents.secondary)
        for ((cover, surface) in listOf(accents.primary to theme.primaryAccent, accents.secondary!! to theme.secondaryAccent)) {
            assertEquals(hsl(cover)[0], hsl(surface)[0], 1f)
            assertTrue(hsl(surface)[1] < hsl(cover)[1])
        }
    }

    @Test fun nearbyHuesWinOverASmallerMoreSaturatedColor() = sample(0xff6078a0.toInt()) { bitmap ->
        for (y in 72 until 120) for (x in 0 until 120) {
            bitmap.setPixel(x, y, if (y < 108) 0xff284878.toInt() else 0xfff85800.toInt())
        }
        assertEquals(ArtworkAccents(Color(0xff6078a0), Color(0xff284878)), extractArtworkAccents(bitmap))
    }

    @Test fun twoDominantGreysStayDistinctInAppearanceAndInTheScrubber() = sample(0xff202020.toInt()) { bitmap ->
        for (y in 80 until 120) for (x in 0 until 120) bitmap.setPixel(x, y, 0xff686868.toInt())
        for (x in 0 until 120) bitmap.setPixel(x, 0, 0xffe00050.toInt())
        val accents = extractArtworkAccents(bitmap)!!
        val second = accents.secondary!!
        assertEquals(ArtworkAccents(Color(0xff202020), Color(0xff686868)), accents)
        for (base in listOf(DarkAppColors, LightAppColors)) {
            val theme = applyAlbumArtAccent(base, accents.primary, second)
            assertTrue(theme.primaryAccent.luminance() < theme.secondaryAccent.luminance())
            assertEquals(0f, hsl(theme.primaryAccent)[1], .01f)
            assertEquals(0f, hsl(theme.secondaryAccent)[1], .01f)
        }
        assertTrue(readableArtworkProgressColor(accents.primary).luminance() < readableArtworkProgressColor(second).luminance())
    }

    @Test fun singleColorCoverHasNoInventedSecondSwatch() = sample(0xff909090.toInt()) { bitmap ->
        assertEquals(ArtworkAccents(Color(0xff909090), null), extractArtworkAccents(bitmap))
    }

    @Test fun transparentPaddingDoesNotDiluteVisibleCoverSwatches() = sample(0) { bitmap ->
        for (y in 40 until 60) for (x in 40 until 70) {
            bitmap.setPixel(x, y, if (x < 60) 0xff2850b8.toInt() else 0xffd86818.toInt())
        }
        val palette = extractPlayerArtworkColors(bitmap, dark = true)!!.artworkAccents!!
        assertEquals(Color(0xff2850b8), palette.primary)
        assertEquals(Color(0xffd86818), palette.secondary)
    }

    @Test fun darkPlayerLiftsDarkSeekColorsWithoutAlteringHueOrBrightColors() {
        val deepBlue = Color(0xff102ba0)
        val brightTeal = Color(0xff00d0c0)
        val adjustedBlue = readableArtworkProgressColor(deepBlue)
        val adjustedBlack = readableArtworkProgressColor(Color.Black)
        assertTrue(adjustedBlue.luminance() >= 0.38f)
        assertEquals(hsl(deepBlue)[0], hsl(adjustedBlue)[0], 1f)
        assertEquals(brightTeal, readableArtworkProgressColor(brightTeal))
        assertTrue(adjustedBlack.luminance() >= 0.38f)
        assertEquals(adjustedBlack.red, adjustedBlack.blue, 0f)
    }

    @Test fun playerAdaptsOnlyAlbumArtBackgroundColorNotCenterSubject() = sample(0xffb81424.toInt()) { bitmap ->
        // Red background with a large grey subject (e.g. suit/portrait) in the center
        val centerCanvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint().apply { color = 0xff646464.toInt() }
        centerCanvas.drawRect(24f, 24f, 96f, 110f, paint)
        val colors = extractPlayerArtworkColors(bitmap, dark = true)!!
        val expectedRedHue = hsl(Color(0xffb81424))[0]
        assertEquals("Player background must adapt the red album art background, not the grey center figure",
            expectedRedHue, hsl(colors.dominantColor)[0], 8f)
        assertTrue("Background color must be saturated red, not desaturated grey", hsl(colors.dominantColor)[1] > 0.40f)
    }

    @Test fun neutralCoversDoNotAcquireAnUnrelatedVibrantColor() = sample(android.graphics.Color.WHITE) { bitmap ->
        for (y in 0 until 4) for (x in 0 until bitmap.width) bitmap.setPixel(x, y, android.graphics.Color.RED)
        val colors = extractPlayerArtworkColors(bitmap, dark = true)!!
        assertEquals(0f, hsl(colors.dominantColor)[1], 0.02f)
        assertEquals(0f, hsl(colors.accentColor)[1], 0.02f)
        assertEquals(0f, hsl(colors.vibrantColor)[1], 0.02f)
    }

    @Test fun blackAndWhiteArtworkRemainValidPalettes() {
        for (fill in listOf(android.graphics.Color.BLACK, android.graphics.Color.WHITE)) sample(fill) { bitmap ->
            for (dark in listOf(true, false)) {
                val colors = extractPlayerArtworkColors(bitmap, dark)!!
                assertEquals(0f, hsl(colors.dominantColor)[1], 0.02f)
                assertEquals(0f, hsl(colors.accentColor)[1], 0.02f)
            }
        }
    }

    @Test fun colorModeDoesNotShadeOrRecolorTheArtworkPalette() = sample(0xffd02844.toInt()) { bitmap ->
        val dark = extractPlayerArtworkColors(bitmap, true)!!
        val light = extractPlayerArtworkColors(bitmap, false)!!
        assertEquals(hsl(dark.dominantColor)[0], hsl(light.dominantColor)[0], 1f)
        assertEquals(hsl(dark.dominantColor)[1], hsl(light.dominantColor)[1], 0.02f)
        assertEquals(dark, light)
        assertTrue(kotlin.math.abs(0xd0 - android.graphics.Color.red(dark.dominantColor.toArgb())) <= 8)
        assertTrue(kotlin.math.abs(0x28 - android.graphics.Color.green(dark.dominantColor.toArgb())) <= 8)
        assertTrue(kotlin.math.abs(0x44 - android.graphics.Color.blue(dark.dominantColor.toArgb())) <= 8)
    }

    @Test fun samplingPreservesResolvedCoverMetadataWithoutReplacingTheFullSizeMemoryEntry() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val metadata = ArtworkRequestMetadata("https://i.ytimg.com/vi/catalog/hqdefault.jpg", 1200)
        val cover = ImageRequest.Builder(context).data("https://art.example/resolved-provider.jpg")
            .setParameter(ARTWORK_METADATA_PARAMETER, metadata, null).size(1080).allowHardware(true).build()
        val sample = playerPaletteRequest(cover)
        assertEquals(cover.data, sample.data)
        assertEquals(metadata.copy(providerUrl = cover.data.toString(), targetSize = 120, preserveAspectRatio = true, allowVideoFallback = false),
            sample.parameters.value<ArtworkRequestMetadata>(ARTWORK_METADATA_PARAMETER))
        assertEquals(Size(120, 120), sample.sizeResolver.size())
        assertFalse(sample.allowHardware)
        assertEquals(Bitmap.Config.ARGB_8888, sample.bitmapConfig)
        assertSame(AppDispatchers.Artwork, sample.decoderDispatcher)
        assertEquals(CachePolicy.READ_ONLY, sample.memoryCachePolicy)
        val header = playerHeaderArtworkRequest(cover)
        assertEquals(cover.data, header.data)
        assertEquals(metadata.copy(providerUrl = cover.data.toString(), targetSize = 192),
            header.parameters.value<ArtworkRequestMetadata>(ARTWORK_METADATA_PARAMETER))
        assertEquals(Size(192, 192), header.sizeResolver.size())
        assertEquals(CachePolicy.READ_ONLY, header.memoryCachePolicy)
        assertTrue(header.allowHardware)
        assertEquals(Size(260, 260), playerHeaderArtworkRequest(cover, 260).sizeResolver.size())
        assertTrue(cover.allowHardware)
        assertEquals(Size(1080, 1080), cover.sizeResolver.size())
    }

    @Test fun resolvedArtworkChangesInvalidateColorsButAudioUrlRefreshesDoNot() {
        val track = MusicTrack("track", "Title", "Artist", "Album", 180_000, "catalog-cover", "audio")
        fun key(song: MusicTrack = track, art: String = "resolved-cover") =
            playerPaletteKey(song, true, Color.Blue, Color.Black, art)
        assertNotEquals(key(), key(art = "replacement-cover"))
        assertNotEquals(key(), key(track.copy(album = "Corrected album")))
        assertEquals(key(), key(track.copy(audioUrl = "refreshed-signed-url", bitrateKbps = 320)))
        assertEquals(key(), playerPaletteKey(track, false, Color.Red, Color.White, "resolved-cover"))
    }

    @Test fun gradientBackgroundExtractsCoherentDominantTone() = sample(0xff6a1b9a.toInt()) { bitmap ->
        // Top half purple (0xff6a1b9a), bottom half orange (0xffef6c00)
        for (y in 60 until 120) for (x in 0 until 120) bitmap.setPixel(x, y, 0xffef6c00.toInt())
        val purpleHue = hsl(Color(0xff6a1b9a))[0]
        val orangeHue = hsl(Color(0xffef6c00))[0]
        val colors = extractPlayerArtworkColors(bitmap, dark = true)!!
        val domHue = hsl(colors.dominantColor)[0]
        val matchesPurple = kotlin.math.abs(domHue - purpleHue) < 15f
        val matchesOrange = kotlin.math.abs(domHue - orangeHue) < 15f
        assertTrue("Dominant color must match one of the background gradient tones", matchesPurple || matchesOrange)
    }

    @Test fun subjectTouchingBottomEdgeDoesNotOverpowerTopAndCornerBackground() = sample(0xff00796b.toInt()) { bitmap ->
        // Teal background with subject touching the bottom center edge
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint().apply { color = 0xff3e2723.toInt() }
        canvas.drawRect(30f, 65f, 90f, 120f, paint)
        val expectedTealHue = hsl(Color(0xff00796b))[0]
        val colors = extractPlayerArtworkColors(bitmap, dark = true)!!
        assertEquals("Background must adapt teal background despite subject touching bottom edge",
            expectedTealHue, hsl(colors.dominantColor)[0], 8f)
    }

    @Test fun cacheKeyInvalidatesPalettesWithoutSeparateEdgeColors() {
        val track = MusicTrack("track_1", "Song", "Artist", "Album", 200_000, "cover_url", "audio_url")
        val key = playerPaletteKey(track, true, Color.White, Color.Black, "cover_url")
        assertTrue("Key must start with album-bg-colors-v10", key.startsWith("album-bg-colors-v10|"))
        assertFalse("Flat edge palettes must be re-extracted", key.startsWith("album-bg-colors-v9|"))
    }

    @Test fun oppositeEdgesKeepTheirActualColorsEvenWithALargeCenterSubject() {
        for ((top, bottom) in listOf(0xff6a1b9a.toInt() to 0xffef6c00.toInt(),
            android.graphics.Color.BLACK to 0xff777777.toInt(),
            0xff777777.toInt() to android.graphics.Color.BLACK)) sample(top) { bitmap ->
            for (y in 60 until 120) for (x in 0 until 120) bitmap.setPixel(x, y, bottom)
            android.graphics.Canvas(bitmap).drawRect(12f, 15f, 108f, 105f,
                android.graphics.Paint().apply { color = android.graphics.Color.GREEN })
            for (dark in listOf(true, false)) {
                val colors = extractPlayerArtworkColors(bitmap, dark)!!
                assertEquals("Header must match the top, independently of the subject", top, colors.topEdgeColor.toArgb())
                assertEquals("Controls must match the bottom, independently of the top", bottom, colors.bottomEdgeColor.toArgb())
            }
        }
    }

    @Test fun transparentPixelsDoNotDarkenEdgesAndMissingEdgesUseTheArtworkPalette() =
        sample(0xff3868a8.toInt()) { bitmap ->
            for (y in 0 until 8) for (x in 0 until 60) bitmap.setPixel(x, y, android.graphics.Color.TRANSPARENT)
            for (y in 112 until 120) for (x in 0 until 120) bitmap.setPixel(x, y, android.graphics.Color.TRANSPARENT)
            val colors = extractPlayerArtworkColors(bitmap, true)!!
            assertEquals(Color(0xff3868a8), colors.topEdgeColor)
            assertEquals(colors.dominantColor, colors.bottomEdgeColor)
        }

    @Test fun tinyCoversHaveValidIndependentEdges() {
        val bitmap = Bitmap.createBitmap(1, 2, Bitmap.Config.ARGB_8888)
        try {
            bitmap.setPixel(0, 0, android.graphics.Color.RED)
            bitmap.setPixel(0, 1, android.graphics.Color.BLUE)
            val colors = extractPlayerArtworkColors(bitmap, true)!!
            assertEquals(Color.Red, colors.topEdgeColor)
            assertEquals(Color.Blue, colors.bottomEdgeColor)
        } finally { bitmap.recycle() }
    }
}
