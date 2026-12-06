package com.example.ui.screens.settings

import com.example.ui.theme.accentTextStyle

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SettingsSuggest
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.local.AppLanguage
import com.example.performance.AppDispatchers
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.accentBrush
import com.example.ui.theme.popupOutline
import com.example.ui.theme.bouncyClickable
import com.example.ui.theme.brandGradientMask
import com.example.ui.theme.rememberAccentLabel
import com.example.ui.theme.liquidGlassCard
import com.example.ui.util.landscapeDialogSafePadding
import java.util.Locale
import kotlinx.coroutines.withContext

@Composable
internal fun AppLanguageSetting() {
    val context = LocalContext.current
    val activity = remember(context) { context.activity() }
    var selected by remember(context) { mutableStateOf(AppLanguage.selection(context)) }
    var open by remember { mutableStateOf(false) }
    val colors = LocalAppColors.current
    val systemDefault = stringResource(R.string.app_language_system)
    val title = stringResource(R.string.app_language)
    val selectedName = remember(selected, systemDefault) {
        if (selected.isEmpty()) systemDefault else AppLanguage.nativeName(selected)
    }
    Row(Modifier.fillMaxWidth().liquidGlassCard(colors, shape = RoundedCornerShape(22.dp),
        elevation = 6.dp, translucency = .82f, tintAccent = true)
        .bouncyClickable { open = true }.padding(16.dp).testTag("app_language_setting"),
        verticalAlignment = Alignment.CenterVertically) {
        SettingsOptionIcon(Icons.Default.Language)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = colors.textPrimary, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(selectedName, color = colors.textSecondary,
                style = MaterialTheme.typography.bodySmall)
        }
        Text("›", color = colors.textMuted, style = MaterialTheme.typography.titleLarge)
    }
    if (open) {
        var query by remember { mutableStateOf("") }
        val displayLocale = LocalConfiguration.current.locales[0] ?: Locale.ENGLISH
        val options by produceState(emptyList<AppLanguage.Option>(), displayLocale) {
            value = withContext(AppDispatchers.CpuBounded) { AppLanguage.options(displayLocale) }
        }
        val search = remember(query) { AppLanguage.searchKey(query) }
        val matches = remember(options, search) { options.filter { it.matches(search) } }
        val showSystem = search.isEmpty() || search in AppLanguage.searchKey(systemDefault) || search in "system default"
        fun choose(tag: String) {
            open = false
            activity?.let { AppLanguage.set(it, tag); selected = tag }
        }
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        Dialog(
            onDismissRequest = { open = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            if (landscape) {
                com.example.ui.util.ConfigureLandscapeDialogWindow(clearDimAndElevation = false, edgeToEdge = true)
            }
            val hostSafe = if (landscape) {
                Modifier.landscapeDialogSafePadding(minHorizontal = 20.dp, minVertical = 12.dp, includeIme = true)
            } else {
                Modifier.safeDrawingPadding().imePadding().padding(16.dp)
            }
            BoxWithConstraints(Modifier.fillMaxSize().then(hostSafe)
                .pointerInput(Unit) { detectTapGestures(onTap = { open = false }) },
                contentAlignment = Alignment.Center) {
                val wideLandscape = landscape && maxWidth >= 520.dp
                Surface(Modifier.widthIn(max = if (wideLandscape) 600.dp else 380.dp).fillMaxWidth()
                    .then(if (landscape) Modifier.heightIn(max = maxHeight) else Modifier)
                    .pointerInput(Unit) { detectTapGestures(onTap = {}) },
                    shape = RoundedCornerShape(26.dp), color = colors.scaffoldBackground,
                    shadowElevation = if (landscape) 0.dp else 16.dp,
                    border = colors.popupOutline()) {
                    if (landscape) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, fontWeight = FontWeight.Bold)
                                OutlinedTextField(
                                    value = query, onValueChange = { query = it },
                                    modifier = Modifier.weight(1f).testTag("app_language_search"),
                                    placeholder = { Text(stringResource(R.string.app_language_search)) },
                                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                    singleLine = true, shape = RoundedCornerShape(14.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = colors.primaryAccent, unfocusedBorderColor = colors.cardBorder,
                                        cursorColor = colors.primaryAccent
                                    )
                                )
                                TextButton(onClick = { open = false }) {
                                    Text(stringResource(R.string.app_language_close), style = accentTextStyle())
                                }
                            }
                            if (wideLandscape) {
                                val rows = remember(matches) { matches.chunked(2) }
                                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).selectableGroup().testTag("app_language_list"),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (showSystem) item("system") {
                                        LanguageRow("", systemDefault, subtitle = null, selected = selected.isEmpty(), onSelect = ::choose)
                                    }
                                    items(rows, key = { it.first().tag }, contentType = { "language_row" }) { pair ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            pair.forEach { option ->
                                                val subtitle = if (!option.hasInterfaceTranslation) stringResource(R.string.app_language_interface_fallback)
                                                    else option.name.takeUnless { it.equals(option.nativeName, ignoreCase = true) }
                                                Box(Modifier.weight(1f)) {
                                                    LanguageRow(option.tag, option.nativeName, subtitle, selected == option.tag, ::choose)
                                                }
                                            }
                                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                                        }
                                    }
                                    if (options.isNotEmpty() && matches.isEmpty() && !showSystem) item("empty") {
                                        Text(stringResource(R.string.app_language_no_results),
                                            Modifier.padding(12.dp), color = colors.textSecondary)
                                    }
                                }
                            } else {
                                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).selectableGroup().testTag("app_language_list"),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (showSystem) item("system") {
                                        LanguageRow("", systemDefault, subtitle = null, selected = selected.isEmpty(), onSelect = ::choose)
                                    }
                                    items(matches, key = { it.tag }, contentType = { "language" }) { option ->
                                        val subtitle = if (!option.hasInterfaceTranslation) stringResource(R.string.app_language_interface_fallback)
                                            else option.name.takeUnless { it.equals(option.nativeName, ignoreCase = true) }
                                        LanguageRow(option.tag, option.nativeName, subtitle, selected == option.tag, ::choose)
                                    }
                                    if (options.isNotEmpty() && matches.isEmpty() && !showSystem) item("empty") {
                                        Text(stringResource(R.string.app_language_no_results),
                                            Modifier.padding(12.dp), color = colors.textSecondary)
                                    }
                                }
                            }
                        }
                    } else {
                        Column(Modifier.heightIn(max = 470.dp).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(title, style = MaterialTheme.typography.titleLarge, color = colors.textPrimary, fontWeight = FontWeight.Bold)
                            OutlinedTextField(
                                value = query, onValueChange = { query = it },
                                modifier = Modifier.fillMaxWidth().testTag("app_language_search"),
                                placeholder = { Text(stringResource(R.string.app_language_search)) },
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                singleLine = true, shape = RoundedCornerShape(16.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = colors.primaryAccent, unfocusedBorderColor = colors.cardBorder,
                                    cursorColor = colors.primaryAccent
                                )
                            )
                            LazyColumn(Modifier.fillMaxWidth().weight(1f).selectableGroup().testTag("app_language_list"),
                                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (showSystem) item("system") {
                                    LanguageRow("", systemDefault, subtitle = null, selected = selected.isEmpty(), onSelect = ::choose)
                                }
                                items(matches, key = { it.tag }, contentType = { "language" }) { option ->
                                    val subtitle = if (!option.hasInterfaceTranslation) stringResource(R.string.app_language_interface_fallback)
                                        else option.name.takeUnless { it.equals(option.nativeName, ignoreCase = true) }
                                    LanguageRow(option.tag, option.nativeName, subtitle, selected == option.tag, ::choose)
                                }
                                if (options.isNotEmpty() && matches.isEmpty() && !showSystem) item("empty") {
                                    Text(stringResource(R.string.app_language_no_results),
                                        Modifier.padding(12.dp), color = colors.textSecondary)
                                }
                            }
                            TextButton(onClick = { open = false }, modifier = Modifier.align(Alignment.End)) {
                                Text(stringResource(R.string.app_language_close), style = accentTextStyle())
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguageRow(tag: String, label: String, subtitle: String?, selected: Boolean, onSelect: (String) -> Unit) {
    val colors = LocalAppColors.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
        .then(if (selected) Modifier.background(colors.accentBrush(alpha = .14f)) else Modifier)
        .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(tag) })
        .padding(14.dp).testTag("app_language_${tag.ifEmpty { "system" }}"),
        verticalAlignment = Alignment.CenterVertically) {
        if (tag.isEmpty()) {
            SettingsOptionIcon(Icons.Default.SettingsSuggest, size = SettingsPickerIconSize)
        } else {
            SettingsOptionCode(tag.substringBefore('-').uppercase(java.util.Locale.ROOT))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
            if (subtitle != null) Text(subtitle, color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
        }
        if (selected) Icon(Icons.Default.Check, null, tint = Color.White,
            modifier = Modifier.size(20.dp).brandGradientMask(rememberAccentLabel()))
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
