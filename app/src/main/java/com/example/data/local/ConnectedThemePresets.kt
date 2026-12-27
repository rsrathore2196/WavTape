package com.example.data.local

import com.example.ui.theme.TonalThemeColors

/** One catalog of ten identities; brightness is a variant of the selected identity. */
object ThemePresets {
    const val PALETTE_VERSION = 10
    val allPresets: List<AppThemePreset> by lazy { MaterialThemePresets.all(true) }
    fun default(dark: Boolean): AppThemePreset = MaterialThemePresets.default(dark)
    fun forMode(preset: AppThemePreset, dark: Boolean): AppThemePreset =
        MaterialThemePresets.findById(preset.id, dark) ?: default(dark)
    fun forMode(state: CustomThemeState, dark: Boolean): CustomThemeState =
        if (isBuiltIn(state)) checkNotNull(MaterialThemePresets.findById(state.presetId, dark)).toCustomThemeState()
        else if (state.isPresetDark == dark) state else default(dark).toCustomThemeState()

    fun findById(id: String): AppThemePreset? = MaterialThemePresets.findById(id, true)
    fun findByName(name: String): AppThemePreset? = allPresets.find { it.name.equals(name, true) }

    internal fun isBuiltIn(state: CustomThemeState): Boolean =
        MaterialThemePresets.findById(state.presetId, state.isPresetDark)?.toCustomThemeState() == state

    internal fun tonalPalette(state: CustomThemeState): TonalThemeColors? =
        if (isBuiltIn(state)) MaterialThemePresets.roles(state.presetId, state.isPresetDark) else null

    /** Old palettes are retained only as read-only migration fixtures, never selectable choices. */
    internal fun legacyPreset(id: String, name: String, version: Int = 1, dark: Boolean = true): AppThemePreset? =
        if (version < HistoricalThemePresets.PALETTE_VERSION) HistoricalThemePresets.legacyPreset(id, name, version)
        else MaterialThemePresets.previousPreset(id, name, dark)
            ?: HistoricalThemePresets.findById(id) ?: HistoricalThemePresets.findByName(name)

    internal fun upgradeLegacy(state: CustomThemeState): CustomThemeState {
        if (isBuiltIn(state)) return state
        if (MaterialThemePresets.matchesPrevious(state)) {
            return checkNotNull(MaterialThemePresets.findById(state.presetId, state.isPresetDark)).toCustomThemeState()
        }
        val old = HistoricalThemePresets.upgradeLegacy(state)
        if (!HistoricalThemePresets.isBuiltIn(old)) return state
        return (if (old.isAmoled) checkNotNull(MaterialThemePresets.findById(MaterialThemePresets.AMOLED_ID, old.isPresetDark))
            else default(old.isPresetDark)).toCustomThemeState()
    }

    // Source compatibility for existing internal consumers/fixtures. These aliases resolve
    // to the new identities; none exposes a retired preset or creates another UI choice.
    internal val darkPresets get() = MaterialThemePresets.all(true)
    internal val lightPresets get() = MaterialThemePresets.all(false)
    internal val StudioNight get() = default(true)
    internal val CleanDay get() = default(false)
    internal val CleanFrost get() = CleanDay
    internal val AmoledPureBlack get() = checkNotNull(MaterialThemePresets.findById(MaterialThemePresets.AMOLED_ID, true))
    private fun pairedPreset(id: String, dark: Boolean) = checkNotNull(MaterialThemePresets.findById(id, dark))

    internal val EmeraldNebula get() = pairedPreset("material_mosslight", dark = true)
    internal val CyberpunkNeon get() = pairedPreset("material_lilac_loom", dark = true)
    internal val SunsetHorizon get() = pairedPreset("material_apricot_veil", dark = true)
    internal val OceanicGlass get() = pairedPreset("material_lagoon_mist", dark = true)
    internal val NebulaGlass get() = pairedPreset("material_lilac_loom", dark = true)
    internal val MatrixGlass get() = pairedPreset("material_olive_muse", dark = true)
    internal val SolarGlass get() = pairedPreset("material_saffron_haze", dark = true)
    internal val VelvetNoir get() = pairedPreset("material_mulberry_silk", dark = true)
    internal val MinimalIvory get() = pairedPreset(MaterialThemePresets.AMOLED_ID, dark = false)
    internal val CherryBlossom get() = pairedPreset("material_petal_drift", dark = false)
    internal val ElectricMint get() = pairedPreset("material_mosslight", dark = false)
    internal val SunsetPeach get() = pairedPreset("material_apricot_veil", dark = false)
    internal val GlacierGlass get() = pairedPreset("material_lagoon_mist", dark = false)
    internal val SakuraGlass get() = pairedPreset("material_petal_drift", dark = false)
    internal val PorcelainBlue get() = pairedPreset(MaterialThemePresets.DEFAULT_ID, dark = false)
    internal val LavenderLinen get() = pairedPreset("material_lilac_loom", dark = false)
    internal val SageMist get() = pairedPreset("material_olive_muse", dark = false)
}
