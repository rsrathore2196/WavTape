package com.example.data.local

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.random.Random

/** The index owns metadata and artwork only. Original recordings are never opened for writing. */
internal class LocalMusicCatalog internal constructor(private val context: Context, private val database: MusicDatabase) {
    private val dao = database.localAudioDao()
    private val resolver = context.contentResolver
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + AppDispatchers.Io)
    private val changes = MutableStateFlow(0L)
    private val working = MutableStateFlow(false)
    val count = dao.count()
    val revision = changes.asStateFlow()
    val scanning = working.asStateFlow()

    val permission: String get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE
    fun hasMediaPermission(): Boolean = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    init {
        scope.launch {
            for (request in requests) {
                // MediaStore commonly signals several rows for one edit.
                delay(350)
                while (requests.tryReceive().isSuccess) Unit
                isolated { refresh() }
            }
        }
    }

    private fun observeChanges() {
        val watcher = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) { requestRefresh() }
        }
        runCatching { resolver.registerContentObserver(Uri.parse("content://${MediaStore.AUTHORITY}"), true, watcher) }
        val storage = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) { requestRefresh() }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addDataScheme("file")
        }
        runCatching { ContextCompat.registerReceiver(context, storage, filter, ContextCompat.RECEIVER_NOT_EXPORTED) }
        requestRefresh()
    }

    fun requestRefresh() { requests.trySend(Unit) }

    suspend fun addFolder(uri: Uri): Boolean = withContext(AppDispatchers.Io) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || !DocumentsContract.isTreeUri(uri)) return@withContext false
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            dao.addSource(LocalAudioSource(uri.toString()))
            requestRefresh()
            true
        } catch (_: SecurityException) {
            false
        }
    }

    suspend fun folderUris(): List<String> = dao.sources().filter { DocumentsContract.isTreeUri(Uri.parse(it)) }

    suspend fun removeFolder(uri: String) = withContext(AppDispatchers.Io) {
        // Another feature can share the Android grant, for example a backup
        // directory. Removing a library source never revokes that feature's access.
        dao.forgetSource(uri)
        requestRefresh()
    }

    suspend fun open(uri: Uri): LocalAudioEntry? = withContext(AppDispatchers.Io) {
        val candidate = runCatching {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE),
                null, null, null)?.use {
                if (it.moveToFirst()) LocalAudioMetadata.Candidate(uri, it.getString(0).orEmpty(), "", it.getLong(1), 0)
                else null
            }
        }.getOrNull() ?: LocalAudioMetadata.Candidate(uri, "", "", 0, 0)
        val entry = LocalAudioMetadata.read(context, candidate, 0) ?: return@withContext null
        // The document picker supplies read access. A persisted single-file grant
        // is indexed precisely like a previously opened DSD document.
        runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        rememberDocument(uri)
        entry
    }

    suspend fun rememberDocument(uri: Uri) = withContext(AppDispatchers.Io) {
        if (runCatching { resolver.persistedUriPermissions.any { it.isReadPermission && it.uri == uri } }
                .getOrDefault(false)) {
            dao.addSource(LocalAudioSource(uri.toString()))
            requestRefresh()
        }
    }

    suspend fun tracks(query: String, grouping: String, group: String, sort: String, limit: Int, offset: Int) =
        withContext(AppDispatchers.Io) {
            val hasMedia = hasMediaPermission()
            dao.page(query.take(200).trim().lowercase(Locale.ROOT), grouping, group, sort, limit.coerceIn(1, 256), offset)
                .filter { entry ->
                    val uri = Uri.parse(entry.uri)
                    if (uri.authority == MediaStore.AUTHORITY) hasMedia
                    else context.checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
                }
        }

    suspend fun groups(query: String, grouping: String, limit: Int, offset: Int) =
        dao.groups(query.take(200).trim().lowercase(Locale.ROOT), grouping, limit.coerceIn(1, 256), offset)

    internal suspend fun refresh() {
        working.value = true
        try {
            val scan = Random.nextLong()
            val visited = mutableSetOf<String>()
            val grants = runCatching { resolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri } }
                .getOrDefault(emptyList())
            if (hasMediaPermission()) {
                val volumes = if (Build.VERSION.SDK_INT >= 29) {
                    MediaStore.getExternalVolumeNames(context).sorted().ifEmpty { listOf("external") }
                } else listOf("external")
                for (volume in volumes) isolated { scanVolume(volume) { index(it, scan, visited) } }
            }
            val sources = dao.sources().map(Uri::parse)
            for (uri in sources) {
                if (uri !in grants) dao.forgetSource(uri.toString())
                else if (DocumentsContract.isTreeUri(uri)) isolated { scanFolder(uri) { index(it, scan, visited) } }
            }
            val files = grants.filter { uri ->
                !DocumentsContract.isTreeUri(uri) && (uri in sources || runCatching {
                    resolver.getType(uri) in com.example.playback.dsd.DsdOpenRequest.types
                }.getOrDefault(false))
            }
            for (page in files.chunked(PAGE)) {
                val candidates = page.mapNotNull { uri -> singleDocument(uri) }
                index(candidates, scan, visited)
            }
            dao.finish(scan)
        } finally {
            changes.value++
            working.value = false
        }
    }

    private suspend fun isolated(action: suspend () -> Unit) {
        try {
            action()
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            currentCoroutineContext().ensureActive()
            // A disconnected volume or inaccessible provider leaves its records
            // unavailable until a successful scan sees them again.
        }
    }

    private suspend fun index(candidates: List<LocalAudioMetadata.Candidate>, scan: Long, visited: MutableSet<String>) {
        if (candidates.isEmpty()) return
        val fresh = candidates.filter { visited.add(it.uri.toString()) }
        val previous = dao.byUri(fresh.map { it.uri.toString() }).associateBy { it.uri }
        val unchanged = mutableListOf<String>()
        val updated = mutableListOf<LocalAudioEntry>()
        for (candidate in fresh) {
            currentCoroutineContext().ensureActive()
            val saved = previous[candidate.uri.toString()]
            if (saved != null && candidate.modified > 0 && saved.modified == candidate.modified &&
                saved.size == candidate.bytes && saved.folder == candidate.folder && saved.fileName == candidate.title &&
                saved.generation == candidate.generation) {
                unchanged += saved.id
            } else {
                LocalAudioMetadata.read(context, candidate, scan)?.let { entry ->
                    updated.add(if (saved == null) entry else entry.copy(id = saved.id))
                }
            }
        }
        database.withTransaction {
            // A tree document and MediaStore can refer to the same recording.
            // Prefer the MediaStore location only while it was seen in this scan.
            val current = dao.byId(updated.map { it.id }).filter { it.seen == scan }.associateBy { it.id }
            val rows = updated.distinctBy { it.id }.filter { it.id !in current || it.uri == current[it.id]?.uri }
            if (rows.isNotEmpty()) {
                dao.save(rows)
                val known = database.musicDao().getTracksByIds(rows.map { it.id }).mapTo(mutableSetOf()) { it.id }
                database.musicDao().mergeTracksMetadata(rows.filter { it.id in known }.map { TrackEntity.fromMusicTrack(it.track()) })
            }
            if (unchanged.isNotEmpty()) dao.present(unchanged, scan)
        }
    }

    private suspend fun scanVolume(volume: String, receive: suspend (List<LocalAudioMetadata.Candidate>) -> Unit) {
        val root = MediaStore.Files.getContentUri(volume)
        val folder = if (Build.VERSION.SDK_INT >= 29) MediaColumns.RELATIVE_PATH else null
        val generation = if (Build.VERSION.SDK_INT >= 30) MediaColumns.GENERATION_MODIFIED else null
        val projection = arrayOf(MediaColumns._ID, MediaColumns.DISPLAY_NAME, MediaColumns.SIZE, MediaColumns.DATE_MODIFIED) +
            listOfNotNull(folder, generation)
        val supported = LocalAudioMetadata.extensions.filter { it != "mp4" }
        val candidates = supported.joinToString(" OR ") { "${MediaColumns.DISPLAY_NAME} LIKE ?" }
        val type = MediaStore.Files.FileColumns.MEDIA_TYPE
        val selection = "${MediaColumns._ID} > ? AND ($type = ${MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO} OR $candidates)"
        var after = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val args = arrayOf(after.toString()) + supported.map { "%.$it" }
            val order = "${MediaColumns._ID} ASC"
            val cursor = if (Build.VERSION.SDK_INT >= 26) resolver.query(root, projection, Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, order)
                putInt(ContentResolver.QUERY_ARG_LIMIT, PAGE)
            }, null) else resolver.query(root, projection, selection, args, order)
            val batch = cursor?.use { rows ->
                buildList {
                    while (size < PAGE && rows.moveToNext()) {
                        val id = rows.getLong(0)
                        if (id <= after) continue
                        after = id
                        add(LocalAudioMetadata.Candidate(ContentUris.withAppendedId(root, id), rows.getString(1).orEmpty(),
                            folder?.let { rows.getString(4)?.trimEnd('/') }.orEmpty().ifBlank { volume },
                            rows.getLong(2), rows.getLong(3), generation?.let { rows.getLong(5) } ?: 0))
                    }
                }
            }.orEmpty()
            if (batch.isEmpty()) break
            receive(batch)
        }
    }

    private fun singleDocument(uri: Uri): LocalAudioMetadata.Candidate? = runCatching {
        resolver.query(uri, documentColumns.copyOfRange(1, documentColumns.size), null, null, null)?.use { rows ->
            if (!rows.moveToFirst() || !audioCandidate(rows.getString(0).orEmpty(), rows.getString(1).orEmpty())) null
            else LocalAudioMetadata.Candidate(uri, rows.getString(0).orEmpty(), "Documents", rows.getLong(2), rows.getLong(3))
        }
    }.getOrNull()

    private suspend fun scanFolder(tree: Uri, receive: suspend (List<LocalAudioMetadata.Candidate>) -> Unit) {
        val root = DocumentsContract.getTreeDocumentId(tree)
        val folders = ArrayDeque<Pair<String, String>>()
        val visited = mutableSetOf<String>()
        folders.add(root to root.substringAfterLast('/').substringAfterLast(':'))
        while (folders.isNotEmpty() && visited.size < 20_000) {
            currentCoroutineContext().ensureActive()
            val (id, path) = folders.removeFirst()
            if (!visited.add(id)) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            resolver.query(children, documentColumns, null, null, null)?.use { rows ->
                val batch = ArrayList<LocalAudioMetadata.Candidate>(PAGE)
                while (rows.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val documentId = rows.getString(0) ?: continue
                    val name = rows.getString(1).orEmpty()
                    val mime = rows.getString(2).orEmpty()
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR && path.count { it == '/' } < 31 &&
                        folders.size < 20_000) {
                        folders.add(documentId to "$path/$name")
                    } else if (audioCandidate(name, mime)) {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
                        batch += LocalAudioMetadata.Candidate(uri, name, path, rows.getLong(3), rows.getLong(4))
                        if (batch.size == PAGE) {
                            receive(batch)
                            batch.clear()
                        }
                    }
                }
                receive(batch)
            }
        }
    }

    private fun audioCandidate(name: String, mime: String) =
        mime.startsWith("audio/") || mime == "application/octet-stream" ||
            name.substringAfterLast('.', "").lowercase(Locale.ROOT) in LocalAudioMetadata.extensions

    companion object {
        private const val PAGE = 128
        private val documentColumns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        @Volatile private var instance: LocalMusicCatalog? = null
        fun get(context: Context): LocalMusicCatalog = instance ?: synchronized(this) {
            instance ?: LocalMusicCatalog(context.applicationContext, MusicDatabase.getDatabase(context)).also {
                instance = it
                it.observeChanges()
            }
        }
    }
}
