package com.example.ui.components

import androidx.compose.foundation.background
import com.example.ui.theme.AccentButton
import com.example.ui.theme.AccentRadioButton
import com.example.ui.theme.accentBrush
import com.example.ui.theme.brandGradient
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.example.data.local.LyricsTranslationLanguages
import com.example.performance.AppDispatchers
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.util.landscapeDialogSafePadding
import com.example.ui.util.landscapeSafeHorizontalPadding
import kotlinx.coroutines.withContext

/** Uses the provider picker's window, surface and platform dialog transition. Selection is staged until Submit. */
@Composable
internal fun LyricsTranslationLanguagePopup(
    currentLanguageTag: String,
    onSelectLanguage: (String) -> Unit,
    onDismissRequest: () -> Unit,
    appColors: AppThemeColors = LocalAppColors.current
) {
    val configuration = LocalConfiguration.current
    val locale = configuration.locales[0]
    val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable(currentLanguageTag) { mutableStateOf(currentLanguageTag) }
    var options by remember(locale) { mutableStateOf<List<LyricsTranslationLanguages.Option>>(emptyList()) }
    LaunchedEffect(locale) {
        options = withContext(AppDispatchers.CpuBounded) { LyricsTranslationLanguages.options(locale) }
    }
    val panelColor = appColors.scaffoldBackground
    val accent = remember(appColors, panelColor) { appColors.brandGradient(panelColor) }
    val filtered = remember(options, query) { options.filter { it.matches(query) } }
    Dialog(onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        if (landscape) {
            com.example.ui.util.ConfigureLandscapeDialogWindow(clearDimAndElevation = true, edgeToEdge = true)
        } else {
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            DisposableEffect(window) {
                val prevBackground = window?.decorView?.background
                val prevFlags = window?.attributes?.flags ?: 0
                val prevDim = window?.attributes?.dimAmount ?: 0f
                window?.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
                window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                window?.setDimAmount(0f)
                onDispose {
                    window?.let { w ->
                        w.setBackgroundDrawable(prevBackground)
                        val attrs = w.attributes
                        attrs.flags = prevFlags
                        attrs.dimAmount = prevDim
                        w.attributes = attrs
                    }
                }
            }
        }
        val boxSafeModifier = if (landscape) {
            Modifier.landscapeDialogSafePadding(minHorizontal = 12.dp, minVertical = 10.dp, includeIme = true)
        } else {
            Modifier.safeDrawingPadding().imePadding()
        }
        BoxWithConstraints(Modifier.fillMaxSize().then(boxSafeModifier).clickable(
            interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismissRequest),
            contentAlignment = Alignment.Center) {
            val compact = maxHeight < 440.dp || maxWidth < 360.dp
            val wideLandscape = landscape && maxWidth >= 520.dp
            val inset = if (maxWidth < 360.dp) 10.dp else if (compact || landscape) 12.dp else 18.dp

            @Composable
            fun LanguageOptionRow(option: LyricsTranslationLanguages.Option, rowModifier: Modifier = Modifier) {
                val checked = selected == option.tag
                val shape = RoundedCornerShape(16.dp)
                Surface(onClick = { selected = option.tag }, shape = shape,
                    color = Color.Transparent,
                    modifier = rowModifier.padding(vertical = if (wideLandscape) 2.dp else 3.dp)
                        .then(if (checked) Modifier.background(appColors.accentBrush(alpha = 0.12f), shape) else Modifier)
                        .testTag("lyrics_language_option_${option.tag}")) {
                    Row(Modifier.padding(horizontal = if (wideLandscape) 10.dp else 12.dp, vertical = if (wideLandscape) 8.dp else 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        AccentRadioButton(checked, onClick = null, colors = appColors, surface = panelColor)
                        Spacer(Modifier.width(if (wideLandscape) 8.dp else 12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(option.name, fontSize = if (wideLandscape) 13.5.sp else 14.sp,
                                color = if (checked) Color.Unspecified else appColors.textPrimary,
                                style = if (checked) LocalTextStyle.current.copy(brush = accent.brush()) else LocalTextStyle.current,
                                fontWeight = if (checked) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (option.nativeName != option.name) Text(option.nativeName, fontSize = 11.sp, color = appColors.textMuted,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            Surface(
                Modifier
                    .then(
                        if (wideLandscape) Modifier.widthIn(min = 420.dp, max = 580.dp)
                        else Modifier.widthIn(max = (maxWidth - inset * 2).coerceAtLeast(220.dp).coerceAtMost(380.dp))
                    )
                    .fillMaxWidth(if (landscape) 0.92f else 0.90f)
                    .padding(inset).heightIn(max = (maxHeight - inset * 2).coerceAtLeast(120.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                shape = RoundedCornerShape(26.dp),
                color = panelColor,
                tonalElevation = 0.dp,
                border = BorderStroke(1.2.dp, appColors.accentBrush(alpha = 0.44f)),
                shadowElevation = if (landscape) 0.dp else 20.dp
            ) {
                Column(Modifier.padding(if (landscape) 14.dp else inset)) {
                    if (wideLandscape) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Lyrics Translate Language", style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold, color = appColors.textPrimary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                                placeholder = { Text("Search language") }, leadingIcon = { Icon(Icons.Default.Search, null) },
                                shape = RoundedCornerShape(14.dp), colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = appColors.textPrimary, unfocusedTextColor = appColors.textPrimary,
                                    focusedBorderColor = accent.start, unfocusedBorderColor = appColors.cardBorder,
                                    cursorColor = accent.start),
                                modifier = Modifier.weight(1f).testTag("lyrics_language_search"))
                            AccentButton(onClick = { onSelectLanguage(selected); onDismissRequest() },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.heightIn(min = 48.dp).testTag("lyrics_language_submit")) {
                                Text("Submit", fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        val rows = remember(filtered) { filtered.chunked(2) }
                        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)
                            .testTag("lyrics_language_list")) {
                            items(rows, key = { it.first().tag }, contentType = { "translation_language_row" }) { pair ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    pair.forEach { option ->
                                        LanguageOptionRow(option, Modifier.weight(1f))
                                    }
                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                            if (options.isNotEmpty() && filtered.isEmpty()) item {
                                Text("No languages found", color = appColors.textMuted, modifier = Modifier.padding(16.dp))
                            }
                        }
                    } else {
                        Text("Lyrics Translate Language", style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold, color = appColors.textPrimary)
                        if (!compact) Text("Choose the language used by Translate Lyrics", fontSize = 11.5.sp,
                            color = appColors.textMuted, modifier = Modifier.padding(top = 2.dp, bottom = 12.dp))
                        OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                            placeholder = { Text("Search language") }, leadingIcon = { Icon(Icons.Default.Search, null) },
                            shape = RoundedCornerShape(16.dp), colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = appColors.textPrimary, unfocusedTextColor = appColors.textPrimary,
                                focusedBorderColor = accent.start, unfocusedBorderColor = appColors.cardBorder,
                                cursorColor = accent.start),
                            modifier = Modifier.fillMaxWidth().testTag("lyrics_language_search"))
                        Spacer(Modifier.height(8.dp))
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp).weight(1f, fill = false)
                            .testTag("lyrics_language_list")) {
                            items(filtered, key = { it.tag }, contentType = { "translation_language" }) { option ->
                                LanguageOptionRow(option, Modifier.fillMaxWidth())
                            }
                            if (options.isNotEmpty() && filtered.isEmpty()) item {
                                Text("No languages found", color = appColors.textMuted, modifier = Modifier.padding(16.dp))
                            }
                        }
                        HorizontalDivider(Modifier.padding(vertical = if (compact) 8.dp else 12.dp), color = appColors.dividerColor)
                        AccentButton(onClick = { onSelectLanguage(selected); onDismissRequest() },
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("lyrics_language_submit")) {
                            Text("Submit", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}
