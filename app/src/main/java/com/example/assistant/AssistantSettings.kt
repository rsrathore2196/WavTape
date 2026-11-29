package com.example.assistant

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.ui.graphics.Color
import com.example.connections.AssistantVoice
import com.example.connections.ConnectionStore
import com.example.connections.LastFmConnection
import com.example.connections.RecommendationProvider
import com.example.connections.ScrobbleOutbox
import com.example.data.cache.SmartCacheManager
import com.example.data.local.AppLanguage
import com.example.data.local.AppThemeMode
import com.example.data.local.AudioQualityPreferences
import com.example.data.local.BackupRestoreManager
import com.example.data.local.LyricsOffsetManager
import com.example.data.local.LyricsTranslationLanguages
import com.example.data.local.MaterialThemePresets
import com.example.data.local.OtherSettingsPreferences as Preferences
import com.example.data.local.PlaybackSourcesPreferences
import com.example.data.local.PlayerEffect
import com.example.data.model.CountryData
import com.example.data.model.LanguageData
import com.example.data.repository.CatalogNames
import com.example.downloads.DownloadQuality
import com.example.downloads.OfflineDownloads
import com.example.performance.AppDispatchers
import com.example.performance.LiquidGlassProfileSetting
import com.example.playback.AudioEffectsManager
import com.example.playback.AudioQuality
import com.example.playback.AudioQualityCeiling
import com.example.playback.EQ_MAX_GAIN_DB
import com.example.playback.DolbyAtmosSupport
import com.example.playback.NetworkQualityMonitor
import com.example.playback.OutputPrecision
import com.example.playback.PlaybackMode
import com.example.playback.PlaybackSource
import com.example.playback.PlaybackSourceKind
import com.example.recommendation.PersonalRecommendations
import com.example.ui.screens.settings.ThemeCustomizationPresets
import com.example.ui.screens.settings.editable
import com.example.ui.screens.settings.withCustomColors
import com.example.ui.theme.AppFontStyle
import com.example.ui.theme.resolveAppThemeColors
import com.example.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

internal data class AssistantSettingRequest(val name: String, val value: String) {
    override fun toString() = "AssistantSettingRequest(redacted)"
}

private val settingChange = Regex("(?i)^(?:set|change|switch|make) (?:the )?(.+?) to (.+)$")
private val settingSwitch = Regex("(?i)^(?:(enable|disable|activate|deactivate) (?:the )?(.+)|turn (on|off) (?:the )?(.+)|turn (?:the )?(.+?) (on|off))$")
private val settingTheme = Regex("(?i)^(?:use|switch to|turn on) (?:the )?(dark|light|system)(?: theme| mode)?$")
private val addonSetting = Regex("^add on (\\d+)( position)?$")
private val eqBandSetting = Regex("^(?:eq|equalizer) (?:band )?(.+)$")

internal fun parseAssistantSetting(text: String): AssistantSettingRequest? {
    val phrase = text.replace(Regex("(?i)^please | please$"), "")
    fun setting(name: String, value: String) = AssistantSettingRequest(CatalogNames.normalize(name), value.trim())
    settingTheme.matchEntire(phrase)?.let { return setting("theme mode", it.groupValues[1]) }
    settingChange.matchEntire(phrase)?.let { return setting(it.groupValues[1], it.groupValues[2]) }
    settingSwitch.matchEntire(phrase)?.let { match ->
        val groups = match.groupValues
        val verb = groups[1]
        val prefix = groups[3]
        return when {
            verb.isNotEmpty() -> setting(groups[2], if (verb.equals("enable", true) || verb.equals("activate", true)) "on" else "off")
            prefix.isNotEmpty() -> setting(groups[4], prefix)
            else -> setting(groups[5], groups[6])
        }
    }
    return null
}

private fun <T> Iterable<T>.voiceChoice(value: String, labels: (T) -> List<String>): T? =
    singleOrNull { entry -> labels(entry).any { CatalogNames.same(it, value) } }

