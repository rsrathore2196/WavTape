package com.example.playback

import androidx.media3.common.Format

/** Renderer-thread recovery budget. A decoder is tried once per output period and source format. */
internal class LosslessDecoderAttempts {
    private var period: Any? = null
    private var format: Format? = null
    private val attempted = LinkedHashSet<Pair<String, Int?>>()

    fun next(period: Any?, format: Format, active: String, configuredEncoding: Int?, candidates: List<String>,
        requiredEncoding: (String) -> Int?): String? {
        if (this.period != period || this.format != format) {
            reset()
            this.period = period
            this.format = format
        }
        attempted.add(active to configuredEncoding)
        if (attempted.size >= MAX_ATTEMPTS) return null
        return candidates.firstOrNull { candidate ->
            val requested = requiredEncoding(candidate)
            requested != null && (candidate to requested) !in attempted
        }?.also { attempted.add(it to requiredEncoding(it)) }
    }

    fun reset() {
        period = null
        format = null
        attempted.clear()
    }

    private companion object { const val MAX_ATTEMPTS = 4 }
}
