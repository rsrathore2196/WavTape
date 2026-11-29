package com.example.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import com.example.connections.AssistantVoice
import com.example.performance.AppDispatchers
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.sqrt

internal sealed interface SpeechInput {
    data class Words(val text: String) : SpeechInput
    data object Silence : SpeechInput
    data object PackRequired : SpeechInput
    data object Unavailable : SpeechInput
}

internal class AssistantSpeech(private val context: Context, private val locale: Locale) {
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    private fun focus() = AssistantAudioFocus(context.getSystemService(Context.AUDIO_SERVICE) as AudioManager, attributes)

    suspend fun listen(duck: Boolean, onWords: (String) -> Unit, onLevel: (Float) -> Unit): SpeechInput {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            return SpeechInput.Unavailable
        val focus = if (duck) focus() else null
        return try {
            focus?.acquire()
            val platform = try { listenWithAndroid(onWords, onLevel) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { SpeechInput.PackRequired }
            if (platform != SpeechInput.PackRequired) return platform
            withContext(AppDispatchers.Io) {
                val pack = AssistantSpeechPacks.installed(context, SpeechPack.RECOGNITION)
                    ?: return@withContext SpeechInput.PackRequired
                val samples = capture(onLevel) ?: return@withContext SpeechInput.Silence
                focus?.release()
                onLevel(0f)
                val words = withContext(AppDispatchers.CpuBounded) { transcribe(pack, samples) }
                if (words.isEmpty()) SpeechInput.Silence else SpeechInput.Words(words)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { SpeechInput.Unavailable }
        catch (_: LinkageError) { SpeechInput.Unavailable }
        finally { focus?.release() }
    }

    private suspend fun listenWithAndroid(onWords: (String) -> Unit, onLevel: (Float) -> Unit): SpeechInput =
        withContext(Dispatchers.Main.immediate) {
            if (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context))
                return@withContext SpeechInput.PackRequired
            val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            try {
                withTimeoutOrNull<SpeechInput>(30_000L) {
                    suspendCancellableCoroutine<SpeechInput> { turn ->
                        fun complete(input: SpeechInput) { if (turn.isActive) turn.resume(input) }
                        recognizer.setRecognitionListener(object : RecognitionListener {
                            override fun onReadyForSpeech(params: Bundle?) = Unit
                            override fun onBeginningOfSpeech() = Unit
                            override fun onRmsChanged(rmsdB: Float) {
                                if (turn.isActive) onLevel(((rmsdB + 2f) / 13f).coerceIn(0f, 1f))
                            }
                            override fun onBufferReceived(buffer: ByteArray?) = Unit
                            override fun onEndOfSpeech() = onLevel(0f)
                            override fun onError(error: Int) = complete(when (error) {
                                SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_NO_MATCH -> SpeechInput.Silence
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, SpeechRecognizer.ERROR_AUDIO -> SpeechInput.Unavailable
                                else -> SpeechInput.PackRequired
                            })
                            override fun onResults(results: Bundle?) {
                                val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                    ?.firstOrNull().orEmpty().trim()
                                complete(if (words.isBlank()) SpeechInput.Silence else SpeechInput.Words(words))
                            }
                            override fun onPartialResults(partialResults: Bundle?) {
                                if (turn.isActive) partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                    ?.firstOrNull()?.take(420)?.let(onWords)
                            }
                            override fun onEvent(eventType: Int, params: Bundle?) = Unit
                        })
                        recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
                            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1))
                    }
                } ?: SpeechInput.Silence
            } finally {
                recognizer.cancel()
                recognizer.destroy()
            }
        }

