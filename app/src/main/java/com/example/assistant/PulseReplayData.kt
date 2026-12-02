package com.example.assistant

import android.content.Context
import com.example.data.local.ListeningTotal
import com.example.data.repository.ArtistPhotoRepository
import com.example.data.repository.CatalogNames
import com.example.data.repository.ListeningStatsRepository
import com.example.data.repository.ListeningSummary
import com.example.data.repository.PulseReplayRaw
import com.example.performance.AppDispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

internal data class PulseReplayTrack(
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String,
    val listenedMs: Long,
    val plays: Long
)

internal data class PulseReplayArtist(
    val artistId: String,
    val name: String,
    val imageUrl: String,
    val listenedMs: Long,
    val plays: Long
)

internal data class PulseReplayAlbum(
    val title: String,
    val artist: String,
    val coverUrl: String,
    val listenedMs: Long,
    val trackId: String = ""
)

internal data class PulseReplayPeakDay(
    val dateIso: String,
    val dayOfMonth: Int,
    val monthName: String,
    val listenedMs: Long,
    val topTrackTitle: String,
    val topTrackCoverUrl: String,
    val topTrackId: String
)

internal data class PulseReplayPeakHour(
    val hour24: Int,
    val displayLabel: String,
    val title: String,
    val subtitle: String,
    val hourlyWeights: List<Float>
)

internal data class PulseReplaySnapshot(
    val year: Int,
    val snapshotMonth: String,
    val updatedOnLabel: String,
    val nextUpdateLabel: String,
    val totalMillis: Long,
    val totalPlays: Long,
    val totalMinutes: Int,
    val totalHours: Int,
    val distinctSongs: Int,
    val distinctArtists: Int,
    val distinctAlbums: Int,
    val collageArtworkUrls: List<String>,
    val dailyMillis: Map<String, Long>,
    val peakDay: PulseReplayPeakDay?,
    val peakHour: PulseReplayPeakHour?,
    val topGenres: List<String>,
    val topArtists: List<PulseReplayArtist>,
    val topSongs: List<PulseReplayTrack>,
    val topAlbums: List<PulseReplayAlbum>,
    val builtOnEpochDay: Long
) {
    val hasData: Boolean
        get() = totalMillis > 0L || totalPlays > 0L || topSongs.isNotEmpty() || topArtists.isNotEmpty()

    val month: YearMonth get() = YearMonth.parse(snapshotMonth)
    val monthLabel: String get() = month.month.getDisplayName(TextStyle.FULL, Locale.getDefault())
    val periodLabel: String get() = month.format(DateTimeFormatter.ofPattern("MMM yyyy", Locale.getDefault()))
}

/** Monday-to-Sunday weeks, including partial weeks at either edge of the month. */
internal fun replayMonthWeeks(month: YearMonth): List<List<LocalDate?>> {
    val first = month.atDay(1)
    val offset = first.dayOfWeek.value - 1
    val weeks = (offset + month.lengthOfMonth() + 6) / 7
    return List(weeks) { week -> List(7) { weekday ->
        val day = week * 7 + weekday - offset + 1
        day.takeIf { it in 1..month.lengthOfMonth() }?.let(month::atDay)
    } }
}

/**
 * Builds and persists the monthly Pulse Replay snapshot derived from local Listening Stats.
 * Refreshes daily from the active calendar month.
 */
internal object PulseReplayStore {
    private const val SNAPSHOT_FILE = "pulse_replay_monthly_v2.json"

    fun monthlyScheduleLabels(today: LocalDate = LocalDate.now()): Pair<String, String> {
        val locale = Locale.getDefault()
        val currentMonthShort = today.month.getDisplayName(TextStyle.SHORT, locale)
        val nextMonthShort = today.plusMonths(1).month.getDisplayName(TextStyle.SHORT, locale)
        return "Updated $currentMonthShort ${today.dayOfMonth}" to "Next month $nextMonthShort 1"
    }

