// Adapted from Music Fetch AndroidSpeechToText, Copyright (c) 2026 x1f4r, MIT.
// Upstream 3300314aec7706702339fee81baf99294b2fe152.
// Echo supplies its already-captured PCM and owns the recognizer and pipe through one coroutine.
package com.example.echo

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class EchoDeviceSpeech(context: Context) {
    private val app = context.applicationContext

    suspend fun transcribe(samples: ShortArray): List<String> {
        if (Build.VERSION.SDK_INT < 33) return emptyList()
        return withContext(Dispatchers.Main.immediate) { recognize(samples) }
    }

    @RequiresApi(33)
    private suspend fun recognize(samples: ShortArray): List<String> = coroutineScope {
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(app)) return@coroutineScope emptyList()
        val result = CompletableDeferred<List<String>>()
        val listener = EchoSpeechListener(result)
        val pipe = try { ParcelFileDescriptor.createPipe() } catch (_: java.io.IOException) {
            return@coroutineScope emptyList()
        }
        var recognizer: SpeechRecognizer? = null
        try {
            val device = SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
            recognizer = device
            device.setRecognitionListener(listener)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 2)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, ECHO_RATE)
                .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            if (Build.VERSION.SDK_INT >= 34) {
                intent.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                intent.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
            }
            device.startListening(intent)
            val writer = launch(AppDispatchers.Io) {
                try { writePcm(samples, pipe[1]) } finally { runCatching { pipe[1].close() } }
            }
            try { withTimeoutOrNull(5_500L) { result.await() }.orEmpty() }
            finally { writer.cancel() }
        } catch (_: IllegalStateException) {
            emptyList()
        } catch (_: SecurityException) {
            emptyList()
        } finally {
            runCatching { recognizer?.cancel() }
            runCatching { recognizer?.destroy() }
            pipe.forEach { runCatching { it.close() } }
        }
    }

    private suspend fun writePcm(samples: ShortArray, endpoint: ParcelFileDescriptor) {
        val buffer = ByteArray(4096)
        try {
            val fd = endpoint.fileDescriptor
            Os.fcntlInt(fd, OsConstants.F_SETFL, OsConstants.O_NONBLOCK)
            var sample = 0
            while (sample < samples.size) {
                currentCoroutineContext().ensureActive()
                val count = minOf(buffer.size / 2, samples.size - sample)
                repeat(count) { i ->
                    val value = samples[sample + i].toInt()
                    buffer[i * 2] = value.toByte()
                    buffer[i * 2 + 1] = (value shr 8).toByte()
                }
                var written = 0
                while (written < count * 2) {
                    currentCoroutineContext().ensureActive()
                    try {
                        val size = Os.write(fd, buffer, written, count * 2 - written)
                        if (size <= 0) return
                        written += size
                    } catch (failure: ErrnoException) {
                        if (failure.errno != OsConstants.EAGAIN) return
                        delay(8)
                    }
                }
                sample += count
            }
        } catch (_: ErrnoException) {
            // The service may close its descriptor after completing recognition early.
        } finally {
            buffer.fill(0)
        }
    }
}

private class EchoSpeechListener(private val result: CompletableDeferred<List<String>>) : RecognitionListener {
    private val segments = ArrayList<List<String>>()

    private fun words(bundle: Bundle?) =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty().take(2)

    override fun onResults(results: Bundle?) {
        val text = words(results)
        result.complete((text + joinedSegments()).mapNotNull(::echoLyricPhrase).distinct().take(2))
    }

    override fun onSegmentResults(segmentResults: Bundle) {
        if (segments.size < 8) segments += words(segmentResults)
    }

    override fun onEndOfSegmentedSession() {
        result.complete(joinedSegments().mapNotNull(::echoLyricPhrase).distinct().take(2))
    }

    private fun joinedSegments() = listOf(0, 1).map { alternative ->
        segments.mapNotNull { it.getOrNull(alternative) ?: it.firstOrNull() }.joinToString(" ")
    }

    override fun onError(error: Int) { result.complete(emptyList()) }
    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onPartialResults(partialResults: Bundle?) {}
    override fun onEvent(eventType: Int, params: Bundle?) {}
}
