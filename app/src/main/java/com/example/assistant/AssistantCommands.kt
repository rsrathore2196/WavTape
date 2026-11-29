package com.example.assistant

import android.os.SystemClock
import com.example.connections.AssistantConnection
import com.example.connections.ConnectionStore
import com.example.data.local.AppLanguage
import com.example.data.model.MusicTrack
import com.example.data.model.queueIdentity
import com.example.data.repository.CatalogNames
import com.example.data.repository.RecordingIdentity
import com.example.recommendation.HomeRecommendationPolicy
import com.example.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal sealed interface AssistantCommand {
    data class Song(val title: String, val artist: String?, val queue: Boolean) : AssistantCommand
    data class Artist(val name: String, val queue: Boolean = false) : AssistantCommand
    data class Mood(val mood: MusicMood, val genre: String? = null) : AssistantCommand
    data class Queue(val songs: List<Song>) : AssistantCommand
    data class Chat(val topic: ChatTopic) : AssistantCommand
    data class PublicQuestion(val question: String) : AssistantCommand
    data class Pick(val index: Int) : AssistantCommand
    data class Profile(val field: AssistantProfileField) : AssistantCommand
    data class Setting(val request: AssistantSettingRequest) : AssistantCommand
    data class Navigate(val request: AssistantNavigationRequest) : AssistantCommand
    data object SettingsHelp : AssistantCommand
    data class Control(val action: Action) : AssistantCommand
    data object Unknown : AssistantCommand

    enum class Action { PAUSE, RESUME, NEXT, PREVIOUS, SHUFFLE, NOW_PLAYING }
}

private val play = Regex("^(?:(?:please|could you|can you) )?(?:play|put on|बजाओ|चलाओ|ਚਲਾਓ)\\s+(.+)$", RegexOption.IGNORE_CASE)
private val queue = Regex("^(?:please )?(?:queue|add)\\s+(.+?)(?: to (?:the |my )?queue)?$", RegexOption.IGNORE_CASE)
private val artistRequest = Regex("^(?:music|songs|tracks|something) (?:by|from) (.+)$", RegexOption.IGNORE_CASE)
private val credits = Regex("^(.+?)\\s+(?:by|द्वारा|ਦਾ|ਦੀ)\\s+(.+)$", RegexOption.IGNORE_CASE)
private val privateQuery = Regex("(?i)(?:@|https?://|\\d{7,}|\\b(?:my address|my phone|my email|my password)\\b)")
private val selection = Regex("^(?:(?:play|pick|the) )?(?:option |number )?([1-4]|one|two|three|four|first|second|third|fourth)(?: one)?$")

private val moods = listOf(
    MusicMood.SAD to Regex("(?i)\\b(?:sad|down|heartbroken|melancholy|low)\\b|उदास|ਉਦਾਸ"),
    MusicMood.CALM to Regex("(?i)\\b(?:calm|relax|relaxing|soothing|sleep|stress|stressed)\\b|शांत|ਸ਼ਾਂਤ"),
    MusicMood.HAPPY to Regex("(?i)\\b(?:happy|cheerful|uplifting|cheer me up|joyful)\\b|खुश|ਖੁਸ਼"),
    MusicMood.ENERGY to Regex("(?i)\\b(?:energetic|energy|party|workout|running|dance)\\b|जोश|ਜੋਸ਼"),
    MusicMood.ROMANTIC to Regex("(?i)\\b(?:romantic|romance|love songs)\\b"),
    MusicMood.FOCUS to Regex("(?i)\\b(?:focus|study|studying|concentrate)\\b")
)

