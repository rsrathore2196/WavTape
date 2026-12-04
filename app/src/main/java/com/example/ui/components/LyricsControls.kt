package com.example.ui.components

import com.example.ui.theme.AccentRadioButton
import com.example.ui.theme.accentBrush
import com.example.ui.theme.brandGradient
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import com.example.ui.components.playerLiquidGlassButton
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.OtherSettingsPreferences
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.LocalAppColors
import kotlin.math.roundToInt

/**
 * Compact round button for changing lyrics text size.
 * Matches the exact liquid glass effect, method, 36dp disk, and 48dp touch target of the lyrics maximize button.
 */
@Composable
fun LyricsTextSizeButton(
    onClick: (Rect?) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppColors.current
    val pill = remember { PlayerPopupAnchor() }
    Box(modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(36.dp)
                .offset(x = (-4).dp)
                .playerLiquidGlassButton(colors, shape = CircleShape, elevation = 3.dp)
                .onGloballyPositioned(pill::update)
        )
        IconButton(
            onClick = { onClick(pill.capture()) },
            modifier = Modifier
                .fillMaxSize()
                .testTag("player_lyrics_text_size_button")
        ) {
            Icon(
                imageVector = Icons.Default.FormatSize,
                contentDescription = "Change lyrics text size",
                tint = colors.textPrimary,
                modifier = Modifier.size(20.dp).offset(x = (-4).dp)
            )
        }
    }
}

@Composable
internal fun LyricsTextTransformButton(
    romanize: Boolean,
    active: Boolean,
    loading: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppColors.current
    val action = if (romanize) "Romanize lyrics" else "Translate lyrics"
    val offset = if (romanize) (-4).dp else 4.dp
    Box(modifier.size(48.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(36.dp).offset(x = offset).playerLiquidGlassButton(colors, shape = CircleShape, elevation = 3.dp))
        IconButton(onClick = onClick, enabled = enabled,
            modifier = Modifier.fillMaxSize().testTag(if (romanize) "lyrics_romanize_button" else "lyrics_translate_button")
                .semantics { contentDescription = action; stateDescription = if (loading) "Loading" else if (active) "On" else "Off" }) {
            if (loading) CircularProgressIndicator(Modifier.size(18.dp).offset(x = offset), color = colors.primaryAccent, strokeWidth = 2.dp)
            else Icon(if (romanize) Icons.Default.Language else Icons.Default.Translate,
                contentDescription = null, modifier = Modifier.size(20.dp).offset(x = offset),
                tint = if (active) colors.primaryAccent else colors.textPrimary.copy(alpha = if (enabled) 1f else 0.4f))
        }
    }
}

