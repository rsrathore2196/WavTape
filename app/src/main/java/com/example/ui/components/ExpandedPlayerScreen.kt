package com.example.ui.components

import com.example.R

import androidx.compose.ui.res.stringResource

import com.example.ui.util.localizedCatalogText

import com.example.downloads.observeRecord

import com.example.performance.AppDispatchers

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle

import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.net.Uri
import android.widget.Toast
import android.os.Build
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode as AnimationRepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import com.example.ui.util.landscapeSafeHorizontalPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Usb
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ui.theme.CanvasDialogSurface
import com.example.ui.theme.popupOutline
import com.example.ui.util.rememberAdaptivePopupMetrics
import com.example.playback.AudioDeviceManager
import com.example.playback.AudioQuality
import com.example.playback.SoundOutputDevice
import com.example.ui.util.TrackPaletteCache
import com.example.ui.util.ExtractedTrackColors
import com.example.ui.util.playerEffectPaletteKey
import com.example.data.local.PlayerEffect
import com.example.ui.util.ARTWORK_METADATA_PARAMETER
import com.example.ui.util.ArtworkRequestMetadata
import com.example.util.AppHaptics
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.State
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.example.data.model.MusicTrack
import com.example.data.model.queueIdentity
import com.example.playback.PlayerUiState
import com.example.playback.RepeatMode
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.bouncyClickable
import com.example.ui.components.playerLiquidGlassButton as liquidGlassButton
import com.example.ui.components.playerPrimaryLiquidGlassButton as primaryLiquidGlassButton
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.XtremeCyan
import com.example.ui.theme.XtremeGradients
import com.example.ui.theme.XtremeGreen
import com.example.ui.theme.XtremeLightBlue
import com.example.ui.theme.XtremeRose
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val playerSingerSeparator = Regex("[,;]|\\s+(?:feat\\.?|ft\\.?|featuring|&)\\s+", RegexOption.IGNORE_CASE)

/** Compact player subtitle only; retain full recording credits everywhere else. */
internal fun playerSingerLabel(track: MusicTrack): String {
    fun firstTwo(value: String) = playerSingerSeparator.splitToSequence(value)
        .map(String::trim).filter(String::isNotBlank)
        .distinctBy { it.lowercase(java.util.Locale.ROOT) }
        .take(2).joinToString(", ")
    return firstTwo(track.singers).ifBlank { firstTwo(track.artist) }
}

internal data class PlayerCreditsTextColors(
    val primary: Color,
    val muted: Color,
    val heading: Color,
    val pillBackground: Color = Color.White.copy(alpha = 0.12f)
)

private fun playerArtworkBackground(dominant: Color, vibrant: Color, dynamicBackground: Boolean): Color =
    if (dynamicBackground) androidx.compose.ui.graphics.lerp(dominant, vibrant, 0.25f).copy(alpha = 1f)
    else Color(0xff101010)

private fun contrastRatio(a: Color, b: Color): Float {
    val la = a.luminance()
    val lb = b.luminance()
    return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
}

private fun blackOrWhiteOn(surface: Color): Color =
    if (contrastRatio(Color.Black, surface) >= contrastRatio(Color.White, surface)) Color.Black else Color.White

private fun blackOrWhiteOn(surfaces: List<Color>, fallback: Color): Color {
    if (surfaces.size <= 1) return blackOrWhiteOn(surfaces.firstOrNull() ?: fallback)
    val blackMin = surfaces.minOf { contrastRatio(Color.Black, it) }
    val whiteMin = surfaces.minOf { contrastRatio(Color.White, it) }
    return when {
        blackMin > whiteMin + 0.05f -> Color.Black
        whiteMin > blackMin + 0.05f -> Color.White
        else -> blackOrWhiteOn(fallback)
    }
}

/** Sample average, darkest, and brightest tones from the rendered ArtworkColorField texture. */
internal fun artworkColorFieldBackdropSamples(field: com.example.ui.util.ArtworkColorField): List<Color> {
    val pixels = field.pixels
    if (pixels.isEmpty()) return emptyList()
    var sumR = 0L
    var sumG = 0L
    var sumB = 0L
    var darkest = Color(pixels[0])
    var brightest = darkest
    var minLum = darkest.luminance()
    var maxLum = minLum
    for (pixel in pixels) {
        sumR += (pixel ushr 16) and 0xFF
        sumG += (pixel ushr 8) and 0xFF
        sumB += pixel and 0xFF
        val c = Color(pixel)
        val lum = c.luminance()
        if (lum < minLum) { minLum = lum; darkest = c }
        if (lum > maxLum) { maxLum = lum; brightest = c }
    }
    val count = pixels.size.toFloat()
    val average = Color(
        (sumR / count / 255f).coerceIn(0f, 1f),
        (sumG / count / 255f).coerceIn(0f, 1f),
        (sumB / count / 255f).coerceIn(0f, 1f)
    )
    return listOf(average, darkest, brightest)
}

/** Preserve white lyrics/heart styling unless a near-white backdrop would hide it. */
internal fun playerLyricsAndHeartColor(dominant: Color, vibrant: Color, dynamicBackground: Boolean): Color {
    val surface = playerArtworkBackground(dominant, vibrant, dynamicBackground)
    val nearlyWhite = minOf(surface.red, surface.green, surface.blue) >= 0.94f
    val whiteContrast = 1.05f / (surface.luminance() + 0.05f)
    return if (nearlyWhite && whiteContrast <= 1.15f) Color.Black else Color.White
}

@Composable
private fun rememberPlayerContentColor(dominant: State<Color>, vibrant: State<Color>, enabled: Boolean): Color {
    // Only a change between black and white recomposes the content; animated
    // palette frames stay in the existing backdrop/draw paths.
    val foreground by remember(dominant, vibrant, enabled) {
        derivedStateOf { playerLyricsAndHeartColor(dominant.value, vibrant.value, enabled) }
    }
    return foreground
}

/** Reuse the backdrop's palette; never recolor the rest of the player or request another image. */
internal fun playerCreditsTextColors(
    dominant: Color,
    vibrant: Color,
    dynamicBackground: Boolean,
    backdropSamples: List<Color> = emptyList()
): PlayerCreditsTextColors {
    val samples = if (!dynamicBackground) {
        listOf(Color(0xff101010))
    } else if (backdropSamples.isNotEmpty()) {
        backdropSamples.map { it.copy(alpha = 1f) }
    } else {
        listOf(playerArtworkBackground(dominant, vibrant, true))
    }
    val background = samples.first()
    val primary = blackOrWhiteOn(samples, background)
    val mutedSeed = if (primary == Color.Black) Color(0xff424242) else Color(0xffc2c2c2)
    val muted = com.example.ui.theme.LiquidGlass.contrastColor(mutedSeed, samples, 4.5f)
    // Adapt the heading pill tint so the pill and its Info icon remain visible on both white and dark backdrops.
    val pillBackground = if (background.luminance() > 0.5f) Color.Black.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.12f)
    val pillSurfaces = samples.map { pillBackground.compositeOver(it) }
    val heading = blackOrWhiteOn(pillSurfaces, pillSurfaces.first())
    return PlayerCreditsTextColors(primary, muted, heading, pillBackground)
}

@Composable
private fun rememberCreditsTextColors(
    dominant: State<Color>,
    vibrant: State<Color>,
    enabled: Boolean,
    backdropSamples: State<List<Color>>? = null
): PlayerCreditsTextColors {
    val colors by remember(dominant, vibrant, enabled, backdropSamples) {
        derivedStateOf {
            playerCreditsTextColors(dominant.value, vibrant.value, enabled, backdropSamples?.value.orEmpty())
        }
    }
    return colors
}

