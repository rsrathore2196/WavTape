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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.PriorityQueue

internal enum class SmartField(val label: String) {
    ARTIST("Artist"), ALBUM("Album"), GENRE("Genre"), LANGUAGE("Language"), YEAR("Release year"),
    DURATION("Duration (seconds)"), LIKED("Liked"), PLAYS("Play count"), LAST_PLAYED("Days since last play"),
    ADDED("Days since added"), DOWNLOADED("Downloaded"), LOCAL("Local file"), LOSSLESS("Verified lossless"), HI_RES("Indexed Hi-Res PCM");

    val flag get() = this in setOf(LIKED, DOWNLOADED, LOCAL, LOSSLESS, HI_RES)
    val text get() = this in setOf(ARTIST, ALBUM, GENRE, LANGUAGE)
}

internal enum class SmartOperator(val label: String) {
    IS("Is"), CONTAINS("Contains"), AT_LEAST("At least"), AT_MOST("At most")
}

internal enum class SmartSort(val label: String) {
    TITLE("Title"), ARTIST("Artist"), MOST_PLAYED("Most played"), RECENTLY_PLAYED("Recently played"),
    LEAST_RECENTLY_PLAYED("Least recently played"), RECENTLY_ADDED("Recently added")
}

internal data class SmartCondition(val field: SmartField, val operator: SmartOperator, val value: String) {
    fun valid(): Boolean = when {
        field.flag -> operator == SmartOperator.IS && value in setOf("true", "false")
        field.text -> operator in setOf(SmartOperator.IS, SmartOperator.CONTAINS) && value.isNotBlank() && value.length <= 120
        else -> operator != SmartOperator.CONTAINS && value.toLongOrNull()?.let { it in 0L..1_000_000_000L } == true
    }
}

internal data class SmartRules(val conditions: List<SmartCondition>, val any: Boolean = false,
    val sort: SmartSort = SmartSort.TITLE, val limit: Int = 100) {
    fun valid() = conditions.size in 1..12 && conditions.all(SmartCondition::valid) && limit in 1..1_000

    fun encode(): String = JSONObject().put("any", any).put("sort", sort.name).put("limit", limit)
        .put("conditions", JSONArray(conditions.map {
            JSONObject().put("field", it.field.name).put("operator", it.operator.name).put("value", it.value)
        })).toString()

    companion object {
        fun decode(raw: String): SmartRules? = runCatching {
            val json = JSONObject(raw)
            val rows = json.getJSONArray("conditions")
            require(rows.length() in 1..12)
            SmartRules(List(rows.length()) { i ->
                val row = rows.getJSONObject(i)
                SmartCondition(SmartField.valueOf(row.getString("field")),
                    SmartOperator.valueOf(row.getString("operator")), row.getString("value"))
            }, json.optBoolean("any"), SmartSort.valueOf(json.getString("sort")), json.getInt("limit")).takeIf(SmartRules::valid)
        }.getOrNull()
    }
}

internal enum class SmartPreset(val label: String, val rules: SmartRules) {
    FORGOTTEN("Forgotten Favorites", SmartRules(listOf(SmartCondition(SmartField.LIKED, SmartOperator.IS, "true"),
        SmartCondition(SmartField.LAST_PLAYED, SmartOperator.AT_LEAST, "60")), sort = SmartSort.LEAST_RECENTLY_PLAYED)),
    MOST_PLAYED("Most Played", SmartRules(listOf(SmartCondition(SmartField.PLAYS, SmartOperator.AT_LEAST, "1")), sort = SmartSort.MOST_PLAYED)),
    RECENT("Recently Added", SmartRules(listOf(SmartCondition(SmartField.ADDED, SmartOperator.AT_MOST, "30")), sort = SmartSort.RECENTLY_ADDED)),
    UNPLAYED("Unplayed Tracks", SmartRules(listOf(SmartCondition(SmartField.PLAYS, SmartOperator.IS, "0"),
        SmartCondition(SmartField.LOCAL, SmartOperator.IS, "false")), sort = SmartSort.RECENTLY_ADDED)),
    LOSSLESS("Hi-Res Collection", SmartRules(listOf(SmartCondition(SmartField.HI_RES, SmartOperator.IS, "true"))))
}

@Entity(tableName = "smart_playlists", foreignKeys = [ForeignKey(
    entity = PlaylistEntity::class, parentColumns = ["playlistId"], childColumns = ["playlistId"],
    onDelete = ForeignKey.CASCADE
)])
internal data class SmartPlaylistEntity(@PrimaryKey val playlistId: Long, val rules: String)

