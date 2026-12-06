package com.example

import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogPage
import com.example.data.repository.CatalogAlbum
import com.example.data.repository.CatalogArtist
import com.example.data.repository.TrackSearchContinuation
import com.example.data.repository.loadSearchCategories
import com.example.ui.viewmodel.CatalogSearchState
import com.example.ui.viewmodel.isConfirmedEmpty
import com.example.data.repository.CatalogPlaylist
import com.example.data.repository.CatalogProvider
import com.example.search.searchKey
import com.example.ui.viewmodel.withPage
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ProgressiveSearchCategoriesTest {
    private val track = MusicTrack("online_one", "Song", "Artist", "Album", 180_000, "cover", "audio")

    @Test fun allKeepsTenSongsAndRelatedSectionsWithTheTrackCursor() = runTest {
        val tracks = (1..10).map { track.copy(id = "song$it", title = "Song $it") }
        val artist = CatalogArtist("UCperformer", "Artist")
        val album = CatalogAlbum("MPRErelease", "Different album title", listOf(artist), "", "")
        val cursor = TrackSearchContinuation(query = "Song", youtubeContinuation = "page2")
        val result = loadSearchCategories(
            load = { if (it == "Tracks") CatalogPage(tracks = tracks, nextPage = 2, trackSearchContinuation = cursor) else CatalogPage() },
            onPartial = null,
            related = { CatalogPage(albums = listOf(album), artists = listOf(artist)) }
        )
        val display = CatalogSearchState(query = "Song").withPage(result).display
        assertEquals(tracks, display.songs)
        assertEquals(listOf(album), display.albums)
        assertEquals(listOf(artist), display.artists)
        assertEquals(2, result.nextPage)
        assertEquals(cursor, result.trackSearchContinuation)
    }

    @Test fun allCanPromoteTopResultsAndStillShowTenSongs() {
        val tracks = (1..13).map { track.copy(id = "song$it", title = "Song $it") }
        val display = CatalogSearchState(query = "Song").withPage(CatalogPage(tracks = tracks)).display
        assertEquals(3, display.top.size)
        assertEquals(10, display.songs.size)
        assertEquals(tracks.toSet(), (display.top.mapNotNull { it.track } + display.songs).toSet())
    }

    @Test fun allKeepsTheOnlyAlbumOrArtistInItsSectionEvenIfItMatchesExactly() = runTest {
        val artist = CatalogArtist("UCmatch", "Exact Match")
        val album = CatalogAlbum("MPREmatch", "Exact Match", listOf(artist), "", "")
        val display = CatalogSearchState(query = "Exact Match").withPage(
            CatalogPage(albums = listOf(album), artists = listOf(artist))).display
        assertEquals(listOf(album), display.albums)
        assertEquals(listOf(artist), display.artists)
    }
    @Test fun availableSongsPublishBeforeSlowSiblingCategoriesFinish() = runTest {
        val release = CompletableDeferred<Unit>()
        val published = CompletableDeferred<CatalogPage>()
        val result = async {
            loadSearchCategories({ kind ->
                if (kind == "Tracks") CatalogPage(tracks = listOf(track))
                else { release.await(); CatalogPage() }
            }, { if (it.tracks.isNotEmpty()) published.complete(it) })
        }
        assertEquals(listOf(track), published.await().tracks)
        assertFalse(result.isCompleted)
        release.complete(Unit)
        assertEquals(listOf(track), result.await().tracks)
    }

    @Test fun categoryFailuresAndTimeoutsPreserveSuccessfulResultsAndSettle() = runTest {
        val result = loadSearchCategories({ kind -> when (kind) {
            "Tracks" -> CatalogPage(tracks = listOf(track))
            "Albums" -> withTimeout(10) { awaitCancellation() }
            else -> throw java.io.IOException("Provider unavailable")
        } }, null)
        assertEquals(listOf(track), result.tracks)
        assertNotNull(result.warning)
    }

    @Test fun obsoleteSearchCancelsSiblingRequestsWithoutLatePublication() = runTest {
        val started = CompletableDeferred<Unit>()
        var cancelled = 0
        var publications = 0
        val result = launch {
            loadSearchCategories({ started.complete(Unit)
                try { awaitCancellation() } finally { cancelled++ }
            }, { publications++ })
        }
        started.await()
        result.cancelAndJoin()
        assertEquals(0, publications)
        assertTrue(cancelled > 0)
    }
    @Test fun allPreviewRetainsTopResultsAndKeepsTheVisibleSongsBounded() {
        val initialRows = (1..13).map { track.copy(id = "song$it", title = "Song $it") }
        val initial = CatalogSearchState(query = "Song").withPage(CatalogPage(tracks = initialRows))
        val next = track.copy(id = "new-exact", title = "Song")
        val paged = initial.withPage(initial.page.copy(tracks = initialRows + next), keepTop = true)
        assertEquals(initial.display.top.map { it.key }, paged.display.top.map { it.key })
        assertEquals(initialRows + next, paged.page.tracks)
        assertEquals(initial.display.songs, paged.display.songs)
        assertEquals(10, paged.display.songs.size)
    }
    @Test fun promotingRowsOnlyHidesTheMatchingProviderIdentity() {
        val jioAlbum = CatalogAlbum("shared", "Match", emptyList(), "", "", CatalogProvider.JIOSAAVN)
        val jioArtist = CatalogArtist("shared", "Match", provider = CatalogProvider.JIOSAAVN)
        val jioPlaylist = CatalogPlaylist("shared", "Match", "", CatalogProvider.JIOSAAVN)
        val ytm = CatalogProvider.YOUTUBE_MUSIC
        val state = CatalogSearchState(query = "Match").withPage(CatalogPage(
            albums = listOf(jioAlbum, jioAlbum.copy(provider = ytm)),
            artists = listOf(jioArtist, jioArtist.copy(provider = ytm)),
            playlists = listOf(jioPlaylist, jioPlaylist.copy(provider = ytm))
        ))
        assertEquals(3, state.display.top.map { it.key }.toSet().size)
        assertEquals(ytm, state.display.albums.single().provider)
        assertEquals(ytm, state.display.artists.single().provider)
        assertEquals(ytm, state.display.playlists.single().provider)
        val rows = listOf(track.copy(id = "shared", source = "YouTube Music"),
            track.copy(id = "shared", source = "JIOSAAVN"))
        assertEquals(2, rows.map { it.searchKey() }.toSet().size)
    }

    @Test fun onlySettledSuccessfulSearchesShowTheEmptyState() {
        val state = CatalogSearchState(query = "Search", initialCompleted = true)
        assertTrue(state.isConfirmedEmpty())
        assertFalse(state.copy(initialCompleted = false).isConfirmedEmpty())
        assertFalse(state.copy(loading = true).isConfirmedEmpty())
        assertFalse(state.copy(archiveLoading = true).isConfirmedEmpty())
        assertFalse(state.copy(addonLoading = true).isConfirmedEmpty())
        assertFalse(state.copy(error = "Offline").isConfirmedEmpty())
        assertFalse(state.copy(paginationError = "Retry").isConfirmedEmpty())
        assertFalse(state.copy(page = CatalogPage(warning = "Offline")).isConfirmedEmpty())
        assertFalse(state.copy(page = CatalogPage(nextPage = 2)).isConfirmedEmpty())
        assertFalse(state.copy(page = CatalogPage(tracks = listOf(track))).isConfirmedEmpty())
    }
}
