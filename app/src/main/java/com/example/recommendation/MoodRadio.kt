package com.example.recommendation

import androidx.annotation.StringRes
import com.example.R

enum class MoodRadio(@StringRes val titleRes: Int, internal val musicBrief: String) {
    LOVE(R.string.mood_radio_love, "Romantic songs about love, affection, and connection. Avoid breakup songs."),
    ENERGETIC(R.string.mood_radio_energetic, "Fast, upbeat songs with an invigorating rhythm."),
    SAD(R.string.mood_radio_sad, "Melancholic, reflective songs about heartache or longing."),
    CHEERFUL(R.string.mood_radio_cheerful, "Bright, positive songs with a joyful, feel-good mood."),
    RELAXED(R.string.mood_radio_relaxed, "Gentle, unhurried songs with a calm and soothing sound."),
    FOCUSED(R.string.mood_radio_focused, "Distraction-free instrumentals with steady rhythm, appropriate for work or study."),
    LONG_DRIVE(R.string.mood_radio_long_drive, "Road-trip songs with flowing rhythms and memorable melodies for a long drive."),
    CHILLING(R.string.mood_radio_chilling, "Laid-back grooves for unwinding, such as mellow indie, R&B and chillhop."),
    SLEEP(R.string.mood_radio_sleep, "Very quiet, slow ambient or instrumental music without vocals, percussion, or sudden changes."),
    FITNESS(R.string.mood_radio_fitness, "High-intensity workout music with strong, steady beats for exercise."),
    PARTY(R.string.mood_radio_party, "Dance-floor songs with lively, social energy and punchy, danceable rhythms."),
    WEEKEND_VIBE(R.string.mood_radio_weekend_vibe, "Carefree, upbeat songs for a leisurely weekend or time with friends.");

    companion object {
        internal fun fromId(id: String?) = entries.firstOrNull { it.name == id }
    }
}

internal data class MoodRadioRequest(val loading: MoodRadio? = null, val failed: Boolean = false)
