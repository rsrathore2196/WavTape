package com.example.playback

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.LruCache
import androidx.media3.common.MediaItem
import com.example.performance.AppDispatchers
import com.example.service.localRecordingTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

internal sealed interface MixDecision {
    data object Gapless : MixDecision
    data class Overlap(val lengthMs: Long, val seekInMs: Long = 0, val outgoingSpeed: Float = 1f,
        val headroom: Float = 1f, val beatAligned: Boolean = false) : MixDecision
}

internal data class MixFeatures(
    val rms: Double, val peak: Double, val tempo: Double?, val beatPhaseMs: Long,
    val firstAudibleMs: Long, val key: Int?, val windowStartMs: Long,
    val downbeatMs: Long? = null, val phraseStartsMs: List<Long> = emptyList()
)

/** Estimates a beat grid from positive RMS transients and rejects weak periodicity. */
internal fun measureMixRhythm(levels: DoubleArray, windowStartMs: Long, peak: Double, chroma: DoubleArray): MixFeatures {
    if (levels.isEmpty()) return MixFeatures(0.0, peak, null, 0, 0, null, windowStartMs)
    val energy = sqrt(levels.sumOf { it * it } / levels.size)
    val first = levels.indexOfFirst { it > maxOf(0.008, energy * .16) }.coerceAtLeast(0) * 20L
    val attacks = DoubleArray(levels.size) { i ->
        if (i == 0) 0.0 else (ln(1 + 100 * levels[i]) - ln(1 + 100 * levels[i - 1])).coerceAtLeast(0.0)
    }
    val lagScores = (16..37).map { lag ->
        var contribution = 0.0
        var energyHere = 0.0
        var energyBefore = 0.0
        for (i in lag until attacks.size) {
            contribution += attacks[i] * attacks[i - lag]
            energyHere += attacks[i] * attacks[i]
            energyBefore += attacks[i - lag] * attacks[i - lag]
        }
        lag to if (energyHere > 0 && energyBefore > 0) contribution / sqrt(energyHere * energyBefore) else 0.0
    }
    val (lag, score) = lagScores.maxBy { it.second }
    val tempo = (3_000.0 / lag).takeIf { levels.size >= 240 && score >= .42 &&
        attacks.count { it > .15 } >= 8 && energy > .012 }
    val phase = if (tempo == null) 0 else (0 until lag).maxBy { p ->
        (p until attacks.size step lag).sumOf { attacks[it] }
    }
    val key = chroma.indices.maxByOrNull { chroma[it] }?.takeIf { chroma[it] > 0 &&
        chroma[it] > chroma.sum() * .23 }
    val beats = if (tempo != null) (phase until attacks.size step lag).toList() else emptyList()
    val accent = (0..3).map { group ->
        beats.filterIndexed { index, _ -> index % 4 == group }.map { attacks[it] }.average().takeIf(Double::isFinite) ?: 0.0
    }
    val strong = accent.indices.maxBy { accent[it] }
    val downbeat = beats.getOrNull(strong)?.times(20L)?.takeIf { accent[strong] > accent.average() * 1.15 }
    val phrases = if (downbeat == null) emptyList() else beats.filterIndexed { index, bin ->
        if (index < 4 || index + 3 >= beats.size || index % 4 != strong) false else {
            val before = (beats[index - 4] until bin).map { levels[it] }.average()
            val after = (bin until beats[index + 3]).map { levels[it] }.average()
            before > 0.02 && (after < before * .73 || after > before * 1.42)
        }
    }.map { it * 20L }
    return MixFeatures(energy, peak, tempo, phase * 20L, first, key, windowStartMs, downbeat, phrases)
}

internal fun chooseIntelligentMix(old: MixFeatures?, next: MixFeatures?, durationMs: Long): MixDecision {
    if (old == null || next == null || old.rms < .012 || next.rms < .012) return MixDecision.Gapless
    val contrast = maxOf(old.rms, next.rms) / minOf(old.rms, next.rms)
    val ordinary = MixDecision.Overlap((3_600.0 / sqrt(contrast)).toLong().coerceIn(1_150, 3_400),
        headroom = if (maxOf(old.peak, next.peak) > .9) .94f else 1f)
    if (old.tempo == null || next.tempo == null || next.beatPhaseMs > 180 || next.firstAudibleMs > 240 ||
        (old.key != null && next.key != null && (next.key - old.key + 12) % 12 !in setOf(0, 5, 7))) return ordinary
    val ratio = next.tempo / old.tempo
    if (ratio !in .97..1.03) return ordinary
    val beatMs = 60_000.0 / old.tempo
    val grid = old.windowStartMs + (old.downbeatMs ?: old.beatPhaseMs)
    val phraseMs = beatMs * 4
    val ideal = durationMs - phraseMs * 1.25 - grid
    val phrase = old.phraseStartsMs.map { it + old.windowStartMs }
        .lastOrNull { durationMs - it in 1_400..4_200 }
    val handoff = phrase?.toDouble() ?: (grid + (ideal / phraseMs).toLong() * phraseMs)
    val length = (durationMs - handoff).toLong()
    if (length !in 1_400L..4_200L) return ordinary
    return MixDecision.Overlap(length, next.beatPhaseMs, ratio.toFloat(), ordinary.headroom, beatAligned = true)
}

