package com.example.data.local

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import com.example.performance.AppDispatchers
import com.example.playback.DsdOutputMode
import com.example.playback.OutputPrecision
import com.example.playback.PlaybackSource
import com.example.playback.PlaybackSourceKind
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@Immutable
data class LyricsSettings(
    val provider: String = "Auto",
    val textSizeSp: Int = 32,
    val ready: Boolean = false,
    val translationLanguageTag: String = LyricsTranslationLanguages.SYSTEM
)

@Immutable
data class PlaybackIntegrationSettings(
    val keepLyricsAwake: Boolean = false,
    val addonEnabled: Boolean = false,
    val addonUrl: String = "",
    val addonName: String = "",
    val sources: List<PlaybackSource> = emptyList()
) {
    @Suppress("UNUSED_PARAMETER") // Saved opt-ins survive quality changes; availability is filtered by PlaybackSourcePolicy.
    fun sourceList(ceiling: com.example.playback.AudioQualityCeiling): List<PlaybackSource> = PlaybackSource.ordered(sources.ifEmpty {
        val legacy = if (addonUrl.isNotBlank()) listOf(PlaybackSource(PlaybackSource.addonId(addonUrl),
            PlaybackSourceKind.ADDON, addonName.ifBlank { "Custom server" }, addonEnabled, addonUrl)) else emptyList()
        legacy + PlaybackSource.newInstallDefaults
    })
}

@Immutable
data class PerformanceSettings(
    val highPerformanceEnabled: Boolean = false,
    /** Fixed rate while enabled; Android chooses automatically while disabled. */
    val refreshRateHz: Int = 60
)

@Immutable
data class PlayerExperienceSettings(
    val dynamicAlbumGlow: Boolean = true,
    val highContrastTypography: Boolean = false,
    val crossfade: Boolean = false,
    val spatialAudio: Boolean = false,
    val skipSilence: Boolean = false,
    val outputPrecision: OutputPrecision = OutputPrecision.PCM_16,
    val dolbyAtmos: Boolean = false,
    val fullScreenAlbumArt: Boolean = true,
    val bitPerfect: Boolean = false,
    val playerEffect: PlayerEffect = PlayerEffect.DEFAULT,
    val showMiniHeart: Boolean = true,
    val showMiniNext: Boolean = true,
    val adaptAlbumArtAccent: Boolean = false,
    val dsdOutputMode: DsdOutputMode = DsdOutputMode.AUTOMATIC,
    val dacCompatibilityConversion: Boolean = true,
    val allowFixedVolumeUsbDacs: Boolean = false,
    val intelligentAutoMix: Boolean = false,
    val playerStyle: PlayerScreenStyle = PlayerScreenStyle.DEFAULT
)

enum class PlayerScreenStyle(val storageKey: String, val label: String, val subtitle: String) {
    DEFAULT("default", "WavTape (Default)", "Classic artwork, controls & lyrics"),
    TURNTABLE("turntable", "Turntable", "Spinning vinyl record & tonearm seeking"),
    POSTER("poster", "Poster", "Oversized cover art & expressive lyrics");

    companion object {
        fun fromStored(value: String?): PlayerScreenStyle =
            entries.firstOrNull { it.storageKey == value } ?: DEFAULT
    }
}

enum class PlayerEffect(val storageKey: String, val label: String) {
    DEFAULT("default", "Default"),
    LEGACY("legacy", "Legacy");

    companion object {
        fun fromStored(value: String?): PlayerEffect = entries.firstOrNull { it.storageKey == value } ?: DEFAULT
    }
}

