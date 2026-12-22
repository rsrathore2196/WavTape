package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.withTransaction
import com.example.data.model.isLocalTrackIdOrSource
import com.example.data.repository.RecordingIdentity
import com.example.data.repository.RecordingVersions
import com.example.downloads.DownloadRecord
import com.example.downloads.DownloadStatus
import com.example.downloads.OfflineDownloads
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.PriorityQueue

internal enum class SmartField(val label: String) {
    ARTIST("Artist"),
    ALBUM("Album"),
    TITLE("Title"),
    GENRE("Genre"),
    LANGUAGE("Language"),
    YEAR("Release year"),
    DURATION("Duration (seconds)"),
    LIKED("Liked"),
    PLAYS("Play count"),
    LAST_PLAYED("Days since last play"),
    SKIP_COUNT("Skip count"),
    LAST_SKIPPED("Days since last skip"),
    ADDED("Days since added"),
    DOWNLOADED("Downloaded"),
    LOCAL("Local file"),
    LOSSLESS("Verified lossless"),
    HI_RES("Indexed Hi-Res PCM"),
    CODEC("Audio codec"),
    BITRATE("Bitrate (kbps)"),
    SAMPLE_RATE("Sample rate (Hz)"),
    BIT_DEPTH("Bit depth (bit)"),
    PLAYLIST("Playlist");

    val flag get() = this in setOf(LIKED, DOWNLOADED, LOCAL, LOSSLESS, HI_RES)
    val text get() = this in setOf(ARTIST, ALBUM, TITLE, GENRE, LANGUAGE, CODEC)
    val dateDays get() = this in setOf(LAST_PLAYED, ADDED, LAST_SKIPPED)
    val playlist get() = this == PLAYLIST
    val audio get() = this in setOf(LOSSLESS, HI_RES, CODEC, BITRATE, SAMPLE_RATE, BIT_DEPTH)
    val listening get() = this in setOf(PLAYS, LAST_PLAYED, SKIP_COUNT, LAST_SKIPPED)

    fun allowedOperators(): List<SmartOperator> = when {
        flag -> listOf(SmartOperator.IS)
        playlist -> listOf(SmartOperator.IN_PLAYLIST, SmartOperator.NOT_IN_PLAYLIST)
        text -> listOf(
            SmartOperator.IS,
            SmartOperator.CONTAINS,
            SmartOperator.NOT_CONTAINS,
            SmartOperator.IS_EMPTY,
            SmartOperator.IS_NOT_EMPTY
        )
        this == LAST_PLAYED || this == LAST_SKIPPED -> listOf(
            SmartOperator.WITHIN_LAST_DAYS,
            SmartOperator.NOT_WITHIN_LAST_DAYS,
            SmartOperator.NEVER_PLAYED,
            SmartOperator.AT_LEAST,
            SmartOperator.AT_MOST,
            SmartOperator.IS
        )
        this == ADDED -> listOf(
            SmartOperator.WITHIN_LAST_DAYS,
            SmartOperator.NOT_WITHIN_LAST_DAYS,
            SmartOperator.AT_LEAST,
            SmartOperator.AT_MOST,
            SmartOperator.IS
        )
        this == PLAYS -> listOf(
            SmartOperator.AT_LEAST,
            SmartOperator.AT_MOST,
            SmartOperator.IS,
            SmartOperator.NEVER_PLAYED
        )
        else -> listOf(SmartOperator.IS, SmartOperator.AT_LEAST, SmartOperator.AT_MOST)
    }
}

internal enum class SmartOperator(val label: String) {
    IS("Is"),
    CONTAINS("Contains"),
    NOT_CONTAINS("Does not contain"),
    IS_EMPTY("Is empty"),
    IS_NOT_EMPTY("Is not empty"),
    AT_LEAST("At least"),
    AT_MOST("At most"),
    NEVER_PLAYED("Never played"),
    WITHIN_LAST_DAYS("Within last X days"),
    NOT_WITHIN_LAST_DAYS("Not within last X days"),
    IN_PLAYLIST("In playlist"),
    NOT_IN_PLAYLIST("Not in playlist");

    val requiresValue: Boolean
        get() = this !in setOf(IS_EMPTY, IS_NOT_EMPTY, NEVER_PLAYED)
}

internal enum class SmartSort(val label: String) {
    TITLE("Title"),
    ARTIST("Artist"),
    MOST_PLAYED("Most played"),
    LEAST_PLAYED("Least played"),
    RECENTLY_PLAYED("Recently played"),
    LEAST_RECENTLY_PLAYED("Least recently heard"),
    RECENTLY_SKIPPED("Recently skipped"),
    RECENTLY_ADDED("Recently added"),
    RANDOM("Random (stable)");

    val usesListening get() = this in setOf(MOST_PLAYED, LEAST_PLAYED, RECENTLY_PLAYED, LEAST_RECENTLY_PLAYED, RECENTLY_SKIPPED)
}

internal data class SmartCondition(val field: SmartField, val operator: SmartOperator, val value: String) {
    fun valid(): Boolean {
        if (operator !in field.allowedOperators()) return false
        return when {
            !operator.requiresValue -> true
            field.flag -> operator == SmartOperator.IS && value in setOf("true", "false")
            field.playlist -> value.toLongOrNull()?.let { it > 0L } == true
            field.text -> value.isNotBlank() && value.length <= 120
            else -> value.toLongOrNull()?.let { it in 0L..1_000_000_000L } == true
        }
    }

