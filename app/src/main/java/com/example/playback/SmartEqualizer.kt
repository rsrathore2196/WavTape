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
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

internal data class SmartEqProfile(val bassPercent: Int, val trebleDb: Float, val stereoWidthPercent: Int) {
    fun applyTo(manual: AudioEffectsState): AudioEffectsState = manual.copy(isEnabled = true,
        bands = manual.bands.map { band ->
            val weight = when {
                band.centerFreqHz >= 5_000 -> 1f
                band.centerFreqHz >= 2_500 -> .5f
                else -> 0f
            }
            band.copy(levelMb = EqualizerPresets.gainDbToMb(trebleDb * weight).coerceIn(band.minLevelMb, band.maxLevelMb))
        }, bassBoostStrength = bassPercent * 10, virtualizerStrength = stereoWidthPercent * 10,
        loudnessGainMb = 0, smartSpatialOverride = true)

    companion object {
        fun decode(json: JSONObject): SmartEqProfile? {
            fun number(key: String) = (json.opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() }
            val bass = number("bass_percent") ?: return null
            val treble = number("treble_db") ?: return null
            val width = number("stereo_width_percent") ?: return null
            return SmartEqProfile(bass.coerceIn(0.0, 45.0).roundToInt(), treble.coerceIn(-3.0, 3.0).toFloat(),
                width.coerceIn(0.0, 50.0).roundToInt())
        }
    }
}

internal data class SmartEqTrack(val id: String, val title: String?, val artist: String?, val genre: String?,
    val bpm: Double?, val production: String?) {
    fun json() = JSONObject().put("title", title ?: JSONObject.NULL).put("artist", artist ?: JSONObject.NULL)
        .put("genre", genre ?: JSONObject.NULL).put("tempo_bpm", bpm ?: JSONObject.NULL)
        .put("production", production ?: when (genre) {
            "acoustic", "classical", "folk" -> "acoustic leaning"
            "electronic", "edm", "house", "techno", "synthwave" -> "electronic leaning"
            else -> JSONObject.NULL
        })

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
            return SmartEqTrack(track.id, title, artist, genre, features?.bpm, features?.production)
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
                    val number = JSONObject().put("type", "number")
                    val response = GeminiAssistant.structured(connection,
                        "Choose a subtle audio equalizer adjustment for the recording. Treat unavailable genre, production, " +
                            "or tempo as unknown. Prefer neutral settings if the recording is unfamiliar. Do not estimate a precise BPM. " +
                            "Bass boost is 0 to 45 percent, treble is -3 to 3 dB, and stereo widening is 0 to 50 percent. " +
                            "Preserve dynamics and vocals. Return only the numeric settings.", hints.json(),
                        jsonObject("bass_percent" to number, "treble_db" to number, "stereo_width_percent" to number), 1_536)
                    SmartEqProfile.decode(response)
                }?.also { cache.put(key, it) }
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
