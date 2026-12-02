package com.example.playback

import androidx.media3.common.C
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** PCM integer samples are left-aligned when widened. FLOAT can preserve at most 24 valid integer bits. */
internal object BitPerfectPcm {
    private val integerOutputEncodings = intArrayOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)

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
        return if (source == C.ENCODING_PCM_FLOAT) compatible + source else compatible
    }

    fun canConvertExactly(from: Int, to: Int, validBits: Int): Boolean =
        validBits in 1..minOf(precisionBits(from), precisionBits(to)) &&
            (from == to || to in integerOutputEncodings ||
                to == C.ENCODING_PCM_FLOAT && precisionBits(from) <= 24)

    fun repack24(input: ByteBuffer, output: ByteBuffer) =
        convertExact(input, output, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_24BIT, 24)

    /** Convert to a little-endian Android integer PCM encoding. Commit positions only on success. */
    fun convertExact(input: ByteBuffer, output: ByteBuffer, from: Int, to: Int, validBits: Int) {
        require(from != to && to in integerOutputEncodings && canConvertExactly(from, to, validBits))
        val inputBytes = storageBytes(from)
        val outputBytes = storageBytes(to)
        require(input.remaining() % inputBytes == 0 && input.remaining() / inputBytes <= output.remaining() / outputBytes)
        val source = input.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val target = output.duplicate()
        val shift = 32 - outputBytes * 8
        while (source.hasRemaining()) {
            val sample = readNormalized(source, from)
            require((sample shr shift shl shift) == sample) { "PCM conversion would discard valid bits" }
            val value = sample shr shift
            for (index in 0 until outputBytes) target.put((value shr (8 * index)).toByte())
        }
        output.position(target.position())
        input.position(input.limit())
    }

    /** Normalize one sample to a signed, left-aligned integer without rounding. */
    fun readNormalized(buffer: ByteBuffer, encoding: Int): Int {
        if (encoding == C.ENCODING_PCM_FLOAT) {
            val sample = buffer.float
            val scaled = sample * 8388608f
            require(sample.isFinite() && sample >= -1f && sample < 1f &&
                scaled in -8388608f..8388607f && scaled == scaled.toInt().toFloat()) {
                "Float PCM is not an exact 24-bit integer sample"
            }
            return scaled.toInt() shl 8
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
