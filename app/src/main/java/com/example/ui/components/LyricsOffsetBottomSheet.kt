package com.example.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.data.local.LyricsOffsetManager
import com.example.data.model.MusicTrack
import com.example.ui.util.ImageConfig
import com.example.ui.util.landscapeSafeHorizontalPadding
import com.example.ui.util.rememberAdaptivePopupMetrics
import com.example.ui.util.rememberOptimizedImageRequest
import com.example.util.AppHaptics
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsOffsetBottomSheet(
    track: MusicTrack,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val appColors = PlayerGlassPopupColors
    val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

    val activeOffsetMs by LyricsOffsetManager.activeOffsetMs.collectAsStateWithLifecycle()
    var applyToAll by remember(track.id) { mutableStateOf(LyricsOffsetManager.usesGlobalOffset(context, track.id)) }

    // Internal slider state for smooth drag interactions
    var sliderFraction by remember(activeOffsetMs) {
        val fraction = (activeOffsetMs - LyricsOffsetManager.MIN_LYRICS_OFFSET_MS).toFloat() /
            (LyricsOffsetManager.MAX_LYRICS_OFFSET_MS - LyricsOffsetManager.MIN_LYRICS_OFFSET_MS)
        mutableFloatStateOf(fraction.coerceIn(0f, 1f))
    }

    val offsetDisplayColor = appColors.textPrimary

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    PlayerPopupTheme(appColors) {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            sheetMaxWidth = if (landscape) 760.dp else BottomSheetDefaults.SheetMaxWidth,
            shape = sheetShape,
            containerColor = Color.Transparent,
            scrimColor = Color.Transparent,
            tonalElevation = 0.dp,
            dragHandle = null,
            contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
        ) {
            KeepPlayerPopupWindowClear()
            @Composable
            fun TrackPreviewCard() {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.Transparent,
                    modifier = Modifier.fillMaxWidth().playerPopupInsetGlass(RoundedCornerShape(16.dp))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(if (landscape) 40.dp else 44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(appColors.cardBorder)
                        ) {
                            AsyncImage(
                                model = rememberOptimizedImageRequest(
                                    track = track,
                                    targetSize = ImageConfig.LIST_ITEM_SIZE
                                ),
                                contentDescription = track.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(if (landscape) 40.dp else 44.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.fullTitle,
                                modifier = Modifier.playerPopupControlContrast(),
                                color = appColors.textPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = track.artist.ifBlank { "Unknown Artist" },
                                modifier = Modifier.playerPopupControlContrast(),
                                color = appColors.textSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            @Composable
            fun OffsetHeroCard(compact: Boolean) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = Color.Transparent,
                    modifier = Modifier.fillMaxWidth().playerPopupInsetGlass(RoundedCornerShape(22.dp))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = if (compact) 14.dp else 18.dp, vertical = if (compact) 12.dp else 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        val activeFontStyle = com.example.ui.theme.LocalAppFontStyle.current
                        Text(
                            text = LyricsOffsetManager.formatOffset(activeOffsetMs),
                            style = (if (compact) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.displaySmall).copy(
                                fontWeight = FontWeight.ExtraBold,
                                fontFamily = if (activeFontStyle == com.example.ui.theme.AppFontStyle.SYSTEM) FontFamily.SansSerif else activeFontStyle.fontFamily,
                                color = offsetDisplayColor,
                                letterSpacing = (-0.5).sp
                            ),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag("lyrics_offset_value_text").playerPopupControlContrast()
                        )

                        Spacer(modifier = Modifier.height(if (compact) 4.dp else 6.dp))

                        Surface(
                            shape = CircleShape,
                            color = Color.Transparent,
                            modifier = Modifier.playerPopupInsetGlass(CircleShape)
                        ) {
                            Text(
                                text = when {
                                    activeOffsetMs == 0 -> "In Exact Sync (0.0s)"
                                    activeOffsetMs > 0 -> "Delayed +${activeOffsetMs}ms • Lyrics appear later"
                                    else -> "Advanced ${activeOffsetMs}ms • Lyrics appear earlier"
                                },
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    color = offsetDisplayColor
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).playerPopupControlContrast()
                            )
                        }

                        Spacer(modifier = Modifier.height(if (compact) 10.dp else 16.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                onClick = {
                                    AppHaptics.performTap(context)
                                    val newOffset = (activeOffsetMs - LyricsOffsetManager.STEP_MS)
                                        .coerceIn(LyricsOffsetManager.MIN_LYRICS_OFFSET_MS, LyricsOffsetManager.MAX_LYRICS_OFFSET_MS)
                                    LyricsOffsetManager.updateCurrentOffset(context, track.id, newOffset, applyToAll)
                                },
                                enabled = activeOffsetMs > LyricsOffsetManager.MIN_LYRICS_OFFSET_MS,
                                shape = CircleShape,
                                color = Color.Transparent,
                                modifier = Modifier
                                    .size(44.dp)
                                    .playerPopupInsetGlass(CircleShape)
                                    .testTag("lyrics_offset_decrease")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Remove,
                                        contentDescription = "Decrease offset",
                                        tint = Color.White.copy(alpha = if (activeOffsetMs > LyricsOffsetManager.MIN_LYRICS_OFFSET_MS) 1f else 0.55f),
                                        modifier = Modifier.size(20.dp).playerPopupControlContrast()
                                    )
                                }
                            }

                            AppSlider(
                                value = sliderFraction,
                                onValueChange = { fraction ->
                                    sliderFraction = fraction
                                    val raw = LyricsOffsetManager.MIN_LYRICS_OFFSET_MS +
                                        fraction * (LyricsOffsetManager.MAX_LYRICS_OFFSET_MS - LyricsOffsetManager.MIN_LYRICS_OFFSET_MS)
                                    val stepped = (raw / LyricsOffsetManager.STEP_MS).roundToInt() * LyricsOffsetManager.STEP_MS
                                    LyricsOffsetManager.updateCurrentOffset(context, track.id, stepped, applyToAll)
                                },
                                accent = appColors.primaryAccent,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("lyrics_offset_slider")
                                    .playerPopupControlContrast(translucent = true)
                            )

                            Surface(
                                onClick = {
                                    AppHaptics.performTap(context)
                                    val newOffset = (activeOffsetMs + LyricsOffsetManager.STEP_MS)
                                        .coerceIn(LyricsOffsetManager.MIN_LYRICS_OFFSET_MS, LyricsOffsetManager.MAX_LYRICS_OFFSET_MS)
                                    LyricsOffsetManager.updateCurrentOffset(context, track.id, newOffset, applyToAll)
                                },
                                enabled = activeOffsetMs < LyricsOffsetManager.MAX_LYRICS_OFFSET_MS,
                                shape = CircleShape,
                                color = Color.Transparent,
                                modifier = Modifier
                                    .size(44.dp)
                                    .playerPopupInsetGlass(CircleShape)
                                    .testTag("lyrics_offset_increase")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = "Increase offset",
                                        tint = Color.White.copy(alpha = if (activeOffsetMs < LyricsOffsetManager.MAX_LYRICS_OFFSET_MS) 1f else 0.55f),
                                        modifier = Modifier.size(20.dp).playerPopupControlContrast()
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(if (compact) 10.dp else 14.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            listOf(
                                Triple("-0.5s", -500, "-0.5s"),
                                Triple("-0.1s", -100, "-0.1s"),
                                Triple("Reset", 0, "Reset"),
                                Triple("+0.1s", 100, "+0.1s"),
                                Triple("+0.5s", 500, "+0.5s")
                            ).forEach { (label, deltaOrTarget, tag) ->
                                val isReset = label == "Reset"
                                val isSelected = if (isReset) activeOffsetMs == 0 else false

                                Surface(
                                    onClick = {
                                        AppHaptics.performTap(context)
                                        val newOffset = if (isReset) {
                                            0
                                        } else {
                                            (activeOffsetMs + deltaOrTarget).coerceIn(
                                                LyricsOffsetManager.MIN_LYRICS_OFFSET_MS,
                                                LyricsOffsetManager.MAX_LYRICS_OFFSET_MS
                                            )
                                        }
                                        LyricsOffsetManager.updateCurrentOffset(context, track.id, newOffset, applyToAll)
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color.Transparent,
                                    modifier = Modifier.testTag("lyrics_offset_chip_$tag")
                                        .playerPopupInsetGlass(RoundedCornerShape(12.dp), emphasized = isSelected)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = if (compact) 8.dp else 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        if (isReset) {
                                            Icon(
                                                imageVector = Icons.Default.RestartAlt,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(14.dp).playerPopupControlContrast()
                                            )
                                        }
                                        Text(
                                            text = label,
                                            modifier = Modifier.playerPopupControlContrast(),
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontWeight = if (isReset || isSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = Color.White
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            @Composable
            fun ApplyGlobalCard() {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.Transparent,
                    modifier = Modifier.fillMaxWidth().playerPopupInsetGlass(RoundedCornerShape(16.dp))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                AppHaptics.performTap(context)
                                applyToAll = !applyToAll
                                LyricsOffsetManager.updateCurrentOffset(context, track.id, activeOffsetMs, applyToAll)
                            }
                            .padding(horizontal = 14.dp, vertical = if (landscape) 10.dp else 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Apply to all songs",
                                modifier = Modifier.playerPopupControlContrast(),
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    color = appColors.textPrimary
                                )
                            )
                            Text(
                                text = if (applyToAll) "Offset affects all playback" else "Offset saved for \"${track.fullTitle}\"",
                                modifier = Modifier.playerPopupControlContrast(),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = appColors.textSecondary
                                ),
                                maxLines = if (landscape) 1 else 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Switch(
                            checked = applyToAll,
                            onCheckedChange = { checked ->
                                AppHaptics.performTap(context)
                                applyToAll = checked
                                LyricsOffsetManager.updateCurrentOffset(context, track.id, activeOffsetMs, checked)
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = Color.White.copy(alpha = 0.36f),
                                checkedBorderColor = Color.Transparent,
                                uncheckedThumbColor = Color.White,
                                uncheckedTrackColor = Color.White.copy(alpha = 0.12f),
                                uncheckedBorderColor = appColors.cardBorder
                            ),
                            modifier = Modifier.testTag("lyrics_offset_apply_all").playerPopupControlContrast(translucent = true)
                        )
                    }
                }
            }

            @Composable
            fun DoneActionButton() {
                Surface(
                    onClick = {
                        AppHaptics.performTap(context)
                        onDismiss()
                    },
                    shape = RoundedCornerShape(16.dp),
                    color = Color.Transparent,
                    contentColor = Color.White,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("lyrics_offset_done_button")
                        .playerPopupInsetGlass(RoundedCornerShape(16.dp), emphasized = true)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp).playerPopupControlContrast()
                            )
                            Text(
                                text = "Done",
                                modifier = Modifier.playerPopupControlContrast(),
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            )
                        }
                    }
                }
            }

            // Draw inside the moving sheet so the handle and content share one registered backdrop.
            Column(
                modifier = modifier.fillMaxWidth().testTag("lyrics_offset_sheet")
                    .background(playerPopupSurfaceColor(), sheetShape)
                    .playerPopupGlass(sheetShape)
                    .windowInsetsPadding(BottomSheetDefaults.windowInsets)
            ) {
                Box(
                    Modifier.align(Alignment.CenterHorizontally)
                        .semantics {
                            dismiss("Dismiss lyrics offset") {
                                onDismiss()
                                true
                            }
                        }
                        .padding(top = if (landscape) 8.dp else 12.dp, bottom = if (landscape) 4.dp else 6.dp)
                        .width(42.dp).height(4.5.dp).playerPopupControlContrast()
                        .background(Color.White, RoundedCornerShape(2.5.dp))
                )
                if (landscape) {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .landscapeSafeHorizontalPadding(true)
                    ) {
                        val useTwoPane = maxWidth >= 560.dp
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .navigationBarsPadding()
                                .padding(horizontal = 20.dp, vertical = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .playerPopupInsetGlass(CircleShape, emphasized = true),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Tune,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(18.dp).playerPopupControlContrast()
                                        )
                                    }
                                    Text(
                                        text = "Lyrics Offset",
                                        modifier = Modifier.playerPopupControlContrast(),
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontWeight = FontWeight.Bold,
                                            color = appColors.textPrimary
                                        )
                                    )
                                    Text(
                                        text = "•  Fine-tune sync timing",
                                        modifier = Modifier.playerPopupControlContrast(),
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            color = appColors.textSecondary
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                IconButton(
                                    onClick = {
                                        AppHaptics.performTap(context)
                                        onDismiss()
                                    },
                                    modifier = Modifier.testTag("lyrics_offset_close_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Close",
                                        tint = Color.White,
                                        modifier = Modifier.playerPopupControlContrast()
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            if (useTwoPane) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Box(modifier = Modifier.weight(1.15f)) {
                                        OffsetHeroCard(compact = true)
                                    }
                                    Column(
                                        modifier = Modifier.weight(0.85f),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        TrackPreviewCard()
                                        ApplyGlobalCard()
                                        DoneActionButton()
                                    }
                                }
                            } else {
                                TrackPreviewCard()
                                Spacer(modifier = Modifier.height(10.dp))
                                OffsetHeroCard(compact = true)
                                Spacer(modifier = Modifier.height(10.dp))
                                ApplyGlobalCard()
                                Spacer(modifier = Modifier.height(10.dp))
                                DoneActionButton()
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                        }
                    }
                } else {
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val metrics = rememberAdaptivePopupMetrics(maxWidth, maxHeight)
                        val compact = metrics.isCompact
                        val maxSheetHeight = metrics.maxDialogHeight(heightFraction = 0.86f)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = maxSheetHeight)
                                .verticalScroll(rememberScrollState())
                                .navigationBarsPadding()
                                .padding(
                                    horizontal = if (compact) 14.dp else 20.dp,
                                    vertical = if (compact) 4.dp else 6.dp
                                )
                        ) {
                            // Header Row
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(if (compact) 36.dp else 42.dp)
                                            .clip(CircleShape)
                                            .playerPopupInsetGlass(CircleShape, emphasized = true),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Tune,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(if (compact) 19.dp else 22.dp).playerPopupControlContrast()
                                        )
                                    }

                                    Column {
                                        Text(
                                            text = "Lyrics Offset",
                                            modifier = Modifier.playerPopupControlContrast(),
                                            style = (if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge).copy(
                                                fontWeight = FontWeight.Bold,
                                                color = appColors.textPrimary
                                            )
                                        )
                                        Text(
                                            text = "Fine-tune sync timing with vocal audio",
                                            modifier = Modifier.playerPopupControlContrast(),
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                color = appColors.textSecondary
                                            ),
                                            maxLines = if (compact) 1 else 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                IconButton(
                                    onClick = {
                                        AppHaptics.performTap(context)
                                        onDismiss()
                                    },
                                    modifier = Modifier.testTag("lyrics_offset_close_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Close",
                                        tint = Color.White,
                                        modifier = Modifier.playerPopupControlContrast()
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(if (compact) 10.dp else 14.dp))
                            TrackPreviewCard()
                            Spacer(modifier = Modifier.height(if (compact) 10.dp else 14.dp))
                            OffsetHeroCard(compact = compact)
                            Spacer(modifier = Modifier.height(if (compact) 10.dp else 12.dp))
                            ApplyGlobalCard()
                            Spacer(modifier = Modifier.height(if (compact) 10.dp else 14.dp))
                            DoneActionButton()
                            Spacer(modifier = Modifier.height(if (compact) 6.dp else 8.dp))
                        }
                    }
                }
            }
        }
    }
}