internal val playerControlRipple = ripple()

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ExpandedPlayerScreen(
    uiState: PlayerUiState,
    onMinimize: () -> Unit,
    onPlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    onToggleShuffle: () -> Unit,
    onToggleRepeat: () -> Unit,
    onToggleFavorite: (MusicTrack) -> Unit,
    onOpenQueue: () -> Unit,
    onOpenEqualizer: () -> Unit = {},
    onOpenJam: (() -> Unit)? = null,
    onAddToPlaylist: (MusicTrack) -> Unit,
    onAddToQueue: (MusicTrack) -> Unit = {},
    lyrics: com.example.data.model.TrackLyrics? = null,
    onRetryLyrics: () -> Unit = {},
    availableAudioDevices: List<SoundOutputDevice> = emptyList(),
    onSelectAudioDevice: (Int) -> Unit = {},
    isDark: Boolean = LocalAppColors.current.isDark,
    playbackPositionFlow: StateFlow<Long>? = null,
    currentPositionProvider: () -> Long = { uiState.currentPositionMs },
    trackDurationProvider: () -> Long = { if (uiState.durationMs > 0) uiState.durationMs else (uiState.currentTrack?.durationMs ?: 0L) },
    bufferedPositionProvider: () -> Long = { uiState.bufferedPositionMs },
    onLyricsVisibilityChanged: (Boolean) -> Unit = {},
    isScreenVisible: Boolean = true,
    onOpenArtist: (com.example.data.repository.CatalogArtist) -> Unit = {},
    onOpenAlbum: (com.example.data.repository.CatalogAlbum) -> Unit = {},
    onOpenAlbumByName: (String, String) -> Unit = { _, _ -> },
    onOpenGenre: (String) -> Unit = {},
    queueContent: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
    playlistPickerContent: @Composable () -> Unit = {},
    jamContent: @Composable () -> Unit = {}
) {
    val track = uiState.currentTrack ?: return
    val playerMorph = LocalPlayerExpansionMotion.current
    var morphArtworkReady by remember(track.id, track.coverUrl) { mutableStateOf(false) }
    val morphAnimating by remember(playerMorph) { derivedStateOf { playerMorph?.transitioning == true } }
    val playerMarqueeMode = if (isScreenVisible && playerMorph?.covered != false) androidx.compose.foundation.MarqueeAnimationMode.Immediately
        else androidx.compose.foundation.MarqueeAnimationMode.WhileFocused
    val singerLabel = remember(track.artist, track.singers) { playerSingerLabel(track) }
    // A preference is a ceiling, never evidence of the format actually playing.
    val displayedQuality = uiState.qualityBadge.ifBlank { track.qualityBadge }.ifBlank { "Resolving audio" }
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val themeColors = LocalAppColors.current
    val appColors = remember(themeColors) { com.example.ui.util.playerAppearanceColors(themeColors) }
    // The full player intentionally has one neutral appearance in both app color modes.
    @Suppress("NAME_SHADOWING")
    val isDark = appColors.isDark

    var artworkRetryAttempt by remember(track.id, track.coverUrl) { androidx.compose.runtime.mutableIntStateOf(0) }
    var pendingArtworkRetry by remember(track.id, track.coverUrl) { mutableStateOf(false) }
    LaunchedEffect(track.id, track.coverUrl, pendingArtworkRetry, isScreenVisible) {
        if (pendingArtworkRetry && isScreenVisible && artworkRetryAttempt < 2) {
            delay(450L * (artworkRetryAttempt + 1))
            pendingArtworkRetry = false
            artworkRetryAttempt += 1
        }
    }
    val resolvedArtworkRequest = com.example.ui.util.rememberPlayerArtworkRequest(
        track, isScreenVisible, retryAttempt = artworkRetryAttempt
    )
    val highResCoverUrl = resolvedArtworkRequest.data as? String ?: ""
    val highResImageRequest = resolvedArtworkRequest
    val headerArtworkPixels = with(androidx.compose.ui.platform.LocalDensity.current) { 52.dp.roundToPx() }.coerceAtLeast(192)
    val headerArtworkRequest = remember(resolvedArtworkRequest, headerArtworkPixels) {
        com.example.ui.util.playerHeaderArtworkRequest(resolvedArtworkRequest, headerArtworkPixels)
    }

    var isMenuOpen by remember { mutableStateOf(false) }
    var isSleepTimerOpen by remember { mutableStateOf(false) }
    var isLyricsOffsetOpen by remember { mutableStateOf(false) }
    val lyricsOffsetMs by com.example.data.local.LyricsOffsetManager.activeOffsetMs.collectAsStateWithLifecycle()
    LaunchedEffect(track.id, isScreenVisible) {
        if (!isScreenVisible) return@LaunchedEffect
        // Keep this UI-owned observation on Main when preference loading returns from IO.
        kotlinx.coroutines.withContext(com.example.performance.AppDispatchers.Main) {
            com.example.data.local.LyricsOffsetManager.observeOffsetForTrack(context, track.id).collect { }
        }
    }
    var isFlipped by remember(track.id) { mutableStateOf(false) }
    var showAltCreditsDialog by remember(track.id) { mutableStateOf(false) }
    val identityRevision by com.example.data.repository.CanonicalArtistIdentity.updates.collectAsStateWithLifecycle()
    var resolvedCredits by remember(track.id) {
        mutableStateOf(com.example.data.repository.TrackMetadataResolver.initial(track))
    }
    LaunchedEffect(track.id, track.artist, track.artistCredits, identityRevision, isScreenVisible, isFlipped) {
        val expectedTrackId = track.id
        val freshInitial = com.example.data.repository.TrackMetadataResolver.initial(track)
        if (resolvedCredits.track.id != expectedTrackId || !resolvedCredits.isEnriched) {
            resolvedCredits = freshInitial
        } else if (com.example.data.repository.TrackMetadataResolver.hasMeaningfulArtistChange(
                resolvedCredits.artists,
                freshInitial.artists
            )
        ) {
            resolvedCredits = resolvedCredits.copy(track = track, artists = freshInitial.artists)
        }
        if (!isScreenVisible || resolvedCredits.isEnriched) return@LaunchedEffect
        try {
            val resolved = com.example.data.repository.TrackMetadataResolver.resolve(context, track)
            if (resolved.track.id == expectedTrackId) {
                resolvedCredits = resolved
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
    }
    var showLyrics by remember(track.id) { mutableStateOf(false) }
    val lyricsArtworkDurationMs = if (showLyrics) LYRICS_ENTRANCE_MS else LYRICS_EXIT_MS
    val lyricsContentTransition = rememberPlayerLyricsTransition(showLyrics, isScreenVisible)
    val lyricsVisibility = lyricsContentTransition.animateFloat(
        transitionSpec = { tween(LYRICS_ENTRANCE_MS, easing = LyricsSharedEasing) },
        label = "lyrics_visibility"
    ) { if (it) 1f else 0f }
    val lyricsContentAnimating = lyricsContentTransition.currentState != showLyrics ||
        lyricsContentTransition.isRunning
    val playerExperienceFlow = remember(context) { com.example.data.local.OtherSettingsPreferences.observePlayerExperience(context) }
    val playerExperience by playerExperienceFlow.collectAsStateWithLifecycle(
        initialValue = remember(context) { com.example.data.local.OtherSettingsPreferences.playerExperienceSettings(context) }
    )
    val playerEffect = playerExperience.playerEffect
    val activePlayerStyle = playerExperience.playerStyle
    val styleSelector = rememberPlayerStyleSelectorState(activePlayerStyle)
    var showAltLyricsOverlay by remember(track.id) { mutableStateOf(false) }
    LaunchedEffect(activePlayerStyle, styleSelector.isIdle) {
        styleSelector.syncExternalStyle(activePlayerStyle)
    }
    LaunchedEffect(activePlayerStyle) {
        if (activePlayerStyle != com.example.data.local.PlayerScreenStyle.TURNTABLE) {
            showAltLyricsOverlay = false
        }
        if (activePlayerStyle == com.example.data.local.PlayerScreenStyle.DEFAULT) {
            showAltCreditsDialog = false
        }
    }
    BackHandler(enabled = showAltLyricsOverlay && isScreenVisible) { showAltLyricsOverlay = false }
    BackHandler(enabled = showAltCreditsDialog && isScreenVisible) { showAltCreditsDialog = false }
    val lyricsPresentationVisible = showLyrics ||
        activePlayerStyle == com.example.data.local.PlayerScreenStyle.POSTER ||
        showAltLyricsOverlay
    val lyricsTextController = rememberLyricsTextController(lyrics, lyricsPresentationVisible && isScreenVisible)
    val lyricsTextState by lyricsTextController.state.collectAsStateWithLifecycle()
    LaunchedEffect(lyricsTextController, lyricsTextState.message) {
        lyricsTextState.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            lyricsTextController.clearMessage()
        }
    }

    val integrationsFlow = remember(context) { com.example.data.local.OtherSettingsPreferences.observePlaybackIntegrations(context) }
    val integrations by integrationsFlow.collectAsStateWithLifecycle(
        initialValue = remember(context) { com.example.data.local.OtherSettingsPreferences.playbackIntegrations(context) })
    KeepLyricsScreenAwake(lyricsPresentationVisible && isScreenVisible, integrations.keepLyricsAwake)
    var maximizeLyrics by remember(track.id) { mutableStateOf(false) }
    val lyricsExpanded = showLyrics && maximizeLyrics
    val lyricsExpansion = animateFloatAsState(
        targetValue = if (lyricsExpanded) 1f else 0f,
        animationSpec = tween(LYRICS_EXPANSION_MS, easing = LyricsExpansionEasing),
        label = "lyrics_expansion"
    )
    val expandedLyricsVisible by remember { derivedStateOf { lyricsExpansion.value > 0f } }
    val lyricsViewportAnimating = rememberLyricsViewportActivity(lyricsExpansion, lyricsExpanded, isScreenVisible)
    val lyricsPresentationAnimating = lyricsViewportAnimating || lyricsContentAnimating || morphAnimating
    val keepArtworkReflection = showLyrics || lyricsContentAnimating || expandedLyricsVisible
    LaunchedEffect(showLyrics) { if (!showLyrics) maximizeLyrics = false }
    BackHandler(enabled = lyricsExpanded && isScreenVisible) { maximizeLyrics = false }
    val lyricsLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val lyricsVisibilityCallback by rememberUpdatedState(onLyricsVisibilityChanged)
    LaunchedEffect(showLyrics, isScreenVisible, lyricsLifecycle) {
        if (showLyrics && isScreenVisible) lyricsLifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            lyricsVisibilityCallback(true)
            try { kotlinx.coroutines.awaitCancellation() } finally { lyricsVisibilityCallback(false) }
        }
    }
    var showSoundOutputDialog by remember { mutableStateOf(false) }
    val outputPill = remember { PlayerPopupAnchor() }
    var outputPopupOrigin by remember { mutableStateOf<Rect?>(null) }
    val openSoundOutput = {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        outputPopupOrigin = outputPill.capture()
        showSoundOutputDialog = true
    }
    var showLyricsTextSizePopup by remember { mutableStateOf(false) }
    var showLyricsProviderPopup by remember { mutableStateOf(false) }
    var lyricsPopupOrigin by remember { mutableStateOf<Rect?>(null) }
    val openLyricsSize: (Rect?) -> Unit = { origin ->
        lyricsPopupOrigin = origin
        showLyricsTextSizePopup = true
    }
    val openLyricsProvider: (Rect?) -> Unit = { origin ->
        lyricsPopupOrigin = origin
        showLyricsProviderPopup = true
    }
    val lyricsPreferences = remember(context) { com.example.data.local.OtherSettingsPreferences.observeLyricsSettings(context) }
    val lyricsSettings by lyricsPreferences.collectAsStateWithLifecycle()
    val displayedLyricsProvider = lyrics?.provider?.takeIf { it.isNotBlank() } ?: lyricsSettings.provider

    val coroutineScope = rememberCoroutineScope()
    var lyricsImportTarget by rememberSaveable(stateSaver = LyricsImportTargetSaver) { mutableStateOf<MusicTrack?>(null) }
    val latestTrack by rememberUpdatedState(track)
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val importTrack = lyricsImportTarget
        lyricsImportTarget = null
        if (uri != null) {
            showLyricsProviderPopup = false
            if (importTrack == null) {
                Toast.makeText(context, "Please select the lyrics file again", Toast.LENGTH_SHORT).show()
                return@rememberLauncherForActivityResult
            }
            coroutineScope.launch(AppDispatchers.Io) {
                try {
                    val content = context.contentResolver.openInputStream(uri)?.use { stream ->
                        com.example.data.local.CustomLyricsManager.readImport(stream)
                    }
                    if (!content.isNullOrBlank()) {
                        val saved = com.example.data.local.CustomLyricsManager.saveCustomLyrics(context, importTrack, content)
                        withContext(kotlinx.coroutines.Dispatchers.Main) {
                            if (saved) {
                                if (latestTrack.id == importTrack.id) onRetryLyrics()
                                Toast.makeText(context, "Custom lyrics imported successfully", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "Failed to save custom lyrics", Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else {
                        withContext(kotlinx.coroutines.Dispatchers.Main) {
                            Toast.makeText(context, "Selected .lrc file is empty", Toast.LENGTH_SHORT).show()
                        }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (e: Exception) {
                    withContext(kotlinx.coroutines.Dispatchers.Main) {
                        Toast.makeText(context, "Error importing file: ${e.localizedMessage ?: "Unknown error"}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    // SAF grants access to the chosen document; no broad storage permission is needed.
    val launchImportFlow = {
        lyricsImportTarget = track
        filePickerLauncher.launch(arrayOf("text/*", "application/octet-stream", "*/*"))
    }

    val fallbackDevices by AudioDeviceManager.availableDevices.collectAsStateWithLifecycle()
    val effectiveDevices = if (availableAudioDevices.isNotEmpty()) availableAudioDevices else fallbackDevices
    val activeOutputDevice = effectiveDevices.find { it.isSelected }

    // Use the displayed cover's resolution pipeline and invalidate palettes from the old extractor.
    val paletteKey = remember(track.id, track.title, track.artist, track.album, highResCoverUrl,
        isDark, appColors.primaryAccent, appColors.cardBackgroundElevated) {
        com.example.ui.util.playerPaletteKey(track, isDark, appColors.primaryAccent,
            appColors.cardBackgroundElevated, highResCoverUrl)
    }
    val selectedArtworkUrl = resolvedArtworkRequest.parameters.value<ArtworkRequestMetadata>(ARTWORK_METADATA_PARAMETER)
        ?.providerUrl ?: track.coverUrl
    val rawCoverPaletteKey = remember(paletteKey, selectedArtworkUrl) {
        com.example.ui.util.playerPaletteKey(track, isDark, appColors.primaryAccent,
            appColors.cardBackgroundElevated, selectedArtworkUrl)
    }
    var loadedCover by remember(paletteKey) { mutableStateOf<SuccessResult?>(null) }
    val renderedPaletteKey = remember(paletteKey, loadedCover) {
        loadedCover?.let { com.example.ui.util.playerPaletteKey(track, isDark, appColors.primaryAccent,
            appColors.cardBackgroundElevated, it.request.data.toString()) }
    }
    val previewPaletteKey = remember(rawCoverPaletteKey, track.coverUrl) { com.example.ui.util.playerPreviewPaletteKey(track) }
    // The retained player can take new cached reflections while its scene is hidden.
    // A cold scene reads the same cache before drawing its first frame.
    val cachedColors by key(paletteKey, rawCoverPaletteKey, renderedPaletteKey, previewPaletteKey, playerEffect) {
        val keys = remember {
            val artworkKeys = listOfNotNull(renderedPaletteKey, paletteKey, rawCoverPaletteKey, previewPaletteKey).distinct()
            if (playerEffect == PlayerEffect.LEGACY) {
                // Existing edge colors can paint the gradient as soon as the effect is selected.
                (artworkKeys.map { playerEffectPaletteKey(it, playerEffect) } + artworkKeys).toTypedArray()
            } else artworkKeys.toTypedArray()
        }
        val initial = remember { TrackPaletteCache.colorsForArtwork(*keys) }
        remember { TrackPaletteCache.observeArtwork(*keys) }.collectAsState(initial)
    }
    val artworkColorField = rememberUpdatedState(cachedColors?.colorField.takeIf { playerEffect == PlayerEffect.DEFAULT })
    // Only the backdrop's draw scope observes geometry; layout changes do not
    // recompose the controls or restart artwork decoding.
    val artworkBlendBounds = remember(track.id) { mutableStateOf<Rect?>(null) }

    val prepareArtworkBackdrop = LocalDynamicGlassEnabled.current
    val scrubberArtworkSwatch by key(rawCoverPaletteKey) {
        val legacyKey = playerEffectPaletteKey(rawCoverPaletteKey, PlayerEffect.LEGACY)
        remember { TrackPaletteCache.observeArtworkAccents(rawCoverPaletteKey, legacyKey) }
            .collectAsState(remember { TrackPaletteCache.accentsForArtwork(rawCoverPaletteKey, legacyKey) })
    }
    LaunchedEffect(loadedCover, rawCoverPaletteKey, isScreenVisible, prepareArtworkBackdrop, morphAnimating, playerEffect) {
        if (!isScreenVisible || morphAnimating) return@LaunchedEffect
        // Reflect the exact URL that rendered, including any same-track fallback.
        val bitmap = (loadedCover?.drawable as? BitmapDrawable)?.bitmap ?: return@LaunchedEffect
        val resolvedKey = renderedPaletteKey ?: return@LaunchedEffect
        try {
            val palette = com.example.ui.util.prepareDecodedPlayerArtworkColors(
                playerEffectPaletteKey(resolvedKey, playerEffect), bitmap, urgent = { isScreenVisible },
                effect = playerEffect, includeBackdrop = prepareArtworkBackdrop
            )
            if (palette != null) TrackPaletteCache.putCoverAccents(rawCoverPaletteKey, palette)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { /* A failed backdrop sample leaves the foreground cover intact. */ }
    }
    val darkPlayer = isDark || appColors.isDark
    val scrubberColors = remember(scrubberArtworkSwatch, darkPlayer) {
        scrubberArtworkSwatch?.let { cover ->
            if (darkPlayer) cover.copy(
                primary = com.example.ui.util.readableArtworkProgressColor(cover.primary),
                secondary = cover.secondary?.let { com.example.ui.util.readableArtworkProgressColor(it) }
            ) else cover
        }
    }
    val scrubberStartColor by animateColorAsState(
        targetValue = scrubberColors?.primary ?: appColors.primaryAccent,
        animationSpec = tween(480, easing = LinearOutSlowInEasing),
        label = "scrubber_artwork_start"
    )
    val scrubberEndColor by animateColorAsState(
        targetValue = scrubberColors?.secondary ?: scrubberColors?.primary ?: appColors.secondaryAccent,
        animationSpec = tween(480, easing = LinearOutSlowInEasing),
        label = "scrubber_artwork_end"
    )

    val animatedDominantColor = animateColorAsState(
        targetValue = cachedColors?.dominantColor ?: appColors.cardBackgroundElevated,
        animationSpec = tween(650, easing = LinearOutSlowInEasing),
        label = "dominant_color"
    )
    val animatedAccentColor = animateColorAsState(
        targetValue = cachedColors?.accentColor ?: appColors.primaryAccent,
        animationSpec = tween(650, easing = LinearOutSlowInEasing),
        label = "accent_color"
    )
    val animatedTopEdgeColor = animateColorAsState(com.example.ui.util.playerBackdropTone(cachedColors?.topEdgeColor ?: appColors.cardBackgroundElevated),
        animationSpec = tween(650, easing = LinearOutSlowInEasing), label = "artwork_top_color")
    val animatedBottomEdgeColor = animateColorAsState(com.example.ui.util.playerBackdropTone(cachedColors?.bottomEdgeColor ?: appColors.cardBackgroundElevated),
        animationSpec = tween(650, easing = LinearOutSlowInEasing), label = "artwork_bottom_color")

    val creditsFieldSamples = remember(artworkColorField.value) {
        artworkColorField.value?.let(::artworkColorFieldBackdropSamples).orEmpty()
    }
    val creditsBackground = remember(animatedTopEdgeColor, animatedBottomEdgeColor) { derivedStateOf {
        androidx.compose.ui.graphics.lerp(animatedTopEdgeColor.value, animatedBottomEdgeColor.value, 0.5f)
    } }
    val creditsBackdropSamples = remember(creditsFieldSamples, animatedTopEdgeColor, animatedBottomEdgeColor, creditsBackground) {
        derivedStateOf {
            if (creditsFieldSamples.isNotEmpty()) creditsFieldSamples
            else listOf(creditsBackground.value, animatedTopEdgeColor.value, animatedBottomEdgeColor.value)
        }
    }

    val isEffectivelyDark by remember(isDark, appColors.isDark, appColors.isAmoled, appColors.dynamicAlbumGlow, animatedDominantColor, appColors.scaffoldBackground) { derivedStateOf {
        val color = if (appColors.dynamicAlbumGlow) animatedDominantColor.value else appColors.scaffoldBackground
        if (isDark || appColors.isDark || appColors.isAmoled) {
            true
        } else if (color != Color.Unspecified) {
            val base = appColors.scaffoldBackground
            val blendedRed = color.red * 0.25f + base.red * 0.75f
            val blendedGreen = color.green * 0.25f + base.green * 0.75f
            val blendedBlue = color.blue * 0.25f + base.blue * 0.75f
            val lum = 0.299f * blendedRed + 0.587f * blendedGreen + 0.114f * blendedBlue
            lum < 0.50f
        } else {
            false
        }
    } }

    val albumArtScale = animateFloatAsState(
        targetValue = if (uiState.isPlaying) 1.0f else 0.88f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 550f),
        label = "album_art_scale"
    )

    val flipRotation by animateFloatAsState(
        targetValue = if (isFlipped) 180f else 0f,
        animationSpec = tween(if (isFlipped) 300 else 260, easing = FastOutSlowInEasing),
        label = "flip_card_rotation"
    )
    // Only switch faces at the midpoint; rotation itself is read by the graphics layer.
    val showArtworkFront by remember { derivedStateOf { flipRotation <= 90f } }

    val lyricsInteractionSource = remember { MutableInteractionSource() }
    val isLyricsPressed by lyricsInteractionSource.collectIsPressedAsState()

    val lyricsButtonScale by animateFloatAsState(
        targetValue = when {
            isLyricsPressed -> 0.92f
            showLyrics -> 1.06f
            else -> 1.0f
        },
        animationSpec = spring(
            dampingRatio = 0.65f,
            stiffness = Spring.StiffnessMedium
        ),
        label = "lyrics_button_scale"
    )

    val outputInteractionSource = remember { MutableInteractionSource() }
    val isOutputPressed by outputInteractionSource.collectIsPressedAsState()
    val outputButtonScale by animateFloatAsState(
        targetValue = if (isOutputPressed) 0.94f else 1.0f,
        animationSpec = spring(
            dampingRatio = 0.65f,
            stiffness = Spring.StiffnessMedium
        ),
        label = "output_button_scale"
    )

    val queueInteractionSource = remember { MutableInteractionSource() }
    val isQueuePressed by queueInteractionSource.collectIsPressedAsState()
    val queueButtonScale by animateFloatAsState(
        targetValue = if (isQueuePressed) 0.90f else 1.0f,
        animationSpec = spring(
            dampingRatio = 0.65f,
            stiffness = Spring.StiffnessMedium
        ),
        label = "queue_button_scale"
    )

    val playerBackdrop = rememberLiquidGlassBackdrop()
    val popupBackdrop = rememberPlayerPopupBackdrop(isScreenVisible && prepareArtworkBackdrop)
    val popupArtwork = rememberPlayerPopupArtwork(cachedColors?.popupSample, isScreenVisible && prepareArtworkBackdrop)
    val popupScene = remember(track.id, loadedCover, cachedColors?.popupSample, showLyrics, lyricsExpanded, playerEffect) { Any() }
    SideEffect { popupBackdrop?.prepare(popupScene, canPrepare = !morphAnimating && !lyricsPresentationAnimating) }
    val popupSource = if (popupBackdrop == null) Modifier
        else Modifier.onGloballyPositioned { popupBackdrop.source = it }
    val controlRipple = remember(appColors.textPrimary) {
        RippleConfiguration(appColors.textPrimary, RippleAlpha(draggedAlpha = .16f,
            focusedAlpha = .12f, hoveredAlpha = .08f, pressedAlpha = .20f))
    }
    CompositionLocalProvider(LocalLiquidGlassBackdrop provides playerBackdrop, LocalAppColors provides appColors,
        LocalPlayerPopupColors provides themeColors, LocalPlayerPopupArtwork provides popupArtwork,
        LocalPlayerPopupBackdrop provides popupBackdrop, LocalRippleConfiguration provides controlRipple) {
    Surface(
        modifier = modifier
            .fillMaxSize()
            .then(popupSource)
            .swipeDownToMinimizePlayer(
                enabled = {
                    isScreenVisible && !styleSelector.isVisible && !showAltLyricsOverlay && !showAltCreditsDialog &&
                        (activePlayerStyle != com.example.data.local.PlayerScreenStyle.DEFAULT ||
                            (!showLyrics && !lyricsContentAnimating && !expandedLyricsVisible))
                },
                onMinimize = onMinimize
            )
            .pointerInput(Unit) {
                // Intercept and consume all touch and gesture events so underlying screens never move
                detectTapGestures { }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { /* consume background clicks to prevent touch pass-through */ }
            ),
        color = if (appColors.isAmoled) Color(0xFF000000) else appColors.scaffoldBackground // 100% OPAQUE base inheriting Canvas Color
    ) {
        val holdGuard = remember { PlayerHoldGuard() }
        val canOpenStyleSelector = isScreenVisible &&
            !morphAnimating &&
            !isMenuOpen &&
            !isSleepTimerOpen &&
            !isLyricsOffsetOpen &&
            !showSoundOutputDialog &&
            !showLyricsTextSizePopup &&
            !showLyricsProviderPopup &&
            !showAltLyricsOverlay &&
            !showAltCreditsDialog &&
            !lyricsExpanded &&
            !styleSelector.isOpen &&
            !styleSelector.isVisible

        val sharedOptionsMenu: @Composable () -> Unit = {
            PlayerOptionsMenu(
                expanded = isMenuOpen,
                onDismissRequest = { isMenuOpen = false },
                track = track,
                onOpenQueue = onOpenQueue,
                onAddToQueue = onAddToQueue,
                onAddToPlaylist = onAddToPlaylist,
                onOpenEqualizer = onOpenEqualizer,
                onOpenJam = onOpenJam,
                onOpenSleepTimer = { isSleepTimerOpen = true },
                onOpenLyricsOffset = { isLyricsOffsetOpen = true },
                isShuffle = uiState.isShuffle,
                repeatMode = uiState.repeatMode,
                onToggleShuffle = onToggleShuffle,
                onToggleRepeat = onToggleRepeat,
                onOpenAudioOutput = openSoundOutput,
                onOpenLyrics = if (activePlayerStyle == com.example.data.local.PlayerScreenStyle.TURNTABLE) {
                    { showAltLyricsOverlay = true }
                } else null,
                onOpenCredits = if (activePlayerStyle != com.example.data.local.PlayerScreenStyle.DEFAULT) {
                    { showAltCreditsDialog = true }
                } else null,
                activeOutputDevice = activeOutputDevice
            )
        }

        CompositionLocalProvider(LocalPlayerHoldGuard provides holdGuard) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .playerStyleHoldGesture(
                    enabled = { canOpenStyleSelector },
                    onTrigger = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        styleSelector.open(activePlayerStyle)
                    }
                ),
            contentAlignment = Alignment.TopCenter
        ) {
            PlayerStyleSelectorHost(
                state = styleSelector,
                activeStyle = activePlayerStyle,
                track = track,
                uiState = uiState,
                artworkRequest = resolvedArtworkRequest,
                displayedQuality = displayedQuality,
                artistLabel = singerLabel,
                topColor = animatedTopEdgeColor,
                bottomColor = animatedBottomEdgeColor,
                accentColor = animatedAccentColor,
                currentPositionProvider = currentPositionProvider,
                trackDurationProvider = trackDurationProvider,
                onSelectStyle = { selected ->
                    com.example.data.local.OtherSettingsPreferences.setPlayerScreenStyle(context, selected)
                }
            ) {
            when (activePlayerStyle) {
                com.example.data.local.PlayerScreenStyle.TURNTABLE -> {
                    TurntablePlayerLayout(
                        track = track,
                        uiState = uiState,
                        artworkRequest = resolvedArtworkRequest,
                        displayedQuality = displayedQuality,
                        artistLabel = singerLabel,
                        topColor = animatedTopEdgeColor,
                        bottomColor = animatedBottomEdgeColor,
                        lyrics = lyricsTextState.lyrics,
                        lyricsOffsetMs = lyricsOffsetMs,
                        currentPositionProvider = currentPositionProvider,
                        trackDurationProvider = trackDurationProvider,
                        onPlayPause = onPlayPause,
                        onSeekTo = onSeekTo,
                        onSkipNext = onSkipNext,
                        onSkipPrevious = onSkipPrevious,
                        onToggleFavorite = onToggleFavorite,
                        onOpenMenu = { isMenuOpen = true },
                        menuContent = sharedOptionsMenu,
                        isScreenVisible = isScreenVisible && !styleSelector.isOpen && !showAltLyricsOverlay,
                        onOpenLyricsPreview = { showAltLyricsOverlay = true }
                    )
                }
                com.example.data.local.PlayerScreenStyle.POSTER -> {
                    PosterPlayerLayout(
                        track = track,
                        uiState = uiState,
                        artworkRequest = resolvedArtworkRequest,
                        artistLabel = singerLabel,
                        topColor = animatedTopEdgeColor,
                        bottomColor = animatedBottomEdgeColor,
                        accentColor = animatedAccentColor,
                        lyrics = lyricsTextState.lyrics,
                        lyricsOffsetMs = lyricsOffsetMs,
                        playbackPositionFlow = playbackPositionFlow,
                        currentPositionProvider = currentPositionProvider,
                        trackDurationProvider = trackDurationProvider,
                        showRomanization = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE,
                        showTranslation = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE,
                        onRetryLyrics = onRetryLyrics,
                        onPlayPause = onPlayPause,
                        onSeekTo = onSeekTo,
                        onSkipNext = onSkipNext,
                        onSkipPrevious = onSkipPrevious,
                        onToggleFavorite = onToggleFavorite,
                        onOpenMenu = { isMenuOpen = true },
                        menuContent = sharedOptionsMenu,
                        isScreenVisible = isScreenVisible && !styleSelector.isOpen,
                        displayedQuality = displayedQuality,
                        lyricsProviderName = displayedLyricsProvider,
                        isRomanizeLoading = lyricsTextState.loading == com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE,
                        isTranslateLoading = lyricsTextState.loading == com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE,
                        onToggleRomanize = { lyricsTextController.toggle(com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE) },
                        onToggleTranslate = { lyricsTextController.toggle(com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE) },
                        onOpenLyricsSize = openLyricsSize,
                        onOpenLyricsProvider = openLyricsProvider
                    )
                }
                com.example.data.local.PlayerScreenStyle.DEFAULT -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            PlayerGlassBackground(
                artworkBounds = artworkBlendBounds,
                colorField = artworkColorField,
                animateArtworkChanges = isScreenVisible || morphAnimating,
                effect = playerEffect,
                legacyPalette = cachedColors.takeIf { playerEffect == PlayerEffect.LEGACY }
            )

            val configuration = LocalConfiguration.current
            val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            val isFullScreenArt = playerExperience.fullScreenAlbumArt
            var lyricsHeaderHeight by remember(isLandscape) { androidx.compose.runtime.mutableIntStateOf(0) }
            val lyricsHeaderInset = with(androidx.compose.ui.platform.LocalDensity.current) {
                if (lyricsHeaderHeight > 0) lyricsHeaderHeight.toDp() + if (isLandscape) 0.dp else 8.dp
                else if (isLandscape) 60.dp else 76.dp
            }

            if (isLandscape) {
                // LANDSCAPE DEDICATED TWO-PANE LAYOUT
                LandscapeLyricsExpansion(
                    expansion = lyricsExpansion,
                    fullScreenArt = isFullScreenArt,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (isFullScreenArt) Modifier
                            else Modifier
                                .statusBarsPadding()
                                .navigationBarsPadding()
                                .landscapeSafeHorizontalPadding(true)
                                .padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 6.dp)
                        )
                ) {
                    // LEFT PANE: Full-screen or square artwork, and lyrics.
                    SharedTransitionLayout(
                        modifier = Modifier.fillMaxHeight().playerMorphExpandedControls().testTag("landscape_artwork_pane")
                    ) {
                        lyricsContentTransition.AnimatedContent(
                            transitionSpec = { lyricsArtworkTransition() },
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { clip = false }
                        ) { isLyricsActive ->
                            if (isLyricsActive) {
                                val lyricsHorizontalInsets = if (isFullScreenArt) {
                                    Modifier
                                        .statusBarsPadding()
                                        .windowInsetsPadding(
                                            WindowInsets.safeDrawing.only(
                                                if (lyricsExpanded) WindowInsetsSides.Horizontal else WindowInsetsSides.Start
                                            )
                                        )
                                        .padding(start = 24.dp, end = if (lyricsExpanded) 24.dp else 16.dp)
                                } else Modifier
                                Column(Modifier.fillMaxSize().then(lyricsHorizontalInsets)) {
                                    Row(Modifier.fillMaxWidth().onSizeChanged { lyricsHeaderHeight = it.height }.padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        AsyncImage(model = headerArtworkRequest, contentDescription = "Cover Art",
                                            onSuccess = { morphArtworkReady = true },
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.size(44.dp)
                                                .sharedElement(rememberSharedContentState("lyrics_artwork_${track.id}"),
                                                    animatedVisibilityScope = this@AnimatedContent,
                                                    boundsTransform = { _, _ -> tween(lyricsArtworkDurationMs, easing = LyricsSharedEasing) })
                                                .playerMorphElement(PlayerMorphSide.EXPANDED, PlayerMorphPart.ARTWORK,
                                                    track.id, 10.dp, active = isLyricsActive == showLyrics, ready = morphArtworkReady)
                                                .clip(RoundedCornerShape(10.dp)))
                                        Column(Modifier.weight(1f)) {
                                            Text(localizedCatalogText(track.cleanTitle), color = appColors.textPrimary, fontWeight = FontWeight.Bold,
                                                fontSize = 18.sp,
                                                maxLines = 1, modifier = Modifier.playerMorphElement(PlayerMorphSide.EXPANDED,
                                                    PlayerMorphPart.TITLE, track.id, active = lyricsExpanded)
                                                    .basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1000,
                                                        animationMode = playerMarqueeMode), softWrap = false)
                                            Text(localizedCatalogText(singerLabel), color = appColors.textSecondary, fontSize = 14.sp,
                                                maxLines = 1, modifier = Modifier.playerMorphElement(PlayerMorphSide.EXPANDED,
                                                    PlayerMorphPart.ARTIST, track.id, active = lyricsExpanded)
                                                    .basicMarquee(animationMode = playerMarqueeMode), softWrap = false)
                                        }
                                        IconButton(
                                            onClick = { onToggleFavorite(track) },
                                            modifier = Modifier.liquidGlassButton(appColors, isActive = uiState.isFavorite)
                                        ) {
                                            Icon(if (uiState.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                                contentDescription = "Favorite",
                                                tint = rememberPlayerContentColor(animatedTopEdgeColor, animatedTopEdgeColor,
                                                    appColors.dynamicAlbumGlow && LocalDynamicGlassEnabled.current))
                                        }
                                    }
                                Spacer(Modifier.weight(1f))
                                }
                            } else {
                                BoxWithConstraints(
                                    modifier = Modifier.fillMaxSize(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    val squareCardSize = minOf(maxHeight * 0.92f, maxWidth)
                                    // Preserve the square card when full-screen artwork is disabled.
                                    PlayerArtworkFlipCard(
                                        reflectionBounds = artworkBlendBounds.takeUnless { keepArtworkReflection },
                                        modifier = Modifier
                                            .then(if (isFullScreenArt) Modifier.fillMaxSize()
                                                else Modifier.size(squareCardSize))
                                            .sharedElement(rememberSharedContentState("lyrics_artwork_${track.id}"),
                                                animatedVisibilityScope = this@AnimatedContent,
                                                boundsTransform = { _, _ -> tween(lyricsArtworkDurationMs, easing = LyricsSharedEasing) })
                                            .playerMorphElement(PlayerMorphSide.EXPANDED, PlayerMorphPart.ARTWORK, track.id,
                                                if (isFullScreenArt) 0.dp else 22.dp, active = isLyricsActive == showLyrics,
                                                presentation = if (!showArtworkFront) 2 else if (isFullScreenArt) 1 else 0,
                                                ready = !showArtworkFront || morphArtworkReady),
                                        flipModifier = Modifier
                                            .graphicsLayer {
                                                rotationY = flipRotation
                                                cameraDistance = 14f * density
                                            }
                                            .animatedArtworkShadow(animatedAccentColor, RoundedCornerShape(22.dp), appColors.dynamicAlbumGlow && !isFullScreenArt, showArtworkFront)
                                            .clip(RoundedCornerShape(if (isFullScreenArt) 0.dp else 22.dp))
                                            .clickable {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                isFlipped = !isFlipped
                                            }
                                            .testTag("flip_album_art_card")
                                    ) {
                                        if (showArtworkFront) {
                                            // One untinted provider cover; never substitute unrelated artwork or video.
                                            PlayerCoverArtwork(
                                                request = highResImageRequest,
                                                onReady = { morphArtworkReady = true; pendingArtworkRetry = false },
                                                onArtworkLoaded = { if (loadedCover?.request?.data != it.request.data) loadedCover = it },
                                                onError = { if (artworkRetryAttempt < 2) pendingArtworkRetry = true },
                                                fullScreen = isFullScreenArt,
                                                fadeRightEdge = isFullScreenArt,
                                                modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(if (isFullScreenArt) 0.dp else 22.dp))
                                            )
                                        } else {
                                            // BACK SIDE: Song credits
                                            val creditsText = rememberCreditsTextColors(creditsBackground, creditsBackground,
                                                appColors.dynamicAlbumGlow && LocalDynamicGlassEnabled.current,
                                                creditsBackdropSamples)
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .graphicsLayer { rotationY = 180f }
                                                    .then(
                                                        if (isFullScreenArt) Modifier
                                                            .statusBarsPadding()
                                                            .navigationBarsPadding()
                                                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start))
                                                            .padding(horizontal = 24.dp, vertical = 14.dp)
                                                        else Modifier.padding(14.dp)
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Column(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .verticalScroll(rememberScrollState()),
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                    verticalArrangement = Arrangement.Center
                                                ) {
                                                    Surface(
                                                        color = creditsText.pillBackground,
                                                        shape = RoundedCornerShape(6.dp)
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            Icon(
                                                                imageVector = Icons.Default.Info,
                                                                contentDescription = null,
                                                                tint = creditsText.heading,
                                                                modifier = Modifier.size(11.dp)
                                                            )
                                                            Spacer(modifier = Modifier.width(4.dp))
                                                            Text(
                                                                text = "TRACK CREDITS & DETAILS",
                                                                fontSize = 8.sp,
                                                                fontWeight = FontWeight.ExtraBold,
                                                                color = creditsText.heading,
                                                                letterSpacing = 0.8.sp
                                                            )
                                                        }
                                                    }
                                                    Spacer(modifier = Modifier.height(4.dp))
                                                    Text(
                                                        text = resolvedCredits.title,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        fontSize = 16.sp,
                                                        color = creditsText.primary,
                                                        textAlign = TextAlign.Center,
                                                        maxLines = 1,
                                                        softWrap = false,
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1000,
                                                                animationMode = playerMarqueeMode)
                                                    )
                                                    Spacer(modifier = Modifier.height(4.dp))
                                                    resolvedCredits.album?.let { album ->
                                                        CreditDetailRow(
                                                            label = "Album",
                                                            value = album.title,
                                                            colors = creditsText,
                                                            valueTag = "credits_album_value",
                                                            onClick = {
                                                                if (album.id.isNotBlank()) onOpenAlbum(album)
                                                                else onOpenAlbumByName(album.title, resolvedCredits.primaryArtistName)
                                                            }
                                                        )
                                                    }
                                                    if (resolvedCredits.artists.isNotEmpty()) {
                                                        CreditClickableArtistsRow(
                                                            label = "Artist",
                                                            artists = resolvedCredits.artists,
                                                            colors = creditsText,
                                                            onOpenArtist = onOpenArtist
                                                        )
                                                    }
                                                    if (resolvedCredits.composers.isNotEmpty()) {
                                                        CreditDetailRow(
                                                            label = "Composer",
                                                            value = resolvedCredits.composers.joinToString(", "),
                                                            colors = creditsText
                                                        )
                                                    }
                                                    resolvedCredits.genre?.let { genre ->
                                                        CreditDetailRow(
                                                            label = "Genre",
                                                            value = genre,
                                                            colors = creditsText,
                                                            valueTag = "credits_genre_value",
                                                            onClick = { onOpenGenre(genre) }
                                                        )
                                                    }
                                                    Spacer(modifier = Modifier.height(4.dp))
                                                    Text(
                                                        text = "🔄 Tap to flip",
                                                        fontSize = 11.sp,
                                                        color = creditsText.muted
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        PlayerSyncedLyrics(
                            lyrics = lyricsTextState.lyrics,
                            currentPositionMs = uiState.currentPositionMs,
                            playbackPositionFlow = playbackPositionFlow,
                            isPlaying = uiState.isPlaying,
                            currentPositionProvider = currentPositionProvider,
                            onSeekTo = onSeekTo,
                            dominantColor = animatedBottomEdgeColor,
                            accentColor = animatedAccentColor,
                            vibrantColor = animatedBottomEdgeColor,
                            onRetry = onRetryLyrics,
                            showRomanization = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE,
                            showTranslation = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE,
                            viewportAnimating = lyricsPresentationAnimating,
                            lyricsOffsetMs = lyricsOffsetMs,
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (isFullScreenArt) Modifier
                                        .statusBarsPadding()
                                        .then(if (expandedLyricsVisible) Modifier else Modifier.navigationBarsPadding())
                                        .windowInsetsPadding(
                                            WindowInsets.safeDrawing.only(
                                                if (lyricsExpanded) WindowInsetsSides.Horizontal else WindowInsetsSides.Start
                                            )
                                        )
                                        .padding(start = 24.dp, end = if (lyricsExpanded) 24.dp else 16.dp)
                                    else Modifier
                                )
                                .padding(top = lyricsHeaderInset),
                            visible = showLyrics, contentAnimating = lyricsContentAnimating, active = isScreenVisible
                        )
                    }

                    // RIGHT PANE: Controls & Track Info
                    Column(
                        modifier = Modifier
                            .fillMaxHeight()
                            .then(
                                if (isFullScreenArt) Modifier
                                    .statusBarsPadding()
                                    .navigationBarsPadding()
                                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.End))
                                    .padding(start = 12.dp, end = 24.dp, top = 6.dp, bottom = 6.dp)
                                else Modifier
                            )
                            .playerMorphExpandedControls()
                            .graphicsLayer {
                                alpha = 1f - lyricsExpansion.value
                                translationY = size.height * lyricsExpansion.value
                            }
                            .then(if (lyricsExpanded) Modifier.clearAndSetSemantics { } else Modifier),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        // Top Bar
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .liquidGlassButton(appColors, shape = CircleShape, elevation = 4.dp)
                                    .bouncyClickable(indication = playerControlRipple) { onMinimize() }
                                    .testTag("player_minimize_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.KeyboardArrowDown,
                                    contentDescription = "Minimize Player",
                                    tint = appColors.textPrimary,
                                    modifier = Modifier.size(26.dp)
                                )
                            }

                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 8.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .bouncyClickable(indication = playerControlRipple) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onOpenQueue()
                                    }
                                    .testTag("player_now_playing_title_header")
                            ) {
                                Text(
                                    text = stringResource(R.string.now_playing),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        letterSpacing = 2.0.sp,
                                        color = if (isEffectivelyDark) Color.White else Color.Black
                                    )
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = localizedCatalogText(track.cleanTitle),
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 17.sp,
                                        color = appColors.textPrimary
                                    ),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Clip,
                                    modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1000,
                                        animationMode = playerMarqueeMode)
                                )
                            }

                            Box {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .liquidGlassButton(appColors, shape = CircleShape, elevation = 4.dp)
                                        .bouncyClickable(indication = playerControlRipple) { isMenuOpen = true }
                                        .testTag("player_options_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.MoreVert,
                                        contentDescription = "Options",
                                        tint = appColors.textPrimary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }

                                PlayerOptionsMenu(
                                    expanded = isMenuOpen,
                                    onDismissRequest = { isMenuOpen = false },
                                    track = track,
                                    onOpenQueue = onOpenQueue,
                                    onAddToQueue = onAddToQueue,
                                    onAddToPlaylist = onAddToPlaylist,
                                    onOpenEqualizer = onOpenEqualizer,
                                    onOpenJam = onOpenJam,
                                    onOpenSleepTimer = { isSleepTimerOpen = true },
                                    onOpenLyricsOffset = { isLyricsOffsetOpen = true }
                                )
                            }
                        }

                        // Track Info & Favorite
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = localizedCatalogText(track.cleanTitle),
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 22.sp,
                                        color = appColors.textPrimary
                                    ),
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Clip,
                                    modifier = Modifier.fillMaxWidth()
                                        .playerMorphElement(PlayerMorphSide.EXPANDED, PlayerMorphPart.TITLE,
                                            track.id, active = !lyricsExpanded)
                                        .basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1000,
                                            animationMode = playerMarqueeMode)
                                        .testTag("player_track_title")
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = localizedCatalogText(singerLabel),
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        color = appColors.textSecondary,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Medium
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.playerMorphElement(PlayerMorphSide.EXPANDED,
                                        PlayerMorphPart.ARTIST, track.id, active = !lyricsExpanded)
                                )
                            }

                            // Favorite Heart Toggle - Liquid Glass Button
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .liquidGlassButton(
                                        colors = appColors,
                                        shape = CircleShape,
                                        elevation = 3.dp,
                                        isActive = uiState.isFavorite,
                                        translucency = 0.84f
                                    )
                                    .bouncyClickable(indication = playerControlRipple) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onToggleFavorite(track)
                                    }
                                    .testTag("player_favorite_toggle"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (uiState.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                    contentDescription = "Favorite",
                                    tint = rememberPlayerContentColor(animatedBottomEdgeColor, animatedBottomEdgeColor,
                                        appColors.dynamicAlbumGlow && LocalDynamicGlassEnabled.current),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        // Keep the normal timeline in place; the expanded footer takes over only in lyrics focus mode.
                        Column {
                            if (showLyrics) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    LyricsTextSizeButton(
                                        onClick = openLyricsSize
                                    )
                                    LyricsTextTransformButton(
                                        romanize = true, active = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE,
                                        loading = lyricsTextState.loading == com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE,
                                        enabled = !lyrics?.lines.isNullOrEmpty(),
                                        onClick = { lyricsTextController.toggle(com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE) }
                                    )
                                    LyricsProviderPill(
                                        providerName = displayedLyricsProvider,
                                        modifier = Modifier.weight(1f),
                                        onClick = openLyricsProvider,
                                        isEffectivelyDark = isEffectivelyDark
                                    )
                                    LyricsTextTransformButton(
                                        romanize = false, active = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE,
                                        loading = lyricsTextState.loading == com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE,
                                        enabled = !lyrics?.lines.isNullOrEmpty(),
                                        onClick = { lyricsTextController.toggle(com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE) }
                                    )
                                    LyricsExpansionButton(
                                        expanded = lyricsExpanded,
                                        onClick = { maximizeLyrics = !maximizeLyrics }
                                    )
                                }
                            }
                            PlayerTimelineSection(
                                track = track,
                                currentPositionProvider = currentPositionProvider,
                                playbackPositionFlow = playbackPositionFlow,
                                trackDurationProvider = trackDurationProvider,
                                qualityChipText = displayedQuality,
                                onSeekTo = onSeekTo,
                                isDark = isDark,
                                isPlaying = uiState.isPlaying && !expandedLyricsVisible,
                                active = !expandedLyricsVisible,
                                dominantColor = animatedDominantColor,
                                artworkColor = scrubberColors?.let { scrubberStartColor },
                                artworkEndColor = scrubberColors?.let { scrubberEndColor }
                            )

                        }

                        // Main Controls (Shuffle, Previous, Play/Pause, Next, Repeat/Replay) in Full Liquid Glass UI
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Shuffle Button
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .liquidGlassButton(
                                        colors = appColors,
                                        shape = CircleShape,
                                        elevation = if (uiState.isShuffle) 8.dp else 4.dp,
                                        isActive = uiState.isShuffle,
                                        translucency = if (uiState.isShuffle) 0.88f else 0.80f
                                    )
                                    .bouncyClickable(indication = playerControlRipple) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onToggleShuffle()
                                    }
                                    .testTag("expanded_player_shuffle"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Shuffle,
                                    contentDescription = "Shuffle",
                                    tint = if (uiState.isShuffle) appColors.primaryAccent else appColors.textMuted,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            // Previous Button
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .liquidGlassButton(
                                        colors = appColors,
                                        shape = CircleShape,
                                        elevation = 6.dp,
                                        isActive = false,
                                        translucency = 0.82f
                                    )
                                    .bouncyClickable(indication = playerControlRipple) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSkipPrevious()
                                    }
                                    .testTag("expanded_player_previous"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SkipPrevious,
                                    contentDescription = "Previous Track",
                                    tint = appColors.textPrimary,
                                    modifier = Modifier.size(26.dp)
                                )
                            }

                            // Centerpiece Play / Pause Button with Primary Liquid Glass
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.size(62.dp)
                            ) {
                                if (uiState.isLoading) {
                                    PlayerLoadingSpinner(
                                        startColor = scrubberStartColor,
                                        endColor = scrubberEndColor,
                                        isDark = darkPlayer,
                                        modifier = Modifier.size(46.dp),
                                        strokeWidth = 3.5.dp
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(56.dp)
                                            .primaryLiquidGlassButton(
                                                colors = appColors,
                                                shape = CircleShape,
                                                elevation = 14.dp,
                                                translucency = 0.82f
                                            )
                                            .bouncyClickable(targetScaleOnPress = 0.90f, indication = playerControlRipple) {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                onPlayPause()
                                            }
                                            .testTag("expanded_player_play_pause"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = if (uiState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                            contentDescription = if (uiState.isPlaying) "Pause" else "Play",
                                            tint = if (appColors.isDark) Color.White else appColors.primaryAccent,
                                            modifier = Modifier.size(30.dp)
                                        )
                                    }
                                }
                            }

                            // Next Button
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .liquidGlassButton(
                                        colors = appColors,
                                        shape = CircleShape,
                                        elevation = 6.dp,
                                        isActive = false,
                                        translucency = 0.82f
                                    )
                                    .bouncyClickable(indication = playerControlRipple) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSkipNext()
                                    }
                                    .testTag("expanded_player_next"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SkipNext,
                                    contentDescription = "Next Track",
                                    tint = appColors.textPrimary,
                                    modifier = Modifier.size(26.dp)
                                )
                            }

                            // Repeat / Replay Mode Button (Off -> All -> One)
                            val isRepeatActiveLandscape = uiState.repeatMode != RepeatMode.OFF
                            val repeatIconLandscape = when (uiState.repeatMode) {
                                RepeatMode.ONE -> Icons.Default.RepeatOne
                                else -> Icons.Default.Repeat
                            }
                            val repeatTintLandscape = when (uiState.repeatMode) {
                                RepeatMode.OFF -> appColors.textMuted
                                else -> appColors.primaryAccent
                            }
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .liquidGlassButton(
                                        colors = appColors,
                                        shape = CircleShape,
                                        elevation = if (isRepeatActiveLandscape) 8.dp else 4.dp,
                                        isActive = isRepeatActiveLandscape,
                                        translucency = if (isRepeatActiveLandscape) 0.88f else 0.80f
                                    )
                                    .bouncyClickable(indication = playerControlRipple) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onToggleRepeat()
                                    }
                                    .testTag("expanded_player_repeat"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = repeatIconLandscape,
                                    contentDescription = "Repeat Mode",
                                    tint = repeatTintLandscape,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        // Bottom Actions Row (Lyrics on bottom-left, Output in bottom-center, Queue on bottom-right)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // 1. Synced Lyrics Toggle Button (Pill shape on bottom-left, Frosted Liquid Glass UI)
                            val landscapeLyricsContentColor = appColors.textPrimary

                            Surface(
                                onClick = {
                                    com.example.performance.BackgroundWorkCoordinator.navigationInteraction()
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    if (!showLyrics) isFlipped = false
                                    if (showLyrics) maximizeLyrics = false
                                    showLyrics = !showLyrics
                                },
                                interactionSource = lyricsInteractionSource,
                                shape = RoundedCornerShape(22.dp),
                                color = Color.Transparent,
                                modifier = Modifier
                                    .size(44.dp)
                                    .liquidGlassButton(appColors, shape = RoundedCornerShape(22.dp), elevation = 0.dp, isActive = showLyrics)
                                    .graphicsLayer {
                                        scaleX = lyricsButtonScale
                                        scaleY = lyricsButtonScale
                                    }
                                    .testTag("player_lyrics_button")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.FormatQuote,
                                        contentDescription = "Toggle Lyrics",
                                        tint = landscapeLyricsContentColor,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            // 2. Output Devices Button (Pill shape in bottom-centre, Frosted Liquid Glass UI)
                            val isLandscapeOutputActive = activeOutputDevice?.isBluetooth == true
                            val landscapeOutputContentColor = appColors.textPrimary

                            Surface(
                                onClick = openSoundOutput,
                                interactionSource = outputInteractionSource,
                                shape = RoundedCornerShape(22.dp),
                                color = Color.Transparent,
                                modifier = Modifier
                                    .height(44.dp)
                                    .padding(horizontal = 8.dp)
                                    .liquidGlassButton(appColors, shape = RoundedCornerShape(22.dp), elevation = 0.dp, isActive = isLandscapeOutputActive)
                                    .graphicsLayer {
                                        scaleX = outputButtonScale
                                        scaleY = outputButtonScale
                                    }
                                    .testTag("sound_output_device_button")
                                    .onGloballyPositioned(outputPill::update)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                                    ) {
                                        Icon(
                                            imageVector = when {
                                                activeOutputDevice?.isBluetooth == true -> Icons.Default.BluetoothAudio
                                                activeOutputDevice?.isWired == true -> Icons.Default.Headphones
                                                activeOutputDevice?.isUsb == true -> Icons.Default.Usb
                                                else -> Icons.Default.Speaker
                                            },
                                            contentDescription = stringResource(R.string.output_devices),
                                            tint = landscapeOutputContentColor,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(7.dp))
                                        Text(
                                            text = stringResource(R.string.output_devices),
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                color = landscapeOutputContentColor,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Bold
                                            ),
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }

                            // 3. Queue / Library Button (Pill shape on bottom-right, Frosted Liquid Glass UI)
                            val landscapeQueueContentColor = if (appColors.isDark) Color.White else appColors.textPrimary

                            Surface(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onOpenQueue()
                                },
                                interactionSource = queueInteractionSource,
                                shape = RoundedCornerShape(22.dp),
                                color = Color.Transparent,
                                modifier = Modifier
                                    .size(44.dp)
                                    .liquidGlassButton(appColors, shape = RoundedCornerShape(22.dp), elevation = 0.dp, isActive = false)
                                    .graphicsLayer {
                                        scaleX = queueButtonScale
                                        scaleY = queueButtonScale
                                    }
                                    .testTag("player_queue_button")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                        contentDescription = "Up-Next Queue",
                                        tint = landscapeQueueContentColor,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                    if (expandedLyricsVisible) Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (isFullScreenArt) Modifier
                                    .navigationBarsPadding()
                                    .landscapeSafeHorizontalPadding(true)
                                    .padding(start = 24.dp, end = 24.dp, bottom = 12.dp)
                                else Modifier.padding(bottom = 12.dp)
                            )
                            .graphicsLayer { alpha = lyricsExpansion.value }
                            .then(if (!lyricsExpanded) Modifier.clearAndSetSemantics { } else Modifier)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LyricsTextSizeButton(
                                onClick = openLyricsSize
                            )
                            LyricsTextTransformButton(
                                romanize = true, active = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE,
                                loading = lyricsTextState.loading == com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE,
                                enabled = !lyrics?.lines.isNullOrEmpty(),
                                onClick = { lyricsTextController.toggle(com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE) }
                            )
                            LyricsProviderPill(
                                providerName = displayedLyricsProvider,
                                modifier = Modifier.weight(1f),
                                onClick = openLyricsProvider,
                                isEffectivelyDark = isEffectivelyDark
                            )
                            LyricsTextTransformButton(
                                romanize = false, active = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE,
                                loading = lyricsTextState.loading == com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE,
                                enabled = !lyrics?.lines.isNullOrEmpty(),
                                onClick = { lyricsTextController.toggle(com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE) }
                            )
                            LyricsExpansionButton(
                                expanded = true,
                                onClick = { maximizeLyrics = false }
                            )
                        }

                    } else Box(Modifier)
                }
            } else {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(horizontal = if (isFullScreenArt) 0.dp else 24.dp)
                        .widthIn(max = 500.dp)
                ) {
                    // Dynamically add modest, capped breathing room between portrait control groups
                    // on taller screens so the spacing stays balanced like a tall phone without drifting apart.
                    val extraRoom = ((maxHeight - 620.dp) / 200.dp).coerceIn(0f, 1f)
                    val metadataToTimelineGap = 14.dp + 8.dp * extraRoom
                    val timelineToTransportGap = 14.dp + 8.dp * extraRoom
                    val transportToFooterGap = 14.dp + 10.dp * extraRoom
                    val footerBottomPadding = 16.dp + 4.dp * extraRoom
                    PortraitPlayerExpansion(
                        expansion = lyricsExpansion,
                        lyricsVisibility = lyricsVisibility,
                        collapsedBodyGap = metadataToTimelineGap,
                        modifier = Modifier.fillMaxSize()
                    ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .playerMorphExpandedControls()
                    .padding(horizontal = if (isFullScreenArt) 24.dp else 0.dp)
            ) {
            // TOP BAR
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = if (isLandscape) 6.dp else 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .liquidGlassButton(
                            colors = appColors,
                            shape = CircleShape,
                            elevation = if (isFullScreenArt) 6.dp else 4.dp,
                            isActive = false,
                            translucency = if (isFullScreenArt) 0.88f else 0.82f
                        )
                        .bouncyClickable(indication = playerControlRipple) { onMinimize() }
                        .testTag("player_minimize_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "Minimize Player",
                        tint = if (isFullScreenArt) (if (isDark) Color.White else appColors.textPrimary) else appColors.textPrimary,
                        modifier = Modifier.size(28.dp)
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .bouncyClickable(indication = playerControlRipple) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onOpenQueue()
                        }
                        .testTag("player_landscape_now_playing_title_header")
                ) {
                    Text(
                        text = stringResource(R.string.now_playing),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 11.sp,
                            letterSpacing = 2.0.sp,
                            color = if (isEffectivelyDark) Color.White else Color.Black
                        )
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = localizedCatalogText(track.cleanTitle),
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            color = if (isFullScreenArt) (if (isDark) Color.White else appColors.textPrimary) else appColors.textPrimary
                        ),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                        modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1000,
                            animationMode = playerMarqueeMode)
                    )
                }

                Box {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .liquidGlassButton(
                                colors = appColors,
                                shape = CircleShape,
                                elevation = if (isFullScreenArt) 6.dp else 4.dp,
                                isActive = isMenuOpen,
                                translucency = if (isFullScreenArt) 0.88f else 0.82f
                            )
                            .bouncyClickable(indication = playerControlRipple) { isMenuOpen = true }
                            .testTag("player_options_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Options",
                            tint = if (isFullScreenArt) (if (isDark) Color.White else appColors.textPrimary) else appColors.textPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    PlayerOptionsMenu(
                        expanded = isMenuOpen,
                        onDismissRequest = { isMenuOpen = false },
                        track = track,
                        onOpenQueue = onOpenQueue,
                        onAddToQueue = onAddToQueue,
                        onAddToPlaylist = onAddToPlaylist,
                        onOpenEqualizer = onOpenEqualizer,
                        onOpenJam = onOpenJam,
                        onOpenSleepTimer = { isSleepTimerOpen = true },
                        onOpenLyricsOffset = { isLyricsOffsetOpen = true }
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            }

            // Shared artwork and metadata travel between their original bounds and the lyrics header.
            SharedTransitionLayout(Modifier.fillMaxSize().playerMorphExpandedControls()) {
                lyricsContentTransition.AnimatedContent(
                    transitionSpec = { lyricsArtworkTransition() },
                    modifier = Modifier.fillMaxSize(),
                ) { isLyricsActive ->
                    Column(Modifier.fillMaxSize().lyricsBodyEndpoint(isLyricsActive)
                        .padding(horizontal = if (isLyricsActive && isFullScreenArt) 24.dp else 0.dp)) {
                        if (isLyricsActive) {
                            Row(
                                modifier = Modifier.fillMaxWidth().onSizeChanged { lyricsHeaderHeight = it.height }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                AsyncImage(
                                    model = headerArtworkRequest,
                                    onSuccess = { morphArtworkReady = true },
                                    contentDescription = "Cover Art",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(52.dp)
                                    .sharedElement(
                                        rememberSharedContentState("lyrics_artwork_${track.id}"),
                                        animatedVisibilityScope = this@AnimatedContent,
                                        boundsTransform = { _, _ -> tween(lyricsArtworkDurationMs, easing = LyricsSharedEasing) }
                                    ).playerMorphElement(PlayerMorphSide.EXPANDED, PlayerMorphPart.ARTWORK,
                                        track.id, 12.dp, active = isLyricsActive == showLyrics, ready = morphArtworkReady)
                                        .clip(RoundedCornerShape(12.dp))
                                )
                                Column(Modifier.weight(1f).sharedBounds(
                                        rememberSharedContentState("lyrics_metadata_${track.id}"),
                                        animatedVisibilityScope = this@AnimatedContent,
                                        boundsTransform = { _, _ -> tween(lyricsArtworkDurationMs, easing = LyricsSharedEasing) }
                                )) {
                                    Text(localizedCatalogText(track.cleanTitle), color = appColors.textPrimary,
                                        fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1,
                                        modifier = Modifier.fillMaxWidth()
                                            .playerMorphElement(PlayerMorphSide.EXPANDED, PlayerMorphPart.TITLE,
                                                track.id, active = isLyricsActive == showLyrics)
                                            .basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1000,
                                                animationMode = playerMarqueeMode), softWrap = false)
                                    Spacer(Modifier.height(2.dp))
                                    Text(localizedCatalogText(singerLabel), color = appColors.textSecondary,
                                        fontWeight = FontWeight.Medium, fontSize = 13.sp, maxLines = 1,
                                        modifier = Modifier.fillMaxWidth()
                                            .playerMorphElement(PlayerMorphSide.EXPANDED, PlayerMorphPart.ARTIST,
                                                track.id, active = isLyricsActive == showLyrics)
                                            .basicMarquee(animationMode = playerMarqueeMode), softWrap = false)
                                }
                                // Favorite Heart Toggle - Liquid Glass Button
                                Box(
                                    modifier = Modifier
                                    .size(44.dp)
                                    .sharedElement(
                                        rememberSharedContentState("lyrics_favorite_${track.id}"),
                                        animatedVisibilityScope = this@AnimatedContent,
                                        boundsTransform = { _, _ -> tween(lyricsArtworkDurationMs, easing = LyricsSharedEasing) }
                                    )
                                    .liquidGlassButton(
                                        colors = appColors,
                                        shape = CircleShape,
                                        elevation = if (uiState.isFavorite) 8.dp else 4.dp,
                                        isActive = uiState.isFavorite,
                                        translucency = 0.84f
                                    )
                                    .bouncyClickable(indication = playerControlRipple) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onToggleFavorite(track)
                                    }
                                    .testTag("player_favorite_toggle"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (uiState.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        contentDescription = "Favorite",
                                        tint = rememberPlayerContentColor(animatedTopEdgeColor, animatedTopEdgeColor,
                                            appColors.dynamicAlbumGlow && LocalDynamicGlassEnabled.current),
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Spacer(Modifier.weight(1f))

                        } else {
                            Box(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                val cardShape = RoundedCornerShape(24.dp)
                                val cardSize = if (isFullScreenArt) Modifier.fillMaxSize() else {
                                    Modifier
                                        .fillMaxHeight(if (isLandscape) 0.88f else 1f)
                                        .animatedFillMaxWidth(albumArtScale)
                                        .sizeIn(
                                            maxWidth = if (isLandscape) 210.dp else 330.dp,
                                            maxHeight = if (isLandscape) 210.dp else 330.dp
                                        )
                                        .aspectRatio(1f)
                                }
                                PlayerArtworkFlipCard(
                                    reflectionBounds = artworkBlendBounds.takeUnless { keepArtworkReflection },
                                    modifier = cardSize
                                        .sharedElement(
                                            rememberSharedContentState("lyrics_artwork_${track.id}"),
                                            animatedVisibilityScope = this@AnimatedContent,
                                            boundsTransform = { _, _ -> tween(lyricsArtworkDurationMs, easing = LyricsSharedEasing) }
                                        )
                                        .playerMorphElement(PlayerMorphSide.EXPANDED, PlayerMorphPart.ARTWORK,
                                            track.id, if (isFullScreenArt) 0.dp else 24.dp, active = isLyricsActive == showLyrics,
                                            presentation = if (!showArtworkFront) 2 else if (isFullScreenArt) 1 else 0,
                                            ready = !showArtworkFront || morphArtworkReady),
                                    flipModifier = Modifier
                                        .graphicsLayer {
                                            rotationY = flipRotation
                                            cameraDistance = 14f * density
                                        }
                                        .then(if (isFullScreenArt) Modifier else Modifier
                                            .animatedArtworkShadow(animatedAccentColor, cardShape, appColors.dynamicAlbumGlow, showArtworkFront)
                                            .clip(cardShape))
                                        .clickable {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            isFlipped = !isFlipped
                                        }
                                        .testTag("flip_album_art_card")
                                ) {
                                    if (showArtworkFront) {
                                        // Keep the cover untinted; full-screen edges dissolve into
                                        // the existing album backdrop instead of ending at a hard seam.
                                        PlayerCoverArtwork(
                                            request = highResImageRequest,
                                            fullScreen = isFullScreenArt,
                                            onReady = { morphArtworkReady = true; pendingArtworkRetry = false },
                                            onArtworkLoaded = { if (loadedCover?.request?.data != it.request.data) loadedCover = it },
                                            onError = { if (artworkRetryAttempt < 2) pendingArtworkRetry = true },
                                            modifier = Modifier.fillMaxSize()
                                                .clip(if (isFullScreenArt) RoundedCornerShape(0.dp) else RoundedCornerShape(24.dp))
                                        )
                                    } else {
                                        // BACK SIDE: Song credits and information
                                        val creditsText = rememberCreditsTextColors(creditsBackground, creditsBackground,
                                            appColors.dynamicAlbumGlow && LocalDynamicGlassEnabled.current,
                                            creditsBackdropSamples)
                                        Box(
                                            modifier = Modifier
                                            .fillMaxSize()
                                            .graphicsLayer { rotationY = 180f }
                                            .padding(if (isFullScreenArt) 24.dp else 20.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Column(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .verticalScroll(rememberScrollState()),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.Center
                                            ) {
                                                Surface(
                                                    color = creditsText.pillBackground,
                                                    shape = RoundedCornerShape(8.dp)
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Default.Info,
                                                            contentDescription = null,
                                                            tint = creditsText.heading,
                                                            modifier = Modifier.size(13.dp)
                                                        )
                                                        Spacer(modifier = Modifier.width(6.dp))
                                                        Text(
                                                            text = "TRACK CREDITS & DETAILS",
                                                            fontSize = 9.sp,
                                                            fontWeight = FontWeight.ExtraBold,
                                                            color = creditsText.heading,
                                                            letterSpacing = 1.sp
                                                        )
                                                    }
                                                }

                                                Spacer(modifier = Modifier.height(12.dp))

                                                Text(
                                                    text = resolvedCredits.title,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    fontSize = 17.sp,
                                                    color = creditsText.primary,
                                                    textAlign = TextAlign.Center,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier
                                                    .fillMaxWidth()
                                                    .basicMarquee(
                                                        iterations = Int.MAX_VALUE,
                                                        initialDelayMillis = 1000,
                                                        animationMode = playerMarqueeMode
                                                    )
                                                )

                                                Spacer(modifier = Modifier.height(12.dp))

                                                resolvedCredits.album?.let { album ->
                                                    CreditDetailRow(
                                                        label = "Album / Movie",
                                                        value = album.title,
                                                        colors = creditsText,
                                                        valueTag = "credits_album_value",
                                                        onClick = {
                                                            if (album.id.isNotBlank()) onOpenAlbum(album)
                                                            else onOpenAlbumByName(album.title, resolvedCredits.primaryArtistName)
                                                        }
                                                    )
                                                }
                                                if (resolvedCredits.artists.isNotEmpty()) {
                                                    CreditClickableArtistsRow(
                                                        label = "Singers / Artists",
                                                        artists = resolvedCredits.artists,
                                                        colors = creditsText,
                                                        onOpenArtist = onOpenArtist
                                                    )
                                                }
                                                if (resolvedCredits.composers.isNotEmpty()) {
                                                    CreditDetailRow(
                                                        label = "Composer / Writer",
                                                        value = resolvedCredits.composers.joinToString(", "),
                                                        colors = creditsText
                                                    )
                                                }
                                                resolvedCredits.genre?.let { genre ->
                                                    CreditDetailRow(
                                                        label = "Genre",
                                                        value = genre,
                                                        colors = creditsText,
                                                        valueTag = "credits_genre_value",
                                                        onClick = { onOpenGenre(genre) }
                                                    )
                                                }
                                                val languageYear = buildList {
                                                    resolvedCredits.language?.takeIf { it.isNotBlank() }?.let(::add)
                                                    resolvedCredits.year?.takeIf { it.isNotBlank() }?.let(::add)
                                                }.joinToString(" • ")
                                                if (languageYear.isNotBlank()) {
                                                    CreditDetailRow(
                                                        label = "Language & Year",
                                                        value = languageYear,
                                                        colors = creditsText
                                                    )
                                                }
                                                resolvedCredits.isrc?.takeIf { it.isNotBlank() }?.let { isrc ->
                                                    CreditDetailRow(
                                                        label = "ISRC Code",
                                                        value = isrc,
                                                        colors = creditsText
                                                    )
                                                }

                                                Spacer(modifier = Modifier.height(12.dp))

                                                Text(
                                                    text = "🔄 Tap anywhere to flip back",
                                                    fontSize = 10.sp,
                                                    color = creditsText.muted,
                                                    fontWeight = FontWeight.Medium
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(16.dp))
                            // TRACK INFO & FAVORITE TOGGLE
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = if (isFullScreenArt) 24.dp else 0.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).sharedBounds(
                                        rememberSharedContentState("lyrics_metadata_${track.id}"),
                                        animatedVisibilityScope = this@AnimatedContent,
                                        boundsTransform = { _, _ -> tween(lyricsArtworkDurationMs, easing = LyricsSharedEasing) }
                                )) {
                                    Text(
                                        text = localizedCatalogText(track.cleanTitle),
                                        style = (if (isLandscape) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall).copy(
                                            fontWeight = FontWeight.Bold,
                                            color = appColors.textPrimary
                                        ),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Clip,
                                        modifier = Modifier.fillMaxWidth()
                                            .playerMorphElement(PlayerMorphSide.EXPANDED, PlayerMorphPart.TITLE,
                                                track.id, active = isLyricsActive == showLyrics)
                                            .basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1000,
                                                animationMode = playerMarqueeMode)
                                            .testTag("player_track_title")
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = localizedCatalogText(singerLabel),
                                        style = MaterialTheme.typography.titleSmall.copy(
                                            color = appColors.textSecondary,
                                            fontWeight = FontWeight.Medium
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.playerMorphElement(PlayerMorphSide.EXPANDED,
                                            PlayerMorphPart.ARTIST, track.id, active = isLyricsActive == showLyrics)
                                    )
                                }

                                // Favorite Heart Toggle - Liquid Glass Button
                                Box(
                                    modifier = Modifier
                                    .size(44.dp)
                                    .sharedElement(
                                        rememberSharedContentState("lyrics_favorite_${track.id}"),
                                        animatedVisibilityScope = this@AnimatedContent,
                                        boundsTransform = { _, _ -> tween(lyricsArtworkDurationMs, easing = LyricsSharedEasing) }
                                    )
                                    .liquidGlassButton(
                                        colors = appColors,
                                        shape = CircleShape,
                                        elevation = if (uiState.isFavorite) 8.dp else 4.dp,
                                        isActive = uiState.isFavorite,
                                        translucency = 0.84f
                                    )
                                    .bouncyClickable(indication = playerControlRipple) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onToggleFavorite(track)
                                    }
                                    .testTag("player_favorite_toggle"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (uiState.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        contentDescription = "Favorite",
                                        tint = rememberPlayerContentColor(animatedBottomEdgeColor, animatedBottomEdgeColor,
                                            appColors.dynamicAlbumGlow && LocalDynamicGlassEnabled.current),
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }

                        }
                    }
                }

                PlayerSyncedLyrics(
                    lyrics = lyricsTextState.lyrics,
                    currentPositionMs = uiState.currentPositionMs,
                    playbackPositionFlow = playbackPositionFlow,
                    isPlaying = uiState.isPlaying,
                    currentPositionProvider = currentPositionProvider,
                    onSeekTo = onSeekTo,
                    dominantColor = animatedBottomEdgeColor,
                    accentColor = animatedAccentColor,
                    vibrantColor = animatedBottomEdgeColor,
                    onRetry = onRetryLyrics,
                    showRomanization = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE,
                    showTranslation = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE,
                    viewportAnimating = lyricsPresentationAnimating,
                    lyricsOffsetMs = lyricsOffsetMs,
                    modifier = Modifier.fillMaxSize().padding(horizontal = if (isFullScreenArt) 24.dp else 0.dp).padding(top = lyricsHeaderInset),
                    visible = showLyrics, contentAnimating = lyricsContentAnimating, active = isScreenVisible
                )
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .playerMorphExpandedControls()
                    .padding(horizontal = if (isFullScreenArt) 24.dp else 0.dp)
            ) {
            Spacer(modifier = Modifier.height(if (isLandscape) 4.dp else 14.dp))

            Box(Modifier.fillMaxWidth().height(50.dp).graphicsLayer { alpha = lyricsVisibility.value }) {
                if (showLyrics || lyricsContentAnimating) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LyricsTextSizeButton(
                        onClick = openLyricsSize
                    )
                    LyricsTextTransformButton(
                        romanize = true, active = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE,
                        loading = lyricsTextState.loading == com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE,
                        enabled = !lyrics?.lines.isNullOrEmpty(),
                        onClick = { lyricsTextController.toggle(com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE) }
                    )
                    LyricsProviderPill(
                        providerName = displayedLyricsProvider,
                        modifier = Modifier.weight(1f),
                        onClick = openLyricsProvider,
                        isEffectivelyDark = isEffectivelyDark
                    )
                    LyricsTextTransformButton(
                        romanize = false, active = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE,
                        loading = lyricsTextState.loading == com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE,
                        enabled = !lyrics?.lines.isNullOrEmpty(),
                        onClick = { lyricsTextController.toggle(com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE) }
                    )
                    LyricsExpansionButton(
                        expanded = lyricsExpanded,
                        onClick = { maximizeLyrics = !maximizeLyrics }
                    )
                }
                }
            }
            }

            // TIMELINE SCRUB BAR (Isolated recomposition)
            Column(Modifier.fillMaxWidth()
                .playerMorphExpandedControls()
                .padding(horizontal = if (isFullScreenArt) 24.dp else 0.dp)
                .graphicsLayer { alpha = 1f - lyricsExpansion.value }
                .then(if (lyricsExpanded) Modifier.clearAndSetSemantics { } else Modifier)) {
            PlayerTimelineSection(
                track = track,
                currentPositionProvider = currentPositionProvider,
                playbackPositionFlow = playbackPositionFlow,
                trackDurationProvider = trackDurationProvider,
                qualityChipText = displayedQuality,
                showQuality = !lyricsExpanded,
                active = !expandedLyricsVisible,
                qualityFade = lyricsExpansion,
                onSeekTo = onSeekTo,
                isDark = isDark,
                isPlaying = uiState.isPlaying && !expandedLyricsVisible,
                dominantColor = animatedDominantColor,
                artworkColor = scrubberColors?.let { scrubberStartColor },
                artworkEndColor = scrubberColors?.let { scrubberEndColor }
            )
            }

            Column(
                Modifier
                    .fillMaxWidth()
                    .playerMorphExpandedControls()
                    .padding(horizontal = if (isFullScreenArt) 24.dp else 0.dp)
                    .graphicsLayer { alpha = 1f - lyricsExpansion.value }
                    .then(if (lyricsExpanded) Modifier.clearAndSetSemantics { } else Modifier)
            ) {
            Spacer(modifier = Modifier.height(timelineToTransportGap))

            // MAIN CONTROL CLUSTER (Shuffle, Prev, Play/Pause, Next, Repeat/Replay) in Full Liquid Glass UI
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Shuffle Button
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .liquidGlassButton(
                            colors = appColors,
                            shape = CircleShape,
                            elevation = if (uiState.isShuffle) 8.dp else 4.dp,
                            isActive = uiState.isShuffle,
                            translucency = if (uiState.isShuffle) 0.88f else 0.80f
                        )
                        .bouncyClickable(indication = playerControlRipple) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleShuffle()
                        }
                        .testTag("expanded_player_shuffle"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Shuffle,
                        contentDescription = "Shuffle",
                        tint = if (uiState.isShuffle) appColors.primaryAccent else appColors.textMuted,
                        modifier = Modifier.size(22.dp)
                    )
                }

                // Previous Button
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .liquidGlassButton(
                            colors = appColors,
                            shape = CircleShape,
                            elevation = 6.dp,
                            isActive = false,
                            translucency = 0.82f
                        )
                        .bouncyClickable(indication = playerControlRipple) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSkipPrevious()
                        }
                        .testTag("expanded_player_previous"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.SkipPrevious,
                        contentDescription = "Previous Track",
                        tint = appColors.textPrimary,
                        modifier = Modifier.size(30.dp)
                    )
                }

                // Centerpiece Play / Pause Raised Button with Primary Liquid Glass UI
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(76.dp)
                ) {
                    if (uiState.isLoading) {
                        PlayerLoadingSpinner(
                            startColor = scrubberStartColor,
                            endColor = scrubberEndColor,
                            isDark = darkPlayer,
                            modifier = Modifier.size(56.dp),
                            strokeWidth = 3.5.dp
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(70.dp)
                                .primaryLiquidGlassButton(
                                    colors = appColors,
                                    shape = CircleShape,
                                    elevation = 16.dp,
                                    translucency = 0.82f
                                )
                                .bouncyClickable(targetScaleOnPress = 0.90f, indication = playerControlRipple) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onPlayPause()
                                }
                                .testTag("expanded_player_play_pause"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (uiState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (uiState.isPlaying) "Pause" else "Play",
                                tint = if (appColors.isDark) Color.White else appColors.primaryAccent,
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                }

                // Next Button
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .liquidGlassButton(
                            colors = appColors,
                            shape = CircleShape,
                            elevation = 6.dp,
                            isActive = false,
                            translucency = 0.82f
                        )
                        .bouncyClickable(indication = playerControlRipple) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSkipNext()
                        }
                        .testTag("expanded_player_next"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.SkipNext,
                        contentDescription = "Next Track",
                        tint = appColors.textPrimary,
                        modifier = Modifier.size(30.dp)
                    )
                }

                // Repeat / Replay Mode Button (Off -> All -> One)
                val isRepeatActive = uiState.repeatMode != RepeatMode.OFF
                val repeatIcon = when (uiState.repeatMode) {
                    RepeatMode.ONE -> Icons.Default.RepeatOne
                    else -> Icons.Default.Repeat
                }
                val repeatTint = when (uiState.repeatMode) {
                    RepeatMode.OFF -> appColors.textMuted
                    else -> appColors.primaryAccent
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .liquidGlassButton(
                            colors = appColors,
                            shape = CircleShape,
                            elevation = if (isRepeatActive) 8.dp else 4.dp,
                            isActive = isRepeatActive,
                            translucency = if (isRepeatActive) 0.88f else 0.80f
                        )
                        .bouncyClickable(indication = playerControlRipple) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onToggleRepeat()
                        }
                        .testTag("expanded_player_repeat"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = repeatIcon,
                        contentDescription = "Repeat Mode",
                        tint = repeatTint,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(transportToFooterGap))

            // BOTTOM BAR (Lyrics Button on bottom-left, Output Devices in bottom-centre, Queue on bottom-right)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = footerBottomPadding),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 1. Synced Lyrics Toggle Button (Pill shape on bottom-left, Frosted Liquid Glass UI)
                val lyricsContentColor = appColors.textPrimary

                Surface(
                    onClick = {
                        com.example.performance.BackgroundWorkCoordinator.navigationInteraction()
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (!showLyrics) isFlipped = false
                        if (showLyrics) maximizeLyrics = false
                        showLyrics = !showLyrics
                    },
                    interactionSource = lyricsInteractionSource,
                    shape = RoundedCornerShape(22.dp),
                    color = Color.Transparent,
                    modifier = Modifier
                        .size(44.dp)
                        .liquidGlassButton(appColors, shape = RoundedCornerShape(22.dp), elevation = 0.dp, isActive = showLyrics)
                        .graphicsLayer {
                            scaleX = lyricsButtonScale
                            scaleY = lyricsButtonScale
                        }
                        .testTag("player_lyrics_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {

                        Icon(
                            imageVector = Icons.Default.FormatQuote,
                            contentDescription = "Toggle Lyrics",
                            tint = lyricsContentColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                // 2. Output Devices Button (Pill shape in bottom-centre, Frosted Liquid Glass UI)
                val isOutputActive = activeOutputDevice?.isBluetooth == true
                val outputContentColor = appColors.textPrimary

                Surface(
                    onClick = openSoundOutput,
                    interactionSource = outputInteractionSource,
                    shape = RoundedCornerShape(22.dp),
                    color = Color.Transparent,
                    modifier = Modifier
                        .height(44.dp)
                        .weight(1f)
                        .padding(horizontal = 16.dp)
                        .liquidGlassButton(appColors, shape = RoundedCornerShape(22.dp), elevation = 0.dp, isActive = isOutputActive)
                        .graphicsLayer {
                            scaleX = outputButtonScale
                            scaleY = outputButtonScale
                        }
                        .testTag("sound_output_device_button")
                        .onGloballyPositioned(outputPill::update)
                ) {
                    Box(contentAlignment = Alignment.Center) {

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            Icon(
                                imageVector = when {
                                    activeOutputDevice?.isBluetooth == true -> Icons.Default.BluetoothAudio
                                    activeOutputDevice?.isWired == true -> Icons.Default.Headphones
                                    activeOutputDevice?.isUsb == true -> Icons.Default.Usb
                                    else -> Icons.Default.Speaker
                                },
                                contentDescription = stringResource(R.string.output_devices),
                                tint = outputContentColor,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(7.dp))
                            Text(
                                text = stringResource(R.string.output_devices),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = outputContentColor,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold
                                ),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                // 3. Queue / Library Button (Pill shape on bottom-right, Frosted Liquid Glass UI)
                val queueContentColor = if (appColors.isDark) Color.White else appColors.textPrimary

                Surface(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onOpenQueue()
                    },
                    interactionSource = queueInteractionSource,
                    shape = RoundedCornerShape(22.dp),
                    color = Color.Transparent,
                    modifier = Modifier
                        .size(44.dp)
                        .liquidGlassButton(appColors, shape = RoundedCornerShape(22.dp), elevation = 0.dp, isActive = false)
                        .graphicsLayer {
                            scaleX = queueButtonScale
                            scaleY = queueButtonScale
                        }
                        .testTag("player_queue_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {

                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = "Up-Next Queue",
                            tint = queueContentColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            }
                    }
        }
    }
                }
                }
            }
            }

    AnimatedVisibility(
        visible = showAltLyricsOverlay && activePlayerStyle == com.example.data.local.PlayerScreenStyle.TURNTABLE,
        enter = fadeIn(tween(220)) + slideInVertically(tween(260, easing = FastOutSlowInEasing)) { it / 6 },
        exit = fadeOut(tween(180)) + slideOutVertically(tween(200, easing = FastOutSlowInEasing)) { it / 6 },
        modifier = Modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(
                            androidx.compose.ui.graphics.lerp(animatedTopEdgeColor.value, Color(0xFF0E0D11), 0.58f),
                            androidx.compose.ui.graphics.lerp(animatedBottomEdgeColor.value, Color(0xFF09080C), 0.78f)
                        )
                    )
                )
                .statusBarsPadding()
                .navigationBarsPadding()
                .pointerInput(Unit) { detectTapGestures { } }
                .testTag("turntable_lyrics_overlay")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = localizedCatalogText(track.cleanTitle),
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = localizedCatalogText(singerLabel),
                            color = Color.White.copy(alpha = 0.68f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Surface(
                        onClick = { showAltLyricsOverlay = false },
                        shape = CircleShape,
                        color = Color.White.copy(alpha = 0.14f),
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("turntable_lyrics_close")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = "Close lyrics",
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    SyncedLyricsView(
                        lyrics = lyricsTextState.lyrics,
                        currentPositionMs = currentPositionProvider(),
                        playbackPositionFlow = playbackPositionFlow,
                        isPlaying = uiState.isPlaying,
                        currentPositionProvider = currentPositionProvider,
                        onSeekTo = onSeekTo,
                        accentColorState = animatedAccentColor,
                        isDark = true,
                        onRetry = onRetryLyrics,
                        showRomanization = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE,
                        showTranslation = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE,
                        lyricsOffsetMs = lyricsOffsetMs,
                        active = showAltLyricsOverlay && isScreenVisible,
                        playerGlassRetry = true,
                        modifier = Modifier.fillMaxSize().testTag("turntable_synced_lyrics")
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LyricsTextSizeButton(onClick = openLyricsSize)
                    LyricsTextTransformButton(
                        romanize = true,
                        active = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE,
                        loading = lyricsTextState.loading == com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE,
                        enabled = !lyrics?.lines.isNullOrEmpty(),
                        onClick = { lyricsTextController.toggle(com.example.data.remote.LyricsTextTransformer.Mode.ROMANIZE) }
                    )
                    LyricsProviderPill(
                        providerName = displayedLyricsProvider,
                        modifier = Modifier.weight(1f),
                        onClick = openLyricsProvider,
                        isEffectivelyDark = true
                    )
                    LyricsTextTransformButton(
                        romanize = false,
                        active = lyricsTextState.active == com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE,
                        loading = lyricsTextState.loading == com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE,
                        enabled = !lyrics?.lines.isNullOrEmpty(),
                        onClick = { lyricsTextController.toggle(com.example.data.remote.LyricsTextTransformer.Mode.TRANSLATE) }
                    )
                }
            }
        }
    }

    queueContent()
    playlistPickerContent()
    jamContent()
    // Sound Output Devices Popup Dialog
    if (isSleepTimerOpen) {
        SleepTimerDialog(onDismiss = { isSleepTimerOpen = false })
    }
    if (isLyricsOffsetOpen) {
        LyricsOffsetBottomSheet(
            track = track,
            onDismiss = { isLyricsOffsetOpen = false }
        )
    }
    if (showSoundOutputDialog) {
        SoundOutputDeviceDialog(
            devices = effectiveDevices,
            onSelectDevice = { deviceId ->
                onSelectAudioDevice(deviceId)
            },
            origin = outputPopupOrigin,
            onDismiss = { showSoundOutputDialog = false }
        )
    }
    if (showLyricsTextSizePopup) {
        LyricsTextSizePopup(
            currentSizeSp = lyricsSettings.textSizeSp,
            onSizeChange = { newSize ->
                com.example.data.local.OtherSettingsPreferences.setLyricsTextSize(context, newSize)
            },
            onDismissRequest = { showLyricsTextSizePopup = false },
            origin = lyricsPopupOrigin
        )
    }
    if (showLyricsProviderPopup) {
        val customAvailability by produceState(false to false, track.id, lyrics?.provider) {
            value = withContext(AppDispatchers.Io) {
                com.example.data.local.CustomLyricsManager.hasCustomLyrics(context, track) to
                    com.example.data.local.CustomLyricsManager.isCustomLyricsActive(context, track)
            }
        }
        val hasCustomLyrics = customAvailability.first
        val isCustomSelected = hasCustomLyrics && (customAvailability.second ||
            lyrics?.provider == com.example.data.local.CustomLyricsManager.PROVIDER_NAME)

        LyricsProviderSelectionPopup(
            currentProvider = lyricsSettings.provider,
            onSelectProvider = { provider ->
                com.example.data.local.CustomLyricsManager.setCustomLyricsActive(context, track, false)
                com.example.data.local.OtherSettingsPreferences.setLyricsProvider(context, provider)
                onRetryLyrics()
            },
            onDismissRequest = { showLyricsProviderPopup = false },
            origin = lyricsPopupOrigin,
            appColors = appColors,
            allowImport = true,
            isCustomSelected = isCustomSelected,
            hasCustomLyrics = hasCustomLyrics,
            onImportLyrics = {
                launchImportFlow()
            },
            onSelectCustomLyrics = {
                com.example.data.local.CustomLyricsManager.setCustomLyricsActive(context, track, true)
                onRetryLyrics()
            }
        )
    }
    if (showAltCreditsDialog && activePlayerStyle != com.example.data.local.PlayerScreenStyle.DEFAULT) {
        AltTrackCreditsDialog(
            credits = resolvedCredits,
            appColors = appColors,
            onDismiss = { showAltCreditsDialog = false },
            onOpenAlbum = { album ->
                showAltCreditsDialog = false
                onOpenAlbum(album)
            },
            onOpenAlbumByName = { title, artist ->
                showAltCreditsDialog = false
                onOpenAlbumByName(title, artist)
            },
            onOpenArtist = { artist ->
                showAltCreditsDialog = false
                onOpenArtist(artist)
            },
            onOpenGenre = { genre ->
                showAltCreditsDialog = false
                onOpenGenre(genre)
            }
        )
    }
        }
        }
    }
}

}

