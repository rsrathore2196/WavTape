package com.example.data.local

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.example.ui.theme.PresetAccentGradient
import com.example.ui.theme.TonalThemeColors
import com.example.ui.theme.WavTapeOcean
import com.example.ui.theme.WavTapeTeal
import com.example.ui.theme.colorutilities.hct.Hct
import com.example.ui.theme.colorutilities.palettes.TonalPalette
import java.util.Locale

/**
 * The selectable Material 3 themes. A theme has one identity and two tonal schemes;
 * changing the appearance mode never selects a different named preset.
 *
 * Exact gradient stops are shared between modes and preserved for saved presets.
 * Display stops soften chroma at the same hue and tone.
 */
object MaterialThemePresets {
    const val DEFAULT_ID = "material_lagoon_mist"
    internal const val TIDEGLASS_ID = "material_tideglass"
    const val AMOLED_ID = "material_night_ink"
    internal const val GRADIENT_PALETTE_VERSION = 9

    private data class Recipe(
        val id: String,
        val name: String,
        val subtitle: String,
        val accentName: String,
        val primaryHue: Double,
        val primaryChroma: Double,
        val secondaryHue: Double,
        val secondaryChroma: Double,
        val tertiaryHue: Double,
        val tertiaryChroma: Double,
        val amoled: Boolean = false,
        val tideglass: Boolean = false,
        val gradient: PresetAccentGradient? = null
    )

    private data class Resolved(val preset: AppThemePreset, val roles: TonalThemeColors)

    private class PairedTheme(val recipe: Recipe) {
        // TonalPalette itself is mutable. Keep it local to generation and publish only
        // immutable colours; lazy's synchronized publication also handles startup races.
        val light: Resolved by lazy { resolve(recipe, dark = false) }
        val dark: Resolved by lazy { resolve(recipe, dark = true) }
        val displayGradient: PresetAccentGradient? by lazy {
            recipe.gradient?.let { gradient ->
                if (recipe.amoled) gradient
                else PresetAccentGradient(gradient.start.softened(), gradient.end.softened())
            }
        }

        fun resolve(dark: Boolean): Resolved = if (dark) this.dark else light
    }

    private fun Color.softened(): Color {
        val hct = Hct.fromInt(toArgb())
        return Color(Hct.from(hct.hue, hct.chroma * .72, hct.tone).toInt())
    }

    // Recognize built-in snapshots from either prior palette while preserving edits.
    private val retiredTideglass = listOf(
        PairedTheme(Recipe(
            TIDEGLASS_ID, "Tideglass", "Ribbon blue, aqua and periwinkle", "Ribbon Blue",
            Hct.fromInt(0xFF0875F9.toInt()).hue, 42.0,
            Hct.fromInt(0xFF00D9E7.toInt()).hue, 32.0,
            285.0, 28.0
        )),
        PairedTheme(Recipe(
            TIDEGLASS_ID, "Tideglass", "Ocean blue and teal glass", "Ocean Teal",
            Hct.fromInt(WavTapeTeal.toArgb()).hue, 41.0,
            Hct.fromInt(WavTapeOcean.toArgb()).hue, 41.0,
            221.0, 29.0, tideglass = true
        ))
    )

    private val previousThemes = listOf(
        PairedTheme(Recipe(
            TIDEGLASS_ID, "Tideglass", "Ocean blue with a soft teal accent", "Ocean Blue",
            Hct.fromInt(WavTapeOcean.toArgb()).hue, 42.0,
            Hct.fromInt(WavTapeTeal.toArgb()).hue, 29.0,
            240.0, 27.0, tideglass = true
        )),
        PairedTheme(Recipe(
            AMOLED_ID, "Night Ink", "Pure black with clean neutral accents", "Neutral",
            0.0, 0.0, 0.0, 0.0, 0.0, 0.0, amoled = true
        )),
        PairedTheme(Recipe(
            "material_mosslight", "Mosslight", "Soft fern, mint and warm linen", "Fern",
            155.0, 34.0, 175.0, 22.0, 80.0, 26.0
        )),
        PairedTheme(Recipe(
            "material_saffron_haze", "Saffron Haze", "Honey, clay and toasted gold", "Saffron",
            80.0, 38.0, 55.0, 24.0, 105.0, 28.0
        )),
        PairedTheme(Recipe(
            "material_petal_drift", "Petal Drift", "Blush, mauve and rosewood", "Petal",
            8.0, 34.0, 340.0, 22.0, 35.0, 26.0
        )),
        PairedTheme(Recipe(
            "material_lilac_loom", "Lilac Loom", "Lilac, iris and soft blue", "Lilac",
            305.0, 36.0, 280.0, 24.0, 245.0, 26.0
        )),
        PairedTheme(Recipe(
            "material_apricot_veil", "Apricot Veil", "Apricot, peach and muted coral", "Apricot",
            42.0, 36.0, 65.0, 24.0, 15.0, 28.0
        )),
        PairedTheme(Recipe(
            "material_lagoon_mist", "Lagoon Mist", "Sea teal, eucalyptus and mist blue", "Lagoon",
            195.0, 34.0, 165.0, 22.0, 230.0, 28.0
        )),
        PairedTheme(Recipe(
            "material_olive_muse", "Olive Muse", "Olive, oat and fresh sage", "Olive",
            118.0, 34.0, 95.0, 22.0, 145.0, 26.0
        )),
        PairedTheme(Recipe(
            "material_mulberry_silk", "Mulberry Silk", "Mulberry, orchid and dusky rose", "Mulberry",
            342.0, 36.0, 315.0, 24.0, 12.0, 26.0
        ))
    )
    private val previousById = previousThemes.associateBy { it.recipe.id }

