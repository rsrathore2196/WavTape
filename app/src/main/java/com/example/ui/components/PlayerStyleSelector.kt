package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.data.local.PlayerScreenStyle
import com.example.data.model.MusicTrack
import com.example.playback.PlayerUiState
import com.example.ui.util.localizedCatalogText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private val SelectorSpring = spring<Float>(dampingRatio = 0.88f, stiffness = 210f)
private val SelectorSnapSpring = spring<Float>(dampingRatio = 0.84f, stiffness = 300f)
private val SelectorCardCorner = 28.dp
private val SelectorCardGap = 18.dp
private const val SELECTOR_CARD_SCALE = 0.64f
private const val SELECTOR_CARD_CENTER_Y = 0.50f
private const val SELECTOR_VELOCITY_THRESHOLD_PX = 420f

@Stable
internal class PlayerStyleSelectorState(
    initialStyle: PlayerScreenStyle,
    private val scope: CoroutineScope
) {
    val entries: List<PlayerScreenStyle> = PlayerScreenStyle.entries
    var isOpen by mutableStateOf(false)
        private set
    var activeIndex by mutableIntStateOf(initialStyle.ordinal.coerceIn(0, entries.lastIndex))
        private set
    var isTransitioning by mutableStateOf(false)
        private set

    private var transitionJob: Job? = null
    private var pageJob: Job? = null
    private var transitionId: Long = 0L
    private var pageToken: Long = 0L

    val progress = Animatable(0f)
    val page = Animatable(initialStyle.ordinal.coerceIn(0, entries.lastIndex).toFloat())

    val isVisible: Boolean by derivedStateOf {
        isOpen || isTransitioning || progress.value > 0.001f
    }

    val isIdle: Boolean by derivedStateOf {
        !isOpen && !isTransitioning && !progress.isRunning && !page.isRunning && progress.value <= 0.001f
    }

    val focusedIndex: Int by derivedStateOf {
        page.value.roundToInt().coerceIn(0, entries.lastIndex)
    }

    fun syncExternalStyle(style: PlayerScreenStyle) {
        if (!isIdle || transitionJob?.isActive == true || pageJob?.isActive == true) return
        val idx = style.ordinal.coerceIn(0, entries.lastIndex)
        if (activeIndex == idx && abs(page.value - idx.toFloat()) <= 0.001f) return
        activeIndex = idx
        val myTransition = transitionId
        val myPageToken = beginPageJob()
        pageJob = scope.launch {
            try {
                if (myTransition == transitionId && myPageToken == pageToken && !isOpen && !isTransitioning && !progress.isRunning) {
                    page.snapTo(idx.toFloat())
                }
            } finally {
                if (pageToken == myPageToken) pageJob = null
            }
        }
    }

    fun open(current: PlayerScreenStyle) {
        if (isOpen) return
        val idx = current.ordinal.coerceIn(0, entries.lastIndex)
        val wasClosing = isTransitioning || progress.value > 0.001f
        transitionJob?.cancel()
        val token = ++transitionId
        val myPageToken = beginPageJob()
        activeIndex = idx
        isOpen = true
        isTransitioning = true
        // Launch page alignment as a sibling on scope so user swipes/focus calls can cancel
        // pageJob without ever cancelling the main opening progress transition.
        pageJob = scope.launch {
            try {
                if (pageToken == myPageToken && token == transitionId) {
                    if (wasClosing) {
                        page.animateTo(idx.toFloat(), SelectorSnapSpring)
                    } else {
                        page.snapTo(idx.toFloat())
                    }
                }
            } finally {
                if (pageToken == myPageToken) pageJob = null
            }
        }
        transitionJob = scope.launch {
            try {
                progress.animateTo(1f, SelectorSpring)
            } finally {
                if (token == transitionId) {
                    isTransitioning = false
                    transitionJob = null
                }
            }
        }
    }

    suspend fun snapPage(value: Float) {
        if (!isOpen) return
        val clamped = value.coerceIn(-0.18f, entries.lastIndex + 0.18f)
        val myPageToken = beginPageJob()
        if (pageToken == myPageToken && isOpen) {
            page.snapTo(clamped)
        }
    }

    fun focus(index: Int) {
        if (!isOpen) return
        val target = index.coerceIn(0, entries.lastIndex)
        val myPageToken = beginPageJob()
        pageJob = scope.launch {
            try {
                page.animateTo(target.toFloat(), SelectorSnapSpring)
            } finally {
                if (pageToken == myPageToken) pageJob = null
            }
        }
    }

    fun cancel() {
        if (!isOpen) return
        val target = activeIndex.coerceIn(0, entries.lastIndex)
        closeTo(target)
    }

    fun commit(
        style: PlayerScreenStyle,
        onCommit: (PlayerScreenStyle) -> Unit
    ) {
        if (!isOpen) return
        val target = style.ordinal.coerceIn(0, entries.lastIndex)
        activeIndex = target
        closeTo(target)
        onCommit(style)
    }

    private fun closeTo(target: Int) {
        transitionJob?.cancel()
        val token = ++transitionId
        val myPageToken = beginPageJob()
        isOpen = false
        isTransitioning = true
        // Keep page animation as a sibling job so an external page interruption cannot cancel
        // the closing progress animation.
        val pageAnimation = scope.launch {
            try {
                page.animateTo(target.toFloat(), SelectorSnapSpring)
            } finally {
                if (pageToken == myPageToken) pageJob = null
            }
        }
        pageJob = pageAnimation
        transitionJob = scope.launch {
            try {
                progress.animateTo(0f, SelectorSpring)
                // Sibling join() returns normally even if pageAnimation was cancelled externally.
                pageAnimation.join()
                if (token == transitionId && pageToken == myPageToken && abs(page.value - target.toFloat()) > 0.001f) {
                    page.snapTo(target.toFloat())
                }
            } finally {
                if (token == transitionId) {
                    if (scope.coroutineContext[Job]?.isActive == true && progress.value > 0f) {
                        withContext(NonCancellable) {
                            if (token == transitionId && progress.value > 0f) {
                                progress.snapTo(0f)
                            }
                        }
                    }
                    isTransitioning = false
                    transitionJob = null
                }
            }
        }
    }

    private fun beginPageJob(): Long {
        val nextToken = ++pageToken
        pageJob?.cancel()
        pageJob = null
        return nextToken
    }
}

