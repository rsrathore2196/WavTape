package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.playback.SmartEqStatus
import com.example.playback.AudioEffectsState
import com.example.playback.EQ_BAND_FREQS_HZ
import com.example.playback.EQ_MAX_GAIN_DB
import com.example.playback.EqualizerPresets
import com.example.playback.MAX_USER_EQ_PRESETS
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.bouncyClickable

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun EqualizerPage(
    effectsState: AudioEffectsState,
    onEnableChanged: (Boolean) -> Unit,
    onPresetSelected: (String) -> Unit,
    onBandLevelChanged: (Short, Short) -> Unit,
    onBassBoostChanged: (Int) -> Unit,
    onVirtualizerChanged: (Int) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
    onBandPreview: (Int, Float) -> Unit = { idx, db ->
        onBandLevelChanged(idx.toShort(), EqualizerPresets.gainDbToMb(db))
    },
    onBandCommit: (Int, Float) -> Unit = { idx, db ->
        onBandLevelChanged(idx.toShort(), EqualizerPresets.gainDbToMb(db))
    },
    onSavePreset: (String) -> Unit = {},
    onRenamePreset: (String, String) -> Unit = { _, _ -> },
    onDeletePreset: (String) -> Unit = {},
    onSmartAutoEqChanged: ((Boolean) -> Unit)? = null,
    smartStatus: SmartEqStatus = SmartEqStatus.OFF
) {
    BackHandler(onBack = onDismiss)
    val manualEnabled = !effectsState.smartAdjustActive
    val bandsEnabled = effectsState.isEnabled && manualEnabled
    val actionColors = LocalAppColors.current
    val appColors = rememberPlayerPopupColors()
    val haptic = LocalHapticFeedback.current

    var nameDialogFor by remember { mutableStateOf<String?>(null) }
    var deleteConfirmFor by remember { mutableStateOf<String?>(null) }

    var gains by remember(effectsState.bands) {
        mutableStateOf(
            FloatArray(EQ_BAND_FREQS_HZ.size) { index ->
                effectsState.bands.getOrNull(index)?.gainDb
                    ?.takeIf { it.isFinite() }
                    ?.coerceIn(-EQ_MAX_GAIN_DB, EQ_MAX_GAIN_DB)
                    ?: 0f
            }
        )
    }

    val faderAlpha by animateFloatAsState(
        targetValue = if (bandsEnabled) 1f else 0.42f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "eqFaderAlpha"
    )

    Surface(Modifier.fillMaxSize().testTag("equalizer_page"), color = appColors.cardBackground) {
        PlayerPopupTheme(appColors) {
            EqualizerPageLayout(appColors.textPrimary, footer = {
                AccentGradientActionButton(stringResource(R.string.equalizer_apply_close), Icons.Default.Check,
                    actionColors, onDismiss, Modifier.testTag("equalizer_apply_close"))
            }) {
                if (onSmartAutoEqChanged != null) {
                    SmartAutoEqControl(effectsState.smartAdjustActive, smartStatus, onSmartAutoEqChanged)
                }
                // HEADER
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                        EqualizerOptionIcon(Icons.Default.GraphicEq, effectsState.isEnabled, appColors)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "Equalizer & DSP",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = appColors.textPrimary
                                )
                            )
                            Text(
                                text = if (effectsState.isEnabled) "ISO 2/3-octave real-time DSP" else "Original audio passes through",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = if (effectsState.isEnabled) appColors.primaryAccent else appColors.textMuted,
                                    fontSize = 11.5.sp
                                )
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onReset()
                            },
                            enabled = bandsEnabled,
                            modifier = Modifier.testTag("equalizer_reset_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.RestartAlt,
                                contentDescription = "Reset to Default",
                                tint = if (bandsEnabled) appColors.textSecondary else appColors.textMuted.copy(alpha = 0.4f),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Reset",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (bandsEnabled) appColors.textSecondary else appColors.textMuted.copy(alpha = 0.4f)
                            )
                        }
                        com.example.ui.theme.AccentSwitch(
                            checked = effectsState.isEnabled,
                            onCheckedChange = { enabled ->
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onEnableChanged(enabled)
                            },
                            enabled = manualEnabled,
                            colors = playerPopupSwitchColors(appColors),
                            modifier = Modifier.testTag("equalizer_master_switch")
                        )
                    }
                }

                // LIVE DYNAMIC FREQUENCY RESPONSE CURVE
                EqualizerCurveGraph(
                    gains = gains,
                    enabled = effectsState.isEnabled
                )

                // 15-BAND HARDWARE ACOUSTIC FADER BOARD
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = appColors.cardBackgroundElevated,
                    border = BorderStroke(1.dp, appColors.cardBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 14.dp)
                            .alpha(faderAlpha)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "+8 dB (Boost)",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = appColors.primaryAccent
                            )
                            Text(
                                text = "Swipe across 15 bands",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                color = appColors.textMuted
                            )
                            Text(
                                text = "-8 dB (Cut)",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = appColors.secondaryAccent
                            )
                        }

                        Spacer(Modifier.height(10.dp))

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 14.dp)
                                .testTag("equalizer_fader_board"),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            EQ_BAND_FREQS_HZ.forEachIndexed { index, hz ->
                                EqHardwareFader(
                                    gainDb = gains[index],
                                    hz = hz,
                                    enabled = bandsEnabled,
                                    onGainChange = { value ->
                                        gains = gains.copyOf().also { it[index] = value }
                                        onBandPreview(index, value)
                                    },
                                    onChangeFinished = {
                                        onBandCommit(index, gains[index])
                                    }
                                )
                            }
                        }
                    }
                }

                // CURATED 15-BAND PRESETS
                Text(
                    text = "PRESETS",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = appColors.textMuted,
                        letterSpacing = 1.2.sp,
                        fontWeight = FontWeight.Bold
                    )
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    effectsState.availablePresets.forEach { preset ->
                        val isSelected = effectsState.selectedPreset.equals(preset, ignoreCase = true)
                        EqPresetChip(
                            label = preset,
                            selected = isSelected,
                            eqEnabled = bandsEnabled,
                            enabled = manualEnabled,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (!effectsState.isEnabled) onEnableChanged(true)
                                onPresetSelected(preset)
                            }
                        )
                    }
                    if (effectsState.selectedPreset.equals(EqualizerPresets.CUSTOM_NAME, ignoreCase = true)) {
                        EqPresetChip(
                            label = EqualizerPresets.CUSTOM_NAME,
                            selected = true,
                            eqEnabled = bandsEnabled,
                            enabled = manualEnabled,
                            onClick = {}
                        )
                    }
                }

                // SAVED USER PRESETS
                val canSaveMore = manualEnabled && effectsState.userPresets.size < MAX_USER_EQ_PRESETS
                val activeIsUserPreset = effectsState.isUserPreset(effectsState.selectedPreset)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "MY PRESETS  ${effectsState.userPresets.size}/$MAX_USER_EQ_PRESETS",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = appColors.textMuted,
                            letterSpacing = 1.2.sp,
                            fontWeight = FontWeight.Bold
                        )
                    )
                    if (activeIsUserPreset) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { nameDialogFor = effectsState.selectedPreset }, enabled = manualEnabled) {
                                Text("Rename", fontSize = 11.5.sp, color = appColors.primaryAccent, fontWeight = FontWeight.SemiBold)
                            }
                            TextButton(onClick = { deleteConfirmFor = effectsState.selectedPreset }, enabled = manualEnabled) {
                                Text("Delete", fontSize = 11.5.sp, color = Color(0xFFEF4444), fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    effectsState.userPresets.forEach { preset ->
                        val isSelected = effectsState.selectedPreset.equals(preset.name, ignoreCase = true)
                        EqPresetChip(
                            label = preset.name,
                            selected = isSelected,
                            eqEnabled = bandsEnabled,
                            enabled = manualEnabled,
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (!effectsState.isEnabled) onEnableChanged(true)
                                onPresetSelected(preset.name)
                            }
                        )
                    }
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .bouncyClickable(enabled = canSaveMore) { nameDialogFor = "" }
                            .testTag("equalizer_save_preset_chip"),
                        color = appColors.cardBackgroundElevated.copy(alpha = if (canSaveMore) 0.9f else 0.45f),
                        border = BorderStroke(1.dp, appColors.primaryAccent.copy(alpha = if (canSaveMore) 0.5f else 0.2f)),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                tint = if (canSaveMore) appColors.primaryAccent else appColors.textMuted,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Save Current",
                                color = if (canSaveMore) appColors.primaryAccent else appColors.textMuted,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                // ACOUSTIC ENHANCERS (BASS BOOST & 3D VIRTUALIZER)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = appColors.cardBackgroundElevated),
                        border = BorderStroke(1.dp, appColors.cardBorder),
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Bass Boost",
                                    color = appColors.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${effectsState.bassBoostStrength / 10}%",
                                    color = appColors.primaryAccent,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            AppSlider(
                                value = effectsState.bassBoostStrength / 1000f,
                                onValueChange = { onBassBoostChanged((it * 1000).toInt()) },
                                enabled = bandsEnabled,
                                accent = appColors.primaryAccent,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = appColors.cardBackgroundElevated),
                        border = BorderStroke(1.dp, appColors.cardBorder),
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "3D Virtualizer",
                                    color = appColors.textPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${effectsState.virtualizerStrength / 10}%",
                                    color = appColors.secondaryAccent,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            AppSlider(
                                value = effectsState.virtualizerStrength / 1000f,
                                onValueChange = { onVirtualizerChanged((it * 1000).toInt()) },
                                enabled = bandsEnabled,
                                accent = appColors.secondaryAccent,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                Text(
                    text = when {
                        !manualEnabled -> stringResource(R.string.smart_auto_eq_description)
                        !effectsState.isEnabled -> "Turn on the equalizer to shape playback live"
                        effectsState.selectedPreset.equals(EqualizerPresets.CUSTOM_NAME, ignoreCase = true) ->
                            "Custom profile • drag any band up or down"
                        else -> "${effectsState.selectedPreset} active • drag any band to fine-tune"
                    },
                    fontSize = 11.5.sp,
                    color = appColors.textMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                )

            }

            if (manualEnabled) nameDialogFor?.let { renaming ->
                EqPresetNameDialog(
                    userPresets = effectsState.userPresets,
                    renaming = renaming.ifEmpty { null },
                    onDismiss = { nameDialogFor = null },
                    onConfirm = { newName ->
                        if (renaming.isEmpty()) onSavePreset(newName) else onRenamePreset(renaming, newName)
                        nameDialogFor = null
                    }
                )
            }

            if (manualEnabled) deleteConfirmFor?.let { name ->
                EqDeletePresetDialog(
                    presetName = name,
                    onDismiss = { deleteConfirmFor = null },
                    onConfirm = {
                        onDeletePreset(name)
                        deleteConfirmFor = null
                    }
                )
            }
        }
    }
}

