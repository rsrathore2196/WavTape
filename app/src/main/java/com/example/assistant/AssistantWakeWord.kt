package com.example.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import androidx.core.content.ContextCompat
import com.example.performance.AppDispatchers
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal object AssistantWakeWord {
    private const val SAMPLE_RATE = 16_000
    private const val FRAME_SAMPLES = SAMPLE_RATE / 10
    internal const val ASSET_DIRECTORY = "assistant_wake"
    internal const val KEYWORD = "HEY_WAVTAPE"
    internal const val KEYWORD_THRESHOLD = .35f

    fun hasPermission(context: Context) = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

    suspend fun awaitPhrase(context: Context): Boolean = withContext(AppDispatchers.Io) {
        if (!hasPermission(context)) return@withContext false
        try {
            val spotter = createSpotter(context)
            try {
                if (capture(spotter)) return@withContext true
                // Android can invalidate a recorder during a route change. Give the new route one attempt.
                delay(700L)
                hasPermission(context) && capture(spotter)
            } finally {
                spotter.release()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    private fun createSpotter(context: Context) = KeywordSpotter(context.assets, KeywordSpotterConfig(
        featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
        modelConfig = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(
                encoder = "$ASSET_DIRECTORY/encoder.int8.onnx",
                decoder = "$ASSET_DIRECTORY/decoder.int8.onnx",
                joiner = "$ASSET_DIRECTORY/joiner.int8.onnx"
            ),
            tokens = "$ASSET_DIRECTORY/tokens.txt",
            numThreads = 1,
            modelType = "zipformer2"
        ),
        keywordsFile = "$ASSET_DIRECTORY/keywords.txt",
        maxActivePaths = 8,
        keywordsScore = 2.5f,
        keywordsThreshold = KEYWORD_THRESHOLD,
        numTrailingBlanks = 2
    ))

    @SuppressLint("MissingPermission")
    private suspend fun capture(spotter: KeywordSpotter): Boolean {
        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0) return false
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, FRAME_SAMPLES * 4))
        try {
            if (recorder.state != AudioRecord.STATE_INITIALIZED) return false
            val session = recorder.audioSessionId
            val echo = enableEffect { AcousticEchoCanceler.create(session) }
            val noise = enableEffect { NoiseSuppressor.create(session) }
            try {
                currentCoroutineContext().ensureActive()
                recorder.startRecording()
                if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) return false
                val stream = spotter.createStream()
                try {
                    val pcm = ShortArray(FRAME_SAMPLES)
                    val samples = FloatArray(FRAME_SAMPLES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = recorder.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
                        if (count <= 0) return false
                        currentCoroutineContext().ensureActive()
                        for (index in 0 until count) samples[index] = pcm[index] / 32768f
                        stream.acceptWaveform(if (count == pcm.size) samples else samples.copyOf(count), SAMPLE_RATE)
                        while (spotter.isReady(stream)) {
                            currentCoroutineContext().ensureActive()
                            spotter.decode(stream)
                            if (spotter.getResult(stream).keyword == KEYWORD) return true
                        }
                    }
                } finally {
                    stream.release()
                }
            } finally {
                runCatching { recorder.stop() }
                runCatching { noise?.release() }
                runCatching { echo?.release() }
            }
        } finally {
            recorder.release()
        }
    }

    private fun enableEffect(create: () -> AudioEffect?): AudioEffect? {
        val effect = runCatching(create).getOrNull() ?: return null
        if (runCatching { effect.setEnabled(true) }.getOrNull() == AudioEffect.SUCCESS) return effect
        runCatching { effect.release() }
        return null
    }
}
