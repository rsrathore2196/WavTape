package com.example

import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogPage
import com.example.data.repository.NativeSearchResult
import com.example.data.repository.CatalogAlbum
import com.example.data.repository.CatalogArtist
import com.example.data.repository.TrackSearchContinuation
import com.example.data.repository.loadSearchCategories
import com.example.ui.viewmodel.CatalogSearchState
import com.example.ui.viewmodel.isConfirmedEmpty
import com.example.data.repository.CatalogDestination
import com.example.data.repository.CatalogProvider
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

    @Test fun allShowsTheProviderPromotedArtistAlongsideTenSongs() {
        val tracks = (1..13).map { track.copy(id = "song$it", title = "Song $it") }
        val artist = CatalogArtist("UCfeatured", "Featured")
        val promoted = CatalogDestination.Artist(artist)
        val display = CatalogSearchState(query = "Song").withPage(
            CatalogPage(tracks = tracks, artists = listOf(artist), nativeTopDestination = promoted)
        ).display
        assertEquals(promoted, display.top.single().destination)
        assertTrue(display.artists.isEmpty())
        assertEquals(tracks.take(10), display.songs)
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
    @Test fun allPreviewKeepsTheProviderPromotionAndBoundsTheRemainingSongs() {
        val initialRows = (1..13).map { track.copy(id = "yt_song$it", title = "Song $it") }
        val promoted = listOf(initialRows[4], initialRows[6])
        val initial = CatalogSearchState(query = "Song").withPage(CatalogPage(
            tracks = initialRows, nextPage = 2, nativeTopResults = promoted.map { NativeSearchResult(track = it) }
        ))
        val next = track.copy(id = "yt_new", title = "Song")
        val updated = initial.withPage(initial.page.copy(tracks = initialRows + next), keepTop = true)
        assertNull(initial.page.nextPage)
        assertNull(updated.page.nextPage)
        assertEquals(promoted, updated.display.top.mapNotNull { it.track })
        assertEquals(initialRows.filterNot { it in promoted }.take(8), updated.display.songs)
        assertEquals(10, updated.display.top.count { it.track != null } + updated.display.songs.size)
    }

    @Test fun promotingRowsOnlyHidesTheMatchingProviderIdentity() {
        val jioAlbum = CatalogAlbum("shared", "Match", emptyList(), "", "", CatalogProvider.JIOSAAVN)
        val native = jioAlbum.copy(provider = CatalogProvider.YOUTUBE_MUSIC)
        val state = CatalogSearchState(query = "Match").withPage(CatalogPage(
            albums = listOf(jioAlbum, native), nativeTopDestination = CatalogDestination.Album(native)
        ))
        assertEquals(CatalogDestination.Album(native), state.display.top.single().destination)
        assertEquals(jioAlbum, state.display.albums.single())
        assertTrue(state.withPage(state.page.copy(nativeTopDestination = CatalogDestination.Album(jioAlbum))).display.top.isEmpty())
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
