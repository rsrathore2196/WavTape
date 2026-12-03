package com.example.playback

import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/** Bounded PCM conversion for a DAC that cannot play the original rate or depth. */
internal class DacLimitedPcm(
    private val inputEncoding: Int,
    private val channelCount: Int,
    private val inputRateHz: Int,
    private val outputRateHz: Int,
    private val outputEncoding: Int,
    private val outputValidBits: Int = BitPerfectPcm.precisionBits(outputEncoding)
) {
    init {
        require(inputRateHz in 44_100..768_000 && outputRateHz in 44_100..768_000)
        require(channelCount in 1..8 && BitPerfectPcm.precisionBits(inputEncoding) > 0)
        require(outputEncoding == C.ENCODING_PCM_16BIT || outputEncoding == C.ENCODING_PCM_24BIT ||
            outputEncoding == C.ENCODING_PCM_32BIT || outputEncoding == C.ENCODING_PCM_FLOAT)
        require(outputValidBits in 1..BitPerfectPcm.precisionBits(outputEncoding))
        require(outputEncoding != C.ENCODING_PCM_FLOAT || outputValidBits == 24)
    }

    private val inputFrameBytes = BitPerfectPcm.bytesPerSample(inputEncoding) * channelCount
    private val outputSampleBytes = BitPerfectPcm.bytesPerSample(outputEncoding)
    private val outputFrameBytes = outputSampleBytes * channelCount
    private val signedLimit = 1L shl (outputValidBits - 1)
    private val filter = if (inputRateHz == outputRateHz) null else WindowedSinc(inputRateHz, outputRateHz, channelCount)
    private val addDither = filter != null || BitPerfectPcm.precisionBits(inputEncoding) > outputValidBits
    private val frame = DoubleArray(channelCount)
    private var inputFrames = 0L
    private var ended = false
    private var ditherState = INITIAL_SEED

    var outputFrames: Long = 0
        private set

    /** Source frames that did not contribute to any submitted output, including in-flight transfers. */
    fun unsubmittedInputFrames(unsubmittedOutputFrames: Long): Long {
        if (unsubmittedOutputFrames !in 0..outputFrames) return -1
        val submitted = outputFrames - unsubmittedOutputFrames
        if (submitted == 0L) return inputFrames
        val lastUsed = filter?.lastInputUsedByOutput(submitted - 1) ?: (submitted - 1)
        return (inputFrames - 1 - lastUsed).coerceAtLeast(0)
    }

    /** Upper bound for the supplied input and any buffered output, including the filter tail. */
    fun destinationCapacityFor(inputBytes: Int): Int {
        require(inputBytes >= 0 && inputBytes % inputFrameBytes == 0)
        val lastInputFrame = inputFrames + inputBytes / inputFrameBytes
        val fullSeconds = lastInputFrame / inputRateHz
        val partialFrames = lastInputFrame % inputRateHz
        val lastOutputFrame = fullSeconds * outputRateHz +
            (partialFrames * outputRateHz + inputRateHz - 1) / inputRateHz
        return Math.toIntExact(Math.multiplyExact(maxOf(1, lastOutputFrame - outputFrames), outputFrameBytes.toLong()))
    }

    /** Convert whole frames and advance both positions. The returned count is in output frames. */
    fun process(input: ByteBuffer, output: ByteBuffer): Int {
        check(!ended)
        require(input.remaining() % inputFrameBytes == 0)
        val firstOutput = outputFrames
        val source = input.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val target = output.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        while (target.remaining() >= outputFrameBytes) {
            if (filter != null && filter.ready(inputFrames)) {
                filter.read(frame, inputFrames)
                writeFrame(target)
            } else if (source.hasRemaining()) {
                readFrame(source)
                if (filter == null) writeFrame(target) else filter.append(frame, inputFrames)
                inputFrames++
            } else {
                break
            }
        }
        input.position(source.position())
        output.position(target.position())
        return Math.toIntExact(outputFrames - firstOutput)
    }

    /** Pad the right side of the final window with silence without adding extra output frames. */
    fun drain(output: ByteBuffer): Boolean {
        ended = true
        val resampler = filter ?: return true
        val target = output.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        while (resampler.hasOutput(inputFrames) && target.remaining() >= outputFrameBytes) {
            resampler.read(frame, inputFrames)
            writeFrame(target)
        }
        output.position(target.position())
        return !resampler.hasOutput(inputFrames)
    }

    fun reset() {
        inputFrames = 0
        outputFrames = 0
        ended = false
        ditherState = INITIAL_SEED
        filter?.reset()
    }

    private fun readFrame(input: ByteBuffer) {
        for (channel in frame.indices) {
            frame[channel] = if (inputEncoding == C.ENCODING_PCM_FLOAT) {
                val value = input.float
                if (value.isFinite()) value.coerceIn(-1f, 1f).toDouble() else 0.0
            } else {
                BitPerfectPcm.readNormalized(input, inputEncoding) / FULL_SCALE_32
            }
        }
    }

    private fun writeFrame(output: ByteBuffer) {
        for (value in frame) {
            if (outputEncoding == C.ENCODING_PCM_FLOAT) {
                output.putFloat(value.coerceIn(-1.0, 1.0).toFloat())
            } else {
                val noise = if (addDither && value != 0.0) dither() - dither() else 0.0
                val sample = (value * signedLimit + noise).roundToLong().coerceIn(-signedLimit, signedLimit - 1)
                    .toInt() shl (32 - outputValidBits)
                when (outputSampleBytes) {
                    2 -> output.putShort((sample shr 16).toShort())
                    4 -> output.putInt(sample)
                    3 -> for (shift in 8..24 step 8) output.put((sample shr shift).toByte())
                }
            }
        }
        outputFrames++
    }

    private fun dither(): Double {
        // Xorshift with a fixed seed keeps chunk boundaries and seeks reproducible.
        ditherState = ditherState xor (ditherState shl 13)
        ditherState = ditherState xor (ditherState ushr 7)
        ditherState = ditherState xor (ditherState shl 17)
        return (ditherState ushr 11) / 9_007_199_254_740_992.0
    }

    private class WindowedSinc(private val inputRate: Int, private val outputRate: Int, private val channels: Int) {
        private val radius = ceil(24 * maxOf(1.0, inputRate.toDouble() / outputRate)).toInt()
        private val taps = 2 * radius
        private val coefficients = makeTable()
        private val history = DoubleArray((taps + 1) * channels)
        private var center = 0L
        private var remainder = 0

        fun lastInputUsedByOutput(outputIndex: Long): Long =
            outputIndex / outputRate * inputRate + outputIndex % outputRate * inputRate / outputRate + radius

        fun ready(inputFrames: Long): Boolean = center + radius < inputFrames

        fun hasOutput(inputFrames: Long): Boolean = center < inputFrames

        fun append(frame: DoubleArray, index: Long) {
            frame.copyInto(history, historyIndex(index))
        }

        fun read(output: DoubleArray, inputFrames: Long) {
            output.fill(0.0)
            val phase = remainder.toDouble() * PHASES / outputRate
            val fraction = phase - phase.toInt()
            val phaseStart = phase.toInt() * taps
            val firstFrame = center - radius + 1
            val left = maxOf(0L, -firstFrame).toInt()
            val right = minOf(taps.toLong(), inputFrames - firstFrame).toInt()
            var sampleOffset = historyIndex(firstFrame + left)
            for (tap in left until right) {
                val base = phaseStart + tap
                val coefficient = coefficients[base]
                val weight = coefficient + (coefficients[base + taps] - coefficient) * fraction
                for (channel in 0 until channels) output[channel] += weight * history[sampleOffset + channel]
                sampleOffset += channels
                if (sampleOffset == history.size) sampleOffset = 0
            }
            // Leave room for interpolation overshoot on near-full-scale material.
            for (channel in 0 until channels) output[channel] *= 0.92
            val phaseAdvance = remainder + inputRate
            center += phaseAdvance / outputRate
            remainder = phaseAdvance % outputRate
        }

        fun reset() {
            center = 0
            remainder = 0
        }

        private fun historyIndex(frame: Long): Int = (frame % (taps + 1)).toInt() * channels

        private fun makeTable(): DoubleArray {
            val table = DoubleArray((PHASES + 1) * taps)
            val passband = 0.92 * minOf(1.0, outputRate.toDouble() / inputRate)
            for (phase in 0..PHASES) {
                val fractionalCenter = phase.toDouble() / PHASES
                val start = phase * taps
                var sum = 0.0
                for (tap in 0 until taps) {
                    val distance = tap - radius + 1 - fractionalCenter
                    val angle = PI * distance / radius
                    val window = 0.35875 + 0.48829 * cos(angle) +
                        0.14128 * cos(2 * angle) + 0.01168 * cos(3 * angle)
                    val sinc = if (distance == 0.0) passband else sin(PI * passband * distance) / (PI * distance)
                    table[start + tap] = window * sinc
                    sum += table[start + tap]
                }
                for (tap in 0 until taps) table[start + tap] /= sum
            }
            return table
        }
    }

    private companion object {
        const val PHASES = 256
        const val FULL_SCALE_32 = 2_147_483_648.0
        const val INITIAL_SEED = 2_809_880_695_735_011_585L
    }
}
