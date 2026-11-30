package com.example.playback

import android.content.Context
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.example.assistant.GeminiAssistant
import com.example.assistant.aiToolAvailability
import com.example.assistant.assistantSearchTerm
import com.example.assistant.jsonObject
import com.example.assistant.jsonString
import com.example.assistant.withAiTool
import com.example.connections.ConnectionStore
import com.example.data.local.AudioEffectsPreferences
import com.example.data.local.OtherSettingsPreferences
import com.example.data.local.ReactiveSettingsRepository
import com.example.data.model.MusicTrack
import com.example.data.remote.YouTubeAudioStreamService
import com.example.performance.AppDispatchers
import com.example.performance.BackgroundWorkCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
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

    fun json() = JSONObject().put("band_gains_db", JSONArray(gainsDb.map(Float::toDouble)))
        .put("bass_boost_percent", bassBoostPercent).put("virtualizer_percent", virtualizerPercent)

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
            val gains = EQ_BAND_FREQS_HZ.indices.map { index ->
                number(bands.opt(index))?.coerceIn(-100.0, 100.0)?.toFloat() ?: return null
            }
            return bounded(gains, bass, width, channelCount, sampleRate)
        }

        fun bounded(bands: List<Float>, bassPercent: Int, width: Int, channelCount: Int?, sampleRate: Int?): SmartEqProfile {
            val bass = bassPercent.coerceIn(0, SMART_EQ_MAX_BASS_PERCENT)
            val bassGain = EQ_BASS_BOOST_MAX_DB * bass / 100f
            val gains = EQ_BAND_FREQS_HZ.mapIndexed { index, hz ->
                val gain = bands.getOrNull(index)?.takeIf(Float::isFinite) ?: 0f
                // The 60 Hz boost overlaps these bands. Keep their combined lift within the automatic range.
                val ceiling = if (hz in 40..100) SMART_EQ_MAX_GAIN_DB - bassGain else SMART_EQ_MAX_GAIN_DB
                if (sampleRate != null && hz >= sampleRate * .45) 0f
                else gain.coerceIn(-SMART_EQ_MAX_GAIN_DB, ceiling)
            }
            return SmartEqProfile(gains, bass, if (channelCount != null && channelCount != 2) 0
                else width.coerceIn(0, SMART_EQ_MAX_VIRTUALIZER_PERCENT))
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

internal fun adaptiveLocalSource(address: String) = address.startsWith("/") || when (Uri.parse(address).scheme) {
    "file", "content", "asset", "android.resource", "rawresource", "xtreme-offline", "xtreme-cached", "smb" -> true
    else -> false
}

internal fun adaptivePublicHints(track: MusicTrack, features: SmartEqFeatures?, actualLocal: Boolean): SmartEqTrack? {
    if (actualLocal || adaptiveLocalSource(track.audioUrl)) return null
    return SmartEqTrack.from(track, features)?.takeIf { it.title != null && it.artist != null }
}

internal enum class SmartEqStatus { OFF, WAITING, PREPARING, ANALYZING, ADAPTING, APPLIED, PAUSED, UNAVAILABLE, BIT_PERFECT }

internal data class AdaptiveSoundState(
    val enabled: Boolean = false,
    val preference: AdaptivePreference = AdaptivePreference.BALANCED,
    val status: SmartEqStatus = SmartEqStatus.OFF,
    val original: Boolean = false,
    val hasProfile: Boolean = false,
    val observation: AdaptiveObservation? = null,
    val strategyExplanation: String? = null
)

internal class SmartEqualizer(context: Context, scope: CoroutineScope, playback: StateFlow<PlayerUiState>) {
    private val app = context.applicationContext
    private val store = ConnectionStore.get(app)
    private val requested = MutableStateFlow<AdaptivePreferences?>(null)
    private val mutableState = MutableStateFlow(AdaptiveSoundState())
    val state = mutableState.asStateFlow()
    private val cache by lazy { AdaptiveStrategyCache(File(app.noBackupFilesDir, "adaptive-sound")) }
    private val attempts = android.util.LruCache<String, Long>(48)
    private var applied: Pair<AdaptiveInput, SmartEqProfile>? = null
    private var original = false

    private data class Playing(val track: MusicTrack?, val playing: Boolean, val loading: Boolean)
    private data class Selection(val playing: Playing, val input: AdaptiveInput?, val features: SmartEqFeatures?)
    private data class Route(val track: String, val layout: Int, val type: String, val bitPerfect: Boolean,
        val localFile: Boolean)
    private data class Request(val revision: String?, val prefs: AdaptivePreferences, val selection: Selection, val route: Route,
        val bitPerfect: Boolean, val spatial: Boolean)

    init {
        scope.launch(AppDispatchers.Io) {
            val prefs = ReactiveSettingsRepository.preferences(app, "adaptive_sound")
            val enabled = if (prefs.contains("enabled")) prefs.getBoolean("enabled", false) else
                ReactiveSettingsRepository.preferences(app, AudioEffectsPreferences.STORE).getBoolean("smart_adjust", false)
            requested.compareAndSet(null, AdaptivePreferences(enabled,
                AdaptivePreference.entries.firstOrNull { it.name == prefs.getString("preference", null) } ?: AdaptivePreference.BALANCED,
                prefs.getInt("bass", 0).coerceIn(0, 3), prefs.getInt("brightness", 0).coerceIn(0, 3),
                prefs.getInt("vocals", 0).coerceIn(0, 3)))
            requested.filterNotNull().collect {
                prefs.edit().putBoolean("enabled", it.enabled).putString("preference", it.preference.name)
                    .putInt("bass", it.lessBass).putInt("brightness", it.lessBright).putInt("vocals", it.moreVocals).apply()
            }
        }
        scope.launch {
            val selection = combine(playback.map { Playing(it.currentTrack, it.isPlaying, it.isLoading) }.distinctUntilChanged(),
                AdaptiveAudioInput.current, SmartEqMetadata.current) { playing, input, metadata ->
                Selection(playing, input?.takeIf { it.recordingId == playing.track?.id },
                    metadata?.takeIf { it.first == playing.track?.id }?.second)
            }
            val route = AudioSignalPath.state.map {
                Route(it.trackId, it.outputChannels, it.outputType, it.bitPerfectRequested || it.bitPerfectBypassActive,
                    adaptiveLocalSource(it.streamUri))
            }.distinctUntilChanged()
            val modes = OtherSettingsPreferences.observePlayerExperience(app).map { it.bitPerfect to it.spatialAudio }.distinctUntilChanged()
            combine(store.aiToolAvailability(), requested.filterNotNull(), selection, route, modes) { rev, prefs, input, path, output ->
                Request(rev, prefs, input, path, output.first || path.bitPerfect, output.second)
            }.onCompletion { stop(AdaptiveSoundState()) }.collectLatest { request ->
                runSession(request, playback)
            }
        }
    }

    private suspend fun runSession(request: Request, playback: StateFlow<PlayerUiState>) {
        val (revision, prefs, selection, route, bitPerfect, spatial) = request
        val enabled = revision != null && prefs.enabled
        val track = selection.playing.track
        val input = selection.input
        val status = when {
            !enabled -> SmartEqStatus.OFF
            bitPerfect -> SmartEqStatus.BIT_PERFECT
            track == null -> SmartEqStatus.WAITING
            !selection.playing.playing && !selection.playing.loading -> SmartEqStatus.PAUSED
            input == null || selection.playing.loading -> SmartEqStatus.PREPARING
            else -> null
        }
        val base = AdaptiveSoundState(enabled, prefs.preference, status ?: SmartEqStatus.PREPARING)
        if (status != null || revision == null || track == null || input == null) {
            if (applied != null && applied?.first == input && (status == SmartEqStatus.PAUSED || status == SmartEqStatus.PREPARING)) {
                setOriginal(false)
                mutableState.value = mutableState.value.copy(status = requireNotNull(status))
            } else stop(base)
            return
        }
        val features = selection.features
        val hints = adaptivePublicHints(track, features, route.track == track.id && route.localFile)
        val stereoRoute = !spatial && (route.track != track.id || route.layout == 0 || route.layout == 2) &&
            features?.codec != "audio/eac3-joc"
        val exact = adaptiveCacheKey(revision, track, prefs.preference, features)
        val predictive = adaptiveCacheKey(revision, track, prefs.preference, null)
        val localKey = adaptiveLocalKey(exact, prefs)
        val (remote, localProfile) = withContext(AppDispatchers.Io) {
            val strategy = if (hints != null) cache.read(exact) ?: cache.read(predictive) else null
            strategy to if (strategy == null) cache.read(localKey)?.curve else null
        }
        var strategy = remote
        if (!current(revision, input, prefs)) return
        val recent = withContext(AppDispatchers.CpuBounded) { AdaptiveAudioInput.latest?.snapshot(input) }
        if (!current(revision, input, prefs)) return
        val calculated = adaptiveDecision(prefs, strategy?.curve, recent, features, stereoRoute)
        val initial = if (recent?.usable != true && localProfile != null) {
            calculated.copy(curve = SmartEqProfile.bounded(localProfile.gainsDb, localProfile.bassBoostPercent, 0,
                features?.channelCount, features?.sampleRate))
        } else calculated
        if (applied?.first != input) original = false
        publish(input, base, initial, strategy, if (strategy != null || localProfile != null || recent?.usable == true) SmartEqStatus.APPLIED
            else SmartEqStatus.ANALYZING, measured = recent?.usable == true)
        AdaptiveAudioInput.capture = input
        val measurements = MutableStateFlow(recent?.takeIf(AdaptiveAnalysis::usable))
        val stable = MutableStateFlow<AdaptiveAnalysis?>(null)
        val hysteresis = AdaptiveHysteresis()
        var statusPublished = mutableState.value.status
        var sequence = recent?.sequence ?: Long.MIN_VALUE
        val started = SystemClock.elapsedRealtime()
        var savedLocal = localProfile != null
        try {
            coroutineScope {
                launch {
                    while (true) {
                        delay(1_000L)
                        if (!current(revision, input, prefs)) break
                        val sample = withContext(AppDispatchers.CpuBounded) { AdaptiveAudioInput.latest?.snapshot(input) }
                        if (!current(revision, input, prefs)) break
                        val now = SystemClock.elapsedRealtime()
                        if (sample == null || sample.sequence == sequence || !sample.usable) {
                            if (measurements.value == null && strategy == null && localProfile == null && now - started > 12_000L &&
                                statusPublished != SmartEqStatus.UNAVAILABLE) {
                                statusPublished = SmartEqStatus.UNAVAILABLE
                                mutableState.value = mutableState.value.copy(status = statusPublished)
                            }
                            continue
                        }
                        sequence = sample.sequence
                        measurements.value = sample
                        val decision = adaptiveDecision(prefs, strategy?.curve, sample, features, stereoRoute)
                        if (hysteresis.accept(decision.signature, now)) {
                            stable.value = sample
                            statusPublished = SmartEqStatus.APPLIED
                            publish(input, base, decision, strategy, statusPublished, measured = true)
                            if (!savedLocal && strategy == null && features?.sampleRate != null && features.channelCount != null) {
                                savedLocal = true
                                launch(AppDispatchers.Io) { cache.write(localKey, AdaptiveStrategy(decision.curve, "Local PCM profile")) }
                            }
                        } else if (statusPublished == SmartEqStatus.ANALYZING || statusPublished == SmartEqStatus.UNAVAILABLE) {
                            statusPublished = SmartEqStatus.ADAPTING
                            mutableState.value = mutableState.value.copy(status = statusPublished)
                        }
                    }
                }
                if (strategy == null && hints != null) launch {
                    // Let PCM measurements arrive first. Current playback never awaits this request.
                    val measured = withTimeoutOrNull(5_000L) { stable.filterNotNull().first() }
                    val result = requestStrategy(revision, exact, hints, prefs.preference, measured) ?: return@launch
                    if (!current(revision, input, prefs)) return@launch
                    strategy = result
                    withContext(AppDispatchers.Io) { cache.write(exact, result) }
                    if (!current(revision, input, prefs)) return@launch
                    val decision = adaptiveDecision(prefs, result.curve, measurements.value, features, stereoRoute)
                    statusPublished = SmartEqStatus.APPLIED
                    publish(input, base, decision, result, statusPublished, measured = measurements.value != null)
                }
                launch {
                    playback.map { it.nextRecommendedTrack }.distinctUntilChanged().collectLatest { next ->
                        if (next == null || next.id == track.id) return@collectLatest
                        delay(24_000L)
                        val buffered = playback.value
                        if (!current(revision, input, prefs) || !buffered.isPlaying || buffered.isLoading ||
                            buffered.bufferedPositionMs - buffered.currentPositionMs < 10_000L ||
                            !canPrefetch()) return@collectLatest
                        val nextHints = adaptivePublicHints(next, null, actualLocal = false) ?: return@collectLatest
                        val key = adaptiveCacheKey(revision, next, prefs.preference, null)
                        if (withContext(AppDispatchers.Io) { cache.read(key) } != null) return@collectLatest
                        val prepared = BackgroundWorkCoordinator.optionalProcessing(awaitFrameQuiet = false) {
                            BackgroundWorkCoordinator.awaitOptionalBatch()
                            val state = playback.value
                            if (!current(revision, input, prefs) || state.isLoading ||
                                state.bufferedPositionMs - state.currentPositionMs < 10_000L) null
                            else requestStrategy(revision, key, nextHints, prefs.preference, null)
                        } ?: return@collectLatest
                        if (current(revision, input, prefs) && playback.value.nextRecommendedTrack?.id == next.id) {
                            withContext(AppDispatchers.Io) { cache.write(key, prepared) }
                        }
                    }
                }
            }
        } finally {
            if (AdaptiveAudioInput.capture == input) AdaptiveAudioInput.capture = null
        }
    }

    private suspend fun canPrefetch(): Boolean = withContext(AppDispatchers.Io) {
        val manager = app.getSystemService(ConnectivityManager::class.java) ?: return@withContext false
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return@withContext false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private suspend fun requestStrategy(revision: String, key: String, hints: SmartEqTrack, preference: AdaptivePreference,
        analysis: AdaptiveAnalysis?): AdaptiveStrategy? {
        val now = SystemClock.elapsedRealtime()
        if (attempts.get(key)?.let { now - it < 5 * 60_000L } == true) return null
        attempts.put(key, now)
        return withContext(AppDispatchers.Io) {
            store.withAiTool(14_000L) { connection ->
                if (connection.revision != revision) return@withAiTool null
                val input = hints.json().put("sound_preference", preference.objective)
                    .put("signal_summary", analysis?.strategyHints() ?: JSONObject.NULL)
                val schema = SmartEqProfile.schema()
                schema.getJSONObject("properties").put("explanation", jsonString())
                schema.getJSONArray("required").put("explanation")
                val output = GeminiAssistant.structured(connection,
                    "Provide a conservative fifteen-band peaking EQ strategy in the order of band_centers_hz. " +
                        "Use the chosen sound preference and the optional rounded pre-EQ signal summary. Missing audio " +
                        "measurements and metadata are unknown. Favour gentle cuts over overlapping boosts. " +
                        "Bass Boost peaks at 60 Hz (full scale is 4.5 dB). Virtualizer widens the stereo side signal " +
                        "(full scale adds 30 percent) and must be zero for mono or surround. Preserve headroom and vocal " +
                        "intelligibility, and keep settings neutral when uncertain. Provide one sentence under 180 " +
                        "characters explaining the proposed tonal adjustment without claiming to have heard a recording.",
                    input, schema, 1_536)
                AdaptiveStrategy.decode(output)
            }
        }
    }

    private fun current(revision: String, input: AdaptiveInput, prefs: AdaptivePreferences) =
        requested.value == prefs && AdaptiveAudioInput.current.value == input &&
            store.state.value.assistant.let { it.available && it.revision == revision } &&
            !AudioSignalPath.state.value.let { it.bitPerfectRequested || it.bitPerfectBypassActive }

    private fun publish(input: AdaptiveInput, base: AdaptiveSoundState, decision: AdaptiveDecision, strategy: AdaptiveStrategy?,
        status: SmartEqStatus, measured: Boolean) {
        applied = input to decision.curve
        AdaptiveAudioInput.effectOwner = input
        AudioEffectsManager.setSmartAdjustment(true, decision.curve, input, original)
        mutableState.value = base.copy(status = status, original = original, hasProfile = true,
            observation = decision.observation.takeIf { status == SmartEqStatus.APPLIED && measured },
            strategyExplanation = strategy?.explanation)
    }

    private fun stop(state: AdaptiveSoundState) {
        AdaptiveAudioInput.capture = null
        AdaptiveAudioInput.effectOwner = null
        AdaptiveAudioInput.latest = null
        applied = null
        original = false
        AudioEffectsManager.setSmartAdjustment(state.enabled, null)
        mutableState.value = state
    }

    fun setEnabled(enabled: Boolean) {
        if (enabled && !store.state.value.assistant.available) return
        if (!enabled) stop(AdaptiveSoundState(preference = requested.value?.preference ?: AdaptivePreference.BALANCED))
        requested.update { (it ?: AdaptivePreferences()).copy(enabled = enabled) }
    }

    fun setPreference(preference: AdaptivePreference) {
        setOriginal(false)
        requested.update { (it ?: AdaptivePreferences()).copy(preference = preference) }
    }

    fun setOriginal(enabled: Boolean) {
        val (input, curve) = applied ?: return
        if (enabled && (!store.state.value.assistant.available || requested.value?.enabled != true ||
                mutableState.value.status != SmartEqStatus.APPLIED || AdaptiveAudioInput.current.value != input)) return
        if (original == enabled) return
        original = enabled
        AudioEffectsManager.setSmartAdjustment(true, curve, input, enabled)
        mutableState.value = mutableState.value.copy(original = enabled)
    }

    fun feedback(feedback: AdaptiveFeedback) {
        requested.update { (it ?: AdaptivePreferences()).add(feedback) }
    }

    fun resetPreferences() {
        setOriginal(false)
        requested.update { AdaptivePreferences(enabled = it?.enabled == true) }
    }
}