@Composable
internal fun rememberPlayerStyleSelectorState(
    initialStyle: PlayerScreenStyle
): PlayerStyleSelectorState {
    val scope = rememberCoroutineScope()
    return remember(scope) { PlayerStyleSelectorState(initialStyle, scope) }
}

/**
 * Conflated drag-update worker for [PlayerStyleSelectorHost].
 *
 * Runs each page snap in an isolated child coroutine so an expected `Animatable`
 * cancellation (from `focus()`, `commit()`, `cancel()`, or another mutation) cancels
 * only that snap and never terminates the channel consumer for the active selector session.
 * Genuine parent cancellation still propagates out of [coroutineScope] and cancels all work.
 */
internal class SelectorDragConsumer(
    private val state: PlayerStyleSelectorState,
    private val onSnapPage: suspend (Float) -> Unit = { page -> state.snapPage(page) }
) {
    val updates = Channel<Float>(capacity = Channel.CONFLATED)
    private var active = false
    private var generation = 0L
    private var activeSnap: Job? = null

    fun beginDrag() {
        generation += 1
        active = true
    }

    fun send(page: Float) {
        if (active) updates.trySend(page)
    }

    fun endDrag() {
        generation += 1
        active = false
        updates.tryReceive()
        activeSnap?.cancel()
        activeSnap = null
    }

    suspend fun run() = coroutineScope {
        try {
            for (targetPage in updates) {
                if (!active || !state.isOpen) continue
                val expectedGeneration = generation
                activeSnap?.cancel()
                val snapJob = launch {
                    if (active && generation == expectedGeneration && state.isOpen) {
                        onSnapPage(targetPage)
                    }
                }
                activeSnap = snapJob
                // join() completes normally when snapJob is cancelled by an Animatable mutation;
                // cancellation of the owning pointerInput coroutine cancels run() directly.
                snapJob.join()
                if (activeSnap === snapJob) {
                    activeSnap = null
                }
            }
        } finally {
            active = false
            activeSnap?.cancel()
            activeSnap = null
        }
    }

    fun close() {
        endDrag()
        updates.close()
    }
}

/**
 * Coordinates interactive seek surfaces (tonearm, vinyl platter, circular seek ring)
 * with the outer hold-to-change style gesture without consuming unmoved pointers,
 * so vertical swipe-down-to-minimize continues to pass through cleanly.
 */
@Stable
internal class PlayerHoldGuard {
    private var activeClaims = 0
    val isBlocked: Boolean
        get() = activeClaims > 0

