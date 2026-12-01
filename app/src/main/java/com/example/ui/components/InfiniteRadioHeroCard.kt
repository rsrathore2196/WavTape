package com.example.ui.components

import com.example.R

import androidx.compose.ui.res.stringResource

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.model.MusicTrack
import com.example.data.remote.resolveYouTubeHeroArtwork
import com.example.ui.theme.LocalAppColors

/** Artwork-led radio entry point. Playback controls remain in the player. */
@Composable
fun InfiniteRadioHeroCard(
    seedTrack: MusicTrack?,
    currentPlayingTrackId: String?,
    isPlaying: Boolean,
    isLoading: Boolean = false,
    onPlayInfiniteRadio: (MusicTrack?) -> Unit,
    modifier: Modifier = Modifier,
    isRadioSession: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp),
    compactLayout: Boolean = false,
    cardHeight: Dp = 240.dp,
    artworkResolver: suspend (MusicTrack) -> String? = ::resolveYouTubeHeroArtwork
) {
    val appColors = LocalAppColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var artworkRequested by remember { mutableStateOf(false) }
    val isDark = appColors.isDark
    val glassEnabled = LocalDynamicGlassEnabled.current
    var measuredSize by remember { mutableStateOf(IntSize.Zero) }
    val radioLoading = isRadioSession && isLoading
    val playbackActive = isRadioSession && isPlaying && !radioLoading
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, spring(), label = "radio_press")
    val shape = RoundedCornerShape(26.dp)

    BoxWithConstraints(
        modifier.fillMaxWidth().padding(contentPadding)
            .height(cardHeight).shadow(if (glassEnabled) 14.dp else 6.dp, shape).clip(shape)
            .onSizeChanged { if (measuredSize != it) measuredSize = it }
            .testTag("infinite_radio_hero_card")
    ) {
        val artworkSize = if (constraints.hasBoundedWidth && constraints.hasBoundedHeight &&
            constraints.maxWidth > 0 && constraints.maxHeight > 0
        ) IntSize(constraints.maxWidth, constraints.maxHeight) else measuredSize
        val artworkRequest = if (seedTrack != null && artworkSize.width > 0 && artworkSize.height > 0) {
            com.example.ui.util.rememberHeroArtworkRequest(seedTrack, artworkSize, artworkResolver,
                resolveMetadata = artworkRequested).takeIf { (it.data as? String)?.isNotBlank() == true }
        } else null
        var artworkReady by remember(artworkRequest) {
            val cached = artworkRequest?.let { req ->
                val mem = coil.Coil.imageLoader(context).memoryCache
                (req.memoryCacheKey?.let { mem?.get(it) } != null) ||
                    (req.placeholderMemoryCacheKey?.let { mem?.get(it) } != null)
            } == true
            mutableStateOf(cached)
        }
        // The supporting dark scrim belongs to real artwork. A missing/loading/failed
        // cover is a theme surface and must not turn a light card into a dark panel.
        val lightFallback = !isDark && !artworkReady
        val glassTint = if (lightFallback) appColors.cardBackground else Color(0xFF080D18)
        val foreground = if (lightFallback) com.example.ui.theme.LiquidGlass.lightContentColor(appColors, appColors.textPrimary)
            else Color.White
        val buttonForeground = if (glassEnabled) foreground else com.example.ui.theme.contrastingContentColor(appColors.cardBackground)
        val textShadow = if (!glassEnabled || lightFallback) Shadow.None else Shadow(
            Color.Black.copy(alpha = 0.85f),
            Offset(0f, 1f), 6f
        )

        Box(
            Modifier.fillMaxSize()
                .background(glassTint)
                .border(1.5.dp, if (!glassEnabled) SolidColor(appColors.cardBorder) else Brush.linearGradient(listOf(
                    Color.White.copy(alpha = 0.85f), Color.White.copy(alpha = 0.12f),
                    Color.Black.copy(alpha = if (isDark) 0.35f else 0.18f), Color.White.copy(alpha = 0.6f)
                )), shape)
        ) {
        if (artworkRequest != null) {
            AsyncImage(
                model = artworkRequest,
                onLoading = { if (artworkRequest.placeholderMemoryCacheKey == null) artworkReady = false },
                onSuccess = { artworkReady = true },
                onError = { artworkReady = false },
                contentDescription = null,
                contentScale = if (compactLayout) ContentScale.Crop else ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize()
            )
        }
        // A continuous, theme-aware tint supports the lower content without a separate text panel.
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to Color.Transparent,
            0.22f to glassTint.copy(alpha = 0.15f),
            0.48f to glassTint.copy(alpha = 0.72f),
            1f to glassTint.copy(alpha = 0.92f)
        )))
        // A clear lens reflection keeps the artwork sharp beneath the glass.
        if (glassEnabled) Box(Modifier.fillMaxSize().background(Brush.linearGradient(
            0f to Color.White.copy(alpha = 0.20f),
            0.28f to Color.White.copy(alpha = 0.035f),
            0.48f to Color.Transparent,
            0.86f to Color.Transparent,
            1f to Color.White.copy(alpha = 0.08f)
        )))
        Column(
            Modifier.fillMaxSize().padding(horizontal = if (compactLayout) 18.dp else 20.dp,
                vertical = if (compactLayout) 14.dp else 16.dp),
            verticalArrangement = Arrangement.Bottom,
            horizontalAlignment = Alignment.Start
        ) {
            Text(stringResource(R.string.infinite_radio), maxLines = if (compactLayout) 1 else Int.MAX_VALUE,
                overflow = if (compactLayout) androidx.compose.ui.text.style.TextOverflow.Ellipsis else androidx.compose.ui.text.style.TextOverflow.Clip,
                style = MaterialTheme.typography.headlineMedium.copy(
                color = foreground, fontWeight = FontWeight.Black, fontSize = if (compactLayout) 22.sp else 26.sp, shadow = textShadow
            ).let { if (compactLayout) it.copy(lineHeight = 26.sp) else it })
            Spacer(Modifier.height(3.dp))
            Text(stringResource(R.string.radio_subtitle), maxLines = if (compactLayout) 2 else Int.MAX_VALUE,
                overflow = if (compactLayout) androidx.compose.ui.text.style.TextOverflow.Ellipsis else androidx.compose.ui.text.style.TextOverflow.Clip,
                style = MaterialTheme.typography.bodyMedium.copy(
                color = foreground, fontWeight = FontWeight.Medium,
                fontSize = if (compactLayout) 12.5.sp else 13.sp, lineHeight = if (compactLayout) 16.5.sp else 18.sp, shadow = textShadow
            ))
            Spacer(Modifier.height(if (compactLayout) 10.dp else 12.dp))
            val buttonShape = RoundedCornerShape(24.dp)
            Row(
                Modifier.graphicsLayer { scaleX = scale; scaleY = scale }
                    .shadow(if (glassEnabled) 8.dp else 2.dp, buttonShape, spotColor = Color.Black.copy(alpha = 0.25f))
                    .clip(buttonShape)
                    .background(if (!glassEnabled) SolidColor(appColors.cardBackground)
                    else if (!isDark) Brush.linearGradient(listOf(
                        glassTint.copy(alpha = 0.55f), glassTint.copy(alpha = 0.45f), glassTint.copy(alpha = 0.50f)))
                    else Brush.linearGradient(listOf(
                        Color.White.copy(alpha = 0.34f), Color.White.copy(alpha = 0.10f),
                        Color.White.copy(alpha = 0.22f)
                    )))
                    .border(1.dp, if (!glassEnabled) SolidColor(appColors.cardBorder) else Brush.verticalGradient(listOf(
                        Color.White.copy(alpha = 0.85f), Color.White.copy(alpha = 0.16f),
                        Color.White.copy(alpha = 0.48f)
                    )), buttonShape)
                    .clickable(
                        enabled = !playbackActive && !radioLoading,
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClick = { artworkRequested = true; onPlayInfiniteRadio(seedTrack) }
                    )
                    .padding(horizontal = if (compactLayout) 18.dp else 24.dp, vertical = if (compactLayout) 10.dp else 13.dp)
                    .testTag("hero_play_infinite_radio_button"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                if (radioLoading) {
                    VisibleCircularProgressIndicator(Modifier.size(18.dp), color = buttonForeground, strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                } else if (!playbackActive) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = buttonForeground, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    if (playbackActive) "Playing" else if (radioLoading) "Starting radio…" else "Play",
                    style = MaterialTheme.typography.labelLarge.copy(color = buttonForeground, fontWeight = FontWeight.Bold, shadow = textShadow)
                )
            }
        }
        // Inset reflection plus the outer rim form a beveled glass edge around the cover.
        Box(Modifier.matchParentSize().padding(3.dp).border(
            0.75.dp,
            Brush.linearGradient(listOf(
                Color.White.copy(alpha = 0.42f), Color.Transparent,
                Color.White.copy(alpha = 0.08f), Color.White.copy(alpha = 0.32f)
            )),
            RoundedCornerShape(23.dp)
        ))
        }
    }
}
