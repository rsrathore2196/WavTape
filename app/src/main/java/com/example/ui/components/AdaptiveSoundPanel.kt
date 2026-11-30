package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.playback.AdaptiveFeedback
import com.example.playback.AdaptiveObservation
import com.example.playback.AdaptivePreference
import com.example.playback.AdaptiveSoundState
import com.example.playback.SmartEqStatus
import com.example.ui.theme.AccentSwitch
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.liquidGlassCard

internal data class AdaptiveSoundActions(
    val enabled: (Boolean) -> Unit,
    val preference: (AdaptivePreference) -> Unit,
    val original: (Boolean) -> Unit,
    val feedback: (AdaptiveFeedback) -> Unit,
    val reset: () -> Unit
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AdaptiveSoundPanel(state: AdaptiveSoundState, actions: AdaptiveSoundActions, colors: AppThemeColors,
    onViewCurve: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val accent = remember(colors) {
        LiquidGlass.contrastColor(colors.primaryAccent, listOf(colors.cardBackground,
            colors.primaryAccent.copy(alpha = .22f).compositeOver(colors.cardBackground)), 4.5f)
    }
    val title = stringResource(R.string.adaptive_sound_title)
    val status = stringResource(when (state.status) {
        SmartEqStatus.OFF -> R.string.adaptive_sound_intro
        SmartEqStatus.WAITING -> R.string.adaptive_sound_waiting
        SmartEqStatus.PREPARING -> R.string.adaptive_sound_preparing
        SmartEqStatus.ANALYZING -> R.string.adaptive_sound_analyzing
        SmartEqStatus.ADAPTING -> R.string.adaptive_sound_adapting
        SmartEqStatus.APPLIED -> if (state.original) R.string.adaptive_sound_original else R.string.adaptive_sound_applied
        SmartEqStatus.PAUSED -> R.string.adaptive_sound_paused
        SmartEqStatus.UNAVAILABLE -> R.string.adaptive_sound_unavailable
        SmartEqStatus.BIT_PERFECT -> R.string.adaptive_sound_bit_perfect
    })
    Column(Modifier.fillMaxWidth()
        .liquidGlassCard(colors, RoundedCornerShape(22.dp), elevation = 2.dp, tintAccent = true)
        .drawWithCache {
            val glow = Brush.radialGradient(listOf(accent.copy(alpha = .16f), Color.Transparent),
                center = Offset(size.width * .80f, 0f), radius = (size.width * .66f).coerceAtLeast(1f))
            onDrawBehind { drawRect(glow) }
        }
        .testTag("adaptive_sound_panel").padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(42.dp).clip(CircleShape).background(accent.copy(alpha = .14f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.AutoAwesome, null, tint = accent, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, color = colors.textPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(status, color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
            }
            AccentSwitch(state.enabled, actions.enabled, modifier = Modifier.testTag("adaptive_sound_switch")
                .semantics { contentDescription = title }, colors = playerPopupSwitchColors(colors))
        }
        TextButton(onClick = {
            expanded = !expanded
            if (!expanded) actions.original(false)
        }, modifier = Modifier.testTag("adaptive_sound_expand")) {
            Text(stringResource(if (expanded) R.string.adaptive_sound_hide else R.string.adaptive_sound_options), color = accent)
            Icon(if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                null, modifier = Modifier.size(18.dp), tint = accent)
        }
        AnimatedVisibility(expanded) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.adaptive_sound_profile), color = colors.textPrimary,
                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    AdaptivePreference.entries.forEach { preference ->
                        FilterChip(selected = state.preference == preference, onClick = { actions.preference(preference) },
                            label = { Text(preference.title) }, modifier = Modifier.testTag("adaptive_preference_${preference.name}"))
                    }
                }
                Text(state.preference.objective + ".", color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
                state.observation?.let { observation ->
                    Text(stringResource(when (observation) {
                        AdaptiveObservation.BALANCED -> R.string.adaptive_note_balanced
                        AdaptiveObservation.BASS_HEAVY -> R.string.adaptive_note_bass
                        AdaptiveObservation.LOW_MID_HEAVY -> R.string.adaptive_note_low_mid
                        AdaptiveObservation.BRIGHT -> R.string.adaptive_note_bright
                        AdaptiveObservation.HIGH_PEAKS -> R.string.adaptive_note_peaks
                        AdaptiveObservation.STEREO_LIMITED -> R.string.adaptive_note_stereo
                    }), color = colors.textPrimary, style = MaterialTheme.typography.bodySmall)
                }
                state.strategyExplanation?.let {
                    Text(stringResource(R.string.adaptive_sound_strategy, it), color = colors.textSecondary,
                        style = MaterialTheme.typography.bodySmall)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    FilterChip(selected = state.original, onClick = { actions.original(!state.original) },
                        enabled = state.hasProfile && state.status == SmartEqStatus.APPLIED,
                        label = { Text(stringResource(R.string.adaptive_sound_compare)) },
                        modifier = Modifier.testTag("adaptive_sound_compare"))
                    TextButton(onClick = onViewCurve, modifier = Modifier.testTag("adaptive_sound_view_curve")) {
                        Text(stringResource(R.string.adaptive_sound_curve), color = accent)
                    }
                }
                Text(stringResource(R.string.adaptive_sound_feedback), color = colors.textPrimary,
                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    OutlinedButton(onClick = { actions.feedback(AdaptiveFeedback.LESS_BASS) }) {
                        Text(stringResource(R.string.adaptive_sound_less_bass))
                    }
                    OutlinedButton(onClick = { actions.feedback(AdaptiveFeedback.LESS_BRIGHT) }) {
                        Text(stringResource(R.string.adaptive_sound_less_bright))
                    }
                    OutlinedButton(onClick = { actions.feedback(AdaptiveFeedback.MORE_VOCALS) }) {
                        Text(stringResource(R.string.adaptive_sound_more_vocals))
                    }
                }
                TextButton(onClick = actions.reset, modifier = Modifier.testTag("adaptive_sound_reset")) {
                    Text(stringResource(R.string.adaptive_sound_reset), color = accent)
                }
            }
        }
    }
}
