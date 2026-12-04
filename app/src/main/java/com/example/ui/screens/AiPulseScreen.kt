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
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.assistant.*
import com.example.data.local.ListeningPeriod
import com.example.data.model.MusicTrack
import com.example.data.repository.ListeningSummary
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.PresetAccentGradient
import com.example.ui.theme.accentBrush
import com.example.ui.theme.brandGradient
import com.example.ui.theme.clearGlassFrame
import com.example.ui.theme.clearGlassSurfaces
import com.example.ui.theme.brandGradientMask
import com.example.ui.theme.rememberBrandGradient
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.bouncyClickable
import com.example.ui.theme.liquidGlassCard
import com.example.ui.util.rememberOptimizedImageRequest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.sin

@Composable
internal fun AiPulseEntryCard(onClick: () -> Unit) {
    val colors = LocalAppColors.current
    val shape = RoundedCornerShape(24.dp)
    val washAlpha = if (colors.isDark) .16f else .09f
    val fill = remember(colors, washAlpha) { colors.accentBrush(alpha = washAlpha) }
    val surfaces = remember(colors, washAlpha) {
        val gradient = colors.presetGradient ?: PresetAccentGradient(colors.primaryAccent, colors.secondaryAccent)
        colors.clearGlassSurfaces().flatMap { surface ->
            listOf(gradient.start, gradient.end).map { it.copy(alpha = washAlpha).compositeOver(surface) }
        }
    }
    val accent = remember(colors, surfaces) { colors.brandGradient(surfaces) }
    val contrast = if (colors.highContrastTypography) 7f else 4.5f
    val textColor = remember(colors.textPrimary, surfaces, contrast) {
        LiquidGlass.contrastColor(colors.textPrimary, surfaces, contrast)
    }
    val detailColor = remember(colors.textSecondary, surfaces, contrast) {
        LiquidGlass.contrastColor(colors.textSecondary, surfaces, contrast)
    }
    Row(Modifier.fillMaxWidth()
        .clearGlassFrame(colors, shape)
        .background(fill)
        .bouncyClickable(targetScaleOnPress = .98f, indication = ripple(), onClick = onClick)
        .testTag("ai_pulse_entry").padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PulseMark(44, accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.pulse_title), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold, color = textColor)
            Text(stringResource(R.string.pulse_subtitle), style = MaterialTheme.typography.bodyMedium, color = detailColor)
            Text(stringResource(R.string.pulse_explore), style = MaterialTheme.typography.labelLarge.copy(brush = accent.brush()))
        }
        Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = null, tint = accent.end,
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
    onPlay: (MusicTrack, List<MusicTrack>) -> Unit, onSave: (List<MusicTrack>) -> Unit,
    saving: Boolean, snackbar: SnackbarHostState, scroll: LazyListState, handleBack: Boolean = true,
    onOpenReplay: () -> Unit = {}, dockHeightPx: State<Int>? = null
) {
    BackHandler(enabled = handleBack, onBack = onClose)
    val colors = LocalAppColors.current
    val entrance = remember { MutableTransitionState(false).apply { targetState = true } }
    val accent = readablePulseAccent()
    Surface(Modifier.fillMaxSize().testTag("ai_pulse_page"), color = colors.scaffoldBackground) {
        AnimatedVisibility(visibleState = entrance,
            enter = fadeIn(tween(200)) + slideInVertically(tween(240)) { it / 34 }) {
            BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
                contentAlignment = Alignment.TopCenter) {
                val dockHeight = with(LocalDensity.current) { (dockHeightPx?.value ?: 0).toDp() }
                val bottomClearance = dockHeight.coerceIn(0.dp, maxHeight)
                Column(Modifier.widthIn(max = 720.dp).fillMaxSize().padding(bottom = bottomClearance)) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        PulseMark(40)
                        Text(stringResource(R.string.pulse_title), Modifier.weight(1f), color = colors.textPrimary,
                            style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        IconButton(onClick = onClose, modifier = Modifier.testTag("ai_pulse_close"),
                            colors = IconButtonDefaults.iconButtonColors(containerColor = accent.copy(alpha = .11f))) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.ai_tools_close), tint = colors.textSecondary)
                        }
                    }
                    if (!available) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            PulseReplayEntryCard(onClick = onOpenReplay)
                            PulseBody(stringResource(R.string.pulse_disconnected))
                        }
                    } else {
                        PulsePeriods(period, onPeriod, Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp))
                        val writing = (insight as? PulseResult.Ready)?.value
                        val queue = remember(suggestions) { suggestions.map(PulseSuggestion::track) }
                        LazyColumn(state = scroll, modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().testTag("ai_pulse_scroll"),
                            contentPadding = PaddingValues(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            item("pulse_replay") {
                                PulseReplayEntryCard(onClick = onOpenReplay)
                            }
                            item("pulse_highlights") {
                                PulseHighlights(period, facts, cachedSummary, localFailed, insight, writing,
                                    onRetryInsight)
                            }
                            if (facts?.hasHistory == true) {
                                item("pulse_dna") { SonicDna(facts, period, writing?.identity) }
                                item("pulse_evolution") { TasteEvolution(facts, writing?.evolution) }
                            }
                            item("pulse_discovery_modes") {
                                PulseCard {
                                    PulseSection(stringResource(R.string.pulse_discovery), Icons.Rounded.Explore)
                                    PulseDiscoveryModes(mode, onMode)
                                    PulseBody(mode.description)
                                    if (queue.isNotEmpty()) {
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(onClick = { onPlay(queue.first(), queue) },
                                                colors = ButtonDefaults.buttonColors(containerColor = accent,
                                                    contentColor = LiquidGlass.contrastColor(colors.cardBackground, listOf(accent), 4.5f)),
                                                modifier = Modifier.testTag("pulse_play_all")) {
                                                Text(stringResource(R.string.pulse_play_all))
                                            }
                                            OutlinedButton(onClick = { val ordered = queue.shuffled(); onPlay(ordered.first(), ordered) },
                                                colors = ButtonDefaults.outlinedButtonColors(contentColor = accent),
                                                modifier = Modifier.testTag("pulse_shuffle")) {
                                                Text(stringResource(R.string.pulse_shuffle))
                                            }
                                            OutlinedButton(onClick = { onSave(queue) }, enabled = !saving,
                                                colors = ButtonDefaults.outlinedButtonColors(contentColor = accent),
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
                                        colors = ButtonDefaults.textButtonColors(contentColor = accent),
                                        modifier = Modifier.testTag("pulse_refresh")) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                                        Spacer(Modifier.width(7.dp))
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
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomClearance + 8.dp))
            }
        }
    }
}

