package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.R
import com.example.assistant.*
import com.example.data.local.ListeningPeriod
import com.example.data.model.MusicTrack
import com.example.data.repository.ListeningSummary
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.bouncyClickable
import com.example.ui.theme.liquidGlassCard
import com.example.ui.util.PulsePoster
import com.example.ui.util.rememberOptimizedImageRequest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.sin

@Composable
internal fun AiPulseEntryCard(onClick: () -> Unit) {
    val colors = LocalAppColors.current
    val shape = RoundedCornerShape(24.dp)
    Row(Modifier.fillMaxWidth()
        .liquidGlassCard(colors, shape = shape, tintAccent = true, highlightAlpha = .25f)
        .pulseGlow()
        .bouncyClickable(targetScaleOnPress = .98f, indication = ripple(), onClick = onClick)
        .testTag("ai_pulse_entry").padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PulseMark(44)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.pulse_title), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold, color = colors.textPrimary)
            Text(stringResource(R.string.pulse_subtitle), style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
            Text(stringResource(R.string.pulse_explore), style = MaterialTheme.typography.labelLarge, color = readablePulseAccent())
        }
        Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, tint = readablePulseAccent(),
            modifier = Modifier.size(18.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiPulseScreen(
    available: Boolean, period: ListeningPeriod, onPeriod: (ListeningPeriod) -> Unit, onClose: () -> Unit,
    facts: PulseFacts?, cachedSummary: ListeningSummary?, localFailed: Boolean, insight: PulseResult<PulseInsight>?,
    onRetryInsight: () -> Unit, mode: PulseMode, onMode: (PulseMode) -> Unit, suggestions: List<PulseSuggestion>,
    discovery: PulseResult<List<PulseSuggestion>>?, discoveryLoading: Boolean, onRefresh: () -> Unit,
    onPlay: (MusicTrack, List<MusicTrack>) -> Unit, onSave: (List<MusicTrack>) -> Unit, onShare: (PulsePoster) -> Unit,
    saving: Boolean, sharing: Boolean, snackbar: SnackbarHostState, scroll: LazyListState, handleBack: Boolean = true
) {
    BackHandler(enabled = handleBack, onBack = onClose)
    val colors = LocalAppColors.current
    val entrance = remember { MutableTransitionState(false).apply { targetState = true } }
    Surface(Modifier.fillMaxSize().testTag("ai_pulse_page"), color = colors.scaffoldBackground) {
        AnimatedVisibility(visibleState = entrance,
            enter = fadeIn(tween(200)) + slideInVertically(tween(240)) { it / 34 }) {
            Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentAlignment = Alignment.TopCenter) {
                Column(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        PulseMark(38)
                        Text(stringResource(R.string.pulse_title), Modifier.weight(1f), color = colors.textPrimary,
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        IconButton(onClick = onClose, modifier = Modifier.testTag("ai_pulse_close")) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.ai_tools_close), tint = colors.textSecondary)
                        }
                    }
                    if (!available) {
                        PulseBody(stringResource(R.string.pulse_disconnected), Modifier.padding(20.dp))
                    } else {
                        val writing = (insight as? PulseResult.Ready)?.value
                        val queue = remember(suggestions) { suggestions.map(PulseSuggestion::track) }
                        LazyColumn(state = scroll, modifier = Modifier.fillMaxSize().testTag("ai_pulse_scroll"),
                            contentPadding = PaddingValues(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 170.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            item("pulse_period") {
                                FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    ListeningPeriod.entries.forEach { option ->
                                        FilterChip(selected = period == option, onClick = { onPeriod(option) },
                                            label = { Text(option.label) },
                                            modifier = Modifier.testTag("pulse_period_${option.name}"))
                                    }
                                }
                            }
                            item("pulse_highlights") {
                                PulseHighlights(period, facts, cachedSummary, localFailed, insight, writing,
                                    onRetryInsight, onShare, sharing)
                            }
                            if (facts?.hasHistory == true) {
                                item("pulse_dna") { SonicDna(facts, period, writing?.identity, onShare, sharing) }
                                item("pulse_evolution") { TasteEvolution(facts, writing?.evolution) }
                            }
                            item("pulse_discovery_modes") {
                                PulseCard {
                                    PulseHeading(stringResource(R.string.pulse_discovery))
                                    FlowRow(Modifier.fillMaxWidth().selectableGroup(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        PulseMode.entries.forEach { option ->
                                            FilterChip(selected = mode == option, onClick = { onMode(option) },
                                                label = { Text(option.title) },
                                                modifier = Modifier.testTag("pulse_mode_${option.name}"))
                                        }
                                    }
                                    PulseBody(mode.description)
                                    if (queue.isNotEmpty()) {
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(onClick = { onPlay(queue.first(), queue) },
                                                modifier = Modifier.testTag("pulse_play_all")) {
                                                Text(stringResource(R.string.pulse_play_all))
                                            }
                                            OutlinedButton(onClick = { val ordered = queue.shuffled(); onPlay(ordered.first(), ordered) },
                                                modifier = Modifier.testTag("pulse_shuffle")) {
                                                Text(stringResource(R.string.pulse_shuffle))
                                            }
                                            OutlinedButton(onClick = { onSave(queue) }, enabled = !saving,
                                                modifier = Modifier.testTag("pulse_save")) {
                                                Text(stringResource(R.string.pulse_save))
                                            }
                                        }
                                    }
                                    when {
                                        discoveryLoading -> PulseLoading(stringResource(R.string.pulse_finding))
                                        discovery == PulseResult.Unavailable -> PulseBody(stringResource(R.string.pulse_discovery_error))
                                        discovery == PulseResult.Empty -> PulseBody(stringResource(
                                            if (mode == PulseMode.REDISCOVER) R.string.pulse_no_older else R.string.pulse_no_matches))
                                    }
                                    TextButton(onClick = onRefresh, enabled = !discoveryLoading,
                                        modifier = Modifier.testTag("pulse_refresh")) {
                                        Text(stringResource(R.string.pulse_refresh))
                                    }
                                }
                            }
                            items(suggestions, key = { "pulse_track_${it.track.id}" }) { suggestion ->
                                PulseTrack(suggestion) { onPlay(suggestion.track, queue) }
                            }
                        }
                    }
                }
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 112.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PulseHighlights(period: ListeningPeriod, facts: PulseFacts?, cachedSummary: ListeningSummary?,
    failed: Boolean, status: PulseResult<PulseInsight>?, writing: PulseInsight?, onRetry: () -> Unit,
    onShare: (PulsePoster) -> Unit, sharing: Boolean) {
    var expanded by rememberSaveable(period) { mutableStateOf(false) }
    val summary = facts?.summary ?: cachedSummary
    val title = stringResource(when (period) {
        ListeningPeriod.WEEKLY -> R.string.pulse_week
        ListeningPeriod.MONTHLY -> R.string.pulse_month
        ListeningPeriod.YEARLY -> R.string.pulse_year
        ListeningPeriod.LIFETIME -> R.string.pulse_lifetime
    })
    val headline = writing?.headline ?: if (facts?.hasHistory == false) stringResource(R.string.pulse_no_history)
        else stringResource(R.string.pulse_local_headline)
    val details = writing?.summary ?: summary?.artists?.firstOrNull()?.artist?.let {
        stringResource(R.string.pulse_top_artist, it)
    }
    PulseCard(featured = true) {
        Text(title, color = readablePulseAccent(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        PulseHeading(headline, large = true)
        details?.let { PulseBody(it) }
        if (summary != null && (summary.plays > 0 || summary.millis > 0)) {
            val duration = listeningTime(summary.millis)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PulseStat(duration.first, duration.second)
                PulseStat(summary.songCount.toString(), stringResource(R.string.pulse_recordings))
                PulseStat(summary.artistCount.toString(), stringResource(R.string.pulse_artists))
            }
            if (facts != null) {
                TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("pulse_expand_facts")) {
                    Text(stringResource(if (expanded) R.string.pulse_hide_facts else R.string.pulse_show_facts))
                }
                AnimatedVisibility(expanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PulseBody(stringResource(R.string.pulse_repeats, facts.repeatPlays, summary.plays))
                        facts.completionPercent?.let {
                            PulseBody(stringResource(R.string.pulse_completion, facts.measuredPlays, it, facts.skipPercent ?: 0))
                        }
                    }
                }
                val section = title
                val text = details ?: stringResource(R.string.pulse_show_facts)
                val posterFacts = listOf("${duration.first} ${duration.second}",
                    stringResource(R.string.pulse_repeats, facts.repeatPlays, summary.plays),
                    stringResource(R.string.pulse_artist_total, summary.artistCount))
                PulseShareButton(stringResource(R.string.pulse_share_highlights), enabled = !sharing) {
                    onShare(PulsePoster(section, headline, text, posterFacts))
                }
            }
        }
        when {
            failed || status == PulseResult.Unavailable -> {
                PulseBody(stringResource(if (failed) R.string.pulse_stats_error else R.string.pulse_insight_error))
                TextButton(onClick = onRetry, modifier = Modifier.testTag("pulse_retry_insight")) {
                    Text(stringResource(R.string.pulse_retry))
                }
            }
            facts == null -> PulseLoading(stringResource(R.string.pulse_loading_stats), skeleton = cachedSummary == null)
            facts.canInterpret && status == null -> PulseLoading(stringResource(R.string.pulse_loading_insight))
            facts.hasHistory && !facts.canInterpret -> PulseBody(stringResource(R.string.pulse_more_listening))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SonicDna(facts: PulseFacts, period: ListeningPeriod, explanation: String?,
    onShare: (PulsePoster) -> Unit, sharing: Boolean) {
    var selected by rememberSaveable(period) { mutableStateOf<String?>(null) }
    val total = facts.genres.sumOf { it.millis }.coerceAtLeast(1L)
    val section = stringResource(R.string.pulse_dna)
    PulseCard(featured = true) {
        Text(section, color = readablePulseAccent(), style = MaterialTheme.typography.labelLarge)
        PulseHeading(facts.identity.title, large = true)
        PulseBody(explanation ?: facts.identity.description)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PulseStat(facts.summary.artistCount.toString(), stringResource(R.string.pulse_artists))
            PulseStat(facts.repeatPlays.toString(), stringResource(R.string.pulse_repeat_label))
        }
        if (facts.genres.isEmpty()) {
            PulseBody(stringResource(R.string.pulse_no_genres))
        } else {
            PulseBody(stringResource(R.string.pulse_genre_distribution, facts.taggedPlays))
            facts.genres.take(5).forEach { genre ->
                val share = genre.millis.toFloat() / total.toFloat()
                val proportion = (share * 100).toInt()
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .bouncyClickable(targetScaleOnPress = .99f, indication = ripple()) {
                        selected = if (selected == genre.name) null else genre.name
                    }.padding(vertical = 4.dp)) {
                    PulseBar(genre.name, "$proportion%", share)
                    if (selected == genre.name) {
                        val duration = listeningTime(genre.millis)
                        PulseBody(stringResource(R.string.pulse_genre_detail, duration.first, duration.second))
                    }
                }
            }
        }
        val posterFacts = listOf(stringResource(R.string.pulse_artist_total, facts.summary.artistCount),
            stringResource(R.string.pulse_repeats, facts.repeatPlays, facts.summary.plays)) +
            facts.genres.firstOrNull()?.name?.let { listOf(it) }.orEmpty()
        PulseShareButton(stringResource(R.string.pulse_share_dna), enabled = !sharing) {
            onShare(PulsePoster(section, facts.identity.title, explanation ?: facts.identity.description, posterFacts))
        }
    }
}

@Composable
private fun TasteEvolution(facts: PulseFacts, explanation: String?) {
    PulseCard {
        PulseHeading(stringResource(R.string.pulse_evolution))
        val change = facts.evolution
        if (change == null) {
            PulseBody(stringResource(R.string.pulse_no_comparison))
        } else {
            val peak = maxOf(change.currentMillis, change.previousMillis, 1)
            val locale = LocalConfiguration.current.locales[0]
            val dateFormat = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
            fun label(window: com.example.data.repository.PulseWindow) =
                "${LocalDate.parse(window.start).format(dateFormat)} – ${LocalDate.parse(window.end).minusDays(1).format(dateFormat)}"
            val older = listeningTime(change.previousMillis)
            val recent = listeningTime(change.currentMillis)
            PulseBar(label(change.before), "${older.first} ${older.second}", change.previousMillis.toFloat() / peak)
            PulseBar(label(change.now), "${recent.first} ${recent.second}", change.currentMillis.toFloat() / peak)
            PulseBody(stringResource(R.string.pulse_artist_change, change.previousArtists, change.currentArtists))
            if (change.firstHeard.isNotEmpty()) PulseBody(stringResource(R.string.pulse_first_heard, change.firstHeard.joinToString()))
            if (change.returning.isNotEmpty()) PulseBody(stringResource(R.string.pulse_returning, change.returning.joinToString()))
            if (change.previousGenre != null && change.currentGenre != null) {
                PulseBody(stringResource(R.string.pulse_genre_change, change.previousGenre, change.currentGenre))
            }
            explanation?.let { PulseBody(it) }
        }
    }
}

@Composable
private fun PulseTrack(suggestion: PulseSuggestion, onPlay: () -> Unit) {
    val colors = LocalAppColors.current
    val track = suggestion.track
    Row(Modifier.fillMaxWidth().liquidGlassCard(colors, elevation = 1.dp)
        .bouncyClickable(targetScaleOnPress = .985f, indication = ripple(), onClick = onPlay)
        .testTag("pulse_track_${track.id}").padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(54.dp).clip(RoundedCornerShape(10.dp)).background(colors.cardBackgroundElevated),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = colors.textMuted)
            if (track.coverUrl.isNotBlank()) AsyncImage(rememberOptimizedImageRequest(track, crossfadeEnabled = false),
                contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Column(Modifier.weight(1f)) {
            Text(track.title, color = colors.textPrimary, style = MaterialTheme.typography.titleSmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            PulseBody(track.artist)
            PulseBody(suggestion.reason, Modifier.padding(top = 4.dp))
        }
        Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.pulse_play_track), tint = readablePulseAccent())
    }
}

