package com.example.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes

/** Decoder output is validated independently of the request and output backend. */
internal object FlacPrecisionRecovery {
    const val DECODER_NAME = "c2.android.flac.decoder"

    fun eligible(format: Format): Boolean = isLosslessCodec(format) && format.drmInitData == null && format.sourceBitDepth() in 17..32

    private fun isLosslessCodec(format: Format) =
        format.sampleMimeType == MimeTypes.AUDIO_FLAC || format.sampleMimeType == MimeTypes.AUDIO_ALAC

    fun preferredPcmEncoding(format: Format, decoder: String? = null): Int? {
        if (!isLosslessCodec(format) || format.drmInitData != null) return null
        return when (format.sourceBitDepth()) {
            in 1..16 -> C.ENCODING_PCM_16BIT
            in 17..24 -> if (format.sampleMimeType == MimeTypes.AUDIO_ALAC && decoder != null)
                C.ENCODING_PCM_24BIT else C.ENCODING_PCM_FLOAT
            in 25..32 -> if (decoder != null && decoder != DECODER_NAME && decoder != "OMX.google.flac.decoder")
                C.ENCODING_PCM_32BIT else null
            else -> null
        }
    }

    fun shouldDrainAndReopen(
        format: Format, currentDecoder: String?, pcmEncoding: Int, available: Boolean, attempted: Boolean,
        replacement: String = DECODER_NAME
    ): Boolean {
        if (!available || attempted || currentDecoder == null || currentDecoder == replacement || !eligible(format)) return false
        if (format.sourceBitDepth() > 24 && preferredPcmEncoding(format, replacement) != C.ENCODING_PCM_32BIT) return false
        val observedBits = BitPerfectPcm.precisionBits(pcmEncoding)
        return observedBits > 0 && observedBits < format.sourceBitDepth()
    }
}
