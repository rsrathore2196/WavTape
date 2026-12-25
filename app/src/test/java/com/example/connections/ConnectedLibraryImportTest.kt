package com.example.connections

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.data.model.MusicTrack
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ConnectedLibraryImportTest {
    private lateinit var db: MusicDatabase
    private lateinit var client: ConnectedLibraries
    private val dao get() = db.musicDao()
    private fun track(id: String) = MusicTrack(id, "Song $id", "Artist", "Album", 180_000, "", "https://example.test/$id")

    @Before fun prepare() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = MusicDatabase.createInMemoryDatabase(context)
        client = ConnectedLibraries(context, db)
    }
    @After fun close() { db.close() }
    private suspend fun queue(id: Long) = dao.getPlaylistWithTracks(id).first()!!.musicTracks.map { it.id }

    @Test fun matchingNamesMergeMissingSongsWithoutReplacingLocalEntriesOrUserMetadata() = runBlocking {
        val original = TrackEntity.fromMusicTrack(track("shared")).copy(isLiked = true, isCached = true, lastPlayedAt = 123, addedAt = 42)
        val id = dao.createPlaylistWithEntries(PlaylistEntity(title = "  Road\u00a0 Trip ", description = "My notes", coverUrl = "my-cover"),
            listOf(TrackEntity.fromMusicTrack(track("local")), original))
        val entries = dao.playlistEntries(id)
        val collection = ConnectedCollection("spotify", "remote", "road trip", "remote-cover")
        client.saveImport(collection, "account", listOf(track("shared"), track("new")))
        assertEquals(id, dao.importedPlaylistId("spotify", "account", "remote"))
        assertEquals(listOf("local", "shared", "new"), queue(id))
        assertEquals(entries, dao.playlistEntries(id).take(2))
        val playlist = dao.getAllPlaylistsSync().single()
        assertEquals("  Road\u00a0 Trip ", playlist.title)
        assertEquals("My notes", playlist.description)
        assertEquals("my-cover", playlist.coverUrl)
        assertEquals(original, dao.getTrackById("shared"))
    }

    @Test fun repeatImportsSkipAllExistingSongsAndIncomingDuplicates() = runBlocking {
        val collection = ConnectedCollection("youtube", "VLPLmix", "Mix")
        val a = track("a"); val b = track("b")
        assertEquals(2, client.saveImport(collection, "account", listOf(a, a, b)))
        val id = dao.importedPlaylistId("youtube", "account", collection.id)!!
        val entries = dao.playlistEntries(id)
        assertEquals(0, client.saveImport(collection, "account", listOf(a, a, b)))
        assertEquals(0, client.saveImport(collection, "account", listOf(a, b)))
        assertEquals(entries, dao.playlistEntries(id))
        assertEquals(0, client.saveImport(collection, "account", listOf(a, a, a, b)))
        assertEquals(listOf("a", "b"), queue(id))
        assertEquals(entries, dao.playlistEntries(id))
        assertEquals(1, dao.getAllPlaylistsSync().size)
    }

    @Test fun mergingDoesNotAddDuplicatesOrRemoveExistingLocallyRepeatedEntries() = runBlocking {
        val a = TrackEntity.fromMusicTrack(track("a"))
        val id = dao.createPlaylistWithEntries(PlaylistEntity(title = "Mix"), listOf(a, a))
        val entries = dao.playlistEntries(id)
        client.saveImport(ConnectedCollection("spotify", "remote", "Mix"), "account", listOf(track("a"), track("a"), track("a"), track("b")))
        assertEquals(listOf("a", "a", "b"), queue(id))
        assertEquals(entries, dao.playlistEntries(id).take(2))
    }

    @Test fun matchingRecordingsFromAnotherProviderAreSkippedButLiveAndCoverVersionsRemainDistinct() = runBlocking {
        val original = track("saavn-song").copy(title = "Our Song", artist = "Singer", isrc = "USABC2400001")
        val id = dao.createPlaylistWithEntries(PlaylistEntity(title = "Mix"), listOf(TrackEntity.fromMusicTrack(original)))
        val alias = original.copy(id = "yt_recording", source = "YouTube Music")
        val live = alias.copy(id = "yt_live", title = "Our Song (Live)", isrc = "USABC2400002")
        val cover = alias.copy(id = "yt_cover", artist = "Another Singer", isrc = "USABC2400003")
        client.saveImport(ConnectedCollection("youtube", "VLPLmix", "Mix"), "account", listOf(alias, live, cover, live))
        assertEquals(listOf(original.id, live.id, cover.id), queue(id))
        assertNull(dao.getTrackById(alias.id))
    }

    @Test fun sameNamesFromDifferentAccountsAndProvidersMergeIntoOnePlaylist() = runBlocking {
        client.saveImport(ConnectedCollection("spotify", "one", "Café &amp; Chill"), "account-one", listOf(track("a")))
        client.saveImport(ConnectedCollection("youtube", "VLPLtwo", "CAFE\u0301 & CHILL"), "account-two", listOf(track("a"), track("b")))
        val id = dao.getAllPlaylistsSync().single().playlistId
        assertEquals(listOf("a", "b"), queue(id))
        assertEquals(id, dao.importedPlaylistId("spotify", "account-one", "one"))
        assertEquals(id, dao.importedPlaylistId("youtube", "account-two", "VLPLtwo"))
    }

    @Test fun differentNamesCreateNewPlaylistsAndLeaveOldOnesUntouched() = runBlocking {
        val source = ConnectedCollection("spotify", "remote", "First mix")
        client.saveImport(source, "account", listOf(track("a")))
        val first = dao.importedPlaylistId("spotify", "account", "remote")!!
        client.saveImport(source.copy(title = "Second mix"), "account", listOf(track("b")))
        val second = dao.importedPlaylistId("spotify", "account", "remote")!!
        assertNotEquals(first, second)
        assertEquals(listOf("a"), queue(first))
        assertEquals(listOf("b"), queue(second))
    }

    @Test fun providerLikesMergeIntoBuiltInFavoritesWithoutCreatingAPlaylist() = runBlocking {
        val local = TrackEntity.fromMusicTrack(track("local")).copy(isLiked = true)
        val known = TrackEntity.fromMusicTrack(track("known")).copy(isLiked = false, isCached = true, lastPlayedAt = 123, addedAt = 42)
        dao.insertOrUpdateTracks(listOf(local, known))
        client.saveImport(ConnectedCollection("youtube", "VLLM", "Liked Songs"), "youtube-account", listOf(track("known"), track("a")))
        client.saveImport(ConnectedCollection("spotify", "liked", "Liked Songs"), "spotify-account", listOf(track("a"), track("b")))
        assertTrue(dao.getAllPlaylistsSync().isEmpty())
        assertEquals(setOf("local", "known", "a", "b"), dao.getAllFavoriteTracksSync().map { it.id }.toSet())
        assertEquals(known.copy(isLiked = true), dao.getTrackById("known"))
        assertEquals(local, dao.getTrackById("local"))
    }

    @Test fun ordinaryPlaylistCalledLikedSongsDoesNotChangeTheAppFavorites() = runBlocking {
        client.saveImport(ConnectedCollection("youtube", "VLPLordinary", "Liked Songs"), "account", listOf(track("a")))
        assertEquals("Liked Songs", dao.getAllPlaylistsSync().single().title)
        assertTrue(dao.getAllFavoriteTracksSync().isEmpty())
    }

    @Test fun importingAnotherProviderCopyOfAnExistingFavoriteDoesNotDuplicateIt() = runBlocking {
        val original = track("saavn-liked").copy(title = "Our Song", artist = "Singer", isrc = "USABC2400001", isLiked = true)
        dao.insertOrUpdateTrack(TrackEntity.fromMusicTrack(original))
        client.saveImport(ConnectedCollection("spotify", "liked", "Liked Songs"), "account",
            listOf(original.copy(id = "yt_same-recording", source = "YouTube Music")))
        assertEquals(listOf(original.id), dao.getAllFavoriteTracksSync().map { it.id })
        assertNull(dao.getTrackById("yt_same-recording"))
    }

    @Test fun directAndConnectedImportsShareDeduplicationAndKeepCustomEditUploads() = runBlocking {
        val original = track("studio").copy(title = "Our Song", artist = "Singer")
        val aliasWithoutDuration = original.copy(id = "yt_abcdefghijk", durationMs = 0L)
        val reverb = original.copy(id = "yt_lmnopqrstuv", title = "Our Song (Custom Reverb)")
        val remix = original.copy(id = "yt_zyxwvutsrqp", title = "Our Song (Club Mix)")
        val playlist = PlaylistEntity(title = "Weekend")
        val (id, count) = dao.mergeImportedPlaylist(playlist, listOf(original, original, aliasWithoutDuration, reverb, reverb)
            .map(TrackEntity::fromMusicTrack))
        assertEquals(2, count)
        val connected = ConnectedCollection("youtube", "VLPLweekend", "weekend")
        assertEquals(1, client.saveImport(connected, "account", listOf(aliasWithoutDuration, reverb, remix)))
        assertEquals(listOf(original.id, reverb.id, remix.id), queue(id))
        assertEquals(id, dao.importedPlaylistId("youtube", "account", connected.id))
    }

    @Test fun importingFavoritesPreservesSavedArtworkAndLocalAudioForTheSameTrack() = runBlocking {
        val selected = track("yt_abcdefghijk")
        val local = TrackEntity.fromMusicTrack(selected.copy(coverUrl = "file:///library/cover.jpg",
            audioUrl = "content://media/external/audio/media/1"))
        dao.insertOrUpdateTrack(local)
        val incoming = selected.copy(coverUrl = "https://example.test/cover", audioUrl = "")
        client.saveImport(ConnectedCollection("youtube", "VLLM", "Liked Songs"), "account", listOf(incoming))
        val favorite = dao.getAllFavoriteTracksSync().single()
        assertEquals(local.audioUrl, favorite.audioUrl)
        assertEquals(local.coverUrl, favorite.coverUrl)
        assertTrue(favorite.isLiked)
    }

    @Test fun largeLikedLibrariesUseBatchedUpdatesAndMergeWithoutDuplicates() = runBlocking {
        val tracks = (1..1001).map { track("large-$it") }
        client.saveImport(ConnectedCollection("spotify", "liked", "Liked Songs"), "account", tracks + tracks.first())
        client.saveImport(ConnectedCollection("spotify", "liked", "Liked Songs"), "account", tracks.take(5))
        assertEquals(1001, dao.getAllFavoriteTracksSync().size)
        assertTrue(dao.getAllPlaylistsSync().isEmpty())
    }

    @Test fun concurrentSameNameImportsCannotCreateDuplicatePlaylists() = runBlocking {
        coroutineScope {
            val first = async(Dispatchers.Default) { client.saveImport(ConnectedCollection("spotify", "one", "Mix"), "one", listOf(track("a"))) }
            val second = async(Dispatchers.Default) { client.saveImport(ConnectedCollection("youtube", "VLPLtwo", "Mix"), "two", listOf(track("b"))) }
            awaitAll(first, second)
        }
        val id = dao.getAllPlaylistsSync().single().playlistId
        assertEquals(setOf("a", "b"), queue(id).toSet())
    }

    @Test fun failedImportRollsBackMetadataAndPlaylistChanges() = runBlocking {
        val original = TrackEntity.fromMusicTrack(track("a"))
        val id = dao.createPlaylistWithEntries(PlaylistEntity(title = "Mix"), listOf(original))
        db.openHelper.writableDatabase.execSQL("""
            CREATE TRIGGER reject_import BEFORE INSERT ON connected_collections WHEN NEW.remoteId = 'remote'
            BEGIN SELECT RAISE(ABORT, 'injected import failure'); END
        """.trimIndent())
        val result = runCatching { client.saveImport(ConnectedCollection("spotify", "remote", "Mix"), "account",
            listOf(track("a").copy(title = "Changed"), track("bad"))) }
        assertTrue(result.isFailure)
        assertEquals(original, dao.getTrackById("a"))
        assertNull(dao.getTrackById("bad"))
        assertEquals(listOf("a"), queue(id))
        assertNull(dao.importedPlaylistId("spotify", "account", "remote"))
    }

    @Test fun appendPlaylistTrackPreventsSameTrackTwiceButAllowsDifferentPlaylists() = runBlocking {
        val original = track("yt_dup1").copy(title = "Night Drive", artist = "Artist", isrc = "USABC2400100")
        val p1 = dao.insertPlaylist(PlaylistEntity(title = "First"))
        val p2 = dao.insertPlaylist(PlaylistEntity(title = "Second"))

        assertEquals(PlaylistAddResult.ADDED, dao.appendPlaylistTrack(p1, TrackEntity.fromMusicTrack(original)))
        val firstEntries = dao.playlistEntries(p1)
        assertEquals(1, firstEntries.size)

        // Adding same track again to p1 must return ALREADY_EXISTS and leave entries/order/entryId intact.
        assertEquals(PlaylistAddResult.ALREADY_EXISTS, dao.appendPlaylistTrack(p1, TrackEntity.fromMusicTrack(original.copy(title = "Changed"))))
        assertEquals(firstEntries, dao.playlistEntries(p1))
        assertEquals("Night Drive", dao.getTrackById("yt_dup1")?.title)

        // Adding same track to a DIFFERENT playlist must succeed.
        assertEquals(PlaylistAddResult.ADDED, dao.appendPlaylistTrack(p2, TrackEntity.fromMusicTrack(original)))
        assertEquals(listOf("yt_dup1"), queue(p2))
    }

    @Test fun appendPlaylistTrackHandlesConcurrentRapidAddsAtomically() = runBlocking {
        val song = track("yt_race1").copy(title = "Rapid Tap", artist = "Artist", isrc = "USABC2400101")
        val playlistId = dao.insertPlaylist(PlaylistEntity(title = "Race Test"))

        val results = coroutineScope {
            (1..8).map {
                async(Dispatchers.Default) {
                    dao.appendPlaylistTrack(playlistId, TrackEntity.fromMusicTrack(song))
                }
            }.awaitAll()
        }

        assertEquals(1, results.count { it == PlaylistAddResult.ADDED })
        assertEquals(7, results.count { it == PlaylistAddResult.ALREADY_EXISTS })
        assertEquals(listOf("yt_race1"), queue(playlistId))
    }

    @Test fun appendPlaylistTrackDeduplicatesCrossProviderRecordingsAndKeepsVersionsAndMetadata() = runBlocking {
        val studio = track("saavn_orig").copy(
            title = "Echoes",
            artist = "Singer",
            isrc = "USABC2400102",
            isLiked = true,
            isCached = true
        )
        val savedStudio = TrackEntity.fromMusicTrack(studio).copy(lastPlayedAt = 999L, addedAt = 111L)
        val p1 = dao.createPlaylistWithEntries(PlaylistEntity(title = "Versions"), listOf(savedStudio))
        val originalEntries = dao.playlistEntries(p1)

        val ytAlias = studio.copy(id = "yt_echoes_copy", source = "YouTube Music", isLiked = false, isCached = false)
        assertEquals(PlaylistAddResult.ALREADY_EXISTS, dao.appendPlaylistTrack(p1, TrackEntity.fromMusicTrack(ytAlias)))
        assertEquals(originalEntries, dao.playlistEntries(p1))
        assertEquals(savedStudio, dao.getTrackById(studio.id))
        assertNull(dao.getTrackById(ytAlias.id))

        val remix = ytAlias.copy(id = "yt_echoes_remix", title = "Echoes (Remix)", isrc = "USABC2400103")
        val slowed = ytAlias.copy(id = "yt_echoes_slowed", title = "Echoes (Slowed + Reverb)", isrc = "USABC2400104")
        val live = ytAlias.copy(id = "yt_echoes_live", title = "Echoes (Live)", isrc = "USABC2400105")
        val cover = ytAlias.copy(id = "yt_echoes_cover", artist = "Cover Artist", isrc = "USABC2400106")

        assertEquals(PlaylistAddResult.ADDED, dao.appendPlaylistTrack(p1, TrackEntity.fromMusicTrack(remix)))
        assertEquals(PlaylistAddResult.ADDED, dao.appendPlaylistTrack(p1, TrackEntity.fromMusicTrack(slowed)))
        assertEquals(PlaylistAddResult.ADDED, dao.appendPlaylistTrack(p1, TrackEntity.fromMusicTrack(live)))
        assertEquals(PlaylistAddResult.ADDED, dao.appendPlaylistTrack(p1, TrackEntity.fromMusicTrack(cover)))
        assertEquals(listOf(studio.id, remix.id, slowed.id, live.id, cover.id), queue(p1))
        assertEquals(originalEntries, dao.playlistEntries(p1).take(1))
    }

    @Test fun repositoryAddTrackToPlaylistReturnsDuplicateStatus() = runBlocking {
        val repo = com.example.data.repository.MusicRepository(dao)
        val song = track("yt_repo_dup").copy(title = "Repo Song", artist = "Artist", isrc = "USABC2400107")
        val p1 = repo.createPlaylist("Repo Playlist", "")
        assertEquals(PlaylistAddResult.ADDED, repo.addTrackToPlaylist(p1, song))
        assertEquals(PlaylistAddResult.ALREADY_EXISTS, repo.addTrackToPlaylist(p1, song))
        assertEquals(listOf("yt_repo_dup"), queue(p1))
    }

    @Test fun directMergeFavoritesAndMergePlaylistEntriesDeduplicateAcrossProviders() = runBlocking {
        val existingFav = TrackEntity.fromMusicTrack(
            track("saavn_fav").copy(title = "Favorite", artist = "Singer", isrc = "USABC2400108", isLiked = true)
        ).copy(isCached = true, coverUrl = "file:///cached/cover.jpg", audioUrl = "file:///cached/audio.mp3")
        dao.insertOrUpdateTrack(existingFav)
        val p1 = dao.createPlaylistWithEntries(PlaylistEntity(title = "Direct Merge"), listOf(existingFav))
        val initialEntries = dao.playlistEntries(p1)

        val alias = TrackEntity.fromMusicTrack(
            track("yt_fav_alias").copy(title = "Favorite", artist = "Singer", isrc = "USABC2400108", source = "YouTube Music")
        )
        val fresh = TrackEntity.fromMusicTrack(
            track("yt_fav_new").copy(title = "Brand New", artist = "Singer", isrc = "USABC2400109", source = "YouTube Music")
        )

        dao.mergeFavorites(listOf(alias, fresh, fresh))
        assertEquals(setOf(existingFav.id, fresh.id), dao.getAllFavoriteTracksSync().map { it.id }.toSet())
        assertEquals(existingFav, dao.getTrackById(existingFav.id))

        dao.mergePlaylistEntries(p1, listOf(alias, fresh, fresh))
        assertEquals(listOf(existingFav.id, fresh.id), queue(p1))
        assertEquals(initialEntries, dao.playlistEntries(p1).take(1))
    }
}
