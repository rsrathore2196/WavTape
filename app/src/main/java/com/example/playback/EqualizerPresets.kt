package com.example.playback

import androidx.compose.runtime.Immutable
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Standard ISO 2/3-octave 15-band center frequencies (Hz).
 * Spans sub-bass weight through midrange vocal presence to top-octave air.
 */
val EQ_BAND_FREQS_HZ = intArrayOf(
    25, 40, 63, 100, 160,
    250, 400, 630, 1000, 1600,
    2500, 4000, 6300, 10000, 16000
)

/** Maximum symmetric band boost/cut in dB (±8 dB preserves headroom and clean transients). */
const val EQ_MAX_GAIN_DB = 8f
const val EQ_MAX_GAIN_MB: Short = 800
const val EQ_MIN_GAIN_MB: Short = -800
internal const val EQ_BASS_BOOST_MAX_DB = 4.5f
internal const val EQ_VIRTUALIZER_MAX_WIDTH_INCREASE = 0.30f

const val MAX_USER_EQ_PRESETS = 20
const val MAX_EQ_PRESET_NAME_LENGTH = 30

/** Compact frequency label shown below each band fader ("25", "1K", "1.6K", "16K"). */
fun eqBandLabel(hz: Int): String = when {
    hz >= 1000 && hz % 1000 == 0 -> "${hz / 1000}K"
    hz >= 1000 -> "${hz / 1000}.${(hz % 1000) / 100}K"
    else -> "$hz"
}

/** Acoustic band category tag rendered under each fader frequency label. */
fun eqBandCategory(hz: Int): String = when {
    hz <= 40 -> "SUB"
    hz <= 100 -> "BASS"
    hz <= 250 -> "LOW-MID"
    hz <= 1000 -> "MID"
    hz <= 2500 -> "HIGH-MID"
    hz <= 6300 -> "PRES"
    else -> "AIR"
}

@Immutable
data class EqPreset(
    val name: String,
    /** Gain in dB per band, index-aligned with [EQ_BAND_FREQS_HZ]. */
    val gainsDb: List<Float>
)

/**
 * Curated, listening-tested 15-band acoustic presets in the ±8 dB range.
 * Values are calibrated to maintain transient clarity and clean dynamic headroom.
 */
object EqualizerPresets {
    const val CUSTOM_NAME = "Custom"
    const val FLAT_NAME = "Flat"
    internal val FLAT = EqPreset(FLAT_NAME, List(EQ_BAND_FREQS_HZ.size) { 0f })

    val STUDIO_MASTER = EqPreset(
        "Studio Master",
        listOf(
            2.6f, 2.8f, 2.2f, 0.6f, -1.8f,
            -2.6f, -1.2f, 0.0f, 1.2f, 2.4f,
            3.6f, 4.0f, 4.2f, 4.5f, 4.8f
        )
    )

    val ACOUSTIC = EqPreset(
        "Acoustic",
        listOf(3.0f, 2.5f, 2.0f, 1.5f, 0.5f, 1.0f, 1.5f, 2.0f, 2.0f, 1.5f, 1.0f, 1.0f, 1.0f, 1.5f, 1.5f)
    )

    val VOCAL_CLARITY = EqPreset(
        "Vocal Clarity",
        listOf(-1.5f, -1.0f, -0.5f, 0f, 0.5f, 1.0f, 2.0f, 3.0f, 3.5f, 3.0f, 2.5f, 2.0f, 1.5f, 1.5f, 1.0f)
    )

    val CLASSICAL = EqPreset(
        "Classical",
        listOf(3.0f, 2.5f, 2.0f, 1.5f, 0.5f, 0f, 0f, 0f, 0.5f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f, 3.0f)
    )

    val JAZZ = EqPreset(
        "Jazz",
        listOf(2.5f, 2.0f, 1.5f, 1.0f, 0f, -0.5f, 0f, 0.5f, 1.0f, 1.5f, 2.0f, 2.0f, 2.5f, 2.5f, 2.5f)
    )

    val ROCK = EqPreset(
        "Rock",
        listOf(4.0f, 3.5f, 3.0f, 1.5f, 0f, -1.0f, -1.0f, -0.5f, 0.5f, 1.5f, 2.5f, 3.0f, 3.5f, 4.0f, 4.0f)
    )

    val POP = EqPreset(
        "Pop",
        listOf(-1.0f, -0.5f, 0.0f, 1.0f, 1.5f, 2.0f, 2.0f, 1.5f, 1.0f, 0.5f, 0.5f, 1.0f, 1.5f, 2.0f, 2.5f)
    )

    val TREBLE_AIR = EqPreset(
        "Treble Air",
        listOf(0f, 0f, 0f, -0.5f, -0.5f, -0.5f, 0f, 0.5f, 1.0f, 1.5f, 2.0f, 3.0f, 3.5f, 4.5f, 5.0f)
    )

    val DEEP_BASS_CLEAN = EqPreset(
        "Deep Bass Clean",
        listOf(5.0f, 4.5f, 3.5f, 2.5f, 1.0f, 0f, -0.5f, -0.5f, 0f, 0f, 0f, 0f, 0.5f, 0.5f, 0.5f)
    )

