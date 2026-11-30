package com.example.assistant

import com.example.connections.ConnectionStore
import com.example.data.local.ListeningPeriod
import com.example.data.remote.YouTubeAudioStreamService
import com.example.data.repository.ListeningStatsRepository
import com.example.data.repository.ListeningSummary
import com.example.performance.AppDispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

internal data class ListeningOverview(val week: String, val month: String, val mood: String, val listeningEnergy: String)

internal sealed interface ListeningOverviewResult {
    data class Ready(val overview: ListeningOverview) : ListeningOverviewResult
    data object Empty : ListeningOverviewResult
    data object Unavailable : ListeningOverviewResult
}

internal fun listeningOverviewInput(week: ListeningSummary, month: ListeningSummary, language: String): JSONObject {
    fun ListeningSummary.aggregate() = JSONObject().put("listening_minutes", millis / 60_000.0)
        .put("song_plays", plays).put("distinct_songs", songCount)
        .put("top_public_recordings", JSONArray(songs.take(5).mapNotNull { row ->
            if (!row.trackId.startsWith("yt_") || !YouTubeAudioStreamService.isVideoId(row.trackId.removePrefix("yt_")))
                return@mapNotNull null
            val title = assistantSearchTerm(row.title, 130) ?: return@mapNotNull null
            val artist = assistantSearchTerm(row.artist, 110) ?: return@mapNotNull null
            CatalogueQuery(title, artist).json().put("plays", row.plays)
        }))
    return JSONObject().put("response_language", language).put("last_7_days", week.aggregate())
        .put("last_30_days", month.aggregate())
}

internal fun decodeListeningOverview(answer: JSONObject): ListeningOverview? {
    fun paragraph(name: String): String? = (answer.opt(name) as? String)?.trim()
        ?.takeIf { it.length in 1..900 && it.none { ch -> ch.isISOControl() && !ch.isWhitespace() } }
    return ListeningOverview(paragraph("week") ?: return null, paragraph("month") ?: return null,
        paragraph("mood") ?: return null, paragraph("listening_energy") ?: return null)
}

internal suspend fun listeningOverview(store: ConnectionStore, repository: ListeningStatsRepository,
    language: String): ListeningOverviewResult = withContext(AppDispatchers.Io) {
    store.withAiTool(17_000L) { connection ->
        val today = LocalDate.now()
        val week = repository.summary(ListeningPeriod.WEEKLY, today)
        val month = repository.summary(ListeningPeriod.MONTHLY, today)
        if (month.millis == 0L && month.plays == 0L) return@withAiTool ListeningOverviewResult.Empty
        val response = GeminiAssistant.structured(connection,
            "Write a short listening overview in the requested language. Summarize the last seven and thirty days separately, " +
                "using only the supplied totals and familiar public recordings. The windows overlap. Mention recurring musical tastes " +
                "only where supported. In mood describe the emotional atmosphere of the music, not the listener's actual state. " +
                "In listening_energy describe whether the music suggests a preference for calming or energetic listening. " +
                "Never infer, rate or diagnose personal mood, stress, mental health, personality, or private attributes. " +
                "Say when the music metadata is insufficient. Give a short plain-text paragraph per field.",
            listeningOverviewInput(week, month, language),
            jsonObject("week" to jsonString(), "month" to jsonString(), "mood" to jsonString(),
                "listening_energy" to jsonString()), 1_536)
        decodeListeningOverview(response)?.let(ListeningOverviewResult::Ready)
    } ?: ListeningOverviewResult.Unavailable
}
