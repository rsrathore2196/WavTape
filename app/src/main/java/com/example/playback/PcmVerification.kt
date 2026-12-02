package com.example.playback

import androidx.media3.common.C
import com.example.playback.nativeaudio.NativePcmKind

internal enum class PcmVerification { UNAVAILABLE, NEGOTIATING, APP_PCM_PRESERVED, ANDROID_VERIFIED,
    USB_TRANSPORT_VERIFIED, PHYSICAL_VERIFIED, EXCLUSIVE_STREAM, DAC_LIMITED, PRECISION_REDUCED, FAILED }

/** Scope submitted PCM to the active renderer period and source, including seeks within a period. */
internal data class PcmPlaybackIdentity(val period: Any, val trackId: String, val uri: String, val generation: Long) {
    fun isSourceOf(path: SignalPathState): Boolean =
        period == path.outputPeriod && trackId == path.trackId && uri == path.streamUri

    fun isCurrent(path: SignalPathState): Boolean = generation == path.pcmGeneration && isSourceOf(path)
}

@ConsistentCopyVisibility
data class SubmittedPcm internal constructor(
    internal val owner: PcmPlaybackIdentity,
    internal val source: StreamQualityBadge,
    internal val decoderEncoding: Int,
    internal val outputEncoding: Int,
    internal val sampleRate: Int,
    internal val channels: Int
) {
    internal fun matches(path: SignalPathState): Boolean =
        owner.isCurrent(path) &&
            source.verified && source.lossless && path.quality.verified && path.quality.lossless &&
            source.codec == path.quality.codec && source.bitDepth > 0 && source.bitDepth == path.quality.bitDepth &&
            source.sampleRateHz == sampleRate && path.quality.sampleRateHz == sampleRate &&
            sampleRate > 0 && sampleRate == path.inputRateHz && sampleRate == path.outputRateHz &&
            channels > 0 && channels == path.sourceChannels && channels == path.decoderChannels && channels == path.outputChannels &&
            decoderEncoding == path.decoderEncoding && outputEncoding == path.outputEncoding &&
            BitPerfectPcm.canConvertExactly(decoderEncoding, outputEncoding, source.bitDepth)
}

internal fun SignalPathState.verifyPcm(): PcmVerification {
    if (pcmVerificationFailed) return PcmVerification.FAILED
    if (dacLimited) return PcmVerification.DAC_LIMITED
    if (sourcePrecisionReduced) return PcmVerification.PRECISION_REDUCED
    if (appVolume == 1f && !dspActive && !skipSilenceActive && !spatialActive && !eqActive &&
        !appResampling && playbackSpeed == 1f && pitch == 1f && submittedPcm?.matches(this) == true &&
        outputEncoding != C.ENCODING_INVALID) {
        if (outputRouteVerified) {
            when (nativeKind) {
                NativePcmKind.USB -> if (nativeTransportHealthy) {
                    return if (physicalEvidence != null) PcmVerification.PHYSICAL_VERIFIED
                        else PcmVerification.USB_TRANSPORT_VERIFIED
                }
                NativePcmKind.AAUDIO -> if (nativeTransportHealthy) return PcmVerification.EXCLUSIVE_STREAM
                NativePcmKind.ANDROID_MIXER, null -> if (directApproved) return PcmVerification.ANDROID_VERIFIED
            }
        }
        return PcmVerification.APP_PCM_PRESERVED
    }
    if (bitPerfectRequested && (!bitPerfectBypassActive || outputRateHz <= 0 ||
            (mode == "Direct" && !outputRouteVerified) ||
            (nativeKind in setOf(NativePcmKind.USB, NativePcmKind.AAUDIO) && !nativeTransportHealthy))) return PcmVerification.NEGOTIATING
    return PcmVerification.UNAVAILABLE
}
