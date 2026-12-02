package com.example.playback.dsd

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.OpenableColumns
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaMetadata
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
import com.example.data.model.MusicTrack
import java.security.MessageDigest
import java.util.Locale

/** Accept a DSD document explicitly shared by a file picker or file manager. */
@androidx.annotation.OptIn(UnstableApi::class)
internal object DsdOpenRequest {
    private val types = setOf("audio/dsf", "audio/x-dsf", "audio/dff", "audio/x-dff", "audio/dsd", "audio/x-dsd")

    fun uri(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_VIEW ||
            intent.type?.lowercase(Locale.ROOT) !in types ||
            intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return null
        return intent.data?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT && !it.authority.isNullOrEmpty() }
    }

    /** Called off the UI thread. The extractor performs full validation during playback. */
    fun track(context: Context, uri: Uri, allowPersist: Boolean): MusicTrack? {
        if (context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) !=
            PackageManager.PERMISSION_GRANTED) return null
        return runCatching {
            val resolver = context.contentResolver
            val header = resolver.openInputStream(uri)?.use { input ->
                ByteArray(16) { input.read().takeIf { it >= 0 }?.toByte() ?: return null }
            } ?: return null
            val format = format(header) ?: return null
            val info = runCatching { inspect(context, uri) }.getOrNull()
            val fallback = "$format audio"
            val fileName = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { rows ->
                    if (rows.moveToFirst()) rows.getString(0)?.take(240)?.filterNot(Char::isISOControl)?.trim() else null
                }
            }.getOrNull()?.takeIf(String::isNotBlank) ?: fallback
            if (allowPersist) runCatching {
                resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val key = MessageDigest.getInstance("SHA-256").digest(uri.toString().toByteArray())
                .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
            val codec = info?.format?.codecs ?: format
            val title = info?.metadata?.title?.toString()?.takeIf(String::isNotBlank) ?: fileName
            val artist = info?.metadata?.artist?.toString().orEmpty()
            val album = info?.metadata?.albumTitle?.toString().orEmpty()
            MusicTrack(id = "local-dsd-$key", title = title, artist = artist, album = album,
                durationMs = info?.durationMs ?: 0L, coverUrl = "", audioUrl = uri.toString(), source = "LOCAL",
                bitrateKbps = 0, qualityBadge = codec, isLossless = info != null)
        }.getOrNull()
    }

    private data class Info(val format: Format, val metadata: MediaMetadata, val durationMs: Long)

    /** Use the same bounded parser as playback and stop as soon as headers and tags are available. */
    private fun inspect(context: Context, uri: Uri): Info? {
        var format: Format? = null
        var seekMap: SeekMap? = null
        val extractor = DsdExtractor(readTrailingTags = true)
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput by DummyTrackOutput() {
                override fun format(value: Format) { format = value }
            }
            override fun endTracks() = Unit
            override fun seekMap(value: SeekMap) { seekMap = value }
        })
        val source = ContentDataSource(context)
        val position = PositionHolder()
        var input: DefaultExtractorInput? = null
        try {
            repeat(32) {
                val reader = input ?: run {
                    val start = position.position
                    val size = source.open(DataSpec.Builder().setUri(uri).setPosition(start).build())
                    DefaultExtractorInput(source, start, if (size in 0..(Long.MAX_VALUE - start)) start + size else C.LENGTH_UNSET.toLong())
                        .also { input = it }
                }
                when (extractor.read(reader, position)) {
                    Extractor.RESULT_SEEK -> {
                        source.close()
                        input = null
                    }
                    Extractor.RESULT_END_OF_INPUT -> return null
                }
                val details = format
                val timeline = seekMap
                if (details != null && timeline != null) {
                    val metadata = MediaMetadata.Builder()
                    details.metadata?.let { entries -> repeat(entries.length()) { entries[it].populateMediaMetadata(metadata) } }
                    return Info(details, metadata.build(), timeline.durationUs.coerceAtLeast(0L) / 1000)
                }
            }
        } finally {
            extractor.release()
            source.close()
        }
        return null
    }

    fun format(header: ByteArray): String? {
        if (header.size < 16) return null
        return when {
            header.decodeToString(0, 4) == "DSD " &&
                header[4] == 28.toByte() && (5..11).all { header[it] == 0.toByte() } -> "DSF"
            header.decodeToString(0, 4) == "FRM8" && header.decodeToString(12, 16) == "DSD " -> "DFF"
            else -> null
        }
    }
}
