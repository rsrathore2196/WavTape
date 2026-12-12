package com.example.playback

import android.content.Context
import android.media.MediaCrypto
import android.media.MediaFormat
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import com.example.playback.dsd.DsdAudioSink

/** Exact software fallback shares the same Media3 stream, timestamps, and output sink. */
@UnstableApi
internal class WavTapeLosslessRenderer(
    context: Context,
    platform: MediaCodecAdapter.Factory,
    selector: MediaCodecSelector,
    enableDecoderFallback: Boolean,
    eventHandler: Handler,
    eventListener: AudioRendererEventListener,
    private val audioSink: AudioSink,
    private val reportSignalPath: Boolean,
    private val bitPerfect: () -> Boolean,
    private val observeMix: ((Any?, Format, java.nio.ByteBuffer, Long, Int) -> Unit)? = null
) : MediaCodecAudioRenderer(context, LosslessSoftwareCodec.factory(platform),
    selector, enableDecoderFallback, eventHandler, eventListener, audioSink) {
    private val dsdSink = audioSink as? DsdAudioSink
    private val pcmSink = (dsdSink?.pcmSink ?: audioSink) as? BitPerfectAudioSink
    private val analysisPeriods = LinkedHashMap<Pair<Long, Long>, Any>()

    private var recoveryCandidate: Format? = null
    private var recoveryDecoders = emptyList<String>()
    private val decoderAttempts = LosslessDecoderAttempts()
    private var activePrecisionRequest: Int? = null
    private var precisionPeriod: Any? = null
    private var pendingPrecisionDecoder: String? = null
    private var configuringDecoder: String? = null
    private var encodedAudio: Format? = null
    private var activeCodec: String? = null
    private var decodedPcm = C.ENCODING_INVALID

    override fun supportsFormat(selector: MediaCodecSelector, format: Format): Int {
        val platform = super.supportsFormat(selector, format)
        if (RendererCapabilities.getFormatSupport(platform) == C.FORMAT_HANDLED ||
            LosslessSoftwareCodec.decoderInfo(format) == null) return platform
        val stream = checkNotNull(LosslessSoftwareCodec.stream(format))
        val pcm = Util.getPcmFormat(stream.encoding, stream.channels, stream.rate)
        return if (audioSink.supportsFormat(pcm)) RendererCapabilities.create(C.FORMAT_HANDLED)
        else platform
    }

    override fun getDecoderInfos(selector: MediaCodecSelector, format: Format, requiresSecureDecoder: Boolean):
        List<MediaCodecInfo> {
        val decoders = super.getDecoderInfos(selector, format, requiresSecureDecoder)
        val fallback = if (requiresSecureDecoder) null else LosslessSoftwareCodec.decoderInfo(format)
        val available = if (fallback == null) decoders else decoders + fallback
        if (!reportSignalPath || requiresSecureDecoder || !FlacPrecisionRecovery.eligible(format)) {
            recoveryCandidate = null
            recoveryDecoders = emptyList()
            return available
        }
        val supported = decoders.filter { it.isFormatSupported(format) }
            .filter { FlacPrecisionRecovery.preferredPcmEncoding(format, it.name) != null }
        recoveryDecoders = supported.map { it.name }.distinct().take(if (fallback == null) 3 else 2) +
            listOfNotNull(fallback?.name)
        recoveryCandidate = format.takeIf { recoveryDecoders.isNotEmpty() }
        val preferred = available.firstOrNull { it.name == pendingPrecisionDecoder }
            ?: supported.firstOrNull { it.name == FlacPrecisionRecovery.DECODER_NAME }
            ?: supported.firstOrNull()
        return if (preferred != null && bitPerfect()) listOf(preferred) + available.filterNot { it === preferred }
            else available
    }

    override fun onCodecInitialized(name: String,
        configuration: MediaCodecAdapter.Configuration,
        initializedTimestampMs: Long, initializationDurationMs: Long) {
        activeCodec = name
        val mediaFormat = configuration.mediaFormat
        activePrecisionRequest = MediaFormat.KEY_PCM_ENCODING.let { key ->
            if (mediaFormat.containsKey(key)) mediaFormat.getInteger(key) else null
        }
        decodedPcm = C.ENCODING_INVALID
        pendingPrecisionDecoder = null
        super.onCodecInitialized(name, configuration, initializedTimestampMs, initializationDurationMs)
    }

    override fun shouldReinitCodec(): Boolean {
        if (!reportSignalPath || !bitPerfect()) return false
        val source = encodedAudio ?: return false
        val active = activeCodec ?: return false
        if (active == LosslessSoftwareCodec.NAME) return false
        if (recoveryCandidate != source || !FlacPrecisionRecovery.measuredPrecisionReduced(source, decodedPcm)) return false
        val replacement = decoderAttempts.next(precisionPeriod, source, active, activePrecisionRequest,
            recoveryDecoders) { FlacPrecisionRecovery.preferredPcmEncoding(source, it) } ?: return false
        pendingPrecisionDecoder = replacement
        AudioSignalPath.update { it.copy(submittedPcm = null, physicalEvidence = null) }
        return true
    }

    override fun onStreamChanged(formats: Array<Format>, startPositionUs: Long, offsetUs: Long,
        mediaPeriodId: MediaSource.MediaPeriodId) {
        if (reportSignalPath) {
            analysisPeriods[offsetUs to startPositionUs] = mediaPeriodId.periodUid
            if (analysisPeriods.size > 12) analysisPeriods.remove(analysisPeriods.keys.first())
        }
        super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId)
    }

    override fun onOutputStreamOffsetUsChanged(offsetUs: Long) {
        super.onOutputStreamOffsetUsChanged(offsetUs)
        if (reportSignalPath) {
            val period = analysisPeriods[offsetUs to getOutputStreamStartPositionUs()]
            precisionPeriod = period
            pcmSink?.setAdaptivePeriod(period)
            dsdSink?.setOutputPeriod(period)
        }
    }

    override fun processOutputBuffer(positionUs: Long, elapsedRealtimeUs: Long, codec: MediaCodecAdapter?,
        buffer: java.nio.ByteBuffer?, bufferIndex: Int, bufferFlags: Int, sampleCount: Int,
        bufferPresentationTimeUs: Long, isDecodeOnlyBuffer: Boolean, isLastBuffer: Boolean, format: Format): Boolean {
        if (observeMix != null && buffer != null && !isDecodeOnlyBuffer && !bitPerfect() &&
            decodedPcm == C.ENCODING_PCM_16BIT && buffer.hasRemaining()) {
            observeMix.invoke(precisionPeriod, format, buffer,
                bufferPresentationTimeUs - getOutputStreamOffsetUs(), decodedPcm)
        }
        return super.processOutputBuffer(positionUs, elapsedRealtimeUs, codec, buffer, bufferIndex,
            bufferFlags, sampleCount, bufferPresentationTimeUs, isDecodeOnlyBuffer, isLastBuffer, format)
    }

    override fun onDisabled() {
        analysisPeriods.clear()
        recoveryCandidate = null
        recoveryDecoders = emptyList()
        decoderAttempts.reset()
        activePrecisionRequest = null
        precisionPeriod = null
        pendingPrecisionDecoder = null
        configuringDecoder = null
        encodedAudio = null
        activeCodec = null
        decodedPcm = C.ENCODING_INVALID
        pcmSink?.setAdaptivePeriod(null)
        dsdSink?.setOutputPeriod(null)
        super.onDisabled()
    }
    override fun getMediaCodecConfiguration(
        codecInfo: MediaCodecInfo, format: Format,
        crypto: MediaCrypto?, codecOperatingRate: Float
    ): MediaCodecAdapter.Configuration {
        configuringDecoder = codecInfo.name
        return try { super.getMediaCodecConfiguration(codecInfo, format, crypto, codecOperatingRate) }
        finally { configuringDecoder = null }
    }
    override fun getMediaFormat(format: Format, codecMimeType: String, codecMaxInputSize: Int,
        codecOperatingRate: Float): MediaFormat =
        super.getMediaFormat(format, codecMimeType, codecMaxInputSize, codecOperatingRate).apply {
            pcmSink?.sourceFormat(format)
            if (reportSignalPath && bitPerfect()) {
                FlacPrecisionRecovery.preferredPcmEncoding(format, configuringDecoder)?.let {
                    setInteger(MediaFormat.KEY_PCM_ENCODING, it)
                }
            }
        }
    override fun onOutputFormatChanged(format: Format, mediaFormat: MediaFormat?) {
        if (reportSignalPath) {
            encodedAudio = format
            decodedPcm = if (mediaFormat == null) format.pcmEncoding else {
                val key = MediaFormat.KEY_PCM_ENCODING
                if (mediaFormat.containsKey(key)) mediaFormat.getInteger(key) else C.ENCODING_PCM_16BIT
            }
        }
        pcmSink?.sourceFormat(format)
        super.onOutputFormatChanged(format, mediaFormat)
    }
}
