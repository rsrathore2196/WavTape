package com.example.ui.screens.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import android.content.res.Configuration
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import com.example.ui.util.ConfigureLandscapeDialogWindow
import com.example.ui.util.landscapeDialogSafePadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ui.theme.AppFontStyle
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.DiagonalPresetBrush
import com.example.ui.theme.accentBrush
import com.example.ui.theme.bouncyClickable
import com.example.ui.theme.brandGradientMask
import com.example.ui.theme.onAccentGradient
import com.example.ui.theme.onAccentIconGradient
import com.example.ui.theme.rememberAccentLabel

/**
 * Compact, modern, theme-adaptive dialog for selecting the application's [AppFontStyle].
 * Each option renders its own display name and glyph badge in its actual typeface with
 * optical scaling applied so users can preview alignment and character proportions live.
 */
@Composable
fun FontStylePickerDialog(
    selectedFont: AppFontStyle,
    onSelectFont: (AppFontStyle) -> Unit,
    onDismiss: () -> Unit
) {
    val appColors = LocalAppColors.current
    val haptics = LocalHapticFeedback.current
    val fonts = remember { AppFontStyle.entries }
    val selectedIndex = remember(selectedFont) {
        fonts.indexOf(selectedFont).coerceAtLeast(0)
    }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = (selectedIndex - 1).coerceAtLeast(0)
    )

    val dialogSurface = appColors.scaffoldBackground
    val previewSurface = if (appColors.isAmoled) Color(0xFF121212) else appColors.cardBackgroundElevated
    val accent = rememberAccentLabel(dialogSurface)
    val accentForeground = appColors.onAccentGradient
    val iconForeground = appColors.onAccentIconGradient
    val accentFill = appColors.accentBrush()
    val iconFill = appColors.accentBrush(iconOnly = true)
    val accentStops = appColors.accentStops
    val centeredLineStyle = remember {
        LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.None
        )
    }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    Dialog(
        onDismissRequest = onDismiss,
        properties = if (landscape) {
            DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        } else {
            DialogProperties(usePlatformDefaultWidth = false)
        }
    ) {
        if (landscape) {
            ConfigureLandscapeDialogWindow(clearDimAndElevation = false, edgeToEdge = true)
        }
        BoxWithConstraints(
            modifier = if (landscape) {
                Modifier.fillMaxSize()
                    .pointerInput(onDismiss) { detectTapGestures { onDismiss() } }
                    .landscapeDialogSafePadding(minHorizontal = 20.dp, minVertical = 12.dp)
            } else {
                Modifier.fillMaxWidth()
            },
            contentAlignment = Alignment.Center
        ) {
        val metrics = com.example.ui.util.rememberAdaptivePopupMetrics(maxWidth, maxHeight)
        val wideLandscape = landscape && maxWidth >= 520.dp
        val compact = landscape || metrics.isCompact
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = dialogSurface,
            border = BorderStroke(
                1.dp,
                LiquidGlass.specularBorderBrush(appColors, highlightAlpha = if (appColors.isDark) 0.35f else 0.50f)
            ),
            shadowElevation = if (landscape) 0.dp else 18.dp,
            modifier = Modifier
                .widthIn(max = metrics.maxDialogWidth(if (wideLandscape) 640.dp else 440.dp))
                .fillMaxWidth()
                .heightIn(max = if (landscape) maxHeight else metrics.maxDialogHeight(heightFraction = 0.86f))
                .then(
                    if (landscape) {
                        Modifier.pointerInput(Unit) { detectTapGestures { /* keep taps inside */ } }
                    } else {
                        Modifier.padding(
                            horizontal = if (metrics.isCompactWidth) 12.dp else 18.dp,
                            vertical = if (metrics.isCompactHeight) 12.dp else 20.dp
                        )
                    }
                )
                .testTag("font_style_picker_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (compact) 12.dp else 16.dp, bottom = if (compact) 10.dp else 14.dp)
            ) {
                // Compact Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(appColors.accentBrush(alpha = if (appColors.isDark) 0.20f else 0.12f))
                            .border(
                                1.dp,
                                appColors.accentBrush(alpha = 0.32f),
                                RoundedCornerShape(12.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Aa",
                            fontFamily = selectedFont.fontFamily,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            style = LocalTextStyle.current.copy(brush = accent.brush()),
                            maxLines = 1
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Font Style",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = appColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${fonts.size} styles • ${selectedFont.displayName}",
                            fontSize = 11.5.sp,
                            style = LocalTextStyle.current.copy(brush = accent.brush()),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("font_style_dialog_close")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close font style picker",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp).brandGradientMask(accent)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                HorizontalDivider(
                    color = appColors.dividerColor,
                    thickness = 0.75.dp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )

                @Composable
                fun FontOptionRow(option: AppFontStyle, rowModifier: Modifier = Modifier) {
                    val isSelected = option == selectedFont
                    // Normalize preview size relative to the currently active theme opticalScale
                    // so each font item previews its true balanced size in the list.
                    val relativeOptical = (option.opticalScale / selectedFont.opticalScale).coerceIn(0.84f, 1.16f)
                    val selection by animateFloatAsState(
                        targetValue = if (isSelected) 1f else 0f,
                        animationSpec = tween(160),
                        label = "font_row_selection"
                    )
                    val rowTint = selection * if (appColors.isDark) 0.18f else 0.12f
                    val neutralBorder = appColors.cardBorder.copy(alpha = 0.45f)
                    val rowBorder = DiagonalPresetBrush(listOf(
                        lerp(neutralBorder, accentStops.start.copy(alpha = 0.75f), selection),
                        lerp(neutralBorder, accentStops.end.copy(alpha = 0.75f), selection)
                    ))

                    Row(
                        modifier = rowModifier
                            .heightIn(min = 50.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(appColors.accentBrush(alpha = rowTint))
                            .border(
                                width = if (isSelected) 1.25.dp else 0.75.dp,
                                brush = rowBorder,
                                shape = RoundedCornerShape(13.dp)
                            )
                            .selectable(selected = isSelected, role = Role.RadioButton) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectFont(option)
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .testTag("font_option_${option.id}"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsIconFrame(size = SettingsPickerIconSize, fill = previewSurface,
                            fillBrush = if (isSelected) iconFill else null) {
                            Text(
                                text = "Aa",
                                fontFamily = option.fontFamily,
                                fontSize = (12f * relativeOptical).sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isSelected) iconForeground else appColors.textPrimary,
                                maxLines = 1
                            )
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = option.displayName,
                                fontFamily = option.fontFamily,
                                fontSize = (14f * relativeOptical).sp,
                                lineHeight = (18.5f * relativeOptical * option.lineHeightScale).sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                color = if (isSelected) Color.Unspecified else appColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(lineHeightStyle = centeredLineStyle).let {
                                    if (isSelected) it.copy(brush = accent.brush()) else it
                                }
                            )
                            Text(
                                text = option.subtitle,
                                fontSize = 11.sp,
                                color = appColors.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        if (isSelected) {
                            Box(
                                modifier = Modifier
                                    .size(24.dp)
                                    .clip(CircleShape)
                                    .background(iconFill),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "${option.displayName} selected",
                                    tint = iconForeground,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .border(1.25.dp, appColors.cardBorder, CircleShape)
                            )
                        }
                    }
                }

                // Scrollable List of Font Options (System Font + 22 curated fonts)
                if (wideLandscape) {
                    val fontRows = remember(fonts) { fonts.chunked(2) }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .selectableGroup()
                            .testTag("font_style_options_list"),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(items = fontRows, key = { it.first().id }) { pair ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                pair.forEach { option ->
                                    FontOptionRow(option, Modifier.weight(1f))
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .selectableGroup()
                            .testTag("font_style_options_list"),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(items = fonts, key = { it.id }) { option ->
                            FontOptionRow(option, Modifier.fillMaxWidth())
                        }
                    }
                }

                HorizontalDivider(
                    color = appColors.dividerColor,
                    thickness = 0.75.dp,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                Spacer(modifier = Modifier.height(10.dp))

                // Compact Action Footer
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (selectedFont != AppFontStyle.SYSTEM) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .bouncyClickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectFont(AppFontStyle.SYSTEM)
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                                .testTag("font_style_reset_button"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RestartAlt,
                                contentDescription = "Reset to System Font",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp).brandGradientMask(accent)
                            )
                            Text(
                                text = "System Font",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                style = LocalTextStyle.current.copy(brush = accent.brush()),
                                maxLines = 1
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.width(1.dp))
                    }

                    Box(
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(accentFill)
                            .bouncyClickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onDismiss()
                            }
                            .padding(horizontal = 22.dp, vertical = 9.dp)
                            .testTag("font_style_done_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Done",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = accentForeground,
                            maxLines = 1
                        )
                    }
                }
            }
        }
        }
    }
}
