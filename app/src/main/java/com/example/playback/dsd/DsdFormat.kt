package com.example.playback.dsd

internal object DsdFormat {
    const val MIME = "audio/x-wavtape-dsd"
    const val BITS_PER_FRAME = 16

    fun supportsRate(rateHz: Int): Boolean = when (rateHz) {
        2_822_400, 5_644_800, 11_289_600, 22_579_200, 45_158_400 -> true
        else -> false
    }

    /** Each frame holds two MSB-first DSD bytes per channel, in the original channel order. */
    fun carrierRateHz(rateHz: Int): Int = rateHz / BITS_PER_FRAME
}
