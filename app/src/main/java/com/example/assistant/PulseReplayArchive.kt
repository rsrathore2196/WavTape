package com.example.assistant

import android.content.Context
import android.util.AtomicFile
import com.example.data.cache.RecommendationTrackCodec
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.YearMonth

internal fun pulseReplayArchiveDirectory(context: Context): File =
    context.noBackupFilesDir.resolve("pulse-replay-archive-v1")

/** A closed month is written once, whichever arrives first: the background job or a Replay viewer. */
internal object PulseReplayArchive {
    private val lock = Mutex()

    suspend fun getOrCreate(
        directory: File,
        month: YearMonth,
        repair: (suspend (PulseReplaySnapshot) -> PulseReplaySnapshot)? = null,
        create: suspend () -> PulseReplaySnapshot
    ): PulseReplaySnapshot =
        lock.withLock {
            val file = AtomicFile(directory.resolve("$month.json"))
            read(file, month)?.let { archived ->
                val repaired = if (repair != null) repair(archived) else archived
                if (repaired != archived) {
                    writeAtomic(file, repaired)
                }
                return@withLock repaired
            }
            val snapshot = create()
            check(snapshot.month == month)
            writeAtomic(file, snapshot)
            directory.listFiles { item -> item.extension == "json" && item != file.baseFile }
                .orEmpty().sortedByDescending(File::getName).drop(11)
                .forEach { AtomicFile(it).delete() }
            snapshot
        }

    suspend fun updateArtworkOnly(
        directory: File,
        month: YearMonth,
        transform: (PulseReplaySnapshot) -> PulseReplaySnapshot
    ): PulseReplaySnapshot? = lock.withLock {
        val file = AtomicFile(directory.resolve("$month.json"))
        val archived = read(file, month) ?: return@withLock null
        val updated = transform(archived)
        if (updated != archived) {
            writeAtomic(file, updated)
        }
        updated
    }

    private fun writeAtomic(file: AtomicFile, snapshot: PulseReplaySnapshot) {
        val output = file.startWrite()
        try {
            output.write(encode(snapshot).toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
    }

    private fun read(file: AtomicFile, month: YearMonth): PulseReplaySnapshot? {
        return try {
            val json = JSONObject(String(file.readFully(), Charsets.UTF_8))
            if (json.getString("month") == month.toString()) decode(json) else null
        } catch (_: IOException) {
            null
        } catch (_: org.json.JSONException) {
            null
        }
    }

    private fun encode(snapshot: PulseReplaySnapshot) = JSONObject().apply {
        put("month", snapshot.snapshotMonth)
        put("millis", snapshot.totalMillis)
        put("plays", snapshot.totalPlays)
        put("minutes", snapshot.totalMinutes)
        put("hours", snapshot.totalHours)
        put("songCount", snapshot.distinctSongs)
        put("artistCount", snapshot.distinctArtists)
        put("albumCount", snapshot.distinctAlbums)
        put("collage", JSONArray(snapshot.collageArtworkUrls))
        put("daily", JSONObject(snapshot.dailyMillis))
        put("genres", JSONArray(snapshot.topGenres))
        put("songs", JSONArray(snapshot.topSongs.map {
            JSONObject().put("id", it.trackId).put("title", it.title).put("artist", it.artist)
                .put("album", it.album).put("cover", it.coverUrl).put("millis", it.listenedMs).put("plays", it.plays)
        }))
        put("artists", JSONArray(snapshot.topArtists.map {
            JSONObject().put("id", it.artistId).put("name", it.name).put("image", it.imageUrl)
                .put("millis", it.listenedMs).put("plays", it.plays).put("artworkTrackId", it.artworkTrackId)
        }))
        put("albums", JSONArray(snapshot.topAlbums.map {
            JSONObject().put("title", it.title).put("artist", it.artist).put("cover", it.coverUrl)
                .put("millis", it.listenedMs).put("trackId", it.trackId)
        }))
        snapshot.peakDay?.let {
            put("day", JSONObject().put("date", it.dateIso).put("number", it.dayOfMonth).put("month", it.monthName)
                .put("millis", it.listenedMs).put("track", it.topTrackTitle).put("cover", it.topTrackCoverUrl)
                .put("trackId", it.topTrackId).put("artist", it.topTrackArtist))
        }
        snapshot.peakHour?.let {
            put("hour", JSONObject().put("number", it.hour24).put("label", it.displayLabel).put("title", it.title)
                .put("subtitle", it.subtitle).put("weights", JSONArray(it.hourlyWeights.map(Float::toDouble))))
        }
        snapshot.topArtistSoundtrack?.let { put("artistSoundtrack", RecommendationTrackCodec.encodeArray(listOf(it))) }
        snapshot.monthSongSoundtrack?.let { put("songSoundtrack", RecommendationTrackCodec.encodeArray(listOf(it))) }
    }

    private fun decode(json: JSONObject): PulseReplaySnapshot {
        val daily = json.getJSONObject("daily")
        return PulseReplaySnapshot(
            snapshotMonth = json.getString("month"),
            totalMillis = json.getLong("millis"),
            totalPlays = json.getLong("plays"),
            totalMinutes = json.getInt("minutes"),
            totalHours = json.getInt("hours"),
            distinctSongs = json.getInt("songCount"),
            distinctArtists = json.getInt("artistCount"),
            distinctAlbums = json.getInt("albumCount"),
            collageArtworkUrls = json.getJSONArray("collage").readEach { getString(it) },
            dailyMillis = daily.keys().asSequence().associateWith { daily.getLong(it) },
            peakDay = json.optJSONObject("day")?.let {
                PulseReplayPeakDay(it.getString("date"), it.getInt("number"), it.getString("month"),
                    it.getLong("millis"), it.getString("track"), it.getString("cover"), it.getString("trackId"),
                    it.optString("artist", ""))
            },
            peakHour = json.optJSONObject("hour")?.let {
                PulseReplayPeakHour(it.getInt("number"), it.getString("label"), it.getString("title"),
                    it.getString("subtitle"), it.getJSONArray("weights").readEach { getDouble(it).toFloat() })
            },
            topGenres = json.getJSONArray("genres").readEach { getString(it) },
            topArtists = json.getJSONArray("artists").readEach {
                val row = getJSONObject(it)
                PulseReplayArtist(row.getString("id"), row.getString("name"), row.getString("image"),
                    row.getLong("millis"), row.getLong("plays"), row.getString("artworkTrackId"))
            },
            topSongs = json.getJSONArray("songs").readEach {
                val row = getJSONObject(it)
                PulseReplayTrack(row.getString("id"), row.getString("title"), row.getString("artist"),
                    row.getString("album"), row.getString("cover"), row.getLong("millis"), row.getLong("plays"))
            },
            topAlbums = json.getJSONArray("albums").readEach {
                val row = getJSONObject(it)
                PulseReplayAlbum(row.getString("title"), row.getString("artist"), row.getString("cover"),
                    row.getLong("millis"), row.getString("trackId"))
            },
            topArtistSoundtrack = json.optJSONArray("artistSoundtrack")?.let { RecommendationTrackCodec.decode(it, 1).firstOrNull() },
            monthSongSoundtrack = json.optJSONArray("songSoundtrack")?.let { RecommendationTrackCodec.decode(it, 1).firstOrNull() }
        )
    }

    private fun <T> JSONArray.readEach(read: JSONArray.(Int) -> T): List<T> =
        List(length()) { read(it) }
}
