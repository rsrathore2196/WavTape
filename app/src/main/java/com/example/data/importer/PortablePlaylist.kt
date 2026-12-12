package com.example.data.importer

import android.content.Context
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import com.example.data.local.PlaylistWithTracks
import com.example.data.local.SmartRules
import com.example.data.model.MusicTrack
import com.example.data.model.isLocalAudioFile
import com.example.data.remote.ArchiveFileKey
import com.example.data.remote.InternetArchiveApiService
import com.example.data.remote.OnlineMusicApiService
import com.example.data.repository.RecordingIdentity
import com.example.performance.AppDispatchers
import com.example.playback.NetworkQualityMonitor
import com.example.ui.util.PublicTrackLink
import com.example.ui.util.WAVTAPE_DOWNLOAD
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

internal const val WAVTAPE_PLAYLIST_MIME = "application/vnd.wavtape.playlist+json"
private const val MAX_FILE_BYTES = 2 * 1024 * 1024
private const val MAX_TRACKS = 1_000
private val catalogueId = Regex("(?:yt_[a-zA-Z0-9_-]{11}|online_[a-zA-Z0-9_-]{1,64})")
private val artworkHosts = setOf("i.ytimg.com", "lh3.googleusercontent.com", "img.saavncdn.com", "c.saavncdn.com")
private val privateReference = Regex("(?i)(?:[a-z][a-z0-9+.-]*://|(?:^|\\s)/(?:data|storage|sdcard|mnt|home)/)")

internal data class PortableTrack(val id: String, val title: String, val artist: String, val album: String,
    val duration: Long, val isrc: String, val artwork: String) {
    fun metadata() = MusicTrack(id, title, artist, album, duration, artwork, "", isrc = isrc)
}

internal const val PENDING_PLAYLIST_SOURCE = "PLAYLIST_IMPORT_PENDING"

internal fun MusicTrack.pendingPortableTrack(): PortableTrack? {
    if (source != PENDING_PLAYLIST_SOURCE || !id.startsWith("pending-playlist-")) return null
    val identifier = id.substringAfter(':', "")
    if (identifier.isNotEmpty() && !identifier.matches(catalogueId) &&
        ArchiveFileKey.fromId(identifier)?.playableContainer != true) return null
    return PortableTrack(identifier, clean(title, 240).ifBlank { "Track" }, clean(artist, 240), clean(album, 240),
        durationMs.coerceIn(0, 86_400_000), RecordingIdentity.isrc(isrc).orEmpty(), portableCover(coverUrl))
}

internal fun PortableTrack.pendingTrack(): MusicTrack =
    metadata().copy(id = "pending-playlist-${java.util.UUID.randomUUID()}:$id", source = PENDING_PLAYLIST_SOURCE)

