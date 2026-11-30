package com.example.playback

import android.content.Context
import android.net.Uri
import android.util.LruCache
import com.example.assistant.GeminiAssistant
import com.example.assistant.aiToolAvailability
import com.example.assistant.assistantSearchTerm
import com.example.assistant.jsonObject
import com.example.assistant.withAiTool
import com.example.connections.ConnectionStore
import com.example.data.local.AudioEffectsPreferences
import com.example.data.local.OtherSettingsPreferences
import com.example.data.local.ReactiveSettingsRepository
import com.example.data.model.MusicTrack
import com.example.data.remote.YouTubeAudioStreamService
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

private const val SMART_EQ_MAX_GAIN_DB = 3f
private const val SMART_EQ_MAX_BASS_PERCENT = 45
private const val SMART_EQ_MAX_VIRTUALIZER_PERCENT = 50

@ConsistentCopyVisibility
internal data class SmartEqProfile private constructor(val gainsDb: List<Float>, val bassBoostPercent: Int,
    val virtualizerPercent: Int) {
    fun applyTo(manual: AudioEffectsState): AudioEffectsState = manual.copy(isEnabled = true,
        bands = manual.bands.map { band ->
            val gain = gainsDb.getOrElse(EQ_BAND_FREQS_HZ.indexOf(band.centerFreqHz)) { 0f }
            band.copy(levelMb = EqualizerPresets.gainDbToMb(gain).coerceIn(band.minLevelMb, band.maxLevelMb))
        }, bassBoostStrength = bassBoostPercent * 10, virtualizerStrength = virtualizerPercent * 10,
        loudnessGainMb = 0, smartSpatialOverride = true)

    companion object {
        private fun number(value: Any?) = (value as? Number)?.toDouble()?.takeIf { it.isFinite() }

        fun schema() = jsonObject(
            "band_gains_db" to JSONObject().put("type", "array").put("minItems", EQ_BAND_FREQS_HZ.size)
                .put("maxItems", EQ_BAND_FREQS_HZ.size).put("items", JSONObject().put("type", "number")
                    .put("minimum", -SMART_EQ_MAX_GAIN_DB.toDouble()).put("maximum", SMART_EQ_MAX_GAIN_DB.toDouble())),
            "bass_boost_percent" to percentSchema(SMART_EQ_MAX_BASS_PERCENT),
            "virtualizer_percent" to percentSchema(SMART_EQ_MAX_VIRTUALIZER_PERCENT)
        )

        private fun percentSchema(max: Int) = JSONObject().put("type", "integer").put("minimum", 0).put("maximum", max)

        fun decode(json: JSONObject, channelCount: Int? = null, sampleRate: Int? = null): SmartEqProfile? {
            val bands = json.optJSONArray("band_gains_db")?.takeIf { it.length() == EQ_BAND_FREQS_HZ.size } ?: return null
            val bass = number(json.opt("bass_boost_percent"))?.coerceIn(0.0, SMART_EQ_MAX_BASS_PERCENT.toDouble())
                ?.roundToInt() ?: return null
            val width = number(json.opt("virtualizer_percent"))?.coerceIn(0.0, SMART_EQ_MAX_VIRTUALIZER_PERCENT.toDouble())
                ?.roundToInt() ?: return null
            val bassGain = EQ_BASS_BOOST_MAX_DB * bass / 100f
            val gains = EQ_BAND_FREQS_HZ.mapIndexed { index, hz ->
                val gain = number(bands.opt(index)) ?: return null
                // The 60 Hz boost overlaps these bands. Keep their combined lift within the automatic range.
                val ceiling = if (hz in 40..100) SMART_EQ_MAX_GAIN_DB - bassGain else SMART_EQ_MAX_GAIN_DB
                if (sampleRate != null && hz >= sampleRate * .45) 0f
                else gain.coerceIn(-SMART_EQ_MAX_GAIN_DB.toDouble(), ceiling.toDouble()).toFloat()
            }
            return SmartEqProfile(gains, bass, if (channelCount != null && channelCount != 2) 0 else width)
        }
    }
}