@Composable
private fun PulseReplayEntryCard(onClick: () -> Unit) {
    val today = remember { LocalDate.now() }
    val shortMonth = remember(today) { today.format(DateTimeFormatter.ofPattern("MMM")) }
    val shape = RoundedCornerShape(24.dp)
    val palette = currentPulsePalette(applyCustomTheme = true)
    val bgBrush = remember(palette) { Brush.linearGradient(palette.replayColors(.12f)) }
    val pillBrush = remember(palette) { Brush.horizontalGradient(listOf(palette.primaryHighlight, palette.secondaryHighlight)) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bgBrush)
            .border(
                width = 1.dp,
                brush = Brush.linearGradient(
                    listOf(palette.primaryHighlight.copy(alpha = .55f), palette.accents.secondary.copy(alpha = .39f), Color.White.copy(alpha = .15f))
                ),
                shape = shape
            )
            .drawWithCache {
                val glow = Brush.radialGradient(
                    colors = listOf(palette.accents.secondary.copy(alpha = .27f), palette.accents.primary.copy(alpha = .15f), Color.Transparent),
                    center = Offset(size.width * 0.88f, size.height * 0.25f),
                    radius = size.width * 0.65f
                )
                onDrawBehind { drawRect(glow) }
            }
            .bouncyClickable(targetScaleOnPress = .98f, indication = ripple(color = Color.White), onClick = onClick)
            .testTag("pulse_replay_entry")
            .padding(horizontal = 16.dp, vertical = 15.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.pulse_replay_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White
                    )
                }
                Text(
                    text = stringResource(R.string.pulse_replay_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = .86f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.pulse_replay_cadence),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.secondaryHighlight,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(pillBrush)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = stringResource(R.string.pulse_replay_pill, shortMonth),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = palette.replayInk
                )
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(R.string.pulse_replay_open_desc),
                    tint = palette.replayInk,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun PulsePeriods(period: ListeningPeriod, onPeriod: (ListeningPeriod) -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalAppColors.current
    val style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val minimum = remember(textMeasurer, style, density) {
        val labelWidth = ListeningPeriod.entries.maxOf { textMeasurer.measure(AnnotatedString(it.label), style).size.width }
        with(density) { labelWidth.toDp() } + 14.dp
    }
    val shape = RoundedCornerShape(20.dp)
    BoxWithConstraints(modifier.fillMaxWidth().clearGlassFrame(colors, shape).padding(4.dp)) {
        val fits = maxWidth >= minimum * ListeningPeriod.entries.size + 12.dp
        Row(Modifier.fillMaxWidth().selectableGroup().then(if (fits) Modifier else Modifier.horizontalScroll(rememberScrollState()))
            .testTag("pulse_periods"), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ListeningPeriod.entries.forEach { option ->
                val selected = option == period
                val pill = RoundedCornerShape(16.dp)
                Box((if (fits) Modifier.weight(1f) else Modifier.width(minimum))
                    .heightIn(min = 48.dp).clearGlassFrame(colors, pill, selected)
                    .selectable(selected, role = Role.Tab, onClick = { onPeriod(option) })
                    .testTag("pulse_period_${option.name}").padding(horizontal = 6.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center) {
                    Text(option.label, style = style, color = if (selected) colors.textPrimary else colors.textSecondary,
                        maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun PulseDiscoveryModes(mode: PulseMode, onMode: (PulseMode) -> Unit) {
    val colors = LocalAppColors.current
    val accent = readablePulseAccent()
    val palette = currentPulsePalette(applyCustomTheme = true)
    val inset = remember(colors) { colors.pulseInsetBrush() }
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        PulseMode.entries.chunked(2).forEach { options ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                options.forEach { option ->
                    val selected = option == mode
                    val icon = when (option) {
                        PulseMode.COMFORT -> Icons.Rounded.FavoriteBorder
                        PulseMode.BEYOND -> Icons.Rounded.Explore
                        PulseMode.GEMS -> Icons.Rounded.AutoAwesome
                        PulseMode.REDISCOVER -> Icons.Rounded.History
                    }
                    Row(Modifier.weight(1f).heightIn(min = 54.dp).clip(shape)
                        .background(inset)
                        .background(palette.accentGradient(if (selected) .17f else 0f))
                        .border(1.dp, accent.copy(alpha = if (selected) .56f else .15f), shape)
                        .selectable(selected, role = Role.RadioButton, onClick = { onMode(option) })
                        .testTag("pulse_mode_${option.name}").padding(9.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon, null, Modifier.size(17.dp), tint = accent)
                        Text(option.title, color = colors.textPrimary, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun PulseHighlights(period: ListeningPeriod, facts: PulseFacts?, cachedSummary: ListeningSummary?,
    failed: Boolean, status: PulseResult<PulseInsight>?, writing: PulseInsight?, onRetry: () -> Unit) {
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
        PulseSection(title, Icons.Rounded.GraphicEq)
        PulseHeading(headline)
        details?.let { Text(it, color = LocalAppColors.current.textSecondary, style = MaterialTheme.typography.bodyMedium) }
        if (summary != null && (summary.plays > 0 || summary.millis > 0)) {
            val duration = listeningTime(summary.millis)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                PulseStat(duration.first, duration.second, Modifier.weight(1f))
                PulseStat(summary.songCount.toString(), stringResource(R.string.pulse_recordings), Modifier.weight(1f))
                PulseStat(summary.artistCount.toString(), stringResource(R.string.pulse_artists), Modifier.weight(1f))
            }
            if (facts != null) {
                TextButton(onClick = { expanded = !expanded }, colors = ButtonDefaults.textButtonColors(contentColor = readablePulseAccent()),
                    modifier = Modifier.testTag("pulse_expand_facts")) {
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
            }
        }
        when {
            failed || status == PulseResult.Unavailable -> {
                PulseBody(stringResource(if (failed) R.string.pulse_stats_error else R.string.pulse_insight_error))
                TextButton(onClick = onRetry, colors = ButtonDefaults.textButtonColors(contentColor = readablePulseAccent()),
                    modifier = Modifier.testTag("pulse_retry_insight")) {
                    Text(stringResource(R.string.pulse_retry))
                }
            }
            facts == null -> PulseLoading(stringResource(R.string.pulse_loading_stats), skeleton = cachedSummary == null)
            facts.canInterpret && status == null -> PulseLoading(stringResource(R.string.pulse_loading_insight))
            facts.hasHistory && !facts.canInterpret -> PulseBody(stringResource(R.string.pulse_more_listening))
        }
    }
}

@Composable
private fun SonicDna(facts: PulseFacts, period: ListeningPeriod, explanation: String?) {
    var selected by rememberSaveable(period) { mutableStateOf<String?>(null) }
    val total = facts.genres.sumOf { it.millis }.coerceAtLeast(1L)
    PulseCard(featured = true) {
        PulseSection(stringResource(R.string.pulse_dna), Icons.Rounded.Waves)
        PulseHeading(facts.identity.title)
        PulseBody(explanation ?: facts.identity.description)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            PulseStat(facts.summary.artistCount.toString(), stringResource(R.string.pulse_artists), Modifier.weight(1f))
            PulseStat(facts.repeatPlays.toString(), stringResource(R.string.pulse_repeat_label), Modifier.weight(1f))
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
    }
}

@Composable
private fun TasteEvolution(facts: PulseFacts, explanation: String?) {
    PulseCard {
        PulseSection(stringResource(R.string.pulse_evolution), Icons.Rounded.Timeline)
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
    val inset = remember(colors) { colors.pulseInsetBrush() }
    Row(Modifier.fillMaxWidth().liquidGlassCard(colors, elevation = 1.dp, tintAccent = false)
        .bouncyClickable(targetScaleOnPress = .985f, indication = ripple(), onClick = onPlay)
        .testTag("pulse_track_${track.id}").padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(54.dp).clip(RoundedCornerShape(10.dp)).background(inset),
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
        val accent = readablePulseAccent()
        Box(Modifier.size(36.dp).background(accent.copy(alpha = .14f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.pulse_play_track), tint = accent)
        }
    }
}

@Composable
private fun PulseCard(featured: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalAppColors.current
    val shape = RoundedCornerShape(25.dp)
    val highlight = if (featured) Modifier.pulseGlow() else Modifier
    Column(Modifier.fillMaxWidth().liquidGlassCard(colors, shape = shape, elevation = 1.dp, tintAccent = colors.hasCustomPulseColors)
        .then(highlight).padding(16.dp), verticalArrangement = Arrangement.spacedBy(11.dp), content = content)
}

@Composable
private fun PulseSection(title: String, icon: ImageVector) {
    val accent = readablePulseAccent()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Box(Modifier.size(32.dp).background(accent.copy(alpha = .13f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = accent)
        }
        Text(title, color = LocalAppColors.current.textPrimary, style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PulseMark(size: Int, entryGradient: PresetAccentGradient? = null) {
    val fill = if (entryGradient == null) currentPulsePalette(applyCustomTheme = true).accentGradient(.25f)
        else entryGradient.brush(alpha = .12f)
    val accent = entryGradient?.start ?: readablePulseAccent()
    val mark = entryGradient ?: rememberBrandGradient()
    Box(Modifier.size(size.dp).clip(CircleShape).background(fill)
        .border(1.dp, accent.copy(alpha = .29f), CircleShape),
        contentAlignment = Alignment.Center) {
        Icon(if (size > 40) Icons.Rounded.AutoAwesome else Icons.Rounded.GraphicEq, null,
            Modifier.size((size * .55f).dp).brandGradientMask(mark), tint = Color.White)
    }
}

@Composable
private fun Modifier.pulseGlow(): Modifier {
    val colors = LocalAppColors.current
    val palette = currentPulsePalette(applyCustomTheme = true).pageGlow ?: return this
    return drawWithCache {
        val center = Offset(size.width * .89f, 8.dp.toPx())
        val accent = palette.secondary
        val opacity = if (colors.isDark) .31f else .22f
        val glow = Brush.radialGradient(listOf(palette.secondary.copy(alpha = opacity),
            palette.primary.copy(alpha = opacity * .72f), Color.Transparent),
            center = center, radius = size.width * .70f)
        onDrawBehind {
            drawRect(glow)
            drawCircle(accent.copy(alpha = .12f), radius = size.width * .22f, center = center,
                style = Stroke(1.dp.toPx()))
            val start = size.width * .73f
            val end = size.width * .97f
            for (index in 0..18) {
                val x = start + (end - start) * index / 18f
                val height = (4f + 14f * kotlin.math.abs(sin(index * .63f))).dp.toPx()
                val mid = 26.dp.toPx()
                drawLine(accent.copy(alpha = .30f), Offset(x, mid - height / 2), Offset(x, mid + height / 2),
                    strokeWidth = 1.dp.toPx(), cap = StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun readablePulseAccent(): Color {
    val colors = LocalAppColors.current
    val palette = currentPulsePalette(applyCustomTheme = true)
    val accent = if (palette == TideglassPulsePalette) {
        if (colors.isDark) palette.secondaryHighlight else Color(0xFF006768)
    } else palette.accents.primary
    val background = colors.cardBackground
    return remember(colors, accent) {
        val tint = accent.copy(alpha = .22f).compositeOver(background)
        val insets = colors.pulseInsetColors().map { it.compositeOver(background) }
        val highlighted = insets.map { accent.copy(alpha = .17f).compositeOver(it) }
        LiquidGlass.contrastColor(accent, listOf(background, tint) + insets + highlighted,
            if (colors.highContrastTypography) 7f else 4.5f)
    }
}

@Composable
private fun PulseHeading(text: String) {
    Text(text, color = LocalAppColors.current.textPrimary, fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.headlineSmall)
}

@Composable
private fun PulseBody(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = LocalAppColors.current.textSecondary, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun PulseStat(value: String, label: String, modifier: Modifier = Modifier) {
    val colors = LocalAppColors.current
    val accent = readablePulseAccent()
    val shape = RoundedCornerShape(13.dp)
    val inset = remember(colors) { colors.pulseInsetBrush(alpha = .74f) }
    Column(modifier.clip(shape).background(inset)
        .border(1.dp, accent.copy(alpha = .18f), shape).padding(horizontal = 8.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(value, color = accent, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        PulseBody(label)
    }
}

@Composable
private fun PulseBar(label: String, value: String, ratio: Float) {
    val colors = LocalAppColors.current
    val palette = currentPulsePalette(applyCustomTheme = true)
    val gradient = remember(palette) { palette.accentGradient() }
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
                if (rendered > 0f) drawLine(gradient, left, Offset(radius + (right - radius) * rendered, middle),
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
        } else LinearProgressIndicator(Modifier.fillMaxWidth(), color = readablePulseAccent())
    }
}
