package com.example.echo

import android.content.Context
import android.util.AtomicFile
import android.util.LruCache
import com.example.data.model.MusicTrack
import com.example.performance.AppDispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

internal fun echoHistoryAfter(history: List<MusicTrack>, track: MusicTrack): List<MusicTrack> =
    (listOf(track) + history.filterNot { echoSameTrack(it, track) }).take(3)

/** Private local files are deliberately outside Android backup and the exported library backup. */
internal class EchoStorage(context: Context, private val now: () -> Long = System::currentTimeMillis) {
    private val directory = context.noBackupFilesDir
    private val history = AtomicFile(File(directory, "echo-history.json"))
    private val handoff = AtomicFile(File(directory, "echo-handoff"))
    private val consent = AtomicFile(File(directory, "echo-consent"))

    suspend fun history(): List<MusicTrack> = access { readHistory() }

    suspend fun confirm(track: MusicTrack): List<MusicTrack> = access {
        val tracks = echoHistoryAfter(readHistory(), track)
        val json = JSONArray(tracks.map(::trackJson))
        write(history, json.toString())
        tracks
    }

    suspend fun hasConsent(): Boolean = access { read(consent, 16) == "1" }
    suspend fun saveConsent() = access { write(consent, "1") }

    suspend fun hasHandoff(): Boolean = access { readHandoff() != null }

    suspend fun waitingForShare(revision: String, consume: Boolean = false): Boolean = access {
        if (readHandoff() != revision) return@access false
        if (consume) handoff.delete()
        true
    }

    suspend fun beginHandoff(revision: String) = access { write(handoff, "${now()}/$revision") }
    suspend fun endHandoff() = access { handoff.delete() }

    private fun readHandoff(): String? {
        val saved = read(handoff, 100) ?: return null
        val started = saved.substringBefore('/').toLongOrNull() ?: return null
        return saved.substringAfter('/', "").takeIf { it.isNotBlank() && now() - started in 0..600_000L }
    }

    private fun readHistory(): List<MusicTrack> {
        val saved = read(history, 16 * 1024) ?: return emptyList()
        val rows = try { JSONArray(saved) } catch (_: org.json.JSONException) { return emptyList() }
        return (0 until minOf(3, rows.length())).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = row.optString("id")
            val name = row.optString("title")
            if (name.isBlank() || !(id.startsWith("yt_") || id.startsWith("online_"))) return@mapNotNull null
            val credits = row.optJSONArray("credits")
            MusicTrack(id, name, row.optString("artist"), row.optString("album"), row.optLong("duration"),
                imageUrl(row.optString("art")), audioUrl = "", bitrateKbps = 0, qualityBadge = "",
                source = row.optString("source"), isrc = row.optString("isrc"),
                originalProviderTitle = name, primaryArtists = if (credits == null) emptyList() else
                    (0 until minOf(8, credits.length())).map { credits.optString(it) }.filter(String::isNotBlank))
        }
    }

    private fun trackJson(track: MusicTrack) = JSONObject()
        .put("id", track.id.take(100)).put("title", track.fullTitle.take(250)).put("artist", track.artist.take(200))
        .put("album", track.album.take(200)).put("duration", track.durationMs).put("art", imageUrl(track.coverUrl))
        .put("source", track.source.take(45)).put("isrc", track.isrc.take(20))
        .put("credits", JSONArray(track.primaryArtists.take(8).map { it.take(100) }))

    private fun imageUrl(raw: String): String {
        val url = raw.take(1024).toHttpUrlOrNull() ?: return ""
        if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) return ""
        // These are catalogue image references; strip arbitrary query credentials.
        return url.newBuilder().query(null).fragment(null).build().toString()
    }

    private suspend fun <T> access(block: () -> T): T = withContext(AppDispatchers.Io) { lock.withLock { block() } }

    private fun read(file: AtomicFile, limit: Int): String? = try {
        file.openRead().use { input ->
            if (input.available() > limit) null else input.readBytes().toString(Charsets.UTF_8)
        }
    } catch (_: FileNotFoundException) {
        null
    } catch (_: IOException) {
        null
    }

    private fun write(file: AtomicFile, value: String) {
        val output = file.startWrite()
        try {
            output.write(value.toByteArray(Charsets.UTF_8))
            file.finishWrite(output)
        } catch (error: IOException) {
            file.failWrite(output)
            throw error
        }
    }

    private companion object { val lock = Mutex() }
}

/** Keep confirmed exact repeat clips in the process cache. No raw audio or fingerprints go to disk. */
internal class EchoMatchCache {
    private val matches = LruCache<String, MusicTrack>(12)
    fun get(revision: String, fingerprint: String): MusicTrack? = matches.get("$revision/$fingerprint")
    fun put(revision: String, fingerprint: String, track: MusicTrack) = matches.put("$revision/$fingerprint", track)
    fun clear() = matches.evictAll()
}
