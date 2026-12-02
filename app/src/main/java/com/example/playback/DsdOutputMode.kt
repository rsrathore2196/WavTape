package com.example.playback

/** User intent. The audio pipeline must still establish backend and volume safety. */
enum class DsdOutputMode {
    AUTOMATIC,
    NATIVE_DSD,
    DOP,
    CONVERT_TO_PCM;

    companion object {
        fun fromStored(value: String?): DsdOutputMode = entries.firstOrNull { it.name == value } ?: AUTOMATIC
    }
}
