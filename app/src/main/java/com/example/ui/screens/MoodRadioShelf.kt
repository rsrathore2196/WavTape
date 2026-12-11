package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Celebration
import androidx.compose.material.icons.rounded.Coffee
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Spa
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.recommendation.MoodRadio
import com.example.ui.theme.LocalAppColors
import com.example.ui.util.rememberOptimizedImageRequest

@Composable
internal fun MoodRadioShelf(listState: LazyListState, inset: Dp, startingMood: MoodRadio?, failed: Boolean,
    titleColor: Color, secondaryColor: Color, onPlay: (MoodRadio) -> Unit,
    artwork: Map<MoodRadio, List<String>> = emptyMap(),
    onDemand: (List<MoodRadio>) -> Unit = {}) {
    val active = com.example.ui.util.LocalArtworkRequestsActive.current
    val currentDemand = androidx.compose.runtime.rememberUpdatedState(onDemand)
    PrefetchHomeArtwork(listState, MoodRadio.entries.size) { index ->
        moodHomeArt(artwork[MoodRadio.entries[index]].orEmpty())
    }
    androidx.compose.runtime.LaunchedEffect(listState, active) {
        if (!active) return@LaunchedEffect
        try {
            androidx.compose.runtime.snapshotFlow {
                run {
                    val visible = listState.layoutInfo.visibleItemsInfo
                    if (visible.isEmpty()) emptyList() else {
                        val next = upcomingHomeArtworkIndex(visible.first().index, visible.last().index,
                            listState.lastScrolledBackward, MoodRadio.entries.size)
                        (visible.map { it.index } + listOfNotNull(next)).mapNotNull(MoodRadio.entries::getOrNull)
                    }
                }
            }.collect { currentDemand.value(it) }
        } finally { currentDemand.value(emptyList()) }
    }
    Column(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 10.dp).testTag("home_mood_radio")) {
        Column(Modifier.padding(start = inset, end = inset, bottom = 10.dp)) {
            Text(stringResource(R.string.mood_radio_title), style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold, color = titleColor)
            Text(stringResource(R.string.mood_radio_subtitle), style = MaterialTheme.typography.bodySmall,
                color = secondaryColor)
        }
        LazyRow(state = listState, contentPadding = PaddingValues(horizontal = inset),
            horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.testTag("mood_radio_row")) {
            itemsIndexed(MoodRadio.entries, key = { _, mood -> mood.name }) { _, mood ->
                VisibleItemArtwork(listState, mood.name) {
                    MoodRadioCard(mood, artwork[mood].orEmpty(), startingMood == mood) { onPlay(mood) }
                }
            }
        }
        if (failed) {
            Text(stringResource(R.string.mood_radio_empty), color = secondaryColor, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = inset, vertical = 8.dp))
        }
    }
}

private val MoodShape = RoundedCornerShape(19.dp)
private val MoodArtworkHeight = 109.dp
private val MoodArtworkShape = RoundedCornerShape(13.dp)
private val MoodCoverShape = RoundedCornerShape(6.dp)
private val MoodEmblemShape = RoundedCornerShape(12.dp)
private val MoodHeartShape = GenericShape { size, _ ->
    val w = size.width
    val h = size.height
    moveTo(w * .5f, h * .96f)
    cubicTo(w * .25f, h * .79f, 0f, h * .57f, 0f, h * .33f)
    cubicTo(0f, h * .06f, w * .29f, -h * .03f, w * .5f, h * .19f)
    cubicTo(w * .71f, -h * .03f, w, h * .06f, w, h * .33f)
    cubicTo(w, h * .57f, w * .75f, h * .79f, w * .5f, h * .96f)
    close()
}

