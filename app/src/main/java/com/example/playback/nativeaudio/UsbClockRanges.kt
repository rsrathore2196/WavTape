package com.example.playback.nativeaudio

/** Bounded UAC2 clock-frequency RANGE response parser. */
internal object UsbClockRanges {
    fun parse(bytes: ByteArray, length: Int, candidates: List<Int>): List<Int> {
        if (length !in 14..bytes.size) return emptyList()
        val count = (bytes[0].toInt() and 255) or ((bytes[1].toInt() and 255) shl 8)
        if (count !in 1..16 || 2 + count * 12 != length) return emptyList()
        val rates = LinkedHashSet<Int>()
        for (index in 0 until count) {
            val offset = 2 + index * 12
            val minimum = little32(bytes, offset) ?: return emptyList()
            val maximum = little32(bytes, offset + 4) ?: return emptyList()
            val resolution = little32(bytes, offset + 8) ?: return emptyList()
            if (minimum <= 0 || maximum < minimum) return emptyList()
            if (minimum == maximum && minimum in 8_000..768_000L) rates.add(minimum.toInt())
            else candidates.take(32).filterTo(rates) {
                val value = it.toLong()
                value in 8_000..768_000L && value in minimum..maximum &&
                    (resolution == 0L || (value - minimum) % resolution == 0L)
            }
        }
        return rates.toList()
    }

    fun little32(bytes: ByteArray, offset: Int): Long? {
        if (offset < 0 || offset > bytes.size - 4) return null
        var value = 0L
        for (index in 0..3) value = value or ((bytes[offset + index].toInt() and 255).toLong() shl (8 * index))
        return value
    }
}
