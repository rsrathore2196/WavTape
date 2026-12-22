@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.example.ui.screens.settings

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Percent
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.connections.*
import com.example.R
import com.example.ui.theme.accentTextStyle
import com.example.ui.theme.LocalAppColors
import kotlinx.coroutines.*

@Composable
fun AccountsConnectionsPage(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val store = remember(context) { ConnectionStore.get(context) }
    val state by store.state.collectAsStateWithLifecycle()
    val colors = LocalAppColors.current
    val scope = rememberCoroutineScope()
    var ready by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var clearingYouTube by remember { mutableStateOf(false) }
    var clearingSpotify by remember { mutableStateOf(false) }
    var lastFmDialog by remember { mutableStateOf(false) }
    var recommendationDialog by remember { mutableStateOf(false) }
    var library by remember { mutableStateOf<String?>(null) }
    fun action(block: suspend () -> Unit) { scope.launch {
        try { block(); error = null } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "The connection could not be updated. Please try again." }
    } }
    fun signIn(provider: String, manage: Boolean = false) {
        context.startActivity(Intent(context, ConnectionLoginActivity::class.java).putExtra("provider", provider).putExtra("manage", manage))
    }
    LaunchedEffect(store) {
        try { store.load(); ready = true }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "Secure account storage is unavailable. Unlock your device and reopen this page." }
    }
    if (lastFmDialog) LastFmConnectDialog(state.lastFm, onDismiss = { lastFmDialog = false })
    if (recommendationDialog) RecommendationProviderDialog(state.recommendationProvider, state.spotify != null,
        onDismiss = { recommendationDialog = false }, onSelect = { provider ->
            action {
                store.change { it.copy(recommendationProvider = provider) }
                recommendationDialog = false
            }
        }, assistantAvailable = state.assistant.available)
    library?.let { provider ->
        ConnectedLibraryPage(provider, modifier)
        BackHandler { library = null }
        return
    }
    LazyColumn(modifier.fillMaxSize().testTag("accounts_connections_page"), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 160.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Text("Connect your music", color = colors.textPrimary, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("Bring your library together and keep your listening history in sync. Connections don’t change your audio source.",
                color = colors.textSecondary, modifier = Modifier.padding(top = 6.dp))
            Text("Saved sign-in details are encrypted on this device and excluded from backups.", color = colors.textSecondary,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
        }
        error?.let { message -> item { Text(message, color = colors.primaryAccent) } }
        item {
            RecommendationProviderRow(state.recommendationProvider, ready) { recommendationDialog = true }
        }
        item { WavTapeAiSettings(store, state.assistant, ready) }
        item { ConnectionCard(ConnectionService.YouTube, "Your playlists, saved albums and liked songs") {
            if (state.youtube.isEmpty()) Text("Not connected", color = colors.textSecondary)
            state.youtube.forEach { account ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(account.id == state.selectedYouTube,
                        { action { store.change { it.copy(selectedYouTube = account.id) } } },
                        colors = RadioButtonDefaults.colors(selectedColor = ConnectionService.YouTube.accent))
                    Text(account.name, color = colors.textPrimary, modifier = Modifier.weight(1f).padding(end = 8.dp))
                    ConnectionActionButton("Remove", enabled = !clearingYouTube, onClick = {
                        clearingYouTube = true
                        action {
                            try {
                                disconnectBrowserAccount("youtube") {
                                    store.change { current -> val remaining = current.youtube.filterNot { it.id == account.id }
                                        current.copy(youtube = remaining, selectedYouTube = if (current.selectedYouTube == account.id) remaining.firstOrNull()?.id.orEmpty() else current.selectedYouTube) }
                                }
                            } finally { clearingYouTube = false }
                        }
                    })
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.youtube.isEmpty()) ConnectionActionButton("Connect", { signIn("youtube") },
                    Modifier.testTag("connect_youtube"), enabled = ready && !clearingYouTube, primary = true)
                if (state.activeYouTube != null) {
                    ConnectionActionButton("Choose profile", { signIn("youtube", manage = true) }, enabled = !clearingYouTube)
                    ConnectionActionButton("Library", { library = "youtube" })
                }
            }
            state.activeYouTube?.let { account ->
                ConnectionToggle(Icons.Default.History, stringResource(R.string.youtube_history_sync), stringResource(R.string.youtube_history_sync_summary),
                    account.historySyncEnabled, enabled = ready && !clearingYouTube) { enabled ->
                    action {
                        store.change { current ->
                            if (current.activeYouTube?.id != account.id) current else current.copy(
                                youtube = current.youtube.map { if (it.id == account.id) it.copy(historySyncEnabled = enabled) else it }
                            )
                        }
                    }
                }
            }
        } }
        item { ConnectionCard(ConnectionService.LastFm, "Scrobble the music you listen to") {
            val fm = state.lastFm
            Text(if (fm.session.isNotBlank()) "Connected as ${fm.username}" else if (fm.username.isNotBlank()) "Session expired · reconnect ${fm.username}" else "Not connected",
                color = colors.textSecondary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ConnectionActionButton(if (fm.session.isBlank()) "Connect" else "Account settings", { lastFmDialog = true },
                    Modifier.testTag("connect_lastfm"), enabled = ready, primary = true)
                if (fm.session.isNotBlank() || fm.username.isNotBlank()) ConnectionActionButton("Disconnect", { action {
                    store.change { it.copy(lastFm = LastFmConnection()) }; ScrobbleOutbox.get(context).clear()
                } })
            }
            if (fm.session.isNotBlank()) {
                ConnectionToggle(Icons.Default.SyncAlt, "Scrobbling", "Send qualified plays to your Last.fm profile", fm.enabled) { value ->
                    action { store.change { it.copy(lastFm = it.lastFm.copy(enabled = value)) }; if (value) ScrobbleOutbox.get(context).schedule() } }
                ConnectionToggle(Icons.Default.Radio, "Now playing", "Show the track you’re currently listening to", fm.nowPlaying, fm.enabled) { value ->
                    action { store.change { it.copy(lastFm = it.lastFm.copy(nowPlaying = value)) } } }
                ConnectionToggle(Icons.Default.Person, "Primary artist only", "Use the first artist when a track has multiple credits", fm.primaryArtistOnly, fm.enabled) { value ->
                    action { store.change { it.copy(lastFm = it.lastFm.copy(primaryArtistOnly = value)) } } }
                Text("Scrobble after ${fm.thresholdPercent}% or ${fm.thresholdSeconds / 60} minutes, whichever comes first. Tracks must be longer than ${fm.minDurationSeconds} seconds.",
                    color = colors.textMuted, style = MaterialTheme.typography.bodySmall)
                ChoiceSetting(Icons.Default.Percent, "Track progress", listOf(50, 75, 100), fm.thresholdPercent, { "$it%" }) { value ->
                    action { store.change { it.copy(lastFm = it.lastFm.copy(thresholdPercent = value)) } } }
                ChoiceSetting(Icons.Default.Timer, "Maximum listening time", listOf(120, 180, 240), fm.thresholdSeconds, { "${it / 60} min" }) { value ->
                    action { store.change { it.copy(lastFm = it.lastFm.copy(thresholdSeconds = value)) } } }
                ChoiceSetting(Icons.Default.Straighten, "Minimum track length", listOf(30, 60, 90), fm.minDurationSeconds, { "$it sec" }) { value ->
                    action { store.change { it.copy(lastFm = it.lastFm.copy(minDurationSeconds = value)) } } }
            }
        } }
        item { ConnectionCard(ConnectionService.Spotify, "Import playlists and liked songs into your library") {
            Text(if (state.spotify == null) "Not connected" else "Connected", color = colors.textSecondary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ConnectionActionButton(if (state.spotify == null) "Connect" else "Reconnect", { signIn("spotify") },
                    Modifier.testTag("connect_spotify"), enabled = ready && !clearingSpotify, primary = true)
                if (state.spotify != null) {
                    ConnectionActionButton("Library", { library = "spotify" })
                    ConnectionActionButton("Disconnect", enabled = !clearingSpotify, onClick = {
                        clearingSpotify = true
                        action {
                            try {
                                disconnectBrowserAccount("spotify") { store.change { it.copy(spotify = null) } }
                            } finally { clearingSpotify = false }
                        }
                    })
                }
            }
        } }
    }
}