/** Analyze only authorized storage. A second decoder never contacts a streaming provider. */
internal class IntelligentAutoMix(private val context: Context) {
    private data class Key(val id: String, val uri: String, val modified: Long, val startMs: Long)
    private val cache = LruCache<Key, MixFeatures>(48)
    private val disk = MixAnalysisCache(context.cacheDir)

    suspend fun plan(old: MediaItem, next: MediaItem, durationMs: Long): MixDecision {
        val firstAlbum = old.mediaMetadata.albumTitle?.toString().orEmpty()
        if (firstAlbum.isNotBlank() && firstAlbum.equals(next.mediaMetadata.albumTitle?.toString(), ignoreCase = true) &&
            old.mediaMetadata.artist == next.mediaMetadata.artist) return MixDecision.Gapless
        val protectedVersion = Regex("\\b(live|continuous mix|dj mix)\\b", RegexOption.IGNORE_CASE)
        if (listOf(old, next).any { item ->
            protectedVersion.containsMatchIn(item.mediaMetadata.title?.toString().orEmpty()) ||
                protectedVersion.containsMatchIn(item.mediaMetadata.albumTitle?.toString().orEmpty())
        }) return MixDecision.Gapless
        return chooseIntelligentMix(read(old, (durationMs - WINDOW_MS).coerceAtLeast(0)), read(next, 0L), durationMs)
    }

