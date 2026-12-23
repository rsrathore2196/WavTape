package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.performance.AppDispatchers
import kotlinx.coroutines.asExecutor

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

@Dao
internal interface SmartPlaylistDao {
    @Query("SELECT rules FROM smart_playlists WHERE playlistId = :id")
    suspend fun rule(id: Long): String?
    @Upsert
    suspend fun save(row: SmartPlaylistEntity)
}

@Database(
    entities = [TrackEntity::class, PlaylistEntity::class, PlaylistTrackCrossRef::class, ListeningEventEntity::class, ListeningTotal::class, ListeningCheckpoint::class, ListeningIdentityMigration::class, HomeInputRevision::class, ConnectedCollectionEntity::class, LocalAudioEntry::class, LocalAudioSource::class, LocalAudioCheckpoint::class, LocalAudioLocation::class, SmartPlaylistEntity::class],
    version = 24,
    exportSchema = true
)
abstract class MusicDatabase : RoomDatabase() {
    abstract fun listeningStatsDao(): ListeningStatsDao
    abstract fun musicDao(): MusicDao
    abstract fun listeningEventDao(): ListeningEventDao
    internal abstract fun localAudioDao(): LocalAudioDao
    internal abstract fun smartPlaylistDao(): SmartPlaylistDao

    companion object {
        @Volatile
        private var INSTANCE: MusicDatabase? = null

        fun hasColumn(db: SupportSQLiteDatabase, table: String, column: String): Boolean {
            db.query("PRAGMA table_info(`$table`)").use { cursor ->
                val nameIndex = cursor.getColumnIndex("name")
                if (nameIndex != -1) {
                    while (cursor.moveToNext()) {
                        if (cursor.getString(nameIndex).equals(column, ignoreCase = true)) {
                            return true
                        }
                    }
                }
            }
            return false
        }

        fun addColumnIfNotExists(db: SupportSQLiteDatabase, table: String, column: String, columnDef: String) {
            if (!hasColumn(db, table, column)) {
                db.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $columnDef")
            }
        }

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_track_cross_ref_trackId` ON `playlist_track_cross_ref` (`trackId`)")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfNotExists(db, "tracks", "singers", "TEXT NOT NULL DEFAULT ''")
                addColumnIfNotExists(db, "tracks", "writer", "TEXT NOT NULL DEFAULT ''")
                addColumnIfNotExists(db, "tracks", "language", "TEXT NOT NULL DEFAULT ''")
                addColumnIfNotExists(db, "tracks", "year", "TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfNotExists(db, "tracks", "source", "TEXT NOT NULL DEFAULT 'HD Stream'")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfNotExists(db, "tracks", "isrc", "TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `listening_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `trackId` TEXT NOT NULL,
                        `artistId` TEXT NOT NULL,
                        `artistName` TEXT NOT NULL,
                        `album` TEXT NOT NULL,
                        `genre` TEXT NOT NULL,
                        `language` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `playedDurationMs` INTEGER NOT NULL,
                        `trackDurationMs` INTEGER NOT NULL,
                        `completionRatio` REAL NOT NULL,
                        `completed` INTEGER NOT NULL,
                        `skipped` INTEGER NOT NULL,
                        `liked` INTEGER NOT NULL,
                        `source` TEXT NOT NULL,
                        `eventType` TEXT NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_events_trackId` ON `listening_events` (`trackId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_events_artistName` ON `listening_events` (`artistName`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_events_timestamp` ON `listening_events` (`timestamp`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_events_sessionId` ON `listening_events` (`sessionId`)")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `artwork_cache` (
                        `cacheKey` TEXT NOT NULL,
                        `rawArtworkUrl` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        PRIMARY KEY(`cacheKey`)
                    )
                """.trimIndent())
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Ensure both relationship and listening indices exist in legacy databases.
                // CREATE INDEX leaves every record and playlist order unchanged.
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_playlist_track_cross_ref_trackId` ON `playlist_track_cross_ref` (`trackId`)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `listening_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `trackId` TEXT NOT NULL,
                        `artistId` TEXT NOT NULL,
                        `artistName` TEXT NOT NULL,
                        `album` TEXT NOT NULL,
                        `genre` TEXT NOT NULL,
                        `language` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `playedDurationMs` INTEGER NOT NULL,
                        `trackDurationMs` INTEGER NOT NULL,
                        `completionRatio` REAL NOT NULL,
                        `completed` INTEGER NOT NULL,
                        `skipped` INTEGER NOT NULL,
                        `liked` INTEGER NOT NULL,
                        `source` TEXT NOT NULL,
                        `eventType` TEXT NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_events_trackId` ON `listening_events` (`trackId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_events_artistName` ON `listening_events` (`artistName`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_events_timestamp` ON `listening_events` (`timestamp`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_listening_events_sessionId` ON `listening_events` (`sessionId`)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS `artwork_cache` (
                        `cacheKey` TEXT NOT NULL,
                        `rawArtworkUrl` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        PRIMARY KEY(`cacheKey`)
                    )
                """.trimIndent())
            }
        }

        val MIGRATION_8_7 = object : Migration(8, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Version 8 and 7 share identical entity schemas; data is safely preserved.
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfNotExists(db, "tracks", "primaryArtists", "TEXT NOT NULL DEFAULT '[]'")
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_listening_events_eventType_timestamp_id ON listening_events(eventType, timestamp, id)")
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE `playlist_entries_new` (`playlistId` INTEGER NOT NULL, `trackId` TEXT NOT NULL, `orderIndex` INTEGER NOT NULL, `entryId` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL)")
                db.execSQL("INSERT INTO `playlist_entries_new` (`playlistId`, `trackId`, `orderIndex`) SELECT `playlistId`, `trackId`, `orderIndex` FROM `playlist_track_cross_ref` ORDER BY rowid")
                db.execSQL("DROP TABLE `playlist_track_cross_ref`")
                db.execSQL("ALTER TABLE `playlist_entries_new` RENAME TO `playlist_track_cross_ref`")
                db.execSQL("CREATE INDEX `index_playlist_track_cross_ref_trackId` ON `playlist_track_cross_ref` (`trackId`)")
                db.execSQL("CREATE INDEX `index_playlist_track_cross_ref_playlistId_orderIndex` ON `playlist_track_cross_ref` (`playlistId`, `orderIndex`)")
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Only obsolete image-lookup mappings are removed; the library and history remain intact.
                db.execSQL("DROP TABLE IF EXISTS `artwork_cache`")
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS listening_totals (origin TEXT NOT NULL, bucket TEXT NOT NULL, kind TEXT NOT NULL, identity TEXT NOT NULL, trackId TEXT NOT NULL, title TEXT NOT NULL, artist TEXT NOT NULL, artistId TEXT NOT NULL, coverUrl TEXT NOT NULL, durationMs INTEGER NOT NULL, isrc TEXT NOT NULL, listenedMs INTEGER NOT NULL, plays INTEGER NOT NULL, PRIMARY KEY(origin, bucket, kind, identity))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_listening_totals_kind_bucket ON listening_totals (kind, bucket)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_listening_totals_kind_identity ON listening_totals (kind, identity)")
                db.execSQL("CREATE TABLE IF NOT EXISTS listening_checkpoint (id INTEGER NOT NULL PRIMARY KEY, occurrence TEXT NOT NULL, days TEXT NOT NULL, eventId INTEGER NOT NULL)")
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE listening_checkpoint_new (occurrence TEXT NOT NULL PRIMARY KEY, days TEXT NOT NULL, eventId INTEGER NOT NULL)")
                db.execSQL("INSERT INTO listening_checkpoint_new (occurrence, days, eventId) SELECT occurrence, days, eventId FROM listening_checkpoint")
                db.execSQL("DROP TABLE listening_checkpoint")
                db.execSQL("ALTER TABLE listening_checkpoint_new RENAME TO listening_checkpoint")
                db.execSQL("CREATE TABLE listening_identity_migrations (origin TEXT NOT NULL, bucket TEXT NOT NULL, catalogIdentity TEXT NOT NULL, canonicalIdentity TEXT NOT NULL, listenedMs INTEGER NOT NULL, plays INTEGER NOT NULL, PRIMARY KEY(origin, bucket, catalogIdentity))")
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS home_input_revision (id INTEGER NOT NULL PRIMARY KEY, epoch TEXT NOT NULL, generation INTEGER NOT NULL, replacingTrack TEXT, replacingEvent INTEGER)")
                HomeInputRevisionTriggers.install(db)
            }
        }

        private val homeRevisionCallback = object : Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) { HomeInputRevisionTriggers.install(db) }
        }

        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS connected_collections (provider TEXT NOT NULL, accountId TEXT NOT NULL, remoteId TEXT NOT NULL, playlistId INTEGER NOT NULL, PRIMARY KEY(provider, accountId, remoteId), FOREIGN KEY(playlistId) REFERENCES playlists(playlistId) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_connected_collections_playlistId ON connected_collections (playlistId)")
            }
        }

        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS local_audio (
                      id TEXT NOT NULL PRIMARY KEY, uri TEXT NOT NULL, fileName TEXT NOT NULL, folder TEXT NOT NULL,
                      size INTEGER NOT NULL, modified INTEGER NOT NULL, generation INTEGER NOT NULL, seen INTEGER NOT NULL,
                      available INTEGER NOT NULL, title TEXT NOT NULL, artist TEXT NOT NULL, album TEXT NOT NULL,
                      albumArtist TEXT NOT NULL, genre TEXT NOT NULL, year INTEGER NOT NULL, trackNumber INTEGER NOT NULL,
                      discNumber INTEGER NOT NULL, durationMs INTEGER NOT NULL, artwork TEXT NOT NULL,
                      codec TEXT NOT NULL, sampleRate INTEGER NOT NULL, channels INTEGER NOT NULL,
                      bitDepth INTEGER NOT NULL, bitrate INTEGER NOT NULL, lossless INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_local_audio_uri ON local_audio(uri)")
                for (column in listOf("title", "album", "artist", "folder")) {
                    db.execSQL("CREATE INDEX IF NOT EXISTS index_local_audio_available_$column ON local_audio(available, $column)")
                }
                db.execSQL("CREATE TABLE IF NOT EXISTS local_audio_sources (uri TEXT NOT NULL PRIMARY KEY)")
            }
        }

        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE local_audio ADD COLUMN scope TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE local_audio ADD COLUMN fingerprint TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE local_audio ADD COLUMN searchText TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE local_audio ADD COLUMN added INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE local_audio ADD COLUMN nonMusic INTEGER NOT NULL DEFAULT 0")
                db.execSQL("""
                    UPDATE local_audio SET
                      scope = CASE WHEN uri LIKE 'content://media/%/file/%'
                        THEN 'media:' || substr(substr(uri, 17), 1, instr(substr(uri, 17), '/') - 1) ELSE '' END,
                      searchText = lower(title || char(31) || artist || char(31) || album || char(31) ||
                        albumArtist || char(31) || genre || char(31) || folder)
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_local_audio_scope_available ON local_audio(scope, available)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_local_audio_fingerprint ON local_audio(fingerprint)")
                db.execSQL("CREATE TABLE IF NOT EXISTS local_audio_checkpoints (scope TEXT NOT NULL PRIMARY KEY, version TEXT NOT NULL, generation INTEGER NOT NULL)")
            }
        }

        val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE local_audio ADD COLUMN contentDigest TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE local_audio ADD COLUMN embeddedArtwork INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE local_audio SET embeddedArtwork = 1 WHERE artwork != ''")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS local_audio_locations (
                        uri TEXT NOT NULL PRIMARY KEY, trackId TEXT NOT NULL, scope TEXT NOT NULL,
                        seen INTEGER NOT NULL, state INTEGER NOT NULL, retryAfter INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_local_audio_locations_trackId_state_scope ON local_audio_locations(trackId, state, scope)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_local_audio_locations_scope_seen ON local_audio_locations(scope, seen)")
                db.execSQL("""
                    INSERT INTO local_audio_locations (uri, trackId, scope, seen, state, retryAfter)
                    SELECT uri, id, scope, seen, CASE WHEN available = 1 THEN 0 ELSE 1 END, 0 FROM local_audio
                """.trimIndent())
            }
        }

