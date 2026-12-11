package com.example.data.local

import androidx.room.Embedded
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class ArtistAffinityData(
    val artistName: String,
    val playCount: Int,
    val avgCompletion: Float,
    val completedCount: Int
)

data class GenreAffinityData(
    val genre: String,
    val playCount: Int,
    val avgCompletion: Float
)

data class LanguageAffinityData(
    val language: String,
    val playCount: Int,
    val avgCompletion: Float
)

data class TrackPlayCount(
    val trackId: String,
    val playCount: Int,
    val lastPlayed: Long
)

data class ActualPlayStamp(val id: Long, val trackId: String, val timestamp: Long,
    val playedDurationMs: Long, val trackDurationMs: Long, val completionRatio: Float,
    val completed: Boolean, val skipped: Boolean, val liked: Boolean, val metadata: String)

/** Count and complete recent events come from one SQLite read, including an empty database. */
data class ActualPlaySnapshotRow(val total: Int, @Embedded val event: ListeningEventEntity?, val inputRevision: String? = null,
    val artistInputRevision: String? = null, val trackMetadataRevision: String? = null,
    val artistMetadataRevision: String? = null)

data class ActualTrackPlayCount(val trackId: String, val artistName: String, val playCount: Int, val lastPlayed: Long)

@Dao
interface ListeningEventDao {
    @Query("SELECT EXISTS(SELECT 1 FROM listening_events WHERE eventType='ACTUAL_PLAY' AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' AND (playedDurationMs >= 30000 OR (trackDurationMs > 0 AND playedDurationMs >= (trackDurationMs + 1) / 2)))")
    suspend fun hasMeaningfulHistory(): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM listening_events WHERE eventType='ACTUAL_PLAY' AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' AND playedDurationMs > 0)")
    suspend fun hasActualPlaybackHistory(): Boolean

    @Query("SELECT * FROM listening_events WHERE trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' ORDER BY id")
    suspend fun allForBackup(): List<ListeningEventEntity>

    /** One service-owned occurrence counts once; playback milestones and feedback rows do not add plays. */
    @Query("""SELECT totals.trackId, COALESCE((SELECT latest.artistName FROM listening_events latest
        WHERE latest.trackId = totals.trackId AND latest.eventType = 'ACTUAL_PLAY' AND latest.playedDurationMs > 0
        ORDER BY latest.timestamp DESC, latest.id DESC LIMIT 1), '') AS artistName, totals.playCount, totals.lastPlayed
        FROM (SELECT trackId, COUNT(DISTINCT CASE WHEN sessionId != '' THEN 'session:' || sessionId ELSE 'event:' || id END) AS playCount,
        MAX(timestamp) AS lastPlayed FROM listening_events WHERE eventType = 'ACTUAL_PLAY' AND playedDurationMs > 0 AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' GROUP BY trackId) totals
        ORDER BY totals.lastPlayed DESC, totals.trackId""")
    suspend fun getActualTrackPlayCounts(): List<ActualTrackPlayCount>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertListeningEvent(event: ListeningEventEntity): Long

    // Actual playback rows are updated in place: milestones cannot inflate history counts.
    @Query("SELECT * FROM listening_events WHERE eventType = 'ACTUAL_PLAY' AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' ORDER BY timestamp DESC LIMIT 250")
    fun observeActualPlays(): Flow<List<ListeningEventEntity>>

    @Query("SELECT * FROM listening_events WHERE eventType = 'ACTUAL_PLAY' AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' ORDER BY timestamp DESC, id DESC LIMIT :limit")
    suspend fun getActualPlays(limit: Int = 300): List<ListeningEventEntity>