    private suspend fun read(item: MediaItem, start: Long): MixFeatures? = withContext(AppDispatchers.Io) {
        val initial = item.localConfiguration?.uri ?: return@withContext null
        val uri = if (initial.scheme == "wavtape-local") {
            val recording = com.example.data.local.LocalMusicCatalog.get(context)
                .resolve(item.localRecordingTrack()) ?: return@withContext null
            android.net.Uri.parse(recording.audioUrl)
        } else initial
        val downloads = if (uri.scheme == com.example.downloads.OfflineDownloads.SCHEME) {
            com.example.downloads.OfflineDownloads.get(context)
        } else null
        val buffered = if (downloads == null && uri.scheme !in setOf("file", "content"))
            com.example.service.MusicCache.analysisMedia(item) else null
        if (uri.scheme !in setOf("file", "content") && downloads == null && buffered == null) return@withContext null
        val modified = when (uri.scheme) {
            "file" -> uri.path?.let { java.io.File(it).lastModified() }
            "content" -> documentVersion(uri)
            com.example.downloads.OfflineDownloads.SCHEME -> downloads?.records?.value?.get(item.mediaId)?.addedAt
            else -> null
        }
        val key = buffered?.version?.let { Key(item.mediaId, it, 0, start) }
            ?: modified?.takeIf { it > 0 }?.let { Key(item.mediaId, uri.toString(), it, start) }
        val cached = key?.let { cache.get(it) ?: disk.read(it.toString())?.also { data -> cache.put(it, data) } }
        if (cached != null) {
            buffered?.source?.close()
            return@withContext cached
        }
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var offline: android.media.MediaDataSource? = buffered?.source
        try {
            if (offline != null) extractor.setDataSource(offline)
            else if (downloads == null) extractor.setDataSource(context, uri, null)
            else {
                val source = downloads.openProgressiveAnalysis(item.mediaId) ?: return@withContext null
                offline = source
                extractor.setDataSource(source)
            }
            val track = (0 until extractor.trackCount).firstOrNull {
                val mime = extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                mime?.startsWith("audio/") == true && !mime.contains("dsd", ignoreCase = true)
            } ?: return@withContext null
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            extractor.seekTo(start * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
            decoder = codec
            codec.configure(format, null, null, 0)
            codec.start()
            val block = MediaCodec.BufferInfo()
            var ended = false
            var analysis: PcmWindow? = null
            val deadline = android.os.SystemClock.elapsedRealtime() + 2_500
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                currentCoroutineContext().ensureActive()
                val input = if (ended) -1 else codec.dequeueInputBuffer(3_000)
                if (input >= 0) {
                    val buffer = requireNotNull(codec.getInputBuffer(input))
                    val size = extractor.readSampleData(buffer, 0)
                    ended = size < 0 || extractor.sampleTime > (start + WINDOW_MS + 100) * 1000
                    codec.queueInputBuffer(input, 0, if (ended) 0 else size,
                        if (ended) 0 else extractor.sampleTime, if (ended) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    if (!ended) extractor.advance()
                }
                val output = codec.dequeueOutputBuffer(block, 3_000)
                if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val pcm = codec.outputFormat
                    if (pcm.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        pcm.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT) return@withContext null
                    val rate = pcm.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    val channels = pcm.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (rate !in 8_000..192_000 || channels !in 1..2) return@withContext null
                    analysis = PcmWindow(rate, channels)
                }
                if (output >= 0) {
                    try {
                        val samples = analysis
                        val pcm = codec.getOutputBuffer(output)
                        if (samples != null && pcm != null && block.size > 0 && block.presentationTimeUs >= 0) {
                            pcm.position(block.offset)
                            pcm.limit(block.offset + block.size)
                            samples.consume(pcm.order(java.nio.ByteOrder.nativeOrder()), block.presentationTimeUs - start * 1000)
                        }
                    } finally {
                        codec.releaseOutputBuffer(output, false)
                    }
                    if (block.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 ||
                        block.presentationTimeUs >= (start + WINDOW_MS - 20) * 1000) break
                }
            }
            val samples = analysis ?: return@withContext null
            withContext(AppDispatchers.CpuBounded) { samples.features(start) }
                ?.also { result -> key?.let { cache.put(it, result); disk.save(it.toString(), result) } }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        finally {
            try { decoder?.release() } finally {
                try { extractor.release() } finally { offline?.close() }
            }
        }
    }

    private fun documentVersion(uri: android.net.Uri): Long? {
        val modifiedKey = if (uri.authority == "media") android.provider.MediaStore.MediaColumns.DATE_MODIFIED
            else android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED
        return runCatching {
            context.contentResolver.query(uri, arrayOf(modifiedKey), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getLong(0).takeIf { it > 0 } else null
            }
        }.getOrNull()
    }

    private class PcmWindow(private val rate: Int, private val channels: Int) {
        private val energy = DoubleArray((WINDOW_MS / 20).toInt())
        private val counts = IntArray(energy.size)
        private val reduction = maxOf(1, rate / 6_000)
        private val mono = FloatArray((WINDOW_MS * rate / (1000 * reduction)).toInt())
        private var peak = 0.0

        fun consume(pcm: java.nio.ByteBuffer, timeUs: Long) {
            val firstFrame = timeUs * rate / 1_000_000
            var frame = firstFrame
            var group = 0.0
            var count = 0
            while (pcm.remaining() >= channels * 2) {
                val left = pcm.short / 32768.0
                val right = if (channels == 2) pcm.short / 32768.0 else left
                if (frame >= 0) {
                    val bin = (frame * 50 / rate).toInt()
                    if (bin >= energy.size) break
                    peak = maxOf(peak, abs(left), abs(right))
                    energy[bin] += (left * left + right * right) / 2
                    counts[bin]++
                    group += (left + right) / 2
                    count++
                    val index = (frame / reduction).toInt()
                    if (frame % reduction == (reduction - 1).toLong() && index in mono.indices) {
                        mono[index] = (group / count).toFloat()
                        group = 0.0
                        count = 0
                    }
                }
                frame++
            }
        }

        fun features(startMs: Long): MixFeatures? {
            val used = counts.indexOfLast { it != 0 } + 1
            if (used < 180) return null
            val bin = DoubleArray(used) { if (counts[it] == 0) 0.0 else sqrt(energy[it] / counts[it]) }
            val sampleRate = rate.toDouble() / reduction
            val chroma = DoubleArray(12)
            // Two short, separated spectral windows fit within the transition CPU budget.
            for (offset in listOf(0, (used * sampleRate / 100).toInt())) {
                val end = minOf(offset + (sampleRate / 2).toInt(), mono.size)
                for (midi in 45..80) {
                    val k = 2 * cos(2 * PI * 440 * 2.0.pow((midi - 69) / 12.0) / sampleRate)
                    var previous = 0.0
                    var before = 0.0
                    for (sample in offset until end) {
                        val value = mono[sample] + k * previous - before
                        before = previous
                        previous = value
                    }
                    chroma[midi % 12] += sqrt((previous * previous + before * before - k * previous * before).coerceAtLeast(0.0))
                }
            }
            return measureMixRhythm(bin, startMs, peak, chroma)
        }
    }

    private companion object { const val WINDOW_MS = 12_000L }
}
