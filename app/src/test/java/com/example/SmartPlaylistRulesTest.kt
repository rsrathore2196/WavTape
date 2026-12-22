package com.example

import android.app.Application
import com.example.data.local.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SmartPlaylistRulesTest {
    private fun track(id: String, artist: String, likes: Boolean, plays: Long, downloaded: Boolean = false) =
        SmartCandidate(TrackEntity(id, id, artist, "Album", 120_000, "", "", isLiked = likes,
            lastPlayedAt = 1000, addedAt = 3000), plays, downloaded, false)

    @Test fun conditionsRoundTripAndLimitUsesStableOrdering() {
        val rules = SmartRules(listOf(SmartCondition(SmartField.ARTIST, SmartOperator.CONTAINS, "Aria"),
            SmartCondition(SmartField.LIKED, SmartOperator.IS, "true")), sort = SmartSort.MOST_PLAYED, limit = 2)
        val decoded = requireNotNull(SmartRules.decode(rules.encode()))
        assertEquals(rules, decoded)
        val matcher = SmartRuleMatcher(decoded, 4_000L)
        listOf(track("low", "Aria", true, 2), track("b", "Aria", true, 4), track("a", "Aria", true, 4),
            track("other", "Another", true, 99), track("unliked", "Aria", false, 99)).forEach(matcher::consider)
        assertEquals(listOf("a", "b"), matcher.tracks().map { it.id })
    }

    @Test fun anyRuleMatchesDownloadOrLikedAndInvalidRulesAreRejected() {
        val rules = SmartRules(listOf(SmartCondition(SmartField.DOWNLOADED, SmartOperator.IS, "true"),
            SmartCondition(SmartField.LIKED, SmartOperator.IS, "true")), any = true)
        val matcher = SmartRuleMatcher(rules, 8_000)
        listOf(track("downloaded", "A", false, 0, true), track("liked", "B", true, 0), track("unmatched", "A", false, 0))
            .forEach(matcher::consider)
        assertEquals(listOf("downloaded", "liked"), matcher.tracks().map { it.id })
        assertNull(SmartRules.decode(rules.copy(limit = 0).encode()))
    }

    @Test fun deduplicatesVerifiedSameRecordingsWithoutFoldingLiveOrRemasteredVersions() {
        val rules = SmartRules(listOf(SmartCondition(SmartField.LIKED, SmartOperator.IS, "true")), limit = 4)
        val matcher = SmartRuleMatcher(rules, 10_000L)
        fun catalog(id: String, title: String, album: String) =
            SmartCandidate(TrackEntity(id, title, "Aria", album, 175_000, "", "", isLiked = true,
                isrc = "USABC2300042"), 0, false, false)
        matcher.consider(catalog("yt_b", "Night Sky", "Stars"))
        matcher.consider(catalog("online_a", "Night Sky", "Stars"))
        matcher.consider(catalog("yt_remaster", "Night Sky", "Stars (2024 Remaster)"))
        matcher.consider(catalog("yt_live", "Night Sky (Live)", "Stars"))
        assertEquals(setOf("online_a", "yt_remaster", "yt_live"), matcher.tracks().map { it.id }.toSet())
    }

    @Test fun onlyExtractedAudioPropertiesCanQualifyAsHiRes() {
        assertEquals(SmartAudioEvidence.None, SmartAudioEvidence.observed("audio/mp4a-latm", 192_000, 32))
        assertEquals(SmartAudioEvidence(false, false), SmartAudioEvidence.observed("FLAC", 192_000, 24))
        assertEquals(SmartAudioEvidence(true, false), SmartAudioEvidence.observed("audio/flac", 96_000, 0))
        assertEquals(SmartAudioEvidence(true, true), SmartAudioEvidence.observed("audio/flac", 96_000, 24))
    }
    @get:org.junit.Rule val temporary = org.junit.rules.TemporaryFolder()

    @Test fun persistentEvidenceRequiresTheSameRepresentationAndExpires() {
        val directory = temporary.newFolder()
        var now = 1_000_000L
        val facts = VerifiedSmartFormat("audio/flac", 96_000, 24, now)
        SmartEvidenceCache(directory) { now }.put("track:representation-v1", facts)
        val restored = SmartEvidenceCache(directory) { now }
        assertEquals(SmartAudioEvidence(true, true), restored.get("track:representation-v1"))
        assertNull(restored.get("track:representation-v2"))
        now += 7 * 86_400_000L
        assertNull(restored.get("track:representation-v1"))
    }

    @Test fun decodesLegacyJsonRulesWithoutNewFields() {
        val legacyJson = """
            {"any":false,"sort":"MOST_PLAYED","limit":25,
             "conditions":[{"field":"ARTIST","operator":"CONTAINS","value":"Aria"}]}
        """.trimIndent()
        val decoded = requireNotNull(SmartRules.decode(legacyJson))
        assertEquals(SmartSort.MOST_PLAYED, decoded.sort)
        assertEquals(25, decoded.limit)
        assertTrue(decoded.groups.isEmpty())
        assertEquals(0L, decoded.shuffleSeed)
        assertFalse(decoded.avoidRepeats)
        assertEquals(1, decoded.conditions.size)
    }

    @Test fun supportsNewTextAndHistoryOperators() {
        val dayMs = 86_400_000L
        val now = 100L * dayMs
        val recentPlayed = SmartCandidate(
            TrackEntity("recent", "Morning Rain", "Aria", "Sky", 180_000, "", "", genre = "Ambient",
                lastPlayedAt = now - 5L * dayMs, addedAt = now - 20L * dayMs),
            plays = 3, downloaded = false, verified = false, skips = 0, lastSkippedAt = 0L
        )
        val oldPlayed = SmartCandidate(
            TrackEntity("old", "Midnight Echo", "Aria", "", 180_000, "", "", genre = "",
                lastPlayedAt = now - 90L * dayMs, addedAt = now - 120L * dayMs),
            plays = 2, downloaded = false, verified = false, skips = 2, lastSkippedAt = now - 2L * dayMs
        )
        val neverPlayed = SmartCandidate(
            TrackEntity("never", "Silent Dawn", "Luna", "Quiet", 180_000, "", "", genre = "Ambient",
                lastPlayedAt = 0L, addedAt = now - 10L * dayMs),
            plays = 0, downloaded = false, verified = false, skips = 0, lastSkippedAt = 0L
        )
        val candidates = listOf(recentPlayed, oldPlayed, neverPlayed)

        fun run(rules: SmartRules): List<String> = SmartRuleMatcher(rules, now).also { m ->
            candidates.forEach(m::consider)
        }.tracks().map { it.id }

        assertEquals(
            listOf("old", "recent"),
            run(SmartRules(listOf(SmartCondition(SmartField.TITLE, SmartOperator.NOT_CONTAINS, "Silent"))))
        )
        assertEquals(
            listOf("old"),
            run(SmartRules(listOf(SmartCondition(SmartField.ALBUM, SmartOperator.IS_EMPTY, ""))))
        )
        assertEquals(
            listOf("recent", "never"),
            run(SmartRules(listOf(SmartCondition(SmartField.GENRE, SmartOperator.IS_NOT_EMPTY, ""))))
        )
        assertEquals(
            listOf("never"),
            run(SmartRules(listOf(SmartCondition(SmartField.LAST_PLAYED, SmartOperator.NEVER_PLAYED, ""))))
        )
        assertEquals(
            listOf("recent"),
            run(SmartRules(listOf(SmartCondition(SmartField.LAST_PLAYED, SmartOperator.WITHIN_LAST_DAYS, "30"))))
        )
        assertEquals(
            listOf("old", "never"),
            run(SmartRules(listOf(SmartCondition(SmartField.LAST_PLAYED, SmartOperator.NOT_WITHIN_LAST_DAYS, "30"))))
        )
        assertEquals(
            listOf("old"),
            run(SmartRules(listOf(SmartCondition(SmartField.SKIP_COUNT, SmartOperator.AT_LEAST, "1"))))
        )
        assertEquals(
            listOf("old"),
            run(SmartRules(listOf(SmartCondition(SmartField.LAST_SKIPPED, SmartOperator.WITHIN_LAST_DAYS, "7"))))
        )
    }

    @Test fun supportsPlaylistMembershipAndNestedConditionGroups() {
        val rules = SmartRules(
            conditions = listOf(SmartCondition(SmartField.PLAYLIST, SmartOperator.IN_PLAYLIST, "10")),
            any = false,
            groups = listOf(
                SmartConditionGroup(
                    conditions = listOf(
                        SmartCondition(SmartField.LIKED, SmartOperator.IS, "true"),
                        SmartCondition(SmartField.DOWNLOADED, SmartOperator.IS, "true")
                    ),
                    any = true
                ),
                SmartConditionGroup(
                    conditions = listOf(SmartCondition(SmartField.PLAYLIST, SmartOperator.NOT_IN_PLAYLIST, "20")),
                    any = false
                )
            ),
            sort = SmartSort.TITLE
        )
        val roundTripped = requireNotNull(SmartRules.decode(rules.encode()))
        assertEquals(rules, roundTripped)

        val matcher = SmartRuleMatcher(roundTripped, 50_000L)
        listOf(
            SmartCandidate(TrackEntity("match_liked", "A", "X", "", 100_000, "", "", isLiked = true), 0, false, false, playlistIds = setOf(10L)),
            SmartCandidate(TrackEntity("match_dl", "B", "X", "", 100_000, "", "", isLiked = false), 0, true, false, playlistIds = setOf(10L)),
            SmartCandidate(TrackEntity("excluded_pl", "C", "X", "", 100_000, "", "", isLiked = true), 0, true, false, playlistIds = setOf(10L, 20L)),
            SmartCandidate(TrackEntity("not_in_10", "D", "X", "", 100_000, "", "", isLiked = true), 0, true, false, playlistIds = setOf(30L)),
            SmartCandidate(TrackEntity("neither_flag", "E", "X", "", 100_000, "", "", isLiked = false), 0, false, false, playlistIds = setOf(10L))
        ).forEach(matcher::consider)

        assertEquals(listOf("match_liked", "match_dl"), matcher.tracks().map { it.id })
        assertTrue(roundTripped.describe(mapOf(10L to "Chill", 20L to "Sleep")).contains("Chill"))
    }

    @Test fun unplayedPresetIncludesEligibleLocalTracksAndExcludesPlayedOnes() {
        val rules = SmartPreset.UNPLAYED.rules
        val matcher = SmartRuleMatcher(rules, 100_000L)
        val localUnplayed = SmartCandidate(
            TrackEntity("local-audio-1", "Local Song", "Local Artist", "Disk", 180_000, "", "", source = "LOCAL", addedAt = 5_000),
            plays = 0, downloaded = false, verified = false
        )
        val onlineUnplayed = SmartCandidate(
            TrackEntity("online_1", "Online Song", "Artist", "Album", 180_000, "", "", addedAt = 4_000),
            plays = 0, downloaded = false, verified = false
        )
        val localPlayed = SmartCandidate(
            TrackEntity("local-audio-2", "Local Played", "Local Artist", "Disk", 180_000, "", "", source = "LOCAL", lastPlayedAt = 90_000, addedAt = 6_000),
            plays = 3, downloaded = false, verified = false
        )
        listOf(localUnplayed, onlineUnplayed, localPlayed).forEach(matcher::consider)
        assertEquals(listOf("local-audio-1", "online_1"), matcher.tracks().map { it.id })
    }

    @Test fun newSortingModesAndStableRandomSeedWorkAsExpected() {
        val now = 200L * 86_400_000L
        val items = listOf(
            SmartCandidate(TrackEntity("a", "A", "Art", "", 100_000, "", "", lastPlayedAt = now - 40L * 86_400_000L), plays = 1, downloaded = false, verified = false, skips = 1, lastSkippedAt = now - 5L * 86_400_000L),
            SmartCandidate(TrackEntity("b", "B", "Art", "", 100_000, "", "", lastPlayedAt = now - 2L * 86_400_000L), plays = 10, downloaded = false, verified = false, skips = 4, lastSkippedAt = now - 1L * 86_400_000L),
            SmartCandidate(TrackEntity("c", "C", "Art", "", 100_000, "", "", lastPlayedAt = 0L), plays = 0, downloaded = false, verified = false, skips = 0, lastSkippedAt = 0L),
            SmartCandidate(TrackEntity("d", "D", "Art", "", 100_000, "", "", lastPlayedAt = now - 10L * 86_400_000L), plays = 2, downloaded = false, verified = false, skips = 0, lastSkippedAt = 0L),
            SmartCandidate(TrackEntity("e", "E", "Art", "", 100_000, "", "", lastPlayedAt = now - 15L * 86_400_000L), plays = 3, downloaded = false, verified = false, skips = 0, lastSkippedAt = 0L),
            SmartCandidate(TrackEntity("f", "F", "Art", "", 100_000, "", "", lastPlayedAt = now - 20L * 86_400_000L), plays = 4, downloaded = false, verified = false, skips = 0, lastSkippedAt = 0L)
        )
        fun sortWith(sort: SmartSort, seed: Long = 0L): List<String> =
            SmartRuleMatcher(SmartRules(listOf(SmartCondition(SmartField.ARTIST, SmartOperator.CONTAINS, "Art")), sort = sort, shuffleSeed = seed), now)
                .also { m -> items.forEach(m::consider) }
                .tracks().map { it.id }

        assertEquals("c", sortWith(SmartSort.LEAST_PLAYED).first())
        assertEquals(listOf("b", "a"), sortWith(SmartSort.RECENTLY_SKIPPED).take(2))
        // Heard tracks ordered oldest first; never-played ("c") placed after heard tracks
        assertEquals(listOf("a", "f", "e", "d", "b", "c"), sortWith(SmartSort.LEAST_RECENTLY_PLAYED))

        val r1 = sortWith(SmartSort.RANDOM, seed = 42L)
        val r2 = sortWith(SmartSort.RANDOM, seed = 42L)
        val r3 = sortWith(SmartSort.RANDOM, seed = 999L)
        assertEquals(r1, r2)
        assertNotEquals(r1, r3)
    }

    @Test fun avoidRepeatsSpreadsArtistsAndDeprioritizesRecentlyHeardTracks() {
        val now = 10L * 86_400_000L
        val rules = SmartRules(
            conditions = listOf(SmartCondition(SmartField.LIKED, SmartOperator.IS, "true")),
            sort = SmartSort.TITLE,
            avoidRepeats = true
        )
        val matcher = SmartRuleMatcher(rules, now)
        listOf(
            SmartCandidate(TrackEntity("a1", "Alpha", "SameArtist", "", 100_000, "", "", isLiked = true, lastPlayedAt = now - 1_000L), 5, false, false),
            SmartCandidate(TrackEntity("a2", "Beta", "SameArtist", "", 100_000, "", "", isLiked = true, lastPlayedAt = 0L), 2, false, false),
            SmartCandidate(TrackEntity("b1", "Gamma", "OtherArtist", "", 100_000, "", "", isLiked = true, lastPlayedAt = 0L), 2, false, false)
        ).forEach(matcher::consider)

        val ordered = matcher.tracks().map { it.id }
        // Recently heard track ("a1") should move behind fresher tracks, and SameArtist shouldn't dominate first two slots
        assertEquals("a1", ordered.last())
        assertEquals(setOf("a2", "b1"), ordered.take(2).toSet())
    }

    @Test fun audioQualityFilteringAndCheapPrefilterRespectVerifiedMetadata() {
        assertEquals("FLAC", normalizeSmartCodec("audio/flac"))
        assertEquals("ALAC", normalizeSmartCodec("audio/alac"))
        assertEquals("AAC", normalizeSmartCodec("audio/mp4a-latm"))
        assertEquals("OPUS", normalizeSmartCodec("opus"))

        val rules = SmartRules(
            conditions = listOf(
                SmartCondition(SmartField.ARTIST, SmartOperator.CONTAINS, "Aria"),
                SmartCondition(SmartField.CODEC, SmartOperator.IS, "FLAC"),
                SmartCondition(SmartField.SAMPLE_RATE, SmartOperator.AT_LEAST, "96000"),
                SmartCondition(SmartField.BIT_DEPTH, SmartOperator.AT_LEAST, "24"),
                SmartCondition(SmartField.BITRATE, SmartOperator.AT_LEAST, "1000")
            ),
            sort = SmartSort.TITLE
        )
        val matcher = SmartRuleMatcher(rules, 10_000L)

        val wrongArtist = SmartCandidate(TrackEntity("1", "Wrong", "Other", "", 100_000, "", ""), 0, true, false)
        val rightArtistNoAudio = SmartCandidate(TrackEntity("2", "Right", "Aria", "", 100_000, "", ""), 0, true, false)
        val verifiedHiRes = SmartCandidate(
            TrackEntity("3", "Master", "Aria", "", 100_000, "", ""), 0, true,
            verified = true, hiRes = true, codec = "audio/flac", sampleRate = 96_000, bitDepth = 24, bitrateKbps = 2400
        )
        val lossySpoofed = SmartCandidate(
            TrackEntity("4", "Lossy", "Aria", "", 100_000, "", ""), 0, true,
            verified = false, hiRes = false, codec = "audio/mp4a-latm", sampleRate = 96_000, bitDepth = 24, bitrateKbps = 320
        )

        assertFalse(matcher.mayMatchWithoutAudio(wrongArtist))
        assertTrue(matcher.mayMatchWithoutAudio(rightArtistNoAudio))

        listOf(wrongArtist, rightArtistNoAudio, verifiedHiRes, lossySpoofed).forEach(matcher::consider)
        assertEquals(listOf("3"), matcher.tracks().map { it.id })
        assertEquals(1, matcher.totalMatches())
    }

    @Test fun contextualRuleBuildersCreateValidFocusedRules() {
        val artistRules = SmartRules.forArtist("Arijit Singh")
        val albumRules = SmartRules.forAlbum("Random Access Memories", "Daft Punk")
        val genreRules = SmartRules.forGenre("Synthwave")
        assertTrue(artistRules.valid())
        assertTrue(albumRules.valid())
        assertTrue(genreRules.valid())
        assertTrue(artistRules.describe().contains("Arijit Singh"))
        assertTrue(albumRules.describe().contains("Random Access Memories"))
        assertTrue(genreRules.describe().contains("Synthwave"))
    }

    @Test fun roomPreviewRefreshAndLocalHistoryKeepOnlineRecapIsolated() = kotlinx.coroutines.runBlocking {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<Application>()
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.READ_MEDIA_AUDIO)
        val volume = if (android.os.Build.VERSION.SDK_INT >= 29) {
            android.provider.MediaStore.getExternalVolumeNames(app).sorted().ifEmpty { listOf("external") }.first()
        } else "external"
        val scope = "media:$volume"
        val db = androidx.room.Room.inMemoryDatabaseBuilder(app, MusicDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val now = System.currentTimeMillis()
            val localEntries = listOf(
                LocalAudioEntry(
                    id = "local-audio-1", uri = "content://media/external/audio/1", fileName = "unplayed.flac",
                    folder = "/Music", size = 10_000_000L, modified = now - 5_000, generation = 1L, seen = now,
                    available = true, title = "Local Unplayed", artist = "Indie", album = "USB",
                    albumArtist = "Indie", genre = "Indie", year = 2024, trackNumber = 1, discNumber = 1,
                    durationMs = 180_000L, artwork = "", codec = "audio/flac", sampleRate = 96_000,
                    channels = 2, bitDepth = 24, bitrate = 2400, lossless = true, scope = scope,
                    added = now - 5_000
                ),
                LocalAudioEntry(
                    id = "local-audio-2", uri = "content://media/external/audio/2", fileName = "played.mp3",
                    folder = "/Music", size = 5_000_000L, modified = now - 6_000, generation = 1L, seen = now,
                    available = true, title = "Local Played", artist = "Indie", album = "USB",
                    albumArtist = "Indie", genre = "Indie", year = 2024, trackNumber = 2, discNumber = 1,
                    durationMs = 180_000L, artwork = "", codec = "audio/mpeg", sampleRate = 44_100,
                    channels = 2, bitDepth = 16, bitrate = 320, lossless = false, scope = scope,
                    added = now - 6_000
                )
            )
            db.localAudioDao().save(localEntries)
            db.localAudioDao().saveLocations(localEntries.map {
                LocalAudioLocation(it.uri, it.id, scope, 1L, LocalFileState.READY.code, now)
            })
            db.musicDao().insertOrUpdateTrack(TrackEntity("local-audio-1", "Local Unplayed", "Indie", "USB", 180_000, "", "", source = "LOCAL", addedAt = now - 5_000))
            db.musicDao().insertOrUpdateTrack(TrackEntity("local-audio-2", "Local Played", "Indie", "USB", 180_000, "", "", source = "LOCAL", lastPlayedAt = now - 1_000, addedAt = now - 6_000))
            db.musicDao().insertOrUpdateTrack(TrackEntity("online_1", "Online Played", "Pop", "Album", 180_000, "", "", source = "YOUTUBE", lastPlayedAt = now - 2_000, addedAt = now - 7_000))

            val bucket = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US).format(java.util.Date(now))
            db.listeningStatsDao().put(
                ListeningTotal("device", bucket, "song", "local-audio-2", "local-audio-2", "Local Played", "Indie", "", "", 180_000L, "", 180_000L, 3L)
            )
            db.listeningStatsDao().put(
                ListeningTotal("device", bucket, "song", "online_1", "online_1", "Online Played", "Pop", "", "", 180_000L, "", 180_000L, 2L)
            )

            // Home/Recap online-only queries must exclude local tracks
            val onlineRecent = db.musicDao().getRecentlyPlayedTracks().first()
            assertEquals(listOf("online_1"), onlineRecent.map { it.id })
            val onlineRecapTotals = db.listeningStatsDao().all()
            assertEquals(listOf("online_1"), onlineRecapTotals.map { it.trackId })

            // Smart playlist counts must include both local and online tracks
            val counts = db.smartPlaylistDao().counts().associate { it.trackId to it.plays }
            assertEquals(3L, counts["local-audio-2"])
            assertEquals(2L, counts["online_1"])

            val store = SmartPlaylistStore(app, db, LocalMusicCatalog(app, db))
            val unplayedPreview = store.preview(SmartPreset.UNPLAYED.rules, sampleLimit = 5)
            assertEquals(1, unplayedPreview.matchedCount)
            assertEquals(listOf("local-audio-1"), unplayedPreview.samples.map { it.id })

            val mostPlayedId = db.musicDao().insertPlaylist(PlaylistEntity(title = "Most Played All"))
            db.smartPlaylistDao().save(SmartPlaylistEntity(mostPlayedId, SmartPreset.MOST_PLAYED.rules.encode()))
            store.refreshPlaylist(mostPlayedId)
            assertNotNull(store.status.value.lastRefreshedAt[mostPlayedId])
            assertNull(store.status.value.errors[mostPlayedId])
            val mostPlayedTracks = db.musicDao().getPlaylistWithTracks(mostPlayedId).first()?.tracks.orEmpty()
            assertEquals(listOf("local-audio-2", "online_1"), mostPlayedTracks.map { it.id })

            // Reshuffle on a RANDOM playlist rotates seed and updates refresh timestamp
            val randomRules = SmartRules(
                listOf(SmartCondition(SmartField.PLAYS, SmartOperator.AT_LEAST, "0")),
                sort = SmartSort.RANDOM,
                shuffleSeed = 123L
            )
            val randomId = db.musicDao().insertPlaylist(PlaylistEntity(title = "Random Mix"))
            db.smartPlaylistDao().save(SmartPlaylistEntity(randomId, randomRules.encode()))
            store.refreshPlaylist(randomId, reshuffle = true)
            val updatedRules = SmartRules.decode(requireNotNull(db.smartPlaylistDao().rule(randomId)))
            assertNotNull(updatedRules)
            assertNotEquals(123L, updatedRules!!.shuffleSeed)
            assertNotNull(store.status.value.lastRefreshedAt[randomId])
        } finally {
            db.close()
        }
    }
}