internal fun parseAssistantCommand(speech: String): AssistantCommand {
    val text = speech.trim().trimEnd('.', '?', '!').replace(Regex("\\s+"), " ").take(420)
    parseAssistantSetting(text)?.let { return AssistantCommand.Setting(it) }
    val lower = text.lowercase(Locale.ROOT).replace('’', '\'')
    val withoutPlease = lower.removePrefix("please ").removeSuffix(" please")
    if (withoutPlease in setOf("what settings can you change", "how do i change settings", "help with settings", "settings help"))
        return AssistantCommand.SettingsHelp
    val action = when (withoutPlease) {
        "pause", "stop", "pause the music", "pause music", "stop the music", "रुको", "ਰੋਕੋ" -> AssistantCommand.Action.PAUSE
        "continue", "resume", "resume playback", "keep playing", "play", "unpause" -> AssistantCommand.Action.RESUME
        "next", "skip", "skip this", "next song", "skip this song", "अगला गाना", "ਅਗਲਾ ਗੀਤ" -> AssistantCommand.Action.NEXT
        "previous", "previous song", "go back a song" -> AssistantCommand.Action.PREVIOUS
        "shuffle", "shuffle music", "shuffle the queue", "toggle shuffle" -> AssistantCommand.Action.SHUFFLE
        "what's playing", "what is playing", "what song is this", "who is this artist" -> AssistantCommand.Action.NOW_PLAYING
        else -> null
    }
    if (action != null) return AssistantCommand.Control(action)
    val profileField = when (withoutPlease) {
        "what's my name", "what is my name", "do you know my name", "what is my display name" -> AssistantProfileField.NAME
        "what is my region", "what's my region", "what is my country", "what country is in my profile" -> AssistantProfileField.REGION
        "what are my music languages", "what are my preferred languages", "what are my recommendation languages",
        "which languages did i select for music" -> AssistantProfileField.MUSIC_LANGUAGES
        else -> null
    }
    if (profileField != null) return AssistantCommand.Profile(profileField)
    selection.matchEntire(withoutPlease)?.groupValues?.get(1)?.let {
        return AssistantCommand.Pick(when (it) {
            "one", "first" -> 0
            "two", "second" -> 1
            "three", "third" -> 2
            "four", "fourth" -> 3
            else -> it.toInt() - 1
        })
    }
    if (privateQuery.containsMatchIn(text)) return AssistantCommand.Unknown
    parseAssistantNavigation(text)?.let { return AssistantCommand.Navigate(it) }
    val add = queue.matchEntire(text)
    val playMatch = play.matchEntire(text)
    val target = (add ?: playMatch)?.groupValues?.get(1)?.trim()?.removeSuffix(" for me")?.removeSuffix(" please")
    if (add != null && target != null) {
        val songs = target.split(Regex("(?i)\\s*[,;]\\s*(?:then\\s+)?|\\s+and\\s+(?:then|queue|add)\\s+|\\s+then\\s+"))
            .filter(String::isNotBlank)
        if (songs.size in 2..6 && songs.all { it.length <= 150 }) return AssistantCommand.Queue(songs.map { request ->
            val match = credits.matchEntire(request)
            if (match == null) AssistantCommand.Song(request, null, true)
            else AssistantCommand.Song(match.groupValues[1], match.groupValues[2], true)
        })
    }
    if (target != null && target.length <= 150) {
        artistRequest.matchEntire(target)?.let { return AssistantCommand.Artist(it.groupValues[1], add != null) }
        credits.matchEntire(target)?.let { return AssistantCommand.Song(it.groupValues[1], it.groupValues[2], add != null) }
    }
    if (add != null) return target?.takeIf { it.length in 1..150 }?.let { AssistantCommand.Song(it, null, true) }
        ?: AssistantCommand.Unknown
    if (playMatch != null && target != null) {
        publicGenres.firstOrNull { lowerTarget -> CatalogNames.normalize(target).removeSuffix(" music")
            .removeSuffix(" songs").removeSuffix(" tracks").removePrefix("some ") == lowerTarget }
            ?.let { return AssistantCommand.Mood(MusicMood.DISCOVER, it) }
    }
    val wantsMood = listOf("feeling", "mood", "something", "music", "songs", "mix", "playlist", "play",
        "गाने", "संगीत", "ਗੀਤ").any(withoutPlease::contains)
    val mood = moods.firstOrNull { it.second.containsMatchIn(lower) }?.first
    if (mood != null && wantsMood &&
        (target == null || target.contains(' ') || moods.any { it.second.matches(target) && target.length > 5 })) {
        return AssistantCommand.Mood(mood)
    }
    if (target != null && target.length <= 150) {
        if (target.lowercase(Locale.ROOT) in setOf("something", "anything", "music", "something nice", "something new"))
            return AssistantCommand.Mood(MusicMood.DISCOVER)
        return AssistantCommand.Song(target, null, false)
    }
    publicQuestion(withoutPlease)?.let { return AssistantCommand.PublicQuestion(it) }
    val topic = when {
        withoutPlease in setOf("hi", "hello", "hey", "hello wavtape", "hi wavtape", "hi wavtape ai", "ਸਤ ਸ੍ਰੀ ਅਕਾਲ", "नमस्ते") -> ChatTopic.GREETING
        withoutPlease in setOf("thanks", "thank you", "thanks wavtape") -> ChatTopic.THANKS
        withoutPlease in setOf("help", "what can you do", "how can you help", "what can i ask") -> ChatTopic.HELP
        withoutPlease in setOf("tell me more", "go on", "more", "tell me more about that", "why", "interesting") -> ChatTopic.FOLLOW_UP
        "joke" in withoutPlease -> ChatTopic.JOKE
        "punjabi pop" in withoutPlease || "punjabi music" in withoutPlease -> ChatTopic.PUNJABI
        "hip hop" in withoutPlease || "hip-hop" in withoutPlease || "rap music" in withoutPlease -> ChatTopic.HIP_HOP
        "classical music" in withoutPlease -> ChatTopic.CLASSICAL
        "music" in withoutPlease -> ChatTopic.MUSIC
        else -> return AssistantCommand.Unknown
    }
    return AssistantCommand.Chat(topic)
}

