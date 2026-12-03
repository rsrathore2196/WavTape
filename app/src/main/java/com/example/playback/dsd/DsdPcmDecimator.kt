package com.example.playback.dsd

import androidx.annotation.Keep
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Streaming conversion to ordinary float PCM. A bit-domain FIR first rejects
 * ultrasonic energy before decimating to 352.8 kHz. A second FIR removes the
 * remaining noise before reducing to 88.2 kHz. Neither filter is used for
 * native DSD or DoP.
 */
@Keep
internal class DsdPcmDecimator(private val dsdRateHz: Int, private val channels: Int,
    val outputRateHz: Int = 88_200, private val allowNative: Boolean = true) : AutoCloseable {
    init {
        require(DsdFormat.supportsRate(dsdRateHz))
        require(channels in 1..8 && outputRateHz in rates && outputRateHz <= dsdRateHz / 16)
    }

    val inputFrameBytes: Int = channels * 2
    private val secondStageFactor = INTERMEDIATE_RATE / outputRateHz
    private val compensationFrames = (55.5 / secondStageFactor + .5).toInt()
    val maxDrainBytes: Int = (compensationFrames + 1) * channels * 4

    private val frameBytes = channels * 4
    internal val carrierFramesPerPcm = DsdFormat.carrierRateHz(dsdRateHz) / outputRateHz
    private val inputBytesPerStageFrame = dsdRateHz / INTERMEDIATE_RATE / 8
    private val bitWindowBytes = FIRST_STAGE_PERIODS * inputBytesPerStageFrame
    private val bitKernel = bitKernels.computeIfAbsent(dsdRateHz) { makeBitKernel(it, bitWindowBytes) }
    private val bitHistory = Array(channels) { ByteArray(bitWindowBytes * 2) }
    private val pcmHistory = Array(channels) { FloatArray(PCM_TAPS * 2) }
    private var bitWrite = 0
    private var pcmWrite = 0
    private var bytePhase = 0
    private var pcmPhase = 0
    private var warmup = compensationFrames
    private var inputFrames = 0L
    private var outputFrames = 0L
    private var ending = false
    private var nativeHandle = 0L
    private var backendSelected = false

    init { reset() }

    /** Capacity for the full input buffer, rounded up to a complete PCM frame. */
    fun maxOutputBytes(inputBytes: Int): Int {
        require(inputBytes >= 0 && inputBytes % inputFrameBytes == 0)
        val frames = inputBytes.toLong() / inputFrameBytes
        val bound = (frames + carrierFramesPerPcm - 1) / carrierFramesPerPcm * frameBytes
        require(bound <= Int.MAX_VALUE)
        return bound.toInt()
    }

    /** Consume whole carrier frames and return the number of little-endian float PCM bytes appended. */
    fun process(input: ByteBuffer, output: ByteBuffer): Int {
        check(!ending) { "Reset the DSD filter before processing after end of stream" }
        val length = input.remaining()
        require(output.remaining() >= maxOutputBytes(length))
        if (!backendSelected) {
            backendSelected = true
            if (allowNative && input.isDirect && output.isDirect && nativeAvailable) {
                nativeHandle = nativeOpen(channels, inputBytesPerStageFrame, secondStageFactor,
                    compensationFrames, bitKernel, pcmKernel)
            }
        }
        if (nativeHandle != 0L) {
            val frames = length / inputFrameBytes
            val written = runNative(input, frames, output)
            inputFrames += frames
            input.position(input.limit())
            return written
        }
        val sink = output.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val initial = sink.position()
        var position = input.position()
        while (position < input.limit()) {
            inputFrames++
            for (half in 0..1) {
                for (channel in 0 until channels) {
                    putBitByte(channel, input.get(position + channel * 2 + half))
                }
                advanceByte(sink)
            }
            position += inputFrameBytes
        }
        input.position(position)
        output.position(sink.position())
        return sink.position() - initial
    }

    /** Finish the causal filter without adding frames beyond the original duration. */
    fun drain(output: ByteBuffer): Int {
        ending = true
        val expected = (inputFrames + carrierFramesPerPcm - 1) / carrierFramesPerPcm
        if (nativeHandle != 0L) {
            val start = output.position()
            while (outputFrames < expected && output.remaining() >= frameBytes) {
                runNative(null, carrierFramesPerPcm, output)
            }
            return output.position() - start
        }
        val sink = output.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val initial = sink.position()
        while (outputFrames < expected && sink.remaining() >= frameBytes) {
            for (channel in 0 until channels) putBitByte(channel, QUIET_BYTE)
            advanceByte(sink)
        }
        output.position(sink.position())
        return sink.position() - initial
    }

    /** Return the number of delayed PCM frames preceding the aligned target.
     * Use the same filter phase and arithmetic as continuous playback. */
    fun prime(history: ByteBuffer, firstFrame: Long): Int {
        check(inputFrames == 0L && history.remaining() % inputFrameBytes == 0)
        val firstHistoryFrame = firstFrame - history.remaining() / inputFrameBytes
        require(firstHistoryFrame >= 0)
        val atPhase = (firstHistoryFrame % carrierFramesPerPcm).toInt()
        val preceding = if (atPhase == 0) history else ByteBuffer.allocateDirect(atPhase * inputFrameBytes + history.remaining()).apply {
            repeat(atPhase * inputFrameBytes) { put(QUIET_BYTE) }
            put(history)
            flip()
        }
        val count = preceding.remaining() / inputFrameBytes
        val warmed = if (count == 0) 0 else {
            val discarded = ByteBuffer.allocateDirect(maxOutputBytes(preceding.remaining()))
            process(preceding, discarded) / frameBytes
        }
        return ((count + carrierFramesPerPcm - 1) / carrierFramesPerPcm - warmed).coerceAtLeast(0)
    }

    fun shiftToPcmFrame(firstFrame: Long): Long =
        (carrierFramesPerPcm - firstFrame % carrierFramesPerPcm) % carrierFramesPerPcm

    fun reset() {
        bitHistory.forEach { it.fill(QUIET_BYTE) }
        pcmHistory.forEach { it.fill(0f) }
        bitWrite = 0
        pcmWrite = 0
        bytePhase = 0
        pcmPhase = 0
        if (nativeHandle != 0L) nativeReset(nativeHandle)
        warmup = compensationFrames
        inputFrames = 0
        outputFrames = 0
        ending = false
    }

    private fun runNative(input: ByteBuffer?, frames: Int, output: ByteBuffer): Int {
        val written = nativeProcess(nativeHandle, input, input?.position() ?: 0, frames, channels,
            output, output.position(), output.remaining())
        check(written >= 0 && written % frameBytes == 0)
        output.position(output.position() + written)
        outputFrames += written / frameBytes
        return written
    }

    internal val usingNative: Boolean get() = nativeHandle != 0L

    override fun close() {
        if (nativeHandle != 0L) nativeClose(nativeHandle)
        nativeHandle = 0L
    }

    private external fun nativeOpen(channels: Int, firstFactor: Int, secondFactor: Int, warmup: Int,
        bitKernel: FloatArray, pcmKernel: FloatArray): Long
    private external fun nativeProcess(handle: Long, input: ByteBuffer?, offset: Int, frames: Int, channels: Int,
        output: ByteBuffer, position: Int, remaining: Int): Int
    private external fun nativeReset(handle: Long)
    private external fun nativeClose(handle: Long)

    private fun putBitByte(channel: Int, value: Byte) {
        val ring = bitHistory[channel]
        ring[bitWrite] = value
        ring[bitWrite + bitWindowBytes] = value
    }

    private fun advanceByte(output: ByteBuffer) {
        if (++bitWrite == bitWindowBytes) bitWrite = 0
        if (++bytePhase < inputBytesPerStageFrame) return
        bytePhase = 0
        for (channel in 0 until channels) {
            val input = bitHistory[channel]
            var value = 0f
            for (index in 0 until bitWindowBytes) {
                value += bitKernel[(index shl 8) or (input[bitWrite + index].toInt() and 255)]
            }
            val history = pcmHistory[channel]
            history[pcmWrite] = value
            history[pcmWrite + PCM_TAPS] = value
        }
        if (++pcmWrite == PCM_TAPS) pcmWrite = 0
        if (++pcmPhase < secondStageFactor) return
        pcmPhase = 0
        if (warmup > 0) {
            warmup--
            return
        }
        for (channel in 0 until channels) {
            val history = pcmHistory[channel]
            var value = 0f
            for (tap in 0 until PCM_TAPS / 2) {
                value += pcmKernel[tap] * (history[pcmWrite + tap] + history[pcmWrite + PCM_TAPS - 1 - tap])
            }
            // DSD can contain peaks above its nominal reference level. Avoid
            // spending all of the converted PCM headroom on that noise.
            output.putFloat((value * 0.5f).coerceIn(-1f, 1f))
        }
        outputFrames++
    }

    companion object {
        internal fun selectOutputRate(dsdRate: Int, advertised: IntArray, active: Int?, direct: (Int) -> Boolean): Int {
            val compatible = rates.filter { it <= dsdRate / 16 && it in advertised }
            return active?.takeIf { it in compatible }
                ?: compatible.lastOrNull(direct) ?: compatible.firstOrNull() ?: 88_200
        }
        const val INTERMEDIATE_RATE = 352_800
        const val FIRST_STAGE_PERIODS = 12
        const val PCM_TAPS = 100
        const val QUIET_BYTE: Byte = 0x69
        val rates = listOf(88_200, 176_400, 352_800)
        val nativeAvailable by lazy { runCatching { System.loadLibrary("wavtape_audio") }.isSuccess }
        val bitKernels = ConcurrentHashMap<Int, FloatArray>()
        val pcmKernel = lowPass(PCM_TAPS, 28_500, INTERMEDIATE_RATE).map(Double::toFloat).toFloatArray()

        fun lowPass(taps: Int, cutOff: Int, rate: Int): DoubleArray {
            val frequency = cutOff.toDouble() / rate
            val result = DoubleArray(taps) { index ->
                val offset = index - (taps - 1) / 2.0
                val phase = 2 * PI * index / (taps - 1)
                val window = 0.42 - 0.5 * cos(phase) + 0.08 * cos(2 * phase)
                if (offset == 0.0) 2 * frequency * window
                else sin(2 * PI * frequency * offset) / (PI * offset) * window
            }
            val sum = result.sum()
            for (index in result.indices) result[index] /= sum
            return result
        }

        fun makeBitKernel(rate: Int, bytes: Int): FloatArray {
            val filter = lowPass(bytes * 8, 88_200, rate)
            return FloatArray(bytes * 256) { entry ->
                val offset = (entry ushr 8) * 8
                var sum = 0.0
                for (bit in 0..7) {
                    val tap = filter[offset + bit]
                    sum += if (entry and (0x80 ushr bit) == 0) -tap else tap
                }
                sum.toFloat()
            }
        }
    }
}