    val ELECTRONIC = EqPreset(
        "Electronic",
        listOf(4.5f, 4.0f, 3.0f, 2.0f, 0.5f, -0.5f, 0f, 1.0f, 2.0f, 2.5f, 2.5f, 2.5f, 3.0f, 3.5f, 4.0f)
    )

    val RNB = EqPreset(
        "R&B",
        listOf(5.0f, 4.5f, 3.5f, 2.0f, 1.0f, -0.5f, -1.0f, -0.5f, 0.5f, 1.5f, 2.0f, 2.5f, 3.0f, 3.0f, 3.0f)
    )

    val ALL: List<EqPreset> = listOf(
        STUDIO_MASTER,
        ACOUSTIC,
        VOCAL_CLARITY,
        CLASSICAL,
        JAZZ,
        ROCK,
        POP,
        TREBLE_AIR,
        DEEP_BASS_CLEAN,
        ELECTRONIC,
        RNB
    )

    fun byName(name: String): EqPreset? = ALL.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

    /** Resolves both current 15-band preset names and earlier 5-band preset names cleanly. */
    fun byNameOrLegacy(name: String): EqPreset? {
        byName(name)?.let { return it }
        return when (name.trim().lowercase()) {
            "default", "flat" -> STUDIO_MASTER
            "crystal clarity" -> STUDIO_MASTER
            "bass booster", "bass boost", "deep sub" -> DEEP_BASS_CLEAN
            "bass reducer" -> VOCAL_CLARITY
            "electronic / edm", "edm", "dance & club", "dance", "club" -> ELECTRONIC
            "rock & metal", "metal" -> ROCK
            "hip-hop & r&b", "hip-hop" -> RNB
            "pop commercial" -> POP
            "vocal & podcast", "vocal enhance", "vocal", "podcast" -> VOCAL_CLARITY
            "acoustic live" -> ACOUSTIC
            "classical concert" -> CLASSICAL
            "jazz lounge" -> JAZZ
            "treble booster", "treble boost" -> TREBLE_AIR
            "treble reducer" -> JAZZ
            "dynamic cinema", "cinema" -> STUDIO_MASTER
            "car audio (cabin dynamics)", "car audio", "car" -> VOCAL_CLARITY
            "gaming & spatial", "gaming" -> TREBLE_AIR
            else -> null
        }
    }

    /** Logarithmically interpolates a curve from arbitrary anchor frequencies to any target frequency. */
    fun interpolateGainDb(freqHz: Int, anchorFreqsHz: IntArray, anchorGainsDb: List<Float>): Float {
        if (anchorFreqsHz.isEmpty() || anchorGainsDb.isEmpty()) return 0f
        if (freqHz <= anchorFreqsHz.first()) return anchorGainsDb.first()
        if (freqHz >= anchorFreqsHz.last()) return anchorGainsDb.last()
        for (i in 0 until anchorFreqsHz.lastIndex) {
            val f1 = anchorFreqsHz[i]
            val f2 = anchorFreqsHz[i + 1]
            if (freqHz in f1..f2) {
                val ratio = ((ln(freqHz.toDouble()) - ln(f1.toDouble())) /
                    (ln(f2.toDouble()) - ln(f1.toDouble()))).toFloat().coerceIn(0f, 1f)
                val g1 = anchorGainsDb.getOrElse(i) { 0f }
                val g2 = anchorGainsDb.getOrElse(i + 1) { g1 }
                return g1 + (g2 - g1) * ratio
            }
        }
        return 0f
    }

    fun gainDbToMb(gainDb: Float): Short =
        (if (gainDb.isFinite()) gainDb.coerceIn(-EQ_MAX_GAIN_DB, EQ_MAX_GAIN_DB) else 0f)
            .let { (it * 100f).roundToInt().coerceIn(EQ_MIN_GAIN_MB.toInt(), EQ_MAX_GAIN_MB.toInt()).toShort() }
}

fun cleanEqPresetName(name: String): String = name.replace(Regex("[\\t\\r\\n]"), " ").trim()

/** Returns a validation error message if [name] cannot be used, or null when valid. */
fun eqPresetNameProblem(
    name: String,
    userPresets: List<EqPreset>,
    renaming: String? = null
): String? {
    val clean = cleanEqPresetName(name)
    return when {
        clean.isEmpty() -> "Enter a name"
        clean.length > MAX_EQ_PRESET_NAME_LENGTH -> "Keep it under $MAX_EQ_PRESET_NAME_LENGTH characters"
        clean.equals(EqualizerPresets.CUSTOM_NAME, ignoreCase = true) ||
            EqualizerPresets.byName(clean) != null -> "That name belongs to a built-in preset"
        userPresets.any {
            it.name.equals(clean, ignoreCase = true) && !it.name.equals(renaming, ignoreCase = true)
        } -> "You already have a preset with that name"
        else -> null
    }
}

/** Suggests the next available "Custom N" name when saving a new user preset. */
fun nextEqPresetName(userPresets: List<EqPreset>): String =
    generateSequence(1) { it + 1 }
        .map { "Custom $it" }
        .first { candidate -> userPresets.none { it.name.equals(candidate, ignoreCase = true) } }
