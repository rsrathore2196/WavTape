package com.example.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.data.model.CollectionPlaybackTarget
import com.example.ui.theme.LocalAppColors

internal data class CollectionPlaybackActions(
    val pendingKey: String? = null, val play: (CollectionPlaybackTarget) -> Unit = {}
)
internal val LocalCollectionPlayback = staticCompositionLocalOf { CollectionPlaybackActions() }

/** A compact visible circle retains the platform's larger minimum touch target. */
@Composable
internal fun CollectionCardPlayButton(
    title: String, onPlay: () -> Unit, modifier: Modifier = Modifier,
    loading: Boolean = false, small: Boolean = false, tag: String = "collection_card_play"
) {
    val colors = LocalAppColors.current
    val foreground = if (colors.isDark) Color.White else Color(0xFF0E1117)
    IconButton(onClick = onPlay, enabled = !loading,
        modifier = modifier.size(if (small) 32.dp else 48.dp).testTag(tag).semantics {
            contentDescription = if (loading) "Preparing $title" else "Play $title"
        }) {
        Box(Modifier.size(if (small) 20.dp else 38.4.dp).headerActionGlass(colors)
            .testTag("${tag}_circle"), contentAlignment = Alignment.Center) {
            if (loading) VisibleCircularProgressIndicator(Modifier.size(if (small) 12.dp else 19.2.dp), foreground, 2.dp)
            else Icon(Icons.Default.PlayArrow, null, Modifier.size(if (small) 14.dp else 24.dp), tint = foreground)
        }
    }
}

@Composable
internal fun CollectionTargetPlayButton(title: String, target: CollectionPlaybackTarget,
    modifier: Modifier = Modifier, small: Boolean = false) {
    val actions = LocalCollectionPlayback.current
    CollectionCardPlayButton(title, { actions.play(target) }, modifier,
        loading = actions.pendingKey == target.key, small = small, tag = "play_collection_${target.key}")
}