    // Keyset paging avoids repeatedly decoding/skipping the whole long-term
    // window. The (timestamp, id) cursor also handles plays with equal timestamps.
    @Query("SELECT * FROM listening_events WHERE eventType = 'ACTUAL_PLAY' AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' AND (timestamp < :beforeTimestamp OR (timestamp = :beforeTimestamp AND id < :beforeId)) ORDER BY timestamp DESC, id DESC LIMIT :limit")
    suspend fun getActualPlaysBefore(beforeTimestamp: Long, beforeId: Long, limit: Int): List<ListeningEventEntity>

    @Query("SELECT trackId FROM listening_events WHERE eventType = 'ACTUAL_PLAY' AND playedDurationMs > 0 AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' GROUP BY trackId ORDER BY MAX(timestamp) DESC LIMIT 20")
    suspend fun getRecentActualTrackIds(): List<String>

    @Query("SELECT id, trackId, timestamp, playedDurationMs, trackDurationMs, completionRatio, completed, skipped, liked, artistId || '|' || artistName || '|' || album || '|' || genre || '|' || language || '|' || sessionId || '|' || source AS metadata FROM listening_events WHERE eventType = 'ACTUAL_PLAY' AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' ORDER BY timestamp DESC LIMIT 250")
    fun observeActualPlayStamps(): Flow<List<ActualPlayStamp>>

    @Query("""
        SELECT totals.total, recent.*, (SELECT epoch || ':' || generation FROM home_input_revision WHERE id = 1) AS inputRevision,
        (SELECT 'artists:' || epoch || ':' || generation FROM home_input_revision WHERE id = 2) AS artistInputRevision,
        (SELECT epoch || ':' || generation FROM home_input_revision WHERE id = 4) AS trackMetadataRevision,
        (SELECT epoch || ':' || generation FROM home_input_revision WHERE id = 3) AS artistMetadataRevision FROM
        (SELECT CASE WHEN :countLifetime THEN (
            SELECT COUNT(*) FROM listening_events WHERE eventType = 'ACTUAL_PLAY' AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL'
        ) ELSE EXISTS(
            SELECT 1 FROM listening_events WHERE eventType = 'ACTUAL_PLAY' AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL'
        ) END AS total) AS totals
        LEFT JOIN (SELECT * FROM listening_events WHERE eventType = 'ACTUAL_PLAY' AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL'
            ORDER BY timestamp DESC, id DESC LIMIT 300) AS recent ON 1 = 1
        ORDER BY recent.timestamp DESC, recent.id DESC
    """)
    fun observeActualPlaySnapshot(countLifetime: Boolean = true): Flow<List<ActualPlaySnapshotRow>>

    @Query("SELECT epoch || ':' || generation FROM home_input_revision WHERE id = 1")
    suspend fun getHomeInputRevision(): String?

    @Query("SELECT 'artists:' || epoch || ':' || generation FROM home_input_revision WHERE id = 2")
    suspend fun getArtistInputRevision(): String?

    // A scalar invalidation signal preserves older history when rows are deleted or restored.
    @Query("SELECT COUNT(*) FROM listening_events WHERE eventType = 'ACTUAL_PLAY' AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL'")
    fun observeActualPlayCount(): Flow<Int>

    @Query("SELECT * FROM listening_events WHERE id IN (:ids)")
    suspend fun getEventsByIds(ids: List<Long>): List<ListeningEventEntity>
    @Query("SELECT * FROM listening_events WHERE sessionId=:occurrence AND eventType='ACTUAL_PLAY' LIMIT 1")
    suspend fun getActualPlayForOccurrence(occurrence: String): ListeningEventEntity?

    /**
     * Cold-Start Query: Checks how many tracks have been played meaningfully
     * (> 30 seconds played, or completed, or >= 50% completed).
     * Cold-Start mode is active when count < 5.
     */
    @Query("SELECT COUNT(*) FROM listening_events WHERE trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' AND (playedDurationMs >= 30000 OR completed = 1 OR completionRatio >= 0.5)")
    suspend fun getMeaningfulListeningCount(): Int

