package com.example.assistant

import com.example.data.local.ListeningEventEntity
import com.example.data.local.ListeningTotal
import com.example.data.model.MusicTrack
import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.repository.ListeningSummary
import com.example.data.repository.PulseDiscoveryHistory
import com.example.data.repository.PulseHistory
import com.example.data.repository.PulseRows
import com.example.data.repository.PulseWindow
import com.example.recommendation.HomeRecommendationPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.roundToInt

internal enum class PulseIdentity(val title: String, val description: String) {
    VARIETY("The Genre Explorer", "Your listening spans several tagged genres and a wide range of artists."),
    ARTISTS("The Sound Adventurer", "You spread your listening across a wide range of artists."),
    REPEAT("The Repeat Enthusiast", "Returning to familiar recordings is a strong part of your listening."),
    GENRE("The Genre Loyalist", "One genre accounts for much of your listening with known genre tags."),
    BALANCED("The Mix Curator", "Your listening includes both familiar recordings and a range of artists."),
    DEVELOPING("A Sound in the Making", "Your musical identity will become clearer as you listen.")
}

internal data class PulseGenre(val name: String, val millis: Long)
internal data class PulseComparison(val before: PulseWindow, val now: PulseWindow,
    val previousMillis: Long, val currentMillis: Long, val previousArtists: Int, val currentArtists: Int,
    val firstHeard: List<String>, val returning: List<String>, val previousGenre: String?, val currentGenre: String?)

internal data class PulseFacts(val summary: ListeningSummary, val repeatPlays: Long, val genres: List<PulseGenre>,
    val taggedPlays: Int, val measuredPlays: Int, val completionPercent: Int?, val skipPercent: Int?,
    val identity: PulseIdentity, val evolution: PulseComparison?) {
    val hasHistory get() = summary.millis > 0 || summary.plays > 0
    val canInterpret get() = summary.plays >= 3

    fun insightInput(language: String): JSONObject = JSONObject()
        .put("response_language", language)
        .put("minutes_listened", summary.millis / 60_000)
        .put("qualified_plays", summary.plays)
        .put("distinct_recordings", summary.songCount)
        .put("distinct_artists", summary.artistCount)
        .put("repeat_plays", repeatPlays)
        .put("tagged_genres", JSONArray(genres.take(5).map { it.name }))
        .put("musical_identity", identity.name)
        .put("top_public_recordings", JSONArray(summary.songs.mapNotNull { row ->
            row.publicQuery()?.json()?.put("plays", row.plays)
        }))
        .apply {
            evolution?.let {
                put("comparison", JSONObject().put("earlier_minutes", it.previousMillis / 60_000)
                    .put("latest_minutes", it.currentMillis / 60_000)
                    .put("earlier_artist_count", it.previousArtists).put("latest_artist_count", it.currentArtists)
                    .put("first_heard_count_shown", it.firstHeard.size).put("returning_count_shown", it.returning.size)
                    .put("earlier_leading_tagged_genre", it.previousGenre ?: JSONObject.NULL)
                    .put("latest_leading_tagged_genre", it.currentGenre ?: JSONObject.NULL))
            }
        }
}

private fun bands(rows: List<ListeningEventEntity>): List<PulseGenre> = rows.asSequence()
    .filter(HomeRecommendationPolicy::meaningful)
    .mapNotNull { play -> publicMusicGenre(play.genre)?.let { it to play.playedDurationMs.coerceAtLeast(0) } }
    .groupBy({ it.first }, { it.second })
    .map { (genre, time) -> PulseGenre(genre, time.sum()) }.filter { it.millis > 0 }
    .sortedWith(compareByDescending<PulseGenre> { it.millis }.thenBy { it.name })

