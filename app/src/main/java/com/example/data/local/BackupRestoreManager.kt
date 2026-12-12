package com.example.data.local

import com.example.performance.AppDispatchers

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.DocumentsContract
import android.util.AtomicFile
import java.io.IOException
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.example.data.remote.StreamingAddons
import com.example.data.remote.YouTubeAudioStreamService
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object BackupRestoreManager {
    private const val BACKUP_SCHEMA = 8
    private val restoredSettingsEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    internal val restoredSettings = restoredSettingsEvents.asSharedFlow()
    private const val PREFS_NAME = "xtreme_backup_preferences"
    private const val KEY_AUTO_BACKUP_ENABLED = "auto_backup_enabled"
    private const val KEY_AUTO_BACKUP_LOCATION = "auto_backup_location"
    private const val KEY_LAST_BACKUP_TIME = "last_backup_time"
    private const val KEY_LAST_BACKUP_FILE = "last_backup_file"
    private const val KEY_LAST_BACKUP_NAME = "last_backup_name"
    private const val KEY_LAST_BACKUP_URI = "last_backup_uri"
    private const val KEY_LAST_BACKUP_SIZE = "last_backup_size"
    private const val KEY_LAST_BACKUP_TRACKS_COUNT = "last_backup_tracks_count"
    private const val KEY_LAST_BACKUP_PLAYLISTS_COUNT = "last_backup_playlists_count"
    private const val KEY_ASKED_STORAGE_PERMISSION = "asked_storage_permission"

    data class BackupInfo(
        val timestamp: Long,
        val formattedDate: String,
        val filePath: String,
        val fileName: String,
        val sizeFormatted: String,
        val tracksCount: Int,
        val playlistsCount: Int,
        val contentUri: String? = null
    )

    data class RestoreSummary(
        val success: Boolean,
        val message: String,
        val restoredPlaylistsCount: Int = 0,
        val restoredTracksCount: Int = 0,
        val profileRestored: Boolean = false,
        val needsOnboardingDetails: Boolean = false,
        val restoredListeningRowsCount: Int = 0,
        val restoredListeningEventsCount: Int = 0,
        val listeningStatsPresent: Boolean = false
    )

    private fun getPrefs(context: Context): SharedPreferences {
        return ReactiveSettingsRepository.preferences(context, PREFS_NAME)
    }

    // Permission helpers
    fun hasAskedStoragePermission(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_ASKED_STORAGE_PERMISSION, false)
    }

    fun setAskedStoragePermission(context: Context, asked: Boolean = true) {
        getPrefs(context).edit().putBoolean(KEY_ASKED_STORAGE_PERMISSION, asked).apply()
    }

    fun getRequiredStoragePermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= 29) emptyArray()
            else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    fun isStoragePermissionGranted(context: Context): Boolean {
        val permissions = getRequiredStoragePermissions()
        return permissions.all { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }
    }

    // Auto backup switch (default = false)
    fun isAutoBackupEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_AUTO_BACKUP_ENABLED, false)
    }

    fun setAutoBackupEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_AUTO_BACKUP_ENABLED, enabled).apply()
        com.example.performance.MaintenanceScheduler.updateAutoBackup(context)
    }

    // Auto backup location (phone storage path)
    fun getAutoBackupLocation(context: Context): String {
        val downloadFolder = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val defaultPath = "${downloadFolder.absolutePath}/WavTapeBackup"
        val selected = getPrefs(context).getString(KEY_AUTO_BACKUP_LOCATION, defaultPath) ?: defaultPath
        // The old automatic public folder required no SAF grant. Treat it as the
        // renamed default, while keeping explicitly chosen folders/URIs intact.
        val legacyDefault = File(downloadFolder, "XtremeBackup").absolutePath
        return if (selected == legacyDefault) defaultPath else selected
    }

    fun setAutoBackupLocation(context: Context, location: String) {
        getPrefs(context).edit().putString(KEY_AUTO_BACKUP_LOCATION, location.trim()).apply()
    }

    fun getLastBackupInfo(context: Context): BackupInfo? {
        val lastTime = getPrefs(context).getLong(KEY_LAST_BACKUP_TIME, 0L)
        val filePath = getPrefs(context).getString(KEY_LAST_BACKUP_FILE, null) ?: return null
        if (lastTime == 0L) return null

        val file = File(filePath)
        val uri = getPrefs(context).getString(KEY_LAST_BACKUP_URI, null)
        if (uri == null && !file.isFile) return null
        val bytes = if (uri != null) getPrefs(context).getLong(KEY_LAST_BACKUP_SIZE, 0L) else file.length()
        return BackupInfo(lastTime,
            SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(lastTime)),
            filePath, getPrefs(context).getString(KEY_LAST_BACKUP_NAME, null)
                ?: if (uri != null) Uri.parse(uri).lastPathSegment?.substringAfterLast('/').orEmpty() else file.name,
            OtherSettingsPreferences.formatBytes(bytes),
            getPrefs(context).getInt(KEY_LAST_BACKUP_TRACKS_COUNT, 0),
            getPrefs(context).getInt(KEY_LAST_BACKUP_PLAYLISTS_COUNT, 0), uri)
    }

    /** Return only a destination whose stream was successfully written and closed. */
    internal fun writeBackupDocument(context: Context, uri: Uri, bytes: ByteArray) {
        val resolver = context.contentResolver
        try {
            val output = try {
                resolver.openOutputStream(uri, "wt")
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: UnsupportedOperationException) {
                null
            } ?: resolver.openOutputStream(uri, "w")
                ?: throw IOException("Backup destination could not be opened")
            output.use { it.write(bytes); it.flush() }
            resolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                if (descriptor.length >= 0L) check(descriptor.length == bytes.size.toLong()) { "Incomplete backup write" }
            }
        } catch (error: Exception) {
            runCatching { if (DocumentsContract.isDocumentUri(context, uri)) DocumentsContract.deleteDocument(resolver, uri)
                else resolver.delete(uri, null, null) }
            throw error
        }
    }

    private fun writeBackupFile(file: File, bytes: ByteArray): String {
        file.parentFile?.let { parent ->
            check(parent.isDirectory || parent.mkdirs()) { "Backup folder could not be created" }
        }
        val storage = AtomicFile(file)
        val output = storage.startWrite()
        try { output.write(bytes); storage.finishWrite(output) }
        catch (error: Exception) { storage.failWrite(output); throw error }
        check(file.isFile && file.length() == bytes.size.toLong()) { "Backup file was not saved completely" }
        return file.absolutePath
    }

    private fun saveBackupContent(context: Context, name: String, bytes: ByteArray): Pair<String, String?> {
        val destination = getAutoBackupLocation(context)
        if (destination.startsWith("content://")) {
            val tree = Uri.parse(destination)
            val uri = try {
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                DocumentsContract.createDocument(context.contentResolver, parent, "application/json", name)
                    ?: throw IOException("The selected backup folder is unavailable")
            } catch (error: SecurityException) {
                throw IOException("Backup folder permission expired. Please choose the backup folder again.", error)
            }
            writeBackupDocument(context, uri, bytes)
            return uri.toString() to uri.toString()
        }
        val defaultPath = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "WavTapeBackup").absolutePath
        if (destination != defaultPath) {
            val directory = File(destination).canonicalFile
            val allowed = listOf(context.filesDir, context.getExternalFilesDir(null)).filterNotNull()
                .any { directory.path == it.canonicalPath || directory.path.startsWith(it.canonicalPath + File.separator) }
            require(allowed || Build.VERSION.SDK_INT < 29) { "Choose the backup folder again to grant Android storage access" }
            return writeBackupFile(File(directory, name), bytes) to null
        }
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/WavTapeBackup")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Android could not create the backup")
            writeBackupDocument(context, uri, bytes)
            try {
                check(context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) > 0)
            } catch (error: Exception) { runCatching { context.contentResolver.delete(uri, null, null) }; throw error }
            return uri.toString() to uri.toString()
        }
        return writeBackupFile(File(defaultPath, name), bytes) to null
    }

    private fun getPhoneStorageBackupDirectories(context: Context): List<File> {
        val dirs = mutableListOf<File>()
        try {
            val pubDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dirs.add(File(pubDownloads, "WavTapeBackup"))
            dirs.add(File(pubDownloads, "XtremeBackup"))
        } catch (e: Exception) {}

        try {
            val extDir = Environment.getExternalStorageDirectory()
            dirs.add(File(extDir, "Download/WavTapeBackup"))
            dirs.add(File(extDir, "download/WavTapeBackup"))
            dirs.add(File(extDir, "Download/XtremeBackup"))
            dirs.add(File(extDir, "download/XtremeBackup"))
        } catch (e: Exception) {}

        val customPath = getAutoBackupLocation(context)
        if (customPath.isNotBlank()) {
            dirs.add(File(customPath))
        }

        try {
            dirs.add(File(context.getExternalFilesDir(null), "backups"))
        } catch (e: Exception) {}

        return dirs.distinctBy { it.absolutePath }
    }

    private fun isSupportedBackupApp(name: String): Boolean =
        name.equals("WavTape", true) || name.equals("Xtreme Player", true)

    /** Read the same bounded preview for physical files, MediaStore and selected folders.
     * Full row/schema validation still belongs to restore, before any mutation. */
    private fun backupCounts(open: () -> java.io.InputStream?): Pair<Int, Int>? = try {
        val root = open()?.let { JSONObject(readBackupText(it)) }
        if (root == null || root.has("app") && !isSupportedBackupApp(root.optString("app"))) null
        else {
            val arrays = listOf("playlists", "libraryTracks", "tracks", "favoriteTracks", "listeningStats")
            val hasData = arrays.any { root.optJSONArray(it) != null } || root.optJSONObject("userProfile") != null
            if (!hasData || arrays.any { root.has(it) && root.optJSONArray(it) == null }) null
            else {
                val tracks = root.optJSONArray("libraryTracks") ?: root.optJSONArray("tracks") ?: root.optJSONArray("favoriteTracks")
                (tracks?.length() ?: 0) to (root.optJSONArray("playlists")?.length() ?: 0)
            }
        }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }

    /** Lists readable backup documents, excluding theme exports and unrelated JSON. */
    fun getAvailableBackups(context: Context): List<BackupInfo> {
        val candidateFiles = mutableListOf<File>()
        for (dir in getPhoneStorageBackupDirectories(context)) {
            if (dir.exists() && dir.isDirectory) {
                val found = dir.listFiles { f -> f.extension.equals("json", ignoreCase = true) }
                if (found != null) {
                    candidateFiles.addAll(found)
                }
            }
        }

        // Also check if public download directory root has any Xtreme backups
        try {
            val downloadDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (downloadDir.exists()) {
                val dlFiles = downloadDir.listFiles { f ->
                    f.extension.equals("json", ignoreCase = true) && (f.name.startsWith("WavTape", ignoreCase = true) || f.name.startsWith("Xtreme", ignoreCase = true))
                }
                if (dlFiles != null) candidateFiles.addAll(dlFiles)
            }
        } catch (e: Exception) {}

        val resultList = mutableListOf<BackupInfo>()

        // 1. Process physical files
        for (file in candidateFiles.distinctBy { it.absolutePath }) {
            val (tCount, pCount) = backupCounts { file.inputStream() } ?: continue

            val dateStr = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(file.lastModified()))
            resultList.add(
                BackupInfo(
                    timestamp = file.lastModified(),
                    formattedDate = dateStr,
                    filePath = file.absolutePath,
                    fileName = file.name,
                    sizeFormatted = OtherSettingsPreferences.formatBytes(file.length()),
                    tracksCount = tCount,
                    playlistsCount = pCount
                )
            )
        }

        // 2. Query MediaStore on Android Q+ to discover files written to public Downloads
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val projection = arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED
                )
                val selection = "(${MediaStore.MediaColumns.DISPLAY_NAME} LIKE 'WavTape_Backup%.json' OR " +
                    "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE 'XtremePlayer_Backup%.json')"
                val cursor = context.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    null,
                    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
                )
                cursor?.use { c ->
                    val idCol = c.getColumnIndex(MediaStore.MediaColumns._ID)
                    val nameCol = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeCol = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    val dateCol = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                    while (c.moveToNext()) {
                        val name = (if (nameCol != -1) c.getString(nameCol) else null) ?: continue
                        val id = if (idCol != -1) c.getLong(idCol) else continue
                        val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
                        val size = if (sizeCol != -1) c.getLong(sizeCol) else 0L
                        val dateModified = if (dateCol != -1) c.getLong(dateCol) * 1000L else System.currentTimeMillis()

                        if (resultList.none { it.fileName.equals(name, ignoreCase = true) }) {
                            val (tCount, pCount) = backupCounts { context.contentResolver.openInputStream(uri) } ?: continue

                            val dateStr = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(dateModified))
                            resultList.add(
                                BackupInfo(
                                    timestamp = dateModified,
                                    formattedDate = dateStr,
                                    filePath = uri.toString(),
                                    fileName = name,
                                    sizeFormatted = OtherSettingsPreferences.formatBytes(size),
                                    tracksCount = tCount,
                                    playlistsCount = pCount,
                                    contentUri = uri.toString()
                                )
                            )
                        }
                    }
                }
            } catch (e: Exception) {}
        }

        val location = getAutoBackupLocation(context)
        if (location.startsWith("content://")) {
            try {
                val tree = Uri.parse(location)
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                context.contentResolver.query(children, columns, null, null, null)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(1).orEmpty()
                        if (!name.endsWith(".json", true)) continue
                        if (resultList.any { it.fileName.equals(name, ignoreCase = true) }) continue
                        val document = DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0))
                        val (tracks, playlists) = backupCounts { context.contentResolver.openInputStream(document) } ?: continue
                        val uri = document.toString()
                        val modified = cursor.getLong(3)
                        resultList.add(BackupInfo(modified, SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(modified)),
                            uri, name, OtherSettingsPreferences.formatBytes(cursor.getLong(2)), tracks, playlists, uri))
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { android.util.Log.w("BackupRestoreManager", "Backup folder is unavailable", error) }
        }
        return resultList.distinctBy { it.contentUri ?: it.filePath }.sortedByDescending { it.timestamp }
    }

    /**
     * Creates a complete backup of playlists, all library tracks, and user profile
     * writing directly to /download/XtremeBackup in phone storage via MediaStore and File APIs.
     */
    suspend fun createBackup(
        context: Context,
        musicDatabase: MusicDatabase
    ): Result<BackupInfo> = withContext(Dispatchers.IO) {
        val work = com.example.performance.BackgroundWorkCoordinator.busy()
        try {
            (context.applicationContext as? com.example.XtremeMusicApp)?.settingsRepository?.awaitPendingWrites()
            val dao = musicDatabase.musicDao()
            var listeningTotals = emptyList<ListeningTotal>()
            var listeningMigrations = emptyList<ListeningIdentityMigration>()
            var listeningHistory: ListeningHistoryBackup? = null
            var smartRules = emptyMap<Long, String>()
            val (playlists, allTracks, crossRefs) = com.example.data.repository.ListeningStatsRepository.withPreparedDatabase(context, musicDatabase) { origin ->
                musicDatabase.withTransaction {
                    dao.removeOrphanPlaylistTrackRefs()
                    smartRules = musicDatabase.smartPlaylistDao().rules().associate { it.playlistId to it.rules }
                    listeningTotals = musicDatabase.listeningStatsDao().all()
                    listeningMigrations = musicDatabase.listeningStatsDao().identityMigrations()
                    val events = musicDatabase.listeningEventDao().allForBackup()
                    val eventIds = events.mapTo(hashSetOf()) { it.id }
                    listeningHistory = ListeningHistoryBackup(origin, events,
                        musicDatabase.listeningStatsDao().allCheckpoints().filter { it.eventId in eventIds })
                    Triple(dao.getAllPlaylistsSync(), dao.getAllTracksSync(), dao.getAllPlaylistCrossRefsSync())
                }
            }
            val userProfile = UserProfilePreferences.getUserProfile(context)
            val avatarImage = AvatarImageStore.backupImage(context, userProfile.avatarUri)
            val settings = BackupSettings.capture(context)
            require(allTracks.size <= MAX_BACKUP_ITEMS && playlists.size <= MAX_BACKUP_ITEMS && crossRefs.size <= MAX_BACKUP_ITEMS) {
                "Backup is too large to restore safely"
            }
            val (jsonContent, tracksCount) = withContext(AppDispatchers.CpuBounded) {
            val history = requireNotNull(listeningHistory)
            require(history.events.size <= MAX_BACKUP_ITEMS) { "Listening history is too large to restore safely" }
            val addonTrackIds = addonBackupTrackIds(allTracks.asSequence(), history)
            val favoriteTracks = allTracks.filter { it.isLiked }

            val rootJson = JSONObject()
            rootJson.put("app", "WavTape")
            rootJson.put("version", com.example.BuildConfig.VERSION_NAME)
            rootJson.put("schemaVersion", BACKUP_SCHEMA)
            rootJson.put("settings", BackupSettings.encode(settings))
            rootJson.put("listeningStats", ListeningStatsBackup.encode(portableListeningTotals(listeningTotals, addonTrackIds)))
            rootJson.put("listeningIdentityMigrations", ListeningStatsBackup.encodeMigrations(listeningMigrations))
            rootJson.put("listeningHistory", portableListeningHistory(history).encode())
            rootJson.put("createdAt", System.currentTimeMillis())

            // User Profile
            val profileJson = JSONObject()
            profileJson.put("name", userProfile.name)
            profileJson.put("country", userProfile.country)
            profileJson.put("countryCode", userProfile.countryCode)
            profileJson.put("flag", userProfile.flag)
            profileJson.put("appLanguage", userProfile.appLanguage)
            profileJson.put("avatarId", userProfile.avatarId)
            profileJson.put("avatarUri", if (avatarImage != null) "" else userProfile.avatarUri)
            avatarImage?.let { profileJson.put("avatarImage", AvatarImageStore.encodeBackup(it)) }
            profileJson.put("isOnboardingCompleted", userProfile.isOnboardingCompleted)
            val langsArray = JSONArray()
            userProfile.languages.forEach { langsArray.put(it) }
            profileJson.put("languages", langsArray)
            rootJson.put("userProfile", profileJson)

            // Playlists
            val playlistsArray = JSONArray()
            for (p in playlists) {
                val pObj = JSONObject()
                pObj.put("playlistId", p.playlistId)
                pObj.put("title", p.title)
                pObj.put("description", p.description)
                pObj.put("coverUrl", portableArtwork(p.coverUrl))
                pObj.put("createdAt", p.createdAt)
                smartRules[p.playlistId]?.let { rules -> pObj.put("smartRules", rules) }
                playlistsArray.put(pObj)
            }
            rootJson.put("playlists", playlistsArray)

            // Library Tracks (All tracks, with favorite flags preserved)
            val tracksToSave = if (allTracks.isNotEmpty()) allTracks else favoriteTracks
            val tracksArray = JSONArray()
            val favoriteArray = JSONArray()
            for (row in tracksToSave) {
                val t = portableTrack(row, addonTrackIds)
                val tObj = JSONObject()
                tObj.put("id", t.id)
                tObj.put("title", t.title)
                tObj.put("artist", t.artist)
                tObj.put("album", t.album)
                tObj.put("durationMs", t.durationMs)
                tObj.put("coverUrl", t.coverUrl)
                tObj.put("audioUrl", t.audioUrl)
                tObj.put("bitrateKbps", t.bitrateKbps)
                tObj.put("qualityBadge", t.qualityBadge)
                tObj.put("genre", t.genre)
                tObj.put("isLiked", t.isLiked)
                tObj.put("isCached", t.isCached)
                tObj.put("singers", t.singers)
                tObj.put("primaryArtists", t.primaryArtists)
                tObj.put("writer", t.writer)
                tObj.put("language", t.language)
                tObj.put("year", t.year)
                tObj.put("source", t.source)
                tObj.put("addedAt", t.addedAt)
                tObj.put("lastPlayedAt", t.lastPlayedAt)
                tObj.put("isrc", t.isrc)
                tracksArray.put(tObj)
                if (t.isLiked) favoriteArray.put(tObj)
            }
            rootJson.put("libraryTracks", tracksArray)
            rootJson.put("favoriteTracks", favoriteArray)

            // Playlist Cross Refs
            val refsArray = JSONArray()
            for (ref in crossRefs) {
                val rObj = JSONObject()
                rObj.put("playlistId", ref.playlistId)
                rObj.put("trackId", ref.trackId)
                rObj.put("orderIndex", ref.orderIndex)
                rObj.put("entryId", ref.entryId)
                refsArray.put(rObj)
            }
            rootJson.put("playlistTrackRefs", refsArray)

            val encoded = rootJson.toString()
            require(encoded.length <= MAX_BACKUP_CHARS) { "Backup exceeds the supported restore size" }
            encoded to tracksToSave.size
            }
            val timestamp = System.currentTimeMillis()
            val timeFormatted = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timestamp))
            val backupFileName = "WavTape_Backup_$timeFormatted.json"

            val bytes = jsonContent.toByteArray(Charsets.UTF_8)
            val (filePath, contentUriString) = saveBackupContent(context, backupFileName, bytes)

            // Update preferences
            getPrefs(context).edit()
                .putLong(KEY_LAST_BACKUP_TIME, timestamp)
                .putString(KEY_LAST_BACKUP_FILE, filePath)
                .putString(KEY_LAST_BACKUP_URI, contentUriString)
                .putString(KEY_LAST_BACKUP_NAME, backupFileName)
                .putLong(KEY_LAST_BACKUP_SIZE, bytes.size.toLong())
                .putInt(KEY_LAST_BACKUP_TRACKS_COUNT, tracksCount)
                .putInt(KEY_LAST_BACKUP_PLAYLISTS_COUNT, playlists.size)
                .apply()

            val info = BackupInfo(
                timestamp = timestamp,
                formattedDate = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(timestamp)),
                filePath = filePath,
                fileName = backupFileName,
                sizeFormatted = OtherSettingsPreferences.formatBytes(bytes.size.toLong()),
                tracksCount = tracksCount,
                playlistsCount = playlists.size,
                contentUri = contentUriString
            )
            Result.success(info)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            Result.failure(e)
        } finally { work.close() }
    }

    enum class RestoreMode {
        MERGE,
        REPLACE
    }

    private const val MAX_BACKUP_CHARS = 32 * 1024 * 1024
    private const val MAX_BACKUP_ITEMS = 100_000
    private val restoreMutex = kotlinx.coroutines.sync.Mutex()

    private data class ParsedBackup(
        val playlists: List<PlaylistEntity>,
        val tracks: List<TrackEntity>,
        val refs: List<PlaylistTrackCrossRef>,
        val profile: JSONObject?,
        val hasPlaylists: Boolean,
        val ignoredOrphanRefs: Int = 0,
        val listeningStats: List<ListeningTotal> = emptyList(),
        val listeningMigrations: List<ListeningIdentityMigration> = emptyList(),
        val settings: Map<String, Map<String, Any>> = emptyMap(),
        val listeningHistory: ListeningHistoryBackup? = null,
        val hasListeningStats: Boolean = false,
        val avatarImage: ByteArray? = null,
        val replaceMissingSettings: Boolean = false,
        val smartRules: Map<Long, String> = emptyMap()
    )

    private fun normalizeText(text: String): String =
        java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim()

    private fun reliableIsrc(value: String): String? = value.uppercase(Locale.ROOT)
        .replace(Regex("[\\s-]"), "").takeIf { it.matches(Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")) }

    private const val BACKUP_ADDON_LABEL = "Streaming Addon: Custom server"

    private fun isAddonBackupTrack(id: String, source: String): Boolean =
        id.startsWith("addon_") || source.startsWith("Streaming Addon", ignoreCase = true)

    private fun addonBackupTrackIds(tracks: Sequence<TrackEntity>, history: ListeningHistoryBackup?): Set<String> =
        buildSet {
            tracks.forEach { track ->
                if (isAddonBackupTrack(track.id, track.source) || StreamingAddons.registeredSourceId(track.audioUrl) != null)
                    add(track.id)
            }
            history?.events?.forEach { event ->
                if (isAddonBackupTrack(event.trackId, event.source)) add(event.trackId)
            }
        }

    private val credentialQueryNames = setOf("access_token", "accesstoken", "access_key", "accesskey", "token", "auth", "authorization",
        "api_key", "apikey", "signature", "sig", "policy", "key-pair-id")

    private fun hasUrlCredentials(url: okhttp3.HttpUrl): Boolean =
        url.username.isNotEmpty() || url.password.isNotEmpty() || url.queryParameterNames.any { name ->
            val key = name.lowercase(Locale.ROOT)
            key in credentialQueryNames || key.startsWith("x-amz-") || key.startsWith("x-goog-")
        }

    private fun portableArtwork(value: String): String =
        if (isPrivateLocalUri(value) || value.toHttpUrlOrNull()?.let(::hasUrlCredentials) == true) "" else value

    private fun isPrivateLocalUri(value: String): Boolean =
        value.startsWith('/') || android.net.Uri.parse(value).scheme?.lowercase() in
            setOf("file", "content", "xtreme-offline")

    private fun portableAudio(track: TrackEntity): String {
        val value = track.audioUrl
        if (isPrivateLocalUri(value) || value.startsWith("data:application/dash+xml", ignoreCase = true) || YouTubeAudioStreamService.isMediaUrl(value))
            return ""
        val url = value.toHttpUrlOrNull() ?: return value
        if (hasUrlCredentials(url)) return ""
        // Older rows could retain a private relay URL when the persisted source
        // was normalized to Extended Stream solely because its catalog ID was YouTube.
        if (track.id.startsWith("yt_") && !YouTubeAudioStreamService.isYouTubeAudio(track.id, value) &&
            url.host != "saavncdn.com" && !url.host.endsWith(".saavncdn.com") &&
            url.host != "archive.org" && !url.host.endsWith(".archive.org")) return ""
        return value
    }

    private fun portableTrack(track: TrackEntity, addonIds: Set<String>): TrackEntity =
        if (track.id in addonIds) track.copy(coverUrl = "", audioUrl = "", source = BACKUP_ADDON_LABEL)
        else track.copy(coverUrl = portableArtwork(track.coverUrl), audioUrl = portableAudio(track))

    private fun portableListeningTotals(rows: List<ListeningTotal>, addonIds: Set<String>): List<ListeningTotal> =
        rows.map { row ->
            val cover = if (row.trackId in addonIds || row.trackId.startsWith("addon_")) "" else portableArtwork(row.coverUrl)
            if (cover == row.coverUrl) row else row.copy(coverUrl = cover)
        }

    private fun portableListeningHistory(history: ListeningHistoryBackup): ListeningHistoryBackup =
        history.copy(events = history.events.map { event ->
            if (isAddonBackupTrack(event.trackId, event.source)) event.copy(source = BACKUP_ADDON_LABEL) else event
        })

    private fun versionKey(track: TrackEntity): String = Regex(
        "\\b(live|remix|remastered|remaster|acoustic|instrumental|karaoke|cover|sped|slowed|reverb|edit|extended|demo)\\b"
    ).findAll(normalizeText("${track.title} ${track.album}")).map { it.value }.distinct().sorted().joinToString("|")

    private fun providerKey(track: TrackEntity): String = when {
        track.id.startsWith("yt_") -> "youtube"
        track.source.equals("YouTube Music", true) || track.source.equals("Extended Stream", true) -> "youtube"
        track.source.equals("JioSaavn", true) || track.source.equals("HD Stream", true) -> "saavn"
        else -> normalizeText(track.source)
    }

    private fun hasUsableTitleAndArtist(track: TrackEntity): Boolean =
        normalizeText(track.title).let { it.isNotEmpty() && it != "unknown" && it != "unknown track" && it != "unknown title" && it != "untitled" } &&
            normalizeText(track.artist).let { it.isNotEmpty() && it != "unknown" && it != "unknown artist" && it != "various artists" }

    private fun sameRecording(first: TrackEntity, second: TrackEntity): Boolean {
        if (com.example.data.model.isLocalRecording(first.id) || com.example.data.model.isLocalRecording(second.id) ||
            first.source.equals("LOCAL", true) || second.source.equals("LOCAL", true)) return first.id == second.id
        if (versionKey(first) != versionKey(second)) return false
        val firstIsrc = reliableIsrc(first.isrc)
        val secondIsrc = reliableIsrc(second.isrc)
        if (firstIsrc != null && secondIsrc != null) return firstIsrc == secondIsrc &&
            (first.durationMs <= 0 || second.durationMs <= 0 ||
                kotlin.math.abs(first.durationMs - second.durationMs) <= maxOf(5000L, first.durationMs / 10))
        // Without a real recording identifier, unknown metadata or unknown duration is not proof.
        return hasUsableTitleAndArtist(first) && hasUsableTitleAndArtist(second) &&
            normalizeText(first.title) == normalizeText(second.title) &&
            normalizeText(first.artist) == normalizeText(second.artist) &&
            first.durationMs > 0 && second.durationMs > 0 &&
            kotlin.math.abs(first.durationMs - second.durationMs) <= maxOf(2000L, first.durationMs / 50)
    }

    private fun conflictingTrackId(first: TrackEntity, second: TrackEntity): Boolean {
        if (first.id == second.id && com.example.data.model.isLocalRecording(first.id)) return false
        val firstIsrc = reliableIsrc(first.isrc)
        val secondIsrc = reliableIsrc(second.isrc)
        if (firstIsrc != null && secondIsrc != null) return firstIsrc != secondIsrc ||
            versionKey(first) != versionKey(second)
        if (providerKey(first).isNotEmpty() && providerKey(second).isNotEmpty() &&
            providerKey(first) != providerKey(second)) return true
        return hasUsableTitleAndArtist(first) && hasUsableTitleAndArtist(second) &&
            ((normalizeText(first.title) != normalizeText(second.title) &&
                normalizeText(first.artist) != normalizeText(second.artist)) ||
                versionKey(first) != versionKey(second))
    }

    private fun stringField(obj: JSONObject, key: String, default: String = "", required: Boolean = false): String {
        if (!obj.has(key)) {
            require(!required) { "Missing required field: $key" }
            return default
        }
        val value = obj.get(key)
        require(value is String) { "Invalid text field: $key" }
        require(!required || value.isNotBlank()) { "Empty required field: $key" }
        return value
    }

    private fun longField(obj: JSONObject, key: String, default: Long = 0L, required: Boolean = false): Long {
        if (!obj.has(key)) {
            require(!required) { "Missing required field: $key" }
            return default
        }
        val value = obj.get(key)
        val number = if (value is Number) value.toString().toLongOrNull() else null
        require(number != null && number >= 0L) { "Invalid non-negative integer field: $key" }
        return number
    }

    private fun booleanField(obj: JSONObject, key: String, default: Boolean = false): Boolean {
        if (!obj.has(key)) return default
        val value = obj.get(key)
        require(value is Boolean) { "Invalid boolean field: $key" }
        return value
    }

    private fun arrayField(root: JSONObject, key: String): JSONArray {
        val array = root.get(key)
        require(array is JSONArray && array.length() <= MAX_BACKUP_ITEMS) { "Invalid or oversized $key section" }
        return array
    }

    private fun parseBackup(text: String): ParsedBackup {
        require(text.isNotBlank()) { "Backup file not found or empty" }
        require(text.length <= MAX_BACKUP_CHARS) { "Backup file is too large" }
        val root = JSONObject(text)
        if (root.has("app")) require(isSupportedBackupApp(stringField(root, "app"))) { "Not a WavTape backup" }
        val schema = longField(root, "schemaVersion", 1L)
        require(schema in 1L..BACKUP_SCHEMA.toLong()) { "Unsupported backup schema version: $schema" }
        require(listOf("playlists", "libraryTracks", "tracks", "favoriteTracks", "userProfile", "listeningStats").any(root::has)) {
            "No backup data found"
        }
        val smartRules = mutableMapOf<Long, String>()
        val playlists = if (root.has("playlists")) arrayField(root, "playlists").let { array ->
            (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                val id = longField(item, "playlistId", required = true)
                require(id > 0) { "Invalid playlist ID" }
                if (item.has("smartRules")) {
                    requireNotNull(SmartRules.decode(stringField(item, "smartRules"))) { "Invalid smart playlist rules" }
                        .let { smartRules[id] = it.encode() }
                }
                PlaylistEntity(id, stringField(item, "title", "Restored Playlist"),
                    stringField(item, "description"), portableArtwork(stringField(item, "coverUrl")),
                    longField(item, "createdAt", System.currentTimeMillis()))
            }
        } else emptyList()
        require(playlists.map { it.playlistId }.distinct().size == playlists.size) { "Duplicate playlist IDs in backup" }
        val trackKeys = listOf("libraryTracks", "tracks", "favoriteTracks").filter(root::has)
        // Validate even compatibility sections that are not selected as the source of truth.
        val parsedTracks = trackKeys.associateWith { key ->
            val array = arrayField(root, key)
            (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                val bitrate = longField(item, "bitrateKbps", 320L)
                require(bitrate <= Int.MAX_VALUE) { "Invalid track bitrate" }
                val id = stringField(item, "id", required = true).trim()
                val source = stringField(item, "source")
                TrackEntity(
                    id = id,
                    title = stringField(item, "title", "Unknown Track"),
                    artist = stringField(item, "artist", "Unknown Artist"),
                    album = stringField(item, "album"),
                    durationMs = longField(item, "durationMs"),
                    coverUrl = portableArtwork(stringField(item, "coverUrl")),
                    audioUrl = stringField(item, "audioUrl"),
                    bitrateKbps = bitrate.toInt(),
                    qualityBadge = stringField(item, "qualityBadge", "HD • 320 kbps"),
                    genre = stringField(item, "genre", "Unknown"),
                    isLiked = booleanField(item, "isLiked", key == "favoriteTracks"),
                    // This flag represents cached catalog metadata; existing local values remain untouched.
                    isCached = booleanField(item, "isCached"),
                    singers = stringField(item, "singers"), writer = stringField(item, "writer"),
                    language = stringField(item, "language"), year = stringField(item, "year"),
                    source = source,
                    addedAt = longField(item, "addedAt", System.currentTimeMillis()),
                    lastPlayedAt = longField(item, "lastPlayedAt"), isrc = stringField(item, "isrc"),
                    primaryArtists = stringField(item, "primaryArtists", "[]")
                )
            }.also { list ->
                require(list.map { it.id }.distinct().size == list.size) { "Duplicate track IDs in backup" }
            }
        }
        val tracks = trackKeys.firstOrNull()?.let { parsedTracks.getValue(it) } ?: emptyList()
        val refs = if (root.has("playlistTrackRefs")) arrayField(root, "playlistTrackRefs").let { array ->
            val nextOrders = mutableMapOf<Long, Int>()
            (0 until array.length()).map { index ->
                val item = array.getJSONObject(index)
                val playlistId = longField(item, "playlistId", required = true)
                val order = longField(item, "orderIndex", nextOrders.getOrDefault(playlistId, 0).toLong())
                require(playlistId > 0 && order < Int.MAX_VALUE) { "Invalid playlist track reference" }
                nextOrders[playlistId] = order.toInt() + 1
                PlaylistTrackCrossRef(playlistId, stringField(item, "trackId", required = true).trim(), order.toInt())
            }
        } else emptyList()
        val playlistIds = playlists.map { it.playlistId }.toSet()
        val trackIds = tracks.map { it.id }.toSet()
        // Backup references cannot silently target unrelated local entities with matching IDs.
        // Older app-generated backups could contain links left by deleted playlists.
        // Ignore only absent-parent links; never bind them to local IDs or discard a
        // broken reference belonging to a playlist that is actually being restored.
        val validParentRefs = refs.filter { it.playlistId in playlistIds }
        require(refs.isEmpty() || root.has("playlists")) { "Backup relationships require a playlists section" }
        require(validParentRefs.size == refs.size ||
            (isSupportedBackupApp(root.optString("app")) && root.has("version"))) {
            "Backup contains references to missing playlists"
        }
        require(validParentRefs.all { it.trackId in trackIds }) {
            "Backup contains invalid playlist relationships"
        }
        val profile = if (root.has("userProfile")) root.get("userProfile").also {
            require(it is JSONObject) { "Invalid user profile section" }
        } as JSONObject else null
        profile?.let { value ->
            listOf("name", "country", "countryCode", "flag", "appLanguage", "avatarId", "avatarUri").forEach { stringField(value, it) }
            booleanField(value, "isOnboardingCompleted")
            if (value.has("languages")) arrayField(value, "languages").let { languages ->
                require(languages.length() <= 100) { "Too many profile languages" }
                for (i in 0 until languages.length()) require(languages.get(i) is String && languages.getString(i).isNotBlank()) {
                    "Invalid profile language"
                }
            }
            require(listOf("name", "country", "countryCode", "flag", "appLanguage", "languages", "isOnboardingCompleted").any(value::has)) {
                "Empty user profile section"
            }
        }
        require(playlists.isNotEmpty() || tracks.isNotEmpty() || profile != null || root.has("listeningStats")) { "Backup file is empty" }
        val history = if (root.has("listeningHistory")) {
            require(root.has("listeningStats")) { "Listening history requires its committed aggregates" }
            ListeningHistoryBackup.decode(root.getJSONObject("listeningHistory"))
        } else null
        val avatarImage = profile?.takeIf { it.has("avatarImage") }?.let { AvatarImageStore.decodeBackup(it.get("avatarImage")) }
        val addonIds = addonBackupTrackIds(parsedTracks.values.asSequence().flatten(), history)
        val totals = if (root.has("listeningStats")) ListeningStatsBackup.decode(root.getJSONArray("listeningStats")) else emptyList()
        return ParsedBackup(playlists, tracks.map { portableTrack(it, addonIds) }, validParentRefs, profile, root.has("playlists"),
            refs.size - validParentRefs.size, portableListeningTotals(totals, addonIds),
            if (root.has("listeningIdentityMigrations")) ListeningStatsBackup.decodeMigrations(root.getJSONArray("listeningIdentityMigrations")) else emptyList(),
            if (root.has("settings")) BackupSettings.decode(root.getJSONObject("settings")) else emptyMap(), history?.let(::portableListeningHistory), root.has("listeningStats"), avatarImage,
            replaceMissingSettings = schema >= 8, smartRules = smartRules)
    }

    private fun restoredProfile(json: JSONObject, previous: UserProfile): UserProfile = previous.copy(
        name = stringField(json, "name", previous.name),
        country = stringField(json, "country", previous.country),
        countryCode = stringField(json, "countryCode", previous.countryCode),
        flag = stringField(json, "flag", com.example.data.model.CountryData.allCountries.firstOrNull {
            it.code.equals(stringField(json, "countryCode", previous.countryCode), ignoreCase = true)
        }?.flag ?: previous.flag),
        languages = if (json.has("languages")) arrayField(json, "languages").let { array ->
            (0 until array.length()).map { array.getString(it) }.ifEmpty { previous.languages }
        } else previous.languages,
        appLanguage = stringField(json, "appLanguage", previous.appLanguage),
        avatarId = stringField(json, "avatarId", previous.avatarId),
        avatarUri = stringField(json, "avatarUri", previous.avatarUri),
        isOnboardingCompleted = booleanField(json, "isOnboardingCompleted", previous.isOnboardingCompleted)
    )

    private fun hasOnboardingDetails(profile: JSONObject?): Boolean = profile != null &&
        listOf("name", "country", "countryCode").all { profile.optString(it).isNotBlank() } &&
        profile.optJSONArray("languages")?.let { it.length() > 0 } == true

    private fun readBackupText(input: java.io.InputStream): String = input.bufferedReader().use { reader ->
        val result = StringBuilder()
        val buffer = CharArray(8192)
        while (true) {
            val count = reader.read(buffer)
            if (count < 0) break
            require(result.length + count <= MAX_BACKUP_CHARS) { "Backup file is too large" }
            result.append(buffer, 0, count)
        }
        result.toString()
    }

    /** Restores a user-selected backup; merge is always the safe default. */
    suspend fun restoreFromUri(
        context: Context,
        musicDatabase: MusicDatabase,
        uri: Uri,
        mode: RestoreMode = RestoreMode.MERGE,
        confirmReplace: Boolean = false,
        finishOnboarding: Boolean = false
    ): RestoreSummary = restoreBackup(context, musicDatabase, uriString = uri.toString(),
        mode = mode, confirmReplace = confirmReplace, finishOnboarding = finishOnboarding)

    /** Parse and validate the complete backup before changing any persisted user record. */
    suspend fun restoreBackup(
        context: Context,
        musicDatabase: MusicDatabase,
        backupFile: File? = null,
        uriString: String? = null,
        rawJson: String? = null,
        mode: RestoreMode = RestoreMode.MERGE,
        confirmReplace: Boolean = false,
        finishOnboarding: Boolean = false
    ): RestoreSummary = withContext(Dispatchers.IO) {
      com.example.performance.BackgroundWorkCoordinator.work {
        restoreMutex.withLock {
            var previousProfile: UserProfile? = null
            var profileWriteAttempted = false
            var previousSettings = emptyMap<String, Map<String, Any>>()
            var settingsWriteAttempted = false
            var databaseCommitted = false
            var stagedAvatarUri: String? = null
            var restoredEventCount = 0
            var verifiedListeningRows = 0
            try {
                require(mode != RestoreMode.REPLACE || confirmReplace) {
                    "Explicit confirmation required before replacing existing playlists."
                }
                val text = rawJson ?: uriString?.takeIf { it.startsWith("content://") }?.let {
                    context.contentResolver.openInputStream(Uri.parse(it))?.let(::readBackupText)
                } ?: backupFile?.takeIf { it.isFile }?.inputStream()?.let(::readBackupText)
                    ?: throw IllegalArgumentException("Backup file not found or empty")
                val backup = withContext(AppDispatchers.CpuBounded) { parseBackup(text) }
                val beforeProfile = UserProfilePreferences.getUserProfile(context)
                previousProfile = beforeProfile
                stagedAvatarUri = backup.avatarImage?.let { AvatarImageStore.writeImage(context, it) }
                val importedProfile = backup.profile?.let { restoredProfile(it, beforeProfile) }?.let { profile ->
                    stagedAvatarUri?.let { profile.copy(avatarUri = it) } ?: profile
                }
                val needsDetails = finishOnboarding && !hasOnboardingDetails(backup.profile)
                val profile = if (finishOnboarding) (importedProfile ?: beforeProfile).copy(
                    isOnboardingCompleted = !needsDetails) else importedProfile
                previousSettings = BackupSettings.read(context, backup.settings.keys)
                val dao = musicDatabase.musicDao()
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                // Once validated restoration starts, cancellation must not separate Room's commit
                // from profile publication or mistake an already committed transaction for failure.
                val restoredTrackCount = withContext(kotlinx.coroutines.NonCancellable) {
                    val restoredCount = com.example.data.repository.ListeningStatsRepository.withPreparedDatabase(context, musicDatabase) {
                      musicDatabase.withTransaction {
                        val existingPlaylists = dao.getAllPlaylistsSync()
                        val existingTracks = dao.getAllTracksSync()
                        val existingIds = existingTracks.map { it.id }.toSet()
                        val tracksById = existingTracks.associateBy { it.id }.toMutableMap()
                        val byIsrc = mutableMapOf<String, MutableList<String>>()
                        val byMetadata = mutableMapOf<Pair<String, String>, MutableList<String>>()
                        fun indexTrack(track: TrackEntity) {
                            reliableIsrc(track.isrc)?.let { byIsrc.getOrPut(it) { mutableListOf() }.add(track.id) }
                            if (hasUsableTitleAndArtist(track)) {
                                val key = normalizeText(track.title) to normalizeText(track.artist)
                                byMetadata.getOrPut(key) { mutableListOf() }.add(track.id)
                            }
                        }
                        existingTracks.forEach(::indexTrack)
                        val importedTracks = linkedMapOf<String, TrackEntity>()
                        val trackIdMap = mutableMapOf<String, String>()
                        for (track in backup.tracks) {
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            val sameId = tracksById[track.id]
                            require(sameId == null || !conflictingTrackId(sameId, track)) {
                                "Track ID ${track.id} belongs to a different recording; backup was not restored."
                            }
                            val candidates = reliableIsrc(track.isrc)?.let { byIsrc[it] }.orEmpty() +
                                byMetadata[normalizeText(track.title) to normalizeText(track.artist)].orEmpty()
                            val match = sameId ?: candidates.asSequence().distinct().mapNotNull(tracksById::get)
                                .firstOrNull { track.source != com.example.data.importer.PENDING_PLAYLIST_SOURCE &&
                                    it.source != com.example.data.importer.PENDING_PLAYLIST_SOURCE && sameRecording(it, track) }
                            if (match == null) {
                                trackIdMap[track.id] = track.id
                                tracksById[track.id] = track
                                indexTrack(track)
                                importedTracks[track.id] = track
                            } else {
                                trackIdMap[track.id] = match.id
                                if (match.id !in existingIds) {
                                    val reconciled = match.copy(isLiked = match.isLiked || track.isLiked,
                                        isCached = match.isCached || track.isCached,
                                        lastPlayedAt = maxOf(match.lastPlayedAt, track.lastPlayedAt),
                                        addedAt = minOf(match.addedAt, track.addedAt))
                                    tracksById[match.id] = reconciled
                                    importedTracks[match.id] = reconciled
                                }
                                // Existing rows remain byte-for-byte intact, including edited metadata,
                                // favorite choices, cached-file state, and actual playback history.
                            }
                        }
                        backup.listeningHistory?.events?.forEach { event ->
                            if (event.trackId !in trackIdMap) {
                                val saved = tracksById[event.trackId]
                                val total = backup.listeningStats.firstOrNull { it.trackId == event.trackId && it.kind == "song" }
                                val track = saved ?: total?.track()?.let(TrackEntity::fromMusicTrack)
                                    ?: TrackEntity(id = event.trackId, title = "Unknown Track", artist = event.artistName,
                                        album = event.album, durationMs = event.trackDurationMs, coverUrl = "", audioUrl = "",
                                        genre = event.genre, language = event.language, source = event.source)
                                trackIdMap[event.trackId] = track.id
                                if (saved == null) { importedTracks[track.id] = track; tracksById[track.id] = track }
                            }
                        }
                        // Legacy playlist deletion could leave junction rows; never attach a new
                        // imported playlist to those unrelated relationships by reusing their ID.
                        val localPlaylistIds = (existingPlaylists.map { it.playlistId } +
                            dao.getAllPlaylistCrossRefsSync().map { it.playlistId }).toSet()
                        val usedPlaylistIds = (localPlaylistIds + backup.playlists.map { it.playlistId }).toMutableSet()
                        val playlistIdMap = mutableMapOf<Long, Long>()
                        var nextId = 1L
                        val playlists = backup.playlists.map { playlist ->
                            val targetId = if (mode == RestoreMode.MERGE && playlist.playlistId in localPlaylistIds) {
                                while (nextId in usedPlaylistIds) {
                                    require(nextId < Long.MAX_VALUE) { "No available playlist IDs" }
                                    nextId++
                                }
                                nextId.also { usedPlaylistIds.add(it) }
                            } else playlist.playlistId
                            playlistIdMap[playlist.playlistId] = targetId
                            playlist.copy(playlistId = targetId)
                        }
                        val refs = backup.refs.sortedBy { it.orderIndex }.map { ref ->
                            ref.copy(playlistId = playlistIdMap.getValue(ref.playlistId),
                                trackId = trackIdMap.getValue(ref.trackId))
                        }.map { it.copy(entryId = 0L) }
                        if (mode == RestoreMode.REPLACE && backup.hasPlaylists) {
                            // The existing confirmation promises replacement of playlists, not history or downloads.
                            dao.deleteAllPlaylistCrossRefs()
                            dao.deleteAllPlaylists()
                        }
                        dao.insertRestoredPlaylists(playlists)
                        backup.smartRules.forEach { (original, rules) ->
                            musicDatabase.smartPlaylistDao().save(SmartPlaylistEntity(playlistIdMap.getValue(original), rules))
                        }
                        dao.insertRestoredTracks(importedTracks.values.toList())
                        dao.insertRestoredPlaylistTrackRefs(refs)
                        ListeningStatsBackup.merge(musicDatabase.listeningStatsDao(), backup.listeningStats.map { row ->
                            val trackId = trackIdMap[row.trackId] ?: row.trackId
                            row.copy(trackId = trackId, identity = if (row.kind == "song" && row.identity == "catalog:${row.trackId}")
                                "catalog:$trackId" else row.identity)
                        }, backup.listeningMigrations.map { migration ->
                            val originalId = migration.catalogIdentity.removePrefix("catalog:")
                            migration.copy(catalogIdentity = "catalog:${trackIdMap[originalId] ?: originalId}")
                        })
                        restoredEventCount = backup.listeningHistory?.merge(musicDatabase, trackIdMap) ?: 0
                        verifiedListeningRows = musicDatabase.listeningStatsDao().count()
                        if (backup.settings.isNotEmpty()) {
                            settingsWriteAttempted = true
                            BackupSettings.write(context, backup.settings, replaceMissing = backup.replaceMissingSettings)
                        }
                        profile?.let {
                            profileWriteAttempted = true
                            // A process death before Room commits must not bypass onboarding with an incomplete import.
                            val staged = if (finishOnboarding) it.copy(isOnboardingCompleted = false) else it
                            check(UserProfilePreferences.persistUserProfile(context, staged)) { "Could not save restored user profile" }
                        }
                        importedTracks.size
                      }
                    }
                    databaseCommitted = true
                    if (finishOnboarding && profile?.isOnboardingCompleted == true) {
                        check(UserProfilePreferences.persistUserProfile(context, profile)) { "Could not finish restored onboarding" }
                    }
                    com.example.data.repository.ListeningStatsRepository.invalidateDatabase(musicDatabase)
                    profile?.let {
                        UserProfilePreferences.publishUserProfile(it)
                        AvatarImageStore.retirePrevious(context, beforeProfile.avatarUri, it.avatarUri)
                    }
                    BackupSettings.publish(context, backup.settings)
                    if (!finishOnboarding) restoredSettingsEvents.tryEmit(Unit)
                    restoredCount
                }
                android.util.Log.i("BackupRestoreManager", "Listening restore: statsPresent=${backup.hasListeningStats}, importedTotals=${backup.listeningStats.size}, databaseTotals=$verifiedListeningRows, newEvents=$restoredEventCount")
                RestoreSummary(true,
                    "Backup successfully restored! Recovered ${backup.playlists.size} playlists and $restoredTrackCount new tracks into your library." +
                        (if (backup.hasListeningStats) " Listening statistics: ${backup.listeningStats.size} records; $restoredEventCount new history events."
                            else " This backup does not contain listening statistics.") +
                        (if (backup.ignoredOrphanRefs > 0) " Ignored ${backup.ignoredOrphanRefs} links to deleted playlists." else ""),
                    backup.playlists.size, restoredTrackCount, backup.profile != null, needsDetails,
                    backup.listeningStats.size, restoredEventCount, backup.hasListeningStats)
            } catch (error: Exception) {
                var settingsRollbackFailed = false
                if (settingsWriteAttempted && !databaseCommitted) {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        previousSettings.forEach { (store, values) ->
                            try { BackupSettings.write(context, mapOf(store to values)) }
                            catch (rollbackError: Exception) {
                                settingsRollbackFailed = true
                                error.addSuppressed(rollbackError)
                                android.util.Log.e("BackupRestoreManager", "Could not roll back settings after restore failure", error)
                            }
                        }
                    }
                }
                var profileRollbackFailed = false
                if (profileWriteAttempted && !databaseCommitted) previousProfile?.let { previous ->
                    withContext(kotlinx.coroutines.NonCancellable) {
                        try {
                            profileRollbackFailed = !UserProfilePreferences.persistUserProfile(context, previous)
                        } catch (rollbackError: Exception) {
                            profileRollbackFailed = true
                            error.addSuppressed(rollbackError)
                        }
                        if (profileRollbackFailed) {
                            android.util.Log.e("BackupRestoreManager", "Could not roll back user profile after restore failure", error)
                        }
                    }
                }
                if (!databaseCommitted) stagedAvatarUri?.let { uri ->
                    withContext(kotlinx.coroutines.NonCancellable) { AvatarImageStore.discardIfUnreferenced(context, uri) }
                }
                if (error is CancellationException) throw error
                val rollbackWarning = if (profileRollbackFailed || settingsRollbackFailed)
                    " Library changes were rolled back, but some preferences could not be recovered." else ""
                RestoreSummary(false, "Failed to restore backup: ${error.localizedMessage ?: "Invalid file format"}$rollbackWarning")
            }
        }
      }
    }
}
