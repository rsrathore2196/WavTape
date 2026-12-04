package com.example.echo

import android.content.Context
import android.media.MediaDataSource
import android.net.Uri
import android.database.sqlite.SQLiteDatabase
import android.os.PowerManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.XtremeMusicApp
import com.example.performance.BackgroundWorkCoordinator
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.example.data.local.LocalMusicCatalog
import com.example.data.model.MusicTrack
import com.example.data.model.isLocalRecording
import com.example.downloads.DownloadRecord
import com.example.downloads.DownloadStatus
import com.example.downloads.OfflineDownloads
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal data class EchoMatches(val tracks: List<MusicTrack>, val reliable: Boolean)

internal data class EchoIndexResult(
    val matches: EchoMatches,
    val covered: Boolean,
    val complete: Boolean
)

internal class EchoReferenceIndex(context: Context) {
    private val app = context.applicationContext
    private val local by lazy { LocalMusicCatalog.get(app) }
    private val downloads by lazy { OfflineDownloads.get(app) }
    private val db get() = synchronized(EchoReferenceIndex::class.java) {
        (database ?: EchoIndexDatabase(app).also { database = it }).writableDatabase
    }

    suspend fun playable(track: MusicTrack, requireOffline: Boolean = false): MusicTrack? = when {
        isLocalRecording(track.id) -> local.resolve(track)
        track.source.equals("LOCAL", ignoreCase = true) -> null
        requireOffline -> downloads.localTrack(track)
        else -> downloads.localTrack(track) ?: track
    }

    suspend fun schedule() = withContext(AppDispatchers.Io) {
        val constraints = Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()
        val manager = WorkManager.getInstance(app)
        manager.enqueueUniqueWork(INDEX_WORK, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<EchoIndexWorker>().setConstraints(constraints).build())
        manager.enqueueUniquePeriodicWork("$INDEX_WORK-periodic", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<EchoIndexWorker>(1, TimeUnit.HOURS)
                .setInitialDelay(1, TimeUnit.HOURS).setConstraints(constraints).build())
    }

    private data class Source(val track: MusicTrack, val stamp: String, val download: DownloadRecord? = null)

    /** Return only after a stable catalogue scan. Per-window writes allow cancelled workers to resume. */
    suspend fun update(): Boolean = withContext(AppDispatchers.Io) {
        if (!EchoNative.available) return@withContext true
        indexLock.withLock {
            val database = db
            val startedRevision = local.revision.value
            downloads.loadLedger()
            val saved = downloads.records.value
            val scan = System.currentTimeMillis()
            database.execSQL("UPDATE scan_state SET ready=0")
            for (item in saved.values) {
                if (item.status != DownloadStatus.COMPLETE || item.plan?.progressive != true || item.bytes <= 0) continue
                process(database, Source(item.track, "${item.addedAt}:${item.bytes}:${item.plan?.representation}", item), scan)
            }
            var offset = 0
            while (true) {
                val page = local.tracks("", "", "", "Modified", PAGE_SIZE, offset)
                if (page.isEmpty()) break
                for (entry in page) {
                    if (entry.size <= 0 || entry.fileName.endsWith(".dsf", true) || entry.fileName.endsWith(".dff", true)) continue
                    process(database, Source(entry.track(), "${entry.modified}:${entry.size}:${entry.generation}"), scan)
                }
                offset += page.size
            }
            val currentDownloads = downloads.records.value
            if (startedRevision != local.revision.value ||
                saved !== currentDownloads && completedDownloads(saved) != completedDownloads(currentDownloads)) {
                return@withLock false
            }
            database.inTransaction {
                database.execSQL("DELETE FROM recording WHERE seen != ?", arrayOf(scan))
                database.execSQL("UPDATE scan_state SET ready=1")
            }
            Snapshot.store(startedRevision, currentDownloads)
            true
        }
    }

    private fun completedDownloads(records: Map<String, DownloadRecord>) =
        records.values.filter { it.status == DownloadStatus.COMPLETE }

