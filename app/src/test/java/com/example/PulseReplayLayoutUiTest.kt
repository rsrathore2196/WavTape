package com.example

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.example.assistant.PulseReplayAlbum
import com.example.assistant.PulseReplayArtist
import com.example.data.local.OtherSettingsPreferences
import com.example.data.model.MusicTrack
import com.example.ui.screens.LocalReplayArtworkSession
import com.example.ui.screens.ReplayArtworkSession
import com.example.ui.screens.ReplayArtworkImage
import com.example.assistant.PulseReplayPeakDay
import com.example.assistant.PulseReplayPeakHour
import com.example.assistant.PulseReplaySnapshot
import com.example.assistant.PulseReplayTrack
import com.example.ui.screens.PulseReplaySlide
import com.example.ui.screens.PulseReplayStory
import com.example.ui.screens.ReplayArtworkKey
import com.example.ui.screens.prepareReplayArtwork
import com.example.ui.screens.currentReplayPalette
import com.example.ui.screens.pulseReplayGradientFor
import com.example.util.ProvideAppHaptics
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PulseReplayLayoutUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun replayAnimationBeatsRespectTheCurrentHapticSetting() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val original = OtherSettingsPreferences.isHapticsEnabled(context)
        val cues = mutableListOf<HapticFeedbackType>()
        val haptics = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                cues += hapticFeedbackType
            }
        }
        val slide = mutableStateOf(PulseReplaySlide.TOP_SONG_REVEAL)
        fun advanceReplay() {
            repeat(24) {
                // Replay rate-limits pulses on the Android clock while animations use the Compose clock.
                ShadowSystemClock.advanceBy(Duration.ofMillis(160))
                compose.mainClock.advanceTimeBy(160)
            }
        }
        try {
            compose.mainClock.autoAdvance = false
            OtherSettingsPreferences.setHapticsEnabled(context, false)
            compose.setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalHapticFeedback provides haptics) {
                        ProvideAppHaptics {
                            PulseReplayStory(replayFixture(), PulseReplaySlide.entries, slide.value.ordinal, { .4f },
                                loading = false, paused = false, muted = true, sharing = false,
                                background = pulseReplayTestBackground(slide.value),
                                onMute = {}, onClose = {}, onShare = null)
                        }
                    }
                }
            }
            advanceReplay()
            compose.runOnIdle {
                assertTrue(cues.isEmpty())
                OtherSettingsPreferences.setHapticsEnabled(context, true)
                slide.value = PulseReplaySlide.TOP_ARTIST_REVEAL
            }
            advanceReplay()
            compose.runOnIdle {
                assertTrue("Expected a slide transition in $cues", HapticFeedbackType.LongPress in cues)
                assertTrue("Expected a countdown tick in $cues", HapticFeedbackType.TextHandleMove in cues)
                cues.clear()
                OtherSettingsPreferences.setHapticsEnabled(context, false)
                slide.value = PulseReplaySlide.SUMMARY
            }
            advanceReplay()
            compose.runOnIdle { assertTrue(cues.isEmpty()) }
        } finally {
            compose.mainClock.autoAdvance = true
            OtherSettingsPreferences.setHapticsEnabled(context, original)
        }
    }

    @Test fun compactPortraitKeepsBothRankingsAndShareReadable() {
        assertSummaryFits(320, 504)
    }

    @Test fun tallPortraitStartsTheSummaryNearTheHeader() {
        render(393, 830)
        compose.mainClock.advanceTimeBy(1_650)
        assertStartsNearTop("Your", 60)
        compose.onNodeWithTag("pulse_replay_metrics").assertIsDisplayed()
    }

    @Test fun tallPortraitStartsTheListeningCalendarNearTheHeader() {
        val date = "2026-11-29"
        val snapshot = replayFixture().copy(dailyMillis = mapOf(date to 4_620_000L),
            peakDay = PulseReplayPeakDay(date, 29, "November", 4_620_000L, "Track 1", "", "track1"))
        render(393, 830, PulseReplaySlide.BIGGEST_DAY, snapshot)
        compose.mainClock.advanceTimeBy(2_200)
        assertStartsNearTop("Your biggest day was", 32)
        compose.onNodeWithText("Mostly Track 1").assertIsDisplayed()
    }

    @Test fun peakHourCaptionSitsBelowTheClock() {
        val peakHour = PulseReplayPeakHour(22, "10 PM", "Night Owl", "Evenings were your time to listen.",
            List(24) { if (it == 22) 1f else .2f })
        render(393, 830, PulseReplaySlide.PEAK_HOUR, replayFixture().copy(peakHour = peakHour))
        compose.mainClock.advanceTimeBy(2_200)
        assertCaptionBelowVisual(peakHour.title, peakHour.subtitle)
        compose.onNodeWithText(peakHour.displayLabel).assertIsDisplayed()
    }

    @Test fun topArtistCaptionSitsBelowThePortrait() {
        render(393, 830, PulseReplaySlide.TOP_ARTIST_REVEAL)
        compose.mainClock.advanceTimeBy(3_800)
        assertCaptionBelowVisual("Artist 1", "10 minutes together • 12 plays")
    }

    @Test fun topSongCaptionSitsBelowTheCover() {
        render(393, 830, PulseReplaySlide.TOP_SONG_REVEAL)
        compose.mainClock.advanceTimeBy(3_800)
        assertCaptionBelowVisual("Track 1", "Played 5 times")
        compose.onNodeWithText("Artist 1").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land")
    fun shortSongRevealScrollsToTheCaptionWithShareStillVisible() {
        render(690, 225, PulseReplaySlide.TOP_SONG_REVEAL)
        compose.mainClock.advanceTimeBy(3_800)
        val share = compose.onNodeWithTag("pulse_replay_share").assertIsDisplayed()
        val originalBounds = share.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("Played 5 times").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Track 1").assertIsDisplayed()
        assertEquals(originalBounds, share.fetchSemanticsNode().boundsInRoot)
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land")
    fun shortLandscapeKeepsBothRankingsAndShareReadable() {
        assertSummaryFits(690, 316)
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land")
    fun veryShortStoryLetsYouScrollToSummaryMetricsWithoutMovingShare() {
        render(690, 225)
        val share = compose.onNodeWithTag("pulse_replay_share").assertIsDisplayed()
        val originalBounds = share.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("pulse_replay_story_scroll").assertIsDisplayed()
        compose.onNodeWithText("Top genre").performScrollTo().assertIsDisplayed()
        assertEquals(originalBounds, share.fetchSemanticsNode().boundsInRoot)
    }

    @Test
    @Config(qualifiers = "en-rUS-w740dp-h360dp-land")
    fun monthlyHeatmapScrollsToTheActualPeakWithShareStillVisible() {
        val date = "2026-11-29"
        val snapshot = replayFixture().copy(dailyMillis = mapOf(date to 4_620_000L),
            peakDay = PulseReplayPeakDay(date, 29, "November", 4_620_000L, "Track 1", "", "track1"))
        var shares = 0
        render(690, 225, PulseReplaySlide.BIGGEST_DAY, snapshot) { shares++ }
        compose.mainClock.advanceTimeBy(1_650)
        val share = compose.onNodeWithTag("pulse_replay_share").assertIsDisplayed()
        val originalBounds = share.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("Pulse Replay · Nov 2026").assertIsDisplayed()
        compose.onNodeWithText("Week 1").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Sunday 29, 77 minutes listened, most listened day")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Mostly Track 1").performScrollTo().assertIsDisplayed()
        assertEquals(originalBounds, share.fetchSemanticsNode().boundsInRoot)
        share.performClick()
        assertEquals(1, shares)
    }

    @Test
    @Config(qualifiers = "en-rUS-w1280dp-h800dp-land")
    fun everySlideKeepsItsContentReachableAtBothLandscapeSizes() {
        val date = "2026-11-29"
        val snapshot = replayFixture().copy(
            dailyMillis = mapOf(date to 4_620_000L),
            peakDay = PulseReplayPeakDay(date, 29, "November", 4_620_000L, "Track 1", "", "track1"),
            peakHour = PulseReplayPeakHour(22, "10 PM", "Night Owl", "Evenings were your time to listen.",
                List(24) { if (it == 22) 1f else .2f }),
            topAlbums = listOf(PulseReplayAlbum("Favorite album", "Artist 1", "", 300_000L, "track1"))
        )
        val container = mutableStateOf(620.dp to 225.dp)
        val active = mutableStateOf(PulseReplaySlide.COVER)
        compose.setContent {
            MaterialTheme {
                val (width, height) = container.value
                Box(Modifier.width(width).height(height)) {
                    PulseReplayStory(snapshot, PulseReplaySlide.entries, active.value.ordinal, { .6f },
                        loading = false, paused = true, muted = true, sharing = false,
                        background = pulseReplayTestBackground(active.value),
                        onMute = {}, onClose = {}, onShare = {})
                }
            }
        }
        val anchors = mapOf(
            PulseReplaySlide.COVER to "November",
            PulseReplaySlide.MINUTES to "613",
            PulseReplaySlide.BIGGEST_DAY to "Mostly Track 1",
            PulseReplaySlide.PEAK_HOUR to "Night Owl",
            PulseReplaySlide.TOP_GENRES to "Punjabi pop",
            PulseReplaySlide.TOP_ARTIST_REVEAL to "10 minutes together • 12 plays",
            PulseReplaySlide.TOP_ARTISTS to "Artist 5",
            PulseReplaySlide.TOP_SONG_REVEAL to "Played 5 times",
            PulseReplaySlide.REST_OF_TOP_SONGS to "Track 5",
            PulseReplaySlide.TOP_ALBUMS to "Favorite album",
            PulseReplaySlide.EXPLORED to "albums",
            PulseReplaySlide.SUMMARY to "Top genre"
        )
        for (size in listOf(620.dp to 225.dp, 1180.dp to 720.dp)) {
            compose.runOnIdle { container.value = size }
            for ((slide, anchor) in anchors) {
                compose.runOnIdle { active.value = slide }
                compose.mainClock.advanceTimeBy(3_800)
                compose.onNodeWithText(anchor).performScrollTo().assertIsDisplayed()
                compose.onNodeWithTag("pulse_replay_share").assertIsDisplayed()
                compose.onNodeWithTag("pulse_replay_mute").assertIsDisplayed()
                compose.onNodeWithTag("pulse_replay_close").assertIsDisplayed()
                val stage = compose.onNodeWithTag("pulse_replay_stage").fetchSemanticsNode().boundsInRoot
                assertTrue(stage.width > with(compose.density) { 560.dp.toPx() })
            }
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test fun replayArtworkFallsBackToTheRecordingCoverWhenTheStoryUrlFails() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val cover = java.io.File.createTempFile("replay-cover-", ".png", context.cacheDir)
        val bitmap = android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.MAGENTA)
        try {
            cover.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            val track = MusicTrack("test-track", "Test recording", "Artist", "Album", 180_000L,
                android.net.Uri.fromFile(cover).toString(), "")
            val missing = "file:///missing-replay-artwork.png"
            val recovered = java.util.concurrent.atomic.AtomicReference<Pair<String, String>>()
            compose.setContent {
                val scope = rememberCoroutineScope()
                val artwork = remember(scope) {
                    ReplayArtworkSession(scope) { _, _, failed, replacement -> recovered.set(failed to replacement) }
                }
                CompositionLocalProvider(LocalReplayArtworkSession provides artwork) {
                    Box(Modifier.width(72.dp).height(72.dp)) {
                        ReplayArtworkImage(missing, 72, track)
                    }
                }
            }
            compose.waitUntil(8_000) {
                compose.onAllNodesWithTag("pulse_replay_loaded_artwork").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(missing to track.coverUrl, recovered.get())
            val node = compose.onNodeWithTag("pulse_replay_loaded_artwork").fetchSemanticsNode()
            compose.runOnIdle {
                val view = (node.root as ViewRootForTest).view
                val rendered = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
                try {
                    view.draw(android.graphics.Canvas(rendered))
                    val center = node.boundsInRoot.center
                    assertEquals(android.graphics.Color.MAGENTA, rendered.getPixel(center.x.toInt(), center.y.toInt()))
                } finally {
                    rendered.recycle()
                }
            }
        } finally {
            cover.delete()
            bitmap.recycle()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun visibleArtworkPromotesAnExistingQueuedRequestWithoutLoadingItTwice() = kotlinx.coroutines.test.runTest {
        val session = ReplayArtworkSession(backgroundScope)
        val first = kotlinx.coroutines.CompletableDeferred<Unit>()
        val second = kotlinx.coroutines.CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        fun enqueue(id: String, gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null) = launch {
            session.loadRequest(id, visible = false) { order += id; gate?.await(); null }
        }
        enqueue("running-one", first)
        enqueue("running-two", second)
        enqueue("background")
        enqueue("visible")
        testScheduler.runCurrent()
        val reader = launch {
            session.loadRequest("visible", visible = true) { error("The existing flight must be reused") }
        }
        testScheduler.runCurrent()
        first.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(listOf("running-one", "running-two", "visible", "background"), order)
        second.complete(Unit)
        reader.join()
    }

    @Test fun repeatedCoverTilesLoadOneArtworkAndDisplayEveryCopy() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val previous = coil.Coil.imageLoader(context)
        val count = java.util.concurrent.atomic.AtomicInteger()
        val bitmap = android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888)
        val loader = coil.ImageLoader.Builder(context).networkObserverEnabled(false).components {
            add(coil.intercept.Interceptor { chain ->
                count.incrementAndGet()
                coil.request.SuccessResult(android.graphics.drawable.BitmapDrawable(context.resources, bitmap),
                    chain.request, coil.decode.DataSource.MEMORY_CACHE)
            })
        }.build()
        coil.Coil.setImageLoader(loader)
        try {
            val url = "https://artwork.example/replay-fixture.jpg"
            val snapshot = replayFixture().copy(collageArtworkUrls = listOf(url), topSongs = emptyList())
            render(393, 830, PulseReplaySlide.COVER, snapshot)
            compose.waitUntil(8_000) {
                compose.onAllNodesWithTag("pulse_replay_loaded_artwork").fetchSemanticsNodes().size == 15
            }
            assertEquals(1, count.get())
        } finally {
            coil.Coil.setImageLoader(previous)
            loader.shutdown()
        }
    }

    @Test fun preparationLoadsAlbumAndArtistBeforeTheirSlidesAndSharesTheCollageCover() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val previous = coil.Coil.imageLoader(context)
        val hits = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val bitmap = android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888)
        val loader = coil.ImageLoader.Builder(context).networkObserverEnabled(false).components {
            add(coil.intercept.Interceptor { chain ->
                hits.merge(chain.request.data.toString(), 1, Int::plus)
                coil.request.SuccessResult(android.graphics.drawable.BitmapDrawable(context.resources, bitmap),
                    chain.request, coil.decode.DataSource.MEMORY_CACHE)
            })
        }.build()
        coil.Coil.setImageLoader(loader)
        try {
            val cover = "https://artwork.example/album.jpg"
            val portrait = "https://artwork.example/artist.jpg"
            val snapshot = replayFixture().copy(collageArtworkUrls = listOf(cover), topSongs = emptyList(),
                topAlbums = listOf(PulseReplayAlbum("Favorite album", "Artist", cover, 60_000, "album-track")),
                topArtists = listOf(PulseReplayArtist("UCartist", "Artist", portrait, 60_000, 1)))
            val prepared = mutableStateMapOf<ReplayArtworkKey, ImageBitmap>()
            val active = mutableStateOf(PulseReplaySlide.COVER)
            compose.setContent {
                MaterialTheme {
                    LaunchedEffect(snapshot) {
                        prepareReplayArtwork(context, snapshot) { key, image -> prepared[key] = image }
                    }
                    PulseReplayStory(snapshot, PulseReplaySlide.entries, active.value.ordinal, { .4f },
                        loading = false, paused = false, muted = true, sharing = false,
                        background = pulseReplayTestBackground(active.value),
                        onMute = {}, onClose = {}, onShare = null, preparedArtwork = prepared)
                }
            }
            compose.waitUntil(8_000) { prepared.size == 2 }
            assertEquals(mapOf(cover to 1, portrait to 1), hits)
            compose.runOnIdle { active.value = PulseReplaySlide.TOP_ALBUMS }
            compose.mainClock.advanceTimeBy(1_000)
            compose.onNodeWithTag("pulse_replay_loaded_artwork").assertIsDisplayed()
            compose.runOnIdle { active.value = PulseReplaySlide.TOP_ARTIST_REVEAL }
            compose.mainClock.advanceTimeBy(1_000)
            compose.onNodeWithTag("pulse_replay_loaded_artwork").assertIsDisplayed()
            assertEquals(mapOf(cover to 1, portrait to 1), hits)
        } finally {
            coil.Coil.setImageLoader(previous)
            loader.shutdown()
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land")
    fun landscapeTopArtistsGenresAndAlbumsFitWithinSafeBoundsWithoutClipping() {
        val snapshot = replayFixture().copy(
            topGenres = listOf("Contemporary Hip Hop", "Punjabi Pop", "Indie Pop", "Alternative Rock", "R&B"),
            topAlbums = (1..5).map {
                PulseReplayAlbum("Album $it", "Artist $it", "", 300_000L, "track$it")
            }
        )
        val active = mutableStateOf(PulseReplaySlide.TOP_GENRES)
        val safePadding = androidx.compose.foundation.layout.PaddingValues(start = 40.dp, top = 24.dp, end = 12.dp, bottom = 20.dp)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(800.dp).height(360.dp)) {
                    PulseReplayStory(
                        snapshot = snapshot,
                        slides = PulseReplaySlide.entries,
                        activeIndex = active.value.ordinal,
                        progress = { .5f },
                        loading = false,
                        paused = true,
                        muted = true,
                        sharing = false,
                        background = pulseReplayTestBackground(active.value),
                        onMute = {},
                        onClose = {},
                        onShare = {},
                        landscapeSafePadding = safePadding
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(3_800)
        val dialogBounds = compose.onNodeWithTag("pulse_replay_dialog").fetchSemanticsNode().boundsInRoot
        val closeBounds = compose.onNodeWithTag("pulse_replay_close").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Close icon must stay inside right edge", closeBounds.right <= dialogBounds.right)
        val genreBounds = compose.onNodeWithText("Contemporary Hip Hop").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val genreStage = compose.onNodeWithTag("pulse_replay_stage").fetchSemanticsNode().boundsInRoot
        assertTrue("Genre text must stay inside right edge", genreBounds.right <= genreStage.right)

        compose.runOnIdle { active.value = PulseReplaySlide.TOP_ARTISTS }
        compose.mainClock.advanceTimeBy(3_800)
        val artistStage = compose.onNodeWithTag("pulse_replay_stage").fetchSemanticsNode().boundsInRoot
        val fifthArtist = compose.onNodeWithText("Artist 5").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("5th artist must not clip past bottom edge", fifthArtist.bottom <= artistStage.bottom)

        compose.runOnIdle { active.value = PulseReplaySlide.TOP_ALBUMS }
        compose.mainClock.advanceTimeBy(3_800)
        val albumStage = compose.onNodeWithTag("pulse_replay_stage").fetchSemanticsNode().boundsInRoot
        val fifthAlbum = compose.onNodeWithText("Album 5").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("5th album must not clip past bottom edge", fifthAlbum.bottom <= albumStage.bottom)
    }

    @Test fun preparedArtworkMissRetriesOnDemandOncePreparationCompletes() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        val cover = java.io.File.createTempFile("replay-retry-cover-", ".png", context.cacheDir)
        val bitmap = android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.CYAN)
        try {
            cover.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            val coverUri = android.net.Uri.fromFile(cover).toString()
            val prepared = mutableStateMapOf<ReplayArtworkKey, ImageBitmap>()
            val snapshot = replayFixture(coverUri)
            compose.setContent {
                MaterialTheme {
                    Box(Modifier.width(393.dp).height(830.dp)) {
                        PulseReplayStory(
                            snapshot = snapshot,
                            slides = listOf(PulseReplaySlide.REST_OF_TOP_SONGS),
                            activeIndex = 0,
                            progress = { .5f },
                            loading = false,
                            paused = true,
                            muted = true,
                            sharing = false,
                            background = pulseReplayTestBackground(PulseReplaySlide.REST_OF_TOP_SONGS),
                            onMute = {},
                            onClose = {},
                            onShare = null,
                            preparedArtwork = prepared,
                            artworkPreparationDone = true,
                            onPreparedArtworkLoaded = { key, image -> prepared[key] = image }
                        )
                    }
                }
            }
            compose.waitUntil(8_000) {
                compose.onAllNodesWithTag("pulse_replay_loaded_artwork").fetchSemanticsNodes().size == 4
            }
            assertEquals(4, prepared.size)
        } finally {
            cover.delete()
            bitmap.recycle()
        }
    }

    @Test fun coverNamesTheMonthWithoutADailyUpdateOrFutureDateBadge() {
        render(320, 504, PulseReplaySlide.COVER)
        compose.mainClock.advanceTimeBy(1_650)
        compose.onNodeWithText("November").assertIsDisplayed()
        compose.onNodeWithText("Pulse Replay · Nov 2026").assertIsDisplayed()
        compose.onNodeWithText("Updated", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Next month", substring = true).assertDoesNotExist()
    }

    private fun assertSummaryFits(width: Int, height: Int) {
        var shares = 0
        render(width, height) { shares++ }
        compose.mainClock.advanceTimeBy(1_650)
        val stage = compose.onNodeWithTag("pulse_replay_stage").fetchSemanticsNode().boundsInRoot
        val metrics = compose.onNodeWithTag("pulse_replay_metrics").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val share = compose.onNodeWithTag("pulse_replay_share").assertIsDisplayed()
        val shareBounds = share.fetchSemanticsNode().boundsInRoot
        val mute = compose.onNodeWithTag("pulse_replay_mute").fetchSemanticsNode().boundsInRoot
        val close = compose.onNodeWithTag("pulse_replay_close").fetchSemanticsNode().boundsInRoot
        assertTrue(metrics.bottom <= stage.bottom)
        assertTrue(shareBounds.bottom < stage.top)
        assertTrue(shareBounds.right < mute.left)
        assertEquals(mute.center.y, shareBounds.center.y, 1f)
        assertEquals(mute.height, shareBounds.height, 1f)
        assertEquals(stage.right - close.right, shareBounds.left - stage.left, 1f)
        compose.onNodeWithText("Artist 5").assertIsDisplayed()
        compose.onNodeWithText("Track 5").assertIsDisplayed()
        share.performClick()
        assertEquals(1, shares)
    }

    private fun assertStartsNearTop(text: String, maximumGapDp: Int) {
        val stage = compose.onNodeWithTag("pulse_replay_stage").fetchSemanticsNode().boundsInRoot
        val heading = compose.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(heading.top - stage.top <= with(compose.density) { maximumGapDp.dp.toPx() })
    }

    private fun assertCaptionBelowVisual(title: String, details: String) {
        val stage = compose.onNodeWithTag("pulse_replay_stage").fetchSemanticsNode().boundsInRoot
        val visual = compose.onNodeWithTag("pulse_replay_reveal_visual").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val caption = compose.onNodeWithText(title).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val supportingText = compose.onNodeWithText(details).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(with(compose.density) { 32.dp.toPx() }, caption.top - visual.bottom, 2f)
        assertEquals(visual.center.x, caption.center.x, 1f)
        assertEquals(visual.center.x, supportingText.center.x, 1f)
        assertTrue(caption.top < stage.top + stage.height * .78f)
        assertTrue(supportingText.top >= caption.bottom && supportingText.bottom < stage.bottom)
    }

    private fun render(width: Int, height: Int, slide: PulseReplaySlide = PulseReplaySlide.SUMMARY,
        snapshot: PulseReplaySnapshot = replayFixture(), onShare: () -> Unit = {}) {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(width.dp).height(height.dp)) {
                    PulseReplayStory(snapshot, listOf(slide), 0, { .6f }, loading = false,
                        paused = true, muted = true, sharing = false,
                        background = pulseReplayTestBackground(slide),
                        onMute = {}, onClose = {}, onShare = onShare)
                }
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun pulseReplayTestBackground(slide: PulseReplaySlide): () -> Brush {
    val colors = pulseReplayGradientFor(slide, currentReplayPalette())
    return { Brush.linearGradient(colors) }
}

internal fun replayFixture(artwork: String = "") = PulseReplaySnapshot(
    snapshotMonth = "2026-11",
    totalMillis = 36_780_000L, totalPlays = 212L, totalMinutes = 613, totalHours = 10, distinctSongs = 110,
    distinctArtists = 45, distinctAlbums = 72, collageArtworkUrls = emptyList(), dailyMillis = emptyMap(),
    peakDay = null, peakHour = null, topGenres = listOf("Punjabi pop"),
    topArtists = (1..5).map { PulseReplayArtist("artist$it", "Artist $it", artwork, 600_000L, 12L) },
    topSongs = (1..5).map { PulseReplayTrack("track$it", "Track $it", "Artist $it", "Album $it", artwork, 300_000L, 5L) },
    topAlbums = emptyList()
)
