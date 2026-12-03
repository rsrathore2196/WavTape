package com.example.playback

import androidx.media3.common.C
import com.example.playback.nativeaudio.NativePcmKind

internal enum class PcmVerification { UNAVAILABLE, NEGOTIATING, APP_PCM_PRESERVED, ANDROID_VERIFIED,
    USB_TRANSPORT_VERIFIED, PHYSICAL_VERIFIED, DECODED_PCM_VERIFIED, DECODED_PCM_ANDROID, DECODED_PCM_EXCLUSIVE,
    DSD_NATIVE_VERIFIED, DSD_DOP_VERIFIED, DSD_PHYSICAL_VERIFIED, DOP_PHYSICAL_VERIFIED, DSD_CONVERTED,
    EXCLUSIVE_STREAM, DAC_LIMITED, PRECISION_REDUCED, FAILED }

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
            source.verified && path.quality.verified && source.lossless == path.quality.lossless &&
            source.codec == path.quality.codec && source.bitDepth == path.quality.bitDepth &&
            (!source.lossless || source.bitDepth > 0) &&
            source.sampleRateHz == sampleRate && path.quality.sampleRateHz == sampleRate &&
            sampleRate > 0 && sampleRate == path.inputRateHz && sampleRate == path.outputRateHz &&
            channels > 0 && channels == path.sourceChannels && channels == path.decoderChannels && channels == path.outputChannels &&
            decoderEncoding == path.decoderEncoding && outputEncoding == path.outputEncoding &&
            BitPerfectPcm.canConvertExactly(decoderEncoding, outputEncoding,
                if (source.lossless) source.bitDepth else BitPerfectPcm.precisionBits(decoderEncoding))
}

enum class DsdPlaybackPath { NATIVE, DOP, CONVERTED }

@ConsistentCopyVisibility
data class SubmittedDsd internal constructor(
    internal val owner: PcmPlaybackIdentity,
    private val dsdRate: Int,
    private val channels: Int,
    private val transportRate: Int,
    private val wire: DsdPlaybackPath
) {
    internal fun matches(state: SignalPathState): Boolean {
        val divisor = when (wire) {
            DsdPlaybackPath.NATIVE -> 32
            DsdPlaybackPath.DOP -> 16
            DsdPlaybackPath.CONVERTED -> return false
        }
        return owner.isCurrent(state) && state.dsdPath == wire && state.quality.verified && state.quality.lossless &&
            state.quality.codec in setOf("DSF", "DFF", "DST") && state.quality.bitDepth == 1 &&
            state.quality.sampleRateHz == dsdRate && state.dsdRateHz == dsdRate && state.inputRateHz == dsdRate &&
            dsdRate / divisor == transportRate && state.outputRateHz == transportRate &&
            channels in 1..2 && state.sourceChannels == channels && state.decoderChannels == channels &&
            state.outputChannels == channels
    }
}

internal fun SignalPathState.verifyPcm(): PcmVerification {
    if (pcmVerificationFailed) return PcmVerification.FAILED
    if (dsdPath == DsdPlaybackPath.CONVERTED) return PcmVerification.DSD_CONVERTED
    if (dsdPath != null) {
        if (bitPerfectRequested && bitPerfectBypassActive && appVolume == 1f && !dspActive &&
            !appResampling && !skipSilenceActive && !spatialActive && !eqActive &&
            playbackSpeed == 1f && pitch == 1f && nativeKind == NativePcmKind.USB &&
            nativeTransportHealthy && outputRouteVerified && submittedDsd?.matches(this) == true) {
            val capture = dsdPhysicalEvidence?.configuration
            val capturedConfigurationMatches = capture != null && !nativeContinuityLost &&
                capture.sourceFormat.equals(quality.codec, ignoreCase = true) &&
                capture.transportFormat == dsdTransportFormat && capture.dsdRateHz == dsdRateHz &&
                capture.transportRateHz == outputRateHz && capture.channels == outputChannels
            return when {
                dsdPath == DsdPlaybackPath.NATIVE && capturedConfigurationMatches -> PcmVerification.DSD_PHYSICAL_VERIFIED
                capturedConfigurationMatches -> PcmVerification.DOP_PHYSICAL_VERIFIED
                dsdPath == DsdPlaybackPath.NATIVE -> PcmVerification.DSD_NATIVE_VERIFIED
                else -> PcmVerification.DSD_DOP_VERIFIED
            }
        }
        return if (bitPerfectRequested) PcmVerification.NEGOTIATING else PcmVerification.UNAVAILABLE
    }
    if (dacLimited) return PcmVerification.DAC_LIMITED
    if (sourcePrecisionReduced || pcmPrecisionLost) return PcmVerification.PRECISION_REDUCED
    if (appVolume == 1f && !dspActive && !skipSilenceActive && !spatialActive && !eqActive &&
        !appResampling && playbackSpeed == 1f && pitch == 1f && submittedPcm?.matches(this) == true &&
        outputEncoding != C.ENCODING_INVALID) {
        if (outputRouteVerified) {
            if (!submittedPcm.source.lossless) {
                return when (nativeKind) {
                    NativePcmKind.USB -> if (nativeTransportHealthy) PcmVerification.DECODED_PCM_VERIFIED else PcmVerification.APP_PCM_PRESERVED
                    NativePcmKind.AAUDIO -> if (nativeTransportHealthy) PcmVerification.DECODED_PCM_EXCLUSIVE else PcmVerification.APP_PCM_PRESERVED
                    NativePcmKind.ANDROID_MIXER, null ->
                        if (directApproved) PcmVerification.DECODED_PCM_ANDROID else PcmVerification.APP_PCM_PRESERVED
                }
            }
            when (nativeKind) {
                NativePcmKind.USB -> if (nativeTransportHealthy) {
                    return if (physicalEvidence != null && !nativeContinuityLost) PcmVerification.PHYSICAL_VERIFIED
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
