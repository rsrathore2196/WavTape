package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.data.local.PlaylistEntity
import com.example.data.local.SmartCondition
import com.example.data.local.SmartConditionGroup
import com.example.data.local.SmartField
import com.example.data.local.SmartOperator
import com.example.data.local.SmartPreset
import com.example.data.local.SmartPreviewResult
import com.example.data.local.SmartRules
import com.example.data.local.SmartSort
import com.example.data.local.TrackEntity
import com.example.data.model.isLocalTrackIdOrSource
import com.example.ui.theme.AccentButton
import com.example.ui.theme.AccentSwitch
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.accentBrush
import com.example.ui.theme.accentContentMask
import com.example.ui.theme.accentTextStyle
import com.example.ui.theme.liquidGlassSwitchColors
import com.example.ui.theme.onAccentGradient
import com.example.ui.theme.popupOutline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal sealed interface SmartPreviewState {
    data object WaitingForRules : SmartPreviewState
    data object Loading : SmartPreviewState
    data class Ready(val result: SmartPreviewResult) : SmartPreviewState
    data class Error(val message: String) : SmartPreviewState
}

@Composable
internal fun SmartPlaylistEditor(
    name: String,
    initial: SmartRules?,
    availablePlaylists: List<PlaylistEntity> = emptyList(),
    currentPlaylistId: Long? = null,
    loadPreview: (suspend (SmartRules) -> SmartPreviewResult)? = null,
    close: () -> Unit,
    save: (String, SmartRules) -> Unit
) {
    val colors = LocalAppColors.current
    var title by remember { mutableStateOf(name) }
    var rules by remember { mutableStateOf(initial ?: SmartPreset.RECENT.rules) }
    var limit by remember { mutableStateOf(rules.limit.toString()) }
    var previewRetry by remember { mutableIntStateOf(0) }
    var previewState by remember { mutableStateOf<SmartPreviewState>(SmartPreviewState.WaitingForRules) }

    val selectablePlaylists = remember(availablePlaylists, currentPlaylistId) {
        availablePlaylists.filter { it.playlistId != currentPlaylistId }
    }
    val playlistNames = remember(selectablePlaylists) {
        selectablePlaylists.associate { it.playlistId to it.title }
    }

    val prepared = remember(rules, limit) {
        rules.copy(limit = limit.toIntOrNull() ?: 0)
    }
    val rulesValid = prepared.valid()

    // Debounced, cancellation-safe live preview using the exact SmartRuleMatcher engine.
    LaunchedEffect(prepared, previewRetry, loadPreview) {
        if (loadPreview == null) return@LaunchedEffect
        if (!prepared.valid()) {
            previewState = SmartPreviewState.WaitingForRules
            return@LaunchedEffect
        }
        previewState = SmartPreviewState.Loading
        delay(220L)
        previewState = try {
            SmartPreviewState.Ready(loadPreview(prepared))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            SmartPreviewState.Error("Could not load preview.")
        }
    }

    fun replaceCondition(index: Int, updated: SmartCondition) {
        rules = rules.copy(conditions = rules.conditions.toMutableList().apply { set(index, updated) })
    }

    fun replaceGroup(groupIndex: Int, updated: SmartConditionGroup) {
        rules = rules.copy(groups = rules.groups.toMutableList().apply { set(groupIndex, updated) })
    }

    val dialogShape = RoundedCornerShape(26.dp)
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = colors.textPrimary,
        unfocusedTextColor = colors.textPrimary,
        focusedBorderColor = colors.primaryAccent,
        unfocusedBorderColor = colors.cardBorder,
        focusedLabelColor = colors.primaryAccent,
        unfocusedLabelColor = colors.textSecondary,
        cursorColor = colors.primaryAccent,
        focusedContainerColor = colors.cardBackground.copy(alpha = 0.55f),
        unfocusedContainerColor = colors.cardBackground.copy(alpha = 0.40f)
    )

    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = dialogShape,
            color = colors.scaffoldBackground,
            tonalElevation = 0.dp,
            shadowElevation = 12.dp,
            border = colors.popupOutline(),
            modifier = Modifier
                .safeDrawingPadding()
                .imePadding()
                .widthIn(max = 580.dp)
                .fillMaxWidth(0.94f)
                .heightIn(max = 720.dp)
                .padding(vertical = 16.dp)
                .testTag("smart_playlist_editor")
        ) {
            Column(Modifier.fillMaxWidth()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.accentBrush(alpha = 0.08f, over = colors.scaffoldBackground))
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(colors.accentBrush(alpha = 0.18f, over = colors.cardBackground)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(19.dp).accentContentMask(colors.cardBackground)
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (initial == null) "New Smart Playlist" else "Edit Smart Playlist",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "Updates automatically with your library",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary
                        )
                    }
                    IconButton(
                        onClick = close,
                        modifier = Modifier.size(48.dp).testTag("smart_playlist_close_button")
                    ) {
                        Icon(Icons.Default.Close, "Close", tint = colors.textSecondary, modifier = Modifier.size(18.dp))
                    }
                }
                HorizontalDivider(color = colors.cardBorder.copy(alpha = 0.6f))

                // Scrollable body
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Playlist Name
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it.take(120) },
                        modifier = Modifier.fillMaxWidth().testTag("smart_playlist_name_input"),
                        label = { Text("Playlist name") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        colors = fieldColors
                    )

                    // Quick Presets
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SectionLabel("Quick presets")
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SmartPreset.entries.forEach { preset ->
                                val active = rules.conditions == preset.rules.conditions &&
                                    rules.any == preset.rules.any &&
                                    rules.groups.isEmpty()
                                SmartPillChip(
                                    label = preset.label,
                                    selected = active,
                                    onClick = {
                                        if (title.isBlank() || SmartPreset.entries.any { it.label == title }) {
                                            title = preset.label
                                        }
                                        rules = preset.rules
                                        limit = preset.rules.limit.toString()
                                    }
                                )
                            }
                        }
                    }

                    // Live Preview Card
                    if (loadPreview != null) {
                        SmartPreviewCard(
                            state = previewState,
                            limit = prepared.limit,
                            onRetry = { previewRetry++ }
                        )
                    }

                    // Top-level Match Mode (AND / OR)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        SectionLabel("Rules")
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmartPillChip("Match ALL", !rules.any, { rules = rules.copy(any = false) })
                            SmartPillChip("Match ANY", rules.any, { rules = rules.copy(any = true) })
                        }
                    }

                    // Conditions
                    rules.conditions.forEachIndexed { index, condition ->
                        SmartConditionCard(
                            condition = condition,
                            playlists = selectablePlaylists,
                            playlistNames = playlistNames,
                            canRemove = rules.conditions.size > 1 || rules.groups.isNotEmpty(),
                            fieldColors = fieldColors,
                            valueTag = "smart_condition_value_$index",
                            onChange = { replaceCondition(index, it) },
                            onRemove = {
                                val next = rules.conditions.filterIndexed { i, _ -> i != index }
                                if (next.isNotEmpty()) rules = rules.copy(conditions = next)
                                else if (rules.groups.isNotEmpty()) {
                                    val promoted = rules.groups.first()
                                    rules = rules.copy(
                                        conditions = promoted.conditions,
                                        any = promoted.any,
                                        groups = rules.groups.drop(1)
                                    )
                                }
                            }
                        )
                    }

                    // Nested Condition Groups
                    rules.groups.forEachIndexed { groupIndex, group ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = colors.cardBackground.copy(alpha = 0.65f),
                            border = BorderStroke(1.dp, colors.accentBrush(alpha = 0.30f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(colors.accentBrush(alpha = 0.05f, over = Color.Transparent))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Group ${groupIndex + 1}",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.textPrimary
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        SmartPillChip("ALL", !group.any, { replaceGroup(groupIndex, group.copy(any = false)) })
                                        SmartPillChip("ANY", group.any, { replaceGroup(groupIndex, group.copy(any = true)) })
                                        IconButton(
                                            onClick = { rules = rules.copy(groups = rules.groups.filterIndexed { i, _ -> i != groupIndex }) },
                                            modifier = Modifier.size(28.dp)
                                        ) {
                                            Icon(Icons.Default.Close, "Remove group", tint = colors.textMuted, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                                group.conditions.forEachIndexed { condIndex, cond ->
                                    SmartConditionCard(
                                        condition = cond,
                                        playlists = selectablePlaylists,
                                        playlistNames = playlistNames,
                                        canRemove = group.conditions.size > 1,
                                        fieldColors = fieldColors,
                                        onChange = { updated ->
                                            val updatedList = group.conditions.toMutableList().apply { set(condIndex, updated) }
                                            replaceGroup(groupIndex, group.copy(conditions = updatedList))
                                        },
                                        onRemove = {
                                            replaceGroup(groupIndex, group.copy(conditions = group.conditions.filterIndexed { i, _ -> i != condIndex }))
                                        }
                                    )
                                }
                                if (group.conditions.size < 6) {
                                    TextButton(
                                        onClick = {
                                            replaceGroup(
                                                groupIndex,
                                                group.copy(conditions = group.conditions + SmartCondition(SmartField.GENRE, SmartOperator.CONTAINS, ""))
                                            )
                                        },
                                        modifier = Modifier.height(32.dp)
                                    ) {
                                        Icon(Icons.Default.Add, null, tint = Color.White, modifier = Modifier.size(15.dp).accentContentMask(colors.cardBackground))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Add rule to group", style = accentTextStyle(colors.cardBackground, MaterialTheme.typography.labelMedium))
                                    }
                                }
                            }
                        }
                    }

                    // Add condition / group buttons
                    val totalConditions = rules.conditions.size + rules.groups.sumOf { it.conditions.size }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (totalConditions < 24) {
                            TextButton(
                                onClick = {
                                    rules = rules.copy(
                                        conditions = rules.conditions + SmartCondition(SmartField.ARTIST, SmartOperator.CONTAINS, "")
                                    )
                                },
                                modifier = Modifier.testTag("smart_add_condition")
                            ) {
                                Icon(Icons.Default.Add, null, tint = Color.White, modifier = Modifier.size(16.dp).accentContentMask(colors.scaffoldBackground))
                                Spacer(Modifier.width(4.dp))
                                Text("Add rule", style = accentTextStyle(colors.scaffoldBackground, MaterialTheme.typography.labelLarge))
                            }
                        }
                        if (rules.groups.size < 4 && totalConditions < 24) {
                            TextButton(
                                onClick = {
                                    rules = rules.copy(
                                        groups = rules.groups + SmartConditionGroup(
                                            conditions = listOf(SmartCondition(SmartField.GENRE, SmartOperator.CONTAINS, "")),
                                            any = true
                                        )
                                    )
                                },
                                modifier = Modifier.testTag("smart_add_group")
                            ) {
                                Icon(Icons.Default.Add, null, tint = Color.White, modifier = Modifier.size(16.dp).accentContentMask(colors.scaffoldBackground))
                                Spacer(Modifier.width(4.dp))
                                Text("Add group", style = accentTextStyle(colors.scaffoldBackground, MaterialTheme.typography.labelLarge))
                            }
                        }
                    }

                    HorizontalDivider(color = colors.cardBorder.copy(alpha = 0.5f))

                    // Sorting, Shuffle, Rotation & Limit
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SectionLabel("Order & limits")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            SmartDropdownPill(
                                label = "Sort: ${rules.sort.label}",
                                choices = SmartSort.entries,
                                itemLabel = { it.label },
                                modifier = Modifier.weight(1f),
                                onSelect = { selected ->
                                    rules = if (selected == SmartSort.RANDOM && rules.shuffleSeed == 0L) {
                                        rules.copy(sort = selected, shuffleSeed = System.nanoTime().takeIf { it != 0L } ?: 1L)
                                    } else {
                                        rules.copy(sort = selected)
                                    }
                                }
                            )
                            if (rules.sort == SmartSort.RANDOM) {
                                Surface(
                                    onClick = {
                                        val next = System.nanoTime() xor (rules.shuffleSeed * 6364136223846793005L + 1L)
                                        rules = rules.copy(shuffleSeed = if (next == 0L) 1L else next)
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color.Transparent,
                                    border = BorderStroke(1.dp, colors.accentBrush(alpha = 0.5f)),
                                    modifier = Modifier.height(40.dp).testTag("smart_reshuffle")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(Icons.Default.Shuffle, "New shuffle", tint = Color.White, modifier = Modifier.size(16.dp).accentContentMask(colors.scaffoldBackground))
                                        Text("Shuffle", style = accentTextStyle(colors.scaffoldBackground, MaterialTheme.typography.labelMedium))
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    "Smart rotation",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.textPrimary
                                )
                                Text(
                                    "Spread artists and deprioritize tracks heard in the last 24h",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary
                                )
                            }
                            AccentSwitch(
                                checked = rules.avoidRepeats,
                                onCheckedChange = { rules = rules.copy(avoidRepeats = it) },
                                colors = liquidGlassSwitchColors(colors)
                            )
                        }

                        OutlinedTextField(
                            value = limit,
                            onValueChange = { limit = it.filter(Char::isDigit).take(4) },
                            modifier = Modifier.fillMaxWidth().testTag("smart_playlist_limit"),
                            label = { Text("Maximum tracks (1–1000)") },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = fieldColors
                        )
                    }
                }

                HorizontalDivider(color = colors.cardBorder.copy(alpha = 0.6f))

                // Footer Buttons
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = close,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("smart_playlist_cancel_button")
                    ) {
                        Text("Cancel", color = colors.textSecondary)
                    }
                    Spacer(Modifier.width(8.dp))
                    AccentButton(
                        onClick = { save(title.trim(), prepared) },
                        enabled = title.isNotBlank() && rulesValid,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.heightIn(min = 48.dp).testTag("smart_playlist_save")
                    ) {
                        Text(
                            text = if (initial == null) "Create" else "Save",
                            fontWeight = FontWeight.Bold,
                            color = if (title.isNotBlank() && rulesValid) colors.onAccentGradient else colors.textMuted
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SmartPreviewCard(
    state: SmartPreviewState,
    limit: Int,
    onRetry: () -> Unit
) {
    val colors = LocalAppColors.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.cardBackground.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, colors.accentBrush(alpha = 0.38f)),
        modifier = Modifier.fillMaxWidth().testTag("smart_preview_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.accentBrush(alpha = 0.06f, over = Color.Transparent))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(15.dp).accentContentMask(colors.cardBackground)
                    )
                    Text(
                        text = "Live Preview",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                }
                when (state) {
                    is SmartPreviewState.Ready -> {
                        val badge = if (state.result.totalMatches > state.result.matchedCount && limit > 0) {
                            "${state.result.matchedCount} of ${state.result.totalMatches}"
                        } else {
                            "${state.result.matchedCount} ${if (state.result.matchedCount == 1) "track" else "tracks"}"
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(colors.accentBrush())
                                .padding(horizontal = 9.dp, vertical = 3.dp)
                                .testTag("smart_preview_count")
                        ) {
                            Text(badge, color = colors.onAccentGradient, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    SmartPreviewState.Loading -> CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = colors.primaryAccent
                    )
                    else -> Unit
                }
            }

            when (state) {
                SmartPreviewState.WaitingForRules -> Text(
                    "Complete rule values to preview matching tracks.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )
                SmartPreviewState.Loading -> Text(
                    "Scanning matching tracks…",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
                is SmartPreviewState.Error -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(state.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = onRetry) {
                        Text("Retry", style = accentTextStyle(colors.cardBackground, MaterialTheme.typography.labelMedium))
                    }
                }
                is SmartPreviewState.Ready -> {
                    if (state.result.samples.isEmpty()) {
                        Text(
                            "No tracks match these rules yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            modifier = Modifier.testTag("smart_preview_empty")
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            state.result.samples.take(4).forEach { track ->
                                SmartPreviewTrackRow(track)
                            }
                            if (state.result.matchedCount > 4) {
                                Text(
                                    "+${state.result.matchedCount - 4} more matching tracks",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted,
                                    modifier = Modifier.padding(top = 2.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmartPreviewTrackRow(track: TrackEntity) {
    val colors = LocalAppColors.current
    val isLocal = isLocalTrackIdOrSource(track.id, track.source)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(colors.accentBrush(alpha = 0.14f, over = colors.cardBackground)),
            contentAlignment = Alignment.Center
        ) {
            if (track.coverUrl.isNotBlank()) {
                AsyncImage(
                    model = track.coverUrl,
                    contentDescription = track.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(34.dp)
                )
            } else {
                Icon(
                    Icons.Default.MusicNote,
                    contentDescription = null,
                    tint = colors.primaryAccent,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                color = colors.textPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                listOf(track.artist, track.album.takeIf { it.isNotBlank() && !it.equals("Unknown", true) })
                    .filterNotNull()
                    .filter(String::isNotBlank)
                    .joinToString(" · "),
                color = colors.textSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (isLocal) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = colors.cardBackground,
                border = BorderStroke(0.75.dp, colors.accentBrush(alpha = 0.35f))
            ) {
                Text(
                    "Local",
                    color = colors.textSecondary,
                    fontSize = 10.sp,
                    modifier = Modifier
                        .background(colors.accentBrush(alpha = 0.10f, over = Color.Transparent))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun SmartConditionCard(
    condition: SmartCondition,
    playlists: List<PlaylistEntity>,
    playlistNames: Map<Long, String>,
    canRemove: Boolean,
    fieldColors: androidx.compose.material3.TextFieldColors,
    onChange: (SmartCondition) -> Unit,
    onRemove: () -> Unit,
    valueTag: String = ""
) {
    val colors = LocalAppColors.current
    val field = condition.field
    val operators = remember(field) { field.allowedOperators() }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.cardBackground.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, colors.cardBorder.copy(alpha = 0.75f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SmartDropdownPill(
                    label = field.label,
                    choices = SmartField.entries,
                    itemLabel = { it.label },
                    modifier = Modifier.weight(1f),
                    onSelect = { newField ->
                        val nextOp = newField.allowedOperators().first()
                        val nextVal = when {
                            newField.flag -> "true"
                            newField.playlist -> playlists.firstOrNull()?.playlistId?.toString().orEmpty()
                            else -> ""
                        }
                        onChange(SmartCondition(newField, nextOp, nextVal))
                    }
                )
                if (operators.size > 1) {
                    SmartDropdownPill(
                        label = condition.operator.label,
                        choices = operators,
                        itemLabel = { it.label },
                        modifier = Modifier.weight(1f),
                        onSelect = { nextOp ->
                            val nextVal = if (!nextOp.requiresValue) "" else condition.value
                            onChange(condition.copy(operator = nextOp, value = nextVal))
                        }
                    )
                }
                if (canRemove) {
                    IconButton(onClick = onRemove, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, "Remove rule", tint = colors.textMuted, modifier = Modifier.size(16.dp))
                    }
                }
            }

            when {
                !condition.operator.requiresValue -> Text(
                    text = if (condition.operator == SmartOperator.NEVER_PLAYED) "Matches tracks with no recorded plays."
                    else "Checks whether this field has a value.",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
                field.flag -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmartPillChip("Yes", condition.value == "true", { onChange(condition.copy(value = "true")) })
                    SmartPillChip("No", condition.value == "false", { onChange(condition.copy(value = "false")) })
                }
                field.playlist -> {
                    if (playlists.isEmpty()) {
                        Text(
                            "No other playlists available to reference yet.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted
                        )
                    } else {
                        val selectedTitle = condition.value.toLongOrNull()?.let(playlistNames::get) ?: "Select playlist"
                        SmartDropdownPill(
                            label = selectedTitle,
                            choices = playlists,
                            itemLabel = { it.title },
                            modifier = Modifier.fillMaxWidth(),
                            onSelect = { onChange(condition.copy(value = it.playlistId.toString())) }
                        )
                    }
                }
                else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (field == SmartField.CODEC) {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("FLAC", "ALAC", "WAV", "PCM", "DSD", "AAC", "OPUS", "MP3").forEach { codec ->
                                SmartPillChip(
                                    label = codec,
                                    selected = condition.value.equals(codec, ignoreCase = true),
                                    onClick = { onChange(condition.copy(value = codec)) }
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = condition.value,
                        onValueChange = { onChange(condition.copy(value = it.take(120))) },
                        modifier = Modifier.fillMaxWidth().then(
                            if (valueTag.isNotEmpty()) Modifier.testTag(valueTag) else Modifier
                        ),
                        label = {
                            Text(
                                when {
                                    condition.operator in setOf(SmartOperator.WITHIN_LAST_DAYS, SmartOperator.NOT_WITHIN_LAST_DAYS) -> "Days"
                                    field == SmartField.BITRATE -> "kbps"
                                    field == SmartField.SAMPLE_RATE -> "Hz (e.g. 96000)"
                                    field == SmartField.BIT_DEPTH -> "Bits (e.g. 24)"
                                    else -> "Value"
                                }
                            )
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (field.text) KeyboardType.Text else KeyboardType.Number
                        ),
                        colors = fieldColors
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    val colors = LocalAppColors.current
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.6.sp,
        color = colors.textMuted
    )
}

@Composable
private fun SmartPillChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = Color.Transparent,
        border = if (selected) null else BorderStroke(1.dp, colors.cardBorder.copy(alpha = 0.85f)),
        modifier = modifier
            .height(32.dp)
            .clip(RoundedCornerShape(50))
            .then(
                if (selected) Modifier.background(colors.accentBrush(), RoundedCornerShape(50))
                else Modifier.background(colors.cardBackground.copy(alpha = 0.65f), RoundedCornerShape(50))
            )
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) colors.onAccentGradient else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun <T> SmartDropdownPill(
    label: String,
    choices: List<T>,
    itemLabel: (T) -> String,
    modifier: Modifier = Modifier,
    onSelect: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    val colors = LocalAppColors.current
    Box(modifier) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = colors.scaffoldBackground.copy(alpha = 0.72f),
            border = BorderStroke(1.dp, colors.accentBrush(alpha = 0.35f)),
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable { open = true }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            containerColor = colors.scaffoldBackground,
            modifier = Modifier.border(colors.popupOutline(), RoundedCornerShape(14.dp))
        ) {
            choices.forEach { choice ->
                DropdownMenuItem(
                    text = {
                        Text(
                            itemLabel(choice),
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    },
                    onClick = {
                        open = false
                        onSelect(choice)
                    }
                )
            }
        }
    }
}
