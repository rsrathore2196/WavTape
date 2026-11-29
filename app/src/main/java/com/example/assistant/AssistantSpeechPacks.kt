package com.example.assistant

import android.content.Context
import com.example.performance.AppDispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal enum class SpeechPack(val folder: String, val release: String, val archive: String, val bytes: Long,
    val checksum: String, val files: Set<String>) {
    RECOGNITION("whisper-tiny", "asr-models", "sherpa-onnx-whisper-tiny.tar.bz2", 116_204_861,
        "c46116994e539aa165266d96b325252728429c12535eb9d8b6a2b10f129e66b1",
        setOf("tiny-encoder.int8.onnx", "tiny-decoder.int8.onnx", "tiny-tokens.txt")),
    VOICE("kokoro-v10", "tts-models", "kokoro-int8-multi-lang-v1_0.tar.bz2", 132_353_410,
        "72c347230107ef8a31098ec4d468a605244beef5f1ed00db97efa13518800653",
        setOf("model.int8.onnx", "voices.bin", "tokens.txt"));

    fun accepts(relative: String): Boolean = relative in files ||
        (this == VOICE && relative.startsWith("espeak-ng-data/"))
}

internal object AssistantSpeechPacks {
    sealed interface Status {
        data object Idle : Status
        data class Downloading(val percent: Int) : Status
        data object Ready : Status
        data object Failed : Status
    }

    private val lock = Mutex()
    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status = _status.asStateFlow()
    private val client by lazy { OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS).build() }

    private fun root(context: Context) = File(context.noBackupFilesDir, "assistant_speech")
    fun installed(context: Context, pack: SpeechPack): File? {
        val path = File(root(context), pack.folder)
        return path.takeIf { File(it, ".verified").isFile && pack.files.all { name -> File(it, name).length() > 0L } &&
            (pack != SpeechPack.VOICE || File(it, "espeak-ng-data").isDirectory) }
    }

    suspend fun restoreStatus(context: Context) = withContext(AppDispatchers.Io) {
        lock.withLock {
            if (SpeechPack.entries.all { installed(context, it) != null }) _status.value = Status.Ready
        }
    }

    suspend fun downloadAll(context: Context) = withContext(AppDispatchers.Io) {
        lock.withLock {
            val root = root(context)
            val needed = SpeechPack.entries.filter { installed(context, it) == null }
            val total = needed.sumOf(SpeechPack::bytes)
            var completed = 0L
            try {
                if (needed.isNotEmpty()) {
                    check(root.mkdirs() || root.isDirectory)
                    check(root.usableSpace >= 370L * 1024 * 1024)
                    for (pack in needed) {
                        install(root, pack) { bytes ->
                            _status.value = Status.Downloading(((completed + bytes) * 100 / total).toInt().coerceIn(0, 99))
                        }
                        completed += pack.bytes
                    }
                }
                _status.value = Status.Ready
            } catch (cancelled: CancellationException) {
                _status.value = Status.Idle
                throw cancelled
            } catch (_: Exception) {
                _status.value = Status.Failed
            }
        }
    }

    private suspend fun install(root: File, pack: SpeechPack, progress: (Long) -> Unit) {
        val archive = File(root, "${pack.folder}.partial")
        val staging = File(root, "${pack.folder}.extract")
        try {
            val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/${pack.release}/${pack.archive}"
            val digest = MessageDigest.getInstance("SHA-256")
            val job = currentCoroutineContext()
            var bytes = 0L
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Speech download unavailable")
                val source = response.body.byteStream()
                val buffer = ByteArray(64 * 1024)
                archive.outputStream().buffered().use { output ->
                    while (true) {
                        job.ensureActive()
                        val count = source.read(buffer)
                        if (count < 0) break
                        bytes += count
                        check(bytes <= pack.bytes)
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        progress(bytes)
                    }
                }
            }
            check(bytes == pack.bytes && digest.digest().joinToString("") { "%02x".format(it) } == pack.checksum)
            staging.deleteRecursively()
            check(staging.mkdirs())
            extract(archive, staging, pack)
            check(pack.files.all { File(staging, it).length() > 0 })
            File(staging, ".verified").writeText(pack.checksum)
            val destination = File(root, pack.folder)
            if (destination.exists()) check(destination.deleteRecursively())
            check(staging.renameTo(destination))
        } finally {
            archive.delete()
            staging.deleteRecursively()
        }
    }

    private suspend fun extract(archive: File, staging: File, pack: SpeechPack) {
        val job = currentCoroutineContext()
        val buffer = ByteArray(64 * 1024)
        TarArchiveInputStream(BZip2CompressorInputStream(archive.inputStream().buffered())).use { input ->
            var bytes = 0L
            while (true) {
                job.ensureActive()
                val entry = input.nextEntry ?: break
                val relative = entry.name.substringAfter('/', "")
                if (!entry.isFile || entry.isSymbolicLink || entry.isLink || !pack.accepts(relative)) continue
                val output = File(staging, relative).canonicalFile
                check(output.path.startsWith(staging.canonicalPath + File.separator))
                check(entry.size in 0..180L * 1024 * 1024)
                bytes += entry.size
                check(bytes <= 220L * 1024 * 1024)
                output.parentFile?.mkdirs()
                output.outputStream().buffered().use {
                    while (true) {
                        job.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        it.write(buffer, 0, count)
                    }
                }
            }
        }
    }
}