    fun summary(playlistNames: Map<Long, String> = emptyMap()): String = when (operator) {
        SmartOperator.IS_EMPTY -> "${field.label} is empty"
        SmartOperator.IS_NOT_EMPTY -> "${field.label} is not empty"
        SmartOperator.NEVER_PLAYED -> if (field == SmartField.LAST_SKIPPED) "Never skipped" else "Never played"
        SmartOperator.IN_PLAYLIST -> "In \"${value.toLongOrNull()?.let(playlistNames::get) ?: "Playlist #$value"}\""
        SmartOperator.NOT_IN_PLAYLIST -> "Not in \"${value.toLongOrNull()?.let(playlistNames::get) ?: "Playlist #$value"}\""
        SmartOperator.WITHIN_LAST_DAYS -> "${field.label.removePrefix("Days since ").replaceFirstChar { it.uppercase() }} within $value d"
        SmartOperator.NOT_WITHIN_LAST_DAYS -> "${field.label.removePrefix("Days since ").replaceFirstChar { it.uppercase() }} not within $value d"
        else -> if (field.flag) "${field.label}: ${if (value == "true") "Yes" else "No"}" else "${field.label} ${operator.label.lowercase(Locale.ROOT)} $value"
    }
}

internal data class SmartConditionGroup(
    val conditions: List<SmartCondition>,
    val any: Boolean = false
) {
    fun valid(): Boolean = conditions.size in 1..12 && conditions.all(SmartCondition::valid)
}

internal data class SmartRules(
    val conditions: List<SmartCondition>,
    val any: Boolean = false,
    val sort: SmartSort = SmartSort.TITLE,
    val limit: Int = 100,
    val groups: List<SmartConditionGroup> = emptyList(),
    val shuffleSeed: Long = 0L,
    val avoidRepeats: Boolean = false
) {
    fun allConditions(): List<SmartCondition> = conditions + groups.flatMap(SmartConditionGroup::conditions)

    val needsAudioInspection: Boolean
        get() = allConditions().any { it.field.audio }

    val needsPlaylistMembership: Boolean
        get() = allConditions().any { it.field.playlist }

    val needsListeningHistory: Boolean
        get() = allConditions().any { it.field.listening } || sort.usesListening || avoidRepeats

    fun valid(): Boolean {
        val total = conditions.size + groups.sumOf { it.conditions.size }
        return total in 1..24 &&
            conditions.all(SmartCondition::valid) &&
            groups.size <= 4 &&
            groups.all(SmartConditionGroup::valid) &&
            limit in 1..1_000
    }

    fun describe(playlistNames: Map<Long, String> = emptyMap()): String {
        val joiner = if (any) " or " else " · "
        val topParts = conditions.take(3).map { it.summary(playlistNames) }
        val groupParts = groups.take(2).map { group ->
            val gJoiner = if (group.any) " or " else " & "
            "(" + group.conditions.take(2).joinToString(gJoiner) { it.summary(playlistNames) } + ")"
        }
        val combined = (topParts + groupParts).joinToString(joiner).ifBlank { "Dynamic rules" }
        val extra = (conditions.size + groups.size) - (topParts.size + groupParts.size)
        val suffix = if (extra > 0) " +$extra more" else ""
        return "Auto-updating · $combined$suffix"
    }

    fun encode(): String = JSONObject()
        .put("any", any)
        .put("sort", sort.name)
        .put("limit", limit)
        .put("conditions", JSONArray(conditions.map(::encodeCondition)))
        .apply {
            if (groups.isNotEmpty()) {
                put("groups", JSONArray(groups.map { group ->
                    JSONObject().put("any", group.any)
                        .put("conditions", JSONArray(group.conditions.map(::encodeCondition)))
                }))
            }
            if (shuffleSeed != 0L) put("shuffleSeed", shuffleSeed)
            if (avoidRepeats) put("avoidRepeats", true)
        }
        .toString()

    companion object {
        private fun encodeCondition(c: SmartCondition): JSONObject =
            JSONObject().put("field", c.field.name).put("operator", c.operator.name).put("value", c.value)

        private fun decodeCondition(row: JSONObject): SmartCondition =
            SmartCondition(
                SmartField.valueOf(row.getString("field")),
                SmartOperator.valueOf(row.getString("operator")),
                row.optString("value", "")
            )

        fun decode(raw: String): SmartRules? = runCatching {
            val json = JSONObject(raw)
            val rows = json.getJSONArray("conditions")
            val top = List(rows.length()) { i -> decodeCondition(rows.getJSONObject(i)) }
            val groups = json.optJSONArray("groups")?.let { arr ->
                List(arr.length()) { i ->
                    val g = arr.getJSONObject(i)
                    val gRows = g.getJSONArray("conditions")
                    SmartConditionGroup(
                        conditions = List(gRows.length()) { j -> decodeCondition(gRows.getJSONObject(j)) },
                        any = g.optBoolean("any", false)
                    )
                }
            }.orEmpty()
            SmartRules(
                conditions = top,
                any = json.optBoolean("any", false),
                sort = SmartSort.valueOf(json.getString("sort")),
                limit = json.getInt("limit"),
                groups = groups,
                shuffleSeed = json.optLong("shuffleSeed", 0L),
                avoidRepeats = json.optBoolean("avoidRepeats", false)
            ).takeIf(SmartRules::valid)
        }.getOrNull()

        fun forArtist(artist: String): SmartRules = SmartRules(
            conditions = listOf(SmartCondition(SmartField.ARTIST, SmartOperator.CONTAINS, artist.trim().take(120))),
            sort = SmartSort.MOST_PLAYED
        )

        fun forAlbum(album: String, artist: String = ""): SmartRules = SmartRules(
            conditions = buildList {
                add(SmartCondition(SmartField.ALBUM, SmartOperator.IS, album.trim().take(120)))
                if (artist.isNotBlank()) add(SmartCondition(SmartField.ARTIST, SmartOperator.CONTAINS, artist.trim().take(120)))
            },
            sort = SmartSort.TITLE
        )

        fun forGenre(genre: String): SmartRules = SmartRules(
            conditions = listOf(SmartCondition(SmartField.GENRE, SmartOperator.CONTAINS, genre.trim().take(120))),
            sort = SmartSort.RECENTLY_ADDED
        )
    }
}