object OtherSettingsPreferences {
    private const val PREFS_NAME = "xtreme_other_settings"
    private const val KEY_PROXY_ENABLED = "proxy_enabled"
    private const val KEY_PROXY_HOST = "proxy_host"
    private const val KEY_PROXY_PORT = "proxy_port"
    private const val KEY_PROXY_TYPE = "proxy_type"
    private const val KEY_TEXT_SIZE_INDEX = "text_size_index"
    private const val KEY_UI_SIZE_INDEX = "ui_size_index"
    private const val KEY_LYRICS_PROVIDER = "lyrics_provider"
    private const val KEY_LYRICS_TEXT_SIZE = "lyrics_text_size_sp"
    private const val KEY_LYRICS_TRANSLATION_LANGUAGE = "lyrics_translation_language"
    private const val KEY_HIGH_PERFORMANCE_ENABLED = "high_performance_enabled"
    private const val KEY_PERFORMANCE_REFRESH_RATE = "performance_refresh_rate_hz"
    val PERFORMANCE_REFRESH_RATE_OPTIONS: List<Int> = listOf(60, 90, 120)

    val LYRICS_PROVIDERS: List<String> = listOf(
        "Auto",
        "PaxSenix",
        "BetterLyrics",
        "BetterLyrics Portato",
        "BiniLyrics",
        "LyricsPlus",
        "PaxSenix Spotify",
        "PaxSenix Musixmatch",
        "Lrc.Red",
        "Musixmatch",
        "KuGou",
        "LrcLib",
        "Unison",
        "Genius"
    )

    val LYRICS_PROVIDER_DESCRIPTIONS: Map<String, String> = mapOf(
        "Auto" to "Prioritizes PaxSenix, BetterLyrics & fast verified sources",
        "PaxSenix" to "Apple Music Style Syllable Lyrics",
        "BetterLyrics" to "Word by Word Syllable Lyrics",
        "BetterLyrics Portato" to "syllable-synchronized Alternative",
        "BiniLyrics" to "High-quality, word-by-word karaoke-style TTML",
        "LyricsPlus" to "Granular syllable-level tracking and timed",
        "PaxSenix Spotify" to "Authenticated Spotify search and lyrics",
        "PaxSenix: Spotify" to "Authenticated Spotify search and lyrics",
        "PaxSenix Musixmatch" to "Authenticated Musixmatch lyrics",
        "PaxSenix: Musixmatch" to "Authenticated Musixmatch lyrics",
        "Lrc.Red" to "Clean, standard line-by-line synchronized Lyrics",
        "Musixmatch" to "Comprehensive coverage for Global and New Releases",
        "KuGou" to "Eastern Asian Pop Music and Regional Lyrics",
        "LrcLib" to "Crowd-indexed line-synced lyrics.",
        "Unison" to "Host Manual Text or Time Corrections",
        "Genius" to "un-synced plain text and contextual fallback"
    )

    fun getProviderDescription(provider: String): String {
        return LYRICS_PROVIDER_DESCRIPTIONS[provider]
            ?: LYRICS_PROVIDER_DESCRIPTIONS.entries.firstOrNull {
                it.key.equals(provider, ignoreCase = true) ||
                it.key.replace(":", "").equals(provider.replace(":", ""), ignoreCase = true)
            }?.value
            ?: ""
    }