@Composable
private fun Modifier.swipeDownToMinimizePlayer(enabled: () -> Boolean, onMinimize: () -> Unit): Modifier {
    val canMinimize by rememberUpdatedState(enabled)
    val minimize by rememberUpdatedState(onMinimize)
    return pointerInput("swipe_down_to_minimize_player") {
        val dismissDistance = 72.dp.toPx()
        val touchSlop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!canMinimize()) return@awaitEachGesture
            var dragging = false
            while (true) {
                val event = awaitPointerEvent()
                if (!canMinimize()) break
                val change = event.changes.singleOrNull()?.takeIf { it.id == down.id } ?: break
                val delta = change.position - down.position
                if (!change.pressed) {
                    if (dragging && !change.isConsumed && delta.y >= dismissDistance) {
                        change.consume()
                        minimize()
                    }
                    break
                }
                // Child sliders and scroll containers get first refusal in the Main pass.
                if (change.isConsumed) break
                val horizontal = kotlin.math.abs(delta.x)
                if (!dragging && (horizontal > touchSlop || kotlin.math.abs(delta.y) > touchSlop)) {
                    if (delta.y <= horizontal) break
                    dragging = true
                }
                if (dragging) change.consume()
            }
        }
    }
}

/** Keep the original two-pane bounds at rest; read expansion only during measurement. */
@Composable
private fun LandscapeLyricsExpansion(
    expansion: State<Float>,
    fullScreenArt: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Layout(content = content, modifier = modifier.clipToBounds()) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val fraction = expansion.value.coerceIn(0f, 1f)
        val gap = if (fullScreenArt) 0 else 24.dp.roundToPx()
        val normalLeft = if (fullScreenArt) (width * 0.50f).roundToInt()
            else ((width - gap).coerceAtLeast(0) / 2.15f).roundToInt()
        val normalRight = (width - gap - normalLeft).coerceAtLeast(0)
        val footer = measurables[2].measure(Constraints(maxWidth = width, maxHeight = height))
        val footerHeight = (footer.height * fraction).roundToInt()
        val leftWidth = (width - (normalRight + gap) * (1f - fraction)).roundToInt().coerceAtLeast(0)
        val left = measurables[0].measure(Constraints.fixed(leftWidth, (height - footerHeight).coerceAtLeast(0)))
        val right = measurables[1].measure(Constraints.fixed(normalRight, height))
        layout(width, height) {
            left.placeRelative(0, 0)
            if (fraction < 1f) right.placeRelative(leftWidth + (gap * (1f - fraction)).roundToInt(), 0)
            // The focus footer enters from below as the ordinary control pane leaves.
            if (fraction > 0f) footer.placeRelative(0, height - footerHeight)
        }
    }
}

