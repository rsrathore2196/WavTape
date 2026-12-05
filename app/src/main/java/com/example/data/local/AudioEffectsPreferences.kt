package com.example.data.local

import android.content.Context
import com.example.playback.AudioEffectsManager
import com.example.playback.AudioEffectsState
import com.example.playback.EQ_BAND_FREQS_HZ
import com.example.playback.EQ_MAX_GAIN_DB
import com.example.playback.EqPreset
import com.example.playback.EqualizerPresets
import com.example.playback.MAX_USER_EQ_PRESETS
import com.example.playback.cleanEqPresetName
import com.example.playback.eqPresetNameProblem
import com.example.playback.nextEqPresetName
import org.json.JSONArray
import org.json.JSONObject

/** Only portable equalizer choices; audio sessions and device capabilities are never restored. */
internal object AudioEffectsPreferences {
    const val STORE = "xtreme_audio_effects_prefs"
    const val KEY = "configuration"
    private const val PRESET_VERSION = 3
    private val LEGACY_5_BAND_FREQS = intArrayOf(60, 230, 910, 3600, 14000)

    fun encode(state: AudioEffectsState): String = JSONObject().apply {
        put("enabled", state.isEnabled)
        put("clarity", state.crystalClarityEnabled)
        put("bass", state.bassBoostStrength)
        put("virtualizer", state.virtualizerStrength)
        put("loudness", state.loudnessGainMb)
        put("preset", state.selectedPreset)
        put("presetVersion", PRESET_VERSION)
        put("bands", JSONArray(state.bands.map { it.levelMb.toInt() }))
        if (state.userPresets.isNotEmpty()) {
            put(
                "userPresets",
                JSONArray().apply {
                    state.userPresets.take(MAX_USER_EQ_PRESETS).forEach { preset ->
                        put(
                            JSONObject().apply {
                                put("name", cleanEqPresetName(preset.name))
                                put(
                                    "gainsDb",
                                    JSONArray(
                                        preset.gainsDb.take(EQ_BAND_FREQS_HZ.size).map { g ->
                                            (if (g.isFinite()) g.coerceIn(-EQ_MAX_GAIN_DB, EQ_MAX_GAIN_DB) else 0f).toDouble()
                                        }
                                    )
                                )
                            }
                        )
                    }
                }
            )
        }
    }.toString()