private fun String.voiceSwitch(): Boolean? = when (lowercase(Locale.ROOT)) {
    "on", "true", "enabled", "yes" -> true
    "off", "false", "disabled", "no" -> false
    else -> null
}

private fun String.numberWithOptionalUnit(vararg units: String): Int? =
    trim().lowercase(Locale.ROOT).removeSuffix("%").trimEnd().let { value ->
        units.fold(value) { text, unit -> text.removeSuffix(unit).trimEnd() }.toIntOrNull()
    }

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** Voice settings run locally, with the same setters and persisted state used by the settings pages. */
internal class AssistantSettings(private val context: Context, private val player: PlayerViewModel, private val store: ConnectionStore) {
    private val app = context.applicationContext

    private fun success(label: String, value: String) = SpokenAssistantReply("$label is now $value.")
    private fun invalid(label: String) = SpokenAssistantReply("That isn't an available value for $label.")
    private fun manual() = SpokenAssistantReply("Change that setting directly in Settings.")

    suspend fun change(request: AssistantSettingRequest): SpokenAssistantReply {
        val (name, value) = request
        suspend fun toggle(label: String, write: suspend (Boolean) -> Unit): SpokenAssistantReply {
            val on = value.voiceSwitch() ?: return invalid(label)
            write(on)
            return success(label, if (on) "on" else "off")
        }
        suspend fun <T> choice(label: String, options: Iterable<T>, labels: (T) -> List<String>, write: suspend (T) -> Unit): SpokenAssistantReply {
            val chosen = options.voiceChoice(value, labels) ?: return invalid(label)
            write(chosen)
            return success(label, labels(chosen).first())
        }
        fun number(label: String, valid: IntRange, vararg units: String, write: (Int) -> Unit): SpokenAssistantReply {
            val chosen = value.numberWithOptionalUnit(*units)?.takeIf { it in valid } ?: return invalid(label)
            write(chosen)
            return success(label, chosen.toString())
        }
        return when (name) {
            "theme", "theme mode", "color theme mode", "appearance" -> {
                val modes = AppThemeMode.entries
                val mode = modes.voiceChoice(value) { listOf(it.title, "${it.title} mode", "${it.title} theme") }
                if (mode != null) {
                    player.setThemeMode(mode)
                    success("Theme mode", mode.title)
                } else change(AssistantSettingRequest("theme preset", value))
            }
            "theme preset" -> choice("Theme preset", MaterialThemePresets.all(player.isDarkMode.value), { listOf(it.name, it.id) }, player::applyThemePreset)
            "accent color", "accent colour", "canvas color", "canvas colour", "card color", "card colour" -> setThemeColor(name, value)
            "font", "font style", "app font" -> choice("Font style", AppFontStyle.entries, { listOf(it.displayName, it.id) }, player::setAppFontStyle)
            "text size", "app text size" -> choice("App text size", Preferences.TEXT_SIZE_OPTIONS, { listOf(it.label) }) { player.setTextScaleIndex(it.index) }
            "ui size", "interface size", "app size" -> choice("Interface size", Preferences.UI_SIZE_OPTIONS, { listOf(it.label) }) { player.setUiScaleIndex(it.index) }
            "rendering profile", "liquid glass profile" -> choice("Rendering profile", LiquidGlassProfileSetting.entries, {
                if (it == LiquidGlassProfileSetting.PERFORMANCE) listOf("Fast", "Performance") else listOf(it.name.lowercase(Locale.ROOT))
            }, player::setLiquidGlassProfile)
            "dynamic glass", "liquid glass", "dynamic blur and liquid glass" -> toggle("Liquid glass", player::setDynamicGlassEnabled)
            "album art accent", "adapt album art accent" -> toggle("Album art accent") { Preferences.setAdaptAlbumArtAccent(app, it) }
            "full screen album art", "fullscreen album art" -> toggle("Full-screen album art") { Preferences.setFullScreenAlbumArt(app, it) }
            "dynamic album glow", "dynamic ambient album glow", "album art glow" -> toggle("Album art glow") { Preferences.setDynamicAlbumGlow(app, it) }
            "high contrast typography", "high contrast text" -> toggle("High contrast typography") { Preferences.setHighContrastTypography(app, it) }
            "mini player heart", "mini player like button" -> toggle("Mini player like button") { Preferences.setMiniHeartVisible(app, it) }
            "mini player next", "mini player next button" -> toggle("Mini player next button") { Preferences.setMiniNextVisible(app, it) }
            "player effect", "player backdrop effect" -> choice("Player effect", PlayerEffect.entries, { listOf(it.label) }) { Preferences.setPlayerEffect(app, it) }
            "playback mode", "playback start" -> choice("Playback mode", PlaybackMode.entries, { listOf(it.title, it.name) }) { AudioQualityPreferences.setPlaybackMode(app, it) }
            "wi fi streaming quality", "wifi streaming quality", "wifi quality", "wi fi quality" ->
                choice("Wi-Fi quality", AudioQualityCeiling.entries, ::qualityLabels) { AudioQualityPreferences.setWifiQualityCeiling(app, it) }
            "mobile streaming quality", "mobile data streaming quality", "mobile data quality", "cellular quality" ->
                choice("Mobile data quality", AudioQualityCeiling.entries, ::qualityLabels) { AudioQualityPreferences.setCellularQualityCeiling(app, it) }
            "audio quality", "selected audio quality" -> choice("Audio quality", AudioQuality.entries, { listOf(it.title, it.badge, it.id) }, player::setAudioQuality)
            "metered wi fi as cellular", "metered wifi as cellular", "treat metered wi fi as cellular", "hotspot protection" ->
                toggle("Hotspot protection") { AudioQualityPreferences.setTreatMeteredWifiAsCellular(app, it) }
            "bit perfect", "bit perfect mode", "bit exact" -> toggle("Bit-perfect mode") { Preferences.setBitPerfect(app, it) }
            "crossfade" -> toggle("Crossfade") { Preferences.setCrossfade(app, it) }
            "spatial audio" -> toggle("Spatial audio") { Preferences.setSpatialAudio(app, it) }
            "skip silence", "silence skipping" -> toggle("Skip silence") { Preferences.setSkipSilence(app, it) }
            "dolby atmos" -> {
                val enabled = value.voiceSwitch() ?: return invalid("Dolby Atmos")
                if (enabled && !withContext(AppDispatchers.Io) {
                        DolbyAtmosSupport.qualityEligible(NetworkQualityMonitor.getInstance(app).activeQualityCeiling.value.effectiveCeiling) &&
                            DolbyAtmosSupport.supported()
                    }) return SpokenAssistantReply("Dolby Atmos isn't available with your current device and quality settings.")
                Preferences.setDolbyAtmos(app, enabled)
                success("Dolby Atmos", if (enabled) "on" else "off")
            }
            "output precision", "output bit depth" -> choice("Output precision", OutputPrecision.entries, { listOf(it.label, it.name) }) {
                Preferences.setOutputPrecision(app, it)
            }
            "equalizer", "hardware equalizer" -> toggle("Equalizer", player::setEqualizerEnabled)
            "equalizer preset", "eq preset" -> {
                val effect = AudioEffectsManager.effectsState.value
                choice("Equalizer preset", effect.availablePresets + effect.userPresets.map { it.name }, { listOf(it) }) {
                    if (!effect.isEnabled) player.setEqualizerEnabled(true)
                    player.setEqualizerPreset(it)
                }
            }
            "crystal clarity", "crystal clear audio engine" -> toggle("Crystal Clear Audio Engine", player::setCrystalClarityEnabled)
            "bass boost" -> number("Bass boost", 0..100, "percent") { player.setBassBoost(it * 10) }
            "virtualizer" -> number("Virtualizer", 0..100, "percent") { player.setVirtualizer(it * 10) }
            "loudness gain" -> {
                val db = decibels(value)?.takeIf { it in 0f..EQ_MAX_GAIN_DB }
                    ?: return invalid("Loudness gain")
                player.setLoudnessGain((db * 100).roundToInt())
                success("Loudness gain", "$db dB")
            }
            "automatic playback", "autoplay", "infinite autoplay" -> toggle("Autoplay") {
                if (player.playerUiState.value.isAutoplayEnabled != it) player.toggleAutoplay()
            }
            "shuffle", "shuffle playback" -> toggle("Shuffle") {
                if (player.playerUiState.value.isShuffle != it) player.toggleShuffle()
            }
            "keep lyrics awake", "keep screen awake on lyrics", "keep lyrics screen awake" ->
                toggle("Keep lyrics awake") { Preferences.setKeepLyricsAwake(app, it) }
            "lyrics provider" -> choice("Lyrics provider", Preferences.LYRICS_PROVIDERS, { listOf(it) }) { Preferences.setLyricsProvider(app, it) }
            "lyrics text size", "lyrics font size" -> number("Lyrics text size", 18..44, "sp") { Preferences.setLyricsTextSize(app, it) }
            "lyrics offset", "global lyrics offset", "current song lyrics offset" -> {
                val trackId = player.playerUiState.value.currentTrack?.id
                val all = name != "current song lyrics offset"
                if (!all && trackId == null) return SpokenAssistantReply("Play a song first to set its lyrics offset.")
                val allowed = LyricsOffsetManager.MIN_LYRICS_OFFSET_MS..LyricsOffsetManager.MAX_LYRICS_OFFSET_MS
                val offset = value.numberWithOptionalUnit("milliseconds", "ms")?.takeIf { it in allowed } ?: return invalid("Lyrics offset")
                LyricsOffsetManager.updateCurrentOffset(app, trackId, offset, applyToAll = all)
                success("Lyrics offset", "$offset milliseconds")
            }
            "lyrics translation language", "lyrics translate language" -> {
                val options = withContext(AppDispatchers.CpuBounded) { LyricsTranslationLanguages.options(Locale.getDefault()) }
                choice("Lyrics translation language", options, { listOf(it.name, it.tag, it.nativeName, it.englishName) }) {
                    Preferences.setLyricsTranslationLanguage(app, it.tag)
                }
            }
            "app language", "application language" -> {
                val activity = context.activity() ?: return manual()
                if (CatalogNames.normalize(value) in setOf("system", "system default", "default")) {
                    AppLanguage.set(activity, "")
                    success("App language", "System default")
                } else {
                    val options = withContext(AppDispatchers.CpuBounded) { AppLanguage.options(Locale.getDefault()) }
                    choice("App language", options, { listOf(it.name, it.nativeName, it.tag) + it.searchTerms }) { AppLanguage.set(activity, it.tag) }
                }
            }
            "haptics", "haptic feedback" -> toggle("Haptic feedback") { Preferences.setHapticsEnabled(app, it) }
            "high performance", "high performance mode" -> toggle("High performance") { Preferences.setHighPerformanceEnabled(app, it) }
            "preferred refresh rate", "refresh rate", "performance refresh rate" -> {
                val hz = value.numberWithOptionalUnit("hz", "hertz")?.takeIf { it in Preferences.PERFORMANCE_REFRESH_RATE_OPTIONS }
                    ?: return invalid("Refresh rate")
                if (!Preferences.performanceSettings(app).highPerformanceEnabled)
                    return SpokenAssistantReply("Turn on high performance to choose a refresh rate.")
                Preferences.setPerformanceRefreshRate(app, hz)
                success("Refresh rate", "$hz Hz")
            }
            "download quality" -> choice("Download quality", DownloadQuality.entries, { listOf(it.name.lowercase(Locale.ROOT), it.label) }) { quality ->
                OfflineDownloads.get(app).updatePreferences { it.copy(quality = quality) }
            }
            "downloads wifi only", "downloads wi fi only", "wi fi only downloads", "wifi only downloads" -> toggle("Wi-Fi-only downloads") { enabled ->
                OfflineDownloads.get(app).updatePreferences { it.copy(wifiOnly = enabled) }
            }
            "smart auto trim" -> toggle("Smart auto-trim") {
                configureCache()
                SmartCacheManager.setSmartAutoTrim(it)
            }
            "automatic pre cache", "automatic precache", "auto pre cache", "auto precache" -> toggle("Automatic pre-cache") {
                configureCache()
                SmartCacheManager.setAutoPreCache(it)
            }
            "cache on wi fi only", "cache on wifi only", "wi fi only cache", "wifi only cache" -> toggle("Wi-Fi-only cache") {
                configureCache()
                SmartCacheManager.setCacheOnWifiOnly(it)
            }
            "max cache limit", "cache limit", "cache quota" -> {
                val match = Regex("(?i)^(\\d+(?:\\.\\d+)?)\\s*(gb|gib|mb|mib|gigabytes|megabytes)$").matchEntire(value)
                    ?: return invalid("Cache limit")
                val multiplier = if (match.groupValues[2].startsWith('g', true)) 1024L * 1024L * 1024L else 1024L * 1024L
                val quota = (match.groupValues[1].toDouble() * multiplier).toLong()
                if (quota !in SmartCacheManager.MIN_CACHE_BYTES..SmartCacheManager.MAX_CACHE_BYTES) return invalid("Cache limit")
                configureCache()
                SmartCacheManager.setQuota(quota)
                success("Cache limit", SmartCacheManager.formatBytes(quota))
            }
            "auto backup", "automatic backup" -> {
                val enabled = value.voiceSwitch() ?: return invalid("Auto backup")
                if (enabled && !BackupRestoreManager.isStoragePermissionGranted(app)) return manual()
                BackupRestoreManager.setAutoBackupEnabled(app, enabled)
                success("Auto backup", if (enabled) "on" else "off")
            }
            "proxy", "network proxy" -> {
                val enabled = value.voiceSwitch() ?: return invalid("Network proxy")
                val saved = withContext(AppDispatchers.Io) { Preferences.setSavedProxyEnabled(app, enabled) }
                if (saved) SpokenAssistantReply("Network proxy preference saved. Reopen the app to apply it.")
                else manual()
            }
            "recommendation provider", "recommendations provider" -> {
                val labels = mapOf(RecommendationProvider.YOUTUBE_MUSIC to "YouTube Music", RecommendationProvider.SPOTIFY to "Spotify",
                    RecommendationProvider.WAVTAPE_AI to "WavTape Ai")
                val provider = labels.keys.voiceChoice(value) { listOf(labels.getValue(it), it.name) } ?: return invalid("Recommendation provider")
                var accepted = false
                store.change { state -> state.copy(recommendationProvider = provider).withAvailableProvider().let {
                    accepted = it.recommendationProvider == provider
                    if (accepted) it else state
                } }
                if (accepted) success("Recommendation provider", labels.getValue(provider))
                else SpokenAssistantReply("Connect and enable that recommendation provider first.")
            }
            "assistant voice", "wavtape ai voice" -> choice("Assistant voice", AssistantVoice.entries, { listOf(it.name.lowercase(Locale.ROOT)) }) { voice ->
                store.change { it.copy(assistant = it.assistant.copy(voice = voice)) }
            }
            "wavtape ai", "assistant" -> toggle("WavTape Ai") { enabled ->
                // Disabling the assistant closes this dialog and cancels its turn.
                withContext(NonCancellable) {
                    store.change { it.copy(assistant = it.assistant.copy(enabled = enabled)) }
                    if (!enabled) PersonalRecommendations.get(app).clearAssistantRecommendations()
                }
            }
            "youtube music history sync", "youtube history sync", "sync playback to youtube music history" -> {
                val enabled = value.voiceSwitch() ?: return invalid("YouTube Music history sync")
                var changed = false
                store.change update@{ state ->
                    val account = state.activeYouTube ?: return@update state
                    changed = true
                    state.copy(youtube = state.youtube.map { if (it.id == account.id) it.copy(historySyncEnabled = enabled) else it })
                }
                if (changed) success("YouTube Music history sync", if (enabled) "on" else "off")
                else SpokenAssistantReply("Connect YouTube Music first.")
            }
            "last fm scrobbling", "lastfm scrobbling", "scrobbling" -> lastFmToggle("Last.fm scrobbling", value, true) { state, enabled ->
                state.copy(enabled = enabled)
            }
            "last fm now playing", "lastfm now playing" -> lastFmToggle("Last.fm now playing", value) { state, enabled -> state.copy(nowPlaying = enabled) }
            "last fm primary artist only", "lastfm primary artist only", "primary artist only" ->
                lastFmToggle("Last.fm primary artist only", value) { state, enabled -> state.copy(primaryArtistOnly = enabled) }
            "last fm track progress", "scrobble track progress" -> lastFmNumber("Last.fm track progress", value, setOf(50, 75, 100), "percent") { state, number ->
                state.copy(thresholdPercent = number)
            }
            "last fm minimum track length", "minimum track length" -> lastFmNumber("Last.fm minimum track length", value, setOf(30, 60, 90), "seconds") { state, number ->
                state.copy(minDurationSeconds = number)
            }
            "last fm maximum listening time", "maximum listening time" -> lastFmNumber("Last.fm maximum listening time", value, setOf(2, 3, 4), "minutes") { state, number ->
                state.copy(thresholdSeconds = number * 60)
            }
            "preferred recommendation languages", "recommendation languages", "preferred music languages" -> {
                val languages = value.split(Regex("(?i)\\s*(?:,|\\band\\b)\\s*")).map { term ->
                    LanguageData.allLanguages.voiceChoice(term) { listOf(it.name, it.id, it.nativeScript) }?.name
                        ?: return invalid("Recommendation languages")
                }.distinct()
                player.updateUserProfile(player.userProfile.value.copy(languages = languages))
                success("Recommendation languages", languages.joinToString(", "))
            }
            "country", "region", "music region", "country and region" -> {
                val selected = CountryData.findCountry(value) ?: return invalid("Country and region")
                player.updateUserProfile(player.userProfile.value.copy(country = selected.name, countryCode = selected.code, flag = selected.flag))
                success("Country and region", selected.name)
            }
            else -> {
                addonSetting.matchEntire(name.replace("addon ", "add on "))?.let { return changeAddon(it, value) }
                eqBandSetting.matchEntire(name)?.let { return setBand(it.groupValues[1], value) }
                val sourceName = name.removePrefix("playback source ").removeSuffix(" playback source").removeSuffix(" source")
                val source = PlaybackSource.builtIns.voiceChoice(sourceName) { listOf(it.name, it.id) }
                if (source == null || source.kind == PlaybackSourceKind.YOUTUBE) return manual()
                toggle(source.name) { PlaybackSourcesPreferences.saveSourceEnabled(app, source.id, it) }
            }
        }
    }

