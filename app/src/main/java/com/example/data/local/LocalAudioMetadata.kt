package com.example.data.local

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DummyTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import com.example.downloads.OfflineArtwork
import com.example.playback.dsd.DsdExtractorsFactory
import com.example.playback.dsd.DsdFormat
import com.example.playback.sourceBitDepth
import java.io.EOFException
import java.io.File
import java.nio.ByteBuffer
import java.io.IOException
import java.security.MessageDigest

@androidx.annotation.OptIn(UnstableApi::class)
internal object LocalAudioMetadata {
    val extensions = listOf("mp3", "aac", "adts", "m4a", "mp4", "flac", "alac", "wav", "wave", "aiff",
        "aif", "aifc", "ogg", "oga", "opus", "dsf", "dff", "dsd", "dst")
    private val artworkLock = Any()
    private val artworkSizes = mutableMapOf<File, Long>()
    private const val ARTWORK_GRACE_MS = 10 * 60 * 1000L
    private const val ARTWORK_LIMIT = 96L * 1024 * 1024
    private const val FINGERPRINT_BLOCK = 24 * 1024

    internal data class Candidate(val uri: Uri, val title: String, val folder: String, val bytes: Long, val modified: Long,
        val generation: Long = 0, val scope: String = "", val added: Long = 0)
    private data class Parsed(val format: Format, val metadata: MediaMetadata, val durationMs: Long)

    fun canonicalUri(context: Context, uri: Uri): Uri {
        val resolver = context.contentResolver
        val media = if (Build.VERSION.SDK_INT >= 31 && uri.authority != MediaStore.AUTHORITY) {
            runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull() ?: uri
        } else uri
        val row = media.lastPathSegment
        return if (media.authority == MediaStore.AUTHORITY && media.pathSegments.size >= 3 && row?.toLongOrNull() != null)
            Uri.withAppendedPath(MediaStore.Files.getContentUri(media.pathSegments.first()), row)
        else runCatching {
            resolver.canonicalize(media) ?: if (DocumentsContract.isDocumentUri(context, media)) {
                DocumentsContract.buildDocumentUri(checkNotNull(media.authority), DocumentsContract.getDocumentId(media))
            } else media
        }.getOrDefault(media)
    }

    fun read(context: Context, candidate: Candidate, seen: Long): LocalAudioEntry? {
        val uri = candidate.uri
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
        val parsed = runCatching { inspect(context, uri) }.getOrNull() ?: return null
        val format = parsed.format
        val dsd = format.sampleMimeType == DsdFormat.MIME
        val codec = when (format.sampleMimeType) {
            DsdFormat.MIME -> format.codecs ?: return null
            MimeTypes.AUDIO_FLAC -> "FLAC"
            MimeTypes.AUDIO_ALAC -> "ALAC"
            MimeTypes.AUDIO_RAW -> format.codecs?.takeIf { it in setOf("AIFF", "AIFC") } ?: "PCM"
            MimeTypes.AUDIO_MPEG -> "MP3"
            MimeTypes.AUDIO_MPEG_L2 -> "MP2"
            MimeTypes.AUDIO_AAC -> "AAC"
            MimeTypes.AUDIO_OPUS -> "Opus"
            MimeTypes.AUDIO_VORBIS -> "Vorbis"
            else -> return null
        }
        val canonical = canonicalUri(context, uri)
        val canonicalKey = hash(canonical.toString().toByteArray(Charsets.UTF_8))
        val id = (if (dsd) "local-dsd-" else "local-audio-") + canonicalKey
        val tags = parsed.metadata
        fun label(raw: CharSequence?): String = raw?.toString()?.take(500)?.filterNot(Char::isISOControl)?.trim().orEmpty()
        val indexed = mediaStoreTags(context, canonical)
        val title = label(tags.title).ifBlank { label(indexed["title"]) }
            .ifBlank { label(candidate.title.substringBeforeLast('.')) }.ifBlank { codec }
        val artist = label(tags.artist).ifBlank { label(indexed["artist"]) }
        val album = label(tags.albumTitle).ifBlank { label(indexed["album"]) }
        val albumArtist = label(tags.albumArtist).ifBlank { label(indexed["album_artist"]) }
        val genre = label(tags.genre).ifBlank { label(indexed["genre"]) }
        val track = indexed["track"]?.toIntOrNull()?.takeIf { it > 0 }
        val nonMusic = nonMusicFolders.any { name ->
            candidate.folder.split('/').any { it.equals(name, ignoreCase = true) }
        } || listOf("is_ringtone", "is_alarm", "is_notification", "is_podcast", "is_audiobook")
            .any { indexed[it] == "1" }
        return LocalAudioEntry(id, uri.toString(), candidate.title, candidate.folder, candidate.bytes, candidate.modified,
            candidate.generation, seen, true, title, artist, album, albumArtist, genre,
            tags.recordingYear ?: tags.releaseYear ?: indexed["year"]?.toIntOrNull() ?: 0,
            tags.trackNumber ?: track?.rem(1000) ?: 0,
            tags.discNumber ?: track?.div(1000) ?: 0,
            parsed.durationMs.takeIf { it > 0 } ?: indexed["duration"]?.toLongOrNull()?.coerceAtLeast(0) ?: 0,
            tags.artworkData?.let { saveArtwork(context, it) }.orEmpty(), codec, format.sampleRate.coerceAtLeast(0),
            format.channelCount.coerceAtLeast(0), if (dsd) 1 else format.sourceBitDepth(), format.bitrate.coerceAtLeast(0),
            dsd || codec in listOf("FLAC", "ALAC", "AIFF", "AIFC", "PCM"), scope = candidate.scope,
            fingerprint = contentFingerprint(context, candidate),
            searchText = localSearchText(title, artist, album, albumArtist, genre, candidate.folder),
            added = candidate.added, nonMusic = nonMusic)
    }

