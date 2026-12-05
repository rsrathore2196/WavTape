package com.example

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListPrefetchScope
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.layout.NestedPrefetchScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.data.local.PlaylistEntity
import com.example.data.model.MusicTrack
import com.example.data.model.CollectionPlaybackTarget
import com.example.ui.components.CollectionPlaybackActions
import com.example.ui.components.LocalCollectionPlayback
import com.example.downloads.*
import com.example.ui.components.LocalDynamicGlassEnabled
import com.example.ui.components.LocalVisualEffectsActive
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.settings.DownloadsPage
import com.example.ui.theme.*
import com.example.ui.util.LocalArtworkRequestsActive
import com.github.takahirom.roborazzi.*
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@OptIn(ExperimentalRoborazziApi::class, ExperimentalFoundationApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w400dp-h1000dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryDownloadsUiTest {
    private enum class ArtworkLayout { PORTRAIT, WIDE_LANDSCAPE, COMPACT_LANDSCAPE }

    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var store: OfflineDownloads
    private val ids = mutableListOf<String>()
    private var play: Pair<MusicTrack, List<MusicTrack>>? = null
    private var quickPlay: CollectionPlaybackTarget? = null
    private var openedPlaylist: Long? = null
    private val liked = MusicTrack("liked", "Favorite song", "Artist", "Album", 120_000,
        "https://example.test/first-song-album-art.jpg", "https://example.test/liked")
    private val playlists = listOf(PlaylistEntity(1, "Road trip"), PlaylistEntity(2, "Evening mix"))
    private val noLibraryPrefetch = object : LazyListPrefetchStrategy {
        override fun LazyListPrefetchScope.onScroll(delta: Float, layoutInfo: LazyListLayoutInfo) {}
        override fun LazyListPrefetchScope.onVisibleItemsUpdated(layoutInfo: LazyListLayoutInfo) {}
        override fun NestedPrefetchScope.onNestedPrefetch(firstVisibleItemIndex: Int) {}
    }

    @Before fun prepare() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        store = OfflineDownloads(context)
        runBlocking { store.load() }
    }
    @After fun release() { ids.forEach(store::releaseCache) }

    private fun save(id: String, time: Long, status: DownloadStatus = DownloadStatus.COMPLETE, audio: Boolean = true) = runBlocking(Dispatchers.IO) {
        val track = MusicTrack(id, "Saved $id", "Artist", "Album", 120_000, "", "https://example.test/$id")
        val plan = OfflinePlan(track.audioUrl, "audio/mpeg", "test", true)
        if (audio && status == DownloadStatus.COMPLETE) {
            OfflineTransfer.save(store, id, plan, DataSource.Factory { ByteArrayDataSource(ByteArray(1024) { 1 }) })
        }
        store.put(DownloadRecord(track, status, bytes = 1024, total = 1024, plan = plan, addedAt = time))
        ids += id
        track
    }

    private fun showLibrary(colors: AppThemeColors = DarkAppColors, onCreate: () -> Unit = {}, onImport: () -> Unit = {}) {
        // Commit the first layout before the test host auto-advances animations
        // while the saved-count flow posts its initial value from IO.
        compose.mainClock.autoAdvance = false
        try {
            compose.setContent {
                MaterialTheme { CompositionLocalProvider(LocalAppColors provides colors.copy(dynamicGlassEnabled = false),
                    LocalDynamicGlassEnabled provides false, LocalVisualEffectsActive provides false,
                    LocalCollectionPlayback provides CollectionPlaybackActions(play = { quickPlay = it }),
                    LocalArtworkRequestsActive provides false) {
                    LibraryScreen(listOf(liked), playlists, onTrackClick = { track, queue -> play = track to queue },
                        onToggleFavorite = {},
                        listState = rememberLazyListState(prefetchStrategy = noLibraryPrefetch),
                        onOpenPlaylist = { openedPlaylist = it }, onCreatePlaylistClick = onCreate, onImportPlaylistClick = onImport, downloadStore = store)
                } }
            }
            compose.mainClock.advanceTimeByFrame()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()
    }

    @Test fun pinnedCardsMatchPlaylistSquaresWithImportAboveThemInDarkMode() = checkLayout(DarkAppColors, "dark")
    @Test fun pinnedCardsMatchPlaylistSquaresWithImportAboveThemInLightMode() = checkLayout(LightAppColors, "light")


    @Test @Config(qualifiers = "w740dp-h600dp-land")
    fun landscapeQuickAccessTilesShareTheSameRowAndImportWorks() {
        var imported = 0
        showLibrary { imported++ }
        val liked = compose.onNodeWithTag("open_liked_songs").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val downloads = compose.onNodeWithTag("open_downloads").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val import = compose.onNodeWithTag("import_playlist_banner_card").assertIsDisplayed()
        val importedCard = import.fetchSemanticsNode().boundsInRoot
        assertTrue(liked.right < downloads.left && downloads.right < importedCard.left)
        assertEquals(liked.top, downloads.top, .5f)
        assertEquals(liked.top, importedCard.top, .5f)
        assertEquals(liked.width, downloads.width, 1f)
        assertEquals(liked.width, importedCard.width, 1f)
        import.performClick()
        assertEquals(1, imported)
    }

    private fun checkLayout(colors: AppThemeColors, name: String) {
        var imported = 0
        showLibrary(colors) { imported++ }
        val likedCard = compose.onNodeWithTag("open_liked_songs").fetchSemanticsNode().boundsInRoot
        val downloadsCard = compose.onNodeWithTag("open_downloads").fetchSemanticsNode().boundsInRoot
        val importedCard = compose.onNodeWithTag("import_playlist_banner_card").fetchSemanticsNode().boundsInRoot
        assertTrue(importedCard.bottom < likedCard.top)
        assertTrue(likedCard.right < downloadsCard.left)
        assertEquals(likedCard.top, downloadsCard.top, .5f)
        assertEquals(likedCard.width, downloadsCard.width, .5f)
        assertEquals(likedCard.height, downloadsCard.height, .5f)
        for (tag in listOf("open_liked_songs_artwork", "open_downloads_artwork")) {
            val square = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertEquals(square.width, square.height, .5f)
        }
        compose.onNodeWithTag("library_screen").performScrollToNode(hasTestTag("playlist_card_1"))
        val playlistCard = compose.onNodeWithTag("playlist_card_1").fetchSemanticsNode().boundsInRoot
        assertEquals("Use exactly the custom-playlist width", likedCard.width, playlistCard.width, .5f)
        assertEquals("Use exactly the custom-playlist height", likedCard.height, playlistCard.height, .5f)
        // Restore the initial inset: the import card must be below the fixed
        // glass header before a physical click, rather than aligned beneath it.
        compose.onNodeWithTag("library_screen").performScrollToIndex(0)
        compose.onNodeWithTag("import_playlist_banner_card").performClick()
        assertEquals(1, imported)
        val file = File("build/reports/library-downloads/$name.png").apply { parentFile?.mkdirs() }
        compose.onNodeWithTag("library_screen").captureRoboImage(file.absolutePath,
            roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
    }

    @Test fun libraryHeaderStaysFixedAndKeepsItsCreatePlaylistActionWhileTheListScrolls() {
        var creations = 0
        showLibrary(onCreate = { creations++ })
        val header = compose.onNodeWithTag("library_fixed_header").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("library_screen").performScrollToNode(hasTestTag("playlist_card_1"))
        assertEquals(header, compose.onNodeWithTag("library_fixed_header").fetchSemanticsNode().boundsInRoot)
        val preview = File("build/reports/accent-adaptation/library-header.png").apply { parentFile.mkdirs() }
        compose.onRoot().captureRoboImage(preview.absolutePath, roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
        compose.onNodeWithTag("top_settings_button").assertDoesNotExist()
        compose.onNodeWithText("WavTape").assertDoesNotExist()
        compose.onNodeWithTag("create_playlist_button").assertIsDisplayed().performClick()
        assertEquals(1, creations)
    }

    @Test fun downloadsOpensTheCollectionAndPlaysOnlySavedOfflineTracksInPlayAndShuffleOrder() {
        save("older", 1); save("newer", 2); save("paused", 3, DownloadStatus.PAUSED); save("failed", 4, DownloadStatus.FAILED)
        showLibrary()
        compose.onNodeWithTag("open_downloads").performClick()
        awaitDownloads()
        compose.onNodeWithTag("download_collection").assertDoesNotExist()
        val file = File("build/reports/library-downloads/collection.png").apply { parentFile?.mkdirs() }
        compose.onNodeWithTag("library_downloads_page").captureRoboImage(file.absolutePath,
            roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
        compose.onNodeWithContentDescription("Play all").performScrollTo().performClick()
        compose.waitUntil(5_000) { play != null }
        assertEquals(listOf("newer", "older"), play!!.second.map { it.id })
        assertEquals("newer", play!!.first.id)
        assertTrue(play!!.second.all { Uri.parse(it.audioUrl).scheme == "xtreme-offline" && it.isCached })
        compose.runOnIdle { play = null }
        compose.onNodeWithContentDescription("Shuffle").performScrollTo().performClick()
        compose.waitUntil(5_000) { play != null }
        assertEquals(setOf("newer", "older"), play!!.second.map { it.id }.toSet())
        assertEquals(play!!.second.first().id, play!!.first.id)
        compose.onNodeWithText("Saved paused").assertDoesNotExist()
        compose.onNodeWithText("Saved failed").assertDoesNotExist()
        compose.onNodeWithTag("playlist_back_button").assertDoesNotExist()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithTag("library_screen").assertExists()
    }

    @Test fun missingSavedFilesCannotStartAnOnlineStreamAndTheCollectionUpdatesToEmpty() {
        save("missing", 1, audio = false)
        showLibrary()
        compose.onNodeWithTag("open_downloads").performClick()
        awaitDownloads()
        val playAll = hasContentDescription("Play all") and isEnabled()
        compose.waitUntil(5_000) { compose.onAllNodes(playAll).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(playAll).performScrollTo().performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Saved audio is missing. Download this track again.").fetchSemanticsNodes().isNotEmpty() }
        assertNull(play)
        // Bring the next lazy item into view; it is not required to be prefetched.
        compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("playlist_detail_screen"))).performScrollToIndex(1)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("No downloads yet").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("No downloads yet").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Play all").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithContentDescription("Shuffle").assertIsNotEnabled()
        compose.onNodeWithTag("downloads_delete").assertIsNotEnabled()
    }

    @Test fun downloadsDeletionUsesCenteredMatchingControlsAndKeepsPendingTransfers() {
        save("older", 1); save("newer", 2); save("paused", 3, DownloadStatus.PAUSED)
        showLibrary()
        compose.onNodeWithTag("open_downloads").performClick()
        awaitDownloads()
        compose.onNodeWithTag("downloads_delete").performScrollTo()
        val shuffle = compose.onNodeWithTag("playlist_shuffle").fetchSemanticsNode().boundsInRoot
        val play = compose.onNodeWithTag("playlist_play").fetchSemanticsNode().boundsInRoot
        val delete = compose.onNodeWithTag("downloads_delete").fetchSemanticsNode().boundsInRoot
        val actions = compose.onNodeWithTag("playlist_actions").fetchSemanticsNode().boundsInRoot
        assertEquals(shuffle.width, delete.width, .5f)
        assertEquals(shuffle.height, delete.height, .5f)
        assertTrue(shuffle.right < play.left && play.right < delete.left)
        assertEquals(actions.center.x, (shuffle.left + delete.right) / 2f, .5f)

        compose.onNodeWithTag("downloads_delete").performClick()
        compose.onNodeWithTag("downloads_delete_cancel").performClick()
        assertEquals(setOf("older", "newer", "paused"), store.records.value.keys)
        compose.onNodeWithTag("downloads_delete").performClick()
        compose.onNodeWithTag("downloads_delete_confirm").performClick()
        compose.waitUntil(5_000) { store.records.value.keys == setOf("paused") }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("downloads_delete") and !isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("downloads_delete").performScrollTo().assertIsNotEnabled()
        assertEquals(DownloadStatus.PAUSED, store.records.value["paused"]?.status)
    }

    @Test fun settingsKeepsPreferencesAndStorageControlsWithoutTheSavedTrackBrowser() {
        save("only-in-library", 1)
        compose.setContent { MaterialTheme { CompositionLocalProvider(LocalAppColors provides DarkAppColors) {
            DownloadsPage(store = store)
        } } }
        compose.onNodeWithTag("downloads_wifi_only").assertExists()
        compose.onNodeWithText("Download quality").assertExists()
        compose.onNodeWithText("Saved only-in-library").assertDoesNotExist()
        compose.onNodeWithText("Search downloads").assertDoesNotExist()
        compose.onNodeWithText("Play downloaded").assertDoesNotExist()
        compose.onNodeWithTag("clear_downloads").assertExists()
        compose.onNodeWithText("Find and play your saved tracks in Library → Downloads.").assertDoesNotExist()
        compose.onNodeWithTag("download_storage_summary").assertExists()
    }

    @Test fun likedSongsShowsDefaultArtworkAndKeepsPlaybackWorking() = checkLikedSongsPage()

    @Test @Config(qualifiers = "w740dp-h600dp-land")
    fun landscapeLikedSongsShowsDefaultArtworkAndKeepsPlaybackWorking() =
        checkLikedSongsPage(ArtworkLayout.WIDE_LANDSCAPE)

    private fun checkLikedSongsPage(layout: ArtworkLayout = ArtworkLayout.PORTRAIT) {
        showLibrary()
        compose.onNodeWithTag("open_liked_songs").performClick()
        awaitCollection()
        assertDefaultArtworkBeforePlaybackActions(layout)
        compose.onNodeWithTag("download_collection").assertExists()
        compose.onNodeWithContentDescription("Play all").performScrollTo().performClick()
        assertEquals(liked.id, play!!.first.id)
        assertEquals(listOf(liked.id), play!!.second.map { it.id })
    }

    @Test fun downloadsShowsDefaultArtwork() = checkDownloadsPage()

    @Test @Config(qualifiers = "w740dp-h600dp-land")
    fun landscapeDownloadsShowsDefaultArtwork() = checkDownloadsPage(ArtworkLayout.WIDE_LANDSCAPE)

    @Test @Config(qualifiers = "w600dp-h500dp-land")
    fun compactLandscapeDownloadsShowsArtworkBesideTheTitle() = checkDownloadsPage(ArtworkLayout.COMPACT_LANDSCAPE)

    private fun checkDownloadsPage(layout: ArtworkLayout = ArtworkLayout.PORTRAIT) {
        save("downloaded-song", 1)
        showLibrary()
        compose.onNodeWithTag("open_downloads").performClick()
        awaitDownloads()
        assertDefaultArtworkBeforePlaybackActions(layout)
        compose.onNodeWithTag("download_collection").assertDoesNotExist()
    }

    @Test fun likedSongsAndDownloadsHeaderArtworkStartsCleanlyFromTopWithoutBlackFade() {
        save("downloaded-song", 1)
        showLibrary(DarkAppColors)

        // Liked Songs portrait header artwork top row must show purple/pink artwork, not black fade
        compose.onNodeWithTag("open_liked_songs").performClick()
        awaitCollection()
        val likedFile = File.createTempFile("liked-top-art-", ".png")
        val likedImage = try {
            compose.onNodeWithTag("playlist_profile_artwork").captureRoboImage(
                likedFile.absolutePath,
                roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record)
            )
            javax.imageio.ImageIO.read(likedFile)
        } finally { likedFile.delete() }
        val likedTop = java.awt.Color(likedImage.getRGB(likedImage.width / 2, 0))
        val likedMid = java.awt.Color(likedImage.getRGB(likedImage.width / 2, likedImage.height / 4))
        assertTrue("Liked Songs top edge must not be black/faded (got $likedTop)", likedTop.red > 80 || likedTop.blue > 120)
        assertTrue("Liked Songs top edge should stay close to full artwork luminance",
            kotlin.math.abs(likedTop.blue - likedMid.blue) < 90)

        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithTag("library_screen").assertExists()

        // Downloads portrait header artwork top row must show teal/blue artwork, not black fade
        compose.onNodeWithTag("open_downloads").performClick()
        awaitDownloads()
        val downloadsFile = File.createTempFile("downloads-top-art-", ".png")
        val downloadsImage = try {
            compose.onNodeWithTag("playlist_profile_artwork").captureRoboImage(
                downloadsFile.absolutePath,
                roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record)
            )
            javax.imageio.ImageIO.read(downloadsFile)
        } finally { downloadsFile.delete() }
        val downloadsTop = java.awt.Color(downloadsImage.getRGB(downloadsImage.width / 2, 0))
        val downloadsMid = java.awt.Color(downloadsImage.getRGB(downloadsImage.width / 2, downloadsImage.height / 4))
        assertTrue("Downloads top edge must not be black/faded (got $downloadsTop)", downloadsTop.green > 70 || downloadsTop.blue > 100)
        assertTrue("Downloads top edge should stay close to full artwork luminance",
            kotlin.math.abs(downloadsTop.blue - downloadsMid.blue) < 90)
    }

    @Test fun pinnedRoundPlayButtonsAreCompactAndPlayWithoutOpeningTheCollection() {
        save("older", 1)
        save("newer", 2)
        showLibrary()
        for ((button, card) in listOf("play_liked_songs" to "open_liked_songs", "play_downloads" to "open_downloads")) {
            val circle = compose.onNodeWithTag("${button}_circle", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val art = compose.onNodeWithTag("${card}_artwork", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val density = context.resources.displayMetrics.density
            assertEquals(38.4f * density, circle.width, .5f)
            assertEquals(circle.width, circle.height, .5f)
            assertTrue(circle.left >= art.left && circle.top >= art.top && circle.right <= art.right && circle.bottom <= art.bottom)
            assertTrue(circle.center.x > art.center.x && circle.center.y > art.center.y)
        }
        compose.onNodeWithTag("play_liked_songs").performClick()
        assertEquals(liked.id, play!!.first.id)
        play = null
        compose.onNodeWithTag("play_downloads").performClick()
        compose.waitUntil(5_000) { play != null }
        assertEquals(listOf("newer", "older"), play!!.second.map { it.id })
        assertEquals("newer", play!!.first.id)
        assertTrue(play!!.second.all { Uri.parse(it.audioUrl).scheme == OfflineDownloads.SCHEME && it.isCached })
        compose.onNodeWithTag("library_screen").assertExists()
        compose.onNodeWithTag("playlist_detail_screen").assertDoesNotExist()
        val file = File("build/reports/collection-card-play/library.png").apply { parentFile?.mkdirs() }
        compose.onNodeWithTag("library_screen").captureRoboImage(file.absolutePath,
            roborazziOptions = RoborazziOptions(taskType = RoborazziTaskType.Record))
    }

    @Test fun directDownloadsPlaybackSkipsMissingFilesAndIncompleteDownloads() {
        save("available", 1)
        save("missing", 5, audio = false)
        save("paused", 10, DownloadStatus.PAUSED)
        showLibrary()
        compose.onNodeWithTag("play_downloads").performClick()
        compose.waitUntil(5_000) { play != null }
        assertEquals(listOf("available"), play!!.second.map { it.id })
        assertEquals(DownloadStatus.FAILED, store.records.value["missing"]!!.status)
        compose.onNodeWithTag("playlist_detail_screen").assertDoesNotExist()
    }

    @Test fun downloadsPageExcludesMissingUpcomingAudioFromThePlaybackQueue() {
        save("missing-upcoming", 1, audio = false)
        save("available-first", 2)
        showLibrary()
        compose.onNodeWithTag("open_downloads").performClick()
        awaitDownloads()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("Play all") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Play all").performScrollTo().performClick()
        compose.waitUntil(5_000) { play != null }
        assertEquals(listOf("available-first"), play!!.second.map { it.id })
        assertEquals(DownloadStatus.FAILED, store.records.value["missing-upcoming"]!!.status)
    }

    @Test fun emptyDownloadsHaveNoDirectPlayAction() {
        showLibrary()
        compose.onNodeWithTag("play_downloads").assertDoesNotExist()
    }

    @Test fun delayedDownloadsPreparationCannotReplaceANewerLikedSongsSelection() {
        val saved = save("delayed-download", 1)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate)
        val owner = com.example.ui.viewmodel.PlaybackLaunchOwner()
        val gate = kotlinx.coroutines.CompletableDeferred<List<MusicTrack>>()
        var pending: kotlinx.coroutines.Deferred<Boolean>? = null
        try {
            compose.setContent { MaterialTheme {
                CompositionLocalProvider(LocalAppColors provides DarkAppColors.copy(dynamicGlassEnabled = false),
                    LocalDynamicGlassEnabled provides false, LocalVisualEffectsActive provides false,
                    LocalArtworkRequestsActive provides false) {
                    LibraryScreen(listOf(liked), playlists, onTrackClick = { track, queue -> play = track to queue },
                        onToggleFavorite = {}, onOpenPlaylist = {}, onCreatePlaylistClick = {}, downloadStore = store,
                        onPlayLikedSongs = { owner.current = scope.launch { play = liked to listOf(liked) } },
                        onPrepareDownloads = {
                            val request = owner.prepare(scope, load = {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() }
                            }) { songs -> play = songs.first() to songs; true }
                            pending = request
                            request.await()
                        })
                }
            } }
            compose.waitUntil(30_000) { compose.onAllNodesWithTag("play_downloads").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("play_downloads").performClick()
            compose.waitUntil(30_000) { pending?.isActive == true }
            compose.onNodeWithTag("play_liked_songs").performClick()
            gate.complete(listOf(saved))
            runBlocking { kotlinx.coroutines.withTimeout(30_000) { pending!!.join() } }
            compose.waitUntil(30_000) { play?.first?.id == liked.id }
            compose.runOnIdle {
                assertEquals(listOf(liked.id), play!!.second.map { it.id })
                assertTrue(pending!!.isCancelled)
            }
        } finally {
            gate.complete(listOf(saved))
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test fun customPlaylistPlayUsesItsIdentityWithoutOpeningItsPage() {
        showLibrary()
        compose.onNodeWithTag("library_screen").performScrollToNode(hasTestTag("playlist_card_1"))
        compose.onNodeWithTag("play_playlist_1").performClick()
        assertEquals(CollectionPlaybackTarget.SavedPlaylist(1), quickPlay)
        assertNull(openedPlaylist)
        compose.onNodeWithTag("playlist_card_1").performClick()
        assertEquals(1L, openedPlaylist)
    }

    private fun awaitCollection() {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("playlist_profile_name").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun assertDefaultArtworkBeforePlaybackActions(layout: ArtworkLayout) {
        val play = compose.onNodeWithContentDescription("Play all").performScrollTo().assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        val artworkTag = if (layout == ArtworkLayout.PORTRAIT) "playlist_profile_artwork" else "landscape_playlist_artwork"
        val art = compose.onNodeWithTag(artworkTag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(art.width, art.height, .5f)
        compose.onNodeWithTag("library_collection_symbol", useUnmergedTree = true).assertIsDisplayed()
        val title = compose.onNodeWithTag("playlist_profile_name").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        when (layout) {
            ArtworkLayout.PORTRAIT -> assertTrue("Artwork precedes the playlist details", art.bottom <= title.top)
            ArtworkLayout.WIDE_LANDSCAPE -> {
                val summary = compose.onNodeWithTag("playlist_profile_header").assertIsDisplayed()
                    .fetchSemanticsNode().boundsInRoot
                assertEquals("Artwork is centered in the wide summary pane", summary.center.x, art.center.x, 1f)
                assertTrue("Artwork sits above the title in the summary pane", art.bottom <= title.top)
            }
            ArtworkLayout.COMPACT_LANDSCAPE -> assertTrue("Artwork sits beside the title", art.right <= title.left)
        }
        assertTrue("Actions follow artwork and title", play.top >= maxOf(art.bottom, title.bottom))
    }

    private fun awaitDownloads() {
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("playlist_detail_screen").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("library_downloads_page").assertExists()
    }
}
