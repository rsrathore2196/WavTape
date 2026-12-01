package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.recommendation.MoodRadio
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun MoodRadioShelf(listState: LazyListState, inset: Dp, startingMood: MoodRadio?, failed: Boolean,
    titleColor: Color, secondaryColor: Color, onPlay: (MoodRadio) -> Unit,
    onWarm: (suspend (List<MoodRadio>) -> Unit)? = null) {
    val warm by rememberUpdatedState(onWarm)
    LaunchedEffect(listState, onWarm != null, startingMood) {
        if (warm == null || startingMood != null) return@LaunchedEffect
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.mapNotNull { MoodRadio.entries.getOrNull(it.index) }.take(3)
        }.distinctUntilChanged().collectLatest { moods ->
            if (moods.isNotEmpty()) {
                delay(500L)
                warm?.invoke(moods)
            }
        }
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
            items(MoodRadio.entries, key = { it.name }) { mood ->
                MoodRadioCard(mood, startingMood == mood) { onPlay(mood) }
            }
        }
        if (failed) {
            Text(stringResource(R.string.mood_radio_empty), color = secondaryColor, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = inset, vertical = 8.dp))
        }
    }
}

private val MoodShape = RoundedCornerShape(20.dp)
private val MoodEmblemShape = RoundedCornerShape(25.dp)

@Composable
private fun MoodRadioCard(mood: MoodRadio, loading: Boolean, onClick: () -> Unit) {
    val visual = remember(mood) { mood.visual() }
    val loadingLabel = stringResource(R.string.mood_radio_loading)
    Box(Modifier.size(HomeSquareCardSize).clip(MoodShape).background(visual.gradient)
        .drawWithCache {
            val sheen = Brush.radialGradient(listOf(Color.White.copy(alpha = .56f), Color.White.copy(alpha = .14f), Color.Transparent),
                center = Offset(size.width * .16f, -size.height * .16f), radius = size.width * .88f)
            val glow = Brush.radialGradient(listOf(visual.highlight.copy(alpha = .62f), Color.Transparent),
                center = Offset(size.width * .94f, size.height * .72f), radius = size.width * .80f)
            val contrast = Brush.verticalGradient(.48f to Color.Transparent, 1f to Color.Black.copy(alpha = .42f))
            val orbit = Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = .27f), Color.Transparent))
            val phase = 17f * (mood.ordinal % 6)
            val center = Offset(size.width * .5f, size.height * .44f)
            onDrawBehind {
                drawRect(glow)
                drawRect(sheen)
                drawRect(contrast)
                for (index in 0..1) {
                    val radius = size.width * (.38f + index * .085f)
                    drawArc(orbit, 10f + phase + index * 145f, 158f, useCenter = false,
                        topLeft = center - Offset(radius, radius), size = Size(radius * 2, radius * 2),
                        style = Stroke((1.15f - index * .30f).dp.toPx(), cap = StrokeCap.Round))
                }
                drawCircle(Color.White.copy(alpha = .65f), 1.5.dp.toPx(), center + Offset(-size.width * .38f, -size.height * .12f))
                drawCircle(visual.highlight.copy(alpha = .9f), 2.dp.toPx(), center + Offset(size.width * .35f, size.height * .15f))
            }
        }
        .border(1.dp, Brush.linearGradient(listOf(Color.White.copy(alpha = .65f), Color.White.copy(alpha = .10f),
            visual.highlight.copy(alpha = .65f))), MoodShape)
        .clickable(enabled = !loading, role = Role.Button, onClick = onClick)
        .semantics { if (loading) stateDescription = loadingLabel }
        .testTag("mood_radio_${mood.name.lowercase(java.util.Locale.ROOT)}")) {
        val rim = Brush.linearGradient(listOf(Color.White.copy(alpha = .72f), Color.White.copy(alpha = .10f),
            Color.White.copy(alpha = .32f)))
        Box(Modifier.align(Alignment.Center).padding(bottom = 16.dp).size(80.dp)
            .shadow(9.dp, MoodEmblemShape).clip(MoodEmblemShape)
            .background(Brush.linearGradient(listOf(Color.White.copy(alpha = .32f), Color.White.copy(alpha = .10f),
                Color.Black.copy(alpha = .12f))))
            .border(1.dp, rim, MoodEmblemShape), contentAlignment = Alignment.Center) {
            if (loading) {
                CircularProgressIndicator(Modifier.size(38.dp), color = Color.White, strokeWidth = 3.dp)
            } else {
                Icon(visual.icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(54.dp)
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithCache {
                        val glaze = Brush.verticalGradient(listOf(Color.White, Color.White, lerp(visual.highlight, Color.White, .70f)))
                        onDrawWithContent {
                            drawContent()
                            drawRect(glaze, blendMode = BlendMode.SrcIn)
                        }
                    })
            }
        }
        Text(stringResource(mood.titleRes), color = Color.White,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold,
                shadow = Shadow(Color.Black.copy(alpha = .36f), Offset(0f, 1f), 5f)),
            textAlign = TextAlign.Center, maxLines = 2,
            modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 8.dp, vertical = 14.dp))
    }
}

private data class MoodVisual(val gradient: Brush, val highlight: Color, val icon: ImageVector)

private fun moodVisual(top: Long, bottom: Long, icon: ImageVector) =
    MoodVisual(Brush.linearGradient(listOf(Color(top), Color(bottom))), Color(top), icon)

private fun MoodRadio.visual(): MoodVisual = when (this) {
    MoodRadio.LOVE -> moodVisual(0xFFF44587, 0xFF760449, Icons.Rounded.Favorite)
    MoodRadio.ENERGETIC -> moodVisual(0xFFFFA625, 0xFFA93106, Icons.Rounded.Bolt)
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