private fun RecommendationProvider.labelRes() = when (this) {
    RecommendationProvider.YOUTUBE_MUSIC -> R.string.recommendation_provider_youtube
    RecommendationProvider.SPOTIFY -> R.string.recommendation_provider_spotify
    RecommendationProvider.WAVTAPE_AI -> R.string.assistant_name
}

private fun RecommendationProvider.service(): ConnectionService = when (this) {
    RecommendationProvider.YOUTUBE_MUSIC -> ConnectionService.YouTube
    RecommendationProvider.SPOTIFY -> ConnectionService.Spotify
    RecommendationProvider.WAVTAPE_AI -> ConnectionService.WavTapeAi
}

@Composable
internal fun RecommendationProviderRow(provider: RecommendationProvider, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalAppColors.current
    val service = provider.service()
    Surface(onClick = onClick, enabled = enabled, shape = RoundedCornerShape(24.dp),
        color = connectionSurface(service), border = BorderStroke(1.dp, service.accent.copy(alpha = .4f)),
        modifier = Modifier.fillMaxWidth().testTag("recommendation_provider")) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ConnectionServiceIcon(
                service,
                Modifier.testTag("recommendation_provider_icon_${service.name.lowercase()}"),
                size = 44.dp
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.recommendation_provider), color = colors.textPrimary,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(stringResource(provider.labelRes()), color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.Default.ChevronRight, null, Modifier.size(20.dp), tint = colors.textSecondary)
        }
    }
}

