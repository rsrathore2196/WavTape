package com.example.echo

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.model.MusicTrack
import com.example.data.remote.AudioRoutingService
import com.example.data.remote.YouTubeMusicApiService
import com.example.data.repository.RecordingIdentity
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.security.MessageDigest

private const val MELODY_WORK = "echo-melody-publisher"
private const val MELODY_REFRESH_MS = 24 * 60 * 60_000L
private val melodyMagic = "MFMELODY".toByteArray(Charsets.US_ASCII)

/** Installs local MFI files or follows a publisher manifest selected by the user. */
internal class EchoMelodyLibrary(context: Context) {
    private val app = context.applicationContext
    private val root = File(app.noBackupFilesDir, "echo-melodies")
    private val active = AtomicFile(File(root, "active.json"))
    private val publisher = AtomicFile(File(root, "publisher.json"))
    private val download = EchoMelodyDownload()

    suspend fun installedVersion(): String? = withContext(AppDispatchers.Io) {
        lock.withLock { readState()?.takeIf { verifiedPath(it) != null }?.version }
    }

    suspend fun hasPublisher() = withContext(AppDispatchers.Io) { publisher.baseFile.isFile }

    suspend fun import(uri: Uri, onProgress: (Int?) -> Unit): String = withContext(AppDispatchers.Io) {
        if (!EchoNative.available || uri.scheme != "content") throw IOException("Unsupported melody library")
        updateLock.withLock {
            if (!root.isDirectory && !root.mkdirs()) throw IOException("Cannot create melody library")
            val length = app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
                ?.takeIf { it >= 0 }
            if (length != null && length !in 1..ECHO_MAX_LIBRARY_BYTES) throw IOException("Invalid melody library size")
            val input = app.contentResolver.openInputStream(uri) ?: throw IOException("Cannot read melody library")
            val approved = input.buffered().use { stream ->
                stream.mark(melodyMagic.size)
                val header = stream.readNBytesCompat(melodyMagic.size)
                stream.reset()
                if (header.contentEquals(melodyMagic)) {
                    val version = copyLocal(stream, length, onProgress)
                    publisher.delete()
                    clearPartials()
                    return@withLock version
                }
                val text = stream.readNBytesCompat(ECHO_MAX_MANIFEST_BYTES.toInt() + 1)
                if (text.size > ECHO_MAX_MANIFEST_BYTES) throw IOException("Invalid publisher manifest size")
                EchoPublisherManifest.parse(text.toString(Charsets.UTF_8).removePrefix("\uFEFF"))
            }
            val existing = readPublisher()
            if (existing?.manifest != approved) {
                savePublisher(Publisher(approved))
                clearPartials(approved)
            }
            // Once a publisher is selected, a later unmetered worker can resume a cancelled transfer.
            try {
                schedule()
            } catch (_: IllegalStateException) {
                // A subsequent Echo session can schedule updates after WorkManager starts.
            }
            val config = checkNotNull(readPublisher())
            if (config.retryAt > System.currentTimeMillis()) throw IOException("Publisher is cooling down")
            try {
                installPublisher(config, onProgress)
            } catch (failure: EchoDownloadDeferred) {
                deferPublisher(failure)
                throw failure
            }
        }
    }

    suspend fun schedule() = withContext(AppDispatchers.Io) {
        if (!publisher.baseFile.isFile) return@withContext
        val manager = WorkManager.getInstance(app)
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()
        manager.enqueueUniqueWork(MELODY_WORK, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<EchoMelodyUpdateWorker>().setConstraints(constraints).build())
        manager.enqueueUniquePeriodicWork("$MELODY_WORK-periodic", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<EchoMelodyUpdateWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(24, TimeUnit.HOURS).setConstraints(constraints).build())
    }

    suspend fun refresh(): Boolean = withContext(AppDispatchers.Io) {
        if (!EchoNative.available) return@withContext true
        updateLock.withLock {
            val now = System.currentTimeMillis()
            val current = readPublisher() ?: return@withLock true
            if (current.retryAt > now) return@withLock false
            try {
                var target = current
                if (current.nextCheck <= now) {
                    val newer = try {
                        download.update(current.manifest)
                    } catch (defer: EchoDownloadDeferred) {
                        throw defer
                    } catch (failure: IOException) {
                        // A separately imported manifest can still point to a valid asset.
                        if (isInstalled(current.manifest)) throw failure
                        null
                    }
                    target = Publisher(newer ?: current.manifest, nextCheck = now + MELODY_REFRESH_MS)
                    savePublisher(target)
                    if (newer != null) clearPartials(newer)
                }
                if (!isInstalled(target.manifest)) installPublisher(target) {}
                true
            } catch (failure: EchoDownloadDeferred) {
                deferPublisher(failure)
                false
            } catch (failure: IOException) {
                false
            } catch (failure: org.json.JSONException) {
                false
            }
        }
    }

