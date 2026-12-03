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
        if (decoder == LosslessSoftwareCodec.NAME) return LosslessSoftwareCodec.stream(format)?.encoding
        return when (format.sourceBitDepth()) {
            in 1..16 -> C.ENCODING_PCM_16BIT
            in 17..24 -> if (format.sampleMimeType == MimeTypes.AUDIO_ALAC && decoder != null)
                C.ENCODING_PCM_24BIT else C.ENCODING_PCM_FLOAT
            in 25..32 -> if (decoder != null && decoder != DECODER_NAME && decoder != "OMX.google.flac.decoder")
                C.ENCODING_PCM_32BIT else null
            else -> null
        }
    }

    fun measuredPrecisionReduced(format: Format, pcmEncoding: Int): Boolean {
        if (!eligible(format)) return false
        val observedBits = BitPerfectPcm.precisionBits(pcmEncoding)
        return observedBits > 0 && observedBits < format.sourceBitDepth()
    }
}
