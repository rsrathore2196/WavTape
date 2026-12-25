package com.example.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import android.content.res.Configuration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import com.example.playback.nativeaudio.NativePcmKind
import com.example.playback.BitPerfectPcm
import com.example.playback.DsdPlaybackPath
import com.example.playback.PcmVerification
import com.example.playback.AudioSignalPath
import com.example.playback.SignalPathState
import com.example.performance.AppDispatchers
import com.example.ui.theme.LocalAppColors
import com.example.ui.util.landscapeSafeHorizontalPadding
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Only this small subtree observes live audio data; artwork/lyrics never observe animation frames. */
@Composable
fun AudioQualityBadge(trackId: String, @Suppress("UNUSED_PARAMETER") fallbackText: String,
    content: Color, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var showPipeline by remember(trackId) { mutableStateOf(false) }
    val pill = remember { PlayerPopupAnchor() }
    var origin by remember(trackId) { mutableStateOf<Rect?>(null) }
    val labels = remember(trackId) {
        AudioSignalPath.state.map { it.badgeText(trackId) }.distinctUntilChanged().flowOn(AppDispatchers.Presentation)
    }
    val label by labels.collectAsStateWithLifecycle(
        initialValue = remember(trackId) { AudioSignalPath.state.value.badgeText(trackId) }
    )
    val shape = RoundedCornerShape(10.dp)
    Surface(color = Color.Transparent, shape = shape,
        modifier = modifier.playerLiquidGlassButton(LocalAppColors.current, shape)
            .onGloballyPositioned(pill::update)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Show audio pipeline") {
                origin = pill.capture()
                showPipeline = true
            }) {
        Row(Modifier.padding(horizontal = if (landscape) 12.dp else 10.dp, vertical = if (landscape) 5.dp else 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(if (landscape) 7.dp else 6.dp).clip(androidx.compose.foundation.shape.CircleShape).background(content))
            Spacer(Modifier.width(if (landscape) 8.dp else 6.dp))
            Text(label, style = MaterialTheme.typography.labelSmall.copy(color = content,
                fontWeight = FontWeight.ExtraBold, fontSize = if (landscape) 12.sp else 10.sp, letterSpacing = 0.5.sp), maxLines = 1)
        }
    }
    if (showPipeline) AudioPipelineDialog(trackId, origin) { showPipeline = false }
}

private fun SignalPathState.badgeText(trackId: String): String = quality
    .takeIf { this.trackId == trackId && it.verified && it.codec.isNotBlank() }
    ?.badgeLabel ?: "Resolving audio"

@Composable
private fun AudioPipelineDialog(trackId: String, origin: Rect?, onDismiss: () -> Unit) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val path by AudioSignalPath.state.collectAsStateWithLifecycle()
    val state = remember(trackId, path) { path.takeIf { it.trackId == trackId } ?: SignalPathState() }
    AnchoredPlayerPopupDialog(
        origin = origin,
        onDismiss = onDismiss,
        decorFitsSystemWindows = !landscape,
        animated = true,
        landscapeScrimAlpha = 0f,
        symmetricLandscapeSafeInsets = landscape
    ) { motion, dismiss ->
        SignalPathPopupCard(
            state,
            if (landscape) motion else Modifier.padding(16.dp).then(motion),
            onClose = dismiss
        )
    }
}

private fun rate(hz: Int): String = if (hz > 0) String.format(Locale.ROOT, "%.1f kHz", hz / 1000.0) else "—"
private fun encoding(value: Int): String = SignalPathState.pcmEncodingLabel(value).takeUnless { it == "Format not reported" } ?: "—"

