package com.example.ui.screens

import android.content.res.Configuration

import com.example.ui.theme.accentTextStyle

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.graphics.Shape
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
import com.example.ui.util.landscapeSafeHorizontalPadding
import coil.compose.AsyncImage
import com.example.R
import com.example.assistant.*
import com.example.data.local.ListeningPeriod
import com.example.data.model.MusicTrack
import com.example.data.repository.ListeningSummary
import com.example.ui.theme.AccentButton
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.PresetAccentGradient
import com.example.ui.theme.accentBrush
import com.example.ui.theme.brandGradient
import com.example.ui.theme.clearGlassFrame
import com.example.ui.theme.clearGlassSurfaces
import com.example.ui.theme.brandGradientMask
import com.example.ui.theme.LiquidGlass
import com.example.ui.theme.bouncyClickable
import com.example.ui.theme.onAccentGradient
import com.example.ui.util.rememberOptimizedImageRequest
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.sin

private val LocalPulsePagePalette = staticCompositionLocalOf<PulsePagePalette> { error("Pulse page palette missing") }

@Composable
internal fun AiPulseEntryCard(onClick: () -> Unit) {
    val colors = LocalAppColors.current
    val shape = RoundedCornerShape(24.dp)
    val washAlpha = if (colors.isDark) .16f else .09f
    val fill = remember(colors, washAlpha) { colors.accentBrush(alpha = washAlpha) }
    val surfaces = remember(colors, washAlpha) {
        val gradient = colors.accentStops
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

private data class PulsePeriodData(
    val facts: PulseFacts?,
    val summary: ListeningSummary?,
    val failed: Boolean,
    val insight: PulseResult<PulseInsight>?
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiPulseScreen(
    available: Boolean, period: ListeningPeriod, onPeriod: (ListeningPeriod) -> Unit, onClose: () -> Unit,
    facts: PulseFacts?, cachedSummary: ListeningSummary?, localFailed: Boolean, insight: PulseResult<PulseInsight>?,
    onRetryInsight: () -> Unit, mode: PulseMode, onMode: (PulseMode) -> Unit, suggestions: List<PulseSuggestion>,
    discovery: PulseResult<List<PulseSuggestion>>?, discoveryLoading: Boolean, onRefresh: () -> Unit,
    onPlay: (MusicTrack, List<MusicTrack>) -> Unit, onSave: (List<MusicTrack>) -> Unit,
    saving: Boolean, snackbar: SnackbarHostState, scroll: LazyListState, handleBack: Boolean = true,
    onOpenReplay: () -> Unit = {}, dockHeightPx: State<Int>? = null,
    replayMonth: YearMonth = completedReplayMonth(LocalDate.now())
) {
    BackHandler(enabled = handleBack, onBack = onClose)
    val transition = rememberPeriodTransition(period, PulsePeriodData(facts, cachedSummary, localFailed, insight),
        ready = facts != null || localFailed) { scroll.requestScrollToItem(0) }
    val displayed = transition.content.value
    val displayedPeriod = transition.content.period
    val displayedFacts = displayed.facts
    val writing = (displayed.insight as? PulseResult.Ready)?.value
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val colors = LocalAppColors.current
    val entrance = remember { MutableTransitionState(false).apply { targetState = true } }
    val palette = remember(colors) { resolvePulsePagePalette(colors) }
    val accent = palette.accent.start
    CompositionLocalProvider(LocalPulsePagePalette provides palette) {
        Surface(Modifier.fillMaxSize().testTag("ai_pulse_page"), color = colors.scaffoldBackground) {
            AnimatedVisibility(visibleState = entrance,
                enter = fadeIn(tween(200)) + slideInVertically(tween(240)) { it / 34 }) {
                BoxWithConstraints(Modifier.fillMaxSize().landscapeSafeHorizontalPadding(landscape)
                    .statusBarsPadding().navigationBarsPadding(),
                    contentAlignment = Alignment.TopCenter) {
                    val dockHeight = with(LocalDensity.current) { (dockHeightPx?.value ?: 0).toDp() }
                    val bottomClearance = dockHeight.coerceIn(0.dp, maxHeight)
                    val gutter = if (landscape && maxWidth < 600.dp) 12.dp else 20.dp
                    val inlinePeriods = landscape && available && maxWidth >= 650.dp &&
                        LocalDensity.current.fontScale <= 1.2f
                    val splitInsights = landscape && maxWidth >= 680.dp && LocalDensity.current.fontScale <= 1.25f
                    val discoveryColumns = if (landscape && maxWidth >= 800.dp) 4 else 2
                    Column(Modifier.widthIn(max = if (landscape) 1040.dp else 720.dp).fillMaxSize()) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = gutter, vertical = if (landscape) 4.dp else 9.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            PulseMark(if (landscape) 36 else 40, palette.accent)
                            Text(stringResource(R.string.pulse_title), Modifier.weight(1f), color = palette.title,
                                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            if (inlinePeriods) {
                                PulsePeriods(period, onPeriod, Modifier.widthIn(max = 440.dp).weight(1.7f), transition.pending)
                            }
                            IconButton(onClick = onClose, modifier = Modifier.testTag("ai_pulse_close"),
                                colors = IconButtonDefaults.iconButtonColors(containerColor = Color.Transparent)) {
                                Box(Modifier.size(40.dp).pulseGlassFrame(CircleShape, palette.inset),
                                    contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.Close, stringResource(R.string.ai_tools_close), tint = palette.accent.end)
                                }
                            }
                        }
                        if (!available) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(rememberScrollState())
                                    .padding(start = gutter, top = if (landscape) 8.dp else 20.dp, end = gutter, bottom = 20.dp + bottomClearance),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                PulseReplayEntryCard(replayMonth, onClick = onOpenReplay)
                                PulseBody(stringResource(R.string.pulse_disconnected))
                            }
                        } else {
                            if (!inlinePeriods) {
                                PulsePeriods(period, onPeriod, Modifier.padding(start = gutter, end = gutter, bottom = 8.dp),
                                    transition.pending)
                            }
                            val highlights: @Composable () -> Unit = {
                                PulseHighlights(displayedPeriod, displayedFacts, displayed.summary, displayed.failed,
                                    displayed.insight, writing, onRetryInsight, transition.animation, !transition.pending)
                            }
                            val queue = remember(suggestions) { suggestions.map(PulseSuggestion::track) }
                            // Keep the viewport behind the floating glass. Only the end of the list
                            // needs extra clearance so the last item can scroll above the dock.
                            LazyColumn(state = scroll, modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().testTag("ai_pulse_scroll"),
                                contentPadding = PaddingValues(start = gutter, top = 8.dp, end = gutter, bottom = 14.dp + bottomClearance),
                                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                if (splitInsights) {
                                    item("pulse_replay") {
                                        Row(Modifier.fillMaxWidth().testTag("pulse_landscape_insights"),
                                            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                            Column(Modifier.weight(1.1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                                highlights()
                                                if (displayedFacts?.hasHistory == true) {
                                                    SonicDna(displayedFacts, displayedPeriod, writing?.identity, transition.animation)
                                                }
                                            }
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                                PulseReplayEntryCard(replayMonth, onClick = onOpenReplay)
                                                if (displayedFacts?.hasHistory == true) {
                                                    TasteEvolution(displayedFacts, writing?.evolution, transition.animation)
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    item("pulse_replay") { PulseReplayEntryCard(replayMonth, onClick = onOpenReplay) }
                                    item("pulse_highlights") { highlights() }
                                    if (displayedFacts?.hasHistory == true) {
                                        item("pulse_dna") {
                                            SonicDna(displayedFacts, displayedPeriod, writing?.identity, transition.animation)
                                        }
                                        item("pulse_evolution") {
                                            TasteEvolution(displayedFacts, writing?.evolution, transition.animation)
                                        }
                                    }
                                }
                                item("pulse_discovery_modes") {
                                    PulseCard {
                                        PulseSection(stringResource(R.string.pulse_discovery), Icons.Rounded.Explore)
                                        PulseDiscoveryModes(mode, onMode, columns = discoveryColumns)
                                        PulseBody(mode.description)
                                        if (queue.isNotEmpty()) {
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                AccentButton(onClick = { onPlay(queue.first(), queue) },
                                                    modifier = Modifier.testTag("pulse_play_all")) {
                                                    Text(stringResource(R.string.pulse_play_all))
                                                }
                                                OutlinedButton(onClick = { val ordered = queue.shuffled(); onPlay(ordered.first(), ordered) },
                                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = accent),
                                                    border = BorderStroke(1.dp, palette.accent.brush(alpha = .55f)),
                                                    modifier = Modifier.testTag("pulse_shuffle")) {
                                                    Text(stringResource(R.string.pulse_shuffle), style = accentTextStyle(colors.cardBackground))
                                                }
                                                OutlinedButton(onClick = { onSave(queue) }, enabled = !saving,
                                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = accent),
                                                    border = BorderStroke(1.dp, palette.accent.brush(alpha = if (saving) .20f else .55f)),
                                                    modifier = Modifier.testTag("pulse_save")) {
                                                    Text(stringResource(R.string.pulse_save), style = if (saving) LocalTextStyle.current else accentTextStyle(colors.cardBackground))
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
}

@Composable
private fun PulseReplayEntryCard(month: YearMonth, onClick: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val shortMonth = remember(month, locale) { month.month.getDisplayName(TextStyle.SHORT, locale) }
    val shape = RoundedCornerShape(24.dp)
    val palette = LocalPulsePagePalette.current
    val colors = LocalAppColors.current
    val pillBrush = remember(colors) { colors.accentBrush() }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .pulseGlassFrame(shape, palette.selected)
            .bouncyClickable(targetScaleOnPress = .98f, indication = ripple(color = palette.title), onClick = onClick)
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
                        color = palette.title
                    )
                }
                Text(
                    text = stringResource(R.string.pulse_replay_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.detail,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = stringResource(R.string.pulse_replay_cadence),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.accent.end,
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
                    color = colors.onAccentGradient
                )
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(R.string.pulse_replay_open_desc),
                    tint = colors.onAccentGradient,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun PulsePeriods(period: ListeningPeriod, onPeriod: (ListeningPeriod) -> Unit, modifier: Modifier,
    pending: Boolean) {
    val palette = LocalPulsePagePalette.current
    val style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val minimum = remember(textMeasurer, style, density) {
        val labelWidth = ListeningPeriod.entries.maxOf { textMeasurer.measure(AnnotatedString(it.label), style).size.width }
        with(density) { labelWidth.toDp() } + 14.dp
    }
    val shape = RoundedCornerShape(20.dp)
    BoxWithConstraints(modifier.fillMaxWidth().clip(shape)
        .border(.8.dp, palette.accent.brush(alpha = .26f), shape).padding(4.dp)) {
        val fits = maxWidth >= minimum * ListeningPeriod.entries.size + 12.dp
        Row(Modifier.fillMaxWidth().selectableGroup().then(if (fits) Modifier else Modifier.horizontalScroll(rememberScrollState()))
            .testTag("pulse_periods"), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ListeningPeriod.entries.forEach { option ->
                val selected = option == period
                val pill = RoundedCornerShape(16.dp)
                Box((if (fits) Modifier.weight(1f) else Modifier.width(minimum))
                    .heightIn(min = 48.dp).pulseGlassFrame(pill, if (selected) palette.selected else palette.inset, selected)
                    .selectable(selected, role = Role.Tab, onClick = { onPeriod(option) })
                    .testTag("pulse_period_${option.name}").padding(horizontal = 6.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center) {
                    Text(option.label, style = style, color = if (selected) palette.title else palette.detail,
                        maxLines = 1, softWrap = false)
                }
            }
        }
        PeriodLoadingLine(pending, palette.accent.start)
    }
}

@Composable
private fun PulseDiscoveryModes(mode: PulseMode, onMode: (PulseMode) -> Unit, columns: Int) {
    val palette = LocalPulsePagePalette.current
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        PulseMode.entries.chunked(columns).forEach { options ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                options.forEach { option ->
                    val selected = option == mode
                    val icon = when (option) {
                        PulseMode.COMFORT -> Icons.Rounded.FavoriteBorder
                        PulseMode.BEYOND -> Icons.Rounded.Explore
                        PulseMode.GEMS -> Icons.Rounded.AutoAwesome
                        PulseMode.REDISCOVER -> Icons.Rounded.History
                    }
                    Row(Modifier.weight(1f).heightIn(min = 54.dp)
                        .pulseGlassFrame(shape, if (selected) palette.selected else palette.inset, selected)
                        .selectable(selected, role = Role.RadioButton, onClick = { onMode(option) })
                        .testTag("pulse_mode_${option.name}").padding(9.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon, null, Modifier.size(17.dp), tint = if (selected) palette.accent.end else palette.accent.start)
                        Text(option.title, color = palette.title, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun PulseHighlights(period: ListeningPeriod, facts: PulseFacts?, cachedSummary: ListeningSummary?,
    failed: Boolean, status: PulseResult<PulseInsight>?, writing: PulseInsight?, onRetry: () -> Unit,
    modifier: Modifier, retryEnabled: Boolean) {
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
    PulseCard(featured = true, modifier = modifier.animateContentSize(tween(200))) {
        PulseSection(title, Icons.Rounded.GraphicEq)
        PulseHeading(headline)
        details?.let { Text(it, color = LocalPulsePagePalette.current.detail, style = MaterialTheme.typography.bodyMedium) }
        if (summary != null && (summary.plays > 0 || summary.millis > 0)) {
            val duration = listeningTime(summary.millis)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                PulseStat(duration.first, duration.second, Modifier.weight(1f))
                PulseStat(summary.songCount.toString(), stringResource(R.string.pulse_recordings), Modifier.weight(1f))
                PulseStat(summary.artistCount.toString(), stringResource(R.string.pulse_artists), Modifier.weight(1f))
            }
            if (facts != null) {
                TextButton(onClick = { expanded = !expanded }, colors = ButtonDefaults.textButtonColors(contentColor = LocalPulsePagePalette.current.accent.start),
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
                TextButton(onClick = onRetry, enabled = retryEnabled, colors = ButtonDefaults.textButtonColors(contentColor = LocalPulsePagePalette.current.accent.start),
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
private fun SonicDna(facts: PulseFacts, period: ListeningPeriod, explanation: String?, modifier: Modifier) {
    var selected by rememberSaveable(period) { mutableStateOf<String?>(null) }
    val total = facts.genres.sumOf { it.millis }.coerceAtLeast(1L)
    PulseCard(featured = true, modifier = modifier) {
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
private fun TasteEvolution(facts: PulseFacts, explanation: String?, modifier: Modifier) {
    PulseCard(modifier = modifier) {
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
    val palette = LocalPulsePagePalette.current
    val track = suggestion.track
    Row(Modifier.fillMaxWidth().pulseGlassFrame(RoundedCornerShape(18.dp), palette.panel)
        .bouncyClickable(targetScaleOnPress = .985f, indication = ripple(), onClick = onPlay)
        .testTag("pulse_track_${track.id}").padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(54.dp).pulseGlassFrame(RoundedCornerShape(10.dp), palette.inset),
            contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = palette.detail)
            if (track.coverUrl.isNotBlank()) AsyncImage(rememberOptimizedImageRequest(track, crossfadeEnabled = false),
                contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Column(Modifier.weight(1f)) {
            Text(track.title, color = palette.title, style = MaterialTheme.typography.titleSmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            PulseBody(track.artist)
            PulseBody(suggestion.reason, Modifier.padding(top = 4.dp))
        }
        Box(Modifier.size(36.dp).pulseGlassFrame(CircleShape, palette.selected), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.pulse_play_track), tint = palette.accent.end)
        }
    }
}

@Composable
private fun PulseCard(featured: Boolean = false, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalPulsePagePalette.current
    val shape = RoundedCornerShape(25.dp)
    val highlight = if (featured) Modifier.pulseGlow() else Modifier
    Column(modifier.fillMaxWidth().pulseGlassFrame(shape, palette.panel)
        .then(highlight).padding(16.dp), verticalArrangement = Arrangement.spacedBy(11.dp), content = content)
}

@Composable
private fun Modifier.pulseGlassFrame(shape: Shape, fill: PresetAccentGradient, selected: Boolean = false): Modifier {
    val accent = LocalPulsePagePalette.current.accent
    return then(remember(shape, fill, accent, selected) {
        Modifier.clip(shape).background(fill.brush())
            .border(if (selected) 1.2.dp else .8.dp, accent.brush(alpha = if (selected) .58f else .26f), shape)
    })
}

@Composable
private fun PulseSection(title: String, icon: ImageVector) {
    val palette = LocalPulsePagePalette.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Box(Modifier.size(32.dp).pulseGlassFrame(CircleShape, palette.inset), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = palette.accent.start)
        }
        Text(title, color = palette.title, style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PulseMark(size: Int, gradient: PresetAccentGradient) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(gradient.brush(alpha = .12f))
        .border(1.dp, gradient.start.copy(alpha = .29f), CircleShape),
        contentAlignment = Alignment.Center) {
        Icon(if (size > 40) Icons.Rounded.AutoAwesome else Icons.Rounded.GraphicEq, null,
            Modifier.size((size * .55f).dp).brandGradientMask(gradient), tint = Color.White)
    }
}

@Composable
private fun Modifier.pulseGlow(): Modifier {
    val palette = LocalPulsePagePalette.current
    if (palette.glow.alpha == 0f) return this
    return drawWithCache {
        val center = Offset(size.width * .89f, 8.dp.toPx())
        val accent = palette.accent.end
        val glow = Brush.radialGradient(listOf(palette.glow, Color.Transparent),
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
private fun PulseHeading(text: String) {
    Text(text, color = LocalPulsePagePalette.current.title, fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.headlineSmall)
}

@Composable
private fun PulseBody(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = LocalPulsePagePalette.current.detail, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun PulseStat(value: String, label: String, modifier: Modifier = Modifier) {
    val palette = LocalPulsePagePalette.current
    val shape = RoundedCornerShape(13.dp)
    Column(modifier.pulseGlassFrame(shape, palette.inset).padding(horizontal = 8.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(value, color = palette.accent.start, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        PulseBody(label)
    }
}

@Composable
private fun PulseBar(label: String, value: String, ratio: Float) {
    val palette = LocalPulsePagePalette.current
    val gradient = remember(palette) { Brush.horizontalGradient(listOf(palette.accent.start, palette.accent.end)) }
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
                drawLine(palette.accent.end.copy(alpha = .22f), left, Offset(right, middle), size.height, StrokeCap.Round)
                if (rendered > 0f) drawLine(gradient, left, Offset(radius + (right - radius) * rendered, middle),
                    size.height, StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun PulseLoading(label: String, skeleton: Boolean = false) {
    val accent = LocalPulsePagePalette.current.accent
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        PulseBody(label)
        if (skeleton) {
            val fill = remember(accent) { accent.brush(alpha = .14f) }
            Box(Modifier.fillMaxWidth(.75f).height(9.dp).clip(CircleShape).background(fill))
            Box(Modifier.fillMaxWidth(.50f).height(9.dp).clip(CircleShape).background(fill))
        } else LinearProgressIndicator(Modifier.fillMaxWidth(), color = accent.start, trackColor = accent.end.copy(alpha = .16f))
    }
}
