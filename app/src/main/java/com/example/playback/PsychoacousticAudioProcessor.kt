package com.example.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * 15-band ISO 2/3-octave float biquad equalizer + 8-stage Studio Master Clarity
 * acoustic contouring engine for every PCM path (8/16/24/32-bit int & Float32).
 *
 * Lives BEFORE DefaultAudioSink so Media3's float path never skips DSP.
 * Disabled/bypassed audio is copied byte-for-byte; live slider & preset changes
 * apply smoothly at control rate without a sink flush.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PsychoacousticAudioProcessor : BaseAudioProcessor() {
    companion object {
        internal val settings = AtomicReference(AudioEffectsState().forPlayback())
        @Volatile internal var spatialEnabled = false
        internal fun fullSpatialEnabled(state: AudioEffectsState = settings.get()) = spatialEnabled && !state.smartSpatialOverride
        internal fun bandSupported(frequencyHz: Int, sampleRate: Int) =
            frequencyHz > 0 && frequencyHz < sampleRate.coerceAtLeast(8000) * .45

        internal fun hasCrystalClarity(state: AudioEffectsState, channels: Int) =
            state.crystalClarityEnabled && channels in 1..2

        internal fun hasEqualizerEffects(state: AudioEffectsState, sampleRate: Int, channels: Int, spatial: Boolean) =
            state.isEnabled && (
                state.bands.any { it.levelMb.toInt() != 0 && bandSupported(it.centerFreqHz, sampleRate) } ||
                    state.bassBoostStrength > 0 || state.loudnessGainMb > 0 ||
                    state.virtualizerStrength > 0 && !spatial && channels == 2
            )

        // Optimal Q = sqrt(2) eliminates resonant ripple between 2/3-octave ISO bands.
        private const val EQ_Q = 1.4142135623730951
        private const val EQ_COEFF_INTERVAL_FRAMES = 128
        private const val EQ_HEADROOM_INTERVAL_FRAMES = 1024

        // -0.5 dBFS ceiling protects against true-peak clipping while preserving dynamic punch.
        private const val OUTPUT_CEILING = 0.944060876f
        // -1.5 dBFS soft-knee threshold: perfectly linear below this.
        private const val SOFT_KNEE_THRESHOLD = 0.841395141f
        private const val LIMITER_ENGAGE_THRESHOLD = 1.25f
        private const val EQ_PRE_LIMITER_BOOST_DB = 1.0f

        // 8-stage Crystal Clear / Studio Master Clarity design constants
        private const val CLARITY_BASS_GAIN_DB = 3.2
        private const val CLARITY_LOW_MID_GAIN_DB = -3.0
        private const val CLARITY_BOXINESS_GAIN_DB = -1.4
        private const val CLARITY_PRESENCE_GAIN_DB = 3.8
        private const val CLARITY_AIR_GAIN_DB = 4.8
        private const val CLARITY_AIR_EXCITER_AMOUNT = 0.18f
        private const val CLARITY_STEREO_WIDTH = 1.22f
        private const val CLARITY_MAKEUP_GAIN = 1.04f
    }

    private var lastState: AudioEffectsState? = null
    private var lastSpatialEnabled = false
    private var equalizing = false
    private var adaptiveWet = 1f
    private var mixTarget = 1f
    private var adaptiveMixing = false

    // 15-band (or dynamic band count) EQ biquads + smooth control-rate targets
    private var eqFilters = emptyArray<Biquad>()
    private var eqFreqsHz = DoubleArray(0)
    private var currentEqGainsDb = FloatArray(0)
    private var targetEqGainsDb = FloatArray(0)
    private var activeBandMask = 0
    private var eqUpdateCountdown = 0
    private var eqHeadroomCountdown = 0
    private var eqMaxBoostDb = 0f

    // Independent Bass Boost stage (when user raises Bass Boost slider)
    private var bassBoostFilter = Biquad(2)
    private var currentBassBoostDb = 0f
    private var targetBassBoostDb = 0f

    // 8-stage Crystal Clear / Studio Master Clarity chain
    private var subBassHighPass = Biquad(2)
    private var bassFoundation = Biquad(2)
    private var lowMidSeparation = Biquad(2)
    private var boxinessControl = Biquad(2)
    private var presenceDetail = Biquad(2)
    private var airDetail = Biquad(2)
    private var monoBassSideFilter = Biquad(1)
    private var airExciterFilter = Biquad(2)
    private var currentClarityWet = 0f
    private var targetClarityWet = 0f
    private var clarityChainActive = false
    private var releasingOnlyClarity = false
    private var startupFadeFrames = 0
    private var startupFadePosition = 0

    // Preamp headroom, stereo width, DC blocker, envelope limiter
    private var currentPreampDb = 0f
    private var currentPreampGain = 1f
    private var targetLoudnessDb = 0f
    private var currentWidth = 1f
    private var targetWidth = 1f
    private var limiterGain = 1f
    private var dcBlockerR = 0.999
    private var clarityDcBlockerR = 0.999
    private var dcXPrev = DoubleArray(2)
    private var dcYPrev = DoubleArray(2)

    // Sample-rate derived smoothing constants
    private var rampPerFrame = 1f / 2400f
    private var eqGainSmoothing = 0.15f
    private var limiterRelease = 0.001f

    private val spatial = StereoSpatializer()

    // The sink may skip queueInput during bypass. Synchronize & clear history here
    // so re-enabling cannot resurrect stale samples.
    internal val isProcessing: Boolean get() = synchronize(settings.get())
    internal fun isProcessingFor(state: AudioEffectsState) = synchronize(state)

    // Snapshot the coefficients used for the last PCM block, including automatic headroom.
    // Fixed display precision avoids emitting changes for every step of a coefficient ramp.
    internal val appliedGainTenthsDb: Int get() = if (equalizing) (currentPreampDb * 10).roundToInt() else 0
    internal val appliedStereoWidthPercent: Int get() = if (equalizing) (currentWidth * 100).roundToInt() else 100
    internal val hasAppliedClarity: Boolean get() = currentClarityWet > 0f
    internal val isReleasingClarity: Boolean get() = releasingOnlyClarity

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding !in intArrayOf(
                C.ENCODING_PCM_8BIT, C.ENCODING_PCM_16BIT,
                C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT,
                C.ENCODING_PCM_16BIT_BIG_ENDIAN, C.ENCODING_PCM_24BIT_BIG_ENDIAN, C.ENCODING_PCM_32BIT_BIG_ENDIAN
            )
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun onFlush() {
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val rate = inputAudioFormat.sampleRate.coerceAtLeast(8000).toDouble()

        allocateEqBands(EQ_BAND_FREQS_HZ.size, channels)
        bassBoostFilter = Biquad(channels)
        currentBassBoostDb = 0f
        targetBassBoostDb = 0f

        subBassHighPass = Biquad(channels).apply { setHighPass(rate, 24.0, 0.7071067811865476) }
        bassFoundation = Biquad(channels).apply { setPeaking(rate, 72.0, 0.80, CLARITY_BASS_GAIN_DB) }
        lowMidSeparation = Biquad(channels).apply { setPeaking(rate, 280.0, 0.90, CLARITY_LOW_MID_GAIN_DB) }
        boxinessControl = Biquad(channels).apply { setPeaking(rate, 750.0, 0.85, CLARITY_BOXINESS_GAIN_DB) }
        presenceDetail = Biquad(channels).apply { setPeaking(rate, 3400.0, 0.85, CLARITY_PRESENCE_GAIN_DB) }
        airDetail = Biquad(channels).apply { setHighShelf(rate, min(10500.0, rate * 0.45), 0.85, CLARITY_AIR_GAIN_DB) }
        monoBassSideFilter = Biquad(1).apply { setHighPass(rate, 130.0, 0.7071067811865476) }
        airExciterFilter = Biquad(channels).apply { setHighPass(rate, 6000.0, 0.7071067811865476) }

        rampPerFrame = (1.0 / (rate * 0.050)).toFloat().coerceAtLeast(1e-5f)
        eqGainSmoothing = (1.0 - exp(-EQ_COEFF_INTERVAL_FRAMES.toDouble() / (rate * 0.010))).toFloat()
        limiterRelease = (1.0 - exp(-1.0 / (rate * 0.150))).toFloat()
        dcBlockerR = exp(-2.0 * PI * 10.0 / rate)
        clarityDcBlockerR = dcBlockerR.toFloat().toDouble()
        startupFadeFrames = (rate * 0.002).roundToInt()
        startupFadePosition = 0
        dcXPrev = DoubleArray(channels)
        dcYPrev = DoubleArray(channels)

        resetDspState()
        lastState = null
        lastSpatialEnabled = false
        equalizing = false
        adaptiveWet = 1f
        mixTarget = 1f
        adaptiveMixing = false
        spatial.configure(inputAudioFormat.sampleRate, channels)
    }

    private fun allocateEqBands(count: Int, channels: Int) {
        val safeCount = count.coerceAtLeast(1)
        eqFilters = Array(safeCount) { Biquad(channels) }
        eqFreqsHz = DoubleArray(safeCount) { i ->
            EQ_BAND_FREQS_HZ.getOrElse(i) { 1000 }.toDouble()
        }
        currentEqGainsDb = FloatArray(safeCount)
        targetEqGainsDb = FloatArray(safeCount)
        activeBandMask = 0
        eqMaxBoostDb = 0f
    }

    private fun resetDspState() {
        eqFilters.forEach { it.clear(); it.setIdentity() }
        currentEqGainsDb.fill(0f)
        targetEqGainsDb.fill(0f)
        activeBandMask = 0
        eqUpdateCountdown = 0
        eqHeadroomCountdown = 0
        eqMaxBoostDb = 0f

        bassBoostFilter.clear()
        bassBoostFilter.setIdentity()
        currentBassBoostDb = 0f
        targetBassBoostDb = 0f

        subBassHighPass.clear()
        bassFoundation.clear()
        lowMidSeparation.clear()
        boxinessControl.clear()
        presenceDetail.clear()
        airDetail.clear()
        monoBassSideFilter.clear()
        airExciterFilter.clear()
        currentClarityWet = 0f
        targetClarityWet = 0f
        clarityChainActive = false

        currentPreampDb = 0f
        currentPreampGain = 1f
        targetLoudnessDb = 0f
        currentWidth = 1f
        targetWidth = 1f
        limiterGain = 1f
        dcXPrev.fill(0.0)
        dcYPrev.fill(0.0)
    }

    private fun synchronize(requested: AudioEffectsState): Boolean {
        fun hasEffects(state: AudioEffectsState, spatialRequested: Boolean) =
            hasCrystalClarity(state, inputAudioFormat.channelCount) ||
                hasEqualizerEffects(state, inputAudioFormat.sampleRate, inputAudioFormat.channelCount, spatialRequested)
        val previous = lastState
        val requestedSpatial = fullSpatialEnabled(requested)
        val requestedActive = hasEffects(requested, requestedSpatial)
        val oldOwner = previous?.adaptiveRender?.input
        val newOwner = requested.adaptiveRender?.input
        val stale = oldOwner != null && oldOwner != AdaptiveAudioInput.current.value
        // Never carry filter history or a blend from a previous recording/seek into this one.
        if (stale) {
            resetDspState()
            startupFadePosition = 0
            equalizing = false
            adaptiveWet = if (newOwner == null) 1f else 0f
        } else if (!equalizing && newOwner != null && previous?.adaptiveRender == null) {
            adaptiveWet = 0f
        }
        val fadingOut = !stale && oldOwner != null && newOwner == null && !requestedActive &&
            !requestedSpatial && adaptiveWet > 0f
        val state = if (fadingOut) requireNotNull(previous).let {
            if (it.crystalClarityEnabled == requested.crystalClarityEnabled) it
            else it.copy(crystalClarityEnabled = requested.crystalClarityEnabled)
        } else requested
        val spatialRequested = fullSpatialEnabled(state)
        spatial.setEnabled(spatialRequested)
        mixTarget = if (fadingOut) 0f else 1f
        adaptiveMixing = fadingOut || newOwner != null || (!stale && adaptiveWet < 1f && requestedActive)
        val hasRequestedEffects = if (state === requested) requestedActive else hasEffects(state, spatialRequested)
        // Crystal can release its own mix and limiter even with the equalizer off.
        releasingOnlyClarity = !hasRequestedEffects && clarityChainActive
        val active = hasRequestedEffects || releasingOnlyClarity
        if (!active) {
            if (equalizing) {
                resetDspState()
            }
        } else if (!equalizing || lastState != state || lastSpatialEnabled != spatialRequested) {
            prepareTargets(state, spatialRequested, snapImmediately = !equalizing, freshStream = previous == null || stale)
        }
        equalizing = active
        lastState = state
        lastSpatialEnabled = spatialRequested
        return active || spatial.active
    }

    private fun prepareTargets(
        state: AudioEffectsState,
        spatialRequested: Boolean,
        snapImmediately: Boolean,
        freshStream: Boolean
    ) {
        val channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        val rate = inputAudioFormat.sampleRate.coerceAtLeast(8000).toDouble()

        val bandCount = state.bands.size.coerceAtLeast(1)
        if (eqFilters.size != bandCount) {
            allocateEqBands(bandCount, channels)
        }

        for (i in 0 until bandCount) {
            val band = state.bands.getOrNull(i)
            val freq = band?.centerFreqHz?.toDouble() ?: EQ_BAND_FREQS_HZ.getOrElse(i) { 1000 }.toDouble()
            val freqChanged = abs(eqFreqsHz[i] - freq) > 0.5
            eqFreqsHz[i] = freq
            val rawDb = if (state.isEnabled && bandSupported(freq.toInt(), inputAudioFormat.sampleRate)) {
                (band?.levelMb ?: 0) / 100f
            } else 0f
            targetEqGainsDb[i] = rawDb.coerceIn(-15f, 15f)
            if (snapImmediately || freqChanged) {
                currentEqGainsDb[i] = targetEqGainsDb[i]
                if (abs(currentEqGainsDb[i]) >= 0.0005f) {
                    eqFilters[i].setPeaking(rate, freq, EQ_Q, currentEqGainsDb[i].toDouble())
                } else {
                    eqFilters[i].setIdentity()
                    eqFilters[i].clear()
                }
            }
        }

        targetBassBoostDb = if (state.isEnabled) (state.bassBoostStrength.coerceIn(0, 1000) / 1000f) * EQ_BASS_BOOST_MAX_DB else 0f
        if (snapImmediately) {
            currentBassBoostDb = targetBassBoostDb
            if (currentBassBoostDb >= 0.005f) {
                bassBoostFilter.setPeaking(rate, 60.0, 0.85, currentBassBoostDb.toDouble())
            } else {
                bassBoostFilter.setIdentity()
                bassBoostFilter.clear()
            }
        }

        targetClarityWet = if (hasCrystalClarity(state, channels)) 1f else 0f
        if (targetClarityWet > 0f) clarityChainActive = true
        if (freshStream) {
            currentClarityWet = targetClarityWet
        }

        targetLoudnessDb = if (state.isEnabled) state.loudnessGainMb.coerceIn(0, 800) / 100f else 0f

        targetWidth = 1f + if (state.isEnabled && !spatialRequested && channels == 2) {
            (state.virtualizerStrength.coerceIn(0, 1000) / 1000f) * EQ_VIRTUALIZER_MAX_WIDTH_INCREASE
        } else 0f
        if (snapImmediately) currentWidth = targetWidth

        eqUpdateCountdown = 0
        eqHeadroomCountdown = 0
        if (snapImmediately) {
            recomputeActiveMaskAndHeadroom(rate, snapPreamp = true)
        }
    }

    private fun updateControlRate(rate: Double) {
        var coeffChanged = false
        var nextMask = 0
        for (i in eqFilters.indices) {
            val target = targetEqGainsDb[i]
            val prev = currentEqGainsDb[i]
            var cur = prev + (target - prev) * eqGainSmoothing
            if (abs(target - cur) < 0.0005f) cur = target
            currentEqGainsDb[i] = cur
            if (abs(cur - prev) > 1e-6f) {
                coeffChanged = true
                if (abs(cur) >= 0.0005f) {
                    eqFilters[i].setPeaking(rate, eqFreqsHz[i], EQ_Q, cur.toDouble())
                } else {
                    eqFilters[i].setIdentity()
                }
            }
            if (abs(cur) >= 0.0005f || abs(target) >= 0.0005f) {
                nextMask = nextMask or (1 shl i)
            }
        }

        // Clear state on bands that just became inactive
        val deactivated = activeBandMask and nextMask.inv()
        if (deactivated != 0) {
            for (i in eqFilters.indices) {
                if ((deactivated and (1 shl i)) != 0) {
                    eqFilters[i].clear()
                }
            }
        }
        activeBandMask = nextMask

        // Smooth Bass Boost coefficient
        val prevBass = currentBassBoostDb
        var curBass = prevBass + (targetBassBoostDb - prevBass) * eqGainSmoothing
        if (abs(targetBassBoostDb - curBass) < 0.001f) curBass = targetBassBoostDb
        currentBassBoostDb = curBass
        if (abs(curBass - prevBass) > 1e-5f) {
            coeffChanged = true
            if (curBass >= 0.005f) {
                bassBoostFilter.setPeaking(rate, 60.0, 0.85, curBass.toDouble())
            } else {
                bassBoostFilter.setIdentity()
                bassBoostFilter.clear()
            }
        }

        if (activeBandMask == 0 && currentBassBoostDb < 0.005f) {
            eqMaxBoostDb = 0f
            eqHeadroomCountdown = 0
        } else if (coeffChanged && eqHeadroomCountdown <= 0) {
            eqMaxBoostDb = measurePeakBoostDb(rate)
            eqHeadroomCountdown = EQ_HEADROOM_INTERVAL_FRAMES
        } else {
            eqHeadroomCountdown -= EQ_COEFF_INTERVAL_FRAMES
        }

        val eqHeadroomDb = if (activeBandMask != 0 || currentBassBoostDb >= 0.005f) {
            -max(0f, eqMaxBoostDb - EQ_PRE_LIMITER_BOOST_DB)
        } else 0f
        val targetPreampDb = eqHeadroomDb + targetLoudnessDb
        val delta = targetPreampDb - currentPreampDb
        currentPreampDb = if (abs(delta) < 0.01f) targetPreampDb else currentPreampDb + delta * eqGainSmoothing
        currentPreampGain = 10.0.pow(currentPreampDb / 20.0).toFloat()

        eqUpdateCountdown = EQ_COEFF_INTERVAL_FRAMES - 1
    }

    private fun recomputeActiveMaskAndHeadroom(rate: Double, snapPreamp: Boolean) {
        var mask = 0
        for (i in eqFilters.indices) {
            if (abs(currentEqGainsDb[i]) >= 0.0005f || abs(targetEqGainsDb[i]) >= 0.0005f) {
                mask = mask or (1 shl i)
            }
        }
        activeBandMask = mask
        eqMaxBoostDb = if (mask != 0 || currentBassBoostDb >= 0.005f) measurePeakBoostDb(rate) else 0f
        if (snapPreamp) {
            val eqHeadroomDb = if (mask != 0 || currentBassBoostDb >= 0.005f) {
                -max(0f, eqMaxBoostDb - EQ_PRE_LIMITER_BOOST_DB)
            } else 0f
            currentPreampDb = eqHeadroomDb + targetLoudnessDb
            currentPreampGain = 10.0.pow(currentPreampDb / 20.0).toFloat()
        }
    }

    /** Evaluates combined EQ + bass boost magnitude at all band centers and geometric midpoints. */
    private fun measurePeakBoostDb(rate: Double): Float {
        val n = eqFreqsHz.size
        if (n == 0) return 0f
        var maxBoostDb = 0f
        val pointCount = n * 2 - 1
        for (p in 0 until pointCount) {
            val freq = if (p % 2 == 0) eqFreqsHz[p / 2]
            else sqrt(eqFreqsHz[p / 2] * eqFreqsHz[p / 2 + 1])
            if (freq <= 0.0 || freq >= rate * 0.49) continue
            var mag = 1.0
            for (i in eqFilters.indices) {
                if ((activeBandMask and (1 shl i)) != 0) {
                    mag *= eqFilters[i].magnitude(rate, freq)
                }
            }
            if (currentBassBoostDb >= 0.005f) {
                mag *= bassBoostFilter.magnitude(rate, freq)
            }
            val db = (20.0 * log10(mag.coerceAtLeast(1e-12))).toFloat()
            if (db > maxBoostDb) maxBoostDb = db
        }
        return maxBoostDb
    }

    override fun queueInput(inputBuffer: ByteBuffer) = queueInputFor(inputBuffer, settings.get())

    internal fun processForSink(inputBuffer: ByteBuffer, state: AudioEffectsState): ByteBuffer {
        if (!synchronize(state)) return inputBuffer
        processInput(inputBuffer, processing = true)
        return output
    }

    internal fun queueInputFor(inputBuffer: ByteBuffer, state: AudioEffectsState) =
        processInput(inputBuffer, synchronize(state))

    private fun processInput(inputBuffer: ByteBuffer, processing: Boolean) {
        val frameBytes = inputAudioFormat.bytesPerFrame
        val frames = inputBuffer.remaining() / frameBytes
        if (frames == 0) return
        val bytes = frames * frameBytes
        val order = when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT_BIG_ENDIAN, C.ENCODING_PCM_24BIT_BIG_ENDIAN,
            C.ENCODING_PCM_32BIT_BIG_ENDIAN -> ByteOrder.BIG_ENDIAN
            else -> ByteOrder.LITTLE_ENDIAN
        }
        val output = replaceOutputBuffer(bytes).order(order)
        if (!processing) {
            val limit = inputBuffer.limit()
            inputBuffer.limit(inputBuffer.position() + bytes)
            output.put(inputBuffer)
            inputBuffer.limit(limit)
            output.flip()
            return
        }

        inputBuffer.order(order)
        val channels = inputAudioFormat.channelCount
        val rate = inputAudioFormat.sampleRate.coerceAtLeast(8000).toDouble()
        // An Adaptive Sound ramp may mix its EQ with the dry signal, but must keep Crystal's wet path audible.
        val mixEqualizerBeforeClarity = adaptiveMixing && clarityChainActive
        val mixFullOutput = adaptiveMixing && !mixEqualizerBeforeClarity

        for (frame in 0 until frames) {
            if (releasingOnlyClarity && currentClarityWet == 0f && limiterGain == 1f) {
                resetDspState()
                equalizing = false
                releasingOnlyClarity = false
                if (!spatial.active && !adaptiveMixing) {
                    val limit = inputBuffer.limit()
                    inputBuffer.limit(inputBuffer.position() + (frames - frame) * frameBytes)
                    output.put(inputBuffer)
                    inputBuffer.limit(limit)
                    break
                }
            }
            if (adaptiveMixing && adaptiveWet != mixTarget) {
                val step = rampPerFrame * .4f
                adaptiveWet = if (adaptiveWet < mixTarget) minOf(mixTarget, adaptiveWet + step)
                    else maxOf(mixTarget, adaptiveWet - step)
            }
            if (equalizing) {
                if (currentClarityWet < targetClarityWet) {
                    currentClarityWet = min(targetClarityWet, currentClarityWet + rampPerFrame)
                } else if (currentClarityWet > targetClarityWet) {
                    currentClarityWet = max(targetClarityWet, currentClarityWet - rampPerFrame)
                }
                if (currentWidth != targetWidth) {
                    val step = (targetWidth - currentWidth) * rampPerFrame * 2f
                    currentWidth = if (abs(targetWidth - currentWidth) < 1e-4f) targetWidth else currentWidth + step
                }
                if (eqUpdateCountdown-- <= 0) {
                    updateControlRate(rate)
                }
            }

            var startupGain = 1f
            if (equalizing && startupFadePosition < startupFadeFrames) {
                startupFadePosition++
                if (clarityChainActive) {
                    startupGain = (0.5 * (1.0 - cos(PI * startupFadePosition / startupFadeFrames))).toFloat()
                }
            }
            val dcFeedback = if (clarityChainActive) clarityDcBlockerR else dcBlockerR
            if (channels == 2) {
                val inputLeft = read(inputBuffer)
                val inputRight = read(inputBuffer)
                spatial.process(inputLeft, inputRight)
                var left = spatial.left
                var right = spatial.right
                if (equalizing) {
                    // 1. One-pole 10 Hz DC blocker
                    val dcL = left.toDouble() - dcXPrev[0] + dcFeedback * dcYPrev[0]
                    dcXPrev[0] = left.toDouble()
                    dcYPrev[0] = dcL
                    val dcR = right.toDouble() - dcXPrev[1] + dcFeedback * dcYPrev[1]
                    dcXPrev[1] = right.toDouble()
                    dcYPrev[1] = dcR

                    // 2. Preamp headroom + 15-band ISO peaking EQ + optional Bass Boost
                    left = dcL.toFloat() * currentPreampGain
                    right = dcR.toFloat() * currentPreampGain
                    val mask = activeBandMask
                    if (mask != 0) {
                        for (i in eqFilters.indices) {
                            if ((mask and (1 shl i)) == 0) continue
                            val filter = eqFilters[i]
                            left = filter.tick(left, 0)
                            right = filter.tick(right, 1)
                        }
                    }
                    if (currentBassBoostDb >= 0.005f) {
                        left = bassBoostFilter.tick(left, 0)
                        right = bassBoostFilter.tick(right, 1)
                    }
                    if (mixEqualizerBeforeClarity && adaptiveWet < 1f) {
                        left = dcL.toFloat() + (left - dcL.toFloat()) * adaptiveWet
                        right = dcR.toFloat() + (right - dcR.toFloat()) * adaptiveWet
                    }

                    // 3. 8-Stage Crystal Clear / Studio Master Clarity Chain
                    if (clarityChainActive && currentClarityWet > 0f) {
                        val dryL = left
                        val dryR = right
                        var wetL = subBassHighPass.tick(dryL, 0)
                        var wetR = subBassHighPass.tick(dryR, 1)
                        wetL = bassFoundation.tick(wetL, 0)
                        wetR = bassFoundation.tick(wetR, 1)
                        wetL = lowMidSeparation.tick(wetL, 0)
                        wetR = lowMidSeparation.tick(wetR, 1)
                        wetL = boxinessControl.tick(wetL, 0)
                        wetR = boxinessControl.tick(wetR, 1)
                        wetL = presenceDetail.tick(wetL, 0)
                        wetR = presenceDetail.tick(wetR, 1)
                        wetL = airDetail.tick(wetL, 0)
                        wetR = airDetail.tick(wetR, 1)

                        // Harmonic Air Exciter (> 6 kHz)
                        val exL = airExciterFilter.tick(dryL, 0)
                        val exR = airExciterFilter.tick(dryR, 1)
                        wetL += (exL - exL * exL * exL * 0.25f) * CLARITY_AIR_EXCITER_AMOUNT
                        wetR += (exR - exR * exR * exR * 0.25f) * CLARITY_AIR_EXCITER_AMOUNT

                        // Mono-Bass anti-blur (< 130 Hz locked center) + wide upper stereo field
                        val mid = (wetL + wetR) * 0.5f
                        val side = monoBassSideFilter.tick((wetL - wetR) * 0.5f, 0) * CLARITY_STEREO_WIDTH
                        wetL = (mid + side) * CLARITY_MAKEUP_GAIN
                        wetR = (mid - side) * CLARITY_MAKEUP_GAIN

                        left = dryL + (wetL - dryL) * currentClarityWet
                        right = dryR + (wetR - dryR) * currentClarityWet
                    }

                    // 4. Optional 3D Virtualizer M/S width
                    if (currentWidth > 1.0001f) {
                        val width = if (mixEqualizerBeforeClarity) 1f + (currentWidth - 1f) * adaptiveWet else currentWidth
                        val mid = (left + right) * 0.5f
                        val side = (left - right) * 0.5f * width
                        left = mid + side
                        right = mid - side
                    }

                    // 5. Linked envelope limiter + analog soft-knee saturator
                    val peak = max(abs(left), abs(right))
                    val requiredGain = if (peak > LIMITER_ENGAGE_THRESHOLD) LIMITER_ENGAGE_THRESHOLD / peak else 1f
                    limiterGain = nextLimiterGain(requiredGain, snapNearUnity = true)
                    val finalGain = limiterGain * startupGain
                    left = softSaturate(left * finalGain)
                    right = softSaturate(right * finalGain)
                } else {
                    left = softSaturate(left)
                    right = softSaturate(right)
                }
                write(output, if (mixFullOutput) inputLeft + (left - inputLeft) * adaptiveWet else left)
                write(output, if (mixFullOutput) inputRight + (right - inputRight) * adaptiveWet else right)
            } else {
                var peak = 0f
                for (ch in 0 until channels) {
                    val input = read(inputBuffer)
                    var sample = input
                    if (equalizing) {
                        val dc = sample.toDouble() - dcXPrev[ch] + dcFeedback * dcYPrev[ch]
                        dcXPrev[ch] = sample.toDouble()
                        dcYPrev[ch] = dc
                        sample = dc.toFloat() * currentPreampGain
                        val mask = activeBandMask
                        if (mask != 0) {
                            for (i in eqFilters.indices) {
                                if ((mask and (1 shl i)) == 0) continue
                                sample = eqFilters[i].tick(sample, ch)
                            }
                        }
                        if (currentBassBoostDb >= 0.005f) {
                            sample = bassBoostFilter.tick(sample, ch)
                        }
                        if (mixEqualizerBeforeClarity && adaptiveWet < 1f) {
                            sample = dc.toFloat() + (sample - dc.toFloat()) * adaptiveWet
                        }
                        if (clarityChainActive && currentClarityWet > 0f) {
                            val dry = sample
                            var wet = subBassHighPass.tick(dry, ch)
                            wet = bassFoundation.tick(wet, ch)
                            wet = lowMidSeparation.tick(wet, ch)
                            wet = boxinessControl.tick(wet, ch)
                            wet = presenceDetail.tick(wet, ch)
                            wet = airDetail.tick(wet, ch)
                            val ex = airExciterFilter.tick(dry, ch)
                            wet += (ex - ex * ex * ex * 0.25f) * CLARITY_AIR_EXCITER_AMOUNT
                            wet *= CLARITY_MAKEUP_GAIN
                            sample = dry + (wet - dry) * currentClarityWet
                        }
                        val a = abs(sample)
                        if (a > peak) peak = a
                        val req = if (peak > LIMITER_ENGAGE_THRESHOLD) LIMITER_ENGAGE_THRESHOLD / peak else 1f
                        limiterGain = nextLimiterGain(req, snapNearUnity = clarityChainActive)
                        sample = softSaturate(sample * (limiterGain * startupGain))
                    } else {
                        sample = softSaturate(sample)
                    }
                    write(output, if (mixFullOutput) input + (sample - input) * adaptiveWet else sample)
                }
            }
        }

        if (equalizing) {
            for (filter in eqFilters) filter.settle()
            bassBoostFilter.settle()
            if (clarityChainActive) {
                subBassHighPass.settle()
                bassFoundation.settle()
                lowMidSeparation.settle()
                boxinessControl.settle()
                presenceDetail.settle()
                airDetail.settle()
                monoBassSideFilter.settle()
                airExciterFilter.settle()
                if (targetClarityWet == 0f && currentClarityWet == 0f && (!releasingOnlyClarity || limiterGain == 1f)) {
                    subBassHighPass.clear()
                    bassFoundation.clear()
                    lowMidSeparation.clear()
                    boxinessControl.clear()
                    presenceDetail.clear()
                    airDetail.clear()
                    monoBassSideFilter.clear()
                    airExciterFilter.clear()
                    clarityChainActive = false
                }
            }
        }

        output.flip()
    }

    private fun nextLimiterGain(required: Float, snapNearUnity: Boolean): Float {
        if (required < limiterGain) return required
        val released = limiterGain + (1f - limiterGain) * limiterRelease
        // At normal PCM rates, Float rounding can stall before the near-unity threshold.
        // Finish the clarity bypass only when the signal no longer needs limiting.
        return if ((snapNearUnity && 1f - released < 1e-5f) ||
            (releasingOnlyClarity && required == 1f && released == limiterGain)) 1f else released
    }

    /** Analog soft-knee saturation: transparent below -1.5 dBFS, smooth tanh ceiling at -0.5 dBFS. */
    private fun softSaturate(x: Float): Float {
        if (!x.isFinite()) return 0f
        val absX = abs(x)
        if (absX <= SOFT_KNEE_THRESHOLD) return x
        val range = OUTPUT_CEILING - SOFT_KNEE_THRESHOLD
        val saturated = (SOFT_KNEE_THRESHOLD + range * tanh(((absX - SOFT_KNEE_THRESHOLD) / range).toDouble()).toFloat())
            .coerceAtMost(OUTPUT_CEILING)
        return if (x >= 0f) saturated else -saturated
    }

    private fun read(buffer: ByteBuffer): Float = when (inputAudioFormat.encoding) {
        C.ENCODING_PCM_FLOAT -> buffer.float.let { if (it.isFinite()) it else 0f }
        C.ENCODING_PCM_8BIT -> ((buffer.get().toInt() and 255) - 128) / 128f
        C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN -> buffer.short / 32768f
        C.ENCODING_PCM_24BIT_BIG_ENDIAN -> {
            val a = buffer.get().toInt()
            val b = buffer.get().toInt() and 255
            val c = buffer.get().toInt() and 255
            ((a shl 16) or (b shl 8) or c) / 8388608f
        }
        C.ENCODING_PCM_24BIT -> {
            val a = buffer.get().toInt() and 255
            val b = buffer.get().toInt() and 255
            val c = buffer.get().toInt()
            (a or (b shl 8) or (c shl 16)) / 8388608f
        }
        else -> (buffer.int / 2147483648.0).toFloat()
    }

    private fun write(buffer: ByteBuffer, sample: Float) {
        val safe = if (sample.isFinite()) sample.coerceIn(-1f, 1f) else 0f
        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_FLOAT -> buffer.putFloat(safe)
            C.ENCODING_PCM_8BIT -> buffer.put((safe * 127f + 128f).roundToInt().coerceIn(0, 255).toByte())
            C.ENCODING_PCM_16BIT, C.ENCODING_PCM_16BIT_BIG_ENDIAN ->
                buffer.putShort((safe * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
            C.ENCODING_PCM_24BIT_BIG_ENDIAN -> {
                val value = (safe * 8388607f).roundToInt().coerceIn(-8388608, 8388607)
                buffer.put((value shr 16).toByte())
                buffer.put((value shr 8).toByte())
                buffer.put(value.toByte())
            }
            C.ENCODING_PCM_24BIT -> {
                val value = (safe * 8388607f).roundToInt().coerceIn(-8388608, 8388607)
                buffer.put(value.toByte())
                buffer.put((value shr 8).toByte())
                buffer.put((value shr 16).toByte())
            }
            else -> buffer.putInt(
                (safe.toDouble() * 2147483647.0).toLong().coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
            )
        }
    }

    /** Double-precision Direct Form II Transposed Biquad with denormal settling. */
    private class Biquad(channels: Int) {
        private var b0 = 1.0
        private var b1 = 0.0
        private var b2 = 0.0
        private var a1 = 0.0
        private var a2 = 0.0
        private val z1 = DoubleArray(channels)
        private val z2 = DoubleArray(channels)

        fun setIdentity() {
            b0 = 1.0; b1 = 0.0; b2 = 0.0; a1 = 0.0; a2 = 0.0
        }

        fun clear() {
            z1.fill(0.0)
            z2.fill(0.0)
        }

        fun setHighPass(sampleRate: Double, frequency: Double, q: Double) {
            val safeFreq = frequency.coerceIn(1.0, sampleRate * 0.45)
            val omega = 2.0 * PI * safeFreq / sampleRate
            val cosine = cos(omega)
            val alpha = sin(omega) / (2.0 * q.coerceAtLeast(0.01))
            val a0 = 1.0 + alpha
            b0 = ((1.0 + cosine) * 0.5) / a0
            b1 = -(1.0 + cosine) / a0
            b2 = b0
            a1 = (-2.0 * cosine) / a0
            a2 = (1.0 - alpha) / a0
        }

        fun setPeaking(sampleRate: Double, frequency: Double, q: Double, gainDb: Double) {
            if (abs(gainDb) < 0.0005 || frequency >= sampleRate * 0.49) {
                setIdentity()
                return
            }
            val safeFreq = frequency.coerceIn(1.0, sampleRate * 0.45)
            val omega = 2.0 * PI * safeFreq / sampleRate
            val cosine = cos(omega)
            val alpha = sin(omega) / (2.0 * q.coerceAtLeast(0.01))
            val amplitude = 10.0.pow(gainDb / 40.0)
            val a0 = 1.0 + alpha / amplitude
            b0 = (1.0 + alpha * amplitude) / a0
            b1 = (-2.0 * cosine) / a0
            b2 = (1.0 - alpha * amplitude) / a0
            a1 = b1
            a2 = (1.0 - alpha / amplitude) / a0
        }

        fun setHighShelf(sampleRate: Double, frequency: Double, slope: Double, gainDb: Double) {
            if (abs(gainDb) < 0.0005 || frequency >= sampleRate * 0.49) {
                setIdentity()
                return
            }
            val safeFreq = frequency.coerceIn(1.0, sampleRate * 0.45)
            val omega = 2.0 * PI * safeFreq / sampleRate
            val cosine = cos(omega)
            val sine = sin(omega)
            val amplitude = 10.0.pow(gainDb / 40.0)
            val safeSlope = slope.coerceIn(0.1, 1.0)
            val alpha = (sine * 0.5) * sqrt((amplitude + 1.0 / amplitude) * (1.0 / safeSlope - 1.0) + 2.0)
            val beta = 2.0 * sqrt(amplitude) * alpha
            val a0 = (amplitude + 1.0) - (amplitude - 1.0) * cosine + beta
            b0 = amplitude * ((amplitude + 1.0) + (amplitude - 1.0) * cosine + beta) / a0
            b1 = -2.0 * amplitude * ((amplitude - 1.0) + (amplitude + 1.0) * cosine) / a0
            b2 = amplitude * ((amplitude + 1.0) + (amplitude - 1.0) * cosine - beta) / a0
            a1 = 2.0 * ((amplitude - 1.0) - (amplitude + 1.0) * cosine) / a0
            a2 = ((amplitude + 1.0) - (amplitude - 1.0) * cosine - beta) / a0
        }

        fun tick(input: Float, channel: Int): Float {
            val value = input.toDouble()
            val out = b0 * value + z1[channel]
            z1[channel] = b1 * value - a1 * out + z2[channel]
            z2[channel] = b2 * value - a2 * out
            return out.toFloat()
        }

        fun settle() {
            for (ch in z1.indices) {
                if (!z1[ch].isFinite() || !z2[ch].isFinite()) {
                    z1[ch] = 0.0
                    z2[ch] = 0.0
                }
                if (abs(z1[ch]) < 1e-20) z1[ch] = 0.0
                if (abs(z2[ch]) < 1e-20) z2[ch] = 0.0
            }
        }

        fun magnitude(sampleRate: Double, frequency: Double): Double {
            val safeFreq = frequency.coerceIn(1.0, sampleRate * 0.45)
            val omega = 2.0 * PI * safeFreq / sampleRate
            val c = cos(omega)
            val s = sin(omega)
            val c2 = cos(2.0 * omega)
            val s2 = sin(2.0 * omega)
            val numRe = b0 + b1 * c + b2 * c2
            val numIm = -b1 * s - b2 * s2
            val denRe = 1.0 + a1 * c + a2 * c2
            val denIm = -a1 * s - a2 * s2
            val numPow = numRe * numRe + numIm * numIm
            val denPow = (denRe * denRe + denIm * denIm).coerceAtLeast(1e-24)
            return sqrt(numPow / denPow)
        }
    }
}
