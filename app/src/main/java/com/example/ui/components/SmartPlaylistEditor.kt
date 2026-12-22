package com.example.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.local.SmartCondition
import com.example.data.local.SmartField
import com.example.data.local.SmartOperator
import com.example.data.local.SmartPreset
import com.example.data.local.SmartRules
import com.example.data.local.SmartSort
import com.example.ui.theme.AccentButton
import com.example.ui.theme.CanvasDialogSurface
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.accentBrush
import com.example.ui.theme.accentContentMask
import com.example.ui.theme.accentTextStyle
import com.example.ui.theme.clearGlassFrame
import com.example.ui.theme.popupOutline
import com.example.ui.util.ClearLandscapePopupElevation
import com.example.ui.util.ConfigureLandscapeDialogWindow
import com.example.ui.util.landscapeDialogSafePadding

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SmartPlaylistEditor(name: String, initial: SmartRules?, close: () -> Unit, save: (String, SmartRules) -> Unit) {
    val colors = LocalAppColors.current
    val isDark = colors.isDark
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var title by remember { mutableStateOf(name) }
    var rules by remember { mutableStateOf(initial ?: SmartPreset.RECENT.rules) }
    var limit by remember { mutableStateOf(rules.limit.toString()) }

    fun replaceCondition(index: Int, updated: SmartCondition) {
        rules = rules.copy(conditions = rules.conditions.toMutableList().apply { set(index, updated) })
    }

    val prepared = rules.copy(limit = limit.toIntOrNull() ?: 0)
    val dialogShape = RoundedCornerShape(24.dp)
    val surfaceColor = colors.scaffoldBackground

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = colors.primaryAccent,
        unfocusedBorderColor = colors.cardBorder,
        focusedLabelColor = colors.primaryAccent,
        unfocusedLabelColor = colors.textMuted,
        focusedTextColor = if (isDark) Color.White else colors.textPrimary,
        unfocusedTextColor = if (isDark) Color.White else colors.textPrimary,
        cursorColor = colors.primaryAccent,
        focusedContainerColor = if (isDark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.60f),
        unfocusedContainerColor = if (isDark) Color.White.copy(alpha = 0.04f) else Color.White.copy(alpha = 0.40f)
    )

    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        if (landscape) {
            ConfigureLandscapeDialogWindow(clearDimAndElevation = false, edgeToEdge = true)
        }
        CompositionLocalProvider(LocalAppColors provides colors) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(close) { detectTapGestures { close() } }
                    .then(
                        if (landscape) {
                            Modifier.landscapeDialogSafePadding(minHorizontal = 20.dp, minVertical = 12.dp, includeIme = true)
                        } else {
                            Modifier.safeDrawingPadding().imePadding().padding(horizontal = 20.dp, vertical = 16.dp)
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                val wideLayout = maxWidth >= 460.dp
                val maxDialogWidth = minOf(if (maxWidth >= 560.dp) 580.dp else 440.dp, maxWidth)
                val maxDialogHeight = maxHeight.coerceAtLeast(220.dp)

                CanvasDialogSurface(
                    shape = dialogShape,
                    color = surfaceColor,
                    border = colors.popupOutline(),
                    modifier = Modifier
                        .widthIn(max = maxDialogWidth)
                        .fillMaxWidth()
                        .heightIn(max = maxDialogHeight)
                        .pointerInput(Unit) { detectTapGestures { /* keep taps inside */ } }
                        .then(
                            if (landscape) Modifier
                            else Modifier.shadow(
                                elevation = 18.dp,
                                shape = dialogShape,
                                spotColor = Color.Black.copy(alpha = if (isDark) 0.55f else 0.12f),
                                ambientColor = Color.Transparent
                            )
                        )
                        .clip(dialogShape)
                        .testTag("smart_playlist_dialog")
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        // Sticky Header
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = 18.dp,
                                    end = 8.dp,
                                    top = if (landscape) 10.dp else 14.dp,
                                    bottom = 10.dp
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.accentBrush(alpha = if (isDark) 0.20f else 0.12f))
                                    .border(1.dp, colors.accentBrush(alpha = 0.34f), RoundedCornerShape(12.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AutoAwesome,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(19.dp).accentContentMask(surfaceColor)
                                )
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (initial == null) "New Smart Playlist" else "Edit Smart Playlist",
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isDark) Color.White else colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${rules.conditions.size} ${if (rules.conditions.size == 1) "rule" else "rules"} • ${if (rules.any) "Match any" else "Match all"}",
                                    style = accentTextStyle(surfaceColor, MaterialTheme.typography.labelMedium),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            IconButton(
                                onClick = close,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("smart_playlist_close_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Close smart playlist editor",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp).accentContentMask(surfaceColor)
                                )
                            }
                        }

                        HorizontalDivider(
                            color = colors.dividerColor,
                            thickness = 0.75.dp,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )

                        // Scrollable Body
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState())
                                .padding(
                                    horizontal = if (landscape) 16.dp else 18.dp,
                                    vertical = if (landscape) 12.dp else 14.dp
                                ),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedTextField(
                                value = title,
                                onValueChange = { title = it.take(120) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("smart_playlist_name_input"),
                                label = { Text("Playlist Name") },
                                singleLine = true,
                                colors = fieldColors,
                                shape = RoundedCornerShape(12.dp)
                            )

                            val matchedPreset = remember(rules) {
                                SmartPreset.entries.firstOrNull { it.rules == rules }
                            }
                            if (wideLayout) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    SmartChoices(
                                        title = matchedPreset?.let { "Preset: ${it.label}" } ?: "Use a preset",
                                        choices = SmartPreset.entries,
                                        selectedChoice = matchedPreset,
                                        label = { it.label },
                                        modifier = Modifier.weight(1f),
                                        fillWidth = true,
                                        testTag = "smart_playlist_preset_picker"
                                    ) { preset ->
                                        title = preset.label
                                        rules = preset.rules
                                        limit = preset.rules.limit.toString()
                                    }
                                    SmartChoices(
                                        title = if (rules.any) "Match any condition" else "Match all conditions",
                                        choices = listOf(false, true),
                                        selectedChoice = rules.any,
                                        label = { if (it) "Match any condition (OR)" else "Match all conditions (AND)" },
                                        modifier = Modifier.weight(1f),
                                        fillWidth = true,
                                        testTag = "smart_playlist_match_picker"
                                    ) { rules = rules.copy(any = it) }
                                }
                            } else {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    SmartChoices(
                                        title = matchedPreset?.let { "Preset: ${it.label}" } ?: "Use a preset",
                                        choices = SmartPreset.entries,
                                        selectedChoice = matchedPreset,
                                        label = { it.label },
                                        fillWidth = true,
                                        testTag = "smart_playlist_preset_picker"
                                    ) { preset ->
                                        title = preset.label
                                        rules = preset.rules
                                        limit = preset.rules.limit.toString()
                                    }
                                    SmartChoices(
                                        title = if (rules.any) "Match any condition" else "Match all conditions",
                                        choices = listOf(false, true),
                                        selectedChoice = rules.any,
                                        label = { if (it) "Match any condition (OR)" else "Match all conditions (AND)" },
                                        fillWidth = true,
                                        testTag = "smart_playlist_match_picker"
                                    ) { rules = rules.copy(any = it) }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Conditions",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (isDark) Color.White else colors.textPrimary
                                )
                                Text(
                                    text = "${rules.conditions.size} / 12",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted
                                )
                            }

                            rules.conditions.forEachIndexed { index, condition ->
                                val cardShape = RoundedCornerShape(16.dp)
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clearGlassFrame(colors, cardShape)
                                        .padding(start = 12.dp, end = 12.dp, top = if (rules.conditions.size > 1) 4.dp else 10.dp, bottom = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Condition ${index + 1}",
                                            style = accentTextStyle(
                                                surfaceColor,
                                                MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                                            ),
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (rules.conditions.size > 1) {
                                            IconButton(
                                                onClick = {
                                                    rules = rules.copy(
                                                        conditions = rules.conditions.filterIndexed { i, _ -> i != index }
                                                    )
                                                },
                                                modifier = Modifier
                                                    .size(48.dp)
                                                    .testTag("smart_condition_remove_$index")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.DeleteOutline,
                                                    contentDescription = "Remove condition ${index + 1}",
                                                    tint = colors.textMuted,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }

                                    val field = condition.field
                                    val operators = when {
                                        field.flag -> listOf(SmartOperator.IS)
                                        field.text -> listOf(SmartOperator.IS, SmartOperator.CONTAINS)
                                        else -> listOf(SmartOperator.IS, SmartOperator.AT_LEAST, SmartOperator.AT_MOST)
                                    }
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        SmartChoices(
                                            title = field.label,
                                            choices = SmartField.entries,
                                            selectedChoice = field,
                                            label = { it.label },
                                            testTag = "smart_condition_field_$index"
                                        ) { new ->
                                            replaceCondition(index, SmartCondition(new, SmartOperator.IS, if (new.flag) "true" else ""))
                                        }
                                        if (operators.size > 1) {
                                            SmartChoices(
                                                title = condition.operator.label,
                                                choices = operators,
                                                selectedChoice = condition.operator,
                                                label = { it.label },
                                                testTag = "smart_condition_operator_$index"
                                            ) {
                                                replaceCondition(index, condition.copy(operator = it))
                                            }
                                        }
                                        if (field.flag) {
                                            SmartChoices(
                                                title = if (condition.value == "true") "Yes" else "No",
                                                choices = listOf("true", "false"),
                                                selectedChoice = condition.value,
                                                label = { if (it == "true") "Yes" else "No" },
                                                testTag = "smart_condition_flag_$index"
                                            ) {
                                                replaceCondition(index, condition.copy(value = it))
                                            }
                                        }
                                    }
                                    if (!field.flag) {
                                        OutlinedTextField(
                                            value = condition.value,
                                            onValueChange = { replaceCondition(index, condition.copy(value = it.take(120))) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("smart_condition_value_$index"),
                                            label = { Text("Value") },
                                            singleLine = true,
                                            colors = fieldColors,
                                            shape = RoundedCornerShape(12.dp),
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = if (field.text) KeyboardType.Text else KeyboardType.Number
                                            )
                                        )
                                    }
                                }
                            }

                            if (rules.conditions.size < 12) {
                                val addShape = RoundedCornerShape(12.dp)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .minimumInteractiveComponentSize()
                                        .heightIn(min = 48.dp)
                                        .clip(addShape)
                                        .background(colors.accentBrush(alpha = if (isDark) 0.14f else 0.09f))
                                        .border(1.dp, colors.accentBrush(alpha = 0.40f), addShape)
                                        .clickable {
                                            rules = rules.copy(
                                                conditions = rules.conditions + SmartCondition(
                                                    SmartField.ARTIST,
                                                    SmartOperator.CONTAINS,
                                                    ""
                                                )
                                            )
                                        }
                                        .padding(horizontal = 14.dp, vertical = 10.dp)
                                        .testTag("smart_playlist_add_condition"),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp).accentContentMask(surfaceColor)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Add condition",
                                        style = accentTextStyle(
                                            surfaceColor,
                                            MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                                        )
                                    )
                                }
                            }

                            if (wideLayout) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    SmartChoices(
                                        title = "Sort by ${rules.sort.label}",
                                        choices = SmartSort.entries,
                                        selectedChoice = rules.sort,
                                        label = { it.label },
                                        modifier = Modifier.weight(1f),
                                        fillWidth = true,
                                        testTag = "smart_playlist_sort_picker"
                                    ) { rules = rules.copy(sort = it) }
                                    OutlinedTextField(
                                        value = limit,
                                        onValueChange = { limit = it.filter(Char::isDigit).take(4) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("smart_playlist_limit_input"),
                                        label = { Text("Max tracks (1–1000)") },
                                        singleLine = true,
                                        colors = fieldColors,
                                        shape = RoundedCornerShape(12.dp),
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                                    )
                                }
                            } else {
                                SmartChoices(
                                    title = "Sort by ${rules.sort.label}",
                                    choices = SmartSort.entries,
                                    selectedChoice = rules.sort,
                                    label = { it.label },
                                    fillWidth = true,
                                    testTag = "smart_playlist_sort_picker"
                                ) { rules = rules.copy(sort = it) }
                                OutlinedTextField(
                                    value = limit,
                                    onValueChange = { limit = it.filter(Char::isDigit).take(4) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("smart_playlist_limit_input"),
                                    label = { Text("Maximum tracks (1–1000)") },
                                    singleLine = true,
                                    colors = fieldColors,
                                    shape = RoundedCornerShape(12.dp),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                                )
                            }
                        }

                        HorizontalDivider(
                            color = colors.dividerColor,
                            thickness = 0.75.dp,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )

                        // Sticky Footer
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = 18.dp,
                                    vertical = if (landscape) 10.dp else 12.dp
                                ),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = close,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("smart_playlist_cancel_button")
                            ) {
                                Text(
                                    text = "CANCEL",
                                    color = if (isDark) Color(0xFFCBD5E1) else colors.textMuted,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            AccentButton(
                                onClick = { save(title.trim(), prepared) },
                                enabled = title.isNotBlank() && prepared.valid(),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.primaryAccent,
                                    contentColor = colors.onPrimaryAccent
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("smart_playlist_save_button")
                            ) {
                                Text("SAVE", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> SmartChoices(
    title: String,
    choices: List<T>,
    selectedChoice: T?,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    fillWidth: Boolean = false,
    testTag: String? = null,
    selected: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    val colors = LocalAppColors.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val chipShape = RoundedCornerShape(12.dp)
    val surfaceColor = colors.scaffoldBackground

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .then(if (fillWidth) Modifier.fillMaxWidth() else Modifier)
                .minimumInteractiveComponentSize()
                .heightIn(min = 48.dp)
                .clearGlassFrame(colors, chipShape)
                .clickable { open = true }
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
            horizontalArrangement = if (fillWidth) Arrangement.SpaceBetween else Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = accentTextStyle(
                    surfaceColor,
                    MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (fillWidth) Modifier.weight(1f, fill = false) else Modifier
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp).accentContentMask(surfaceColor)
            )
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(18.dp),
            containerColor = surfaceColor,
            tonalElevation = 0.dp,
            shadowElevation = if (landscape) 0.dp else MenuDefaults.ShadowElevation,
            border = colors.popupOutline()
        ) {
            ClearLandscapePopupElevation()
            choices.forEach { choice ->
                val isSelected = choice == selectedChoice
                DropdownMenuItem(
                    text = {
                        Text(
                            text = label(choice),
                            style = if (isSelected) {
                                accentTextStyle(
                                    surfaceColor,
                                    MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                )
                            } else {
                                MaterialTheme.typography.bodyMedium
                            },
                            color = if (isSelected) Color.Unspecified else colors.textPrimary
                        )
                    },
                    trailingIcon = if (isSelected) {
                        {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp).accentContentMask(surfaceColor)
                            )
                        }
                    } else null,
                    onClick = {
                        open = false
                        selected(choice)
                    }
                )
            }
        }
    }
}
