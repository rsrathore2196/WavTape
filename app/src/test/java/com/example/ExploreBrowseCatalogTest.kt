package com.example

import android.app.Application
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.cache.RecommendationCache
import com.example.data.cache.RecommendationCacheDatabase
import com.example.data.model.MusicTrack
import com.example.data.remote.YouTubeExploreParser
import com.example.data.repository.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ExploreBrowseCatalogTest {
    @org.junit.Before fun isolateApplicationOwnedCache() {
        // Robolectric gives each case a different files directory; the process
        // singleton must not keep a previous case's database context.
        val field = RecommendationCache::class.java.getDeclaredField("instance").apply { isAccessible = true }
        (field.get(null) as? RecommendationCache)?.let { previous ->
            (previous.javaClass.getDeclaredField("scope").apply { isAccessible = true }.get(previous) as CoroutineScope).cancel()
            val database = previous.javaClass.getDeclaredField("database\$delegate").apply { isAccessible = true }.get(previous) as Lazy<*>
            if (database.isInitialized()) (database.value as RecommendationCacheDatabase).close()
        }
        field.set(null, null)
    }

    @Test fun albumPlaybackUsesTheExactReleaseCoverOnEveryPageWithoutAdditionalLookups() = runBlocking {
        var calls = 0
        val repository = CatalogRepository(browseLoader = { _, _, token, _, _ ->
            calls++
            page(if (token == null) "abcdefghijk" else "bcdefghijkl", if (token == null) "next" else null)
        })
        val cover = "https://lh3.googleusercontent.com/exact-release=w544-h544-l90-rj"
        val album = CatalogAlbum("MPRErelease", "Release", emptyList(), cover, "2026", CatalogProvider.YOUTUBE_MUSIC)
        val first = repository.albumSongs(album)
        val second = repository.albumSongs(album, first.browseContinuation)
        assertEquals(cover, first.tracks.single().coverUrl)
        assertEquals(cover, second.tracks.single().coverUrl)
        assertEquals("yt_abcdefghijk", first.tracks.single().id)
        assertEquals(2, calls)
        assertEquals(first, repository.albumSongs(album))
        assertEquals(2, calls)
        assertTrue(repository.albumSongs(album.copy(image = "")).tracks.single().coverUrl.contains("abcdefghijk"))
    }

    @Test fun artistRowThumbnailsUseTheLargestProviderImageRegardlessOfArrayOrder() {
        val row = song("abcdefghijk").getJSONObject("playlistVideoRenderer")
        row.put("thumbnailRenderer", JSONObject().put("musicThumbnailRenderer", JSONObject().put("thumbnail",
            JSONObject().put("thumbnails", JSONArray()
                .put(JSONObject().put("url", "https://lh3.googleusercontent.com/cover=w544-h544").put("width", 544))
                .put(JSONObject().put("url", "https://lh3.googleusercontent.com/cover=w60-h60").put("width", 60))))))
        val track = com.example.data.remote.YouTubeMusicApiService.parseAnyRenderer(JSONObject().put("playlistVideoRenderer", row))!!
        assertEquals("https://lh3.googleusercontent.com/cover=w544-h544", track.coverUrl)
    }
    private fun label(value: String) = JSONObject().put("runs", JSONArray().put(JSONObject().put("text", value)))
    private fun button(name: String, id: String, params: String) = JSONObject().put("musicNavigationButtonRenderer",
        JSONObject().put("buttonText", label(name)).put("clickCommand", JSONObject().put("browseEndpoint",
            JSONObject().put("browseId", id).put("params", params))))
    private fun grid(name: String, vararg rows: JSONObject) = JSONObject().put("gridRenderer", JSONObject()
        .put("header", JSONObject().put("gridHeaderRenderer", JSONObject().put("title", label(name))))
        .put("items", JSONArray(rows.toList())))
    private fun categories(vararg groups: JSONObject) = JSONObject().put("contents", JSONObject()
        .put("singleColumnBrowseResultsRenderer", JSONObject().put("tabs", JSONArray().put(JSONObject()
            .put("tabRenderer", JSONObject().put("content", JSONObject().put("sectionListRenderer",
                JSONObject().put("contents", JSONArray(groups.toList()))))))))).toString()
    private fun collection(name: String, id: String, params: String, type: String): JSONObject = JSONObject()
        .put("musicTwoRowItemRenderer", JSONObject().put("title", label(name))
            .put("navigationEndpoint", JSONObject().put("browseEndpoint", JSONObject().put("browseId", id)
                .put("params", params).put("browseEndpointContextSupportedConfigs", JSONObject()
                    .put("browseEndpointContextMusicConfig", JSONObject().put("pageType", type))))))
    private fun song(id: String, name: String = "Song") = JSONObject().put("playlistVideoRenderer", JSONObject()
        .put("videoId", id).put("title", label(name)).put("shortBylineText", label("Artist"))
        .put("lengthSeconds", "180"))
    private fun page(id: String, token: String?): String = JSONObject().put("contents", JSONObject()
        .put("musicPlaylistShelfRenderer", JSONObject().put("contents", JSONArray().put(song(id))).apply {
            token?.let { put("continuations", JSONArray().put(JSONObject()
                .put("nextContinuationData", JSONObject().put("continuation", it)))) }
        })).toString()

    @Test fun mixedSearchKeepsRelatedProviderAlbumsAndOnlyRealArtistBrowseRows() {
        val root = JSONObject(categories(grid("Related results",
            collection("A soundtrack", "MPRErelease", "album-params", "MUSIC_PAGE_TYPE_ALBUM"),
            collection("Lead Performer", "UCperformer", "", "MUSIC_PAGE_TYPE_ARTIST"),
            collection("Unrelated channel", "UCchannel", "", "MUSIC_PAGE_TYPE_USER_CHANNEL"),
            collection("Playlist", "VLplaylist", "", "MUSIC_PAGE_TYPE_PLAYLIST")
        )))
        val page = YouTubeExploreParser.searchEntities(root)
        assertEquals("A soundtrack", page.albums.single().title)
        assertEquals("album-params", page.albums.single().browseParams)
        assertEquals("Lead Performer", page.artists.single().name)
        assertTrue(page.playlists.isEmpty())
    }

    @Test fun mixedSearchUsesVerifiedArtistAndAlbumDestinationsLinkedFromSongs() {
        val recording = JSONObject().put("musicResponsiveListItemRenderer", JSONObject()
            .put("playlistItemData", JSONObject().put("videoId", "abcdefghijk"))
            .put("flexColumns", JSONArray()
                .put(flexColumn(runText("Matched song")))
                .put(flexColumn(runText("Credited artist", "UCcredited", "MUSIC_PAGE_TYPE_ARTIST"),
                    runText("Album title", "MPREalbum", "MUSIC_PAGE_TYPE_ALBUM"),
                    runText("Uploader", "UCuploader", "MUSIC_PAGE_TYPE_USER_CHANNEL")))))
        val result = YouTubeExploreParser.searchEntities(JSONObject(categories(grid("Songs", recording))))
        assertEquals(listOf("UCcredited"), result.artists.map { it.id })
        assertEquals(listOf("MPREalbum"), result.albums.map { it.id })
    }

    @Test fun startupCategoryRestoreUsesOnlyExistingCacheAndNeverInvokesBrowseOnAMiss() = runBlocking {
        var calls = 0
        val repository = CatalogRepository(browseLoader = { _, _, _, _, _ ->
            calls++; categories(grid("Genres", button("Rock", "FEmusic_rock", "rock")))
        })
        assertTrue(repository.cachedExploreCategories("US", "en").isEmpty())
        assertEquals(0, calls)
        val fetched = repository.exploreCategories("US", "en")
        assertEquals(1, calls)
        assertEquals(fetched, repository.cachedExploreCategories("US", "en"))
        assertTrue(repository.cachedExploreCategories("IN", "hi").isEmpty())
        assertEquals(1, calls)
    }

    @Test fun categoryIndexPreservesOpaqueEndpointsAndDropsOnlyDuplicateShortcuts() {
        val root = JSONObject(categories(
            grid("For you", button("Focus", "FEmusic_mood", "focus")),
            grid("Moods", button("Focus", "FEmusic_mood", "focus"), button("Workout", "FEmusic_mood", "workout")),
            grid("Genres", button("Jazz", "FEmusic_genre", "jazz"), button("Pop", "FEmusic_genre", "pop"))))
        val result = YouTubeExploreParser.categories(root)
        assertEquals(listOf("Focus", "Workout", "Jazz", "Pop"), result.map { it.title })
        assertEquals(4, result.map { it.key }.distinct().size)
        assertEquals(listOf("focus", "workout", "jazz", "pop"), result.map { it.params })
        assertEquals(ExploreCategoryKind.MOOD, result.first().kind)
        assertEquals(ExploreCategoryKind.GENRE, result.last().kind)
        assertEquals(result, YouTubeExploreParser.decodeCategories(YouTubeExploreParser.encodeCategories(result)))
    }

    @Test fun excludedGenresAreFilteredAndDanceElectronicIsRenamed() {
        val root = JSONObject(categories(
            grid("Genres",
                button("Carnatic Classical", "FEmusic_carnatic", "carnatic"),
                button("Country & Americana", "FEmusic_country", "country"),
                button("Hindustani Classical", "FEmusic_hindustani", "hindustani"),
                button("Indie & Alternative", "FEmusic_indie", "indie"),
                button("Reggae & Caribbean", "FEmusic_reggae", "reggae"),
                button("R&B & Soul", "FEmusic_rnb_soul", "rnb-soul"),
                button("Dance & Electronic", "FEmusic_dance", "dance"),
                button("Rock", "FEmusic_rock", "rock")
            )
        ))
        val result = YouTubeExploreParser.categories(root)
        assertEquals(listOf("Dance", "Rock"), result.map { it.title })
        assertEquals("FEmusic_dance", result.first().browseId)
        assertEquals("dance", result.first().params)
    }
    @Test fun anOlderCachedIndexCannotRestoreTheRemovedRnbSoulGenre() {
        val cached = listOf(ExploreCategory("R&B & soul", "removed", null, ExploreCategoryKind.GENRE),
            ExploreCategory("Pop", "pop", null, ExploreCategoryKind.GENRE))
        assertEquals(listOf("Pop"), YouTubeExploreParser.decodeCategories(YouTubeExploreParser.encodeCategories(cached)).map { it.title })
        assertTrue(YouTubeExploreParser.isExcludedGenre("R&amp;B &amp; Soul"))
        assertFalse(YouTubeExploreParser.isExcludedGenre("Jazz"))
    }

    @Test fun categoryCollectionsKeepTheirProviderAndParametersWithoutResolvingAudio() {
        val root = JSONObject().put("contents", JSONObject().put("sectionListRenderer", JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("musicCarouselShelfRenderer", JSONObject()
                .put("contents", JSONArray()
                    .put(collection("Jazz Essentials", "VLjazz", "playlist-params", "MUSIC_PAGE_TYPE_PLAYLIST"))
                    .put(collection("Jazz Album", "MPREb_jazz", "album-params", "MUSIC_PAGE_TYPE_ALBUM"))
                    .put(song("abcdefghijk"))))))))
        val result = YouTubeExploreParser.page(root, "IN", "hi")
        assertEquals("VLjazz", result.playlists.single().id)
        assertEquals("playlist-params", result.playlists.single().browseParams)
        assertEquals(CatalogProvider.YOUTUBE_MUSIC, result.playlists.single().provider)
        assertEquals("album-params", result.albums.single().browseParams)
        assertEquals("IN", result.albums.single().countryCode)
        assertEquals("hi", result.albums.single().languageCode)
        assertEquals("", result.tracks.single().audioUrl)
        assertEquals(0, result.tracks.single().bitrateKbps)
        val restored = YouTubeExploreParser.decodePage(YouTubeExploreParser.encodePage(result), "IN", "hi")
        assertEquals(result, restored)
        assertNotEquals(CatalogDestination.Playlist(result.playlists.single()).key,
            CatalogDestination.Playlist(CatalogPlaylist("VLjazz", "Jazz Essentials", "")).key)
    }

    @Test fun exploreFollowsAGridContinuationForMissingTracksAndAlbums() = runBlocking {
        val requests = mutableListOf<List<String?>>()
        val cursor = JSONObject().put("continuationItemRenderer", JSONObject().put("continuationEndpoint",
            JSONObject().put("continuationCommand", JSONObject().put("token", "opaque-grid-token"))))
        val first = JSONObject().put("contents", grid("Playlists",
            collection("Jazz Essentials", "VLjazz", "playlist-params", "MUSIC_PAGE_TYPE_PLAYLIST"), cursor)).toString()
        val continuation = JSONObject().put("continuationContents", JSONObject().put("gridContinuation",
            JSONObject().put("items", JSONArray()
                .put(song("abcdefghijk", "Jazz Recording"))
                .put(collection("Jazz Album", "MPREjazz", "album-params", "MUSIC_PAGE_TYPE_ALBUM"))
                .put(cursor)))).toString()
        val repository = CatalogRepository(browseLoader = { id, params, token, country, language ->
            requests.add(listOf(id, params, token, country, language))
            if (token == null) first else continuation
        })
        val category = ExploreCategory("Jazz", "FEmusic_genre", "opaque-jazz", ExploreCategoryKind.GENRE)
        val result = repository.exploreCategory(category, "IN", "hi", fillMissingShelves = true)
        assertEquals(listOf("yt_abcdefghijk"), result.tracks.map { it.id })
        assertEquals("album-params", result.albums.single().browseParams)
        assertEquals("VLjazz", result.playlists.single().id)
        assertNull(result.browseContinuation)
        assertEquals(listOf(
            listOf("FEmusic_genre", "opaque-jazz", null, "IN", "hi"),
            listOf("FEmusic_genre", "opaque-jazz", "opaque-grid-token", "IN", "hi")
        ), requests)
        assertEquals(result, repository.exploreCategory(category, "IN", "hi", fillMissingShelves = true))
        assertEquals(2, requests.size)
    }

    @Test fun exploreUsesTheGenresOwnShelfLinksAndPlaylistAlbumCredits() = runBlocking {
        val requests = mutableListOf<Pair<String, String?>>()
        val playlist = collection("Jazz Essentials", "VLjazz", "playlist-params", "MUSIC_PAGE_TYPE_PLAYLIST")
        val more = JSONObject().put("bottomEndpoint", JSONObject().put("browseEndpoint", JSONObject()
            .put("browseId", "FEmusic_genre_songs").put("params", "songs-params")))
        val initial = JSONObject().put("contents", JSONObject().put("sectionListRenderer",
            JSONObject().put("contents", JSONArray().put(playlist).put(JSONObject().put("musicShelfRenderer", more)))))
        val row = JSONObject().put("musicResponsiveListItemRenderer", JSONObject()
            .put("playlistItemData", JSONObject().put("videoId", "bcdefghijkl"))
            .put("flexColumns", JSONArray().put(flexColumn(runText("Official playlist track")))
                .put(flexColumn(runText("Jazz Artist", "UCjazz", "MUSIC_PAGE_TYPE_ARTIST"),
                    runText(" • "), runText("Linked Jazz Album", "MPREjazz", "MUSIC_PAGE_TYPE_ALBUM")))))
        val repository = CatalogRepository(browseLoader = { id, params, _, _, _ ->
            requests.add(id to params)
            when (id) {
                "FEmusic_genre" -> initial.toString()
                "FEmusic_genre_songs" -> page("abcdefghijk", null)
                "VLjazz" -> JSONObject().put("contents", JSONObject().put("musicPlaylistShelfRenderer",
                    JSONObject().put("contents", JSONArray().put(row)))).toString()
                else -> error("Unexpected genre request: $id")
            }
        })
        val result = repository.exploreCategory(ExploreCategory("Jazz", "FEmusic_genre"), fillMissingShelves = true)
        assertEquals(listOf("yt_abcdefghijk", "yt_bcdefghijkl"), result.tracks.map { it.id })
        assertTrue(result.tracks.all { it.audioUrl.isEmpty() })
        assertEquals("MPREjazz", result.albums.single().id)
        assertEquals("Linked Jazz Album", result.albums.single().title)
        assertEquals(listOf("FEmusic_genre" to null, "FEmusic_genre_songs" to "songs-params", "VLjazz" to "playlist-params"), requests)
    }

    @Test fun exploreRefreshRequestsOnlyOnePlaylistWhenBothIdFormsAppear() = runBlocking {
        val requests = mutableListOf<Pair<String, String?>>()
        val playlist = collection("Jazz Essentials", "VLjazz", "playlist-params", "MUSIC_PAGE_TYPE_PLAYLIST")
        val alias = collection("Jazz Essentials", "jazz", "playlist-params", "MUSIC_PAGE_TYPE_PLAYLIST")
        val initial = JSONObject().put("contents", JSONObject().put("sectionListRenderer",
            JSONObject().put("contents", JSONArray().put(playlist).put(alias))))
        val repository = CatalogRepository(browseLoader = { id, params, _, _, _ ->
            requests += id to params
            if (id == "FEmusic_genre") initial.toString() else page("abcdefghijk", null)
        })
        val result = repository.exploreCategory(ExploreCategory("Jazz", "FEmusic_genre"),
            forceRefresh = true, fillMissingShelves = true)
        assertEquals(listOf("yt_abcdefghijk"), result.tracks.map { it.id })
        assertEquals(listOf("FEmusic_genre" to null, "VLjazz" to "playlist-params"), requests)
    }

    @Test fun exploreKeepsItsContinuationWhenAFillRequestFails() = runBlocking {
        val cursor = JSONObject().put("continuationItemRenderer", JSONObject().put("continuationEndpoint",
            JSONObject().put("continuationCommand", JSONObject().put("token", "retry-cursor"))))
        val first = JSONObject().put("contents", grid("Songs", song("abcdefghijk"), cursor)).toString()
        val repository = CatalogRepository(browseLoader = { _, _, token, _, _ ->
            if (token == null) first else throw IOException("Temporary failure")
        })
        val result = repository.exploreCategory(ExploreCategory("Jazz", "FEmusic_genre"), fillMissingShelves = true)
        assertEquals(listOf("yt_abcdefghijk"), result.tracks.map { it.id })
        assertEquals("retry-cursor", result.browseContinuation?.token)
    }

    @Test fun youtubeCollectionsLoadOnePageAtATimeWithImmutableProgressAndLoopProtection() = runBlocking {
        val calls = mutableListOf<List<String?>>()
        val repository = CatalogRepository(browseLoader = { id, params, token, country, language ->
            assertNotEquals(Looper.getMainLooper(), Looper.myLooper())
            calls.add(listOf(id, params, token, country, language))
            when (token) {
                null -> page("abcdefghijk", "next-a")
                "next-a" -> page("bcdefghijkl", "next-b")
                else -> page("cdefghijklm", "next-a")
            }
        })
        val selected = CatalogPlaylist("VLexact", "Exact playlist", "", CatalogProvider.YOUTUBE_MUSIC,
            "opaque-params", "IN", "hi")
        val first = repository.playlistSongs(selected, 1)
        assertEquals(1, calls.size)
        assertEquals(2, first.nextPage)
        assertEquals(2, first.browseContinuation!!.page)
        val second = repository.playlistSongs(selected, 2, first.browseContinuation)
        assertEquals(3, second.nextPage)
        assertEquals(listOf("VLexact", "opaque-params", "next-a", "IN", "hi"), calls[1])
        val last = repository.playlistSongs(selected, 3, second.browseContinuation)
        assertNull(last.nextPage)
        assertNull(last.browseContinuation)
        assertEquals(3, calls.size)
        // Reusing a cursor is safe and reuses its exact cached response; it doesn't advance a hidden iterator.
        assertEquals(second, repository.playlistSongs(selected, 2, first.browseContinuation))
        assertEquals(3, calls.size)
    }

    @Test fun wrongCollectionCursorCannotBeUsedAndAlbumRoutingBypassesTheOtherCatalog() = runBlocking {
        val calls = AtomicInteger()
        val repository = CatalogRepository(browseLoader = { id, params, _, _, _ ->
            calls.incrementAndGet(); assertEquals("MPREb_exact", id); assertEquals("album-p", params)
            page("abcdefghijk", "next")
        })
        val album = CatalogAlbum("MPREb_exact", "Album", emptyList(), "", "", CatalogProvider.YOUTUBE_MUSIC, "album-p")
        val result = repository.albumSongs(album)
        assertEquals("yt_abcdefghijk", result.tracks.single().id)
        try {
            repository.albumSongs(album, result.browseContinuation!!.copy(browseId = "another-album"))
            fail("A cursor must remain bound to its original collection")
        } catch (_: IOException) { }
        assertEquals(1, calls.get())
    }

    @Test fun matchingCategoryRequestsShareTheNetworkAndLocaleKeysRemainIndependent() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val body = categories(grid("Genres", button("Pop", "FEmusic_genre", "pop")))
        val repository = CatalogRepository(browseLoader = { id, _, _, _, _ ->
            assertEquals("FEmusic_moods_and_genres", id)
            calls.incrementAndGet(); entered.complete(Unit); release.await(); body
        })
        val first = async { repository.exploreCategories("IN", "en") }
        withTimeout(3000) { entered.await() }
        val second = async { repository.exploreCategories("IN", "en") }
        release.complete(Unit)
        assertEquals(first.await(), second.await())
        assertEquals(1, calls.get())
        repository.exploreCategories("US", "en")
        repository.exploreCategories("IN", "hi")
        assertEquals(3, calls.get())
    }

    @Test fun temporaryFailureIsNotSavedAsAnEmptyCategoryIndex() = runBlocking {
        val calls = AtomicInteger()
        val repository = CatalogRepository(browseLoader = { _, _, _, _, _ ->
            if (calls.incrementAndGet() == 1) throw IOException("Temporary timeout")
            categories(grid("Genres", button("Pop", "FEmusic_genre", "pop")))
        })
        try { repository.exploreCategories(); fail("The first failure should propagate") } catch (_: IOException) { }
        assertEquals("Pop", repository.exploreCategories().single().title)
        assertEquals(2, calls.get())
    }

    @Test fun aRecreatedBrowserRestoresTheCompleteCategoryIndexFromDiskWithoutAnotherRequest() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val body = categories(grid("Genres", button("Jazz", "FEmusic_jazz", "jazz"),
            button("Rock", "FEmusic_rock", "rock"), button("Dance", "FEmusic_dance", "dance")))
        val first = CatalogRepository(context, browseLoader = { _, _, _, _, _ ->
            assertNotEquals(Looper.getMainLooper(), Looper.myLooper())
            body
        }).exploreCategories("NZ", "en")
        assertEquals(listOf("Jazz", "Rock", "Dance"), first.map { it.title })
        // The checkpoint is acknowledged, so clearing the shared memory cache
        // forces the recreated browser through the persisted catalogue record.
        val cache = RecommendationCache.get(context)
        (RecommendationCache::class.java.getDeclaredField("memory").apply { isAccessible = true }
            .get(cache) as android.util.LruCache<*, *>).evictAll()
        var networkRequests = 0
        val restored = CatalogRepository(context, browseLoader = { _, _, _, _, _ ->
            networkRequests++
            throw IOException("Offline")
        }).exploreCategories("NZ", "en")
        assertEquals(first, restored)
        assertEquals(0, networkRequests)
    }

    @Test fun metadataCheckpointUsesExistingPersistentCacheWithoutChangingTrackDecodingLimits() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val cache = RecommendationCache.get(context)
        val key = "explore-test-checkpoint"
        cache.putBody(key, "category metadata", 60000, checkpoint = true)
        val database = Room.databaseBuilder(context, RecommendationCacheDatabase::class.java, "recommendation_cache.db").build()
        try { assertEquals("category metadata", database.entries().get(key)?.body) } finally { database.close() }
        val many = (1..100).map { MusicTrack("yt_$it", "Song $it", "Artist", "Album", 1, "", "") }
        val page = CatalogPage(tracks = many)
        assertEquals(100, YouTubeExploreParser.decodePage(YouTubeExploreParser.encodePage(page), "US", "en").tracks.size)
    }

    private fun flexColumn(vararg runs: JSONObject) = JSONObject().put(
        "musicResponsiveListItemFlexColumnRenderer",
        JSONObject().put("text", JSONObject().put("runs", JSONArray(runs.toList())))
    )

    private fun runText(text: String, browseId: String? = null, pageType: String? = null): JSONObject =
        JSONObject().put("text", text).apply {
            if (browseId != null || pageType != null) {
                val browse = JSONObject().apply {
                    if (browseId != null) put("browseId", browseId)
                    if (pageType != null) {
                        put("browseEndpointContextSupportedConfigs", JSONObject().put(
                            "browseEndpointContextMusicConfig", JSONObject().put("pageType", pageType)
                        ))
                    }
                }
                put("navigationEndpoint", JSONObject().put("browseEndpoint", browse))
            }
        }

    @Test fun youtubeAlbumTracksInheritHeaderAndReleaseArtistsWhenRowsOmitSingers() = runBlocking {
        val albumRowWithoutArtist = JSONObject().put("musicResponsiveListItemRenderer", JSONObject()
            .put("playlistItemData", JSONObject().put("videoId", "abcdefghijk"))
            .put("flexColumns", JSONArray()
                .put(flexColumn(runText("Opening Track")))
                .put(flexColumn(runText("12M plays")))))
        val albumRowEmptySubtitle = JSONObject().put("musicResponsiveListItemRenderer", JSONObject()
            .put("playlistItemData", JSONObject().put("videoId", "bcdefghijkl"))
            .put("flexColumns", JSONArray()
                .put(flexColumn(runText("Second Track")))
                .put(flexColumn())))
        val header = JSONObject().put("musicResponsiveHeaderRenderer", JSONObject()
            .put("title", label("Midnight Album"))
            .put("subtitle", JSONObject().put("runs", JSONArray()
                .put(runText("Album")).put(runText(" • ")).put(runText("2025"))))
            .put("straplineTextOne", JSONObject().put("runs", JSONArray()
                .put(runText("Arijit Singh", "UCarijit001", "MUSIC_PAGE_TYPE_ARTIST")))))
        val albumResponse = JSONObject().put("contents", JSONObject().put("twoColumnBrowseResultsRenderer", JSONObject()
            .put("tabs", JSONArray().put(JSONObject().put("tabRenderer", JSONObject().put("content",
                JSONObject().put("sectionListRenderer", JSONObject().put("contents", JSONArray().put(header)))))))
            .put("secondaryContents", JSONObject().put("sectionListRenderer", JSONObject().put("contents", JSONArray()
                .put(JSONObject().put("musicShelfRenderer", JSONObject().put("contents", JSONArray()
                    .put(albumRowWithoutArtist).put(albumRowEmptySubtitle)))))))))

        val parsed = YouTubeExploreParser.page(albumResponse, "IN", "en", collectionOnly = true, isAlbumCollection = true)
        assertEquals(2, parsed.tracks.size)
        assertEquals("Arijit Singh", parsed.tracks[0].artist)
        assertEquals(listOf("Arijit Singh"), parsed.tracks[0].primaryArtists)
        assertEquals("Arijit Singh", parsed.tracks[1].artist)
        assertEquals(listOf("Arijit Singh"), parsed.tracks[1].primaryArtists)

        // Continuation pages have no header; repository falls back to selected.artists from the shelf card.
        val continuationResponse = JSONObject().put("continuationContents", JSONObject()
            .put("musicShelfContinuation", JSONObject().put("contents", JSONArray().put(albumRowEmptySubtitle)))).toString()
        val repository = CatalogRepository(browseLoader = { _, _, _, _, _ -> continuationResponse })
        val shelfCard = JSONObject()
            .put("title", label("Midnight Album"))
            .put("subtitle", JSONObject().put("runs", JSONArray()
                .put(runText("Album")).put(runText(" • ")).put(runText("Shreya Ghoshal"))))
            .put("navigationEndpoint", JSONObject().put("browseEndpoint", JSONObject()
                .put("browseId", "MPREb_midnight")
                .put("browseEndpointContextSupportedConfigs", JSONObject()
                    .put("browseEndpointContextMusicConfig", JSONObject().put("pageType", "MUSIC_PAGE_TYPE_ALBUM")))))
        val destination = YouTubeExploreParser.collection(shelfCard, "IN", "en") as CatalogDestination.Album
        assertEquals(listOf("Shreya Ghoshal"), destination.album.artists.map { it.name })
        val continued = repository.albumSongs(destination.album)
        assertEquals("Shreya Ghoshal", continued.tracks.single().artist)
    }

    @Test fun youtubePlaylistRowsExtractUnlinkedSingersWithoutPromotingMetadataOrCurators() {
        val unlinkedSingle = JSONObject().put("musicResponsiveListItemRenderer", JSONObject()
            .put("playlistItemData", JSONObject().put("videoId", "abcdefghijk"))
            .put("flexColumns", JSONArray()
                .put(flexColumn(runText("Track One")))
                .put(flexColumn(runText("Song"), runText(" • "), runText("Diljit Dosanjh"), runText(" • "), runText("3:45")))))
        val mixedCollaborators = JSONObject().put("musicResponsiveListItemRenderer", JSONObject()
            .put("playlistItemData", JSONObject().put("videoId", "bcdefghijkl"))
            .put("flexColumns", JSONArray()
                .put(flexColumn(runText("Track Two")))
                .put(flexColumn(
                    runText("Pritam", "UCpritam01", "MUSIC_PAGE_TYPE_ARTIST"),
                    runText(", "),
                    runText("Shilpa Rao"),
                    runText(" • "),
                    runText("Album Title", "MPREb_123", "MUSIC_PAGE_TYPE_ALBUM")
                ))))
        val playsOnlyRow = JSONObject().put("musicResponsiveListItemRenderer", JSONObject()
            .put("playlistItemData", JSONObject().put("videoId", "cdefghijklm"))
            .put("flexColumns", JSONArray()
                .put(flexColumn(runText("Track Three")))
                .put(flexColumn(runText("25M plays")))))
        val playlistHeader = JSONObject().put("musicResponsiveHeaderRenderer", JSONObject()
            .put("title", label("Top Hits Playlist"))
            .put("subtitle", JSONObject().put("runs", JSONArray().put(runText("Playlist")).put(runText(" • ")).put(runText("2026"))))
            .put("straplineTextOne", JSONObject().put("runs", JSONArray().put(runText("Curator Channel", "UCcurator", "MUSIC_PAGE_TYPE_USER_CHANNEL")))))
        val playlistResponse = JSONObject().put("contents", JSONObject().put("twoColumnBrowseResultsRenderer", JSONObject()
            .put("tabs", JSONArray().put(JSONObject().put("tabRenderer", JSONObject().put("content",
                JSONObject().put("sectionListRenderer", JSONObject().put("contents", JSONArray().put(playlistHeader)))))))
            .put("secondaryContents", JSONObject().put("sectionListRenderer", JSONObject().put("contents", JSONArray()
                .put(JSONObject().put("musicPlaylistShelfRenderer", JSONObject().put("contents", JSONArray()
                    .put(unlinkedSingle).put(mixedCollaborators).put(playsOnlyRow)))))))))

        val parsed = YouTubeExploreParser.page(playlistResponse, "IN", "en", collectionOnly = true, isAlbumCollection = false)
        assertEquals(3, parsed.tracks.size)
        assertEquals("Diljit Dosanjh", parsed.tracks[0].artist)
        assertTrue(parsed.tracks[0].primaryArtists.isEmpty())
        assertEquals("Pritam, Shilpa Rao", parsed.tracks[1].artist)
        assertEquals(listOf("Pritam"), parsed.tracks[1].primaryArtists)
        assertEquals(listOf("Pritam", "Shilpa Rao"),
            com.example.recommendation.HomeRecommendationPolicy.listeningArtists(parsed.tracks[1], parsed.tracks[1]))
        // A playlist track with only play count must NOT inherit the playlist curator or show "25M plays".
        assertEquals("Unknown", parsed.tracks[2].artist)
    }
}
