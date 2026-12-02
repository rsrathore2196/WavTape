package com.example.ui.components

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.playback.AdaptiveSoundState
import com.example.playback.AudioEffectsState
import com.example.playback.EQ_BAND_FREQS_HZ
import com.example.playback.EQ_MAX_GAIN_DB
import com.example.playback.EqualizerPresets
import com.example.playback.MAX_USER_EQ_PRESETS
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.bouncyClickable
import com.example.ui.theme.onAccentGradient
import com.example.ui.util.landscapeSafeHorizontalPadding
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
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
    adaptiveActions: AdaptiveSoundActions? = null,
    adaptiveState: AdaptiveSoundState = AdaptiveSoundState()
) {
    BackHandler(onBack = onDismiss)
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val manualEnabled = !effectsState.smartAdjustActive
    val bandsEnabled = effectsState.isEnabled && manualEnabled
    val actionColors = LocalAppColors.current
    val appColors = rememberPlayerPopupColors()
    val haptic = LocalHapticFeedback.current
    val curve = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val compare = adaptiveActions != null && adaptiveState.original
    val bass = if (compare) 0 else effectsState.bassBoostStrength
    val width = if (compare) 0 else effectsState.virtualizerStrength

    var nameDialogFor by remember { mutableStateOf<String?>(null) }
    var deleteConfirmFor by remember { mutableStateOf<String?>(null) }

    var gains by remember(effectsState.bands, compare) {
        mutableStateOf(
            FloatArray(EQ_BAND_FREQS_HZ.size) { index ->
                effectsState.bands.getOrNull(index)?.gainDb?.takeUnless { compare }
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

    val statusCaption = when {
        !manualEnabled -> stringResource(R.string.adaptive_sound_intro)
        !effectsState.isEnabled -> "Flat • Turn on the equalizer to shape playback live"
        effectsState.selectedPreset.equals(EqualizerPresets.CUSTOM_NAME, ignoreCase = true) ->
            "Custom profile • drag any band up or down"
        else -> "${effectsState.selectedPreset} selected • drag any band to fine-tune"
    }

    Surface(Modifier.fillMaxSize().testTag("equalizer_page"), color = appColors.cardBackground) {
        PlayerPopupTheme(appColors) {
            if (landscape) {
                LandscapeEqualizerLayout(
                    effectsState = effectsState,
                    gains = gains,
                    faderAlpha = faderAlpha,
                    manualEnabled = manualEnabled,
                    bandsEnabled = bandsEnabled,
                    compare = compare,
                    bass = bass,
                    width = width,
                    statusCaption = statusCaption,
                    appColors = appColors,
                    actionColors = actionColors,
                    curve = curve,
                    adaptiveActions = adaptiveActions,
                    adaptiveState = adaptiveState,
                    onEnableChanged = onEnableChanged,
                    onPresetSelected = onPresetSelected,
                    onGainChanged = { index, value ->
                        gains = gains.copyOf().also { it[index] = value }
                        onBandPreview(index, value)
                    },
                    onGainCommitted = { index -> onBandCommit(index, gains[index]) },
                    onBassBoostChanged = onBassBoostChanged,
                    onVirtualizerChanged = onVirtualizerChanged,
                    onReset = onReset,
                    onDismiss = onDismiss,
                    onSaveNewPreset = { nameDialogFor = "" },
                    onRenameCurrentPreset = { nameDialogFor = effectsState.selectedPreset },
                    onDeleteCurrentPreset = { deleteConfirmFor = effectsState.selectedPreset },
                    onViewCurve = { scope.launch { curve.bringIntoView() } }
                )
            } else {
                EqualizerPageLayout(appColors.textPrimary, footer = {
                    AccentGradientActionButton(stringResource(R.string.equalizer_apply_close), Icons.Default.Check,
                        actionColors, onDismiss, Modifier.testTag("equalizer_apply_close"))
                }) {
                    if (adaptiveActions != null) {
                        AdaptiveSoundPanel(adaptiveState, adaptiveActions, actionColors) { scope.launch { curve.bringIntoView() } }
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
                                    contentDescription = "Reset to Studio Master",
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
                        enabled = effectsState.isEnabled && !compare,
                        modifier = Modifier.bringIntoViewRequester(curve).testTag("equalizer_curve")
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
                            val isSelected = effectsState.isEnabled && effectsState.selectedPreset.equals(preset, ignoreCase = true)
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
                    val activeIsUserPreset = effectsState.isEnabled && effectsState.isUserPreset(effectsState.selectedPreset)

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
                            val isSelected = effectsState.isEnabled && effectsState.selectedPreset.equals(preset.name, ignoreCase = true)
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
                        EnhancerSliderCard(
                            title = "Bass Boost",
                            percent = bass / 10,
                            value = bass / 1000f,
                            enabled = bandsEnabled,
                            accent = appColors.primaryAccent,
                            appColors = appColors,
                            onValueChange = { onBassBoostChanged((it * 1000).toInt()) },
                            modifier = Modifier.weight(1f)
                        )
                        EnhancerSliderCard(
                            title = "3D Virtualizer",
                            percent = width / 10,
                            value = width / 1000f,
                            enabled = bandsEnabled,
                            accent = appColors.secondaryAccent,
                            appColors = appColors,
                            onValueChange = { onVirtualizerChanged((it * 1000).toInt()) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Text(
                        text = statusCaption,
                        fontSize = 11.5.sp,
                        color = appColors.textMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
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

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun LandscapeEqualizerLayout(
    effectsState: AudioEffectsState,
    gains: FloatArray,
    faderAlpha: Float,
    manualEnabled: Boolean,
    bandsEnabled: Boolean,
    compare: Boolean,
    bass: Int,
    width: Int,
    statusCaption: String,
    appColors: AppThemeColors,
    actionColors: AppThemeColors,
    curve: BringIntoViewRequester,
    adaptiveActions: AdaptiveSoundActions?,
    adaptiveState: AdaptiveSoundState,
    onEnableChanged: (Boolean) -> Unit,
    onPresetSelected: (String) -> Unit,
    onGainChanged: (Int, Float) -> Unit,
    onGainCommitted: (Int) -> Unit,
    onBassBoostChanged: (Int) -> Unit,
    onVirtualizerChanged: (Int) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
    onSaveNewPreset: () -> Unit,
    onRenameCurrentPreset: () -> Unit,
    onDeleteCurrentPreset: () -> Unit,
    onViewCurve: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .landscapeSafeHorizontalPadding(true),
        contentAlignment = Alignment.TopCenter
    ) {
        val availWidth = maxWidth
        val availHeight = maxHeight
        val isTwoPane = availWidth >= 660.dp
        val isLargeScreen = availWidth >= 960.dp
        val isShortScreen = availHeight < 420.dp
        val outerPadding = if (isLargeScreen) 24.dp else 16.dp
        val paneGap = if (isLargeScreen) 20.dp else 14.dp
        val curveHeight = when {
            availHeight < 390.dp -> 86.dp
            availHeight < 500.dp -> 108.dp
            else -> 136.dp
        }
        val faderHeight = when {
            availHeight < 390.dp -> 108.dp
            availHeight < 500.dp -> 128.dp
            else -> 150.dp
        }

        Column(
            modifier = Modifier
                .widthIn(max = 1280.dp)
                .fillMaxSize()
                .padding(horizontal = outerPadding)
        ) {
            // UNIFIED COMPACT STUDIO TOP BAR
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (isShortScreen) 4.dp else 8.dp, bottom = if (isShortScreen) 6.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    EqualizerOptionIcon(
                        icon = Icons.Default.GraphicEq,
                        enabled = effectsState.isEnabled,
                        colors = appColors,
                        size = if (isShortScreen) 36.dp else 40.dp
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.equalizer_page_title),
                            style = (if (isShortScreen) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge).copy(
                                fontWeight = FontWeight.Bold,
                                color = appColors.textPrimary
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (availWidth >= 520.dp) {
                            Text(
                                text = if (effectsState.isEnabled) "ISO 2/3-octave real-time DSP" else "Original audio passes through",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = if (effectsState.isEnabled) appColors.primaryAccent else appColors.textMuted,
                                    fontSize = 11.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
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
                            contentDescription = "Reset to Studio Master",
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
                    Spacer(Modifier.width(4.dp))
                    // Compact studio Apply & Close pill button
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color.Transparent,
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Brush.horizontalGradient(listOf(actionColors.primaryAccent, actionColors.secondaryAccent)))
                            .bouncyClickable(onClick = onDismiss)
                            .testTag("equalizer_apply_close")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = if (availWidth >= 680.dp) 16.dp else 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = stringResource(R.string.equalizer_apply_close),
                                tint = actionColors.onAccentGradient,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (availWidth >= 680.dp) stringResource(R.string.equalizer_apply_close) else "Done",
                                color = actionColors.onAccentGradient,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.5.sp,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            if (isTwoPane) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(paneGap)
                ) {
                    // LEFT PANE: Frequency Curve + 15-Band Fader Console
                    Column(
                        modifier = Modifier
                            .weight(if (isLargeScreen) 1.42f else 1.28f)
                            .fillMaxHeight()
                            .testTag("equalizer_scroll")
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(if (isShortScreen) 10.dp else 14.dp)
                    ) {
                        EqualizerCurveGraph(
                            gains = gains,
                            enabled = effectsState.isEnabled && !compare,
                            graphHeight = curveHeight,
                            modifier = Modifier.bringIntoViewRequester(curve).testTag("equalizer_curve")
                        )

                        LandscapeFaderBoardCard(
                            gains = gains,
                            faderAlpha = faderAlpha,
                            bandsEnabled = bandsEnabled,
                            trackHeight = faderHeight,
                            appColors = appColors,
                            onGainChanged = onGainChanged,
                            onGainCommitted = onGainCommitted
                        )

                        Text(
                            text = statusCaption,
                            fontSize = 11.5.sp,
                            color = appColors.textMuted,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // RIGHT PANE: Adaptive Sound + Enhancers + Presets + My Presets
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(if (isShortScreen) 10.dp else 14.dp)
                    ) {
                        if (adaptiveActions != null) {
                            AdaptiveSoundPanel(adaptiveState, adaptiveActions, actionColors, onViewCurve)
                        }

                        LandscapeEnhancersSection(
                            bass = bass,
                            width = width,
                            bandsEnabled = bandsEnabled,
                            appColors = appColors,
                            onBassBoostChanged = onBassBoostChanged,
                            onVirtualizerChanged = onVirtualizerChanged
                        )

                        LandscapePresetsSection(
                            effectsState = effectsState,
                            bandsEnabled = bandsEnabled,
                            manualEnabled = manualEnabled,
                            appColors = appColors,
                            onEnableChanged = onEnableChanged,
                            onPresetSelected = onPresetSelected,
                            onSaveNewPreset = onSaveNewPreset,
                            onRenameCurrentPreset = onRenameCurrentPreset,
                            onDeleteCurrentPreset = onDeleteCurrentPreset
                        )
                    }
                }
            } else {
                // COMPACT NARROW LANDSCAPE (e.g., split-screen window < 660dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("equalizer_scroll")
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (adaptiveActions != null) {
                        AdaptiveSoundPanel(adaptiveState, adaptiveActions, actionColors, onViewCurve)
                    }

                    EqualizerCurveGraph(
                        gains = gains,
                        enabled = effectsState.isEnabled && !compare,
                        graphHeight = curveHeight,
                        modifier = Modifier.bringIntoViewRequester(curve).testTag("equalizer_curve")
                    )

                    LandscapeFaderBoardCard(
                        gains = gains,
                        faderAlpha = faderAlpha,
                        bandsEnabled = bandsEnabled,
                        trackHeight = faderHeight,
                        appColors = appColors,
                        onGainChanged = onGainChanged,
                        onGainCommitted = onGainCommitted
                    )

                    LandscapeEnhancersSection(
                        bass = bass,
                        width = width,
                        bandsEnabled = bandsEnabled,
                        appColors = appColors,
                        onBassBoostChanged = onBassBoostChanged,
                        onVirtualizerChanged = onVirtualizerChanged
                    )

                    LandscapePresetsSection(
                        effectsState = effectsState,
                        bandsEnabled = bandsEnabled,
                        manualEnabled = manualEnabled,
                        appColors = appColors,
                        onEnableChanged = onEnableChanged,
                        onPresetSelected = onPresetSelected,
                        onSaveNewPreset = onSaveNewPreset,
                        onRenameCurrentPreset = onRenameCurrentPreset,
                        onDeleteCurrentPreset = onDeleteCurrentPreset
                    )

                    Text(
                        text = statusCaption,
                        fontSize = 11.5.sp,
                        color = appColors.textMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun LandscapeFaderBoardCard(
    gains: FloatArray,
    faderAlpha: Float,
    bandsEnabled: Boolean,
    trackHeight: Dp,
    appColors: AppThemeColors,
    onGainChanged: (Int, Float) -> Unit,
    onGainCommitted: (Int) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = appColors.cardBackgroundElevated,
        border = BorderStroke(1.dp, appColors.cardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
                .alpha(faderAlpha)
        ) {
            val allBandsFit = maxWidth >= 720.dp
            Column(Modifier.fillMaxWidth()) {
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
                        text = if (allBandsFit) "15-Band Graphic EQ" else "Swipe across 15 bands",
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

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (allBandsFit) Modifier else Modifier.horizontalScroll(rememberScrollState()))
                        .padding(horizontal = 12.dp)
                        .testTag("equalizer_fader_board"),
                    horizontalArrangement = if (allBandsFit) Arrangement.SpaceEvenly else Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    EQ_BAND_FREQS_HZ.forEachIndexed { index, hz ->
                        EqHardwareFader(
                            gainDb = gains[index],
                            hz = hz,
                            enabled = bandsEnabled,
                            trackHeight = trackHeight,
                            onGainChange = { value -> onGainChanged(index, value) },
                            onChangeFinished = { onGainCommitted(index) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LandscapeEnhancersSection(
    bass: Int,
    width: Int,
    bandsEnabled: Boolean,
    appColors: AppThemeColors,
    onBassBoostChanged: (Int) -> Unit,
    onVirtualizerChanged: (Int) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 320.dp) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                EnhancerSliderCard(
                    title = "Bass Boost",
                    percent = bass / 10,
                    value = bass / 1000f,
                    enabled = bandsEnabled,
                    accent = appColors.primaryAccent,
                    appColors = appColors,
                    onValueChange = { onBassBoostChanged((it * 1000).toInt()) },
                    modifier = Modifier.weight(1f)
                )
                EnhancerSliderCard(
                    title = "3D Virtualizer",
                    percent = width / 10,
                    value = width / 1000f,
                    enabled = bandsEnabled,
                    accent = appColors.secondaryAccent,
                    appColors = appColors,
                    onValueChange = { onVirtualizerChanged((it * 1000).toInt()) },
                    modifier = Modifier.weight(1f)
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                EnhancerSliderCard(
                    title = "Bass Boost",
                    percent = bass / 10,
                    value = bass / 1000f,
                    enabled = bandsEnabled,
                    accent = appColors.primaryAccent,
                    appColors = appColors,
                    onValueChange = { onBassBoostChanged((it * 1000).toInt()) },
                    modifier = Modifier.fillMaxWidth()
                )
                EnhancerSliderCard(
                    title = "3D Virtualizer",
                    percent = width / 10,
                    value = width / 1000f,
                    enabled = bandsEnabled,
                    accent = appColors.secondaryAccent,
                    appColors = appColors,
                    onValueChange = { onVirtualizerChanged((it * 1000).toInt()) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun EnhancerSliderCard(
    title: String,
    percent: Int,
    value: Float,
    enabled: Boolean,
    accent: Color,
    appColors: AppThemeColors,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = appColors.cardBackgroundElevated),
        border = BorderStroke(1.dp, appColors.cardBorder),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    color = appColors.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "$percent%",
                    color = accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
            AppSlider(
                value = value,
                onValueChange = onValueChange,
                enabled = enabled,
                accent = accent,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LandscapePresetsSection(
    effectsState: AudioEffectsState,
    bandsEnabled: Boolean,
    manualEnabled: Boolean,
    appColors: AppThemeColors,
    onEnableChanged: (Boolean) -> Unit,
    onPresetSelected: (String) -> Unit,
    onSaveNewPreset: () -> Unit,
    onRenameCurrentPreset: () -> Unit,
    onDeleteCurrentPreset: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = appColors.cardBackgroundElevated.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, appColors.cardBorder.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "PRESETS",
                style = MaterialTheme.typography.labelSmall.copy(
                    color = appColors.textMuted,
                    letterSpacing = 1.2.sp,
                    fontWeight = FontWeight.Bold
                )
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                effectsState.availablePresets.forEach { preset ->
                    val isSelected = effectsState.isEnabled && effectsState.selectedPreset.equals(preset, ignoreCase = true)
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

            val canSaveMore = manualEnabled && effectsState.userPresets.size < MAX_USER_EQ_PRESETS
            val activeIsUserPreset = effectsState.isEnabled && effectsState.isUserPreset(effectsState.selectedPreset)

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
                        TextButton(onClick = onRenameCurrentPreset, enabled = manualEnabled) {
                            Text("Rename", fontSize = 11.5.sp, color = appColors.primaryAccent, fontWeight = FontWeight.SemiBold)
                        }
                        TextButton(onClick = onDeleteCurrentPreset, enabled = manualEnabled) {
                            Text("Delete", fontSize = 11.5.sp, color = Color(0xFFEF4444), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                effectsState.userPresets.forEach { preset ->
                    val isSelected = effectsState.isEnabled && effectsState.selectedPreset.equals(preset.name, ignoreCase = true)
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
                        .bouncyClickable(enabled = canSaveMore, onClick = onSaveNewPreset)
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
private fun EqualizerOptionIcon(icon: ImageVector, enabled: Boolean, colors: AppThemeColors, size: Dp = 42.dp) {
    val background = if (enabled) colors.primaryAccent.copy(alpha = .2f) else colors.cardBackgroundElevated
    Box(Modifier.size(size).clip(CircleShape).background(background), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = if (enabled) colors.primaryAccent else colors.textMuted,
            modifier = Modifier.size(size * 0.52f))
    }
}
