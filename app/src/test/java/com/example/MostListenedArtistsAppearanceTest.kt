package com.example

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.intercept.Interceptor
import coil.request.ErrorResult
import coil.request.SuccessResult
import com.example.data.model.MusicTrack
import com.example.data.repository.ArtistPhotoRepository
import com.example.data.repository.CatalogArtist
import com.example.data.repository.CatalogNames
import com.example.performance.BackgroundWorkCoordinator
import com.example.ui.components.LocalVisualEffectsActive
import com.example.ui.screens.HomeScreenContent
import com.example.ui.screens.MostListenedArtistCard
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LightAppColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.util.LocalArtworkRequestsActive
import com.example.ui.viewmodel.MostListenedArtist
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalComposeUiApi::class)
class MostListenedArtistsAppearanceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun whiteTextDarkensOnlyBrightArtwork() {
        assertEquals(0f, com.example.ui.screens.artistBackdropDimming(Color(0xFF444444)), 0f)
        val alpha = com.example.ui.screens.artistBackdropDimming(Color.White)
        assertTrue(alpha in .53f.. .55f)
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    @Test fun backdropPublishesWhilePersistenceIsBlockedAndSurvivesMemoryEviction() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val previous = Coil.imageLoader(context)
        val directory = java.io.File(context.cacheDir, "artist-backdrop-fixture")
        val disk = coil.disk.DiskCache.Builder().directory(directory).maxSizeBytes(256_000).build()
        val loader = ImageLoader.Builder(context).diskCache(disk).build()
        val cache = com.example.data.cache.ArtistBackdropCache
        val portrait = twoTonePortrait(0xFFBA4228.toInt(), 0xFF6042AD.toInt())
        val source = "https://portraits.example/restart.jpg"
        Coil.setImageLoader(loader)
        BackgroundWorkCoordinator.resetForTesting()
        val blocked = kotlinx.coroutines.CompletableDeferred<Unit>()
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gate = launch {
            com.example.performance.WorkStages.disk(com.example.performance.WorkClass.VISIBLE_CONTENT) {
                blocked.complete(Unit)
                release.await()
            }
        }
        try {
            kotlinx.coroutines.withTimeout(2_000) { blocked.await() }
            val prepared = checkNotNull(kotlinx.coroutines.withTimeout(2_000) {
                cache.prepare(context, com.example.data.cache.ArtistArtwork(source, portrait))
            })
            assertSame(prepared, cache.peek(context, source))
            assertEquals(0L, disk.size)
            release.complete(Unit)
            kotlinx.coroutines.withTimeout(2_000) { while (disk.size == 0L) kotlinx.coroutines.delay(10) }
            cache.clearMemory()
            val restored = checkNotNull(cache.restore(context, source))
            assertEquals(prepared.textRegion, restored.textRegion)
            assertEquals(prepared.image.width, restored.image.width)
            assertNull(cache.restore(context, "$source?v=2"))
            cache.clearImageDiskCache(context)
            assertNull(cache.restore(context, source))
        } finally {
            release.complete(Unit)
            gate.join()
            cache.clearMemory()
            Coil.setImageLoader(previous)
            loader.shutdown()
            portrait.recycle()
        }
    }

    @Test fun glassBlursEachPortraitAndThemeChangesReuseTheLoadedArt() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val names = listOf("Warm Portrait", "Cool Portrait")
        val sources = names.mapIndexed { index, _ -> "https://portraits.example/aurora/$index.jpg" }
        val prefs = context.getSharedPreferences("artist_images_v2", 0)
        prefs.edit().apply {
            names.zip(sources).forEachIndexed { index, (name, source) ->
                val id = "UC${index.toString().padStart(22, '0')}"
                putString("portrait:${CatalogNames.normalize(name)}", JSONObject().put("version", 9)
                    .put("source", "youtube").put("image", source).put("canonicalName", name)
                    .put("catalogId", id).put("verified", true)
                    .put("expires", System.currentTimeMillis() + 86_400_000L).toString())
            }
        }.commit()
        runBlocking { ArtistPhotoRepository.restoreSaved(context, names.map { CatalogArtist("", it) }) }
        BackgroundWorkCoordinator.resetForTesting()
        val bitmapBySource = mapOf(
            sources[0] to twoTonePortrait(0xFFBA4228.toInt(), 0xFF6042AD.toInt()),
            sources[1] to twoTonePortrait(0xFF218F57.toInt(), 0xFF3E5FB7.toInt())
        )
        val requests = ConcurrentHashMap<String, Int>()
        val previous = Coil.imageLoader(context)
        val loader = ImageLoader.Builder(context).networkObserverEnabled(false).components {
            add(Interceptor { chain ->
                val source = chain.request.data.toString()
                val bitmap = bitmapBySource[source]
                    ?: return@Interceptor ErrorResult(null, chain.request, IOException("Fixture artwork unavailable"))
                requests.merge(source, 1, Int::plus)
                assertFalse("The portrait decode is shared with the palette reader", chain.request.allowHardware)
                SuccessResult(BitmapDrawable(context.resources, bitmap), chain.request, DataSource.MEMORY_CACHE)
            })
        }.build()
        Coil.setImageLoader(loader)
        try {
            val accent = Color(0xFF2875C4)
            val palette = mutableStateOf(DarkAppColors.copy(primaryAccent = accent))
            val artists = names.mapIndexed { index, name ->
                MostListenedArtist(name, 8 - index, listOf(MusicTrack("fixture-$index", "Song", name, "Album", 204_000, "", "")))
            }
            compose.setContent { MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides palette.value, LocalVisualEffectsActive provides false) {
                    HomeScreenContent(mostListenedArtists = artists, onTrackClick = { _, _ -> }, onToggleFavorite = {},
                        onPlayArtistRadio = {})
                }
            } }
            compose.onNodeWithTag("home_screen").performScrollToKey("most_listened_artists")
            val warm = "most_listened_artist_card_${names.first()}"
            compose.waitUntil(5_000) { sample(warm, .18f, .04f).let { it.red > it.blue + .12f } }
            val top = sample(warm, .18f, .04f)
            val right = sample(warm, .96f, .31f)
            val bottom = sample(warm, .18f, .96f)
            assertTrue("The opposite side retains the portrait's second color", right.blue > right.red)
            val beforeEdge = sample(warm, .52f, .04f).let { it.red - it.blue }
            val onEdge = sample(warm, .66f, .04f).let { it.red - it.blue }
            val afterEdge = sample(warm, .82f, .04f).let { it.red - it.blue }
            assertTrue("The original hard color boundary is softened in the backdrop", onEdge in afterEdge..beforeEdge)
            assertTrue(onEdge - afterEdge > .02f && beforeEdge - onEdge > .02f)
            assertEquals("The dark theme keeps the artwork free of a dark wash", top.red, bottom.red, .02f)
            val radio = "artist_radio_play_${names[0]}"
            val radioStart = sample(radio, .18f, .7f)
            val radioEnd = sample(radio, .82f, .7f)
            assertNotEquals(radioStart, radioEnd)
            assertEquals(Color.Black, sample("view_artist_${names[0]}", .18f, .7f))
            compose.runOnIdle { palette.value = palette.value.copy(secondaryAccent = Color(0xFFE88155)) }
            assertNotEquals("Play radio also responds to secondary accent changes", radioEnd, sample(radio, .82f, .7f))
            assertEquals("The glass comes from the image when the accent changes", top, sample(warm, .18f, .04f))
            assertEquals(1, requests[sources[0]])

            val newAccent = Color(0xFF7D5143)
            compose.runOnIdle { palette.value = LightAppColors.copy(primaryAccent = newAccent) }
            assertNotEquals(radioStart, sample(radio, .18f, .7f))
            assertNotEquals(sample(radio, .18f, .7f), sample(radio, .82f, .7f))
            assertEquals(Color.White, sample("view_artist_${names[0]}", .18f, .7f))
            val lightArtwork = sample(warm, .18f, .04f)
            assertEquals("Light mode adds a light frost without bleaching the artwork",
                top.blue + (1f - top.blue) * .10f, lightArtwork.blue, .02f)
            assertTrue(lightArtwork.red > lightArtwork.blue + .12f)
            assertEquals("Recomposition never requests a second portrait", 1, requests[sources[0]])

            compose.runOnIdle { palette.value = DarkAppColors.copy(primaryAccent = accent) }
            val row = compose.onNodeWithTag("most_listened_artist_row")
            row.performScrollToIndex(1)
            val cool = "most_listened_artist_card_${names.last()}"
            compose.waitUntil(5_000) { sample(cool, .18f, .04f).let { it.green > it.red + .10f } }
            assertNotEquals(top, sample(cool, .18f, .04f))
            row.performScrollToIndex(0)
            assertEquals("The original blurred portrait stays attached to its card", top, sample(warm, .18f, .04f))
        } finally {
            Coil.setImageLoader(previous)
            loader.shutdown()
        }
    }

    @Test fun missingArtworkUsesNeutralGlassForTheCurrentTheme() {
        val palette = mutableStateOf(DarkAppColors.copy(primaryAccent = Color(0xFF235EE8), secondaryAccent = Color(0xFF148A89)))
        val artist = MostListenedArtist("No artwork", 5, emptyList())
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalAppColors provides palette.value, LocalArtworkRequestsActive provides false) {
                MostListenedArtistCard(artist, false, {}, {}, Modifier.width(340.dp))
            }
        } }
        val tag = "most_listened_artist_card_${artist.name}"
        val before = sample(tag, .18f, .04f)
        assertTrue("The dark glass stays neutral", before.blue - before.red < .05f)
        compose.runOnIdle { palette.value = palette.value.copy(primaryAccent = Color(0xFF9D382F)) }
        assertEquals(before, sample(tag, .18f, .04f))
        compose.runOnIdle { palette.value = LightAppColors }
        assertTrue("The glass follows dark/light mode", sample(tag, .18f, .04f).red > before.red + .2f)
    }

    private fun sample(tag: String, x: Float, y: Float): Color {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        return compose.runOnIdle {
            val view = (node.root as ViewRootForTest).view
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
                val bounds = node.boundsInRoot
                Color(bitmap.getPixel((bounds.left + bounds.width * x).roundToInt(), (bounds.top + bounds.height * y).roundToInt()))
            } finally { bitmap.recycle() }
        }
    }

    private fun twoTonePortrait(primary: Int, secondary: Int): Bitmap = Bitmap.createBitmap(180, 180, Bitmap.Config.ARGB_8888)
        .apply {
            eraseColor(primary)
            Canvas(this).drawRect(120f, 0f, width.toFloat(), height.toFloat(), android.graphics.Paint().apply { color = secondary })
        }
}
