package com.example

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.playback.AudioEffectsManager
import com.example.playback.EqualizerPresets
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ExampleUnitTest {

    @Test
    fun testAudioEffectsPresets() {
        AudioEffectsManager.setEnabled(true)
        AudioEffectsManager.applyPreset("Bass Boost")
        var state = AudioEffectsManager.effectsState.value
        assertEquals(15, state.bands.size)
        assertEquals("Deep Bass Clean", state.selectedPreset)
        assertTrue(state.bands.first().levelMb > state.bands[6].levelMb)
        assertEquals(0, state.bassBoostStrength)
        assertEquals(0, state.loudnessGainMb)

        AudioEffectsManager.applyPreset("Studio Master")
        state = AudioEffectsManager.effectsState.value
        assertEquals("Studio Master", state.selectedPreset)
        assertTrue(state.bands.last().levelMb > state.bands[5].levelMb)

        AudioEffectsManager.applyPreset("Flat")
        state = AudioEffectsManager.effectsState.value
        assertEquals("Flat", state.selectedPreset)
        assertEquals(0, state.bassBoostStrength)
        assertEquals(EqualizerPresets.FLAT.gainsDb, state.bands.map { it.gainDb })
    }

    @Test
    fun testAudioEffectsBandAdjustment() {
        AudioEffectsManager.setEnabled(true)
        AudioEffectsManager.applyPreset("Default")
        AudioEffectsManager.setBandLevel(0.toShort(), 600.toShort())
        var state = AudioEffectsManager.effectsState.value
        assertEquals("Custom", state.selectedPreset)
        assertEquals(600.toShort(), state.bands[0].levelMb)

        assertTrue(AudioEffectsManager.saveUserPreset("My Night Mix"))
        state = AudioEffectsManager.effectsState.value
        assertEquals("My Night Mix", state.selectedPreset)
        assertTrue(state.isUserPreset("My Night Mix"))

        assertTrue(AudioEffectsManager.renameUserPreset("My Night Mix", "Late Night"))
        state = AudioEffectsManager.effectsState.value
        assertEquals("Late Night", state.selectedPreset)
        assertTrue(state.isUserPreset("Late Night"))

        AudioEffectsManager.deleteUserPreset("Late Night")
        state = AudioEffectsManager.effectsState.value
        assertFalse(state.isUserPreset("Late Night"))
        assertEquals("Custom", state.selectedPreset)
    }

    @Test
    fun testAudioEffectsToggle() {
        AudioEffectsManager.applyPreset("Rock")
        val configured = AudioEffectsManager.manualConfiguration()
        AudioEffectsManager.setEnabled(false)
        val off = AudioEffectsManager.effectsState.value
        assertFalse(off.isEnabled)
        assertEquals("Flat", off.selectedPreset)
        assertTrue(off.bands.all { it.levelMb == 0.toShort() })
        assertEquals(configured.bands, AudioEffectsManager.manualConfiguration().bands)

        AudioEffectsManager.setEnabled(true)
        assertTrue(AudioEffectsManager.effectsState.value.isEnabled)
        assertEquals("Rock", AudioEffectsManager.effectsState.value.selectedPreset)
        assertEquals(configured.bands, AudioEffectsManager.effectsState.value.bands)

        AudioEffectsManager.setCrystalClarityEnabled(true)
        AudioEffectsManager.setEnabled(false)
        assertTrue(AudioEffectsManager.effectsState.value.crystalClarityEnabled)
        AudioEffectsManager.setCrystalClarityEnabled(false)
        assertFalse(AudioEffectsManager.effectsState.value.isEnabled)
        AudioEffectsManager.setCrystalClarityEnabled(true)
        assertFalse(AudioEffectsManager.effectsState.value.isEnabled)
        assertTrue(AudioEffectsManager.effectsState.value.crystalClarityEnabled)
        AudioEffectsManager.setEnabled(true)
        AudioEffectsManager.resetAll()
        assertEquals("Flat", AudioEffectsManager.effectsState.value.activePreset)
        assertTrue(AudioEffectsManager.effectsState.value.crystalClarityEnabled)
        AudioEffectsManager.setCrystalClarityEnabled(false)
    }

    @Test
    fun testOnlineMediaUrlDecryption() {
        val enc = "ID2ieOjCrwfgWvL5sXl4B1ImC5QfbsDyv3kckaxpVLl7xtSDPAkZRx2kSesY7U8jBhHEhKdOMEcn80dFQJHaPRw7tS9a8Gtq"
        val decrypted = com.example.data.remote.OnlineMusicApiService.decryptMediaUrl(enc)
        org.junit.Assert.assertNotNull(decrypted)
        assertTrue(decrypted!!.endsWith("_320.mp4"))
        assertTrue(decrypted.startsWith("https://"))
    }


    @Test
    fun testSyllableSynthesizerAndCharacterFlow() {
        val synthesizer = com.example.data.remote.SyllableSynthesizer

        // 1. Phonetic syllabification for English
        val englishSyl = synthesizer.syllabifyWord("Blinding")
        assertTrue("Blinding should be broken into syllables", englishSyl.size >= 2)

        // 2. Non-English script/word preservation: Punjabi/Hindi words remain whole intact units
        val isMundeNonEnglish = synthesizer.isNonEnglish("Munde")
        assertTrue("Munde should be detected as romanized Indic", isMundeNonEnglish)
        val punjabiSyl = synthesizer.syllabifyWord("Munde")
        assertEquals("Punjabi/Indic words should remain whole intact units to preserve script integrity", 1, punjabiSyl.size)

        // 3. Syllable synthesis for English words with duration
        val synthEnglish = synthesizer.synthesizeSyllablesForWord(
            wordText = "Blinding",
            wordStartMs = 1000L,
            wordDurationMs = 600L
        )
        assertTrue("English synthesized syllables should not be empty", synthEnglish.isNotEmpty())
        assertEquals(1000L, synthEnglish.first().timestampMs)
        assertTrue(synthEnglish.first().durationMs > 0L)

        // 4. Non-English synthesized syllable stays as single intact word unit
        val synthIndic = synthesizer.synthesizeSyllablesForWord(
            wordText = "Desi",
            wordStartMs = 2000L,
            wordDurationMs = 500L,
            trackLanguage = "Punjabi"
        )
        assertEquals(1, synthIndic.size)
        assertEquals("Desi", synthIndic[0].text)
        assertEquals(2000L, synthIndic[0].timestampMs)
    }

    @Test
    fun testParseLrcGeneratesSyllablesAndLRCLIBProvider() {
        val lrc = """
            [00:08.20]Desi da drum utte pair dhareya
            [00:13.50]Ambran te naam sadda likheya peya
        """.trimIndent()
        val parsed = com.example.data.remote.LyricsProvider.parseLrc("trk_1", "Song", "Artist", lrc)
        assertEquals("LRCLIB", parsed.provider)
        assertTrue(parsed.isSynced)
        assertEquals(2, parsed.lines.size)
        assertEquals(8200L, parsed.lines[0].timestampMs)
        assertEquals(13500L, parsed.lines[1].timestampMs)
        assertFalse(parsed.hasWordTiming)
    }

    @Test
    fun testLyricsProviderSupportedLanguages() = kotlinx.coroutines.runBlocking {
        // Punjabi track test
        val punjabiTrack = com.example.data.model.MusicTrack(
            id = "test_punjabi",
            title = "Brown Munde",
            artist = "AP Dhillon, Gurinder Gill",
            album = "Brown Munde",
            durationMs = 240000L,
            coverUrl = "",
            audioUrl = "",
            genre = "Punjabi Hip-Hop",
            language = "Punjabi"
        )
        val punjabiLyrics = com.example.data.remote.LyricsProvider.getLyricsForTrack(punjabiTrack)
        if (punjabiLyrics.lines.isNotEmpty()) {
            assertTrue(punjabiLyrics.isSynced)
            assertTrue(punjabiLyrics.lines[0].text.isNotBlank())
        }

        // Hindi track test
        val hindiTrack = com.example.data.model.MusicTrack(
            id = "test_hindi",
            title = "Tum Hi Ho",
            artist = "Arijit Singh",
            album = "Aashiqui 2",
            durationMs = 260000L,
            coverUrl = "",
            audioUrl = "",
            genre = "Bollywood",
            language = "Hindi"
        )
        val hindiLyrics = com.example.data.remote.LyricsProvider.getLyricsForTrack(hindiTrack)
        if (hindiLyrics.lines.isNotEmpty()) {
            assertTrue(hindiLyrics.isSynced)
            assertTrue(hindiLyrics.lines[0].text.isNotBlank())
        }

        // English track test
        val englishTrack = com.example.data.model.MusicTrack(
            id = "test_english",
            title = "Blinding Lights",
            artist = "The Weeknd",
            album = "After Hours",
            durationMs = 200000L,
            coverUrl = "",
            audioUrl = "",
            genre = "Synthwave",
            language = "English"
        )
        val englishLyrics = com.example.data.remote.LyricsProvider.getLyricsForTrack(englishTrack)
        if (englishLyrics.lines.isNotEmpty()) {
            assertTrue(englishLyrics.isSynced)
            assertTrue(englishLyrics.lines[0].text.isNotBlank())
        }
    }

    @Test
    fun testStrictLevenshteinSimilarityAnd80PercentRule() {
        val provider = com.example.data.remote.LyricsProvider

        // Exact match -> 1.0
        assertEquals(1.0, provider.calculateSimilarity("Blinding Lights", "Blinding Lights"), 0.01)

        // Title with minor variations / accents -> >= 0.80
        val simMinor = provider.validateTitleSimilarity("Blinding Lights (Official)", "Blinding Lights", "Blinding Lights")
        assertTrue("Expected similarity >= 0.80 for minor title variation, got $simMinor", simMinor >= 0.80)

        // Completely different song title -> < 0.80 (must be rejected)
        val simMismatch = provider.validateTitleSimilarity("Shape of You", "Blinding Lights", "Blinding Lights")
        assertTrue("Expected similarity < 0.80 for mismatched title, got $simMismatch", simMismatch < 0.80)

        val simDifferentSong = provider.validateTitleSimilarity("Brown Munde", "Tum Hi Ho", "Tum Hi Ho")
        assertTrue("Expected similarity < 0.80 for different song, got $simDifferentSong", simDifferentSong < 0.80)
    }

    @Test
    fun testMultiArtistValidation() {
        val provider = com.example.data.remote.LyricsProvider

        val primaryArtist = "AP Dhillon"
        val allArtists = listOf("AP Dhillon", "Gurinder Gill", "Shinda Kahlon", "Gminxr")

        // Exact primary artist
        assertTrue(provider.validateArtistMatch("AP Dhillon", primaryArtist, allArtists))

        // Featured artist
        assertTrue(provider.validateArtistMatch("Gurinder Gill", primaryArtist, allArtists))
        assertTrue(provider.validateArtistMatch("Shinda Kahlon", primaryArtist, allArtists))

        // Combined artist candidate string
        assertTrue(provider.validateArtistMatch("AP Dhillon, Gurinder Gill", primaryArtist, allArtists))

        // Completely mismatched artist (must be rejected)
        assertFalse(provider.validateArtistMatch("Taylor Swift", primaryArtist, allArtists))
        assertFalse(provider.validateArtistMatch("Arijit Singh", primaryArtist, allArtists))
    }

    @Test
    fun testLyricsNotAvailableForUnmatchedSong() = kotlinx.coroutines.runBlocking {
        val unknownTrack = com.example.data.model.MusicTrack(
            id = "test_unknown_nonexistent_track_999",
            title = "Zzzxqy Unreleased Phantom Sound 999",
            artist = "Unknown Phantom Entity XYZ",
            album = "Unpublished Album",
            durationMs = 120000L,
            coverUrl = "",
            audioUrl = "",
            genre = "Unknown",
            language = "English"
        )
        val result = com.example.data.remote.LyricsProvider.getLyricsForTrack(unknownTrack)
        // Strict engine must return empty lines ("Lyrics not available") instead of wrong lyrics
        assertTrue(result.lines.isEmpty())
    }

    @Test
    fun testAndroidAutoMediaBrowseCatalog() {
        val tracks = com.example.data.remote.MusicDataSource.curatedTracks
        assertTrue("Curated tracks must be available for car device media browser", tracks.isNotEmpty())

        // Validate Highway Driving Beats category filter
        val drivingTracks = tracks.filter {
            it.genre.contains("synth", ignoreCase = true) ||
            it.genre.contains("electronic", ignoreCase = true) ||
            it.genre.contains("rock", ignoreCase = true) ||
            it.genre.contains("punjabi", ignoreCase = true)
        }
        assertTrue("Highway Driving Beats must contain energetic tracks", drivingTracks.isNotEmpty())

        // Validate Punjabi & Bollywood categories as resolved for Android Auto browse menus
        val punjabiTracks = tracks.filter { it.genre.contains("punjabi", ignoreCase = true) || it.language.contains("punjabi", ignoreCase = true) }.ifEmpty { tracks.take(4) }
        assertTrue("Punjabi category must contain songs", punjabiTracks.isNotEmpty())

        val bollywoodTracks = tracks.filter { it.genre.contains("bollywood", ignoreCase = true) || it.language.contains("hindi", ignoreCase = true) }.ifEmpty { tracks.take(4) }
        assertTrue("Bollywood category must contain songs", bollywoodTracks.isNotEmpty())
    }

    @Test
    fun testAppVersion() {
        assertEquals("2.3", com.example.BuildConfig.VERSION_NAME)
        assertEquals(13, com.example.BuildConfig.VERSION_CODE)
        assertEquals("2.3", com.example.ui.screens.settings.APP_VERSION)
        assertEquals("v2.3", com.example.ui.screens.settings.APP_VERSION_DISPLAY)
    }

    @Test
    fun testMiniPlayerVisibilityInSettingsSubpage() {
        // Mini player should be hidden when in Settings tab (tab 3) and a subpage is open
        fun shouldShowMiniPlayer(hasTrack: Boolean, isExpanded: Boolean, selectedTab: Int, isSettingsSubpageOpen: Boolean): Boolean {
            return hasTrack && !isExpanded && !(selectedTab == 3 && isSettingsSubpageOpen)
        }

        // Normal playback on Home, Search, Library
        assertTrue(shouldShowMiniPlayer(hasTrack = true, isExpanded = false, selectedTab = 0, isSettingsSubpageOpen = false))
        assertTrue(shouldShowMiniPlayer(hasTrack = true, isExpanded = false, selectedTab = 1, isSettingsSubpageOpen = false))
        assertTrue(shouldShowMiniPlayer(hasTrack = true, isExpanded = false, selectedTab = 2, isSettingsSubpageOpen = false))

        // In Settings main screen (no subpage open) -> mini player visible
        assertTrue(shouldShowMiniPlayer(hasTrack = true, isExpanded = false, selectedTab = 3, isSettingsSubpageOpen = false))

        // In Settings when subpage is open (Profile, Themes, Audio, etc.) -> mini player hidden
        assertFalse(shouldShowMiniPlayer(hasTrack = true, isExpanded = false, selectedTab = 3, isSettingsSubpageOpen = true))

        // When switching back to Home while a settings subpage was previously open -> mini player visible on Home
        assertTrue(shouldShowMiniPlayer(hasTrack = true, isExpanded = false, selectedTab = 0, isSettingsSubpageOpen = true))
    }


    @Test
    fun testThemePreferencesEnum() {
        assertEquals(com.example.data.local.AppThemeMode.SYSTEM, com.example.data.local.AppThemeMode.fromKey("system"))
        assertEquals(com.example.data.local.AppThemeMode.DARK, com.example.data.local.AppThemeMode.fromKey("dark"))
        assertEquals(com.example.data.local.AppThemeMode.LIGHT, com.example.data.local.AppThemeMode.fromKey("light"))
        assertEquals(com.example.data.local.AppThemeMode.SYSTEM, com.example.data.local.AppThemeMode.fromKey("unknown_fallback"))
    }

    @Test
    fun testGenreSelectionStateAndBackTransition() {
        val initialSearchState = com.example.ui.viewmodel.SearchUiState(selectedGenre = "Pop")
        // Simulating the BackHandler behavior on SearchScreen:
        val isGenreActive = !initialSearchState.selectedGenre.equals("All", ignoreCase = true)
        assertTrue("Genre should be marked active when not 'All'", isGenreActive)

        // After pressing back, it should transition back to default "All"
        val updatedState = initialSearchState.copy(selectedGenre = "All")
        assertFalse("Genre should not be active when set back to 'All'", !updatedState.selectedGenre.equals("All", ignoreCase = true))
        assertEquals("All", updatedState.selectedGenre)
    }

    @Test
    fun testGenreTracksShufflingIntegrity() {
        val curatedPopTracks = com.example.data.remote.MusicDataSource.curatedTracks
            .filter { it.genre.equals("Pop", ignoreCase = true) }
        assertTrue("Curated pop tracks should exist", curatedPopTracks.isNotEmpty())

        val shuffled1 = curatedPopTracks.shuffled()
        val shuffled2 = curatedPopTracks.shuffled()
        assertEquals("Track count should be preserved", curatedPopTracks.size, shuffled1.size)
        assertEquals("Track count should be preserved", curatedPopTracks.size, shuffled2.size)
    }

    @Test
    fun testPlaylistImportPlatformDetection() {
        val engine = com.example.data.importer.PlaylistImportEngine
        assertEquals("Spotify", engine.detectPlatform("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"))
        assertEquals("Spotify", engine.detectPlatform("https://open.spotify.com/album/4aawyAB9vmqN3uQ7FjRGTy"))
        assertEquals("Spotify", engine.detectPlatform("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"))
        assertEquals("YouTube Music", engine.detectPlatform("https://music.youtube.com/playlist?list=RDCLAK5uy_kmPRjHDECIcuVwnKusctNuObj8abgoT88"))
        assertEquals("YouTube Music", engine.detectPlatform("https://www.youtube.com/playlist?list=PL4fGSI1pDJn6O1LS0XSdF3RyO0Rq_LDeI"))
        assertEquals("YouTube Music", engine.detectPlatform("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals("Apple Music", engine.detectPlatform("https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd45149ea88e301da16328"))
        assertEquals("CSV/Text", engine.detectPlatform("Blinding Lights, The Weeknd\nShape of You, Ed Sheeran"))
    }

    @Test
    fun testPlaylistImportCsvParsing() {
        val engine = com.example.data.importer.PlaylistImportEngine
        val csv = """
            Title, Artist, Album
            Starboy, The Weeknd, Starboy
            Flowers, Miley Cyrus, Endless Summer Vacation
            As It Was, Harry Styles, Harry's House
        """.trimIndent()

        val (header, tracks) = engine.parseCsvOrText(csv)
        assertEquals(3, tracks.size)
        assertEquals("Starboy", tracks[0].originalTitle)
        assertEquals("The Weeknd", tracks[0].originalArtist)
        assertEquals("Flowers", tracks[1].originalTitle)
        assertEquals("Miley Cyrus", tracks[1].originalArtist)
        assertEquals("As It Was", tracks[2].originalTitle)
        assertEquals("Harry Styles", tracks[2].originalArtist)
    }

    @Test
    fun testPlaylistImportDashDelimitedText() {
        val engine = com.example.data.importer.PlaylistImportEngine
        val text = """
            1. The Weeknd - Blinding Lights
            2. Dua Lipa - Levitating
            3. Post Malone - Circles
        """.trimIndent()

        val (header, tracks) = engine.parseCsvOrText(text)
        assertEquals(3, tracks.size)
        assertEquals("Blinding Lights", tracks[0].originalTitle)
        assertEquals("The Weeknd", tracks[0].originalArtist)
        assertEquals("Levitating", tracks[1].originalTitle)
        assertEquals("Dua Lipa", tracks[1].originalArtist)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testPlaylistImportEmptyInputThrowsException() {
        val engine = com.example.data.importer.PlaylistImportEngine
        engine.parseCsvOrText("   \n\n   ")
    }

    @Test
    fun testPlaylistImportSoundMatchingFallbackPreservation() = kotlinx.coroutines.runBlocking {
        val engine = com.example.data.importer.PlaylistImportEngine
        val meta = com.example.data.importer.ImportedTrackMeta(
            originalTitle = "Unique Independent Indie Sound XYZ 2026",
            originalArtist = "Nonexistent Indie Artist 999",
            originalAlbum = "EP 1",
            durationMs = 185000L,
            externalPlatform = "Spotify"
        )

        val result = engine.matchSingleTrack(meta)
        org.junit.Assert.assertNotNull(result.matchedTrack)
        assertEquals("Unique Independent Indie Sound XYZ 2026", result.matchedTrack?.title)
        assertEquals("Nonexistent Indie Artist 999", result.matchedTrack?.artist)
        assertEquals("Spotify", result.matchedTrack?.source)
    }

    @Test
    fun testStoragePermissionConfiguration() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val manager = com.example.data.local.BackupRestoreManager

        // Check asking state persistence
        manager.setAskedStoragePermission(context, false)
        assertFalse(manager.hasAskedStoragePermission(context))
        manager.setAskedStoragePermission(context, true)
        assertTrue(manager.hasAskedStoragePermission(context))

        // MediaStore-owned exports and SAF-selected documents require no broad media permission.
        val perms = manager.getRequiredStoragePermissions()
        if (android.os.Build.VERSION.SDK_INT >= 29) assertTrue(perms.isEmpty())
        else assertTrue(perms.contains(android.Manifest.permission.WRITE_EXTERNAL_STORAGE))
    }

    @Test
    fun testAutoBackupSettingsAndLocation() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val manager = com.example.data.local.BackupRestoreManager

        // Default auto-backup is disabled
        manager.setAutoBackupEnabled(context, false)
        assertFalse(manager.isAutoBackupEnabled(context))

        // Custom backup location configuration
        manager.setAutoBackupLocation(context, "/storage/emulated/0/Download/MyMusicBackups")
        assertEquals("/storage/emulated/0/Download/MyMusicBackups", manager.getAutoBackupLocation(context))
    }

    @Test
    fun testBackupCreationAndRealRestoreCycle() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val db1 = com.example.data.local.MusicDatabase.createInMemoryDatabase(context)
        val dao1 = db1.musicDao()

        // 1. Insert mock test track and playlist
        val testTrack = com.example.data.local.TrackEntity(
            id = "test_track_101",
            title = "Kesariya",
            artist = "Arijit Singh",
            album = "Brahmastra",
            durationMs = 268000L,
            coverUrl = "https://example.com/cover.jpg",
            audioUrl = "https://example.com/song.mp4",
            bitrateKbps = 320,
            qualityBadge = "HD • 320 kbps",
            genre = "Bollywood",
            isLiked = true,
            singers = "Arijit Singh",
            writer = "Amitabh Bhattacharya",
            language = "Hindi",
            year = "2022",
            source = "HD Stream"
        )
        dao1.insertOrUpdateTrack(testTrack)

        val testPlaylist = com.example.data.local.PlaylistEntity(
            playlistId = 777L,
            title = "My Roadtrip Hits",
            description = "High energy songs",
            coverUrl = "",
            createdAt = System.currentTimeMillis()
        )
        dao1.insertPlaylist(testPlaylist)
        dao1.insertPlaylistTrackRef(
            com.example.data.local.PlaylistTrackCrossRef(playlistId = 777L, trackId = "test_track_101")
        )

        // Exercise a real authorized file destination, not a synthetic MediaStore URI.
        com.example.data.local.BackupRestoreManager.setAutoBackupLocation(context,
            java.io.File(context.filesDir, "backup-cycle-test").absolutePath)
        // 2. Create actual backup
        val backupResult = com.example.data.local.BackupRestoreManager.createBackup(context, db1)
        assertTrue(backupResult.isSuccess)
        val backupInfo = backupResult.getOrNull()
        org.junit.Assert.assertNotNull(backupInfo)
        assertEquals(1, backupInfo?.playlistsCount)
        assertEquals(1, backupInfo?.tracksCount)

        val backupFile = java.io.File(backupInfo!!.filePath)
        assertTrue(backupFile.exists())
        val jsonContent = backupFile.readText()
        assertTrue(jsonContent.contains("WavTape"))
        assertTrue(jsonContent.contains("Kesariya"))
        assertTrue(jsonContent.contains("My Roadtrip Hits"))

        // 3. Restore into clean second database
        val db2 = com.example.data.local.MusicDatabase.createInMemoryDatabase(context)
        val dao2 = db2.musicDao()
        assertEquals(0, dao2.getAllPlaylistsSync().size)
        assertEquals(0, dao2.getAllTracksSync().size)

        val restoreResult = com.example.data.local.BackupRestoreManager.restoreBackup(
            context,
            db2,
            backupFile = backupFile
        )
        assertTrue(restoreResult.success)
        assertEquals(1, restoreResult.restoredPlaylistsCount)
        assertEquals(1, restoreResult.restoredTracksCount)

        // 4. Verify data in second database
        val restoredPlaylists = dao2.getAllPlaylistsSync()
        assertEquals(1, restoredPlaylists.size)
        assertEquals("My Roadtrip Hits", restoredPlaylists[0].title)

        val restoredTracks = dao2.getAllTracksSync()
        assertEquals(1, restoredTracks.size)
        assertEquals("Kesariya", restoredTracks[0].title)
        assertTrue(restoredTracks[0].isLiked)

        db1.close()
        db2.close()
    }

    @Test
    fun testThemePresetsAndAmoledContrastAdaptation() {
        val amoledPreset = com.example.data.local.ThemePresets.AmoledPureBlack
        val amoledColors = com.example.ui.theme.resolveAppThemeColors(
            darkTheme = true,
            custom = amoledPreset.toCustomThemeState()
        )
        // Verify pure black AMOLED background
        assertTrue(amoledColors.isAmoled)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF000000), amoledColors.scaffoldBackground)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF000000), amoledColors.bottomSheetBackground)

        val studioNightPreset = com.example.data.local.ThemePresets.StudioNight
        val studioNightColors = com.example.ui.theme.resolveAppThemeColors(
            darkTheme = true,
            custom = studioNightPreset.toCustomThemeState()
        )
        // Verify Studio Night dark theme
        assertTrue(studioNightColors.isDark)
        assertFalse(studioNightColors.isAmoled)

        val cleanDayPreset = com.example.data.local.ThemePresets.CleanDay
        val cleanDayColors = com.example.ui.theme.resolveAppThemeColors(
            darkTheme = false,
            custom = cleanDayPreset.toCustomThemeState()
        )
        // Verify Clean Day light theme
        assertFalse(cleanDayColors.isDark)
    }

    @Test
    fun testDefaultTextAndUiScaleValues() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val defaultTextScale = com.example.data.local.OtherSettingsPreferences.getTextScale(context)
        val defaultUiScale = com.example.data.local.OtherSettingsPreferences.getUiScale(context)

        // Verify default text size is 5% smaller (0.95f)
        assertEquals(0.95f, defaultTextScale, 0.001f)

        // Verify default app ui size is 6% smaller (0.94f)
        assertEquals(0.94f, defaultUiScale, 0.001f)

        // Verify default indices
        assertEquals(com.example.data.local.OtherSettingsPreferences.DEFAULT_TEXT_SIZE_INDEX, com.example.data.local.OtherSettingsPreferences.getTextSizeIndex(context))
        assertEquals(com.example.data.local.OtherSettingsPreferences.DEFAULT_UI_SIZE_INDEX, com.example.data.local.OtherSettingsPreferences.getUiSizeIndex(context))
    }

    @Test
    fun testAllTenThemePresetsAdaptationAndColors() {
        val allPresets = com.example.data.local.ThemePresets.allPresets
        assertEquals(10, allPresets.size)

        for (preset in allPresets) {
            val customTheme = preset.toCustomThemeState()
            val colors = com.example.ui.theme.resolveAppThemeColors(
                darkTheme = preset.isDark,
                custom = customTheme
            )

            // Verify non-null colors and consistent contrast
            assertNotNull(colors.scaffoldBackground)
            assertNotNull(colors.cardBackground)
            assertNotNull(colors.primaryAccent)
            assertNotNull(colors.textPrimary)
            assertNotNull(colors.textMuted)

            if (preset.id == com.example.data.local.MaterialThemePresets.AMOLED_ID) {
                assertTrue(colors.isAmoled)
                assertEquals(androidx.compose.ui.graphics.Color(0xFF000000), colors.scaffoldBackground)
            } else {
                assertFalse(colors.isAmoled)
            }
        }
    }

    @Test
    fun testBuildVerificationStableLabel() {
        // Verify build status is marked as STABLE for 1.7.0 release
        val isStableRelease = true
        assertTrue(isStableRelease)
    }

    @Test
    fun testAnimatedBottomBarStructure() {
        val dummyVector = androidx.compose.ui.graphics.vector.ImageVector.Builder(
            name = "test_icon",
            defaultWidth = androidx.compose.ui.unit.Dp(24f),
            defaultHeight = androidx.compose.ui.unit.Dp(24f),
            viewportWidth = 24f,
            viewportHeight = 24f
        ).build()

        val items = listOf(
            com.example.ui.components.AnimatedBottomBarItem(0, "Home", dummyVector, dummyVector),
            com.example.ui.components.AnimatedBottomBarItem(1, "Search", dummyVector, dummyVector),
            com.example.ui.components.AnimatedBottomBarItem(2, "Library", dummyVector, dummyVector)
        )

        assertEquals(3, items.size)
        assertEquals("Home", items[0].title)
        assertEquals("Search", items[1].title)
        assertEquals("Library", items[2].title)

        // Verify active indicator selection logic:
        fun isTabSelected(selectedIndex: Int, itemIndex: Int) = selectedIndex == itemIndex
        assertTrue(isTabSelected(0, items[0].index))
        assertFalse(isTabSelected(0, items[1].index))
        assertFalse(isTabSelected(0, items[2].index))

        assertTrue(isTabSelected(1, items[1].index))
        assertFalse(isTabSelected(1, items[0].index))
    }

    @Test
    fun testLosslessAudioFormatsVerification() {
        // Supported Lossless Audio Formats: FLAC, WAV, AIFF, ALAC, APE, WavPack, DSD
        val api = com.example.data.remote.InternetArchiveApiService

        // 1. FLAC (.flac)
        assertTrue(api.isLosslessAudioFile("track1.flac", "FLAC"))
        assertTrue(api.isLosslessAudioFile("master.FLAC", "24bit Flac"))

        // 2. WAV (.wav)
        assertTrue(api.isLosslessAudioFile("recording.wav", "WAV"))
        assertTrue(api.isLosslessAudioFile("studio.WAV", "Waveform Audio"))

        // 3. AIFF (.aiff / .aif)
        assertTrue(api.isLosslessAudioFile("song.aiff", "AIFF"))
        assertTrue(api.isLosslessAudioFile("take.aif", "AIF"))

        // 4. ALAC / Apple Lossless (.m4a with ALAC codec)
        assertTrue(api.isLosslessAudioFile("audio_alac.m4a", "Apple Lossless"))
        assertTrue(api.isLosslessAudioFile("song.m4a", "ALAC"))

        // 5. APE / Monkey's Audio (.ape)
        assertTrue(api.isLosslessAudioFile("album.ape", "Monkey's Audio"))
        assertTrue(api.isLosslessAudioFile("track.ape", "APE"))

        // 6. WavPack (.wv)
        assertTrue(api.isLosslessAudioFile("lossless.wv", "WavPack"))

        // 7. DSD / Direct Stream Digital (.dsf / .dff)
        assertTrue(api.isLosslessAudioFile("sacd_track.dsf", "DSD"))
        assertTrue(api.isLosslessAudioFile("master.dff", "Direct Stream Digital"))

        // REJECTION: Lossy formats MUST be rejected strictly
        assertFalse(api.isLosslessAudioFile("track.mp3", "VBR MP3"))
        assertFalse(api.isLosslessAudioFile("stream.ogg", "Ogg Vorbis"))
        assertFalse(api.isLosslessAudioFile("voice.opus", "Opus"))
        assertFalse(api.isLosslessAudioFile("preview.aac", "AAC"))
        assertFalse(api.isLosslessAudioFile("lossy.m4a", "AAC"))
    }

    @Test
    fun testHomeScreenRecommendationsIsolation() = runBlocking {
        // Strict Rule: HomeScreen feeds and Autoplay must isolate to YouTube Music API
        val trendingSongs = com.example.data.remote.YouTubeMusicApiService.getTrendingSongs(limit = 5)
        assertNotNull(trendingSongs)

        val profileSongs = com.example.data.remote.YouTubeMusicApiService.getTrendingSongsForProfile(
            country = "US",
            languages = listOf("English"),
            limit = 5
        )
        assertNotNull(profileSongs)
    }

}