    internal fun previousTideglass(dark: Boolean): List<AppThemePreset> =
        retiredTideglass.map { it.resolve(dark).preset } + previousById.getValue(TIDEGLASS_ID).resolve(dark).preset

    internal fun previousPreset(id: String, name: String, dark: Boolean): AppThemePreset? =
        (previousById[id] ?: previousThemes.find { it.recipe.name.equals(name, ignoreCase = true) })
            ?.resolve(dark)?.preset

    internal fun matchesPrevious(state: CustomThemeState): Boolean =
        previousById[state.presetId]?.resolve(state.isPresetDark)?.preset?.toCustomThemeState() == state ||
            (state.presetId == TIDEGLASS_ID && retiredTideglass.any {
                it.resolve(state.isPresetDark).preset.toCustomThemeState() == state
            })

    private fun paired(id: String, name: String, subtitle: String, start: Color, end: Color): PairedTheme {
        val first = Hct.fromInt(start.toArgb())
        val last = Hct.fromInt(end.toArgb())
        val amoled = id == AMOLED_ID
        val hueDistance = (last.hue - first.hue + 540.0) % 360.0 - 180.0
        val tertiaryHue = (first.hue + hueDistance / 2.0 + 360.0) % 360.0
        return PairedTheme(Recipe(
            id, name, subtitle, name, first.hue, if (amoled) 0.0 else first.chroma.coerceAtMost(48.0),
            last.hue, if (amoled) 0.0 else last.chroma.coerceAtMost(38.0),
            tertiaryHue, if (amoled) 0.0 else last.chroma.coerceAtMost(22.0),
            amoled = amoled, gradient = PresetAccentGradient(start, end)
        ))
    }

    // Keep the published IDs so saved selections and backups resolve to the corresponding preset.
    private val themes = listOf(
        paired(DEFAULT_ID, "Glacier Blue", "Glacier blue and ice cyan", Color(0xFF2563EB), Color(0xFF22D3EE)),
        paired(TIDEGLASS_ID, "Electric Ocean", "Electric blue and ocean teal", Color(0xFF0072FF), Color(0xFF00C9A7)),
        paired(AMOLED_ID, "Obsidian Silver", "Pure black and silver grey", Color.Black, Color(0xFF5C5C5C)),
        paired("material_lilac_loom", "Cosmic Wave", "Royal blue and cosmic violet", Color(0xFF4169E1), Color(0xFF9B51E0)),
        paired("material_mosslight", "Arctic Mint", "Glacial cyan and fresh mint", Color(0xFF00B4DB), Color(0xFF2DD4A0)),
        paired("material_saffron_haze", "Golden Ember", "Ember red and warm gold", Color(0xFFE53935), Color(0xFFFFB347)),
        paired("material_apricot_veil", "Sunset Coral", "Coral pink and sunset peach", Color(0xFFFF416C), Color(0xFFFF9966)),
        paired("material_petal_drift", "Neon Bloom", "Vivid violet and neon pink", Color(0xFF8B5CF6), Color(0xFFEC4899)),
        paired("material_olive_muse", "Tropical Jade", "Deep jade and tropical lime", Color(0xFF00897B), Color(0xFFA8E063)),
        paired("material_mulberry_silk", "Mystic Aurora", "Mystic purple and aurora teal", Color(0xFF7C3AED), Color(0xFF2DD4BF))
    )
    private val byId = themes.associateBy { it.recipe.id }
    private val lightPresets: List<AppThemePreset> by lazy { themes.map { it.light.preset } }
    private val darkPresets: List<AppThemePreset> by lazy { themes.map { it.dark.preset } }

    /** Exactly ten choices, in the same order and with the same IDs in either mode. */
    fun all(dark: Boolean): List<AppThemePreset> = if (dark) darkPresets else lightPresets

    fun findById(id: String, dark: Boolean): AppThemePreset? = byId[id]?.resolve(dark)?.preset

    fun default(dark: Boolean): AppThemePreset = checkNotNull(findById(DEFAULT_ID, dark))

