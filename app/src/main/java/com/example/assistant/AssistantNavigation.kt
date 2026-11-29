package com.example.assistant

import android.content.Context
import com.example.data.local.ListeningPeriod
import com.example.data.local.AppLanguage
import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.remote.YouTubeExploreParser
import com.example.data.remote.YouTubeMusicApiService
import com.example.data.repository.CatalogArtist
import com.example.data.repository.CatalogDestination
import com.example.data.repository.CatalogNames
import com.example.data.repository.CatalogPage
import com.example.data.repository.ListeningStatsRepository
import com.example.data.repository.ListeningSummary
import com.example.performance.AppDispatchers
import com.example.ui.screens.settings.SettingsCategory
import com.example.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.text.NumberFormat
import java.util.Locale

internal enum class AssistantLibraryPage { PLAYLISTS, STATS, LIKED, DOWNLOADS }

internal sealed interface AssistantDestination {
    data object Home : AssistantDestination
    data object Search : AssistantDestination
    data class Settings(val category: SettingsCategory? = null, val profile: Boolean = false) : AssistantDestination
    data object Player : AssistantDestination
    data class Library(val page: AssistantLibraryPage, val period: ListeningPeriod? = null) : AssistantDestination
    data class SavedPlaylist(val id: Long) : AssistantDestination
    data class Catalog(val destination: CatalogDestination) : AssistantDestination
}

internal sealed interface AssistantNavigationRequest {
    data class Open(val destination: AssistantDestination) : AssistantNavigationRequest
    data class Named(val kind: Kind, val title: String, val artist: String? = null) : AssistantNavigationRequest
    data class Stats(val period: ListeningPeriod) : AssistantNavigationRequest

    enum class Kind { PLAYLIST, PUBLIC_PLAYLIST, ARTIST, ALBUM }
}

private val navigationVerb = Regex("(?i)^(?:open|go to|take me to|show(?: me)?) (?:the )?(.+)$")
private val statsWords = Regex("\\b(?:listening (?:stats|statistics|time|history)|my stats|my (?:top|most played) (?:songs?|tracks?|artists?)|" +
    "(?:how much|how long) (?:have i|did i) listen(?:ed)?|how many (?:songs|tracks|artists) (?:have i|did i) (?:play(?:ed)?|listen(?:ed)?))\\b")
private val statsQuestion = Regex("^(?:what|who|how|tell|read|give|can|my|listening|stats|statistics)\\b")
private val namedOpening = Regex("(?i)^(?:my )?(public playlist|playlist|artist|album)(?: page)?(?: named| called| for)? (.+)$")
private val namedSuffix = Regex("(?i)^(?:my )?(.+?) (public playlist|playlist|artist|album)(?: page)?$")
private val albumArtist = Regex("(?i)^(.+?) by (.+)$")

