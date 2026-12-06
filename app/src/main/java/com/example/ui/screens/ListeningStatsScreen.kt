package com.example.ui.screens

import android.content.Context
import android.content.res.Configuration
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.assistant.aiToolAvailability
import com.example.connections.ConnectionStore

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Constraints
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import com.example.data.local.*
import com.example.data.model.MusicTrack
import com.example.data.repository.*
import com.example.performance.AppDispatchers
import com.example.ui.components.ArtistPortrait
import com.example.ui.components.AppDynamicLogo
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.accentBrush
import com.example.ui.theme.animatedAccentGlassFrame
import com.example.ui.theme.onAccentGradient
import com.example.ui.theme.rememberBrandGradient
import com.example.ui.theme.LiquidGlass
import com.example.ui.util.landscapeSafeHorizontalPadding
import com.example.ui.util.rememberOptimizedImageRequest
import com.example.ui.util.ListeningStatsImage
import com.example.ui.util.ListeningStatsImageRequest
import com.example.ui.util.isLightStatsSurface
import com.example.ui.util.statsCardDecorAccent
import com.example.ui.util.statsCardBase
import com.example.ui.util.statsCardHighlight
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.catch
import java.util.Locale

internal fun listeningTime(millis: Long): Pair<String, String> {
    val hours = millis >= 3_600_000
    val value = millis.toDouble() / if (hours) 3_600_000 else 60_000
    val compact = if (value > 0 && value < .1) "<0.1" else if (value < 10 && value % 1 != 0.0) String.format(Locale.getDefault(), "%.1f", value)
        else String.format(Locale.getDefault(), "%,.0f", value)
    return compact to if (hours) "Hours Played" else "Minutes Played"
}

@Composable
internal fun rememberListeningStatsRepository(app: Context): State<ListeningStatsRepository?> =
    produceState(ListeningStatsRepository.peekInstance(), app) {
        if (value == null) value = withContext(AppDispatchers.Io) { ListeningStatsRepository.get(app) }
    }

@Composable
fun ListeningStatsScreen(period: ListeningPeriod, onPeriod: (ListeningPeriod) -> Unit, onBack: () -> Unit,
    onTrack: (MusicTrack, List<MusicTrack>) -> Unit, onArtist: (CatalogArtist) -> Unit,
    listState: LazyListState = rememberLazyListState(), embedded: Boolean = false, modifier: Modifier = Modifier,
    onOpenPulse: (() -> Unit)? = null) {
    val context = LocalContext.current.applicationContext
    val repository by rememberListeningStatsRepository(context)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var reloadRevision by remember { mutableIntStateOf(0) }
    var failure by remember(period, reloadRevision) { mutableStateOf<String?>(null) }
    val summary by key(period, reloadRevision, lifecycle, repository) {
        produceState(repository?.peek(period)) {
            val stats = repository ?: return@produceState
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                failure = null
                stats.observe(period).catch { failure = "Listening stats couldn't load. Please retry." }
                    .collect { value = it }
            }
        }
    }
    val scope = rememberCoroutineScope()
    var playback by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val colors = LocalAppColors.current
    var sharing by remember { mutableStateOf<ListeningStatsImageRequest?>(null) }
    val connection = remember(context) { ConnectionStore.get(context) }
    val aiRevision by remember(connection) { connection.aiToolAvailability() }
        .collectAsStateWithLifecycle(connection.state.value.assistant.takeIf { it.available }?.revision)
    ListeningStatsContent(summary, period, onPeriod, onBack, { track, queue ->
        playback?.cancel()
        playback = scope.launch {
            val resolved = repository?.playbackTracks(queue) ?: queue
            onTrack(resolved.firstOrNull { it.id == track.id } ?: track, resolved)
        }
    }, onArtist, listState, failure, { reloadRevision++ }, embedded, modifier,
        onShare = { snapshot, selectedPeriod ->
            sharing = ListeningStatsImage.requestForMode(snapshot, selectedPeriod, isDark = colors.isDark, themeColors = colors)
        }, onOpenPulse = onOpenPulse.takeIf { aiRevision != null })
    sharing?.let { request -> ListeningStatsShareDialog(request, onDismiss = { sharing = null }) }
}

