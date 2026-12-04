package com.example.echo

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.performance.AppDispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.IOException
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal sealed interface EchoTranscript {
    data class Ready(val words: String) : EchoTranscript
    data object Unavailable : EchoTranscript
    data object Network : EchoTranscript
    data object NeedsUnmetered : EchoTranscript
    data object Empty : EchoTranscript
}

internal data class EchoSpeechModel(val id: String, val bytes: Long, val sha256: String)

internal fun echoSpeechModel(language: String): EchoSpeechModel? = when (Locale.forLanguageTag(language).language) {
    "hi" -> EchoSpeechModel("vosk-model-small-hi-0.22", 44_458_845L,
        "7c50a10866889f0ac21d912c20537a055a597ed09fc1d3e5bcd798f9f0017e48")
    "en" -> EchoSpeechModel("vosk-model-small-en-in-0.4", 37_573_330L,
        "20663dcac4d5cb783a579c54d98339344a688e4ec6e1b4a4b059fd1235454cc7")
    else -> null
}

/** PCM stays in this process. The native recognizer accepts samples directly from the one foreground microphone. */
internal class EchoSpeech(context: Context) {
    private val app = context.applicationContext
    private val root = File(app.noBackupFilesDir, "echo-speech")

    suspend fun transcribeAutomatically(audio: ShortArray, onProgress: (Int) -> Unit): EchoTranscript {
        val deviceLocales = app.resources.configuration.locales
        val preferred = (0 until deviceLocales.size()).map { deviceLocales[it].language }.distinct()
        val candidates = (preferred + listOf("hi", "en")).distinct().filter { echoSpeechModel(it) != null }
        val installed = withContext(AppDispatchers.Io) {
            candidates.filter { language -> echoSpeechModel(language)?.let(::installedModel) != null }
        }
        var outcome: EchoTranscript = EchoTranscript.Unavailable
        for (language in installed) {
            val next = transcribe(audio, language, onProgress, allowInstall = false)
            if (next is EchoTranscript.Ready) return next
            if (next == EchoTranscript.Empty) outcome = next
        }
        // Older devices have no injected on-device STT. Use an OS-preferred language
        // for an optional fallback model download, independent of the app language.
        val fallback = preferred.firstOrNull { echoSpeechModel(it) != null && it !in installed } ?: return outcome
        return transcribe(audio, fallback, onProgress)
    }

    private suspend fun transcribe(audio: ShortArray, language: String, onProgress: (Int) -> Unit,
        allowInstall: Boolean = true): EchoTranscript {
        val model = echoSpeechModel(language) ?: return EchoTranscript.Unavailable
        val path = try {
            withContext(AppDispatchers.Io) {
                modelLock.withLock { if (allowInstall) install(model, onProgress) else installedModel(model) }
            }
                ?: return EchoTranscript.NeedsUnmetered
        } catch (_: IOException) {
            return EchoTranscript.Network
        }
        return try {
            withContext(AppDispatchers.CpuBounded) {
                LibVosk.vosk_set_log_level(-1)
                Model(path.absolutePath).use { speechModel ->
                    Recognizer(speechModel, ECHO_RATE.toFloat()).use { recognizer ->
                        val buffer = ShortArray(2048)
                        try {
                            val phrases = ArrayList<String>()
                            var position = 0
                            while (position < audio.size) {
                                currentCoroutineContext().ensureActive()
                                val count = minOf(buffer.size, audio.size - position)
                                audio.copyInto(buffer, 0, position, position + count)
                                if (recognizer.acceptWaveForm(buffer, count)) phrases += readText(recognizer.result)
                                position += count
                            }
                            phrases += readText(recognizer.finalResult)
                            val phrase = echoLyricPhrase(phrases.joinToString(" "))
                            if (phrase == null) EchoTranscript.Empty else EchoTranscript.Ready(phrase)
                        } finally {
                            buffer.fill(0)
                        }
                    }
                }
            }
        } catch (_: IOException) {
            EchoTranscript.Unavailable
        } catch (_: LinkageError) {
            EchoTranscript.Unavailable
        }
    }

    private fun installedModel(model: EchoSpeechModel): File? {
        val path = File(root, model.id)
        return path.takeIf {
            File(path, ".manifest").takeIf(File::isFile)?.readText() == model.sha256 &&
                File(path, "am/final.mdl").isFile && File(path, "graph/HCLr.fst").isFile
        }
    }