    private suspend fun process(database: SQLiteDatabase, source: Source, scan: Long) {
        currentCoroutineContext().ensureActive()
        val id = source.track.id
        database.execSQL(
            "INSERT OR IGNORE INTO recording (track, stamp, seen) VALUES (?, ?, ?)", arrayOf<Any>(id, source.stamp, scan)
        )
        val previous = database.rawQuery("SELECT id, stamp, status, retry, attempts FROM recording WHERE track=?", arrayOf(id))
            .use { cursor ->
                check(cursor.moveToFirst())
                RecordingState(cursor.getLong(0), cursor.getString(1), cursor.getInt(2), cursor.getLong(3), cursor.getInt(4))
            }
        if (previous.stamp != source.stamp) {
            database.inTransaction {
                database.execSQL("DELETE FROM feature WHERE recording=?", arrayOf(previous.id))
                database.execSQL("UPDATE recording SET stamp=?, status=0, retry=0, attempts=0 WHERE id=?",
                    arrayOf<Any>(source.stamp, previous.id))
            }
        }
        database.execSQL("UPDATE recording SET seen=? WHERE id=?", arrayOf(scan, previous.id))
        if (previous.stamp == source.stamp && (previous.status == 1 || previous.retry > scan)) return

        awaitResources()
        try {
            val completed = analyze(source) { start, pcm ->
                currentCoroutineContext().ensureActive()
                if (!database.exists("SELECT 1 FROM feature WHERE recording=? AND start=?", previous.id.toString(), start.toString())) {
                    awaitResources()
                    val (hashes, contour) = withContext(AppDispatchers.CpuBounded) {
                        checkNotNull(EchoNative.landmarks(pcm)) to (EchoNative.melody(pcm) ?: FloatArray(0))
                    }
                    val melody = if (contour.isNotEmpty()) (EchoNative.melodyKeys(contour, false) ?: LongArray(0)) else LongArray(0)
                    database.writeWindow(previous.id, start, hashes, contour, melody)
                }
            }
            if (!completed) throw IOException("Recording is unavailable to the Echo decoder")
            database.execSQL("UPDATE recording SET status=1, retry=0, attempts=0 WHERE id=?", arrayOf(previous.id))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val attempts = if (previous.stamp == source.stamp) minOf(previous.attempts + 1, 6) else 1
            val retry = System.currentTimeMillis() + (5L * 60 * 1_000 shl (attempts - 1))
            database.execSQL("UPDATE recording SET retry=?, attempts=? WHERE id=?", arrayOf<Any>(retry, attempts, previous.id))
        }
    }

    private data class RecordingState(val id: Long, val stamp: String, val status: Int, val retry: Long, val attempts: Int)

    private suspend fun awaitResources() {
        BackgroundWorkCoordinator.awaitOptionalBatch()
        while ((app as? XtremeMusicApp)?.localDigestPlaybackActive() == true ||
            app.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true || EchoIndexWorker.listening.get() > 0) {
            delay(1_000)
        }
    }

    private suspend fun analyze(source: Source, accept: suspend (Long, ShortArray) -> Unit): Boolean {
        val saved = source.download
        if (saved == null) {
            val uri = local.resolve(source.track)?.audioUrl?.let(Uri::parse) ?: return false
            if (uri.scheme != "content") return false
            return readEchoWindows(accept) { setDataSource(app, uri, null) }
        }
        val plan = saved.plan ?: return false
        val id = source.track.id
        if (!downloads.retainCache(id, saved)) return false
        try {
            val factory = downloads.dataSource(id, progressive = true)
            EchoDownloadReader(factory, Uri.parse(plan.uri), saved.bytes).use { reader ->
                return readEchoWindows(accept) { setDataSource(reader) }
            }
        } finally {
            downloads.releaseOwner(id)
        }
    }

