package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import com.example.data.model.MusicTrack
import java.util.Locale

@Entity(tableName = "local_audio", indices = [
    Index("uri", unique = true), Index("available", "title"), Index("available", "album"),
    Index("available", "artist"), Index("available", "folder"), Index("scope", "available"), Index("fingerprint"), Index("contentDigest"), Index("relocationFrom")
])
internal data class LocalAudioEntry(
    @PrimaryKey val id: String,
    val uri: String,
    val fileName: String,
    val folder: String,
    val size: Long,
    val modified: Long,
    val generation: Long,
    val seen: Long,
    val available: Boolean,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val genre: String,
    val year: Int,
    val trackNumber: Int,
    val discNumber: Int,
    val durationMs: Long,
    val artwork: String,
    val codec: String,
    val sampleRate: Int,
    val channels: Int,
    val bitDepth: Int,
    val bitrate: Int,
    val lossless: Boolean,
    @ColumnInfo(defaultValue = "''") val scope: String = "",
    @ColumnInfo(defaultValue = "''") val fingerprint: String = "",
    @ColumnInfo(defaultValue = "''") val searchText: String = "",
    @ColumnInfo(defaultValue = "0") val added: Long = 0,
    @ColumnInfo(defaultValue = "0") val nonMusic: Boolean = false,
    @ColumnInfo(defaultValue = "''") val contentDigest: String = "",
    @ColumnInfo(defaultValue = "0") val embeddedArtwork: Boolean = false,
    @ColumnInfo(defaultValue = "0") val digestRetryAfter: Long = 0,
    @ColumnInfo(defaultValue = "''") val relocationFrom: String = "",
    @ColumnInfo(defaultValue = "0") val digestRetryCount: Int = 0,
    @ColumnInfo(defaultValue = "0") val relocationExpiresAt: Long = 0
) {
    fun track() = MusicTrack(id, title, artist, album, durationMs, artwork, uri, bitrateKbps = bitrate / 1000,
        qualityBadge = codec, genre = genre, year = year.takeIf { it > 0 }?.toString().orEmpty(),
        source = "LOCAL", isLossless = lossless)
}

@Entity(tableName = "local_audio_sources")
internal data class LocalAudioSource(@PrimaryKey val uri: String)

internal enum class LocalFileState(val code: Int) {
    READY(0), INACCESSIBLE(1), UNREADABLE(2), CORRUPT(3), UNSUPPORTED(4), DELETED(5)
}

@Entity(tableName = "local_audio_locations", primaryKeys = ["uri", "scope"],
    indices = [Index("trackId", "state", "scope"), Index("scope", "seen")])
internal data class LocalAudioLocation(
    val uri: String,
    val trackId: String,
    val scope: String,
    val seen: Long,
    val state: Int,
    val retryAfter: Long,
    @ColumnInfo(defaultValue = "0") val retryCount: Int = 0
)

@Entity(tableName = "local_audio_checkpoints")
internal data class LocalAudioCheckpoint(@PrimaryKey val scope: String, val version: String, val generation: Long)

internal data class LocalAudioGroup(val id: String, val label: String, val count: Int, val artwork: String, val coverCandidate: String?)

internal data class LocalAudioFilter(
    val musicOnly: Boolean = false,
    val minDurationMs: Long = 0,
    val folder: String = "",
    val excludedFolders: List<String> = emptyList()
)

internal fun localSearchText(vararg fields: String) = fields.joinToString("\u001f").lowercase(Locale.ROOT)

internal fun localSearchTokens(rawQuery: String): List<String> =
    rawQuery.take(200).trim().lowercase(Locale.ROOT)
        .split(Regex("\\s+"))
        .filter { it.isNotBlank() }
        .distinct()
        .take(4)

