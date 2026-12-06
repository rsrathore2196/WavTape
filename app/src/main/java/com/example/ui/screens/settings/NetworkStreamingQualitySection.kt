package com.example.ui.screens.settings

import com.example.ui.theme.AccentRadioButton
import com.example.ui.theme.accentBrush
import com.example.ui.theme.popupOutline
import android.content.res.Configuration
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.AudioQualityPreferences
import com.example.playback.AudioQualityCeiling
import com.example.playback.NetworkConnectionType
import com.example.playback.NetworkQualityMonitor
import com.example.playback.PlaybackMode
import com.example.ui.theme.accentTextStyle
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.SettingsGlassInset
import com.example.ui.theme.liquidGlassCard
import com.example.ui.theme.liquidGlassSwitchColors

/** Keep live network emissions inside this section, away from the rest of Audio Settings. */
@Composable
internal fun NetworkStreamingQualitySection() {
    val context = LocalContext.current.applicationContext
    val monitor = remember(context) { NetworkQualityMonitor.getInstance(context) }
    val prefs by monitor.preferences.collectAsStateWithLifecycle()
    val active by monitor.activeQualityCeiling.collectAsStateWithLifecycle()
    val colors = LocalAppColors.current
    var editingWifi by remember { mutableStateOf<Boolean?>(null) }
    val protectHotspots = remember(monitor) { monitor::setProtectHotspots }

    Column(Modifier.fillMaxWidth().liquidGlassCard(colors, shape = RoundedCornerShape(22.dp),
        elevation = 6.dp, translucency = 0.82f, tintAccent = true).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingsOptionIcon(Icons.Default.NetworkCheck)
            Text("Network & Streaming Quality", color = colors.textPrimary,
                fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(12.dp))
        SettingsGlassInset(shape = RoundedCornerShape(16.dp)) {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    val profile = when (active.connectionType) {
                        NetworkConnectionType.UNMETERED_WIFI_OR_ETHERNET -> "Wi-Fi / Ethernet (Unmetered)"
                        NetworkConnectionType.METERED_WIFI -> if (prefs.treatMeteredWifiAsCellular) "Mobile Data / Hotspot" else "Wi-Fi (Metered)"
                        NetworkConnectionType.CELLULAR -> "Mobile Data"
                        NetworkConnectionType.OFFLINE -> "Offline — Mobile Data limit"
                    }
                    Text("Active Profile: $profile", color = colors.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("Currently capping streams at: ${active.effectiveCeiling.label}",
                        color = colors.textSecondary, fontSize = 11.5.sp)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        NetworkQualityRow("Wi-Fi Streaming Quality", prefs.wifiQualityCeiling.label) { editingWifi = true }
        HorizontalDivider(color = colors.dividerColor)
        NetworkQualityRow("Mobile Data Streaming Quality", prefs.cellularQualityCeiling.label) { editingWifi = false }
        HorizontalDivider(color = colors.dividerColor)
        PlaybackModeSetting()
        HorizontalDivider(color = colors.dividerColor)
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Protect Mobile Hotspots", color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("Apply Mobile Data quality limit when connected to metered Wi-Fi",
                    color = colors.textMuted, fontSize = 11.5.sp, lineHeight = 16.sp)
            }
            com.example.ui.theme.AccentSwitch(checked = prefs.treatMeteredWifiAsCellular, onCheckedChange = protectHotspots,
                colors = liquidGlassSwitchColors(colors))
        }
        Text("These profiles control streaming quality. Fast Start can upgrade to lossless with Maximum / Lossless. " +
            "Current playback continues while new bitrate limits apply to upcoming tracks. If no stream fits, the lowest available rate is used.", color = colors.textMuted, fontSize = 11.sp, lineHeight = 15.sp)
    }

    editingWifi?.let { wifi ->
        val selected = if (wifi) prefs.wifiQualityCeiling else prefs.cellularQualityCeiling
        val dialogShape = RoundedCornerShape(30.dp)
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape) {
            com.example.ui.util.LandscapeSettingsDialog(
                onDismissRequest = { editingWifi = null },
                maxWidth = 620.dp,
                shape = RoundedCornerShape(26.dp),
                containerColor = colors.scaffoldBackground,
                border = colors.popupOutline(),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SettingsOptionIcon(if (wifi) Icons.Default.Wifi else Icons.Default.SignalCellularAlt)
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (wifi) "Wi-Fi Streaming Quality" else "Mobile Data Streaming Quality",
                                color = colors.textPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp
                            )
                            Text(
                                "Choose the highest quality this connection may use.",
                                color = colors.textMuted,
                                fontSize = 11.5.sp
                            )
                        }
                    }
                },
                actions = {
                    TextButton(onClick = { editingWifi = null }) { Text("Close", style = accentTextStyle()) }
                }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AudioQualityCeiling.entries.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            pair.forEach { ceiling ->
                                val checked = ceiling == selected
                                val shape = RoundedCornerShape(16.dp)
                                Row(
                                    Modifier.weight(1f).clip(shape)
                                        .then(if (checked) Modifier.background(colors.accentBrush(alpha = 0.14f))
                                            .border(1.dp, colors.accentBrush(alpha = 0.7f), shape) else Modifier)
                                        .selectable(selected = checked, role = Role.RadioButton, onClick = {
                                            if (wifi) monitor.setWifiCeiling(ceiling) else monitor.setCellularCeiling(ceiling)
                                            editingWifi = null
                                        }).padding(horizontal = 10.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    AccentRadioButton(checked, onClick = null, colors = colors)
                                    Column(Modifier.weight(1f)) {
                                        Text(ceiling.label, color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                        Text(ceiling.description, color = colors.textMuted, fontSize = 11.sp, lineHeight = 15.sp)
                                    }
                                }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        } else {
            AlertDialog(
                onDismissRequest = { editingWifi = null },
                modifier = Modifier.border(colors.popupOutline(), dialogShape),
                containerColor = colors.scaffoldBackground,
                tonalElevation = 0.dp,
                shape = dialogShape,
                icon = {
                    SettingsOptionIcon(if (wifi) Icons.Default.Wifi else Icons.Default.SignalCellularAlt)
                },
                titleContentColor = colors.textPrimary, textContentColor = colors.textSecondary,
                title = { Text(if (wifi) "Wi-Fi Streaming Quality" else "Mobile Data Streaming Quality",
                    fontWeight = FontWeight.Bold, fontSize = 20.sp) },
                text = {
                    Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Text("Choose the highest quality this connection may use.", color = colors.textMuted,
                            fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(bottom = 4.dp))
                        AudioQualityCeiling.entries.forEach { ceiling ->
                            val checked = ceiling == selected
                            val shape = RoundedCornerShape(18.dp)
                            Row(Modifier.fillMaxWidth().clip(shape)
                                .then(if (checked) Modifier.background(colors.accentBrush(alpha = 0.14f))
                                    .border(1.dp, colors.accentBrush(alpha = 0.7f), shape) else Modifier)
                                .selectable(selected = checked, role = Role.RadioButton, onClick = {
                                    if (wifi) monitor.setWifiCeiling(ceiling) else monitor.setCellularCeiling(ceiling)
                                    editingWifi = null
                                }).padding(horizontal = 10.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                AccentRadioButton(checked, onClick = null, colors = colors)
                                Column(Modifier.weight(1f)) {
                                    Text(ceiling.label, color = colors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                    Text(ceiling.description, color = colors.textMuted, fontSize = 11.5.sp, lineHeight = 16.sp)
                                }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { editingWifi = null }) { Text("Close", style = accentTextStyle()) } }
            )
        }
    }
}

@Composable
internal fun PlaybackModeSetting() {
    val context = LocalContext.current.applicationContext
    val colors = LocalAppColors.current
    val modes = remember(context) { AudioQualityPreferences.observePlaybackMode(context) }
    val initialMode = remember(context) { AudioQualityPreferences.playbackMode(context) }
    val selected by modes.collectAsStateWithLifecycle(initialValue = initialMode)
    var open by remember { mutableStateOf(false) }
    val dialogShape = RoundedCornerShape(28.dp)
    NetworkQualityRow("Playback Mode", selected.title) { open = true }
    if (open) {
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape) {
            com.example.ui.util.LandscapeSettingsDialog(
                onDismissRequest = { open = false },
                maxWidth = 580.dp,
                shape = RoundedCornerShape(26.dp),
                containerColor = colors.scaffoldBackground,
                border = colors.popupOutline(),
                title = {
                    Text("Playback Mode", color = colors.textPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                },
                actions = {
                    TextButton(onClick = { open = false }) { Text("Done", style = accentTextStyle()) }
                }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    PlaybackMode.entries.forEach { mode ->
                        val checked = selected == mode
                        val shape = RoundedCornerShape(16.dp)
                        Row(
                            Modifier.weight(1f).clip(shape)
                                .then(if (checked) Modifier.background(colors.accentBrush(alpha = 0.12f)) else Modifier)
                                .selectable(selected = checked, role = Role.RadioButton, onClick = {
                                    AudioQualityPreferences.setPlaybackMode(context, mode)
                                    open = false
                                }).padding(horizontal = 10.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            AccentRadioButton(checked, onClick = null, colors = colors)
                            SettingsOptionIcon(
                                if (mode == PlaybackMode.FAST_START) Icons.Default.Bolt else Icons.Default.WorkspacePremium,
                                size = SettingsPickerIconSize
                            )
                            Column(Modifier.weight(1f)) {
                                Text(mode.title, color = colors.textPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                Text(mode.description, color = colors.textSecondary, fontSize = 11.5.sp, lineHeight = 16.sp)
                            }
                        }
                    }
                }
            }
        } else {
            AlertDialog(
                onDismissRequest = { open = false },
                modifier = Modifier.border(colors.popupOutline(), dialogShape),
                containerColor = colors.scaffoldBackground,
                tonalElevation = 0.dp,
                shape = dialogShape,
                title = { Text("Playback Mode", color = colors.textPrimary, fontSize = 21.sp, fontWeight = FontWeight.Bold) },
                text = {
                    Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()).selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PlaybackMode.entries.forEach { mode ->
                            val checked = selected == mode
                            val shape = RoundedCornerShape(16.dp)
                            Row(Modifier.fillMaxWidth().clip(shape)
                                .then(if (checked) Modifier.background(colors.accentBrush(alpha = 0.12f)) else Modifier)
                                .selectable(selected = checked, role = Role.RadioButton, onClick = {
                                    AudioQualityPreferences.setPlaybackMode(context, mode)
                                    open = false
                                }).padding(horizontal = 10.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                AccentRadioButton(checked, onClick = null, colors = colors)
                                SettingsOptionIcon(if (mode == PlaybackMode.FAST_START) Icons.Default.Bolt else Icons.Default.WorkspacePremium,
                                    size = SettingsPickerIconSize)
                                Column(Modifier.weight(1f)) {
                                    Text(mode.title, color = colors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Text(mode.description, color = colors.textSecondary, fontSize = 12.sp, lineHeight = 17.sp)
                                }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { open = false }) { Text("Done", style = accentTextStyle()) } }
            )
        }
    }
}

@Composable
private fun NetworkQualityRow(title: String, value: String, onClick: () -> Unit) {
    val colors = LocalAppColors.current
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(value, color = colors.textMuted, fontSize = 11.5.sp)
        }
        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(18.dp))
    }
}