    suspend fun find(pcm: ShortArray, melody: FloatArray? = null, searchAcoustic: Boolean = true): EchoIndexResult = withContext(AppDispatchers.Io) {
        val database = db
        val known = database.exists("SELECT 1 FROM recording WHERE status=1 LIMIT 1")
        val complete = database.exists("SELECT 1 FROM scan_state WHERE ready=1") &&
            !database.exists("SELECT 1 FROM recording WHERE status=0 LIMIT 1") &&
            Snapshot.matches(local.revision.value, downloads.records.value)
        if (!known || !EchoNative.available) return@withContext EchoIndexResult(EchoMatches(emptyList(), false), false, complete)
        val fingerprintHits = if (searchAcoustic) {
            val landmarks = withContext(AppDispatchers.CpuBounded) { EchoNative.landmarks(pcm) ?: LongArray(0) }
            database.acousticCandidates(landmarks)
        } else emptyList()
        val found = fingerprintHits.mapNotNull { currentTrack(it) }
        if (found.isNotEmpty()) {
            val tracks = uniqueEchoTracks(found)
            val unchanged = complete && Snapshot.matches(local.revision.value, downloads.records.value) &&
                database.exists("SELECT 1 FROM scan_state WHERE ready=1")
            return@withContext EchoIndexResult(EchoMatches(tracks, unchanged && tracks.size == 1), true, unchanged)
        }

        val melodyHits = if (melody == null || melody.isEmpty()) emptyList() else database.melodyCandidates(melody)
        val tracks = uniqueEchoTracks(melodyHits.mapNotNull { currentTrack(it) })
        EchoIndexResult(EchoMatches(tracks, false), true, complete)
    }

    private suspend fun currentTrack(candidate: EchoIndexCandidate): MusicTrack? {
        val id = candidate.id
        if (isLocalRecording(id)) {
            if (local.echoRecordingStamp(id) != candidate.stamp) return null
            return local.resolve(MusicTrack(id, "", "", "", 0L, "", "", source = "LOCAL"))
        }
        downloads.loadLedger()
        val record = downloads.records.value[id] ?: return null
        if (record.status != DownloadStatus.COMPLETE || "${record.addedAt}:${record.bytes}:${record.plan?.representation}" != candidate.stamp)
            return null
        return downloads.localTrack(record.track)
    }

    private object Snapshot {
        @Volatile private var current: Pair<Long, Map<String, DownloadRecord>>? = null
        fun store(revision: Long, downloads: Map<String, DownloadRecord>) { current = revision to downloads }
        fun matches(revision: Long, downloads: Map<String, DownloadRecord>): Boolean =
            current?.let { it.first == revision && it.second === downloads } == true
    }

    companion object {
        private const val PAGE_SIZE = 128
        private const val INDEX_WORK = "wavtape-echo-reference-index-v2"
        private val indexLock = Mutex()
        private var database: EchoIndexDatabase? = null
    }
}

class EchoIndexWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        if (!EchoStorage(applicationContext).hasConsent()) return Result.success()
        return try {
            val finished = withTimeoutOrNull(8 * 60 * 1_000L) {
                BackgroundWorkCoordinator.maintenance { EchoReferenceIndex(applicationContext).update() }
            }
            if (finished == true) Result.success() else Result.retry()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object { internal val listening = AtomicInteger() }
}

/** MediaExtractor can seek the saved cache without a network upstream or a temporary audio file. */
private class EchoDownloadReader(private val factory: DataSource.Factory, private val uri: Uri,
    private val bytes: Long) : MediaDataSource() {
    private var cursor = 0L
    private var source: DataSource? = null
    override fun getSize(): Long = bytes

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position !in 0 until bytes) return -1
        if (source == null || cursor != position) {
            close()
            val reader = factory.createDataSource()
            try {
                reader.open(DataSpec.Builder().setUri(uri).setPosition(position).build())
            } catch (failure: Exception) {
                runCatching { reader.close() }
                throw failure
            }
            source = reader
            cursor = position
        }
        val sizeRead = checkNotNull(source).read(buffer, offset, minOf(size.toLong(), bytes - position).toInt())
        if (sizeRead > 0) cursor += sizeRead
        return sizeRead
    }

    @Synchronized
    override fun close() {
        val reader = source
        source = null
        reader?.close()
    }
}
