package com.example.echo

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import com.example.performance.AppDispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln1p
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal const val ECHO_RATE = 16_000
internal const val ECHO_BANDS = 32
internal const val ECHO_WAVE_POINTS = 43
private const val WINDOW = ECHO_FRAME
private const val MAX_CAPTURE = 16

internal data class EchoVisual(val level: Float, val bands: FloatArray, val pitch: Float, val wave: FloatArray) {
    companion object {
        val Quiet = EchoVisual(0f, FloatArray(ECHO_BANDS), 0f, FloatArray(ECHO_WAVE_POINTS))
    }
}

internal data class EchoAudio(
    val pcm: ShortArray,
    val features: EchoFeatures,
    val noisy: Boolean,
    val speechCandidate: Boolean
)

/** The mutex also covers teardown when a new activity replaces an old capture. */
internal object EchoRecorder {
    private val microphone = Mutex()

    @SuppressLint("MissingPermission") // The foreground entry point checks RECORD_AUDIO before acquiring the microphone.
    suspend fun record(
        stop: () -> Boolean,
        onCheckpoint: (EchoFeatures) -> Unit = {},
        onVisual: (EchoVisual) -> Unit
    ): EchoAudio? = microphone.withLock {
        withContext(AppDispatchers.Io) {
            val minBytes = AudioRecord.getMinBufferSize(ECHO_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBytes <= 0) throw IOException("Microphone format unavailable")
            val format = AudioFormat.Builder().setSampleRate(ECHO_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
            val record = listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
                .firstNotNullOfOrNull { source ->
                    val candidate = try {
                        AudioRecord.Builder().setAudioSource(source).setAudioFormat(format)
                            .setBufferSizeInBytes(maxOf(minBytes * 2, WINDOW * 8)).build()
                    } catch (_: IllegalArgumentException) {
                        null
                    } catch (_: UnsupportedOperationException) {
                        null
                    }
                    candidate?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
                        ?: null.also { candidate?.release() }
                } ?: throw IOException("Microphone unavailable")
            val samples = ShortArray(ECHO_RATE * MAX_CAPTURE)
            val frame = ShortArray(WINDOW)
            val analyzer = EchoSignal()
            val builder = EchoFeatureBuilder()
            val peaks = IntArray(ECHO_PEAK_BANDS)
            var count = 0
            var usable = 0
            var pitched = 0
            var overloaded = 0
            var noisy = 0
            var nextCheckpoint = ECHO_RATE * 4
            try {
                try {
                    record.startRecording()
                    if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IOException("Recording did not start")
                    val endTime = SystemClock.elapsedRealtime() + MAX_CAPTURE * 1_000L
                    var buffered = 0
                    var emptyReads = 0
                    while (count < samples.size && !stop() && SystemClock.elapsedRealtime() < endTime) {
                        currentCoroutineContext().ensureActive()
                        val read = record.read(frame, buffered, minOf(frame.size - buffered, samples.size - count),
                            AudioRecord.READ_NON_BLOCKING)
                        if (read < 0) throw IOException("Recording interrupted")
                        if (read == 0) {
                            if (++emptyReads >= 200) throw IOException("Microphone stopped delivering data")
                            delay(8)
                            continue
                        }
                        emptyReads = 0
                        frame.copyInto(samples, count, buffered, buffered + read)
                        count += read
                        buffered += read
                        if (buffered != frame.size) continue
                        buffered = 0
                        val result = analyzer.analyze(frame, peaks)
                        builder.append(peaks, result.visual.pitch)
                        onVisual(result.visual)
                        if (result.clipped) overloaded++
                        if (result.noisy) noisy++
                        if (result.usable) {
                            usable += WINDOW
                            if (result.visual.pitch > 0) pitched += WINDOW
                        }
                        val seconds = count / ECHO_RATE
                        if (count >= nextCheckpoint) {
                            if (usable >= ECHO_RATE * 2) onCheckpoint(builder.snapshot())
                            nextCheckpoint += ECHO_RATE * 4
                        }
                        if (seconds >= 8 && usable < ECHO_RATE / 3) break
                    }
                } finally {
                    try {
                        if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
                    } finally {
                        record.release()
                    }
                }
                currentCoroutineContext().ensureActive()
                if (usable < ECHO_RATE * 2 || count < ECHO_RATE * 3) return@withContext null
                val singleTone = analyzer.singleToneFrames
                val overloadedOrNoisy = overloaded + noisy > count / WINDOW / 3
                val speechCandidate = !overloadedOrNoisy &&
                    (singleTone < usable / WINDOW * .62 || pitched < usable * .85)
                EchoAudio(samples.copyOf(count), builder.snapshot(), overloadedOrNoisy, speechCandidate)
            } finally {
                samples.fill(0)
                frame.fill(0)
            }
        }
    }
}

internal data class EchoFrame(val visual: EchoVisual, val usable: Boolean, val clipped: Boolean, val noisy: Boolean)

/** One working set per capture. Windowing, FFT and pitch analysis run off the UI thread. */
internal class EchoSignal {
    private val real = DoubleArray(WINDOW)
    private val imaginary = DoubleArray(WINDOW)
    private val signal = DoubleArray(WINDOW)
    private val yin = DoubleArray(201)
    private val hann = DoubleArray(WINDOW) { .5 - .5 * cos(2 * PI * it / (WINDOW - 1)) }
    private val fftCos = DoubleArray(WINDOW / 2) { cos(-2 * PI * it / WINDOW) }
    private val fftSin = DoubleArray(WINDOW / 2) { sin(-2 * PI * it / WINDOW) }
    private val bandEdges = IntArray(ECHO_BANDS + 1).also { edges ->
        edges[0] = 2
        for (i in 1..ECHO_BANDS) {
            val edge = (2 * 250.0.pow(i.toDouble() / ECHO_BANDS)).roundToInt()
            edges[i] = edge.coerceIn(edges[i - 1] + 1, WINDOW / 2 - (ECHO_BANDS - i))
        }
    }
    var singleToneFrames = 0
        private set