private data class StatsPeriodData(val summary: ListeningSummary?, val failure: String?)

@Composable
internal fun ListeningStatsContent(summary: ListeningSummary?, period: ListeningPeriod,
    onPeriod: (ListeningPeriod) -> Unit, onBack: () -> Unit,
    onTrack: (MusicTrack, List<MusicTrack>) -> Unit, onArtist: (CatalogArtist) -> Unit,
    listState: LazyListState = rememberLazyListState(), failure: String? = null, onRetry: () -> Unit = {},
    embedded: Boolean = false, modifier: Modifier = Modifier,
    onOpenPulse: (() -> Unit)? = null,
    onShare: (ListeningSummary, ListeningPeriod) -> Unit = { _, _ -> }) {
    val colors = LocalAppColors.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    BackHandler(onBack = onBack)
    val transition = rememberPeriodTransition(period, StatsPeriodData(summary, failure),
        ready = summary != null || failure != null) { listState.requestScrollToItem(0) }
    val displayed = transition.content.value.summary
    val displayedFailure = transition.content.value.failure
    val displayedPeriod = transition.content.period
    val queue = remember(displayed?.songs) { displayed?.songs.orEmpty().map { it.track() } }

    if (landscape) {
        LandscapeListeningStatsContent(
            queue = queue,
            period = period,
            onPeriod = onPeriod,
            onTrack = onTrack,
            onArtist = onArtist,
            listState = listState,
            onRetry = onRetry,
            embedded = embedded,
            modifier = modifier,
            onOpenPulse = onOpenPulse,
            onShare = onShare,
            transition = transition
        )
        return
    }

    Box(modifier.fillMaxSize().background(colors.scaffoldBackground), contentAlignment = Alignment.TopCenter) {
    LazyColumn(state = listState, modifier = Modifier.widthIn(max = 720.dp).fillMaxSize()
        .then(if (embedded) Modifier else Modifier.statusBarsPadding()).testTag("listening_stats_page"),
        contentPadding = PaddingValues(20.dp, 12.dp, 20.dp, 180.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (!embedded) item { Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Listening Stats", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = colors.textPrimary)
        } }
        item(key = "stats_periods") {
            StatsPeriodSelector(period, onPeriod, 12.dp, transition.pending, landscape = false)
        }
        if (onOpenPulse != null) item(key = "ai_pulse") { AiPulseEntryCard(onOpenPulse) }
        item(key = "stats_squares") {
            Column(transition.animation, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val time = listeningTime(displayed?.millis ?: 0)
                    StatCard(time.second, if (displayed == null) "—" else time.first, Modifier.weight(1f))
                    StatCard("Top Song", displayed?.songs?.firstOrNull()?.title ?: "—", Modifier.weight(1f), song = displayed?.songs?.firstOrNull())
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatCard("Top Artist", displayed?.artists?.firstOrNull()?.artist ?: "—", Modifier.weight(1f), artist = displayed?.artists?.firstOrNull())
                    StatCard("Songs Played", displayed?.plays?.toString() ?: "—", Modifier.weight(1f))
                }
            }
        }
        if (displayedFailure != null) item {
            Text(displayedFailure, modifier = transition.animation, color = colors.textSecondary, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onRetry, enabled = !transition.pending) { Text("Retry", color = colors.textPrimary) }
        }
        if (displayed?.millis == 0L && displayed.plays == 0L) item {
            Text("No listening activity in this period yet.", modifier = transition.animation, color = colors.textSecondary, style = MaterialTheme.typography.bodyMedium)
        }
        item { Text("Top Songs", color = colors.textPrimary, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
        itemsIndexed(displayed?.songs.orEmpty(), key = { _, row -> "song:${row.identity}" }) { index, row ->
            Box(transition.animation) { StatsRankingRow(index, row, false) { onTrack(row.track(), queue) } }
        }
        item { Text("Top Artists", color = colors.textPrimary, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
        itemsIndexed(displayed?.artists.orEmpty(), key = { _, row -> "artist:${row.identity}" }) { index, row ->
            Box(transition.animation) { StatsRankingRow(index, row, true) { onArtist(statsArtist(row)) } }
        }
        item(key = "share_stats") {
            ShareStatsButton(enabled = displayed != null, modifier = Modifier.fillMaxWidth()) {
                displayed?.let { onShare(it, displayedPeriod) }
            }
        }
    }
    }
}

@Composable
private fun LandscapeListeningStatsContent(
    queue: List<MusicTrack>,
    period: ListeningPeriod,
    onPeriod: (ListeningPeriod) -> Unit,
    onTrack: (MusicTrack, List<MusicTrack>) -> Unit,
    onArtist: (CatalogArtist) -> Unit,
    listState: LazyListState,
    onRetry: () -> Unit,
    embedded: Boolean,
    modifier: Modifier,
    onOpenPulse: (() -> Unit)?,
    onShare: (ListeningSummary, ListeningPeriod) -> Unit,
    transition: PeriodTransition<StatsPeriodData>
) {
    val colors = LocalAppColors.current
    val (summary, failure) = transition.content.value
    val songs = summary?.songs.orEmpty()
    val artists = summary?.artists.orEmpty()

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(colors.scaffoldBackground)
            .then(if (embedded) Modifier else Modifier.landscapeSafeHorizontalPadding(true)),
        contentAlignment = Alignment.TopCenter
    ) {
        val availWidth = maxWidth
        val availHeight = maxHeight
        val singleRowCards = availWidth >= 560.dp
        val twoColumnRankings = availWidth >= 640.dp
        val pairTitleAndPeriods = !embedded && availWidth >= 700.dp
        val hPad = if (availWidth >= 1000.dp) 28.dp else 20.dp
        val cardGap = if (availWidth >= 900.dp) 14.dp else 10.dp
        val sectionGap = if (availHeight < 420.dp) 12.dp else 16.dp
        val cardHeight = when {
            !singleRowCards -> 132.dp
            availWidth < 720.dp -> 136.dp
            availWidth < 1000.dp -> 148.dp
            else -> 162.dp
        }
        val periodVerticalPadding = if (availHeight < 420.dp) 9.dp else 11.dp

        LazyColumn(
            state = listState,
            modifier = Modifier
                .widthIn(max = 1280.dp)
                .fillMaxSize()
                .then(if (embedded) Modifier else Modifier.statusBarsPadding().navigationBarsPadding())
                .testTag("listening_stats_page"),
            contentPadding = PaddingValues(
                start = hPad,
                top = if (embedded) 6.dp else 10.dp,
                end = hPad,
                bottom = if (embedded) 140.dp else 32.dp
            ),
            verticalArrangement = Arrangement.spacedBy(sectionGap)
        ) {
            if (pairTitleAndPeriods) {
                item(key = "stats_periods") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text(
                            text = "Listening Stats",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(0.85f)
                        )
                        StatsPeriodSelector(
                            period = period,
                            onPeriod = onPeriod,
                            verticalPadding = periodVerticalPadding,
                            pending = transition.pending,
                            modifier = Modifier.weight(1.35f)
                        )
                    }
                }
            } else {
                if (!embedded) {
                    item(key = "stats_title") {
                        Text(
                            text = "Listening Stats",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary
                        )
                    }
                }
                item(key = "stats_periods") {
                    StatsPeriodSelector(
                        period = period,
                        onPeriod = onPeriod,
                        verticalPadding = periodVerticalPadding,
                        pending = transition.pending,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (onOpenPulse != null) {
                item(key = "ai_pulse") { AiPulseEntryCard(onOpenPulse) }
            }

            item(key = "stats_squares") {
                val time = listeningTime(summary?.millis ?: 0)
                val timeValue = if (summary == null) "—" else time.first
                val topSong = summary?.songs?.firstOrNull()
                val topArtist = summary?.artists?.firstOrNull()
                val playsValue = summary?.plays?.toString() ?: "—"

                if (singleRowCards) {
                    Row(
                        modifier = Modifier.fillMaxWidth().then(transition.animation),
                        horizontalArrangement = Arrangement.spacedBy(cardGap)
                    ) {
                        StatCard(time.second, timeValue, Modifier.weight(1f), landscapeHeight = cardHeight)
                        StatCard("Top Song", topSong?.title ?: "—", Modifier.weight(1f), song = topSong, landscapeHeight = cardHeight)
                        StatCard("Top Artist", topArtist?.artist ?: "—", Modifier.weight(1f), artist = topArtist, landscapeHeight = cardHeight)
                        StatCard("Songs Played", playsValue, Modifier.weight(1f), landscapeHeight = cardHeight)
                    }
                } else {
                    Column(transition.animation, verticalArrangement = Arrangement.spacedBy(cardGap)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(cardGap)) {
                            StatCard(time.second, timeValue, Modifier.weight(1f), landscapeHeight = cardHeight)
                            StatCard("Top Song", topSong?.title ?: "—", Modifier.weight(1f), song = topSong, landscapeHeight = cardHeight)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(cardGap)) {
                            StatCard("Top Artist", topArtist?.artist ?: "—", Modifier.weight(1f), artist = topArtist, landscapeHeight = cardHeight)
                            StatCard("Songs Played", playsValue, Modifier.weight(1f), landscapeHeight = cardHeight)
                        }
                    }
                }
            }

            if (failure != null) {
                item(key = "stats_failure") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(failure, color = colors.textSecondary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = onRetry, enabled = !transition.pending) { Text("Retry", color = colors.textPrimary) }
                    }
                }
            }

            if (summary?.millis == 0L && summary.plays == 0L) {
                item(key = "stats_empty") {
                    Text(
                        text = "No listening activity in this period yet.",
                        color = colors.textSecondary,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            if (twoColumnRankings) {
                val rankingGap = if (availWidth >= 960.dp) 24.dp else 16.dp
                val pairedCount = maxOf(songs.size, artists.size)
                item(key = "stats_rankings_headings") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(rankingGap)
                    ) {
                        Text(
                            text = "Top Songs",
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "Top Artists",
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                items(pairedCount, key = { index -> "stats_pair_$index" }) { index ->
                    Row(
                        modifier = Modifier.fillMaxWidth().then(transition.animation),
                        horizontalArrangement = Arrangement.spacedBy(rankingGap),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val songRow = songs.getOrNull(index)
                        if (songRow != null) {
                            Box(Modifier.weight(1f)) {
                                StatsRankingRow(index, songRow, artist = false, landscapeCard = true) {
                                    onTrack(songRow.track(), queue)
                                }
                            }
                        } else {
                            Spacer(Modifier.weight(1f))
                        }

                        val artistRow = artists.getOrNull(index)
                        if (artistRow != null) {
                            Box(Modifier.weight(1f)) {
                                StatsRankingRow(index, artistRow, artist = true, landscapeCard = true) {
                                    onArtist(statsArtist(artistRow))
                                }
                            }
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            } else {
                item(key = "stats_top_songs_heading") {
                    Text("Top Songs", color = colors.textPrimary, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
                itemsIndexed(songs, key = { _, row -> "song:${row.identity}" }) { index, row ->
                    Box(transition.animation) { StatsRankingRow(index, row, false, landscapeCard = true) { onTrack(row.track(), queue) } }
                }
                item(key = "stats_top_artists_heading") {
                    Text("Top Artists", color = colors.textPrimary, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                }
                itemsIndexed(artists, key = { _, row -> "artist:${row.identity}" }) { index, row ->
                    Box(transition.animation) { StatsRankingRow(index, row, true, landscapeCard = true) { onArtist(statsArtist(row)) } }
                }
            }

            item(key = "share_stats") {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    ShareStatsButton(
                        enabled = summary != null,
                        modifier = Modifier.widthIn(max = 360.dp).fillMaxWidth()
                    ) { summary?.let { onShare(it, transition.content.period) } }
                }
            }
        }
    }
}

@Composable
private fun ShareStatsButton(enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = LocalAppColors.current
    val shape = RoundedCornerShape(18.dp)
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.then(if (enabled) Modifier.background(colors.accentBrush(), shape) else Modifier)
            .testTag("share_listening_stats"),
        shape = shape,
        border = if (enabled) null else BorderStroke(1.dp, colors.primaryAccent.copy(alpha = .55f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onAccentGradient)
    ) {
        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text("Share the stats", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 8.dp))
    }
}

@Composable
private fun StatsPeriodSelector(
    period: ListeningPeriod,
    onPeriod: (ListeningPeriod) -> Unit,
    verticalPadding: Dp,
    pending: Boolean,
    modifier: Modifier = Modifier,
    landscape: Boolean = true
) {
    val colors = LocalAppColors.current
    Box(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (landscape) 6.dp else 4.dp)) {
            ListeningPeriod.entries.forEach { choice ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .animatedAccentGlassFrame(colors, RoundedCornerShape(14.dp), choice == period)
                        .selectable(choice == period, role = Role.Tab, onClick = { onPeriod(choice) })
                        .padding(horizontal = if (landscape) 6.dp else 0.dp, vertical = verticalPadding),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = choice.label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (!landscape) null else if (choice == period) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = if (landscape) TextOverflow.Ellipsis else TextOverflow.Clip,
                        color = if (choice == period) colors.onAccentGradient else colors.textSecondary
                    )
                }
            }
        }
        PeriodLoadingLine(pending, colors.primaryAccent)
    }
}

private fun statsArtist(row: ListeningTotal): CatalogArtist {
    val verifiedId = row.artistId.takeIf {
        com.example.data.repository.CanonicalArtistIdentity.isRegisteredVerifiedBrowseId(it)
    }.orEmpty()
    val canonical = com.example.data.repository.CanonicalArtistIdentity.canonicalize(
        CatalogArtist(
            id = verifiedId,
            name = row.artist,
            provider = com.example.data.repository.CatalogProvider.YOUTUBE_MUSIC,
            verified = verifiedId.isNotBlank(),
            sourceTrackId = row.trackId
        )
    )
    val cached = ArtistPhotoRepository.cachedArtist(canonical.name)
    return when {
        canonical.verified -> canonical.copy(
            image = canonical.image.ifBlank { if (cached.id == canonical.id) cached.image else "" }
        )
        cached.verified -> cached.copy(sourceTrackId = row.trackId)
        else -> canonical
    }
}

@Composable
private fun StatCard(
    label: String,
    value: String,
    modifier: Modifier,
    song: ListeningTotal? = null,
    artist: ListeningTotal? = null,
    landscapeHeight: Dp? = null
) {
    val colors = LocalAppColors.current
    val savedSurface = if (colors.neutralSurfaces) colors.cardBackgroundElevated else colors.cardBackground
    val neutralAmoled = colors.isDark && colors.isAmoled
    val cardAccent = if (neutralAmoled) Color(0xFF353535) else colors.primaryAccent
    val secondaryAccent = if (neutralAmoled) cardAccent else colors.secondaryAccent
    val cardColor = remember(cardAccent, savedSurface, neutralAmoled) {
        if (neutralAmoled) Color(0xFF101010) else statsCardBase(cardAccent, savedSurface)
    }
    val lightCard = remember(cardColor) { isLightStatsSurface(cardColor.toArgb()) }
    val decorAccent = remember(cardAccent, cardColor) { statsCardDecorAccent(cardAccent, cardColor) }
    val minimumContrast = if (colors.highContrastTypography) 7f else 4.5f
    val surfaces = remember(cardColor, cardAccent, secondaryAccent, savedSurface, lightCard, neutralAmoled) {
        val secondaryBase = if (neutralAmoled) cardColor else statsCardBase(secondaryAccent, savedSurface)
        val secondaryTint = statsCardDecorAccent(secondaryAccent, secondaryBase)
        val secondaryStrength = when {
            neutralAmoled -> .12f
            lightCard -> .16f
            else -> .26f
        }
        listOf(
            statsCardHighlight(cardAccent, cardColor),
            lerp(cardColor, secondaryBase, .5f),
            secondaryTint.copy(alpha = secondaryStrength).compositeOver(secondaryBase)
        )
    }
    val textColor = remember(colors.textPrimary, surfaces, minimumContrast) {
        LiquidGlass.contrastColor(colors.textPrimary, surfaces, minimumContrast)
    }
    val labelColor = remember(colors.textSecondary, surfaces, minimumContrast) {
        LiquidGlass.contrastColor(colors.textSecondary, surfaces, minimumContrast)
    }
    val fill = remember(surfaces) {
        Brush.linearGradient(0f to surfaces[0], .54f to surfaces[1], 1f to surfaces[2])
    }
    val border = remember(lightCard, decorAccent) {
        Brush.linearGradient(listOf(
            if (lightCard) Color.White.copy(alpha = .84f) else decorAccent.copy(alpha = .56f),
            decorAccent.copy(alpha = .16f),
            decorAccent.copy(alpha = .42f)
        ))
    }
    val mediaPlaceholderBg = remember(lightCard, cardColor, colors.cardBackground) {
        if (lightCard) Color.White.copy(alpha = .72f).compositeOver(cardColor) else colors.cardBackground
    }
    val cardShapeModifier = if (landscapeHeight != null) modifier.height(landscapeHeight) else modifier.aspectRatio(1f)
    Surface(cardShapeModifier.testTag("stats_card_$label"), shape = RoundedCornerShape(if (landscapeHeight != null) 20.dp else 24.dp),
        color = cardColor, tonalElevation = 0.dp, shadowElevation = 4.dp, border = BorderStroke(1.dp, border)) {
        BoxWithConstraints(Modifier.fillMaxSize().background(fill)) {
            val cardWidth = maxWidth
            val isLandscapeCard = landscapeHeight != null
            val compact = cardWidth < 176.dp
            val wideLandscapeMedia = isLandscapeCard && cardWidth >= 204.dp
            val media = song != null || artist != null
            Column(Modifier.fillMaxSize().padding(if (media) { if (compact) 10.dp else 12.dp } else if (compact) 12.dp else 16.dp),
                verticalArrangement = Arrangement.SpaceBetween) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(label.uppercase(Locale.getDefault()), Modifier.weight(1f), color = labelColor,
                        style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                        letterSpacing = if (isLandscapeCard && compact) 0.7.sp else 1.1.sp,
                        maxLines = if (isLandscapeCard) 1 else 2, overflow = TextOverflow.Ellipsis)
                    Box(Modifier.size(if (compact) 22.dp else 28.dp).padding(3.dp)) {
                        AppDynamicLogo(Modifier.fillMaxSize().testTag("stats_logo_$label"),
                            showGlow = false, adaptForLightSurface = lightCard, showLightSurfaceShadow = false,
                            gradient = rememberBrandGradient(cardColor))
                    }
                }
                if (media) {
                    val row = song ?: artist!!
                    if (wideLandscapeMedia) {
                        LandscapeWideStatsMediaContent(
                            row = row,
                            artist = artist != null,
                            label = label,
                            name = value,
                            foreground = textColor,
                            secondary = labelColor,
                            placeholderBackground = mediaPlaceholderBg,
                            modifier = Modifier.fillMaxWidth().weight(1f)
                        )
                    } else {
                        StatsMediaContent(row, artist != null, label, value, textColor, labelColor,
                            Modifier.fillMaxWidth().weight(1f), mediaPlaceholderBg)
                    }
                } else {
                    val valueFontSize = when {
                        isLandscapeCard && cardWidth < 150.dp -> 30.sp
                        isLandscapeCard && cardWidth < 190.dp -> 36.sp
                        isLandscapeCard -> 44.sp
                        compact -> 38.sp
                        else -> 48.sp
                    }
                    val valueLineHeight = (valueFontSize.value + 6f).sp
                    Text(value, color = textColor, style = MaterialTheme.typography.headlineLarge,
                        fontSize = valueFontSize, lineHeight = valueLineHeight,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
}

@Composable
private fun LandscapeWideStatsMediaContent(
    row: ListeningTotal,
    artist: Boolean,
    label: String,
    name: String,
    foreground: Color,
    secondary: Color,
    placeholderBackground: Color,
    modifier: Modifier = Modifier
) {
    val time = com.example.ui.util.statsShortTime(row.listenedMs)
    Row(
        modifier = modifier.padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        StatsImage(
            row = row,
            artist = artist,
            modifier = Modifier.size(56.dp).testTag("stats_artwork_$label"),
            roundArtist = true,
            placeholderBackground = placeholderBackground
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = name,
                modifier = Modifier.fillMaxWidth().testTag("stats_name_$label"),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 19.sp),
                color = foreground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!artist) {
                Text(
                    text = row.artist,
                    modifier = Modifier.fillMaxWidth().testTag("stats_song_artist"),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp, lineHeight = 15.sp),
                    color = secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = time,
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 14.sp),
                color = secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun StatsMediaContent(row: ListeningTotal, artist: Boolean, label: String, name: String,
    foreground: androidx.compose.ui.graphics.Color, secondary: androidx.compose.ui.graphics.Color, modifier: Modifier,
    placeholderBackground: Color = LocalAppColors.current.cardBackground) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val titleStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold, textAlign = TextAlign.Start)
    val detailStyle = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 14.sp, textAlign = TextAlign.Start)
    val time = com.example.ui.util.statsShortTime(row.listenedMs)
    BoxWithConstraints(modifier) {
        val sizing = remember(name, row.artist, artist, time, constraints, density, measurer, titleStyle, detailStyle) {
            val width = Constraints(maxWidth = constraints.maxWidth)
            val detailsHeight = measurer.measure(time, detailStyle, constraints = width).size.height +
                if (artist) 0 else measurer.measure(row.artist, detailStyle, constraints = width).size.height
            val gaps = with(density) { (if (artist) 6.dp else 9.dp).roundToPx() }
            var result = titleStyle.copy(fontSize = 11.sp, lineHeight = 14.sp) to 24.dp
            choose@ for (font in listOf(16f, 15f, 14f, 13f, 12f, 11f)) {
                val style = titleStyle.copy(fontSize = font.sp, lineHeight = (font + 3).sp)
                val textHeight = measurer.measure(name, style, constraints = width).size.height + detailsHeight + gaps
                for (image in listOf(48.dp, 40.dp, 32.dp, 24.dp)) {
                    if (textHeight + with(density) { image.roundToPx() } <= constraints.maxHeight) {
                        result = style to image
                        break@choose
                    }
                }
            }
            result
        }
        // Full-width wrapping is the normal path. Exceptionally long metadata or
        // accessibility font scales remain readable through this local viewport.
        Column(Modifier.align(Alignment.TopStart).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.Start, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            StatsImage(row, artist, Modifier.size(sizing.second).testTag("stats_artwork_$label"), roundArtist = true,
                placeholderBackground = placeholderBackground)
            Text(name, Modifier.fillMaxWidth().testTag("stats_name_$label"), style = sizing.first, color = foreground)
            if (!artist) Text(row.artist, Modifier.fillMaxWidth().testTag("stats_song_artist"), style = detailStyle, color = secondary)
            Text(time, Modifier.fillMaxWidth(), style = detailStyle, color = secondary)
        }
    }
}
@Composable
private fun StatsImage(row: ListeningTotal, artist: Boolean, modifier: Modifier, roundArtist: Boolean = false,
    placeholderBackground: Color = LocalAppColors.current.cardBackground) {
    val clipped = modifier.clip(if (artist && roundArtist) CircleShape else RoundedCornerShape(12.dp))
    if (artist) ArtistPortrait(statsArtist(row), clipped, targetSize = 200, backgroundColor = placeholderBackground)
    else AsyncImage(rememberOptimizedImageRequest(row.track(), 120), row.title, clipped, contentScale = ContentScale.Crop)
}
@Composable
private fun StatsRankingRow(
    index: Int,
    row: ListeningTotal,
    artist: Boolean,
    landscapeCard: Boolean = false,
    onClick: () -> Unit
) {
    val colors = LocalAppColors.current
    val rowModifier = if (landscapeCard) {
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.cardBackground.copy(alpha = 0.65f))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp)
    }
    Row(rowModifier,
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("${index + 1}", Modifier.width(20.dp), color = colors.textMuted, fontWeight = FontWeight.Bold)
        StatsImage(row, artist, Modifier.size(if (landscapeCard) 48.dp else 52.dp))
        Column(Modifier.weight(1f)) {
            Text(if (artist) row.artist else row.title, color = colors.textPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (artist) listeningTime(row.listenedMs).let { "${it.first} ${it.second.lowercase()}" } else row.artist,
                color = colors.textSecondary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!artist) Text("${row.plays} plays", color = colors.textSecondary, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}
