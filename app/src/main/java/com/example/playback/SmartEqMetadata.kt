package com.example.playback

import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.flac.VorbisComment
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

internal data class SmartEqFeatures(
    val genre: String? = null,
    val bpm: Double? = null,
    val production: String? = null,
    val channelCount: Int? = null,
    val sampleRate: Int? = null,
    val codec: String? = null
)

@androidx.annotation.OptIn(UnstableApi::class)
internal object SmartEqMetadata {
    private val mutable = MutableStateFlow<Pair<String, SmartEqFeatures>?>(null)
    val current = mutable.asStateFlow()

    fun select(trackId: String?) {
        mutable.update { it?.takeIf { info -> info.first == trackId } }
    }

    fun accept(trackId: String, metadata: Metadata?, channelCount: Int = 0, sampleRate: Int = 0, codec: String? = null) {
        val features = (read(metadata) ?: SmartEqFeatures()).copy(
            channelCount = channelCount.takeIf { it > 0 }, sampleRate = sampleRate.takeIf { it > 0 },
            codec = codec?.takeIf { it.matches(Regex("audio/[a-z0-9.+-]{1,36}")) })
        mutable.update { prior ->
            val previous = prior?.takeIf { it.first == trackId }?.second
            val current = SmartEqFeatures(features.genre ?: previous?.genre, features.bpm ?: previous?.bpm,
                features.production ?: previous?.production, features.channelCount ?: previous?.channelCount,
                features.sampleRate ?: previous?.sampleRate, features.codec ?: previous?.codec)
            current.takeUnless { it == SmartEqFeatures() }?.let { trackId to it }
        }
    }

    fun read(metadata: Metadata?): SmartEqFeatures? {
        if (metadata == null) return null
        var genre: String? = null
        var bpm: Double? = null
        var production: String? = null
        for (i in 0 until minOf(metadata.length(), 128)) {
            val (key, value) = when (val entry = metadata[i]) {
                is TextInformationFrame -> (if (entry.id == "TXXX" || entry.id == "TXX") entry.description.orEmpty()
                    else entry.id) to entry.values.firstOrNull()
                is VorbisComment -> entry.key to entry.value
                else -> continue
            }
            when (key.uppercase(Locale.ROOT)) {
                "TBPM", "BPM", "TEMPO" -> bpm = value?.trim()?.toDoubleOrNull()?.takeIf { it in 20.0..300.0 } ?: bpm
                "TCON", "GENRE" -> genre = value?.take(60)?.trim()?.takeIf(String::isNotBlank) ?: genre
                "PRODUCTION", "INSTRUMENTATION" -> production = value?.trim()?.lowercase(Locale.ROOT)
                    ?.takeIf { it in setOf("acoustic", "electronic", "hybrid") } ?: production
            }
        }
        return SmartEqFeatures(genre, bpm, production).takeIf { genre != null || bpm != null || production != null }
    }
}
