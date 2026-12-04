package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import androidx.core.graphics.ColorUtils
import com.example.data.local.ListeningPeriod
import com.example.data.local.ListeningTotal
import com.example.data.local.MusicDatabase
import com.example.data.local.TrackEntity
import com.example.data.local.ThemePresets
import com.example.data.repository.ListeningSummary
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LightAppColors
import com.example.ui.theme.applyAlbumArtAccent
import com.example.ui.theme.brandGradient
import com.example.ui.theme.resolveAppThemeColors
import com.example.ui.util.*
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.Fetcher
import coil.request.Options
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ListeningStatsImageTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun song(index: Int, plays: Long = 2) = ListeningTotal("o", "2026-10", "song", "song-$index",
        "track-$index", "Song $index", "Artist $index", "UC_$index", "", 180_000L, "", 60_000L, plays)

    @Before fun resetProviderRootsForTheFreshTestApplication() {
        // Robolectric creates a new cache directory per test; AndroidX's static roots otherwise outlive it.
        val roots = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
        (roots.get(null) as MutableMap<*, *>).clear()
    }

    @Test fun recapExportUsesTheAlbumArtAccentForTheLockupAndRetainsThePosterPalette() {
        val summary = ListeningSummary(120_000, 2, emptyList(), emptyList())
        for (colors in listOf(DarkAppColors, LightAppColors)) {
            val adapted = applyAlbumArtAccent(colors, androidx.compose.ui.graphics.Color(0xFFDE3153))
            val base = ListeningStatsImage.requestForMode(summary, ListeningPeriod.WEEKLY, colors.isDark, colors).palette
            val poster = ListeningStatsImage.requestForMode(summary, ListeningPeriod.WEEKLY, colors.isDark, adapted).palette
            assertNotEquals(base.brandGradient, poster.brandGradient)
            assertEquals(base, poster.copy(brandGradient = base.brandGradient))
        }
    }

    @Test fun replayPosterRecolorsOnlyItsLockupWhenAnAlbumArtGradientIsSupplied() {
        val adapted = applyAlbumArtAccent(DarkAppColors, androidx.compose.ui.graphics.Color(0xFFDE3153))
        val gradient = adapted.brandGradient(androidx.compose.ui.graphics.Color(0xFF243968))
        val original = PulseReplayShareImage.renderSummary(context, replayFixture(), null, null)
        val recolored = PulseReplayShareImage.renderSummary(context, replayFixture(), null, gradient)
        try {
            assertEquals(original.getPixel(30, 400), recolored.getPixel(30, 400))
            val changed = (110 until 166).sumOf { y ->
                (750 until 1008).count { x -> original.getPixel(x, y) != recolored.getPixel(x, y) }
            }
            assertTrue("The replay poster lockup uses the supplied accent gradient", changed > 300)
        } finally {
            original.recycle()
            recolored.recycle()
        }
    }

    @Test fun exportCountsUseAllDistinctListeningRowsWithoutChangingTopFiveOrQualifiedPlayRules() {
        val songs = (1..8).map { song(it) } + song(1).copy(origin = "backup", listenedMs = 30_000)
        val artists = songs.map { it.copy(kind = "artist", identity = it.artistId) }
        val result = ListeningSummary.from(songs + song(9, plays = 0), artists)
        assertEquals(9, result.songCount)
        assertEquals(8, result.artistCount)
        assertEquals(5, result.songs.size)
        assertEquals(5, result.artists.size)
        assertEquals(18, result.plays)
        assertEquals(570_000, result.millis)
        assertEquals("song-1", result.songs.first().identity)
    }

    @Test fun posterUsesSelectedPeriodActualTotalsAndProfileNameIncludingEmptyAndHours() {
        val request = ListeningStatsImage.requestForMode(ListeningSummary(900_000, 12, emptyList(), emptyList(), 22, 16),
            ListeningPeriod.MONTHLY, isDark = true)
        val text = listeningStatsPosterText(request, "  Maya  ")
        assertEquals("Maya's Listening History", text.subtitle)
        assertEquals("15", text.value)
        assertEquals("MINUTES LISTENED", text.unit)
        assertEquals("12 Plays · 22 songs · 16 artists", text.totals)
        assertEquals("Your Listening History", listeningStatsPosterText(request, " ").subtitle)
        assertEquals("HOURS LISTENED", listeningStatsPosterText(request.copy(summary = request.summary.copy(millis = 7_200_000)), "Maya").unit)
    }

    @Test fun highResolutionPosterContainsActualArtworkAndNeverRecyclesSharedCachedBitmaps() {
        val rows = (1..5).map { song(it) }
        val summary = ListeningSummary(900_000, 10, rows, rows.map { it.copy(kind = "artist") }, 22, 16)
        val request = ListeningStatsImage.requestForMode(summary, ListeningPeriod.WEEKLY, isDark = true)
        val songArt = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        val artistArt = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.YELLOW) }
        val images = rows.flatMap { listOf("song:" + it.identity to songArt, "artist:" + it.identity to artistArt) }.toMap()
        val poster = ListeningStatsImage.render(context, request, "Maya", images)
        try {
            assertEquals(1080, poster.width); assertEquals(1920, poster.height)
            fun pixel(x: Int, y: Int) = poster.getPixel((x * 1.5).toInt(), (y * 1.5).toInt())
            assertEquals(Color.MAGENTA, pixel(100, 490))
            assertEquals(Color.YELLOW, pixel(445, 499))
            assertNotEquals("Artist portraits are circular, not square", Color.YELLOW, pixel(417, 471))
            assertEquals(Color.MAGENTA, pixel(430, 985))
            assertEquals(Color.YELLOW, pixel(90, 985))
            assertFalse(songArt.isRecycled); assertFalse(artistArt.isRecycled)
            File("/tmp/listening-stats-poster.png").outputStream().use { poster.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { poster.recycle(); songArt.recycle(); artistArt.recycle() }
    }

    @Test fun fullFeaturedNamesWrapWithoutEllipsisAndThePosterRetainsEveryLine() {
        val title = "Phir Aur Kya Chahiye (From Zara Hatke Zara Bachke) — Extended Original Recording"
        val artist = "Arijit Singh, Sachin-Jigar and Amitabh Bhattacharya"
        for (name in listOf(title, artist)) {
            val layout = ListeningStatsImage.wrappedFeatureName(name)
            assertTrue(layout.lineCount > 1)
            assertEquals(name.length, layout.getLineEnd(layout.lineCount - 1))
            for (line in 0 until layout.lineCount) assertEquals(0, layout.getEllipsisCount(line))
        }
        val row = song(1).copy(title = title, artist = artist)
        val request = ListeningStatsImage.requestForMode(ListeningSummary(60_000, 2, listOf(row), listOf(row.copy(kind = "artist"))),
            ListeningPeriod.WEEKLY, isDark = true)
        val poster = ListeningStatsImage.render(context, request, "Maya")
        try {
            val expectedName = ListeningStatsImage.wrappedFeatureName(title)
            assertTrue("The complete featured name must fit above the image's bottom margin",
                poster.height >= ((1033 + expectedName.height + 48) * 1.5).toInt())
            File("/tmp/listening-stats-full-names-poster.png").outputStream().use { poster.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { poster.recycle() }
    }

    @Test fun themedLockupPreservesTheSuppliedSilhouetteAtExportResolution() {
        val lockup = checkNotNull(context.getDrawable(R.drawable.wavtape_lockup))
        val bounds = ListeningStatsImage.brandLockupPixelBounds(lockup.intrinsicWidth, lockup.intrinsicHeight)
        val mask = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
        val summary = ListeningSummary(0, 0, emptyList(), emptyList())
        val preset = ThemePresets.allPresets.first { it.name == "Golden Ember" }
        try {
            lockup.setBounds(0, 0, bounds.width(), bounds.height())
            lockup.draw(android.graphics.Canvas(mask))
            for (dark in listOf(false, true)) {
                val theme = resolveAppThemeColors(dark, preset.toCustomThemeState())
                val request = ListeningStatsImage.requestForMode(summary, ListeningPeriod.WEEKLY, dark, theme)
                val poster = ListeningStatsImage.render(context, request, "Maya")
                try {
                    val gradient = request.palette.brandGradient
                    var compared = 0
                    for (y in 1 until bounds.height() - 1) for (x in 1 until bounds.width() - 1) {
                        if (Color.alpha(mask.getPixel(x, y)) < 252) continue
                        val ratio = (x + y + 1f) / (bounds.width() + bounds.height())
                        val expected = ColorUtils.blendARGB(gradient.start.toArgb(), gradient.end.toArgb(), ratio)
                        val actual = poster.getPixel(bounds.left + x, bounds.top + y)
                        assertTrue("Opaque artwork uses the theme gradient",
                            kotlin.math.abs(Color.red(expected) - Color.red(actual)) <= 4 &&
                                kotlin.math.abs(Color.green(expected) - Color.green(actual)) <= 4 &&
                                kotlin.math.abs(Color.blue(expected) - Color.blue(actual)) <= 4)
                        compared++
                    }
                    assertTrue("The logo and wordmark stay crisp", compared > 1200)
                } finally { poster.recycle() }
            }
        } finally { mask.recycle() }
    }

    @Test fun everyPresetRendersItsOwnSoftBackgroundWithReadableTextInBothModes() {
        val summary = ListeningSummary(900_000, 10, emptyList(), emptyList())
        for (dark in listOf(false, true)) {
            val gradients = ThemePresets.allPresets.map { preset ->
                val theme = resolveAppThemeColors(dark, preset.toCustomThemeState())
                val request = ListeningStatsImage.requestForMode(summary, ListeningPeriod.WEEKLY, dark, theme)
                val poster = ListeningStatsImage.render(context, request, "Maya")
                try {
                    val upper = poster.getPixel(20, 160)
                    val lower = poster.getPixel(poster.width - 21, (poster.height * .94f).toInt())
                    assertNotEquals("${preset.name} retains both gradient stops", upper, lower)
                    val primaryText = if (dark) Color.WHITE else 0xFF0F172A.toInt()
                    for (surface in request.palette.background.map { it.toArgb() } + listOf(upper, lower)) {
                        assertTrue("${preset.name} title contrast", ColorUtils.calculateContrast(primaryText, surface) >= 4.5)
                        val accent = request.palette.readableAccent
                        assertTrue("${preset.name} ranking contrast", ColorUtils.calculateContrast(accent.start.toArgb(), surface) >= 4.5)
                        assertTrue("${preset.name} totals contrast", ColorUtils.calculateContrast(accent.end.toArgb(), surface) >= 4.5)
                    }
                    val brand = request.palette.brandGradient
                    val brandBackground = poster.getPixel(poster.width - 67, 147)
                    assertTrue("${preset.name} wordmark start contrast", ColorUtils.calculateContrast(brand.start.toArgb(), brandBackground) >= 4.5)
                    assertTrue("${preset.name} wordmark end contrast", ColorUtils.calculateContrast(brand.end.toArgb(), brandBackground) >= 4.5)
                    upper to lower
                } finally { poster.recycle() }
            }
            assertEquals("Each preset has its own export gradient", ThemePresets.allPresets.size, gradients.toSet().size)
        }
    }

    @Test fun creationProducesRealPngShareGrantsReadAccessAndSaveCopiesTheSameImage() = runBlocking {
        val request = ListeningStatsImage.requestForMode(ListeningSummary(0, 0, emptyList(), emptyList()), ListeningPeriod.LIFETIME, isDark = true)
        val file = ListeningStatsImage.create(context, request, "Maya")
        try {
            val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            assertEquals(1080, bitmap.width); assertEquals(1920, bitmap.height); bitmap.recycle()
            val share = ListeningStatsImage.shareIntent(context, file)
            assertEquals(Intent.ACTION_SEND, share.action); assertEquals("image/png", share.type)
            assertTrue(share.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            val uri = share.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
            assertEquals("content", uri.scheme); assertEquals(context.packageName + ".provider", uri.authority)
            assertEquals(uri, share.clipData!!.getItemAt(0).uri)
            val output = ByteArrayOutputStream()
            val destination = Uri.parse("content://test/stats-image.png")
            org.robolectric.Shadows.shadowOf(context.contentResolver).registerOutputStream(destination, output)
            ListeningStatsImage.save(context, file, destination)
            assertArrayEquals(file.readBytes(), output.toByteArray())
        } finally { file.delete() }
    }

    @Test fun lowerPosterGuttersRemainASmoothGradient() {
        val summary = ListeningSummary(0, 0, emptyList(), emptyList())
        for (dark in listOf(true, false)) {
            val request = ListeningStatsImage.requestForMode(summary, ListeningPeriod.WEEKLY, isDark = dark)
            val poster = ListeningStatsImage.render(context, request, "Maya")
            try {
                for (x in listOf(20, poster.width - 21)) {
                    // The gutters sit outside the artwork panels and expose the background.
                    for (y in (poster.height * .84f).toInt() until poster.height) {
                        val above = poster.getPixel(x, y - 1)
                        val below = poster.getPixel(x, y)
                        val jump = maxOf(
                            kotlin.math.abs(Color.red(above) - Color.red(below)),
                            kotlin.math.abs(Color.green(above) - Color.green(below)),
                            kotlin.math.abs(Color.blue(above) - Color.blue(below))
                        )
                        assertTrue("Unexpected line in the lower background at ($x, $y), dark=$dark", jump <= 3)
                    }
                }
            } finally {
                poster.recycle()
            }
        }
    }

    @Test fun featuredBoxesShareTheSameOceanToTealGradientWithGlassHighlights() {
        val summary = ListeningSummary(0, 0, emptyList(), emptyList())
        for (dark in listOf(true, false)) {
            val request = ListeningStatsImage.requestForMode(summary, ListeningPeriod.WEEKLY, isDark = dark)
            val poster = ListeningStatsImage.render(context, request, "Maya")
            try {
                fun pixel(x: Int, y: Int) = poster.getPixel((x * 1.5).toInt(), (y * 1.5).toInt())
                val upper = pixel(119, 906)
                val lower = pixel(330, 1081)
                assertEquals("Both boxes begin with the same tone", upper, pixel(459, 906))
                assertEquals("Both boxes end with the same tone", lower, pixel(670, 1081))
                val upperBlue = Color.blue(upper) - Color.green(upper)
                val lowerBlue = Color.blue(lower) - Color.green(lower)
                assertTrue("Both boxes fade from ocean blue towards teal in dark=$dark", upperBlue > 0 && upperBlue > lowerBlue + 12)
                val top = androidx.core.graphics.ColorUtils.calculateLuminance(pixel(285, 906))
                val center = androidx.core.graphics.ColorUtils.calculateLuminance(pixel(285, 979))
                assertTrue("A glass highlight should be visible near the top", top > center + .008)
            } finally {
                poster.recycle()
            }
        }
    }

    @Test fun generationRecoversSavedArtworkForBlankHistoryAndReusesTheAppsImageCache() {
        val previous = Coil.imageLoader(context)
        val fetches = AtomicInteger()
        val fetchedOnMain = AtomicBoolean()
        val art = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        val loader = ImageLoader.Builder(context).components {
            add(object : Fetcher.Factory<Any> {
                override fun create(data: Any, options: Options, imageLoader: ImageLoader): Fetcher = Fetcher {
                    fetches.incrementAndGet()
                    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) fetchedOnMain.set(true)
                    DrawableResult(BitmapDrawable(context.resources, art), false, DataSource.NETWORK)
                }
            })
        }.build()
        Coil.setImageLoader(loader)
        val row = song(1)
        runBlocking {
            MusicDatabase.getDatabase(context).musicDao().insertOrUpdateTrack(
                TrackEntity.fromMusicTrack(row.track().copy(coverUrl = "https://art.test/the-actual-cover.png")))
        }
        val request = ListeningStatsImage.requestForMode(ListeningSummary(60_000, 2, listOf(row), emptyList()),
            ListeningPeriod.WEEKLY, isDark = true)
        fun generate(): File {
            // Keep the simulated Android looper available for Coil's lifecycle callbacks.
            val pending = java.util.concurrent.CompletableFuture.supplyAsync {
                runBlocking { ListeningStatsImage.create(context, request, "Maya") }
            }
            val deadline = System.nanoTime() + 10_000_000_000L
            while (!pending.isDone && System.nanoTime() < deadline) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertTrue("The explicit export must finish within its bounded artwork budget", pending.isDone)
            return pending.get()
        }
        var first: File? = null; var second: File? = null
        try {
            first = generate()
            val decoded = BitmapFactory.decodeFile(first.absolutePath)
            assertEquals(Color.MAGENTA, decoded.getPixel(150, 735))
            decoded.recycle()
            assertEquals(1, fetches.get())
            second = generate()
            assertEquals("Repeated exports must reuse the existing image cache", 1, fetches.get())
            assertFalse(fetchedOnMain.get())
            assertFalse("The shared cached cover must stay valid", art.isRecycled)
        } finally {
            first?.delete(); second?.delete()
            Coil.setImageLoader(previous); loader.shutdown(); art.recycle()
        }
    }
}
