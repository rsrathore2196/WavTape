package com.example.playback

import android.app.Application
import android.media.MediaCodec
import android.media.MediaFormat
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.DummyTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.ByteArrayOutputStream
import java.io.EOFException
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class LosslessSoftwareCodecTest {
    @Test fun actualMedia3ContainersExposeUsableInitializationAndDecodeExactly() {
        val fixtures = System.getenv("WAVTAPE_LOSSLESS_FIXTURES")
        assumeTrue(fixtures != null)
        val root = File(checkNotNull(fixtures))
        for (codec in listOf("flac", "alac")) for (bits in listOf(16, 24, 32)) {
            val file = File(root, "$bits.${if (codec == "flac") "flac" else "m4a"}")
            val bytes = file.readBytes()
            fun input(position: Long): DefaultExtractorInput {
                var next = position.toInt()
                return DefaultExtractorInput(DataReader { target, offset, length ->
                    val count = minOf(bytes.size - next, length)
                    if (count <= 0) C.RESULT_END_OF_INPUT else {
                        bytes.copyInto(target, offset, next, next + count)
                        next += count
                        count
                    }
                }, position, bytes.size.toLong())
            }
            var input = input(0)
            val extractor = DefaultExtractorsFactory().createExtractors(Uri.fromFile(file), emptyMap()).first {
                try { it.sniff(input) } catch (_: EOFException) { false } finally { input.resetPeekPosition() }
            }
            var format: Format? = null
            val packet = ByteArrayOutputStream()
            val packets = ArrayList<Pair<Long, ByteArray>>()
            val track = object : TrackOutput by DummyTrackOutput() {
                override fun format(value: Format) { format = value }
                override fun sampleData(reader: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                    val buffer = ByteArray(length)
                    val count = reader.read(buffer, 0, length)
                    if (count > 0) packet.write(buffer, 0, count)
                    else if (!allowEndOfInput) throw EOFException()
                    return count
                }
                override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                    packet.write(ByteArray(length).also { data.readBytes(it, 0, length) })
                }
                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                    val data = packet.toByteArray()
                    val start = data.size - size - offset
                    assertTrue(start >= 0)
                    packets += timeUs to data.copyOfRange(start, start + size)
                    packet.reset()
                    packet.write(data, start + size, offset)
                }
            }
            try {
                extractor.init(object : ExtractorOutput {
                    override fun track(id: Int, type: Int): TrackOutput = if (type == C.TRACK_TYPE_AUDIO) track else DummyTrackOutput()
                    override fun endTracks() = Unit
                    override fun seekMap(seekMap: SeekMap) { assertTrue(seekMap.durationUs > 0) }
                })
                val next = PositionHolder()
                var calls = 0
                while (true) {
                    check(++calls < 256)
                    when (extractor.read(input, next)) {
                        Extractor.RESULT_END_OF_INPUT -> break
                        Extractor.RESULT_SEEK -> input = input(next.position)
                    }
                }
            } finally { extractor.release() }

            val actual = checkNotNull(format)
            val decoder = checkNotNull(LosslessSoftwareCodec.decoderInfo(actual)) { "$codec $bits: $actual" }
            if (bits > 16) {
                val attempts = LosslessDecoderAttempts()
                val selectEncoding: (String) -> Int? = { FlacPrecisionRecovery.preferredPcmEncoding(actual, it) }
                assertTrue(FlacPrecisionRecovery.measuredPrecisionReduced(actual, C.ENCODING_PCM_16BIT))
                assertEquals(decoder.name, attempts.next("period", actual, FlacPrecisionRecovery.DECODER_NAME,
                    C.ENCODING_PCM_16BIT, listOf(decoder.name), selectEncoding))
                assertNull(attempts.next("period", actual, decoder.name, selectEncoding(decoder.name),
                    listOf(decoder.name), selectEncoding))
            }
            val configuration = MediaCodecAdapter.Configuration.createForAudioDecoding(decoder,
                MediaFormat.createAudioFormat(checkNotNull(actual.sampleMimeType), 48_000, 2), actual, null, null)
            val adapter = LosslessSoftwareCodec.factory { error("unexpected platform codec") }.createAdapter(configuration)
            val decoded = ByteArrayOutputStream()
            try {
                assertTrue(packets.isNotEmpty())
                for ((timestamp, payload) in packets) {
                    val index = adapter.dequeueInputBufferIndex()
                    checkNotNull(adapter.getInputBuffer(index)).put(payload)
                    adapter.queueInputBuffer(index, 0, payload.size, timestamp, 0)
                    val output = MediaCodec.BufferInfo()
                    var slot = adapter.dequeueOutputBufferIndex(output)
                    if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val encoding = adapter.outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        assertEquals(listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)[bits / 8 - 2], encoding)
                        slot = adapter.dequeueOutputBufferIndex(output)
                    }
                    assertTrue(slot >= 0)
                    assertEquals(timestamp, output.presentationTimeUs)
                    decoded.write(ByteArray(output.size).also { checkNotNull(adapter.getOutputBuffer(slot)).get(it) })
                    adapter.releaseOutputBuffer(slot, false)
                }
            } finally { adapter.release() }
            assertArrayEquals("$codec $bits", File(root, "$codec-$bits.pcm").readBytes(), decoded.toByteArray())
        }
    }

    @Test fun independentFlacAndAlacMatchEveryIntegerSampleAcrossPacketsAndSeeks() {
        val fixtures = System.getenv("WAVTAPE_LOSSLESS_FIXTURES")
        assumeTrue(fixtures != null)
        val root = File(checkNotNull(fixtures))
        for (codec in listOf("flac", "alac")) for ((bits, encoding) in listOf(
            16 to C.ENCODING_PCM_16BIT, 24 to C.ENCODING_PCM_24BIT, 32 to C.ENCODING_PCM_32BIT)) {
            val prefix = "$codec-$bits"
            val config = File(root, "$prefix.cfg").readBytes()
            val expected = File(root, "$prefix.pcm").readBytes()
            val packetData = ByteBuffer.wrap(File(root, "$prefix.packets").readBytes())
            val mime = if (codec == "flac") MimeTypes.AUDIO_FLAC else MimeTypes.AUDIO_ALAC
            val initialization = if (codec == "flac") "fLaC".toByteArray() + byteArrayOf(0, 0, 0, 34) + config else config
            val format = Format.Builder().setSampleMimeType(mime).setChannelCount(2).setSampleRate(48_000)
                .setInitializationData(listOf(initialization)).build()
            val info = checkNotNull(LosslessSoftwareCodec.decoderInfo(format)) { "Missing host lossless JNI library" }
            val factory = LosslessSoftwareCodec.factory { error("software routing selected a platform codec") }
            val adapter = factory.createAdapter(MediaCodecAdapter.Configuration.createForAudioDecoding(info,
                MediaFormat.createAudioFormat(mime, 48_000, 2), format, null, null))
            try {
                var gotFormat = false
                fun decode(bytes: ByteArray, timestamp: Long): ByteArray {
                    val index = adapter.dequeueInputBufferIndex()
                    checkNotNull(adapter.getInputBuffer(index)).put(bytes)
                    adapter.queueInputBuffer(index, 0, bytes.size, timestamp, 0)
                    assertEquals(MediaCodec.INFO_TRY_AGAIN_LATER, adapter.dequeueInputBufferIndex())
                    val bufferInfo = MediaCodec.BufferInfo()
                    if (!gotFormat) {
                        assertEquals(MediaCodec.INFO_OUTPUT_FORMAT_CHANGED, adapter.dequeueOutputBufferIndex(bufferInfo))
                        assertEquals(encoding, adapter.outputFormat.getInteger(MediaFormat.KEY_PCM_ENCODING))
                        gotFormat = true
                    }
                    val output = adapter.dequeueOutputBufferIndex(bufferInfo)
                    assertEquals(timestamp, bufferInfo.presentationTimeUs)
                    return ByteArray(bufferInfo.size).also { checkNotNull(adapter.getOutputBuffer(output)).get(it) }
                        .also { adapter.releaseOutputBuffer(output, false) }
                }
                val decoded = ByteArrayOutputStream()
                var last = ByteArray(0)
                var lastLength = 0
                while (packetData.hasRemaining()) {
                    last = ByteArray(packetData.int).also { packetData.get(it) }
                    val next = decode(last, 10_000L + decoded.size())
                    lastLength = next.size
                    decoded.write(next)
                }
                assertArrayEquals(prefix, expected, decoded.toByteArray())
                adapter.flush()
                gotFormat = false
                assertArrayEquals(prefix, expected.takeLast(lastLength).toByteArray(), decode(last, 99_000L))
                val eos = adapter.dequeueInputBufferIndex()
                adapter.queueInputBuffer(eos, 0, 0, 100_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                val tail = MediaCodec.BufferInfo()
                assertEquals(0, adapter.dequeueOutputBufferIndex(tail))
                assertEquals(MediaCodec.BUFFER_FLAG_END_OF_STREAM, tail.flags)
                assertEquals(0, tail.size)
            } finally { adapter.release() }
        }
    }
}