    fun acquire() {
        activeClaims += 1
    }

    fun release() {
        if (activeClaims > 0) activeClaims -= 1
    }
}

internal val LocalPlayerHoldGuard = staticCompositionLocalOf<PlayerHoldGuard?> { null }

/**
 * Pure gesture detector for hold-to-change player style.
 *
 * Interactive children (buttons, seek bars, tonearm, circular seek ring, lyrics list)
 * receive the Main pointer pass before this outer modifier; if any child consumes the
 * event, acquires [LocalPlayerHoldGuard], moves past touch slop, or introduces a second
 * pointer, the hold cancels quietly.
 */
@Composable
internal fun Modifier.playerStyleHoldGesture(
    enabled: () -> Boolean,
    onTrigger: () -> Unit
): Modifier {
    val canTrigger by rememberUpdatedState(enabled)
    val trigger by rememberUpdatedState(onTrigger)
    val holdGuard by rememberUpdatedState(LocalPlayerHoldGuard.current)
    return pointerInput("player_style_hold_gesture") {
        val slop = viewConfiguration.touchSlop
        val holdMs = viewConfiguration.longPressTimeoutMillis
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!canTrigger() || down.isConsumed || holdGuard?.isBlocked == true) return@awaitEachGesture
            var cancelled = false
            val triggered = withTimeoutOrNull(holdMs) {
                while (true) {
                    val event = awaitPointerEvent()
                    if (!canTrigger() || holdGuard?.isBlocked == true) {
                        cancelled = true
                        break
                    }
                    if (event.changes.size != 1) {
                        cancelled = true
                        break
                    }
                    val change = event.changes.first()
                    if (change.id != down.id || !change.pressed || change.isConsumed) {
                        cancelled = true
                        break
                    }
                    val delta = change.position - down.position
                    if (hypot(delta.x, delta.y) > slop) {
                        cancelled = true
                        break
                    }
                }
                false
            } == null && !cancelled

            if (triggered && canTrigger() && holdGuard?.isBlocked != true) {
                trigger()
                // Drain until pointer lifts so lifting doesn't immediately tap a selector card.
                while (true) {
                    val event = awaitPointerEvent()
                    event.changes.forEach { it.consume() }
                    if (event.changes.none { it.pressed }) break
                }
            }
        }
    }
}

/**
 * Hosts the live player view and smoothly zooms it out into a horizontally swipeable
 * style selector showing live previews of all three player layouts.
 */