@Composable
internal fun RecommendationProviderDialog(selected: RecommendationProvider, spotifyConnected: Boolean,
    onDismiss: () -> Unit, onSelect: (RecommendationProvider) -> Unit, assistantAvailable: Boolean = false) {
    val colors = LocalAppColors.current
    val dialogShape = RoundedCornerShape(24.dp)
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

    @Composable
    fun ProviderOptionsList() {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.recommendation_provider_summary), color = colors.textSecondary)
            RecommendationProvider.entries.forEach { provider ->
                val service = provider.service()
                val enabled = when (provider) {
                    RecommendationProvider.YOUTUBE_MUSIC -> true
                    RecommendationProvider.SPOTIFY -> spotifyConnected
                    RecommendationProvider.WAVTAPE_AI -> assistantAvailable
                }
                val subtitle = when (provider) {
                    RecommendationProvider.YOUTUBE_MUSIC -> R.string.recommendation_provider_youtube_summary
                    RecommendationProvider.SPOTIFY -> if (enabled) R.string.recommendation_provider_spotify_summary else R.string.recommendation_provider_spotify_connect
                    RecommendationProvider.WAVTAPE_AI -> if (enabled) R.string.assistant_provider_summary else R.string.assistant_provider_disabled
                }
                Surface(color = if (selected == provider) connectionSurface(service) else Color.Transparent,
                    shape = RoundedCornerShape(14.dp),
                    border = if (selected == provider) BorderStroke(1.dp, service.accent.copy(alpha = .4f)) else null) {
                    Row(Modifier.fillMaxWidth().selectable(selected == provider, enabled = enabled, role = Role.RadioButton,
                        onClick = { onSelect(provider) }).padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected == provider, onClick = null, enabled = enabled,
                            colors = RadioButtonDefaults.colors(selectedColor = service.button))
                        Spacer(Modifier.width(8.dp))
                        ConnectionServiceIcon(service, size = SettingsPickerIconSize)
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(stringResource(provider.labelRes()), color = colors.textPrimary)
                            Text(stringResource(subtitle), style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                        }
                    }
                }
            }
        }
    }

    if (landscape) {
        com.example.ui.util.LandscapeSettingsDialog(
            onDismissRequest = onDismiss,
            maxWidth = 560.dp,
            shape = dialogShape,
            containerColor = colors.scaffoldBackground,
            border = selected.service().popupOutline(),
            modifier = Modifier.testTag("recommendation_provider_dialog"),
            title = { Text(stringResource(R.string.recommendation_provider), color = colors.textPrimary, style = MaterialTheme.typography.titleLarge) },
            actions = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.recommendation_provider_done), style = accentTextStyle()) } }
        ) {
            ProviderOptionsList()
        }
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.border(selected.service().popupOutline(), dialogShape).testTag("recommendation_provider_dialog"),
        shape = dialogShape,
        containerColor = colors.scaffoldBackground,
        tonalElevation = 0.dp,
        title = { Text(stringResource(R.string.recommendation_provider), color = colors.textPrimary) },
        text = { ProviderOptionsList() },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.recommendation_provider_done), style = accentTextStyle()) } })
}

