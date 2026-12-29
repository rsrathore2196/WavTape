package com.example.ui.components

import android.os.Build
import com.example.performance.AppDispatchers

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.withFrameMillis
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.produceState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.LyricLine
import com.example.data.model.LyricWord
import com.example.data.model.TrackLyrics
import com.example.ui.theme.AppFontStyle
import com.example.ui.theme.LocalAppColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.ceil
import kotlin.math.floor

private val LyricsFontFamily by lazy {
    FontFamily(android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD))
}

internal const val LyricsRecenterDurationMs = 820
internal val LyricsRecenterEasing = CubicBezierEasing(0.42f, 0f, 0.16f, 1f)
internal val LyricsLineTransitionEasing = CubicBezierEasing(0.32f, 0f, 0.16f, 1f)
private val LyricsScaleHeadroom = 10.dp
private val LyricsLineWaitingDrop = 2.5.dp
private const val BlurQuantStepPx = 0.5f
private val LyricsBlurCache: Array<RenderEffect?> = arrayOfNulls(16)

internal data class LyricsFontMetrics(val fontSizeSp: Float, val lineHeightSp: Float)

/** Shared font metrics matching AppFontStyle optical width & line-height scales across layout and measurement. */
internal fun resolveLyricsFontMetrics(textSizeSp: Int, fontStyle: AppFontStyle): LyricsFontMetrics {
    val fontSizeSp = textSizeSp * fontStyle.opticalScale
    val lineHeightSp = fontSizeSp * 1.24f * fontStyle.lineHeightScale
    return LyricsFontMetrics(fontSizeSp = fontSizeSp, lineHeightSp = lineHeightSp)
}

/** Detects whether a lyric line's reading edge is right-to-left using its first strong directional character. */
internal fun isRtlLyricLine(text: String, layoutDirection: LayoutDirection): Boolean {
    for (ch in text) {
        when (Character.getDirectionality(ch)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
        }
    }
    return layoutDirection == LayoutDirection.Rtl
}

/** Anchors whole-line scaling to the line's true reading edge (right for RTL, left for LTR). */
internal fun lyricsRowTransformOrigin(isRtl: Boolean): TransformOrigin =
    TransformOrigin(pivotFractionX = if (isRtl) 1f else 0f, pivotFractionY = 0.5f)

/**
 * Estimates signed pixel distance from the current viewport position to center [targetIndex]
 * without snapping or teleporting. Once the target enters visibleItemsInfo, exact bounds take over.
 */
internal fun estimateScrollDistanceToTarget(
    targetIndex: Int,
    targetHeightPx: Float,
    viewportCenterPx: Float,
    spacingPx: Float,
    anchorIndex: Int,
    anchorOffsetPx: Float,
    anchorSizePx: Float,
    knownHeights: Map<Int, Int>,
    averageItemSizePx: Float
): Float {
    val targetCenter = if (targetIndex > anchorIndex) {
        var cursor = anchorOffsetPx + anchorSizePx
        for (i in (anchorIndex + 1) until targetIndex) {
            cursor += spacingPx + (knownHeights[i]?.toFloat() ?: averageItemSizePx)
        }
        cursor + spacingPx + targetHeightPx / 2f
    } else if (targetIndex < anchorIndex) {
        var cursor = anchorOffsetPx
        for (i in (anchorIndex - 1) downTo (targetIndex + 1)) {
            cursor -= spacingPx + (knownHeights[i]?.toFloat() ?: averageItemSizePx)
        }
        cursor - spacingPx - targetHeightPx / 2f
    } else {
        anchorOffsetPx + anchorSizePx / 2f
    }
    return targetCenter - viewportCenterPx
}

internal data class LyricRowVisualState(
    val alpha: Float,
    val scale: Float,
    val blurRadius: Float,
    val isActive: Boolean,
    val isPast: Boolean
)

/** Distance-based whole-line emphasis states decoupled from child word-level karaoke timing. */
internal fun lyricRowVisualState(
    index: Int,
    activeLineIndex: Int,
    isSynced: Boolean,
    highContrast: Boolean
): LyricRowVisualState {
    if (!isSynced) {
        return LyricRowVisualState(alpha = 1f, scale = 1f, blurRadius = 0f, isActive = false, isPast = false)
    }
    if (activeLineIndex < 0) {
        val alpha = when (index) {
            0 -> 1f
            1 -> if (highContrast) 0.90f else 0.78f
            2 -> if (highContrast) 0.84f else 0.58f
            else -> if (highContrast) 0.76f else 0.42f
        }
        val scale = when (index) {
            0 -> 1.02f
            1 -> 0.98f
            2 -> 0.96f
            else -> 0.95f
        }
        val blur = if (highContrast) 0f else when (index) {
            0 -> 0f
            1 -> 1.5f
            2 -> 3.0f
            else -> 4.5f
        }
        return LyricRowVisualState(alpha = alpha, scale = scale, blurRadius = blur, isActive = false, isPast = false)
    }
    val isActive = index == activeLineIndex
    val isPast = index < activeLineIndex
    val distance = kotlin.math.abs(index - activeLineIndex)
    val alpha = when {
        isActive -> 1f
        highContrast && isPast -> when (distance) { 1 -> 0.72f; 2 -> 0.64f; else -> 0.58f }
        highContrast -> when (distance) { 1 -> 0.88f; 2 -> 0.80f; else -> 0.72f }
        isPast -> when (distance) { 1 -> 0.42f; 2 -> 0.30f; else -> 0.22f }
        distance == 1 -> 0.72f
        distance == 2 -> 0.52f
        else -> 0.36f
    }
    val scale = when {
        isActive -> 1.04f
        isPast && distance == 1 -> 0.95f
        isPast -> 0.93f
        distance == 1 -> 0.98f
        distance == 2 -> 0.96f
        else -> 0.95f
    }
    val blur = if (highContrast || isActive) 0f else when {
        isPast && distance == 1 -> 2.2f
        isPast -> 4.8f
        distance == 1 -> 1.8f
        distance == 2 -> 3.5f
        else -> 5.0f
    }
    return LyricRowVisualState(alpha = alpha, scale = scale, blurRadius = blur, isActive = isActive, isPast = isPast)
}

internal fun blurEffectForRadius(radius: Float): RenderEffect? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || radius <= 0.05f) return null
    val step = (radius / BlurQuantStepPx).roundToInt().coerceIn(1, LyricsBlurCache.lastIndex)
    LyricsBlurCache[step]?.let { return it }
    val quantised = step * BlurQuantStepPx
    return android.graphics.RenderEffect
        .createBlurEffect(quantised, quantised, android.graphics.Shader.TileMode.DECAL)
        .asComposeRenderEffect()
        .also { LyricsBlurCache[step] = it }
}

