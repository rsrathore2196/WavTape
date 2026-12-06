package com.example.ui.screens

import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.repository.ArtistPhotoRepository
import com.example.data.repository.CatalogArtist
import com.example.performance.AppDispatchers
import com.example.performance.BackgroundWorkCoordinator
import com.example.ui.components.ArtistPortrait
import com.example.ui.components.LocalVisualEffectsActive
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.onAccentGradient
import com.example.ui.util.LocalArtworkRequestsActive
import com.example.ui.util.blurredPopupPixels
import com.example.ui.util.localizedCatalogText
import com.example.ui.util.samplePlayerArtwork
import com.example.ui.viewmodel.MostListenedArtist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val ArtistCardShape = RoundedCornerShape(28.dp)
private val ArtistActionElevation = 5.dp
private const val ArtistBackdropEdge = 64

private data class ArtistArtwork(val source: String, val bitmap: Bitmap)

private object ArtistBackdrops {
    // A texture occupies at most 16 KiB. The cache never holds the source portrait.
    private val cache = LruCache<String, ImageBitmap>(48)
    private val preparation = Mutex()

    fun cached(source: String): ImageBitmap? = cache.get(source)

    suspend fun get(artwork: ArtistArtwork): ImageBitmap? = cached(artwork.source)
        ?: BackgroundWorkCoordinator.optionalProcessing(awaitFrameQuiet = false) {
            withContext(AppDispatchers.CpuBounded) {
                preparation.withLock {
                    cached(artwork.source) ?: prepare(artwork.bitmap)?.also { cache.put(artwork.source, it) }
                }
            }
        }

    private fun prepare(bitmap: Bitmap): ImageBitmap? {
        if (bitmap.isRecycled || Build.VERSION.SDK_INT >= 26 && bitmap.config == Bitmap.Config.HARDWARE) return null
        val ratio = ArtistBackdropEdge.toFloat() / maxOf(bitmap.width, bitmap.height)
        val small = if (ratio >= 1f) bitmap else Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).roundToInt().coerceAtLeast(1),
            (bitmap.height * ratio).roundToInt().coerceAtLeast(1),
            true
        )
        return try {
            val pixels = IntArray(small.width * small.height)
            small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
            if (pixels.none { it ushr 24 != 0 }) return null
            val sample = samplePlayerArtwork(pixels, small.width, small.height)
            Bitmap.createBitmap(sample.blurredPopupPixels(.032f, passes = 2), sample.width, sample.height, Bitmap.Config.ARGB_8888)
                .apply { prepareToDraw() }
                .asImageBitmap()
        } finally {
            if (small !== bitmap) small.recycle()
        }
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
    val colors = LocalAppColors.current
    val radioFill = remember(colors) { colors.accentStops.textFill.brush() }
    val catalogArtist = remember(artist.name) { ArtistPhotoRepository.cachedArtist(artist.name) }
    val portraitSize = 88.dp
    val artworkSize = with(LocalDensity.current) { (portraitSize * 2).roundToPx() }
    val viewArtist = stringResource(R.string.view_artist)
    val artworkActive = LocalArtworkRequestsActive.current
    val marqueeMode = if (LocalVisualEffectsActive.current) MarqueeAnimationMode.Immediately
        else MarqueeAnimationMode.WhileFocused

    var artwork by remember(catalogArtist) { mutableStateOf<ArtistArtwork?>(null) }
    var backdrop by remember(catalogArtist) {
        mutableStateOf(ArtistPhotoRepository.initialPhoto(catalogArtist)?.let(ArtistBackdrops::cached))
    }
    LaunchedEffect(artwork, artworkActive) {
        val decoded = artwork ?: return@LaunchedEffect
        if (artworkActive) {
            backdrop = try { ArtistBackdrops.get(decoded) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        }
    }
    val onArtwork: (String, Bitmap?) -> Unit = remember(catalogArtist) {
        { source, bitmap ->
            if (bitmap == null || artwork?.source != source) {
                backdrop = bitmap?.let { ArtistBackdrops.cached(source) }
            }
            artwork = bitmap?.let { ArtistArtwork(source, it) }
        }
    }
    val glass = remember(backdrop, colors.isDark) { Modifier.artistPhotoGlass(backdrop, colors.isDark) }
    val photoInLightTheme = backdrop != null && !colors.isDark
    val titleColor = if (photoInLightTheme) Color.White else colors.textPrimary
    val subtitleColor = if (photoInLightTheme) Color.White.copy(alpha = .78f) else colors.textSecondary

    Box(modifier.then(glass).testTag("most_listened_artist_card_${artist.name}")) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                ArtistPortrait(artist = catalogArtist, deferEnrichment = true, enrichmentAllowed = portraitsReady,
                    targetSize = artworkSize, modifier = Modifier.size(portraitSize).clip(CircleShape), onArtwork = onArtwork)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(localizedCatalogText(artist.name),
                        modifier = Modifier.fillMaxWidth().basicMarquee(iterations = Int.MAX_VALUE, animationMode = marqueeMode),
                        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                        color = titleColor, maxLines = 1, softWrap = false)
                    artist.tracks.firstOrNull()?.let { track ->
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.MusicNote, contentDescription = null, tint = subtitleColor,
                                modifier = Modifier.size(16.dp))
                            Text(localizedCatalogText(track.title), style = MaterialTheme.typography.bodyMedium,
                                color = subtitleColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                Surface(onClick = { onOpenArtist(ArtistPhotoRepository.cachedArtist(artist.name)) }, shape = CircleShape,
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

private fun Modifier.artistPhotoGlass(photo: ImageBitmap?, dark: Boolean): Modifier {
    val frost = Color(0xFF0D0D0F)
    val edge = Brush.linearGradient(
        0f to Color.White.copy(alpha = .55f),
        .36f to Color.White.copy(alpha = .16f),
        .70f to Color.Black.copy(alpha = if (dark) .16f else .12f),
        1f to Color.White.copy(alpha = .38f)
    )
    return clip(ArtistCardShape).drawWithCache {
        val base = Brush.verticalGradient(
            if (dark) listOf(Color(0xFF2B2B30), Color(0xFF141416))
            else listOf(Color(0xFFD6D8DE), Color(0xFFC2C5CE))
        )
        val depth = Brush.verticalGradient(
            0f to frost.copy(alpha = if (dark) .22f else .12f),
            .44f to frost.copy(alpha = if (dark) .30f else .22f),
            1f to frost.copy(alpha = if (dark) .72f else .63f)
        )
        val readingSurface = Brush.horizontalGradient(
            0f to Color.Transparent,
            .19f to frost.copy(alpha = .14f),
            .31f to frost.copy(alpha = if (dark) .61f else .64f),
            1f to frost.copy(alpha = if (dark) .62f else .66f)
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
                drawRect(depth)
                drawRect(readingSurface)
            }
            if (dark) drawRect(reflection)
        }
    }.border(1.dp, edge, ArtistCardShape)
}
