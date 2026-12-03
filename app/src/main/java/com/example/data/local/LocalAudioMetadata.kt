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
import java.io.IOException
import java.security.MessageDigest

@androidx.annotation.OptIn(UnstableApi::class)
internal object LocalAudioMetadata {
    val extensions = listOf("mp3", "aac", "adts", "m4a", "mp4", "flac", "alac", "wav", "wave", "aiff",
        "aif", "aifc", "ogg", "oga", "opus", "dsf", "dff", "dsd", "dst")
    private val artworkLock = Any()

    internal data class Candidate(val uri: Uri, val title: String, val folder: String, val bytes: Long, val modified: Long,
        val generation: Long = 0)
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
            MimeTypes.AUDIO_RAW -> format.codecs?.takeIf { it == "AIFF" } ?: "PCM"
            MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_MPEG_L2 -> "MP3"
            MimeTypes.AUDIO_AAC -> "AAC"
            MimeTypes.AUDIO_OPUS -> "Opus"
            MimeTypes.AUDIO_VORBIS -> "Vorbis"
            else -> return null
        }
        val canonical = canonicalUri(context, uri)
        val fingerprint = hash(canonical.toString().toByteArray(Charsets.UTF_8))
        val id = (if (dsd) "local-dsd-" else "local-audio-") + fingerprint
        val tags = parsed.metadata
        fun label(raw: CharSequence?): String = raw?.toString()?.take(500)?.filterNot(Char::isISOControl)?.trim().orEmpty()
        val title = label(tags.title).ifBlank { label(candidate.title.substringBeforeLast('.')) }.ifBlank { codec }
        return LocalAudioEntry(id, uri.toString(), candidate.title, candidate.folder, candidate.bytes, candidate.modified,
            candidate.generation, seen, true, title,
            label(tags.artist), label(tags.albumTitle), label(tags.albumArtist), label(tags.genre),
            tags.recordingYear ?: tags.releaseYear ?: 0, tags.trackNumber ?: 0, tags.discNumber ?: 0, parsed.durationMs,
            tags.artworkData?.let { saveArtwork(context, it) }.orEmpty(), codec, format.sampleRate.coerceAtLeast(0),
            format.channelCount.coerceAtLeast(0), if (dsd) 1 else format.sourceBitDepth(), format.bitrate.coerceAtLeast(0),
            dsd || codec in listOf("FLAC", "ALAC", "AIFF", "PCM"))
    }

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

    private fun hash(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun saveArtwork(context: Context, data: ByteArray): String = synchronized(artworkLock) {
        if (data.isEmpty() || data.size > 8 * 1024 * 1024) return@synchronized ""
        runCatching {
            val root = File(context.noBackupFilesDir, "library-artwork")
            val entry = File(root, hash(data)).apply { mkdirs() }
            val image = File(entry, "cover")
            if (!image.isFile) OfflineArtwork.save(entry, data.size.toLong()) { data.inputStream() }
            entry.setLastModified(System.currentTimeMillis())
            var kept = image.length()
            for (other in root.listFiles().orEmpty().filter { it != entry }.sortedByDescending(File::lastModified)) {
                kept += File(other, "cover").length()
                if (kept > 96L * 1024 * 1024) other.deleteRecursively()
            }
            Uri.fromFile(image).toString()
        }.getOrDefault("")
    }
}
