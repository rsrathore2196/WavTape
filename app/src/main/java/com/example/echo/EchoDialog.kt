package com.example.echo

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.R
import com.example.data.model.MusicTrack
import com.example.ui.components.LocalLiquidGlassProfile
import com.example.ui.theme.LocalAppColors
import com.example.ui.theme.clearGlassRim
import com.example.ui.util.rememberOptimizedImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException

@Composable
internal fun EchoDialog(
    session: EchoSession,
    state: EchoState,
    onPlay: (MusicTrack) -> Unit,
    onQueue: (MusicTrack) -> Unit,
    onFavorite: (MusicTrack) -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext?.takeUnless { base -> base === it } }
            .filterIsInstance<Activity>().firstOrNull()
    }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var consentOpen by remember { mutableStateOf(false) }
    var requesting by remember { mutableStateOf(false) }
    var startWhenResumed by remember { mutableStateOf(false) }
    val melodyLibrary = remember(context) { EchoMelodyLibrary(context) }
    var melodyVersion by remember { mutableStateOf<String?>(null) }
    var melodyPublisher by remember { mutableStateOf(false) }
    var melodyProgress by remember { mutableStateOf<Int?>(null) }
    var melodyImporting by remember { mutableStateOf(false) }
    var melodyFailed by remember { mutableStateOf(false) }
    LaunchedEffect(state.historyOpen) {
        if (state.historyOpen) {
            melodyVersion = melodyLibrary.installedVersion()
            melodyPublisher = melodyLibrary.hasPublisher()
        }
    }
    val melodyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && state.open) {
            melodyImporting = true
            melodyFailed = false
            scope.launch {
                try {
                    melodyVersion = melodyLibrary.import(uri) { value -> melodyProgress = value }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    melodyFailed = true
                } finally {
                    melodyImporting = false
                    melodyProgress = null
                }
                melodyPublisher = melodyLibrary.hasPublisher()
            }
        }
    }
    val mic = Manifest.permission.RECORD_AUDIO
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        requesting = false
        if (allowed) startWhenResumed = true
        else session.listeningPermissionDenied(activity?.shouldShowRequestPermissionRationale(mic) == false)
    }
    fun obtainPermission() {
        if (!session.state.value.open) return
        if (ContextCompat.checkSelfPermission(context, mic) == PackageManager.PERMISSION_GRANTED) startWhenResumed = true
        else {
            requesting = true
            permission.launch(mic)
        }
    }
    fun begin() {
        if (requesting || consentOpen || startWhenResumed || !session.canBeginListening()) return
        requesting = true
        scope.launch {
            val granted = session.hasConsent()
            requesting = false
            if (granted) obtainPermission()
            else consentOpen = true
        }
    }
    LaunchedEffect(session) {
        lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
        begin()
    }
    LaunchedEffect(startWhenResumed) {
        if (startWhenResumed) {
            lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
            session.startListening()
            startWhenResumed = false
        }
    }
    val colors = LocalAppColors.current
    val visuals = session.visuals.collectAsStateWithLifecycle()
    fun back() {
        if (state.historyOpen) session.showHistory(false) else session.dismiss()
    }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
            val orbSize = minOf(if (maxHeight < 480.dp) 152.dp else 226.dp, maxWidth - 44.dp).coerceAtLeast(80.dp)
            val shape = RoundedCornerShape(32.dp)
            Column(Modifier.widthIn(max = 420.dp).fillMaxWidth().heightIn(max = maxHeight)
                .then(if (LocalLiquidGlassProfile.current.enableShadows) Modifier.shadow(15.dp, shape) else Modifier)
                .clip(shape).background(colors.scaffoldBackground).border(1.dp, clearGlassRim(colors), shape)
                .verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 20.dp)
                .testTag("echo_dialog")) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(start = 3.dp)) {
                        Text(stringResource(if (state.historyOpen) R.string.echo_history else R.string.echo_title),
                            color = colors.textPrimary, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        if (!state.historyOpen) Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(13.dp), tint = colors.primaryAccent)
                            Text(stringResource(R.string.echo_powered), color = colors.textSecondary,
                                style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    IconButton(onClick = { session.showHistory(!state.historyOpen) }) {
                        Icon(if (state.historyOpen) Icons.AutoMirrored.Outlined.ArrowBack else Icons.Outlined.History,
                            stringResource(if (state.historyOpen) R.string.echo_back else R.string.echo_history), tint = colors.textPrimary)
                    }
                    IconButton(onClick = session::dismiss) {
                        Icon(Icons.Outlined.Close, stringResource(R.string.echo_close), tint = colors.textPrimary)
                    }
                }
                val panel = when {
                    state.historyOpen -> EchoPanel.History
                    state.phase == EchoPhase.Results -> EchoPanel.Matches
                    else -> EchoPanel.Orb
                }
                AnimatedContent(panel, label = "Echo panel") { page ->
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        when (page) {
                            EchoPanel.History -> {
                                if (state.history.isEmpty()) Text(stringResource(R.string.echo_empty_history),
                                    Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                                if (state.notice == R.string.echo_track_unavailable) EchoNotice(state)
                                state.history.forEach { track ->
                                    EchoTrackRow(track, { session.confirm(track, onPlay) })
                                }
                                if (melodyImporting) {
                                    Text(melodyProgress?.let { stringResource(R.string.echo_melody_import_progress, it) }
                                        ?: stringResource(R.string.echo_melody_import_pending), color = colors.textSecondary)
                                } else {
                                    melodyVersion?.let {
                                        Text(stringResource(R.string.echo_melody_version, it), color = colors.textSecondary)
                                    }
                                    if (melodyFailed) Text(stringResource(R.string.echo_melody_import_failed), color = colors.textSecondary)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        TextButton(onClick = { melodyPicker.launch(arrayOf("application/octet-stream", "application/vnd.wavtape.melody-index", "application/json")) }) {
                                            Text(stringResource(R.string.echo_melody_import))
                                        }
                                        if (melodyVersion != null || melodyPublisher) TextButton(onClick = {
                                            scope.launch {
                                                melodyLibrary.remove()
                                                melodyVersion = null
                                                melodyPublisher = false
                                            }
                                        }) { Text(stringResource(R.string.echo_melody_remove)) }
                                    }
                                }
                            }
                            EchoPanel.Matches -> {
                                EchoNotice(state)
                                state.matches.forEach { track ->
                                    EchoTrackRow(track,
                                        onPlay = { session.confirm(track, onPlay) },
                                        onQueue = { session.confirm(track, onQueue) },
                                        onFavorite = { session.confirm(track, onFavorite) })
                                }
                                TextButton(onClick = ::begin) { Text(stringResource(R.string.echo_retry)) }
                            }
                            EchoPanel.Orb -> {
                                EchoOrb(orbSize, visuals, state.phase, stringResource(
                                    if (state.phase == EchoPhase.Listening) R.string.echo_finish else R.string.echo_listen)) {
                                    if (state.phase == EchoPhase.Listening) session.finishListening() else begin()
                                }
                                EchoNotice(state)
                                Text(stringResource(R.string.echo_instruction), color = colors.textSecondary,
                                    textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (page != EchoPanel.History && state.notice == R.string.echo_mic_settings) {
                            TextButton(onClick = {
                                runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null))) }
                            }) { Text(stringResource(R.string.echo_open_settings)) }
                        }
                    }
                }
            }
        }
    }
    if (consentOpen) AlertDialog(onDismissRequest = { consentOpen = false },
        containerColor = colors.scaffoldBackground, tonalElevation = 0.dp,
        title = { Text(stringResource(R.string.echo_consent_title)) },
        text = { Text(stringResource(R.string.echo_consent)) },
        confirmButton = {
            TextButton(onClick = {
                consentOpen = false
                scope.launch {
                    try { session.saveConsent() } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: IOException) { /* Consent still covers this request. */ }
                    obtainPermission()
                }
            }) { Text(stringResource(R.string.echo_continue)) }
        },
        dismissButton = { TextButton(onClick = { consentOpen = false }) { Text(stringResource(R.string.echo_cancel)) } })
}