@Composable
private fun PulseCard(featured: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalAppColors.current
    Column(Modifier.fillMaxWidth().liquidGlassCard(colors, shape = RoundedCornerShape(24.dp), elevation = 2.dp,
        tintAccent = featured).then(if (featured) Modifier.pulseGlow() else Modifier).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp), content = content)
}

@Composable
private fun PulseMark(size: Int) {
    val accent = readablePulseAccent()
    Box(Modifier.size(size.dp).clip(CircleShape).background(accent.copy(alpha = .15f)),
        contentAlignment = Alignment.Center) {
        Icon(if (size > 40) Icons.Rounded.AutoAwesome else Icons.Rounded.GraphicEq, null,
            Modifier.size((size * .55f).dp), tint = accent)
    }
}

@Composable
private fun Modifier.pulseGlow(): Modifier {
    val colors = LocalAppColors.current
    val accent = colors.primaryAccent
    return drawWithCache {
        val glow = Brush.radialGradient(listOf(accent.copy(alpha = if (colors.isDark) .23f else .16f), Color.Transparent),
            center = Offset(size.width * .9f, 0f), radius = size.width * .65f)
        onDrawBehind {
            drawRect(glow)
            val start = size.width * .69f
            val end = size.width * .97f
            for (index in 0..18) {
                val x = start + (end - start) * index / 18f
                val height = (4f + 14f * kotlin.math.abs(sin(index * .63f))).dp.toPx()
                val mid = 22.dp.toPx()
                drawLine(accent.copy(alpha = .23f), Offset(x, mid - height / 2), Offset(x, mid + height / 2),
                    strokeWidth = 1.dp.toPx(), cap = StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun readablePulseAccent(): Color {
    val colors = LocalAppColors.current
    val background = colors.cardBackground
    return remember(colors) {
        val tint = colors.primaryAccent.copy(alpha = .22f).compositeOver(background)
        LiquidGlass.contrastColor(colors.primaryAccent, listOf(background, tint),
            if (colors.highContrastTypography) 7f else 4.5f)
    }
}

@Composable
private fun PulseHeading(text: String, large: Boolean = false) {
    Text(text, color = LocalAppColors.current.textPrimary, fontWeight = FontWeight.Bold,
        style = if (large) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge)
}

@Composable
private fun PulseBody(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = LocalAppColors.current.textSecondary, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun PulseStat(value: String, label: String) {
    Column(Modifier.clip(RoundedCornerShape(12.dp)).background(LocalAppColors.current.cardBackgroundElevated)
        .padding(horizontal = 10.dp, vertical = 7.dp)) {
        Text(value, color = LocalAppColors.current.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        PulseBody(label)
    }
}

@Composable
private fun PulseBar(label: String, value: String, ratio: Float) {
    val colors = LocalAppColors.current
    val accent = readablePulseAccent()
    val fraction = ratio.coerceIn(0f, 1f)
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    val rendered by animateFloatAsState(if (shown) fraction else 0f, tween(380), label = "pulse_chart")
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PulseBody(label, Modifier.weight(1f))
            PulseBody(value)
        }
        Canvas(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 5.dp).height(6.dp)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) }) {
            val middle = size.height / 2
            val radius = middle
            val left = Offset(radius, middle)
            val right = size.width - radius
            if (right >= radius) {
                drawLine(colors.textMuted.copy(alpha = .22f), left, Offset(right, middle), size.height, StrokeCap.Round)
                if (rendered > 0f) drawLine(accent, left, Offset(radius + (right - radius) * rendered, middle),
                    size.height, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun PulseLoading(label: String, skeleton: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        PulseBody(label)
        if (skeleton) {
            val fill = LocalAppColors.current.textMuted.copy(alpha = .14f)
            Box(Modifier.fillMaxWidth(.75f).height(9.dp).clip(CircleShape).background(fill))
            Box(Modifier.fillMaxWidth(.50f).height(9.dp).clip(CircleShape).background(fill))
        } else LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
private fun PulseShareButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled) {
        Icon(Icons.Rounded.Share, null, Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(label)
    }
}
