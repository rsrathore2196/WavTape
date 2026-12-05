package com.example.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.example.playback.nativeaudio.DacLimitedTransport
import com.example.playback.nativeaudio.ExclusivePcmTransport
import com.example.playback.nativeaudio.NativeOutputOwnership
import com.example.playback.nativeaudio.PcmHandoffHistory
import com.example.playback.nativeaudio.NativePcmKind
import com.example.playback.nativeaudio.NativePcmRouter
import com.example.playback.nativeaudio.NativePcmTransport
import com.example.playback.nativeaudio.UsbPcmTransport
import com.example.playback.nativeaudio.UsbVolumeIntent
import java.nio.ByteBuffer
import kotlin.math.abs

/** One renderer/sink: verified native PCM on supported USB hardware, otherwise Media3's shared sink.
 * All configure/write/drain calls run on ExoPlayer's playback thread. A crossfade tail
 * reuses the processing path without native output or signal-path publication.
 * Native integer PCM never goes through DefaultAudioSink's 24/32 -> float/16-bit converters.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class BitPerfectAudioSink private constructor(
    private val context: Context, private var shared: AudioSink,
    private val observation: TrackObservation,
    private val allowDirect: () -> Boolean,
    private val outputPrecision: () -> OutputPrecision,
    private val floatRouteOverride: (() -> Boolean)?,
    private val bitPerfectRequested: () -> Boolean,
    private val sharedFactory: ((Boolean, Int) -> AudioSink)? = null,
    private val pauseForLostRoute: (() -> Unit)? = null,
    private val allowFixedUsbOutput: () -> Boolean = { false },
    private val allowDacConversion: () -> Boolean = { true }
) : AudioSink {
    constructor(context: Context, reportSignalPath: Boolean = true, allowDirect: () -> Boolean = { true },
        outputPrecision: () -> OutputPrecision = { OutputPrecision.PCM_16 },
        bitPerfectRequested: () -> Boolean = { false }, pauseForLostRoute: (() -> Unit)? = null,
        allowFixedUsbOutput: () -> Boolean = { false }, allowDacConversion: () -> Boolean = { true }) :
        this(context.applicationContext, TrackObservation(reportSignalPath), allowDirect, outputPrecision,
            bitPerfectRequested, pauseForLostRoute, allowFixedUsbOutput, allowDacConversion)
    internal constructor(context: Context, shared: AudioSink,
        outputPrecision: () -> OutputPrecision = { OutputPrecision.PCM_16 },
        floatRouteSupported: (() -> Boolean)? = null, bitPerfectRequested: () -> Boolean = { false },
        reportSignalPath: Boolean = false,
        sharedFactory: ((Boolean, Int) -> AudioSink)? = null) :
        this(context.applicationContext, shared, TrackObservation(reportSignalPath), { false }, outputPrecision, floatRouteSupported,
            bitPerfectRequested, sharedFactory)
    private constructor(context: Context, observation: TrackObservation, allowDirect: () -> Boolean,
        outputPrecision: () -> OutputPrecision, bitPerfectRequested: () -> Boolean, pauseForLostRoute: (() -> Unit)?,
        allowFixedUsbOutput: () -> Boolean, allowDacConversion: () -> Boolean) : this(context,
        sharedSink(context, observation, false), observation, allowDirect, outputPrecision, null, bitPerfectRequested,
        { skip, channels -> sharedSink(context, observation, skip, channels) }, pauseForLostRoute,
        allowFixedUsbOutput, allowDacConversion)

    companion object {
        internal const val MIN_SILENCE_US = 1_000_000L

        internal fun nativeSourceEncoding(source: Format, bitPerfect: Boolean): Int {
            val mime = source.sampleMimeType
            if (mime != MimeTypes.AUDIO_FLAC && mime != MimeTypes.AUDIO_ALAC && mime != MimeTypes.AUDIO_RAW)
                return C.ENCODING_INVALID
            val declared = source.pcmEncoding
            if (!bitPerfect || mime == MimeTypes.AUDIO_RAW ||
                declared != C.ENCODING_INVALID && declared != Format.NO_VALUE) return declared
            // MP4 and DASH can declare a verified FLAC/ALAC depth only in the codec configuration.
            return when (source.sourceBitDepth()) {
                16 -> C.ENCODING_PCM_16BIT
                24 -> C.ENCODING_PCM_24BIT
                32 -> C.ENCODING_PCM_32BIT
                else -> declared
            }
        }

        internal fun nativePrecisionBits(source: Format, decoded: Int): Int =
            when (source.sampleMimeType) {
                MimeTypes.AUDIO_RAW, MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_ALAC -> source.sourceBitDepth()
                MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_VORBIS ->
                    BitPerfectPcm.precisionBits(decoded)
                else -> 0
            }

        internal fun silenceProcessor(channels: Int = 2) = androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor(
            // Media3 1.5.1 sizes its silence byte buffer from a frame count.
            // Compensate for bytes/frame to retain the intended ONE second on
            // mono/stereo/multichannel, rather than shortening musical pauses.
            MIN_SILENCE_US * channels * 2,
            androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor.DEFAULT_SILENCE_RETENTION_RATIO,
            androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor.DEFAULT_MAX_SILENCE_TO_KEEP_DURATION_US,
            androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor.DEFAULT_MIN_VOLUME_TO_KEEP_PERCENTAGE,
            androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor.DEFAULT_SILENCE_THRESHOLD_LEVEL)
        private fun sharedSink(context: Context, observation: TrackObservation, skip: Boolean, channels: Int = 2): AudioSink =
            DefaultAudioSink.Builder(context)
                // Media3 omits silence skipping on float output. Use its PCM16
                // processing path while requested. The explicit PCM format passed
                // to configure selects PCM16/float independently of the decoder.
                .setEnableFloatOutput(!skip).setEnableAudioTrackPlaybackParams(true)
                .setAudioProcessorChain(DefaultAudioSink.DefaultAudioProcessorChain(emptyArray<AudioProcessor>(),
                    silenceProcessor(channels), androidx.media3.common.audio.SonicAudioProcessor()))
                .setAudioTrackProvider { config, attributes, sessionId ->
                    DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, attributes, sessionId).also {
                        observation.attach(it, false, null)
                    }
                }.build()
    }

    private fun publishSignal(block: (SignalPathState) -> SignalPathState) {
        if (observation.reportSignalPath) AudioSignalPath.update(block)
    }

    @Volatile private var directUnavailable = false
    @Volatile private var retryDirect = false
    init {
        observation.directLost = {
            if (!directUnavailable) {
                directUnavailable = true
                nativeMustStop = true
                mayReplayOnStop = false
                runCatching { native?.pause() }
            }
        }
        observation.usbRouteChanged = { if (bitPerfectRequested()) retryDirect = true }
        observation.useBuiltInPcm = bitPerfectRequested
        observation.keepDirect = { !directUnavailable && !nativeMustStop }
        observation.routedDeviceChanged = { previous, current ->
            if (previous != current && (previous != null || Build.VERSION.SDK_INT < 33)) {
                failedFloatRoute = null
                failedDirectFormat = null
                if (bitPerfectRequested()) {
                nativeRouter.invalidateFailedOpens()
                retryDirect = true
            }
            }
        }
    }
    private val processor = PsychoacousticAudioProcessor()
    private val adaptiveMeter = if (observation.reportSignalPath) AdaptivePcmMeter() else null
    private var adaptivePeriod: Any? = null
    private var capturedInput: AdaptiveInput? = null

    internal fun setAdaptivePeriod(period: Any?) {
        if (adaptivePeriod != period) {
            adaptiveMeter?.reset()
            clearPcmSubmission()
        }
        adaptivePeriod = period
    }

    private fun analyzePcm(buffer: ByteBuffer) {
        val meter = adaptiveMeter ?: return
        val target = AdaptiveAudioInput.capture?.takeIf { adaptivePeriod == it.periodUid && !tunneling }
        if (target != capturedInput) {
            if (target == null) meter.reset()
            capturedInput = target
        }
        if (target == null) return
        meter.capture(target, buffer, format.sampleRate, format.channelCount, format.pcmEncoding)
        if (AdaptiveAudioInput.capture == target) AdaptiveAudioInput.latest = meter
    }

    private fun renderEffects(): AudioEffectsState {
        val requested = PsychoacousticAudioProcessor.settings.get()
        val adaptive = requested.adaptiveRender ?: return requested
        return if (adaptiveMeter != null && !tunneling && adaptivePeriod == adaptive.input.periodUid &&
            AdaptiveAudioInput.effectOwner == adaptive.input && AdaptiveAudioInput.current.value == adaptive.input) requested
        else adaptive.manual
    }

    private fun requiresSharedDsp(state: AudioEffectsState, channels: Int): Boolean =
        state.isEnabled || PsychoacousticAudioProcessor.hasCrystalClarity(state, channels) ||
            PsychoacousticAudioProcessor.fullSpatialEnabled(state)
    private var pcmOwner: PcmPlaybackIdentity? = null
    private var reportedEncoding = C.ENCODING_INVALID
    private var pcmVerificationFailed = false

    private fun clearPcmSubmission(resetFailure: Boolean = true) {
        pcmOwner = null
        reportedEncoding = C.ENCODING_INVALID
        if (resetFailure) pcmVerificationFailed = false
        publishSignal { it.copy(submittedPcm = null, pcmVerificationFailed = pcmVerificationFailed, physicalEvidence = null) }
    }

    private fun recordPcmSubmission(encoding: Int, validBits: Int = 0, allowEvidence: Boolean = true) {
        if (!observation.reportSignalPath) return
        val sourceInfo = configuredSourceInfo ?: return
        val period = adaptivePeriod ?: return
        val path = AudioSignalPath.state.value
        if (path.outputPeriod != period) return
        if (sourceInfo.verified && sourceInfo.lossless && sourceInfo.bitDepth > 0 && !path.pcmPrecisionLost &&
            (BitPerfectPcm.precisionBits(format.pcmEncoding) in 1 until sourceInfo.bitDepth ||
                BitPerfectPcm.precisionBits(encoding) in 1 until sourceInfo.bitDepth ||
                validBits in 1 until sourceInfo.bitDepth)) {
            val owner = path.pcmIdentity ?: return
            publishSignal { if (owner.isCurrent(it)) it.copy(pcmPrecisionLost = true) else it }
        }
        if (!allowEvidence || pcmVerificationFailed || configuredNativeBits == 0 || !identityChannelMap) return
        pcmOwner?.let { previous ->
            if (reportedEncoding == encoding && previous.isCurrent(path)) return
            // A new accepted buffer on the same source may re-establish
            // evidence after a seek. Wait for the renderer on a source change.
            if (!previous.isSourceOf(path)) return
        }
        val owner = path.pcmIdentity ?: return
        // The actual renderer format and the service's current source must agree.
        if (!path.quality.verified || sourceInfo.codec != path.quality.codec ||
            sourceInfo.bitDepth != path.quality.bitDepth || sourceInfo.sampleRateHz != path.quality.sampleRateHz ||
            !BitPerfectPcm.canConvertExactly(format.pcmEncoding, encoding, configuredNativeBits) ||
            sourceInfo.sampleRateHz != format.sampleRate) return
        pcmOwner = owner
        reportedEncoding = encoding
        val submission = SubmittedPcm(owner, sourceInfo, format.pcmEncoding, encoding, format.sampleRate, format.channelCount)
        publishSignal { if (owner.isCurrent(it)) it.copy(submittedPcm = submission) else it }
    }

    private var format = Format.Builder().build()
    private var sourceFormat: Format? = null
    private var configuredSource: Format? = null
    private var configuredSourceInfo: StreamQualityBadge? = null
    private var identityChannelMap = true
    private var failedDirectFormat: String? = null
    private var failedDirectUntilMs = 0L
    private var configuredNativeBits = 0
    private var configuredFixedUsb = false
    private var configuredDacConversion = true
    private var decodedFloatScaling = BitPerfectPcm.FloatScaling.NORMALIZED
    private var bitPerfect = bitPerfectRequested()

    internal fun observedRouteId(): Int? = observation.lastRoutedDeviceId

    internal fun sourceFormat(source: Format, floatScaling: BitPerfectPcm.FloatScaling = BitPerfectPcm.FloatScaling.NORMALIZED) {
        sourceFormat = source
        decodedFloatScaling = floatScaling
    }

    fun preferredPcmEncoding(source: Format, decoder: String? = null): Int? {
        sourceFormat(source)
        // PCM request reflects the source/decoder. The sink separately
        // negotiates USB or AAudio capabilities, then preserves or repacks it.
        return if (bitPerfectRequested()) FlacPrecisionRecovery.preferredPcmEncoding(source, decoder) else null
    }
    private var attributes = AudioAttributes.DEFAULT
    private var preferred: AudioDeviceInfo? = null
    private var sessionId = C.AUDIO_SESSION_ID_UNSET
    private var native: NativePcmTransport? = null
    private val nativeRouter = NativePcmRouter(context)
    private val nativeOwner = Any()
    private var permissionCheckUntil = 0L
    private var lastNativeHealthMs = 0L
    private var permissionDevice: AudioDeviceInfo? = null
    private var openedDeviceId = -1
    private var usbSystemVolume = -1
    private var usbSystemVolumeMax = -1
    private var mixerSystemVolume = -1
    private var directHistory: PcmHandoffHistory? = null
    private var replayPcm: ByteBuffer? = null
    private var replayTimeUs = C.TIME_UNSET
    private var replayEncoding = C.ENCODING_INVALID
    private var replayReady = false
    private var mayReplayOnStop = false
    private var idleRelease: Runnable? = null
    private var idleHandler: Handler? = null
    private var waitingForRoutePause = false
    private var listener: AudioSink.Listener? = null
    private var playing = false
    private var volume = 1f
    private var parameters = PlaybackParameters.DEFAULT
    private var requestedSkipSilence = false
    private val skipSilence: Boolean get() = requestedSkipSilence && !bitPerfect
    private var sharedSkipSilence = false
    private var sharedProcessingChannels = 2
    private var sharedEncoding = C.ENCODING_PCM_16BIT
    private var sharedConfigured = false
    private var initialFloatSupport = false
    private var preferredFloatSupport: Boolean? = null
    private var failedFloatRoute: Int? = null
    private var lastPrecision = outputPrecision()
    private var sharedDraining = false
    private var previousPositionUs = AudioSink.CURRENT_POSITION_NOT_SET
    private var configuredBufferSize = 0
    private var configuredChannels: IntArray? = null
    private var playerId: androidx.media3.exoplayer.analytics.PlayerId? = null
    private var clock: androidx.media3.common.util.Clock? = null
    private val noAuxEffect = androidx.media3.common.AuxEffectInfo(0, 0f)
    private var auxEffect = noAuxEffect
    private val effectiveParameters: PlaybackParameters get() = if (bitPerfect) PlaybackParameters.DEFAULT else parameters
    private var streamOffsetUs = 0L
    private var tunneling = false
    private var offloadMode = AudioSink.OFFLOAD_MODE_DISABLED
    private var startUs = C.TIME_UNSET
    private var bytesWritten = 0L
    private var headWrap = 0L
    private var lastHead = 0L
    private var lastWriteMs = 0L
    private var nativeTransitionStarted = false
    private var nativeDrainDeadline = 0L
    private var nativeDrainFinished = false
    private var discontinuity = false
    private var draining = false
    private var pending: ByteBuffer? = null
    private var pendingInput: ByteBuffer? = null
    // Retain the exact processed/converted buffer through partial writes and toggles.
    private var pendingEncoding = C.ENCODING_INVALID
    private val outputConverter = OutputPcmConverter()
    private val fallbackConverter = OutputPcmConverter()
    private var conversionBuffer = ByteBuffer.allocateDirect(0)
    private var nativeInput: ByteBuffer? = null
    private var nativeInputStart = 0
    private var resumedNativeFrames = 0L
    private var resumedNativeInput: ByteBuffer? = null
    private var nativeMustStop = false
    private data class PendingConfiguration(val format: Format, val bufferSize: Int, val channels: IntArray?, val source: Format?)
    private var pendingConfiguration: PendingConfiguration? = null

    // Decode compressed formats instead of offloading them around the custom DSP.
    override fun getFormatSupport(format: Format): Int = if (skipSilence && format.sampleMimeType == MimeTypes.AUDIO_RAW)
        shared.getFormatSupport(format) else if (format.sampleMimeType == MimeTypes.AUDIO_RAW &&
        format.pcmEncoding in intArrayOf(C.ENCODING_PCM_8BIT, C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        else if (format.sampleMimeType == MimeTypes.AUDIO_RAW) shared.getFormatSupport(format) else AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED
    override fun setListener(listener: AudioSink.Listener) { this.listener = listener; shared.setListener(listener) }
    override fun setPlayerId(playerId: androidx.media3.exoplayer.analytics.PlayerId?) {
        this.playerId = playerId; shared.setPlayerId(playerId)
    }
    override fun setClock(clock: androidx.media3.common.util.Clock) { this.clock = clock; shared.setClock(clock) }
    override fun getFormatOffloadSupport(format: Format) = shared.getFormatOffloadSupport(format)
    override fun getAudioAttributes() = attributes
    override fun setAuxEffectInfo(auxEffectInfo: androidx.media3.common.AuxEffectInfo) {
        auxEffect = auxEffectInfo
        if (native != null && !bitPerfect && auxEffectInfo.effectId != 0) {
            directUnavailable = true
            observation.invalidateDirect()
        }
        shared.setAuxEffectInfo(if (bitPerfect) noAuxEffect else auxEffectInfo)
    }
    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        streamOffsetUs = outputStreamOffsetUs; shared.setOutputStreamOffsetUs(outputStreamOffsetUs)
    }
    override fun enableTunnelingV21() { tunneling = true; shared.enableTunnelingV21() }
    override fun disableTunneling() { tunneling = false; shared.disableTunneling() }
    override fun setOffloadMode(offloadMode: Int) { this.offloadMode = offloadMode; if (Build.VERSION.SDK_INT >= 29) shared.setOffloadMode(offloadMode) }
    override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) {
        if (Build.VERSION.SDK_INT >= 29) shared.setOffloadDelayPadding(delayInFrames, paddingInFrames)
    }
    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        if (attributes != audioAttributes && native != null) {
            directUnavailable = true
            observation.invalidateDirect()
        }
        attributes = audioAttributes
        shared.setAudioAttributes(audioAttributes)
    }
    override fun setAudioSessionId(audioSessionId: Int) { sessionId = audioSessionId; shared.setAudioSessionId(audioSessionId) }
    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {
        if (preferred?.id != audioDeviceInfo?.id) {
            if (bitPerfectRequested()) retryDirect = true
            if (native != null) {
                directUnavailable = true
                observation.invalidateDirect()
            }
        }
        preferred = audioDeviceInfo
        preferredFloatSupport = audioDeviceInfo?.let { OutputPrecisionPolicy.supportsFloat(it,
            format.sampleRate.takeIf { rate -> rate > 0 } ?: 48000,
            format.channelCount.takeIf { channels -> channels > 0 } ?: 2, attributes.audioAttributesV21.audioAttributes,
            includeBuiltIn = bitPerfectRequested()) }
        shared.setPreferredDevice(audioDeviceInfo)
        if (!directUnavailable) observation.refresh()
    }
    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        // AudioTrack's pending frames do not include PCM retained by the silence
        // processor. Keep the old configuration until its entire EOS pipeline ends.
        if (native != null && (nativeInput != null || native is DacLimitedTransport || hasPendingData()) || native == null && sharedConfigured &&
            (pending != null || !shared.isEnded())) {
            pendingConfiguration = PendingConfiguration(inputFormat, specifiedBufferSize, outputChannels?.clone(), sourceFormat)
            return
        }
        pendingConfiguration = null
        applyConfiguration(inputFormat, specifiedBufferSize, outputChannels, sourceFormat)
    }

    private fun applyConfiguration(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?, source: Format?) {
        adaptiveMeter?.reset()
        capturedInput = null
        closeNative()
        directUnavailable = false
        retryDirect = false
        permissionDevice = null
        openedDeviceId = -1
        usbSystemVolume = -1
        usbSystemVolumeMax = -1
        lastNativeHealthMs = 0
        bitPerfect = bitPerfectRequested()
        configuredFixedUsb = allowFixedUsbOutput()
        configuredDacConversion = allowDacConversion()
        format = inputFormat
        configuredSource = source
        configuredSourceInfo = source?.takeIf { it.channelCount == inputFormat.channelCount }?.let { StreamQualityBadge.from(it) }
        configuredNativeBits = source?.let { nativePrecisionBits(it, inputFormat.pcmEncoding) } ?: 0
        clearPcmSubmission()
        clearProcessingReport()
        publishSignal { it.copy(decoderEncoding = inputFormat.pcmEncoding,
            decoderChannels = inputFormat.channelCount,
            dspEncoding = inputFormat.pcmEncoding, dspRateHz = inputFormat.sampleRate,
            appResampling = effectiveParameters != PlaybackParameters.DEFAULT,
            playbackSpeed = effectiveParameters.speed, pitch = effectiveParameters.pitch) }
        configuredBufferSize = specifiedBufferSize
        configuredChannels = outputChannels?.clone()
        resetCounters()
        initialFloatSupport = resolveInitialFloatSupport()
        identityChannelMap = outputChannels == null || outputChannels.size == inputFormat.channelCount &&
            outputChannels.indices.all { outputChannels[it] == it }
        val sourceEncoding = source?.let { nativeSourceEncoding(it, bitPerfect) } ?: C.ENCODING_INVALID
        val nativeKey = directFormatKey()
        val encodings = if (bitPerfect && source != null && source.sampleRate == inputFormat.sampleRate &&
            source.channelCount == inputFormat.channelCount && configuredNativeBits > 0) {
            val formats = BitPerfectPcm.candidateEncodings(inputFormat.pcmEncoding, configuredNativeBits)
            if (configuredSourceInfo?.lossless == false && inputFormat.pcmEncoding == C.ENCODING_PCM_FLOAT &&
                formats.contains(C.ENCODING_PCM_FLOAT)) {
                listOf(C.ENCODING_PCM_FLOAT) + formats.filterNot { it == C.ENCODING_PCM_FLOAT }
            } else formats
        } else if (!bitPerfect && desiredEncoding() == C.ENCODING_PCM_16BIT &&
            inputFormat.pcmEncoding == C.ENCODING_PCM_16BIT &&
            (sourceEncoding == C.ENCODING_INVALID || sourceEncoding == inputFormat.pcmEncoding)) {
            listOf(inputFormat.pcmEncoding)
        } else emptyList()
        val nativeEligible = encodings.isNotEmpty() && allowDirect() &&
            (failedDirectFormat != nativeKey || SystemClock.elapsedRealtime() >= failedDirectUntilMs) &&
            identityChannelMap && !tunneling &&
            volume == 1f && effectiveParameters == PlaybackParameters.DEFAULT && !skipSilence && auxEffect.effectId == 0 &&
            (bitPerfect || !requiresSharedDsp(PsychoacousticAudioProcessor.settings.get(), inputFormat.channelCount)) &&
            inputFormat.encoderDelay == 0 && inputFormat.encoderPadding == 0
        native = if (nativeEligible && NativeOutputOwnership.acquire(nativeOwner)) {
            val opened = runCatching {
                if (bitPerfect) {
                    val route = nativeRouter.activeDevice(attributes.audioAttributesV21.audioAttributes,
                        preferred, observation.lastRoutedDeviceId)
                    if (route != null && nativeRouter.mayOpen(route)) {
                        openedDeviceId = route.id
                        nativeRouter.open(route, inputFormat.sampleRate, inputFormat.channelCount,
                            configuredNativeBits, inputFormat.pcmEncoding, encodings,
                            allowFixedVolume = configuredFixedUsb, allowConversion = configuredDacConversion) {
                            if (Build.VERSION.SDK_INT >= 34) NativeUsb.open(context, inputFormat, attributes,
                                route, sessionId, specifiedBufferSize, encodings, observation::refreshTrack) else null
                        }.also {
                            if (NativePcmRouter.isUsb(route) && it?.kind != NativePcmKind.USB &&
                                !UsbPcmTransport.permissionReady(context, route)) {
                                permissionDevice = route
                                permissionCheckUntil = SystemClock.elapsedRealtime() + 45_000L
                            }
                        }
                    } else null
                } else if (Build.VERSION.SDK_INT >= 34) {
                    val route = nativeRouter.activeDevice(attributes.audioAttributesV21.audioAttributes,
                        preferred, observation.lastRoutedDeviceId)
                    if (route != null && UsbPcmTransport.safeMixerVolume(context, route, inputFormat.sampleRate,
                            inputFormat.channelCount, encodings, configuredSourceInfo?.bitDepth ?: 16)) {
                        NativeUsb.open(context, inputFormat, attributes, route,
                            sessionId, specifiedBufferSize, encodings, observation::refreshTrack)
                    } else null
                } else null
            }.getOrNull()
            if (opened == null) NativeOutputOwnership.release(nativeOwner)
            opened
        } else null
        native?.let { lease ->
            shared.flush()
            if (lease is DirectLease) {
                mixerSystemVolume = AudioSignalPath.state.value.systemVolume
                observation.attach(lease.track, true, lease)
                listener?.onAudioTrackInitialized(AudioSink.AudioTrackConfig(lease.encoding,
                    inputFormat.sampleRate, lease.track.channelConfiguration, false, false, lease.bufferBytes))
            } else {
                observation.detach()
                val sourceFrameSize = Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
                directHistory = PcmHandoffHistory(sourceFrameSize,
                    minOf(4 * 1024 * 1024 / sourceFrameSize, format.sampleRate / 3))
            }
            val usb = usbTransport(lease)
            publishSignal { it.copy(inputRateHz = inputFormat.sampleRate, outputRateHz = lease.sampleRate,
                mode = "Direct", nativeKind = lease.kind, nativeTransportHealthy = false,
                nativeValidBits = usb?.validBits ?: 0, dacLimited = lease.dacLimited,
                outputDevice = if (lease is DirectLease) it.outputDevice else lease.deviceName,
                outputType = when (lease.kind) {
                    NativePcmKind.USB -> "USB DAC"
                    NativePcmKind.AAUDIO -> "Wired output"
                    NativePcmKind.ANDROID_MIXER -> it.outputType
                },
                outputEncoding = lease.encoding, outputChannels = lease.channelCount,
                outputRouteVerified = lease !is DirectLease || it.outputRouteVerified,
                dspActive = false, eqActive = false, clarityEnabled = false, spatialActive = false, skipSilenceActive = false) }
            if (playing) startNative(lease)
            return
        }
        configureShared(inputFormat, specifiedBufferSize, outputChannels)
    }
    private fun directFormatKey(): String =
        "${format.pcmEncoding}|${format.sampleRate}|${format.channelCount}|${preferred?.id ?: observation.lastRoutedDeviceId}"

    private fun configureShared(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?, resetProcessor: Boolean = true) {
        val encoding = desiredEncoding()
        if (sharedFactory != null && (sharedDraining || sharedSkipSilence != skipSilence ||
            sharedConfigured && sharedEncoding != encoding ||
            skipSilence && sharedProcessingChannels != inputFormat.channelCount)) replaceSharedSink()
        sharedEncoding = encoding
        sharedConfigured = true
        publishSignal { it.copy(inputRateHz = inputFormat.sampleRate,
            directApproved = false, mode = "Shared", submittedPcm = null, nativeKind = null, nativeTransportHealthy = false,
            nativeValidBits = 0, dacLimited = false) }
        reportedEncoding = C.ENCODING_INVALID
        if (resetProcessor) { processor.configure(AudioProcessor.AudioFormat(inputFormat)); processor.flush() }
        shared.configure(inputFormat.buildUpon().setPcmEncoding(sharedEncoding).build(), specifiedBufferSize, outputChannels)
        shared.setAuxEffectInfo(if (bitPerfect) noAuxEffect else auxEffect)
        shared.setPlaybackParameters(effectiveParameters)
        shared.setSkipSilenceEnabled(skipSilence)
        if (playing) shared.play()
    }

    private fun resolveInitialFloatSupport(): Boolean {
        floatRouteOverride?.let { return it() }
        preferred?.let { return preferredFloatSupport == true }
        if (!bitPerfect) observation.routeFloatSupported?.let { return it }
        // Only at configuration, on Media3's audio thread; never a per-buffer
        // Binder query or a synchronous settings read on the application looper.
        return runCatching {
            val manager = context.getSystemService(AudioManager::class.java) ?: return false
            val device = if (Build.VERSION.SDK_INT >= 33)
                manager.getAudioDevicesForAttributes(attributes.audioAttributesV21.audioAttributes).firstOrNull()
            else manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).let { devices ->
                devices.firstOrNull { it.type in intArrayOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET) }
                    ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            }
            device != null && OutputPrecisionPolicy.supportsFloat(device, format.sampleRate, format.channelCount,
                attributes.audioAttributesV21.audioAttributes, includeBuiltIn = bitPerfect)
        }.getOrDefault(false)
    }

    private fun desiredEncoding(): Int {
        val precision = if (bitPerfect) when (format.pcmEncoding) {
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_8BIT -> OutputPrecision.PCM_16
            else -> OutputPrecision.FLOAT_32
        } else outputPrecision()
        if (lastPrecision != precision) { failedFloatRoute = null; lastPrecision = precision }
        val supported = floatRouteOverride?.invoke() ?: observation.routeFloatSupported
            ?: (if (bitPerfect) initialFloatSupport else preferredFloatSupport ?: initialFloatSupport)
        return OutputPrecisionPolicy.encoding(precision,
            supported && failedFloatRoute != (observation.routeId ?: preferred?.id ?: -1) &&
                failedFloatRoute != -1, skipSilence)
    }

    /** Only the audio thread swaps sinks, after draining accepted PCM. The MediaItem,
     * decoder, source, queue and position are retained; signed streams are not resolved again.
     */
    private fun replaceSharedSink() {
        val factory = sharedFactory ?: return
        val replacement = factory(skipSilence, format.channelCount)
        shared.release()
        shared = replacement
        sharedSkipSilence = skipSilence
        sharedProcessingChannels = format.channelCount
        sharedDraining = false
        listener?.let(shared::setListener)
        playerId?.let(shared::setPlayerId)
        clock?.let(shared::setClock)
        shared.setAudioAttributes(attributes)
        shared.setAudioSessionId(sessionId)
        shared.setPreferredDevice(preferred)
        shared.setAuxEffectInfo(if (bitPerfect) noAuxEffect else auxEffect)
        shared.setOutputStreamOffsetUs(streamOffsetUs)
        if (Build.VERSION.SDK_INT >= 29) shared.setOffloadMode(offloadMode)
        if (tunneling) shared.enableTunnelingV21() else shared.disableTunneling()
        shared.setVolume(volume)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (waitingForRoutePause) return false
        if (bitPerfect && configuredFixedUsb && !allowFixedUsbOutput() && native != null) {
            nativeMustStop = true
            native?.pause()
            observation.invalidateDirect()
        }
        if (nativeMustStop) abandonNative(buffer)
        if (!writeReplay()) return false
        pendingConfiguration?.takeIf { pending == null && nativeInput == null && resumedNativeInput == null }?.let { configuration ->
            if (native != null) {
                if (!drainNativeForTransition()) return false
            } else if (!drainShared()) return false
            pendingConfiguration = null
            applyConfiguration(configuration.format, configuration.bufferSize, configuration.channels, configuration.source)
        }
        val modeChanged = bitPerfectRequested() != bitPerfect || bitPerfect &&
            (allowFixedUsbOutput() != configuredFixedUsb || allowDacConversion() != configuredDacConversion)
        maybeRetryUsbPermission()
        val routeChanged = bitPerfect && retryDirect && native?.kind != NativePcmKind.USB && volume == 1f
        if ((modeChanged || routeChanged || nativeTransitionStarted) && pending == null && nativeInput == null && resumedNativeInput == null) {
            // Finish already accepted PCM and decoder writes before switching paths.
            // Reconfiguring only the sink keeps the queue, decoder, and seek position.
            if (native != null) {
                if (!drainNativeForTransition()) return false
            } else if (sharedConfigured && !drainShared()) return false
            val position = getCurrentPositionUs(false)
            applyConfiguration(format.buildUpon().setEncoderDelay(0).build(), configuredBufferSize, configuredChannels, configuredSource)
            previousPositionUs = position
        }
        // Route loss changes only the sink. Drain the already-written native audio,
        // then continue at the next unconsumed PCM buffer without a queue/source reset.
        if (native != null && (!allowDirect() || directUnavailable ||
            !bitPerfect && (requiresSharedDsp(renderEffects(), format.channelCount) ||
                desiredEncoding() != native?.encoding)) && nativeInput == null) {
            if (!drainNativeForTransition()) return false
            val position = getCurrentPositionUs(false)
            closeNative(); directUnavailable = false
            configureShared(format, configuredBufferSize, configuredChannels)
            previousPositionUs = position
        }
        val lease = native
        if (lease == null) {
            val sharedTimeUs = if (resumedNativeFrames > 0 && presentationTimeUs != C.TIME_UNSET)
                presentationTimeUs + resumedNativeFrames * 1_000_000L / format.sampleRate else presentationTimeUs
            if (sharedFactory != null && (sharedDraining || sharedSkipSilence != skipSilence ||
                sharedEncoding != desiredEncoding()) && pending == null) {
                if (!drainShared()) return false
                configureShared(format.buildUpon().setEncoderDelay(0).build(), configuredBufferSize,
                    configuredChannels, resetProcessor = false)
            }
            // Do not process a partially written buffer twice. DefaultAudioSink may
            // consume only part of this output and call back with the SAME input.
            if (pending != null) {
                check(pendingInput === buffer)
            } else {
                val bypass = bitPerfect || bitPerfectRequested()
                val hasInput = buffer.hasRemaining()
                val effects = if (!bypass && hasInput) {
                    analyzePcm(buffer)
                    renderEffects()
                } else null
                val processed = if (effects != null) {
                    if (processor.isProcessingFor(effects)) {
                        processor.queueInputFor(buffer, effects)
                        processor.output
                    } else buffer
                } else buffer
                if (hasInput && effects != null) publishProcessingState(effects)
                pending = outputConverter.convert(processed, format.pcmEncoding, sharedEncoding)
                pendingEncoding = sharedEncoding
                pendingInput = buffer
            }
            var submissionStart = pending!!.position()
            val done = try { shared.handleBuffer(pending!!, sharedTimeUs, encodedAccessUnitCount) }
            catch (failure: AudioSink.InitializationException) {
                // A route can advertise float yet reject AudioTrack creation.
                // No PCM has reached it: retry these SAME samples as PCM16,
                // without resolving another URL or replacing the MediaItem.
                if (sharedEncoding != C.ENCODING_PCM_FLOAT || sharedFactory == null || shared.hasPendingData()) throw failure
                failedFloatRoute = observation.routeId ?: preferred?.id ?: -1
                pending = fallbackConverter.convert(pending!!, pendingEncoding, C.ENCODING_PCM_16BIT)
                pendingEncoding = C.ENCODING_PCM_16BIT
                configureShared(format, configuredBufferSize, configuredChannels, resetProcessor = false)
                submissionStart = pending!!.position()
                shared.handleBuffer(pending!!, sharedTimeUs, encodedAccessUnitCount)
            }
            observation.health()
            if (pending!!.position() > submissionStart) recordPcmSubmission(pendingEncoding, allowEvidence = bitPerfect)
            if (done) {
                pending = null
                pendingInput = null
                resumedNativeFrames = 0L
                resumedNativeInput = null
            }
            return done
        }
        val frameSize = Util.getPcmFrameSize(lease.inputEncoding, format.channelCount)
        if (nativeInput == null) {
            if (!bitPerfect && !bitPerfectRequested()) {
                analyzePcm(buffer)
                if (buffer.hasRemaining() && observation.reportSignalPath) {
                    publishProcessingState(renderEffects(), direct = true)
                }
            }
            nativeInput = buffer
            if (lastWriteMs == 0L) lastWriteMs = SystemClock.elapsedRealtime()
            nativeInputStart = buffer.position()
            if (startUs == C.TIME_UNSET) startUs = presentationTimeUs.coerceAtLeast(0L)
            val expectedUs = startUs + bytesWritten / frameSize * 1_000_000L / format.sampleRate
            if (discontinuity || abs(presentationTimeUs - expectedUs) > 200_000L) {
                startUs += presentationTimeUs - expectedUs
                discontinuity = false
                listener?.onPositionDiscontinuity()
            }
        } else check(nativeInput === buffer)
        val output = if (format.pcmEncoding != lease.inputEncoding) {
            if (pending == null) {
                val inputBytes = BitPerfectPcm.bytesPerSample(format.pcmEncoding)
                val outputBytes = BitPerfectPcm.bytesPerSample(lease.inputEncoding)
                val bytes = buffer.remaining() / inputBytes * outputBytes
                if (conversionBuffer.capacity() < bytes) conversionBuffer = ByteBuffer.allocateDirect(bytes)
                conversionBuffer.clear()
                conversionBuffer.limit(bytes)
                try {
                    BitPerfectPcm.convertExact(buffer, conversionBuffer, format.pcmEncoding, lease.inputEncoding,
                        configuredNativeBits, decodedFloatScaling)
                } catch (_: IllegalArgumentException) {
                    blockCurrentFormat()
                    directUnavailable = true
                    nativeInput = null
                    pcmVerificationFailed = true
                    clearPcmSubmission(resetFailure = false)
                    return false
                }
                buffer.position(nativeInputStart)
                conversionBuffer.flip()
                pending = conversionBuffer
            }
            pending!!
        } else {
            if (buffer.position() == nativeInputStart && !lease.dacLimited) {
                try {
                    if (configuredNativeBits > 0) {
                        if (configuredSourceInfo?.lossless == false && format.pcmEncoding == C.ENCODING_PCM_FLOAT)
                            BitPerfectPcm.validateFiniteFloatIdentity(buffer)
                        else BitPerfectPcm.validateExact(buffer, format.pcmEncoding, configuredNativeBits, decodedFloatScaling)
                    }
                } catch (_: IllegalArgumentException) {
                    failNative(lease)
                    return false
                }
            }
            buffer
        }
        val outputStart = output.position()
        val written = runCatching { lease.write(output) }.getOrDefault(AudioTrack.ERROR_DEAD_OBJECT)
        if (written < 0 || written % frameSize != 0 || output.position() - outputStart != written) {
            failNative(lease)
            return false
        }
        if (written > 0) {
            directHistory?.let { history ->
                val sourceFrame = Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
                val sourceStart = if (output === buffer) outputStart else nativeInputStart + (outputStart / frameSize) * sourceFrame
                history.append(buffer, sourceStart, written / frameSize * sourceFrame, bytesWritten / frameSize)
            }
            bytesWritten += written
            recordPcmSubmission(lease.encoding, AudioSignalPath.state.value.nativeValidBits, allowEvidence = !lease.dacLimited)
            lastWriteMs = SystemClock.elapsedRealtime()
        } else if (playing && lastWriteMs > 0 && SystemClock.elapsedRealtime() - lastWriteMs > 4_000L) {
            failNative(lease)
            return false
        }
        if (lease is DirectLease) {
            observation.health()
            val volume = AudioSignalPath.state.value.systemVolume
            if (mixerSystemVolume >= 0 && volume != mixerSystemVolume) failNative(lease)
        } else inspectNative(lease)
        val complete = !output.hasRemaining()
        if (complete) {
            buffer.position(buffer.limit())
            pending = null
            nativeInput = null
        }
        return complete
    }
    private fun playedFrames(): Long {
        val lease = native ?: return 0
        val head = lease.playedFrames()
        if (lease !is DirectLease) return head
        if (head < lastHead) headWrap += 1L shl 32
        lastHead = head
        return headWrap + head
    }
    override fun getCurrentPositionUs(sourceEnded: Boolean): Long = if (native == null) shared.getCurrentPositionUs(sourceEnded)
        .let { if (it == AudioSink.CURRENT_POSITION_NOT_SET) previousPositionUs else it }
        else if (startUs == C.TIME_UNSET) previousPositionUs
        else startUs + minOf(playedFrames(), writtenFrames()) * 1_000_000L / format.sampleRate
    override fun getAudioTrackBufferSizeUs(): Long = when (val lease = native) {
        null -> shared.audioTrackBufferSizeUs
        is DirectLease -> lease.track.bufferSizeInFrames.toLong() * 1_000_000L / lease.sampleRate
        else -> C.TIME_UNSET
    }
    private fun writtenFrames() = bytesWritten / Util.getPcmFrameSize(native?.inputEncoding ?: format.pcmEncoding, format.channelCount)
    override fun hasPendingData() = if (native == null) shared.hasPendingData() else playedFrames() < writtenFrames()
    override fun isEnded() = if (native == null) shared.isEnded() else draining && !hasPendingData()
    /** The adapter may still own source frames which the device cannot report
     * as played until its filter tail has actually been written. */
    private fun drainNativeForTransition(): Boolean {
        val lease = native ?: return true
        nativeTransitionStarted = true
        if (!nativeDrainFinished) nativeDrainFinished = runCatching { lease.drain() }.getOrDefault(false)
        if (lease !is DirectLease) inspectNative(lease)
        if (nativeMustStop) return false
        if (nativeDrainFinished && !hasPendingData()) return true
        if (!playing) {
            nativeDrainDeadline = 0L
        } else {
            val now = SystemClock.elapsedRealtime()
            if (nativeDrainDeadline == 0L) nativeDrainDeadline = now + 4_000L
            else if (now >= nativeDrainDeadline) failNative(lease)
        }
        return false
    }

    private fun blockCurrentFormat() {
        failedDirectFormat = directFormatKey()
        failedDirectUntilMs = SystemClock.elapsedRealtime() + 30_000L
    }

    private fun drainShared(): Boolean {
        if (!sharedDraining) {
            previousPositionUs = shared.getCurrentPositionUs(false)
            sharedDraining = true
        }
        shared.playToEndOfStream()
        if (!shared.isEnded()) return false
        shared.getCurrentPositionUs(true).takeUnless { it == AudioSink.CURRENT_POSITION_NOT_SET }
            ?.let { previousPositionUs = it }
        return true
    }
    override fun playToEndOfStream() {
        if (waitingForRoutePause) return
        if (nativeMustStop && nativeInput == null) abandonNative(null)
        if (!writeReplay()) return
        val lease = native
        if (lease == null) drainShared() else draining = drainNativeForTransition()
    }
    override fun handleDiscontinuity() { if (native == null) shared.handleDiscontinuity() else discontinuity = true }
    override fun play() {
        cancelIdleRelease()
        playing = true
        lastWriteMs = 0
        val lease = native
        if (lease == null) shared.play() else if (!nativeMustStop) startNative(lease)
    }
    override fun pause() {
        waitingForRoutePause = false
        playing = false
        native?.let {
            usbTransport(it)?.let(UsbVolumeIntent::detach)
            it.pause()
        } ?: shared.pause()
        if (native is DirectLease) observation.refresh()
        if (native !is DirectLease) publishSignal { it.copy(nativeTransportHealthy = false, physicalEvidence = null) }
        scheduleIdleRelease()
    }
    override fun setVolume(volume: Float) {
        if (this.volume != volume) {
            if (native != null && volume != 1f) {
                // BIT_PERFECT may ignore AudioTrack gain. Pause immediately so
                // queued full-scale frames cannot play while switching to shared.
                nativeMustStop = true
                mayReplayOnStop = true
                runCatching { native?.pause() }.onFailure { abandonNative(nativeInput) }
                observation.invalidateDirect()
            }
            if (volume == 1f && bitPerfect) retryDirect = true
        }
        this.volume = volume
        shared.setVolume(volume)
        publishSignal { it.copy(appVolume = volume) }
    }

    private fun abandonNative(buffer: ByteBuffer?) {
        val lease = native ?: return
        val position = runCatching { getCurrentPositionUs(false) }.getOrDefault(previousPositionUs)
        // Already submitted frames belong to the stopped track. Keep any
        // unwritten portion of this decoder buffer, including a packed buffer.
        if (buffer != null && nativeInput === buffer) {
            val frameSize = Util.getPcmFrameSize(lease.inputEncoding, format.channelCount)
            val writtenBytes = pending?.position() ?: (buffer.position() - nativeInputStart)
            resumedNativeFrames = (writtenBytes / frameSize).toLong()
            val inputFrameSize = Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
            buffer.position(nativeInputStart + resumedNativeFrames.toInt() * inputFrameSize)
            if (buffer.hasRemaining()) resumedNativeInput = buffer
        }
        val completedEnd = writtenFrames()
        val confirmedStart = when {
            replayPcm != null || startUs == C.TIME_UNSET -> null
            lease is DacLimitedTransport -> lease.unsubmittedInputFrames().takeIf { it in 1..completedEnd }
                ?.let { completedEnd - it }
            mayReplayOnStop && lease !is DirectLease && lease.healthy() -> playedFrames()
            lease is UsbPcmTransport -> lease.unsubmittedFrames().takeIf { it in 1..completedEnd }
                ?.let { completedEnd - it }
            else -> null
        }
        if (confirmedStart != null) {
            replayPcm = directHistory?.recover(confirmedStart, completedEnd)
            replayTimeUs = startUs + confirmedStart * 1_000_000L / format.sampleRate
            replayEncoding = format.pcmEncoding
            replayReady = false
        }
        pending = null
        nativeInput = null
        closeNative()
        clearPcmSubmission(resetFailure = false)
        configureShared(format, configuredBufferSize, configuredChannels)
        previousPositionUs = position
        mayReplayOnStop = false
    }

    private fun writeReplay(): Boolean {
        val replay = replayPcm ?: return true
        val buffer = if (replayReady) replay else {
            outputConverter.convert(replay, replayEncoding, sharedEncoding).also {
                replayPcm = it
                replayReady = true
            }
        }
        return shared.handleBuffer(buffer, replayTimeUs, 1).also {
            if (it) clearReplay()
        }
    }

    private fun clearReplay() {
        replayPcm = null
        replayTimeUs = C.TIME_UNSET
        replayReady = false
    }

    private fun scheduleIdleRelease() {
        cancelIdleRelease()
        val lease = native ?: return
        if (lease is DirectLease) return
        val looper = Looper.myLooper() ?: return
        val handler = idleHandler ?: Handler(looper).also { idleHandler = it }
        val task = Runnable {
            if (!playing && native === lease) {
                mayReplayOnStop = true
                abandonNative(nativeInput)
                retryDirect = true
            }
        }
        idleRelease = task
        handler.postDelayed(task, 30_000L)
    }

    private fun cancelIdleRelease() {
        idleRelease?.let { idleHandler?.removeCallbacks(it) }
        idleRelease = null
    }

    private fun usbTransport(lease: NativePcmTransport): UsbPcmTransport? =
        (if (lease is DacLimitedTransport) lease.output else lease) as? UsbPcmTransport

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        parameters = playbackParameters
        val effective = if (bitPerfectRequested()) PlaybackParameters.DEFAULT else playbackParameters
        publishSignal { it.copy(appResampling = effective != PlaybackParameters.DEFAULT,
            playbackSpeed = effective.speed, pitch = effective.pitch) }
        val track = (native as? DirectLease)?.track
        if (track == null) shared.setPlaybackParameters(effective)
        else if (!bitPerfectRequested()) {
            track.playbackParams = android.media.PlaybackParams().allowDefaults()
                .setSpeed(effective.speed).setPitch(effective.pitch)
        }
        observation.refresh()
    }
    override fun getPlaybackParameters() = if (bitPerfectRequested()) PlaybackParameters.DEFAULT
        else if (native != null) parameters else shared.getPlaybackParameters()
    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
        requestedSkipSilence = skipSilenceEnabled
        if (skipSilence && native != null) directUnavailable = true
        if (sharedFactory == null || sharedSkipSilence == skipSilence && !sharedDraining)
            shared.setSkipSilenceEnabled(skipSilence)
    }
    override fun getSkipSilenceEnabled() = if (native != null) false else shared.getSkipSilenceEnabled()
    override fun flush() {
        adaptiveMeter?.reset()
        cancelIdleRelease()
        clearReplay()
        directHistory?.clear()
        native?.let { it.pause(); it.flush() }
        val configuration = pendingConfiguration
        pendingConfiguration = null
        // A seek/renderer flush deliberately discards old PCM. Flush BEFORE
        // applying its pending format, otherwise configure can requeue it forever.
        resetCounters(); processor.flush(); shared.flush(); sharedDraining = false
        clearPcmSubmission()
        if (configuration == null) clearProcessingReport(hasFormat = sharedConfigured || native != null)
        if (configuration != null) {
            closeNative()
            applyConfiguration(configuration.format, configuration.bufferSize, configuration.channels, configuration.source)
        } else if (native == null && sharedConfigured) {
            configureShared(format, configuredBufferSize, configuredChannels, resetProcessor = false)
        }
        if (playing && !nativeMustStop) native?.let(::startNative)
    }
    private fun resetCounters() {
        startUs = C.TIME_UNSET; bytesWritten = 0; headWrap = 0; lastHead = 0
        lastWriteMs = 0; draining = false; discontinuity = false; pending = null; pendingInput = null; nativeInput = null
        nativeTransitionStarted = false; nativeDrainDeadline = 0L; nativeDrainFinished = false
        previousPositionUs = AudioSink.CURRENT_POSITION_NOT_SET
        resumedNativeFrames = 0L
        resumedNativeInput = null
    }
    private var lastProcessingState = -1
    private var lastProcessingEffects: AudioEffectsState? = null
    private var lastGainTenthsDb = 0
    private var lastStereoWidthPercent = 100

    private fun clearProcessingReport(hasFormat: Boolean = true) {
        lastProcessingState = -1
        lastProcessingEffects = null
        publishSignal { it.copy(appliedEqualizer = null, appliedGainTenthsDb = null, appliedStereoWidthPercent = null,
            eqActive = false, dspActive = false, clarityEnabled = false, spatialActive = false, skipSilenceActive = false,
            bitPerfectBypassActive = hasFormat && bitPerfect,
            dspEncoding = if (hasFormat) it.dspEncoding else C.ENCODING_INVALID,
            dspRateHz = if (hasFormat) it.dspRateHz else 0) }
    }

    private fun publishProcessingState(state: AudioEffectsState, direct: Boolean = false) {
        if (!observation.reportSignalPath) return
        val spatial = !direct && PsychoacousticAudioProcessor.fullSpatialEnabled(state) && format.channelCount == 2
        val silence = !direct && sharedSkipSilence
        val clarity = !direct && processor.hasAppliedClarity
        val clarityRelease = !direct && processor.isReleasingClarity
        val key = (if (spatial) 1 else 0) or (if (silence) 2 else 0) or
            (if (clarity) 4 else 0) or (if (clarityRelease) 8 else 0)
        val gain = if (direct) 0 else processor.appliedGainTenthsDb
        val width = if (direct) 100 else processor.appliedStereoWidthPercent
        if (lastProcessingState == key && lastProcessingEffects === state &&
            lastGainTenthsDb == gain && lastStereoWidthPercent == width) return
        lastProcessingState = key
        lastProcessingEffects = state
        lastGainTenthsDb = gain
        lastStereoWidthPercent = width
        val eq = !direct && PsychoacousticAudioProcessor.hasEqualizerEffects(state, format.sampleRate, format.channelCount, spatial)
        publishSignal { it.copy(appliedEqualizer = state, appliedGainTenthsDb = gain, appliedStereoWidthPercent = width,
            eqActive = eq, clarityEnabled = clarity,
            spatialActive = spatial, skipSilenceActive = silence, dspActive = eq || clarity || clarityRelease || spatial || silence) }
    }
    private fun closeNative() {
        cancelIdleRelease()
        val lease = native
        native = null
        directHistory = null
        nativeMustStop = false
        if (lease == null) return
        observation.detach()
        runCatching { lease.close() }
        NativeOutputOwnership.release(nativeOwner)
        usbTransport(lease)?.let(UsbVolumeIntent::detach)
        nativeTransitionStarted = false
        nativeDrainDeadline = 0L
        nativeDrainFinished = false
        if (lease is DirectLease) {
            listener?.onAudioTrackReleased(AudioSink.AudioTrackConfig(lease.encoding,
                format.sampleRate, Util.getAudioTrackChannelConfig(format.channelCount), false, false, lease.bufferBytes))
        }
    }

    private fun startNative(lease: NativePcmTransport) {
        if (!runCatching { synchronizeUsbVolume(lease) && lease.play() }.getOrDefault(false)) failNative(lease)
        else if (lease is DirectLease) observation.refresh()
        else usbTransport(lease)?.let(UsbVolumeIntent::attach)
    }

    private fun failNative(lease: NativePcmTransport) {
        if (lease !== native) return
        val endpoint = if (lease is DacLimitedTransport) lease.output else lease
        if (playing && (endpoint is ExclusivePcmTransport && endpoint.routeLost() ||
                endpoint is UsbPcmTransport && !endpoint.connected()) &&
            !waitingForRoutePause && pauseForLostRoute != null) {
            // Let the application acknowledge the pause before any shared PCM
            // can reach the speaker on a vanished wired route.
            waitingForRoutePause = true
            pauseForLostRoute.invoke()
        }
        if (openedDeviceId >= 0) {
            nativeRouter.noteFailure(lease.kind, openedDeviceId, format.sampleRate, format.channelCount,
                configuredNativeBits)
            if (lease.kind == NativePcmKind.USB && !lease.dacLimited) retryDirect = true
            else blockCurrentFormat()
        } else blockCurrentFormat()
        pcmVerificationFailed = true
        mayReplayOnStop = false
        nativeMustStop = true
        runCatching { lease.pause() }
        observation.invalidateDirect()
        clearPcmSubmission(resetFailure = false)
        publishSignal { it.copy(nativeContinuityLost = true) }
    }

    private fun inspectNative(lease: NativePcmTransport) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNativeHealthMs < 250L) return
        lastNativeHealthMs = now
        if (!runCatching { lease.healthy() && synchronizeUsbVolume(lease) }.getOrDefault(false)) {
            failNative(lease)
            return
        }
        val usb = usbTransport(lease)
        val streaming = playing && lease.playedFrames() > 0 && (usb?.integrity() != false)
        val bufferSnapshot = usb?.bufferSnapshot()?.takeIf { it >= 0 }
        val interrupted = (usb?.discontinuities() ?: 0L) > 0
        val evidence = if (streaming && !lease.dacLimited && !interrupted) usb?.physicalEvidence() else null
        publishSignal { path ->
            path.copy(nativeTransportHealthy = streaming, nativeContinuityLost = path.nativeContinuityLost || interrupted,
                bufferSizeFrames = bufferSnapshot?.toInt() ?: path.bufferSizeFrames,
                bufferCapacityFrames = bufferSnapshot?.ushr(32)?.toInt() ?: path.bufferCapacityFrames,
                physicalEvidence = evidence.takeIf {
                path.submittedPcm?.matches(path) == true && path.quality.bitDepth == it?.configuration?.validBits
            })
        }
    }

    private fun synchronizeUsbVolume(lease: NativePcmTransport): Boolean {
        val usb = usbTransport(lease) ?: return true
        val audio = AudioSignalPath.state.value
        val (current, max) = if (audio.systemVolumeMax > 0) audio.systemVolume to audio.systemVolumeMax else {
            val manager = context.getSystemService(AudioManager::class.java) ?: return false
            manager.getStreamVolume(AudioManager.STREAM_MUSIC) to manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        }
        if (max <= 0 || current !in 0..max) return false
        UsbVolumeIntent.report(usb, usb.hardwareVolumeFraction())
        val deliberateChange = UsbVolumeIntent.consume(usb)
        if (deliberateChange == null && current == usbSystemVolume && max == usbSystemVolumeMax) return true
        // Ambient route volume can attenuate or mute. Only a current user
        // request may authorize the driver to increase its hardware gain.
        usbSystemVolume = current
        usbSystemVolumeMax = max
        publishSignal { it.copy(nativeTransportHealthy = false, submittedPcm = null, physicalEvidence = null) }
        reportedEncoding = C.ENCODING_INVALID
        return usb.setHardwareVolume(deliberateChange?.fraction ?: current.toFloat() / max,
            userInitiated = deliberateChange?.increase == true, explicit = deliberateChange?.remember == true)
    }

    private fun maybeRetryUsbPermission() {
        val route = permissionDevice ?: return
        val now = SystemClock.elapsedRealtime()
        if (!bitPerfect || now >= permissionCheckUntil) {
            permissionDevice = null
            return
        }
        if (now - lastPermissionProbe < 1_000L) return
        lastPermissionProbe = now
        if (UsbPcmTransport.permissionReady(context, route)) {
            permissionDevice = null
            failedDirectFormat = null
            nativeRouter.invalidateFailedOpens()
            retryDirect = true
        }
    }
    private var lastPermissionProbe = 0L

    override fun reset() {
        waitingForRoutePause = false
        setAdaptivePeriod(null)
        clearReplay()
        pendingConfiguration = null; closeNative(); observation.detach(); processor.reset(); resetCounters()
        shared.reset(); sharedConfigured = false; sharedDraining = false
        clearProcessingReport(hasFormat = false)
    }
    override fun release() {
        setAdaptivePeriod(null); clearReplay(); pendingConfiguration = null; closeNative(); observation.detach(); processor.reset(); shared.release()
        clearProcessingReport(hasFormat = false)
    }

    private data class DirectLease(val track: AudioTrack, val bufferBytes: Int, override val encoding: Int,
        val clear: () -> Unit, val approved: () -> Boolean) : NativePcmTransport {
        override val sampleRate get() = track.sampleRate
        override val channelCount get() = track.channelCount
        override val deviceName get() = track.routedDevice?.productName?.toString().orEmpty()
        override val kind = NativePcmKind.ANDROID_MIXER
        override fun play(): Boolean { track.play(); return true }
        override fun pause() = track.pause()
        override fun flush() = track.flush()
        override fun healthy() = track.state == AudioTrack.STATE_INITIALIZED
        override fun write(buffer: ByteBuffer) = track.write(buffer, buffer.remaining(), AudioTrack.WRITE_NON_BLOCKING)
        override fun playedFrames() = track.playbackHeadPosition.toLong() and 0xffff_ffffL
        override fun close() {
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.release() }
            runCatching(clear)
        }
    }

    /** API-34 references are isolated so Android 7–13 always use the shared sink. */
    @RequiresApi(34)
    private object NativeUsb {
        fun open(context: Context, input: Format, attributes: AudioAttributes, preferred: AudioDeviceInfo?,
            session: Int, requestedBuffer: Int, encodings: List<Int>, mixerChanged: (AudioTrack) -> Unit): DirectLease? {
            if (input.sampleMimeType != MimeTypes.AUDIO_RAW || input.sampleRate <= 0) return null
            val manager = context.getSystemService(AudioManager::class.java) ?: return null
            val attrs = attributes.audioAttributesV21.audioAttributes
            val route = preferred ?: runCatching { manager.getAudioDevicesForAttributes(attrs).firstOrNull() }.getOrNull()
            if (route == null || route.type !in intArrayOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_USB_ACCESSORY)) return null
            val channelMask = Util.getAudioTrackChannelConfig(input.channelCount)
            if (channelMask == 0) return null
            var selected = false
            var track: AudioTrack? = null
            try {
                val supported = manager.getSupportedMixerAttributes(route)
                val mixer = encodings.firstNotNullOfOrNull { encoding ->
                    supported.firstOrNull { profile ->
                        profile.mixerBehavior == android.media.AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT &&
                            profile.format.encoding == encoding && profile.format.sampleRate == input.sampleRate &&
                            profile.format.channelMask == channelMask
                    }
                } ?: return null
                val desired = mixer.format
                if (!manager.setPreferredMixerAttributes(attrs, route, mixer)) return null
                selected = true
                val min = AudioTrack.getMinBufferSize(desired.sampleRate, channelMask, desired.encoding)
                if (min <= 0) { manager.clearPreferredMixerAttributes(attrs, route); return null }
                val frameSize = Util.getPcmFrameSize(desired.encoding, input.channelCount)
                val bytes = maxOf(min * 2, requestedBuffer, input.sampleRate / 4 * frameSize)
                    .coerceAtMost(4 * 1024 * 1024).let { (it + frameSize - 1) / frameSize * frameSize }
                track = AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(desired)
                    .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(bytes)
                    .setSessionId(session.takeIf { it > 0 } ?: AudioManager.AUDIO_SESSION_ID_GENERATE).build()
                if (track.state != AudioTrack.STATE_INITIALIZED || !track.setPreferredDevice(route)) {
                    track.release(); manager.clearPreferredMixerAttributes(attrs, route); return null
                }
                val activeTrack = track
                val handler = Handler(Looper.myLooper() ?: Looper.getMainLooper())
                val listener = AudioManager.OnPreferredMixerAttributesChangedListener { changedAttrs, device, _ ->
                    if (changedAttrs == attrs && device.id == route.id) mixerChanged(activeTrack)
                }
                val registered = runCatching {
                    manager.addOnPreferredMixerAttributesChangedListener({ handler.post(it) }, listener)
                }.isSuccess
                return DirectLease(track, bytes, desired.encoding, {
                    if (registered) runCatching { manager.removeOnPreferredMixerAttributesChangedListener(listener) }
                    if (manager.getPreferredMixerAttributes(attrs, route) == mixer)
                        manager.clearPreferredMixerAttributes(attrs, route)
                }, {
                    track.routedDevice?.id == route.id && track.sampleRate == desired.sampleRate &&
                        track.audioFormat == desired.encoding && track.channelCount == input.channelCount &&
                        track.channelConfiguration == channelMask &&
                        manager.getPreferredMixerAttributes(attrs, route) == mixer
                })
            } catch (_: RuntimeException) {
                track?.release()
                if (selected) runCatching { manager.clearPreferredMixerAttributes(attrs, route) }
                return null
            }
        }
    }

    private class TrackObservation(val reportSignalPath: Boolean) {
        private fun publishSignal(block: (SignalPathState) -> SignalPathState) {
            if (reportSignalPath) AudioSignalPath.update(block)
        }
        private var track: AudioTrack? = null
        private var direct = false
        private var lease: DirectLease? = null
        var directLost: () -> Unit = {}
        var usbRouteChanged: () -> Unit = {}
        var routedDeviceChanged: (previous: Int?, current: Int) -> Unit = { _, _ -> }
        private var lastHealthMs = 0L
        private var underruns = 0
        @Volatile var routeFloatSupported: Boolean? = null
            private set
        @Volatile var routeId: Int? = null
            private set
        var lastRoutedDeviceId: Int? = null
            private set
        private var probedRate = 0
        private var probedChannels = 0
        private var probedBuiltIn = false
        var useBuiltInPcm: () -> Boolean = { false }
        var keepDirect: () -> Boolean = { true }
        private val routeListener = AudioRouting.OnRoutingChangedListener { if (it === track) refresh() }
        fun refreshTrack(expected: AudioTrack) { if (expected === track) refresh() }
        fun invalidateDirect() = publishSignal {
            it.copy(directApproved = false, submittedPcm = null, nativeTransportHealthy = false, physicalEvidence = null)
        }
        fun attach(value: AudioTrack, direct: Boolean, lease: DirectLease?) {
            detach(); track = value; this.direct = direct; this.lease = lease; underruns = 0; lastHealthMs = 0
            value.addOnRoutingChangedListener(routeListener, Handler(Looper.myLooper() ?: Looper.getMainLooper()))
            refresh()
        }
        fun refresh() {
            val audio = track ?: return
            runCatching {
                val route = audio.routedDevice
                val usb = route?.type in listOf(AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY)
                val includeBuiltIn = useBuiltInPcm()
                if (route != null && (routeId != route.id || probedRate != audio.sampleRate ||
                        probedChannels != audio.channelCount || probedBuiltIn != includeBuiltIn)) {
                    if (lastRoutedDeviceId != route.id) {
                        val previous = lastRoutedDeviceId
                        lastRoutedDeviceId = route.id
                        routedDeviceChanged(previous, route.id)
                        if (!direct && usb) usbRouteChanged()
                    }
                    routeFloatSupported = OutputPrecisionPolicy.supportsFloat(route, audio.sampleRate, audio.channelCount,
                        if (Build.VERSION.SDK_INT >= 29) audio.audioAttributes else android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build(),
                        includeBuiltIn = includeBuiltIn)
                    probedBuiltIn = includeBuiltIn
                    probedRate = audio.sampleRate; probedChannels = audio.channelCount
                    routeId = route.id
                }
                val approved = direct && usb && keepDirect() && lease?.approved?.invoke() == true
                if (direct && !approved && keepDirect() && (route != null ||
                        (routeId != null && audio.playState == AudioTrack.PLAYSTATE_PLAYING))) directLost()
                publishSignal { it.copy(outputDevice = route?.productName?.toString() ?: "System output",
                    outputType = when (route?.type) {
                        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB DAC"
                        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headphones"
                        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth"
                        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> "Device Speaker"
                        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Device Earpiece"
                        AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_AUX_LINE -> "Analog output"
                        else -> "System output"
                    }, outputRateHz = audio.sampleRate, directApproved = approved,
                    outputEncoding = audio.audioFormat, outputChannels = audio.channelCount,
                    bufferSizeFrames = audio.bufferSizeInFrames, bufferCapacityFrames = audio.bufferCapacityInFrames,
                    outputRouteVerified = route != null,
                    mode = if (direct) "Direct" else if (Build.VERSION.SDK_INT >= 29 && audio.isOffloadedPlayback) "Offload" else "Shared") }
            }.onFailure {
                invalidateDirect()
                if (direct) directLost()
            }
        }
        fun health() {
            val now = SystemClock.elapsedRealtime()
            if (now - lastHealthMs < 1_000L) return
            lastHealthMs = now
            if (direct) refresh()
            runCatching { val count = track?.underrunCount ?: 0
                if (count != underruns) { underruns = count; publishSignal { it.copy(glitches = count) } }
            }
        }
        fun detach() {
            track?.let { runCatching { it.removeOnRoutingChangedListener(routeListener) } }
            track = null; lease = null; direct = false; routeId = null; routeFloatSupported = null
            publishSignal { it.copy(outputEncoding = C.ENCODING_INVALID, outputChannels = 0,
                outputRouteVerified = false, outputRateHz = 0, directApproved = false, submittedPcm = null,
                nativeKind = null, nativeTransportHealthy = false, nativeValidBits = 0, dacLimited = false, physicalEvidence = null, bufferSizeFrames = 0, bufferCapacityFrames = 0) }
        }
    }
}
