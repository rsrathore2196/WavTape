package com.example.connections

import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class YouTubeLibraryCollectionsTest {
    @Test fun failedAlbumsEndpointKeepsPlaylistsAndUsesTheLibraryLandingPage() = runTest {
        val collections = youtubeLibraryCollections { browse, token ->
            when (browse to token) {
                "FEmusic_liked_playlists" to null -> page("VLPL_private", "Private mix", "playlist-next")
                "FEmusic_liked_playlists" to "playlist-next" ->
                    JSONObject("""{"onResponseReceivedActions":[{"appendContinuationItemsAction":{
                       "continuationItems":[${row("VLPL_next", "Second mix")}]
                    }}]}""")
                "FEmusic_liked_albums" to null -> throw IOException("Albums unavailable")
                "FEmusic_library_landing" to null -> page("MPREb_saved", "Saved album")
                else -> error("Unexpected library request")
            }
        }
        assertEquals(listOf("VLLM", "VLPL_private", "VLPL_next", "MPREb_saved"), collections.map { it.id })
        assertEquals("Private mix", collections[1].title)
    }

    @Test fun libraryLandingRecoversWhenBothCollectionEndpointsAreUnavailable() = runTest {
        val collections = youtubeLibraryCollections { browse, _ ->
            if (browse == "FEmusic_library_landing") page("VLPL_recovered", "Saved playlist")
            else JSONObject("""{"error":{"code":404}}""")
        }
        assertEquals(listOf("VLLM", "VLPL_recovered"), collections.map { it.id })
    }

    @Test(expected = IOException::class)
    fun signedOutRepliesDoNotLookLikeAnEmptyAuthenticatedLibrary() = runTest {
        youtubeLibraryCollections { _, _ ->
            JSONObject("""{"responseContext":{"mainAppWebResponseContext":{"loggedOut":true}},"contents":{}}""")
        }
    }

    private fun row(id: String, title: String) =
        """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"$title"}]},
            "navigationEndpoint":{"browseEndpoint":{"browseId":"$id"}}}}"""

    private fun page(id: String, title: String, token: String? = null): JSONObject {
        val continuation = token?.let { ""","continuations":[{"nextContinuationData":{"continuation":"$it"}}]""" }.orEmpty()
        return JSONObject("""{"contents":{"gridRenderer":{"items":[${row(id, title)}]$continuation}}}""")
    }
}