@Composable
internal fun PlayerStyleSelectorHost(
    state: PlayerStyleSelectorState,
    activeStyle: PlayerScreenStyle,
    track: MusicTrack,
    uiState: PlayerUiState,
    artworkRequest: ImageRequest,
    displayedQuality: String,
    artistLabel: String,
    topColor: State<Color>,
    bottomColor: State<Color>,
    accentColor: State<Color>,
    currentPositionProvider: () -> Long,
    trackDurationProvider: () -> Long,
    onSelectStyle: (PlayerScreenStyle) -> Unit,
    modifier: Modifier = Modifier,
    liveContent: @Composable () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val latestOnSelect by rememberUpdatedState(onSelectStyle)
    val selectorVisible by remember(state) { derivedStateOf { state.isVisible } }
    val progress by remember(state) { derivedStateOf { state.progress.value } }

    BackHandler(enabled = state.isOpen) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        state.cancel()
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val w = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val h = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val isWide = maxWidth >= 560.dp || maxWidth > maxHeight
        val targetScale = if (isWide) 0.56f else SELECTOR_CARD_SCALE
        val gapPx = with(density) { SelectorCardGap.toPx() }
        val cardW = w * targetScale
        val stepPx = cardW + gapPx
        val cornerPx = with(density) { SelectorCardCorner.toPx() }

        // Ambient scrim revealed when the live player zooms out.
        if (selectorVisible) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = progress.coerceIn(0f, 1f) }
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color(0xFF0A0A0D),
                                androidx.compose.ui.graphics.lerp(Color(0xFF0E0E12), topColor.value, 0.25f),
                                Color(0xFF08080A)
                            )
                        )
                    )
            )
        }

        // Preview cards for the two non-active styles (rendered only while selector is visible).
        if (selectorVisible) {
            state.entries.forEachIndexed { index, style ->
                if (style == activeStyle) return@forEachIndexed
                val isFocused = state.focusedIndex == index
                val cardBorderColor = if (isFocused) accentColor.value.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.16f)
                val borderWidth = if (isFocused) 2.2.dp else 1.dp

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val e = progress.coerceIn(0f, 1f)
                            val s = 1f + (targetScale - 1f) * e
                            val offsetPages = index - state.page.value
                            scaleX = s
                            scaleY = s
                            translationX = offsetPages * stepPx * e
                            translationY = (SELECTOR_CARD_CENTER_Y * h - h / 2f) * e
                            alpha = e.coerceIn(0f, 1f)
                            val c = (cornerPx * e) / s.coerceAtLeast(0.01f)
                            shape = RoundedCornerShape(c)
                            clip = true
                        }
                        .border(borderWidth, cardBorderColor, RoundedCornerShape(SelectorCardCorner))
                        .testTag("player_style_card_${style.storageKey}")
                ) {
                    when (style) {
                        PlayerScreenStyle.DEFAULT -> DefaultPlayerPreviewCard(
                            track = track,
                            uiState = uiState,
                            artworkRequest = artworkRequest,
                            displayedQuality = displayedQuality,
                            artistLabel = artistLabel,
                            topColor = topColor,
                            bottomColor = bottomColor,
                            accentColor = accentColor
                        )
                        PlayerScreenStyle.TURNTABLE -> TurntablePlayerLayout(
                            track = track,
                            uiState = uiState,
                            artworkRequest = artworkRequest,
                            displayedQuality = displayedQuality,
                            artistLabel = artistLabel,
                            topColor = topColor,
                            bottomColor = bottomColor,
                            lyrics = null,
                            lyricsOffsetMs = 0,
                            currentPositionProvider = currentPositionProvider,
                            trackDurationProvider = trackDurationProvider,
                            onPlayPause = {},
                            onSeekTo = {},
                            onSkipNext = {},
                            onSkipPrevious = {},
                            onToggleFavorite = {},
                            onOpenMenu = {},
                            menuContent = {},
                            isScreenVisible = true,
                            preview = true
                        )
                        PlayerScreenStyle.POSTER -> PosterPlayerLayout(
                            track = track,
                            uiState = uiState,
                            artworkRequest = artworkRequest,
                            artistLabel = artistLabel,
                            topColor = topColor,
                            bottomColor = bottomColor,
                            accentColor = accentColor,
                            lyrics = null,
                            lyricsOffsetMs = 0,
                            playbackPositionFlow = null,
                            currentPositionProvider = currentPositionProvider,
                            trackDurationProvider = trackDurationProvider,
                            showRomanization = false,
                            showTranslation = false,
                            onRetryLyrics = {},
                            onPlayPause = {},
                            onSeekTo = {},
                            onSkipNext = {},
                            onSkipPrevious = {},
                            onToggleFavorite = {},
                            onOpenMenu = {},
                            menuContent = {},
                            isScreenVisible = true,
                            preview = true,
                            displayedQuality = displayedQuality
                        )
                    }
                }
            }
        }

        // The live active player — shrinks cleanly into its slot when the selector opens.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val e = progress.coerceIn(0f, 1f)
                    if (e > 0.0005f) {
                        val s = 1f + (targetScale - 1f) * e
                        val offsetPages = activeStyle.ordinal - state.page.value
                        scaleX = s
                        scaleY = s
                        translationX = offsetPages * stepPx * e
                        translationY = (SELECTOR_CARD_CENTER_Y * h - h / 2f) * e
                        val c = (cornerPx * e) / s.coerceAtLeast(0.01f)
                        shape = RoundedCornerShape(c)
                        clip = true
                    } else {
                        scaleX = 1f
                        scaleY = 1f
                        translationX = 0f
                        translationY = 0f
                        clip = false
                    }
                }
                .then(
                    if (selectorVisible && progress > 0.0005f) {
                        val isFocused = state.focusedIndex == activeStyle.ordinal
                        Modifier.border(
                            if (isFocused) 2.2.dp else 1.dp,
                            if (isFocused) accentColor.value.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.16f),
                            RoundedCornerShape(SelectorCardCorner)
                        )
                    } else Modifier
                )
        ) {
            liveContent()
        }

        // Interactive overlay: coordinates horizontal swipes and taps in a single gesture stream.
        if (selectorVisible && state.isOpen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("player_style_selector_overlay")
                    .pointerInput(state, w, h, stepPx, targetScale) {
                        val slop = viewConfiguration.touchSlop
                        coroutineScope {
                            val dragConsumer = SelectorDragConsumer(state)
                            val dragJob = launch { dragConsumer.run() }
                            try {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = true)
                                    if (!state.isOpen) return@awaitEachGesture
                                    val startPos = down.position
                                    val dragStartPage = state.page.value.roundToInt().coerceIn(0, state.entries.lastIndex)
                                    var currentDragPage = state.page.value.coerceIn(0f, state.entries.lastIndex.toFloat())
                                    val minPage = (dragStartPage - 1).coerceAtLeast(0) - 0.18f
                                    val maxPage = (dragStartPage + 1).coerceAtMost(state.entries.lastIndex) + 0.18f
                                    var isDraggingHorizontal = false
                                    var movedPastSlop = false
                                    var cancelled = false
                                    val velocityTracker = VelocityTracker()
                                    velocityTracker.addPosition(down.uptimeMillis, down.position)

                                    try {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            if (!state.isOpen || event.changes.size != 1) {
                                                cancelled = true
                                                break
                                            }
                                            val change = event.changes.firstOrNull { it.id == down.id }
                                            if (change == null) {
                                                cancelled = true
                                                break
                                            }
                                            if (!change.pressed) {
                                                if (change.isConsumed) {
                                                    // Child button (Close / Apply) handled the press.
                                                    cancelled = true
                                                } else if (isDraggingHorizontal) {
                                                    change.consume()
                                                    dragConsumer.endDrag()
                                                    velocityTracker.addPosition(change.uptimeMillis, change.position)
                                                    val vx = velocityTracker.calculateVelocity().x
                                                    val totalDx = change.position.x - startPos.x
                                                    val target = when {
                                                        vx < -SELECTOR_VELOCITY_THRESHOLD_PX -> dragStartPage + 1
                                                        vx > SELECTOR_VELOCITY_THRESHOLD_PX -> dragStartPage - 1
                                                        totalDx < -stepPx * 0.35f -> dragStartPage + 1
                                                        totalDx > stepPx * 0.35f -> dragStartPage - 1
                                                        else -> currentDragPage.roundToInt()
                                                    }.coerceIn(0, state.entries.lastIndex)
                                                    if (target != state.focusedIndex) {
                                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    }
                                                    state.focus(target)
                                                } else if (!movedPastSlop) {
                                                    val totalDist = (change.position - startPos).getDistance()
                                                    if (totalDist <= slop) {
                                                        change.consume()
                                                        handleSelectorTap(
                                                            offset = change.position,
                                                            w = w,
                                                            h = h,
                                                            cardW = cardW,
                                                            targetScale = targetScale,
                                                            state = state,
                                                            haptics = haptics,
                                                            onSelect = latestOnSelect
                                                        )
                                                    }
                                                }
                                                break
                                            }
                                            if (change.isConsumed) {
                                                cancelled = true
                                                break
                                            }

                                            val delta = change.positionChange()
                                            val totalDrag = change.position - startPos
                                            if (!isDraggingHorizontal) {
                                                if (totalDrag.getDistance() > slop) {
                                                    movedPastSlop = true
                                                    if (abs(totalDrag.x) > abs(totalDrag.y)) {
                                                        isDraggingHorizontal = true
                                                        dragConsumer.beginDrag()
                                                        change.consume()
                                                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                                                        val deltaPages = -totalDrag.x / stepPx.coerceAtLeast(1f)
                                                        currentDragPage = (currentDragPage + deltaPages).coerceIn(minPage, maxPage)
                                                        dragConsumer.send(currentDragPage)
                                                    } else {
                                                        // Vertical drag past slop: neither swipe nor tap.
                                                        cancelled = true
                                                        break
                                                    }
                                                }
                                            } else {
                                                change.consume()
                                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                                val deltaPages = -delta.x / stepPx.coerceAtLeast(1f)
                                                currentDragPage = (currentDragPage + deltaPages).coerceIn(minPage, maxPage)
                                                dragConsumer.send(currentDragPage)
                                            }
                                        }
                                    } finally {
                                        dragConsumer.endDrag()
                                    }

                                    if (cancelled && isDraggingHorizontal && state.isOpen) {
                                        state.focus(dragStartPage)
                                    }
                                }
                            } finally {
                                dragConsumer.close()
                                dragJob.cancel()
                            }
                        }
                    }
            ) {
                // Header bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                        .graphicsLayer { alpha = progress.coerceIn(0f, 1f) },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Player Screen UI",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 18.sp
                            )
                        )
                        Text(
                            text = "Swipe to preview • Tap to apply",
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = Color.White.copy(alpha = 0.68f),
                                fontSize = 12.sp
                            )
                        )
                    }
                    Surface(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            state.cancel()
                        },
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.14f),
                        modifier = Modifier
                            .size(38.dp)
                            .testTag("player_style_selector_close")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close style selector",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                // Bottom label pill & page indicators
                val focused = state.entries[state.focusedIndex]
                val isCurrent = focused == activeStyle
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = if (isWide) 12.dp else 28.dp)
                        .graphicsLayer { alpha = progress.coerceIn(0f, 1f) },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        state.entries.forEachIndexed { idx, _ ->
                            val selectedDot = idx == state.focusedIndex
                            Box(
                                modifier = Modifier
                                    .size(width = if (selectedDot) 22.dp else 7.dp, height = 7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (selectedDot) Color.White else Color.White.copy(alpha = 0.34f)
                                    )
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Surface(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            state.commit(focused, latestOnSelect)
                        },
                        shape = RoundedCornerShape(percent = 50),
                        color = Color.White.copy(alpha = 0.14f),
                        modifier = Modifier
                            .border(
                                1.dp,
                                if (isCurrent) accentColor.value.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.22f),
                                RoundedCornerShape(percent = 50)
                            )
                            .testTag("player_style_selector_apply")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isCurrent) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Text(
                                text = focused.label,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    fontSize = 14.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = focused.subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = Color.White.copy(alpha = 0.68f),
                            fontSize = 12.sp
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

private fun handleSelectorTap(
    offset: Offset,
    w: Float,
    h: Float,
    cardW: Float,
    targetScale: Float,
    state: PlayerStyleSelectorState,
    haptics: HapticFeedback,
    onSelect: (PlayerScreenStyle) -> Unit
) {
    val relX = offset.x - w / 2f
    val cardLeft = -cardW / 2f
    val cardRight = cardW / 2f
    val cardTop = h * SELECTOR_CARD_CENTER_Y - (h * targetScale) / 2f
    val cardBottom = h * SELECTOR_CARD_CENTER_Y + (h * targetScale) / 2f
    if (offset.y in cardTop..cardBottom) {
        val hitIndex = when {
            relX in cardLeft..cardRight -> state.focusedIndex
            relX < cardLeft -> (state.focusedIndex - 1).takeIf { it >= 0 }
            relX > cardRight -> (state.focusedIndex + 1).takeIf { it <= state.entries.lastIndex }
            else -> null
        }
        if (hitIndex != null) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            state.commit(state.entries[hitIndex], onSelect)
        } else {
            state.cancel()
        }
    } else {
        state.cancel()
    }
}

