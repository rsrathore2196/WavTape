package com.example.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.local.PlaylistEntity
import com.example.data.model.MusicTrack
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.XtremeCyan
import com.example.ui.theme.XtremeGreen
import com.example.ui.theme.XtremeLightBlue
import com.example.ui.util.landscapeSafeHorizontalPadding

@Composable
fun CreatePlaylistDialog(
    isDarkMode: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (title: String, description: String) -> Unit
) {
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }

    val config = LocalConfiguration.current
    val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
    val sideBySideFields = landscape && config.screenWidthDp >= 520
    val appColors = LocalAppColors.current
    val isDark = appColors.isDark
    val dialogShape = RoundedCornerShape(22.dp)

    Dialog(
        onDismissRequest = onDismiss,
        properties = if (landscape) DialogProperties(usePlatformDefaultWidth = false) else DialogProperties()
    ) {
        androidx.compose.runtime.CompositionLocalProvider(LocalAppColors provides appColors) {
            val opaqueDialogBaseColor = if (appColors.isAmoled) Color(0xFF000000) else appColors.cardBackground
            val opaqueDialogBrush = Brush.verticalGradient(
                if (appColors.isAmoled) {
                    listOf(Color(0xFF000000), Color(0xFF000000))
                } else {
                    listOf(appColors.cardBackground, appColors.cardBackground)
                }
            )
            val dialogBorderStroke = if (appColors.isAmoled) {
                BorderStroke(1.2.dp, Color(0xFF222222))
            } else {
                BorderStroke(
                    1.2.dp,
                    appColors.cardBorder.copy(alpha = if (isDark) 0.60f else 0.75f)
                )
            }

            val fieldColors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = appColors.primaryAccent,
                unfocusedBorderColor = appColors.cardBorder,
                focusedLabelColor = appColors.primaryAccent,
                unfocusedLabelColor = appColors.textMuted,
                focusedTextColor = if (isDark) Color.White else appColors.textPrimary,
                unfocusedTextColor = if (isDark) Color.White else appColors.textPrimary,
                cursorColor = appColors.primaryAccent,
                focusedContainerColor = if (isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.60f),
                unfocusedContainerColor = if (isDark) Color.White.copy(alpha = 0.04f) else Color.White.copy(alpha = 0.40f)
            )

            Box(
                modifier = if (landscape) {
                    Modifier.fillMaxWidth().landscapeSafeHorizontalPadding(true).imePadding().padding(horizontal = 24.dp, vertical = 10.dp)
                } else {
                    Modifier.fillMaxWidth()
                },
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = dialogShape,
                    color = opaqueDialogBaseColor,
                    border = dialogBorderStroke,
                    modifier = Modifier
                        .then(if (landscape) Modifier.widthIn(max = 560.dp) else Modifier)
                        .fillMaxWidth()
                        .shadow(
                            elevation = 18.dp,
                            shape = dialogShape,
                            spotColor = Color.Black.copy(alpha = if (isDark) 0.55f else 0.12f),
                            ambientColor = Color.Transparent
                        )
                        .clip(dialogShape)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(opaqueDialogBrush)
                    ) {
                        if (!appColors.isAmoled && appColors.dynamicGlassEnabled) {
                            Box(
                                modifier = Modifier
                                    .matchParentSize()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(
                                                Color.White.copy(alpha = if (isDark) 0.12f else 0.25f),
                                                Color.Transparent
                                            ),
                                            startY = 0f,
                                            endY = 40f
                                        )
                                    )
                            )
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (landscape) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                                .padding(if (landscape) 18.dp else 22.dp)
                        ) {
                            Text(
                                text = "New Playlist",
                                style = MaterialTheme.typography.titleLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = if (isDark) Color.White else appColors.textPrimary
                                )
                            )

                            Spacer(modifier = Modifier.height(if (landscape) 12.dp else 16.dp))

                            if (sideBySideFields) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    OutlinedTextField(
                                        value = title,
                                        onValueChange = { title = it },
                                        label = { Text("Playlist Name") },
                                        placeholder = { Text("e.g. Chill Beats Ultra") },
                                        singleLine = true,
                                        colors = fieldColors,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = description,
                                        onValueChange = { description = it },
                                        label = { Text("Description (Optional)") },
                                        placeholder = { Text("High bitrate music collection") },
                                        singleLine = true,
                                        colors = fieldColors,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            } else {
                                OutlinedTextField(
                                    value = title,
                                    onValueChange = { title = it },
                                    label = { Text("Playlist Name") },
                                    placeholder = { Text("e.g. Chill Beats Ultra") },
                                    singleLine = true,
                                    colors = fieldColors,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )

                                Spacer(modifier = Modifier.height(12.dp))

                                OutlinedTextField(
                                    value = description,
                                    onValueChange = { description = it },
                                    label = { Text("Description (Optional)") },
                                    placeholder = { Text("High bitrate music collection") },
                                    colors = fieldColors,
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            Spacer(modifier = Modifier.height(if (landscape) 14.dp else 20.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(onClick = onDismiss) {
                                    Text(
                                        "CANCEL",
                                        color = if (isDark) Color(0xFFCBD5E1) else appColors.textMuted,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                com.example.ui.theme.AccentButton(
                                    onClick = {
                                        if (title.isNotBlank()) {
                                            onConfirm(title.trim(), description.trim())
                                        }
                                    },
                                    enabled = title.isNotBlank(),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = appColors.primaryAccent,
                                        contentColor = appColors.onPrimaryAccent
                                    )
                                ) {
                                    Text("CREATE", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AddToPlaylistDialog(
    track: MusicTrack,
    playlists: List<PlaylistEntity>,
    isDarkMode: Boolean = false,
    onPlaylistSelected: (Long) -> Unit,
    onCreateNewPlaylist: () -> Unit,
    onDismiss: () -> Unit
) {
    val config = LocalConfiguration.current
    val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
    val useLandscapeGrid = landscape && config.screenWidthDp >= 480
    val appColors = rememberPlayerPopupColors()
    val isDark = appColors.isDark
    val dialogShape = RoundedCornerShape(22.dp)

    Dialog(
        onDismissRequest = onDismiss,
        properties = if (landscape) DialogProperties(usePlatformDefaultWidth = false) else DialogProperties()
    ) {
        PlayerPopupTheme(appColors) {
            @Composable
            fun PlaylistPickerTile(playlist: PlaylistEntity, tileModifier: Modifier = Modifier) {
                Row(
                    modifier = tileModifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isDark) Color.White.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.50f)
                        )
                        .border(
                            1.dp,
                            LiquidGlass.specularBorderBrush(appColors, highlightAlpha = 0.28f),
                            RoundedCornerShape(10.dp)
                        )
                        .clickable {
                            onPlaylistSelected(playlist.playlistId)
                            onDismiss()
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                        contentDescription = null,
                        tint = appColors.primaryAccent,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = playlist.title,
                            color = appColors.textPrimary,
                            fontWeight = FontWeight.Medium,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (playlist.description.isNotBlank()) {
                            Text(
                                text = playlist.description,
                                color = appColors.textMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            Box(
                modifier = if (landscape) {
                    Modifier.fillMaxWidth().landscapeSafeHorizontalPadding(true).padding(horizontal = 24.dp, vertical = 12.dp)
                } else {
                    Modifier.fillMaxWidth()
                },
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = dialogShape,
                    color = appColors.cardBackground,
                    modifier = Modifier
                        .testTag("add_to_playlist_popup")
                        .then(
                            if (landscape) {
                                Modifier
                                    .widthIn(max = 560.dp)
                                    .heightIn(max = (config.screenHeightDp - 24).coerceAtLeast(180).dp)
                            } else {
                                Modifier
                            }
                        )
                        .fillMaxWidth()
                        .shadow(
                            elevation = 18.dp,
                            shape = dialogShape,
                            spotColor = Color.Black.copy(alpha = if (isDark) 0.55f else 0.12f),
                            ambientColor = Color.Transparent
                        )
                        .clip(dialogShape)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(if (landscape) 16.dp else 20.dp)
                    ) {
                        if (landscape) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = "Add to Playlist",
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontWeight = FontWeight.Bold,
                                            color = if (isDark) Color.White else appColors.textPrimary
                                        )
                                    )
                                    Text(
                                        text = "\"${track.fullTitle}\" by ${track.artist}",
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            color = appColors.primaryAccent,
                                            fontWeight = FontWeight.Medium
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(
                                            if (isDark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.65f)
                                        )
                                        .border(
                                            1.dp,
                                            LiquidGlass.specularBorderBrush(appColors, highlightAlpha = 0.35f),
                                            RoundedCornerShape(12.dp)
                                        )
                                        .clickable {
                                            onDismiss()
                                            onCreateNewPlaylist()
                                        }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = null,
                                        tint = appColors.primaryAccent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Create New Playlist",
                                        color = appColors.primaryAccent,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        maxLines = 1
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            if (playlists.isEmpty()) {
                                Text(
                                    text = "No custom playlists yet. Create your first one above!",
                                    color = if (isDark) Color(0xFFCBD5E1) else appColors.textMuted,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(vertical = 12.dp)
                                )
                            } else if (useLandscapeGrid) {
                                val rows = remember(playlists) { playlists.chunked(2) }
                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f, fill = false),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    items(rows) { pair ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            pair.forEach { playlist ->
                                                PlaylistPickerTile(playlist, Modifier.weight(1f))
                                            }
                                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f, fill = false),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    items(playlists) { playlist ->
                                        PlaylistPickerTile(playlist, Modifier.fillMaxWidth())
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = onDismiss) {
                                    Text("CLOSE", color = appColors.textMuted)
                                }
                            }
                        } else {
                            Text(
                                text = "Add to Playlist",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = if (isDark) Color.White else appColors.textPrimary
                                )
                            )
                            Text(
                                text = "\"${track.fullTitle}\" by ${track.artist}",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = appColors.primaryAccent,
                                    fontWeight = FontWeight.Medium
                                ),
                                maxLines = 1
                            )

                            Spacer(modifier = Modifier.height(16.dp))

                            // Create new playlist button
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (isDark) Color.White.copy(alpha = 0.07f) else Color.White.copy(alpha = 0.60f)
                                    )
                                    .border(
                                        1.dp,
                                        LiquidGlass.specularBorderBrush(appColors, highlightAlpha = 0.35f),
                                        RoundedCornerShape(12.dp)
                                    )
                                    .clickable {
                                        onDismiss()
                                        onCreateNewPlaylist()
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = null,
                                    tint = appColors.primaryAccent,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = "Create New Playlist",
                                    color = appColors.primaryAccent,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                )
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            if (playlists.isEmpty()) {
                                Text(
                                    text = "No custom playlists yet. Create your first one above!",
                                    color = if (isDark) Color(0xFFCBD5E1) else appColors.textMuted,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(vertical = 12.dp)
                                )
                            } else {
                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(200.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    items(playlists) { playlist ->
                                        PlaylistPickerTile(playlist, Modifier.fillMaxWidth())
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = onDismiss) {
                                    Text("CLOSE", color = appColors.textMuted)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