internal fun parseAssistantNavigation(text: String): AssistantNavigationRequest? {
    val phrase = text.replace(Regex("(?i)^please | please$"), "")
    val open = navigationVerb.matchEntire(phrase)?.groupValues?.get(1)
    val lower = CatalogNames.normalize(open ?: phrase)
    val asksForStats = if (open != null) !namedOpening.matches(open) else statsQuestion.containsMatchIn(lower)
    if (asksForStats && (statsWords.containsMatchIn(lower) || lower in setOf("stats", "statistics"))) {
        val period = when {
            Regex("\\b(?:month|monthly|30 days)\\b").containsMatchIn(lower) -> ListeningPeriod.MONTHLY
            Regex("\\b(?:year|yearly|annual|365 days)\\b").containsMatchIn(lower) -> ListeningPeriod.YEARLY
            Regex("\\b(?:lifetime|all time|ever)\\b").containsMatchIn(lower) -> ListeningPeriod.LIFETIME
            else -> ListeningPeriod.WEEKLY
        }
        return if (open != null && !lower.startsWith("how ")) AssistantNavigationRequest.Open(
            AssistantDestination.Library(AssistantLibraryPage.STATS, period)) else AssistantNavigationRequest.Stats(period)
    }
    if (open == null) return null
    val destination = when (lower) {
        "home", "home page", "home screen" -> AssistantDestination.Home
        "search", "search page", "search screen" -> AssistantDestination.Search
        "settings", "app settings", "settings page" -> AssistantDestination.Settings()
        "profile", "my profile", "profile page" -> AssistantDestination.Settings(profile = true)
        "accounts connections", "accounts and connections" -> AssistantDestination.Settings(SettingsCategory.ACCOUNTS_CONNECTIONS)
        "appearance", "appearance settings", "theme settings" -> AssistantDestination.Settings(SettingsCategory.THEMES_APP_UI)
        "music playback", "music and playback", "playback settings" -> AssistantDestination.Settings(SettingsCategory.MUSIC_PLAYBACK)
        "other settings", "cache settings", "app language settings" -> AssistantDestination.Settings(SettingsCategory.OTHER_SETTINGS)
        "download settings", "downloads settings" -> AssistantDestination.Settings(SettingsCategory.DOWNLOADS)
        "backup settings", "backup restore", "backup and restore" -> AssistantDestination.Settings(SettingsCategory.BACKUP_RESTORE)
        "about", "about page" -> AssistantDestination.Settings(SettingsCategory.ABOUT)
        "player", "music player", "now playing" -> AssistantDestination.Player
        "library", "my library", "playlists", "my playlists", "playlist page" -> AssistantDestination.Library(AssistantLibraryPage.PLAYLISTS)
        "liked songs", "my liked songs", "favorites", "favourites" -> AssistantDestination.Library(AssistantLibraryPage.LIKED)
        "downloads", "my downloads", "offline downloads", "downloads page" -> AssistantDestination.Library(AssistantLibraryPage.DOWNLOADS)
        else -> null
    }
    if (destination != null) return AssistantNavigationRequest.Open(destination)
    val prefix = namedOpening.matchEntire(open)
    val suffix = if (prefix == null) namedSuffix.matchEntire(open) else null
    val (type, title) = when {
        prefix != null && !prefix.groupValues[2].equals("page", true) -> prefix.groupValues[1] to prefix.groupValues[2]
        suffix != null -> suffix.groupValues[2] to suffix.groupValues[1].removeSuffix("'s").removeSuffix("’s")
        else -> return null
    }
    val kind = when (type.lowercase(Locale.ROOT)) {
        "public playlist" -> AssistantNavigationRequest.Kind.PUBLIC_PLAYLIST
        "playlist" -> AssistantNavigationRequest.Kind.PLAYLIST
        "artist" -> AssistantNavigationRequest.Kind.ARTIST
        else -> AssistantNavigationRequest.Kind.ALBUM
    }
    val credited = if (kind == AssistantNavigationRequest.Kind.ALBUM) albumArtist.matchEntire(title) else null
    return AssistantNavigationRequest.Named(kind, credited?.groupValues?.get(1) ?: title, credited?.groupValues?.get(2))
}

internal fun spokenListeningSummary(period: ListeningPeriod, summary: ListeningSummary, locale: Locale): String {
    val timeframe = when (period) {
        ListeningPeriod.WEEKLY -> "Over the last 7 days"
        ListeningPeriod.MONTHLY -> "Over the last 30 days"
        ListeningPeriod.YEARLY -> "Over the last year"
        ListeningPeriod.LIFETIME -> "Across all time"
    }
    if (summary.millis <= 0 && summary.plays <= 0) return "$timeframe, you haven't recorded any listening yet."
    val number = NumberFormat.getIntegerInstance(locale)
    fun amount(count: Long, unit: String) = "${number.format(count)} $unit${if (count == 1L) "" else "s"}"
    val minutes = summary.millis / 60_000L
    val duration = when {
        minutes >= 60 -> listOfNotNull(amount(minutes / 60, "hour"), (minutes % 60).takeIf { it > 0 }?.let { amount(it, "minute") }).joinToString(" and ")
        minutes > 0 -> amount(minutes, "minute")
        else -> "less than a minute"
    }
    return buildString {
        append("$timeframe, you listened for $duration, with ${amount(summary.plays, "play")} across ${amount(summary.songCount.toLong(), "song")}.")
        summary.artists.firstOrNull()?.artist?.takeIf(String::isNotBlank)?.let { append(" Your top artist was $it.") }
        summary.songs.firstOrNull()?.title?.takeIf(String::isNotBlank)?.let { append(" Your top song was $it.") }
    }
}

