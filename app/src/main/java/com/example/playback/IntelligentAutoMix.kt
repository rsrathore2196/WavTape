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
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

internal sealed interface MixDecision {
    data object Gapless : MixDecision
    data object AwaitingAudio : MixDecision
    data class Overlap(val lengthMs: Long, val seekInMs: Long = 0, val outgoingSpeed: Float = 1f,
        val headroom: Float = 1f, val beatAligned: Boolean = false) : MixDecision
}

internal data class MixFeatures(
    val rms: Double, val peak: Double, val tempo: Double?, val beatPhaseMs: Long,
    val firstAudibleMs: Long, val key: Int?, val windowStartMs: Long,
    val downbeatMs: Long? = null, val phraseStartsMs: List<Long> = emptyList(),
    val minor: Boolean? = null, val tempoConfidence: Double = if (tempo == null) 0.0 else 1.0
)

internal data class MixKey(val tonic: Int, val minor: Boolean)

internal fun estimateMixKey(chroma: DoubleArray): MixKey? {
    if (chroma.size != 12 || chroma.any { !it.isFinite() || it < 0 } || chroma.sum() <= 0) return null
    // Krumhansl–Kessler major/minor probe-tone profiles. Compare centered pitch-class distributions.
    val profiles = listOf(
        doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88),
        doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)
    )
    val centered = chroma.map { it - chroma.average() }
    val chromaPower = centered.sumOf { it * it }
    if (chromaPower <= 0) return null
    val scores = profiles.flatMapIndexed { mode, profile ->
        val mean = profile.average()
        val norm = sqrt(chromaPower * profile.sumOf { (it - mean) * (it - mean) })
        (0..11).map { tonic ->
            MixKey(tonic, mode == 1) to profile.indices.sumOf {
                (profile[it] - mean) * centered[(it + tonic) % 12]
            } / norm
        }
    }.sortedByDescending { it.second }
    return scores[0].first.takeIf { scores[0].second >= .65 && scores[0].second - scores[1].second >= .055 }
}

private fun harmonyAllows(a: MixFeatures, b: MixFeatures): Boolean {
    if (a.key == null || b.key == null) return true
    val interval = (b.key - a.key + 12) % 12
    if (a.minor == null || b.minor == null || a.minor == b.minor) return interval in setOf(0, 5, 7)
    return interval == if (a.minor) 3 else 9
}

/** Estimates a beat grid from positive RMS transients and rejects weak periodicity. */
internal fun measureMixRhythm(levels: DoubleArray, windowStartMs: Long, peak: Double, chroma: DoubleArray): MixFeatures {
    if (levels.isEmpty()) return MixFeatures(0.0, peak, null, 0, 0, null, windowStartMs)
    val energy = sqrt(levels.sumOf { it * it } / levels.size)
    val first = levels.indexOfFirst { it > maxOf(0.008, energy * .16) }.coerceAtLeast(0) * 20L
    val attacks = DoubleArray(levels.size) { i ->
        if (i == 0) 0.0 else (ln(1 + 100 * levels[i]) - ln(1 + 100 * levels[i - 1])).coerceAtLeast(0.0)
    }
    val lagScores = (14..64).map { lag ->
        var contribution = 0.0
        var energyHere = 0.0
        var energyBefore = 0.0
        for (i in lag until attacks.size) {
            contribution += attacks[i] * attacks[i - lag]
            energyHere += attacks[i] * attacks[i]
            energyBefore += attacks[i - lag] * attacks[i - lag]
        }
        val correlation = if (energyHere > 0 && energyBefore > 0) contribution / sqrt(energyHere * energyBefore) else 0.0
        lag to correlation * (attacks.size - lag).toDouble() / attacks.size
    }
    val (lag, score) = lagScores.maxBy { it.second }
    val tempo = (3_000.0 / lag).takeIf { levels.size >= 240 && score >= .45 &&
        attacks.count { it > .15 } >= 7 && energy > .012 }
    val phase = if (tempo == null) 0 else (0 until lag).maxBy { p ->
        (p until attacks.size step lag).sumOf { attacks[it] }
    }
    val key = estimateMixKey(chroma)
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
    return MixFeatures(energy, peak, tempo, phase * 20L, first, key?.tonic, windowStartMs, downbeat, phrases,
        key?.minor, score.takeIf { tempo != null } ?: 0.0)
}