private const val FILTER = """
    EXISTS (SELECT 1 FROM local_audio_locations AS location WHERE location.trackId = local_audio.id
        AND location.state = 0 AND location.scope IN (:scopes))
      AND relocationFrom = ''
      AND (:musicOnly = 0 OR nonMusic = 0) AND durationMs >= :minDuration
      AND (:folder = '' OR folder = :folder) AND folder NOT IN (:excluded)
      AND (:query = '' OR instr(searchText, :query) > 0)
      AND (:q2 = '' OR instr(searchText, :q2) > 0)
      AND (:q3 = '' OR instr(searchText, :q3) > 0)
      AND (:q4 = '' OR instr(searchText, :q4) > 0)
"""
private const val GROUP = """CASE :groupBy
    WHEN 'Albums' THEN album || char(31) || coalesce(nullif(albumArtist, ''), artist)
    WHEN 'Artists' THEN artist ELSE folder END"""
private const val SELECTION = FILTER + " AND (:groupBy = '' OR (" + GROUP + ") = :group)"
private const val ORDER = """
    ORDER BY CASE WHEN :sort = 'Added' THEN added ELSE 0 END DESC,
      CASE WHEN :sort = 'Modified' THEN modified ELSE 0 END DESC,
      CASE WHEN :sort = 'Artist' THEN artist ELSE '' END COLLATE NOCASE,
      CASE WHEN :sort = 'Album' THEN album ELSE '' END COLLATE NOCASE,
      CASE WHEN :sort = 'Track order' OR :sort = 'Album' THEN CASE WHEN discNumber > 0 THEN discNumber ELSE 1 END ELSE 0 END,
      CASE WHEN :sort = 'Track order' OR :sort = 'Album' THEN CASE WHEN trackNumber > 0 THEN trackNumber ELSE 2147483647 END ELSE 0 END,
      title COLLATE NOCASE, id
"""