    suspend fun loadOrRefresh(
        context: Context,
        repository: ListeningStatsRepository,
        forceRefresh: Boolean = false,
        today: LocalDate = LocalDate.now()
    ): PulseReplaySnapshot = withContext(AppDispatchers.Io) {
        val monthKey = YearMonth.from(today).toString()
        val file = File(context.applicationContext.noBackupFilesDir, SNAPSHOT_FILE)

        val cached = if (!forceRefresh) readSnapshot(file) else null
        val cacheValid = cached != null &&
            cached.snapshotMonth == monthKey &&
            cached.builtOnEpochDay == today.toEpochDay() &&
            cached.hasData

        if (cacheValid) {
            val (updatedLabel, nextLabel) = monthlyScheduleLabels(today)
            return@withContext cached!!.copy(
                updatedOnLabel = updatedLabel,
                nextUpdateLabel = nextLabel
            )
        }

        val raw = repository.pulseReplayRaw(YearMonth.from(today))
        val built = withContext(AppDispatchers.CpuBounded) {
            buildSnapshot(raw, today)
        }
        writeSnapshot(file, built)
        built
    }

    internal fun buildSnapshot(raw: PulseReplayRaw, today: LocalDate): PulseReplaySnapshot {
        val locale = Locale.getDefault()
        val zone = ZoneId.systemDefault()
        val (updatedLabel, nextLabel) = monthlyScheduleLabels(today)
        val monthKey = YearMonth.from(today).toString()

        // Aggregate songs and artists using the same canonical summary rules as Listening Stats.
        val summary = ListeningSummary.from(raw.songs, raw.artists, artistLimit = 5)
        val totalMillis = summary.millis
        val totalPlays = summary.plays
        val totalMinutes = when {
            totalMillis <= 0L -> 0
            totalMillis < 60_000L -> (totalMillis / 60_000.0).roundToInt().coerceAtLeast(1)
            else -> (totalMillis / 60_000.0).roundToInt()
        }
        val totalHours = (totalMillis / 3_600_000L).toInt()

        // Merge all unique song rows (even with 0 qualified plays if listenedMs > 0) for top tracks fallback.
        val mergedSongRows = raw.songs
            .groupBy { it.identity }
            .values
            .map { group ->
                group.first().copy(
                    listenedMs = group.sumOf { it.listenedMs },
                    plays = group.sumOf { it.plays },
                    coverUrl = group.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty()
                )
            }
            .filter { it.listenedMs > 0L || it.plays > 0L }
            .sortedWith(
                compareByDescending<ListeningTotal> { it.plays }
                    .thenByDescending { it.listenedMs }
                    .thenBy { it.identity }
            )

        val topSongRows = if (summary.songs.isNotEmpty()) summary.songs else mergedSongRows.take(5)
        val topSongs = topSongRows.take(5).map { row ->
            val saved = raw.tracksById[row.trackId]
            val resolvedCover = row.coverUrl.ifBlank { saved?.coverUrl.orEmpty() }
                .ifBlank { mergedSongRows.firstOrNull { it.identity == row.identity }?.coverUrl.orEmpty() }
            val resolvedAlbum = saved?.album?.takeIf { it.isNotBlank() }.orEmpty()
            PulseReplayTrack(
                trackId = row.trackId,
                title = row.title.ifBlank { saved?.title.orEmpty() },
                artist = row.artist.ifBlank { saved?.artist.orEmpty() },
                album = resolvedAlbum,
                coverUrl = resolvedCover,
                listenedMs = row.listenedMs,
                plays = row.plays
            )
        }

        // Map artist name -> fallback cover from their most listened song when portrait isn't cached yet.
        val artistFallbackCover = HashMap<String, String>()
        mergedSongRows.forEach { song ->
            val cover = song.coverUrl.ifBlank { raw.tracksById[song.trackId]?.coverUrl.orEmpty() }
            if (cover.isNotBlank()) {
                val norm = CatalogNames.normalize(song.artist)
                if (norm.isNotBlank()) artistFallbackCover.putIfAbsent(norm, cover)
                song.artist.split(',', '&', ';').forEach { part ->
                    val token = CatalogNames.normalize(part)
                    if (token.isNotBlank()) artistFallbackCover.putIfAbsent(token, cover)
                }
            }
        }

        val topArtists = summary.artists.take(5).map { row ->
            val cached = ArtistPhotoRepository.cachedArtist(row.artist)
            val resolvedArtist = if (cached.id.isBlank() && row.artistId.startsWith("UC")) {
                cached.copy(id = row.artistId)
            } else {
                cached
            }
            val photo = ArtistPhotoRepository.initialPhoto(resolvedArtist)
                ?.takeIf { it.isNotBlank() }
                ?: artistFallbackCover[CatalogNames.normalize(row.artist)]
                ?: row.coverUrl
            PulseReplayArtist(
                artistId = resolvedArtist.id.ifBlank { row.artistId },
                name = row.artist,
                imageUrl = photo,
                listenedMs = row.listenedMs,
                plays = row.plays
            )
        }

        // Build top albums & distinct album count from saved tracks + occurrences.
        val albumTotals = LinkedHashMap<String, MutableAlbumAcc>()
        val albumByTrackId = HashMap<String, String>()
        raw.tracksById.forEach { (id, entity) ->
            if (entity.album.isNotBlank()) albumByTrackId[id] = entity.album.trim()
        }
        raw.occurrences.forEach { occ ->
            if (occ.album.isNotBlank()) albumByTrackId.putIfAbsent(occ.trackId, occ.album.trim())
        }
        mergedSongRows.forEach { row ->
            val saved = raw.tracksById[row.trackId]
            val albumTitle = albumByTrackId[row.trackId]
                ?.takeIf { it.isNotBlank() && !it.equals("Unknown Album", ignoreCase = true) }
                ?: row.title.takeIf { it.isNotBlank() }
                ?: return@forEach
            val key = CatalogNames.normalize(albumTitle).ifBlank { albumTitle.lowercase(Locale.ROOT) }
            val cover = row.coverUrl.ifBlank { saved?.coverUrl.orEmpty() }
            val existing = albumTotals[key]
            if (existing == null) {
                albumTotals[key] = MutableAlbumAcc(
                    title = albumTitle,
                    artist = row.artist.ifBlank { saved?.artist.orEmpty() },
                    coverUrl = cover,
                    listenedMs = row.listenedMs,
                    trackId = row.trackId
                )
            } else {
                existing.listenedMs += row.listenedMs
                if (existing.coverUrl.isBlank() && cover.isNotBlank()) {
                    existing.coverUrl = cover
                    existing.trackId = row.trackId
                }
            }
        }
        val topAlbums = albumTotals.values
            .sortedByDescending { it.listenedMs }
            .take(5)
            .map { PulseReplayAlbum(it.title, it.artist, it.coverUrl, it.listenedMs, it.trackId) }

        // Build daily heatmap map & biggest day + top track on that day.
        val dailyTotals = LinkedHashMap<String, Long>()
        val dailyTrackGroups = LinkedHashMap<String, MutableList<ListeningTotal>>()
        raw.dailySongs.forEach { row ->
            if (row.bucket.length == 10 && row.listenedMs > 0L) {
                dailyTotals[row.bucket] = (dailyTotals[row.bucket] ?: 0L) + row.listenedMs
                dailyTrackGroups.getOrPut(row.bucket) { mutableListOf() }.add(row)
            }
        }
        val peakEntry = dailyTotals.maxByOrNull { it.value }
        val peakDay = peakEntry?.let { (dateIso, dayMillis) ->
            runCatching { LocalDate.parse(dateIso) }.getOrNull()?.let { date ->
                val topRow = dailyTrackGroups[dateIso]
                    ?.maxByOrNull { it.listenedMs }
                val cover = topRow?.coverUrl?.ifBlank { raw.tracksById[topRow.trackId]?.coverUrl.orEmpty() }.orEmpty()
                PulseReplayPeakDay(
                    dateIso = dateIso,
                    dayOfMonth = date.dayOfMonth,
                    monthName = date.month.getDisplayName(TextStyle.FULL, locale),
                    listenedMs = dayMillis,
                    topTrackTitle = topRow?.title.orEmpty(),
                    topTrackCoverUrl = cover,
                    topTrackId = topRow?.trackId.orEmpty()
                )
            }
        }

        // Build 24-hour listening distribution & peak hour persona.
        val hourMillis = LongArray(24)
        raw.occurrences.forEach { occ ->
            val duration = occ.playedDurationMs.coerceAtLeast(0L)
            if (duration > 0L && occ.timestamp > 0L) {
                val hour = Instant.ofEpochMilli(occ.timestamp).atZone(zone).hour
                hourMillis[hour] += duration
            }
        }
        val maxHourMs = hourMillis.maxOrNull() ?: 0L
        val peakHour = if (maxHourMs > 0L) {
            val bestHour = hourMillis.indices.maxByOrNull { hourMillis[it] } ?: 18
            val weights = hourMillis.map { (it.toFloat() / maxHourMs.toFloat()).coerceIn(0f, 1f) }
            val (personaTitle, personaSub) = hourPersona(bestHour)
            PulseReplayPeakHour(
                hour24 = bestHour,
                displayLabel = formatHour12(bestHour),
                title = personaTitle,
                subtitle = personaSub,
                hourlyWeights = weights
            )
        } else null

        // Build Top Genres from listening occurrences + saved track metadata (genre / language fallback).
        val genreWeights = LinkedHashMap<String, Long>()
        fun addGenre(rawLabel: String?, ms: Long) {
            if (rawLabel.isNullOrBlank() || ms <= 0L) return
            val cleaned = publicMusicGenre(rawLabel)
                ?: rawLabel.split(',', '/', ';', '|')
                    .map { it.trim() }
                    .firstOrNull { it.length in 2..28 && !it.equals("unknown", true) && !it.equals("music", true) }
                ?: return
            val normalizedKey = cleaned.lowercase(Locale.ROOT)
            val display = cleaned.split(' ').joinToString(" ") { word ->
                word.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase(locale) else ch.toString() }
            }
            val existingKey = genreWeights.keys.firstOrNull { it.equals(normalizedKey, ignoreCase = true) } ?: display
            genreWeights[existingKey] = (genreWeights[existingKey] ?: 0L) + ms
        }
        raw.occurrences.forEach { occ ->
            val ms = occ.playedDurationMs.coerceAtLeast(1L)
            val saved = raw.tracksById[occ.trackId]
            val genreVal = occ.genre.ifBlank { saved?.genre.orEmpty() }
            if (genreVal.isNotBlank()) {
                genreVal.split(',', ';', '/').forEach { token -> addGenre(token.trim(), ms) }
            }
            val langVal = occ.language.ifBlank { saved?.language.orEmpty() }
            if (langVal.isNotBlank() && !langVal.equals("unknown", ignoreCase = true)) {
                addGenre(langVal, (ms * 0.55).toLong().coerceAtLeast(1L))
            }
        }
        if (genreWeights.isEmpty()) {
            mergedSongRows.forEach { row ->
                val saved = raw.tracksById[row.trackId]
                val ms = row.listenedMs.coerceAtLeast(1L)
                if (!saved?.genre.isNullOrBlank()) {
                    saved!!.genre.split(',', ';', '/').forEach { addGenre(it.trim(), ms) }
                } else if (!saved?.language.isNullOrBlank()) {
                    addGenre(saved!!.language, ms)
                }
            }
        }
        val topGenres = genreWeights.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(5)

