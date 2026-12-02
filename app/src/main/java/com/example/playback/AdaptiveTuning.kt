package com.example.playback

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

private val neutralTonalCorrection = listOf(0f, 0f, 0f, 0f, 0f, -.2f, -.25f, -.15f, 0f, 0f, .12f, .1f, 0f, 0f, 0f)

internal enum class AdaptiveObservation { BALANCED, BASS_HEAVY, LOW_MID_HEAVY, BRIGHT, HIGH_PEAKS, STEREO_LIMITED }

internal data class AdaptiveDecision(val curve: SmartEqProfile, val observation: AdaptiveObservation, val signature: Int)

internal fun adaptiveDecision(strategy: SmartEqProfile?, measured: AdaptiveAnalysis?,
    format: SmartEqFeatures?, stereoRoute: Boolean): AdaptiveDecision {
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
            gain += neutralTonalCorrection[index]
            if (bassHeavy && hz in 40..160) gain -= .65f
            if (lowMidHeavy && hz in 160..630) gain -= .62f
            if (bright && hz >= 4_000) gain -= .58f
        }
        if (hot) gain.coerceAtMost(.3f) else gain
    }
    val intendedBass = ((strategy?.bassBoostPercent ?: 0) * .55f).roundToInt()
    val bass = (intendedBass - if (bassHeavy) 16 else 0).let { if (hot) minOf(it, 7) else it }
    val intendedWidth = ((strategy?.virtualizerPercent ?: 0) * .5f).roundToInt()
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
