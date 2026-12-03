package com.example.playback.dsd

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.metadata.id3.Id3Decoder
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Sniffs the original container before Media3's stock extractors try compressed PCM codecs. */
@UnstableApi
internal class DsdExtractorsFactory(
    private val delegate: ExtractorsFactory = DefaultExtractorsFactory()
) : ExtractorsFactory {
    override fun createExtractors(): Array<Extractor> = arrayOf(DsdExtractor(), AiffPcmExtractor(), *delegate.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        arrayOf(DsdExtractor(readTrailingTags = uri.scheme == "file" || uri.scheme == "content",
            allowIndexSeek = uri.scheme == "file" || uri.scheme == "content" || responseHeaders.any { (name, values) ->
                name.equals("Accept-Ranges", true) && values.any { it.equals("bytes", true) }
            }),
            AiffPcmExtractor(readTrailingTags = uri.scheme == "file" || uri.scheme == "content"),
            *delegate.createExtractors(uri, responseHeaders))
}

@UnstableApi
internal class DsdExtractor(private val readTrailingTags: Boolean = false,
    private val allowIndexSeek: Boolean = readTrailingTags) : Extractor {
    private enum class State { HEADER, DFF_CHUNKS, DSF_TAGS, DFF_TAGS, AUDIO, DST, DST_INDEX }
    private enum class Container { DSF, DFF }

    private data class Audio(
        val container: Container,
        val rateHz: Int,
        val channels: Int,
        val samplesPerChannel: Long,
        val dataPosition: Long,
        val blockBytes: Int = 0,
        val reverseBits: Boolean = false
    ) {
        val frameBytes = channels * 2
        val frameRate = DsdFormat.carrierRateHz(rateHz)
        val seekStride = if (container == Container.DSF) blockBytes / 2L else 1L
        val frames = (samplesPerChannel + 15) / 16
        val durationUs get() = samplesPerChannel * 1_000_000L / rateHz

        fun timeUs(frame: Long) = frame * 1_000_000L / frameRate

        fun position(frame: Long): Long =
            if (container == Container.DSF) dataPosition + (frame / seekStride) * blockBytes * channels
            else dataPosition + frame * frameBytes
    }

    private data class Properties(val rateHz: Int, val channels: Int, val compression: String)

    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput
    private var state = State.HEADER
    private var audio: Audio? = null
    private var metadata: Metadata? = null
    private var nextFrame = 0L
    private var seekCanonicalFrame = 0L
    private var history = ByteArray(0)
    private var historyLength = 0
    private val packetHeader = ByteBuffer.allocate(DsdPacket.headerBytes)
    private var fileEnd = 0L
    private var tagPosition = 0L
    private var nextChunk = 0L
    private var chunks = 0
    private var versionRead = false
    private var properties: Properties? = null
    private var samples = ByteArray(0)
    private var ordered = ByteArray(0)
    private var dst: DstAudio? = null
    private var tailChunks = 0

    private class DstAudio(val end: Long, val frameCount: Int, val rate: Int, val channels: Int, firstByte: Long) {
        val samplesPerFrame = rate / DstStreamIndex.FRAMES_PER_SECOND
        val frameBytes = samplesPerFrame / 8 * channels
        val decoder = DstDecoder(frameBytes + 1)
        val index = DstStreamIndex(frameCount, firstByte)
        val packet = ByteArray(frameBytes + 1)
        val payload = ByteArray(frameBytes)
        val header = ByteArray(12)
        var frame = 0
        var nextByte = firstByte
        var hasCrc: Boolean? = null
        var seekFrame = 0
        var indexSearched = false
        var tailPosition = 0L
    }

    override fun sniff(input: ExtractorInput): Boolean {
        val probe = ByteArray(16)
        return try {
            if (!input.peekFully(probe, 0, 4, true)) return false
            when (id(probe)) {
                "DSD " -> input.peekFully(probe, 4, 8, false) && littleLong(probe, 4) == 28L
                "FRM8" -> input.peekFully(probe, 4, 12, false) && id(probe, 12) == "DSD "
                else -> false
            }
        } catch (_: EOFException) {
            false
        } finally {
            input.resetPeekPosition()
        }
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
    }

    override fun release() = Unit

    override fun seek(position: Long, timeUs: Long) {
        historyLength = 0
        dst?.let { stream ->
            seekCanonicalFrame = frameAtTime(timeUs, DsdFormat.carrierRateHz(stream.rate),
                stream.frameCount.toLong() * stream.samplesPerFrame / 16 - 1)
            stream.seekFrame = (seekCanonicalFrame / (stream.samplesPerFrame / 16)).toInt()
            val prior = (stream.seekFrame - 1).coerceAtLeast(0)
            stream.frame = stream.index.frameAt(stream.index.getSeekPoints(DstStreamIndex.timeUs(prior)).first.position)
            stream.nextByte = stream.index.byteOffset(stream.frame)
            if (allowIndexSeek && !stream.indexSearched && stream.seekFrame > stream.frame && nextChunk < fileEnd) {
                state = State.DST_INDEX
                stream.tailPosition = nextChunk
                tailChunks = 0
            } else state = State.DST
            return
        }
        val current = audio ?: return
        seekCanonicalFrame = frameAtTime(timeUs, current.frameRate, current.frames - 1)
        // Read enough preceding source samples to reconstruct both filters.
        val historyStart = (seekCanonicalFrame - DsdPacket.historyFrames(current.rateHz)).coerceAtLeast(0)
        nextFrame = historyStart / current.seekStride * current.seekStride
    }

    private fun frameAtTime(timeUs: Long, rate: Int, lastFrame: Long): Long {
        val safeTime = timeUs.coerceIn(0, MAX_SECONDS * 1_000_000)
        return ((safeTime * rate + 999_999) / 1_000_000).coerceAtMost(lastFrame)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = try {
        when (state) {
            State.HEADER -> readHeader(input)
            State.DFF_CHUNKS -> readDffChunk(input, seekPosition)
            State.DSF_TAGS -> readDsfTags(input, seekPosition)
            State.DFF_TAGS -> readDffTags(input, seekPosition)
            State.AUDIO -> readAudio(input, seekPosition)
            State.DST -> readDst(input, seekPosition)
            State.DST_INDEX -> readDstIndex(input, seekPosition)
        }
    } catch (failure: EOFException) {
        throw ParserException.createForMalformedContainer("Truncated DSD container", failure)
    } catch (failure: IllegalArgumentException) {
        throw ParserException.createForMalformedContainer(failure.message ?: "Invalid DSD container", failure)
    }

    private fun readHeader(input: ExtractorInput): Int {
        require(input.position == 0L)
        val first = readBytes(input, 12)
        when (id(first)) {
            "DSD " -> readDsfHeader(input, first)
            "FRM8" -> {
                fileEnd = endAt(12, bigLong(first, 4), input.length)
                require(fileEnd >= 16 && id(readBytes(input, 4)) == "DSD ") { "Unsupported DSDIFF form" }
                nextChunk = input.position
                state = State.DFF_CHUNKS
            }
            else -> throw ParserException.createForUnsupportedContainerFeature("Unsupported DSD container")
        }
        return Extractor.RESULT_CONTINUE
    }

    private fun readDsfHeader(input: ExtractorInput, header: ByteArray) {
        require(littleLong(header, 4) == 28L) { "Invalid DSF header size" }
        val details = readBytes(input, 16)
        fileEnd = endAt(0, littleLong(details, 0), input.length)
        tagPosition = littleLong(details, 8)
        val formatHeader = readBytes(input, 12)
        val formatSize = littleLong(formatHeader, 4)
        require(id(formatHeader) == "fmt " && formatSize in 52..4096) { "Invalid DSF format chunk" }
        endAt(input.position, formatSize - 12, fileEnd)
        val fields = ByteBuffer.wrap(readBytes(input, formatSize.toInt() - 12)).order(ByteOrder.LITTLE_ENDIAN)
        require(fields.int == 1 && fields.int == 0) { "Unsupported DSF revision or format" }
        val layout = fields.int
        val channels = fields.int
        val rate = fields.int
        val bitOrder = fields.int
        val sampleCount = fields.long
        val blockBytes = fields.int
        require(fields.int == 0) { "Invalid DSF format reserved field" }
        if (channels !in 1..2 || layout != channels) {
            throw ParserException.createForUnsupportedContainerFeature("DSF channel layout is unsupported")
        }
        require(DsdFormat.supportsRate(rate) && bitOrder in setOf(1, 8) &&
            blockBytes in 2..32_768 && blockBytes % 2 == 0) { "Invalid DSF bitstream parameters" }
        validateSamples(rate, sampleCount)

        val data = readBytes(input, 12)
        val size = littleLong(data, 4)
        require(id(data) == "data" && size >= 12) { "Missing DSF sound data" }
        val dataEnd = endAt(input.position, size - 12, fileEnd)
        val channelBytes = (sampleCount + 7) / 8
        val blocks = (channelBytes + blockBytes - 1) / blockBytes
        require(size - 12 == blocks * blockBytes * channels) { "DSF sample count disagrees with its data blocks" }
        require(tagPosition == 0L || tagPosition == dataEnd && tagPosition < fileEnd) { "Invalid DSF tag pointer" }

        audio = Audio(Container.DSF, rate, channels, sampleCount,
            input.position, blockBytes, bitOrder == 1)
        if (readTrailingTags && tagPosition != 0L && fileEnd - tagPosition in 10..MAX_TAG_BYTES.toLong()) {
            state = State.DSF_TAGS
        } else beginAudio()
    }

    private fun readDsfTags(input: ExtractorInput, seek: PositionHolder): Int {
        if (input.position != tagPosition) return reposition(seek, tagPosition)
        metadata = parseId3(readBytes(input, (fileEnd - tagPosition).toInt()))
        beginAudio()
        return Extractor.RESULT_CONTINUE
    }

    private fun readDffChunk(input: ExtractorInput, seek: PositionHolder): Int {
        val skip = nextChunk - input.position
        if (skip in 1..65_536L) input.skipFully(skip.toInt())
        else if (skip != 0L) return reposition(seek, nextChunk)
        require(++chunks <= MAX_CHUNKS && fileEnd - nextChunk >= 12) { "Missing or invalid DSDIFF sound data" }
        val header = readBytes(input, 12)
        val size = bigLong(header, 4)
        val end = endAt(input.position, size, fileEnd)
        nextChunk = endAt(end, size and 1L, fileEnd)

        val name = id(header)
        if (!versionRead && name != "FVER") throw IllegalArgumentException("Missing DSDIFF version")
        when (name) {
            "FVER" -> {
                require(!versionRead && size == 4L) { "Invalid DSDIFF version" }
                require(readBytes(input, 4)[0] == 1.toByte()) { "Unsupported DSDIFF version" }
                versionRead = true
            }
            "PROP" -> {
                require(properties == null && size in 4..65_536) { "Invalid DSDIFF sound properties" }
                properties = parseProperties(readBytes(input, size.toInt()))
            }
            "ID3 " -> if (size in 10..MAX_TAG_BYTES.toLong() && metadata == null) {
                metadata = parseId3(readBytes(input, size.toInt()))
            }
            "DST " -> beginDst(input, end)
            "DSD " -> {
                val p = requireNotNull(properties) { "Missing DSDIFF sound properties" }
                require(p.compression == "DSD " && size > 0 && size % p.channels == 0L) {
                    "Invalid DSDIFF sound data"
                }
                val channelBytes = size / p.channels
                require(channelBytes <= p.rateHz.toLong() * MAX_SECONDS / 8) { "Invalid DSDIFF duration" }
                audio = Audio(Container.DFF, p.rateHz, p.channels, channelBytes * 8, input.position)
                if (readTrailingTags && metadata == null && nextChunk < fileEnd) {
                    tailChunks = 0
                    state = State.DFF_TAGS
                } else beginAudio()
            }
        }
        return Extractor.RESULT_CONTINUE
    }

    private fun readDffTags(input: ExtractorInput, seek: PositionHolder): Int {
        if (nextChunk == fileEnd || tailChunks >= 32 || metadata != null) {
            beginAudio()
            return Extractor.RESULT_CONTINUE
        }
        if (input.position != nextChunk) return reposition(seek, nextChunk)
        ++tailChunks
        if (fileEnd - nextChunk < 12) {
            beginAudio()
            return Extractor.RESULT_CONTINUE
        }
        val header = readBytes(input, 12)
        val size = bigLong(header, 4)
        if (size < 0 || size > fileEnd - input.position - (size and 1)) {
            beginAudio()
            return Extractor.RESULT_CONTINUE
        }
        nextChunk = input.position + size + (size and 1)
        if (id(header) == "ID3 " && size in 10..MAX_TAG_BYTES.toLong()) {
            metadata = parseId3(readBytes(input, size.toInt()))
        }
        return Extractor.RESULT_CONTINUE
    }

    private fun parseProperties(bytes: ByteArray): Properties {
        require(id(bytes) == "SND ") { "Invalid DSDIFF property type" }
        var offset = 4
        var rate = 0
        var channels = 0
        var compression: String? = null
        var count = 0
        while (offset < bytes.size) {
            require(++count <= MAX_CHUNKS && bytes.size - offset >= 12) { "Incomplete DSDIFF property" }
            val size = bigLong(bytes, offset + 4)
            val first = offset + 12
            val last = endAt(first.toLong(), size, bytes.size.toLong()).toInt()
            when (id(bytes, offset)) {
                "FS  " -> {
                    require(rate == 0 && size == 4L) { "Invalid DSDIFF sample rate field" }
                    rate = ByteBuffer.wrap(bytes, first, 4).int
                }
                "CHNL" -> {
                    require(channels == 0 && size >= 2) { "Invalid DSDIFF channel field" }
                    channels = ((bytes[first].toInt() and 255) shl 8) or (bytes[first + 1].toInt() and 255)
                    if (channels !in 1..2 || channels == 2 && size == 10L &&
                        (id(bytes, first + 2) != "SLFT" || id(bytes, first + 6) != "SRGT")) {
                        throw ParserException.createForUnsupportedContainerFeature("DSDIFF channel layout is unsupported")
                    }
                    require(size == 2L + 4L * channels) { "Incomplete DSDIFF channel identities" }
                }
                "CMPR" -> {
                    require(compression == null && size >= 5L) { "Invalid DSDIFF compression field" }
                    compression = id(bytes, first)
                    val nameSize = bytes[first + 4].toInt() and 255
                    require(size >= 5L + nameSize && size <= 6L + nameSize) { "Invalid DSDIFF compression name" }
                    if (compression != "DSD " && compression != "DST ") {
                        throw ParserException.createForUnsupportedContainerFeature("Unsupported DSDIFF compression: $compression")
                    }
                }
            }
            offset = endAt(last.toLong(), size and 1L, bytes.size.toLong()).toInt()
        }
        require(DsdFormat.supportsRate(rate) && channels > 0) { "Missing or invalid DSDIFF stream format" }
        return Properties(rate, channels, requireNotNull(compression) { "Missing DSDIFF compression field" })
    }

    private fun beginDst(input: ExtractorInput, end: Long) {
        val p = requireNotNull(properties) { "Missing DST sound properties" }
        require(p.compression == "DST " && end - input.position >= 18) { "Invalid DST sound data" }
        if (p.rateHz !in setOf(2_822_400, 5_644_800, 11_289_600)) {
            throw ParserException.createForUnsupportedContainerFeature("DST requires a supported DSD64–DSD256 rate")
        }
        val header = readBytes(input, 12)
        require(id(header) == "FRTE" && bigLong(header, 4) == 6L) { "Missing DST frame information" }
        val frameInfo = ByteBuffer.wrap(readBytes(input, 6))
        val frameCount = frameInfo.int
        require(frameCount > 0 && frameCount <= MAX_SECONDS * DstStreamIndex.FRAMES_PER_SECOND &&
            frameInfo.short.toInt() == DstStreamIndex.FRAMES_PER_SECOND &&
            frameCount <= (end - input.position) / 14L) { "Invalid DST frame count or frame rate" }
        if (!DstDecoder.isAvailable) {
            throw ParserException.createForUnsupportedContainerFeature("Native DST decoder unavailable")
        }
        val stream = DstAudio(end, frameCount, p.rateHz, p.channels, input.position)
        dst = stream
        emitFormat("DST", p.rateHz, p.channels, stream.frameBytes, stream.index)
        state = State.DST
    }

    private fun readDstIndex(input: ExtractorInput, seek: PositionHolder): Int {
        val stream = checkNotNull(dst)
        if (fileEnd - stream.tailPosition < 12 || tailChunks >= 32) {
            stream.indexSearched = true
            state = State.DST
            return reposition(seek, stream.nextByte)
        }
        if (input.position != stream.tailPosition) return reposition(seek, stream.tailPosition)
        ++tailChunks
        input.readFully(stream.header, 0, 12)
        val length = bigLong(stream.header, 4)
        if (length < 0 || length > fileEnd - input.position - (length and 1)) {
            stream.indexSearched = true
            state = State.DST
            return reposition(seek, stream.nextByte)
        }
        stream.tailPosition = input.position + length + (length and 1)
        if (id(stream.header) == "DSTI") {
            stream.indexSearched = true
            if (stream.index.load(input, length, stream.end, stream.packet.size)) {
                stream.frame = (stream.seekFrame - 1).coerceAtLeast(0)
                stream.nextByte = stream.index.byteOffset(stream.frame)
            }
            state = State.DST
            return reposition(seek, stream.nextByte)
        }
        return Extractor.RESULT_CONTINUE
    }

    private fun readDst(input: ExtractorInput, seek: PositionHolder): Int {
        val stream = checkNotNull(dst)
        if (stream.frame == stream.frameCount) return Extractor.RESULT_END_OF_INPUT
        if (input.position != stream.nextByte) return reposition(seek, stream.nextByte)
        require(stream.end - stream.nextByte >= 14) { "Missing DST frame" }
        input.readFully(stream.header, 0, 12)
        val length = bigLong(stream.header, 4)
        val headerValid = id(stream.header) == "DSTF" && length in 2L..stream.packet.size.toLong()
        val declared = stream.index.declaredSize(stream.frame)
        if (declared != null && (!headerValid || declared.toLong() != length)) {
            stream.index.discardDeclared()
            stream.frame = stream.index.frameAt(stream.nextByte)
            stream.nextByte = stream.index.byteOffset(stream.frame)
            return reposition(seek, stream.nextByte)
        }
        require(headerValid) { "Invalid DST frame" }
        endAt(input.position, length + (length and 1), stream.end)
        val scanning = stream.frame + 1 < stream.seekFrame
        if (scanning) input.skipFully(length.toInt()) else input.readFully(stream.packet, 0, length.toInt())
        if (length and 1L != 0L) input.skipFully(1)
        var crc = -1L
        if (stream.end - input.position >= 12) {
            input.peekFully(stream.header, 0, 12)
            input.resetPeekPosition()
            if (id(stream.header) == "DSTC") {
                require(bigLong(stream.header, 4) == 4L && stream.end - input.position >= 16) { "Invalid DST CRC chunk" }
                input.skipFully(12)
                crc = ByteBuffer.wrap(readBytes(input, 4)).int.toLong() and 0xffffffffL
            }
        }
        val hasCrc = crc != -1L
        require(stream.hasCrc == null || stream.hasCrc == hasCrc) { "Inconsistent DST frame CRC chunks" }
        stream.hasCrc = hasCrc
        require(if (stream.frame + 1 == stream.frameCount) input.position == stream.end
            else stream.end - input.position >= 14) { "DST frame count disagrees with sound data" }
        stream.index.record(stream.frame, stream.nextByte)
        if (scanning) {
            stream.frame++
            stream.nextByte = input.position
            return Extractor.RESULT_CONTINUE
        }
        val decoded = stream.decoder.decode(stream.packet, length.toInt(), stream.channels, stream.samplesPerFrame, crc)
            ?: throw ParserException.createForMalformedContainer("Invalid or unsupported DST frame or CRC", null)
        var out = 0
        for (frame in 0 until stream.frameBytes step stream.channels * 2) {
            for (channel in 0 until stream.channels) {
                stream.payload[out++] = decoded.get(frame + channel)
                stream.payload[out++] = decoded.get(frame + stream.channels + channel)
            }
        }
        val canonical = stream.frame.toLong() * stream.samplesPerFrame / 16
        val skip = (seekCanonicalFrame - canonical).coerceIn(0, stream.samplesPerFrame.toLong() / 16)
        val byteOffset = skip.toInt() * stream.channels * 2
        val frame = canonical + skip
        if (byteOffset > 0) rememberHistory(stream.payload, 0, byteOffset)
        if (byteOffset < out) {
            emitPacket(stream.payload, byteOffset, out - byteOffset, frame,
                stream.samplesPerFrame - skip.toInt() * 16, frame * 1_000_000L / DsdFormat.carrierRateHz(stream.rate))
        }
        stream.frame++
        stream.nextByte = input.position
        return Extractor.RESULT_CONTINUE
    }

    private fun emitFormat(codec: String, rate: Int, channels: Int, maximum: Int, seekMap: SeekMap) {
        history = ByteArray(DsdPacket.historyBytes(rate, channels))
        track = output.track(0, C.TRACK_TYPE_AUDIO)
        track.format(Format.Builder().setSampleMimeType(DsdFormat.MIME).setCodecs(codec)
            .setSampleRate(rate).setChannelCount(channels).setMaxInputSize(maximum + history.size + DsdPacket.headerBytes)
            .setInitializationData(listOf(DsdPacket.descriptor))
            .setMetadata(metadata).build())
        output.endTracks()
        output.seekMap(seekMap)
    }

    private fun beginAudio() {
        val stream = checkNotNull(audio)
        val maximum = if (stream.container == Container.DSF) stream.blockBytes * stream.channels else 8_192
        samples = ByteArray(maximum)
        ordered = ByteArray(maximum)
        emitFormat(stream.container.name, stream.rateHz, stream.channels, maximum, object : SeekMap {
            override fun isSeekable() = true
            override fun getDurationUs() = stream.durationUs

            override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                val timestamp = timeUs.coerceIn(0, stream.durationUs)
                // Select the last frame whose truncated presentation timestamp
                // is at or before the requested microsecond.
                val frame = (((timestamp + 1) * stream.frameRate - 1) / 1_000_000L)
                    .coerceAtMost(stream.frames - 1)
                val before = frame / stream.seekStride * stream.seekStride
                val first = SeekPoint(stream.timeUs(before), stream.position(before))
                val after = before + stream.seekStride
                if (first.timeUs >= timeUs || after >= stream.frames) return SeekMap.SeekPoints(first)
                return SeekMap.SeekPoints(first, SeekPoint(stream.timeUs(after), stream.position(after)))
            }
        })
        state = State.AUDIO
    }

    private fun readAudio(input: ExtractorInput, seek: PositionHolder): Int {
        val stream = checkNotNull(audio)
        if (nextFrame >= stream.frames) return Extractor.RESULT_END_OF_INPUT
        val position = stream.position(nextFrame)
        if (input.position != position) return reposition(seek, position)
        val frames: Int
        var out = 0
        if (stream.container == Container.DSF) {
            val inBlock = (nextFrame % stream.seekStride).toInt()
            frames = minOf(stream.frames - nextFrame, stream.seekStride - inBlock).toInt()
            input.readFully(samples, 0, samples.size)
            for (frame in 0 until frames) {
                val offset = (frame + inBlock) * 2
                for (channel in 0 until stream.channels) {
                    val source = channel * stream.blockBytes + offset
                    val firstBit = (nextFrame + frame) * 16
                    ordered[out++] = canonicalByte(samples[source], stream.reverseBits, stream.samplesPerChannel - firstBit)
                    ordered[out++] = canonicalByte(samples[source + 1], stream.reverseBits, stream.samplesPerChannel - firstBit - 8)
                }
            }
        } else {
            frames = minOf(stream.frames - nextFrame, (samples.size / stream.frameBytes).toLong()).toInt()
            val tail = (nextFrame + frames == stream.frames && stream.samplesPerChannel % 16 != 0L)
            val available = frames * stream.frameBytes - if (tail) stream.channels else 0
            input.readFully(samples, 0, available)
            for (frame in 0 until frames) {
                val offset = frame * stream.frameBytes
                for (channel in 0 until stream.channels) {
                    ordered[out++] = samples[offset + channel]
                    ordered[out++] = if (tail && frame == frames - 1) 0x69 else samples[offset + stream.channels + channel]
                }
            }
        }
        val skip = (seekCanonicalFrame - nextFrame).coerceIn(0, frames.toLong()).toInt()
        val byteOffset = skip * stream.frameBytes
        val first = nextFrame + skip
        if (byteOffset > 0) rememberHistory(ordered, 0, byteOffset)
        if (byteOffset < out) {
            val bits = minOf(stream.samplesPerChannel - first * 16, (frames - skip) * 16L).toInt()
            emitPacket(ordered, byteOffset, out - byteOffset, first, bits, stream.timeUs(first))
        }
        nextFrame += frames
        return Extractor.RESULT_CONTINUE
    }

    private fun emitPacket(data: ByteArray, offset: Int, size: Int, firstFrame: Long, bits: Int, timeUs: Long) {
        packetHeader.clear()
        packetHeader.putLong(firstFrame).putInt(historyLength).putInt(bits)
        track.sampleData(ParsableByteArray(packetHeader.array()), DsdPacket.headerBytes)
        if (historyLength > 0) track.sampleData(ParsableByteArray(history, historyLength), historyLength)
        val source = ParsableByteArray(data, offset + size)
        source.setPosition(offset)
        track.sampleData(source, size)
        track.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, DsdPacket.headerBytes + historyLength + size, 0, null)
        rememberHistory(data, offset, size)
    }

    private fun rememberHistory(data: ByteArray, offset: Int, size: Int) {
        val copied = minOf(size, history.size)
        val retained = minOf(historyLength, history.size - copied)
        if (retained > 0) history.copyInto(history, 0, historyLength - retained, historyLength)
        data.copyInto(history, retained, offset + size - copied, offset + size)
        historyLength = retained + copied
    }

    private fun validateSamples(rate: Int, samples: Long) {
        require(samples in 1..rate.toLong() * MAX_SECONDS) { "Invalid DSD sample count" }
    }

    private fun canonicalByte(value: Byte, reverse: Boolean, remainingBits: Long): Byte {
        if (remainingBits <= 0) return 0x69
        val sample = if (reverse) REVERSED[value.toInt() and 255] else value
        if (remainingBits >= 8) return sample
        val mask = (255 shl (8 - remainingBits.toInt())) and 255
        return ((sample.toInt() and mask) or (0x69 and mask.inv())).toByte()
    }

    private fun parseId3(bytes: ByteArray): Metadata? = try {
        Id3Decoder().decode(bytes, bytes.size)
    } catch (_: IndexOutOfBoundsException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun reposition(seek: PositionHolder, position: Long): Int {
        seek.position = position
        return Extractor.RESULT_SEEK
    }

    private fun readBytes(input: ExtractorInput, count: Int) =
        ByteArray(count).also { input.readFully(it, 0, count) }

    private fun endAt(start: Long, count: Long, bound: Long): Long {
        require(start >= 0 && count >= 0 && count <= Long.MAX_VALUE - start) { "Invalid DSD chunk size" }
        val end = start + count
        require(bound == C.LENGTH_UNSET.toLong() || end <= bound) { "DSD chunk exceeds its container" }
        return end
    }

    private fun id(bytes: ByteArray, offset: Int = 0) = String(bytes, offset, 4, Charsets.US_ASCII)

    private fun bigLong(bytes: ByteArray, offset: Int) = ByteBuffer.wrap(bytes, offset, 8).long

    private fun littleLong(bytes: ByteArray, offset: Int) =
        ByteBuffer.wrap(bytes, offset, 8).order(ByteOrder.LITTLE_ENDIAN).long

    private companion object {
        const val MAX_CHUNKS = 512
        const val MAX_TAG_BYTES = 1024 * 1024
        const val MAX_SECONDS = 24 * 60 * 60L
        val REVERSED = ByteArray(256) { (Integer.reverse(it) ushr 24).toByte() }
    }
}