internal enum class SmartPreset(val label: String, val rules: SmartRules) {
    FORGOTTEN(
        "Forgotten Favorites",
        SmartRules(
            listOf(
                SmartCondition(SmartField.LIKED, SmartOperator.IS, "true"),
                SmartCondition(SmartField.LAST_PLAYED, SmartOperator.NOT_WITHIN_LAST_DAYS, "60")
            ),
            sort = SmartSort.LEAST_RECENTLY_PLAYED
        )
    ),
    MOST_PLAYED(
        "Most Played",
        SmartRules(
            listOf(SmartCondition(SmartField.PLAYS, SmartOperator.AT_LEAST, "1")),
            sort = SmartSort.MOST_PLAYED
        )
    ),
    RECENTLY_PLAYED(
        "Recently Played",
        SmartRules(
            listOf(SmartCondition(SmartField.LAST_PLAYED, SmartOperator.WITHIN_LAST_DAYS, "30")),
            sort = SmartSort.RECENTLY_PLAYED
        )
    ),
    RECENT(
        "Recently Added",
        SmartRules(
            listOf(SmartCondition(SmartField.ADDED, SmartOperator.WITHIN_LAST_DAYS, "30")),
            sort = SmartSort.RECENTLY_ADDED
        )
    ),
    UNPLAYED(
        "Unplayed Tracks",
        SmartRules(
            listOf(SmartCondition(SmartField.PLAYS, SmartOperator.IS, "0")),
            sort = SmartSort.RECENTLY_ADDED
        )
    ),
    LOSSLESS(
        "Hi-Res Collection",
        SmartRules(
            listOf(SmartCondition(SmartField.HI_RES, SmartOperator.IS, "true")),
            sort = SmartSort.TITLE
        )
    )
}

@Entity(
    tableName = "smart_playlists",
    foreignKeys = [ForeignKey(
        entity = PlaylistEntity::class,
        parentColumns = ["playlistId"],
        childColumns = ["playlistId"],
        onDelete = ForeignKey.CASCADE
    )]
)
internal data class SmartPlaylistEntity(@PrimaryKey val playlistId: Long, val rules: String)

internal data class SmartPlayCount(val trackId: String, val plays: Long)
internal data class SmartTrackHistory(val trackId: String, val lastPlayedAt: Long, val lastSkippedAt: Long, val skips: Long)
internal data class SmartPlaylistMembership(val playlistId: Long, val trackId: String)
internal data class SmartPlaylistCount(val playlistId: Long, val count: Int)

internal data class SmartRefreshStatus(
    val refreshingIds: Set<Long> = emptySet(),
    val lastRefreshedAt: Map<Long, Long> = emptyMap(),
    val errors: Map<Long, String> = emptyMap()
)

internal data class SmartPreviewResult(
    val matchedCount: Int,
    val totalMatches: Int,
    val samples: List<TrackEntity>
)

@Dao
internal interface SmartPlaylistDao {
    @Query("SELECT * FROM smart_playlists") suspend fun rules(): List<SmartPlaylistEntity>
    @Query("SELECT * FROM smart_playlists") fun observeAll(): Flow<List<SmartPlaylistEntity>>
    @Query("SELECT rules FROM smart_playlists WHERE playlistId = :id") suspend fun rule(id: Long): String?
    @Query("SELECT rules FROM smart_playlists WHERE playlistId = :id") fun observeRule(id: Long): Flow<String?>
    @Upsert suspend fun save(row: SmartPlaylistEntity)
    @Query("SELECT * FROM tracks WHERE (:likedOnly = 0 OR isLiked = 1) AND source != 'PLAYLIST_IMPORT_PENDING' AND id > :after ORDER BY id LIMIT :size")
    suspend fun catalogPage(after: String, size: Int, likedOnly: Boolean): List<TrackEntity>
    @Query("SELECT trackId, SUM(plays) AS plays FROM listening_totals WHERE kind = 'song' AND length(bucket) = 7 GROUP BY trackId")
    suspend fun counts(): List<SmartPlayCount>
    @Query("SELECT trackId, MAX(CASE WHEN playedDurationMs > 0 THEN timestamp ELSE 0 END) AS lastPlayedAt, MAX(CASE WHEN skipped = 1 THEN timestamp ELSE 0 END) AS lastSkippedAt, SUM(CASE WHEN skipped = 1 THEN 1 ELSE 0 END) AS skips FROM listening_events WHERE eventType = 'ACTUAL_PLAY' GROUP BY trackId")
    suspend fun history(): List<SmartTrackHistory>
    @Query("SELECT playlistId, trackId FROM playlist_track_cross_ref")
    suspend fun memberships(): List<SmartPlaylistMembership>
    @Query("SELECT playlistId, COUNT(*) AS count FROM playlist_track_cross_ref GROUP BY playlistId")
    fun observePlaylistCounts(): Flow<List<SmartPlaylistCount>>
}