@Composable
private fun LyricsExpansionButton(
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalAppColors.current
    LyricsCompactButton(onClick, 4.dp, Modifier.liquidGlassButton(colors, elevation = 0.dp),
        modifier.testTag("player_lyrics_expand_button")) {
        AnimatedContent(
            targetState = expanded,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(180)) },
            label = "lyrics_expand_icon"
        ) { isExpanded ->
            Icon(
                if (isExpanded) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                contentDescription = if (isExpanded) "Minimize lyrics" else "Maximize lyrics",
                tint = colors.textPrimary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

internal fun formatTime(timeMs: Long): String {
    val totalSeconds = (timeMs / 1000).coerceAtLeast(0L)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return String.format("%d:%02d", minutes, seconds)
}

@Composable
private fun CreditDetailRow(
    label: String,
    value: String,
    colors: PlayerCreditsTextColors,
    valueTag: String? = null,
    onClick: (() -> Unit)? = null
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = if (landscape) 13.sp else 11.sp,
            color = colors.muted,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(end = 8.dp)
        )
        Box(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(start = 8.dp)
                .then(if (onClick != null) Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick) else Modifier),
            contentAlignment = Alignment.CenterEnd
        ) {
            Text(
                text = value,
                fontSize = if (landscape) 14.sp else 12.sp,
                color = colors.primary,
                fontWeight = FontWeight.SemiBold,
                textDecoration = if (onClick != null) androidx.compose.ui.text.style.TextDecoration.Underline else androidx.compose.ui.text.style.TextDecoration.None,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .then(if (valueTag != null) Modifier.testTag(valueTag) else Modifier)
                    .basicMarquee(
                        iterations = Int.MAX_VALUE,
                        initialDelayMillis = 1000,
                        animationMode = if (LocalPlayerExpansionMotion.current?.covered != false) androidx.compose.foundation.MarqueeAnimationMode.Immediately
                            else androidx.compose.foundation.MarqueeAnimationMode.WhileFocused
                    ),
                textAlign = TextAlign.End
            )
        }
    }
}

