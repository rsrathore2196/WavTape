package com.example.assistant

import android.content.Context
import java.io.File

import com.example.data.local.ListeningTotal
import com.example.data.model.MusicTrack
import com.example.data.repository.ArtistPhotoRepository
import com.example.data.repository.CatalogNames
import com.example.data.repository.ListeningStatsRepository
import com.example.data.repository.ListeningSummary
import com.example.data.repository.PulseReplayRaw
import com.example.data.repository.RecordingIdentity
import com.example.performance.AppDispatchers
import kotlinx.coroutines.withContext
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
    val plays: Long,
    val artworkTrackId: String = ""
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
    val snapshotMonth: String,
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
    val topArtistSoundtrack: MusicTrack? = null,
    val monthSongSoundtrack: MusicTrack? = null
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

internal fun completedReplayMonth(today: LocalDate): YearMonth = YearMonth.from(today).minusMonths(1)

/** The displayed edition is always the most recently completed calendar month. */
internal object PulseReplayStore {
    suspend fun load(context: Context, today: LocalDate = LocalDate.now()): PulseReplaySnapshot =
        withContext(AppDispatchers.Io) {
            load(pulseReplayArchiveDirectory(context), today) { ListeningStatsRepository.get(context) }
        }

    internal suspend fun load(
        directory: File, today: LocalDate, repository: () -> ListeningStatsRepository
    ): PulseReplaySnapshot = withContext(AppDispatchers.Io) {
        val completedMonth = completedReplayMonth(today)
        PulseReplayArchive.getOrCreate(directory, completedMonth) {
            val history = repository()
            history.flush()
            val raw = history.pulseReplayRaw(completedMonth)
            withContext(AppDispatchers.CpuBounded) { buildSnapshot(raw, completedMonth) }
        }
    }

    internal fun buildSnapshot(raw: PulseReplayRaw, month: YearMonth): PulseReplaySnapshot {
        val locale = Locale.getDefault()
        val zone = ZoneId.systemDefault()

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
        fun soundtrackTrack(row: ListeningTotal): MusicTrack =
            raw.tracksById[row.trackId]?.toMusicTrack() ?: row.track()
        val monthSongSoundtrack = topSongRows.firstOrNull()?.takeIf { it.trackId.isNotBlank() }?.let(::soundtrackTrack)
        val topArtistSoundtrack = summary.artists.firstOrNull()?.let { artist ->
            val name = CatalogNames.normalize(artist.artist)
            // Artist totals retain a representative track ID. Rank the artist's tracks
            // separately so a recent play can't replace their most listened recording.
            mergedSongRows.asSequence().filter { song ->
                song.trackId.isNotBlank() && (song.trackId == artist.trackId ||
                    artist.artistId.isNotBlank() && song.artistId == artist.artistId ||
                    CatalogNames.normalize(song.artist) == name ||
                    name in RecordingIdentity.artistNames(song.track()))
            }.maxWithOrNull(compareBy<ListeningTotal> { it.listenedMs }.thenBy { it.plays })?.let(::soundtrackTrack)
                ?: artist.takeIf { it.trackId.isNotBlank() }?.let(::soundtrackTrack)
        }
        val coverByTrackId = HashMap<String, String>()
        raw.tracksById.forEach { (id, entity) ->
            if (entity.coverUrl.isNotBlank()) coverByTrackId.putIfAbsent(id, entity.coverUrl)
        }
        raw.songs.forEach { row ->
            if (row.trackId.isNotBlank() && row.coverUrl.isNotBlank()) coverByTrackId.putIfAbsent(row.trackId, row.coverUrl)
        }
        raw.dailySongs.forEach { row ->
            if (row.trackId.isNotBlank() && row.coverUrl.isNotBlank()) coverByTrackId.putIfAbsent(row.trackId, row.coverUrl)
        }

        val topSongs = topSongRows.take(5).map { row ->
            val saved = raw.tracksById[row.trackId]
            val resolvedCover = row.coverUrl.ifBlank { coverByTrackId[row.trackId].orEmpty() }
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
            val cover = song.coverUrl.ifBlank { coverByTrackId[song.trackId].orEmpty() }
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
                plays = row.plays,
                artworkTrackId = row.trackId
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
                ?.takeUnless { it.lowercase(Locale.ROOT) in setOf("", "unknown album", "unknown", "single", "youtube music") }
                ?: return@forEach
            val key = CatalogNames.normalize(albumTitle).ifBlank { albumTitle.lowercase(Locale.ROOT) }
            val cover = row.coverUrl.ifBlank { coverByTrackId[row.trackId].orEmpty() }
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
                } else if (existing.trackId.isBlank() && row.trackId.isNotBlank()) {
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
                val cover = topRow?.coverUrl?.ifBlank { coverByTrackId[topRow.trackId].orEmpty() }.orEmpty()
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

        // Genres use genre metadata only. A recording’s language is a separate attribute.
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
        }
        if (genreWeights.isEmpty()) {
            mergedSongRows.forEach { row ->
                val saved = raw.tracksById[row.trackId]
                val ms = row.listenedMs.coerceAtLeast(1L)
                if (!saved?.genre.isNullOrBlank()) {
                    saved.genre.split(',', ';', '/').forEach { addGenre(it.trim(), ms) }
                }
            }
        }
        val topGenres = genreWeights.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(5)

        // Collage artworks: unique covers from top songs, albums, peak day, and merged history.
        val collageUrls = sequence {
            topSongs.forEach { yield(it.coverUrl) }
            topAlbums.forEach { yield(it.coverUrl) }
            peakDay?.let { yield(it.topTrackCoverUrl) }
            mergedSongRows.forEach { row ->
                yield(row.coverUrl.ifBlank { coverByTrackId[row.trackId].orEmpty() })
            }
        }.filter(String::isNotBlank).distinct().take(15).toList()

        return PulseReplaySnapshot(
            snapshotMonth = month.toString(),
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
            topArtistSoundtrack = topArtistSoundtrack,
            monthSongSoundtrack = monthSongSoundtrack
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
}