internal data class PortablePlaylist(val title: String, val description: String, val artwork: String,
    val tracks: List<PortableTrack>, val rules: SmartRules?) {
    init {
        require(title.isNotBlank() && tracks.size <= MAX_TRACKS)
    }

    fun encode(): String = JSONObject().put("format", "wavtape-playlist").put("version", 1)
        .put("title", title).put("description", description).put("artwork", artwork)
        .put("tracks", JSONArray(tracks.map { track ->
            JSONObject().put("id", track.id).put("title", track.title).put("artist", track.artist)
                .put("album", track.album).put("durationMs", track.duration).put("isrc", track.isrc)
                .put("artwork", track.artwork)
        })).apply { rules?.let { put("rules", JSONObject(it.encode())) } }.toString().also {
            require(it.toByteArray().size <= MAX_FILE_BYTES) { "Playlist file is larger than 2 MiB" }
        }

    fun readable(): String = buildString {
        appendLine(title)
        if (description.isNotEmpty()) appendLine(description)
        appendLine()
        tracks.forEach { track ->
            appendLine(listOf(track.title, track.artist).filter(String::isNotBlank).joinToString(" — "))
        }
        appendLine()
        appendLine("Download WavTape:")
        append(WAVTAPE_DOWNLOAD)
    }

    suspend fun resolve(context: Context, onProgress: (Int) -> Unit): List<MusicTrack?> =
        resolveOccurrences(tracks, onProgress) { resolveTrack(context, it) }

    companion object {
        internal suspend fun resolveOccurrences(tracks: List<PortableTrack>, onProgress: (Int) -> Unit,
            resolve: suspend (PortableTrack) -> MusicTrack?): List<MusicTrack?> = withContext(AppDispatchers.Imports) {
            val resolved = HashMap<PortableTrack, MusicTrack?>()
            val occurrences = tracks.groupingBy { it }.eachCount()
            val distinct = occurrences.keys.toList()
            var complete = 0
            withTimeoutOrNull(60_000L) {
                for (group in distinct.chunked(3)) {
                    ensureActive()
                    coroutineScope {
                        group.map { track ->
                            async { track to withTimeoutOrNull(12_000) { resolve(track) } }
                        }.awaitAll().forEach { (track, result) -> resolved[track] = result }
                    }
                    complete += group.sumOf(occurrences::getValue)
                    onProgress(complete)
                }
            }
            tracks.map { resolved[it] }
        }

    private suspend fun resolveTrack(context: Context, track: PortableTrack): MusicTrack? {
        return try {
            val exact = when {
                track.id.startsWith("yt_") -> PublicTrackLink.YouTube(track.id.removePrefix("yt_")).resolve(context)
                track.id.startsWith("online_") -> OnlineMusicApiService.fetchSongDetails(track.id.removePrefix("online_"))
                track.id.startsWith("ia_") -> verifiedArchiveTrack(context, track)
                else -> null
            }
            fun safeReference(match: MusicTrack) = match.copy(
                audioUrl = when {
                    match.id.startsWith("online_") -> com.example.service.catalogRecordingReference(match.id).toString()
                    match.id.startsWith("ia_") -> ArchiveFileKey.fromId(match.id)?.url?.toString().orEmpty()
                    else -> ""
                },
                coverUrl = portableCover(match.coverUrl).ifBlank { track.artwork },
                qualityBadge = "", isLossless = false
            )
            if (exact != null && exact.id == track.id && !exact.isLocalAudioFile()) return safeReference(exact)
            if (track.artist.isBlank()) return null
            if (track.id.isBlank() && track.duration > 0L && track.album.isNotBlank()) {
                val catalogue = com.example.data.local.LocalMusicCatalog.get(context)
                val candidates = catalogue.tracks(track.title, "", "", "Auto", 48, 0)
                    .map { it.track() }.filter { candidate ->
                        RecordingIdentity.same(track.metadata(), candidate, requireDuration = true, requireAlbum = true)
                    }.take(2)
                candidates.singleOrNull()?.let { local -> catalogue.resolve(local)?.let { return it } }
            }
            val match = PlaylistImportEngine.matchSingleTrack(ImportedTrackMeta(track.title, track.artist, track.album,
                track.duration, "WavTape"))
            match.matchedTrack?.takeIf { candidate ->
                match.matchStatus == MatchStatus.EXACT_MATCH && candidate.id.matches(catalogueId) &&
                    RecordingIdentity.same(track.metadata(), candidate, requireDuration = false)
            }?.let(::safeReference)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
    }

        fun from(playlist: PlaylistWithTracks, rules: SmartRules?, includeSnapshot: Boolean): PortablePlaylist {
            val original = playlist.displayTracks
            require(!includeSnapshot || original.size <= MAX_TRACKS) { "Playlist files support up to 1,000 tracks" }
            val tracks = if (!includeSnapshot) emptyList() else original.map { track ->
                track.pendingPortableTrack()?.let { return@map it }
                val local = track.isLocalAudioFile()
                val identifier = track.id.takeIf { id -> !local && (id.matches(catalogueId) || publicArchiveKey(track) != null) }.orEmpty()
                PortableTrack(identifier,
                    clean(track.fullTitle, 240).ifBlank { "Track" }, clean(track.artist, 240), clean(track.album, 240),
                    track.durationMs.coerceIn(0, 86_400_000), RecordingIdentity.isrc(track.isrc).orEmpty(),
                    if (local) "" else portableCover(track.coverUrl))
            }
            val safeRules = rules?.let { SmartRules.decode(it.encode()) }
                ?.also { ruleSet -> require(ruleSet.conditions.none { privateReference.containsMatchIn(it.value) }) }
            return PortablePlaylist(clean(playlist.playlist.title, 240).ifBlank { "WavTape playlist" },
                clean(playlist.playlist.description, 1000), portableCover(playlist.playlist.coverUrl), tracks, safeRules)
        }

        fun read(input: InputStream): PortablePlaylist {
            val bytes = input.readNBytesCompat(MAX_FILE_BYTES + 1)
            require(bytes.size <= MAX_FILE_BYTES) { "Playlist file is larger than 2 MiB" }
            val decoded = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            validateJsonDepth(decoded)
            val parser = org.json.JSONTokener(decoded)
            val root = parser.nextValue() as? JSONObject ?: throw IllegalArgumentException("Invalid WavTape playlist")
            require(parser.nextClean() == '\u0000' && root.keys().asSequence().all {
                it in setOf("format", "version", "title", "description", "artwork", "tracks", "rules")
            })
            require(root.optString("format") == "wavtape-playlist" && root.opt("version") == 1) { "Unsupported WavTape playlist file" }
            val rows = root.getJSONArray("tracks")
            require(rows.length() <= MAX_TRACKS) { "Playlist file contains more than 1,000 tracks" }
            fun JSONObject.display(key: String, max: Int): String {
                val value = if (has(key)) requireNotNull(opt(key) as? String) else ""
                require(value.length <= max && !privateReference.containsMatchIn(value))
                return clean(value, max)
            }
            val rules = root.optJSONObject("rules")?.let { requireNotNull(SmartRules.decode(it.toString())) }
            require(!root.has("rules") || rules != null)
            require(rules?.conditions?.none { privateReference.containsMatchIn(it.value) } != false)
            val tracks = List(rows.length()) { index ->
                val track = rows.getJSONObject(index)
                require(track.keys().asSequence().all { it in setOf("id", "title", "artist", "album", "durationMs", "isrc", "artwork") })
                val id = track.display("id", 1_228)
                require(id.isEmpty() || id.matches(catalogueId) || ArchiveFileKey.fromId(id)?.playableContainer == true)
                val title = track.display("title", 240)
                require(title.isNotBlank())
                val duration = when (val value = track.opt("durationMs")) {
                    null -> 0L
                    is Int -> value.toLong()
                    is Long -> value
                    else -> throw IllegalArgumentException("Invalid recording duration")
                }
                require(duration in 0..86_400_000)
                PortableTrack(id, title, track.display("artist", 240), track.display("album", 240),
                    duration, RecordingIdentity.isrc(track.optString("isrc")).orEmpty(), portableCover(track.optString("artwork")))
            }
            return PortablePlaylist(root.display("title", 240), root.display("description", 1_000),
                portableCover(root.optString("artwork")), tracks, rules)
        }
    }
}

private fun validateJsonDepth(document: String) = JsonReader(StringReader(document)).use { reader ->
    var depth = 0
    while (true) when (reader.peek()) {
        JsonToken.BEGIN_ARRAY -> { require(++depth <= 8); reader.beginArray() }
        JsonToken.BEGIN_OBJECT -> { require(++depth <= 8); reader.beginObject() }
        JsonToken.END_ARRAY -> { reader.endArray(); depth-- }
        JsonToken.END_OBJECT -> { reader.endObject(); depth-- }
        JsonToken.NAME -> reader.nextName()
        JsonToken.END_DOCUMENT -> return@use
        else -> reader.skipValue()
    }
}

private fun publicArchiveKey(track: MusicTrack): ArchiveFileKey? {
    if (track.isLocalAudioFile() || privateReference.containsMatchIn(track.id)) return null
    val address = track.audioUrl.toHttpUrlOrNull()?.takeIf { it.query == null && it.fragment == null } ?: return null
    return ArchiveFileKey.nativeTransport(address.toString())?.takeIf { it.playableContainer && it.id == track.id }
}

private suspend fun verifiedArchiveTrack(context: Context, track: PortableTrack): MusicTrack? {
    val key = ArchiveFileKey.fromId(track.id) ?: return null
    com.example.data.local.OtherSettingsPreferences.loadPlaybackSources(context)
    val monitor = NetworkQualityMonitor.getInstance(context)
    val initial = monitor.sourcePolicySnapshot()
    if (!initial.allowsArchive) return null
    return InternetArchiveApiService.verifyDirectRecording(track.metadata().copy(audioUrl = key.url.toString()), initial.key) {
        monitor.sourcePolicySnapshot().let { it.allowsArchive && it.key == initial.key }
    }
}

internal fun portableCover(raw: String): String {
    val url = raw.takeIf { it.length <= 1_024 }?.toHttpUrlOrNull() ?: return ""
    if (!url.isHttps || url.port != 443 || url.host !in artworkHosts || url.username.isNotEmpty() || url.password.isNotEmpty()) return ""
    return url.newBuilder().query(null).fragment(null).build().toString()
}

internal fun portableM3u(tracks: List<MusicTrack>): String? {
    val rows = tracks.mapNotNull { track ->
        val key = publicArchiveKey(track) ?: return@mapNotNull null
        if (com.example.data.remote.ArchiveFileEvidence.fresh(key) == null) return@mapNotNull null
        "#EXTINF:${track.durationMs / 1000},${clean(track.artist, 240)} - ${clean(track.fullTitle, 240)}\n${key.url}"
    }
    return rows.takeIf { it.isNotEmpty() }?.joinToString("\n", prefix = "#EXTM3U\n", postfix = "\n")
}

private fun clean(text: String, limit: Int): String =
    text.takeIf { !privateReference.containsMatchIn(it) }.orEmpty().filterNot(Char::isISOControl).trim().take(limit)

private fun InputStream.readNBytesCompat(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (output.size() < limit) {
        val count = read(buffer, 0, minOf(limit - output.size(), buffer.size))
        if (count < 0) break
        if (count == 0) throw java.io.IOException("Could not read playlist")
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

internal suspend fun readPortablePlaylist(context: Context, uri: Uri): PortablePlaylist = runInterruptible(AppDispatchers.Io) {
    require(uri.scheme == "content")
    requireNotNull(context.contentResolver.openInputStream(uri)).use(PortablePlaylist::read)
}


internal fun hasPortablePlaylistName(resolver: android.content.ContentResolver, uri: Uri): Boolean {
    fun isPlaylist(name: String?) = name?.endsWith(".wavtape", ignoreCase = true) == true
    if (isPlaylist(uri.lastPathSegment)) return true
    return runCatching {
        resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { it.moveToFirst() && isPlaylist(it.getString(0)) } ?: false
    }.getOrDefault(false)
}
