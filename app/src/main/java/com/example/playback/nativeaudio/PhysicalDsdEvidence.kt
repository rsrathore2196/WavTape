package com.example.playback.nativeaudio

import com.example.playback.dsd.DsdFormat
import org.json.JSONObject

internal data class PhysicalDsdConfiguration(
    val deviceSha256: String,
    val hostBuildSha256: String,
    val sourceFormat: String,
    val transportFormat: String,
    val dsdRateHz: Int,
    val transportRateHz: Int,
    val channels: Int,
    val transportConfigurationSha256: String
)

/** An authenticated historical digital capture, distinct from present transport integrity. */
class PhysicalDsdEvidence private constructor(
    internal val configuration: PhysicalDsdConfiguration,
    internal val testedAtEpochSeconds: Long
) {
    internal fun matches(configured: PhysicalDsdConfiguration?, now: Long) =
        configuration == configured && testedAtEpochSeconds in 1..now

    companion object {
        private val digest = Regex("[0-9a-f]{64}")
        private val native = setOf("native-dsd32be", "native-dsd32le")
        private val dop = setOf("dop24le", "dop32le")
        private val transports = native + dop
        private val sources = setOf("dsf", "dff", "dst")
        private val methods = setOf("digital-loopback", "manufacturer-digital-comparator")

        internal fun verify(payload: ByteArray, signature: ByteArray, key: ByteArray): PhysicalDsdEvidence? {
            if (payload.size !in 1..4096 || !verifyEvidenceSignature(payload, signature, key)) return null
            return runCatching {
                val json = JSONObject(payload.toString(Charsets.US_ASCII))
                if (json.getString("schema") != "WAVTAPE-DSD-EVIDENCE-1" || json.getString("backend") != "native-usb" ||
                    json.getString("capture_method") !in methods) return null
                val device = json.getString("device_sha256")
                val host = json.getString("host_build_sha256")
                val config = json.getString("transport_configuration_sha256")
                if (listOf(device, host, config, json.getString("provenance_sha256")).any { !digest.matches(it) }) return null
                val source = json.getString("source_format")
                val transport = json.getString("transport_format")
                val rate = json.getInt("dsd_rate_hz")
                val transportRate = json.getInt("transport_frame_rate_hz")
                val channels = json.getInt("channels")
                val timestamp = json.getLong("tested_at_epoch_seconds")
                val frames = json.getInt("canonical_frames")
                if (source !in sources || transport !in transports || !DsdFormat.supportsRate(rate) ||
                    transportRate != rate / (if (transport in native) 32 else 16) ||
                    channels !in 1..2 || frames !in 4096..10_000_000 ||
                    transport in native && frames % 2 != 0 || timestamp <= 0) return null
                val formats = json.getJSONObject("wire_formats")
                if (formats.getString("reference") != "dsd-msb" || formats.getString("decoder") != "dsd-msb" ||
                    formats.getString("outgoing") != transport || formats.getString("capture") !in transports + "dsd-msb") return null
                val hashes = json.getJSONObject("normalized_sha256")
                val reference = hashes.getString("reference")
                if (!digest.matches(reference) ||
                    listOf("decoder", "outgoing", "capture").any { hashes.getString(it) != reference }) return null
                PhysicalDsdEvidence(PhysicalDsdConfiguration(device, host, source, transport, rate, transportRate, channels, config), timestamp)
            }.getOrNull()
        }
    }
}