@Composable
private fun EqualizerPageLayout(titleColor: Color, footer: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize().padding(horizontal = 20.dp)) {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp).heightIn(min = 48.dp),
                contentAlignment = Alignment.CenterStart) {
                Text(stringResource(R.string.equalizer_page_title), color = titleColor,
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
            Column(Modifier.fillMaxWidth().weight(1f).testTag("equalizer_scroll")
                .verticalScroll(rememberScrollState()).padding(bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
            Box(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp)) { footer() }
        }
    }
}

@Composable
private fun EqPresetChip(
    label: String,
    selected: Boolean,
    eqEnabled: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val appColors = com.example.ui.theme.LocalAppColors.current
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .alpha(if (enabled) 1f else .45f)
            .bouncyClickable(enabled = enabled, onClick = onClick),
        color = when {
            selected && eqEnabled -> appColors.primaryAccent
            selected -> appColors.primaryAccent.copy(alpha = 0.22f)
            else -> appColors.cardBackgroundElevated.copy(alpha = 0.88f)
        },
        border = if (selected && eqEnabled) {
            BorderStroke(1.dp, appColors.primaryAccent)
        } else {
            LiquidGlass.border(appColors, 1.dp, 0.35f)
        },
        shape = RoundedCornerShape(16.dp)
    ) {
        Text(
            text = label,
            color = if (selected && eqEnabled) appColors.onPrimaryAccent else appColors.textSecondary,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun EqualizerOptionIcon(icon: ImageVector, enabled: Boolean, colors: AppThemeColors) {
    val background = if (enabled) colors.primaryAccent.copy(alpha = .2f) else colors.cardBackgroundElevated
    Box(Modifier.size(42.dp).clip(CircleShape).background(background), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = if (enabled) colors.primaryAccent else colors.textMuted,
            modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun SmartAutoEqControl(enabled: Boolean, status: SmartEqStatus, onChange: (Boolean) -> Unit) {
    val colors = LocalAppColors.current
    val message = when (status) {
        SmartEqStatus.OFF -> R.string.smart_auto_eq_description
        SmartEqStatus.WAITING -> R.string.smart_auto_eq_waiting
        SmartEqStatus.LOADING -> R.string.smart_auto_eq_loading
        SmartEqStatus.APPLIED -> R.string.smart_auto_eq_applied
        SmartEqStatus.UNAVAILABLE -> R.string.smart_auto_eq_unavailable
        SmartEqStatus.BIT_PERFECT -> R.string.smart_auto_eq_bit_perfect
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        EqualizerOptionIcon(Icons.Default.AutoAwesome, enabled, colors)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(stringResource(R.string.smart_auto_eq), color = colors.textPrimary,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(stringResource(message), color = colors.textSecondary,
                style = MaterialTheme.typography.bodySmall, fontSize = 11.5.sp)
        }
        com.example.ui.theme.AccentSwitch(enabled, onChange, modifier = Modifier.testTag("smart_auto_eq_switch"),
            colors = playerPopupSwitchColors(colors))
    }
}