private sealed interface EchoPanel {
    data object Orb : EchoPanel
    data object Matches : EchoPanel
    data object History : EchoPanel
}

@Composable
private fun EchoNotice(state: EchoState) {
    val message = state.progress?.let { stringResource(state.notice, it) } ?: stringResource(state.notice)
    Text(message, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        color = LocalAppColors.current.textPrimary, textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
}

@Composable
private fun EchoTrackRow(
    track: MusicTrack,
    onPlay: () -> Unit,
    onQueue: (() -> Unit)? = null,
    onFavorite: (() -> Unit)? = null
) {
    val colors = LocalAppColors.current
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AsyncImage(model = rememberOptimizedImageRequest(track = track, targetSize = 128), contentDescription = null,
            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop)
        Column(Modifier.weight(1f)) {
            Text(track.fullTitle, color = colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall)
            Text(track.artist, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelMedium)
        }
        Row {
            IconButton(onClick = onPlay) {
                Icon(Icons.Outlined.PlayArrow, stringResource(R.string.echo_play, track.fullTitle), tint = colors.textPrimary)
            }
            onQueue?.let {
                IconButton(onClick = it) {
                    Icon(Icons.AutoMirrored.Outlined.QueueMusic, stringResource(R.string.echo_queue, track.fullTitle), tint = colors.textPrimary)
                }
            }
            onFavorite?.let {
                IconButton(onClick = it) {
                    Icon(Icons.Outlined.FavoriteBorder, stringResource(R.string.echo_favorite, track.fullTitle), tint = colors.textPrimary)
                }
            }
        }
    }
}
