package com.example.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes

/** The platform C2 FLAC decoder can deliver float words with all 24 integer bits. */
internal object FlacPrecisionRecovery {
    const val DECODER_NAME = "c2.android.flac.decoder"

    fun eligible(format: Format): Boolean = format.sampleMimeType == MimeTypes.AUDIO_FLAC &&
        format.drmInitData == null && format.sourceBitDepth() in 17..24

    fun preferredPcmEncoding(format: Format): Int? {
        if (format.sampleMimeType != MimeTypes.AUDIO_FLAC && format.sampleMimeType != MimeTypes.AUDIO_ALAC) return null
        return when (format.sourceBitDepth()) {
            in 1..16 -> C.ENCODING_PCM_16BIT
            in 17..24 -> C.ENCODING_PCM_FLOAT
            // Android has no codec-wide capability for 32-bit integer PCM.
            // Accept it if a decoder delivers it, rather than requesting float.
            else -> null
        }
    }

    fun shouldDrainAndReopen(
        format: Format, currentDecoder: String?, pcmEncoding: Int, available: Boolean, attempted: Boolean
    ): Boolean {
        if (!available || attempted || currentDecoder == null || currentDecoder == DECODER_NAME || !eligible(format)) return false
        val observedBits = BitPerfectPcm.precisionBits(pcmEncoding)
        return observedBits > 0 && observedBits < format.sourceBitDepth()
    }
}