/**
 * Lightweight preview card representing the classic WavTape (Default) player inside the
 * hold-to-change style selector without instantiating a second ExpandedPlayerScreen.
 */
@Composable
private fun DefaultPlayerPreviewCard(
    track: MusicTrack,
    uiState: PlayerUiState,
    artworkRequest: ImageRequest,
    displayedQuality: String,
    artistLabel: String,
    topColor: State<Color>,
    bottomColor: State<Color>,
    accentColor: State<Color>
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        androidx.compose.ui.graphics.lerp(topColor.value, Color(0xFF141418), 0.35f),
                        androidx.compose.ui.graphics.lerp(bottomColor.value, Color(0xFF0E0E12), 0.55f)
                    )
                )
            )
            .padding(horizontal = 24.dp, vertical = 32.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .size(width = 40.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.34f))
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                AsyncImage(
                    model = artworkRequest,
                    contentDescription = track.cleanTitle,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth(0.88f)
                        .clip(RoundedCornerShape(22.dp))
                )
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = localizedCatalogText(track.cleanTitle),
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 22.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = artistLabel.ifBlank { track.artist },
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 14.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = if (uiState.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = null,
                        tint = if (uiState.isFavorite) accentColor.value else Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.2f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.38f)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = displayedQuality,
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 11.sp
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(18.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = null, tint = Color.White, modifier = Modifier.size(34.dp))
                    Box(
                        modifier = Modifier
                            .size(62.dp)
                            .clip(CircleShape)
                            .background(Color.White),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (uiState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = Color(0xFF101014),
                            modifier = Modifier.size(34.dp)
                        )
                    }
                    Icon(Icons.Rounded.SkipNext, contentDescription = null, tint = Color.White, modifier = Modifier.size(34.dp))
                }
            }
        }
    }
}
