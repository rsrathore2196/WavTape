package com.example.playback

import android.util.Log
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

@Immutable
data class BandState(
    val index: Short,
    val centerFreqHz: Int,
    val levelMb: Short,
    val minLevelMb: Short = EQ_MIN_GAIN_MB,
    val maxLevelMb: Short = EQ_MAX_GAIN_MB
) {
    val gainDb: Float
        get() = levelMb.toFloat() / 100f

    val shortFrequencyLabel: String
        get() = eqBandLabel(centerFreqHz)

    val bandCategory: String
        get() = eqBandCategory(centerFreqHz)

    val displayFrequency: String
        get() = when {
            centerFreqHz >= 1000 && centerFreqHz % 1000 == 0 -> "${centerFreqHz / 1000}kHz"
            centerFreqHz >= 1000 -> "${centerFreqHz / 1000}.${(centerFreqHz % 1000) / 100}kHz"
            else -> "${centerFreqHz}Hz"
        }

    val displayLevelDb: String
        get() {
            val db = gainDb
            return if (db > 0f) "+${String.format(Locale.ROOT, "%.1f", db)} dB"
            else "${String.format(Locale.ROOT, "%.1f", db)} dB"
        }
}

@Immutable
data class AudioEffectsState(
    val isEnabled: Boolean = true,
    val crystalClarityEnabled: Boolean = false,
    val bassBoostStrength: Int = 0, // 0..1000
    val virtualizerStrength: Int = 0, // 0..1000
    val loudnessGainMb: Int = 0, // 0..800 mB
    val bands: List<BandState> = defaultEqBands(),
    val selectedPreset: String = EqualizerPresets.STUDIO_MASTER.name,
    val availablePresets: List<String> = EqualizerPresets.ALL.map { it.name },
    val userPresets: List<EqPreset> = emptyList(),
    val audioSessionId: Int = 0,
    val smartAdjustActive: Boolean = false,
    internal val smartSpatialOverride: Boolean = false,
    internal val adaptiveRender: AdaptiveRender? = null
) {
    val activePreset: String get() = if (isEnabled) selectedPreset else EqualizerPresets.FLAT_NAME

    fun isUserPreset(name: String): Boolean =
        userPresets.any { it.name.equals(name, ignoreCase = true) }
}

@ConsistentCopyVisibility
data class AdaptiveRender internal constructor(internal val input: AdaptiveInput, internal val manual: AudioEffectsState,
    internal val original: Boolean)

internal fun defaultEqBands(): List<BandState> = EQ_BAND_FREQS_HZ.mapIndexed { index, freq ->
    BandState(
        index = index.toShort(),
        centerFreqHz = freq,
        levelMb = EqualizerPresets.gainDbToMb(EqualizerPresets.STUDIO_MASTER.gainsDb[index]),
        minLevelMb = EQ_MIN_GAIN_MB,
        maxLevelMb = EQ_MAX_GAIN_MB
    )
}

object AudioEffectsManager {
    private const val TAG = "AudioEffectsManager"