@Composable
internal fun ConnectionCard(service: ConnectionService, subtitle: String, title: String = service.title, onOpen: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalAppColors.current
    CompositionLocalProvider(LocalConnectionService provides service) {
        val interaction = onOpen?.let { Modifier.clickable(onClick = it) } ?: Modifier
        Surface(shape = RoundedCornerShape(24.dp), color = connectionSurface(service),
            border = BorderStroke(1.dp, service.accent.copy(alpha = .4f)),
            modifier = Modifier.fillMaxWidth().then(interaction).testTag("connection_card_${service.name.lowercase()}")) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ConnectionServiceIcon(service, size = 44.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(title, color = colors.textPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(subtitle, color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider(color = service.accent.copy(alpha = .22f))
                content()
            }
        }
    }
}

@Composable
private fun ConnectionToggle(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val colors = LocalAppColors.current
    val service = LocalConnectionService.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SettingsOptionIcon(icon, accent = service.accent)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = colors.textPrimary)
            Text(subtitle, color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
        }
        Switch(value, onChange, enabled = enabled, colors = SwitchDefaults.colors(
            checkedTrackColor = service.button, checkedThumbColor = service.onButton))
    }
}

@Composable
private fun ChoiceSetting(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, choices: List<Int>, selected: Int, label: (Int) -> String, onSelect: (Int) -> Unit) {
    val service = LocalConnectionService.current
    Column {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingsOptionIcon(icon, accent = service.accent)
            Text(title, color = LocalAppColors.current.textPrimary, style = MaterialTheme.typography.bodySmall)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            choices.forEach { choice ->
                FilterChip(selected == choice, { onSelect(choice) }, label = { Text(label(choice)) },
                    border = BorderStroke(1.dp, service.accent.copy(alpha = .4f)),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = service.accent.copy(alpha = .09f).compositeOver(connectionSurface(service)),
                        labelColor = LocalAppColors.current.textPrimary,
                        selectedContainerColor = service.button, selectedLabelColor = service.onButton))
            }
        }
    }
}