@Composable
private fun CreditClickableArtistsRow(
    label: String,
    artists: List<com.example.data.repository.CatalogArtist>,
    colors: PlayerCreditsTextColors,
    onOpenArtist: (com.example.data.repository.CatalogArtist) -> Unit
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val identityRevision by com.example.data.repository.CanonicalArtistIdentity.updates.collectAsStateWithLifecycle()
    val artistSignature = remember(artists, identityRevision) {
        com.example.data.repository.TrackMetadataResolver.artistCreditSignature(artists)
    }
    val annotated = remember(artistSignature, colors.primary, onOpenArtist) {
        androidx.compose.ui.text.buildAnnotatedString {
            artists.forEachIndexed { index, artist ->
                if (index > 0) append(", ")
                if (com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(artist)) {
                    val canonicalArtist = com.example.data.repository.CanonicalArtistIdentity.canonicalize(artist)
                    val link = androidx.compose.ui.text.LinkAnnotation.Clickable(
                        tag = "credit_artist_$index",
                        styles = androidx.compose.ui.text.TextLinkStyles(
                            style = androidx.compose.ui.text.SpanStyle(
                                color = colors.primary,
                                textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline
                            )
                        ),
                        linkInteractionListener = { onOpenArtist(canonicalArtist) }
                    )
                    pushLink(link)
                    append(canonicalArtist.name)
                    pop()
                } else {
                    append(artist.name)
                }
            }
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = if (landscape) 13.sp else 11.sp,
            color = colors.muted,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(end = 8.dp)
        )
        Box(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(start = 8.dp),
            contentAlignment = Alignment.CenterEnd
        ) {
            Text(
                text = annotated,
                fontSize = if (landscape) 14.sp else 12.sp,
                color = colors.primary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.testTag("credits_artists_value")
            )
        }
    }
}

