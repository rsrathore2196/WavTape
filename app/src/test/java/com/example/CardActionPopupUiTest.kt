package com.example

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import coil.request.ImageRequest
import com.example.data.model.CollectionPlaybackTarget
import com.example.data.model.MusicTrack
import com.example.data.repository.CatalogAlbum
import com.example.data.repository.CatalogArtist
import com.example.data.repository.CatalogDestination
import com.example.ui.components.CollectionMenuActions
import com.example.ui.components.CollectionPlaybackActions
import com.example.ui.components.LocalCollectionMenuActions
import com.example.ui.components.LocalCollectionPlayback
import com.example.ui.components.LocalOpenTrackInfo
import com.example.ui.components.LocalTrackFavoriteToggle
import com.example.ui.components.LocalTrackMenuActions
import com.example.ui.components.TrackMenuActions
import com.example.ui.screens.HomeShelfTrackRow
import com.example.ui.screens.ShelfContentCard
import com.example.ui.screens.ShelfTrackCard
import com.example.ui.theme.DarkAppColors
import com.example.ui.theme.LocalAppColors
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

    @Test fun shelfTrackCardHoldOpensAnimatedTrackPopupWithAllOptions() {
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
                ShelfTrackCard(track = track, isPlaying = false, onClick = {})
            }
        }

        compose.onNodeWithTag("track_menu_popup_${track.id}").assertDoesNotExist()
        compose.onNodeWithText("Midnight Song").performTouchInput { longClick() }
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
    }

    @Test fun shelfAlbumCardHoldOpensCollectionPopupWithPlayShuffleAndDownload() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val target = CollectionPlaybackTarget.Catalog(CatalogDestination.Album(album))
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
                ShelfContentCard(
                    title = album.title,
                    subtitle = "Test Artist",
                    artwork = ImageRequest.Builder(context).data("").build(),
                    isPlaying = false,
                    cardBg = DarkAppColors.cardBackground,
                    cardBorderColor = DarkAppColors.cardBorder,
                    textPrimaryColor = DarkAppColors.textPrimary,
                    textMutedColor = DarkAppColors.textMuted,
                    playTarget = target,
                    onClick = {}
                )
            }
        }

        compose.onNodeWithText("Night Album").performTouchInput { longClick() }
        compose.onNodeWithTag("collection_menu_popup_${target.key}").assertIsDisplayed()
        compose.onNodeWithTag("collection_menu_play").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(target, played)

        compose.onNodeWithText("Night Album").performTouchInput { longClick() }
        compose.onNodeWithTag("collection_menu_shuffle").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(target, shuffled)

        compose.onNodeWithText("Night Album").performTouchInput { longClick() }
        compose.onNodeWithTag("collection_menu_download").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(target to "Night Album", downloaded)
    }

    @Test fun quickShelfTrackRowShowsCompactThreeDotButtonOpeningSamePopup() {
        var infoTrack: MusicTrack? = null
        compose.setContent {
            CompositionLocalProvider(
                LocalAppColors provides DarkAppColors,
                LocalTrackMenuActions provides TrackMenuActions(playNext = {}, addToPlaylist = {}),
                LocalTrackFavoriteToggle provides {},
                LocalOpenTrackInfo provides { t, _ -> infoTrack = t }
            ) {
                Column {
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
        }

        compose.onNodeWithTag("home_track_menu_${track.id}").assertIsDisplayed().performClick()
        compose.onNodeWithTag("track_menu_popup_${track.id}").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_like").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_play_next").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_add_to_playlist").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_download").assertIsDisplayed()
        compose.onNodeWithTag("track_menu_info").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(track, infoTrack)
    }
}
