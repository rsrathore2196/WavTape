package com.example.playback.dsd

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.metadata.id3.Id3Decoder
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** Uncompressed AIFF/AIFC PCM. Each sample retains its original integer precision. */
@UnstableApi
internal class AiffPcmExtractor(private val readTrailingTags: Boolean = false) : Extractor {
    private val bytes = ByteArray(16_384)
    private var output: ExtractorOutput? = null
    private var audio: TrackOutput? = null
    private var envelopeEnd = 0L
    private var nextHeader = 0L
    private var audioStart = 0L
    private var sampleFrame = 0L
    private var totalFrames = 0L
    private var aifc = false
    private var frameBytes = 0
    private var rate = 0
    private var channels = 0
    private var bits = 0
    private var encoding = C.ENCODING_INVALID
    private var chunks = 0
    private var title: String? = null
    private var artist: String? = null
    private var id3: Metadata? = null

    override fun sniff(input: ExtractorInput): Boolean =
        input.peekFully(bytes, 0, 12, true) && id(0) == "FORM" && id(8) in setOf("AIFF", "AIFC")

    override fun init(output: ExtractorOutput) { this.output = output }
    override fun release() = Unit

    override fun seek(position: Long, timeUs: Long) {
        if (audioStart > 0) sampleFrame = ((position - audioStart).coerceAtLeast(0) / frameBytes).coerceAtMost(totalFrames)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (audio != null) return readSamples(input, seekPosition)
        if (audioStart > 0 && (!readTrailingTags || envelopeEnd - nextHeader < 8 || chunks >= 512)) {
            publish()
            return readSamples(input, seekPosition)
        }
        if (envelopeEnd == 0L) {
            input.readFully(bytes, 0, 12)
            checkFile(id(0) == "FORM" && id(8) in setOf("AIFF", "AIFC"))
            aifc = id(8) == "AIFC"
            envelopeEnd = 8 + u32(4)
            checkFile(envelopeEnd >= 12 && (input.length == C.LENGTH_UNSET.toLong() || envelopeEnd <= input.length))
            nextHeader = input.position
        }
        if (input.position != nextHeader) {
            seekPosition.position = nextHeader
            return Extractor.RESULT_SEEK
        }
        checkFile(++chunks <= 512 && envelopeEnd - nextHeader >= 8)
        input.readFully(bytes, 0, 8)
        val name = id(0)
        val size = u32(4)
        val end = input.position + size
        nextHeader = end + (size and 1)
        if (nextHeader > envelopeEnd && audioStart > 0) {
            // Broken optional tags must not invalidate a verified audio chunk.
            publish()
            return readSamples(input, seekPosition)
        }
        checkFile(nextHeader <= envelopeEnd)
        when (name) {
            "COMM" -> {
                val need = if (aifc) 22 else 18
                checkFile(rate == 0 && size >= need)
                input.readFully(bytes, 0, need)
                val fields = ByteBuffer.wrap(bytes)
                channels = fields.short.toInt() and 0xffff
                totalFrames = u32(2)
                bits = fields.getShort(6).toInt() and 0xffff
                val exponent = fields.getShort(8).toInt() and 0xffff
                val mantissa = fields.getLong(10)
                val hz = Math.scalb(mantissa.toULong().toDouble(), exponent - 16_383 - 63)
                checkFile(exponent in 16_383..16_413 && mantissa < 0 && hz.isFinite() && hz in 8_000.0..768_000.0 &&
                    hz == hz.roundToInt().toDouble() && channels in 1..8)
                rate = hz.toInt()
                val compression = if (aifc) id(18) else "NONE"
                if (compression !in setOf("NONE", "twos", "sowt") || bits !in setOf(8, 16, 24, 32))
                    throw ParserException.createForUnsupportedContainerFeature("AIFF audio encoding is unavailable")
                frameBytes = channels * (bits / 8)
                encoding = when (bits) {
                    8 -> C.ENCODING_PCM_8BIT
                    16 -> if (compression == "sowt") C.ENCODING_PCM_16BIT else C.ENCODING_PCM_16BIT_BIG_ENDIAN
                    24 -> if (compression == "sowt") C.ENCODING_PCM_24BIT else C.ENCODING_PCM_24BIT_BIG_ENDIAN
                    else -> if (compression == "sowt") C.ENCODING_PCM_32BIT else C.ENCODING_PCM_32BIT_BIG_ENDIAN
                }
            }
            "SSND" -> {
                checkFile(rate > 0 && size >= 8)
                input.readFully(bytes, 0, 8)
                val first = input.position + u32(0)
                val frames = (end - first) / frameBytes
                checkFile(first <= end && frames > 0 && (totalFrames == 0L || totalFrames <= frames))
                if (totalFrames == 0L) totalFrames = frames
                audioStart = first
            }
            "NAME", "AUTH" -> if (size in 1..4096) {
                input.readFully(bytes, 0, size.toInt())
                val label = bytes.decodeToString(0, size.toInt()).trimEnd('\u0000')
                if (name == "NAME") title = label else artist = label
            }
            "ID3 " -> if (id3 == null && size in 10..MAX_ID3) {
                val tag = ByteArray(size.toInt())
                input.readFully(tag, 0, tag.size)
                id3 = runCatching { Id3Decoder().decode(tag, tag.size) }.getOrNull()
            }
        }
        return Extractor.RESULT_CONTINUE
    }

