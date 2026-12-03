package com.example.playback.dsd

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.content.res.AssetFileDescriptor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Bundle
import android.provider.MediaStore
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DummyTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assume.assumeTrue
import java.io.File
import java.security.MessageDigest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowContentResolver
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer
import java.nio.ByteOrder

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class DsdExtractorTest {
    @Test fun authorizedMediaSearchValidatesGenericFilesAndKeepsStableTrackIdentity() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val artist = id3Frame("TPE1", byteArrayOf(0) + "Local Artist".toByteArray())
        val image = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a56kAAAAASUVORK5CYII=")
        val picture = id3Frame("APIC", byteArrayOf(0) + "image/png".toByteArray() + byteArrayOf(0, 3, 0) + image)
        val fields = artist + picture
        val tags = "ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, (fields.size shr 7).toByte(),
            (fields.size and 0x7f).toByte()) + fields
        val recording = (dsf(bitOrder = 8) + tags).also {
            ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putLong(12, it.size.toLong()).putLong(20, 100)
        }
        val valid = File.createTempFile("valid", ".dsf", app.cacheDir).apply { writeBytes(recording) }
        val fake = File.createTempFile("fake", ".dsf", app.cacheDir).apply { writeBytes(valid.readBytes().copyOf(16)) }
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "application/octet-stream"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?,
                sortOrder: String?) = MatrixCursor(projection ?: emptyArray()).apply {
                if (projection?.singleOrNull() == MediaStore.MediaColumns._ID) {
                    addRow(arrayOf(1L))
                    addRow(arrayOf(2L))
                } else addRow(arrayOf("Test Recording.dsf"))
            }
            override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
                ParcelFileDescriptor.open(if (uri.lastPathSegment == "1") valid else fake,
                    ParcelFileDescriptor.MODE_READ_ONLY)
            override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?): AssetFileDescriptor =
                AssetFileDescriptor(openFile(uri, "r"), 0, AssetFileDescriptor.UNKNOWN_LENGTH)
            override fun insert(uri: Uri, values: ContentValues?): Uri? = null
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
        }
        provider.attachInfo(app, ProviderInfo().apply { authority = MediaStore.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
        val uri = android.content.ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), 1)
        val selected = DsdOpenRequest.track(app, uri, false)!!
        val indexed = com.example.data.local.LocalAudioMetadata.read(app,
            com.example.data.local.LocalAudioMetadata.Candidate(uri, "Test Recording.dsf", "Music", valid.length(), 1), 2)!!
        assertEquals("DSF", indexed.codec)
        assertEquals("LOCAL", indexed.track().source)
        assertEquals("Local Artist", indexed.artist)
        assertTrue(File(checkNotNull(Uri.parse(indexed.artwork).path)).isFile)
        assertEquals(indexed.id, selected.id)

    }

    private fun id3Frame(id: String, data: ByteArray): ByteArray =
        ByteBuffer.allocate(10 + data.size).put(id.toByteArray()).putInt(data.size).putShort(0).put(data).array()

    @Test fun dsfReversesOnlyLsbFirstBitsAndPreservesChronologicalChannelsAndSeeking() {
        val bytes = dsf(bitOrder = 1)
        val stream = Reader(bytes)
        stream.consume()
        assertEquals("DSF", stream.format.codecs)
        assertEquals(DsdFormat.MIME, stream.format.sampleMimeType)
        assertEquals(2_822_400, stream.format.sampleRate)
        assertEquals(2, stream.format.channelCount)
        assertEquals(11L, stream.seekMap.durationUs)
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0x40, 0x20, 0x10), stream.payloads[0])
        assertArrayEquals(byteArrayOf(8, 4, 2, 1), stream.payloads[1])
        assertEquals(listOf(0L, 5L), stream.times)

        val point = stream.seekMap.getSeekPoints(6).first
        assertEquals(96L, point.position)
        stream.seek(point.position, point.timeUs)
        stream.consume()
        assertArrayEquals(byteArrayOf(8, 4, 2, 1), stream.payloads.single())
        assertEquals(listOf(5L), stream.times)
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0x40, 0x20, 0x10), stream.preRoll.single())
    }

    @Test fun dsd1024ParsesToOriginalPayloadAndRate() {
        val stream = Reader(dsf(bitOrder = 8, rate = 45_158_400))
        stream.consume()
        assertEquals(45_158_400, stream.format.sampleRate)
        assertArrayEquals(byteArrayOf(1, 2, 4, 8), stream.payloads.first())
    }

    @Test fun dffKeepsMsbOrderAndRearrangesByteInterleavingToTwoChronologicalBytesPerChannel() {
        val stream = Reader(dff(), lengthKnown = false)
        stream.consume()
        assertEquals("DFF", stream.format.codecs)
        assertEquals(11_289_600, stream.format.sampleRate)
        assertArrayEquals(byteArrayOf(1, 2, 10, 20, 3, 4, 30, 40), stream.payloads.single())
        assertTrue(stream.seekMap.isSeekable)

        val point = stream.seekMap.getSeekPoints(2).first
        stream.seek(point.position, 2)
        stream.consume()
        assertArrayEquals(byteArrayOf(3, 4, 30, 40), stream.payloads.single())
    }

    @Test fun partialFinalFramesKeepOriginalBitsAndPadOnlyWithDsdIdle() {
        val dsf = Reader(dsf(bitOrder = 8, sampleCount = 20))
        dsf.consume()
        assertEquals(7L, dsf.seekMap.durationUs)
        assertArrayEquals(byteArrayOf(0x19, 0x69, 0x49, 0x69), dsf.payloads.last())
        val dff = Reader(dff(payload = byteArrayOf(1, 10, 2, 20, 3, 30)))
        dff.consume()
        assertArrayEquals(byteArrayOf(1, 2, 10, 20, 3, 0x69, 30, 0x69), dff.payloads.single())
    }

    @Test fun compressedDstAndFrameCrcMatchIndependentReference() {
        val path = System.getenv("WAVTAPE_DST_FATE_FIXTURE")
        assumeTrue(path != null)
        check(DstDecoder.isAvailable) { "The host DST JNI library must be on the loader path" }
        val bytes = File(checkNotNull(path)).readBytes()
        assertEquals("29d305bd19731ce079324ed14ac17254f254115d7787b5646a943e367b238ed0", digest(bytes))
        val reader = Reader(bytes)
        reader.consume()
        assertEquals("DST", reader.format.codecs)
        assertEquals(133_333L, reader.seekMap.durationUs)
        assertEquals("7261a04ac929bcf481b5bf8d95bb35106b3275f221afbb818256612233b5c095",
            digest(reader.payloads.reduce(ByteArray::plus)))
        val checksums = longArrayOf(0x35e97b02L, 0xb2cc85c7L, 0x3b5eb7a0L, 0xf48431d1L, 0x2175ad72L,
            0x2fb84475L, 0x21260931L, 0x4035d928L, 0xba991ef2L, 0x09b2d092L)
        fun withCrc(corruptFirst: Boolean): ByteArray {
            var position = 148
            val output = java.io.ByteArrayOutputStream()
            output.write(bytes, 0, position)
            for ((index, crc) in checksums.withIndex()) {
                val size = ByteBuffer.wrap(bytes, position + 4, 8).long.toInt()
                val frameBytes = 12 + size + (size and 1)
                output.write(bytes, position, frameBytes)
                position += frameBytes
                output.write(chunk("DSTC", ByteBuffer.allocate(4)
                    .putInt(crc.toInt() xor if (index == 0 && corruptFirst) 1 else 0).array()))
            }
            return output.toByteArray().also {
                ByteBuffer.wrap(it).putLong(4, it.size.toLong() - 12).putLong(122, it.size.toLong() - 130)
            }
        }
        val verified = Reader(withCrc(false))
        verified.consume()
        assertEquals(reader.payloads.size, verified.payloads.size)
        assertEquals(digest(reader.payloads.reduce(ByteArray::plus)), digest(verified.payloads.reduce(ByteArray::plus)))
        val corrupt = Reader(withCrc(true))
        assertThrows(ParserException::class.java) { corrupt.consume() }
        assertTrue(corrupt.payloads.isEmpty())
    }

    @Test fun referenceSegmentedPacketAndIndexSeekMatchOriginalPayload() {
        val path = System.getenv("WAVTAPE_DST_FATE_FIXTURE")
        assumeTrue(path != null)
        check(DstDecoder.isAvailable)
        val header = File(checkNotNull(path)).readBytes().copyOf(148)
        // Two filter segments with different predictors and probability tables.
        // The byte-interleaved result matched the independent Philips decoder.
        val hex = "e0008203c0000007fc100000808100"
        val packet = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray() + ByteArray(102)
        val decoded = DstDecoder(9_409).decode(packet, packet.size, 2, 37_632, -1)!!
        assertEquals("96256272d2de107c13af78fb83a51238181bd46796ae3674e71882d96542da26",
            digest(ByteArray(decoded.remaining()).also { decoded.get(it) }))
        val frame = chunk("DSTF", packet)
        val count = 3
        val audio = header + frame + frame + frame
        val index = ByteBuffer.allocate(count * 12).apply {
            repeat(count) { putLong(160L + it * frame.size).putInt(packet.size) }
        }
        val bytes = audio + chunk("DSTI", index.array())
        ByteBuffer.wrap(bytes).putInt(142, count).putLong(122, audio.size.toLong() - 130)
            .putLong(4, bytes.size.toLong() - 12)
        val reader = Reader(bytes, tail = true)
        reader.consume()
        val expected = reader.payloads[2]
        val request = 26_666L
        reader.seek(reader.seekMap.getSeekPoints(request).first.position, request)
        reader.consume()
        assertEquals(148L + 2 * frame.size, reader.seekMap.getSeekPoints(request).first.position)
        assertArrayEquals(expected, reader.payloads.single())
        assertTrue(reader.preRoll.single().isNotEmpty())
        val corrupt = bytes.clone()
        ByteBuffer.wrap(corrupt).putLong(audio.size + 12 + 12, 160L)
        val fallback = Reader(corrupt, tail = true)
        fallback.consume()
        fallback.seek(fallback.seekMap.getSeekPoints(request).first.position, request)
        fallback.consume()
        assertEquals(148L, fallback.seekMap.getSeekPoints(request).first.position)
        assertArrayEquals(expected, fallback.payloads.single())
    }

    @Test fun independentlyDecodedDst128AndDst256PreserveAllPayloadBytes() {
        assumeTrue(System.getenv("WAVTAPE_DST_FATE_FIXTURE") != null)
        check(DstDecoder.isAvailable)
        fun verify(rate: Int, header: String, padding: Int, expected: String) {
            val samples = rate / 75
            val packet = header.chunked(2).map { it.toInt(16).toByte() }.toByteArray() + ByteArray(padding)
            val decoded = DstDecoder(samples / 4 + 1).decode(packet, packet.size, 2, samples, -1)!!
            assertEquals(expected, digest(ByteArray(decoded.remaining()).also { decoded.get(it) }))
        }
        // The Philips reference was built with its per-bit table size
        // increased from a DSD64 frame to a DSD256 frame.
        verify(5_644_800, "e0004080f0000001ff04000020204000", 205,
            "8215966ccc6fa668b0afa3319892dc45333e6ebbb20b864d56ccccc112e35913")
        verify(11_289_600, "e00020203c0000007fc1000008081000", 414,
            "5c89242be0cbf765002f9549f295e8ade53ebec3ea8f95d92af078422129763b")

        val bits256 = 11_289_600 / 75
        val bytes = ByteArray(bits256 / 4) { (it * 29 + it / 11).toByte() }
        val packet256 = byteArrayOf(0) + bytes
        val raw = DstDecoder(packet256.size).decode(packet256, packet256.size, 2, bits256, -1)!!
        assertArrayEquals(bytes, ByteArray(raw.remaining()).also { raw.get(it) })
    }

    @Test fun dstSeekMapUsesOnlyPreviouslyVerifiedOffsets() {
        val index = DstStreamIndex(301, 100)
        assertEquals(100L, index.getSeekPoints(2_400_000).first.position)
        index.record(150, 28_000)
        assertEquals(100L, index.getSeekPoints(2_400_000).first.position)
        index.record(75, 20_000)
        index.record(150, 28_000)
        val point = index.getSeekPoints(2_400_000).first
        assertEquals(28_000L, point.position)
        assertEquals(150, index.frameAt(point.position))
    }

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test fun malformedBoundsAndCompressedDstNeverEmitDsdSamples() {
        val truncated = Reader(dsf(bitOrder = 8).dropLast(1).toByteArray())
        assertThrows(ParserException::class.java) { truncated.consume() }
        assertTrue(truncated.payloads.isEmpty())

        val dst = Reader(dff(compression = "DST "))
        val unsupported = assertThrows(ParserException::class.java) { dst.consume() }
        assertTrue(unsupported.contentIsMalformed)
        assertTrue(dst.payloads.isEmpty())
    }

    private class Reader(private val contents: ByteArray, private val lengthKnown: Boolean = true,
        tail: Boolean = false) {
        private val extractor = DsdExtractor(readTrailingTags = tail)
        private var input = input(0)
        lateinit var format: Format
        lateinit var seekMap: SeekMap
        val payloads = mutableListOf<ByteArray>()
        val preRoll = mutableListOf<ByteArray>()
        private val packet = java.io.ByteArrayOutputStream()
        val times = mutableListOf<Long>()
        private val track = object : TrackOutput by DummyTrackOutput() {
            override fun format(format: Format) { this@Reader.format = format }
            override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                packet.write(ByteArray(length).also { data.readBytes(it, 0, it.size) })
            }
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                times += timeUs
                val decoded = DsdPacket.read(ByteBuffer.wrap(packet.toByteArray()), format.sampleRate, format.channelCount)
                payloads += ByteArray(decoded.payload.remaining()).also { decoded.payload.get(it) }
                preRoll += ByteArray(decoded.history.remaining()).also { decoded.history.get(it) }
                packet.reset()
            }
        }

        init {
            assertTrue(extractor.sniff(input))
            assertEquals(0L, input.peekPosition)
            extractor.init(object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput {
                    assertEquals(C.TRACK_TYPE_AUDIO, type)
                    return track
                }
                override fun endTracks() = Unit
                override fun seekMap(seekMap: SeekMap) { this@Reader.seekMap = seekMap }
            })
        }

        fun seek(position: Long, timeUs: Long) {
            payloads.clear()
            preRoll.clear()
            times.clear()
            input = input(position)
            extractor.seek(position, timeUs)
        }

        fun consume() {
            val next = PositionHolder()
            repeat(32) {
                when (extractor.read(input, next)) {
                    Extractor.RESULT_END_OF_INPUT -> return
                    Extractor.RESULT_SEEK -> input = input(next.position)
                }
            }
            error("Extractor made no progress")
        }

        private fun input(position: Long): DefaultExtractorInput {
            var next = position.toInt()
            val reader = DataReader { destination, index, length ->
                val count = minOf(length, contents.size - next)
                if (count <= 0) C.RESULT_END_OF_INPUT else {
                    contents.copyInto(destination, index, next, next + count)
                    next += count
                    count
                }
            }
            return DefaultExtractorInput(reader, position, if (lengthKnown) contents.size.toLong() else C.LENGTH_UNSET.toLong())
        }
    }

    private fun dsf(bitOrder: Int, sampleCount: Long = 32, rate: Int = 2_822_400): ByteArray = ByteBuffer.allocate(100).order(ByteOrder.LITTLE_ENDIAN).run {
        put("DSD ".toByteArray()).putLong(28).putLong(100).putLong(0)
        put("fmt ".toByteArray()).putLong(52)
        putInt(1).putInt(0).putInt(2).putInt(2).putInt(rate).putInt(bitOrder).putLong(sampleCount).putInt(2).putInt(0)
        put("data".toByteArray()).putLong(20).put(byteArrayOf(1, 2, 4, 8, 16, 32, 64, 0x80.toByte()))
        array()
    }

    private fun dff(compression: String = "DSD ", payload: ByteArray = byteArrayOf(1, 10, 2, 20, 3, 30, 4, 40)): ByteArray {
        val rate = chunk("FS  ", ByteBuffer.allocate(4).putInt(11_289_600).array())
        val channels = chunk("CHNL", byteArrayOf(0, 2) + "SLFTSRGT".toByteArray())
        val type = chunk("CMPR", compression.toByteArray() + byteArrayOf(0))
        val properties = chunk("PROP", "SND ".toByteArray() + rate + channels + type)
        val formVersion = chunk("FVER", byteArrayOf(1, 5, 0, 0))
        val sound = chunk(compression, payload)
        return chunk("FRM8", "DSD ".toByteArray() + formVersion + properties + sound)
    }

    private fun chunk(id: String, bytes: ByteArray): ByteArray = ByteBuffer
        .allocate(12 + bytes.size + (bytes.size and 1))
        .put(id.toByteArray()).putLong(bytes.size.toLong()).put(bytes).array()
}