    private val nonMusicFolders = listOf("Alarms", "Ringtones", "Notifications", "Podcasts", "Audiobooks", "Recordings")
    private val mediaFields = setOf("title", "artist", "album", "album_artist", "genre", "year", "track", "duration",
        "is_ringtone", "is_alarm", "is_notification", "is_podcast", "is_audiobook")

    private fun mediaStoreTags(context: Context, uri: Uri): Map<String, String> {
        if (uri.authority != MediaStore.AUTHORITY || uri.pathSegments.size != 3) return emptyMap()
        val audio = Uri.withAppendedPath(MediaStore.Audio.Media.getContentUri(uri.pathSegments.first()), uri.lastPathSegment!!)
        return runCatching {
            context.contentResolver.query(audio, null, null, null, null)?.use { row ->
                if (!row.moveToFirst()) return@use emptyMap()
                mediaFields.mapNotNull { key ->
                    val index = row.getColumnIndex(key)
                    if (index < 0) null else row.getString(index)?.takeUnless { it == MediaStore.UNKNOWN_STRING }
                        ?.let { key to it }
                }.toMap()
            }
        }.getOrNull().orEmpty()
    }

    // Require a seekable provider with a known length. Large files include samples throughout the recording.
    private fun contentFingerprint(context: Context, candidate: Candidate): String = runCatching {
        context.contentResolver.openTypedAssetFileDescriptor(candidate.uri, "*/*", null)?.use { descriptor ->
            val size = descriptor.length.takeIf { it > 0 } ?: return@use ""
            if (candidate.bytes > 0 && candidate.bytes != size) return@use ""
            descriptor.createInputStream().use stream@{ stream ->
                val channel = stream.channel
                val digest = MessageDigest.getInstance("SHA-256")
                digest.update(ByteBuffer.allocate(8).putLong(size).array())
                val block = ByteBuffer.allocate(minOf(FINGERPRINT_BLOCK.toLong(), size).toInt())
                val last = size - block.capacity()
                val locations = if (size <= 3L * FINGERPRINT_BLOCK) {
                    (0L..last step FINGERPRINT_BLOCK.toLong()).toList() + last
                } else listOf(0L, last / 4, last / 2, last - last / 4, last)
                for (location in locations.distinct()) {
                    block.clear()
                    var offset = Math.addExact(descriptor.startOffset, location)
                    while (block.hasRemaining()) {
                        val count = channel.read(block, offset)
                        if (count <= 0) return@stream ""
                        offset += count
                    }
                    digest.update(block.array())
                }
                hex(digest.digest())
            }
        }.orEmpty()
    }.getOrDefault("")