@Dao
internal interface LocalAudioDao {
    @Upsert suspend fun save(rows: List<LocalAudioEntry>)
    @Query("SELECT EXISTS (SELECT 1 FROM local_audio)")
    suspend fun hasIndexedTracks(): Boolean
    @Upsert suspend fun addSource(source: LocalAudioSource)
    @Upsert suspend fun checkpoint(value: LocalAudioCheckpoint)
    @Query("SELECT * FROM local_audio_checkpoints WHERE scope = :scope")
    suspend fun checkpoint(scope: String): LocalAudioCheckpoint?
    @Query("SELECT uri FROM local_audio_sources ORDER BY uri")
    suspend fun sources(): List<String>
    @Query("DELETE FROM local_audio_sources WHERE uri = :uri")
    suspend fun forgetSource(uri: String)
    @Query("SELECT * FROM local_audio WHERE uri IN (:uris)")
    suspend fun byUri(uris: List<String>): List<LocalAudioEntry>
    @Query("SELECT * FROM local_audio WHERE id IN (:ids)")
    suspend fun byId(ids: List<String>): List<LocalAudioEntry>
    @Query("SELECT * FROM local_audio WHERE fingerprint = :fingerprint AND id != :exceptId AND contentDigest != '' LIMIT 2")
    suspend fun fingerprintOrigins(fingerprint: String, exceptId: String): List<LocalAudioEntry>
    @Query("SELECT * FROM local_audio WHERE relocationFrom = :id ORDER BY id")
    suspend fun moveCandidates(id: String): List<LocalAudioEntry>
    @Query("SELECT * FROM local_audio WHERE contentDigest = :digest LIMIT 3")
    suspend fun byDigest(digest: String): List<LocalAudioEntry>
    @Query("""
        SELECT * FROM local_audio WHERE contentDigest = '' AND digestRetryAfter <= :now AND EXISTS (
            SELECT 1 FROM local_audio_locations AS location WHERE location.trackId = local_audio.id
                AND location.state = 0 AND location.scope IN (:scopes))
        ORDER BY (relocationFrom != '') DESC,
            EXISTS (SELECT 1 FROM local_audio AS pending WHERE pending.relocationFrom != '' AND pending.fingerprint = local_audio.fingerprint) DESC,
            EXISTS (SELECT 1 FROM tracks WHERE tracks.id = local_audio.id) DESC,
            lossless DESC, modified DESC, id LIMIT :limit
    """)
    suspend fun digestWork(scopes: List<String>, now: Long, limit: Int): List<LocalAudioEntry>
    @Query("""
        SELECT MIN(digestRetryAfter) FROM local_audio WHERE contentDigest = '' AND EXISTS (
            SELECT 1 FROM local_audio_locations AS location WHERE location.trackId = local_audio.id
                AND location.state = 0 AND location.scope IN (:scopes))
    """)
    suspend fun nextDigest(scopes: List<String>): Long?
    @Query("""
        UPDATE local_audio SET digestRetryAfter = 0, digestRetryCount = 0 WHERE digestRetryAfter > 0 AND EXISTS (
            SELECT 1 FROM local_audio_locations AS location WHERE location.trackId = local_audio.id
                AND location.scope IN (:scopes))
    """)
    suspend fun resetDigestRetries(scopes: List<String>)
    @Query("""
        SELECT EXISTS(SELECT 1 FROM local_audio WHERE fingerprint = :fingerprint AND contentDigest = ''
            AND EXISTS (SELECT 1 FROM local_audio_locations AS location
                WHERE location.trackId = local_audio.id AND location.state != 5))
    """)
    suspend fun unresolvedDigestPeer(fingerprint: String): Boolean
    @Query("UPDATE local_audio SET contentDigest = :digest, digestRetryAfter = :retryAfter, digestRetryCount = :retryCount WHERE id = :id")
    suspend fun saveDigest(id: String, digest: String, retryAfter: Long, retryCount: Int)
    @Query("UPDATE local_audio SET relocationFrom = '', relocationExpiresAt = 0 WHERE relocationFrom = :id")
    suspend fun releaseMoveCandidates(id: String)
    @Query("SELECT MIN(relocationExpiresAt) FROM local_audio WHERE relocationFrom != ''")
    suspend fun nextMoveExpiry(): Long?
    @Query("""
        UPDATE local_audio SET relocationFrom = '', relocationExpiresAt = 0 WHERE relocationFrom IN (
            SELECT relocationFrom FROM local_audio WHERE relocationFrom != '' AND relocationExpiresAt <= :now)
    """)
    suspend fun expireMoveCandidates(now: Long): Int
    @Query("SELECT DISTINCT relocationFrom FROM local_audio WHERE relocationFrom != ''")
    suspend fun pendingMoves(): List<String>
    @Query("UPDATE local_audio_locations SET trackId = :toId WHERE trackId = :fromId")
    suspend fun moveLocations(fromId: String, toId: String)
    @Query("DELETE FROM local_audio WHERE id = :id")
    suspend fun removeUnpublishedEntry(id: String)
    @Upsert suspend fun saveLocations(locations: List<LocalAudioLocation>)
    @Query("SELECT * FROM local_audio_locations WHERE uri IN (:uris)")
    suspend fun locationByUri(uris: List<String>): List<LocalAudioLocation>
    @Query("SELECT * FROM local_audio_locations WHERE trackId = :id ORDER BY CASE WHEN scope LIKE 'media:%' THEN 0 ELSE 1 END, uri")
    suspend fun locations(id: String): List<LocalAudioLocation>
    @Query("SELECT * FROM local_audio_locations WHERE state IN (1, 2) AND retryAfter BETWEEN 1 AND :now AND scope IN (:scopes) ORDER BY retryAfter, uri, scope LIMIT :limit")
    suspend fun retryLocations(scopes: List<String>, now: Long, limit: Int): List<LocalAudioLocation>
    @Query("SELECT MIN(retryAfter) FROM local_audio_locations WHERE state IN (1, 2) AND retryAfter > 0 AND scope IN (:scopes)")
    suspend fun nextRetry(scopes: List<String>): Long?
    @Query("UPDATE local_audio_locations SET retryCount = 0, retryAfter = :now WHERE state IN (1, 2) AND scope IN (:scopes)")
    suspend fun resetRetries(scopes: List<String>, now: Long)
    @Query("UPDATE local_audio_locations SET state = 5, retryAfter = 0, retryCount = 0 WHERE scope = :scope AND seen != :scan AND state != 5")
    suspend fun finish(scope: String, scan: Long)
    @Query("UPDATE local_audio_locations SET state = 5, retryAfter = 0, retryCount = 0 WHERE scope = :scope AND uri = :uri")
    suspend fun missing(scope: String, uri: String)