    @SuppressLint("MissingPermission")
    private suspend fun capture(onLevel: (Float) -> Unit): FloatArray? {
        val minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0)
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, RATE / 2))
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            val frame = ShortArray(RATE / 20)
            val preRoll = ShortArray(RATE / 4)
            val output = FloatArray(RATE * 12)
            var cursor = 0
            var preCount = 0
            var count = 0
            var quiet = 0
            var voicedFrames = 0
            var noise = 0.003f
            val deadline = SystemClock.elapsedRealtime() + 30_000L
            recorder.startRecording()
            while (SystemClock.elapsedRealtime() < deadline && count + frame.size < output.size) {
                currentCoroutineContext().ensureActive()
                val read = recorder.read(frame, 0, frame.size)
                check(read > 0)
                var energy = 0.0
                for (index in 0 until read) {
                    val value = frame[index] / 32768f
                    energy += value * value
                }
                val rms = sqrt(energy / read).toFloat()
                onLevel((rms * 12f).coerceIn(0f, 1f))
                val voiced = rms > maxOf(0.012f, noise * 2.8f)
                if (count == 0) {
                    if (voiced) voicedFrames++ else {
                        voicedFrames = 0
                        noise = noise * .95f + rms * .05f
                    }
                    if (voicedFrames < 2) {
                        for (index in 0 until read) {
                            preRoll[cursor] = frame[index]
                            cursor = (cursor + 1) % preRoll.size
                        }
                        preCount = minOf(preRoll.size, preCount + read)
                        continue
                    }
                    val start = (cursor + preRoll.size - preCount) % preRoll.size
                    repeat(preCount) { output[count++] = preRoll[(start + it) % preRoll.size] / 32768f }
                }
                quiet = if (voiced) 0 else quiet + read
                for (index in 0 until read) output[count++] = frame[index] / 32768f
                if (quiet >= RATE * 8 / 10) break
            }
            return output.copyOf(count).takeIf { it.size >= RATE / 3 }
        } finally {
            try {
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
            } finally {
                recorder.release()
            }
        }
    }

    private fun transcribe(root: File, samples: FloatArray): String {
        val model = OfflineModelConfig(
            whisper = OfflineWhisperModelConfig(
                encoder = root.resolve("tiny-encoder.int8.onnx").path,
                decoder = root.resolve("tiny-decoder.int8.onnx").path,
                language = ""
            ),
            tokens = root.resolve("tiny-tokens.txt").path,
            numThreads = 2,
            modelType = "whisper"
        )
        val recognizer = OfflineRecognizer(config = OfflineRecognizerConfig(modelConfig = model))
        try {
            val stream = recognizer.createStream()
            try {
                stream.acceptWaveform(samples, RATE)
                recognizer.decode(stream)
                return recognizer.getResult(stream).text.trim().take(420)
            } finally { stream.release() }
        } finally { recognizer.release() }
    }

    suspend fun speak(words: String, english: String, voice: AssistantVoice, spokenLocale: Locale, onLevel: (Float) -> Unit) {
        val focus = focus()
        try {
            val pack = withContext(AppDispatchers.Io) { AssistantSpeechPacks.installed(context, SpeechPack.VOICE) }
            if ((spokenLocale.language != "en" || pack == null) && speakOfflineVoice(words, spokenLocale, voice, focus, onLevel)) return
            if (pack != null) {
                val spoken = try { speakKokoro(pack, english, voice, focus, onLevel) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { false }
                catch (_: LinkageError) { false }
                if (spoken) return
            }
            if (spokenLocale.language != "en" || pack != null) {
                speakOfflineVoice(english, Locale.US, voice, focus, onLevel)
            }
        } finally { focus.release(); onLevel(0f) }
    }

    private suspend fun speakKokoro(root: File, text: String, voice: AssistantVoice,
        focus: AssistantAudioFocus, onLevel: (Float) -> Unit): Boolean = withContext(AppDispatchers.Io) {
        val engine = OfflineTts(config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(numThreads = 2, kokoro = OfflineTtsKokoroModelConfig(
                model = root.resolve("model.int8.onnx").path,
                voices = root.resolve("voices.bin").path,
                tokens = root.resolve("tokens.txt").path,
                dataDir = root.resolve("espeak-ng-data").path,
                lang = "en-us"
            ))
        ))
        var audio: AudioTrack? = null
        var writtenFrames = 0
        val coroutine = currentCoroutineContext()
        try {
            val rate = engine.sampleRate()
            val minimum = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minimum <= 0) return@withContext false
            engine.generateWithCallback(text.take(420), sid = if (voice == AssistantVoice.FEMALE) 3 else 14) { samples ->
                if (!coroutine.isActive || samples.isEmpty()) return@generateWithCallback 0
                val output = audio ?: run {
                    if (!focus.acquire()) return@generateWithCallback 0
                    AudioTrack.Builder().setAudioAttributes(attributes).setTransferMode(AudioTrack.MODE_STREAM)
                        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setBufferSizeInBytes(maxOf(minimum, rate / 2)).build().also { audio = it; it.play() }
                }
                val pcm = ShortArray(samples.size) { (samples[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
                var offset = 0
                while (offset < pcm.size && coroutine.isActive && focus.active) {
                    val count = output.write(pcm, offset, minOf(pcm.size - offset, rate / 20), AudioTrack.WRITE_BLOCKING)
                    if (count <= 0) return@generateWithCallback 0
                    onLevel(speechLevel(count) { samples[offset + it] })
                    offset += count
                    writtenFrames += count
                }
                if (coroutine.isActive && focus.active) 1 else 0
            }
            val output = audio ?: return@withContext false
            val deadline = SystemClock.elapsedRealtime() + writtenFrames * 1000L / rate + 400
            while (focus.active && output.playbackHeadPosition < writtenFrames && SystemClock.elapsedRealtime() < deadline) delay(30L)
            writtenFrames > 0
        } finally {
            audio?.release()
            engine.release()
        }
    }

    private suspend fun speakOfflineVoice(words: String, locale: Locale, voice: AssistantVoice,
        focus: AssistantAudioFocus, onLevel: (Float) -> Unit): Boolean = withContext(Dispatchers.Main.immediate) {
        val initialized = kotlinx.coroutines.CompletableDeferred<Int>()
        val engine = TextToSpeech(context) { initialized.complete(it) }
        try {
            if (withTimeoutOrNull(1500L) { initialized.await() } != TextToSpeech.SUCCESS) return@withContext false
            val gender = if (voice == AssistantVoice.FEMALE) "female" else "male"
            val selected = engine.voices.orEmpty().asSequence()
                .filter { !it.isNetworkConnectionRequired && it.locale.language == locale.language }
                .sortedWith(compareByDescending<android.speech.tts.Voice> { it.name.split('-', '_').any { part -> part.equals(gender, true) } }
                    .thenByDescending { it.locale.country == locale.country }.thenByDescending { it.quality }.thenBy { it.name })
                .firstOrNull() ?: return@withContext false
            engine.voice = selected
            engine.setAudioAttributes(attributes)
            val complete = kotlinx.coroutines.CompletableDeferred<Boolean>()
            val levels = kotlinx.coroutines.channels.Channel<Float>(32, kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
            val encoding = java.util.concurrent.atomic.AtomicInteger(AudioFormat.ENCODING_PCM_16BIT)
            val samplesPerFrame = java.util.concurrent.atomic.AtomicInteger(1_200)
            val started = kotlinx.coroutines.CompletableDeferred<Unit>()
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { started.complete(Unit) }
                override fun onDone(utteranceId: String?) { complete.complete(true) }
                @Deprecated("Required on legacy Android engines")
                override fun onError(utteranceId: String?) { complete.complete(false) }
                override fun onBeginSynthesis(id: String?, sampleRateInHz: Int, audioFormat: Int, channelCount: Int) {
                    encoding.set(audioFormat)
                    samplesPerFrame.set((sampleRateInHz / 20 * channelCount).coerceIn(100, 12_000))
                }
                override fun onAudioAvailable(id: String?, audio: ByteArray) {
                    if (encoding.get() != AudioFormat.ENCODING_PCM_16BIT) return
                    val samples = audio.size / 2
                    val frame = samplesPerFrame.get()
                    for (offset in 0 until samples step frame) {
                        levels.trySend(speechLevel(minOf(frame, samples - offset)) { index ->
                            val byte = (offset + index) * 2
                            (((audio[byte + 1].toInt() shl 8) or (audio[byte].toInt() and 255)).toShort()) / 32768f
                        })
                    }
                }
            })
            if (!focus.acquire()) return@withContext false
            if (engine.speak(words, TextToSpeech.QUEUE_FLUSH, null, "wavtape-ai") != TextToSpeech.SUCCESS) return@withContext false
            withTimeoutOrNull(25_000L) {
                while (focus.active && !complete.isCompleted) {
                    if (started.isCompleted) levels.tryReceive().getOrNull()?.let(onLevel)
                    delay(50)
                }
                if (complete.isCompleted) complete.await() else true
            } ?: true
        } finally {
            engine.stop()
            engine.shutdown()
        }
    }

    private companion object { const val RATE = 16_000 }
}

private class AssistantAudioFocus(private val manager: AudioManager, attributes: AudioAttributes) {
    private var acquired = false
    @Volatile var active = false
        private set
    private val listener = AudioManager.OnAudioFocusChangeListener { active = it == AudioManager.AUDIOFOCUS_GAIN }
    private val request = if (Build.VERSION.SDK_INT >= 26) {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener(listener).build()
    } else null

    @Suppress("DEPRECATION")
    fun acquire(): Boolean {
        if (acquired) return active
        active = (if (Build.VERSION.SDK_INT >= 26 && request != null) manager.requestAudioFocus(request)
        else manager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)) ==
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        acquired = active
        return active
    }

    @Suppress("DEPRECATION")
    fun release() {
        if (!acquired) return
        if (Build.VERSION.SDK_INT >= 26 && request != null) manager.abandonAudioFocusRequest(request)
        else manager.abandonAudioFocus(listener)
        acquired = false
        active = false
    }
}

internal inline fun speechLevel(size: Int, sample: (Int) -> Float): Float {
    if (size <= 0) return 0f
    var energy = 0.0
    repeat(size) { index -> val value = sample(index); energy += value * value }
    return (sqrt(energy / size).toFloat() * 3f).coerceIn(0f, 1f)
}