internal data class SmartCandidate(
    val row: TrackEntity,
    val plays: Long,
    val downloaded: Boolean,
    val verified: Boolean,
    val hiRes: Boolean = false,
    val codec: String = "",
    val sampleRate: Int = 0,
    val bitDepth: Int = 0,
    val bitrateKbps: Int = 0,
    val skips: Long = 0L,
    val lastSkippedAt: Long = 0L,
    val playlistIds: Set<Long> = emptySet()
) {
    val local = isLocalTrackIdOrSource(row.id, row.source)
}

internal class SmartRuleMatcher(private val rules: SmartRules, private val now: Long) {
    private val effectiveSeed = rules.shuffleSeed
    private val ordering: Comparator<SmartCandidate> = when (rules.sort) {
        SmartSort.TITLE -> compareBy<SmartCandidate> { it.row.title.lowercase(Locale.ROOT) }
        SmartSort.ARTIST -> compareBy<SmartCandidate> { it.row.artist.lowercase(Locale.ROOT) }
        SmartSort.MOST_PLAYED -> compareByDescending<SmartCandidate> { it.plays }
            .thenByDescending { it.row.lastPlayedAt }
        SmartSort.LEAST_PLAYED -> compareBy<SmartCandidate> { it.plays }
            .thenBy { if (it.row.lastPlayedAt > 0L) 0 else 1 }
            .thenBy { it.row.lastPlayedAt }
        SmartSort.RECENTLY_PLAYED -> compareByDescending<SmartCandidate> { it.row.lastPlayedAt }
        SmartSort.LEAST_RECENTLY_PLAYED -> compareBy<SmartCandidate> { if (it.row.lastPlayedAt > 0L) 0 else 1 }
            .thenBy { it.row.lastPlayedAt }
        SmartSort.RECENTLY_SKIPPED -> compareByDescending<SmartCandidate> { it.lastSkippedAt }
            .thenByDescending { it.skips }
        SmartSort.RECENTLY_ADDED -> compareByDescending<SmartCandidate> { it.row.addedAt }
        SmartSort.RANDOM -> compareBy<SmartCandidate> { stableHash(it.row.id, effectiveSeed) }
    }.thenBy { it.row.id }

    private val matches = PriorityQueue(rules.limit.coerceAtLeast(1), ordering.reversed())
    private val signatures = mutableMapOf<String, Accepted>()
    private val buckets = mutableMapOf<String, MutableSet<String>>()
    private var totalAccepted = 0

    private data class Accepted(
        val candidate: SmartCandidate,
        val signature: RecordingIdentity.Signature?,
        val albumVersion: Set<String>,
        val keys: List<String>
    )

    private val topPredicates = rules.conditions.map { it to compilePredicate(it) }
    private val groupPredicates = rules.groups.map { group ->
        group.any to group.conditions.map { it to compilePredicate(it) }
    }

    private fun compilePredicate(condition: SmartCondition): (SmartCandidate) -> Boolean {
        val operand = condition.value.trim().lowercase(Locale.ROOT)
        val number = operand.toLongOrNull()
        return { row ->
            when (condition.field) {
                SmartField.ARTIST, SmartField.ALBUM, SmartField.TITLE, SmartField.GENRE, SmartField.LANGUAGE, SmartField.CODEC -> {
                    val actualRaw = when (condition.field) {
                        SmartField.ARTIST -> row.row.artist
                        SmartField.ALBUM -> row.row.album
                        SmartField.TITLE -> row.row.title
                        SmartField.GENRE -> row.row.genre
                        SmartField.LANGUAGE -> row.row.language
                        SmartField.CODEC -> normalizeSmartCodec(row.codec)
                    }
                    val actual = actualRaw.trim().lowercase(Locale.ROOT)
                    val target = if (condition.field == SmartField.CODEC) {
                        normalizeSmartCodec(condition.value).ifBlank { condition.value.trim() }.lowercase(Locale.ROOT)
                    } else operand
                    when (condition.operator) {
                        SmartOperator.IS_EMPTY -> actual.isEmpty() || actual == "unknown"
                        SmartOperator.IS_NOT_EMPTY -> actual.isNotEmpty() && actual != "unknown"
                        SmartOperator.CONTAINS -> target in actual
                        SmartOperator.NOT_CONTAINS -> target !in actual
                        else -> actual == target
                    }
                }
                SmartField.PLAYLIST -> {
                    val target = number
                    if (target == null) false
                    else if (condition.operator == SmartOperator.NOT_IN_PLAYLIST) target !in row.playlistIds
                    else target in row.playlistIds
                }
                SmartField.LIKED -> row.row.isLiked == operand.toBoolean()
                SmartField.LOCAL -> row.local == operand.toBoolean()
                SmartField.DOWNLOADED -> row.downloaded == operand.toBoolean()
                SmartField.LOSSLESS -> row.verified == operand.toBoolean()
                SmartField.HI_RES -> row.hiRes == operand.toBoolean()
                SmartField.PLAYS -> when (condition.operator) {
                    SmartOperator.NEVER_PLAYED -> row.plays == 0L && row.row.lastPlayedAt <= 0L
                    SmartOperator.AT_LEAST -> number != null && row.plays >= number
                    SmartOperator.AT_MOST -> number != null && row.plays <= number
                    else -> number != null && row.plays == number
                }
                SmartField.LAST_PLAYED -> matchDays(row.row.lastPlayedAt, condition.operator, number)
                SmartField.LAST_SKIPPED -> matchDays(row.lastSkippedAt, condition.operator, number)
                SmartField.ADDED -> matchDays(row.row.addedAt, condition.operator, number)
                SmartField.SKIP_COUNT -> compareNumber(row.skips, condition.operator, number)
                SmartField.YEAR -> compareNumber(row.row.year.toLongOrNull(), condition.operator, number)
                SmartField.DURATION -> compareNumber(row.row.durationMs.takeIf { it > 0 }?.div(1000), condition.operator, number)
                SmartField.BITRATE -> compareNumber(row.bitrateKbps.takeIf { it > 0 }?.toLong(), condition.operator, number)
                SmartField.SAMPLE_RATE -> compareNumber(row.sampleRate.takeIf { it > 0 }?.toLong(), condition.operator, number)
                SmartField.BIT_DEPTH -> compareNumber(row.bitDepth.takeIf { it > 0 }?.toLong(), condition.operator, number)
            }
        }
    }

