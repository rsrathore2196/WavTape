package com.example.data.local

import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.LruCache
import androidx.media3.common.MediaItem
import com.example.downloads.DownloadRecord
import com.example.downloads.OfflineDownloads
import com.example.playback.PlaybackSourcePolicy
import com.example.service.MusicCache

internal data class SmartAudioEvidence(val lossless: Boolean, val hiRes: Boolean) {
    companion object {
        val None = SmartAudioEvidence(false, false)

        fun observed(codec: String, rate: Int, bits: Int): SmartAudioEvidence {
            if (codec !in setOf("audio/flac", "audio/alac", "audio/raw") || rate <= 0) return None
            return SmartAudioEvidence(true, rate >= 44_100 && bits >= 16 && (rate > 48_000 || bits > 16))
        }
    }
}

/** Only local bytes are inspected. Cached misses do not trigger stream resolution. */
internal class SmartAudioInspector(private val downloads: OfflineDownloads) {
    private val verified = LruCache<String, SmartAudioEvidence>(256)

    fun downloaded(record: DownloadRecord): SmartAudioEvidence {
        val version = "download:${record.track.id}:${record.addedAt}:${record.bytes}:${record.plan?.representation?.hashCode()}"
        verified.get(version)?.let { return it }
        return analyze(version, downloads.openProgressiveAnalysis(record.track.id))
    }

    fun buffered(row: TrackEntity, policy: PlaybackSourcePolicy?): SmartAudioEvidence {
        if (policy == null || !policy.acceptsRemoteTrack(row.toMusicTrack())) return SmartAudioEvidence.None
        val uri = Uri.parse(row.audioUrl)
        if (uri.scheme !in setOf("https", MusicCache.OFFLINE_SCHEME)) return SmartAudioEvidence.None
        val item = MediaItem.Builder().setMediaId(row.id).setUri(uri).build()
        val source = MusicCache.analysisMedia(item) ?: return SmartAudioEvidence.None
        return analyze("${row.id}:${source.version}", source.source)
    }

    private fun analyze(version: String, data: MediaDataSource?): SmartAudioEvidence {
        if (data == null) return SmartAudioEvidence.None
        verified.get(version)?.let { data.close(); return it }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(data)
            val audio = (0 until extractor.trackCount).asSequence().map(extractor::getTrackFormat)
                .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: return SmartAudioEvidence.None
            val codec = audio.getString(MediaFormat.KEY_MIME).orEmpty()
            val rate = audio.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            if (audio.getInteger(MediaFormat.KEY_CHANNEL_COUNT) !in 1..32) return SmartAudioEvidence.None
            val bits = when {
                audio.containsKey("bits-per-sample") -> audio.getInteger("bits-per-sample")
                codec == "audio/flac" -> flacBits(data)
                codec == "audio/raw" && audio.containsKey(MediaFormat.KEY_PCM_ENCODING) -> when (audio.getInteger(MediaFormat.KEY_PCM_ENCODING)) {
                    android.media.AudioFormat.ENCODING_PCM_16BIT -> 16
                    android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
                    android.media.AudioFormat.ENCODING_PCM_32BIT -> 32
                    else -> 0
                }
                else -> 0
            }
            return SmartAudioEvidence.observed(codec, rate, bits).also { verified.put(version, it) }
        } catch (_: Exception) {
            return SmartAudioEvidence.None
        } finally {
            runCatching { extractor.release() }
            runCatching { data.close() }
        }
    }

    private fun flacBits(data: MediaDataSource): Int {
        val first = ByteArray(22)
        if (data.readAt(0, first, 0, first.size) != first.size ||
            first.copyOfRange(0, 4).decodeToString() != "fLaC" || first[4].toInt() and 0x7f != 0) return 0
        return (((first[20].toInt() and 1) shl 4) or ((first[21].toInt() and 0xf0) shr 4)) + 1
    }
}
