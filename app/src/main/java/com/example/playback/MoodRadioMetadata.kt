package com.example.playback

import android.os.Bundle
import com.example.recommendation.MoodRadio

internal const val MOOD_RADIO_EXTRA = "queue_mood_radio"

internal fun Bundle.moodRadio(): MoodRadio? = MoodRadio.fromId(getString(MOOD_RADIO_EXTRA))

internal fun Bundle.putMoodRadio(mood: MoodRadio) = putString(MOOD_RADIO_EXTRA, mood.name)
