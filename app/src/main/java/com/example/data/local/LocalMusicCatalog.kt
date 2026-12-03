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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val scanLock = Mutex()
    private val pending = linkedSetOf<Uri>()
    private var reconcile = false
    private var force = false
    private val failures = MutableStateFlow(false)
    val scanIncomplete = failures.asStateFlow()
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
                while (requests.tryReceive().isSuccess) { /* Coalesce notifications. */ }
                val (full, requestedReconcile, rows) = synchronized(pending) {
                    Triple(force, reconcile, pending.toList()).also {
                        force = false
                        reconcile = false
                        pending.clear()
                    }
                }
                refresh(full, requestedReconcile, rows)
            }
        }
    }

    private fun observeChanges() {
        val watcher = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) = requestRefresh()
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                if (uri == null) requestRefresh() else requestChanges(listOf(uri))
            }
            override fun onChange(selfChange: Boolean, uris: Collection<Uri>, flags: Int) {
                if (uris.isEmpty()) requestRefresh() else requestChanges(uris)
            }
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

    fun requestRefresh(full: Boolean = false) {
        synchronized(pending) {
            force = force || full
            reconcile = true
        }
        requests.trySend(Unit)
    }

    private fun requestChanges(uris: Collection<Uri>) {
        synchronized(pending) {
            if (uris.size + pending.size > 512 || uris.any { !isRow(it) }) reconcile = true
            else pending.addAll(uris)
        }
        requests.trySend(Unit)
    }

    private fun isRow(uri: Uri) = uri.authority == MediaStore.AUTHORITY &&
        uri.pathSegments.size >= 3 && uri.pathSegments.first() != MediaStore.VOLUME_EXTERNAL &&
        uri.lastPathSegment?.toLongOrNull()?.let { it > 0 } == true

    private fun mediaVolumes(): List<String> = if (!hasMediaPermission()) emptyList() else if (Build.VERSION.SDK_INT >= 29) {
        MediaStore.getExternalVolumeNames(context).sorted().ifEmpty { listOf("external") }
    } else listOf("external")

    private fun grants(): List<Uri> =
        resolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }

    private suspend fun readableScopes(): List<String> {
        val stored = dao.sources().toSet()
        val mounted = runCatching { mediaVolumes() }.getOrDefault(emptyList())
        val granted = runCatching { grants() }.getOrDefault(emptyList())
        return mounted.map(::mediaScope) + granted.map(Uri::toString).filter { it in stored }
    }

    private fun mediaScope(volume: String) = "media:$volume"
    private fun legacyDocument(uri: Uri) = !DocumentsContract.isTreeUri(uri) &&
        runCatching { resolver.getType(uri) in com.example.playback.dsd.DsdOpenRequest.types }.getOrDefault(false)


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

    suspend fun unavailableFolders(): Set<String> = withContext(AppDispatchers.Io) {
        folderUris().toSet() - runCatching { grants().map(Uri::toString).toSet() }.getOrDefault(emptySet())
    }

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
        val identity = dao.byUri(listOf(uri.toString())).firstOrNull() ?: dao.byId(listOf(entry.id)).firstOrNull()
        // The document picker supplies read access. A persisted single-file grant
        // is indexed precisely like a previously opened DSD document.
        runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        rememberDocument(uri)
        identity?.let { entry.copy(id = it.id) } ?: entry
    }

    suspend fun rememberDocument(uri: Uri) = withContext(AppDispatchers.Io) {
        if (runCatching { resolver.persistedUriPermissions.any { it.isReadPermission && it.uri == uri } }
                .getOrDefault(false)) {
            dao.addSource(LocalAudioSource(uri.toString()))
            requestRefresh()
        }
    }

    suspend fun tracks(query: String, grouping: String, group: String, sort: String, limit: Int, offset: Int,
        filter: LocalAudioFilter = LocalAudioFilter()) = withContext(AppDispatchers.Io) {
        dao.page(readableScopes(), search(query), grouping, group, sort, filter.musicOnly, filter.minDurationMs,
            filter.folder, filter.excludedFolders, limit.coerceIn(1, 256), offset)
    }

    suspend fun count(query: String, grouping: String, group: String, filter: LocalAudioFilter) =
        withContext(AppDispatchers.Io) {
            dao.count(readableScopes(), search(query), grouping, group, filter.musicOnly, filter.minDurationMs,
                filter.folder, filter.excludedFolders)
        }

    suspend fun groups(query: String, grouping: String, limit: Int, offset: Int,
        filter: LocalAudioFilter = LocalAudioFilter()) = withContext(AppDispatchers.Io) {
        dao.groups(readableScopes(), search(query), grouping, filter.musicOnly, filter.minDurationMs,
            filter.folder, filter.excludedFolders, limit.coerceIn(1, 256), offset)
    }

    suspend fun collection(query: String, grouping: String, group: String, sort: String, filter: LocalAudioFilter,
        shuffle: Boolean = false) = withContext(AppDispatchers.Io) {
        val rows = dao.queue(readableScopes(), search(query), grouping, group, sort, filter.musicOnly,
            filter.minDurationMs, filter.folder, filter.excludedFolders)
        val queue = ArrayList<com.example.data.model.MusicTrack>(rows.size)
        for (row in rows) {
            if (queue.size % PAGE == 0) currentCoroutineContext().ensureActive()
            queue.add(row.track())
        }
        if (shuffle) queue.shuffle()
        queue
    }

    private fun search(query: String) = localSearchText(query.take(200).trim())

    internal suspend fun refresh(full: Boolean = true, reconcile: Boolean = true, changedRows: List<Uri> = emptyList()) =
        scanLock.withLock {
            working.value = true
            var complete = true
            try {
                val scan = Random.nextLong()
                val volumes = mediaVolumes()
                val sources = dao.sources().map(Uri::parse).toSet()
                val authorized = grants().filter { it in sources || legacyDocument(it) }
                for (legacy in authorized) {
                    if (legacy !in sources) dao.addSource(LocalAudioSource(legacy.toString()))
                }
                val scopes = volumes.map(::mediaScope) + authorized.map(Uri::toString)
                val rowsByVolume = changedRows.groupBy { it.pathSegments.first() }
                for (volume in volumes) {
                    val key = mediaScope(volume)
                    val current = mediaCheckpoint(volume)
                    val saved = dao.checkpoint(key)
                    val rows = rowsByVolume[volume].orEmpty().mapNotNull { it.lastPathSegment?.toLongOrNull() }.distinct()
                    val reset = current == null || saved == null || current.version != saved.version ||
                        saved.generation > current.generation
                    if (!full && !reset && current == saved && rows.isEmpty()) continue
                    val success = scanSafely {
                        if (!full && !reset && !reconcile && rows.isNotEmpty() && current != null && saved != null) {
                            if (current.generation > saved.generation) {
                                scanVolume(volume, generationWindow = saved.generation to current.generation) {
                                    index(it, scan, scopes)
                                }
                            }
                            for (id in rows) {
                                var exists = false
                                scanVolume(volume, id) {
                                    exists = true
                                    index(it, scan, scopes)
                                }
                                if (!exists) dao.missing(key, ContentUris.withAppendedId(MediaStore.Files.getContentUri(volume), id).toString())
                            }
                        } else {
                            // A broad notification may represent a deletion. Enumerate identities once,
                            // retaining unchanged metadata based on the row generation.
                            scanVolume(volume) { index(it, scan, scopes, reset && current != null) }
                            finishScope(key, scan)
                        }
                        if (current != null) dao.checkpoint(current)
                    }
                    complete = success && complete
                }
                if (full || reconcile) for (uri in authorized) {
                    val success = scanSafely {
                        if (DocumentsContract.isTreeUri(uri)) scanFolder(uri) { index(it, scan, scopes) }
                        else singleDocument(uri)?.let { index(listOf(it), scan, scopes) }
                        finishScope(uri.toString(), scan)
                        dao.checkpoint(LocalAudioCheckpoint(uri.toString(), "", System.currentTimeMillis()))
                    }
                    complete = success && complete
                }
                if (full || reconcile) repairArtwork(scan, scopes)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                currentCoroutineContext().ensureActive()
                complete = false
            } finally {
                failures.value = !complete
                changes.value++
                working.value = false
            }
        }

    private fun mediaCheckpoint(volume: String): LocalAudioCheckpoint? {
        if (Build.VERSION.SDK_INT < 30) return null
        return runCatching {
            LocalAudioCheckpoint(mediaScope(volume), MediaStore.getVersion(context, volume),
                MediaStore.getGeneration(context, volume))
        }.getOrNull()
    }

    private suspend fun finishScope(key: String, scan: Long) {
        currentCoroutineContext().ensureActive()
        dao.finish(key, scan)
    }

    private suspend fun scanSafely(action: suspend () -> Unit): Boolean = try {
        action()
        true
    } catch (failure: Exception) {
        if (failure is CancellationException) throw failure
        currentCoroutineContext().ensureActive()
        false
    }

    private suspend fun repairArtwork(scan: Long, scopes: List<String>) {
        val referenced = dao.artwork()
        val missing = referenced.filter(LocalAudioMetadata::missingArtwork)
        for (chunk in missing.chunked(PAGE)) {
            currentCoroutineContext().ensureActive()
            val rows = dao.byArtwork(chunk)
            val repairing = rows.filter { it.available && it.scope in scopes }.map {
                LocalAudioMetadata.Candidate(Uri.parse(it.uri), it.fileName, it.folder, it.size, it.modified,
                    it.generation, it.scope, it.added)
            }
            for (batch in repairing.chunked(PAGE)) index(batch, scan, scopes, reparse = true)
            for (batch in rows.chunked(PAGE)) {
                val stale = dao.byId(batch.map { it.id }).filter { LocalAudioMetadata.missingArtwork(it.artwork) }
                saveRows(stale.map { it.copy(artwork = "") })
            }
        }
        LocalAudioMetadata.pruneArtwork(context, dao.artwork().toSet())
    }

    private suspend fun index(candidates: List<LocalAudioMetadata.Candidate>, scan: Long, scopes: List<String>,
        reparse: Boolean = false) {
        if (candidates.isEmpty()) return
        val previous = dao.byUri(candidates.map { it.uri.toString() }).associateBy { it.uri }
        val unchanged = mutableListOf<String>()
        val updated = mutableListOf<LocalAudioEntry>()
        val reservedMoves = mutableSetOf<String>()
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            val saved = previous[candidate.uri.toString()]
            if (!reparse && saved != null && saved.scope == candidate.scope &&
                (candidate.modified > 0 || candidate.generation > 0) && saved.modified == candidate.modified &&
                saved.size == candidate.bytes && saved.folder == candidate.folder && saved.fileName == candidate.title &&
                saved.generation == candidate.generation && !LocalAudioMetadata.missingArtwork(saved.artwork)) {
                unchanged += saved.id
                continue
            }
            val value = LocalAudioMetadata.read(context, candidate, scan)
            if (value == null) {
                if (saved != null && saved.scope == candidate.scope) unchanged += saved.id
                continue
            }
            val sameId = saved ?: dao.byId(listOf(value.id)).firstOrNull()
            if (sameId != null && sameId.uri != value.uri && sameId.scope in scopes && sameId.available &&
                (sameId.seen == scan || sameId.scope.startsWith("media:") && !value.scope.startsWith("media:")) &&
                !missingFromProvider(sameId, scopes)) continue

            val moved = if (sameId == null && value.fingerprint.isNotEmpty())
                dao.byFingerprint(value.fingerprint, value.uri).singleOrNull()?.takeIf {
                    it.id !in reservedMoves && missingFromProvider(it, scopes)
                }?.also { reservedMoves.add(it.id) }
            else null
            val identity = sameId ?: moved
            updated += if (identity == null) value else value.copy(
                id = identity.id,
                added = identity.added.takeIf { it > 0 } ?: value.added,
                artwork = value.artwork.ifEmpty {
                    identity.artwork.takeIf { identity.fingerprint == value.fingerprint &&
                        !LocalAudioMetadata.missingArtwork(it) }.orEmpty()
                }
            )
        }
        database.withTransaction {
            saveRows(updated.distinctBy { it.id })
            if (unchanged.isNotEmpty()) dao.present(unchanged, scan)
        }
    }

    private fun missingFromProvider(row: LocalAudioEntry, scopes: List<String>): Boolean {
        if (row.scope !in scopes) return false
        return runCatching {
            resolver.query(Uri.parse(row.uri), null, null, null, null)?.use { cursor ->
                checkEnumeration(cursor)
                !cursor.moveToFirst()
            } == true
        }.getOrDefault(false)
    }

    private suspend fun saveRows(rows: List<LocalAudioEntry>) {
        if (rows.isEmpty()) return
        dao.save(rows)
        val known = database.musicDao().getTracksByIds(rows.map { it.id }).mapTo(mutableSetOf()) { it.id }
        database.musicDao().mergeTracksMetadata(rows.filter { it.id in known }.map { TrackEntity.fromMusicTrack(it.track()) })
    }

    private fun checkEnumeration(cursor: android.database.Cursor) {
        val extras = cursor.extras
        check(!extras.getBoolean(DocumentsContract.EXTRA_LOADING) && extras.getString(DocumentsContract.EXTRA_ERROR) == null)
    }

    private suspend fun scanVolume(volume: String, onlyId: Long? = null, generationWindow: Pair<Long, Long>? = null,
        receive: suspend (List<LocalAudioMetadata.Candidate>) -> Unit) {
        val root = MediaStore.Files.getContentUri(volume)
        val folder = if (Build.VERSION.SDK_INT >= 29) MediaColumns.RELATIVE_PATH else null
        val generation = if (Build.VERSION.SDK_INT >= 30) MediaColumns.GENERATION_MODIFIED else null
        val projection = arrayOf(MediaColumns._ID, MediaColumns.DISPLAY_NAME, MediaColumns.SIZE, MediaColumns.DATE_MODIFIED, MediaColumns.DATE_ADDED) +
            listOfNotNull(folder, generation)
        val supported = LocalAudioMetadata.extensions.filter { it != "mp4" }
        val candidates = supported.joinToString(" OR ") { "${MediaColumns.DISPLAY_NAME} LIKE ?" }
        val type = MediaStore.Files.FileColumns.MEDIA_TYPE
        val comparison = if (onlyId == null) ">" else "="
        val selection = "${MediaColumns._ID} $comparison ? AND ($type = ${MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO} OR $candidates)" +
            if (generationWindow == null) "" else " AND $generation > ? AND $generation <= ?"
        var after = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val generationArgs = generationWindow?.let { listOf(it.first.toString(), it.second.toString()) }.orEmpty()
            val args = arrayOf((onlyId ?: after).toString()) + supported.map { "%.$it" } + generationArgs
            val order = "${MediaColumns._ID} ASC"
            val cursor = if (Build.VERSION.SDK_INT >= 26) resolver.query(root, projection, Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, order)
                putInt(ContentResolver.QUERY_ARG_LIMIT, PAGE)
            }, null) else resolver.query(root, projection, selection, args, order)
            val batch = checkNotNull(cursor).use { rows ->
                checkEnumeration(rows)
                buildList {
                    while (size < PAGE && rows.moveToNext()) {
                        val id = rows.getLong(0)
                        if (onlyId != null && id != onlyId) continue
                        if (id <= after) continue
                        after = id
                        add(LocalAudioMetadata.Candidate(ContentUris.withAppendedId(root, id), rows.getString(1).orEmpty(),
                            folder?.let { rows.getString(5)?.trimEnd('/') }.orEmpty().ifBlank { volume },
                            rows.getLong(2), rows.getLong(3), generation?.let { rows.getLong(6) } ?: 0,
                            mediaScope(volume), rows.getLong(4)))
                    }
                }
            }
            if (batch.isEmpty()) break
            receive(batch)
            if (onlyId != null) break
        }
    }

    private fun singleDocument(uri: Uri): LocalAudioMetadata.Candidate? =
        checkNotNull(resolver.query(uri, documentColumns.copyOfRange(1, documentColumns.size), null, null, null)).use { rows ->
            checkEnumeration(rows)
            if (!rows.moveToFirst() || !audioCandidate(rows.getString(0).orEmpty(), rows.getString(1).orEmpty())) null
            else LocalAudioMetadata.Candidate(uri, rows.getString(0).orEmpty(), "Documents", rows.getLong(2),
                rows.getLong(3), scope = uri.toString())
        }

    private suspend fun scanFolder(tree: Uri, receive: suspend (List<LocalAudioMetadata.Candidate>) -> Unit) {
        val root = DocumentsContract.getTreeDocumentId(tree)
        val folders = ArrayDeque<Pair<String, String>>()
        val visited = mutableSetOf(root)
        folders.add(root to root.substringAfterLast('/').substringAfterLast(':'))
        while (folders.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val (id, path) = folders.removeFirst()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            checkNotNull(resolver.query(children, documentColumns, null, null, null)).use { rows ->
                checkEnumeration(rows)
                val batch = ArrayList<LocalAudioMetadata.Candidate>(PAGE)
                while (rows.moveToNext()) {
                    currentCoroutineContext().ensureActive()
                    val documentId = checkNotNull(rows.getString(0))
                    val name = rows.getString(1).orEmpty()
                    val mime = rows.getString(2).orEmpty()
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (visited.add(documentId)) {
                            check(path.count { it == '/' } < 31 && visited.size <= 20_000)
                            folders.add(documentId to "$path/$name")
                        }
                    } else if (audioCandidate(name, mime)) {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
                        batch += LocalAudioMetadata.Candidate(uri, name, path, rows.getLong(3), rows.getLong(4),
                            scope = tree.toString())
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