    private fun matchDays(timestamp: Long, operator: SmartOperator, number: Long?): Boolean = when (operator) {
        SmartOperator.NEVER_PLAYED -> timestamp <= 0L
        SmartOperator.WITHIN_LAST_DAYS -> timestamp > 0L && number != null && daysSince(timestamp) <= number
        SmartOperator.NOT_WITHIN_LAST_DAYS -> timestamp <= 0L || (number != null && daysSince(timestamp) > number)
        SmartOperator.AT_LEAST -> timestamp > 0L && number != null && daysSince(timestamp) >= number
        SmartOperator.AT_MOST -> timestamp > 0L && number != null && daysSince(timestamp) <= number
        else -> timestamp > 0L && number != null && daysSince(timestamp) == number
    }

    private fun compareNumber(actual: Long?, operator: SmartOperator, number: Long?): Boolean =
        actual != null && number != null && when (operator) {
            SmartOperator.AT_LEAST -> actual >= number
            SmartOperator.AT_MOST -> actual <= number
            else -> actual == number
        }

    private fun daysSince(timestamp: Long): Long = (now - timestamp).coerceAtLeast(0L) / 86_400_000L

    /** Fast pre-check ignoring audio-inspection fields so expensive byte extraction can be skipped. */
    fun mayMatchWithoutAudio(candidate: SmartCandidate): Boolean {
        if (!rules.needsAudioInspection) return matchesAll(candidate)
        val topResults = topPredicates.map { (cond, pred) -> if (cond.field.audio) true else pred(candidate) }
        val groupResults = groupPredicates.map { (gAny, preds) ->
            val values = preds.map { (cond, pred) -> if (cond.field.audio) true else pred(candidate) }
            if (gAny) values.any { it } else values.all { it }
        }
        val combined = topResults + groupResults
        return if (rules.any) combined.any { it } else combined.all { it }
    }

    private fun matchesAll(candidate: SmartCandidate): Boolean {
        val topResults = topPredicates.map { (_, pred) -> pred(candidate) }
        val groupResults = groupPredicates.map { (gAny, preds) ->
            if (gAny) preds.any { (_, pred) -> pred(candidate) } else preds.all { (_, pred) -> pred(candidate) }
        }
        val combined = topResults + groupResults
        return if (rules.any) combined.any { it } else combined.all { it }
    }

    fun consider(candidate: SmartCandidate) {
        if (!matchesAll(candidate)) return
        val row = candidate.row
        val signature = if (candidate.local) null else RecordingIdentity.signature(row.toMusicTrack())
        val albumVersion = if (candidate.local) emptySet() else RecordingVersions.markers(row.album)
        val keys = listOfNotNull(
            "id:${row.id}",
            signature?.isrc?.let { "isrc:$it" },
            signature?.takeIf { it.title.isNotBlank() && it.artists.isNotEmpty() }
                ?.let { "song:${it.title}:${it.versions.sorted()}" }
        )
        val duplicate = keys.asSequence()
            .flatMap { buckets[it].orEmpty().asSequence() }
            .mapNotNull(signatures::get)
            .firstOrNull { saved ->
                if (saved.candidate.row.id == row.id) true
                else signature != null && saved.signature != null && saved.albumVersion == albumVersion &&
                    RecordingIdentity.same(
                        signature,
                        saved.signature,
                        requireDuration = signature.isrc == null,
                        requireAlbum = true
                    )
            }
        if (duplicate != null) {
            if (ordering.compare(candidate, duplicate.candidate) >= 0) return
            matches.remove(duplicate.candidate)
            remove(duplicate.candidate.row.id)
        } else {
            totalAccepted++
        }
        if (matches.size == rules.limit) {
            if (ordering.compare(candidate, matches.peek()) >= 0) return
            remove(matches.remove().row.id)
        }
        matches.add(candidate)
        signatures[row.id] = Accepted(candidate, signature, albumVersion, keys)
        keys.forEach { buckets.getOrPut(it) { mutableSetOf() }.add(row.id) }
    }

    private fun remove(id: String) {
        signatures.remove(id)?.keys?.forEach { key ->
            buckets[key]?.let { entries ->
                entries.remove(id)
                if (entries.isEmpty()) buckets.remove(key)
            }
        }
    }

    fun totalMatches(): Int = totalAccepted

    fun tracks(): List<TrackEntity> {
        val sorted = matches.sortedWith(ordering)
        val rotated = if (rules.avoidRepeats && sorted.size > 2) rotateTracks(sorted, now) else sorted
        return rotated.map { it.row }
    }