internal data class SmartPlayCount(val trackId: String, val plays: Long)

@Dao
internal interface SmartPlaylistDao {
    @Query("SELECT * FROM smart_playlists") suspend fun rules(): List<SmartPlaylistEntity>
    @Query("SELECT rules FROM smart_playlists WHERE playlistId = :id") suspend fun rule(id: Long): String?
    @Query("SELECT rules FROM smart_playlists WHERE playlistId = :id") fun observeRule(id: Long): kotlinx.coroutines.flow.Flow<String?>
    @Upsert suspend fun save(row: SmartPlaylistEntity)
    @Query("SELECT * FROM tracks WHERE (:likedOnly = 0 OR isLiked = 1) AND source != 'PLAYLIST_IMPORT_PENDING' AND id > :after ORDER BY id LIMIT :size")
    suspend fun catalogPage(after: String, size: Int, likedOnly: Boolean): List<TrackEntity>
    @Query("SELECT trackId, SUM(plays) AS plays FROM listening_totals WHERE kind = 'song' AND length(bucket) = 7 GROUP BY trackId")
    suspend fun counts(): List<SmartPlayCount>
}

internal data class SmartCandidate(val row: TrackEntity, val plays: Long, val downloaded: Boolean, val verified: Boolean, val hiRes: Boolean = false) {
    val local = isLocalTrackIdOrSource(row.id, row.source)
}

internal class SmartRuleMatcher(private val rules: SmartRules, private val now: Long) {
    private val ordering = when (rules.sort) {
        SmartSort.TITLE -> compareBy<SmartCandidate> { it.row.title.lowercase(Locale.ROOT) }
        SmartSort.ARTIST -> compareBy<SmartCandidate> { it.row.artist.lowercase(Locale.ROOT) }
        SmartSort.MOST_PLAYED -> compareByDescending<SmartCandidate> { it.plays }
        SmartSort.RECENTLY_PLAYED -> compareByDescending<SmartCandidate> { it.row.lastPlayedAt }
        SmartSort.LEAST_RECENTLY_PLAYED -> compareBy<SmartCandidate> { it.row.lastPlayedAt }
        SmartSort.RECENTLY_ADDED -> compareByDescending<SmartCandidate> { it.row.addedAt }
    }.thenBy { it.row.id }
    private val matches = PriorityQueue(rules.limit, ordering.reversed())
    private val signatures = mutableMapOf<String, Accepted>()
    private val buckets = mutableMapOf<String, MutableSet<String>>()

    private data class Accepted(val candidate: SmartCandidate, val signature: RecordingIdentity.Signature?,
        val albumVersion: Set<String>, val keys: List<String>)
    private val predicates = rules.conditions.map { condition ->
        val operand = condition.value.trim().lowercase(Locale.ROOT)
        val number = operand.toLongOrNull()
        val predicate: (SmartCandidate) -> Boolean = { row ->
            when (condition.field) {
                SmartField.ARTIST, SmartField.ALBUM, SmartField.GENRE, SmartField.LANGUAGE -> {
                    val actual = when (condition.field) {
                        SmartField.ARTIST -> row.row.artist
                        SmartField.ALBUM -> row.row.album
                        SmartField.GENRE -> row.row.genre
                        else -> row.row.language
                    }.lowercase(Locale.ROOT)
                    if (condition.operator == SmartOperator.CONTAINS) operand in actual else actual == operand
                }
                SmartField.LIKED -> row.row.isLiked == operand.toBoolean()
                SmartField.LOCAL -> row.local == operand.toBoolean()
                SmartField.DOWNLOADED -> row.downloaded == operand.toBoolean()
                SmartField.LOSSLESS -> row.verified == operand.toBoolean()
                SmartField.HI_RES -> row.hiRes == operand.toBoolean()
                else -> {
                    val actual = when (condition.field) {
                        SmartField.YEAR -> row.row.year.toLongOrNull()
                        SmartField.DURATION -> row.row.durationMs.takeIf { it > 0 }?.div(1000)
                        SmartField.PLAYS -> row.plays
                        SmartField.LAST_PLAYED -> row.row.lastPlayedAt.takeIf { it > 0 }?.let(::daysSince)
                        SmartField.ADDED -> daysSince(row.row.addedAt)
                    }
                    actual != null && number != null && when (condition.operator) {
                        SmartOperator.AT_LEAST -> actual >= number
                        SmartOperator.AT_MOST -> actual <= number
                        else -> actual == number
                    }
                }
            }
        }
        predicate
    }