internal class AssistantNavigation(private val context: Context, private val player: PlayerViewModel, private val locale: Locale) {
    suspend fun respond(request: AssistantNavigationRequest): SpokenAssistantReply {
        return when (request) {
            is AssistantNavigationRequest.Open -> {
                if (request.destination == AssistantDestination.Player && player.playerUiState.value.currentTrack == null)
                    SpokenAssistantReply("Play a song first to open the music player.")
                else navigate(request.destination)
            }
            is AssistantNavigationRequest.Named -> {
                val safeTitle = assistantSearchTerm(request.title, 130) ?: return SpokenAssistantReply("Try saying the name again.")
                val artist = request.artist?.let { assistantSearchTerm(it, 110) ?: return SpokenAssistantReply("Try saying the artist's name again.") }
                try {
                    withTimeoutOrNull(9_000L) { find(request.kind, safeTitle, artist) }
                        ?: SpokenAssistantReply("I couldn't find a unique match. Try saying the full name or adding the artist for an album.")
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { SpokenAssistantReply("I couldn't look that up right now. Try again in a moment.") }
            }
            is AssistantNavigationRequest.Stats -> {
                val summary = try {
                    withTimeoutOrNull(4_000L) {
                        withContext(AppDispatchers.Io) { ListeningStatsRepository.get(context).summary(request.period) }
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                if (summary == null) SpokenAssistantReply("I couldn't read your listening stats right now.")
                else SpokenAssistantReply(spokenListeningSummary(request.period, summary, locale))
            }
        }
    }

    private suspend fun find(kind: AssistantNavigationRequest.Kind, title: String, artist: String?): SpokenAssistantReply? {
        val catalog = player.assistantCatalog
        val destination = when (kind) {
            AssistantNavigationRequest.Kind.PLAYLIST -> {
                val local = player.assistantSavedPlaylists().filter { CatalogNames.same(title, it.title) }.singleOrNull() ?: return null
                AssistantDestination.SavedPlaylist(local.playlistId)
            }
            AssistantNavigationRequest.Kind.PUBLIC_PLAYLIST -> {
                fun matches(page: CatalogPage) = page.playlists.filter { CatalogNames.same(title, it.title) }
                val result = matches(searchCatalogue(title, "Playlists")).ifEmpty { matches(searchYouTube(title)) }.singleOrNull() ?: return null
                AssistantDestination.Catalog(CatalogDestination.Playlist(result))
            }
            AssistantNavigationRequest.Kind.ARTIST -> {
                val target = CatalogArtist("", title)
                val jio = withTimeoutOrNull(3_500L) { catalog.resolveArtist(target) }
                val result = jio?.takeIf { it.id.isNotBlank() }
                    ?: YouTubeMusicApiService.artistIdentity(target, context) ?: return null
                AssistantDestination.Catalog(CatalogDestination.Artist(result))
            }
            AssistantNavigationRequest.Kind.ALBUM -> {
                val query = listOfNotNull(title, artist).joinToString(" ")
                fun matches(page: CatalogPage) = page.albums.filter { candidate ->
                    CatalogNames.same(title, candidate.title) && (artist == null || candidate.artists.any { CatalogNames.same(it.name, artist) })
                }
                val album = matches(searchCatalogue(query, "Albums")).ifEmpty { matches(searchYouTube(query)) }.singleOrNull() ?: return null
                AssistantDestination.Catalog(CatalogDestination.Album(album))
            }
        }
        return navigate(destination)
    }

    private suspend fun searchCatalogue(query: String, type: String): CatalogPage = try {
        withTimeoutOrNull(3_500L) { player.assistantCatalog.search(query, type) } ?: CatalogPage()
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { CatalogPage() }

    private suspend fun searchYouTube(query: String): CatalogPage {
        val preferences = AssistantMusicPreferences.from(player.userProfile.value, AppLanguage.catalogTag)
        val (country, language) = preferences
        val json = YouTubeAudioStreamService.discoveryResponse("searchAll", query, country, languageCode = language)
        return withContext(AppDispatchers.CpuBounded) { YouTubeExploreParser.page(JSONObject(json), country, language) }
    }

    private fun navigate(destination: AssistantDestination) = SpokenAssistantReply("", destination = destination)
}