    private fun publish() {
        val tags = buildList<Metadata.Entry> {
            title?.let { add(TextInformationFrame("TIT2", null, listOf(it))) }
            artist?.let { add(TextInformationFrame("TPE1", null, listOf(it))) }
            id3?.let { for (index in 0 until it.length()) add(it[index]) }
        }
        val tracks = checkNotNull(output)
        audio = tracks.track(0, C.TRACK_TYPE_AUDIO).apply {
            format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW)
                .setCodecs(if (aifc) "AIFC" else "AIFF")
                .setSampleRate(rate).setChannelCount(channels).setPcmEncoding(encoding)
                .setMetadata(Metadata(tags)).setMaxInputSize(bytes.size).build())
        }
        tracks.endTracks()
        tracks.seekMap(object : SeekMap {
            override fun isSeekable() = true
            override fun getDurationUs() = totalFrames * 1_000_000 / rate
            override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                val frame = (timeUs.coerceIn(0, durationUs) * rate / 1_000_000).coerceAtMost(totalFrames - 1)
                return SeekMap.SeekPoints(SeekPoint(frame * 1_000_000 / rate, audioStart + frame * frameBytes))
            }
        })
    }

    private fun readSamples(input: ExtractorInput, seek: PositionHolder): Int {
        if (sampleFrame == totalFrames) return Extractor.RESULT_END_OF_INPUT
        val target = audioStart + sampleFrame * frameBytes
        if (input.position != target) {
            seek.position = target
            return Extractor.RESULT_SEEK
        }
        val frames = minOf(totalFrames - sampleFrame, (bytes.size / frameBytes).toLong()).toInt()
        val size = frames * frameBytes
        input.readFully(bytes, 0, size)
        if (bits == 8) repeat(size) { bytes[it] = (bytes[it].toInt() xor 0x80).toByte() }
        checkNotNull(audio).apply {
            sampleData(ParsableByteArray(bytes, size), size)
            sampleMetadata(sampleFrame * 1_000_000 / rate, C.BUFFER_FLAG_KEY_FRAME, size, 0, null)
        }
        sampleFrame += frames
        return Extractor.RESULT_CONTINUE
    }

    private companion object { const val MAX_ID3 = 4L * 1024 * 1024 }

    private fun id(offset: Int) = bytes.decodeToString(offset, offset + 4)
    private fun u32(offset: Int) = ByteBuffer.wrap(bytes).getInt(offset).toLong() and 0xffff_ffffL
    private fun checkFile(valid: Boolean) {
        if (!valid) throw ParserException.createForMalformedContainer("Invalid AIFF audio", null)
    }
}