internal fun pulseFacts(history: PulseHistory): PulseFacts {
    val rows = history.selected
    val summary = ListeningSummary.from(rows.songs, rows.artists)
    val repeats = rows.songs.sumOf { (it.plays - 1).coerceAtLeast(0) }
    val genres = bands(rows.occurrences)
    val tagged = rows.occurrences.count { publicMusicGenre(it.genre) != null && HomeRecommendationPolicy.meaningful(it) }
    val measured = rows.occurrences.filter { it.trackDurationMs > 0 && (it.completed || it.skipped || it.playedDurationMs > 0) }
    fun percent(matches: Int) = measured.size.takeIf { it >= 5 }?.let { (matches * 100.0 / it).roundToInt() }
    val identity = when {
        summary.plays < 5 -> PulseIdentity.DEVELOPING
        repeats * 100.0 / summary.plays >= 40 -> PulseIdentity.REPEAT
        genres.size >= 4 && summary.artistCount >= 6 -> PulseIdentity.VARIETY
        tagged >= 5 && genres.isNotEmpty() && genres.first().millis.toDouble() / genres.sumOf { it.millis } >= .6 -> PulseIdentity.GENRE
        summary.artistCount >= 6 -> PulseIdentity.ARTISTS
        else -> PulseIdentity.BALANCED
    }
    val a = history.previous
    val b = history.current
    fun PulseRows.qualified() = songs.sumOf { it.plays }
    val comparison = if (a.qualified() < 3 || b.qualified() < 3) null else {
        val previous = a.artists.filter { it.listenedMs > 0 }.associateBy { it.identity }
        val current = b.artists.filter { it.listenedMs > 0 }.sortedByDescending { it.listenedMs }
        PulseComparison(a.window, b.window, a.songs.sumOf { it.listenedMs }, b.songs.sumOf { it.listenedMs },
            previous.size, current.size, current.filter { it.identity !in history.earlierArtistIds }.take(3).map { it.artist },
            current.filter { it.identity in previous }.take(3).map { it.artist },
            bands(a.occurrences).firstOrNull()?.name, bands(b.occurrences).firstOrNull()?.name)
    }
    return PulseFacts(summary, repeats, genres, tagged, measured.size, percent(measured.count { it.completed }),
        percent(measured.count { it.skipped }), identity, comparison)
}

internal enum class PulseMode(val title: String, val description: String, val instruction: String) {
    COMFORT("Your Comfort Zone", "Unheard songs close to your favorites.",
        "Choose unfamiliar original songs by artists listed in public_taste_anchors. When suitable, include tagged recordings that match the supplied genres."),
    BEYOND("Beyond Your Bubble", "Fresh artists and neighboring styles.",
        "Find unfamiliar artists in adjacent styles. Connect each to an established genre, artist, or preferred music language."),
    GEMS("Hidden Gems", "Explore deeper cuts with a familiar connection.",
        "Choose original tracks by artists listed in public_taste_anchors, from different albums. Tagged recordings matching the supplied genres are also suitable. Never make popularity or obscurity claims."),
    REDISCOVER("Rediscover", "Older favorites you haven’t played lately.",
        "Select the strongest older favorites ONLY from older_favorites, retaining their exact recording names and performers.")
}

private fun publicQuery(id: String, title: String, artist: String): CatalogueQuery? {
    if (!id.startsWith("yt_") || !YouTubeAudioStreamService.isVideoId(id.removePrefix("yt_"))) return null
    return CatalogueQuery(assistantSearchTerm(title, 130) ?: return null, assistantSearchTerm(artist, 110) ?: return null)
}

private fun ListeningTotal.publicQuery() = publicQuery(trackId, title, artist)
private fun MusicTrack.publicQuery() = publicQuery(id, fullTitle, artist)

