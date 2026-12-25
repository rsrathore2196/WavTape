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

    @Test fun recentSearchDeduplicationMergesIdenticalEntitiesAndPreservesDistinctOnes() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        RecentSearchPreferences.clearRecentSearches(app)

        // 1. Genuine cross-provider track duplicate (same title, artist, album, duration within 5s, same version)
        val ytTrack = com.example.data.model.MusicTrack(
            id = "yt_abcdefghijk", title = "Tum Hi Ho", artist = "Arijit Singh",
            album = "Aashiqui 2", durationMs = 262_000L, coverUrl = "https://img/yt.jpg", audioUrl = "", source = "YouTube Music"
        )
        val saavnTrack = com.example.data.model.MusicTrack(
            id = "online_98765", title = "Tum Hi Ho", artist = "Arijit Singh",
            album = "Aashiqui 2", durationMs = 264_000L, coverUrl = "", audioUrl = "", source = "JIOSAAVN"
        )
        // Distinct recordings sharing title & artist must remain separate
        val differentAlbumTrack = ytTrack.copy(id = "online_diff_album", album = "Best Of 2013", source = "JIOSAAVN")
        val missingAlbumTrack = ytTrack.copy(id = "online_no_album", album = "", source = "JIOSAAVN")
        val differentDurationTrack = ytTrack.copy(id = "online_diff_dur", durationMs = 275_000L, source = "JIOSAAVN")
        val missingDurationTrack = ytTrack.copy(id = "online_no_dur", durationMs = 0L, source = "JIOSAAVN")
        val liveVersionTrack = ytTrack.copy(id = "online_live", title = "Tum Hi Ho (Live)", source = "JIOSAAVN")
        val acousticVersionTrack = ytTrack.copy(id = "online_acoustic", title = "Tum Hi Ho (Acoustic)", source = "JIOSAAVN")
        val remixVersionTrack = ytTrack.copy(id = "online_remix", title = "Tum Hi Ho (Remix)", source = "JIOSAAVN")
        val remasteredVersionTrack = ytTrack.copy(id = "online_remastered", title = "Tum Hi Ho (Remastered)", source = "JIOSAAVN")
        val explicitVersionTrack = ytTrack.copy(
            id = "online_explicit", originalProviderTitle = "Tum Hi Ho (Explicit)", source = "JIOSAAVN"
        )
        val addonTrack = ytTrack.copy(id = "addon_fix:tumhiho", source = "Streaming Addon: Fixture")

        val baseTracks = listOf(
            ytTrack, differentAlbumTrack, missingAlbumTrack, differentDurationTrack, missingDurationTrack,
            liveVersionTrack, acousticVersionTrack, remixVersionTrack, remasteredVersionTrack,
            explicitVersionTrack, addonTrack
        )
        baseTracks.forEach {
            RecentSearchPreferences.addRecentEntry(app, com.example.search.RecentSearchEntry.fromTrack(it))
        }
        // Re-adding the genuine cross-provider match collapses into ytTrack and preserves its artwork
        RecentSearchPreferences.addRecentEntry(app, com.example.search.RecentSearchEntry.fromTrack(saavnTrack))

        val trackEntries = RecentSearchPreferences.getRecentSearchEntries(app)
        assertEquals(baseTracks.size, trackEntries.size)
        assertEquals("online_98765", trackEntries.first().entityId)
        assertEquals("https://img/yt.jpg", trackEntries.first().artworkUrl)
        assertTrue(trackEntries.none { it.entityId == "yt_abcdefghijk" })
        assertTrue(trackEntries.any { it.entityId == "addon_fix:tumhiho" })
        assertTrue(trackEntries.any { it.entityId == "online_live" })
        assertTrue(trackEntries.any { it.entityId == "online_explicit" })

        // 2. Artists: different verified IDs with identical names MUST remain separate
        RecentSearchPreferences.clearRecentSearches(app)
        val artistA = com.example.search.RecentSearchEntry.fromDestination(
            com.example.data.repository.CatalogDestination.Artist(
                com.example.data.repository.CatalogArtist(
                    id = "UC1111111111111111111111", name = "Arijit Singh", image = "https://img/a.jpg",
                    provider = com.example.data.repository.CatalogProvider.YOUTUBE_MUSIC, verified = true
                )
            )
        )!!
        val artistB = com.example.search.RecentSearchEntry.fromDestination(
            com.example.data.repository.CatalogDestination.Artist(
                com.example.data.repository.CatalogArtist(
                    id = "UC2222222222222222222222", name = "Arijit Singh", image = "https://img/b.jpg",
                    provider = com.example.data.repository.CatalogProvider.YOUTUBE_MUSIC, verified = true
                )
            )
        )!!
        val artistASameNoArt = artistA.copy(artworkUrl = "")
        RecentSearchPreferences.addRecentEntry(app, artistA)
        RecentSearchPreferences.addRecentEntry(app, artistB)
        RecentSearchPreferences.addRecentEntry(app, artistASameNoArt)

        val artistEntries = RecentSearchPreferences.getRecentSearchEntries(app)
        assertEquals(2, artistEntries.size)
        assertEquals("UC1111111111111111111111", artistEntries[0].entityId)
        assertEquals("https://img/a.jpg", artistEntries[0].artworkUrl)
        assertEquals("UC2222222222222222222222", artistEntries[1].entityId)

        // Removing one verified artist must not remove the other with the same name
        RecentSearchPreferences.removeRecentEntry(app, artistEntries[0])
        val afterArtistRemove = RecentSearchPreferences.getRecentSearchEntries(app)
        assertEquals(listOf("UC2222222222222222222222"), afterArtistRemove.map { it.entityId })

        // 3. Albums: cross-provider match requires matching title, non-blank artist, year, and edition
        RecentSearchPreferences.clearRecentSearches(app)
        fun albumEntry(
            id: String, title: String, artist: String, year: String,
            provider: com.example.data.repository.CatalogProvider, image: String = ""
        ) = com.example.search.RecentSearchEntry.fromDestination(
            com.example.data.repository.CatalogDestination.Album(
                com.example.data.repository.CatalogAlbum(
                    id = id, title = title,
                    artists = if (artist.isBlank()) emptyList() else listOf(com.example.data.repository.CatalogArtist("", artist)),
                    image = image, year = year, provider = provider
                )
            )
        )!!
        val ytAlbum = albumEntry("MPREb_111", "Aashiqui 2", "Mithoon", "2013", com.example.data.repository.CatalogProvider.YOUTUBE_MUSIC, "https://img/album.jpg")
        val saavnAlbum = albumEntry("OLAK5uy_222", "Aashiqui 2", "Mithoon", "2013", com.example.data.repository.CatalogProvider.JIOSAAVN, "")
        val otherArtistAlbum = albumEntry("MPREb_333", "Aashiqui 2", "Other Artist", "2013", com.example.data.repository.CatalogProvider.JIOSAAVN)
        val missingArtistAlbum = albumEntry("MPREb_444", "Aashiqui 2", "", "2013", com.example.data.repository.CatalogProvider.JIOSAAVN)
        val differentYearAlbum = albumEntry("MPREb_555", "Aashiqui 2", "Mithoon", "2020", com.example.data.repository.CatalogProvider.JIOSAAVN)
        val deluxeAlbum = albumEntry("MPREb_666", "Aashiqui 2 (Deluxe)", "Mithoon", "2013", com.example.data.repository.CatalogProvider.JIOSAAVN)
        val sameProviderOtherId = albumEntry("MPREb_777", "Aashiqui 2", "Mithoon", "2013", com.example.data.repository.CatalogProvider.YOUTUBE_MUSIC)

        listOf(ytAlbum, otherArtistAlbum, missingArtistAlbum, differentYearAlbum, deluxeAlbum)
            .forEach { RecentSearchPreferences.addRecentEntry(app, it) }
        RecentSearchPreferences.addRecentEntry(app, saavnAlbum)

        val albumEntries = RecentSearchPreferences.getRecentSearchEntries(app)
        assertEquals(5, albumEntries.size)
        assertEquals("OLAK5uy_222", albumEntries.first().entityId)
        assertEquals("https://img/album.jpg", albumEntries.first().artworkUrl)
        assertEquals("2013", albumEntries.first().year)
        assertTrue(albumEntries.none { it.entityId == "MPREb_111" })

        // Ambiguous: two distinct YouTube Music album IDs sharing title/artist/year remain separate
        RecentSearchPreferences.clearRecentSearches(app)
        RecentSearchPreferences.addRecentEntry(app, ytAlbum)
        RecentSearchPreferences.addRecentEntry(app, sameProviderOtherId)
        RecentSearchPreferences.addRecentEntry(app, saavnAlbum)
        assertEquals(3, RecentSearchPreferences.getRecentSearchEntries(app).size)

        // 4. Playlists: different IDs with identical title and provider must remain separate
        RecentSearchPreferences.clearRecentSearches(app)
        val playlist1 = com.example.search.RecentSearchEntry.fromDestination(
            com.example.data.repository.CatalogDestination.Playlist(
                com.example.data.repository.CatalogPlaylist("PL_1", "Late Night", "https://img/p1.jpg")
            )
        )!!
        val playlist2 = com.example.search.RecentSearchEntry.fromDestination(
            com.example.data.repository.CatalogDestination.Playlist(
                com.example.data.repository.CatalogPlaylist("PL_2", "Late Night", "https://img/p2.jpg")
            )
        )!!
        RecentSearchPreferences.addRecentEntry(app, playlist1)
        RecentSearchPreferences.addRecentEntry(app, playlist2)
        assertEquals(2, RecentSearchPreferences.getRecentSearchEntries(app).size)
        RecentSearchPreferences.removeRecentEntry(app, playlist1)
        assertEquals(listOf("PL_2"), RecentSearchPreferences.getRecentSearchEntries(app).map { it.entityId })

        // 5. Restoring persisted JSON retains distinct entities and merges genuine duplicates preserving artwork
        val restoredJson = JSONArray()
            .put(org.json.JSONObject().put("type", "ARTIST").put("title", "Same Name").put("entityId", "UC1111111111111111111111").put("provider", "YOUTUBE_MUSIC"))
            .put(org.json.JSONObject().put("type", "ARTIST").put("title", "Same Name").put("entityId", "UC2222222222222222222222").put("provider", "YOUTUBE_MUSIC"))
            .put(org.json.JSONObject().put("type", "ALBUM").put("title", "Echoes").put("artistName", "Artist X").put("year", "2022").put("entityId", "J_1").put("provider", "JIOSAAVN").put("artworkUrl", ""))
            .put(org.json.JSONObject().put("type", "ALBUM").put("title", "Echoes").put("artistName", "Artist X").put("year", "2022").put("entityId", "Y_1").put("provider", "YOUTUBE_MUSIC").put("artworkUrl", "https://img/echoes.jpg"))
            .toString()
        val parsed = RecentSearchPreferences.parseEntriesJson(restoredJson)
        assertEquals(3, parsed.size)
        assertEquals("https://img/echoes.jpg", parsed.first { it.type == com.example.search.RecentSearchEntryType.ALBUM }.artworkUrl)
    }
}