internal fun matchingAssistantSongs(request: AssistantCommand.Song, catalogue: List<MusicTrack>): List<MusicTrack> {
    val sample = MusicTrack("", request.title, request.artist.orEmpty(), "", 0L, "", "")
    val wanted = RecordingIdentity.signature(sample)
    val matches = catalogue.filter { candidate ->
        val found = RecordingIdentity.signature(candidate)
        wanted.title.isNotBlank() && wanted.versions == found.versions && wanted.title == found.title &&
            (request.artist == null || found.artists.firstOrNull() in wanted.artists)
    }
    val recordings = mutableListOf<MusicTrack>()
    for (track in matches) {
        if (recordings.none { RecordingIdentity.same(it, track, requireAlbum = true) }) recordings.add(track)
        if (recordings.size == 4) break
    }
    return recordings
}

internal val publicGenres = listOf("punjabi pop", "hip hop", "classical", "jazz", "blues", "rock", "metal",
    "reggae", "folk", "bollywood", "country", "r b", "electronic", "disco", "dance", "ambient", "lo fi", "pop",
    "indie", "soul", "instrumental", "synthwave", "house", "ghazal", "qawwali")

private val publicSubjects = publicGenres + listOf("the solar system", "the moon", "black holes", "the milky way",
    "gravity", "photosynthesis", "dinosaurs", "oceans", "the pacific ocean", "australia", "india", "france",
    "japan", "canada", "italy", "the roman empire", "ancient egypt", "chess", "cricket", "football", "tennis",
    "guitars", "pianos", "tabla", "synthesizers", "music theory", "the history of jazz", "the history of hip hop")

private val publicQuestionForm = Regex("^(what is the capital of|what is|what are|what was|tell me about|explain|how does|where is) (.+)$")

internal fun publicQuestion(text: String): String? {
    val match = publicQuestionForm.matchEntire(CatalogNames.normalize(text)) ?: return null
    val subject = publicSubjects.firstOrNull { it == match.groupValues[2] } ?: return null
    return "${match.groupValues[1]} $subject"
}

internal data class SpokenAssistantReply(val text: String, val english: String = text, val translate: Boolean = false,
    val destination: AssistantDestination? = null)

internal data class AssistantSelection(val revision: Long, val index: Int, val track: String?)

internal data class AssistantSongChoices(val selection: AssistantSelection, val music: AssistantMusicPreferences,
    val tracks: List<MusicTrack>, val queue: Boolean, val expiresAt: Long) {
    fun isCurrent(current: AssistantSelection, preferences: AssistantMusicPreferences, now: Long) =
        selection == current && music == preferences && now < expiresAt
}