@Composable
private fun AltTrackCreditsDialog(
    credits: com.example.data.repository.ResolvedTrackMetadata,
    appColors: com.example.ui.theme.AppThemeColors,
    onDismiss: () -> Unit,
    onOpenAlbum: (com.example.data.repository.CatalogAlbum) -> Unit,
    onOpenAlbumByName: (String, String) -> Unit,
    onOpenArtist: (com.example.data.repository.CatalogArtist) -> Unit,
    onOpenGenre: (String) -> Unit
) {
    val surfaceColor = appColors.cardBackgroundElevated.copy(alpha = 0.94f).compositeOver(Color(0xFF101015))
    val creditsColors = remember(appColors) {
        PlayerCreditsTextColors(
            primary = appColors.textPrimary,
            muted = appColors.textSecondary,
            heading = appColors.primaryAccent,
            pillBackground = appColors.primaryAccent.copy(alpha = 0.18f)
        )
    }
    val languageYear = remember(credits.language, credits.year) {
        buildList {
            credits.language?.takeIf { it.isNotBlank() }?.let(::add)
            credits.year?.takeIf { it.isNotBlank() }?.let(::add)
        }.joinToString(" • ")
    }
    val hasDetails = credits.album != null ||
        credits.artists.isNotEmpty() ||
        credits.composers.isNotEmpty() ||
        !credits.genre.isNullOrBlank() ||
        languageYear.isNotBlank() ||
        !credits.isrc.isNullOrBlank()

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
                    .heightIn(max = metrics.maxDialogHeight(heightFraction = 0.80f))
                    .testTag("alt_track_credits_dialog")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(
                            horizontal = if (compact) 16.dp else 20.dp,
                            vertical = if (compact) 14.dp else 18.dp
                        )
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            color = creditsColors.pillBackground,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Info,
                                    contentDescription = null,
                                    tint = creditsColors.heading,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "TRACK CREDITS & DETAILS",
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = creditsColors.heading,
                                    letterSpacing = 1.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Surface(
                            onClick = onDismiss,
                            shape = CircleShape,
                            color = Color.White.copy(alpha = 0.12f),
                            modifier = Modifier
                                .size(34.dp)
                                .testTag("alt_track_credits_close")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Close credits",
                                    tint = creditsColors.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(
                        text = credits.title,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 17.sp,
                        color = creditsColors.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    if (hasDetails) {
                        credits.album?.let { album ->
                            CreditDetailRow(
                                label = "Album / Movie",
                                value = album.title,
                                colors = creditsColors,
                                valueTag = "credits_album_value",
                                onClick = {
                                    if (album.id.isNotBlank()) onOpenAlbum(album)
                                    else onOpenAlbumByName(album.title, credits.primaryArtistName)
                                }
                            )
                        }
                        if (credits.artists.isNotEmpty()) {
                            CreditClickableArtistsRow(
                                label = "Singers / Artists",
                                artists = credits.artists,
                                colors = creditsColors,
                                onOpenArtist = onOpenArtist
                            )
                        }
                        if (credits.composers.isNotEmpty()) {
                            CreditDetailRow(
                                label = "Composer / Writer",
                                value = credits.composers.joinToString(", "),
                                colors = creditsColors
                            )
                        }
                        credits.genre?.takeIf { it.isNotBlank() }?.let { genre ->
                            CreditDetailRow(
                                label = "Genre",
                                value = genre,
                                colors = creditsColors,
                                valueTag = "credits_genre_value",
                                onClick = { onOpenGenre(genre) }
                            )
                        }
                        if (languageYear.isNotBlank()) {
                            CreditDetailRow(
                                label = "Language & Year",
                                value = languageYear,
                                colors = creditsColors
                            )
                        }
                        credits.isrc?.takeIf { it.isNotBlank() }?.let { isrc ->
                            CreditDetailRow(
                                label = "ISRC Code",
                                value = isrc,
                                colors = creditsColors
                            )
                        }
                    } else {
                        Text(
                            text = "No additional credits available for this track.",
                            fontSize = 12.sp,
                            color = creditsColors.muted,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerSyncedLyrics(
    lyrics: com.example.data.model.TrackLyrics?,
    currentPositionMs: Long,
    playbackPositionFlow: StateFlow<Long>?,
    isPlaying: Boolean,
    currentPositionProvider: () -> Long,
    onSeekTo: (Long) -> Unit,
    dominantColor: State<Color>,
    accentColor: State<Color>,
    vibrantColor: State<Color>,
    onRetry: () -> Unit,
    showRomanization: Boolean,
    showTranslation: Boolean,
    viewportAnimating: Boolean,
    lyricsOffsetMs: Int = 0,
    modifier: Modifier,
    visible: Boolean,
    contentAnimating: Boolean,
    active: Boolean
) {
    val shown = visible && !contentAnimating
    var prepared by remember(lyrics?.trackId) { mutableStateOf(false) }
    // Initial text layout lands after the artwork settles. Later visits reuse the
    // same list, line measurements and glyph cache without hidden playback clocks.
    if (!shown && !prepared) return
    androidx.compose.runtime.SideEffect { prepared = true }
    val contentColor = rememberPlayerContentColor(dominantColor, vibrantColor,
        LocalAppColors.current.dynamicAlbumGlow && LocalDynamicGlassEnabled.current)
    SyncedLyricsView(
        lyrics = lyrics,
        currentPositionMs = currentPositionMs,
        playbackPositionFlow = playbackPositionFlow,
        isPlaying = isPlaying,
        currentPositionProvider = currentPositionProvider,
        onSeekTo = onSeekTo,
        accentColorState = accentColor,
        isDark = contentColor == Color.White,
        onRetry = onRetry,
        showRomanization = showRomanization,
        showTranslation = showTranslation,
        modifier = modifier.layout { measurable, constraints ->
            val child = measurable.measure(constraints)
            val lookahead = isLookingAhead
            layout(child.width, child.height) {
                if (lookahead || shown) child.placeRelative(0, 0)
            }
        },
        viewportAnimating = viewportAnimating,
        entryVisible = shown,
        lyricsOffsetMs = lyricsOffsetMs,
        active = active && visible,
        playerGlassRetry = true
    )
}

/** Keep Foundation's exact border rendering while isolating palette reads to its modifier scope. */
private fun Modifier.animatedArtworkBorder(accent: State<Color>, dark: Boolean, fallback: Color,
    shape: androidx.compose.ui.graphics.Shape): Modifier = composed {
    border(BorderStroke(1.5.dp, if (dark) accent.value.copy(alpha = 0.65f) else fallback), shape)
}

private fun Modifier.animatedArtworkShadow(accent: State<Color>, shape: androidx.compose.ui.graphics.Shape,
    albumGlow: Boolean, artworkFrontVisible: Boolean = true): Modifier =
    graphicsLayer {
        shadowElevation = if (artworkFrontVisible) 28.dp.toPx() else 0f
        this.shape = shape
        clip = true
        spotShadowColor = Color.Black
        ambientShadowColor = Color.Black
    }

private fun Modifier.animatedFillMaxWidth(fraction: State<Float>): Modifier = layout { measurable, constraints ->
    // Match fillMaxWidth's constraints exactly, reading the spring during measurement
    // instead of recomposing every control and shared-element target on each frame.
    val widthConstraints = if (constraints.hasBoundedWidth) {
        val width = (constraints.maxWidth * fraction.value).roundToInt()
            .coerceIn(constraints.minWidth, constraints.maxWidth)
        constraints.copy(minWidth = width, maxWidth = width)
    } else constraints
    val placeable = measurable.measure(widthConstraints)
    layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
}

/** Keep the cover's resting bounds while its front face rotates or moves into the lyrics header. */
@Composable
private fun PlayerArtworkFlipCard(
    reflectionBounds: MutableState<Rect?>?,
    modifier: Modifier,
    flipModifier: Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(modifier.then(if (reflectionBounds == null) Modifier else Modifier.onGloballyPositioned {
        reflectionBounds.value = it.boundsInRoot()
    })) {
        Box(Modifier.matchParentSize().then(flipModifier), content = content)
    }
}

/** The player fills its artwork bounds, including while a square song cover is resolving. */
@Composable
internal fun PlayerCoverArtwork(request: ImageRequest, modifier: Modifier = Modifier,
    fullScreen: Boolean = false, fadeRightEdge: Boolean = false, onReady: () -> Unit = {},
    onArtworkLoaded: (SuccessResult) -> Unit = {},
    onError: () -> Unit = {}) {
    AsyncImage(model = request, contentDescription = "Cover Art - Tap to flip",
        contentScale = ContentScale.Crop,
        onSuccess = { state ->
            onReady()
            onArtworkLoaded(state.result)
        },
        onError = { onError() },
        modifier = modifier.playerArtworkEdgeBlend(fullScreen, fadeRightEdge = fadeRightEdge))
}

internal fun Modifier.playerArtworkEdgeBlend(enabled: Boolean, imageAspectRatio: Float? = null, fadeRightEdge: Boolean = false): Modifier = if (!enabled) this else
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            // In landscape full-screen mode (fadeRightEdge == true), keep top, bottom, and left
            // edges 100% full-bleed with zero gaps and blend smoothly only along the right seam.
            if (fadeRightEdge) {
                val rightStops = ArrayList<Pair<Float, Color>>(28)
                rightStops += 0f to Color.White
                rightStops += 0.78f to Color.White
                for (i in 0..24) {
                    val t = i / 24f
                    val alpha = 1f - t * t * (3f - 2f * t)
                    rightStops += (0.78f + t * 0.22f) to Color.White.copy(alpha = alpha)
                }
                val rightEdge = Brush.horizontalGradient(*rightStops.toTypedArray(), startX = 0f, endX = size.width)
                onDrawWithContent {
                    drawContent()
                    drawRect(rightEdge, blendMode = BlendMode.DstIn)
                }
            } else {
                // Alpha only: preserve the center's original pixels, without a black,
                // white or theme-colored overlay. Cache one mask for the image bounds.
                // Leave a transparent margin at each actual image boundary, then
                // use a smooth ramp with zero slope at both ends. Linear fades ended
                // abruptly against contrasting artwork and exposed a horizontal seam.
                val stops = ArrayList<Pair<Float, Color>>(52)
                val rectangular = imageAspectRatio != null
                val fade = if (rectangular) 0.06f else 0.22f
                val margin = if (rectangular) 0f else 0.02f
                for (i in 0..24) {
                    val t = i / 24f
                    val alpha = t * t * (3f - 2f * t)
                    stops += (margin + t * fade) to Color.White.copy(alpha = alpha)
                }
                for (i in 0..24) {
                    val t = i / 24f
                    val alpha = 1f - t * t * (3f - 2f * t)
                    stops += (1f - margin - fade + t * fade) to Color.White.copy(alpha = alpha)
                }
                // Fit bounds can be much shorter than the square/fullscreen host.
                // Apply the fade at the actual rectangle, not at the host's margins.
                val imageHeight = imageAspectRatio?.let { minOf(size.height, size.width / it) } ?: size.height
                val top = (size.height - imageHeight) / 2f
                val edges = Brush.verticalGradient(*stops.toTypedArray(), startY = top, endY = top + imageHeight)
                onDrawWithContent {
                    drawContent()
                    drawRect(edges, blendMode = BlendMode.DstIn)
                }
            }
        }

internal fun Modifier.headerArtworkEdgeBlend(
    topFade: Float = 0.10f,
    bottomFade: Float = 0.10f,
    topMargin: Float = 0.01f,
    bottomMargin: Float = 0.02f
): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithCache {
        // Confine active upper/lower blending transitions to their configured edges,
        // leaving the unblended region completely unshaded and fully opaque (alpha = 1.0f).
        val effectiveTopFade = if (topFade <= 0f) 0f else topFade.coerceIn(0.02f, 0.30f)
        val effectiveBottomFade = if (bottomFade <= 0f) 0f else bottomFade.coerceIn(0.02f, 0.30f)
        val mTop = if (effectiveTopFade <= 0f) 0f else topMargin.coerceIn(0f, effectiveTopFade * 0.3f)
        val mBottom = if (effectiveBottomFade <= 0f) 0f else bottomMargin.coerceIn(0f, effectiveBottomFade * 0.3f)
        val fadeTopRange = effectiveTopFade - mTop
        val fadeBottomRange = effectiveBottomFade - mBottom
        val bottomFadeStart = 1f - effectiveBottomFade

        val stops = ArrayList<Pair<Float, Color>>(60)
        // 1. Upper blend (when enabled): 0f to effectiveTopFade
        if (effectiveTopFade > 0f) {
            if (mTop > 0f) {
                stops += 0f to Color.Transparent
                stops += mTop to Color.Transparent
            }
            for (i in 0..20) {
                val t = i / 20f
                val alpha = t * t * (3f - 2f * t)
                val pos = mTop + t * fadeTopRange
                stops += pos to Color.White.copy(alpha = alpha)
            }
            stops += effectiveTopFade to Color.White
        } else {
            stops += 0f to Color.White
        }

        // 2. Central opaque plateau: explicitly 100% solid white, no unintended darkening or transparency
        stops += bottomFadeStart to Color.White

        // 3. Lower blend (when enabled): bottomFadeStart to 1.0f
        if (effectiveBottomFade > 0f) {
            for (i in 0..20) {
                val t = i / 20f
                val alpha = 1f - t * t * (3f - 2f * t)
                val pos = bottomFadeStart + t * fadeBottomRange
                stops += pos to Color.White.copy(alpha = alpha)
            }
            if (mBottom > 0f) {
                val bottomMarginStart = 1f - mBottom
                stops += bottomMarginStart to Color.Transparent
                stops += 1f to Color.Transparent
            }
        } else {
            stops += 1f to Color.White
        }

        val edges = Brush.verticalGradient(*stops.toTypedArray(), startY = 0f, endY = size.height)
        onDrawWithContent {
            drawContent()
            drawRect(edges, blendMode = BlendMode.DstIn)
        }
    }



@Composable
internal fun PlayerGlassBackground(
    artworkBounds: State<Rect?>? = null,
    modifier: Modifier = Modifier,
    colorField: State<com.example.ui.util.ArtworkColorField?>? = null,
    animateArtworkChanges: Boolean = true,
    effect: PlayerEffect = PlayerEffect.DEFAULT,
    legacyPalette: ExtractedTrackColors? = null
) {
    val dynamicGlass = LocalDynamicGlassEnabled.current
    val showArtwork = dynamicGlass && LocalAppColors.current.dynamicAlbumGlow
    val backdrop = modifier.fillMaxSize()
        .testTag(if (showArtwork) "player_album_glow_backdrop" else "player_neutral_backdrop")
        .xtremeSharedBackdropSource(enabled = dynamicGlass)
    if (showArtwork && effect == PlayerEffect.LEGACY) {
        LegacyPlayerBackdrop(legacyPalette, artworkBounds, backdrop, animateArtworkChanges)
        return
    }
    val field = if (showArtwork) colorField?.value else null
    if (field == null) {
        Box(backdrop.background(Color(0xff101010)))
    } else {
        PlayerArtworkFieldBackground(field, artworkBounds, backdrop, animateArtworkChanges)
    }
}

@Composable
internal fun PlayerOptionsMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    track: MusicTrack,
    onOpenQueue: () -> Unit = {},
    onAddToQueue: (MusicTrack) -> Unit,
    onAddToPlaylist: (MusicTrack) -> Unit,
    onOpenEqualizer: () -> Unit,
    onOpenJam: (() -> Unit)? = null,
    onOpenSleepTimer: () -> Unit,
    onOpenLyricsOffset: () -> Unit = {},
    isShuffle: Boolean = false,
    repeatMode: RepeatMode = RepeatMode.OFF,
    onToggleShuffle: (() -> Unit)? = null,
    onToggleRepeat: (() -> Unit)? = null,
    onOpenAudioOutput: (() -> Unit)? = null,
    onOpenLyrics: (() -> Unit)? = null,
    onOpenCredits: (() -> Unit)? = null,
    activeOutputDevice: SoundOutputDevice? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val appColors = PlayerGlassPopupColors
    val config = LocalConfiguration.current
    val isLandscapeGrid = config.orientation == Configuration.ORIENTATION_LANDSCAPE && config.screenWidthDp >= 480

    val downloadScope = rememberCoroutineScope()
    val downloads = remember(context) { com.example.downloads.OfflineDownloads.get(context) }

    PlayerPopupTheme(appColors) {
        val menuShape = RoundedCornerShape(22.dp)
        PlayerOptionsDropdown(
            expanded = expanded,
            onDismissRequest = onDismissRequest,
            shape = menuShape,
            modifier = modifier
                .testTag("player_options_popup")
                .then(
                    if (isLandscapeGrid) {
                        Modifier.widthIn(min = 380.dp, max = 448.dp)
                            .clip(menuShape)
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    } else {
                        Modifier.widthIn(min = 220.dp)
                            .clip(menuShape)
                            .padding(vertical = 4.dp, horizontal = 4.dp)
                    }
                )
        ) {
            val downloadRecord = remember(downloads, track.id) { downloads.observeRecord(track.id) }
                .collectAsStateWithLifecycle(downloads.records.value[track.id]).value
            LaunchedEffect(downloads) { runCatching { downloads.load() } }
            val itemIconBg = appColors.cardBorder.copy(alpha = 0.35f)
            val downloadStatus = downloadRecord?.status

            val onDownloadClick: () -> Unit = {
                AppHaptics.performTap(context)
                downloadScope.launch {
                    try {
                        when (downloadRecord?.status) {
                            com.example.downloads.DownloadStatus.COMPLETE -> downloads.remove(track.id)
                            com.example.downloads.DownloadStatus.QUEUED, com.example.downloads.DownloadStatus.DOWNLOADING -> downloads.pause(track.id)
                            com.example.downloads.DownloadStatus.PAUSED, com.example.downloads.DownloadStatus.FAILED -> downloads.resume(track.id)
                            else -> downloads.enqueue(listOf(track))
                        }
                        onDismissRequest()
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        android.widget.Toast.makeText(context, "Could not update download. Try again.", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }

            val onShareClick: () -> Unit = {
                AppHaptics.performTap(context)
                onDismissRequest()
                com.example.ui.util.shareTrack(context, track)
            }

            if (isLandscapeGrid) {
                val tileShape = RoundedCornerShape(14.dp)
                val appContext = context.applicationContext
                val monitor = remember(appContext) { com.example.playback.NetworkQualityMonitor.getInstance(appContext) }
                val policy by monitor.sourcePolicy.collectAsStateWithLifecycle()
                val path by com.example.playback.AudioSignalPath.state.collectAsStateWithLifecycle()
                val current = path.trackId == track.id && path.quality.verified && path.sourceId.isNotBlank()
                val upgraded = current && policy.hasVerifiedUpgrade(path)
                val upgrading = path.trackId == track.id && path.sourceUpgradeInProgress
                val upgradeEnabled = current && !path.sourceTransitionInProgress

                @Composable
                fun LandscapeOptionTile(
                    title: String,
                    onClick: () -> Unit,
                    tileModifier: Modifier = Modifier,
                    enabled: Boolean = true,
                    iconContent: @Composable () -> Unit
                ) {
                    Surface(
                        onClick = onClick,
                        enabled = enabled,
                        shape = tileShape,
                        color = Color.Transparent,
                        modifier = tileModifier
                            .heightIn(min = 48.dp)
                            .playerPopupInsetGlass(tileShape)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            iconContent()
                            Text(
                                text = title,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = if (enabled) Color.White else Color.White.copy(alpha = 0.45f)
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Row 1: Sleep Mode | Equalizer
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LandscapeOptionTile(
                            title = "Sleep Mode",
                            onClick = { AppHaptics.performTap(context); onDismissRequest(); onOpenSleepTimer() },
                            tileModifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.size(30.dp).clip(CircleShape).background(itemIconBg), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Timer, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                            }
                        }
                        LandscapeOptionTile(
                            title = "Equalizer",
                            onClick = { AppHaptics.performTap(context); onDismissRequest(); onOpenEqualizer() },
                            tileModifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.size(30.dp).clip(CircleShape).background(itemIconBg), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Equalizer, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                            }
                        }
                    }

                    // Row 2: Lyrics Offset | Upgrade Audio
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LandscapeOptionTile(
                            title = "Lyrics Offset",
                            onClick = { AppHaptics.performTap(context); onDismissRequest(); onOpenLyricsOffset() },
                            tileModifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.size(30.dp).clip(CircleShape).background(itemIconBg), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Tune, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                            }
                        }
                        LandscapeOptionTile(
                            title = when {
                                upgrading -> "Upgrading"
                                upgraded -> "Revert Audio"
                                else -> "Upgrade Audio"
                            },
                            enabled = upgradeEnabled,
                            onClick = {
                                AppHaptics.performTap(appContext)
                                monitor.setAudioEnhancer(!upgraded, returnToYouTube = upgraded, trackId = track.id)
                                onDismissRequest()
                            },
                            tileModifier = Modifier.weight(1f).testTag("player_audio_upgrade")
                        ) {
                            Box(Modifier.size(30.dp).clip(CircleShape).background(itemIconBg), contentAlignment = Alignment.Center) {
                                if (upgrading) {
                                    VisibleCircularProgressIndicator(
                                        Modifier.size(16.dp).playerPopupControlContrast().testTag("player_audio_upgrading"),
                                        color = appColors.primaryAccent,
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        if (upgraded) Icons.AutoMirrored.Filled.Undo else Icons.Default.AutoAwesome,
                                        contentDescription = null,
                                        tint = if (upgradeEnabled) Color.White else Color.White.copy(alpha = 0.45f),
                                        modifier = Modifier.size(16.dp).playerPopupControlContrast()
                                    )
                                }
                            }
                        }
                    }

                    if (onToggleShuffle != null || onToggleRepeat != null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (onToggleShuffle != null) {
                                LandscapeOptionTile(
                                    title = if (isShuffle) "Shuffle: On" else "Shuffle: Off",
                                    onClick = { AppHaptics.performTap(context); onToggleShuffle() },
                                    tileModifier = Modifier.weight(1f).testTag("player_option_shuffle")
                                ) {
                                    Box(
                                        Modifier.size(30.dp).clip(CircleShape).background(
                                            if (isShuffle) appColors.primaryAccent.copy(alpha = 0.34f) else itemIconBg
                                        ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Default.Shuffle, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                                    }
                                }
                            }
                            if (onToggleRepeat != null) {
                                val repeatLabel = when (repeatMode) {
                                    RepeatMode.OFF -> "Repeat: Off"
                                    RepeatMode.ALL -> "Repeat: All"
                                    RepeatMode.ONE -> "Repeat: One"
                                }
                                LandscapeOptionTile(
                                    title = repeatLabel,
                                    onClick = { AppHaptics.performTap(context); onToggleRepeat() },
                                    tileModifier = Modifier.weight(1f).testTag("player_option_repeat")
                                ) {
                                    Box(
                                        Modifier.size(30.dp).clip(CircleShape).background(
                                            if (repeatMode != RepeatMode.OFF) appColors.primaryAccent.copy(alpha = 0.34f) else itemIconBg
                                        ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            if (repeatMode == RepeatMode.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(16.dp).playerPopupControlContrast()
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Row: Up-Next Queue | optional Output Devices / Lyrics
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LandscapeOptionTile(
                            title = "Up-Next Queue",
                            onClick = { AppHaptics.performTap(context); onDismissRequest(); onOpenQueue() },
                            tileModifier = Modifier.weight(1f).testTag("player_option_open_queue")
                        ) {
                            Box(Modifier.size(30.dp).clip(CircleShape).background(itemIconBg), contentAlignment = Alignment.Center) {
                                Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                            }
                        }
                        if (onOpenAudioOutput != null) {
                            val outputIcon = when {
                                activeOutputDevice?.isBluetooth == true -> Icons.Default.BluetoothAudio
                                activeOutputDevice?.isWired == true -> Icons.Default.Headphones
                                activeOutputDevice?.isUsb == true -> Icons.Default.Usb
                                else -> Icons.Default.Speaker
                            }
                            LandscapeOptionTile(
                                title = "Output Devices",
                                onClick = { AppHaptics.performTap(context); onDismissRequest(); onOpenAudioOutput() },
                                tileModifier = Modifier.weight(1f).testTag("player_option_audio_output")
                            ) {
                                Box(Modifier.size(30.dp).clip(CircleShape).background(itemIconBg), contentAlignment = Alignment.Center) {
                                    Icon(outputIcon, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                                }
                            }
                        }
                    }
                    if (onOpenLyrics != null || onOpenCredits != null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (onOpenLyrics != null) {
                                LandscapeOptionTile(
                                    title = "Lyrics",
                                    onClick = { AppHaptics.performTap(context); onDismissRequest(); onOpenLyrics() },
                                    tileModifier = Modifier.weight(1f).testTag("player_option_open_lyrics")
                                ) {
                                    Box(Modifier.size(30.dp).clip(CircleShape).background(itemIconBg), contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.FormatQuote, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                                    }
                                }
                            }
                            if (onOpenCredits != null) {
                                LandscapeOptionTile(
                                    title = "Track Credits",
                                    onClick = { AppHaptics.performTap(context); onDismissRequest(); onOpenCredits() },
                                    tileModifier = Modifier.weight(1f).testTag("player_option_credits")
                                ) {
                                    Box(Modifier.size(30.dp).clip(CircleShape).background(itemIconBg), contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.Info, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                                    }
                                }
                            }
                        }
                    }

                    // Row 3: Add to Queue | Add to Playlist
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LandscapeOptionTile(
                            title = "Add to Queue",
                            onClick = {
                                AppHaptics.performTap(context)
                                onAddToQueue(track)
                                onDismissRequest()
                                android.widget.Toast.makeText(
                                    context,
                                    "Added \"${track.title}\" to Queue",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            },
                            tileModifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.size(30.dp).clip(CircleShape).background(itemIconBg), contentAlignment = Alignment.Center) {
                                Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                            }
                        }
                        LandscapeOptionTile(
                            title = "Add to Playlist",
                            onClick = { AppHaptics.performTap(context); onDismissRequest(); onAddToPlaylist(track) },
                            tileModifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.size(30.dp).clip(CircleShape).background(itemIconBg), contentAlignment = Alignment.Center) {
                                Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                            }
                        }
                    }

                    // Row 4: Download | Share Track
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LandscapeOptionTile(
                            title = when (downloadStatus) {
                                com.example.downloads.DownloadStatus.COMPLETE -> "Remove download"
                                com.example.downloads.DownloadStatus.QUEUED, com.example.downloads.DownloadStatus.DOWNLOADING -> "Pause download"
                                com.example.downloads.DownloadStatus.PAUSED, com.example.downloads.DownloadStatus.FAILED -> "Resume download"
                                else -> "Download"
                            },
                            onClick = onDownloadClick,
                            tileModifier = Modifier.weight(1f).testTag("player_download_option")
                        ) {
                            Box(Modifier.size(30.dp).clip(CircleShape).background(itemIconBg)
                                .testTag("player_download_icon"), contentAlignment = Alignment.Center) {
                                val active = downloadStatus == com.example.downloads.DownloadStatus.QUEUED ||
                                    downloadStatus == com.example.downloads.DownloadStatus.DOWNLOADING
                                if (downloadRecord != null && downloadStatus != com.example.downloads.DownloadStatus.COMPLETE &&
                                    (active || downloadRecord.total > 0)) {
                                    val ringModifier = Modifier.matchParentSize().playerPopupControlContrast(translucent = true).testTag("player_download_progress").semantics {
                                        contentDescription = if (downloadRecord.total > 0) "${(downloadRecord.fraction * 100).roundToInt()}% downloaded"
                                            else if (downloadStatus == com.example.downloads.DownloadStatus.QUEUED) "Download queued"
                                            else "Downloading · size unknown"
                                    }
                                    if (downloadRecord.total > 0) {
                                        CircularProgressIndicator(progress = { downloadRecord.fraction }, modifier = ringModifier,
                                            color = appColors.primaryAccent, strokeWidth = 2.dp,
                                            trackColor = appColors.primaryAccent.copy(alpha = .18f), gapSize = 0.dp)
                                    } else {
                                        CircularProgressIndicator(modifier = ringModifier, color = appColors.primaryAccent,
                                            strokeWidth = 2.dp, trackColor = appColors.primaryAccent.copy(alpha = .18f))
                                    }
                                }
                                Icon(when (downloadStatus) {
                                    com.example.downloads.DownloadStatus.COMPLETE -> Icons.Default.DeleteOutline
                                    com.example.downloads.DownloadStatus.QUEUED, com.example.downloads.DownloadStatus.DOWNLOADING -> Icons.Default.Pause
                                    else -> Icons.Default.Download
                                }, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                            }
                        }
                        LandscapeOptionTile(
                            title = "Share Track",
                            onClick = onShareClick,
                            tileModifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.size(30.dp).clip(CircleShape).background(itemIconBg), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Share, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                            }
                        }
                    }
                    if (onOpenJam != null) {
                        LandscapeOptionTile(
                            title = "Listen Together",
                            onClick = { AppHaptics.performTap(context); onDismissRequest(); onOpenJam() },
                            tileModifier = Modifier.fillMaxWidth()
                        ) {
                            Box(Modifier.size(30.dp).clip(CircleShape).background(itemIconBg), contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.Groups, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                            }
                        }
                    }
                }
            } else {
                if (onToggleShuffle != null || onToggleRepeat != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (onToggleShuffle != null) {
                            val shuffleShape = RoundedCornerShape(14.dp)
                            Surface(
                                onClick = { AppHaptics.performTap(context); onToggleShuffle() },
                                shape = shuffleShape,
                                color = if (isShuffle) appColors.primaryAccent.copy(alpha = 0.28f) else Color.Transparent,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 42.dp)
                                    .playerPopupInsetGlass(shuffleShape)
                                    .testTag("player_option_shuffle")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(
                                        Icons.Default.Shuffle,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp).playerPopupControlContrast()
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (isShuffle) "Shuffle On" else "Shuffle",
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        if (onToggleRepeat != null) {
                            val repeatActive = repeatMode != RepeatMode.OFF
                            val repeatShape = RoundedCornerShape(14.dp)
                            val repeatLabel = when (repeatMode) {
                                RepeatMode.OFF -> "Repeat"
                                RepeatMode.ALL -> "Repeat All"
                                RepeatMode.ONE -> "Repeat One"
                            }
                            Surface(
                                onClick = { AppHaptics.performTap(context); onToggleRepeat() },
                                shape = repeatShape,
                                color = if (repeatActive) appColors.primaryAccent.copy(alpha = 0.28f) else Color.Transparent,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 42.dp)
                                    .playerPopupInsetGlass(repeatShape)
                                    .testTag("player_option_repeat")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(
                                        if (repeatMode == RepeatMode.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp).playerPopupControlContrast()
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        repeatLabel,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                val primaryActions = buildList {
                    add(Triple("Up-Next Queue", Icons.AutoMirrored.Filled.QueueMusic, onOpenQueue))
                    if (onOpenAudioOutput != null) {
                        val outputIcon = when {
                            activeOutputDevice?.isBluetooth == true -> Icons.Default.BluetoothAudio
                            activeOutputDevice?.isWired == true -> Icons.Default.Headphones
                            activeOutputDevice?.isUsb == true -> Icons.Default.Usb
                            else -> Icons.Default.Speaker
                        }
                        add(Triple("Output Devices", outputIcon, onOpenAudioOutput))
                    }
                    if (onOpenLyrics != null) {
                        add(Triple("Lyrics", Icons.Default.FormatQuote, onOpenLyrics))
                    }
                    if (onOpenCredits != null) {
                        add(Triple("Track Credits", Icons.Default.Info, onOpenCredits))
                    }
                    add(Triple("Sleep Mode", Icons.Default.Timer, onOpenSleepTimer))
                    add(Triple("Equalizer", Icons.Default.Equalizer, onOpenEqualizer))
                    add(Triple("Lyrics Offset", Icons.Default.Tune, onOpenLyricsOffset))
                    if (onOpenJam != null) add(Triple("Listen Together", Icons.Rounded.Groups, onOpenJam))
                }
                primaryActions.forEach { (title, icon, action) ->
                    val tag = when (title) {
                        "Up-Next Queue" -> "player_option_open_queue"
                        "Output Devices" -> "player_option_audio_output"
                        "Lyrics" -> "player_option_open_lyrics"
                        "Track Credits" -> "player_option_credits"
                        else -> null
                    }
                    DropdownMenuItem(
                        text = { Text(title, style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.SemiBold, color = Color.White)) },
                        leadingIcon = {
                            Box(Modifier.size(34.dp).clip(CircleShape).background(itemIconBg), contentAlignment = Alignment.Center) {
                                Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp).playerPopupControlContrast())
                            }
                        },
                        onClick = { AppHaptics.performTap(context); onDismissRequest(); action() },
                        modifier = Modifier
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
                    )
                }

                SourceUpgradeMenuItem(track.id, onDismissRequest, itemIconBg, appColors)

                // Action 1: Add to Queue
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "Add to Queue",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White
                            )
                        )
                    },
                    leadingIcon = {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(itemIconBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp).playerPopupControlContrast()
                            )
                        }
                    },
                    onClick = {
                        AppHaptics.performTap(context)
                        onAddToQueue(track)
                        onDismissRequest()
                        android.widget.Toast.makeText(
                            context,
                            "Added \"${track.title}\" to Queue",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    },
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )

                // Action 2: Add to Playlist
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "Add to Playlist",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White
                            )
                        )
                    },
                    leadingIcon = {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(itemIconBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp).playerPopupControlContrast()
                            )
                        }
                    },
                    onClick = {
                        AppHaptics.performTap(context)
                        onDismissRequest()
                        onAddToPlaylist(track)
                    },
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )

                DropdownMenuItem(
                    text = {
                        Text(when (downloadStatus) {
                            com.example.downloads.DownloadStatus.COMPLETE -> "Remove download"
                            com.example.downloads.DownloadStatus.QUEUED, com.example.downloads.DownloadStatus.DOWNLOADING -> "Pause download"
                            com.example.downloads.DownloadStatus.PAUSED, com.example.downloads.DownloadStatus.FAILED -> "Resume download"
                            else -> "Download"
                        }, style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.SemiBold, color = Color.White))
                    },
                    leadingIcon = {
                        Box(Modifier.size(34.dp).clip(CircleShape).background(itemIconBg)
                            .testTag("player_download_icon"), contentAlignment = Alignment.Center) {
                            val active = downloadStatus == com.example.downloads.DownloadStatus.QUEUED ||
                                downloadStatus == com.example.downloads.DownloadStatus.DOWNLOADING
                            if (downloadRecord != null && downloadStatus != com.example.downloads.DownloadStatus.COMPLETE &&
                                (active || downloadRecord.total > 0)) {
                                val ringModifier = Modifier.matchParentSize().playerPopupControlContrast(translucent = true).testTag("player_download_progress").semantics {
                                    contentDescription = if (downloadRecord.total > 0) "${(downloadRecord.fraction * 100).roundToInt()}% downloaded"
                                        else if (downloadStatus == com.example.downloads.DownloadStatus.QUEUED) "Download queued"
                                        else "Downloading · size unknown"
                                }
                                if (downloadRecord.total > 0) {
                                    CircularProgressIndicator(progress = { downloadRecord.fraction }, modifier = ringModifier,
                                        color = appColors.primaryAccent, strokeWidth = 2.dp,
                                        trackColor = appColors.primaryAccent.copy(alpha = .18f), gapSize = 0.dp)
                                } else {
                                    CircularProgressIndicator(modifier = ringModifier, color = appColors.primaryAccent,
                                        strokeWidth = 2.dp, trackColor = appColors.primaryAccent.copy(alpha = .18f))
                                }
                            }
                            Icon(when (downloadStatus) {
                                com.example.downloads.DownloadStatus.COMPLETE -> Icons.Default.DeleteOutline
                                com.example.downloads.DownloadStatus.QUEUED, com.example.downloads.DownloadStatus.DOWNLOADING -> Icons.Default.Pause
                                else -> Icons.Default.Download
                            }, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp).playerPopupControlContrast())
                        }
                    },
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp).testTag("player_download_option"),
                    onClick = onDownloadClick
                )
                // Action 3: Share Track
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "Share Track",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White
                            )
                        )
                    },
                    leadingIcon = {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(itemIconBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Share,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp).playerPopupControlContrast()
                            )
                        }
                    },
                    onClick = onShareClick,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun PlayerTimelineSection(
    track: MusicTrack,
    currentPositionProvider: () -> Long,
    playbackPositionFlow: StateFlow<Long>?,
    trackDurationProvider: () -> Long,
    qualityChipText: String = "",
    onSeekTo: (Long) -> Unit,
    isDark: Boolean,
    isPlaying: Boolean = false,
    dominantColor: State<Color>,
    artworkColor: Color?,
    artworkEndColor: Color?,
    modifier: Modifier = Modifier,
    showQuality: Boolean = true,
    active: Boolean = true,
    qualityFade: State<Float>? = null
) {
    val appColors = LocalAppColors.current
    val selection = track.queueIdentity
    var isUserScrubbing by remember(selection) { mutableStateOf(false) }
    var scrubPosition by remember(selection) { mutableFloatStateOf(0f) }

    // Dynamic real-time playback position state
    var livePosition by remember(selection) { mutableLongStateOf(currentPositionProvider()) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestPositionProvider by rememberUpdatedState(currentPositionProvider)
    // Same visible cadence, suspended while the activity is not resumed.
    LaunchedEffect(selection, isPlaying, playbackPositionFlow, lifecycle, active) {
        if (!active) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (!isUserScrubbing) livePosition = latestPositionProvider()
            if (isPlaying) while (isActive) {
                if (!isUserScrubbing) livePosition = latestPositionProvider()
                delay(150)
            } else {
                // Paused seeks still update immediately without a polling or composition loop.
                playbackPositionFlow?.collect {
                    if (!isUserScrubbing) livePosition = latestPositionProvider()
                }
            }
        }
    }

    val trackDuration = trackDurationProvider().coerceAtLeast(1L)
    val animateProgress = isPlaying && active && LocalVisualEffectsActive.current

    // Contrast calculation according to theme and effective background
    val isEffectivelyDark by remember(isDark, appColors.isDark, appColors.isAmoled, appColors.dynamicAlbumGlow, dominantColor, appColors.scaffoldBackground) { derivedStateOf {
        val color = if (appColors.dynamicAlbumGlow) dominantColor.value else appColors.scaffoldBackground
        if (isDark || appColors.isDark || appColors.isAmoled) {
            true
        } else if (color != Color.Unspecified) {
            val base = appColors.scaffoldBackground
            val blendedRed = color.red * 0.25f + base.red * 0.75f
            val blendedGreen = color.green * 0.25f + base.green * 0.75f
            val blendedBlue = color.blue * 0.25f + base.blue * 0.75f
            val lum = 0.299f * blendedRed + 0.587f * blendedGreen + 0.114f * blendedBlue
            lum < 0.50f
        } else {
            false
        }
    } }

    val liveProgressColor = if (isEffectivelyDark) Color.White else Color.Black
    val inactiveProgressColor = if (isEffectivelyDark) Color.White.copy(alpha = 0.22f) else Color.Black.copy(alpha = 0.16f)

    val chipContentColor = if (isEffectivelyDark) Color.White else Color(0xFF0F172A)
    val timeLabelColor = if (appColors.highContrastTypography) {
        if (isEffectivelyDark) Color.White else Color.Black
    } else if (isEffectivelyDark) Color.White.copy(alpha = 0.65f) else Color.Black.copy(alpha = 0.65f)

    val seekStarted = remember(selection) { { isUserScrubbing = true } }
    val seekProgress = remember(selection) { { fraction: Float -> scrubPosition = fraction } }
    val seekFinished = remember(selection, trackDuration, onSeekTo) {
        { fraction: Float ->
            val seekPos = (fraction * trackDuration).toLong()
            livePosition = seekPos
            onSeekTo(seekPos)
            isUserScrubbing = false
        }
    }
    val seekCancelled = remember(selection) {
        {
            isUserScrubbing = false
            livePosition = latestPositionProvider()
        }
    }
    val currentSeconds by remember(selection, trackDuration) { derivedStateOf {
        (if (isUserScrubbing) (scrubPosition * trackDuration).toLong() else livePosition) / 1000L
    } }
    val formattedCurrentTime = remember(currentSeconds) { formatTime(currentSeconds * 1000L) }
    val formattedDuration = remember(trackDuration) { formatTime(trackDuration) }

    Column(modifier = modifier.fillMaxWidth().graphicsLayer().testTag("player_timeline_section")) {
        WavyScrubberBar(
            progress = {
                // Keep the sampled tick for reduced motion and paused playback.
                val sampledPosition = livePosition
                val position = if (animateProgress) latestPositionProvider() else sampledPosition
                position.toFloat() / trackDuration
            },
            isPlaying = animateProgress,
            onSeekStarted = seekStarted,
            onSeekProgress = seekProgress,
            onSeekFinished = seekFinished,
            gestureKey = selection,
            onSeekCancelled = seekCancelled,
            isDark = isEffectivelyDark,
            barColor = liveProgressColor,
            inactiveBarColor = inactiveProgressColor,
            artworkColor = artworkColor,
            artworkEndColor = artworkEndColor,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("player_scrub_slider")
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = formattedCurrentTime,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall.copy(
                    color = timeLabelColor,
                    fontSize = 12.sp
                )
            )

            // Dynamic Quality Chip adapting white or dark color with proper background contrast
            if (qualityChipText.isNotBlank()) Box(
                Modifier.graphicsLayer {
                    alpha = qualityFade?.let { 1f - it.value } ?: if (showQuality) 1f else 0f
                }.then(if (!showQuality) Modifier.clearAndSetSemantics { } else Modifier)
            ) {
                AudioQualityBadge(trackId = track.id, fallbackText = qualityChipText,
                    content = chipContentColor, enabled = showQuality && active)
            }

            Text(
                text = formattedDuration,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.End,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = timeLabelColor,
                    fontSize = 12.sp
                )
            )
        }
    }
}

