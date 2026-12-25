package com.example

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import coil.request.ImageRequest
import com.example.data.model.CollectionPlaybackTarget
import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogAlbum
import com.example.data.repository.CatalogArtist
import com.example.data.repository.CatalogArtistProfile
import com.example.data.repository.ArtistReleaseSection
import com.example.data.repository.CatalogDestination
import com.example.data.repository.CatalogPlaylist
import com.example.playback.PlayerUiState
import com.example.ui.components.CollectionMenuActions
import com.example.ui.components.CollectionPlaybackActions
import com.example.ui.components.LocalCollectionMenuActions
import com.example.ui.components.LocalCollectionPlayback
import com.example.ui.components.LocalOpenTrackInfo
import com.example.ui.components.LocalTrackFavoriteToggle
import com.example.ui.components.LocalTrackMenuActions
import com.example.ui.components.TrackMenuActions
import com.example.ui.screens.CatalogDetailScreen
import com.example.ui.screens.GenreDetailScreen
import com.example.ui.screens.HomeScreenContent
import com.example.ui.screens.HomeShelfTrackRow
import com.example.ui.screens.QuickPicksRow
import com.example.ui.screens.ShelfContentCard
import com.example.ui.screens.ShelfTrackCard
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.viewmodel.CatalogDetailState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CardActionPopupUiTest {
    @get:Rule val compose = createComposeRule()

    private val track = MusicTrack(
        id = "yt_hold_1",
        title = "Midnight Song",
        artist = "Test Artist",
        album = "Night Album",
        durationMs = 200_000L,
        coverUrl = "",
        audioUrl = "",
        source = "YouTube Music"
    )
    private val album = CatalogAlbum(
        id = "MPREb_hold_1",
        title = "Night Album",
        artists = listOf(CatalogArtist("", "Test Artist")),
        image = "",
        year = "2026"
    )
    private val playlist = CatalogPlaylist(
        id = "VLPL_hold_1",
        title = "Night Mix",
        image = ""
    )
    private val artist = CatalogArtist(
        id = "UC1234567890123456789012",
        name = "Test Artist",
        image = "",
        verified = true
    )

    @Test fun shelfTrackCardHoldOpensAnimatedTrackPopupWithoutTriggeringClick() {
        var clicks = 0
        var liked: MusicTrack? = null
        var queued: MusicTrack? = null
        var playlistTrack: MusicTrack? = null
        var infoTrack: MusicTrack? = null

        compose.setContent {
            CompositionLocalProvider(
                LocalAppColors provides DarkAppColors,
                LocalTrackMenuActions provides TrackMenuActions(
                    playNext = { queued = it },
                    addToPlaylist = { playlistTrack = it }
                ),
                LocalTrackFavoriteToggle provides { liked = it },
                LocalOpenTrackInfo provides { t, _ -> infoTrack = t }
            ) {
                ShelfTrackCard(track = track, isPlaying = false, onClick = { clicks++ })
            }
        }

        compose.onNodeWithTag("track_menu_popup_${track.id}").assertDoesNotExist()
        compose.onNodeWithText("Midnight Song").performTouchInput { longClick() }
        assertEquals(0, clicks)
        compose.onNodeWithTag("track_menu_popup_${track.id}").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_like").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_play_next").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_add_to_playlist").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_download").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_info").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(track, infoTrack)

        compose.onNodeWithText("Midnight Song").performTouchInput { longClick() }
        compose.onNodeWithTag("track_menu_play_next").performClick()
        compose.waitForIdle()
        assertEquals(track, queued)

        compose.onNodeWithText("Midnight Song").performTouchInput { longClick() }
        compose.onNodeWithTag("track_menu_like").performClick()
        compose.waitForIdle()
        assertEquals(track.id, liked?.id)

        compose.onNodeWithText("Midnight Song").performTouchInput { longClick() }
        compose.onNodeWithTag("track_menu_add_to_playlist").performClick()
        compose.waitForIdle()
        assertEquals(track, playlistTrack)

        // Normal tap still works unaffected
        compose.onNodeWithText("Midnight Song").performClick()
        assertEquals(1, clicks)
    }

    @Test fun shelfAlbumAndPlaylistCardHoldOpenCollectionPopupWithoutTriggeringClick() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val albumTarget = CollectionPlaybackTarget.Catalog(CatalogDestination.Album(album))
        val playlistTarget = CollectionPlaybackTarget.Catalog(CatalogDestination.Playlist(playlist))
        var albumClicks = 0
        var playlistClicks = 0
        var played: CollectionPlaybackTarget? = null
        var shuffled: CollectionPlaybackTarget? = null
        var downloaded: Pair<CollectionPlaybackTarget, String>? = null

        compose.setContent {
            CompositionLocalProvider(
                LocalAppColors provides DarkAppColors,
                LocalCollectionPlayback provides CollectionPlaybackActions(play = { played = it }),
                LocalCollectionMenuActions provides CollectionMenuActions(
                    shuffle = { shuffled = it },
                    download = { t, title -> downloaded = t to title }
                )
            ) {
                Column {
                    ShelfContentCard(
                        title = album.title,
                        subtitle = "Test Artist",
                        artwork = ImageRequest.Builder(context).data("").build(),
                        isPlaying = false,
                        cardBg = DarkAppColors.cardBackground,
                        cardBorderColor = DarkAppColors.cardBorder,
                        textPrimaryColor = DarkAppColors.textPrimary,
                        textMutedColor = DarkAppColors.textMuted,
                        playTarget = albumTarget,
                        onClick = { albumClicks++ }
                    )
                    ShelfContentCard(
                        title = playlist.title,
                        subtitle = "Playlist",
                        artwork = ImageRequest.Builder(context).data("").build(),
                        isPlaying = false,
                        cardBg = DarkAppColors.cardBackground,
                        cardBorderColor = DarkAppColors.cardBorder,
                        textPrimaryColor = DarkAppColors.textPrimary,
                        textMutedColor = DarkAppColors.textMuted,
                        playTarget = playlistTarget,
                        onClick = { playlistClicks++ }
                    )
                }
            }
        }

        compose.onNodeWithText("Night Album").performTouchInput { longClick() }
        assertEquals(0, albumClicks)
        compose.onNodeWithTag("collection_menu_popup_${albumTarget.key}").assertIsDisplayed()
        compose.onNodeWithTag("collection_menu_play").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(albumTarget, played)

        compose.onNodeWithText("Night Mix").performTouchInput { longClick() }
        assertEquals(0, playlistClicks)
        compose.onNodeWithTag("collection_menu_popup_${playlistTarget.key}").assertIsDisplayed()
        compose.onNodeWithTag("collection_menu_shuffle").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(playlistTarget, shuffled)

        compose.onNodeWithText("Night Mix").performTouchInput { longClick() }
        compose.onNodeWithTag("collection_menu_download").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(playlistTarget to "Night Mix", downloaded)

        compose.onNodeWithText("Night Album").performClick()
        compose.onNodeWithText("Night Mix").performClick()
        assertEquals(1, albumClicks)
        assertEquals(1, playlistClicks)
    }

    @Test fun quickPicksHasThreeDotButtonOpeningTrackPopup() {
        var playedTrack: MusicTrack? = null
        var infoTrack: MusicTrack? = null

        compose.setContent {
            CompositionLocalProvider(
                LocalAppColors provides DarkAppColors,
                LocalTrackMenuActions provides TrackMenuActions(playNext = {}, addToPlaylist = {}),
                LocalTrackFavoriteToggle provides {},
                LocalOpenTrackInfo provides { t, _ -> infoTrack = t }
            ) {
                QuickPicksRow(
                    tracks = listOf(track),
                    state = rememberLazyListState(),
                    playing = null,
                    artworkPlaceholder = DarkAppColors.cardBorder,
                    foreground = DarkAppColors.textPrimary,
                    muted = DarkAppColors.textMuted,
                    contentInset = androidx.compose.ui.unit.Dp.Hairline,
                    play = { t, _ -> playedTrack = t }
                )
            }
        }

        // Quick Picks keeps its compact 3-dot button opening the animated popup
        compose.onNodeWithTag("home_track_menu_${track.id}").assertIsDisplayed().performClick()
        compose.onNodeWithTag("track_menu_popup_${track.id}").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_like").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_play_next").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_add_to_playlist").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_download").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_info").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(track, infoTrack)
        assertEquals(null, playedTrack)
    }

    @Test fun recentlyPlayedGridHasNoThreeDotButtonAndSupportsLongPressPopup() {
        var playedTrack: MusicTrack? = null
        var infoTrack: MusicTrack? = null
        val recents = (1..4).map { track.copy(id = "yt_recent_$it", title = "Recent $it") }

        compose.setContent {
            CompositionLocalProvider(
                LocalAppColors provides DarkAppColors,
                LocalTrackMenuActions provides TrackMenuActions(playNext = {}, addToPlaylist = {}),
                LocalTrackFavoriteToggle provides {},
                LocalOpenTrackInfo provides { t, _ -> infoTrack = t }
            ) {
                HomeScreenContent(
                    pillsCardTracks = recents,
                    onTrackClick = { t, _ -> playedTrack = t },
                    onToggleFavorite = {}
                )
            }
        }

        compose.onNodeWithTag("home_screen").performScrollToNode(hasTestTag("home_recently_played_grid"))
        compose.onNodeWithTag("home_track_menu_yt_recent_1").assertDoesNotExist()
        compose.onNodeWithTag("habit_pill_yt_recent_1").assertIsDisplayed().performTouchInput { longClick() }
        compose.onNodeWithTag("track_menu_popup_yt_recent_1").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_info").performClick()
        compose.waitForIdle()
        assertEquals("yt_recent_1", infoTrack?.id)
        assertEquals(null, playedTrack)
    }

    @Test fun unavailableTrackInfoOptionIsOmittedCleanly() {
        compose.setContent {
            CompositionLocalProvider(
                LocalAppColors provides DarkAppColors,
                LocalTrackMenuActions provides TrackMenuActions(playNext = null, addToPlaylist = null),
                LocalTrackFavoriteToggle provides null,
                LocalOpenTrackInfo provides null
            ) {
                HomeShelfTrackRow(
                    track = track,
                    isPlaying = false,
                    artworkPlaceholder = DarkAppColors.cardBorder,
                    textPrimaryColor = DarkAppColors.textPrimary,
                    textMutedColor = DarkAppColors.textMuted,
                    quickPick = true,
                    showMenuButton = true,
                    onClick = {}
                )
            }
        }
        compose.onNodeWithTag("home_track_menu_${track.id}").performClick()
        compose.onNodeWithTag("track_menu_popup_${track.id}").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_download").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_like").assertDoesNotExist()
        compose.onNodeWithTag("track_menu_play_next").assertDoesNotExist()
        compose.onNodeWithTag("track_menu_add_to_playlist").assertDoesNotExist()
        compose.onNodeWithTag("track_menu_info").assertDoesNotExist()
    }

    @Test fun genreDetailPortraitSupportsHoldMenusForPlaylistsAlbumsAndTracks() = verifyGenreDetailHoldMenus()

    @Config(qualifiers = "land")
    @Test fun genreDetailLandscapeSupportsHoldMenusForPlaylistsAlbumsAndTracks() = verifyGenreDetailHoldMenus()

    private fun verifyGenreDetailHoldMenus() {
        var openedAlbum: CatalogAlbum? = null
        var openedPlaylist: CatalogPlaylist? = null
        var playedTrack: MusicTrack? = null
        val playlistTarget = CollectionPlaybackTarget.Catalog(CatalogDestination.Playlist(playlist))
        val albumTarget = CollectionPlaybackTarget.Catalog(CatalogDestination.Album(album))
        val state = CatalogDetailState(
            destination = CatalogDestination.Genre("Pop"),
            tracks = listOf(track),
            genrePlaylists = listOf(playlist),
            genreAlbums = listOf(album)
        )
        compose.setContent {
            CompositionLocalProvider(
                LocalAppColors provides DarkAppColors,
                LocalCollectionPlayback provides CollectionPlaybackActions(),
                LocalCollectionMenuActions provides CollectionMenuActions(),
                LocalTrackMenuActions provides TrackMenuActions(playNext = {}, addToPlaylist = {}),
                LocalOpenTrackInfo provides { _, _ -> }
            ) {
                GenreDetailScreen(
                    genreName = "Pop",
                    state = state,
                    player = PlayerUiState(),
                    isShufflingGenre = false,
                    onShuffleGenre = {},
                    onRetry = {},
                    onPlay = { t, _ -> playedTrack = t },
                    onFavorite = {},
                    onOpenAlbum = { openedAlbum = it },
                    onOpenPlaylist = { openedPlaylist = it }
                )
            }
        }
        compose.onNodeWithTag("genre_playlist_${playlist.id}").performTouchInput { longClick() }
        compose.onNodeWithTag("collection_menu_popup_${playlistTarget.key}").assertIsDisplayed()
        compose.onNodeWithTag("collection_menu_play").performClick()
        compose.waitForIdle()
        assertEquals(null, openedPlaylist)

        compose.onNodeWithTag("genre_detail_screen").performScrollToNode(hasTestTag("genre_album_${album.id}"))
        compose.onNodeWithTag("genre_album_${album.id}").performTouchInput { longClick() }
        compose.onNodeWithTag("collection_menu_popup_${albumTarget.key}").assertIsDisplayed()
        compose.onNodeWithTag("collection_menu_shuffle").performClick()
        compose.waitForIdle()
        assertEquals(null, openedAlbum)

        compose.onNodeWithTag("genre_detail_screen").performScrollToNode(hasTestTag("track_item_${track.id}"))
        compose.onNodeWithTag("track_item_${track.id}").performTouchInput { longClick() }
        compose.onNodeWithTag("track_menu_popup_${track.id}").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_info").performClick()
        compose.waitForIdle()
        assertEquals(null, playedTrack)
    }

    @Test fun artistDetailPortraitSupportsHoldMenusForAlbumsAndTracks() = verifyArtistDetailHoldMenus()

    @Config(qualifiers = "land")
    @Test fun artistDetailLandscapeSupportsHoldMenusForAlbumsAndTracks() = verifyArtistDetailHoldMenus()

    private fun verifyArtistDetailHoldMenus() {
        var openedAlbum: CatalogAlbum? = null
        var playedTrack: MusicTrack? = null
        val albumTarget = CollectionPlaybackTarget.Catalog(CatalogDestination.Album(album))
        val state = CatalogDetailState(
            destination = CatalogDestination.Artist(artist),
            tracks = listOf(track),
            artistProfile = CatalogArtistProfile(
                artist = artist,
                releases = listOf(ArtistReleaseSection("Albums", listOf(album)))
            )
        )
        compose.setContent {
            CompositionLocalProvider(
                LocalAppColors provides DarkAppColors,
                LocalCollectionPlayback provides CollectionPlaybackActions(),
                LocalCollectionMenuActions provides CollectionMenuActions(),
                LocalTrackMenuActions provides TrackMenuActions(playNext = {}, addToPlaylist = {}),
                LocalOpenTrackInfo provides { _, _ -> }
            ) {
                CatalogDetailScreen(
                    state = state,
                    player = PlayerUiState(),
                    onBack = {},
                    onMore = {},
                    onPlay = { t, _ -> playedTrack = t },
                    onFavorite = {},
                    onScroll = { _, _ -> },
                    onOpenAlbum = { openedAlbum = it }
                )
            }
        }
        compose.onNodeWithTag("catalog_detail_list").performScrollToNode(hasTestTag("artist_release_${album.id}"))
        compose.onNodeWithTag("artist_release_${album.id}").performTouchInput { longClick() }
        compose.onNodeWithTag("collection_menu_popup_${albumTarget.key}").assertIsDisplayed()
        compose.onNodeWithTag("collection_menu_play").performClick()
        compose.waitForIdle()
        assertEquals(null, openedAlbum)

        compose.onNodeWithTag("catalog_detail_list").performScrollToNode(hasTestTag("track_item_${track.id}"))
        compose.onNodeWithTag("track_item_${track.id}").performTouchInput { longClick() }
        compose.onNodeWithTag("track_menu_popup_${track.id}").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_info").performClick()
        compose.waitForIdle()
        assertEquals(null, playedTrack)
    }
}