internal data class SmartEqTrack(val id: String, val title: String?, val artist: String?, val genre: String?,
    val bpm: Double?, val production: String?, val channelCount: Int?, val sampleRate: Int?) {
    fun json() = JSONObject().put("title", title ?: JSONObject.NULL).put("artist", artist ?: JSONObject.NULL)
        .put("genre", genre ?: JSONObject.NULL).put("tempo_bpm", bpm ?: JSONObject.NULL)
        .put("production", production ?: when (genre) {
            "acoustic", "classical", "folk" -> "acoustic leaning"
            "electronic", "edm", "house", "techno", "synthwave" -> "electronic leaning"
            else -> JSONObject.NULL
        }).put("channel_count", channelCount ?: JSONObject.NULL).put("sample_rate_hz", sampleRate ?: JSONObject.NULL)
        .put("band_centers_hz", JSONArray(EQ_BAND_FREQS_HZ.toList()))

    companion object {
        private val genres = setOf("acoustic", "ambient", "classical", "folk", "jazz", "pop", "rock", "metal", "blues",
            "hip hop", "r&b", "soul", "electronic", "edm", "house", "techno", "synthwave", "dance", "country",
            "punjabi", "punjabi pop", "bollywood", "reggae", "instrumental", "indie", "lo-fi", "latin")

        fun from(track: MusicTrack, features: SmartEqFeatures? = null): SmartEqTrack? {
            val genre = listOfNotNull(features?.genre, track.genre).firstNotNullOfOrNull {
                it.trim().lowercase(Locale.ROOT).takeIf { candidate -> candidate in genres }
            }
            val saavn = track.id.startsWith("online_") && Uri.parse(track.audioUrl).host?.lowercase(Locale.ROOT)
                ?.let { it == "saavncdn.com" || it.endsWith(".saavncdn.com") } == true
            val public = track.id.startsWith("yt_") && YouTubeAudioStreamService.isVideoId(track.id.removePrefix("yt_")) || saavn
            val title = if (public) assistantSearchTerm(track.fullTitle, 130) else null
            val artist = if (public) assistantSearchTerm(track.artist, 110) else null
            if (genre == null && features?.bpm == null && features?.production == null && (title == null || artist == null)) return null
            return SmartEqTrack(track.id, title, artist, genre, features?.bpm, features?.production,
                features?.channelCount, features?.sampleRate)
        }
    }
}

internal enum class SmartEqStatus { OFF, WAITING, LOADING, APPLIED, UNAVAILABLE, BIT_PERFECT }

internal class SmartEqualizer(context: Context, scope: CoroutineScope, playback: StateFlow<PlayerUiState>) {
    private val app = context.applicationContext
    private val store = ConnectionStore.get(app)
    private val requested = MutableStateFlow<Boolean?>(null)
    private val cache = LruCache<Pair<String, SmartEqTrack>, SmartEqProfile>(32)
    private val mutableStatus = MutableStateFlow(SmartEqStatus.OFF)
    val status = mutableStatus.asStateFlow()

    private data class TrackSelection(val id: String, val hints: SmartEqTrack?)
    private data class Request(val revision: String?, val enabled: Boolean, val selection: TrackSelection?, val bypass: Boolean)

