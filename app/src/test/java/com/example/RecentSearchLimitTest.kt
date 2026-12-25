package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.ReactiveSettingsRepository
import com.example.data.local.RecentSearchPreferences
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 34], application = Application::class)
class RecentSearchLimitTest {
    @Test fun oldHistoryIsCappedAndNewQueriesKeepTwentyMostRecentWithoutDuplicates() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val preferences = ReactiveSettingsRepository.preferences(app, "xtreme_recent_searches_prefs")
        preferences.edit().putString("recent_search_queries", JSONArray((1..30).map { "Query $it" }).toString()).apply()
        assertEquals((1..20).map { "Query $it" }, RecentSearchPreferences.getRecentSearches(app))
        assertEquals(listOf("query 3", "Query 1", "Query 2") + (4..20).map { "Query $it" },
            RecentSearchPreferences.addRecentSearch(app, "query 3"))
        val saved = RecentSearchPreferences.addRecentSearch(app, "Newest")
        assertEquals(20, saved.size)
        assertEquals("Newest", saved.first())
        assertEquals(saved, RecentSearchPreferences.getRecentSearches(app))
        assertEquals(saved.drop(1), RecentSearchPreferences.removeRecentSearch(app, "Newest"))
        RecentSearchPreferences.clearRecentSearches(app)
        assertTrue(RecentSearchPreferences.getRecentSearches(app).isEmpty())
    }

    @Test fun duplicateTracksArtistsAndAlbumsCollapseToSingleNewestEntry() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        RecentSearchPreferences.clearRecentSearches(app)

        // Same song returned with two different provider IDs (YouTube Music vs JioSaavn)
        val ytTrack = com.example.data.model.MusicTrack(
            id = "yt_abcdefghijk", title = "Tum Hi Ho", artist = "Arijit Singh",
            album = "Aashiqui 2", durationMs = 262_000L, coverUrl = "", audioUrl = "", source = "YouTube Music"
        )
        val saavnTrack = com.example.data.model.MusicTrack(
            id = "online_98765", title = "Tum Hi Ho", artist = "Arijit Singh",
            album = "Aashiqui 2", durationMs = 262_000L, coverUrl = "", audioUrl = "", source = "JIOSAAVN"
        )
        // Same title/artist from a streaming addon must stay distinct
        val addonTrack = com.example.data.model.MusicTrack(
            id = "addon_fix:tumhiho", title = "Tum Hi Ho", artist = "Arijit Singh",
            album = "Aashiqui 2", durationMs = 262_000L, coverUrl = "", audioUrl = "", source = "Streaming Addon: Fixture"
        )

        // Same artist returned with different browse IDs (or missing ID)
        val artistA = com.example.search.RecentSearchEntry.fromDestination(
            com.example.data.repository.CatalogDestination.Artist(
                com.example.data.repository.CatalogArtist(
                    id = "UC1111111111111111111111", name = "Arijit Singh", image = "https://img/arijit.jpg",
                    provider = com.example.data.repository.CatalogProvider.YOUTUBE_MUSIC, verified = true
                )
            )
        )!!
        val artistB = com.example.search.RecentSearchEntry.fromDestination(
            com.example.data.repository.CatalogDestination.Artist(
                com.example.data.repository.CatalogArtist(
                    id = "UC2222222222222222222222", name = "Arijit Singh", image = "",
                    provider = com.example.data.repository.CatalogProvider.YOUTUBE_MUSIC, verified = true
                )
            )
        )!!

        // Same album returned across two release IDs/providers, plus a different artist's album with same title
        val albumA = com.example.search.RecentSearchEntry.fromDestination(
            com.example.data.repository.CatalogDestination.Album(
                com.example.data.repository.CatalogAlbum(
                    id = "MPREb_111", title = "Aashiqui 2",
                    artists = listOf(com.example.data.repository.CatalogArtist("", "Mithoon")),
                    image = "https://img/album.jpg", year = "2013",
                    provider = com.example.data.repository.CatalogProvider.YOUTUBE_MUSIC
                )
            )
        )!!
        val albumB = com.example.search.RecentSearchEntry.fromDestination(
            com.example.data.repository.CatalogDestination.Album(
                com.example.data.repository.CatalogAlbum(
                    id = "OLAK5uy_222", title = "Aashiqui 2",
                    artists = listOf(com.example.data.repository.CatalogArtist("", "Mithoon")),
                    image = "", year = "2013",
                    provider = com.example.data.repository.CatalogProvider.JIOSAAVN
                )
            )
        )!!
        val differentArtistAlbum = com.example.search.RecentSearchEntry.fromDestination(
            com.example.data.repository.CatalogDestination.Album(
                com.example.data.repository.CatalogAlbum(
                    id = "MPREb_333", title = "Aashiqui 2",
                    artists = listOf(com.example.data.repository.CatalogArtist("", "Other Artist")),
                    image = "", year = "2024",
                    provider = com.example.data.repository.CatalogProvider.YOUTUBE_MUSIC
                )
            )
        )!!

        RecentSearchPreferences.addRecentEntry(app, com.example.search.RecentSearchEntry.fromTrack(ytTrack))
        RecentSearchPreferences.addRecentEntry(app, com.example.search.RecentSearchEntry.fromTrack(addonTrack))
        RecentSearchPreferences.addRecentEntry(app, artistA)
        RecentSearchPreferences.addRecentEntry(app, albumA)
        RecentSearchPreferences.addRecentEntry(app, differentArtistAlbum)
        // Re-open the same track, artist, and album from alternate IDs/providers
        RecentSearchPreferences.addRecentEntry(app, com.example.search.RecentSearchEntry.fromTrack(saavnTrack))
        RecentSearchPreferences.addRecentEntry(app, artistB)
        RecentSearchPreferences.addRecentEntry(app, albumB)

        val entries = RecentSearchPreferences.getRecentSearchEntries(app)
        assertEquals(5, entries.size)
        assertEquals(com.example.search.RecentSearchEntryType.ALBUM, entries[0].type)
        assertEquals("OLAK5uy_222", entries[0].entityId)
        assertEquals("https://img/album.jpg", entries[0].artworkUrl)
        assertEquals(com.example.search.RecentSearchEntryType.ARTIST, entries[1].type)
        assertEquals("UC2222222222222222222222", entries[1].entityId)
        assertEquals("https://img/arijit.jpg", entries[1].artworkUrl)
        assertEquals(com.example.search.RecentSearchEntryType.TRACK, entries[2].type)
        assertEquals("online_98765", entries[2].entityId)
        assertEquals("MPREb_333", entries[3].entityId)
        assertEquals("addon_fix:tumhiho", entries[4].entityId)
    }
}