    @Query("SELECT DISTINCT artwork FROM local_audio WHERE artwork != ''")
    suspend fun artwork(): List<String>
    @Query("SELECT * FROM local_audio WHERE artwork IN (:paths)")
    suspend fun byArtwork(paths: List<String>): List<LocalAudioEntry>

    @Query("SELECT COUNT(*) FROM local_audio WHERE " + SELECTION)
    suspend fun count(scopes: List<String>, query: String, groupBy: String, group: String, musicOnly: Boolean,
        minDuration: Long, folder: String, excluded: List<String>,
        q2: String = "", q3: String = "", q4: String = ""): Int

    @Query("SELECT * FROM local_audio WHERE " + SELECTION + ORDER + " LIMIT :limit OFFSET :offset")
    suspend fun page(scopes: List<String>, query: String, groupBy: String, group: String, sort: String, musicOnly: Boolean,
        minDuration: Long, folder: String, excluded: List<String>, limit: Int, offset: Int,
        q2: String = "", q3: String = "", q4: String = ""): List<LocalAudioEntry>

    @Query("SELECT id, title, artist, album, durationMs, artwork, uri, bitrate, codec, genre, year, lossless FROM local_audio WHERE "
        + SELECTION + ORDER + " LIMIT :limit OFFSET :offset")
    suspend fun queue(scopes: List<String>, query: String, groupBy: String, group: String, sort: String, musicOnly: Boolean,
        minDuration: Long, folder: String, excluded: List<String>, limit: Int, offset: Int,
        q2: String = "", q3: String = "", q4: String = ""): List<LocalQueueTrack>

    @Query("SELECT " + GROUP + """ AS id,
        CASE :groupBy WHEN 'Albums' THEN album WHEN 'Artists' THEN artist ELSE folder END AS label,
        COUNT(*) AS count, coalesce(MIN(nullif(artwork, '')), '') AS artwork,
        coalesce(MIN(CASE WHEN artwork != '' THEN local_audio.id END),
            MIN(CASE WHEN embeddedArtwork = 1 THEN local_audio.id END)) AS coverCandidate
        FROM local_audio WHERE """ + FILTER + " GROUP BY 1 ORDER BY label COLLATE NOCASE, id LIMIT :limit OFFSET :offset")
    suspend fun groups(scopes: List<String>, query: String, groupBy: String, musicOnly: Boolean, minDuration: Long,
        folder: String, excluded: List<String>, limit: Int, offset: Int,
        q2: String = "", q3: String = "", q4: String = ""): List<LocalAudioGroup>
}

internal data class LocalQueueTrack(
    val id: String, val title: String, val artist: String, val album: String, val durationMs: Long,
    val artwork: String, val uri: String, val bitrate: Int, val codec: String, val genre: String, val year: Int,
    val lossless: Boolean
) {
    fun track() = MusicTrack(id, title, artist, album, durationMs, artwork, uri, bitrateKbps = bitrate / 1000,
        qualityBadge = codec, genre = genre, year = year.takeIf { it > 0 }?.toString().orEmpty(),
        source = "LOCAL", isLossless = lossless)
}