private const val LYRICS_ENTRANCE_MS = 420
private const val LYRICS_EXIT_MS = 420
private const val LYRICS_EXPANSION_MS = 420
private val LyricsExpansionEasing: Easing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
private val LyricsSharedEasing: Easing = LyricsExpansionEasing

/** Optional CPU work resumes at the actual endpoint, never during the final rendered frames. */
@Composable
internal fun rememberLyricsViewportActivity(expansion: State<Float>, expanded: Boolean, active: Boolean): Boolean {
    val moving by remember(expansion, expanded) {
        derivedStateOf { expansion.value != if (expanded) 1f else 0f }
    }
    DisposableEffect(moving, active) {
        val lease = if (moving && active) com.example.performance.BackgroundWorkCoordinator.navigationBusy() else null
        onDispose { lease?.close() }
    }
    return moving
}

/** One transition owns foreground admission until its existing content/shared bounds settle. */
@Composable
internal fun rememberPlayerLyricsTransition(lyricsVisible: Boolean, active: Boolean): androidx.compose.animation.core.Transition<Boolean> {
    val transition = androidx.compose.animation.core.updateTransition(lyricsVisible, label = "player_lyrics_content")
    // The requested state changes before Transition publishes its target on the
    // first frame. Close admission immediately, before lyrics effects can start.
    val moving = transition.currentState != lyricsVisible || transition.isRunning
    DisposableEffect(moving, active) {
        val lease = if (moving && active) com.example.performance.BackgroundWorkCoordinator.navigationBusy() else null
        onDispose { lease?.close() }
    }
    return transition
}

