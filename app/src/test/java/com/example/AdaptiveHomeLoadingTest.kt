package com.example

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.*
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.data.cache.*
import com.example.data.model.*
import com.example.data.remote.YouTubeHomeParser
import com.example.data.remote.YouTubeMusicApiService
import com.example.data.repository.MusicRepository
import com.example.performance.BackgroundWorkCoordinator
import com.example.playback.PlaybackManager
import com.example.ui.viewmodel.HomeViewModel
import java.time.Duration
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** Cached presentation is immediate; independent startup work publishes as data becomes available. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AdaptiveHomeLoadingTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var db: MusicDatabase
    private lateinit var player: PlaybackManager
    private val stores = mutableListOf<ViewModelStore>()
    private val primary = AtomicInteger(); private val supplements = AtomicInteger(); private val profiles = AtomicInteger()
    private val cores = AtomicInteger(); private val historyReads = AtomicInteger(); private val artistReads = AtomicInteger()
    private var clockPump: Job? = null
    private fun song(n: Int) = MusicTrack("yt_${NativeFeedFixtures.id(n)}", "Song $n", "Artist $n", "Album", 120_000, "", "",
        primaryArtists = listOf("Artist $n"))
    private fun shelf(n: Int) = ServerHomeShelf("s$n", when(n) { 1 -> "Quick Picks"; 2 -> "Albums & Singles"; 3 -> "Trending Community Playlists"; else -> "Native $n" }, tracks = listOf(song(n)))
    private val native get() = listOf(5, 3, 2, 1, 4, 6, 7).map(::shelf)
    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        UserProfilePreferences.saveUserProfile(app, UserProfile(countryCode = "US"))
        BackgroundWorkCoordinator.apply { foreground(true); windowFocus(true); firstFrameRendered(); scrolling(false); touch(false); frame(2, 1) }
        db = Room.inMemoryDatabaseBuilder(app, MusicDatabase::class.java).addCallback(object : androidx.room.RoomDatabase.Callback() {
            override fun onOpen(db: androidx.sqlite.db.SupportSQLiteDatabase) { HomeInputRevisionTriggers.install(db) }
        }).setQueryCallback({ sql, _ ->
            if (sql.contains("END AS total") && sql.contains("FROM listening_events")) historyReads.incrementAndGet()
            if (sql.contains("FROM listening_totals") && sql.contains("GROUP BY identity")) artistReads.incrementAndGet()
        }, Executor { it.run() }).build()
        player = PlaybackManager(app, MusicRepository(db.musicDao(), app))
        clockPump = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { while (isActive) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(25)); delay(25)
        } }
    }
    @After fun close() = runBlocking<Unit> {
        stores.forEach { it.clear() }; player.release(); db.close(); clockPump?.cancelAndJoin()
        BackgroundWorkCoordinator.foreground(false); Dispatchers.resetMain()
    }
    private suspend fun history() {
        db.musicDao().insertOrUpdateTrack(TrackEntity.fromMusicTrack(song(1)))
        db.listeningEventDao().insertListeningEvent(ListeningEventEntity(trackId = song(1).id, artistName = song(1).artist,
            eventType = "ACTUAL_PLAY", playedDurationMs = 30_000, sessionId = "returning"))
        db.saveArtistTotal(song(1)); historyReads.set(0); artistReads.set(0)
    }
    private suspend fun cache(profile: Boolean = false, artists: Boolean = false, includeNative: Boolean = true) {
        HomeCardCache(app).save(SavedHomeCards("US|anonymous", System.currentTimeMillis(), serverShelves = if (includeNative) native else emptyList(),
            serverFetchSucceeded = includeNative, history = com.example.ui.viewmodel.SectionState("Jump Back In", tracks = listOf(song(1))),
            artists = if (artists) listOf(com.example.ui.viewmodel.MostListenedArtist("Artist 1", 1, listOf(song(1)))) else emptyList(),
            profileShelfKey = if (profile) HomeCacheIdentity.profile(UserProfile(countryCode = "US"), "anonymous") else "", profileFetchedAt = System.currentTimeMillis(),
            profileFetchSucceeded = profile, profileShelf = if (profile) shelf(20).copy(title = "Music for You") else null))
    }
    private suspend fun model(core: CompletableDeferred<Unit>? = null, profile: CompletableDeferred<Unit>? = null,
        failHome: Boolean = false, failProfile: Boolean = false, draw: Boolean = true,
        nativeGate: CompletableDeferred<Unit>? = null, awaitNative: Boolean = true): HomeViewModel {
        val store = ViewModelStore().also(stores::add)
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = HomeViewModel(
                MusicRepository(db.musicDao(), app), player, app, db,
                homeLoader = { _, token, _ -> primary.incrementAndGet(); nativeGate?.await(); if (failHome) throw java.io.IOException("Offline")
                    YouTubeHomeParser.ParsedHomeFeed(if (token == null) native else listOf(shelf(30)), if (token == null) "next" else null) },
                profileLoader = { _, _, _ -> profiles.incrementAndGet(); profile?.await()
                    if (failProfile) throw java.io.IOException("Profile unavailable")
                    YouTubeMusicApiService.ProfileShelfResult(shelf(20).copy(title = "Music for You")) },
                accountIdentity = { "anonymous" }, accountUpdates = emptyFlow<Unit>(), connectivityUpdates = emptyFlow(),
                supplementalLoader = { _, _, _ -> supplements.incrementAndGet(); if (failHome) throw java.io.IOException("Offline")
                    YouTubeHomeParser.ParsedHomeFeed(emptyList(), null) },
                prepareCoreTabs = { cores.incrementAndGet(); core?.await() }) as T
        }
        val vm = ViewModelProvider(store, factory)[HomeViewModel::class.java]
        vm.setHomeVisible(true)
        if (awaitNative) withTimeout(5_000) { vm.initialHomePreparedAt.first { it != null } }
        if (draw) {
            vm.onHomeFrameDrawn()
            withTimeout(5_000) { while (cores.get() == 0) delay(10) }
            if (core == null) withTimeout(5_000) { vm.coreTabsReady.first { it } }
        }
        return vm
    }
    private suspend fun recent(vm: HomeViewModel) {
        withTimeout(5_000) { vm.recentlyPlayed.first { it.isNotEmpty() } }
    }

    @Test fun fullCacheIsAvailableWithoutWaitingForFirstDrawOrNetwork() = runBlocking<Unit> {
        history(); cache()
        val vm = model(draw = false)
        withTimeout(5_000) { vm.serverCards.first { cards -> cards.count { it.shelf != null } == 7 } }
        assertEquals(listOf("Quick Picks", "Albums & Singles", "Trending Community Playlists"),
            vm.serverCards.value.take(3).map { it.shelf?.title })
        assertEquals(0, primary.get())
        assertEquals(0, cores.get())
    }

    @Test fun cachedProfileAndLocalHistoryAreIndependentOfAStalledNativeRequest() = runBlocking<Unit> {
        history(); cache(profile = true, artists = true, includeNative = false)
        val release = CompletableDeferred<Unit>()
        try {
            val vm = model(nativeGate = release, awaitNative = false)
            recent(vm)
            withTimeout(5_000) {
                vm.profileShelf.first { it?.title == "Music for You" }
                vm.mostListenedArtists.first { it.singleOrNull()?.name == "Artist 1" }
            }
            assertTrue(vm.serverShelves.value.isEmpty())
            assertTrue(vm.coreTabsReady.value)
            assertEquals(0, profiles.get())
        } finally { release.complete(Unit) }
    }

    @Test fun blockedCoreAndProfileDoNotDelayLocalRankingOrNativeShelves() = runBlocking<Unit> {
        history()
        val core = CompletableDeferred<Unit>()
        val profile = CompletableDeferred<Unit>()
        try {
            val vm = model(core = core, profile = profile)
            recent(vm)
            withTimeout(5_000) {
                vm.mostListenedArtists.first { it.isNotEmpty() }
                vm.revealedShelfCount.first { it == 7 }
            }
            assertFalse(vm.coreTabsReady.value)
            assertNull(vm.profileShelf.value)
            core.complete(Unit); profile.complete(Unit)
            withTimeout(5_000) {
                vm.coreTabsReady.first { it }
                vm.profileShelf.first { it != null }
            }
        } finally { core.complete(Unit); profile.complete(Unit) }
    }

    @Test fun interruptedCorePreparationReleasesItsAdmissionLease() = runBlocking<Unit> {
        val release = CompletableDeferred<Unit>()
        try {
            val vm = model(core = release)
            assertTrue(BackgroundWorkCoordinator.isCoreTabsPreparing())
            vm.setHomeVisible(false)
            withTimeout(5_000) { while (BackgroundWorkCoordinator.isCoreTabsPreparing()) delay(10) }
            assertFalse(vm.coreTabsReady.value)
            release.complete(Unit)
            vm.setHomeVisible(true)
            withTimeout(5_000) { vm.coreTabsReady.first { it } }
        } finally { release.complete(Unit) }
    }

    @Test fun offlineNativeAndProfileErrorsDoNotEraseUsableLocalHistory() = runBlocking<Unit> {
        history()
        val vm = model(failHome = true, failProfile = true)
        recent(vm)
        withTimeout(5_000) {
            vm.profileStatus.first { it == com.example.ui.viewmodel.ShelfLoadStatus.ERROR }
            vm.mostListenedArtists.first { it.isNotEmpty() }
        }
        assertTrue(vm.serverShelves.value.isEmpty())
        assertTrue(vm.coreTabsReady.value)
    }

    @Test fun emptyHistoryDoesNotInventListeningContentOrBlockTheFullFeed() = runBlocking<Unit> {
        val vm = model()
        withTimeout(5_000) {
            vm.userMode.first { it == com.example.recommendation.HomeUserMode.NEW_USER }
            vm.revealedShelfCount.first { it == 7 }
        }
        assertTrue(vm.recentlyPlayed.value.isEmpty())
        assertFalse(vm.hasListenedArtists.value)
    }

    @Test fun tabReturnRetainsFreshShelvesAndOnlyRenewsLocalObservers() = runBlocking<Unit> {
        history(); cache(profile = true)
        val vm = model()
        recent(vm)
        withTimeout(5_000) { vm.serverShelves.first { it.size == 7 }; while (historyReads.get() == 0) delay(10) }
        val before = historyReads.get()
        vm.setHomeVisible(false); delay(150)
        assertEquals(7, vm.serverShelves.value.size)
        assertTrue(vm.recentlyPlayed.value.isNotEmpty())
        vm.setHomeVisible(true)
        withTimeout(5_000) { while (historyReads.get() <= before) delay(10) }
        assertEquals(0, primary.get()); assertEquals(0, profiles.get()); assertEquals(1, cores.get())
    }

    @Test fun aSlowRefreshKeepsTheCompleteStaleCacheVisible() = runBlocking<Unit> {
        HomeCardCache(app).saveHome(SavedHomeCards("US|anonymous", System.currentTimeMillis() - 20 * 60_000L,
            serverShelves = native, serverFetchSucceeded = true))
        val release = CompletableDeferred<Unit>()
        try {
            val vm = model(nativeGate = release)
            withTimeout(5_000) {
                vm.serverShelves.first { it.size == 7 }
                while (primary.get() == 0) delay(10)
            }
            assertEquals(7, vm.serverCards.value.count { it.shelf != null })
        } finally { release.complete(Unit) }
    }

    @Test fun nativeContinuationStartsOnlyOnDemandAndAnActiveRequestIsPromoted() = runBlocking<Unit> {
        val vm = model()
        withTimeout(5_000) { vm.serverShelves.first { it.size == 7 }; vm.refreshHome(false).join() }
        assertEquals(1, primary.get())
        vm.requestUpcomingHomePage(false).join()
        vm.requestUpcomingHomePage(true).join()
        withTimeout(5_000) { vm.serverShelves.first { it.size == 8 } }
        assertEquals(2, primary.get())
    }

    @Test fun artistShelfRemainsALimitedFifteenArtistLifetimeProjection() = runBlocking<Unit> {
        for (n in 1..18) {
            db.musicDao().insertOrUpdateTrack(TrackEntity.fromMusicTrack(song(n)))
            db.saveArtistTotal(song(n))
        }
        val vm = model()
        withTimeout(5_000) { vm.mostListenedArtists.first { it.size == 15 } }
        assertEquals(15, vm.mostListenedArtists.value.size)
    }
}
