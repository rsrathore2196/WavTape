package com.example.echo

import com.example.data.model.MusicTrack
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

class EchoFingerprintsTest {
    private fun track(id: String, name: String) =
        MusicTrack("local-audio-$id", name, "Artist $id", "", 100_000L, "", "", source = "LOCAL")

    @Test fun recordedMusicMatchesFromAnOffsetWithNoiseAndGainChange() = runBlocking {
        val pcm = fixture("sneaky-snitch")
        val random = Random(42)
        val excerpt = ShortArray(6 * ECHO_RATE) { index ->
            (pcm[8_373 + index] * .62 + random.nextInt(-240, 241)).toInt().toShort()
        }
        val recording = track("recording", "Sneaky Snitch")
        val other = track("different", "Different Melody")
        val refs = listOf(EchoReference(other, describe(render(intArrayOf(62, 67, 69, 66, 71, 72, 75, 73), 0, 8))),
            EchoReference(recording, describe(pcm)))
        val match = findEchoMatches(describe(excerpt), refs)
        assertTrue(match.reliable)
        assertEquals(listOf(recording), match.tracks)
    }

    @Test fun transposedHummingAndWhistlingMatchByMelodyWithoutAnExactSampleFingerprint() = runBlocking {
        val melody = intArrayOf(60, 64, 62, 67, 65, 69, 63, 66, 71, 64, 68)
        val unrelated = intArrayOf(64, 63, 67, 59, 61, 66, 68, 60, 62, 66, 67)
        val expected = track("expected", "Expected")
        val refs = listOf(EchoReference(expected, describe(render(melody, 0, 9))),
            EchoReference(track("wrong", "Wrong"), describe(render(unrelated, 0, 9))))
        for (key in listOf(-4, 23)) {
            val query = describe(render(melody.copyOfRange(1, 10), key, 7))
            val result = findEchoMatches(query, refs)
            assertEquals("key $key", listOf(expected), result.tracks)
            assertTrue(result.reliable)
        }
    }

    @Test fun aRealVocalRecordingAndATransposedHumanWhistleExerciseDistinctRoutes() = runBlocking {
        val sung = fixture("la-donna-vocal")
        val whistled = fixture("la-donna-whistle")
        val singer = track("opera", "La donna è mobile")
        val instrumental = track("instrumental", "Sneaky Snitch")
        val unrelated = EchoReference(instrumental, describe(fixture("sneaky-snitch")))
        val vocalMatch = findEchoMatches(describe(sung.copyOfRange(8_879, 8_879 + 6 * ECHO_RATE)),
            listOf(unrelated, EchoReference(singer, describe(sung))))
        assertEquals(listOf(singer), vocalMatch.tracks)
        assertTrue(vocalMatch.reliable)

        val whistle = track("whistle", "Whistling la donna è mobile")
        val performance = describe(whistled).copy(landmarks = LongArray(0))
        val speed = 1.10
        val shifted = ShortArray(((whistled.size - 1) / speed).toInt()) { i ->
            val at = i * speed
            val left = at.toInt()
            (whistled[left] + (whistled[left + 1] - whistled[left]) * (at - left)).toInt().toShort()
        }
        val melodyMatch = findEchoMatches(describe(shifted), listOf(unrelated, EchoReference(whistle, performance)))
        assertEquals(listOf(whistle), melodyMatch.tracks)
    }

    @Test fun silenceNoiseAndRepeatedTonesCannotProduceAMatch() = runBlocking {
        val melody = describe(render(intArrayOf(60, 64, 62, 67, 65, 69, 63, 66, 71, 64), 0, 8))
        val refs = listOf(EchoReference(track("original", "Original"), melody))
        val random = Random(37)
        val inputs = listOf(ShortArray(6 * ECHO_RATE), fixture("nondescript-hum"),
            ShortArray(6 * ECHO_RATE) { random.nextInt(-14_000, 14_000).toShort() },
            render(IntArray(12) { 64 }, 0, 8))
        for (input in inputs) assertTrue(findEchoMatches(describe(input), refs).tracks.isEmpty())
    }

    @Test fun ambiguousRecordingsRemainUncertainAndAnIndexStampProtectsReplacedFiles() = runBlocking {
        val tune = describe(render(intArrayOf(60, 64, 62, 67, 65, 69, 63, 66, 71, 64), 0, 8))
        val second = track("cover", "Cover")
        val first = track("original", "Original")
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { writeEchoFeatures(it, "revision-1", tune) }
        fun read(stamp: String) = DataInputStream(ByteArrayInputStream(out.toByteArray())).use { readEchoFeatures(it, stamp) }
        val restored = requireNotNull(read("revision-1"))
        assertArrayEquals(tune.landmarks, restored.landmarks)
        assertEquals(tune.notes, restored.notes)
        assertNull(read("revision-2"))
        val result = findEchoMatches(tune, listOf(EchoReference(first, restored), EchoReference(second, tune)))
        assertFalse(result.reliable)
        assertEquals(setOf(first, second), result.tracks.toSet())
    }

    private fun fixture(name: String): ShortArray {
        val resource = requireNotNull(javaClass.getResourceAsStream("/echo/$name.wav"))
        val input = ByteBuffer.wrap(resource.use { it.readBytes() }).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x46464952, input.getInt(0))
        assertEquals(16_000, input.getInt(24))
        // Locate the PCM data chunk even if the WAV initially contains INFO metadata.
        input.position(12)
        while (input.remaining() >= 8) {
            val id = input.int
            val size = input.int
            require(size in 0..input.remaining())
            if (id == 0x61746164) return ShortArray(size / 2) { input.short }
            input.position(input.position() + size + (size and 1))
        }
        error("The fixture has no PCM data")
    }

    private fun describe(pcm: ShortArray): EchoFeatures {
        val signal = EchoSignal()
        val builder = EchoFeatureBuilder()
        val peaks = IntArray(ECHO_PEAK_BANDS)
        for (position in 0..pcm.size - ECHO_FRAME step ECHO_FRAME) {
            val features = signal.analyze(pcm.copyOfRange(position, position + ECHO_FRAME), peaks, render = false)
            builder.append(peaks, features.visual.pitch)
        }
        return builder.snapshot()
    }

    private fun render(notes: IntArray, key: Int, beat: Int): ShortArray {
        val output = ArrayList<Short>()
        for ((index, note) in notes.withIndex()) {
            val hz = 440 * 2.0.pow((note + key - 69) / 12.0)
            val length = ECHO_FRAME * (beat + index % 2)
            for (sample in 0 until length) {
                val phase = 2 * PI * hz * sample / ECHO_RATE
                val fade = minOf(1.0, sample / 120.0, (length - sample) / 120.0)
                output += ((sin(phase) + if (key < 10) .19 * sin(phase * 2) else 0.0) * 8_000 * fade).toInt().toShort()
            }
        }
        return output.toShortArray()
    }
}
