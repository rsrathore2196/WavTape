package com.example.playback.nativeaudio

import android.app.Application
import java.security.KeyPairGenerator
import java.security.Signature
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class PhysicalDsdEvidenceTest {
    @Test fun authenticatedDsdEvidenceMatchesExactConfigurationAndRejectsInvalidRecords() {
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val digest = "ad".repeat(32)
        val record = JSONObject()
            .put("schema", "WAVTAPE-DSD-EVIDENCE-1").put("backend", "native-usb")
            .put("device_sha256", digest).put("host_build_sha256", digest)
            .put("transport_configuration_sha256", digest).put("provenance_sha256", digest)
            .put("capture_method", "digital-loopback").put("source_format", "dst")
            .put("transport_format", "native-dsd32le").put("dsd_rate_hz", 2_822_400)
            .put("transport_frame_rate_hz", 88_200).put("canonical_frames", 4096).put("channels", 2)
            .put("tested_at_epoch_seconds", 1_800_000L)
            .put("wire_formats", JSONObject().put("reference", "dsd-msb").put("decoder", "dsd-msb")
                .put("outgoing", "native-dsd32le").put("capture", "dsd-msb"))
            .put("normalized_sha256", JSONObject().put("reference", digest).put("decoder", digest)
                .put("outgoing", digest).put("capture", digest))
        fun sign(payload: ByteArray) = Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private)
            update(payload)
            sign()
        }
        fun load(value: JSONObject): PhysicalDsdEvidence? {
            val raw = value.toString().toByteArray()
            return PhysicalDsdEvidence.verify(raw, sign(raw), key.public.encoded)
        }
        val accepted = load(record)!!
        assertTrue(accepted.matches(accepted.configuration, 1_800_001L))
        assertFalse(accepted.matches(accepted.configuration, 1_799_999L))
        assertFalse(accepted.matches(accepted.configuration.copy(channels = 1), 1_800_001L))
        val original = record.toString().toByteArray()
        record.put("transport_frame_rate_hz", 176_400)
        assertNull(load(record))
        assertNull(PhysicalDsdEvidence.verify(record.toString().toByteArray(), sign(original), key.public.encoded))
        record.put("transport_frame_rate_hz", 88_200)
        record.getJSONObject("normalized_sha256").put("capture", "ca".repeat(32))
        assertNull(load(record))
    }
}
