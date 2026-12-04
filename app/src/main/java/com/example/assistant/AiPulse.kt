package com.example.assistant

import android.os.SystemClock
import android.util.LruCache
import com.example.connections.ConnectionStore
import com.example.data.model.MusicTrack
import com.example.data.remote.hasYouTubeAlbumCredits
import com.example.data.repository.ListeningStatsRepository
import com.example.performance.AppDispatchers
import com.example.recommendation.HomeRecommendationPolicy
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal data class PulseInsight(val headline: String, val summary: String, val identity: String?, val evolution: String?)
internal data class PulseSuggestion(val track: MusicTrack, val reason: String)
internal data class PulseCandidate(val query: CatalogueQuery, val reason: String)

internal sealed interface PulseResult<out T> {
    data class Ready<T>(val value: T) : PulseResult<T>
    data object Empty : PulseResult<Nothing>
    data object Unavailable : PulseResult<Nothing>
}

private const val PULSE_DISCOVERY_TARGET = 6

private val disallowedText = Regex("(?i)https?://|www\\.|<[a-z/]|\\b(?:diagnos\\w*|mental health|personality|stress level|depress\\w*|anxiety)\\b")
private val unsupportedPopularity = Regex("(?i)\\b(?:chart.topper|number one hit|viral hit|underrated|obscure|under.the.radar)\\b")

private fun JSONObject.pulseText(key: String, limit: Int): String? =
    (opt(key) as? String)?.trim()?.takeIf { it.length in 1..limit && it.none { ch -> ch.isISOControl() } &&
        !disallowedText.containsMatchIn(it) }

internal fun decodePulseInsight(answer: JSONObject, hasEvolution: Boolean, hasIdentity: Boolean): PulseInsight? {
    return PulseInsight(answer.pulseText("headline", 90) ?: return null, answer.pulseText("summary", 250) ?: return null,
        answer.pulseText("identity", 180).takeIf { hasIdentity },
        answer.pulseText("evolution", 180).takeIf { hasEvolution })
}

internal fun decodePulseCandidates(answer: JSONObject): List<PulseCandidate> {
    val rows = answer.optJSONArray("recordings") ?: return emptyList()
    return (0 until minOf(rows.length(), 12)).mapNotNull { index ->
        val row = rows.optJSONObject(index) ?: return@mapNotNull null
        val query = decodeCatalogueQuery(row) ?: return@mapNotNull null
        val reason = row.pulseText("why", 160)?.takeUnless(unsupportedPopularity::containsMatchIn) ?: return@mapNotNull null
        PulseCandidate(query, reason)
    }.distinctBy { it.query }
}

internal fun verifiedPulseSuggestions(candidates: List<PulseCandidate>, catalogue: List<MusicTrack>,
    eligible: (MusicTrack) -> Boolean, avoid: List<MusicTrack> = emptyList()): List<PulseSuggestion> {
    val seen = HomeRecommendationPolicy.Recordings().apply { avoid.forEach(::add) }
    val ids = avoid.mapTo(hashSetOf()) { it.id }
    return candidates.mapNotNull { candidate ->
        val track = matchingRecommendationSongs(candidate.query, catalogue).singleOrNull()
            ?.takeIf { HomeRecommendationPolicy.verified(it) && eligible(it) && ids.add(it.id) && seen.add(it) }
            ?: return@mapNotNull null
        PulseSuggestion(track, candidate.reason)
    }.take(PULSE_DISCOVERY_TARGET)
}

internal suspend fun fillPulseDiscovery(
    initial: List<PulseSuggestion>,
    avoided: List<MusicTrack>,
    limit: Int,
    eligible: (MusicTrack) -> Boolean,
    load: suspend (excluded: List<MusicTrack>, checked: Set<CatalogueQuery>) -> Pair<List<PulseCandidate>, PulseCatalogueMatches>?
): List<PulseSuggestion>? {
    val picks = initial.take(limit).toMutableList()
    val checked = mutableSetOf<CatalogueQuery>()
    repeat(2) {
        if (picks.size == limit) return picks
        val excluded = picks.map(PulseSuggestion::track) + avoided
        val (candidates, catalogue) = load(excluded, checked) ?: return picks.takeIf { it.isNotEmpty() }
        val unchecked = candidates.filterNot { it.query in checked }
        picks += verifiedPulseSuggestions(unchecked, catalogue.tracks, eligible, excluded).take(limit - picks.size)
        checked += catalogue.completed
    }
    return picks
}

internal class PulseCache<T : Any>(size: Int, private val ttlMs: Long, private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private val values = LruCache<String, Pair<Long, T>>(size)
    fun get(key: String): T? = values.get(key)?.takeIf { clock() - it.first in 0 until ttlMs }?.second
    fun put(key: String, value: T) { values.put(key, clock() to value) }
}

internal object AiPulse {
    private val insights = PulseCache<PulseInsight>(12, 45 * 60_000L)
    private val recommendations = PulseCache<List<PulseSuggestion>>(16, 4 * 60 * 60_000L)
    private val insightSlot = Mutex()
    private val discoverySlot = Mutex()

    private fun key(revision: String, suffix: String, input: JSONObject) =
        ConnectionStore.digest("$revision|$suffix|$input")