    fun decode(raw: String, base: AudioEffectsState): AudioEffectsState {
        val json = JSONObject(raw)
        fun number(key: String, range: IntRange): Int {
            val value = json.get(key)
            require(value is Int && value in range) { "Invalid equalizer setting: $key" }
            return value
        }
        fun flag(key: String): Boolean {
            val value = json.get(key)
            require(value is Boolean) { "Invalid equalizer setting: $key" }
            return value
        }

        val savedPresets = decodeUserPresets(json.optJSONArray("userPresets"))
        // Older builds allowed a custom preset called Flat. Preserve its curve and selection.
        val oldFlat = savedPresets.firstOrNull { it.name.equals(EqualizerPresets.FLAT_NAME, ignoreCase = true) }
        val renamedFlat = oldFlat?.let {
            val name = "Flat (Custom)".takeIf { eqPresetNameProblem(it, savedPresets) == null }
                ?: nextEqPresetName(savedPresets)
            it.copy(name = name)
        }
        val userPresets = if (renamedFlat == null) savedPresets
            else savedPresets.map { if (it == oldFlat) renamedFlat else it }
        val preset = json.get("preset")
        require(preset is String) { "Invalid equalizer preset" }
        val knownBuiltIn = EqualizerPresets.byNameOrLegacy(preset)
        val knownUser = userPresets.firstOrNull { it.name.equals(preset, ignoreCase = true) }
            ?: renamedFlat?.takeIf { preset.equals(oldFlat?.name, ignoreCase = true) }
        require(preset == EqualizerPresets.CUSTOM_NAME || knownBuiltIn != null || knownUser != null) {
            "Invalid equalizer preset"
        }

        val version = json.optInt("presetVersion", 0)
        val bandsJson = json.getJSONArray("bands")
        val isLegacy5Band = version < PRESET_VERSION &&
            bandsJson.length() == LEGACY_5_BAND_FREQS.size &&
            base.bands.size == EQ_BAND_FREQS_HZ.size

        require(bandsJson.length() == base.bands.size || isLegacy5Band) { "Invalid equalizer bands" }

        val restoredBands = if (isLegacy5Band) {
            val legacyGainsDb = List(LEGACY_5_BAND_FREQS.size) { index ->
                val value = bandsJson.get(index)
                require(value is Int && value in -1500..1500) { "Invalid equalizer band" }
                (value / 100f).coerceIn(-EQ_MAX_GAIN_DB, EQ_MAX_GAIN_DB)
            }
            base.bands.map { band ->
                val interpolated = EqualizerPresets.interpolateGainDb(
                    band.centerFreqHz,
                    LEGACY_5_BAND_FREQS,
                    legacyGainsDb
                )
                band.copy(levelMb = EqualizerPresets.gainDbToMb(interpolated).coerceIn(band.minLevelMb, band.maxLevelMb))
            }
        } else {
            val legacyRange = if (version < PRESET_VERSION) -1500..1500 else null
            base.bands.mapIndexed { index, band ->
                val value = bandsJson.get(index)
                val validRange = legacyRange ?: (band.minLevelMb..band.maxLevelMb)
                require(value is Int && value in validRange) { "Invalid equalizer band" }
                band.copy(levelMb = value.coerceIn(band.minLevelMb.toInt(), band.maxLevelMb.toInt()).toShort())
            }
        }

        val resolvedName = when {
            preset == EqualizerPresets.CUSTOM_NAME -> EqualizerPresets.CUSTOM_NAME
            knownUser != null -> knownUser.name
            knownBuiltIn != null -> knownBuiltIn.name
            else -> EqualizerPresets.FLAT_NAME
        }

        val restored = base.copy(
            isEnabled = flag("enabled"),
            crystalClarityEnabled = flag("clarity"),
            bassBoostStrength = number("bass", 0..1000),
            virtualizerStrength = number("virtualizer", 0..1000),
            loudnessGainMb = number("loudness", 0..800),
            selectedPreset = resolvedName,
            bands = restoredBands,
            userPresets = userPresets
        )

        val legacyDefault = preset.trim().equals("Default", ignoreCase = true) ||
            preset.trim().equals("Flat", ignoreCase = true)
        if (legacyDefault && knownUser == null) {
            return restored.copy(bands = AudioEffectsManager.presetState(restored, resolvedName).bands)
        }
        // Upgrade older factory presets to the 15-band curves while preserving custom curves and user presets.
        return if (preset != EqualizerPresets.CUSTOM_NAME && knownUser == null && version < PRESET_VERSION) {
            AudioEffectsManager.presetState(restored, resolvedName)
                .copy(crystalClarityEnabled = restored.crystalClarityEnabled)
        } else restored
    }

    private fun decodeUserPresets(array: JSONArray?): List<EqPreset> {
        if (array == null) return emptyList()
        val seen = HashSet<String>()
        val result = ArrayList<EqPreset>(array.length().coerceAtMost(MAX_USER_EQ_PRESETS))
        for (i in 0 until array.length()) {
            if (result.size >= MAX_USER_EQ_PRESETS) break
            val item = array.optJSONObject(i) ?: continue
            val name = cleanEqPresetName(item.optString("name", ""))
            if (name.isEmpty() || !seen.add(name.lowercase())) continue
            val gainsArr = item.optJSONArray("gainsDb") ?: continue
            if (gainsArr.length() != EQ_BAND_FREQS_HZ.size) continue
            val gains = List(EQ_BAND_FREQS_HZ.size) { idx ->
                val v = gainsArr.optDouble(idx, 0.0).toFloat()
                if (v.isFinite()) v.coerceIn(-EQ_MAX_GAIN_DB, EQ_MAX_GAIN_DB) else 0f
            }
            result.add(EqPreset(name, gains))
        }
        return result
    }

    fun write(context: Context, state: AudioEffectsState) {
        check(ReactiveSettingsRepository.preferences(context, STORE).edit().putString(KEY, encode(state)).commit()) {
            "Could not save equalizer settings"
        }
    }
}
