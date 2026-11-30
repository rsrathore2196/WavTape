package com.example.playback

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class AdaptivePreference(val title: String, val objective: String, val bass: Int, val width: Int,
    val bands: List<Float>) {
    BALANCED("Balanced", "Preserve a natural tonal balance and detail", 0, 0,
        listOf(0f, 0f, 0f, 0f, 0f, -.2f, -.25f, -.15f, 0f, 0f, .12f, .1f, 0f, 0f, 0f)),
    DEEP_BASS("Deep Bass", "Add rounded bass without masking the midrange", 22, 0,
        listOf(.45f, .65f, .55f, .25f, 0f, -.38f, -.45f, -.18f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
    VOCALS("Vocal Clarity", "Reduce masking and favor vocal intelligibility", 0, 0,
        listOf(-.2f, -.25f, -.3f, -.42f, -.6f, -.68f, -.56f, -.14f, .21f, .48f, .6f, .38f, 0f, -.12f, -.15f)),
    WARM("Warm & Smooth", "Soften the upper midrange and treble gently", 8, 0,
        listOf(0f, .12f, .24f, .38f, .34f, .12f, 0f, 0f, 0f, -.12f, -.28f, -.45f, -.62f, -.8f, -.82f)),
    DETAILED("Detailed", "Reveal texture with gentle high-frequency refinement", 0, 0,
        listOf(0f, 0f, -.1f, -.22f, -.36f, -.47f, -.39f, -.2f, 0f, .08f, .21f, .29f, .39f, .62f, .72f)),
    WIDE("Wide Soundstage", "Open up stable stereo mixes while keeping the center intact", 0, 30,
        listOf(0f, 0f, 0f, -.1f, -.18f, -.26f, -.24f, 0f, .1f, .13f, .1f, .12f, .16f, .18f, .18f))
}

internal enum class AdaptiveFeedback { LESS_BASS, LESS_BRIGHT, MORE_VOCALS }

internal data class AdaptivePreferences(val enabled: Boolean = false, val preference: AdaptivePreference = AdaptivePreference.BALANCED,
    val lessBass: Int = 0, val lessBright: Int = 0, val moreVocals: Int = 0) {
    fun add(feedback: AdaptiveFeedback) = when (feedback) {
        AdaptiveFeedback.LESS_BASS -> copy(lessBass = (lessBass + 1).coerceAtMost(3))
        AdaptiveFeedback.LESS_BRIGHT -> copy(lessBright = (lessBright + 1).coerceAtMost(3))
        AdaptiveFeedback.MORE_VOCALS -> copy(moreVocals = (moreVocals + 1).coerceAtMost(3))
    }
}

internal enum class AdaptiveObservation { BALANCED, BASS_HEAVY, LOW_MID_HEAVY, BRIGHT, HIGH_PEAKS, STEREO_LIMITED }

internal data class AdaptiveDecision(val curve: SmartEqProfile, val observation: AdaptiveObservation, val signature: Int)

internal fun adaptiveDecision(preferences: AdaptivePreferences, strategy: SmartEqProfile?, measured: AdaptiveAnalysis?,
    format: SmartEqFeatures?, stereoRoute: Boolean): AdaptiveDecision {
    val p = preferences.preference
    val channels = measured?.channels ?: format?.channelCount
    val rate = measured?.rate ?: format?.sampleRate
    val usable = measured?.takeIf(AdaptiveAnalysis::usable)
    val stereo = stereoRoute && channels == 2
    val bassHeavy = usable != null && usable.bass > .70f
    val lowMidHeavy = usable != null && usable.lowMid > .39f
    val bright = usable != null && usable.treble > .48f
    val hot = usable?.hot == true
    val safeStereo = stereo && usable != null && usable.stereoCorrelation != null &&
        usable.stereoCorrelation in .05f.. .98f && abs(usable.channelBalanceDb ?: 15f) <= 4f
    val result = EQ_BAND_FREQS_HZ.mapIndexed { index, hz ->
        var gain = strategy?.gainsDb?.get(index)?.times(.65f) ?: 0f
        if (usable != null || strategy != null) {
            gain += p.bands[index]
            if (bassHeavy && hz in 40..160) gain -= .65f
            if (lowMidHeavy && hz in 160..630) gain -= .62f
            if (bright && hz >= 4_000) gain -= .58f
            if (hz <= 160) gain -= preferences.lessBass * .20f
            if (hz >= 4_000) gain -= preferences.lessBright * .20f
            if (hz in 1_600..4_000) gain += preferences.moreVocals * .18f
        }
        if (hot) gain.coerceAtMost(.3f) else gain
    }
    val intendedBass = if (usable != null || strategy != null) p.bass + ((strategy?.bassBoostPercent ?: 0) * .55f).roundToInt() else 0
    val bass = (intendedBass - preferences.lessBass * 6 - if (bassHeavy) 16 else 0).let { if (hot) minOf(it, 7) else it }
    val intendedWidth = p.width + ((strategy?.virtualizerPercent ?: 0) * .5f).roundToInt()
    val width = if (safeStereo) intendedWidth else 0
    val note = when {
        hot -> AdaptiveObservation.HIGH_PEAKS
        bassHeavy -> AdaptiveObservation.BASS_HEAVY
        lowMidHeavy -> AdaptiveObservation.LOW_MID_HEAVY
        bright -> AdaptiveObservation.BRIGHT
        intendedWidth > 0 && !safeStereo -> AdaptiveObservation.STEREO_LIMITED
        else -> AdaptiveObservation.BALANCED
    }
    val signature = (if (hot) 1 else 0) or (if (bassHeavy) 2 else 0) or (if (lowMidHeavy) 4 else 0) or
        (if (bright) 8 else 0) or (if (width > 0) 16 else 0)
    return AdaptiveDecision(SmartEqProfile.bounded(result, bass, width, channels, rate), note, signature)
}

/** Do not chase musical transients. A category must agree across independent windows,
 * and smaller movements inside the current category never republish the curve. */
internal class AdaptiveHysteresis(private val intervalMs: Long = 4_000L) {
    private var candidate: Int? = null
    private var count = 0
    private var lastAccepted: Long? = null
    private var applied: Int? = null

    fun accept(observation: Int, now: Long): Boolean {
        if (candidate != observation) {
            candidate = observation
            count = 0
        }
        if (++count < 2 || applied == observation || lastAccepted?.let { now - it < intervalMs } == true) return false
        applied = observation
        lastAccepted = now
        return true
    }
}

/** Aggregate, rounded descriptors. Deliberately excludes samples, paths, times and identifiers. */
internal fun AdaptiveAnalysis.strategyHints() = JSONObject()
    .put("low_pct", (bass * 20).roundToInt() * 5)
    .put("low_mid_pct", (lowMid * 20).roundToInt() * 5)
    .put("mid_pct", (mid * 20).roundToInt() * 5)
    .put("treble_pct", (treble * 20).roundToInt() * 5)
    .put("rms_dbfs", (rmsDb / 2).roundToInt() * 2)
    .put("peak_dbfs", peakDb.roundToInt())
    .put("crest_db", crestDb.roundToInt())
    .put("varying_level_db", (dynamicSpanDb / 2).roundToInt() * 2)
    .put("high_peak_risk", hot)
    .put("stereo_correlation", stereoCorrelation?.let { (it * 10).roundToInt() / 10.0 } ?: JSONObject.NULL)
    .put("channel_balance_db", channelBalanceDb?.roundToInt() ?: JSONObject.NULL)
