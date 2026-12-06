package com.example.assistant

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.example.connections.ConnectionStore
import com.example.data.local.*
import com.example.data.model.MusicTrack
import com.example.data.repository.*
import com.example.ui.screens.PulseReplaySlide
import com.example.ui.screens.soundtrackFor
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.YearMonth

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AiPulseTest {
    private val today = LocalDate.parse("2026-11-30")
    private val before = PulseWindow("2026-11-17", "2026-11-24")
    private val now = PulseWindow("2026-11-24", "2026-12-01")
    private val song = music("yt_abcdefghijk", "Quiet Night", "Known Artist")
    private val other = music("yt_bcdefghijkl", "Late Rain", "New Artist")
    private fun music(id: String, title: String, artist: String) =
        MusicTrack(id, title, artist, "An Album", 180_000L, "", "", primaryArtists = listOf(artist))
    private fun row(track: MusicTrack, plays: Long, time: Long = 180_000L * plays) =
        ListeningTotal("private-origin", "", "song", track.id, track.id, track.title, track.artist, "private-artist-id",
            "content://private/art", track.durationMs, track.isrc, time, plays)
    private fun artist(track: MusicTrack) = row(track, 1).copy(kind = "artist", identity = track.artist, title = "")
    private fun event(track: MusicTrack, genre: String, completed: Boolean = true, skipped: Boolean = false) =
        ListeningEventEntity.fromTrack(track.copy(genre = genre), "private-session", if (skipped) 1_000 else 167_000,
            180_000, "ACTUAL_PLAY", completed, skipped)

    @Test fun highlightsUseRealCountsAndKeepPrivateRowsOutOfGeminiInput() {
        val private = music("local-id", "The private title", "Private musician")
        val old = PulseRows(before, listOf(row(song, 3)), listOf(artist(song)), listOf(event(song, "Rock")))
        val latest = PulseRows(now, listOf(row(song, 5), row(other, 1), row(private, 1)),
            listOf(artist(song), artist(other), artist(private)),
            List(4) { event(song, "Jazz") } + event(other, "Not a public genre", completed = false, skipped = true))
        val facts = pulseFacts(PulseHistory(ListeningPeriod.WEEKLY, latest, latest, old, setOf(song.artist, private.artist)))
        assertEquals(7L, facts.summary.plays)
        assertEquals(4L, facts.repeatPlays)
        assertEquals(80, facts.completionPercent)
        assertEquals(20, facts.skipPercent)
        assertEquals(PulseIdentity.REPEAT, facts.identity)
        assertEquals(listOf(other.artist), facts.evolution!!.firstHeard)
        assertEquals(listOf(song.artist), facts.evolution.returning)
        assertEquals("rock", facts.evolution.previousGenre)
        assertEquals("jazz", facts.evolution.currentGenre)
        val input = facts.insightInput("en-US")
        assertEquals(2, input.getJSONArray("top_public_recordings").length())
        assertTrue(input.toString().contains(song.title))
        for (secret in listOf("private", "unrecognized", "Not a public genre", song.id, other.id)) {
            assertFalse(input.toString().contains(secret))
        }
    }

    @Test fun sparseOrEmptyHistoryNeverShowsAnInventedTrend() {
        val empty = PulseRows(before, emptyList(), emptyList(), emptyList())
        val newest = PulseRows(now, listOf(row(song, 1)), listOf(artist(song)), emptyList())
        val facts = pulseFacts(PulseHistory(ListeningPeriod.WEEKLY, newest, newest, empty, emptySet()))
        assertFalse(facts.canInterpret)
        assertNull(facts.evolution)
        assertEquals(PulseIdentity.DEVELOPING, facts.identity)
        assertNull(facts.completionPercent)
        assertFalse(pulseFacts(PulseHistory(ListeningPeriod.WEEKLY, empty, empty, empty, emptySet())).hasHistory)
        assertFalse(facts.insightInput("en").has("comparison"))
    }

    @Test fun roomComparisonUsesNonoverlappingWindowsAndSavedPlaylistUsesExistingOrder() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = MusicDatabase.createInMemoryDatabase(context)
        val file = java.io.File.createTempFile("pulse-test-", ".json", context.cacheDir).apply { delete() }
        val repository = ListeningStatsRepository(context, db, pendingFile = file, dateProvider = { today })
        try {
            val totals = db.listeningStatsDao()
            totals.put(row(song, 4).copy(bucket = "2026-11-23"))
            totals.put(row(other, 5).copy(bucket = "2026-11-24"))
            totals.put(row(song, 9).copy(bucket = "2026-11"))
            val weekly = repository.pulseHistory(ListeningPeriod.WEEKLY)
            assertEquals(before, weekly.previous.window)
            assertEquals(now, weekly.current.window)
            assertEquals(4L, weekly.previous.songs.single().plays)
            assertEquals(5L, weekly.selected.songs.single().plays)
            val lifetime = repository.pulseHistory(ListeningPeriod.LIFETIME)
            assertEquals(lifetime.previous.window.end, lifetime.current.window.start)
            assertEquals(90, java.time.temporal.ChronoUnit.DAYS.between(
                LocalDate.parse(lifetime.current.window.start), LocalDate.parse(lifetime.current.window.end)).toInt())
            assertEquals(9L, lifetime.selected.songs.single().plays)
            val music = MusicRepository(db.musicDao())
            val id = music.createPlaylistWithTracks("Discovery", "Pulse", tracks = listOf(other, song))
            assertTrue(id > 0)
            val saved = music.getPlaylistWithTracks(id).first()
            assertEquals(listOf(other.id, song.id), saved?.musicTracks?.map { it.id })
        } finally {
            repository.close(); db.close(); file.delete()
        }
    }

    @Test fun replayLocksTheLastCompletedMonthAndGroupsActualDatesIntoWeeks() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = MusicDatabase.createInMemoryDatabase(context)
        val file = java.io.File.createTempFile("pulse-month-", ".json", context.cacheDir).apply { delete() }
        val directory = kotlin.io.path.createTempDirectory(context.cacheDir.toPath(), "pulse-archive-").toFile()
        var repository = ListeningStatsRepository(context, db, pendingFile = file, dateProvider = { today })
        try {
            val totals = db.listeningStatsDao()
            totals.put(row(other, 20).copy(bucket = "2026-10"))
            totals.put(row(other, 20).copy(bucket = "2026-10-31"))
            totals.put(row(other, 25).copy(bucket = "2026-12"))
            totals.put(row(other, 25).copy(bucket = "2026-12-01"))
            totals.put(row(song, 2).copy(bucket = "2026-11-01"))
            totals.put(row(song, 3).copy(bucket = "2026-11-29"))
            val month = YearMonth.from(today)
            val fallback = PulseReplayStore.buildSnapshot(repository.pulseReplayRaw(month), month)
            assertEquals(5L, fallback.totalPlays)
            assertEquals("2026-11-29", fallback.peakDay?.dateIso)
            assertEquals(setOf("2026-11-01", "2026-11-29"), fallback.dailyMillis.keys)

            totals.put(row(song, 5).copy(bucket = "2026-11"))
            totals.put(artist(song).copy(bucket = "2026-11"))
            val beforeMonthEnd = PulseReplayStore.load(directory, today) { repository }
            assertEquals("2026-10", beforeMonthEnd.snapshotMonth)
            assertEquals(20L, beforeMonthEnd.totalPlays)
            db.musicDao().insertOrUpdateTrack(TrackEntity.fromMusicTrack(song.copy(language = "Punjabi")))
            val december = month.plusMonths(1)
            val snapshot = PulseReplayStore.load(directory, december.atDay(1)) { repository }
            assertEquals("2026-11", snapshot.snapshotMonth)
            assertEquals(5L, snapshot.totalPlays)
            assertEquals(song.id, snapshot.topSongs.single().trackId)
            assertEquals(song.artist, snapshot.topArtists.single().name)
            assertEquals(song.id, snapshot.topArtists.single().artworkTrackId)
            assertEquals(listOf(song.album), snapshot.topAlbums.map { it.title })
            assertTrue(snapshot.topGenres.isEmpty())

            totals.put(row(song, 8).copy(bucket = "2026-11"))
            totals.put(row(other, 40).copy(bucket = "2026-12"))
            repository.close()
            repository = ListeningStatsRepository(context, db, pendingFile = file, dateProvider = { today })
            val archiveFile = directory.resolve("2026-11.json")
            val archivedBytes = archiveFile.readBytes()
            val noLiveHistory = { error("A stored Replay must not reopen or refresh its history") }
            val reopened = PulseReplayStore.load(directory, december.atDay(6), noLiveHistory)
            assertEquals(snapshot, reopened)
            assertArrayEquals(archivedBytes, archiveFile.readBytes())
            assertEquals(snapshot, PulseReplayStore.load(directory, december.atEndOfMonth(), noLiveHistory))

            val january = december.plusMonths(1)
            val next = PulseReplayStore.load(directory, january.atDay(1)) { repository }
            assertEquals("2026-12", next.snapshotMonth)
            assertEquals(40L, next.totalPlays)
            val empty = PulseReplayStore.load(directory, january.plusMonths(1).atDay(1)) { repository }
            assertEquals("2027-01", empty.snapshotMonth)
            assertFalse(empty.hasData)

            val weeks = replayMonthWeeks(month)
            assertEquals(6, weeks.size)
            assertTrue(weeks.all { it.size == 7 })
            assertEquals(LocalDate.parse("2026-11-01"), weeks.first().last())
            assertEquals(LocalDate.parse("2026-11-29"), weeks[4].last())
            assertEquals(today, weeks.last().first())
            assertEquals((1..30).map(month::atDay), weeks.flatten().filterNotNull())
        } finally {
            repository.close(); db.close(); file.delete(); directory.deleteRecursively()
        }
    }

    @Test fun replayRolloverIsTheEndOfTheLocalFinalDayIncludingLeapDay() {
        val zone = java.time.ZoneId.of("Asia/Kolkata")
        val leapDay = java.time.ZonedDateTime.of(2028, 2, 29, 23, 59, 59, 0, zone)
        assertEquals(java.time.ZonedDateTime.of(2028, 3, 1, 0, 0, 0, 0, zone), nextReplayRollover(leapDay))
        val december = java.time.ZonedDateTime.of(2026, 12, 6, 9, 30, 0, 0, zone)
        assertEquals(java.time.ZonedDateTime.of(2027, 1, 1, 0, 0, 0, 0, zone), nextReplayRollover(december))
    }

    @Test fun openingReplayTwiceKeepsOneMonthEndJobAndAnEarlyWorkerCannotFinalizeIt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WorkManagerTestInitHelper.initializeTestWorkManager(context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build())
        val manager = WorkManager.getInstance(context)
        val december = java.time.ZonedDateTime.parse("2026-12-06T09:30:00+05:30[Asia/Kolkata]")
        val name = "wavtape-pulse-replay-2026-12"
        try {
            schedulePulseReplay(context, december)
            val first = manager.getWorkInfosForUniqueWork(name).get().single()
            schedulePulseReplay(context, december.plusDays(1))
            val reopened = manager.getWorkInfosForUniqueWork(name).get().single()
            assertEquals(first.id, reopened.id)
            assertEquals(WorkInfo.State.ENQUEUED, reopened.state)
            val worker = TestListenableWorkerBuilder.from(context, PulseReplayWorker::class.java)
                .setInputData(workDataOf("month" to YearMonth.now().plusMonths(1).toString()))
                .build() as PulseReplayWorker
            assertEquals(ListenableWorker.Result.retry(), worker.doWork())
            assertFalse(pulseReplayArchiveDirectory(context).exists())
        } finally {
            manager.cancelAllWork().await()
        }
    }

    @Test fun replayUsesTheTopArtistsMostListenedTrackUntilTheSongOfTheMonthReveal() {
        val opener = music("yt_cdefghijklm", "Deep Cut", "Guest, Known Artist")
        val songRows = listOf(row(other, 8, 720_000), row(song, 3, 220_000), row(opener, 2, 280_000))
        val artistRows = listOf(artist(song).copy(listenedMs = 900_000), artist(other).copy(listenedMs = 720_000))
        val raw = PulseReplayRaw(songRows, artistRows, emptyList(), emptyList(), emptyMap())
        val snapshot = PulseReplayStore.buildSnapshot(raw, YearMonth.from(today))

        assertEquals(song.artist, snapshot.topArtists.first().name)
        assertEquals(song.id, snapshot.topArtists.first().artworkTrackId)
        assertEquals(opener.id, snapshot.topArtistSoundtrack?.id)
        assertEquals(other.id, snapshot.topSongs.first().trackId)
        assertEquals(other.id, snapshot.monthSongSoundtrack?.id)
        val openingSlides = listOf(PulseReplaySlide.COVER, PulseReplaySlide.MINUTES, PulseReplaySlide.BIGGEST_DAY,
            PulseReplaySlide.PEAK_HOUR, PulseReplaySlide.TOP_GENRES, PulseReplaySlide.TOP_ARTIST_REVEAL, PulseReplaySlide.TOP_ARTISTS)
        val closingSlides = listOf(PulseReplaySlide.TOP_SONG_REVEAL, PulseReplaySlide.REST_OF_TOP_SONGS,
            PulseReplaySlide.TOP_ALBUMS, PulseReplaySlide.EXPLORED, PulseReplaySlide.SUMMARY)
        assertTrue(openingSlides.all { snapshot.soundtrackFor(it)?.id == opener.id })
        assertTrue(closingSlides.all { snapshot.soundtrackFor(it)?.id == other.id })
        assertNull(snapshot.soundtrackFor(null))
    }

    @Test fun eachModeUsesItsOwnEligibilityAndRediscoverRequiresRealOlderFavorites() {
        val cut = "2026-08-01"
        val old = song.copy(album = "Old Favorite")
        val private = music("private-id", "Private seed", "Private artist")
        val blocked = music("yt_fghijklmnop", "Skipped", "Known Artist")
        val taste = PulseTaste(PulseDiscoveryHistory(listOf(row(old, 3), row(other, 8)),
            mapOf(old.id to cut, other.id to today.toString()), listOf(old, private),
            listOf(event(old, "Jazz"), event(blocked, "Jazz", completed = false, skipped = true))), today)
        val favoriteAlbumCut = music("yt_cdefghijklm", "New title", old.artist).copy(album = old.album)
        val deepCut = music("yt_defghijklmn", "Another title", old.artist).copy(album = "Another record")
        val unfamiliar = music("yt_efghijklmno", "New title", "An Unheard Artist")
        assertTrue(taste.accepts(favoriteAlbumCut, PulseMode.COMFORT))
        assertFalse(taste.accepts(favoriteAlbumCut, PulseMode.GEMS))
        assertTrue(taste.accepts(deepCut, PulseMode.GEMS))
        assertFalse(taste.accepts(deepCut, PulseMode.BEYOND))
        assertTrue(taste.accepts(unfamiliar, PulseMode.BEYOND))
        assertFalse(taste.accepts(blocked, PulseMode.COMFORT))
        assertFalse(taste.accepts(old.copy(id = "yt_zzzzzzzzzzz"), PulseMode.COMFORT))
        assertTrue(taste.accepts(old, PulseMode.REDISCOVER))
        assertFalse(taste.accepts(other, PulseMode.REDISCOVER))
        val preferences = AssistantMusicPreferences.from(UserProfile(name = "Private name", languages = listOf("Hindi")), "en")
        val input = taste.input(PulseMode.REDISCOVER, preferences, "en").toString()
        assertTrue(input.contains("Hindi"))
        assertTrue(input.contains(old.title))
        assertFalse(input.contains("Private"))
        assertFalse(input.contains(blocked.id))
    }

    @Test fun rejectsUnmatchedAmbiguousAndAlreadySuggestedRecordings() = runTest {
        val ambiguous = other.copy(id = "yt_cdefghijklm", album = "Different release", durationMs = 210_000)
        val live = song.copy(title = "Quiet Night (Live)")
        val candidates = listOf(PulseCandidate(CatalogueQuery(song.title, song.artist), "Similar vocals"),
            PulseCandidate(CatalogueQuery(other.title, other.artist), "A neighboring style"),
            PulseCandidate(CatalogueQuery("Missing", "Another Artist"), "A similar arrangement"))
        val catalogue = AssistantCatalogue.recommendations(candidates.map { it.query }, "US", "en") { query, _, _ ->
            when {
                query.startsWith(song.title) -> listOf(live, song)
                query.startsWith(other.title) -> listOf(other, ambiguous)
                else -> emptyList()
            }
        }
        assertEquals(listOf(song), catalogue)
        assertEquals(listOf(PulseSuggestion(song, "Similar vocals")), verifiedPulseSuggestions(candidates, catalogue, { true }))
        assertTrue(verifiedPulseSuggestions(candidates, catalogue, { true }, listOf(song)).isEmpty())
    }

    @Test fun discoveryKeepsSixVerifiedTracksAfterRejectingUnplayableSuggestions() {
        val tracks = (1..7).map { music("yt_${it.toString().padStart(11, '0')}", "Recording $it", "Artist $it") }
        val candidates = listOf(PulseCandidate(CatalogueQuery("Missing", "Unlisted Artist"), "Familiar style")) +
            tracks.map { PulseCandidate(CatalogueQuery(it.title, it.artist), "Familiar style") }
        val picks = verifiedPulseSuggestions(candidates, tracks, { true })
        assertEquals(tracks.take(6), picks.map(PulseSuggestion::track))
    }

    @Test fun shortDiscoveryCacheIsFilledWithNewVerifiedTracksAcrossTwoPasses() = runTest {
        val tracks = (1..8).map { music("yt_${it.toString().padStart(11, '0')}", "Recording $it", "Artist $it") }
        fun candidate(track: MusicTrack) = PulseCandidate(CatalogueQuery(track.title, track.artist), "A similar sound")
        val initial = tracks.take(2).map { PulseSuggestion(it, "Familiar style") }
        val rejected = candidate(tracks[2])
        val ineligible = tracks[3]
        val firstNew = tracks[4]
        var passes = 0
        val result = fillPulseDiscovery(initial, emptyList(), 6, { it != ineligible }) { excluded, checked ->
            passes++
            when (passes) {
                1 -> {
                    val candidates = listOf(rejected, candidate(ineligible), candidate(firstNew), candidate(tracks[5]))
                    candidates to PulseCatalogueMatches(listOf(ineligible, firstNew), candidates.take(3).map { it.query }.toSet())
                }
                else -> {
                    assertTrue(firstNew in excluded)
                    assertTrue(rejected.query in checked)
                    val rest = tracks.drop(5)
                    assertFalse(candidate(rest.first()).query in checked)
                    val candidates = listOf(rejected) + rest.map(::candidate)
                    candidates to PulseCatalogueMatches(listOf(tracks[2]) + rest, candidates.map { it.query }.toSet())
                }
            }
        }
        assertEquals(2, passes)
        assertEquals(tracks.take(2) + tracks.drop(4), result?.map(PulseSuggestion::track))
    }

    @Test fun catalogueBudgetDistinguishesAnUnfinishedSearchFromAnUnmatchedRecording() = runTest {
        val matched = CatalogueQuery(song.title, song.artist)
        val missing = CatalogueQuery("Missing", "Unlisted Artist")
        val pending = CatalogueQuery(other.title, other.artist)
        val result = AssistantCatalogue.pulseRecommendations(listOf(matched, missing, pending),
            "US", "en", searchBudgetMs = 20L) { query, _, _ ->
            when (query) {
                "${song.title} ${song.artist}" -> listOf(song)
                "${other.title} ${other.artist}" -> { delay(100L); listOf(other) }
                else -> emptyList()
            }
        }
        assertEquals(listOf(song), result.tracks)
        assertEquals(setOf(matched, missing), result.completed)
    }

    @Test fun aRecordingWithARecentlyHeardCatalogueAliasIsNotAnOlderFavorite() {
        val alias = song.copy(id = "yt_cdefghijklm", album = "Another Release")
        val taste = PulseTaste(PulseDiscoveryHistory(listOf(row(song, 3), row(alias, 1)),
            mapOf(song.id to "2026-08-01", alias.id to today.toString()), listOf(song), emptyList()), today)
        assertEquals(0, taste.olderCount)
        assertFalse(taste.accepts(song, PulseMode.REDISCOVER))
    }

    @Test fun invalidResponseTextIsRejectedAndCacheExpiresByScope() {
        val response = JSONObject().put("headline", "Your acoustic rotation").put("summary", "You kept returning to folk recordings.")
            .put("identity", "Folk is prominent.").put("evolution", "A quieter sound.")
        assertNull(decodePulseInsight(response, hasEvolution = false, hasIdentity = true)!!.evolution)
        assertNull(decodePulseInsight(response.put("summary", "See https://untrusted.example"), true, true))
        val rows = JSONArray().put(JSONObject().put("song_name", "Night").put("artist_name", "Artist").put("why", "<script>"))
            .put(JSONObject().put("song_name", "Day").put("artist_name", "Artist").put("why", "A viral hit"))
        assertTrue(decodePulseCandidates(JSONObject().put("recordings", rows)).isEmpty())
        var elapsed = 0L
        val cache = PulseCache<String>(2, 100L) { elapsed }
        cache.put("key1-period1", "cached")
        assertNull(cache.get("key2-period1"))
        assertEquals("cached", cache.get("key1-period1"))
        elapsed = 100
        assertNull(cache.get("key1-period1"))
    }

    @Test fun disconnectedAiReturnsWithoutNetworkOrHistoryRequests() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ConnectionStore(context)
        val empty = PulseRows(now, emptyList(), emptyList(), emptyList())
        val facts = pulseFacts(PulseHistory(ListeningPeriod.WEEKLY, empty, empty, empty, emptySet()))
        assertEquals(PulseResult.Unavailable, AiPulse.insight(store, facts, "en", refresh = false))
    }
    @Test fun replayArtworkReplacementSurvivesReopeningAndPreservesArchivedData() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = kotlin.io.path.createTempDirectory(context.cacheDir.toPath(), "repaired-replay-").toFile()
        val expired = "https://example.invalid/expired.jpg"
        val replacement = "https://example.invalid/fresh.jpg"
        val valid = "https://example.invalid/keep.jpg"
        val snapshot = com.example.replayFixture(expired).let { archived ->
            archived.copy(
                collageArtworkUrls = listOf(expired, valid, valid),
                topSongs = listOf(archived.topSongs[0], archived.topSongs[1].copy(coverUrl = valid)),
                topAlbums = listOf(PulseReplayAlbum("Album 1", "Artist 1", expired, 600_000, "track1")),
                peakDay = PulseReplayPeakDay("2026-11-03", 3, "November", 200_000, "Track 1", expired, "track1", "Artist 1")
            )
        }
        try {
            PulseReplayArchive.getOrCreate(directory, snapshot.month) { snapshot }
            val track = com.example.ui.screens.replayTrack(snapshot.topSongs.first())
            PulseReplayArchive.updateArtworkOnly(directory, snapshot.month) {
                PulseReplayStore.applyResolvedArtwork(it, track, null, expired, replacement)
            }
            val expected = snapshot.copy(
                collageArtworkUrls = listOf(replacement, valid, valid),
                topSongs = listOf(snapshot.topSongs[0].copy(coverUrl = replacement), snapshot.topSongs[1]),
                topAlbums = listOf(snapshot.topAlbums.single().copy(coverUrl = replacement)),
                peakDay = snapshot.peakDay?.copy(topTrackCoverUrl = replacement)
            )
            assertEquals(expected, PulseReplayArchive.getOrCreate(directory, snapshot.month) { error("Archive must exist") })
            val stale = PulseReplayArchive.updateArtworkOnly(directory, snapshot.month) {
                PulseReplayStore.applyResolvedArtwork(it, track, null, expired, "https://example.invalid/older.jpg")
            }
            assertEquals(expected, stale)
        } finally { directory.deleteRecursively() }
    }

    @Test fun replayPeakDayRepairNeedsARecordingIdOrVerifiedArtistCredit() {
        val date = "2026-11-03"
        val conflicting = row(other.copy(title = song.title), 8).copy(bucket = date, coverUrl = "other-cover")
        val matching = row(song, 2).copy(bucket = date, coverUrl = "song-cover")
        val raw = PulseReplayRaw(emptyList(), emptyList(), listOf(conflicting, matching), emptyList(), emptyMap())
        val day = PulseReplayPeakDay(date, 3, "November", 600_000, song.title, "", "")
        val snapshot = com.example.replayFixture().copy(peakDay = day)
        assertEquals(day, PulseReplayStore.recoverMissingArtwork(snapshot, raw).peakDay)
        val verified = day.copy(topTrackArtist = song.artist)
        val recovered = PulseReplayStore.recoverMissingArtwork(snapshot.copy(peakDay = verified), raw).peakDay
        assertEquals(verified.copy(topTrackId = song.id, topTrackCoverUrl = "song-cover"), recovered)
        val known = day.copy(topTrackId = song.id)
        assertEquals(recovered, PulseReplayStore.recoverMissingArtwork(snapshot.copy(peakDay = known), raw).peakDay)
    }

}
