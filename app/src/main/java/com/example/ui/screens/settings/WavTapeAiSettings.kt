package com.example.ui.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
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
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.assistant.AiFailure
import com.example.assistant.AssistantApiException
import com.example.assistant.GeminiAssistant
import com.example.connections.AssistantConnection
import com.example.connections.ConnectionStore
import com.example.recommendation.PersonalRecommendations
import com.example.ui.theme.accentIconTint
import com.example.ui.theme.LocalAppColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

private const val AI_LEGAL_DOCS = "https://github.com/rsrathore2196/WavTape/blob/main/docs/"

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun WavTapeAiSettings(store: ConnectionStore, state: AssistantConnection, ready: Boolean) {
    val context = LocalContext.current
    val colors = LocalAppColors.current
    val service = ConnectionService.WavTapeAi
    val scope = rememberCoroutineScope()
    val servingModels by GeminiAssistant.servingModels.collectAsState()
    val servingModel = servingModels[state.revision].takeIf { state.connected }
    var open by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<AiFailure?>(null) }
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
                    Text(when {
                        servingModel != null -> stringResource(R.string.assistant_connected_model, servingModel)
                        state.connected -> stringResource(R.string.assistant_connected)
                        else -> stringResource(R.string.assistant_not_connected)
                    }, color = if (state.connected) Color(0xFF22C55E) else Color.White,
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
        if (!open) failure?.let { Text(stringResource(it.messageRes), color = colors.textSecondary) }
    }

    if (open) {
        var key by remember { mutableStateOf("") }
        var adult by remember { mutableStateOf(false) }
        val dialogShape = RoundedCornerShape(26.dp)
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        val submitConnect: () -> Unit = {
            val provided = key.trim()
            update {
                val model = GeminiAssistant.validate(provided)
                val revision = UUID.randomUUID().toString()
                store.change { current ->
                    current.copy(assistant = current.assistant.copy(key = provided, revision = revision,
                        verified = true, enabled = if (current.assistant.connected) current.assistant.enabled else true))
                }
                GeminiAssistant.recordModel(revision, model)
                PersonalRecommendations.get(context).clearAssistantRecommendations()
                key = ""
                open = false
            }
        }
        if (landscape) {
            com.example.ui.util.LandscapeSettingsDialog(
                onDismissRequest = { if (!busy) open = false },
                maxWidth = 580.dp,
                shape = dialogShape,
                containerColor = colors.scaffoldBackground,
                border = service.popupOutline(),
                title = {
                    Text(
                        stringResource(R.string.assistant_configure),
                        color = colors.textPrimary,
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                actions = {
                    if (state.key.isNotEmpty()) {
                        TextButton(enabled = !busy, onClick = {
                            update {
                                store.change { it.copy(assistant = AssistantConnection()) }
                                PersonalRecommendations.get(context).clearAssistantRecommendations()
                                open = false
                            }
                        }) { Text(stringResource(R.string.assistant_remove)) }
                    }
                    TextButton(enabled = !busy, onClick = { open = false }) {
                        Text(stringResource(R.string.action_cancel), color = colors.textSecondary)
                    }
                    CompositionLocalProvider(LocalConnectionService provides service) {
                        ConnectionActionButton(
                            stringResource(if (state.connected) R.string.assistant_replace else R.string.assistant_connect),
                            enabled = adult && key.isNotBlank() && !busy,
                            primary = true,
                            modifier = Modifier.testTag("assistant_connect"),
                            onClick = submitConnect
                        )
                    }
                }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.assistant_connection_notice), color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        key,
                        { key = it.take(512) },
                        label = { Text(stringResource(R.string.assistant_key)) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("assistant_key")
                    )
                    Row(
                        Modifier.fillMaxWidth().clickable(enabled = !busy) { adult = !adult },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Checkbox(adult, onCheckedChange = null, enabled = !busy)
                        Text(
                            stringResource(R.string.assistant_adult),
                            color = colors.textPrimary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    AssistantLegalLinks()
                    failure?.let { Text(stringResource(it.messageRes), color = colors.textPrimary) }
                }
            }
        } else {
            AlertDialog(
                tonalElevation = 0.dp,
                onDismissRequest = { if (!busy) open = false },
                modifier = Modifier.border(service.popupOutline(), dialogShape),
                shape = dialogShape,
                containerColor = LocalAppColors.current.scaffoldBackground,
                title = { Text(stringResource(R.string.assistant_configure), color = colors.textPrimary) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.assistant_connection_notice), color = colors.textSecondary, style = MaterialTheme.typography.bodySmall)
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
                        AssistantLegalLinks()
                        failure?.let { Text(stringResource(it.messageRes), color = colors.textPrimary) }
                    }
                },
                confirmButton = {
                    CompositionLocalProvider(LocalConnectionService provides service) {
                        ConnectionActionButton(stringResource(if (state.connected) R.string.assistant_replace else R.string.assistant_connect),
                            enabled = adult && key.isNotBlank() && !busy, primary = true, modifier = Modifier.testTag("assistant_connect"),
                            onClick = submitConnect)
                    }
                },
                dismissButton = {
                    if (state.key.isNotEmpty()) TextButton(enabled = !busy, onClick = {
                        update {
                            store.change { it.copy(assistant = AssistantConnection()) }
                            PersonalRecommendations.get(context).clearAssistantRecommendations()
                            open = false
                        }
                    }) { Text(stringResource(R.string.assistant_remove)) }
                }
            )
        }
    }
}

@Composable
internal fun AssistantLegalLinks() {
    val colors = LocalAppColors.current
    val agreement = stringResource(R.string.assistant_user_agreement)
    val privacy = stringResource(R.string.assistant_privacy_policy)
    val notice = stringResource(R.string.assistant_legal_notice, agreement, privacy)
    val linkStyle = TextLinkStyles(style = SpanStyle(color = accentIconTint(), textDecoration = TextDecoration.Underline))
    val text = remember(notice, agreement, privacy, linkStyle) {
        buildAnnotatedString {
            append(notice)
            val agreementStart = notice.indexOf(agreement)
            val privacyStart = notice.indexOf(privacy)
            if (agreementStart >= 0) addLink(LinkAnnotation.Url(AI_LEGAL_DOCS + "user-agreement.md", linkStyle),
                agreementStart, agreementStart + agreement.length)
            if (privacyStart >= 0) addLink(LinkAnnotation.Url(AI_LEGAL_DOCS + "privacy-policy.md", linkStyle),
                privacyStart, privacyStart + privacy.length)
        }
    }
    Text(text, color = colors.textSecondary, style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.testTag("assistant_legal_links"))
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
