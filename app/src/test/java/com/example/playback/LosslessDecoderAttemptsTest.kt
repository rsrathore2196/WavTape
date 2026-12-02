package com.example.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LosslessDecoderAttemptsTest {
    @Test fun measuredPrecisionRecoveryTriesDistinctRequestsThenStopsForTheSamePeriod() {
        val attempts = LosslessDecoderAttempts()
        val source = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC).build()
        val candidates = listOf("platform-a", "platform-b", "platform-c", "platform-d")
        fun next(active: String, encoding: Int?, period: String = "period-1"): String? =
            attempts.next(period, source, active, encoding, candidates) { C.ENCODING_PCM_32BIT }
        assertEquals("platform-a", next("platform-a", null))
        assertEquals("platform-b", next("platform-a", C.ENCODING_PCM_32BIT))
        assertEquals("platform-c", next("platform-b", C.ENCODING_PCM_32BIT))
        assertNull(next("platform-c", C.ENCODING_PCM_32BIT))
        assertEquals("platform-b", next("platform-a", C.ENCODING_PCM_32BIT, "period-2"))
    }
}