/**
 * Word metadata pre-mapped to character index ranges inside line.text.
 */
private data class MeasuredWord(
    val word: LyricWord,
    val charStart: Int,
    val charEnd: Int
)

/**
 * Continuous Karaoke-Style Time-Synced Lyrics View for WavTape.
 *
 * 1. Fluid Karaoke Highlighting & Line Transitions:
 *    - Continuous overlay reveal across the stable existing text.
 *    - Identical glyph positions, font sizing, and line wraps with zero layout recalculation.
 *    - Lifts timed shaped runs in the draw phase without changing wrapping or measurement.
 *
 * 2. Provider-Timed Animation:
 *    - Preserves genuine syllable progression in every language; otherwise uses reliable word timing.
 *    - Preserves script shaping, combining marks, matras, and conjuncts intact.
 *
 * 3. Vocal Timings & Silent Gaps:
 *    - Progress = clamp((position - startTime) / (endTime - startTime), 0, 1).
 *    - Begins when unit begins, finishes at vocal end, and holds completed through silent pauses.
 *
 * 4. High-Fidelity Scrolling & Seeking:
 *    - Driven by currentPositionProvider() on 60/120Hz display refresh frames.
 *    - Smooth centered scrolling decoupled from vocal timing.
 */
@Composable
fun SyncedLyricsView(
    lyrics: TrackLyrics?,
    currentPositionMs: Long = 0L,
    playbackPositionFlow: StateFlow<Long>? = null,
    isPlaying: Boolean = true,
    onSeekTo: (Long) -> Unit,
    dominantColor: Color = Color.Transparent,
    accentColor: Color = Color.White,
    isDark: Boolean = LocalAppColors.current.isDark,
    onRetry: () -> Unit = {},
    currentPositionProvider: () -> Long = { playbackPositionFlow?.value ?: currentPositionMs },
    modifier: Modifier = Modifier,
    viewportAnimating: Boolean = false,
    showRomanization: Boolean = true,
    showTranslation: Boolean = true,
    lyricsOffsetMs: Int = 0,
    accentColorState: State<Color>? = null,
    active: Boolean = true,
    playerGlassRetry: Boolean = false,
    entryVisible: Boolean? = null
) {
    val appColors = LocalAppColors.current
    val context = LocalContext.current
    val lyricsPreferences = remember(context) { com.example.data.local.OtherSettingsPreferences.observeLyricsSettings(context) }
    val lyricsSettings by lyricsPreferences.collectAsStateWithLifecycle()
    val lyricsTextSize = lyricsSettings.textSizeSp
    val lyricsTextScale = lyricsTextSize / 28f
    val haptic = LocalHapticFeedback.current

    val lines = lyrics?.lines ?: emptyList()
    val isSynced = lyrics?.isSynced == true
    val hasLines = lines.isNotEmpty()
    var entryPositioned by remember(entryVisible, lyrics?.trackId, isSynced, hasLines) {
        mutableStateOf(!isSynced || !hasLines)
    }
    val entry = if (entryVisible != null && hasLines) {
        remember(entryVisible, lyrics?.trackId, isSynced, hasLines) { Animatable(0f) }
    } else null
    LaunchedEffect(entry, entryPositioned) {
        if (entryVisible == true && entryPositioned) {
            entry?.animateTo(1f, tween(240, easing = LinearOutSlowInEasing))
        }
    }
    if (entryVisible == true && entry != null) {
        rememberLyricsViewportActivity(entry.asState(), expanded = true, active = active)
    }

    // Always read the latest callback: the default callback captures currentPositionMs.
    // Do not take max(flow, player): a delayed flow emission must not undo a backward seek.
    val latestPositionProvider by rememberUpdatedState(currentPositionProvider)
    val latestActive by rememberUpdatedState(active)
    var currentPlayheadMs by remember(lyrics?.trackId) {
        mutableLongStateOf(if (active) latestPositionProvider() else currentPositionMs)
    }
    // One display-frame clock feeds both centering and the draw phase. Never tween the playhead:
    // easing a timestamp introduces vocal lag and can keep highlighting after a pause or seek.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(isSynced, isPlaying, lyrics?.trackId, lifecycle, active) {
        if (!isSynced || !active) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (latestActive) currentPlayheadMs = latestPositionProvider()
            if (isPlaying) while (isActive) {
                // A queued frame can arrive before LaunchedEffect's old job is
                // cancelled. Hidden retained panels must not read the clock then.
                withFrameMillis { if (latestActive) currentPlayheadMs = latestPositionProvider() }
            }
        }
    }
    LaunchedEffect(currentPositionMs, isPlaying, lyrics?.trackId, active) {
        if (active) currentPlayheadMs = latestPositionProvider()
    }
    LaunchedEffect(playbackPositionFlow, isPlaying, lyrics?.trackId, lifecycle, active) {
        if (!isPlaying && active) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            playbackPositionFlow?.collect { if (latestActive) currentPlayheadMs = latestPositionProvider() }
        }
    }

    // A movable key hashes the entire document (including every word/syllable)
    // on Main. A remembered state keeps the same reset/cancellation behavior
    // without that recursive work during the incoming composition.
    val timelineState = remember(lines, isSynced) { mutableStateOf<LyricLineTimeline?>(null) }
    val timeline by timelineState
    LaunchedEffect(timelineState) {
        if (isSynced) timelineState.value = withContext(AppDispatchers.CpuBounded) { LyricLineTimeline.from(lines) }
    }
    val activeLineIndex by remember(lyrics?.trackId, lines, isSynced, lyricsOffsetMs, timeline) {
        derivedStateOf {
            if (!isSynced) -1
            else {
                val effectivePlayhead = (currentPlayheadMs - lyricsOffsetMs).coerceAtLeast(0L)
                timeline?.activeLine(effectivePlayhead)
                    ?: lines.indexOfLast { effectivePlayhead >= it.timestampMs }
            }
        }
    }
    // Seed the incoming viewport from the live playhead, including lyrics that
    // arrive after opening. Never reveal line zero while waiting for the transition.
    val listState = key(lyrics?.trackId, isSynced) {
        rememberLazyListState(initialFirstVisibleItemIndex = activeLineIndex.coerceAtLeast(0))
    }

    // A gesture temporarily suspends following; the fling can finish before we resume.
    // Reference-counted autoScrollCount ensures cancelling an older scroll never drops followPlayback.
    val isDragged by listState.interactionSource.collectIsDraggedAsState()
    var autoScrollCount by remember(lyrics?.trackId) { mutableIntStateOf(0) }
    var followPlayback by remember(lyrics?.trackId) { mutableStateOf(true) }
    val userScrolling by remember(listState) {
        derivedStateOf { isDragged || (listState.isScrollInProgress && autoScrollCount == 0) }
    }
    LaunchedEffect(userScrolling, lyrics?.trackId) {
        if (userScrolling) {
            followPlayback = false
        } else if (!followPlayback) {
            snapshotFlow { listState.isScrollInProgress }.first { !it }
            delay(1_200L)
            followPlayback = true
        }
    }

    // Width changes during expansion need measurement, not a composition/scroll restart each frame.
    val viewportWidth by produceState(0, listState, viewportAnimating, active) {
        if (!viewportAnimating && active) snapshotFlow { listState.layoutInfo.viewportSize.width }.collect { value = it }
    }
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val activeFontStyle = com.example.ui.theme.LocalAppFontStyle.current
    val effectiveLyricsFont = remember(activeFontStyle) {
        if (activeFontStyle == com.example.ui.theme.AppFontStyle.SYSTEM) LyricsFontFamily else activeFontStyle.fontFamily
    }
    val fontMetrics = remember(lyricsTextSize, activeFontStyle) {
        resolveLyricsFontMetrics(lyricsTextSize, activeFontStyle)
    }
    val lyricStyle = LocalTextStyle.current.copy(
        fontSize = fontMetrics.fontSizeSp.sp,
        lineHeight = fontMetrics.lineHeightSp.sp,
        fontWeight = FontWeight.ExtraBold,
        fontFamily = effectiveLyricsFont,
        textAlign = TextAlign.Start
    )
    val romanizationStyle = LocalTextStyle.current.copy(fontSize = (14 * lyricsTextScale).sp, lineHeight = (18 * lyricsTextScale).sp,
        fontWeight = FontWeight.Medium, textAlign = TextAlign.Start)
    val rowHeights = remember(lyrics?.trackId, lines, viewportWidth, density, lyricStyle, romanizationStyle,
        showRomanization, showTranslation) { mutableMapOf<Int, Int>() }
    var hasInitialScrolled by remember(lyrics?.trackId) { mutableStateOf(false) }
    var centeredLineIndex by remember(lyrics?.trackId) { mutableIntStateOf(-1) }
    LaunchedEffect(lyrics?.trackId, lines, activeLineIndex, isSynced, followPlayback, isDragged,
        viewportWidth, rowHeights, viewportAnimating, active, entryVisible) {
        if (entryVisible == false || !isSynced || !hasLines) return@LaunchedEffect
        if (!followPlayback || isDragged) {
            entryPositioned = true
            return@LaunchedEffect
        }
        // Center the incoming vocal before revealing it, even if a quick reopen
        // retains this view. Later resizes wait for stable bounds instead of restarting a scroll.
        val targetIndex = activeLineIndex.coerceAtLeast(0)
        val positioningEntrance = entryVisible == true && !entryPositioned
        if (!positioningEntrance && viewportAnimating && hasInitialScrolled && centeredLineIndex == targetIndex) return@LaunchedEffect
        // Before the first vocal, show the first line without marking it active.
        val animateFollow = !positioningEntrance && hasInitialScrolled && !viewportAnimating && centeredLineIndex != targetIndex
        snapshotFlow { listState.layoutInfo }.first {
            it.viewportSize.height > 0 && it.totalItemsCount == lines.size
        }

        val layout = listState.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.index == targetIndex }
        // Item offsets include the negative viewport start caused by content padding.
        // Using viewportSize / 2 alone shifts the vocal line down by the top padding.
        val viewportCenter = (layout.viewportStartOffset + layout.viewportEndOffset) / 2f
        val itemSpacingPx = with(density) { 22.dp.toPx() }
        autoScrollCount++
        try {
            if (item == null) {
                // LazyColumn's viewportSize.width already excludes its own trailing padding.
                val contentWidthPx = layout.viewportSize.width.coerceAtLeast(1)
                val targetHeight = rowHeights[targetIndex] ?: run {
                    val line = lines[targetIndex]
                    val constraints = Constraints(maxWidth = contentWidthPx)
                    val mainHeight = textMeasurer.measure(line.text, style = lyricStyle, constraints = constraints).size.height
                    val romanizationHeight = line.romanization?.takeIf { showRomanization && it.isNotBlank() }?.let {
                        textMeasurer.measure(it, style = romanizationStyle, constraints = constraints).size.height + with(density) { 4.dp.roundToPx() }
                    } ?: 0
                    val translationHeight = line.translation?.takeIf { showTranslation && it.isNotBlank() }?.let {
                        textMeasurer.measure(it, style = romanizationStyle, constraints = constraints).size.height + with(density) { 4.dp.roundToPx() }
                    } ?: 0
                    mainHeight + romanizationHeight + translationHeight + with(density) { 6.dp.roundToPx() * 2 }
                }
                val scrollOffset = (targetHeight / 2f - viewportCenter).roundToInt()
                if (animateFollow && layout.visibleItemsInfo.isNotEmpty()) {
                    val visible = layout.visibleItemsInfo
                    val averageSizePx = visible.map { it.size }.average().toFloat().coerceAtLeast(1f)
                    val firstAnchor = visible.first()
                    val lastAnchor = visible.last()
                    val initialEstimate = if (targetIndex > lastAnchor.index) {
                        estimateScrollDistanceToTarget(
                            targetIndex = targetIndex,
                            targetHeightPx = targetHeight.toFloat(),
                            viewportCenterPx = viewportCenter,
                            spacingPx = itemSpacingPx,
                            anchorIndex = lastAnchor.index,
                            anchorOffsetPx = lastAnchor.offset.toFloat(),
                            anchorSizePx = lastAnchor.size.toFloat(),
                            knownHeights = rowHeights,
                            averageItemSizePx = averageSizePx
                        )
                    } else {
                        estimateScrollDistanceToTarget(
                            targetIndex = targetIndex,
                            targetHeightPx = targetHeight.toFloat(),
                            viewportCenterPx = viewportCenter,
                            spacingPx = itemSpacingPx,
                            anchorIndex = firstAnchor.index,
                            anchorOffsetPx = firstAnchor.offset.toFloat(),
                            anchorSizePx = firstAnchor.size.toFloat(),
                            knownHeights = rowHeights,
                            averageItemSizePx = averageSizePx
                        )
                    }
                    val rowDelta = kotlin.math.abs(targetIndex - (if (targetIndex > lastAnchor.index) lastAnchor.index else firstAnchor.index))
                    val durationMs = (LyricsRecenterDurationMs + (rowDelta * 12)).coerceIn(LyricsRecenterDurationMs, 980)
                    var landed = false
                    listState.scroll {
                        var prevValue = 0f
                        var remainingEstimate = initialEstimate
                        animate(
                            initialValue = 0f,
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = durationMs, easing = LyricsRecenterEasing)
                        ) { value, _ ->
                            val nowLayout = listState.layoutInfo
                            val nowCenter = (nowLayout.viewportStartOffset + nowLayout.viewportEndOffset) / 2f
                            val visibleTarget = nowLayout.visibleItemsInfo.firstOrNull { it.index == targetIndex }
                            val remaining = if (visibleTarget != null) {
                                landed = true
                                (visibleTarget.offset + visibleTarget.size / 2f - nowCenter).also {
                                    remainingEstimate = it
                                }
                            } else {
                                val nowVisible = nowLayout.visibleItemsInfo
                                if (nowVisible.isNotEmpty()) {
                                    val nowAvg = nowVisible.map { it.size }.average().toFloat().coerceAtLeast(1f)
                                    val anchor = if (targetIndex > nowVisible.last().index) nowVisible.last() else nowVisible.first()
                                    estimateScrollDistanceToTarget(
                                        targetIndex = targetIndex,
                                        targetHeightPx = targetHeight.toFloat(),
                                        viewportCenterPx = nowCenter,
                                        spacingPx = itemSpacingPx,
                                        anchorIndex = anchor.index,
                                        anchorOffsetPx = anchor.offset.toFloat(),
                                        anchorSizePx = anchor.size.toFloat(),
                                        knownHeights = rowHeights,
                                        averageItemSizePx = nowAvg
                                    ).also { remainingEstimate = it }
                                } else {
                                    remainingEstimate
                                }
                            }
                            val denom = (1f - prevValue).coerceAtLeast(0.0001f)
                            val fraction = ((value - prevValue) / denom).coerceIn(0f, 1f)
                            val step = remaining * fraction
                            val consumed = scrollBy(step)
                            remainingEstimate -= consumed
                            prevValue = value
                        }
                    }
                    // Rare fallback when intermediate offscreen rows varied wildly from the estimate.
                    if (!landed && listState.layoutInfo.visibleItemsInfo.none { it.index == targetIndex }) {
                        listState.animateScrollToItem(targetIndex, scrollOffset)
                    }
                } else {
                    listState.scrollToItem(targetIndex, scrollOffset)
                }
            } else {
                val distanceToCenter = item.offset + item.size / 2f - viewportCenter
                if (kotlin.math.abs(distanceToCenter) > 1f) {
                    if (animateFollow) {
                        listState.animateScrollBy(
                            distanceToCenter,
                            animationSpec = tween(durationMillis = LyricsRecenterDurationMs, easing = LyricsRecenterEasing)
                        )
                    } else {
                        listState.scrollBy(distanceToCenter)
                    }
                }
            }
        } finally {
            autoScrollCount = (autoScrollCount - 1).coerceAtLeast(0)
        }
        hasInitialScrolled = true
        centeredLineIndex = targetIndex
        entryPositioned = true
    }

    val activeTextColor = if (isDark) Color(0xFFFFFFFF) else Color(0xFF000000)
    val inactiveTextColor = if (appColors.highContrastTypography) {
        if (isDark) Color.White.copy(alpha = 0.90f) else Color.Black.copy(alpha = 0.90f)
    } else if (isDark) Color(0xFFFFFFFF).copy(alpha = 0.62f) else Color(0xFF000000).copy(alpha = 0.60f)

    val centeredPadding = remember(density) { LyricsViewportPadding(density) }
    val stableHeight = LocalStableLyricsHeight.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(24.dp))
            .testTag("synced_lyrics_view")
            // Translate/clip cached list geometry instead of measuring it at every animation size.
            .lyricsViewportWindow(centeredPadding, stableHeight, LocalLyricsBodyGeometry.current)
    ) {
        if (lyrics == null) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(36.dp),
                        color = activeTextColor,
                        strokeWidth = 2.5.dp
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "Searching live lyrics...",
                        color = inactiveTextColor,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        } else if (lines.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = inactiveTextColor,
                        modifier = Modifier.size(44.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Lyrics not available",
                        color = activeTextColor,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "No synchronized lyrics found for this song",
                        color = inactiveTextColor,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    val retryShape = RoundedCornerShape(16.dp)
                    OutlinedButton(
                        onClick = onRetry,
                        modifier = if (playerGlassRetry) Modifier.playerLiquidGlassButton(appColors, retryShape) else Modifier,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = activeTextColor
                        ),
                        border = if (playerGlassRetry) null else BorderStroke(
                            1.dp,
                            if (isDark) Color.White.copy(alpha = 0.35f) else Color.Black.copy(alpha = 0.25f)
                        ),
                        shape = retryShape
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Retry Search",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Retry Search",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(end = LyricsScaleHeadroom)
                    .then(if (entry == null) Modifier else Modifier.graphicsLayer {
                        alpha = entry.value
                        translationY = (1f - entry.value) * 8.dp.toPx()
                    }),
                contentPadding = if (isSynced) centeredPadding else PaddingValues(top = 36.dp, bottom = 48.dp),
                verticalArrangement = if (isSynced) Arrangement.spacedBy(22.dp) else Arrangement.spacedBy(14.dp)
            ) {
                itemsIndexed(lines, key = { index, item -> "${item.timestampMs}_$index" }) { index, item ->
                    val visualState = lyricRowVisualState(
                        index = index,
                        activeLineIndex = activeLineIndex,
                        isSynced = isSynced,
                        highContrast = appColors.highContrastTypography
                    )
                    val isActive = visualState.isActive
                    val isPast = visualState.isPast
                    val unfocusedTextColor = if (isDark) Color.White.copy(alpha = 0.44f) else Color.Black.copy(alpha = 0.40f)

                    val animatedAlpha by animateFloatAsState(
                        targetValue = visualState.alpha,
                        animationSpec = tween(durationMillis = 560, easing = LyricsLineTransitionEasing),
                        label = "lyric_alpha_$index"
                    )

                    val animatedScale by animateFloatAsState(
                        targetValue = visualState.scale,
                        animationSpec = tween(durationMillis = 560, easing = LyricsLineTransitionEasing),
                        label = "lyric_scale_$index"
                    )

                    val animatedBlur by animateFloatAsState(
                        targetValue = visualState.blurRadius,
                        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
                        label = "lyric_blur_$index"
                    )

                    // Only lines without word timing gently rise into place as a whole;
                    // word-timed lines keep parent translationY at 0 so child vocalLift is pure.
                    val hasWordTiming = item.words.any { it.isReliableTiming && it.durationMs > 0 }
                    val animatedDrop by animateFloatAsState(
                        targetValue = if (!isSynced || isActive || hasWordTiming) 0f else 1f,
                        animationSpec = spring(
                            dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
                            stiffness = androidx.compose.animation.core.Spring.StiffnessLow
                        ),
                        label = "lyric_drop_$index"
                    )
                    val suppressBlur = userScrolling || !followPlayback || viewportAnimating || appColors.highContrastTypography
                    val layoutDirection = LocalLayoutDirection.current
                    val isLineRtl = isRtlLyricLine(item.text, layoutDirection)
                    val lineTextAlign = if (isLineRtl) TextAlign.Right else TextAlign.Left

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { rowHeights[index] = it.height }
                            .graphicsLayer {
                                alpha = animatedAlpha
                                scaleX = animatedScale
                                scaleY = animatedScale
                                translationY = if (hasWordTiming) 0f else animatedDrop * LyricsLineWaitingDrop.toPx()
                                transformOrigin = lyricsRowTransformOrigin(isLineRtl)
                                renderEffect = if (suppressBlur) null else blurEffectForRadius(animatedBlur)
                            }
                            .clickable(
                                enabled = isSynced,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = playerControlRipple,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    followPlayback = true
                                    onSeekTo((item.timestampMs + lyricsOffsetMs).coerceAtLeast(0L))
                                }
                            )
                            .padding(vertical = if (isSynced) 6.dp else 3.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        // 1. Romanization subtitle (if available)
                        if (showRomanization && !item.romanization.isNullOrBlank()) {
                            Text(
                                text = item.romanization,
                                fontSize = romanizationStyle.fontSize,
                                fontWeight = FontWeight.Medium,
                                lineHeight = romanizationStyle.lineHeight,
                                color = if (isActive) activeTextColor.copy(alpha = 0.85f) else inactiveTextColor.copy(alpha = 0.55f),
                                textAlign = lineTextAlign,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        // 2. Karaoke Line Text Composable
                        KaraokeLineItem(
                            textSizeSp = lyricsTextSize,
                            line = item,
                            nextLine = lines.getOrNull(index + 1),
                            isActive = isActive,
                            isPast = isPast,
                            isSynced = isSynced,
                            isPlaying = isPlaying,
                            viewportAnimating = viewportAnimating,
                            trackLanguage = lyrics.language,
                            trackArtist = lyrics.artist,
                            activeTextColor = activeTextColor,
                            inactiveTextColor = if (isActive) inactiveTextColor else unfocusedTextColor,
                            timedInactiveTextColor = unfocusedTextColor,
                            accentColor = accentColor,
                            accentColorState = accentColorState,
                            textAlign = lineTextAlign,
                            currentPositionProvider = {
                                (currentPlayheadMs - lyricsOffsetMs).coerceAtLeast(0L)
                            }
                        )
                        if (showTranslation && !item.translation.isNullOrBlank()) {
                            Text(text = item.translation, style = romanizationStyle.copy(textAlign = lineTextAlign),
                                color = if (isActive) activeTextColor.copy(alpha = 0.85f) else inactiveTextColor.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth().testTag("lyrics_translation_$index"))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Renders a single lyric line with continuous karaoke reveal:
 * - Base layer: Unaltered full text rendered in inactive color. Stable layout & glyph positions.
 * - Overlay layer: Exact same text in active color, clipped in Draw phase according to vocal intervals.
 * - Supports wrapped multi-line text cleanly without horizontal/vertical bleeding.
 */
@Composable
private fun KaraokeLineItem(
    textSizeSp: Int,
    line: LyricLine,
    nextLine: LyricLine?,
    isActive: Boolean,
    isPast: Boolean,
    isSynced: Boolean,
    isPlaying: Boolean,
    viewportAnimating: Boolean,
    trackLanguage: String?,
    trackArtist: String?,
    activeTextColor: Color,
    inactiveTextColor: Color,
    timedInactiveTextColor: Color,
    accentColor: Color,
    accentColorState: State<Color>?,
    textAlign: TextAlign = TextAlign.Start,
    currentPositionProvider: () -> Long
) {
    // Keep line wrapping and row height fixed as activity changes. Emphasis is a
    // top-anchored graphics transform, so it cannot invalidate the centering target.
    val activeFontStyle = com.example.ui.theme.LocalAppFontStyle.current
    val effectiveLyricsFont = remember(activeFontStyle) {
        if (activeFontStyle == com.example.ui.theme.AppFontStyle.SYSTEM) LyricsFontFamily else activeFontStyle.fontFamily
    }
    val fontMetrics = remember(textSizeSp, activeFontStyle) {
        resolveLyricsFontMetrics(textSizeSp, activeFontStyle)
    }
    val fontSize = fontMetrics.fontSizeSp.sp
    val fontWeight = FontWeight.ExtraBold
    val lineHeight = fontMetrics.lineHeightSp.sp
    val glowFocus = animateFloatAsState(
        targetValue = if (isActive) 1f else 0f,
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "lyric_glow_focus"
    )
    val needsRevealGeometry by remember(isActive, glowFocus) {
        derivedStateOf { isActive || glowFocus.value > 0f }
    }

    if (!isSynced) {
        Text(
            text = line.text,
            fontSize = fontSize,
            fontWeight = fontWeight,
            fontFamily = effectiveLyricsFont,
            lineHeight = lineHeight,
            color = activeTextColor,
            textAlign = textAlign,
            modifier = Modifier.fillMaxWidth()
        )
        return
    }

    val measuredWords = remember(line.text, line.words) {
        val result = mutableListOf<MeasuredWord>()
        var cursor = 0
        for (word in line.words) {
            val match = line.text.indexOf(word.text, startIndex = cursor)
            if (word.text.isBlank() || match < 0) continue
            cursor = match + word.text.length
            if (word.isReliableTiming && word.durationMs > 0) {
                result.add(MeasuredWord(word, match, cursor))
            }
        }
        result
    }
    // Focusing a timed line must not brighten words whose vocals have not arrived.
    val baseTextColor = if (measuredWords.isNotEmpty()) timedInactiveTextColor else inactiveTextColor
    var textLayoutResult by remember(line.text) { mutableStateOf<TextLayoutResult?>(null) }
    val latestPosition by rememberUpdatedState(currentPositionProvider)
    val density = LocalDensity.current
    val broadRadius = with(density) { 6.dp.toPx() }
    val coreRadius = with(density) { 1.5.dp.toPx() }
    // Upcoming/inactive rows draw plain text. Preparing their glyph bounds and
    // shaders during entrance/reflow cannot affect any visible reveal.
    val wordRuns = remember(textLayoutResult, measuredWords, needsRevealGeometry) {
        if (needsRevealGeometry) textLayoutResult?.let { buildWordRuns(it, measuredWords) } ?: emptyList()
        else emptyList()
    }
    val revealUnits = remember(wordRuns) { wordRuns.flatMap { it.reveals } }
    val fallbackRegions = remember(textLayoutResult, revealUnits, needsRevealGeometry) {
        val layout = textLayoutResult
        if (!needsRevealGeometry || layout == null || revealUnits.isNotEmpty()) emptyList() else
            (0 until layout.lineCount).map { index ->
                RevealRegion(Rect(layout.getLineLeft(index), layout.getLineTop(index), layout.getLineRight(index), layout.getLineBottom(index)),
                    layout.getParagraphDirection(layout.getLineStart(index)) == ResolvedTextDirection.Rtl)
            }
    }
    // Only active lines prepare halos. Keep the finished immutable masks through
    // the outgoing fade; provider-frame updates never restart this preparation.
    var glyphGlows by remember(line.text, measuredWords, density) { mutableStateOf<PreparedGlyphGlows?>(null) }
    val glowLayout = if (viewportAnimating) null else textLayoutResult
    LaunchedEffect(glowLayout, isActive, broadRadius, coreRadius) {
        val layout = glowLayout ?: return@LaunchedEffect
        // Width changes can reshape the paragraph each frame in landscape.
        // Never allocate new halo bitmaps for intermediate transition geometry.
        if (!isActive || glyphGlows?.matches(layout) == true) return@LaunchedEffect
        val regions = if (revealUnits.isEmpty()) fallbackRegions else revealUnits.flatMap { it.regions }
        // Halo allocation/painting is optional while the player or another page
        // is moving; retain the existing lyric text and reveal during that interval.
        com.example.performance.BackgroundWorkCoordinator.awaitNavigationIdle()
        glyphGlows = prepareGlyphGlows(layout, regions, broadRadius, coreRadius)
    }

    Text(
        text = line.text,
        fontSize = fontSize,
        fontWeight = fontWeight,
        fontFamily = effectiveLyricsFont,
        lineHeight = lineHeight,
        // Sung and upcoming inactive lines share a fainter color; the live reveal stays unchanged.
        color = baseTextColor,
        textAlign = textAlign,
        onTextLayout = { textLayoutResult = it },
        modifier = Modifier.fillMaxWidth().drawWithCache {
            val layout = textLayoutResult
            // Glyph bounds and wrapped/bidirectional runs are prepared once, not per frame.
            val units = revealUnits
            val runs = wordRuns
            val fallbackRows = fallbackRegions
            val completed = Path()
            val moving = Path()
            val liftedCompleted = Path()
            val liftHeight = 2.dp.toPx()
            val feather = 8.dp.toPx()
            val accent = accentColorState?.value ?: accentColor
            val glowColor = lerp(activeTextColor, accent.takeIf { it.alpha > 0f } ?: activeTextColor, 0.45f)
            val revealPaint = if (needsRevealGeometry) RevealPaint(activeTextColor, glowColor, broadRadius,
                glyphGlows?.takeIf { layout != null && it.matches(layout) }) else null
            onDrawWithContent {
                // Read focus only while drawing, so the outgoing line's halo fades without relaying out text.
                val focus = glowFocus.value
                if (layout == null) {
                    drawContent()
                    return@onDrawWithContent
                }
                // Overlay/glow painting shares the paragraph's mutable native paint.
                // Always reset its base color, including after seeking backward.
                if ((!isActive && focus <= 0f) || revealPaint == null) {
                    drawText(layout, color = baseTextColor)
                    return@onDrawWithContent
                }
                val position = latestPosition()
                if (position < line.timestampMs) {
                    drawText(layout, color = baseTextColor)
                    return@onDrawWithContent
                }
                completed.reset()
                if (units.isEmpty()) {
                    // Line-only sources cannot locate individual vocals. Preserve a smooth visual
                    // sweep as an approximation; do not manufacture word/syllable timestamps.
                    val end = line.endTimeMs.takeIf { line.isReliableDuration && it > line.timestampMs }
                        ?: nextLine?.timestampMs?.takeIf { it > line.timestampMs }
                        ?: line.endTimeMs.takeIf { it > line.timestampMs } ?: (line.timestampMs + 3_000)
                    val progress = ((position - line.timestampMs).toFloat() / (end - line.timestampMs).coerceAtLeast(1)).coerceIn(0f, 1f)
                    // A line-only document moves as one unit; no invented word timings.
                    translate(top = -liftHeight * vocalLift(position, line.timestampMs, end)) {
                        drawText(layout, color = baseTextColor)
                        drawReveal(layout, fallbackRows, progress, activeTextColor, feather, completed, revealPaint,
                            glow = vocalGlow(position, line.timestampMs, end) * focus)
                        clipPath(completed) { drawText(layout, color = activeTextColor) }
                    }
                } else {
                    // Move whole shaped words, retaining authentic syllable reveal
                    // inside them. Independent character fragments break joined scripts
                    // and make fast syllables look detached from their baseline.
                    moving.reset()
                    for (run in runs) {
                        if (run.canLift && vocalLift(position, run.start, run.end) > 0.001f) {
                            for (region in run.regions) moving.addRect(region.bounds)
                        }
                    }
                    clipPath(moving, clipOp = ClipOp.Difference) { drawText(layout, color = baseTextColor) }
                    for (run in runs) {
                        if (position < run.start) continue
                        val lift = if (run.canLift) vocalLift(position, run.start, run.end) else 0f
                        if (lift > 0.001f) {
                            liftedCompleted.reset()
                            translate(top = -liftHeight * lift) {
                                for (region in run.regions) {
                                    val bounds = region.bounds
                                    clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom) {
                                        drawText(layout, color = baseTextColor)
                                    }
                                }
                                for (unit in run.reveals) {
                                    val progress = ((position - unit.start).toFloat() / (unit.end - unit.start).coerceAtLeast(1)).coerceIn(0f, 1f)
                                    drawReveal(layout, unit.regions, progress, activeTextColor, feather, liftedCompleted, revealPaint,
                                        vocalGlow(position, unit.start, unit.end) * focus)
                                }
                                clipPath(liftedCompleted) { drawText(layout, color = activeTextColor) }
                            }
                        } else {
                            for (unit in run.reveals) {
                                val progress = ((position - unit.start).toFloat() / (unit.end - unit.start).coerceAtLeast(1)).coerceIn(0f, 1f)
                                drawReveal(layout, unit.regions, progress, activeTextColor, feather, completed, revealPaint,
                                    vocalGlow(position, unit.start, unit.end) * focus)
                            }
                        }
                    }
                    // Completed stationary runs stay one draw, even on long lines.
                    clipPath(completed) { drawText(layout, color = activeTextColor) }
                }
            }
        }
    )
}

private data class RevealRegion(val bounds: Rect, val rtl: Boolean)
private data class RevealUnit(val start: Long, val end: Long, val regions: List<RevealRegion>)
private data class WordRun(
    val start: Long, val end: Long, val regions: List<RevealRegion>,
    val reveals: List<RevealUnit>, val canLift: Boolean
)

/** Bounded rise and overlapping settle: short vocals never force a two-frame bounce. */
private fun vocalLift(position: Long, start: Long, end: Long): Float {
    if (position <= start || position >= end + 360L) return 0f
    val riseMs = (end - start).coerceIn(180L, 360L).toFloat()
    val rise = ((position - start) / riseMs).coerceIn(0f, 1f)
    // Zero velocity and acceleration at the boundaries avoid a hard start/stop.
    fun ease(amount: Float): Float = amount * amount * amount * (amount * (amount * 6f - 15f) + 10f)
    val settle = (1f - (position - end).coerceAtLeast(0L) / 360f).coerceIn(0f, 1f)
    return ease(rise) * ease(settle)
}

/** Animate illumination only: the reveal edge still follows the provider's exact vocal clock. */
private fun vocalGlow(position: Long, start: Long, end: Long): Float {
    if (position < start) return 0f
    fun smooth(value: Float): Float {
        val amount = value.coerceIn(0f, 1f)
        return amount * amount * (3f - 2f * amount)
    }
    if (position >= end) return 0.82f * (1f - smooth((position - end) / 260f))
    val duration = (end - start).coerceAtLeast(1L)
    val progress = (position - start).toFloat() / duration
    val attack = smooth((position - start) / minOf(80f, duration * 0.25f).coerceAtLeast(1f))
    return attack * (0.82f + 0.18f * sin(PI * progress).toFloat())
}

/** Native feather shaders and isolated glyph masks are reused across display frames. */
private class RevealPaint(
    color: Color, glowColor: Color, val broadRadius: Float, val glyphs: PreparedGlyphGlows?
) {
    private val forward = android.graphics.LinearGradient(-1f, 0f, 1f, 0f,
        intArrayOf(color.toArgb(), android.graphics.Color.TRANSPARENT), null, android.graphics.Shader.TileMode.CLAMP)
    private val reverse = android.graphics.LinearGradient(-1f, 0f, 1f, 0f,
        intArrayOf(android.graphics.Color.TRANSPARENT, color.toArgb()), null, android.graphics.Shader.TileMode.CLAMP)
    private val forwardBrush = ShaderBrush(forward)
    private val reverseBrush = ShaderBrush(reverse)
    private val matrix = android.graphics.Matrix()
    val haloTint = ColorFilter.tint(glowColor)
    val coreTint = ColorFilter.tint(color)
    val layerPaint = Paint()

    fun feather(edge: Float, width: Float, rtl: Boolean): Brush {
        matrix.setScale(width, 1f)
        matrix.postTranslate(edge, 0f)
        (if (rtl) reverse else forward).setLocalMatrix(matrix)
        return if (rtl) reverseBrush else forwardBrush
    }
}

private data class GlyphHalo(val image: ImageBitmap, val origin: Offset)
private data class GlyphGlow(val broad: GlyphHalo, val core: GlyphHalo)
private data class PreparedGlyphGlows(val layout: TextLayoutResult, val masks: Map<Rect, GlyphGlow>) {
    fun matches(other: TextLayoutResult): Boolean {
        if (layout === other) return true
        val original = layout.layoutInput
        val candidate = other.layoutInput
        return layout.size == other.size && original.text == candidate.text &&
            original.style.hasSameLayoutAffectingAttributes(candidate.style) &&
            original.constraints == candidate.constraints && original.density == candidate.density &&
            original.layoutDirection == candidate.layoutDirection &&
            original.fontFamilyResolver === candidate.fontFamilyResolver
    }
}

/**
 * Crop the shaped glyph alpha BEFORE blurring. Shadowing the whole paragraph and
 * then clipping to a word rectangle pulls neighboring letters' shadows into that
 * rectangle, which creates a flat luminous band instead of letter-shaped light.
 * Android alpha masks work on every supported API, without a per-frame bitmap or
 * RenderEffect allocation. CPU mask extraction runs on Default; only the one
 * paragraph paint stays on Main because it shares Android's mutable text paint.
 */
private suspend fun prepareGlyphGlows(
    layout: TextLayoutResult, regions: List<RevealRegion>, broad: Float, core: Float
): PreparedGlyphGlows {
    val source = withContext(AppDispatchers.CpuBounded) {
        android.graphics.Bitmap.createBitmap(
            layout.size.width.coerceAtLeast(1), layout.size.height.coerceAtLeast(1),
            android.graphics.Bitmap.Config.ALPHA_8
        )
    }
    try {
        layout.multiParagraph.paint(androidx.compose.ui.graphics.Canvas(source.asImageBitmap()), color = Color.White)
        val masks = withContext(AppDispatchers.CpuBounded) {
            val broadPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                // Keep only light outside the shaped letters. NORMAL also paints the
                // solid glyph body twice, and wide overlapping halos flatten into a band.
                maskFilter = android.graphics.BlurMaskFilter(broad, android.graphics.BlurMaskFilter.Blur.OUTER)
            }
            val corePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                maskFilter = android.graphics.BlurMaskFilter(core, android.graphics.BlurMaskFilter.Blur.OUTER)
            }
            val result = HashMap<Rect, GlyphGlow>()
            for (region in regions) {
                ensureActive()
                val bounds = region.bounds
                if (bounds.width <= 0f || bounds.height <= 0f || bounds in result) continue
                val left = floor(bounds.left).toInt()
                val top = floor(bounds.top).toInt()
                val bitmap = android.graphics.Bitmap.createBitmap(
                    (ceil(bounds.right).toInt() - left).coerceAtLeast(1),
                    (ceil(bounds.bottom).toInt() - top).coerceAtLeast(1),
                    android.graphics.Bitmap.Config.ALPHA_8
                )
                try {
                    val canvas = android.graphics.Canvas(bitmap)
                    canvas.translate(-left.toFloat(), -top.toFloat())
                    canvas.clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom)
                    canvas.drawBitmap(source, 0f, 0f, null)
                    fun halo(paint: android.graphics.Paint): GlyphHalo {
                        val offset = IntArray(2)
                        val alpha = bitmap.extractAlpha(paint, offset)
                        return GlyphHalo(alpha.asImageBitmap(), Offset(left + offset[0].toFloat(), top + offset[1].toFloat()))
                    }
                    result[bounds] = GlyphGlow(halo(broadPaint), halo(corePaint))
                } finally {
                    bitmap.recycle()
                }
            }
            result
        }
        return PreparedGlyphGlows(layout, masks)
    } finally {
        source.recycle()
    }
}

private fun buildWordRuns(layout: TextLayoutResult, words: List<MeasuredWord>): List<WordRun> {
    fun regions(start: Int, end: Int): List<RevealRegion> {
        if (start >= end || end > layout.layoutInput.text.length) return emptyList()
        val result = mutableListOf<RevealRegion>()
        var cursor = start
        while (cursor < end) {
            val row = layout.getLineForOffset(cursor)
            val direction = layout.getBidiRunDirection(cursor)
            val begin = cursor
            cursor++
            while (cursor < end && layout.getLineForOffset(cursor) == row && layout.getBidiRunDirection(cursor) == direction) cursor++
            // Union all glyph boxes: combining marks and ligatures must retain the original shaping.
            var left = Float.POSITIVE_INFINITY
            var right = Float.NEGATIVE_INFINITY
            for (index in begin until cursor) {
                val bounds = layout.getBoundingBox(index)
                left = minOf(left, bounds.left); right = maxOf(right, bounds.right)
            }
            if (right > left) result.add(RevealRegion(Rect(left, layout.getLineTop(row), right, layout.getLineBottom(row)), direction == ResolvedTextDirection.Rtl))
        }
        return result
    }
    return words.map { measured ->
        val word = measured.word
        val syllables = word.syllables.takeIf { parts ->
            parts.isNotEmpty() && parts.all { it.isReliableTiming && it.durationMs > 0 } &&
                parts.joinToString("") { it.text } == word.text
        }
        val reveals = if (syllables == null) listOf(RevealUnit(word.timestampMs, word.endTimeMs, regions(measured.charStart, measured.charEnd)))
        else {
            var cursor = measured.charStart
            syllables.map { part ->
                val end = (cursor + part.text.length).coerceAtMost(measured.charEnd)
                RevealUnit(part.timestampMs, part.endTimeMs, regions(cursor, end)).also { cursor = end }
            }
        }
        val wordRegions = regions(measured.charStart, measured.charEnd)
        WordRun(word.timestampMs, word.endTimeMs, wordRegions, reveals,
            canLift = wordRegions.isNotEmpty() && wordRegions.all { it.bounds.top == wordRegions.first().bounds.top })
    }
}

private fun DrawScope.drawReveal(
    layout: TextLayoutResult, regions: List<RevealRegion>, progress: Float, color: Color,
    feather: Float, completed: Path, paint: RevealPaint, glow: Float
) {
    if (progress <= 0f) return
    var remaining = regions.sumOf { it.bounds.width.toDouble() }.toFloat() * progress
    for (region in regions) {
        if (remaining <= 0f) break
        val bounds = region.bounds
        val amount = minOf(remaining, bounds.width)
        val complete = amount >= bounds.width
        val edge = if (region.rtl) bounds.right - amount else bounds.left + amount
        val softWidth = minOf(feather, amount, (bounds.width - amount).coerceAtLeast(0f))
        val solid = if (region.rtl) Rect(edge + softWidth, bounds.top, bounds.right, bounds.bottom)
            else Rect(bounds.left, bounds.top, edge - softWidth, bounds.bottom)
        if (solid.width > 0f) completed.addRect(solid)
        if (glow > 0f || !complete) {
            val brush = if (complete || softWidth <= 0f) null else paint.feather(edge, softWidth, region.rtl)
            val clipLeft = if (region.rtl && !complete) maxOf(bounds.left, edge - softWidth) else bounds.left
            val clipRight = if (!region.rtl && !complete) minOf(bounds.right, edge + softWidth) else bounds.right
            val glyphs = paint.glyphs?.masks?.get(bounds)
            if (glow > 0f && glyphs != null) {
                // Leave room for a true halo around the glyph outlines rather than
                // cutting it into the word's rectangular top/bottom boundaries.
                val bleed = paint.broadRadius * 3f
                val glowBounds = Rect(
                    if (region.rtl && !complete) clipLeft else bounds.left - bleed,
                    bounds.top - bleed,
                    if (!region.rtl && !complete) clipRight else bounds.right + bleed,
                    bounds.bottom + bleed
                )
                clipRect(glowBounds.left, glowBounds.top, glowBounds.right, glowBounds.bottom) {
                    // Feather only this isolated glow; the crisp text's original
                    // reveal path, edge and timing remain exactly the same.
                    if (brush != null) drawContext.canvas.saveLayer(glowBounds, paint.layerPaint)
                    // A bright core and wider tinted falloff use the same two cached
                    // masks; the LED effect adds no blur or bitmap work per frame.
                    drawImage(glyphs.broad.image, topLeft = glyphs.broad.origin,
                        alpha = glow.coerceIn(0f, 1f) * 0.50f, colorFilter = paint.haloTint)
                    drawImage(glyphs.core.image, topLeft = glyphs.core.origin,
                        alpha = glow.coerceIn(0f, 1f) * 0.90f, colorFilter = paint.coreTint)
                    if (brush != null) {
                        drawRect(brush, topLeft = glowBounds.topLeft, size = glowBounds.size,
                            blendMode = BlendMode.DstIn)
                        drawContext.canvas.restore()
                    }
                }
            }
            clipRect(clipLeft, bounds.top, clipRight, bounds.bottom) {
                if (brush == null) drawText(layout, color = color)
                else drawText(layout, brush = brush)
            }
        }
        remaining -= bounds.width
    }
}

/** Upper-bound lookup preserves the last duplicate timestamp and backward seeking. */
internal class LyricLineTimeline private constructor(private val times: LongArray, private val sorted: Boolean) {
    fun activeLine(positionMs: Long): Int {
        if (!sorted) return times.indexOfLast { it <= positionMs }
        var low = 0
        var high = times.size
        while (low < high) {
            val middle = low + (high - low) / 2
            if (times[middle] <= positionMs) low = middle + 1 else high = middle
        }
        return low - 1
    }
    companion object {
        fun from(lines: List<com.example.data.model.LyricLine>): LyricLineTimeline {
            val times = LongArray(lines.size) { lines[it].timestampMs }
            return LyricLineTimeline(times, (1 until times.size).all { times[it - 1] <= times[it] })
        }
    }
}