    private val lyricsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val lyricsStarted = AtomicBoolean(false)
    private val lyricsState = MutableStateFlow(LyricsSettings())
    @Volatile
    private var lyricsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private const val KEY_TOTAL_PLAYED_COUNT = "total_played_count"
    private const val KEY_TOTAL_LISTENING_MINUTES = "total_listening_minutes"
    private const val KEY_CACHE_CLEARED_TIMESTAMP = "cache_cleared_timestamp"
    private const val KEY_HAPTICS_ENABLED = "haptics_enabled"
    private const val KEY_DYNAMIC_GLASS_ENABLED = "dynamic_glass_enabled"
    private const val KEY_LIQUID_GLASS_PROFILE = "liquid_glass_profile"
    private const val KEY_APP_FONT_STYLE = "app_font_style"
    private const val KEY_MINI_HEART = "mini_player_show_heart"
    private const val KEY_MINI_NEXT = "mini_player_show_next"
    private const val KEY_ALBUM_GLOW = "player_dynamic_album_glow"
    private const val KEY_PLAYER_EFFECT = "player_backdrop_effect"
    private const val KEY_PLAYER_SCREEN_STYLE = "player_screen_style"
    private const val KEY_HIGH_CONTRAST = "player_high_contrast_typography"
    private const val KEY_FULL_SCREEN_ALBUM_ART = "player_full_screen_album_art"
    private const val KEY_INTELLIGENT_AUTO_MIX = "playback_intelligent_auto_mix"
    private const val KEY_CROSSFADE = "playback_crossfade_enabled"
    private const val KEY_SPATIAL_AUDIO = "playback_spatial_audio"
    private const val KEY_DOLBY_ATMOS = "playback_dolby_atmos"
    private const val KEY_SKIP_SILENCE = "playback_skip_silence"
    private const val KEY_OUTPUT_PRECISION = "playback_output_precision"
    private const val KEY_BIT_PERFECT = "playback_bit_perfect"
    internal const val KEY_DSD_OUTPUT_MODE = "playback_dsd_output_mode"
    internal const val KEY_DAC_COMPATIBILITY_CONVERSION = "playback_dac_compatibility_conversion"
    internal const val KEY_ALLOW_FIXED_VOLUME_USB_DACS = "playback_allow_fixed_volume_usb_dacs"
    private const val KEY_KEEP_LYRICS_AWAKE = "keep_lyrics_screen_awake"
    private const val KEY_ADAPT_ALBUM_ART_ACCENT = "appearance_adapt_album_art_accent"

    data class ScaleOption(
        val index: Int,
        val label: String,
        val scale: Float,
        val badge: String
    )

    val TEXT_SIZE_OPTIONS: List<ScaleOption> = listOf(
        ScaleOption(0, "Smallest", 0.72f, "-24%"),
        ScaleOption(1, "Extra Small", 0.8f, "-16%"),
        ScaleOption(2, "Small", 0.88f, "-8%"),
        ScaleOption(3, "Default", 0.95f, "Standard"),
        ScaleOption(4, "Large", 1.05f, "+10%"),
        ScaleOption(5, "Extra Large", 1.15f, "+20%"),
        ScaleOption(6, "Largest", 1.25f, "+30%")
    )
    const val DEFAULT_TEXT_SIZE_INDEX = 3

    val UI_SIZE_OPTIONS: List<ScaleOption> = listOf(
        ScaleOption(0, "Smallest", 0.76f, "-18%"),
        ScaleOption(1, "Extra Small", 0.82f, "-12%"),
        ScaleOption(2, "Small", 0.88f, "-6%"),
        ScaleOption(3, "Default", 0.94f, "Standard"),
        ScaleOption(4, "Large", 1.0f, "+6%"),
        ScaleOption(5, "Extra Large", 1.06f, "+12%"),
        ScaleOption(6, "Largest", 1.14f, "+20%")
    )
    const val DEFAULT_UI_SIZE_INDEX = 3

    private fun getPrefs(context: Context): SharedPreferences {
        return ReactiveSettingsRepository.preferences(context, PREFS_NAME)
    }

