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
import android.os.BatteryManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Bundle
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import com.example.data.model.MusicTrack
import com.example.XtremeMusicApp
import com.example.performance.AppDispatchers
import com.example.performance.BackgroundWorkCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import kotlinx.coroutines.runInterruptible
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/** The index owns metadata and artwork only. Original recordings are never opened for writing. */
internal class LocalMusicCatalog internal constructor(private val context: Context, private val database: MusicDatabase,
    private val now: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + AppDispatchers.Io)) {
    private val dao = database.localAudioDao()
    private val resolver = context.contentResolver
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val changes = MutableStateFlow(0L)
    private val working = MutableStateFlow(false)
    private val scanLock = Mutex()
    private val probeSlots = Semaphore(4)
    private val relocationProbeSlot = Semaphore(1)
    private val settings by lazy { context.getSharedPreferences("wavtape_local_library", Context.MODE_PRIVATE) }
    private val preferenceWrites = Channel<LocalLibraryPreferences>(Channel.CONFLATED)
    private val retryRequests = Channel<Unit>(Channel.CONFLATED)
    private val digestRequests = Channel<Unit>(Channel.CONFLATED)
    private val moveRequests = Channel<Unit>(Channel.CONFLATED)
    private val identityLock = Mutex()
    private val activeDigestUris = mutableSetOf<Uri>()
    private val artworkWork = Semaphore(1)
    private val artworkAttempts = object : LinkedHashMap<String, Long>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > 512
    }
    private var lastAuthorizedScopes: Set<String>? = null
    private var storageChanged = false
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

    data class LocalLibraryPreferences(
        val sort: String = "Auto",
        val musicOnly: Boolean = false,
        val minimumSeconds: Int = 0,
        val excludedFolders: Set<String> = emptySet()
    )

    suspend fun preferences(): LocalLibraryPreferences = withContext(AppDispatchers.Io) {
        LocalLibraryPreferences(settings.getString("sort", "Auto").orEmpty().takeIf { it in SORTS } ?: "Auto",
            settings.getBoolean("music_only", false), settings.getInt("minimum_seconds", 0).coerceIn(0, 60),
            settings.getStringSet("excluded_folders", emptySet()).orEmpty().toSet())
    }

    fun rememberPreferences(preferences: LocalLibraryPreferences) {
        preferenceWrites.trySend(preferences.copy(excludedFolders = preferences.excludedFolders.toSet()))
    }

    init {
        scope.launch {
            for (value in preferenceWrites) {
                settings.edit().putString("sort", value.sort).putBoolean("music_only", value.musicOnly)
                    .putInt("minimum_seconds", value.minimumSeconds).putStringSet("excluded_folders", value.excludedFolders).apply()
            }
        }
        scope.launch {
            var scanRetry = 0
            while (true) {
                if (scanRetry == 0) requests.receive()
                else withTimeoutOrNull(retryDelay(scanRetry)) { requests.receive() }
                // MediaStore commonly signals several rows for one edit.
                delay(350)
                while (requests.tryReceive().isSuccess) { /* Coalesce notifications. */ }
                val (full, requestedReconcile, rows, resetAccess) = synchronized(pending) {
                    RefreshRequest(force, reconcile, pending.toList(), storageChanged).also {
                        force = false
                        reconcile = false
                        storageChanged = false
                        pending.clear()
                    }
                }
                refresh(full, requestedReconcile || scanRetry > 0, rows, resetAccess, retryIncomplete = scanRetry > 0)
                scanRetry = if (failures.value) (scanRetry + 1).coerceAtMost(MAX_RETRIES) else 0
            }
        }
        scope.launch {
            while (true) {
                if (!scanSafely {
                    reconcileMoves()
                    val due = dao.nextDigest(readableScopes()) ?: now() + ACCESS_POLL_MS
                    if (awaitWork(digestRequests, due)) completeDigests()
                }) delay(5_000L)
            }
        }
        scope.launch {
            while (true) {
                if (!scanSafely {
                    if (awaitWork(moveRequests, dao.nextMoveExpiry())) expireMoves()
                }) delay(5_000L)
            }
        }
        scope.launch {
            while (true) {
                if (!scanSafely { runScheduledRetries() }) delay(5_000L)
            }
        }
    }

    private suspend fun awaitWork(wakeups: Channel<Unit>, deadline: Long?): Boolean {
        if (deadline == null) {
            wakeups.receive()
            return false
        }
        val remaining = deadline - now()
        if (remaining <= 0) return true
        withTimeoutOrNull(remaining.coerceAtMost(60_000L)) { wakeups.receive() }
        return false
    }

    private fun signalIndexWork() {
        retryRequests.trySend(Unit)
        digestRequests.trySend(Unit)
        moveRequests.trySend(Unit)
    }

    private data class RefreshRequest(val full: Boolean, val reconcile: Boolean, val rows: List<Uri>, val resetAccess: Boolean)
    private class DigestDeferred : Exception()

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
            override fun onReceive(context: Context?, intent: Intent?) {
                synchronized(pending) { storageChanged = true }
                requestRefresh()
            }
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
        // The document picker supplies read access. A persisted single-file grant
        // is indexed precisely like a previously opened DSD document.
        runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        scanLock.withLock {
            val existingLocation = dao.locationByUri(listOf(uri.toString())).firstOrNull { it.state != LocalFileState.DELETED.code }
            val saved = dao.byId(listOf(existingLocation?.trackId ?: entry.id)).firstOrNull()
                ?: dao.byUri(listOf(uri.toString())).firstOrNull()
            // Once an ID has been handed to playback, it must remain independent.
            if (saved != null && saved.relocationFrom.isNotEmpty()) {
                dao.releaseMoveCandidates(saved.relocationFrom)
                changes.update { it + 1 }
            }
            if (saved == null) dao.save(listOf(entry))
            rememberDocument(uri)
            entry.copy(id = saved?.id ?: entry.id)
        }
    }

    suspend fun rememberDocument(uri: Uri) = withContext(AppDispatchers.Io) {
        if (runCatching { resolver.persistedUriPermissions.any { it.isReadPermission && it.uri == uri } }
                .getOrDefault(false)) {
            dao.addSource(LocalAudioSource(uri.toString()))
            requestRefresh()
        }
    }

    /** Resolve by the saved catalogue identity before considering the explicit document URI. */
    suspend fun resolve(track: MusicTrack, rejectedUri: String? = null): MusicTrack? = withContext(AppDispatchers.Io) {
        val row = dao.byId(listOf(track.id)).firstOrNull()
        val locations = dao.locations(track.id)
        val authorized = readableScopes()
        val now = now()
        val eligible = locations.filter { location ->
            location.uri != rejectedUri && location.scope in authorized &&
                (location.state == LocalFileState.READY.code || location.retryAfter in 1..now)
        }.sortedBy { it.state }.distinctBy { it.uri }.take(6)
        val resolved = withTimeoutOrNull(3_500L) {
            for (location in eligible) {
                val state = probe(Uri.parse(location.uri))
                if (state != LocalFileState.READY || location.state != state.code) {
                    updateAccess(location, state)
                }
                if (state == LocalFileState.READY && row != null) return@withTimeoutOrNull row.track().copy(
                    audioUrl = location.uri, coverUrl = row.artwork.takeUnless(LocalAudioMetadata::missingArtwork).orEmpty(),
                    isLiked = track.isLiked, playlistEntryId = track.playlistEntryId)
            }
            // An explicitly opened document may have a temporary grant and no indexed row yet.
            val supplied = Uri.parse(track.audioUrl)
            track.takeIf {
                locations.isEmpty() && track.audioUrl != rejectedUri && supplied.scheme == ContentResolver.SCHEME_CONTENT &&
                    LocalAudioMetadata.identity(context, supplied, track.id.startsWith("local-dsd-")) == track.id &&
                    probe(supplied) == LocalFileState.READY
            }
        }
        resolved
    }

    suspend fun reportReadFailure(id: String, uri: String, state: LocalFileState) = withContext(AppDispatchers.Io) {
        for (location in dao.locationByUri(listOf(uri)).filter { it.trackId == id && it.state != LocalFileState.DELETED.code }) {
            updateAccess(location, state)
        }
    }

    private suspend fun updateAccess(location: LocalAudioLocation, state: LocalFileState) {
        val changed = database.withTransaction {
            // An access probe must not overwrite a newer scan or authoritative deletion.
            val current = dao.locationByUri(listOf(location.uri)).firstOrNull { it.scope == location.scope }
            if (current != location) return@withTransaction false
            dao.saveLocations(listOf(location.withState(state)))
            true
        }
        if (changed) {
            signalIndexWork()
            changes.update { it + 1 }
        }
    }

    private fun LocalAudioLocation.withState(state: LocalFileState): LocalAudioLocation {
        if (state != LocalFileState.INACCESSIBLE && state != LocalFileState.UNREADABLE)
            return copy(state = state.code, retryCount = 0, retryAfter = 0L)
        val attempt = (retryCount + 1).coerceAtMost(MAX_RETRIES)
        val deadline = now() + retryDelay(attempt)
        return copy(state = state.code, retryCount = attempt, retryAfter = deadline)
    }

    private suspend fun probe(uri: Uri): LocalFileState = boundedProbe(probeSlots, LocalFileState.UNREADABLE,
        LocalFileState.INACCESSIBLE) { LocalAudioMetadata.probe(context, uri, it) }

    private suspend fun <T> boundedProbe(slots: Semaphore, busy: T, failed: T,
        action: (CancellationSignal) -> T): T = withTimeoutOrNull(1_500L) {
        suspendCancellableCoroutine { result ->
            val cancellation = CancellationSignal()
            result.invokeOnCancellation { cancellation.cancel() }
            scope.launch {
                if (!slots.tryAcquire()) {
                    result.resumeWith(Result.success(busy))
                    return@launch
                }
                try {
                    if (result.isActive) result.resumeWith(Result.success(action(cancellation)))
                } catch (_: Exception) {
                    if (result.isActive) result.resumeWith(Result.success(failed))
                } finally {
                    slots.release()
                }
            }
        }
    } ?: failed

    suspend fun tracks(query: String, grouping: String, group: String, sort: String, limit: Int, offset: Int,
        filter: LocalAudioFilter = LocalAudioFilter()) = withContext(AppDispatchers.Io) {
        val tokens = localSearchTokens(query)
        dao.page(readableScopes(), tokens.getOrElse(0) { "" }, grouping, group, sort, filter.musicOnly, filter.minDurationMs,
            filter.folder, filter.excludedFolders, limit.coerceIn(1, 256), offset,
            tokens.getOrElse(1) { "" }, tokens.getOrElse(2) { "" }, tokens.getOrElse(3) { "" }).map { row ->
            if (LocalAudioMetadata.missingArtwork(row.artwork)) row.copy(artwork = "") else row
        }
    }

    suspend fun count(query: String, grouping: String, group: String, filter: LocalAudioFilter) =
        withContext(AppDispatchers.Io) {
            val tokens = localSearchTokens(query)
            dao.count(readableScopes(), tokens.getOrElse(0) { "" }, grouping, group, filter.musicOnly, filter.minDurationMs,
                filter.folder, filter.excludedFolders,
                tokens.getOrElse(1) { "" }, tokens.getOrElse(2) { "" }, tokens.getOrElse(3) { "" })
        }

    suspend fun groups(query: String, grouping: String, limit: Int, offset: Int,
        filter: LocalAudioFilter = LocalAudioFilter()) = withContext(AppDispatchers.Io) {
        val tokens = localSearchTokens(query)
        dao.groups(readableScopes(), tokens.getOrElse(0) { "" }, grouping, filter.musicOnly, filter.minDurationMs,
            filter.folder, filter.excludedFolders, limit.coerceIn(1, 256), offset,
            tokens.getOrElse(1) { "" }, tokens.getOrElse(2) { "" }, tokens.getOrElse(3) { "" }).map { group ->
            if (LocalAudioMetadata.missingArtwork(group.artwork)) group.copy(artwork = "") else group
        }
    }

    suspend fun collection(query: String, grouping: String, group: String, sort: String, filter: LocalAudioFilter,
        shuffle: Boolean = false) = withContext(AppDispatchers.Io) {
        val scopes = readableScopes()
        val tokens = localSearchTokens(query)
        // Keep a coherent database snapshot while loading only a bounded projection per batch.
        database.withTransaction {
            val queue = ArrayList<MusicTrack>()
            do {
                currentCoroutineContext().ensureActive()
                val rows = dao.queue(scopes, tokens.getOrElse(0) { "" }, grouping, group, sort, filter.musicOnly,
                    filter.minDurationMs, filter.folder, filter.excludedFolders, PAGE * 2, queue.size,
                    tokens.getOrElse(1) { "" }, tokens.getOrElse(2) { "" }, tokens.getOrElse(3) { "" })
                for (row in rows) queue.add(row.track())
            } while (rows.size == PAGE * 2)
            if (shuffle) queue.shuffle()
            queue
        }
    }

    internal suspend fun refresh(full: Boolean = true, reconcile: Boolean = true, changedRows: List<Uri> = emptyList(),
        resetAccess: Boolean = false, retryIncomplete: Boolean = false) =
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
                val returnedScopes = if (full || resetAccess) scopes else lastAuthorizedScopes?.let { scopes - it }.orEmpty()
                lastAuthorizedScopes = scopes.toSet()
                dao.resetRetries(returnedScopes, now())
                dao.resetDigestRetries(returnedScopes)
                val rowsByVolume = changedRows.groupBy { it.pathSegments.first() }
                for (volume in volumes) {
                    val key = mediaScope(volume)
                    val current = mediaCheckpoint(volume)
                    val saved = dao.checkpoint(key)
                    val rows = rowsByVolume[volume].orEmpty().mapNotNull { it.lastPathSegment?.toLongOrNull() }.distinct()
                    val reset = current == null || saved == null || current.version != saved.version ||
                        saved.generation > current.generation
                    if (!full && !reset && !retryIncomplete && current == saved && rows.isEmpty()) continue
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
                            scanVolume(volume) { index(it, scan, scopes, reset && current != null, retryNow = full) }
                            finishScope(key, scan)
                        }
                        if (current != null) dao.checkpoint(current)
                    }
                    complete = success && complete
                }
                if (full || reconcile) for (uri in authorized) {
                    val success = scanSafely {
                        if (DocumentsContract.isTreeUri(uri)) scanFolder(uri) { index(it, scan, scopes, retryNow = full) }
                        else singleDocument(uri)?.let { index(listOf(it), scan, scopes, retryNow = full) }
                        finishScope(uri.toString(), scan)
                        dao.checkpoint(LocalAudioCheckpoint(uri.toString(), "", System.currentTimeMillis()))
                    }
                    complete = success && complete
                }
                if (full || reconcile) {
                    clearArtwork(dao.artwork().filter(LocalAudioMetadata::missingArtwork).toSet())
                    LocalAudioMetadata.pruneArtwork(context, dao.artwork().toSet())
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                currentCoroutineContext().ensureActive()
                complete = false
            } finally {
                failures.value = !complete
                changes.update { it + 1 }
                working.value = false
                signalIndexWork()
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

    private suspend fun runScheduledRetries() {
        val due = dao.nextRetry(readableScopes()) ?: now() + ACCESS_POLL_MS
        if (awaitWork(retryRequests, due)) {
            scanLock.withLock { retryDueFiles(readableScopes(), now()) }
            // Yield between overdue batches so a large disconnected collection cannot monopolize indexing.
            delay(250L)
        }
    }

    internal suspend fun retryDueFiles(scopes: List<String>, now: Long) {
        val batch = dao.retryLocations(scopes, now, PAGE / 4)
        for (location in batch) {
            val previous = dao.byId(listOf(location.trackId)).firstOrNull()
            val scan = Random.nextLong()
            val success = previous != null && scanSafely {
                val uri = Uri.parse(location.uri)
                if (location.scope.startsWith("media:")) {
                    val id = checkNotNull(uri.lastPathSegment?.toLongOrNull())
                    var found = false
                    scanVolume(location.scope.removePrefix("media:"), id) { candidates ->
                        found = true
                        index(candidates.map { it.copy(uri = uri) }, scan, scopes, retryNow = true)
                    }
                    if (!found) dao.missing(location.scope, location.uri)
                } else {
                    val candidate = singleDocument(uri)?.copy(scope = location.scope, folder = previous.folder)
                    if (candidate != null) index(listOf(candidate), scan, scopes, retryNow = true)
                    else dao.missing(location.scope, location.uri)
                }
            }
            if (!success) updateAccess(location, LocalFileState.UNREADABLE)
        }
        if (batch.isNotEmpty()) {
            changes.update { it + 1 }
            signalIndexWork()
        }
    }

    /** The visible composition owns cancellation. The sliding cooldown stops eviction from retriggering work. */
    suspend fun loadVisibleArtwork(ids: List<String>) = withContext(AppDispatchers.Io) {
        if (ids.isEmpty()) return@withContext
        artworkWork.withPermit {
            val authorized = readableScopes()
            val byId = dao.byId(ids.distinct().take(64)).associateBy { it.id }
            var restored = 0
            try {
                for (id in ids.distinct().take(64)) {
                    currentCoroutineContext().ensureActive()
                    val row = byId[id] ?: continue
                    if (row.artwork.isNotEmpty() && !LocalAudioMetadata.missingArtwork(row.artwork)) {
                        LocalAudioMetadata.touchArtwork(row.artwork)
                        continue
                    }
                    if (!row.embeddedArtwork || (artworkAttempts[id] ?: 0L) > android.os.SystemClock.elapsedRealtime()) continue
                    val location = dao.locations(id).firstOrNull { it.state == LocalFileState.READY.code && it.scope in authorized }
                        ?: continue
                    val artwork = runInterruptible { LocalAudioMetadata.artwork(context, Uri.parse(location.uri)) }
                    currentCoroutineContext().ensureActive()
                    scanLock.withLock {
                        val current = dao.byId(listOf(id)).firstOrNull()
                        val unchanged = current != null && current.uri == row.uri && current.generation == row.generation &&
                            current.modified == row.modified && current.size == row.size
                        if (unchanged && current != null && artwork.isNotEmpty()) saveRows(listOf(current.copy(artwork = artwork)))
                        else if (unchanged) clearArtwork(setOf(row.artwork))
                        clearArtwork(LocalAudioMetadata.takeEvictedArtwork(context))
                    }
                    artworkAttempts[id] = android.os.SystemClock.elapsedRealtime() + ARTWORK_COOLDOWN_MS
                    restored++
                    if (restored % 4 == 0) {
                        changes.update { it + 1 }
                        delay(20L)
                    }
                }
            } finally {
                // A scroll can cancel the final batch after some covers have already committed.
                if (restored % 4 != 0) changes.update { it + 1 }
            }
        }
    }

    private suspend fun clearArtwork(paths: Set<String>) {
        for (page in paths.filter(LocalAudioMetadata::missingArtwork).chunked(PAGE)) {
            currentCoroutineContext().ensureActive()
            for (rows in dao.byArtwork(page).chunked(PAGE)) {
                saveRows(rows.map { it.copy(artwork = "", embeddedArtwork = true) })
            }
        }
    }

    private suspend fun index(candidates: List<LocalAudioMetadata.Candidate>, scan: Long, scopes: List<String>,
        reparse: Boolean = false, retryNow: Boolean = false) {
        if (candidates.isEmpty()) return
        val previous = dao.locationByUri(candidates.map { it.uri.toString() }).associateBy { it.uri to it.scope }
        val savedRows = dao.byId(previous.values.map { it.trackId }.distinct()).associateBy { it.id }
        val updates = linkedMapOf<String, LocalAudioEntry>()
        val locations = mutableListOf<LocalAudioLocation>()
        val parsed = mutableListOf<LocalAudioEntry>()
        for (candidate in candidates) {
            currentCoroutineContext().ensureActive()
            val address = candidate.uri.toString()
            val existing = previous[address to candidate.scope]
            val saved = savedRows[existing?.trackId]
            val now = now()
            if (!reparse && saved != null && existing != null &&
                (candidate.modified > 0 || candidate.generation > 0) && saved.modified == candidate.modified &&
                saved.size == candidate.bytes && saved.folder == candidate.folder && saved.fileName == candidate.title &&
                saved.generation == candidate.generation &&
                (existing.state == LocalFileState.READY.code || !retryNow && existing.retryAfter > now)) {
                locations += existing.copy(scope = candidate.scope, seen = scan)
                continue
            }

            val result = LocalAudioMetadata.readResult(context, candidate, scan)
            val value = result.entry
            if (value == null) {
                if (existing != null) locations += existing.copy(seen = scan).withState(result.state)
                continue
            }
            parsed += value
        }

        val aliases = dao.locationByUri(parsed.map { it.uri }).filter { it.state != LocalFileState.DELETED.code }
            .groupBy { it.uri }
        for (value in parsed) {
            currentCoroutineContext().ensureActive()
            val address = value.uri
            val sameScope = savedRows[previous[address to value.scope]?.trackId]
            val aliasId = aliases[address].orEmpty().map { it.trackId }.distinct().singleOrNull()
            val sameId = sameScope ?: aliasId?.let { dao.byId(listOf(it)).firstOrNull() }
                ?: updates[value.id] ?: dao.byId(listOf(value.id)).firstOrNull()
            val move = if (sameId == null && value.fingerprint.isNotEmpty() && database.musicDao().getTrackById(value.id) == null)
                dao.fingerprintOrigins(value.fingerprint, value.id).singleOrNull()?.takeIf { confirmedMissing(it.id, scopes) }
            else null
            val id = sameId?.id ?: value.id
            locations += LocalAudioLocation(address, id, value.scope, scan, LocalFileState.READY.code, 0L)
            // Keep each grant, even when another source already supplied the preferred metadata.
            val preferSaved = sameId != null && sameId.uri != address && sameId.scope.startsWith("media:") &&
                !value.scope.startsWith("media:") && sameId.scope in scopes &&
                dao.locations(sameId.id).any { it.uri == sameId.uri && it.state == LocalFileState.READY.code }
            if (preferSaved) continue
            val stableContent = !reparse && sameId != null && (value.modified > 0 || value.generation > 0) &&
                sameId.size == value.size && sameId.modified == value.modified &&
                sameId.generation == value.generation && sameId.fingerprint.isNotEmpty() && sameId.fingerprint == value.fingerprint
            updates[id] = value.copy(
                id = id, added = sameId?.added?.takeIf { it > 0 } ?: value.added,
                contentDigest = sameId?.contentDigest.orEmpty().takeIf { stableContent }.orEmpty(),
                digestRetryAfter = sameId?.digestRetryAfter?.takeIf { stableContent } ?: 0L,
                digestRetryCount = sameId?.digestRetryCount?.takeIf { stableContent } ?: 0,
                relocationFrom = sameId?.relocationFrom ?: move?.id.orEmpty(),
                relocationExpiresAt = sameId?.relocationExpiresAt ?: if (move != null) now() + MOVE_VERIFICATION_MS else 0L)
        }
        database.withTransaction {
            // Expiration does not wait for the scanner. A parse in progress must
            // never hide an ID that the expiration worker already published.
            val pendingRows = updates.values.filter { it.relocationFrom.isNotEmpty() }
            val currentRows = dao.byId(pendingRows.map { it.id }).associateBy { it.id }
            saveRows(updates.values.map { row ->
                if (row.relocationFrom.isNotEmpty() && currentRows[row.id]?.relocationFrom == "")
                    row.copy(relocationFrom = "", relocationExpiresAt = 0L)
                else row
            })
            dao.saveLocations(locations)
        }
        clearArtwork(LocalAudioMetadata.takeEvictedArtwork(context))
    }

    internal suspend fun completeDigests() = identityLock.withLock {
        while (true) {
            currentCoroutineContext().ensureActive()
            val authorized = readableScopes()
            val work = dao.digestWork(authorized, now(), 8)
            if (work.isEmpty()) break
            for (row in work) {
                val locations = dao.locations(row.id).filter { it.scope in authorized && it.state == LocalFileState.READY.code }
                if (locations.isEmpty()) continue
                val urgent = row.relocationFrom.isNotEmpty() && row.relocationExpiresAt > now()
                var digest = ""
                var verifiedUri: String? = null
                for (uri in locations.map { it.uri }.distinct()) {
                    val uriLocations = locations.filter { it.uri == uri }
                    var checkedAt = monotonicMs() - 1_000L
                    var authorizedForRead = false
                    var resourcesConstrained = false
                    digest = try {
                        readDigest(Uri.parse(uri), row.size) {
                            val prioritize = urgent && row.relocationExpiresAt > now()
                            awaitDigestIdle(prioritize) {
                                val time = monotonicMs()
                                if (time - checkedAt >= 1_000L) {
                                    val readable = readableScopes()
                                    authorizedForRead = uriLocations.any { it.scope in readable }
                                    resourcesConstrained = !prioritize && digestResourcesConstrained()
                                    checkedAt = time
                                    if (resourcesConstrained && dao.digestWork(readable, now(), 1).firstOrNull()
                                            ?.relocationFrom?.isNotEmpty() == true) throw DigestDeferred()
                                }
                                if (!authorizedForRead) throw SecurityException("Local audio access changed")
                                !resourcesConstrained
                            }
                        }
                    } catch (_: DigestDeferred) { return@withLock }
                    catch (_: SecurityException) { "" }
                    if (digest.isNotEmpty()) {
                        verifiedUri = uri
                        break
                    }
                }
                scanLock.withLock {
                    val current = dao.byId(listOf(row.id)).firstOrNull()
                    val readable = readableScopes()
                    val currentLocations = dao.locations(row.id).filter { it.state == LocalFileState.READY.code && it.scope in readable }
                    if (current?.uri == row.uri && current.size == row.size && current.modified == row.modified &&
                        current.generation == row.generation && current.fingerprint == row.fingerprint &&
                        current.contentDigest.isEmpty() && current.digestRetryAfter == row.digestRetryAfter &&
                        currentLocations.any { currentLocation ->
                            (verifiedUri == null || currentLocation.uri == verifiedUri) && locations.any {
                                it.uri == currentLocation.uri && it.scope == currentLocation.scope
                            }
                        }) {
                        val attempt = if (digest.isEmpty()) (row.digestRetryCount + 1).coerceAtMost(MAX_RETRIES) else 0
                        dao.saveDigest(row.id, digest, if (attempt == 0) 0L else now() + retryDelay(attempt), attempt)
                    }
                }
                yield()
            }
            reconcileMoves()
        }
        reconcileMoves()
    }

    private suspend fun readDigest(uri: Uri, size: Long, checkpoint: suspend () -> Unit): String {
        checkpoint()
        val progress = AtomicLong(monotonicMs())
        val result = CompletableDeferred<String>()
        // A provider may ignore cancellation or leave a pipe stalled. Keep
        // waiting for it off the queue and bound the number of outstanding reads.
        val reader = scope.launch {
            val admitted = synchronized(activeDigestUris) { activeDigestUris.size < 2 && activeDigestUris.add(uri) }
            if (!admitted) {
                result.complete("")
                return@launch
            }
            try {
                val digest = LocalAudioMetadata.contentDigest(context, uri, size,
                    progress = { paused -> progress.set(if (paused) Long.MIN_VALUE else monotonicMs()) },
                    checkpoint = checkpoint)
                result.complete(digest)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (deferred: DigestDeferred) {
                result.completeExceptionally(deferred)
            } catch (_: Exception) {
                result.complete("")
            } finally {
                synchronized(activeDigestUris) { activeDigestUris.remove(uri) }
            }
        }
        reader.invokeOnCompletion { result.complete("") }
        try {
            while (true) {
                withTimeoutOrNull(DIGEST_STALL_MS) { result.await() }?.let { return it }
                val lastProgress = progress.get()
                if (lastProgress != Long.MIN_VALUE && monotonicMs() - lastProgress >= DIGEST_STALL_MS) return ""
            }
        } finally {
            reader.cancel()
        }
    }

    private suspend fun awaitDigestIdle(urgent: Boolean, resourcesAvailable: suspend () -> Boolean) {
        while (!resourcesAvailable() || !BackgroundWorkCoordinator.optionalPlaybackWorkMayProceed()) {
            delay(1_000L)
        }
        if ((context.applicationContext as? XtremeMusicApp)?.localDigestPlaybackActive() == true) {
            delay(if (urgent) 25L else 150L)
        }
    }

    private fun digestResourcesConstrained(): Boolean {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return battery?.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false) == true ||
            context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true ||
            context.registerReceiver(null, IntentFilter(Intent.ACTION_DEVICE_STORAGE_LOW)) != null
    }

    private suspend fun expireMoves() {
        if (dao.expireMoveCandidates(now()) > 0) changes.update { it + 1 }
    }

    private suspend fun reconcileMoves() {
        scanLock.withLock {
            expireMoves()
            val authorized = readableScopes()
            for (oldId in dao.pendingMoves()) {
                currentCoroutineContext().ensureActive()
                val candidates = dao.moveCandidates(oldId)
                val old = dao.byId(listOf(oldId)).firstOrNull()
                if (old != null && dao.unresolvedDigestPeer(old.fingerprint)) continue
                val verified = candidates.filter { it.contentDigest.isNotEmpty() && it.contentDigest == old?.contentDigest }
                    .singleOrNull()?.takeIf { fresh ->
                    old != null &&
                        dao.byDigest(fresh.contentDigest).map { it.id }.toSet() == setOf(fresh.id, oldId) &&
                        confirmedMissing(oldId, authorized)
                }
                database.withTransaction {
                    // The independent expiration worker can publish while the
                    // provider confirms deletion. Recheck before moving any IDs.
                    val pending = dao.moveCandidates(oldId)
                    if (pending.isEmpty()) return@withTransaction
                    val stillAuthorized = readableScopes()
                    if (verified != null && pending == candidates && pending.all { it.relocationExpiresAt > now() } &&
                        dao.locations(verified.id).any { it.scope in stillAuthorized && it.state == LocalFileState.READY.code } &&
                        database.musicDao().getTrackById(verified.id) == null) {
                        dao.moveLocations(verified.id, oldId)
                        dao.removeUnpublishedEntry(verified.id)
                        saveRows(listOf(verified.copy(id = oldId, relocationFrom = "", relocationExpiresAt = 0L,
                            added = old?.added?.takeIf { it > 0 } ?: verified.added)))
                    }
                    dao.releaseMoveCandidates(oldId)
                }
                changes.update { it + 1 }
            }
        }
    }

    private suspend fun confirmedMissing(id: String, scopes: List<String>): Boolean {
        val locations = dao.locations(id)
        return locations.isNotEmpty() && locations.all { location ->
            if (location.scope !in scopes) location.state == LocalFileState.DELETED.code
            else boundedProbe(relocationProbeSlot, false, false) { cancellation ->
                resolver.query(Uri.parse(location.uri), null, null, null, null, cancellation)?.use { cursor ->
                    checkEnumeration(cursor)
                    !cursor.moveToFirst()
                } == true
            }
        }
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
        val SORTS = listOf("Auto", "Title", "Artist", "Album", "Added", "Modified", "Track order")
        private const val PAGE = 128
        private const val MAX_RETRIES = 6
        private const val MOVE_VERIFICATION_MS = 5 * 60_000L
        private const val DIGEST_STALL_MS = 15_000L
        private const val ACCESS_POLL_MS = 60_000L
        private fun monotonicMs() = System.nanoTime() / 1_000_000L
        private fun retryDelay(attempt: Int) = 15_000L shl (attempt.coerceIn(1, MAX_RETRIES) - 1)
        private const val ARTWORK_COOLDOWN_MS = 2 * 60_000L
        private val documentColumns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        @Volatile private var instance: LocalMusicCatalog? = null

        suspend fun startIfIndexed(context: Context, database: MusicDatabase) {
            if (instance == null && database.localAudioDao().hasIndexedTracks()) get(context)
        }

        fun get(context: Context): LocalMusicCatalog = instance ?: synchronized(this) {
            instance ?: LocalMusicCatalog(context.applicationContext, MusicDatabase.getDatabase(context)).also {
                instance = it
                it.observeChanges()
            }
        }
    }
}
