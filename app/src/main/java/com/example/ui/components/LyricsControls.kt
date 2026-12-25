package com.example.ui.components

import com.example.ui.theme.AccentRadioButton
import com.example.ui.theme.accentBrush
import com.example.ui.theme.brandGradient
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.OtherSettingsPreferences
import com.example.ui.theme.AppThemeColors
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.LiquidGlass
import kotlin.math.roundToInt

@Composable
private fun Modifier.lyricsControlPressScale(interaction: MutableInteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) 0.93f else 1f, LiquidGlass.BouncySpring, label = "lyrics_control_press")
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

/** The 48dp touch bounds stay fixed. Press feedback is drawn on the offset glass face. */
@Composable
internal fun LyricsCompactButton(
    onClick: () -> Unit,
    offset: Dp,
    face: Modifier,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable BoxScope.() -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Box(modifier.size(48.dp).clickable(interaction, indication = null, enabled = enabled,
        role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Box(Modifier.offset(x = offset).size(36.dp).lyricsControlPressScale(interaction).then(face)
            .clip(CircleShape).indication(interaction, playerControlRipple), contentAlignment = Alignment.Center,
            content = content)
    }
}

@Composable
fun LyricsTextSizeButton(
    onClick: (Rect?) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppColors.current
    val pill = remember { PlayerPopupAnchor() }
    LyricsCompactButton(onClick = { onClick(pill.capture()) }, offset = (-4).dp,
        face = Modifier.playerLiquidGlassButton(colors, elevation = 0.dp).onGloballyPositioned(pill::update),
        modifier = modifier.testTag("player_lyrics_text_size_button")) {
        Icon(Icons.Default.FormatSize, "Change lyrics text size", Modifier.size(20.dp), tint = colors.textPrimary)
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
    LyricsCompactButton(onClick, offset, Modifier.playerLiquidGlassButton(colors, elevation = 0.dp, isActive = active),
        modifier.testTag(if (romanize) "lyrics_romanize_button" else "lyrics_translate_button").semantics {
            contentDescription = action
            stateDescription = if (loading) "Loading" else if (active) "On" else "Off"
        }, enabled = enabled) {
        if (loading) CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
        else Icon(if (romanize) Icons.Default.Language else Icons.Default.Translate,
            contentDescription = null, modifier = Modifier.size(20.dp),
            tint = Color.White.copy(alpha = if (enabled) 1f else 0.4f))
        if (active && !loading) {
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(3.dp)
                .background(Color.White, CircleShape).testTag("lyrics_transform_active_mark"))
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

    val interaction = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        propagateMinConstraints = true,
        modifier = modifier
            .padding(horizontal = 6.dp)
            .wrapContentWidth()
            .widthIn(max = 160.dp)
            .fillMaxWidth()
            .testTag("lyrics_provider_pill")
            .minimumInteractiveComponentSize()
            .clickable(interaction, indication = null, role = Role.Button) { onClick(pill.capture()) }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier
                .lyricsControlPressScale(interaction)
                .playerLiquidGlassButton(LocalAppColors.current, shape, elevation = 0.dp)
                .clip(shape)
                .indication(interaction, playerControlRipple)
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
    val config = LocalConfiguration.current
    val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
    val metrics = com.example.ui.util.rememberAdaptivePopupMetrics()
    val compact = metrics.isCompact
    PlayerPopupTheme(appColors) {
        AnchoredPlayerPopupDialog(origin, onDismissRequest) { motion, _ ->
            val shape = RoundedCornerShape(26.dp)
            val panelColor = playerPopupSurfaceColor()
            Surface(
                modifier = Modifier
                    .widthIn(max = metrics.maxDialogWidth(if (landscape) 420.dp else 332.dp))
                    .fillMaxWidth(if (landscape) 0.72f else if (metrics.isCompactWidth) 0.90f else 0.86f)
                    .heightIn(max = metrics.maxDialogHeight(heightFraction = 0.82f))
                    .padding(if (compact) 10.dp else 16.dp)
                    .then(motion)
                    .testTag("lyrics_text_size_popup")
                    .playerPopupGlass(shape),
                shape = shape,
                color = panelColor,
                // The glass owns the surface and rim. An elevated transparent Surface can shade the glass itself.
                shadowElevation = if (panelColor == Color.Transparent || landscape) 0.dp else 20.dp
            ) {
                Column(
                    modifier = Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(
                            horizontal = if (compact) 16.dp else 20.dp,
                            vertical = if (compact) 14.dp else 18.dp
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
    val maxDialogHeight = if (landscape) (config.screenHeightDp - 24).coerceAtLeast(180).dp else (config.screenHeightDp * 0.82f).coerceIn(220f, 500f).dp
    val compactPortrait = !landscape && (config.screenWidthDp < 360 || config.screenHeightDp < 620)
    val maxDialogWidth = if (useLandscapeGrid) 580.dp else (config.screenWidthDp - if (compactPortrait) 24 else 36).coerceAtLeast(220).coerceAtMost(380).dp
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
                    modifier = cardModifier.padding(vertical = if (useLandscapeGrid || compactPortrait) 2.dp else 3.dp)
                        .then(if (selected && !usePlayerTheme) {
                            Modifier.background(appColors.accentBrush(alpha = 0.12f), optionShape)
                        } else Modifier)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = if (useLandscapeGrid || compactPortrait) 10.dp else 12.dp,
                                vertical = if (useLandscapeGrid || compactPortrait) 7.dp else 10.dp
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
                        Spacer(Modifier.width(if (useLandscapeGrid || compactPortrait) 8.dp else 12.dp))
                        Column(Modifier.weight(1f)) {
                            val titleStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = textColor(appColors.textPrimary),
                                fontSize = if (useLandscapeGrid || compactPortrait) 13.5.sp else 14.sp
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
                                    maxLines = if (useLandscapeGrid || compactPortrait) 1 else 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            Surface(
                modifier = Modifier
                    .then(
                        if (useLandscapeGrid) Modifier.widthIn(min = 420.dp, max = 580.dp)
                        else Modifier.widthIn(max = maxDialogWidth)
                    )
                    .fillMaxWidth(if (landscape) 0.92f else 0.90f)
                    .heightIn(max = maxDialogHeight)
                    .padding(if (landscape || compactPortrait) 10.dp else 16.dp)
                    .then(motion)
                    .testTag("lyrics_provider_popup")
                    .then(if (usePlayerTheme) Modifier.playerPopupGlass(shape) else Modifier),
                shape = shape,
                color = panelColor,
                tonalElevation = 0.dp,
                border = if (usePlayerTheme) null else BorderStroke(1.2.dp, appColors.accentBrush(alpha = 0.44f)),
                shadowElevation = if (panelColor == Color.Transparent || landscape) 0.dp else 20.dp
            ) {
                Column(
                    modifier = Modifier.padding(
                        horizontal = if (landscape) 18.dp else if (compactPortrait) 14.dp else 20.dp,
                        vertical = if (landscape || compactPortrait) 12.dp else 18.dp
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
                                .weight(1f, fill = false)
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