    fun observeLyricsSettings(context: Context): StateFlow<LyricsSettings> {
        if (lyricsStarted.compareAndSet(false, true)) {
            lyricsScope.launch {
                val app = context.applicationContext
                val prefs = getPrefs(app)
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (key == KEY_LYRICS_PROVIDER || key == KEY_LYRICS_TEXT_SIZE || key == KEY_LYRICS_TRANSLATION_LANGUAGE) {
                        publishLyricsState(prefs)
                    }
                }
                prefs.registerOnSharedPreferenceChangeListener(listener)
                lyricsListener = listener
                publishLyricsState(prefs)
            }
        }
        return lyricsState.asStateFlow()
    }

    private fun publishLyricsState(prefs: SharedPreferences) {
        val raw = prefs.getString(KEY_LYRICS_PROVIDER, "Auto") ?: "Auto"
        val provider = LYRICS_PROVIDERS.firstOrNull { it.equals(raw, ignoreCase = true) } ?: "Auto"
        val textSize = prefs.getInt(KEY_LYRICS_TEXT_SIZE, 32).coerceIn(18, 44)
        lyricsState.value = LyricsSettings(provider = provider, textSizeSp = textSize, ready = true,
            translationLanguageTag = LyricsTranslationLanguages.normalize(prefs.getString(KEY_LYRICS_TRANSLATION_LANGUAGE, "").orEmpty()))
    }

    fun getLyricsProvider(context: Context): String {
        val raw = getPrefs(context).getString(KEY_LYRICS_PROVIDER, "Auto") ?: "Auto"
        return LYRICS_PROVIDERS.firstOrNull { it.equals(raw, ignoreCase = true) } ?: "Auto"
    }

    fun setLyricsProvider(context: Context, provider: String) {
        val canonical = LYRICS_PROVIDERS.firstOrNull { it.equals(provider, ignoreCase = true) } ?: return
        val app = context.applicationContext
        observeLyricsSettings(app)
        lyricsScope.launch {
            getPrefs(app).edit().putString(KEY_LYRICS_PROVIDER, canonical).apply()
        }
    }

    fun setLyricsTextSize(context: Context, sizeSp: Int) {
        val app = context.applicationContext
        observeLyricsSettings(app)
        lyricsScope.launch {
            getPrefs(app).edit().putInt(KEY_LYRICS_TEXT_SIZE, sizeSp.coerceIn(18, 44)).apply()
        }
    }

    fun getLyricsTranslationLanguage(context: Context): String = LyricsTranslationLanguages.normalize(
        getPrefs(context).getString(KEY_LYRICS_TRANSLATION_LANGUAGE, "").orEmpty())

    fun setLyricsTranslationLanguage(context: Context, languageTag: String) {
        val tag = LyricsTranslationLanguages.normalize(languageTag)
        if (languageTag.isNotBlank() && tag.isEmpty() && !languageTag.equals("system", true)) return
        val app = context.applicationContext
        observeLyricsSettings(app)
        lyricsScope.launch {
            val prefs = getPrefs(app)
            prefs.edit().putString(KEY_LYRICS_TRANSLATION_LANGUAGE, tag).apply()
            publishLyricsState(prefs)
        }
    }

    fun playbackIntegrations(context: Context): PlaybackIntegrationSettings {
        val prefs = getPrefs(context)
        val sources = PlaybackSourcesPreferences.snapshot(context)
        val addon = sources.firstOrNull { it.kind == PlaybackSourceKind.ADDON }
        return PlaybackIntegrationSettings(
            keepLyricsAwake = prefs.getBoolean(KEY_KEEP_LYRICS_AWAKE, false),
            addonEnabled = addon?.enabled == true,
            addonUrl = addon?.baseUrl.orEmpty(),
            addonName = addon?.name.orEmpty(),
            sources = sources
        )
    }

    suspend fun loadPlaybackSources(context: Context) = PlaybackSourcesPreferences.load(context)
    fun savePlaybackSources(context: Context, sources: List<PlaybackSource>) = PlaybackSourcesPreferences.save(context, sources)
    fun observePlaybackIntegrations(context: Context): Flow<PlaybackIntegrationSettings> = merge(
        observeLegacyPlaybackIntegrations(context).map { Unit }, PlaybackSourcesPreferences.changes(context)
    ).conflate().map {
        val sources = loadPlaybackSources(context)
        playbackIntegrations(context).copy(sources = sources)
    }.distinctUntilChanged().flowOn(AppDispatchers.Io)

    private fun observeLegacyPlaybackIntegrations(context: Context): Flow<PlaybackIntegrationSettings> {
        val keys = setOf(KEY_KEEP_LYRICS_AWAKE)
        return callbackFlow {
            val app = context.applicationContext
            val prefs = getPrefs(app)
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || keys.contains(key)) {
                    trySend(Unit)
                }
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            trySend(Unit)
            awaitClose {
                prefs.unregisterOnSharedPreferenceChangeListener(listener)
            }
        }.conflate()
            .map { playbackIntegrations(context.applicationContext) }
            .distinctUntilChanged()
            .flowOn(AppDispatchers.Io)
    }

    fun setKeepLyricsAwake(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_KEEP_LYRICS_AWAKE, enabled).apply()
    }

    fun playerExperienceSettings(context: Context): PlayerExperienceSettings {
        val prefs = getPrefs(context)
        return PlayerExperienceSettings(
            dynamicAlbumGlow = prefs.getBoolean(KEY_ALBUM_GLOW, true),
            highContrastTypography = prefs.getBoolean(KEY_HIGH_CONTRAST, false),
            crossfade = prefs.getBoolean(KEY_CROSSFADE, false) && !prefs.getBoolean(KEY_INTELLIGENT_AUTO_MIX, false),
            intelligentAutoMix = prefs.getBoolean(KEY_INTELLIGENT_AUTO_MIX, false),
            spatialAudio = prefs.getBoolean(KEY_SPATIAL_AUDIO, false),
            skipSilence = prefs.getBoolean(KEY_SKIP_SILENCE, false),
            outputPrecision = OutputPrecision.fromStored(prefs.getString(KEY_OUTPUT_PRECISION, null)),
            dolbyAtmos = prefs.getBoolean(KEY_DOLBY_ATMOS, false),
            fullScreenAlbumArt = prefs.getBoolean(KEY_FULL_SCREEN_ALBUM_ART, true),
            bitPerfect = prefs.getBoolean(KEY_BIT_PERFECT, false),
            playerEffect = PlayerEffect.fromStored(prefs.getString(KEY_PLAYER_EFFECT, null)),
            playerStyle = PlayerScreenStyle.fromStored(prefs.getString(KEY_PLAYER_SCREEN_STYLE, null)),
            showMiniHeart = prefs.getBoolean(KEY_MINI_HEART, true),
            showMiniNext = prefs.getBoolean(KEY_MINI_NEXT, true),
            adaptAlbumArtAccent = prefs.getBoolean(KEY_ADAPT_ALBUM_ART_ACCENT, false),
            dsdOutputMode = DsdOutputMode.fromStored(prefs.getString(KEY_DSD_OUTPUT_MODE, null)),
            dacCompatibilityConversion = prefs.getBoolean(KEY_DAC_COMPATIBILITY_CONVERSION, true),
            allowFixedVolumeUsbDacs = prefs.getBoolean(KEY_ALLOW_FIXED_VOLUME_USB_DACS, false)
        )
    }

    fun observePlayerExperience(context: Context): Flow<PlayerExperienceSettings> {
        val keys = setOf(
            KEY_ALBUM_GLOW,
            KEY_PLAYER_EFFECT,
            KEY_PLAYER_SCREEN_STYLE,
            KEY_HIGH_CONTRAST,
            KEY_CROSSFADE,
            KEY_INTELLIGENT_AUTO_MIX,
            KEY_SPATIAL_AUDIO,
            KEY_DOLBY_ATMOS,
            KEY_SKIP_SILENCE,
            KEY_OUTPUT_PRECISION,
            KEY_BIT_PERFECT,
            KEY_DSD_OUTPUT_MODE,
            KEY_DAC_COMPATIBILITY_CONVERSION,
            KEY_ALLOW_FIXED_VOLUME_USB_DACS,
            KEY_FULL_SCREEN_ALBUM_ART,
            KEY_MINI_HEART,
            KEY_MINI_NEXT,
            KEY_ADAPT_ALBUM_ART_ACCENT
        )
        return callbackFlow {
            val app = context.applicationContext
            val prefs = getPrefs(app)
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || keys.contains(key)) {
                    trySend(Unit)
                }
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            trySend(Unit)
            awaitClose {
                prefs.unregisterOnSharedPreferenceChangeListener(listener)
            }
        }.conflate()
            .map { playerExperienceSettings(context.applicationContext) }
            .distinctUntilChanged()
            .flowOn(AppDispatchers.Io)
    }

    fun setDynamicAlbumGlow(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_ALBUM_GLOW, enabled).apply()
    }

    fun setAdaptAlbumArtAccent(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_ADAPT_ALBUM_ART_ACCENT, enabled).apply()
    }

    fun setMiniHeartVisible(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_MINI_HEART, enabled).apply()
    }

    fun setMiniNextVisible(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_MINI_NEXT, enabled).apply()
    }

    fun setPlayerEffect(context: Context, effect: PlayerEffect) {
        getPrefs(context).edit().putString(KEY_PLAYER_EFFECT, effect.storageKey).apply()
    }

    fun setPlayerScreenStyle(context: Context, style: PlayerScreenStyle) {
        getPrefs(context).edit().putString(KEY_PLAYER_SCREEN_STYLE, style.storageKey).apply()
    }

    fun setDolbyAtmos(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_DOLBY_ATMOS, enabled).apply()
    }

    fun setHighContrastTypography(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_HIGH_CONTRAST, enabled).apply()
    }

    fun setFullScreenAlbumArt(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_FULL_SCREEN_ALBUM_ART, enabled).apply()
    }

    fun setCrossfade(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_CROSSFADE, enabled).apply {
            if (enabled) putBoolean(KEY_INTELLIGENT_AUTO_MIX, false)
        }.apply()
    }

    fun setIntelligentAutoMix(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_INTELLIGENT_AUTO_MIX, enabled).apply {
            if (enabled) putBoolean(KEY_CROSSFADE, false)
        }.apply()
    }

    fun setSpatialAudio(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_SPATIAL_AUDIO, enabled).apply()
    }

    fun setSkipSilence(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_SKIP_SILENCE, enabled).apply()
    }

    fun setOutputPrecision(context: Context, precision: OutputPrecision) {
        getPrefs(context).edit().putString(KEY_OUTPUT_PRECISION, precision.name).apply()
    }

    fun setBitPerfect(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_BIT_PERFECT, enabled).apply()
    }

    fun setDsdOutputMode(context: Context, mode: DsdOutputMode) {
        getPrefs(context).edit().putString(KEY_DSD_OUTPUT_MODE, mode.name).apply()
    }

    fun setDacCompatibilityConversion(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_DAC_COMPATIBILITY_CONVERSION, enabled).apply()
    }

    /** Only update activation in response to the local confirmation. This is never portable. */
    internal fun setAllowFixedVolumeUsbDacs(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_ALLOW_FIXED_VOLUME_USB_DACS, enabled).apply()
    }

    fun performanceSettings(context: Context): PerformanceSettings {
        val prefs = getPrefs(context)
        val savedRate = prefs.getInt(KEY_PERFORMANCE_REFRESH_RATE, 60)
        return PerformanceSettings(
            highPerformanceEnabled = prefs.getBoolean(KEY_HIGH_PERFORMANCE_ENABLED, false),
            refreshRateHz = savedRate.takeIf { it in PERFORMANCE_REFRESH_RATE_OPTIONS } ?: 60
        )
    }

    fun observePerformanceSettings(context: Context): Flow<PerformanceSettings> {
        val keys = setOf(KEY_HIGH_PERFORMANCE_ENABLED, KEY_PERFORMANCE_REFRESH_RATE)
        return callbackFlow {
            val app = context.applicationContext
            val prefs = getPrefs(app)
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key in keys) trySend(Unit)
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            trySend(Unit)
            awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }.conflate()
            .map { performanceSettings(context.applicationContext) }
            .distinctUntilChanged()
            .flowOn(AppDispatchers.Io)
    }

    fun setHighPerformanceEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_HIGH_PERFORMANCE_ENABLED, enabled).apply()
    }

    fun setPerformanceRefreshRate(context: Context, refreshRateHz: Int) {
        val normalized = refreshRateHz.takeIf { it in PERFORMANCE_REFRESH_RATE_OPTIONS } ?: 60
        getPrefs(context).edit().putInt(KEY_PERFORMANCE_REFRESH_RATE, normalized).apply()
    }

    fun isDynamicGlassEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_DYNAMIC_GLASS_ENABLED, true)
    }

    fun setDynamicGlassEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_DYNAMIC_GLASS_ENABLED, enabled).apply()
    }

    fun getLiquidGlassProfile(context: Context): com.example.performance.LiquidGlassProfileSetting {
        val name = getPrefs(context).getString(KEY_LIQUID_GLASS_PROFILE, com.example.performance.LiquidGlassProfileSetting.AUTO.name)
        return try {
            com.example.performance.LiquidGlassProfileSetting.valueOf(name ?: com.example.performance.LiquidGlassProfileSetting.AUTO.name)
        } catch (_: Throwable) {
            com.example.performance.LiquidGlassProfileSetting.AUTO
        }
    }

    fun setLiquidGlassProfile(context: Context, profile: com.example.performance.LiquidGlassProfileSetting) {
        getPrefs(context).edit().putString(KEY_LIQUID_GLASS_PROFILE, profile.name).apply()
    }

    fun getAppFontStyle(context: Context): com.example.ui.theme.AppFontStyle {
        val raw = getPrefs(context).getString(KEY_APP_FONT_STYLE, com.example.ui.theme.AppFontStyle.SYSTEM.id)
        return com.example.ui.theme.AppFontStyle.fromId(raw)
    }

    fun setAppFontStyle(context: Context, fontStyle: com.example.ui.theme.AppFontStyle) {
        getPrefs(context).edit().putString(KEY_APP_FONT_STYLE, fontStyle.id).apply()
    }

    // Read the actual persisted values on the proxy selector's first network request.
    // An uninitialized UI preference snapshot cannot silently disable proxy routing.
    internal fun readPersistedProxySettings(context: Context): com.example.network.ProxySettings {
        val values = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).all
        val defaults = com.example.network.ProxySettings()
        return com.example.network.ProxySettings(
            enabled = values[KEY_PROXY_ENABLED] as? Boolean ?: defaults.enabled,
            host = values[KEY_PROXY_HOST] as? String ?: defaults.host,
            port = values[KEY_PROXY_PORT] as? Int ?: defaults.port,
            protocol = values[KEY_PROXY_TYPE] as? String ?: defaults.protocol
        )
    }

    internal fun saveProxySettings(context: Context, settings: com.example.network.ProxySettings): Boolean {
        if (settings.enabled && settings.validatedProxy() == null) return false
        return getPrefs(context).edit()
            .putBoolean(KEY_PROXY_ENABLED, settings.enabled)
            .putString(KEY_PROXY_HOST, settings.host.trim())
            .putInt(KEY_PROXY_PORT, settings.port)
            .putString(KEY_PROXY_TYPE, settings.protocol)
            .commit()
    }

    // Default haptic feedback is OFF for new users (false)
    fun isHapticsEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_HAPTICS_ENABLED, false)
    }

    fun setHapticsEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_HAPTICS_ENABLED, enabled).apply()
    }

    fun getTextSizeIndex(context: Context): Int {
        val idx = getPrefs(context).getInt(KEY_TEXT_SIZE_INDEX, DEFAULT_TEXT_SIZE_INDEX)
        return idx.coerceIn(0, TEXT_SIZE_OPTIONS.lastIndex)
    }

    fun setTextSizeIndex(context: Context, index: Int) {
        val safeIndex = index.coerceIn(0, TEXT_SIZE_OPTIONS.lastIndex)
        getPrefs(context).edit().putInt(KEY_TEXT_SIZE_INDEX, safeIndex).apply()
    }

    fun getTextScale(context: Context): Float {
        val index = getTextSizeIndex(context)
        return TEXT_SIZE_OPTIONS.getOrNull(index)?.scale ?: 0.95f
    }

    fun getUiSizeIndex(context: Context): Int {
        val idx = getPrefs(context).getInt(KEY_UI_SIZE_INDEX, DEFAULT_UI_SIZE_INDEX)
        return idx.coerceIn(0, UI_SIZE_OPTIONS.lastIndex)
    }

    fun setUiSizeIndex(context: Context, index: Int) {
        val safeIndex = index.coerceIn(0, UI_SIZE_OPTIONS.lastIndex)
        getPrefs(context).edit().putInt(KEY_UI_SIZE_INDEX, safeIndex).apply()
    }

    fun getUiScale(context: Context): Float {
        val index = getUiSizeIndex(context)
        return UI_SIZE_OPTIONS.getOrNull(index)?.scale ?: 0.94f
    }

    fun getTotalPlayedCount(context: Context): Int {
        return getPrefs(context).getInt(KEY_TOTAL_PLAYED_COUNT, 24)
    }

    fun incrementPlayedCount(context: Context) {
        val current = getTotalPlayedCount(context)
        getPrefs(context).edit().putInt(KEY_TOTAL_PLAYED_COUNT, current + 1).apply()
    }

    fun getTotalListeningMinutes(context: Context): Int {
        return getPrefs(context).getInt(KEY_TOTAL_LISTENING_MINUTES, 86)
    }

    fun addListeningMinutes(context: Context, minutes: Int) {
        val current = getTotalListeningMinutes(context)
        getPrefs(context).edit().putInt(KEY_TOTAL_LISTENING_MINUTES, current + minutes).apply()
    }

    fun calculateCacheSizeBytes(context: Context): Long {
        var size = 0L
        try {
            size += getFolderSize(context.cacheDir)
            val ext = context.externalCacheDir
            if (ext != null) {
                size += getFolderSize(ext)
            }
        } catch (_: Exception) {}
        return size
    }

    private fun getFolderSize(file: File?): Long {
        if (file == null || !file.exists()) return 0L
        var length = 0L
        val list = file.listFiles() ?: return file.length()
        for (f in list) {
            length += if (f.isDirectory) getFolderSize(f) else f.length()
        }
        return length
    }

    fun formatBytes(bytes: Long): String {
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format("%.2f GB", gb)
            mb >= 1.0 -> String.format("%.1f MB", mb)
            kb >= 1.0 -> String.format("%.0f KB", kb)
            else -> "$bytes B"
        }
    }

    fun clearCache(context: Context): Boolean {
        var success = true
        try {
            clearCacheDir(context.cacheDir)
            context.externalCacheDir?.let { clearCacheDir(it) }
            getPrefs(context).edit().putLong(KEY_CACHE_CLEARED_TIMESTAMP, System.currentTimeMillis()).apply()
        } catch (_: Exception) {
            success = false
        }
        return success
    }

    private fun clearCacheDir(dir: File?) {
        if (dir == null || !dir.exists()) return
        dir.listFiles()?.forEach { file ->
            try {
                if (file.isDirectory) deleteDir(file) else file.delete()
            } catch (_: Exception) {}
        }
    }

    private fun deleteDir(dir: File?): Boolean {
        if (dir != null && dir.isDirectory) {
            val children = dir.list() ?: return false
            for (child in children) {
                val ok = deleteDir(File(dir, child))
                if (!ok) return false
            }
            return dir.delete()
        }
        return dir?.delete() ?: false
    }
}