    suspend fun insight(store: ConnectionStore, facts: PulseFacts, language: String, refresh: Boolean): PulseResult<PulseInsight> =
        withContext(AppDispatchers.Io) {
            val identity = store.state.value.assistant.takeIf { it.available }?.revision ?: return@withContext PulseResult.Unavailable
            if (!facts.canInterpret) return@withContext PulseResult.Empty
            val input = facts.insightInput(language)
            val key = key(identity, "insights", input)
            insightSlot.withLock {
                if (store.state.value.assistant.let { !it.available || it.revision != identity }) return@withLock PulseResult.Unavailable
                if (!refresh) insights.get(key)?.let { return@withLock PulseResult.Ready(it) }
                val value = store.withAiTool(GeminiTask.PULSE.deadlineMs + 1_000L) { connection ->
                    if (connection.revision != identity) return@withAiTool null
                    val answer = GeminiAssistant.structured(connection,
                        "Write concise music listening insights in response_language. Use only supplied listening facts. " +
                            "Use headline and summary for the most distinctive musical pattern. Do not repeat the headline. " +
                            "Explain the supplied musical_identity in identity. Use evolution only when comparison is supplied. " +
                            "Describe music and listening behavior only. Never infer any mood, medical status, stress, " +
                            "personality, identity traits or circumstances. Do not invent artists, genres, measurements, " +
                            "increases, or declines. The app renders numbers separately, so avoid numerals and percentages. " +
                            "Use brief, plain text without markdown. Limit headline to 90 characters, summary to 250, " +
                            "identity and evolution to 180 each. Use empty text for an unsupported section.",
                        input, jsonObject("headline" to jsonString(), "summary" to jsonString(),
                            "identity" to jsonString(), "evolution" to jsonString()), GeminiTask.PULSE)
                    decodePulseInsight(answer, facts.evolution != null, facts.identity != PulseIdentity.DEVELOPING)
                }
                ensureActive()
                if (value == null) PulseResult.Unavailable
                else PulseResult.Ready(value.also { insights.put(key, it) })
            }
        }

    suspend fun discover(store: ConnectionStore, history: ListeningStatsRepository, mode: PulseMode,
        preferences: AssistantMusicPreferences, language: String, refresh: Boolean, avoided: List<MusicTrack>,
        previouslyShown: List<PulseSuggestion>): PulseResult<List<PulseSuggestion>> = withContext(AppDispatchers.Io) {
        val identity = store.state.value.assistant.takeIf { it.available }?.revision ?: return@withContext PulseResult.Unavailable
        val local = history.pulseDiscoveryHistory()
        val taste = withContext(AppDispatchers.CpuBounded) { PulseTaste(local, LocalDate.now()) }
        val target = if (mode == PulseMode.REDISCOVER) taste.olderCount.coerceAtMost(PULSE_DISCOVERY_TARGET)
            else PULSE_DISCOVERY_TARGET
        if (!taste.hasSeeds || target == 0) return@withContext PulseResult.Empty
        fun connected() = store.state.value.assistant.let { it.available && it.revision == identity }
        val key = key(identity, mode.name, taste.input(mode, preferences, language))
        fun eligible(track: MusicTrack) = taste.accepts(track, mode) && (mode != PulseMode.GEMS || hasYouTubeAlbumCredits(track))
        val otherRecordings = HomeRecommendationPolicy.Recordings().apply { avoided.forEach(::add) }
        val otherIds = avoided.mapTo(hashSetOf()) { it.id }
        fun unique(suggestions: List<PulseSuggestion>) = suggestions.filter {
            it.track.id !in otherIds && !otherRecordings.contains(it.track) && eligible(it.track)
        }
        discoverySlot.withLock {
            if (!connected()) return@withLock PulseResult.Unavailable
            val cached = recommendations.get(key)?.let(::unique).orEmpty()
            val initial = if (refresh) emptyList() else cached
            if (initial.size >= target) return@withLock PulseResult.Ready(initial.take(target))
            val avoid = if (refresh) previouslyShown.map(PulseSuggestion::track) + avoided else avoided
            val new = fillPulseDiscovery(initial, avoid, target, ::eligible) { excluded, checked ->
                store.withAiTool(GeminiTask.PULSE.deadlineMs + 17_000L) { connection ->
                    if (connection.revision != identity) return@withAiTool null
                    val input = taste.input(mode, preferences, language, excluded)
                        .put("avoid_already_checked", JSONArray(checked.map(CatalogueQuery::json)))
                    val response = GeminiAssistant.structured(connection,
                        "${mode.instruction} Aim for twelve distinct playable recordings so the app can verify $target. " +
                            "Use fewer only when the eligible pool is smaller. Use the preferred music languages and " +
                            "exact original track titles and performing artists suitable for a catalogue search. " +
                            "Exclude every recording in both avoid lists, anchor songs, karaoke, covers, and live or remix versions. " +
                            "When selecting older_favorites, anchor songs and the existing versions listed there are eligible. " +
                            "Return a concrete musical connection in response_language for each recommendation in at most " +
                            "160 characters. Do not guess personal attributes or claim chart position, popularity or listening activity. " +
                            "Leave the list empty if there are no valid suggestions.",
                        input, jsonObject("recordings" to jsonArray(jsonObject("song_name" to jsonString(),
                            "artist_name" to jsonString(), "why" to jsonString()), 12)), GeminiTask.PULSE)
                    val candidates = decodePulseCandidates(response).filterNot { it.query in checked }
                    val matches = AssistantCatalogue.pulseRecommendations(candidates.map { it.query }, preferences.region,
                        preferences.catalogueLanguage, searchBudgetMs = 16_000L)
                    candidates to matches
                }
            }
            ensureActive()
            when {
                !connected() || new == null -> PulseResult.Unavailable
                new.isEmpty() -> PulseResult.Empty
                else -> {
                    val selection = if (refresh) (new + unique(previouslyShown)).take(target) else new
                    PulseResult.Ready(selection.also { recommendations.put(key, it) })
                }
            }
        }
    }
}
