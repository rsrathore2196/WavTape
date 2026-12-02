package com.example.playback.nativeaudio

import java.security.KeyPairGenerator
import java.security.Signature
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PhysicalPcmEvidenceTest {
    private val configuration = PhysicalPcmConfiguration(
        deviceSha256 = "1".repeat(64),
        hostBuildSha256 = "2".repeat(64),
        backend = "native-usb",
        pcmFormat = "s32le",
        rateHz = 192_000,
        validBits = 24,
        channels = 2,
        transportConfigurationSha256 = "3".repeat(64),
    )
    private val captureDigest = "4".repeat(64)
    private val provenanceDigest = "5".repeat(64)
    private val testedAt = 1_800_000_000L
    private val lab = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()

    @Test fun acceptsSignedDigitalEvidenceOnlyForTheExactActiveConfiguration() {
        val payload = payload()
        val evidence = PhysicalPcmEvidence.verify(payload, sign(payload), lab.public.encoded)
        assertNotNull(evidence?.takeIf { it.matches(configuration, testedAt) })
        for (changed in listOf(
            configuration.copy(deviceSha256 = "9".repeat(64)),
            configuration.copy(hostBuildSha256 = "9".repeat(64)),
            configuration.copy(backend = "aaudio-exclusive"),
            configuration.copy(pcmFormat = "s24le"),
            configuration.copy(rateHz = 48_000),
            configuration.copy(validBits = 20),
            configuration.copy(channels = 1),
            configuration.copy(transportConfigurationSha256 = "9".repeat(64)),
        )) {
            assertNull(evidence?.takeIf { it.matches(changed, testedAt) })
        }
        assertNull(evidence?.takeIf { it.matches(configuration, testedAt - 1) })
        assertNull(evidence?.takeIf { it.matches(null, testedAt) })
    }

    @Test fun rejectsMissingTrustTamperingAndNonPhysicalCaptureEvenWithAValidSignature() {
        val payload = payload()
        val signature = sign(payload)
        assertNull(PhysicalPcmEvidence.verify(payload, signature, byteArrayOf()))
        assertNull(PhysicalPcmEvidence.verify(payload(testedAt + 1), signature, lab.public.encoded))
        val otherLab = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        assertNull(PhysicalPcmEvidence.verify(payload, signature, otherLab.public.encoded))
        val badMethod = payload(method = "outgoing")
        assertNull(PhysicalPcmEvidence.verify(badMethod, sign(badMethod), lab.public.encoded))
        val mismatch = payload(capture = "6".repeat(64))
        assertNull(PhysicalPcmEvidence.verify(mismatch, sign(mismatch), lab.public.encoded))
        val shortCapture = payload(frames = 10)
        assertNull(PhysicalPcmEvidence.verify(shortCapture, sign(shortCapture), lab.public.encoded))
    }

    private fun payload(
        time: Long = testedAt,
        method: String = "digital-loopback",
        capture: String = captureDigest,
        frames: Int = 4096,
    ): ByteArray = listOf(
        "WAVTAPE-PCM-EVIDENCE-1",
        configuration.deviceSha256, configuration.hostBuildSha256, configuration.backend, configuration.pcmFormat,
        configuration.rateHz, configuration.validBits, configuration.channels, configuration.transportConfigurationSha256,
        time, frames, method, captureDigest, captureDigest, captureDigest, capture, provenanceDigest,
    ).joinToString("\n", postfix = "\n").toByteArray(Charsets.US_ASCII)

    private fun sign(payload: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(lab.private)
        update(payload)
        sign()
    }
}