    companion object {
        private fun stableHash(id: String, seed: Long): Long {
            var h = seed xor -0x61c8864680b583ebL
            for (ch in id) {
                h = (h xor ch.code.toLong()) * 0x100000001b3L
            }
            h = h xor (h ushr 30)
            h *= -0x40a7b892e31b1a47L
            h = h xor (h ushr 27)
            h *= -0x6b2fb644ecceee15L
            return h xor (h ushr 31)
        }

        /** Gently spreads artists and pushes recently played tracks (last 24h) back so repeats don't dominate. */
        private fun rotateTracks(sorted: List<SmartCandidate>, now: Long): List<SmartCandidate> {
            val dayAgo = now - 86_400_000L
            val fresh = ArrayDeque<SmartCandidate>()
            val recent = ArrayDeque<SmartCandidate>()
            for (item in sorted) {
                if (item.row.lastPlayedAt > dayAgo) recent.addLast(item) else fresh.addLast(item)
            }
            fun spreadByArtist(pool: ArrayDeque<SmartCandidate>): List<SmartCandidate> {
                val out = ArrayList<SmartCandidate>(pool.size)
                var lastArtist = ""
                while (pool.isNotEmpty()) {
                    val idx = pool.indexOfFirst { it.row.artist.lowercase(Locale.ROOT) != lastArtist }
                    val picked = if (idx >= 0) {
                        val value = pool.elementAt(idx)
                        pool.removeAt(idx)
                        value
                    } else {
                        pool.removeFirst()
                    }
                    lastArtist = picked.row.artist.lowercase(Locale.ROOT)
                    out.add(picked)
                }
                return out
            }
            return spreadByArtist(fresh) + spreadByArtist(recent)
        }
    }
}

