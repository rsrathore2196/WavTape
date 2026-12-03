package com.example.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import com.example.data.model.MusicTrack
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "local_audio", indices = [
    Index("uri", unique = true), Index("available", "title"), Index("available", "album"),
    Index("available", "artist"), Index("available", "folder")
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
    val lossless: Boolean
) {
    fun track() = MusicTrack(id, title, artist, album, durationMs, artwork, uri, bitrateKbps = bitrate / 1000,
        qualityBadge = codec, genre = genre, year = year.takeIf { it > 0 }?.toString().orEmpty(),
        source = "LOCAL", isLossless = lossless)
}

@Entity(tableName = "local_audio_sources")
internal data class LocalAudioSource(@PrimaryKey val uri: String)

internal data class LocalAudioGroup(val id: String, val label: String, val count: Int)

@Dao
internal interface LocalAudioDao {
    @Upsert suspend fun save(rows: List<LocalAudioEntry>)
    @Upsert suspend fun addSource(source: LocalAudioSource)
    @Query("SELECT uri FROM local_audio_sources")
    suspend fun sources(): List<String>
    @Query("DELETE FROM local_audio_sources WHERE uri = :uri")
    suspend fun forgetSource(uri: String)
    @Query("SELECT * FROM local_audio WHERE uri IN (:uris)")
    suspend fun byUri(uris: List<String>): List<LocalAudioEntry>
    @Query("SELECT * FROM local_audio WHERE id IN (:ids)")
    suspend fun byId(ids: List<String>): List<LocalAudioEntry>
    @Query("UPDATE local_audio SET seen = :scan, available = 1 WHERE id IN (:ids)")
    suspend fun present(ids: List<String>, scan: Long)
    @Query("UPDATE local_audio SET available = 0 WHERE seen != :scan AND available = 1")
    suspend fun finish(scan: Long)
    @Query("SELECT COUNT(*) FROM local_audio WHERE available = 1")
    fun count(): Flow<Int>

    @Query("""
        SELECT * FROM local_audio WHERE available = 1
          AND (:query = '' OR instr(lower(title), :query) > 0 OR instr(lower(artist), :query) > 0
            OR instr(lower(album), :query) > 0 OR instr(lower(albumArtist), :query) > 0
            OR instr(lower(folder), :query) > 0 OR instr(lower(genre), :query) > 0)
          AND (:groupBy = '' OR CASE :groupBy
            WHEN 'Albums' THEN album || char(31) || coalesce(nullif(albumArtist, ''), artist)
            WHEN 'Artists' THEN artist ELSE folder END = :group)
        ORDER BY CASE WHEN :sort = 'Recent' THEN modified ELSE 0 END DESC,
          CASE WHEN :sort = 'Artist' THEN artist ELSE '' END COLLATE NOCASE,
          CASE WHEN :groupBy = 'Albums' THEN discNumber ELSE 0 END,
          CASE WHEN :groupBy = 'Albums' THEN trackNumber ELSE 0 END, title COLLATE NOCASE, id
        LIMIT :limit OFFSET :offset
    """)
    suspend fun page(query: String, groupBy: String, group: String, sort: String, limit: Int, offset: Int): List<LocalAudioEntry>

    @Query("""
        SELECT CASE :groupBy WHEN 'Albums' THEN album || char(31) || coalesce(nullif(albumArtist, ''), artist)
                  WHEN 'Artists' THEN artist ELSE folder END AS id,
               CASE :groupBy WHEN 'Albums' THEN album WHEN 'Artists' THEN artist ELSE folder END AS label, COUNT(*) AS count
        FROM local_audio WHERE available = 1
        GROUP BY id HAVING :query = '' OR instr(lower(label), :query) > 0 OR instr(lower(id), :query) > 0
        ORDER BY label COLLATE NOCASE, id LIMIT :limit OFFSET :offset
    """)
    suspend fun groups(query: String, groupBy: String, limit: Int, offset: Int): List<LocalAudioGroup>
}