/** Keep the content fade alive and smoothly synchronized for the entire shared artwork/header journey. */
private fun AnimatedContentTransitionScope<Boolean>.lyricsArtworkTransition(): ContentTransform {
    return (fadeIn(tween(LYRICS_ENTRANCE_MS, easing = LyricsSharedEasing)) togetherWith
        fadeOut(tween(LYRICS_EXIT_MS, easing = LyricsSharedEasing))).using(null)
}

/** Kept next to the player menu so source selection never becomes a DSP setting. */
@Composable
internal fun SourceUpgradeMenuItem(trackId: String, onDismiss: () -> Unit,
    iconBackground: Color = Color.Transparent,
    colors: com.example.ui.theme.AppThemeColors = LocalAppColors.current) {
    val context = LocalContext.current.applicationContext
    val monitor = remember(context) { com.example.playback.NetworkQualityMonitor.getInstance(context) }
    val policy by monitor.sourcePolicy.collectAsStateWithLifecycle()
    val path by com.example.playback.AudioSignalPath.state.collectAsStateWithLifecycle()
    val current = path.trackId == trackId && path.quality.verified && path.sourceId.isNotBlank()
    val upgraded = current && policy.hasVerifiedUpgrade(path)
    val upgrading = path.trackId == trackId && path.sourceUpgradeInProgress
    DropdownMenuItem(
        text = { Text(when {
            upgrading -> "Upgrading"
            upgraded -> "Revert to Original"
            else -> "Upgrade Audio"
        },
            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = Color.White) },
        leadingIcon = {
            Box(Modifier.size(34.dp).clip(CircleShape).background(iconBackground), contentAlignment = Alignment.Center) {
                if (upgrading) VisibleCircularProgressIndicator(Modifier.size(18.dp).playerPopupControlContrast().testTag("player_audio_upgrading"),
                    color = colors.primaryAccent, strokeWidth = 2.dp)
                else Icon(if (upgraded) Icons.AutoMirrored.Filled.Undo else Icons.Default.AutoAwesome, contentDescription = null,
                    tint = Color.White, modifier = Modifier.size(18.dp).playerPopupControlContrast())
            }
        },
        enabled = current && !path.sourceTransitionInProgress,
        onClick = {
            AppHaptics.performTap(context)
            // Revert explicitly selects the original YouTube recording, including
            // upgrades whose first remembered transport was an AAC fallback.
            monitor.setAudioEnhancer(!upgraded, returnToYouTube = upgraded, trackId = trackId)
            onDismiss()
        }, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp).testTag("player_audio_upgrade")
    )
}

@Composable
private fun PlayerLoadingSpinner(
    startColor: Color,
    endColor: Color,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    strokeWidth: androidx.compose.ui.unit.Dp = 3.5.dp
) {
    val baseLight = if (isDark) 0.14f else 0.05f
    val tipLight = if (isDark) 0.42f else 0.24f
    val startStop = androidx.compose.ui.graphics.lerp(startColor, Color.White, baseLight)
    val endStop = androidx.compose.ui.graphics.lerp(endColor, Color.White, baseLight)
    val tipStop = androidx.compose.ui.graphics.lerp(endColor, Color.White, tipLight)
    CircularProgressIndicator(
        modifier = modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val brush = Brush.linearGradient(
                    colors = listOf(startStop, endStop, tipStop),
                    start = androidx.compose.ui.geometry.Offset.Zero,
                    end = androidx.compose.ui.geometry.Offset(size.width, size.height)
                )
                onDrawWithContent {
                    drawContent()
                    drawRect(brush, blendMode = BlendMode.SrcIn)
                }
            },
        strokeWidth = strokeWidth,
        color = Color.White,
        trackColor = Color.Transparent
    )
}
