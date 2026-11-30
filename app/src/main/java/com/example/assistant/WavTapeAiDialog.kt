package com.example.assistant

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.connections.AssistantConnection
import com.example.connections.ConnectionStore
import com.example.data.local.AppLanguage
import com.example.playback.AudioSignalPath
import com.example.ui.screens.settings.messageRes
import com.example.ui.theme.LocalAppColors
import com.example.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

private enum class AssistantPhase(val label: Int) {
    IDLE(R.string.assistant_idle), LISTENING(R.string.assistant_listening),
    THINKING(R.string.assistant_thinking), SPEAKING(R.string.assistant_speaking)
}

@Composable
internal fun WavTapeAiDialog(store: ConnectionStore, connection: AssistantConnection, player: PlayerViewModel,
    microphone: Mutex, onNavigate: (AssistantDestination) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val locale = remember { Locale.forLanguageTag(AppLanguage.catalogTag) }
    val speech = remember(context, locale) { AssistantSpeech(context.applicationContext, locale) }
    val commands = remember(connection.revision, locale, player, context) {
        AssistantCommands(player, store, connection, locale, AssistantSettings(context, player, store),
            AssistantNavigation(context, player, locale))
    }
    val latestDismiss by rememberUpdatedState(onDismiss)
    val latestNavigate by rememberUpdatedState(onNavigate)
    val profile by player.userProfile.collectAsStateWithLifecycle()
    val firstName = remember(profile.name) { AssistantProfile(profile, AppLanguage.catalogTag).firstName }
    val level = remember { MutableStateFlow(0f) }
    var phase by remember { mutableStateOf(AssistantPhase.IDLE) }
    var caption by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf<Int?>(null) }
    var input by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    var microphoneOn by remember { mutableStateOf(true) }

    fun stop() {
        job?.cancel()
        level.value = 0f
        phase = AssistantPhase.IDLE
    }

    fun start(text: String? = null) {
        val previous = job
        previous?.cancel()
        notice = null
        job = scope.launch {
            previous?.join()
            fun active() = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                store.state.value.assistant.let { it.available && it.revision == connection.revision }
            var next = text
            try {
                while (active()) {
                    ensureActive()
                    if (next == null) {
                        if (!microphoneOn) break
                        phase = AssistantPhase.LISTENING
                        val result = microphone.withLock {
                            speech.listen(duck = !AudioSignalPath.state.value.bitPerfectRequested,
                                onWords = { caption = it }, onLevel = { level.value = it })
                        }
                        when (result) {
                            is SpeechInput.Words -> next = result.text
                            SpeechInput.Silence -> break
                            SpeechInput.PackRequired -> { notice = R.string.assistant_offline_pack_required; break }
                            SpeechInput.Unavailable -> { notice = R.string.assistant_no_mic; break }
                        }
                    }
                    val words = next
                    level.value = 0f
                    if (!active()) break
                    phase = AssistantPhase.THINKING
                    val answer = commands.respond(words)
                    ensureActive()
                    if (!active()) break
                    if (answer.destination != null) {
                        latestNavigate(answer.destination)
                        latestDismiss()
                        break
                    }
                    caption = answer.text
                    if (!AudioSignalPath.state.value.bitPerfectRequested || !player.playerUiState.value.isPlaying) {
                        phase = AssistantPhase.SPEAKING
                        microphone.withLock {
                            speech.speak(answer.text, answer.english, store.state.value.assistant.voice,
                                if (answer.translate) locale else Locale.US) { level.value = it }
                        }
                    }
                    next = null
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: AssistantApiException) {
                notice = error.reason.messageRes
            } catch (_: Exception) {
                notice = R.string.assistant_network_failure
            } finally {
                level.value = 0f
                phase = AssistantPhase.IDLE
            }
        }
    }

    fun micGranted() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        microphoneOn = granted
        if (granted) start() else notice = R.string.assistant_mic_required
    }
    LaunchedEffect(connection.revision) {
        if (micGranted()) start() else permission.launch(Manifest.permission.RECORD_AUDIO)
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                stop()
                latestDismiss()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            job?.cancel()
        }
    }

    fun submit() {
        val text = input.trim()
        if (text.isNotEmpty()) {
            input = ""
            start(text)
        }
    }

    Dialog(onDismissRequest = { stop(); onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val colors = LocalAppColors.current
        Surface(Modifier.widthIn(max = 440.dp).fillMaxWidth(.92f).testTag("wavtape_ai_dialog"),
            shape = RoundedCornerShape(30.dp), color = colors.cardBackgroundElevated,
            border = BorderStroke(1.dp, colors.cardBorder), tonalElevation = 4.dp) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.assistant_name), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall,
                        color = colors.textPrimary)
                    IconButton(onClick = { stop(); onDismiss() }) {
                        Icon(Icons.Default.Close, stringResource(R.string.assistant_close), tint = colors.textPrimary)
                    }
                }
                AssistantOrb(level, phase)
                Text(stringResource(phase.label), color = colors.textSecondary, style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center)
                val message = notice?.let { stringResource(it) } ?: caption.ifBlank {
                    if (firstName.isBlank()) "" else stringResource(R.string.assistant_greeting, firstName)
                }
                if (message.isNotBlank()) Text(message, color = colors.textPrimary, style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag("assistant_caption"))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        if (phase == AssistantPhase.LISTENING) {
                            microphoneOn = false
                            stop()
                        } else if (micGranted()) {
                            microphoneOn = true
                            start()
                        } else notice = R.string.assistant_mic_required
                    }, modifier = Modifier.testTag("assistant_mic")) {
                        val listening = phase == AssistantPhase.LISTENING
                        Icon(if (listening) Icons.Default.MicOff else Icons.Default.Mic,
                            stringResource(if (listening) R.string.assistant_stop_mic else R.string.assistant_mic),
                            tint = colors.textPrimary)
                    }
                    OutlinedTextField(input, { input = it.take(420) }, Modifier.weight(1f).testTag("assistant_text"),
                        label = { Text(stringResource(R.string.assistant_prompt)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { submit() }))
                    IconButton(onClick = { submit() }, enabled = input.isNotBlank(), modifier = Modifier.testTag("assistant_send")) {
                        Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.assistant_send))
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistantOrb(level: MutableStateFlow<Float>, phase: AssistantPhase) {
    val colors = LocalAppColors.current
    val rms by level.collectAsStateWithLifecycle()
    val activity by animateFloatAsState(when (phase) {
        AssistantPhase.LISTENING -> .30f + rms * .65f
        AssistantPhase.SPEAKING -> .30f + rms * .65f
        AssistantPhase.THINKING -> .50f
        AssistantPhase.IDLE -> .16f
    }, tween(135), label = "assistant_orb_reaction")
    Canvas(Modifier.size(138.dp).testTag("assistant_orb")) {
        val radius = size.minDimension * (.24f + activity * .08f)
        drawCircle(Brush.radialGradient(listOf(colors.primaryAccent.copy(alpha = .35f + activity * .12f),
            colors.secondaryAccent.copy(alpha = 0f)), center, size.minDimension / 2))
        drawCircle(Brush.radialGradient(listOf(colors.textPrimary, colors.primaryAccent, colors.secondaryAccent),
            center = center - Offset(radius * .28f, radius * .32f), radius = radius * 1.4f), radius)
        for (index in 1..3) {
            drawCircle(colors.primaryAccent.copy(alpha = (.37f - index * .07f) * (.65f + activity * .35f)),
                radius * (1f + index * .15f), style = Stroke((2.1f - index * .35f).dp.toPx()))
        }
    }
}
