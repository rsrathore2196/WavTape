package com.example.ui.screens.settings

import com.example.ui.theme.accentTextStyle
import androidx.compose.material3.LocalContentColor
import com.example.ui.theme.AccentButton

import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.example.ui.theme.PresetAccentGradient
import com.example.ui.theme.brandGradient
import com.example.ui.theme.brandGradientMask
import com.example.ui.theme.accentBrush
import com.example.ui.theme.clearGlassSurfaces
import com.example.ui.theme.popupOutline
import com.example.R
import com.example.ui.components.AppSlider

import androidx.compose.ui.res.stringResource

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import android.content.res.Configuration
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.ui.theme.contrastingContentColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.rememberCoroutineScope
import com.example.data.cache.SmartCacheManager
import com.example.data.local.OtherSettingsPreferences
import kotlinx.coroutines.launch
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.SettingsGlassInset
import com.example.ui.theme.clearGlassFrame
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.liquidGlassCard
import com.example.ui.theme.liquidGlassPill
import com.example.ui.theme.liquidGlassSwitchColors
import com.example.ui.theme.bouncyClickable

@Composable
fun OtherSettingsPage(
    isDarkMode: Boolean,
    modifier: Modifier = Modifier,
    onOpenSourcesScreen: () -> Unit = {}
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current

    val appColors = LocalAppColors.current
    val cardBg = appColors.cardBackground
    val cardBorder = appColors.cardBorder
    val accentColor = appColors.primaryAccent
    val labelAccent = remember(appColors) { appColors.brandGradient(appColors.clearGlassSurfaces()) }
    val labelStyle = LocalTextStyle.current.copy(brush = labelAccent.brush())
    val dividerColor = appColors.dividerColor
    val isAccentWhite = accentColor == Color.White || (appColors.isAmoled && accentColor == Color.White) || ((0.299 * accentColor.red + 0.587 * accentColor.green + 0.114 * accentColor.blue) > 0.70f)
    val pillActiveTextColor = contrastingContentColor(if (isAccentWhite) Color.White else accentColor)

    // Cache state backed by SmartCacheManager
    val coroutineScope = rememberCoroutineScope()
    var storedProxy by remember(context) { mutableStateOf<com.example.network.ProxySettings?>(null) }
    var runningProxy by remember(context) { mutableStateOf<com.example.network.ProxySettings?>(null) }
    var isProxyEnabled by remember(context) { mutableStateOf(false) }
    var proxyHost by remember(context) { mutableStateOf("") }
    var proxyPort by remember(context) { mutableStateOf("") }
    var proxyType by remember(context) { mutableStateOf("HTTP") }
    var proxySaving by remember(context) { mutableStateOf(false) }
    var proxySaved by remember(context) { mutableStateOf(false) }
    var proxyError by remember(context) { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(context) {
        val (saved, running) = kotlinx.coroutines.withContext(com.example.performance.AppDispatchers.Io) {
            val settings = OtherSettingsPreferences.readPersistedProxySettings(context)
            settings to (com.example.network.AppNetworkProxy.activeSettings() ?: settings)
        }
        storedProxy = saved
        runningProxy = running
        isProxyEnabled = saved.enabled
        proxyHost = saved.host
        proxyPort = saved.port.toString()
        proxyType = saved.protocol
    }

    fun saveProxy(settings: com.example.network.ProxySettings) {
        if (proxySaving) return
        proxyError = null
        if (settings.enabled && settings.validatedProxy() == null) {
            proxyError = "Enter a proxy hostname or IP address and a port from 1 to 65535."
            return
        }
        proxySaving = true
        coroutineScope.launch {
            try {
                val saved = kotlinx.coroutines.withContext(com.example.performance.AppDispatchers.Io) {
                    OtherSettingsPreferences.saveProxySettings(context, settings)
                }
                if (saved) {
                    storedProxy = settings
                    proxySaved = true
                } else {
                    isProxyEnabled = storedProxy?.enabled == true
                    proxyError = "Proxy settings could not be saved. Try again."
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                isProxyEnabled = storedProxy?.enabled == true
                proxyError = "Proxy settings could not be saved. Try again."
            } finally {
                proxySaving = false
            }
        }
    }

    val cacheStats by SmartCacheManager.stats.collectAsStateWithLifecycle()
    var showClearCacheDialog by remember { mutableStateOf(false) }
    var cacheClearedMessage by remember { mutableStateOf(false) }
    var cacheFeedbackText by remember { mutableStateOf("") }
    var isOptimizingCache by remember { mutableStateOf(false) }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(com.example.performance.AppDispatchers.Io) {
            SmartCacheManager.initialize(context, scheduleMaintenance = false)
            SmartCacheManager.refreshStats()
        }
    }

    val performancePreferences = remember(context) { OtherSettingsPreferences.observePerformanceSettings(context) }
    val performanceSettings by performancePreferences.collectAsStateWithLifecycle(
        initialValue = OtherSettingsPreferences.performanceSettings(context)
    )
    var showHighPerformanceConfirmation by remember { mutableStateOf(false) }

    val lyricsPreferences = remember(context) { OtherSettingsPreferences.observeLyricsSettings(context) }
    val lyricsSettings by lyricsPreferences.collectAsStateWithLifecycle()
    var showLyricsProviders by remember { mutableStateOf(false) }
    var showLyricsLanguage by remember { mutableStateOf(false) }
    var isHapticsEnabled by remember {
        mutableStateOf(OtherSettingsPreferences.isHapticsEnabled(context))
    }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    Column(
        modifier = modifier
            .fillMaxSize()
            .then(if (landscape) Modifier.imePadding() else Modifier)
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        AppLanguageSetting()
        Spacer(Modifier.height(16.dp))
        PlaybackIntegrationsSection(onOpenSourcesScreen = onOpenSourcesScreen)
        Spacer(Modifier.height(16.dp))

        // High Performance enables sustained refresh-rate request and
        // power-saving-balance opt-out. It deliberately leaves Xtreme's visual
        // profile and user-selected animation/glass preferences untouched.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = true)
                .testTag("card_performance_settings")
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsOptionIcon(Icons.Default.Speed)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_performance), fontSize = 15.sp,
                            fontWeight = FontWeight.Bold, color = appColors.textPrimary)
                        Text(
                            if (performanceSettings.highPerformanceEnabled)
                                "High performance is enabled"
                            else "Request a higher display refresh rate",
                            fontSize = 11.5.sp, color = appColors.textMuted
                        )
                    }
                    com.example.ui.theme.AccentSwitch(
                        checked = performanceSettings.highPerformanceEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled) showHighPerformanceConfirmation = true
                            else OtherSettingsPreferences.setHighPerformanceEnabled(context, false)
                        },
                        colors = liquidGlassSwitchColors(appColors),
                        modifier = Modifier.testTag("switch_high_performance")
                    )
                }
                if (performanceSettings.highPerformanceEnabled) {
                    HorizontalDivider(Modifier.padding(vertical = 12.dp), color = dividerColor)
                    Text(stringResource(R.string.settings_preferred_rate), fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold, color = appColors.textPrimary)
                    Text(
                        "Uses the nearest supported rate at your current resolution. Turn off to let Android choose automatically.",
                        fontSize = 11.sp, color = appColors.textMuted,
                        modifier = Modifier.padding(top = 3.dp, bottom = 10.dp)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val chipShape = RoundedCornerShape(14.dp)
                        OtherSettingsPreferences.PERFORMANCE_REFRESH_RATE_OPTIONS.forEach { rate ->
                            val selected = performanceSettings.refreshRateHz == rate
                            SettingsGlassInset(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(chipShape)
                                    .selectable(selected = selected, role = Role.RadioButton, onClick = {
                                        OtherSettingsPreferences.setPerformanceRefreshRate(context, rate)
                                    })
                                    .then(if (selected) Modifier.border(1.2.dp, appColors.accentBrush(alpha = .85f), chipShape)
                                        else Modifier)
                                    .testTag("refresh_rate_$rate"),
                                shape = chipShape,
                                selected = selected
                            ) {
                                Row(
                                    modifier = Modifier.padding(vertical = 11.dp, horizontal = 4.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "$rate Hz",
                                        fontSize = 12.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) Color.Unspecified else appColors.textPrimary,
                                        style = if (selected) labelStyle else LocalTextStyle.current,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        // 1. Smart Storage & Cache Management Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = true)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SettingsOptionIcon(Icons.Default.Storage)
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Smart Storage & Cache",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = appColors.textPrimary
                            )
                            Text(
                                text = "Smart auto-trim, quotas & background cleanup",
                                fontSize = 11.5.sp,
                                color = appColors.textMuted
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Cache Usage Stat Box
                SettingsGlassInset(
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column {
                                Text(
                                    text = "Total Cache Usage",
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = appColors.textPrimary
                                )
                                Text(
                                    text = "Audio (${cacheStats.formattedAudio}) • Images (${cacheStats.formattedImage})",
                                    fontSize = 11.sp,
                                    color = appColors.textMuted
                                )
                            }

                            Text(
                                text = cacheStats.formattedTotal,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.ExtraBold,
                                style = labelStyle
                            )
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "${cacheStats.audioTrackCount} audio entries • ${cacheStats.completeAudioTrackCount} complete songs",
                            fontSize = 10.5.sp, color = appColors.textMuted
                        )
                        Text(
                            text = "Lyrics ${cacheStats.formattedLyrics} • HTTP ${cacheStats.formattedHttp} • Metadata ${cacheStats.formattedMetadata}",
                            fontSize = 10.5.sp, color = appColors.textMuted
                        )
                        Text(
                            text = "Downloads ${cacheStats.formattedDownloads} (${cacheStats.downloadTrackCount} songs) • Search memory ≈${cacheStats.formattedMemoryMetadata}",
                            fontSize = 10.5.sp, color = appColors.textMuted
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        // Usage quota bar
                        val usagePercent = cacheStats.usagePercentage
                        val quotaBarTrackColor = if (appColors.isAmoled) Color(0xFF3E4048) else if (appColors.isDark) Color(0xFF34363E) else appColors.cardBorder
                        val aboveLimit = usagePercent >= SmartCacheManager.SMART_OPTIMIZE_PERCENT / 100f
                        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))) {
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { usagePercent }, modifier = Modifier.matchParentSize(),
                                color = if (aboveLimit) Color(0xFFEF4444) else Color.Transparent,
                                trackColor = quotaBarTrackColor
                            )
                            if (!aboveLimit) {
                                androidx.compose.material3.LinearProgressIndicator(
                                    progress = { usagePercent },
                                    modifier = Modifier.matchParentSize().clearAndSetSemantics { }
                                        .brandGradientMask(appColors.accentStops),
                                    color = Color.White, trackColor = Color.Transparent
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${(usagePercent * 100).toInt()}% of ${cacheStats.formattedQuota} media limit",
                                fontSize = 10.5.sp,
                                color = appColors.textMuted
                            )
                            Text(
                                text = "Free space: ${cacheStats.formattedFreeDisk}",
                                fontSize = 10.5.sp,
                                color = appColors.textMuted
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Smart Auto-Trim Toggle
                SettingsGlassInset(
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "Smart Auto-Trim",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = appColors.textPrimary
                            )
                            Text(
                                text = "At ${SmartCacheManager.AUTO_TRIM_PERCENT}%, removes least recently used audio and artwork",
                                fontSize = 10.5.sp,
                                color = appColors.textMuted
                            )
                        }

                        com.example.ui.theme.AccentSwitch(
                            checked = cacheStats.autoTrimEnabled,
                            onCheckedChange = { isEnabled ->
                                SmartCacheManager.setSmartAutoTrim(isEnabled)
                            },
                            colors = liquidGlassSwitchColors(appColors),
                            modifier = Modifier.testTag("switch_auto_trim")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "Max Cache Limit",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = appColors.textPrimary,
                    modifier = Modifier.padding(top = 4.dp, bottom = 6.dp)
                )
                CacheQuotaSlider(cacheStats.maxQuotaBytes, SmartCacheManager::setQuota)

                Spacer(modifier = Modifier.height(14.dp))

                CacheActionButtons(
                    isOptimizing = isOptimizingCache,
                    accentColor = accentColor,
                    onOptimize = {
                        com.example.util.AppHaptics.performTap(context)
                        isOptimizingCache = true
                        cacheClearedMessage = false
                        coroutineScope.launch {
                            try {
                                val (_, message) = SmartCacheManager.smartOptimize(context)
                                cacheFeedbackText = message
                                cacheClearedMessage = true
                                com.example.util.AppHaptics.performTap(context)
                                android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
                            } finally {
                                isOptimizingCache = false
                            }
                        }
                    },
                    onClear = { showClearCacheDialog = true }
                )

                if (cacheClearedMessage) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = if (cacheFeedbackText.isNotEmpty()) "✓ $cacheFeedbackText" else "✓ Cache successfully cleared!",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = accentColor
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Box(modifier = Modifier.fillMaxWidth().liquidGlassCard(appColors,
            shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = true)) {
            Column(Modifier.padding(16.dp)) {
                Row(Modifier.fillMaxWidth().clickable { showLyricsProviders = true }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    SettingsOptionIcon(Icons.Default.Subtitles)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_lyrics_provider), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = appColors.textPrimary)
                        Text(lyricsSettings.provider, fontSize = 12.sp, color = appColors.textSecondary)
                    }
                    Text("›", fontSize = 24.sp, color = appColors.textMuted)
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp), color = dividerColor)
                Row(Modifier.fillMaxWidth().testTag("lyrics_translate_language_setting")
                    .clickable(enabled = lyricsSettings.ready) { showLyricsLanguage = true }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    SettingsOptionIcon(Icons.Default.Translate)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_lyric_language), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = appColors.textPrimary)
                        Text(com.example.data.local.LyricsTranslationLanguages.name(lyricsSettings.translationLanguageTag,
                            androidx.compose.ui.platform.LocalConfiguration.current.locales[0]),
                            fontSize = 12.sp, color = appColors.textSecondary)
                    }
                    Text("›", fontSize = 24.sp, color = appColors.textMuted)
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp), color = dividerColor)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    SettingsOptionIcon(Icons.Default.FormatSize)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_lyric_size), fontSize = 15.sp, fontWeight = FontWeight.Bold, color = appColors.textPrimary)
                        Text(stringResource(R.string.settings_adjust_lyrics), fontSize = 11.5.sp, color = appColors.textMuted)
                    }
                    IconButton(onClick = { OtherSettingsPreferences.setLyricsTextSize(context, lyricsSettings.textSizeSp - 2) },
                        enabled = lyricsSettings.textSizeSp > 18) {
                        Icon(Icons.Default.Remove, contentDescription = "Decrease lyrics text size", tint = appColors.textPrimary)
                    }
                    Text("${lyricsSettings.textSizeSp} sp", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, style = labelStyle)
                    IconButton(onClick = { OtherSettingsPreferences.setLyricsTextSize(context, lyricsSettings.textSizeSp + 2) },
                        enabled = lyricsSettings.textSizeSp < 44) {
                        Icon(Icons.Default.Add, contentDescription = "Increase lyrics text size", tint = appColors.textPrimary)
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        // 3.5. Haptic Feedback Setting Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = true)
                .testTag("card_haptic_feedback")
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        SettingsOptionIcon(Icons.Default.Vibration)
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.padding(end = 8.dp)) {
                            Text(
                                text = stringResource(R.string.settings_haptics),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = appColors.textPrimary
                            )
                            Text(
                                text = "Tactile vibration response on taps & controls",
                                fontSize = 11.5.sp,
                                color = appColors.textMuted
                            )
                        }
                    }

                    com.example.ui.theme.AccentSwitch(
                        checked = isHapticsEnabled,
                        onCheckedChange = {
                            isHapticsEnabled = it
                            OtherSettingsPreferences.setHapticsEnabled(context, it)
                            if (it) {
                                com.example.util.AppHaptics.performTap(context)
                            }
                        },
                        colors = liquidGlassSwitchColors(appColors),
                        modifier = Modifier.testTag("switch_haptics_enabled")
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 4. Proxy Settings Card (Privacy & Custom Network - moved to last & bottom)
        val savedProxy = storedProxy
        val feedback = proxyError ?: when {
            savedProxy?.enabled == true && savedProxy.validatedProxy() == null ->
                "The saved proxy address is invalid. Save a valid address or turn Proxy Settings off."
            savedProxy != null && runningProxy?.sameRoute(savedProxy) == false ->
                "Proxy change saved. Fully close WavTape, then reopen it to apply."
            isProxyEnabled && savedProxy?.enabled != true -> "Save the configuration to enable the proxy."
            proxySaved -> "Proxy settings saved."
            else -> null
        }
        ProxySettingsCard(
            cardBg = cardBg,
            cardBorder = cardBorder,
            accentColor = accentColor,
            dividerColor = dividerColor,
            isProxyEnabled = isProxyEnabled,
            optionsEnabled = savedProxy != null && !proxySaving,
            onProxyEnabledChange = {
                isProxyEnabled = it
                proxyError = null
                proxySaved = false
                if (!it && savedProxy?.enabled == true) saveProxy(savedProxy.copy(enabled = false))
            },
            proxyType = proxyType,
            onProxyTypeChange = {
                proxyType = it
                proxyError = null
                proxySaved = false
            },
            proxyHost = proxyHost,
            onProxyHostChange = { proxyHost = it; proxyError = null; proxySaved = false },
            proxyPort = proxyPort,
            onProxyPortChange = { input ->
                if (input.all { it.isDigit() } && input.length <= 5) {
                    proxyPort = input
                    proxyError = null
                    proxySaved = false
                }
            },
            onSaveProxy = {
                saveProxy(com.example.network.ProxySettings(true, proxyHost.trim(), proxyPort.toIntOrNull() ?: 0, proxyType))
            },
            feedback = feedback,
            isError = proxyError != null
        )

        Spacer(modifier = Modifier.height(24.dp))
    }

    if (showHighPerformanceConfirmation) {
        val confirmBody = "WavTape will request your selected display refresh rate and disable Android's frame-rate power-saving balance where supported. Higher refresh rates can increase battery use, heat and CPU/GPU load. Android may still reduce the rate for thermal, battery or system limits."
        val onDismissConfirm = { showHighPerformanceConfirmation = false }
        val onConfirmEnable = {
            showHighPerformanceConfirmation = false
            OtherSettingsPreferences.setHighPerformanceEnabled(context, true)
        }
        if (landscape) {
            val landscapeShape = RoundedCornerShape(26.dp)
            com.example.ui.util.LandscapeSettingsDialog(
                onDismissRequest = onDismissConfirm,
                modifier = Modifier.testTag("high_performance_dialog"),
                maxWidth = 540.dp,
                shape = landscapeShape,
                containerColor = appColors.scaffoldBackground,
                border = appColors.popupOutline(),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SettingsOptionIcon(Icons.Default.Speed, useAccentGradient = true)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "Enable High Performance?",
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                                color = appColors.textPrimary
                            )
                            Text(
                                "Display refresh rate & frame pacing",
                                style = accentTextStyle(appColors.scaffoldBackground, MaterialTheme.typography.labelSmall)
                            )
                        }
                    }
                },
                actions = {
                    TextButton(
                        onClick = onDismissConfirm,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("high_performance_cancel_button")
                    ) {
                        Text(
                            stringResource(R.string.action_cancel),
                            color = appColors.textSecondary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    AccentButton(
                        onClick = onConfirmEnable,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = appColors.primaryAccent,
                            contentColor = appColors.onPrimaryAccent
                        ),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("high_performance_enable_button")
                    ) {
                        Text("Enable", fontWeight = FontWeight.Bold)
                    }
                }
            ) {
                SettingsGlassInset(
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        confirmBody,
                        fontSize = 13.sp,
                        color = appColors.textSecondary,
                        lineHeight = 19.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            val dialogShape = RoundedCornerShape(28.dp)
            AlertDialog(
                onDismissRequest = onDismissConfirm,
                modifier = Modifier
                    .border(appColors.popupOutline(), dialogShape)
                    .testTag("high_performance_dialog"),
                shape = dialogShape,
                tonalElevation = 0.dp,
                containerColor = appColors.scaffoldBackground,
                titleContentColor = appColors.textPrimary,
                textContentColor = appColors.textSecondary,
                icon = {
                    SettingsOptionIcon(Icons.Default.Speed, size = 40.dp, useAccentGradient = true)
                },
                title = {
                    Text(
                        "Enable High Performance?",
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        color = appColors.textPrimary
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "Display refresh rate & frame pacing",
                            style = accentTextStyle(appColors.scaffoldBackground, MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold))
                        )
                        SettingsGlassInset(
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                confirmBody,
                                fontSize = 13.sp,
                                color = appColors.textSecondary,
                                lineHeight = 19.sp,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                },
                confirmButton = {
                    AccentButton(
                        onClick = onConfirmEnable,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = appColors.primaryAccent,
                            contentColor = appColors.onPrimaryAccent
                        ),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("high_performance_enable_button")
                    ) {
                        Text("Enable", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = onDismissConfirm,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("high_performance_cancel_button")
                    ) {
                        Text(
                            stringResource(R.string.action_cancel),
                            color = appColors.textSecondary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            )
        }
    }

    if (showLyricsProviders) {
        com.example.ui.components.LyricsProviderSelectionPopup(
            currentProvider = lyricsSettings.provider,
            onSelectProvider = { provider ->
                OtherSettingsPreferences.setLyricsProvider(context, provider)
            },
            onDismissRequest = { showLyricsProviders = false },
            appColors = appColors
        )
    }

    if (showLyricsLanguage) {
        com.example.ui.components.LyricsTranslationLanguagePopup(
            currentLanguageTag = lyricsSettings.translationLanguageTag,
            onSelectLanguage = { OtherSettingsPreferences.setLyricsTranslationLanguage(context, it) },
            onDismissRequest = { showLyricsLanguage = false }, appColors = appColors)
    }

    if (showClearCacheDialog) {
        if (landscape) {
            com.example.ui.util.LandscapeSettingsDialog(
                onDismissRequest = { showClearCacheDialog = false },
                maxWidth = 520.dp,
                containerColor = LocalAppColors.current.scaffoldBackground,
                title = {
                    Text(
                        text = "Clear Application Cache?",
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp,
                        color = appColors.textPrimary
                    )
                },
                actions = {
                    TextButton(onClick = { showClearCacheDialog = false }) {
                        Text(stringResource(R.string.action_cancel), color = appColors.textSecondary)
                    }
                    Button(
                        onClick = {
                            coroutineScope.launch {
                                val freed = SmartCacheManager.clearAllCache()
                                cacheFeedbackText = "Cleared ${SmartCacheManager.formatBytes(freed)}"
                                cacheClearedMessage = true
                                showClearCacheDialog = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFEF4444),
                            contentColor = Color.White
                        )
                    ) {
                        Text(stringResource(R.string.action_clear), fontWeight = FontWeight.Bold)
                    }
                }
            ) {
                Text(
                    text = "This will clear album art, lyrics, metadata and persistent streamed audio (${cacheStats.formattedTotal}). Your downloads, playlists and favorite tracks will not be affected.",
                    fontSize = 13.sp,
                    color = appColors.textMuted,
                    lineHeight = 18.sp
                )
            }
        } else {
            AlertDialog(
                tonalElevation = 0.dp,
                onDismissRequest = { showClearCacheDialog = false },
                containerColor = LocalAppColors.current.scaffoldBackground,
                title = {
                    Text(
                        text = "Clear Application Cache?",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = appColors.textPrimary
                    )
                },
                text = {
                    Text(
                        text = "This will clear album art, lyrics, metadata and persistent streamed audio (${cacheStats.formattedTotal}). Your downloads, playlists and favorite tracks will not be affected.",
                        fontSize = 13.sp,
                        color = appColors.textMuted
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            coroutineScope.launch {
                                val freed = SmartCacheManager.clearAllCache()
                                cacheFeedbackText = "Cleared ${SmartCacheManager.formatBytes(freed)}"
                                cacheClearedMessage = true
                                showClearCacheDialog = false
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFEF4444),
                            contentColor = Color.White
                        )
                    ) {
                        Text(stringResource(R.string.action_clear), fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showClearCacheDialog = false }) {
                        Text(stringResource(R.string.action_cancel), color = appColors.textSecondary)
                    }
                }
            )
        }
    }
}

/**
 * 4. Proxy Settings Card (Privacy & Custom Network)
 * Moved to the bottom of the Other Settings menu
 */
@Composable
private fun ProxySettingsCard(
    cardBg: Color,
    cardBorder: Color,
    accentColor: Color,
    dividerColor: Color,
    isProxyEnabled: Boolean,
    optionsEnabled: Boolean,
    onProxyEnabledChange: (Boolean) -> Unit,
    proxyType: String,
    onProxyTypeChange: (String) -> Unit,
    proxyHost: String,
    onProxyHostChange: (String) -> Unit,
    proxyPort: String,
    onProxyPortChange: (String) -> Unit,
    onSaveProxy: () -> Unit,
    feedback: String?,
    isError: Boolean,
    modifier: Modifier = Modifier
) {
    val appColors = LocalAppColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = true)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    SettingsOptionIcon(Icons.Default.Security)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.padding(end = 8.dp)) {
                        Text(
                            text = stringResource(R.string.settings_proxy),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = appColors.textPrimary
                        )
                        Text(
                            text = "Route music and app requests through a private proxy",
                            fontSize = 11.5.sp,
                            color = appColors.textMuted
                        )
                    }
                }

                com.example.ui.theme.AccentSwitch(
                    checked = isProxyEnabled,
                    enabled = optionsEnabled,
                    onCheckedChange = onProxyEnabledChange,
                    colors = liquidGlassSwitchColors(appColors),
                    modifier = Modifier.testTag("switch_proxy_enabled")
                )
            }

            if (isProxyEnabled) {
                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(color = dividerColor, thickness = 1.dp)
                Spacer(modifier = Modifier.height(14.dp))

                // Proxy Protocol Selection (HTTP vs SOCKS5)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsOptionIcon(Icons.Default.SwapHoriz, size = 30.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "PROXY PROTOCOL",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        color = appColors.textMuted
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    listOf("HTTP", "SOCKS5").forEach { type ->
                        val isSelected = proxyType.equals(type, ignoreCase = true)
                        SettingsGlassInset(
                            shape = RoundedCornerShape(8.dp),
                            selected = isSelected,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = optionsEnabled) { onProxyTypeChange(type) }
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(vertical = 8.dp)
                            ) {
                                Text(
                                    text = type,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) accentColor else appColors.textPrimary
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                val fieldShape = RoundedCornerShape(10.dp)
                val fieldColor = if (optionsEnabled) Color.Transparent else appColors.cardBackgroundElevated
                val fieldBackground = if (optionsEnabled) Modifier.clearGlassFrame(appColors, fieldShape)
                    else Modifier

                // Proxy Host
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsOptionIcon(Icons.Default.Dns, size = 30.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Proxy Server Host",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = appColors.textPrimary
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = proxyHost,
                    onValueChange = onProxyHostChange,
                    enabled = optionsEnabled,
                    placeholder = { Text("127.0.0.1 or proxy.example.com", fontSize = 12.sp, color = appColors.textMuted) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    shape = fieldShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = fieldColor,
                        unfocusedContainerColor = fieldColor,
                        focusedBorderColor = accentColor,
                        unfocusedBorderColor = cardBorder,
                        focusedTextColor = appColors.textPrimary,
                        unfocusedTextColor = appColors.textPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(fieldBackground)
                        .testTag("input_proxy_host")
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Proxy Port
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsOptionIcon(Icons.Default.Tag, size = 30.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Proxy Server Port",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = appColors.textPrimary
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = proxyPort,
                    onValueChange = onProxyPortChange,
                    enabled = optionsEnabled,
                    placeholder = { Text("8080", fontSize = 12.sp, color = appColors.textMuted) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done
                    ),
                    shape = fieldShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = fieldColor,
                        unfocusedContainerColor = fieldColor,
                        focusedBorderColor = accentColor,
                        unfocusedBorderColor = cardBorder,
                        focusedTextColor = appColors.textPrimary,
                        unfocusedTextColor = appColors.textPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(fieldBackground)
                        .testTag("input_proxy_port")
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Save Proxy Button
                AccentButton(
                    onClick = onSaveProxy,
                    enabled = optionsEnabled,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .testTag("btn_save_proxy")
                ) {
                    val foreground = LocalContentColor.current
                    SettingsOptionIcon(Icons.Default.Save, size = 26.dp, accent = foreground, tint = foreground)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Save Proxy Configuration",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }

            }
            if (feedback != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(feedback, fontSize = 11.5.sp,
                    color = if (isError) androidx.compose.material3.MaterialTheme.colorScheme.error else appColors.textSecondary)
            }
        }
    }
}

private val CacheActionIconSize = 16.dp
private val CacheActionIconSpacing = 6.dp
private val CacheActionHorizontalPadding = 6.dp
private val CacheActionVerticalPadding = 4.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CacheActionButtons(
    isOptimizing: Boolean,
    accentColor: Color,
    onOptimize: () -> Unit,
    onClear: () -> Unit
) {
    val optimizeLabel = "Smart Optimize"
    val optimizingLabel = "Optimizing..."
    val colors = LocalAppColors.current
    val gradient = remember(colors) { colors.brandGradient(colors.clearGlassSurfaces()) }
    val clearLabel = stringResource(R.string.settings_clear_cache)
    val labelStyle = MaterialTheme.typography.labelLarge.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
    val textMeasurer = rememberTextMeasurer()
    val labels = listOf(optimizeLabel, optimizingLabel, clearLabel).map {
        textMeasurer.measure(it, style = labelStyle, maxLines = 1).size
    }
    val density = LocalDensity.current
    val minWidth = with(density) {
        (labels.maxOf { it.width } + CacheActionIconSize.roundToPx() + CacheActionIconSpacing.roundToPx() +
            2 * CacheActionHorizontalPadding.roundToPx()).toDp()
    }
    val height = with(density) {
        maxOf(44.dp, (labels.maxOf { it.height } + 2 * CacheActionVerticalPadding.roundToPx()).toDp())
    }

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        maxItemsInEachRow = 2
    ) {
        val buttonModifier = Modifier.weight(1f).widthIn(min = minWidth).height(height)
        CacheActionButton(
            label = if (isOptimizing) optimizingLabel else optimizeLabel,
            icon = Icons.Default.AutoAwesome,
            color = accentColor,
            isBusy = isOptimizing,
            gradient = gradient,
            onClick = onOptimize,
            modifier = buttonModifier.testTag("button_smart_optimize"),
            labelStyle = labelStyle
        )
        CacheActionButton(
            label = clearLabel,
            icon = Icons.Default.DeleteSweep,
            color = Color(0xFFEF4444),
            onClick = onClear,
            modifier = buttonModifier.testTag("button_clear_cache"),
            labelStyle = labelStyle
        )
    }
}

@Composable
private fun CacheActionButton(
    label: String,
    icon: ImageVector,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier,
    labelStyle: TextStyle,
    isBusy: Boolean = false,
    gradient: PresetAccentGradient? = null
) {
    OutlinedButton(
        onClick = onClick,
        enabled = !isBusy,
        shape = RoundedCornerShape(10.dp),
        border = gradient?.let { BorderStroke(1.dp, it.brush(alpha = .65f)) } ?: BorderStroke(1.dp, color.copy(alpha = .6f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = color),
        contentPadding = PaddingValues(horizontal = CacheActionHorizontalPadding, vertical = CacheActionVerticalPadding),
        modifier = modifier
    ) {
        if (isBusy) {
            CircularProgressIndicator(Modifier.size(CacheActionIconSize), strokeWidth = 2.dp, color = gradient?.start ?: color)
        } else {
            Icon(icon, contentDescription = null, tint = if (gradient == null) color else Color.White,
                modifier = Modifier.size(CacheActionIconSize).brandGradientMask(gradient))
        }
        Spacer(Modifier.width(CacheActionIconSpacing))
        Text(label, style = gradient?.let { labelStyle.copy(brush = it.brush()) } ?: labelStyle, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}

/** Drag locally; persistence and cache resizing happen once when the gesture finishes. */
@Composable
internal fun CacheQuotaSlider(quotaBytes: Long, onQuotaSelected: (Long) -> Unit) {
    val colors = LocalAppColors.current
    val accent = remember(colors) { colors.brandGradient(colors.clearGlassSurfaces()) }
    val megabyte = 1024L * 1024L
    var selection by remember(quotaBytes) {
        androidx.compose.runtime.mutableFloatStateOf((SmartCacheManager.normalizeQuota(quotaBytes) / megabyte).toFloat())
    }
    SettingsGlassInset(shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Recently played audio & artwork", fontSize = 11.sp, color = colors.textMuted,
                    modifier = Modifier.weight(1f).padding(end = 8.dp))
                Text(SmartCacheManager.formatBytes(selection.toLong() * megabyte),
                    style = LocalTextStyle.current.copy(brush = accent.brush()), fontWeight = FontWeight.Bold, fontSize = 15.sp,
                    modifier = Modifier.testTag("cache_limit_value"))
            }
            AppSlider(
                value = selection,
                onValueChange = { selection = it },
                onValueChangeFinished = { onQuotaSelected(SmartCacheManager.normalizeQuota(selection.toLong() * megabyte)) },
                valueRange = 512f..8192f,
                gradient = accent,
                modifier = Modifier.fillMaxWidth().testTag("slider_cache_quota"))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("512 MB", color = colors.textMuted, fontSize = 10.sp)
                Text("8 GB", color = colors.textMuted, fontSize = 10.sp)
            }
        }
    }
}