    suspend fun remove() = withContext(AppDispatchers.Io) {
        if (publisher.baseFile.isFile) runCatching {
            WorkManager.getInstance(app).apply {
                cancelUniqueWork(MELODY_WORK)
                cancelUniqueWork("$MELODY_WORK-periodic")
            }
        }
        updateLock.withLock {
            publisher.delete()
            lock.withLock {
                active.delete()
                root.listFiles()?.filter { it.extension == "mfi" || it.name == "import.part" }?.forEach(File::delete)
                verified = null
            }
            clearPartials()
        }
    }

    private suspend fun copyLocal(input: InputStream, length: Long?, onProgress: (Int?) -> Unit): String {
        val staged = File(root, "import.part")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            staged.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var previous = -1
                onProgress(null)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val amount = input.read(buffer)
                    if (amount < 0) break
                    bytes += amount
                    if (bytes > ECHO_MAX_LIBRARY_BYTES) throw IOException("Melody library is too large")
                    digest.update(buffer, 0, amount)
                    output.write(buffer, 0, amount)
                    if (length != null && length > 0) {
                        val percent = (bytes * 100 / length).toInt().coerceIn(0, 100)
                        if (percent != previous) {
                            onProgress(percent)
                            previous = percent
                        }
                    }
                }
                output.fd.sync()
            }
            if (length != null && bytes != length) throw IOException("Melody library copy was incomplete")
            return install(staged, digest.digest().echoHex(), bytes)
        } finally {
            staged.delete()
        }
    }

    private suspend fun installPublisher(source: Publisher, onProgress: (Int) -> Unit): String {
        val wanted = source.manifest
        if (isInstalled(wanted)) return wanted.version
        val staged = File(root, "${wanted.sha256}.part")
        val validator = AtomicFile(File(root, "${wanted.sha256}.etag"))
        download.transfer(wanted, staged, validator, onProgress)
        val version = install(staged, wanted.sha256, wanted.bytes, wanted.version)
        validator.delete()
        savePublisher(source.copy(nextCheck = System.currentTimeMillis() + MELODY_REFRESH_MS, retryAt = 0L))
        return version
    }

    private suspend fun isInstalled(manifest: EchoPublisherManifest): Boolean = lock.withLock {
        val state = readState() ?: return@withLock false
        state.hash == manifest.sha256 && state.bytes == manifest.bytes && verifiedPath(state) != null
    }

    private suspend fun install(staged: File, hash: String, bytes: Long, expectedVersion: String? = null): String {
        val version = EchoNative.databaseVersion(staged.absolutePath)?.takeIf { it.isNotBlank() && it.length <= 128 }
            ?: throw IOException("Unsupported melody library format")
        if (expectedVersion != null && expectedVersion != version) throw IOException("Melody library version mismatch")
        currentCoroutineContext().ensureActive()
        lock.withLock {
            val destination = File(root, "$hash.mfi")
            if (!staged.renameTo(destination)) throw IOException("Cannot install melody library")
            active.writeEchoText(JSONObject().put("sha256", hash).put("bytes", bytes).put("version", version).toString())
            verified = Verified(destination.path, bytes, destination.lastModified(), true)
            root.listFiles()?.filter { it != destination && it.extension == "mfi" }?.forEach(File::delete)
        }
        return version
    }

    private data class Publisher(val manifest: EchoPublisherManifest, val nextCheck: Long = 0, val retryAt: Long = 0)

    private fun readPublisher(): Publisher? = runCatching {
        val text = publisher.openRead().use { it.readNBytesCompat(ECHO_MAX_MANIFEST_BYTES.toInt() + 1) }
        if (text.size > ECHO_MAX_MANIFEST_BYTES) return null
        val json = JSONObject(text.toString(Charsets.UTF_8))
        Publisher(EchoPublisherManifest.parse(json.getJSONObject("manifest").toString()),
            json.optLong("next"), json.optLong("retry"))
    }.getOrNull()

    private fun savePublisher(source: Publisher) {
        publisher.writeEchoText(JSONObject().put("manifest", source.manifest.json())
            .put("next", source.nextCheck).put("retry", source.retryAt).toString())
    }

    private fun deferPublisher(failure: EchoDownloadDeferred) {
        val current = readPublisher() ?: return
        val now = System.currentTimeMillis()
        val seconds = failure.seconds.coerceIn(1L, (Long.MAX_VALUE - now) / 1_000L)
        savePublisher(current.copy(retryAt = now + seconds * 1_000))
    }

    private fun clearPartials(keep: EchoPublisherManifest? = null) {
        root.listFiles()?.filter { file ->
            file.extension in setOf("part", "etag") && file.nameWithoutExtension != keep?.sha256
        }?.forEach(File::delete)
    }

    suspend fun recognize(melody: FloatArray): EchoCatalogueResult {
        if (!EchoNative.available) return EchoCatalogueResult.Empty
        val rows = withContext(AppDispatchers.Io) {
            lock.withLock {
                val state = readState() ?: return@withLock null
                val path = verifiedPath(state) ?: return@withLock JSONArray()
                withContext(AppDispatchers.CpuBounded) {
                    val matches = EchoNative.matchDatabase(path.absolutePath, melody)
                    if (matches == null) JSONArray() else JSONArray(matches)
                }
            }
        } ?: return EchoCatalogueResult.Empty
        val candidates = (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            val title = row.optString("title").take(250)
            val artist = row.optString("artist").take(160)
            val score = row.optDouble("score")
            if (title.isBlank() || artist.isBlank() || score !in .55..1.0) null
            else MelodyCandidate(title, artist, row.optString("isrc"), score)
        }.sortedByDescending { it.score }
        val lead = candidates.firstOrNull() ?: return EchoCatalogueResult.Empty
        var failed = false
        val found = ArrayList<MusicTrack>()
        for (candidate in candidates.take(2).takeWhile { it.score >= lead.score - .12 }) {
            when (val result = resolveEchoMelody(candidate)) {
                is EchoCatalogueResult.Found -> found += result.tracks
                EchoCatalogueResult.Failed -> failed = true
                else -> Unit
            }
        }
        return when {
            found.isNotEmpty() -> EchoCatalogueResult.Found(uniqueEchoTracks(found).take(4))
            failed -> EchoCatalogueResult.Failed
            candidates.isNotEmpty() -> EchoCatalogueResult.Failed
            else -> EchoCatalogueResult.Empty
        }
    }

    private data class Library(val hash: String, val bytes: Long, val version: String)
    private data class Verified(val path: String, val size: Long, val modified: Long, val valid: Boolean)

    private suspend fun verifiedPath(state: Library): File? {
        val path = File(root, "${state.hash}.mfi")
        if (path.length() != state.bytes) return null
        val stamp = Verified(path.path, state.bytes, path.lastModified(), true)
        val cached = verified
        if (cached?.copy(valid = true) == stamp) return path.takeIf { cached.valid }
        val matches = try {
            path.echoSha256() == state.hash
        } catch (_: IOException) {
            false
        }
        verified = stamp.copy(valid = matches)
        return path.takeIf { matches }
    }

    private fun readState(): Library? = runCatching {
        val bytes = active.openRead().use { input ->
            val buffer = ByteArray(1025)
            val count = input.read(buffer)
            if (count !in 1..1024) return null
            String(buffer, 0, count, Charsets.UTF_8)
        }
        val json = JSONObject(bytes)
        val digest = json.getString("sha256").takeIf(echoDigest::matches) ?: return null
        val length = json.getLong("bytes").takeIf { it in 256..ECHO_MAX_LIBRARY_BYTES } ?: return null
        Library(digest, length, json.getString("version"))
    }.getOrNull()

    private companion object {
        val lock = Mutex()
        val updateLock = Mutex()
        var verified: Verified? = null
    }
}

