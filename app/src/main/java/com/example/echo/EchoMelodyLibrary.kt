package com.example.echo

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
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
import java.security.MessageDigest

private const val MAX_LIBRARY_BYTES = 256L * 1024 * 1024
private val digestFormat = Regex("[0-9a-f]{64}")

/** Import the upstream MFMELODY format, without assuming rights to any published dataset. */
internal class EchoMelodyLibrary(context: Context) {
    private val app = context.applicationContext
    private val root = File(app.noBackupFilesDir, "echo-melodies")
    private val active = AtomicFile(File(root, "active.json"))

    suspend fun installedVersion(): String? = withContext(AppDispatchers.Io) {
        lock.withLock { readState()?.version }
    }

    suspend fun import(uri: Uri, onProgress: (Int?) -> Unit): String = withContext(AppDispatchers.Io) {
        if (!EchoNative.available || uri.scheme != "content") throw IOException("Unsupported melody library")
        lock.withLock {
            if (!root.isDirectory && !root.mkdirs()) throw IOException("Cannot create melody library")
            val length = app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
                ?.takeIf { it >= 0 }
            if (length != null && length !in 256..MAX_LIBRARY_BYTES) throw IOException("Invalid melody library size")
            val staged = File(root, "import.part")
            try {
                val copy = app.contentResolver.openInputStream(uri) ?: throw IOException("Cannot read melody library")
                val digest = MessageDigest.getInstance("SHA-256")
                var count = 0L
                copy.buffered().use { input ->
                    staged.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var previous = -1
                        onProgress(null)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            count += read
                            if (count > MAX_LIBRARY_BYTES) throw IOException("Melody library is too large")
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                            if (length != null && length > 0) {
                                val percent = (count * 100 / length).toInt().coerceIn(0, 100)
                                if (percent != previous) { onProgress(percent); previous = percent }
                            }
                        }
                        output.fd.sync()
                    }
                }
                if (length != null && count != length) throw IOException("Melody library copy was incomplete")
                val version = EchoNative.databaseVersion(staged.absolutePath)?.takeIf { it.isNotBlank() && it.length <= 128 }
                    ?: throw IOException("Unsupported melody library format")
                val hash = digest.digest().hex()
                currentCoroutineContext().ensureActive()
                val destination = File(root, "$hash.mfi")
                if (!staged.renameTo(destination)) throw IOException("Cannot install melody library")
                val value = JSONObject().put("sha256", hash).put("bytes", count).put("version", version)
                val manifest = active.startWrite()
                try {
                    manifest.write(value.toString().toByteArray(Charsets.UTF_8))
                    active.finishWrite(manifest)
                } catch (failure: IOException) {
                    active.failWrite(manifest)
                    throw failure
                }
                verified = Verified(destination.path, count, destination.lastModified(), true)
                root.listFiles()?.filter { it != destination && it.extension == "mfi" }?.forEach(File::delete)
                version
            } finally {
                staged.delete()
            }
        }
    }

    suspend fun remove() = withContext(AppDispatchers.Io) {
        lock.withLock {
            active.delete()
            root.listFiles()?.filter { it.extension == "mfi" || it.name == "import.part" }?.forEach(File::delete)
            verified = null
        }
    }

    suspend fun recognize(melody: FloatArray): EchoCatalogueResult {
        if (!EchoNative.available) return EchoCatalogueResult.Empty
        val rows = withContext(AppDispatchers.Io) {
            lock.withLock {
                val state = readState() ?: return@withLock null
                val path = File(root, "${state.hash}.mfi")
                if (path.length() != state.bytes) return@withLock JSONArray()
                val stamp = Verified(path.path, state.bytes, path.lastModified(), true)
                val cached = verified
                if (cached?.copy(valid = true) == stamp) {
                    if (!cached.valid) return@withLock JSONArray()
                } else {
                    val valid = path.sha256() == state.hash
                    verified = stamp.copy(valid = valid)
                    if (!valid) return@withLock JSONArray()
                }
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

    private fun readState(): Library? = runCatching {
        val bytes = active.openRead().use { input ->
            val buffer = ByteArray(1025)
            val count = input.read(buffer)
            if (count !in 1..1024) return null
            String(buffer, 0, count, Charsets.UTF_8)
        }
        val json = JSONObject(bytes)
        val digest = json.getString("sha256").takeIf(digestFormat::matches) ?: return null
        val length = json.getLong("bytes").takeIf { it in 256..MAX_LIBRARY_BYTES } ?: return null
        Library(digest, length, json.getString("version"))
    }.getOrNull()

    private suspend fun File.sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().hex()
    }

    private companion object {
        val lock = Mutex()
        var verified: Verified? = null
    }
}

private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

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