    private suspend fun configureCache() = withContext(AppDispatchers.Io) { SmartCacheManager.initialize(app, scheduleMaintenance = false) }

    private fun setThemeColor(setting: String, value: String): SpokenAssistantReply {
        val dark = player.isDarkMode.value
        val palette = player.themeSelection.value.palette
        val initial = palette.editable(resolveAppThemeColors(dark, palette))
        if (setting.startsWith("accent")) {
            val hex = ThemeCustomizationPresets.accentPresets.voiceChoice(value) { listOf(it.name) }
                ?.let { it.getHexForShade(it.defaultShade) }
                ?: value.replace(" ", "").removePrefix("#").takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) }?.let { "#$it" }
                ?: return invalid("Accent color")
            val accent = Color(android.graphics.Color.parseColor(hex))
            player.updateCustomThemeState(initial.withCustomColors(accent = accent))
            return success("Accent color", hex.uppercase(Locale.ROOT))
        }
        val canvas = setting.startsWith("canvas")
        val label = if (canvas) "Canvas color" else "Card color"
        val options = if (canvas) ThemeCustomizationPresets.canvasOptions else ThemeCustomizationPresets.cardOptions
        val color = options.voiceChoice(value) { listOf(it.name) } ?: return invalid(label)
        val selected = color.name to color.hex
        player.updateCustomThemeState(if (canvas) initial.withCustomColors(canvas = selected) else initial.withCustomColors(card = selected))
        return success(label, color.name)
    }

    private fun setBand(frequency: String, value: String): SpokenAssistantReply {
        val band = AudioEffectsManager.effectsState.value.bands.voiceChoice(frequency) {
            listOf(it.shortFrequencyLabel, it.displayFrequency, "${it.centerFreqHz} hertz", it.centerFreqHz.toString())
        } ?: return invalid("Equalizer band")
        val db = decibels(value)?.takeIf { it >= band.minLevelMb / 100f && it <= band.maxLevelMb / 100f }
            ?: return invalid("Equalizer band gain")
        player.setBandLevel(band.index, (db * 100).roundToInt().toShort())
        return success("${band.displayFrequency} equalizer band", "$db dB")
    }

    private suspend fun changeAddon(setting: MatchResult, value: String): SpokenAssistantReply {
        val position = setting.groupValues[1].toIntOrNull()?.takeIf { it in 1..16 } ?: return invalid("Add-on position")
        val label = "Add-on $position"
        if (setting.groupValues[2].isNotEmpty()) {
            val destination = value.numberWithOptionalUnit()?.takeIf { it in 1..16 } ?: return invalid("Add-on position")
            return if (PlaybackSourcesPreferences.moveAddonAt(app, position - 1, destination - 1))
                SpokenAssistantReply("$label moved to position $destination.") else invalid("Add-on position")
        }
        val enabled = value.voiceSwitch() ?: return invalid(label)
        return if (PlaybackSourcesPreferences.setAddonEnabledAt(app, position - 1, enabled))
            success(label, if (enabled) "on" else "off") else invalid("Add-on position")
    }

    private suspend fun lastFmToggle(label: String, value: String, schedule: Boolean = false,
        change: (LastFmConnection, Boolean) -> LastFmConnection): SpokenAssistantReply {
        val enabled = value.voiceSwitch() ?: return invalid(label)
        if (!changeLastFm { change(it, enabled) }) return SpokenAssistantReply("Connect Last.fm first.")
        if (schedule && enabled) ScrobbleOutbox.get(app).schedule()
        return success(label, if (enabled) "on" else "off")
    }

    private suspend fun lastFmNumber(label: String, value: String, choices: Set<Int>, unit: String,
        change: (LastFmConnection, Int) -> LastFmConnection): SpokenAssistantReply {
        val amount = value.numberWithOptionalUnit(unit, "${unit.dropLast(1)}", unit.take(3))?.takeIf { it in choices }
            ?: return invalid(label)
        if (!changeLastFm { change(it, amount) }) return SpokenAssistantReply("Connect Last.fm first.")
        return success(label, "$amount $unit")
    }

    private suspend fun changeLastFm(change: (LastFmConnection) -> LastFmConnection): Boolean {
        var connected = false
        store.change { state ->
            connected = state.lastFm.connected
            if (connected) state.copy(lastFm = change(state.lastFm)) else state
        }
        return connected
    }
}

private fun qualityLabels(quality: AudioQualityCeiling): List<String> = when (quality) {
    AudioQualityCeiling.DATA_SAVER -> listOf("Data Saver", "96", quality.label)
    AudioQualityCeiling.NORMAL -> listOf("Standard", "Normal", "160", quality.label)
    AudioQualityCeiling.HIGH -> listOf("High", "320", quality.label)
    AudioQualityCeiling.MAX -> listOf("Maximum", "Lossless", "Hi-Res Lossless", quality.label)
}

private fun decibels(value: String): Float? = value.lowercase(Locale.ROOT).removeSuffix("decibels").removeSuffix("db").trim().toFloatOrNull()