    @Query("SELECT COUNT(*) FROM listening_events WHERE trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' AND (playedDurationMs >= 30000 OR completed = 1 OR completionRatio >= 0.5)")
    fun getMeaningfulListeningCountFlow(): Flow<Int>

    @Query("SELECT * FROM listening_events WHERE trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentEvents(limit: Int): List<ListeningEventEntity>

    @Query("SELECT * FROM listening_events WHERE eventType = 'ACTUAL_PLAY' AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' AND timestamp >= :fromMs AND timestamp < :untilMs ORDER BY timestamp DESC, id DESC LIMIT :limit")
    suspend fun getPulseOccurrences(fromMs: Long, untilMs: Long, limit: Int = 800): List<ListeningEventEntity>

    @Query("SELECT * FROM listening_events WHERE trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' AND timestamp >= :sinceTimestamp ORDER BY timestamp DESC")
    suspend fun getEventsSince(sinceTimestamp: Long): List<ListeningEventEntity>

    /**
     * Top played artists in last N days with aggregated completion ratios.
     */
    @Query("""
        SELECT artistName, COUNT(*) as playCount, AVG(completionRatio) as avgCompletion, 
               SUM(CASE WHEN completed = 1 THEN 1 ELSE 0 END) as completedCount 
        FROM listening_events 
        WHERE timestamp >= :sinceTimestamp AND artistName != '' AND eventType = 'ACTUAL_PLAY' AND playedDurationMs > 0 AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL'
        GROUP BY LOWER(TRIM(artistName))
        ORDER BY playCount DESC 
        LIMIT :limit
    """)
    suspend fun getTopArtistsSince(sinceTimestamp: Long, limit: Int): List<ArtistAffinityData>

    /**
     * Top genres weighted by recency and implicit feedback scores.
     */
    @Query("""
        SELECT genre, COUNT(*) as playCount, AVG(completionRatio) as avgCompletion 
        FROM listening_events 
        WHERE timestamp >= :sinceTimestamp AND genre != '' AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL'
        GROUP BY genre 
        ORDER BY playCount DESC 
        LIMIT :limit
    """)
    suspend fun getTopGenresSince(sinceTimestamp: Long, limit: Int): List<GenreAffinityData>

    /**
     * Top languages weighted by recency and implicit feedback scores.
     */
    @Query("""
        SELECT language, COUNT(*) as playCount, AVG(completionRatio) as avgCompletion 
        FROM listening_events 
        WHERE timestamp >= :sinceTimestamp AND language != '' AND trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL'
        GROUP BY language 
        ORDER BY playCount DESC 
        LIMIT :limit
    """)
    suspend fun getTopLanguagesSince(sinceTimestamp: Long, limit: Int): List<LanguageAffinityData>

    /**
     * Query recent unique tracks for "Quick Picks" and "Listen Again".
     */
    @Query("""
        SELECT DISTINCT trackId 
        FROM listening_events 
        WHERE trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' AND (playedDurationMs >= 30000 OR completed = 1) 
        ORDER BY timestamp DESC 
        LIMIT :limit
    """)
    suspend fun getRecentUniqueTrackIds(limit: Int): List<String>

    /**
     * Session deduplication: query tracks played in the active session.
     */
    @Query("SELECT DISTINCT trackId FROM listening_events WHERE sessionId = :sessionId")
    suspend fun getSessionPlayedTrackIds(sessionId: String): List<String>

    @Query("""
        SELECT trackId, COUNT(*) as playCount, MAX(timestamp) as lastPlayed 
        FROM listening_events 
        WHERE trackId NOT LIKE 'local-audio-%' AND trackId NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL'
        GROUP BY trackId 
        ORDER BY playCount DESC, lastPlayed DESC 
        LIMIT :limit
    """)
    suspend fun getMostPlayedTracks(limit: Int): List<TrackPlayCount>

    @Query("DELETE FROM listening_events WHERE timestamp < :cutoffTimestamp")
    suspend fun pruneOldEvents(cutoffTimestamp: Long)
}
