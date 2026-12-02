package com.example.playback

import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** PCM integer samples are left-aligned when widened. FLOAT can preserve at most 24 valid integer bits. */
internal object BitPerfectPcm {
    private const val PCM24_SCALE = 8_388_608f
    private const val PCM32_SCALE = 2_147_483_648.0
    private const val MEDIA3_PCM32_MAX = 2_147_483_647.0
    private val integerOutputEncodings = intArrayOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)

    /** Select the convention of the known producer rather than inferring it from samples. */
    enum class FloatScaling { NORMALIZED, MEDIA3_INTEGER }

    fun precisionBits(encoding: Int): Int = when (encoding) {
        C.ENCODING_PCM_8BIT -> 8
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> 16
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 24
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> 32
        else -> 0
    }

    private fun storageBytes(encoding: Int): Int = if (encoding == C.ENCODING_PCM_FLOAT) 4 else precisionBits(encoding) / 8

    fun bytesPerSample(encoding: Int): Int = storageBytes(encoding)

    fun candidateEncodings(source: Int, bits: Int): List<Int> {
        if (bits !in 1..precisionBits(source)) return emptyList()
        // Prefer the smallest integer subslot that preserves the source. If the
        // decoder uses a wider word, repacking still checks every discarded bit.
        val compatible = integerOutputEncodings.filter { canConvertExactly(source, it, bits) }
        return if (canConvertExactly(source, C.ENCODING_PCM_FLOAT, bits)) compatible + C.ENCODING_PCM_FLOAT else compatible
    }

    fun canConvertExactly(from: Int, to: Int, validBits: Int): Boolean =
        validBits in 1..minOf(precisionBits(from), precisionBits(to)) &&
            (from == to || to in integerOutputEncodings || to == C.ENCODING_PCM_FLOAT)

    fun repack24(input: ByteBuffer, output: ByteBuffer) =
        convertExact(input, output, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_24BIT, 24)

    /** Convert to little-endian Android PCM. Commit positions only on success. */
    fun convertExact(
        input: ByteBuffer,
        output: ByteBuffer,
        from: Int,
        to: Int,
        validBits: Int,
        floatScaling: FloatScaling = FloatScaling.NORMALIZED
    ) {
        require(from != to && canConvertExactly(from, to, validBits))
        val inputBytes = storageBytes(from)
        val outputBytes = storageBytes(to)
        require(input.remaining() % inputBytes == 0 && input.remaining() / inputBytes <= output.remaining() / outputBytes)
        val source = input.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val target = output.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val shift = 32 - outputBytes * 8
        while (source.hasRemaining()) {
            val sample = readSourceSample(source, from, validBits, floatScaling)
            if (to == C.ENCODING_PCM_FLOAT) {
                val value = (sample / PCM32_SCALE).toFloat()
                require(value.toDouble() * PCM32_SCALE == sample.toDouble()) { "Inexact float PCM output" }
                target.putFloat(value)
            } else {
                val value = sample shr shift
                for (index in 0 until outputBytes) target.put((value shr (8 * index)).toByte())
            }
        }
        output.position(target.position())
        input.position(input.limit())
    }

    /** Inspect identity copies whose storage precision exceeds the declared source precision. */
    fun validateExact(
        input: ByteBuffer,
        encoding: Int,
        validBits: Int,
        floatScaling: FloatScaling = FloatScaling.NORMALIZED
    ) {
        require(validBits in 1..precisionBits(encoding) && input.remaining() % storageBytes(encoding) == 0)
        if (encoding != C.ENCODING_PCM_FLOAT && validBits == precisionBits(encoding)) return
        val source = input.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        while (source.hasRemaining()) readSourceSample(source, encoding, validBits, floatScaling)
    }

    /** A decoded lossy float stream need not occupy an integer sample grid.
     * When carried as float, require finite in-range samples without rewriting their bits. */
    fun validateFiniteFloatIdentity(input: ByteBuffer) {
        require(input.remaining() % 4 == 0)
        val source = input.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        while (source.hasRemaining()) {
            val sample = source.float
            require(sample.isFinite() && sample >= -1f && sample <= 1f) { "Invalid float PCM" }
        }
    }

    private fun readSourceSample(buffer: ByteBuffer, encoding: Int, validBits: Int, floatScaling: FloatScaling): Int {
        val sample = readNormalized(buffer, encoding, floatScaling)
        val padding = 32 - validBits
        require((sample shr padding shl padding) == sample) { "PCM disagrees with the source precision" }
        return sample
    }

    /** Normalize one sample to a signed, left-aligned integer without loss. */
    fun readNormalized(buffer: ByteBuffer, encoding: Int, floatScaling: FloatScaling = FloatScaling.NORMALIZED): Int {
        if (encoding == C.ENCODING_PCM_FLOAT) {
            val sample = buffer.float
            require(sample.isFinite() && sample >= -1f && sample < 1f) { "Invalid float PCM" }
            val recovered = when (floatScaling) {
                FloatScaling.NORMALIZED -> (sample * PCM24_SCALE).roundToInt()
                FloatScaling.MEDIA3_INTEGER -> (sample * (MEDIA3_PCM32_MAX / 256.0)).roundToInt()
            }
            require(recovered in -8_388_608..8_388_607) { "Float PCM exceeds 24-bit range" }
            val expected = when (floatScaling) {
                FloatScaling.NORMALIZED -> recovered / PCM24_SCALE
                FloatScaling.MEDIA3_INTEGER -> ((recovered shl 8) / MEDIA3_PCM32_MAX).toFloat()
            }
            require(expected == sample) { "Float PCM is not an exact 24-bit integer sample" }
            return recovered shl 8
        }
        if (encoding == C.ENCODING_PCM_8BIT) return ((buffer.get().toInt() and 255) - 128) shl 24
        val bigEndian = encoding == C.ENCODING_PCM_16BIT_BIG_ENDIAN || encoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN ||
            encoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN
        val bytes = storageBytes(encoding)
        require(bytes in 2..4)
        var value = 0
        for (index in 0 until bytes) {
            val shift = if (bigEndian) 24 - index * 8 else (4 - bytes + index) * 8
            value = value or ((buffer.get().toInt() and 255) shl shift)
        }
        return value
    }
}