    // UI mutations only hold this lock for small immutable-state updates. DSP
    // snapshots are published by the worker without blocking the UI thread.
    private val stateLock = Any()
    private val preferencesLock = Any()
    @Volatile private var preferences: android.content.SharedPreferences? = null
    @Volatile private var preferencesInitialized = false
    private var pendingSettings = false
    private var revision = 0L
    private var manual = AudioEffectsState()
    private var smartEnabled = false
    private var smartProfile: SmartEqProfile? = null
    private var smartInput: AdaptiveInput? = null
    private var smartOriginal = false
    private data class Request(val revision: Long, val state: AudioEffectsState, val save: AudioEffectsState?)
    private val commands = Channel<Unit>(Channel.CONFLATED)
    private val effectsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope ->
        scope.launch {
            for (ignored in commands) {
                val request = synchronized(stateLock) { Request(revision, _effectsState.value, manual.takeIf { pendingSettings }) }
                try {
                    if (reconcile(request) && request.save != null) preferences?.let { store ->
                        val encoded = com.example.data.local.AudioEffectsPreferences.encode(request.save)
                        synchronized(stateLock) {
                            if (revision == request.revision) {
                                store.edit().putString(com.example.data.local.AudioEffectsPreferences.KEY, encoded).apply()
                                pendingSettings = false
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Audio effect command failed", e)
                }
            }
        }
    }

    private fun publishDesired() {
        revision++
        val fallback = if (manual.isEnabled) manual else manual.copy(
            selectedPreset = EqualizerPresets.FLAT.name,
            bands = manual.bands.mapIndexed { index, band ->
                band.copy(levelMb = EqualizerPresets.gainDbToMb(EqualizerPresets.FLAT.gainsDb.getOrElse(index) { 0f }))
            },
            crystalClarityEnabled = false,
            bassBoostStrength = 0,
            virtualizerStrength = 0,
            loudnessGainMb = 0
        )
        val adaptive = smartInput?.takeIf { smartProfile != null }?.let { AdaptiveRender(it, fallback, smartOriginal) }
        val effective = smartProfile?.applyTo(manual) ?: fallback
        _effectsState.value = effective.copy(smartAdjustActive = smartEnabled, adaptiveRender = adaptive,
            smartSpatialOverride = adaptive?.original ?: effective.smartSpatialOverride)
        commands.trySend(Unit)
    }

    internal fun manualConfiguration() = synchronized(stateLock) { manual }

    internal fun setSmartAdjustment(enabled: Boolean, profile: SmartEqProfile?, input: AdaptiveInput? = null,
        original: Boolean = false) = synchronized(stateLock) {
        val next = profile.takeIf { enabled }
        val target = input.takeIf { next != null }
        if (smartEnabled == enabled && smartProfile == next && smartInput == target && smartOriginal == original) return@synchronized
        smartEnabled = enabled
        smartProfile = next
        smartInput = target
        smartOriginal = original
        publishDesired()
    }

    private fun updateDesired(persistSettings: Boolean = true, allowWhileSmart: Boolean = false,
        transform: (AudioEffectsState) -> AudioEffectsState) {
        synchronized(stateLock) {
            if (smartEnabled && !allowWhileSmart) return
            val previous = manual
            val next = transform(previous)
            if (next == previous && (!persistSettings || !pendingSettings)) {
                if (persistSettings && next == previous) {
                    pendingSettings = true
                    commands.trySend(Unit)
                }
                return
            }
            pendingSettings = pendingSettings || persistSettings
            manual = next
            publishDesired()
        }
    }

    fun attachAudioSession(sessionId: Int) {
        if (sessionId > 0) updateDesired(persistSettings = false, allowWhileSmart = true) { it.copy(audioSessionId = sessionId) }
    }

    fun detachAudioSession() {
        updateDesired(persistSettings = false, allowWhileSmart = true) { it.copy(audioSessionId = 0) }
    }

    /** Joins the existing IO settings load, without another worker or a main-thread read. */
    internal fun initializePreferences(context: android.content.Context) {
        if (preferencesInitialized) return
        synchronized(preferencesLock) {
            if (preferencesInitialized) return
            val started = manualConfiguration()
            val store = com.example.data.local.ReactiveSettingsRepository.preferences(
                context,
                com.example.data.local.AudioEffectsPreferences.STORE
            )
            val raw = store.getString(com.example.data.local.AudioEffectsPreferences.KEY, null)
            val restored = raw?.let {
                runCatching {
                    com.example.data.local.AudioEffectsPreferences.decode(it, started)
                }.getOrNull()
            }
            synchronized(stateLock) {
                if (restored != null && manual === started && !pendingSettings) restoreConfiguration(restored)
            }
            preferences = store
            preferencesInitialized = true
            commands.trySend(Unit)
        }
    }

    internal fun restoreConfiguration(configuration: AudioEffectsState) {
        updateDesired(persistSettings = false, allowWhileSmart = true) {
            configuration.copy(audioSessionId = it.audioSessionId, smartAdjustActive = false, smartSpatialOverride = false,
                adaptiveRender = null)
        }
    }

    fun setEnabled(enabled: Boolean) {
        updateDesired { it.copy(isEnabled = enabled) }
    }

    /** Real-time preview while dragging a fader without hammering disk persistence. */
    fun previewBandGainDb(bandIndex: Int, gainDb: Float) {
        setBandLevelInternal(bandIndex.toShort(), EqualizerPresets.gainDbToMb(gainDb), persist = false)
    }

    /** Commits a band adjustment in dB and persists to preferences. */
    fun setBandGainDb(bandIndex: Int, gainDb: Float) {
        setBandLevelInternal(bandIndex.toShort(), EqualizerPresets.gainDbToMb(gainDb), persist = true)
    }

    fun setBandLevel(bandIndex: Short, levelMb: Short) {
        setBandLevelInternal(bandIndex, levelMb, persist = true)
    }

    private fun setBandLevelInternal(bandIndex: Short, levelMb: Short, persist: Boolean) {
        updateDesired(persistSettings = persist) { state ->
            val band = state.bands.firstOrNull { it.index == bandIndex } ?: return@updateDesired state
            val level = levelMb.coerceIn(band.minLevelMb, band.maxLevelMb)
            val updatedBands = if (band.levelMb == level) state.bands else {
                state.bands.map { if (it.index == bandIndex) it.copy(levelMb = level) else it }
            }
            val activeUserPreset = state.userPresets.firstOrNull {
                it.name.equals(state.selectedPreset, ignoreCase = true)
            }
            if (activeUserPreset != null) {
                val updatedGains = updatedBands.map { it.gainDb }
                val updatedUserPresets = state.userPresets.map { preset ->
                    if (preset.name.equals(activeUserPreset.name, ignoreCase = true)) {
                        preset.copy(gainsDb = updatedGains)
                    } else preset
                }
                state.copy(bands = updatedBands, userPresets = updatedUserPresets)
            } else {
                if (band.levelMb == level && state.selectedPreset == EqualizerPresets.CUSTOM_NAME) state
                else state.copy(bands = updatedBands, selectedPreset = EqualizerPresets.CUSTOM_NAME)
            }
        }
    }

    fun setBassBoost(strength: Int) {
        updateDesired { state ->
            val value = strength.coerceIn(0, 1000)
            if (value == state.bassBoostStrength) state else state.copy(
                bassBoostStrength = value,
                selectedPreset = if (state.isUserPreset(state.selectedPreset)) state.selectedPreset else EqualizerPresets.CUSTOM_NAME
            )
        }
    }

    fun setVirtualizer(strength: Int) {
        updateDesired { state ->
            val value = strength.coerceIn(0, 1000)
            if (value == state.virtualizerStrength) state else state.copy(
                virtualizerStrength = value,
                selectedPreset = if (state.isUserPreset(state.selectedPreset)) state.selectedPreset else EqualizerPresets.CUSTOM_NAME
            )
        }
    }

    fun setLoudnessGain(gainMb: Int) {
        updateDesired { state ->
            val value = gainMb.coerceIn(0, 800)
            if (value == state.loudnessGainMb) state else state.copy(
                loudnessGainMb = value,
                selectedPreset = if (state.isUserPreset(state.selectedPreset)) state.selectedPreset else EqualizerPresets.CUSTOM_NAME
            )
        }
    }

    fun applyPreset(presetName: String) {
        updateDesired { presetState(it, presetName) }
    }

    fun saveUserPreset(name: String): Boolean {
        var saved = false
        updateDesired { state ->
            val clean = cleanEqPresetName(name)
            if (state.userPresets.size >= MAX_USER_EQ_PRESETS ||
                eqPresetNameProblem(clean, state.userPresets) != null
            ) {
                return@updateDesired state
            }
            val gains = state.bands.map { it.gainDb.coerceIn(-EQ_MAX_GAIN_DB, EQ_MAX_GAIN_DB) }
            saved = true
            state.copy(
                userPresets = state.userPresets + EqPreset(clean, gains),
                selectedPreset = clean
            )
        }
        return saved
    }

    fun renameUserPreset(oldName: String, newName: String): Boolean {
        var renamed = false
        updateDesired { state ->
            val clean = cleanEqPresetName(newName)
            if (state.userPresets.none { it.name.equals(oldName, ignoreCase = true) } ||
                eqPresetNameProblem(clean, state.userPresets, renaming = oldName) != null
            ) {
                return@updateDesired state
            }
            renamed = true
            val updatedList = state.userPresets.map { preset ->
                if (preset.name.equals(oldName, ignoreCase = true)) preset.copy(name = clean) else preset
            }
            val nextSelected = if (state.selectedPreset.equals(oldName, ignoreCase = true)) clean else state.selectedPreset
            state.copy(userPresets = updatedList, selectedPreset = nextSelected)
        }
        return renamed
    }

    /** Deleting the active user preset keeps its curve playing as Custom. */
    fun deleteUserPreset(name: String) {
        updateDesired { state ->
            val remaining = state.userPresets.filterNot { it.name.equals(name, ignoreCase = true) }
            if (remaining.size == state.userPresets.size) return@updateDesired state
            val nextSelected = if (state.selectedPreset.equals(name, ignoreCase = true)) {
                EqualizerPresets.CUSTOM_NAME
            } else state.selectedPreset
            state.copy(userPresets = remaining, selectedPreset = nextSelected)
        }
    }

    fun setCrystalClarityEnabled(enabled: Boolean) {
        updateDesired(allowWhileSmart = true) {
            if (it.crystalClarityEnabled == enabled && (!enabled || it.isEnabled)) it
            else it.copy(crystalClarityEnabled = enabled, isEnabled = it.isEnabled || enabled)
        }
    }

    fun resetAll(enabled: Boolean? = null) {
        updateDesired { state ->
            presetState(state, EqualizerPresets.STUDIO_MASTER.name).copy(
                isEnabled = enabled ?: state.isEnabled,
                crystalClarityEnabled = if (enabled == false) false else state.crystalClarityEnabled
            )
        }
    }

    private val _effectsState = MutableStateFlow(AudioEffectsState())
    val effectsState: StateFlow<AudioEffectsState> = _effectsState.asStateFlow()

    // The render thread reads one complete immutable snapshot at buffer boundaries.
    // Coalescing keeps rapid fader changes cheap; obsolete worker states never win.
    private fun reconcile(request: Request): Boolean {
        synchronized(stateLock) {
            if (revision != request.revision) return false
            PsychoacousticAudioProcessor.settings.set(request.state)
            return true
        }
    }

    internal fun presetState(state: AudioEffectsState, presetName: String): AudioEffectsState {
        val userMatch = state.userPresets.firstOrNull { it.name.equals(presetName.trim(), ignoreCase = true) }
        val resolvedPreset = userMatch ?: EqualizerPresets.byNameOrLegacy(presetName) ?: EqualizerPresets.STUDIO_MASTER
        val updatedBands = state.bands.mapIndexed { index, band ->
            val targetDb = if (state.bands.size == EQ_BAND_FREQS_HZ.size &&
                band.centerFreqHz == EQ_BAND_FREQS_HZ[index]
            ) {
                resolvedPreset.gainsDb.getOrElse(index) { 0f }
            } else {
                EqualizerPresets.interpolateGainDb(band.centerFreqHz, EQ_BAND_FREQS_HZ, resolvedPreset.gainsDb)
            }
            val levelMb = EqualizerPresets.gainDbToMb(targetDb).coerceIn(band.minLevelMb, band.maxLevelMb)
            band.copy(levelMb = levelMb)
        }

        return state.copy(
            bands = updatedBands,
            bassBoostStrength = 0,
            virtualizerStrength = 0,
            loudnessGainMb = 0,
            selectedPreset = resolvedPreset.name,
            crystalClarityEnabled = if (presetName.trim().equals("Crystal Clarity", ignoreCase = true)) {
                true
            } else {
                state.crystalClarityEnabled
            }
        )
    }
}