/** Materialize matches into ordinary playlist entries so playback and browse clients share one queue. */
internal class SmartPlaylistStore(
    private val context: Context,
    private val db: MusicDatabase,
    localCatalog: LocalMusicCatalog? = null
) {
    private val dao = db.smartPlaylistDao()
    private val music = db.musicDao()
    private val scope = CoroutineScope(SupervisorJob() + AppDispatchers.Io)
    private val refresh = MutableStateFlow(RefreshRequest(0L))
    private val downloads = OfflineDownloads.get(context)
    private val audioInspector = SmartAudioInspector(context, downloads)
    private val local by lazy { localCatalog ?: LocalMusicCatalog.get(context) }
    private val updates = Mutex()
    private val _status = MutableStateFlow(SmartRefreshStatus())
    val status: StateFlow<SmartRefreshStatus> = _status.asStateFlow()

    @Volatile private var ignoreCrossRefUntil = 0L

    private data class RefreshRequest(
        val seq: Long,
        val targetId: Long? = null,
        val reason: RefreshReason = RefreshReason.ALL
    )

    private enum class RefreshReason { ALL, AUDIO, LISTENING, MEMBERSHIP }

    init {
        scope.launch {
            if (dao.rules().isNotEmpty()) downloads.load()
            combine(
                db.invalidationTracker.createFlow(
                    "tracks", "local_audio", "local_audio_locations", "smart_playlists"
                ),
                downloads.records
                    .map { rows -> rows.filterValues { it.status == DownloadStatus.COMPLETE } }
                    .distinctUntilChanged(),
                refresh
            ) { _, saved, req -> saved to req }.collectLatest { (saved, req) ->
                delay(if (req.targetId != null) 0L else 250L)
                runRefresh(saved, req.targetId, req.reason)
            }
        }
        scope.launch {
            db.invalidationTracker.createFlow("listening_totals", "listening_events")
                .drop(1)
                .collectLatest {
                    delay(1_000L)
                    val saved = downloads.records.value.filterValues { row -> row.status == DownloadStatus.COMPLETE }
                    runRefresh(saved, null, RefreshReason.LISTENING)
                }
        }
        scope.launch {
            db.invalidationTracker.createFlow("playlist_track_cross_ref")
                .drop(1)
                .collectLatest {
                    if (System.currentTimeMillis() < ignoreCrossRefUntil) return@collectLatest
                    delay(500L)
                    val saved = downloads.records.value.filterValues { row -> row.status == DownloadStatus.COMPLETE }
                    runRefresh(saved, null, RefreshReason.MEMBERSHIP)
                }
        }
        scope.launch {
            com.example.data.remote.ArchiveFileEvidence.changes.drop(1).collectLatest {
                delay(500L)
                val saved = downloads.records.value.filterValues { row -> row.status == DownloadStatus.COMPLETE }
                runRefresh(saved, null, RefreshReason.AUDIO)
            }
        }
        scope.launch {
            while (true) {
                delay(60 * 60_000L)
                requestRefresh()
            }
        }
    }

    private suspend fun runRefresh(
        saved: Map<String, DownloadRecord>,
        targetId: Long?,
        reason: RefreshReason
    ) {
        try {
            updates.withLock {
                refreshEntries(saved, targetId, reason)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("SmartPlaylists", "Could not refresh playlists", error)
            if (targetId != null) {
                _status.update {
                    it.copy(
                        refreshingIds = it.refreshingIds - targetId,
                        errors = it.errors + (targetId to "Refresh failed. Please try again.")
                    )
                }
            }
        }
    }

    suspend fun save(id: Long?, name: String, rules: SmartRules) {
        require(name.isNotBlank() && rules.valid())
        downloads.load()
        val savedId = db.withTransaction {
            val playlist = id ?: music.insertPlaylist(PlaylistEntity(title = name.trim()))
            if (id != null) {
                check(dao.rule(id) != null)
                music.updatePlaylistTitle(id, name.trim())
            }
            dao.save(SmartPlaylistEntity(playlist, rules.encode()))
            playlist
        }
        requestRefresh(savedId)
    }

    fun requestRefresh(playlistId: Long? = null) {
        refresh.update { RefreshRequest(it.seq + 1, playlistId, RefreshReason.ALL) }
    }

    /** Manually refreshes only the selected Smart Playlist, optionally generating a new stable random shuffle seed. */
    suspend fun refreshPlaylist(playlistId: Long, reshuffle: Boolean = false) {
        if (playlistId in _status.value.refreshingIds) return
        if (reshuffle) {
            db.withTransaction {
                val raw = dao.rule(playlistId) ?: return@withTransaction
                val current = SmartRules.decode(raw) ?: return@withTransaction
                val nextSeed = System.nanoTime() xor (current.shuffleSeed * 6364136223846793005L + 1L)
                val updated = current.copy(
                    sort = if (current.sort == SmartSort.RANDOM) SmartSort.RANDOM else current.sort,
                    shuffleSeed = if (nextSeed == 0L) 1L else nextSeed
                )
                dao.save(SmartPlaylistEntity(playlistId, updated.encode()))
            }
        }
        downloads.load()
        val saved = downloads.records.value.filterValues { row -> row.status == DownloadStatus.COMPLETE }
        runRefresh(saved, playlistId, RefreshReason.ALL)
    }

    /** Computes a live preview matching the exact Smart Playlist rule engine without modifying saved playlists. */
    suspend fun preview(rules: SmartRules, sampleLimit: Int = 8): SmartPreviewResult = withContext(AppDispatchers.Io) {
        if (!rules.valid()) return@withContext SmartPreviewResult(0, 0, emptyList())
        downloads.load()
        val saved = downloads.records.value.filterValues { it.status == DownloadStatus.COMPLETE }
        val evaluation = evaluate(listOf(SmartPlaylistEntity(-1L, rules.encode()) to rules), saved)
        val (_, matcher) = evaluation.single()
        val tracks = matcher.tracks()
        SmartPreviewResult(
            matchedCount = tracks.size,
            totalMatches = matcher.totalMatches(),
            samples = tracks.take(sampleLimit.coerceIn(1, 25))
        )
    }

    private suspend fun refreshEntries(
        saved: Map<String, DownloadRecord>,
        targetId: Long?,
        reason: RefreshReason
    ) {
        val allRules = dao.rules()
            .filter { targetId == null || it.playlistId == targetId }
            .mapNotNull { row -> SmartRules.decode(row.rules)?.let { row to it } }
            .filter { (_, rule) ->
                when (reason) {
                    RefreshReason.ALL -> true
                    RefreshReason.AUDIO -> rule.needsAudioInspection
                    RefreshReason.LISTENING -> rule.needsListeningHistory
                    RefreshReason.MEMBERSHIP -> rule.needsPlaylistMembership
                }
            }
        if (allRules.isEmpty()) return
        val ids = allRules.mapTo(mutableSetOf()) { it.first.playlistId }
        _status.update {
            it.copy(
                refreshingIds = it.refreshingIds + ids,
                errors = it.errors - ids
            )
        }
        try {
            val configurations = evaluate(allRules, saved)
            val now = System.currentTimeMillis()
            for ((definition, matcher) in configurations) {
                currentCoroutineContext().ensureActive()
                val tracks = matcher.tracks()
                db.withTransaction {
                    if (dao.rule(definition.playlistId) != definition.rules) return@withTransaction
                    val previous = music.playlistEntries(definition.playlistId)
                    if (previous.map { it.trackId } == tracks.map { it.id }) return@withTransaction
                    music.insertMissingTracks(tracks)
                    val entries = previous.associateBy { it.trackId }
                    ignoreCrossRefUntil = System.currentTimeMillis() + 1_500L
                    music.deletePlaylistTrackRefs(definition.playlistId)
                    music.insertPlaylistTrackRefs(tracks.mapIndexed { index, track ->
                        PlaylistTrackCrossRef(definition.playlistId, track.id, index, entries[track.id]?.entryId ?: 0)
                    })
                }
            }
            _status.update { state ->
                state.copy(
                    refreshingIds = state.refreshingIds - ids,
                    lastRefreshedAt = state.lastRefreshedAt + ids.associateWith { now },
                    errors = state.errors - ids
                )
            }
        } catch (cancelled: CancellationException) {
            _status.update { it.copy(refreshingIds = it.refreshingIds - ids) }
            throw cancelled
        } catch (error: Exception) {
            _status.update {
                it.copy(
                    refreshingIds = it.refreshingIds - ids,
                    errors = it.errors + ids.associateWith { "Could not refresh playlist." }
                )
            }
            throw error
        }
    }

    private suspend fun evaluate(
        rules: List<Pair<SmartPlaylistEntity, SmartRules>>,
        saved: Map<String, DownloadRecord>
    ): List<Pair<SmartPlaylistEntity, SmartRuleMatcher>> {
        val now = System.currentTimeMillis()
        val audioRules = rules.filter { (_, rule) -> rule.needsAudioInspection }
        val needsAudio = audioRules.isNotEmpty()
        val needsMemberships = rules.any { (_, rule) -> rule.needsPlaylistMembership }
        val policy = if (needsAudio) {
            com.example.playback.NetworkQualityMonitor.getInstance(context).sourcePolicySnapshot()
        } else null

        fun SmartRules.requires(field: SmartField, value: String): Boolean {
            val matches = { condition: SmartCondition ->
                condition.field == field && condition.operator == SmartOperator.IS && condition.value == value
            }
            return if (any) conditions.all(matches) && groups.isEmpty() else conditions.any(matches)
        }
        val onlyLiked = rules.all { (_, rule) -> rule.requires(SmartField.LIKED, "true") }
        val onlyLocal = rules.all { (_, rule) -> rule.requires(SmartField.LOCAL, "true") }
        val excludesLocal = rules.all { (_, rule) -> rule.requires(SmartField.LOCAL, "false") }

        val configurations = rules.map { (row, rule) -> row to SmartRuleMatcher(rule, now) }
        val audioMatchers = configurations.filter { (row, _) -> audioRules.any { it.first.playlistId == row.playlistId } }
        val counts = dao.counts().associate { it.trackId to it.plays }
        val history = dao.history().associateBy { it.trackId }
        val membershipByTrack: Map<String, Set<Long>> = if (needsMemberships) {
            dao.memberships().groupBy({ it.trackId }, { it.playlistId }).mapValues { it.value.toSet() }
        } else emptyMap()

        val matchedDownloads = if (onlyLocal || onlyLiked) mutableSetOf() else saved.keys.toMutableSet()

        fun buildCandidate(row: TrackEntity, details: SmartAudioDetails): SmartCandidate {
            val trackHistory = history[row.id]
            val mergedLastPlayed = maxOf(row.lastPlayedAt, trackHistory?.lastPlayedAt ?: 0L)
            val hydrated = if (mergedLastPlayed != row.lastPlayedAt) row.copy(lastPlayedAt = mergedLastPlayed) else row
            return SmartCandidate(
                row = hydrated,
                plays = counts[row.id] ?: 0L,
                downloaded = saved[row.id] != null,
                verified = details.evidence.lossless,
                hiRes = details.evidence.hiRes,
                codec = details.codec,
                sampleRate = details.sampleRate,
                bitDepth = details.bitDepth,
                bitrateKbps = details.bitrateKbps,
                skips = trackHistory?.skips ?: 0L,
                lastSkippedAt = trackHistory?.lastSkippedAt ?: 0L,
                playlistIds = membershipByTrack[row.id].orEmpty()
            )
        }

        fun add(row: TrackEntity, details: SmartAudioDetails = SmartAudioDetails.None) {
            matchedDownloads.remove(row.id)
            val candidate = buildCandidate(row, details)
            configurations.forEach { (_, matcher) -> matcher.consider(candidate) }
        }

        // Inexpensive metadata filter before costly byte/audio inspection.
        fun needsInspectionFor(row: TrackEntity): Boolean {
            if (!needsAudio) return false
            val cheap = buildCandidate(row, SmartAudioDetails.None)
            return audioMatchers.any { (_, matcher) -> matcher.mayMatchWithoutAudio(cheap) }
        }

        var rows = if (onlyLocal) emptyList() else dao.catalogPage("", 384, onlyLiked)
        while (rows.isNotEmpty()) {
            val page = rows
            val candidates = page.filterNot { isLocalTrackIdOrSource(it.id, it.source) }
            val detailsMap = if (needsAudio) candidates.associate { row ->
                currentCoroutineContext().ensureActive()
                val detail = if (needsInspectionFor(row)) {
                    saved[row.id]?.let { audioInspector.downloadedDetails(it) } ?: audioInspector.bufferedDetails(row, policy)
                } else SmartAudioDetails.None
                row.id to detail
            } else emptyMap()
            withContext(AppDispatchers.CpuBounded) {
                candidates.forEach { add(it, detailsMap[it.id] ?: SmartAudioDetails.None) }
            }
            rows = dao.catalogPage(page.last().id, 384, onlyLiked)
        }

        var offset = 0
        while (!excludesLocal) {
            val page = local.tracks("", "", "", "Auto", 128, offset)
            val metadata = music.getTracksByIds(page.map { it.id }).associateBy { it.id }
            withContext(AppDispatchers.CpuBounded) {
                for (file in page) {
                    val savedMeta = metadata[file.id]
                    val row = TrackEntity(
                        id = file.id,
                        title = file.title,
                        artist = file.artist,
                        album = file.album,
                        durationMs = file.durationMs,
                        coverUrl = file.artwork,
                        audioUrl = "",
                        bitrateKbps = file.bitrate,
                        genre = file.genre,
                        language = savedMeta?.language.orEmpty(),
                        source = "LOCAL",
                        year = file.year.takeIf { it > 0 }?.toString().orEmpty(),
                        isLiked = savedMeta?.isLiked == true,
                        lastPlayedAt = savedMeta?.lastPlayedAt ?: 0L,
                        addedAt = file.added.takeIf { it > 0 } ?: file.modified
                    )
                    val isVerifiedLossless = file.lossless
                    val isHiRes = file.lossless && file.bitDepth >= 16 &&
                        file.sampleRate >= 44_100 && (file.bitDepth > 16 || file.sampleRate > 48_000)
                    add(
                        row,
                        SmartAudioDetails(
                            evidence = SmartAudioEvidence(isVerifiedLossless, isHiRes),
                            codec = normalizeSmartCodec(file.codec),
                            sampleRate = file.sampleRate,
                            bitDepth = file.bitDepth,
                            bitrateKbps = file.bitrate
                        )
                    )
                }
            }
            if (page.size < 128) break
            offset += page.size
        }

        for (id in matchedDownloads.toList()) {
            currentCoroutineContext().ensureActive()
            val record = saved.getValue(id)
            val trackRow = TrackEntity.fromMusicTrack(record.track).copy(addedAt = record.addedAt)
            val detail = if (needsAudio && needsInspectionFor(trackRow)) {
                audioInspector.downloadedDetails(record)
            } else SmartAudioDetails.None
            withContext(AppDispatchers.CpuBounded) {
                add(trackRow, detail)
            }
        }
        return configurations
    }
}
