package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import com.example.data.local.SmartCondition
import com.example.data.local.SmartField
import com.example.data.local.SmartOperator
import com.example.data.local.SmartPreset
import com.example.data.local.SmartRules
import com.example.data.local.SmartSort
import com.example.ui.theme.LocalAppColors

@Composable
internal fun SmartPlaylistEditor(name: String, initial: SmartRules?, close: () -> Unit, save: (String, SmartRules) -> Unit) {
    val colors = LocalAppColors.current
    var title by remember { mutableStateOf(name) }
    var rules by remember { mutableStateOf(initial ?: SmartPreset.RECENT.rules) }
    var limit by remember { mutableStateOf(rules.limit.toString()) }
    fun replaceCondition(index: Int, updated: SmartCondition) {
        rules = rules.copy(conditions = rules.conditions.toMutableList().apply { set(index, updated) })
    }
    val prepared = rules.copy(limit = limit.toIntOrNull() ?: 0)
    AlertDialog(
        onDismissRequest = close,
        containerColor = colors.scaffoldBackground,
        shape = RoundedCornerShape(24.dp),
        tonalElevation = 0.dp,
        title = { Text(if (initial == null) "New smart playlist" else "Edit smart playlist") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(title, { title = it.take(120) }, Modifier.fillMaxWidth(),
                    label = { Text("Name") }, singleLine = true)
                SmartChoices("Use a preset", SmartPreset.entries, { it.label }) { preset ->
                    title = preset.label
                    rules = preset.rules
                    limit = preset.rules.limit.toString()
                }
                SmartChoices(if (rules.any) "Match any condition" else "Match all conditions", listOf(false, true),
                    { if (it) "Match any condition (OR)" else "Match all conditions (AND)" }) { rules = rules.copy(any = it) }
                rules.conditions.forEachIndexed { index, condition ->
                    Text("Condition ${index + 1}", style = MaterialTheme.typography.labelMedium)
                    val field = condition.field
                    val operators = when {
                        field.flag -> listOf(SmartOperator.IS)
                        field.text -> listOf(SmartOperator.IS, SmartOperator.CONTAINS)
                        else -> listOf(SmartOperator.IS, SmartOperator.AT_LEAST, SmartOperator.AT_MOST)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SmartChoices(field.label, SmartField.entries, { it.label }) { new ->
                            replaceCondition(index, SmartCondition(new, SmartOperator.IS, if (new.flag) "true" else ""))
                        }
                        if (operators.size > 1) SmartChoices(condition.operator.label, operators, { it.label }) {
                            replaceCondition(index, condition.copy(operator = it))
                        }
                    }
                    if (field.flag) {
                        SmartChoices(if (condition.value == "true") "Yes" else "No", listOf("true", "false"),
                            { if (it == "true") "Yes" else "No" }) {
                            replaceCondition(index, condition.copy(value = it))
                        }
                    } else OutlinedTextField(condition.value, { replaceCondition(index, condition.copy(value = it.take(120))) },
                        Modifier.fillMaxWidth(), label = { Text("Value") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = if (field.text) KeyboardType.Text else KeyboardType.Number))
                    if (rules.conditions.size > 1) TextButton(onClick = {
                        rules = rules.copy(conditions = rules.conditions.filterIndexed { i, _ -> i != index })
                    }) { Text("Remove condition") }
                }
                if (rules.conditions.size < 12) TextButton(onClick = {
                    rules = rules.copy(conditions = rules.conditions + SmartCondition(SmartField.ARTIST, SmartOperator.CONTAINS, ""))
                }) { Text("Add condition") }
                SmartChoices("Sort by ${rules.sort.label}", SmartSort.entries, { it.label }) { rules = rules.copy(sort = it) }
                OutlinedTextField(limit, { limit = it.filter(Char::isDigit).take(4) }, Modifier.fillMaxWidth(),
                    label = { Text("Maximum tracks (1–1000)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
        },
        confirmButton = { TextButton(onClick = { save(title.trim(), prepared) }, enabled = title.isNotBlank() && prepared.valid()) { Text("Save") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } }
    )
}

@Composable
private fun <T> SmartChoices(title: String, choices: List<T>, label: (T) -> String, selected: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val colors = LocalAppColors.current
    Box {
        TextButton(onClick = { open = true }) { Text(title, color = colors.primaryAccent) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = colors.scaffoldBackground) {
            choices.forEach { choice ->
                DropdownMenuItem(text = { Text(label(choice)) }, onClick = { open = false; selected(choice) })
            }
        }
    }
}