internal class PulseTaste(history: PulseDiscoveryHistory, today: LocalDate) {
    private val qualified = history.songs.filter { it.plays > 0 }
    private val recent = history.occurrences
    private val heard = HomeRecommendationPolicy.Recordings().apply {
        history.songs.forEach { add(it.track()) }
        history.likes.forEach { add(it) }
    }
    private val heardIds = (history.songs.map { it.trackId } + history.likes.map { it.id }).toHashSet()
    private val favoriteIds = history.likes.mapTo(hashSetOf()) { it.id }
    private val skippedIds = recent.groupBy { it.trackId }.filterValues { plays ->
        plays.any { it.skipped } && plays.none { it.completed || it.liked || HomeRecommendationPolicy.meaningful(it) }
    }.keys - favoriteIds
    private val completedIds = recent.filter { it.completed }.mapTo(hashSetOf()) { it.trackId }
    private val anchors = (history.likes.take(12).mapNotNull { it.publicQuery() } +
        qualified.sortedWith(compareByDescending<ListeningTotal> { it.trackId in completedIds }
            .thenByDescending { it.plays }.thenByDescending { it.listenedMs }.thenBy { it.identity })
            .take(18).mapNotNull { it.publicQuery() }).distinct().take(9)
    private val familiarArtists = (qualified.flatMap { HomeRecommendationPolicy.artists(it.track()) } +
        history.likes.flatMap(HomeRecommendationPolicy::artists)).toHashSet()
    private val taste = aiListeningTaste(recent)
    private val favoriteAlbums = (history.likes.take(12).map { it.album } + recent.filter { it.completed }
        .map { it.album }.distinct().take(12)).map(HomeRecommendationPolicy::normalize).toSet()
    private val cutoff = today.minusDays(60).toString()
    private val recentlyHeard = HomeRecommendationPolicy.Recordings().apply {
        history.songs.filter { row -> history.lastDays[row.identity]?.let { it > cutoff } == true }
            .forEach { add(it.track()) }
    }
    private val olderRows = qualified.filter { row ->
        val duration = row.durationMs
        history.lastDays[row.identity]?.let { it <= cutoff } == true && row.publicQuery() != null &&
            row.trackId !in skippedIds && !recentlyHeard.contains(row.track()) &&
            (row.plays > 1 || row.trackId in favoriteIds || row.trackId in completedIds ||
                (duration > 0 && row.listenedMs >= duration * .9))
    }.sortedWith(compareByDescending<ListeningTotal> { it.trackId in favoriteIds }
        .thenByDescending { it.plays }.thenByDescending { it.listenedMs }.thenBy { it.identity }).take(18)
    private val older = HomeRecommendationPolicy.Recordings().apply { olderRows.forEach { add(it.track()) } }
    private val olderIds = olderRows.mapTo(hashSetOf()) { it.trackId }

    val hasSeeds = qualified.isNotEmpty() || history.likes.isNotEmpty()
    val olderCount = olderRows.size

    fun accepts(track: MusicTrack, mode: PulseMode): Boolean {
        if (track.id in skippedIds) return false
        if (mode == PulseMode.REDISCOVER) return track.id in olderIds || older.contains(track)
        if (track.id in heardIds || heard.contains(track)) return false
        val familiar = HomeRecommendationPolicy.artists(track).any { it in familiarArtists }
        return when (mode) {
            PulseMode.COMFORT -> familiar || publicMusicGenre(track.genre) in taste.genres ||
                (anchors.isEmpty() && taste.genres.isNotEmpty())
            PulseMode.BEYOND -> !familiar
            PulseMode.GEMS -> (familiar || publicMusicGenre(track.genre) in taste.genres) &&
                HomeRecommendationPolicy.normalize(track.album) !in favoriteAlbums
            PulseMode.REDISCOVER -> false
        }
    }

    fun input(mode: PulseMode, preferences: AssistantMusicPreferences, language: String,
        avoid: List<MusicTrack> = emptyList()): JSONObject = JSONObject()
        .put("response_language", language).put("discovery_mode", mode.name)
        .put("public_taste_anchors", JSONArray(anchors.map(CatalogueQuery::json)))
        .put("avoid_previously_suggested", JSONArray(avoid.mapNotNull { it.publicQuery() }.distinct().take(30).map(CatalogueQuery::json)))
        .apply {
            preferences.putHints(this)
            taste.putHints(this)
            if (mode == PulseMode.REDISCOVER) put("older_favorites", JSONArray(olderRows.mapNotNull { it.publicQuery()?.json() }))
        }
}