        // Collage artworks: unique covers from top songs, albums, and merged history.
        val collageUrls = buildList {
            topSongs.forEach { if (it.coverUrl.isNotBlank()) add(it.coverUrl) }
            topAlbums.forEach { if (it.coverUrl.isNotBlank()) add(it.coverUrl) }
            mergedSongRows.forEach { row ->
                val c = row.coverUrl.ifBlank { raw.tracksById[row.trackId]?.coverUrl.orEmpty() }
                if (c.isNotBlank()) add(c)
            }
        }.distinct().take(15)

        return PulseReplaySnapshot(
            year = raw.year,
            snapshotMonth = monthKey,
            updatedOnLabel = updatedLabel,
            nextUpdateLabel = nextLabel,
            totalMillis = totalMillis,
            totalPlays = totalPlays,
            totalMinutes = totalMinutes,
            totalHours = totalHours,
            distinctSongs = summary.songCount.coerceAtLeast(mergedSongRows.size),
            distinctArtists = summary.artistCount.coerceAtLeast(topArtists.size),
            distinctAlbums = albumTotals.size.coerceAtLeast(topAlbums.size),
            collageArtworkUrls = collageUrls,
            dailyMillis = dailyTotals,
            peakDay = peakDay,
            peakHour = peakHour,
            topGenres = topGenres,
            topArtists = topArtists,
            topSongs = topSongs,
            topAlbums = topAlbums,
            builtOnEpochDay = today.toEpochDay()
        )
    }

    private class MutableAlbumAcc(
        val title: String,
        val artist: String,
        var coverUrl: String,
        var listenedMs: Long,
        var trackId: String
    )

    private fun formatHour12(hour24: Int): String = when {
        hour24 == 0 -> "12 AM"
        hour24 < 12 -> "$hour24 AM"
        hour24 == 12 -> "12 PM"
        else -> "${hour24 - 12} PM"
    }

    private fun hourPersona(hour24: Int): Pair<String, String> = when (hour24) {
        in 0..4 -> "Midnight Drift" to "Late nights were when the music came out."
        in 5..8 -> "Early Riser" to "Quiet mornings set your daily rhythm."
        in 9..11 -> "Morning Spark" to "Late mornings kept your queue alive."
        in 12..16 -> "Afternoon Flow" to "Afternoons were your personal soundtrack."
        in 17..20 -> "Golden Hour" to "Evenings were when the music came out."
        else -> "Night Owl" to "After-dark sessions hit the hardest."
    }

    private fun writeSnapshot(file: File, snapshot: PulseReplaySnapshot) {
        runCatching {
            val json = JSONObject().apply {
                put("year", snapshot.year)
                put("snapshotMonth", snapshot.snapshotMonth)
                put("updatedOnLabel", snapshot.updatedOnLabel)
                put("nextUpdateLabel", snapshot.nextUpdateLabel)
                put("totalMillis", snapshot.totalMillis)
                put("totalPlays", snapshot.totalPlays)
                put("totalMinutes", snapshot.totalMinutes)
                put("totalHours", snapshot.totalHours)
                put("distinctSongs", snapshot.distinctSongs)
                put("distinctArtists", snapshot.distinctArtists)
                put("distinctAlbums", snapshot.distinctAlbums)
                put("builtOnEpochDay", snapshot.builtOnEpochDay)
                put("collage", JSONArray(snapshot.collageArtworkUrls))
                put("topGenres", JSONArray(snapshot.topGenres))
                put("dailyMillis", JSONObject().apply {
                    snapshot.dailyMillis.forEach { (k, v) -> put(k, v) }
                })
                snapshot.peakDay?.let { day ->
                    put("peakDay", JSONObject().apply {
                        put("dateIso", day.dateIso)
                        put("dayOfMonth", day.dayOfMonth)
                        put("monthName", day.monthName)
                        put("listenedMs", day.listenedMs)
                        put("topTrackTitle", day.topTrackTitle)
                        put("topTrackCoverUrl", day.topTrackCoverUrl)
                        put("topTrackId", day.topTrackId)
                    })
                }
                snapshot.peakHour?.let { hour ->
                    put("peakHour", JSONObject().apply {
                        put("hour24", hour.hour24)
                        put("displayLabel", hour.displayLabel)
                        put("title", hour.title)
                        put("subtitle", hour.subtitle)
                        put("weights", JSONArray(hour.hourlyWeights.map { it.toDouble() }))
                    })
                }
                put("topArtists", JSONArray().apply {
                    snapshot.topArtists.forEach { a ->
                        put(JSONObject().apply {
                            put("artistId", a.artistId)
                            put("name", a.name)
                            put("imageUrl", a.imageUrl)
                            put("listenedMs", a.listenedMs)
                            put("plays", a.plays)
                        })
                    }
                })
                put("topSongs", JSONArray().apply {
                    snapshot.topSongs.forEach { s ->
                        put(JSONObject().apply {
                            put("trackId", s.trackId)
                            put("title", s.title)
                            put("artist", s.artist)
                            put("album", s.album)
                            put("coverUrl", s.coverUrl)
                            put("listenedMs", s.listenedMs)
                            put("plays", s.plays)
                        })
                    }
                })
                put("topAlbums", JSONArray().apply {
                    snapshot.topAlbums.forEach { alb ->
                        put(JSONObject().apply {
                            put("title", alb.title)
                            put("artist", alb.artist)
                            put("coverUrl", alb.coverUrl)
                            put("listenedMs", alb.listenedMs)
                            put("trackId", alb.trackId)
                        })
                    }
                })
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.toString())
            if (!tmp.renameTo(file)) {
                file.writeText(json.toString())
                tmp.delete()
            }
        }
    }

    private fun readSnapshot(file: File): PulseReplaySnapshot? = runCatching {
        if (!file.isFile) return null
        val json = JSONObject(file.readText())
        val collage = json.optJSONArray("collage")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
        }.orEmpty()
        val genres = json.optJSONArray("topGenres")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
        }.orEmpty()
        val daily = LinkedHashMap<String, Long>().apply {
            val obj = json.optJSONObject("dailyMillis")
            obj?.keys()?.forEach { k -> put(k, obj.optLong(k, 0L)) }
        }
        val peakDay = json.optJSONObject("peakDay")?.let { d ->
            PulseReplayPeakDay(
                dateIso = d.optString("dateIso"),
                dayOfMonth = d.optInt("dayOfMonth", 1),
                monthName = d.optString("monthName"),
                listenedMs = d.optLong("listenedMs", 0L),
                topTrackTitle = d.optString("topTrackTitle"),
                topTrackCoverUrl = d.optString("topTrackCoverUrl"),
                topTrackId = d.optString("topTrackId")
            )
        }
        val peakHour = json.optJSONObject("peakHour")?.let { h ->
            val wArr = h.optJSONArray("weights")
            val weights = if (wArr != null && wArr.length() == 24) {
                (0 until 24).map { wArr.optDouble(it, 0.0).toFloat() }
            } else List(24) { 0f }
            PulseReplayPeakHour(
                hour24 = h.optInt("hour24", 18),
                displayLabel = h.optString("displayLabel", "6 PM"),
                title = h.optString("title", "Golden Hour"),
                subtitle = h.optString("subtitle", "Evenings were when the music came out."),
                hourlyWeights = weights
            )
        }
        val artists = json.optJSONArray("topArtists")?.let { arr ->
            (0 until arr.length()).mapNotNull { idx ->
                val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                PulseReplayArtist(
                    artistId = o.optString("artistId"),
                    name = o.optString("name"),
                    imageUrl = o.optString("imageUrl"),
                    listenedMs = o.optLong("listenedMs"),
                    plays = o.optLong("plays")
                )
            }
        }.orEmpty()
        val songs = json.optJSONArray("topSongs")?.let { arr ->
            (0 until arr.length()).mapNotNull { idx ->
                val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                PulseReplayTrack(
                    trackId = o.optString("trackId"),
                    title = o.optString("title"),
                    artist = o.optString("artist"),
                    album = o.optString("album"),
                    coverUrl = o.optString("coverUrl"),
                    listenedMs = o.optLong("listenedMs"),
                    plays = o.optLong("plays")
                )
            }
        }.orEmpty()
        val albums = json.optJSONArray("topAlbums")?.let { arr ->
            (0 until arr.length()).mapNotNull { idx ->
                val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                PulseReplayAlbum(
                    title = o.optString("title"),
                    artist = o.optString("artist"),
                    coverUrl = o.optString("coverUrl"),
                    listenedMs = o.optLong("listenedMs"),
                    trackId = o.optString("trackId")
                )
            }
        }.orEmpty()

        PulseReplaySnapshot(
            year = json.getInt("year"),
            snapshotMonth = json.getString("snapshotMonth"),
            updatedOnLabel = json.optString("updatedOnLabel"),
            nextUpdateLabel = json.optString("nextUpdateLabel"),
            totalMillis = json.optLong("totalMillis"),
            totalPlays = json.optLong("totalPlays"),
            totalMinutes = json.optInt("totalMinutes"),
            totalHours = json.optInt("totalHours"),
            distinctSongs = json.optInt("distinctSongs"),
            distinctArtists = json.optInt("distinctArtists"),
            distinctAlbums = json.optInt("distinctAlbums"),
            collageArtworkUrls = collage,
            dailyMillis = daily,
            peakDay = peakDay,
            peakHour = peakHour,
            topGenres = genres,
            topArtists = artists,
            topSongs = songs,
            topAlbums = albums,
            builtOnEpochDay = json.optLong("builtOnEpochDay", 0L)
        )
    }.getOrNull()
}
