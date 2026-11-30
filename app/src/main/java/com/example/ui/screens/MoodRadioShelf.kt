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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.recommendation.MoodRadio

@Composable
internal fun MoodRadioShelf(listState: LazyListState, inset: Dp, startingMood: MoodRadio?, failed: Boolean,
    titleColor: Color, secondaryColor: Color, onPlay: (MoodRadio) -> Unit) {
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

private val MoodShape = RoundedCornerShape(18.dp)

@Composable
private fun MoodRadioCard(mood: MoodRadio, loading: Boolean, onClick: () -> Unit) {
    val visual = remember(mood) { mood.visual() }
    val loadingLabel = stringResource(R.string.mood_radio_loading)
    Box(Modifier.size(116.dp).clip(MoodShape).background(visual.gradient)
        .border(1.dp, Color.White.copy(alpha = .18f), MoodShape)
        .clickable(enabled = !loading, role = Role.Button, onClick = onClick)
        .semantics { if (loading) stateDescription = loadingLabel }
        .testTag("mood_radio_${mood.name.lowercase(java.util.Locale.ROOT)}")) {
        if (loading) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp), color = Color.White, strokeWidth = 2.dp)
        } else {
            Icon(visual.icon, contentDescription = null, tint = Color.White,
                modifier = Modifier.align(Alignment.Center).size(29.dp))
        }
        Text(stringResource(mood.titleRes), color = Color.White,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            textAlign = TextAlign.Center, maxLines = 2,
            modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 4.dp, vertical = 9.dp))
    }
}

private data class MoodVisual(val gradient: Brush, val icon: ImageVector)

private fun moodVisual(top: Long, bottom: Long, icon: ImageVector) =
    MoodVisual(Brush.linearGradient(listOf(Color(top), Color(bottom))), icon)

private fun MoodRadio.visual(): MoodVisual = when (this) {
    MoodRadio.LOVE -> moodVisual(0xFFBE346C, 0xFF78164D, Icons.Rounded.Favorite)
    MoodRadio.ENERGETIC -> moodVisual(0xFFBC6310, 0xFF8E310D, Icons.Rounded.Bolt)
    MoodRadio.SAD -> moodVisual(0xFF526DBC, 0xFF333C78, Icons.Rounded.WaterDrop)
    MoodRadio.CHEERFUL -> moodVisual(0xFF388658, 0xFF1F5B39, Icons.Rounded.WbSunny)
    MoodRadio.RELAXED -> moodVisual(0xFF208885, 0xFF175359, Icons.Rounded.Spa)
    MoodRadio.FOCUSED -> moodVisual(0xFF156C9D, 0xFF163C72, Icons.Rounded.Headphones)
    MoodRadio.LONG_DRIVE -> moodVisual(0xFFAF5138, 0xFF713743, Icons.Rounded.DirectionsCar)
    MoodRadio.CHILLING -> moodVisual(0xFF825EB2, 0xFF4F3A81, Icons.Rounded.Coffee)
    MoodRadio.SLEEP -> moodVisual(0xFF4F4D9B, 0xFF272653, Icons.Rounded.Bedtime)
    MoodRadio.FITNESS -> moodVisual(0xFFB54133, 0xFF81202A, Icons.Rounded.FitnessCenter)
    MoodRadio.PARTY -> moodVisual(0xFFA447A7, 0xFF622591, Icons.Rounded.Celebration)
    MoodRadio.WEEKEND_VIBE -> moodVisual(0xFF417DA4, 0xFF315780, Icons.Rounded.Waves)
}
