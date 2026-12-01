package com.example.playback

import androidx.media3.common.C
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

internal data class AdaptiveInput(val recordingId: String, val periodUid: Any, val epoch: Long)

internal object AdaptiveAudioInput {
    private val selection = MutableStateFlow<AdaptiveInput?>(null)
    private var epoch = 0L
    val current = selection.asStateFlow()
    @Volatile var capture: AdaptiveInput? = null
    @Volatile var effectOwner: AdaptiveInput? = null
    @Volatile var latest: AdaptivePcmMeter? = null

    // The service selects on the application looper. The renderer reads these references without locking.
    fun select(track: String?, period: Any?, discontinuity: Boolean = false) {
        val previous = selection.value
        if (!discontinuity && previous?.recordingId == track && previous?.periodUid == period) return
        capture = null
        effectOwner = null
        latest = null
        selection.value = if (track == null || period == null) null else AdaptiveInput(track, period, ++epoch)
    }
}

internal data class AdaptiveAnalysis(
    val sequence: Long,
    val frames: Int,
    val rate: Int,
    val channels: Int,
    val bass: Float,
    val lowMid: Float,
    val mid: Float,
    val treble: Float,
    val rmsDb: Float,
    val peakDb: Float,
    val crestDb: Float,
    val dynamicSpanDb: Float,
    val clippedFraction: Float,
    val stereoCorrelation: Float?,
    val channelBalanceDb: Float?
) {
    val usable get() = frames >= 1_024 && rmsDb > -50f
    val hot get() = peakDb > -.7f && (crestDb < 9f || clippedFraction >= .003f)
}

