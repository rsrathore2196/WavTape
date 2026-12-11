package com.example.ui.screens

import android.graphics.Bitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.MarqueeAnimationMode
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.cache.ArtistArtwork
import com.example.data.cache.ArtistBackdropCache
import com.example.data.repository.ArtistPhotoRepository
import com.example.data.repository.CatalogArtist
import com.example.ui.components.ArtistPortrait
import com.example.ui.components.LocalVisualEffectsActive
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.onAccentGradient
import com.example.ui.util.LocalArtworkRequestsActive
import com.example.ui.util.localizedCatalogText
import com.example.ui.viewmodel.MostListenedArtist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.math.roundToInt

private val ArtistCardShape = RoundedCornerShape(28.dp)
private val ArtistActionElevation = 5.dp
private const val ArtistLightFrost = .10f
private val ArtistDarkBase = Color(0xFF2B2B30)
private val ArtistLightBase = Color(0xFFD6D8DE)

internal fun homeCatalogArtist(artist: MostListenedArtist): CatalogArtist {
    val sourceTrackId = artist.tracks.firstOrNull()?.id.orEmpty()
    val verifiedId = artist.browseId.takeIf { com.example.data.repository.CanonicalArtistIdentity.isVerifiedBrowseId(it) }.orEmpty()
    val base = com.example.data.repository.CanonicalArtistIdentity.canonicalize(
        CatalogArtist(
            id = verifiedId,
            name = artist.name,
            provider = com.example.data.repository.CatalogProvider.YOUTUBE_MUSIC,
            verified = verifiedId.isNotBlank(),
            sourceTrackId = sourceTrackId
        )
    )
    val cached = ArtistPhotoRepository.cachedArtist(base.name)
    return when {
        base.verified -> base.copy(image = base.image.ifBlank { if (cached.id == base.id) cached.image else "" })
        cached.verified -> cached.copy(sourceTrackId = sourceTrackId)
        else -> base
    }
}