    private fun daysSince(timestamp: Long) = (now - timestamp).coerceAtLeast(0) / 86_400_000

    fun consider(candidate: SmartCandidate) {
        val match = if (rules.any) predicates.any { it(candidate) } else predicates.all { it(candidate) }
        if (!match) return
        val row = candidate.row
        val signature = if (candidate.local) null else RecordingIdentity.signature(row.toMusicTrack())
        val albumVersion = if (candidate.local) emptySet() else RecordingVersions.markers(row.album)
        val keys = listOfNotNull("id:${row.id}", signature?.isrc?.let { "isrc:$it" },
            signature?.takeIf { it.title.isNotBlank() && it.artists.isNotEmpty() }?.let { "song:${it.title}:${it.versions.sorted()}" })
        val duplicate = keys.asSequence().flatMap { buckets[it].orEmpty().asSequence() }
            .mapNotNull(signatures::get).firstOrNull { saved ->
                if (saved.candidate.row.id == row.id) true
                else signature != null && saved.signature != null && saved.albumVersion == albumVersion &&
                    RecordingIdentity.same(signature, saved.signature, requireDuration = signature.isrc == null,
                        requireAlbum = true)
            }
        if (duplicate != null) {
            if (ordering.compare(candidate, duplicate.candidate) >= 0) return
            matches.remove(duplicate.candidate)
            remove(duplicate.candidate.row.id)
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

    fun tracks(): List<TrackEntity> = matches.sortedWith(ordering).map { it.row }
}

/** Materialize matches into ordinary playlist entries so playback and browse clients share one queue. */
internal class SmartPlaylistStore(private val context: Context, private val db: MusicDatabase) {
    private val dao = db.smartPlaylistDao()
    private val music = db.musicDao()
    private val scope = CoroutineScope(SupervisorJob() + AppDispatchers.Io)
    private val refresh = MutableStateFlow(0L)
    private val downloads = OfflineDownloads.get(context)
    private val audioInspector = SmartAudioInspector(context, downloads)
    private val local by lazy { LocalMusicCatalog.get(context) }
    private val updates = kotlinx.coroutines.sync.Mutex()

    init {
        scope.launch {
            if (dao.rules().isNotEmpty()) downloads.load()
            combine(db.invalidationTracker.createFlow("tracks", "local_audio", "local_audio_locations",
                "listening_totals", "smart_playlists"), downloads.records
                .map { rows -> rows.filterValues { it.status == DownloadStatus.COMPLETE } }
                .distinctUntilChanged(), refresh) { _, saved, _ -> saved }.collectLatest { saved ->
                delay(250)
                try { update(saved) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { android.util.Log.w("SmartPlaylists", "Could not refresh playlists", error) }
            }
        }
        scope.launch {
            com.example.data.remote.ArchiveFileEvidence.changes.drop(1).collectLatest {
                delay(500)
                try { update(downloads.records.value.filterValues { row -> row.status == DownloadStatus.COMPLETE }, qualityOnly = true) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { android.util.Log.w("SmartPlaylists", "Could not refresh audio evidence", error) }
            }
        }
        scope.launch {
            while (true) {
                delay(60 * 60_000L)
                requestRefresh()
            }
        }
    }

    suspend fun save(id: Long?, name: String, rules: SmartRules) {
        require(name.isNotBlank() && rules.valid())
        downloads.load()
        db.withTransaction {
            val playlist = id ?: music.insertPlaylist(PlaylistEntity(title = name.trim()))
            if (id != null) {
                check(dao.rule(id) != null)
                music.updatePlaylistTitle(id, name.trim())
            }
            dao.save(SmartPlaylistEntity(playlist, rules.encode()))
        }
        requestRefresh()
    }

    fun requestRefresh() { refresh.update { it + 1 } }

    private suspend fun update(saved: Map<String, DownloadRecord>, qualityOnly: Boolean = false) =
        updates.withLock { refreshEntries(saved, qualityOnly) }

    private suspend fun refreshEntries(saved: Map<String, DownloadRecord>, qualityOnly: Boolean) {
        val rules = dao.rules().mapNotNull { row -> SmartRules.decode(row.rules)?.let { row to it } }
            .filter { (_, rule) -> !qualityOnly || rule.conditions.any { it.field == SmartField.LOSSLESS || it.field == SmartField.HI_RES } }
        if (rules.isEmpty()) return
        val needsAudio = rules.any { (_, rule) ->
            rule.conditions.any { it.field == SmartField.LOSSLESS || it.field == SmartField.HI_RES }
        }
        val policy = if (needsAudio) com.example.playback.NetworkQualityMonitor.getInstance(context).sourcePolicySnapshot() else null
        fun SmartRules.requires(field: SmartField, value: String): Boolean {
            val matches = { condition: SmartCondition ->
                condition.field == field && condition.operator == SmartOperator.IS && condition.value == value
            }
            return if (any) conditions.all(matches) else conditions.any(matches)
        }
        val onlyLiked = rules.all { (_, rule) -> rule.requires(SmartField.LIKED, "true") }
        val onlyLocal = rules.all { (_, rule) -> rule.requires(SmartField.LOCAL, "true") }
        val excludesLocal = rules.all { (_, rule) -> rule.requires(SmartField.LOCAL, "false") }
        val configurations = rules.map { (row, rule) -> row to SmartRuleMatcher(rule, System.currentTimeMillis()) }
        val counts = dao.counts().associate { it.trackId to it.plays }
        val matchedDownloads = if (onlyLocal || onlyLiked) mutableSetOf() else saved.keys.toMutableSet()
        fun add(row: TrackEntity, evidence: SmartAudioEvidence = SmartAudioEvidence.None) {
            val download = saved[row.id]
            matchedDownloads.remove(row.id)
            val candidate = SmartCandidate(row, counts[row.id] ?: 0L, download != null, evidence.lossless, evidence.hiRes)
            configurations.forEach { (_, matcher) -> matcher.consider(candidate) }
        }
        var rows = if (onlyLocal) emptyList() else dao.catalogPage("", 384, onlyLiked)
        while (rows.isNotEmpty()) {
            val page = rows
            val candidates = page.filterNot { isLocalTrackIdOrSource(it.id, it.source) }
            val evidence = if (needsAudio) candidates.associate { row ->
                currentCoroutineContext().ensureActive()
                row.id to (saved[row.id]?.let { audioInspector.downloaded(it) } ?: audioInspector.buffered(row, policy))
            } else emptyMap()
            withContext(AppDispatchers.CpuBounded) {
                candidates.forEach { add(it, evidence[it.id] ?: SmartAudioEvidence.None) }
            }
            rows = dao.catalogPage(page.last().id, 384, onlyLiked)
        }
        var offset = 0
        while (!excludesLocal) {
            val page = local.tracks("", "", "", "Auto", 128, offset)
            val metadata = music.getTracksByIds(page.map { it.id }).associateBy { it.id }
            withContext(AppDispatchers.CpuBounded) {
                for (file in page) {
                    val row = TrackEntity(file.id, file.title, file.artist, file.album, file.durationMs, file.artwork,
                        "", file.bitrate, genre = file.genre, source = "LOCAL", year = file.year.takeIf { it > 0 }?.toString().orEmpty(),
                        isLiked = metadata[file.id]?.isLiked == true, addedAt = file.added.takeIf { it > 0 } ?: file.modified)
                    add(row, SmartAudioEvidence(file.lossless, file.lossless && file.bitDepth >= 16 &&
                        file.sampleRate >= 44_100 && (file.bitDepth > 16 || file.sampleRate > 48_000)))
                }
            }
            if (page.size < 128) break
            offset += page.size
        }
        for (id in matchedDownloads.toList()) {
            currentCoroutineContext().ensureActive()
            val record = saved.getValue(id)
            val evidence = if (needsAudio) audioInspector.downloaded(record) else SmartAudioEvidence.None
            withContext(AppDispatchers.CpuBounded) {
                add(TrackEntity.fromMusicTrack(record.track).copy(addedAt = record.addedAt), evidence)
            }
        }
        for ((definition, matcher) in configurations) {
            currentCoroutineContext().ensureActive()
            val tracks = matcher.tracks()
            db.withTransaction {
                if (dao.rule(definition.playlistId) != definition.rules) return@withTransaction
                val previous = music.playlistEntries(definition.playlistId)
                if (previous.map { it.trackId } == tracks.map { it.id }) return@withTransaction
                music.insertMissingTracks(tracks)
                val entries = previous.associateBy { it.trackId }
                music.deletePlaylistTrackRefs(definition.playlistId)
                music.insertPlaylistTrackRefs(tracks.mapIndexed { index, track ->
                    PlaylistTrackCrossRef(definition.playlistId, track.id, index, entries[track.id]?.entryId ?: 0)
                })
            }
        }
    }
}