/** PCM reader owned by one renderer. Reads the buffer absolutely without changing position or byte order.
 * Samples one short full-rate burst per 4,096 frames so treble does not alias. The single-slot
 * mailbox exposes only aggregate sums and drops an overlapping read instead of waiting. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AdaptivePcmMeter {
    private val low = FloatArray(8)
    private val lower = FloatArray(8)
    private val upper = FloatArray(8)
    private var owner: AdaptiveInput? = null
    private var rate = 0
    private var channels = 0
    private var encoding = 0
    private var stridePosition = 0
    private var windowFrames = 0
    private var frames = 0
    private var clips = 0
    private var power = 0f
    private var peak = 0f
    private var bass = 0f
    private var lowMid = 0f
    private var mid = 0f
    private var treble = 0f
    private var leftPower = 0f
    private var rightPower = 0f
    private var cross = 0f
    private var burstPower = 0f
    private var quietBurst = Float.POSITIVE_INFINITY
    private var loudBurst = 0f
    private var aLow = 0f
    private var aLower = 0f
    private var aUpper = 0f

    @Volatile private var stamp = 0L
    private var publishedOwner: AdaptiveInput? = null
    private var publishedRate = 0
    private var publishedChannels = 0
    private var publishedFrames = 0
    // Written only while the stamp is odd. The reader copies this fixed-size mailbox.
    private val published = FloatArray(12)

    fun reset() {
        stamp++
        publishedOwner = null
        stamp++
        owner = null
        windowFrames = 0
        stridePosition = 0
        clearSums()
    }

    private fun clearSums() {
        frames = 0
        clips = 0
        power = 0f
        peak = 0f
        bass = 0f
        lowMid = 0f
        mid = 0f
        treble = 0f
        leftPower = 0f
        rightPower = 0f
        cross = 0f
        burstPower = 0f
        quietBurst = Float.POSITIVE_INFINITY
        loudBurst = 0f
    }

    fun capture(target: AdaptiveInput, buffer: ByteBuffer, sampleRate: Int, channelCount: Int, pcm: Int) {
        val width = when (pcm) {
            C.ENCODING_PCM_8BIT -> 1
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 2
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 4
            else -> return
        }
        if (sampleRate !in 8_000..384_000 || channelCount !in 1..8) return
        if (target != owner || rate != sampleRate || channels != channelCount || encoding != pcm) {
            reset()
            owner = target
            rate = sampleRate
            channels = channelCount
            encoding = pcm
            aLow = coefficient(150, rate)
            aLower = coefficient(550, rate)
            aUpper = coefficient(3_500, rate)
        }
        val bigEndian = pcm == C.ENCODING_PCM_16BIT_BIG_ENDIAN ||
            pcm == C.ENCODING_PCM_24BIT_BIG_ENDIAN || pcm == C.ENCODING_PCM_32BIT_BIG_ENDIAN
        val frameSize = channels * width
        val offset = buffer.position()
        val available = buffer.remaining() / frameSize
        var consumed = 0
        // Bound work even for a large decode buffer. Remaining frames are part of
        // the original playback buffer and are unaffected by the sampler.
        while (consumed < minOf(available, 24_576)) {
            if (stridePosition >= BURST) {
                val skip = minOf(available - consumed, STRIDE - stridePosition)
                consumed += skip
                windowFrames += skip
                stridePosition += skip
                if (stridePosition == STRIDE) stridePosition = 0
            } else {
                if (stridePosition == 0) {
                    low.fill(0f); lower.fill(0f); upper.fill(0f)
                    burstPower = 0f
                }
                val measured = stridePosition >= WARMUP
                var left = 0f
                var right = 0f
                for (channel in 0 until channels) {
                    val sample = sample(buffer, offset + consumed * frameSize + channel * width, width, pcm, bigEndian)
                    val lo = low[channel] + aLow * (sample - low[channel])
                    val lm = lower[channel] + aLower * (sample - lower[channel])
                    val hi = upper[channel] + aUpper * (sample - upper[channel])
                    low[channel] = lo; lower[channel] = lm; upper[channel] = hi
                    if (measured) {
                        val energy = sample * sample
                        power += energy
                        burstPower += energy
                        peak = max(peak, abs(sample))
                        if (abs(sample) >= .999f) clips++
                        bass += lo * lo
                        lowMid += (lm - lo) * (lm - lo)
                        mid += (hi - lm) * (hi - lm)
                        treble += (sample - hi) * (sample - hi)
                        if (channel == 0) left = sample
                        if (channel == 1) right = sample
                    }
                }
                if (measured) {
                    frames++
                    if (channels == 2) {
                        leftPower += left * left
                        rightPower += right * right
                        cross += left * right
                    }
                }
                consumed++
                windowFrames++
                stridePosition++
                if (stridePosition == BURST) {
                    val mean = burstPower / ((BURST - WARMUP) * channels)
                    if (mean > 1e-6f) quietBurst = minOf(quietBurst, mean)
                    loudBurst = max(loudBurst, mean)
                }
            }
            if (windowFrames >= max(rate, STRIDE * 4) && stridePosition == 0) {
                publish(target)
                windowFrames = 0
                clearSums()
            }
        }
    }

    private fun publish(target: AdaptiveInput) {
        stamp++
        publishedOwner = target
        publishedRate = rate
        publishedChannels = channels
        publishedFrames = frames
        published[0] = bass
        published[1] = lowMid
        published[2] = mid
        published[3] = treble
        published[4] = power
        published[5] = peak
        published[6] = clips.toFloat()
        published[7] = leftPower
        published[8] = rightPower
        published[9] = cross
        published[10] = quietBurst
        published[11] = loudBurst
        stamp++
    }

    fun snapshot(target: AdaptiveInput): AdaptiveAnalysis? {
        val start = stamp
        if (start and 1L != 0L || publishedOwner != target) return null
        val observedFrames = publishedFrames
        val observedRate = publishedRate
        val observedChannels = publishedChannels
        val values = published.copyOf()
        if (start != stamp || observedFrames == 0) return null
        val energy = (values[0] + values[1] + values[2] + values[3]).coerceAtLeast(1e-12f)
        val rms = amplitudeDb(sqrt(values[4] / (observedFrames * observedChannels)))
        val peak = amplitudeDb(values[5])
        val stereo = observedChannels == 2 && values[7] > 1e-6f && values[8] > 1e-6f
        return AdaptiveAnalysis(start, observedFrames, observedRate, observedChannels,
            values[0] / energy, values[1] / energy, values[2] / energy, values[3] / energy, rms, peak, peak - rms,
            if (values[10].isFinite()) 10f * log10((values[11] / values[10]).coerceAtLeast(1f)) else 0f,
            values[6] / (observedFrames * observedChannels),
            if (stereo) (values[9] / sqrt(values[7] * values[8])).coerceIn(-1f, 1f) else null,
            if (stereo) 10f * log10(values[7] / values[8]) else null)
    }

    private companion object {
        const val STRIDE = 4_096
        const val BURST = 672
        const val WARMUP = 128
        fun coefficient(hz: Int, rate: Int) = (1 - exp(-2 * PI * minOf(hz.toDouble(), rate * .35) / rate)).toFloat()
        fun amplitudeDb(amplitude: Float) = 20f * log10(amplitude.coerceAtLeast(1e-6f))
        fun sample(buffer: ByteBuffer, pos: Int, width: Int, pcm: Int, big: Boolean): Float {
            if (width == 1) return ((buffer.get(pos).toInt() and 255) - 128) / 128f
            var bits = 0
            for (byte in 0 until width) {
                bits = bits or ((buffer.get(pos + byte).toInt() and 255) shl (8 * if (big) width - 1 - byte else byte))
            }
            return when (pcm) {
                C.ENCODING_PCM_FLOAT -> Float.fromBits(bits).let { if (it.isFinite()) it.coerceIn(-4f, 4f) else 0f }
                else -> ((bits shl (32 - width * 8)) / 2147483648f)
            }
        }
    }
}