/** Source, decoder and client output are separate measurements. Unknown hardware data stays unknown. */
@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun SignalPathPopupCard(state: SignalPathState, modifier: Modifier = Modifier, onClose: () -> Unit = {}) {
    val colors = PlayerGlassPopupColors
    val config = LocalConfiguration.current
    val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
    val wideLandscape = landscape && config.screenWidthDp >= 500
    val metrics = com.example.ui.util.rememberAdaptivePopupMetrics()
    val effects = state.appliedEqualizer
    val height = if (landscape) (config.screenHeightDp - 24).coerceAtLeast(180).dp else metrics.maxDialogHeight(heightFraction = 0.86f)
    val maxCardWidth = if (landscape) (config.screenWidthDp * 0.88f).coerceIn(480f, 760f).dp else metrics.maxDialogWidth(320.dp)
    val textColor = colors.textPrimary
    val brightArtwork = needsPopupForegroundContrast()
    val quality = state.quality
    val known = quality.verified
    val dspKnown = state.dspEncoding != C.ENCODING_INVALID && state.dspRateHz > 0
    val dsdPath = state.dsdPath
    val dsdDirect = dsdPath == DsdPlaybackPath.NATIVE || dsdPath == DsdPlaybackPath.DOP
    val dsdSourceRate = quality.dsdLabel?.let { String.format(Locale.ROOT, "%s • %.4f MHz", it, quality.sampleRateHz / 1_000_000.0) }
    val outputKnown = state.outputEncoding != C.ENCODING_INVALID && state.outputRateHz > 0
    val ratesKnown = state.inputRateHz > 0 && state.outputRateHz > 0
    val sameRate = ratesKnown && state.inputRateHz == state.outputRateHz && !state.appResampling
    val directRoute = outputKnown && state.outputRouteVerified && state.directApproved
    val remote = state.mode == "Remote" && state.outputType == "Google Cast"
    val verification = state.pcmVerification
    val bitPerfectStatus = when {
        remote && state.bitPerfectRequested -> "Mode on • Unavailable on Cast"
        verification == PcmVerification.DSD_CONVERTED -> "Mode ${if (state.bitPerfectRequested) "on" else "off"} • DSD Converted to PCM"
        !state.bitPerfectRequested && state.bitPerfect -> "Mode off • Bit-Exact Verified"
        !state.bitPerfectRequested -> "Mode off"
        verification == PcmVerification.ANDROID_VERIFIED -> "Mode on • Android Bit-Perfect Verified"
        verification == PcmVerification.PHYSICAL_VERIFIED -> "Mode on • Bit-Exact Verified • Physical Test Passed"
        verification == PcmVerification.USB_TRANSPORT_VERIFIED -> "Mode on • Bit-Exact Verified"
        verification == PcmVerification.DECODED_PCM_VERIFIED -> "Mode on • Decoded PCM Bit-Exact (USB)"
        verification == PcmVerification.DECODED_PCM_ANDROID -> "Mode on • Decoded PCM Bit-Exact (Android mixer)"
        verification == PcmVerification.DECODED_PCM_EXCLUSIVE -> "Mode on • Decoded PCM Preserved (Hardware Unverified)"
        verification == PcmVerification.DSD_PHYSICAL_VERIFIED -> "Mode on • Native DSD Verified • Physical Test Passed"
        verification == PcmVerification.DOP_PHYSICAL_VERIFIED -> "Mode on • DoP Verified • Physical Test Passed"
        verification == PcmVerification.DSD_NATIVE_VERIFIED -> "Mode on • Native DSD Verified"
        verification == PcmVerification.DSD_DOP_VERIFIED -> "Mode on • DoP Verified"
        verification == PcmVerification.EXCLUSIVE_STREAM -> "Mode on • Exclusive Output (Hardware Unverified)"
        verification == PcmVerification.DAC_LIMITED -> "Mode on • DAC Limited"
        verification == PcmVerification.NEGOTIATING -> "Mode on • Negotiating"
        verification == PcmVerification.PRECISION_REDUCED -> "Mode on • Precision Reduced"
        verification == PcmVerification.FAILED -> "Mode on • Verification Failed"
        state.bitPerfectBypassActive -> "Mode on • DSP Bypassed (Hardware Unverified)"
        else -> "Mode on • Bit-Exact Unavailable"
    }
    val continuity = if (state.nativeContinuityLost) " • Earlier interruption" else ""
    val centers = remember { mutableStateMapOf<Int, Offset>() }
    val bodyCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val stageBadgeSize = 28.dp
    // Reading progress only in Canvas avoids re-composing or re-measuring the rows each frame.
    val pulse = rememberVisibleInfiniteFloat(0f, 1f,
        infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart), "pipeline_signal",
        active = state.playbackStatus == "Playing")
    val flowAlpha = animateFloatAsState(if (state.playbackStatus == "Playing") 1f else 0f,
        tween(if (state.playbackStatus == "Playing") 450 else 320), label = "pipeline_power")

    val buffer = if ((state.bufferSizeFrames > 0 || state.bufferCapacityFrames > 0) && state.outputRateHz > 0)
        "${state.bufferSizeFrames * 1000L / state.outputRateHz} ms, ${state.bufferSizeFrames} frames" +
            if (state.bufferCapacityFrames > 0) " (capacity ${state.bufferCapacityFrames})" else "" else "—"
    val trackInfoRows = listOf(
        "Source" to state.source.takeIf { known }.orEmpty().ifBlank { "—" },
        "Format" to quality.codec.takeIf { known && it.isNotBlank() }.orEmpty().ifBlank { "—" },
        "Bit Depth" to if (dsdSourceRate != null) "1-bit DSD" else if (known && quality.lossless && quality.bitDepth > 0) "${quality.bitDepth}-bit" else "—",
        "Sample Rate" to (dsdSourceRate ?: rate(quality.sampleRateHz.takeIf { known } ?: 0)),
        "Bitrate" to quality.bitrateKbps.takeIf { known && it > 0 }?.let { "$it kbps" }.orEmpty().ifBlank { "—" },
        "PCM Data Rate" to state.sourcePcmDataRateKbps.takeUnless { dsdSourceRate != null }?.let { "$it kbps" }.orEmpty().ifBlank { "—" },
        "Channels" to SignalPathState.channelLabel(state.sourceChannels.takeIf { known } ?: 0)
    )
    val verifiedDepth = quality.bitDepth.takeIf { known && quality.lossless && it > 0 }
    val decoderPrecision = verifiedDepth?.coerceAtMost(BitPerfectPcm.precisionBits(state.decoderEncoding))
    val decoderFormat = encoding(state.decoderEncoding).let { description ->
        if (decoderPrecision != null && decoderPrecision > 0 &&
            (state.decoderEncoding == C.ENCODING_PCM_FLOAT ||
                verifiedDepth < BitPerfectPcm.precisionBits(state.decoderEncoding))) {
            "$description • up to $decoderPrecision valid bits"
        } else description
    }
    val decoderRows = listOf(
        "Decoder Name" to state.decoderName.ifBlank { "—" },
        "Format" to if (dsdDirect) "1-bit DSD bitstream" else decoderFormat,
        "Sample Rate" to (dsdSourceRate ?: rate(state.inputRateHz)),
        "Channels" to SignalPathState.channelLabel(state.decoderChannels)
    )
    val resamplerRows = listOf(
        "I/O Rate" to "${dsdSourceRate ?: rate(state.inputRateHz)} → ${rate(state.outputRateHz)}",
        "Type" to when {
            dsdPath == DsdPlaybackPath.CONVERTED -> "DSD-to-PCM decimation"
            dsdPath == DsdPlaybackPath.NATIVE -> "Native DSD packing"
            dsdPath == DsdPlaybackPath.DOP -> "DoP encapsulation"
            !ratesKnown -> "—"
            state.dacLimited && !sameRate -> "DAC rate conversion"
            state.appResampling -> "Speed / pitch processing"
            sameRate -> "None detected in app"
            else -> "Conversion unverified"
        },
        "Cutoff" to "—",
        "Quality" to when {
            dsdPath == DsdPlaybackPath.CONVERTED -> "Low-pass filtered PCM"
            dsdDirect && state.bitPerfect -> "DSD payload preserved"
            dsdDirect -> "Transport not yet verified"
            !ratesKnown -> "—"
            state.dacLimited && !sameRate -> "Windowed-sinc conversion"
            state.appResampling -> "Processed in app"
            state.bitPerfect -> "Verified passthrough"
            sameRate -> "Matched at AudioTrack"
            else -> "Conversion unverified"
        },
        "PCM Conversion" to when {
            dsdDirect -> "None • original DSD"
            dsdPath == DsdPlaybackPath.CONVERTED -> "DSD → PCM"
            !outputKnown || state.decoderEncoding == C.ENCODING_INVALID -> "—"
            state.sourcePrecisionReduced -> "Precision reduction • ${encoding(state.decoderEncoding)} → ${encoding(state.outputEncoding)}"
            state.pcmPrecisionLost -> "Earlier PCM was reduced • ${encoding(state.decoderEncoding)} → ${encoding(state.outputEncoding)} now"
            state.decoderEncoding == state.outputEncoding -> "None"
            state.submittedPcm?.matches(state) == true && state.decoderEncoding == C.ENCODING_PCM_FLOAT &&
                state.outputEncoding == C.ENCODING_PCM_24BIT -> "Exact 24-bit packing"
            state.submittedPcm?.matches(state) == true && state.decoderEncoding != C.ENCODING_PCM_FLOAT &&
                BitPerfectPcm.precisionBits(state.decoderEncoding) < BitPerfectPcm.precisionBits(state.outputEncoding) &&
                state.outputEncoding != C.ENCODING_PCM_FLOAT -> "Exact integer widening"
            else -> "${encoding(state.decoderEncoding)} → ${encoding(state.outputEncoding)}"
        }
    )
    val outputApi = if (remote) "Google Cast" else when (state.nativeKind) {
        NativePcmKind.USB -> "Native USB"
        NativePcmKind.AAUDIO -> "AAudio"
        else -> "AudioTrack"
    }
    val pcmRowLabel = when {
        dsdPath == DsdPlaybackPath.NATIVE -> "Native DSD"
        dsdPath == DsdPlaybackPath.DOP -> "DoP"
        state.nativeKind == NativePcmKind.USB -> "USB PCM"
        else -> outputApi
    }
    val outputTransport = if (remote) "Google Cast" else when (state.nativeKind) {
        NativePcmKind.USB -> "Independent USB Audio"
        NativePcmKind.AAUDIO -> "AAudio Exclusive"
        else -> "AudioTrack ${state.mode}"
    }
    val dspRows = listOf(
        "PCM Format" to if (dsdDirect) "Bypassed" else encoding(state.dspEncoding),
        "Sample Rate" to rate(state.dspRateHz),
        "Gain" to when {
            state.bitPerfectBypassActive -> "Bypassed"
            !dspKnown -> "—"
            else -> state.appliedGainTenthsDb?.let { String.format(Locale.ROOT, "%.1f dB", it / 10.0) } ?: "—"
        },
        "EQ Preset" to when {
            state.bitPerfectBypassActive -> "Bypassed (Bit Perfect)"
            !dspKnown || effects == null -> "—"
            effects.smartAdjustActive -> "Automatic (WavTape Ai Managing)"
            else -> effects.activePreset
        },
        "Crystal Audio" to when {
            dsdDirect -> "Bypassed (Direct DSD)"
            state.bitPerfectBypassActive -> "Bypassed (Bit Perfect)"
            !dspKnown || effects == null -> "—"
            state.clarityEnabled -> "Active"
            !effects.crystalClarityEnabled -> "Off"
            state.decoderChannels > 2 -> "Unavailable (Multichannel)"
            else -> "Inactive"
        },
        "Stereo Expand" to when {
            state.bitPerfectBypassActive -> "Bypassed"
            !dspKnown || state.decoderChannels != 2 -> "—"
            else -> state.appliedStereoWidthPercent?.let { "$it%" } ?: "—"
        },
        "Tempo" to if (dspKnown) String.format(Locale.ROOT, "%.2f× • pitch %.2f×", state.playbackSpeed, state.pitch) else "—",
        "Buffers" to buffer,
        "Output API" to if (outputKnown || remote) outputApi else "—",
        "Bit-Perfect" to (bitPerfectStatus + continuity)
    )
    val outputRows = listOf(
        "Device Name" to if (state.outputRouteVerified) state.outputDevice.ifBlank { "—" } else "—",
        "Route" to if (state.outputRouteVerified) state.outputType else "—",
        "Transport" to if (outputKnown || remote) outputTransport else "—",
        "Direct" to when {
            !outputKnown -> "—"
            state.nativeKind == NativePcmKind.USB && state.nativeTransportHealthy -> "Active (USB transport)"
            state.nativeKind == NativePcmKind.AAUDIO && state.nativeTransportHealthy -> "Active (AAudio exclusive)"
            directRoute -> "Active (Android mixer verified)"
            !state.outputRouteVerified -> "Not yet verified"
            else -> "Not active (${state.mode.lowercase(Locale.ROOT)} path)"
        },
        pcmRowLabel to if (remote) {
            quality.codec.takeIf(String::isNotBlank)?.let { "$it • Receiver input" } ?: "Format not reported"
        } else if (dsdDirect) {
            val layout = SignalPathState.channelLabel(state.outputChannels)
            val packing = if (dsdPath == DsdPlaybackPath.DOP)
                "${encoding(state.outputEncoding)} carrier ${rate(state.outputRateHz)}" else
                "${if (state.dsdTransportFormat == "native-dsd32le") "32-bit LE" else "32-bit BE"} • ${rate(state.outputRateHz)} USB frame rate"
            "${dsdSourceRate ?: "DSD"} • $packing • $layout"
        } else if (state.nativeValidBits > 0) {
            "${state.outputFormat} • ${state.nativeValidBits} valid bits"
        } else if (state.submittedPcm?.matches(state) == true && verifiedDepth != null &&
            verifiedDepth < BitPerfectPcm.precisionBits(state.outputEncoding)) {
            "${state.outputFormat} • $verifiedDepth valid bits"
        } else state.outputFormat
    )

    if (landscape) {
        LandscapeSignalPathPopupCard(
            state = state,
            known = known,
            brightArtwork = brightArtwork,
            pulse = pulse,
            flowAlpha = flowAlpha,
            trackInfoRows = trackInfoRows,
            decoderRows = decoderRows,
            resamplerRows = resamplerRows,
            dspRows = dspRows,
            outputRows = outputRows,
            modifier = modifier,
            onClose = onClose
        )
        return
    }

    PlayerPopupTheme(colors) {
        val shape = RoundedCornerShape(26.dp)
        Surface(shape = shape, color = playerPopupSurfaceColor(), tonalElevation = 0.dp, shadowElevation = 0.dp,
            modifier = modifier.widthIn(max = maxCardWidth).fillMaxWidth().heightIn(max = height)
                .testTag("signal_path_popup").playerPopupGlass(shape)) {
            Column {
                Box(Modifier.fillMaxWidth()) {
                    if (landscape) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 18.dp, end = 48.dp, top = 12.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text("Audio Pipeline", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text("•  Live signal path, decoder to output", fontSize = 12.sp,
                                lineHeight = 16.sp, color = Color.White.copy(alpha = 0.82f), maxLines = 1)
                        }
                    } else {
                        val headerVertPad = if (metrics.isCompact) 13.dp else 18.dp
                        Column(Modifier.fillMaxWidth().padding(horizontal = 36.dp, vertical = headerVertPad),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Audio Pipeline", fontSize = if (metrics.isCompact) 16.sp else 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White, textAlign = TextAlign.Center)
                            Text("Live signal path, decoder to output", Modifier.padding(top = 3.dp), fontSize = if (metrics.isCompact) 12.sp else 13.sp,
                                lineHeight = 16.sp, color = Color.White, textAlign = TextAlign.Center)
                        }
                    }
                    FilledTonalIconButton(onClick = onClose,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = textColor.copy(alpha = 0.08f), contentColor = textColor),
                        modifier = Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 8.dp).size(28.dp).testTag("pipeline_close")) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close audio pipeline", tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                    }
                }
                Box(Modifier.weight(1f, fill = false).then(if (landscape) Modifier else Modifier.heightIn(max = 420.dp)).verticalScroll(rememberScrollState())
                    .testTag("audio_pipeline_body")) {
                    Box(Modifier.fillMaxWidth().onGloballyPositioned { bodyCoordinates[0] = it }) {
                        Canvas(Modifier.matchParentSize().graphicsLayer {}) {
                            val points = (0..4).mapNotNull { centers[it] }
                            if (points.size != 5) return@Canvas
                            val radius = stageBadgeSize.toPx() / 2f
                            val start = points.first().y
                            val length = points.last().y - start
                            val progress = pulse.value
                            val power = flowAlpha.value
                            val headY = start + (progress / 0.85f).coerceIn(0f, 1f) * length
                            val fade = (1f - ((progress - 0.85f) / 0.1f).coerceIn(0f, 1f)) * power
                            points.zipWithNext().forEach { (from, to) ->
                                val top = from.y + radius
                                val bottom = to.y - radius
                                if (bottom <= top) return@forEach
                                if (brightArtwork) {
                                    val shadowX = from.x + 1.dp.toPx()
                                    drawLine(Color.Black.copy(alpha = .22f), Offset(shadowX, top),
                                        Offset(shadowX, bottom), 2.dp.toPx())
                                }
                                drawLine(textColor.copy(alpha = (if (brightArtwork) .45f else .2f) + .06f * power), Offset(from.x, top),
                                    Offset(from.x, bottom), 2.dp.toPx())
                                val tail = max(top, headY - 38.dp.toPx())
                                val lead = min(bottom, headY + 8.dp.toPx())
                                if (fade > 0.01f && lead > tail) {
                                    val glow = Brush.verticalGradient(listOf(Color.Transparent, textColor.copy(alpha = 0.8f * fade), Color.Transparent),
                                        headY - 38.dp.toPx(), headY + 8.dp.toPx())
                                    drawLine(glow, Offset(from.x, tail), Offset(from.x, lead), 5.dp.toPx(), StrokeCap.Round, alpha = 0.3f)
                                    drawLine(glow, Offset(from.x, tail), Offset(from.x, lead), 2.dp.toPx(), StrokeCap.Round)
                                }
                            }
                            points.forEach { point ->
                                val activation = (1f - abs(headY - point.y) / 24.dp.toPx()).coerceIn(0f, 1f) * fade
                                drawCircle(Brush.radialGradient(listOf(textColor.copy(alpha = 0.07f + activation * 0.23f), Color.Transparent),
                                    point, radius + 5.dp.toPx()), radius + 5.dp.toPx(), point)
                                if (activation > 0f) drawCircle(textColor.copy(alpha = activation * 0.55f),
                                    radius, point, style = Stroke(1.dp.toPx()))
                            }
                        }
                        Column(Modifier.fillMaxWidth()) {
                            @Composable fun stage(index: Int, title: String, icon: ImageVector, rows: List<Pair<String, String>>) {
                                HorizontalDivider(Modifier.padding(start = 50.dp, end = 16.dp).playerPopupControlContrast(translucent = true), color = colors.dividerColor.copy(alpha = 0.6f))
                                Row(Modifier.fillMaxWidth().padding(
                                    start = 12.dp,
                                    end = 16.dp,
                                    top = if (wideLandscape) 12.dp else 18.dp,
                                    bottom = if (wideLandscape) 14.dp else 22.dp
                                )) {
                                    Box(
                                        modifier = Modifier.size(stageBadgeSize)
                                            .playerPopupInsetGlass(CircleShape)
                                            .testTag("pipeline_stage_icon_$index")
                                            .onGloballyPositioned { coordinates ->
                                                bodyCoordinates[0]?.takeIf { it.isAttached && coordinates.isAttached }?.let { root ->
                                                    val center = Offset(coordinates.size.width / 2f, coordinates.size.height / 2f)
                                                    val position = root.localPositionOf(coordinates, center)
                                                    if (centers[index] != position) centers[index] = position
                                                }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp).playerPopupControlContrast())
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(title, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                            letterSpacing = 0.4.sp, modifier = Modifier.padding(bottom = if (wideLandscape) 6.dp else 8.dp).testTag("pipeline_stage_$index"))
                                        if (wideLandscape) {
                                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                rows.chunked(2).forEach { pair ->
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                                                    ) {
                                                        pair.forEach { (label, value) ->
                                                            Text(buildAnnotatedString {
                                                                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("$label: ") }
                                                                append(value)
                                                            }, color = Color.White, fontSize = 12.5.sp, lineHeight = 17.5.sp,
                                                                modifier = Modifier.weight(1f).padding(vertical = 1.dp).testTag("pipeline_${index}_$label"))
                                                        }
                                                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                                                    }
                                                }
                                            }
                                        } else {
                                            rows.forEach { (label, value) ->
                                                Text(buildAnnotatedString {
                                                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append("$label: ") }
                                                    append(value)
                                                }, color = Color.White, fontSize = 13.sp, lineHeight = 19.sp,
                                                    modifier = Modifier.padding(vertical = 1.dp).testTag("pipeline_${index}_$label"))
                                            }
                                        }
                                    }
                                }
                            }
                            stage(0, "TRACK INFO", Icons.AutoMirrored.Rounded.InsertDriveFile, trackInfoRows)
                            stage(1, "DECODER", Icons.Rounded.Memory, decoderRows)
                            stage(2, "RESAMPLER", Icons.Rounded.Tune, resamplerRows)
                            stage(3, "DSP", Icons.Rounded.GraphicEq, dspRows)
                            stage(4, "OUTPUT DEVICE", Icons.AutoMirrored.Rounded.VolumeUp, outputRows)
                        }
                    }
                }
            }
        }
    }
}

