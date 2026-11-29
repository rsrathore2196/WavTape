package com.example.connections

import android.content.Context
import android.os.SystemClock
import com.example.data.model.MusicTrack
import com.example.data.remote.CatalogHttpException
import com.example.data.remote.catalogRequest
import com.example.data.repository.RecordingIdentity
import com.example.recommendation.DiscoveryRequestCoordinator
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

internal class SpotifyRecommendations(
    private val activeConnection: () -> String?,
    private val sessionFor: suspend (String, String?) -> SpotifyConnection,
    private val http: OkHttpClient = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(5, TimeUnit.SECONDS).build()
) {
    constructor(context: Context) : this(
        { ConnectionStore.get(context).state.value.spotify?.connectionId },
        ConnectedLibraries(context)::spotifyRecommendationSession
    )
    @Volatile private var retryAt = 0L

    suspend fun related(connectionId: String, seed: MusicTrack, limit: Int): List<MusicTrack> {
        if (seed.title.isBlank() || seed.artist.isBlank() || SystemClock.elapsedRealtime() < retryAt) return emptyList()
        var rejectedBearer: String? = null
        repeat(2) { attempt ->
            val session = sessionFor(connectionId, rejectedBearer)
            try {
                val matched = search(session, seed) ?: return emptyList()
                val id = matched.id
                val radio = "https://spclient.wg.spotify.com/radio-apollo/v3/stations/spotify:track:$id".toHttpUrl()
                    .newBuilder().addQueryParameter("count", limit.coerceIn(1, 24).toString())
                    .addQueryParameter("autoplay", "true").build()
                val fallback = "https://api.spotify.com/v1/recommendations".toHttpUrl().newBuilder()
                    .addQueryParameter("seed_tracks", id).addQueryParameter("limit", limit.coerceIn(1, 24).toString()).build()
                val tracks = optional { spotifyRecommendationTracks(request(session, Request.Builder().url(radio))) }
                    .orEmpty().ifEmpty {
                        optional { spotifyRecommendationTracks(request(session, Request.Builder().url(fallback))) }.orEmpty()
                    }
                if (activeConnection() != connectionId) return emptyList()
                return tracks.filterNot { it.id == id }.take(limit)
            } catch (response: CatalogHttpException) {
                when (response.status) {
                    401, 403 -> {
                        if (attempt != 0) return emptyList()
                        rejectedBearer = session.bearer
                    }
                    429 -> {
                        retryAt = SystemClock.elapsedRealtime() + (response.retryAfter ?: 60L).coerceIn(1, 3_600) * 1_000
                        return emptyList()
                    }
                    else -> return emptyList()
                }
            }
        }
        return emptyList()
    }

    private suspend fun search(session: SpotifyConnection, seed: MusicTrack): MusicTrack? {
        val query = "${seed.fullTitle} ${seed.artist}"
        val variables = JSONObject().put("searchTerm", query).put("offset", 0).put("limit", 5)
            .put("numberOfTopResults", 5).put("includeAudiobooks", false).put("includePreReleases", false)
        val extensions = JSONObject().put("persistedQuery", JSONObject().put("version", 1)
            .put("sha256Hash", "bc1ca2fcd0ba1013a0fc88e6cc4f190af501851e3dafd3e1ef85840297694428"))
        val graph = "https://api-partner.spotify.com/pathfinder/v1/query".toHttpUrl().newBuilder()
            .addQueryParameter("operationName", "searchTracks").addQueryParameter("variables", variables.toString())
            .addQueryParameter("extensions", extensions.toString()).build()
        val web = optional {
            val root = request(session, Request.Builder().url(graph))
            spotifyTracks(root.optJSONObject("data")?.optJSONObject("searchV2")?.optJSONObject("tracksV2")?.optJSONArray("items"))
        }.orEmpty()
        return strictRecommendationMatch(seed, web) ?: optional {
            val url = "https://api.spotify.com/v1/search".toHttpUrl().newBuilder()
                .addQueryParameter("q", query).addQueryParameter("type", "track").addQueryParameter("limit", "5").build()
            strictRecommendationMatch(seed, spotifyTracks(request(session, Request.Builder().url(url))
                .optJSONObject("tracks")?.optJSONArray("items")))
        }
    }

    private suspend fun request(session: SpotifyConnection, builder: Request.Builder): JSONObject {
        if (activeConnection() != session.connectionId) throw IOException("Spotify account changed")
        val request = builder.header("Authorization", "Bearer ${session.bearer}")
            .header("Client-Token", session.clientToken).header("app-platform", "WebPlayer")
            .header("Origin", "https://open.spotify.com").header("Referer", "https://open.spotify.com/")
            .header("Accept", "application/json").header("User-Agent", "Mozilla/5.0").build()
        val root = JSONObject(DiscoveryRequestCoordinator.network { http.catalogRequest(request, 512 * 1024L) })
        val errors = root.optJSONArray("errors")
        if (errors != null) {
            val expired = (0 until errors.length()).any {
                errors.optJSONObject(it)?.optJSONObject("extensions")?.optString("code") in setOf("UNAUTHENTICATED", "UNAUTHORIZED")
            }
            if (expired) throw CatalogHttpException(401, null)
        }
        return root
    }

    private suspend fun <T> optional(block: suspend () -> T): T? = try { block() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (response: CatalogHttpException) {
        if (response.status == 401 || response.status == 429) throw response
        null
    } catch (_: Exception) { null }
}

internal fun spotifyRecommendationTracks(root: JSONObject): List<MusicTrack> =
    spotifyTracks(root.optJSONArray("tracks")).ifEmpty { spotifyTracks(root.optJSONArray("items")) }

private fun spotifyTracks(items: JSONArray?): List<MusicTrack> = (0 until minOf(items?.length() ?: 0, 100)).mapNotNull { index ->
    val item = items?.optJSONObject(index) ?: return@mapNotNull null
    val row = item.optJSONObject("item")?.optJSONObject("data") ?: item.optJSONObject("track") ?: item
    val kind = row.optString("__typename", row.optString("type", "Track"))
    if (!kind.equals("Track", true) || !row.optBoolean("is_playable", true)) return@mapNotNull null
    val uri = row.optString("uri")
    val id = row.optString("id").ifBlank { uri.removePrefix("spotify:track:") }.takeIf { it.matches(Regex("[A-Za-z0-9]{22}")) }
        ?: return@mapNotNull null
    val title = row.optString("name").ifBlank { return@mapNotNull null }
    val artists = row.optJSONArray("artists") ?: row.optJSONObject("artists")?.optJSONArray("items")
    val credits = (0 until (artists?.length() ?: 0)).mapNotNull {
        val artist = artists?.optJSONObject(it)
        (artist?.optJSONObject("profile") ?: artist)?.optString("name")?.takeIf(String::isNotBlank)
    }
    if (credits.isEmpty()) return@mapNotNull null
    val duration = row.optLong("duration_ms", row.optLong("durationMs", row.optJSONObject("duration")?.optLong("totalMilliseconds") ?: 0))
    val album = (row.optJSONObject("albumOfTrack") ?: row.optJSONObject("album"))?.optString("name").orEmpty()
    MusicTrack(id, title, credits.joinToString(", "), album, duration, "", "", primaryArtists = credits,
        isrc = row.optJSONObject("external_ids")?.optString("isrc").orEmpty())
}.distinctBy(MusicTrack::id)

internal fun strictRecommendationMatch(seed: MusicTrack, candidates: List<MusicTrack>): MusicTrack? {
    val matches = candidates.filter { RecordingIdentity.same(seed, it, requireAlbum = false) }
    val first = matches.firstOrNull() ?: return null
    return first.takeIf { matches.all { match -> RecordingIdentity.same(first, match, requireAlbum = true) } }
}
