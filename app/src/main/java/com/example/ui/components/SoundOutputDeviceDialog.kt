package com.example.ui.components

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import com.example.ui.util.landscapeDialogSafePadding
import android.media.AudioManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeMute
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Earbuds
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.example.playback.nativeaudio.UsbVolumeIntent
import com.example.playback.AudioDeviceCategory
import com.example.playback.AudioDeviceManager
import com.example.playback.SoundOutputDevice
import com.example.performance.AppDispatchers
import com.example.ui.theme.LocalAppColors
import com.example.ui.util.landscapeSafeHorizontalPadding
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Connected output picker with immediate routing and media-volume controls. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun SoundOutputDeviceDialog(
    devices: List<SoundOutputDevice>,
    onSelectDevice: (Int) -> Unit,
    origin: Rect? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val latestDismiss by rememberUpdatedState(onDismiss)
    val appColors = PlayerGlassPopupColors
    val glassEnabled = LocalDynamicGlassEnabled.current

    // Read the platform's volume before revealing the panel, without blocking its host window.
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val initialVolume by produceState<Pair<Int, Int>?>(null, audioManager) {
        value = withContext(AppDispatchers.Io) {
            val maximum = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maximum) to maximum
        }
    }
    val (initial, localMaxVolume) = initialVolume ?: return
    val castState by com.example.playback.WavTapeConnect.state.collectAsState()
    val castSdk by com.example.playback.WavTapeConnect.sdk.collectAsState()
    val maxVolume = if (castState.active) 100 else localMaxVolume
    var remoteVolume by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(castState.active, castSdk) {
        remoteVolume = null
        while (castState.active) {
            val receiver = castSdk?.sessionManager?.currentCastSession ?: break
            remoteVolume = runCatching { if (receiver.isMute) 0f else receiver.volume.toFloat() }.getOrNull()
            kotlinx.coroutines.delay(550)
        }
    }
    var currentVolume by remember { mutableIntStateOf(initial) }
    val volumeScope = rememberCoroutineScope()
    val dacVolume by UsbVolumeIntent.hardwareVolume.collectAsState()
    val displayedVolume = if (castState.active) remoteVolume ?: 0f else dacVolume ?: currentVolume.toFloat() / maxVolume
    fun applyVolume(level: Int) {
        if (castState.active) {
            val receiver = castSdk?.sessionManager?.currentCastSession ?: return
            runCatching {
                receiver.volume = level / 100.0
                if (receiver.isMute && level > 0) receiver.isMute = false
            }
            return
        }
        if (dacVolume != null && UsbVolumeIntent.setHardware(level.toFloat() / maxVolume)) return
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
        currentVolume = level
    }

    // Synchronize slider with hardware volume changes
    DisposableEffect(context) {
        val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                try {
                    val stream = intent?.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1) ?: -1
                    if (stream != -1 && stream != AudioManager.STREAM_MUSIC) return
                    val volume = intent?.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1) ?: -1
                    if (volume >= 0) currentVolume = volume.coerceIn(0, localMaxVolume)
                    else volumeScope.launch {
                        val observed = currentVolume
                        val actual = withContext(AppDispatchers.Io) { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }
                        if (currentVolume == observed) currentVolume = actual.coerceIn(0, localMaxVolume)
                    }
                } catch (_: Exception) {}
            }
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: Exception) {}
        }
    }

    // Native Bluetooth Permission Flow
    var hasBluetoothPermission by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasBluetoothPermission = isGranted
        if (isGranted) {
            AudioDeviceManager.refreshDevices(context)
        }
    }

    // Check permission on initial mount
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBluetoothPermission) {
            permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            AudioDeviceManager.refreshDevices(context)
        }
    }

    // One transition owns every layer; dismissal waits for its actual completion.
    var isClosing by remember { mutableStateOf(false) }
    val dialogCenter = remember { mutableStateOf(Offset.Unspecified) }
    val isMounted by remember { androidx.compose.runtime.derivedStateOf { dialogCenter.value != Offset.Unspecified } }

    val closeWithAnimation: () -> Unit = {
        if (!isClosing) {
            isClosing = true
        }
    }

    BackHandler(enabled = true) {
        closeWithAnimation()
    }

    val isPresented = isMounted && !isClosing
    val presentation = updateTransition(isPresented, label = "output_dialog_presentation")
    PrioritizePlayerPopupMotion(presentation.currentState != !isClosing || presentation.isRunning)

    val expansion = presentation.animateFloat(
        transitionSpec = { tween(if (targetState) 300 else 240, easing = FastOutSlowInEasing) },
        label = "output_expansion"
    ) { if (it) 1f else 0f }

    val opacity = presentation.animateFloat(
        transitionSpec = { tween(if (targetState) 220 else 180, easing = if (targetState) LinearOutSlowInEasing else FastOutLinearInEasing) },
        label = "output_opacity"
    ) { if (it) 1.0f else 0.0f }

    LaunchedEffect(isClosing, presentation) {
        if (isClosing) {
            snapshotFlow { !presentation.isRunning && !presentation.currentState }.first { it }
            latestDismiss()
        }
    }

    Dialog(
        onDismissRequest = { closeWithAnimation() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        KeepPlayerPopupWindowClear(disableWindowAnimations = true)
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        val containerSafeModifier = if (landscape) {
            Modifier.landscapeDialogSafePadding(
                minHorizontal = 12.dp,
                minVertical = 12.dp,
                symmetricHorizontal = true
            )
        } else {
            Modifier.landscapeSafeHorizontalPadding(false).padding(WindowInsets.safeDrawing.asPaddingValues())
        }
        PlayerPopupTheme(appColors) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .then(containerSafeModifier)
                    .onGloballyPositioned { dialogCenter.value = it.centerOnScreen() }
                    .pointerInput(Unit) { detectTapGestures { closeWithAnimation() } },
                contentAlignment = Alignment.Center
            ) {
                val metrics = com.example.ui.util.rememberAdaptivePopupMetrics(maxWidth, maxHeight)
                val useTwoPane = landscape && maxWidth >= 500.dp
                val dialogShape = RoundedCornerShape(24.dp)
                val maxDialogWidth = when {
                    useTwoPane && devices.size <= 1 -> 500.dp
                    useTwoPane -> (maxWidth * 0.80f).coerceIn(500.dp.coerceAtMost(maxWidth), 580.dp.coerceAtMost(maxWidth))
                    landscape -> 400.dp.coerceAtMost(maxWidth)
                    else -> metrics.maxDialogWidth(344.dp)
                }
                val maxDialogHeight = if (landscape) (maxHeight - 16.dp).coerceAtLeast(160.dp).coerceAtMost(340.dp)
                    else metrics.maxDialogHeight(heightFraction = 0.86f)

                @Composable
                fun BluetoothPermissionBanner() {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBluetoothPermission) {
                        val permissionShape = RoundedCornerShape(16.dp)
                        Surface(
                            shape = permissionShape,
                            color = Color.Transparent,
                            modifier = Modifier.fillMaxWidth().playerPopupInsetGlass(permissionShape)
                                .clickable { permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT) }
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Bluetooth, null, tint = Color.White, modifier = Modifier.size(20.dp).playerPopupControlContrast())
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text("Allow Bluetooth access", color = Color.White, fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold)
                                    Text("Show connected device details", color = Color.White, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }

                @Composable
                fun VolumeControlPanel(compactLandscape: Boolean = false) {
                    val volumeShape = RoundedCornerShape(16.dp)
                    val barHeight = if (compactLandscape) 52.dp else 48.dp
                    Surface(shape = volumeShape, color = Color.Transparent,
                        modifier = Modifier.playerPopupInsetGlass(volumeShape).testTag("device_output_volume_panel")) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(barHeight),
                            verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = {
                                val newVolume = if (displayedVolume > 0f) 0 else (maxVolume * 0.4f).roundToInt()
                                // Unmute requests can only restore the current attenuated gain.
                                if (castState.active) {
                                    if (remoteVolume != null) castSdk?.sessionManager?.currentCastSession?.let { receiver ->
                                        runCatching { receiver.isMute = !receiver.isMute }
                                    }
                                } else if (dacVolume == null || newVolume == 0) applyVolume(newVolume)
                                else UsbVolumeIntent.unmuteHardware()
                            }, modifier = Modifier.size(40.dp)) {
                                Icon(
                                    when {
                                        displayedVolume == 0f -> Icons.AutoMirrored.Filled.VolumeMute
                                        displayedVolume < 0.5f -> Icons.AutoMirrored.Filled.VolumeDown
                                        else -> Icons.AutoMirrored.Filled.VolumeUp
                                    },
                                    if (displayedVolume > 0f) "Mute" else "Unmute",
                                    tint = Color.White, modifier = Modifier.size(18.dp).playerPopupControlContrast()
                                )
                            }
                            AppSlider(
                                value = displayedVolume * maxVolume,
                                onValueChange = { value ->
                                    val volume = value.roundToInt().coerceIn(0, maxVolume)
                                    if (volume != (displayedVolume * maxVolume).roundToInt()) applyVolume(volume)
                                },
                                valueRange = 0f..maxVolume.toFloat(),
                                partTagPrefix = "device_output_volume",
                                modifier = Modifier.weight(1f).height(barHeight)
                                    .playerPopupControlContrast(translucent = true).testTag("device_output_volume_slider")
                                    .semantics { contentDescription = when {
                                        castState.active -> "Cast volume"
                                        dacVolume != null -> "USB DAC volume"
                                        else -> "Output volume"
                                    } }
                            )
                            if (!compactLandscape) {
                                Spacer(Modifier.width(8.dp))
                                Text("${(displayedVolume * 100).roundToInt()}%",
                                    color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium,
                                    textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.widthIn(min = 34.dp))
                            }
                        }
                    }
                }

                Surface(
                    shape = dialogShape,
                    color = playerPopupSurfaceColor(),
                    modifier = Modifier
                        .padding(
                            horizontal = if (landscape) 12.dp else if (metrics.isCompactWidth) 12.dp else 20.dp,
                            vertical = if (landscape) 8.dp else 0.dp
                        )
                        .widthIn(max = maxDialogWidth)
                        .fillMaxWidth()
                        .heightIn(max = maxDialogHeight)
                        .anchoredPlayerPopupMotion(origin, dialogCenter, expansion, opacity,
                            fallbackScale = { .96f }, fallbackSlide = 24.dp)
                        .then(if (glassEnabled || landscape) Modifier else Modifier.shadow(
                            24.dp, dialogShape, spotColor = Color.Black.copy(alpha = 0.24f)))
                        .clip(dialogShape)
                        .playerPopupGlass(dialogShape, onMotion = { expansion.value; dialogCenter.value })
                        .pointerInput(Unit) { detectTapGestures { /* Keep taps inside the dialog. */ } }
                        .testTag("sound_output_devices_dialog")
                ) {
                    Column(
                        Modifier.padding(if (metrics.isCompact && !landscape) 12.dp else 16.dp)
                    ) {
                        if (landscape) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Audio output",
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = devices.size.toString(),
                                    color = Color.White.copy(alpha = 0.92f),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .playerPopupInsetGlass(RoundedCornerShape(8.dp))
                                        .padding(horizontal = 7.dp, vertical = 2.5.dp)
                                        .testTag("output_device_count")
                                )
                                Spacer(Modifier.weight(1f))
                                IconButton(
                                    onClick = closeWithAnimation,
                                    modifier = Modifier.size(38.dp).testTag("close_output_devices_dialog")
                                ) {
                                    Box(
                                        Modifier.size(30.dp).playerPopupInsetGlass(CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            "Close",
                                            tint = Color.White,
                                            modifier = Modifier.size(16.dp).playerPopupControlContrast()
                                        )
                                    }
                                }
                            }
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.14f),
                                modifier = Modifier.padding(top = 10.dp, bottom = 12.dp)
                            )
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Audio output", color = Color.White, modifier = Modifier.weight(1f),
                                    fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                                Text(devices.size.toString(), color = Color.White, fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.playerPopupInsetGlass(RoundedCornerShape(8.dp))
                                        .padding(horizontal = 7.dp, vertical = 3.dp).testTag("output_device_count"))
                                IconButton(
                                    onClick = closeWithAnimation,
                                    modifier = Modifier.size(40.dp).testTag("close_output_devices_dialog")
                                ) {
                                    Box(Modifier.size(32.dp).playerPopupInsetGlass(CircleShape),
                                        contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.Close, "Close", tint = Color.White, modifier = Modifier.size(18.dp).playerPopupControlContrast())
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                        }

                        ConnectOutputSection()
                        if (useTwoPane) {
                            val volumePercent = (displayedVolume * 100).roundToInt()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f, fill = false),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Column(
                                    modifier = Modifier.weight(1.1f),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier.fillMaxWidth().height(18.dp).padding(horizontal = 4.dp),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        Text(
                                            text = "DEVICES",
                                            color = Color.White.copy(alpha = 0.72f),
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.8.sp
                                        )
                                    }
                                    if (devices.isEmpty()) {
                                        Text(
                                            text = "No audio outputs detected",
                                            color = Color.White.copy(alpha = 0.85f),
                                            fontSize = 13.sp,
                                            modifier = Modifier.padding(vertical = 14.dp, horizontal = 4.dp)
                                        )
                                    } else {
                                        LazyColumn(
                                            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            items(devices, key = { it.id }) { device ->
                                                ModernDeviceItemRow(device, compactLandscape = true) {
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    onSelectDevice(device.id)
                                                }
                                            }
                                        }
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .padding(top = 26.dp)
                                        .width(1.dp)
                                        .height(if (devices.size > 1) 96.dp else 52.dp)
                                        .background(Color.White.copy(alpha = 0.14f))
                                )

                                Column(
                                    modifier = Modifier.weight(0.95f),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().height(18.dp).padding(horizontal = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "MEDIA VOLUME",
                                            color = Color.White.copy(alpha = 0.72f),
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.8.sp
                                        )
                                        Text(
                                            text = "$volumePercent%",
                                            color = Color.White,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    VolumeControlPanel(compactLandscape = true)
                                    BluetoothPermissionBanner()
                                }
                            }
                        } else {
                            if (devices.isEmpty()) {
                                Text("No audio outputs detected", color = Color.White, fontSize = 13.sp,
                                    modifier = Modifier.padding(vertical = 20.dp, horizontal = 4.dp))
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    items(devices, key = { it.id }) { device ->
                                        ModernDeviceItemRow(device) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onSelectDevice(device.id)
                                        }
                                    }
                                }
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBluetoothPermission) {
                                Spacer(Modifier.height(12.dp))
                                BluetoothPermissionBanner()
                            }
                            Spacer(Modifier.height(16.dp))
                            VolumeControlPanel()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModernDeviceItemRow(
    device: SoundOutputDevice,
    compactLandscape: Boolean = false,
    onClick: () -> Unit
) {
    val colors = LocalAppColors.current
    val selected = device.isSelected
    val shape = RoundedCornerShape(16.dp)
    val categoryLabel = when (device.category) {
        AudioDeviceCategory.PHONE -> "Phone speaker"
        AudioDeviceCategory.EARBUDS -> "Earbuds"
        AudioDeviceCategory.HEADPHONES -> "Headphones"
        AudioDeviceCategory.SPEAKER -> "Speaker"
        AudioDeviceCategory.CAR -> "Car audio"
        AudioDeviceCategory.HEARING_AID -> "Hearing aid"
        AudioDeviceCategory.USB -> "USB audio"
        AudioDeviceCategory.BLUETOOTH -> "Bluetooth audio"
    }
    Surface(
        shape = shape,
        color = Color.Transparent,
        modifier = Modifier.fillMaxWidth().playerPopupInsetGlass(shape, emphasized = selected)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .testTag("device_row_${device.id}")
    ) {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = if (compactLandscape) 52.dp else 56.dp)
                .padding(horizontal = if (compactLandscape) 10.dp else 12.dp, vertical = if (compactLandscape) 6.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(if (compactLandscape) 34.dp else 36.dp).playerPopupInsetGlass(RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center) {
                Icon(deviceIcon(device.category), categoryLabel,
                    tint = Color.White,
                    modifier = Modifier.size(if (compactLandscape) 18.dp else 20.dp).playerPopupControlContrast())
            }
            Spacer(Modifier.width(10.dp))
            Text(device.name, color = Color.White, fontSize = if (compactLandscape) 13.5.sp else 14.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(10.dp))
            Box(Modifier.size(22.dp).then(
                if (selected) Modifier.background(playerPopupHighlight(0.22f), CircleShape)
                else Modifier.playerPopupControlContrast(translucent = true)
                    .border(1.5.dp, colors.textMuted.copy(alpha = 0.45f), CircleShape)
            ), contentAlignment = Alignment.Center) {
                if (selected) Icon(Icons.Default.Check, null,
                    tint = Color.White,
                    modifier = Modifier.size(14.dp).playerPopupControlContrast())
            }
        }
    }
}

private fun deviceIcon(category: AudioDeviceCategory): ImageVector = when (category) {
    AudioDeviceCategory.PHONE -> Icons.Default.Smartphone
    AudioDeviceCategory.EARBUDS -> Icons.Default.Earbuds
    AudioDeviceCategory.HEADPHONES -> Icons.Default.Headphones
    AudioDeviceCategory.SPEAKER -> Icons.Default.Speaker
    AudioDeviceCategory.CAR -> Icons.Default.DirectionsCar
    AudioDeviceCategory.HEARING_AID -> Icons.Default.Hearing
    AudioDeviceCategory.USB -> Icons.Default.Usb
    AudioDeviceCategory.BLUETOOTH -> Icons.Default.BluetoothAudio
}