/** Landscape-only Audio Pipeline popup: centered frosted card, horizontal animated signal rail, and compact 2-column stage grid. */
@Composable
private fun LandscapeSignalPathPopupCard(
    state: SignalPathState,
    known: Boolean,
    brightArtwork: Boolean,
    pulse: State<Float>,
    flowAlpha: State<Float>,
    trackInfoRows: List<Pair<String, String>>,
    decoderRows: List<Pair<String, String>>,
    resamplerRows: List<Pair<String, String>>,
    dspRows: List<Pair<String, String>>,
    outputRows: List<Pair<String, String>>,
    modifier: Modifier = Modifier,
    onClose: () -> Unit
) {
    val colors = PlayerGlassPopupColors
    val textColor = colors.textPrimary
    val scrollState = rememberScrollState()
    val scrollScope = rememberCoroutineScope()
    val stageScrollTargets = remember { mutableStateMapOf<Int, Int>() }
    val railCenters = remember { mutableStateMapOf<Int, Offset>() }
    val railCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val scrollRootCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val liveSummary = remember(state, known) {
        buildList {
            state.quality.codec.takeIf { known && it.isNotBlank() }?.let(::add)
            if (state.outputRateHz > 0) add(rate(state.outputRateHz))
            else if (known && state.quality.sampleRateHz > 0) add(rate(state.quality.sampleRateHz))
            state.quality.bitrateKbps.takeIf { known && it > 0 }?.let { add("$it kbps") }
        }.joinToString(" • ").ifBlank { "Live signal path" }
    }

    PlayerPopupTheme(colors) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            val availW = maxWidth.coerceAtLeast(240.dp)
            val availH = maxHeight.coerceAtLeast(160.dp)
            val isLarge = availW >= 820.dp
            val isShort = availH < 340.dp
            val isNarrow = availW < 460.dp
            val cardWidth = (availW * when {
                isLarge -> 0.74f
                availW >= 680.dp -> 0.84f
                else -> 0.96f
            }).coerceAtMost(680.dp).coerceAtMost(availW)
            val cardHeight = availH.coerceAtMost(450.dp)
            val shape = RoundedCornerShape(if (isShort) 20.dp else 24.dp)
            val railNodeSize = if (isShort) 22.dp else 26.dp

            Surface(
                shape = shape,
                color = playerPopupSurfaceColor(),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                modifier = modifier
                    .widthIn(max = cardWidth)
                    .fillMaxWidth()
                    .heightIn(max = cardHeight)
                    .testTag("signal_path_popup")
                    .playerPopupGlass(shape)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // Compact header bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = 16.dp,
                                end = 10.dp,
                                top = if (isShort) 8.dp else 10.dp,
                                bottom = if (isShort) 6.dp else 8.dp
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Audio Pipeline",
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1
                        )
                        Box(
                            modifier = Modifier
                                .playerPopupInsetGlass(RoundedCornerShape(10.dp))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = liveSummary,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.90f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        FilledTonalIconButton(
                            onClick = onClose,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = textColor.copy(alpha = 0.12f),
                                contentColor = textColor
                            ),
                            modifier = Modifier.size(30.dp).testTag("pipeline_close")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close audio pipeline",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp).playerPopupControlContrast()
                            )
                        }
                    }

                    // Horizontal animated signal flow rail (Track -> Decoder -> Resampler -> DSP -> Output)
                    val railStages = listOf(
                        Triple(0, "Track", Icons.AutoMirrored.Rounded.InsertDriveFile),
                        Triple(1, "Decoder", Icons.Rounded.Memory),
                        Triple(2, "Resampler", Icons.Rounded.Tune),
                        Triple(3, "DSP", Icons.Rounded.GraphicEq),
                        Triple(4, "Output", Icons.AutoMirrored.Rounded.VolumeUp)
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp)
                            .playerPopupInsetGlass(RoundedCornerShape(14.dp))
                            .padding(horizontal = 10.dp, vertical = if (isShort) 6.dp else 8.dp)
                            .onGloballyPositioned { railCoordinates[0] = it }
                    ) {
                        Canvas(Modifier.matchParentSize().graphicsLayer {}) {
                            val points = (0..4).mapNotNull { railCenters[it] }
                            if (points.size != 5) return@Canvas
                            val radius = railNodeSize.toPx() / 2f
                            val startX = points.first().x
                            val length = (points.last().x - startX).coerceAtLeast(1f)
                            val progress = pulse.value
                            val power = flowAlpha.value
                            val headX = startX + (progress / 0.85f).coerceIn(0f, 1f) * length
                            val fade = (1f - ((progress - 0.85f) / 0.1f).coerceIn(0f, 1f)) * power
                            points.zipWithNext().forEach { (from, to) ->
                                val left = from.x + radius
                                val right = to.x - radius
                                if (right <= left) return@forEach
                                val y = from.y
                                if (brightArtwork) {
                                    drawLine(Color.Black.copy(alpha = 0.22f), Offset(left, y + 1.dp.toPx()),
                                        Offset(right, y + 1.dp.toPx()), 2.dp.toPx())
                                }
                                drawLine(
                                    textColor.copy(alpha = (if (brightArtwork) 0.42f else 0.22f) + 0.08f * power),
                                    Offset(left, y), Offset(right, y), 2.dp.toPx()
                                )
                                val tail = max(left, headX - 42.dp.toPx())
                                val lead = min(right, headX + 8.dp.toPx())
                                if (fade > 0.01f && lead > tail) {
                                    val glow = Brush.horizontalGradient(
                                        listOf(Color.Transparent, textColor.copy(alpha = 0.85f * fade), Color.Transparent),
                                        headX - 42.dp.toPx(), headX + 8.dp.toPx()
                                    )
                                    drawLine(glow, Offset(tail, y), Offset(lead, y), 5.dp.toPx(), StrokeCap.Round, alpha = 0.30f)
                                    drawLine(glow, Offset(tail, y), Offset(lead, y), 2.dp.toPx(), StrokeCap.Round)
                                }
                            }
                            points.forEach { point ->
                                val activation = (1f - abs(headX - point.x) / 24.dp.toPx()).coerceIn(0f, 1f) * fade
                                drawCircle(
                                    Brush.radialGradient(
                                        listOf(textColor.copy(alpha = 0.08f + activation * 0.24f), Color.Transparent),
                                        point, radius + 5.dp.toPx()
                                    ),
                                    radius + 5.dp.toPx(), point
                                )
                                if (activation > 0f) {
                                    drawCircle(textColor.copy(alpha = activation * 0.6f), radius, point, style = Stroke(1.dp.toPx()))
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            railStages.forEach { (idx, shortTitle, icon) ->
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            stageScrollTargets[idx]?.let { targetY ->
                                                scrollScope.launch { scrollState.animateScrollTo(targetY) }
                                            }
                                        }
                                        .padding(vertical = 2.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(railNodeSize)
                                            .playerPopupInsetGlass(CircleShape, emphasized = true)
                                            .testTag("pipeline_stage_icon_$idx")
                                            .onGloballyPositioned { coords ->
                                                railCoordinates[0]?.takeIf { it.isAttached && coords.isAttached }?.let { root ->
                                                    val center = Offset(coords.size.width / 2f, coords.size.height / 2f)
                                                    val pos = root.localPositionOf(coords, center)
                                                    if (railCenters[idx] != pos) railCenters[idx] = pos
                                                }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = icon,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(if (isShort) 13.dp else 15.dp).playerPopupControlContrast()
                                        )
                                    }
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        text = shortTitle,
                                        color = Color.White.copy(alpha = 0.88f),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(if (isShort) 6.dp else 10.dp))

                    // Compact 2-column scrollable stage cards
                    @Composable
                    fun StageCard(
                        index: Int,
                        title: String,
                        icon: ImageVector,
                        rows: List<Pair<String, String>>,
                        cardModifier: Modifier = Modifier,
                        twoColumnsInside: Boolean = false
                    ) {
                        Column(
                            modifier = cardModifier
                                .playerPopupInsetGlass(RoundedCornerShape(16.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                .onGloballyPositioned { coords ->
                                    scrollRootCoordinates[0]?.takeIf { it.isAttached && coords.isAttached }?.let { root ->
                                        val y = root.localPositionOf(coords, Offset.Zero).y.toInt().coerceAtLeast(0)
                                        if (stageScrollTargets[index] != y) stageScrollTargets[index] = y
                                    }
                                }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(bottom = 6.dp)
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.90f),
                                    modifier = Modifier.size(14.dp).playerPopupControlContrast()
                                )
                                Text(
                                    text = title,
                                    color = Color.White,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.6.sp,
                                    modifier = Modifier.testTag("pipeline_stage_$index")
                                )
                            }
                            HorizontalDivider(
                                color = Color.White.copy(alpha = 0.14f),
                                modifier = Modifier.padding(bottom = 6.dp)
                            )
                            if (twoColumnsInside) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    rows.chunked(2).forEach { pair ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                                        ) {
                                            pair.forEach { (label, value) ->
                                                Text(
                                                    text = buildAnnotatedString {
                                                        withStyle(SpanStyle(color = Color.White.copy(alpha = 0.74f), fontWeight = FontWeight.Medium)) {
                                                            append("$label: ")
                                                        }
                                                        withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.SemiBold)) {
                                                            append(value)
                                                        }
                                                    },
                                                    fontSize = 11.5.sp,
                                                    lineHeight = 15.sp,
                                                    modifier = Modifier.weight(1f).testTag("pipeline_${index}_$label")
                                                )
                                            }
                                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(3.5.dp)) {
                                    rows.forEach { (label, value) ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("pipeline_${index}_$label"),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.Top
                                        ) {
                                            Text(
                                                text = label,
                                                color = Color.White.copy(alpha = 0.72f),
                                                fontSize = 11.sp,
                                                lineHeight = 15.sp,
                                                fontWeight = FontWeight.Medium,
                                                modifier = Modifier.padding(end = 8.dp)
                                            )
                                            Text(
                                                text = value,
                                                color = Color.White,
                                                fontSize = 11.5.sp,
                                                lineHeight = 15.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                textAlign = TextAlign.End,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .verticalScroll(scrollState)
                            .testTag("audio_pipeline_body")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, end = 14.dp, bottom = if (isShort) 10.dp else 14.dp)
                                .onGloballyPositioned { scrollRootCoordinates[0] = it },
                            verticalArrangement = Arrangement.spacedBy(if (isShort) 8.dp else 10.dp)
                        ) {
                            if (isNarrow) {
                                StageCard(
                                    index = 0,
                                    title = "TRACK INFO",
                                    icon = Icons.AutoMirrored.Rounded.InsertDriveFile,
                                    rows = trackInfoRows,
                                    cardModifier = Modifier.fillMaxWidth()
                                )
                                StageCard(
                                    index = 1,
                                    title = "DECODER",
                                    icon = Icons.Rounded.Memory,
                                    rows = decoderRows,
                                    cardModifier = Modifier.fillMaxWidth()
                                )
                                StageCard(
                                    index = 2,
                                    title = "RESAMPLER",
                                    icon = Icons.Rounded.Tune,
                                    rows = resamplerRows,
                                    cardModifier = Modifier.fillMaxWidth()
                                )
                                StageCard(
                                    index = 3,
                                    title = "DSP",
                                    icon = Icons.Rounded.GraphicEq,
                                    rows = dspRows,
                                    cardModifier = Modifier.fillMaxWidth()
                                )
                                StageCard(
                                    index = 4,
                                    title = "OUTPUT DEVICE",
                                    icon = Icons.AutoMirrored.Rounded.VolumeUp,
                                    rows = outputRows,
                                    cardModifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    StageCard(
                                        index = 0,
                                        title = "TRACK INFO",
                                        icon = Icons.AutoMirrored.Rounded.InsertDriveFile,
                                        rows = trackInfoRows,
                                        cardModifier = Modifier.weight(1f).fillMaxHeight()
                                    )
                                    StageCard(
                                        index = 1,
                                        title = "DECODER",
                                        icon = Icons.Rounded.Memory,
                                        rows = decoderRows,
                                        cardModifier = Modifier.weight(1f).fillMaxHeight()
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    StageCard(
                                        index = 2,
                                        title = "RESAMPLER",
                                        icon = Icons.Rounded.Tune,
                                        rows = resamplerRows,
                                        cardModifier = Modifier.weight(1f).fillMaxHeight()
                                    )
                                    StageCard(
                                        index = 4,
                                        title = "OUTPUT DEVICE",
                                        icon = Icons.AutoMirrored.Rounded.VolumeUp,
                                        rows = outputRows,
                                        cardModifier = Modifier.weight(1f).fillMaxHeight()
                                    )
                                }
                                StageCard(
                                    index = 3,
                                    title = "DSP",
                                    icon = Icons.Rounded.GraphicEq,
                                    rows = dspRows,
                                    cardModifier = Modifier.fillMaxWidth(),
                                    twoColumnsInside = true
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
