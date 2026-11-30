package com.example.ui.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.assistant.AiFailure
import com.example.assistant.AssistantApiException
import com.example.assistant.AssistantSpeechPacks
import com.example.assistant.GeminiAssistant
import com.example.connections.AssistantConnection
import com.example.connections.AssistantVoice
import com.example.connections.ConnectionStore
import com.example.recommendation.PersonalRecommendations
import com.example.ui.theme.LocalAppColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun WavTapeAiSettings(store: ConnectionStore, state: AssistantConnection, ready: Boolean) {
    val context = LocalContext.current
    val colors = LocalAppColors.current
    val service = ConnectionService.WavTapeAi
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<AiFailure?>(null) }
    val packs by AssistantSpeechPacks.status.collectAsStateWithLifecycle()
    LaunchedEffect(context, state.connected) {
        if (state.connected) AssistantSpeechPacks.restoreStatus(context)
    }

    fun update(change: suspend () -> Unit) {
        if (busy) return
        busy = true
        failure = null
        scope.launch {
            try { change() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: AssistantApiException) { failure = error.reason }
            catch (_: Exception) { failure = AiFailure.NETWORK }
            finally { busy = false }
        }
    }

    ConnectionCard(service, stringResource(R.string.assistant_description),
        title = stringResource(R.string.assistant_configure),
        onOpen = if (ready && !busy) ({ failure = null; open = true }) else null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.weight(1f)) {
                Surface(shape = RoundedCornerShape(50), color = Color(0xFF142033)) {
                    Text(stringResource(if (state.connected) R.string.assistant_connected else R.string.assistant_not_connected),
                        color = if (state.connected) Color(0xFF22C55E) else Color.White,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp).testTag("assistant_connection_status"),
                        style = MaterialTheme.typography.labelMedium)
                }
            }
            Switch(state.available, onCheckedChange = { enabled ->
                update {
                    store.change { current -> current.copy(assistant = current.assistant.copy(enabled = enabled)) }
                    if (!enabled) PersonalRecommendations.get(context).clearAssistantRecommendations()
                }
            }, enabled = ready && state.connected && !busy, modifier = Modifier.testTag("assistant_enable"),
                colors = SwitchDefaults.colors(checkedTrackColor = service.button, checkedThumbColor = Color.White))
        }
        Text(stringResource(R.string.assistant_voice), color = colors.textSecondary, style = MaterialTheme.typography.labelMedium)
        SingleChoiceSegmentedButtonRow {
            AssistantVoice.entries.forEachIndexed { index, voice ->
                val label = if (voice == AssistantVoice.FEMALE) R.string.assistant_female else R.string.assistant_male
                SegmentedButton(selected = state.voice == voice,
                    shape = SegmentedButtonDefaults.itemShape(index, AssistantVoice.entries.size),
                    onClick = { update { store.change { it.copy(assistant = it.assistant.copy(voice = voice)) } } },
                    label = { Text(stringResource(label)) }, enabled = ready && !busy,
                    modifier = Modifier.testTag("assistant_voice_${voice.name.lowercase()}"))
            }
        }
        if (state.connected) {
            when (val current = packs) {
                AssistantSpeechPacks.Status.Ready -> Text(stringResource(R.string.assistant_packs_ready), color = colors.textSecondary)
                is AssistantSpeechPacks.Status.Downloading -> Text(stringResource(R.string.assistant_packs_installing, current.percent),
                    color = colors.textSecondary)
                else -> {
                    Text(stringResource(R.string.assistant_packs_description),
                        color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
                    ConnectionActionButton(stringResource(R.string.assistant_packs),
                        onClick = { scope.launch { AssistantSpeechPacks.downloadAll(context.applicationContext) } })
                    if (current == AssistantSpeechPacks.Status.Failed) Text(stringResource(R.string.assistant_packs_failed),
                        color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (!open) failure?.let { Text(stringResource(it.messageRes), color = colors.textSecondary) }
    }

    if (open) {
        var key by remember { mutableStateOf("") }
        var adult by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!busy) open = false },
            shape = RoundedCornerShape(26.dp),
            containerColor = colors.cardBackgroundElevated,
            title = { Text(stringResource(R.string.assistant_configure), color = colors.textPrimary) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.assistant_connection_notice), color = colors.textSecondary)
                    OutlinedTextField(key, { key = it.take(512) },
                        label = { Text(stringResource(R.string.assistant_key)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true, enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("assistant_key"))
                    Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { adult = !adult },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Checkbox(adult, onCheckedChange = null, enabled = !busy)
                        Text(stringResource(R.string.assistant_adult), color = colors.textPrimary,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    failure?.let { Text(stringResource(it.messageRes), color = colors.textPrimary) }
                }
            },
            confirmButton = {
                CompositionLocalProvider(LocalConnectionService provides service) {
                    ConnectionActionButton(stringResource(if (state.connected) R.string.assistant_replace else R.string.assistant_connect),
                        enabled = adult && key.isNotBlank() && !busy, primary = true, modifier = Modifier.testTag("assistant_connect"),
                        onClick = {
                            val provided = key.trim()
                            update {
                                GeminiAssistant.validate(provided)
                                store.change { current ->
                                    current.copy(assistant = current.assistant.copy(key = provided, revision = UUID.randomUUID().toString(),
                                        verified = true, enabled = if (current.assistant.connected) current.assistant.enabled else true))
                                }
                                PersonalRecommendations.get(context).clearAssistantRecommendations()
                                key = ""
                                open = false
                            }
                        })
                }
            },
            dismissButton = {
                if (state.key.isNotEmpty()) TextButton(enabled = !busy, onClick = {
                    update {
                        store.change { it.copy(assistant = AssistantConnection(voice = it.assistant.voice)) }
                        PersonalRecommendations.get(context).clearAssistantRecommendations()
                        open = false
                    }
                }) { Text(stringResource(R.string.assistant_remove)) }
            }
        )
    }
}

internal val AiFailure.messageRes: Int
    get() = when (this) {
        AiFailure.KEY -> R.string.assistant_key_failure
        AiFailure.REGION -> R.string.assistant_region_failure
        AiFailure.QUOTA -> R.string.assistant_quota_failure
        AiFailure.MODEL -> R.string.assistant_model_failure
        AiFailure.NETWORK -> R.string.assistant_network_failure
        AiFailure.RESPONSE -> R.string.assistant_response_failure
    }
