package com.example.ui.screens.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import com.example.R
import com.example.ui.theme.LocalAppColors

internal enum class ConnectionService(val title: String, val accent: Color, val button: Color, val onButton: Color, val icon: Int) {
    YouTube("YouTube Music", Color(0xFFFF0033), Color(0xFFD9002B), Color.White, R.drawable.ic_connection_youtube),
    LastFm("Last.fm", Color(0xFFD51007), Color(0xFFD51007), Color.White, R.drawable.ic_connection_lastfm),
    Spotify("Spotify", Color(0xFF1ED760), Color(0xFF1ED760), Color.Black, R.drawable.ic_connection_spotify),
    WavTapeAi("WavTape Ai", Color(0xFF4285F4), Color(0xFF1557B0), Color.White, R.drawable.ic_connection_assistant)
}

internal val LocalConnectionService = staticCompositionLocalOf { ConnectionService.YouTube }

internal fun ConnectionService.popupOutline(): BorderStroke = BorderStroke(1.2.dp,
    Brush.horizontalGradient(listOf(accent.copy(alpha = 0.60f), button.copy(alpha = 0.44f))))

@Composable
internal fun ConnectionServiceIcon(service: ConnectionService, modifier: Modifier = Modifier, size: Dp = SettingsOptionIconSize) {
    val spotify = service == ConnectionService.Spotify
    SettingsIconFrame(modifier, size, accent = service.accent, fill = if (spotify) Color.Black else service.accent) {
        Icon(painterResource(service.icon), null, Modifier.size(size * .58f),
            tint = if (spotify) service.accent else service.onButton)
    }
}

@Composable
internal fun connectionSurface(service: ConnectionService): Color {
    val dark = LocalAppColors.current.isDark
    return service.accent.copy(alpha = if (dark) .10f else .055f)
        .compositeOver(if (dark) Color(0xFF101010) else Color.White)
}

/** Filled and outlined actions retain their service identity in every app color mode. */
@Composable
internal fun ConnectionActionButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, primary: Boolean = false, icon: ImageVector? = null) {
    val service = LocalConnectionService.current
    val dark = LocalAppColors.current.isDark
    val background = if (primary) service.button else service.accent.copy(alpha = if (dark) .15f else .09f)
        .compositeOver(connectionSurface(service))
    val foreground = if (primary) service.onButton else if (dark) Color.White else when (service) {
        ConnectionService.YouTube -> Color(0xFFAD0022)
        ConnectionService.LastFm -> Color(0xFFAD0D06)
        ConnectionService.Spotify -> Color(0xFF086A2D)
        ConnectionService.WavTapeAi -> Color(0xFF1557B0)
    }
    Button(onClick, modifier.heightIn(min = 40.dp), enabled = enabled, shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, service.accent.copy(alpha = if (primary) 1f else .35f)),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
        colors = ButtonDefaults.buttonColors(containerColor = background, contentColor = foreground,
            disabledContainerColor = background.copy(alpha = .45f), disabledContentColor = foreground.copy(alpha = .45f))) {
        if (icon != null) {
            val iconColor = LocalContentColor.current
            SettingsOptionIcon(icon, size = 22.dp, glyphSize = 14.dp, accent = iconColor, tint = iconColor)
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}
