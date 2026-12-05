package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.playback.AdaptiveSoundState
import com.example.playback.SmartEqStatus
import com.example.ui.theme.AccentSwitch
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.accentBrush
import com.example.ui.theme.accentContentMask
import com.example.ui.theme.liquidGlassCard

internal fun interface AdaptiveSoundActions {
    fun setEnabled(enabled: Boolean)
}

@Composable
internal fun AdaptiveSoundPanel(state: AdaptiveSoundState, actions: AdaptiveSoundActions, colors: AppThemeColors) {
    val title = stringResource(R.string.adaptive_sound_title)
    val status = stringResource(when (state.status) {
        SmartEqStatus.OFF -> R.string.adaptive_sound_intro
        SmartEqStatus.WAITING -> R.string.adaptive_sound_waiting
        SmartEqStatus.PREPARING -> R.string.adaptive_sound_preparing
        SmartEqStatus.ANALYZING -> R.string.adaptive_sound_analyzing
        SmartEqStatus.ADAPTING -> R.string.adaptive_sound_adapting
        SmartEqStatus.APPLIED -> R.string.adaptive_sound_applied
        SmartEqStatus.PAUSED -> R.string.adaptive_sound_paused
        SmartEqStatus.UNAVAILABLE -> R.string.adaptive_sound_unavailable
        SmartEqStatus.BIT_PERFECT -> R.string.adaptive_sound_bit_perfect
    })
    val shape = RoundedCornerShape(22.dp)
    Row(
        Modifier.fillMaxWidth()
            .liquidGlassCard(colors, shape, elevation = 2.dp)
            .clip(shape)
            .background(colors.accentBrush(alpha = if (colors.isDark) .20f else .15f))
            .testTag("adaptive_sound_panel").padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(Modifier.size(42.dp).clip(CircleShape).background(colors.accentBrush(alpha = .14f)),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.AutoAwesome, null, tint = Color.White,
                modifier = Modifier.size(22.dp).accentContentMask(colors.cardBackground, colors = colors))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.textPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(status, color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
        }
        CompositionLocalProvider(LocalAppColors provides colors) {
            AccentSwitch(state.enabled, actions::setEnabled, modifier = Modifier.testTag("adaptive_sound_switch")
                .semantics { contentDescription = title }, colors = playerPopupSwitchColors(colors))
        }
    }
}
