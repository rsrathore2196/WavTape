package com.example.assistant

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.example.connections.AssistantConnection
import com.example.connections.ConnectionStore
import com.example.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Composable
internal fun WavTapeAiHost(store: ConnectionStore, connection: AssistantConnection, player: PlayerViewModel,
    requested: Boolean, onOpen: () -> Unit, onNavigate: (AssistantDestination) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val microphone = remember { Mutex() }
    val latestOpen by rememberUpdatedState(onOpen)
    val latestDismiss by rememberUpdatedState(onDismiss)
    val wakeRevision = connection.wakeWordRevision

    LaunchedEffect(connection.available, requested) {
        if (requested && !connection.available) latestDismiss()
    }
    LaunchedEffect(lifecycle, wakeRevision, requested) {
        if (wakeRevision == null || requested) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Let the current screen and previous assistant turn finish releasing their resources.
            delay(350L)
            val detected = microphone.withLock { AssistantWakeWord.awaitPhrase(context) }
            if (detected && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                store.state.value.assistant.wakeWordRevision == wakeRevision && AssistantWakeWord.hasPermission(context)) {
                latestOpen()
            }
        }
    }

    if (requested && connection.available) {
        WavTapeAiDialog(store, connection, player, microphone, onNavigate, onDismiss)
    }
}