/** Fit the visible pill to its label inside the Surface's larger touch target. */
@Composable
fun LyricsProviderPill(
    providerName: String,
    onClick: (Rect?) -> Unit,
    isEffectivelyDark: Boolean = true,
    modifier: Modifier = Modifier
) {
    val chipContentColor = if (isEffectivelyDark) Color.White else Color(0xFF0F172A)
    val shape = RoundedCornerShape(13.dp)
    val pill = remember { PlayerPopupAnchor() }

    Surface(
        onClick = { onClick(pill.capture()) },
        color = Color.Transparent,
        shape = shape,
        modifier = modifier
            .padding(horizontal = 6.dp)
            .wrapContentWidth()
            .widthIn(max = 160.dp)
            .fillMaxWidth()
            .testTag("lyrics_provider_pill")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier
                .playerLiquidGlassButton(LocalAppColors.current, shape)
                .testTag("lyrics_provider_pill_face")
                .onGloballyPositioned(pill::update)
                .padding(horizontal = 5.dp, vertical = 6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(chipContentColor)
            )
            Spacer(modifier = Modifier.width(7.dp))
            Text(
                text = lyricsProviderDisplayName(providerName),
                style = MaterialTheme.typography.labelSmall.copy(
                    color = chipContentColor,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 13.sp,
                    letterSpacing = 0.5.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

internal fun lyricsProviderDisplayName(providerName: String): String =
    providerName.trim().takeWhile { !it.isWhitespace() }.ifBlank { "Auto" }

/**
 * Modern compact round corner popup with a smooth slider to adjust lyrics text size.
 * Changes apply directly in real-time as the slider moves without needing an apply button.
 * Window dimming is disabled so the music player and album art stay visible without a harsh black backdrop.
 */
@Composable
fun LyricsTextSizePopup(
    currentSizeSp: Int,
    onSizeChange: (Int) -> Unit,
    onDismissRequest: () -> Unit,
    origin: Rect? = null
) {
    val appColors = PlayerGlassPopupColors
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    PlayerPopupTheme(appColors) {
        AnchoredPlayerPopupDialog(origin, onDismissRequest) { motion, _ ->
            val shape = RoundedCornerShape(26.dp)
            val panelColor = playerPopupSurfaceColor()
            Surface(
                modifier = Modifier
                    .widthIn(min = if (landscape) 320.dp else 280.dp, max = if (landscape) 440.dp else 340.dp)
                    .padding(if (landscape) 12.dp else 20.dp)
                    .then(motion)
                    .testTag("lyrics_text_size_popup")
                    .playerPopupGlass(shape),
                shape = shape,
                color = panelColor,
                // The glass owns the surface and rim. An elevated transparent Surface can shade the glass itself.
                shadowElevation = if (panelColor == Color.Transparent) 0.dp else 20.dp
            ) {
                Column(
                    modifier = Modifier.padding(
                        horizontal = if (landscape) 20.dp else 22.dp,
                        vertical = if (landscape) 14.dp else 20.dp
                    ),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Lyrics Text Size",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        )
                        Surface(
                            color = playerPopupHighlight(0.15f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = "$currentSizeSp sp",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                ),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(if (landscape) 12.dp else 18.dp))

                    var sliderValue by remember(currentSizeSp) { mutableFloatStateOf(currentSizeSp.toFloat()) }
                    AppSlider(
                        value = sliderValue,
                        onValueChange = { newValue ->
                            sliderValue = newValue
                            onSizeChange(newValue.roundToInt())
                        },
                        valueRange = 18f..44f,
                        accent = appColors.primaryAccent,
                        modifier = Modifier.fillMaxWidth().playerPopupControlContrast(translucent = true).testTag("lyrics_size_slider")
                    )

                    Spacer(Modifier.height(4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("18 sp", style = MaterialTheme.typography.bodySmall.copy(color = Color.White, fontSize = 11.sp))
                        Text("Default (32 sp)", style = MaterialTheme.typography.bodySmall.copy(color = Color.White, fontSize = 11.sp))
                        Text("44 sp", style = MaterialTheme.typography.bodySmall.copy(color = Color.White, fontSize = 11.sp))
                    }
                }
            }
        }
    }
}

/**
 * Modern compact round corner popup for selecting lyrics providers.
 * Tapping a provider directly applies the change and dismisses the popup (no close button).
 * Has transparent window properties so it appears cleanly over the music player screen.
 */
@Composable
fun LyricsProviderSelectionPopup(
    currentProvider: String,
    onSelectProvider: (String) -> Unit,
    onDismissRequest: () -> Unit,
    appColors: AppThemeColors = LocalAppColors.current,
    allowImport: Boolean = false,
    isCustomSelected: Boolean = false,
    hasCustomLyrics: Boolean = false,
    onImportLyrics: () -> Unit = {},
    onSelectCustomLyrics: () -> Unit = {},
    origin: Rect? = null
) {
    val config = LocalConfiguration.current
    val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
    val useLandscapeGrid = landscape && config.screenWidthDp >= 520
    val usePlayerTheme = LocalPlayerPopupColors.current != null || allowImport
    @Suppress("NAME_SHADOWING") val appColors = if (usePlayerTheme) PlayerGlassPopupColors else appColors
    fun textColor(themeColor: Color) = if (usePlayerTheme) Color.White else themeColor
    val selectedFill = if (usePlayerTheme) playerPopupHighlight(0.12f) else Color.Transparent
    val maxDialogHeight = if (landscape) (config.screenHeightDp - 24).coerceAtLeast(180).dp else 540.dp
    PlayerPopupTheme(appColors) {
        AnchoredPlayerPopupDialog(origin, onDismissRequest) { motion, dismiss ->
            val shape = RoundedCornerShape(26.dp)
            val panelColor = if (usePlayerTheme) playerPopupSurfaceColor() else appColors.scaffoldBackground
            val selectedLabelBrush = remember(appColors, panelColor) { appColors.brandGradient(panelColor).brush() }

            @Composable
            fun ProviderOptionCard(
                title: String,
                description: String,
                selected: Boolean,
                onClick: () -> Unit,
                cardModifier: Modifier = Modifier
            ) {
                val optionShape = RoundedCornerShape(16.dp)
                Surface(
                    onClick = onClick,
                    shape = optionShape,
                    color = if (selected) selectedFill else Color.Transparent,
                    modifier = cardModifier.padding(vertical = if (useLandscapeGrid) 2.dp else 3.dp)
                        .then(if (selected && !usePlayerTheme) {
                            Modifier.background(appColors.accentBrush(alpha = 0.12f), optionShape)
                        } else Modifier)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = if (useLandscapeGrid) 10.dp else 12.dp,
                                vertical = if (useLandscapeGrid) 8.dp else 10.dp
                            ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (usePlayerTheme) {
                            RadioButton(
                                selected = selected,
                                onClick = null,
                                modifier = Modifier.playerPopupControlContrast(),
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = appColors.primaryAccent,
                                    unselectedColor = appColors.textMuted
                                )
                            )
                        } else {
                            AccentRadioButton(selected, onClick = null, colors = appColors, surface = panelColor)
                        }
                        Spacer(Modifier.width(if (useLandscapeGrid) 8.dp else 12.dp))
                        Column(Modifier.weight(1f)) {
                            val titleStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = textColor(appColors.textPrimary),
                                fontSize = if (useLandscapeGrid) 13.5.sp else 14.sp
                            )
                            Text(
                                text = title,
                                style = if (selected && !usePlayerTheme) titleStyle.copy(brush = selectedLabelBrush)
                                    else titleStyle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (description.isNotBlank()) {
                                Text(
                                    text = description,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = textColor(appColors.textMuted),
                                        fontSize = 11.sp
                                    ),
                                    maxLines = if (useLandscapeGrid) 1 else 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            Surface(
                modifier = Modifier
                    .widthIn(
                        min = if (useLandscapeGrid) 420.dp else 300.dp,
                        max = if (useLandscapeGrid) 580.dp else 380.dp
                    )
                    .fillMaxWidth(if (landscape) 0.92f else 0.88f)
                    .then(if (landscape) Modifier.heightIn(max = maxDialogHeight) else Modifier)
                    .padding(if (landscape) 12.dp else 20.dp)
                    .then(motion)
                    .testTag("lyrics_provider_popup")
                    .then(if (usePlayerTheme) Modifier.playerPopupGlass(shape) else Modifier),
                shape = shape,
                color = panelColor,
                tonalElevation = 0.dp,
                border = if (usePlayerTheme) null else BorderStroke(1.2.dp, appColors.accentBrush(alpha = 0.44f)),
                shadowElevation = if (panelColor == Color.Transparent) 0.dp else 20.dp
            ) {
                Column(
                    modifier = Modifier.padding(
                        horizontal = if (landscape) 18.dp else 20.dp,
                        vertical = if (landscape) 14.dp else 20.dp
                    )
                ) {
                    if (landscape) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Lyrics Provider",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = textColor(appColors.textPrimary)
                                )
                            )
                            Text(
                                text = "•  Tap a provider to apply immediately",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = textColor(appColors.textMuted),
                                    fontSize = 11.5.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        Text(
                            text = "Lyrics Provider",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = textColor(appColors.textPrimary)
                            ),
                            modifier = Modifier.padding(bottom = 2.dp)
                        )
                        Text(
                            text = "Tap a provider to apply immediately",
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = textColor(appColors.textMuted),
                                fontSize = 11.5.sp
                            ),
                            modifier = Modifier.padding(bottom = 14.dp)
                        )
                    }

                    if (useLandscapeGrid) {
                        val entries = buildList {
                            if (allowImport) {
                                add(Triple("Import Lyrics", "Import Custom Lyrics .lrc file", true))
                            }
                            OtherSettingsPreferences.LYRICS_PROVIDERS.forEach { provider ->
                                add(Triple(provider, OtherSettingsPreferences.getProviderDescription(provider), false))
                            }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            entries.chunked(2).forEach { pair ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    pair.forEach { (name, desc, isImport) ->
                                        if (isImport) {
                                            ProviderOptionCard(
                                                title = name,
                                                description = desc,
                                                selected = isCustomSelected,
                                                onClick = {
                                                    if (hasCustomLyrics && !isCustomSelected) {
                                                        onSelectCustomLyrics()
                                                        dismiss()
                                                    } else {
                                                        onImportLyrics()
                                                    }
                                                },
                                                cardModifier = Modifier.weight(1f)
                                            )
                                        } else {
                                            val isSelected = !isCustomSelected && currentProvider.equals(name, ignoreCase = true)
                                            ProviderOptionCard(
                                                title = name,
                                                description = desc,
                                                selected = isSelected,
                                                onClick = {
                                                    onSelectProvider(name)
                                                    dismiss()
                                                },
                                                cardModifier = Modifier.weight(1f)
                                            )
                                        }
                                    }
                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (landscape) Modifier.weight(1f, fill = false) else Modifier.heightIn(max = 380.dp))
                                .verticalScroll(rememberScrollState())
                        ) {
                            if (allowImport) {
                                ProviderOptionCard(
                                    title = "Import Lyrics",
                                    description = "Import Custom Lyrics .lrc file",
                                    selected = isCustomSelected,
                                    onClick = {
                                        if (hasCustomLyrics && !isCustomSelected) {
                                            onSelectCustomLyrics()
                                            dismiss()
                                        } else {
                                            onImportLyrics()
                                        }
                                    },
                                    cardModifier = Modifier.fillMaxWidth()
                                )
                            }

                            OtherSettingsPreferences.LYRICS_PROVIDERS.forEach { provider ->
                                val isSelected = !isCustomSelected && currentProvider.equals(provider, ignoreCase = true)
                                ProviderOptionCard(
                                    title = provider,
                                    description = OtherSettingsPreferences.getProviderDescription(provider),
                                    selected = isSelected,
                                    onClick = {
                                        onSelectProvider(provider)
                                        dismiss()
                                    },
                                    cardModifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