internal class EchoMelodyUpdateWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result =
        if (EchoMelodyLibrary(applicationContext).refresh() || runAttemptCount >= 4) Result.success() else Result.retry()
}

internal data class MelodyCandidate(val title: String, val artist: String, val isrc: String, val score: Double)

private suspend fun resolveEchoMelody(candidate: MelodyCandidate): EchoCatalogueResult = withContext(AppDispatchers.Io) {
    val expected = MusicTrack("", candidate.title, candidate.artist, "", 0, "", "", isrc = candidate.isrc)
    val query = "${candidate.title} ${candidate.artist}"
    for (useStandard in listOf(false, true)) {
        val page = try {
            withTimeoutOrNull(4_000L) {
                AudioRoutingService.searchPage(query, standardPage = if (useStandard) 1 else null,
                    fetchYouTube = !useStandard, limit = 10, fetchYouTubeVideos = false,
                    searchYouTube = { text, number, filter ->
                        YouTubeMusicApiService.searchMusicPage(text, number, filter, useInnerTubeX = false)
                    })
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: continue
        val matches = uniqueEchoTracks(page.tracks.filter {
            (it.id.startsWith("yt_") || it.id.startsWith("online_")) && RecordingIdentity.same(expected, it)
        })
        val isrc = RecordingIdentity.isrc(candidate.isrc)
        val exact = if (isrc != null) matches.filter { RecordingIdentity.isrc(it.isrc) == isrc } else emptyList()
        if (exact.isNotEmpty()) return@withContext EchoCatalogueResult.Found(exact.take(1))
        if (matches.size == 1) return@withContext EchoCatalogueResult.Found(matches)
    }
    EchoCatalogueResult.Failed
}
