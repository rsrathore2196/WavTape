package com.example.data.local

import android.content.Context
import android.media.MediaDataSource
import android.util.AtomicFile
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.LruCache
import androidx.media3.common.MediaItem
import com.example.downloads.DownloadRecord
import com.example.downloads.OfflineDownloads
import com.example.playback.PlaybackSourcePolicy
import com.example.service.MusicCache
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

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
internal class SmartAudioInspector(context: Context, private val downloads: OfflineDownloads) {
    private val verified = SmartEvidenceCache(File(context.cacheDir, "smart-audio-v1"))

    suspend fun downloaded(record: DownloadRecord): SmartAudioEvidence {
        if (downloads.localTrack(record.track) == null) return SmartAudioEvidence.None
        val version = "download:${record.track.id}:${record.addedAt}:${record.bytes}:${record.plan?.representation}"
        return analyze(version, downloads.openProgressiveAnalysis(record.track.id))
    }

    fun buffered(row: TrackEntity, policy: PlaybackSourcePolicy?): SmartAudioEvidence {
        if (policy == null || !policy.acceptsRemoteTrack(row.toMusicTrack())) return SmartAudioEvidence.None
        val uri = Uri.parse(row.audioUrl)
        if (uri.scheme !in setOf("https", MusicCache.OFFLINE_SCHEME)) return SmartAudioEvidence.None
        val item = MediaItem.Builder().setMediaId(row.id).setUri(uri).build()
        val source = MusicCache.analysisMedia(item)
        if (source != null) return analyze("${row.id}:${source.version}", source.source)
        if (!policy.allowsArchive) return SmartAudioEvidence.None
        return com.example.data.remote.InternetArchiveApiService.verifiedSmartAudio(row.toMusicTrack()) ?: SmartAudioEvidence.None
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
            return SmartAudioEvidence.observed(codec, rate, bits).also { evidence ->
                if (evidence.lossless) verified.put(version, VerifiedSmartFormat(codec, rate, bits, System.currentTimeMillis()))
            }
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


internal data class VerifiedSmartFormat(val codec: String, val rate: Int, val bits: Int, val verifiedAt: Long) {
    val evidence: SmartAudioEvidence get() = SmartAudioEvidence.observed(codec, rate, bits)
    fun usable(now: Long) = now - verifiedAt in 0 until 7 * 86_400_000L &&
        rate in 8_000..768_000 && bits in 0..32 && evidence.lossless
}

internal class SmartEvidenceCache(private val directory: File, private val now: () -> Long = System::currentTimeMillis) {
    private val entries = LruCache<String, VerifiedSmartFormat>(256)
    private fun file(key: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(directory, "$digest.json")
    }

    @Synchronized
    fun get(key: String): SmartAudioEvidence? {
        val cached = entries.get(key)
        if (cached != null && cached.usable(now())) return cached.evidence
        val file = file(key)
        if (file.length() !in 1..256) return null
        val value = runCatching {
            val json = JSONObject(AtomicFile(file).readFully().toString(Charsets.UTF_8))
            require(json.getInt("version") == 1)
            VerifiedSmartFormat(json.getString("codec"), json.getInt("rate"),
                json.getInt("bits"), json.getLong("verifiedAt"))
        }.getOrNull()?.takeIf { it.usable(now()) } ?: return null
        entries.put(key, value)
        return value.evidence
    }

    @Synchronized
    fun put(key: String, format: VerifiedSmartFormat) {
        if (!format.usable(now())) return
        entries.put(key, format)
        runCatching {
            directory.mkdirs()
            val atomic = AtomicFile(file(key))
            val stream = atomic.startWrite()
            try {
                stream.write(JSONObject().put("version", 1).put("codec", format.codec)
                    .put("rate", format.rate).put("bits", format.bits)
                    .put("verifiedAt", format.verifiedAt).toString().toByteArray())
                atomic.finishWrite(stream)
            } catch (failure: Exception) { atomic.failWrite(stream); throw failure }
            directory.listFiles().orEmpty().filter { it.extension == "json" }.sortedByDescending(File::lastModified)
                .drop(512).forEach { AtomicFile(it).delete() }
        }
    }
}
