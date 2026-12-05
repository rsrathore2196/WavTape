package com.example.assistant

import android.app.Application
import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import com.example.data.model.MusicTrack
import com.example.playback.AudioEffectsManager
import com.example.playback.AudioEffectsState
import com.example.playback.EQ_BAND_FREQS_HZ
import com.example.playback.SmartEqProfile
import com.example.playback.SmartEqMetadata
import com.example.playback.SmartEqTrack
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AiToolsTest {
    @Test fun structuredGeminiResponsesRejectTruncationAndTrailingObjects() {
        fun envelope(text: String, reason: String) = JSONObject().put("candidates", JSONArray().put(
            JSONObject().put("finishReason", reason).put("content", JSONObject().put("parts", JSONArray()
                .put(JSONObject().put("thought", true).put("text", "Ignore reasoning"))
                .put(JSONObject().put("text", text))))))
        assertEquals("ok", decodeGeminiObject(envelope("""{"value":"ok"}""", "STOP"))?.getString("value"))
        assertNull(decodeGeminiObject(envelope("""{"value":"ok"} {}""", "STOP")))
        assertNull(decodeGeminiObject(envelope("""{"value":"ok"}""", "MAX_TOKENS")))
    }

    @Test fun lyricResponseKeepsLineOrderAndRejectsMissingOrDuplicatedPositions() {
        fun lines(vararg indices: Int) = JSONObject().put("lines", JSONArray(indices.map {
            JSONObject().put("index", it).put("text", "Translation $it")
        }))
        assertEquals(listOf("Translation 0", "Translation 1"), decodeAiLyricLines(lines(1, 0), 2))
        assertNull(decodeAiLyricLines(lines(1, 1), 2))
        assertNull(decodeAiLyricLines(lines(0), 2))
        assertNull(decodeAiLyricLines(lines(-1, 0), 2))
    }

    @Test fun geminiLyricsBatchesKeepContextAndDoNotRejectSongsThatNeedMoreThanFiveRequests() = runBlocking {
        val lyrics = (0..255).map { "mera dil $it" }
        val starts = mutableListOf<Int>()
        val result = translateAiLyrics(lyrics, "en-GB", "pa") { input, schema ->
            val lines = input.getJSONArray("lines")
            val first = lines.getString(0).substringAfterLast(' ').toInt()
            starts += first
            val end = first + lines.length()
            val rows = schema.getJSONObject("properties").getJSONObject("lines")
            assertEquals(lines.length(), rows.getInt("minItems"))
            assertEquals(lines.length(), rows.getInt("maxItems"))
            assertEquals("Punjabi", input.getString("source_language_hint"))
            assertEquals(lyrics.subList((first - 2).coerceAtLeast(0), first),
                input.getJSONArray("preceding_context").strings())
            assertEquals(lyrics.subList(end, (end + 2).coerceAtMost(lyrics.size)),
                input.getJSONArray("following_context").strings())
            translationRows(lines.strings().map { "My heart " + it.substringAfterLast(' ') })
        }
        assertEquals(6, starts.size)
        assertEquals((0..255).map { "My heart $it" }, result)
    }

    @Test fun geminiLyricsUsesTheChosenWritingSystemAndRejectsUntranslatedScript() = runBlocking {
        val cases = listOf(
            Triple("pa", "Guru", "ਮੇਰਾ ਦਿਲ"),
            Triple("pa-Arab-PK", "Arab", "میرا دل"),
            Triple("zh-TW", "Hant", "我的心"),
            Triple("zh-CN", "Hans", "我的心"),
            Triple("mni-Mtei", "Mtei", "ꯑꯩꯒꯤ ꯊꯃꯣꯏ"),
            Triple("ko", "Kore", "내 마음"),
            Triple("en-GB", "Latn", "My heart")
        )
        for ((target, script, output) in cases) {
            val result = translateAiLyrics(listOf("dil mera"), target, null) { input, _ ->
                assertEquals(target, input.getString("target_language_tag"))
                assertEquals(script, input.getString("target_script_code"))
                assertTrue(input.isNull("source_language_hint"))
                translationRows(listOf(output))
            }
            assertEquals(target, listOf(output), result)
        }
        assertNull(translateAiLyrics(listOf("dil mera"), "pa", "hi") { _, _ ->
            translationRows(listOf("Mera dil"))
        })
    }

    private fun JSONArray.strings() = (0 until length()).map(::getString)

    private fun translationRows(lines: List<String>) = JSONObject().put("lines", JSONArray(lines.indices.reversed().map {
        JSONObject().put("index", it).put("text", lines[it])
    }))

    @Test fun smartEqUsesRealDspControlsAndRestoresManualSettingsWhenTurnedOff() {
        val before = AudioEffectsManager.manualConfiguration()
        try {
            val manual = AudioEffectsState(isEnabled = true, bassBoostStrength = 730, virtualizerStrength = 130)
            AudioEffectsManager.restoreConfiguration(manual)
            val fields = JSONObject().put("bass_boost_percent", 99).put("virtualizer_percent", 72)
            val gains = EQ_BAND_FREQS_HZ.map { if (it == 16_000) -8 else 2 }
            val profile = SmartEqProfile.decode(fields.put("band_gains_db", JSONArray(gains)), channelCount = 2)!!
            AudioEffectsManager.setSmartAdjustment(true, profile)
            val effective = AudioEffectsManager.effectsState.value
            assertTrue(effective.smartAdjustActive)
            assertTrue(effective.smartSpatialOverride)
            assertEquals(450, effective.bassBoostStrength)
            assertEquals(500, effective.virtualizerStrength)
            assertEquals(200.toShort(), effective.bands.first { it.centerFreqHz == 630 }.levelMb)
            assertEquals(.975f, effective.bands.first { it.centerFreqHz == 63 }.gainDb, .01f)
            assertEquals((-300).toShort(), effective.bands.last().levelMb)
            AudioEffectsManager.setBassBoost(0)
            assertEquals(450, AudioEffectsManager.effectsState.value.bassBoostStrength)
            assertEquals(730, AudioEffectsManager.manualConfiguration().bassBoostStrength)
            AudioEffectsManager.setSmartAdjustment(true, null)
            assertEquals(730, AudioEffectsManager.effectsState.value.bassBoostStrength)
            assertFalse(AudioEffectsManager.effectsState.value.smartSpatialOverride)
            AudioEffectsManager.setSmartAdjustment(false, null)
            assertFalse(AudioEffectsManager.effectsState.value.smartAdjustActive)
            assertEquals(130, AudioEffectsManager.effectsState.value.virtualizerStrength)
            assertNull(SmartEqProfile.decode(fields.put("bass_boost_percent", "40")))
        } finally {
            AudioEffectsManager.setSmartAdjustment(false, null)
            AudioEffectsManager.restoreConfiguration(before)
        }
    }

    @Test fun adaptiveProfileReplacesStudioMasterAndRestoresManualOrFlatOnExit() {
        val previous = AudioEffectsManager.manualConfiguration()
        val gains = EQ_BAND_FREQS_HZ.map { if (it < 1_000) -1f else 1.5f }
        val profile = SmartEqProfile.decode(JSONObject().put("band_gains_db", JSONArray(gains))
            .put("bass_boost_percent", 12).put("virtualizer_percent", 20))!!
        try {
            val studio = AudioEffectsManager.presetState(
                AudioEffectsState(isEnabled = true, crystalClarityEnabled = true), "Studio Master"
            )
            AudioEffectsManager.restoreConfiguration(studio)
            AudioEffectsManager.setSmartAdjustment(true, profile)
            assertEquals(gains, AudioEffectsManager.effectsState.value.bands.map { it.gainDb })
            assertTrue(AudioEffectsManager.effectsState.value.crystalClarityEnabled)
            AudioEffectsManager.setCrystalClarityEnabled(false)
            assertFalse(AudioEffectsManager.effectsState.value.crystalClarityEnabled)
            assertTrue(AudioEffectsManager.effectsState.value.smartAdjustActive)
            assertEquals(gains, AudioEffectsManager.effectsState.value.bands.map { it.gainDb })
            assertEquals(studio.bands, AudioEffectsManager.manualConfiguration().bands)
            AudioEffectsManager.setSmartAdjustment(false, null)
            assertEquals(studio.bands, AudioEffectsManager.effectsState.value.bands)

            AudioEffectsManager.setEnabled(false)
            AudioEffectsManager.setSmartAdjustment(true, profile)
            AudioEffectsManager.setCrystalClarityEnabled(true)
            assertTrue(AudioEffectsManager.effectsState.value.isEnabled)
            assertEquals(gains, AudioEffectsManager.effectsState.value.bands.map { it.gainDb })
            AudioEffectsManager.setSmartAdjustment(false, null)
            val flat = AudioEffectsManager.effectsState.value
            assertFalse(flat.isEnabled)
            assertTrue(flat.crystalClarityEnabled)
            assertEquals("Flat", flat.selectedPreset)
            assertTrue(flat.bands.all { it.levelMb == 0.toShort() })
            assertEquals(studio.bands, AudioEffectsManager.manualConfiguration().bands)
        } finally {
            AudioEffectsManager.setSmartAdjustment(false, null)
            AudioEffectsManager.restoreConfiguration(previous)
        }
    }

    @Test fun smartEqValidatesEachBandAndDisablesStereoWideningForOtherChannelLayouts() {
        val gains = JSONArray(List(EQ_BAND_FREQS_HZ.size) { 2 })
        val response = JSONObject().put("band_gains_db", gains).put("bass_boost_percent", 12)
            .put("virtualizer_percent", 25)
        val stereo = SmartEqProfile.decode(response, channelCount = 2, sampleRate = 16_000)!!
        assertEquals(25, stereo.virtualizerPercent)
        assertEquals(2f, stereo.gainsDb[EQ_BAND_FREQS_HZ.indexOf(6300)], .001f)
        assertEquals(0f, stereo.gainsDb[EQ_BAND_FREQS_HZ.indexOf(10_000)], .001f)
        for (channels in listOf(1, 6)) assertEquals(0, SmartEqProfile.decode(response, channelCount = channels)!!.virtualizerPercent)
        assertNull(SmartEqProfile.decode(response.put("band_gains_db", JSONArray(List(14) { 2 }))))
        assertNull(SmartEqProfile.decode(response.put("band_gains_db", gains.put(9, "2"))))
    }

    @Test fun smartEqDoesNotInventTempoOrSendPrivateLocalTrackMetadata() {
        val privateTrack = MusicTrack("local-id", "Private title", "Personal artist", "Private album", 100_000,
            "", "content://private/path", genre = "acoustic")
        val input = SmartEqTrack.from(privateTrack)!!.json()
        assertTrue(input.isNull("title"))
        assertTrue(input.isNull("artist"))
        assertTrue(input.isNull("tempo_bpm"))
        assertEquals("acoustic leaning", input.getString("production"))
        assertFalse(input.toString().contains("local-id"))
        assertNull(SmartEqTrack.from(privateTrack.copy(genre = "Unknown")))
    }

    @Test fun smartEqReadsRealTempoAndProductionFromDecoderMetadataWhenProvided() {
        val tagged = Metadata(TextInformationFrame("TBPM", null, listOf("124.5")),
            VorbisComment("PRODUCTION", "electronic"), VorbisComment("GENRE", "House"))
        try {
            SmartEqMetadata.accept("local-id", tagged, channelCount = 2, sampleRate = 96_000)
            val track = MusicTrack("local-id", "Title", "Artist", "Album", 0, "", "file:///private")
            val input = SmartEqTrack.from(track, SmartEqMetadata.current.value?.second)!!.json()
            assertEquals(124.5, input.getDouble("tempo_bpm"), 0.0)
            assertEquals("electronic", input.getString("production"))
            assertEquals("house", input.getString("genre"))
            assertEquals(2, input.getInt("channel_count"))
            assertEquals(96_000, input.getInt("sample_rate_hz"))
            val bands = input.getJSONArray("band_centers_hz")
            assertArrayEquals(EQ_BAND_FREQS_HZ, IntArray(bands.length()) { bands.getInt(it) })
            assertTrue(input.isNull("title"))
            assertFalse(input.toString().contains("private"))
            assertNull(SmartEqMetadata.read(Metadata(VorbisComment("BPM", "4000"))))
        } finally { SmartEqMetadata.select(null) }
    }

    @Test fun smartEqDoesNotResurrectTempoAfterAnUntaggedSong() {
        try {
            SmartEqMetadata.accept("a", Metadata(TextInformationFrame("TBPM", "Tempo", listOf("120"))))
            assertEquals(120.0, SmartEqMetadata.current.value!!.second.bpm!!, .001)
            SmartEqMetadata.accept("b", null)
            SmartEqMetadata.select("a")
            assertNull(SmartEqMetadata.current.value)
        } finally { SmartEqMetadata.select(null) }
    }
}
