package com.example.echo

import android.content.Context
import android.media.MediaDataSource
import android.net.Uri
import android.util.AtomicFile
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.example.data.local.LocalMusicCatalog
import com.example.data.model.MusicTrack
import com.example.data.model.isLocalRecording
import com.example.downloads.DownloadRecord
import com.example.downloads.DownloadStatus
import com.example.downloads.OfflineDownloads
import com.example.downloads.downloadKey
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

private const val INDEX_VERSION = 1
private const val INDEX_LIMIT = 24L * 1024 * 1024
private const val CACHE_FILE_LIMIT = 384 * 1024L
private const val TRACK_LIMIT = 96

internal class EchoReferenceIndex(context: Context) {
    private val app = context.applicationContext
    private val directory = File(app.noBackupFilesDir, "echo-index")
    private val local by lazy { LocalMusicCatalog.get(app) }
    private val downloads by lazy { OfflineDownloads.get(app) }

    private data class Source(val track: MusicTrack, val stamp: String, val download: DownloadRecord? = null)

    suspend fun prepare(onReferences: (List<EchoReference>) -> Unit) = withContext(AppDispatchers.Io) {
        indexLock.withLock {
            val sources = sources()
            val ready = ArrayList<EchoReference>()
            val missing = ArrayList<Source>()
            for (source in sources) {
                currentCoroutineContext().ensureActive()
                val features = read(source)
                if (features != null) ready += EchoReference(source.track, features)
                else missing += source
            }
            onReferences(ready.toList())
            for (source in missing) {
                currentCoroutineContext().ensureActive()
                val features = withTimeoutOrNull(4_000L) { analyze(source) }
                if (features != null) {
                    runCatching { write(source, features) }
                    ready += EchoReference(source.track, features)
                    onReferences(ready.toList())
                }
            }
        }
    }

    private suspend fun sources(): List<Source> {
        downloads.loadLedger()
        val saved = downloads.records.value.values.asSequence()
            .filter { it.status == DownloadStatus.COMPLETE && it.plan?.progressive == true && it.bytes > 0 }
            .sortedByDescending { it.addedAt }
            .take(TRACK_LIMIT / 2)
            .map { Source(it.track, "${it.addedAt}:${it.bytes}:${it.plan?.representation}", it) }.toList()
        val files = local.tracks("", "", "", "Modified", TRACK_LIMIT - saved.size, 0)
            .filter { it.size > 0 && !it.fileName.endsWith(".dsf", true) && !it.fileName.endsWith(".dff", true) }
            .map { Source(it.track(), "${it.modified}:${it.size}:${it.generation}") }
        return buildList {
            for (i in 0 until maxOf(saved.size, files.size)) {
                saved.getOrNull(i)?.let(::add)
                files.getOrNull(i)?.let(::add)
            }
        }
    }

    suspend fun playable(track: MusicTrack, requireOffline: Boolean = false): MusicTrack? = when {
        isLocalRecording(track.id) -> local.resolve(track)
        track.source.equals("LOCAL", ignoreCase = true) -> null
        requireOffline -> downloads.localTrack(track)
        else -> downloads.localTrack(track) ?: track
    }

    private suspend fun analyze(source: Source): EchoFeatures? {
        return try {
            val saved = source.download
            val features = if (saved == null) {
                val uri = local.resolve(source.track)?.audioUrl?.let(Uri::parse) ?: return null
                if (uri.scheme != "content") return null
                readEchoFeatures { setDataSource(app, uri, null) }
            } else {
                val plan = saved.plan ?: return null
                val id = source.track.id
                if (!downloads.retainCache(id, saved)) return null
                try {
                    val factory = downloads.dataSource(id, progressive = true)
                    EchoDownloadReader(factory, Uri.parse(plan.uri), saved.bytes).use { reader ->
                        readEchoFeatures { setDataSource(reader) }
                    }
                } finally {
                    downloads.releaseOwner(id)
                }
            }
            features?.takeIf { it.landmarks.size >= 48 || it.notes.size >= 7 }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Missing, inaccessible and unsupported sources stay outside the index.
            null
        }
    }

    private fun file(source: Source) = AtomicFile(File(directory, downloadKey(source.track.id)))
    private fun read(source: Source): EchoFeatures? = try {
        val file = file(source)
        if (file.baseFile.length() > CACHE_FILE_LIMIT) null else
            DataInputStream(file.openRead().buffered()).use { input ->
                readEchoFeatures(input, source.stamp)?.also { file.baseFile.setLastModified(System.currentTimeMillis()) }
            }
    } catch (_: IOException) {
        null
    }

    private fun write(source: Source, features: EchoFeatures) {
        if (!directory.isDirectory && !directory.mkdirs()) return
        val target = file(source)
        val output = target.startWrite()
        try {
            val data = DataOutputStream(output.buffered())
            writeEchoFeatures(data, source.stamp, features)
            data.flush()
            target.finishWrite(output)
        } catch (failure: IOException) {
            target.failWrite(output)
            throw failure
        }
        val files = directory.listFiles()?.filter { it.isFile && it.name.length == 64 }.orEmpty()
        var bytes = files.sumOf(File::length)
        for (file in files.sortedBy(File::lastModified)) {
            if (bytes <= INDEX_LIMIT) break
            val size = file.length()
            if (file.delete()) bytes -= size
        }
    }

    private companion object { val indexLock = Mutex() }
}

internal fun readEchoFeatures(input: DataInputStream, stamp: String): EchoFeatures? {
    if (input.readInt() != INDEX_VERSION || input.readUTF() != stamp) return null
    val frames = input.readInt().takeIf { it in 1..ECHO_REFERENCE_FRAMES } ?: return null
    val count = input.readInt().takeIf { it in 0..frames * 21 } ?: return null
    var previous = 0L
    val landmarks = LongArray(count) {
        val value = input.readLong()
        if (value < previous || value ushr 30 != 0L || (value.toInt() and 0x7ff) >= frames) return null
        previous = value
        value
    }
    val noteCount = input.readInt().takeIf { it in 0..minOf(300, frames / 2) } ?: return null
    val notes = List(noteCount) {
        val pitch = input.readFloat().takeIf { it in 20f..115f } ?: return null
        val length = input.readInt().takeIf { it in 2..frames } ?: return null
        EchoNote(pitch, length)
    }
    if (notes.sumOf(EchoNote::frames) > frames || input.read() != -1) return null
    return EchoFeatures(landmarks, notes, frames)
}

internal fun writeEchoFeatures(output: DataOutputStream, stamp: String, features: EchoFeatures) {
    output.writeInt(INDEX_VERSION)
    output.writeUTF(stamp)
    output.writeInt(features.frames)
    output.writeInt(features.landmarks.size)
    features.landmarks.forEach(output::writeLong)
    output.writeInt(features.notes.size)
    for (note in features.notes) {
        output.writeFloat(note.pitch)
        output.writeInt(note.frames)
    }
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
