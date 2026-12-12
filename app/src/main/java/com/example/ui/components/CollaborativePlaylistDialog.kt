package com.example.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.data.local.CollaborativePlaylist
import com.example.data.local.CollaborativePlaylistStore
import com.example.data.local.PlaylistWithTracks
import com.example.data.remote.CatalogHttpException
import com.example.ui.theme.LocalAppColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

@Composable
internal fun CollaborativePlaylistDialog(
    store: CollaborativePlaylistStore,
    playlist: PlaylistWithTracks?,
    close: () -> Unit,
    opened: (Long) -> Unit
) {
    val context = LocalContext.current
    val colors = LocalAppColors.current
    val id = playlist?.playlist?.playlistId
    val binding by remember(id, store) { id?.let(store::observe) ?: flowOf(null) }
        .collectAsState(initial = null as CollaborativePlaylist?)
    val details = remember(binding) { store.details(binding) }
    val scope = rememberCoroutineScope()
    var configured by remember { mutableStateOf<Boolean?>(null) }
    var address by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var invitation by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf("") }
    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try { action() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failed: CatalogHttpException) {
                error = when (failed.status) {
                    401, 403 -> "This device does not have access."
                    404 -> "The invitation or playlist is unavailable."
                    429 -> "The server is busy. Try again shortly."
                    else -> "The collaboration server could not complete this request."
                }
            }
            catch (invalid: IllegalArgumentException) { error = invalid.message ?: "Check the information and try again." }
            catch (invalid: IllegalStateException) { error = invalid.message ?: "This request could not be completed." }
            catch (_: Exception) { error = "Check the server address and network connection." }
            finally { busy = false }
        }
    }
    LaunchedEffect(store) {
        run { configured = store.configured() }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() }, containerColor = colors.scaffoldBackground,
        shape = RoundedCornerShape(24.dp), tonalElevation = 0.dp,
        title = { Text(if (id == null) "Join a playlist" else "Collaborative playlist") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    configured == null && busy -> Text("Loading…")
                    configured != true -> {
                        Text("Use the HTTPS collaboration server shared by your group. Only public track IDs, titles and artists are synchronized.")
                        OutlinedTextField(address, { address = it }, label = { Text("Server URL") }, singleLine = true)
                        OutlinedTextField(name, { name = it.take(56) }, label = { Text("Display name") }, singleLine = true)
                        TextButton(enabled = !busy && address.isNotBlank() && name.isNotBlank(), onClick = {
                            run { store.register(address, name); configured = true }
                        }) { Text("Connect") }
                    }
                    id == null -> {
                        OutlinedTextField(code, { code = it.take(96) }, label = { Text("Invitation code") }, singleLine = true)
                        TextButton(enabled = !busy && code.isNotBlank(), onClick = { run {
                            val joined = store.join(code)
                            close()
                            opened(joined)
                        } }) { Text("Join") }
                        TextButton(enabled = !busy, onClick = { configured = false }) { Text("Change server") }
                    }
                    details == null -> {
                        Text("Share this playlist’s public catalogue tracks with invited listeners.")
                        TextButton(enabled = !busy, onClick = { run { store.enable(requireNotNull(playlist)) } }) { Text("Enable collaboration") }
                    }
                    else -> {
                        Text(details.role.replaceFirstChar(Char::uppercase))
                        if (details.hasPendingEdits) Text("Edits waiting to sync")
                        if (details.problem.isNotBlank()) {
                            Text(details.problem)
                            TextButton(enabled = !busy, onClick = { run { store.recheck(id) } }) { Text("Refresh from server") }
                        } else TextButton(enabled = !busy, onClick = { run { store.sync(id) } }) { Text("Sync now") }

                        if (details.role == "owner") {
                            TextButton(enabled = !busy, onClick = { run { invitation = store.invitation(id, "editor") } }) {
                                Text("New editor invitation")
                            }
                            TextButton(enabled = !busy, onClick = { run { invitation = store.invitation(id, "viewer") } }) {
                                Text("New viewer invitation")
                            }
                            if (invitation.isNotEmpty()) {
                                Text("Valid for 24 hours. Creating another invitation revokes this one.")
                                TextButton(onClick = {
                                    context.getSystemService(ClipboardManager::class.java)
                                        ?.setPrimaryClip(ClipData.newPlainText("WavTape playlist invitation", invitation).apply {
                                            description.extras = android.os.PersistableBundle().apply {
                                                putBoolean("android.content.extra.IS_SENSITIVE", true)
                                            }
                                        })
                                }) { Text("Copy invitation code") }
                            }
                            for (member in details.members) {
                                Text("${member.name} • ${member.role}")
                                if (member.role != "owner") {
                                    val newRole = if (member.role == "editor") "viewer" else "editor"
                                    TextButton(enabled = !busy, onClick = { run { store.changeMember(id, member.id, newRole) } }) {
                                        Text("Make $newRole")
                                    }
                                    TextButton(enabled = !busy, onClick = { run { store.changeMember(id, member.id, "revoke"); invitation = "" } }) {
                                        Text("Revoke access")
                                    }
                                }
                            }
                            TextButton(enabled = !busy, onClick = { confirm = "disable" }) { Text("Disable collaboration") }
                            if (details.problem.isNotBlank()) TextButton(enabled = !busy, onClick = { confirm = "detach" }) {
                                Text("Keep local copy")
                            }
                        } else {
                            details.members.forEach { Text("${it.name} • ${it.role}") }
                            TextButton(enabled = !busy, onClick = { confirm = "detach" }) { Text("Keep local copy") }
                        }
                    }
                }
                error?.let { Text(it, color = colors.textSecondary) }
            }
        },
        confirmButton = { TextButton(onClick = close, enabled = !busy) { Text("Done") } }
    )

    if (confirm.isNotEmpty() && id != null) {
        val disable = confirm == "disable"
        AlertDialog(
            onDismissRequest = { confirm = "" }, containerColor = colors.scaffoldBackground,
            title = { Text(if (disable) "Disable collaboration?" else "Keep a local copy?") },
            text = { Text(if (disable) "Invitations and other participants’ access will be revoked. Your device keeps the current playlist."
                else if (details?.role == "owner") "The server copy may remain shared. This device keeps its local copy."
                else "Your copy stops receiving updates from the shared playlist.") },
            confirmButton = { TextButton(onClick = {
                confirm = ""
                run {
                    if (disable) store.disable(id) else store.detach(id)
                    close()
                }
            }) { Text(if (disable) "Disable" else "Keep copy") } },
            dismissButton = { TextButton(onClick = { confirm = "" }) { Text("Cancel") } }
        )
    }
}