internal fun chooseIntelligentMix(old: MixFeatures?, next: MixFeatures?, durationMs: Long): MixDecision {
    if (old == null || next == null || old.rms < .012 || next.rms < .012) return MixDecision.Gapless
    val contrast = maxOf(old.rms, next.rms) / minOf(old.rms, next.rms)
    val ordinary = MixDecision.Overlap((3_600.0 / sqrt(contrast)).toLong().coerceIn(1_150, 3_400),
        headroom = (0.98 / sqrt(old.peak * old.peak + next.peak * next.peak)).coerceIn(.69, 1.0).toFloat())
    if (old.tempo == null || next.tempo == null || old.tempoConfidence < .57 || next.tempoConfidence < .57 ||
        next.beatPhaseMs > 180 || next.firstAudibleMs > 240 || !harmonyAllows(old, next)) return ordinary
    val alignedTempo = listOf(next.tempo * .5, next.tempo, next.tempo * 2).minBy { abs(it - old.tempo) }
    val ratio = alignedTempo / old.tempo
    if (ratio !in .97..1.03) return ordinary
    val beatMs = 60_000.0 / old.tempo
    val grid = old.windowStartMs + (old.downbeatMs ?: old.beatPhaseMs)
    val phraseMs = beatMs * 4
    val ideal = durationMs - phraseMs * 1.25 - grid
    val phrase = old.phraseStartsMs.map { it + old.windowStartMs }
        .lastOrNull { durationMs - it in 1_400..4_200 }
    val earliestBar = kotlin.math.ceil((durationMs - 4_200 - grid) / phraseMs)
    val latestBar = kotlin.math.floor((durationMs - 1_400 - grid) / phraseMs)
    if (phrase == null && earliestBar > latestBar) return ordinary
    val handoff = phrase?.toDouble() ?: (grid + kotlin.math.round(ideal / phraseMs)
        .coerceIn(earliestBar, latestBar) * phraseMs)
    val length = (durationMs - handoff).toLong()
    if (length !in 1_400L..4_200L) return ordinary
    return MixDecision.Overlap(length, next.beatPhaseMs, ratio.toFloat(), ordinary.headroom, beatAligned = true)
}

/** Analyze only authorized storage. A second decoder never contacts a streaming provider. */
internal class IntelligentAutoMix(private val context: Context, private val scope: kotlinx.coroutines.CoroutineScope? = null) {
    private data class Key(val id: String, val uri: String, val modified: Long, val startMs: Long)
    private val cache = LruCache<Key, MixFeatures>(48)
    private val disk = MixAnalysisCache(context.cacheDir)

    private data class DecodedKey(val recording: String, val address: String, val policy: String)
    private class DecodedTarget(val key: DecodedKey, val uri: android.net.Uri, val period: Any,
        val format: androidx.media3.common.Format, val startMs: Long) {
        // Accessed only by the renderer while this target is current.
        var pcm: PcmWindow? = null
        var sealed = false
        var lastUs = Long.MIN_VALUE
    }
    private data class DecodedWindow(val startMs: Long, val features: MixFeatures, val expiresAt: Long)
    private val decoded = LruCache<DecodedKey, List<DecodedWindow>>(8)
    @Volatile private var target: DecodedTarget? = null

    fun selectDecoded(item: MediaItem?, period: Any?, format: androidx.media3.common.Format?, durationMs: Long,
        policy: String, enabled: Boolean, positionMs: Long) {
        if (!enabled || item == null || period == null || format == null || format.drmInitData != null) {
            target = null
            return
        }
        val previous = target
        val uri = item.localConfiguration?.uri ?: run { target = null; return }
        val sameSource = previous?.uri == uri && previous.key.policy == policy && previous.key.recording == item.mediaId
        val key = if (sameSource) requireNotNull(previous).key
            else decodedKey(item, policy) ?: run { target = null; return }
        if (sameSource && previous.format != format) {
            decoded.remove(key)
            target = null
        }
        val outro = durationMs - 22_000L
        val start = when {
            positionMs <= 600L -> 0L
            durationMs >= 30_000L && positionMs in (outro - 2_500)..(outro + 600) -> outro
            else -> {
                if (previous?.key != key || previous.period != period) target = null
                return
            }
        }
        if (previous?.key == key && previous.period == period && previous.format == format && previous.startMs == start) return
        target = DecodedTarget(key, uri, period, format, start)
    }

