package com.example.playback.dsd

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import com.example.playback.AudioSignalPath
import com.example.playback.BitPerfectAudioSink
import com.example.playback.DsdOutputMode
import com.example.playback.DsdPlaybackPath
import com.example.playback.PcmPlaybackIdentity
import com.example.playback.SubmittedDsd
import com.example.playback.nativeaudio.NativeOutputOwnership
import com.example.playback.nativeaudio.NativePcmKind
import com.example.playback.nativeaudio.NativePcmRouter
import com.example.playback.nativeaudio.PcmHandoffHistory
import com.example.playback.nativeaudio.UsbPcmTransport
import com.example.playback.nativeaudio.UsbVolumeIntent
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** DSD bypasses the normal PCM sink completely while USB owns the output. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class DsdAudioSink(
    context: Context,
    internal val pcmSink: AudioSink,
    private val bitPerfect: () -> Boolean,
    private val dsdMode: () -> DsdOutputMode,
    private val allowFixed: () -> Boolean,
    private val pauseForLostRoute: (() -> Unit)? = null
) : ForwardingAudioSink(pcmSink) {
    private val app = context.applicationContext
    private val router = NativePcmRouter(app)
    private var format: Format? = null
    private var next: Configuration? = null
    private var decimator: DsdPcmDecimator? = null
    private var lease: UsbPcmTransport? = null
    private var packer: DsdWirePacker? = null
    private var history: PcmHandoffHistory? = null
    private var replay: ByteBuffer? = null
    private var replayTimeUs = C.TIME_UNSET
    private var pcmConfigured = false
    private var playing = false
    private var finished = false
    private var eosPcm = false
    private var pcmDiscontinuity = false
    private var volume = 1f
    private var systemVolume = -1
    private var systemVolumeMax = -1
    private var lastHealthMs = 0L
    private var permissionRoute: AudioDeviceInfo? = null
    private val audioManager = app.getSystemService(AudioManager::class.java)
    private var routeHandler: Handler? = null
    private var routeChanged = false
    private var currentUsbRoute = -1
    private var observedPlatformRoute: Int? = null
    private var idleTask: Runnable? = null
    private var idleReleased = false
    private var pausedDsdPositionUs = AudioSink.CURRENT_POSITION_NOT_SET
    private var lastDrainPositionUs = AudioSink.CURRENT_POSITION_NOT_SET
    private data class Attempt(val device: Int, val rate: Int, val channels: Int, val mode: DsdOutputMode, val fixed: Boolean)
    private val failed = LinkedHashMap<Attempt, Long>()
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) { routeChanged = true }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) { routeChanged = true }
    }
    private var permissionDeadlineMs = 0L
    private var lastPermissionCheckMs = 0L
    private var firstWrittenUs = C.TIME_UNSET
    private var firstWireFrame: Long? = null
    private var paddedWireFrame: Long? = null
    private var writtenFrames = 0L
    private var sawContinuityLoss = false
    private var blockedUntilPause = false
    private var switchTransport = false
    private var observedMode = DsdOutputMode.AUTOMATIC
    private var observedBitPerfect = false
    private var observedAllowFixed = false
    private var period: Any? = null
    private var pendingIdentity: PcmPlaybackIdentity? = null
    private var submittedIdentity: PcmPlaybackIdentity? = null
    private var attributes = AudioAttributes.DEFAULT
    private var preferred: AudioDeviceInfo? = null
    private var inputOwner: ByteBuffer? = null
    private var pending: ByteBuffer? = null
    private var buffer = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN)
    private var pendingTimeUs = C.TIME_UNSET
    private var pendingWireFrame: Long? = null
    private var carry: ByteBuffer? = null
    private var nextCarry: ByteBuffer? = null
    private var nextCarryTimeUs = C.TIME_UNSET
    private var carryTimeUs = C.TIME_UNSET
    private var nextCarryFrame: Long? = null
    private var carryFrame: Long? = null
    private var startingSourcePosition = 0
    private var carriedAtStart = false
    private var sourceTimeUs = C.TIME_UNSET
    private var pcmRecoveryFrame: ByteBuffer? = null
    private var pcmRecoveryTimeUs = C.TIME_UNSET
    private var lastProgressMs = 0L
    private var drainStartMs = 0L
    private var lastPositionUs = C.TIME_UNSET
    private var pcmStartUs = C.TIME_UNSET
    private var pcmOutputFrames = 0L
    private var pcmFramesToDiscard = 0
    private var packetSource: ByteBuffer? = null
    private var packet: DsdPacket.Data? = null
    private var lastPacketEndUs = C.TIME_UNSET

    private data class Configuration(val format: Format, val bufferBytes: Int, val channels: IntArray?)

    fun setOutputPeriod(period: Any?) {
        if (this.period != period) submittedIdentity = null
        this.period = period
    }

    override fun getFormatSupport(format: Format): Int =
        if (format.sampleMimeType == DsdFormat.MIME) {
            if (knownFormat(format)) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED
        } else super.getFormatSupport(format)

    override fun supportsFormat(format: Format): Boolean = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    private fun knownFormat(format: Format): Boolean = DsdFormat.supportsRate(format.sampleRate) && format.channelCount in 1..2

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        val configuration = Configuration(inputFormat, specifiedBufferSize, outputChannels?.clone())
        if (format != null || inputFormat.sampleMimeType == DsdFormat.MIME && pcmConfigured) {
            next = configuration
        } else apply(configuration)
    }

    private fun apply(configuration: Configuration) {
        val input = configuration.format
        closeUsb()
        idleReleased = false
        pausedDsdPositionUs = AudioSink.CURRENT_POSITION_NOT_SET
        resetBuffers()
        if (input.sampleMimeType != DsdFormat.MIME) {
            if (format != null) publish(null)
            stopRouteObservation()
            format = null
            decimator?.close()
            decimator = null
            (pcmSink as? BitPerfectAudioSink)?.setAdaptivePeriod(period)
            pcmSink.configure(input, configuration.bufferBytes, configuration.channels)
            pcmConfigured = true
            return
        }
        require(knownFormat(input))
        val map = configuration.channels
        require(map == null || map.size == input.channelCount && map.indices.all { map[it] == it })
        if (pcmConfigured) pcmSink.reset()
        pcmConfigured = false
        format = input
        startRouteObservation()
        openDsdOrPcm()
    }

    private fun openDsdOrPcm() {
        val input = checkNotNull(format)
        decimator?.close()
        decimator = null
        observedMode = dsdMode()
        observedBitPerfect = bitPerfect()
        observedAllowFixed = allowFixed()
        switchTransport = false
        permissionRoute = null
        idleReleased = false
        if (observedBitPerfect && observedMode != DsdOutputMode.CONVERT_TO_PCM && volume == 1f &&
            streamVolume()?.let { (level, _) -> level > 0 } == true &&
            NativeOutputOwnership.acquire(this)) {
            val candidate = runCatching {
                val device = activeUsbRoute() ?: return@runCatching null
                currentUsbRoute = device.id
                val awaitingPermission = UsbPcmTransport.pendingDsdPermission(app, device)
                if (awaitingPermission) {
                    permissionRoute = device
                    permissionDeadlineMs = SystemClock.elapsedRealtime() + 45_000L
                }
                val attempt = Attempt(device.id, input.sampleRate, input.channelCount, observedMode, observedAllowFixed)
                val now = SystemClock.elapsedRealtime()
                if (failed[attempt]?.let { now - it < 15_000L } == true) return@runCatching null
                val native = if (observedMode != DsdOutputMode.DOP)
                    UsbPcmTransport.openNativeDsd(app, device, input.sampleRate, input.channelCount, observedAllowFixed) else null
                val opened = native ?: if (observedMode != DsdOutputMode.NATIVE_DSD)
                    UsbPcmTransport.openDop(app, device, input.sampleRate, input.channelCount, observedAllowFixed) else null
                if (opened == null && !awaitingPermission) {
                    if (failed.size >= 12) failed.remove(failed.keys.first())
                    failed[attempt] = now
                }
                opened
            }.getOrNull()
            if (candidate != null) {
                lease = candidate
                val wire = checkNotNull(candidate.dsdWire)
                val packetizer = DsdWirePacker(input.channelCount, wire)
                packer = packetizer
                history = PcmHandoffHistory(packetizer.outputFrameBytes,
                    minOf(candidate.sampleRate / 8 + 32, (512 * 1024) / packetizer.outputFrameBytes))
                if (startOrHold(candidate)) {
                    if (playing) UsbVolumeIntent.attach(candidate)
                    lastHealthMs = 0
                    publish(if (wire.isRaw) DsdPlaybackPath.NATIVE else DsdPlaybackPath.DOP)
                    return
                }
                closeUsb()
            } else NativeOutputOwnership.release(this)
        }
        configurePcm()
    }

    private fun configurePcm() {
        val input = checkNotNull(format)
        decimator?.close()
        val platformAttributes = attributes.audioAttributesV21.audioAttributes
        val target = router.activeDevice(platformAttributes, preferred, observedPlatformRoute)
        val activeRate = if (Build.VERSION.SDK_INT >= 34 && target != null) {
            runCatching { audioManager?.getPreferredMixerAttributes(platformAttributes, target)?.format?.sampleRate }.getOrNull()
        } else null
        val rate = DsdPcmDecimator.selectOutputRate(input.sampleRate, target?.sampleRates ?: intArrayOf(), activeRate) { candidate ->
            bitPerfect() && target != null && router.mayOpen(target) && Build.VERSION.SDK_INT >= 29 && runCatching {
                val pcm = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(candidate)
                    .setChannelMask(if (input.channelCount == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
                AudioTrack.isDirectPlaybackSupported(pcm, platformAttributes)
            }.getOrDefault(false)
        }
        val converter = DsdPcmDecimator(input.sampleRate, input.channelCount, rate)
        decimator = converter
        pcmSink.configure(input.buildUpon().setSampleMimeType(MimeTypes.AUDIO_RAW).setCodecs(null)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT).setSampleRate(converter.outputRateHz)
            .setInitializationData(emptyList()).build(), 0, null)
        pcmConfigured = true
        pcmFramesToDiscard = 0
        pcmDiscontinuity = true
        if (playing) pcmSink.play()
        publish(DsdPlaybackPath.CONVERTED)
    }

    override fun handleBuffer(source: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (blockedUntilPause || !drainReplay()) return false
        next?.let {
            if (inputOwner == null) {
                if (!finishCurrent()) return false
                next = null
                apply(it)
            }
        }
        if (format == null) return pcmSink.handleBuffer(source, presentationTimeUs, encodedAccessUnitCount)
        if (Build.VERSION.SDK_INT < 33 && lease == null && inputOwner == null) {
            // Android 12 publishes the actual route after the safe shared
            // AudioTrack opens. Never infer it by enumerating USB devices.
            val observed = (pcmSink as? BitPerfectAudioSink)?.observedRouteId()
            if (observed != observedPlatformRoute) {
                observedPlatformRoute = observed
                routeChanged = true
            }
        }
        if (routeChanged && inputOwner == null) refreshRoute()
        if (blockedUntilPause) return false
        if (idleReleased) return false
        if (playing && lease == null) checkPermission()
        if (inputOwner == null && (switchTransport || observedMode != dsdMode() ||
                observedBitPerfect != bitPerfect() || observedAllowFixed != allowFixed())) {
            if (!finishCurrent()) return false
            closeUsb()
            if (pcmConfigured) pcmSink.reset()
            pcmConfigured = false
            resetBuffers()
            openDsdOrPcm()
        }
        val input = checkNotNull(format)
        if (input.initializationData.firstOrNull()?.contentEquals(DsdPacket.descriptor) != true) {
            return if (lease == null) handleConverted(source, presentationTimeUs) else handleUsb(source, presentationTimeUs)
        }
        if (packetSource !== source) {
            packet = DsdPacket.read(source, input.sampleRate, input.channelCount)
            packetSource = source
        }
        val current = checkNotNull(packet)
        val start = current.frame * 16
        lastPacketEndUs = presentationTimeUs + (start + current.validBitsPerChannel) * 1_000_000 / input.sampleRate -
            start * 1_000_000 / input.sampleRate
        val done = if (lease == null) {
            if (pcmStartUs == C.TIME_UNSET && inputOwner == null && pcmRecoveryFrame == null) {
                primeConverter(current.frame, presentationTimeUs, current.history.duplicate())
            }
            handleConverted(current.payload, presentationTimeUs)
        } else handleUsb(current.payload, presentationTimeUs)
        if (done) {
            source.position(source.limit())
            packetSource = null
            packet = null
        }
        return done
    }

    private fun primeConverter(frame: Long, timeUs: Long, preceding: ByteBuffer) {
        val converter = checkNotNull(decimator)
        val rate = checkNotNull(format).sampleRate
        pcmFramesToDiscard = converter.prime(preceding, frame)
        val aligned = frame + converter.shiftToPcmFrame(frame)
        pcmStartUs = timeUs + aligned * 16_000_000 / rate - frame * 16_000_000 / rate
    }

    private fun drainReplay(): Boolean {
        val data = replay ?: return true
        if (idleReleased || !playing) return false
        val done = if (lease == null) handleConverted(data, replayTimeUs) else handleUsb(data, replayTimeUs)
        if (done) replay = null
        return done
    }

    private fun activeUsbRoute() = router.activeDevice(attributes.audioAttributesV21.audioAttributes,
        preferred, (pcmSink as? BitPerfectAudioSink)?.observedRouteId())?.takeIf(NativePcmRouter::isUsb)

    private fun startRouteObservation() {
        if (routeHandler != null) return
        val looper = Looper.myLooper() ?: return
        val handler = Handler(looper)
        if (runCatching { audioManager?.registerAudioDeviceCallback(devices, handler) }.isSuccess) routeHandler = handler
    }

    private fun stopRouteObservation() {
        cancelIdleRelease()
        if (routeHandler != null) runCatching { audioManager?.unregisterAudioDeviceCallback(devices) }
        routeHandler = null
        idleReleased = false
        pausedDsdPositionUs = AudioSink.CURRENT_POSITION_NOT_SET
        routeChanged = false
        currentUsbRoute = -1
        observedPlatformRoute = null
        failed.clear()
    }

    private fun refreshRoute() {
        routeChanged = false
        val route = activeUsbRoute()?.id ?: -1
        if (route == currentUsbRoute) return
        currentUsbRoute = route
        failed.clear()
        val usb = lease
        if (usb == null) {
            if (route >= 0 && bitPerfect() && dsdMode() != DsdOutputMode.CONVERT_TO_PCM) switchTransport = true
        } else {
            usb.pause()
            if (playing && pauseForLostRoute != null) {
                blockedUntilPause = true
                pauseForLostRoute.invoke()
            }
            fallback(null, checkNotNull(packer), 0)
        }
    }

    private fun scheduleIdleRelease() {
        val usb = lease ?: return
        val handler = routeHandler ?: return
        val check = Runnable {
            if (playing || lease !== usb || next != null || inputOwner != null || pending != null || carry != null ||
                replay != null || finished || !usb.healthy()) return@Runnable
            val confirmed = usb.playedFrames()
            if (confirmed > writtenFrames) return@Runnable
            val unplayed = if (confirmed < writtenFrames) {
                val wire = packer ?: return@Runnable
                val queued = history?.recover(confirmed, writtenFrames) ?: return@Runnable
                wire.unpack(queued)
            } else null
            pausedDsdPositionUs = getCurrentPositionUs(false)
            closeUsb()
            resetBuffers()
            replay = unplayed
            replayTimeUs = pausedDsdPositionUs
            idleReleased = true
            publish(null)
        }
        idleTask = check
        handler.postDelayed(check, 30_000L)
    }

    private fun cancelIdleRelease() {
        idleTask?.let { routeHandler?.removeCallbacks(it) }
        idleTask = null
    }

    private fun checkPermission() {
        val route = permissionRoute ?: return
        val now = SystemClock.elapsedRealtime()
        if (now >= permissionDeadlineMs) {
            permissionRoute = null
            return
        }
        if (now - lastPermissionCheckMs < 1_000L) return
        lastPermissionCheckMs = now
        if (activeUsbRoute()?.id != route.id) {
            permissionRoute = null
        } else if (UsbPcmTransport.permissionReady(app, route)) {
            permissionRoute = null
            failed.clear()
            switchTransport = true
        }
    }

    private fun handleConverted(source: ByteBuffer, timeUs: Long): Boolean {
        pcmRecoveryFrame?.let {
            if (!convertAndWrite(it, pcmRecoveryTimeUs, recovery = true)) return false
            pcmRecoveryFrame = null
        }
        return convertAndWrite(source, timeUs, recovery = false)
    }

    private fun convertAndWrite(source: ByteBuffer, timeUs: Long, recovery: Boolean): Boolean {
        val converter = checkNotNull(decimator)
        if (pending == null) {
            inputOwner = source
            if (pcmStartUs == C.TIME_UNSET) pcmStartUs = timeUs
            pendingTimeUs = pcmStartUs + pcmOutputFrames * 1_000_000L / converter.outputRateHz
            val out = output(converter.maxOutputBytes(source.remaining()))
            converter.process(source, out)
            out.flip()
            discardPcmPreroll(out)
            pcmOutputFrames += out.remaining() / (4 * checkNotNull(format).channelCount)
            pending = out
        } else check(inputOwner === source)
        if (pcmDiscontinuity) {
            pcmSink.handleDiscontinuity()
            pcmDiscontinuity = false
        }
        val data = checkNotNull(pending)
        if (data.hasRemaining() && !pcmSink.handleBuffer(data, pendingTimeUs, 1)) return false
        pending = null
        inputOwner = null
        if (!recovery) publish(DsdPlaybackPath.CONVERTED)
        return true
    }

    private fun discardPcmPreroll(buffer: ByteBuffer) {
        if (pcmFramesToDiscard == 0) return
        val frameBytes = 4 * checkNotNull(format).channelCount
        val discarded = minOf(pcmFramesToDiscard, buffer.remaining() / frameBytes)
        buffer.position(buffer.position() + discarded * frameBytes)
        pcmFramesToDiscard -= discarded
    }

    private fun handleUsb(source: ByteBuffer, timeUs: Long): Boolean {
        val usb = checkNotNull(lease)
        val wire = checkNotNull(packer)
        if (pending == null) {
            require(source.remaining() % wire.sourceFrameBytes == 0)
            inputOwner = source
            startingSourcePosition = source.position()
            sourceTimeUs = timeUs
            pendingIdentity = AudioSignalPath.state.value.pcmIdentity?.takeIf { it.period == period }
            carriedAtStart = carry != null
            val available = source.remaining() / wire.sourceFrameBytes + if (carriedAtStart) 1 else 0
            val out = output(available / wire.sourceFramesPerOutput * wire.outputFrameBytes)
            val copy = source.duplicate()
            if (wire.sourceFramesPerOutput == 1) {
                while (copy.hasRemaining()) wire.pack(copy, null, out)
            } else {
                carry?.let { if (copy.hasRemaining()) wire.pack(it.duplicate(), copy, out) }
                while (copy.remaining() >= 2 * wire.sourceFrameBytes) wire.pack(copy, copy, out)
                nextCarry = when {
                    copy.hasRemaining() -> copyFrame(copy, wire.sourceFrameBytes)
                    out.position() == 0 -> carry
                    else -> null
                }
                nextCarryTimeUs = if (copy.hasRemaining()) timeUs + 16L * 1_000_000 *
                    (copy.position() - startingSourcePosition) / wire.sourceFrameBytes / checkNotNull(format).sampleRate
                    else carryTimeUs
                nextCarryFrame = if (copy.hasRemaining()) packet?.takeIf { it.payload === source }?.let {
                    it.frame + copy.position() / wire.sourceFrameBytes
                } else carryFrame
            }
            pendingTimeUs = if (carriedAtStart) carryTimeUs else timeUs
            pendingWireFrame = if (carriedAtStart) carryFrame else packet?.takeIf { it.payload === source }?.let {
                it.frame + startingSourcePosition / wire.sourceFrameBytes
            }
            out.flip()
            pending = out
        } else check(inputOwner === source)
        val data = checkNotNull(pending)
        val before = data.position()
        if (data.hasRemaining()) {
            val now = SystemClock.elapsedRealtime()
            if (lastProgressMs == 0L) lastProgressMs = now
            val written = runCatching { usb.write(data) }.getOrDefault(-1)
            if (written < 0 || written % wire.outputFrameBytes != 0 || data.position() - before != written ||
                playing && written == 0 && now - lastProgressMs > 2_500L) {
                fallback(source, wire, data.position())
                return false
            }
            if (written > 0) {
                if (firstWrittenUs == C.TIME_UNSET) {
                    firstWrittenUs = pendingTimeUs
                    firstWireFrame = pendingWireFrame
                }
                lastProgressMs = now
                history?.append(data, before, written, writtenFrames)
                writtenFrames += written / wire.outputFrameBytes
                submittedIdentity = pendingIdentity
            }
            if (now - lastHealthMs >= 250L) {
                lastHealthMs = now
                if (!usb.healthy() || !syncHardwareVolume(usb)) {
                    fallback(source, wire, data.position())
                    return false
                }
                sawContinuityLoss = sawContinuityLoss || usb.discontinuities() > 0
                publish(if (wire.wire.isRaw) DsdPlaybackPath.NATIVE else DsdPlaybackPath.DOP)
            }
        }
        if (data.hasRemaining()) return false
        source.position(source.limit())
        carry = nextCarry
        carryTimeUs = nextCarryTimeUs
        carryFrame = nextCarryFrame
        nextCarry = null
        pending = null
        inputOwner = null
        return true
    }

    private fun fallback(source: ByteBuffer?, wire: DsdWirePacker, sentBytes: Int) {
        val usb = lease ?: return
        val sent = sentBytes / wire.outputFrameBytes * wire.sourceFramesPerOutput
        if (source != null) source.position((startingSourcePosition +
            (sent - if (carriedAtStart) 1 else 0).coerceAtLeast(0) * wire.sourceFrameBytes).coerceAtMost(source.limit()))
        val sourceFramesSent = (sent - if (carriedAtStart) 1 else 0).coerceAtLeast(0)
        val carryToRecover = carry.takeIf { sent == 0 }
        val unsubmitted = usb.unsubmittedFrames()
        val tailStart = writtenFrames - unsubmitted
        val confirmedTail = if (firstWrittenUs != C.TIME_UNSET && unsubmitted in 1..writtenFrames) {
            history?.recover(tailStart, writtenFrames)?.let(wire::unpack)?.apply {
                if (paddedWireFrame == writtenFrames - 1) limit(limit() - wire.sourceFrameBytes)
            }
        } else null
        val conversionFrame = when {
            confirmedTail != null -> firstWireFrame?.plus(tailStart * wire.sourceFramesPerOutput)
            carryToRecover != null -> carryFrame
            else -> packet?.takeIf { it.payload === source }?.let { it.frame + source!!.position() / wire.sourceFrameBytes }
        }
        val prior = conversionFrame?.let { frame ->
            val input = checkNotNull(format)
            val want = DsdPacket.historyFrames(input.sampleRate)
            val atWire = firstWireFrame?.let { (frame - it) / wire.sourceFramesPerOutput }
            val backed = atWire?.takeIf { it > 0 && firstWireFrame!! + it * wire.sourceFramesPerOutput == frame }
                ?.let { end ->
                    val begin = (end - (want + wire.sourceFramesPerOutput - 1) / wire.sourceFramesPerOutput).coerceAtLeast(0)
                    history?.recover(begin, end)?.let(wire::unpack)
                }
            backed ?: packet?.let { DsdPacket.historyBefore(it, frame, input.sampleRate, input.channelCount) }
        }
        pcmRecoveryFrame = when {
            confirmedTail != null && carryToRecover != null -> ByteBuffer.allocateDirect(
                confirmedTail.remaining() + carryToRecover.remaining()).apply {
                put(confirmedTail)
                put(carryToRecover.duplicate())
                flip()
            }
            confirmedTail != null -> confirmedTail
            else -> carryToRecover
        }
        pcmRecoveryTimeUs = if (confirmedTail != null) firstWrittenUs + tailStart * 1_000_000L / usb.sampleRate
            else carryTimeUs
        if (playing && !blockedUntilPause && !usb.connected() && pauseForLostRoute != null) {
            blockedUntilPause = true
            pauseForLostRoute.invoke()
        }
        sawContinuityLoss = true
        lastPositionUs = getCurrentPositionUs(false)
        closeUsb()
        pending = null
        inputOwner = null
        carry = null
        nextCarry = null
        pcmStartUs = when {
            pcmRecoveryFrame != null -> pcmRecoveryTimeUs
            source != null && sourceTimeUs != C.TIME_UNSET ->
                sourceTimeUs + 16L * sourceFramesSent * 1_000_000 / checkNotNull(format).sampleRate
            else -> C.TIME_UNSET
        }
        configurePcm()
        if (conversionFrame != null && prior != null && pcmStartUs != C.TIME_UNSET) {
            primeConverter(conversionFrame, pcmStartUs, prior)
        }
    }

    private fun finishCurrent(): Boolean {
        val usb = lease
        if (usb == null) {
            pcmRecoveryFrame?.let {
                if (!convertAndWrite(it, pcmRecoveryTimeUs, recovery = true)) return false
                pcmRecoveryFrame = null
            }
            val converter = decimator
            if (converter != null && !eosPcm) {
                if (pending == null) {
                    val out = output(converter.maxOutputBytes(0) + 4096)
                    converter.drain(out)
                    out.flip()
                    discardPcmPreroll(out)
                    pending = out
                    pendingTimeUs = if (pcmStartUs == C.TIME_UNSET) 0L
                        else pcmStartUs + pcmOutputFrames * 1_000_000L / converter.outputRateHz
                }
                val data = checkNotNull(pending)
                if (data.hasRemaining() && !pcmSink.handleBuffer(data, pendingTimeUs, 1)) return false
                pending = null
                eosPcm = true
            }
            if (!pcmConfigured) return true
            pcmSink.playToEndOfStream()
            if (pcmSink.isEnded) return true
            val position = pcmSink.getCurrentPositionUs(false)
            val now = SystemClock.elapsedRealtime()
            if (drainStartMs == 0L || lastDrainPositionUs != position) {
                lastDrainPositionUs = position
                drainStartMs = now
            }
            if (!playing || now - drainStartMs < 2_500L) return false
            sawContinuityLoss = true
            pcmSink.reset()
            pcmConfigured = false
            return true
        }
        val wire = checkNotNull(packer)
        carry?.let {
            if (pending == null) {
                val out = output(wire.outputFrameBytes)
                wire.pack(it.duplicate(), null, out)
                pending = out.flip() as ByteBuffer
            }
            val data = checkNotNull(pending)
            val n = runCatching { usb.write(data) }.getOrDefault(-1)
            if (n < 0) {
                fallback(null, wire, 0)
                return false
            }
            if (data.hasRemaining()) {
                val now = SystemClock.elapsedRealtime()
                if (drainStartMs == 0L) drainStartMs = now
                if (playing && now - drainStartMs >= 2_500L) fallback(null, wire, 0)
                return false
            }
            if (firstWrittenUs == C.TIME_UNSET) {
                firstWrittenUs = carryTimeUs
                firstWireFrame = carryFrame
            }
            history?.append(data, 0, wire.outputFrameBytes, writtenFrames)
            paddedWireFrame = writtenFrames
            writtenFrames++
            carry = null
            pending = null
        }
        if (usb.playedFrames() >= writtenFrames) return true
        val now = SystemClock.elapsedRealtime()
        if (drainStartMs == 0L) drainStartMs = now
        if (!usb.healthy() || playing && now - drainStartMs > 2_500L) {
            fallback(null, wire, 0)
        }
        return false
    }

    override fun playToEndOfStream() {
        if (format == null) pcmSink.playToEndOfStream()
        else if (!blockedUntilPause && drainReplay()) finished = finishCurrent()
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        if (idleReleased) return pausedDsdPositionUs
        val usb = lease ?: return pcmSink.getCurrentPositionUs(sourceEnded).let {
            if (it != AudioSink.CURRENT_POSITION_NOT_SET) it else
                lastPositionUs.takeUnless { value -> value == C.TIME_UNSET } ?: AudioSink.CURRENT_POSITION_NOT_SET
        }
        if (firstWrittenUs == C.TIME_UNSET) return pausedDsdPositionUs
        val position = firstWrittenUs + usb.playedFrames().coerceIn(0, writtenFrames) * 1_000_000L / usb.sampleRate
        return if (lastPacketEndUs != C.TIME_UNSET) minOf(position, lastPacketEndUs) else position
    }

    override fun hasPendingData(): Boolean = pending != null || carry != null || pcmRecoveryFrame != null || replay != null ||
        (lease?.let { it.playedFrames() < writtenFrames } ?: pcmSink.hasPendingData())

    override fun isEnded(): Boolean = if (format == null) pcmSink.isEnded else finished

    override fun play() {
        cancelIdleRelease()
        playing = true
        if (idleReleased && format != null) {
            openDsdOrPcm()
            return
        }
        val usb = lease
        if (usb == null) pcmSink.play()
        else if (!startOrHold(usb)) fallback(inputOwner, checkNotNull(packer), pending?.position() ?: 0)
        else UsbVolumeIntent.attach(usb)
    }

    override fun pause() {
        playing = false
        blockedUntilPause = false
        lease?.let {
            UsbVolumeIntent.detach(it)
            it.pause()
        } ?: pcmSink.pause()
        val currentWire = packer?.wire
        if (currentWire != null) publish(if (currentWire.isRaw) DsdPlaybackPath.NATIVE else DsdPlaybackPath.DOP)
        scheduleIdleRelease()
    }

    override fun flush() {
        cancelIdleRelease()
        idleReleased = false
        pausedDsdPositionUs = AudioSink.CURRENT_POSITION_NOT_SET
        if (lease == null && format != null && !pcmConfigured) openDsdOrPcm()
        val usb = lease
        AudioSignalPath.update { it.copy(submittedDsd = null, dsdPhysicalEvidence = null, nativeTransportHealthy = if (usb == null) it.nativeTransportHealthy else false) }
        pcmSink.flush()
        next?.also { next = null; apply(it); return }
        usb?.let { it.pause(); it.flush() }
        resetBuffers()
        decimator?.reset()
        packer?.reset()
        history?.clear()
        if (usb != null && playing && !startOrHold(usb)) fallback(null, checkNotNull(packer), 0)
        if (usb == null && format != null && bitPerfect() && dsdMode() != DsdOutputMode.CONVERT_TO_PCM) {
            switchTransport = true
        }
    }

    override fun reset() {
        stopRouteObservation()
        closeUsb()
        resetBuffers()
        format = null
        decimator?.close()
        decimator = null
        next = null
        pcmConfigured = false
        permissionRoute = null
        blockedUntilPause = false
        pcmSink.reset()
        publish(null)
    }

    override fun release() {
        stopRouteObservation()
        closeUsb()
        resetBuffers()
        format = null
        permissionRoute = null
        decimator?.close()
        decimator = null
        pcmSink.release()
        publish(null)
    }

    override fun handleDiscontinuity() {
        if (lease == null) pcmSink.handleDiscontinuity()
    }

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        if (attributes != audioAttributes && format != null) routeChanged = true
        attributes = audioAttributes
        pcmSink.setAudioAttributes(audioAttributes)
    }

    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {
        if (preferred?.id != audioDeviceInfo?.id) {
            val usb = lease
            if (usb != null) fallback(inputOwner, checkNotNull(packer), pending?.position() ?: 0)
            failed.clear()
            switchTransport = format != null
        }
        preferred = audioDeviceInfo
        pcmSink.setPreferredDevice(audioDeviceInfo)
    }

    override fun setVolume(volume: Float) {
        this.volume = volume
        pcmSink.setVolume(volume)
        if (volume != 1f && lease != null) {
            lease?.pause()
            fallback(inputOwner, checkNotNull(packer), pending?.position() ?: 0)
        }
    }

    override fun getPlaybackParameters(): PlaybackParameters =
        if (lease == null) pcmSink.playbackParameters else PlaybackParameters.DEFAULT

    override fun getSkipSilenceEnabled(): Boolean = lease == null && pcmSink.skipSilenceEnabled

    private fun startOrHold(usb: UsbPcmTransport): Boolean =
        runCatching { syncHardwareVolume(usb) && (!playing || usb.play()) }.getOrDefault(false)

    private fun syncHardwareVolume(usb: UsbPcmTransport): Boolean {
        val (level, max) = streamVolume() ?: return false
        UsbVolumeIntent.report(usb, usb.hardwareVolumeFraction())
        val deliberate = UsbVolumeIntent.consume(usb)
        if (deliberate == null && systemVolume == level && systemVolumeMax == max) return true
        systemVolume = level
        systemVolumeMax = max
        submittedIdentity = null
        AudioSignalPath.update { it.copy(submittedDsd = null, dsdPhysicalEvidence = null) }
        if (usb.fixedVolume && (level != max || !allowFixed() || !UsbPcmTransport.systemAtUnity(app))) return false
        return usb.setHardwareVolume(deliberate?.fraction ?: level.toFloat() / max,
            userInitiated = deliberate?.increase == true, explicit = deliberate?.remember == true)
    }

    private fun streamVolume(): Pair<Int, Int>? {
        val state = AudioSignalPath.state.value
        val (level, max) = if (state.systemVolumeMax > 0) state.systemVolume to state.systemVolumeMax else {
            val manager = app.getSystemService(AudioManager::class.java) ?: return null
            runCatching { manager.getStreamVolume(AudioManager.STREAM_MUSIC) to
                manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: return null
        }
        return (level to max).takeIf { max > 0 && level in 0..max }
    }

    private fun closeUsb() {
        val usb = lease ?: return
        lease = null
        packer = null
        history = null
        UsbVolumeIntent.detach(usb)
        runCatching { usb.close() }
        NativeOutputOwnership.release(this)
        systemVolume = -1
        systemVolumeMax = -1
    }

    private fun resetBuffers() {
        pending = null
        replay = null
        replayTimeUs = C.TIME_UNSET
        inputOwner = null
        pendingIdentity = null
        submittedIdentity = null
        carry = null
        nextCarry = null
        pcmRecoveryFrame = null
        carryTimeUs = C.TIME_UNSET
        carryFrame = null
        nextCarryFrame = null
        pendingWireFrame = null
        pcmStartUs = C.TIME_UNSET
        sourceTimeUs = C.TIME_UNSET
        pcmOutputFrames = 0L
        pcmFramesToDiscard = 0
        packetSource = null
        packet = null
        lastPacketEndUs = C.TIME_UNSET
        firstWrittenUs = C.TIME_UNSET
        firstWireFrame = null
        paddedWireFrame = null
        writtenFrames = 0
        lastProgressMs = 0
        lastPositionUs = C.TIME_UNSET
        lastDrainPositionUs = AudioSink.CURRENT_POSITION_NOT_SET
        drainStartMs = 0
        finished = false
        eosPcm = false
        sawContinuityLoss = false
    }

    private fun publish(path: DsdPlaybackPath?) {
        val input = format
        val usb = lease
        val healthy = usb?.healthy() == true
        val intact = usb != null && healthy && playing && usb.integrity() && usb.playedFrames() > 0
        val nativeBuffer = usb?.bufferSnapshot()?.takeIf { it >= 0 }
        val physical = if (intact && !sawContinuityLoss && input != null)
            input.codecs?.let { usb.physicalDsdEvidence(it, input.sampleRate) } else null
        AudioSignalPath.update { state ->
            val identity = state.pcmIdentity
            val proof = if (path != null && usb != null && input != null && identity != null &&
                identity == submittedIdentity && identity.period == period && intact) {
                SubmittedDsd(identity, input.sampleRate, input.channelCount, usb.sampleRate, path)
            } else null
            if (path != null && usb != null && input != null) state.copy(
                dsdPath = path, dsdRateHz = input.sampleRate, submittedDsd = proof,
                dsdTransportFormat = usb.dsdWire?.evidenceName, dsdPhysicalEvidence = physical.takeIf { proof != null },
                nativeKind = NativePcmKind.USB, nativeTransportHealthy = proof != null,
                bufferSizeFrames = nativeBuffer?.toInt() ?: 0, bufferCapacityFrames = nativeBuffer?.ushr(32)?.toInt() ?: 0,
                nativeContinuityLost = state.nativeContinuityLost || sawContinuityLoss, nativeValidBits = 0,
                dacLimited = false, pcmVerificationFailed = false, physicalEvidence = null,
                decoderName = if (input.codecs == "DST") "DST decoder • original DSD" else "DSD bitstream", decoderChannels = input.channelCount, decoderEncoding = C.ENCODING_INVALID,
                inputRateHz = input.sampleRate, outputRateHz = usb.sampleRate, outputEncoding = usb.encoding,
                outputChannels = usb.channelCount, outputDevice = usb.deviceName, outputType = "USB DAC",
                outputRouteVerified = healthy, mode = "Direct", directApproved = false, submittedPcm = null,
                bitPerfectBypassActive = true, dspActive = false, clarityEnabled = false, eqActive = false,
                spatialActive = false, skipSilenceActive = false, appResampling = false, playbackSpeed = 1f, pitch = 1f
            ) else if (path == null && usb == null && state.dsdPath in setOf(DsdPlaybackPath.DOP, DsdPlaybackPath.NATIVE)) {
                state.copy(dsdPath = null, dsdRateHz = 0, submittedDsd = null, dsdTransportFormat = null,
                    dsdPhysicalEvidence = null, nativeKind = null, nativeTransportHealthy = false,
                    outputRouteVerified = false, outputEncoding = C.ENCODING_INVALID, outputRateHz = 0, outputChannels = 0,
                    bufferSizeFrames = 0, bufferCapacityFrames = 0, directApproved = false)
            } else state.copy(dsdPath = path, dsdRateHz = input?.sampleRate?.takeIf { path != null } ?: 0, submittedDsd = null,
                dsdTransportFormat = null, dsdPhysicalEvidence = null,
                decoderName = if (path != DsdPlaybackPath.CONVERTED) state.decoderName
                    else if (input?.codecs == "DST") "DST decoder • DSD decimator" else "DSD decimator",
                nativeContinuityLost = state.nativeContinuityLost || sawContinuityLoss)
        }
    }

    private fun output(size: Int): ByteBuffer {
        require(size in 0..(4 * 1024 * 1024))
        if (buffer.capacity() < size) buffer = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.clear()
        buffer.limit(size)
        return buffer
    }

    private fun copyFrame(source: ByteBuffer, size: Int): ByteBuffer =
        ByteBuffer.allocate(size).apply {
            val copy = source.duplicate()
            copy.limit(copy.position() + size)
            put(copy)
            flip()
        }

}