    private fun inspect(context: Context, uri: Uri): Parsed? {
        val source = ContentDataSource(context)
        // Metadata never pulls whole audio data through a document provider.
        var remaining = 8 * 1024 * 1024
        val bounded = DataReader { target, offset, count ->
            if (count > remaining) throw IOException("Local metadata read exceeded budget")
            source.read(target, offset, count).also { if (it > 0) remaining -= it }
        }
        fun open(position: Long): DefaultExtractorInput {
            val length = source.open(DataSpec.Builder().setUri(uri).setPosition(position).build())
            val end = if (length in 0..Long.MAX_VALUE - position) position + length else C.LENGTH_UNSET.toLong()
            return DefaultExtractorInput(bounded, position, end)
        }
        val extractors = DsdExtractorsFactory().createExtractors(uri, emptyMap())
        val seek = PositionHolder()
        var extractor: Extractor? = null
        try {
            var input = open(0)
            extractor = extractors.firstOrNull {
                try { it.sniff(input) } catch (_: EOFException) { false } finally { input.resetPeekPosition() }
            } ?: return null
            var format: Format? = null
            var duration = C.TIME_UNSET
            var hasVideo = false
            extractor.init(object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput by DummyTrackOutput() {
                    override fun format(value: Format) {
                        if (type == C.TRACK_TYPE_AUDIO && format == null) format = value
                        if (type == C.TRACK_TYPE_VIDEO) hasVideo = true
                    }
                }
                override fun seekMap(map: SeekMap) { duration = map.durationUs }
                override fun endTracks() = Unit
            })
            repeat(64) {
                when (extractor.read(input, seek)) {
                    Extractor.RESULT_SEEK -> {
                        source.close()
                        input = open(seek.position)
                    }
                    Extractor.RESULT_END_OF_INPUT -> return format?.takeUnless { hasVideo }?.let { parsed(it, duration) }
                }
                if (hasVideo) return null
                val ready = format
                if (ready != null && duration != C.TIME_UNSET) return parsed(ready, duration)
            }
            return format?.let { parsed(it, duration) }
        } finally {
            extractor?.release()
            source.close()
        }
    }

    private fun parsed(format: Format, duration: Long): Parsed {
        val tags = MediaMetadata.Builder()
        format.metadata?.let { metadata ->
            repeat(metadata.length()) { metadata[it].populateMediaMetadata(tags) }
        }
        return Parsed(format, tags.build(), duration.coerceAtLeast(0L) / 1000)
    }

    private fun hash(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun artworkRoot(context: Context) = File(context.noBackupFilesDir, "library-artwork")

    fun missingArtwork(path: String): Boolean =
        path.isNotEmpty() && Uri.parse(path).path?.let { !File(it).isFile } != false

    fun pruneArtwork(context: Context, referenced: Set<String>) = synchronized(artworkLock) {
        val root = artworkRoot(context)
        var kept = 0L
        for (entry in root.listFiles().orEmpty()) {
            val image = File(entry, "cover")
            if (Uri.fromFile(image).toString() in referenced ||
                System.currentTimeMillis() - entry.lastModified() < ARTWORK_GRACE_MS || !entry.deleteRecursively()) {
                kept += image.length()
            }
        }
        artworkSizes[root] = kept
    }

    private fun saveArtwork(context: Context, data: ByteArray): String = synchronized(artworkLock) {
        if (data.isEmpty() || data.size > 8 * 1024 * 1024) return@synchronized ""
        runCatching {
            val root = artworkRoot(context)
            val entry = File(root, hash(data))
            val image = File(entry, "cover")
            if (!image.isFile) {
                val kept = artworkSizes.getOrPut(root) { root.listFiles().orEmpty().sumOf { File(it, "cover").length() } }
                if (kept + data.size > ARTWORK_LIMIT) return@synchronized ""
                entry.mkdirs()
                OfflineArtwork.save(entry, data.size.toLong()) { data.inputStream() }
                if (!image.isFile) return@synchronized ""
                artworkSizes[root] = kept + image.length()
            }
            Uri.fromFile(image).toString()
        }.getOrDefault("")
    }
}
