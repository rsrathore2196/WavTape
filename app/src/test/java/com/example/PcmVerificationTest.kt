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

    @Test fun decoderRecoveryChangesCodecOnlyForRecoverableFlacPrecision() {
        val source = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC)
            .setPcmEncoding(C.ENCODING_PCM_24BIT).setSampleRate(96_000).setChannelCount(2).build()
        assertTrue(FlacPrecisionRecovery.shouldDrainAndReopen(source, "OMX.google.flac.decoder",
            C.ENCODING_PCM_16BIT, available = true, attempted = false))
        assertFalse(FlacPrecisionRecovery.shouldDrainAndReopen(source, "OMX.google.flac.decoder",
            C.ENCODING_PCM_FLOAT, available = true, attempted = false))
        assertFalse(FlacPrecisionRecovery.shouldDrainAndReopen(source, FlacPrecisionRecovery.DECODER_NAME,
            C.ENCODING_PCM_16BIT, available = true, attempted = false))
        assertFalse(FlacPrecisionRecovery.shouldDrainAndReopen(source, "OMX.google.flac.decoder",
            C.ENCODING_PCM_16BIT, available = true, attempted = true))
        assertFalse(FlacPrecisionRecovery.shouldDrainAndReopen(source.buildUpon().setPcmEncoding(C.ENCODING_PCM_32BIT).build(),
            "OMX.google.flac.decoder", C.ENCODING_PCM_FLOAT, available = true, attempted = false))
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
