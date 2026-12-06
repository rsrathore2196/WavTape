package com.example.ui.components

import android.content.res.Configuration
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.example.playback.SleepTimerManager
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.input.pointer.pointerInput
import com.example.ui.util.landscapeDialogSafePadding
import com.example.ui.util.landscapeSafeHorizontalPadding
import kotlinx.coroutines.delay

private val sleepTimerMinutes = listOf(listOf(5, 15, 30), listOf(45, 60, 90))

@Composable
fun SleepTimerDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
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

    val seconds = (remaining + 999L) / 1000L
    val status = if (deadline > 0L) "Playback stops in ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
        else "Pause playback automatically"
    val shape = RoundedCornerShape(22.dp)
    Dialog(
        onDismissRequest = onDismiss,
        properties = if (landscape) {
            DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        } else {
            DialogProperties(usePlatformDefaultWidth = true)
        }
    ) {
        KeepPlayerPopupWindowClear()
        PlayerPopupTheme(PlayerGlassPopupColors) {
            Box(
                modifier = if (landscape) {
                    Modifier.fillMaxSize()
                        .pointerInput(onDismiss) { detectTapGestures { onDismiss() } }
                        .landscapeDialogSafePadding(minHorizontal = 24.dp, minVertical = 12.dp)
                } else Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = shape,
                    color = playerPopupSurfaceColor(),
                    contentColor = Color.White,
                    modifier = Modifier.widthIn(max = if (landscape) 460.dp else 360.dp)
                        .fillMaxWidth()
                        .then(if (landscape) Modifier.pointerInput(Unit) { detectTapGestures { /* keep taps inside */ } } else Modifier)
                        .testTag("sleep_timer_popup")
                        .playerPopupGlass(shape)
                ) {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState())
                            .padding(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                            Box(
                                modifier = Modifier.size(38.dp).playerPopupInsetGlass(CircleShape, emphasized = true),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Bedtime,
                                    contentDescription = null,
                                    modifier = Modifier.size(19.dp).playerPopupControlContrast(),
                                    tint = Color.White
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Sleep Timer", style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.playerPopupControlContrast())
                                Text(status, style = MaterialTheme.typography.bodySmall, color = Color.White,
                                    modifier = Modifier.playerPopupControlContrast())
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            sleepTimerMinutes.forEach { row ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    row.forEach { minutes ->
                                        val tile = RoundedCornerShape(12.dp)
                                        Surface(
                                            onClick = {
                                                SleepTimerManager.start(context, minutes * 60_000L)
                                                onDismiss()
                                            },
                                            shape = tile,
                                            color = Color.Transparent,
                                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                                .playerPopupInsetGlass(tile).testTag("sleep_timer_duration_$minutes")
                                        ) {
                                            Box(Modifier.padding(horizontal = 3.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
                                                Text("$minutes min", color = Color.White, textAlign = TextAlign.Center,
                                                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.playerPopupControlContrast())
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            if (deadline > 0L) {
                                TextButton(onClick = {
                                    SleepTimerManager.cancel()
                                    onDismiss()
                                }) {
                                    Text("Cancel Timer", color = Color.White, modifier = Modifier.playerPopupControlContrast())
                                }
                            }
                            TextButton(onClick = onDismiss) {
                                Text("Close", color = Color.White, modifier = Modifier.playerPopupControlContrast())
                            }
                        }
                    }
                }
            }
        }
    }
}