    fun cancelDecoded() { target = null }

    fun observeDecoded(period: Any?, input: androidx.media3.common.Format, pcm: java.nio.ByteBuffer, timeUs: Long, encoding: Int) {
        val capture = target ?: return
        if (capture.period != period || capture.format != input || capture.sealed ||
            input.channelCount !in 1..2 || input.sampleRate !in 8_000..192_000 ||
            encoding != androidx.media3.common.C.ENCODING_PCM_16BIT || capture.lastUs == timeUs) return
        val offset = timeUs - capture.startMs * 1_000
        if (offset < -180_000L) return
        if (offset < WINDOW_MS * 1_000) {
            if (capture.pcm == null) {
                if (offset > 600_000L) { capture.sealed = true; return }
                capture.pcm = PcmWindow(input.sampleRate, input.channelCount)
            }
            capture.lastUs = timeUs
            capture.pcm?.consume(pcm.duplicate().order(java.nio.ByteOrder.nativeOrder()), offset)
            return
        }
        val samples = capture.pcm ?: return
        capture.pcm = null
        capture.sealed = true
        scope?.launch(AppDispatchers.CpuBounded) {
            val result = samples.features(capture.startMs) ?: return@launch
            if (target !== capture) return@launch
            synchronized(decoded) {
                val valid = decoded.get(capture.key).orEmpty().filter { it.startMs != capture.startMs }
                decoded.put(capture.key, (valid + DecodedWindow(capture.startMs, result,
                    android.os.SystemClock.elapsedRealtime() + 20 * 60_000L)).takeLast(2))
            }
        }
    }

    private fun decodedKey(item: MediaItem, policy: String): DecodedKey? {
        val media = item.localConfiguration ?: return null
        val uri = media.uri
        if (media.drmConfiguration != null) return null
        val adaptive = media.mimeType in setOf(androidx.media3.common.MimeTypes.APPLICATION_MPD,
            androidx.media3.common.MimeTypes.APPLICATION_M3U8) || com.example.service.MusicCache.isManifestRequest(
            androidx.media3.datasource.DataSpec(uri)) || uri.toString().startsWith("data:application/dash+xml;base64,")
        if (!adaptive) return null
        return DecodedKey(item.mediaId, com.example.service.MusicCache.safeTransportKey(uri), policy)
    }

    private fun observed(item: MediaItem, startMs: Long, policy: String): MixFeatures? {
        val key = decodedKey(item, policy) ?: return null
        return decoded.get(key).orEmpty().firstOrNull { it.startMs == startMs &&
            android.os.SystemClock.elapsedRealtime() < it.expiresAt }?.features
    }

    suspend fun plan(old: MediaItem, next: MediaItem, durationMs: Long, policy: String = ""): MixDecision {
        val firstAlbum = old.mediaMetadata.albumTitle?.toString().orEmpty()
        if (firstAlbum.isNotBlank() && firstAlbum.equals(next.mediaMetadata.albumTitle?.toString(), ignoreCase = true) &&
            old.mediaMetadata.artist == next.mediaMetadata.artist) return MixDecision.Gapless
        val protectedVersion = Regex("\\b(live|continuous mix|dj mix)\\b", RegexOption.IGNORE_CASE)
        if (listOf(old, next).any { item ->
            protectedVersion.containsMatchIn(item.mediaMetadata.title?.toString().orEmpty()) ||
                protectedVersion.containsMatchIn(item.mediaMetadata.albumTitle?.toString().orEmpty())
        }) return MixDecision.Gapless
        return kotlinx.coroutines.coroutineScope {
            val outgoing = async {
                observed(old, (durationMs - 22_000L).coerceAtLeast(0), policy)
                    ?: read(old, (durationMs - WINDOW_MS).coerceAtLeast(0))
            }
            val incoming = async { observed(next, 0L, policy) ?: read(next, 0L) }
            val tail = outgoing.await()
            val head = incoming.await()
            if (tail == null || head == null) MixDecision.AwaitingAudio else chooseIntelligentMix(tail, head, durationMs)
        }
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
            if (used < 180 || (0 until used).count { counts[it] >= rate / 100 } < used * .88) return null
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
