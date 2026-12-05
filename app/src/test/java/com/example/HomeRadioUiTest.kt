package com.example

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.example.connections.AssistantConnection
import com.example.connections.ConnectionState
import com.example.connections.RecommendationProvider
import com.example.data.model.MusicTrack
import com.example.data.model.ServerHomeShelf
import com.example.recommendation.MoodRadio
import com.example.ui.components.LocalDynamicGlassEnabled
import com.example.ui.components.LocalVisualEffectsActive
import com.example.ui.screens.HomeScreenContent
import com.example.ui.screens.HomeSquareCardSize
import com.example.ui.util.LocalArtworkRequestsActive
import com.example.ui.viewmodel.MostListenedArtist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeRadioUiTest {
    @get:Rule val compose = createComposeRule()

    private val song = MusicTrack("yt_abcdefghijk", "Song", "Artist One", "Album", 180_000, "", "")

    @Test fun heroPlaysTheDisplayedNativeSeedWithoutListeningHistory() {
        var heroSelection: MusicTrack? = null
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalDynamicGlassEnabled provides false,
                LocalVisualEffectsActive provides false, LocalArtworkRequestsActive provides false) {
                HomeScreenContent(heroSeedTrack = song, onTrackClick = { _, _ -> }, onToggleFavorite = {},
                    serverShelves = listOf(ServerHomeShelf("native", "Quick picks", tracks = listOf(song))),
                    onPlayInfiniteRadio = { heroSelection = it }, onPlayArtistRadio = {})
            }
        } }
        compose.onNodeWithTag("hero_play_infinite_radio_button").assertIsEnabled().performClick()
        assertEquals(song, heroSelection)
        compose.onNodeWithTag("home_screen").performScrollToKey("server_shelf_native")
        compose.onNodeWithText("A mix of songs to try").assertIsDisplayed()
        compose.onNodeWithTag("native_quick_picks_shelf").assertIsDisplayed()
        compose.onNodeWithTag("most_listened_artist_row").assertDoesNotExist()
        compose.onNodeWithTag("artist_radio_shelf").assertDoesNotExist()
    }

    @Test fun moodShelfRequiresActiveAiAndAllTwelveSquareCardsStartTheirOwnStation() {
        val assistant = AssistantConnection("test-key", "test-revision", enabled = true, verified = true)
        val connection = mutableStateOf(ConnectionState(assistant = assistant))
        var selected: MoodRadio? = null
        val play: (MoodRadio) -> Unit = { selected = it }
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalDynamicGlassEnabled provides false,
                LocalVisualEffectsActive provides false, LocalArtworkRequestsActive provides false) {
                HomeScreenContent(heroSeedTrack = song, onTrackClick = { _, _ -> }, onToggleFavorite = {},
                    onPlayMoodRadio = play.takeIf { connection.value.usesAiRecommendations },
                    moodArtwork = mapOf(MoodRadio.LOVE to (1..3).map { "https://example.test/love_$it.jpg" }))
            }
        } }
        compose.onNodeWithTag("home_mood_radio").assertDoesNotExist()
        compose.runOnIdle {
            connection.value = ConnectionState(recommendationProvider = RecommendationProvider.WAVTAPE_AI,
                assistant = assistant.copy(verified = false))
        }
        compose.onNodeWithTag("home_mood_radio").assertDoesNotExist()
        compose.runOnIdle { connection.value = connection.value.copy(assistant = assistant) }
        compose.onNodeWithTag("home_screen").performScrollToKey("mood_radio")
        compose.onNodeWithText("Mood Radio").assertIsDisplayed()
        repeat(3) { index ->
            compose.onNodeWithTag("mood_radio_love_cover_$index", useUnmergedTree = true).assertIsDisplayed()
        }
        val loveCard = compose.onNodeWithTag("mood_radio_love").fetchSemanticsNode().boundsInRoot
        val loveTitle = compose.onNodeWithText("Love", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val color = compose.onNodeWithTag("mood_radio_love_color", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val artwork = compose.onNodeWithTag("mood_radio_love_artwork", useUnmergedTree = true)
            .assertHeightIsEqualTo(109.dp).fetchSemanticsNode().boundsInRoot
        val emblem = compose.onNodeWithTag("mood_radio_love_emblem", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(loveCard.center.x, loveTitle.center.x, 1f)
        assertEquals(color.width, color.height, 1f)
        assertEquals(color.top, artwork.top, 1f)
        assertTrue(loveTitle.top >= artwork.bottom && loveTitle.bottom < color.bottom)
        assertTrue(emblem.bottom <= artwork.bottom)
        compose.onNodeWithTag("mood_radio_energetic_cover_0", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(12, MoodRadio.entries.size)
        MoodRadio.entries.forEachIndexed { i, mood ->
            compose.onNodeWithTag("mood_radio_row").performScrollToIndex(i)
            val moodTag = "mood_radio_${mood.name.lowercase(java.util.Locale.ROOT)}"
            compose.onNodeWithTag("${moodTag}_artwork", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithTag(moodTag)
                .assertIsDisplayed().assertWidthIsEqualTo(HomeSquareCardSize).assertHeightIsEqualTo(HomeSquareCardSize).performClick()
            assertEquals(mood, selected)
        }
        compose.runOnIdle { connection.value = connection.value.copy(assistant = assistant.copy(enabled = false)) }
        compose.onNodeWithTag("home_mood_radio").assertDoesNotExist()
    }

    @Test fun moodRadioSitsImmediatelyBelowTheQuickPicksRow() {
        val state = LazyListState()
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalDynamicGlassEnabled provides false,
                LocalVisualEffectsActive provides false, LocalArtworkRequestsActive provides false) {
                HomeScreenContent(heroSeedTrack = song, listState = state, onTrackClick = { _, _ -> }, onToggleFavorite = {},
                    serverShelves = listOf(ServerHomeShelf("quick", "Quick picks", tracks = listOf(song)),
                        ServerHomeShelf("next", "New Releases", tracks = listOf(song.copy(id = "yt_bcdefghijkl")))),
                    onPlayMoodRadio = {})
            }
        } }
        val home = compose.onNodeWithTag("home_screen")
        fun itemIndex(key: String): Int {
            home.performScrollToKey(key)
            return compose.runOnIdle { state.layoutInfo.visibleItemsInfo.single { it.key == key }.index }
        }
        val quick = itemIndex("server_shelf_quick")
        val mood = itemIndex("mood_radio")
        val next = itemIndex("server_shelf_next")
        assertEquals(quick + 1, mood)
        assertEquals(mood + 1, next)
    }

    @Test fun mostListenedArtistsScrollWithSeparateRadioAndArtistPageActions() {
        val first = MostListenedArtist(song.artist, 8, listOf(song))
        val second = MostListenedArtist("Artist Two", 2,
            listOf(song.copy(id = "local_song", title = "Local song", artist = "Artist Two")))
        var radioSelection: MostListenedArtist? = null
        val openedArtists = mutableListOf<String>()
        compose.setContent { MaterialTheme {
            CompositionLocalProvider(LocalDynamicGlassEnabled provides false,
                LocalVisualEffectsActive provides false, LocalArtworkRequestsActive provides false) {
                HomeScreenContent(mostListenedArtists = listOf(first, second),
                    onTrackClick = { _, _ -> }, onToggleFavorite = {},
                    onPlayArtistRadio = { radioSelection = it }, onOpenArtist = { openedArtists += it.name })
            }
        } }
        compose.onNodeWithTag("home_screen").performScrollToKey("most_listened_artists")
        compose.onNodeWithText("Artists you play most often").assertIsDisplayed()
        val frame = compose.onNodeWithTag("home_most_listened_artists").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val artistCard = compose.onNodeWithTag("most_listened_artist_card_Artist One").assertIsDisplayed()
            .assertHasNoClickAction().assertHeightIsEqualTo(196.dp)
        val card = artistCard.fetchSemanticsNode().boundsInRoot
        assertTrue(card.left > frame.left && card.right < frame.right)
        assertTrue(card.top > frame.top && card.bottom <= frame.bottom)
        artistCard.performTouchInput { click(Offset(width * .5f, 4f)) }
        compose.onNodeWithContentDescription(first.name).performTouchInput { click() }
        compose.onNodeWithText(first.name).performTouchInput { click() }
        assertTrue(openedArtists.isEmpty())
        compose.onNodeWithTag("artist_radio_play_Artist One").assertIsDisplayed().assertHeightIsEqualTo(48.dp).performClick()
        assertEquals(first, radioSelection)
        assertTrue(openedArtists.isEmpty())
        compose.onNodeWithTag("view_artist_Artist One").assertIsDisplayed().assertHeightIsEqualTo(48.dp).performClick()
        assertEquals(listOf(first.name), openedArtists)

        compose.onNodeWithTag("most_listened_artist_row").performScrollToIndex(1)
        compose.onNodeWithTag("artist_radio_play_Artist Two").assertIsDisplayed().performClick()
        assertEquals(second, radioSelection)
        assertEquals(listOf(first.name), openedArtists)
        compose.onNodeWithTag("view_artist_Artist Two").assertIsDisplayed().performClick()
        assertEquals(listOf(first.name, second.name), openedArtists)
        compose.onNodeWithText("Artist Spotlight", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithTag("artist_radio_shelf").assertDoesNotExist()
    }
}
