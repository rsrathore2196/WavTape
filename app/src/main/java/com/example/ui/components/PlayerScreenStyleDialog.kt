package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.local.PlayerScreenStyle
import com.example.ui.theme.CanvasDialogSurface
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.accentBrush
import com.example.ui.theme.onAccentGradient
import com.example.ui.theme.popupOutline
import com.example.ui.util.rememberAdaptivePopupMetrics

/**
 * Liquid Glass popup for selecting WavTape's Player Screen UI style:
 * exactly three choices — WavTape (Default), Turntable, and Poster.
 */
@Composable
internal fun PlayerScreenStyleDialog(
    currentStyle: PlayerScreenStyle,
    onSelectStyle: (PlayerScreenStyle) -> Unit,
    onDismiss: () -> Unit
) {
    val appColors = LocalAppColors.current
    val haptic = LocalHapticFeedback.current
    val surfaceColor = if (appColors.isAmoled) {
        Color(0xFF0A0A0D)
    } else if (appColors.isDark) {
        appColors.cardBackgroundElevated.copy(alpha = 0.94f).compositeOver(Color(0xFF101015))
    } else {
        appColors.cardBackground.copy(alpha = 0.96f)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center
        ) {
            val metrics = rememberAdaptivePopupMetrics(maxWidth, maxHeight)
            val compact = metrics.isCompact
            CanvasDialogSurface(
                shape = RoundedCornerShape(24.dp),
                color = surfaceColor,
                border = appColors.popupOutline(),
                modifier = Modifier
                    .widthIn(max = metrics.maxDialogWidth(420.dp))
                    .fillMaxWidth()
                    .heightIn(max = metrics.maxDialogHeight(heightFraction = 0.86f))
                    .testTag("player_screen_style_dialog")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(
                            horizontal = if (compact) 14.dp else 18.dp,
                            vertical = if (compact) 14.dp else 18.dp
                        )
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(appColors.accentBrush(alpha = if (appColors.isDark) 0.22f else 0.14f))
                                .border(1.dp, appColors.accentBrush(alpha = 0.36f), RoundedCornerShape(12.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Style,
                                contentDescription = null,
                                tint = appColors.primaryAccent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Player Screen UI",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 17.sp,
                                    color = appColors.textPrimary
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "Hold the player background to switch anytime",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = appColors.textMuted,
                                    fontSize = 11.5.sp
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Surface(
                            onClick = onDismiss,
                            shape = CircleShape,
                            color = if (appColors.isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f),
                            modifier = Modifier
                                .size(34.dp)
                                .testTag("player_screen_style_close")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Close",
                                    tint = appColors.textSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(if (compact) 12.dp else 16.dp))

                    Column(verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp)) {
                        PlayerScreenStyle.entries.forEach { style ->
                            PlayerScreenStyleOptionRow(
                                style = style,
                                selected = style == currentStyle,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onSelectStyle(style)
                                    onDismiss()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerScreenStyleOptionRow(
    style: PlayerScreenStyle,
    selected: Boolean,
    onClick: () -> Unit
) {
    val appColors = LocalAppColors.current
    val shape = RoundedCornerShape(18.dp)
    val rowFill = when {
        selected && appColors.isDark -> appColors.primaryAccent.copy(alpha = 0.16f)
        selected -> appColors.primaryAccent.copy(alpha = 0.10f)
        appColors.isDark -> Color.White.copy(alpha = 0.06f)
        else -> Color.Black.copy(alpha = 0.04f)
    }
    val rowBorder = if (selected) {
        BorderStroke(1.5.dp, appColors.accentBrush(alpha = 0.85f))
    } else {
        BorderStroke(1.dp, LiquidGlass.specularBorderBrush(appColors, highlightAlpha = if (appColors.isDark) 0.18f else 0.28f))
    }

    Surface(
        shape = shape,
        color = rowFill,
        border = rowBorder,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .testTag("player_style_option_${style.storageKey}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PlayerStyleMiniPreview(
                style = style,
                accentColor = appColors.primaryAccent,
                modifier = Modifier
                    .size(width = 52.dp, height = 74.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .border(0.8.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(12.dp))
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = style.label,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.5.sp,
                        color = appColors.textPrimary
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = style.subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 11.5.sp,
                        color = appColors.textMuted
                    ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .then(
                        if (selected) {
                            Modifier.background(appColors.accentBrush(alpha = 1f))
                        } else {
                            Modifier
                                .background(Color.Transparent)
                                .border(1.4.dp, appColors.textMuted.copy(alpha = 0.45f), CircleShape)
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "Selected",
                        tint = appColors.onAccentGradient,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerStyleMiniPreview(
    style: PlayerScreenStyle,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val warmDark = Color(0xFF1A1614)
        val deepDark = Color(0xFF0E0D12)

        when (style) {
            PlayerScreenStyle.DEFAULT -> {
                drawRect(Brush.verticalGradient(listOf(accentColor.copy(alpha = 0.55f), deepDark)))
                // Mini artwork card
                drawRoundRect(
                    brush = Brush.linearGradient(listOf(accentColor, Color(0xFF282438))),
                    topLeft = Offset(w * 0.16f, h * 0.12f),
                    size = Size(w * 0.68f, w * 0.68f),
                    cornerRadius = CornerRadius(6.dp.toPx())
                )
                // Title & subtitle bars
                drawRoundRect(Color.White.copy(alpha = 0.88f), Offset(w * 0.16f, h * 0.63f), Size(w * 0.52f, 3.dp.toPx()), CornerRadius(2.dp.toPx()))
                drawRoundRect(Color.White.copy(alpha = 0.45f), Offset(w * 0.16f, h * 0.70f), Size(w * 0.34f, 2.dp.toPx()), CornerRadius(2.dp.toPx()))
                // Scrubber bar
                drawRoundRect(Color.White.copy(alpha = 0.25f), Offset(w * 0.16f, h * 0.79f), Size(w * 0.68f, 2.dp.toPx()), CornerRadius(2.dp.toPx()))
                drawRoundRect(Color.White, Offset(w * 0.16f, h * 0.79f), Size(w * 0.32f, 2.dp.toPx()), CornerRadius(2.dp.toPx()))
                // Play circle
                drawCircle(Color.White, radius = w * 0.10f, center = Offset(w * 0.5f, h * 0.90f))
            }

            PlayerScreenStyle.TURNTABLE -> {
                drawRect(Brush.verticalGradient(listOf(Color(0xFF2D241E), deepDark)))
                // Left-anchored vinyl disc
                val vinylCenter = Offset(w * 0.08f, h * 0.44f)
                val vinylR = w * 0.66f
                drawCircle(Color(0xFF0A0A0C), radius = vinylR, center = vinylCenter)
                drawCircle(Color.White.copy(alpha = 0.16f), radius = vinylR * 0.82f, center = vinylCenter, style = Stroke(1.dp.toPx()))
                drawCircle(Color.White.copy(alpha = 0.10f), radius = vinylR * 0.64f, center = vinylCenter, style = Stroke(1.dp.toPx()))
                drawCircle(accentColor.copy(alpha = 0.85f), radius = vinylR * 0.38f, center = vinylCenter)
                // Brushed tonearm
                drawLine(Color(0xFFD0D0D6), Offset(w * 0.64f, h * 0.14f), Offset(w * 0.52f, h * 0.48f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                drawCircle(Color(0xFF252528), radius = 3.dp.toPx(), center = Offset(w * 0.64f, h * 0.14f))
                // Right pill stack
                repeat(4) { i ->
                    drawRoundRect(
                        Color.White.copy(alpha = 0.22f),
                        Offset(w * 0.73f, h * (0.28f + i * 0.12f)),
                        Size(w * 0.18f, h * 0.085f),
                        CornerRadius(99f)
                    )
                }
                // Metadata + lyric peek
                drawRoundRect(Color.White.copy(alpha = 0.85f), Offset(w * 0.10f, h * 0.81f), Size(w * 0.48f, 3.dp.toPx()), CornerRadius(2.dp.toPx()))
                drawRoundRect(Color.White.copy(alpha = 0.16f), Offset(w * 0.10f, h * 0.88f), Size(w * 0.78f, h * 0.07f), CornerRadius(4.dp.toPx()))
            }

            PlayerScreenStyle.POSTER -> {
                drawRect(Brush.verticalGradient(listOf(warmDark, Color(0xFF141117), deepDark)))
                // Oversized circular artwork anchored off top-left
                val artCenter = Offset(w * 0.12f, h * 0.08f)
                val artR = w * 0.94f
                drawCircle(
                    brush = Brush.radialGradient(listOf(accentColor, Color(0xFF3A2C46), Color(0xFF16131D)), center = artCenter, radius = artR),
                    radius = artR,
                    center = artCenter
                )
                // Seek arc hugging the lower artwork rim
                drawArc(
                    color = Color.White.copy(alpha = 0.28f),
                    startAngle = 20f,
                    sweepAngle = 70f,
                    useCenter = false,
                    topLeft = Offset(artCenter.x - artR - 3.dp.toPx(), artCenter.y - artR - 3.dp.toPx()),
                    size = Size((artR + 3.dp.toPx()) * 2f, (artR + 3.dp.toPx()) * 2f),
                    style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round)
                )
                drawArc(
                    color = Color.White,
                    startAngle = 20f,
                    sweepAngle = 36f,
                    useCenter = false,
                    topLeft = Offset(artCenter.x - artR - 3.dp.toPx(), artCenter.y - artR - 3.dp.toPx()),
                    size = Size((artR + 3.dp.toPx()) * 2f, (artR + 3.dp.toPx()) * 2f),
                    style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round)
                )
                // Expressive left-aligned lyrics bars
                drawRoundRect(Color.White.copy(alpha = 0.92f), Offset(w * 0.10f, h * 0.54f), Size(w * 0.56f, 4.dp.toPx()), CornerRadius(2.dp.toPx()))
                drawRoundRect(Color.White.copy(alpha = 0.42f), Offset(w * 0.10f, h * 0.63f), Size(w * 0.48f, 3.5.dp.toPx()), CornerRadius(2.dp.toPx()))
                drawRoundRect(Color.White.copy(alpha = 0.24f), Offset(w * 0.10f, h * 0.71f), Size(w * 0.40f, 3.dp.toPx()), CornerRadius(2.dp.toPx()))
                // Bottom-right vertical pill stack
                repeat(4) { i ->
                    drawRoundRect(
                        Color.White.copy(alpha = 0.22f),
                        Offset(w * 0.74f, h * (0.48f + i * 0.11f)),
                        Size(w * 0.17f, h * 0.08f),
                        CornerRadius(99f)
                    )
                }
                // Bottom-left metadata
                drawRoundRect(Color.White.copy(alpha = 0.45f), Offset(w * 0.10f, h * 0.85f), Size(w * 0.30f, 2.dp.toPx()), CornerRadius(2.dp.toPx()))
                drawRoundRect(Color.White.copy(alpha = 0.90f), Offset(w * 0.10f, h * 0.90f), Size(w * 0.46f, 3.dp.toPx()), CornerRadius(2.dp.toPx()))
            }
        }
    }
}
