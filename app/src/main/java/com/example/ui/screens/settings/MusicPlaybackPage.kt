package com.example.ui.screens.settings

import com.example.ui.theme.AccentRadioButton
import com.example.ui.theme.accentBrush
import com.example.ui.theme.popupOutline
import androidx.compose.ui.draw.alpha

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SettingsSuggest
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.SurroundSound
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.playback.AudioEffectsState
import com.example.playback.DsdOutputMode
import com.example.playback.PlayerUiState
import com.example.ui.theme.accentTextStyle
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.liquidGlassCard
import com.example.ui.theme.liquidGlassPill
import com.example.ui.theme.liquidGlassButton
import com.example.ui.theme.liquidGlassSwitchColors
import com.example.ui.theme.bouncyClickable
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MusicPlaybackPage(
    effectsState: AudioEffectsState,
    isDarkMode: Boolean,
    onCrystalClarityToggle: (Boolean) -> Unit,
    onToggleEqualizer: (Boolean) -> Unit,
    onOpenEqualizer: () -> Unit,
    onSelectPreset: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val appColors = LocalAppColors.current
    val cardBg = appColors.cardBackground
    val cardBorder = appColors.cardBorder
    val accentColor = appColors.primaryAccent
    val dividerColor = appColors.dividerColor
    val textPrimary = appColors.textPrimary
    val textMuted = appColors.textMuted
    val settingsContext = androidx.compose.ui.platform.LocalContext.current
    val playerExperienceFlow = remember(settingsContext) {
        com.example.data.local.OtherSettingsPreferences.observePlayerExperience(settingsContext)
    }
    val playerExperience by playerExperienceFlow.collectAsStateWithLifecycle(
        initialValue = com.example.data.local.OtherSettingsPreferences.playerExperienceSettings(settingsContext))

    val presets = remember(effectsState.availablePresets, effectsState.userPresets) {
        effectsState.availablePresets + effectsState.userPresets.map { it.name }
    }
    val network = remember(settingsContext) { com.example.playback.NetworkQualityMonitor.getInstance(settingsContext) }
    val activeQuality by network.activeQualityCeiling.collectAsStateWithLifecycle()
    var dolbySupported by remember { mutableStateOf<Boolean?>(null) }
    androidx.compose.runtime.LaunchedEffect(activeQuality.effectiveCeiling) {
        if (com.example.playback.DolbyAtmosSupport.qualityEligible(activeQuality.effectiveCeiling)) {
            dolbySupported = kotlinx.coroutines.withContext(com.example.performance.AppDispatchers.Io) {
                com.example.playback.DolbyAtmosSupport.supported()
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        NetworkStreamingQualitySection()
        Spacer(modifier = Modifier.height(16.dp))
        DolbyAtmosSettingsCard(playerExperience.dolbyAtmos, dolbySupported, activeQuality.effectiveCeiling) {
            com.example.data.local.OtherSettingsPreferences.setDolbyAtmos(settingsContext, it)
        }
        Spacer(modifier = Modifier.height(16.dp))

        // 2. Hardware Equalizer & Soundstage Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = true)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SettingsOptionIcon(Icons.Default.Equalizer)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp)
                    ) {
                        Text(
                            text = "Hardware Equalizer & DSP",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "15-Band ISO graphic equalizer & soundstage",
                            fontSize = 11.5.sp,
                            color = textMuted,
                            lineHeight = 15.sp
                        )
                    }

                    com.example.ui.theme.AccentSwitch(
                        checked = effectsState.isEnabled,
                        onCheckedChange = { onToggleEqualizer(it) },
                        enabled = !effectsState.smartAdjustActive,
                        colors = liquidGlassSwitchColors(appColors),
                        modifier = Modifier.testTag("switch_equalizer_master")
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = if (effectsState.isEnabled) "ACTIVE PRESET" else "ACTIVE PRESET · ${effectsState.activePreset}",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    color = textMuted
                )
                Spacer(modifier = Modifier.height(8.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    presets.forEach { preset ->
                        val isSelected = effectsState.isEnabled && effectsState.selectedPreset.equals(preset, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .liquidGlassPill(
                                    colors = appColors,
                                    shape = RoundedCornerShape(10.dp),
                                    isActive = isSelected,
                                    elevation = if (isSelected) 4.dp else 2.dp
                                )
                                .alpha(if (effectsState.smartAdjustActive) .45f else 1f)
                                .bouncyClickable(enabled = !effectsState.smartAdjustActive) {
                                    if (!effectsState.isEnabled) onToggleEqualizer(true)
                                    onSelectPreset(preset)
                                }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        tint = appColors.textPrimary,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                }
                                Text(
                                    text = preset,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (isSelected) appColors.textPrimary else textPrimary
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Launch Full Equalizer Button with Liquid Glass styling
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .liquidGlassButton(appColors, shape = RoundedCornerShape(14.dp), elevation = 4.dp, isActive = true)
                        .bouncyClickable { onOpenEqualizer() }
                        .testTag("button_open_full_equalizer"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Open 15-Band Hardware Equalizer",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        style = accentTextStyle()
                    )
                }

                HorizontalDivider(color = dividerColor, thickness = 1.dp, modifier = Modifier.padding(vertical = 14.dp))

                // Crystal Clear Engine Toggle
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SettingsOptionIcon(Icons.Default.GraphicEq)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp)
                    ) {
                        Text(
                            text = "Crystal Clear Audio Engine",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "8-stage acoustic contouring, harmonic air & mono-bass",
                            fontSize = 11.sp,
                            color = textMuted,
                            lineHeight = 15.sp
                        )
                    }
                    com.example.ui.theme.AccentSwitch(
                        checked = effectsState.crystalClarityEnabled,
                        onCheckedChange = { onCrystalClarityToggle(it) },
                        colors = liquidGlassSwitchColors(appColors),
                        modifier = Modifier.testTag("switch_crystal_clarity")
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 3. Playback & Performance Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassCard(appColors, shape = RoundedCornerShape(22.dp), elevation = 6.dp, translucency = 0.82f, tintAccent = true)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SettingsOptionIcon(Icons.Default.SettingsSuggest)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Playback & Performance",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = textPrimary
                        )
                        Text(
                            text = "Audio engine buffer & pipeline configurations",
                            fontSize = 11.5.sp,
                            color = textMuted
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                PlaybackProcessingSettingRow(
                    title = "Bit-Perfect Mode (Direct Passthrough)",
                    description = "Bypass all DSP, EQ & audio processing for bit-exact reproduction",
                    checked = playerExperience.bitPerfect,
                    onCheckedChange = { com.example.data.local.OtherSettingsPreferences.setBitPerfect(settingsContext, it) },
                    tag = "switch_bit_perfect"
                )
                HorizontalDivider(color = dividerColor, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp)
                    ) {
                        Text(
                            text = "Crossfade",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimary
                        )
                        Text(
                            text = "Smoothly blends the last 3 seconds into the next track",
                            fontSize = 11.sp,
                            color = textMuted
                        )
                    }
                    com.example.ui.theme.AccentSwitch(
                        checked = playerExperience.crossfade,
                        onCheckedChange = { com.example.data.local.OtherSettingsPreferences.setCrossfade(settingsContext, it) },
                        colors = liquidGlassSwitchColors(appColors),
                        modifier = Modifier.testTag("switch_crossfade")
                    )
                }

                HorizontalDivider(color = dividerColor, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
                PlaybackProcessingSettingRow(
                    title = "Intelligent AutoMix",
                    description = "Analyze compatible tracks for beat-aligned transitions. Uses gapless playback when a mix is unsuitable.",
                    checked = playerExperience.intelligentAutoMix,
                    onCheckedChange = { com.example.data.local.OtherSettingsPreferences.setIntelligentAutoMix(settingsContext, it) },
                    tag = "switch_intelligent_auto_mix"
                )
                HorizontalDivider(color = dividerColor, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
                PlaybackProcessingSettingRow(
                    title = "Spatial Audio",
                    description = "Stereo widening & crossfeed — best with headphones",
                    checked = playerExperience.spatialAudio,
                    onCheckedChange = { com.example.data.local.OtherSettingsPreferences.setSpatialAudio(settingsContext, it) },
                    tag = "switch_spatial_audio"
                )
                HorizontalDivider(color = dividerColor, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
                PlaybackProcessingSettingRow(
                    title = "Skip Silence",
                    description = "Shorten silent passages over 1 second (uses 16-bit PCM)",
                    checked = playerExperience.skipSilence,
                    onCheckedChange = { com.example.data.local.OtherSettingsPreferences.setSkipSilence(settingsContext, it) },
                    tag = "switch_skip_silence"
                )

                HorizontalDivider(color = dividerColor, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))

                OutputPrecisionSetting(
                    selected = playerExperience.outputPrecision,
                    skipSilence = playerExperience.skipSilence,
                    onSelect = { com.example.data.local.OtherSettingsPreferences.setOutputPrecision(settingsContext, it) }
                )
                HorizontalDivider(color = dividerColor, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
                DsdOutputModeSetting(playerExperience.dsdOutputMode) {
                    com.example.data.local.OtherSettingsPreferences.setDsdOutputMode(settingsContext, it)
                }
                HorizontalDivider(color = dividerColor, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
                PlaybackProcessingSettingRow(
                    title = "DAC Compatibility Conversion",
                    description = "Allow PCM rate or precision conversion when a DAC cannot play the original format",
                    checked = playerExperience.dacCompatibilityConversion,
                    onCheckedChange = { com.example.data.local.OtherSettingsPreferences.setDacCompatibilityConversion(settingsContext, it) },
                    tag = "switch_dac_compatibility_conversion"
                )
                HorizontalDivider(color = dividerColor, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
                val fixedVolumeGrant by com.example.playback.nativeaudio.FixedUsbVolumeAuthorization.authorization.collectAsStateWithLifecycle()
                FixedVolumeUsbSetting(playerExperience.allowFixedVolumeUsbDacs && fixedVolumeGrant != null) { enable ->
                    if (enable) com.example.playback.nativeaudio.FixedUsbVolumeAuthorization.confirm(settingsContext)
                    else {
                        com.example.playback.nativeaudio.FixedUsbVolumeAuthorization.revoke(settingsContext)
                        true
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DsdOutputModeSetting(selected: DsdOutputMode, onSelect: (DsdOutputMode) -> Unit) {
    val colors = LocalAppColors.current
    var open by remember { mutableStateOf(false) }
    val dialogShape = RoundedCornerShape(28.dp)
    Row(
        Modifier.fillMaxWidth().testTag("dsd_output_mode").clickable { open = true }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text("DSD Output Mode", color = colors.textPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            Text(selected.displayName, color = colors.textMuted, fontSize = 11.sp)
        }
        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(18.dp))
    }
    if (open) {
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape) {
            com.example.ui.util.LandscapeSettingsDialog(
                onDismissRequest = { open = false },
                maxWidth = 600.dp,
                shape = dialogShape,
                containerColor = colors.scaffoldBackground,
                border = colors.popupOutline(),
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "DSD Output Mode",
                            style = MaterialTheme.typography.titleLarge,
                            color = colors.textPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Native DSD and DoP require Bit-Perfect Mode and a compatible USB DAC.",
                            color = colors.textMuted,
                            fontSize = 11.sp
                        )
                    }
                },
                actions = {
                    TextButton(onClick = { open = false }) {
                        Text("Done", style = accentTextStyle())
                    }
                }
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DsdOutputMode.entries.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            pair.forEach { mode ->
                                val checked = mode == selected
                                Row(
                                    Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                                        .then(if (checked) Modifier.background(colors.accentBrush(alpha = 0.12f)) else Modifier)
                                        .selectable(selected = checked, role = Role.RadioButton, onClick = {
                                            onSelect(mode)
                                            open = false
                                        }).testTag("dsd_output_${mode.name}").padding(horizontal = 10.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    AccentRadioButton(checked, onClick = null, colors = colors)
                                    Column(Modifier.weight(1f)) {
                                        Text(mode.displayName, fontSize = 13.sp, color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
                                        Text(mode.description, fontSize = 11.sp, color = colors.textMuted)
                                    }
                                }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        } else {
            BasicAlertDialog(onDismissRequest = { open = false }) {
                Surface(shape = dialogShape, color = colors.scaffoldBackground, border = colors.popupOutline()) {
                    Column(Modifier.fillMaxWidth().padding(start = 24.dp, top = 24.dp, end = 24.dp, bottom = 8.dp)) {
                        Text("DSD Output Mode", style = MaterialTheme.typography.headlineSmall,
                            color = colors.textPrimary, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(16.dp))
                        ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).selectableGroup(),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Native DSD and DoP require Bit-Perfect Mode and a compatible USB DAC.",
                                    color = colors.textMuted, fontSize = 11.sp)
                                DsdOutputMode.entries.forEach { mode ->
                                    val checked = mode == selected
                                    Row(
                                        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                                            .then(if (checked) Modifier.background(colors.accentBrush(alpha = 0.12f)) else Modifier)
                                            .selectable(selected = checked, role = Role.RadioButton, onClick = {
                                                onSelect(mode)
                                                open = false
                                            }).testTag("dsd_output_${mode.name}").padding(horizontal = 10.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        AccentRadioButton(checked, onClick = null, colors = colors)
                                        Column {
                                            Text(mode.displayName, fontSize = 13.sp, color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
                                            Text(mode.description, fontSize = 11.sp, color = colors.textMuted)
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        TextButton(onClick = { open = false }, modifier = Modifier.align(Alignment.End)) {
                            Text("Done", style = accentTextStyle())
                        }
                    }
                }
            }
        }
    }
}

private val DsdOutputMode.displayName: String
    get() = when (this) {
        DsdOutputMode.AUTOMATIC -> "Automatic (Recommended)"
        DsdOutputMode.NATIVE_DSD -> "Native DSD"
        DsdOutputMode.DOP -> "DoP (DSD over PCM)"
        DsdOutputMode.CONVERT_TO_PCM -> "Convert to PCM"
    }

private val DsdOutputMode.description: String
    get() = when (this) {
        DsdOutputMode.AUTOMATIC -> "Try Native DSD, then DoP, then PCM"
        DsdOutputMode.NATIVE_DSD -> "Use Native DSD when supported and safe"
        DsdOutputMode.DOP -> "Send DSD in PCM frames to a compatible DAC"
        DsdOutputMode.CONVERT_TO_PCM -> "Decode DSD to PCM for ordinary output"
    }

@Composable
private fun FixedVolumeUsbSetting(enabled: Boolean, onChange: (Boolean) -> Boolean) {
    val colors = LocalAppColors.current
    var confirming by remember { mutableStateOf(false) }
    var missingDac by remember { mutableStateOf(false) }
    PlaybackProcessingSettingRow(
        title = "Allow Fixed-Volume USB DACs",
        description = if (missingDac) "Connect and route audio to a USB DAC, then confirm again."
            else "Confirm with the DAC connected. Reconfirm after reconnecting. Requires external volume control.",
        checked = enabled,
        onCheckedChange = { requested ->
            missingDac = false
            if (requested) confirming = true else onChange(false)
        },
        tag = "switch_fixed_volume_usb"
    )
    if (confirming) {
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape) {
            com.example.ui.util.LandscapeSettingsDialog(
                onDismissRequest = { confirming = false },
                maxWidth = 540.dp,
                shape = RoundedCornerShape(26.dp),
                containerColor = colors.scaffoldBackground,
                title = {
                    Text(
                        "Allow fixed-volume USB output?",
                        color = colors.textPrimary,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                },
                actions = {
                    TextButton(onClick = { confirming = false }) { Text("Cancel", style = accentTextStyle()) }
                    TextButton(onClick = {
                        confirming = false
                        missingDac = !onChange(true)
                    }, modifier = Modifier.testTag("confirm_fixed_volume_usb")) {
                        Text("I have external volume control", style = accentTextStyle())
                    }
                }
            ) {
                Text(
                    "A fixed-volume DAC can play at full level. The phone’s volume and mute may have no effect. " +
                        "Connect an external volume control and turn it down before enabling this option.",
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        } else {
            AlertDialog(
                onDismissRequest = { confirming = false },
                containerColor = colors.scaffoldBackground,
                tonalElevation = 0.dp,
                shape = RoundedCornerShape(28.dp),
                title = { Text("Allow fixed-volume USB output?", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
                text = {
                    Text("A fixed-volume DAC can play at full level. The phone’s volume and mute may have no effect. " +
                        "Connect an external volume control and turn it down before enabling this option.",
                        color = colors.textSecondary)
                },
                dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel", style = accentTextStyle()) } },
                confirmButton = {
                    TextButton(onClick = {
                        confirming = false
                        missingDac = !onChange(true)
                    }, modifier = Modifier.testTag("confirm_fixed_volume_usb")) {
                        Text("I have external volume control", style = accentTextStyle())
                    }
                }
            )
        }
    }
}

@Composable
private fun PlaybackProcessingSettingRow(title: String, description: String, checked: Boolean,
    onCheckedChange: (Boolean) -> Unit, tag: String) {
    val colors = LocalAppColors.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
            Text(description, fontSize = 11.sp, color = colors.textMuted)
        }
        com.example.ui.theme.AccentSwitch(checked = checked, onCheckedChange = onCheckedChange,
            colors = liquidGlassSwitchColors(colors), modifier = Modifier.testTag(tag))
    }
}

@Composable
internal fun DolbyAtmosSettingsCard(
    requested: Boolean, supported: Boolean?, quality: com.example.playback.AudioQualityCeiling,
    onToggle: (Boolean) -> Unit
) {
    val colors = LocalAppColors.current
    val qualityAllowed = com.example.playback.DolbyAtmosSupport.qualityEligible(quality)
    val usable = qualityAllowed && supported == true
    Box(Modifier.fillMaxWidth().liquidGlassCard(colors, shape = RoundedCornerShape(22.dp),
        elevation = 6.dp, translucency = 0.82f, tintAccent = true)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            SettingsOptionIcon(Icons.Default.SurroundSound)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("Dolby Atmos", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = colors.textPrimary)
                Text(when {
                    !qualityAllowed -> "Available with High or Maximum/Lossless streaming quality"
                    supported == null -> "Checking device support…"
                    !supported -> "This device has no compatible Dolby decoder"
                    else -> "Prefer genuine Atmos mixes from compatible sources"
                }, fontSize = 11.sp, color = colors.textMuted)
            }
            com.example.ui.theme.AccentSwitch(checked = requested && usable, enabled = usable, onCheckedChange = onToggle,
                colors = liquidGlassSwitchColors(colors), modifier = Modifier.testTag("switch_dolby_atmos"))
        }
    }
}