    init {
        scope.launch(AppDispatchers.Io) {
            val preferences = ReactiveSettingsRepository.preferences(app, AudioEffectsPreferences.STORE)
            requested.compareAndSet(null, preferences.getBoolean("smart_adjust", false))
            requested.filterNotNull().collect { enabled ->
                if (preferences.getBoolean("smart_adjust", false) != enabled)
                    preferences.edit().putBoolean("smart_adjust", enabled).apply()
            }
        }
        scope.launch {
            val tracks = combine(playback.map { it.currentTrack }.distinctUntilChanged(), SmartEqMetadata.current) { track, metadata ->
                track?.let { TrackSelection(it.id, SmartEqTrack.from(it, metadata?.takeIf { data -> data.first == it.id }?.second)) }
            }.distinctUntilChanged()
            val bitPerfect = OtherSettingsPreferences.observePlayerExperience(app).map { it.bitPerfect }.distinctUntilChanged()
            combine(store.aiToolAvailability(), requested, tracks, bitPerfect) { revision, enabled, selection, bypass ->
                Request(revision, enabled == true && revision != null, selection, bypass)
            }.onCompletion {
                AudioEffectsManager.setSmartAdjustment(false, null)
                mutableStatus.value = SmartEqStatus.OFF
            }.collectLatest { request ->
                val revision = request.revision
                val selection = request.selection
                val hints = selection?.hints
                val key = if (revision != null && hints != null) revision to hints else null
                val cached = if (key != null && request.enabled && !request.bypass) cache.get(key) else null
                AudioEffectsManager.setSmartAdjustment(request.enabled, cached)
                mutableStatus.value = when {
                    !request.enabled || revision == null -> SmartEqStatus.OFF
                    request.bypass -> SmartEqStatus.BIT_PERFECT
                    selection == null -> SmartEqStatus.WAITING
                    hints == null -> SmartEqStatus.UNAVAILABLE
                    cached != null -> SmartEqStatus.APPLIED
                    else -> SmartEqStatus.LOADING
                }
                if (mutableStatus.value != SmartEqStatus.LOADING || selection == null || hints == null || key == null) return@collectLatest
                delay(350L)
                val profile = store.withAiTool(14_000L) { connection ->
                    if (connection.revision != revision) return@withAiTool null
                    val response = GeminiAssistant.structured(connection,
                        "Tune WavTape's 15-band peaking EQ for this recording using the supplied metadata. Return one gain " +
                            "in dB for each band_centers_hz entry, in exactly that order. 0 leaves a band unchanged. Use a smooth " +
                            "curve of small corrections, favoring cuts for mud or harshness, preserving vocal presence and dynamics. " +
                            "Bass Boost adds a separate 60 Hz peak (100 percent is $EQ_BASS_BOOST_MAX_DB dB), so avoid stacking it " +
                            "with boosted 40–100 Hz bands. Use little or no extra bass on already bass-heavy mixes. 3D Virtualizer " +
                            "widens the stereo side signal (100 percent increases it by " +
                            "${(EQ_VIRTUALIZER_MAX_WIDTH_INCREASE * 100).roundToInt()} percent). Use 0 for mono or surround " +
                            "and keep stereo widening subtle to preserve the center image. Leave bands above 45 percent of the " +
                            "known sample rate at 0. Missing tags are unknown. You are not analyzing the audio waveform. " +
                            "If you have insufficient information, use a neutral curve and 0 for both effects.", hints.json(),
                        SmartEqProfile.schema(), 1_536)
                    SmartEqProfile.decode(response, hints.channelCount, hints.sampleRate)
                }?.also { cache.put(key, it) }
                ensureActive()
                val current = store.state.value.assistant
                val playing = playback.value.currentTrack
                val features = SmartEqMetadata.current.value?.takeIf { it.first == selection.id }?.second
                if (requested.value != true || !current.available || current.revision != revision || playing == null || playing.id != selection.id ||
                    SmartEqTrack.from(playing, features) != hints) return@collectLatest
                AudioEffectsManager.setSmartAdjustment(true, profile)
                mutableStatus.value = if (profile == null) SmartEqStatus.UNAVAILABLE else SmartEqStatus.APPLIED
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        if (enabled && !store.state.value.assistant.available) return
        if (!enabled) AudioEffectsManager.setSmartAdjustment(false, null)
        requested.value = enabled
    }
}
