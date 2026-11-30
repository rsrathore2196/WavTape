package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.R
import com.example.assistant.ListeningOverviewResult
import com.example.ui.theme.LocalAppColors

@Composable
internal fun ListeningOverviewDialog(load: suspend () -> ListeningOverviewResult, onDismiss: () -> Unit,
    available: Boolean = true) {
    val overview by produceState<ListeningOverviewResult?>(null) { value = load() }
    val colors = LocalAppColors.current
    val maxHeight = (LocalConfiguration.current.screenHeightDp * .78f).dp
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(28.dp), color = colors.cardBackgroundElevated,
            modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight).testTag("historic_overview_dialog")) {
            Column(Modifier.padding(horizontal = 22.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.historic_overview), Modifier.fillMaxWidth(), color = colors.textPrimary,
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(vertical = 14.dp).testTag("historic_overview_scroll"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.historic_overview_intro), color = colors.textSecondary, style = MaterialTheme.typography.bodyMedium)
                    when (val result = if (available) overview else ListeningOverviewResult.Unavailable) {
                        null -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally), color = colors.primaryAccent)
                        ListeningOverviewResult.Empty -> Text(stringResource(R.string.historic_overview_empty), color = colors.textPrimary)
                        ListeningOverviewResult.Unavailable -> Text(stringResource(R.string.historic_overview_error), color = colors.textPrimary)
                        is ListeningOverviewResult.Ready -> {
                            for ((title, text) in listOf(R.string.historic_overview_week to result.overview.week,
                                R.string.historic_overview_month to result.overview.month, R.string.historic_overview_mood to result.overview.mood,
                                R.string.historic_overview_energy to result.overview.listeningEnergy)) {
                                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(stringResource(title), color = colors.textPrimary, style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold)
                                    Text(text, color = colors.textSecondary, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().testTag("historic_overview_close")) {
                    Text(stringResource(R.string.ai_tools_close), color = colors.primaryAccent)
                }
            }
        }
    }
}