    fun roles(id: String, dark: Boolean): TonalThemeColors? = byId[id]?.resolve(dark)?.roles

    internal fun gradient(id: String): PresetAccentGradient? = byId[id]?.recipe?.gradient

    internal fun displayGradient(id: String): PresetAccentGradient? = byId[id]?.displayGradient

    internal val presetIds: Set<String> get() = byId.keys

    private fun resolve(recipe: Recipe, dark: Boolean): Resolved {
        val primary = TonalPalette.fromHueAndChroma(recipe.primaryHue, recipe.primaryChroma)
        val secondary = TonalPalette.fromHueAndChroma(recipe.secondaryHue, recipe.secondaryChroma)
        val tertiary = TonalPalette.fromHueAndChroma(recipe.tertiaryHue, recipe.tertiaryChroma)
        val surfaceHue = if (recipe.tideglass) 225.0 else recipe.primaryHue
        val neutral = TonalPalette.fromHueAndChroma(surfaceHue, if (recipe.amoled) 0.0 else 6.0)
        val variant = TonalPalette.fromHueAndChroma(surfaceHue, if (recipe.amoled) 0.0 else 8.0)
        fun TonalPalette.at(light: Int, night: Int) = Color(tone(if (dark) night else light))
        val amoled = recipe.amoled && dark
        val roles = TonalThemeColors(
            primary = primary.at(40, if (amoled) 100 else 80),
            onPrimary = primary.at(100, 20),
            primaryContainer = primary.at(90, 30),
            onPrimaryContainer = primary.at(10, 90),
            secondary = secondary.at(40, 80),
            onSecondary = secondary.at(100, 20),
            secondaryContainer = secondary.at(90, 30),
            onSecondaryContainer = secondary.at(10, 90),
            tertiary = tertiary.at(40, 80),
            onTertiary = tertiary.at(100, 20),
            tertiaryContainer = tertiary.at(90, 30),
            onTertiaryContainer = tertiary.at(10, 90),
            background = neutral.at(98, if (amoled) 0 else 6),
            onBackground = neutral.at(10, 90),
            surface = neutral.at(98, if (amoled) 0 else 6),
            onSurface = neutral.at(10, 90),
            surfaceVariant = variant.at(90, if (amoled) 0 else 30),
            onSurfaceVariant = variant.at(30, 80),
            surfaceContainerLowest = neutral.at(100, if (amoled) 0 else 4),
            surfaceContainerLow = neutral.at(96, if (amoled) 0 else 10),
            surfaceContainer = neutral.at(94, if (amoled) 0 else 12),
            surfaceContainerHigh = neutral.at(92, if (amoled) 0 else 17),
            surfaceContainerHighest = neutral.at(90, if (amoled) 0 else 22),
            surfaceDim = neutral.at(87, if (amoled) 0 else 6),
            surfaceBright = neutral.at(98, if (amoled) 0 else 24),
            outline = variant.at(50, 60),
            outlineVariant = variant.at(80, 30)
        )
        return Resolved(
            AppThemePreset(
                id = recipe.id,
                name = recipe.name,
                subtitle = recipe.subtitle,
                isDark = dark,
                accentName = recipe.accentName,
                accentShade = if (recipe.gradient == null) "Material 3" else "Gradient",
                accentColorHex = (recipe.gradient?.start ?: roles.primary).hex(),
                secondaryAccentHex = (recipe.gradient?.end ?: roles.secondary).hex(),
                canvasColorName = "${recipe.name} canvas",
                canvasColorHex = roles.background.hex(),
                cardColorName = "${recipe.name} surface",
                cardColorHex = roles.surfaceContainerHigh.hex(),
                cardBorderHex = roles.outlineVariant.hex(),
                textPrimaryHex = roles.onSurface.hex(),
                textSecondaryHex = roles.onSurfaceVariant.hex(),
                // Remains readable even on the highest surface container in either mode.
                textMutedHex = variant.at(if (recipe.gradient == null) 40 else 36, 80).hex(),
                bgGradientColorsHex = listOf(
                    roles.surfaceContainerLow.hex(), roles.background.hex(), roles.surfaceContainerLowest.hex()
                ),
                cardGradientColorsHex = listOf(roles.surfaceContainerHigh.hex(), roles.surfaceContainer.hex()),
                bottomSheetGradientColorsHex = listOf(roles.surfaceContainerHigh.hex(), roles.surfaceContainerLow.hex()),
                bgGradientName = "${recipe.name} tonal canvas",
                cardGradientName = "${recipe.name} tonal surface",
                bottomSheetGradientName = "${recipe.name} tonal sheet",
                isAmoled = amoled
            ),
            roles
        )
    }

    private fun Color.hex(): String = String.format(Locale.ROOT, "#%06X", toArgb() and 0xFFFFFF)
}
