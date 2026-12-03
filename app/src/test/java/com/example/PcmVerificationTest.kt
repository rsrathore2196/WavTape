package com.example

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import com.example.playback.*
import com.example.playback.nativeaudio.NativePcmKind
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PcmVerificationTest {
    private val lossless = StreamQualityBadge("FLAC", sampleRateHz = 192_000, bitDepth = 24, lossless = true, verified = true)

    private fun verifiedPath(): SignalPathState {
        val path = SignalPathState(trackId = "track", streamUri = "file:///audio", quality = lossless, outputPeriod = "period",
            inputRateHz = lossless.sampleRateHz, outputRateHz = lossless.sampleRateHz, sourceChannels = 2, decoderChannels = 2,
            outputChannels = 2, decoderEncoding = C.ENCODING_PCM_24BIT, outputEncoding = C.ENCODING_PCM_32BIT,
            outputRouteVerified = true, directApproved = true, mode = "Direct", bitPerfectRequested = true, bitPerfectBypassActive = true)
        return path.copy(submittedPcm = SubmittedPcm(path.pcmIdentity!!, lossless, path.decoderEncoding, path.outputEncoding, path.inputRateHz, 2))
    }

    @After fun reset() { AudioSignalPath.reset() }

    @Test fun earlierReducedPrecisionRemainsVisibleAfterExactOutputAndSamePeriodSeek() {
        val exact = verifiedPath().copy(pcmPrecisionLost = true)
        assertFalse(exact.sourcePrecisionReduced)
        assertFalse(exact.bitPerfect)
        assertEquals(PcmVerification.PRECISION_REDUCED, exact.pcmVerification)
        AudioSignalPath.update { exact }
        AudioSignalPath.selectOutputPeriod(exact.outputPeriod, discontinuity = true)
        assertEquals(PcmVerification.PRECISION_REDUCED, AudioSignalPath.state.value.pcmVerification)
        AudioSignalPath.selectOutputPeriod("next-period", discontinuity = false)
        assertFalse(AudioSignalPath.state.value.pcmPrecisionLost)
    }

    @Test fun verifiedOutputNeedsAcceptedExactPcmAndLiveRouteAndNoOtherProcessing() {
        val verified = verifiedPath()
        assertEquals(PcmVerification.ANDROID_VERIFIED, verified.pcmVerification)
        assertEquals(PcmVerification.APP_PCM_PRESERVED, verified.copy(directApproved = false).pcmVerification)
        for (changed in listOf(
            verified.copy(submittedPcm = null),
            verified.copy(outputRouteVerified = false),
            verified.copy(outputChannels = 1),
            verified.copy(outputRateHz = 96_000),
            verified.copy(playbackSpeed = 1.1f),
            verified.copy(appVolume = 0f),
            verified.copy(appResampling = true),
            verified.copy(skipSilenceActive = true),
            verified.copy(dspActive = true),
            verified.copy(quality = lossless.copy(codec = "OPUS", lossless = false)),
            verified.copy(trackId = "different"),
            verified.copy(streamUri = "file:///replacement"),
            verified.copy(outputPeriod = "next-period")
        )) assertFalse(changed.bitPerfect)
        assertEquals(PcmVerification.NEGOTIATING, verified.copy(outputRateHz = 0).pcmVerification)
        assertEquals(PcmVerification.PRECISION_REDUCED, verified.copy(decoderEncoding = C.ENCODING_PCM_16BIT).pcmVerification)
        assertEquals(PcmVerification.FAILED, verified.copy(pcmVerificationFailed = true).pcmVerification)
    }

    @Test fun usbIntegrityAndExclusiveStreamRemainDistinctFromAndroidAndPhysicalProof() {
        val candidate = verifiedPath()
        val usb = candidate.copy(nativeKind = NativePcmKind.USB, directApproved = false, nativeTransportHealthy = true)
        assertEquals(PcmVerification.USB_TRANSPORT_VERIFIED, usb.pcmVerification)
        assertFalse(usb.copy(nativeTransportHealthy = false).bitPerfect)
        assertFalse(usb.copy(nativeValidBits = 16).bitPerfect)

        val exclusive = usb.copy(nativeKind = NativePcmKind.AAUDIO)
        assertEquals(PcmVerification.EXCLUSIVE_STREAM, exclusive.pcmVerification)
        assertFalse(exclusive.bitPerfect)
        assertEquals(PcmVerification.DAC_LIMITED, usb.copy(dacLimited = true, outputRateHz = 48_000).pcmVerification)
        assertFalse(usb.copy(appVolume = .25f).bitPerfect)
    }

    @Test fun dsdRequiresMatchingGenerationTransportFormatAndHealth() {
        val candidate = verifiedPath().copy(quality = StreamQualityBadge("DSF", sampleRateHz = 2_822_400,
            bitDepth = 1, lossless = true, verified = true), dsdPath = DsdPlaybackPath.DOP,
            dsdRateHz = 2_822_400, inputRateHz = 2_822_400, outputRateHz = 176_400,
            nativeKind = NativePcmKind.USB, nativeTransportHealthy = true, directApproved = false)
        val dop = candidate.copy(submittedDsd =
            SubmittedDsd(candidate.pcmIdentity!!, 2_822_400, 2, 176_400, DsdPlaybackPath.DOP))
        assertEquals(PcmVerification.DSD_DOP_VERIFIED, dop.pcmVerification)
        assertEquals(PcmVerification.DSD_DOP_VERIFIED, dop.copy(nativeContinuityLost = true).pcmVerification)
        assertFalse(dop.copy(nativeTransportHealthy = false).bitPerfect)
        assertFalse(dop.copy(pcmGeneration = dop.pcmGeneration + 1).bitPerfect)
        assertFalse(dop.copy(outputRateHz = 88_200).bitPerfect)
        assertFalse(dop.copy(appVolume = .9f).bitPerfect)
        assertFalse(dop.copy(outputChannels = 1).bitPerfect)
        assertEquals(PcmVerification.DSD_CONVERTED,
            dop.copy(dsdPath = DsdPlaybackPath.CONVERTED).pcmVerification)
    }

    @Test fun liveUnchangedLossyPcmIsDistinctFromOriginalLosslessSamples() {
        val source = StreamQualityBadge("OPUS", sampleRateHz = 48_000, verified = true)
        val candidate = verifiedPath().copy(quality = source, inputRateHz = 48_000, outputRateHz = 48_000,
            nativeKind = NativePcmKind.USB, nativeTransportHealthy = true, directApproved = false,
            decoderEncoding = C.ENCODING_PCM_16BIT)
        val path = candidate.copy(submittedPcm =
            SubmittedPcm(candidate.pcmIdentity!!, source, candidate.decoderEncoding, candidate.outputEncoding, 48_000, 2))
        assertEquals(PcmVerification.DECODED_PCM_VERIFIED, path.pcmVerification)
        val exclusive = path.copy(nativeKind = NativePcmKind.AAUDIO)
        val mixer = path.copy(nativeKind = NativePcmKind.ANDROID_MIXER, nativeTransportHealthy = false, directApproved = true)
        assertEquals(PcmVerification.DECODED_PCM_EXCLUSIVE, exclusive.pcmVerification)
        assertEquals(PcmVerification.DECODED_PCM_ANDROID, mixer.pcmVerification)
        assertFalse(exclusive.bitPerfect)
        assertFalse(mixer.bitPerfect)
        assertFalse(path.bitPerfect)
        assertFalse(path.quality.lossless)
        assertFalse(path.copy(pcmGeneration = path.pcmGeneration + 1).bitPerfect)
    }

    @Test fun recoveryRequiresMeasuredPrecisionLossAndNeverRequestsFloatFor32BitSource() {
        val source = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC)
            .setPcmEncoding(C.ENCODING_PCM_24BIT).setSampleRate(96_000).setChannelCount(2).build()
        assertTrue(FlacPrecisionRecovery.measuredPrecisionReduced(source, C.ENCODING_PCM_16BIT))
        assertFalse(FlacPrecisionRecovery.measuredPrecisionReduced(source, C.ENCODING_PCM_FLOAT))
        assertFalse(FlacPrecisionRecovery.measuredPrecisionReduced(source, C.ENCODING_INVALID))
        val pcm32 = source.buildUpon().setPcmEncoding(C.ENCODING_PCM_32BIT).build()
        assertTrue(FlacPrecisionRecovery.measuredPrecisionReduced(pcm32, C.ENCODING_PCM_FLOAT))
        assertNull(FlacPrecisionRecovery.preferredPcmEncoding(pcm32, FlacPrecisionRecovery.DECODER_NAME))
        assertEquals(C.ENCODING_PCM_32BIT, FlacPrecisionRecovery.preferredPcmEncoding(pcm32, "hardware"))
    }

    @Test fun seekAndSameTrackSourceSwitchInvalidateAnOldSubmission() {
        AudioSignalPath.update { verifiedPath() }
        val stale = AudioSignalPath.state.value.submittedPcm
        AudioSignalPath.selectOutputPeriod("period", discontinuity = true)
        assertNull(AudioSignalPath.state.value.submittedPcm)
        AudioSignalPath.update { it.copy(submittedPcm = stale) }
        assertFalse(AudioSignalPath.state.value.bitPerfect)
        AudioSignalPath.verifiedSource("track", "Local", Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_FLAC).setPcmEncoding(C.ENCODING_PCM_24BIT)
            .setSampleRate(lossless.sampleRateHz).setChannelCount(2).build(), 0, uri = "file:///new")
        assertNull(AudioSignalPath.state.value.submittedPcm)
        assertFalse(AudioSignalPath.state.value.bitPerfect)
    }

    @Test fun integerWideningPreservesSignLowBitsEndiannessAndChannelOrder() {
        val values = intArrayOf(-8388608, 1234567, -1, 1, 0, 8388607)
        val bigEndian = ByteBuffer.allocate(values.size * 3)
        values.forEach { bigEndian.put((it shr 16).toByte()).put((it shr 8).toByte()).put(it.toByte()) }
        bigEndian.flip()
        val widened = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        BitPerfectPcm.convertExact(bigEndian, widened, C.ENCODING_PCM_24BIT_BIG_ENDIAN, C.ENCODING_PCM_32BIT, 24)
        widened.flip()
        values.forEach { assertEquals(it shl 8, widened.int) }
        widened.flip()
        val packed = ByteBuffer.allocate(values.size * 3)
        BitPerfectPcm.convertExact(widened, packed, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_24BIT, 24)
        packed.flip()
        values.forEach { assertEquals(it shl 8, BitPerfectPcm.readNormalized(packed, C.ENCODING_PCM_24BIT)) }
    }

    @Test fun negotiationOffersOnlyExactFormatsAndRejectsNonzeroPaddingOnNarrowing() {
        assertEquals(listOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT),
            BitPerfectPcm.candidateEncodings(C.ENCODING_PCM_FLOAT, 24))
        assertEquals(listOf(C.ENCODING_PCM_32BIT), BitPerfectPcm.candidateEncodings(C.ENCODING_PCM_32BIT, 32))
        assertTrue(BitPerfectPcm.candidateEncodings(C.ENCODING_PCM_FLOAT, 32).isEmpty())
        assertTrue(BitPerfectPcm.candidateEncodings(C.ENCODING_PCM_16BIT, 24).isEmpty())
        val extraBit = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(1).apply { flip() }
        val output = ByteBuffer.allocate(3)
        assertThrows(IllegalArgumentException::class.java) {
            BitPerfectPcm.convertExact(extraBit, output, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_24BIT, 24)
        }
        assertEquals(0, extraBit.position())
        assertEquals(0, output.position())
    }
}