@Composable
internal fun LastFmConnectDialog(
    initial: LastFmConnection,
    onDismiss: () -> Unit,
    startAuth: suspend (LastFmConnection) -> LastFmAuthRequest = { previous ->
        LastFmClient.requestAuthToken(previous)
    },
    pollSession: suspend (String, LastFmConnection) -> LastFmConnection = { token, previous ->
        LastFmClient.awaitSession(token, previous)
    },
    openBrowser: ((String) -> Boolean)? = null
) {
    val context = LocalContext.current
    val store = remember(context) { ConnectionStore.get(context) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var waitingApproval by remember { mutableStateOf(false) }
    var authUrl by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    val launchBrowser: (String) -> Boolean = openBrowser ?: { url ->
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE)
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
    DisposableEffect(Unit) { onDispose { activeJob?.cancel() } }
    CompositionLocalProvider(LocalConnectionService provides ConnectionService.LastFm) {
        val service = LocalConnectionService.current
        val colors = LocalAppColors.current
        val dialogShape = RoundedCornerShape(24.dp)
        val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE

        fun cancelFlow() {
            activeJob?.cancel()
            activeJob = null
            busy = false
            waitingApproval = false
            val hadPending = authUrl != null || initial.pendingToken.isNotBlank()
            authUrl = null
            if (hadPending) {
                scope.launch {
                    runCatching { store.change { it.copy(lastFm = it.lastFm.copy(pendingToken = "")) } }
                }
            }
            onDismiss()
        }

        fun runPolling(token: String, connection: LastFmConnection, url: String) {
            authUrl = url
            waitingApproval = true
            activeJob = scope.launch {
                try {
                    val connected = pollSession(token, connection)
                    store.change {
                        it.copy(
                            lastFm = it.lastFm.copy(
                                apiKey = connected.apiKey,
                                secret = connected.secret,
                                session = connected.session,
                                username = connected.username,
                                pendingToken = ""
                            )
                        )
                    }
                    ScrobbleOutbox.get(context).schedule()
                    waitingApproval = false
                    busy = false
                    authUrl = null
                    onDismiss()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: LastFmConfigurationException) {
                    runCatching { store.change { it.copy(lastFm = it.lastFm.copy(pendingToken = "")) } }
                    error = "Last.fm sign-in is not configured in this build. Please use a configured release."
                } catch (failed: LastFmException) {
                    runCatching { store.change { it.copy(lastFm = it.lastFm.copy(pendingToken = "")) } }
                    error = when (failed.code) {
                        LastFmClient.ERROR_TOKEN_EXPIRED -> "Authorization expired or timed out. Please try again."
                        10, 13, 26 -> "Last.fm sign-in is unavailable in this build. Please update the app or contact support."
                        29 -> "Too many attempts. Please wait and try again."
                        else -> "Last.fm could not complete sign-in. Please try again."
                    }
                } catch (_: Exception) {
                    runCatching { store.change { it.copy(lastFm = it.lastFm.copy(pendingToken = "")) } }
                    error = "Could not reach Last.fm. Check your connection and retry."
                } finally {
                    waitingApproval = false
                    busy = false
                    activeJob = null
                }
            }
        }

        val onConnectClick: () -> Unit = {
            if (!busy) {
                busy = true
                error = null
                activeJob = scope.launch {
                    try {
                        val request = startAuth(initial)
                        store.change { it.copy(lastFm = it.lastFm.copy(pendingToken = request.token)) }
                        val opened = launchBrowser(request.authUrl)
                        if (!opened) {
                            error = "Could not open a browser to authorize Last.fm."
                            runCatching { store.change { it.copy(lastFm = it.lastFm.copy(pendingToken = "")) } }
                            busy = false
                            activeJob = null
                            return@launch
                        }
                        runPolling(request.token, request.connection, request.authUrl)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: LastFmConfigurationException) {
                        error = "Last.fm sign-in is not configured in this build. Please use a configured release."
                        busy = false
                        activeJob = null
                    } catch (failed: LastFmException) {
                        error = when (failed.code) {
                            10, 13, 26 -> "Last.fm sign-in is unavailable in this build. Please update the app or contact support."
                            29 -> "Too many attempts. Please wait and try again."
                            else -> "Last.fm could not start sign-in. Please try again."
                        }
                        busy = false
                        activeJob = null
                    } catch (_: Exception) {
                        error = "Could not reach Last.fm. Check your connection and retry."
                        busy = false
                        activeJob = null
                    }
                }
            }
        }

        LaunchedEffect(initial.pendingToken) {
            if (!busy && initial.pendingToken.isNotBlank() && isValidLastFmToken(initial.pendingToken)) {
                val resolved = runCatching { LastFmClient.resolveCredentials(initial) }.getOrNull()
                if (resolved != null) {
                    val resumeUrl = LastFmClient.authUrl(resolved.apiKey, initial.pendingToken)
                    busy = true
                    runPolling(initial.pendingToken, initial.copy(apiKey = resolved.apiKey, secret = resolved.secret), resumeUrl)
                }
            }
        }

        val statusText = when {
            waitingApproval -> "Approve WavTape in your browser to finish connecting. Waiting for Last.fm…"
            busy -> "Opening Last.fm authorization page…"
            else -> "Connect your Last.fm account on Last.fm’s website. WavTape never sees or stores your password."
        }
        val primaryLabel = when {
            waitingApproval -> "Waiting…"
            busy -> "Connecting…"
            else -> "Connect Last.fm"
        }

        if (landscape) {
            com.example.ui.util.LandscapeSettingsDialog(
                onDismissRequest = ::cancelFlow,
                maxWidth = 580.dp,
                shape = dialogShape,
                containerColor = colors.scaffoldBackground,
                border = service.popupOutline(),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ConnectionServiceIcon(service, size = 34.dp)
                        Text("Connect Last.fm", color = colors.textPrimary, style = MaterialTheme.typography.titleLarge)
                    }
                },
                actions = {
                    ConnectionActionButton("Cancel", ::cancelFlow)
                    authUrl?.takeIf { waitingApproval }?.let { url ->
                        ConnectionActionButton("Open again", { launchBrowser(url) }, modifier = Modifier.testTag("lastfm_reopen_browser"))
                    }
                    ConnectionActionButton(primaryLabel, modifier = Modifier.testTag("lastfm_connect"),
                        enabled = !busy, primary = true, onClick = onConnectClick)
                }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(statusText, color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("lastfm_login_error")) }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = service.accent)
                }
            }
            return@CompositionLocalProvider
        }

        AlertDialog(
            onDismissRequest = ::cancelFlow,
            modifier = Modifier.border(service.popupOutline(), dialogShape),
            shape = dialogShape,
            containerColor = colors.scaffoldBackground,
            tonalElevation = 0.dp,
            titleContentColor = colors.textPrimary, textContentColor = colors.textSecondary,
            icon = { ConnectionServiceIcon(service) },
            title = { Text("Connect Last.fm") }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(statusText)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("lastfm_login_error")) }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = service.accent)
                }
            }, confirmButton = {
                ConnectionActionButton(primaryLabel, modifier = Modifier.testTag("lastfm_connect"),
                    enabled = !busy, primary = true, onClick = onConnectClick)
            }, dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    authUrl?.takeIf { waitingApproval }?.let { url ->
                        ConnectionActionButton("Open again", { launchBrowser(url) }, modifier = Modifier.testTag("lastfm_reopen_browser"))
                    }
                    ConnectionActionButton("Cancel", ::cancelFlow)
                }
            })
    }
}

