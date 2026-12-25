package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

data class ArtistTrackCredits(val id: String, val artist: String, val singers: String, val writer: String, val primaryArtists: String, val artistCredits: String = "[]")

enum class PlaylistAddResult {
    ADDED,
    ALREADY_EXISTS
}

@Dao
interface MusicDao {
    @Query("SELECT playlistId FROM connected_collections WHERE provider = :provider AND accountId = :accountId AND remoteId = :remoteId")
    suspend fun importedPlaylistId(provider: String, accountId: String, remoteId: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveConnectedCollection(collection: ConnectedCollectionEntity)

    @Query("SELECT COUNT(*) FROM tracks WHERE isLiked = 1")
    fun observeFavoriteCount(): Flow<Int>

    // Catalog metadata must never replace persisted user choices or listening history.
    @Transaction
    suspend fun mergeTrackMetadata(track: TrackEntity) {
        val existing = getTrackById(track.id)
        val merged = if (existing == null) track else mergeSavedTrackEntity(existing, track)
        if (merged != existing) insertOrUpdateTrack(merged)
    }

    @Transaction
    suspend fun mergeTracksMetadata(tracks: List<TrackEntity>) {
        val rows = tracks.distinctBy { it.id }
        val existing = rows.map { it.id }.chunked(900).flatMap { getTracksByIds(it) }.associateBy { it.id }
        val changed = rows.mapNotNull { track ->
            val local = existing[track.id]
            val merged = if (local == null) track else mergeSavedTrackEntity(local, track)
            merged.takeIf { it != local }
        }
        if (changed.isNotEmpty()) insertOrUpdateTracks(changed)
    }

    @Transaction
    suspend fun recordTrackPlayed(track: TrackEntity, timestamp: Long) {
        if (com.example.data.model.isLocalTrackIdOrSource(track.id, track.source)) return
        mergeTrackMetadata(track)
        updateLastPlayed(track.id, timestamp)
    }

    @Transaction
    suspend fun toggleTrackFavorite(track: TrackEntity): Boolean {
        val existing = getTrackById(track.id)
        val liked = !(existing?.isLiked ?: track.isLiked)
        if (existing == null) insertOrUpdateTrack(track.copy(isLiked = liked))
        else updateFavorite(track.id, liked)
        return liked
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateTrack(track: TrackEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdateTracks(tracks: List<TrackEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMissingTracks(tracks: List<TrackEntity>)

    @Query("SELECT * FROM tracks WHERE isLiked = 1 ORDER BY addedAt DESC")
    fun getFavoriteTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE isLiked = 1 AND id NOT LIKE 'local-audio-%' AND id NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' ORDER BY addedAt DESC, id LIMIT 20")
    fun observeRecommendationFavorites(): Flow<List<TrackEntity>>

    // Browser status needs identities, not every artwork/stream/metadata column.
    @Query("SELECT id FROM tracks WHERE isLiked = 1 ORDER BY addedAt DESC")
    fun observeFavoriteTrackIds(): Flow<List<String>>

    @Query("SELECT * FROM tracks WHERE lastPlayedAt > 0 AND id NOT LIKE 'local-audio-%' AND id NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' ORDER BY lastPlayedAt DESC LIMIT 20")
    fun getRecentlyPlayedTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE isCached = 1 AND id NOT LIKE 'local-audio-%' AND id NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' ORDER BY addedAt DESC")
    fun getCachedTracks(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE isCached = 1 AND id NOT LIKE 'local-audio-%' AND id NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' ORDER BY addedAt DESC LIMIT :limit")
    suspend fun getCachedTracksSync(limit: Int = 100): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE (language = :language OR genre LIKE '%' || :language || '%') AND id NOT LIKE 'local-audio-%' AND id NOT LIKE 'local-dsd-%' AND UPPER(source) != 'LOCAL' ORDER BY addedAt DESC LIMIT :limit")
    suspend fun getTracksByLanguageSync(language: String, limit: Int = 30): List<TrackEntity>

    @Query("UPDATE tracks SET isrc=:isrc WHERE id=:trackId AND isrc=''")
    suspend fun rememberRecordingIsrc(trackId: String, isrc: String)

    @Query("SELECT * FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getTrackById(trackId: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE id IN (:trackIds)")
    suspend fun getTracksByIds(trackIds: List<String>): List<TrackEntity>

    @Query("SELECT id, artist, singers, writer, primaryArtists, artistCredits FROM tracks WHERE id IN (:trackIds)")
    suspend fun getArtistCreditsByIds(trackIds: List<String>): List<ArtistTrackCredits>

    @Query("SELECT * FROM tracks WHERE id IN (:trackIds)")
    fun observeTracksByIds(trackIds: List<String>): Flow<List<TrackEntity>>

    @Query("UPDATE tracks SET isLiked = :isLiked WHERE id = :trackId")
    suspend fun updateFavorite(trackId: String, isLiked: Boolean)

    @Query("UPDATE tracks SET isLiked = 1 WHERE id IN (:trackIds)")
    suspend fun markTracksFavorite(trackIds: List<String>)

    @Transaction
    suspend fun mergeFavorites(tracks: List<TrackEntity>) {
        val favorites = getAllFavoriteTracksSync().map(TrackEntity::toMusicTrack)
        val newIds = com.example.data.importer.newImportedTracks(favorites, tracks.map(TrackEntity::toMusicTrack))
            .mapTo(mutableSetOf()) { it.id }
        val rows = tracks.distinctBy { it.id }.filter { it.id in newIds }
        if (rows.isEmpty()) return
        mergeTracksMetadata(keepLocalImportMetadata(rows))
        rows.map { it.id }.chunked(900).forEach { markTracksFavorite(it) }
    }

    private suspend fun keepLocalImportMetadata(tracks: List<TrackEntity>): List<TrackEntity> {
        val existing = tracks.map { it.id }.distinct().chunked(900).flatMap { getTracksByIds(it) }.associateBy { it.id }
        return tracks.map { row ->
            val saved = existing[row.id] ?: return@map row
            val localAudio = android.net.Uri.parse(saved.audioUrl).scheme in setOf("file", "content")
            val localCover = android.net.Uri.parse(saved.coverUrl).scheme in setOf("file", "content")
            row.copy(coverUrl = if (localCover) saved.coverUrl else row.coverUrl.ifBlank { saved.coverUrl },
                audioUrl = if (localAudio) saved.audioUrl else row.audioUrl,
                durationMs = row.durationMs.takeIf { it > 0 } ?: saved.durationMs,
                bitrateKbps = if (localAudio) saved.bitrateKbps else row.bitrateKbps,
                qualityBadge = if (localAudio) saved.qualityBadge else row.qualityBadge,
                isrc = row.isrc.ifBlank { saved.isrc })
        }
    }

    @Query("UPDATE tracks SET lastPlayedAt = :timestamp WHERE id = :trackId")
    suspend fun updateLastPlayed(trackId: String, timestamp: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    fun getAllPlaylists(): Flow<List<PlaylistEntity>>

    @Transaction
    suspend fun deletePlaylist(playlistId: Long) {
        deletePlaylistTrackRefs(playlistId)
        deletePlaylistRow(playlistId)
        prunePendingPlaylistTracks()
    }

    @Query("DELETE FROM playlist_track_cross_ref WHERE playlistId = :playlistId")
    suspend fun deletePlaylistTrackRefs(playlistId: Long)

    @Query("DELETE FROM playlists WHERE playlistId = :playlistId")
    suspend fun deletePlaylistRow(playlistId: Long)

    @Query("DELETE FROM playlist_track_cross_ref WHERE NOT EXISTS (SELECT 1 FROM playlists p WHERE p.playlistId = playlist_track_cross_ref.playlistId) OR NOT EXISTS (SELECT 1 FROM tracks t WHERE t.id = playlist_track_cross_ref.trackId)")
    suspend fun removeOrphanPlaylistTrackRefs()

    @Query("UPDATE playlists SET title = :newTitle WHERE playlistId = :playlistId")
    suspend fun updatePlaylistTitle(playlistId: Long, newTitle: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistTrackRef(crossRef: PlaylistTrackCrossRef)

    @Query("SELECT COALESCE(MAX(orderIndex), -1) + 1 FROM playlist_track_cross_ref WHERE playlistId = :playlistId")
    suspend fun nextPlaylistOrder(playlistId: Long): Int

    @Query("SELECT * FROM playlist_track_cross_ref WHERE playlistId = :playlistId ORDER BY orderIndex, entryId")
    suspend fun playlistEntries(playlistId: Long): List<PlaylistTrackCrossRef>

    @Query("SELECT * FROM tracks WHERE id IN (SELECT trackId FROM playlist_track_cross_ref WHERE playlistId = :playlistId)")
    suspend fun playlistTracks(playlistId: Long): List<TrackEntity>

    @Query("UPDATE playlist_track_cross_ref SET trackId = :replacement WHERE playlistId = :playlistId AND entryId = :entryId AND trackId = :expected")
    suspend fun replacePendingPlaylistEntry(playlistId: Long, entryId: Long, expected: String, replacement: String): Int

    @Query("DELETE FROM tracks WHERE source = 'PLAYLIST_IMPORT_PENDING' AND NOT EXISTS (SELECT 1 FROM playlist_track_cross_ref WHERE trackId = tracks.id)")
    suspend fun prunePendingPlaylistTracks()

    /** Append new songs, preserving local edits, order and existing entry identities. */
    @Transaction
    suspend fun mergePlaylistEntries(playlistId: Long, tracks: List<TrackEntity>) {
        check(playlistExists(playlistId)) { "Playlist no longer exists" }
        val existing = playlistTracks(playlistId).map(TrackEntity::toMusicTrack)
        val newIds = com.example.data.importer.newImportedTracks(existing, tracks.map(TrackEntity::toMusicTrack))
            .mapTo(mutableSetOf()) { it.id }
        val rows = tracks.distinctBy { it.id }.filter { it.id in newIds }
        if (rows.isEmpty()) return
        mergeTracksMetadata(rows)
        var order = nextPlaylistOrder(playlistId)
        val additions = rows.map { track -> PlaylistTrackCrossRef(playlistId, track.id, order++) }
        insertPlaylistTrackRefs(additions)
    }

    @Transaction
    suspend fun mergeImportedPlaylist(playlist: PlaylistEntity, tracks: List<TrackEntity>): com.example.data.importer.SavedPlaylistImport {
        val name = com.example.data.importer.importedPlaylistName(playlist.title)
        val target = getAllPlaylistsSync().filter { com.example.data.importer.importedPlaylistName(it.title) == name }
            .minWithOrNull(compareBy<PlaylistEntity> { it.createdAt }.thenBy { it.playlistId })
        val existing = target?.let { playlistTracks(it.playlistId).map(TrackEntity::toMusicTrack) }.orEmpty()
        val newIds = com.example.data.importer.newImportedTracks(existing, tracks.map(TrackEntity::toMusicTrack))
            .mapTo(mutableSetOf()) { it.id }
        val rows = keepLocalImportMetadata(tracks.distinctBy { it.id }.filter { it.id in newIds })
        val localId = if (target == null) createPlaylistWithEntries(playlist, rows) else {
            if (rows.isNotEmpty()) mergePlaylistEntries(target.playlistId, rows)
            target.playlistId
        }
        return com.example.data.importer.SavedPlaylistImport(localId, rows.size)
    }

    @Query("SELECT EXISTS(SELECT 1 FROM playlists WHERE playlistId = :playlistId)")
    suspend fun playlistExists(playlistId: Long): Boolean

    @Query("DELETE FROM playlist_track_cross_ref WHERE playlistId = :playlistId AND entryId = :entryId")
    suspend fun removePlaylistEntry(playlistId: Long, entryId: Long)

    @Transaction
    suspend fun createPlaylistWithEntries(playlist: PlaylistEntity, tracks: List<TrackEntity>): Long {
        val id = insertPlaylist(playlist)
        mergeTracksMetadata(tracks)
        insertPlaylistTrackRefs(tracks.mapIndexed { index, track -> PlaylistTrackCrossRef(id, track.id, index) })
        return id
    }

    @Transaction
    suspend fun appendPlaylistTrack(playlistId: Long, track: TrackEntity): PlaylistAddResult {
        check(playlistExists(playlistId)) { "Playlist no longer exists" }
        val existing = playlistTracks(playlistId).map(TrackEntity::toMusicTrack)
        val additions = com.example.data.importer.newImportedTracks(existing, listOf(track.toMusicTrack()))
        if (additions.isEmpty()) return PlaylistAddResult.ALREADY_EXISTS
        mergeTrackMetadata(track)
        insertPlaylistTrackRef(PlaylistTrackCrossRef(playlistId, track.id, nextPlaylistOrder(playlistId)))
        return PlaylistAddResult.ADDED
    }

    @Query("DELETE FROM playlist_track_cross_ref WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: String)

    @Transaction
    @Query("SELECT * FROM playlists WHERE playlistId = :playlistId")
    fun getPlaylistWithTracks(playlistId: Long): Flow<PlaylistWithTracks?>

    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    suspend fun getAllPlaylistsSync(): List<PlaylistEntity>

    @Query("SELECT * FROM tracks WHERE isLiked = 1 ORDER BY addedAt DESC")
    suspend fun getAllFavoriteTracksSync(): List<TrackEntity>

    @Query("SELECT * FROM tracks")
    suspend fun getAllTracksSync(): List<TrackEntity>

    @Query("SELECT * FROM playlist_track_cross_ref ORDER BY playlistId, orderIndex, entryId")
    suspend fun getAllPlaylistCrossRefsSync(): List<PlaylistTrackCrossRef>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylists(playlists: List<PlaylistEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistTrackRefs(refs: List<PlaylistTrackCrossRef>)

    // Backup import must fail atomically on unexpected collisions, never delete and replace rows.
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRestoredPlaylists(playlists: List<PlaylistEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRestoredTracks(tracks: List<TrackEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRestoredPlaylistTrackRefs(refs: List<PlaylistTrackCrossRef>)

    @Transaction
    suspend fun deleteAllPlaylists() {
        deleteAllPlaylistCrossRefs()
        deleteAllPlaylistRows()
    }

    @Query("DELETE FROM playlists")
    suspend fun deleteAllPlaylistRows()

    @Query("DELETE FROM playlist_track_cross_ref")
    suspend fun deleteAllPlaylistCrossRefs()
}

private fun mergeSavedTrackEntity(existing: TrackEntity, incoming: TrackEntity): TrackEntity {
    val mergedTrack = com.example.data.repository.TrackMetadataMerger.merge(
        existing.toMusicTrack(),
        incoming.toMusicTrack()
    )
    val mergedEntity = TrackEntity.fromMusicTrack(mergedTrack)
    return existing.copy(
        title = mergedEntity.title.ifBlank { existing.title },
        artist = mergedEntity.artist.ifBlank { existing.artist },
        album = mergedEntity.album.ifBlank { existing.album },
        durationMs = mergedEntity.durationMs.takeIf { it > 0L } ?: existing.durationMs,
        coverUrl = mergedEntity.coverUrl.ifBlank { existing.coverUrl },
        audioUrl = existing.audioUrl.ifBlank { mergedEntity.audioUrl },
        bitrateKbps = maxOf(existing.bitrateKbps, mergedEntity.bitrateKbps),
        qualityBadge = existing.qualityBadge.ifBlank { mergedEntity.qualityBadge },
        genre = if (existing.genre.equals("Unknown", true) || existing.genre.isBlank()) mergedEntity.genre else existing.genre,
        singers = mergedEntity.singers.ifBlank { existing.singers },
        writer = mergedEntity.writer.ifBlank { existing.writer },
        primaryArtists = mergedEntity.primaryArtists.takeUnless { it == "[]" || it.isBlank() } ?: existing.primaryArtists,
        artistCredits = com.example.data.repository.CanonicalArtistIdentity.resolveEncodedTrackCredits(
            mergedEntity.artistCredits,
            existing.id,
            fallbackRaw = existing.artistCredits
        ),
        language = if (existing.language.equals("Unknown", true) || existing.language.isBlank()) mergedEntity.language else existing.language,
        year = mergedEntity.year.ifBlank { existing.year },
        isrc = mergedEntity.isrc.ifBlank { existing.isrc },
        source = existing.source.ifBlank { mergedEntity.source },
        isLiked = existing.isLiked,
        isCached = existing.isCached,
        lastPlayedAt = existing.lastPlayedAt,
        addedAt = existing.addedAt
    )
}