    fun analyze(pcm: ShortArray, peaks: IntArray? = null, render: Boolean = true): EchoFrame {
        require(pcm.size == WINDOW)
        var power = 0.0
        var previous = pcm[0] / 32768.0
        var dc = 0.0
        var clipped = 0
        for (i in pcm.indices) {
            val value = pcm[i] / 32768.0
            dc = value - previous + .988 * dc
            previous = value
            signal[i] = dc
            power += dc * dc
            if (abs(pcm[i].toInt()) >= 32_500) clipped++
        }
        val rms = sqrt(power / WINDOW)
        if (rms < .006) {
            peaks?.fill(0)
            return EchoFrame(EchoVisual.Quiet, false, false, false)
        }

        for (i in pcm.indices) {
            val index = Integer.reverse(i) ushr 22
            real[index] = signal[i] * hann[i]
            imaginary[index] = 0.0
        }
        fft()
        peaks?.let(::landmarks)
        val pitch = detectPitch()
        if (!render) return EchoFrame(EchoVisual.Quiet.copy(pitch = pitch), true, false, false)
        val bands = FloatArray(ECHO_BANDS)
        var peak = 0.0
        var total = 0.0
        var upper = 0.0
        for (i in bands.indices) {
            var energy = 0.0
            val start = bandEdges[i]
            val end = bandEdges[i + 1]
            for (bin in start until end) {
                val binEnergy = real[bin] * real[bin] + imaginary[bin] * imaginary[bin]
                energy += binEnergy
                peak = maxOf(peak, binEnergy)
                total += binEnergy
            }
            if (start >= WINDOW / 4) upper += energy
            bands[i] = (ln1p(12 * sqrt(energy / (end - start)) / (WINDOW / 4)) / 1.65).toFloat().coerceIn(0f, 1f)
        }
        if (pitch > 0f && peak > total * .43) singleToneFrames++
        val wave = FloatArray(ECHO_WAVE_POINTS) { point ->
            (signal[point * (WINDOW / ECHO_WAVE_POINTS)] / maxOf(.07, rms * 2.5)).toFloat().coerceIn(-1f, 1f)
        }
        return EchoFrame(EchoVisual((sqrt(rms * 2.5) - .08).toFloat().coerceIn(0f, 1f), bands, pitch, wave),
            true, clipped > WINDOW / 40, upper > total * .48 && pitch == 0f)
    }

    private fun landmarks(peaks: IntArray) {
        var maximum = 0.0
        for (bin in 5..350) maximum = maxOf(maximum, powerAt(bin))
        for (band in peaks.indices) {
            var frequency = 0
            var threshold = maximum * .014
            for (bin in PEAK_EDGES[band] until PEAK_EDGES[band + 1]) {
                val power = powerAt(bin)
                if (power > threshold && power >= powerAt(bin - 1) && power >= powerAt(bin + 1)) {
                    frequency = bin
                    threshold = power
                }
            }
            peaks[band] = if (frequency == 0) 0 else frequency / 2 + 1
        }
    }

    private fun powerAt(bin: Int) = real[bin] * real[bin] + imaginary[bin] * imaginary[bin]

    private fun fft() {
        var stride = 2
        while (stride <= WINDOW) {
            val half = stride / 2
            val factor = WINDOW / stride
            for (start in 0 until WINDOW step stride) for (i in 0 until half) {
                val a = start + i
                val b = a + half
                val cos = fftCos[i * factor]
                val sin = fftSin[i * factor]
                val x = real[b] * cos - imaginary[b] * sin
                val y = real[b] * sin + imaginary[b] * cos
                real[b] = real[a] - x
                imaginary[b] = imaginary[a] - y
                real[a] += x
                imaginary[a] += y
            }
            stride *= 2
        }
    }

    private fun detectPitch(): Float {
        var cumulative = 0.0
        for (lag in 1..200) {
            var difference = 0.0
            for (i in 0 until 480 step 2) {
                val delta = signal[i] - signal[i + lag]
                difference += delta * delta
            }
            cumulative += difference
            yin[lag] = if (cumulative > 0) difference * lag / cumulative else 1.0
        }
        for (lag in 7 until 200) if (yin[lag] < .17 && yin[lag] <= yin[lag - 1] && yin[lag] <= yin[lag + 1]) {
            val curvature = yin[lag - 1] - 2 * yin[lag] + yin[lag + 1]
            val correction = if (curvature > 0) (yin[lag - 1] - yin[lag + 1]) / (2 * curvature) else 0.0
            return (ECHO_RATE / (lag + correction)).toFloat()
        }
        return 0f
    }
}

private val PEAK_EDGES = intArrayOf(5, 25, 67, 143, 351)