@Composable
private fun ConnectedLibraryPage(provider: String, modifier: Modifier) {
    val context = LocalContext.current
    val client = remember(context) { ConnectedLibraries(context) }
    val colors = LocalAppColors.current
    val service = if (provider == "youtube") ConnectionService.YouTube else ConnectionService.Spotify
    val scope = rememberCoroutineScope()
    var collections by remember(provider) { mutableStateOf<List<ConnectedCollection>>(emptyList()) }
    var loading by remember(provider) { mutableStateOf(true) }
    var error by remember(provider) { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf("") }
    var importJob by remember { mutableStateOf<Job?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(provider, reload) {
        loading = true; error = null
        try { collections = client.collections(provider) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "Could not load this library. Check your connection, or reconnect the account." }
        finally { loading = false }
    }
    DisposableEffect(Unit) { onDispose { importJob?.cancel() } }
    CompositionLocalProvider(LocalConnectionService provides service) {
    LazyColumn(modifier.fillMaxSize().testTag("connected_library_page"), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 160.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text(if (provider == "youtube") "YouTube Music library" else "Spotify library", color = colors.textPrimary,
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("Import a collection into your local library. Import again to refresh it.", color = colors.textSecondary) }
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        error?.let { message -> item { Text(message, color = colors.primaryAccent)
            ConnectionActionButton("Retry", { reload++ }) } }
        if (progress.isNotBlank()) item { Text(progress, color = colors.textSecondary) }
        if (!loading && collections.isEmpty() && error == null) item { Text("No saved collections found.", color = colors.textSecondary) }
        items(collections, key = { it.id }) { collection ->
            Surface(shape = RoundedCornerShape(16.dp), color = connectionSurface(service), border = BorderStroke(1.dp, service.accent.copy(alpha = .35f))) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(collection.title, color = colors.textPrimary, modifier = Modifier.weight(1f))
                    ConnectionActionButton(if (importing == collection.id) "Importing…" else "Import", enabled = importing == null, primary = true, onClick = {
                        importing = collection.id
                        importJob = scope.launch {
                            try {
                                val result = client.import(collection) { done, total -> progress = "Importing $done of $total tracks…" }
                                progress = "Imported ${result.imported} ${if (result.imported == 1) "track" else "tracks"}" +
                                    (if (result.skipped > 0) " · ${result.skipped} already available" else "") +
                                    (if (result.unmatched > 0) " · ${result.unmatched} could not be matched" else "") + "."
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { progress = "Import could not finish. Your existing library was kept. Please retry." }
                            finally { importing = null }
                        }
                    })
                }
            }
        }
    }
}
}
