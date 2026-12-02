package com.example.playback.nativeaudio

import android.content.Context
import java.io.InputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

internal data class PhysicalPcmConfiguration(
    val deviceSha256: String,
    val hostBuildSha256: String,
    val backend: String,
    val pcmFormat: String,
    val rateHz: Int,
    val validBits: Int,
    val channels: Int,
    val transportConfigurationSha256: String
)

/** Historical digital-capture evidence authenticated by a key pinned in the app build. */
class PhysicalPcmEvidence private constructor(
    internal val configuration: PhysicalPcmConfiguration,
    internal val testedAtEpochSeconds: Long
) {
    internal fun matches(configured: PhysicalPcmConfiguration?, nowEpochSeconds: Long): Boolean =
        configuration == configured && testedAtEpochSeconds <= nowEpochSeconds

    companion object {
        private val digest = Regex("[0-9a-f]{64}")
        private val capacities = mapOf("s16le" to 16, "s24le" to 24, "s32le" to 32, "f32le" to 24)
        private val backends = setOf("native-usb", "aaudio-exclusive", "android-bit-perfect")
        private val methods = setOf("digital-loopback", "manufacturer-digital-comparator")

        internal fun verify(payload: ByteArray, signature: ByteArray, trustedDer: ByteArray): PhysicalPcmEvidence? {
            if (payload.size !in 1..2048 || !verifyEvidenceSignature(payload, signature, trustedDer)) return null
            val fields = payload.toString(Charsets.US_ASCII).split('\n')
            if (fields.size != 18 || fields.last().isNotEmpty() || fields[0] != "WAVTAPE-PCM-EVIDENCE-1") return null
            if (listOf(fields[1], fields[2], fields[8], fields[12], fields[13], fields[14], fields[15], fields[16])
                    .any { !digest.matches(it) } || fields[3] !in backends || fields[11] !in methods ||
                fields.subList(12, 16).distinct().size != 1) return null
            val capacity = capacities[fields[4]] ?: return null
            val rate = fields[5].toIntOrNull()?.takeIf { it in 44_100..768_000 } ?: return null
            val bits = fields[6].toIntOrNull()?.takeIf { it in 1..capacity } ?: return null
            val channels = fields[7].toIntOrNull()?.takeIf { it in 1..32 } ?: return null
            val timestamp = fields[9].toLongOrNull()?.takeIf { it > 0 } ?: return null
            if (fields[10].toIntOrNull()?.let { it in 4096..10_000_000 } != true) return null
            return PhysicalPcmEvidence(PhysicalPcmConfiguration(fields[1], fields[2], fields[3], fields[4],
                rate, bits, channels, fields[8]), timestamp)
        }
    }
}

internal fun verifyEvidenceSignature(payload: ByteArray, signature: ByteArray, trustedDer: ByteArray): Boolean {
    if (signature.size !in 1..1024 || trustedDer.size !in 1..4096 ||
        payload.any { it != 10.toByte() && it.toInt() !in 32..126 }) return false
    return sequenceOf("EC" to "SHA256withECDSA", "RSA" to "SHA256withRSA").any { (keyType, algorithm) ->
        runCatching {
            val key = KeyFactory.getInstance(keyType).generatePublic(X509EncodedKeySpec(trustedDer))
            if (key is java.security.interfaces.RSAKey && key.modulus.bitLength() < 2048) return@runCatching false
            if (key is java.security.interfaces.ECKey && key.params.order.bitLength() < 256) return@runCatching false
            Signature.getInstance(algorithm).run {
                initVerify(key)
                update(payload)
                verify(signature)
            }
        }.getOrDefault(false)
    }
}

internal object PhysicalPcmEvidenceStore {
    @Volatile private var records: List<PhysicalPcmEvidence> = emptyList()
    @Volatile private var dsdRecords: List<PhysicalDsdEvidence> = emptyList()
    val hasTrustedRecords get() = records.isNotEmpty() || dsdRecords.isNotEmpty()

    /** Only immutable APK assets may establish trust. Load off the playback and application loopers. */
    fun preload(context: Context) {
        val assets = context.assets
        val publicKey = runCatching { assets.open("pcm-evidence/trusted.der").use { it.boundedBytes(4096) } }
            .getOrNull() ?: return
        val names = runCatching { assets.list("pcm-evidence").orEmpty() }.getOrDefault(emptyArray())
        fun <T> recordsWith(suffix: String, limit: Int, verify: (ByteArray, ByteArray, ByteArray) -> T?): List<T> =
            names.filter { it.matches(Regex("[a-zA-Z0-9_-]{1,64}" + Regex.escape(suffix))) }.take(24).mapNotNull { name ->
                runCatching {
                    val payload = assets.open("pcm-evidence/$name").use { it.boundedBytes(limit) }
                        ?: return@runCatching null
                    val signature = assets.open("pcm-evidence/${name.removeSuffix(suffix)}.sig")
                        .use { it.boundedBytes(1024) } ?: return@runCatching null
                    verify(payload, signature, publicKey)
                }.getOrNull()
            }
        records = recordsWith(".evidence", 2048, PhysicalPcmEvidence::verify)
        dsdRecords = recordsWith(".dsd-evidence", 4096, PhysicalDsdEvidence::verify)
    }

    fun matching(configuration: PhysicalPcmConfiguration?): PhysicalPcmEvidence? {
        val now = System.currentTimeMillis() / 1000L
        return records.filter { it.matches(configuration, now) }.maxByOrNull { it.testedAtEpochSeconds }
    }

    fun matchingDsd(configuration: PhysicalDsdConfiguration?): PhysicalDsdEvidence? {
        val now = System.currentTimeMillis() / 1000L
        return dsdRecords.filter { it.matches(configuration, now) }.maxByOrNull { it.testedAtEpochSeconds }
    }

    fun sha256(value: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(value).joinToString("") { "%02x".format(it) }

    private fun InputStream.boundedBytes(maximum: Int): ByteArray? {
        val data = ByteArray(maximum + 1)
        var size = 0
        while (size < data.size) {
            val count = read(data, size, data.size - size)
            if (count <= 0) break
            size += count
        }
        return data.copyOf(size).takeIf { size <= maximum }
    }
}