internal class AssistantCommands(
    private val player: PlayerViewModel,
    private val store: ConnectionStore,
    private val connection: AssistantConnection,
    private val locale: Locale,
    private val settings: AssistantSettings,
    private val navigation: AssistantNavigation
) {
    private val history = ArrayDeque<PublicChatTurn>()
    private var pending: AssistantSongChoices? = null

    suspend fun respond(words: String): SpokenAssistantReply {
        val command = parseAssistantCommand(words)
        val previous = player.playerUiState.value
        val selection = AssistantSelection(player.assistantPlaybackRevision, previous.currentIndex, previous.currentTrack?.queueIdentity)
        fun connected() = store.state.value.assistant.let { it.available && it.revision == connection.revision }
        if (!connected()) return SpokenAssistantReply("WavTape Ai is disconnected.")
        fun current() = connected() && player.assistantPlaybackRevision == selection.revision && player.playerUiState.value.let {
            it.currentIndex == selection.index && it.currentTrack?.queueIdentity == selection.track
        }
        val profile = AssistantProfile(player.userProfile.value, AppLanguage.catalogTag)
        val music = profile.music
        val region = music.region
        val language = music.catalogueLanguage
        val name = profile.firstName
        val playing = previous.currentTrack?.takeIf(::publicAssistantRecording)?.let { CatalogueQuery(it.fullTitle, it.artist) }

        suspend fun authorizeQueue(tracks: List<MusicTrack>, requestedCount: Int = tracks.size): SpokenAssistantReply {
            val queries = tracks.map(::trackQuery)
            val args = GeminiAssistant.tool(connection, GeminiTool.QUEUE,
                JSONObject().put("song_queries", JSONArray(queries.map(CatalogueQuery::json))), playing)
            val selected = decodeCatalogueQueries(args.optJSONArray("song_queries"), 6)
            if (!authorizesAssistantQueue(queries, selected))
                throw AssistantApiException(AiFailure.RESPONSE)
            currentCoroutineContext().ensureActive()
            if (!current()) return changedPlayback()
            val added = player.enqueueAssistantTracks(tracks, ::current)
            return when {
                added.isEmpty() && !current() -> changedPlayback()
                added.isEmpty() -> SpokenAssistantReply("I couldn't add those tracks to the current queue.")
                added.size < requestedCount -> SpokenAssistantReply("Added ${added.size} of $requestedCount tracks to the queue.")
                added.size == 1 -> SpokenAssistantReply("Added ${added[0].title} by ${added[0].artist} to the queue.")
                else -> SpokenAssistantReply("Added ${added.size} tracks to the queue.")
            }
        }

        suspend fun start(track: MusicTrack, mix: List<MusicTrack> = listOf(track), artist: String? = null): SpokenAssistantReply {
            currentCoroutineContext().ensureActive()
            if (!current()) return changedPlayback()
            if (!player.startAssistantMusic(selection.revision, track, mix, artist)) return SpokenAssistantReply("I couldn't start that recording.")
            val greeting = if (name.isBlank()) "Got it." else "Got it, $name."
            return SpokenAssistantReply("$greeting Playing ${track.title} by ${track.artist} for you.")
        }

        suspend fun deliver(track: MusicTrack, queue: Boolean): SpokenAssistantReply {
            if (queue) return authorizeQueue(listOf(track))
            val query = trackQuery(track)
            val args = GeminiAssistant.tool(connection, GeminiTool.PLAY, query.json(), playing)
            if (decodeCatalogueQuery(args)?.let { matchesQuery(it, query) } != true) throw AssistantApiException(AiFailure.RESPONSE)
            return start(track)
        }

        suspend fun talk(question: String, greeting: Boolean = false): SpokenAssistantReply {
            val result = GeminiAssistant.chat(connection, question, history.toList(), locale.toLanguageTag(), playing)
            history.addLast(PublicChatTurn(question, result.text))
            while (history.size > 4) history.removeFirst()
            fun personalize(text: String): String = when {
                "{listener}" in text -> text.replace("{listener}", name.ifBlank { "friend" })
                greeting && name.isNotBlank() -> "$name, $text"
                else -> text
            }
            return result.copy(text = personalize(result.text), english = personalize(result.english))
        }

        if (command !is AssistantCommand.Pick) pending = null
        return try {
            when (command) {
                is AssistantCommand.Setting -> settings.change(command.request)
                is AssistantCommand.Navigate -> navigation.respond(command.request)
                AssistantCommand.SettingsHelp -> SpokenAssistantReply("Try saying, turn on crossfade, set Playback Mode to Fast Start, or set lyrics text size to 34.")
                is AssistantCommand.Profile -> profile.answer(command.field, locale)
                is AssistantCommand.Song -> {
                    val matches = AssistantCatalogue.match(command, region, language)
                    when {
                        matches.isEmpty() -> SpokenAssistantReply("I couldn't verify that recording. Try saying the song title and artist.")
                        matches.size == 1 -> deliver(matches.single(), command.queue)
                        else -> {
                            if (!current()) return changedPlayback()
                            pending = AssistantSongChoices(selection, music, matches, command.queue,
                                SystemClock.elapsedRealtime() + 60_000L)
                            val choices = matches.mapIndexed { index, item ->
                                "${index + 1}, ${item.title} by ${item.artist} from ${item.album}"
                            }
                            SpokenAssistantReply("I found a few matches. Say the option number. ${choices.joinToString(". ")}.")
                        }
                    }
                }
                is AssistantCommand.Queue -> {
                    val found = AssistantCatalogue.resolveRequests(command.songs, region, language)
                    if (found.isEmpty()) SpokenAssistantReply("I couldn't verify a recording for the queue. Try titles with artist names.")
                    else authorizeQueue(found, command.songs.size)
                }
                is AssistantCommand.Pick -> {
                    val choices = pending
                    if (choices == null || !choices.isCurrent(selection, music, SystemClock.elapsedRealtime())) {
                        pending = null
                        return SpokenAssistantReply("I don't have a match for that option. Ask for a song first.")
                    }
                    val track = choices.tracks.getOrNull(command.index)
                    if (track == null) SpokenAssistantReply("That isn't one of the choices. Try another option number.")
                    else {
                        pending = null
                        deliver(track, choices.queue)
                    }
                }
                is AssistantCommand.Artist -> {
                    val artist = assistantSearchTerm(command.name, 110)
                        ?: return SpokenAssistantReply("Try saying the artist's name again.")
                    val songs = AssistantCatalogue.search(artist, region, language).filter {
                        HomeRecommendationPolicy.mainArtists(it).any { name -> CatalogNames.same(name, command.name) }
                    }
                    val tracks = HomeRecommendationPolicy.originals(songs).take(10)
                    val first = tracks.firstOrNull() ?: return SpokenAssistantReply("I couldn't find songs credited to that artist.")
                    if (command.queue) return authorizeQueue(tracks.take(6))
                    val query = trackQuery(first)
                    val args = GeminiAssistant.tool(connection, GeminiTool.PLAY, query.json(), playing)
                    if (decodeCatalogueQuery(args)?.let { matchesQuery(it, query) } != true) throw AssistantApiException(AiFailure.RESPONSE)
                    start(first, tracks, command.name)
                }
                is AssistantCommand.Mood -> {
                    val intent = JSONObject().put("mood", command.mood.prompt)
                    music.putHints(intent)
                    command.genre?.let { intent.put("genre", it) }
                    val args = GeminiAssistant.tool(connection, GeminiTool.MOOD, intent, playing)
                    val searches = decodeMoodSearches(args.optJSONArray("search_queries"))
                    val subject = command.genre ?: command.mood.prompt
                    val fallback = music.musicLanguages.take(3).map { "$it $subject songs" } + "$subject songs"
                    val songs = AssistantCatalogue.mood(searches.ifEmpty { fallback }, region, language)
                        .ifEmpty { if (searches.isEmpty()) emptyList() else AssistantCatalogue.mood(fallback, region, language) }
                    if (current()) AssistantMood.choose(command.mood, command.genre)
                    val first = songs.firstOrNull() ?: return SpokenAssistantReply("I couldn't find verified songs for that mood right now.")
                    start(first, songs)
                }
                is AssistantCommand.Control -> {
                    if (command.action == AssistantCommand.Action.NOW_PLAYING) {
                        return SpokenAssistantReply(player.applyAssistantControl(command.action))
                    }
                    val action = command.action.name.lowercase(Locale.ROOT)
                    val args = GeminiAssistant.tool(connection, GeminiTool.CONTROL, JSONObject().put("action", action), playing)
                    if (args.optString("action") != action) throw AssistantApiException(AiFailure.RESPONSE)
                    currentCoroutineContext().ensureActive()
                    if (!current()) changedPlayback() else SpokenAssistantReply(player.applyAssistantControl(command.action))
                }
                is AssistantCommand.Chat -> talk(command.topic.prompt, greeting = command.topic == ChatTopic.GREETING)
                is AssistantCommand.PublicQuestion -> talk(command.question)
                AssistantCommand.Unknown -> SpokenAssistantReply("Ask me to play music, or try a public topic like music history, science, or sports.")
            }
        } catch (failure: AssistantApiException) {
            store.noteAssistantFailure(connection, failure)
            throw failure
        }
    }

    private fun changedPlayback() =
        SpokenAssistantReply("Playback changed while I was looking. Ask me again if you still want that.")
}