@Composable
private fun MoodRadioCard(mood: MoodRadio, covers: List<String>, loading: Boolean, onClick: () -> Unit) {
    val visual = remember(mood) { mood.visual() }
    val colors = LocalAppColors.current
    val loadingLabel = stringResource(R.string.mood_radio_loading)
    val tag = "mood_radio_${mood.name.lowercase(java.util.Locale.ROOT)}"
    val shell = Brush.verticalGradient(
        0f to Color.White.copy(alpha = if (colors.isDark) .12f else .24f),
        .68f to Color.White.copy(alpha = if (colors.isDark) .025f else .06f),
        1f to Color.Transparent
    )
    val rim = Brush.linearGradient(listOf(Color.White.copy(alpha = if (colors.isDark) .58f else .85f),
        visual.highlight.copy(alpha = .30f), colors.textMuted.copy(alpha = .22f)))

    Box(Modifier.size(HomeSquareCardSize).clip(MoodShape).background(shell).border(1.dp, rim, MoodShape)
        .clickable(enabled = !loading, role = Role.Button, onClick = onClick)
        .semantics { if (loading) stateDescription = loadingLabel }
        .testTag(tag).padding(6.dp)) {
        Column(Modifier.fillMaxSize().clip(MoodArtworkShape).background(visual.gradient)
            .drawWithCache {
                val center = Offset(size.width * .62f, MoodArtworkHeight.toPx() * .47f)
                val glow = Brush.radialGradient(listOf(visual.highlight, Color.Transparent), center, size.width * .53f)
                val shadow = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .52f)))
                val arc = Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = .51f), Color.Transparent))
                onDrawBehind {
                    drawRect(glow)
                    for (index in 0..3) {
                        val radius = size.width * (.27f + index * .085f)
                        drawArc(arc, -145f + index * 12f, 287f, useCenter = false,
                            topLeft = center - Offset(radius, radius), size = Size(radius * 2, radius * 2),
                            style = Stroke((if (index == 0) 1.6f else .7f).dp.toPx()))
                    }
                    drawRect(shadow)
                }
            }.testTag("${tag}_color")) {
            Box(Modifier.fillMaxWidth().height(MoodArtworkHeight).testTag("${tag}_artwork")) {
                if (covers.isEmpty()) {
                    Icon(visual.icon, null, Modifier.align(Alignment.Center).size(52.dp), tint = Color.White.copy(alpha = .73f))
                } else {
                    covers.getOrNull(1)?.let { MoodCover(it, false, Modifier.align(Alignment.Center).offset(x = (-29).dp, y = 4.dp).rotate(-15f), "${tag}_cover_1") }
                    covers.getOrNull(2)?.let { MoodCover(it, false, Modifier.align(Alignment.Center).offset(x = 31.dp, y = 4.dp).rotate(15f), "${tag}_cover_2") }
                    MoodCover(covers.first(), true, Modifier.align(Alignment.Center).offset(y = (-2).dp).rotate(5f), "${tag}_cover_0")
                }
                if (covers.isNotEmpty() || loading) {
                    val emblemShape = if (mood == MoodRadio.LOVE && !loading) MoodHeartShape else MoodEmblemShape
                    val emblemWidth = if (mood == MoodRadio.ENERGETIC && !loading) 45.dp else 36.dp
                    Box(Modifier.align(Alignment.BottomEnd).padding(end = 7.dp, bottom = 6.dp).size(emblemWidth, 36.dp)
                        .shadow(4.dp, emblemShape).clip(emblemShape)
                        .background(Brush.linearGradient(listOf(lerp(visual.highlight, Color.White, .36f),
                            lerp(visual.highlight, Color.Black, .66f))))
                        .border(1.dp, Brush.linearGradient(listOf(Color.White.copy(alpha = .75f), Color.White.copy(alpha = .15f))), emblemShape)
                        .testTag("${tag}_emblem"),
                        contentAlignment = Alignment.Center) {
                        if (loading) CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                        else Icon(visual.icon, null, Modifier.size(21.dp), tint = Color.White)
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                Text(stringResource(mood.titleRes), color = Color.White,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun moodCoverSize(lead: Boolean) = if (lead) 77.dp else 64.dp

internal fun moodCoverDecodeSize(density: Density, lead: Boolean): IntSize {
    val pixels = with(density) { moodCoverSize(lead).roundToPx().coerceAtLeast(1) }
    return IntSize(pixels, pixels)
}

@Composable
private fun MoodCover(url: String, lead: Boolean, modifier: Modifier, tag: String) {
    val decodeSize = moodCoverDecodeSize(LocalDensity.current, lead)
    AsyncImage(model = rememberOptimizedImageRequest(url, targetSize = 192, decodeSize = decodeSize,
        requireSquareSongArtwork = true), contentDescription = null,
        contentScale = ContentScale.Crop, modifier = modifier.size(moodCoverSize(lead)).shadow(4.dp, MoodCoverShape)
            .clip(MoodCoverShape).background(Color.Black.copy(alpha = .30f))
            .border(1.dp, Color.White.copy(alpha = .24f), MoodCoverShape).testTag(tag))
}

private data class MoodVisual(val gradient: Brush, val highlight: Color, val icon: ImageVector)

private fun moodVisual(top: Long, bottom: Long, icon: ImageVector) =
    MoodVisual(Brush.linearGradient(listOf(Color(top), Color(bottom))), Color(top), icon)

private fun MoodRadio.visual(): MoodVisual = when (this) {
    MoodRadio.LOVE -> moodVisual(0xFFF44587, 0xFF760449, Icons.Rounded.Favorite)
    MoodRadio.ENERGETIC -> moodVisual(0xFFFFA625, 0xFFA93106, Icons.Rounded.GraphicEq)
    MoodRadio.SAD -> moodVisual(0xFF547DFA, 0xFF242269, Icons.Rounded.WaterDrop)
    MoodRadio.CHEERFUL -> moodVisual(0xFF5DCC7A, 0xFF11734F, Icons.Rounded.WbSunny)
    MoodRadio.RELAXED -> moodVisual(0xFF23C6AA, 0xFF075960, Icons.Rounded.Spa)
    MoodRadio.FOCUSED -> moodVisual(0xFF249BF1, 0xFF134387, Icons.Rounded.Headphones)
    MoodRadio.LONG_DRIVE -> moodVisual(0xFFFF7654, 0xFF8E294D, Icons.Rounded.DirectionsCar)
    MoodRadio.CHILLING -> moodVisual(0xFFB980FA, 0xFF55338A, Icons.Rounded.Coffee)
    MoodRadio.SLEEP -> moodVisual(0xFF7865EC, 0xFF282263, Icons.Rounded.Bedtime)
    MoodRadio.FITNESS -> moodVisual(0xFFF64F49, 0xFF920D32, Icons.Rounded.FitnessCenter)
    MoodRadio.PARTY -> moodVisual(0xFFE258ED, 0xFF6A179B, Icons.Rounded.Celebration)
    MoodRadio.WEEKEND_VIBE -> moodVisual(0xFF34BAF2, 0xFF18517D, Icons.Rounded.Waves)
}
