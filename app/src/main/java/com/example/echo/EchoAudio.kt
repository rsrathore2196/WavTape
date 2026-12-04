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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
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
private const val WINDOW = 1024
private const val MIN_CAPTURE = 10
private const val MAX_CAPTURE = 20

internal data class EchoVisual(val level: Float, val bands: FloatArray, val pitch: Float, val wave: FloatArray) {
    companion object {
        val Quiet = EchoVisual(0f, FloatArray(ECHO_BANDS), 0f, FloatArray(ECHO_WAVE_POINTS))
    }
}

internal data class EchoAudio(
    val wav: ByteArray,
    val fingerprint: String,
    val likelyMelody: Boolean,
    val noisy: Boolean,
    val melodyChanges: Int,
    val pulseBpm: Int?
)

/** The mutex also covers teardown when a new activity replaces an old capture. */
internal object EchoRecorder {
    private val microphone = Mutex()

    @SuppressLint("MissingPermission") // The foreground entry point checks RECORD_AUDIO before acquiring the microphone.
    suspend fun record(stop: () -> Boolean, onVisual: (EchoVisual) -> Unit): EchoAudio? = microphone.withLock {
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
            val rhythm = EchoRhythm()
            var count = 0
            var usable = 0
            var pitched = 0
            var overloaded = 0
            var noisy = 0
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
                    val result = analyzer.analyze(frame)
                    onVisual(result.visual)
                    rhythm.observe(result.visual)
                    if (result.clipped) overloaded++
                    if (result.noisy) noisy++
                    if (result.usable) {
                        usable += WINDOW
                        if (result.visual.pitch > 0) pitched += WINDOW
                    }
                    val seconds = count / ECHO_RATE
                    // Slow/quiet performances get the rest of the window automatically.
                    if (seconds >= MIN_CAPTURE && usable >= ECHO_RATE * 7) break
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
            val wav = echoWave(samples, count)
            val digest = MessageDigest.getInstance("SHA-256").digest(wav).joinToString("") { "%02x".format(it) }
            EchoAudio(wav, digest, pitched > usable * .68 && analyzer.singleToneFrames > 6,
                overloaded + noisy > count / WINDOW / 3, rhythm.melodyChanges, rhythm.pulseBpm())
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

    fun analyze(pcm: ShortArray): EchoFrame {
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
        if (rms < .006) return EchoFrame(EchoVisual.Quiet, false, false, false)

        for (i in pcm.indices) {
            val index = Integer.reverse(i) ushr 22
            real[index] = signal[i] * hann[i]
            imaginary[index] = 0.0
        }
        fft()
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
        val pitch = detectPitch()
        if (pitch > 0f && peak > total * .43) singleToneFrames++
        val wave = FloatArray(ECHO_WAVE_POINTS) { point ->
            (signal[point * (WINDOW / ECHO_WAVE_POINTS)] / maxOf(.07, rms * 2.5)).toFloat().coerceIn(-1f, 1f)
        }
        return EchoFrame(EchoVisual((sqrt(rms * 2.5) - .08).toFloat().coerceIn(0f, 1f), bands, pitch, wave),
            true, clipped > WINDOW / 40, upper > total * .48 && pitch == 0f)
    }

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

/** Coarse onsets and sustained pitch changes are hints, never a recognition result. */
internal class EchoRhythm {
    private val onsets = IntArray(60)
    private var events = 0
    private var frame = 0
    private var envelope = 0f
    private var note = 0f
    private var changeFrames = 0
    var melodyChanges = 0
        private set

    fun observe(visual: EchoVisual) {
        frame++
        val level = visual.level
        if (events < onsets.size && level > .16f && level > envelope + .14f &&
            (events == 0 || frame - onsets[events - 1] >= 4)) {
            onsets[events++] = frame
            envelope = level
        } else envelope = envelope * .82f + level * .18f
        val pitch = visual.pitch
        if (pitch == 0f) {
            changeFrames = 0
            return
        }
        if (note == 0f) note = pitch
        if (abs(pitch / note - 1f) > .07f) {
            if (++changeFrames == 3) {
                melodyChanges++
                note = pitch
                changeFrames = 0
            }
        } else changeFrames = 0
    }

    fun pulseBpm(): Int? {
        if (events < 6) return null
        val gaps = IntArray(events - 1) { onsets[it + 1] - onsets[it] }.sorted()
        val median = gaps[gaps.size / 2]
        if (gaps.count { abs(it - median) <= 1 } * 4 < gaps.size * 3) return null
        return (60.0 * ECHO_RATE / WINDOW / median).roundToInt().takeIf { it in 50..220 }
    }
}

internal fun echoWave(samples: ShortArray, count: Int): ByteArray {
    val bytes = count * 2
    val output = ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN)
    output.putInt(0x46464952).putInt(36 + bytes).putInt(0x45564157)
        .putInt(0x20746d66).putInt(16).putShort(1).putShort(1)
        .putInt(ECHO_RATE).putInt(ECHO_RATE * 2).putShort(2).putShort(16)
        .putInt(0x61746164).putInt(bytes)
    var previous = samples[0].toDouble()
    var filtered = 0.0
    var peak = 1.0
    for (i in 0 until count) {
        val value = samples[i].toDouble()
        filtered = value - previous + .988 * filtered
        previous = value
        peak = maxOf(peak, abs(filtered))
    }
    val gain = (28_000 / peak).coerceAtMost(2.5)
    previous = samples[0].toDouble()
    filtered = 0.0
    for (i in 0 until count) {
        val value = samples[i].toDouble()
        filtered = value - previous + .988 * filtered
        previous = value
        output.putShort((filtered * gain).roundToInt().toShort())
    }
    return output.array()
}