@Composable
internal fun MostListenedArtistCard(
    artist: MostListenedArtist,
    portraitsReady: Boolean,
    onPlayRadio: ((MostListenedArtist) -> Unit)?,
    onOpenArtist: (CatalogArtist) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current.applicationContext
    val colors = LocalAppColors.current
    val radioFill = remember(colors) { colors.accentStops.textFill.brush() }
    val catalogArtist = remember(artist.browseId, artist.name, artist.tracks.firstOrNull()?.id) { homeCatalogArtist(artist) }
    val portraitSize = 88.dp
    val artworkSize = with(LocalDensity.current) { (portraitSize * 2).roundToPx() }
    val viewArtist = stringResource(R.string.view_artist)
    val artworkActive = LocalArtworkRequestsActive.current
    val marqueeMode = if (LocalVisualEffectsActive.current) MarqueeAnimationMode.Immediately
        else MarqueeAnimationMode.WhileFocused

    var source by remember(catalogArtist) { mutableStateOf(ArtistPhotoRepository.initialPhoto(catalogArtist)) }
    var artwork by remember(catalogArtist) { mutableStateOf<ArtistArtwork?>(null) }
    var backdrop by remember(artist.browseId.ifBlank { artist.name }) {
        mutableStateOf(source?.let { ArtistBackdropCache.peek(context, it) })
    }
    val beforeArtwork: suspend (String) -> Unit = remember(catalogArtist, context) {
        { requested ->
            val prepared = try { ArtistBackdropCache.restore(context, requested) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            source = requested
            if (prepared != null) backdrop = prepared
        }
    }
    LaunchedEffect(artwork, source, artworkActive) {
        if (!artworkActive) return@LaunchedEffect
        val requested = source
        val prepared = try {
            val decoded = artwork?.takeIf { it.source == requested }
            decoded?.let { ArtistBackdropCache.prepare(context, it) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (prepared != null && source == requested) backdrop = prepared
    }
    val onArtwork: (String, Bitmap?) -> Unit = remember(catalogArtist) {
        { loadedSource, bitmap ->
            source = loadedSource
            ArtistBackdropCache.peek(context, loadedSource)?.let { backdrop = it }
            if (bitmap != null) artwork = ArtistArtwork(loadedSource, bitmap)
        }
    }
    val behindText = backdrop?.textRegion?.let {
        if (colors.isDark) it else Color.White.copy(alpha = ArtistLightFrost).compositeOver(it)
    } ?: if (colors.isDark) ArtistDarkBase else ArtistLightBase
    val dimming = remember(behindText) { artistBackdropDimming(behindText) }
    val glass = remember(backdrop, colors.isDark, dimming) {
        Modifier.artistPhotoGlass(backdrop?.image, colors.isDark, dimming)
    }
    val shadowRadius = with(LocalDensity.current) { 2.dp.toPx() }
    val textShadow = backdrop?.let {
        Shadow(Color.Black.copy(alpha = .84f), blurRadius = shadowRadius)
    }

    Box(modifier.then(glass).testTag("most_listened_artist_card_${artist.name}")) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                ArtistPortrait(artist = catalogArtist, deferEnrichment = true, enrichmentAllowed = portraitsReady,
                    targetSize = artworkSize, modifier = Modifier.size(portraitSize).clip(CircleShape),
                    beforeArtwork = beforeArtwork, onArtwork = onArtwork)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(localizedCatalogText(artist.name),
                        modifier = Modifier.fillMaxWidth().basicMarquee(iterations = Int.MAX_VALUE, animationMode = marqueeMode),
                        style = MaterialTheme.typography.headlineSmall.copy(shadow = textShadow), fontWeight = FontWeight.Bold,
                        color = Color.White, maxLines = 1, softWrap = false)
                    artist.tracks.firstOrNull()?.let { track ->
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.MusicNote, contentDescription = null, tint = Color.White,
                                modifier = Modifier.size(16.dp))
                            Text(localizedCatalogText(track.title), style = MaterialTheme.typography.bodyMedium.copy(shadow = textShadow),
                                color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (onPlayRadio != null) {
                    Surface(onClick = { onPlayRadio(artist) }, shape = CircleShape,
                        color = Color.Transparent, contentColor = colors.onAccentGradient,
                        shadowElevation = ArtistActionElevation,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                            .testTag("artist_radio_play_${artist.name}")) {
                        Row(Modifier.background(radioFill).padding(horizontal = 8.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                            Text(stringResource(R.string.play_radio), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                Surface(onClick = { onOpenArtist(catalogArtist) }, shape = CircleShape,
                    color = if (colors.isDark) Color.Black else Color.White,
                    contentColor = if (colors.isDark) Color.White else Color.Black,
                    shadowElevation = ArtistActionElevation,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("view_artist_${artist.name}")) {
                    Box(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
                        Text(viewArtist, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

/** Only dim a surface when white text would fall below 4.5:1 contrast. */
internal fun artistBackdropDimming(background: Color): Float {
    val maximumLuminance = 1.05f / 4.5f - .05f
    if (background.luminance() <= maximumLuminance) return 0f
    var low = 0f
    var high = 1f
    repeat(8) {
        val middle = (low + high) / 2
        if (Color.Black.copy(alpha = middle).compositeOver(background).luminance() > maximumLuminance) low = middle
        else high = middle
    }
    return high
}

private fun Modifier.artistPhotoGlass(photo: ImageBitmap?, dark: Boolean, dimming: Float): Modifier {
    val edge = Brush.linearGradient(
        0f to Color.White.copy(alpha = .55f),
        .36f to Color.White.copy(alpha = .16f),
        .70f to Color.Black.copy(alpha = if (dark) .16f else .12f),
        1f to Color.White.copy(alpha = .38f)
    )
    return clip(ArtistCardShape).drawWithCache {
        val base = Brush.verticalGradient(
            if (dark) listOf(ArtistDarkBase, Color(0xFF141416))
            else listOf(ArtistLightBase, Color(0xFFC2C5CE))
        )
        val reflection = Brush.verticalGradient(0f to Color.White.copy(alpha = .11f),
            .45f to Color.Transparent)
        val target = IntSize(size.width.roundToInt(), size.height.roundToInt())
        val cropScale = photo?.let { maxOf(size.width / it.width, size.height / it.height) } ?: 0f
        val crop = if (photo != null && cropScale > 0f) IntSize(
            (size.width / cropScale).roundToInt().coerceIn(1, photo.width),
            (size.height / cropScale).roundToInt().coerceIn(1, photo.height)
        ) else IntSize.Zero
        val origin = if (photo == null) IntOffset.Zero else IntOffset(
            (photo.width - crop.width) / 2,
            ((photo.height - crop.height) * .36f).roundToInt()
        )
        onDrawBehind {
            drawRect(base)
            if (photo != null && crop != IntSize.Zero && target.width > 0 && target.height > 0) {
                drawImage(photo, srcOffset = origin, srcSize = crop, dstSize = target, filterQuality = FilterQuality.Low)
                if (!dark) drawRect(Color.White.copy(alpha = ArtistLightFrost))
            } else if (dark) {
                drawRect(reflection)
            }
            if (dimming > 0f) drawRect(Color.Black, alpha = dimming)
        }
    }.border(1.dp, edge, ArtistCardShape)
}