        val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE local_audio ADD COLUMN digestRetryAfter INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE local_audio ADD COLUMN relocationFrom TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_local_audio_contentDigest ON local_audio(contentDigest)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_local_audio_relocationFrom ON local_audio(relocationFrom)")
                db.execSQL("ALTER TABLE local_audio_locations RENAME TO local_audio_locations_old")
                db.execSQL("""
                    CREATE TABLE local_audio_locations (
                        uri TEXT NOT NULL, trackId TEXT NOT NULL, scope TEXT NOT NULL,
                        seen INTEGER NOT NULL, state INTEGER NOT NULL, retryAfter INTEGER NOT NULL,
                        retryCount INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (uri, scope)
                    )
                """.trimIndent())
                db.execSQL("""
                    INSERT INTO local_audio_locations (uri, trackId, scope, seen, state, retryAfter)
                    SELECT uri, trackId, scope, seen, state, retryAfter FROM local_audio_locations_old
                """.trimIndent())
                db.execSQL("DROP TABLE local_audio_locations_old")
                db.execSQL("CREATE INDEX index_local_audio_locations_trackId_state_scope ON local_audio_locations(trackId, state, scope)")
                db.execSQL("CREATE INDEX index_local_audio_locations_scope_seen ON local_audio_locations(scope, seen)")
            }
        }

        val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE local_audio ADD COLUMN digestRetryCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE local_audio ADD COLUMN relocationExpiresAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE local_audio SET relocationExpiresAt = CAST(strftime('%s', 'now') AS INTEGER) * 1000 + 300000 WHERE relocationFrom != ''")
                db.execSQL("UPDATE local_audio_locations SET retryAfter = CAST(strftime('%s', 'now') AS INTEGER) * 1000 WHERE state IN (1, 2) AND retryAfter = 0")
            }
        }

        val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                addColumnIfNotExists(db, "tracks", "artistCredits", "TEXT NOT NULL DEFAULT '[]'")
            }
        }

        val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS collaborative_playlists (playlistId INTEGER NOT NULL PRIMARY KEY, remoteId TEXT NOT NULL, role TEXT NOT NULL, snapshot TEXT NOT NULL, pending TEXT NOT NULL, nextSequence INTEGER NOT NULL, problem TEXT NOT NULL, FOREIGN KEY(playlistId) REFERENCES playlists(playlistId) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_collaborative_playlists_remoteId ON collaborative_playlists (remoteId)")
                db.execSQL("CREATE TABLE IF NOT EXISTS smart_playlists (playlistId INTEGER NOT NULL PRIMARY KEY, rules TEXT NOT NULL, FOREIGN KEY(playlistId) REFERENCES playlists(playlistId) ON UPDATE NO ACTION ON DELETE CASCADE)")
            }
        }

        val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // The last local replica already lives in playlists, tracks and playlist_track_cross_ref.
                db.execSQL("DROP TABLE IF EXISTS collaborative_playlists")
            }
        }

        val ALL_MIGRATIONS = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_7,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24
        )

        fun getDatabase(context: Context): MusicDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    MusicDatabase::class.java,
                    "xtreme_music_db"
                )
                    .setQueryExecutor(AppDispatchers.Database.asExecutor())
                    .setTransactionExecutor(AppDispatchers.Io.asExecutor())
                    .addMigrations(*ALL_MIGRATIONS)
                    .addCallback(homeRevisionCallback)
                    // Missing upgrade/downgrade paths must fail and leave the existing
                    // database intact. Never add destructive migration fallbacks here.
                    .build()
                INSTANCE = instance
                instance
            }
        }

        fun createInMemoryDatabase(context: Context): MusicDatabase {
            return Room.inMemoryDatabaseBuilder(context.applicationContext, MusicDatabase::class.java)
                .addCallback(homeRevisionCallback)
                .allowMainThreadQueries()
                .build()
        }
    }
}