    private suspend fun install(model: EchoSpeechModel, onProgress: (Int) -> Unit): File? {
        installedModel(model)?.let { return it }
        val installed = File(root, model.id)
        val connectivity = app.getSystemService(ConnectivityManager::class.java) ?: return null
        val network = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return null
        if (!network.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
            !network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) return null
        if (!root.isDirectory && !root.mkdirs()) throw IOException("Cannot create model directory")
        val archive = File.createTempFile("${model.id}-", ".part", root)
        val stage = File(root, archive.name + ".stage")
        try {
            stage.deleteRecursively()
            download(model, archive, onProgress)
            unpackEchoModel(archive, stage, model.id)
            File(stage, ".manifest").writeText(model.sha256)
            if (installed.exists()) installed.deleteRecursively()
            if (!stage.renameTo(installed)) throw IOException("Cannot install speech model")
            return installed
        } finally {
            archive.delete()
            stage.deleteRecursively()
        }
    }

    private suspend fun download(model: EchoSpeechModel, file: File, onProgress: (Int) -> Unit) =
        suspendCancellableCoroutine<Unit> { continuation ->
            val url = "https://alphacephei.com/vosk/models/${model.id}.zip"
            val call = http.newCall(Request.Builder().url(url).build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (!it.isSuccessful) throw IOException("Speech model unavailable")
                            val digest = MessageDigest.getInstance("SHA-256")
                            var size = 0L
                            var percent = -1
                            DigestOutputStream(file.outputStream().buffered(), digest).use { output ->
                                it.body.byteStream().use { input ->
                                    val buffer = ByteArray(32 * 1024)
                                    while (true) {
                                        if (call.isCanceled()) throw IOException("Speech model cancelled")
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        size += count
                                        if (size > model.bytes) throw IOException("Speech model has an unexpected length")
                                        output.write(buffer, 0, count)
                                        val progress = (size * 100 / model.bytes).toInt()
                                        if (progress != percent && continuation.isActive) {
                                            percent = progress
                                            onProgress(progress)
                                        }
                                    }
                                }
                            }
                            val encoded = digest.digest().joinToString("") { byte -> "%02x".format(byte) }
                            if (size != model.bytes || encoded != model.sha256) throw IOException("Speech model integrity check failed")
                        }
                    }
                    if (!continuation.isActive || result.isFailure) file.delete()
                    result.fold(continuation::resume, continuation::resumeWithException)
                }
            })
        }

    private fun readText(json: String): String = runCatching { JSONObject(json).optString("text").take(220) }.getOrDefault("")

    private companion object {
        val modelLock = Mutex()
        val http = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(8, TimeUnit.SECONDS).callTimeout(100, TimeUnit.SECONDS).build()
    }
}

internal suspend fun unpackEchoModel(archive: File, directory: File, rootName: String) {
    if (!directory.mkdirs()) throw IOException("Cannot open model staging directory")
    val root = directory.canonicalFile
    var total = 0L
    var entries = 0
    ZipInputStream(archive.inputStream().buffered()).use { zip ->
        val buffer = ByteArray(32 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val entry = zip.nextEntry ?: break
            if (++entries > 96 || !entry.name.startsWith("$rootName/")) throw IOException("Invalid speech model archive")
            val name = entry.name.removePrefix("$rootName/")
            if (name.isEmpty() && entry.isDirectory) continue
            val target = File(root, name).canonicalFile
            if (!target.path.startsWith(root.path + File.separator)) throw IOException("Invalid speech model path")
            if (!entry.isDirectory) {
                val parent = target.parentFile ?: throw IOException("Invalid speech model entry")
                if (target.exists() || !parent.isDirectory && !parent.mkdirs())
                    throw IOException("Invalid speech model entry")
                target.outputStream().buffered().use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = zip.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > 128L * 1024 * 1024) throw IOException("Speech model archive is too large")
                        output.write(buffer, 0, count)
                    }
                }
            }
        }
    }
    if (!File(root, "am/final.mdl").isFile || !File(root, "graph/HCLr.fst").isFile ||
        !File(root, "conf/model.conf").isFile) throw IOException("Speech model is incomplete")
}
