package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AudioEffectsPreferences
import com.example.playback.AudioEffectsManager
import com.example.playback.AudioEffectsState
import com.example.playback.EQ_BAND_FREQS_HZ
import com.example.playback.EqPreset
import com.example.playback.EqualizerPresets
import com.example.playback.PsychoacousticAudioProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AudioEffectsPreferencesTest {
    private val base = AudioEffectsState()

    @Test fun firstRunUsesFlatWhetherTheEqualizerIsOnOrOff() {
        assertFalse(base.isEnabled)
        assertEquals("Flat", base.activePreset)
        for (effective in listOf(AudioEffectsManager.effectsState.value, PsychoacousticAudioProcessor.settings.get())) {
            assertFalse(effective.isEnabled)
            assertEquals("Flat", effective.selectedPreset)
            assertTrue(effective.bands.all { it.levelMb == 0.toShort() })
        }
        assertEquals("Flat", base.copy(isEnabled = true).activePreset)
        assertEquals(EqualizerPresets.FLAT.gainsDb, base.bands.map { it.gainDb })
        assertEquals("Flat", base.availablePresets.first())
        assertTrue(base.availablePresets.contains("Studio Master"))
        assertFalse(base.availablePresets.contains("Default"))
    }

    @Test fun legacyFlatConfigurationsRestoreFlatAndPreserveTheOffChoice() {
        for (name in listOf("Default", "Flat")) {
            val stored = JSONObject(AudioEffectsPreferences.encode(base)).put("enabled", false)
                .put("preset", name).put("bands", JSONArray(List(EQ_BAND_FREQS_HZ.size) { 0 }))
            val restored = AudioEffectsPreferences.decode(stored.toString(), base)
            assertFalse(restored.isEnabled)
            assertEquals("Flat", restored.activePreset)
            assertEquals("Flat", restored.selectedPreset)
            assertEquals(EqualizerPresets.FLAT.gainsDb, restored.bands.map { it.gainDb })
        }
    }

    @Test fun previouslySavedStudioMasterAndCustomFlatKeepTheirCurves() {
        val studio = AudioEffectsManager.presetState(base.copy(isEnabled = true), "Studio Master")
        assertEquals(studio, AudioEffectsPreferences.decode(AudioEffectsPreferences.encode(studio), base))

        val oldFlat = EqPreset("Flat", List(EQ_BAND_FREQS_HZ.size) { 2f })
        val saved = studio.copy(selectedPreset = oldFlat.name, userPresets = listOf(oldFlat),
            bands = studio.bands.map { it.copy(levelMb = 200) })
        val restored = AudioEffectsPreferences.decode(AudioEffectsPreferences.encode(saved), base)
        assertEquals("Flat (Custom)", restored.selectedPreset)
        assertEquals(saved.bands, restored.bands)
        assertEquals(oldFlat.gainsDb, restored.userPresets.single().gainsDb)
        assertEquals(EqualizerPresets.FLAT.gainsDb, AudioEffectsManager.presetState(restored, "Flat").bands.map { it.gainDb })
    }

    @Test fun olderFactoryPresetsUpgradeButCustomCurvesAndPowerChoicesArePreserved() {
        val legacyRaw = JSONObject().apply {
            put("enabled", false)
            put("clarity", true)
            put("bass", 0)
            put("virtualizer", 0)
            put("loudness", 0)
            put("preset", "Bass Booster")
            put("bands", JSONArray(listOf(1000, 500, 0, -200, 400)))
        }.toString()

        val upgraded = AudioEffectsPreferences.decode(legacyRaw, base)
        assertFalse(upgraded.isEnabled)
        assertTrue(upgraded.crystalClarityEnabled)
        assertEquals(EqualizerPresets.DEEP_BASS_CLEAN.name, upgraded.selectedPreset)
        assertEquals(EQ_BAND_FREQS_HZ.size, upgraded.bands.size)
        assertEquals(
            EqualizerPresets.DEEP_BASS_CLEAN.gainsDb.map { EqualizerPresets.gainDbToMb(it) },
            upgraded.bands.map { it.levelMb }
        )

        val legacyCustom = JSONObject(legacyRaw).put("preset", "Custom").toString()
        val migratedCustom = AudioEffectsPreferences.decode(legacyCustom, base)
        assertEquals("Custom", migratedCustom.selectedPreset)
        assertEquals(EQ_BAND_FREQS_HZ.size, migratedCustom.bands.size)
        assertEquals(800.toShort(), migratedCustom.bands.first().levelMb)
        assertEquals(400.toShort(), migratedCustom.bands.last().levelMb)

        assertEquals(upgraded, AudioEffectsPreferences.decode(AudioEffectsPreferences.encode(upgraded), base))
    }

    @Test fun portableConfigurationRoundTripsWithoutRestoringTheOldAudioSession() {
        val customPreset = EqPreset("Studio Warm", List(EQ_BAND_FREQS_HZ.size) { idx -> if (idx < 4) 3.5f else -0.5f })
        val selected = base.copy(
            isEnabled = true,
            crystalClarityEnabled = true,
            bassBoostStrength = 600,
            virtualizerStrength = 300,
            loudnessGainMb = 150,
            selectedPreset = customPreset.name,
            audioSessionId = 123,
            bands = base.bands.mapIndexed { idx, band -> band.copy(levelMb = EqualizerPresets.gainDbToMb(customPreset.gainsDb[idx])) },
            userPresets = listOf(customPreset)
        )
        val raw = AudioEffectsPreferences.encode(selected)
        assertFalse(raw.contains("audioSession"))
        assertEquals(selected.copy(audioSessionId = 456), AudioEffectsPreferences.decode(raw, base.copy(audioSessionId = 456)))
    }

    @Test fun invalidEqualizerValuesAreRejectedBeforeRestoreCanPublishThem() {
        for ((key, bad) in listOf("bass" to 1001, "virtualizer" to -1, "loudness" to 1000, "enabled" to "true", "preset" to "Unknown")) {
            val raw = JSONObject(AudioEffectsPreferences.encode(base)).put(key, bad)
            try { AudioEffectsPreferences.decode(raw.toString(), base); fail("Accepted invalid $key") }
            catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun importedConfigurationIsDurableInTheSettingsStore() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val selected = base.copy(isEnabled = true, selectedPreset = "Custom", bassBoostStrength = 500)
        withContext(Dispatchers.IO) { AudioEffectsPreferences.write(context, selected) }
        val raw = context.getSharedPreferences(AudioEffectsPreferences.STORE, 0).getString(AudioEffectsPreferences.KEY, null)!!
        assertEquals(selected, AudioEffectsPreferences.decode(raw, base))
    }
}
