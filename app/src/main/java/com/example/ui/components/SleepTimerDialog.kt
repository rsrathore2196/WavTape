package com.example.ui.components

import android.content.res.Configuration
import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.example.playback.SleepTimerManager
import com.example.ui.util.landscapeSafeHorizontalPadding
import kotlinx.coroutines.delay

@Composable
fun SleepTimerDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val colors = rememberPlayerPopupColors()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(context) { SleepTimerManager.initialize(context) }
    val deadline by SleepTimerManager.deadline.collectAsStateWithLifecycle()
    var remaining by remember(deadline) { mutableLongStateOf((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)) }
    LaunchedEffect(deadline, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (deadline > 0L) {
                remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                if (remaining == 0L) break
                delay(1_000L)
            }
        }
    }
    PlayerPopupTheme(colors) {
        val seconds = (remaining + 999L) / 1000L
        val statusText = if (deadline > 0L) "Playback stops in ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
            else "Pause playback automatically after:"
        if (landscape) {
            Dialog(
                onDismissRequest = onDismiss,
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .landscapeSafeHorizontalPadding(true)
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = colors.cardBackground,
                        border = BorderStroke(1.dp, colors.cardBorder.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .widthIn(max = 460.dp)
                            .fillMaxWidth()
                            .testTag("sleep_timer_popup")
                    ) {
                        Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Sleep Timer",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = colors.textPrimary
                                )
                                Text(
                                    statusText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (deadline > 0L) colors.primaryAccent else colors.textSecondary
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(5, 15, 30, 45, 60, 90).chunked(3).forEach { rowItems ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        rowItems.forEach { minutes ->
                                            Surface(
                                                onClick = { SleepTimerManager.start(context, minutes * 60_000L); onDismiss() },
                                                shape = RoundedCornerShape(14.dp),
                                                color = colors.chipBackground.copy(alpha = 0.7f),
                                                border = BorderStroke(1.dp, colors.cardBorder.copy(alpha = 0.45f)),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 48.dp)
                                            ) {
                                                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)) {
                                                    Text(
                                                        "$minutes min",
                                                        color = colors.textPrimary,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontWeight = FontWeight.SemiBold
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                if (deadline > 0L) TextButton(onClick = { SleepTimerManager.cancel(); onDismiss() }) {
                                    Text("Cancel Timer", color = colors.primaryAccent)
                                }
                                TextButton(onClick = onDismiss) { Text("Close", color = colors.textSecondary) }
                            }
                        }
                    }
                }
            }
        } else {
            Dialog(onDismissRequest = onDismiss) {
                Surface(shape = RoundedCornerShape(22.dp), color = colors.cardBackground,
                    modifier = Modifier.fillMaxWidth().testTag("sleep_timer_popup")) {
                    Column(Modifier.padding(20.dp)) {
                        Text("Sleep Timer", style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold, color = colors.textPrimary)
                        Spacer(Modifier.height(8.dp))
                        Text(statusText,
                            style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                        Spacer(Modifier.height(8.dp))
                        listOf(5, 15, 30, 45, 60, 90).forEach { minutes ->
                            TextButton(onClick = { SleepTimerManager.start(context, minutes * 60_000L); onDismiss() },
                                modifier = Modifier.fillMaxWidth()) {
                                Text("$minutes minutes", color = colors.textPrimary,
                                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            if (deadline > 0L) TextButton(onClick = { SleepTimerManager.cancel(); onDismiss() }) {
                                Text("Cancel Timer", color = colors.primaryAccent)
                            }
                            TextButton(onClick = onDismiss) { Text("Close", color = colors.textSecondary) }
                        }
                    }
                }
            }
        }
    }
}
